/*
 * Copyright (C) 2024-2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.essentialkey

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.ServiceManager
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.content.ContextCompat
import com.android.internal.infra.AndroidFuture
import com.android.internal.statusbar.IStatusBarService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object QsTileHelper {
    const val CUSTOM_PREFIX = "custom("
    private const val SYSTEMUI_PACKAGE = "com.android.systemui"
    private const val KEY_SPECS = "specs"
    private const val KEY_LABELS = "labels"
    private const val KEY_ICON_RES_IDS = "icon_res_ids"
    private const val QUERY_TIMEOUT_SECONDS = 3L

    private val cachedSystemLabels = ConcurrentHashMap<String, String>()

    data class SystemTileInfo(
        val spec: String,
        val label: String,
        val iconResId: Int
    )

    data class CustomTileInfo(
        val spec: String,
        val componentName: ComponentName,
        val label: String,
        val appLabel: String,
        val icon: Drawable?,
        val isMonochromeIcon: Boolean
    )

    fun toCustomSpec(component: ComponentName): String {
        return "$CUSTOM_PREFIX${component.flattenToShortString()})"
    }

    fun isCustomSpec(spec: String?): Boolean {
        return spec != null && spec.startsWith(CUSTOM_PREFIX) && spec.endsWith(")")
    }

    fun extractComponentName(spec: String?): ComponentName? {
        if (!isCustomSpec(spec)) return null
        val inner = spec!!.substring(CUSTOM_PREFIX.length, spec.length - 1)
        return ComponentName.unflattenFromString(inner)
    }

    fun getSystemUiResources(context: Context): Resources? {
        return try {
            context.packageManager.getResourcesForApplication(SYSTEMUI_PACKAGE)
        } catch (_: Exception) {
            null
        }
    }

    fun loadSystemTileIcon(
        context: Context,
        iconResId: Int,
        sysUiRes: Resources? = getSystemUiResources(context)
    ): Drawable? {
        if (iconResId != 0 && sysUiRes != null) {
            try {
                return sysUiRes.getDrawable(iconResId, null)
            } catch (_: Exception) {}
        }
        return loadFallbackTileIcon(context, sysUiRes)
    }

    fun loadFallbackTileIcon(
        context: Context,
        sysUiRes: Resources? = getSystemUiResources(context)
    ): Drawable? {
        if (sysUiRes != null) {
            val resId = sysUiRes.getIdentifier(
                "ic_qs_category_utilities",
                "drawable",
                SYSTEMUI_PACKAGE
            )
            if (resId != 0) {
                try {
                    return sysUiRes.getDrawable(resId, null)
                } catch (_: Exception) {}
            }
        }
        return ContextCompat.getDrawable(context, R.drawable.ic_essential_key)
    }

    fun querySystemTiles(): List<SystemTileInfo> {
        return try {
            val statusBarService = IStatusBarService.Stub.asInterface(
                ServiceManager.getService(Context.STATUS_BAR_SERVICE)
            ) ?: return emptyList()

            val future = AndroidFuture<Bundle>()
            statusBarService.getAvailableQsTiles(future)
            val bundle = future.get(QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS) ?: return emptyList()

            val specs = bundle.getStringArrayList(KEY_SPECS) ?: return emptyList()
            val labels = bundle.getStringArrayList(KEY_LABELS) ?: return emptyList()
            val iconResIds = bundle.getIntArray(KEY_ICON_RES_IDS) ?: IntArray(0)

            val count = minOf(specs.size, labels.size)
            val result = ArrayList<SystemTileInfo>(count)
            for (i in 0 until count) {
                val spec = specs[i]
                val label = labels[i].takeIf { it.isNotBlank() } ?: spec
                val iconResId = if (i < iconResIds.size) iconResIds[i] else 0
                cachedSystemLabels[spec] = label
                result.add(SystemTileInfo(spec = spec, label = label, iconResId = iconResId))
            }
            result.sortedBy { it.label.lowercase() }
        } catch (e: Exception) {
            Log.w(Constants.TAG, "Failed to query available SystemUI QS tiles", e)
            emptyList()
        }
    }

    fun queryCustomTiles(context: Context): List<CustomTileInfo> {
        val pm = context.packageManager
        val intent = Intent(TileService.ACTION_QS_TILE)
        val resolveInfos = pm.queryIntentServices(
            intent,
            PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong())
        )

        val seen = mutableSetOf<ComponentName>()
        val result = mutableListOf<CustomTileInfo>()
        val selfComponent = ComponentName(
            context.packageName,
            EssentialKeyTileService::class.java.name
        )

        for (info in resolveInfos) {
            val si = info.serviceInfo ?: continue
            if (!si.exported) continue
            if (si.permission != Manifest.permission.BIND_QUICK_SETTINGS_TILE) continue

            val component = ComponentName(si.packageName, si.name)
            if (component == selfComponent) continue
            if (!seen.add(component)) continue

            val label = try {
                info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            } ?: si.name.substringAfterLast('.')

            val appLabel = try {
                pm.getApplicationLabel(si.applicationInfo)?.toString()?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            } ?: si.packageName

            val icon = try {
                info.loadIcon(pm)
            } catch (_: Exception) {
                null
            }

            result.add(
                CustomTileInfo(
                    spec = toCustomSpec(component),
                    componentName = component,
                    label = label,
                    appLabel = appLabel,
                    icon = icon,
                    isMonochromeIcon = si.icon != 0
                )
            )
        }

        return result.sortedBy { it.label.lowercase() }
    }

    fun getCachedTileLabel(context: Context, spec: String?): String? {
        if (spec.isNullOrBlank()) {
            return context.getString(R.string.no_qs_tile_selected)
        }

        if (isCustomSpec(spec)) {
            val component = extractComponentName(spec)
                ?: return context.getString(R.string.no_qs_tile_selected)
            return try {
                val pm = context.packageManager
                val si = pm.getServiceInfo(component, PackageManager.ComponentInfoFlags.of(0L))
                si.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                    ?: component.shortClassName.substringAfterLast('.')
            } catch (_: PackageManager.NameNotFoundException) {
                context.getString(R.string.no_qs_tile_selected)
            }
        }

        return cachedSystemLabels[spec]
    }
}
