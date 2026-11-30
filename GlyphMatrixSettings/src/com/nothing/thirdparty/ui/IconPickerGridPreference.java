/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.adapter.IconPickerGridAdapter;

/**
 * Preference hosting an inline non-scrolling {@link RecyclerView} grid of Glyph icons.
 */
public final class IconPickerGridPreference extends Preference {
    private final IconPickerGridAdapter mAdapter;
    private final int mSpanCount;

    public IconPickerGridPreference(Context context, IconPickerGridAdapter adapter, int spanCount) {
        super(context);
        mAdapter = adapter;
        mSpanCount = spanCount;
        setLayoutResource(R.layout.preference_icon_picker_grid);
        setSelectable(false);
        setPersistent(false);
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        RecyclerView recycler = (RecyclerView) holder.findViewById(R.id.icon_picker_recycler_view);
        if (recycler == null) return;
        if (!(recycler.getLayoutManager() instanceof GridLayoutManager)
                || ((GridLayoutManager) recycler.getLayoutManager()).getSpanCount() != mSpanCount) {
            recycler.setLayoutManager(new GridLayoutManager(getContext(), mSpanCount));
        }
        if (recycler.getAdapter() != mAdapter) {
            recycler.setNestedScrollingEnabled(false);
            recycler.setItemAnimator(null);
            recycler.setAdapter(mAdapter);
        }
    }
}
