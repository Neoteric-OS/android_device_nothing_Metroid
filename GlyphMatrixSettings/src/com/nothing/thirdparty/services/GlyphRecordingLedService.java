/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import android.app.AppOpsManager;
import android.app.Service;
import android.app.role.OnRoleHoldersChangedListener;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.hardware.lights.Light;
import android.hardware.lights.LightState;
import android.hardware.lights.LightsManager;
import android.hardware.lights.LightsRequest;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.util.Log;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;

import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Drives the rear red recording indicator LED when an eligible app is actively recording voice or
 * video audio, while ignoring calls, hotword triggers, and voice assistants/dictation.
 */
public class GlyphRecordingLedService extends Service {
    private static final String TAG = "GlyphRecordingLed";

    private static final int VOICE_LIGHT_COLOR_ON = 1;
    private static final long VOICE_LED_ON_MS = 420L;
    private static final long VOICE_LED_OFF_MS = 440L;
    private static final byte[] LED_ON_BYTES = "255".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LED_OFF_BYTES = "0".getBytes(StandardCharsets.US_ASCII);

    private static final String[] WATCHED_APP_OPS = new String[] {
            AppOpsManager.OPSTR_RECORD_AUDIO,
            AppOpsManager.OPSTR_RECORD_AUDIO_SANDBOXED,
            AppOpsManager.OPSTR_CAMERA,
            AppOpsManager.OPSTR_CAMERA_SANDBOXED,
    };

    private static final Set<String> STATIC_EXCLUDED_PACKAGES = Set.of(
            "com.google.android.googlequicksearchbox",
            "com.google.android.apps.bard",
            "com.google.android.as",
            "com.google.android.tts",
            "com.google.android.inputmethod.latin",
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.providers.telephony",
            "com.android.systemui"
    );

    // Camera apps that directly drive LIGHT_ID_VIDEO (105) according to their own in-app
    // recording indicator switch; always defer to them regardless of active camera AppOps.
    private static final Set<String> SELF_MANAGED_LED_PACKAGES = Set.of(
            "com.nothing.camera"
    );

    private static final class ActiveOpEntry {
        final int uid;
        final String packageName;

        ActiveOpEntry(int uid, String packageName) {
            this.uid = uid;
            this.packageName = packageName;
        }
    }

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Executor mMainExecutor = mHandler::post;

    private AudioManager mAudioManager;
    private AppOpsManager mAppOpsManager;
    private RoleManager mRoleManager;
    private PackageManager mPackageManager;
    private LightsManager mLightsManager;
    private TelecomManager mTelecomManager;
    private TelephonyManager mTelephonyManager;
    private Light mVoiceLight;
    private LightsManager.LightsSession mLightsSession;
    private ContentObserver mSettingsObserver;

    private HandlerThread mSysfsThread;
    private volatile Handler mSysfsHandler;
    private volatile boolean mSysfsBlinkActive = false;
    private boolean mSysfsLedLit = false;

    private List<AudioRecordingConfiguration> mActiveAudioRecordings = Collections.emptyList();
    private final Map<String, ActiveOpEntry> mActiveRecordAudioOps = new HashMap<>();
    private final Map<String, ActiveOpEntry> mActiveCameraOps = new HashMap<>();
    private final Set<String> mDynamicExcludedPackages = new HashSet<>();
    private int mAudioMode = AudioManager.MODE_NORMAL;
    private boolean mFeatureEnabled = false;
    private boolean mCallbacksRegistered = false;
    private boolean mAppOpsRegistered = false;
    private boolean mRoleListenerRegistered = false;
    private boolean mRecordingActive = false;

    private final AudioManager.AudioRecordingCallback mAudioRecordingCallback =
            new AudioManager.AudioRecordingCallback() {
                @Override
                public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                    mActiveAudioRecordings = (configs != null) ? configs : Collections.emptyList();
                    evaluateRecordingState();
                }
            };

    private final AppOpsManager.OnOpActiveChangedListener mOpActiveChangedListener =
            new AppOpsManager.OnOpActiveChangedListener() {
                @Override
                public void onOpActiveChanged(@NonNull String op, int uid,
                        @NonNull String packageName, boolean active) {
                    handleOpActiveChanged(op, uid, packageName, null, Context.DEVICE_ID_DEFAULT,
                            active, AppOpsManager.ATTRIBUTION_FLAGS_NONE,
                            AppOpsManager.ATTRIBUTION_CHAIN_ID_NONE);
                }

                @Override
                public void onOpActiveChanged(@NonNull String op, int uid,
                        @NonNull String packageName, @Nullable String attributionTag,
                        int virtualDeviceId, boolean active, int attributionFlags,
                        int attributionChainId) {
                    handleOpActiveChanged(op, uid, packageName, attributionTag, virtualDeviceId,
                            active, attributionFlags, attributionChainId);
                }
            };

    private final OnRoleHoldersChangedListener mRoleHoldersListener =
            (roleName, user) -> {
                if (RoleManager.ROLE_ASSISTANT.equals(roleName)) {
                    refreshExcludedPackages();
                    evaluateRecordingState();
                }
            };

    private final AudioManager.OnModeChangedListener mModeChangedListener = mode -> {
        if (mAudioMode != mode) {
            mAudioMode = mode;
            evaluateRecordingState();
        }
    };

    private final Runnable mSysfsBlinkRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mSysfsBlinkActive) {
                return;
            }
            mSysfsLedLit = !mSysfsLedLit;
            writeRedLedSysfs(mSysfsLedLit);
            long delay = mSysfsLedLit ? VOICE_LED_ON_MS : VOICE_LED_OFF_MS;
            if (mSysfsHandler != null) {
                mSysfsHandler.postDelayed(this, delay);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        mAudioManager = getSystemService(AudioManager.class);
        mAppOpsManager = getSystemService(AppOpsManager.class);
        mRoleManager = getSystemService(RoleManager.class);
        mPackageManager = getPackageManager();
        mLightsManager = getSystemService(LightsManager.class);
        mTelecomManager = getSystemService(TelecomManager.class);
        mTelephonyManager = getSystemService(TelephonyManager.class);

        final Uri enabledUri = Settings.Secure.getUriFor(Constants.RECORDING_LED_ENABLED);
        mSettingsObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                if (enabledUri.equals(uri)) {
                    updateSettings();
                } else {
                    refreshExcludedPackages();
                    evaluateRecordingState();
                }
            }
        };
        getContentResolver().registerContentObserver(enabledUri, false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ASSISTANT),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.VOICE_INTERACTION_SERVICE),
                false, mSettingsObserver);
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),
                false, mSettingsObserver);

        refreshExcludedPackages();
        updateSettings();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (mSettingsObserver != null) {
            getContentResolver().unregisterContentObserver(mSettingsObserver);
            mSettingsObserver = null;
        }
        unregisterCallbacks();
        requestVoiceLightViaHal(false);
        mRecordingActive = false;
        stopSysfsThread();
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void updateSettings() {
        int defaultVal = getResources().getBoolean(R.bool.default_glyph_recording_led_enabled) ? 1 : 0;
        mFeatureEnabled = Settings.Secure.getInt(
                getContentResolver(), Constants.RECORDING_LED_ENABLED, defaultVal) == 1;
        if (mFeatureEnabled) {
            refreshExcludedPackages();
            registerCallbacks();
            evaluateRecordingState();
        } else {
            unregisterCallbacks();
            setRecordingLedActive(false);
        }
    }

    private void registerCallbacks() {
        if (mCallbacksRegistered) {
            return;
        }
        if (mAudioManager != null) {
            mAudioMode = mAudioManager.getMode();
            mAudioManager.addOnModeChangedListener(mMainExecutor, mModeChangedListener);
            mAudioManager.registerAudioRecordingCallback(mAudioRecordingCallback, mHandler);
            List<AudioRecordingConfiguration> current = mAudioManager.getActiveRecordingConfigurations();
            mActiveAudioRecordings = (current != null) ? current : Collections.emptyList();
        }
        if (mAppOpsManager != null && !mAppOpsRegistered) {
            try {
                mAppOpsManager.startWatchingActive(
                        WATCHED_APP_OPS, mMainExecutor, mOpActiveChangedListener);
                mAppOpsRegistered = true;
                fetchCurrentActiveOps();
            } catch (Exception e) {
                Log.w(TAG, "Failed watching active AppOps: " + e.getMessage());
            }
        }
        if (mRoleManager != null && !mRoleListenerRegistered) {
            try {
                mRoleManager.addOnRoleHoldersChangedListenerAsUser(
                        mMainExecutor, mRoleHoldersListener, UserHandle.ALL);
                mRoleListenerRegistered = true;
            } catch (Exception e) {
                Log.w(TAG, "Failed listening to role holders: " + e.getMessage());
            }
        }
        mCallbacksRegistered = true;
    }

    private void unregisterCallbacks() {
        if (!mCallbacksRegistered) {
            return;
        }
        if (mAudioManager != null) {
            mAudioManager.unregisterAudioRecordingCallback(mAudioRecordingCallback);
            mAudioManager.removeOnModeChangedListener(mModeChangedListener);
        }
        if (mAppOpsManager != null && mAppOpsRegistered) {
            try {
                mAppOpsManager.stopWatchingActive(mOpActiveChangedListener);
            } catch (Exception e) {
                Log.w(TAG, "Failed stopping AppOps watcher: " + e.getMessage());
            }
            mAppOpsRegistered = false;
        }
        if (mRoleManager != null && mRoleListenerRegistered) {
            try {
                mRoleManager.removeOnRoleHoldersChangedListenerAsUser(
                        mRoleHoldersListener, UserHandle.ALL);
            } catch (Exception e) {
                Log.w(TAG, "Failed removing role holder listener: " + e.getMessage());
            }
            mRoleListenerRegistered = false;
        }
        mCallbacksRegistered = false;
        mActiveAudioRecordings = Collections.emptyList();
        mActiveRecordAudioOps.clear();
        mActiveCameraOps.clear();
    }

    private void fetchCurrentActiveOps() {
        mActiveRecordAudioOps.clear();
        mActiveCameraOps.clear();
        if (mAppOpsManager == null) {
            return;
        }
        try {
            List<AppOpsManager.PackageOps> packageOps =
                    mAppOpsManager.getPackagesForOps(WATCHED_APP_OPS);
            if (packageOps == null) {
                return;
            }
            for (AppOpsManager.PackageOps pkgOps : packageOps) {
                for (AppOpsManager.OpEntry entry : pkgOps.getOps()) {
                    for (Map.Entry<String, AppOpsManager.AttributedOpEntry> attributed :
                            entry.getAttributedOpEntries().entrySet()) {
                        if (attributed.getValue().isRunning()) {
                            updateActiveOpMap(
                                    entry.getOpStr(),
                                    pkgOps.getUid(),
                                    pkgOps.getPackageName(),
                                    attributed.getKey(),
                                    true);
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed fetching initial active AppOps: " + e.getMessage());
        }
    }

    private void handleOpActiveChanged(String op, int uid, String packageName,
            @Nullable String attributionTag, int virtualDeviceId, boolean active,
            int attributionFlags, int attributionChainId) {
        if (virtualDeviceId != Context.DEVICE_ID_DEFAULT) {
            return;
        }
        // Ignore untrusted proxy hops in multi-app attribution chains (matches SystemUI).
        if (active && attributionChainId != AppOpsManager.ATTRIBUTION_CHAIN_ID_NONE
                && attributionFlags != AppOpsManager.ATTRIBUTION_FLAGS_NONE
                && (attributionFlags & AppOpsManager.ATTRIBUTION_FLAG_ACCESSOR) == 0
                && (attributionFlags & AppOpsManager.ATTRIBUTION_FLAG_TRUSTED) == 0) {
            return;
        }
        if (updateActiveOpMap(op, uid, packageName, attributionTag, active)) {
            evaluateRecordingState();
        }
    }

    private boolean updateActiveOpMap(String op, int uid, String packageName,
            @Nullable String attributionTag, boolean active) {
        Map<String, ActiveOpEntry> targetMap;
        if (AppOpsManager.OPSTR_RECORD_AUDIO.equals(op)
                || AppOpsManager.OPSTR_RECORD_AUDIO_SANDBOXED.equals(op)) {
            targetMap = mActiveRecordAudioOps;
        } else if (AppOpsManager.OPSTR_CAMERA.equals(op)
                || AppOpsManager.OPSTR_CAMERA_SANDBOXED.equals(op)) {
            targetMap = mActiveCameraOps;
        } else {
            return false;
        }

        String key = op + "|" + uid + "|" + packageName + "|"
                + (attributionTag != null ? attributionTag : "");
        if (active) {
            targetMap.put(key, new ActiveOpEntry(uid, packageName));
        } else {
            targetMap.remove(key);
        }
        return true;
    }

    private void refreshExcludedPackages() {
        mDynamicExcludedPackages.clear();
        if (mRoleManager != null) {
            try {
                List<String> holders = mRoleManager.getRoleHolders(RoleManager.ROLE_ASSISTANT);
                if (holders != null) {
                    for (String pkg : holders) {
                        if (!TextUtils.isEmpty(pkg)) {
                            mDynamicExcludedPackages.add(pkg);
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed querying assistant role holders: " + e.getMessage());
            }
        }
        addExcludedSettingPackage(Settings.Secure.ASSISTANT);
        addExcludedSettingPackage(Settings.Secure.VOICE_INTERACTION_SERVICE);
        addExcludedSettingPackage(Settings.Secure.DEFAULT_INPUT_METHOD);
    }

    private void addExcludedSettingPackage(String settingKey) {
        String value = Settings.Secure.getString(getContentResolver(), settingKey);
        if (TextUtils.isEmpty(value)) {
            return;
        }
        ComponentName component = ComponentName.unflattenFromString(value);
        String pkg = (component != null) ? component.getPackageName() : value;
        if (!TextUtils.isEmpty(pkg)) {
            mDynamicExcludedPackages.add(pkg);
        }
    }

    private boolean isSelfManagedLedPackage(@Nullable String packageName) {
        return !TextUtils.isEmpty(packageName) && SELF_MANAGED_LED_PACKAGES.contains(packageName);
    }

    private boolean isExcludedPackage(@Nullable String packageName) {
        if (TextUtils.isEmpty(packageName)) {
            return false;
        }
        return STATIC_EXCLUDED_PACKAGES.contains(packageName)
                || mDynamicExcludedPackages.contains(packageName);
    }

    @Nullable
    private String resolveClientPackageName(AudioRecordingConfiguration config) {
        String pkg = config.getClientPackageName();
        if (!TextUtils.isEmpty(pkg) || mPackageManager == null) {
            return pkg;
        }
        String[] pkgs = mPackageManager.getPackagesForUid(config.getClientUid());
        return (pkgs != null && pkgs.length == 1) ? pkgs[0] : null;
    }

    private static boolean hasActiveOpForUid(Map<String, ActiveOpEntry> ops, int uid) {
        for (ActiveOpEntry entry : ops.values()) {
            if (entry.uid == uid) {
                return true;
            }
        }
        return false;
    }

    private void evaluateRecordingState() {
        setRecordingLedActive(isVoiceRecordingActive());
    }

    private boolean isVoiceRecordingActive() {
        if (!mFeatureEnabled || isInCallMode()) {
            return false;
        }

        Set<Integer> uidsWithAudioConfig = null;
        for (AudioRecordingConfiguration config : mActiveAudioRecordings) {
            int uid = config.getClientUid();
            if (!mActiveRecordAudioOps.isEmpty()) {
                if (uidsWithAudioConfig == null) uidsWithAudioConfig = new HashSet<>();
                uidsWithAudioConfig.add(uid);
            }

            boolean hasCameraOp = hasActiveOpForUid(mActiveCameraOps, uid);
            String pkg = resolveClientPackageName(config);
            if (isSelfManagedLedPackage(pkg)) {
                continue;
            }
            if (isExcludedPackage(pkg) && !hasCameraOp) {
                continue;
            }

            int source = config.getClientAudioSource();
            // CAMCORDER always indicates video recording - show LED even if briefly silenced
            if (source == MediaRecorder.AudioSource.CAMCORDER) {
                return true;
            }
            if (config.isClientSilenced() && !hasCameraOp) {
                continue;
            }
            if (isVoiceAudioSource(source, hasCameraOp)) {
                return true;
            }
        }

        // Fall back to active OPSTR_RECORD_AUDIO AppOps for apps whose capture path
        // (such as GCam via AAudio/MMAP/MediaCodec) does not expose an active AudioRecordingConfiguration.
        for (ActiveOpEntry entry : mActiveRecordAudioOps.values()) {
            if (isSelfManagedLedPackage(entry.packageName)
                    || isExcludedPackage(entry.packageName)
                    || (uidsWithAudioConfig != null && uidsWithAudioConfig.contains(entry.uid))) {
                continue;
            }
            return true;
        }
        return false;
    }

    private boolean isVoiceAudioSource(int source, boolean hasCameraOp) {
        // Exclude call uplink/downlink/voice_call (handled by isInCallMode) and non-mic sources
        if (source == MediaRecorder.AudioSource.VOICE_UPLINK
                || source == MediaRecorder.AudioSource.VOICE_DOWNLINK
                || source == MediaRecorder.AudioSource.VOICE_CALL
                || source == MediaRecorder.AudioSource.REMOTE_SUBMIX
                || source >= MediaRecorder.AudioSource.ECHO_REFERENCE) {
            return false;
        }
        // VOICE_RECOGNITION is normally speech recognition / voice assistant / dictation;
        // only allow it when the app is actively capturing with the camera (e.g., GCam audio zoom).
        if (source == MediaRecorder.AudioSource.VOICE_RECOGNITION && !hasCameraOp) {
            return false;
        }
        return source >= 0;
    }

    private boolean isInCallMode() {
        if (mAudioMode == AudioManager.MODE_IN_CALL
                || mAudioMode == AudioManager.MODE_RINGTONE) {
            return true;
        }
        // MODE_IN_COMMUNICATION is used by many apps for voice/video calls
        // and by third-party cameras for echo cancellation.
        // Only treat as a call when Telecom/Telephony actually reports a call.
        return mAudioMode == AudioManager.MODE_IN_COMMUNICATION && hasActiveTelecomCall();
    }

    private boolean hasActiveTelecomCall() {
        try {
            if (mTelecomManager != null && mTelecomManager.isInCall()) {
                return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not query TelecomManager: " + e.getMessage());
        }
        try {
            return mTelephonyManager != null
                    && mTelephonyManager.getCallState() != TelephonyManager.CALL_STATE_IDLE;
        } catch (Exception e) {
            Log.w(TAG, "Could not query TelephonyManager: " + e.getMessage());
            return false;
        }
    }

    private void setRecordingLedActive(boolean active) {
        if (active == mRecordingActive && (active || (mLightsSession == null && !mSysfsBlinkActive))) {
            return;
        }
        mRecordingActive = active;

        if (active) {
            if (requestVoiceLightViaHal(true)) {
                stopSysfsBlink();
            } else {
                startSysfsBlink();
            }
        } else {
            requestVoiceLightViaHal(false);
            stopSysfsBlink();
        }
    }

    private Light resolveVoiceLight() {
        if (mVoiceLight != null) {
            return mVoiceLight;
        }
        if (mLightsManager == null) {
            return null;
        }
        try {
            for (Light light : mLightsManager.getLights()) {
                if (light.getId() == Constants.LIGHT_ID_VOICE) {
                    mVoiceLight = light;
                    return mVoiceLight;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to query LightsManager: " + e.getMessage());
        }
        return null;
    }

    private boolean requestVoiceLightViaHal(boolean on) {
        if (!on) {
            if (mLightsSession != null) {
                try {
                    if (mVoiceLight != null) {
                        mLightsSession.requestLights(new LightsRequest.Builder()
                                .clearLight(mVoiceLight)
                                .build());
                    }
                    mLightsSession.close();
                } catch (Exception e) {
                    Log.w(TAG, "Failed clearing voice light session: " + e.getMessage());
                } finally {
                    mLightsSession = null;
                }
            }
            return true;
        }

        Light voiceLight = resolveVoiceLight();
        if (voiceLight == null || mLightsManager == null) {
            return false;
        }
        try {
            if (mLightsSession == null) {
                // Use max priority so CameraServiceProxy/LightsService camera-mute session
                // (DEFAULT_SYSTEM_SESSION_PRIORITY = 1000) cannot suppress the recording LED.
                mLightsSession = mLightsManager.openSession(Integer.MAX_VALUE);
            }
            mLightsSession.requestLights(new LightsRequest.Builder()
                    .addLight(voiceLight, new LightState(VOICE_LIGHT_COLOR_ON))
                    .build());
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Failed requesting voice light via HAL, falling back to sysfs: " + e.getMessage());
            if (mLightsSession != null) {
                try {
                    mLightsSession.close();
                } catch (Exception ignored) {
                }
                mLightsSession = null;
            }
            mVoiceLight = null;
            return false;
        }
    }

    private void ensureSysfsHandler() {
        if (mSysfsThread == null) {
            mSysfsThread = new HandlerThread("GlyphRecordingLedSysfs",
                    Process.THREAD_PRIORITY_BACKGROUND);
            mSysfsThread.start();
            mSysfsHandler = new Handler(mSysfsThread.getLooper());
        }
    }

    private void startSysfsBlink() {
        ensureSysfsHandler();
        final Handler handler = mSysfsHandler;
        if (handler == null) return;
        handler.post(() -> {
            if (mSysfsBlinkActive) {
                return;
            }
            mSysfsBlinkActive = true;
            mSysfsLedLit = false;
            handler.removeCallbacks(mSysfsBlinkRunnable);
            handler.post(mSysfsBlinkRunnable);
        });
    }

    private void stopSysfsBlink() {
        final Handler handler = mSysfsHandler;
        if (handler == null) {
            return;
        }
        handler.post(() -> {
            mSysfsBlinkActive = false;
            handler.removeCallbacks(mSysfsBlinkRunnable);
            if (mSysfsLedLit) {
                mSysfsLedLit = false;
                writeRedLedSysfs(false);
            }
        });
    }

    private void stopSysfsThread() {
        stopSysfsBlink();
        if (mSysfsThread != null) {
            mSysfsThread.quitSafely();
            mSysfsThread = null;
            mSysfsHandler = null;
        }
    }

    private static void writeRedLedSysfs(boolean on) {
        try (FileOutputStream fos = new FileOutputStream(Constants.SYSFS_RED_BRIGHTNESS)) {
            fos.write(on ? LED_ON_BYTES : LED_OFF_BYTES);
            fos.flush();
        } catch (Exception e) {
            Log.w(TAG, "Failed writing " + Constants.SYSFS_RED_BRIGHTNESS + ": " + e.getMessage());
        }
    }
}
