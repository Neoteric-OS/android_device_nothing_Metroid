/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import java.util.ArrayList;
import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/** Bottle toy with spinning animation. */
public class BottleToyService extends BaseToyService {
    private static final String TAG = "BottleToy";

    private List<int[]> mBottle;
    private List<int[]> mBottleBackground;
    private int mAnimationIndex = 16;

    @Override
    public ToyType getToyType() {
        return ToyType.BOTTLE;
    }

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
        draw(GlyphMatrixUtils.allocateFrame());
    }

    private void spinBottle() {
        if (mBottle == null || mBottle.size() != 16) { draw(GlyphMatrixUtils.allocateFrame()); return; }
        if (mBottleBackground == null || mBottleBackground.size() != 16) return;
        
        final List<int[]> sequence = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();
        int index = mAnimationIndex;
        
        // Stock Bottle steps backwards twice, performs a fast random spin,
        // decelerates through its fixed interval table, then settles with alternating background frames.
        for (int i = 0; i < 2; i++) {
            index--;
            sequence.add(mBottle.get(Math.abs(index) % 16)); delays.add(50L);
        }
        delays.set(1, 250L);
        index = Math.abs(index) % 16;
        int fastTurns = 17 + mRandom.nextInt(49);
        for (int i = 0; i < fastTurns; i++) {
            sequence.add(mBottle.get(index++ % 16)); delays.add(25L);
        }
        long[] slowDelays = {38,38,38,50,50,50,63,63,63,94,94,94,125,250,375,500};
        for (long delay : slowDelays) {
            sequence.add(mBottle.get(index++ % 16)); delays.add(delay);
        }
        for (int i = 1; i < 8; i++) {
            sequence.add((i % 2 == 0 ? mBottleBackground : mBottle).get(index++ % 16)); delays.add(250L);
        }
        mAnimationIndex = index;
        
        final int[] frame = {0};
        mHandler.removeCallbacksAndMessages(null);
        
        Runnable spin = new Runnable() {
            @Override public void run() {
                if (frame[0] >= sequence.size()) return;
                draw(sequence.get(frame[0]));
                long delay = delays.get(frame[0]++);
                mHandler.postDelayed(this, delay);
            }
        };
        mHandler.post(spin);
    }
}