/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.render;

import com.nothing.thirdparty.constants.Constants;

import java.util.Arrays;

/**
 * Shared utilities for Glyph Matrix frame manipulation.
 * Centralizes common frame operations used across services, toys, and UI.
 */
public final class GlyphMatrixUtils {
    /** Shared immutable all-zero 25x25 frame for clearing or blanking. */
    public static final int[] EMPTY_FRAME = new int[Constants.CELLS];

    private GlyphMatrixUtils() {}

    /**
     * Allocates a new frame buffer for the 25x25 grid (625 cells).
     */
    public static int[] allocateFrame() {
        return new int[Constants.CELLS];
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
        gridToPhysicalInto(grid625, phys);
        return phys;
    }

    /**
     * Converts a 625-cell grid frame into an existing 489 physical LED buffer without allocating.
     */
    public static void gridToPhysicalInto(int[] grid625, int[] physOut) {
        if (grid625 == null || grid625.length < Constants.CELLS
                || physOut == null || physOut.length < Constants.MATRIX_PHYSICAL_LEDS) {
            return;
        }
        int idx = 0;
        for (int r = 0; r < Constants.MATRIX_GRID_SIZE; r++) {
            int offset = Constants.ROW_OFFSETS[r];
            int count = Constants.MATRIX_GRID_SIZE - 2 * offset;
            int rowBase = r * Constants.MATRIX_GRID_SIZE + offset;
            for (int c = 0; c < count; c++) {
                if (idx < Constants.MATRIX_PHYSICAL_LEDS) {
                    physOut[idx++] = grid625[rowBase + c];
                }
            }
        }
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