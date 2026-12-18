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
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.ColorUtils;
import com.nothing.thirdparty.assets.EssentialNotificationIcons;
import com.nothing.thirdparty.assets.GlyphAnimationAssets;
import com.nothing.thirdparty.assets.GlyphComposerFile;
import com.nothing.thirdparty.manager.AnimationOverridesStore;
import com.nothing.thirdparty.manager.ContactAnimationMatcher;
import com.nothing.thirdparty.notifications.GlyphProgressNotificationRenderer;
import com.nothing.thirdparty.notifications.GlyphTimerForegroundReader;
import com.nothing.thirdparty.notifications.GlyphTimerNotificationRenderer;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Keeps a small matrix indicator lit while selected apps have active alerts. */
public class GlyphNotificationService
        extends NotificationListenerService {
    private static final String TAG = "GlyphEssentialNotifs";
    private static final String PREF_ENABLED = Constants.ESSENTIAL_NOTIFICATIONS_ENABLED;
    public static final String PREF_ESSENTIAL_APPS = Constants.ESSENTIAL_NOTIFICATION_APPS;
    public static final String PREF_ICON_OVERRIDE_PREFIX = Constants.ESSENTIAL_NOTIFICATION_ICON_APP_PREFIX;
    private static volatile GlyphNotificationService sInstance;
    private final Handler mLiveUpdateHandler = new Handler(Looper.getMainLooper());
    private final Map<String, int[]> mStockIconCache = new HashMap<>();
    private final Ranking mScratchRanking = new Ranking();
    private NotificationManager mSystemNotificationManager;
    private GlyphTimerForegroundReader mTimerForegroundReader;
    private ContactAnimationMatcher mContactMatcher;
    private boolean mListenerConnected;
    private volatile boolean mDestroying;
    private final Runnable mRegistrationRetry = this::registerWithSystem;
    private static final long LIVE_UPDATE_INTERVAL_MS = 1000;
    // Cadence for detecting that a timer started or stopped alerting. The blink itself is
    // scheduled separately so this scan cannot alter the visible ON/OFF timing.
    private static final long TIMER_SCAN_INTERVAL_MS = 250;

    // The blink runs on its own thread with absolute deadlines so the notification scan
    // (which can take a variable amount of time) never stretches or squeezes an interval.
    private final Object mBlinkLock = new Object();
    private HandlerThread mBlinkThread;
    private Handler mBlinkHandler;
    private boolean mBlinkActive;
    private boolean mBlinkOn;
    private long mNextBlinkDeadlineMs;
    private BlinkTick mBlinkTick;

    /**
     * One scheduled ON/OFF frame. A new instance is created for each alert so a tick that is
     * already executing when the alert stops cannot restart the schedule.
     */
    private final class BlinkTick implements Runnable {
        @Override
        public void run() {
            synchronized (mBlinkLock) {
                if (!mBlinkActive || mDestroying || mBlinkTick != this) return;
                GlyphService glyph = GlyphService.getInstance();
                if (glyph != null) {
                    glyph.setLiveNotificationFrame(
                            GlyphTimerNotificationRenderer.expiredBlinkFrame(mBlinkOn));
                }
                mBlinkOn = !mBlinkOn;
                long now = SystemClock.uptimeMillis();
                long next;
                if (mNextBlinkDeadlineMs == 0L) {
                    // First frame: hold it for a full half period before the first toggle.
                    next = now + GlyphTimerNotificationRenderer.BLINK_HALF_PERIOD_MS;
                } else {
                    next = mNextBlinkDeadlineMs
                            + GlyphTimerNotificationRenderer.BLINK_HALF_PERIOD_MS;
                    while (next <= now) {
                        next += GlyphTimerNotificationRenderer.BLINK_HALF_PERIOD_MS;
                    }
                }
                mNextBlinkDeadlineMs = next;
                Handler handler = mBlinkHandler;
                if (handler != null) handler.postAtTime(this, next);
            }
        }
    }

    private final Runnable mLiveUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            boolean hasActiveLiveFrame = refreshLiveNotification(null);
            boolean foregroundTimer = GlyphTimerNotificationRenderer.hasForegroundProgress();
            boolean expiredTimer = GlyphTimerNotificationRenderer.hasExpiredTimer();
            // Only keep polling while a live timer/progress or expired timer alert is active;
            // notification posts/removals and foreground reader updates re-trigger directly.
            if (!hasActiveLiveFrame && !foregroundTimer && !expiredTimer) return;
            if (!mListenerConnected && !foregroundTimer && !expiredTimer) return;
            long interval = (foregroundTimer || expiredTimer)
                    ? TIMER_SCAN_INTERVAL_MS : LIVE_UPDATE_INTERVAL_MS;
            mLiveUpdateHandler.postDelayed(this, interval);
        }
    };

    public static void refresh(Context context) {
        GlyphNotificationService service = sInstance;
        if (service != null) {
            service.refreshAll(null);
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
        mSystemNotificationManager = getSystemService(NotificationManager.class);
        mTimerForegroundReader = new GlyphTimerForegroundReader(this);
        mTimerForegroundReader.start();
        mContactMatcher = new ContactAnimationMatcher(this);
        mContactMatcher.setOnCacheUpdatedListener(() -> {
            if (!mDestroying && mListenerConnected) {
                refreshActiveNotifications();
            }
        });
        mContactMatcher.start();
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
        // Without listener access the alert's dismissal can no longer be observed, so stop
        // blinking rather than risk an endless blink.
        stopTimerBlink();
        GlyphTimerNotificationRenderer.setExpiredTimerActive(false);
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
        stopTimerBlink();
        HandlerThread blinkThread;
        synchronized (mBlinkLock) {
            blinkThread = mBlinkThread;
            mBlinkThread = null;
            mBlinkHandler = null;
        }
        if (blinkThread != null) blinkThread.quitSafely();
        GlyphTimerNotificationRenderer.setExpiredTimerActive(false);
        if (mTimerForegroundReader != null) {
            mTimerForegroundReader.stop();
            mTimerForegroundReader = null;
        }
        if (mContactMatcher != null) {
            mContactMatcher.stop();
            mContactMatcher = null;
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
        boolean appAllowed = AnimationOverridesStore.isAppEnabledForNotificationAnimations(prefs, pkg);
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
                String animation = resolveNotificationAnimation(sbn, pkg, prefs);
                int[][] frames = null;
                int[] frameDelaysUs = null;
                if (animation.startsWith(Constants.PREFIX_NOTIF)) {
                    frames = GlyphAnimationAssets.load(this, animation);
                } else if (GlyphComposerFile.isComposerStyle(animation)) {
                    GlyphComposerFile.MatrixAnimation ma = GlyphComposerFile.readMatrixAnimation(this, animation, 7200);
                    if (ma != null && ma.frameCount() > 0) {
                        frames = ma.frames;
                        frameDelaysUs = ma.frameDelaysUs;
                    }
                }
                // Normal notifications play animation but don't leave an icon.
                // Essential notifications will set the icon via setEssentialNotificationState.
                glyph.playNotificationAnimation(frames, frameDelaysUs, null);
            }
        }
        refreshAll(null);
    }

    /**
     * Resolves the notification animation in specificity order:
     * 1. Per-contact notification animation override
     * 2. Per-app notification animation override
     * 3. Global default notification animation
     */
    private String resolveNotificationAnimation(StatusBarNotification sbn, String pkg,
            SharedPreferences prefs) {
        if (mContactMatcher != null) {
            String contactAnim = mContactMatcher.matchNotificationAnimation(sbn);
            if (AnimationOverridesStore.isAnimationUsable(this, contactAnim)) {
                return contactAnim;
            }
        }
        String appAnim = AnimationOverridesStore.getAppNotificationAnimation(prefs, pkg);
        if (AnimationOverridesStore.isAnimationUsable(this, appAnim)) {
            return appAnim;
        }
        String globalAnim = prefs.getString(Constants.NOTIFICATION_ANIMATION,
                Constants.DEFAULT_NOTIFICATION_ANIMATION);
        return AnimationOverridesStore.isAnimationUsable(this, globalAnim)
                ? globalAnim : Constants.DEFAULT_NOTIFICATION_ANIMATION;
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn != null) {
            GlyphTimerNotificationRenderer.removeTrackedNotification(sbn.getKey());
        }
        refreshAll(sbn == null ? null : sbn.getKey());
    }

    private void refreshAll(String removedKey) {
        StatusBarNotification[] active = null;
        if (mListenerConnected) {
            try {
                active = getActiveNotifications();
            } catch (Exception e) {
                Log.w(TAG, "Could not inspect active notifications", e);
            }
        }
        refreshActiveNotifications(removedKey, active);
        boolean hasLive = refreshLiveNotification(active);
        if (hasLive || GlyphTimerNotificationRenderer.hasForegroundProgress()
                || GlyphTimerNotificationRenderer.hasExpiredTimer()) {
            mLiveUpdateHandler.removeCallbacks(mLiveUpdateRunnable);
            long interval = (GlyphTimerNotificationRenderer.hasForegroundProgress()
                    || GlyphTimerNotificationRenderer.hasExpiredTimer())
                    ? TIMER_SCAN_INTERVAL_MS : LIVE_UPDATE_INTERVAL_MS;
            mLiveUpdateHandler.postDelayed(mLiveUpdateRunnable, interval);
        }
    }

    private void startTimerBlink() {
        synchronized (mBlinkLock) {
            if (mBlinkActive || mDestroying) return;
            if (mBlinkThread == null) {
                mBlinkThread = new HandlerThread("GlyphTimerBlink", Process.THREAD_PRIORITY_FOREGROUND);
                mBlinkThread.start();
                mBlinkHandler = new Handler(mBlinkThread.getLooper());
            }
            Handler handler = mBlinkHandler;
            if (handler == null) return;
            mBlinkActive = true;
            mBlinkOn = true;
            mNextBlinkDeadlineMs = 0L;
            BlinkTick tick = new BlinkTick();
            BlinkTick previous = mBlinkTick;
            mBlinkTick = tick;
            if (previous != null) handler.removeCallbacks(previous);
            handler.post(tick);
        }
    }

    private void stopTimerBlink() {
        synchronized (mBlinkLock) {
            mBlinkActive = false;
            BlinkTick tick = mBlinkTick;
            mBlinkTick = null;
            Handler handler = mBlinkHandler;
            if (handler != null && tick != null) handler.removeCallbacks(tick);
        }
    }

    private boolean refreshLiveNotification(StatusBarNotification[] cachedActive) {
        GlyphService glyph = GlyphService.getInstance();
        if (Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) != 1) {
            stopTimerBlink();
            GlyphTimerNotificationRenderer.clearForegroundProgress();
            GlyphTimerNotificationRenderer.setExpiredTimerActive(false);
            if (glyph != null) glyph.setLiveNotificationFrame(null);
            return false;
        }
        if (glyph == null) {
            try {
                startService(new Intent(this, GlyphService.class));
            } catch (Exception e) {
                Log.w(TAG, "Unable to start GlyphService for a live timer", e);
            }
            glyph = GlyphService.getInstance();
            if (glyph == null) {
                stopTimerBlink();
                GlyphTimerNotificationRenderer.setExpiredTimerActive(false);
                return false;
            }
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        int timerDefault = getResources().getBoolean(R.bool.default_glyph_timer_enabled) ? 1 : 0;
        boolean timerEnabled = Settings.Secure.getInt(getContentResolver(),
                Constants.TIMER_ENABLED, timerDefault) == 1;
        boolean progressEnabled = prefs.getBoolean(Constants.PROGRESS_ENABLED, true);
        if (!timerEnabled) GlyphTimerNotificationRenderer.clearForegroundProgress();
        if (!timerEnabled && !progressEnabled) {
            stopTimerBlink();
            GlyphTimerNotificationRenderer.setExpiredTimerActive(false);
            glyph.setLiveNotificationFrame(null);
            return false;
        }
        int[] frame = null;
        boolean expiredTimer = false;
        try {
            StatusBarNotification[] active = cachedActive != null ? cachedActive
                    : (mListenerConnected ? getActiveNotifications() : null);
            if (timerEnabled) {
                // A clock app keeps an ongoing "Time's up" notification while its timer is
                // still ringing. Blink every LED for as long as that alert is present.
                if (active != null) {
                    for (StatusBarNotification sbn : active) {
                        if (GlyphTimerNotificationRenderer.isExpiredTimer(sbn,
                                GlyphTimerForegroundReader.isClockPackage(this,
                                        sbn.getPackageName()))) {
                            expiredTimer = true;
                            break;
                        }
                    }
                }
                if (!expiredTimer) {
                    // The foreground reader tracks a timer before the clock app posts its
                    // notification, which it only does after going to the background.
                    frame = GlyphTimerNotificationRenderer.foregroundProgressFrame();
                }
            }
            if (!expiredTimer && frame == null && active != null) {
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
        GlyphTimerNotificationRenderer.setExpiredTimerActive(expiredTimer);
        if (expiredTimer) {
            // The blink runnable owns the frame while the alert rings; the scan above only
            // decides when the alert starts and stops.
            startTimerBlink();
            return true;
        } else {
            stopTimerBlink();
            glyph.setLiveNotificationFrame(frame);
            return frame != null;
        }
    }

    private void refreshActiveNotifications() {
        StatusBarNotification[] active = null;
        if (mListenerConnected) {
            try {
                active = getActiveNotifications();
            } catch (Exception e) {
                Log.w(TAG, "Could not inspect active notifications", e);
            }
        }
        refreshActiveNotifications(null, active);
    }

    private void refreshActiveNotifications(String removedKey, StatusBarNotification[] notifications) {
        boolean active = false;
        int[] essentialFrame = null;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        if (prefs.getBoolean(PREF_ENABLED, false) && notifications != null) {
            Set<String> selected = prefs.getStringSet(PREF_ESSENTIAL_APPS, Collections.emptySet());
            boolean hasApps = selected != null && !selected.isEmpty();
            boolean hasContacts = AnimationOverridesStore.hasAnyEssentialIconContacts(prefs);
            if (hasApps || hasContacts) {
                for (StatusBarNotification sbn : notifications) {
                    if (removedKey != null && removedKey.equals(sbn.getKey())) {
                        continue;
                    }
                    Notification notification = sbn.getNotification();
                    if (sbn.isOngoing()
                            || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
                        continue;
                    }
                    String contactIcon = (hasContacts && mContactMatcher != null)
                            ? mContactMatcher.matchEssentialIcon(sbn) : null;
                    boolean appSelected = hasApps && selected.contains(sbn.getPackageName());
                    if (contactIcon == null && !appSelected) {
                        continue;
                    }
                    if (isImportant(sbn)) {
                        active = true;
                        essentialFrame = notificationFrame(sbn, prefs, contactIcon);
                        break;
                    }
                }
            }
        }
        GlyphService glyph = GlyphService.getInstance();
        if (glyph != null) {
            glyph.setEssentialNotificationState(active, essentialFrame);
        }
    }

    private int[] notificationFrame(StatusBarNotification sbn, SharedPreferences prefs,
            String contactIcon) {
        String icon = contactIcon;
        if (icon == null) {
            icon = prefs.getString(PREF_ICON_OVERRIDE_PREFIX + sbn.getPackageName(), null);
        }
        if (icon == null) {
            icon = prefs.getString(Constants.ESSENTIAL_NOTIFICATION_ICON,
                    prefs.getString(Constants.NOTIFICATION_ICON, Constants.DEFAULT_NOTIFICATION_ICON));
        }
        if (Constants.DEFAULT_NOTIFICATION_ICON.equals(icon)) {
            try {
                Icon smallIcon = sbn.getNotification().getSmallIcon();
                Drawable drawable = smallIcon != null ? smallIcon.loadDrawable(this) : null;
                if (drawable == null) drawable = getPackageManager().getApplicationIcon(sbn.getPackageName());
                if (drawable != null) {
                    int[] rendered = ColorUtils.drawableToMatrixFrame(drawable);
                    if (ColorUtils.getMaxValue(rendered) > 0) return rendered;
                }
            } catch (Exception e) {
                Log.w(TAG, "Unable to load notification icon for " + sbn.getPackageName(), e);
            }
        }
        if (icon != null && icon.startsWith(Constants.PREFIX_NOTIF_ICON)) {
            int[] cached = mStockIconCache.get(icon);
            if (cached != null) return cached;
            int[] built = EssentialNotificationIcons.buildFallbackOrStockFrame(this, icon);
            mStockIconCache.put(icon, built);
            return built;
        }
        return EssentialNotificationIcons.buildFallbackOrStockFrame(this, icon);
    }

    private boolean isImportant(StatusBarNotification sbn) {
        int filter = mSystemNotificationManager == null ? NotificationManager.INTERRUPTION_FILTER_ALL
                : mSystemNotificationManager.getCurrentInterruptionFilter();
        RankingMap rankingMap = getCurrentRanking();
        if (rankingMap != null) {
            if (rankingMap.getRanking(sbn.getKey(), mScratchRanking)) {
                NotificationChannel channel = mScratchRanking.getChannel();
                boolean bypassesDnd = channel != null && channel.canBypassDnd();
                boolean allowedByDnd = filter == NotificationManager.INTERRUPTION_FILTER_ALL
                        || (filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY && bypassesDnd);
                return mScratchRanking.getImportance() >= NotificationManager.IMPORTANCE_DEFAULT && allowedByDnd;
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
