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
import android.text.TextUtils;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Minimal embedded ADB-over-TCP client.
 *
 * <p>Implements the ADB v1 transport, RSA authentication, shell channels and
 * the binary SYNC protocol. No external {@code adb} executable is used.</p>
 */
public final class AdbClient {

    private static final String TAG = "AdbClient";
    private static final int ADB_VERSION = 0x01000001;
    private static final int MAX_DATA = 65536;
    private static final int SYNC_CHUNK = 4088;
    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_PUBLICKEY = 3;
    private static final int CONNECT_TIMEOUT = 15000;
    private static final int AUTH_TIMEOUT = 120000;
    private static final int IO_TIMEOUT = 60000;

    private final String host;
    private final int port;
    private final AdbKeys keys;
    private final Map<Integer, Channel> channels = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();

    private Socket socket;
    private InputStream input;
    private OutputStream output;
    private Thread reader;
    private volatile boolean connected;
    private volatile boolean closed;
    private int nextLocalId = 1;

    public AdbClient(Context context, String host, int port) {
        this.host = host;
        this.port = port;
        this.keys = new AdbKeys(context);
    }

    public String target() {
        return host + ":" + port;
    }

    public boolean isConnected() {
        return connected && !closed && socket != null && socket.isConnected() && !socket.isClosed();
    }

    /** Connect and complete CNXN/AUTH negotiation. */
    public synchronized void connect() throws AdbException {
        if (isConnected()) return;
        closeInternal();
        closed = false;

        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT);
            // Give the user time to approve the RSA key on the target device.
            socket.setSoTimeout(AUTH_TIMEOUT);
            input = socket.getInputStream();
            output = socket.getOutputStream();

            sendPacket("CNXN", ADB_VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));

            boolean sentSignature = false;
            int publicKeyAttempts = 0;
            for (int i = 0; i < 12; i++) {
                Packet packet = readPacket();
                if ("CNXN".equals(packet.command)) {
                    connected = true;
                    socket.setSoTimeout(0);
                    startReader();
                    return;
                }
                if ("FAIL".equals(packet.command)) {
                    throw new AdbException(text(packet.data) + " (ADB FAIL)");
                }
                if (!"AUTH".equals(packet.command) || packet.arg0 != AUTH_TOKEN) {
                    throw new AdbException("Unexpected ADB handshake packet: " + packet.command);
                }
                if (packet.data.length != 20) {
                    throw new AdbException("Invalid ADB authentication token size");
                }
                if (!sentSignature) {
                    sendPacket("AUTH", AUTH_SIGNATURE, 0, keys.sign(packet.data));
                    sentSignature = true;
                } else if (publicKeyAttempts++ < 4) {
                    sendPacket("AUTH", AUTH_PUBLICKEY, 0, keys.publicKeyPayload());
                } else {
                    throw new AdbException(
                            "ADB authentication rejected. Allow the computer/key on the device and retry.");
                }
            }
            throw new AdbException("ADB authentication timed out");
        } catch (AdbException e) {
            closeInternal();
            throw e;
        } catch (Exception e) {
            closeInternal();
            throw new AdbException("Cannot connect to " + target() + ": " + message(e), e);
        }
    }

    /** Close the transport and all channels. */
    public synchronized void close() {
        closeInternal();
    }

    private void closeInternal() {
        closed = true;
        connected = false;
        for (Channel channel : channels.values()) channel.onClose();
        channels.clear();
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        socket = null;
        input = null;
        output = null;
        if (reader != null) reader.interrupt();
        reader = null;
    }

    private void startReader() {
        reader = new Thread(this::readLoop, "ADB reader " + target());
        reader.setDaemon(true);
        reader.start();
    }

    private void readLoop() {
        try {
            while (!closed) {
                Packet packet = readPacket();
                Channel channel = channels.get(packet.arg1);
                if (channel == null) continue;
                if ("OKAY".equals(packet.command)) {
                    channel.onReady(packet.arg0);
                } else if ("WRTE".equals(packet.command)) {
                    channel.onData(packet.data);
                    // ADB flow control: the peer stops sending after one WRITE
                    // until we acknowledge it. Without this, sync LIST and
                    // interactive shell output stall after the first chunk.
                    channel.acknowledge(packet.arg0);
                } else if ("CLSE".equals(packet.command)) {
                    channel.onClose();
                    channels.remove(packet.arg1);
                }
            }
        } catch (Exception e) {
            if (!closed) {
                for (Channel channel : channels.values()) channel.onClose();
                channels.clear();
            }
        }
    }

    /** Run a command in a remote shell and return its combined output. */
    public String exec(String command) throws AdbException {
        return new String(execBytes(command, IO_TIMEOUT), StandardCharsets.UTF_8);
    }

    /** Run a command that may stay silent for a while (screenrecord). */
    public String exec(String command, long idleTimeoutMs) throws AdbException {
        return new String(execBytes(command, idleTimeoutMs), StandardCharsets.UTF_8);
    }

    /** Run a command and return raw bytes, e.g. {@code screencap -p}. */
    public byte[] execBytes(String command) throws AdbException {
        return execBytes(command, IO_TIMEOUT);
    }

    public byte[] execBytes(String command, long idleTimeoutMs) throws AdbException {
        requireConnected();
        // Embed the command in the service string: an interactive "shell:"
        // channel can discard input sent before the shell is ready.
        Channel channel = openChannel("exec:" + command + "\n");
        try {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] chunk;
            while ((chunk = channel.take(idleTimeoutMs)) != null) {
                result.write(chunk, 0, chunk.length);
            }
            return result.toByteArray();
        } catch (Exception e) {
            throw asAdbException("ADB shell command failed", e);
        } finally {
            channel.close();
        }
    }

    /** Open a long-lived remote shell channel, used by the embedded terminal. */
    public Channel openShell() throws AdbException {
        requireConnected();
        return openChannel("shell:");
    }

    public SyncSession openSync() throws AdbException {
        requireConnected();
        return new SyncSession(openChannel("sync:"));
    }

    public void mkdir(String remotePath) throws AdbException {
        exec("mkdir -p " + shellQuote(remotePath));
    }

    public void delete(String remotePath) throws AdbException {
        exec("rm -rf -- " + shellQuote(remotePath));
    }

    /** Delete several files or folders with one remote command. */
    public void deleteAll(List<String> remotePaths) throws AdbException {
        if (remotePaths.isEmpty()) return;
        StringBuilder command = new StringBuilder("rm -rf --");
        for (String path : remotePaths) command.append(' ').append(shellQuote(path));
        exec(command.toString());
    }

    public void rename(String from, String to) throws AdbException {
        exec("mv -f -- " + shellQuote(from) + " " + shellQuote(to));
    }

    public void touch(String remotePath) throws AdbException {
        exec("touch " + shellQuote(remotePath));
    }

    /** Copy marked files/folders into a remote directory. */
    public void copyAll(List<String> sources, String destinationDirectory) throws AdbException {
        if (sources.isEmpty()) return;
        StringBuilder command = new StringBuilder("cp -a --");
        for (String source : sources) command.append(' ').append(shellQuote(source));
        command.append(' ').append(shellQuote(destinationDirectory));
        exec(command.toString());
    }

    /** Move marked files/folders into a remote directory. */
    public void moveAll(List<String> sources, String destinationDirectory) throws AdbException {
        if (sources.isEmpty()) return;
        StringBuilder command = new StringBuilder("mv -f --");
        for (String source : sources) command.append(' ').append(shellQuote(source));
        command.append(' ').append(shellQuote(destinationDirectory));
        exec(command.toString());
    }

    /** Human-readable remote file properties. */
    public String properties(String remotePath) throws AdbException {
        return exec("stat -c 'Mode: %A (%a)%nSize: %s bytes%nModified: %y' -- "
                + shellQuote(remotePath));
    }

    /** Recursive case-insensitive name search using the device's own find/stat. */
    public List<AdbFile> search(String basePath, String query) throws AdbException {
        if (TextUtils.isEmpty(query)) return new ArrayList<>();
        String pattern = "*" + query + "*";
        String command = "find " + shellQuote(basePath) + " -iname " + shellQuote(pattern)
                + " -exec stat -c '%f\\t%s\\t%Y\\t%n' {} \\;";
        String output = exec(command);
        List<AdbFile> results = new ArrayList<>();
        for (String line : output.split("\\n")) {
            if (line.trim().isEmpty()) continue;
            String[] fields = line.split("\\t", 4);
            if (fields.length < 4) continue;
            try {
                int mode = Integer.parseInt(fields[0].trim(), 16);
                long size = Long.parseLong(fields[1].trim());
                long mtime = Long.parseLong(fields[2].trim());
                String path = fields[3];
                int slash = Math.max(path.lastIndexOf('/'), 0);
                String parent = slash == 0 ? "/" : path.substring(0, slash);
                String name = path.substring(slash + 1);
                results.add(new AdbFile(parent, name, mode, size, mtime));
            } catch (NumberFormatException ignored) {
            }
        }
        return results;
    }

    private void requireConnected() throws AdbException {
        if (!isConnected()) throw new AdbException("ADB connection is not open");
    }

    public Channel openChannel(String service) throws AdbException {
        int localId = allocateLocalId();
        Channel channel = new Channel(localId);
        channels.put(localId, channel);
        try {
            String name = service.endsWith("\0") ? service : service + "\0";
            sendPacket("OPEN", localId, 0, name.getBytes(StandardCharsets.UTF_8));
            if (!channel.awaitReady(IO_TIMEOUT)) {
                throw new AdbException("ADB did not open " + service + " channel");
            }
            return channel;
        } catch (Exception e) {
            channels.remove(localId);
            channel.close();
            throw asAdbException("Cannot open ADB " + service + " channel", e);
        }
    }

    /** Allocate a channel id; callers may open channels from several threads. */
    private synchronized int allocateLocalId() {
        int localId = nextLocalId;
        nextLocalId += 2;
        if (nextLocalId <= 0) nextLocalId = 1;
        return localId;
    }

    private Packet readPacket() throws IOException, AdbException {
        byte[] header = new byte[24];
        readFully(header, 0, header.length);
        String command = new String(header, 0, 4, StandardCharsets.US_ASCII);
        long arg0 = u32(header, 4);
        long arg1 = u32(header, 8);
        long length = u32(header, 12);
        long dataCheck = u32(header, 16);
        long magic = u32(header, 20);
        if (length < 0 || length > 16 * 1024 * 1024) {
            throw new AdbException("Invalid ADB packet size");
        }
        long expectedMagic = commandInt(command) ^ 0xffffffffL;
        if (magic != expectedMagic) {
            throw new AdbException("Corrupt ADB packet header");
        }
        byte[] data = new byte[(int) length];
        readFully(data, 0, data.length);
        // Modern adbd sets data_check to 0; legacy peers send a simple byte sum.
        if (dataCheck != 0 && dataCheck != checksum(data)) {
            throw new AdbException("ADB packet checksum mismatch");
        }
        return new Packet(command, (int) arg0, (int) arg1, data);
    }

    private void readFully(byte[] target, int offset, int length) throws IOException {
        int done = 0;
        while (done < length) {
            int count = input.read(target, offset + done, length - done);
            if (count < 0) throw new IOException("ADB connection closed");
            done += count;
        }
    }

    private void sendPacket(String command, int arg0, int arg1, byte[] data) throws IOException {
        if (data.length > MAX_DATA) {
            throw new IOException("ADB packet too large: " + data.length);
        }
        byte[] header = new byte[24];
        System.arraycopy(command.getBytes(StandardCharsets.US_ASCII), 0, header, 0, 4);
        putU32(header, 4, arg0);
        putU32(header, 8, arg1);
        putU32(header, 12, data.length);
        // Only the initial CNXN/AUTH packets carry a legacy checksum. Once
        // ADB v2 is negotiated adbd expects data_check to be zero.
        boolean handshake = "CNXN".equals(command) || "AUTH".equals(command);
        putU32(header, 16, handshake ? checksum(data) : 0L);
        putU32(header, 20, commandInt(command) ^ 0xffffffffL);

        synchronized (writeLock) {
            if (output == null) throw new IOException("ADB connection is not open");
            output.write(header);
            if (data.length > 0) output.write(data);
            output.flush();
        }
    }

    private static long commandInt(String command) {
        byte[] bytes = command.getBytes(StandardCharsets.US_ASCII);
        return (bytes[0] & 0xffL)
                | ((bytes[1] & 0xffL) << 8)
                | ((bytes[2] & 0xffL) << 16)
                | ((bytes[3] & 0xffL) << 24);
    }

    /** Legacy ADB data_check: a 32-bit sum of the unsigned payload bytes. */
    private static long checksum(byte[] data) {
        long sum = 0;
        for (byte value : data) sum += value & 0xffL;
        return sum & 0xffffffffL;
    }

    private static long u32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xffL)
                | ((bytes[offset + 1] & 0xffL) << 8)
                | ((bytes[offset + 2] & 0xffL) << 16)
                | ((bytes[offset + 3] & 0xffL) << 24);
    }

    private static void putU32(byte[] bytes, int offset, long value) {
        bytes[offset] = (byte) (value & 0xff);
        bytes[offset + 1] = (byte) ((value >>> 8) & 0xff);
        bytes[offset + 2] = (byte) ((value >>> 16) & 0xff);
        bytes[offset + 3] = (byte) ((value >>> 24) & 0xff);
    }

    private static String text(byte[] data) {
        return new String(data, StandardCharsets.UTF_8).replace("\0", "").trim();
    }

    private static String message(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isEmpty() ? throwable.getClass().getSimpleName() : message;
    }

    private static AdbException asAdbException(String prefix, Throwable e) {
        if (e instanceof AdbException) return (AdbException) e;
        return new AdbException(prefix + ": " + message(e), e);
    }

    static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] result = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }

    private static final class Packet {
        final String command;
        final int arg0;
        final int arg1;
        final byte[] data;

        Packet(String command, int arg0, int arg1, byte[] data) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.data = data;
        }
    }

    /** One bidirectional ADB stream channel. */
    public final class Channel implements Closeable {
        private final int id;
        private final LinkedBlockingQueue<byte[]> incoming = new LinkedBlockingQueue<>();
        private final CountDownLatch ready = new CountDownLatch(1);
        private volatile int remoteId = -1;
        private volatile boolean channelClosed;

        private Channel(int id) {
            this.id = id;
        }

        public void write(byte[] payload) throws IOException {
            if (channelClosed) throw new IOException("ADB channel is closed");
            int remote = remoteId;
            if (remote < 0) throw new IOException("ADB channel is not open");
            sendPacket("WRTE", id, remote, payload);
        }

        /** Return the next chunk, or null when the channel closes or times out. */
        public byte[] take(long timeoutMs) throws InterruptedException {
            byte[] chunk = incoming.poll();
            if (chunk != null) return chunk;
            if (channelClosed) return null;
            return incoming.poll(timeoutMs, TimeUnit.MILLISECONDS);
        }

        boolean awaitReady(long timeoutMs) throws InterruptedException {
            return ready.await(timeoutMs, TimeUnit.MILLISECONDS) && !channelClosed;
        }

        void onReady(int remote) {
            remoteId = remote;
            ready.countDown();
        }

        void onData(byte[] data) {
            if (data.length > 0) incoming.add(data);
        }

        void acknowledge(int remote) {
            if (channelClosed) return;
            int peer = remote >= 0 ? remote : remoteId;
            if (peer < 0) return;
            try {
                sendPacket("OKAY", id, peer, new byte[0]);
            } catch (IOException ignored) {
            }
        }

        void onClose() {
            channelClosed = true;
            ready.countDown();
        }

        public boolean isClosed() {
            return channelClosed;
        }

        /** Raw socket streams used by the scrcpy control/video channels. */
        public java.io.InputStream openStream() {
            return new ChannelInputStream();
        }

        /** Blocking stream view over this channel's incoming chunks. */
        private final class ChannelInputStream extends java.io.InputStream {
            private byte[] buffer;
            private int offset;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int count = read(one, 0, 1);
                return count <= 0 ? -1 : (one[0] & 0xff);
            }

            @Override
            public int read(byte[] target, int targetOffset, int length) throws IOException {
                if (length == 0) return 0;
                while (buffer == null || offset >= buffer.length) {
                    byte[] next;
                    try {
                        next = take(500L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted while reading ADB channel", e);
                    }
                    if (next == null) {
                        if (channelClosed) return -1;
                        continue;
                    }
                    buffer = next;
                    offset = 0;
                }
                int count = Math.min(length, buffer.length - offset);
                System.arraycopy(buffer, offset, target, targetOffset, count);
                offset += count;
                return count;
            }
        }

        @Override
        public void close() {
            if (channelClosed) return;
            int remote = remoteId;
            if (remote >= 0) {
                try {
                    sendPacket("CLSE", id, remote, new byte[0]);
                } catch (IOException ignored) {
                }
            }
            onClose();
            channels.remove(id);
        }
    }

    /** Helper for binary ADB SYNC requests and responses on a sync channel. */
    public final class SyncSession implements Closeable {
        private final Channel channel;
        private byte[] current;
        private int currentOffset;

        private SyncSession(Channel channel) {
            this.channel = channel;
        }

        public List<AdbFile> list(String remotePath) throws AdbException {
            sendRequest("LIST", remotePath.getBytes(StandardCharsets.UTF_8));
            List<AdbFile> entries = new ArrayList<>();
            while (true) {
                SyncResponse response = readResponse();
                if ("DONE".equals(response.id)) return entries;
                if (!"DENT".equals(response.id)) {
                    throw new AdbException("Unexpected ADB sync response: " + response.id);
                }
                if (response.data.length < 16) throw new AdbException("Invalid ADB directory entry");
                int mode = (int) u32(response.data, 0);
                long size = u32(response.data, 4);
                long mtime = u32(response.data, 8);
                int nameLength = (int) u32(response.data, 12);
                if (nameLength < 0 || nameLength > response.data.length - 16) {
                    throw new AdbException("Invalid ADB directory entry name");
                }
                String name = new String(response.data, 16, nameLength, StandardCharsets.UTF_8);
                entries.add(new AdbFile(remotePath, name, mode, size, mtime));
            }
        }

        public AdbFile stat(String remotePath) throws AdbException {
            sendRequest("STAT", remotePath.getBytes(StandardCharsets.UTF_8));
            SyncResponse response = readResponse();
            if (!"STAT".equals(response.id) || response.data.length < 12) {
                throw new AdbException("Cannot stat " + remotePath);
            }
            int mode = (int) u32(response.data, 0);
            long size = u32(response.data, 4);
            long mtime = u32(response.data, 8);
            int slash = Math.max(remotePath.lastIndexOf('/'), 0);
            String parent = slash == 0 ? "/" : remotePath.substring(0, slash);
            String name = remotePath.substring(slash + 1);
            return new AdbFile(parent, name, mode, size, mtime);
        }

        /** Download a remote file into the supplied stream. */
        public void receive(String remotePath, OutputStream destination) throws AdbException {
            sendRequest("RECV", remotePath.getBytes(StandardCharsets.UTF_8));
            try {
                while (true) {
                    SyncResponse response = readResponse();
                    if ("DONE".equals(response.id)) return;
                    if (!"DATA".equals(response.id)) {
                        throw new AdbException("Unexpected ADB sync response: " + response.id);
                    }
                    destination.write(response.data);
                }
            } catch (AdbException e) {
                throw e;
            } catch (Exception e) {
                throw asAdbException("Cannot download " + remotePath, e);
            }
        }

        /** Upload a local stream to a remote file. */
        public void send(String remotePath, int mode, long mtime, InputStream source) throws AdbException {
            String spec = remotePath + "," + mode;
            sendRequest("SEND", spec.getBytes(StandardCharsets.UTF_8));
            byte[] buffer = new byte[SYNC_CHUNK];
            try {
                int count;
                while ((count = source.read(buffer)) > 0) {
                    sendRequest("DATA", Arrays.copyOf(buffer, count));
                }
                byte[] done = new byte[4];
                putU32(done, 0, mtime);
                sendRequest("DONE", done);
                SyncResponse response = readResponse();
                if (!"OKAY".equals(response.id)) {
                    throw new AdbException("Unexpected ADB sync response: " + response.id);
                }
            } catch (AdbException e) {
                throw e;
            } catch (Exception e) {
                throw asAdbException("Cannot upload " + remotePath, e);
            }
        }

        private void sendRequest(String id, byte[] payload) throws AdbException {
            byte[] name = id.getBytes(StandardCharsets.US_ASCII);
            if (name.length != 4) throw new AdbException("Invalid ADB sync request id");
            byte[] header = new byte[8];
            System.arraycopy(name, 0, header, 0, 4);
            putU32(header, 4, payload.length);
            try {
                channel.write(concat(header, payload));
            } catch (IOException e) {
                throw asAdbException("Cannot send ADB sync request", e);
            }
        }

        private SyncResponse readResponse() throws AdbException {
            byte[] header = readFully(8);
            String id = new String(header, 0, 4, StandardCharsets.US_ASCII);
            long first = u32(header, 4);
            byte[] data;

            // Sync messages are not all length-prefixed. Only DATA/FAIL use
            // the second word as a payload length; DENT/STAT carry fields there.
            if ("DENT".equals(id)) {
                byte[] rest = readFully(12);
                int nameLength = (int) u32(rest, 8);
                if (nameLength < 0 || nameLength > 4096) {
                    throw new AdbException("Invalid ADB directory entry name size");
                }
                data = concat(Arrays.copyOfRange(header, 4, 8), rest);
                data = concat(data, readFully(nameLength));
            } else if ("STAT".equals(id)) {
                data = concat(Arrays.copyOfRange(header, 4, 8), readFully(8));
            } else if ("DONE".equals(id) || "OKAY".equals(id)) {
                data = new byte[0];
            } else if ("DATA".equals(id) || "FAIL".equals(id)) {
                if (first > 16 * 1024 * 1024) {
                    throw new AdbException("Invalid ADB sync response size");
                }
                data = readFully((int) first);
                if ("FAIL".equals(id)) {
                    throw new AdbException(new String(data, StandardCharsets.UTF_8).trim());
                }
            } else {
                throw new AdbException("Unexpected ADB sync response: " + id);
            }
            return new SyncResponse(id, data);
        }

        private byte[] readFully(int length) throws AdbException {
            byte[] result = new byte[length];
            int offset = 0;
            try {
                while (offset < length) {
                    if (current == null || currentOffset >= current.length) {
                        current = channel.take(IO_TIMEOUT);
                        currentOffset = 0;
                        if (current == null) throw new AdbException("ADB sync channel closed");
                    }
                    int count = Math.min(length - offset, current.length - currentOffset);
                    System.arraycopy(current, currentOffset, result, offset, count);
                    currentOffset += count;
                    offset += count;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AdbException("ADB sync interrupted", e);
            }
            return result;
        }

        @Override
        public void close() {
            channel.close();
        }
    }

    private static final class SyncResponse {
        final String id;
        final byte[] data;

        SyncResponse(String id, byte[] data) {
            this.id = id;
            this.data = data;
        }
    }
}
