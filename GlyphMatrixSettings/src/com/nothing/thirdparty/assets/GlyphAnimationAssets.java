/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.assets;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/** Loads stock 25x25 Metroid Matrix animation CSVs. */
public final class GlyphAnimationAssets {
    private static String sCachedName;
    private static int[][] sCachedFrames;
    private GlyphAnimationAssets() {}

    public static synchronized int[][] load(Context context, String rawName) {
        if (rawName != null && rawName.equals(sCachedName)) return sCachedFrames;
        int id = context.getResources().getIdentifier(rawName, "raw", context.getPackageName());
        if (id == 0) return null;
        List<int[]> frames = new ArrayList<>();
        try (InputStream stream = context.getResources().openRawResource(id);
             BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null && frames.size() < 7200) {
                int[] frame = GlyphMatrixUtils.allocateFrame();
                int max = parseFrame(line, frame);
                if (max < 0) continue;
                if (max <= 255) for (int i = 0; i < frame.length; i++) frame[i] *= 16;
                frames.add(frame);
            }
        } catch (Exception ignored) {
            return null;
        }
        int[][] result = frames.isEmpty() ? null : frames.toArray(new int[frames.size()][]);
        sCachedName = rawName;
        sCachedFrames = result;
        return result;
    }

    private static int parseFrame(String line, int[] frame) {
        int field = 0;
        int value = 0;
        int max = 0;
        boolean hasDigit = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == ',') {
                if (field >= frame.length) return -1;
                frame[field++] = hasDigit ? Math.min(Constants.MAX_BRIGHTNESS_4095, value) : 0;
                max = Math.max(max, frame[field - 1]);
                value = 0;
                hasDigit = false;
            } else if (ch >= '0' && ch <= '9') {
                hasDigit = true;
                value = Math.min(Constants.MAX_BRIGHTNESS_4095, value * 10 + ch - '0');
            } else if (!Character.isWhitespace(ch)) {
                return -1;
            }
        }
        if (field < frame.length) {
            frame[field++] = hasDigit ? Math.min(Constants.MAX_BRIGHTNESS_4095, value) : 0;
            max = Math.max(max, frame[field - 1]);
        } else if (hasDigit) {
            return -1;
        }
        return field == frame.length ? max : -1;
    }

    public static int[] drawableMatrixFrame(Drawable drawable) {
        if (drawable == null) return GlyphMatrixUtils.allocateFrame();
        int side = 256;
        Drawable preview = drawable.getConstantState() == null
                ? drawable.mutate() : drawable.getConstantState().newDrawable().mutate();
        Bitmap bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        int[] frame = GlyphMatrixUtils.allocateFrame();
        try {
            Canvas canvas = new Canvas(bitmap);
            preview.setBounds(0, 0, side, side);
            preview.draw(canvas);
            int[] pixels = new int[side * side];
            bitmap.getPixels(pixels, 0, side, 0, 0, side, side);
            for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
                int offset = Constants.ROW_OFFSETS[y];
                for (int x = offset; x < Constants.MATRIX_GRID_SIZE - offset; x++) {
                    int left = x * side / Constants.MATRIX_GRID_SIZE;
                    int right = (x + 1) * side / Constants.MATRIX_GRID_SIZE;
                    int top = y * side / Constants.MATRIX_GRID_SIZE;
                    int bottom = (y + 1) * side / Constants.MATRIX_GRID_SIZE;
                    int brightest = 0;
                    for (int py = top; py < bottom; py++) for (int px = left; px < right; px++) {
                        int color = pixels[py * side + px];
                        int alpha = (color >>> 24) & 0xff;
                        int luminance = (((color >>> 16) & 0xff) * 299
                                + ((color >>> 8) & 0xff) * 587 + (color & 0xff) * 114) / 1000;
                        brightest = Math.max(brightest, luminance * alpha / 255);
                    }
                    if (brightest > 48) frame[y * Constants.MATRIX_GRID_SIZE + x] = (brightest - 48) * Constants.MAX_BRIGHTNESS_4095 / (255 - 48);
                }
            }
        } finally {
            bitmap.recycle();
        }
        return frame;
    }

    /**
     * Load animation as List<int[]> for compatibility with IconResourceLoader.
     */
    public static List<int[]> loadAsList(Context context, String rawName) {
        int[][] frames = load(context, rawName);
        if (frames == null) return null;
        return Arrays.asList(frames);
    }
}
