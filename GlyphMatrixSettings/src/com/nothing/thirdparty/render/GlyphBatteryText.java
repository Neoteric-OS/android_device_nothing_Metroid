/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.render;

public final class GlyphBatteryText {
    private static final int[][] DIGITS = {
            {6, 9, 9, 9, 6}, {1, 3, 5, 1, 1}, {14, 1, 6, 8, 15}, {14, 1, 7, 1, 14},
            {9, 9, 7, 1, 1}, {15, 8, 14, 1, 14}, {6, 8, 14, 9, 6}, {14, 1, 1, 1, 1},
            {6, 9, 6, 9, 6}, {14, 9, 15, 1, 14}, {0, 9, 2, 4, 9}
    };

    private GlyphBatteryText() {}

    public static void draw(int[] frame, int percent, int intensity) {
        int clamped = Math.max(0, Math.min(100, percent));
        int d0, d1, d2, d3, len;
        if (clamped == 100) {
            d0 = 1; d1 = 0; d2 = 0; d3 = 10; len = 4;
        } else if (clamped >= 10) {
            d0 = clamped / 10; d1 = clamped % 10; d2 = 10; d3 = 0; len = 3;
        } else {
            d0 = clamped; d1 = 10; d2 = 0; d3 = 0; len = 2;
        }
        int w0 = d0 == 1 ? 4 : 5;
        int w1 = d1 == 1 ? 4 : 5;
        int w2 = len >= 3 ? (d2 == 1 ? 4 : 5) : 0;
        int w3 = len == 4 ? 5 : 0;
        int width = (len - 1) + w0 + w1 + w2 + w3;
        int x = (25 - width) / 2;
        // Clear only the interior behind the digits. Clearing an extra pixel
        // on both sides erased the battery body's left and right rails at 100%.
        int left = Math.max(0, x);
        int right = Math.min(24, x + width - 1);
        for (int y = 9; y <= 15; y++) {
            int base = y * 25;
            for (int px = left; px <= right; px++) frame[base + px] = 0;
        }
        x = drawDigit(frame, d0, w0, x, intensity);
        x = drawDigit(frame, d1, w1, x, intensity);
        if (len >= 3) x = drawDigit(frame, d2, w2, x, intensity);
        if (len == 4) drawDigit(frame, d3, w3, x, intensity);
    }

    private static int drawDigit(int[] frame, int digit, int charWidth, int x, int intensity) {
        int[] glyph = DIGITS[digit];
        for (int row = 0; row < 5; row++) {
            int bits = glyph[row];
            int rowBase = (row + 10) * 25;
            for (int col = 0; col < charWidth; col++) {
                if (((bits >> (charWidth - col - 1)) & 1) != 0) {
                    int px = x + col;
                    if (px >= 0 && px < 25) frame[rowBase + px] = intensity;
                }
            }
        }
        return x + charWidth + 1;
    }
}
