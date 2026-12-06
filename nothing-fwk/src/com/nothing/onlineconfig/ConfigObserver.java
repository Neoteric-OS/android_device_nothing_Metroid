/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.onlineconfig;

import android.content.Context;
import android.os.Handler;

import org.json.JSONArray;

public class ConfigObserver {

    public interface ConfigUpdater {
        void updateConfig(JSONArray configJSONArray);
    }

    public ConfigObserver(Context context, Handler handler, ConfigUpdater updater,
            String projectName) {
    }

    public void register() {
    }

    public void unregister() {
    }

    public void onChange() {
    }

    public void onChange(boolean selfChange) {
    }
}
