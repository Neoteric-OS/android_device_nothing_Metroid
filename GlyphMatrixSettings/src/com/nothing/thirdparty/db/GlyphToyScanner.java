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
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.provider.Settings;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.model.GlyphToyInfo;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Discovers installed Glyph Toys via {@link PackageManager}, resolves their
 * metadata, icons, ordering, and active/selected states for Settings UI.
 */
public final class GlyphToyScanner {
    private GlyphToyScanner() {}

    public static List<GlyphToyInfo> scanInstalledToys(Context context,
            GlyphToyDatabaseHelper dbHelper) {
        List<GlyphToyInfo> scannedToys = new ArrayList<>();
        dbHelper.syncInstalledToys();

        PackageManager pm = context.getPackageManager();
        Intent intent = new Intent(Constants.ACTION_GLYPH_TOY);
        List<ResolveInfo> resolveInfos = pm.queryIntentServices(intent, PackageManager.GET_META_DATA);
        String selectedStr = Settings.Secure.getString(context.getContentResolver(),
                Constants.GLYPH_SELECTED_TOY);
        int toyIconSize = Math.max(96,
                Math.round(70f * context.getResources().getDisplayMetrics().density));

        for (ResolveInfo ri : resolveInfos) {
            ServiceInfo si = ri.serviceInfo;
            if (si == null) continue;

            ComponentName component = new ComponentName(si.packageName, si.name);
            String title = ri.loadLabel(pm).toString();
            Drawable icon = ri.loadIcon(pm);
            Drawable previewDrawable = null;
            String summary = "";
            boolean longpress = false;
            boolean aodSupport = false;

            if (si.metaData != null) {
                int nameRes = si.metaData.getInt(Constants.META_TOY_NAME, 0);
                int imageRes = si.metaData.getInt(Constants.META_TOY_IMAGE, 0);
                int summaryRes = si.metaData.getInt(Constants.META_TOY_SUMMARY, 0);
                longpress = si.metaData.getInt(Constants.META_TOY_LONGPRESS, 0) == 1;
                aodSupport = si.metaData.getInt(Constants.META_TOY_AOD_SUPPORT, 0) == 1;

                try {
                    Resources res = pm.getResourcesForApplication(si.packageName);
                    if (nameRes != 0) title = res.getString(nameRes);
                    if (imageRes != 0) {
                        icon = res.getDrawable(imageRes, null);
                        previewDrawable = loadToyPreviewDrawable(res, imageRes);
                    }
                    if (summaryRes != 0) summary = res.getString(summaryRes);
                } catch (Exception ignored) {
                }
            }

            GlyphToyInfo toy = new GlyphToyInfo(component, title,
                    GlyphPreferenceUtils.rasterizeAppIcon(context, icon, toyIconSize),
                    previewDrawable, summary, longpress, aodSupport);
            toy.setActive(dbHelper.isToyActive(si.packageName, si.name));
            toy.setSelected(component.flattenToString().equals(selectedStr));
            scannedToys.add(toy);
        }

        Map<String, Integer> orderMap = dbHelper.getToyOrderMap();
        scannedToys.sort((first, second) -> Integer.compare(
                orderMap.getOrDefault(first.getComponent().flattenToString(), Integer.MAX_VALUE),
                orderMap.getOrDefault(second.getComponent().flattenToString(), Integer.MAX_VALUE)));

        boolean hasActive = false;
        for (GlyphToyInfo toy : scannedToys) {
            if (toy.isActive()) {
                hasActive = true;
                break;
            }
        }

        if (!hasActive) {
            selectedStr = "";
            Settings.Secure.putString(context.getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY, "");
        } else if (selectedStr == null || selectedStr.isEmpty()) {
            GlyphService service = GlyphService.getInstance();
            if (service != null && service.getTouchButtonManager() != null) {
                ComponentName bound = service.getTouchButtonManager().getCurrentBoundComponent();
                if (bound != null) selectedStr = bound.flattenToString();
            }
            if (selectedStr == null || selectedStr.isEmpty()) {
                for (GlyphToyInfo toy : scannedToys) {
                    if (toy.isActive()) {
                        selectedStr = toy.getComponent().flattenToString();
                        break;
                    }
                }
            }
            if (selectedStr != null && !selectedStr.isEmpty()) {
                Settings.Secure.putString(context.getContentResolver(),
                        Constants.GLYPH_SELECTED_TOY, selectedStr);
            }
        }

        for (GlyphToyInfo toy : scannedToys) {
            toy.setSelected(toy.getComponent().flattenToString().equals(selectedStr));
        }
        return scannedToys;
    }

    private static Drawable loadToyPreviewDrawable(Resources resources, int imageRes) {
        try {
            return resources.getDrawable(imageRes, null).mutate();
        } catch (Exception ignored) {
            return null;
        }
    }
}
