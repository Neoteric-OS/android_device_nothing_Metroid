/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty;

import android.os.Bundle;
import android.text.TextUtils;

import androidx.fragment.app.Fragment;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.fragments.EssentialAppIconsFragment;
import com.nothing.thirdparty.fragments.EssentialAppsPickerFragment;
import com.nothing.thirdparty.fragments.EssentialContactIconsFragment;
import com.nothing.thirdparty.fragments.EssentialIconPickerFragment;
import com.nothing.thirdparty.fragments.EssentialNotificationFragment;

/**
 * Hosts the Essential Notifications screen and dispatches its sub-screens
 * to dedicated fragments.
 */
public class EssentialNotificationActivity extends CollapsingToolbarBaseActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String screen = getIntent().getStringExtra(Constants.EXTRA_SCREEN);
        Fragment fragment;
        if (Constants.SCREEN_ESSENTIAL_APP_ICONS.equals(screen)) {
            setTitle(R.string.glyph_essential_notification_app_icons_title);
            fragment = new EssentialAppIconsFragment();
        } else if (Constants.SCREEN_ESSENTIAL_APP_ICON_PICKER.equals(screen)) {
            String appName = getIntent().getStringExtra(Constants.EXTRA_ESSENTIAL_APP_NAME);
            setTitle(TextUtils.isEmpty(appName)
                    ? getString(R.string.glyph_essential_notification_icon_title)
                    : getString(R.string.glyph_essential_notification_app_icon_dialog, appName));
            fragment = new EssentialIconPickerFragment();
        } else if (Constants.SCREEN_ESSENTIAL_CONTACT_ICONS.equals(screen)) {
            setTitle(R.string.glyph_essential_notification_contact_icons_title);
            fragment = new EssentialContactIconsFragment();
        } else if (Constants.SCREEN_ESSENTIAL_CONTACT_ICON_PICKER.equals(screen)) {
            String contactName = getIntent().getStringExtra(Constants.EXTRA_CONTACT_NAME);
            setTitle(TextUtils.isEmpty(contactName)
                    ? getString(R.string.glyph_essential_notification_icon_title)
                    : getString(R.string.glyph_essential_notification_app_icon_dialog,
                            contactName));
            fragment = new EssentialIconPickerFragment();
        } else if (Constants.SCREEN_ESSENTIAL_APPS.equals(screen)) {
            setTitle(R.string.essential_notification_apps_title);
            fragment = new EssentialAppsPickerFragment();
        } else {
            setTitle(R.string.essential_notification_title);
            fragment = new EssentialNotificationFragment();
        }
        if (getSupportFragmentManager().findFragmentById(
                com.android.settingslib.collapsingtoolbar.R.id.content_frame) == null) {
            getSupportFragmentManager().beginTransaction()
                    .add(com.android.settingslib.collapsingtoolbar.R.id.content_frame, fragment)
                    .commit();
        }
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
    }
}
