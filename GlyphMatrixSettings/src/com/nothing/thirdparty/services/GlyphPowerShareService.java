/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services;

import android.app.Service;
import android.content.Intent;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;

import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/**
 * Handles reverse wireless charging (PowerShare) animation on the Glyph Matrix.
 */
public class GlyphPowerShareService extends Service {
    private static final String TAG = "GlyphPowerShare";
    private static final int[] TRAIL_X = {14, 15, 16, 17};
    private static final int[] BASE_FRAME = buildBaseFrame();

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private final byte[] mSysfsReadBuffer = new byte[32];
    private HandlerThread mPollThread;
    private Handler mPollHandler;
    private ContentObserver mSettingsObserver;
    private volatile boolean mEnabled = false;
    private volatile boolean mPowerShareActive = false;
    private volatile boolean mPowerShareReadFailedLogged = false;
    private int mPowerShareFrame = 0;

    private final Runnable mPowerSharePoll = new Runnable() {
        @Override
        public void run() {
            if (!mEnabled) return;

            Boolean active = readPowerShareActive();
            if (active != null && active != mPowerShareActive) {
                final boolean newActive = active;
                mPowerShareActive = newActive;
                mHandler.post(() -> onPowerShareStateChanged(newActive));
            }

            Handler pollHandler = mPollHandler;
            if (mEnabled && pollHandler != null) {
                pollHandler.postDelayed(this, Constants.POWER_SHARE_POLL_DELAY_MS);
            }
        }
    };

    private final Runnable mPowerShareAnimation = new Runnable() {
        @Override
        public void run() {
            if (!mPowerShareActive || !mEnabled) return;

            if (!GlyphService.isAnimationActive(GlyphService.AnimationType.POWER_SHARE)) {
                GlyphService.requestAnimation(GlyphService.AnimationType.POWER_SHARE);
            }
            if (!GlyphService.canRenderAnimation(GlyphService.AnimationType.POWER_SHARE)) {
                mHandler.postDelayed(this, Constants.POWER_SHARE_ANIMATION_DELAY_MS);
                return;
            }

            renderPowerShare();
            mPowerShareFrame = (mPowerShareFrame + 1) % 12;
            mHandler.postDelayed(this, Constants.POWER_SHARE_ANIMATION_DELAY_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();

        mSettingsObserver = new ContentObserver(mHandler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                updateSettings();
            }
        };
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.POWERSHARE_ENABLED),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, mSettingsObserver);

        updateSettings();
    }

    private void onPowerShareStateChanged(boolean active) {
        if (active && !mEnabled) return;
        GlyphChargingService.setPowerShareActive(active);
        if (active) {
            GlyphService.requestAnimation(GlyphService.AnimationType.POWER_SHARE);
            mPowerShareFrame = 0;
            mHandler.removeCallbacks(mPowerShareAnimation);
            mHandler.post(mPowerShareAnimation);
        } else {
            mHandler.removeCallbacks(mPowerShareAnimation);
            GlyphService.releaseAnimation(GlyphService.AnimationType.POWER_SHARE);
        }
    }

    private void updateSettings() {
        int defaultVal = getResources().getBoolean(R.bool.default_glyph_powershare_enabled) ? 1 : 0;
        mEnabled = Settings.Secure.getInt(getContentResolver(), Constants.POWERSHARE_ENABLED, defaultVal) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
        if (!mEnabled) {
            if (mPollHandler != null) {
                mPollHandler.removeCallbacks(mPowerSharePoll);
            }
            if (mPowerShareActive) {
                mPowerShareActive = false;
                GlyphChargingService.setPowerShareActive(false);
                mHandler.removeCallbacks(mPowerShareAnimation);
                GlyphService.releaseAnimation(GlyphService.AnimationType.POWER_SHARE);
            }
            return;
        }

        if (mPollThread == null) {
            mPollThread = new HandlerThread("GlyphPowerSharePoll", Process.THREAD_PRIORITY_BACKGROUND);
            mPollThread.start();
            mPollHandler = new Handler(mPollThread.getLooper());
        }
        mPollHandler.removeCallbacks(mPowerSharePoll);
        mPollHandler.post(mPowerSharePoll);
    }

    private Boolean readPowerShareActive() {
        try (FileInputStream input = new FileInputStream(Constants.SYSFS_REVERSE_STATUS)) {
            int count = input.read(mSysfsReadBuffer);
            if (count <= 0) return null;
            String value = new String(mSysfsReadBuffer, 0, count, StandardCharsets.US_ASCII).trim();
            long status = value.startsWith("0x") || value.startsWith("0X")
                    ? Long.parseLong(value.substring(2), 16) : Long.parseLong(value);
            mPowerShareReadFailedLogged = false;
            return status == 1;
        } catch (Exception e) {
            if (!mPowerShareReadFailedLogged) {
                Log.w(TAG, "Unable to read reverse wireless status", e);
                mPowerShareReadFailedLogged = true;
            }
            return null;
        }
    }

    private void renderPowerShare() {
        System.arraycopy(BASE_FRAME, 0, mFrameBuffer, 0, Constants.CELLS);
        int trail = mPowerShareFrame % TRAIL_X.length;
        pixel(mFrameBuffer, TRAIL_X[trail], 12);
        if (trail < TRAIL_X.length - 1) pixel(mFrameBuffer, TRAIL_X[trail + 1], 12);
        GlyphService.renderAnimationFrame(GlyphService.AnimationType.POWER_SHARE, mFrameBuffer);
    }

    private static int[] buildBaseFrame() {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        // Adapt the stock SystemUI reverse charging mark (battery with transfer arrow)
        // to the 25x25 matrix.
        line(frame, 7, 5, 17, 5);
        line(frame, 7, 5, 7, 19);
        line(frame, 7, 19, 9, 21);
        line(frame, 9, 21, 16, 21);
        line(frame, 16, 21, 18, 19);
        line(frame, 18, 19, 18, 5);
        line(frame, 10, 4, 10, 3);
        line(frame, 10, 3, 15, 3);
        line(frame, 15, 3, 15, 4);

        // Stock icon's right-facing transfer arrow.
        line(frame, 11, 16, 11, 14);
        line(frame, 11, 14, 12, 12);
        line(frame, 12, 12, 14, 11);
        line(frame, 14, 11, 18, 11);
        line(frame, 18, 11, 18, 9);
        line(frame, 18, 9, 21, 12);
        line(frame, 21, 12, 18, 15);
        line(frame, 18, 15, 18, 13);
        line(frame, 18, 13, 14, 13);
        line(frame, 14, 13, 13, 14);
        line(frame, 13, 14, 13, 16);
        return frame;
    }

    private static void pixel(int[] frame, int x, int y) {
        GlyphMatrixUtils.setPixel(frame, x, y, Constants.MAX_BRIGHTNESS_2047);
    }

    private static void line(int[] frame, int x0, int y0, int x1, int y1) {
        int dx = Math.abs(x1 - x0), sx = x0 < x1 ? 1 : -1;
        int dy = -Math.abs(y1 - y0), sy = y0 < y1 ? 1 : -1;
        int error = dx + dy;
        while (true) {
            pixel(frame, x0, y0);
            if (x0 == x1 && y0 == y1) break;
            int twiceError = 2 * error;
            if (twiceError >= dy) { error += dy; x0 += sx; }
            if (twiceError <= dx) { error += dx; y0 += sy; }
        }
    }

    @Override
    public void onDestroy() {
        mEnabled = false;
        if (mSettingsObserver != null) {
            try { getContentResolver().unregisterContentObserver(mSettingsObserver); } catch (Exception ignored) {}
            mSettingsObserver = null;
        }
        if (mPollHandler != null) {
            mPollHandler.removeCallbacks(mPowerSharePoll);
            mPollHandler = null;
        }
        if (mPollThread != null) {
            mPollThread.quitSafely();
            mPollThread = null;
        }
        if (mPowerShareActive) {
            mPowerShareActive = false;
            GlyphChargingService.setPowerShareActive(false);
            GlyphService.releaseAnimation(GlyphService.AnimationType.POWER_SHARE);
        }
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
