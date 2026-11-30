/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.hardware;

import android.content.Context;
import android.os.Handler;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.KeyEvent;

import com.nothing.thirdparty.constants.Constants;

/**
 * Deduplicates back-touch button input between broadcast and raw HAL key sources,
 * recognizes short-press / long-press / down / up gestures, and drives haptics.
 */
public final class GlyphTouchInputProcessor {
    private static final String TAG = "GlyphTouchInput";

    public enum TouchInputSource { UNSET, BROADCAST, RAW }

    public interface Listener {
        boolean isEnabled();
        void onInteractionStarted();
        void onShortPress();
        void onLongPress();
        void onActionDown();
        void onActionUp();
    }

    private final Handler mHandler;
    private final Vibrator mVibrator;
    private final Listener mListener;

    private TouchInputSource mTouchInputSource = TouchInputSource.UNSET;
    private boolean mIsDown = false;
    private boolean mIsLongPressTriggered = false;

    private final Runnable mLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mIsDown) return;
            mIsLongPressTriggered = true;
            Log.i(TAG, "Back Touch Button LONG_PRESS triggered");
            vibrateHeavy();
            mListener.onLongPress();
        }
    };

    public GlyphTouchInputProcessor(Context context, Handler handler, Listener listener) {
        mHandler = handler;
        mVibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
        mListener = listener;
    }

    public void resetPressState() {
        mIsDown = false;
        mIsLongPressTriggered = false;
        mHandler.removeCallbacks(mLongPressRunnable);
    }

    /**
     * Processes a touch event string from the Nothing touch broadcast ("1".."4").
     */
    public void handleTouchEvent(String ev) {
        Log.d(TAG, "handleTouchEvent: ev=" + ev + ", touchInputSource=" + mTouchInputSource);
        if (!mListener.isEnabled()) {
            Log.d(TAG, "handleTouchEvent: ignored (Glyph toys disabled)");
            return;
        }
        if (!isTouchEvent(ev) || !acceptTouchInputSource(TouchInputSource.BROADCAST)) {
            Log.d(TAG, "handleTouchEvent: rejected (ev=" + ev + ", source=" + mTouchInputSource + ")");
            return;
        }
        mHandler.post(() -> {
            mListener.onInteractionStarted();
            switch (ev) {
                case "1": // TOUCH_EVENT_PRESS
                    Log.i(TAG, "Touch event PRESS: cycling toy");
                    vibrateLightPress();
                    mListener.onShortPress();
                    vibrateLightRelease();
                    break;
                case "2": // TOUCH_EVENT_LONGPRESS
                    Log.i(TAG, "Touch event LONGPRESS: change event");
                    vibrateHeavy();
                    mListener.onLongPress();
                    break;
                case "3": // TOUCH_EVENT_ACTION_DOWN
                    Log.d(TAG, "Touch event ACTION_DOWN");
                    vibrateLightPress();
                    mListener.onActionDown();
                    break;
                case "4": // TOUCH_EVENT_ACTION_UP
                    Log.d(TAG, "Touch event ACTION_UP");
                    vibrateLightRelease();
                    mListener.onActionUp();
                    break;
                default:
                    Log.w(TAG, "Unknown touch event code: " + ev);
                    break;
            }
        });
    }

    public void handleKeyEvent(int keyCode, int action, TouchInputSource source) {
        if (keyCode != Constants.KEYCODE_AW9380X || !mListener.isEnabled()) {
            return;
        }
        if (!acceptTouchInputSource(source)) return;

        mHandler.post(() -> {
            mListener.onInteractionStarted();
            if (action == KeyEvent.ACTION_DOWN) {
                if (!mIsDown) {
                    mIsDown = true;
                    mIsLongPressTriggered = false;
                    vibrateLightPress();
                    mListener.onActionDown();
                    mHandler.postDelayed(mLongPressRunnable, Constants.LONG_PRESS_TIMEOUT_MS);
                }
            } else if (action == KeyEvent.ACTION_UP) {
                if (mIsDown) {
                    mIsDown = false;
                    mHandler.removeCallbacks(mLongPressRunnable);
                    vibrateLightRelease();

                    if (!mIsLongPressTriggered) {
                        Log.i(TAG, "Back Touch Button SHORT_PRESS: cycling toy");
                        mListener.onShortPress();
                    } else {
                        mListener.onActionUp();
                    }
                    mIsLongPressTriggered = false;
                }
            }
        });
    }

    public void vibrateLightPress() {
        vibrateEffect(VibrationEffect.EFFECT_CLICK, 20);
    }

    public void vibrateLightRelease() {
        vibrateEffect(VibrationEffect.EFFECT_TICK, 15);
    }

    public void vibrateHeavy() {
        vibrateEffect(VibrationEffect.EFFECT_HEAVY_CLICK, 60);
    }

    private synchronized boolean acceptTouchInputSource(TouchInputSource source) {
        if (mTouchInputSource == TouchInputSource.UNSET) {
            mTouchInputSource = source;
            Log.i(TAG, "Using " + source + " touch input");
        }
        boolean result = mTouchInputSource == source;
        if (!result) {
            Log.d(TAG, "acceptTouchInputSource: rejected source=" + source
                    + ", current=" + mTouchInputSource);
        }
        return result;
    }

    private static boolean isTouchEvent(String event) {
        return "1".equals(event) || "2".equals(event)
                || "3".equals(event) || "4".equals(event);
    }

    private void vibrateEffect(int effectId, long fallbackMs) {
        if (mVibrator != null && mVibrator.hasVibrator()) {
            try {
                mVibrator.vibrate(VibrationEffect.createPredefined(effectId));
            } catch (Exception e) {
                mVibrator.vibrate(VibrationEffect.createOneShot(fallbackMs,
                        VibrationEffect.DEFAULT_AMPLITUDE));
            }
        }
    }
}
