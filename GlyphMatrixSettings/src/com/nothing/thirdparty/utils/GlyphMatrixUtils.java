/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

import com.nothing.thirdparty.constants.Constants;

import java.util.Arrays;

/**
 * Shared utilities for Glyph Matrix frame manipulation.
 * Centralizes common frame operations used across services, toys, and UI.
 */
public final class GlyphMatrixUtils {
    private GlyphMatrixUtils() {}

    /**
     * Allocates a new frame buffer for the 25x25 grid (625 cells).
     */
    public static int[] allocateFrame() {
        return new int[Constants.CELLS];
    }

    /**
     * Allocates a new frame buffer for physical LEDs (489).
     */
    public static int[] allocatePhysicalFrame() {
        return new int[Constants.MATRIX_PHYSICAL_LEDS];
    }

    /**
     * Clears a frame buffer (sets all values to 0).
     */
    public static void clearFrame(int[] frame) {
        if (frame != null) {
            Arrays.fill(frame, 0);
        }
    }

    /**
     * Converts a 625-cell grid frame to 489 physical LED frame using ROW_OFFSETS mapping.
     */
    public static int[] gridToPhysical(int[] grid625) {
        if (grid625 == null || grid625.length < Constants.CELLS) {
            return grid625;
        }
        int[] phys = new int[Constants.MATRIX_PHYSICAL_LEDS];
        int idx = 0;
        for (int r = 0; r < Constants.MATRIX_GRID_SIZE; r++) {
            int offset = Constants.ROW_OFFSETS[r];
            int count = Constants.MATRIX_GRID_SIZE - 2 * offset;
            for (int c = 0; c < count; c++) {
                if (idx < Constants.MATRIX_PHYSICAL_LEDS) {
                    phys[idx++] = grid625[r * Constants.MATRIX_GRID_SIZE + offset + c];
                }
            }
        }
        return phys;
    }

    /**
     * Converts a 489 physical LED frame to 625-cell grid frame (inverse of gridToPhysical).
     * Missing grid positions are filled with 0.
     */
    public static int[] physicalToGrid(int[] physical489) {
        if (physical489 == null || physical489.length < Constants.MATRIX_PHYSICAL_LEDS) {
            return new int[Constants.CELLS];
        }
        int[] grid = new int[Constants.CELLS];
        int idx = 0;
        for (int r = 0; r < Constants.MATRIX_GRID_SIZE; r++) {
            int offset = Constants.ROW_OFFSETS[r];
            int count = Constants.MATRIX_GRID_SIZE - 2 * offset;
            for (int c = 0; c < count; c++) {
                if (idx < Constants.MATRIX_PHYSICAL_LEDS) {
                    grid[r * Constants.MATRIX_GRID_SIZE + offset + c] = physical489[idx++];
                }
            }
        }
        return grid;
    }

    /**
     * Sets a pixel in a grid frame (625 cells) with bounds checking.
     */
    public static void setPixel(int[] frame, int x, int y) {
        setPixel(frame, x, y, Constants.MAX_BRIGHTNESS_2047);
    }

    /**
     * Sets a pixel in a grid frame with specified brightness and bounds checking.
     */
    public static void setPixel(int[] frame, int x, int y, int brightness) {
        if (frame != null && x >= 0 && x < Constants.MATRIX_GRID_SIZE
                && y >= 0 && y < Constants.MATRIX_GRID_SIZE) {
            frame[y * Constants.MATRIX_GRID_SIZE + x] = brightness;
        }
    }

    /**
     * Sets a pixel with brightness scaled to MAX_BRIGHTNESS_2047.
     */
    public static void setPixelScaled(int[] frame, int x, int y, float scale) {
        setPixel(frame, x, y, Math.round(Constants.MAX_BRIGHTNESS_2047 * scale));
    }

    /**
     * Returns the grid index for a given (x, y) coordinate.
     */
    public static int gridIndex(int x, int y) {
        return y * Constants.MATRIX_GRID_SIZE + x;
    }

    /**
     * Clamps a value to the valid physical LED count range [0, 489].
     */
    public static int clampPhysicalLedCount(float value) {
        return Math.max(0, Math.min(Constants.MATRIX_PHYSICAL_LEDS, Math.round(value)));
    }

    /**
     * Clamps a value to the valid physical LED count range [0, 489] for int input.
     */
    public static int clampPhysicalLedCount(int value) {
        return Math.max(0, Math.min(Constants.MATRIX_PHYSICAL_LEDS, value));
    }

    /**
     * Clamps a value to the valid brightness range [0, 2047].
     */
    public static int clampBrightness2047(int value) {
        return Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_2047, value));
    }

    /**
     * Clamps a value to the valid brightness range [0, 4095].
     */
    public static int clampBrightness4095(int value) {
        return Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_4095, value));
    }

    /**
     * Applies a circular mask to a frame (for preview/circular LED effects).
     * Centers the mask at (12, 12) with the given radius.
     */
    public static void applyCircularMask(int[] frame, float radius) {
        if (frame == null || frame.length < Constants.CELLS) return;
        float cx = 12f, cy = 12f;
        float radiusSq = radius * radius;
        for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
            for (int x = 0; x < Constants.MATRIX_GRID_SIZE; x++) {
                float dx = x - cx;
                float dy = y - cy;
                if (dx * dx + dy * dy > radiusSq) {
                    frame[y * Constants.MATRIX_GRID_SIZE + x] = 0;
                }
            }
        }
    }

    /**
     * Draws a horizontal line in the frame.
     */
    public static void drawHorizontalLine(int[] frame, int y, int xStart, int xEnd, int brightness) {
        if (frame == null || y < 0 || y >= Constants.MATRIX_GRID_SIZE) return;
        int start = Math.max(0, Math.min(xStart, xEnd));
        int end = Math.min(Constants.MATRIX_GRID_SIZE - 1, Math.max(xStart, xEnd));
        int base = y * Constants.MATRIX_GRID_SIZE;
        for (int x = start; x <= end; x++) {
            frame[base + x] = brightness;
        }
    }

    /**
     * Draws a vertical line in the frame.
     */
    public static void drawVerticalLine(int[] frame, int x, int yStart, int yEnd, int brightness) {
        if (frame == null || x < 0 || x >= Constants.MATRIX_GRID_SIZE) return;
        int start = Math.max(0, Math.min(yStart, yEnd));
        int end = Math.min(Constants.MATRIX_GRID_SIZE - 1, Math.max(yStart, yEnd));
        for (int y = start; y <= end; y++) {
            frame[y * Constants.MATRIX_GRID_SIZE + x] = brightness;
        }
    }

    /**
     * Draws a rectangle outline in the frame.
     */
    public static void drawRect(int[] frame, int x, int y, int width, int height, int brightness) {
        drawHorizontalLine(frame, y, x, x + width - 1, brightness);
        drawHorizontalLine(frame, y + height - 1, x, x + width - 1, brightness);
        drawVerticalLine(frame, x, y, y + height - 1, brightness);
        drawVerticalLine(frame, x + width - 1, y, y + height - 1, brightness);
    }

    /**
     * Fills a rectangular region in the frame.
     */
    public static void fillRect(int[] frame, int x, int y, int width, int height, int brightness) {
        if (frame == null) return;
        int yEnd = Math.min(Constants.MATRIX_GRID_SIZE, y + height);
        int xEnd = Math.min(Constants.MATRIX_GRID_SIZE, x + width);
        for (int yy = Math.max(0, y); yy < yEnd; yy++) {
            int base = yy * Constants.MATRIX_GRID_SIZE;
            for (int xx = Math.max(0, x); xx < xEnd; xx++) {
                frame[base + xx] = brightness;
            }
        }
    }
}