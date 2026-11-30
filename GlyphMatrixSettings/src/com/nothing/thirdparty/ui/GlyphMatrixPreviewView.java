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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

public class GlyphMatrixPreviewView extends View {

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
    private int[] mDrawableSourcePixels;
    private Bitmap mMetadataArtworkBitmap;
    private int mMasterBrightness = 255;
    private int mBrightnessFeedbackLevel = 255;
    private boolean mIsMatrixEnabled = true;
    private boolean mBrightnessFeedbackActive;
    private int[][] mAnimationFrames;
    private int mAnimationFrameIndex;
    private long mAnimationFrameDurationMs = 100;
    private boolean mAnimationLoops;
    private final Runnable mAnimationTick = new Runnable() {
        @Override public void run() {
            int[][] frames = mAnimationFrames;
            if (frames == null || frames.length == 0) return;
            applyFrame(frames[mAnimationFrameIndex]);
            mAnimationFrameIndex++;
            if (mAnimationFrameIndex >= frames.length) {
                if (mAnimationLoops) {
                    mAnimationFrameIndex = 0;
                } else {
                    mAnimationFrames = null;
                    return;
                }
            }
            mAnimationHandler.postDelayed(this, mAnimationFrameDurationMs);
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
        // the cached surface instead of issuing hundreds of drawCircle calls
        // for every frame of a scroll. Frame/brightness changes invalidate the
        // view and refresh the layer as usual.
        setLayerType(View.LAYER_TYPE_HARDWARE, null);

        mBezelFillPaint.setStyle(Paint.Style.FILL);
        mBezelFillPaint.setColor(Color.parseColor("#121214"));

        mBezelStrokePaint.setStyle(Paint.Style.STROKE);
        mBezelStrokePaint.setStrokeWidth(2.0f);
        mBezelStrokePaint.setColor(Color.parseColor("#26262B"));

        mLedOffPaint.setStyle(Paint.Style.FILL);
        mLedOffPaint.setColor(Color.parseColor("#222226"));

        mLedOnPaint.setStyle(Paint.Style.FILL);
        mLedOnPaint.setColor(Color.WHITE);

        // All LEDs off by default
        Arrays.fill(mCurrentFrame, 0);
    }

    private void clearMetadataArtwork() {
        mMetadataArtworkBitmap = null;
    }

    public void showAlwaysOnPreview() {
        stopAnimation();
        clearMetadataArtwork();
        Arrays.fill(mCurrentFrame, 255);
        postInvalidate();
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

    /**
     * Renders a Drawable (e.g. toy icon or preview image) into the 25x25 circular matrix
     * so selecting a toy immediately reflects in the glyph preview.
     */
    public void setPreviewDrawable(Drawable drawable) {
        setPreviewDrawable(drawable, true);
    }

    /** Renders a normal app icon using contain scaling, without treating it as matrix art. */
    public void setAppIconPreview(Drawable drawable) {
        setPreviewDrawable(drawable, false);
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
        mMetadataArtworkBitmap = bitmap;
        postInvalidate();
    }

    public void setPreviewDrawable(Drawable drawable, boolean matrixArtwork) {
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
            // Keep the drawable's full authored bounds. Cropping to detected
            // non-black pixels shifts the 25x25 grid and makes edge LEDs land
            // in neighboring cells. The stock toy previews are square matrix
            // artwork, so sample their original 25x25 coordinate space directly.
            int sampleSize = 512;
            Bitmap bitmap = Bitmap.createBitmap(sampleSize, sampleSize, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            int intrinsicWidth = preview.getIntrinsicWidth();
            int intrinsicHeight = preview.getIntrinsicHeight();
            if (intrinsicWidth <= 0) intrinsicWidth = sampleSize;
            if (intrinsicHeight <= 0) intrinsicHeight = sampleSize;
            float scale = Math.min((float) sampleSize / intrinsicWidth,
                    (float) sampleSize / intrinsicHeight);
            int drawWidth = Math.round(intrinsicWidth * scale);
            int drawHeight = Math.round(intrinsicHeight * scale);
            int left = (sampleSize - drawWidth) / 2;
            int top = (sampleSize - drawHeight) / 2;
            preview.setBounds(left, top, left + drawWidth, top + drawHeight);
            preview.draw(canvas);
            if (mDrawableSourcePixels == null || mDrawableSourcePixels.length != sampleSize * sampleSize) {
                mDrawableSourcePixels = new int[sampleSize * sampleSize];
            }
            bitmap.getPixels(mDrawableSourcePixels, 0, sampleSize, 0, 0, sampleSize, sampleSize);
            GridBounds matrixBounds = matrixArtwork
                    ? findMatrixGridBounds(mDrawableSourcePixels, sampleSize, sampleSize) : null;
            int matrixLeft = matrixBounds == null ? left : Math.round(matrixBounds.left);
            int matrixTop = matrixBounds == null ? top : Math.round(matrixBounds.top);
            int matrixWidth = matrixBounds == null ? drawWidth : Math.round(matrixBounds.width);
            int matrixHeight = matrixBounds == null ? drawHeight : Math.round(matrixBounds.height);

            int idx = 0;
            for (int r = 0; r < Constants.MATRIX_GRID_SIZE; ++r) {
                int offset = Constants.ROW_OFFSETS[r];
                int count = Constants.MATRIX_GRID_SIZE - 2 * offset;
                for (int c = 0; c < count; ++c) {
                    int val = 0;
                    if (matrixArtwork) {
                        // These preview PNGs draw each LED as a hollow square.
                        // A single center sample lands in its black hole, so
                        // inspect only this LED's exact source cell. Never fit
                        // the artwork's lit-pixel bounds to the full matrix.
                        int gridColumn = offset + c;
                        int cellLeft = matrixLeft + gridColumn * matrixWidth / Constants.MATRIX_GRID_SIZE;
                        int cellRight = matrixLeft + (gridColumn + 1) * matrixWidth / Constants.MATRIX_GRID_SIZE;
                        int cellTop = matrixTop + r * matrixHeight / Constants.MATRIX_GRID_SIZE;
                        int cellBottom = matrixTop + (r + 1) * matrixHeight / Constants.MATRIX_GRID_SIZE;
                        for (int y = cellTop; y < cellBottom; y++) {
                            for (int x = cellLeft; x < cellRight; x++) {
                                val = Math.max(val, getPixelLuminance(mDrawableSourcePixels[y * sampleSize + x]));
                            }
                        }
                        // Unlit LEDs in the toy mockups are dark gray. Ignore
                        // them while preserving hollow outlines and dim colors.
                        val = val <= 48 ? 0 : ((val - 48) * 255) / (255 - 48);
                    } else {
                        int cellLeft = left + (offset + c) * drawWidth / Constants.MATRIX_GRID_SIZE;
                        int cellRight = left + (offset + c + 1) * drawWidth / Constants.MATRIX_GRID_SIZE;
                        int cellTop = top + r * drawHeight / Constants.MATRIX_GRID_SIZE;
                        int cellBottom = top + (r + 1) * drawHeight / Constants.MATRIX_GRID_SIZE;
                        for (int y = cellTop; y < cellBottom; y++) {
                            for (int x = cellLeft; x < cellRight; x++) {
                                val = Math.max(val, getPixelLuminance(
                                        mDrawableSourcePixels[y * sampleSize + x]));
                            }
                        }
                    }
                    if (idx < Constants.MATRIX_PHYSICAL_LEDS) {
                        mCurrentFrame[idx++] = Math.min(255, Math.max(0, val));
                    }
                }
            }
            bitmap.recycle();
            postInvalidate();
        } catch (Exception ignored) {
        }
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

    private static GridBounds findMatrixGridBounds(int[] pixels, int width, int height) {
        int[] columns = new int[width];
        int[] rows = new int[height];
        for (int y = 0; y < height; y++) {
            int rowOffset = y * width;
            for (int x = 0; x < width; x++) {
                if (getPixelLuminance(pixels[rowOffset + x]) > 8) {
                    columns[x]++;
                    rows[y]++;
                }
            }
        }
        List<Float> columnCenters = getRunCenters(columns, Math.max(2, height / 128));
        List<Float> rowCenters = getRunCenters(rows, Math.max(2, width / 128));
        if (columnCenters.size() < 20 || rowCenters.size() < 20
                || columnCenters.size() > 30 || rowCenters.size() > 30) return null;

        float pitchX = medianPitch(columnCenters);
        float pitchY = medianPitch(rowCenters);
        if (pitchX <= 0 || pitchY <= 0 || Math.abs(pitchX - pitchY) > Math.max(pitchX, pitchY) * 0.12f) {
            return null;
        }
        float left = columnCenters.get(0) - pitchX / 2f;
        float top = rowCenters.get(0) - pitchY / 2f;
        float gridWidth = pitchX * Constants.MATRIX_GRID_SIZE;
        float gridHeight = pitchY * Constants.MATRIX_GRID_SIZE;
        if (left < 0 || top < 0 || left + gridWidth > width
                || top + gridHeight > height) return null;
        return new GridBounds(left, top, gridWidth, gridHeight);
    }

    private static List<Float> getRunCenters(int[] coverage, int minCoverage) {
        List<Float> centers = new ArrayList<>();
        int start = -1;
        for (int i = 0; i <= coverage.length; i++) {
            boolean occupied = i < coverage.length && coverage[i] >= minCoverage;
            if (occupied && start < 0) start = i;
            else if (!occupied && start >= 0) {
                centers.add((start + i - 1) / 2f);
                start = -1;
            }
        }
        return centers;
    }

    private static float medianPitch(List<Float> centers) {
        float[] differences = new float[centers.size() - 1];
        for (int i = 1; i < centers.size(); i++) differences[i - 1] = centers.get(i) - centers.get(i - 1);
        Arrays.sort(differences);
        int middle = differences.length / 2;
        return (differences.length & 1) == 0
                ? (differences[middle - 1] + differences[middle]) / 2f
                : differences[middle];
    }

    private static final class GridBounds {
        final float left;
        final float top;
        final float width;
        final float height;

        GridBounds(float left, float top, float width, float height) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
        }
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
            int idx = 0;
            for (int r = 0; r < Constants.MATRIX_GRID_SIZE; r++) {
                int offset = Constants.ROW_OFFSETS[r];
                int count = Constants.MATRIX_GRID_SIZE - 2 * offset;
                for (int c = 0; c < count; c++) {
                    if (idx < Constants.MATRIX_PHYSICAL_LEDS) {
                        mPhysicalFrameScratch[idx++] = frame[r * Constants.MATRIX_GRID_SIZE + offset + c];
                    }
                }
            }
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
        playAnimation(frames, frameDurationMs, true);
    }

    /** Plays frames with an optional loop, retaining the final frame for one-shots. */
    public void playAnimation(int[][] frames, long frameDurationMs, boolean loop) {
        stopAnimation();
        clearMetadataArtwork();
        if (frames == null || frames.length == 0) return;
        mAnimationFrames = frames;
        mAnimationFrameIndex = 0;
        mAnimationFrameDurationMs = Math.max(16, frameDurationMs);
        mAnimationLoops = loop;
        mAnimationHandler.post(mAnimationTick);
    }

    /** Stops playback and keeps the most recently displayed frame. */
    public void stopAnimation() {
        mAnimationHandler.removeCallbacks(mAnimationTick);
        mAnimationFrames = null;
        mAnimationFrameIndex = 0;
    }

    @Override protected void onDetachedFromWindow() {
        mAnimationHandler.removeCallbacks(mAnimationTick);
        super.onDetachedFromWindow();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mAnimationFrames != null && mAnimationFrames.length > 0) {
            mAnimationHandler.post(mAnimationTick);
        }
    }

    public static int[] mapGridToPhysical(int[] grid625) {
        if (grid625 == null || grid625.length < Constants.CELLS) return grid625;
        return GlyphMatrixUtils.gridToPhysical(grid625);
    }

    private static boolean sIs4095Scale = false;

    public static int[] decodeFrameTo255(int[] frame) {
        if (frame == null) {
            sIs4095Scale = false;
            return new int[0];
        }
        int[] result = new int[frame.length];
        decodeFrameInto(frame, result);
        return result;
    }

    private static void decodeFrameInto(int[] frame, int[] result) {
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

        if (!isArgb && maxVal > Constants.MAX_BRIGHTNESS_2047 && maxVal <= Constants.MAX_BRIGHTNESS_4095) {
            sIs4095Scale = true;
        } else if (maxVal == 0) {
            sIs4095Scale = false;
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
                int divisor = sIs4095Scale ? Constants.MAX_BRIGHTNESS_4095 : Constants.MAX_BRIGHTNESS_2047;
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

    public int[] getCurrentFrame() {
        return mCurrentFrame.clone();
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
        if (mMetadataArtworkBitmap != null && mIsMatrixEnabled && !mBrightnessFeedbackActive) {
            mArtworkRect.set(centerX - gridAreaSize / 2f, centerY - gridAreaSize / 2f,
                    centerX + gridAreaSize / 2f, centerY + gridAreaSize / 2f);
            canvas.drawBitmap(mMetadataArtworkBitmap, null, mArtworkRect, mBitmapPaint);
            return;
        }
        float cellSize = gridAreaSize / Constants.MATRIX_GRID_SIZE;
        float ledRadius = cellSize * 0.36f;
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

                    canvas.drawCircle(cx, cy, ledRadius, mLedOnPaint);
                } else {
                    canvas.drawCircle(cx, cy, ledRadius, mLedOffPaint);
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
