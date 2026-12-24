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
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;
import android.provider.Settings;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.db.GlyphToyDatabaseHelper;
import com.nothing.thirdparty.hardware.GlyphMatrixHardware;
import com.nothing.thirdparty.manager.GlyphDisplayArbitrator;
import com.nothing.thirdparty.manager.GlyphNotificationAnimator;
import com.nothing.thirdparty.manager.GlyphTouchButtonManager;
import com.nothing.thirdparty.services.GlyphAutoBrightnessService;
import com.nothing.thirdparty.services.GlyphCallService;
import com.nothing.thirdparty.services.GlyphChargingService;
import com.nothing.thirdparty.services.GlyphFlipService;
import com.nothing.thirdparty.services.GlyphMusicVisualizerService;
import com.nothing.thirdparty.services.GlyphNotificationService;
import com.nothing.thirdparty.services.GlyphPowerShareService;
import com.nothing.thirdparty.services.GlyphRecordingLedService;
import com.nothing.thirdparty.services.GlyphVolumeService;

/**
 * Core Glyph Matrix service: hosts the external {@link IGlyphService} AIDL binder,
 * tracks global settings and system broadcasts, and coordinates {@link GlyphMatrixHardware},
 * {@link GlyphDisplayArbitrator}, {@link GlyphTouchButtonManager}, and
 * {@link GlyphNotificationAnimator}.
 */
public class GlyphService extends Service {

    private static final String TAG = "GlyphService";
    private static final ComponentName NTCAM_GLYPH_MIRROR_COMPONENT =
            new ComponentName("com.nothing.camera",
                    "com.nothing.camera.toy.GlyphMatrixCameraService");

    /**
     * Built-in Glyph Matrix animations ordered by descending priority.
     * Resumable animations remain registered when preempted by a higher-priority
     * animation and automatically resume once the higher-priority animation ends.
     * One-shot animations are canceled when preempted and rejected if a higher-priority
     * animation is currently playing.
     */
    public enum AnimationType {
        TORCH(100, true),
        CALL(90, true),
        NOTIFICATION(80, false),
        FLIP(70, false),
        VOLUME(60, false),
        CHARGING(50, false),
        POWER_SHARE(40, true),
        MUSIC_VISUALIZER(10, true);

        public final int priority;
        public final boolean resumable;

        AnimationType(int priority, boolean resumable) {
            this.priority = priority;
            this.resumable = resumable;
        }
    }

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private GlyphMatrixHardware mHardware;
    private GlyphDisplayArbitrator mArbitrator;
    private GlyphNotificationAnimator mNotificationAnimator;
    private GlyphTouchButtonManager mTouchManager;

    private volatile boolean mMatrixEnabled = true;
    private volatile int mMatrixBrightness = Constants.MAX_BRIGHTNESS_4095;
    private long mTimeoutDurationMs = Constants.TOY_TIMEOUT_DEFAULT_MS;
    private volatile int mAutoBrightnessValue = -1;
    private volatile boolean mAutoBrightnessEnabled = false;
    private volatile boolean mFlipped = false;
    private volatile boolean mBoundToyTimeoutSuppressed = false;
    private volatile boolean mExternalMirrorActive = false;

    private static GlyphService sInstance;

    public static GlyphService getInstance() {
        return sInstance;
    }

    /** Common entry point for starting a built-in animation on the Glyph Matrix. */
    public static boolean requestAnimation(AnimationType type) {
        return requestAnimation(type, null);
    }

    /**
     * Common entry point for starting a built-in animation on the Glyph Matrix with an
     * optional callback invoked when this animation is preempted by a higher-priority source.
     */
    public static boolean requestAnimation(AnimationType type, Runnable onPreempted) {
        GlyphService service = sInstance;
        if (service == null || service.mArbitrator == null || type == null) return false;
        return service.mArbitrator.requestAnimation(type, onPreempted);
    }

    /** Renders a frame for {@code type} only if it currently holds matrix ownership. */
    public static boolean renderAnimationFrame(AnimationType type, int[] frame) {
        GlyphService service = sInstance;
        if (service == null || service.mArbitrator == null) return false;
        return service.mArbitrator.renderAnimationFrame(type, frame);
    }

    /** Releases matrix ownership for {@code type} and restores the next highest-priority source. */
    public static void releaseAnimation(AnimationType type) {
        GlyphService service = sInstance;
        if (service == null || service.mArbitrator == null) return;
        service.mArbitrator.releaseAnimation(type);
    }

    /** Returns {@code true} if {@code type} currently owns the matrix and may render. */
    public static boolean canRenderAnimation(AnimationType type) {
        GlyphService service = sInstance;
        if (service == null || service.mArbitrator == null) return false;
        return service.mArbitrator.canRenderAnimation(type);
    }

    /** Returns {@code true} if {@code type} is currently active or queued to resume. */
    public static boolean isAnimationActive(AnimationType type) {
        GlyphService service = sInstance;
        if (service == null || service.mArbitrator == null) return false;
        return service.mArbitrator.isAnimationActive(type);
    }

    /** A toy activation takes over lower-priority effects that were already drawing. */
    public static void onToyStarted(int outgoingUid, boolean isAod) {
        GlyphService service = sInstance;
        if (service == null || service.mArbitrator == null) return;
        service.mBoundToyTimeoutSuppressed = false;
        service.mArbitrator.onToyStarted(outgoingUid, isAod);
    }

    public static void onToyStopped() {
        onToyStopped(-1);
    }

    public static void onToyStopped(int stoppedUid) {
        GlyphService service = sInstance;
        if (service == null || service.mArbitrator == null) return;
        service.mBoundToyTimeoutSuppressed = false;
        service.mArbitrator.onToyStopped(stoppedUid);
    }

    /** Draw a built-in Glyph Matrix toy frame while that toy owns the matrix. */
    public static boolean renderToyFrame(ComponentName owner, int[] frame) {
        GlyphService service = sInstance;
        if (service == null || service.mArbitrator == null) return false;
        return service.mArbitrator.renderToyFrame(owner, frame);
    }

    public static boolean isTorchActive() {
        return isAnimationActive(AnimationType.TORCH);
    }

    public static boolean isMusicVisualizerActive() {
        GlyphService service = sInstance;
        return service != null && service.mArbitrator != null
                && service.mArbitrator.getActiveAnimation() == AnimationType.MUSIC_VISUALIZER;
    }

    public static boolean isVolumeVisible() {
        return isAnimationActive(AnimationType.VOLUME);
    }

    public static boolean isFlipped() {
        return sInstance != null && sInstance.mFlipped;
    }

    public static boolean isPhoneRinging() {
        return isAnimationActive(AnimationType.CALL);
    }

    public static void setFlipped(boolean flipped) {
        GlyphService service = sInstance;
        if (service != null) service.mFlipped = flipped;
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

    public float getAutoBrightnessScale() {
        if (mAutoBrightnessEnabled && mAutoBrightnessValue >= 0) {
            return mAutoBrightnessValue / 4095f;
        }
        return 1.0f;
    }

    public void setTorchActive(boolean active) {
        if (active) {
            if (!requestAnimation(AnimationType.TORCH, null)) return;
            renderAnimationFrame(AnimationType.TORCH, GlyphDisplayArbitrator.FULL_WHITE_FRAME);
        } else if (isAnimationActive(AnimationType.TORCH)) {
            releaseAnimation(AnimationType.TORCH);
        }
    }

    public GlyphTouchButtonManager getTouchButtonManager() {
        return mTouchManager;
    }

    public boolean isMatrixEnabled() {
        return mMatrixEnabled;
    }

    public int getMatrixBrightness() {
        return mMatrixBrightness;
    }

    public boolean isMatrixActive() {
        if (!isMatrixEnabled()) return false;
        if (mTouchManager != null && mTouchManager.isToyRunningByButton()) return true;
        return mArbitrator != null && mArbitrator.isMatrixActive();
    }

    public boolean isCallerBoundToy(int callerUid) {
        return mTouchManager != null && mTouchManager.getCurrentBoundComponent() != null
                && mTouchManager.getCurrentBoundUid() == callerUid;
    }

    public boolean isExternalMirrorActive() {
        return mExternalMirrorActive;
    }

    private boolean isCameraToyBound() {
        return mTouchManager != null
                && NTCAM_GLYPH_MIRROR_COMPONENT.equals(mTouchManager.getCurrentBoundComponent());
    }

    public void connectHal() {
        if (mHardware != null) mHardware.connectHal();
    }

    public void showBrightnessFeedback() {
        if (mArbitrator != null) mArbitrator.showBrightnessFeedback();
    }

    public void updateSettings() {
        mMatrixEnabled = Settings.Global.getInt(getContentResolver(),
                Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
        mMatrixBrightness = Settings.Secure.getInt(getContentResolver(),
                Constants.GLYPH_MATRIX_BRIGHTNESS, Constants.MAX_BRIGHTNESS_4095);
        int timeoutSec = Settings.Secure.getInt(getContentResolver(),
                Constants.GLYPH_MATRIX_TIMEOUT, 120);
        mTimeoutDurationMs = (timeoutSec > 0) ? (timeoutSec * 1000L) : -1L;
    }

    public void clearToyTimeout() {
        mHandler.removeCallbacks(mTimeoutRunnable);
    }

    public void startToyTimeout() {
        mHandler.removeCallbacks(mTimeoutRunnable);
        if (mBoundToyTimeoutSuppressed) {
            return;
        }
        updateSettings();
        if (isButtonToyActive() && mTimeoutDurationMs > 0) {
            Log.i(TAG, "Starting toy timeout: " + mTimeoutDurationMs + " ms");
            mHandler.postDelayed(mTimeoutRunnable, mTimeoutDurationMs);
        }
    }

    public void applyMatrixFrame(int[] colors) {
        if (mArbitrator != null) mArbitrator.applyFrameForSession("internal", colors);
    }

    public void setAutoBrightnessEnabled(boolean enabled) {
        mAutoBrightnessEnabled = enabled;
        if (!enabled) {
            mAutoBrightnessValue = -1;
            if (mArbitrator != null) mArbitrator.updateBrightness();
        }
        if (mArbitrator != null) mArbitrator.reRenderEssentialIfActive();
    }

    public void setAutoBrightnessValue(int brightness) {
        mAutoBrightnessValue = Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_4095, brightness));
        if (mAutoBrightnessEnabled && mArbitrator != null) {
            mArbitrator.updateBrightness();
        }
        if (mArbitrator != null) mArbitrator.reRenderEssentialIfActive();
    }

    public void setEssentialNotificationActive(boolean active) {
        if (mArbitrator != null) mArbitrator.setEssentialNotificationActive(active);
    }

    public boolean isEssentialNotificationActive() {
        return mArbitrator != null && mArbitrator.isEssentialNotificationActive();
    }

    public boolean isAlwaysOnToyBlocked() {
        return mArbitrator != null && mArbitrator.isAlwaysOnToyBlocked();
    }

    public void playNotificationAnimation(int[][] animationFrames, int[] frameDelaysUs, int[] notificationIcon) {
        if (mNotificationAnimator != null) {
            mNotificationAnimator.play(animationFrames, frameDelaysUs, notificationIcon);
        }
    }

    public void setEssentialNotificationState(boolean active, int[] notificationIcon) {
        if (mArbitrator != null) mArbitrator.setEssentialNotificationState(active, notificationIcon);
    }

    public void setLiveNotificationFrame(int[] frame) {
        if (mArbitrator != null) mArbitrator.setLiveNotificationFrame(frame);
    }

    public void turnOffMatrix() {
        mBoundToyTimeoutSuppressed = false;
        if (!isMatrixEnabled() && mTouchManager != null) {
            mTouchManager.clearPendingAodResume();
        }
        if (mArbitrator != null) mArbitrator.turnOffMatrix();
    }

    private boolean isToyOutputActive() {
        return mTouchManager != null && (mTouchManager.isToyRunningByButton()
                || mTouchManager.isAodToyRunning());
    }

    private boolean isButtonToyActive() {
        return mTouchManager != null && mTouchManager.isToyRunningByButton()
                && !mTouchManager.isAodToyRunning();
    }

    private int computeEffectiveBrightness(boolean torchActive, boolean essentialIdle,
            boolean noActiveAnimation) {
        if (torchActive) return 4096;
        int brightness = (mAutoBrightnessEnabled && mAutoBrightnessValue >= 0)
                ? mAutoBrightnessValue
                : getMatrixBrightness();
        brightness = Math.max(0, Math.min(4096, brightness));
        if ((mTouchManager != null && mTouchManager.isAodToyRunning() && noActiveAnimation)
                || essentialIdle) {
            return brightness / Constants.AOD_BRIGHTNESS_DIVISOR;
        }
        return brightness;
    }

    private final GlyphDisplayArbitrator.Host mArbitratorHost = new GlyphDisplayArbitrator.Host() {
        @Override
        public boolean isMatrixEnabled() {
            return GlyphService.this.isMatrixEnabled();
        }

        @Override
        public boolean isToyOutputActive() {
            return GlyphService.this.isToyOutputActive();
        }

        @Override
        public boolean isButtonToyActive() {
            return GlyphService.this.isButtonToyActive();
        }

        @Override
        public boolean isAodToyRunning() {
            return mTouchManager != null && mTouchManager.isAodToyRunning();
        }

        @Override
        public boolean shouldResumeAodToy() {
            return mTouchManager != null && mTouchManager.hasPendingAodResume();
        }

        @Override
        public boolean isToyHandoffInProgress() {
            return mTouchManager != null && mTouchManager.isToyHandoffInProgress();
        }

        @Override
        public boolean isCallerBoundToy(int callerUid) {
            return GlyphService.this.isCallerBoundToy(callerUid);
        }

        @Override
        public boolean isBoundComponent(ComponentName component) {
            return mTouchManager != null && component.equals(mTouchManager.getCurrentBoundComponent());
        }

        @Override
        public boolean hasBoundComponent() {
            return mTouchManager != null && mTouchManager.getCurrentBoundComponent() != null;
        }

        @Override
        public int getEffectiveMatrixBrightness(boolean torchActive, boolean essentialIdle,
                boolean noActiveAnimation) {
            return computeEffectiveBrightness(torchActive, essentialIdle, noActiveAnimation);
        }

        @Override
        public void onClearToyRunningByButton() {
            if (mTouchManager != null) {
                mTouchManager.setToyRunningByButton(false);
            }
        }

        @Override
        public void onCancelNotificationAnimation() {
            if (mNotificationAnimator != null) {
                mNotificationAnimator.cancel();
            }
        }

        @Override
        public void onClearToyTimeout() {
            clearToyTimeout();
        }

        @Override
        public void onSuspendAodToy() {
            if (mTouchManager != null) {
                mTouchManager.suspendAodToy();
            }
        }

        @Override
        public boolean onResumeAodToy() {
            return mTouchManager != null && mTouchManager.resumeAlwaysOnToyIfPending();
        }
    };

    private final ContentObserver mSettingsObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange, Uri uri) {
            if (uri != null && Settings.Secure.getUriFor(Constants.GLYPH_TOYS_ENABLED).equals(uri)) {
                if (mTouchManager != null) {
                    mTouchManager.refreshActiveToys();
                }
                return;
            }
            if (uri != null && Settings.Secure.getUriFor(Constants.TOY_AOD_COMPONENT).equals(uri)) {
                if (mTouchManager != null) {
                    mTouchManager.onAlwaysOnToyChanged();
                }
                return;
            }
            updateSettings();
            if (!mMatrixEnabled && mTouchManager != null) {
                mTouchManager.clearPendingAodResume();
            }
            if (mArbitrator != null) mArbitrator.updateBrightness();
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
                    GlyphToyDatabaseHelper.getInstance(context).syncInstalledToys();
                    if (mTouchManager != null) {
                        mTouchManager.refreshActiveToys();
                    }
                }).start();
            } else if (Constants.ACTION_NOTHING_TOUCH_EVENT.equals(action)
                    || Constants.ACTION_GLYPH_TOUCH_BUTTON.equals(action)) {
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
                if (aodToy != null) {
                    if (isAlwaysOnToyBlocked()) {
                        mTouchManager.markAodResumePending();
                    } else {
                        mTouchManager.switchToAlwaysOnToy();
                        return;
                    }
                }
            }
            if (mArbitrator != null) {
                mArbitrator.onToyTimeoutFinished();
            }
        }
    };

    private boolean registerSdkClient(String device) {
        connectHal();
        int callingUid = Binder.getCallingUid();
        if (mArbitrator != null) mArbitrator.clearStoppedToyIfEligible(callingUid);
        if (mTouchManager != null) {
            mTouchManager.notifyToyRegistered(callingUid);
        }
        if (!isButtonToyActive()) {
            clearToyTimeout();
        }
        return device != null && !device.trim().isEmpty();
    }

    private static String sessionKeyForUid(int uid) {
        return uid == Process.myUid() ? "internal" : "sdk:" + uid;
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
            if (mArbitrator != null) {
                mArbitrator.clearStoppedToyIfEligible(callingUid);
                if (!mArbitrator.isStoppedToy(callingUid)) {
                    mArbitrator.ensureFrameSession(sessionKeyForUid(callingUid));
                }
            }
            if (mTouchManager != null) {
                mTouchManager.notifyToyRegistered(callingUid);
            }
        }

        @Override
        public void closeSession() throws RemoteException {
            Log.i(TAG, "closeSession()");
            if (mArbitrator != null) {
                mArbitrator.removeFrameSession(sessionKeyForUid(Binder.getCallingUid()));
            }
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
            if (!isMatrixEnabled() || mArbitrator == null) return;
            int callingUid = Binder.getCallingUid();
            if (isToyOutputActive()
                    || (mTouchManager != null && mTouchManager.getCurrentBoundComponent() != null)) {
                if (!isCallerBoundToy(callingUid)) {
                    Log.d(TAG, "Rejecting matrix frame from un-bound UID " + callingUid);
                    return;
                }
                mArbitrator.clearStoppedToyIfEligible(callingUid);
            } else if (mArbitrator.isStoppedToy(callingUid)) {
                Log.d(TAG, "Rejecting matrix frame from stopped toy UID " + callingUid);
                return;
            }
            boolean allZero = GlyphDisplayArbitrator.isAllZeroFrame(colors);
            if (allZero && !(isToyOutputActive() && isCallerBoundToy(callingUid))) {
                String appKey = "app:" + callingUid;
                mArbitrator.cancelPendingAppZeroRelease(appKey);
                mArbitrator.removeFrameSession(sessionKeyForUid(callingUid));
                mArbitrator.removeFrameSession(appKey);
                return;
            }
            if (mTouchManager != null && !allZero) {
                mTouchManager.notifyToyFrameSubmitted(callingUid);
            }
            mArbitrator.applyFrameForSession(sessionKeyForUid(callingUid), colors);
        }

        @Override
        public void setGlyphMatrixTimeout(boolean timeout) throws RemoteException {
            Log.i(TAG, "setGlyphMatrixTimeout(" + timeout + ")");
            int callingUid = Binder.getCallingUid();
            if (isButtonToyActive()) {
                if (!isCallerBoundToy(callingUid)) return;
                mBoundToyTimeoutSuppressed = !timeout;
            }
            if (timeout) {
                startToyTimeout();
            } else {
                clearToyTimeout();
            }
        }

        @Override
        public void setAppMatrixColors(int[] colors) throws RemoteException {
            if (!isMatrixEnabled() || mArbitrator == null) return;
            int callingUid = Binder.getCallingUid();
            if (mArbitrator.isRecentStoppedToy(callingUid) && !isCallerBoundToy(callingUid)) {
                Log.d(TAG, "Rejecting trailing app matrix frame from stopped toy UID " + callingUid);
                return;
            }
            boolean allZero = GlyphDisplayArbitrator.isAllZeroFrame(colors);
            if (mTouchManager != null && !allZero) {
                mTouchManager.notifyToyFrameSubmitted(callingUid);
            }
            String appKey = "app:" + callingUid;
            mArbitrator.cancelPendingAppZeroRelease(appKey);
            mArbitrator.applyFrameForSession(appKey, colors);
            if (allZero) {
                mArbitrator.schedulePendingAppZeroRelease(appKey);
            }
        }

        @Override
        public void closeAppMatrix() throws RemoteException {
            Log.i(TAG, "closeAppMatrix()");
            if (mArbitrator == null) return;
            String appKey = "app:" + Binder.getCallingUid();
            mArbitrator.cancelPendingAppZeroRelease(appKey);
            mArbitrator.removeFrameSession(appKey);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;

        mHardware = new GlyphMatrixHardware(this, mHandler,
                (keyCode, action) -> {
                    if (mTouchManager != null) {
                        mTouchManager.handleRawKeyEvent(keyCode, action);
                    }
                },
                (state, param) -> {
                    if (state != 0) {
                        if ((mHardware == null || !mHardware.isWritingHalFrame())
                                && mArbitrator != null && !mArbitrator.hasRenderedFrame()
                                && !isToyOutputActive() && !isCameraToyBound()) {
                            mExternalMirrorActive = true;
                        }
                    } else {
                        mExternalMirrorActive = false;
                        if (mArbitrator != null && mArbitrator.hasRenderedFrame()) {
                            mArbitrator.reRenderCurrentWinner();
                        }
                    }
                });
        mHardware.start();

        mArbitrator = new GlyphDisplayArbitrator(mHandler, mHardware, mArbitratorHost);
        mNotificationAnimator = new GlyphNotificationAnimator(mHandler, mHardware::acquireWakeLock);

        // Initialize back touch button manager before connecting HAL so touch callbacks are ready immediately.
        mTouchManager = new GlyphTouchButtonManager(this);
        mTouchManager.start();

        updateSettings();
        mHardware.connectHal();

        try {
            getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE), false, mSettingsObserver);
            getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Constants.GLYPH_MATRIX_BRIGHTNESS), false, mSettingsObserver);
            getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Constants.GLYPH_MATRIX_TIMEOUT), false, mSettingsObserver);
            getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Constants.GLYPH_TOYS_ENABLED), false, mSettingsObserver);
            getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Constants.TOY_AOD_COMPONENT), false, mSettingsObserver);
        } catch (Exception e) {
            Log.e(TAG, "Error registering content observer: " + e.getMessage());
        }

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
        registerReceiver(mPackageReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);

        ensureGlyphNotificationService();
        mHandler.post(() -> {
            if (mTouchManager != null) {
                mTouchManager.startAlwaysOnToyIfConfigured();
            }
        });
    }

    private void ensureGlyphNotificationService() {
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            int timerDefault = getResources().getBoolean(R.bool.default_glyph_timer_enabled) ? 1 : 0;
            boolean needed = prefs.getBoolean(Constants.NOTIFICATION_ANIMATIONS_ENABLED, true)
                    || prefs.getBoolean(Constants.ESSENTIAL_NOTIFICATIONS_ENABLED, false)
                    || prefs.getBoolean(Constants.PROGRESS_ENABLED, true)
                    || Settings.Secure.getInt(getContentResolver(), Constants.TIMER_ENABLED, timerDefault) == 1;
            if (!needed) return;
            startService(new Intent(this, GlyphNotificationService.class));
        } catch (Exception e) {
            Log.w(TAG, "Unable to start direct notification listener service", e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && Constants.ACTION_SET_GLYPH_TORCH.equals(intent.getAction())) {
            updateSettings();
            boolean currentlyActive = mArbitrator != null && mArbitrator.isTorchActive();
            setTorchActive(intent.getBooleanExtra(
                    Constants.EXTRA_GLYPH_TORCH_ACTIVE, !currentlyActive));
        } else if (intent != null
                && Constants.ACTION_SYNC_ALWAYS_ON_TOY.equals(intent.getAction())) {
            updateSettings();
            if (mTouchManager != null) {
                mTouchManager.refreshActiveToys();
                mTouchManager.startAlwaysOnToyIfConfigured();
            }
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
        if (mArbitrator != null) {
            mArbitrator.clearExternalSessionsOnUnbind();
        }
        return false;
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        if (mNotificationAnimator != null) {
            mNotificationAnimator.cancel();
        }
        if (mArbitrator != null) {
            mArbitrator.clearOnDestroy();
        }
        if (mTouchManager != null) {
            mTouchManager.stop();
            mTouchManager = null;
        }
        try {
            getContentResolver().unregisterContentObserver(mSettingsObserver);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(mPackageReceiver);
        } catch (Exception ignored) {
        }
        clearToyTimeout();
        if (mArbitrator != null) {
            mArbitrator.turnOffMatrix();
            mArbitrator.clearAllFrameSessions();
        }
        if (mHardware != null) {
            mHardware.stop();
            mHardware = null;
        }
        super.onDestroy();
    }
}
