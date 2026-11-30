/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.notifications;

import android.app.Notification;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.widget.RemoteViews;

import com.nothing.thirdparty.constants.Constants;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/**
 * Builds the full-matrix hourglass and alert blink frames for active countdowns.
 */
public final class GlyphTimerNotificationRenderer {
    private static final int MAX_TRACKED_TIMERS = 64;
    private static final Map<String, TimerDuration> TIMER_DURATIONS =
            new LinkedHashMap<String, TimerDuration>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, TimerDuration> eldest) {
                    return size() > MAX_TRACKED_TIMERS;
                }
            };
    private static final Map<String, Field> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Field MISSING_FIELD;
    static {
        try {
            MISSING_FIELD = GlyphTimerNotificationRenderer.class.getDeclaredField("MAX_TRACKED_TIMERS");
        } catch (NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }
    private static final int[] BLINK_ON_FRAME = new int[Constants.CELLS];
    static {
        Arrays.fill(BLINK_ON_FRAME, Constants.MAX_BRIGHTNESS_4095);
    }

    private static volatile float sForegroundProgress = -1f;
    private static volatile long sForegroundProgressUpdatedAt;
    private static volatile boolean sExpiredTimerActive;
    private static final long FOREGROUND_PROGRESS_TIMEOUT_MS = 1500L;
    private static final long EXPIRED_CHRONOMETER_GRACE_MS = 1000L;
    public static final long BLINK_HALF_PERIOD_MS = 500L;

    private GlyphTimerNotificationRenderer() {}

    /** Removes cached duration state when a timer notification is dismissed. */
    public static void removeTrackedNotification(String key) {
        if (key == null) return;
        synchronized (TIMER_DURATIONS) {
            TIMER_DURATIONS.remove(key);
        }
    }

    /** Publishes progress read from the foreground clock app by the UiAutomation reader. */
    public static void setForegroundProgress(float progress) {
        sForegroundProgress = Math.max(0f, Math.min(1f, progress));
        sForegroundProgressUpdatedAt = SystemClock.uptimeMillis();
    }

    public static void clearForegroundProgress() {
        sForegroundProgress = -1f;
        sForegroundProgressUpdatedAt = 0L;
    }

    public static int[] foregroundProgressFrame() {
        float progress = sForegroundProgress;
        if (!hasForegroundProgress()) {
            return null;
        }
        return sandFillFrame(progress);
    }

    public static boolean hasForegroundProgress() {
        return sForegroundProgress >= 0f && SystemClock.uptimeMillis()
                - sForegroundProgressUpdatedAt <= FOREGROUND_PROGRESS_TIMEOUT_MS;
    }

    /** True while a clock app still shows its ongoing "Time's up" timer notification. */
    public static boolean hasExpiredTimer() {
        return sExpiredTimerActive;
    }

    public static void setExpiredTimerActive(boolean active) {
        sExpiredTimerActive = active;
    }

    /**
     * Returns true when the notification belongs to a clock app whose countdown has reached
     * zero but whose "Time's up" alert is still active. DeskClock keeps that alert as an
     * ongoing notification (or a full-screen notification) until the user stops the timer,
     * so it marks exactly the period in which the timer is still ringing.
     */
    public static boolean isExpiredTimer(StatusBarNotification sbn, boolean clockApp) {
        if (!clockApp || sbn == null) return false;
        Notification notification = sbn.getNotification();
        if (notification == null) return false;
        if (!sbn.isOngoing() && notification.fullScreenIntent == null) return false;
        if (isMetricCountdownExpired(notification.extras)) return true;
        TimerChronometer chronometer = findCountdownChronometer(notification);
        return chronometer != null && chronometer.started
                && chronometer.baseElapsedRealtime <= SystemClock.elapsedRealtime()
                        + EXPIRED_CHRONOMETER_GRACE_MS;
    }

    /**
     * Google Clock posts its timer as a MetricStyle notification: the posted notification has
     * no RemoteViews chronometer and does not set showChronometer, but the countdown zero time
     * is carried in the "android.metrics" extras. That same metadata is also present while the
     * timer runs (with a future zero time), so it distinguishes a finished countdown from a
     * running one. Paused countdowns use a paused duration instead of a zero time and are not
     * treated as expired.
     */
    private static boolean isMetricCountdownExpired(Bundle extras) {
        if (extras == null) return false;
        ArrayList<Bundle> metrics = extras.getParcelableArrayList("android.metrics", Bundle.class);
        if (metrics == null) return false;
        for (Bundle metric : metrics) {
            if (metric == null) continue;
            Bundle value = metric.getBundle("value");
            if (value == null || value.getInt("_type", -1) != 1
                    || !value.getBoolean("countDown", false)
                    || value.containsKey("pausedDuration")) {
                continue;
            }
            // One notification can describe several timers, so any countdown that already
            // reached zero means a timer is ringing.
            if (value.containsKey("zeroElapsedRealtime")
                    && value.getLong("zeroElapsedRealtime") <= SystemClock.elapsedRealtime()
                            + EXPIRED_CHRONOMETER_GRACE_MS) {
                return true;
            }
            if (value.containsKey("zeroTime")
                    && value.getLong("zeroTime") <= System.currentTimeMillis()
                            + EXPIRED_CHRONOMETER_GRACE_MS) {
                return true;
            }
        }
        return false;
    }

    /** All LEDs are either fully lit or dark while an expired timer is still alerting. */
    public static int[] expiredBlinkFrame(boolean on) {
        return on ? BLINK_ON_FRAME : GlyphMatrixUtils.EMPTY_FRAME;
    }

    public static int[] frameFor(StatusBarNotification sbn) {
        Notification notification = sbn.getNotification();
        Bundle extras = notification.extras;
        long remaining = countdownRemainingFromMetrics(extras);
        if (extras != null && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
                && extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
                && notification.when > 0 && remaining <= 0L) {
            remaining = notification.when - System.currentTimeMillis();
        }
        if (remaining <= 0L) {
            // Some clock apps (DeskClock, for example) put their countdown chronometer in
            // custom RemoteViews rather than in Notification.extras, so inspect those actions
            // when the extras do not describe a countdown.
            TimerChronometer chronometer = findCountdownChronometer(notification);
            if (chronometer == null) return null;
            remaining = chronometer.baseElapsedRealtime - SystemClock.elapsedRealtime();
        }
        if (remaining <= 0) return null;
        String key = sbn.getKey();
        long elapsedSincePost = Math.max(0L, System.currentTimeMillis() - sbn.getPostTime());
        long estimatedDuration = remaining + elapsedSincePost;
        long duration;
        synchronized (TIMER_DURATIONS) {
            TimerDuration state = TIMER_DURATIONS.get(key);
            if (state == null || estimatedDuration > state.duration
                    || remaining > state.lastRemaining + 1000L) {
                state = new TimerDuration(Math.max(estimatedDuration, remaining), remaining);
                TIMER_DURATIONS.put(key, state);
            } else {
                state.lastRemaining = remaining;
            }
            duration = state.duration;
        }
        float progress = 1f - Math.min(1f, (float) remaining / Math.max(1L, duration));
        return sandFillFrame(progress);
    }

    private static long countdownRemainingFromMetrics(Bundle extras) {
        if (extras == null) return 0L;
        ArrayList<Bundle> metrics = extras.getParcelableArrayList("android.metrics", Bundle.class);
        if (metrics == null) return 0L;
        long firstRunning = Long.MAX_VALUE;
        long firstPaused = Long.MAX_VALUE;
        for (Bundle metric : metrics) {
            if (metric == null) continue;
            Bundle value = metric.getBundle("value");
            if (value == null || value.getInt("_type", -1) != 1
                    || !value.getBoolean("countDown", false)) {
                continue;
            }
            if (value.containsKey("zeroElapsedRealtime")) {
                firstRunning = Math.min(firstRunning, value.getLong("zeroElapsedRealtime")
                        - SystemClock.elapsedRealtime());
            } else if (value.containsKey("zeroTime")) {
                firstRunning = Math.min(firstRunning,
                        value.getLong("zeroTime") - System.currentTimeMillis());
            } else if (value.containsKey("pausedDuration")) {
                firstPaused = Math.min(firstPaused, value.getLong("pausedDuration"));
            }
        }
        // A running timer outranks a paused one; among running timers the earliest to finish
        // owns the matrix until it is stopped.
        if (firstRunning != Long.MAX_VALUE) return firstRunning;
        return firstPaused == Long.MAX_VALUE ? 0L : firstPaused;
    }

    private static TimerChronometer findCountdownChronometer(Notification notification) {
        TimerChronometer found = inspectRemoteViews(notification.contentView);
        if (found != null) return found;
        found = inspectRemoteViews(notification.bigContentView);
        if (found != null) return found;
        return inspectRemoteViews(notification.headsUpContentView);
    }

    private static TimerChronometer inspectRemoteViews(RemoteViews viewsForSize) {
        if (viewsForSize == null) return null;
        try {
            Field actionsField = findField(viewsForSize.getClass(), "mActions");
            if (actionsField == null) return null;
            Object actionsValue = actionsField.get(viewsForSize);
            if (!(actionsValue instanceof Iterable)) return null;

            long base = -1L;
            boolean countDown = false;
            Boolean started = null;
            for (Object action : (Iterable<?>) actionsValue) {
                String method = readStringField(action, "mMethodName");
                if (method == null) continue;
                Object value = readField(action, "mValue");
                if ("setBase".equals(method) && value instanceof Number) {
                    base = ((Number) value).longValue();
                } else if ("setCountDown".equals(method) && value instanceof Boolean) {
                    countDown = (Boolean) value;
                } else if ("setStarted".equals(method) && value instanceof Boolean) {
                    started = (Boolean) value;
                }
            }
            if (base > 0 && countDown) {
                return new TimerChronometer(base, started == null || started);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Other notifications may contain RemoteViews actions we cannot inspect.
        }
        return null;
    }

    private static String readStringField(Object object, String name)
            throws ReflectiveOperationException {
        Object value = readField(object, name);
        return value instanceof String ? (String) value : null;
    }

    private static Object readField(Object object, String name)
            throws ReflectiveOperationException {
        if (object == null) return null;
        Field field = findField(object.getClass(), name);
        if (field == null) return null;
        return field.get(object);
    }

    private static Field findField(Class<?> type, String name) {
        String cacheKey = type.getName() + "#" + name;
        Field cached = FIELD_CACHE.get(cacheKey);
        if (cached != null) {
            return cached == MISSING_FIELD ? null : cached;
        }
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                FIELD_CACHE.put(cacheKey, field);
                return field;
            } catch (NoSuchFieldException ignored) {
                // Continue through RemoteViews action base classes.
            }
        }
        FIELD_CACHE.put(cacheKey, MISSING_FIELD);
        return null;
    }

    private static final class TimerChronometer {
        final long baseElapsedRealtime;
        final boolean started;

        TimerChronometer(long baseElapsedRealtime, boolean started) {
            this.baseElapsedRealtime = baseElapsedRealtime;
            this.started = started;
        }
    }

    private static final class TimerDuration {
        final long duration;
        long lastRemaining;

        TimerDuration(long duration, long lastRemaining) {
            this.duration = duration;
            this.lastRemaining = lastRemaining;
        }
    }

    private static int[] sandFillFrame(float progress) {
        int[] frame = GlyphMatrixUtils.allocateFrame();
        float amount = Math.max(0f, Math.min(1f, progress));
        int brightness = Constants.MAX_BRIGHTNESS_2047;
        float baseHeight = amount * Constants.MATRIX_GRID_SIZE;
        float heapHeight = 5f * 4f * amount * (1f - amount);
        float centerHeight = Math.min(Constants.MATRIX_GRID_SIZE,
                baseHeight + heapHeight);
        int surfaceY = Math.max(1, Constants.MATRIX_GRID_SIZE - (int) Math.ceil(centerHeight));

        // Build a broad heap with a short flat crest and straight outward slopes. The profile
        // spans the glyph width and avoids a curved bowl-shaped edge.
        float centerX = (Constants.MATRIX_GRID_SIZE - 1) / 2f;
        float crestHalfWidth = 4f;
        float slopeWidth = centerX - crestHalfWidth;
        for (int x = 0; x < Constants.MATRIX_GRID_SIZE; x++) {
            float distance = Math.abs(x - centerX);
            float profile = distance <= crestHalfWidth ? 1f
                    : 1f - 0.75f * ((distance - crestHalfWidth) / slopeWidth);
            float columnHeight = Math.min(Constants.MATRIX_GRID_SIZE,
                    baseHeight + heapHeight * profile);
            int fullRows = (int) columnHeight;
            int partial = Math.round(brightness * (columnHeight - fullRows));
            for (int y = Constants.MATRIX_GRID_SIZE - 1; y >= 0; y--) {
                int inset = Constants.ROW_OFFSETS[y];
                if (x < inset || x >= Constants.MATRIX_GRID_SIZE - inset) continue;
                int rowFromBottom = Constants.MATRIX_GRID_SIZE - 1 - y;
                if (rowFromBottom < fullRows) {
                    frame[y * Constants.MATRIX_GRID_SIZE + x] = brightness;
                } else if (rowFromBottom == fullRows && partial > 0) {
                    frame[y * Constants.MATRIX_GRID_SIZE + x] = partial;
                }
            }
        }

        // Separate moving grains pour from the top center toward the current heap.
        if (amount < 1f && surfaceY > 1) {
            int streamHeight = surfaceY - 1;
            long cycleDuration = 2000L;
            long cyclePhase = SystemClock.uptimeMillis() % cycleDuration;
            GlyphMatrixUtils.setPixel(frame, 12, 0, brightness / 2);
            for (int grain = 0; grain < 8; grain++) {
                long grainPhase = (cyclePhase + grain * cycleDuration / 8L)
                        % cycleDuration;
                float fallFraction = grainPhase / (float) cycleDuration;
                int y = 1 + Math.round((streamHeight - 1) * fallFraction);
                int sway = (int) ((grainPhase / 350L + grain) % 3L) - 1;
                int x = 12 + sway;
                GlyphMatrixUtils.setPixel(frame, x, y, grain == 0
                        ? brightness : brightness * 3 / 4);
                if (y + 1 < surfaceY && (grain & 1) == 0) {
                    GlyphMatrixUtils.setPixel(frame, x + (sway == 0 ? 1 : -sway), y + 1,
                            brightness / 3);
                }
            }
        }
        return frame;
    }
}
