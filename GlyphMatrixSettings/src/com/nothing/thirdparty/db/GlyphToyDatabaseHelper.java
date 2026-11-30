/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty.db;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Base64;

import com.nothing.thirdparty.providers.GlyphToyProvider;
import com.nothing.thirdparty.constants.Constants;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Glyph toy metadata is discovered from installed services; user state lives in Settings.Secure. */
public class GlyphToyDatabaseHelper {
    private static final String TAG = "GlyphToySettings";
    private static final String ORDER_SEPARATOR = "|";

    public static final String TABLE_GLYPH_TOY = Constants.TABLE_GLYPH_TOY;
    public static final String COL_ID = "_id";
    public static final String COL_TOY_ORDER = "toy_order";
    public static final String COL_PACKAGE_NAME = "package_name";
    public static final String COL_SERVICE_NAME = "service_name";
    public static final String COL_PREVIEW_RES_ID = "preview_res_id";
    public static final String COL_TOY_NAME_RES_ID = "toy_name_res_id";
    public static final String COL_IS_ACTIVE = "is_active";
    public static final String COL_SUMMARY = "summary";
    public static final String COL_INTRODUCTION = "introduction";
    public static final String COL_IS_AOD = "is_aod";
    public static final String COL_IS_AOD_ACTIVE = "is_aod_active";
    public static final String COL_HAS_LONGPRESS = "has_longpress";
    public static final String[] COLUMNS = {
            COL_ID, COL_TOY_ORDER, COL_PACKAGE_NAME, COL_SERVICE_NAME, COL_PREVIEW_RES_ID,
            COL_TOY_NAME_RES_ID, COL_IS_ACTIVE, COL_SUMMARY, COL_INTRODUCTION, COL_IS_AOD,
            COL_IS_AOD_ACTIVE, COL_HAS_LONGPRESS
    };

    private static GlyphToyDatabaseHelper sInstance;
    private final Context mContext;

    public static synchronized GlyphToyDatabaseHelper getInstance(Context context) {
        if (sInstance == null) sInstance = new GlyphToyDatabaseHelper(context.getApplicationContext());
        return sInstance;
    }

    public GlyphToyDatabaseHelper(Context context) {
        mContext = context.getApplicationContext();
    }

    public synchronized Cursor getToysCursor(boolean activeOnly) {
        List<ToyRecord> toys = getInstalledToys();
        MatrixCursor cursor = new MatrixCursor(COLUMNS);
        int id = 1;
        int order = 0;
        for (ToyRecord toy : toys) {
            if (activeOnly && !isToyActive(toy.packageName, toy.serviceName)) continue;
            cursor.addRow(toy.toRow(id++, order++));
        }
        return cursor;
    }

    public synchronized Cursor getToyCursor(String packageName, String serviceName) {
        MatrixCursor cursor = new MatrixCursor(COLUMNS);
        for (ToyRecord toy : getInstalledToys()) {
            if (toy.packageName.equals(packageName) && toy.serviceName.equals(serviceName)) {
                cursor.addRow(toy.toRow(1, 0));
                break;
            }
        }
        return cursor;
    }

    public synchronized Cursor getActiveAodToyCursor() {
        MatrixCursor cursor = new MatrixCursor(COLUMNS);
        ComponentName component = getActiveAodToyComponent();
        if (component == null) return cursor;
        try (Cursor toy = getToyCursor(component.getPackageName(), component.getClassName())) {
            if (toy.moveToFirst()) {
                Object[] row = new Object[COLUMNS.length];
                for (int i = 0; i < COLUMNS.length; i++) row[i] = toy.getString(i);
                row[10] = 1;
                cursor.addRow(row);
            }
        }
        return cursor;
    }

    public synchronized void setToySelected(String packageName, String serviceName) {
        if (packageName != null && serviceName != null) {
            Settings.Secure.putString(mContext.getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY,
                    new ComponentName(packageName, serviceName).flattenToString());
        }
        notifyChanged(GlyphToyProvider.CONTENT_URI_TOY);
    }

    public synchronized void setToyActive(String packageName, String serviceName, boolean active) {
        Settings.Secure.putInt(mContext.getContentResolver(), activeSettingName(packageName, serviceName),
                active ? 1 : 0);
        if (!active) {
            ComponentName aod = getActiveAodToyComponent();
            if (aod != null && aod.getPackageName().equals(packageName) && aod.getClassName().equals(serviceName)) {
                setAodToyActive(packageName, serviceName, false);
            }
        }
        notifyChanged(GlyphToyProvider.CONTENT_URI_TOY);
    }

    public synchronized boolean isToyActive(String packageName, String serviceName) {
        String value = Settings.Secure.getString(mContext.getContentResolver(),
                activeSettingName(packageName, serviceName));
        if (value != null) return "1".equals(value) || Boolean.parseBoolean(value);
        return mContext.getPackageName().equals(packageName);
    }

    public synchronized boolean isToySelected(String packageName, String serviceName) {
        String selected = Settings.Secure.getString(mContext.getContentResolver(),
                Constants.GLYPH_SELECTED_TOY);
        return new ComponentName(packageName, serviceName).flattenToString().equals(selected);
    }

    public synchronized void setToyActive(String packageName, boolean active) {
        for (ToyRecord toy : getInstalledToys()) {
            if (toy.packageName.equals(packageName)) {
                Settings.Secure.putInt(mContext.getContentResolver(),
                        activeSettingName(toy.packageName, toy.serviceName), active ? 1 : 0);
            }
        }
        notifyChanged(GlyphToyProvider.CONTENT_URI_TOY);
    }

    public synchronized void setAodToyActive(String packageName, String serviceName, boolean active) {
        String value = active && packageName != null && serviceName != null
                ? new ComponentName(packageName, serviceName).flattenToString() : "";
        Settings.Secure.putString(mContext.getContentResolver(), Constants.TOY_AOD_COMPONENT, value);
        notifyChanged(GlyphToyProvider.CONTENT_URI_ACTIVE_AOD);
    }

    public synchronized String getActiveAodToyPackage() {
        ComponentName component = getActiveAodToyComponent();
        return component == null ? null : component.getPackageName();
    }

    public synchronized ComponentName getActiveAodToyComponent() {
        String value = Settings.Secure.getString(mContext.getContentResolver(), Constants.TOY_AOD_COMPONENT);
        ComponentName component = value == null ? null : ComponentName.unflattenFromString(value);
        if (component == null) return null;
        try (Cursor cursor = getToyCursor(component.getPackageName(), component.getClassName())) {
            return cursor.moveToFirst() ? component : null;
        }
    }

    public synchronized boolean isToyActive(String packageName) {
        if (packageName == null) return true;
        boolean found = false;
        for (ToyRecord toy : getInstalledToys()) {
            if (!toy.packageName.equals(packageName)) continue;
            found = true;
            if (isToyActive(toy.packageName, toy.serviceName)) return true;
        }
        // Apps that expose a glyph service without appearing in our toy catalog stay allowed.
        return !found;
    }

    public synchronized void syncInstalledToys() {
        List<ToyRecord> installed = discoverToys();
        Set<String> installedComponents = new HashSet<>();
        for (ToyRecord toy : installed) installedComponents.add(toy.component().flattenToString());

        List<String> order = new ArrayList<>();
        String current = Settings.Secure.getString(mContext.getContentResolver(), Constants.TOY_COMPONENT_ORDER);
        if (current != null && !current.isEmpty()) {
            Collections.addAll(order, current.split("\\|", -1));
        }
        order.removeIf(component -> !installedComponents.contains(component));
        for (ToyRecord toy : installed) {
            String component = toy.component().flattenToString();
            if (!order.contains(component)) order.add(component);
            String active = Settings.Secure.getString(mContext.getContentResolver(),
                    activeSettingName(toy.packageName, toy.serviceName));
            if (active == null && mContext.getPackageName().equals(toy.packageName)) {
                Settings.Secure.putInt(mContext.getContentResolver(),
                        activeSettingName(toy.packageName, toy.serviceName), 1);
            }
        }
        String updatedOrder = TextUtilsJoiner.join(ORDER_SEPARATOR, order);
        if (!updatedOrder.equals(current)) Settings.Secure.putString(
                mContext.getContentResolver(), Constants.TOY_COMPONENT_ORDER, updatedOrder);

        String selected = Settings.Secure.getString(mContext.getContentResolver(),
                Constants.GLYPH_SELECTED_TOY);
        if (selected != null && !installedComponents.contains(selected)) {
            Settings.Secure.putString(mContext.getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY, "");
        }
        String aod = Settings.Secure.getString(mContext.getContentResolver(), Constants.TOY_AOD_COMPONENT);
        if (aod != null && !aod.isEmpty() && !installedComponents.contains(aod)) {
            Settings.Secure.putString(mContext.getContentResolver(), Constants.TOY_AOD_COMPONENT, "");
        }
        notifyChanged(GlyphToyProvider.CONTENT_URI_TOY);
    }

    public synchronized Map<String, Integer> getToyOrderMap() {
        Map<String, Integer> order = new HashMap<>();
        String setting = Settings.Secure.getString(
                mContext.getContentResolver(), Constants.TOY_COMPONENT_ORDER);
        if (setting != null && !setting.isEmpty()) {
            String[] components = setting.split("\\|", -1);
            for (int i = 0; i < components.length; i++) {
                if (!components[i].isEmpty()) {
                    order.put(components[i], i);
                }
            }
        }
        return order;
    }

    public synchronized void setToyOrder(List<ComponentName> orderedComponents) {
        if (orderedComponents == null) return;
        List<String> order = new ArrayList<>(orderedComponents.size());
        Set<String> seen = new HashSet<>();
        for (ComponentName component : orderedComponents) {
            if (component == null) continue;
            String flattened = component.flattenToString();
            if (seen.add(flattened)) {
                order.add(flattened);
            }
        }
        // Keep any existing components not present in the provided list at the end.
        String current = Settings.Secure.getString(
                mContext.getContentResolver(), Constants.TOY_COMPONENT_ORDER);
        if (current != null && !current.isEmpty()) {
            for (String existing : current.split("\\|", -1)) {
                if (!existing.isEmpty() && seen.add(existing)) {
                    order.add(existing);
                }
            }
        }
        String updatedOrder = TextUtilsJoiner.join(ORDER_SEPARATOR, order);
        if (!updatedOrder.equals(current)) {
            Settings.Secure.putString(mContext.getContentResolver(),
                    Constants.TOY_COMPONENT_ORDER, updatedOrder);
            notifyChanged(GlyphToyProvider.CONTENT_URI_TOY);
        }
    }

    private List<ToyRecord> getInstalledToys() {
        List<ToyRecord> toys = discoverToys();
        Map<String, Integer> order = getToyOrderMap();
        toys.sort((first, second) -> Integer.compare(
                order.getOrDefault(first.component().flattenToString(), Integer.MAX_VALUE),
                order.getOrDefault(second.component().flattenToString(), Integer.MAX_VALUE)));
        return toys;
    }

    private List<ToyRecord> discoverToys() {
        List<ToyRecord> toys = new ArrayList<>();
        PackageManager pm = mContext.getPackageManager();
        Intent intent = new Intent(Constants.ACTION_GLYPH_TOY);
        for (ResolveInfo resolveInfo : pm.queryIntentServices(intent, PackageManager.GET_META_DATA)) {
            ServiceInfo service = resolveInfo.serviceInfo;
            if (service == null) continue;
            Bundle metadata = service.metaData;
            ToyRecord toy = new ToyRecord();
            toy.packageName = service.packageName;
            toy.serviceName = service.name;
            if (metadata != null) {
                toy.previewResId = metadata.getInt(Constants.META_TOY_IMAGE, 0);
                toy.nameResId = metadata.getInt(Constants.META_TOY_NAME, 0);
                toy.summaryResId = metadata.getInt(Constants.META_TOY_SUMMARY, 0);
                toy.introduction = metadata.getString(Constants.META_TOY_INTRODUCTION, "");
                toy.longpress = metadata.getInt(Constants.META_TOY_LONGPRESS, 0);
                toy.aod = metadata.getInt(Constants.META_TOY_AOD_SUPPORT, 0);
            }
            toys.add(toy);
        }
        return toys;
    }

    private String activeSettingName(String packageName, String serviceName) {
        String flattened = new ComponentName(packageName, serviceName).flattenToString();
        String encoded = Base64.encodeToString(flattened.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        return Constants.TOY_ACTIVE_PREFIX + encoded;
    }

    private void notifyChanged(Uri uri) {
        try {
            mContext.getContentResolver().notifyChange(uri, null);
            mContext.getContentResolver().notifyChange(GlyphToyProvider.CONTENT_URI_TOY, null);
            mContext.getContentResolver().notifyChange(GlyphToyProvider.CONTENT_URI_ROOT, null);
        } catch (Exception ignored) { }
    }

    private final class ToyRecord {
        String packageName;
        String serviceName;
        int previewResId;
        int nameResId;
        int summaryResId;
        String introduction = "";
        int longpress;
        int aod;

        ComponentName component() { return new ComponentName(packageName, serviceName); }

        Object[] toRow(int id, int order) {
            ComponentName component = component();
            String aodComponent = Settings.Secure.getString(
                    mContext.getContentResolver(), Constants.TOY_AOD_COMPONENT);
            return new Object[]{id, order, packageName, serviceName, previewResId, nameResId,
                    isToyActive(packageName, serviceName) ? 1 : 0, summaryResId,
                    introduction, aod, component.flattenToString().equals(aodComponent) ? 1 : 0,
                    longpress};
        }
    }

    private static final class TextUtilsJoiner {
        static String join(String separator, List<String> values) {
            StringBuilder result = new StringBuilder();
            for (String value : values) {
                if (result.length() > 0) result.append(separator);
                result.append(value);
            }
            return result.toString();
        }
    }
}
