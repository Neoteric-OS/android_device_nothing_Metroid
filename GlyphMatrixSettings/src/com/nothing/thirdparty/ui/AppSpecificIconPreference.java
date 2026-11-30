/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

/**
 * Preference row for an essential app that displays a small app icon inline at the
 * start of its title while reserving the main preference icon for the Glyph icon.
 */
public final class AppSpecificIconPreference extends Preference {
    private final CharSequence mAppLabel;
    private final Drawable mSmallAppIcon;
    private CharSequence mCachedInlineTitle;
    private int mCachedIconSize = -1;

    public AppSpecificIconPreference(Context context, CharSequence appLabel, Drawable smallAppIcon) {
        super(context);
        mAppLabel = appLabel;
        mSmallAppIcon = smallAppIcon;
        setTitle(appLabel);
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        TextView titleView = (TextView) holder.findViewById(android.R.id.title);
        if (titleView == null || mSmallAppIcon == null) return;
        int iconSize = Math.max(1, Math.round(titleView.getTextSize()));
        if (mCachedInlineTitle == null || mCachedIconSize != iconSize) {
            mCachedIconSize = iconSize;
            mCachedInlineTitle = GlyphPreferenceUtils.prependInlineIcon(
                    getContext(), mAppLabel, mSmallAppIcon, iconSize);
        }
        titleView.setText(mCachedInlineTitle);
    }
}
