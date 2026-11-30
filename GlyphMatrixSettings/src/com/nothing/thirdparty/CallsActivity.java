/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty;

import android.os.Bundle;
import android.text.TextUtils;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.fragments.CallsFragment;

/**
 * Hosts the per-SIM Calls animation screen.
 */
public class CallsActivity extends CollapsingToolbarBaseActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int slot = getIntent().getIntExtra(Constants.EXTRA_CALL_SIM_SLOT, 0);
        String carrier = getIntent().getStringExtra(Constants.EXTRA_CALL_CARRIER);
        if (slot > 0) {
            setTitle(getString(R.string.glyph_call_sim_title, slot,
                    TextUtils.isEmpty(carrier) ? "SIM" : carrier));
        } else {
            setTitle(R.string.glyph_calls_category);
        }
        if (getSupportFragmentManager().findFragmentById(
                com.android.settingslib.collapsingtoolbar.R.id.content_frame) == null) {
            getSupportFragmentManager().beginTransaction()
                    .add(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            new CallsFragment()).commit();
        }
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
    }
}
