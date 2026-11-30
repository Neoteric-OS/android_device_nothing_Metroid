/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.assets;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.util.Log;

import androidx.preference.PreferenceManager;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/** Storage and matrix conversion for user-imported essential notification icons. */
public final class EssentialNotificationIcons {
    private static final String TAG = "EssentialNotifIcons";
    private static final Pattern HEX_ID_PATTERN = Pattern.compile("[a-fA-F0-9-]+");
    public static final String VALUE_PREFIX = Constants.PREFIX_CUSTOM_ICON;

    public static final class Icon {
        public final String value;
        public final String name;

        public Icon(String value, String name) {
            this.value = value;
            this.name = name;
        }
    }

    private EssentialNotificationIcons() {}

    public static File directory(Context context) {
        return new File(context.getFilesDir(), Constants.DIR_CUSTOM_ICONS);
    }

    public static File file(Context context, String value) {
        if (value == null || !value.startsWith(Constants.PREFIX_CUSTOM_ICON)) return null;
        String id = value.substring(Constants.PREFIX_CUSTOM_ICON.length());
        if (id.isEmpty() || !HEX_ID_PATTERN.matcher(id).matches()) return null;
        return new File(directory(context), id + ".png");
    }

    public static List<Icon> list(Context context, SharedPreferences preferences) {
        List<Icon> icons = new ArrayList<>();
        File[] files = directory(context).listFiles((dir, name) -> name.endsWith(".png"));
        if (files == null) return icons;
        for (File file : files) {
            String id = file.getName().substring(0, file.getName().length() - 4);
            String value = Constants.PREFIX_CUSTOM_ICON + id;
            String name = preferences.getString(Constants.PREFIX_CUSTOM_ICON_NAME + id, file.getName());
            icons.add(new Icon(value, name));
        }
        icons.sort(Comparator.comparing(icon -> icon.name.toLowerCase(Locale.ROOT)));
        return icons;
    }

    public static String namePreferenceKey(String value) {
        if (value == null || !value.startsWith(Constants.PREFIX_CUSTOM_ICON)) return null;
        return Constants.PREFIX_CUSTOM_ICON_NAME + value.substring(Constants.PREFIX_CUSTOM_ICON.length());
    }

    /** Deletes a custom icon file and its stored name. Returns the display name. */
    public static String deleteIcon(Context context, String value) {
        File file = file(context, value);
        if (file != null && file.isFile()) {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            String name = prefs.getString(namePreferenceKey(value), file.getName());
            file.delete();
            prefs.edit().remove(namePreferenceKey(value)).apply();
            return name != null && !name.trim().isEmpty() ? name : file.getName();
        }
        return null;
    }

    public static int[] loadFrame(Context context, String value) {
        File file = file(context, value);
        if (file == null || !file.isFile()) return null;
        Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (bitmap == null) return null;
        try {
            return GlyphAnimationAssets.drawableMatrixFrame(
                    new BitmapDrawable(context.getResources(), bitmap));
        } finally {
            bitmap.recycle();
        }
    }

    /**
     * Builds a 25x25 matrix frame for a stock, custom, or built-in fallback essential notification icon.
     */
    public static int[] buildFallbackOrStockFrame(Context context, String icon) {
        if (icon != null && icon.startsWith(VALUE_PREFIX)) {
            int[] imported = loadFrame(context, icon);
            if (imported != null) return imported;
        }
        if (icon != null && icon.startsWith(Constants.PREFIX_NOTIF_ICON)) {
            int resource = context.getResources().getIdentifier(
                    icon, "drawable", context.getPackageName());
            if (resource != 0) {
                try {
                    return GlyphAnimationAssets.drawableMatrixFrame(context.getDrawable(resource));
                } catch (Exception e) {
                    Log.w(TAG, "Unable to load stock notification icon " + icon, e);
                }
            }
        }
        int[] frame = GlyphMatrixUtils.allocateFrame();
        if (Constants.NOTIFICATION_ICON_MESSAGE.equals(icon)) {
            GlyphMatrixUtils.drawHorizontalLine(frame, 8, 7, 17, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawHorizontalLine(frame, 16, 7, 17, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawVerticalLine(frame, 7, 8, 16, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawVerticalLine(frame, 17, 8, 16, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 10, 12, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 12, 12, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 14, 12, Constants.MAX_BRIGHTNESS_4095);
        } else if (Constants.NOTIFICATION_ICON_DOT.equals(icon)) {
            GlyphMatrixUtils.fillRect(frame, 10, 10, 5, 5, Constants.MAX_BRIGHTNESS_4095);
        } else {
            GlyphMatrixUtils.drawHorizontalLine(frame, 9, 9, 15, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawHorizontalLine(frame, 15, 9, 15, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawVerticalLine(frame, 8, 10, 14, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawVerticalLine(frame, 16, 10, 14, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 7, 12, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 17, 12, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 12, 17, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 10, 18, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 14, 18, Constants.MAX_BRIGHTNESS_4095);
        }
        return frame;
    }
}