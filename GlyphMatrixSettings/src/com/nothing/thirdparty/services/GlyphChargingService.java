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
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.BatteryRenderer;
import com.nothing.thirdparty.utils.GlyphBatteryText;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/**
 * Handles charging animations and flip-to-glyph battery display on the Glyph Matrix.
 */
public class GlyphChargingService extends Service {
    private static final String TAG = "GlyphCharging";
    private static final long CHARGING_STEP_DELAY_MS = 80L;
    private static final float MOTION_ACCELERATION_THRESHOLD = 10.0f;
    private static final float MOTION_FACE_DOWN_THRESHOLD = -5.0f;
    private static final long MOTION_ANIMATION_COOLDOWN_MS = 1200L;
    private static final long CHARGING_ANIMATION_DURATION_MS = 1190L;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private HandlerThread mSensorThread;
    private Handler mSensorHandler;
    private SensorManager mSensorManager;
    private Sensor mAccelerometer;
    private PowerManager mPowerManager;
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
    private long mLastMotionAnimationTimeMs;
    private boolean mMusicVisualizerWasActive = false;

    private final SensorEventListener mMotionListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event.sensor.getType() != Sensor.TYPE_ACCELEROMETER || event.values.length < 3
                    || !mEnabled || !mIsCharging || GlyphService.isFlipped()
                    || mPowerManager == null || mPowerManager.isInteractive()) return;

            float x = event.values[0];
            float y = event.values[1];
            float z = event.values[2];
            float acceleration = (float) Math.sqrt(x * x + y * y + z * z);
            long now = SystemClock.elapsedRealtime();
            if (acceleration > MOTION_ACCELERATION_THRESHOLD && z <= MOTION_FACE_DOWN_THRESHOLD
                    && now - mLastMotionAnimationTimeMs >= MOTION_ANIMATION_COOLDOWN_MS) {
                mLastMotionAnimationTimeMs = now;
                startChargingAnimation();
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
            if (!mEnabled || (!mIsCharging && !GlyphService.isFlipped())
                    || (sPowerShareActive && !GlyphService.isFlipped())) {
                if (mChargingOneShotActive || mBatteryDraining || mChargingHolding) {
                    mChargingOneShotActive = false;
                    mBatteryDraining = false;
                    resetChargingHoldState();
                    GlyphService.clearDisplayFrame();
                }
                return;
            }
            if (!GlyphService.canRender()) {
                mHandler.postDelayed(this, 100);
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
                    drawBatteryFrame();
                    mHandler.postDelayed(this, CHARGING_STEP_DELAY_MS);
                    return;
                } else {
                    long elapsed = SystemClock.uptimeMillis() - mHoldStartTimeMs;
                    if (elapsed < Constants.BATTERY_PERCENT_HOLD_MS) {
                        mChargingStep = 0;
                        drawBatteryFrame();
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
                drawBatteryFrame();
                mHandler.postDelayed(this, mBatteryDraining ? 32 : 16);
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
                    mHandler.postDelayed(this,
                            totalSteps <= 1 ? Constants.BATTERY_PERCENT_HOLD_MS : CHARGING_STEP_DELAY_MS);
                } else {
                    mBatteryDraining = true;
                    mBatteryDrainStartLedCount = mBatteryLitLedCount;
                    mBatteryTargetLedCount = 0;
                    mHandler.postDelayed(this, Constants.BATTERY_PERCENT_HOLD_MS);
                }
            } else if (mBatteryDraining && mBatteryTargetLedCount == 0) {
                mBatteryDraining = false;
                mChargingOneShotActive = false;
                endChargingAnimation();
            } else if (mChargingOneShotActive && mBatteryTargetLedCount == 0) {
                mChargingOneShotActive = false;
                endChargingAnimation();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;

        // Create dedicated handler thread for sensor events (like ParanoidGlyph)
        mSensorThread = new HandlerThread("GlyphChargingSensor", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        mSensorThread.start();
        mSensorHandler = new Handler(mSensorThread.getLooper());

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
            resetChargingHoldState();
            mHandler.removeCallbacks(mBatteryAnimation);
        }

        // Sensor listener is now managed by power state in handlePowerConnected/Disconnected
        // updateMotionListener() is kept for other state changes

        if (!mEnabled) {
            resetChargingHoldState();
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

    private void handlePowerConnected() {
        if (!mChargingEnabled) return;
        mIsCharging = true;
        mChargingAnimationPlayed = false;
        // Register sensor listener for motion detection while charging (like ParanoidGlyph)
        if (mSensorManager != null && mAccelerometer != null) {
            mSensorManager.registerListener(mMotionListener, mAccelerometer,
                    SensorManager.SENSOR_DELAY_NORMAL, mSensorHandler);
        }
        if (!GlyphService.isFlipped() && !mChargingAnimationPlayed) {
            startChargingAnimation();
        }
    }

    private void handlePowerDisconnected() {
        mIsCharging = false;
        mChargingOneShotActive = false;
        mChargingAnimationPlayed = false;
        resetChargingHoldState();
        // Unregister sensor listener when power disconnected (like ParanoidGlyph)
        if (mSensorManager != null && mAccelerometer != null) {
            mSensorManager.unregisterListener(mMotionListener, mAccelerometer);
        }
        mHandler.removeCallbacks(mBatteryAnimation);
        if (GlyphService.isFlipped()) {
            scheduleBatteryAnimation();
        } else {
            endChargingAnimation();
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
        } else if (!mIsCharging && wasCharging) {
            mChargingAnimationPlayed = false;
            mChargingOneShotActive = false;
            resetChargingHoldState();
            if (!GlyphService.isFlipped()) {
                mHandler.removeCallbacks(mBatteryAnimation);
                endChargingAnimation();
            }
        }
    }

    private void startChargingAnimation() {
        if (!mEnabled || !mIsCharging || GlyphService.isFlipped()) return;
        
        // Track if music visualizer was active before we take over
        mMusicVisualizerWasActive = GlyphService.isMusicVisualizerActive();
        
        GlyphService.claimDisplay();
        mChargingOneShotActive = true;
        mBatteryDraining = false;
        resetChargingHoldState();
        mBatteryLitLedCount = 0f;
        mBatteryTargetLedCount = Math.max(0, Math.min(Constants.MATRIX_PHYSICAL_LEDS,
                (mBatteryPercent * Constants.MATRIX_PHYSICAL_LEDS + 50) / 100));
        scheduleBatteryAnimation();
        
        // Schedule automatic dismissal for motion-triggered animations (like ParanoidGlyph)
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

    private void endChargingAnimation() {
        mHandler.removeCallbacks(mDismissChargingRunnable);
        mChargingOneShotActive = false;
        mBatteryDraining = false;
        resetChargingHoldState();
        // Clear our frame, which will resume music visualizer if it was active
        GlyphService.clearDisplayFrame();
        mMusicVisualizerWasActive = false;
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
        resetChargingHoldState();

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

    private void resetChargingHoldState() {
        mChargingHolding = false;
        mChargingStep = 0;
        mHoldStartTimeMs = 0L;
    }

    private void scheduleBatteryAnimation() {
        mHandler.removeCallbacks(mBatteryAnimation);
        mHandler.post(mBatteryAnimation);
    }

    private void drawBatteryFrame() {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        int[] rowWidths = Constants.BATTERY_ROW_WIDTHS;
        float brightnessScale = 1f;

        if (mBatteryDraining) {
            float startCount = Math.max(1f, mBatteryDrainStartLedCount);
            brightnessScale = Math.max(0f, Math.min(1f, mBatteryLitLedCount / startCount));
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
            GlyphBatteryText.draw(frame, mBatteryPercent,
                    Math.round(Constants.MAX_BRIGHTNESS_4095 * brightnessScale));
        }

        GlyphService.renderFrame(frame);
    }

    @Override
    public void onDestroy() {
        if (mSensorManager != null && mAccelerometer != null) {
            mSensorManager.unregisterListener(mMotionListener);
        }
        if (mSensorThread != null) {
            mSensorThread.quitSafely();
            mSensorThread = null;
            mSensorHandler = null;
        }
        if (mChargingOneShotActive || mBatteryDraining || mChargingHolding) {
            mChargingOneShotActive = false;
            mBatteryDraining = false;
            resetChargingHoldState();
            GlyphService.clearDisplayFrame();
        }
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
