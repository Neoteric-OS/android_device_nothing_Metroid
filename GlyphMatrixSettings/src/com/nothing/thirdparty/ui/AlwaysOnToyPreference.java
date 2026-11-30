/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.nothing.thirdparty.R;

/**
 * Preference row for the Always-On Glyph Toy selector that displays the
 * currently selected toy's circular matrix icon in its trailing widget slot.
 */
public class AlwaysOnToyPreference extends Preference {
    @Nullable
    private Drawable mToyIcon;

    public AlwaysOnToyPreference(@NonNull Context context, @Nullable AttributeSet attrs,
            int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
        setWidgetLayoutResource(R.layout.preference_widget_toy_icon);
    }

    public AlwaysOnToyPreference(@NonNull Context context, @Nullable AttributeSet attrs,
            int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setWidgetLayoutResource(R.layout.preference_widget_toy_icon);
    }

    public AlwaysOnToyPreference(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setWidgetLayoutResource(R.layout.preference_widget_toy_icon);
    }

    public AlwaysOnToyPreference(@NonNull Context context) {
        super(context);
        setWidgetLayoutResource(R.layout.preference_widget_toy_icon);
    }

    public void setToyIcon(@Nullable Drawable icon) {
        if (mToyIcon != icon) {
            mToyIcon = icon;
            notifyChanged();
        }
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        View view = holder.findViewById(R.id.always_on_toy_icon);
        if (view instanceof ImageView) {
            ImageView iconView = (ImageView) view;
            if (mToyIcon != null) {
                iconView.setVisibility(View.VISIBLE);
                iconView.setImageDrawable(mToyIcon);
                iconView.setAlpha(isEnabled() ? 1.0f : 0.38f);
            } else {
                iconView.setImageDrawable(null);
                iconView.setVisibility(View.GONE);
            }
        }
    }
}
