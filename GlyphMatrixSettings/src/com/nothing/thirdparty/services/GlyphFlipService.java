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
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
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
                    @Override public void onChange(boolean selfChange, android.net.Uri uri) {
                        updateSettings();
                    }
                });
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, new ContentObserver(mHandler) {
                    @Override public void onChange(boolean selfChange, android.net.Uri uri) {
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
            GlyphChargingService.onFlipChanged(true);
        } else {
            mAudioManager.setRingerMode(mPreviousRingerMode);
            if (!GlyphChargingService.onFlipChanged(false)) {
                GlyphService.clearDisplayFrame();
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    public void onDestroy() {
        if (mAccelerometer != null) mSensorManager.unregisterListener(this, mAccelerometer);
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
