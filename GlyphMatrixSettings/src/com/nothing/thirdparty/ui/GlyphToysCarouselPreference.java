/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

/**
 * Custom layout preference for the Glyph toys carousel that does not implement
 * {@code GroupSectionDividerMixin}, allowing SettingsTheme to group it inside
 * {@code category_toys} with bottom-only rounded corners.
 */
public class GlyphToysCarouselPreference extends Preference {
    private final View mRootView;

    public GlyphToysCarouselPreference(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public GlyphToysCarouselPreference(@NonNull Context context, @Nullable AttributeSet attrs,
            int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        TypedArray a = context.obtainStyledAttributes(
                attrs, androidx.preference.R.styleable.Preference, defStyleAttr, 0);
        int layoutResource = a.getResourceId(
                androidx.preference.R.styleable.Preference_android_layout, 0);
        a.recycle();
        if (layoutResource == 0) {
            throw new IllegalArgumentException(
                    "GlyphToysCarouselPreference requires an android:layout attribute");
        }
        setLayoutResource(
                com.android.settingslib.widget.preference.layout.R.layout.layout_preference_frame);
        setShouldDisableView(false);
        mRootView = LayoutInflater.from(getContext()).inflate(layoutResource, null, false);
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        holder.setDividerAllowedAbove(false);
        holder.setDividerAllowedBelow(false);
        holder.itemView.setFocusable(isSelectable());
        holder.itemView.setClickable(isSelectable());

        FrameLayout container = (FrameLayout) holder.itemView;
        container.removeAllViews();
        ViewGroup parent = (ViewGroup) mRootView.getParent();
        if (parent != null) {
            parent.removeView(mRootView);
        }
        container.addView(mRootView);
    }

    @Nullable
    public <T extends View> T findViewById(@IdRes int id) {
        return mRootView.findViewById(id);
    }
}
