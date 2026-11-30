/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty.manager;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.database.Cursor;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.UserHandle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.db.GlyphToyDatabaseHelper;
import com.nothing.thirdparty.GlyphService;

import java.util.ArrayList;
import java.util.List;

public class GlyphTouchButtonManager {

    private static final String TAG = "GlyphTouchButton";

    // Developer Kit constants (matching com.nothing.ketchum.GlyphToy)
    // Using centralized constants from Constants.java

    public static final String SETTING_GLYPH_SELECTED_TOY = Constants.GLYPH_SELECTED_TOY;
    public static final String ACTION_TOY_CHANGED = Constants.ACTION_TOY_CHANGED;

    private static final long LONG_PRESS_TIMEOUT_MS = 500L;
    private static final long THIRD_PARTY_REGISTER_WATCHDOG_MS = 250L;
    private static final long THIRD_PARTY_REBIND_DELAY_MS = 32L;

    private enum TouchInputSource { UNSET, BROADCAST, RAW }

    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Vibrator mVibrator;

    private boolean mIsLongPressTriggered = false;
    private boolean mIsDown = false;
    private volatile boolean mRunning = false;
    private volatile boolean mIsToyRunningByButton = false;
    private volatile boolean mIsAodToyRunning = false;
    private TouchInputSource mTouchInputSource = TouchInputSource.UNSET;

    // Active toys queue
    private final List<ActiveToy> mActiveToys = new ArrayList<>();
    private int mCurrentToyIndex = -1;
    private boolean mSelectedToyNeedsActivation;

    // Bound toy communication
    private volatile Messenger mCurrentToyMessenger;
    private volatile ServiceConnection mCurrentConnection;
    private volatile ComponentName mCurrentBoundComponent;
    private volatile boolean mPendingInitialEvent = false;
    private Runnable mPendingBindRunnable;
    private Runnable mThirdPartyRegisterWatchdog;
    private volatile boolean mCurrentToyActivitySeen = false;
    private int mBindGeneration = 0;

    public static class ActiveToy {
        public long id;
        public String packageName;
        public String serviceName;
        public int previewResId;
        public int nameResId;
        public boolean hasLongpress;

        public ActiveToy(long id, String packageName, String serviceName, int previewResId, int nameResId, boolean hasLongpress) {
            this.id = id;
            this.packageName = packageName;
            this.serviceName = serviceName;
            this.previewResId = previewResId;
            this.nameResId = nameResId;
            this.hasLongpress = hasLongpress;
        }

        public ComponentName getComponent() {
            return new ComponentName(packageName, serviceName);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            ActiveToy that = (ActiveToy) o;
            return packageName.equals(that.packageName) && serviceName.equals(that.serviceName);
        }

        @Override
        public int hashCode() {
            return packageName.hashCode() * 31 + serviceName.hashCode();
        }
    }

    private final Runnable mLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mIsDown) return;
            mIsLongPressTriggered = true;
            Log.i(TAG, "Back Touch Button LONG_PRESS triggered");
            vibrateHeavy();
            sendLongPressToCurrentToy();
        }
    };

    public GlyphTouchButtonManager(Context context) {
        mContext = context;
        mVibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
    }

    public void start() {
        if (mRunning) return;
        mRunning = true;
        Log.i(TAG, "Starting GlyphTouchButtonManager");
        try {
            GlyphToyDatabaseHelper.getInstance(mContext).syncInstalledToys();
        } catch (Exception e) {
            Log.e(TAG, "Failed to sync installed toys", e);
        }
        refreshActiveToys();
        mSelectedToyNeedsActivation = getSelectedToy() != null;
        Log.i(TAG, "Active toys: " + mActiveToys.size() + ", selected needs activation: " + mSelectedToyNeedsActivation);
    }

    public void stop() {
        mRunning = false;
        unbindCurrentToy();
    }

    private boolean isGlyphToysEnabled() {
        return Settings.Secure.getInt(mContext.getContentResolver(),
                Constants.GLYPH_TOYS_ENABLED, 1) == 1;
    }

    public ComponentName getCurrentBoundComponent() {
        return mCurrentBoundComponent;
    }

    public boolean isToyRunningByButton() {
        return mIsToyRunningByButton;
    }

    public boolean isAodToyRunning() {
        return mIsAodToyRunning;
    }

    public boolean isToyHandoffInProgress() {
        return mPendingBindRunnable != null;
    }

    private boolean isBuiltInComponent(ComponentName component) {
        return component != null && mContext.getPackageName().equals(component.getPackageName());
    }

    public synchronized void setToyRunningByButton(boolean running) {
        mIsToyRunningByButton = running;
        if (!running) {
            mIsAodToyRunning = false;
        }
    }

    public synchronized void refreshActiveToys() {
        mActiveToys.clear();
        GlyphToyDatabaseHelper dbHelper = GlyphToyDatabaseHelper.getInstance(mContext);
        try (Cursor cursor = dbHelper.getToysCursor(true)) {
            while (cursor.moveToNext()) {
                mActiveToys.add(activeToyFromCursor(cursor));
            }
        } catch (Exception e) {
            Log.e(TAG, "Error refreshing active toys: " + e.getMessage());
        }

        Log.i(TAG, "Loaded " + mActiveToys.size() + " active toys into manager");

        // If the currently bound/running toy is no longer active, immediately cut it off!
        if (mCurrentBoundComponent != null) {
            boolean currentStillActive = false;
            for (ActiveToy at : mActiveToys) {
                if (at.getComponent().equals(mCurrentBoundComponent)) {
                    currentStillActive = true;
                    break;
                }
            }
            if (!currentStillActive) {
                Log.i(TAG, "Currently bound toy was disabled or removed: " + mCurrentBoundComponent + ", cutting it off immediately");
                unbindCurrentToy(true);
                if (GlyphService.getInstance() != null) {
                    GlyphService.getInstance().turnOffMatrix();
                }
            }
        }

        if (!mActiveToys.isEmpty()) {
            String selectedStr = Settings.Secure.getString(mContext.getContentResolver(), SETTING_GLYPH_SELECTED_TOY);
            int foundIdx = -1;
            if (selectedStr != null) {
                for (int i = 0; i < mActiveToys.size(); i++) {
                    if (mActiveToys.get(i).getComponent().flattenToString().equals(selectedStr)) {
                        foundIdx = i;
                        break;
                    }
                }
            }
            if (foundIdx == -1) {
                // Previously selected toy was disabled/removed; select the first active toy
                ActiveToy first = mActiveToys.get(0);
                Settings.Secure.putString(mContext.getContentResolver(), SETTING_GLYPH_SELECTED_TOY,
                        first.getComponent().flattenToString());
                mCurrentToyIndex = 0;
            } else {
                mCurrentToyIndex = foundIdx;
            }
            if (mCurrentBoundComponent == null && mCurrentConnection == null
                    && !mIsToyRunningByButton && !mIsAodToyRunning) {
                mSelectedToyNeedsActivation = true;
            }
        } else {
            mCurrentToyIndex = -1;
            mSelectedToyNeedsActivation = false;
            Settings.Secure.putString(mContext.getContentResolver(), SETTING_GLYPH_SELECTED_TOY, "");
            unbindCurrentToy();
            if (GlyphService.getInstance() != null) {
                GlyphService.getInstance().turnOffMatrix();
            }
        }

        if (!isGlyphToysEnabled()) {
            mSelectedToyNeedsActivation = false;
            if (mCurrentBoundComponent != null || mCurrentConnection != null
                    || mIsToyRunningByButton || mIsAodToyRunning) {
                unbindCurrentToy(true);
                if (GlyphService.getInstance() != null) {
                    GlyphService.getInstance().turnOffMatrix();
                }
            }
        }
    }

    public synchronized ActiveToy getSelectedToy() {
        if (mActiveToys.isEmpty()) {
            refreshActiveToys();
        }
        if (mActiveToys.isEmpty()) {
            return null;
        }
        String selectedStr = Settings.Secure.getString(mContext.getContentResolver(), SETTING_GLYPH_SELECTED_TOY);
        if (selectedStr != null && !selectedStr.isEmpty()) {
            ComponentName comp = ComponentName.unflattenFromString(selectedStr);
            if (comp != null) {
                for (ActiveToy at : mActiveToys) {
                    if (at.getComponent().equals(comp)) {
                        return at;
                    }
                }
            }
        }
        if (mCurrentToyIndex >= 0 && mCurrentToyIndex < mActiveToys.size()) {
            return mActiveToys.get(mCurrentToyIndex);
        }
        return mActiveToys.get(0);
    }

    public synchronized void triggerCurrentToy() {
        if (!isGlyphToysEnabled()) {
            Log.d(TAG, "triggerCurrentToy: Glyph toys disabled");
            return;
        }
        mIsToyRunningByButton = true;
        ActiveToy toy = getSelectedToy();
        if (toy == null) {
            Log.w(TAG, "triggerCurrentToy: no active toy found to trigger");
            return;
        }

        GlyphService service = GlyphService.getInstance();
        if (service != null) {
            service.clearToyTimeout();
            service.startToyTimeout();
            service.connectHal();
        }

        ComponentName component = toy.getComponent();
        if (mCurrentBoundComponent != null && mCurrentBoundComponent.equals(component) && mCurrentToyMessenger != null) {
            Log.i(TAG, "triggerCurrentToy: toy already connected " + component);
            mIsAodToyRunning = false;
            mIsToyRunningByButton = true;
            if (isBuiltInComponent(component)) {
                sendEventToCurrentToy(Constants.EVENT_CHANGE);
            }
        } else {
            Log.i(TAG, "triggerCurrentToy: binding and starting toy " + component);
            bindToyService(toy, Constants.EVENT_CHANGE);
        }
    }

    /**
     * Process touch event string from Nothing OS touch driver ("nothing.touch.event").
     * Protocol:
     * "1" = TOUCH_EVENT_PRESS (click): cycle active toys, light press & release vibration
     * "2" = TOUCH_EVENT_LONGPRESS (long press): heavy vibration, change event to toy
     * "3" = TOUCH_EVENT_ACTION_DOWN (press down): light press vibration, action_down to toy
     * "4" = TOUCH_EVENT_ACTION_UP (release): light release vibration, action_up to toy
     */
    public void handleTouchEvent(String ev) {
        Log.d(TAG, "handleTouchEvent: ev=" + ev + ", touchInputSource=" + mTouchInputSource);
        if (!isGlyphToysEnabled()) {
            Log.d(TAG, "handleTouchEvent: ignored (Glyph toys disabled)");
            return;
        }
        if (!isTouchEvent(ev) || !acceptTouchInputSource(TouchInputSource.BROADCAST)) {
            Log.d(TAG, "handleTouchEvent: rejected (isTouchEvent=" + isTouchEvent(ev) + ", acceptSource=" + acceptTouchInputSource(TouchInputSource.BROADCAST) + ")");
            return;
        }
        mHandler.post(() -> {
            mIsToyRunningByButton = true;
            GlyphService service = GlyphService.getInstance();
            if (service != null) {
                service.clearToyTimeout();
                service.startToyTimeout();
                service.connectHal();
            }

            switch (ev) {
                case "1": // TOUCH_EVENT_PRESS
                    Log.i(TAG, "Touch event PRESS: cycling toy");
                    vibrateLightPress();
                    cycleToNextToy();
                    vibrateLightRelease();
                    break;
                case "2": // TOUCH_EVENT_LONGPRESS
                    Log.i(TAG, "Touch event LONGPRESS: change event");
                    vibrateHeavy();
                    sendLongPressToCurrentToy();
                    break;
                case "3": // TOUCH_EVENT_ACTION_DOWN
                    Log.d(TAG, "Touch event ACTION_DOWN");
                    vibrateLightPress();
                    sendEventToCurrentToy(Constants.EVENT_ACTION_DOWN);
                    break;
                case "4": // TOUCH_EVENT_ACTION_UP
                    Log.d(TAG, "Touch event ACTION_UP");
                    vibrateLightRelease();
                    sendEventToCurrentToy(Constants.EVENT_ACTION_UP);
                    break;
                default:
                    Log.w(TAG, "Unknown touch event code: " + ev);
                    break;
            }
        });
    }

    /**
     * Process touch button KeyEvent (Constants.KEYCODE_AW9380X)
     */
    public void handleKeyEvent(int keyCode, int action) {
        Log.d(TAG, "handleKeyEvent: keyCode=" + keyCode + ", action=" + action + ", source=BROADCAST");
        handleKeyEvent(keyCode, action, TouchInputSource.BROADCAST);
    }

    public void handleRawKeyEvent(int keyCode, int action) {
        Log.d(TAG, "handleRawKeyEvent: keyCode=" + keyCode + ", action=" + action + ", source=RAW");
        handleKeyEvent(keyCode, action, TouchInputSource.RAW);
    }

    private void handleKeyEvent(int keyCode, int action, TouchInputSource source) {
        if (keyCode != Constants.KEYCODE_AW9380X) {
            return;
        }
        if (!isGlyphToysEnabled()) {
            return;
        }
        if (!acceptTouchInputSource(source)) return;

        mHandler.post(() -> {
            mIsToyRunningByButton = true;
            GlyphService service = GlyphService.getInstance();
            if (service != null) {
                service.clearToyTimeout();
                service.startToyTimeout();
                service.connectHal();
            }

            if (action == KeyEvent.ACTION_DOWN) {
                if (!mIsDown) {
                    mIsDown = true;
                    mIsLongPressTriggered = false;
                    vibrateLightPress();
                    sendEventToCurrentToy(Constants.EVENT_ACTION_DOWN);
                    mHandler.postDelayed(mLongPressRunnable, LONG_PRESS_TIMEOUT_MS);
                }
            } else if (action == KeyEvent.ACTION_UP) {
                if (mIsDown) {
                    mIsDown = false;
                    mHandler.removeCallbacks(mLongPressRunnable);
                    vibrateLightRelease();

                    if (!mIsLongPressTriggered) {
                        Log.i(TAG, "Back Touch Button SHORT_PRESS: cycling toy");
                        cycleToNextToy();
                    } else {
                        // Long-press does not switch services, so release the
                        // currently active toy after its change event.
                        sendEventToCurrentToy(Constants.EVENT_ACTION_UP);
                    }
                    mIsLongPressTriggered = false;
                }
            }
        });
    }

    /**
     * The touch driver can report the same press through its broadcast and
     * input-event interfaces. Select the first live interface for this manager
     * instance so one physical press cannot cycle toys twice.
     */
    private synchronized boolean acceptTouchInputSource(TouchInputSource source) {
        if (mTouchInputSource == TouchInputSource.UNSET) {
            mTouchInputSource = source;
            Log.i(TAG, "Using " + source + " touch input");
        }
        boolean result = mTouchInputSource == source;
        if (!result) {
            Log.d(TAG, "acceptTouchInputSource: rejected source=" + source + ", current=" + mTouchInputSource);
        }
        return result;
    }

    private boolean isTouchEvent(String event) {
        return "1".equals(event) || "2".equals(event)
                || "3".equals(event) || "4".equals(event);
    }

    public synchronized void cycleToNextToy() {
        Log.i(TAG, "cycleToNextToy: called, active toys=" + mActiveToys.size() + ", selectedNeedsActivation=" + mSelectedToyNeedsActivation);
        if (!isGlyphToysEnabled()) {
            Log.d(TAG, "cycleToNextToy: Glyph toys disabled");
            return;
        }
        mIsToyRunningByButton = true;
        refreshActiveToys();
        if (mActiveToys.isEmpty()) {
            Log.w(TAG, "cycleToNextToy: No active toys to cycle");
            return;
        }

        // Selecting a toy in Settings leaves the hardware off until the glyph button is
        // pressed. On that first press, start the selected toy if it is active.
        if (mSelectedToyNeedsActivation && mCurrentToyMessenger == null
                && mCurrentConnection == null) {
            ActiveToy selectedToy = getSelectedToy();
            if (selectedToy != null) {
                int selectedIndex = -1;
                for (int i = 0; i < mActiveToys.size(); i++) {
                    if (mActiveToys.get(i).getComponent().equals(selectedToy.getComponent())) {
                        selectedIndex = i;
                        break;
                    }
                }
                if (selectedIndex != -1) {
                    mCurrentToyIndex = selectedIndex;
                    mSelectedToyNeedsActivation = false;
                    triggerCurrentToy();
                    notifyToyChanged(selectedToy);
                    return;
                }
            }
            mSelectedToyNeedsActivation = false;
        }

        if (mActiveToys.size() == 1) {
            ActiveToy onlyToy = mActiveToys.get(0);
            mCurrentToyIndex = 0;
            Settings.Secure.putString(mContext.getContentResolver(), SETTING_GLYPH_SELECTED_TOY,
                    onlyToy.getComponent().flattenToString());
            GlyphToyDatabaseHelper.getInstance(mContext).setToySelected(
                    onlyToy.packageName, onlyToy.serviceName);
            Log.i(TAG, "Only one enabled toy; activating " + onlyToy.packageName + "/" + onlyToy.serviceName);
            triggerCurrentToy();
            notifyToyChanged(onlyToy);
            return;
        }

        mCurrentToyIndex = (mCurrentToyIndex + 1) % mActiveToys.size();
        ActiveToy nextToy = mActiveToys.get(mCurrentToyIndex);
        Log.i(TAG, "Switched to toy [" + mCurrentToyIndex + "]: " + nextToy.packageName + "/" + nextToy.serviceName);

        Settings.Secure.putString(mContext.getContentResolver(), SETTING_GLYPH_SELECTED_TOY,
                nextToy.getComponent().flattenToString());
        GlyphToyDatabaseHelper.getInstance(mContext).setToySelected(nextToy.packageName, nextToy.serviceName);

        if (GlyphService.getInstance() != null) {
            GlyphService.getInstance().clearToyTimeout();
            GlyphService.getInstance().startToyTimeout();
            GlyphService.getInstance().connectHal();
        }

        bindToyService(nextToy, Constants.EVENT_CHANGE);

        // Notify settings UI of toy switch
        notifyToyChanged(nextToy);
    }

    public synchronized void selectToy(ActiveToy toy) {
        mIsToyRunningByButton = false;
        if (toy == null) return;
        mSelectedToyNeedsActivation = true;

        Settings.Secure.putString(mContext.getContentResolver(), SETTING_GLYPH_SELECTED_TOY,
                toy.getComponent().flattenToString());
        refreshActiveToys();
        for (int i = 0; i < mActiveToys.size(); ++i) {
            ActiveToy at = mActiveToys.get(i);
            if (at.packageName.equals(toy.packageName) && at.serviceName.equals(toy.serviceName)) {
                mCurrentToyIndex = i;
                break;
            }
        }

        // Turn off running hardware until user clicks glyph button
        unbindCurrentToy(true);
        if (GlyphService.getInstance() != null) {
            GlyphService.getInstance().turnOffMatrix();
        }

        notifyToyChanged(toy);
    }

    private void notifyToyChanged(ActiveToy toy) {
        Intent intent = new Intent(ACTION_TOY_CHANGED);
        intent.setPackage(mContext.getPackageName());
        intent.putExtra("package", toy.packageName);
        intent.putExtra("service", toy.serviceName);
        try {
            mContext.sendBroadcastAsUser(intent, UserHandle.ALL);
        } catch (Exception e) {
            mContext.sendBroadcast(intent);
        }
    }

    private static ActiveToy activeToyFromCursor(Cursor cursor) {
        long id = cursor.getLong(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_ID));
        String pkg = cursor.getString(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_PACKAGE_NAME));
        String svc = cursor.getString(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_SERVICE_NAME));
        int img = cursor.getInt(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_PREVIEW_RES_ID));
        int name = cursor.getInt(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_TOY_NAME_RES_ID));
        boolean lp = cursor.getInt(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_HAS_LONGPRESS)) == 1;
        return new ActiveToy(id, pkg, svc, img, name, lp);
    }

    public synchronized boolean hasAlwaysOnToy() {
        return GlyphToyDatabaseHelper.getInstance(mContext).getActiveAodToyComponent() != null;
    }

    public synchronized ActiveToy getAodToy() {
        if (!isGlyphToysEnabled()) return null;
        ComponentName aodComponent = GlyphToyDatabaseHelper.getInstance(mContext).getActiveAodToyComponent();
        if (aodComponent == null) return null;

        GlyphToyDatabaseHelper dbHelper = GlyphToyDatabaseHelper.getInstance(mContext);
        try (Cursor cursor = dbHelper.getToyCursor(aodComponent.getPackageName(),
                aodComponent.getClassName())) {
            if (cursor.moveToFirst()) {
                return activeToyFromCursor(cursor);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error finding AOD toy: " + e.getMessage());
        }
        return null;
    }

    public synchronized void switchToAlwaysOnToy() {
        ActiveToy aodToy = getAodToy();
        if (aodToy != null) {
            Log.i(TAG, "Switching to Always On toy: " + aodToy.packageName + "/" + aodToy.serviceName);
            bindToyService(aodToy, Constants.EVENT_AOD);
        } else {
            unbindCurrentToy();
        }
    }

    public synchronized void onScreenOff() {
        Log.i(TAG, "onScreenOff: device screen turned off");
        if (GlyphService.isMusicVisualizerActive()) {
            Log.i(TAG, "onScreenOff: music visualizer active, keeping visualizer running");
            return;
        }
        ActiveToy aodToy = getAodToy();
        if (aodToy != null) {
            if (mCurrentBoundComponent != null && mCurrentBoundComponent.equals(aodToy.getComponent())) {
                mIsToyRunningByButton = false;
                mIsAodToyRunning = true;
                if (GlyphService.getInstance() != null) {
                    GlyphService.getInstance().clearToyTimeout();
                }
                sendEventToCurrentToy(Constants.EVENT_AOD);
            } else {
                bindToyService(aodToy, Constants.EVENT_AOD);
            }
        } else {
            sendEventToCurrentToy(Constants.EVENT_AOD);
        }
    }

    public synchronized void onScreenOn() {
        if (isBuiltInComponent(mCurrentBoundComponent)) {
            Log.i(TAG, "onScreenOn: sending EVENT_CHANGE to active built-in toy");
            sendEventToCurrentToy(Constants.EVENT_CHANGE);
        }
    }

    private synchronized void bindToyService(ActiveToy toy) {
        bindToyService(toy, Constants.EVENT_CHANGE);
    }

    private synchronized void bindToyService(ActiveToy toy, String initialEvent) {
        ComponentName component = new ComponentName(toy.packageName, toy.serviceName);
        cancelPendingBindWorkLocked();
        if (mCurrentBoundComponent != null && mCurrentBoundComponent.equals(component) && mCurrentToyMessenger != null) {
            Log.i(TAG, "Toy already bound: " + component + ", sending event " + initialEvent);
            mIsAodToyRunning = Constants.EVENT_AOD.equals(initialEvent);
            mIsToyRunningByButton = !mIsAodToyRunning;
            if (isBuiltInComponent(component) || Constants.EVENT_AOD.equals(initialEvent)) {
                sendEventToCurrentToy(initialEvent != null ? initialEvent : Constants.EVENT_CHANGE);
            }
            if (GlyphService.getInstance() != null) {
                GlyphService.getInstance().clearToyTimeout();
                GlyphService.getInstance().startToyTimeout();
            }
            return;
        }

        int outgoingUid = getBoundComponentUid();
        boolean hadThirdPartyOutgoing = outgoingUid > 0
                && outgoingUid != android.os.Process.myUid()
                && mCurrentConnection != null;
        // Match stock NtThirdParty (GlyphStateManager): unbind the outgoing toy
        // BEFORE binding the replacement so same-package toys finish onUnbind
        // or closeSession before the new toy opens its session on the same UID.
        if (mCurrentConnection != null) {
            if (mCurrentToyMessenger != null) sendEventToCurrentToy(Constants.EVENT_ACTION_UP);
            unbindConnection(mCurrentConnection);
            mCurrentConnection = null;
            mCurrentToyMessenger = null;
        }
        mCurrentBoundComponent = null;
        mCurrentToyActivitySeen = false;
        GlyphService.onToyStarted(outgoingUid);

        mIsAodToyRunning = Constants.EVENT_AOD.equals(initialEvent);
        mIsToyRunningByButton = !mIsAodToyRunning;
        if (mIsAodToyRunning && GlyphService.getInstance() != null) {
            GlyphService.getInstance().clearToyTimeout();
        }

        final int generation = ++mBindGeneration;
        Runnable doBind = () -> performBindToyService(toy, component, initialEvent, generation, false);
        if (hadThirdPartyOutgoing) {
            // Stock waits 32ms (rzk.awx = 0x20L) after ending the outgoing toy
            // so its teardown/closeSession finishes before the new toy connects.
            // Keep mCurrentBoundComponent null during this window so trailing
            // frames from the retiring toy (even same-UID) are rejected.
            mPendingBindRunnable = doBind;
            mHandler.postDelayed(doBind, THIRD_PARTY_REBIND_DELAY_MS);
        } else {
            performBindToyService(toy, component, initialEvent, generation, false);
        }
    }

    private void cancelPendingBindWorkLocked() {
        if (mPendingBindRunnable != null) {
            mHandler.removeCallbacks(mPendingBindRunnable);
            mPendingBindRunnable = null;
        }
        if (mThirdPartyRegisterWatchdog != null) {
            mHandler.removeCallbacks(mThirdPartyRegisterWatchdog);
            mThirdPartyRegisterWatchdog = null;
        }
    }

    private synchronized void scheduleThirdPartyRegisterWatchdogLocked(ActiveToy toy,
            ComponentName component, String initialEvent, int generation) {
        if (mThirdPartyRegisterWatchdog != null) {
            mHandler.removeCallbacks(mThirdPartyRegisterWatchdog);
        }
        Runnable watchdog = () -> recoverStalledThirdPartyBind(toy, component, initialEvent, generation);
        mThirdPartyRegisterWatchdog = watchdog;
        mHandler.postDelayed(watchdog, THIRD_PARTY_REGISTER_WATCHDOG_MS);
    }

    private synchronized void recoverStalledThirdPartyBind(ActiveToy toy, ComponentName component,
            String initialEvent, int generation) {
        mThirdPartyRegisterWatchdog = null;
        if (generation != mBindGeneration) return;
        if (mCurrentToyActivitySeen) return;
        if (mCurrentConnection == null || !component.equals(mCurrentBoundComponent)) return;

        // Some third-party apps keep a background service bound to GlyphService via the
        // singleton GlyphMatrixManager. On the very first toy activation after boot or
        // force-stop, the toy calls init() on that already-bound ServiceConnection so
        // Android's LoadedApk deduplicates doConnected() and never delivers 
        // onServiceConnected() to the toy's new callback. Unbinding once causes the
        // toy's onUnbind() to call unInit() (clearing the stale ServiceConnection),
        // and re-binding cleanly delivers onServiceConnected() and starts animation.
        Log.i(TAG, "Third-party toy did not register/render on first bind; rebinding once: " + component);
        int outgoingUid = getBoundComponentUid();
        if (mCurrentToyMessenger != null) sendEventToCurrentToy(Constants.EVENT_ACTION_UP);
        unbindConnection(mCurrentConnection);
        mCurrentConnection = null;
        mCurrentToyMessenger = null;
        mCurrentBoundComponent = null;
        mCurrentToyActivitySeen = false;
        GlyphService.onToyStarted(outgoingUid);

        final int rebindGeneration = ++mBindGeneration;
        Runnable doRebind = () -> performBindToyService(toy, component, initialEvent, rebindGeneration, true);
        mPendingBindRunnable = doRebind;
        mHandler.postDelayed(doRebind, THIRD_PARTY_REBIND_DELAY_MS);
    }

    private synchronized void performBindToyService(ActiveToy toy, ComponentName component,
            String initialEvent, int generation, boolean isRetry) {
        if (generation != mBindGeneration) return;
        mPendingBindRunnable = null;
        // Publish the requested owner before binding. Some toys submit their
        // first frame from onCreate/onBind, before Android delivers
        // onServiceConnected; those frames should already belong to this toy.
        mCurrentBoundComponent = component;
        mCurrentToyActivitySeen = false;

        Intent intent = new Intent(Constants.ACTION_GLYPH_TOY);
        intent.setComponent(component);
        intent.setPackage(toy.packageName);
        intent.putExtra("isAod", Constants.EVENT_AOD.equals(initialEvent));

        mCurrentConnection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                synchronized (GlyphTouchButtonManager.this) {
                    if (mCurrentConnection != this) {
                        try { mContext.unbindService(this); } catch (Exception ignored) { }
                        return;
                    }
                    Log.i(TAG, "Toy service connected: " + name);
                    mCurrentBoundComponent = name;
                    mIsAodToyRunning = Constants.EVENT_AOD.equals(initialEvent);
                    mIsToyRunningByButton = !mIsAodToyRunning;
                    // Built-in toys render in response to initialEvent. Third-party
                    // SDK toys render their initial state automatically on bind /
                    // registerMatrixSDK; sending EVENT_CHANGE to them simulates a
                    // long-press (matching stock NtThirdParty).
                    if (service != null) {
                        mCurrentToyMessenger = new Messenger(service);
                        if (isBuiltInComponent(name) || Constants.EVENT_AOD.equals(initialEvent)) {
                            sendEventToCurrentToy(initialEvent != null ? initialEvent : Constants.EVENT_CHANGE);
                        }
                        mPendingInitialEvent = false;
                    }
                    if (!isRetry && !isBuiltInComponent(name) && !mCurrentToyActivitySeen) {
                        scheduleThirdPartyRegisterWatchdogLocked(toy, component, initialEvent, generation);
                    }
                }
                if (GlyphService.getInstance() != null) {
                    GlyphService.getInstance().clearToyTimeout();
                    GlyphService.getInstance().startToyTimeout();
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                synchronized (GlyphTouchButtonManager.this) {
                    if (mCurrentConnection != this) return;
                    Log.i(TAG, "Toy service disconnected: " + name);
                    if (mThirdPartyRegisterWatchdog != null) {
                        mHandler.removeCallbacks(mThirdPartyRegisterWatchdog);
                        mThirdPartyRegisterWatchdog = null;
                    }
                    mCurrentToyMessenger = null;
                    mCurrentBoundComponent = null;
                    mCurrentToyActivitySeen = false;
                    mIsAodToyRunning = false;
                }
            }
        };

        try {
            boolean bound = mContext.bindServiceAsUser(intent, mCurrentConnection,
                    Context.BIND_AUTO_CREATE, Process.myUserHandle());
            if (!bound) {
                Log.w(TAG, "Could not bind toy service " + component);
                mCurrentConnection = null;
                mCurrentBoundComponent = null;
                mIsToyRunningByButton = false;
                mIsAodToyRunning = false;
                GlyphService.onToyStopped();
                return;
            }
            if (GlyphService.getInstance() != null) {
                GlyphService.getInstance().clearToyTimeout();
                GlyphService.getInstance().startToyTimeout();
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to bind toy service " + component + ": " + e.getMessage());
            mCurrentConnection = null;
            mCurrentBoundComponent = null;
            mIsToyRunningByButton = false;
            mIsAodToyRunning = false;
            GlyphService.onToyStopped();
        }
    }

    private void unbindConnection(ServiceConnection connection) {
        if (connection == null) return;
        try { mContext.unbindService(connection); } catch (Exception ignored) { }
    }

    private int getBoundComponentUid() {
        ComponentName bound = mCurrentBoundComponent;
        if (bound == null) return -1;
        if (bound.getPackageName().equals(mContext.getPackageName())) {
            return Process.myUid();
        }
        try {
            return mContext.getPackageManager().getApplicationInfo(bound.getPackageName(), 0).uid;
        } catch (Exception ignored) {
            return -1;
        }
    }

    public synchronized void unbindCurrentToy(boolean resetRunningByButton) {
        boolean wasActive = mIsToyRunningByButton || mIsAodToyRunning
                || mCurrentConnection != null || mCurrentToyMessenger != null
                || mPendingBindRunnable != null;
        int stoppedUid = getBoundComponentUid();
        ++mBindGeneration;
        cancelPendingBindWorkLocked();
        mIsDown = false;
        mIsLongPressTriggered = false;
        mHandler.removeCallbacks(mLongPressRunnable);
        mIsAodToyRunning = false;
        if (resetRunningByButton) {
            mIsToyRunningByButton = false;
        }
        if (mCurrentConnection != null) {
            if (mCurrentToyMessenger != null) sendEventToCurrentToy(Constants.EVENT_ACTION_UP);
            unbindConnection(mCurrentConnection);
            mCurrentConnection = null;
            mCurrentToyMessenger = null;
        }
        mCurrentBoundComponent = null;
        mCurrentToyActivitySeen = false;
        mPendingInitialEvent = false;
        if (wasActive) GlyphService.onToyStopped(stoppedUid);
    }

    public synchronized void unbindCurrentToy() {
        unbindCurrentToy(true);
    }

    public synchronized void notifyToyFrameSubmitted(int callerUid) {
        if (mCurrentBoundComponent == null) return;
        if (getBoundComponentUid() != callerUid) return;
        mCurrentToyActivitySeen = true;
        if (mThirdPartyRegisterWatchdog != null) {
            mHandler.removeCallbacks(mThirdPartyRegisterWatchdog);
            mThirdPartyRegisterWatchdog = null;
        }
    }

    public synchronized void notifyToyRegistered(int callerUid) {
        if (mCurrentBoundComponent == null) return;
        try {
            int boundUid = mContext.getPackageManager()
                    .getApplicationInfo(mCurrentBoundComponent.getPackageName(), 0).uid;
            if (boundUid != callerUid) {
                return;
            }
        } catch (Exception e) {
            return;
        }

        mCurrentToyActivitySeen = true;
        if (mThirdPartyRegisterWatchdog != null) {
            mHandler.removeCallbacks(mThirdPartyRegisterWatchdog);
            mThirdPartyRegisterWatchdog = null;
        }

        Log.i(TAG, "Bound toy SDK registered/opened session for: " + mCurrentBoundComponent);
        // Do not send EVENT_CHANGE to third-party toys here: in the Nothing
        // Glyph Toy SDK, EVENT_CHANGE is the long-press action and third-party
        // toys already render their initial frame right after registration.
        if (isBuiltInComponent(mCurrentBoundComponent) && mPendingInitialEvent
                && mCurrentToyMessenger != null) {
            sendEventToCurrentToy(Constants.EVENT_CHANGE);
        }
        mPendingInitialEvent = false;
    }

    public void sendEventToCurrentToy(String eventName) {
        Messenger messenger = mCurrentToyMessenger;
        if (messenger == null) return;
        sendEvent(messenger, eventName);
    }

    /**
     * Sends a genuine long press to the active toy. Built-in toys receive a
     * dedicated {@link Constants#EVENT_LONG_PRESS} so they can distinguish a
     * real long press from the initial bind / screen-on {@link
     * Constants#EVENT_CHANGE}. Third-party SDK toys only understand
     * {@code EVENT_CHANGE}, which is the SDK's long-press action.
     */
    public void sendLongPressToCurrentToy() {
        Messenger messenger = mCurrentToyMessenger;
        if (messenger == null) return;
        String event = isBuiltInComponent(mCurrentBoundComponent)
                ? Constants.EVENT_LONG_PRESS
                : Constants.EVENT_CHANGE;
        sendEvent(messenger, event);
    }

    private void sendEvent(Messenger messenger, String eventName) {
        try {
            Message msg = Message.obtain();
            msg.what = Constants.MSG_GLYPH_TOY;
            Bundle data = new Bundle();
            data.putString(Constants.MSG_GLYPH_TOY_DATA, eventName);
            msg.setData(data);
            messenger.send(msg);
            Log.d(TAG, "Sent event '" + eventName + "' to active toy");
        } catch (Exception e) {
            Log.e(TAG, "Failed to send event to toy: " + e.getMessage());
        }
    }

    public void vibrateLightPress() {
        vibrateEffect(VibrationEffect.EFFECT_CLICK, 20);
    }

    public void vibrateLightRelease() {
        vibrateEffect(VibrationEffect.EFFECT_TICK, 15);
    }

    public void vibrateHeavy() {
        vibrateEffect(VibrationEffect.EFFECT_HEAVY_CLICK, 60);
    }

    private void vibrateEffect(int effectId, long fallbackMs) {
        if (mVibrator != null && mVibrator.hasVibrator()) {
            try {
                mVibrator.vibrate(VibrationEffect.createPredefined(effectId));
            } catch (Exception e) {
                mVibrator.vibrate(VibrationEffect.createOneShot(fallbackMs, VibrationEffect.DEFAULT_AMPLITUDE));
            }
        }
    }

}
