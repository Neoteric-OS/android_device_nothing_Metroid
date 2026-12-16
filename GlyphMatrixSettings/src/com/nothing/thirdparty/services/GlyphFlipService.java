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
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/**
 * Handles flip-to-glyph detection using accelerometer sensor.
 */
public class GlyphFlipService extends Service implements SensorEventListener {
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
    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private HandlerThread mSensorThread;
    private Handler mSensorHandler;
    private ContentObserver mSettingsObserver;
    private boolean mListenerRegistered = false;

    private float mZAverage = 0f;
    private float mXYAccelerationAverage;
    private float mPreviousXYAcceleration;
    private long mPreviousAccelerationTime;
    private long mFaceDownSinceNanos;
    private boolean mZAccelerationFaceDown;
    private volatile boolean mFlipped = false;
    private volatile boolean mEnabled = false;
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

        mSettingsObserver = new ContentObserver(mHandler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                updateSettings();
            }
        };
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.FLIP_TO_GLYPH),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, mSettingsObserver);

        updateSettings();
    }

    private void updateSettings() {
        int defaultVal = getResources().getBoolean(R.bool.default_glyph_flip_to_glyph) ? 1 : 0;
        mEnabled = Settings.Secure.getInt(getContentResolver(), Constants.FLIP_TO_GLYPH, defaultVal) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;

        if (mEnabled && mAccelerometer != null && mSensorManager != null) {
            if (!mListenerRegistered) {
                if (mSensorThread == null) {
                    mSensorThread = new HandlerThread("GlyphFlipSensor",
                            Process.THREAD_PRIORITY_BACKGROUND);
                    mSensorThread.start();
                    mSensorHandler = new Handler(mSensorThread.getLooper());
                }
                mSensorManager.registerListener(this, mAccelerometer,
                        SensorManager.SENSOR_DELAY_NORMAL, mSensorHandler);
                mListenerRegistered = true;
            }
        } else {
            if (mListenerRegistered && mSensorManager != null && mAccelerometer != null) {
                mSensorManager.unregisterListener(this, mAccelerometer);
                mListenerRegistered = false;
            }
            if (mFlipped) {
                onFlip(false);
            }
        }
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
            mHandler.post(() -> onFlip(true));
        } else if (!faceDownLongEnough && mFlipped) {
            mHandler.post(() -> onFlip(false));
        }
    }

    private void onFlip(boolean flipped) {
        if (flipped && !mEnabled) return;
        if (flipped && GlyphService.isPhoneRinging()) return;
        if (flipped == mFlipped) return;

        mFlipped = flipped;
        GlyphService.setFlipped(flipped);

        if (flipped) {
            if (mAudioManager != null) {
                mPreviousRingerMode = mAudioManager.getRingerMode();
                mAudioManager.setRingerMode(AudioManager.RINGER_MODE_SILENT);
            }
            startFlipAnimation();
        } else {
            stopFlipAnimation(true);
            if (mAudioManager != null) {
                mAudioManager.setRingerMode(mPreviousRingerMode);
            }
        }
    }

    private void startFlipAnimation() {
        stopFlipAnimation(false);
        if (!GlyphService.requestAnimation(GlyphService.AnimationType.FLIP,
                this::onFlipAnimationPreempted)) {
            return;
        }
        mFlipAnimationActive = true;
        mFlipAnimationFrame = 0;
        mFlipAnimationStartUptimeMs = SystemClock.uptimeMillis();
        if (!renderFlipAnimationFrame(0)) {
            stopFlipAnimation(false);
            return;
        }
        scheduleNextFlipAnimationFrame();
    }

    private void advanceFlipAnimation() {
        if (!mFlipAnimationActive || !mFlipped) return;
        if (!GlyphService.canRenderAnimation(GlyphService.AnimationType.FLIP)) {
            stopFlipAnimation(false);
            return;
        }

        long elapsedMs = SystemClock.uptimeMillis() - mFlipAnimationStartUptimeMs;
        int frame = Math.min(FLIP_ANIMATION_LAST_FRAME,
                (int) (elapsedMs * FLIP_ANIMATION_FPS / 1_000L));
        if (frame > mFlipAnimationFrame) {
            mFlipAnimationFrame = frame;
            if (!renderFlipAnimationFrame(frame)) {
                stopFlipAnimation(false);
                return;
            }
        }

        if (frame >= FLIP_ANIMATION_LAST_FRAME) {
            stopFlipAnimation(true);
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

    private boolean renderFlipAnimationFrame(int frame) {
        int litCount;
        if (frame <= FLIP_ANIMATION_GROW_LAST_FRAME) {
            litCount = frame + 1;
        } else if (frame < FLIP_ANIMATION_COLLAPSE_FIRST_FRAME) {
            litCount = FLIP_DIAGONAL_CELLS.length;
        } else {
            litCount = FLIP_ANIMATION_LAST_FRAME - frame;
        }

        int[] matrix = mFrameBuffer;
        GlyphMatrixUtils.clearFrame(matrix);
        for (int i = 0; i < litCount; i++) {
            matrix[FLIP_DIAGONAL_CELLS[i]] = Constants.MAX_BRIGHTNESS_4095;
        }
        return GlyphService.renderAnimationFrame(GlyphService.AnimationType.FLIP, matrix);
    }

    private void onFlipAnimationPreempted() {
        if (GlyphService.canRenderAnimation(GlyphService.AnimationType.FLIP)) return;
        stopFlipAnimation(false);
    }

    private void stopFlipAnimation(boolean release) {
        boolean wasActive = mFlipAnimationActive;
        mFlipAnimationActive = false;
        mHandler.removeCallbacks(mFlipAnimationRunnable);
        if (release && wasActive) {
            GlyphService.releaseAnimation(GlyphService.AnimationType.FLIP);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    public void onDestroy() {
        if (mSettingsObserver != null) {
            try { getContentResolver().unregisterContentObserver(mSettingsObserver); } catch (Exception ignored) {}
            mSettingsObserver = null;
        }
        if (mListenerRegistered && mSensorManager != null && mAccelerometer != null) {
            mSensorManager.unregisterListener(this, mAccelerometer);
            mListenerRegistered = false;
        }
        if (mSensorThread != null) {
            mSensorThread.quitSafely();
            mSensorThread = null;
            mSensorHandler = null;
        }
        stopFlipAnimation(true);
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
