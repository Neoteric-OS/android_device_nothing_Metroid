/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;
import androidx.preference.PreferenceViewHolder;
import androidx.preference.SwitchPreferenceCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.EssentialNotificationActivity;
import com.nothing.thirdparty.services.EssentialNotificationListenerService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.utils.ColorUtils;
import com.nothing.thirdparty.utils.EssentialNotificationIcons;
import com.nothing.thirdparty.utils.GlyphAnimationAssets;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;
import com.nothing.thirdparty.utils.GlyphPreferenceUtils;
import com.nothing.thirdparty.utils.IconResourceLoader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Essential Notifications screen. Also hosts its sub-screens for app-specific
 * icons ({@link Constants#SCREEN_ESSENTIAL_APP_ICONS}), the per-app icon picker
 * ({@link Constants#SCREEN_ESSENTIAL_APP_ICON_PICKER}), and the essential app
 * picker ({@link Constants#SCREEN_ESSENTIAL_APPS}).
 */
public class EssentialNotificationFragment extends SettingsBasePreferenceFragment {
    private static final int REQUEST_CUSTOM_NOTIFICATION_ICON = 4202;
    private static final String KEY_CATEGORY_ESSENTIAL_APP_ICON_APPS =
            "category_essential_app_icon_apps";
    private static final String KEY_CATEGORY_ESSENTIAL_APP_ICON_PICKER =
            "category_essential_app_icon_picker";
    private static final String KEY_PREF_ESSENTIAL_ICON_PICKER_GRID =
            "pref_essential_icon_picker_grid";
    private static final String KEY_PREF_PICKER_DEFAULT = "picker_default";
    private static final String KEY_CATEGORY_APP_PICKER = "category_app_picker";

    private GlyphMatrixPreviewView mPreview;
    private String mPreviewIcon = Constants.DEFAULT_NOTIFICATION_ICON;
    private CharSequence[] mNotificationIconEntries = new CharSequence[0];
    private CharSequence[] mNotificationIconValues = new CharSequence[0];
    private boolean mEssentialAppIconsScreen;
    private boolean mEssentialAppIconPickerScreen;
    private boolean mEssentialAppsScreen;
    private String mTargetPackage;
    private int mLoadGeneration;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mAppLoadExecutor = Executors.newSingleThreadExecutor();

    /**
     * Preference row for an essential app that displays a small app icon inline at the
     * start of its title while reserving the main preference icon for the Glyph icon.
     */
    private static final class AppSpecificIconPreference extends Preference {
        private final CharSequence mAppLabel;
        private final Drawable mSmallAppIcon;

        AppSpecificIconPreference(Context context, CharSequence appLabel, Drawable smallAppIcon) {
            super(context);
            mAppLabel = appLabel;
            mSmallAppIcon = smallAppIcon;
            setTitle(appLabel);
        }

        @Override
        public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            TextView titleView = (TextView) holder.findViewById(android.R.id.title);
            if (titleView == null || mSmallAppIcon == null) return;
            int iconSize = Math.max(1, Math.round(titleView.getTextSize()));
            titleView.setText(GlyphPreferenceUtils.prependInlineIcon(
                    getContext(), mAppLabel, mSmallAppIcon, iconSize));
        }
    }

    /**
     * Preference row for the notification icon picker displaying a larger circular
     * matrix icon with a selection ring instead of a radio button.
     */
    private static final class IconSelectionPreference extends Preference {
        private boolean mSelected;
        private final int mIconContainerSizePx;

        IconSelectionPreference(Context context, int iconContainerSizePx) {
            super(context);
            mIconContainerSizePx = iconContainerSizePx;
        }

        void setSelected(boolean selected) {
            if (mSelected != selected) {
                mSelected = selected;
                notifyChanged();
            }
        }

        @Override
        public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            View iconView = holder.findViewById(android.R.id.icon);
            if (iconView instanceof ImageView) {
                ImageView imageView = (ImageView) iconView;
                ViewGroup.LayoutParams lp = imageView.getLayoutParams();
                if (lp != null) {
                    lp.width = mIconContainerSizePx;
                    lp.height = mIconContainerSizePx;
                    imageView.setLayoutParams(lp);
                }
                imageView.setMaxWidth(mIconContainerSizePx);
                imageView.setMaxHeight(mIconContainerSizePx);
                imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
                imageView.setBackgroundResource(mSelected
                        ? R.drawable.bg_toy_selected_ring
                        : R.drawable.bg_toy_unselected);
            }
        }
    }

    private static final class AppIconRowData {
        final String packageName;
        final CharSequence appLabel;
        final Drawable smallAppIcon;
        final Drawable matrixIcon;
        final CharSequence summary;

        AppIconRowData(String packageName, CharSequence appLabel, Drawable smallAppIcon,
                       Drawable matrixIcon, CharSequence summary) {
            this.packageName = packageName;
            this.appLabel = appLabel;
            this.smallAppIcon = smallAppIcon;
            this.matrixIcon = matrixIcon;
            this.summary = summary;
        }
    }

    private static final class IconPickerGridPreference extends Preference {
        private final IconPickerGridAdapter mAdapter;
        private final int mSpanCount;

        IconPickerGridPreference(Context context, IconPickerGridAdapter adapter, int spanCount) {
            super(context);
            mAdapter = adapter;
            mSpanCount = spanCount;
            setLayoutResource(R.layout.preference_icon_picker_grid);
            setSelectable(false);
            setPersistent(false);
        }

        @Override
        public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            RecyclerView recycler = (RecyclerView) holder.findViewById(R.id.icon_picker_recycler_view);
            if (recycler == null) return;
            if (!(recycler.getLayoutManager() instanceof GridLayoutManager)
                    || ((GridLayoutManager) recycler.getLayoutManager()).getSpanCount() != mSpanCount) {
                recycler.setLayoutManager(new GridLayoutManager(getContext(), mSpanCount));
            }
            if (recycler.getAdapter() != mAdapter) {
                recycler.setNestedScrollingEnabled(false);
                recycler.setItemAnimator(null);
                recycler.setAdapter(mAdapter);
            }
        }
    }

    private static final class IconPickerOption {
        final String value;
        final CharSequence label;
        final Drawable icon;

        IconPickerOption(@Nullable String value, CharSequence label, Drawable icon) {
            this.value = value;
            this.label = label;
            this.icon = icon;
        }
    }

    private static final class IconPickerGridAdapter
            extends RecyclerView.Adapter<IconPickerGridAdapter.ViewHolder> {

        interface OnIconSelectedListener {
            void onIconSelected(IconPickerOption option);
        }

        private final List<IconPickerOption> mOptions = new ArrayList<>();
        private String mSelectedValue;
        private final OnIconSelectedListener mListener;

        IconPickerGridAdapter(OnIconSelectedListener listener) {
            mListener = listener;
        }

        void setOptions(List<IconPickerOption> options, @Nullable String selectedValue) {
            mOptions.clear();
            mOptions.addAll(options);
            mSelectedValue = selectedValue;
            notifyDataSetChanged();
        }

        void setSelectedValue(@Nullable String selectedValue) {
            String previous = mSelectedValue;
            mSelectedValue = selectedValue;
            for (int i = 0; i < mOptions.size(); i++) {
                String value = mOptions.get(i).value;
                if (value.equals(previous) || value.equals(selectedValue)) {
                    notifyItemChanged(i);
                }
            }
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_icon_picker_grid, parent, false);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            IconPickerOption option = mOptions.get(position);
            holder.imageView.setImageDrawable(option.icon);
            holder.imageView.setContentDescription(option.label);
            boolean selected = option.value.equals(mSelectedValue);
            holder.imageView.setBackgroundResource(selected
                    ? R.drawable.bg_toy_selected_ring
                    : R.drawable.bg_toy_unselected);
            holder.itemView.setOnClickListener(v -> mListener.onIconSelected(option));
        }

        @Override
        public int getItemCount() {
            return mOptions.size();
        }

        static final class ViewHolder extends RecyclerView.ViewHolder {
            final ImageView imageView;

            ViewHolder(@NonNull View itemView) {
                super(itemView);
                imageView = itemView.findViewById(R.id.icon_picker_image);
            }
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (mEssentialAppIconPickerScreen) {
            RecyclerView list = getListView();
            if (list != null) {
                list.setHasFixedSize(false);
                list.setItemAnimator(null);
            }
        } else {
            GlyphPreferenceUtils.configurePreferenceList(getListView());
        }
    }

    @Override
    public void onDestroy() {
        mAppLoadExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        Intent intent = requireActivity().getIntent();
        String screen = intent.getStringExtra(Constants.EXTRA_SCREEN);
        mEssentialAppIconsScreen = Constants.SCREEN_ESSENTIAL_APP_ICONS.equals(screen);
        mEssentialAppIconPickerScreen = Constants.SCREEN_ESSENTIAL_APP_ICON_PICKER.equals(screen);
        mEssentialAppsScreen = Constants.SCREEN_ESSENTIAL_APPS.equals(screen);
        mTargetPackage = intent.getStringExtra(Constants.EXTRA_ESSENTIAL_PACKAGE);

        int preferences;
        if (mEssentialAppIconsScreen) {
            preferences = R.xml.glyph_essential_app_icons_preferences;
        } else if (mEssentialAppIconPickerScreen) {
            preferences = R.xml.glyph_essential_app_icon_picker_preferences;
        } else if (mEssentialAppsScreen) {
            preferences = R.xml.glyph_app_picker_preferences;
        } else {
            preferences = R.xml.glyph_essential_notifications_preferences;
        }
        setPreferencesFromResource(preferences, rootKey);

        if (mEssentialAppIconsScreen) {
            loadNotificationIconChoices();
        } else if (mEssentialAppIconPickerScreen) {
            loadNotificationIconChoices();
            addEssentialAppIconPickerPreferences();
        } else if (mEssentialAppsScreen) {
            addEssentialAppPickerPreferences();
        } else {
            GlyphPreferenceUtils.bindSwitch(this, Constants.ESSENTIAL_NOTIFICATIONS_ENABLED,
                    false, false, enabled -> {
                        EssentialNotificationListenerService.refresh(requireContext());
                        if (enabled && !GlyphPreferenceUtils.hasNotificationListenerAccess(
                                requireContext())) {
                            startActivity(new Intent(
                                    Constants.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                        }
                    });
            Preference essentialApps = findPreference(Constants.ESSENTIAL_NOTIFICATION_APPS);
            if (essentialApps != null) {
                updateEssentialAppsSummary(essentialApps);
                essentialApps.setOnPreferenceClickListener(p -> {
                    showAppsPicker(Constants.SCREEN_ESSENTIAL_APPS);
                    return true;
                });
            }

            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
            if (!prefs.contains(Constants.ESSENTIAL_NOTIFICATION_ICON)
                    && prefs.contains(Constants.NOTIFICATION_ICON)) {
                prefs.edit().putString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                        prefs.getString(Constants.NOTIFICATION_ICON,
                                Constants.DEFAULT_NOTIFICATION_ICON)).apply();
            }
            loadNotificationIconChoices();
            Preference icon = findPreference(Constants.ESSENTIAL_NOTIFICATION_ICON);
            if (icon != null) {
                String currentIcon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                        Constants.DEFAULT_NOTIFICATION_ICON);
                icon.setSummary(getNotificationIconLabel(requireContext(), currentIcon));
                icon.setOnPreferenceClickListener(p -> {
                    startActivity(new Intent(requireContext(), EssentialNotificationActivity.class)
                            .putExtra(Constants.EXTRA_SCREEN,
                                    Constants.SCREEN_ESSENTIAL_APP_ICON_PICKER));
                    return true;
                });
            }
            Preference perAppIcons = findPreference(Constants.ESSENTIAL_NOTIFICATION_APP_ICONS);
            if (perAppIcons != null) {
                updateEssentialAppIconsSummary(perAppIcons);
                perAppIcons.setOnPreferenceClickListener(p -> {
                    startActivity(new Intent(requireContext(), EssentialNotificationActivity.class)
                            .putExtra(Constants.EXTRA_SCREEN, Constants.SCREEN_ESSENTIAL_APP_ICONS));
                    return true;
                });
            }
        }

        configureCustomIconImportPreference(
                findPreference(Constants.ESSENTIAL_NOTIFICATION_IMPORT_ICON));

        mPreview = GlyphPreferenceUtils.bindPreview(this);
        if (mPreview != null) {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
            mPreviewIcon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                    prefs.getString(Constants.NOTIFICATION_ICON,
                            Constants.DEFAULT_NOTIFICATION_ICON));
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mEssentialAppIconsScreen) {
            loadNotificationIconChoices();
            addEssentialAppIconPreferences();
            configureCustomIconImportPreference(
                    findPreference(Constants.ESSENTIAL_NOTIFICATION_IMPORT_ICON));
        } else if (!mEssentialAppIconPickerScreen && !mEssentialAppsScreen) {
            loadNotificationIconChoices();
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
            mPreviewIcon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                    prefs.getString(Constants.NOTIFICATION_ICON,
                            Constants.DEFAULT_NOTIFICATION_ICON));
            Preference icon = findPreference(Constants.ESSENTIAL_NOTIFICATION_ICON);
            if (icon != null) {
                icon.setSummary(getNotificationIconLabel(requireContext(), mPreviewIcon));
            }
            configureCustomIconImportPreference(
                    findPreference(Constants.ESSENTIAL_NOTIFICATION_IMPORT_ICON));
        }
        if (mPreview != null) renderNotificationIconPreview(mPreviewIcon);
        Preference perAppIcons = findPreference(Constants.ESSENTIAL_NOTIFICATION_APP_ICONS);
        if (perAppIcons != null) updateEssentialAppIconsSummary(perAppIcons);
        Preference essentialApps = findPreference(Constants.ESSENTIAL_NOTIFICATION_APPS);
        if (essentialApps != null) updateEssentialAppsSummary(essentialApps);
    }

    @Override
    public void onPause() {
        if (mPreview != null) mPreview.stopAnimation();
        super.onPause();
    }

    private void showAppsPicker(String targetScreen) {
        startActivity(new Intent(requireContext(), EssentialNotificationActivity.class)
                .putExtra(Constants.EXTRA_SCREEN, targetScreen));
    }

    private void configureNotificationIcons(ListPreference preference) {
        IconResourceLoader iconLoader = IconResourceLoader.getInstance(requireContext());
        iconLoader.initialize();

        List<CharSequence> labels = new ArrayList<>();
        List<CharSequence> values = new ArrayList<>();
        CharSequence[] existingLabels = preference.getEntries();
        CharSequence[] existingValues = preference.getEntryValues();
        for (int i = 0; existingLabels != null && existingValues != null
                && i < Math.min(existingLabels.length, existingValues.length); i++) {
            labels.add(existingLabels[i]);
            values.add(existingValues[i]);
        }

        // Add notification icons dynamically from resource loader (notif_icon_* prefix)
        List<String> iconResourceNames = iconLoader.getNotificationIconResourceNames();
        List<String> iconDisplayNames = iconLoader.getNotificationIconDisplayNames();
        for (int i = 0; i < iconResourceNames.size(); i++) {
            labels.add(iconDisplayNames.get(i));
            values.add(iconResourceNames.get(i));
        }

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        for (EssentialNotificationIcons.Icon icon
                : EssentialNotificationIcons.list(requireContext(), prefs)) {
            labels.add(icon.name);
            values.add(icon.value);
        }
        preference.setEntries(labels.toArray(new CharSequence[0]));
        preference.setEntryValues(values.toArray(new CharSequence[0]));
    }

    private void loadNotificationIconChoices() {
        ListPreference choices = new ListPreference(requireContext());
        choices.setEntries(R.array.glyph_notification_icon_entries);
        choices.setEntryValues(R.array.glyph_notification_icon_values);
        configureNotificationIcons(choices);
        mNotificationIconEntries = choices.getEntries();
        mNotificationIconValues = choices.getEntryValues();
    }

    private void configureCustomIconImportPreference(Preference preference) {
        if (preference == null) return;
        int count = EssentialNotificationIcons.list(requireContext(),
                PreferenceManager.getDefaultSharedPreferences(requireContext())).size();
        preference.setSummary(count == 0
                ? getString(R.string.glyph_essential_notification_import_icon_summary)
                : getString(R.string.glyph_essential_notification_import_icon_count, count));
        preference.setOnPreferenceClickListener(clicked -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("image/*");
            startActivityForResult(pick, REQUEST_CUSTOM_NOTIFICATION_ICON);
            return true;
        });
    }

    private void addEssentialAppIconPreferences() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_ESSENTIAL_APP_ICON_APPS);
        if (category == null) return;
        Context appContext = requireContext().getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        Set<String> selectedApps = new HashSet<>(prefs.getStringSet(
                EssentialNotificationListenerService.PREF_ESSENTIAL_APPS,
                Collections.emptySet()));
        if (selectedApps.isEmpty()) {
            category.removeAll();
            Preference empty = new Preference(requireContext());
            empty.setSelectable(false);
            empty.setTitle(R.string.glyph_essential_notification_app_icons_none);
            category.addPreference(empty);
            return;
        }

        int generation = ++mLoadGeneration;
        int matrixIconSize = Math.max(96,
                Math.round(40f * getResources().getDisplayMetrics().density));
        int smallAppIconSize = Math.max(48,
                Math.round(24f * getResources().getDisplayMetrics().density));
        String globalIcon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                Constants.DEFAULT_NOTIFICATION_ICON);

        mAppLoadExecutor.execute(() -> {
            List<String> packages = new ArrayList<>(selectedApps);
            packages.sort((first, second) -> getAppLabel(appContext, first).toString()
                    .compareToIgnoreCase(getAppLabel(appContext, second).toString()));

            List<AppIconRowData> rows = new ArrayList<>(packages.size());
            for (String packageName : packages) {
                CharSequence label = getAppLabel(appContext, packageName);
                Drawable smallAppIcon = loadSmallAppIcon(appContext, packageName, smallAppIconSize);
                String overrideIcon = prefs.getString(
                        EssentialNotificationListenerService.PREF_ICON_OVERRIDE_PREFIX + packageName,
                        null);
                String effectiveIcon = overrideIcon != null ? overrideIcon : globalIcon;
                Drawable matrixIcon = buildNotificationIconDrawable(
                        appContext, effectiveIcon, packageName, matrixIconSize);
                CharSequence summary = appContext.getString(
                        R.string.glyph_essential_notification_app_icon_current,
                        getNotificationIconLabel(appContext, effectiveIcon));
                rows.add(new AppIconRowData(packageName, label, smallAppIcon, matrixIcon, summary));
            }

            mMainHandler.post(() -> {
                if (!isAdded() || generation != mLoadGeneration) return;
                Context uiContext = requireContext();
                category.removeAll();
                for (AppIconRowData row : rows) {
                    AppSpecificIconPreference app = new AppSpecificIconPreference(
                            uiContext, row.appLabel, row.smallAppIcon);
                    app.setPersistent(false);
                    app.setKey("essential_app_icon_" + row.packageName);
                    app.setIcon(row.matrixIcon);
                    app.setSummary(row.summary);
                    app.setOnPreferenceClickListener(clicked -> {
                        startActivity(new Intent(uiContext, EssentialNotificationActivity.class)
                                .putExtra(Constants.EXTRA_SCREEN,
                                        Constants.SCREEN_ESSENTIAL_APP_ICON_PICKER)
                                .putExtra(Constants.EXTRA_ESSENTIAL_PACKAGE, row.packageName)
                                .putExtra(Constants.EXTRA_ESSENTIAL_APP_NAME,
                                        row.appLabel.toString()));
                        return true;
                    });
                    category.addPreference(app);
                }
            });
        });
    }

    private void addEssentialAppIconPickerPreferences() {
        PreferenceCategory pickerCategory = findPreference(KEY_CATEGORY_ESSENTIAL_APP_ICON_PICKER);
        if (pickerCategory == null) return;
        CharSequence[] entries = mNotificationIconEntries;
        CharSequence[] values = mNotificationIconValues;
        if (entries == null || values == null || entries.length == 0) return;

        boolean isPerApp = mTargetPackage != null;
        Context appContext = requireContext().getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        String targetPrefKey = isPerApp
                ? EssentialNotificationListenerService.PREF_ICON_OVERRIDE_PREFIX + mTargetPackage
                : Constants.ESSENTIAL_NOTIFICATION_ICON;
        String globalValue = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                Constants.DEFAULT_NOTIFICATION_ICON);
        String currentSelection = isPerApp
                ? prefs.getString(targetPrefKey, null)
                : globalValue;
        int globalIndex = findIconValue(globalValue);
        CharSequence globalLabel = globalIndex >= 0 && globalIndex < entries.length
                ? entries[globalIndex] : entries[0];
        String targetPackage = mTargetPackage;
        int generation = ++mLoadGeneration;
        float density = getResources().getDisplayMetrics().density;
        int defaultIconContainerSize = Math.round(56f * density);
        int defaultMatrixIconSize = Math.max(128, Math.round(48f * density));
        int gridMatrixIconSize = Math.max(160, Math.round(68f * density));
        int availDp = Math.round(getResources().getDisplayMetrics().widthPixels / density) - 64;
        int spanCount = Math.max(3, Math.min(5, availDp / 80));

        final IconSelectionPreference[] defaultPrefHolder = new IconSelectionPreference[1];
        final IconPickerGridAdapter[] adapterRef = new IconPickerGridAdapter[1];
        adapterRef[0] = new IconPickerGridAdapter(option -> {
            prefs.edit().putString(targetPrefKey, option.value).apply();
            if (defaultPrefHolder[0] != null) {
                defaultPrefHolder[0].setSelected(false);
            }
            adapterRef[0].setSelectedValue(option.value);
            EssentialNotificationListenerService.refresh(requireContext());
        });

        mAppLoadExecutor.execute(() -> {
            Drawable defaultIcon = isPerApp
                    ? buildNotificationIconDrawable(
                            appContext, globalValue, targetPackage, defaultMatrixIconSize)
                    : null;
            List<IconPickerOption> options = new ArrayList<>(entries.length);
            for (int i = 0; i < Math.min(entries.length, values.length); i++) {
                String value = values[i].toString();
                options.add(new IconPickerOption(
                        value,
                        entries[i],
                        buildNotificationIconDrawable(appContext, value, targetPackage,
                                gridMatrixIconSize)));
            }

            mMainHandler.post(() -> {
                if (!isAdded() || generation != mLoadGeneration) return;
                Context uiContext = requireContext();
                pickerCategory.removeAll();
                if (isPerApp) {
                    IconSelectionPreference defaultPref = new IconSelectionPreference(
                            uiContext, defaultIconContainerSize);
                    defaultPref.setPersistent(false);
                    defaultPref.setKey(KEY_PREF_PICKER_DEFAULT);
                    defaultPref.setOrder(0);
                    defaultPref.setTitle(getString(
                            R.string.glyph_essential_notification_icon_default_option,
                            globalLabel));
                    defaultPref.setIcon(defaultIcon);
                    defaultPref.setSelected(currentSelection == null);
                    defaultPref.setOnPreferenceClickListener(clicked -> {
                        prefs.edit().remove(targetPrefKey).apply();
                        defaultPref.setSelected(true);
                        adapterRef[0].setSelectedValue(null);
                        EssentialNotificationListenerService.refresh(uiContext);
                        return true;
                    });
                    defaultPrefHolder[0] = defaultPref;
                    pickerCategory.addPreference(defaultPref);
                }

                adapterRef[0].setOptions(options, currentSelection);
                IconPickerGridPreference gridPref = new IconPickerGridPreference(
                        uiContext, adapterRef[0], spanCount);
                gridPref.setKey(KEY_PREF_ESSENTIAL_ICON_PICKER_GRID);
                gridPref.setOrder(1);
                pickerCategory.addPreference(gridPref);
            });
        });
    }

    private CharSequence getAppLabel(Context context, String packageName) {
        try {
            ApplicationInfo info = context.getPackageManager()
                    .getApplicationInfo(packageName, 0);
            CharSequence label = context.getPackageManager().getApplicationLabel(info);
            if (label != null) return label;
        } catch (Exception ignored) { }
        return packageName;
    }

    private Drawable loadSmallAppIcon(Context context, String packageName, int sizePx) {
        Drawable raw = null;
        try {
            raw = context.getPackageManager().getApplicationIcon(packageName);
        } catch (Exception ignored) { }
        if (raw == null) {
            raw = context.getDrawable(android.R.drawable.sym_def_app_icon);
        }
        return GlyphPreferenceUtils.rasterizeAppIcon(context, raw, sizePx);
    }

    private CharSequence getNotificationIconLabel(Context context, String value) {
        if (value != null) {
            for (int index = 0; index < mNotificationIconValues.length; index++) {
                if (value.contentEquals(mNotificationIconValues[index])) {
                    return mNotificationIconEntries[index];
                }
            }
        }
        return context.getString(R.string.glyph_essential_notification_icon_title);
    }

    private int findIconValue(String value) {
        for (int index = 0; index < mNotificationIconValues.length; index++) {
            if (value.contentEquals(mNotificationIconValues[index])) return index;
        }
        return -1;
    }

    private void updateEssentialAppIconsSummary(Preference preference) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        Set<String> essentialApps = prefs.getStringSet(
                EssentialNotificationListenerService.PREF_ESSENTIAL_APPS,
                Collections.emptySet());
        int customCount = 0;
        for (String packageName : essentialApps) {
            if (prefs.contains(EssentialNotificationListenerService.PREF_ICON_OVERRIDE_PREFIX
                    + packageName)) customCount++;
        }
        preference.setSummary(customCount == 0
                ? getString(R.string.glyph_essential_notification_app_icons_summary)
                : getResources().getQuantityString(
                        R.plurals.essential_notification_app_icons_selected,
                        customCount, customCount));
    }

    private void updateEssentialAppsSummary(Preference preference) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        Set<String> selected = prefs.getStringSet(
                EssentialNotificationListenerService.PREF_ESSENTIAL_APPS,
                Collections.emptySet());
        preference.setSummary(selected.isEmpty()
                ? getString(R.string.essential_notification_no_apps)
                : getResources().getQuantityString(
                        R.plurals.essential_notification_apps_selected,
                        selected.size(), selected.size()));
    }

    private void addEssentialAppPickerPreferences() {
        PreferenceCategory category = findPreference(KEY_CATEGORY_APP_PICKER);
        if (category == null) return;
        Context appContext = requireContext().getApplicationContext();
        mAppLoadExecutor.execute(() -> {
            List<GlyphPreferenceUtils.AppEntry> items =
                    GlyphPreferenceUtils.loadLaunchableApps(appContext);

            mMainHandler.post(() -> {
                if (!isAdded()) return;
                Context uiContext = requireContext();
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(uiContext);
                Set<String> essentialSet = new HashSet<>(prefs.getStringSet(
                        EssentialNotificationListenerService.PREF_ESSENTIAL_APPS,
                        Collections.emptySet()));

                category.removeAll();
                for (GlyphPreferenceUtils.AppEntry item : items) {
                    SwitchPreferenceCompat pref = new SwitchPreferenceCompat(uiContext);
                    pref.setPersistent(false);
                    pref.setKey("essential_app_" + item.packageName);
                    pref.setTitle(item.label);
                    pref.setIcon(item.icon);
                    pref.setChecked(essentialSet.contains(item.packageName));
                    pref.setOnPreferenceChangeListener((p, newValue) -> {
                        boolean enabled = (Boolean) newValue;
                        if (enabled) essentialSet.add(item.packageName);
                        else essentialSet.remove(item.packageName);
                        prefs.edit()
                                .putStringSet(
                                        EssentialNotificationListenerService.PREF_ESSENTIAL_APPS,
                                        new HashSet<>(essentialSet))
                                .apply();
                        EssentialNotificationListenerService.refresh(uiContext);
                        return true;
                    });
                    category.addPreference(pref);
                }
            });
        });
    }

    private void renderNotificationIconPreview(String icon) {
        if (mPreview == null) return;
        mPreviewIcon = icon == null ? Constants.DEFAULT_NOTIFICATION_ICON : icon;
        mPreview.stopAnimation();
        if (Constants.DEFAULT_NOTIFICATION_ICON.equals(mPreviewIcon)) {
            showAppIconPreview();
        } else {
            mPreview.updateFrame(buildNotificationIconFrame(mPreviewIcon));
        }
    }

    private void showAppIconPreview() {
        try {
            mPreview.setAppIconPreview(getAndroidAppIcon(requireContext()));
        } catch (Exception ignored) {
            mPreview.updateFrame(buildNotificationIconFrame(Constants.DEFAULT_NOTIFICATION_ICON));
        }
    }

    private Drawable getAndroidAppIcon(Context context) {
        try {
            return context.getPackageManager().getApplicationIcon("android");
        } catch (Exception ignored) {
            return Resources.getSystem().getDrawable(
                    android.R.drawable.sym_def_app_icon, null);
        }
    }

    private Drawable buildNotificationIconDrawable(Context context, String icon,
                                                 @Nullable String packageName, int sizePx) {
        int[] frame = buildNotificationIconFrame(context, icon, packageName);
        return GlyphPreferenceUtils.renderMatrixIconDrawable(context, frame, sizePx);
    }

    private int[] buildNotificationIconFrame(String icon) {
        return buildNotificationIconFrame(requireContext(), icon, null);
    }

    private int[] buildNotificationIconFrame(Context context, String icon,
                                             @Nullable String packageName) {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        String value = icon == null ? Constants.DEFAULT_NOTIFICATION_ICON : icon;
        if (value.startsWith(EssentialNotificationIcons.VALUE_PREFIX)) {
            int[] imported = EssentialNotificationIcons.loadFrame(context, value);
            if (imported != null) return imported;
        }
        if (value.startsWith(Constants.PREFIX_NOTIF_ICON)) {
            drawStockNotificationIcon(context, frame, value);
        } else if (Constants.NOTIFICATION_ICON_MESSAGE.equals(value)) {
            for (int x = 7; x <= 17; x++) { pixel(frame, x, 8); pixel(frame, x, 16); }
            for (int y = 8; y <= 16; y++) { pixel(frame, 7, y); pixel(frame, 17, y); }
            pixel(frame, 10, 12); pixel(frame, 12, 12); pixel(frame, 14, 12);
        } else if (Constants.NOTIFICATION_ICON_DOT.equals(value)) {
            for (int y = 10; y <= 14; y++) for (int x = 10; x <= 14; x++) pixel(frame, x, y);
        } else if (Constants.DEFAULT_NOTIFICATION_ICON.equals(value)) {
            drawSelectedAppIcon(context, frame, packageName);
        } else {
            for (int x = 9; x <= 15; x++) { pixel(frame, x, 9); pixel(frame, x, 15); }
            for (int y = 10; y <= 14; y++) { pixel(frame, 8, y); pixel(frame, 16, y); }
            pixel(frame, 7, 12); pixel(frame, 17, 12); pixel(frame, 12, 17);
            pixel(frame, 10, 18); pixel(frame, 14, 18);
        }
        return frame;
    }

    private void drawStockNotificationIcon(Context context, int[] frame, String name) {
        try {
            int id = context.getResources().getIdentifier(name, "drawable",
                    context.getPackageName());
            if (id == 0) return;
            Drawable drawable = context.getDrawable(id);
            if (drawable == null) return;
            int[] rendered = GlyphAnimationAssets.drawableMatrixFrame(drawable);
            System.arraycopy(rendered, 0, frame, 0, Math.min(frame.length, rendered.length));
        } catch (Exception ignored) { }
    }

    private void drawSelectedAppIcon(Context context, int[] frame, @Nullable String packageName) {
        try {
            if (packageName != null) {
                Drawable appDrawable = context.getPackageManager().getApplicationIcon(packageName);
                int[] rendered = ColorUtils.drawableToMatrixFrame(appDrawable, context);
                if (ColorUtils.getMaxValue(rendered) > 0) {
                    System.arraycopy(rendered, 0, frame, 0, Math.min(frame.length, rendered.length));
                    return;
                }
            }
            Drawable drawable = getAndroidAppIcon(context);
            Bitmap bitmap = Bitmap.createBitmap(25, 25, Bitmap.Config.ARGB_8888);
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
            bitmap.recycle();
        } catch (Exception ignored) { pixel(frame, 12, 12); }
    }

    private static void pixel(int[] frame, int x, int y) {
        GlyphMatrixUtils.setPixel(frame, x, y, Constants.MAX_BRIGHTNESS_4095);
    }

    private String importCustomNotificationIcon(Uri uri) throws Exception {
        File directory = EssentialNotificationIcons.directory(requireContext());
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Unable to create icon storage");
        }
        String id = UUID.randomUUID().toString();
        File output = new File(directory, id + ".png");
        long copied = 0;
        try (InputStream input = requireContext().getContentResolver().openInputStream(uri);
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
        if (EssentialNotificationIcons.loadFrame(requireContext(), value) == null) {
            output.delete();
            throw new IllegalArgumentException("Unable to decode image");
        }
        String name = GlyphPreferenceUtils.queryDisplayName(requireContext(), uri,
                "Custom icon");
        PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                .putString(EssentialNotificationIcons.namePreferenceKey(value), name).apply();
        return value;
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CUSTOM_NOTIFICATION_ICON) return;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        try {
            String value = importCustomNotificationIcon(data.getData());
            mPreviewIcon = value;
            if (!mEssentialAppIconsScreen) {
                PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                        .putString(Constants.ESSENTIAL_NOTIFICATION_ICON, value).apply();
            }
            Toast.makeText(requireContext(),
                    R.string.glyph_essential_notification_import_success,
                    Toast.LENGTH_SHORT).show();
            EssentialNotificationListenerService.refresh(requireContext());
            getPreferenceScreen().removeAll();
            onCreatePreferences(null, null);
            renderNotificationIconPreview(value);
        } catch (Exception e) {
            Toast.makeText(requireContext(),
                    R.string.glyph_essential_notification_import_failed,
                    Toast.LENGTH_LONG).show();
        }
    }
}
