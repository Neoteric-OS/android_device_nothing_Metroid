/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.notifications;

import android.app.UiAutomation;
import android.app.UiAutomationConnection;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.services.GlyphNotificationService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a running countdown from the foreground clock app through a UiAutomation connection.
 */
public final class GlyphTimerForegroundReader {
    private static final String TAG = "GlyphTimerForeground";
    private static final long EVENT_DEBOUNCE_MS = 150L;
    private static final long PROBE_POLL_INTERVAL_MS = 500L;
    private static final long ACTIVE_POLL_INTERVAL_MS = 1000L;
    private static final long IDLE_CONTENT_POLL_INTERVAL_MS = 1000L;
    private static final long CONNECT_RETRY_MS = 5000L;
    private static final Pattern CLOCK_VALUE = Pattern.compile(
            "^(?:(\\d{1,3}):)?(\\d{1,2}):(\\d{2})$");
    private static final Pattern DURATION_PART = Pattern.compile(
            "(\\d+)\\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final int MAX_NODES = 1000;

    private final Context mContext;
    private final HandlerThread mWorkerThread;
    private final Handler mWorkerHandler;
    private final Map<String, TimerEstimate> mTimerEstimates = new HashMap<>();
    private final Runnable mConnectRunnable = this::connect;
    private final Runnable mPollRunnable = this::pollActiveWindow;

    private volatile boolean mStarted;
    private volatile boolean mTrackingTimer;
    private static volatile Set<String> sClockPackages;
    private UiAutomation mUiAutomation;
    private String mTrackingPackage;
    private int mMissedTimerPolls;
    private int mProbePollsRemaining;
    private long mLastIdleContentPollAt;

    public GlyphTimerForegroundReader(Context context) {
        mContext = context.getApplicationContext();
        mWorkerThread = new HandlerThread("GlyphTimerReader", Process.THREAD_PRIORITY_BACKGROUND);
        mWorkerThread.start();
        mWorkerHandler = new Handler(mWorkerThread.getLooper());
    }

    public void start() {
        mWorkerHandler.post(() -> {
            if (mStarted) return;
            mStarted = true;
            connect();
        });
    }

    public void stop() {
        mStarted = false;
        mWorkerHandler.removeCallbacks(mPollRunnable);
        mWorkerHandler.removeCallbacks(mConnectRunnable);
        GlyphTimerNotificationRenderer.clearForegroundProgress();
        mWorkerHandler.post(() -> {
            disconnect();
            // A poll that was already running may have republished progress.
            GlyphTimerNotificationRenderer.clearForegroundProgress();
            mWorkerThread.quitSafely();
        });
    }

    private void connect() {
        if (!mStarted) return;
        synchronized (this) {
            if (mUiAutomation != null) return;
        }
        UiAutomation automation = null;
        try {
            // A plain service context is not associated with a display, so use the
            // default-display constructor and deliver callbacks on this worker looper.
            automation = new UiAutomation(Looper.myLooper(), new UiAutomationConnection());
            automation.connect(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            if (!mStarted) {
                automation.disconnect();
                return;
            }
            automation.setOnAccessibilityEventListener(this::onAccessibilityEvent);
            synchronized (this) {
                mUiAutomation = automation;
            }
            mTimerEstimates.clear();
            Log.i(TAG, "Connected foreground timer reader");
            schedulePoll(0L);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to connect foreground timer reader", e);
            if (automation != null) {
                try {
                    automation.disconnect();
                } catch (RuntimeException ignored) {
                    // The connection may not have been established.
                }
            }
            synchronized (this) {
                mUiAutomation = null;
            }
            scheduleConnect(CONNECT_RETRY_MS);
        }
    }

    private void disconnect() {
        UiAutomation automation;
        synchronized (this) {
            automation = mUiAutomation;
            mUiAutomation = null;
        }
        if (automation == null) return;
        try {
            automation.disconnect();
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to disconnect foreground timer reader", e);
        }
    }

    private void scheduleConnect(long delayMillis) {
        mWorkerHandler.removeCallbacks(mConnectRunnable);
        if (mStarted) {
            mWorkerHandler.postDelayed(mConnectRunnable, delayMillis);
        }
    }

    private void onAccessibilityEvent(AccessibilityEvent event) {
        if (!mStarted || event == null) return;
        if (!isTimerEnabled()) {
            clearTimerTracking();
            return;
        }
        CharSequence eventPackage = event.getPackageName();
        if (!isClockPackage(eventPackage == null ? null : eventPackage.toString())) {
            // Clicks in other apps (media players, for example) also look like a pause
            // control next to a clock-like duration, so only probe clock apps.
            return;
        }

        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && type != AccessibilityEvent.TYPE_VIEW_CLICKED) {
            return;
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && !mTrackingTimer) {
            // The countdown ticks every second. Poll at most once a second while idle so
            // timers started without a click are still picked up quickly.
            long now = SystemClock.uptimeMillis();
            if (now - mLastIdleContentPollAt < IDLE_CONTENT_POLL_INTERVAL_MS) {
                return;
            }
            mLastIdleContentPollAt = now;
            mProbePollsRemaining = Math.max(mProbePollsRemaining, 2);
        } else {
            // A click or window change is the usual "start timer" moment. Probe a few
            // times so a poll that races the clock app's UI update cannot miss it.
            mProbePollsRemaining = Math.max(mProbePollsRemaining, 3);
        }
        schedulePoll(EVENT_DEBOUNCE_MS);
    }

    private void schedulePoll(long delayMillis) {
        mWorkerHandler.removeCallbacks(mPollRunnable);
        if (mStarted) {
            mWorkerHandler.postDelayed(mPollRunnable, delayMillis);
        }
    }

    private void pollActiveWindow() {
        if (!mStarted) return;
        if (!isTimerEnabled()) {
            clearTimerTracking();
            return;
        }

        UiAutomation automation;
        synchronized (this) {
            automation = mUiAutomation;
        }
        if (automation == null) {
            scheduleConnect(CONNECT_RETRY_MS);
            return;
        }

        AccessibilityNodeInfo root;
        try {
            root = automation.getRootInActiveWindow();
        } catch (RuntimeException e) {
            Log.w(TAG, "Foreground timer connection lost", e);
            handleConnectionLost();
            return;
        }
        if (root == null) {
            // The accessibility tree is rebuilt during window transitions. Keep the probe
            // burst (or one last tracking poll) alive instead of giving up on the timer.
            if (mTrackingTimer) handleMissedTimerPoll();
            scheduleFollowingPoll();
            return;
        }

        try {
            CharSequence packageName = root.getPackageName();
            String activePackage = packageName == null ? null : packageName.toString();
            if (!isClockPackage(activePackage)) {
                stopTracking();
                scheduleFollowingPoll();
                return;
            }
            if (mTrackingTimer && mTrackingPackage != null
                    && !mTrackingPackage.equals(activePackage)) {
                // Keep the most recent frame briefly while the clock app hands off to its
                // notification, so the matrix does not blink during the transition.
                stopTracking();
                return;
            }

            float progress = findRunningTimerProgress(root);
            if (progress >= 0f) {
                mTrackingTimer = true;
                mTrackingPackage = activePackage;
                mMissedTimerPolls = 0;
                GlyphTimerNotificationRenderer.setForegroundProgress(progress);
                GlyphNotificationService.refreshLiveFrame();
            } else {
                handleMissedTimerPoll();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to read the foreground timer", e);
            handleMissedTimerPoll();
        }
        scheduleFollowingPoll();
    }

    private void scheduleFollowingPoll() {
        if (mTrackingTimer) {
            mProbePollsRemaining = 0;
            schedulePoll(ACTIVE_POLL_INTERVAL_MS);
        } else if (mProbePollsRemaining > 0) {
            mProbePollsRemaining--;
            schedulePoll(PROBE_POLL_INTERVAL_MS);
        }
    }

    private void handleConnectionLost() {
        UiAutomation automation;
        synchronized (this) {
            automation = mUiAutomation;
            mUiAutomation = null;
        }
        clearTimerTracking();
        if (automation != null) {
            try {
                automation.disconnect();
            } catch (RuntimeException ignored) {
                // The connection is already gone.
            }
        }
        scheduleConnect(CONNECT_RETRY_MS);
    }

    private void handleMissedTimerPoll() {
        // A transiently incomplete accessibility tree should not flash the matrix off. Keep one
        // last good frame for a single poll, then clear if the running timer is still absent.
        if (mTrackingTimer && mMissedTimerPolls == 0
                && GlyphTimerNotificationRenderer.hasForegroundProgress()) {
            mMissedTimerPolls = 1;
            return;
        }
        clearTimerTracking();
    }

    private void clearTimerTracking() {
        mTrackingTimer = false;
        mTrackingPackage = null;
        mMissedTimerPolls = 0;
        mTimerEstimates.clear();
        GlyphTimerNotificationRenderer.clearForegroundProgress();
        GlyphNotificationService.refreshLiveFrame();
    }

    private void stopTracking() {
        mTrackingTimer = false;
        mTrackingPackage = null;
        mMissedTimerPolls = 0;
        mTimerEstimates.clear();
    }

    private boolean isTimerEnabled() {
        int timerDefault = mContext.getResources().getBoolean(
                R.bool.default_glyph_timer_enabled) ? 1 : 0;
        return Settings.Global.getInt(mContext.getContentResolver(),
                Constants.GLYPH_MATRIX_ENABLE, 1) == 1
                && Settings.Secure.getInt(mContext.getContentResolver(),
                Constants.TIMER_ENABLED, timerDefault) == 1;
    }

    private boolean isClockPackage(String packageName) {
        return isClockPackage(mContext, packageName);
    }

    /** Returns true for the installed clock apps that provide timers. */
    public static boolean isClockPackage(Context context, String packageName) {
        if (packageName == null) return false;
        Set<String> packages = sClockPackages;
        if (packages == null) {
            packages = resolveClockPackages(context);
            sClockPackages = packages;
        }
        return packages.contains(packageName);
    }

    private static Set<String> resolveClockPackages(Context context) {
        Set<String> packages = new HashSet<>();
        PackageManager pm = context.getPackageManager();
        Intent[] timerIntents = {
                new Intent("android.intent.action.SHOW_TIMERS"),
                new Intent("android.intent.action.SET_TIMER")
        };
        for (Intent intent : timerIntents) {
            try {
                for (ResolveInfo info : pm.queryIntentActivities(intent,
                        PackageManager.MATCH_DEFAULT_ONLY)) {
                    if (info.activityInfo != null && info.activityInfo.packageName != null) {
                        packages.add(info.activityInfo.packageName);
                    }
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to resolve clock app for " + intent.getAction(), e);
            }
        }
        // Clock apps that do not advertise the standard timer intents.
        packages.add("com.google.android.deskclock");
        packages.add("com.android.deskclock");
        return packages;
    }

    private float findRunningTimerProgress(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collectNodes(root, nodes);
        String[] texts = new String[nodes.size()];
        boolean running = false;
        for (int i = 0; i < nodes.size(); i++) {
            AccessibilityNodeInfo node = nodes.get(i);
            if (!isButton(node)) continue;
            String text = joinedText(node);
            texts[i] = text;
            String action = text.toLowerCase(Locale.ROOT);
            if (action.contains("pause") && (action.contains("timer") || action.equals("pause"))) {
                running = true;
                break;
            }
        }
        // A visible countdown alone is not enough: a pause control distinguishes a running timer
        // from a paused timer or a duration picker in common clock app layouts.
        if (!running) return -1f;

        long shortestRemaining = Long.MAX_VALUE;
        float bestProgress = -1f;
        for (int i = 0; i < nodes.size(); i++) {
            AccessibilityNodeInfo node = nodes.get(i);
            String nodeText = texts[i] != null ? texts[i] : joinedText(node);
            CharSequence className = node.getClassName();
            boolean buttonControl = className != null
                    && className.toString().toLowerCase(Locale.ROOT).contains("button");
            if (buttonControl && !isRemainingText(nodeText)) {
                // Skip controls such as a "+1:00" button; their labels are not the
                // countdown even though they parse as a clock value.
                continue;
            }
            long remaining = parseClockValue(nodeText);
            if (remaining < 0 && isRemainingText(nodeText)) {
                remaining = parseDuration(nodeText);
            }
            if (remaining < 0) continue;

            long duration = parseDuration(nodeText);
            if (duration <= 0) duration = parseDuration(contextText(node));
            String key = timerKey(node, i);
            float progress = findProgressRange(node);
            if (progress < 0f) progress = estimateProgress(key, remaining, duration);
            if (remaining < shortestRemaining) {
                shortestRemaining = remaining;
                bestProgress = progress;
            }
        }
        return bestProgress;
    }

    private float estimateProgress(String key, long remaining, long durationHint) {
        long now = SystemClock.elapsedRealtime();
        TimerEstimate estimate = mTimerEstimates.get(key);
        if (estimate == null || remaining > estimate.lastRemaining + 1500L) {
            long duration = Math.max(remaining, durationHint);
            estimate = new TimerEstimate(duration, remaining, now);
            mTimerEstimates.put(key, estimate);
        } else {
            long elapsed = Math.max(0L, now - estimate.startedAt);
            estimate.duration = Math.max(estimate.duration, remaining + elapsed);
            estimate.lastRemaining = remaining;
        }
        return 1f - Math.min(1f,
                (float) remaining / Math.max(1L, estimate.duration));
    }

    private static float findProgressRange(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        for (int depth = 0; current != null && depth < 5; depth++) {
            float value = rangeValue(current);
            if (value >= 0f) return value;
            // Timer progress controls are often siblings of the visible countdown text.
            value = findRangeInChildren(current, 3);
            if (value >= 0f) return value;
            current = current.getParent();
        }
        return -1f;
    }

    private static float findRangeInChildren(AccessibilityNodeInfo root, int depth) {
        if (root == null || depth < 0) return -1f;
        float value = rangeValue(root);
        if (value >= 0f) return value;
        for (int i = 0; i < root.getChildCount(); i++) {
            value = findRangeInChildren(root.getChild(i), depth - 1);
            if (value >= 0f) return value;
        }
        return -1f;
    }

    private static float rangeValue(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo.RangeInfo range = node.getRangeInfo();
        if (range == null || range.getMax() <= range.getMin()) return -1f;
        float value = (range.getCurrent() - range.getMin())
                / (range.getMax() - range.getMin());
        String id = node.getViewIdResourceName();
        String lowerId = id == null ? null : id.toLowerCase(Locale.ROOT);
        String description = joinedText(node).toLowerCase(Locale.ROOT);
        boolean remainingValue = (lowerId != null && (lowerId.contains("timer_track")
                || lowerId.contains("countdown"))) || description.contains("remaining");
        // Most progress controls report elapsed progress. Timer tracks that explicitly describe
        // the remaining fraction need to be inverted for the filling hourglass.
        value = Math.max(0f, Math.min(1f, value));
        return remainingValue ? 1f - value : value;
    }

    private static String contextText(AccessibilityNodeInfo node) {
        StringBuilder text = new StringBuilder();
        AccessibilityNodeInfo current = node;
        for (int depth = 0; current != null && depth < 5; depth++) {
            append(text, current.getText());
            append(text, current.getContentDescription());
            current = current.getParent();
        }
        return text.toString();
    }

    private static String timerKey(AccessibilityNodeInfo node, int fallback) {
        // Never key on text or content description: those include the countdown itself and
        // change every tick, which would reset the duration estimate on every poll.
        CharSequence id = node.getViewIdResourceName();
        if (id != null) return id.toString();
        CharSequence className = node.getClassName();
        return (className == null ? "node" : className.toString()) + ":" + fallback;
    }

    private static void collectNodes(AccessibilityNodeInfo root,
            List<AccessibilityNodeInfo> result) {
        if (root == null || result.size() >= MAX_NODES) return;
        result.add(root);
        for (int i = 0; i < root.getChildCount() && result.size() < MAX_NODES; i++) {
            collectNodes(root.getChild(i), result);
        }
    }

    private static boolean isButton(AccessibilityNodeInfo node) {
        CharSequence className = node.getClassName();
        return node.isClickable() || (className != null
                && className.toString().toLowerCase(Locale.ROOT).contains("button"));
    }

    private static String joinedText(AccessibilityNodeInfo node) {
        StringBuilder text = new StringBuilder();
        append(text, node.getText());
        append(text, node.getContentDescription());
        return text.toString().trim();
    }

    private static void append(StringBuilder out, CharSequence value) {
        if (value == null) return;
        if (out.length() > 0) out.append(' ');
        out.append(value);
    }

    private static long parseClockValue(String value) {
        Matcher matcher = CLOCK_VALUE.matcher(value.trim());
        if (!matcher.matches()) return -1L;
        try {
            long first = matcher.group(1) == null ? 0L
                    : Long.parseLong(matcher.group(1));
            long middle = Long.parseLong(matcher.group(2));
            long seconds = Long.parseLong(matcher.group(3));
            long totalSeconds = matcher.group(1) == null
                    ? middle * 60L + seconds : first * 3600L + middle * 60L + seconds;
            return totalSeconds * 1000L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static long parseDuration(String text) {
        Matcher matcher = DURATION_PART.matcher(text);
        long duration = 0L;
        while (matcher.find()) {
            long amount;
            try {
                amount = Long.parseLong(matcher.group(1));
            } catch (NumberFormatException e) {
                continue;
            }
            String unit = matcher.group(2).toLowerCase(Locale.ROOT);
            if (unit.startsWith("h")) duration += amount * 3_600_000L;
            else if (unit.startsWith("m")) duration += amount * 60_000L;
            else duration += amount * 1000L;
        }
        return duration;
    }

    private static boolean isRemainingText(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        return normalized.contains("remaining") || normalized.contains("left")
                || normalized.contains("restant") || normalized.contains("verbleibend")
                || normalized.contains("restante");
    }

    private static final class TimerEstimate {
        long duration;
        long lastRemaining;
        final long startedAt;

        TimerEstimate(long duration, long remaining, long startedAt) {
            this.duration = duration;
            lastRemaining = remaining;
            this.startedAt = startedAt;
        }
    }
}
