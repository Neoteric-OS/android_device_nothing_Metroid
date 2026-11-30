/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.db.GlyphToyDatabaseHelper;
import com.nothing.thirdparty.model.GlyphToyInfo;
import com.nothing.thirdparty.ui.AlwaysOnToyPreference;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Manages the Always-On Glyph Toy preference row (summary, trailing icon, and picker dialog).
 */
final class AlwaysOnToyController {
    private final GlyphToyDatabaseHelper mDbHelper;
    private final AlwaysOnToyPreference mPreference;
    private final List<CharSequence> mEntries = new ArrayList<>();
    private final List<String> mValues = new ArrayList<>();
    private final List<Drawable> mIcons = new ArrayList<>();
    private String mSelectedValue = "";

    AlwaysOnToyController(GlyphToyDatabaseHelper dbHelper,
            @Nullable AlwaysOnToyPreference preference) {
        mDbHelper = dbHelper;
        mPreference = preference;
        if (mPreference != null) {
            mPreference.setOnPreferenceClickListener(p -> {
                showPickerDialog(p.getContext());
                return true;
            });
        }
    }

    void updateOptions(Context context, List<GlyphToyInfo> toys) {
        if (mPreference == null) return;

        mEntries.clear();
        mValues.clear();
        mIcons.clear();

        int offIconSize = Math.max(96,
                Math.round(48f * context.getResources().getDisplayMetrics().density));
        mEntries.add(context.getString(R.string.always_on_toy_summary_none));
        mValues.add("");
        mIcons.add(GlyphPreferenceUtils.renderMatrixIconDrawable(context, null, offIconSize));

        for (GlyphToyInfo toy : toys) {
            if (toy.hasAodSupport()) {
                Drawable icon = toy.getIcon() != null ? toy.getIcon() : toy.getPreviewDrawable();
                mEntries.add(toy.getTitle());
                mValues.add(toy.getComponent().flattenToString());
                mIcons.add(icon);
            }
        }

        ComponentName activeAodToy = mDbHelper.getActiveAodToyComponent();
        String rawAodSetting = Settings.Secure.getString(context.getContentResolver(),
                Constants.TOY_AOD_COMPONENT);
        String activeAodComponent = activeAodToy != null
                ? activeAodToy.flattenToString()
                : (rawAodSetting == null
                        ? Settings.Secure.getString(context.getContentResolver(),
                                Constants.GLYPH_ALWAYS_ON_TOY)
                        : "");

        if (activeAodComponent != null && !mValues.contains(activeAodComponent)) {
            ComponentName parsed = ComponentName.unflattenFromString(activeAodComponent);
            if (parsed == null) {
                for (GlyphToyInfo toy : toys) {
                    if (toy.hasAodSupport() && toy.getPackageName().equals(activeAodComponent)) {
                        parsed = toy.getComponent();
                        break;
                    }
                }
                if (parsed != null) {
                    mDbHelper.setAodToyActive(parsed.getPackageName(), parsed.getClassName(), true);
                    activeAodComponent = parsed.flattenToString();
                    Settings.Secure.putString(context.getContentResolver(),
                            Constants.GLYPH_ALWAYS_ON_TOY, activeAodComponent);
                }
            }
        }

        mSelectedValue = (activeAodComponent != null && mValues.contains(activeAodComponent))
                ? activeAodComponent : "";
        updateSummaryAndIcon(context);
    }

    private void applySelection(Context context, String selectedComponent) {
        ComponentName previousAodToy = mSelectedValue != null && !mSelectedValue.isEmpty()
                ? ComponentName.unflattenFromString(mSelectedValue) : null;
        ComponentName selectedToy = ComponentName.unflattenFromString(selectedComponent);
        boolean hasSelection = selectedToy != null;
        String persisted = hasSelection ? selectedComponent : "";
        mSelectedValue = persisted;
        mDbHelper.setAodToyActive(
                hasSelection ? selectedToy.getPackageName() : null,
                hasSelection ? selectedToy.getClassName() : null,
                hasSelection);
        Settings.Secure.putString(context.getContentResolver(),
                Constants.GLYPH_ALWAYS_ON_TOY, persisted);
        GlyphService service = GlyphService.getInstance();
        if (service != null && service.getTouchButtonManager() != null) {
            service.getTouchButtonManager().onAlwaysOnToyChanged(previousAodToy);
        }
        updateSummaryAndIcon(context);
    }

    private void updateSummaryAndIcon(Context context) {
        if (mPreference == null) return;
        int index = mValues.indexOf(mSelectedValue);
        Drawable icon;
        if (index >= 0 && index < mEntries.size()) {
            mPreference.setSummary(mEntries.get(index));
            icon = index < mIcons.size() ? mIcons.get(index) : null;
            if (icon == null && index > 0) {
                icon = context.getDrawable(R.drawable.ic_default_toy);
            }
        } else {
            mPreference.setSummary(R.string.always_on_toy_summary_none);
            icon = mIcons.isEmpty() ? null : mIcons.get(0);
        }
        mPreference.setToyIcon(icon);
    }

    private void showPickerDialog(Context context) {
        if (mPreference == null || mEntries.isEmpty()) return;
        String selectedValue = mSelectedValue == null ? "" : mSelectedValue;

        LayoutInflater inflater = LayoutInflater.from(context);
        ArrayAdapter<CharSequence> adapter = new ArrayAdapter<CharSequence>(
                context, R.layout.item_icon_picker_row, mEntries) {
            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                View row = convertView != null
                        ? convertView
                        : inflater.inflate(R.layout.item_icon_picker_row, parent, false);
                ImageView iconView = row.findViewById(R.id.picker_icon);
                TextView titleView = row.findViewById(R.id.picker_title);

                titleView.setText(mEntries.get(position));
                Drawable icon = position < mIcons.size() ? mIcons.get(position) : null;
                if (icon != null) {
                    iconView.setImageDrawable(icon);
                } else {
                    iconView.setImageResource(R.drawable.ic_default_toy);
                }
                boolean isSelected = position < mValues.size()
                        && selectedValue.equals(mValues.get(position));
                iconView.setBackgroundResource(isSelected
                        ? R.drawable.bg_toy_selected_ring
                        : R.drawable.bg_toy_unselected);
                return row;
            }
        };

        new AlertDialog.Builder(context)
                .setTitle(R.string.always_on_toy_dialog_title)
                .setAdapter(adapter, (dialog, which) -> {
                    if (which >= 0 && which < mValues.size()) {
                        applySelection(context, mValues.get(which));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
