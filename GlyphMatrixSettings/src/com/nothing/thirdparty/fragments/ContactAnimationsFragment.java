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
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.telephony.SubscriptionManager;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.CallsActivity;
import com.nothing.thirdparty.NotificationsActivity;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.manager.ContactAnimationMatcher;
import com.nothing.thirdparty.manager.ContactAnimationMatcher.ContactDisplayInfo;
import com.nothing.thirdparty.manager.ContactAnimationMatcher.PickedContact;
import com.nothing.thirdparty.ui.DeletablePreference;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lists contacts that have custom call or notification Glyph animations and lets
 * the user add, edit, or remove contact-specific overrides.
 */
public class ContactAnimationsFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_ADD_CONTACT = "glyph_add_contact_animation";
    private static final String KEY_CATEGORY_CONTACTS = "category_contact_animations";
    private static final int REQUEST_PICK_CONTACT = 4301;
    private static final int REQUEST_CONTACTS_PERMISSION = 4302;

    private static final class ContactRowData {
        final String lookupKey;
        final String displayName;
        final android.graphics.drawable.Drawable avatar;
        final String animationLabel;

        ContactRowData(String lookupKey, String displayName,
                android.graphics.drawable.Drawable avatar, String animationLabel) {
            this.lookupKey = lookupKey;
            this.displayName = displayName;
            this.avatar = avatar;
            this.animationLabel = animationLabel;
        }
    }

    private boolean mCallMode;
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
        String screen = requireActivity().getIntent().getStringExtra(Constants.EXTRA_SCREEN);
        mCallMode = Constants.SCREEN_CONTACT_CALL_ANIMATIONS.equals(screen);
        setPreferencesFromResource(R.xml.glyph_contact_animations_preferences, rootKey);

        Preference addContact = findPreference(KEY_ADD_CONTACT);
        if (addContact != null) {
            addContact.setSummary(mCallMode
                    ? R.string.glyph_contact_call_animations_add_summary
                    : R.string.glyph_contact_notification_animations_add_summary);
            addContact.setOnPreferenceClickListener(p -> {
                startContactPicker();
                return true;
            });
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        loadContactRows();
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
            loadContactRows();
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
        openAnimationPicker(picked.lookupKey, picked.displayName);
    }

    private void openAnimationPicker(String lookupKey, String displayName) {
        Intent intent;
        if (mCallMode) {
            intent = new Intent(requireContext(), CallsActivity.class)
                    .putExtra(Constants.EXTRA_SCREEN,
                            Constants.SCREEN_CONTACT_CALL_ANIMATION_PICKER)
                    .putExtra(Constants.EXTRA_CONTACT_LOOKUP_KEY, lookupKey)
                    .putExtra(Constants.EXTRA_CONTACT_NAME, displayName);
        } else {
            intent = new Intent(requireContext(), NotificationsActivity.class)
                    .putExtra(Constants.EXTRA_SCREEN,
                            Constants.SCREEN_CONTACT_NOTIFICATION_ANIMATION_PICKER)
                    .putExtra(Constants.EXTRA_CONTACT_LOOKUP_KEY, lookupKey)
                    .putExtra(Constants.EXTRA_CONTACT_NAME, displayName);
        }
        startActivity(intent);
    }

    private void loadContactRows() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_CONTACTS);
        if (category == null) return;

        Context appContext = requireContext().getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        Set<String> contactKeys = mCallMode
                ? AnimationOverridesStore.getCallOverrideContacts(prefs)
                : AnimationOverridesStore.getNotificationOverrideContacts(prefs);

        if (contactKeys.isEmpty()) {
            category.removeAll();
            Preference empty = new Preference(requireContext());
            empty.setSelectable(false);
            empty.setPersistent(false);
            empty.setTitle(R.string.glyph_contact_animations_none);
            category.addPreference(empty);
            return;
        }

        int generation = ++mLoadGeneration;
        float density = getResources().getDisplayMetrics().density;
        int avatarSizePx = Math.max(72, Math.round(40f * density));
        int defaultSubId = SubscriptionManager.getDefaultVoiceSubscriptionId();

        mExecutor.execute(() -> {
            List<ContactRowData> rows = new ArrayList<>(contactKeys.size());
            for (String lookupKey : contactKeys) {
                String animation = mCallMode
                        ? AnimationOverridesStore.getContactCallAnimation(prefs, lookupKey)
                        : AnimationOverridesStore.getContactNotificationAnimation(prefs, lookupKey);
                if (animation == null) continue;
                String fallbackName = AnimationOverridesStore.getStoredContactName(
                        prefs, lookupKey);
                ContactDisplayInfo info = ContactAnimationMatcher.loadContactDisplayInfo(
                        appContext, lookupKey, fallbackName, avatarSizePx);
                String animLabel = mCallMode
                        ? CallsFragment.getCallStyleLabel(appContext, defaultSubId, animation)
                        : NotificationsFragment.getNotificationStyleLabel(appContext, animation);
                rows.add(new ContactRowData(lookupKey, info.displayName, info.avatar, animLabel));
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
                for (ContactRowData row : rows) {
                    DeletablePreference pref = new DeletablePreference(uiContext);
                    pref.setPersistent(false);
                    pref.setKey("contact_anim_" + row.lookupKey);
                    pref.setTitle(row.displayName);
                    pref.setIcon(row.avatar);
                    pref.setSummary(getString(R.string.glyph_notification_app_animation_current,
                            row.animationLabel));
                    pref.setOnPreferenceClickListener(clicked -> {
                        openAnimationPicker(row.lookupKey, row.displayName);
                        return true;
                    });
                    pref.setOnDeleteClickListener(v -> {
                        SharedPreferences currentPrefs =
                                PreferenceManager.getDefaultSharedPreferences(uiContext);
                        if (mCallMode) {
                            AnimationOverridesStore.clearContactCallAnimation(
                                    currentPrefs, row.lookupKey);
                        } else {
                            AnimationOverridesStore.clearContactNotificationAnimation(
                                    currentPrefs, row.lookupKey);
                        }
                        Toast.makeText(uiContext,
                                getString(R.string.glyph_contact_animation_removed,
                                        row.displayName),
                                Toast.LENGTH_SHORT).show();
                        loadContactRows();
                    });
                    category.addPreference(pref);
                }
            });
        });
    }
}
