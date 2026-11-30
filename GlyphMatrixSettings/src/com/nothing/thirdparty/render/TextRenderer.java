/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.render;


/**
 * Text rendering utilities for Glyph Matrix.
 * Handles drawing text glyphs and digits on the matrix.
 */
public final class TextRenderer {
    private TextRenderer() {}

    /**
     * Standard 5x7 digit glyphs (0-9 and %).
     * Each entry is a 5-row array of bit strings (LSB = leftmost).
     * Width varies: '1' is 3px, others are 4px or 5px.
     */
    private static final int[][] DIGIT_GLYPHS = {
        // 0: 4px wide
        {0b0110, 0b1001, 0b1001, 0b0000, 0b1001, 0b1001, 0b0110},
        // 1: 3px wide
        {0b000, 0b001, 0b001, 0b000, 0b001, 0b001, 0b000},
        // 2: 4px wide
        {0b0110, 0b0001, 0b0001, 0b0110, 0b1000, 0b1000, 0b0110},
        // 3: 4px wide
        {0b0110, 0b0001, 0b0001, 0b0110, 0b0001, 0b0001, 0b0110},
        // 4: 4px wide
        {0b0000, 0b1001, 0b1001, 0b0110, 0b0001, 0b0001, 0b0000},
        // 5: 4px wide
        {0b0110, 0b1000, 0b1000, 0b0110, 0b0001, 0b0001, 0b0110},
        // 6: 4px wide
        {0b0110, 0b1000, 0b1000, 0b0110, 0b1001, 0b1001, 0b0110},
        // 7: 4px wide
        {0b0110, 0b0001, 0b0001, 0b0000, 0b0001, 0b0001, 0b0000},
        // 8: 4px wide
        {0b0110, 0b1001, 0b1001, 0b0110, 0b1001, 0b1001, 0b0110},
        // 9: 4px wide
        {0b0110, 0b1001, 0b1001, 0b0110, 0b0001, 0b0001, 0b0110}
    };

    /**
     * Character widths for the standard digits.
     */
    private static final int[] DIGIT_WIDTHS = {4, 3, 4, 4, 4, 4, 4, 4, 4, 4};

    private static final String[] A_GLYPH = {"010", "101", "110", "100"};
    private static final String[] P_GLYPH = {"110", "101", "110", "100"};
    private static final String[] M_GLYPH = {"01010", "10101", "10101", "10101"};

    /**
     * Tall 4x7 digit glyphs matching the stock Glyph Matrix "tall" font.
     */
    private static final int[][] TALL_DIGIT_GLYPHS = {
        {0b0110, 0b1001, 0b1001, 0b0000, 0b1001, 0b1001, 0b0110},
        {0b0000, 0b0001, 0b0001, 0b0000, 0b0001, 0b0001, 0b0000},
        {0b0110, 0b0001, 0b0001, 0b0110, 0b1000, 0b1000, 0b0110},
        {0b0110, 0b0001, 0b0001, 0b0110, 0b0001, 0b0001, 0b0110},
        {0b0000, 0b1001, 0b1001, 0b0110, 0b0001, 0b0001, 0b0000},
        {0b0110, 0b1000, 0b1000, 0b0110, 0b0001, 0b0001, 0b0110},
        {0b0110, 0b1000, 0b1000, 0b0110, 0b1001, 0b1001, 0b0110},
        {0b0110, 0b0001, 0b0001, 0b0000, 0b0001, 0b0001, 0b0000},
        {0b0110, 0b1001, 0b1001, 0b0110, 0b1001, 0b1001, 0b0110},
        {0b0110, 0b1001, 0b1001, 0b0110, 0b0001, 0b0001, 0b0110}
    };

    private static final int TALL_DIGIT_WIDTH = 4;

    /**
     * Draws a single digit/character at the given position.
     *
     * @param frame Frame buffer (625 cells)
     * @param x Leftmost column (0-24)
     * @param y Top row (0-24)
     * @param digit Character to draw (0-9 or '%')
     * @param brightness Brightness value (0-2047)
     * @return Width of the drawn character in pixels
     */
    public static int drawDigit(int[] frame, int x, int y, char digit, int brightness) {
        int idx = digit - '0';
        if (idx < 0 || idx >= DIGIT_GLYPHS.length) return 0;

        int[] glyph = DIGIT_GLYPHS[idx];
        int width = DIGIT_WIDTHS[idx];
        int height = glyph.length;

        for (int row = 0; row < height; row++) {
            int rowBits = glyph[row];
            for (int col = 0; col < width; col++) {
                int bit = (rowBits >> (width - col - 1)) & 1;
                if (bit != 0) {
                    GlyphMatrixUtils.setPixel(frame, x + col, y + row, brightness);
                }
            }
        }
        return width;
    }

    /**
     * Draws a single digit using the 4x7 "tall" font used by stock Glyph toys.
     *
     * @param frame Frame buffer (625 cells)
     * @param x Leftmost column (0-24)
     * @param y Top row (0-24)
     * @param digit Digit character (0-9)
     * @param brightness Brightness value (0-2047)
     * @return Width of the drawn character in pixels
     */
    public static int drawTallDigit(int[] frame, int x, int y, char digit, int brightness) {
        int idx = digit - '0';
        if (idx < 0 || idx >= TALL_DIGIT_GLYPHS.length) return 0;

        int[] glyph = TALL_DIGIT_GLYPHS[idx];
        for (int row = 0; row < glyph.length; row++) {
            int rowBits = glyph[row];
            for (int col = 0; col < TALL_DIGIT_WIDTH; col++) {
                int bit = (rowBits >> (TALL_DIGIT_WIDTH - col - 1)) & 1;
                if (bit != 0) {
                    GlyphMatrixUtils.setPixel(frame, x + col, y + row, brightness);
                }
            }
        }
        return TALL_DIGIT_WIDTH;
    }

    /**
     * Draws a two-digit number (00-99) using the 4x7 "tall" font without allocations.
     */
    public static void drawTallTwoDigits(int[] frame, int x, int y, int value, int brightness, int spacing) {
        int clamped = Math.max(0, Math.min(99, value));
        int w = drawTallDigit(frame, x, y, (char) ('0' + (clamped / 10)), brightness);
        drawTallDigit(frame, x + w + spacing, y, (char) ('0' + (clamped % 10)), brightness);
    }

    /**
     * Draws a multi-line text glyph at the given position.
     * Each row is an array of bit strings (one per character column).
     */
    public static void drawTextGlyph(int[] frame, String[] rows, int x, int y, int brightness) {
        if (frame == null || rows == null) return;
        for (int row = 0; row < rows.length; row++) {
            String rowStr = rows[row];
            if (rowStr == null) continue;
            for (int col = 0; col < rowStr.length(); col++) {
                if (rowStr.charAt(col) == '1') {
                    GlyphMatrixUtils.setPixel(frame, x + col, y + row, brightness);
                }
            }
        }
    }

    /**
     * Draws a colon (two dots) at the given position.
     */
    public static void drawColon(int[] frame, int x, int yTop, int yBottom, int brightness) {
        GlyphMatrixUtils.setPixel(frame, x, yTop, brightness);
        GlyphMatrixUtils.setPixel(frame, x, yBottom, brightness);
    }

    /**
     * Draws AM/PM indicator at the given position.
     * Uses a 3x4 glyph for 'A'/'P' and a 5x4 glyph for 'M'.
     */
    public static void drawAmPm(int[] frame, int x, int y, boolean isPm, int brightness) {
        drawTextGlyph(frame, isPm ? P_GLYPH : A_GLYPH, x, y, brightness);
        drawTextGlyph(frame, M_GLYPH, x + 4, y, brightness);
    }
}
