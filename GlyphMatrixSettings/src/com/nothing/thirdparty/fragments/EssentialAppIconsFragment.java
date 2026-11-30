/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.drawable.Drawable;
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

import com.nothing.thirdparty.EssentialNotificationActivity;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.notifications.EssentialIconCatalog;
import com.nothing.thirdparty.notifications.EssentialIconCatalog.IconChoices;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.ui.AppSpecificIconPreference;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Per-app Essential Notification icons list screen ({@link Constants#SCREEN_ESSENTIAL_APP_ICONS}).
 */
public class EssentialAppIconsFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_CATEGORY_ESSENTIAL_APP_ICON_APPS =
            "category_essential_app_icon_apps";

    private static final class AppIconRowData {
        final String packageName;
        final CharSequence appLabel;
        final Drawable smallAppIcon;
        final Drawable matrixIcon;
        final CharSequence summary;

        AppIconRowData(String packageName, CharSequence appLabel, Drawable smallAppIcon,
                       Drawable matrixIcon, CharSequence summary) {
            this.packageName = packageName;
            this.appLabel = appLabel;
            this.smallAppIcon = smallAppIcon;
            this.matrixIcon = matrixIcon;
            this.summary = summary;
        }
    }

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private int mLoadGeneration;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_essential_app_icons_preferences, rootKey);
        EssentialIconCatalog.bindImportPreference(this,
                findPreference(Constants.ESSENTIAL_NOTIFICATION_IMPORT_ICON));
    }

    @Override
    public void onResume() {
        super.onResume();
        EssentialIconCatalog.bindImportPreference(this,
                findPreference(Constants.ESSENTIAL_NOTIFICATION_IMPORT_ICON));
        loadEssentialAppIconRows();
    }

    @Override
    public void onDestroy() {
        mMainHandler.removeCallbacksAndMessages(null);
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != EssentialIconCatalog.REQUEST_CUSTOM_NOTIFICATION_ICON) return;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        try {
            String name = GlyphPreferenceUtils.queryDisplayName(
                    requireContext(), data.getData(), "Custom icon");
            EssentialIconCatalog.importCustomIcon(requireContext(), data.getData(), name);
            Toast.makeText(requireContext(),
                    R.string.glyph_essential_notification_import_success,
                    Toast.LENGTH_SHORT).show();
            GlyphNotificationService.refresh(requireContext());
            EssentialIconCatalog.bindImportPreference(this,
                    findPreference(Constants.ESSENTIAL_NOTIFICATION_IMPORT_ICON));
            loadEssentialAppIconRows();
        } catch (Exception e) {
            Toast.makeText(requireContext(),
                    R.string.glyph_essential_notification_import_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void loadEssentialAppIconRows() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_ESSENTIAL_APP_ICON_APPS);
        if (category == null) return;

        Context appContext = requireContext().getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        Set<String> selectedApps = new HashSet<>(prefs.getStringSet(
                GlyphNotificationService.PREF_ESSENTIAL_APPS, Collections.emptySet()));
        if (selectedApps.isEmpty()) {
            category.removeAll();
            Preference empty = new Preference(requireContext());
            empty.setSelectable(false);
            empty.setTitle(R.string.glyph_essential_notification_app_icons_none);
            category.addPreference(empty);
            return;
        }

        IconChoices choices = EssentialIconCatalog.loadChoices(requireContext());
        int generation = ++mLoadGeneration;
        float density = getResources().getDisplayMetrics().density;
        int matrixIconSize = Math.max(96, Math.round(40f * density));
        int smallAppIconSize = Math.max(48, Math.round(24f * density));
        String globalIcon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                Constants.DEFAULT_NOTIFICATION_ICON);

        mExecutor.execute(() -> {
            List<String> packages = new ArrayList<>(selectedApps);
            Map<String, CharSequence> labelsByPackage = new HashMap<>(packages.size());
            for (String packageName : packages) {
                labelsByPackage.put(packageName, getAppLabel(appContext, packageName));
            }
            packages.sort((first, second) -> labelsByPackage.get(first).toString()
                    .compareToIgnoreCase(labelsByPackage.get(second).toString()));

            List<AppIconRowData> rows = new ArrayList<>(packages.size());
            for (String packageName : packages) {
                CharSequence label = labelsByPackage.get(packageName);
                Drawable smallAppIcon = loadSmallAppIcon(appContext, packageName, smallAppIconSize);
                String overrideIcon = prefs.getString(
                        GlyphNotificationService.PREF_ICON_OVERRIDE_PREFIX + packageName, null);
                String effectiveIcon = overrideIcon != null ? overrideIcon : globalIcon;
                Drawable matrixIcon = EssentialIconCatalog.buildIconDrawable(
                        appContext, effectiveIcon, packageName, matrixIconSize);
                CharSequence summary = appContext.getString(
                        R.string.glyph_essential_notification_app_icon_current,
                        choices.labelFor(appContext, effectiveIcon));
                rows.add(new AppIconRowData(packageName, label, smallAppIcon, matrixIcon, summary));
            }

            mMainHandler.post(() -> {
                if (!isAdded() || generation != mLoadGeneration) return;
                Context uiContext = requireContext();
                category.removeAll();
                for (AppIconRowData row : rows) {
                    AppSpecificIconPreference app = new AppSpecificIconPreference(
                            uiContext, row.appLabel, row.smallAppIcon);
                    app.setPersistent(false);
                    app.setKey("essential_app_icon_" + row.packageName);
                    app.setIcon(row.matrixIcon);
                    app.setSummary(row.summary);
                    app.setOnPreferenceClickListener(clicked -> {
                        startActivity(new Intent(uiContext, EssentialNotificationActivity.class)
                                .putExtra(Constants.EXTRA_SCREEN,
                                        Constants.SCREEN_ESSENTIAL_APP_ICON_PICKER)
                                .putExtra(Constants.EXTRA_ESSENTIAL_PACKAGE, row.packageName)
                                .putExtra(Constants.EXTRA_ESSENTIAL_APP_NAME,
                                        row.appLabel.toString()));
                        return true;
                    });
                    category.addPreference(app);
                }
            });
        });
    }

    private static CharSequence getAppLabel(Context context, String packageName) {
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(packageName, 0);
            CharSequence label = context.getPackageManager().getApplicationLabel(info);
            if (label != null) return label;
        } catch (Exception ignored) { }
        return packageName;
    }

    private static Drawable loadSmallAppIcon(Context context, String packageName, int sizePx) {
        Drawable raw = null;
        try {
            raw = context.getPackageManager().getApplicationIcon(packageName);
        } catch (Exception ignored) { }
        if (raw == null) {
            raw = context.getDrawable(android.R.drawable.sym_def_app_icon);
        }
        return GlyphPreferenceUtils.rasterizeAppIcon(context, raw, sizePx);
    }
}
