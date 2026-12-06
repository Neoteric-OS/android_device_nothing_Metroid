/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.kafka;

import android.content.Context;
import android.os.Handler;

public class EventObserver {

    public interface EventCallback {
        void updateEvent(String event);
    }

    public EventObserver(Context context, Handler handler, String eventName) {
    }

    public void register(EventCallback callback) {
    }

    public void register(EventCallback callback, boolean notifyForDescendants) {
    }

    public void unregister() {
    }
}
