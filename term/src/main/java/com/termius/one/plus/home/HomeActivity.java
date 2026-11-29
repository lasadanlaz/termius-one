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

import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;

import com.termius.one.plus.Application;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;
import com.termius.one.plus.TermActivity;
import com.termius.one.plus.TermPreferencesActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * Termius-style home screen: saved hosts, quick connect and a bottom
 * navigation bar.
 */
public class HomeActivity extends BaseActivity implements HostAdapter.Listener {

    private static final int MENU_CONNECT = 1;
    private static final int MENU_EDIT = 2;
    private static final int MENU_DELETE = 3;

    private final List<Host> allHosts = new ArrayList<>();
    private final List<Host> visibleHosts = new ArrayList<>();

    private HostAdapter adapter;
    private ListView listView;
    private EditText search;
    private ImageButton clear;
    private TextView count;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        listView = findViewById(R.id.home_list);
        search = findViewById(R.id.home_search);
        clear = findViewById(R.id.home_clear);
        count = findViewById(R.id.home_count);
        View empty = findViewById(R.id.home_empty);

        adapter = new HostAdapter(this, this);
        listView.setAdapter(adapter);
        listView.setEmptyView(empty);

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                applyFilter(s.toString());
            }
        });

        search.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO) {
                quickConnect(search.getText().toString());
                return true;
            }
            return false;
        });

        clear.setOnClickListener(v -> search.setText(""));

        View.OnClickListener newHost = v -> startActivity(new Intent(this, HostEditActivity.class));
        findViewById(R.id.home_add).setOnClickListener(newHost);
        findViewById(R.id.home_empty_add).setOnClickListener(newHost);

        findViewById(R.id.home_settings).setOnClickListener(v -> openPreferences());
        findViewById(R.id.nav_settings).setOnClickListener(v -> openPreferences());
        findViewById(R.id.nav_terminal).setOnClickListener(v -> openLocalShell());
        findViewById(R.id.nav_hosts).setOnClickListener(v -> listView.smoothScrollToPosition(0));
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        allHosts.clear();
        allHosts.addAll(HostStore.load(this));
        applyFilter(search == null ? "" : search.getText().toString());
    }

    private void applyFilter(String query) {
        visibleHosts.clear();
        String q = query == null ? "" : query.trim().toLowerCase();
        for (Host host : allHosts) {
            if (q.isEmpty()
                    || contains(host.displayLabel(), q)
                    || contains(host.address, q)
                    || contains(host.subtitle(), q)) {
                visibleHosts.add(host);
            }
        }
        adapter.setHosts(visibleHosts);

        int size = allHosts.size();
        count.setText(size == 1 ? "1 host" : size + " hosts");
    }

    private static boolean contains(String value, String query) {
        return value != null && value.toLowerCase().contains(query);
    }

    @Override
    public void onHostClick(Host host) {
        connect(host);
    }

    @Override
    public void onHostMenu(Host host, View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        popup.getMenu().add(0, MENU_CONNECT, 0, R.string.host_menu_connect);
        popup.getMenu().add(0, MENU_EDIT, 1, R.string.host_menu_edit);
        popup.getMenu().add(0, MENU_DELETE, 2, R.string.host_menu_delete);
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case MENU_CONNECT:
                    connect(host);
                    return true;
                case MENU_EDIT:
                    editHost(host);
                    return true;
                case MENU_DELETE:
                    confirmDelete(host);
                    return true;
                default:
                    return false;
            }
        });
        popup.show();
    }

    private void editHost(Host host) {
        Intent intent = new Intent(this, HostEditActivity.class);
        intent.putExtra(HostEditActivity.EXTRA_HOST_ID, host.id);
        startActivity(intent);
    }

    private void confirmDelete(Host host) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.host_delete_title)
                .setMessage(getString(R.string.host_delete_message, host.displayLabel()))
                .setPositiveButton(R.string.host_menu_delete, (dialog, which) -> {
                    HostStore.delete(this, host.id);
                    reload();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void connect(Host host) {
        hideKeyboard();
        Intent intent = new Intent(this, TermActivity.class);
        intent.setAction(Application.ACTION_OPEN_NEW_WINDOW);
        String command = host.buildCommand();
        if (!TextUtils.isEmpty(command)) {
            intent.putExtra(Application.ARGUMENT_INITIAL_COMMAND, command);
        }
        intent.putExtra(Application.ARGUMENT_SESSION_TITLE, host.displayLabel());
        startActivity(intent);
    }

    private void openLocalShell() {
        connect(Host.localShell());
    }

    private void quickConnect(String raw) {
        String query = raw == null ? "" : raw.trim();
        if (query.isEmpty()) {
            openLocalShell();
            return;
        }

        Host host = new Host();
        if (query.contains(" ")) {
            host.label = query;
            host.command = query;
        } else {
            host.label = query;
            host.address = query;
        }
        connect(host);
    }

    private void openPreferences() {
        startActivity(new Intent(this, TermPreferencesActivity.class));
    }

    private void hideKeyboard() {
        InputMethodManager imm =
                (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        View focus = getCurrentFocus();
        if (imm != null && focus != null) {
            imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }
}
