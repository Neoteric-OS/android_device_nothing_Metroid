/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.EssentialNotificationActivity;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.notifications.EssentialIconCatalog;
import com.nothing.thirdparty.notifications.EssentialIconCatalog.IconChoices;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.Collections;
import java.util.Set;

/**
 * Main Essential Notifications settings screen.
 */
public class EssentialNotificationFragment extends SettingsBasePreferenceFragment {
    private GlyphMatrixPreviewView mPreview;
    private String mPreviewIcon = Constants.DEFAULT_NOTIFICATION_ICON;
    private IconChoices mChoices;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_essential_notifications_preferences, rootKey);

        GlyphPreferenceUtils.bindMainSwitch(this, Constants.ESSENTIAL_NOTIFICATIONS_ENABLED,
                false, enabled -> GlyphNotificationService.refresh(requireContext()));

        Preference essentialApps = findPreference(Constants.ESSENTIAL_NOTIFICATION_APPS);
        if (essentialApps != null) {
            essentialApps.setOnPreferenceClickListener(p -> {
                startActivity(new Intent(requireContext(), EssentialNotificationActivity.class)
                        .putExtra(Constants.EXTRA_SCREEN, Constants.SCREEN_ESSENTIAL_APPS));
                return true;
            });
        }

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        if (!prefs.contains(Constants.ESSENTIAL_NOTIFICATION_ICON)
                && prefs.contains(Constants.NOTIFICATION_ICON)) {
            prefs.edit().putString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                    prefs.getString(Constants.NOTIFICATION_ICON,
                            Constants.DEFAULT_NOTIFICATION_ICON)).apply();
        }

        Preference icon = findPreference(Constants.ESSENTIAL_NOTIFICATION_ICON);
        if (icon != null) {
            icon.setOnPreferenceClickListener(p -> {
                startActivity(new Intent(requireContext(), EssentialNotificationActivity.class)
                        .putExtra(Constants.EXTRA_SCREEN,
                                Constants.SCREEN_ESSENTIAL_APP_ICON_PICKER));
                return true;
            });
        }

        Preference perAppIcons = findPreference(Constants.ESSENTIAL_NOTIFICATION_APP_ICONS);
        if (perAppIcons != null) {
            perAppIcons.setOnPreferenceClickListener(p -> {
                startActivity(new Intent(requireContext(), EssentialNotificationActivity.class)
                        .putExtra(Constants.EXTRA_SCREEN, Constants.SCREEN_ESSENTIAL_APP_ICONS));
                return true;
            });
        }

        Preference perContactIcons = findPreference(Constants.ESSENTIAL_NOTIFICATION_CONTACT_ICONS);
        if (perContactIcons != null) {
            perContactIcons.setOnPreferenceClickListener(p -> {
                startActivity(new Intent(requireContext(), EssentialNotificationActivity.class)
                        .putExtra(Constants.EXTRA_SCREEN,
                                Constants.SCREEN_ESSENTIAL_CONTACT_ICONS));
                return true;
            });
        }

        EssentialIconCatalog.bindImportPreference(this,
                findPreference(Constants.ESSENTIAL_NOTIFICATION_IMPORT_ICON));

        mPreview = GlyphPreferenceUtils.bindPreview(this);
        if (mPreview != null) {
            mPreviewIcon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                    prefs.getString(Constants.NOTIFICATION_ICON,
                            Constants.DEFAULT_NOTIFICATION_ICON));
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshState();
    }

    @Override
    public void onPause() {
        if (mPreview != null) mPreview.stopAnimation();
        super.onPause();
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != EssentialIconCatalog.REQUEST_CUSTOM_NOTIFICATION_ICON) return;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        try {
            String name = GlyphPreferenceUtils.queryDisplayName(
                    requireContext(), data.getData(), "Custom icon");
            String value = EssentialIconCatalog.importCustomIcon(requireContext(), data.getData(), name);
            mPreviewIcon = value;
            PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                    .putString(Constants.ESSENTIAL_NOTIFICATION_ICON, value).apply();
            Toast.makeText(requireContext(),
                    R.string.glyph_essential_notification_import_success,
                    Toast.LENGTH_SHORT).show();
            GlyphNotificationService.refresh(requireContext());
            refreshState();
        } catch (Exception e) {
            Toast.makeText(requireContext(),
                    R.string.glyph_essential_notification_import_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void refreshState() {
        mChoices = EssentialIconCatalog.loadChoices(requireContext());
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        mPreviewIcon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                prefs.getString(Constants.NOTIFICATION_ICON,
                        Constants.DEFAULT_NOTIFICATION_ICON));

        Preference icon = findPreference(Constants.ESSENTIAL_NOTIFICATION_ICON);
        if (icon != null) {
            icon.setSummary(mChoices.labelFor(requireContext(), mPreviewIcon));
        }
        EssentialIconCatalog.bindImportPreference(this,
                findPreference(Constants.ESSENTIAL_NOTIFICATION_IMPORT_ICON));
        if (mPreview != null) renderNotificationIconPreview(mPreviewIcon);

        Preference perAppIcons = findPreference(Constants.ESSENTIAL_NOTIFICATION_APP_ICONS);
        if (perAppIcons != null) updateEssentialAppIconsSummary(perAppIcons, prefs);
        Preference perContactIcons = findPreference(Constants.ESSENTIAL_NOTIFICATION_CONTACT_ICONS);
        if (perContactIcons != null) updateEssentialContactIconsSummary(perContactIcons, prefs);
        Preference essentialApps = findPreference(Constants.ESSENTIAL_NOTIFICATION_APPS);
        if (essentialApps != null) updateEssentialAppsSummary(essentialApps, prefs);
    }

    private void updateEssentialContactIconsSummary(Preference preference,
            SharedPreferences prefs) {
        int customCount = AnimationOverridesStore.getEssentialIconContacts(prefs).size();
        preference.setSummary(customCount == 0
                ? getString(R.string.glyph_essential_notification_contact_icons_summary)
                : getResources().getQuantityString(
                        R.plurals.essential_notification_contact_icons_selected,
                        customCount, customCount));
    }

    private void updateEssentialAppIconsSummary(Preference preference, SharedPreferences prefs) {
        Set<String> essentialApps = prefs.getStringSet(
                GlyphNotificationService.PREF_ESSENTIAL_APPS, Collections.emptySet());
        int customCount = 0;
        for (String packageName : essentialApps) {
            if (prefs.contains(GlyphNotificationService.PREF_ICON_OVERRIDE_PREFIX + packageName)) {
                customCount++;
            }
        }
        preference.setSummary(customCount == 0
                ? getString(R.string.glyph_essential_notification_app_icons_summary)
                : getResources().getQuantityString(
                        R.plurals.essential_notification_app_icons_selected,
                        customCount, customCount));
    }

    private void updateEssentialAppsSummary(Preference preference, SharedPreferences prefs) {
        Set<String> selected = prefs.getStringSet(
                GlyphNotificationService.PREF_ESSENTIAL_APPS, Collections.emptySet());
        preference.setSummary(selected.isEmpty()
                ? getString(R.string.essential_notification_no_apps)
                : getResources().getQuantityString(
                        R.plurals.essential_notification_apps_selected,
                        selected.size(), selected.size()));
    }

    private void renderNotificationIconPreview(String icon) {
        if (mPreview == null) return;
        mPreviewIcon = icon == null ? Constants.DEFAULT_NOTIFICATION_ICON : icon;
        mPreview.stopAnimation();
        if (Constants.DEFAULT_NOTIFICATION_ICON.equals(mPreviewIcon)) {
            try {
                mPreview.setAppIconPreview(EssentialIconCatalog.getAndroidAppIcon(requireContext()));
            } catch (Exception ignored) {
                mPreview.updateFrame(EssentialIconCatalog.buildIconFrame(
                        requireContext(), Constants.DEFAULT_NOTIFICATION_ICON, null));
            }
        } else {
            mPreview.updateFrame(EssentialIconCatalog.buildIconFrame(
                    requireContext(), mPreviewIcon, null));
        }
    }
}
