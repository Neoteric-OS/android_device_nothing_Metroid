/*
 * Copyright (C) 2024-2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.essentialkey

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import java.util.concurrent.Executors

class QsTilePickerActivity : CollapsingToolbarBaseActivity() {
    companion object {
        const val EXTRA_PREF_KEY = "extra_pref_key"
        const val EXTRA_SELECTED_TILE_SPEC = "extra_selected_tile_spec"
    }

    private sealed class ListEntry {
        data class Header(val title: String) : ListEntry()
        data class TileItem(
            val spec: String,
            val label: String,
            val subtitle: String,
            val icon: Drawable?,
            val tintIcon: Boolean
        ) : ListEntry()
    }

    private lateinit var listView: ListView
    private var prefKey: String? = null
    private val entries = mutableListOf<ListEntry>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.select_qs_tile_title)

        prefKey = intent.getStringExtra(EXTRA_PREF_KEY)

        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            clipToPadding = false
            setPadding(0, 8, 0, 16)
        }

        val contentFrame = findViewById<ViewGroup>(
            com.android.settingslib.collapsingtoolbar.R.id.content_frame
        )
        if (contentFrame != null) {
            contentFrame.addView(listView)
        } else {
            setContentView(listView)
        }

        loadTiles()
    }

    private fun loadTiles() {
        Executors.newSingleThreadExecutor().submit {
            val loaded = mutableListOf<ListEntry>()
            val sysUiRes = QsTileHelper.getSystemUiResources(this)

            val systemTiles = QsTileHelper.querySystemTiles()
            if (systemTiles.isNotEmpty()) {
                loaded.add(ListEntry.Header(getString(R.string.qs_tile_section_system)))
                val systemSubtitle = getString(R.string.qs_tile_system_subtitle)
                for (tile in systemTiles) {
                    loaded.add(
                        ListEntry.TileItem(
                            spec = tile.spec,
                            label = tile.label,
                            subtitle = systemSubtitle,
                            icon = QsTileHelper.loadSystemTileIcon(this, tile.iconResId, sysUiRes),
                            tintIcon = true
                        )
                    )
                }
            }

            val customTiles = QsTileHelper.queryCustomTiles(this)
            if (customTiles.isNotEmpty()) {
                loaded.add(ListEntry.Header(getString(R.string.qs_tile_section_custom)))
                for (tile in customTiles) {
                    val icon = tile.icon ?: QsTileHelper.loadFallbackTileIcon(this, sysUiRes)
                    val shouldTint = tile.icon == null || tile.isMonochromeIcon
                    loaded.add(
                        ListEntry.TileItem(
                            spec = tile.spec,
                            label = tile.label,
                            subtitle = tile.appLabel,
                            icon = icon,
                            tintIcon = shouldTint
                        )
                    )
                }
            }

            runOnUiThread {
                entries.clear()
                entries.addAll(loaded)
                listView.adapter = TileAdapter(this, entries)
                listView.setOnItemClickListener { _, _, position, _ ->
                    val entry = entries.getOrNull(position)
                    if (entry is ListEntry.TileItem) {
                        onTileSelected(entry.spec)
                    }
                }
            }
        }
    }

    private fun onTileSelected(spec: String) {
        prefKey?.let { key ->
            val dpContext = if (isDeviceProtectedStorage) {
                this
            } else {
                createDeviceProtectedStorageContext()
            }
            val sp = dpContext.getSharedPreferences(
                Constants.SHARED_PREFERENCES_NAME,
                Context.MODE_PRIVATE
            )
            sp.edit().putString(key, spec).commit()
            try {
                Settings.System.putString(contentResolver, key, spec)
            } catch (_: Exception) {}
        }

        val resultIntent = Intent().apply {
            putExtra(EXTRA_SELECTED_TILE_SPEC, spec)
        }
        setResult(RESULT_OK, resultIntent)
        finish()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private class TileAdapter(
        private val context: Context,
        private val items: List<ListEntry>
    ) : BaseAdapter() {
        companion object {
            private const val TYPE_HEADER = 0
            private const val TYPE_ITEM = 1
        }

        private val iconTintList: ColorStateList? = run {
            val tv = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.colorControlNormal, tv, true)) {
                if (tv.resourceId != 0) {
                    ContextCompat.getColorStateList(context, tv.resourceId)
                } else {
                    ColorStateList.valueOf(tv.data)
                }
            } else {
                null
            }
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 2

        override fun getItemViewType(position: Int): Int {
            return when (items[position]) {
                is ListEntry.Header -> TYPE_HEADER
                is ListEntry.TileItem -> TYPE_ITEM
            }
        }

        override fun isEnabled(position: Int): Boolean {
            return items[position] is ListEntry.TileItem
        }

        override fun areAllItemsEnabled(): Boolean = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            return when (val entry = items[position]) {
                is ListEntry.Header -> {
                    val view = convertView ?: LayoutInflater.from(context).inflate(
                        R.layout.qs_tile_picker_header,
                        parent,
                        false
                    )
                    view.findViewById<TextView>(R.id.section_title).text = entry.title
                    view
                }
                is ListEntry.TileItem -> {
                    val view = convertView ?: LayoutInflater.from(context).inflate(
                        R.layout.qs_tile_picker_item,
                        parent,
                        false
                    )
                    val iconView = view.findViewById<ImageView>(R.id.tile_icon)
                    iconView.setImageDrawable(entry.icon)
                    if (entry.tintIcon) {
                        iconView.imageTintList = iconTintList
                    } else {
                        iconView.imageTintList = null
                    }
                    view.findViewById<TextView>(R.id.tile_name).text = entry.label
                    view.findViewById<TextView>(R.id.tile_subtitle).text = entry.subtitle
                    view
                }
            }
        }
    }
}
