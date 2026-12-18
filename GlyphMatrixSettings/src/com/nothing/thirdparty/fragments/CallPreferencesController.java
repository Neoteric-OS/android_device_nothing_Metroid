/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.text.TextUtils;
import android.util.Log;

import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;

import com.nothing.thirdparty.CallsActivity;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Manages the Calls category preferences inside {@link GlyphMatrixSettingsFragment}:
 * per-SIM call style entries.
 */
final class CallPreferencesController {
    private static final String KEY_CALL_SIM_PREFIX = "glyph_call_sim_";

    private final PreferenceFragmentCompat mFragment;
    private final SubscriptionManager.OnSubscriptionsChangedListener mSubscriptionListener =
            new SubscriptionManager.OnSubscriptionsChangedListener() {
                @Override
                public void onSubscriptionsChanged() {
                    if (mFragment.isResumed()) setup();
                }
            };
    private SubscriptionManager mListeningManager;

    CallPreferencesController(PreferenceFragmentCompat fragment) {
        mFragment = fragment;
    }

    void startListening() {
        Context context = mFragment.requireContext();
        SubscriptionManager manager = context.getSystemService(SubscriptionManager.class);
        if (manager == null) return;
        try {
            manager.addOnSubscriptionsChangedListener(context.getMainExecutor(), mSubscriptionListener);
            mListeningManager = manager;
        } catch (SecurityException e) {
            Log.w("GlyphCallPreferences", "Cannot listen for subscription changes", e);
        }
    }

    void stopListening() {
        if (mListeningManager != null) {
            mListeningManager.removeOnSubscriptionsChangedListener(mSubscriptionListener);
            mListeningManager = null;
        }
    }

    void setup() {
        PreferenceCategory category = mFragment.findPreference(Constants.KEY_CATEGORY_CALLS);
        if (category == null) return;
        Context context = mFragment.requireContext();

        List<SubscriptionInfo> active = new ArrayList<>();
        try {
            SubscriptionManager manager = context.getSystemService(SubscriptionManager.class);
            List<SubscriptionInfo> infos = manager == null ? null : manager.getActiveSubscriptionInfoList();
            if (infos != null) active.addAll(infos);
        } catch (SecurityException e) {
            Log.w("GlyphCallPreferences", "Cannot read active subscriptions", e);
        }

        List<Preference> toRemove = new ArrayList<>();
        for (int i = 0; i < category.getPreferenceCount(); i++) {
            Preference existing = category.getPreference(i);
            String key = existing.getKey();
            if (key != null && (key.startsWith(KEY_CALL_SIM_PREFIX)
                    || Constants.CALL_ANIMATION_CONTACT_OVERRIDES.equals(key))) {
                toRemove.add(existing);
            }
        }
        for (Preference existing : toRemove) {
            category.removePreference(existing);
        }

        // Always add SIM 1 and SIM 2 preferences
        for (int slot = 0; slot < 2; slot++) {
            SubscriptionInfo info = findSubscriptionBySlot(active, slot);
            String carrier = info != null ? getCarrierName(info) : "SIM " + (slot + 1);
            int subId = info != null ? info.getSubscriptionId() : getSubIdForSlot(slot);
            addSimPreference(context, category, subId, slot + 1, carrier);
        }
        addContactAnimationsPreference(context, category);

        SwitchPreferenceCompat callAnimations = mFragment.findPreference(
                Constants.CALL_ANIMATIONS_ENABLED);
        boolean matrixEnabled = android.provider.Settings.Global.getInt(
                context.getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
        applyEnabled(matrixEnabled && callAnimations != null && callAnimations.isChecked());
    }

    private SubscriptionInfo findSubscriptionBySlot(List<SubscriptionInfo> active, int slot) {
        for (SubscriptionInfo info : active) {
            if (info.getSimSlotIndex() == slot) {
                return info;
            }
        }
        return null;
    }

    private String getSimCarrierName(List<SubscriptionInfo> active, int slot) {
        SubscriptionInfo info = findSubscriptionBySlot(active, slot);
        return info != null ? getCarrierName(info) : "SIM " + (slot + 1);
    }

    private String getCarrierName(SubscriptionInfo info) {
        CharSequence carrier = info.getCarrierName();
        if (TextUtils.isEmpty(carrier)) carrier = info.getDisplayName();
        return TextUtils.isEmpty(carrier) ? "SIM" : carrier.toString();
    }

    private int getSubIdForSlot(int slot) {
        // Use a predictable subId for non-existent SIMs based on slot
        // This ensures the preference key is stable even when SIM is not inserted
        return SubscriptionManager.INVALID_SUBSCRIPTION_ID + slot + 1;
    }

    void applyEnabled(boolean enabled) {
        PreferenceCategory category = mFragment.findPreference(Constants.KEY_CATEGORY_CALLS);
        if (category == null) return;
        for (int i = 0; i < category.getPreferenceCount(); i++) {
            Preference preference = category.getPreference(i);
            String key = preference.getKey();
            if (key != null && (key.startsWith(KEY_CALL_SIM_PREFIX)
                    || Constants.CALL_ANIMATION_CONTACT_OVERRIDES.equals(key))) {
                preference.setEnabled(enabled);
            }
        }
    }

    private void addContactAnimationsPreference(Context context, PreferenceCategory category) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        int contactCount = AnimationOverridesStore.getCallOverrideContacts(prefs).size();

        Preference contactPref = new Preference(context);
        contactPref.setPersistent(false);
        contactPref.setKey(Constants.CALL_ANIMATION_CONTACT_OVERRIDES);
        contactPref.setTitle(R.string.glyph_call_contact_animations_title);
        contactPref.setSummary(contactCount == 0
                ? mFragment.getString(R.string.glyph_call_contact_animations_summary)
                : context.getResources().getQuantityString(
                        R.plurals.glyph_contact_animations_selected,
                        contactCount, contactCount));
        contactPref.setOnPreferenceClickListener(p -> {
            Intent intent = new Intent(context, CallsActivity.class);
            intent.putExtra(Constants.EXTRA_SCREEN, Constants.SCREEN_CONTACT_CALL_ANIMATIONS);
            mFragment.startActivity(intent);
            return true;
        });
        category.addPreference(contactPref);
    }

    private void addSimPreference(Context context, PreferenceCategory category,
            int subId, int slot, String carrier) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String currentStyle = prefs.getString(Constants.CALL_ANIMATION_SUB_PREFIX + subId,
                Constants.DEFAULT_CALL_ANIMATION_STYLE);

        Preference simPref = new Preference(context);
        simPref.setPersistent(false);
        simPref.setKey(KEY_CALL_SIM_PREFIX + subId);
        simPref.setTitle(mFragment.getString(R.string.glyph_call_sim_title, slot, carrier));
        simPref.setSummary(CallsFragment.getCallStyleLabel(context, subId, currentStyle));
        simPref.setOnPreferenceClickListener(p -> {
            Intent intent = new Intent(context, CallsActivity.class);
            intent.putExtra(Constants.EXTRA_CALL_SUB_ID, subId);
            intent.putExtra(Constants.EXTRA_CALL_SIM_SLOT, slot);
            intent.putExtra(Constants.EXTRA_CALL_CARRIER, carrier);
            mFragment.startActivity(intent);
            return true;
        });
        category.addPreference(simPref);
    }
}
