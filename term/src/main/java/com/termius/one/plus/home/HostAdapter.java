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
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.termius.one.plus.R;

import java.util.ArrayList;
import java.util.List;

/** Adapter behind the Termius-style host list. */
public class HostAdapter extends BaseAdapter {

    public interface Listener {
        void onHostClick(Host host);

        void onHostMenu(Host host, View anchor);
    }

    private static final int[] AVATAR_COLORS = {
            R.color.avatar_1,
            R.color.avatar_2,
            R.color.avatar_3,
            R.color.avatar_4,
            R.color.avatar_5,
            R.color.avatar_6
    };

    private final Context context;
    private final LayoutInflater inflater;
    private final Listener listener;
    private final List<Host> hosts = new ArrayList<>();

    public HostAdapter(Context context, Listener listener) {
        this.context = context;
        this.inflater = LayoutInflater.from(context);
        this.listener = listener;
    }

    public void setHosts(List<Host> newHosts) {
        hosts.clear();
        if (newHosts != null) hosts.addAll(newHosts);
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return hosts.size();
    }

    @Override
    public Host getItem(int position) {
        return hosts.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_host, parent, false);
            holder = new ViewHolder();
            holder.avatar = convertView.findViewById(R.id.host_avatar);
            holder.name = convertView.findViewById(R.id.host_name);
            holder.meta = convertView.findViewById(R.id.host_meta);
            holder.more = convertView.findViewById(R.id.host_more);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        final Host host = getItem(position);

        holder.avatar.setText(host.initial());
        Drawable background = ContextCompat.getDrawable(context, R.drawable.bg_avatar);
        if (background != null) {
            background = background.mutate();
            background.setTint(avatarColor(host));
            holder.avatar.setBackground(background);
        }

        holder.name.setText(host.displayLabel());
        holder.meta.setText(host.subtitle());

        holder.more.setOnClickListener(v -> {
            if (listener != null) listener.onHostMenu(host, v);
        });

        convertView.setOnClickListener(v -> {
            if (listener != null) listener.onHostClick(host);
        });
        convertView.setOnLongClickListener(v -> {
            if (listener != null) listener.onHostMenu(host, v);
            return true;
        });

        return convertView;
    }

    private int avatarColor(Host host) {
        int hash = host.id == null ? 0 : host.id.hashCode();
        int index = (hash & 0x7fffffff) % AVATAR_COLORS.length;
        return ContextCompat.getColor(context, AVATAR_COLORS[index]);
    }

    private static class ViewHolder {
        TextView avatar;
        TextView name;
        TextView meta;
        ImageButton more;
    }
}
