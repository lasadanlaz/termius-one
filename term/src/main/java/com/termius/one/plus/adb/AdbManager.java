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

import android.content.Context;

/** Process-wide ADB connection shared by the file manager screens. */
public final class AdbManager {

    private static final AdbManager INSTANCE = new AdbManager();

    private volatile AdbClient client;

    private AdbManager() {
    }

    public static AdbManager getInstance() {
        return INSTANCE;
    }

    public synchronized void connect(Context context, String host, int port) throws AdbException {
        disconnect();
        AdbClient next = new AdbClient(context, host, port);
        next.connect();
        client = next;
    }

    public synchronized AdbClient require() throws AdbException {
        AdbClient current = client;
        if (current == null || !current.isConnected()) {
            throw new AdbException("No active ADB connection. Connect first.");
        }
        return current;
    }

    public synchronized boolean isConnected() {
        return client != null && client.isConnected();
    }

    public synchronized String target() {
        return client == null ? null : client.target();
    }

    public synchronized void disconnect() {
        AdbClient current = client;
        client = null;
        if (current != null) current.close();
    }
}
