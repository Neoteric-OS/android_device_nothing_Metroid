/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.settingslib.widget.FooterPreference;
import com.android.settingslib.widget.LayoutPreference;
import com.android.settingslib.widget.MainSwitchPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;
import com.android.settingslib.widget.SliderPreference;


import com.nothing.thirdparty.CallsActivity;
import com.nothing.thirdparty.BootReceiver;
import com.nothing.thirdparty.EssentialNotificationActivity;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.manager.GlyphTouchButtonManager;
import com.nothing.thirdparty.NotificationsActivity;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.adapter.GlyphToysAdapter;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.db.GlyphToyDatabaseHelper;
import com.nothing.thirdparty.model.GlyphToyInfo;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.ui.GlyphToysCarouselPreference;
import com.nothing.thirdparty.utils.GlyphComposerFile;
import com.nothing.thirdparty.utils.GlyphPreferenceUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * M3 Expressive Settings Fragment for Glyph Matrix.
 */
public class GlyphMatrixSettingsFragment extends SettingsBasePreferenceFragment
        implements GlyphToysAdapter.OnToyActionListener {

    private static final String TAG = "GlyphMatrixSettings";

    // Preference keys used by this fragment only
    private static final String KEY_PREF_GLYPH_TOYS_CAROUSEL = "pref_glyph_toys_carousel";
    private static final String KEY_PREF_GLYPH_TOYS_REORDER_INFO = "pref_glyph_toys_reorder_info";
    private static final String KEY_GLYPH_NOTIFICATIONS = Constants.NOTIFICATION_ANIMATIONS_ENABLED;
    private static final String KEY_GLYPH_ESSENTIAL_NOTIFICATIONS = Constants.ESSENTIAL_NOTIFICATIONS_ENABLED;
    private static final String KEY_CALL_SIM_PREFIX = "glyph_call_sim_";
    private static final int REQUEST_COMPOSER = 4201;

    private int mPendingCallSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;

    private MainSwitchPreference mMainSwitchPref;
    private LayoutPreference mPreviewPref;
    private SliderPreference mBrightnessSliderPref;
    private SwitchPreferenceCompat mToysSwitchPref;
    private GlyphToysCarouselPreference mToysCarouselPref;
    private View mToysCarouselContent;
    private FooterPreference mToysReorderInfoPref;
    private ListPreference mTimeoutPref;
    private Preference mAlwaysOnToyPref;
    private String mSelectedAlwaysOnToy = "";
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
    private final List<CharSequence> mAlwaysOnToyEntries = new ArrayList<>();
    private final List<String> mAlwaysOnToyValues = new ArrayList<>();
    private final List<Drawable> mAlwaysOnToyIcons = new ArrayList<>();
    private GlyphToyDatabaseHelper mDbHelper;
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
                    for (GlyphToyInfo toy : mToyList) {
                        boolean isMatch = comp.equals(toy.getComponent());
                        if (isMatch) {
                            updateSelectedToyText(toy);
                            int idx = mToyList.indexOf(toy);
                            if (idx >= 0 && mToysRecyclerView != null) {
                                mToysRecyclerView.scrollToPosition(idx);
                            }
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
            if (t.isSelected()) {
                return t;
            }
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
            if (t.isActive()) {
                return true;
            }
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

        setupPreferences();
        loadSettings();
    }

    private void setupPreferences() {
        // Main Switch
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
                if (!isChecked) {
                    if (GlyphService.getInstance() != null) {
                        GlyphService.getInstance().turnOffMatrix();
                    }
                }
                GlyphNotificationService.refresh(requireContext());
                applyToysEnabledState();
            });
        }

        // Preview Layout
        mPreviewPref = findPreference(Constants.PREF_GLYPH_PREVIEW);
        if (mPreviewPref != null) {
            mPreviewView = mPreviewPref.findViewById(R.id.glyph_matrix_preview);
        }

        // M3E Brightness SliderPreference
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
                        if (service != null) {
                            service.showBrightnessFeedback();
                        }
                    }
                });
            }

        // Glyph Toys Switch
        mToysSwitchPref = findPreference(Constants.GLYPH_TOYS_ENABLED);
        if (mToysSwitchPref != null) {
            mToysSwitchPref.setOnPreferenceChangeListener((preference, newValue) -> {
                if (!hasAnyActiveToy()) {
                    return false;
                }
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

        // Toys Carousel Layout
        mToysCarouselPref = findPreference(KEY_PREF_GLYPH_TOYS_CAROUSEL);
        if (mToysCarouselPref != null) {
            mToysCarouselContent = mToysCarouselPref.findViewById(R.id.toys_carousel_content);
            mToysRecyclerView = mToysCarouselPref.findViewById(R.id.toys_recycler_view);
            mSelectedToyTitleText = mToysCarouselPref.findViewById(R.id.selected_toy_title);
            mSelectedToyDescText = mToysCarouselPref.findViewById(R.id.selected_toy_description);
            mToysEmptyCard = mToysCarouselPref.findViewById(R.id.toys_empty_card);

            if (mToysRecyclerView != null) {
                mToysRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
                mToysRecyclerView.setNestedScrollingEnabled(false);
                mToysRecyclerView.setHasFixedSize(true);
                mToysRecyclerView.setItemViewCacheSize(16);
                DefaultItemAnimator itemAnimator = new DefaultItemAnimator();
                itemAnimator.setSupportsChangeAnimations(false);
                mToysRecyclerView.setItemAnimator(itemAnimator);
                mToysAdapter = new GlyphToysAdapter(requireContext(), mToyList, this);
                mToysRecyclerView.setAdapter(mToysAdapter);
                // Block carousel scroll/click/drag only when active toys exist and switch is off.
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

        // Toys Timeout ListPreference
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

        // Always On Toy Preference
        mAlwaysOnToyPref = findPreference(Constants.GLYPH_ALWAYS_ON_TOY);
        if (mAlwaysOnToyPref != null) {
            mAlwaysOnToyPref.setOnPreferenceClickListener(preference -> {
                showAlwaysOnToyDialog();
                return true;
            });
        }

        // Flip to Glyph & Bedtime switches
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
                true, enabled -> {
                    GlyphNotificationService.refresh(requireContext());
                });
        GlyphPreferenceUtils.bindPrimarySwitch(this, Constants.ESSENTIAL_NOTIFICATIONS_ENABLED,
                false, enabled -> {
                    GlyphNotificationService.refresh(requireContext());
                });
        GlyphPreferenceUtils.bindSwitch(this, Constants.PROGRESS_ENABLED, true, false, enabled -> {
            GlyphNotificationService.refresh(requireContext());
        });
        GlyphPreferenceUtils.bindSwitch(this, Constants.CALL_ANIMATIONS_ENABLED,
                false, true, this::applyCallAnimationPreferencesEnabled);
        setupCallPreferences();

        for (String key : new String[]{Constants.TIMER_ENABLED, Constants.CHARGING_ENABLED, Constants.POWERSHARE_ENABLED,
                Constants.VOLUME_INDICATOR_ENABLED, Constants.MUSIC_VISUALIZER_ENABLED,
                Constants.RECORDING_LED_ENABLED, Constants.AUTO_BRIGHTNESS_ENABLED}) {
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
                boolean toysEnabled = isGlyphToysEnabled();
                mToysSwitchPref.setChecked(toysEnabled);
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
                boolean flip = Settings.Secure.getInt(requireContext().getContentResolver(),
                        Constants.FLIP_TO_GLYPH, 0) == 1;
                mFlipToGlyphPref.setChecked(flip);
            }

            if (mBedtimeSchedulePref != null) {
                boolean bedtime = Settings.Secure.getInt(requireContext().getContentResolver(),
                        Constants.BEDTIME_SCHEDULE, 0) == 1;
                mBedtimeSchedulePref.setChecked(bedtime);
            }

            for (String key : new String[]{Constants.TIMER_ENABLED, Constants.CHARGING_ENABLED, Constants.POWERSHARE_ENABLED, Constants.CALL_ANIMATIONS_ENABLED,
                    Constants.VOLUME_INDICATOR_ENABLED, Constants.MUSIC_VISUALIZER_ENABLED,
                    Constants.RECORDING_LED_ENABLED, Constants.AUTO_BRIGHTNESS_ENABLED}) {
                SwitchPreferenceCompat feature = findPreference(key);
                if (feature != null) {
                    feature.setChecked(Settings.Secure.getInt(requireContext().getContentResolver(),
                            key, getFeatureDefaultValue(key)) == 1);
                }
            }
            SwitchPreferenceCompat callAnimations = findPreference(
                    Constants.CALL_ANIMATIONS_ENABLED);
            if (callAnimations != null) {
                applyCallAnimationPreferencesEnabled(callAnimations.isChecked());
            }
        }

    private static int getFeatureDefaultValue(String key) {
        return (Constants.TIMER_ENABLED.equals(key)
                || Constants.RECORDING_LED_ENABLED.equals(key)
                || Constants.CALL_ANIMATIONS_ENABLED.equals(key)) ? 1 : 0;
    }

    private void applyAlwaysOnToySelection(String selectedComponent) {
        ComponentName selectedToy = ComponentName.unflattenFromString(selectedComponent);
        boolean hasSelection = selectedToy != null;
        String persisted = hasSelection ? selectedComponent : "";
        mSelectedAlwaysOnToy = persisted;
        mDbHelper.setAodToyActive(
                hasSelection ? selectedToy.getPackageName() : null,
                hasSelection ? selectedToy.getClassName() : null,
                hasSelection);
        Settings.Secure.putString(requireContext().getContentResolver(),
                Constants.GLYPH_ALWAYS_ON_TOY, persisted);
        updateAlwaysOnToySummary();
    }

    private void updateAlwaysOnToySummary() {
        if (mAlwaysOnToyPref == null) return;
        int index = mAlwaysOnToyValues.indexOf(mSelectedAlwaysOnToy);
        if (index >= 0 && index < mAlwaysOnToyEntries.size()) {
            mAlwaysOnToyPref.setSummary(mAlwaysOnToyEntries.get(index));
        } else {
            mAlwaysOnToyPref.setSummary(R.string.always_on_toy_summary_none);
        }
    }

    private void showAlwaysOnToyDialog() {
        if (mAlwaysOnToyPref == null || mAlwaysOnToyEntries.isEmpty()) return;
        String selectedValue = mSelectedAlwaysOnToy == null ? "" : mSelectedAlwaysOnToy;

        LayoutInflater inflater = LayoutInflater.from(requireContext());
        ArrayAdapter<CharSequence> adapter = new ArrayAdapter<CharSequence>(
                requireContext(), R.layout.item_icon_picker_row, mAlwaysOnToyEntries) {
            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                View row = convertView != null
                        ? convertView
                        : inflater.inflate(R.layout.item_icon_picker_row, parent, false);
                ImageView iconView = row.findViewById(R.id.picker_icon);
                TextView titleView = row.findViewById(R.id.picker_title);

                titleView.setText(mAlwaysOnToyEntries.get(position));
                Drawable icon = position < mAlwaysOnToyIcons.size()
                        ? mAlwaysOnToyIcons.get(position) : null;
                if (icon != null) {
                    iconView.setImageDrawable(icon);
                } else {
                    iconView.setImageResource(R.drawable.ic_default_toy);
                }
                boolean isSelected = position < mAlwaysOnToyValues.size()
                        && selectedValue.equals(mAlwaysOnToyValues.get(position));
                iconView.setBackgroundResource(isSelected
                        ? R.drawable.bg_toy_selected_ring
                        : R.drawable.bg_toy_unselected);
                return row;
            }
        };

        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.always_on_toy_dialog_title)
                .setAdapter(adapter, (dialog, which) -> {
                    if (which >= 0 && which < mAlwaysOnToyValues.size()) {
                        applyAlwaysOnToySelection(mAlwaysOnToyValues.get(which));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void setupAlwaysOnToyPreference() {
        if (mAlwaysOnToyPref == null) return;

        mAlwaysOnToyEntries.clear();
        mAlwaysOnToyValues.clear();
        mAlwaysOnToyIcons.clear();

        int offIconSize = Math.max(96,
                Math.round(48f * getResources().getDisplayMetrics().density));
        mAlwaysOnToyEntries.add(getString(R.string.always_on_toy_summary_none));
        mAlwaysOnToyValues.add("");
        mAlwaysOnToyIcons.add(GlyphPreferenceUtils.renderMatrixIconDrawable(
                requireContext(), null, offIconSize));

        for (GlyphToyInfo toy : mToyList) {
            if (toy.hasAodSupport()) {
                Drawable icon = toy.getIcon() != null ? toy.getIcon() : toy.getPreviewDrawable();
                mAlwaysOnToyEntries.add(toy.getTitle());
                mAlwaysOnToyValues.add(toy.getComponent().flattenToString());
                mAlwaysOnToyIcons.add(icon);
            }
        }

        ComponentName activeAodToy = mDbHelper.getActiveAodToyComponent();
        String activeAodComponent = activeAodToy != null
                ? activeAodToy.flattenToString() : Settings.Secure.getString(
                        requireContext().getContentResolver(), Constants.GLYPH_ALWAYS_ON_TOY);

        if (activeAodComponent != null && !mAlwaysOnToyValues.contains(activeAodComponent)) {
            ComponentName parsed = ComponentName.unflattenFromString(activeAodComponent);
            if (parsed == null) {
                for (GlyphToyInfo toy : mToyList) {
                    if (toy.hasAodSupport() && toy.getPackageName().equals(activeAodComponent)) {
                        parsed = toy.getComponent();
                        break;
                    }
                }
                if (parsed != null) {
                    mDbHelper.setAodToyActive(parsed.getPackageName(), parsed.getClassName(), true);
                    activeAodComponent = parsed.flattenToString();
                    Settings.Secure.putString(requireContext().getContentResolver(),
                            Constants.GLYPH_ALWAYS_ON_TOY, activeAodComponent);
                }
            }
        }

        if (activeAodComponent != null && mAlwaysOnToyValues.contains(activeAodComponent)) {
            mSelectedAlwaysOnToy = activeAodComponent;
        } else {
            mSelectedAlwaysOnToy = "";
        }
        updateAlwaysOnToySummary();
    }

    private void scanGlyphToys() {
        if (!isAdded()) return;
        Context appContext = requireContext().getApplicationContext();
        int generation = ++mToyScanGeneration;
        mToyScanExecutor.execute(() -> {
            List<GlyphToyInfo> scannedToys = queryGlyphToys(appContext);
            mMainHandler.post(() -> {
                if (!isAdded() || generation != mToyScanGeneration) return;
                applyToyScanResults(scannedToys);
            });
        });
    }

    private List<GlyphToyInfo> queryGlyphToys(Context context) {
            List<GlyphToyInfo> scannedToys = new ArrayList<>();
            mDbHelper.syncInstalledToys();
            PackageManager pm = context.getPackageManager();
            Intent intent = new Intent(Constants.ACTION_GLYPH_TOY);
            List<ResolveInfo> resolveInfos = pm.queryIntentServices(intent, PackageManager.GET_META_DATA);
            String selectedStr = Settings.Secure.getString(context.getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY);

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
                        rasterizeToyIcon(context, icon), previewDrawable,
                        summary, longpress, aodSupport);
                toy.setActive(mDbHelper.isToyActive(si.packageName, si.name));
                toy.setSelected(component.flattenToString().equals(selectedStr));
                scannedToys.add(toy);
            }

            Map<String, Integer> orderMap = mDbHelper.getToyOrderMap();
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
        setupAlwaysOnToyPreference();
        applyToysEnabledState();
    }

    private static Drawable rasterizeToyIcon(Context context, Drawable icon) {
        if (icon == null || icon instanceof BitmapDrawable) return icon;
        int size = Math.max(96, Math.round(70f * context.getResources().getDisplayMetrics().density));
        Drawable copy = icon.getConstantState() != null
                ? icon.getConstantState().newDrawable().mutate() : icon.mutate();
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        copy.setBounds(0, 0, size, size);
        copy.draw(canvas);
        return new BitmapDrawable(context.getResources(), bitmap);
    }

    private Drawable loadToyPreviewDrawable(Resources resources, int imageRes) {
        try {
            return resources.getDrawable(imageRes, null).mutate();
        } catch (Exception ignored) {
            return null;
        }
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
            service.getTouchButtonManager().selectToy(
                    new GlyphTouchButtonManager.ActiveToy(
                            0,
                            toy.getPackageName(),
                            toy.getServiceName(),
                            0, 0,
                            toy.hasLongpress()
                    )
            );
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
        setupAlwaysOnToyPreference();
    }

    private void setupCallPreferences() {
        PreferenceCategory category = findPreference(Constants.KEY_CATEGORY_CALLS);
        if (category == null) return;

        List<SubscriptionInfo> active = new ArrayList<>();
        try {
            SubscriptionManager manager = requireContext().getSystemService(SubscriptionManager.class);
            List<SubscriptionInfo> infos = manager == null ? null : manager.getActiveSubscriptionInfoList();
            if (infos != null) active.addAll(infos);
        } catch (SecurityException ignored) { }

        Preference importPreference = findPreference(Constants.KEY_CALL_IMPORT);
        if (importPreference != null) {
            importPreference.setSummary(R.string.glyph_call_import_prompt);
            importPreference.setOnPreferenceClickListener(p -> {
                if (active.size() > 1) {
                    CharSequence[] simLabels = new CharSequence[active.size()];
                    for (int i = 0; i < active.size(); i++) {
                        SubscriptionInfo info = active.get(i);
                        simLabels[i] = getString(R.string.glyph_call_sim_title,
                                info.getSimSlotIndex() + 1, info.getCarrierName());
                    }
                    new AlertDialog.Builder(requireContext())
                            .setTitle(R.string.glyph_call_import_title)
                            .setItems(simLabels, (dialog, which) -> {
                                mPendingCallSubId = active.get(which).getSubscriptionId();
                                openComposerPicker();
                            }).show();
                } else {
                    mPendingCallSubId = active.isEmpty()
                            ? SubscriptionManager.getDefaultVoiceSubscriptionId()
                            : active.get(0).getSubscriptionId();
                    openComposerPicker();
                }
                return true;
            });
        }

        List<Preference> toRemove = new ArrayList<>();
        for (int i = 0; i < category.getPreferenceCount(); i++) {
            Preference existing = category.getPreference(i);
            if (existing.getKey() != null && existing.getKey().startsWith(KEY_CALL_SIM_PREFIX)) {
                toRemove.add(existing);
            }
        }
        for (Preference existing : toRemove) {
            category.removePreference(existing);
        }

        if (active.isEmpty()) {
            addSimPreference(category, SubscriptionManager.getDefaultVoiceSubscriptionId(), 1, "SIM");
        } else {
            for (SubscriptionInfo info : active) {
                CharSequence carrier = info.getCarrierName();
                addSimPreference(category, info.getSubscriptionId(), info.getSimSlotIndex() + 1,
                        carrier == null ? "SIM" : carrier.toString());
            }
        }
        SwitchPreferenceCompat callAnimations = findPreference(Constants.CALL_ANIMATIONS_ENABLED);
        applyCallAnimationPreferencesEnabled(callAnimations != null && callAnimations.isChecked());
    }

    private void applyCallAnimationPreferencesEnabled(boolean enabled) {
        Preference importPreference = findPreference(Constants.KEY_CALL_IMPORT);
        if (importPreference != null) importPreference.setEnabled(enabled);

        PreferenceCategory category = findPreference(Constants.KEY_CATEGORY_CALLS);
        if (category == null) return;
        for (int i = 0; i < category.getPreferenceCount(); i++) {
            Preference preference = category.getPreference(i);
            if (preference.getKey() != null
                    && preference.getKey().startsWith(KEY_CALL_SIM_PREFIX)) {
                preference.setEnabled(enabled);
            }
        }
    }

    private void addSimPreference(PreferenceCategory category, int subId, int slot, String carrier) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        String currentStyle = prefs.getString(Constants.CALL_ANIMATION_SUB_PREFIX + subId,
                Constants.DEFAULT_CALL_ANIMATION_STYLE);

        Preference simPref = new Preference(requireContext());
        simPref.setPersistent(false);
        simPref.setKey(KEY_CALL_SIM_PREFIX + subId);
        simPref.setTitle(getString(R.string.glyph_call_sim_title, slot, carrier));
        simPref.setSummary(CallsFragment.getCallStyleLabel(requireContext(), subId, currentStyle));
        simPref.setOnPreferenceClickListener(p -> {
            Intent intent = new Intent(requireContext(), CallsActivity.class);
            intent.putExtra(Constants.EXTRA_CALL_SUB_ID, subId);
            intent.putExtra(Constants.EXTRA_CALL_SIM_SLOT, slot);
            intent.putExtra(Constants.EXTRA_CALL_CARRIER, carrier);
            startActivity(intent);
            return true;
        });
        category.addPreference(simPref);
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
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_COMPOSER || resultCode != Activity.RESULT_OK
                || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            GlyphComposerFile.writeMatrixAnimation(requireContext(), uri, mPendingCallSubId);
            PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                    .putString(Constants.CALL_ANIMATION_NAME_PREFIX + mPendingCallSubId,
                            GlyphPreferenceUtils.queryDisplayName(requireContext(), uri,
                                    "Glyph animation")).apply();
            Toast.makeText(requireContext(), R.string.glyph_call_import_success,
                    Toast.LENGTH_SHORT).show();
            setupCallPreferences();
        } catch (IllegalArgumentException e) {
            Toast.makeText(requireContext(), R.string.glyph_call_import_not_matrix,
                    Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(requireContext(), R.string.glyph_call_import_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        IntentFilter toyFilter = new IntentFilter(Constants.ACTION_TOY_CHANGED);
        requireContext().registerReceiver(mToyChangedReceiver, toyFilter, Context.RECEIVER_NOT_EXPORTED);

        loadSettings();
        setupCallPreferences();
        scanGlyphToys();
        syncPreviewState();
    }

    @Override
    public void onPause() {
        super.onPause();
        try {
            requireContext().unregisterReceiver(mToyChangedReceiver);
        } catch (Exception ignored) {
        }
    }
}
