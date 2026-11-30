/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty;

import android.content.Intent;
import android.os.Bundle;
import android.view.MenuItem;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;

import com.nothing.thirdparty.fragments.GlyphMatrixSettingsFragment;

/**
 * Main Glyph Matrix Settings Activity.
 * Hosts the GlyphMatrixSettingsFragment.
 */
public class GlyphMatrixSettingsActivity extends CollapsingToolbarBaseActivity {

    private GlyphMatrixSettingsFragment mFragment;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        GlyphService.startAllServices(this);

        FragmentManager fragmentManager = getSupportFragmentManager();
        Fragment fragment = fragmentManager.findFragmentById(R.id.content_frame);
        if (fragment == null) {
            mFragment = new GlyphMatrixSettingsFragment();
            fragmentManager.beginTransaction()
                    .add(R.id.content_frame, mFragment)
                    .commit();
        } else if (fragment instanceof GlyphMatrixSettingsFragment) {
            mFragment = (GlyphMatrixSettingsFragment) fragment;
        }

        if (getActionBar() != null) {
            getActionBar().setDisplayHomeAsUpEnabled(true);
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            onBackPressed();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        // Forward new intent to fragment if needed
        if (mFragment != null && mFragment.isAdded()) {
            // Fragment will handle updates in onResume
        }
    }
}
