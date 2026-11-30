/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.render;

import com.nothing.thirdparty.constants.Constants;

/**
 * Battery rendering utilities for Glyph Matrix.
 * Handles battery body drawing, charging animation, and low-battery skull overlay.
 */
public final class BatteryRenderer {
    private BatteryRenderer() {}

    /**
     * Draws the battery body into the given frame using standard battery row widths.
     *
     * @param frame Frame buffer to draw into (625 cells)
     * @param ledCount Number of physical LEDs to light from bottom up [0, 489]
     * @param fillIntensity Brightness value for lit body pixels
     * @return The boundary row (highest lit row index) for charging animation
     */
    public static int drawBatteryBody(int[] frame, int ledCount, int fillIntensity) {
        if (frame == null || frame.length < Constants.CELLS) return -1;

        int remaining = GlyphMatrixUtils.clampPhysicalLedCount(ledCount);
        int boundaryRow = 24;

        for (int y = 24; y >= 0 && remaining > 0; y--) {
            int rowWidth = Constants.BATTERY_ROW_WIDTHS[y];
            int left = (Constants.MATRIX_GRID_SIZE - rowWidth) / 2;
            int rowBase = y * Constants.MATRIX_GRID_SIZE;
            for (int x = left; x < left + rowWidth && remaining > 0; x++) {
                frame[rowBase + x] = fillIntensity;
                remaining--;
            }
            if (remaining <= 0) {
                boundaryRow = y;
                break;
            }
        }

        return boundaryRow;
    }

    /**
     * Draws the charging animation pattern (checkerboard) on top of the battery body.
     *
     * @param frame Frame buffer with battery body already drawn
     * @param boundaryRow The lowest row with lit LEDs (from drawBatteryBody)
     * @param chargeStep Current animation step
     */
    public static void drawChargingPattern(int[] frame, int boundaryRow, int chargeStep) {
        if (frame == null || chargeStep <= 0) return;

        int firstRow = Math.max(0, boundaryRow - chargeStep + 1);
        for (int y = boundaryRow; y >= firstRow; y--) {
            int rowWidth = Constants.BATTERY_ROW_WIDTHS[y];
            int left = (Constants.MATRIX_GRID_SIZE - rowWidth) / 2;
            int rowBase = y * Constants.MATRIX_GRID_SIZE;
            for (int x = left; x < left + rowWidth; x++) {
                boolean lit = (y % 2 == 0) != (x % 2 == 0);
                frame[rowBase + x] = lit ? Constants.MAX_BRIGHTNESS_2047 : 0;
            }
        }
    }

    /**
     * Draws the battery percentage text using GlyphBatteryText.
     */
    public static void drawBatteryText(int[] frame, int displayedPercent, int textIntensity) {
        GlyphBatteryText.draw(frame, displayedPercent, textIntensity);
    }

    /**
     * Overlays skull animation frames for low battery.
     */
    public static void drawSkullOverlay(int[] frame, int[][] skullFrames, int skullFrame) {
        if (frame == null || skullFrames == null || skullFrames.length == 0) return;
        int skullIdx = Math.max(0, Math.min(skullFrame, skullFrames.length - 1));
        int[] skull = skullFrames[skullIdx];
        for (int i = 0; i < Constants.CELLS; i++) {
            if (skull[i] != 0) frame[i] = skull[i];
        }
    }

    /**
     * Calculates the target LED count for a given battery percentage.
     */
    public static int calculateTargetLedCount(int batteryPercent) {
        return GlyphMatrixUtils.clampPhysicalLedCount(
                (batteryPercent * Constants.MATRIX_PHYSICAL_LEDS + 50) / 100);
    }

    /**
     * Calculates fill intensity based on brightness scale.
     */
    public static int calculateFillIntensity(float brightnessScale) {
        return Math.round(Constants.MAX_BRIGHTNESS_2047 * brightnessScale);
    }

    /**
     * Calculates text intensity based on brightness scale.
     */
    public static int calculateTextIntensity(float brightnessScale) {
        return Math.round(Constants.MAX_BRIGHTNESS_4095 * brightnessScale);
    }

    /**
     * Computes brightness scale for draining animation.
     */
    public static float computeDrainBrightnessScale(float currentLedCount, float drainStartLedCount) {
        float startCount = Math.max(1f, drainStartLedCount);
        return Math.max(0f, Math.min(1f, currentLedCount / startCount));
    }
}