/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.utils.ColorUtils;
import com.nothing.thirdparty.utils.EssentialNotificationIcons;
import com.nothing.thirdparty.utils.GlyphAnimationAssets;
import com.nothing.thirdparty.utils.GlyphMatrixUtils;
import com.nothing.thirdparty.utils.GlyphProgressNotificationRenderer;
import com.nothing.thirdparty.utils.GlyphTimerForegroundReader;
import com.nothing.thirdparty.utils.GlyphTimerNotificationRenderer;

import java.util.HashSet;
import java.util.Set;

/** Keeps a small matrix indicator lit while selected apps have active alerts. */
public class GlyphNotificationService
        extends NotificationListenerService {
    private static final String TAG = "GlyphEssentialNotifs";
    public static final String PREF_ENABLED = Constants.ESSENTIAL_NOTIFICATIONS_ENABLED;
    public static final String PREF_ESSENTIAL_APPS = Constants.ESSENTIAL_NOTIFICATION_APPS;
    public static final String PREF_ICON_OVERRIDE_PREFIX = Constants.ESSENTIAL_NOTIFICATION_ICON_APP_PREFIX;
    private static volatile GlyphNotificationService sInstance;
    private final Handler mLiveUpdateHandler = new Handler(Looper.getMainLooper());
    private GlyphTimerForegroundReader mTimerForegroundReader;
    private boolean mListenerConnected;
    private boolean mDestroying;
    private final Runnable mRegistrationRetry = this::registerWithSystem;
    private static final long LIVE_UPDATE_INTERVAL_MS = 1000;
    private static final long TIMER_FRAME_INTERVAL_MS = 250;

    private final Runnable mLiveUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            refreshLiveNotification();
            boolean foregroundTimer = GlyphTimerNotificationRenderer.hasForegroundProgress();
            // Keep rendering while the foreground reader is tracking a timer even if the
            // notification listener is briefly disconnected.
            if (!mListenerConnected && !foregroundTimer) return;
            long interval = foregroundTimer ? TIMER_FRAME_INTERVAL_MS : LIVE_UPDATE_INTERVAL_MS;
            mLiveUpdateHandler.postDelayed(this, interval);
        }
    };

    public static void refresh(Context context) {
        GlyphNotificationService service = sInstance;
        if (service != null) {
            service.refreshActiveNotifications();
            service.refreshLiveNotification();
        } else {
            try {
                context.startService(new Intent(context,
                        GlyphNotificationService.class));
            } catch (Exception e) {
                Log.w(TAG, "Unable to start direct notification listener service", e);
            }
        }
    }

    /** Requests an immediate live-frame refresh after the foreground timer reader updates. */
    public static void refreshLiveFrame() {
        GlyphNotificationService service = sInstance;
        if (service == null) return;
        service.mLiveUpdateHandler.removeCallbacks(service.mLiveUpdateRunnable);
        service.mLiveUpdateHandler.post(service.mLiveUpdateRunnable);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        mTimerForegroundReader = new GlyphTimerForegroundReader(this);
        mTimerForegroundReader.start();
        registerWithSystem();
    }

    private void registerWithSystem() {
        if (mDestroying) return;
        try {
            registerAsSystemService(this,
                    new ComponentName(this, GlyphNotificationService.class),
                    UserHandle.USER_ALL);
        } catch (RemoteException | SecurityException e) {
            Log.w(TAG, "Unable to register directly with NotificationManagerService", e);
            mLiveUpdateHandler.removeCallbacks(mRegistrationRetry);
            mLiveUpdateHandler.postDelayed(mRegistrationRetry, 5000L);
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        sInstance = this;
        mListenerConnected = true;
        if (GlyphService.getInstance() == null) {
            try {
                startService(new Intent(this, GlyphService.class));
            } catch (Exception e) {
                Log.w(TAG, "Unable to start GlyphService on listener connect", e);
            }
        }
        refreshActiveNotifications();
        mLiveUpdateHandler.removeCallbacks(mLiveUpdateRunnable);
        mLiveUpdateHandler.post(mLiveUpdateRunnable);
    }

    @Override
    public void onListenerDisconnected() {
        // Keep sInstance and the live loop available: the foreground reader does not depend on
        // notification access and may still be tracking a timer that has no notification yet.
        mListenerConnected = false;
        mLiveUpdateHandler.removeCallbacks(mLiveUpdateRunnable);
        boolean foregroundTimer = GlyphTimerNotificationRenderer.hasForegroundProgress();
        GlyphService glyph = GlyphService.getInstance();
        if (glyph != null) {
            glyph.setEssentialNotificationActive(false);
            if (!foregroundTimer) glyph.setLiveNotificationFrame(null);
        }
        super.onListenerDisconnected();
        if (foregroundTimer) mLiveUpdateHandler.post(mLiveUpdateRunnable);
        if (!mDestroying) {
            mLiveUpdateHandler.removeCallbacks(mRegistrationRetry);
            mLiveUpdateHandler.postDelayed(mRegistrationRetry, 5000L);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        mDestroying = true;
        mListenerConnected = false;
        mLiveUpdateHandler.removeCallbacks(mRegistrationRetry);
        mLiveUpdateHandler.removeCallbacks(mLiveUpdateRunnable);
        if (mTimerForegroundReader != null) {
            mTimerForegroundReader.stop();
            mTimerForegroundReader = null;
        }
        sInstance = null;
        try {
            unregisterAsSystemService();
        } catch (RemoteException | SecurityException e) {
            Log.w(TAG, "Unable to unregister from NotificationManagerService", e);
        }
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) != 1) {
            return;
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        String pkg = sbn.getPackageName();
        boolean appAllowed;
        if (prefs.contains(Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS)) {
            Set<String> excludedApps = new HashSet<>(prefs.getStringSet(
                    Constants.NOTIFICATION_ANIMATION_EXCLUDED_APPS, java.util.Collections.emptySet()));
            appAllowed = !excludedApps.contains(pkg);
        } else if (prefs.contains(Constants.NOTIFICATION_ANIMATION_APPS)) {
            Set<String> allowedApps = new HashSet<>(prefs.getStringSet(
                    Constants.NOTIFICATION_ANIMATION_APPS, java.util.Collections.emptySet()));
            appAllowed = allowedApps.contains(pkg);
        } else {
            appAllowed = true;
        }
        if (prefs.getBoolean(Constants.NOTIFICATION_ANIMATIONS_ENABLED, true)
                && appAllowed
                && !sbn.isOngoing() && (sbn.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) == 0
                && isImportant(sbn)) {
            GlyphService glyph = GlyphService.getInstance();
            if (glyph == null) {
                try {
                    startService(new Intent(this, GlyphService.class));
                } catch (Exception ignored) {}
                glyph = GlyphService.getInstance();
            }
            if (glyph != null) {
                String animation = prefs.getString(Constants.NOTIFICATION_ANIMATION, Constants.DEFAULT_NOTIFICATION_ANIMATION);
                int[][] frames = animation.startsWith(Constants.PREFIX_NOTIF)
                        ? GlyphAnimationAssets.load(this, animation) : null;
                // Normal notifications play animation but don't leave an icon.
                // Essential notifications will set the icon via setEssentialNotificationState.
                glyph.playNotificationAnimation(frames, null);
            }
        }
        refreshActiveNotifications();
        refreshLiveNotification();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        refreshActiveNotifications(sbn == null ? null : sbn.getKey());
        refreshLiveNotification();
    }

    private void refreshLiveNotification() {
        GlyphService glyph = GlyphService.getInstance();
        if (Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) != 1) {
            GlyphTimerNotificationRenderer.clearForegroundProgress();
            if (glyph != null) glyph.setLiveNotificationFrame(null);
            return;
        }
        if (glyph == null) {
            try {
                startService(new Intent(this, GlyphService.class));
            } catch (Exception e) {
                Log.w(TAG, "Unable to start GlyphService for a live timer", e);
            }
            glyph = GlyphService.getInstance();
            if (glyph == null) return;
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        boolean timerEnabled = Settings.Secure.getInt(getContentResolver(),
                Constants.TIMER_ENABLED, 1) == 1;
        boolean progressEnabled = prefs.getBoolean(Constants.PROGRESS_ENABLED, true);
        if (!timerEnabled) GlyphTimerNotificationRenderer.clearForegroundProgress();
        if (!timerEnabled && !progressEnabled) {
            glyph.setLiveNotificationFrame(null);
            return;
        }
        int[] frame = null;
        try {
            if (timerEnabled) {
                // The foreground reader tracks a timer before the clock app posts its
                // notification, which it only does after going to the background.
                frame = GlyphTimerNotificationRenderer.foregroundProgressFrame();
            }
            StatusBarNotification[] active = frame == null ? getActiveNotifications() : null;
            if (frame == null && active != null) {
                // A timer has a dedicated Glyph shape and takes priority over generic progress.
                if (timerEnabled) {
                    for (StatusBarNotification sbn : active) {
                        frame = GlyphTimerNotificationRenderer.frameFor(sbn);
                        if (frame != null) break;
                    }
                }
                if (frame == null && progressEnabled) {
                    for (StatusBarNotification sbn : active) {
                        if (!sbn.isOngoing()) continue;
                        frame = GlyphProgressNotificationRenderer.frameFor(sbn);
                        if (frame != null) break;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not inspect live notification progress", e);
        }
        glyph.setLiveNotificationFrame(frame);
    }

    private void refreshActiveNotifications() {
        refreshActiveNotifications(null);
    }

    private void refreshActiveNotifications(String removedKey) {
        boolean active = false;
        int[] essentialFrame = null;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        if (prefs.getBoolean(PREF_ENABLED, false)) {
            Set<String> selected = new HashSet<>(prefs.getStringSet(PREF_ESSENTIAL_APPS,
                    java.util.Collections.emptySet()));
            if (!selected.isEmpty()) {
                try {
                    StatusBarNotification[] notifications = getActiveNotifications();
                    if (notifications != null) {
                        for (StatusBarNotification sbn : notifications) {
                            if (removedKey != null && removedKey.equals(sbn.getKey())) {
                                continue;
                            }
                            Notification notification = sbn.getNotification();
                            if (!selected.contains(sbn.getPackageName()) || sbn.isOngoing()
                                    || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
                                continue;
                            }
                            if (isImportant(sbn)) {
                                active = true;
                                essentialFrame = notificationFrame(sbn, prefs);
                                break;
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Could not inspect active notifications", e);
                }
            }
        }
        GlyphService glyph = GlyphService.getInstance();
        if (glyph != null) {
            glyph.setEssentialNotificationState(active, essentialFrame);
        }
    }

    private int[] notificationFrame(StatusBarNotification sbn, SharedPreferences prefs) {
        String icon = prefs.getString(PREF_ICON_OVERRIDE_PREFIX + sbn.getPackageName(), null);
        if (icon == null) {
            icon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                    prefs.getString(Constants.NOTIFICATION_ICON, Constants.DEFAULT_NOTIFICATION_ICON));
        }
        if (icon.startsWith(EssentialNotificationIcons.VALUE_PREFIX)) {
            int[] imported = EssentialNotificationIcons.loadFrame(this, icon);
            if (imported != null) return imported;
        }
        if (Constants.DEFAULT_NOTIFICATION_ICON.equals(icon)) {
            try {
                Icon smallIcon = sbn.getNotification().getSmallIcon();
                Drawable drawable = smallIcon != null ? smallIcon.loadDrawable(this) : null;
                if (drawable == null) drawable = getPackageManager().getApplicationIcon(sbn.getPackageName());
                if (drawable != null) {
                    int[] rendered = ColorUtils.drawableToMatrixFrame(drawable, this);
                    if (ColorUtils.getMaxValue(rendered) > 0) return rendered;
                }
            } catch (Exception e) {
                Log.w(TAG, "Unable to load notification icon for " + sbn.getPackageName(), e);
            }
        }
        if (icon.startsWith(Constants.PREFIX_NOTIF_ICON)) {
            int resource = getResources().getIdentifier(icon, "drawable", getPackageName());
            if (resource != 0) {
                try { return GlyphAnimationAssets.drawableMatrixFrame(getDrawable(resource)); }
                catch (Exception e) { Log.w(TAG, "Unable to load stock notification icon " + icon, e); }
            }
        }
        int[] frame = GlyphMatrixUtils.allocateFrame();
        if (Constants.NOTIFICATION_ICON_MESSAGE.equals(icon)) {
            GlyphMatrixUtils.drawHorizontalLine(frame, 8, 7, 17, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawHorizontalLine(frame, 16, 7, 17, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawVerticalLine(frame, 7, 8, 16, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawVerticalLine(frame, 17, 8, 16, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 10, 12, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 12, 12, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 14, 12, Constants.MAX_BRIGHTNESS_4095);
        } else if (Constants.NOTIFICATION_ICON_DOT.equals(icon)) {
            GlyphMatrixUtils.fillRect(frame, 10, 10, 5, 5, Constants.MAX_BRIGHTNESS_4095);
        } else {
            GlyphMatrixUtils.drawHorizontalLine(frame, 9, 9, 15, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawHorizontalLine(frame, 15, 9, 15, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawVerticalLine(frame, 8, 10, 14, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.drawVerticalLine(frame, 16, 10, 14, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 7, 12, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 17, 12, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 12, 17, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 10, 18, Constants.MAX_BRIGHTNESS_4095);
            GlyphMatrixUtils.setPixel(frame, 14, 18, Constants.MAX_BRIGHTNESS_4095);
        }
        return frame;
    }

    private boolean isImportant(StatusBarNotification sbn) {
        NotificationManager systemManager = getSystemService(NotificationManager.class);
        int filter = systemManager == null ? NotificationManager.INTERRUPTION_FILTER_ALL
                : systemManager.getCurrentInterruptionFilter();
        RankingMap rankingMap = getCurrentRanking();
        if (rankingMap != null) {
            Ranking ranking = new Ranking();
            if (rankingMap.getRanking(sbn.getKey(), ranking)) {
                NotificationChannel channel = ranking.getChannel();
                boolean bypassesDnd = channel != null && channel.canBypassDnd();
                boolean allowedByDnd = filter == NotificationManager.INTERRUPTION_FILTER_ALL
                        || (filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY && bypassesDnd);
                return ranking.getImportance() >= NotificationManager.IMPORTANCE_DEFAULT && allowedByDnd;
            }
        }
        if (sbn.getNotification().getChannelId() == null) {
            return filter == NotificationManager.INTERRUPTION_FILTER_ALL;
        }
        try {
            Context packageContext = createPackageContext(sbn.getPackageName(), 0);
            NotificationManager manager = packageContext.getSystemService(NotificationManager.class);
            if (manager == null) return true;
            NotificationChannel channel = manager.getNotificationChannel(sbn.getNotification().getChannelId());
            if (channel == null) return true;
            boolean bypassesDnd = channel.canBypassDnd();
            boolean allowedByDnd = filter == NotificationManager.INTERRUPTION_FILTER_ALL
                    || (filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY && bypassesDnd);
            return channel.getImportance() >= NotificationManager.IMPORTANCE_DEFAULT && allowedByDnd;
        } catch (Exception e) {
            return true;
        }
    }
}
