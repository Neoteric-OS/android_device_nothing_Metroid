/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.util.Log;

import vendor.hardware.light.ILightsExtension;
import vendor.hardware.light.HwExtLight;
import vendor.hardware.light.IGlyphTouchCallback;

import android.view.KeyEvent;

import androidx.preference.PreferenceManager;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.GlyphTouchButtonManager;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.services.GlyphAutoBrightnessService;
import com.nothing.thirdparty.services.GlyphCallService;
import com.nothing.thirdparty.services.GlyphChargingService;
import com.nothing.thirdparty.services.GlyphFlipService;
import com.nothing.thirdparty.services.GlyphMusicVisualizerService;
import com.nothing.thirdparty.services.GlyphPowerShareService;
import com.nothing.thirdparty.services.GlyphRecordingLedService;
import com.nothing.thirdparty.services.GlyphVolumeService;
import com.nothing.thirdparty.utils.ColorUtils;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;

import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public class GlyphService extends Service {

    private static final String TAG = "GlyphService";
    private static final String LIVE_NOTIFICATION_SESSION_KEY = "live:notification";
    public static final String ACTION_BIND_GLYPH_SERVICE = "com.nothing.thirdparty.bind_glyphservice";
    public static final String ACTION_FRAME_UPDATED = "com.nothing.thirdparty.ACTION_FRAME_UPDATED";
    public static final String EXTRA_FRAME = "extra_frame";
    public static final String EXTRA_BRIGHTNESS = "extra_brightness";

    private volatile ILightsExtension mLightsExtension;
    private final Object mHalLock = new Object();
    private IBinder mRegisteredTouchHalBinder;
    private GlyphTouchButtonManager mTouchManager;
    private IGlyphTouchCallback.Stub mTouchCallback;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private HandlerThread mHalWriteThread;
    private volatile Handler mHalWriteHandler;
    private boolean mHasPendingHalWrite = false;
    private int mPendingHalLightId = Constants.LIGHT_ID_MATRIX;
    private int[] mPendingHalColors;
    private int mPendingHalBrightness;
    private final Runnable mHalWriteRunnable = this::flushPendingHalWrite;
    private volatile boolean mSessionOpen = false;
    private volatile boolean mAppMatrixActive;
    // Track each SDK client's session lifetime independently, as stock does.
    private final Object mFrameSessionsLock = new Object();
    private final Map<String, MatrixFrameSession> mFrameSessions = new HashMap<>();
    private final Map<String, Runnable> mPendingAppZeroReleases = new HashMap<>();
    private long mNextFrameSessionOrder;
    private MatrixFrameSession mRenderedFrameSession;
    private int mMatrixLightId = Constants.LIGHT_ID_MATRIX;
    private int mRenderedFrameLightId = Constants.LIGHT_ID_MATRIX;

    private static final class MatrixFrameSession {
        final String key;
        final long order;
        final int lightId;
        int[] frame;
        int brightness;

        MatrixFrameSession(String key, long order, int lightId) {
            this.key = key;
            this.order = order;
            this.lightId = lightId;
        }
    }
    // Built-in and SDK frames share one ordered session queue.
    private volatile boolean mDisplayActive;
    private volatile boolean mDisplayEndPending;
    private volatile boolean mNotificationAnimationActive;
    private volatile boolean mMusicVisualizerActive;
    private volatile boolean mMusicVisualizerRequested;
    private volatile boolean mMusicVisualizerPausedByOverride;
    private volatile boolean mMusicVisualizerSuppressedByToy;
    private volatile String mExternalFrameOverrideKey;
    private volatile int mLastStoppedToyUid = -1;
    private volatile long mLastStoppedToyUptimeMs = 0L;
    private boolean mToyFrameSeen;
    private volatile boolean mMatrixEnabled = true;
    private volatile int mMatrixBrightness = Constants.MAX_BRIGHTNESS_4095;
    private long mTimeoutDurationMs = Constants.TOY_TIMEOUT_DEFAULT_MS;
    private long mLastFrameTime = 0;
    private int[] mLastFrame = null;
    private int mLastBrightness = 4096;
    private int[] mBrightnessFeedbackRestoreFrame;
    private boolean mBrightnessFeedbackActive;
    private boolean mRenderingBrightnessFeedback;
    private final Runnable mEndBrightnessFeedback = new Runnable() {
        @Override public void run() {
            int[] restore = mBrightnessFeedbackRestoreFrame;
            mBrightnessFeedbackRestoreFrame = null;
            mBrightnessFeedbackActive = false;
            if (restore == null || restore.length == 0) turnOffMatrix();
            else applyMatrixFrame(restore);
        }
    };
    private boolean mFallbackInitialized = false;
    private volatile boolean mEssentialNotificationActive = false;
    private boolean mEssentialIndicatorRendered = false;
    private volatile int[] mEssentialNotificationIcon;
    private volatile int[] mLiveNotificationFrame;
    private int[] mPendingNotificationIcon;
    private int[][] mPendingNotificationFrames;
    private volatile boolean mTorchActive = false;
    private volatile int mAutoBrightnessValue = -1;
    private volatile boolean mAutoBrightnessEnabled = false;
    private volatile String mPhoneState = TelephonyManager.EXTRA_STATE_IDLE;
    private volatile boolean mVolumeVisible = false;
    private volatile boolean mFlipped = false;
    private int mNotificationAnimationFrame = 0;
    private final Runnable mNotificationIconClearRunnable = new Runnable() {
        @Override public void run() {
            mPendingNotificationIcon = null;
            finishNotificationAnimation();
        }
    };
    private final Runnable mNotificationAnimationRunnable = new Runnable() {
        @Override public void run() {
            if (mMusicVisualizerActive) {
                // Notifications temporarily take the matrix from the visualizer.
                suspendMusicVisualizerForOverride(GlyphService.this);
            }
            if (!mNotificationAnimationActive || !isMatrixEnabled() || mTorchActive) {
                finishNotificationAnimation();
                return;
            }
            if (mPendingNotificationFrames != null
                    && mNotificationAnimationFrame < mPendingNotificationFrames.length) {
                applyMatrixFrame(mPendingNotificationFrames[mNotificationAnimationFrame++]);
                mHandler.postDelayed(this, 40);
                return;
            }
            if (mNotificationAnimationFrame >= (mPendingNotificationFrames == null ? 8
                    : mPendingNotificationFrames.length)) {
                int[] icon = mPendingNotificationIcon;
                mPendingNotificationIcon = null;
                mPendingNotificationFrames = null;
                if (icon == null) finishNotificationAnimation();
                else {
                    // Essential notification
                    applyMatrixFrame(icon);
                    mHandler.removeCallbacks(mNotificationIconClearRunnable);
                }
                return;
            }
            int[] frame = new int[625];
            int activeEnd = (mNotificationAnimationFrame + 1) * 45;
            for (int angle = 0; angle < activeEnd; angle += 4) {
                double radians = Math.toRadians(angle - 90);
                int x = 12 + (int) Math.round(9 * Math.cos(radians));
                int y = 12 + (int) Math.round(9 * Math.sin(radians));
                if (x >= 0 && x < 25 && y >= 0 && y < 25) frame[y * 25 + x] = 4095;
            }
            frame[12 * 25 + 12] = 4095;
            applyMatrixFrame(frame);
            mNotificationAnimationFrame++;
            mHandler.postDelayed(this, 80);
        }
    };

    private PowerManager.WakeLock mWakeLock;

    private static GlyphService sInstance;

    public static GlyphService getInstance() {
        return sInstance;
    }

    public static boolean canRender() {
        GlyphService service = sInstance;
        return service != null && service.isMatrixEnabled()
                && !service.mNotificationAnimationActive && !service.mTorchActive
                && service.mExternalFrameOverrideKey == null
                && (!service.isToyOutputActive() || service.mDisplayActive);
    }

    /** Claim display ownership for a newly-triggered built-in display session. */
    public static boolean claimDisplay() {
        GlyphService service = sInstance;
        if (service == null || !service.isMatrixEnabled()
                || service.mNotificationAnimationActive || service.mTorchActive) return false;
        service.mExternalFrameOverrideKey = null;
        suspendMusicVisualizerForOverride(service);
        service.beginDisplaySession();
        return true;
    }

    /** A toy activation takes over any effect that was already drawing. */
    public static void onToyStarted() {
        onToyStarted(-1);
    }

    public static void onToyStarted(int outgoingUid) {
        GlyphService service = sInstance;
        if (service == null) return;
        service.mExternalFrameOverrideKey = null;
        service.mDisplayActive = false;
        service.mDisplayEndPending = false;
        if (outgoingUid > 0 && outgoingUid != Process.myUid()) {
            service.mLastStoppedToyUid = outgoingUid;
            service.mLastStoppedToyUptimeMs = SystemClock.uptimeMillis();
        }
        // Release only the app's internal animation frame and retiring third-party toy frames.
        // Keep the outgoing built-in toy frame visible until the replacement submits its
        // first frame so a slow service start does not make the matrix blink off.
        service.clearFramesForToyHandoff(outgoingUid);
        if (service.mMusicVisualizerRequested) {
            service.mMusicVisualizerSuppressedByToy = true;
            service.mMusicVisualizerPausedByOverride = true;
        }
        if (service.mNotificationAnimationActive) {
            service.mHandler.removeCallbacks(service.mNotificationAnimationRunnable);
            service.mHandler.removeCallbacks(service.mNotificationIconClearRunnable);
            service.mNotificationAnimationActive = false;
            service.mPendingNotificationIcon = null;
            service.mPendingNotificationFrames = null;
        }
        service.mMusicVisualizerActive = false;
    }

    public static void onToyStopped() {
        onToyStopped(-1);
    }

    public static void onToyStopped(int stoppedUid) {
        GlyphService service = sInstance;
        if (service == null) return;
        if (stoppedUid > 0 && stoppedUid != Process.myUid()) {
            service.mLastStoppedToyUid = stoppedUid;
            service.mLastStoppedToyUptimeMs = SystemClock.uptimeMillis();
        }
        service.clearToyFrameSessions(stoppedUid);
        service.mMusicVisualizerSuppressedByToy = false;
        if (resumeMusicVisualizerAfterOverride(service)) return;
        service.mDisplayActive = false;
        service.mDisplayEndPending = false;
        if (service.mLiveNotificationFrame == null && service.mEssentialNotificationActive) {
            // The toy may have hidden an essential icon that arrived while it was running.
            service.renderEssentialIndicatorIfIdle();
        }
    }

    private boolean isToyOutputActive() {
        return mTouchManager != null && (mTouchManager.isToyRunningByButton()
                || mTouchManager.isAodToyRunning());
    }

    public boolean isCallerBoundToy(int callerUid) {
        if (mTouchManager == null) return false;
        android.content.ComponentName bound = mTouchManager.getCurrentBoundComponent();
        if (bound == null) return false;
        if (bound.getPackageName().equals(getPackageName())) {
            return callerUid == Process.myUid();
        }
        try {
            int uid = getPackageManager().getApplicationInfo(bound.getPackageName(), 0).uid;
            return uid == callerUid;
        } catch (Exception e) {
            return false;
        }
    }

    public static void renderFrame(int[] frame) {
        GlyphService service = sInstance;
        if (service != null && canRender()) {
            suspendMusicVisualizerForOverride(service);
            service.beginDisplaySession();
            service.applyMatrixFrame(frame);
        }
    }

    public static void renderMusicVisualizerFrame(int[] frame) {
        GlyphService service = sInstance;
        if (service == null || frame == null || frame.length != 625) return;
        // Check ownership under the frame lock so a visualizer frame cannot land after a
        // live notification or essential icon has claimed the display and suspended it.
        synchronized (service.mFrameSessionsLock) {
            if (!service.isMatrixEnabled() || !service.mMusicVisualizerActive
                    || service.mLiveNotificationFrame != null
                    || service.mEssentialNotificationActive) return;
            service.beginOverlayDisplay();
            service.applyMatrixFrame(frame);
        }
    }

    public static void setMusicVisualizerActive(boolean active) {
        GlyphService service = sInstance;
        if (service == null) return;
        if (active) {
            service.mMusicVisualizerRequested = true;
            if (!service.isMatrixEnabled() || service.mLiveNotificationFrame != null
                    || service.mMusicVisualizerPausedByOverride
                    || service.mMusicVisualizerSuppressedByToy
                    || service.mNotificationAnimationActive || service.mTorchActive) return;
            if (service.mEssentialNotificationActive) {
                // The visualizer cannot take the matrix while an essential icon is active.
                // If the icon was never rendered (for example, the matrix was re-enabled
                // after the notification arrived), show it instead of leaving the matrix dark.
                if (!service.mEssentialIndicatorRendered) {
                    service.renderEssentialIndicatorIfIdle();
                }
                return;
            }
            if (service.mMusicVisualizerActive) return;
            service.mMusicVisualizerActive = true;
            service.beginOverlayDisplay();
            return;
        }
        service.mMusicVisualizerRequested = false;
        service.mMusicVisualizerPausedByOverride = false;
        service.mMusicVisualizerSuppressedByToy = false;
        if (!service.mMusicVisualizerActive) return;
        service.mMusicVisualizerActive = false;
        if (service.mNotificationAnimationActive) {
            service.mHandler.post(service.mNotificationAnimationRunnable);
        } else if (service.mTorchActive) {
            service.renderTorchFrame();
        } else if (service.mEssentialNotificationActive) {
            service.renderEssentialIndicatorIfIdle();
        } else {
            service.clearDisplayFrame();
        }
    }

    private static void suspendMusicVisualizerForOverride(GlyphService service) {
        if (!service.mMusicVisualizerRequested) return;
        service.mMusicVisualizerPausedByOverride = true;
        service.mMusicVisualizerActive = false;
    }

    private static boolean resumeMusicVisualizerAfterOverride(GlyphService service) {
        if (!service.mMusicVisualizerRequested || !service.mMusicVisualizerPausedByOverride
                || service.mMusicVisualizerSuppressedByToy
                || service.mLiveNotificationFrame != null
                || service.mEssentialNotificationActive
                || service.mExternalFrameOverrideKey != null
                || !service.isMatrixEnabled()
                || service.mNotificationAnimationActive || service.mTorchActive) return false;
        service.mMusicVisualizerPausedByOverride = false;
        service.mMusicVisualizerActive = true;
        service.beginOverlayDisplay();
        return true;
    }

    public static void clearDisplayFrame() {
        GlyphService service = sInstance;
        if (service == null) return;
        if (service.mNotificationAnimationActive || service.mTorchActive) return;
        if (service.mMusicVisualizerActive && !service.mEssentialNotificationActive) return;
        if (service.isToyOutputActive()) {
            // Leave the last frame to the toy; its next update redraws after the
            // temporary display session has completed.
            service.mDisplayEndPending = false;
            service.mDisplayActive = false;
            return;
        }
        if (resumeMusicVisualizerAfterOverride(service)) return;
        if (service.mLiveNotificationFrame != null) {
            service.restoreLiveNotificationAfterDisplay();
            return;
        }
        service.mDisplayEndPending = false;
        if (service.mEssentialNotificationActive) {
            service.mDisplayActive = true;
            service.renderEssentialIndicatorIfIdle();
        } else {
            service.mDisplayActive = false;
            service.mToyFrameSeen = false;
            if (service.mTouchManager != null && service.mTouchManager.isAodToyRunning()) {
                // Let the AOD toy resume on its next frame without blanking it.
            } else if (service.isMatrixEnabled()) {
                service.turnOffMatrix();
            }
        }
    }

    public static boolean isTorchActive() {
        return sInstance != null && sInstance.mTorchActive;
    }

    public static boolean isMusicVisualizerActive() {
        return sInstance != null && sInstance.mMusicVisualizerActive;
    }

    public static boolean isVolumeVisible() {
        return sInstance != null && sInstance.mVolumeVisible;
    }

    public static boolean isFlipped() {
        return sInstance != null && sInstance.mFlipped;
    }

    public static boolean isPhoneRinging() {
        return sInstance != null && sInstance.mPhoneState != null 
                && android.telephony.TelephonyManager.EXTRA_STATE_RINGING.equals(sInstance.mPhoneState);
    }

    public float getAutoBrightnessScale() {
        // Return scale factor for backward compatibility
        if (mAutoBrightnessEnabled && mAutoBrightnessValue >= 0) {
            return mAutoBrightnessValue / 4095f;
        }
        return 1.0f;
    }

    public static void setVolumeVisible(boolean visible) {
        GlyphService service = sInstance;
        if (service != null) service.mVolumeVisible = visible;
    }

    public static void setFlipped(boolean flipped) {
        GlyphService service = sInstance;
        if (service != null) service.mFlipped = flipped;
    }

    public void setTorchActive(boolean active) {
        if (active) {
            if (!isMatrixEnabled() || mTorchActive) return;
            suspendMusicVisualizerForOverride(this);
            mTorchActive = true;
            beginDisplaySession();
            renderTorchFrame();
        } else if (mTorchActive) {
            mTorchActive = false;
            clearDisplayFrame();
        }
    }

    public int[] getLastFrame() {
        return (mLastFrame != null) ? mLastFrame.clone() : null;
    }

    public int getLastBrightness() {
        return mLastBrightness;
    }

    public long getLastFrameTime() {
        return mLastFrameTime;
    }

    public GlyphTouchButtonManager getTouchButtonManager() {
        return mTouchManager;
    }

    public boolean isSessionOpen() {
        return mSessionOpen;
    }

    private synchronized void acquireWakeLock() {
        if (mWakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlyphMatrixSettings:WakeLock");
                mWakeLock.setReferenceCounted(false);
            }
        }
        if (mWakeLock != null && !mWakeLock.isHeld()) {
            // Keep the CPU awake for the full active glyph session. The lock is
            // released by turnOffMatrix(), so a fixed lease would stop long-running
            // glyph apps even while they continue to update the display.
            mWakeLock.acquire();
        }
    }

    private synchronized void releaseWakeLock() {
        if (mWakeLock != null && mWakeLock.isHeld()) {
            try {
                mWakeLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    public boolean isMatrixActive() {
        if (!isMatrixEnabled()) return false;
        if (mSessionOpen || mAppMatrixActive) return true;
        if (mTouchManager != null && mTouchManager.isToyRunningByButton()) return true;
        return (SystemClock.uptimeMillis() - mLastFrameTime) < 1000 && mLastFrameTime > 0;
    }

    private final ContentObserver mSettingsObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange, Uri uri) {
            if (uri != null && Settings.Secure.getUriFor(Constants.GLYPH_TOYS_ENABLED).equals(uri)) {
                if (mTouchManager != null) {
                    mTouchManager.refreshActiveToys();
                }
                return;
            }
            updateSettings();
            int brightness = getMatrixBrightness();
            updateBrightness(brightness);
        }
    };

    private final BroadcastReceiver mPackageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_PACKAGE_ADDED.equals(action)
                    || Intent.ACTION_PACKAGE_REMOVED.equals(action)
                    || Intent.ACTION_PACKAGE_REPLACED.equals(action)) {
                new Thread(() -> {
                    com.nothing.thirdparty.db.GlyphToyDatabaseHelper.getInstance(context).syncInstalledToys();
                    if (mTouchManager != null) {
                        mTouchManager.refreshActiveToys();
                    }
                }).start();
            } else if (Constants.ACTION_NOTHING_TOUCH_EVENT.equals(action) || Constants.ACTION_GLYPH_TOUCH_BUTTON.equals(action)) {
                if (intent.hasExtra("event")) {
                    String ev = intent.getStringExtra("event");
                    if (mTouchManager != null) {
                        mTouchManager.handleTouchEvent(ev);
                    }
                } else {
                    int keycode = intent.getIntExtra("keycode", 313);
                    int keyaction = intent.getIntExtra("action", 0);
                    if (mTouchManager != null) {
                        mTouchManager.handleKeyEvent(keycode, keyaction);
                    }
                }
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                if (mTouchManager != null) {
                    mTouchManager.onScreenOff();
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                if (mTouchManager != null) {
                    mTouchManager.onScreenOn();
                }
            }
        }
    };

    private final Runnable mTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isButtonToyActive()) {
                return;
            }
            Log.i(TAG, "Glyph Matrix toy timeout reached.");
            if (mTouchManager != null) {
                mTouchManager.unbindCurrentToy();
                GlyphTouchButtonManager.ActiveToy aodToy = mTouchManager.getAodToy();
                if (aodToy != null && !mMusicVisualizerRequested) {
                    mTouchManager.switchToAlwaysOnToy();
                    return;
                }
            }
            if (mTorchActive) {
                mDisplayEndPending = false;
                if (mNotificationAnimationActive) finishNotificationAnimation();
                renderTorchFrame();
                return;
            }
            if (mNotificationAnimationActive) {
                mDisplayEndPending = false;
                mHandler.post(mNotificationAnimationRunnable);
                return;
            }
            if (mDisplayEndPending) {
                mDisplayActive = false;
                mDisplayEndPending = false;
            }
            if (mEssentialNotificationActive) {
                mDisplayEndPending = false;
                mDisplayActive = true;
                renderEssentialIndicatorIfIdle();
            } else if (!mDisplayActive) {
                turnOffMatrix();
            }
        }
    };

    private boolean registerSdkClient(String device) {
        connectHal();
        int callingUid = Binder.getCallingUid();
        clearStoppedToyIfEligible(callingUid);
        if (mTouchManager != null) {
            mTouchManager.notifyToyRegistered(callingUid);
        }
        if (!isButtonToyActive()) {
            clearToyTimeout();
        }
        return isDeviceCompatible(device);
    }

    private final IGlyphService.Stub mBinder = new IGlyphService.Stub() {
        @Override
        public void setFrameColors(int[] colors) throws RemoteException {
            setMatrixColors(colors);
        }

        @Override
        public void openSession() throws RemoteException {
            Log.i(TAG, "openSession()");
            connectHal();
            int callingUid = Binder.getCallingUid();
            clearStoppedToyIfEligible(callingUid);
            ensureFrameSession(sessionKeyForUid(callingUid));
            if (mTouchManager != null) {
                mTouchManager.notifyToyRegistered(callingUid);
            }
        }

        @Override
        public void closeSession() throws RemoteException {
            Log.i(TAG, "closeSession()");
            removeFrameSession(sessionKeyForUid(Binder.getCallingUid()));
        }

        @Override
        public boolean register(String device) throws RemoteException {
            Log.i(TAG, "register(" + device + ")");
            return registerSdkClient(device);
        }

        @Override
        public boolean registerSDK(String device, String version) throws RemoteException {
            Log.i(TAG, "registerSDK(" + device + ", " + version + ")");
            return registerSdkClient(device);
        }

        @Override
        public boolean registerMatrixSDK(String device) throws RemoteException {
            Log.i(TAG, "registerMatrixSDK(" + device + ")");
            return registerSdkClient(device);
        }

        @Override
        public void setMatrixColors(int[] colors) throws RemoteException {
            if (!isMatrixEnabled()) {
                return;
            }
            int callingUid = Binder.getCallingUid();
            if (isToyOutputActive() || (mTouchManager != null && mTouchManager.getCurrentBoundComponent() != null)) {
                if (!isCallerBoundToy(callingUid)) {
                    Log.d(TAG, "Rejecting matrix frame from un-bound UID " + callingUid);
                    return;
                }
            } else if (isRecentStoppedToy(callingUid)) {
                Log.d(TAG, "Rejecting trailing matrix frame from stopped toy UID " + callingUid);
                return;
            }
            if (isAllZeroFrame(colors) && !(isToyOutputActive() && isCallerBoundToy(callingUid))) {
                // GlyphMatrixManager.turnOff() submits an all-zero frame via
                // setMatrixColors() without calling closeSession() or closeAppMatrix().
                // Release both SDK and app sessions for this UID instead of leaving
                // a permanent override/wakelock.
                String appKey = "app:" + callingUid;
                cancelPendingAppZeroRelease(appKey);
                removeFrameSession(sessionKeyForUid(callingUid));
                removeFrameSession(appKey);
                return;
            }
            if (mTouchManager != null && !isAllZeroFrame(colors)) {
                mTouchManager.notifyToyFrameSubmitted(callingUid);
            }
            applyFrameForSession(sessionKeyForUid(callingUid), colors);
        }

        @Override
        public void setGlyphMatrixTimeout(boolean timeout) throws RemoteException {
            Log.i(TAG, "setGlyphMatrixTimeout(" + timeout + ")");
            if (isButtonToyActive()) {
                // Clients cannot alter or restart the user's active toy timeout.
                return;
            }
            if (timeout) {
                startToyTimeout();
            } else {
                mHandler.removeCallbacks(mTimeoutRunnable);
            }
        }

        @Override
        public void setAppMatrixColors(int[] colors) throws RemoteException {
            if (!isMatrixEnabled()) return;
            // Matches stock NtThirdParty: LIGHT_ID_APP_MATRIX (123) is the foreground
            // app/preview channel and must not be blocked by active or retiring toys.
            int callingUid = Binder.getCallingUid();
            if (mTouchManager != null && !isAllZeroFrame(colors)) {
                mTouchManager.notifyToyFrameSubmitted(callingUid);
            }
            String appKey = "app:" + callingUid;
            cancelPendingAppZeroRelease(appKey);
            applyFrameForSession(appKey, colors);
            if (isAllZeroFrame(colors)) {
                schedulePendingAppZeroRelease(appKey);
            }
        }

        @Override
        public void closeAppMatrix() throws RemoteException {
            Log.i(TAG, "closeAppMatrix()");
            String appKey = "app:" + Binder.getCallingUid();
            cancelPendingAppZeroRelease(appKey);
            removeFrameSession(appKey);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;

        mHalWriteThread = new HandlerThread("GlyphHalWriter", Process.THREAD_PRIORITY_BACKGROUND);
        mHalWriteThread.start();
        mHalWriteHandler = new Handler(mHalWriteThread.getLooper());

        // Initialize back touch button manager before connecting HAL so touch callbacks are ready immediately
        mTouchManager = new GlyphTouchButtonManager(this);
        mTouchManager.start();

        updateSettings();
        connectHal();

        // Register content observer for live setting changes
        try {
            getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE), false, mSettingsObserver);
            getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Constants.GLYPH_MATRIX_BRIGHTNESS), false, mSettingsObserver);
            getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Constants.GLYPH_MATRIX_TIMEOUT), false, mSettingsObserver);
            getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Constants.GLYPH_TOYS_ENABLED), false, mSettingsObserver);
        } catch (Exception e) {
            Log.e(TAG, "Error registering content observer: " + e.getMessage());
        }

        // Register package monitor & touch broadcast receiver
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addDataScheme("package");
        registerReceiver(mPackageReceiver, filter, Context.RECEIVER_NOT_EXPORTED);

        IntentFilter touchFilter = new IntentFilter();
        touchFilter.addAction(Constants.ACTION_NOTHING_TOUCH_EVENT);
        touchFilter.addAction(Constants.ACTION_GLYPH_TOUCH_BUTTON);
        registerReceiver(mPackageReceiver, touchFilter, Context.RECEIVER_EXPORTED);

        IntentFilter screenFilter = new IntentFilter();
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        screenFilter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(mPackageReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);

        ensureGlyphNotificationService();
    }

    private void registerHalTouchCallback() {
        synchronized (mHalLock) {
            ILightsExtension ext = mLightsExtension;
            if (ext == null) {
                return;
            }
            IBinder binder = ext.asBinder();
            if (binder == null || !binder.isBinderAlive() || binder == mRegisteredTouchHalBinder) {
                return;
            }
            try {
                if (mTouchCallback == null) {
                    mTouchCallback = new IGlyphTouchCallback.Stub() {
                        @Override
                        public void onTouchKey(int keyCode, boolean pressed) {
                            if (keyCode == Constants.KEYCODE_AW9380X) {
                                int action = pressed ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP;
                                if (mTouchManager != null) {
                                    mTouchManager.handleRawKeyEvent(keyCode, action);
                                }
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
                mRegisteredTouchHalBinder = binder;
                Log.i(TAG, "Registered HAL touch callback");
            } catch (RemoteException e) {
                Log.e(TAG, "Failed to register HAL touch callback", e);
            }
        }
    }

    private void ensureGlyphNotificationService() {
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            boolean needed = prefs.getBoolean(Constants.NOTIFICATION_ANIMATIONS_ENABLED, true)
                    || prefs.getBoolean(Constants.ESSENTIAL_NOTIFICATIONS_ENABLED, false)
                    || prefs.getBoolean(Constants.PROGRESS_ENABLED, true)
                    || Settings.Secure.getInt(getContentResolver(), Constants.TIMER_ENABLED, 1) == 1;
            if (!needed) return;
            startService(new Intent(this, GlyphNotificationService.class));
        } catch (Exception e) {
            Log.w(TAG, "Unable to start direct notification listener service", e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && Constants.ACTION_SET_GLYPH_TORCH.equals(intent.getAction())) {
            // The QS tile can be tapped while this process is restarting. Apply the
            // requested torch state here so the tap is not silently dropped.
            updateSettings();
            setTorchActive(intent.getBooleanExtra(
                    Constants.EXTRA_GLYPH_TORCH_ACTIVE, !mTorchActive));
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        connectHal();
        return mBinder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // When all external clients unbind, clear any leftover external frame sessions
        // so a client that disconnects without calling closeAppMatrix/closeSession
        // cannot leave its last frame stuck on the LED matrix.
        synchronized (mFrameSessionsLock) {
            for (Runnable pending : mPendingAppZeroReleases.values()) {
                mHandler.removeCallbacks(pending);
            }
            mPendingAppZeroReleases.clear();
            boolean removed = mFrameSessions.entrySet().removeIf(entry ->
                    entry.getKey().startsWith("sdk:") || entry.getKey().startsWith("app:"));
            if (removed) {
                if (mExternalFrameOverrideKey != null
                        && (mExternalFrameOverrideKey.startsWith("sdk:")
                                || mExternalFrameOverrideKey.startsWith("app:"))) {
                    mExternalFrameOverrideKey = null;
                }
                updateSessionFlagsLocked();
                renderFrameSessionWinnerLocked();
            }
        }
        return false;
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        synchronized (mFrameSessionsLock) {
            for (Runnable pending : mPendingAppZeroReleases.values()) {
                mHandler.removeCallbacks(pending);
            }
            mPendingAppZeroReleases.clear();
        }
        if (mTouchManager != null) {
            mTouchManager.stop();
            mTouchManager = null;
        }
        if (mTouchCallback != null && mLightsExtension != null) {
            try {
                mLightsExtension.unregisterTouchCallback(mTouchCallback);
            } catch (RemoteException ignored) {
            }
        }
        synchronized (mHalLock) {
            mRegisteredTouchHalBinder = null;
        }
        try {
            getContentResolver().unregisterContentObserver(mSettingsObserver);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(mPackageReceiver);
        } catch (Exception ignored) {
        }
        mHandler.removeCallbacks(mTimeoutRunnable);
        releaseWakeLock();
        mMusicVisualizerActive = false;
        mMusicVisualizerRequested = false;
        mMusicVisualizerPausedByOverride = false;
        turnOffMatrix();
        clearAllFrameSessions();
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
        super.onDestroy();
    }

    private static final int MAX_HAL_CONNECT_RETRIES = 5;
    private static final long INITIAL_HAL_RETRY_DELAY_MS = 200;
    private int mHalConnectRetries = 0;
    private boolean mHalRetryScheduled = false;
    private final Runnable mConnectHalRetryRunnable = () -> {
        mHalRetryScheduled = false;
        connectHal();
    };

    public void connectHal() {
        synchronized (mHalLock) {
            if (mLightsExtension != null && mLightsExtension.asBinder().isBinderAlive()) {
                mHalConnectRetries = 0;
                mHalRetryScheduled = false;
                mHandler.removeCallbacks(mConnectHalRetryRunnable);
                registerHalTouchCallback();
                return;
            }
            mLightsExtension = null;
            mRegisteredTouchHalBinder = null;

            try {
                IBinder lightsBinder = ServiceManager.getService("android.hardware.light.ILights/default");
                if (lightsBinder != null) {
                    IBinder extBinder = lightsBinder.getExtension();
                    if (extBinder != null) {
                        mLightsExtension = ILightsExtension.Stub.asInterface(extBinder);
                        selectMatrixLightId();
                        registerHalTouchCallback();
                        Log.i(TAG, "Connected to ILightsExtension via ILights extension binder");
                        mHalConnectRetries = 0;
                        mHalRetryScheduled = false;
                        mHandler.removeCallbacks(mConnectHalRetryRunnable);
                        return;
                    } else {
                        Log.w(TAG, "ILights binder has no extension");
                    }
                } else {
                    Log.w(TAG, "android.hardware.light.ILights/default service not found");
                }

                IBinder directExtBinder = ServiceManager.getService("vendor.hardware.light.ILightsExtension/default");
                if (directExtBinder != null) {
                    mLightsExtension = ILightsExtension.Stub.asInterface(directExtBinder);
                    selectMatrixLightId();
                    registerHalTouchCallback();
                    Log.i(TAG, "Connected to vendor.hardware.light.ILightsExtension/default directly");
                    mHalConnectRetries = 0;
                    mHalRetryScheduled = false;
                    mHandler.removeCallbacks(mConnectHalRetryRunnable);
                    return;
                } else {
                    Log.w(TAG, "vendor.hardware.light.ILightsExtension/default service not found");
                }
            } catch (Exception e) {
                Log.e(TAG, "Error connecting to Lights HAL: " + e.getMessage());
            }

            // Retry with exponential backoff if we haven't exceeded max retries
            if (!mHalRetryScheduled && mHalConnectRetries < MAX_HAL_CONNECT_RETRIES) {
                long delay = INITIAL_HAL_RETRY_DELAY_MS * (1L << mHalConnectRetries);
                mHalConnectRetries++;
                mHalRetryScheduled = true;
                Log.i(TAG, "Scheduling HAL reconnect attempt " + mHalConnectRetries + "/" + MAX_HAL_CONNECT_RETRIES
                        + " in " + delay + "ms");
                mHandler.postDelayed(mConnectHalRetryRunnable, delay);
            } else if (mHalConnectRetries >= MAX_HAL_CONNECT_RETRIES) {
                Log.e(TAG, "Max HAL connect retries exceeded; falling back to sysfs (may not enable matrix hardware)");
            }
        }
    }

    private void selectMatrixLightId() {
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
            mMatrixLightId = hasMatrix ? Constants.LIGHT_ID_MATRIX
                    : hasAlternate ? Constants.LIGHT_ID_MATRIX_ALT : Constants.LIGHT_ID_MATRIX;
        } catch (RemoteException e) {
            Log.w(TAG, "Unable to enumerate matrix light IDs", e);
            mMatrixLightId = Constants.LIGHT_ID_MATRIX;
        }
    }

    public boolean isMatrixEnabled() {
        return mMatrixEnabled;
    }

    public int getMatrixBrightness() {
        return mMatrixBrightness;
    }

    public void updateBrightness(int brightness) {
        if (isToyOutputActive()) return;
        if (mBrightnessFeedbackActive) {
            mRenderingBrightnessFeedback = true;
            int[] fullMatrix = new int[625];
            Arrays.fill(fullMatrix, 4095);
            applyMatrixFrame(fullMatrix);
            mRenderingBrightnessFeedback = false;
            return;
        }
        if (mLastFrame != null && mLastFrame.length > 0 && isMatrixActive()) {
            refreshFrameSessionBrightness();
        }
    }

    public void showBrightnessFeedback() {
        if (!isMatrixEnabled() || isToyOutputActive()) return;
        if (!mBrightnessFeedbackActive) {
            mBrightnessFeedbackRestoreFrame = mLastFrame == null ? null : mLastFrame.clone();
        }
        mBrightnessFeedbackActive = true;
        mHandler.removeCallbacks(mEndBrightnessFeedback);
        mRenderingBrightnessFeedback = true;
        int[] fullMatrix = new int[625];
        Arrays.fill(fullMatrix, 4095);
        applyMatrixFrame(fullMatrix);
        mRenderingBrightnessFeedback = false;
        mHandler.postDelayed(mEndBrightnessFeedback, 350);
    }

    public void updateSettings() {
        mMatrixEnabled = Settings.Global.getInt(getContentResolver(),
                Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
        mMatrixBrightness = Settings.Secure.getInt(getContentResolver(),
                Constants.GLYPH_MATRIX_BRIGHTNESS, Constants.MAX_BRIGHTNESS_4095);
        int timeoutSec = Settings.Secure.getInt(getContentResolver(), Constants.GLYPH_MATRIX_TIMEOUT, 120);
        mTimeoutDurationMs = (timeoutSec > 0) ? (timeoutSec * 1000L) : -1L;
    }

    public void clearToyTimeout() {
        mHandler.removeCallbacks(mTimeoutRunnable);
    }

    private boolean isButtonToyActive() {
        return mTouchManager != null && mTouchManager.isToyRunningByButton()
                && !mTouchManager.isAodToyRunning();
    }

    public void startToyTimeout() {
        mHandler.removeCallbacks(mTimeoutRunnable);
        updateSettings();
        if (isButtonToyActive() && mTimeoutDurationMs > 0) {
            Log.i(TAG, "Starting toy timeout: " + mTimeoutDurationMs + " ms");
            mHandler.postDelayed(mTimeoutRunnable, mTimeoutDurationMs);
        }
    }

    public void resetIdleTimeout() {
        mHandler.removeCallbacks(mTimeoutRunnable);
        if (isButtonToyActive() && mTimeoutDurationMs > 0) {
            mHandler.postDelayed(mTimeoutRunnable, mTimeoutDurationMs);
        }
    }

    public void applyMatrixFrame(int[] colors) {
        applyFrameForSession("internal", colors);
    }

    private void applyFrameForSession(String key, int[] colors) {
        if (colors == null || colors.length == 0) {
            clearFrameSession(key);
            return;
        }

        boolean externalFrame = key.startsWith("sdk:") || key.startsWith("app:");
        boolean isAppMatrix = key.startsWith("app:");
        if (externalFrame) {
            suspendMusicVisualizerForOverride(this);
            mMusicVisualizerActive = false;
            if (isAppMatrix || mExternalFrameOverrideKey == null
                    || !mExternalFrameOverrideKey.startsWith("app:")) {
                mExternalFrameOverrideKey = key;
            }
            mDisplayActive = false;
            mDisplayEndPending = false;
            mHandler.removeCallbacks(mNotificationAnimationRunnable);
            mHandler.removeCallbacks(mNotificationIconClearRunnable);
            mNotificationAnimationActive = false;
            mPendingNotificationIcon = null;
            mPendingNotificationFrames = null;
        }

        if (mBrightnessFeedbackActive && !mRenderingBrightnessFeedback) {
            mBrightnessFeedbackRestoreFrame = colors.clone();
            int[] fullMatrix = new int[625];
            Arrays.fill(fullMatrix, 4095);
            colors = fullMatrix;
        }

        if (!mBrightnessFeedbackActive) mHandler.removeCallbacks(mNotificationIconClearRunnable);
        int brightness = getEffectiveMatrixBrightness();
        // Do not connect to the HAL on the caller's thread here. The dedicated
        // writer thread connects before writing, so blocking on a HAL reconnect
        // never delays a user-initiated toggle.
        synchronized (mFrameSessionsLock) {
            if (externalFrame) {
                MatrixFrameSession internal = mFrameSessions.get("internal");
                if (internal != null) internal.frame = null;
                if (!isAppMatrix) {
                    MatrixFrameSession toyActive = mFrameSessions.get("toy:active");
                    if (toyActive != null) toyActive.frame = null;
                }
                for (MatrixFrameSession existing : mFrameSessions.values()) {
                    if (existing.key.equals(key)) continue;
                    if (isAppMatrix) {
                        if (existing.key.startsWith("app:")) existing.frame = null;
                    } else if (existing.key.startsWith("sdk:")) {
                        existing.frame = null;
                    }
                }
            }
            MatrixFrameSession session = mFrameSessions.get(key);
            if (session == null) {
                session = new MatrixFrameSession(key, mNextFrameSessionOrder++,
                        lightIdForSession(key));
                mFrameSessions.put(key, session);
            }
            session.frame = colors.clone();
            session.brightness = brightness;
            updateSessionFlagsLocked();
            renderFrameSessionWinnerLocked();
        }
    }

    private void ensureFrameSession(String key) {
        synchronized (mFrameSessionsLock) {
            if (!mFrameSessions.containsKey(key)) {
                mFrameSessions.put(key, new MatrixFrameSession(key, mNextFrameSessionOrder++,
                        lightIdForSession(key)));
            }
            updateSessionFlagsLocked();
        }
    }

    private MatrixFrameSession getFrameSessionWinnerLocked() {
        MatrixFrameSession winner = null;
        for (MatrixFrameSession session : mFrameSessions.values()) {
            if (session.frame != null && (winner == null
                    || frameSessionPriority(session) > frameSessionPriority(winner)
                    || (frameSessionPriority(session) == frameSessionPriority(winner)
                            && session.order < winner.order))) {
                winner = session;
            }
        }
        return winner;
    }

    private void removeFrameSession(String key) {
        boolean releasedOverride;
        boolean matrixIdle;
        synchronized (mFrameSessionsLock) {
            mFrameSessions.remove(key);
            releasedOverride = key.equals(mExternalFrameOverrideKey);
            if (releasedOverride) mExternalFrameOverrideKey = null;
            updateSessionFlagsLocked();
            MatrixFrameSession winner = getFrameSessionWinnerLocked();
            // Only defer blanking during an active SDK toy-to-toy handoff so a
            // replacement toy does not flash dark. Foreground app matrix closes
            // (closeAppMatrix) and normal session closes must always clear or
            // hand back immediately so the last animation frame never gets stuck.
            boolean deferBlankForToyHandoff = key.startsWith("sdk:")
                    && mTouchManager != null && mTouchManager.isToyHandoffInProgress()
                    && winner == null;
            if (!deferBlankForToyHandoff) {
                renderFrameSessionWinnerLocked();
            }
            matrixIdle = winner == null && !deferBlankForToyHandoff;
        }
        if (releasedOverride) {
            if (!resumeMusicVisualizerAfterOverride(this) && matrixIdle && mEssentialNotificationActive) {
                renderEssentialIndicatorIfIdle();
            }
        }
    }

    private void clearAllFrameSessions() {
        synchronized (mFrameSessionsLock) {
            mFrameSessions.clear();
            updateSessionFlagsLocked();
            renderFrameSessionWinnerLocked();
        }
    }

    private void clearFrameSession(String key) {
        boolean releasedOverride;
        boolean tryResumeVisualizer;
        synchronized (mFrameSessionsLock) {
            if (key.startsWith("sdk:") || key.startsWith("app:")) {
                mFrameSessions.remove(key);
            } else {
                MatrixFrameSession session = mFrameSessions.get(key);
                if (session != null) session.frame = null;
            }
            releasedOverride = key.equals(mExternalFrameOverrideKey);
            if (releasedOverride) mExternalFrameOverrideKey = null;
            updateSessionFlagsLocked();
            renderFrameSessionWinnerLocked();
            tryResumeVisualizer = releasedOverride
                    || ("internal".equals(key) && !mDisplayActive
                            && !mNotificationAnimationActive && !mTorchActive
                            && mExternalFrameOverrideKey == null);
        }
        if (tryResumeVisualizer) resumeMusicVisualizerAfterOverride(this);
    }

    private boolean hasExternalFrameSessions() {
        synchronized (mFrameSessionsLock) {
            for (Map.Entry<String, MatrixFrameSession> entry : mFrameSessions.entrySet()) {
                String key = entry.getKey();
                if ((key.startsWith("sdk:") || key.startsWith("app:"))
                        && entry.getValue().frame != null) return true;
            }
            return false;
        }
    }

    private void updateSessionFlagsLocked() {
        mSessionOpen = false;
        mAppMatrixActive = false;
        for (Map.Entry<String, MatrixFrameSession> entry : mFrameSessions.entrySet()) {
            String key = entry.getKey();
            if (key.startsWith("sdk:")) mSessionOpen = true;
            if (key.startsWith("app:") && entry.getValue().frame != null) {
                mAppMatrixActive = true;
            }
        }
    }

    private void refreshFrameSessionBrightness() {
        synchronized (mFrameSessionsLock) {
            int brightness = getEffectiveMatrixBrightness();
            for (MatrixFrameSession session : mFrameSessions.values()) {
                if (session.frame != null) session.brightness = brightness;
            }
            if (mRenderedFrameSession != null) {
                mRenderedFrameSession = null;
                renderFrameSessionWinnerLocked();
            }
        }
    }

    private void renderFrameSessionWinnerLocked() {
        MatrixFrameSession winner = getFrameSessionWinnerLocked();
        if (winner == mRenderedFrameSession && winner != null
                && Arrays.equals(winner.frame, mLastFrame)
                && winner.brightness == mLastBrightness) return;
        if (winner == null && mRenderedFrameSession == null) return;

        int lightId = winner == null ? mRenderedFrameLightId : winner.lightId;
        mRenderedFrameSession = winner;
        mRenderedFrameLightId = lightId;
        int[] colors = winner == null ? null : winner.frame.clone();
        int brightness = winner == null ? 0 : winner.brightness;
        mLastFrameTime = winner == null ? 0 : SystemClock.uptimeMillis();
        mLastFrame = colors == null ? null : colors.clone();
        mLastBrightness = brightness;
        if (winner != null) acquireWakeLock();
        mPendingHalLightId = lightId;
        mPendingHalColors = colors;
        mPendingHalBrightness = brightness;
        mHasPendingHalWrite = true;
        Handler halWriter = mHalWriteHandler;
        if (halWriter != null) {
            halWriter.removeCallbacks(mHalWriteRunnable);
            halWriter.post(mHalWriteRunnable);
        } else {
            mHasPendingHalWrite = false;
            mPendingHalColors = null;
            if (!writeMatrixFrameToHardware(lightId, colors, brightness)) {
                // Do not cache a frame that was deferred/failed so the next submission
                // is never skipped by the deduplication check above.
                mRenderedFrameSession = null;
                mLastFrame = null;
                mLastBrightness = 0;
            }
        }
    }

    private void flushPendingHalWrite() {
        final int lightId;
        final int[] colors;
        final int brightness;
        synchronized (mFrameSessionsLock) {
            if (!mHasPendingHalWrite) {
                return;
            }
            lightId = mPendingHalLightId;
            colors = mPendingHalColors;
            brightness = mPendingHalBrightness;
            mHasPendingHalWrite = false;
            mPendingHalColors = null;
        }
        if (!writeMatrixFrameToHardware(lightId, colors, brightness)) {
            synchronized (mFrameSessionsLock) {
                if (!mHasPendingHalWrite) {
                    mRenderedFrameSession = null;
                    mLastFrame = null;
                    mLastBrightness = 0;
                }
            }
        }
    }

    private int frameSessionPriority(MatrixFrameSession session) {
        // Live timer/progress frames take the matrix from the music visualizer, which is
        // suspended while a live frame is shown. Transient animations and toys still win.
        if (session.key.startsWith("app:")) return 3;
        if (LIVE_NOTIFICATION_SESSION_KEY.equals(session.key)) return 0;
        if ("internal".equals(session.key) && mEssentialIndicatorRendered) return -1;
        boolean oneShotOwnsMatrix = mDisplayActive || mNotificationAnimationActive
                || mTorchActive || mBrightnessFeedbackActive;
        if (oneShotOwnsMatrix && "internal".equals(session.key)) return 2;
        if (session.key.equals(mExternalFrameOverrideKey)) return 2;
        if (session.key.startsWith("toy:") || session.key.startsWith("sdk:")) return 1;
        return -2;
    }

    private void cancelPendingAppZeroRelease(String appKey) {
        synchronized (mFrameSessionsLock) {
            Runnable pending = mPendingAppZeroReleases.remove(appKey);
            if (pending != null) {
                mHandler.removeCallbacks(pending);
            }
        }
    }

    private void schedulePendingAppZeroRelease(String appKey) {
        Runnable releaseTask = () -> {
            boolean shouldRemove = false;
            synchronized (mFrameSessionsLock) {
                mPendingAppZeroReleases.remove(appKey);
                MatrixFrameSession session = mFrameSessions.get(appKey);
                if (session != null && isAllZeroFrame(session.frame)) {
                    shouldRemove = true;
                }
            }
            if (shouldRemove) {
                removeFrameSession(appKey);
            }
        };
        synchronized (mFrameSessionsLock) {
            Runnable previous = mPendingAppZeroReleases.put(appKey, releaseTask);
            if (previous != null) {
                mHandler.removeCallbacks(previous);
            }
        }
        mHandler.postDelayed(releaseTask, 300L);
    }

    private int lightIdForSession(String key) {
        return key.startsWith("app:") ? Constants.LIGHT_ID_APP_MATRIX : mMatrixLightId;
    }

    private void clearStoppedToyIfEligible(int callingUid) {
        if (callingUid == mLastStoppedToyUid
                && (mTouchManager == null
                        || mTouchManager.getCurrentBoundComponent() == null
                        || isCallerBoundToy(callingUid))) {
            mLastStoppedToyUid = -1;
        }
    }

    private boolean isRecentStoppedToy(int uid) {
        return uid > 0 && uid == mLastStoppedToyUid
                && (SystemClock.uptimeMillis() - mLastStoppedToyUptimeMs) < 800L;
    }

    private void clearToyFrameSessions(int stoppedUid) {
        synchronized (mFrameSessionsLock) {
            String sdkKey = stoppedUid > 0 ? "sdk:" + stoppedUid : null;
            String appKey = stoppedUid > 0 ? "app:" + stoppedUid : null;
            mFrameSessions.entrySet().removeIf(entry -> {
                String key = entry.getKey();
                return key.startsWith("toy:") || key.equals(sdkKey) || key.equals(appKey);
            });
            if (mExternalFrameOverrideKey != null
                    && (mExternalFrameOverrideKey.equals(sdkKey)
                            || mExternalFrameOverrideKey.equals(appKey))) {
                mExternalFrameOverrideKey = null;
            }
            updateSessionFlagsLocked();
            renderFrameSessionWinnerLocked();
        }
    }

    private void clearFramesForToyHandoff(int outgoingUid) {
        synchronized (mFrameSessionsLock) {
            MatrixFrameSession internal = mFrameSessions.get("internal");
            if (internal != null) internal.frame = null;
            if (outgoingUid > 0 && outgoingUid != Process.myUid()) {
                mFrameSessions.remove("sdk:" + outgoingUid);
                mFrameSessions.remove("app:" + outgoingUid);
            }
            mExternalFrameOverrideKey = null;
            updateSessionFlagsLocked();
        }
    }

    private static boolean isAllZeroFrame(int[] colors) {
        if (colors == null || colors.length == 0) return true;
        for (int c : colors) {
            if (c != 0) return false;
        }
        return true;
    }

    private static String sessionKeyForUid(int uid) {
        return uid == Process.myUid() ? "internal" : "sdk:" + uid;
    }

    private boolean writeMatrixFrameToHardware(int lightId, int[] colors, int brightness) {
        connectHal();
        boolean halSuccess = false;
        if (mLightsExtension != null) {
            try {
                if (colors == null) mLightsExtension.setLightFrame(lightId, false,
                        new int[0], 0);
                else mLightsExtension.setLightFrame(lightId, true, colors, brightness);
                halSuccess = true;
            } catch (Exception e) {
                Log.e(TAG, "setLightFrame failed: " + e.getMessage());
                synchronized (mHalLock) {
                    mLightsExtension = null;
                    mRegisteredTouchHalBinder = null;
                }
                mHalConnectRetries = 0;
                connectHal();
                if (mLightsExtension != null) {
                    try {
                        if (colors == null) mLightsExtension.setLightFrame(lightId, false, new int[0], 0);
                        else mLightsExtension.setLightFrame(lightId, true, colors, brightness);
                        halSuccess = true;
                    } catch (Exception retryEx) {
                        Log.e(TAG, "setLightFrame retry failed: " + retryEx.getMessage());
                        synchronized (mHalLock) {
                            mLightsExtension = null;
                            mRegisteredTouchHalBinder = null;
                        }
                    }
                }
            }
        }
        if (!halSuccess) {
            // If HAL connection is still being retried, re-schedule this write instead of
            // falling back to sysfs (which doesn't enable the matrix hardware via ioctl)
            if (mHalConnectRetries > 0 && mHalConnectRetries < MAX_HAL_CONNECT_RETRIES) {
                Log.d(TAG, "HAL not ready, re-scheduling frame write");
                Handler retryHandler = mHalWriteHandler != null ? mHalWriteHandler : mHandler;
                retryHandler.postDelayed(() -> writeMatrixFrameToHardware(lightId, colors, brightness), 100);
                return false;
            }
            if (colors == null) writeSysfsFallback(new int[625], 0);
            else writeSysfsFallback(colors, brightness);
        }
        if (colors == null) releaseWakeLock();
        return true;
    }

    /** Draw a built-in Glyph Matrix toy frame while that toy owns the matrix. */
    public static void renderToyFrame(android.content.ComponentName owner, int[] frame) {
        GlyphService service = sInstance;
        if (service == null || owner == null || frame == null || frame.length != 625
                || !service.isMatrixEnabled() || service.mTouchManager == null
                || !owner.equals(service.mTouchManager.getCurrentBoundComponent())
                || !service.isToyOutputActive() || service.mDisplayActive
                || service.mNotificationAnimationActive || service.mTorchActive
                || service.mMusicVisualizerActive || service.mBrightnessFeedbackActive) {
            return;
        }
        suspendMusicVisualizerForOverride(service);
        service.captureAppFrameBeforeToy();
        synchronized (service.mFrameSessionsLock) {
            // Do not stomp on an active foreground app matrix overlay (LIGHT_ID_APP_MATRIX).
            if (service.mExternalFrameOverrideKey != null
                    && service.mExternalFrameOverrideKey.startsWith("app:")) {
                MatrixFrameSession toySession = service.mFrameSessions.get("toy:active");
                if (toySession == null) {
                    toySession = new MatrixFrameSession("toy:active", service.mNextFrameSessionOrder++,
                            service.lightIdForSession("toy:active"));
                    service.mFrameSessions.put("toy:active", toySession);
                }
                toySession.frame = frame.clone();
                toySession.brightness = service.getEffectiveMatrixBrightness();
                return;
            }
            service.mExternalFrameOverrideKey = null;
            service.mFrameSessions.entrySet().removeIf(entry ->
                    entry.getKey().startsWith("sdk:"));
        }
        // Reuse one toy session for built-in toy frames. It stays visible
        // through service startup and is replaced by the new owner's first
        // frame; the owner check prevents late frames from the previous toy.
        service.applyFrameForSession("toy:active", frame);
    }

    private void captureAppFrameBeforeToy() {
        if (mToyFrameSeen) return;
        mToyFrameSeen = true;
        mHandler.removeCallbacks(mEndBrightnessFeedback);
        mBrightnessFeedbackActive = false;
        mRenderingBrightnessFeedback = false;
        mBrightnessFeedbackRestoreFrame = null;
        mEssentialIndicatorRendered = false;
    }

    private int getEffectiveMatrixBrightness() {
        if (mTorchActive) return 4096;
        int brightness;
        if (mAutoBrightnessEnabled && mAutoBrightnessValue >= 0) {
            // Auto-brightness enabled: use the computed brightness value directly
            brightness = mAutoBrightnessValue;
        } else {
            // Auto-brightness disabled: use user's manual setting
            brightness = getMatrixBrightness();
        }
        brightness = Math.max(0, Math.min(4096, brightness));
        if ((mTouchManager != null && mTouchManager.isAodToyRunning())
                || (mEssentialIndicatorRendered && !mDisplayActive)) {
            return brightness / Constants.AOD_BRIGHTNESS_DIVISOR;
        }
        return brightness;
    }

    public void setAutoBrightnessEnabled(boolean enabled) {
        mAutoBrightnessEnabled = enabled;
        if (!enabled) {
            mAutoBrightnessValue = -1;
            updateBrightness(getMatrixBrightness());
        }

        // Re-render essential notification if active to reflect brightness change
        if (mEssentialNotificationActive && mEssentialIndicatorRendered) {
            renderEssentialIndicatorIfIdle();
        }
    }

    public void setAutoBrightnessValue(int brightness) {
        mAutoBrightnessValue = Math.max(0, Math.min(4095, brightness));
        if (mAutoBrightnessEnabled) {
            updateBrightness(getMatrixBrightness());
        }

        // Re-render essential notification if active to reflect brightness change
        if (mEssentialNotificationActive && mEssentialIndicatorRendered) {
            renderEssentialIndicatorIfIdle();
        }
    }

    private void renderTorchFrame() {
        int[] frame = new int[625];
        Arrays.fill(frame, 4095);
        applyMatrixFrame(frame);
    }

    public void setEssentialNotificationActive(boolean active) {
        boolean wasActive = mEssentialNotificationActive;
        if (wasActive == active) {
            if (active) renderEssentialIndicatorIfIdle();
            return;
        }
        mEssentialNotificationActive = active;
        if (!active) mEssentialNotificationIcon = null;
        if (!active && (wasActive || mEssentialIndicatorRendered)) {
            clearEssentialIndicatorIfNeeded();
            return;
        }
        renderEssentialIndicatorIfIdle();
    }

    public void playNotificationAnimation() {
        playNotificationAnimation(null);
    }

    public void playNotificationAnimation(int[] notificationIcon) {
        playNotificationAnimation(null, notificationIcon);
    }

    public void playNotificationAnimation(int[][] animationFrames, int[] notificationIcon) {
        if (!isMatrixEnabled() || mTorchActive) return;
        suspendMusicVisualizerForOverride(this);
        mPendingNotificationIcon = notificationIcon == null ? null : notificationIcon.clone();
        mPendingNotificationFrames = animationFrames == null ? null : animationFrames.clone();
        mHandler.removeCallbacks(mNotificationIconClearRunnable);
        mHandler.removeCallbacks(mNotificationAnimationRunnable);
        beginDisplaySession();
        mNotificationAnimationActive = true;
        mNotificationAnimationFrame = 0;
        acquireWakeLock();
        mHandler.post(mNotificationAnimationRunnable);
    }

    private void beginOverlayDisplay() {
        beginDisplaySession();
    }

    private void beginDisplaySession() {
        mExternalFrameOverrideKey = null;
        mDisplayActive = true;
        mEssentialIndicatorRendered = false;
    }

    private void finishNotificationAnimation() {
        mHandler.removeCallbacks(mNotificationAnimationRunnable);
        mNotificationAnimationActive = false;
        if (resumeMusicVisualizerAfterOverride(this)) return;
        if (mMusicVisualizerActive && !mEssentialNotificationActive) return;
        mDisplayActive = mTorchActive
                || (mLiveNotificationFrame == null && mEssentialNotificationActive
                        && !isToyOutputActive());
        if (mTorchActive) return;
        if (isToyOutputActive()) {
            clearFrameSession("internal");
            return;
        }
        if (mLiveNotificationFrame != null) {
            updateLiveNotificationSession();
        } else if (mEssentialNotificationActive) {
            renderEssentialIndicatorIfIdle();
        } else {
            mToyFrameSeen = false;
            if (mTouchManager != null && mTouchManager.isAodToyRunning()) {
                // The AOD toy resumes on its next scheduled frame.
            } else if (isMatrixEnabled()) {
                turnOffMatrix();
            }
        }
    }

    public void setEssentialNotificationIcon(int[] notificationIcon) {
        mEssentialNotificationIcon = notificationIcon == null ? null : notificationIcon.clone();
        if (mEssentialNotificationActive) renderEssentialIndicatorIfIdle();
    }

    public void setEssentialNotificationState(boolean active, int[] notificationIcon) {
        boolean wasActive = mEssentialNotificationActive;
        mEssentialNotificationActive = active;
        mEssentialNotificationIcon = active && notificationIcon != null
                ? notificationIcon.clone() : null;
        if (active) {
            renderEssentialIndicatorIfIdle();
        } else if (wasActive || mEssentialIndicatorRendered) {
            clearEssentialIndicatorIfNeeded();
        }
    }

    /** Shows or clears the live timer/progress notification frame. */
    public void setLiveNotificationFrame(int[] frame) {
        boolean wasLive = mLiveNotificationFrame != null;
        boolean unchanged = Arrays.equals(mLiveNotificationFrame, frame);
        mLiveNotificationFrame = frame == null ? null : frame.clone();
        if (frame != null) {
            if (!wasLive) claimDisplayFromMusicVisualizer();
            updateLiveNotificationSession();
        } else {
            if (unchanged) return;
            clearFrameSession(LIVE_NOTIFICATION_SESSION_KEY);
            if (resumeMusicVisualizerAfterOverride(this)) return;
            if (!mNotificationAnimationActive && !mTorchActive && !mMusicVisualizerActive
                    && !isToyOutputActive() && !mDisplayActive
                    && mExternalFrameOverrideKey == null) {
                if (mEssentialNotificationActive) renderEssentialIndicatorIfIdle();
                else if (!hasExternalFrameSessions()) turnOffMatrix();
            }
        }
    }

    /**
     * Takes the matrix from the music visualizer for a live timer/progress frame or an
     * essential notification icon, the same way notification and volume animations do.
     * Transient animations keep their priority.
     */
    private void claimDisplayFromMusicVisualizer() {
        synchronized (mFrameSessionsLock) {
            boolean visualizerWasActive = mMusicVisualizerActive;
            suspendMusicVisualizerForOverride(this);
            if (!visualizerWasActive) return;
            // Drop the visualizer's last frame; otherwise its display-session priority would
            // keep it above the new frame even though no new visualizer frames are rendered.
            mDisplayActive = false;
            MatrixFrameSession internal = mFrameSessions.get("internal");
            if (internal != null) internal.frame = null;
        }
    }

    /** Reapplies the live timer/progress frame after a transient display session ends. */
    private void restoreLiveNotificationAfterDisplay() {
        mDisplayActive = false;
        clearFrameSession("internal");
        updateLiveNotificationSession();
    }

    private void updateLiveNotificationSession() {
        if (mLiveNotificationFrame == null || !isMatrixEnabled()) return;
        if (mMusicVisualizerActive) claimDisplayFromMusicVisualizer();
        applyFrameForSession(LIVE_NOTIFICATION_SESSION_KEY, mLiveNotificationFrame.clone());
    }

    private void clearEssentialIndicatorIfNeeded() {
        mEssentialIndicatorRendered = false;
        mDisplayActive = false;
        mToyFrameSeen = false;
        if (!mNotificationAnimationActive && !mTorchActive && !isToyOutputActive()) {
            clearFrameSession("internal");
            if (!mSessionOpen && !hasExternalFrameSessions()) {
                turnOffMatrix();
            }
        }
    }

    private void renderEssentialIndicatorIfIdle() {
        if (!mEssentialNotificationActive || !isMatrixEnabled()
                || mNotificationAnimationActive || mTorchActive || isToyOutputActive()) {
            return;
        }
        // Essential notifications now take the matrix from the music visualizer, like
        // notification and volume indicators do.
        claimDisplayFromMusicVisualizer();
        beginDisplaySession();
        int[] glyph = new int[625];
        if (mEssentialNotificationIcon != null && mEssentialNotificationIcon.length == 625) {
            System.arraycopy(mEssentialNotificationIcon, 0, glyph, 0, 625);
        } else {
            // A compact exclamation mark centered in the 25x25 Matrix.
            for (int y = 7; y <= 15; y++) glyph[y * 25 + 12] = 4095;
            for (int x = 11; x <= 13; x++) glyph[18 * 25 + x] = 4095;
        }
        mEssentialIndicatorRendered = true;
        applyMatrixFrame(glyph);
    }

    public void turnOffMatrix() {
        if (isToyOutputActive() || (mMusicVisualizerActive && isMatrixEnabled())) return;
        mDisplayActive = false;
        mDisplayEndPending = false;
        mNotificationAnimationActive = false;
        mTorchActive = false;
        mExternalFrameOverrideKey = null;
        mHandler.removeCallbacks(mEndBrightnessFeedback);
        mBrightnessFeedbackActive = false;
        mRenderingBrightnessFeedback = false;
        mBrightnessFeedbackRestoreFrame = null;
        mHandler.removeCallbacks(mNotificationIconClearRunnable);
        mHandler.removeCallbacks(mNotificationAnimationRunnable);
        if (resumeMusicVisualizerAfterOverride(this)) return;
        mMusicVisualizerActive = false;
        mToyFrameSeen = false;
        boolean restoreEssential = mEssentialNotificationActive && isMatrixEnabled()
                && !hasExternalFrameSessions() && (mTouchManager == null || (!mTouchManager.isToyRunningByButton()
                        && !mTouchManager.isAodToyRunning()));
        mEssentialIndicatorRendered = false;
        mTorchActive = false;
        mLastFrameTime = 0;
        mLastFrame = null;
        mLastBrightness = 0;
        if (mTouchManager != null) {
            mTouchManager.setToyRunningByButton(false);
        }
        releaseWakeLock();
        mHandler.removeCallbacks(mTimeoutRunnable);
        mHandler.removeCallbacks(mNotificationIconClearRunnable);
        mHandler.removeCallbacks(mNotificationAnimationRunnable);
        mFallbackInitialized = false;
        if (!isMatrixEnabled()) {
            clearAllFrameSessions();
        } else {
            clearFrameSession("internal");
        }
        if (restoreEssential) {
            renderEssentialIndicatorIfIdle();
        }
    }

    public void showToyTransitionAnimation(GlyphTouchButtonManager.ActiveToy toy) {
        // Intentionally no-op: prevents animation thread from fighting with
        // newly bound toy service frame streams, eliminating flicker and frame tearing.
    }

    /** Starts the core GlyphService and all Glyph experience sub-services. */
    public static void startAllServices(Context context) {
        Class<?>[] services = {
                GlyphService.class,
                GlyphMusicVisualizerService.class,
                GlyphChargingService.class,
                GlyphPowerShareService.class,
                GlyphCallService.class,
                GlyphVolumeService.class,
                GlyphFlipService.class,
                GlyphAutoBrightnessService.class,
                GlyphRecordingLedService.class
        };
        for (Class<?> serviceClass : services) {
            try {
                if (context.startService(new Intent(context, serviceClass)) == null) {
                    Log.w(TAG, "startService returned null for " + serviceClass.getSimpleName());
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to start " + serviceClass.getSimpleName() + ": " + e.getMessage());
            }
        }
    }

    private void writeSysfsFallback(int[] colors, int brightness) {
        try {
            if (!mFallbackInitialized) {
                writeSysfsDirect(Constants.SYSFS_POWER, "1");
                writeSysfsDirect(Constants.SYSFS_LIGHT_ID_INFO, Constants.LIGHT_ID_MATRIX + " 1\n");
                mFallbackInitialized = true;
            }

            int[] physical = (colors.length == Constants.CELLS) ? mapGridToPhysical(colors) : colors;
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

    public static int[] mapGridToPhysical(int[] grid625) {
        return GlyphMatrixUtils.gridToPhysical(grid625);
    }

    private void writeSysfsDirect(String path, String value) {
        try (FileOutputStream fos = new FileOutputStream(path);
             OutputStreamWriter writer = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
            writer.write(value);
            writer.flush();
        } catch (Exception e) {
            Log.e(TAG, "Failed writing " + path + ": " + e.getMessage());
        }
    }

    private boolean isDeviceCompatible(String device) {
        if (device == null || device.trim().isEmpty()) {
            return false;
        }
        return true;
    }
}
