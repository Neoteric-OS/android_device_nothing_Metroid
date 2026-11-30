/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.util.Size;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;

/** Mirror toy using rear camera. */
public class MirrorToyService extends BaseToyService {
    private static final int[] GAMMA_LUT = buildGammaLut();

    private static int[] buildGammaLut() {
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            lut[i] = Math.round((float) Math.pow(i / 255.0, 1.15) * Constants.MAX_BRIGHTNESS_4095);
        }
        return lut;
    }

    private volatile CameraDevice mCamera;
    private volatile CameraCaptureSession mCameraSession;
    private volatile ImageReader mCameraReader;
    private volatile HandlerThread mCameraThread;
    private volatile Handler mCameraHandler;
    private volatile int mMirrorGeneration;

    private int[] mCachedMirrorFrame;
    private final int[] mLumaGrid = new int[Constants.CELLS];
    private final int[] mPhysLumas = new int[Constants.MATRIX_PHYSICAL_LEDS];
    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private byte[] mYPlaneScratch;

    @Override
    protected void onToyCreate() {
        // Show the static mirror glyph until the toy is activated.
        draw(getMirrorFrame());
    }

    @Override
    protected void onChange() {
        // Initial bind, screen-on and toy previews use EVENT_CHANGE. Keep the
        // static glyph visible unless the camera preview is already running.
        if (mCamera == null && mCameraThread == null) {
            draw(getMirrorFrame());
        }
    }

    @Override
    protected void onLongPress() {
        startMirrorCamera();
    }

    @Override
    protected void onAod() {
        mAod = true;
    }

    @Override
    protected void onToyUnbind() {
        closeMirrorCamera();
    }

    @Override
    protected void onToyDestroy() {
        closeMirrorCamera();
    }

    /**
     * Renders the mirror toy drawable into a cached matrix frame. The drawable is a
     * 512x512 vector containing a 25x25 LED grid (13.05px cells, 17.82px pitch,
     * inset by 36px), so it is rasterized once at full size and sampled at each cell center.
     */
    private int[] getMirrorFrame() {
        if (mCachedMirrorFrame != null) return mCachedMirrorFrame;
        final float gridOffset = 36f;
        final float gridPitch = 17.82f;
        int[] frame = GlyphMatrixUtils.allocateFrame();
        try {
            int resId = getResources().getIdentifier(
                    Constants.DRAWABLE_IC_TOY_MIRROR, "drawable", getPackageName());
            if (resId == 0) {
                mCachedMirrorFrame = frame;
                return frame;
            }
            Drawable drawable = getResources().getDrawable(resId, getTheme());
            if (drawable == null) {
                mCachedMirrorFrame = frame;
                return frame;
            }
            int size = 512;
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(bitmap);
                drawable.setBounds(0, 0, size, size);
                drawable.draw(canvas);
                for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
                    for (int x = 0; x < Constants.MATRIX_GRID_SIZE; x++) {
                        int px = (int) (gridOffset + (x + 0.5f) * gridPitch);
                        int py = (int) (gridOffset + (y + 0.5f) * gridPitch);
                        int color = bitmap.getPixel(px, py);
                        int alpha = Color.alpha(color);
                        int luminance = (Color.red(color) * 54
                                + Color.green(color) * 183
                                + Color.blue(color) * 19) / 256;
                        if (alpha > 64 && luminance > 96) {
                            GlyphMatrixUtils.setPixel(frame, x, y,
                                    luminance * Constants.MAX_BRIGHTNESS_2047 / 255);
                        }
                    }
                }
            } finally {
                bitmap.recycle();
            }
        } catch (Exception ignored) {
        }
        mCachedMirrorFrame = frame;
        return frame;
    }

    private synchronized void startMirrorCamera() {
        if (mCamera != null || mCameraThread != null) return;
        try {
            final int generation = ++mMirrorGeneration;
            CameraManager manager = getSystemService(CameraManager.class);
            if (manager == null) return;
            String selected = null;
            for (String cameraId : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(cameraId);
                Integer facing = info.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    selected = cameraId;
                    break;
                }
            }
            if (selected == null) return;
            Size size = new Size(176, 144);
            final ImageReader reader = ImageReader.newInstance(
                    size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
            mCameraReader = reader;
            mCameraThread = new HandlerThread("GlyphMirrorCamera", Process.THREAD_PRIORITY_BACKGROUND);
            mCameraThread.start();
            mCameraHandler = new Handler(mCameraThread.getLooper());
            reader.setOnImageAvailableListener(imageReader -> onMirrorImage(imageReader, generation), mCameraHandler);
            manager.openCamera(selected, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    if (generation != mMirrorGeneration || reader != mCameraReader) {
                        camera.close();
                        return;
                    }
                    mCamera = camera;
                    try {
                        camera.createCaptureSession(Collections.singletonList(reader.getSurface()),
                                new CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(CameraCaptureSession session) {
                                        if (generation != mMirrorGeneration || mCamera != camera || reader != mCameraReader) {
                                            session.close();
                                            return;
                                        }
                                        mCameraSession = session;
                                        try {
                                            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                            request.addTarget(reader.getSurface());
                                            request.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                                            session.setRepeatingRequest(request.build(), null, mCameraHandler);
                                        } catch (CameraAccessException ignored) { closeMirrorCamera(); }
                                    }
                                    @Override public void onConfigureFailed(CameraCaptureSession session) {
                                        session.close();
                                        if (generation == mMirrorGeneration) { closeMirrorCamera(); }
                                    }
                                }, mCameraHandler);
                    } catch (CameraAccessException ignored) {
                        if (generation == mMirrorGeneration) { closeMirrorCamera(); }
                    }
                }
                @Override public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    if (generation == mMirrorGeneration) { closeMirrorCamera(); }
                }
                @Override public void onError(CameraDevice camera, int error) {
                    camera.close();
                    if (generation == mMirrorGeneration) { closeMirrorCamera(); }
                }
            }, mCameraHandler);
        } catch (Exception e) {
            closeMirrorCamera();
        }
    }

    private void onMirrorImage(ImageReader reader, int generation) {
        if (generation != mMirrorGeneration || reader != mCameraReader) return;
        Image image = reader.acquireLatestImage();
        if (image == null) return;
        try {
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer yPlane = plane.getBuffer();
            int yLen = yPlane.remaining();
            if (mYPlaneScratch == null || mYPlaneScratch.length < yLen) {
                mYPlaneScratch = new byte[yLen];
            }
            yPlane.get(mYPlaneScratch, 0, yLen);
            byte[] yBytes = mYPlaneScratch;

            int width = image.getWidth(), height = image.getHeight();
            int rowStride = plane.getRowStride(), pixelStride = plane.getPixelStride();
            int gridSize = Constants.MATRIX_GRID_SIZE;
            int square = Math.min(width, height);
            int cropX = (width - square) / 2;
            int cropY = (height - square) / 2;

            int[] lumaGrid = mLumaGrid;
            int[] physLumas = mPhysLumas;
            int physIdx = 0;

            for (int y = 0; y < gridSize; y++) {
                // Stock camera path center-crops to a square, rotates 90 degrees,
                // mirrors horizontally and scales the image to 25x25.
                int offset = Constants.ROW_OFFSETS[y];
                int sx0 = cropX + (y * square) / gridSize;
                int sx1 = Math.max(sx0 + 1, cropX + ((y + 1) * square) / gridSize);
                int rowBase = y * gridSize;
                for (int x = offset; x < gridSize - offset; x++) {
                    int sy0 = cropY + (x * square) / gridSize;
                    int sy1 = Math.max(sy0 + 1, cropY + ((x + 1) * square) / gridSize);
                    int sum = 0;
                    int count = 0;
                    for (int sy = sy0; sy < sy1; sy++) {
                        int rowOffset = sy * rowStride;
                        for (int sx = sx0; sx < sx1; sx++) {
                            int idx = rowOffset + sx * pixelStride;
                            if (idx < yLen) {
                                sum += yBytes[idx] & 0xff;
                                count++;
                            }
                        }
                    }
                    int luma = count > 0 ? (sum / count) : 0;
                    lumaGrid[rowBase + x] = luma;
                    if (physIdx < physLumas.length) {
                        physLumas[physIdx++] = luma;
                    }
                }
            }

            // Compute adaptive contrast over the 489 physical circular LEDs so
            // dim indoor scenes fill the full matrix while pitch-black stays off.
            Arrays.sort(physLumas, 0, physIdx);
            int p5 = physIdx > 0 ? physLumas[physIdx * 5 / 100] : 0;
            int p98 = physIdx > 0 ? physLumas[Math.min(physIdx - 1, physIdx * 98 / 100)] : 255;
            int lo = Math.max(16, Math.min(64, p5));
            int hi = Math.max(lo + 64, p98);
            float scale = 255.0f / (float) (hi - lo);

            int[] frame = mFrameBuffer;
            GlyphMatrixUtils.clearFrame(frame);
            for (int y = 0; y < gridSize; y++) {
                int offset = Constants.ROW_OFFSETS[y];
                int rowBase = y * gridSize;
                for (int x = offset; x < gridSize - offset; x++) {
                    int luma = lumaGrid[rowBase + x];
                    if (luma > lo) {
                        int lutIdx = Math.min(255, Math.round((luma - lo) * scale));
                        frame[rowBase + x] = GAMMA_LUT[lutIdx];
                    }
                }
            }
            draw(frame);
        } catch (Exception ignored) {
        } finally { image.close(); }
    }

    private synchronized void closeMirrorCamera() {
        mMirrorGeneration++;
        if (mCameraSession != null) { try { mCameraSession.close(); } catch (Exception ignored) {} mCameraSession = null; }
        if (mCamera != null) { try { mCamera.close(); } catch (Exception ignored) {} mCamera = null; }
        if (mCameraReader != null) { try { mCameraReader.close(); } catch (Exception ignored) {} mCameraReader = null; }
        if (mCameraThread != null) { mCameraThread.quitSafely(); mCameraThread = null; mCameraHandler = null; }
    }
}