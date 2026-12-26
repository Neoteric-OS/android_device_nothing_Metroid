/*
 * Copyright (C) 2024 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.essentialkey

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.SearchManager
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.ServiceManager
import android.os.SystemClock
import android.os.UserHandle
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.provider.Settings
import android.service.quicksettings.IQSService
import android.service.quicksettings.IQSTileService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.view.WindowManagerGlobal
import android.widget.Toast
import com.android.internal.app.AssistUtils
import com.android.internal.policy.IKeyguardDismissCallback
import com.android.internal.statusbar.IStatusBarService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ActionExecutor(private val context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val keyguardManager = context.getSystemService(KeyguardManager::class.java)
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val vibrator: Vibrator? = context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        ?: context.getSystemService(Vibrator::class.java)

    private val packageContext: Context = try {
        val pkgCtx = context.createPackageContext("org.lineageos.essentialkey", Context.CONTEXT_IGNORE_SECURITY)
        if (pkgCtx.isDeviceProtectedStorage) pkgCtx else pkgCtx.createDeviceProtectedStorageContext()
    } catch (_: Exception) {
        if (context.isDeviceProtectedStorage) context else context.createDeviceProtectedStorageContext()
    }

    private val executorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rearCameraId: String? = null
    private var isTorchOn = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (rearCameraId == null) {
                getOrFindRearCameraId()
            }
            if (cameraId == rearCameraId) {
                isTorchOn = enabled
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (rearCameraId == null) {
                getOrFindRearCameraId()
            }
            if (cameraId == rearCameraId) {
                isTorchOn = false
            }
        }
    }

    private var isTorchCallbackRegistered = false

    private fun ensureTorchCallback() {
        if (isTorchCallbackRegistered) return
        try {
            cameraManager?.let { manager ->
                getOrFindRearCameraId()
                manager.registerTorchCallback(torchCallback, mainHandler)
                isTorchCallbackRegistered = true
            }
        } catch (e: Exception) {
            Log.w(Constants.TAG, "Failed to register torch callback, will retry", e)
        }
    }

    init {
        ensureTorchCallback()
    }

    private fun getOrFindRearCameraId(): String? {
        if (rearCameraId != null) return rearCameraId
        try {
            cameraManager?.let { manager ->
                rearCameraId = manager.cameraIdList.firstOrNull { id ->
                    val characteristics = manager.getCameraCharacteristics(id)
                    val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
                    val hasFlash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    facing == CameraCharacteristics.LENS_FACING_BACK && hasFlash
                } ?: manager.cameraIdList.firstOrNull { id ->
                    manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
            }
        } catch (e: Exception) {
            Log.e(Constants.TAG, "Failed to find rear camera ID", e)
        }
        return rearCameraId
    }

    fun vibrate(effectId: Int = VibrationEffect.EFFECT_CLICK) {
        val hapticEnabled = try {
            Settings.System.getInt(context.contentResolver, Constants.PREF_HAPTIC_FEEDBACK) == 1
        } catch (_: Settings.SettingNotFoundException) {
            val all = packageContext.getSharedPreferences(
                Constants.SHARED_PREFERENCES_NAME,
                Context.MODE_PRIVATE
            ).all
            when (val v = all[Constants.PREF_HAPTIC_FEEDBACK]) {
                is Boolean -> v
                is Int -> v == 1
                is String -> v == "true" || v == "1"
                else -> true
            }
        } catch (_: Exception) {
            true
        }
        if (!hapticEnabled) return

        try {
            vibrator?.let {
                val effect = VibrationEffect.createPredefined(effectId)
                val attrs = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK)
                it.vibrate(effect, attrs)
            }
        } catch (e: Exception) {
            try {
                vibrator?.vibrate(VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE))
            } catch (_: Exception) {}
        }
    }

    fun execute(
        action: Int,
        customAppPackage: String? = null,
        hapticEffect: Int = VibrationEffect.EFFECT_CLICK,
        qsTileSpec: String? = null
    ) {
        if (action == Constants.ACTION_NONE) return

        Log.d(
            Constants.TAG,
            "ActionExecutor.execute: action=$action, customAppPackage=$customAppPackage, qsTileSpec=$qsTileSpec"
        )
        vibrate(hapticEffect)

        executorService.submit {
            try {
                when (action) {
                    Constants.ACTION_VOICE_ASSISTANT -> launchVoiceAssistant()
                    Constants.ACTION_TORCH -> toggleTorch()
                    Constants.ACTION_CAMERA -> launchCamera()
                    Constants.ACTION_SCREENSHOT -> takeScreenshot()
                    Constants.ACTION_RINGER_MODE -> cycleRingerMode()
                    Constants.ACTION_DND -> toggleDoNotDisturb()
                    Constants.ACTION_VOICE_RECORDER -> launchVoiceRecorder()
                    Constants.ACTION_MEDIA_PLAY_PAUSE -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    Constants.ACTION_MEDIA_NEXT -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                    Constants.ACTION_MEDIA_PREV -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    Constants.ACTION_LAUNCH_APP -> launchCustomApp(customAppPackage)
                    Constants.ACTION_AUTO_ROTATE -> toggleAutoRotate()
                    Constants.ACTION_MUTE_MIC -> toggleMicMute()
                    Constants.ACTION_LOCKDOWN -> triggerLockdown()
                    Constants.ACTION_WALLET -> launchWallet()
                    Constants.ACTION_CAMERA_SHUTTER -> triggerCameraShutter()
                    Constants.ACTION_CLEAR_NOTIFICATIONS -> clearAllNotifications()
                    Constants.ACTION_TOGGLE_QS_TILE -> toggleQsTile(qsTileSpec)
                    else -> Log.w(Constants.TAG, "Unknown action: $action")
                }
            } catch (e: Exception) {
                Log.e(Constants.TAG, "Error executing action $action", e)
            }
        }
    }

    private fun wakeUpIfNeeded() {
        powerManager?.let { pm ->
            if (!pm.isInteractive) {
                val wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "${Constants.TAG}:WakeLock"
                )
                wakeLock.acquire(Constants.WAKELOCK_DURATION_MS)
                pm.wakeUp(SystemClock.uptimeMillis(), PowerManager.WAKE_REASON_GESTURE, "EssentialKey:Wake")
            }
        }
    }

    private fun launchVoiceAssistant() {
        wakeUpIfNeeded()
        try {
            val searchManager = context.getSystemService(SearchManager::class.java)
            val assistComponent = AssistUtils(context).getAssistComponentForUser(ActivityManager.getCurrentUser())
            if (searchManager != null && assistComponent != null) {
                val args = Bundle().apply {
                    putLong(Intent.EXTRA_TIME, SystemClock.uptimeMillis())
                    putInt(AssistUtils.INVOCATION_TYPE_KEY, AssistUtils.INVOCATION_TYPE_ASSIST_BUTTON)
                    putInt(Intent.EXTRA_ASSIST_DISPLAY_ID, Display.DEFAULT_DISPLAY)
                }
                searchManager.launchAssist(args)
                return
            }
        } catch (e: Exception) {
            Log.w(Constants.TAG, "Failed to launch assist via SearchManager, falling back", e)
        }

        val pm = context.packageManager
        val flags = PackageManager.ResolveInfoFlags.of(0L)
        val fallbackActions = listOf(
            Intent.ACTION_ASSIST,
            Intent.ACTION_VOICE_ASSIST,
            Intent.ACTION_VOICE_COMMAND
        )
        for (action in fallbackActions) {
            val intent = Intent(action).apply {
                this.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            if (pm.resolveActivity(intent, flags) != null) {
                startActivitySafely(intent)
                return
            }
        }
    }

    private fun toggleTorch() {
        ensureTorchCallback()
        val camId = getOrFindRearCameraId() ?: return
        try {
            val newState = !isTorchOn
            cameraManager?.setTorchMode(camId, newState)
            isTorchOn = newState
        } catch (e: Exception) {
            Log.e(Constants.TAG, "Failed to toggle torch", e)
        }
    }

    private fun launchCamera() {
        if (launchCameraViaStatusBar()) {
            return
        }
        launchCameraFallback()
    }

    private fun launchCameraViaStatusBar(): Boolean {
        return try {
            val statusBarInternalClass = Class.forName(
                "com.android.server.statusbar.StatusBarManagerInternal"
            )
            val localServicesClass = Class.forName("com.android.server.LocalServices")
            val getServiceMethod = localServicesClass.getMethod("getService", Class::class.java)
            val statusBarInternal = getServiceMethod.invoke(null, statusBarInternalClass)
                ?: return false

            powerManager?.let { pm ->
                if (!pm.isInteractive) {
                    val wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "${Constants.TAG}:CameraLaunchWakeLock"
                    )
                    wakeLock.acquire(500L)
                }
            }

            val onCameraLaunchMethod = statusBarInternalClass.getMethod(
                "onCameraLaunchGestureDetected",
                Int::class.javaPrimitiveType
            )
            onCameraLaunchMethod.invoke(
                statusBarInternal,
                StatusBarManager.CAMERA_LAUNCH_SOURCE_POWER_DOUBLE_TAP
            )
            true
        } catch (e: Exception) {
            Log.w(
                Constants.TAG,
                "Failed to launch camera via StatusBarManagerInternal, falling back",
                e
            )
            false
        }
    }

    private fun launchCameraFallback() {
        wakeUpIfNeeded()
        val isSecureLocked = keyguardManager?.isKeyguardLocked == true &&
            keyguardManager.isKeyguardSecure
        val action = if (isSecureLocked) {
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE
        } else {
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
        }
        val intentFlags = if (isSecureLocked) {
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        } else {
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        var intent = Intent(action).apply {
            flags = intentFlags
            putExtra(
                "com.android.systemui.camera_launch_source",
                StatusBarManager.CAMERA_LAUNCH_SOURCE_POWER_DOUBLE_TAP
            )
        }
        val userId = ActivityManager.getCurrentUser()
        if (isSecureLocked && context.packageManager.resolveActivityAsUser(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
                userId
            ) == null
        ) {
            intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
        val options = ActivityOptions.makeBasic().apply {
            setDisallowEnterPictureInPictureWhileLaunching(true)
            setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            setRotationAnimationHint(WindowManager.LayoutParams.ROTATION_ANIMATION_SEAMLESS)
        }.toBundle()
        try {
            context.startActivityAsUser(intent, options, UserHandle.of(userId))
        } catch (e: Exception) {
            Log.w(Constants.TAG, "Failed to start camera activity with options, retrying safely", e)
            startActivitySafely(intent)
        }
    }

    private fun takeScreenshot() {
        wakeUpIfNeeded()
        try {
            val helperClass = Class.forName("com.android.internal.util.ScreenshotHelper")
            val helper = helperClass.getConstructor(Context::class.java).newInstance(context)
            try {
                val requestBuilderClass = Class.forName("com.android.internal.util.ScreenshotRequest\$Builder")
                val requestBuilder = requestBuilderClass.getConstructor(
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                ).newInstance(1, 1) // TAKE_SCREENSHOT_FULLSCREEN = 1, SCREENSHOT_KEY_CHORD = 1
                val request = requestBuilderClass.getMethod("build").invoke(requestBuilder)
                val requestClass = Class.forName("com.android.internal.util.ScreenshotRequest")
                val method = helperClass.getMethod(
                    "takeScreenshot",
                    requestClass,
                    Handler::class.java,
                    java.util.function.Consumer::class.java
                )
                method.invoke(helper, request, mainHandler, null)
            } catch (_: Exception) {
                try {
                    val method = helperClass.getMethod(
                        "takeScreenshot",
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        Handler::class.java,
                        java.util.function.Consumer::class.java
                    )
                    method.invoke(helper, 1, 1, mainHandler, null)
                } catch (_: Exception) {
                    val method = helperClass.getMethod(
                        "takeScreenshot",
                        Int::class.javaPrimitiveType,
                        Handler::class.java,
                        java.util.function.Consumer::class.java
                    )
                    method.invoke(helper, 1, mainHandler, null)
                }
            }
        } catch (e: Exception) {
            Log.e(Constants.TAG, "Failed to take screenshot", e)
        }
    }

    private fun cycleRingerMode() {
        audioManager?.let { am ->
            try {
                val newMode = when (am.ringerModeInternal) {
                    AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
                    AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
                    AudioManager.RINGER_MODE_SILENT -> AudioManager.RINGER_MODE_NORMAL
                    else -> AudioManager.RINGER_MODE_NORMAL
                }
                am.ringerModeInternal = newMode
            } catch (_: Exception) {
                try {
                    val newMode = when (am.ringerMode) {
                        AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
                        AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
                        AudioManager.RINGER_MODE_SILENT -> AudioManager.RINGER_MODE_NORMAL
                        else -> AudioManager.RINGER_MODE_NORMAL
                    }
                    am.ringerMode = newMode
                } catch (e: Exception) {
                    Log.e(Constants.TAG, "Failed to set ringer mode", e)
                }
            }
        }
    }

    private fun toggleDoNotDisturb() {
        notificationManager?.let { nm ->
            val currentMode = nm.zenMode
            val newMode = if (currentMode == Settings.Global.ZEN_MODE_OFF) {
                Settings.Global.ZEN_MODE_IMPORTANT_INTERRUPTIONS
            } else {
                Settings.Global.ZEN_MODE_OFF
            }
            nm.setZenMode(newMode, null, Constants.TAG)
        }
    }

    private fun launchVoiceRecorder() {
        wakeUpIfNeeded()
        val pm = context.packageManager
        val recorderPackages = listOf(
            "org.lineageos.recorder",
            "com.nothing.soundrecorder",
            "com.android.soundrecorder",
            "com.google.android.apps.recorder"
        )

        for (pkg in recorderPackages) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                startActivitySafely(intent)
                return
            }
        }

        val genericIntent = Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivitySafely(genericIntent)
    }

    private fun sendMediaKey(keyCode: Int) {
        audioManager?.let { am ->
            val downTime = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    private fun goToSleep() {
        powerManager?.let { pm ->
            if (pm.isInteractive) {
                pm.goToSleep(SystemClock.uptimeMillis())
            }
        }
    }

    private fun launchCustomApp(packageName: String?) {
        if (packageName.isNullOrBlank()) return
        wakeUpIfNeeded()
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) {
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            startActivitySafely(intent)
        } else {
            Log.w(Constants.TAG, "Could not find launch intent for $packageName")
        }
    }

    private fun toggleAutoRotate() {
        val resolver = context.contentResolver
        val current = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0)
        Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, if (current == 0) 1 else 0)
    }
    private fun toggleMicMute() {
        audioManager?.let { am ->
            val isMuted = !am.isMicrophoneMute
            am.isMicrophoneMute = isMuted
            mainHandler.post {
                try {
                    val resId = if (isMuted) R.string.mic_muted else R.string.mic_unmuted
                    val text = packageContext.getString(resId)
                    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Log.w(Constants.TAG, "Failed to show mic mute toast", e)
                }
            }
        }
    }

    private fun triggerLockdown() {
        try {
            val lockPatternUtilsClass = Class.forName("com.android.internal.widget.LockPatternUtils")
            val constructor = lockPatternUtilsClass.getConstructor(Context::class.java)
            val lockPatternUtils = constructor.newInstance(context)
            val requireCredentialEntryMethod = lockPatternUtilsClass.getMethod(
                "requireCredentialEntry",
                Int::class.javaPrimitiveType
            )
            // UserHandle.USER_ALL = -1
            requireCredentialEntryMethod.invoke(lockPatternUtils, -1)
        } catch (e: Exception) {
            Log.e(Constants.TAG, "Failed to invoke requireCredentialEntry", e)
        }
        goToSleep()
    }

    private fun launchWallet() {
        wakeUpIfNeeded()
        val walletIntents = listOf(
            Intent("android.intent.action.VIEW_WALLET"),
            Intent("org.chromium.arc.intent.action.VIEW_WALLET"),
            context.packageManager.getLaunchIntentForPackage("com.google.android.apps.walletnfcrel"),
            context.packageManager.getLaunchIntentForPackage("com.google.android.apps.nbu.paisa.user")
        )
        for (intent in walletIntents) {
            if (intent != null) {
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (context.packageManager.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0L)) != null) {
                    startActivitySafely(intent)
                    return
                }
            }
        }
    }

    private var cachedInputManager: android.hardware.input.InputManager? = null
    private var cachedInjectMethod: java.lang.reflect.Method? = null

    fun triggerCameraShutter() {
        sendCameraKeyEvent(KeyEvent.ACTION_DOWN, 0)
        sendCameraKeyEvent(KeyEvent.ACTION_UP, 0)
    }

    fun sendCameraKeyEvent(action: Int, repeatCount: Int = 0) {
        try {
            if (cachedInputManager == null || cachedInjectMethod == null) {
                val inputManager = context.getSystemService(android.hardware.input.InputManager::class.java)
                val method = inputManager?.javaClass?.getMethod(
                    "injectInputEvent",
                    android.view.InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
                cachedInputManager = inputManager
                cachedInjectMethod = method
            }
            val now = SystemClock.uptimeMillis()
            val event = KeyEvent(now, now, action, KeyEvent.KEYCODE_CAMERA, repeatCount)
            cachedInjectMethod?.invoke(cachedInputManager, event, 0)
        } catch (e: Exception) {
            Log.e(Constants.TAG, "Failed to inject camera key event", e)
        }
    }

    private fun clearAllNotifications() {
        try {
            val statusBarService = IStatusBarService.Stub.asInterface(
                ServiceManager.getService(Context.STATUS_BAR_SERVICE)
            )
            statusBarService?.onClearAllNotifications(ActivityManager.getCurrentUser())
        } catch (e: Exception) {
            Log.e(Constants.TAG, "Failed to clear all notifications", e)
        }
    }

    private fun toggleQsTile(spec: String?) {
        if (spec.isNullOrBlank()) {
            Log.w(Constants.TAG, "No QS tile selected")
            return
        }

        if (QsTileHelper.isCustomSpec(spec)) {
            val component = QsTileHelper.extractComponentName(spec)
            if (component != null) {
                toggleCustomQsTile(component)
            } else {
                Log.w(Constants.TAG, "Invalid custom QS tile spec: $spec")
            }
        } else {
            try {
                val statusBarService = IStatusBarService.Stub.asInterface(
                    ServiceManager.getService(Context.STATUS_BAR_SERVICE)
                )
                statusBarService?.clickTileBySpec(spec)
            } catch (e: Exception) {
                Log.e(Constants.TAG, "Failed to toggle system QS tile: $spec", e)
            }
        }
    }

    private fun toggleCustomQsTile(componentName: ComponentName) {
        val userId = ActivityManager.getCurrentUser()
        val userHandle = UserHandle.of(userId)
        val tileToken = Binder()
        val clickToken = Binder()
        val tile = Tile()

        val boundWithOurService = AtomicBoolean(false)
        val tokenAdded = AtomicBoolean(false)
        val dialogShown = AtomicBoolean(false)
        val waitingForUnlock = AtomicBoolean(false)
        val cleanedUp = AtomicBoolean(false)
        val serviceRef = AtomicReference<IQSTileService?>(null)
        val connectionRef = AtomicReference<ServiceConnection?>(null)

        fun cleanup() {
            if (!cleanedUp.compareAndSet(false, true)) return
            mainHandler.post {
                val tileService = serviceRef.getAndSet(null)
                if (boundWithOurService.get()) {
                    try {
                        tileService?.onStopListening()
                    } catch (_: Exception) {}
                }
                if (tokenAdded.compareAndSet(true, false)) {
                    try {
                        WindowManagerGlobal.getWindowManagerService()
                            ?.removeWindowToken(clickToken, Display.DEFAULT_DISPLAY)
                    } catch (_: Exception) {}
                }
                connectionRef.getAndSet(null)?.let { conn ->
                    try {
                        context.unbindService(conn)
                    } catch (_: Exception) {}
                }
            }
        }

        val iqsService = object : IQSService.Stub() {
            override fun getTile(token: IBinder?): Tile {
                boundWithOurService.set(true)
                return tile
            }

            override fun updateQsTile(updatedTile: Tile?, service: IBinder?) {
                if (updatedTile != null) {
                    tile.state = updatedTile.state
                    tile.label = updatedTile.label
                    tile.subtitle = updatedTile.subtitle
                }
            }

            override fun updateStatusIcon(tile: IBinder?, icon: Icon?, contentDescription: String?) {}

            override fun onShowDialog(tile: IBinder?) {
                dialogShown.set(true)
                wakeUpIfNeeded()
            }

            override fun onStartActivity(tile: IBinder?) {
                wakeUpIfNeeded()
            }

            override fun startActivity(tile: IBinder?, pendingIntent: PendingIntent?) {
                if (pendingIntent == null) return
                wakeUpIfNeeded()
                try {
                    val options = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                        )
                        .toBundle()
                    pendingIntent.send(options)
                } catch (e: Exception) {
                    Log.e(Constants.TAG, "Failed to send tile PendingIntent for $componentName", e)
                }
            }

            override fun isLocked(): Boolean = keyguardManager?.isKeyguardLocked == true

            override fun isSecure(): Boolean = keyguardManager?.isKeyguardSecure == true

            override fun startUnlockAndRun(tile: IBinder?) {
                if (keyguardManager?.isKeyguardLocked != true) {
                    try {
                        serviceRef.get()?.onUnlockComplete()
                    } catch (e: Exception) {
                        Log.w(Constants.TAG, "Failed to deliver onUnlockComplete for $componentName", e)
                    }
                    mainHandler.postDelayed({ cleanup() }, 1500L)
                    return
                }

                waitingForUnlock.set(true)
                wakeUpIfNeeded()
                try {
                    WindowManagerGlobal.getWindowManagerService()?.dismissKeyguard(
                        object : IKeyguardDismissCallback.Stub() {
                            override fun onDismissSucceeded() {
                                waitingForUnlock.set(false)
                                try {
                                    serviceRef.get()?.onUnlockComplete()
                                } catch (e: Exception) {
                                    Log.w(Constants.TAG, "Failed to run unlock callback for $componentName", e)
                                }
                                mainHandler.postDelayed({
                                    if (!dialogShown.get()) cleanup()
                                }, 1500L)
                            }

                            override fun onDismissError() {
                                waitingForUnlock.set(false)
                                cleanup()
                            }

                            override fun onDismissCancelled() {
                                waitingForUnlock.set(false)
                                cleanup()
                            }
                        },
                        null
                    )
                } catch (e: Exception) {
                    waitingForUnlock.set(false)
                    Log.e(Constants.TAG, "Failed to dismiss keyguard for $componentName", e)
                    cleanup()
                }
            }

            override fun onDialogHidden(tile: IBinder?) {
                dialogShown.set(false)
                cleanup()
            }

            override fun onStartSuccessful(tile: IBinder?) {}
        }

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (cleanedUp.get()) {
                    cleanup()
                    return
                }
                val tileService = IQSTileService.Stub.asInterface(service)
                if (tileService == null) {
                    cleanup()
                    return
                }
                serviceRef.set(tileService)

                try {
                    tileService.onStartListening()
                } catch (e: Exception) {
                    Log.e(Constants.TAG, "Failed onStartListening for $componentName", e)
                    cleanup()
                    return
                }

                mainHandler.postDelayed({
                    if (cleanedUp.get()) return@postDelayed
                    try {
                        WindowManagerGlobal.getWindowManagerService()?.addWindowToken(
                            clickToken,
                            WindowManager.LayoutParams.TYPE_QS_DIALOG,
                            Display.DEFAULT_DISPLAY,
                            null
                        )
                        tokenAdded.set(true)
                    } catch (_: Exception) {}

                    try {
                        tileService.onClick(clickToken)
                    } catch (e: Exception) {
                        Log.e(Constants.TAG, "Failed onClick for $componentName", e)
                        cleanup()
                        return@postDelayed
                    }

                    mainHandler.postDelayed({
                        if (!dialogShown.get() && !waitingForUnlock.get()) {
                            cleanup()
                        }
                    }, 1500L)
                }, 80L)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                cleanup()
            }

            override fun onBindingDied(name: ComponentName?) {
                cleanup()
            }

            override fun onNullBinding(name: ComponentName?) {
                cleanup()
            }
        }
        connectionRef.set(connection)

        val intent = Intent(TileService.ACTION_QS_TILE).apply {
            component = componentName
            putExtra(TileService.EXTRA_SERVICE, iqsService.asBinder())
            putExtra(TileService.EXTRA_TOKEN, tileToken)
        }

        try {
            val flags = Context.BIND_AUTO_CREATE or
                Context.BIND_FOREGROUND_SERVICE_WHILE_AWAKE or
                Context.BIND_ALLOW_BACKGROUND_ACTIVITY_STARTS
            val bound = context.bindServiceAsUser(intent, connection, flags, userHandle)
            if (!bound) {
                Log.w(Constants.TAG, "Failed to bind custom QS tile: $componentName")
                cleanup()
                return
            }
            // Safety timeout to guarantee we never leak a bound TileService
            mainHandler.postDelayed({ cleanup() }, 30_000L)
        } catch (e: Exception) {
            Log.e(Constants.TAG, "Error binding custom QS tile: $componentName", e)
            cleanup()
        }
    }

    private fun startActivitySafely(intent: Intent) {
        try {
            context.startActivityAsUser(intent, UserHandle.CURRENT)
        } catch (e: ActivityNotFoundException) {
            Log.w(Constants.TAG, "Activity not found for intent: $intent")
        } catch (_: Exception) {
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                Log.e(Constants.TAG, "Failed to start activity", e)
            }
        }
    }
}
