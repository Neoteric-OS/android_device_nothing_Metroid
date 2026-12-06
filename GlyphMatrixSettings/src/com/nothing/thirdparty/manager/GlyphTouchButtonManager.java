/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty.manager;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.db.GlyphToyDatabaseHelper;
import com.nothing.thirdparty.hardware.GlyphTouchInputProcessor;
import com.nothing.thirdparty.hardware.GlyphTouchInputProcessor.TouchInputSource;

import java.util.ArrayList;
import java.util.List;

/**
 * Coordinates the active Glyph Toy queue, selection/cycling, Always-On toy
 * transitions, touch input processing ({@link GlyphTouchInputProcessor}),
 * and toy service binding ({@link GlyphToyBinder}).
 */
public class GlyphTouchButtonManager {

    private static final String TAG = "GlyphTouchButton";

    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final GlyphToyBinder mToyBinder;
    private final GlyphTouchInputProcessor mInputProcessor;

    private volatile boolean mRunning = false;
    private volatile boolean mAodResumePending = false;
    private ComponentName mLastAodToyComponent;
    private final List<ActiveToy> mActiveToys = new ArrayList<>();
    private int mCurrentToyIndex = -1;
    private boolean mSelectedToyNeedsActivation;

    public static class ActiveToy {
        public final String packageName;
        public final String serviceName;
        private final ComponentName mComponent;

        public ActiveToy(String packageName, String serviceName) {
            this.packageName = packageName;
            this.serviceName = serviceName;
            this.mComponent = new ComponentName(packageName, serviceName);
        }

        public ComponentName getComponent() {
            return mComponent;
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

    public GlyphTouchButtonManager(Context context) {
        mContext = context;
        mToyBinder = new GlyphToyBinder(context, mHandler);
        mInputProcessor = new GlyphTouchInputProcessor(context, mHandler,
                new GlyphTouchInputProcessor.Listener() {
                    @Override
                    public boolean isEnabled() {
                        GlyphService service = GlyphService.getInstance();
                        return isGlyphToysEnabled()
                                && !(service != null && service.isExternalMirrorActive());
                    }

                    @Override
                    public void onInteractionStarted() {
                        mToyBinder.setToyRunningByButton(true);
                        GlyphService service = GlyphService.getInstance();
                        if (service != null) {
                            service.clearToyTimeout();
                            service.startToyTimeout();
                            service.connectHal();
                        }
                    }

                    @Override
                    public void onShortPress() {
                        cycleToNextToy();
                    }

                    @Override
                    public void onLongPress() {
                        sendLongPressToCurrentToy();
                    }

                    @Override
                    public void onActionDown() {
                        sendEventToCurrentToy(Constants.EVENT_ACTION_DOWN);
                    }

                    @Override
                    public void onActionUp() {
                        sendEventToCurrentToy(Constants.EVENT_ACTION_UP);
                    }
                });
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
        Log.i(TAG, "Active toys: " + mActiveToys.size()
                + ", selected needs activation: " + mSelectedToyNeedsActivation);
    }

    public void stop() {
        mRunning = false;
        mAodResumePending = false;
        unbindCurrentToy();
    }

    private boolean isGlyphToysEnabled() {
        return Settings.Secure.getInt(mContext.getContentResolver(),
                Constants.GLYPH_TOYS_ENABLED, 1) == 1;
    }

    public ComponentName getCurrentBoundComponent() {
        return mToyBinder.getCurrentBoundComponent();
    }

    public int getCurrentBoundUid() {
        return mToyBinder.getCurrentBoundUid();
    }

    public boolean isToyRunningByButton() {
        return mToyBinder.isToyRunningByButton();
    }

    public boolean isAodToyRunning() {
        return mToyBinder.isAodToyRunning();
    }

    public boolean hasPendingAodResume() {
        return mAodResumePending;
    }

    public void markAodResumePending() {
        mAodResumePending = true;
    }

    public void clearPendingAodResume() {
        mAodResumePending = false;
    }

    public boolean isToyHandoffInProgress() {
        return mToyBinder.isToyHandoffInProgress();
    }

    public void setToyRunningByButton(boolean running) {
        mToyBinder.setToyRunningByButton(running);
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

        ComponentName boundComponent = mToyBinder.getCurrentBoundComponent();
        if (boundComponent != null) {
            boolean currentStillActive = false;
            for (ActiveToy at : mActiveToys) {
                if (at.getComponent().equals(boundComponent)) {
                    currentStillActive = true;
                    break;
                }
            }
            if (!currentStillActive && mToyBinder.isAodToyRunning()) {
                ActiveToy configuredAod = getAodToy();
                if (configuredAod != null && configuredAod.getComponent().equals(boundComponent)) {
                    currentStillActive = true;
                }
            }
            if (!currentStillActive) {
                Log.i(TAG, "Currently bound toy was disabled or removed: " + boundComponent
                        + ", cutting it off immediately");
                unbindCurrentToy(true);
                if (GlyphService.getInstance() != null) {
                    GlyphService.getInstance().turnOffMatrix();
                }
            }
        }

        if (!mActiveToys.isEmpty()) {
            String selectedStr = Settings.Secure.getString(mContext.getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY);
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
                ActiveToy first = mActiveToys.get(0);
                Settings.Secure.putString(mContext.getContentResolver(),
                        Constants.GLYPH_SELECTED_TOY, first.getComponent().flattenToString());
                mCurrentToyIndex = 0;
            } else {
                mCurrentToyIndex = foundIdx;
            }
            if (!mToyBinder.hasActiveConnectionOrState()) {
                mSelectedToyNeedsActivation = true;
            }
        } else {
            mCurrentToyIndex = -1;
            mSelectedToyNeedsActivation = false;
            mAodResumePending = false;
            Settings.Secure.putString(mContext.getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY, "");
            unbindCurrentToy();
            if (GlyphService.getInstance() != null) {
                GlyphService.getInstance().turnOffMatrix();
            }
        }

        if (!isGlyphToysEnabled()) {
            mSelectedToyNeedsActivation = false;
            mAodResumePending = false;
            if (mToyBinder.hasActiveConnectionOrState()) {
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
        String selectedStr = Settings.Secure.getString(mContext.getContentResolver(),
                Constants.GLYPH_SELECTED_TOY);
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
        mAodResumePending = false;
        mToyBinder.setToyRunningByButton(true);
        ActiveToy toy = getSelectedToy();
        if (toy == null) {
            Log.w(TAG, "triggerCurrentToy: no active toy found to trigger");
            return;
        }

        GlyphService service = GlyphService.getInstance();
        if (service != null) {
            service.startToyTimeout();
            service.connectHal();
        }

        ComponentName component = toy.getComponent();
        Log.i(TAG, "triggerCurrentToy: activating toy " + component);
        mToyBinder.bindToy(toy, Constants.EVENT_CHANGE);
    }

    public void handleTouchEvent(String ev) {
        mInputProcessor.handleTouchEvent(ev);
    }

    public void handleKeyEvent(int keyCode, int action) {
        Log.d(TAG, "handleKeyEvent: keyCode=" + keyCode + ", action=" + action + ", source=BROADCAST");
        mInputProcessor.handleKeyEvent(keyCode, action, TouchInputSource.BROADCAST);
    }

    public void handleRawKeyEvent(int keyCode, int action) {
        Log.d(TAG, "handleRawKeyEvent: keyCode=" + keyCode + ", action=" + action + ", source=RAW");
        mInputProcessor.handleKeyEvent(keyCode, action, TouchInputSource.RAW);
    }

    public synchronized void cycleToNextToy() {
        Log.i(TAG, "cycleToNextToy: called, active toys=" + mActiveToys.size()
                + ", selectedNeedsActivation=" + mSelectedToyNeedsActivation);
        if (!isGlyphToysEnabled()) {
            Log.d(TAG, "cycleToNextToy: Glyph toys disabled");
            return;
        }
        mAodResumePending = false;
        mToyBinder.setToyRunningByButton(true);
        refreshActiveToys();
        if (mActiveToys.isEmpty()) {
            Log.w(TAG, "cycleToNextToy: No active toys to cycle");
            return;
        }

        if (mSelectedToyNeedsActivation && mToyBinder.isDisconnected()) {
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
            Settings.Secure.putString(mContext.getContentResolver(),
                    Constants.GLYPH_SELECTED_TOY, onlyToy.getComponent().flattenToString());
            GlyphToyDatabaseHelper.getInstance(mContext).setToySelected(
                    onlyToy.packageName, onlyToy.serviceName);
            Log.i(TAG, "Only one enabled toy; activating "
                    + onlyToy.packageName + "/" + onlyToy.serviceName);
            triggerCurrentToy();
            notifyToyChanged(onlyToy);
            return;
        }

        mCurrentToyIndex = (mCurrentToyIndex + 1) % mActiveToys.size();
        ActiveToy nextToy = mActiveToys.get(mCurrentToyIndex);
        Log.i(TAG, "Switched to toy [" + mCurrentToyIndex + "]: "
                + nextToy.packageName + "/" + nextToy.serviceName);

        Settings.Secure.putString(mContext.getContentResolver(),
                Constants.GLYPH_SELECTED_TOY, nextToy.getComponent().flattenToString());
        GlyphToyDatabaseHelper.getInstance(mContext).setToySelected(
                nextToy.packageName, nextToy.serviceName);

        if (GlyphService.getInstance() != null) {
            GlyphService.getInstance().startToyTimeout();
            GlyphService.getInstance().connectHal();
        }

        mToyBinder.bindToy(nextToy, Constants.EVENT_CHANGE);
        notifyToyChanged(nextToy);
    }

    public synchronized void selectToy(ActiveToy toy) {
        mAodResumePending = false;
        mToyBinder.setToyRunningByButton(false);
        if (toy == null) return;
        mSelectedToyNeedsActivation = true;

        Settings.Secure.putString(mContext.getContentResolver(),
                Constants.GLYPH_SELECTED_TOY, toy.getComponent().flattenToString());
        refreshActiveToys();

        unbindCurrentToy(true);
        if (GlyphService.getInstance() != null) {
            GlyphService.getInstance().turnOffMatrix();
        }

        notifyToyChanged(toy);
    }

    public synchronized ActiveToy getAodToy() {
        if (!isGlyphToysEnabled()) return null;
        ComponentName aodComponent = GlyphToyDatabaseHelper.getInstance(mContext)
                .getActiveAodToyComponent();
        if (aodComponent == null) return null;
        mLastAodToyComponent = aodComponent;
        return new ActiveToy(aodComponent.getPackageName(), aodComponent.getClassName());
    }

    public synchronized void switchToAlwaysOnToy() {
        ActiveToy aodToy = getAodToy();
        if (aodToy != null) {
            GlyphService service = GlyphService.getInstance();
            if (service != null && !service.isMatrixEnabled()) {
                return;
            }
            if (service != null && service.isAlwaysOnToyBlocked()) {
                Log.i(TAG, "Higher-priority display active; deferring Always On toy: "
                        + aodToy.packageName + "/" + aodToy.serviceName);
                mAodResumePending = true;
                if (mToyBinder.isAodToyRunning()) {
                    unbindCurrentToy(true);
                }
                return;
            }
            mAodResumePending = false;
            if (service != null) {
                service.connectHal();
            }
            Log.i(TAG, "Switching to Always On toy: " + aodToy.packageName + "/" + aodToy.serviceName);
            mToyBinder.bindToy(aodToy, Constants.EVENT_AOD);
        } else {
            mAodResumePending = false;
            unbindCurrentToy();
        }
    }

    public synchronized void suspendAodToy() {
        if (mToyBinder.isAodToyRunning()) {
            Log.i(TAG, "Suspending Always On toy for higher-priority display");
            mAodResumePending = true;
            unbindCurrentToy(true);
        }
    }

    public synchronized boolean resumeAlwaysOnToyIfPending() {
        if (!mAodResumePending) return false;
        mAodResumePending = false;
        GlyphService service = GlyphService.getInstance();
        if (service != null && (!service.isMatrixEnabled()
                || service.isAlwaysOnToyBlocked())) {
            return false;
        }
        if (mToyBinder.isToyRunningByButton()) {
            return false;
        }
        ActiveToy aodToy = getAodToy();
        if (aodToy == null) {
            return false;
        }
        if (service != null) {
            service.connectHal();
        }
        Log.i(TAG, "Resuming Always On toy: "
                + aodToy.packageName + "/" + aodToy.serviceName);
        mToyBinder.bindToy(aodToy, Constants.EVENT_AOD);
        return true;
    }

    public synchronized void startAlwaysOnToyIfConfigured() {
        GlyphService service = GlyphService.getInstance();
        if (service != null && !service.isMatrixEnabled()) {
            return;
        }
        if (mToyBinder.isToyRunningByButton()) {
            return;
        }
        ActiveToy aodToy = getAodToy();
        if (aodToy == null) {
            return;
        }
        if (service != null && service.isAlwaysOnToyBlocked()) {
            mAodResumePending = true;
            return;
        }
        if (mToyBinder.isAodToyRunning() && mToyBinder.isBoundOrBindingTo(aodToy.getComponent())) {
            return;
        }
        switchToAlwaysOnToy();
    }

    public synchronized void onAlwaysOnToyChanged() {
        onAlwaysOnToyChanged(null);
    }

    public synchronized void onAlwaysOnToyChanged(ComponentName previousAodComponent) {
        ActiveToy aodToy = getAodToy();
        if (aodToy == null) {
            ComponentName previousAod = previousAodComponent != null
                    ? previousAodComponent : mLastAodToyComponent;
            mLastAodToyComponent = null;
            mAodResumePending = false;
            boolean matchesPreviousAod = previousAod != null
                    && mToyBinder.isBoundOrBindingTo(previousAod);
            if (mToyBinder.isAodToyRunning() || matchesPreviousAod) {
                Log.i(TAG, "Always On toy cleared; stopping active toy");
                unbindCurrentToy(true);
            } else if (previousAod != null && !mToyBinder.isToyRunningByButton()) {
                int previousUid = mToyBinder.resolveUid(previousAod);
                if (previousUid > 0) {
                    GlyphService.onToyStopped(previousUid);
                }
            }
            return;
        }
        GlyphService service = GlyphService.getInstance();
        if (service != null && !service.isMatrixEnabled()) {
            return;
        }
        if (mToyBinder.isAodToyRunning() && mToyBinder.isBoundOrBindingTo(aodToy.getComponent())) {
            return;
        }
        switchToAlwaysOnToy();
    }

    public synchronized void onScreenOff() {
        Log.i(TAG, "onScreenOff: device screen turned off");
        GlyphService service = GlyphService.getInstance();
        if (service != null && !service.isMatrixEnabled()) {
            return;
        }
        if (mToyBinder.isToyRunningByButton()) {
            Log.i(TAG, "onScreenOff: button toy active, keeping it running until timeout");
            return;
        }
        ActiveToy aodToy = getAodToy();
        if (aodToy == null) {
            return;
        }
        if (service != null && service.isAlwaysOnToyBlocked()) {
            Log.i(TAG, "onScreenOff: higher-priority display active, deferring Always On toy");
            mAodResumePending = true;
            return;
        }
        if (mToyBinder.isAodToyRunning() && mToyBinder.isBoundOrBindingTo(aodToy.getComponent())) {
            return;
        }
        mAodResumePending = false;
        mToyBinder.bindToy(aodToy, Constants.EVENT_AOD);
    }

    public synchronized void unbindCurrentToy(boolean resetRunningByButton) {
        mToyBinder.unbind(resetRunningByButton, mInputProcessor::resetPressState);
    }

    public synchronized void unbindCurrentToy() {
        unbindCurrentToy(true);
    }

    public void notifyToyFrameSubmitted(int callerUid) {
        mToyBinder.notifyActivitySeen(callerUid, false);
    }

    public void notifyToyRegistered(int callerUid) {
        mToyBinder.notifyActivitySeen(callerUid, true);
    }

    public void sendEventToCurrentToy(String eventName) {
        mToyBinder.sendEvent(eventName);
    }

    public void sendLongPressToCurrentToy() {
        mToyBinder.sendLongPress();
    }

    private void notifyToyChanged(ActiveToy toy) {
        Intent intent = new Intent(Constants.ACTION_TOY_CHANGED);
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
        String pkg = cursor.getString(
                cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_PACKAGE_NAME));
        String svc = cursor.getString(
                cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_SERVICE_NAME));
        return new ActiveToy(pkg, svc);
    }
}
