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

import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Save remote ADB media into the device gallery without extra permissions. */
final class AdbMedia {

    private static final String FOLDER = "MiusOnePlus";

    private AdbMedia() {
    }

    static String saveScreenshot(Context context, byte[] png) throws IOException {
        return save(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                "image/png", Environment.DIRECTORY_PICTURES, "Screenshot", ".png", png);
    }

    static String saveVideo(Context context, byte[] mp4) throws IOException {
        return save(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                "video/mp4", Environment.DIRECTORY_MOVIES, "Record", ".mp4", mp4);
    }

    private static String save(Context context, Uri collection, String mime,
                               String directory, String prefix, String extension, byte[] data)
            throws IOException {
        String name = prefix + "-" + new SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US)
                .format(new Date()) + extension;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, directory + "/" + FOLDER);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = context.getContentResolver().insert(collection, values);
            if (uri == null) throw new IOException("Cannot create media entry");
            try {
                try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IOException("Cannot open media output stream");
                    out.write(data);
                    out.flush();
                }
                values.clear();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                context.getContentResolver().update(uri, values, null, null);
            } catch (IOException e) {
                context.getContentResolver().delete(uri, null, null);
                throw e;
            }
            return directory + "/" + FOLDER + "/" + name;
        }

        // On older Android versions MediaStore RELATIVE_PATH is unavailable.
        // App-owned external storage needs no runtime permission; the media
        // scanner makes the file visible in gallery/video apps.
        File base = context.getExternalFilesDir(directory);
        if (base == null) throw new IOException("External storage is not available");
        File folder = new File(base, FOLDER);
        if (!folder.exists() && !folder.mkdirs()) {
            throw new IOException("Cannot create media folder");
        }
        File file = new File(folder, name);
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(data);
            out.flush();
        }
        MediaScannerConnection.scanFile(
                context, new String[]{file.getAbsolutePath()}, new String[]{mime}, null);
        return file.getAbsolutePath();
    }
}
