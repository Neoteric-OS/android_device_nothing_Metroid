/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import android.text.format.DateFormat;

import java.util.Calendar;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;
import com.nothing.thirdparty.render.TextRenderer;

/** Digital clock toy showing time on the matrix. */
public class DigitalClockToyService extends BaseToyService {
    private final Calendar mCalendar = Calendar.getInstance();
    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private boolean mIs24Hour;

    private final Runnable mClockTick = this::drawClock;

    @Override
    protected void onToyCreate() {
        mIs24Hour = DateFormat.is24HourFormat(this);
    }

    @Override
    protected void onChange() {
        mIs24Hour = DateFormat.is24HourFormat(this);
        drawClock();
    }

    @Override
    protected void onAod() {
        mAod = true;
        mIs24Hour = DateFormat.is24HourFormat(this);
        drawClock();
    }

    private void drawClock() {
        mHandler.removeCallbacks(mClockTick);
        long nowMs = System.currentTimeMillis();
        mCalendar.setTimeInMillis(nowMs);
        int hour24 = mCalendar.get(Calendar.HOUR_OF_DAY);
        int minute = mCalendar.get(Calendar.MINUTE);
        int displayHour = mIs24Hour ? hour24 : (hour24 % 12 == 0 ? 12 : hour24 % 12);
        boolean colonOn = mAod || (nowMs / 1000L) % 2L == 0L;

        int[] frame = mFrameBuffer;
        GlyphMatrixUtils.clearFrame(frame);
        int x = 2;
        x += TextRenderer.drawDigit(frame, x, 9, (char) ('0' + (displayHour / 10)), Constants.MAX_BRIGHTNESS_2047) + 1;
        x += TextRenderer.drawDigit(frame, x, 9, (char) ('0' + (displayHour % 10)), Constants.MAX_BRIGHTNESS_2047) + 1;
        if (colonOn) {
            TextRenderer.drawColon(frame, x, 11, 13, Constants.MAX_BRIGHTNESS_2047);
        }
        x += 2;
        x += TextRenderer.drawDigit(frame, x, 9, (char) ('0' + (minute / 10)), Constants.MAX_BRIGHTNESS_2047) + 1;
        TextRenderer.drawDigit(frame, x, 9, (char) ('0' + (minute % 10)), Constants.MAX_BRIGHTNESS_2047);

        if (!mIs24Hour) {
            TextRenderer.drawAmPm(frame, 8, 18, hour24 >= 12, Constants.MAX_BRIGHTNESS_2047);
        }
        draw(frame);
        long delayMs = mAod ? Math.max(1000L, 60_000L - (nowMs % 60_000L)) : 1000L;
        mHandler.postDelayed(mClockTick, delayMs);
    }
}