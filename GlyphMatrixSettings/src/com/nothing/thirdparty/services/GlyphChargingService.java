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
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.BatteryRenderer;
import com.nothing.thirdparty.utils.GlyphBatteryText;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/**
 * Handles charging animations and flip-to-glyph battery display on the Glyph Matrix.
 */
public class GlyphChargingService extends Service {
    private static final String TAG = "GlyphCharging";
    private static final long HOLD_STEP_MAX_DELAY_MS = 50L;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private volatile boolean mIsCharging = false;
    private volatile boolean mEnabled = false;
    private volatile boolean mFlipEnabled = false;
    private volatile boolean mChargingEnabled = false;
    private volatile boolean mChargingOneShotActive = false;
    private volatile boolean mChargingAnimationPlayed = false;
    private volatile boolean mBatteryDraining = false;
    private boolean mChargingHolding = false;
    private int mChargingStep = 0;
    private int mChargingBoundaryRow = 24;
    private long mHoldStartTimeMs = 0L;
    private boolean mFlipped = false;
    private int mBatteryPercent = 0;
    private float mBatteryLitLedCount = 0f;
    private float mBatteryTargetLedCount = 0f;
    private float mBatteryDrainStartLedCount = 0f;

    private static volatile GlyphChargingService sInstance;
    private static volatile boolean sPowerShareActive = false;

    private final BroadcastReceiver mBatteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                handlePowerDisconnected();
            } else if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                handleBatteryChanged(intent);
            }
        }
    };

    private final Runnable mBatteryAnimation = new Runnable() {
        @Override
        public void run() {
            if (!mEnabled || (!mIsCharging && !GlyphService.isFlipped())
                    || (sPowerShareActive && !GlyphService.isFlipped())) {
                if (mChargingOneShotActive || mBatteryDraining || mChargingHolding) {
                    mChargingOneShotActive = false;
                    mBatteryDraining = false;
                    mChargingHolding = false;
                    mChargingStep = 0;
                    GlyphService.clearDisplayFrame();
                }
                return;
            }
            if (!GlyphService.canRender()) {
                mHandler.postDelayed(this, 100);
                return;
            }

            if (mChargingHolding) {
                long elapsed = SystemClock.uptimeMillis() - mHoldStartTimeMs;
                if (elapsed < Constants.BATTERY_PERCENT_HOLD_MS) {
                    int totalSteps = Math.max(1, mChargingBoundaryRow + 1);
                    mChargingStep = Math.min(totalSteps,
                            1 + (int) ((elapsed * totalSteps) / Constants.BATTERY_PERCENT_HOLD_MS));
                    drawBatteryFrame();
                    long remainingMs = Constants.BATTERY_PERCENT_HOLD_MS - elapsed;
                    long stepDelay = Math.max(16L,
                            Math.min(HOLD_STEP_MAX_DELAY_MS,
                                    Constants.BATTERY_PERCENT_HOLD_MS / totalSteps));
                    mHandler.postDelayed(this, Math.min(remainingMs, stepDelay));
                    return;
                }
                mChargingHolding = false;
                mChargingStep = 0;
                mBatteryDraining = true;
                mBatteryDrainStartLedCount = mBatteryLitLedCount;
                mBatteryTargetLedCount = 0;
                mHandler.post(this);
                return;
            }

            float difference = mBatteryTargetLedCount - mBatteryLitLedCount;
            if (Math.abs(difference) > 0.05f) {
                mBatteryLitLedCount += Math.copySign(
                        Math.max(0.08f, Math.abs(difference) * 0.16f), difference);
                drawBatteryFrame();
                mHandler.postDelayed(this, 16);
                return;
            }

            mBatteryLitLedCount = mBatteryTargetLedCount;
            drawBatteryFrame();

            if ((GlyphService.isFlipped() || mChargingOneShotActive) && mBatteryTargetLedCount > 0) {
                if (mChargingOneShotActive || mIsCharging) {
                    mChargingHolding = true;
                    mChargingStep = 1;
                    mHoldStartTimeMs = SystemClock.uptimeMillis();
                    drawBatteryFrame();
                    int totalSteps = Math.max(1, mChargingBoundaryRow + 1);
                    long stepDelay = Math.max(16L,
                            Math.min(HOLD_STEP_MAX_DELAY_MS,
                                    Constants.BATTERY_PERCENT_HOLD_MS / totalSteps));
                    mHandler.postDelayed(this, stepDelay);
                } else {
                    mBatteryDraining = true;
                    mBatteryDrainStartLedCount = mBatteryLitLedCount;
                    mBatteryTargetLedCount = 0;
                    mHandler.postDelayed(this, Constants.BATTERY_PERCENT_HOLD_MS);
                }
            } else if (mBatteryDraining && mBatteryTargetLedCount == 0) {
                mBatteryDraining = false;
                mChargingOneShotActive = false;
                GlyphService.clearDisplayFrame();
            } else if (mChargingOneShotActive && mBatteryTargetLedCount == 0) {
                mChargingOneShotActive = false;
                GlyphService.clearDisplayFrame();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        registerReceiver(mBatteryReceiver, filter);

        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.CHARGING_ENABLED),
                false, new ContentObserver(mHandler) {
                    @Override public void onChange(boolean selfChange, Uri uri) {
                        updateSettings();
                    }
                });
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.FLIP_TO_GLYPH),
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

        Intent sticky = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) {
            handleBatteryChanged(sticky);
        }

        updateSettings();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void updateSettings() {
        mChargingEnabled = isEnabled(Constants.CHARGING_ENABLED);
        mFlipEnabled = isEnabled(Constants.FLIP_TO_GLYPH);
        mEnabled = (mChargingEnabled || mFlipEnabled)
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;

        if (!mFlipEnabled) {
            mFlipped = false;
            GlyphService.setFlipped(false);
        }
        if (!mChargingEnabled) {
            mIsCharging = false;
            mChargingOneShotActive = false;
            mChargingAnimationPlayed = false;
            mChargingHolding = false;
            mChargingStep = 0;
            mHandler.removeCallbacks(mBatteryAnimation);
        }

        if (!mEnabled) {
            mChargingHolding = false;
            mChargingStep = 0;
            mHandler.removeCallbacks(mBatteryAnimation);
            GlyphService.clearDisplayFrame();
        } else {
            if (!mChargingEnabled && !GlyphService.isFlipped()) {
                GlyphService.clearDisplayFrame();
            }
            if (mIsCharging && !mChargingAnimationPlayed) {
                startChargingAnimation();
            } else if (GlyphService.isFlipped()) {
                scheduleBatteryAnimation();
            }
        }
    }

    private boolean isEnabled(String key) {
        return Settings.Secure.getInt(getContentResolver(), key, 0) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
    }

    private void handlePowerDisconnected() {
        mIsCharging = false;
        mChargingOneShotActive = false;
        mChargingAnimationPlayed = false;
        mChargingHolding = false;
        mChargingStep = 0;
        mHandler.removeCallbacks(mBatteryAnimation);
        if (GlyphService.isFlipped()) {
            scheduleBatteryAnimation();
        } else {
            GlyphService.clearDisplayFrame();
        }
    }

    private void handleBatteryChanged(Intent intent) {
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);

        mBatteryPercent = level < 0 ? 0 : (int) (100f * level / Math.max(1, scale));
        boolean wasCharging = mIsCharging;
        mIsCharging = level >= 0 && mChargingEnabled && plugged != 0;

        if (mIsCharging && !wasCharging && !mChargingAnimationPlayed) {
            mChargingAnimationPlayed = true;
            if (!GlyphService.isFlipped()) {
                startChargingAnimation();
            }
        } else if (!mIsCharging) {
            mChargingAnimationPlayed = false;
            mChargingOneShotActive = false;
            mChargingHolding = false;
            mChargingStep = 0;
            if (!GlyphService.isFlipped()) {
                mHandler.removeCallbacks(mBatteryAnimation);
                GlyphService.clearDisplayFrame();
            }
        }
    }

    private void startChargingAnimation() {
        GlyphService.claimDisplay();
        mChargingOneShotActive = true;
        mBatteryDraining = false;
        mChargingHolding = false;
        mChargingStep = 0;
        mBatteryLitLedCount = 0f;
        mBatteryTargetLedCount = Math.max(0, Math.min(Constants.MATRIX_PHYSICAL_LEDS,
                (mBatteryPercent * Constants.MATRIX_PHYSICAL_LEDS + 50) / 100));
        scheduleBatteryAnimation();
    }

    public static boolean onFlipChanged(boolean flipped) {
        GlyphChargingService service = sInstance;
        if (service != null) {
            service.setFlipped(flipped);
            return true;
        }
        return false;
    }

    public void setFlipped(boolean flipped) {
        if (flipped && (!mFlipEnabled || sPowerShareActive)) {
            GlyphService.clearDisplayFrame();
            return;
        }
        if (flipped == mFlipped) return;

        mFlipped = flipped;
        GlyphService.setFlipped(flipped);
        mHandler.removeCallbacks(mBatteryAnimation);
        mChargingOneShotActive = false;
        mBatteryDraining = false;
        mChargingHolding = false;
        mChargingStep = 0;

        if (flipped) {
            GlyphService.claimDisplay();
            mBatteryLitLedCount = 0;
            mBatteryTargetLedCount = Math.max(0, Math.min(Constants.MATRIX_PHYSICAL_LEDS,
                    (mBatteryPercent * Constants.MATRIX_PHYSICAL_LEDS + 50) / 100));
            scheduleBatteryAnimation();
        } else {
            if (!mIsCharging) {
                GlyphService.clearDisplayFrame();
            } else {
                scheduleBatteryAnimation();
            }
        }
    }

    public static void setPowerShareActive(boolean active) {
        sPowerShareActive = active;
    }

    public boolean isFlipped() {
        return GlyphService.isFlipped();
    }

    public boolean isCharging() {
        return mIsCharging;
    }

    private void scheduleBatteryAnimation() {
        mHandler.removeCallbacks(mBatteryAnimation);
        mHandler.post(mBatteryAnimation);
    }

    private void drawBatteryFrame() {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        int[] rowWidths = Constants.BATTERY_ROW_WIDTHS;
        float brightnessScale = 1f;
        int displayedPercent = mBatteryPercent;

        if (mBatteryDraining) {
            float startCount = Math.max(1f, mBatteryDrainStartLedCount);
            brightnessScale = Math.max(0f, Math.min(1f, mBatteryLitLedCount / startCount));
            displayedPercent = Math.round(mBatteryPercent * brightnessScale);
        }

        int fillIntensity = Math.round(Constants.MAX_BRIGHTNESS_2047 * brightnessScale);
        int remaining = Math.max(0, Math.min(Constants.MATRIX_PHYSICAL_LEDS,
                Math.round(mBatteryLitLedCount)));

        int boundaryRow = 24;
        for (int y = 24; y >= 0 && remaining > 0; y--) {
            int left = (Constants.MATRIX_GRID_SIZE - rowWidths[y]) / 2;
            for (int x = left; x < left + rowWidths[y] && remaining > 0; x++) {
                frame[y * Constants.MATRIX_GRID_SIZE + x] = fillIntensity;
                remaining--;
            }
            if (remaining <= 0) { boundaryRow = y; break; }
        }
        mChargingBoundaryRow = boundaryRow;

        if (mChargingHolding && mChargingStep > 0) {
            BatteryRenderer.drawChargingPattern(frame, boundaryRow, mChargingStep);
        }

        if (mBatteryLitLedCount > 0 || mBatteryDraining) {
            GlyphBatteryText.draw(frame, displayedPercent,
                    Math.round(Constants.MAX_BRIGHTNESS_4095 * brightnessScale));
        }

        GlyphService.renderFrame(frame);
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) {
            sInstance = null;
        }
        mHandler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(mBatteryReceiver); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
