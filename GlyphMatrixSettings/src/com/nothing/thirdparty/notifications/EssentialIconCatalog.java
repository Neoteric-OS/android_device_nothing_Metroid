/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.notifications;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.assets.EssentialNotificationIcons;
import com.nothing.thirdparty.assets.IconResourceLoader;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.ColorUtils;
import com.nothing.thirdparty.render.GlyphMatrixUtils;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Shared catalog, matrix-frame builder, and custom-image importer for
 * Essential Notification icons used across the Essential Notification fragments.
 */
public final class EssentialIconCatalog {
    public static final int REQUEST_CUSTOM_NOTIFICATION_ICON = 4202;

    public static final class IconChoices {
        public final CharSequence[] entries;
        public final CharSequence[] values;

        public IconChoices(CharSequence[] entries, CharSequence[] values) {
            this.entries = entries;
            this.values = values;
        }

        public int findValueIndex(@Nullable String value) {
            if (value == null) return -1;
            for (int i = 0; i < values.length; i++) {
                if (value.contentEquals(values[i])) return i;
            }
            return -1;
        }

        public CharSequence labelFor(Context context, @Nullable String value) {
            int index = findValueIndex(value);
            if (index >= 0 && index < entries.length) {
                return entries[index];
            }
            return context.getString(R.string.glyph_essential_notification_icon_title);
        }
    }

    private EssentialIconCatalog() {}

    public static IconChoices loadChoices(Context context) {
        IconResourceLoader iconLoader = IconResourceLoader.getInstance(context);
        iconLoader.initialize();

        Resources res = context.getResources();
        CharSequence[] baseLabels = res.getTextArray(R.array.glyph_notification_icon_entries);
        CharSequence[] baseValues = res.getTextArray(R.array.glyph_notification_icon_values);
        int baseCount = Math.min(baseLabels.length, baseValues.length);

        List<String> iconResourceNames = iconLoader.getNotificationIconResourceNames();
        List<String> iconDisplayNames = iconLoader.getNotificationIconDisplayNames();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        List<EssentialNotificationIcons.Icon> customIcons =
                EssentialNotificationIcons.list(context, prefs);

        int total = baseCount + iconResourceNames.size() + customIcons.size();
        List<CharSequence> labels = new ArrayList<>(total);
        List<CharSequence> values = new ArrayList<>(total);
        for (int i = 0; i < baseCount; i++) {
            labels.add(baseLabels[i]);
            values.add(baseValues[i]);
        }
        for (int i = 0; i < iconResourceNames.size(); i++) {
            labels.add(iconDisplayNames.get(i));
            values.add(iconResourceNames.get(i));
        }
        for (EssentialNotificationIcons.Icon icon : customIcons) {
            labels.add(icon.name);
            values.add(icon.value);
        }
        return new IconChoices(
                labels.toArray(new CharSequence[0]),
                values.toArray(new CharSequence[0]));
    }

    public static void bindImportPreference(Fragment fragment, @Nullable Preference preference) {
        if (preference == null) return;
        Context context = fragment.requireContext();
        int count = EssentialNotificationIcons.list(context,
                PreferenceManager.getDefaultSharedPreferences(context)).size();
        preference.setSummary(count == 0
                ? fragment.getString(R.string.glyph_essential_notification_import_icon_summary)
                : fragment.getString(R.string.glyph_essential_notification_import_icon_count, count));
        preference.setOnPreferenceClickListener(clicked -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("image/*");
            fragment.startActivityForResult(pick, REQUEST_CUSTOM_NOTIFICATION_ICON);
            return true;
        });
    }

    public static Drawable getAndroidAppIcon(Context context) {
        try {
            return context.getPackageManager().getApplicationIcon("android");
        } catch (Exception ignored) {
            return Resources.getSystem().getDrawable(
                    android.R.drawable.sym_def_app_icon, null);
        }
    }

    public static Drawable buildIconDrawable(Context context, String icon,
                                             @Nullable String packageName, int sizePx) {
        int[] frame = buildIconFrame(context, icon, packageName);
        return GlyphPreferenceUtils.renderMatrixIconDrawable(context, frame, sizePx);
    }

    public static int[] buildIconFrame(Context context, String icon,
                                       @Nullable String packageName) {
        String value = icon == null ? Constants.DEFAULT_NOTIFICATION_ICON : icon;
        if (Constants.DEFAULT_NOTIFICATION_ICON.equals(value)) {
            int[] frame = GlyphMatrixUtils.allocateFrame();
            drawSelectedAppIcon(context, frame, packageName);
            return frame;
        }
        return EssentialNotificationIcons.buildFallbackOrStockFrame(context, value);
    }

    public static String importCustomIcon(Context context, Uri uri) throws Exception {
        return importCustomIcon(context, uri, null);
    }

    public static String importCustomIcon(Context context, Uri uri, String desiredName) throws Exception {
        File directory = EssentialNotificationIcons.directory(context);
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Unable to create icon storage");
        }
        String name = desiredName != null
                ? desiredName
                : GlyphPreferenceUtils.queryDisplayName(context, uri, "Custom icon");
        // Check for existing icon with same display name
        File existing = findExistingByName(context, directory, name);
        if (existing != null) {
            // Replace existing file
            long copied = 0;
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 FileOutputStream destination = new FileOutputStream(existing)) {
                if (input == null) throw new IllegalArgumentException("Empty image");
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    copied += count;
                    if (copied > 8L * 1024 * 1024) {
                        throw new IllegalArgumentException("Image is too large");
                    }
                    destination.write(buffer, 0, count);
                }
            } catch (Exception e) {
                throw e;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(existing.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                    || bounds.outWidth > 2048 || bounds.outHeight > 2048) {
                throw new IllegalArgumentException("Unsupported image dimensions");
            }
            String id = existing.getName().substring(0, existing.getName().length() - 4);
            String value = EssentialNotificationIcons.VALUE_PREFIX + id;
            if (EssentialNotificationIcons.loadFrame(context, value) == null) {
                throw new IllegalArgumentException("Unable to decode image");
            }
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putString(EssentialNotificationIcons.namePreferenceKey(value), name).apply();
            return value;
        }
        // Create new file
        String id = UUID.randomUUID().toString();
        File output = new File(directory, id + ".png");
        long copied = 0;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             FileOutputStream destination = new FileOutputStream(output)) {
            if (input == null) throw new IllegalArgumentException("Empty image");
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                copied += count;
                if (copied > 8L * 1024 * 1024) {
                    throw new IllegalArgumentException("Image is too large");
                }
                destination.write(buffer, 0, count);
            }
        } catch (Exception e) {
            output.delete();
            throw e;
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(output.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                || bounds.outWidth > 2048 || bounds.outHeight > 2048) {
            output.delete();
            throw new IllegalArgumentException("Unsupported image dimensions");
        }
        String value = EssentialNotificationIcons.VALUE_PREFIX + id;
        if (EssentialNotificationIcons.loadFrame(context, value) == null) {
            output.delete();
            throw new IllegalArgumentException("Unable to decode image");
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(EssentialNotificationIcons.namePreferenceKey(value), name).apply();
        return value;
    }

    /** Finds an existing custom icon file with the given display name. */
    private static File findExistingByName(Context context, File directory, String name) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        File[] files = directory.listFiles((dir, n) -> n.endsWith(".png"));
        if (files != null) {
            for (File file : files) {
                String id = file.getName().substring(0, file.getName().length() - 4);
                String value = EssentialNotificationIcons.VALUE_PREFIX + id;
                String storedName = prefs.getString(EssentialNotificationIcons.namePreferenceKey(value), null);
                if (name.equals(storedName)) {
                    return file;
                }
            }
        }
        return null;
    }

    private static void drawSelectedAppIcon(Context context, int[] frame,
                                            @Nullable String packageName) {
        try {
            if (packageName != null) {
                Drawable appDrawable = context.getPackageManager().getApplicationIcon(packageName);
                int[] rendered = ColorUtils.drawableToMatrixFrame(appDrawable);
                if (ColorUtils.getMaxValue(rendered) > 0) {
                    System.arraycopy(rendered, 0, frame, 0, Math.min(frame.length, rendered.length));
                    return;
                }
            }
            Drawable drawable = getAndroidAppIcon(context);
            Bitmap bitmap = Bitmap.createBitmap(25, 25, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(bitmap);
                drawable.setBounds(4, 4, 21, 21);
                drawable.draw(canvas);
                for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
                    for (int x = 0; x < Constants.MATRIX_GRID_SIZE; x++) {
                        int color = bitmap.getPixel(x, y);
                        int alpha = (color >>> 24) & 0xff;
                        int gray = (((color >>> 16) & 0xff) + ((color >>> 8) & 0xff)
                                + (color & 0xff)) / 3;
                        if (alpha > 24 && gray > 32) {
                            frame[y * Constants.MATRIX_GRID_SIZE + x] =
                                    gray * alpha * Constants.MAX_BRIGHTNESS_4095 / (255 * 255);
                        }
                    }
                }
            } finally {
                bitmap.recycle();
            }
        } catch (Exception ignored) {
            GlyphMatrixUtils.setPixel(frame, 12, 12, Constants.MAX_BRIGHTNESS_4095);
        }
    }
}
