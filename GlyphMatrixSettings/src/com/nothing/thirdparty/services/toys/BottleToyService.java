/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/** Bottle toy with spinning animation. */
public class BottleToyService extends BaseToyService {
    private static final long[] SLOW_DELAYS = {
            38, 38, 38, 50, 50, 50, 63, 63, 63, 94, 94, 94, 125, 250, 375, 500
    };

    private List<int[]> mBottle;
    private List<int[]> mBottleBackground;
    private int mAnimationIndex = 16;

    @Override
    protected void onToyCreate() {
        mBottle = readCsv(Constants.RAW_BOTTLE_NO_BG);
        mBottleBackground = readCsv(Constants.RAW_BOTTLE_HAS_BG);
    }

    @Override
    protected void onChange() {
        spinBottle();
    }

    @Override
    protected void onAod() {
        mAod = true;
        draw(GlyphMatrixUtils.EMPTY_FRAME);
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
        int pos = 0;
        int index = mAnimationIndex;

        // Stock Bottle steps backwards twice, performs a fast random spin,
        // decelerates through its fixed interval table, then settles with alternating background frames.
        for (int i = 0; i < 2; i++) {
            index--;
            sequence[pos] = mBottle.get(Math.abs(index) % 16);
            delays[pos++] = (i == 0) ? 50L : 250L;
        }
        index = Math.abs(index) % 16;
        for (int i = 0; i < fastTurns; i++) {
            sequence[pos] = mBottle.get(index++ % 16);
            delays[pos++] = 25L;
        }
        for (long delay : SLOW_DELAYS) {
            sequence[pos] = mBottle.get(index++ % 16);
            delays[pos++] = delay;
        }
        for (int i = 1; i < 8; i++) {
            sequence[pos] = (i % 2 == 0 ? mBottleBackground : mBottle).get(index++ % 16);
            delays[pos++] = 250L;
        }
        mAnimationIndex = index;

        final int[] frame = {0};
        mHandler.removeCallbacksAndMessages(null);

        mHandler.post(new Runnable() {
            @Override public void run() {
                if (frame[0] >= sequence.length) return;
                draw(sequence[frame[0]]);
                long delay = delays[frame[0]++];
                mHandler.postDelayed(this, delay);
            }
        });
    }
}