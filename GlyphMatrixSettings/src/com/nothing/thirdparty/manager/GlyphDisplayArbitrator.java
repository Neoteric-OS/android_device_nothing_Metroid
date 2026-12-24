/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.manager;

import android.content.ComponentName;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import com.nothing.thirdparty.GlyphService.AnimationType;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.hardware.GlyphMatrixHardware;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Single-lock priority arbitrator and frame-session queue for the Glyph Matrix.
 * Coordinates built-in animations ({@link AnimationType}), Glyph toys, foreground
 * app/SDK sessions, live timer/progress frames, essential indicators, and
 * brightness feedback, pushing the winning frame to {@link GlyphMatrixHardware}.
 */
public final class GlyphDisplayArbitrator {
    private static final String LIVE_NOTIFICATION_SESSION_KEY = "live:notification";
    public static final int[] FULL_WHITE_FRAME = new int[Constants.CELLS];
    static {
        Arrays.fill(FULL_WHITE_FRAME, Constants.MAX_BRIGHTNESS_4095);
    }

    public interface Host {
        boolean isMatrixEnabled();
        boolean isToyOutputActive();
        boolean isButtonToyActive();
        boolean isAodToyRunning();
        boolean shouldResumeAodToy();
        boolean isToyHandoffInProgress();
        boolean isCallerBoundToy(int callerUid);
        boolean isBoundComponent(ComponentName component);
        boolean hasBoundComponent();
        int getEffectiveMatrixBrightness(boolean torchActive, boolean essentialIdle,
                boolean noActiveAnimation);
        void onClearToyRunningByButton();
        void onCancelNotificationAnimation();
        void onClearToyTimeout();
        void onSuspendAodToy();
        boolean onResumeAodToy();
    }

    private enum NextDisplayAction {
        NONE,
        RENDER_TORCH,
        RESTORE_LIVE_NOTIFICATION,
        RENDER_ESSENTIAL_INDICATOR,
        RESUME_AOD_TOY,
        TURN_OFF_MATRIX
    }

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

    private final Handler mMainHandler;
    private final GlyphMatrixHardware mHardware;
    private final Host mHost;

    private final Object mLock = new Object();
    private final Map<AnimationType, Runnable> mActiveAnimations = new EnumMap<>(AnimationType.class);
    private volatile AnimationType mActiveAnimation = null;
    private final Map<String, MatrixFrameSession> mFrameSessions = new HashMap<>();
    private final Map<String, Runnable> mPendingAppZeroReleases = new HashMap<>();
    private long mNextFrameSessionOrder;
    private MatrixFrameSession mRenderedFrameSession;
    private int mRenderedFrameLightId = Constants.LIGHT_ID_MATRIX;

    private volatile boolean mSessionOpen = false;
    private volatile boolean mAppMatrixActive = false;
    private volatile boolean mDisplayActive = false;
    private volatile boolean mMusicVisualizerRequested = false;
    private volatile boolean mMusicVisualizerSuppressedByToy = false;
    private volatile String mExternalFrameOverrideKey;
    private final Set<Integer> mStoppedToyUids = new HashSet<>();
    private volatile int mLastStoppedToyUid = -1;
    private volatile long mLastStoppedToyUptimeMs = 0L;
    private boolean mToyFrameSeen;

    private long mLastFrameTime = 0;
    private int[] mLastFrame = null;
    private int mLastBrightness = 4096;

    private int[] mBrightnessFeedbackRestoreFrame;
    private boolean mBrightnessFeedbackActive;
    private boolean mRenderingBrightnessFeedback;
    private final Runnable mEndBrightnessFeedback = new Runnable() {
        @Override
        public void run() {
            int[] restore = mBrightnessFeedbackRestoreFrame;
            mBrightnessFeedbackRestoreFrame = null;
            mBrightnessFeedbackActive = false;
            if (restore == null || restore.length == 0) turnOffMatrix();
            else applyFrameForSession("internal", restore);
        }
    };

    private volatile boolean mEssentialNotificationActive = false;
    private boolean mEssentialIndicatorRendered = false;
    private volatile int[] mEssentialNotificationIcon;
    private volatile int[] mLiveNotificationFrame;
    private volatile boolean mTorchActive = false;

    public GlyphDisplayArbitrator(Handler mainHandler, GlyphMatrixHardware hardware, Host host) {
        mMainHandler = mainHandler;
        mHardware = hardware;
        mHost = host;
    }

    public boolean requestAnimation(AnimationType type, Runnable onPreempted) {
        if (type == null) return false;
        Runnable preemptedCallback = null;
        boolean renderEssentialIfNeeded = false;
        boolean suspendAod = false;
        boolean granted = false;

        synchronized (mLock) {
            if (!mHost.isMatrixEnabled()) {
                return false;
            }

            if (type == AnimationType.MUSIC_VISUALIZER) {
                mActiveAnimations.put(type, onPreempted);
                if (!canMusicVisualizerRunLocked()) {
                    syncAnimationFlagsLocked();
                    if (mEssentialNotificationActive && !mEssentialIndicatorRendered
                            && mActiveAnimation == null && mLiveNotificationFrame == null
                            && !mHost.isButtonToyActive() && mExternalFrameOverrideKey == null) {
                        renderEssentialIfNeeded = true;
                    }
                } else {
                    mActiveAnimation = AnimationType.MUSIC_VISUALIZER;
                    mEssentialIndicatorRendered = false;
                    suspendAod = mHost.isAodToyRunning();
                    syncAnimationFlagsLocked();
                    granted = true;
                }
            } else {
                AnimationType current = mActiveAnimation;
                if (current != null && current != type && current.priority > type.priority) {
                    if (type.resumable) {
                        mActiveAnimations.put(type, onPreempted);
                        syncAnimationFlagsLocked();
                    }
                    return false;
                }

                if (current != null && current != type) {
                    if (current.resumable) {
                        preemptedCallback = mActiveAnimations.get(current);
                    } else {
                        preemptedCallback = mActiveAnimations.remove(current);
                    }
                }

                if (current != type) {
                    MatrixFrameSession internal = mFrameSessions.get("internal");
                    if (internal != null) {
                        internal.frame = null;
                    }
                }

                mActiveAnimations.put(type, onPreempted);
                mActiveAnimation = type;
                if (mExternalFrameOverrideKey != null
                        && !mExternalFrameOverrideKey.startsWith("app:")) {
                    mExternalFrameOverrideKey = null;
                }
                mEssentialIndicatorRendered = false;
                suspendAod = mHost.isAodToyRunning();
                syncAnimationFlagsLocked();
                granted = true;
            }
        }

        if (suspendAod) {
            mHost.onSuspendAodToy();
        }
        if (preemptedCallback != null) {
            dispatchAnimationCallback(preemptedCallback);
        }
        if (renderEssentialIfNeeded) {
            renderEssentialIndicatorIfIdle();
        }
        return granted;
    }

    public boolean renderAnimationFrame(AnimationType type, int[] frame) {
        if (type == null || frame == null || frame.length == 0) return false;
        synchronized (mLock) {
            if (!mHost.isMatrixEnabled() || mActiveAnimation != type) {
                return false;
            }
            if (type == AnimationType.MUSIC_VISUALIZER && !canMusicVisualizerRunLocked()) {
                return false;
            }
            applyFrameForSessionLocked("internal", frame);
            return true;
        }
    }

    public void releaseAnimation(AnimationType type) {
        if (type == null) return;
        NextDisplayAction action = NextDisplayAction.NONE;
        synchronized (mLock) {
            boolean wasRegistered = mActiveAnimations.containsKey(type);
            mActiveAnimations.remove(type);
            if (type == AnimationType.MUSIC_VISUALIZER) {
                mMusicVisualizerSuppressedByToy = false;
            }
            if (mActiveAnimation != type) {
                if (wasRegistered) {
                    syncAnimationFlagsLocked();
                }
                return;
            }
            mActiveAnimation = null;
            action = electNextOwnerLocked();
        }
        executeNextDisplayAction(action);
    }

    public boolean canRenderAnimation(AnimationType type) {
        if (type == null) return false;
        synchronized (mLock) {
            if (!mHost.isMatrixEnabled() || mActiveAnimation != type) return false;
            if (type == AnimationType.MUSIC_VISUALIZER && !canMusicVisualizerRunLocked()) {
                return false;
            }
            return mExternalFrameOverrideKey == null
                    || mExternalFrameOverrideKey.startsWith("app:");
        }
    }

    public boolean isAnimationActive(AnimationType type) {
        if (type == null) return false;
        synchronized (mLock) {
            return mActiveAnimations.containsKey(type);
        }
    }

    public AnimationType getActiveAnimation() {
        return mActiveAnimation;
    }

    public boolean isTorchActive() {
        return mTorchActive;
    }

    public boolean isMusicVisualizerRequested() {
        return mMusicVisualizerRequested;
    }

    public boolean isEssentialNotificationActive() {
        return mEssentialNotificationActive;
    }

    public boolean isAlwaysOnToyBlocked() {
        synchronized (mLock) {
            return isAlwaysOnToyBlockedLocked();
        }
    }

    public boolean isMatrixActive() {
        if (!mHost.isMatrixEnabled()) return false;
        if (mSessionOpen || mAppMatrixActive) return true;
        return (SystemClock.uptimeMillis() - mLastFrameTime) < 1000 && mLastFrameTime > 0;
    }

    public boolean hasRenderedFrame() {
        synchronized (mLock) {
            return (mRenderedFrameSession != null && mRenderedFrameSession.frame != null)
                    || getFrameSessionWinnerLocked() != null;
        }
    }

    /**
     * Re-submits the currently winning frame to the HAL (e.g. after an external
     * HAL owner like {@code LIGHT_ID_TOY_MIRROR} releases exclusive ownership).
     */
    public void reRenderCurrentWinner() {
        synchronized (mLock) {
            if (!mHost.isMatrixEnabled() || mHardware.hasPendingWrite()) return;
            MatrixFrameSession winner = getFrameSessionWinnerLocked();
            if (winner == null || winner.frame == null) return;
            mRenderedFrameSession = null;
            renderFrameSessionWinnerLocked();
        }
    }

    public void onToyStarted(int outgoingUid, boolean isAod) {
        if (outgoingUid > 0 && outgoingUid != Process.myUid()) {
            mLastStoppedToyUid = outgoingUid;
            mLastStoppedToyUptimeMs = SystemClock.uptimeMillis();
        }
        List<Runnable> preemptedCallbacks = new ArrayList<>();
        synchronized (mLock) {
            if (outgoingUid > 0 && outgoingUid != Process.myUid()) {
                mStoppedToyUids.add(outgoingUid);
            }
            if (!isAod) {
                if (mActiveAnimations.containsKey(AnimationType.MUSIC_VISUALIZER)) {
                    mMusicVisualizerSuppressedByToy = true;
                    if (mActiveAnimation == AnimationType.MUSIC_VISUALIZER) {
                        Runnable cb = mActiveAnimations.get(AnimationType.MUSIC_VISUALIZER);
                        if (cb != null) preemptedCallbacks.add(cb);
                        mActiveAnimation = null;
                        MatrixFrameSession internal = mFrameSessions.get("internal");
                        if (internal != null) internal.frame = null;
                    }
                }
                // User pressed the Glyph button: preempt lower-priority animations below CALL.
                if (mExternalFrameOverrideKey != null
                        && (!mExternalFrameOverrideKey.startsWith("app:")
                                || (outgoingUid > 0
                                        && mExternalFrameOverrideKey.equals("app:" + outgoingUid)))) {
                    mExternalFrameOverrideKey = null;
                }
                Iterator<Map.Entry<AnimationType, Runnable>> it =
                        mActiveAnimations.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<AnimationType, Runnable> entry = it.next();
                    AnimationType anim = entry.getKey();
                    if (anim.priority < AnimationType.CALL.priority) {
                        if (!anim.resumable) {
                            if (entry.getValue() != null) preemptedCallbacks.add(entry.getValue());
                            it.remove();
                        } else if (mActiveAnimation == anim && entry.getValue() != null) {
                            preemptedCallbacks.add(entry.getValue());
                        }
                    }
                }
                if (mActiveAnimation != null
                        && mActiveAnimation.priority < AnimationType.CALL.priority) {
                    mActiveAnimation = null;
                }
            }
            if (mActiveAnimation == null && !(isAod && isAlwaysOnToyBlockedLocked())) {
                MatrixFrameSession internal = mFrameSessions.get("internal");
                if (internal != null) internal.frame = null;
                mEssentialIndicatorRendered = false;
            }
            if (outgoingUid > 0 && outgoingUid != Process.myUid()) {
                mFrameSessions.remove("sdk:" + outgoingUid);
                mFrameSessions.remove("app:" + outgoingUid);
            }
            syncAnimationFlagsLocked();
            updateSessionFlagsLocked();
        }
        dispatchAnimationCallbacks(preemptedCallbacks);
    }

    public void onToyStopped(int stoppedUid) {
        if (stoppedUid > 0 && stoppedUid != Process.myUid()) {
            mLastStoppedToyUid = stoppedUid;
            mLastStoppedToyUptimeMs = SystemClock.uptimeMillis();
        }
        NextDisplayAction action = NextDisplayAction.NONE;
        synchronized (mLock) {
            if (stoppedUid > 0 && stoppedUid != Process.myUid()) {
                mStoppedToyUids.add(stoppedUid);
            }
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
            mMusicVisualizerSuppressedByToy = false;
            updateSessionFlagsLocked();
            if (mActiveAnimation == null) {
                action = electNextOwnerLocked();
            } else {
                syncAnimationFlagsLocked();
                if (getFrameSessionWinnerLocked() != null) {
                    renderFrameSessionWinnerLocked();
                }
            }
        }
        executeNextDisplayAction(action);
    }

    public void onToyTimeoutFinished() {
        NextDisplayAction action = NextDisplayAction.NONE;
        synchronized (mLock) {
            if (mActiveAnimation == null) {
                action = electNextOwnerLocked();
            } else if (mActiveAnimation == AnimationType.TORCH) {
                action = NextDisplayAction.RENDER_TORCH;
            }
        }
        executeNextDisplayAction(action);
    }

    public boolean renderToyFrame(ComponentName owner, int[] frame) {
        if (owner == null || frame == null || frame.length != Constants.CELLS
                || !mHost.isMatrixEnabled() || !mHost.isBoundComponent(owner)
                || !mHost.isToyOutputActive() || mBrightnessFeedbackActive) {
            return false;
        }
        synchronized (mLock) {
            if (mHost.isAodToyRunning() && isAlwaysOnToyBlockedLocked()) {
                return false;
            }
            if (mActiveAnimation != null
                    && mActiveAnimation != AnimationType.MUSIC_VISUALIZER) {
                return false;
            }
            if (mActiveAnimation == AnimationType.MUSIC_VISUALIZER) {
                mActiveAnimation = null;
                mMusicVisualizerSuppressedByToy = true;
                MatrixFrameSession internal = mFrameSessions.get("internal");
                if (internal != null) internal.frame = null;
                syncAnimationFlagsLocked();
            }
            captureAppFrameBeforeToyLocked();
            // Do not stomp on an active foreground app matrix overlay (LIGHT_ID_APP_MATRIX).
            if (mExternalFrameOverrideKey != null
                    && mExternalFrameOverrideKey.startsWith("app:")) {
                MatrixFrameSession toySession = mFrameSessions.get("toy:active");
                if (toySession == null) {
                    toySession = new MatrixFrameSession("toy:active", mNextFrameSessionOrder++,
                            lightIdForSession("toy:active"));
                    mFrameSessions.put("toy:active", toySession);
                }
                toySession.frame = frame.clone();
                toySession.brightness = effectiveBrightnessLocked();
                return false;
            }
            mExternalFrameOverrideKey = null;
            mFrameSessions.entrySet().removeIf(entry -> entry.getKey().startsWith("sdk:"));
            applyFrameForSessionLocked("toy:active", frame);
            return true;
        }
    }

    public void ensureFrameSession(String key) {
        synchronized (mLock) {
            if (!mFrameSessions.containsKey(key)) {
                mFrameSessions.put(key, new MatrixFrameSession(key, mNextFrameSessionOrder++,
                        lightIdForSession(key)));
            }
            updateSessionFlagsLocked();
        }
    }

    public void applyFrameForSession(String key, int[] colors) {
        if (colors == null || colors.length == 0) {
            clearFrameSession(key);
            return;
        }

        boolean externalFrame = key.startsWith("sdk:") || key.startsWith("app:");
        boolean isAppMatrix = key.startsWith("app:");
        List<Runnable> preemptedCallbacks = null;
        synchronized (mLock) {
            if (externalFrame) {
                if (!isAppMatrix && mHost.isAodToyRunning()) {
                    if (isAlwaysOnToyBlockedLocked()) {
                        return;
                    }
                    MatrixFrameSession toyActive = mFrameSessions.get("toy:active");
                    if (toyActive != null) toyActive.frame = null;
                    for (MatrixFrameSession existing : mFrameSessions.values()) {
                        if (!existing.key.equals(key) && existing.key.startsWith("sdk:")) {
                            existing.frame = null;
                        }
                    }
                    applyFrameForSessionLocked(key, colors);
                    return;
                }
                boolean yieldToBuiltInAnimation = !isAppMatrix && mHost.isToyOutputActive()
                        && mActiveAnimation != null
                        && mActiveAnimation != AnimationType.MUSIC_VISUALIZER;
                if (!yieldToBuiltInAnimation) {
                    if (isAppMatrix || mExternalFrameOverrideKey == null
                            || !mExternalFrameOverrideKey.startsWith("app:")) {
                        mExternalFrameOverrideKey = key;
                    }
                    preemptedCallbacks = new ArrayList<>();
                    Iterator<Map.Entry<AnimationType, Runnable>> it =
                            mActiveAnimations.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<AnimationType, Runnable> entry = it.next();
                        AnimationType anim = entry.getKey();
                        if (anim == AnimationType.MUSIC_VISUALIZER) {
                            if (mActiveAnimation == anim && entry.getValue() != null) {
                                preemptedCallbacks.add(entry.getValue());
                            }
                        } else if (!anim.resumable) {
                            if (entry.getValue() != null) preemptedCallbacks.add(entry.getValue());
                            it.remove();
                        }
                    }
                    if (mActiveAnimation != null
                            && (!mActiveAnimation.resumable
                                    || mActiveAnimation == AnimationType.MUSIC_VISUALIZER)) {
                        mActiveAnimation = null;
                    }
                    syncAnimationFlagsLocked();
                    if (mActiveAnimation == null) {
                        MatrixFrameSession internal = mFrameSessions.get("internal");
                        if (internal != null) internal.frame = null;
                        mEssentialIndicatorRendered = false;
                    }
                }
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
            applyFrameForSessionLocked(key, colors);
        }
        dispatchAnimationCallbacks(preemptedCallbacks);
    }

    public void removeFrameSession(String key) {
        NextDisplayAction action = NextDisplayAction.NONE;
        synchronized (mLock) {
            mFrameSessions.remove(key);
            boolean releasedOverride = key.equals(mExternalFrameOverrideKey);
            if (releasedOverride) mExternalFrameOverrideKey = null;
            updateSessionFlagsLocked();
            MatrixFrameSession winner = getFrameSessionWinnerLocked();
            boolean deferBlankForToyHandoff = key.startsWith("sdk:")
                    && mHost.isToyHandoffInProgress()
                    && winner == null;
            if (!deferBlankForToyHandoff) {
                if (releasedOverride && mActiveAnimation == null) {
                    action = electNextOwnerLocked();
                    if (action == NextDisplayAction.NONE) {
                        renderFrameSessionWinnerLocked();
                    }
                } else {
                    renderFrameSessionWinnerLocked();
                }
            }
        }
        executeNextDisplayAction(action);
    }

    public void clearAllFrameSessions() {
        synchronized (mLock) {
            mFrameSessions.clear();
            updateSessionFlagsLocked();
            renderFrameSessionWinnerLocked();
        }
    }

    public void clearExternalSessionsOnUnbind() {
        NextDisplayAction action = NextDisplayAction.NONE;
        synchronized (mLock) {
            for (Runnable pending : mPendingAppZeroReleases.values()) {
                mMainHandler.removeCallbacks(pending);
            }
            mPendingAppZeroReleases.clear();
            boolean removed = mFrameSessions.entrySet().removeIf(entry ->
                    entry.getKey().startsWith("sdk:") || entry.getKey().startsWith("app:"));
            if (removed) {
                boolean releasedOverride = mExternalFrameOverrideKey != null
                        && (mExternalFrameOverrideKey.startsWith("sdk:")
                                || mExternalFrameOverrideKey.startsWith("app:"));
                if (releasedOverride) {
                    mExternalFrameOverrideKey = null;
                }
                updateSessionFlagsLocked();
                if (releasedOverride && mActiveAnimation == null) {
                    action = electNextOwnerLocked();
                } else {
                    renderFrameSessionWinnerLocked();
                }
            }
        }
        executeNextDisplayAction(action);
    }

    public void cancelPendingAppZeroRelease(String appKey) {
        synchronized (mLock) {
            Runnable pending = mPendingAppZeroReleases.remove(appKey);
            if (pending != null) {
                mMainHandler.removeCallbacks(pending);
            }
        }
    }

    public void schedulePendingAppZeroRelease(String appKey) {
        Runnable releaseTask = () -> {
            boolean shouldRemove = false;
            synchronized (mLock) {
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
        synchronized (mLock) {
            Runnable previous = mPendingAppZeroReleases.put(appKey, releaseTask);
            if (previous != null) {
                mMainHandler.removeCallbacks(previous);
            }
        }
        mMainHandler.postDelayed(releaseTask, 300L);
    }

    public void clearStoppedToyIfEligible(int callingUid) {
        if (callingUid <= 0 || !mHost.isCallerBoundToy(callingUid)) {
            return;
        }
        synchronized (mLock) {
            mStoppedToyUids.remove(callingUid);
        }
        if (callingUid == mLastStoppedToyUid) {
            mLastStoppedToyUid = -1;
        }
    }

    public boolean isStoppedToy(int uid) {
        if (uid <= 0) return false;
        synchronized (mLock) {
            return mStoppedToyUids.contains(uid);
        }
    }

    public boolean isRecentStoppedToy(int uid) {
        return uid > 0 && uid == mLastStoppedToyUid
                && (SystemClock.uptimeMillis() - mLastStoppedToyUptimeMs) < 2500L;
    }

    public void showBrightnessFeedback() {
        if (!mHost.isMatrixEnabled() || mHost.isToyOutputActive()) return;
        if (!mBrightnessFeedbackActive) {
            mBrightnessFeedbackRestoreFrame = mLastFrame == null ? null : mLastFrame.clone();
        }
        mBrightnessFeedbackActive = true;
        mMainHandler.removeCallbacks(mEndBrightnessFeedback);
        mRenderingBrightnessFeedback = true;
        applyFrameForSession("internal", FULL_WHITE_FRAME);
        mRenderingBrightnessFeedback = false;
        mMainHandler.postDelayed(mEndBrightnessFeedback, 350);
    }

    public void updateBrightness() {
        if (mHost.isButtonToyActive()) return;
        if (mBrightnessFeedbackActive) {
            mRenderingBrightnessFeedback = true;
            applyFrameForSession("internal", FULL_WHITE_FRAME);
            mRenderingBrightnessFeedback = false;
            return;
        }
        if (hasRenderedFrame()) {
            refreshFrameSessionBrightness();
        }
    }

    public void reRenderEssentialIfActive() {
        if (mEssentialNotificationActive && mEssentialIndicatorRendered) {
            renderEssentialIndicatorIfIdle();
        }
    }

    public void setEssentialNotificationActive(boolean active) {
        boolean wasActive = mEssentialNotificationActive;
        if (wasActive == active) {
            if (active) {
                if (mHost.isMatrixEnabled() && mHost.isAodToyRunning()) {
                    mHost.onSuspendAodToy();
                }
                renderEssentialIndicatorIfIdle();
            }
            return;
        }
        mEssentialNotificationActive = active;
        if (!active) mEssentialNotificationIcon = null;
        if (!active && (wasActive || mEssentialIndicatorRendered)) {
            clearEssentialIndicatorIfNeeded();
            return;
        }
        if (active && mHost.isMatrixEnabled() && mHost.isAodToyRunning()) {
            mHost.onSuspendAodToy();
        }
        renderEssentialIndicatorIfIdle();
    }

    public void setEssentialNotificationState(boolean active, int[] notificationIcon) {
        boolean wasActive = mEssentialNotificationActive;
        mEssentialNotificationActive = active;
        mEssentialNotificationIcon = active && notificationIcon != null
                ? notificationIcon.clone() : null;
        if (active) {
            if (mHost.isMatrixEnabled() && mHost.isAodToyRunning()) {
                mHost.onSuspendAodToy();
            }
            renderEssentialIndicatorIfIdle();
        } else if (wasActive || mEssentialIndicatorRendered) {
            clearEssentialIndicatorIfNeeded();
        }
    }

    public void setLiveNotificationFrame(int[] frame) {
        boolean unchanged = Arrays.equals(mLiveNotificationFrame, frame);
        mLiveNotificationFrame = frame == null ? null : frame.clone();
        if (frame != null) {
            if (mHost.isMatrixEnabled() && mHost.isAodToyRunning()) {
                mHost.onSuspendAodToy();
            }
            updateLiveNotificationSession();
        } else {
            if (unchanged) return;
            NextDisplayAction action = NextDisplayAction.NONE;
            synchronized (mLock) {
                MatrixFrameSession session = mFrameSessions.get(LIVE_NOTIFICATION_SESSION_KEY);
                if (session != null) session.frame = null;
                updateSessionFlagsLocked();
                if (mActiveAnimation == null) {
                    action = electNextOwnerLocked();
                    if (action == NextDisplayAction.NONE) {
                        renderFrameSessionWinnerLocked();
                    }
                } else {
                    renderFrameSessionWinnerLocked();
                }
            }
            executeNextDisplayAction(action);
        }
    }

    public void turnOffMatrix() {
        if (mHost.isMatrixEnabled() && (mHost.isToyOutputActive() || mActiveAnimation != null)) {
            return;
        }
        List<Runnable> preemptedCallbacks = null;
        boolean restoreEssential = false;
        synchronized (mLock) {
            if (!mHost.isMatrixEnabled()) {
                preemptedCallbacks = new ArrayList<>();
                for (Runnable cb : mActiveAnimations.values()) {
                    if (cb != null) preemptedCallbacks.add(cb);
                }
                mActiveAnimations.clear();
                mActiveAnimation = null;
                mMusicVisualizerSuppressedByToy = false;
            } else if (mActiveAnimation != null) {
                return;
            }
            mExternalFrameOverrideKey = null;
            mMainHandler.removeCallbacks(mEndBrightnessFeedback);
            mBrightnessFeedbackActive = false;
            mRenderingBrightnessFeedback = false;
            mBrightnessFeedbackRestoreFrame = null;
            mHost.onCancelNotificationAnimation();
            mToyFrameSeen = false;
            restoreEssential = mEssentialNotificationActive && mHost.isMatrixEnabled()
                    && mLiveNotificationFrame == null
                    && !hasExternalFrameSessionsLocked()
                    && !mHost.isButtonToyActive();
            mEssentialIndicatorRendered = false;
            mLastFrameTime = 0;
            mLastFrame = null;
            mLastBrightness = 0;
            syncAnimationFlagsLocked();
            mHost.onClearToyTimeout();
            mHardware.resetFallback();
            if (!mHost.isMatrixEnabled()) {
                mFrameSessions.clear();
            } else {
                MatrixFrameSession internal = mFrameSessions.get("internal");
                if (internal != null) internal.frame = null;
            }
            updateSessionFlagsLocked();
            renderFrameSessionWinnerLocked();
        }
        mHost.onClearToyRunningByButton();
        mHardware.releaseWakeLock();
        dispatchAnimationCallbacks(preemptedCallbacks);
        if (restoreEssential) {
            renderEssentialIndicatorIfIdle();
        }
    }

    public void clearOnDestroy() {
        synchronized (mLock) {
            for (Runnable pending : mPendingAppZeroReleases.values()) {
                mMainHandler.removeCallbacks(pending);
            }
            mPendingAppZeroReleases.clear();
            mActiveAnimations.clear();
            mActiveAnimation = null;
            mMusicVisualizerSuppressedByToy = false;
            syncAnimationFlagsLocked();
        }
    }

    public static boolean isAllZeroFrame(int[] colors) {
        if (colors == null || colors.length == 0) return true;
        for (int c : colors) {
            if (c != 0) return false;
        }
        return true;
    }

    private boolean isAlwaysOnToyBlockedLocked() {
        return mActiveAnimation != null
                || !mActiveAnimations.isEmpty()
                || mExternalFrameOverrideKey != null
                || mLiveNotificationFrame != null
                || mEssentialNotificationActive;
    }

    private boolean canMusicVisualizerRunLocked() {
        if (!mHost.isMatrixEnabled()) return false;
        if (mMusicVisualizerSuppressedByToy || mHost.isButtonToyActive()) return false;
        if (mLiveNotificationFrame != null) return false;
        if (mEssentialNotificationActive) return false;
        if (mExternalFrameOverrideKey != null) return false;
        for (AnimationType active : mActiveAnimations.keySet()) {
            if (active != AnimationType.MUSIC_VISUALIZER) {
                return false;
            }
        }
        return true;
    }

    private AnimationType findHighestPriorityAnimationLocked(boolean excludeMusicVisualizer) {
        AnimationType best = null;
        for (AnimationType type : mActiveAnimations.keySet()) {
            if (excludeMusicVisualizer && type == AnimationType.MUSIC_VISUALIZER) {
                continue;
            }
            if (best == null || type.priority > best.priority) {
                best = type;
            }
        }
        return best;
    }

    private void syncAnimationFlagsLocked() {
        mTorchActive = mActiveAnimation == AnimationType.TORCH;
        mMusicVisualizerRequested = mActiveAnimations.containsKey(AnimationType.MUSIC_VISUALIZER);
        mDisplayActive = mActiveAnimation != null;
    }

    private NextDisplayAction electNextOwnerLocked() {
        if (!mHost.isMatrixEnabled()) {
            mActiveAnimation = null;
            mEssentialIndicatorRendered = false;
            syncAnimationFlagsLocked();
            return NextDisplayAction.TURN_OFF_MATRIX;
        }

        // 1. Highest-priority built-in animation above toys/overlays (TORCH..POWER_SHARE)
        AnimationType next = findHighestPriorityAnimationLocked(true /* excludeMusicVisualizer */);
        if (next != null) {
            mActiveAnimation = next;
            mEssentialIndicatorRendered = false;
            MatrixFrameSession internal = mFrameSessions.get("internal");
            if (internal != null) internal.frame = null;
            syncAnimationFlagsLocked();
            return next == AnimationType.TORCH
                    ? NextDisplayAction.RENDER_TORCH : NextDisplayAction.NONE;
        }

        // 2. Active button toy
        if (mHost.isButtonToyActive()) {
            mActiveAnimation = null;
            mEssentialIndicatorRendered = false;
            MatrixFrameSession internal = mFrameSessions.get("internal");
            if (internal != null) internal.frame = null;
            syncAnimationFlagsLocked();
            renderFrameSessionWinnerLocked();
            return NextDisplayAction.NONE;
        }

        // 3. External SDK/App override
        if (mExternalFrameOverrideKey != null) {
            mActiveAnimation = null;
            mEssentialIndicatorRendered = false;
            MatrixFrameSession internal = mFrameSessions.get("internal");
            if (internal != null) internal.frame = null;
            syncAnimationFlagsLocked();
            renderFrameSessionWinnerLocked();
            return NextDisplayAction.NONE;
        }

        // 4. Live notification (timer / progress)
        if (mLiveNotificationFrame != null) {
            mActiveAnimation = null;
            mEssentialIndicatorRendered = false;
            MatrixFrameSession internal = mFrameSessions.get("internal");
            if (internal != null) internal.frame = null;
            syncAnimationFlagsLocked();
            return NextDisplayAction.RESTORE_LIVE_NOTIFICATION;
        }

        // 5. Essential notification indicator
        if (mEssentialNotificationActive) {
            mActiveAnimation = null;
            syncAnimationFlagsLocked();
            return NextDisplayAction.RENDER_ESSENTIAL_INDICATOR;
        }

        // 6. Music visualizer
        if (mActiveAnimations.containsKey(AnimationType.MUSIC_VISUALIZER)
                && canMusicVisualizerRunLocked()) {
            mActiveAnimation = AnimationType.MUSIC_VISUALIZER;
            mEssentialIndicatorRendered = false;
            syncAnimationFlagsLocked();
            return NextDisplayAction.NONE;
        }

        // 7. Always-On toy (active, or pending resume after higher-priority source finished)
        if (mHost.isAodToyRunning()) {
            mActiveAnimation = null;
            mEssentialIndicatorRendered = false;
            MatrixFrameSession internal = mFrameSessions.get("internal");
            if (internal != null) internal.frame = null;
            syncAnimationFlagsLocked();
            renderFrameSessionWinnerLocked();
            return NextDisplayAction.NONE;
        }
        if (mHost.shouldResumeAodToy()) {
            mActiveAnimation = null;
            mEssentialIndicatorRendered = false;
            MatrixFrameSession internal = mFrameSessions.get("internal");
            if (internal != null) internal.frame = null;
            syncAnimationFlagsLocked();
            return NextDisplayAction.RESUME_AOD_TOY;
        }

        // 8. Idle
        mActiveAnimation = null;
        mEssentialIndicatorRendered = false;
        mToyFrameSeen = false;
        MatrixFrameSession internal = mFrameSessions.get("internal");
        if (internal != null) internal.frame = null;
        syncAnimationFlagsLocked();
        if (hasExternalFrameSessionsLocked()) {
            renderFrameSessionWinnerLocked();
            return NextDisplayAction.NONE;
        }
        return NextDisplayAction.TURN_OFF_MATRIX;
    }

    private void executeNextDisplayAction(NextDisplayAction action) {
        switch (action) {
            case RENDER_TORCH:
                renderAnimationFrame(AnimationType.TORCH, FULL_WHITE_FRAME);
                break;
            case RESTORE_LIVE_NOTIFICATION:
                clearFrameSession("internal");
                updateLiveNotificationSession();
                break;
            case RENDER_ESSENTIAL_INDICATOR:
                renderEssentialIndicatorIfIdle();
                break;
            case RESUME_AOD_TOY:
                if (!mHost.onResumeAodToy()) {
                    onToyTimeoutFinished();
                }
                break;
            case TURN_OFF_MATRIX:
                turnOffMatrix();
                break;
            case NONE:
            default:
                break;
        }
    }

    private void dispatchAnimationCallback(Runnable callback) {
        if (callback == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            callback.run();
        } else {
            mMainHandler.post(callback);
        }
    }

    private void dispatchAnimationCallbacks(List<Runnable> callbacks) {
        if (callbacks == null || callbacks.isEmpty()) return;
        for (Runnable callback : callbacks) {
            dispatchAnimationCallback(callback);
        }
    }

    private void applyFrameForSessionLocked(String key, int[] colors) {
        if (mBrightnessFeedbackActive && !mRenderingBrightnessFeedback) {
            mBrightnessFeedbackRestoreFrame = colors.clone();
            colors = FULL_WHITE_FRAME;
        }

        int brightness = effectiveBrightnessLocked();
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

    private MatrixFrameSession getFrameSessionWinnerLocked() {
        MatrixFrameSession winner = null;
        for (MatrixFrameSession session : mFrameSessions.values()) {
            if (session.frame != null && (winner == null
                    || frameSessionPriorityLocked(session) > frameSessionPriorityLocked(winner)
                    || (frameSessionPriorityLocked(session) == frameSessionPriorityLocked(winner)
                            && session.order < winner.order))) {
                winner = session;
            }
        }
        return winner;
    }

    private void clearFrameSession(String key) {
        NextDisplayAction action = NextDisplayAction.NONE;
        synchronized (mLock) {
            if (key.startsWith("sdk:") || key.startsWith("app:")) {
                mFrameSessions.remove(key);
            } else {
                MatrixFrameSession session = mFrameSessions.get(key);
                if (session != null) session.frame = null;
            }
            boolean releasedOverride = key.equals(mExternalFrameOverrideKey);
            if (releasedOverride) mExternalFrameOverrideKey = null;
            updateSessionFlagsLocked();
            if (releasedOverride && mActiveAnimation == null) {
                action = electNextOwnerLocked();
                if (action == NextDisplayAction.NONE) {
                    renderFrameSessionWinnerLocked();
                }
            } else {
                renderFrameSessionWinnerLocked();
            }
        }
        executeNextDisplayAction(action);
    }

    private boolean hasExternalFrameSessionsLocked() {
        for (Map.Entry<String, MatrixFrameSession> entry : mFrameSessions.entrySet()) {
            String key = entry.getKey();
            if ((key.startsWith("sdk:") || key.startsWith("app:"))
                    && entry.getValue().frame != null) {
                return true;
            }
        }
        return false;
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
        synchronized (mLock) {
            int brightness = effectiveBrightnessLocked();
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
                && winner.brightness == mLastBrightness) {
            return;
        }
        if (winner == null && mRenderedFrameSession == null) return;

        int lightId = winner == null ? mRenderedFrameLightId : winner.lightId;
        mRenderedFrameSession = winner;
        mRenderedFrameLightId = lightId;
        int[] colors = winner == null ? null : winner.frame;
        int brightness = winner == null ? 0 : winner.brightness;
        mLastFrameTime = winner == null ? 0 : SystemClock.uptimeMillis();
        mLastFrame = colors;
        mLastBrightness = brightness;

        mHardware.enqueueFrameWrite(lightId, colors, brightness, () -> {
            synchronized (mLock) {
                if (!mHardware.hasPendingWrite()) {
                    mRenderedFrameSession = null;
                    mLastFrame = null;
                    mLastBrightness = 0;
                }
            }
        });
    }

    private int frameSessionPriorityLocked(MatrixFrameSession session) {
        if (session.key.startsWith("app:")) return 3;
        if (LIVE_NOTIFICATION_SESSION_KEY.equals(session.key)) return 0;
        if ("internal".equals(session.key) && mEssentialIndicatorRendered) return -1;
        if ((mDisplayActive || mBrightnessFeedbackActive) && "internal".equals(session.key)) return 2;
        if (session.key.equals(mExternalFrameOverrideKey)) return 2;
        if (session.key.startsWith("toy:") || session.key.startsWith("sdk:")) return 1;
        return -2;
    }

    private int lightIdForSession(String key) {
        return key.startsWith("app:") ? Constants.LIGHT_ID_APP_MATRIX : mHardware.getMatrixLightId();
    }

    private int effectiveBrightnessLocked() {
        return mHost.getEffectiveMatrixBrightness(
                mTorchActive,
                mEssentialIndicatorRendered && !mDisplayActive,
                mActiveAnimation == null);
    }

    private void captureAppFrameBeforeToyLocked() {
        if (mToyFrameSeen) return;
        mToyFrameSeen = true;
        mMainHandler.removeCallbacks(mEndBrightnessFeedback);
        mBrightnessFeedbackActive = false;
        mRenderingBrightnessFeedback = false;
        mBrightnessFeedbackRestoreFrame = null;
        mEssentialIndicatorRendered = false;
    }

    private void updateLiveNotificationSession() {
        synchronized (mLock) {
            if (mLiveNotificationFrame == null || !mHost.isMatrixEnabled()) return;
            if (mActiveAnimation == AnimationType.MUSIC_VISUALIZER) {
                mActiveAnimation = null;
                MatrixFrameSession internal = mFrameSessions.get("internal");
                if (internal != null) internal.frame = null;
                syncAnimationFlagsLocked();
            }
            applyFrameForSessionLocked(LIVE_NOTIFICATION_SESSION_KEY, mLiveNotificationFrame);
        }
    }

    private void clearEssentialIndicatorIfNeeded() {
        NextDisplayAction action = NextDisplayAction.NONE;
        synchronized (mLock) {
            mEssentialIndicatorRendered = false;
            if (mActiveAnimation == null && !mHost.isButtonToyActive()) {
                MatrixFrameSession internal = mFrameSessions.get("internal");
                if (internal != null) internal.frame = null;
                action = electNextOwnerLocked();
            }
        }
        executeNextDisplayAction(action);
    }

    private void renderEssentialIndicatorIfIdle() {
        synchronized (mLock) {
            if (!mEssentialNotificationActive || !mHost.isMatrixEnabled()
                    || mHost.isButtonToyActive()
                    || mLiveNotificationFrame != null
                    || mExternalFrameOverrideKey != null) {
                return;
            }
            if (mActiveAnimation != null && mActiveAnimation != AnimationType.MUSIC_VISUALIZER) {
                return;
            }
            if (mActiveAnimation == AnimationType.MUSIC_VISUALIZER) {
                mActiveAnimation = null;
                MatrixFrameSession internal = mFrameSessions.get("internal");
                if (internal != null) internal.frame = null;
            }
            int[] glyph = new int[Constants.CELLS];
            if (mEssentialNotificationIcon != null
                    && mEssentialNotificationIcon.length == Constants.CELLS) {
                System.arraycopy(mEssentialNotificationIcon, 0, glyph, 0, Constants.CELLS);
            } else {
                // A compact exclamation mark centered in the 25x25 Matrix.
                for (int y = 7; y <= 15; y++) glyph[y * Constants.MATRIX_GRID_SIZE + 12] = Constants.MAX_BRIGHTNESS_4095;
                for (int x = 11; x <= 13; x++) glyph[18 * Constants.MATRIX_GRID_SIZE + x] = Constants.MAX_BRIGHTNESS_4095;
            }
            mEssentialIndicatorRendered = true;
            syncAnimationFlagsLocked();
            applyFrameForSessionLocked("internal", glyph);
        }
    }
}
