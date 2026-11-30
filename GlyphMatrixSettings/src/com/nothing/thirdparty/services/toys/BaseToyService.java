/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.GlyphTouchButtonManager;
import com.nothing.thirdparty.utils.GlyphAnimationAssets;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/**
 * Base class for Glyph toy services providing common functionality:
 * - Messenger for GlyphTouchButtonManager communication
 * - Battery state monitoring
 * - CSV frame loading from raw resources
 * - Frame rendering via GlyphService
 */
public abstract class BaseToyService extends Service {
    protected static final String TAG = "GlyphToy";

    protected final Handler mHandler = new Handler(Looper.getMainLooper());
    protected final Random mRandom = new Random();
    protected Vibrator mVibrator;

    protected final Messenger mMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message message) {
            if (message.what != Constants.MSG_GLYPH_TOY) return;
            Bundle data = message.getData();
            String event = data == null ? null : data.getString(Constants.MSG_GLYPH_TOY_DATA);
            if (Constants.EVENT_CHANGE.equals(event)) {
                mAod = false;
                onChange();
            }
            else if (Constants.EVENT_LONG_PRESS.equals(event)) {
                mAod = false;
                onLongPress();
            }
            else if (Constants.EVENT_AOD.equals(event)) onAod();
            else if (Constants.EVENT_ACTION_DOWN.equals(event)) onActionDown();
            else if (Constants.EVENT_ACTION_UP.equals(event)) onActionUp();
        }
    });

    protected ComponentName mOwner;
    protected boolean mAod = false;
    protected int mBatteryPercent = 0;
    protected boolean mCharging = false;

    protected final BroadcastReceiver mBatteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0);
            int scale = Math.max(1, intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
            int newPercent = Math.max(0, Math.min(100, level * 100 / scale));
            boolean newCharging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            if (newPercent != mBatteryPercent || newCharging != mCharging) {
                mBatteryPercent = newPercent;
                mCharging = newCharging;
                onBatteryChanged();
            }
        }
    };

    /**
     * Get the unique toy identifier.
     */
    public abstract ToyType getToyType();

    /**
     * Called when battery state changes.
     */
    protected void onBatteryChanged() {}

    /**
     * Called when toy becomes active (non-AOD).
     */
    protected void onChange() {}

    /**
     * Called on a genuine long press of the glyph button. Toys that react to a
     * long press should override this. The default keeps older toys working by
     * forwarding to {@link #onChange()}.
     */
    protected void onLongPress() {
        onChange();
    }

    /**
     * Called when toy enters AOD mode.
     */
    protected void onAod() {}

    /**
     * Called when touch button is pressed.
     */
    protected void onActionDown() {}

    /**
     * Called when touch button is released.
     */
    protected void onActionUp() {}

    /**
     * Draw a frame to the glyph matrix.
     */
    protected void draw(int[] frame) {
        if (frame == null || frame.length != Constants.CELLS) return;
        GlyphService.renderToyFrame(mOwner, frame);
    }

    /**
     * Load frames from a CSV raw resource by name.
     */
    protected List<int[]> readCsv(String resourceName) {
        List<int[]> frames = new ArrayList<>();
        try {
            frames = GlyphAnimationAssets.loadAsList(this, resourceName);
        } catch (Exception ignored) {}
        return frames;
    }

    /**
     * Load frames from a CSV raw resource by resource ID (backward compatibility).
     */
    @Deprecated
    protected List<int[]> readCsv(int resource) {
        List<int[]> frames = new ArrayList<>();
        try (InputStream stream = getResources().openRawResource(resource);
             BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.trim().split(",", -1);
                int[] frame = GlyphMatrixUtils.allocateFrame();
                int limit = Math.min(Constants.CELLS, fields.length);
                for (int i = 0; i < limit; i++) {
                    if (fields[i].isEmpty()) continue;
                    frame[i] = Integer.parseInt(fields[i].trim());
                }
                frames.add(frame);
            }
        } catch (Exception ignored) {}
        return frames;
    }

    /**
     * Convert a drawable resource to a matrix frame by name.
     */
    protected int[] drawableToFrame(String resourceName) {
        Drawable drawable = getResources().getDrawable(
            getResources().getIdentifier(resourceName, "drawable", getPackageName()),
            getTheme());
        if (drawable == null) return GlyphMatrixUtils.allocateFrame();
        
        Bitmap bitmap = Bitmap.createBitmap(Constants.MATRIX_GRID_SIZE, Constants.MATRIX_GRID_SIZE, android.graphics.Bitmap.Config.ARGB_8888);
        Canvas canvas = new android.graphics.Canvas(bitmap);
        drawable.setBounds(0, 0, Constants.MATRIX_GRID_SIZE, Constants.MATRIX_GRID_SIZE);
        drawable.draw(canvas);
        int[] pixels = GlyphMatrixUtils.allocateFrame();
        bitmap.getPixels(pixels, 0, Constants.MATRIX_GRID_SIZE, 0, 0, Constants.MATRIX_GRID_SIZE, Constants.MATRIX_GRID_SIZE);
        int[] out = GlyphMatrixUtils.allocateFrame();
        for (int i = 0; i < Constants.CELLS; i++) {
            int alpha = Color.alpha(pixels[i]);
            int luminance = (Color.red(pixels[i]) * 54
                    + Color.green(pixels[i]) * 183
                    + Color.blue(pixels[i]) * 19) / 256;
            if (alpha > 64 && luminance > 96) {
                out[i] = luminance * Constants.MAX_BRIGHTNESS_2047 / 255;
            }
        }
        bitmap.recycle();
        return out;
    }

    /**
     * Vibrate with haptic feedback.
     */
    protected void vibrate(int effect) {
        if (mVibrator == null || !mVibrator.hasVibrator()) return;
        try {
            mVibrator.vibrate(VibrationEffect.createPredefined(effect));
        } catch (Exception ignored) {
            mVibrator.vibrate(VibrationEffect.createOneShot(18, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mVibrator = getSystemService(Vibrator.class);
        mOwner = new ComponentName(this, getClass());
        
        Intent sticky = registerReceiver(mBatteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) {
            int scale = Math.max(1, sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
            mBatteryPercent = Math.max(0, sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale);
            mCharging = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        }
        
        onToyCreate();
    }

    /**
     * Called after base initialization, override for toy-specific setup.
     */
    protected void onToyCreate() {}

    @Override
    public IBinder onBind(Intent intent) {
        return mMessenger.getBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        mHandler.removeCallbacksAndMessages(null);
        onToyUnbind();
        draw(GlyphMatrixUtils.allocateFrame());
        return false;
    }

    /**
     * Called when toy is unbound.
     */
    protected void onToyUnbind() {}

    @Override
    public void onDestroy() {
        mHandler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(mBatteryReceiver); } catch (Exception ignored) {}
        onToyDestroy();
        super.onDestroy();
    }

    /**
     * Called before service destruction, override for cleanup.
     */
    protected void onToyDestroy() {}

    /**
     * Toy type enum for identification.
     */
    public enum ToyType {
        BATTERY, BOTTLE, RPS, SOLAR, CLOCK, MAGIC8, MIRROR, STOPWATCH
    }
}
