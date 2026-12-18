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
import android.telephony.SubscriptionManager;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.widget.SelectorWithWidgetPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.ui.AppIconLoader;
import com.nothing.thirdparty.ui.DeleteableSelectorPreference;

import com.nothing.thirdparty.NotificationsActivity;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.assets.GlyphAnimationAssets;
import com.nothing.thirdparty.assets.GlyphComposerFile;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;
import com.nothing.thirdparty.assets.IconResourceLoader;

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
    private static final String KEY_CATEGORY_APP_PICKER = "category_app_picker";

    private GlyphMatrixPreviewView mPreview;
    private String mPreviewNotificationAnimation = Constants.ANIM_STYLE_STOCK;
    private boolean mNotificationAppsScreen;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mAppLoadExecutor = Executors.newSingleThreadExecutor();
    private AppIconLoader mIconLoader;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onDestroy() {
        mMainHandler.removeCallbacksAndMessages(null);
        mAppLoadExecutor.shutdownNow();
        if (mIconLoader != null) {
            mIconLoader.shutdown();
            mIconLoader = null;
        }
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
            mIconLoader = new AppIconLoader(requireContext());
            addNotificationAppPickerPreferences();
            return;
        }

        GlyphPreferenceUtils.bindMainSwitch(this, Constants.NOTIFICATION_ANIMATIONS_ENABLED,
                true, enabled -> {
                    GlyphNotificationService.refresh(requireContext());
                });
        bindSubScreen(Constants.NOTIFICATION_ANIMATION_APPS, Constants.SCREEN_NOTIFICATION_APPS);
        bindSubScreen(Constants.NOTIFICATION_ANIMATION_APP_OVERRIDES,
                Constants.SCREEN_NOTIFICATION_APP_ANIMATIONS);
        bindSubScreen(Constants.NOTIFICATION_ANIMATION_CONTACT_OVERRIDES,
                Constants.SCREEN_CONTACT_NOTIFICATION_ANIMATIONS);
        mPreviewNotificationAnimation = PreferenceManager.getDefaultSharedPreferences(requireContext())
                .getString(Constants.NOTIFICATION_ANIMATION,
                        Constants.DEFAULT_NOTIFICATION_ANIMATION);
        addNotificationAnimationPreference();

        mPreview = GlyphPreferenceUtils.bindPreview(this);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!mNotificationAppsScreen) {
            addNotificationAnimationPreference();
            if (mPreview != null) renderNotificationAnimationPreview();
            Preference notifApps = findPreference(Constants.NOTIFICATION_ANIMATION_APPS);
            if (notifApps != null) updateNotificationAppsSummary(notifApps);
            Preference appOverrides = findPreference(Constants.NOTIFICATION_ANIMATION_APP_OVERRIDES);
            if (appOverrides != null) updateAppAnimationsSummary(appOverrides);
            Preference contactOverrides =
                    findPreference(Constants.NOTIFICATION_ANIMATION_CONTACT_OVERRIDES);
            if (contactOverrides != null) updateContactAnimationsSummary(contactOverrides);
        }
    }

    @Override
    public void onPause() {
        if (mPreview != null) mPreview.stopAnimation();
        super.onPause();
    }

    /** Returns all available notification animation options. */
    public static List<CallsFragment.StyleOption> getNotificationStyleOptions(Context context) {
        IconResourceLoader iconLoader = IconResourceLoader.getInstance(context);
        iconLoader.initialize();

        List<CallsFragment.StyleOption> options = new ArrayList<>();
        options.add(new CallsFragment.StyleOption(Constants.ANIM_STYLE_STOCK, "Stock sweep"));

        List<String> notificationResources = iconLoader.getNotificationResourceNames();
        List<String> notificationLabels = iconLoader.getNotificationDisplayNames();
        for (int i = 0; i < Math.min(notificationResources.size(), notificationLabels.size()); i++) {
            options.add(new CallsFragment.StyleOption(
                    notificationResources.get(i), notificationLabels.get(i)));
        }

        for (GlyphComposerFile.ImportedAnimation anim
                : GlyphComposerFile.listAnimations(context,
                        GlyphComposerFile.AnimType.NOTIFICATION)) {
            options.add(new CallsFragment.StyleOption(anim.style, anim.name));
        }
        return options;
    }

    /** Resolves the display label for a notification animation value. */
    public static String getNotificationStyleLabel(Context context, String value) {
        String target = value == null ? Constants.DEFAULT_NOTIFICATION_ANIMATION : value;
        List<CallsFragment.StyleOption> options = getNotificationStyleOptions(context);
        for (CallsFragment.StyleOption option : options) {
            if (option.value.equals(target)) {
                return option.label;
            }
        }
        return options.isEmpty() ? target : options.get(0).label;
    }

    private void addNotificationAnimationPreference() {
        if (getPreferenceScreen() == null) return;

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        String selectedAnimation = prefs.getString(Constants.NOTIFICATION_ANIMATION,
                Constants.DEFAULT_NOTIFICATION_ANIMATION);
        mPreviewNotificationAnimation = selectedAnimation;

        PreferenceCategory category = findPreference("category_notification_animations");
        if (category == null) {
            category = new PreferenceCategory(requireContext());
            category.setKey("category_notification_animations");
            category.setTitle(R.string.glyph_notification_animation_category);
            getPreferenceScreen().addPreference(category);
        }
        category.removeAll();
        boolean mainEnabled = prefs.getBoolean(Constants.NOTIFICATION_ANIMATIONS_ENABLED, true);
        category.setEnabled(mainEnabled);

        List<CallsFragment.StyleOption> options = getNotificationStyleOptions(requireContext());

        boolean matched = false;
        for (CallsFragment.StyleOption option : options) {
            if (option.value.equals(selectedAnimation)) {
                matched = true;
                break;
            }
        }
        if (!matched && !options.isEmpty()) {
            selectedAnimation = options.get(0).value;
            prefs.edit().putString(Constants.NOTIFICATION_ANIMATION, selectedAnimation).apply();
            mPreviewNotificationAnimation = selectedAnimation;
        }

        for (CallsFragment.StyleOption option : options) {
            boolean isImported = option.value.startsWith(Constants.ANIM_STYLE_COMPOSER_PREFIX);
            SelectorWithWidgetPreference pref;
            if (isImported) {
                pref = new DeleteableSelectorPreference(requireContext());
            } else {
                pref = new SelectorWithWidgetPreference(requireContext());
            }
            pref.setPersistent(false);
            pref.setKey("notif_anim_" + option.value);
            pref.setTitle(option.label);
            pref.setChecked(option.value.equals(selectedAnimation));
            pref.setEnabled(mainEnabled);
            pref.setOnClickListener(clicked -> {
                prefs.edit().putString(Constants.NOTIFICATION_ANIMATION, option.value).apply();
                mPreviewNotificationAnimation = option.value;
                updateSelectionState(option.value);
                renderNotificationAnimationPreview();
            });
            if (isImported) {
                pref.setExtraWidgetOnClickListener(v -> {
                    String deletedName = GlyphComposerFile.deleteAnimation(requireContext(),
                            option.value, GlyphComposerFile.AnimType.NOTIFICATION);
                    AnimationOverridesStore.clearDeletedAnimation(
                            prefs, option.value, GlyphComposerFile.AnimType.NOTIFICATION);
                    String toastMsg = deletedName != null
                            ? requireContext().getString(R.string.glyph_anim_import_deleted_with_name, deletedName)
                            : requireContext().getString(R.string.glyph_anim_import_deleted);
                    Toast.makeText(requireContext(), toastMsg, Toast.LENGTH_SHORT).show();
                    addNotificationAnimationPreference();
                    // Refresh preview with currently selected animation
                    String currentAnim = PreferenceManager.getDefaultSharedPreferences(requireContext())
                            .getString(Constants.NOTIFICATION_ANIMATION,
                                    Constants.DEFAULT_NOTIFICATION_ANIMATION);
                    mPreviewNotificationAnimation = currentAnim;
                    renderNotificationAnimationPreview();
                    Preference appOverrides =
                            findPreference(Constants.NOTIFICATION_ANIMATION_APP_OVERRIDES);
                    if (appOverrides != null) updateAppAnimationsSummary(appOverrides);
                    Preference contactOverrides =
                            findPreference(Constants.NOTIFICATION_ANIMATION_CONTACT_OVERRIDES);
                    if (contactOverrides != null) updateContactAnimationsSummary(contactOverrides);
                });
            }
            category.addPreference(pref);
        }
    }

    private void bindSubScreen(String key, String screen) {
        Preference preference = findPreference(key);
        if (preference == null) return;
        preference.setOnPreferenceClickListener(p -> {
            startActivity(new Intent(requireContext(), NotificationsActivity.class)
                    .putExtra(Constants.EXTRA_SCREEN, screen));
            return true;
        });
    }

    private void updateAppAnimationsSummary(Preference preference) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        Set<String> customized = AnimationOverridesStore.getCustomizedNotificationApps(prefs);
        int count = 0;
        for (String pkg : customized) {
            if (AnimationOverridesStore.isAppEnabledForNotificationAnimations(prefs, pkg)) {
                count++;
            }
        }
        preference.setSummary(count == 0
                ? getString(R.string.glyph_notification_app_animations_summary)
                : getResources().getQuantityString(
                        R.plurals.glyph_notification_app_animations_selected,
                        count, count));
    }

    private void updateContactAnimationsSummary(Preference preference) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        int count = AnimationOverridesStore.getNotificationOverrideContacts(prefs).size();
        preference.setSummary(count == 0
                ? getString(R.string.glyph_notification_contact_animations_summary)
                : getResources().getQuantityString(
                        R.plurals.glyph_contact_animations_selected,
                        count, count));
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
        AppIconLoader iconLoader = mIconLoader;
        if (category == null || iconLoader == null) return;
        Context appContext = requireContext().getApplicationContext();
        mAppLoadExecutor.execute(() -> {
            List<GlyphPreferenceUtils.AppEntry> items =
                    GlyphPreferenceUtils.loadLaunchableAppInfos(
                            appContext, iconLoader.getExecutor());
            if (Thread.currentThread().isInterrupted()) return;

            mMainHandler.post(() -> {
                if (!isAdded() || mIconLoader == null) return;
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
                int preloadRemaining = AppIconLoader.INITIAL_PRELOAD_COUNT;
                for (GlyphPreferenceUtils.AppEntry item : items) {
                    SwitchPreferenceCompat pref = mIconLoader.createSwitchPreference(
                            uiContext, item);
                    pref.setPersistent(false);
                    pref.setKey("notif_app_" + item.packageName);
                    pref.setTitle(item.label);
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
                    if (preloadRemaining > 0) {
                        mIconLoader.requestIcon(pref, item);
                        preloadRemaining--;
                    }
                }
            });
        });
    }

    private void updateSelectionState(String selectedValue) {
        PreferenceCategory category = findPreference("category_notification_animations");
        if (category == null) return;
        for (int i = 0; i < category.getPreferenceCount(); i++) {
            Preference pref = category.getPreference(i);
            if (pref instanceof SelectorWithWidgetPreference) {
                SelectorWithWidgetPreference swp = (SelectorWithWidgetPreference) pref;
                String key = swp.getKey();
                if (key != null && key.startsWith("notif_anim_")) {
                    String val = key.substring("notif_anim_".length());
                    swp.setChecked(val.equals(selectedValue));
                }
            }
        }
    }

    private void renderNotificationAnimationPreview() {
        renderNotificationPreview(requireContext(), mPreview, mPreviewNotificationAnimation);
    }

    /** Plays the given notification animation on the provided Matrix preview view. */
    public static void renderNotificationPreview(Context context,
            @Nullable GlyphMatrixPreviewView preview, @Nullable String animation) {
        if (preview == null) return;
        String resolved = animation == null ? Constants.DEFAULT_NOTIFICATION_ANIMATION : animation;
        preview.stopAnimation();

        if (resolved.startsWith(Constants.PREFIX_NOTIF)) {
            int[][] frames = GlyphAnimationAssets.load(context, resolved);
            if (frames == null || frames.length == 0) {
                frames = buildStockNotificationPreviewFrames();
            }
            preview.playAnimation(frames,
                    Constants.ANIM_STYLE_STOCK.equals(resolved) ? 80 : 100);
        } else if (GlyphComposerFile.isComposerStyle(resolved)) {
            GlyphComposerFile.MatrixAnimation source = GlyphComposerFile.readMatrixAnimation(
                    context, resolved, 7200);
            if (source != null && source.frameCount() > 0) {
                int sourceCount = source.frameCount();
                int stride = Math.max(1, (sourceCount + 899) / 900);
                int previewCount = (sourceCount + stride - 1) / stride;
                int[][] frames = new int[previewCount][];
                long[] durationsMs = new long[previewCount];
                long pendingUs = 0;
                for (int index = 0, frame = 0; index < sourceCount; index += stride, frame++) {
                    frames[frame] = source.frames[index];
                    int end = Math.min(sourceCount, index + stride);
                    for (int i = index; i < end; i++) pendingUs += source.frameDelayUs(i);
                    durationsMs[frame] = pendingUs / 1000;
                    pendingUs %= 1000;
                }
                preview.playAnimation(frames, durationsMs);
            } else {
                preview.clear();
            }
        } else {
            int[][] frames = buildStockNotificationPreviewFrames();
            preview.playAnimation(frames, 80);
        }
    }

    private static int[][] buildStockNotificationPreviewFrames() {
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
