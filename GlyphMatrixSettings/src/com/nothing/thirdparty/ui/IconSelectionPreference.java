/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.nothing.thirdparty.R;

/**
 * Preference row for the notification icon picker displaying a larger circular
 * matrix icon with a selection ring instead of a radio button.
 */
public final class IconSelectionPreference extends Preference {
    private boolean mSelected;
    private final int mIconContainerSizePx;

    public IconSelectionPreference(Context context, int iconContainerSizePx) {
        super(context);
        mIconContainerSizePx = iconContainerSizePx;
    }

    public void setSelected(boolean selected) {
        if (mSelected != selected) {
            mSelected = selected;
            notifyChanged();
        }
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        View iconView = holder.findViewById(android.R.id.icon);
        if (iconView instanceof ImageView) {
            ImageView imageView = (ImageView) iconView;
            ViewGroup.LayoutParams lp = imageView.getLayoutParams();
            if (lp != null) {
                lp.width = mIconContainerSizePx;
                lp.height = mIconContainerSizePx;
                imageView.setLayoutParams(lp);
            }
            imageView.setMaxWidth(mIconContainerSizePx);
            imageView.setMaxHeight(mIconContainerSizePx);
            imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            imageView.setBackgroundResource(mSelected
                    ? R.drawable.bg_toy_selected_ring
                    : R.drawable.bg_toy_unselected);
        }
    }
}
