/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

import com.nothing.thirdparty.constants.Constants;

/**
 * Battery rendering utilities for Glyph Matrix.
 * Handles battery body drawing, charging animation, and low-battery skull overlay.
 */
public final class BatteryRenderer {
    private BatteryRenderer() {}

    /**
     * Draws the battery body into the given frame.
     * Uses the standard battery row widths and fills based on battery percentage.
     *
     * @param frame Frame buffer to draw into (625 cells)
     * @param batteryPercent Battery percentage (0-100)
     * @param charging Whether currently charging
     * @param aodMode Whether in AOD (always-on display) mode
     * @param brightnessScale Brightness scale factor (0.0-1.0)
     * @param displayedPercent Reference to store the displayed percentage (may differ from actual when draining)
     * @return The boundary row (lowest row with lit LEDs) for charging animation
     */
    public static int drawBatteryBody(int[] frame, int batteryPercent, boolean charging,
                                       boolean aodMode, float brightnessScale, int[] displayedPercent) {
        if (frame == null || frame.length < Constants.CELLS) return -1;

        int count = (batteryPercent * Constants.MATRIX_PHYSICAL_LEDS + 50) / 100;
        int fillIntensity = Math.round(Constants.MAX_BRIGHTNESS_2047 * brightnessScale);
        int remaining = count;
        int boundaryRow = 24;

        for (int y = 24; y >= 0 && remaining > 0; y--) {
            int left = (Constants.MATRIX_GRID_SIZE - Constants.BATTERY_ROW_WIDTHS[y]) / 2;
            for (int x = left; x < left + Constants.BATTERY_ROW_WIDTHS[y] && remaining > 0; x++) {
                frame[y * Constants.MATRIX_GRID_SIZE + x] = fillIntensity;
                remaining--;
            }
            if (remaining <= 0) { boundaryRow = y; break; }
        }

        displayedPercent[0] = Math.round(batteryPercent * brightnessScale);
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
            int left = (Constants.MATRIX_GRID_SIZE - Constants.BATTERY_ROW_WIDTHS[y]) / 2;
            for (int x = left; x < left + Constants.BATTERY_ROW_WIDTHS[y]; x++) {
                boolean lit = (y % 2 == 0) != (x % 2 == 0);
                frame[y * Constants.MATRIX_GRID_SIZE + x] = lit ? Constants.MAX_BRIGHTNESS_2047 : 0;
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
        int[][] frames = skullFrames;
        int skullIdx = Math.min(skullFrame, frames.length - 1);
        int[] skull = frames[skullIdx % frames.length];
        for (int i = 0; i < Constants.CELLS; i++) {
            if (skull[i] != 0) frame[i] = skull[i];
        }
    }

    /**
     * Calculates the target LED count for a given battery percentage.
     */
    public static int calculateTargetLedCount(int batteryPercent) {
        return (batteryPercent * Constants.MATRIX_PHYSICAL_LEDS + 50) / 100;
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
     *
     * @param currentLedCount Current LED count
     * @param drainStartLedCount LED count when draining started
     * @return Scale factor [0, 1]
     */
    public static float computeDrainBrightnessScale(int currentLedCount, float drainStartLedCount) {
        float startCount = Math.max(1f, drainStartLedCount);
        return Math.max(0f, Math.min(1f, (float) currentLedCount / startCount));
    }

    /**
     * Updates displayed percentage during draining.
     */
    public static int computeDisplayedPercent(int batteryPercent, float brightnessScale) {
        return Math.round(batteryPercent * brightnessScale);
    }
}