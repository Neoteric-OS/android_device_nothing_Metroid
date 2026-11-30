/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.util.Arrays;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

public class GlyphMatrixPreviewView extends View {
    private static final int COLOR_BEZEL_FILL = 0xFF000000;
    private static final int COLOR_BEZEL_STROKE = 0xFF26262B;
    private static final int COLOR_LED_OFF = 0xFF222226;

    private final Paint mBezelFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBezelStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLedOffPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLedOnPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF mArtworkRect = new RectF();
    private final Handler mAnimationHandler = new Handler(Looper.getMainLooper());

    // 489 physical LED brightness values (0..255)
    private final int[] mCurrentFrame = new int[Constants.MATRIX_PHYSICAL_LEDS];
    private final int[] mPhysicalFrameScratch = new int[Constants.MATRIX_PHYSICAL_LEDS];
    private Bitmap mMetadataArtworkBitmap;
    private int mMasterBrightness = 255;
    private int mBrightnessFeedbackLevel = 255;
    private boolean mIsMatrixEnabled = true;
    private boolean mBrightnessFeedbackActive;
    private boolean mIs4095Scale = false;
    private int[][] mAnimationFrames;
    private long[] mAnimationFrameDurationsMs;
    private int mAnimationFrameIndex;
    private long mAnimationFrameDurationMs = 100;
    private boolean mAnimationRequested;
    private final Runnable mAnimationTick = new Runnable() {
        @Override public void run() {
            int[][] frames = mAnimationFrames;
            if (frames == null || frames.length == 0) return;
            int index = mAnimationFrameIndex;
            applyFrame(frames[index]);
            long[] durations = mAnimationFrameDurationsMs;
            long durationMs = durations != null && index < durations.length
                    ? durations[index] : mAnimationFrameDurationMs;
            mAnimationFrameIndex = (index + 1) % frames.length;
            mAnimationHandler.postDelayed(this, Math.max(1, durationMs));
        }
    };
    private final Runnable mEndBrightnessFeedback = () -> {
        mBrightnessFeedbackActive = false;
        mMasterBrightness = 255;
        invalidate();
    };

    public GlyphMatrixPreviewView(Context context) {
        super(context);
        init();
    }

    public GlyphMatrixPreviewView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public GlyphMatrixPreviewView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        // The preview is a static 25x25 LED rendering for most of its lifetime.
        // Keep it in a small hardware layer so the preference list can scroll
        // the cached surface instead of issuing hundreds of LED draw calls
        // for every frame of a scroll. Frame/brightness changes invalidate the
        // view and refresh the layer as usual.
        setLayerType(View.LAYER_TYPE_HARDWARE, null);

        mBezelFillPaint.setStyle(Paint.Style.FILL);
        mBezelFillPaint.setColor(COLOR_BEZEL_FILL);

        mBezelStrokePaint.setStyle(Paint.Style.STROKE);
        mBezelStrokePaint.setStrokeWidth(2.0f);
        mBezelStrokePaint.setColor(COLOR_BEZEL_STROKE);

        mLedOffPaint.setStyle(Paint.Style.FILL);
        mLedOffPaint.setColor(COLOR_LED_OFF);

        mLedOnPaint.setStyle(Paint.Style.FILL);
        mLedOnPaint.setColor(Color.WHITE);

        // All LEDs off by default
        Arrays.fill(mCurrentFrame, 0);
    }

    private void clearMetadataArtwork() {
        if (mMetadataArtworkBitmap != null) {
            mMetadataArtworkBitmap.recycle();
            mMetadataArtworkBitmap = null;
        }
    }

    public void setMatrixEnabled(boolean enabled) {
        mIsMatrixEnabled = enabled;
        invalidate();
    }

    public void setMasterBrightness(int brightness) {
        // Keep artwork and animation previews at full visibility; apply the
        // selected level only to the temporary all-LED brightness feedback.
        mBrightnessFeedbackLevel = Math.max(0, Math.min(255,
                Math.round(Math.max(0, Math.min(4095, brightness)) * 255f / 4095f)));
        if (mBrightnessFeedbackActive) mMasterBrightness = mBrightnessFeedbackLevel;
        postInvalidate();
    }

    public void showBrightnessFeedback() {
        mBrightnessFeedbackActive = true;
        mMasterBrightness = mBrightnessFeedbackLevel;
        removeCallbacks(mEndBrightnessFeedback);
        postDelayed(mEndBrightnessFeedback, 350);
        invalidate();
    }

    /** Renders a normal app icon using contain scaling into the 25x25 LED matrix. */
    public void setAppIconPreview(Drawable drawable) {
        stopAnimation();
        clearMetadataArtwork();
        if (drawable == null) {
            clear();
            return;
        }

        try {
            Drawable preview = (drawable.getConstantState() != null)
                    ? drawable.getConstantState().newDrawable().mutate()
                    : drawable.mutate();
            int sampleSize = 256;
            Bitmap bitmap = Bitmap.createBitmap(sampleSize, sampleSize, Bitmap.Config.ARGB_8888);
            int[] pixels = new int[sampleSize * sampleSize];
            int drawWidth;
            int drawHeight;
            int left;
            int top;
            try {
                Canvas canvas = new Canvas(bitmap);
                int intrinsicWidth = preview.getIntrinsicWidth();
                int intrinsicHeight = preview.getIntrinsicHeight();
                if (intrinsicWidth <= 0) intrinsicWidth = sampleSize;
                if (intrinsicHeight <= 0) intrinsicHeight = sampleSize;
                float scale = Math.min((float) sampleSize / intrinsicWidth,
                        (float) sampleSize / intrinsicHeight);
                drawWidth = Math.round(intrinsicWidth * scale);
                drawHeight = Math.round(intrinsicHeight * scale);
                left = (sampleSize - drawWidth) / 2;
                top = (sampleSize - drawHeight) / 2;
                preview.setBounds(left, top, left + drawWidth, top + drawHeight);
                preview.draw(canvas);
                bitmap.getPixels(pixels, 0, sampleSize, 0, 0, sampleSize, sampleSize);
            } finally {
                bitmap.recycle();
            }

            int idx = 0;
            for (int r = 0; r < Constants.MATRIX_GRID_SIZE; ++r) {
                int offset = Constants.ROW_OFFSETS[r];
                int count = Constants.MATRIX_GRID_SIZE - 2 * offset;
                int cellTop = top + r * drawHeight / Constants.MATRIX_GRID_SIZE;
                int cellBottom = top + (r + 1) * drawHeight / Constants.MATRIX_GRID_SIZE;
                for (int c = 0; c < count; ++c) {
                    int val = 0;
                    int cellLeft = left + (offset + c) * drawWidth / Constants.MATRIX_GRID_SIZE;
                    int cellRight = left + (offset + c + 1) * drawWidth / Constants.MATRIX_GRID_SIZE;
                    for (int y = cellTop; y < cellBottom; y++) {
                        int rowBase = y * sampleSize;
                        for (int x = cellLeft; x < cellRight; x++) {
                            val = Math.max(val, getPixelLuminance(pixels[rowBase + x]));
                        }
                    }
                    if (idx < Constants.MATRIX_PHYSICAL_LEDS) {
                        mCurrentFrame[idx++] = Math.min(255, Math.max(0, val));
                    }
                }
            }
            postInvalidate();
        } catch (Exception ignored) {
        }
    }

    /** Draws the toy service's authored metadata image directly in the matrix preview. */
    public void setMetadataArtworkPreview(Drawable drawable) {
        stopAnimation();
        if (drawable == null) {
            clear();
            return;
        }
        Drawable.ConstantState state = drawable.getConstantState();
        Drawable artwork = state != null ? state.newDrawable().mutate() : drawable.mutate();
        int size = 512;
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        artwork.setAlpha(255);
        artwork.setBounds(0, 0, size, size);
        artwork.draw(canvas);
        Bitmap previous = mMetadataArtworkBitmap;
        mMetadataArtworkBitmap = bitmap;
        if (previous != null) {
            previous.recycle();
        }
        postInvalidate();
    }

    private static int getPixelLuminance(int pixel) {
        int alpha = (pixel >>> 24) & 0xff;
        if (alpha == 0) return 0;
        int red = (pixel >> 16) & 0xff;
        int green = (pixel >> 8) & 0xff;
        int blue = pixel & 0xff;
        int luminance = (299 * red + 587 * green + 114 * blue) / 1000;
        return (luminance * alpha) / 255;
    }

    /**
     * Updates preview from 625-array (25x25) or 489-array with format-aware decoding.
     */
    public void updateFrame(int[] frame) {
        stopAnimation();
        clearMetadataArtwork();
        applyFrame(frame);
    }

    private void applyFrame(int[] frame) {
        if (frame == null) return;

        int[] physical = frame;
        if (frame.length == Constants.CELLS) {
            GlyphMatrixUtils.gridToPhysicalInto(frame, mPhysicalFrameScratch);
            physical = mPhysicalFrameScratch;
        }
        decodeFrameInto(physical, mCurrentFrame);
        postInvalidate();
    }

    /**
     * Plays a sequence of 25x25 or 489-LED frames repeatedly in the preview.
     * Frame values use the same 0..2047 or 0..4095 ranges accepted by updateFrame.
     */
    public void playAnimation(int[][] frames, long frameDurationMs) {
        startAnimation(frames, null, Math.max(16, frameDurationMs));
    }

    /** Plays frames with an individual display duration for each frame. */
    public void playAnimation(int[][] frames, long[] frameDurationsMs) {
        startAnimation(frames, frameDurationsMs, 100);
    }

    private void startAnimation(int[][] frames, long[] frameDurationsMs, long fallbackDurationMs) {
        stopAnimation();
        clearMetadataArtwork();
        if (frames == null || frames.length == 0) return;
        mAnimationFrames = frames;
        if (frameDurationsMs != null && frameDurationsMs.length == frames.length) {
            mAnimationFrameDurationsMs = frameDurationsMs;
        } else if (frameDurationsMs != null) {
            // Mismatch: pad or truncate to match frames
            long[] aligned = new long[frames.length];
            int copy = Math.min(frames.length, frameDurationsMs.length);
            System.arraycopy(frameDurationsMs, 0, aligned, 0, copy);
            for (int i = copy; i < aligned.length; i++) aligned[i] = fallbackDurationMs;
            mAnimationFrameDurationsMs = aligned;
        } else {
            mAnimationFrameDurationsMs = null;
        }
        mAnimationFrameDurationMs = fallbackDurationMs;
        mAnimationFrameIndex = 0;
        mAnimationRequested = true;
        mAnimationHandler.post(mAnimationTick);
    }

    /** Stops playback and keeps the most recently displayed frame. */
    public void stopAnimation() {
        mAnimationHandler.removeCallbacks(mAnimationTick);
        mAnimationFrameIndex = 0;
        mAnimationRequested = false;
    }

    @Override protected void onDetachedFromWindow() {
        mAnimationHandler.removeCallbacks(mAnimationTick);
        removeCallbacks(mEndBrightnessFeedback);
        super.onDetachedFromWindow();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // Resume requested playback after scrolling the preview back into view.
        if (mAnimationRequested && mAnimationFrames != null && mAnimationFrames.length > 0) {
            mAnimationHandler.removeCallbacks(mAnimationTick);
            mAnimationFrameIndex = 0;
            mAnimationHandler.post(mAnimationTick);
        }
    }

    private void decodeFrameInto(int[] frame, int[] result) {
        boolean isArgb = false;
        int maxVal = 0;
        for (int rawVal : frame) {
            if ((rawVal & 0xFF000000) != 0) {
                isArgb = true;
                break;
            }
            if (rawVal > maxVal) {
                maxVal = rawVal;
            }
        }

        if (!isArgb) {
            if (maxVal > Constants.MAX_BRIGHTNESS_2047 && maxVal <= Constants.MAX_BRIGHTNESS_4095) {
                mIs4095Scale = true;
            } else if (maxVal <= Constants.MAX_BRIGHTNESS_2047) {
                // Reset for 2047-scale animations (stock, ring, wave, pulse)
                mIs4095Scale = false;
            }
            // If maxVal == 0, keep previous scale
        }

        for (int i = 0; i < frame.length; i++) {
            int rawVal = frame[i];
            int gray;
            if (isArgb) {
                int a = (rawVal >>> 24) & 0xff;
                if (a > 0) {
                    int r = (rawVal >> 16) & 0xff;
                    int g = (rawVal >> 8) & 0xff;
                    int b = rawVal & 0xff;
                    int lum = (299 * r + 587 * g + 114 * b) / 1000;
                    gray = (lum * a) / 255;
                } else {
                    gray = 0;
                }
            } else if (maxVal > Constants.MAX_BRIGHTNESS_4095) {
                // 24-bit RGB without alpha
                int r = (rawVal >> 16) & 0xff;
                int g = (rawVal >> 8) & 0xff;
                int b = rawVal & 0xff;
                gray = (299 * r + 587 * g + 114 * b) / 1000;
            } else {
                // Raw integer frames (native hardware 0..2047 or Ketchum 0..4095)
                // Linear scaling without switching divisor to 255 when values fade down
                int divisor = mIs4095Scale ? Constants.MAX_BRIGHTNESS_4095 : Constants.MAX_BRIGHTNESS_2047;
                gray = (Math.max(0, rawVal) * 255) / divisor;
            }
            if (gray > 255) gray = 255;
            if (gray < 0) gray = 0;
            if (i < result.length) result[i] = gray;
        }
        for (int i = frame.length; i < result.length; i++) result[i] = 0;
    }

    public void clear() {
        stopAnimation();
        clearMetadataArtwork();
        Arrays.fill(mCurrentFrame, 0);
        postInvalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        int size = Math.min(width, height > 0 ? height : width);
        if (size <= 0) size = 600;
        setMeasuredDimension(size, size);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        int w = getWidth();
        int h = getHeight();
        float centerX = w / 2.0f;
        float centerY = h / 2.0f;
        float radius = Math.min(w, h) / 2.0f - 8f;

        // Outer dark circular bezel
        canvas.drawCircle(centerX, centerY, radius, mBezelFillPaint);
        canvas.drawCircle(centerX, centerY, radius, mBezelStrokePaint);

        // Circular grid area
        float gridAreaSize = radius * 1.82f;
        if (mMetadataArtworkBitmap != null && !mMetadataArtworkBitmap.isRecycled()
                && mIsMatrixEnabled && !mBrightnessFeedbackActive) {
            float artworkSize = radius * 2f - mBezelStrokePaint.getStrokeWidth();
            mArtworkRect.set(centerX - artworkSize / 2f, centerY - artworkSize / 2f,
                    centerX + artworkSize / 2f, centerY + artworkSize / 2f);
            canvas.drawBitmap(mMetadataArtworkBitmap, null, mArtworkRect, mBitmapPaint);
            return;
        }
        float cellSize = gridAreaSize / Constants.MATRIX_GRID_SIZE;
        float ledHalfSize = cellSize * 0.36f;
        float startX = centerX - (gridAreaSize / 2.0f) + (cellSize / 2.0f);
        float startY = centerY - (gridAreaSize / 2.0f) + (cellSize / 2.0f);

        int ledIndex = 0;
        for (int r = 0; r < Constants.MATRIX_GRID_SIZE; ++r) {
            int offset = Constants.ROW_OFFSETS[r];
            int count = Constants.MATRIX_GRID_SIZE - 2 * offset;

            for (int c = 0; c < count; ++c) {
                int col = offset + c;
                float cx = startX + col * cellSize;
                float cy = startY + r * cellSize;

                int rawBrightness = mBrightnessFeedbackActive ? 255
                        : (ledIndex < Constants.MATRIX_PHYSICAL_LEDS ? mCurrentFrame[ledIndex] : 0);
                boolean isOn = mIsMatrixEnabled && (rawBrightness > 0) && (mMasterBrightness > 0);

                if (isOn) {
                    int effectiveAlpha = (rawBrightness * mMasterBrightness) / 255;
                    mLedOnPaint.setAlpha(Math.min(255, effectiveAlpha));

                    canvas.drawRect(cx - ledHalfSize, cy - ledHalfSize,
                            cx + ledHalfSize, cy + ledHalfSize, mLedOnPaint);
                } else {
                    canvas.drawRect(cx - ledHalfSize, cy - ledHalfSize,
                            cx + ledHalfSize, cy + ledHalfSize, mLedOffPaint);
                }

                ledIndex++;
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return false;
    }
}
