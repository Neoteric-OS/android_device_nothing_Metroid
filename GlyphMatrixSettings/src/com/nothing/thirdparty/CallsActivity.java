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
import com.nothing.thirdparty.fragments.CallsFragment;
import com.nothing.thirdparty.fragments.ContactAnimationsFragment;

/**
 * Hosts the per-SIM and per-contact Calls animation screens.
 */
public class CallsActivity extends CollapsingToolbarBaseActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String screen = getIntent().getStringExtra(Constants.EXTRA_SCREEN);
        Fragment fragment;
        if (Constants.SCREEN_CONTACT_CALL_ANIMATIONS.equals(screen)) {
            setTitle(R.string.glyph_call_contact_animations_title);
            fragment = new ContactAnimationsFragment();
        } else if (Constants.SCREEN_CONTACT_CALL_ANIMATION_PICKER.equals(screen)) {
            String contactName = getIntent().getStringExtra(Constants.EXTRA_CONTACT_NAME);
            setTitle(TextUtils.isEmpty(contactName)
                    ? getString(R.string.glyph_call_style_title)
                    : getString(R.string.glyph_call_contact_animation_picker_title, contactName));
            fragment = new CallsFragment();
        } else {
            int slot = getIntent().getIntExtra(Constants.EXTRA_CALL_SIM_SLOT, 0);
            String carrier = getIntent().getStringExtra(Constants.EXTRA_CALL_CARRIER);
            if (slot > 0) {
                setTitle(getString(R.string.glyph_call_sim_title, slot,
                        TextUtils.isEmpty(carrier) ? "SIM" : carrier));
            } else {
                setTitle(R.string.glyph_calls_category);
            }
            fragment = new CallsFragment();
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
