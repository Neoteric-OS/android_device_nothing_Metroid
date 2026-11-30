/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty;

import android.os.Bundle;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;
import com.nothing.thirdparty.fragments.NotificationsFragment;
import com.nothing.thirdparty.constants.Constants;

/**
 * Hosts the Notifications screen and its notification-app picker sub-screen.
 */
public class NotificationsActivity extends CollapsingToolbarBaseActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String screen = getIntent().getStringExtra(Constants.EXTRA_SCREEN);
        if (Constants.SCREEN_NOTIFICATION_APPS.equals(screen)) {
            setTitle(R.string.glyph_notification_apps_title);
        } else {
            setTitle(R.string.glyph_notifications_category);
        }
        if (getSupportFragmentManager().findFragmentById(
                com.android.settingslib.collapsingtoolbar.R.id.content_frame) == null) {
            getSupportFragmentManager().beginTransaction()
                    .add(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            new NotificationsFragment()).commit();
        }
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
    }
}
