/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;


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
        {0b0110, 0b1001, 0b1001, 0b0110, 0b0001, 0b0001, 0b0110},
        // %: 5px wide (index 10)
        {0b01010, 0b10101, 0b10101, 0b10101}
    };

    /**
     * Character widths for the standard digits.
     */
    private static final int[] DIGIT_WIDTHS = {4, 3, 4, 4, 4, 4, 4, 4, 4, 4, 5};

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
        int idx = (digit == '%') ? 10 : (digit - '0');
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
     * Draws a text string at the given position.
     *
     * @param frame Frame buffer (625 cells)
     * @param x Leftmost column
     * @param y Top row
     * @param text Text to draw (digits and '%' only)
     * @param brightness Brightness value (0-2047)
     * @param spacing Horizontal spacing between characters
     * @return Total width drawn
     */
    public static int drawText(int[] frame, int x, int y, String text, int brightness, int spacing) {
        int totalWidth = 0;
        int cursorX = x;
        for (int i = 0; i < text.length(); i++) {
            int w = drawDigit(frame, cursorX, y, text.charAt(i), brightness);
            cursorX += w + spacing;
            totalWidth += w + spacing;
        }
        return totalWidth;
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
     * Draws a string of digits using the 4x7 "tall" font.
     *
     * @param frame Frame buffer (625 cells)
     * @param x Leftmost column
     * @param y Top row
     * @param text Text to draw (digits only)
     * @param brightness Brightness value (0-2047)
     * @param spacing Horizontal spacing between characters
     * @return Total width drawn
     */
    public static int drawTallText(int[] frame, int x, int y, String text, int brightness, int spacing) {
        int totalWidth = 0;
        int cursorX = x;
        for (int i = 0; i < text.length(); i++) {
            int w = drawTallDigit(frame, cursorX, y, text.charAt(i), brightness);
            cursorX += w + spacing;
            totalWidth += w + spacing;
        }
        return totalWidth;
    }

    /**
     * Draws a multi-line text glyph at the given position.
     * Each row is an array of bit strings (one per character column).
     *
     * @param frame Frame buffer (625 cells)
     * @param rows Array of row strings (each char = '0' or '1')
     * @param x Leftmost column
     * @param y Top row
     * @param brightness Brightness value (0-2047)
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
     * Draws a multi-line text glyph with variable-width characters.
     *
     * @param frame Frame buffer (625 cells)
     * @param rows Array of row arrays (one per character)
     * @param x Leftmost column
     * @param y Top row
     * @param brightness Brightness value (0-2047)
     */
    public static void drawTextGlyph(int[] frame, String[][] rows, int x, int y, int brightness) {
        if (frame == null || rows == null) return;
        for (int row = 0; row < rows.length; row++) {
            String[] rowChars = rows[row];
            if (rowChars == null) continue;
            int cursorX = x;
            for (String charStr : rowChars) {
                if (charStr == null) continue;
                for (int col = 0; col < charStr.length(); col++) {
                    if (charStr.charAt(col) == '1') {
                        GlyphMatrixUtils.setPixel(frame, cursorX + col, y + row, brightness);
                    }
                }
                cursorX += charStr.length() + 1; // +1 for inter-char spacing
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
        // AM/PM glyphs (3x4 for A/P, 4x4 for M)
        String[] aGlyph = {"010", "101", "110", "100"};
        String[] pGlyph = {"110", "101", "110", "100"};
        String[] mGlyph = {"01010", "10101", "10101", "10101"};

        drawTextGlyph(frame, isPm ? pGlyph : aGlyph, x, y, brightness);
        drawTextGlyph(frame, mGlyph, x + 4, y, brightness);
    }
}
