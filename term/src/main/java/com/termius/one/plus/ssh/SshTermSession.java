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

package com.termius.one.plus.ssh;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import com.jcraft.jsch.Channel;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UIKeyboardInteractive;
import com.jcraft.jsch.UserInfo;
import com.termius.one.plus.home.Host;

import jackpal.androidterm.emulatorview.TermSession;
import jackpal.androidterm.util.TermSettings;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A terminal session backed by an in-app SSH connection (JSch).
 *
 * <p>The SSH handshake runs on a background thread. Pipes bridge the SSH
 * channel streams to {@link TermSession}, so the terminal can be drawn while
 * the connection is being established.</p>
 */
public final class SshTermSession extends TermSession {

    private static final String TAG = "SshTermSession";
    private static final int CONNECT_TIMEOUT = 15000;
    private static final String TERM_TYPE = "xterm-256color";

    private final Context appContext;
    private final Host host;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final PipedOutputStream remoteOut;
    private final PipedInputStream localIn;

    private volatile Session sshSession;
    private volatile ChannelShell channel;
    private volatile int columns = 80;
    private volatile int rows = 24;

    /** Create an SSH session without blocking the UI thread. */
    public static SshTermSession create(Context context, Host host, TermSettings settings)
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
            throw new IOException("Cannot create SSH terminal streams", e);
        }

        SshTermSession session =
                new SshTermSession(context, host, settings, remoteIn, remoteOut, localIn, localOut);
        session.startConnection();
        return session;
    }

    private SshTermSession(Context context, Host host, TermSettings settings,
                           PipedInputStream remoteIn, PipedOutputStream remoteOut,
                           PipedInputStream localIn, PipedOutputStream localOut) {
        super(true); // EOF from the SSH channel ends the session
        this.appContext = context.getApplicationContext();
        this.host = host;
        this.remoteOut = remoteOut;
        this.localIn = localIn;

        setTermIn(remoteIn);
        setTermOut(localOut);
        updatePrefs(settings);
    }

    /** Apply global terminal preferences to this SSH session. */
    public void updatePrefs(TermSettings settings) {
        setColorScheme(settings.getColorScheme());
        setDefaultUTF8Mode(settings.defaultToUTF8Mode());
    }

    @Override
    public void initializeEmulator(int columns, int rows) {
        this.columns = columns;
        this.rows = rows;
        super.initializeEmulator(columns, rows);
        applyPtySize();
    }

    @Override
    public void updateSize(int columns, int rows) {
        this.columns = columns;
        this.rows = rows;
        applyPtySize();
        super.updateSize(columns, rows);
    }

    private void applyPtySize() {
        ChannelShell shell = channel;
        if (shell != null) {
            try {
                shell.setPtySize(columns, rows, 0, 0);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void finish() {
        closed.set(true);
        disconnectSsh();
        closeRemoteOutput();
        super.finish();
    }

    private void startConnection() {
        Thread thread = new Thread(this::connectAndPump, "SSH " + host.subtitle());
        thread.setDaemon(true);
        thread.start();
    }

    private void connectAndPump() {
        try {
            JSch jsch = new JSch();
            configureHostKeys(jsch);

            Session ssh = jsch.getSession(
                    TextUtils.isEmpty(host.username) ? "" : host.username.trim(),
                    TextUtils.isEmpty(host.address) ? "" : host.address.trim(),
                    host.port > 0 ? host.port : Host.DEFAULT_PORT);
            ssh.setUserInfo(new SshUserInfo(host.password));
            ssh.setConfig("StrictHostKeyChecking", "yes");
            ssh.setConfig("PreferredAuthentications", "password,keyboard-interactive,publickey");
            ssh.setConfig("ServerAliveInterval", "30");
            ssh.connect(CONNECT_TIMEOUT);
            sshSession = ssh;

            if (closed.get()) {
                disconnectSsh();
                return;
            }

            Channel opened = ssh.openChannel("shell");
            if (!(opened instanceof ChannelShell)) {
                throw new JSchException("SSH shell channel unavailable");
            }
            ChannelShell shell = (ChannelShell) opened;
            shell.setPtyType(TERM_TYPE, columns, rows, 0, 0);

            InputStream remoteIn = shell.getInputStream();
            OutputStream remoteInput = shell.getOutputStream();
            shell.connect(CONNECT_TIMEOUT);
            channel = shell;
            applyPtySize();

            startPumps(remoteIn, remoteInput);
        } catch (Exception e) {
            Log.w(TAG, "SSH connection failed: " + messageOf(e), e);
            writeToTerminal("SSH connection failed: " + messageOf(e));
            disconnectSsh();
            closeRemoteOutput();
        }
    }

    private void configureHostKeys(JSch jsch) {
        File knownHosts = new File(appContext.getFilesDir(), "known_hosts");
        try {
            jsch.setKnownHosts(knownHosts.getAbsolutePath());
        } catch (JSchException e) {
            Log.w(TAG, "Unable to open known_hosts", e);
        }
        HostKeyRepository delegate = jsch.getHostKeyRepository();
        if (delegate != null) {
            jsch.setHostKeyRepository(new TrustOnFirstUseRepository(delegate));
        }
    }

    private void startPumps(final InputStream remoteIn, final OutputStream remoteInput) {
        Thread output = new Thread(() -> pumpRemoteToTerminal(remoteIn), "SSH output");
        output.setDaemon(true);
        output.start();

        Thread input = new Thread(() -> pumpTerminalToRemote(remoteInput), "SSH input");
        input.setDaemon(true);
        input.start();
    }

    /** Remote shell output -> terminal emulator. */
    private void pumpRemoteToTerminal(InputStream remoteIn) {
        byte[] buffer = new byte[4096];
        try {
            while (!closed.get()) {
                int count = remoteIn.read(buffer);
                if (count < 0) break;
                remoteOut.write(buffer, 0, count);
                remoteOut.flush();
            }
        } catch (IOException ignored) {
        } finally {
            closeRemoteOutput(); // EOF closes the terminal window
            disconnectSsh();
        }
    }

    /** Keyboard input -> remote shell. */
    private void pumpTerminalToRemote(OutputStream remoteInput) {
        byte[] buffer = new byte[4096];
        try {
            while (!closed.get()) {
                int count = localIn.read(buffer);
                if (count < 0) break;
                remoteInput.write(buffer, 0, count);
                remoteInput.flush();
            }
        } catch (IOException ignored) {
        } finally {
            disconnectSsh();
        }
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

    private void disconnectSsh() {
        ChannelShell shell = channel;
        if (shell != null) {
            try {
                shell.disconnect();
            } catch (Exception ignored) {
            }
        }
        Session ssh = sshSession;
        if (ssh != null) {
            try {
                ssh.disconnect();
            } catch (Exception ignored) {
            }
        }
    }

    private static String messageOf(Throwable throwable) {
        String message = throwable.getMessage();
        return TextUtils.isEmpty(message) ? throwable.getClass().getSimpleName() : message;
    }

    /**
     * Trust a host key the first time it is seen and remember it. A changed
     * key is still rejected, as with StrictHostKeyChecking=yes.
     */
    private static final class TrustOnFirstUseRepository implements HostKeyRepository {
        private final HostKeyRepository delegate;
        private final UserInfo silent = new SilentUserInfo();

        TrustOnFirstUseRepository(HostKeyRepository delegate) {
            this.delegate = delegate;
        }

        @Override
        public int check(String host, byte[] key) {
            int result = delegate.check(host, key);
            if (result == NOT_INCLUDED) {
                try {
                    delegate.add(new HostKey(host, key), silent);
                    return OK;
                } catch (JSchException e) {
                    return result;
                }
            }
            return result;
        }

        @Override
        public void add(HostKey hostkey, UserInfo userinfo) {
            delegate.add(hostkey, userinfo);
        }

        @Override
        public void remove(String host, String type) {
            delegate.remove(host, type);
        }

        @Override
        public void remove(String host, String type, byte[] key) {
            delegate.remove(host, type, key);
        }

        @Override
        public String getKnownHostsRepositoryID() {
            return delegate.getKnownHostsRepositoryID();
        }

        @Override
        public HostKey[] getHostKey() {
            return delegate.getHostKey();
        }

        @Override
        public HostKey[] getHostKey(String host, String type) {
            return delegate.getHostKey(host, type);
        }
    }

    private static final class SilentUserInfo implements UserInfo {
        @Override
        public String getPassphrase() {
            return null;
        }

        @Override
        public String getPassword() {
            return null;
        }

        @Override
        public boolean promptPassword(String message) {
            return false;
        }

        @Override
        public boolean promptPassphrase(String message) {
            return false;
        }

        @Override
        public boolean promptYesNo(String message) {
            // Allow the known_hosts file to be created.
            return true;
        }

        @Override
        public void showMessage(String message) {
        }
    }

    private static final class SshUserInfo implements UserInfo, UIKeyboardInteractive {
        private final String password;

        SshUserInfo(String password) {
            this.password = password == null ? "" : password;
        }

        @Override
        public String getPassphrase() {
            return null;
        }

        @Override
        public String getPassword() {
            return password;
        }

        @Override
        public boolean promptPassword(String message) {
            return !TextUtils.isEmpty(password);
        }

        @Override
        public boolean promptPassphrase(String message) {
            return false;
        }

        @Override
        public boolean promptYesNo(String message) {
            return true;
        }

        @Override
        public void showMessage(String message) {
        }

        @Override
        public String[] promptKeyboardInteractive(String destination, String name,
                                                   String instruction, String[] prompt,
                                                   boolean[] echo) {
            if (TextUtils.isEmpty(password)) return null;
            String[] answers = new String[prompt.length];
            for (int i = 0; i < prompt.length; i++) {
                answers[i] = password;
            }
            return answers;
        }
    }
}
