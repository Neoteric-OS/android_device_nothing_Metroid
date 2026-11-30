/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services;

import android.app.Service;
import android.content.Intent;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;

/**
 * Handles flip-to-glyph detection using accelerometer sensor.
 * Runs on the main thread with sensor event callbacks.
 */
public class GlyphFlipService extends Service implements SensorEventListener {
    private static final String TAG = "GlyphFlip";

    private static final float FLIP_ACCELERATION_THRESHOLD = 0.2f;
    private static final float FLIP_Z_THRESHOLD = -9.5f;
    private static final float FLIP_Z_THRESHOLD_LENIENT = -8.5f;
    private static final long FLIP_TIME_THRESHOLD_NANOS = 1_000_000_000L;
    // Keep the Lottie cadence and hold, extended for an 11-LED matrix diagonal.
    private static final int FLIP_ANIMATION_FPS = 30;
    private static final int FLIP_ANIMATION_LAST_FRAME = 29;
    private static final int FLIP_ANIMATION_GROW_LAST_FRAME = 10;
    private static final int FLIP_ANIMATION_COLLAPSE_FIRST_FRAME = 19;
    private static final int[] FLIP_DIAGONAL_CELLS = {
            7 * 25 + 17,
            8 * 25 + 16,
            9 * 25 + 15,
            10 * 25 + 14,
            11 * 25 + 13,
            12 * 25 + 12,
            13 * 25 + 11,
            14 * 25 + 10,
            15 * 25 + 9,
            16 * 25 + 8,
            17 * 25 + 7
    };

    private SensorManager mSensorManager;
    private Sensor mAccelerometer;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    
    private float mZAverage = 0f;
    private float mXYAccelerationAverage;
    private float mPreviousXYAcceleration;
    private long mPreviousAccelerationTime;
    private long mFaceDownSinceNanos;
    private boolean mZAccelerationFaceDown;
    private volatile boolean mFlipped = false;
    private volatile boolean mEnabled = false;
    private volatile boolean mFlipEnabled = false;
    private int mPreviousRingerMode = AudioManager.RINGER_MODE_NORMAL;
    private AudioManager mAudioManager;
    private boolean mFlipAnimationActive;
    private int mFlipAnimationFrame;
    private long mFlipAnimationStartUptimeMs;
    private final Runnable mFlipAnimationRunnable = this::advanceFlipAnimation;

    @Override
    public void onCreate() {
        super.onCreate();
        mSensorManager = getSystemService(SensorManager.class);
        mAudioManager = getSystemService(AudioManager.class);
        
        if (mSensorManager != null) {
            mAccelerometer = mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }
        
        // Observe settings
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

        updateSettings();
    }

    private void updateSettings() {
        mFlipEnabled = Settings.Secure.getInt(getContentResolver(), Constants.FLIP_TO_GLYPH, 0) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
        mEnabled = mFlipEnabled;
        
        if (mEnabled && mAccelerometer != null) {
            mSensorManager.registerListener(this, mAccelerometer, SensorManager.SENSOR_DELAY_NORMAL);
        } else {
            if (mAccelerometer != null) mSensorManager.unregisterListener(this, mAccelerometer);
            if (mFlipped) {
                onFlip(false);
            }
        }
    }

    public boolean isFlipped() {
        return mFlipped;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_ACCELEROMETER) return;

        float x = event.values[0];
        float y = event.values[1];
        float xyAcceleration = x * x + y * y;
        mXYAccelerationAverage = xyAcceleration + 0.5f * (mXYAccelerationAverage - xyAcceleration);
        float z = event.values[2];
        mZAverage = z + 0.5f * (mZAverage - z);

        if (Math.abs(mXYAccelerationAverage - mPreviousXYAcceleration)
                > FLIP_ACCELERATION_THRESHOLD) {
            mPreviousXYAcceleration = mXYAccelerationAverage;
            mPreviousAccelerationTime = event.timestamp;
        }
        
        boolean moving = event.timestamp - mPreviousAccelerationTime <= FLIP_TIME_THRESHOLD_NANOS;
        float zThreshold = mFlipped ? FLIP_Z_THRESHOLD_LENIENT : FLIP_Z_THRESHOLD;
        boolean faceDown = mZAverage < zThreshold;
        
        if (faceDown && !mZAccelerationFaceDown) {
            mFaceDownSinceNanos = event.timestamp;
            mZAccelerationFaceDown = true;
        } else if (!faceDown) {
            mZAccelerationFaceDown = false;
            mFaceDownSinceNanos = 0;
        }
        
        boolean faceDownLongEnough = faceDown && mZAccelerationFaceDown
                && event.timestamp - mFaceDownSinceNanos > FLIP_TIME_THRESHOLD_NANOS;
        
        if (!moving && faceDownLongEnough && !mFlipped) {
            onFlip(true);
        } else if (!faceDownLongEnough && mFlipped) {
            onFlip(false);
        }
    }

    private void onFlip(boolean flipped) {
        if (flipped && !mEnabled) return;
        if (flipped && GlyphService.isPhoneRinging()) return;
        if (flipped == mFlipped) return;
        
        mFlipped = flipped;
        GlyphService.setFlipped(flipped);

        if (flipped) {
            GlyphService.claimDisplay();
            mPreviousRingerMode = mAudioManager.getRingerMode();
            mAudioManager.setRingerMode(AudioManager.RINGER_MODE_SILENT);
            startFlipAnimation();
        } else {
            stopFlipAnimation();
            mAudioManager.setRingerMode(mPreviousRingerMode);
            GlyphService.clearDisplayFrame();
        }
    }

    private void startFlipAnimation() {
        stopFlipAnimation();
        mFlipAnimationActive = true;
        mFlipAnimationFrame = 0;
        mFlipAnimationStartUptimeMs = SystemClock.uptimeMillis();
        renderFlipAnimationFrame(0);
        scheduleNextFlipAnimationFrame();
    }

    private void advanceFlipAnimation() {
        if (!mFlipAnimationActive || !mFlipped) return;

        long elapsedMs = SystemClock.uptimeMillis() - mFlipAnimationStartUptimeMs;
        int frame = Math.min(FLIP_ANIMATION_LAST_FRAME,
                (int) (elapsedMs * FLIP_ANIMATION_FPS / 1_000L));
        if (frame > mFlipAnimationFrame) {
            mFlipAnimationFrame = frame;
            renderFlipAnimationFrame(frame);
        }

        if (frame >= FLIP_ANIMATION_LAST_FRAME) {
            mFlipAnimationActive = false;
            GlyphService.clearDisplayFrame();
            return;
        }
        scheduleNextFlipAnimationFrame();
    }

    private void scheduleNextFlipAnimationFrame() {
        long nextFrameTime = mFlipAnimationStartUptimeMs
                + ((long) (mFlipAnimationFrame + 1) * 1_000L / FLIP_ANIMATION_FPS);
        long delay = Math.max(0L, nextFrameTime - SystemClock.uptimeMillis());
        mHandler.postDelayed(mFlipAnimationRunnable, delay);
    }

    private void renderFlipAnimationFrame(int frame) {
        int litCount;
        if (frame <= FLIP_ANIMATION_GROW_LAST_FRAME) {
            litCount = frame + 1;
        } else if (frame < FLIP_ANIMATION_COLLAPSE_FIRST_FRAME) {
            litCount = FLIP_DIAGONAL_CELLS.length;
        } else {
            litCount = FLIP_ANIMATION_LAST_FRAME - frame;
        }

        int[] matrix = new int[Constants.MATRIX_TOTAL_CHANNELS];
        for (int i = 0; i < litCount; i++) {
            matrix[FLIP_DIAGONAL_CELLS[i]] = Constants.MAX_BRIGHTNESS_4095;
        }
        GlyphService.renderFrame(matrix);
    }

    private void stopFlipAnimation() {
        mFlipAnimationActive = false;
        mHandler.removeCallbacks(mFlipAnimationRunnable);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    public void onDestroy() {
        if (mAccelerometer != null) mSensorManager.unregisterListener(this, mAccelerometer);
        stopFlipAnimation();
        GlyphService.clearDisplayFrame();
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
