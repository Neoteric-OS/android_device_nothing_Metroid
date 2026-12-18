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
import com.nothing.thirdparty.ui.AppIconLoader;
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
    private AppIconLoader mIconLoader;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_app_picker_preferences, rootKey);
        mIconLoader = new AppIconLoader(requireContext());
        loadApps();
    }

    @Override
    public void onDestroy() {
        mMainHandler.removeCallbacksAndMessages(null);
        mExecutor.shutdownNow();
        if (mIconLoader != null) {
            mIconLoader.shutdown();
            mIconLoader = null;
        }
        super.onDestroy();
    }

    private void loadApps() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_APP_PICKER);
        AppIconLoader iconLoader = mIconLoader;
        if (category == null || iconLoader == null) return;
        Context appContext = requireContext().getApplicationContext();
        mExecutor.execute(() -> {
            List<GlyphPreferenceUtils.AppEntry> items =
                    GlyphPreferenceUtils.loadLaunchableAppInfos(
                            appContext, iconLoader.getExecutor());
            if (Thread.currentThread().isInterrupted()) return;

            mMainHandler.post(() -> {
                if (!isAdded() || mIconLoader == null) return;
                Context uiContext = requireContext();
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(uiContext);
                Set<String> essentialSet = new HashSet<>(prefs.getStringSet(
                        GlyphNotificationService.PREF_ESSENTIAL_APPS, Collections.emptySet()));

                category.removeAll();
                int preloadRemaining = AppIconLoader.INITIAL_PRELOAD_COUNT;
                for (GlyphPreferenceUtils.AppEntry item : items) {
                    SwitchPreferenceCompat pref = mIconLoader.createSwitchPreference(
                            uiContext, item);
                    pref.setPersistent(false);
                    pref.setKey("essential_app_" + item.packageName);
                    pref.setTitle(item.label);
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
                    if (preloadRemaining > 0) {
                        mIconLoader.requestIcon(pref, item);
                        preloadRemaining--;
                    }
                }
            });
        });
    }
}
