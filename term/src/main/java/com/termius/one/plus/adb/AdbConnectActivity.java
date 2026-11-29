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

import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.termius.one.plus.Application;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;
import com.termius.one.plus.TermActivity;

import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Connect to an Android device over ADB/Wi-Fi without an external binary. */
public class AdbConnectActivity extends BaseActivity {

    private static final String PREFS_ADB = "adb_targets";
    private static final String KEY_SAVED_TARGETS = "saved_targets";
    private static final int MAX_SAVED_TARGETS = 10;
    private static final String REMOTE_MEDIA_DIR = "/sdcard/Movies/MiusOnePlus";

    private EditText hostField;
    private EditText portField;
    private TextView status;
    private ProgressBar progress;
    private TextView savedTitle;
    private LinearLayout savedList;
    private MaterialButton connectButton;
    private MaterialButton shellButton;
    private MaterialButton filesButton;
    private MaterialButton screenshotButton;
    private MaterialButton recordButton;
    private MaterialButton screenButton;

    private final List<String> savedTargets = new ArrayList<>();
    private AdbTarget connectedTarget;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_adb_connect);

        hostField = findViewById(R.id.adb_host);
        portField = findViewById(R.id.adb_port);
        status = findViewById(R.id.adb_status);
        progress = findViewById(R.id.adb_progress);
        savedTitle = findViewById(R.id.adb_saved_title);
        savedList = findViewById(R.id.adb_saved_list);
        connectButton = findViewById(R.id.adb_connect);
        shellButton = findViewById(R.id.adb_shell);
        filesButton = findViewById(R.id.adb_files);
        screenshotButton = findViewById(R.id.adb_screenshot);
        recordButton = findViewById(R.id.adb_record);
        screenButton = findViewById(R.id.adb_screen);

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        connectButton.setOnClickListener(v -> {
            AdbTarget target = readFields();
            if (target != null) startConnect(target);
        });
        shellButton.setOnClickListener(v -> openShell());
        filesButton.setOnClickListener(v ->
                startActivity(new Intent(this, AdbFileManagerActivity.class)));
        screenshotButton.setOnClickListener(v -> takeScreenshot());
        recordButton.setOnClickListener(v -> recordScreen());
        screenButton.setOnClickListener(v -> showScreenTools());

        loadSavedTargets();
        renderSavedTargets();

        if (AdbManager.getInstance().isConnected()) {
            connectedTarget = parseTarget(AdbManager.getInstance().target());
            status.setText(getString(R.string.adb_connected, AdbManager.getInstance().target()));
            setConnectedUi(true);
        }
    }

    private void startConnect(AdbTarget target) {
        String label = target.toString();
        setBusy(true, getString(R.string.adb_connecting, label));

        new Thread(() -> {
            String error = null;
            try {
                AdbManager.getInstance().connect(this, target.host, target.port);
            } catch (AdbException e) {
                error = e.getMessage();
            }
            final String failure = error;
            runOnUiThread(() -> {
                setBusy(false, null);
                if (failure == null) {
                    connectedTarget = target;
                    saveTarget(target);
                    renderSavedTargets();
                    status.setText(getString(R.string.adb_connected, label));
                    setConnectedUi(true);
                    Toast.makeText(this, getString(R.string.adb_connected, label),
                            Toast.LENGTH_SHORT).show();
                } else {
                    setConnectedUi(false);
                    status.setText(failure);
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show();
                }
            });
        }, "ADB connect").start();
    }

    /** Read and validate the host/port fields, including pasted "host:port". */
    private AdbTarget readFields() {
        String host = hostField.getText().toString().trim();
        String portText = portField.getText().toString().trim();
        if (host.isEmpty()) {
            hostField.setError(getString(R.string.adb_host_required));
            return null;
        }

        int colon = host.lastIndexOf(':');
        if (colon > 0 && colon == host.indexOf(':') && !host.startsWith("[")) {
            String maybePort = host.substring(colon + 1);
            if (maybePort.matches("\\d+")) {
                portText = maybePort;
                host = host.substring(0, colon);
            }
        }

        int port;
        try {
            port = portText.isEmpty() ? 5555 : Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (port < 1 || port > 65535) {
            portField.setError(getString(R.string.adb_port_invalid));
            return null;
        }

        hostField.setText(host);
        portField.setText(String.valueOf(port));
        hostField.setError(null);
        portField.setError(null);
        return new AdbTarget(host, port);
    }

    private static AdbTarget parseTarget(String value) {
        if (TextUtils.isEmpty(value)) return null;
        String text = value.trim();
        String host = text;
        String portText = null;
        int colon = text.lastIndexOf(':');
        if (colon > 0 && colon == text.indexOf(':') && !text.startsWith("[")) {
            host = text.substring(0, colon);
            portText = text.substring(colon + 1);
        }
        if (TextUtils.isEmpty(host)) return null;
        try {
            int port = TextUtils.isEmpty(portText) ? 5555 : Integer.parseInt(portText);
            if (port < 1 || port > 65535) return null;
            return new AdbTarget(host, port);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void loadSavedTargets() {
        savedTargets.clear();
        String stored = getSharedPreferences(PREFS_ADB, MODE_PRIVATE)
                .getString(KEY_SAVED_TARGETS, "");
        for (String line : stored.split("\\n")) {
            AdbTarget target = parseTarget(line);
            if (target != null && !savedTargets.contains(target.toString())) {
                savedTargets.add(target.toString());
            }
        }
    }

    private void storeSavedTargets() {
        getSharedPreferences(PREFS_ADB, MODE_PRIVATE).edit()
                .putString(KEY_SAVED_TARGETS, TextUtils.join("\n", savedTargets)).apply();
    }

    private void saveTarget(AdbTarget target) {
        String value = target.toString();
        savedTargets.remove(value);
        savedTargets.add(0, value);
        while (savedTargets.size() > MAX_SAVED_TARGETS) {
            savedTargets.remove(savedTargets.size() - 1);
        }
        storeSavedTargets();
    }

    private void removeSavedTarget(AdbTarget target) {
        savedTargets.remove(target.toString());
        storeSavedTargets();
        renderSavedTargets();
        Toast.makeText(this, getString(R.string.adb_saved_removed, target),
                Toast.LENGTH_SHORT).show();
    }

    private void renderSavedTargets() {
        savedList.removeAllViews();
        boolean hasTargets = !savedTargets.isEmpty();
        savedTitle.setVisibility(hasTargets ? View.VISIBLE : View.GONE);
        savedList.setVisibility(hasTargets ? View.VISIBLE : View.GONE);
        if (!hasTargets) return;

        for (String value : savedTargets) {
            final AdbTarget target = parseTarget(value);
            if (target == null) continue;
            View row = LayoutInflater.from(this).inflate(
                    R.layout.adb_saved_row, savedList, false);
            ((TextView) row.findViewById(R.id.adb_saved_target)).setText(target.toString());
            row.setOnClickListener(v -> {
                hostField.setText(target.host);
                portField.setText(String.valueOf(target.port));
                startConnect(target);
            });
            ImageButton remove = row.findViewById(R.id.adb_saved_delete);
            remove.setOnClickListener(v -> removeSavedTarget(target));
            savedList.addView(row);
        }
    }

    private void setConnectedUi(boolean connected) {
        int visibility = connected ? View.VISIBLE : View.GONE;
        shellButton.setVisibility(visibility);
        filesButton.setVisibility(visibility);
        findViewById(R.id.adb_tools_title).setVisibility(visibility);
        screenshotButton.setVisibility(visibility);
        recordButton.setVisibility(visibility);
        screenButton.setVisibility(visibility);
        boolean enabled = connected && !busy;
        shellButton.setEnabled(enabled);
        filesButton.setEnabled(enabled);
        screenshotButton.setEnabled(enabled);
        recordButton.setEnabled(enabled);
        screenButton.setEnabled(enabled);
    }

    private void setBusy(boolean value, String message) {
        busy = value;
        connectButton.setEnabled(!value);
        if (message != null) status.setText(message);
        setConnectedUi(AdbManager.getInstance().isConnected());
    }

    private void openShell() {
        AdbTarget target = connectedTarget;
        if (target == null) target = parseTarget(AdbManager.getInstance().target());
        if (target == null) return;
        Intent intent = new Intent(this, TermActivity.class);
        intent.setAction(Application.ACTION_OPEN_NEW_WINDOW);
        intent.putExtra(Application.ARGUMENT_SESSION_TITLE, "ADB " + target);
        intent.putExtra(Application.ARGUMENT_ADB_HOST, target.host);
        intent.putExtra(Application.ARGUMENT_ADB_PORT, target.port);
        startActivity(intent);
    }

    private void takeScreenshot() {
        runTool(getString(R.string.adb_screenshot), () -> {
            AdbClient client = AdbManager.getInstance().require();
            byte[] png = client.execBytes("screencap -p");
            if (png.length < 8 || png[0] != (byte) 0x89 || png[1] != 'P'
                    || png[2] != 'N' || png[3] != 'G') {
                throw new AdbException("Unexpected screenshot data from device");
            }
            return AdbMedia.saveScreenshot(this, png);
        }, path -> {
            String message = getString(R.string.adb_screenshot_done, path);
            status.setText(message);
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    private void recordScreen() {
        runTool(getString(R.string.adb_record_starting), () -> {
            AdbClient client = AdbManager.getInstance().require();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(new Date());
            String remote = REMOTE_MEDIA_DIR + "/record-" + stamp + ".mp4";
            client.mkdir(REMOTE_MEDIA_DIR);
            ByteArrayOutputStream video = new ByteArrayOutputStream();
            try {
                client.exec("screenrecord --time-limit 10 --bit-rate 8000000 "
                        + AdbClient.shellQuote(remote), 180000);
                try (AdbClient.SyncSession sync = client.openSync()) {
                    sync.receive(remote, video);
                }
            } finally {
                try {
                    client.delete(remote);
                } catch (Exception ignored) {
                }
            }
            return AdbMedia.saveVideo(this, video.toByteArray());
        }, path -> {
            String message = getString(R.string.adb_record_done, path);
            status.setText(message);
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    private void showScreenTools() {
        CharSequence[] labels = {
                getString(R.string.adb_screen_check),
                getString(R.string.adb_screen_wake),
                getString(R.string.adb_screen_sleep),
                getString(R.string.adb_screen_home),
                getString(R.string.adb_screen_unlock)
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.adb_screen)
                .setItems(labels, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            checkScreenState();
                            break;
                        case 1:
                            sendScreenKey(224, R.string.adb_screen_wake);
                            break;
                        case 2:
                            sendScreenKey(223, R.string.adb_screen_sleep);
                            break;
                        case 3:
                            sendScreenKey(3, R.string.adb_screen_home);
                            break;
                        default:
                            sendScreenKey(82, R.string.adb_screen_unlock);
                            break;
                    }
                })
                .show();
    }

    private void checkScreenState() {
        runTool(getString(R.string.adb_screen_check), () -> {
            AdbClient client = AdbManager.getInstance().require();
            String output = client.exec(
                    "dumpsys power | grep -E 'mWakefulness=|mScreenOn=|Display Power'");
            if (TextUtils.isEmpty(output.trim())) {
                output = client.exec("dumpsys display | grep -i 'mScreenState='");
            }
            String lower = output.toLowerCase(Locale.US);
            String summary;
            if (lower.contains("mawakefulness=awake") || lower.contains("mscreenon=true")
                    || lower.contains("mscreenstate=on")) {
                summary = "Screen: ON";
            } else if (lower.contains("mawakefulness=asleep") || lower.contains("mscreenon=false")
                    || lower.contains("mscreenstate=off")) {
                summary = "Screen: OFF";
            } else {
                summary = "Screen: unknown";
            }
            return TextUtils.isEmpty(output.trim())
                    ? getString(R.string.adb_screen_unknown)
                    : summary + "\n\n" + output.trim();
        }, result -> new AlertDialog.Builder(this)
                .setTitle(R.string.adb_screen_state)
                .setMessage(result)
                .setPositiveButton(android.R.string.ok, null)
                .show());
    }

    private void sendScreenKey(int keyCode, int labelRes) {
        String label = getString(labelRes);
        runTool(label, () -> {
            AdbManager.getInstance().require().exec("input keyevent " + keyCode);
            return getString(R.string.adb_screen_done, label);
        }, result -> {
            status.setText(result);
            Toast.makeText(this, result, Toast.LENGTH_SHORT).show();
        });
    }

    private void runTool(String message, ToolWork work, ToolDone done) {
        if (!AdbManager.getInstance().isConnected()) {
            Toast.makeText(this, R.string.adb_host_required, Toast.LENGTH_LONG).show();
            return;
        }
        setBusy(true, message);
        new Thread(() -> {
            String result = null;
            String error = null;
            try {
                result = work.run();
            } catch (Exception e) {
                error = e.getMessage();
                if (TextUtils.isEmpty(error)) error = e.getClass().getSimpleName();
            }
            final String value = result;
            final String failure = error;
            runOnUiThread(() -> {
                setBusy(false, null);
                if (failure == null) {
                    if (value != null) done.accept(value);
                } else {
                    status.setText(failure);
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show();
                }
            });
        }, "ADB tool").start();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // The connection is shared with the file manager; it is closed when the
        // process exits or when the user connects to a different target.
    }

    private interface ToolWork {
        String run() throws Exception;
    }

    private interface ToolDone {
        void accept(String value);
    }

    private static final class AdbTarget {
        final String host;
        final int port;

        AdbTarget(String host, int port) {
            this.host = host;
            this.port = port;
        }

        @Override
        public String toString() {
            return host + ":" + port;
        }
    }
}
