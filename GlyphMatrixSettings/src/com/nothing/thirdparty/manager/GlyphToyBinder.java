/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.manager;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.util.Log;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.manager.GlyphTouchButtonManager.ActiveToy;

/**
 * Manages the active Glyph Toy {@link ServiceConnection} and {@link Messenger},
 * including third-party handoff spacing, stalled-bind watchdog recovery,
 * bound-UID caching, and toy event dispatch.
 */
final class GlyphToyBinder {
    private static final String TAG = "GlyphToyBinder";
    private static final long THIRD_PARTY_REGISTER_WATCHDOG_MS = 600L;
    private static final long THIRD_PARTY_REBIND_DELAY_MS = 32L;

    private final Context mContext;
    private final Handler mHandler;

    private volatile boolean mIsToyRunningByButton = false;
    private volatile boolean mIsAodToyRunning = false;
    private volatile Messenger mCurrentToyMessenger;
    private volatile ServiceConnection mCurrentConnection;
    private volatile ComponentName mCurrentBoundComponent;
    private volatile ComponentName mPendingBindComponent;
    private volatile int mCurrentBoundUid = -1;
    private Runnable mPendingBindRunnable;
    private Runnable mThirdPartyRegisterWatchdog;
    private volatile boolean mCurrentToyActivitySeen = false;
    private int mBindGeneration = 0;

    GlyphToyBinder(Context context, Handler handler) {
        mContext = context;
        mHandler = handler;
    }

    ComponentName getCurrentBoundComponent() {
        return mCurrentBoundComponent;
    }

    int getCurrentBoundUid() {
        return mCurrentBoundUid;
    }

    boolean isToyRunningByButton() {
        return mIsToyRunningByButton;
    }

    boolean isAodToyRunning() {
        return mIsAodToyRunning;
    }

    boolean isToyHandoffInProgress() {
        return mPendingBindRunnable != null;
    }

    boolean hasActiveConnectionOrState() {
        return mCurrentBoundComponent != null || mCurrentConnection != null
                || mIsToyRunningByButton || mIsAodToyRunning;
    }

    boolean isConnectedTo(ComponentName component) {
        return mCurrentBoundComponent != null && mCurrentBoundComponent.equals(component)
                && mCurrentToyMessenger != null;
    }

    boolean isBoundOrBindingTo(ComponentName component) {
        if (component == null) return false;
        return component.equals(mCurrentBoundComponent)
                || component.equals(mPendingBindComponent);
    }

    boolean isDisconnected() {
        return mCurrentToyMessenger == null && mCurrentConnection == null;
    }

    boolean isBuiltInComponent(ComponentName component) {
        return component != null && mContext.getPackageName().equals(component.getPackageName());
    }

    synchronized void setToyRunningByButton(boolean running) {
        mIsToyRunningByButton = running;
        if (!running) {
            mIsAodToyRunning = false;
        }
    }

    synchronized void markRunningByButton(boolean runningByButton, boolean aodRunning) {
        mIsToyRunningByButton = runningByButton;
        mIsAodToyRunning = aodRunning;
    }

    synchronized void bindToy(ActiveToy toy, String initialEvent) {
        ComponentName component = toy.getComponent();
        cancelPendingBindWorkLocked();
        boolean targetIsAod = Constants.EVENT_AOD.equals(initialEvent);
        if (isConnectedTo(component)
                && (isBuiltInComponent(component) || mIsAodToyRunning == targetIsAod)) {
            Log.i(TAG, "Toy already bound: " + component + ", sending event " + initialEvent);
            boolean leavingAod = mIsAodToyRunning && !targetIsAod;
            mIsAodToyRunning = targetIsAod;
            mIsToyRunningByButton = !targetIsAod;
            if (leavingAod) {
                GlyphService.onToyStarted(-1, false);
            }
            if (isBuiltInComponent(component) || targetIsAod) {
                sendEvent(initialEvent != null ? initialEvent : Constants.EVENT_CHANGE);
            }
            if (GlyphService.getInstance() != null) {
                GlyphService.getInstance().startToyTimeout();
            }
            return;
        }

        int outgoingUid = mCurrentBoundUid;
        boolean hadThirdPartyOutgoing = outgoingUid > 0
                && outgoingUid != Process.myUid()
                && mCurrentConnection != null;
        boolean wasButtonToy = mIsToyRunningByButton && !mIsAodToyRunning;
        if (mCurrentConnection != null) {
            if (wasButtonToy && mCurrentToyMessenger != null) sendEvent(Constants.EVENT_ACTION_UP);
            unbindConnection(mCurrentConnection);
            mCurrentConnection = null;
            mCurrentToyMessenger = null;
        }
        setCurrentBoundComponent(null);
        mCurrentToyActivitySeen = false;
        GlyphService.onToyStarted(outgoingUid, Constants.EVENT_AOD.equals(initialEvent));

        mIsAodToyRunning = Constants.EVENT_AOD.equals(initialEvent);
        mIsToyRunningByButton = !mIsAodToyRunning;
        if (mIsAodToyRunning && GlyphService.getInstance() != null) {
            GlyphService.getInstance().clearToyTimeout();
        }

        final int generation = ++mBindGeneration;
        Runnable doBind = () -> performBind(toy, component, initialEvent, generation, false);
        if (hadThirdPartyOutgoing) {
            mPendingBindComponent = component;
            mPendingBindRunnable = doBind;
            mHandler.postDelayed(doBind, THIRD_PARTY_REBIND_DELAY_MS);
        } else {
            performBind(toy, component, initialEvent, generation, false);
        }
    }

    synchronized void unbind(boolean resetRunningByButton, Runnable onResetInput) {
        boolean wasActive = mIsToyRunningByButton || mIsAodToyRunning
                || mCurrentConnection != null || mCurrentToyMessenger != null
                || mPendingBindRunnable != null;
        boolean wasButtonToy = mIsToyRunningByButton && !mIsAodToyRunning;
        int stoppedUid = mCurrentBoundUid;
        ++mBindGeneration;
        cancelPendingBindWorkLocked();
        if (onResetInput != null) onResetInput.run();
        mIsAodToyRunning = false;
        if (resetRunningByButton) {
            mIsToyRunningByButton = false;
        }
        if (mCurrentConnection != null) {
            if (wasButtonToy && mCurrentToyMessenger != null) sendEvent(Constants.EVENT_ACTION_UP);
            unbindConnection(mCurrentConnection);
            mCurrentConnection = null;
            mCurrentToyMessenger = null;
        }
        setCurrentBoundComponent(null);
        mCurrentToyActivitySeen = false;
        if (wasActive) GlyphService.onToyStopped(stoppedUid);
    }

    synchronized void notifyActivitySeen(int callerUid, boolean registered) {
        if (mCurrentBoundComponent == null || mCurrentBoundUid != callerUid) return;
        mCurrentToyActivitySeen = true;
        if (mThirdPartyRegisterWatchdog != null) {
            mHandler.removeCallbacks(mThirdPartyRegisterWatchdog);
            mThirdPartyRegisterWatchdog = null;
        }
        if (registered) {
            Log.i(TAG, "Bound toy SDK registered/opened session for: " + mCurrentBoundComponent);
        }
    }

    void sendEvent(String eventName) {
        Messenger messenger = mCurrentToyMessenger;
        if (messenger == null) return;
        sendMessengerEvent(messenger, eventName);
    }

    void sendLongPress() {
        Messenger messenger = mCurrentToyMessenger;
        if (messenger == null) return;
        String event = isBuiltInComponent(mCurrentBoundComponent)
                ? Constants.EVENT_LONG_PRESS
                : Constants.EVENT_CHANGE;
        sendMessengerEvent(messenger, event);
    }

    private void setCurrentBoundComponent(ComponentName component) {
        mCurrentBoundComponent = component;
        mCurrentBoundUid = resolveUid(component);
    }

    int resolveUid(ComponentName component) {
        if (component == null) return -1;
        if (mContext.getPackageName().equals(component.getPackageName())) {
            return Process.myUid();
        }
        try {
            return mContext.getPackageManager().getApplicationInfo(component.getPackageName(), 0).uid;
        } catch (Exception ignored) {
            return -1;
        }
    }

    private void cancelPendingBindWorkLocked() {
        mPendingBindComponent = null;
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

        Log.i(TAG, "Third-party toy did not register/render on first bind; rebinding once: "
                + component);
        int outgoingUid = mCurrentBoundUid;
        if (mCurrentToyMessenger != null) sendEvent(Constants.EVENT_ACTION_UP);
        unbindConnection(mCurrentConnection);
        mCurrentConnection = null;
        mCurrentToyMessenger = null;
        setCurrentBoundComponent(null);
        mCurrentToyActivitySeen = false;
        GlyphService.onToyStarted(outgoingUid, Constants.EVENT_AOD.equals(initialEvent));

        final int rebindGeneration = ++mBindGeneration;
        Runnable doRebind = () -> performBind(toy, component, initialEvent, rebindGeneration, true);
        mPendingBindComponent = component;
        mPendingBindRunnable = doRebind;
        mHandler.postDelayed(doRebind, THIRD_PARTY_REBIND_DELAY_MS);
    }

    private synchronized void performBind(ActiveToy toy, ComponentName component,
            String initialEvent, int generation, boolean isRetry) {
        if (generation != mBindGeneration) return;
        mPendingBindComponent = null;
        mPendingBindRunnable = null;
        setCurrentBoundComponent(component);
        mCurrentToyActivitySeen = false;

        Intent intent = new Intent(Constants.ACTION_GLYPH_TOY);
        intent.setComponent(component);
        intent.setPackage(toy.packageName);
        intent.putExtra("isAod", Constants.EVENT_AOD.equals(initialEvent));

        mCurrentConnection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                synchronized (GlyphToyBinder.this) {
                    if (mCurrentConnection != this) {
                        try { mContext.unbindService(this); } catch (Exception ignored) { }
                        return;
                    }
                    Log.i(TAG, "Toy service connected: " + name);
                    setCurrentBoundComponent(name);
                    mIsAodToyRunning = Constants.EVENT_AOD.equals(initialEvent);
                    mIsToyRunningByButton = !mIsAodToyRunning;
                    if (service != null) {
                        mCurrentToyMessenger = new Messenger(service);
                        if (isBuiltInComponent(name) || Constants.EVENT_AOD.equals(initialEvent)) {
                            sendEvent(initialEvent != null ? initialEvent : Constants.EVENT_CHANGE);
                        }
                    }
                    if (!isRetry && !isBuiltInComponent(name) && !mCurrentToyActivitySeen) {
                        scheduleThirdPartyRegisterWatchdogLocked(toy, component, initialEvent, generation);
                    }
                }
                if (GlyphService.getInstance() != null) {
                    GlyphService.getInstance().startToyTimeout();
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                int stoppedUid = -1;
                boolean wasActive = false;
                synchronized (GlyphToyBinder.this) {
                    if (mCurrentConnection != this) return;
                    Log.i(TAG, "Toy service disconnected: " + name);
                    if (mThirdPartyRegisterWatchdog != null) {
                        mHandler.removeCallbacks(mThirdPartyRegisterWatchdog);
                        mThirdPartyRegisterWatchdog = null;
                    }
                    stoppedUid = mCurrentBoundUid;
                    wasActive = mIsToyRunningByButton || mIsAodToyRunning
                            || mCurrentBoundComponent != null;
                    mCurrentToyMessenger = null;
                    setCurrentBoundComponent(null);
                    mCurrentToyActivitySeen = false;
                    mIsToyRunningByButton = false;
                    mIsAodToyRunning = false;
                }
                if (wasActive) {
                    GlyphService.onToyStopped(stoppedUid);
                }
            }
        };

        try {
            boolean bound = mContext.bindServiceAsUser(intent, mCurrentConnection,
                    Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT, Process.myUserHandle());
            if (!bound) {
                Log.w(TAG, "Could not bind toy service " + component);
                mCurrentConnection = null;
                setCurrentBoundComponent(null);
                mIsToyRunningByButton = false;
                mIsAodToyRunning = false;
                GlyphService.onToyStopped();
                return;
            }
            if (GlyphService.getInstance() != null) {
                GlyphService.getInstance().startToyTimeout();
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to bind toy service " + component + ": " + e.getMessage());
            mCurrentConnection = null;
            setCurrentBoundComponent(null);
            mIsToyRunningByButton = false;
            mIsAodToyRunning = false;
            GlyphService.onToyStopped();
        }
    }

    private void unbindConnection(ServiceConnection connection) {
        if (connection == null) return;
        try {
            mContext.unbindService(connection);
        } catch (Exception ignored) {
        }
    }

    private static void sendMessengerEvent(Messenger messenger, String eventName) {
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
}
