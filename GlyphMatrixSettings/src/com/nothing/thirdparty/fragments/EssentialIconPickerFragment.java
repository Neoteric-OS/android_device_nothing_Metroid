/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.adapter.IconPickerGridAdapter;
import com.nothing.thirdparty.adapter.IconPickerGridAdapter.IconPickerOption;
import com.nothing.thirdparty.assets.EssentialNotificationIcons;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.notifications.EssentialIconCatalog;
import com.nothing.thirdparty.notifications.EssentialIconCatalog.IconChoices;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.ui.IconPickerGridPreference;
import com.nothing.thirdparty.ui.IconSelectionPreference;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Matrix icon picker grid screen ({@link Constants#SCREEN_ESSENTIAL_APP_ICON_PICKER})
 * used for both the global Essential Notification icon and per-app icon overrides.
 */
public class EssentialIconPickerFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_CATEGORY_ESSENTIAL_APP_ICON_PICKER =
            "category_essential_app_icon_picker";
    private static final String KEY_PREF_ESSENTIAL_ICON_PICKER_GRID =
            "pref_essential_icon_picker_grid";
    private static final String KEY_PREF_PICKER_DEFAULT = "picker_default";

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private int mLoadGeneration;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        RecyclerView list = getListView();
        if (list != null) {
            list.setHasFixedSize(false);
            list.setItemAnimator(null);
        }
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_essential_app_icon_picker_preferences, rootKey);
        loadPickerGrid();
    }

    @Override
    public void onDestroy() {
        mMainHandler.removeCallbacksAndMessages(null);
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void loadPickerGrid() {
        PreferenceCategory pickerCategory = findPreference(KEY_CATEGORY_ESSENTIAL_APP_ICON_PICKER);
        if (pickerCategory == null) return;

        IconChoices choices = EssentialIconCatalog.loadChoices(requireContext());
        if (choices.entries.length == 0 || choices.values.length == 0) return;

        String targetPackage = requireActivity().getIntent()
                .getStringExtra(Constants.EXTRA_ESSENTIAL_PACKAGE);
        String targetContactLookupKey = requireActivity().getIntent()
                .getStringExtra(Constants.EXTRA_CONTACT_LOOKUP_KEY);
        String targetContactName = requireActivity().getIntent()
                .getStringExtra(Constants.EXTRA_CONTACT_NAME);
        boolean isPerContact = !TextUtils.isEmpty(targetContactLookupKey);
        boolean isPerApp = !isPerContact && targetPackage != null;
        boolean hasDefaultOption = isPerApp || isPerContact;

        Context appContext = requireContext().getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        String targetPrefKey = isPerApp
                ? GlyphNotificationService.PREF_ICON_OVERRIDE_PREFIX + targetPackage
                : Constants.ESSENTIAL_NOTIFICATION_ICON;
        String globalValue = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                Constants.DEFAULT_NOTIFICATION_ICON);
        String currentSelection;
        if (isPerContact) {
            currentSelection = AnimationOverridesStore.getContactEssentialIcon(
                    prefs, targetContactLookupKey);
        } else if (isPerApp) {
            currentSelection = prefs.getString(targetPrefKey, null);
        } else {
            currentSelection = globalValue;
        }
        int globalIndex = choices.findValueIndex(globalValue);
        CharSequence globalLabel = globalIndex >= 0 && globalIndex < choices.entries.length
                ? choices.entries[globalIndex] : choices.entries[0];

        int generation = ++mLoadGeneration;
        float density = getResources().getDisplayMetrics().density;
        int defaultIconContainerSize = Math.round(56f * density);
        int defaultMatrixIconSize = Math.max(128, Math.round(48f * density));
        int gridMatrixIconSize = Math.max(160, Math.round(68f * density));
        int availDp = Math.round(getResources().getDisplayMetrics().widthPixels / density) - 64;
        int spanCount = Math.max(3, Math.min(5, availDp / 80));

        final IconSelectionPreference[] defaultPrefHolder = new IconSelectionPreference[1];
        final IconPickerGridAdapter[] adapterRef = new IconPickerGridAdapter[1];
        adapterRef[0] = new IconPickerGridAdapter(option -> {
            if (isPerContact) {
                AnimationOverridesStore.setContactEssentialIcon(
                        prefs, targetContactLookupKey, targetContactName, option.value);
            } else {
                prefs.edit().putString(targetPrefKey, option.value).apply();
            }
            if (defaultPrefHolder[0] != null) {
                defaultPrefHolder[0].setSelected(false);
            }
            adapterRef[0].setSelectedValue(option.value);
            GlyphNotificationService.refresh(requireContext());
        }, value -> {
            // Delete custom icon
            String deletedName = EssentialNotificationIcons.deleteIcon(requireContext(), value);
            String toastMsg = deletedName != null
                    ? requireContext().getString(R.string.glyph_essential_notification_icon_deleted_with_name, deletedName)
                    : requireContext().getString(R.string.glyph_essential_notification_icon_deleted);
            Toast.makeText(requireContext(), toastMsg, Toast.LENGTH_SHORT).show();

            // Clear every setting that references the deleted icon so none retain a stale value.
            if (clearDeletedIconSelections(prefs, value)) {
                GlyphNotificationService.refresh(requireContext());
            }
            loadPickerGrid(); // Refresh the grid
        });

        mExecutor.execute(() -> {
            Drawable defaultIcon = hasDefaultOption
                    ? EssentialIconCatalog.buildIconDrawable(
                            appContext, globalValue, isPerApp ? targetPackage : null,
                            defaultMatrixIconSize)
                    : null;
            int count = Math.min(choices.entries.length, choices.values.length);
            List<IconPickerOption> options = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String value = choices.values[i].toString();
                boolean isCustom = value.startsWith(Constants.PREFIX_CUSTOM_ICON);
                options.add(new IconPickerOption(
                        value,
                        choices.entries[i],
                        EssentialIconCatalog.buildIconDrawable(
                                appContext, value, isPerApp ? targetPackage : null,
                                gridMatrixIconSize),
                        isCustom));
            }

            mMainHandler.post(() -> {
                if (!isAdded() || generation != mLoadGeneration) return;
                Context uiContext = requireContext();
                pickerCategory.removeAll();
                if (hasDefaultOption) {
                    IconSelectionPreference defaultPref = new IconSelectionPreference(
                            uiContext, defaultIconContainerSize);
                    defaultPref.setPersistent(false);
                    defaultPref.setKey(KEY_PREF_PICKER_DEFAULT);
                    defaultPref.setOrder(0);
                    defaultPref.setTitle(isPerContact
                            ? getString(R.string.glyph_essential_notification_contact_icon_default_option)
                            : getString(
                                    R.string.glyph_essential_notification_icon_default_option,
                                    globalLabel));
                    defaultPref.setIcon(defaultIcon);
                    defaultPref.setSelected(currentSelection == null);
                    defaultPref.setOnPreferenceClickListener(clicked -> {
                        if (isPerContact) {
                            AnimationOverridesStore.clearContactEssentialIcon(
                                    prefs, targetContactLookupKey);
                        } else {
                            prefs.edit().remove(targetPrefKey).apply();
                        }
                        defaultPref.setSelected(true);
                        adapterRef[0].setSelectedValue(null);
                        GlyphNotificationService.refresh(uiContext);
                        return true;
                    });
                    defaultPrefHolder[0] = defaultPref;
                    pickerCategory.addPreference(defaultPref);
                }

                adapterRef[0].setOptions(options, currentSelection);
                IconPickerGridPreference gridPref = new IconPickerGridPreference(
                        uiContext, adapterRef[0], spanCount);
                gridPref.setKey(KEY_PREF_ESSENTIAL_ICON_PICKER_GRID);
                gridPref.setOrder(1);
                pickerCategory.addPreference(gridPref);
            });
        });
    }

    private static boolean clearDeletedIconSelections(SharedPreferences prefs, String deletedValue) {
        SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;

        if (deletedValue.equals(prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON, null))) {
            editor.putString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                    Constants.DEFAULT_NOTIFICATION_ICON);
            changed = true;
        }
        if (deletedValue.equals(prefs.getString(Constants.NOTIFICATION_ICON, null))) {
            editor.putString(Constants.NOTIFICATION_ICON, Constants.DEFAULT_NOTIFICATION_ICON);
            changed = true;
        }

        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (entry.getKey().startsWith(GlyphNotificationService.PREF_ICON_OVERRIDE_PREFIX)
                    && deletedValue.equals(entry.getValue())) {
                // Removing an app override selects its per-app default (the global icon).
                editor.remove(entry.getKey());
                changed = true;
            }
        }

        if (changed) editor.apply();
        if (AnimationOverridesStore.clearDeletedEssentialIcon(prefs, deletedValue)) {
            changed = true;
        }
        return changed;
    }
}
