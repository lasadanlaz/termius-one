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
import android.view.View;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.termius.one.plus.Application;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;
import com.termius.one.plus.TermActivity;

/** Connect to an Android device over ADB/Wi-Fi without an external binary. */
public class AdbConnectActivity extends BaseActivity {

    private EditText hostField;
    private EditText portField;
    private TextView status;
    private ProgressBar progress;
    private MaterialButton connectButton;
    private MaterialButton shellButton;
    private MaterialButton filesButton;

    private String connectedHost;
    private int connectedPort;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_adb_connect);

        hostField = findViewById(R.id.adb_host);
        portField = findViewById(R.id.adb_port);
        status = findViewById(R.id.adb_status);
        progress = findViewById(R.id.adb_progress);
        connectButton = findViewById(R.id.adb_connect);
        shellButton = findViewById(R.id.adb_shell);
        filesButton = findViewById(R.id.adb_files);

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        connectButton.setOnClickListener(v -> startConnect());
        shellButton.setOnClickListener(v -> openShell());
        filesButton.setOnClickListener(v ->
                startActivity(new Intent(this, AdbFileManagerActivity.class)));

        if (AdbManager.getInstance().isConnected()) {
            String target = AdbManager.getInstance().target();
            status.setText(getString(R.string.adb_connected, target));
            shellButton.setVisibility(View.VISIBLE);
            filesButton.setVisibility(View.VISIBLE);
        }
    }

    private void startConnect() {
        String host = hostField.getText().toString().trim();
        String portText = portField.getText().toString().trim();
        if (host.isEmpty()) {
            hostField.setError(getString(R.string.adb_host_required));
            return;
        }

        // Allow pasting "192.168.1.10:5555" into the host field.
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
            return;
        }

        String target = host + ":" + port;
        setBusy(true, getString(R.string.adb_connecting, target));

        final String finalHost = host;
        final int finalPort = port;
        new Thread(() -> {
            String error = null;
            try {
                AdbManager.getInstance().connect(this, finalHost, finalPort);
            } catch (AdbException e) {
                error = e.getMessage();
            }
            final String result = error;
            runOnUiThread(() -> {
                setBusy(false, null);
                if (result == null) {
                    connectedHost = finalHost;
                    connectedPort = finalPort;
                    status.setText(getString(R.string.adb_connected, target));
                    shellButton.setVisibility(View.VISIBLE);
                    filesButton.setVisibility(View.VISIBLE);
                    Toast.makeText(this, getString(R.string.adb_connected, target), Toast.LENGTH_SHORT).show();
                } else {
                    status.setText(result);
                    shellButton.setVisibility(View.GONE);
                    filesButton.setVisibility(View.GONE);
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                }
            });
        }, "ADB connect").start();
    }

    private void setBusy(boolean busy, String message) {
        connectButton.setEnabled(!busy);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (message != null) status.setText(message);
    }

    private void openShell() {
        String host = connectedHost;
        if (TextUtils.isEmpty(host)) {
            String target = AdbManager.getInstance().target();
            if (target == null) return;
            int colon = target.lastIndexOf(':');
            host = target.substring(0, colon);
            connectedPort = Integer.parseInt(target.substring(colon + 1));
        }
        Intent intent = new Intent(this, TermActivity.class);
        intent.setAction(Application.ACTION_OPEN_NEW_WINDOW);
        intent.putExtra(Application.ARGUMENT_SESSION_TITLE, "ADB " + host + ":" + connectedPort);
        intent.putExtra(Application.ARGUMENT_ADB_HOST, host);
        intent.putExtra(Application.ARGUMENT_ADB_PORT, connectedPort);
        startActivity(intent);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // The connection is shared with the file manager; it is closed when the
        // process exits or when the user connects to a different target.
    }
}
