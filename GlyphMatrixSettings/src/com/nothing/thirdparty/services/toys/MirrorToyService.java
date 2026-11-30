/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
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

import java.util.Collections;

/** Mirror toy using rear camera. */
public class MirrorToyService extends BaseToyService {
    private static final String TAG = "MirrorToy";

    private volatile CameraDevice mCamera;
    private volatile CameraCaptureSession mCameraSession;
    private volatile ImageReader mCameraReader;
    private volatile HandlerThread mCameraThread;
    private volatile Handler mCameraHandler;
    private volatile int mMirrorGeneration;
    private int mMirrorBlackPoint = 100;

    @Override
    public ToyType getToyType() {
        return ToyType.MIRROR;
    }

    @Override
    protected void onToyCreate() {
        // Show the static mirror glyph until the toy is activated.
        draw(loadMirrorFrame());
    }

    @Override
    protected void onChange() {
        // Initial bind, screen-on and toy previews use EVENT_CHANGE. Keep the
        // static glyph visible unless the camera preview is already running.
        if (mCamera == null && mCameraThread == null) {
            draw(loadMirrorFrame());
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
     * Renders the mirror toy drawable into a matrix frame. The drawable is a
     * 512x512 vector containing a 25x25 LED grid (13.05px cells, 17.82px pitch,
     * inset by 36px), so it is rasterized at full size and each cell is sampled
     * at its center to avoid scaling artifacts.
     */
    private int[] loadMirrorFrame() {
        final float gridOffset = 36f;
        final float gridPitch = 17.82f;
        int[] frame = GlyphMatrixUtils.allocateFrame();
        try {
            Drawable drawable = getResources().getDrawable(
                    getResources().getIdentifier(Constants.DRAWABLE_IC_TOY_MIRROR,
                            "drawable", getPackageName()), getTheme());
            if (drawable == null) return frame;
            int size = 512;
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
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
            bitmap.recycle();
        } catch (Exception ignored) {
        }
        return frame;
    }

    private synchronized void startMirrorCamera() {
        if (mCamera != null || mCameraThread != null) return;
        try {
            final int generation = ++mMirrorGeneration;
            mMirrorBlackPoint = android.os.SystemProperties.getInt("com.nothing.camera.black.point", 100);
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
            android.util.Size size = new android.util.Size(176, 144);
            final ImageReader reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), android.graphics.ImageFormat.YUV_420_888, 2);
            mCameraReader = reader;
            mCameraThread = new HandlerThread("GlyphMirrorCamera");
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
            java.nio.ByteBuffer yPlane = plane.getBuffer();
            int width = image.getWidth(), height = image.getHeight();
            int rowStride = plane.getRowStride(), pixelStride = plane.getPixelStride();
            int[] frame = GlyphMatrixUtils.allocateFrame();
            int square = Math.min(width, height);
            int cropX = (width - square) / 2;
            int cropY = (height - square) / 2;
            for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) for (int x = 0; x < Constants.MATRIX_GRID_SIZE; x++) {
                // Stock camera path center-crops to a square, rotates 90 degrees,
                // mirrors horizontally and scales the image to 25x25.
                int sx = cropX + y * square / Constants.MATRIX_GRID_SIZE;
                int sy = cropY + x * square / Constants.MATRIX_GRID_SIZE;
                int index = sy * rowStride + sx * pixelStride;
                int light = Math.max(0, Math.min(255, (yPlane.get(index) & 0xff) - mMirrorBlackPoint));
                GlyphMatrixUtils.setPixel(frame, x, y, light * 16);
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