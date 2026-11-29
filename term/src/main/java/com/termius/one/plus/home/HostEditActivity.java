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

package com.termius.one.plus.home;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;

/** Create or edit a saved host. */
public class HostEditActivity extends BaseActivity {

    public static final String EXTRA_HOST_ID = "com.termius.one.plus.home.HOST_ID";

    private Host host;
    private boolean isNew;

    private EditText label;
    private EditText address;
    private EditText port;
    private EditText command;
    private CheckBox local;
    private TextView preview;
    private MaterialButton delete;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_host_edit);

        String hostId = getIntent().getStringExtra(EXTRA_HOST_ID);
        host = HostStore.find(this, hostId);
        isNew = host == null;
        if (host == null) host = new Host();

        label = findViewById(R.id.edit_label);
        address = findViewById(R.id.edit_address);
        port = findViewById(R.id.edit_port);
        command = findViewById(R.id.edit_command);
        local = findViewById(R.id.edit_local);
        preview = findViewById(R.id.edit_preview);
        delete = findViewById(R.id.edit_delete);

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle(isNew ? R.string.host_editor_new_title : R.string.host_editor_edit_title);
        toolbar.setNavigationOnClickListener(v -> finish());

        label.setText(host.label);
        address.setText(host.address);
        port.setText(host.port > 0 ? String.valueOf(host.port) : "");
        command.setText(host.command);
        local.setChecked(host.local);

        delete.setVisibility(isNew ? View.GONE : View.VISIBLE);
        delete.setOnClickListener(v -> confirmDelete());

        TextWatcher watcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updatePreview();
            }
        };
        address.addTextChangedListener(watcher);
        port.addTextChangedListener(watcher);
        command.addTextChangedListener(watcher);
        local.setOnCheckedChangeListener((buttonView, checked) -> {
            address.setEnabled(!checked);
            port.setEnabled(!checked);
            command.setEnabled(!checked);
            updatePreview();
        });

        findViewById(R.id.edit_save).setOnClickListener(v -> save());

        updatePreview();
    }

    private void updatePreview() {
        Host draft = readForm();
        preview.setText(draft.previewText());
    }

    private Host readForm() {
        Host draft = new Host();
        draft.id = host.id;
        draft.label = text(label);
        draft.address = text(address);
        draft.command = text(command);
        draft.local = local.isChecked();
        draft.port = parsePort(text(port));
        return draft;
    }

    private void save() {
        Host draft = readForm();
        if (!draft.local
                && TextUtils.isEmpty(draft.address)
                && TextUtils.isEmpty(draft.command)) {
            address.requestFocus();
            Toast.makeText(this, R.string.host_editor_address_required, Toast.LENGTH_SHORT).show();
            return;
        }

        String rawPort = text(port);
        if (!draft.local && !TextUtils.isEmpty(rawPort) && parsePort(rawPort) <= 0) {
            port.requestFocus();
            Toast.makeText(this, R.string.host_editor_port_invalid, Toast.LENGTH_SHORT).show();
            return;
        }

        if (TextUtils.isEmpty(draft.label)) {
            draft.label = !TextUtils.isEmpty(draft.address)
                    ? draft.address
                    : getString(R.string.host_editor_local_shell);
        }

        HostStore.addOrUpdate(this, draft);
        finish();
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.host_delete_title)
                .setMessage(getString(R.string.host_delete_message, host.displayLabel()))
                .setPositiveButton(R.string.host_menu_delete, (dialog, which) -> {
                    HostStore.delete(this, host.id);
                    finish();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static String text(EditText edit) {
        return edit.getText() == null ? "" : edit.getText().toString().trim();
    }

    private static int parsePort(String value) {
        if (TextUtils.isEmpty(value)) return Host.DEFAULT_PORT;
        try {
            int parsed = Integer.parseInt(value);
            return (parsed > 0 && parsed <= 65535) ? parsed : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
