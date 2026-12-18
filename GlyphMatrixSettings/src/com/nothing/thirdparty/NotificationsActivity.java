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
import com.nothing.thirdparty.fragments.ContactAnimationsFragment;
import com.nothing.thirdparty.fragments.NotificationAnimationPickerFragment;
import com.nothing.thirdparty.fragments.NotificationAppAnimationsFragment;
import com.nothing.thirdparty.fragments.NotificationsFragment;

/**
 * Hosts the Notifications screen and its sub-screens (app picker, per-app animations,
 * per-contact animations, and animation pickers).
 */
public class NotificationsActivity extends CollapsingToolbarBaseActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String screen = getIntent().getStringExtra(Constants.EXTRA_SCREEN);
        Fragment fragment;
        if (Constants.SCREEN_NOTIFICATION_APPS.equals(screen)) {
            setTitle(R.string.glyph_notification_apps_title);
            fragment = new NotificationsFragment();
        } else if (Constants.SCREEN_NOTIFICATION_APP_ANIMATIONS.equals(screen)) {
            setTitle(R.string.glyph_notification_app_animations_title);
            fragment = new NotificationAppAnimationsFragment();
        } else if (Constants.SCREEN_NOTIFICATION_APP_ANIMATION_PICKER.equals(screen)) {
            String appName = getIntent().getStringExtra(Constants.EXTRA_NOTIFICATION_APP_NAME);
            setTitle(TextUtils.isEmpty(appName)
                    ? getString(R.string.glyph_notification_title)
                    : getString(R.string.glyph_notification_app_animation_picker_title, appName));
            fragment = new NotificationAnimationPickerFragment();
        } else if (Constants.SCREEN_CONTACT_NOTIFICATION_ANIMATIONS.equals(screen)) {
            setTitle(R.string.glyph_notification_contact_animations_title);
            fragment = new ContactAnimationsFragment();
        } else if (Constants.SCREEN_CONTACT_NOTIFICATION_ANIMATION_PICKER.equals(screen)) {
            String contactName = getIntent().getStringExtra(Constants.EXTRA_CONTACT_NAME);
            setTitle(TextUtils.isEmpty(contactName)
                    ? getString(R.string.glyph_notification_title)
                    : getString(R.string.glyph_notification_app_animation_picker_title,
                            contactName));
            fragment = new NotificationAnimationPickerFragment();
        } else {
            setTitle(R.string.glyph_notification_title);
            fragment = new NotificationsFragment();
        }
        if (getSupportFragmentManager().findFragmentById(
                com.android.settingslib.collapsingtoolbar.R.id.content_frame) == null) {
            getSupportFragmentManager().beginTransaction()
                    .add(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            fragment).commit();
        }
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
    }
}
