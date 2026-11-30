/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.telephony.SubscriptionManager;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;

import com.android.settingslib.widget.SelectorWithWidgetPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.utils.GlyphAnimationAssets;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;
import com.nothing.thirdparty.utils.GlyphPreferenceUtils;
import com.nothing.thirdparty.utils.IconResourceLoader;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Per-SIM Calls screen: Glyph Matrix preview and call animation style selection
 * for a single subscription.
 */
public class CallsFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_CATEGORY_CALLS = "category_calls";

    /** Represents a selectable call animation style for a SIM. */
    public static final class StyleOption {
        public final String value;
        public final String label;

        public StyleOption(String value, String label) {
            this.value = value;
            this.label = label;
        }
    }

    private GlyphMatrixPreviewView mPreview;
    private int mSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private String mPreviewCall = Constants.DEFAULT_CALL_ANIMATION_STYLE;
    private final List<SelectorWithWidgetPreference> mStylePreferences = new ArrayList<>();

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        GlyphPreferenceUtils.configurePreferenceList(getListView());
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle state, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.glyph_calls_preferences, rootKey);
        mSubscriptionId = requireActivity().getIntent().getIntExtra(
                Constants.EXTRA_CALL_SUB_ID,
                SubscriptionManager.getDefaultVoiceSubscriptionId());
        mPreview = GlyphPreferenceUtils.bindPreview(this);
        populateStyleOptions(findPreference(KEY_CATEGORY_CALLS));
    }

    @Override
    public void onResume() {
        super.onResume();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        mPreviewCall = prefs.getString(Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                Constants.DEFAULT_CALL_ANIMATION_STYLE);
        updateSelectionState(mPreviewCall);
        if (mPreview != null) renderPreview(mPreviewCall);
    }

    @Override
    public void onPause() {
        if (mPreview != null) mPreview.stopAnimation();
        super.onPause();
    }

    /** Returns all available call animation options for the given subscription. */
    public static List<StyleOption> getCallStyleOptions(Context context, int subId) {
        IconResourceLoader iconLoader = IconResourceLoader.getInstance(context);
        iconLoader.initialize();

        List<StyleOption> options = new ArrayList<>();
        options.add(new StyleOption(Constants.ANIM_STYLE_PULSE, "Pulse rings"));
        options.add(new StyleOption(Constants.ANIM_STYLE_WAVE, "Wave"));

        List<String> ringDisplayNames = iconLoader.getRingAnimationDisplayNames();
        List<String> ringResources = iconLoader.getRingAnimationResourceNames();
        for (int i = 0; i < Math.min(ringDisplayNames.size(), ringResources.size()); i++) {
            options.add(new StyleOption(ringResources.get(i), ringDisplayNames.get(i)));
        }

        String importFile = Constants.CALL_ANIMATION_FILE_PREFIX + subId
                + Constants.CALL_ANIMATION_FILE_EXT;
        boolean hasImport = new File(context.getFilesDir(),
                Constants.DIR_CALL_ANIMATIONS + "/" + importFile).exists();
        if (hasImport) {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            String composerName = prefs.getString(Constants.CALL_ANIMATION_NAME_PREFIX + subId,
                    importFile);
            options.add(new StyleOption(Constants.ANIM_STYLE_COMPOSER, composerName));
        }
        return options;
    }

    /** Resolves the display label for the selected call animation style of a subscription. */
    public static String getCallStyleLabel(Context context, int subId, String value) {
        String target = value == null ? Constants.DEFAULT_CALL_ANIMATION_STYLE : value;
        List<StyleOption> options = getCallStyleOptions(context, subId);
        for (StyleOption option : options) {
            if (option.value.equals(target)) {
                return option.label;
            }
        }
        return options.isEmpty() ? target : options.get(0).label;
    }

    private void populateStyleOptions(@Nullable PreferenceCategory category) {
        if (category == null) return;
        category.removeAll();
        mStylePreferences.clear();

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        String selectedStyle = prefs.getString(
                Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                Constants.DEFAULT_CALL_ANIMATION_STYLE);
        List<StyleOption> options = getCallStyleOptions(requireContext(), mSubscriptionId);
        boolean matched = false;
        for (StyleOption option : options) {
            if (option.value.equals(selectedStyle)) {
                matched = true;
                break;
            }
        }
        if (!matched && !options.isEmpty()) {
            selectedStyle = options.get(0).value;
        }
        mPreviewCall = selectedStyle;

        for (StyleOption option : options) {
            SelectorWithWidgetPreference pref = new SelectorWithWidgetPreference(requireContext());
            pref.setPersistent(false);
            pref.setKey("call_style_" + option.value);
            pref.setTitle(option.label);
            pref.setChecked(option.value.equals(selectedStyle));
            pref.setOnClickListener(clicked -> {
                prefs.edit().putString(
                        Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                        option.value).apply();
                updateSelectionState(option.value);
                renderPreview(option.value);
            });
            mStylePreferences.add(pref);
            category.addPreference(pref);
        }
    }

    private void updateSelectionState(String selectedValue) {
        String prefix = "call_style_";
        for (SelectorWithWidgetPreference pref : mStylePreferences) {
            String key = pref.getKey();
            pref.setChecked((prefix + selectedValue).equals(key));
        }
    }

    private void renderPreview(String call) {
        if (mPreview == null) return;
        mPreviewCall = call == null ? Constants.DEFAULT_CALL_ANIMATION_STYLE : call;
        mPreview.stopAnimation();

        int[][] frames = buildCallPreviewFrames(mPreviewCall);
        if (frames != null && frames.length > 0) {
            mPreview.playAnimation(frames,
                    mPreviewCall.startsWith(Constants.PREFIX_RING) ? 60 : 100);
        } else {
            mPreview.clear();
        }
    }

    private int[][] buildCallPreviewFrames(String call) {
        if (call.startsWith(Constants.PREFIX_RING)) {
            return GlyphAnimationAssets.load(requireContext(), call);
        }
        if (Constants.ANIM_STYLE_COMPOSER.equals(call)) {
            return readComposerPreviewFrames();
        }
        if (!Constants.ANIM_STYLE_WAVE.equals(call)
                && !Constants.ANIM_STYLE_PULSE.equals(call)) return null;

        final int frameCount = 40;
        int[][] frames = new int[frameCount][];
        for (int phase = 0; phase < frameCount; phase++) {
            int[] frame = GlyphMatrixUtils.allocateFrame();
            if (Constants.ANIM_STYLE_WAVE.equals(call)) {
                for (int x = 3; x < 22; x++) {
                    int y = 12 + (int) Math.round(4 * Math.sin(x * 0.7 - phase * 0.22));
                    GlyphMatrixUtils.setPixel(frame, x, y, Constants.MAX_BRIGHTNESS_4095);
                    GlyphMatrixUtils.setPixel(frame, x, y + 1, Constants.MAX_BRIGHTNESS_4095);
                }
            } else {
                int radius = 6 + (phase % 13);
                for (int angle = 0; angle < 360; angle += 15) {
                    double radians = Math.toRadians(angle);
                    GlyphMatrixUtils.setPixel(frame,
                            12 + (int) Math.round(radius * Math.cos(radians)),
                            12 + (int) Math.round(radius * Math.sin(radians)),
                            Constants.MAX_BRIGHTNESS_4095);
                }
            }
            frames[phase] = frame;
        }
        return frames;
    }

    private int[][] readComposerPreviewFrames() {
        File directory = new File(requireContext().getFilesDir(), Constants.DIR_CALL_ANIMATIONS);
        File file = new File(directory, Constants.CALL_ANIMATION_FILE_PREFIX
                + mSubscriptionId + Constants.CALL_ANIMATION_FILE_EXT);
        if (!file.isFile()) return null;
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            int sourceCount = Math.min(7200, input.readInt());
            if (sourceCount <= 0) return null;
            int stride = Math.max(1, (sourceCount + 899) / 900);
            ArrayList<int[]> frames = new ArrayList<>(Math.min(900, sourceCount));
            for (int f = 0; f < sourceCount; f++) {
                boolean keep = f % stride == 0;
                int[] frame = keep ? GlyphMatrixUtils.allocateFrame() : null;
                for (int i = 0; i < Constants.CELLS; i++) {
                    int pixel = input.readUnsignedShort();
                    if (keep) frame[i] = pixel;
                }
                if (keep) frames.add(frame);
            }
            return frames.isEmpty() ? null : frames.toArray(new int[frames.size()][]);
        } catch (Exception ignored) { return null; }
    }
}