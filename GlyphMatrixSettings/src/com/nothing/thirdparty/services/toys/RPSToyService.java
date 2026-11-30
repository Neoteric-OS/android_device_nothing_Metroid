/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/** Rock Paper Scissors toy with animation. */
public class RPSToyService extends BaseToyService {
    private List<int[]> mRps;
    private int[][] mResultFrames;

    @Override
    protected void onToyCreate() {
        mRps = readCsv(Constants.RAW_FINGER_GUESS);
        mResultFrames = new int[][] {
                drawableToFrame(Constants.DRAWABLE_IC_ROCK),
                drawableToFrame(Constants.DRAWABLE_IC_SCISSORS),
                drawableToFrame(Constants.DRAWABLE_IC_PAPER)
        };
    }

    @Override
    protected void onChange() {
        playRps();
    }

    @Override
    protected void onAod() {
        mAod = true;
        draw(GlyphMatrixUtils.EMPTY_FRAME);
    }

    private void playRps() {
        if (mRps == null || mRps.size() != 256) return;
        final int result = mRandom.nextInt(mResultFrames.length);
        final int[] frame = {0};
        mHandler.removeCallbacksAndMessages(null);
        mHandler.post(new Runnable() {
            @Override public void run() {
                if (frame[0] >= mRps.size()) {
                    draw(mResultFrames[result]);
                    return;
                }
                draw(mRps.get(frame[0]++));
                mHandler.postDelayed(this, 16);
            }
        });
    }
}