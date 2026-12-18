/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;

import com.android.settingslib.widget.SelectorWithWidgetPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.assets.GlyphComposerFile;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.ui.DeleteableSelectorPreference;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Notification animation picker with live Matrix preview for either a specific app
 * ({@link Constants#SCREEN_NOTIFICATION_APP_ANIMATION_PICKER}) or a specific contact
 * ({@link Constants#SCREEN_CONTACT_NOTIFICATION_ANIMATION_PICKER}).
 */
public class NotificationAnimationPickerFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_CATEGORY_ANIMATIONS = "category_notification_animations";
    private static final String KEY_OPTION_DEFAULT = "notif_anim_override_default";
    private static final String KEY_OPTION_PREFIX = "notif_anim_override_";

    private GlyphMatrixPreviewView mPreview;
    private String mTargetPackage;
    private String mTargetContactLookupKey;
    private String mTargetContactName;
    private boolean mContactMode;
    private final List<SelectorWithWidgetPreference> mOptionPreferences = new ArrayList<>();

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_notification_animation_picker_preferences, rootKey);
        mTargetPackage = requireActivity().getIntent()
                .getStringExtra(Constants.EXTRA_NOTIFICATION_PACKAGE);
        mTargetContactLookupKey = requireActivity().getIntent()
                .getStringExtra(Constants.EXTRA_CONTACT_LOOKUP_KEY);
        mTargetContactName = requireActivity().getIntent()
                .getStringExtra(Constants.EXTRA_CONTACT_NAME);
        mContactMode = !TextUtils.isEmpty(mTargetContactLookupKey);

        mPreview = GlyphPreferenceUtils.bindPreview(this);
        populateOptions();
    }

    @Override
    public void onResume() {
        super.onResume();
        populateOptions();
        renderCurrentPreview();
    }

    @Override
    public void onPause() {
        if (mPreview != null) mPreview.stopAnimation();
        super.onPause();
    }

    private String getCurrentOverride(SharedPreferences prefs) {
        if (mContactMode) {
            return AnimationOverridesStore.getContactNotificationAnimation(
                    prefs, mTargetContactLookupKey);
        }
        return AnimationOverridesStore.getAppNotificationAnimation(prefs, mTargetPackage);
    }

    private void saveOverride(SharedPreferences prefs, @Nullable String animation) {
        if (mContactMode) {
            AnimationOverridesStore.setContactNotificationAnimation(
                    prefs, mTargetContactLookupKey, mTargetContactName, animation);
        } else {
            AnimationOverridesStore.setAppNotificationAnimation(
                    prefs, mTargetPackage, animation);
        }
    }

    private String getGlobalAnimation(SharedPreferences prefs) {
        return prefs.getString(Constants.NOTIFICATION_ANIMATION,
                Constants.DEFAULT_NOTIFICATION_ANIMATION);
    }

    private void populateOptions() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_ANIMATIONS);
        if (category == null) return;
        category.removeAll();
        mOptionPreferences.clear();

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        String globalAnim = getGlobalAnimation(prefs);
        String globalLabel = NotificationsFragment.getNotificationStyleLabel(
                requireContext(), globalAnim);
        String currentOverride = getCurrentOverride(prefs);

        List<CallsFragment.StyleOption> options =
                NotificationsFragment.getNotificationStyleOptions(requireContext());

        if (currentOverride != null) {
            boolean matched = false;
            for (CallsFragment.StyleOption option : options) {
                if (option.value.equals(currentOverride)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                saveOverride(prefs, null);
                currentOverride = null;
            }
        }

        // Default option (removes override)
        SelectorWithWidgetPreference defaultPref =
                new SelectorWithWidgetPreference(requireContext());
        defaultPref.setPersistent(false);
        defaultPref.setKey(KEY_OPTION_DEFAULT);
        defaultPref.setTitle(mContactMode
                ? getString(R.string.glyph_notification_contact_animation_default_option)
                : getString(R.string.glyph_notification_app_animation_default_option, globalLabel));
        defaultPref.setChecked(currentOverride == null);
        defaultPref.setOnClickListener(clicked -> {
            saveOverride(prefs, null);
            updateSelectionState(null);
            renderPreview(getGlobalAnimation(prefs));
        });
        mOptionPreferences.add(defaultPref);
        category.addPreference(defaultPref);

        for (CallsFragment.StyleOption option : options) {
            boolean isImported = option.value.startsWith(Constants.ANIM_STYLE_COMPOSER_PREFIX);
            SelectorWithWidgetPreference pref = isImported
                    ? new DeleteableSelectorPreference(requireContext())
                    : new SelectorWithWidgetPreference(requireContext());
            pref.setPersistent(false);
            pref.setKey(KEY_OPTION_PREFIX + option.value);
            pref.setTitle(option.label);
            pref.setChecked(option.value.equals(currentOverride));
            pref.setOnClickListener(clicked -> {
                saveOverride(prefs, option.value);
                updateSelectionState(option.value);
                renderPreview(option.value);
            });
            if (isImported) {
                pref.setExtraWidgetOnClickListener(v -> {
                    String deletedName = GlyphComposerFile.deleteAnimation(requireContext(),
                            option.value, GlyphComposerFile.AnimType.NOTIFICATION);
                    AnimationOverridesStore.clearDeletedAnimation(
                            prefs, option.value, GlyphComposerFile.AnimType.NOTIFICATION);
                    String toastMsg = deletedName != null
                            ? requireContext().getString(
                                    R.string.glyph_anim_import_deleted_with_name, deletedName)
                            : requireContext().getString(R.string.glyph_anim_import_deleted);
                    Toast.makeText(requireContext(), toastMsg, Toast.LENGTH_SHORT).show();
                    populateOptions();
                    renderCurrentPreview();
                });
            }
            mOptionPreferences.add(pref);
            category.addPreference(pref);
        }
    }

    private void updateSelectionState(@Nullable String selectedValue) {
        String expectedKey = selectedValue == null
                ? KEY_OPTION_DEFAULT
                : KEY_OPTION_PREFIX + selectedValue;
        for (SelectorWithWidgetPreference pref : mOptionPreferences) {
            pref.setChecked(expectedKey.equals(pref.getKey()));
        }
    }

    private void renderCurrentPreview() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        String overrideAnim = getCurrentOverride(prefs);
        renderPreview(overrideAnim != null ? overrideAnim : getGlobalAnimation(prefs));
    }

    private void renderPreview(String animation) {
        if (mPreview == null) return;
        NotificationsFragment.renderNotificationPreview(requireContext(), mPreview, animation);
    }
}
