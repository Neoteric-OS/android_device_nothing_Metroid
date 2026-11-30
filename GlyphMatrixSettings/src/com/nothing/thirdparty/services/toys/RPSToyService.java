/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/** Rock Paper Scissors toy with animation. */
public class RPSToyService extends BaseToyService {
    private static final String TAG = "RPSToy";

    private List<int[]> mRps;

    @Override
    public ToyType getToyType() {
        return ToyType.RPS;
    }

    @Override
    protected void onToyCreate() {
        mRps = readCsv(Constants.RAW_FINGER_GUESS);
    }

    @Override
    protected void onChange() {
        playRps();
    }

    @Override
    protected void onAod() {
        mAod = true;
        draw(GlyphMatrixUtils.allocateFrame());
    }

    private void playRps() {
        if (mRps == null || mRps.size() != 256) return;
        final int result = mRandom.nextInt(3);
        final int[] frame = {0};
        mHandler.removeCallbacksAndMessages(null);
        mHandler.post(new Runnable() {
            @Override public void run() {
                if (frame[0] >= mRps.size()) {
                    String iconName = (result == 0 ? Constants.DRAWABLE_IC_ROCK :
                            result == 1 ? Constants.DRAWABLE_IC_SCISSORS : Constants.DRAWABLE_IC_PAPER);
                    draw(drawableToFrame(iconName));
                    return;
                }
                draw(mRps.get(frame[0]++));
                mHandler.postDelayed(this, 16);
            }
        });
    }
}