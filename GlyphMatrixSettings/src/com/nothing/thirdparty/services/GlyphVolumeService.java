/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/**
 * Handles volume change indicator animation on the Glyph Matrix.
 */
public class GlyphVolumeService extends Service {
    private static final int VOLUME_FILL_STEPS = 5;
    private static final int VOLUME_DRAIN_LEAD_MS = 500;
    private static final int VOLUME_DRAIN_FRAME_DELAY_MS = 16;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private AudioManager mAudioManager;
    private ContentObserver mSettingsObserver;
    private volatile boolean mEnabled = false;
    private float mVolumeLevel = 0f;
    private float mVolumeAnimationStart = 0f;
    private float mVolumeDrainStart = 0f;
    private float mVolumeTarget = 0f;
    private int mVolumeAnimationStep = 0;
    private boolean mDraining = false;

    private final BroadcastReceiver mVolumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!Constants.ACTION_VOLUME_CHANGED.equals(intent.getAction())) return;
            
            int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", AudioManager.STREAM_MUSIC);
            int current = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
            int maximum = mAudioManager == null ? 15 : mAudioManager.getStreamMaxVolume(stream);
            
            if (current >= 0 && maximum > 0) {
                showVolume(current, maximum);
            }
        }
    };

    private final Runnable mVolumeAnimation = new Runnable() {
        @Override
        public void run() {
            if (!mEnabled || !GlyphService.canRenderAnimation(GlyphService.AnimationType.VOLUME)) {
                stopVolumeLocal();
                return;
            }

            if (mDraining) {
                float difference = mVolumeTarget - mVolumeLevel;
                float threshold = 0.05f / Constants.MATRIX_PHYSICAL_LEDS;
                float minStep = 0.08f / Constants.MATRIX_PHYSICAL_LEDS;
                if (Math.abs(difference) > threshold) {
                    mVolumeLevel = Math.max(0f, mVolumeLevel + Math.copySign(
                            Math.max(minStep, Math.abs(difference) * 0.16f), difference));
                    if (!renderVolume(mVolumeLevel)) {
                        stopVolumeLocal();
                        return;
                    }
                    mHandler.postDelayed(this, VOLUME_DRAIN_FRAME_DELAY_MS);
                    return;
                }
                finishVolumeIndicator();
                return;
            }

            mVolumeAnimationStep++;
            float amount = Math.min(1f, mVolumeAnimationStep / (float) VOLUME_FILL_STEPS);
            // Smoothstep keeps each volume-key event from visibly jumping.
            float eased = amount * amount * (3f - 2f * amount);
            float level = mVolumeAnimationStart + (mVolumeTarget - mVolumeAnimationStart) * eased;
            if (!renderVolume(level)) {
                stopVolumeLocal();
                return;
            }
            mVolumeLevel = level;

            if (amount < 1f) {
                mHandler.postDelayed(this, Constants.VOLUME_ANIMATION_DELAY_MS);
            } else {
                mVolumeLevel = mVolumeTarget;
            }
        }
    };

    private final Runnable mVolumeClear = new Runnable() {
        @Override
        public void run() {
            if (!GlyphService.canRenderAnimation(GlyphService.AnimationType.VOLUME)
                    || mVolumeLevel <= 0f) {
                finishVolumeIndicator();
                return;
            }
            mDraining = true;
            mVolumeDrainStart = mVolumeLevel;
            mVolumeTarget = 0f;
            mVolumeAnimationStep = 0;
            mHandler.removeCallbacks(mVolumeAnimation);
            mHandler.post(mVolumeAnimation);
        }
    };

    private void onVolumePreempted() {
        if (GlyphService.canRenderAnimation(GlyphService.AnimationType.VOLUME)) return;
        stopVolumeLocal();
    }

    private void stopVolumeLocal() {
        mHandler.removeCallbacks(mVolumeAnimation);
        mHandler.removeCallbacks(mVolumeClear);
        mDraining = false;
        mVolumeLevel = 0f;
        mVolumeDrainStart = 0f;
    }

    private void finishVolumeIndicator() {
        stopVolumeLocal();
        GlyphService.releaseAnimation(GlyphService.AnimationType.VOLUME);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mAudioManager = getSystemService(AudioManager.class);
        
        IntentFilter filter = new IntentFilter(Constants.ACTION_VOLUME_CHANGED);
        registerReceiver(mVolumeReceiver, filter);

        mSettingsObserver = new ContentObserver(mHandler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                updateSettings();
            }
        };
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.VOLUME_INDICATOR_ENABLED),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, mSettingsObserver);

        updateSettings();
    }

    private void updateSettings() {
        mEnabled = isEnabled(Constants.VOLUME_INDICATOR_ENABLED);
        if (!mEnabled && GlyphService.isVolumeVisible()) {
            finishVolumeIndicator();
        }
    }

    private boolean isEnabled(String key) {
        int defaultVal = getResources().getBoolean(R.bool.default_glyph_volume_indicator_enabled) ? 1 : 0;
        return Settings.Secure.getInt(getContentResolver(), key, defaultVal) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
    }

    private void showVolume(int current, int max) {
        if (!mEnabled || current < 0 || max <= 0) return;

        if (!GlyphService.requestAnimation(GlyphService.AnimationType.VOLUME,
                this::onVolumePreempted)) {
            return;
        }
        mDraining = false;
        mVolumeAnimationStart = mVolumeLevel;
        mVolumeTarget = Math.max(0f, Math.min(1f, current / (float) max));
        mVolumeAnimationStep = 0;
        mHandler.removeCallbacks(mVolumeAnimation);
        mHandler.post(mVolumeAnimation);
        mHandler.removeCallbacks(mVolumeClear);
        mHandler.postDelayed(mVolumeClear,
                Math.max(0, Constants.VOLUME_CLEAR_DELAY_MS - VOLUME_DRAIN_LEAD_MS));
    }

    private boolean renderVolume(float level) {
        int[] frame = mFrameBuffer;
        GlyphMatrixUtils.clearFrame(frame);
        float brightnessScale = 1f;
        if (mDraining) {
            float startCount = Math.max(1f / Constants.MATRIX_PHYSICAL_LEDS, mVolumeDrainStart);
            brightnessScale = Math.max(0f, Math.min(1f, level / startCount));
        }
        int fillIntensity = Math.round(Constants.MAX_BRIGHTNESS_2047 * brightnessScale);
        int remaining = GlyphMatrixUtils.clampPhysicalLedCount(level * Constants.MATRIX_PHYSICAL_LEDS);
        for (int y = 24; y >= 0 && remaining > 0; y--) {
            int offset = Constants.ROW_OFFSETS[y];
            int rowBase = y * Constants.MATRIX_GRID_SIZE;
            for (int x = offset; x < Constants.MATRIX_GRID_SIZE - offset && remaining > 0; x++) {
                frame[rowBase + x] = fillIntensity;
                remaining--;
            }
        }
        return GlyphService.renderAnimationFrame(GlyphService.AnimationType.VOLUME, frame);
    }

    @Override
    public void onDestroy() {
        if (mSettingsObserver != null) {
            try { getContentResolver().unregisterContentObserver(mSettingsObserver); } catch (Exception ignored) {}
            mSettingsObserver = null;
        }
        finishVolumeIndicator();
        mHandler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(mVolumeReceiver); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
