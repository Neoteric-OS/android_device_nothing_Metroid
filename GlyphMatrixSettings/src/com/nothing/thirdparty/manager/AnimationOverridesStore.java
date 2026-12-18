/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import com.nothing.thirdparty.assets.GlyphComposerFile;
import com.nothing.thirdparty.constants.Constants;

import java.io.File;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Persists and manages per-app notification animation overrides and
 * per-contact call & notification animation overrides in SharedPreferences.
 */
public final class AnimationOverridesStore {
    private AnimationOverridesStore() {}

    // =========================================================================
    // Per-app notification animations
    // =========================================================================

    public static String getAppNotificationAnimation(SharedPreferences prefs, String packageName) {
        if (prefs == null || TextUtils.isEmpty(packageName)) return null;
        return prefs.getString(Constants.NOTIFICATION_ANIMATION_APP_PREFIX + packageName, null);
    }

    public static void setAppNotificationAnimation(SharedPreferences prefs, String packageName,
            String animation) {
        if (prefs == null || TextUtils.isEmpty(packageName)) return;
        SharedPreferences.Editor editor = prefs.edit();
        if (TextUtils.isEmpty(animation)) {
            editor.remove(Constants.NOTIFICATION_ANIMATION_APP_PREFIX + packageName);
        } else {
            editor.putString(Constants.NOTIFICATION_ANIMATION_APP_PREFIX + packageName, animation);
        }
        editor.apply();
    }

    public static void clearAppNotificationAnimation(SharedPreferences prefs, String packageName) {
        if (prefs == null || TextUtils.isEmpty(packageName)) return;
        prefs.edit().remove(Constants.NOTIFICATION_ANIMATION_APP_PREFIX + packageName).apply();
    }

    public static Set<String> getCustomizedNotificationApps(SharedPreferences prefs) {
        if (prefs == null) return Collections.emptySet();
        Set<String> result = new HashSet<>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            String key = entry.getKey();
            if (key != null && key.startsWith(Constants.NOTIFICATION_ANIMATION_APP_PREFIX)
                    && entry.getValue() instanceof String
                    && !TextUtils.isEmpty((String) entry.getValue())) {
                result.add(key.substring(Constants.NOTIFICATION_ANIMATION_APP_PREFIX.length()));
            }
        }
        return result;
    }

    public static boolean isAppEnabledForNotificationAnimations(SharedPreferences prefs,
            String packageName) {
        if (prefs == null || TextUtils.isEmpty(packageName)) return false;
        if (prefs.contains(Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS)) {
            Set<String> excluded = prefs.getStringSet(
                    Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS, Collections.emptySet());
            return excluded == null || !excluded.contains(packageName);
        }
        if (prefs.contains(Constants.NOTIFICATION_ANIMATION_APPS)) {
            Set<String> allowed = prefs.getStringSet(
                    Constants.NOTIFICATION_ANIMATION_APPS, Collections.emptySet());
            return allowed != null && allowed.contains(packageName);
        }
        return true;
    }

    // =========================================================================
    // Per-contact call animations
    // =========================================================================

    public static Set<String> getCallOverrideContacts(SharedPreferences prefs) {
        if (prefs == null) return Collections.emptySet();
        Set<String> raw = prefs.getStringSet(Constants.CALL_ANIMATION_CONTACTS, null);
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        Set<String> valid = new HashSet<>();
        for (String lookupKey : raw) {
            if (!TextUtils.isEmpty(lookupKey)
                    && !TextUtils.isEmpty(getContactCallAnimation(prefs, lookupKey))) {
                valid.add(lookupKey);
            }
        }
        return valid;
    }

    public static boolean hasAnyCallOverrides(SharedPreferences prefs) {
        return !getCallOverrideContacts(prefs).isEmpty();
    }

    public static String getContactCallAnimation(SharedPreferences prefs, String lookupKey) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return null;
        return prefs.getString(Constants.CALL_ANIMATION_CONTACT_PREFIX + lookupKey, null);
    }

    public static void setContactCallAnimation(SharedPreferences prefs, String lookupKey,
            String displayName, String style) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return;
        if (TextUtils.isEmpty(style)) {
            clearContactCallAnimation(prefs, lookupKey);
            return;
        }
        Set<String> contacts = new HashSet<>(
                prefs.getStringSet(Constants.CALL_ANIMATION_CONTACTS, Collections.emptySet()));
        contacts.add(lookupKey);
        SharedPreferences.Editor editor = prefs.edit()
                .putStringSet(Constants.CALL_ANIMATION_CONTACTS, contacts)
                .putString(Constants.CALL_ANIMATION_CONTACT_PREFIX + lookupKey, style);
        if (!TextUtils.isEmpty(displayName)) {
            editor.putString(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey, displayName);
        }
        editor.apply();
    }

    public static void clearContactCallAnimation(SharedPreferences prefs, String lookupKey) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return;
        Set<String> contacts = new HashSet<>(
                prefs.getStringSet(Constants.CALL_ANIMATION_CONTACTS, Collections.emptySet()));
        contacts.remove(lookupKey);
        SharedPreferences.Editor editor = prefs.edit()
                .putStringSet(Constants.CALL_ANIMATION_CONTACTS, contacts)
                .remove(Constants.CALL_ANIMATION_CONTACT_PREFIX + lookupKey);
        if (TextUtils.isEmpty(getContactNotificationAnimation(prefs, lookupKey))
                && TextUtils.isEmpty(getContactEssentialIcon(prefs, lookupKey))) {
            editor.remove(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey);
        }
        editor.apply();
    }

    // =========================================================================
    // Per-contact notification animations
    // =========================================================================

    public static Set<String> getNotificationOverrideContacts(SharedPreferences prefs) {
        if (prefs == null) return Collections.emptySet();
        Set<String> raw = prefs.getStringSet(Constants.NOTIFICATION_ANIMATION_CONTACTS, null);
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        Set<String> valid = new HashSet<>();
        for (String lookupKey : raw) {
            if (!TextUtils.isEmpty(lookupKey)
                    && !TextUtils.isEmpty(getContactNotificationAnimation(prefs, lookupKey))) {
                valid.add(lookupKey);
            }
        }
        return valid;
    }

    public static boolean hasAnyNotificationOverrides(SharedPreferences prefs) {
        return !getNotificationOverrideContacts(prefs).isEmpty();
    }

    public static String getContactNotificationAnimation(SharedPreferences prefs,
            String lookupKey) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return null;
        return prefs.getString(Constants.NOTIFICATION_ANIMATION_CONTACT_PREFIX + lookupKey, null);
    }

    public static void setContactNotificationAnimation(SharedPreferences prefs, String lookupKey,
            String displayName, String animation) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return;
        if (TextUtils.isEmpty(animation)) {
            clearContactNotificationAnimation(prefs, lookupKey);
            return;
        }
        Set<String> contacts = new HashSet<>(
                prefs.getStringSet(Constants.NOTIFICATION_ANIMATION_CONTACTS,
                        Collections.emptySet()));
        contacts.add(lookupKey);
        SharedPreferences.Editor editor = prefs.edit()
                .putStringSet(Constants.NOTIFICATION_ANIMATION_CONTACTS, contacts)
                .putString(Constants.NOTIFICATION_ANIMATION_CONTACT_PREFIX + lookupKey, animation);
        if (!TextUtils.isEmpty(displayName)) {
            editor.putString(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey, displayName);
        }
        editor.apply();
    }

    public static void clearContactNotificationAnimation(SharedPreferences prefs,
            String lookupKey) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return;
        Set<String> contacts = new HashSet<>(
                prefs.getStringSet(Constants.NOTIFICATION_ANIMATION_CONTACTS,
                        Collections.emptySet()));
        contacts.remove(lookupKey);
        SharedPreferences.Editor editor = prefs.edit()
                .putStringSet(Constants.NOTIFICATION_ANIMATION_CONTACTS, contacts)
                .remove(Constants.NOTIFICATION_ANIMATION_CONTACT_PREFIX + lookupKey);
        if (TextUtils.isEmpty(getContactCallAnimation(prefs, lookupKey))
                && TextUtils.isEmpty(getContactEssentialIcon(prefs, lookupKey))) {
            editor.remove(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey);
        }
        editor.apply();
    }

    // =========================================================================
    // Per-contact essential notification icons
    // =========================================================================

    public static Set<String> getEssentialIconContacts(SharedPreferences prefs) {
        if (prefs == null) return Collections.emptySet();
        Set<String> raw = prefs.getStringSet(Constants.ESSENTIAL_NOTIFICATION_CONTACTS, null);
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        Set<String> valid = new HashSet<>();
        for (String lookupKey : raw) {
            if (!TextUtils.isEmpty(lookupKey)
                    && !TextUtils.isEmpty(getContactEssentialIcon(prefs, lookupKey))) {
                valid.add(lookupKey);
            }
        }
        return valid;
    }

    public static boolean hasAnyEssentialIconContacts(SharedPreferences prefs) {
        return !getEssentialIconContacts(prefs).isEmpty();
    }

    public static String getContactEssentialIcon(SharedPreferences prefs, String lookupKey) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return null;
        return prefs.getString(Constants.ESSENTIAL_NOTIFICATION_CONTACT_ICON_PREFIX + lookupKey,
                null);
    }

    public static void setContactEssentialIcon(SharedPreferences prefs, String lookupKey,
            String displayName, String icon) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return;
        if (TextUtils.isEmpty(icon)) {
            clearContactEssentialIcon(prefs, lookupKey);
            return;
        }
        Set<String> contacts = new HashSet<>(
                prefs.getStringSet(Constants.ESSENTIAL_NOTIFICATION_CONTACTS,
                        Collections.emptySet()));
        contacts.add(lookupKey);
        SharedPreferences.Editor editor = prefs.edit()
                .putStringSet(Constants.ESSENTIAL_NOTIFICATION_CONTACTS, contacts)
                .putString(Constants.ESSENTIAL_NOTIFICATION_CONTACT_ICON_PREFIX + lookupKey, icon);
        if (!TextUtils.isEmpty(displayName)) {
            editor.putString(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey, displayName);
        }
        editor.apply();
    }

    public static void clearContactEssentialIcon(SharedPreferences prefs, String lookupKey) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return;
        Set<String> contacts = new HashSet<>(
                prefs.getStringSet(Constants.ESSENTIAL_NOTIFICATION_CONTACTS,
                        Collections.emptySet()));
        contacts.remove(lookupKey);
        SharedPreferences.Editor editor = prefs.edit()
                .putStringSet(Constants.ESSENTIAL_NOTIFICATION_CONTACTS, contacts)
                .remove(Constants.ESSENTIAL_NOTIFICATION_CONTACT_ICON_PREFIX + lookupKey);
        if (TextUtils.isEmpty(getContactCallAnimation(prefs, lookupKey))
                && TextUtils.isEmpty(getContactNotificationAnimation(prefs, lookupKey))) {
            editor.remove(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey);
        }
        editor.apply();
    }

    /**
     * Removes any per-contact essential notification icon override that referenced a deleted
     * custom icon. Returns true if any contact override was modified.
     */
    public static boolean clearDeletedEssentialIcon(SharedPreferences prefs, String deletedIcon) {
        if (prefs == null || TextUtils.isEmpty(deletedIcon)) return false;
        Set<String> contacts = new HashSet<>(
                prefs.getStringSet(Constants.ESSENTIAL_NOTIFICATION_CONTACTS,
                        Collections.emptySet()));
        SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;
        for (String lookupKey : new HashSet<>(contacts)) {
            if (deletedIcon.equals(getContactEssentialIcon(prefs, lookupKey))) {
                contacts.remove(lookupKey);
                editor.remove(Constants.ESSENTIAL_NOTIFICATION_CONTACT_ICON_PREFIX + lookupKey);
                if (TextUtils.isEmpty(getContactCallAnimation(prefs, lookupKey))
                        && TextUtils.isEmpty(getContactNotificationAnimation(prefs, lookupKey))) {
                    editor.remove(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey);
                }
                changed = true;
            }
        }
        if (changed) {
            editor.putStringSet(Constants.ESSENTIAL_NOTIFICATION_CONTACTS, contacts).apply();
        }
        return changed;
    }

    // =========================================================================
    // Contact display name cache & helpers
    // =========================================================================

    public static String getStoredContactName(SharedPreferences prefs, String lookupKey) {
        if (prefs == null || TextUtils.isEmpty(lookupKey)) return null;
        return prefs.getString(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey, null);
    }

    public static Set<String> getAllOverrideContacts(SharedPreferences prefs) {
        Set<String> all = new HashSet<>();
        all.addAll(getCallOverrideContacts(prefs));
        all.addAll(getNotificationOverrideContacts(prefs));
        all.addAll(getEssentialIconContacts(prefs));
        return all;
    }

    /**
     * Checks whether a stored animation value is still usable (in particular, if it
     * references an imported composer file, verifies that the file still exists).
     */
    public static boolean isAnimationUsable(Context context, String style) {
        if (TextUtils.isEmpty(style)) return false;
        if (GlyphComposerFile.isComposerStyle(style)) {
            File file = GlyphComposerFile.animationFile(context, style);
            return file != null && file.isFile();
        }
        return true;
    }

    /**
     * Clears any SIM, global, per-app, or per-contact references to a deleted
     * imported composer animation in the specified namespace.
     */
    public static void clearDeletedAnimation(SharedPreferences prefs, String deletedStyle,
            GlyphComposerFile.AnimType type) {
        if (prefs == null || TextUtils.isEmpty(deletedStyle)) return;
        SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;

        if (type == GlyphComposerFile.AnimType.CALL) {
            for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                String key = entry.getKey();
                if (key == null || !deletedStyle.equals(entry.getValue())) continue;
                if (key.startsWith(Constants.CALL_ANIMATION_SUB_PREFIX)) {
                    editor.putString(key, Constants.DEFAULT_CALL_ANIMATION_STYLE);
                    changed = true;
                }
            }
            Set<String> callContacts = new HashSet<>(
                    prefs.getStringSet(Constants.CALL_ANIMATION_CONTACTS, Collections.emptySet()));
            boolean contactsChanged = false;
            for (String lookupKey : new HashSet<>(callContacts)) {
                if (deletedStyle.equals(getContactCallAnimation(prefs, lookupKey))) {
                    callContacts.remove(lookupKey);
                    editor.remove(Constants.CALL_ANIMATION_CONTACT_PREFIX + lookupKey);
                    if (TextUtils.isEmpty(getContactNotificationAnimation(prefs, lookupKey))
                            && TextUtils.isEmpty(getContactEssentialIcon(prefs, lookupKey))) {
                        editor.remove(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey);
                    }
                    contactsChanged = true;
                    changed = true;
                }
            }
            if (contactsChanged) {
                editor.putStringSet(Constants.CALL_ANIMATION_CONTACTS, callContacts);
            }
        } else {
            if (deletedStyle.equals(prefs.getString(Constants.NOTIFICATION_ANIMATION, null))) {
                editor.putString(Constants.NOTIFICATION_ANIMATION,
                        Constants.DEFAULT_NOTIFICATION_ANIMATION);
                changed = true;
            }
            for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                String key = entry.getKey();
                if (key != null && key.startsWith(Constants.NOTIFICATION_ANIMATION_APP_PREFIX)
                        && deletedStyle.equals(entry.getValue())) {
                    editor.remove(key);
                    changed = true;
                }
            }
            Set<String> notifContacts = new HashSet<>(
                    prefs.getStringSet(Constants.NOTIFICATION_ANIMATION_CONTACTS,
                            Collections.emptySet()));
            boolean contactsChanged = false;
            for (String lookupKey : new HashSet<>(notifContacts)) {
                if (deletedStyle.equals(getContactNotificationAnimation(prefs, lookupKey))) {
                    notifContacts.remove(lookupKey);
                    editor.remove(Constants.NOTIFICATION_ANIMATION_CONTACT_PREFIX + lookupKey);
                    if (TextUtils.isEmpty(getContactCallAnimation(prefs, lookupKey))
                            && TextUtils.isEmpty(getContactEssentialIcon(prefs, lookupKey))) {
                        editor.remove(Constants.CONTACT_DISPLAY_NAME_PREFIX + lookupKey);
                    }
                    contactsChanged = true;
                    changed = true;
                }
            }
            if (contactsChanged) {
                editor.putStringSet(Constants.NOTIFICATION_ANIMATION_CONTACTS, notifContacts);
            }
        }

        if (changed) editor.apply();
    }
}
