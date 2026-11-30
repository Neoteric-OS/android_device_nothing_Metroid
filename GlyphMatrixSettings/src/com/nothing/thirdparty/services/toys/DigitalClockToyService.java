/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import com.nothing.thirdparty.utils.TextRenderer;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;
import com.nothing.thirdparty.constants.Constants;

import android.text.format.DateFormat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Digital clock toy showing time on the matrix. */
public class DigitalClockToyService extends BaseToyService {
    private static final String TAG = "DigitalClockToy";

    private final Runnable mClockTick = new Runnable() {
        @Override public void run() { drawClock(); }
    };

    @Override
    public ToyType getToyType() {
        return ToyType.CLOCK;
    }

    @Override
    protected void onToyCreate() {
        drawClock();
    }

    @Override
    protected void onChange() {
        drawClock();
    }

    @Override
    protected void onAod() {
        mAod = true;
        drawClock();
    }

    private void drawClock() {
        mHandler.removeCallbacks(mClockTick);
        boolean is24Hour = DateFormat.is24HourFormat(this);
        SimpleDateFormat format = new SimpleDateFormat(is24Hour ? "HH:mm" : "hh:mm", Locale.US);
        String text = format.format(new Date());
        boolean colonOn = mAod || (System.currentTimeMillis() / 1000) % 2 == 0;
        int[] frame = GlyphMatrixUtils.allocateFrame();
        int x = 2;
        for (char c : text.toCharArray()) {
            if (c == ':') {
                if (colonOn) {
                    TextRenderer.drawColon(frame, x, 11, 13, Constants.MAX_BRIGHTNESS_2047);
                }
                x += 2;
                continue;
            }
            if (c >= '0' && c <= '9') {
                x += TextRenderer.drawDigit(frame, x, 9, c, Constants.MAX_BRIGHTNESS_2047) + 1;
            }
        }
        if (!is24Hour) {
            String marker = new SimpleDateFormat("a", Locale.US).format(new Date());
            TextRenderer.drawAmPm(frame, 8, 18, "PM".equals(marker), Constants.MAX_BRIGHTNESS_2047);
        }
        draw(frame);
        if (!mAod) mHandler.postDelayed(mClockTick, 1000);
    }
}