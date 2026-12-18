/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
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
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.manager.ContactAnimationMatcher;
import com.nothing.thirdparty.manager.ContactAnimationMatcher.ContactDisplayInfo;
import com.nothing.thirdparty.manager.ContactAnimationMatcher.PickedContact;
import com.nothing.thirdparty.notifications.EssentialIconCatalog;
import com.nothing.thirdparty.notifications.EssentialIconCatalog.IconChoices;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.ui.DeletablePreference;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Per-contact Essential Notification icons list screen
 * ({@link Constants#SCREEN_ESSENTIAL_CONTACT_ICONS}).
 */
public class EssentialContactIconsFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_ADD_CONTACT = "glyph_add_essential_contact_icon";
    private static final String KEY_CATEGORY_CONTACTS = "category_essential_contact_icons";
    private static final int REQUEST_PICK_CONTACT = 4311;
    private static final int REQUEST_CONTACTS_PERMISSION = 4312;

    private static final class ContactIconRowData {
        final String lookupKey;
        final String displayName;
        final Drawable smallAvatar;
        final Drawable matrixIcon;
        final CharSequence summary;

        ContactIconRowData(String lookupKey, String displayName, Drawable smallAvatar,
                Drawable matrixIcon, CharSequence summary) {
            this.lookupKey = lookupKey;
            this.displayName = displayName;
            this.smallAvatar = smallAvatar;
            this.matrixIcon = matrixIcon;
            this.summary = summary;
        }
    }

    private boolean mPendingContactPick;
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
        setPreferencesFromResource(R.xml.glyph_essential_contact_icons_preferences, rootKey);
        Preference addContact = findPreference(KEY_ADD_CONTACT);
        if (addContact != null) {
            addContact.setOnPreferenceClickListener(p -> {
                startContactPicker();
                return true;
            });
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        loadContactIconRows();
    }

    @Override
    public void onDestroy() {
        mMainHandler.removeCallbacksAndMessages(null);
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void startContactPicker() {
        if (requireContext().checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) {
            mPendingContactPick = true;
            requestPermissions(new String[]{Manifest.permission.READ_CONTACTS},
                    REQUEST_CONTACTS_PERMISSION);
            return;
        }
        launchContactPickerIntent();
    }

    private void launchContactPickerIntent() {
        Intent pick = new Intent(Intent.ACTION_PICK, ContactsContract.Contacts.CONTENT_URI);
        try {
            startActivityForResult(pick, REQUEST_PICK_CONTACT);
        } catch (Exception e) {
            Toast.makeText(requireContext(), R.string.glyph_contact_pick_failed,
                    Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
            @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_CONTACTS_PERMISSION) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            loadContactIconRows();
            if (mPendingContactPick) {
                mPendingContactPick = false;
                launchContactPickerIntent();
            }
        } else {
            mPendingContactPick = false;
            Toast.makeText(requireContext(), R.string.glyph_contact_permission_required,
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_CONTACT || resultCode != Activity.RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        PickedContact picked = ContactAnimationMatcher.resolveContactFromUri(
                requireContext(), data.getData());
        if (picked == null) {
            Toast.makeText(requireContext(), R.string.glyph_contact_pick_failed,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        openIconPicker(picked.lookupKey, picked.displayName);
    }

    private void openIconPicker(String lookupKey, String displayName) {
        startActivity(new Intent(requireContext(), EssentialNotificationActivity.class)
                .putExtra(Constants.EXTRA_SCREEN, Constants.SCREEN_ESSENTIAL_CONTACT_ICON_PICKER)
                .putExtra(Constants.EXTRA_CONTACT_LOOKUP_KEY, lookupKey)
                .putExtra(Constants.EXTRA_CONTACT_NAME, displayName));
    }

    private void loadContactIconRows() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_CONTACTS);
        if (category == null) return;

        Context appContext = requireContext().getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        Set<String> contactKeys = AnimationOverridesStore.getEssentialIconContacts(prefs);
        if (contactKeys.isEmpty()) {
            category.removeAll();
            Preference empty = new Preference(requireContext());
            empty.setSelectable(false);
            empty.setPersistent(false);
            empty.setTitle(R.string.glyph_contact_animations_none);
            category.addPreference(empty);
            return;
        }

        IconChoices choices = EssentialIconCatalog.loadChoices(requireContext());
        int generation = ++mLoadGeneration;
        float density = getResources().getDisplayMetrics().density;
        int matrixIconSize = Math.max(96, Math.round(40f * density));
        int smallAvatarSize = Math.max(48, Math.round(24f * density));

        mExecutor.execute(() -> {
            List<ContactIconRowData> rows = new ArrayList<>(contactKeys.size());
            for (String lookupKey : contactKeys) {
                String icon = AnimationOverridesStore.getContactEssentialIcon(prefs, lookupKey);
                if (icon == null) continue;
                String fallbackName = AnimationOverridesStore.getStoredContactName(
                        prefs, lookupKey);
                ContactDisplayInfo info = ContactAnimationMatcher.loadContactDisplayInfo(
                        appContext, lookupKey, fallbackName, smallAvatarSize);
                Drawable matrixIcon = EssentialIconCatalog.buildIconDrawable(
                        appContext, icon, null, matrixIconSize);
                CharSequence summary = appContext.getString(
                        R.string.glyph_essential_notification_app_icon_current,
                        choices.labelFor(appContext, icon));
                rows.add(new ContactIconRowData(
                        lookupKey, info.displayName, info.avatar, matrixIcon, summary));
            }
            rows.sort((first, second) -> String.CASE_INSENSITIVE_ORDER.compare(
                    first.displayName, second.displayName));

            mMainHandler.post(() -> {
                if (!isAdded() || generation != mLoadGeneration) return;
                Context uiContext = requireContext();
                category.removeAll();
                if (rows.isEmpty()) {
                    Preference empty = new Preference(uiContext);
                    empty.setSelectable(false);
                    empty.setPersistent(false);
                    empty.setTitle(R.string.glyph_contact_animations_none);
                    category.addPreference(empty);
                    return;
                }
                for (ContactIconRowData row : rows) {
                    DeletablePreference pref = new DeletablePreference(uiContext);
                    pref.setPersistent(false);
                    pref.setKey("essential_contact_icon_" + row.lookupKey);
                    pref.setInlineTitleIcon(row.displayName, row.smallAvatar);
                    pref.setIcon(row.matrixIcon);
                    pref.setSummary(row.summary);
                    pref.setDeleteContentDescription(
                            uiContext.getString(R.string.accessibility_delete_icon));
                    pref.setOnPreferenceClickListener(clicked -> {
                        openIconPicker(row.lookupKey, row.displayName);
                        return true;
                    });
                    pref.setOnDeleteClickListener(v -> {
                        AnimationOverridesStore.clearContactEssentialIcon(
                                PreferenceManager.getDefaultSharedPreferences(uiContext),
                                row.lookupKey);
                        GlyphNotificationService.refresh(uiContext);
                        Toast.makeText(uiContext,
                                getString(R.string.glyph_essential_notification_contact_icon_removed,
                                        row.displayName),
                                Toast.LENGTH_SHORT).show();
                        loadContactIconRows();
                    });
                    category.addPreference(pref);
                }
            });
        });
    }
}
