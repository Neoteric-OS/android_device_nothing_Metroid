/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.audiofx.Visualizer;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;

import java.util.Arrays;
import java.util.List;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/**
 * Music visualizer service running on a dedicated handler thread to avoid loading the main thread.
 * Captures audio waveform data and renders it to the Glyph Matrix.
 */
public class GlyphMusicVisualizerService extends Service {
    private static final String TAG = "GlyphMusicVisualizer";
    private static final int VISUALIZER_CAPTURE_RATE = Math.min(Visualizer.getMaxCaptureRate(), 20000);
    private static final int TARGET_CAPTURE_SIZE = 256;

    private AudioManager mAudioManager;
    private HandlerThread mVisualizerThread;
    private Handler mVisualizerHandler;
    private Visualizer mVisualizer;
    private AudioManager.AudioPlaybackCallback mPlaybackCallback;
    private PowerManager.WakeLock mWakeLock;
    private ContentObserver mSettingsObserver;
    private boolean mPlaybackCallbackRegistered = false;
    private boolean mScreenReceiverRegistered = false;
    private volatile boolean mMusicPlaybackActive = false;
    private volatile boolean mEnabled = false;

    private final float[] mWaveform = new float[64];
    private final float[] mSampleScratch = new float[64];
    private final int[] mFrameBuffer = GlyphMatrixUtils.allocateFrame();
    private float mWaveformGain = 0.3f;
    private volatile boolean mVisualizerFrameVisible = false;

    private final BroadcastReceiver mScreenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if ((Intent.ACTION_SCREEN_OFF.equals(action) || Intent.ACTION_SCREEN_ON.equals(action))
                    && mVisualizerHandler != null) {
                mVisualizerHandler.post(GlyphMusicVisualizerService.this::handleScreenStateChanged);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        mAudioManager = getSystemService(AudioManager.class);

        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null) {
            mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GlyphMusicVisualizer:WakeLock");
            mWakeLock.setReferenceCounted(false);
        }

        // Create dedicated background thread for visualizer processing and Visualizer initialization
        // so audio capture callbacks never preempt UI rendering on the main thread.
        mVisualizerThread = new HandlerThread("GlyphVisualizerThread", Process.THREAD_PRIORITY_BACKGROUND);
        mVisualizerThread.start();
        mVisualizerHandler = new Handler(mVisualizerThread.getLooper());

        mPlaybackCallback = new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                updatePlaybackState(configs);
            }
        };

        mSettingsObserver = new ContentObserver(mVisualizerHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                updateEnabledState();
            }
        };

        // Observe settings changes
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Constants.MUSIC_VISUALIZER_ENABLED),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Constants.GLYPH_MATRIX_ENABLE),
                false, mSettingsObserver);

        IntentFilter screenFilter = new IntentFilter();
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        screenFilter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(mScreenReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);
        mScreenReceiverRegistered = true;

        mVisualizerHandler.post(this::updateEnabledState);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void handleScreenStateChanged() {
        if (!mEnabled) return;
        List<AudioPlaybackConfiguration> activeConfigs = null;
        if (mAudioManager != null) {
            try {
                activeConfigs = mAudioManager.getActivePlaybackConfigurations();
            } catch (Exception e) {
                Log.w(TAG, "Could not query active playback on screen change", e);
            }
        }
        updatePlaybackState(activeConfigs);
    }

    private synchronized void acquireWakeLock() {
        if (mWakeLock != null && !mWakeLock.isHeld()) {
            mWakeLock.acquire();
        }
    }

    private synchronized void releaseWakeLock() {
        if (mWakeLock != null && mWakeLock.isHeld()) {
            try {
                mWakeLock.release();
            } catch (Exception ignored) {}
        }
    }

    private void updateEnabledState() {
        boolean wasEnabled = mEnabled;
        int defaultVal = getResources().getBoolean(R.bool.default_glyph_music_visualizer_enabled) ? 1 : 0;
        mEnabled = Settings.Secure.getInt(getContentResolver(), Constants.MUSIC_VISUALIZER_ENABLED, defaultVal) == 1
                && Settings.Global.getInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, 1) == 1;

        if (mEnabled && !wasEnabled) {
            startVisualizer();
        } else if (!mEnabled && wasEnabled) {
            stopVisualizer();
        }
    }

    private void startVisualizer() {
        if (!mPlaybackCallbackRegistered && mAudioManager != null) {
            try {
                mAudioManager.registerAudioPlaybackCallback(mPlaybackCallback, mVisualizerHandler);
                mPlaybackCallbackRegistered = true;
            } catch (Exception e) {
                Log.w(TAG, "Could not observe music playback", e);
            }
        }

        // Snapshot current playback state
        List<AudioPlaybackConfiguration> activeConfigs = null;
        if (mAudioManager != null) {
            try {
                activeConfigs = mAudioManager.getActivePlaybackConfigurations();
            } catch (Exception e) {
                Log.w(TAG, "Could not query active playback", e);
            }
        }
        updatePlaybackState(activeConfigs);
    }

    private void updatePlaybackState(List<AudioPlaybackConfiguration> configs) {
        boolean wasActive = mMusicPlaybackActive;
        boolean active = false;
        int activeUsage = -1;
        int activePlayerState = -1;

        if (configs != null) {
            for (AudioPlaybackConfiguration config : configs) {
                if (config == null) continue;
                int playerState = config.getPlayerState();
                Log.d(TAG, "PlaybackConfig: active=" + config.isActive()
                        + " usage=" + (config.getAudioAttributes() != null ? config.getAudioAttributes().getUsage() : "null")
                        + " playerState=" + playerState);
                // isActive() can return true for paused tracks (e.g., YouTube Music).
                // Only treat as active if playerState == PLAYER_STATE_STARTED (3).
                if (!config.isActive() || playerState != AudioPlaybackConfiguration.PLAYER_STATE_STARTED) continue;
                if (config.getAudioAttributes() == null) continue;
                int usage = config.getAudioAttributes().getUsage();
                if (usage == AudioAttributes.USAGE_MEDIA
                        || usage == AudioAttributes.USAGE_GAME) {
                    active = true;
                    activeUsage = usage;
                    activePlayerState = playerState;
                    break;
                }
            }
        }

        if (configs == null && mAudioManager != null) {
            try { active = mAudioManager.isMusicActive(); } catch (Exception ignored) {}
        }

        Log.i(TAG, "updatePlaybackState: wasActive=" + wasActive + " active=" + active
                + " usage=" + activeUsage + " playerState=" + activePlayerState);

        mMusicPlaybackActive = active;

        if (active) {
            acquireWakeLock();
            if (!wasActive) {
                synchronized (mWaveform) {
                    Arrays.fill(mWaveform, 0f);
                    mWaveformGain = 0.3f;
                }
            }
            if (mVisualizer == null) {
                attachVisualizerCapture();
            } else {
                GlyphService.requestAnimation(GlyphService.AnimationType.MUSIC_VISUALIZER);
            }
        } else {
            // Release AudioFlinger capture whenever media playback is idle so the app
            // does not receive periodic IPC callbacks while nothing is playing.
            releaseVisualizerCapture();
            releaseWakeLock();
            if (wasActive || mVisualizerFrameVisible) {
                mVisualizerFrameVisible = false;
                GlyphService.releaseAnimation(GlyphService.AnimationType.MUSIC_VISUALIZER);
            }
        }
    }

    private void attachVisualizerCapture() {
        releaseVisualizerCapture();

        if (!mEnabled) return;

        try {
            mVisualizer = new Visualizer(0);
            mVisualizer.setServerDiedListener(() -> {
                if (mVisualizerHandler != null) {
                    mVisualizerHandler.post(() -> {
                        releaseVisualizerCapture();
                        if (mEnabled && mMusicPlaybackActive) {
                            attachVisualizerCapture();
                        }
                    });
                }
            });

            int[] captureSizeRange = Visualizer.getCaptureSizeRange();
            int captureSize = Math.max(captureSizeRange[0],
                    Math.min(captureSizeRange[1], TARGET_CAPTURE_SIZE));
            mVisualizer.setCaptureSize(captureSize);

            mVisualizer.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer visualizer, byte[] waveform, int rate) {
                    processWaveform(waveform);
                }

                @Override
                public void onFftDataCapture(Visualizer visualizer, byte[] fft, int rate) {}
            }, VISUALIZER_CAPTURE_RATE, true, false);

            mVisualizer.setEnabled(true);
            if (mMusicPlaybackActive) {
                GlyphService.requestAnimation(GlyphService.AnimationType.MUSIC_VISUALIZER);
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not start output visualizer", e);
            releaseVisualizerCapture();
            GlyphService.releaseAnimation(GlyphService.AnimationType.MUSIC_VISUALIZER);
        }
    }

    private void processWaveform(byte[] waveform) {
        if (!mEnabled || waveform == null || waveform.length == 0) return;

        if (!mMusicPlaybackActive) {
            mVisualizerFrameVisible = false;
            releaseWakeLock();
            GlyphService.releaseAnimation(GlyphService.AnimationType.MUSIC_VISUALIZER);
            return;
        }

        if (GlyphService.getInstance() == null) return;
        if (!GlyphService.isAnimationActive(GlyphService.AnimationType.MUSIC_VISUALIZER)) {
            GlyphService.requestAnimation(GlyphService.AnimationType.MUSIC_VISUALIZER);
        }
        if (!GlyphService.canRenderAnimation(GlyphService.AnimationType.MUSIC_VISUALIZER)) {
            return;
        }

        int[] frame = mFrameBuffer;
        Arrays.fill(frame, 0);
        float[] samples = mSampleScratch;
        float gain;

        synchronized (mWaveform) {
            int bucketSize = waveform.length / samples.length;
            if (bucketSize == 0) return;

            float peak = 0.05f;
            for (int sample = 0; sample < samples.length; sample++) {
                float average = 0f;
                int from = sample * bucketSize;
                int to = (sample == samples.length - 1) ? waveform.length : from + bucketSize;
                for (int i = from; i < to; i++) {
                    average += ((waveform[i] & 0xff) - 128) / 128f;
                }
                average /= Math.max(1, to - from);
                mWaveform[sample] += (average - mWaveform[sample]) * 0.35f;
                samples[sample] = mWaveform[sample];
                peak = Math.max(peak, Math.abs(samples[sample]));
            }
            mWaveformGain = Math.max(peak, mWaveformGain * 0.995f);
            gain = mWaveformGain;
        }

        float amplitude = (12f - 3f) / gain * 0.75f;
        int previousY = 12;
        for (int x = 0; x < Constants.MATRIX_GRID_SIZE; x++) {
            int sample = 63 * x / (Constants.MATRIX_GRID_SIZE - 1);
            int y = Math.max(1, Math.min(23,
                    Math.round(samples[sample] * amplitude + 12f)));
            if (x > 0) drawAntialiasedWaveLine(frame, x - 1, previousY, x, y);
            previousY = y;
        }

        if (GlyphService.renderAnimationFrame(GlyphService.AnimationType.MUSIC_VISUALIZER, frame)) {
            mVisualizerFrameVisible = true;
        }
    }

    private static void drawAntialiasedWaveLine(int[] frame, float x0, float y0, float x1, float y1) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float lengthSquared = dx * dx + dy * dy;
        int last = Constants.MATRIX_GRID_SIZE - 1;
        int minX = Math.max(0, (int) Math.floor(Math.min(x0, x1) - 1));
        int maxX = Math.min(last, (int) Math.ceil(Math.max(x0, x1) + 1));
        int minY = Math.max(0, (int) Math.floor(Math.min(y0, y1) - 1));
        int maxY = Math.min(last, (int) Math.ceil(Math.max(y0, y1) + 1));

        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                float projection = lengthSquared == 0f ? 0f
                        : ((x - x0) * dx + (y - y0) * dy) / lengthSquared;
                projection = Math.max(0f, Math.min(1f, projection));
                float nearestX = x0 + projection * dx;
                float nearestY = y0 + projection * dy;
                float distX = x - nearestX;
                float distY = y - nearestY;
                float distSq = distX * distX + distY * distY;
                if (distSq >= 1.5625f) continue; // distance >= 1.25 -> intensity <= 0
                float distance = (float) Math.sqrt(distSq);
                int intensity = Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_2047,
                        Math.round((0.5f - (distance - 0.75f)) * Constants.MAX_BRIGHTNESS_2047)));
                int index = y * Constants.MATRIX_GRID_SIZE + x;
                frame[index] = Math.max(frame[index], intensity);
            }
        }
    }

    private synchronized void releaseVisualizerCapture() {
        if (mVisualizer == null) return;
        try { mVisualizer.setEnabled(false); mVisualizer.release(); } catch (Exception ignored) {}
        mVisualizer = null;
    }

    private void stopVisualizer() {
        releaseVisualizerCapture();
        if (mAudioManager != null && mPlaybackCallbackRegistered) {
            try { mAudioManager.unregisterAudioPlaybackCallback(mPlaybackCallback); } catch (Exception ignored) {}
            mPlaybackCallbackRegistered = false;
        }
        mMusicPlaybackActive = false;
        releaseWakeLock();
        mVisualizerFrameVisible = false;
        GlyphService.releaseAnimation(GlyphService.AnimationType.MUSIC_VISUALIZER);
    }

    @Override
    public void onDestroy() {
        if (mSettingsObserver != null) {
            try { getContentResolver().unregisterContentObserver(mSettingsObserver); } catch (Exception ignored) {}
            mSettingsObserver = null;
        }
        if (mScreenReceiverRegistered) {
            try { unregisterReceiver(mScreenReceiver); } catch (Exception ignored) {}
            mScreenReceiverRegistered = false;
        }
        mEnabled = false;
        if (mVisualizerHandler != null) {
            mVisualizerHandler.removeCallbacksAndMessages(null);
        }
        stopVisualizer();
        if (mVisualizerThread != null) {
            mVisualizerThread.quitSafely();
            mVisualizerThread = null;
            mVisualizerHandler = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
