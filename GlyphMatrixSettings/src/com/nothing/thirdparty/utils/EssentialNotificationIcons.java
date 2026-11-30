/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.nothing.thirdparty.constants.Constants;

/** Storage and matrix conversion for user-imported essential notification icons. */
public final class EssentialNotificationIcons {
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
        if (id.isEmpty() || !id.matches("[a-fA-F0-9-]+")) return null;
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
        icons.sort(Comparator.comparing(icon -> icon.name.toLowerCase(java.util.Locale.ROOT)));
        return icons;
    }

    public static String namePreferenceKey(String value) {
        if (value == null || !value.startsWith(Constants.PREFIX_CUSTOM_ICON)) return null;
        return Constants.PREFIX_CUSTOM_ICON_NAME + value.substring(Constants.PREFIX_CUSTOM_ICON.length());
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
}