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

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Tiny JSON/SharedPreferences backed store for {@link Host} entries.
 *
 * <p>Kept deliberately dependency-free (no Room) so the project keeps
 * building with the original Gradle/AGP toolchain.</p>
 */
public final class HostStore {
    private static final String TAG = "HostStore";
    private static final String PREFS_NAME = "termoneplus_hosts";
    private static final String KEY_HOSTS = "hosts";

    private HostStore() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static List<Host> load(Context context) {
        List<Host> hosts = new ArrayList<>();
        String raw = prefs(context).getString(KEY_HOSTS, null);
        if (raw == null || raw.isEmpty()) return hosts;
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject json = array.optJSONObject(i);
                if (json != null) hosts.add(Host.fromJson(json));
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to read saved hosts", e);
        }
        return hosts;
    }

    public static void save(Context context, List<Host> hosts) {
        JSONArray array = new JSONArray();
        for (Host host : hosts) {
            try {
                array.put(host.toJson());
            } catch (Exception e) {
                Log.w(TAG, "Failed to serialize host", e);
            }
        }
        prefs(context).edit().putString(KEY_HOSTS, array.toString()).apply();
    }

    public static Host find(Context context, String id) {
        if (id == null) return null;
        for (Host host : load(context)) {
            if (id.equals(host.id)) return host;
        }
        return null;
    }

    public static void addOrUpdate(Context context, Host host) {
        List<Host> hosts = load(context);
        boolean replaced = false;
        for (int i = 0; i < hosts.size(); i++) {
            if (hosts.get(i).id.equals(host.id)) {
                hosts.set(i, host);
                replaced = true;
                break;
            }
        }
        if (!replaced) hosts.add(host);
        save(context, hosts);
    }

    public static void delete(Context context, String id) {
        List<Host> hosts = load(context);
        for (int i = hosts.size() - 1; i >= 0; i--) {
            if (hosts.get(i).id.equals(id)) hosts.remove(i);
        }
        save(context, hosts);
    }
}
