/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty;

import android.os.Bundle;
import android.view.MenuItem;

import androidx.annotation.NonNull;
import androidx.fragment.app.FragmentManager;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;

import com.nothing.thirdparty.fragments.GlyphMatrixSettingsFragment;

/**
 * Main Glyph Matrix Settings Activity.
 * Hosts the GlyphMatrixSettingsFragment.
 */
public class GlyphMatrixSettingsActivity extends CollapsingToolbarBaseActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        GlyphService.startAllServices(this);

        FragmentManager fragmentManager = getSupportFragmentManager();
        if (fragmentManager.findFragmentById(R.id.content_frame) == null) {
            fragmentManager.beginTransaction()
                    .add(R.id.content_frame, new GlyphMatrixSettingsFragment())
                    .commit();
        }

        if (getActionBar() != null) {
            getActionBar().setDisplayHomeAsUpEnabled(true);
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            getOnBackPressedDispatcher().onBackPressed();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
