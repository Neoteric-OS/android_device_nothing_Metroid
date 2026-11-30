/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

public final class GlyphBatteryText {
    private static final int[][] DIGITS = {
            {6, 9, 9, 9, 6}, {1, 3, 5, 1, 1}, {14, 1, 6, 8, 15}, {14, 1, 7, 1, 14},
            {9, 9, 7, 1, 1}, {15, 8, 14, 1, 14}, {6, 8, 14, 9, 6}, {14, 1, 1, 1, 1},
            {6, 9, 6, 9, 6}, {14, 9, 15, 1, 14}, {0, 9, 2, 4, 9}
    };

    private GlyphBatteryText() {}

    public static void draw(int[] frame, int percent, int intensity) {
        String text = Math.max(0, Math.min(100, percent)) + "%";
        int[] widths = new int[text.length()];
        int width = Math.max(0, text.length() - 1);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            widths[i] = ch == '1' ? 4 : 5;
            width += widths[i];
        }
        int x = (25 - width) / 2;
        // Clear only the interior behind the digits. Clearing an extra pixel
        // on both sides erased the battery body's left and right rails at 100%.
        int left = Math.max(0, x);
        int right = Math.min(24, x + width - 1);
        for (int y = 9; y <= 15; y++) {
            for (int px = left; px <= right; px++) frame[y * 25 + px] = 0;
        }
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            int digit = ch == '%' ? 10 : ch - '0';
            int charWidth = widths[i];
            for (int row = 0; row < 5; row++) {
                for (int col = 0; col < charWidth; col++) {
                    int bit = (DIGITS[digit][row] >> (charWidth - col - 1)) & 1;
                    if (bit != 0) {
                        int px = x + col;
                        if (px >= 0 && px < 25) frame[(row + 10) * 25 + px] = intensity;
                    }
                }
            }
            x += charWidth + 1;
        }
    }
}
