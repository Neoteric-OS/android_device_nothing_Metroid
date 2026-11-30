/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.ImageView;

import androidx.preference.PreferenceViewHolder;

import com.android.settingslib.widget.SelectorWithWidgetPreference;
import com.nothing.thirdparty.R;

/**
 * SelectorWithWidgetPreference variant with a delete (trash) icon as the extra widget
 * instead of the default gear/settings icon.
 */
public class DeleteableSelectorPreference extends SelectorWithWidgetPreference {

    public DeleteableSelectorPreference(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    public DeleteableSelectorPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public DeleteableSelectorPreference(Context context) {
        super(context);
        init();
    }

    private void init() {
        // Use the same layout but we'll override the icon in onBindViewHolder
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);

        // Replace the gear icon with a trash can icon
        ImageView extraWidget = (ImageView) holder.findViewById(
                com.android.settingslib.widget.preference.selector.R.id.selector_extra_widget);
        if (extraWidget != null) {
            extraWidget.setImageResource(R.drawable.ic_trash_can);
            extraWidget.setContentDescription(getContext().getString(R.string.accessibility_delete_icon));
        }
    }
}