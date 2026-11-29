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
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** List, upload, download, create and delete files on an ADB target. */
public class AdbFileManagerActivity extends BaseActivity {

    private static final int REQUEST_UPLOAD = 1;
    private static final int REQUEST_DOWNLOAD = 2;
    private static final int MODE_REGULAR_FILE = 0100644;

    private final List<AdbFile> entries = new ArrayList<>();
    private final Set<String> markedPaths = new LinkedHashSet<>();

    private EditText pathField;
    private ListView listView;
    private TextView empty;
    private TextView status;
    private ProgressBar progress;
    private ImageButton upButton;
    private ImageButton goButton;
    private MaterialButton refreshButton;
    private MaterialButton newFolderButton;
    private MaterialButton uploadButton;
    private MaterialButton downloadButton;
    private MaterialButton markAllButton;
    private MaterialButton clearMarksButton;
    private MaterialButton deleteMarkedButton;

    private FileAdapter adapter;
    private AdbFile selected;
    private AdbFile pendingDownload;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_adb_files);

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        pathField = findViewById(R.id.adb_path);
        listView = findViewById(R.id.adb_file_list);
        empty = findViewById(R.id.adb_files_empty);
        status = findViewById(R.id.adb_file_status);
        progress = findViewById(R.id.adb_file_progress);
        upButton = findViewById(R.id.adb_up);
        goButton = findViewById(R.id.adb_go);
        refreshButton = findViewById(R.id.adb_refresh);
        newFolderButton = findViewById(R.id.adb_new_folder);
        uploadButton = findViewById(R.id.adb_upload);
        downloadButton = findViewById(R.id.adb_download);
        markAllButton = findViewById(R.id.adb_mark_all);
        clearMarksButton = findViewById(R.id.adb_clear_marks);
        deleteMarkedButton = findViewById(R.id.adb_delete_marked);

        pathField.setText("/sdcard");
        adapter = new FileAdapter();
        listView.setAdapter(adapter);
        listView.setEmptyView(empty);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            AdbFile file = entries.get(position);
            if (file.isDirectory()) {
                pathField.setText(file.path);
                refresh();
            } else {
                selected = file;
                status.setText(getString(R.string.adb_files_selected, file.name));
            }
        });
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            AdbFile file = entries.get(position);
            selected = file;
            if (markedPaths.contains(file.path)) {
                confirmDeleteMarked();
            } else {
                showFileActions(file);
            }
            return true;
        });

        upButton.setOnClickListener(v -> {
            pathField.setText(parentOf(currentPath()));
            refresh();
        });
        goButton.setOnClickListener(v -> refresh());
        refreshButton.setOnClickListener(v -> refresh());
        newFolderButton.setOnClickListener(v -> promptNewFolder());
        uploadButton.setOnClickListener(v -> pickUpload());
        downloadButton.setOnClickListener(v -> pickDownloadFolder());
        markAllButton.setOnClickListener(v -> markAll());
        clearMarksButton.setOnClickListener(v -> clearMarks());
        deleteMarkedButton.setOnClickListener(v -> confirmDeleteMarked());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!AdbManager.getInstance().isConnected()) {
            status.setText(R.string.adb_host_required);
            Toast.makeText(this, R.string.adb_host_required, Toast.LENGTH_LONG).show();
            return;
        }
        refresh();
    }

    private String currentPath() {
        String path = pathField.getText().toString().trim();
        return path.isEmpty() ? "/" : path;
    }

    private static String parentOf(String path) {
        String clean = path.endsWith("/") && path.length() > 1
                ? path.substring(0, path.length() - 1) : path;
        int slash = clean.lastIndexOf('/');
        if (slash <= 0) return "/";
        return clean.substring(0, slash);
    }

    private void refresh() {
        final String path = currentPath();
        runBackground(getString(R.string.adb_files_loaded, 0, path), () -> {
            AdbClient client = AdbManager.getInstance().require();
            try (AdbClient.SyncSession sync = client.openSync()) {
                return sync.list(path);
            }
        }, result -> {
            @SuppressWarnings("unchecked")
            List<AdbFile> files = (List<AdbFile>) result;
            // Keep folders above files; sort each group alphabetically.
            Collections.sort(files, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) {
                    return a.isDirectory() ? -1 : 1;
                }
                return a.name.compareToIgnoreCase(b.name);
            });
            entries.clear();
            entries.addAll(files);
            markedPaths.clear();
            adapter.notifyDataSetChanged();
            selected = null;
            status.setText(getString(R.string.adb_files_loaded, files.size(), path));
        });
    }

    private void promptNewFolder() {
        EditText input = new EditText(this);
        input.setHint(R.string.adb_files_new_folder_hint);
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.adb_files_new_folder)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    String remote = AdbFile.join(currentPath(), name);
                    runBackground(getString(R.string.adb_files_creating, name), () -> {
                        AdbManager.getInstance().require().mkdir(remote);
                        return null;
                    }, ignored -> {
                        status.setText(getString(R.string.adb_files_created, name));
                        refresh();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showFileActions(AdbFile file) {
        int[] actions = file.isDirectory()
                ? new int[]{R.string.adb_files_action_delete}
                : new int[]{R.string.adb_files_action_download, R.string.adb_files_action_delete};
        CharSequence[] labels = new CharSequence[actions.length];
        for (int i = 0; i < actions.length; i++) labels[i] = getString(actions[i]);
        new AlertDialog.Builder(this)
                .setTitle(file.name)
                .setItems(labels, (dialog, which) -> {
                    if (actions[which] == R.string.adb_files_action_download) {
                        pendingDownload = file;
                        pickDownloadFolder();
                    } else {
                        confirmDelete(file);
                    }
                })
                .show();
    }

    private void confirmDelete(AdbFile file) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.adb_files_delete)
                .setMessage(file.path)
                .setPositiveButton(R.string.adb_files_delete, (dialog, which) -> {
                    String name = file.name;
                    String remote = file.path;
                    runBackground(getString(R.string.adb_files_deleting, name), () -> {
                        AdbManager.getInstance().require().delete(remote);
                        return null;
                    }, ignored -> {
                        status.setText(getString(R.string.adb_files_delete_done, name));
                        refresh();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleMark(AdbFile file, boolean marked) {
        if (marked) {
            markedPaths.add(file.path);
        } else {
            markedPaths.remove(file.path);
        }
        updateMarkStatus();
    }

    private void markAll() {
        if (entries.isEmpty()) return;
        for (AdbFile file : entries) markedPaths.add(file.path);
        adapter.notifyDataSetChanged();
        String message = getString(R.string.adb_files_mark_all_done, markedPaths.size());
        status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void clearMarks() {
        if (markedPaths.isEmpty()) return;
        markedPaths.clear();
        adapter.notifyDataSetChanged();
        updateMarkStatus();
    }

    private void updateMarkStatus() {
        if (!markedPaths.isEmpty()) {
            status.setText(getString(R.string.adb_files_marked, markedPaths.size()));
        }
    }

    private void confirmDeleteMarked() {
        if (markedPaths.isEmpty()) {
            status.setText(R.string.adb_files_mark);
            return;
        }
        final List<String> targets = new ArrayList<>(markedPaths);
        new AlertDialog.Builder(this)
                .setTitle(R.string.adb_files_delete_marked_title)
                .setMessage(getString(R.string.adb_files_delete_marked_message, targets.size()))
                .setPositiveButton(R.string.adb_files_delete_marked, (dialog, which) ->
                        runBackground(getString(R.string.adb_files_deleting, targets.size()), () -> {
                            AdbManager.getInstance().require().deleteAll(targets);
                            return null;
                        }, ignored -> {
                            int count = targets.size();
                            markedPaths.clear();
                            status.setText(getString(R.string.adb_files_delete_marked_done, count));
                            refresh();
                        }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickUpload() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQUEST_UPLOAD);
    }

    private void pickDownloadFolder() {
        if (selected == null && pendingDownload == null) {
            status.setText(R.string.adb_files_action_download);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(intent, REQUEST_DOWNLOAD);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        if (requestCode == REQUEST_UPLOAD) {
            String name = documentName(uri);
            if (TextUtils.isEmpty(name)) return;
            String remote = AdbFile.join(currentPath(), name);
            runBackground(getString(R.string.adb_files_uploading, name), () -> {
                AdbClient client = AdbManager.getInstance().require();
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new AdbException("Cannot open selected file");
                    try (AdbClient.SyncSession sync = client.openSync()) {
                        sync.send(remote, MODE_REGULAR_FILE, System.currentTimeMillis() / 1000L, in);
                    }
                }
                return null;
            }, ignored -> {
                status.setText(getString(R.string.adb_files_upload_done, name));
                refresh();
            });
        } else if (requestCode == REQUEST_DOWNLOAD) {
            AdbFile file = pendingDownload != null ? pendingDownload : selected;
            if (file == null || file.isDirectory()) return;
            pendingDownload = null;
            final AdbFile target = file;
            runBackground(getString(R.string.adb_files_downloading, file.name), () -> {
                AdbClient client = AdbManager.getInstance().require();
                Uri document = DocumentsContract.createDocument(
                        getContentResolver(), uri, "application/octet-stream", target.name);
                if (document == null) throw new AdbException("Cannot create local file");
                try (OutputStream out = getContentResolver().openOutputStream(document)) {
                    if (out == null) throw new AdbException("Cannot write local file");
                    try (AdbClient.SyncSession sync = client.openSync()) {
                        sync.receive(target.path, out);
                    }
                }
                return null;
            }, ignored -> status.setText(getString(R.string.adb_files_download_done, target.name)));
        }
    }

    private String documentName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (!TextUtils.isEmpty(name)) return name;
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? null : last.replaceAll("^\\d+[-:]", "");
    }

    /** Run one ADB operation off the UI thread and publish the result. */
    private void runBackground(String message, Work work, OnDone onDone) {
        if (busy) return;
        busy = true;
        progress.setVisibility(View.VISIBLE);
        status.setText(message);
        setControlsEnabled(false);

        new Thread(() -> {
            Object result = null;
            String error = null;
            try {
                result = work.run();
            } catch (Exception e) {
                error = e.getMessage();
                if (TextUtils.isEmpty(error)) error = e.getClass().getSimpleName();
            }
            final Object value = result;
            final String failure = error;
            runOnUiThread(() -> {
                busy = false;
                progress.setVisibility(View.GONE);
                setControlsEnabled(true);
                if (failure == null) {
                    if (onDone != null) onDone.accept(value);
                } else {
                    status.setText(failure);
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show();
                }
            });
        }, "ADB files").start();
    }

    private void setControlsEnabled(boolean enabled) {
        upButton.setEnabled(enabled);
        goButton.setEnabled(enabled);
        refreshButton.setEnabled(enabled);
        newFolderButton.setEnabled(enabled);
        uploadButton.setEnabled(enabled);
        downloadButton.setEnabled(enabled);
        markAllButton.setEnabled(enabled);
        clearMarksButton.setEnabled(enabled);
        deleteMarkedButton.setEnabled(enabled);
    }

    private interface Work {
        Object run() throws Exception;
    }

    private interface OnDone {
        void accept(Object value);
    }

    private final class FileAdapter extends ArrayAdapter<AdbFile> {
        FileAdapter() {
            super(AdbFileManagerActivity.this, R.layout.adb_file_row, R.id.adb_row_name, entries);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View view = super.getView(position, convertView, parent);
            AdbFile file = getItem(position);
            CheckBox mark = view.findViewById(R.id.adb_row_mark);
            mark.setOnCheckedChangeListener(null);
            mark.setChecked(markedPaths.contains(file.path));
            mark.setOnCheckedChangeListener((button, checked) -> toggleMark(file, checked));
            ((TextView) view.findViewById(R.id.adb_row_kind)).setText(
                    file.isDirectory() ? R.string.adb_files_dir : R.string.adb_files_file);
            TextView size = view.findViewById(R.id.adb_row_size);
            size.setText(file.isDirectory() ? "" : humanSize(file.size));
            return view;
        }
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        if (bytes < 1024 * 1024 * 1024) return (bytes / (1024 * 1024)) + " MB";
        return (bytes / (1024 * 1024 * 1024)) + " GB";
    }
}
