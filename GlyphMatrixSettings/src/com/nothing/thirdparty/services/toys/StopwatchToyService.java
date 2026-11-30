/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import android.os.SystemClock;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;
import com.nothing.thirdparty.render.TextRenderer;

/**
 * Stopwatch toy ported from the stock Glyph Matrix stopwatch.
 * Shows minutes, seconds and centiseconds stacked on the matrix.
 * Long press starts, pauses and resets the timer.
 */
public class StopwatchToyService extends BaseToyService {
    private static final long MAX_ELAPSED_MS = 3_599_999L;
    private static final long RUNNING_TICK_MS = 10L;
    private static final long PAUSED_TICK_MS = 500L;
    private static final int HIGH_BRIGHTNESS = Constants.MAX_BRIGHTNESS_2047;
    private static final int LOW_BRIGHTNESS = 102 * Constants.MAX_BRIGHTNESS_2047 / 255;

    private enum State {
        INITIAL,
        RUNNING,
        PAUSED
    }

    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private State mState = State.INITIAL;
    private boolean mHighBrightness = true;
    private long mStartMs;
    private long mAccumulatedMs;

    private final Runnable mTick = this::tick;

    @Override
    protected void onToyCreate() {
        resetStopwatch();
    }

    @Override
    protected void onChange() {
        // Initial bind and toy previews use EVENT_CHANGE. Redraw the
        // current state without starting or stopping the timer.
        redraw();
    }

    @Override
    protected void onLongPress() {
        handleTimerControl();
    }

    @Override
    protected void onAod() {
        mAod = true;
        stopTicking();
    }

    @Override
    protected void onToyUnbind() {
        stopTicking();
    }

    @Override
    protected void onToyDestroy() {
        stopTicking();
    }

    private void handleTimerControl() {
        switch (mState) {
            case INITIAL:
                mState = State.RUNNING;
                mHighBrightness = true;
                mStartMs = SystemClock.elapsedRealtime();
                startTicking();
                break;
            case RUNNING:
                mState = State.PAUSED;
                mAccumulatedMs += SystemClock.elapsedRealtime() - mStartMs;
                startTicking();
                break;
            case PAUSED:
            default:
                resetStopwatch();
                break;
        }
    }

    private void resetStopwatch() {
        stopTicking();
        mState = State.INITIAL;
        mHighBrightness = true;
        mAccumulatedMs = 0;
        drawElapsed(0);
    }

    private void redraw() {
        long elapsed = mState == State.RUNNING
                ? SystemClock.elapsedRealtime() - mStartMs + mAccumulatedMs
                : mAccumulatedMs;
        drawElapsed(Math.min(elapsed, MAX_ELAPSED_MS));
    }

    private void tick() {
        long elapsed;
        long delay;
        if (mState == State.RUNNING) {
            mHighBrightness = true;
            elapsed = SystemClock.elapsedRealtime() - mStartMs + mAccumulatedMs;
            delay = RUNNING_TICK_MS;
        } else {
            mHighBrightness = !mHighBrightness;
            elapsed = mAccumulatedMs;
            delay = PAUSED_TICK_MS;
        }
        if (elapsed >= MAX_ELAPSED_MS) {
            mAccumulatedMs = MAX_ELAPSED_MS;
            mState = State.PAUSED;
            elapsed = MAX_ELAPSED_MS;
            delay = PAUSED_TICK_MS;
        }
        drawElapsed(elapsed);
        mHandler.postDelayed(mTick, delay);
    }

    private void startTicking() {
        mHandler.removeCallbacks(mTick);
        mHandler.post(mTick);
    }

    private void stopTicking() {
        mHandler.removeCallbacks(mTick);
    }

    private void drawElapsed(long elapsedMs) {
        int minutes = (int) (elapsedMs / 60000L);
        int seconds = (int) ((elapsedMs % 60000L) / 1000L);
        int centiseconds = (int) ((elapsedMs % 1000L) / 10L);
        int brightness = mHighBrightness ? HIGH_BRIGHTNESS : LOW_BRIGHTNESS;
        int[] frame = mFrameBuffer;
        GlyphMatrixUtils.clearFrame(frame);
        TextRenderer.drawTallTwoDigits(frame, 8, 1, minutes, brightness, 1);
        TextRenderer.drawTallTwoDigits(frame, 8, 9, seconds, brightness, 1);
        TextRenderer.drawTallTwoDigits(frame, 8, 17, centiseconds, brightness, 1);
        draw(frame);
    }
}
