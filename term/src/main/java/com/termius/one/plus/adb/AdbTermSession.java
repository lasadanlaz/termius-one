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
import android.util.Log;

import jackpal.androidterm.emulatorview.TermSession;
import jackpal.androidterm.util.TermSettings;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** A terminal session backed by an in-app ADB-over-Wi-Fi shell channel. */
public final class AdbTermSession extends TermSession {

    private static final String TAG = "AdbTermSession";
    private static final int DEFAULT_PORT = 5555;

    private final Context appContext;
    private final String host;
    private final int port;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final PipedOutputStream remoteOut;
    private final PipedInputStream localIn;

    private volatile AdbClient client;
    private volatile AdbClient.Channel channel;

    public static AdbTermSession create(Context context, String host, int port, TermSettings settings)
            throws IOException {
        PipedInputStream remoteIn;
        PipedOutputStream remoteOut;
        PipedInputStream localIn;
        PipedOutputStream localOut;
        try {
            remoteIn = new PipedInputStream(16 * 1024);
            remoteOut = new PipedOutputStream(remoteIn);
            localIn = new PipedInputStream(16 * 1024);
            localOut = new PipedOutputStream(localIn);
        } catch (IOException e) {
            throw new IOException("Cannot create ADB terminal streams", e);
        }

        AdbTermSession session =
                new AdbTermSession(context, host, port, remoteIn, remoteOut, localIn, localOut);
        session.updatePrefs(settings);
        session.startConnection();
        return session;
    }

    private AdbTermSession(Context context, String host, int port,
                           PipedInputStream remoteIn, PipedOutputStream remoteOut,
                           PipedInputStream localIn, PipedOutputStream localOut) {
        super(true);
        this.appContext = context.getApplicationContext();
        this.host = host;
        this.port = port > 0 ? port : DEFAULT_PORT;
        this.remoteOut = remoteOut;
        this.localIn = localIn;
        setTermIn(remoteIn);
        setTermOut(localOut);
    }

    public void updatePrefs(TermSettings settings) {
        setColorScheme(settings.getColorScheme());
        setDefaultUTF8Mode(settings.defaultToUTF8Mode());
    }

    @Override
    public void finish() {
        closed.set(true);
        closeConnection();
        closeRemoteOutput();
        super.finish();
    }

    private void startConnection() {
        Thread thread = new Thread(this::connectAndPump, "ADB " + host + ":" + port);
        thread.setDaemon(true);
        thread.start();
    }

    private void connectAndPump() {
        try {
            AdbClient adb = new AdbClient(appContext, host, port);
            adb.connect();
            client = adb;
            if (closed.get()) {
                closeConnection();
                return;
            }
            AdbClient.Channel shell = adb.openShell();
            channel = shell;
            // Do not inject input here: the remote shell may not be ready yet
            // and would discard it before showing the first prompt.
            startPumps(shell);
        } catch (Exception e) {
            Log.w(TAG, "ADB connection failed: " + messageOf(e), e);
            writeToTerminal("ADB connection failed: " + messageOf(e));
            closeConnection();
            closeRemoteOutput();
        }
    }

    private void startPumps(final AdbClient.Channel shell) {
        Thread output = new Thread(() -> pumpRemoteToTerminal(shell), "ADB shell output");
        output.setDaemon(true);
        output.start();

        Thread input = new Thread(() -> pumpTerminalToRemote(shell), "ADB shell input");
        input.setDaemon(true);
        input.start();
    }

    private void pumpRemoteToTerminal(AdbClient.Channel shell) {
        try {
            while (!closed.get()) {
                byte[] chunk = shell.take(1000);
                if (chunk == null) {
                    if (shell.isClosed()) break;
                    continue;
                }
                remoteOut.write(chunk, 0, chunk.length);
                remoteOut.flush();
            }
        } catch (Exception ignored) {
        } finally {
            closeRemoteOutput();
            closeConnection();
        }
    }

    private void pumpTerminalToRemote(AdbClient.Channel shell) {
        byte[] buffer = new byte[4096];
        try {
            while (!closed.get()) {
                int count = localIn.read(buffer);
                if (count < 0) break;
                shell.write(buffer.length == count ? buffer : copyOf(buffer, count));
            }
        } catch (Exception ignored) {
        } finally {
            closeConnection();
        }
    }

    private static byte[] copyOf(byte[] source, int length) {
        byte[] result = new byte[length];
        System.arraycopy(source, 0, result, 0, length);
        return result;
    }

    private void writeToTerminal(String message) {
        try {
            byte[] bytes = (message + "\r\n").getBytes(StandardCharsets.UTF_8);
            remoteOut.write(bytes, 0, bytes.length);
            remoteOut.flush();
        } catch (IOException ignored) {
        }
    }

    private void closeRemoteOutput() {
        try {
            remoteOut.close();
        } catch (IOException ignored) {
        }
    }

    private void closeConnection() {
        AdbClient.Channel shell = channel;
        if (shell != null) {
            try {
                shell.close();
            } catch (Exception ignored) {
            }
        }
        AdbClient adb = client;
        if (adb != null) {
            try {
                adb.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String messageOf(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isEmpty() ? throwable.getClass().getSimpleName() : message;
    }
}
