/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ImageSpan;

import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.PreferenceGroup;
import androidx.preference.SwitchPreferenceCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.android.settingslib.PrimarySwitchPreference;
import com.android.settingslib.widget.LayoutPreference;
import com.android.settingslib.widget.MainSwitchPreference;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Common helpers shared by the Glyph Matrix preference fragments.
 */
public final class GlyphPreferenceUtils {
    private static final int COLOR_BEZEL_FILL = 0xFF121214;
    private static final int COLOR_BEZEL_STROKE = 0xFF26262B;
    private static final int COLOR_LED_OFF = 0xFF222226;

    private static final ThreadLocal<Paint[]> MATRIX_ICON_PAINTS = ThreadLocal.withInitial(() -> {
        Paint bezelFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        bezelFill.setStyle(Paint.Style.FILL);
        bezelFill.setColor(COLOR_BEZEL_FILL);

        Paint bezelStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        bezelStroke.setStyle(Paint.Style.STROKE);
        bezelStroke.setColor(COLOR_BEZEL_STROKE);

        Paint ledOff = new Paint(Paint.ANTI_ALIAS_FLAG);
        ledOff.setStyle(Paint.Style.FILL);
        ledOff.setColor(COLOR_LED_OFF);

        Paint ledOn = new Paint(Paint.ANTI_ALIAS_FLAG);
        ledOn.setStyle(Paint.Style.FILL);
        ledOn.setColor(Color.WHITE);

        return new Paint[]{bezelFill, bezelStroke, ledOff, ledOn};
    });

    private GlyphPreferenceUtils() {}

    /** Callback invoked after a boolean preference has been persisted. */
    public interface OnSwitchChanged {
        void onChanged(boolean enabled);
    }

    /** A launchable application shown in an app-picker preference screen. */
    public static final class AppEntry {
        public final String packageName;
        public final CharSequence label;
        public final Drawable icon;

        public AppEntry(String packageName, CharSequence label, Drawable icon) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
        }
    }

    public static void configurePreferenceList(RecyclerView list) {
        configurePreferenceList(list, 48, 32);
    }

    public static void configurePreferenceList(RecyclerView list, int cacheSize, int poolSize) {
        if (list == null) return;
        list.setHasFixedSize(true);
        list.setItemAnimator(null);
        list.setItemViewCacheSize(cacheSize);
        if (poolSize > 0) {
            list.getRecycledViewPool().setMaxRecycledViews(0, poolSize);
        }
    }

    /**
     * Finds the matrix preview preference and applies the current matrix state.
     */
    public static GlyphMatrixPreviewView bindPreview(PreferenceFragmentCompat fragment) {
        LayoutPreference previewPref = fragment.findPreference(Constants.PREF_GLYPH_PREVIEW);
        GlyphMatrixPreviewView preview = previewPref == null
                ? null : previewPref.findViewById(R.id.glyph_matrix_preview);
        if (preview == null) return null;

        Context context = fragment.requireContext();
        preview.setMatrixEnabled(Settings.Global.getInt(context.getContentResolver(),
                Constants.GLYPH_MATRIX_ENABLE, 1) == 1);
        preview.setMasterBrightness(Settings.Secure.getInt(context.getContentResolver(),
                Constants.GLYPH_MATRIX_BRIGHTNESS, Constants.MAX_BRIGHTNESS_4095));
        return preview;
    }

    /**
     * Binds a switch preference to SharedPreferences and optionally mirrors the
     * value into a secure setting (used by the calls toggle).
     */
    public static void bindSwitch(PreferenceFragmentCompat fragment, String key,
                                  boolean defaultValue, boolean mirrorToSecureSetting,
                                  OnSwitchChanged onChanged) {
        SwitchPreferenceCompat preference = fragment.findPreference(key);
        if (preference == null) return;

        Context context = fragment.requireContext();
        boolean checked = mirrorToSecureSetting
                ? Settings.Secure.getInt(context.getContentResolver(), key,
                        defaultValue ? 1 : 0) == 1
                : PreferenceManager.getDefaultSharedPreferences(context)
                        .getBoolean(key, defaultValue);
        preference.setChecked(checked);
        preference.setOnPreferenceChangeListener((p, value) -> {
            boolean enabled = (Boolean) value;
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putBoolean(key, enabled).apply();
            if (mirrorToSecureSetting) {
                Settings.Secure.putInt(context.getContentResolver(), key, enabled ? 1 : 0);
            }
            if (onChanged != null) onChanged.onChanged(enabled);
            return true;
        });
    }

    /** Binds a SettingsLib primary switch to the shared preference value. */
    public static void bindPrimarySwitch(PreferenceFragmentCompat fragment, String key,
                                         boolean defaultValue, OnSwitchChanged onChanged) {
        PrimarySwitchPreference preference = fragment.findPreference(key);
        if (preference == null) return;

        Context context = fragment.requireContext();
        preference.setChecked(PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(key, defaultValue));
        preference.setOnPreferenceChangeListener((p, value) -> {
            boolean enabled = (Boolean) value;
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putBoolean(key, enabled).apply();
            if (onChanged != null) onChanged.onChanged(enabled);
            return true;
        });
    }

    public static void setPreferencesAfterEnabled(PreferenceFragmentCompat fragment,
                                                  String key, boolean enabled) {
        Preference target = fragment.findPreference(key);
        if (target != null) {
            updatePreferencesAfter(fragment.getPreferenceScreen(), target, enabled);
        }
    }

    private static void updatePreferencesAfter(PreferenceGroup group, Preference target,
                                               boolean enabled) {
        if (group == null) return;
        updatePreferencesAfter(group, target, enabled, new boolean[]{false});
    }

    private static void updatePreferencesAfter(PreferenceGroup group, Preference target,
                                               boolean enabled, boolean[] afterTarget) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference child = group.getPreference(i);
            if (child == target) {
                afterTarget[0] = true;
            } else if (afterTarget[0]) {
                setPreferenceTreeEnabled(child, enabled);
            } else if (child instanceof PreferenceGroup) {
                updatePreferencesAfter((PreferenceGroup) child, target, enabled, afterTarget);
            }
        }
    }

    private static void setPreferenceTreeEnabled(Preference preference, boolean enabled) {
        preference.setEnabled(enabled);
        if (preference instanceof PreferenceGroup) {
            PreferenceGroup group = (PreferenceGroup) preference;
            for (int i = 0; i < group.getPreferenceCount(); i++) {
                setPreferenceTreeEnabled(group.getPreference(i), enabled);
            }
        }
    }

    /** Binds a detail-screen main switch bar to the shared preference value. */
    public static void bindMainSwitch(PreferenceFragmentCompat fragment, String key,
                                      boolean defaultValue, OnSwitchChanged onChanged) {
        MainSwitchPreference preference = fragment.findPreference(key);
        if (preference == null) return;

        Context context = fragment.requireContext();
        preference.setChecked(PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(key, defaultValue));
        updatePreferencesAfter(fragment.getPreferenceScreen(), preference, preference.isChecked());
        preference.setOnPreferenceChangeListener((p, value) -> {
            boolean enabled = (Boolean) value;
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putBoolean(key, enabled).apply();
            updatePreferencesAfter(fragment.getPreferenceScreen(), preference, enabled);
            if (onChanged != null) onChanged.onChanged(enabled);
            return true;
        });
    }

    /**
     * Loads launchable third-party apps, sorted case-insensitively by label.
     */
    public static List<AppEntry> loadLaunchableApps(Context context) {
        PackageManager pm = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String, ResolveInfo> byPackage = new TreeMap<>();
        for (ResolveInfo info : pm.queryIntentActivities(launcher, 0)) {
            if (info.activityInfo == null) continue;
            String packageName = info.activityInfo.packageName;
            if (context.getPackageName().equals(packageName)) continue;
            byPackage.putIfAbsent(packageName, info);
        }

        List<AppEntry> items = new ArrayList<>(byPackage.size());
        int iconSize = Math.max(48,
                Math.round(40f * context.getResources().getDisplayMetrics().density));
        for (Map.Entry<String, ResolveInfo> entry : byPackage.entrySet()) {
            String packageName = entry.getKey();
            ResolveInfo info = entry.getValue();
            CharSequence label = info.loadLabel(pm);
            Drawable icon;
            try {
                icon = rasterizeAppIcon(context, info.loadIcon(pm), iconSize);
            } catch (Exception ignored) {
                icon = context.getDrawable(android.R.drawable.sym_def_app_icon);
            }
            items.add(new AppEntry(packageName, label == null ? packageName : label, icon));
        }
        items.sort((first, second) -> String.CASE_INSENSITIVE_ORDER.compare(
                first.label.toString(), second.label.toString()));
        return items;
    }

    /**
     * Resolves the display name of a content URI, with a fallback label.
     */
    public static String queryDisplayName(Context context, Uri uri, String fallback) {
        String name = null;
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) name = cursor.getString(column);
            }
        } catch (Exception ignored) { }
        if (name == null || name.trim().isEmpty()) name = uri.getLastPathSegment();
        if (name == null || name.trim().isEmpty()) name = fallback;
        return new File(name).getName();
    }

    /**
     * Renders a 625-cell Glyph Matrix frame into a circular LED preview icon drawable.
     */
    public static Drawable renderMatrixIconDrawable(Context context, int[] frame, int sizePx) {
        int size = Math.max(48, sizePx);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        Paint[] paints = MATRIX_ICON_PAINTS.get();
        Paint bezelFill = paints[0];
        Paint bezelStroke = paints[1];
        Paint ledOff = paints[2];
        Paint ledOn = paints[3];
        bezelStroke.setStrokeWidth(Math.max(1.5f, size * 0.02f));

        float center = size / 2f;
        float radius = center - bezelStroke.getStrokeWidth();
        canvas.drawCircle(center, center, radius, bezelFill);
        canvas.drawCircle(center, center, radius, bezelStroke);

        float gridArea = radius * 1.82f;
        float cellSize = gridArea / Constants.MATRIX_GRID_SIZE;
        float ledRadius = cellSize * 0.38f;
        float start = center - (gridArea / 2f) + (cellSize / 2f);

        for (int r = 0; r < Constants.MATRIX_GRID_SIZE; r++) {
            int offset = Constants.ROW_OFFSETS[r];
            int count = Constants.MATRIX_GRID_SIZE - 2 * offset;
            int rowBase = r * Constants.MATRIX_GRID_SIZE;
            float cy = start + r * cellSize;
            for (int c = 0; c < count; c++) {
                int col = offset + c;
                float cx = start + col * cellSize;
                int val = (frame != null && frame.length >= Constants.CELLS)
                        ? frame[rowBase + col] : 0;
                if (val > 0) {
                    int alpha = Math.min(255, Math.max(48,
                            Math.round(val * 255f / Constants.MAX_BRIGHTNESS_4095)));
                    ledOn.setAlpha(alpha);
                    canvas.drawCircle(cx, cy, ledRadius, ledOn);
                } else {
                    canvas.drawCircle(cx, cy, ledRadius, ledOff);
                }
            }
        }
        return new BitmapDrawable(context.getResources(), bitmap);
    }

    /**
     * Prepends an inline icon sized to {@code sizePx} at the start of {@code text}.
     */
    public static CharSequence prependInlineIcon(Context context, CharSequence text,
                                                  Drawable rawIcon, int sizePx) {
        if (rawIcon == null || sizePx <= 0) return text;
        Drawable icon = rawIcon.getConstantState() != null
                ? rawIcon.getConstantState().newDrawable(context.getResources()).mutate()
                : rawIcon.mutate();
        icon.setBounds(0, 0, sizePx, sizePx);
        SpannableStringBuilder ssb = new SpannableStringBuilder("\uFFFC ");
        ssb.setSpan(new ImageSpan(icon, ImageSpan.ALIGN_CENTER), 0, 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (text != null) {
            ssb.append(text);
        }
        return ssb;
    }

    public static Drawable rasterizeAppIcon(Context context, Drawable rawIcon, int sizePx) {
        if (rawIcon == null) return null;
        if (rawIcon instanceof BitmapDrawable) {
            Bitmap src = ((BitmapDrawable) rawIcon).getBitmap();
            if (src != null && src.getWidth() <= sizePx * 2 && src.getHeight() <= sizePx * 2) {
                return rawIcon;
            }
        }
        Drawable copy = rawIcon.getConstantState() != null
                ? rawIcon.getConstantState().newDrawable(context.getResources()).mutate()
                : rawIcon.mutate();
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        copy.setBounds(0, 0, sizePx, sizePx);
        copy.draw(canvas);
        return new BitmapDrawable(context.getResources(), bitmap);
    }
}
