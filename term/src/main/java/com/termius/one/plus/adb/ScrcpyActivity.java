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

import android.app.Activity;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.CheckBox;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * scrcpy-style live view of the ADB target screen.
 *
 * <p>The scrcpy server (bundled as an asset) is pushed to the device and started over
 * the embedded ADB transport.  The server captures the display and streams H.264
 * frames plus codec metadata over a {@code localabstract:scrcpy} channel; this client
 * decodes the frames with MediaCodec and renders them on a SurfaceView.  Screen power
 * can be toggled with the scrcpy control channel ({@code TYPE_SET_DISPLAY_POWER}).</p>
 */
public class ScrcpyActivity extends BaseActivity {

    private static final int MODE_REGULAR_FILE = 0100644;
    private static final String SC_SERVER_PATH = "/data/local/tmp/scrcpy-server.jar";
    private static final String SC_SERVER_CMD =
            "CLASSPATH=/data/local/tmp/scrcpy-server.jar app_process / com.genymobile.scrcpy.Server "
                    + "scid=-1 tunnel_forward=true video=true audio=false control=true "
                    + "send_device_meta=false send_codec_meta=true send_frame_meta=true "
                    + ">/dev/null 2>&1";

    private static final int CONTROL_INJECT_KEYCODE = 0;
    private static final int CONTROL_SET_DISPLAY_POWER = 10;

    private SurfaceView scrcpySurface;
    private ProgressBar progress;
    private TextView status;
    private MaterialButton refreshButton;
    private MaterialButton settingsButton;

    private SurfaceHolder surfaceHolder;
    private MediaCodec codec;
    private MediaFormat codecFormat;
    private boolean surfaceReady;
    private final Object surfaceLock = new Object();

    private volatile boolean scrcpyRunning;
    private volatile boolean displayPower;
    private AdbClient.Channel scrcpyControl;
    private AdbClient.Channel scrcpyServer;
    private Thread frameThread;

    private final ExecutorService scrcpyControlWriter =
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

        surfaceHolder = scrcpySurface.getHolder();
        surfaceHolder.addCallback(surfaceCallback);
        startScrcpy();
    }

    private final SurfaceHolder.SurfaceCallback surfaceCallback = new SurfaceHolder.SurfaceCallback() {
        @Override
        public void surfaceCreated(SurfaceHolder holder, Surface surface) {
            synchronized (surfaceLock) {
                ScrcpyActivity.this.surface = surface;
                surfaceReady = true;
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
                ScrcpyActivity.this.surface = null;
                surfaceLock.notifyAll();
            }
            releaseCodec();
        }
    };

    private void showSettings() {
        View content = LayoutInflater.from(this)
                .inflate(R.layout.dialog_scrcpy_settings, null, false);
        final CheckBox power = content.findViewById(R.id.scrcpy_display_power);
        power.setChecked(displayPower);
        power.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked == displayPower) return;
            displayPower = isChecked;
            setDisplayPower(isChecked);
        });
        new AlertDialog.Builder(this)
                .setTitle(R.string.scrcpy_settings)
                .setView(content)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void setDisplayPower(final boolean on) {
        displayPower = on;
        if (scrcpyRunning && scrcpyControl != null && !scrcpyControl.isClosed()) {
            sendDisplayPower(on);
        }
    }

    private void sendDisplayPower(final boolean on) {
        if (scrcpyControl == null || scrcpyControl.isClosed()) return;
        scrcpyControlWriter.execute(() -> {
            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(scrcpyControl.getOutputStream()));
            out.writeByte(CONTROL_SET_DISPLAY_POWER);
            out.writeBoolean(on);
            out.flush();
        });
    }

    private void sendBackKey() {
        if (scrcpyControl == null || scrcpyControl.isClosed()) return;
        scrcpyControlWriter.execute(() -> {
            for (int action = 0; action < 2; action++) {
                DataOutputStream out = new DataOutputStream(
                        new BufferedOutputStream(scrcpyControl.getOutputStream()));
                out.writeByte(CONTROL_INJECT_KEYCODE);
                out.writeByte(action);
                out.writeInt(4); // KEYCODE_BACK
                out.writeInt(0); // repeat
                out.writeInt(0); // metaState
                out.flush();
            }
        });
    }

    private boolean readDisplayPower() {
        try {
            String output = AdbManager.getInstance().require().exec(
                    "dumpsys power | grep -E 'mWakefulness=|mScreenOn='");
            String lower = output.toLowerCase(java.util.Locale.US);
            if (lower.contains("mawakefulness=asleep") || lower.contains("mscreenon=false")) {
                return false;
            }
            return true;
        } catch (Exception e) {
            return displayPower;
        }
    }

    private void startScrcpy() {
        if (scrcpyRunning) return;
        scrcpyRunning = true;
        runOnUiThread(() -> {
            progress.setVisibility(View.VISIBLE);
            status.setText(R.string.scrcpy_starting);
        });
        new Thread(() -> {
            AdbClient client = AdbManager.getInstance().require();
            try {
                File jar = new File(getCacheDir(), "scrcpy-server.jar");
                if (jar.length() == 0) {
                    try (InputStream in = getAssets().open("scrcpy-server.jar");
                         OutputStream out = new FileOutputStream(jar)) {
                        byte[] buffer = new byte[8192];
                        int count;
                        while ((count = in.read(buffer)) > 0) out.write(buffer, 0, count);
                    }
                }
                try (AdbClient.SyncSession sync = client.openSync()) {
                    sync.send(SC_SERVER_PATH, MODE_REGULAR_FILE,
                            System.currentTimeMillis() / 1000L, new FileInputStream(jar));
                }
                scrcpyServer = client.openChannel("exec:" + SC_SERVER_CMD);
                Thread.sleep(1500L);
                AdbClient.Channel video = client.openChannel("localabstract:scrcpy");
                AdbClient.Channel control = client.openChannel("localabstract:scrcpy");
                scrcpyControl = control;
                DataInputStream in = new DataInputStream(new BufferedInputStream(video.getInputStream()));
                int codecId = in.readInt();
                int width = in.readInt();
                int height = in.readInt();
                codecFormat = MediaFormat.createVideoFormat("video/avc", width, height);
                synchronized (surfaceLock) {
                    while (!surfaceReady) surfaceLock.wait(3000L);
                }
                if (codec != null) {
                    codec.stop();
                    codec.release();
                }
                codec = MediaCodec.createDecoderByType("video/avc");
                codec.configure(codecFormat, surface);
                codec.start();
                final AdbClient.Channel videoChannel = video;
                final DataInputStream videoIn = in;
                frameThread = new Thread(() -> frameLoop(videoChannel, videoIn), "scrcpy frames");
                frameThread.start();
                final boolean powerOn = readDisplayPower();
                sendDisplayPower(powerOn);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    status.setText(getString(R.string.scrcpy_ready));
                });
            } catch (Exception e) {
                String message = e.getMessage();
                if (message == null) message = e.getClass().getSimpleName();
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    status.setText(message);
                    Toast.makeText(ScrcpyActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        }, "scrcpy-start").start();
    }

    private void restartScrcpy() {
        stopScrcpy();
        startScrcpy();
    }

    private void frameLoop(final AdbClient.Channel video, final DataInputStream in) {
        android.media.MediaCodec.BufferInfo info = new android.media.MediaCodec.BufferInfo();
        try {
            while (scrcpyRunning) {
                long ptsAndFlags = in.readLong();
                int size = in.readInt();
                byte[] data = new byte[size];
                in.readFully(data);
                boolean config = (ptsAndFlags >>> 63) != 0;
                boolean keyFrame = (ptsAndFlags & (1L << 62)) != 0;
                long frameFlags = ptsAndFlags & ~(1L << 63) & ~(1L << 62);
                int inputFlags = 0;
                if (config) inputFlags |= MediaCodec.BUFFER_FLAG_CODEC_CONFIG;
                if (keyFrame) inputFlags |= MediaCodec.BUFFER_FLAG_KEY_FRAME;
                if (codec == null) continue;
                int inputIndex = codec.dequeueInputBuffer(10000);
                if (inputIndex >= 0) {
                    java.nio.ByteBuffer buffer = codec.getInputBuffer(inputIndex);
                    buffer.clear();
                    buffer.put(data, 0, data.length);
                    buffer.flip();
                    codec.queueInputBuffer(inputIndex, 0, data.length, frameFlags * 1000L, inputFlags);
                }
                int outputIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outputIndex != MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && outputIndex >= 0) {
                    codec.releaseOutputBuffer(outputIndex, true);
                }
            }
        } catch (Exception e) {
            // The loop exits when the scrcpy session stops.
        }
    }

    private void stopScrcpy() {
        stopScrcpyRequested = true;
        scrcpyRunning = false;
        if (scrcpyControl != null && !scrcpyControl.isClosed()) {
            try {
                scrcpyControl.close();
            } catch (Exception ignored) {
            }
        }
        scrcpyControl = null;
        if (frameThread != null) {
            try {
                frameThread.join(3000L);
            } catch (InterruptedException ignored) {
            }
        }
        frameThread = null;
        if (scrcpyServer != null && !scrcpyServer.isClosed()) {
            try {
                scrcpyServer.close();
            } catch (Exception ignored) {
            }
        }
        scrcpyServer = null;
        releaseCodec();
    }

    private void releaseCodec() {
        if (codec != null) {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            try {
                codec.release();
            } catch (Exception ignored) {
            }
            codec = null;
        }
        synchronized (surfaceLock) {
            surfaceReady = false;
            Surface oldSurface = surface;
            surface = null;
            surfaceLock.notifyAll();
            if (oldSurface != null) {
                try {
                    oldSurface.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    @Override
    protected void onDestroy() {
        stopScrcpy();
        scrcpyControlWriter.shutdownNow();
        if (surfaceHolder != null) surfaceHolder.removeCallback(surfaceCallback);
        releaseCodec();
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
            sendBackKey();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
