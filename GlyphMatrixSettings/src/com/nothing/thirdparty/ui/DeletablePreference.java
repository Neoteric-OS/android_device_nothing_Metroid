/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.nothing.thirdparty.R;

/**
 * Preference row with an optional trailing delete (trash) action button
 * and optional inline title icon.
 */
public final class DeletablePreference extends Preference {
    private View.OnClickListener mDeleteClickListener;
    private CharSequence mDeleteContentDescription;
    private Runnable mOnBindListener;
    private CharSequence mInlineLabel;
    private Drawable mInlineIcon;
    private CharSequence mCachedInlineTitle;
    private int mCachedIconSize = -1;

    public DeletablePreference(Context context) {
        super(context);
        setWidgetLayoutResource(R.layout.preference_widget_delete);
    }

    public void setInlineTitleIcon(CharSequence label, Drawable smallIcon) {
        mInlineLabel = label;
        mInlineIcon = smallIcon;
        mCachedInlineTitle = null;
        mCachedIconSize = -1;
        setTitle(label);
    }

    public void setOnDeleteClickListener(View.OnClickListener listener) {
        mDeleteClickListener = listener;
        notifyChanged();
    }

    public void setDeleteContentDescription(CharSequence description) {
        mDeleteContentDescription = description;
        notifyChanged();
    }

    public void setOnBindListener(Runnable listener) {
        mOnBindListener = listener;
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        if (mOnBindListener != null) {
            mOnBindListener.run();
        }
        if (mInlineIcon != null && mInlineLabel != null) {
            TextView titleView = (TextView) holder.findViewById(android.R.id.title);
            if (titleView != null) {
                int iconSize = Math.max(1, Math.round(titleView.getTextSize()));
                if (mCachedInlineTitle == null || mCachedIconSize != iconSize) {
                    mCachedIconSize = iconSize;
                    mCachedInlineTitle = GlyphPreferenceUtils.prependInlineIcon(
                            getContext(), mInlineLabel, mInlineIcon, iconSize);
                }
                titleView.setText(mCachedInlineTitle);
            }
        }
        ImageView deleteButton = (ImageView) holder.findViewById(R.id.delete_widget_button);
        if (deleteButton == null) return;
        if (mDeleteClickListener != null) {
            deleteButton.setVisibility(View.VISIBLE);
            deleteButton.setOnClickListener(mDeleteClickListener);
            if (mDeleteContentDescription != null) {
                deleteButton.setContentDescription(mDeleteContentDescription);
            }
        } else {
            deleteButton.setVisibility(View.GONE);
            deleteButton.setOnClickListener(null);
        }
    }
}
