/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

import java.io.InputStream;
import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/** Magic 8 Ball toy with shake gesture. */
public class Magic8ToyService extends BaseToyService implements SensorEventListener {
    private static final String TAG = "Magic8Toy";

    private SensorManager mSensors;
    private Sensor mAccelerometer;
    private Sensor mRotationVector;
    private long mLastShakeTime;
    private double mMagicPitch;
    private List<int[]> mMagicPreview;
    private List<int[]> mMagicLoading;

    @Override
    public ToyType getToyType() {
        return ToyType.MAGIC8;
    }

    @Override
    protected void onToyCreate() {
        mSensors = getSystemService(SensorManager.class);
        if (mSensors != null) {
            mAccelerometer = mSensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (mAccelerometer != null) mSensors.registerListener(this, mAccelerometer, SensorManager.SENSOR_DELAY_GAME);
            mRotationVector = mSensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            if (mRotationVector != null) mSensors.registerListener(this, mRotationVector, SensorManager.SENSOR_DELAY_GAME);
        }
        mMagicPreview = readCsv(Constants.RAW_MAGICBALL_PREVIEW);
        if (mMagicPreview != null && !mMagicPreview.isEmpty()) draw(mMagicPreview.get(0));
    }

    @Override
    protected void onToyDestroy() {
        if (mSensors != null) mSensors.unregisterListener(this);
    }

    @Override
    protected void onChange() {
        if (mMagicPreview != null && !mMagicPreview.isEmpty()) draw(mMagicPreview.get(0));
    }

    @Override
    protected void onAod() {
        mAod = true;
        if (mMagicPreview != null && !mMagicPreview.isEmpty()) draw(mMagicPreview.get(0));
        else draw(GlyphMatrixUtils.allocateFrame());
    }

    @Override
    protected void onActionDown() {
        // Touch button pressed - could trigger shake detection
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_ROTATION_VECTOR) {
            float[] rotation = new float[9];
            float[] orientation = new float[3];
            SensorManager.getRotationMatrixFromVector(rotation, event.values);
            SensorManager.getOrientation(rotation, orientation);
            mMagicPitch = Math.toDegrees(orientation[1]);
            return;
        }
        if (event.sensor.getType() != Sensor.TYPE_ACCELEROMETER) return;
        float magnitude = (float) Math.sqrt(event.values[0] * event.values[0]
                + event.values[1] * event.values[1] + event.values[2] * event.values[2]);
        long now = android.os.SystemClock.elapsedRealtime();
        if (Math.abs(magnitude - SensorManager.GRAVITY_EARTH) > 5.5f && now - mLastShakeTime > 1800) {
            mLastShakeTime = now;
            shakeMagic8();
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void shakeMagic8() {
        String loadingResource = Constants.RAW_MAGICBALL_LOAD_RESOURCES[mRandom.nextInt(Constants.RAW_MAGICBALL_LOAD_RESOURCES.length)];
        mMagicLoading = readCsv(loadingResource);
        if (mMagicLoading != null && !mMagicLoading.isEmpty()) {
            final int[] i = {0};
            mHandler.removeCallbacksAndMessages(null);
            mHandler.post(new Runnable() {
                @Override public void run() {
                    if (i[0] >= mMagicLoading.size()) { drawMagicAnswer(); return; }
                    draw(mMagicLoading.get(i[0]++)); mHandler.postDelayed(this, 20);
                }
            });
        } else drawMagicAnswer();
    }

    private void drawMagicAnswer() {
        String mood = mMagicPitch > 15.0 ? "positive" : mMagicPitch < -15.0 ? "negative" : "neutral";
        String asset = "magicball_" + mood + "_" + (1 + mRandom.nextInt(3));
        int resource = getResources().getIdentifier(asset, "raw", getPackageName());
        if (resource == 0) { draw(GlyphMatrixUtils.allocateFrame()); return; }
        try (InputStream stream = getResources().openRawResource(resource)) {
            Bitmap bitmap = BitmapFactory.decodeStream(stream);
            int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()]; bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
            int[] out = GlyphMatrixUtils.allocateFrame();
            for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) for (int x = 0; x < Constants.MATRIX_GRID_SIZE; x++) {
                int sx = x * bitmap.getWidth() / Constants.MATRIX_GRID_SIZE, sy = y * bitmap.getHeight() / Constants.MATRIX_GRID_SIZE;
                int color = pixels[sy * bitmap.getWidth() + sx];
                if (Color.alpha(color) > 96) {
                    int brightness = Constants.MAX_BRIGHTNESS_2047;
                    double radiusSquared = (x - 12) * (x - 12) + (y - 12) * (y - 12);
                    if (radiusSquared >= 9.5 * 9.5 && radiusSquared <= 10.5 * 10.5)
                        brightness = Math.max(10, Math.round(brightness * 0.66f));
                    else if (radiusSquared > 10.5 * 10.5 && radiusSquared <= 11.5 * 11.5)
                        brightness = Math.max(1, Math.round(brightness * 0.33f));
                    else if (radiusSquared > 11.5 * 11.5 && radiusSquared <= 12.5 * 12.5)
                        brightness = Math.max(1, Math.round(brightness * 0.05f));
                    out[y * Constants.MATRIX_GRID_SIZE + x] = brightness;
                }
            }
            draw(out); bitmap.recycle();
        } catch (Exception ignored) { draw(GlyphMatrixUtils.allocateFrame()); }
    }
}
