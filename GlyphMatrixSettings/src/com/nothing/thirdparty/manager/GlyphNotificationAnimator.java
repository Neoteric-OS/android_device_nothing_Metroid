/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.manager;

import android.os.Handler;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.GlyphService.AnimationType;
import com.nothing.thirdparty.constants.Constants;

/**
 * Plays one-shot Glyph notification animations (stock frame sequences, composer
 * animations with per-frame delays, or fallback circular sweep) and optional
 * trailing essential-notification icons.
 */
public final class GlyphNotificationAnimator {
    private final Handler mHandler;
    private final Runnable mAcquireWakeLock;

    private int[] mPendingNotificationIcon;
    private int[][] mPendingNotificationFrames;
    private int[] mPendingFrameDelaysUs;
    private int mNotificationAnimationFrame = 0;

    private final Runnable mFrameRunnable = new Runnable() {
        @Override
        public void run() {
            if (!GlyphService.canRenderAnimation(AnimationType.NOTIFICATION)) {
                finish();
                return;
            }
            if (mPendingNotificationFrames != null
                    && mNotificationAnimationFrame < mPendingNotificationFrames.length) {
                GlyphService.renderAnimationFrame(AnimationType.NOTIFICATION,
                        mPendingNotificationFrames[mNotificationAnimationFrame]);
                long delayMs = 40;
                if (mPendingFrameDelaysUs != null
                        && mNotificationAnimationFrame < mPendingFrameDelaysUs.length) {
                    delayMs = Math.max(1, mPendingFrameDelaysUs[mNotificationAnimationFrame] / 1000);
                }
                mNotificationAnimationFrame++;
                mHandler.postDelayed(this, delayMs);
                return;
            }
            if (mNotificationAnimationFrame >= (mPendingNotificationFrames == null ? 8
                    : mPendingNotificationFrames.length)) {
                int[] icon = mPendingNotificationIcon;
                mPendingNotificationIcon = null;
                mPendingNotificationFrames = null;
                mPendingFrameDelaysUs = null;
                if (icon == null) {
                    finish();
                } else {
                    GlyphService.renderAnimationFrame(AnimationType.NOTIFICATION, icon);
                }
                return;
            }
            int[] frame = new int[Constants.CELLS];
            int activeEnd = (mNotificationAnimationFrame + 1) * 45;
            for (int angle = 0; angle < activeEnd; angle += 4) {
                double radians = Math.toRadians(angle - 90);
                int x = 12 + (int) Math.round(9 * Math.cos(radians));
                int y = 12 + (int) Math.round(9 * Math.sin(radians));
                if (x >= 0 && x < Constants.MATRIX_GRID_SIZE
                        && y >= 0 && y < Constants.MATRIX_GRID_SIZE) {
                    frame[y * Constants.MATRIX_GRID_SIZE + x] = Constants.MAX_BRIGHTNESS_4095;
                }
            }
            frame[12 * Constants.MATRIX_GRID_SIZE + 12] = Constants.MAX_BRIGHTNESS_4095;
            GlyphService.renderAnimationFrame(AnimationType.NOTIFICATION, frame);
            mNotificationAnimationFrame++;
            mHandler.postDelayed(this, 80);
        }
    };

    public GlyphNotificationAnimator(Handler handler, Runnable acquireWakeLock) {
        mHandler = handler;
        mAcquireWakeLock = acquireWakeLock;
    }

    public void play(int[][] animationFrames, int[] frameDelaysUs, int[] notificationIcon) {
        if (!GlyphService.requestAnimation(AnimationType.NOTIFICATION, this::onPreempted)) {
            return;
        }
        mPendingNotificationIcon = notificationIcon == null ? null : notificationIcon.clone();
        mPendingNotificationFrames = animationFrames == null ? null : animationFrames.clone();
        mPendingFrameDelaysUs = frameDelaysUs == null ? null : frameDelaysUs.clone();
        mHandler.removeCallbacks(mFrameRunnable);
        mNotificationAnimationFrame = 0;
        mAcquireWakeLock.run();
        mHandler.post(mFrameRunnable);
    }

    public void cancel() {
        mHandler.removeCallbacks(mFrameRunnable);
        mPendingNotificationIcon = null;
        mPendingNotificationFrames = null;
        mPendingFrameDelaysUs = null;
    }

    private void onPreempted() {
        if (GlyphService.canRenderAnimation(AnimationType.NOTIFICATION)) return;
        cancel();
    }

    private void finish() {
        cancel();
        GlyphService.releaseAnimation(AnimationType.NOTIFICATION);
    }
}
