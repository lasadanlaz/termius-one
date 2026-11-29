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

import android.text.TextUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/**
 * A saved connection shown on the Termius-style home screen.
 *
 * <p>The app does not ship an SSH client of its own: a host simply stores the
 * command (usually {@code ssh user@host}) that is started in a new terminal
 * window.  A host can also represent a plain local login shell.</p>
 */
public class Host {
    public static final int DEFAULT_PORT = 22;

    public String id;
    public String label;
    public String address;
    public int port = DEFAULT_PORT;
    /** Optional custom command; when empty it is generated from address/port. */
    public String command;
    /** When true a plain login shell is started instead of an ssh command. */
    public boolean local;

    public Host() {
        this.id = UUID.randomUUID().toString();
    }

    public static Host localShell() {
        Host host = new Host();
        host.label = "Local shell";
        host.local = true;
        return host;
    }

    public String displayLabel() {
        if (!TextUtils.isEmpty(label)) return label.trim();
        if (!TextUtils.isEmpty(address)) return address.trim();
        if (local) return "Local shell";
        return "New host";
    }

    public String subtitle() {
        if (local) return "Local shell";
        StringBuilder sb = new StringBuilder();
        sb.append(TextUtils.isEmpty(address) ? "no address" : address.trim());
        if (port > 0 && port != DEFAULT_PORT) sb.append(':').append(port);
        return sb.toString();
    }

    /**
     * @return the command to run in the new terminal window, or {@code null}
     * for a plain login shell.
     */
    public String buildCommand() {
        if (local) return null;
        if (!TextUtils.isEmpty(command)) {
            String custom = command.trim();
            if (!custom.isEmpty()) return custom;
        }
        if (TextUtils.isEmpty(address)) return null;
        String target = address.trim();
        if (port > 0 && port != DEFAULT_PORT) {
            return "ssh -p " + port + " " + target;
        }
        return "ssh " + target;
    }

    public String previewText() {
        String cmd = buildCommand();
        return "Runs: " + (cmd == null ? "login shell" : cmd);
    }

    public String initial() {
        String source = displayLabel();
        if (TextUtils.isEmpty(source)) return "?";
        return source.substring(0, 1).toUpperCase();
    }

    public JSONObject toJson() throws JSONException {
        JSONObject json = new JSONObject();
        json.put("id", id);
        json.put("label", label == null ? "" : label);
        json.put("address", address == null ? "" : address);
        json.put("port", port);
        json.put("command", command == null ? "" : command);
        json.put("local", local);
        return json;
    }

    public static Host fromJson(JSONObject json) {
        Host host = new Host();
        host.id = json.optString("id", UUID.randomUUID().toString());
        host.label = json.optString("label", "");
        host.address = json.optString("address", "");
        host.port = json.optInt("port", DEFAULT_PORT);
        host.command = json.optString("command", "");
        host.local = json.optBoolean("local", false);
        return host;
    }
}
