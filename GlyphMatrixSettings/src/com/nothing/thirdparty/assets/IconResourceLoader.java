/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.assets;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com.nothing.thirdparty.constants.Constants;

/**
 * Dynamic resource discovery for icons and animations based on naming conventions:
 * - Notification icons: drawables starting with "notif_icon_"
 * - Notifications: raw resources starting with "notif_"
 * - Ring animations: raw resources starting with "ring_"
 */
public class IconResourceLoader {
    private static final String TAG = "IconResourceLoader";
    private static IconResourceLoader sInstance;

    private final String mPackageName;
    private final Set<String> mNotificationIcons = new TreeSet<>();
    private final Set<String> mNotifications = new TreeSet<>();
    private final Set<String> mRingAnimations = new TreeSet<>();

    private boolean mInitialized = false;

    private IconResourceLoader(Context context) {
        mPackageName = context.getApplicationContext().getPackageName();
    }

    public static synchronized IconResourceLoader getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new IconResourceLoader(context);
        }
        return sInstance;
    }

    public void initialize() {
        if (mInitialized) return;

        discoverWithPrefix("R$drawable", Constants.PREFIX_NOTIF_ICON, mNotificationIcons);
        discoverWithPrefix("R$raw", Constants.PREFIX_NOTIF, mNotifications);
        discoverWithPrefix("R$raw", Constants.PREFIX_RING, mRingAnimations);

        mInitialized = true;
        Log.i(TAG, String.format("IconResourceLoader initialized: %d notification icons, %d notifications, %d ring animations",
                mNotificationIcons.size(), mNotifications.size(), mRingAnimations.size()));
    }

    private void discoverWithPrefix(String rInnerClass, String prefix, Set<String> targetSet) {
        try {
            Field[] fields = Class.forName(mPackageName + "." + rInnerClass).getFields();
            for (Field field : fields) {
                String name = field.getName();
                if (name.startsWith(prefix)) {
                    targetSet.add(name);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not scan " + rInnerClass + " fields for prefix: " + prefix, e);
        }
    }

    public List<String> getNotificationIconDisplayNames() {
        return toDisplayNames(mNotificationIcons, Constants.PREFIX_NOTIF_ICON, true);
    }

    public List<String> getNotificationIconResourceNames() {
        return new ArrayList<>(mNotificationIcons);
    }

    public List<String> getNotificationDisplayNames() {
        return toDisplayNames(mNotifications, Constants.PREFIX_NOTIF, true);
    }

    public List<String> getNotificationResourceNames() {
        return new ArrayList<>(mNotifications);
    }

    public List<String> getRingAnimationDisplayNames() {
        return toDisplayNames(mRingAnimations, Constants.PREFIX_RING, false);
    }

    public List<String> getRingAnimationResourceNames() {
        return new ArrayList<>(mRingAnimations);
    }

    private static List<String> toDisplayNames(Set<String> names, String prefix, boolean replaceUnderscores) {
        List<String> displayNames = new ArrayList<>(names.size());
        int prefixLen = prefix.length();
        for (String name : names) {
            if (name.startsWith(prefix)) {
                String stripped = name.substring(prefixLen);
                displayNames.add(replaceUnderscores ? stripped.replace('_', ' ') : stripped);
            }
        }
        return displayNames;
    }
}
