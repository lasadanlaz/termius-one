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

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Live view of the ADB target screen.
 *
 * <p>Frames are pulled with {@code screencap -p} on a background thread and decoded
 * locally.  The settings sheet has a checkbox that wakes or sleeps the target
 * display, and the overflow menu keeps the older screen helpers (state, home,
 * unlock).</p>
 */
public class AdbScreenActivity extends BaseActivity {

    private static final long FRAME_INTERVAL_MS = 1000L;
    private static final long FRAME_TIMEOUT_MS = 20000L;
    private static final SimpleDateFormat TIME_FORMAT =
            new SimpleDateFormat("HH:mm:ss", Locale.US);

    private ImageView screenImage;
    private ProgressBar progress;
    private TextView status;
    private MaterialButton refreshButton;
    private MaterialButton settingsButton;

    private final ScheduledExecutorService frames = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "ADB screen frames");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService commands = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "ADB screen commands");
        thread.setDaemon(true);
        return thread;
    });

    private ScheduledFuture<?> frameTask;
    private Bitmap displayed;
    private volatile boolean targetScreenOn = true;
    private volatile boolean suppressPowerCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_adb_screen);

        screenImage = findViewById(R.id.adb_screen_image);
        progress = findViewById(R.id.adb_screen_progress);
        status = findViewById(R.id.adb_screen_status);
        refreshButton = findViewById(R.id.adb_screen_refresh);
        settingsButton = findViewById(R.id.adb_screen_settings);

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        refreshButton.setOnClickListener(v -> refreshFrame());
        settingsButton.setOnClickListener(v -> showSettings());

        if (!AdbManager.getInstance().isConnected()) {
            status.setText(R.string.adb_host_required);
            refreshButton.setEnabled(false);
            settingsButton.setEnabled(false);
            return;
        }
        progress.setVisibility(View.VISIBLE);
        detectScreenState();
        startLive();
    }

    private void startLive() {
        if (frameTask != null) return;
        frameTask = frames.scheduleWithFixedDelay(
                this::captureFrame, 0, FRAME_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void refreshFrame() {
        if (!AdbManager.getInstance().isConnected()) {
            status.setText(R.string.adb_host_required);
            return;
        }
        progress.setVisibility(View.VISIBLE);
        frames.submit(this::captureFrame);
    }

    private void captureFrame() {
        if (isFinishing() || isDestroyed()) return;
        if (!AdbManager.getInstance().isConnected()) {
            postStatus(getString(R.string.adb_host_required));
            return;
        }
        try {
            byte[] png = normalizeNewlines(
                    AdbManager.getInstance().require().execBytes("screencap -p", FRAME_TIMEOUT_MS));
            Bitmap bitmap = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bitmap == null) {
                throw new AdbException("Unexpected screenshot data from device");
            }
            final String stamp = TIME_FORMAT.format(new Date());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    bitmap.recycle();
                    return;
                }
                Bitmap previous = displayed;
                screenImage.setImageBitmap(bitmap);
                displayed = bitmap;
                if (previous != null && previous != bitmap) previous.recycle();
                progress.setVisibility(View.GONE);
                status.setText(getString(R.string.adb_screen_live_at, stamp));
            });
        } catch (Exception e) {
            String message = e.getMessage();
            if (TextUtils.isEmpty(message)) message = e.getClass().getSimpleName();
            postStatus(message);
        }
    }

    private void postStatus(String message) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            progress.setVisibility(View.GONE);
            status.setText(message);
        });
    }

    private void showSettings() {
        View content = LayoutInflater.from(this)
                .inflate(R.layout.dialog_adb_screen_settings, null, false);
        final CheckBox power = content.findViewById(R.id.adb_screen_power);
        power.setChecked(targetScreenOn);
        power.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressPowerCallback || isChecked == targetScreenOn) return;
            setTargetScreen(isChecked, power);
        });
        new AlertDialog.Builder(this)
                .setTitle(R.string.adb_screen_settings)
                .setView(content)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** Wake (224) or sleep (223) the target display. */
    private void setTargetScreen(final boolean on, final CheckBox box) {
        final int keyCode = on ? 224 : 223;
        final String label = getString(on
                ? R.string.adb_screen_wake : R.string.adb_screen_sleep);
        status.setText(label + "…");
        commands.execute(() -> {
            String error = null;
            try {
                AdbManager.getInstance().require().exec("input keyevent " + keyCode);
            } catch (Exception e) {
                error = e.getMessage();
                if (TextUtils.isEmpty(error)) error = e.getClass().getSimpleName();
            }
            final String failure = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (failure == null) {
                    targetScreenOn = on;
                    String done = getString(R.string.adb_screen_done, label);
                    status.setText(done);
                    Toast.makeText(this, done, Toast.LENGTH_SHORT).show();
                } else {
                    suppressPowerCallback = true;
                    box.setChecked(!on);
                    suppressPowerCallback = false;
                    status.setText(failure);
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void detectScreenState() {
        commands.execute(() -> {
            try {
                String output = AdbManager.getInstance().require().exec(
                        "dumpsys power | grep -E 'mWakefulness=|mScreenOn='");
                String lower = output.toLowerCase(Locale.US);
                boolean on = true;
                if (lower.contains("mawakefulness=asleep") || lower.contains("mscreenon=false")) {
                    on = false;
                } else if (lower.contains("mawakefulness=awake")
                        || lower.contains("mscreenon=true")) {
                    on = true;
                }
                final boolean value = on;
                runOnUiThread(() -> targetScreenOn = value);
            } catch (Exception ignored) {
                // Keep the default (on) when the target does not report state.
            }
        });
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.adb_screen, menu);
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.adb_screen_action_state) {
            checkScreenState();
            return true;
        }
        if (id == R.id.adb_screen_action_home) {
            sendScreenKey(3, R.string.adb_screen_home);
            return true;
        }
        if (id == R.id.adb_screen_action_unlock) {
            sendScreenKey(82, R.string.adb_screen_unlock);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void checkScreenState() {
        commands.execute(() -> {
            String result;
            try {
                String output = AdbManager.getInstance().require().exec(
                        "dumpsys power | grep -E 'mWakefulness=|mScreenOn=|Display Power'");
                if (TextUtils.isEmpty(output.trim())) {
                    output = AdbManager.getInstance().require()
                            .exec("dumpsys display | grep -i 'mScreenState='");
                }
                String lower = output.toLowerCase(Locale.US);
                String summary;
                if (lower.contains("mawakefulness=awake") || lower.contains("mscreenon=true")
                        || lower.contains("mscreenstate=on")) {
                    summary = "Screen: ON";
                } else if (lower.contains("mawakefulness=asleep")
                        || lower.contains("mscreenon=false")
                        || lower.contains("mscreenstate=off")) {
                    summary = "Screen: OFF";
                } else {
                    summary = "Screen: unknown";
                }
                result = TextUtils.isEmpty(output.trim())
                        ? getString(R.string.adb_screen_unknown)
                        : summary + "\n\n" + output.trim();
            } catch (Exception e) {
                result = e.getMessage();
                if (TextUtils.isEmpty(result)) result = e.getClass().getSimpleName();
            }
            final String message = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this)
                        .setTitle(R.string.adb_screen_state)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        });
    }

    private void sendScreenKey(final int keyCode, final int labelRes) {
        final String label = getString(labelRes);
        status.setText(label + "…");
        commands.execute(() -> {
            String error = null;
            try {
                AdbManager.getInstance().require().exec("input keyevent " + keyCode);
            } catch (Exception e) {
                error = e.getMessage();
                if (TextUtils.isEmpty(error)) error = e.getClass().getSimpleName();
            }
            final String failure = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (failure == null) {
                    String done = getString(R.string.adb_screen_done, label);
                    status.setText(done);
                    Toast.makeText(this, done, Toast.LENGTH_SHORT).show();
                } else {
                    status.setText(failure);
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    /** ADB shell channels may translate LF to CRLF; drop only CRs that precede LF. */
    private static byte[] normalizeNewlines(byte[] raw) {
        int removed = 0;
        for (int i = 0; i + 1 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n') removed++;
        }
        if (removed == 0) return raw;
        byte[] clean = new byte[raw.length - removed];
        int out = 0;
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == '\r' && i + 1 < raw.length && raw[i + 1] == '\n') continue;
            clean[out++] = raw[i];
        }
        return clean;
    }

    @Override
    protected void onDestroy() {
        if (frameTask != null) frameTask.cancel(true);
        frames.shutdownNow();
        commands.shutdownNow();
        if (displayed != null && !displayed.isRecycled()) displayed.recycle();
        displayed = null;
        super.onDestroy();
    }
}
