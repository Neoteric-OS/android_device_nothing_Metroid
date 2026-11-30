/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.NotificationsActivity;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.utils.GlyphAnimationAssets;
import com.nothing.thirdparty.utils.GlyphPreferenceUtils;
import com.nothing.thirdparty.utils.IconResourceLoader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Notifications screen: notification animations plus the notification app picker.
 * Notification icon selection is handled in Essential Notifications screen.
 */
public class NotificationsFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_CATEGORY_NOTIFICATION_ICONS_ANIMATIONS =
            "category_notification_icons_animations";
    private static final String KEY_CATEGORY_APP_PICKER = "category_app_picker";

    private GlyphMatrixPreviewView mPreview;
    private String mPreviewNotificationAnimation = Constants.ANIM_STYLE_STOCK;
    private boolean mNotificationAppsScreen;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mAppLoadExecutor = Executors.newSingleThreadExecutor();

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onDestroy() {
        mAppLoadExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        String screen = requireActivity().getIntent().getStringExtra(Constants.EXTRA_SCREEN);
        mNotificationAppsScreen = Constants.SCREEN_NOTIFICATION_APPS.equals(screen);
        setPreferencesFromResource(mNotificationAppsScreen
                ? R.xml.glyph_app_picker_preferences
                : R.xml.glyph_notifications_preferences, rootKey);
        if (mNotificationAppsScreen) {
            addNotificationAppPickerPreferences();
            return;
        }

        GlyphPreferenceUtils.bindSwitch(this, Constants.NOTIFICATION_ANIMATIONS_ENABLED,
                true, false, enabled -> {
                    if (enabled && !GlyphPreferenceUtils.hasNotificationListenerAccess(
                            requireContext())) {
                        startActivity(new Intent(
                                Constants.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                    }
                });
        bindAppPicker(Constants.NOTIFICATION_ANIMATION_APPS);
        addNotificationAnimationPreference();
        Preference notifApps = findPreference(Constants.NOTIFICATION_ANIMATION_APPS);
        if (notifApps != null) updateNotificationAppsSummary(notifApps);

        mPreview = GlyphPreferenceUtils.bindPreview(this);
        if (mPreview != null) {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
            mPreviewNotificationAnimation = prefs.getString(Constants.NOTIFICATION_ANIMATION,
                    Constants.DEFAULT_NOTIFICATION_ANIMATION);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mPreview != null) renderNotificationAnimationPreview();
        Preference notifApps = findPreference(Constants.NOTIFICATION_ANIMATION_APPS);
        if (notifApps != null) updateNotificationAppsSummary(notifApps);
    }

    @Override
    public void onPause() {
        if (mPreview != null) mPreview.stopAnimation();
        super.onPause();
    }

    private void addNotificationAnimationPreference() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_NOTIFICATION_ICONS_ANIMATIONS);
        if (category == null) return;

        IconResourceLoader iconLoader = IconResourceLoader.getInstance(requireContext());
        iconLoader.initialize();

        // Get notifications dynamically (notif_* prefix)
        List<String> notificationResources = iconLoader.getNotificationResourceNames();
        List<String> notificationLabels = iconLoader.getNotificationDisplayNames();

        List<String> allResources = new ArrayList<>();
        List<String> allLabels = new ArrayList<>();

        // Add stock option first
        allResources.add(Constants.ANIM_STYLE_STOCK);
        allLabels.add("Stock sweep");

        // Add notifications
        for (int i = 0; i < notificationResources.size(); i++) {
            allResources.add(notificationResources.get(i));
            allLabels.add(notificationLabels.get(i));
        }

        ListPreference animation = new ListPreference(requireContext());
        animation.setKey(Constants.NOTIFICATION_ANIMATION);
        animation.setTitle("Notification animation");
        animation.setDialogTitle("Notification animation");
        animation.setEntries(allLabels.toArray(new CharSequence[0]));
        animation.setEntryValues(allResources.toArray(new CharSequence[0]));
        animation.setValue(PreferenceManager.getDefaultSharedPreferences(requireContext())
                .getString(Constants.NOTIFICATION_ANIMATION,
                        Constants.DEFAULT_NOTIFICATION_ANIMATION));
        int selectedIndex = animation.findIndexOfValue(animation.getValue());
        if (selectedIndex >= 0 && selectedIndex < allLabels.size()) {
            animation.setSummary(allLabels.get(selectedIndex));
        }
        animation.setOnPreferenceChangeListener((preference, value) -> {
            if (!(value instanceof String)) return false;
            int index = animation.findIndexOfValue((String) value);
            if (index >= 0 && index < allLabels.size()) {
                preference.setSummary(allLabels.get(index));
            }
            mPreviewNotificationAnimation = (String) value;
            renderNotificationAnimationPreview();
            return true;
        });
        category.addPreference(animation);
    }

    private void bindAppPicker(String key) {
        Preference preference = findPreference(key);
        if (preference == null) return;
        preference.setOnPreferenceClickListener(p -> {
            startActivity(new Intent(requireContext(), NotificationsActivity.class)
                    .putExtra(Constants.EXTRA_SCREEN, Constants.SCREEN_NOTIFICATION_APPS));
            return true;
        });
    }

    private void updateNotificationAppsSummary(Preference preference) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        if (prefs.contains(Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS)) {
            Set<String> excluded = prefs.getStringSet(
                    Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS, Collections.emptySet());
            if (excluded.isEmpty()) {
                preference.setSummary(R.string.glyph_notification_apps_all);
                return;
            }
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            Set<String> installed = new HashSet<>();
            for (ResolveInfo info : requireContext().getPackageManager()
                    .queryIntentActivities(launcher, 0)) {
                if (info.activityInfo == null) continue;
                String pkg = info.activityInfo.packageName;
                if (!requireContext().getPackageName().equals(pkg)) installed.add(pkg);
            }
            int count = 0;
            for (String pkg : installed) {
                if (!excluded.contains(pkg)) count++;
            }
            preference.setSummary(count == 0
                    ? getString(R.string.essential_notification_no_apps)
                    : getResources().getQuantityString(
                            R.plurals.essential_notification_apps_selected,
                            count, count));
            return;
        }
        if (!prefs.contains(Constants.NOTIFICATION_ANIMATION_APPS)) {
            preference.setSummary(R.string.glyph_notification_apps_all);
            return;
        }
        Set<String> selected = prefs.getStringSet(
                Constants.NOTIFICATION_ANIMATION_APPS, Collections.emptySet());
        preference.setSummary(selected.isEmpty()
                ? getString(R.string.essential_notification_no_apps)
                : getResources().getQuantityString(
                        R.plurals.essential_notification_apps_selected,
                        selected.size(), selected.size()));
    }

    private void addNotificationAppPickerPreferences() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_APP_PICKER);
        if (category == null) return;
        Context appContext = requireContext().getApplicationContext();
        mAppLoadExecutor.execute(() -> {
            List<GlyphPreferenceUtils.AppEntry> items =
                    GlyphPreferenceUtils.loadLaunchableApps(appContext);

            mMainHandler.post(() -> {
                if (!isAdded()) return;
                Context uiContext = requireContext();
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(uiContext);
                if (!prefs.contains(Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS)
                        && prefs.contains(Constants.NOTIFICATION_ANIMATION_APPS)) {
                    Set<String> legacySelected = prefs.getStringSet(
                            Constants.NOTIFICATION_ANIMATION_APPS, Collections.emptySet());
                    Set<String> migratedExcluded = new HashSet<>();
                    for (GlyphPreferenceUtils.AppEntry item : items) {
                        if (!legacySelected.contains(item.packageName)) {
                            migratedExcluded.add(item.packageName);
                        }
                    }
                    prefs.edit()
                            .putStringSet(Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS,
                                    migratedExcluded)
                            .remove(Constants.NOTIFICATION_ANIMATION_APPS)
                            .apply();
                }

                Set<String> excludedSet = new HashSet<>(prefs.getStringSet(
                        Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS, Collections.emptySet()));

                category.removeAll();
                for (GlyphPreferenceUtils.AppEntry item : items) {
                    SwitchPreferenceCompat pref = new SwitchPreferenceCompat(uiContext);
                    pref.setPersistent(false);
                    pref.setKey("notif_app_" + item.packageName);
                    pref.setTitle(item.label);
                    pref.setIcon(item.icon);
                    pref.setChecked(!excludedSet.contains(item.packageName));
                    pref.setOnPreferenceChangeListener((p, newValue) -> {
                        boolean enabled = (Boolean) newValue;
                        if (enabled) excludedSet.remove(item.packageName);
                        else excludedSet.add(item.packageName);
                        prefs.edit()
                                .putStringSet(Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS,
                                        new HashSet<>(excludedSet))
                                .remove(Constants.NOTIFICATION_ANIMATION_APPS)
                                .apply();
                        return true;
                    });
                    category.addPreference(pref);
                }
            });
        });
    }

    private void renderNotificationAnimationPreview() {
        if (mPreview == null) return;
        mPreview.stopAnimation();
        int[][] frames = mPreviewNotificationAnimation.startsWith(Constants.PREFIX_NOTIF)
                ? GlyphAnimationAssets.load(requireContext(), mPreviewNotificationAnimation)
                : null;
        if (frames == null || frames.length == 0) {
            frames = buildStockNotificationPreviewFrames();
        }
        mPreview.playAnimation(frames,
                Constants.ANIM_STYLE_STOCK.equals(mPreviewNotificationAnimation) ? 80 : 100);
    }

    private int[][] buildStockNotificationPreviewFrames() {
        int[][] frames = new int[8][Constants.CELLS];
        for (int frameIndex = 0; frameIndex < frames.length; frameIndex++) {
            int activeEnd = (frameIndex + 1) * 45;
            for (int angle = 0; angle < activeEnd; angle += 4) {
                double radians = Math.toRadians(angle - 90);
                int x = 12 + (int) Math.round(9 * Math.cos(radians));
                int y = 12 + (int) Math.round(9 * Math.sin(radians));
                if (x >= 0 && x < Constants.MATRIX_GRID_SIZE
                        && y >= 0 && y < Constants.MATRIX_GRID_SIZE) {
                    frames[frameIndex][y * Constants.MATRIX_GRID_SIZE + x] =
                            Constants.MAX_BRIGHTNESS_4095;
                }
            }
            frames[frameIndex][12 * Constants.MATRIX_GRID_SIZE + 12] =
                    Constants.MAX_BRIGHTNESS_4095;
        }
        return frames;
    }

}