/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.hardware;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.util.Log;
import android.view.KeyEvent;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.ColorUtils;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

import vendor.hardware.light.HwExtLight;
import vendor.hardware.light.IGlyphTouchCallback;
import vendor.hardware.light.ILightsExtension;
import vendor.hardware.light.ILightsExtensionStateListener;

/**
 * Hardware abstraction layer for the Glyph Matrix LED array: manages the
 * {@link ILightsExtension} HAL binder connection, HAL touch callback forwarding,
 * coalesced background frame writes, sysfs fallback, and session wake lock.
 */
public final class GlyphMatrixHardware {
    private static final String TAG = "GlyphMatrixHardware";
    private static final int[] EMPTY_HAL_FRAME = new int[0];
    private static final int MAX_HAL_CONNECT_RETRIES = 5;
    private static final long INITIAL_HAL_RETRY_DELAY_MS = 200L;

    public interface TouchKeyListener {
        void onTouchKey(int keyCode, int action);
    }

    public interface HalStateListener {
        void onHalStateChanged(int state, int param);
    }

    private final Context mContext;
    private final Handler mMainHandler;
    private final TouchKeyListener mTouchKeyListener;
    private final HalStateListener mHalStateListener;

    private final Object mHalLock = new Object();
    private volatile ILightsExtension mLightsExtension;
    private IBinder mRegisteredTouchHalBinder;
    private IGlyphTouchCallback.Stub mTouchCallback;
    private ILightsExtensionStateListener.Stub mStateListener;
    private volatile int mMatrixLightId = Constants.LIGHT_ID_MATRIX;
    private int mHalConnectRetries = 0;
    private boolean mHalRetryScheduled = false;
    private final Runnable mConnectHalRetryRunnable = () -> {
        mHalRetryScheduled = false;
        connectHal();
    };

    private final Object mWriteLock = new Object();
    private HandlerThread mHalWriteThread;
    private volatile Handler mHalWriteHandler;
    private boolean mHasPendingHalWrite = false;
    private int mPendingHalLightId = Constants.LIGHT_ID_MATRIX;
    private int[] mPendingHalColors;
    private int mPendingHalBrightness;
    private Runnable mPendingOnFailure;
    private final Runnable mHalWriteRunnable = this::flushPendingHalWrite;

    private boolean mFallbackInitialized = false;
    private volatile boolean mWritingHalFrame = false;

    private final Object mWakeLockLock = new Object();
    private PowerManager.WakeLock mWakeLock;

    public GlyphMatrixHardware(Context context, Handler mainHandler,
            TouchKeyListener touchKeyListener, HalStateListener halStateListener) {
        mContext = context.getApplicationContext();
        mMainHandler = mainHandler;
        mTouchKeyListener = touchKeyListener;
        mHalStateListener = halStateListener;
    }

    public void start() {
        mHalWriteThread = new HandlerThread("GlyphHalWriter", Process.THREAD_PRIORITY_BACKGROUND);
        mHalWriteThread.start();
        mHalWriteHandler = new Handler(mHalWriteThread.getLooper());
    }

    public void stop() {
        synchronized (mHalLock) {
            mMainHandler.removeCallbacks(mConnectHalRetryRunnable);
            mHalRetryScheduled = false;
            if (mLightsExtension != null) {
                if (mTouchCallback != null) {
                    try {
                        mLightsExtension.unregisterTouchCallback(mTouchCallback);
                    } catch (RemoteException ignored) {
                    }
                }
                if (mStateListener != null) {
                    try {
                        mLightsExtension.unregisterStateListener(mStateListener);
                    } catch (RemoteException ignored) {
                    }
                }
            }
            mRegisteredTouchHalBinder = null;
        }
        Handler halWriter = mHalWriteHandler;
        mHalWriteHandler = null;
        if (halWriter != null) {
            halWriter.removeCallbacks(mHalWriteRunnable);
        }
        flushPendingHalWrite();
        if (mHalWriteThread != null) {
            mHalWriteThread.quitSafely();
            mHalWriteThread = null;
        }
        releaseWakeLock();
    }

    public int getMatrixLightId() {
        return mMatrixLightId;
    }

    public void resetFallback() {
        mFallbackInitialized = false;
    }

    public void acquireWakeLock() {
        synchronized (mWakeLockLock) {
            if (mWakeLock == null) {
                PowerManager pm = (PowerManager) mContext.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                            "GlyphMatrixSettings:WakeLock");
                    mWakeLock.setReferenceCounted(false);
                }
            }
            if (mWakeLock != null && !mWakeLock.isHeld()) {
                // Keep the CPU awake for the full active glyph session; released when the matrix turns off.
                mWakeLock.acquire();
            }
        }
    }

    public void releaseWakeLock() {
        synchronized (mWakeLockLock) {
            if (mWakeLock != null && mWakeLock.isHeld()) {
                try {
                    mWakeLock.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void connectHal() {
        synchronized (mHalLock) {
            if (mLightsExtension != null && mLightsExtension.asBinder().isBinderAlive()) {
                mHalConnectRetries = 0;
                mHalRetryScheduled = false;
                mMainHandler.removeCallbacks(mConnectHalRetryRunnable);
                registerHalTouchCallbackLocked();
                return;
            }
            mLightsExtension = null;
            mRegisteredTouchHalBinder = null;

            try {
                IBinder lightsBinder = ServiceManager.getService("android.hardware.light.ILights/default");
                if (lightsBinder != null) {
                    IBinder extBinder = lightsBinder.getExtension();
                    if (extBinder != null) {
                        onHalConnectedLocked(ILightsExtension.Stub.asInterface(extBinder),
                                "ILights extension binder");
                        return;
                    } else {
                        Log.w(TAG, "ILights binder has no extension");
                    }
                } else {
                    Log.w(TAG, "android.hardware.light.ILights/default service not found");
                }

                IBinder directExtBinder = ServiceManager.getService("vendor.hardware.light.ILightsExtension/default");
                if (directExtBinder != null) {
                    onHalConnectedLocked(ILightsExtension.Stub.asInterface(directExtBinder),
                            "vendor.hardware.light.ILightsExtension/default directly");
                    return;
                } else {
                    Log.w(TAG, "vendor.hardware.light.ILightsExtension/default service not found");
                }
            } catch (Exception e) {
                Log.e(TAG, "Error connecting to Lights HAL: " + e.getMessage());
            }

            if (!mHalRetryScheduled && mHalConnectRetries < MAX_HAL_CONNECT_RETRIES) {
                long delay = INITIAL_HAL_RETRY_DELAY_MS * (1L << mHalConnectRetries);
                mHalConnectRetries++;
                mHalRetryScheduled = true;
                Log.i(TAG, "Scheduling HAL reconnect attempt " + mHalConnectRetries + "/"
                        + MAX_HAL_CONNECT_RETRIES + " in " + delay + "ms");
                mMainHandler.postDelayed(mConnectHalRetryRunnable, delay);
            } else if (mHalConnectRetries >= MAX_HAL_CONNECT_RETRIES) {
                Log.e(TAG, "Max HAL connect retries exceeded; falling back to sysfs");
            }
        }
    }

    /**
     * Enqueues a coalesced frame write to the background HAL writer thread.
     * If the writer thread is not running, performs the write synchronously.
     *
     * @param onWriteDeferred invoked if the write was deferred/failed and no newer write superseded it
     */
    public void enqueueFrameWrite(int lightId, int[] colors, int brightness,
            Runnable onWriteDeferred) {
        if (colors != null) {
            acquireWakeLock();
        }
        Handler halWriter = mHalWriteHandler;
        if (halWriter != null) {
            synchronized (mWriteLock) {
                mPendingHalLightId = lightId;
                mPendingHalColors = colors;
                mPendingHalBrightness = brightness;
                mPendingOnFailure = onWriteDeferred;
                mHasPendingHalWrite = true;
            }
            halWriter.removeCallbacks(mHalWriteRunnable);
            halWriter.post(mHalWriteRunnable);
        } else {
            if (!writeMatrixFrameToHardware(lightId, colors, brightness) && onWriteDeferred != null) {
                onWriteDeferred.run();
            }
        }
    }

    public boolean hasPendingWrite() {
        synchronized (mWriteLock) {
            return mHasPendingHalWrite;
        }
    }

    public boolean isWritingHalFrame() {
        return mWritingHalFrame;
    }

    private void flushPendingHalWrite() {
        final int lightId;
        final int[] colors;
        final int brightness;
        final Runnable onFailure;
        synchronized (mWriteLock) {
            if (!mHasPendingHalWrite) {
                return;
            }
            lightId = mPendingHalLightId;
            colors = mPendingHalColors;
            brightness = mPendingHalBrightness;
            onFailure = mPendingOnFailure;
            mHasPendingHalWrite = false;
            mPendingHalColors = null;
            mPendingOnFailure = null;
        }
        if (!writeMatrixFrameToHardware(lightId, colors, brightness) && onFailure != null) {
            onFailure.run();
        }
    }

    private boolean writeMatrixFrameToHardware(int lightId, int[] colors, int brightness) {
        connectHal();
        boolean halSuccess = false;
        ILightsExtension ext = mLightsExtension;
        if (ext != null) {
            mWritingHalFrame = true;
            try {
                if (colors == null) ext.setLightFrame(lightId, false, EMPTY_HAL_FRAME, 0);
                else ext.setLightFrame(lightId, true, colors, brightness);
                halSuccess = true;
            } catch (Exception e) {
                Log.e(TAG, "setLightFrame failed: " + e.getMessage());
                synchronized (mHalLock) {
                    mLightsExtension = null;
                    mRegisteredTouchHalBinder = null;
                    mHalConnectRetries = 0;
                }
                connectHal();
                ext = mLightsExtension;
                if (ext != null) {
                    try {
                        if (colors == null) ext.setLightFrame(lightId, false, EMPTY_HAL_FRAME, 0);
                        else ext.setLightFrame(lightId, true, colors, brightness);
                        halSuccess = true;
                    } catch (Exception retryEx) {
                        Log.e(TAG, "setLightFrame retry failed: " + retryEx.getMessage());
                        synchronized (mHalLock) {
                            mLightsExtension = null;
                            mRegisteredTouchHalBinder = null;
                        }
                    }
                }
            } finally {
                mWritingHalFrame = false;
            }
        }
        if (!halSuccess) {
            int retries;
            synchronized (mHalLock) {
                retries = mHalConnectRetries;
            }
            if (retries > 0 && retries < MAX_HAL_CONNECT_RETRIES) {
                Log.d(TAG, "HAL not ready, re-scheduling frame write");
                Handler retryHandler = mHalWriteHandler != null ? mHalWriteHandler : mMainHandler;
                retryHandler.postDelayed(() -> writeMatrixFrameToHardware(lightId, colors, brightness), 100);
                return false;
            }
            if (colors == null) writeSysfsFallback(new int[Constants.CELLS], 0);
            else writeSysfsFallback(colors, brightness);
        }
        if (colors == null) releaseWakeLock();
        return true;
    }

    private void onHalConnectedLocked(ILightsExtension extension, String source) {
        mLightsExtension = extension;
        selectMatrixLightIdLocked();
        registerHalTouchCallbackLocked();
        Log.i(TAG, "Connected to ILightsExtension via " + source);
        mHalConnectRetries = 0;
        mHalRetryScheduled = false;
        mMainHandler.removeCallbacks(mConnectHalRetryRunnable);
    }

    private void selectMatrixLightIdLocked() {
        if (mLightsExtension == null) return;
        try {
            HwExtLight[] lights = mLightsExtension.getLights();
            boolean hasMatrix = false;
            boolean hasAlternate = false;
            if (lights != null) {
                for (HwExtLight light : lights) {
                    if (light.id == Constants.LIGHT_ID_MATRIX) hasMatrix = true;
                    if (light.id == Constants.LIGHT_ID_MATRIX_ALT) hasAlternate = true;
                }
            }
            mMatrixLightId = (!hasMatrix && hasAlternate)
                    ? Constants.LIGHT_ID_MATRIX_ALT : Constants.LIGHT_ID_MATRIX;
        } catch (RemoteException e) {
            Log.w(TAG, "Unable to enumerate matrix light IDs", e);
            mMatrixLightId = Constants.LIGHT_ID_MATRIX;
        }
    }

    private void registerHalTouchCallbackLocked() {
        ILightsExtension ext = mLightsExtension;
        if (ext == null) return;
        IBinder binder = ext.asBinder();
        if (binder == null || !binder.isBinderAlive() || binder == mRegisteredTouchHalBinder) {
            return;
        }
        try {
            if (mTouchCallback == null) {
                mTouchCallback = new IGlyphTouchCallback.Stub() {
                    @Override
                    public void onTouchKey(int keyCode, boolean pressed) {
                        if (keyCode == Constants.KEYCODE_AW9380X && mTouchKeyListener != null) {
                            int action = pressed ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP;
                            mTouchKeyListener.onTouchKey(keyCode, action);
                        }
                    }

                    @Override
                    public String getInterfaceHash() {
                        return IGlyphTouchCallback.HASH;
                    }

                    @Override
                    public int getInterfaceVersion() {
                        return IGlyphTouchCallback.VERSION;
                    }
                };
            }
            ext.registerTouchCallback(mTouchCallback);
            if (mHalStateListener != null) {
                if (mStateListener == null) {
                    mStateListener = new ILightsExtensionStateListener.Stub() {
                        @Override
                        public void onStateChange(int state, int param) {
                            mHalStateListener.onHalStateChanged(state, param);
                        }

                        @Override
                        public String getInterfaceHash() {
                            return ILightsExtensionStateListener.HASH;
                        }

                        @Override
                        public int getInterfaceVersion() {
                            return ILightsExtensionStateListener.VERSION;
                        }
                    };
                }
                ext.registerStateListener(mStateListener);
            }
            mRegisteredTouchHalBinder = binder;
            Log.i(TAG, "Registered HAL touch & state callbacks");
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to register HAL touch callback", e);
        }
    }

    private void writeSysfsFallback(int[] colors, int brightness) {
        try {
            if (!mFallbackInitialized) {
                writeSysfsDirect(Constants.SYSFS_POWER, "1");
                writeSysfsDirect(Constants.SYSFS_LIGHT_ID_INFO, Constants.LIGHT_ID_MATRIX + " 1\n");
                mFallbackInitialized = true;
            }

            int[] physical = (colors.length == Constants.CELLS)
                    ? GlyphMatrixUtils.gridToPhysical(colors) : colors;
            StringBuilder sb = new StringBuilder(physical.length * 5);
            for (int i = 0; i < physical.length; i++) {
                int val = ColorUtils.applyBrightnessScaling(physical[i], brightness);
                sb.append(val).append(i + 1 == physical.length ? "\n" : " ");
            }
            writeSysfsDirect(Constants.SYSFS_FRAME_BRIGHTNESS, sb.toString());
        } catch (Exception e) {
            Log.e(TAG, "writeSysfsFallback error: " + e.getMessage());
        }
    }

    private static void writeSysfsDirect(String path, String value) {
        try (FileOutputStream fos = new FileOutputStream(path);
             OutputStreamWriter writer = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
            writer.write(value);
            writer.flush();
        } catch (Exception e) {
            Log.e(TAG, "Failed writing " + path + ": " + e.getMessage());
        }
    }
}
