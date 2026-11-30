/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.BatteryRenderer;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/** Battery toy showing charge level with optional skull at low battery. */
public class BatteryToyService extends BaseToyService {
    private static final long CHARGING_STEP_DELAY_MS = 150L;
    private static final long[] SKULL_DELAYS_MS = {5000L, 1000L, 2000L, 3000L};

    private static final String[] SKULL_RESOURCE_NAMES = {
        Constants.DRAWABLE_IC_BATTERY_SKULL_0,
        Constants.DRAWABLE_IC_BATTERY_SKULL_1,
        Constants.DRAWABLE_IC_BATTERY_SKULL_2
    };

    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private int[][] mSkullFrames;
    private int mBatteryChargeStep = 0;
    private int mBatteryChargeMaxStep = 0;
    private int mBatterySkullFrame = 0;
    private boolean mLastChargingState = false;

    @Override
    protected boolean needsBatteryUpdates() {
        return true;
    }

    @Override
    protected void onToyCreate() {
        mSkullFrames = new int[SKULL_RESOURCE_NAMES.length][];
        for (int i = 0; i < SKULL_RESOURCE_NAMES.length; i++) {
            mSkullFrames[i] = drawableToFrame(SKULL_RESOURCE_NAMES[i]);
        }
        mLastChargingState = mCharging;
    }

    @Override
    protected void onBatteryChanged() {
        if (mCharging != mLastChargingState) {
            mLastChargingState = mCharging;
            restartBatteryAnimation();
        } else if (!mCharging && mBatteryPercent <= 1 && !mAod) {
            restartBatteryAnimation();
        } else {
            drawBatteryFrame();
        }
    }

    @Override
    protected void onChange() {
        mLastChargingState = mCharging;
        restartBatteryAnimation();
    }

    @Override
    protected void onAod() {
        mAod = true;
        mLastChargingState = mCharging;
        restartBatteryAnimation();
    }

    private void restartBatteryAnimation() {
        mHandler.removeCallbacks(mBatteryAnimation);
        mBatteryChargeStep = 0;
        mBatterySkullFrame = 0;
        drawBatteryFrame();
        if (!mAod && (mCharging || mBatteryPercent <= 1)) {
            mHandler.postDelayed(mBatteryAnimation, mCharging ? CHARGING_STEP_DELAY_MS : 5000L);
        }
    }

    private final Runnable mBatteryAnimation = new Runnable() {
        @Override
        public void run() {
            if (mCharging && !mAod) {
                mBatteryChargeStep = mBatteryChargeStep > mBatteryChargeMaxStep ? 0 : mBatteryChargeStep + 1;
                drawBatteryFrame();
                mHandler.postDelayed(this, CHARGING_STEP_DELAY_MS);
            } else if (mBatteryPercent <= 1 && !mAod) {
                mBatterySkullFrame = (mBatterySkullFrame + 1) % SKULL_DELAYS_MS.length;
                drawBatteryFrame();
                mHandler.postDelayed(this, SKULL_DELAYS_MS[mBatterySkullFrame]);
            }
        }
    };

    private void drawBatteryFrame() {
        int[] frame = mFrameBuffer;
        GlyphMatrixUtils.clearFrame(frame);

        int boundaryRow = BatteryRenderer.drawBatteryBody(
                frame, BatteryRenderer.calculateTargetLedCount(mBatteryPercent),
                Constants.MAX_BRIGHTNESS_2047);
        mBatteryChargeMaxStep = boundaryRow;

        if (mCharging && !mAod && mBatteryChargeStep > 0) {
            BatteryRenderer.drawChargingPattern(frame, boundaryRow, mBatteryChargeStep);
        }

        BatteryRenderer.drawBatteryText(frame, mBatteryPercent, Constants.MAX_BRIGHTNESS_4095);

        if (mBatteryPercent <= 1 && !mAod && !mCharging && mSkullFrames != null) {
            BatteryRenderer.drawSkullOverlay(frame, mSkullFrames, mBatterySkullFrame);
        }

        draw(frame);
    }
}
