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
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SearchView;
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
import java.util.Locale;
import java.util.Set;

/**
 * Material Files-inspired file manager for an ADB target: breadcrumbs, search,
 * list/grid views, sorting, multi-selection and remote file operations.
 */
public class AdbFileManagerActivity extends BaseActivity {

    private static final int REQUEST_UPLOAD = 1;
    private static final int REQUEST_DOWNLOAD = 2;
    private static final int MODE_REGULAR_FILE = 0100644;

    private static final int SORT_NAME = 0;
    private static final int SORT_SIZE = 1;
    private static final int SORT_MODIFIED = 2;
    private static final int SORT_TYPE = 3;

    private final List<AdbFile> allEntries = new ArrayList<>();
    private final List<AdbFile> entries = new ArrayList<>();
    private final Set<String> markedPaths = new LinkedHashSet<>();
    private final List<String> clipboardPaths = new ArrayList<>();
    private final List<AdbFile> pendingDownloads = new ArrayList<>();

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
    private MaterialButton markAllButton;
    private MaterialButton copyButton;
    private MaterialButton cutButton;
    private MaterialButton pasteButton;
    private MaterialButton deleteMarkedButton;
    private MaterialButton clearMarksButton;

    private FileAdapter listAdapter;
    private FileAdapter gridAdapter;
    private AdbFile selected;
    private boolean busy;
    private boolean controlsEnabled = true;

    private boolean gridViewMode;
    private boolean showHidden;
    private int sortKey = SORT_NAME;
    private boolean sortAscending = true;
    private boolean dirsFirst = true;
    private boolean clipboardCut;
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
        markAllButton = findViewById(R.id.adb_mark_all);
        copyButton = findViewById(R.id.adb_copy);
        cutButton = findViewById(R.id.adb_cut);
        pasteButton = findViewById(R.id.adb_paste);
        deleteMarkedButton = findViewById(R.id.adb_delete_marked);
        clearMarksButton = findViewById(R.id.adb_clear_marks);

        pathField.setText("/sdcard");
        listAdapter = new FileAdapter(R.layout.adb_file_row);
        gridAdapter = new FileAdapter(R.layout.adb_file_grid_item);
        listView.setAdapter(listAdapter);
        gridView.setAdapter(gridAdapter);
        listView.setEmptyView(empty);
        gridView.setEmptyView(empty);
        listView.setOnItemClickListener((parent, view, position, id) ->
                onFileClick(entries.get(position)));
        gridView.setOnItemClickListener((parent, view, position, id) ->
                onFileClick(entries.get(position)));
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            onFileLongClick(entries.get(position));
            return true;
        });
        gridView.setOnItemLongClickListener((parent, view, position, id) -> {
            onFileLongClick(entries.get(position));
            return true;
        });

        upButton.setOnClickListener(v -> setPath(parentOf(currentPath())));
        goButton.setOnClickListener(v -> refresh());
        refreshButton.setOnClickListener(v -> refresh());
        newFolderButton.setOnClickListener(v -> promptNewFolder());
        newFileButton.setOnClickListener(v -> promptNewFile());
        uploadButton.setOnClickListener(v -> pickUpload());
        downloadButton.setOnClickListener(v -> pickDownloadFolder());
        markAllButton.setOnClickListener(v -> markAll());
        copyButton.setOnClickListener(v -> copySelection(false));
        cutButton.setOnClickListener(v -> copySelection(true));
        pasteButton.setOnClickListener(v -> pasteClipboard());
        deleteMarkedButton.setOnClickListener(v -> confirmDeleteMarked());
        clearMarksButton.setOnClickListener(v -> clearMarks());

        updateSelectionUi();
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
                // Live filtering is cheap; submitting performs a remote find.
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
        } else {
            return super.onOptionsItemSelected(item);
        }
        invalidateOptionsMenu();
        return true;
    }

    private void switchView() {
        listView.setVisibility(gridViewMode ? View.GONE : View.VISIBLE);
        gridView.setVisibility(gridViewMode ? View.VISIBLE : View.GONE);
    }

    private String currentPath() {
        String path = pathField.getText().toString().trim();
        return path.isEmpty() ? "/" : path;
    }

    private void setPath(String path) {
        pathField.setText(path);
        searchQuery = "";
        refresh();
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
            separator.setPadding(4, 0, 4, 0);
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
        view.setPadding(4, 8, 4, 8);
        view.setBackgroundResource(android.R.drawable.list_selector_background);
        view.setOnClickListener(v -> setPath(target));
        breadcrumbs.addView(view);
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
        runBackground(getString(R.string.adb_files_searching, query), () ->
                AdbManager.getInstance().require().search(base, query), result -> {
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
                String aExt = extensionOf(a.name);
                String bExt = extensionOf(b.name);
                result = aExt.compareToIgnoreCase(bExt);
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

    private void onFileClick(AdbFile file) {
        if (file.isDirectory()) {
            setPath(file.path);
        } else {
            selected = file;
            status.setText(getString(R.string.adb_files_selected, file.name));
        }
    }

    private void onFileLongClick(AdbFile file) {
        selected = file;
        if (markedPaths.contains(file.path)) {
            confirmDeleteMarked();
        } else {
            showFileActions(file);
        }
    }

    private void toggleMark(AdbFile file, boolean marked) {
        if (marked) {
            markedPaths.add(file.path);
        } else {
            markedPaths.remove(file.path);
        }
        updateSelectionUi();
    }

    private void markAll() {
        if (entries.isEmpty()) return;
        for (AdbFile file : entries) markedPaths.add(file.path);
        listAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        updateSelectionUi();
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
        boolean selecting = !markedPaths.isEmpty();
        normalBar.setVisibility(selecting ? View.GONE : View.VISIBLE);
        selectionBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        selectionCount.setText(getString(R.string.adb_files_marked, markedPaths.size()));
        setControlsEnabled(controlsEnabled);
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
        updateSelectionUi();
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
        int[] actions = file.isDirectory()
                ? new int[]{R.string.adb_files_action_delete, R.string.adb_files_rename,
                R.string.adb_files_properties}
                : new int[]{R.string.adb_files_action_download, R.string.adb_files_action_delete,
                R.string.adb_files_rename, R.string.adb_files_properties};
        CharSequence[] labels = new CharSequence[actions.length];
        for (int i = 0; i < actions.length; i++) labels[i] = getString(actions[i]);
        new AlertDialog.Builder(this)
                .setTitle(file.name)
                .setItems(labels, (dialog, which) -> {
                    if (actions[which] == R.string.adb_files_action_download) {
                        pendingDownloads.clear();
                        pendingDownloads.add(file);
                        pickDownloadFolder();
                    } else if (actions[which] == R.string.adb_files_action_delete) {
                        confirmDelete(file);
                    } else if (actions[which] == R.string.adb_files_rename) {
                        renameSelected();
                    } else {
                        showProperties();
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
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_DOWNLOAD);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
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
            final List<AdbFile> files = new ArrayList<>(pendingDownloads);
            pendingDownloads.clear();
            runBackground(getString(R.string.adb_files_downloading_many, files.size()), () -> {
                AdbClient client = AdbManager.getInstance().require();
                int downloaded = 0;
                try (AdbClient.SyncSession sync = client.openSync()) {
                    for (AdbFile file : files) {
                        Uri document = DocumentsContract.createDocument(
                                getContentResolver(), tree, "application/octet-stream", file.name);
                        if (document == null) continue;
                        try (OutputStream out = getContentResolver().openOutputStream(document)) {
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
        controlsEnabled = enabled;
        upButton.setEnabled(enabled);
        goButton.setEnabled(enabled);
        refreshButton.setEnabled(enabled);
        newFolderButton.setEnabled(enabled);
        newFileButton.setEnabled(enabled);
        uploadButton.setEnabled(enabled);
        downloadButton.setEnabled(enabled);
        markAllButton.setEnabled(enabled);
        copyButton.setEnabled(enabled);
        cutButton.setEnabled(enabled);
        pasteButton.setEnabled(enabled && !clipboardPaths.isEmpty());
        deleteMarkedButton.setEnabled(enabled);
        clearMarksButton.setEnabled(enabled);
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
        FileAdapter(int layout) {
            super(AdbFileManagerActivity.this, layout, R.id.adb_row_name, entries);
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
