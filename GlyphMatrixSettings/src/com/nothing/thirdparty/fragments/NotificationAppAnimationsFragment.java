/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.NotificationsActivity;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.ui.AppIconLoader;
import com.nothing.thirdparty.ui.DeletablePreference;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lists apps enabled for notification animations and lets the user assign or
 * remove per-app notification animations ({@link Constants#SCREEN_NOTIFICATION_APP_ANIMATIONS}).
 */
public class NotificationAppAnimationsFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_CATEGORY_CUSTOMIZED = "category_customized_notification_apps";
    private static final String KEY_CATEGORY_ALL = "category_all_notification_apps";

    private static final class AppAnimationRowData {
        final GlyphPreferenceUtils.AppEntry app;
        final String overrideAnimation;
        final String animationLabel;

        AppAnimationRowData(GlyphPreferenceUtils.AppEntry app, String overrideAnimation,
                String animationLabel) {
            this.app = app;
            this.overrideAnimation = overrideAnimation;
            this.animationLabel = animationLabel;
        }
    }

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private AppIconLoader mIconLoader;
    private List<GlyphPreferenceUtils.AppEntry> mLaunchableApps;
    private int mLoadGeneration;
    private boolean mInitialLoadDispatched;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_notification_app_animations_preferences, rootKey);
        mIconLoader = new AppIconLoader(requireContext());
        mInitialLoadDispatched = true;
        loadAppRows();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mInitialLoadDispatched) {
            mInitialLoadDispatched = false;
            return;
        }
        loadAppRows();
    }

    @Override
    public void onDestroy() {
        mMainHandler.removeCallbacksAndMessages(null);
        mExecutor.shutdownNow();
        if (mIconLoader != null) {
            mIconLoader.shutdown();
            mIconLoader = null;
        }
        mLaunchableApps = null;
        super.onDestroy();
    }

    private void loadAppRows() {
        PreferenceCategory customizedCategory = findPreference(KEY_CATEGORY_CUSTOMIZED);
        PreferenceCategory allCategory = findPreference(KEY_CATEGORY_ALL);
        AppIconLoader iconLoader = mIconLoader;
        if (customizedCategory == null || allCategory == null || iconLoader == null) return;

        Context appContext = requireContext().getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        String globalAnimation = prefs.getString(Constants.NOTIFICATION_ANIMATION,
                Constants.DEFAULT_NOTIFICATION_ANIMATION);
        List<GlyphPreferenceUtils.AppEntry> cachedApps = mLaunchableApps;

        int generation = ++mLoadGeneration;
        mExecutor.execute(() -> {
            List<GlyphPreferenceUtils.AppEntry> launchable = cachedApps != null
                    ? cachedApps
                    : GlyphPreferenceUtils.loadLaunchableAppInfos(
                            appContext, iconLoader.getExecutor());
            if (Thread.currentThread().isInterrupted()) return;

            List<CallsFragment.StyleOption> options =
                    NotificationsFragment.getNotificationStyleOptions(appContext);
            Map<String, String> styleLabels = new HashMap<>(options.size());
            for (CallsFragment.StyleOption option : options) {
                styleLabels.put(option.value, option.label);
            }
            String defaultOptionLabel = options.isEmpty() ? null : options.get(0).label;
            String globalLabel = resolveStyleLabel(
                    styleLabels, defaultOptionLabel, globalAnimation);

            List<AppAnimationRowData> customized = new ArrayList<>();
            List<AppAnimationRowData> others = new ArrayList<>();

            for (GlyphPreferenceUtils.AppEntry entry : launchable) {
                if (!AnimationOverridesStore.isAppEnabledForNotificationAnimations(
                        prefs, entry.packageName)) {
                    continue;
                }
                String overrideAnim = AnimationOverridesStore.getAppNotificationAnimation(
                        prefs, entry.packageName);
                if (overrideAnim != null) {
                    String label = resolveStyleLabel(
                            styleLabels, defaultOptionLabel, overrideAnim);
                    customized.add(new AppAnimationRowData(entry, overrideAnim, label));
                } else {
                    others.add(new AppAnimationRowData(entry, null, globalLabel));
                }
            }

            mMainHandler.post(() -> {
                if (!isAdded() || generation != mLoadGeneration || mIconLoader == null) return;
                mLaunchableApps = launchable;
                bindAppRows(customizedCategory, allCategory, customized, others);
            });
        });
    }

    private void bindAppRows(PreferenceCategory customizedCategory,
            PreferenceCategory allCategory,
            List<AppAnimationRowData> customized,
            List<AppAnimationRowData> others) {
        Context uiContext = requireContext();
        customizedCategory.removeAll();
        allCategory.removeAll();

        if (customized.isEmpty() && others.isEmpty()) {
            customizedCategory.setVisible(false);
            allCategory.setVisible(true);
            Preference empty = new Preference(uiContext);
            empty.setSelectable(false);
            empty.setPersistent(false);
            empty.setTitle(R.string.glyph_notification_app_animations_none);
            allCategory.addPreference(empty);
            return;
        }

        int preloadRemaining = AppIconLoader.INITIAL_PRELOAD_COUNT;

        customizedCategory.setVisible(!customized.isEmpty());
        for (AppAnimationRowData row : customized) {
            DeletablePreference pref = mIconLoader.createDeletablePreference(uiContext, row.app);
            pref.setPersistent(false);
            pref.setKey("notif_app_custom_" + row.app.packageName);
            pref.setTitle(row.app.label);
            pref.setSummary(getString(R.string.glyph_notification_app_animation_current,
                    row.animationLabel));
            pref.setOnPreferenceClickListener(clicked -> {
                openAppAnimationPicker(row.app);
                return true;
            });
            pref.setOnDeleteClickListener(v -> {
                AnimationOverridesStore.clearAppNotificationAnimation(
                        PreferenceManager.getDefaultSharedPreferences(uiContext),
                        row.app.packageName);
                Toast.makeText(uiContext,
                        getString(R.string.glyph_notification_app_animation_removed,
                                row.app.label),
                        Toast.LENGTH_SHORT).show();
                loadAppRows();
            });
            customizedCategory.addPreference(pref);
            if (preloadRemaining > 0) {
                mIconLoader.requestIcon(pref, row.app);
                preloadRemaining--;
            }
        }

        allCategory.setVisible(!others.isEmpty());
        for (AppAnimationRowData row : others) {
            Preference pref = mIconLoader.createPreference(uiContext, row.app);
            pref.setPersistent(false);
            pref.setKey("notif_app_default_" + row.app.packageName);
            pref.setTitle(row.app.label);
            pref.setSummary(getString(
                    R.string.glyph_notification_app_animation_default_summary,
                    row.animationLabel));
            pref.setOnPreferenceClickListener(clicked -> {
                openAppAnimationPicker(row.app);
                return true;
            });
            allCategory.addPreference(pref);
            if (preloadRemaining > 0) {
                mIconLoader.requestIcon(pref, row.app);
                preloadRemaining--;
            }
        }
    }

    private static String resolveStyleLabel(Map<String, String> styleLabels,
            @Nullable String defaultOptionLabel, @Nullable String value) {
        String target = value == null ? Constants.DEFAULT_NOTIFICATION_ANIMATION : value;
        String label = styleLabels.get(target);
        if (label != null) return label;
        return defaultOptionLabel != null ? defaultOptionLabel : target;
    }

    private void openAppAnimationPicker(GlyphPreferenceUtils.AppEntry app) {
        startActivity(new Intent(requireContext(), NotificationsActivity.class)
                .putExtra(Constants.EXTRA_SCREEN,
                        Constants.SCREEN_NOTIFICATION_APP_ANIMATION_PICKER)
                .putExtra(Constants.EXTRA_NOTIFICATION_PACKAGE, app.packageName)
                .putExtra(Constants.EXTRA_NOTIFICATION_APP_NAME, app.label.toString()));
    }
}
