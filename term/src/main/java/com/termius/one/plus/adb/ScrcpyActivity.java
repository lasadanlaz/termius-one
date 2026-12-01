/*
 * Copyright (C) 2026 TermOne Plus contributors.  All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.termius.one.plus.adb;

import android.content.SharedPreferences;
import android.media.MediaCodec;
import android.util.Log;
import android.media.MediaFormat;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * scrcpy client for the connected ADB target.
 *
 * <p>The scrcpy server (bundled as an asset) is pushed to the device and started over the
 * embedded ADB transport.  The server captures the display and streams H.264 frames plus
 * codec metadata over a {@code localabstract:scrcpy_<scid>} channel; this client decodes the
 * frames with MediaCodec and renders them on a SurfaceView.  Display power can be toggled
 * through the scrcpy control channel ({@code TYPE_SET_DISPLAY_POWER}).</p>
 */
public class ScrcpyActivity extends BaseActivity {

    private static final String TAG = "ScrcpyClient";
    private static final String SC_VERSION = "5.0.1";
    private static final String SC_SERVER_ASSET = "scrcpy-server.jar";
    private static final String SC_SERVER_PATH = "/data/local/tmp/scrcpy-server.jar";
    private static final int MODE_REGULAR_FILE = 0100644;
    private static final int CODEC_H264 = 0x68323634; // "h264"
    private static final long PACKET_FLAG_CONFIG = 1L << 62;
    private static final long PACKET_FLAG_KEY_FRAME = 1L << 61;
    private static final long PACKET_PTS_MASK = (1L << 61) - 1;

    private static final int CONTROL_INJECT_KEYCODE = 0;
    private static final int CONTROL_INJECT_TOUCH = 2;
    private static final int CONTROL_SET_DISPLAY_POWER = 10;
    private static final int KEYCODE_HOME = 3;
    private static final int KEYCODE_BACK = 4;
    private static final int KEYCODE_APP_SWITCH = 187;

    private static final String PREFS = "scrcpy_prefs";
    private static final String PREF_MAX_SIZE = "max_size";
    private static final String PREF_BITRATE = "bitrate_mbps";
    private static final int DEFAULT_MAX_SIZE = 1024;
    private static final int DEFAULT_BITRATE = 4;
    private static final int[] RES_OPTIONS = {0, 480, 720, 1024, 1280, 1920};
    private static final int[] BITRATE_OPTIONS = {1, 2, 4, 8, 16};

    private SurfaceView scrcpySurface;
    private ProgressBar progress;
    private TextView status;
    private MaterialButton refreshButton;
    private MaterialButton settingsButton;

    private SurfaceHolder surfaceHolder;
    private Surface surface;
    private MediaCodec codec;
    private boolean surfaceReady;
    private final Object surfaceLock = new Object();

    private volatile boolean scrcpyRunning;
    private volatile boolean displayPower = true;
    private volatile int videoWidth;
    private volatile int videoHeight;
    private AdbClient.Channel scrcpyVideo;
    private AdbClient.Channel scrcpyControl;
    private AdbClient.Channel scrcpyServer;
    private Thread frameThread;

    private final ExecutorService controlWriter =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "scrcpy control writer");
                t.setDaemon(true);
                return t;
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_scrcpy);

        scrcpySurface = findViewById(R.id.scrcpy_surface);
        progress = findViewById(R.id.scrcpy_progress);
        status = findViewById(R.id.scrcpy_status);
        refreshButton = findViewById(R.id.scrcpy_refresh);
        settingsButton = findViewById(R.id.scrcpy_settings);

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        refreshButton.setOnClickListener(v -> restartScrcpy());
        settingsButton.setOnClickListener(v -> showSettings());

        if (!AdbManager.getInstance().isConnected()) {
            status.setText(R.string.adb_host_required);
            refreshButton.setEnabled(false);
            settingsButton.setEnabled(false);
            return;
        }

        scrcpySurface.setZOrderMediaOverlay(true);
        scrcpySurface.setOnTouchListener(this::onSurfaceTouch);
        View stage = (View) scrcpySurface.getParent();
        stage.addOnLayoutChangeListener((v, left, top, right, bottom,
                                         oldLeft, oldTop, oldRight, oldBottom) -> {
            if (videoWidth > 0 && videoHeight > 0) fitSurface(videoWidth, videoHeight);
        });
        surfaceHolder = scrcpySurface.getHolder();
        surfaceHolder.addCallback(surfaceCallback);
        startScrcpy();
    }

    private final SurfaceHolder.Callback surfaceCallback = new SurfaceHolder.Callback() {
        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            synchronized (surfaceLock) {
                surface = holder.getSurface();
                surfaceReady = surface != null && surface.isValid();
                Log.i(TAG, "surface created valid=" + surfaceReady);
                surfaceLock.notifyAll();
            }
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            synchronized (surfaceLock) {
                surfaceReady = false;
                surface = null;
                surfaceLock.notifyAll();
            }
            releaseCodec();
        }
    };

    private void showSettings() {
        final SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        final int currentRes = prefs.getInt(PREF_MAX_SIZE, DEFAULT_MAX_SIZE);
        final int currentBr = prefs.getInt(PREF_BITRATE, DEFAULT_BITRATE);

        View content = LayoutInflater.from(this)
                .inflate(R.layout.dialog_scrcpy_settings, null, false);

        final CheckBox power = content.findViewById(R.id.scrcpy_display_power);
        power.setChecked(displayPower);
        power.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked == displayPower) return;
            displayPower = isChecked;
            setDisplayPower(isChecked);
        });

        final Spinner res = content.findViewById(R.id.scrcpy_resolution);
        final Spinner br = content.findViewById(R.id.scrcpy_bitrate);
        String[] resLabels = new String[RES_OPTIONS.length];
        for (int i = 0; i < RES_OPTIONS.length; i++) {
            resLabels[i] = RES_OPTIONS[i] == 0
                    ? getString(R.string.scrcpy_original)
                    : RES_OPTIONS[i] + " px";
        }
        String[] brLabels = new String[BITRATE_OPTIONS.length];
        for (int i = 0; i < BITRATE_OPTIONS.length; i++) {
            brLabels[i] = BITRATE_OPTIONS[i] + " Mbps";
        }
        res.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, resLabels));
        br.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, brLabels));
        res.setSelection(indexOf(RES_OPTIONS, currentRes));
        br.setSelection(indexOf(BITRATE_OPTIONS, currentBr));

        new AlertDialog.Builder(this)
                .setTitle(R.string.scrcpy_settings)
                .setView(content)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    int newRes = RES_OPTIONS[res.getSelectedItemPosition()];
                    int newBr = BITRATE_OPTIONS[br.getSelectedItemPosition()];
                    prefs.edit()
                            .putInt(PREF_MAX_SIZE, newRes)
                            .putInt(PREF_BITRATE, newBr)
                            .apply();
                    if (newRes != currentRes || newBr != currentBr) restartScrcpy();
                })
                .show();
    }

    private static int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == value) return i;
        }
        return 0;
    }

    private void setDisplayPower(final boolean on) {
        displayPower = on;
        if (scrcpyRunning) sendDisplayPower(on);
    }

    private void sendDisplayPower(final boolean on) {
        sendControl(new byte[]{(byte) CONTROL_SET_DISPLAY_POWER, (byte) (on ? 1 : 0)});
    }

    private void sendControl(final byte[] message) {
        final AdbClient.Channel control = scrcpyControl;
        if (control == null) return;
        controlWriter.execute(() -> {
            try {
                control.write(message);
            } catch (IOException ignored) {
            }
        });
    }

    private void sendKey(int keycode) {
        final AdbClient.Channel control = scrcpyControl;
        if (control == null) return;
        controlWriter.execute(() -> {
            try {
                for (int action = 0; action < 2; action++) {
                    ByteBuffer message = ByteBuffer.allocate(14);
                    message.put((byte) CONTROL_INJECT_KEYCODE);
                    message.put((byte) action);
                    message.putInt(keycode);
                    message.putInt(0); // repeat
                    message.putInt(0); // metaState
                    control.write(message.array());
                }
            } catch (IOException ignored) {
            }
        });
    }

    /** Forward a tap/scroll-free touch gesture to the remote display. */
    private boolean onSurfaceTouch(View view, MotionEvent event) {
        int vw = videoWidth;
        int vh = videoHeight;
        if (vw <= 0 || vh <= 0 || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return true;
        }
        int action;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                action = 0;
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                action = 1;
                break;
            case MotionEvent.ACTION_MOVE:
                action = 2;
                break;
            default:
                return true;
        }
        int x = (int) (event.getX() * vw / view.getWidth());
        int y = (int) (event.getY() * vh / view.getHeight());
        x = Math.max(0, Math.min(vw - 1, x));
        y = Math.max(0, Math.min(vh - 1, y));
        ByteBuffer message = ByteBuffer.allocate(32);
        message.put((byte) CONTROL_INJECT_TOUCH);
        message.put((byte) action);
        message.putLong(0L); // pointer id
        message.putInt(x);
        message.putInt(y);
        message.putShort((short) vw);
        message.putShort((short) vh);
        message.putShort((short) (action == 1 ? 0 : 0xFFFF)); // pressure
        message.putInt(0); // buttons
        message.putInt(0); // action button
        sendControl(message.array());
        return true;
    }

    /** Scale the surface to the stream aspect ratio, keeping it centred. */
    private void fitSurface(int vw, int vh) {
        View stage = (View) scrcpySurface.getParent();
        int width = stage.getWidth();
        int height = stage.getHeight();
        if (width <= 0 || height <= 0) return;
        float scale = Math.min(width / (float) vw, height / (float) vh);
        int targetW = Math.max(1, (int) (vw * scale));
        int targetH = Math.max(1, (int) (vh * scale));
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) scrcpySurface.getLayoutParams();
        if (params.width == targetW && params.height == targetH) return;
        scrcpySurface.setLayoutParams(new FrameLayout.LayoutParams(
                targetW, targetH, Gravity.CENTER));
    }

    private void startScrcpy() {
        if (scrcpyRunning) return;
        scrcpyRunning = true;
        progress.setVisibility(View.VISIBLE);
        status.setText(R.string.scrcpy_starting);
        new Thread(this::runSession, "scrcpy-start").start();
    }

    private void runSession() {
        AdbClient client;
        try {
            client = AdbManager.getInstance().require();
        } catch (Exception e) {
            fail("Not connected");
            return;
        }

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        int maxSize = prefs.getInt(PREF_MAX_SIZE, DEFAULT_MAX_SIZE);
        int bitrate = prefs.getInt(PREF_BITRATE, DEFAULT_BITRATE);

        int scid = new Random().nextInt(0x7fffffff);
        String socketName = String.format(Locale.US, "scrcpy_%08x", scid);
        String command = "CLASSPATH=" + SC_SERVER_PATH + " app_process / com.genymobile.scrcpy.Server "
                + SC_VERSION + " "
                + String.format(Locale.US, "scid=%08x", scid) + " "
                + "log_level=info tunnel_forward=true audio=false control=true cleanup=false "
                + "video_codec=h264 max_fps=30 "
                + "max_size=" + maxSize + " video_bit_rate=" + (bitrate * 1000000L);

        try {
            pushServer(client);
            scrcpyServer = client.openChannel("exec:" + command);

            AdbClient.Channel video = openLocal(client, socketName, 12000L);
            if (video == null) {
                throw new IOException("scrcpy server did not open its video socket");
            }
            scrcpyVideo = video;

            // The server accepts the control socket before it starts streaming, so the
            // control channel must be connected before the video header is read.
            AdbClient.Channel control = openLocal(client, socketName, 5000L);
            if (control == null) {
                throw new IOException("scrcpy server did not open its control socket");
            }
            scrcpyControl = control;

            DataInputStream in = new DataInputStream(new BufferedInputStream(video.openStream()));

            // scrcpy 5.x stream starts with a dummy byte, then a 64-byte device
            // name followed by the codec id.
            in.readByte();
            byte[] streamHeader = new byte[68];
            in.readFully(streamHeader);
            int codecId = ByteBuffer.wrap(streamHeader, 64, 4).getInt();
            Log.i(TAG, String.format(Locale.US, "stream header codec=0x%08x", codecId));
            if (codecId != CODEC_H264) {
                throw new IOException(String.format(Locale.US,
                        "Unexpected video codec 0x%08x", codecId));
            }

            final AdbClient.Channel videoChannel = video;
            final DataInputStream videoIn = in;
            frameThread = new Thread(() -> frameLoop(videoChannel, videoIn), "scrcpy frames");
            frameThread.start();

            sendDisplayPower(displayPower);
        } catch (Exception e) {
            Log.e(TAG, "scrcpy session failed", e);
            String message = e.getMessage();
            if (message == null) message = e.getClass().getSimpleName();
            fail(message);
        }
    }

    private void fail(String message) {
        stopScrcpy();
        runOnUiThread(() -> {
            progress.setVisibility(View.GONE);
            status.setText(message);
            Toast.makeText(ScrcpyActivity.this, message, Toast.LENGTH_LONG).show();
        });
    }

    private void pushServer(AdbClient client) throws Exception {
        // Always refresh the cached copy so a new bundled server version is used.
        File jar = new File(getCacheDir(), "scrcpy-server-" + SC_VERSION + ".jar");
        try (InputStream in = getAssets().open(SC_SERVER_ASSET);
             OutputStream out = new FileOutputStream(jar)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = in.read(buffer)) > 0) out.write(buffer, 0, count);
        }
        try (AdbClient.SyncSession sync = client.openSync()) {
            sync.send(SC_SERVER_PATH, MODE_REGULAR_FILE,
                    System.currentTimeMillis() / 1000L, new FileInputStream(jar));
        }
    }

    /** Retry until the server's local abstract socket accepts our connection. */
    private AdbClient.Channel openLocal(AdbClient client, String name, long timeoutMs)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        Exception last = null;
        while (System.currentTimeMillis() < deadline && scrcpyRunning) {
            try {
                AdbClient.Channel channel = client.openChannel("localabstract:" + name);
                if (channel != null && !channel.isClosed()) return channel;
                if (channel != null) channel.close();
            } catch (Exception e) {
                last = e;
            }
            Thread.sleep(250L);
        }
        if (last != null) throw last;
        return null;
    }

    private void restartScrcpy() {
        stopScrcpy();
        startScrcpy();
    }

    private void frameLoop(final AdbClient.Channel video, final DataInputStream in) {
        MediaCodec decoder = null;
        byte[] data = new byte[256 * 1024];
        int frames = 0;
        try {
            byte[] packet = new byte[12];
            while (scrcpyRunning) {
                in.readFully(packet);
                ByteBuffer header = ByteBuffer.wrap(packet);
                if ((packet[0] & 0x80) != 0) {
                    // Session packet: flags, width, height. Sent before the first frame.
                    header.getInt();
                    int width = header.getInt();
                    int height = header.getInt();
                    Log.i(TAG, "session " + width + "x" + height);
                    if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
                        throw new IOException("Invalid video size " + width + "x" + height);
                    }
                    videoWidth = width;
                    videoHeight = height;
                    runOnUiThread(() -> {
                        fitSurface(width, height);
                        status.setText(getString(R.string.scrcpy_ready));
                    });
                    if (decoder == null) {
                        decoder = configureDecoder(width, height);
                        final MediaCodec drainCodec = decoder;
                        Thread drain = new Thread(() -> drainLoop(drainCodec), "scrcpy drain");
                        drain.setDaemon(true);
                        drain.start();
                        runOnUiThread(() -> progress.setVisibility(View.GONE));
                    }
                    continue;
                }

                long ptsAndFlags = header.getLong();
                int size = header.getInt();
                if (size <= 0 || size > 32 * 1024 * 1024) {
                    throw new IOException("Invalid frame size " + size);
                }
                if (data.length < size) {
                    data = new byte[size];
                }
                in.readFully(data, 0, size);
                if (decoder == null) {
                    throw new IOException("Frame before session packet");
                }
                boolean config = (ptsAndFlags & PACKET_FLAG_CONFIG) != 0;
                boolean keyFrame = (ptsAndFlags & PACKET_FLAG_KEY_FRAME) != 0;
                long pts = ptsAndFlags & PACKET_PTS_MASK;
                int flags = config
                        ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                        : (keyFrame ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);

                frames++;
                if (frames <= 5 || frames % 120 == 0) {
                    Log.i(TAG, "frame " + frames + " size=" + size
                            + " config=" + config + " key=" + keyFrame);
                }
                queueFrame(decoder, data, size, pts, flags);
            }
        } catch (Exception e) {
            Log.w(TAG, "frame loop ended", e);
        } finally {
            try {
                video.close();
            } catch (Exception ignored) {
            }
        }
    }

    private MediaCodec configureDecoder(int width, int height) throws Exception {
        synchronized (surfaceLock) {
            long deadline = System.currentTimeMillis() + 8000L;
            while ((!surfaceReady || surface == null) && System.currentTimeMillis() < deadline) {
                surfaceLock.wait(250L);
            }
            if (surface == null) {
                throw new IOException("Video surface is not ready");
            }
            MediaCodec decoder = MediaCodec.createDecoderByType("video/avc");
            MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
            decoder.configure(format, surface, null, 0);
            decoder.start();
            codec = decoder;
            Log.i(TAG, "decoder started " + width + "x" + height);
            return decoder;
        }
    }

    private void queueFrame(MediaCodec decoder, byte[] data, int size, long pts, int flags)
            throws IOException {
        while (scrcpyRunning) {
            int index = decoder.dequeueInputBuffer(10000L);
            if (index < 0) continue;
            ByteBuffer buffer = decoder.getInputBuffer(index);
            if (buffer == null) {
                decoder.queueInputBuffer(index, 0, 0, pts, flags);
                return;
            }
            buffer.clear();
            int length = Math.min(size, buffer.capacity());
            buffer.put(data, 0, length);
            decoder.queueInputBuffer(index, 0, length, pts, flags);
            return;
        }
    }

    private void drainLoop(MediaCodec decoder) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int outputs = 0;
        while (scrcpyRunning && codec == decoder) {
            int outputIndex;
            try {
                outputIndex = decoder.dequeueOutputBuffer(info, 10000L);
            } catch (IllegalStateException e) {
                return;
            }
            if (outputIndex >= 0) {
                outputs++;
                if (outputs <= 5 || outputs % 120 == 0) {
                    Log.i(TAG, "output " + outputs + " size=" + info.size + " flags=" + info.flags);
                }
                try {
                    decoder.releaseOutputBuffer(outputIndex, true);
                } catch (IllegalStateException e) {
                    return;
                }
            } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                Log.i(TAG, "decoder format changed: " + decoder.getOutputFormat());
            }
        }
    }

    private void stopScrcpy() {
        scrcpyRunning = false;
        closeQuietly(scrcpyControl);
        scrcpyControl = null;
        closeQuietly(scrcpyVideo);
        scrcpyVideo = null;
        if (frameThread != null) {
            try {
                frameThread.join(2000L);
            } catch (InterruptedException ignored) {
            }
            frameThread = null;
        }
        closeQuietly(scrcpyServer);
        scrcpyServer = null;
        releaseCodec();
    }

    private static void closeQuietly(AdbClient.Channel channel) {
        if (channel == null) return;
        try {
            channel.close();
        } catch (Exception ignored) {
        }
    }

    private void releaseCodec() {
        MediaCodec decoder = codec;
        codec = null;
        if (decoder != null) {
            try {
                decoder.stop();
            } catch (Exception ignored) {
            }
            try {
                decoder.release();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onDestroy() {
        stopScrcpy();
        controlWriter.shutdownNow();
        if (surfaceHolder != null) surfaceHolder.removeCallback(surfaceCallback);
        super.onDestroy();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.adb_scrcpy, menu);
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.scrcpy_action_back) {
            sendKey(KEYCODE_BACK);
            return true;
        }
        if (id == R.id.scrcpy_action_home) {
            sendKey(KEYCODE_HOME);
            return true;
        }
        if (id == R.id.scrcpy_action_recent) {
            sendKey(KEYCODE_APP_SWITCH);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
