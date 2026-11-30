/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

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
    private static final int BLUE_SHIFT = 0;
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
     * Calculates luminance from RGB with alpha weighting.
     * @return luminance * alpha / 255 in range [0, 255]
     */
    public static int calculateLuminanceWithAlpha(int r, int g, int b, int alpha) {
        int lum = calculateLuminance(r, g, b);
        return (lum * alpha) / ALPHA_MAX;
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
     * Extracts luminance from ARGB with alpha weighting (0-255 range).
     */
    public static int luminanceFromArgb(int argb) {
        int a = (argb >>> ALPHA_SHIFT) & 0xff;
        if (a == 0) return 0;
        int r = (argb >>> RED_SHIFT) & 0xff;
        int g = (argb >>> GREEN_SHIFT) & 0xff;
        int b = argb & 0xff;
        return calculateLuminanceWithAlpha(r, g, b, a);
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
     * Scales a brightness value from 4095 scale to 2047 scale.
     */
    public static int scale4095to2047(int brightness4095) {
        return Math.round((brightness4095 * 2047f) / 4095f);
    }

    /**
     * Scales a brightness value from 2047 scale to 4095 scale.
     */
    public static int scale2047to4095(int brightness2047) {
        return Math.round((brightness2047 * 4095f) / 2047f);
    }

    /**
     * Scales a brightness value to display 0-255 range for preview.
     */
    public static int scaleToPreview(int brightness) {
        return Math.max(0, Math.min(255, Math.round(Math.max(0, Math.min(4095, brightness)) * 255f / 4095f)));
    }

    /**
     * Converts ARGB frame to 255-scale luminance for preview rendering.
     */
    public static int[] argbFrameToPreview(int[] argbFrame) {
        if (argbFrame == null) return new int[0];
        int[] preview = new int[argbFrame.length];
        for (int i = 0; i < argbFrame.length; i++) {
            int argb = argbFrame[i];
            if ((argb & ARGB_ALPHA_MASK) != 0) {
                int a = (argb >>> ALPHA_SHIFT) & 0xff;
                if (a > 0) {
                    int r = (argb >>> RED_SHIFT) & 0xff;
                    int g = (argb >>> GREEN_SHIFT) & 0xff;
                    int b = argb & 0xff;
                    int lum = (LUMA_RED_WEIGHT * r + LUMA_GREEN_WEIGHT * g + LUMA_BLUE_WEIGHT * b) / LUMA_DIVISOR;
                    preview[i] = (lum * a) / ALPHA_MAX;
                } else {
                    preview[i] = 0;
                }
            } else {
                preview[i] = 0;
            }
        }
        return preview;
    }

    /**
     * Converts drawable to matrix frame by sampling luminance.
     * Uses 256x256 bitmap and maps to 25x25 grid with ROW_OFFSETS.
     */
    public static int[] drawableToMatrixFrame(android.graphics.drawable.Drawable drawable,
                                              android.content.Context context) {
        int side = 256;
        android.graphics.drawable.Drawable preview = drawable.getConstantState() == null
                ? drawable.mutate() : drawable.getConstantState().newDrawable().mutate();
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(side, side,
                android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
        int inset = Math.round(side * 3f / Constants.MATRIX_GRID_SIZE);
        preview.setBounds(inset, inset, side - inset, side - inset);
        preview.draw(canvas);
        int[] pixels = new int[side * side];
        bitmap.getPixels(pixels, 0, side, 0, 0, side, side);
        int[] frame = new int[Constants.CELLS];
        int[] alphaFallback = new int[Constants.CELLS];
        boolean hasLumaPixel = false;
        boolean hasAlphaPixel = false;
        for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
            int offset = Constants.ROW_OFFSETS[y];
            for (int x = offset; x < Constants.MATRIX_GRID_SIZE - offset; x++) {
                int left = x * side / Constants.MATRIX_GRID_SIZE;
                int right = (x + 1) * side / Constants.MATRIX_GRID_SIZE;
                int top = y * side / Constants.MATRIX_GRID_SIZE;
                int bottom = (y + 1) * side / Constants.MATRIX_GRID_SIZE;
                int brightest = 0;
                int maxAlpha = 0;
                for (int py = top; py < bottom; py++) for (int px = left; px < right; px++) {
                    int color = pixels[py * side + px];
                    int alpha = (color >>> 24) & 0xff;
                    int luminance = (((color >>> 16) & 0xff) * 299
                            + ((color >>> 8) & 0xff) * 587 + (color & 0xff) * 114) / 1000;
                    brightest = Math.max(brightest, luminance * alpha / 255);
                    maxAlpha = Math.max(maxAlpha, alpha);
                }
                int idx = y * Constants.MATRIX_GRID_SIZE + x;
                if (brightest > 24) {
                    frame[idx] = brightest * Constants.MAX_BRIGHTNESS_4095 / 255;
                    hasLumaPixel = true;
                }
                if (maxAlpha > 24) {
                    alphaFallback[idx] = maxAlpha * Constants.MAX_BRIGHTNESS_4095 / 255;
                    hasAlphaPixel = true;
                }
            }
        }
        bitmap.recycle();
        if (hasLumaPixel) return frame;
        return hasAlphaPixel ? alphaFallback : frame;
    }

    /**
     * Detects if a frame uses ARGB format (has alpha channel bits set).
     */
    public static boolean isArgbFormat(int[] frame) {
        if (frame == null) return false;
        for (int val : frame) {
            if ((val & ARGB_ALPHA_MASK) != 0) {
                return true;
            }
        }
        return false;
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