/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.ui;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;
import androidx.preference.SwitchPreferenceCompat;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Loads and rasterizes app icons asynchronously on demand for preference lists, caching
 * decoded icons for the lifetime of the hosting screen so the list can appear immediately
 * without waiting for every installed app icon to decode first.
 */
public final class AppIconLoader {
    public static final int INITIAL_PRELOAD_COUNT = 12;
    private static final int WORKER_THREADS = 4;

    private final Context mAppContext;
    private final PackageManager mPm;
    private final int mIconSize;
    private final Drawable mPlaceholder;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor;
    private final Map<String, Drawable> mCache = new ConcurrentHashMap<>();
    private final Map<String, List<WeakReference<Preference>>> mPendingTargets = new HashMap<>();
    private volatile boolean mShutdown;

    public AppIconLoader(Context context) {
        mAppContext = context.getApplicationContext();
        mPm = mAppContext.getPackageManager();
        mIconSize = Math.max(48,
                Math.round(40f * mAppContext.getResources().getDisplayMetrics().density));
        mPlaceholder = new PlaceholderDrawable(mIconSize);
        mExecutor = createWorkerPool();
    }

    public ExecutorService getExecutor() {
        return mExecutor;
    }

    public Preference createPreference(Context context, GlyphPreferenceUtils.AppEntry app) {
        LazyIconPreference pref = new LazyIconPreference(context, this, app);
        prepareIcon(pref, app.packageName);
        return pref;
    }

    public DeletablePreference createDeletablePreference(Context context,
            GlyphPreferenceUtils.AppEntry app) {
        DeletablePreference pref = new DeletablePreference(context);
        pref.setOnBindListener(() -> requestIcon(pref, app));
        prepareIcon(pref, app.packageName);
        return pref;
    }

    public SwitchPreferenceCompat createSwitchPreference(Context context,
            GlyphPreferenceUtils.AppEntry app) {
        LazyIconSwitchPreference pref = new LazyIconSwitchPreference(context, this, app);
        prepareIcon(pref, app.packageName);
        return pref;
    }

    public void prepareIcon(Preference pref, String packageName) {
        Drawable cached = mCache.get(packageName);
        pref.setIcon(cached != null ? cached : mPlaceholder);
    }

    /**
     * Triggers an asynchronous icon load for {@code app} if its icon is not cached yet.
     * Must be called on the main thread.
     */
    public void requestIcon(Preference pref, GlyphPreferenceUtils.AppEntry app) {
        if (mShutdown) return;
        Drawable cached = mCache.get(app.packageName);
        if (cached != null) {
            if (pref.getIcon() != cached) {
                mMainHandler.post(() -> {
                    if (!mShutdown && pref.getParent() != null && pref.getIcon() != cached) {
                        pref.setIcon(cached);
                    }
                });
            }
            return;
        }

        List<WeakReference<Preference>> targets = mPendingTargets.get(app.packageName);
        if (targets != null) {
            addTargetIfAbsent(targets, pref);
            return;
        }

        targets = new ArrayList<>(1);
        targets.add(new WeakReference<>(pref));
        mPendingTargets.put(app.packageName, targets);

        try {
            mExecutor.execute(() -> {
                if (mShutdown) return;
                Drawable icon = loadIcon(app.resolveInfo);
                if (mShutdown) return;
                mCache.put(app.packageName, icon);
                mMainHandler.post(() -> {
                    List<WeakReference<Preference>> waiting =
                            mPendingTargets.remove(app.packageName);
                    if (mShutdown || waiting == null) return;
                    for (WeakReference<Preference> ref : waiting) {
                        Preference target = ref.get();
                        if (target != null && target.getParent() != null
                                && target.getIcon() != icon) {
                            target.setIcon(icon);
                        }
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            mPendingTargets.remove(app.packageName);
        }
    }

    public void shutdown() {
        mShutdown = true;
        mMainHandler.removeCallbacksAndMessages(null);
        mPendingTargets.clear();
        mExecutor.shutdownNow();
        mCache.clear();
    }

    private Drawable loadIcon(@Nullable ResolveInfo info) {
        Drawable raw = null;
        try {
            raw = info != null ? info.loadIcon(mPm) : null;
        } catch (Exception ignored) { }
        if (raw == null) {
            raw = mAppContext.getDrawable(android.R.drawable.sym_def_app_icon);
        }
        Drawable rasterized = GlyphPreferenceUtils.rasterizeAppIcon(mAppContext, raw, mIconSize);
        return rasterized != null ? rasterized : mPlaceholder;
    }

    private static void addTargetIfAbsent(List<WeakReference<Preference>> targets,
            Preference pref) {
        for (WeakReference<Preference> ref : targets) {
            if (ref.get() == pref) return;
        }
        targets.add(new WeakReference<>(pref));
    }

    private static ExecutorService createWorkerPool() {
        AtomicInteger threadId = new AtomicInteger(1);
        return Executors.newFixedThreadPool(WORKER_THREADS, runnable -> {
            Thread thread = new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                runnable.run();
            }, "GlyphAppIconLoader-" + threadId.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    private static final class LazyIconPreference extends Preference {
        private final AppIconLoader mLoader;
        private final GlyphPreferenceUtils.AppEntry mApp;

        LazyIconPreference(Context context, AppIconLoader loader,
                GlyphPreferenceUtils.AppEntry app) {
            super(context);
            mLoader = loader;
            mApp = app;
        }

        @Override
        public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            mLoader.requestIcon(this, mApp);
        }
    }

    private static final class LazyIconSwitchPreference extends SwitchPreferenceCompat {
        private final AppIconLoader mLoader;
        private final GlyphPreferenceUtils.AppEntry mApp;

        LazyIconSwitchPreference(Context context, AppIconLoader loader,
                GlyphPreferenceUtils.AppEntry app) {
            super(context);
            mLoader = loader;
            mApp = app;
        }

        @Override
        public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            mLoader.requestIcon(this, mApp);
        }
    }

    private static final class PlaceholderDrawable extends Drawable {
        private final int mSize;

        PlaceholderDrawable(int size) {
            mSize = size;
        }

        @Override
        public void draw(@NonNull Canvas canvas) {}

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public int getIntrinsicWidth() {
            return mSize;
        }

        @Override
        public int getIntrinsicHeight() {
            return mSize;
        }
    }
}
