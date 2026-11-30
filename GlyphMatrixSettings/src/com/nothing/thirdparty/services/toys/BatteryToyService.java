/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import java.util.ArrayList;
import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.BatteryRenderer;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

/** Battery toy showing charge level with optional skull at low battery. */
public class BatteryToyService extends BaseToyService {
    private static final String TAG = "BatteryToy";
    private static final long CHARGING_STEP_DELAY_MS = 150L;

    private List<int[]> mSkullFrames;
    private int mBatteryChargeStep = 0;
    private int mBatteryChargeMaxStep = 0;
    private int mBatterySkullFrame = 0;
    private boolean mLastChargingState = false;

    private static final String[] SKULL_RESOURCE_NAMES = {
        Constants.DRAWABLE_IC_BATTERY_SKULL_0,
        Constants.DRAWABLE_IC_BATTERY_SKULL_1,
        Constants.DRAWABLE_IC_BATTERY_SKULL_2
    };

    @Override
    public ToyType getToyType() {
        return ToyType.BATTERY;
    }

    @Override
    protected void onToyCreate() {
        mSkullFrames = new ArrayList<>();
        for (String name : SKULL_RESOURCE_NAMES) {
            mSkullFrames.add(drawableToFrame(name));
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
        mAod = false;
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
                mBatterySkullFrame = (mBatterySkullFrame + 1) % 4;
                drawBatteryFrame();
                long[] delays = {5000L, 1000L, 2000L, 3000L};
                mHandler.postDelayed(this, delays[mBatterySkullFrame]);
            }
        }
    };

    private void drawBatteryFrame() {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        int[] displayedPercent = new int[1];

        int boundaryRow = BatteryRenderer.drawBatteryBody(
                frame, mBatteryPercent, mCharging, mAod, 1f, displayedPercent);
        mBatteryChargeMaxStep = boundaryRow;

        if (mCharging && !mAod && mBatteryChargeStep > 0) {
            BatteryRenderer.drawChargingPattern(frame, boundaryRow, mBatteryChargeStep);
        }

        BatteryRenderer.drawBatteryText(frame, displayedPercent[0], Constants.MAX_BRIGHTNESS_4095);

        if (mBatteryPercent <= 1 && !mAod && !mCharging && mSkullFrames != null && !mSkullFrames.isEmpty()) {
            BatteryRenderer.drawSkullOverlay(frame, mSkullFrames.toArray(new int[0][]), mBatterySkullFrame);
        }

        draw(frame);
    }
}
