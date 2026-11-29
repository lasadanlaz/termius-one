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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A saved connection shown on the Termius-style home screen.
 *
 * <p>SSH is implemented inside the app (JSch); a host stores the hostname/IP,
 * username, password and port. The legacy {@code command}/{@code local}
 * fields are kept only so hosts saved by older builds keep loading.</p>
 */
public class Host {
    public static final int DEFAULT_PORT = 22;

    private static final Pattern PORT_OPTION =
            Pattern.compile("(?:^|\\s)-p\\s*(\\d{1,5})(?=\\s|$)");

    public String id;
    public String label;
    /** Hostname or IP address. */
    public String address;
    public String username;
    public String password;
    public int port = DEFAULT_PORT;
    /** Legacy field, no longer executed for SSH hosts. */
    public String command;
    /** Legacy local-shell marker; the Terminal tab still uses it. */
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

    /**
     * Parse "user@host", "host", "ssh user@host" or "ssh -p 2222 user@host"
     * from the quick-connect box.
     */
    public static Host fromQuickConnect(String raw) {
        Host host = new Host();
        String input = raw == null ? "" : raw.trim();
        host.label = input;

        String target = input;
        if (target.regionMatches(true, 0, "ssh ", 0, 4)) {
            target = target.substring(4).trim();
        }

        Matcher matcher = PORT_OPTION.matcher(target);
        if (matcher.find()) {
            try {
                int parsed = Integer.parseInt(matcher.group(1));
                if (parsed > 0 && parsed <= 65535) host.port = parsed;
            } catch (NumberFormatException ignored) {
            }
            target = (target.substring(0, matcher.start()) + " " + target.substring(matcher.end()))
                    .trim();
        }

        int at = target.lastIndexOf('@');
        if (at > 0 && at < target.length() - 1) {
            host.username = target.substring(0, at).trim();
            host.address = target.substring(at + 1).trim();
        } else {
            host.address = target;
        }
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
        if (!TextUtils.isEmpty(username)) sb.append(username.trim()).append('@');
        sb.append(TextUtils.isEmpty(address) ? "no host" : address.trim());
        if (port > 0 && port != DEFAULT_PORT) sb.append(':').append(port);
        return sb.toString();
    }

    /** Kept for compatibility/preview; SSH no longer shells out to this. */
    public String buildCommand() {
        if (local) return null;
        if (TextUtils.isEmpty(address)) return null;
        StringBuilder sb = new StringBuilder("ssh");
        if (port > 0 && port != DEFAULT_PORT) sb.append(" -p ").append(port);
        if (!TextUtils.isEmpty(username)) sb.append(' ').append(username.trim()).append('@');
        sb.append(' ').append(address.trim());
        return sb.toString();
    }

    public String previewText() {
        if (local) return "Runs: login shell";
        return "SSH to " + subtitle();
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
        json.put("username", username == null ? "" : username);
        json.put("password", password == null ? "" : password);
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
        host.username = json.optString("username", "");
        host.password = json.optString("password", "");
        host.port = json.optInt("port", DEFAULT_PORT);
        host.command = json.optString("command", "");
        host.local = json.optBoolean("local", false);
        migrateLegacyAddress(host);
        return host;
    }

    /** Older builds stored "user@host" in the address field. */
    private static void migrateLegacyAddress(Host host) {
        if (!TextUtils.isEmpty(host.username) || TextUtils.isEmpty(host.address)) return;
        String target = host.address.trim();
        int at = target.lastIndexOf('@');
        if (at > 0 && at < target.length() - 1) {
            host.username = target.substring(0, at).trim();
            host.address = target.substring(at + 1).trim();
        }
    }
}
