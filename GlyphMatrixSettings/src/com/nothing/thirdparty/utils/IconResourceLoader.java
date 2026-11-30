/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.util.Log;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.nothing.thirdparty.constants.Constants;

/**
 * Dynamic resource loader for icons and animations.
 * Discovers resources at runtime based on naming conventions:
 * - Notification icons: drawables starting with "notif_icon_"
 * - Notifications: raw resources starting with "notif_"
 * - Ring animations: raw resources starting with "ring_"
 * This allows adding new resources without code changes.
 */
public class IconResourceLoader {
    private static final String TAG = "IconResourceLoader";
    private static IconResourceLoader sInstance;
    
    private final Context mContext;
    private final Resources mResources;
    private final String mPackageName;
    
    private final Map<String, Drawable> mDrawableCache = new HashMap<>();
    private final Set<String> mNotificationIcons = new TreeSet<>();
    private final Set<String> mNotifications = new TreeSet<>();
    private final Set<String> mRingAnimations = new TreeSet<>();
    private final Map<String, List<int[]>> mAnimationCache = new HashMap<>();
    
    private boolean mInitialized = false;
    
    private IconResourceLoader(Context context) {
        mContext = context.getApplicationContext();
        mResources = mContext.getResources();
        mPackageName = mContext.getPackageName();
    }
    
    public static synchronized IconResourceLoader getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new IconResourceLoader(context);
        }
        return sInstance;
    }
    
    /**
     * Initialize the resource loader by scanning for available resources.
     * Call this once during application startup.
     */
    public void initialize() {
        if (mInitialized) return;
        
        discoverNotificationIcons();
        discoverNotifications();
        discoverRingAnimations();
        
        mInitialized = true;
        Log.i(TAG, String.format("IconResourceLoader initialized: %d notification icons, %d notifications, %d ring animations",
                mNotificationIcons.size(), mNotifications.size(), mRingAnimations.size()));
    }
    
    /**
     * Discover notification icons: drawables starting with "notif_icon_"
     */
    private void discoverNotificationIcons() {
        String prefix = Constants.PREFIX_NOTIF_ICON;
        discoverDrawablesWithPrefix(prefix, mNotificationIcons);
    }
    
    /**
     * Discover notifications: raw resources starting with "notif_"
     */
    private void discoverNotifications() {
        String prefix = Constants.PREFIX_NOTIF;
        discoverRawResourcesWithPrefix(prefix, mNotifications);
    }
    
    /**
     * Discover ring animations: raw resources starting with "ring_"
     */
    private void discoverRingAnimations() {
        String prefix = Constants.PREFIX_RING;
        discoverRawResourcesWithPrefix(prefix, mRingAnimations);
    }
    
    /**
     * Discover drawable resources with a given prefix.
     */
    private void discoverDrawablesWithPrefix(String prefix, Set<String> targetSet) {
        // Use reflection to scan all drawable fields
        try {
            Field[] fields = Class.forName(mPackageName + ".R$drawable").getFields();
            for (Field field : fields) {
                String name = field.getName();
                if (name.startsWith(prefix)) {
                    targetSet.add(name);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not scan drawable fields for prefix: " + prefix, e);
        }
    }
    
    /**
     * Discover raw resources with a given prefix.
     */
    private void discoverRawResourcesWithPrefix(String prefix, Set<String> targetSet) {
        try {
            Field[] fields = Class.forName(mPackageName + ".R$raw").getFields();
            for (Field field : fields) {
                String name = field.getName();
                if (name.startsWith(prefix)) {
                    targetSet.add(name);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not scan raw fields for prefix: " + prefix, e);
        }
    }
    
    /**
     * Check if a resource name looks like an icon.
     */
    private boolean isIconName(String name) {
        if (name.startsWith("ic_")) {
            return true;
        }
        return false;
    }
    
    /**
     * Load animations from raw resources.
     */
    private void loadAnimations() {
        // Load all discovered raw resources as animations
        for (String name : mNotifications) {
            loadAnimation(name);
        }
        for (String name : mRingAnimations) {
            loadAnimation(name);
        }
        // Also load toy animation names
        for (String name : Constants.TOY_ANIMATION_NAMES) {
            loadAnimation(name);
        }
    }
    
    private void loadAnimation(String name) {
        int id = mResources.getIdentifier(name, "raw", mPackageName);
        if (id != 0) {
            try {
                List<int[]> frames = GlyphAnimationAssets.loadAsList(mContext, name);
                if (frames != null && !frames.isEmpty()) {
                    mAnimationCache.put(name, frames);
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to load animation: " + name, e);
            }
        }
    }
    
    /**
     * Get a drawable by icon name.
     */
    public Drawable getDrawable(String iconName) {
        if (iconName == null) return null;
        
        Drawable cached = mDrawableCache.get(iconName);
        if (cached != null) {
            return cached;
        }
        
        int id = mResources.getIdentifier(iconName, "drawable", mPackageName);
        if (id != 0) {
            Drawable drawable = mResources.getDrawable(id, mContext.getTheme());
            if (drawable != null) {
                mDrawableCache.put(iconName, drawable);
                return drawable;
            }
        }
        
        return null;
    }
    
    /**
     * Get an animation by name.
     */
    public List<int[]> getAnimation(String animationName) {
        return mAnimationCache.get(animationName);
    }
    
    /**
     * Get all notification icon names (from "notif_icon_" prefix).
     */
    public Set<String> getNotificationIcons() {
        return new HashSet<>(mNotificationIcons);
    }
    
    /**
     * Get all notification names (from "notif_" prefix).
     */
    public Set<String> getNotifications() {
        return new HashSet<>(mNotifications);
    }
    
    /**
     * Get all ring animation names (from "ring_" prefix).
     */
    public Set<String> getRingAnimations() {
        return new HashSet<>(mRingAnimations);
    }
    
    /**
     * Get notification icon names stripped of "notif_icon_" prefix for display.
     */
    public List<String> getNotificationIconDisplayNames() {
        List<String> displayNames = new ArrayList<>();
        String prefix = Constants.PREFIX_NOTIF_ICON;
        for (String name : mNotificationIcons) {
            if (name.startsWith(prefix)) {
                displayNames.add(name.substring(prefix.length()).replace('_', ' '));
            }
        }
        return displayNames;
    }
    
    /**
     * Get notification icon resource names (with "notif_icon_" prefix).
     */
    public List<String> getNotificationIconResourceNames() {
        List<String> names = new ArrayList<>();
        for (String name : mNotificationIcons) {
            names.add(name); // Already has "notif_icon_" prefix
        }
        return names;
    }
    
    /**
     * Get notification names (without "notif_" prefix for display).
     */
    public List<String> getNotificationDisplayNames() {
        List<String> displayNames = new ArrayList<>();
        String prefix = Constants.PREFIX_NOTIF;
        for (String name : mNotifications) {
            if (name.startsWith(prefix)) {
                displayNames.add(name.substring(prefix.length()).replace('_', ' '));
            }
        }
        return displayNames;
    }
    
    /**
     * Get notification resource names (with "notif_" prefix).
     */
    public List<String> getNotificationResourceNames() {
        return new ArrayList<>(mNotifications);
    }
    
    /**
     * Get ring animation names (without "ring_" prefix for display).
     */
    public List<String> getRingAnimationDisplayNames() {
        List<String> displayNames = new ArrayList<>();
        String prefix = Constants.PREFIX_RING;
        for (String name : mRingAnimations) {
            if (name.startsWith(prefix)) {
                displayNames.add(name.substring(prefix.length()));
            }
        }
        return displayNames;
    }
    
    /**
     * Get ring animation resource names (with "ring_" prefix).
     */
    public List<String> getRingAnimationResourceNames() {
        return new ArrayList<>(mRingAnimations);
    }
    
    /**
     * Check if an icon is available.
     */
    public boolean hasIcon(String iconName) {
        return mNotificationIcons.contains(iconName)
                || mResources.getIdentifier(iconName, "drawable", mPackageName) != 0;
    }
    
    /**
     * Get animation names.
     */
    public Set<String> getAnimationNames() {
        return new HashSet<>(mAnimationCache.keySet());
    }
    
    /**
     * Clear caches.
     */
    public void clearCache() {
        mDrawableCache.clear();
        mAnimationCache.clear();
    }
}
