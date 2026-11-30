/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.settingslib.widget.FooterPreference;
import com.android.settingslib.widget.LayoutPreference;
import com.android.settingslib.widget.MainSwitchPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;
import com.android.settingslib.widget.SliderPreference;

import com.nothing.thirdparty.EssentialNotificationActivity;
import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.NotificationsActivity;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.adapter.GlyphToysAdapter;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.db.GlyphToyDatabaseHelper;
import com.nothing.thirdparty.db.GlyphToyScanner;
import com.nothing.thirdparty.model.GlyphToyInfo;
import com.nothing.thirdparty.assets.GlyphComposerFile;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.ui.AlwaysOnToyPreference;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;
import com.nothing.thirdparty.ui.GlyphToysCarouselPreference;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * M3 Expressive Settings Fragment for Glyph Matrix.
 */
public class GlyphMatrixSettingsFragment extends SettingsBasePreferenceFragment
        implements GlyphToysAdapter.OnToyActionListener {

    private static final String TAG = "GlyphMatrixSettings";
    private static final String KEY_PREF_GLYPH_TOYS_CAROUSEL = "pref_glyph_toys_carousel";
    private static final String KEY_PREF_GLYPH_TOYS_REORDER_INFO = "pref_glyph_toys_reorder_info";
    private static final String KEY_GLYPH_NOTIFICATIONS = Constants.NOTIFICATION_ANIMATIONS_ENABLED;
    private static final String KEY_GLYPH_ESSENTIAL_NOTIFICATIONS = Constants.ESSENTIAL_NOTIFICATIONS_ENABLED;
    private static final int REQUEST_COMPOSER = 4201;
    private static final String[] FEATURE_TOGGLE_KEYS = {
            Constants.TIMER_ENABLED,
            Constants.CHARGING_ENABLED,
            Constants.POWERSHARE_ENABLED,
            Constants.VOLUME_INDICATOR_ENABLED,
            Constants.MUSIC_VISUALIZER_ENABLED,
            Constants.RECORDING_LED_ENABLED
    };

    private boolean mFirstResume = true;

    private MainSwitchPreference mMainSwitchPref;
    private LayoutPreference mPreviewPref;
    private SliderPreference mBrightnessSliderPref;
    private SwitchPreferenceCompat mToysSwitchPref;
    private GlyphToysCarouselPreference mToysCarouselPref;
    private View mToysCarouselContent;
    private FooterPreference mToysReorderInfoPref;
    private ListPreference mTimeoutPref;
    private SwitchPreferenceCompat mFlipToGlyphPref;
    private SwitchPreferenceCompat mBedtimeSchedulePref;

    private GlyphMatrixPreviewView mPreviewView;
    private RecyclerView mToysRecyclerView;
    private TextView mSelectedToyTitleText;
    private TextView mSelectedToyDescText;
    private View mToysEmptyCard;
    private GlyphToysAdapter mToysAdapter;
    private ComponentName mPreviewToyComponent;

    private final List<GlyphToyInfo> mToyList = new ArrayList<>();
    private GlyphToyDatabaseHelper mDbHelper;
    private AlwaysOnToyController mAlwaysOnToyController;
    private CallPreferencesController mCallPreferencesController;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mToyScanExecutor = Executors.newSingleThreadExecutor();
    private int mToyScanGeneration;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView(), 24, 0);
    }

    private final BroadcastReceiver mToyChangedReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Constants.ACTION_TOY_CHANGED.equals(intent.getAction())) {
                String pkg = intent.getStringExtra("package");
                String svc = intent.getStringExtra("service");
                if (pkg != null && svc != null) {
                    ComponentName comp = new ComponentName(pkg, svc);
                    if (mToysAdapter != null) {
                        mToysAdapter.setSelectedComponent(comp);
                    }
                    for (int i = 0; i < mToyList.size(); i++) {
                        GlyphToyInfo toy = mToyList.get(i);
                        if (comp.equals(toy.getComponent())) {
                            updateSelectedToyText(toy);
                            if (mToysRecyclerView != null) {
                                mToysRecyclerView.scrollToPosition(i);
                            }
                            break;
                        }
                    }
                    syncPreviewState();
                }
            }
        }
    };

    private void updateSelectedToyText(GlyphToyInfo sel) {
        if (mToysReorderInfoPref != null) {
            mToysReorderInfoPref.setVisible(isCarouselInteractive() && sel != null);
        }
        if (mSelectedToyDescText == null) return;
        if (sel != null) {
            if (mSelectedToyTitleText != null) {
                mSelectedToyTitleText.setText(sel.getTitle());
                mSelectedToyTitleText.setVisibility(View.VISIBLE);
            }
            String summary = (sel.getSummary() != null && !sel.getSummary().isEmpty())
                    ? sel.getSummary() : "";
            mSelectedToyDescText.setText(summary);
            mSelectedToyDescText.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
        } else {
            if (mSelectedToyTitleText != null) {
                mSelectedToyTitleText.setVisibility(View.GONE);
            }
            mSelectedToyDescText.setVisibility(View.VISIBLE);
            mSelectedToyDescText.setText(R.string.glyph_toys_section_desc);
        }
    }

    private GlyphToyInfo getSelectedToy() {
        for (GlyphToyInfo t : mToyList) {
            if (t.isSelected()) return t;
        }
        return null;
    }

    private boolean isGlyphToysEnabled() {
        return Settings.Secure.getInt(requireContext().getContentResolver(),
                Constants.GLYPH_TOYS_ENABLED, 1) == 1;
    }

    private boolean isGlyphMatrixEnabled() {
        return Settings.Global.getInt(requireContext().getContentResolver(),
                Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
    }

    private boolean hasAnyActiveToy() {
        for (GlyphToyInfo t : mToyList) {
            if (t.isActive()) return true;
        }
        return false;
    }

    private boolean isCarouselInteractive() {
        return isGlyphMatrixEnabled()
                && (mToyList.isEmpty() || !hasAnyActiveToy() || isGlyphToysEnabled());
    }

    private void applyToysEnabledState() {
        boolean hasActive = hasAnyActiveToy();
        boolean toysEnabled = isGlyphToysEnabled();
        boolean matrixEnabled = isGlyphMatrixEnabled();
        boolean carouselInteractive = matrixEnabled && (mToyList.isEmpty()
                || !hasActive || toysEnabled);
        if (mToysSwitchPref != null) {
            mToysSwitchPref.setEnabled(matrixEnabled && hasActive);
            mToysSwitchPref.setChecked(hasActive && toysEnabled);
        }
        if (mToysCarouselPref != null) {
            mToysCarouselPref.setEnabled(carouselInteractive);
        }
        if (mToysCarouselContent != null) {
            mToysCarouselContent.setAlpha(carouselInteractive ? 1.0f : 0.38f);
        }
        if (mToysAdapter != null) {
            mToysAdapter.setToysEnabled(carouselInteractive);
        }
        updateSelectedToyText(getSelectedToy());
        syncPreviewState();
    }

    private void selectFirstActiveToy() {
        GlyphToyInfo firstActive = null;
        for (GlyphToyInfo toy : mToyList) {
            if (toy.isActive()) {
                firstActive = toy;
                break;
            }
        }
        for (GlyphToyInfo toy : mToyList) {
            toy.setSelected(toy.equals(firstActive));
        }
        if (mToysAdapter != null) {
            mToysAdapter.notifyDataSetChanged();
        }
        Settings.Secure.putString(requireContext().getContentResolver(),
                Constants.GLYPH_SELECTED_TOY,
                firstActive != null ? firstActive.getComponent().flattenToString() : "");
    }

    private void syncPreviewState() {
        if (mPreviewView == null) return;

        GlyphToyInfo selectedToy = isGlyphToysEnabled() ? getSelectedToy() : null;
        if (selectedToy == null) {
            if (mPreviewToyComponent != null) mPreviewView.clear();
            mPreviewToyComponent = null;
            return;
        }
        if (selectedToy.getComponent().equals(mPreviewToyComponent)) return;

        int currentBrightness = Settings.Secure.getInt(requireContext().getContentResolver(),
                Constants.GLYPH_MATRIX_BRIGHTNESS, Constants.MAX_BRIGHTNESS_4095);
        mPreviewView.setMasterBrightness(currentBrightness);
        mPreviewView.setMetadataArtworkPreview(selectedToy.getPreviewDrawable());
        mPreviewToyComponent = selectedToy.getComponent();
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_matrix_preferences, rootKey);
        mDbHelper = GlyphToyDatabaseHelper.getInstance(requireContext());
        mCallPreferencesController = new CallPreferencesController(this);

        setupPreferences();
        loadSettings();
    }

    private void setupPreferences() {
        mMainSwitchPref = findPreference(Constants.KEY_GLYPH_MATRIX_MAIN_SWITCH);
        if (mMainSwitchPref != null) {
            mMainSwitchPref.addOnSwitchChangeListener((switchView, isChecked) -> {
                Settings.Global.putInt(requireContext().getContentResolver(),
                        Constants.GLYPH_MATRIX_ENABLE, isChecked ? 1 : 0);
                GlyphPreferenceUtils.setPreferencesAfterEnabled(this,
                        Constants.KEY_GLYPH_MATRIX_MAIN_SWITCH, isChecked);
                GlyphService mainSwitchService = GlyphService.getInstance();
                if (mainSwitchService != null) {
                    mainSwitchService.updateSettings();
                }
                if (mPreviewView != null) {
                    mPreviewView.setMatrixEnabled(isChecked);
                }
                if (mBrightnessSliderPref != null) {
                    boolean autoBrightness = Settings.Secure.getInt(requireContext().getContentResolver(),
                            Constants.AUTO_BRIGHTNESS_ENABLED, 0) == 1;
                    mBrightnessSliderPref.setEnabled(isChecked && !autoBrightness);
                }
                if (!isChecked && GlyphService.getInstance() != null) {
                    GlyphService.getInstance().turnOffMatrix();
                }
                GlyphNotificationService.refresh(requireContext());
                applyToysEnabledState();
            });
        }

        mPreviewPref = findPreference(Constants.PREF_GLYPH_PREVIEW);
        if (mPreviewPref != null) {
            mPreviewView = mPreviewPref.findViewById(R.id.glyph_matrix_preview);
        }

        mBrightnessSliderPref = findPreference(Constants.KEY_GLYPH_MATRIX_BRIGHTNESS);
        if (mBrightnessSliderPref != null) {
            mBrightnessSliderPref.setMin(0);
            mBrightnessSliderPref.setMax(100);
            mBrightnessSliderPref.setUpdatesContinuously(true);
            mBrightnessSliderPref.setExtraChangeListener((slider, value, fromUser) -> {
                int progress = (int) value;
                int hwBrightness = (int) Math.round(progress * 40.95);
                Settings.Secure.putInt(requireContext().getContentResolver(),
                        Constants.GLYPH_MATRIX_BRIGHTNESS, hwBrightness);
                GlyphService service = GlyphService.getInstance();
                if (service != null) {
                    service.updateSettings();
                }
                if (mPreviewView != null) mPreviewView.setMasterBrightness(hwBrightness);
                if (fromUser && mMainSwitchPref != null && mMainSwitchPref.isChecked()) {
                    if (mPreviewView != null) mPreviewView.showBrightnessFeedback();
                    if (service != null) service.showBrightnessFeedback();
                }
            });
        }

        mToysSwitchPref = findPreference(Constants.GLYPH_TOYS_ENABLED);
        if (mToysSwitchPref != null) {
            mToysSwitchPref.setOnPreferenceChangeListener((preference, newValue) -> {
                if (!hasAnyActiveToy()) return false;
                boolean toysEnabled = (Boolean) newValue;
                Settings.Secure.putInt(requireContext().getContentResolver(),
                        Constants.GLYPH_TOYS_ENABLED, toysEnabled ? 1 : 0);
                if (toysEnabled && getSelectedToy() == null) {
                    selectFirstActiveToy();
                }
                applyToysEnabledState();
                GlyphService service = GlyphService.getInstance();
                if (service != null && service.getTouchButtonManager() != null) {
                    service.getTouchButtonManager().refreshActiveToys();
                }
                return true;
            });
        }

        mToysCarouselPref = findPreference(KEY_PREF_GLYPH_TOYS_CAROUSEL);
        if (mToysCarouselPref != null) {
            mToysCarouselContent = mToysCarouselPref.findViewById(R.id.toys_carousel_content);
            mToysRecyclerView = mToysCarouselPref.findViewById(R.id.toys_recycler_view);
            mSelectedToyTitleText = mToysCarouselPref.findViewById(R.id.selected_toy_title);
            mSelectedToyDescText = mToysCarouselPref.findViewById(R.id.selected_toy_description);
            mToysEmptyCard = mToysCarouselPref.findViewById(R.id.toys_empty_card);

            if (mToysRecyclerView != null) {
                mToysRecyclerView.setLayoutManager(new LinearLayoutManager(
                        requireContext(), LinearLayoutManager.HORIZONTAL, false));
                mToysRecyclerView.setNestedScrollingEnabled(false);
                mToysRecyclerView.setHasFixedSize(true);
                mToysRecyclerView.setItemViewCacheSize(16);
                DefaultItemAnimator itemAnimator = new DefaultItemAnimator();
                itemAnimator.setSupportsChangeAnimations(false);
                mToysRecyclerView.setItemAnimator(itemAnimator);
                mToysAdapter = new GlyphToysAdapter(mToyList, this);
                mToysRecyclerView.setAdapter(mToysAdapter);
                mToysRecyclerView.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
                    @Override
                    public boolean onInterceptTouchEvent(@NonNull RecyclerView rv,
                                                         @NonNull MotionEvent e) {
                        return !isCarouselInteractive();
                    }
                });
                mToysAdapter.createItemTouchHelper().attachToRecyclerView(mToysRecyclerView);
            }
        }

        mToysReorderInfoPref = findPreference(KEY_PREF_GLYPH_TOYS_REORDER_INFO);
        if (mToysReorderInfoPref != null) {
            mToysReorderInfoPref.setVisible(false);
        }

        mTimeoutPref = findPreference(Constants.KEY_GLYPH_TOYS_TIMEOUT);
        if (mTimeoutPref != null) {
            mTimeoutPref.setOnPreferenceChangeListener((preference, newValue) -> {
                try {
                    int sec = Integer.parseInt((String) newValue);
                    Settings.Secure.putInt(requireContext().getContentResolver(),
                            Constants.GLYPH_MATRIX_TIMEOUT, sec);
                    if (GlyphService.getInstance() != null) {
                        GlyphService.getInstance().updateSettings();
                        GlyphService.getInstance().startToyTimeout();
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Failed to save timeout: " + e.getMessage());
                }
                return true;
            });
        }

        AlwaysOnToyPreference alwaysOnToyPref = findPreference(Constants.GLYPH_ALWAYS_ON_TOY);
        mAlwaysOnToyController = new AlwaysOnToyController(mDbHelper, alwaysOnToyPref);

        mFlipToGlyphPref = findPreference(Constants.FLIP_TO_GLYPH);
        if (mFlipToGlyphPref != null) {
            mFlipToGlyphPref.setOnPreferenceChangeListener((preference, newValue) -> {
                Settings.Secure.putInt(requireContext().getContentResolver(),
                        Constants.FLIP_TO_GLYPH, ((Boolean) newValue) ? 1 : 0);
                return true;
            });
        }

        mBedtimeSchedulePref = findPreference(Constants.BEDTIME_SCHEDULE);
        if (mBedtimeSchedulePref != null) {
            mBedtimeSchedulePref.setOnPreferenceChangeListener((preference, newValue) -> {
                Settings.Secure.putInt(requireContext().getContentResolver(),
                        Constants.BEDTIME_SCHEDULE, ((Boolean) newValue) ? 1 : 0);
                return true;
            });
        }

        Preference notifications = findPreference(KEY_GLYPH_NOTIFICATIONS);
        if (notifications != null) {
            notifications.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), NotificationsActivity.class)
                        .putExtra(Constants.EXTRA_SCREEN, Constants.SCREEN_NOTIFICATIONS));
                return true;
            });
        }
        Preference essentialNotifications = findPreference(KEY_GLYPH_ESSENTIAL_NOTIFICATIONS);
        if (essentialNotifications != null) {
            essentialNotifications.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), EssentialNotificationActivity.class));
                return true;
            });
        }
        GlyphPreferenceUtils.bindPrimarySwitch(this, Constants.NOTIFICATION_ANIMATIONS_ENABLED,
                true, enabled -> GlyphNotificationService.refresh(requireContext()));
        GlyphPreferenceUtils.bindPrimarySwitch(this, Constants.ESSENTIAL_NOTIFICATIONS_ENABLED,
                false, enabled -> GlyphNotificationService.refresh(requireContext()));
        GlyphPreferenceUtils.bindSwitch(this, Constants.PROGRESS_ENABLED, true, false,
                enabled -> GlyphNotificationService.refresh(requireContext()));
        GlyphPreferenceUtils.bindSwitch(this, Constants.CALL_ANIMATIONS_ENABLED,
                true, true, mCallPreferencesController::applyEnabled);
        mCallPreferencesController.setup();

        // Animation import preference
        Preference importPreference = findPreference(Constants.KEY_ANIM_IMPORT);
        if (importPreference != null) {
            importPreference.setSummary(R.string.glyph_anim_import_prompt);
            importPreference.setOnPreferenceClickListener(p -> {
                openComposerPicker();
                return true;
            });
        }

        for (String key : FEATURE_TOGGLE_KEYS) {
            SwitchPreferenceCompat feature = findPreference(key);
            if (feature != null) {
                feature.setChecked(Settings.Secure.getInt(requireContext().getContentResolver(),
                        key, getFeatureDefaultValue(key)) == 1);
                feature.setOnPreferenceChangeListener((preference, newValue) -> {
                    Settings.Secure.putInt(requireContext().getContentResolver(), key,
                            ((Boolean) newValue) ? 1 : 0);
                    if (Constants.TIMER_ENABLED.equals(key)) {
                        GlyphNotificationService.refresh(requireContext());
                    }
                    return true;
                });
            }
        }
        SwitchPreferenceCompat autoBrightness = findPreference(Constants.AUTO_BRIGHTNESS_ENABLED);
        if (autoBrightness != null) {
            autoBrightness.setChecked(Settings.Secure.getInt(requireContext().getContentResolver(),
                    Constants.AUTO_BRIGHTNESS_ENABLED, 0) == 1);
            autoBrightness.setOnPreferenceChangeListener((preference, newValue) -> {
                boolean automatic = (Boolean) newValue;
                Settings.Secure.putInt(requireContext().getContentResolver(),
                        Constants.AUTO_BRIGHTNESS_ENABLED, automatic ? 1 : 0);
                if (mBrightnessSliderPref != null) {
                    mBrightnessSliderPref.setEnabled(!automatic && mMainSwitchPref != null
                            && mMainSwitchPref.isChecked());
                }
                return true;
            });
        }
    }

    private void loadSettings() {
        boolean enabled = Settings.Global.getInt(requireContext().getContentResolver(),
                Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
        if (mMainSwitchPref != null) {
            mMainSwitchPref.setChecked(enabled);
            GlyphPreferenceUtils.setPreferencesAfterEnabled(this,
                    Constants.KEY_GLYPH_MATRIX_MAIN_SWITCH, enabled);
        }
        if (mPreviewView != null) {
            mPreviewView.setMatrixEnabled(enabled);
        }
        if (mBrightnessSliderPref != null) {
            boolean autoBrightness = Settings.Secure.getInt(requireContext().getContentResolver(),
                    Constants.AUTO_BRIGHTNESS_ENABLED, 0) == 1;
            mBrightnessSliderPref.setEnabled(enabled && !autoBrightness);
            int hwBrightness = Settings.Secure.getInt(requireContext().getContentResolver(),
                    Constants.GLYPH_MATRIX_BRIGHTNESS, Constants.MAX_BRIGHTNESS_4095);
            int percent = Math.min(100, Math.max(0, (int) Math.round(hwBrightness / 40.95)));
            mBrightnessSliderPref.setValue(percent);
            if (mPreviewView != null) {
                mPreviewView.setMasterBrightness(hwBrightness);
            }
        }

        if (mToysSwitchPref != null) {
            mToysSwitchPref.setChecked(isGlyphToysEnabled());
        }
        if (!mToyList.isEmpty()) {
            applyToysEnabledState();
        }

        if (mTimeoutPref != null) {
            int timeoutSec = Settings.Secure.getInt(requireContext().getContentResolver(),
                    Constants.GLYPH_MATRIX_TIMEOUT, 120);
            mTimeoutPref.setValue(String.valueOf(timeoutSec));
        }

        if (mFlipToGlyphPref != null) {
            mFlipToGlyphPref.setChecked(Settings.Secure.getInt(requireContext().getContentResolver(),
                    Constants.FLIP_TO_GLYPH, 0) == 1);
        }

        if (mBedtimeSchedulePref != null) {
            mBedtimeSchedulePref.setChecked(Settings.Secure.getInt(requireContext().getContentResolver(),
                    Constants.BEDTIME_SCHEDULE, 0) == 1);
        }

        for (String key : FEATURE_TOGGLE_KEYS) {
            SwitchPreferenceCompat feature = findPreference(key);
            if (feature != null) {
                feature.setChecked(Settings.Secure.getInt(requireContext().getContentResolver(),
                        key, getFeatureDefaultValue(key)) == 1);
            }
        }
        SwitchPreferenceCompat autoBrightness = findPreference(Constants.AUTO_BRIGHTNESS_ENABLED);
        if (autoBrightness != null) {
            autoBrightness.setChecked(Settings.Secure.getInt(requireContext().getContentResolver(),
                    Constants.AUTO_BRIGHTNESS_ENABLED, 0) == 1);
        }
        SwitchPreferenceCompat callAnimations = findPreference(Constants.CALL_ANIMATIONS_ENABLED);
        if (callAnimations != null) {
            boolean callEnabled = Settings.Secure.getInt(requireContext().getContentResolver(),
                    Constants.CALL_ANIMATIONS_ENABLED, 1) == 1;
            callAnimations.setChecked(callEnabled);
            mCallPreferencesController.applyEnabled(callEnabled);
        }
    }

    private static int getFeatureDefaultValue(String key) {
        return (Constants.TIMER_ENABLED.equals(key)
                || Constants.RECORDING_LED_ENABLED.equals(key)
                || Constants.CALL_ANIMATIONS_ENABLED.equals(key)) ? 1 : 0;
    }

    private void scanGlyphToys() {
        if (!isAdded()) return;
        Context appContext = requireContext().getApplicationContext();
        int generation = ++mToyScanGeneration;
        mToyScanExecutor.execute(() -> {
            List<GlyphToyInfo> scannedToys = GlyphToyScanner.scanInstalledToys(appContext, mDbHelper);
            mMainHandler.post(() -> {
                if (!isAdded() || generation != mToyScanGeneration) return;
                applyToyScanResults(scannedToys);
            });
        });
    }

    private void applyToyScanResults(List<GlyphToyInfo> scannedToys) {
        mToyList.clear();
        mToyList.addAll(scannedToys);
        if (mToysAdapter != null) {
            mToysAdapter.notifyDataSetChanged();
        }
        if (mToyList.isEmpty()) {
            if (mToysEmptyCard != null) mToysEmptyCard.setVisibility(View.VISIBLE);
            if (mToysRecyclerView != null) mToysRecyclerView.setVisibility(View.GONE);
        } else {
            if (mToysEmptyCard != null) mToysEmptyCard.setVisibility(View.GONE);
            if (mToysRecyclerView != null) mToysRecyclerView.setVisibility(View.VISIBLE);

            if (!hasAnyActiveToy() && isGlyphToysEnabled()) {
                Settings.Secure.putInt(requireContext().getContentResolver(),
                        Constants.GLYPH_TOYS_ENABLED, 0);
            }

            GlyphToyInfo sel = getSelectedToy();
            if (sel != null && mToysRecyclerView != null) {
                int idx = mToyList.indexOf(sel);
                if (idx >= 0) {
                    mToysRecyclerView.scrollToPosition(idx);
                }
            }
        }
        if (mAlwaysOnToyController != null) {
            mAlwaysOnToyController.updateOptions(requireContext(), mToyList);
        }
        applyToysEnabledState();
    }

    @Override
    public void onToySelected(GlyphToyInfo toy) {
        if (!isCarouselInteractive() || !hasAnyActiveToy()) return;
        for (GlyphToyInfo t : mToyList) {
            t.setSelected(t.equals(toy));
        }
        if (mToysAdapter != null) {
            mToysAdapter.notifyDataSetChanged();
        }
        updateSelectedToyText(toy);

        Settings.Secure.putString(requireContext().getContentResolver(),
                Constants.GLYPH_SELECTED_TOY,
                toy.getComponent().flattenToString());

        GlyphService service = GlyphService.getInstance();
        if (service != null && service.getTouchButtonManager() != null) {
            service.getTouchButtonManager().selectToy(toy.toActiveToy());
        }
        syncPreviewState();
    }

    @Override
    public void onToyActiveToggled(GlyphToyInfo toy, boolean active) {
        if (!isCarouselInteractive()) return;
        boolean hadActiveBefore = hasAnyActiveToy();
        toy.setActive(active);
        mDbHelper.setToyActive(toy.getPackageName(), toy.getServiceName(), active);
        boolean hasActiveNow = hasAnyActiveToy();
        if (!hasActiveNow) {
            for (GlyphToyInfo t : mToyList) {
                t.setSelected(false);
            }
            Settings.Secure.putString(requireContext().getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY, "");
            Settings.Secure.putInt(requireContext().getContentResolver(),
                    Constants.GLYPH_TOYS_ENABLED, 0);
        } else if (!hadActiveBefore && active) {
            Settings.Secure.putInt(requireContext().getContentResolver(),
                    Constants.GLYPH_TOYS_ENABLED, 1);
            for (GlyphToyInfo t : mToyList) {
                t.setSelected(t.equals(toy));
            }
            Settings.Secure.putString(requireContext().getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY,
                    toy.getComponent().flattenToString());
        } else if (!active && toy.isSelected()) {
            toy.setSelected(false);
            GlyphToyInfo newSelected = null;
            for (GlyphToyInfo t : mToyList) {
                if (t.isActive()) {
                    t.setSelected(true);
                    newSelected = t;
                    break;
                }
            }
            Settings.Secure.putString(requireContext().getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY,
                    newSelected != null ? newSelected.getComponent().flattenToString() : "");
        }
        if (mToysAdapter != null) {
            mToysAdapter.notifyDataSetChanged();
        }
        onToyOrderChanged();
        applyToysEnabledState();
    }

    @Override
    public void onToyOrderChanged() {
        List<ComponentName> orderedComponents = new ArrayList<>(mToyList.size());
        for (GlyphToyInfo toy : mToyList) {
            orderedComponents.add(toy.getComponent());
        }
        mDbHelper.setToyOrder(orderedComponents);
        GlyphService service = GlyphService.getInstance();
        if (service != null && service.getTouchButtonManager() != null) {
            service.getTouchButtonManager().refreshActiveToys();
        }
        if (mAlwaysOnToyController != null) {
            mAlwaysOnToyController.updateOptions(requireContext(), mToyList);
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_COMPOSER && resultCode == Activity.RESULT_OK
                && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                String name = GlyphPreferenceUtils.queryDisplayName(
                        requireContext(), uri, "Glyph animation");
                GlyphComposerFile.writeMatrixAnimation(requireContext(), uri, name);
                Toast.makeText(requireContext(), R.string.glyph_anim_import_success, Toast.LENGTH_SHORT).show();
                mCallPreferencesController.setup();
            } catch (IllegalArgumentException e) {
                Toast.makeText(requireContext(), R.string.glyph_anim_import_not_matrix, Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(requireContext(), R.string.glyph_anim_import_failed, Toast.LENGTH_LONG).show();
            }
        }
    }

    private void openComposerPicker() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        // Use content sniffing in GlyphComposerFile. Providers may label OGG
        // compositions as audio/vorbis or application/octet-stream.
        pick.setType("*/*");
        startActivityForResult(pick, REQUEST_COMPOSER);
    }

    @Override
    public void onResume() {
        super.onResume();
        IntentFilter toyFilter = new IntentFilter(Constants.ACTION_TOY_CHANGED);
        requireContext().registerReceiver(mToyChangedReceiver, toyFilter, Context.RECEIVER_NOT_EXPORTED);

        mCallPreferencesController.startListening();
        if (mFirstResume) {
            mFirstResume = false;
        } else {
            loadSettings();
            mCallPreferencesController.setup();
        }
        scanGlyphToys();
        syncPreviewState();
    }

    @Override
    public void onPause() {
        mCallPreferencesController.stopListening();
        super.onPause();
        try {
            requireContext().unregisterReceiver(mToyChangedReceiver);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        mMainHandler.removeCallbacksAndMessages(null);
        mToyScanExecutor.shutdownNow();
        super.onDestroy();
    }
}
