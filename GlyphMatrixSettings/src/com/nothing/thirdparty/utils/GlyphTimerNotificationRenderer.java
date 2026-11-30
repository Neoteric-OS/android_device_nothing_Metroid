/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

import android.app.Notification;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.widget.RemoteViews;

import com.nothing.thirdparty.constants.Constants;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds the full-matrix hourglass frame for active countdowns.
 */
public final class GlyphTimerNotificationRenderer {
    private static final Map<String, TimerDuration> TIMER_DURATIONS = new HashMap<>();
    private static volatile float sForegroundProgress = -1f;
    private static volatile long sForegroundProgressUpdatedAt;
    private static final long FOREGROUND_PROGRESS_TIMEOUT_MS = 1000L;

    private GlyphTimerNotificationRenderer() {}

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
            // DeskClock puts its countdown chronometer in custom RemoteViews rather than in
            // Notification.extras. Google Clock also sets the countdown on a custom RemoteViews
            // chronometer, so inspect those actions when the notification timestamp is absent or
            // stale.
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
        for (Bundle metric : metrics) {
            if (metric == null) continue;
            Bundle value = metric.getBundle("value");
            if (value == null || value.getInt("_type", -1) != 1
                    || !value.getBoolean("countDown", false)) {
                continue;
            }
            if (value.containsKey("zeroElapsedRealtime")) {
                return value.getLong("zeroElapsedRealtime") - SystemClock.elapsedRealtime();
            }
            if (value.containsKey("zeroTime")) {
                return value.getLong("zeroTime") - System.currentTimeMillis();
            }
            if (value.containsKey("pausedDuration")) {
                return value.getLong("pausedDuration");
            }
        }
        return 0L;
    }

    private static TimerChronometer findCountdownChronometer(Notification notification) {
        RemoteViews[] views = {notification.contentView, notification.bigContentView,
                notification.headsUpContentView};
        for (RemoteViews viewsForSize : views) {
            if (viewsForSize == null) continue;
            try {
                Field actionsField = findField(viewsForSize.getClass(), "mActions");
                if (actionsField == null) continue;
                actionsField.setAccessible(true);
                Object actionsValue = actionsField.get(viewsForSize);
                if (!(actionsValue instanceof Iterable)) continue;

                long base = -1L;
                boolean countDown = false;
                for (Object action : (Iterable<?>) actionsValue) {
                    String method = readStringField(action, "mMethodName");
                    if (method == null) continue;
                    Object value = readField(action, "mValue");
                    if ("setBase".equals(method) && value instanceof Number) {
                        base = ((Number) value).longValue();
                    } else if ("setCountDown".equals(method) && value instanceof Boolean) {
                        countDown = (Boolean) value;
                    }
                }
                if (base > 0 && countDown) return new TimerChronometer(base);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Other notifications may contain RemoteViews actions we cannot inspect.
            }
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
        field.setAccessible(true);
        return field.get(object);
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Continue through RemoteViews action base classes.
            }
        }
        return null;
    }

    private static final class TimerChronometer {
        final long baseElapsedRealtime;

        TimerChronometer(long baseElapsedRealtime) {
            this.baseElapsedRealtime = baseElapsedRealtime;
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
