/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * App picker screen for choosing which apps trigger Essential Notifications
 * ({@link Constants#SCREEN_ESSENTIAL_APPS}).
 */
public class EssentialAppsPickerFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_CATEGORY_APP_PICKER = "category_app_picker";

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_app_picker_preferences, rootKey);
        loadApps();
    }

    @Override
    public void onDestroy() {
        mMainHandler.removeCallbacksAndMessages(null);
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void loadApps() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_APP_PICKER);
        if (category == null) return;
        Context appContext = requireContext().getApplicationContext();
        mExecutor.execute(() -> {
            List<GlyphPreferenceUtils.AppEntry> items =
                    GlyphPreferenceUtils.loadLaunchableApps(appContext);

            mMainHandler.post(() -> {
                if (!isAdded()) return;
                Context uiContext = requireContext();
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(uiContext);
                Set<String> essentialSet = new HashSet<>(prefs.getStringSet(
                        GlyphNotificationService.PREF_ESSENTIAL_APPS, Collections.emptySet()));

                category.removeAll();
                for (GlyphPreferenceUtils.AppEntry item : items) {
                    SwitchPreferenceCompat pref = new SwitchPreferenceCompat(uiContext);
                    pref.setPersistent(false);
                    pref.setKey("essential_app_" + item.packageName);
                    pref.setTitle(item.label);
                    pref.setIcon(item.icon);
                    pref.setChecked(essentialSet.contains(item.packageName));
                    pref.setOnPreferenceChangeListener((p, newValue) -> {
                        boolean enabled = (Boolean) newValue;
                        if (enabled) essentialSet.add(item.packageName);
                        else essentialSet.remove(item.packageName);
                        prefs.edit()
                                .putStringSet(
                                        GlyphNotificationService.PREF_ESSENTIAL_APPS,
                                        new HashSet<>(essentialSet))
                                .apply();
                        GlyphNotificationService.refresh(uiContext);
                        return true;
                    });
                    category.addPreference(pref);
                }
            });
        });
    }
}
