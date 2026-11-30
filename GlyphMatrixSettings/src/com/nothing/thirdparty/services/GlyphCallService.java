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
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.assets.GlyphAnimationAssets;
import com.nothing.thirdparty.assets.GlyphComposerFile;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/**
 * Handles incoming call animations on the Glyph Matrix.
 * Runs on the main thread with animation callbacks.
 */
public class GlyphCallService extends Service {
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private SharedPreferences mPrefs;
    private ContentObserver mSettingsObserver;
    private volatile boolean mEnabled = false;
    private volatile boolean mPhoneRinging = false;
    private int mCallPulse = 0;
    private int mCallSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private String mActiveCallStyle = Constants.DEFAULT_CALL_ANIMATION_STYLE;
    private GlyphComposerFile.MatrixAnimation mImportedCallAnimation;
    private int mImportedCallSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private String mImportedCallStyle;
    private long mNextCallFrameTime;
    private long mComposerFrameRemainderUs;
    private String mBundledCallFramesName;
    private int[][] mBundledCallFrames;
    private int[] mCachedCallIconNormal;
    private int[] mCachedCallIconLow;

    private final BroadcastReceiver mPhoneStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(intent.getAction())) return;

            String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
            if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
                mPhoneRinging = true;
                if (mEnabled) {
                    GlyphService.requestAnimation(GlyphService.AnimationType.CALL);
                }
                mCallSubscriptionId = intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
                        SubscriptionManager.getDefaultVoiceSubscriptionId());
                mActiveCallStyle = mPrefs.getString(
                        Constants.CALL_ANIMATION_SUB_PREFIX + mCallSubscriptionId,
                        Constants.DEFAULT_CALL_ANIMATION_STYLE);
                mCallPulse = 0;
                mImportedCallAnimation = null;
                mImportedCallStyle = null;
                mNextCallFrameTime = SystemClock.uptimeMillis();
                mComposerFrameRemainderUs = 0;
                mHandler.removeCallbacks(mCallAnimation);
                mHandler.post(mCallAnimation);
            } else {
                mPhoneRinging = false;
                mHandler.removeCallbacks(mCallAnimation);
                GlyphService.releaseAnimation(GlyphService.AnimationType.CALL);
            }
        }
    };

    private final Runnable mCallAnimation = new Runnable() {
        @Override
        public void run() {
            if (!mEnabled || !mPhoneRinging) return;
            if (!GlyphService.isAnimationActive(GlyphService.AnimationType.CALL)) {
                GlyphService.requestAnimation(GlyphService.AnimationType.CALL);
            }
            if (!GlyphService.canRenderAnimation(GlyphService.AnimationType.CALL)) {
                mHandler.postDelayed(this, 100);
                return;
            }

            long now = SystemClock.uptimeMillis();
            long delayMs = renderCallFrame();
            long next = Math.max(now, mNextCallFrameTime) + Math.max(1, delayMs);
            mNextCallFrameTime = next;
            mCallPulse++;

            mHandler.postAtTime(this, next);
        }
    };

    /** Converts a frame's microsecond delay to milliseconds, carrying the remainder. */
    private long composerFrameDelayMs(int frameDelayUs) {
        long totalUs = mComposerFrameRemainderUs + Math.max(1, frameDelayUs);
        long delayMs = totalUs / 1000;
        mComposerFrameRemainderUs = totalUs % 1000;
        if (delayMs < 1) {
            delayMs = 1;
            mComposerFrameRemainderUs = 0;
        }
        return delayMs;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mPrefs = getSharedPreferences(getPackageName() + "_preferences", MODE_PRIVATE);

        IntentFilter filter = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
        registerReceiver(mPhoneStateReceiver, filter);

        mSettingsObserver = new ContentObserver(mHandler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                updateSettings();
            }
        };
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.CALL_ANIMATIONS_ENABLED),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, mSettingsObserver);

        updateSettings();
    }

    private void updateSettings() {
        mEnabled = isEnabled(Constants.CALL_ANIMATIONS_ENABLED);
        if (!mEnabled) {
            mHandler.removeCallbacks(mCallAnimation);
            if (mPhoneRinging) {
                mPhoneRinging = false;
                GlyphService.releaseAnimation(GlyphService.AnimationType.CALL);
            }
        }
    }

    @Override
    public void onDestroy() {
        mHandler.removeCallbacks(mCallAnimation);
        if (mSettingsObserver != null) {
            try { getContentResolver().unregisterContentObserver(mSettingsObserver); } catch (Exception ignored) {}
            mSettingsObserver = null;
        }
        try { unregisterReceiver(mPhoneStateReceiver); } catch (Exception ignored) {}
        if (mPhoneRinging) {
            mPhoneRinging = false;
            GlyphService.releaseAnimation(GlyphService.AnimationType.CALL);
        }
        super.onDestroy();
    }

    private boolean isEnabled(String key) {
        return Settings.Secure.getInt(getContentResolver(), key, 0) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
    }

    /** Renders the current frame and returns how long it should stay visible. */
    private long renderCallFrame() {
        String style = mActiveCallStyle;

        if (style.startsWith(Constants.PREFIX_RING)) {
            if (!style.equals(mBundledCallFramesName)) {
                mBundledCallFramesName = style;
                mBundledCallFrames = GlyphAnimationAssets.load(this, style);
            }
            if (mBundledCallFrames != null && mBundledCallFrames.length > 0) {
                GlyphService.renderAnimationFrame(GlyphService.AnimationType.CALL,
                        mBundledCallFrames[mCallPulse % mBundledCallFrames.length]);
                return Constants.CALL_ANIMATION_DELAY_RING;
            }
        }

        if (GlyphComposerFile.isComposerStyle(style)) {
            GlyphComposerFile.MatrixAnimation animation = getImportedCallAnimation();
            if (animation != null && animation.frameCount() > 0) {
                int index = mCallPulse % animation.frameCount();
                GlyphService.renderAnimationFrame(GlyphService.AnimationType.CALL,
                        animation.frames[index]);
                return composerFrameDelayMs(animation.frameDelayUs(index));
            }
        }

        int[] frame = mFrameBuffer;
        GlyphMatrixUtils.clearFrame(frame);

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
            circle(frame, radius, 0, 360);
            circle(frame, Math.max(2, radius - 4), 0, 360);
        }

        if (Constants.ANIM_STYLE_PULSE.equals(style) || Constants.ANIM_STYLE_WAVE.equals(style)) {
            drawStockCallIcon(frame);
        }

        GlyphService.renderAnimationFrame(GlyphService.AnimationType.CALL, frame);
        return style.startsWith(Constants.PREFIX_RING)
                ? Constants.CALL_ANIMATION_DELAY_RING : Constants.CALL_ANIMATION_DELAY_PULSE;
    }

    private void drawStockCallIcon(int[] frame) {
        GlyphService glyph = GlyphService.getInstance();
        boolean low = glyph != null && glyph.getAutoBrightnessScale() < 0.5f;
        int[] iconFrame = getStockCallIcon(low);
        if (iconFrame != null && iconFrame.length == Constants.CELLS) {
            for (int i = 0; i < Constants.CELLS; i++) {
                if (iconFrame[i] != 0) frame[i] = iconFrame[i];
            }
        }
    }

    private int[] getStockCallIcon(boolean low) {
        int[] cached = low ? mCachedCallIconLow : mCachedCallIconNormal;
        if (cached != null) return cached;
        String iconName = low ? Constants.DRAWABLE_IC_CALL_ANSWER_LOW : Constants.DRAWABLE_IC_CALL_ANSWER;
        int resId = getResources().getIdentifier(iconName, "drawable", getPackageName());
        if (resId == 0) return null;
        Drawable drawable = getResources().getDrawable(resId, getTheme());
        int[] rendered = GlyphAnimationAssets.drawableMatrixFrame(drawable);
        if (low) mCachedCallIconLow = rendered;
        else mCachedCallIconNormal = rendered;
        return rendered;
    }

    private GlyphComposerFile.MatrixAnimation getImportedCallAnimation() {
        if (mImportedCallAnimation != null
                && mImportedCallSubscriptionId == mCallSubscriptionId
                && mActiveCallStyle.equals(mImportedCallStyle)) {
            return mImportedCallAnimation;
        }
        mImportedCallSubscriptionId = mCallSubscriptionId;
        mImportedCallStyle = mActiveCallStyle;
        mComposerFrameRemainderUs = 0;
        mImportedCallAnimation = GlyphComposerFile.readMatrixAnimation(
                this, mActiveCallStyle, 7200);
        return mImportedCallAnimation;
    }

    private static void pixel(int[] frame, int x, int y) {
        GlyphMatrixUtils.setPixel(frame, x, y, Constants.MAX_BRIGHTNESS_4095);
    }

    private static void circle(int[] frame, int radius, int start, int end) {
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
