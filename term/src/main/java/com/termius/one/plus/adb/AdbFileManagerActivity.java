/*
 * Copyright (C) 2026 TermOne Plus contributors.  All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.termius.one.plus.adb;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SearchView;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.FileProvider;

import com.google.android.material.button.MaterialButton;
import com.termius.one.plus.BaseActivity;
import com.termius.one.plus.R;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Material Files-style file manager for an ADB target.
 *
 * <p>Folder navigation, multi-select (checkbox = mark for deletion), copy/cut/paste,
 * rename, properties, search, sorting and upload/download all run over the embedded
 * ADB connection.  The implementation deliberately uses plain Android widgets so it
 * stays compatible with the project's older Android Gradle plugin.</p>
 */
public class AdbFileManagerActivity extends BaseActivity {

    private static final int REQUEST_UPLOAD = 1;
    private static final int REQUEST_DOWNLOAD = 2;
    private static final int MODE_REGULAR_FILE = 0100644;

    private static final int SORT_NAME = 0;
    private static final int SORT_SIZE = 1;
    private static final int SORT_MODIFIED = 2;
    private static final int SORT_TYPE = 3;

    private static final SimpleDateFormat DATE_FORMAT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);

    private final List<AdbFile> allEntries = new ArrayList<>();
    private final List<AdbFile> entries = new ArrayList<>();
    private final Set<String> markedPaths = new LinkedHashSet<>();
    private final List<String> clipboardPaths = new ArrayList<>();
    private final List<AdbFile> pendingDownloads = new ArrayList<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            runnable -> new Thread(runnable, "ADB files"));
    private final AtomicInteger activeOps = new AtomicInteger();

    private Toolbar toolbar;
    private EditText pathField;
    private ListView listView;
    private GridView gridView;
    private TextView empty;
    private TextView status;
    private ProgressBar progress;
    private LinearLayout breadcrumbs;
    private HorizontalScrollView breadcrumbScroll;
    private View normalBar;
    private View selectionBar;
    private TextView selectionCount;
    private ImageButton upButton;
    private ImageButton goButton;
    private MaterialButton refreshButton;
    private MaterialButton newFolderButton;
    private MaterialButton newFileButton;
    private MaterialButton uploadButton;
    private MaterialButton downloadButton;
    private MaterialButton selectionDownloadButton;
    private MaterialButton deleteMarkedButton;
    private MaterialButton clearMarksButton;

    private FileAdapter listAdapter;
    private FileAdapter gridAdapter;
    private AdbFile selected;
    private int listGeneration;

    private boolean gridViewMode;
    private boolean showHidden;
    private int sortKey = SORT_NAME;
    private boolean sortAscending = true;
    private boolean dirsFirst = true;
    private boolean clipboardCut;
    private boolean markMode;
    private String searchQuery = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_adb_files);

        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        pathField = findViewById(R.id.adb_path);
        listView = findViewById(R.id.adb_file_list);
        gridView = findViewById(R.id.adb_file_grid);
        empty = findViewById(R.id.adb_files_empty);
        status = findViewById(R.id.adb_file_status);
        progress = findViewById(R.id.adb_file_progress);
        breadcrumbs = findViewById(R.id.adb_breadcrumbs);
        breadcrumbScroll = findViewById(R.id.adb_breadcrumb_scroll);
        normalBar = findViewById(R.id.adb_normal_bar);
        selectionBar = findViewById(R.id.adb_selection_bar);
        selectionCount = findViewById(R.id.adb_selection_count);
        upButton = findViewById(R.id.adb_up);
        goButton = findViewById(R.id.adb_go);
        refreshButton = findViewById(R.id.adb_refresh);
        newFolderButton = findViewById(R.id.adb_new_folder);
        newFileButton = findViewById(R.id.adb_new_file);
        uploadButton = findViewById(R.id.adb_upload);
        downloadButton = findViewById(R.id.adb_download);
        selectionDownloadButton = findViewById(R.id.adb_selection_download);
        deleteMarkedButton = findViewById(R.id.adb_delete_marked);
        clearMarksButton = findViewById(R.id.adb_clear_marks);

        pathField.setText("/sdcard");
        listAdapter = new FileAdapter(R.layout.adb_file_row);
        gridAdapter = new FileAdapter(R.layout.adb_file_grid_item);
        listView.setAdapter(listAdapter);
        gridView.setAdapter(gridAdapter);
        // Do NOT use setEmptyView(): two AdapterViews sharing one empty view make each
        // other visible via updateEmptyStatus(), which let the hidden grid cover the
        // list and swallow folder taps.  Empty state is managed in applySortAndFilter().
        // Row click listeners are attached per-item in FileAdapter.getView().  ListView's
        // onItemClick() is unreliable here because the row contains clickable children
        // (checkbox and overflow button).

        upButton.setOnClickListener(v -> setPath(parentOf(currentPath())));
        goButton.setOnClickListener(v -> refresh());
        refreshButton.setOnClickListener(v -> refresh());
        newFolderButton.setOnClickListener(v -> promptNewFolder());
        newFileButton.setOnClickListener(v -> promptNewFile());
        uploadButton.setOnClickListener(v -> pickUpload());
        downloadButton.setOnClickListener(v -> pickDownloadFolder());
        selectionDownloadButton.setOnClickListener(v -> pickDownloadFolder());
        deleteMarkedButton.setOnClickListener(v -> confirmDeleteMarked());
        clearMarksButton.setOnClickListener(v -> clearMarks());

        updateSelectionUi();
        updateControls();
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

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        super.onCreateOptionsMenu(menu);
        getMenuInflater().inflate(R.menu.adb_files, menu);
        SearchView search = (SearchView) menu.findItem(R.id.adb_action_search).getActionView();
        search.setQueryHint(getString(R.string.adb_files_search));
        search.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                searchQuery = query == null ? "" : query.trim();
                if (TextUtils.isEmpty(searchQuery)) {
                    refresh();
                } else {
                    searchRemote(searchQuery);
                }
                return true;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                searchQuery = newText == null ? "" : newText.trim();
                applySortAndFilter();
                return false;
            }
        });
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.findItem(R.id.adb_action_view_list).setChecked(!gridViewMode);
        menu.findItem(R.id.adb_action_view_grid).setChecked(gridViewMode);
        menu.findItem(R.id.adb_action_sort_name).setChecked(sortKey == SORT_NAME);
        menu.findItem(R.id.adb_action_sort_size).setChecked(sortKey == SORT_SIZE);
        menu.findItem(R.id.adb_action_sort_modified).setChecked(sortKey == SORT_MODIFIED);
        menu.findItem(R.id.adb_action_sort_type).setChecked(sortKey == SORT_TYPE);
        menu.findItem(R.id.adb_action_sort_ascending).setChecked(sortAscending);
        menu.findItem(R.id.adb_action_sort_dirs_first).setChecked(dirsFirst);
        menu.findItem(R.id.adb_action_show_hidden).setChecked(showHidden);
        MenuItem markItem = menu.findItem(R.id.adb_action_mark_mode);
        markItem.setChecked(markMode);
        markItem.setTitle(markMode
                ? R.string.adb_files_mark_mode_done : R.string.adb_files_mark_mode);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.adb_action_view_list) {
            gridViewMode = false;
            switchView();
        } else if (id == R.id.adb_action_view_grid) {
            gridViewMode = true;
            switchView();
        } else if (id == R.id.adb_action_sort_name) {
            sortKey = SORT_NAME;
            applySortAndFilter();
        } else if (id == R.id.adb_action_sort_size) {
            sortKey = SORT_SIZE;
            applySortAndFilter();
        } else if (id == R.id.adb_action_sort_modified) {
            sortKey = SORT_MODIFIED;
            applySortAndFilter();
        } else if (id == R.id.adb_action_sort_type) {
            sortKey = SORT_TYPE;
            applySortAndFilter();
        } else if (id == R.id.adb_action_sort_ascending) {
            sortAscending = !sortAscending;
            applySortAndFilter();
        } else if (id == R.id.adb_action_sort_dirs_first) {
            dirsFirst = !dirsFirst;
            applySortAndFilter();
        } else if (id == R.id.adb_action_show_hidden) {
            showHidden = !showHidden;
            applySortAndFilter();
        } else if (id == R.id.adb_action_navigate_to) {
            promptNavigate();
        } else if (id == R.id.adb_action_rename) {
            renameSelected();
        } else if (id == R.id.adb_action_properties) {
            showProperties();
        } else if (id == R.id.adb_action_copy_path) {
            copyPath();
        } else if (id == R.id.adb_action_select_all) {
            markAll();
        } else if (id == R.id.adb_action_mark_mode) {
            setMarkMode(!markMode);
        } else {
            return super.onOptionsItemSelected(item);
        }
        invalidateOptionsMenu();
        return true;
    }

    private void switchView() {
        listView.setVisibility(gridViewMode ? View.GONE : View.VISIBLE);
        gridView.setVisibility(gridViewMode ? View.VISIBLE : View.GONE);
        updateEmptyView();
    }

    private String currentPath() {
        String path = pathField.getText().toString().trim();
        return TextUtils.isEmpty(path) ? "/" : path;
    }

    private void setPath(String path) {
        String normalized = normalizePath(path);
        pathField.setText(normalized);
        searchQuery = "";
        refresh();
    }

    private static String normalizePath(String path) {
        if (TextUtils.isEmpty(path)) return "/";
        String result = path.trim();
        while (result.length() > 1 && result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result.startsWith("/") ? result : "/" + result;
    }

    private static String parentOf(String path) {
        String clean = path.endsWith("/") && path.length() > 1
                ? path.substring(0, path.length() - 1) : path;
        int slash = clean.lastIndexOf('/');
        if (slash <= 0) return "/";
        return clean.substring(0, slash);
    }

    private void renderBreadcrumbs(String path) {
        breadcrumbs.removeAllViews();
        addBreadcrumb("/", "/");
        String cumulative = "";
        for (String segment : path.split("/")) {
            if (segment.isEmpty()) continue;
            cumulative += "/" + segment;
            TextView separator = new TextView(this);
            separator.setText("›");
            separator.setTextColor(getResources().getColor(R.color.text_tertiary));
            separator.setPadding(2, 0, 2, 0);
            separator.setTextSize(15);
            breadcrumbs.addView(separator);
            addBreadcrumb(segment, cumulative);
        }
        breadcrumbScroll.post(() -> breadcrumbScroll.fullScroll(View.FOCUS_RIGHT));
    }

    private void addBreadcrumb(String label, final String target) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextColor(getResources().getColor(R.color.accent));
        view.setTextSize(13);
        view.setPadding(6, 8, 6, 8);
        view.setBackgroundResource(android.R.drawable.list_selector_background);
        view.setOnClickListener(v -> setPath(target));
        breadcrumbs.addView(view);
    }

    /** Reload the current directory.  Rapid folder taps always keep the newest request. */
    private void refresh() {
        final String path = currentPath();
        final int generation = ++listGeneration;
        runBackground(getString(R.string.adb_files_loaded, 0, path), () -> {
            AdbClient client = AdbManager.getInstance().require();
            try (AdbClient.SyncSession sync = client.openSync()) {
                return sync.list(path);
            }
        }, result -> {
            if (generation != listGeneration) return;
            @SuppressWarnings("unchecked")
            List<AdbFile> files = (List<AdbFile>) result;
            allEntries.clear();
            allEntries.addAll(files);
            markedPaths.clear();
            selected = null;
            searchQuery = "";
            applySortAndFilter();
            updateSelectionUi();
            renderBreadcrumbs(path);
            status.setText(getString(R.string.adb_files_loaded, entries.size(), path));
        });
    }

    private void searchRemote(String query) {
        final String base = currentPath();
        final int generation = ++listGeneration;
        runBackground(getString(R.string.adb_files_searching, query), () ->
                AdbManager.getInstance().require().search(base, query), result -> {
            if (generation != listGeneration) return;
            @SuppressWarnings("unchecked")
            List<AdbFile> files = (List<AdbFile>) result;
            allEntries.clear();
            allEntries.addAll(files);
            markedPaths.clear();
            selected = null;
            applySortAndFilter();
            updateSelectionUi();
            status.setText(getString(R.string.adb_files_search_results, files.size(), query));
        });
    }

    private void applySortAndFilter() {
        entries.clear();
        String lowerQuery = searchQuery.toLowerCase(Locale.US);
        for (AdbFile file : allEntries) {
            if (!showHidden && file.name.startsWith(".")) continue;
            if (!lowerQuery.isEmpty()
                    && !file.name.toLowerCase(Locale.US).contains(lowerQuery)) continue;
            entries.add(file);
        }
        Collections.sort(entries, this::compareFiles);
        listAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        updateEmptyView();
    }

    private void updateEmptyView() {
        boolean show = entries.isEmpty() && TextUtils.isEmpty(searchQuery);
        empty.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private int compareFiles(AdbFile a, AdbFile b) {
        if (dirsFirst && a.isDirectory() != b.isDirectory()) {
            return a.isDirectory() ? -1 : 1;
        }
        int result;
        switch (sortKey) {
            case SORT_SIZE:
                result = Long.compare(a.size, b.size);
                break;
            case SORT_MODIFIED:
                result = Long.compare(a.mtime, b.mtime);
                break;
            case SORT_TYPE:
                result = extensionOf(a.name).compareToIgnoreCase(extensionOf(b.name));
                break;
            default:
                result = a.name.compareToIgnoreCase(b.name);
                break;
        }
        if (result == 0) result = a.name.compareToIgnoreCase(b.name);
        return sortAscending ? result : -result;
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot) : "";
    }

    /** In mark mode a tap toggles the mark; otherwise it opens the folder or the file. */
    private void onFileClick(AdbFile file) {
        if (markMode) {
            toggleMark(file, !markedPaths.contains(file.path));
            return;
        }
        if (file.isDirectory()) {
            setPath(file.path);
            return;
        }
        if (isMedia(file.name)) {
            openRemoteFile(file);
            return;
        }
        selected = file;
        status.setText(getString(R.string.adb_files_selected, file.name));
    }

    /** Downloads a remote file into the app cache and hands it to an external viewer. */
    private void openRemoteFile(final AdbFile file) {
        final String mime = mimeTypeOf(file.name);
        final String safeName = sanitizeFileName(file.name);
        runBackground(getString(R.string.adb_files_opening, file.name), () -> {
            File dir = new File(getCacheDir(), "open");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("Cannot create " + dir.getAbsolutePath());
            }
            // Drop stale previews so the cache does not grow without bound.
            File[] stale = dir.listFiles();
            if (stale != null) {
                long cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L;
                for (File old : stale) {
                    if (old.lastModified() < cutoff) old.delete();
                }
            }
            File local = new File(dir, System.currentTimeMillis() + "-" + safeName);
            AdbClient client = AdbManager.getInstance().require();
            try (AdbClient.SyncSession sync = client.openSync();
                 OutputStream out = new FileOutputStream(local)) {
                sync.receive(file.path, out);
            }
            return local;
        }, result -> {
            File local = (File) result;
            Uri uri = FileProvider.getUriForFile(
                    this, getPackageName() + ".fileprovider", local);
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(uri, mime);
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(view);
            } catch (ActivityNotFoundException e) {
                status.setText(getString(R.string.adb_files_no_viewer, file.name));
                Toast.makeText(this, getString(R.string.adb_files_no_viewer, file.name),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private static String sanitizeFileName(String name) {
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return safe.isEmpty() ? "file" : safe;
    }

    /** MIME type for a remote file name, falling back to a generic binary stream. */
    private static String mimeTypeOf(String name) {
        String extension = extensionOf(name);
        if (extension.startsWith(".")) extension = extension.substring(1);
        String mime = TextUtils.isEmpty(extension) ? null
                : MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(extension.toLowerCase(Locale.US));
        return TextUtils.isEmpty(mime) ? "application/octet-stream" : mime;
    }

    private static boolean isMedia(String name) {
        String mime = mimeTypeOf(name);
        return mime.startsWith("image/") || mime.startsWith("video/");
    }

    private void onFileLongClick(AdbFile file) {
        if (markMode) {
            toggleMark(file, !markedPaths.contains(file.path));
            return;
        }
        selected = file;
        showFileActions(file);
    }

    private void setMarkMode(boolean enabled) {
        markMode = enabled;
        if (!enabled) markedPaths.clear();
        listAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        updateSelectionUi();
        invalidateOptionsMenu();
    }

    private void toggleMark(AdbFile file, boolean marked) {
        if (marked) {
            markedPaths.add(file.path);
        } else {
            markedPaths.remove(file.path);
        }
        listAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void markAll() {
        if (entries.isEmpty()) return;
        markMode = true;
        for (AdbFile file : entries) markedPaths.add(file.path);
        listAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        updateSelectionUi();
        invalidateOptionsMenu();
        String message = getString(R.string.adb_files_mark_all_done, markedPaths.size());
        status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void clearMarks() {
        if (markedPaths.isEmpty()) return;
        markedPaths.clear();
        listAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void updateSelectionUi() {
        boolean selecting = markMode;
        normalBar.setVisibility(selecting ? View.GONE : View.VISIBLE);
        selectionBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        selectionCount.setText(getString(R.string.adb_files_marked, markedPaths.size()));
        updateControls();
    }

    private void confirmDeleteMarked() {
        if (markedPaths.isEmpty()) {
            status.setText(R.string.adb_files_no_marked_files);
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

    private void copySelection(boolean cut) {
        List<String> paths;
        if (!markedPaths.isEmpty()) {
            paths = new ArrayList<>(markedPaths);
        } else if (selected != null) {
            paths = Collections.singletonList(selected.path);
        } else {
            status.setText(R.string.adb_files_select_one);
            return;
        }
        clipboardPaths.clear();
        clipboardPaths.addAll(paths);
        clipboardCut = cut;
        status.setText(cut ? R.string.adb_files_cut : R.string.adb_files_copy);
        updateControls();
    }

    private void pasteClipboard() {
        if (clipboardPaths.isEmpty()) {
            status.setText(R.string.adb_files_clipboard_empty);
            return;
        }
        final List<String> sources = new ArrayList<>(clipboardPaths);
        final boolean cut = clipboardCut;
        final String destination = currentPath();
        runBackground(getString(cut ? R.string.adb_files_moving
                : R.string.adb_files_copying, sources.size()), () -> {
            AdbClient client = AdbManager.getInstance().require();
            if (cut) {
                client.moveAll(sources, destination);
            } else {
                client.copyAll(sources, destination);
            }
            return null;
        }, ignored -> {
            if (cut) {
                clipboardPaths.clear();
                clipboardCut = false;
            }
            status.setText(getString(R.string.adb_files_paste_done, sources.size()));
            refresh();
        });
    }

    private void promptNavigate() {
        EditText input = new EditText(this);
        input.setHint(R.string.adb_files_navigate_hint);
        input.setText(currentPath());
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.adb_files_navigate_to)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String path = input.getText().toString().trim();
                    if (!TextUtils.isEmpty(path)) setPath(path);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void promptNewFolder() {
        promptName(R.string.adb_files_new_folder, R.string.adb_files_new_folder_hint, name -> {
            String remote = AdbFile.join(currentPath(), name);
            runBackground(getString(R.string.adb_files_creating, name), () -> {
                AdbManager.getInstance().require().mkdir(remote);
                return null;
            }, ignored -> {
                status.setText(getString(R.string.adb_files_created, name));
                refresh();
            });
        });
    }

    private void promptNewFile() {
        promptName(R.string.adb_files_new_file, R.string.adb_files_new_file_hint, name -> {
            String remote = AdbFile.join(currentPath(), name);
            runBackground(getString(R.string.adb_files_creating_file, name), () -> {
                AdbManager.getInstance().require().touch(remote);
                return null;
            }, ignored -> {
                status.setText(getString(R.string.adb_files_file_created, name));
                refresh();
            });
        });
    }

    private void renameSelected() {
        AdbFile file = singleSelection();
        if (file == null) {
            status.setText(R.string.adb_files_select_one);
            return;
        }
        EditText input = new EditText(this);
        input.setHint(R.string.adb_files_rename_hint);
        input.setText(file.name);
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.adb_files_rename)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (TextUtils.isEmpty(name) || name.equals(file.name)) return;
                    String to = AdbFile.join(parentOf(file.path), name);
                    runBackground(getString(R.string.adb_files_renaming, file.name), () -> {
                        AdbManager.getInstance().require().rename(file.path, to);
                        return null;
                    }, ignored -> {
                        status.setText(getString(R.string.adb_files_renamed, name));
                        refresh();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showProperties() {
        AdbFile file = singleSelection();
        if (file == null) {
            status.setText(R.string.adb_files_select_one);
            return;
        }
        runBackground(getString(R.string.adb_files_properties), () ->
                AdbManager.getInstance().require().properties(file.path), result ->
                new AlertDialog.Builder(this)
                        .setTitle(R.string.adb_files_properties_title)
                        .setMessage(file.path + "\n\n" + result)
                        .setPositiveButton(android.R.string.ok, null)
                        .show());
    }

    private void copyPath() {
        AdbFile file = singleSelection();
        String path = file == null ? currentPath() : file.path;
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("ADB path", path));
        status.setText(R.string.adb_files_path_copied);
    }

    private AdbFile singleSelection() {
        if (markedPaths.size() == 1) {
            String path = markedPaths.iterator().next();
            for (AdbFile file : entries) {
                if (file.path.equals(path)) return file;
            }
        }
        return selected;
    }

    private void promptName(int titleRes, int hintRes, NameConsumer consumer) {
        EditText input = new EditText(this);
        input.setHint(hintRes);
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle(titleRes)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (!TextUtils.isEmpty(name)) consumer.accept(name);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showFileActions(AdbFile file) {
        final List<Integer> actions = new ArrayList<>();
        if (!file.isDirectory()) {
            actions.add(R.string.adb_files_action_download);
        }
        if (!clipboardPaths.isEmpty()) actions.add(R.string.adb_files_paste);
        actions.add(R.string.adb_files_rename);
        actions.add(R.string.adb_files_action_delete);

        CharSequence[] labels = new CharSequence[actions.size()];
        for (int i = 0; i < actions.size(); i++) labels[i] = getString(actions.get(i));
        new AlertDialog.Builder(this)
                .setTitle(file.name)
                .setItems(labels, (dialog, which) -> {
                    int action = actions.get(which);
                    if (action == R.string.adb_files_action_download) {
                        pendingDownloads.clear();
                        pendingDownloads.add(file);
                        startDownloadPicker();
                    } else if (action == R.string.adb_files_action_delete) {
                        confirmDelete(file);
                    } else if (action == R.string.adb_files_paste) {
                        pasteClipboard();
                    } else if (action == R.string.adb_files_rename) {
                        selected = file;
                        renameSelected();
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

    private void pickUpload() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, REQUEST_UPLOAD);
    }

    private void pickDownloadFolder() {
        pendingDownloads.clear();
        if (!markedPaths.isEmpty()) {
            for (AdbFile file : entries) {
                if (markedPaths.contains(file.path) && !file.isDirectory()) {
                    pendingDownloads.add(file);
                }
            }
        } else if (selected != null && !selected.isDirectory()) {
            pendingDownloads.add(selected);
        }
        if (pendingDownloads.isEmpty()) {
            status.setText(R.string.adb_files_action_download);
            return;
        }
        startDownloadPicker();
    }

    /** Opens the system folder picker for the files already queued in pendingDownloads. */
    private void startDownloadPicker() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_DOWNLOAD);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_DOWNLOAD && resultCode != Activity.RESULT_OK) {
            pendingDownloads.clear();
            return;
        }
        if (resultCode != Activity.RESULT_OK || data == null) return;

        if (requestCode == REQUEST_UPLOAD) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                ClipData clip = data.getClipData();
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null) uris.add(uri);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (uris.isEmpty()) return;
            final List<Uri> sources = uris;
            final String destination = currentPath();
            runBackground(getString(R.string.adb_files_uploading_many, sources.size()), () -> {
                AdbClient client = AdbManager.getInstance().require();
                int uploaded = 0;
                try (AdbClient.SyncSession sync = client.openSync()) {
                    for (Uri uri : sources) {
                        String name = documentName(uri);
                        if (TextUtils.isEmpty(name)) continue;
                        String remote = AdbFile.join(destination, name);
                        try (InputStream in = getContentResolver().openInputStream(uri)) {
                            if (in == null) continue;
                            sync.send(remote, MODE_REGULAR_FILE,
                                    System.currentTimeMillis() / 1000L, in);
                            uploaded++;
                        }
                    }
                }
                return uploaded;
            }, result -> {
                int count = (Integer) result;
                status.setText(getString(R.string.adb_files_upload_done_many, count));
                refresh();
            });
        } else if (requestCode == REQUEST_DOWNLOAD) {
            if (data.getData() == null || pendingDownloads.isEmpty()) return;
            final Uri tree = data.getData();
            // createDocument() needs the parent *document* URI, not the tree URI itself.
            final String parentId = DocumentsContract.getTreeDocumentId(tree);
            final Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId);
            final List<AdbFile> files = new ArrayList<>(pendingDownloads);
            pendingDownloads.clear();
            runBackground(getString(R.string.adb_files_downloading_many, files.size()), () -> {
                AdbClient client = AdbManager.getInstance().require();
                int downloaded = 0;
                try (AdbClient.SyncSession sync = client.openSync()) {
                    for (AdbFile file : files) {
                        String mime = mimeTypeOf(file.name);
                        Uri document = DocumentsContract.createDocument(
                                getContentResolver(), parent, mime, file.name);
                        if (document == null) continue;
                        try (OutputStream out = getContentResolver().openOutputStream(document, "wt")) {
                            if (out == null) continue;
                            sync.receive(file.path, out);
                            downloaded++;
                        }
                    }
                }
                return downloaded;
            }, result -> status.setText(getString(R.string.adb_files_download_done_many,
                    (Integer) result)));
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

    /** Run one ADB operation off the UI thread; stale list results are discarded. */
    private void runBackground(String message, Work work, OnDone onDone) {
        activeOps.incrementAndGet();
        updateControls();
        status.setText(message);
        executor.execute(() -> {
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
                activeOps.decrementAndGet();
                updateControls();
                if (failure == null) {
                    if (onDone != null) onDone.accept(value);
                } else {
                    status.setText(failure);
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void updateControls() {
        boolean enabled = activeOps.get() == 0;
        progress.setVisibility(enabled ? View.GONE : View.VISIBLE);
        upButton.setEnabled(enabled);
        goButton.setEnabled(enabled);
        refreshButton.setEnabled(enabled);
        newFolderButton.setEnabled(enabled);
        newFileButton.setEnabled(enabled);
        uploadButton.setEnabled(enabled);
        downloadButton.setEnabled(enabled);
        boolean hasMarks = !markedPaths.isEmpty();
        selectionDownloadButton.setEnabled(enabled && hasMarks);
        deleteMarkedButton.setEnabled(enabled && hasMarks);
        clearMarksButton.setEnabled(enabled && hasMarks);
    }

    private interface Work {
        Object run() throws Exception;
    }

    private interface OnDone {
        void accept(Object value);
    }

    private interface NameConsumer {
        void accept(String name);
    }

    private final class FileAdapter extends ArrayAdapter<AdbFile> {
        private final int layout;

        FileAdapter(int layout) {
            super(AdbFileManagerActivity.this, layout, R.id.adb_row_name, entries);
            this.layout = layout;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View view = super.getView(position, convertView, parent);
            AdbFile file = getItem(position);
            ImageView icon = view.findViewById(R.id.adb_row_icon);
            icon.setImageResource(file.isDirectory()
                    ? R.drawable.fs_directory_24dp : R.drawable.fs_file_24dp);
            ((TextView) view.findViewById(R.id.adb_row_name)).setText(file.name);
            ((TextView) view.findViewById(R.id.adb_row_desc)).setText(description(file));
            view.setActivated(markedPaths.contains(file.path));
            view.setOnClickListener(v -> onFileClick(file));
            view.setOnLongClickListener(v -> {
                onFileLongClick(file);
                return true;
            });
            return view;
        }
    }

    private String description(AdbFile file) {
        String date = DATE_FORMAT.format(new Date(file.mtime * 1000L));
        return file.isDirectory()
                ? getString(R.string.adb_files_desc_dir, date)
                : getString(R.string.adb_files_desc_file, humanSize(file.size), date);
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        if (bytes < 1024 * 1024 * 1024) return (bytes / (1024 * 1024)) + " MB";
        return (bytes / (1024 * 1024 * 1024)) + " GB";
    }
}
