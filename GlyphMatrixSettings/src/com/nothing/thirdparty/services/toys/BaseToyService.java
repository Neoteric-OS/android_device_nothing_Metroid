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

import java.util.Collections;
import java.util.List;
import java.util.Random;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.assets.GlyphAnimationAssets;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/**
 * Base class for Glyph toy services providing common functionality:
 * - Messenger for GlyphTouchButtonManager communication
 * - Optional battery state monitoring
 * - CSV frame loading from raw resources
 * - Frame rendering via GlyphService
 */
public abstract class BaseToyService extends Service {
    protected final Handler mHandler = new Handler(Looper.getMainLooper());
    protected final Random mRandom = new Random();

    protected final Messenger mMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message message) {
            if (message.what != Constants.MSG_GLYPH_TOY) return;
            Bundle data = message.getData();
            String event = data == null ? null : data.getString(Constants.MSG_GLYPH_TOY_DATA);
            if (Constants.EVENT_CHANGE.equals(event)) {
                mAod = false;
                onChange();
            } else if (Constants.EVENT_LONG_PRESS.equals(event)) {
                mAod = false;
                onLongPress();
            } else if (Constants.EVENT_AOD.equals(event)) {
                onAod();
            }
        }
    });

    protected ComponentName mOwner;
    protected boolean mAod = false;
    protected int mBatteryPercent = 0;
    protected boolean mCharging = false;
    private boolean mBatteryReceiverRegistered = false;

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

    /** Override and return {@code true} if the toy needs battery broadcast updates. */
    protected boolean needsBatteryUpdates() {
        return false;
    }

    /** Called when battery state changes. */
    protected void onBatteryChanged() {}

    /** Called when toy becomes active (non-AOD). */
    protected void onChange() {}

    /**
     * Called on a genuine long press of the glyph button. Toys that react to a
     * long press should override this. The default forwards to {@link #onChange()}.
     */
    protected void onLongPress() {
        onChange();
    }

    /** Called when toy enters AOD mode. */
    protected void onAod() {}

    /** Draw a frame to the glyph matrix. */
    protected boolean draw(int[] frame) {
        if (frame == null || frame.length != Constants.CELLS) return false;
        return GlyphService.renderToyFrame(mOwner, frame);
    }

    /** Load frames from a CSV raw resource by name. */
    protected List<int[]> readCsv(String resourceName) {
        try {
            return GlyphAnimationAssets.loadAsList(this, resourceName);
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }

    /** Convert a drawable resource to a matrix frame by name. */
    protected int[] drawableToFrame(String resourceName) {
        int resId = getResources().getIdentifier(resourceName, "drawable", getPackageName());
        if (resId == 0) return GlyphMatrixUtils.allocateFrame();
        Drawable drawable = getResources().getDrawable(resId, getTheme());
        if (drawable == null) return GlyphMatrixUtils.allocateFrame();

        Bitmap bitmap = Bitmap.createBitmap(
                Constants.MATRIX_GRID_SIZE, Constants.MATRIX_GRID_SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(0, 0, Constants.MATRIX_GRID_SIZE, Constants.MATRIX_GRID_SIZE);
        drawable.draw(canvas);
        int[] pixels = GlyphMatrixUtils.allocateFrame();
        bitmap.getPixels(pixels, 0, Constants.MATRIX_GRID_SIZE, 0, 0,
                Constants.MATRIX_GRID_SIZE, Constants.MATRIX_GRID_SIZE);
        bitmap.recycle();
        for (int i = 0; i < Constants.CELLS; i++) {
            int px = pixels[i];
            int alpha = Color.alpha(px);
            int luminance = (Color.red(px) * 54
                    + Color.green(px) * 183
                    + Color.blue(px) * 19) / 256;
            pixels[i] = (alpha > 64 && luminance > 96)
                    ? (luminance * Constants.MAX_BRIGHTNESS_2047 / 255) : 0;
        }
        return pixels;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mOwner = new ComponentName(this, getClass());

        if (needsBatteryUpdates()) {
            Intent sticky = registerReceiver(mBatteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            mBatteryReceiverRegistered = true;
            if (sticky != null) {
                int scale = Math.max(1, sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
                mBatteryPercent = Math.max(0, sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale);
                mCharging = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
        }

        onToyCreate();
    }

    /** Called after base initialization, override for toy-specific setup. */
    protected void onToyCreate() {}

    @Override
    public IBinder onBind(Intent intent) {
        return mMessenger.getBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        mHandler.removeCallbacksAndMessages(null);
        onToyUnbind();
        draw(GlyphMatrixUtils.EMPTY_FRAME);
        return false;
    }

    /** Called when toy is unbound. */
    protected void onToyUnbind() {}

    @Override
    public void onDestroy() {
        mHandler.removeCallbacksAndMessages(null);
        if (mBatteryReceiverRegistered) {
            try { unregisterReceiver(mBatteryReceiver); } catch (Exception ignored) {}
            mBatteryReceiverRegistered = false;
        }
        onToyDestroy();
        super.onDestroy();
    }

    /** Called before service destruction, override for cleanup. */
    protected void onToyDestroy() {}
}
