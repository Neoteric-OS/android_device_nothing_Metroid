/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty;

import android.os.Bundle;
import android.text.TextUtils;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;
import com.nothing.thirdparty.fragments.EssentialNotificationFragment;
import com.nothing.thirdparty.constants.Constants;

/**
 * Hosts the Essential Notifications screen and its app-specific icon and
 * essential-app picker sub-screens.
 */
public class EssentialNotificationActivity extends CollapsingToolbarBaseActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String screen = getIntent().getStringExtra(Constants.EXTRA_SCREEN);
        if (Constants.SCREEN_ESSENTIAL_APP_ICONS.equals(screen)) {
            setTitle(R.string.glyph_essential_notification_app_icons_title);
        } else if (Constants.SCREEN_ESSENTIAL_APP_ICON_PICKER.equals(screen)) {
            String appName = getIntent().getStringExtra(Constants.EXTRA_ESSENTIAL_APP_NAME);
            setTitle(TextUtils.isEmpty(appName)
                    ? getString(R.string.glyph_essential_notification_icon_title)
                    : getString(R.string.glyph_essential_notification_app_icon_dialog, appName));
        } else if (Constants.SCREEN_ESSENTIAL_APPS.equals(screen)) {
            setTitle(R.string.essential_notification_apps_title);
        } else {
            setTitle(R.string.essential_notifications_category);
        }
        if (getSupportFragmentManager().findFragmentById(
                com.android.settingslib.collapsingtoolbar.R.id.content_frame) == null) {
            getSupportFragmentManager().beginTransaction()
                    .add(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            new EssentialNotificationFragment()).commit();
        }
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
    }
}
