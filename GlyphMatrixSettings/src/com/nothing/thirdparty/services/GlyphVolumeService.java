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
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/**
 * Handles volume change indicator animation on the Glyph Matrix.
 */
public class GlyphVolumeService extends Service {
    private static final String TAG = "GlyphVolume";
    private static final int VOLUME_FILL_STEPS = 5;
    private static final int VOLUME_DRAIN_LEAD_MS = 500;
    private static final int VOLUME_DRAIN_FRAME_DELAY_MS = 16;

    // Preference keys used by this service - use Constants directly

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private AudioManager mAudioManager;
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
            if (!GlyphService.isVolumeVisible()) return;
            if (GlyphService.isFlipped() || GlyphService.isPhoneRinging()) {
                if (mDraining) {
                    finishVolumeIndicator();
                    return;
                }
                mHandler.postDelayed(this, 100);
                return;
            }
            if (!GlyphService.canRender()) {
                if (mDraining) {
                    finishVolumeIndicator();
                    return;
                }
                mHandler.postDelayed(this, 100);
                return;
            }

            if (mDraining) {
                float difference = mVolumeTarget - mVolumeLevel;
                float threshold = 0.05f / Constants.MATRIX_PHYSICAL_LEDS;
                float minStep = 0.08f / Constants.MATRIX_PHYSICAL_LEDS;
                if (Math.abs(difference) > threshold) {
                    mVolumeLevel = Math.max(0f, mVolumeLevel + Math.copySign(
                            Math.max(minStep, Math.abs(difference) * 0.16f), difference));
                    renderVolume(mVolumeLevel);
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
            renderVolume(level);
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
            if (!GlyphService.isVolumeVisible() || mVolumeLevel <= 0f) {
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

    private void finishVolumeIndicator() {
        mDraining = false;
        mVolumeLevel = 0f;
        mVolumeDrainStart = 0f;
        GlyphService.setVolumeVisible(false);
        GlyphService.clearDisplayFrame();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mAudioManager = getSystemService(AudioManager.class);
        
        // Register volume receiver
        IntentFilter filter = new IntentFilter(Constants.ACTION_VOLUME_CHANGED);
        registerReceiver(mVolumeReceiver, filter);
        
        // Observe settings
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.VOLUME_INDICATOR_ENABLED),
                false, new ContentObserver(mHandler) {
                    @Override public void onChange(boolean selfChange, Uri uri) {
                        updateSettings();
                    }
                });
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, new ContentObserver(mHandler) {
                    @Override public void onChange(boolean selfChange, Uri uri) {
                        updateSettings();
                    }
                });
        
        updateSettings();
    }

    private void updateSettings() {
        mEnabled = isEnabled(Constants.VOLUME_INDICATOR_ENABLED);
        if (!mEnabled && GlyphService.isVolumeVisible()) {
            mHandler.removeCallbacks(mVolumeAnimation);
            mHandler.removeCallbacks(mVolumeClear);
            finishVolumeIndicator();
        }
    }

    private boolean isEnabled(String key) {
        return Settings.Secure.getInt(getContentResolver(), key, 0) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
    }

    public boolean isVolumeVisible() {
        return GlyphService.isVolumeVisible();
    }

    private void showVolume(int current, int max) {
        if (!mEnabled || current < 0 || max <= 0 || GlyphService.isFlipped() || GlyphService.isPhoneRinging()) return;

        GlyphService.claimDisplay();
        GlyphService.setVolumeVisible(true);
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

    private void renderVolume(float level) {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        float brightnessScale = 1f;
        if (mDraining) {
            float startCount = Math.max(1f / Constants.MATRIX_PHYSICAL_LEDS, mVolumeDrainStart);
            brightnessScale = Math.max(0f, Math.min(1f, level / startCount));
        }
        int fillIntensity = Math.round(Constants.MAX_BRIGHTNESS_2047 * brightnessScale);
        int remaining = Math.max(0, Math.min(Constants.MATRIX_PHYSICAL_LEDS,
                Math.round(level * Constants.MATRIX_PHYSICAL_LEDS)));
        for (int y = 24; y >= 0 && remaining > 0; y--) {
            int offset = Constants.ROW_OFFSETS[y];
            for (int x = offset; x < Constants.MATRIX_GRID_SIZE - offset && remaining > 0; x++) {
                frame[y * Constants.MATRIX_GRID_SIZE + x] = fillIntensity;
                remaining--;
            }
        }
        GlyphService.renderFrame(frame);
    }

    @Override
    public void onDestroy() {
        mHandler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(mVolumeReceiver); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
