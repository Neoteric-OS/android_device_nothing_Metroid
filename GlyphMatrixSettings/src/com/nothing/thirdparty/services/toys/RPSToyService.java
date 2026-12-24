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
    private int[] mCurrentFrame;
    private boolean mPlaying = false;

    @Override
    protected void onToyCreate() {
        mRps = readCsv(Constants.RAW_FINGER_GUESS);
        mResultFrames = new int[][] {
                drawableToFrame(Constants.DRAWABLE_IC_ROCK),
                drawableToFrame(Constants.DRAWABLE_IC_SCISSORS),
                drawableToFrame(Constants.DRAWABLE_IC_PAPER)
        };
        mCurrentFrame = (mRps != null && !mRps.isEmpty()) ? mRps.get(0) : mResultFrames[0];
    }

    @Override
    protected void onChange() {
        // Initial bind and toy cycling use EVENT_CHANGE. Show the idle/current
        // pose without auto-starting; long press plays a round.
        if (!mPlaying) {
            drawCurrentFrame();
        }
    }

    @Override
    protected void onLongPress() {
        playRps();
    }

    @Override
    protected void onAod() {
        mAod = true;
        mPlaying = false;
        mHandler.removeCallbacksAndMessages(null);
        draw(GlyphMatrixUtils.EMPTY_FRAME);
    }

    @Override
    protected void onToyUnbind() {
        mPlaying = false;
    }

    @Override
    protected void onToyDestroy() {
        mPlaying = false;
    }

    private void drawCurrentFrame() {
        if (mCurrentFrame != null) {
            draw(mCurrentFrame);
        } else {
            draw(GlyphMatrixUtils.EMPTY_FRAME);
        }
    }

    private void playRps() {
        if (mRps == null || mRps.size() != 256) return;
        final int result = mRandom.nextInt(mResultFrames.length);
        final int[] frame = {0};
        mPlaying = true;
        mHandler.removeCallbacksAndMessages(null);
        mHandler.post(new Runnable() {
            @Override public void run() {
                if (frame[0] >= mRps.size()) {
                    mPlaying = false;
                    mCurrentFrame = mResultFrames[result];
                    draw(mCurrentFrame);
                    return;
                }
                draw(mRps.get(frame[0]++));
                mHandler.postDelayed(this, 16);
            }
        });
    }
}