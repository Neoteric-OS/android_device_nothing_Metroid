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
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.BatteryRenderer;
import com.nothing.thirdparty.render.GlyphBatteryText;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/**
 * Handles charging progress animations on the Glyph Matrix.
 */
public class GlyphChargingService extends Service {
    private static final long CHARGING_STEP_DELAY_MS = 80L;
    private static final float MOTION_ACCELERATION_THRESHOLD_SQ = 10.0f * 10.0f;
    private static final float MOTION_FACE_DOWN_THRESHOLD = -5.0f;
    private static final long MOTION_ANIMATION_COOLDOWN_MS = 1200L;
    private static final long CHARGING_ANIMATION_DURATION_MS = 1190L;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private HandlerThread mSensorThread;
    private Handler mSensorHandler;
    private SensorManager mSensorManager;
    private Sensor mAccelerometer;
    private PowerManager mPowerManager;
    private ContentObserver mSettingsObserver;
    private boolean mMotionListenerRegistered = false;
    private volatile boolean mIsCharging = false;
    private volatile boolean mEnabled = false;
    private volatile boolean mChargingOneShotActive = false;
    private volatile boolean mChargingAnimationPlayed = false;
    private volatile boolean mBatteryDraining = false;
    private boolean mChargingHolding = false;
    private int mChargingStep = 0;
    private int mChargingBoundaryRow = 24;
    private long mHoldStartTimeMs = 0L;
    private int mBatteryPercent = 0;
    private float mBatteryLitLedCount = 0f;
    private float mBatteryTargetLedCount = 0f;
    private float mBatteryDrainStartLedCount = 0f;
    private long mLastMotionAnimationTimeMs;

    private final SensorEventListener mMotionListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event.sensor.getType() != Sensor.TYPE_ACCELEROMETER || event.values.length < 3
                    || !mEnabled || !mIsCharging || sPowerShareActive
                    || mPowerManager == null || mPowerManager.isInteractive()) return;

            float x = event.values[0];
            float y = event.values[1];
            float z = event.values[2];
            float accelSq = x * x + y * y + z * z;
            long now = SystemClock.elapsedRealtime();
            if (accelSq > MOTION_ACCELERATION_THRESHOLD_SQ && z <= MOTION_FACE_DOWN_THRESHOLD
                    && now - mLastMotionAnimationTimeMs >= MOTION_ANIMATION_COOLDOWN_MS) {
                mLastMotionAnimationTimeMs = now;
                mHandler.post(GlyphChargingService.this::startChargingAnimation);
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    private static volatile GlyphChargingService sInstance;
    private static volatile boolean sPowerShareActive = false;

    private final BroadcastReceiver mBatteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_POWER_CONNECTED.equals(action)) {
                handlePowerConnected();
            } else if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                handlePowerDisconnected();
            } else if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                handleBatteryChanged(intent);
            }
        }
    };

    private final Runnable mBatteryAnimation = new Runnable() {
        @Override
        public void run() {
            if (!mEnabled || !mIsCharging || sPowerShareActive) {
                endChargingAnimation();
                return;
            }
            if (!GlyphService.canRenderAnimation(GlyphService.AnimationType.CHARGING)) {
                stopChargingAnimationLocal();
                return;
            }

            if (mChargingHolding) {
                int totalSteps = Math.max(1, mChargingBoundaryRow + 1);
                if (totalSteps <= 1) {
                    long elapsed = SystemClock.uptimeMillis() - mHoldStartTimeMs;
                    if (elapsed < Constants.BATTERY_PERCENT_HOLD_MS) {
                        mHandler.postDelayed(this, Constants.BATTERY_PERCENT_HOLD_MS - elapsed);
                        return;
                    }
                } else if (mChargingStep < totalSteps) {
                    mChargingStep++;
                    if (!drawBatteryFrame()) {
                        stopChargingAnimationLocal();
                        return;
                    }
                    mHandler.postDelayed(this, CHARGING_STEP_DELAY_MS);
                    return;
                } else {
                    long elapsed = SystemClock.uptimeMillis() - mHoldStartTimeMs;
                    if (elapsed < Constants.BATTERY_PERCENT_HOLD_MS) {
                        mChargingStep = 0;
                        if (!drawBatteryFrame()) {
                            stopChargingAnimationLocal();
                            return;
                        }
                        mHandler.postDelayed(this, CHARGING_STEP_DELAY_MS);
                        return;
                    }
                }

                resetChargingHoldState();
                mBatteryDraining = true;
                mBatteryDrainStartLedCount = mBatteryLitLedCount;
                mBatteryTargetLedCount = 0;
                mHandler.postDelayed(this, 32);
                return;
            }

            float difference = mBatteryTargetLedCount - mBatteryLitLedCount;
            if (Math.abs(difference) > 0.05f) {
                mBatteryLitLedCount += Math.copySign(
                        Math.max(0.08f, Math.abs(difference) * 0.16f), difference);
                if (!drawBatteryFrame()) {
                    stopChargingAnimationLocal();
                    return;
                }
                mHandler.postDelayed(this, mBatteryDraining ? 32 : 16);
                return;
            }

            mBatteryLitLedCount = mBatteryTargetLedCount;

            if (mChargingOneShotActive && mBatteryTargetLedCount > 0) {
                mChargingHolding = true;
                mChargingStep = 1;
                mHoldStartTimeMs = SystemClock.uptimeMillis();
                if (!drawBatteryFrame()) {
                    stopChargingAnimationLocal();
                    return;
                }
                int totalSteps = Math.max(1, mChargingBoundaryRow + 1);
                mHandler.postDelayed(this,
                        totalSteps <= 1 ? Constants.BATTERY_PERCENT_HOLD_MS : CHARGING_STEP_DELAY_MS);
            } else {
                if (!drawBatteryFrame()) {
                    stopChargingAnimationLocal();
                    return;
                }
                if ((mBatteryDraining || mChargingOneShotActive) && mBatteryTargetLedCount == 0) {
                    endChargingAnimation();
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;

        mSensorManager = getSystemService(SensorManager.class);
        mPowerManager = getSystemService(PowerManager.class);
        if (mSensorManager != null) {
            mAccelerometer = mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        registerReceiver(mBatteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);

        mSettingsObserver = new ContentObserver(mHandler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                updateSettings();
            }
        };
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.CHARGING_ENABLED),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, mSettingsObserver);

        updateSettings();

        Intent sticky = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) {
            handleBatteryChanged(sticky);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void updateSettings() {
        mEnabled = isEnabled(Constants.CHARGING_ENABLED);

        if (!mEnabled) {
            mIsCharging = false;
            mChargingAnimationPlayed = false;
            updateMotionListener();
            endChargingAnimation();
        } else {
            updateMotionListener();
            if (mIsCharging && !mChargingAnimationPlayed) {
                startChargingAnimation();
            }
        }
    }

    private void updateMotionListener() {
        if (mSensorManager == null || mAccelerometer == null) return;
        boolean shouldListen = mEnabled && mIsCharging;
        if (shouldListen && !mMotionListenerRegistered) {
            if (mSensorThread == null) {
                mSensorThread = new HandlerThread("GlyphChargingSensor",
                        android.os.Process.THREAD_PRIORITY_BACKGROUND);
                mSensorThread.start();
                mSensorHandler = new Handler(mSensorThread.getLooper());
            }
            mSensorManager.registerListener(mMotionListener, mAccelerometer,
                    SensorManager.SENSOR_DELAY_NORMAL, mSensorHandler);
            mMotionListenerRegistered = true;
        } else if (!shouldListen && mMotionListenerRegistered) {
            mSensorManager.unregisterListener(mMotionListener, mAccelerometer);
            mMotionListenerRegistered = false;
        }
    }

    private boolean isEnabled(String key) {
        int defaultVal = getResources().getBoolean(R.bool.default_glyph_charging_enabled) ? 1 : 0;
        return Settings.Secure.getInt(getContentResolver(), key, defaultVal) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
    }

    private void handlePowerConnected() {
        if (!mEnabled) return;
        mIsCharging = true;
        updateMotionListener();
        if (!mChargingAnimationPlayed) {
            startChargingAnimation();
        }
    }

    private void handlePowerDisconnected() {
        mIsCharging = false;
        mChargingAnimationPlayed = false;
        updateMotionListener();
        endChargingAnimation();
    }

    private void handleBatteryChanged(Intent intent) {
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);

        mBatteryPercent = level < 0 ? 0 : (int) (100f * level / Math.max(1, scale));
        boolean wasCharging = mIsCharging;
        mIsCharging = level >= 0 && mEnabled && plugged != 0;
        updateMotionListener();

        if (mIsCharging && !wasCharging && !mChargingAnimationPlayed) {
            startChargingAnimation();
        } else if (!mIsCharging && wasCharging) {
            mChargingAnimationPlayed = false;
            endChargingAnimation();
        }
    }

    private void startChargingAnimation() {
        if (!mEnabled || !mIsCharging || sPowerShareActive) return;

        if (!GlyphService.requestAnimation(GlyphService.AnimationType.CHARGING,
                this::onChargingAnimationPreempted)) {
            return;
        }

        mChargingAnimationPlayed = true;
        mChargingOneShotActive = true;
        mBatteryDraining = false;
        resetChargingHoldState();
        mBatteryLitLedCount = 0f;
        mBatteryTargetLedCount = BatteryRenderer.calculateTargetLedCount(mBatteryPercent);
        scheduleBatteryAnimation();

        // Schedule automatic dismissal for motion-triggered animations (like ParanoidGlyph)
        mHandler.removeCallbacks(mDismissChargingRunnable);
        mHandler.postDelayed(mDismissChargingRunnable, CHARGING_ANIMATION_DURATION_MS);
    }

    private final Runnable mDismissChargingRunnable = new Runnable() {
        @Override
        public void run() {
            if (mChargingOneShotActive && !mChargingHolding && !mBatteryDraining) {
                // Motion-triggered animation timeout - drain and end
                mBatteryDraining = true;
                mBatteryDrainStartLedCount = mBatteryLitLedCount;
                mBatteryTargetLedCount = 0;
                scheduleBatteryAnimation();
            }
        }
    };

    private void onChargingAnimationPreempted() {
        if (GlyphService.canRenderAnimation(GlyphService.AnimationType.CHARGING)) return;
        stopChargingAnimationLocal();
    }

    private void stopChargingAnimationLocal() {
        mHandler.removeCallbacks(mDismissChargingRunnable);
        mHandler.removeCallbacks(mBatteryAnimation);
        mChargingOneShotActive = false;
        mBatteryDraining = false;
        resetChargingHoldState();
    }

    private void endChargingAnimation() {
        boolean wasActive = mChargingOneShotActive || mBatteryDraining || mChargingHolding;
        stopChargingAnimationLocal();
        if (wasActive) {
            GlyphService.releaseAnimation(GlyphService.AnimationType.CHARGING);
        }
    }

    public static void setPowerShareActive(boolean active) {
        sPowerShareActive = active;
        GlyphChargingService service = sInstance;
        if (active && service != null) {
            service.mHandler.post(service::endChargingAnimation);
        }
    }

    private void resetChargingHoldState() {
        mChargingHolding = false;
        mChargingStep = 0;
        mHoldStartTimeMs = 0L;
    }

    private void scheduleBatteryAnimation() {
        mHandler.removeCallbacks(mBatteryAnimation);
        mHandler.post(mBatteryAnimation);
    }

    private boolean drawBatteryFrame() {
        int[] frame = mFrameBuffer;
        GlyphMatrixUtils.clearFrame(frame);
        float brightnessScale = mBatteryDraining
                ? BatteryRenderer.computeDrainBrightnessScale(mBatteryLitLedCount, mBatteryDrainStartLedCount)
                : 1f;

        int fillIntensity = BatteryRenderer.calculateFillIntensity(brightnessScale);
        mChargingBoundaryRow = BatteryRenderer.drawBatteryBody(
                frame, GlyphMatrixUtils.clampPhysicalLedCount(mBatteryLitLedCount), fillIntensity);

        if (mChargingHolding && mChargingStep > 0) {
            BatteryRenderer.drawChargingPattern(frame, mChargingBoundaryRow, mChargingStep);
        }

        if (mBatteryLitLedCount > 0 || mBatteryDraining) {
            GlyphBatteryText.draw(frame, mBatteryPercent,
                    BatteryRenderer.calculateTextIntensity(brightnessScale));
        }

        return GlyphService.renderAnimationFrame(GlyphService.AnimationType.CHARGING, frame);
    }

    @Override
    public void onDestroy() {
        if (mSettingsObserver != null) {
            try { getContentResolver().unregisterContentObserver(mSettingsObserver); } catch (Exception ignored) {}
            mSettingsObserver = null;
        }
        if (mSensorManager != null && mAccelerometer != null && mMotionListenerRegistered) {
            mSensorManager.unregisterListener(mMotionListener);
            mMotionListenerRegistered = false;
        }
        if (mSensorThread != null) {
            mSensorThread.quitSafely();
            mSensorThread = null;
            mSensorHandler = null;
        }
        endChargingAnimation();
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
