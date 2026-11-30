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
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.GlyphAnimationAssets;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/**
 * Handles incoming call animations on the Glyph Matrix.
 * Runs on the main thread with animation callbacks.
 */
public class GlyphCallService extends Service {
    private static final String TAG = "GlyphCall";

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private volatile boolean mEnabled = false;
    private volatile boolean mPhoneRinging = false;
    private int mCallPulse = 0;
    private int mCallSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private int[][] mImportedCallFrames;
    private int mImportedCallSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private String mBundledCallFramesName;
    private int[][] mBundledCallFrames;

    private final BroadcastReceiver mPhoneStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(intent.getAction())) return;
            
            String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
            if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
                mPhoneRinging = true;
                GlyphService.claimDisplay();
                mCallSubscriptionId = intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
                        SubscriptionManager.getDefaultVoiceSubscriptionId());
                mCallPulse = 0;
                mImportedCallFrames = null;
                mHandler.removeCallbacks(mCallAnimation);
                mHandler.post(mCallAnimation);
            } else {
                mPhoneRinging = false;
                mHandler.removeCallbacks(mCallAnimation);
                if (!GlyphService.isVolumeVisible()) {
                    GlyphService.clearDisplayFrame();
                }
            }
        }
    };

    private final Runnable mCallAnimation = new Runnable() {
        @Override
        public void run() {
            if (!mEnabled || !mPhoneRinging) return;
            if (!GlyphService.canRender()) {
                mHandler.postDelayed(this, 100);
                return;
            }
            
            renderCallFrame();
            mCallPulse++;
            
            SharedPreferences prefs = getSharedPreferences(getPackageName() + "_preferences", MODE_PRIVATE);
            String style = prefs.getString(Constants.CALL_ANIMATION_SUB_PREFIX + mCallSubscriptionId, Constants.DEFAULT_CALL_ANIMATION_STYLE);
            mHandler.postDelayed(this, style.startsWith(Constants.PREFIX_RING)
                    ? Constants.CALL_ANIMATION_DELAY_RING : Constants.CALL_ANIMATION_DELAY_PULSE);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        
        // Register phone state receiver
        IntentFilter filter = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
        registerReceiver(mPhoneStateReceiver, filter);
        
        // Observe settings
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.CALL_ANIMATIONS_ENABLED),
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
        mEnabled = isEnabled(Constants.CALL_ANIMATIONS_ENABLED);
        if (!mEnabled) {
            mHandler.removeCallbacks(mCallAnimation);
            if (mPhoneRinging) {
                mPhoneRinging = false;
                if (!GlyphService.isVolumeVisible()) {
                    GlyphService.clearDisplayFrame();
                }
            }
        }
    }

    @Override
    public void onDestroy() {
        mHandler.removeCallbacks(mCallAnimation);
        if (mPhoneStateReceiver != null) {
            try { unregisterReceiver(mPhoneStateReceiver); } catch (Exception ignored) {}
        }
        if (mPhoneRinging) {
            mPhoneRinging = false;
            if (!GlyphService.isVolumeVisible()) {
                GlyphService.clearDisplayFrame();
            }
        }
        super.onDestroy();
    }

    private boolean isEnabled(String key) {
        return Settings.Secure.getInt(getContentResolver(), key, 0) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
    }

    public boolean isPhoneRinging() {
        return mPhoneRinging;
    }

    private void renderCallFrame() {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        SharedPreferences prefs = getSharedPreferences(getPackageName() + "_preferences", MODE_PRIVATE);
        String style = prefs.getString(Constants.CALL_ANIMATION_SUB_PREFIX + mCallSubscriptionId, Constants.DEFAULT_CALL_ANIMATION_STYLE);
        
        if (style.startsWith(Constants.PREFIX_RING)) {
            if (!style.equals(mBundledCallFramesName)) {
                mBundledCallFramesName = style;
                mBundledCallFrames = GlyphAnimationAssets.load(this, style);
            }
            if (mBundledCallFrames != null && mBundledCallFrames.length > 0) {
                GlyphService.renderFrame(mBundledCallFrames[mCallPulse % mBundledCallFrames.length]);
                return;
            }
        }
        
        if (Constants.ANIM_STYLE_COMPOSER.equals(style)) {
            int[][] frames = getImportedCallFrames();
            if (frames != null && frames.length > 0) {
                GlyphService.renderFrame(frames[mCallPulse % frames.length]);
                return;
            }
        }
        
        if (Constants.ANIM_STYLE_WAVE.equals(style)) {
            double phase = mCallPulse * 0.42;
            for (int x = 2; x < 23; x++) {
                double envelope = 2 + 6 * Math.abs(Math.sin((x + mCallPulse * 0.15) * Math.PI / 20));
                int y = 12 + (int) Math.round(envelope * Math.sin(x * 0.55 - phase));
                pixel(frame, x, y);
                pixel(frame, x, y + 1);
            }
        } else {
            double phase = (mCallPulse % 40) / 40.0;
            int radius = 3 + (int) Math.round(8 * (0.5 - 0.5 * Math.cos(phase * 2 * Math.PI)));
            circle(frame, radius, 0, 360, Constants.MAX_BRIGHTNESS_4095);
            circle(frame, Math.max(2, radius - 4), 0, 360, Constants.MAX_BRIGHTNESS_4095);
        }
        
        if (Constants.ANIM_STYLE_PULSE.equals(style) || Constants.ANIM_STYLE_WAVE.equals(style)) {
            drawStockCallIcon(frame);
        }
        
        GlyphService.renderFrame(frame);
    }

    private void drawStockCallIcon(int[] frame) {
        float autoBrightnessScale = GlyphService.getInstance() != null 
                ? GlyphService.getInstance().getAutoBrightnessScale() : 1.0f;
        
        String iconName = autoBrightnessScale < 0.5f
                ? Constants.DRAWABLE_IC_CALL_ANSWER_LOW : Constants.DRAWABLE_IC_CALL_ANSWER;
        int[] iconFrame = GlyphAnimationAssets.drawableMatrixFrame(
                getResources().getDrawable(getResources().getIdentifier(iconName, "drawable", getPackageName()), getTheme()));
        
        if (iconFrame != null && iconFrame.length == 625) {
            System.arraycopy(iconFrame, 0, frame, 0, 625);
        }
    }

    private int[][] getImportedCallFrames() {
        if (mImportedCallFrames != null && mImportedCallSubscriptionId == mCallSubscriptionId) {
            return mImportedCallFrames;
        }
        mImportedCallSubscriptionId = mCallSubscriptionId;
        File file = new File(new File(getFilesDir(), Constants.DIR_CALL_ANIMATIONS),
                Constants.CALL_ANIMATION_FILE_PREFIX + mCallSubscriptionId
                        + Constants.CALL_ANIMATION_FILE_EXT);
        if (!file.isFile()) return null;
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            int count = Math.min(7200, input.readInt());
            if (count <= 0) return null;
            int[][] frames = new int[count][Constants.CELLS];
            for (int f = 0; f < count; f++) for (int p = 0; p < Constants.CELLS; p++) {
                frames[f][p] = input.readUnsignedShort();
            }
            mImportedCallFrames = frames;
        } catch (Exception e) {
            Log.w(TAG, "Unable to read imported call animation", e);
            mImportedCallFrames = null;
        }
        return mImportedCallFrames;
    }

    private static void pixel(int[] frame, int x, int y) {
        GlyphMatrixUtils.setPixel(frame, x, y, Constants.MAX_BRIGHTNESS_4095);
    }

    private static void circle(int[] frame, int radius, int start, int end, int value) {
        for (int angle = start; angle < end; angle += 10) {
            double rad = Math.toRadians(angle);
            pixel(frame, 12 + (int) Math.round(radius * Math.cos(rad)),
                    12 + (int) Math.round(radius * Math.sin(rad)));
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
