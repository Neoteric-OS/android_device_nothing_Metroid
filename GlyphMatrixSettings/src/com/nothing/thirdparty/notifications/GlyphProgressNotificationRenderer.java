/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.notifications;

import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/** Builds seekbar-style Glyph Progress frames from notification extras. */
public final class GlyphProgressNotificationRenderer {
    private static final int BAR_LEFT = 0;
    private static final int BAR_RIGHT = 24;
    private static final int BAR_TOP = 10;
    private static final int BAR_BOTTOM = 14;
    private static final int THUMB_WIDTH = 4;

    private GlyphProgressNotificationRenderer() {}

    public static int[] frameFor(StatusBarNotification sbn) {
        Bundle extras = sbn.getNotification().extras;
        if (extras == null || extras.getBoolean("android.progressIndeterminate", false)) return null;
        int max = extras.getInt("android.progressMax", 0);
        if (max <= 0 || !extras.containsKey("android.progress")) return null;
        int value = Math.max(0, Math.min(max, extras.getInt("android.progress", 0)));
        return progressFrame((float) value / max);
    }

    private static int[] progressFrame(float progress) {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        int value = Math.round(Math.max(0f, Math.min(1f, progress)) * 100f);
        int trackBrightness = Constants.MAX_BRIGHTNESS_4095 / 5;
        int fillBrightness = Constants.MAX_BRIGHTNESS_4095;
        float fillLength = (BAR_RIGHT - BAR_LEFT + 1) * value / 100f;
        int fullCells = (int) fillLength;
        int partialBrightness = Math.round(fillBrightness * (fillLength - fullCells));

        // A five-row track remains slimmer than the original bar and leaves room for the thumb.
        for (int y = BAR_TOP; y <= BAR_BOTTOM; y++) {
            int inset = Constants.ROW_OFFSETS[y];
            int left = Math.max(inset, BAR_LEFT);
            int right = Math.min(24 - inset, BAR_RIGHT);
            for (int x = left; x <= right; x++) {
                int position = x - left;
                if (position < fullCells) {
                    GlyphMatrixUtils.setPixel(frame, x, y, fillBrightness);
                } else if (position == fullCells && partialBrightness > 0) {
                    GlyphMatrixUtils.setPixel(frame, x, y, partialBrightness);
                } else {
                    GlyphMatrixUtils.setPixel(frame, x, y, trackBrightness);
                }
            }
        }

        int thumbLeft = Math.round((BAR_RIGHT - BAR_LEFT + 1 - THUMB_WIDTH)
                * value / 100f);
        int gapX = thumbLeft - 1;
        if (gapX >= BAR_LEFT) {
            for (int y = BAR_TOP; y <= BAR_BOTTOM; y++) {
                GlyphMatrixUtils.setPixel(frame, gapX, y, 0);
            }
        }
        // Draw a 4-by-7 thumb last; its outer edge reaches each end of the full-width track.
        for (int y = 9; y <= 15; y++) {
            for (int x = thumbLeft; x < thumbLeft + THUMB_WIDTH; x++) {
                GlyphMatrixUtils.setPixel(frame, x, y, Constants.MAX_BRIGHTNESS_4095);
            }
        }
        return frame;
    }
}
