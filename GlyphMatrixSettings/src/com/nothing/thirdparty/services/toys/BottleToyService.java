/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import android.content.Context;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/** Bottle toy with spinning animation. */
public class BottleToyService extends BaseToyService {
    private static final long[] SLOW_DELAYS = {
            38, 38, 38, 50, 50, 50, 63, 63, 63, 94, 94, 94, 125, 250, 375, 500
    };
    private static final long FLASH_DELAY_MS = 250L;
    private static final long FLASH_HAPTIC_FALLBACK_MS = 40L;

    private List<int[]> mBottle;
    private List<int[]> mBottleBackground;
    private Vibrator mVibrator;
    private int mAnimationIndex = 0;
    private boolean mSpinning = false;

    @Override
    protected void onToyCreate() {
        mBottle = readCsv(Constants.RAW_BOTTLE_NO_BG);
        mBottleBackground = readCsv(Constants.RAW_BOTTLE_HAS_BG);
        mVibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
    }

    @Override
    protected void onChange() {
        // Initial bind and toy cycling use EVENT_CHANGE. Show the stationary
        // bottle without auto-spinning; long press triggers a spin.
        if (!mSpinning) {
            drawBottle();
        }
    }

    @Override
    protected void onLongPress() {
        spinBottle();
    }

    @Override
    protected void onAod() {
        mAod = true;
        mSpinning = false;
        mHandler.removeCallbacksAndMessages(null);
        draw(GlyphMatrixUtils.EMPTY_FRAME);
    }

    @Override
    protected void onToyUnbind() {
        mSpinning = false;
    }

    @Override
    protected void onToyDestroy() {
        mSpinning = false;
    }

    private void drawBottle() {
        if (mBottle == null || mBottle.size() != 16) {
            draw(GlyphMatrixUtils.EMPTY_FRAME);
            return;
        }
        draw(mBottle.get(Math.floorMod(mAnimationIndex, 16)));
    }

    private void spinBottle() {
        if (mBottle == null || mBottle.size() != 16) {
            draw(GlyphMatrixUtils.EMPTY_FRAME);
            return;
        }
        if (mBottleBackground == null || mBottleBackground.size() != 16) return;

        int fastTurns = 17 + mRandom.nextInt(49);
        int totalFrames = 2 + fastTurns + SLOW_DELAYS.length + 7;
        final int[][] sequence = new int[totalFrames][];
        final long[] delays = new long[totalFrames];
        final boolean[] flashHaptics = new boolean[totalFrames];
        int pos = 0;
        int index = mAnimationIndex;

        // Stock Bottle steps backwards twice, performs a fast random spin,
        // decelerates through its fixed interval table, then settles at its
        // final orientation and flashes the background with haptics.
        for (int i = 0; i < 2; i++) {
            index--;
            sequence[pos] = mBottle.get(Math.floorMod(index, 16));
            delays[pos++] = (i == 0) ? 50L : 250L;
        }
        index = Math.floorMod(index, 16);
        for (int i = 0; i < fastTurns; i++) {
            sequence[pos] = mBottle.get(index++ % 16);
            delays[pos++] = 25L;
        }
        for (long delay : SLOW_DELAYS) {
            sequence[pos] = mBottle.get(index++ % 16);
            delays[pos++] = delay;
        }
        int finalIndex = index % 16;
        for (int i = 1; i < 8; i++) {
            boolean showBackground = (i % 2 == 0);
            sequence[pos] = (showBackground ? mBottleBackground : mBottle).get(finalIndex);
            flashHaptics[pos] = showBackground;
            delays[pos++] = FLASH_DELAY_MS;
        }
        mAnimationIndex = finalIndex;

        final int[] frame = {0};
        mSpinning = true;
        mHandler.removeCallbacksAndMessages(null);

        mHandler.post(new Runnable() {
            @Override public void run() {
                if (frame[0] >= sequence.length) {
                    mSpinning = false;
                    return;
                }
                int current = frame[0]++;
                boolean rendered = draw(sequence[current]);
                if (rendered && flashHaptics[current]) {
                    vibrateFlash();
                }
                if (frame[0] < sequence.length) {
                    mHandler.postDelayed(this, delays[current]);
                } else {
                    mSpinning = false;
                }
            }
        });
    }

    private void vibrateFlash() {
        if (mVibrator == null || !mVibrator.hasVibrator()) return;
        try {
            mVibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK));
        } catch (Exception e) {
            mVibrator.vibrate(VibrationEffect.createOneShot(
                    FLASH_HAPTIC_FALLBACK_MS, VibrationEffect.DEFAULT_AMPLITUDE));
        }
    }
}