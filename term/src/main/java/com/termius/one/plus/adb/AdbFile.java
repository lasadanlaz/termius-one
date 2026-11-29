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

/** One entry returned by the ADB SYNC LIST command. */
public final class AdbFile {

    private static final int S_IFMT = 0170000;
    private static final int S_IFDIR = 0040000;

    public final String name;
    public final String path;
    public final int mode;
    public final long size;
    public final long mtime;

    public AdbFile(String parent, String name, int mode, long size, long mtime) {
        this.name = name;
        this.path = join(parent, name);
        this.mode = mode;
        this.size = size;
        this.mtime = mtime;
    }

    public boolean isDirectory() {
        return (mode & S_IFMT) == S_IFDIR;
    }

    public static String join(String parent, String name) {
        if (parent == null || parent.isEmpty() || "/".equals(parent)) {
            return "/" + name;
        }
        if (parent.endsWith("/")) return parent + name;
        return parent + "/" + name;
    }

    @Override
    public String toString() {
        return name;
    }
}
