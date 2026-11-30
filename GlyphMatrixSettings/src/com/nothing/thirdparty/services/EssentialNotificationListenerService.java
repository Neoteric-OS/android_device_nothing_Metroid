/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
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

import java.util.HashSet;
import java.util.Set;

/** Keeps a small matrix indicator lit while selected apps have active alerts. */
public class EssentialNotificationListenerService extends NotificationListenerService {
    private static final String TAG = "GlyphEssentialNotifs";
    public static final String PREF_ENABLED = Constants.ESSENTIAL_NOTIFICATIONS_ENABLED;
    public static final String PREF_ESSENTIAL_APPS = Constants.ESSENTIAL_NOTIFICATION_APPS;
    public static final String PREF_ICON_OVERRIDE_PREFIX = Constants.ESSENTIAL_NOTIFICATION_ICON_APP_PREFIX;
    private static volatile EssentialNotificationListenerService sInstance;

    public static void refresh(Context context) {
        EssentialNotificationListenerService service = sInstance;
        if (service != null) service.refreshActiveNotifications();
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        sInstance = this;
        if (GlyphService.getInstance() == null) {
            try {
                startService(new Intent(this, GlyphService.class));
            } catch (Exception e) {
                Log.w(TAG, "Unable to start GlyphService on listener connect", e);
            }
        }
        refreshActiveNotifications();
    }

    @Override
    public void onListenerDisconnected() {
        sInstance = null;
        GlyphService glyph = GlyphService.getInstance();
        if (glyph != null) glyph.setEssentialNotificationActive(false);
        super.onListenerDisconnected();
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
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        refreshActiveNotifications(sbn == null ? null : sbn.getKey());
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
