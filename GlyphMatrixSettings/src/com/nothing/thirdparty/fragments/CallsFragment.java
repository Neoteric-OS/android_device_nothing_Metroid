/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.fragments;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.telephony.SubscriptionManager;
import android.text.TextUtils;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceManager;

import com.android.settingslib.widget.SelectorWithWidgetPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import com.nothing.thirdparty.ui.DeleteableSelectorPreference;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.ui.GlyphMatrixPreviewView;
import com.nothing.thirdparty.assets.GlyphAnimationAssets;
import com.nothing.thirdparty.assets.GlyphComposerFile;
import com.nothing.thirdparty.render.GlyphMatrixUtils;
import com.nothing.thirdparty.ui.GlyphPreferenceUtils;
import com.nothing.thirdparty.assets.IconResourceLoader;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-SIM Calls screen: Glyph Matrix preview and call animation style selection
 * for a single subscription.
 */
public class CallsFragment extends SettingsBasePreferenceFragment {
    private static final String KEY_CATEGORY_CALLS = "category_calls";
    private static final String KEY_CALL_STYLE_DEFAULT = "call_style_default";
    private static final String KEY_CALL_STYLE_PREFIX = "call_style_";

    /** Represents a selectable call animation style for a SIM. */
    public static final class StyleOption {
        public final String value;
        public final String label;

        public StyleOption(String value, String label) {
            this.value = value;
            this.label = label;
        }
    }

    private static final class PreviewAnimation {
        final int[][] frames;
        final long[] frameDurationsMs;

        PreviewAnimation(int[][] frames, long frameDurationMs) {
            this.frames = frames;
            this.frameDurationsMs = new long[frames.length];
            for (int i = 0; i < frameDurationsMs.length; i++) {
                frameDurationsMs[i] = frameDurationMs;
            }
        }

        PreviewAnimation(int[][] frames, long[] frameDurationsMs) {
            this.frames = frames;
            this.frameDurationsMs = frameDurationsMs;
        }
    }

    private GlyphMatrixPreviewView mPreview;
    private int mSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private String mContactLookupKey;
    private String mContactName;
    private boolean mContactMode;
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
        mContactLookupKey = requireActivity().getIntent()
                .getStringExtra(Constants.EXTRA_CONTACT_LOOKUP_KEY);
        mContactName = requireActivity().getIntent()
                .getStringExtra(Constants.EXTRA_CONTACT_NAME);
        mContactMode = !TextUtils.isEmpty(mContactLookupKey);
        mPreview = GlyphPreferenceUtils.bindPreview(this);
        populateStyleOptions(findPreference(KEY_CATEGORY_CALLS));
    }

    @Override
    public void onResume() {
        super.onResume();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        if (mContactMode) {
            String overrideStyle = AnimationOverridesStore.getContactCallAnimation(
                    prefs, mContactLookupKey);
            updateSelectionState(overrideStyle);
            mPreviewCall = overrideStyle != null
                    ? overrideStyle
                    : prefs.getString(Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                            Constants.DEFAULT_CALL_ANIMATION_STYLE);
        } else {
            mPreviewCall = prefs.getString(Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                    Constants.DEFAULT_CALL_ANIMATION_STYLE);
            updateSelectionState(mPreviewCall);
        }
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

        for (GlyphComposerFile.ImportedAnimation animation
                : GlyphComposerFile.listAnimations(context, GlyphComposerFile.AnimType.CALL)) {
            options.add(new StyleOption(animation.style, animation.name));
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
        List<StyleOption> options = getCallStyleOptions(requireContext(), mSubscriptionId);
        String simDefaultStyle = prefs.getString(
                Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                Constants.DEFAULT_CALL_ANIMATION_STYLE);

        String selectedStyle;
        if (mContactMode) {
            selectedStyle = AnimationOverridesStore.getContactCallAnimation(
                    prefs, mContactLookupKey);
            if (selectedStyle != null && !containsOption(options, selectedStyle)) {
                AnimationOverridesStore.clearContactCallAnimation(prefs, mContactLookupKey);
                selectedStyle = null;
            }
            mPreviewCall = selectedStyle != null ? selectedStyle : simDefaultStyle;

            SelectorWithWidgetPreference defaultPref =
                    new SelectorWithWidgetPreference(requireContext());
            defaultPref.setPersistent(false);
            defaultPref.setKey(KEY_CALL_STYLE_DEFAULT);
            defaultPref.setTitle(R.string.glyph_call_contact_animation_default_option);
            defaultPref.setChecked(selectedStyle == null);
            defaultPref.setOnClickListener(clicked -> {
                AnimationOverridesStore.clearContactCallAnimation(prefs, mContactLookupKey);
                updateSelectionState(null);
                renderPreview(prefs.getString(
                        Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                        Constants.DEFAULT_CALL_ANIMATION_STYLE));
            });
            mStylePreferences.add(defaultPref);
            category.addPreference(defaultPref);
        } else {
            selectedStyle = simDefaultStyle;
            if (!containsOption(options, selectedStyle) && !options.isEmpty()) {
                selectedStyle = options.get(0).value;
                prefs.edit().putString(
                        Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                        selectedStyle).apply();
            }
            mPreviewCall = selectedStyle;
        }

        for (StyleOption option : options) {
            boolean isImported = option.value.startsWith(Constants.ANIM_STYLE_COMPOSER_PREFIX);
            SelectorWithWidgetPreference pref;
            if (isImported) {
                pref = new DeleteableSelectorPreference(requireContext());
            } else {
                pref = new SelectorWithWidgetPreference(requireContext());
            }
            pref.setPersistent(false);
            pref.setKey(KEY_CALL_STYLE_PREFIX + option.value);
            pref.setTitle(option.label);
            pref.setChecked(option.value.equals(selectedStyle));
            pref.setOnClickListener(clicked -> {
                if (mContactMode) {
                    AnimationOverridesStore.setContactCallAnimation(
                            prefs, mContactLookupKey, mContactName, option.value);
                } else {
                    prefs.edit().putString(
                            Constants.CALL_ANIMATION_SUB_PREFIX + mSubscriptionId,
                            option.value).apply();
                }
                updateSelectionState(option.value);
                renderPreview(option.value);
            });
            if (isImported) {
                pref.setExtraWidgetOnClickListener(v -> {
                    String deletedName = GlyphComposerFile.deleteAnimation(requireContext(),
                            option.value, GlyphComposerFile.AnimType.CALL);
                    AnimationOverridesStore.clearDeletedAnimation(
                            prefs, option.value, GlyphComposerFile.AnimType.CALL);
                    String toastMsg = deletedName != null
                            ? requireContext().getString(R.string.glyph_anim_import_deleted_with_name, deletedName)
                            : requireContext().getString(R.string.glyph_anim_import_deleted);
                    Toast.makeText(requireContext(), toastMsg, Toast.LENGTH_SHORT).show();
                    populateStyleOptions(category);
                    renderPreview(mPreviewCall);
                });
            }
            mStylePreferences.add(pref);
            category.addPreference(pref);
        }
    }

    private static boolean containsOption(List<StyleOption> options, String value) {
        if (value == null) return false;
        for (StyleOption option : options) {
            if (option.value.equals(value)) return true;
        }
        return false;
    }

    private void updateSelectionState(@Nullable String selectedValue) {
        String expectedKey = selectedValue == null
                ? KEY_CALL_STYLE_DEFAULT
                : KEY_CALL_STYLE_PREFIX + selectedValue;
        for (SelectorWithWidgetPreference pref : mStylePreferences) {
            pref.setChecked(expectedKey.equals(pref.getKey()));
        }
    }

    private void renderPreview(String call) {
        if (mPreview == null) return;
        mPreviewCall = call == null ? Constants.DEFAULT_CALL_ANIMATION_STYLE : call;
        mPreview.stopAnimation();

        PreviewAnimation animation = buildCallPreviewFrames(mPreviewCall);
        if (animation != null && animation.frames != null && animation.frames.length > 0) {
            mPreview.playAnimation(animation.frames, animation.frameDurationsMs);
        } else {
            mPreview.clear();
        }
    }

    private PreviewAnimation buildCallPreviewFrames(String call) {
        if (call.startsWith(Constants.PREFIX_RING)) {
            int[][] frames = GlyphAnimationAssets.load(requireContext(), call);
            return frames == null ? null : new PreviewAnimation(frames, 60);
        }
        if (GlyphComposerFile.isComposerStyle(call)) {
            return readComposerPreviewFrames(call);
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
        return new PreviewAnimation(frames, 100);
    }

    private PreviewAnimation readComposerPreviewFrames(String style) {
        GlyphComposerFile.MatrixAnimation source = GlyphComposerFile.readMatrixAnimation(
                requireContext(), style, 7200);
        if (source == null || source.frameCount() == 0) return null;

        int sourceCount = source.frameCount();
        int stride = Math.max(1, (sourceCount + 899) / 900);
        int previewCount = (sourceCount + stride - 1) / stride;
        int[][] frames = new int[previewCount][];
        long[] durationsMs = new long[previewCount];
        long pendingUs = 0;
        for (int index = 0, frame = 0; index < sourceCount; index += stride, frame++) {
            frames[frame] = source.frames[index];
            int end = Math.min(sourceCount, index + stride);
            for (int i = index; i < end; i++) pendingUs += source.frameDelayUs(i);
            durationsMs[frame] = pendingUs / 1000;
            pendingUs %= 1000;
        }
        return new PreviewAnimation(frames, durationsMs);
    }
}