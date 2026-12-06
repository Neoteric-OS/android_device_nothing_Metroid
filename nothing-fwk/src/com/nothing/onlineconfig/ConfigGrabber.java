/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.onlineconfig;

import android.content.Context;

import org.json.JSONArray;

public class ConfigGrabber {

    private final String mProjectName;

    public ConfigGrabber(Context context, String projectName) {
        mProjectName = projectName;
    }

    String getProjectName() {
        return mProjectName;
    }

    public JSONArray grabConfig() {
        return null;
    }
}
