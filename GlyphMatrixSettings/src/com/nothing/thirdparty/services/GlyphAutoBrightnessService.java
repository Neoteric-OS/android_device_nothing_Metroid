/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services;

import android.app.Service;
import android.content.Intent;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Process;
import android.provider.Settings;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.R;

import java.util.List;

/**
 * Handles auto-brightness for Glyph Matrix using rear ambient light sensor.
 */
public class GlyphAutoBrightnessService extends Service implements SensorEventListener {
    private SensorManager mSensorManager;
    private Sensor mLightSensor;
    private HandlerThread mSensorThread;
    private Handler mHandler;
    private ContentObserver mSettingsObserver;

    private volatile boolean mEnabled = false;
    private boolean mListenerRegistered = false;
    private int mLastBrightnessValue = -1;

    // Auto brightness configuration from resources
    private int mSensorType = Sensor.TYPE_LIGHT;
    private int[] mAutoBrightnessLuxLevels;
    private int[] mAutoBrightnessValues;

    @Override
    public void onCreate() {
        super.onCreate();
        mSensorManager = getSystemService(SensorManager.class);
        mSensorThread = new HandlerThread("GlyphAutoBrightnessThread",
                Process.THREAD_PRIORITY_BACKGROUND);
        mSensorThread.start();
        mHandler = new Handler(mSensorThread.getLooper());

        // Load auto-brightness configuration from resources
        Resources res = getResources();
        mAutoBrightnessLuxLevels = res.getIntArray(R.array.glyph_auto_brightness_levels);
        mAutoBrightnessValues = res.getIntArray(R.array.glyph_auto_brightness_values);

        // Get light sensor
        if (mSensorManager != null) {
            String sensorName = res.getString(R.string.glyph_light_sensor);
            List<Sensor> sensors = mSensorManager.getSensorList(Sensor.TYPE_ALL);
            for (Sensor sensor : sensors) {
                if (sensorName.equals(sensor.getStringType())) {
                    mLightSensor = sensor;
                    mSensorType = sensor.getType();
                    break;
                }
            }
            if (mLightSensor == null) {
                mLightSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
            }
        }

        // Observe settings
        mSettingsObserver = new ContentObserver(mHandler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                updateSettings();
            }
        };
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.AUTO_BRIGHTNESS_ENABLED),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, mSettingsObserver);

        mHandler.post(this::updateSettings);
    }

    private void updateSettings() {
        mEnabled = Settings.Secure.getInt(getContentResolver(), Constants.AUTO_BRIGHTNESS_ENABLED, 0) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;

        GlyphService glyph = GlyphService.getInstance();
        if (mEnabled && mLightSensor != null && mSensorManager != null) {
            if (glyph != null) {
                glyph.setAutoBrightnessEnabled(true);
            }
            if (!mListenerRegistered) {
                mLastBrightnessValue = -1;
                mSensorManager.registerListener(this, mLightSensor,
                        SensorManager.SENSOR_DELAY_NORMAL, mHandler);
                mListenerRegistered = true;
            }
        } else {
            if (mListenerRegistered && mSensorManager != null && mLightSensor != null) {
                mSensorManager.unregisterListener(this, mLightSensor);
                mListenerRegistered = false;
            }
            mLastBrightnessValue = -1;
            // Auto-brightness disabled: restore user's manual brightness
            if (glyph != null) {
                glyph.setAutoBrightnessEnabled(false);
            }
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!mEnabled || event.sensor.getType() != mSensorType) return;

        float lux = Math.max(0f, event.values[0]);

        int[] luxLevels = mAutoBrightnessLuxLevels;
        int[] brightnessValues = mAutoBrightnessValues;
        if (luxLevels == null || luxLevels.length == 0
                || brightnessValues == null || brightnessValues.length == 0) {
            return;
        }

        // Find the appropriate brightness level index based on lux thresholds
        int luxIndex = 0;
        for (int i = 1; i < luxLevels.length; i++) {
            if (lux < luxLevels[i]) {
                break;
            }
            luxIndex = i;
        }

        int brightnessValue = brightnessValues[Math.min(luxIndex, brightnessValues.length - 1)];
        GlyphService glyph = GlyphService.getInstance();
        if (glyph == null) return;
        if (brightnessValue == mLastBrightnessValue) return;
        mLastBrightnessValue = brightnessValue;
        glyph.setAutoBrightnessEnabled(true);
        glyph.setAutoBrightnessValue(brightnessValue);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    public void onDestroy() {
        if (mSettingsObserver != null) {
            try { getContentResolver().unregisterContentObserver(mSettingsObserver); } catch (Exception ignored) {}
            mSettingsObserver = null;
        }
        if (mListenerRegistered && mLightSensor != null && mSensorManager != null) {
            mSensorManager.unregisterListener(this, mLightSensor);
            mListenerRegistered = false;
        }
        if (mHandler != null) {
            mHandler.removeCallbacksAndMessages(null);
        }
        if (mSensorThread != null) {
            mSensorThread.quitSafely();
            mSensorThread = null;
            mHandler = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
