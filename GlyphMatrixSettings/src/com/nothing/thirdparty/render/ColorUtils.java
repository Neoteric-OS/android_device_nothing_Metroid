/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.render;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import com.nothing.thirdparty.constants.Constants;

/**
 * Color and brightness conversion utilities for Glyph Matrix.
 * Handles ARGB to luminance conversion, brightness scaling, and stock formula calculations.
 */
public final class ColorUtils {
    private ColorUtils() {}

    // Stock luminance weights (0.299R + 0.587G + 0.114B) scaled by 1000
    private static final int LUMA_RED_WEIGHT = 299;
    private static final int LUMA_GREEN_WEIGHT = 587;
    private static final int LUMA_BLUE_WEIGHT = 114;
    private static final int LUMA_DIVISOR = 1000;

    // ARGB format detection
    private static final int ARGB_ALPHA_MASK = 0xFF000000;
    private static final int ALPHA_SHIFT = 24;
    private static final int RED_SHIFT = 16;
    private static final int GREEN_SHIFT = 8;
    private static final int ALPHA_MAX = 255;

    // Brightness scale constants (stock formula)
    private static final int BRIGHTNESS_SCALE_NUM = 2047;
    private static final int BRIGHTNESS_SCALE_DEN = 4096;

    /**
     * Calculates luminance from RGB components using standard weights.
     * @return luminance in range [0, 255]
     */
    public static int calculateLuminance(int r, int g, int b) {
        return (LUMA_RED_WEIGHT * r + LUMA_GREEN_WEIGHT * g + LUMA_BLUE_WEIGHT * b) / LUMA_DIVISOR;
    }

    /**
     * Converts ARGB pixel to luminance on 4095 scale.
     * Handles alpha weighting and returns 0 for fully transparent pixels.
     */
    public static int argbToLuminance4095(int argb) {
        if ((argb & ARGB_ALPHA_MASK) == 0) {
            return 0;
        }
        int a = (argb >>> ALPHA_SHIFT) & 0xff;
        int r = (argb >>> RED_SHIFT) & 0xff;
        int g = (argb >>> GREEN_SHIFT) & 0xff;
        int b = argb & 0xff;

        if (a == 0) return 0;

        int lum = calculateLuminance(r, g, b);
        return (lum * a / ALPHA_MAX) * Constants.MAX_BRIGHTNESS_4095 / ALPHA_MAX;
    }

    /**
     * Calculates w20 = (brightness * 2047) / 4096.
     * This is the stock brightness scaling factor used by the hardware.
     */
    public static int calculateW20(int brightness) {
        if (brightness <= 0) return 0;
        int w20 = (int) (((long) brightness * BRIGHTNESS_SCALE_NUM) / BRIGHTNESS_SCALE_DEN);
        return Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_2047, w20));
    }

    /**
     * Applies stock brightness scaling to a raw pixel value (or packed ARGB pixel).
     * Formula: val = (rawVal * w20) / 4096, then val % 10000, clamp to [0, 2047].
     */
    public static int applyBrightnessScaling(int rawVal, int brightness) {
        if (brightness <= 0) return 0;
        if ((rawVal & ARGB_ALPHA_MASK) != 0) {
            rawVal = argbToLuminance4095(rawVal);
        }
        int w20 = calculateW20(brightness);
        int val = (int) (((long) Math.max(0, rawVal) * w20) / 4096);
        val = val % 10000;
        return Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_2047, val));
    }

    /**
     * Converts drawable to matrix frame by sampling luminance.
     * Uses 256x256 bitmap and maps to 25x25 grid with ROW_OFFSETS.
     */
    public static int[] drawableToMatrixFrame(Drawable drawable) {
        int side = 256;
        Drawable preview = drawable.getConstantState() == null
                ? drawable.mutate() : drawable.getConstantState().newDrawable().mutate();
        Bitmap bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        int[] pixels = new int[side * side];
        try {
            Canvas canvas = new Canvas(bitmap);
            int inset = Math.round(side * 3f / Constants.MATRIX_GRID_SIZE);
            preview.setBounds(inset, inset, side - inset, side - inset);
            preview.draw(canvas);
            bitmap.getPixels(pixels, 0, side, 0, 0, side, side);
        } finally {
            bitmap.recycle();
        }
        int[] frame = new int[Constants.CELLS];
        int[] alphaFallback = null;
        boolean hasLumaPixel = false;
        for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
            int offset = Constants.ROW_OFFSETS[y];
            int rowBase = y * Constants.MATRIX_GRID_SIZE;
            for (int x = offset; x < Constants.MATRIX_GRID_SIZE - offset; x++) {
                int left = x * side / Constants.MATRIX_GRID_SIZE;
                int right = (x + 1) * side / Constants.MATRIX_GRID_SIZE;
                int top = y * side / Constants.MATRIX_GRID_SIZE;
                int bottom = (y + 1) * side / Constants.MATRIX_GRID_SIZE;
                int brightest = 0;
                int maxAlpha = 0;
                for (int py = top; py < bottom; py++) {
                    int pyBase = py * side;
                    for (int px = left; px < right; px++) {
                        int color = pixels[pyBase + px];
                        int alpha = (color >>> 24) & 0xff;
                        int luminance = (((color >>> 16) & 0xff) * LUMA_RED_WEIGHT
                                + ((color >>> 8) & 0xff) * LUMA_GREEN_WEIGHT
                                + (color & 0xff) * LUMA_BLUE_WEIGHT) / LUMA_DIVISOR;
                        brightest = Math.max(brightest, luminance * alpha / 255);
                        maxAlpha = Math.max(maxAlpha, alpha);
                    }
                }
                int idx = rowBase + x;
                if (brightest > 24) {
                    frame[idx] = brightest * Constants.MAX_BRIGHTNESS_4095 / 255;
                    hasLumaPixel = true;
                }
                if (!hasLumaPixel && maxAlpha > 24) {
                    if (alphaFallback == null) alphaFallback = new int[Constants.CELLS];
                    alphaFallback[idx] = maxAlpha * Constants.MAX_BRIGHTNESS_4095 / 255;
                }
            }
        }
        if (hasLumaPixel) return frame;
        return alphaFallback != null ? alphaFallback : frame;
    }

    /**
     * Gets the maximum value in a frame (for scale detection).
     */
    public static int getMaxValue(int[] frame) {
        if (frame == null) return 0;
        int max = 0;
        for (int val : frame) {
            if (val > max) max = val;
        }
        return max;
    }
}