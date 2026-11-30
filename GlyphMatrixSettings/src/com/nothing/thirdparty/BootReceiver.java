/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.nothing.thirdparty.constants.Constants;

public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "GlyphBootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            Log.i(TAG, "Starting GlyphService on boot completed");
            GlyphService.startAllServices(context);
            try {
                context.startService(new Intent(context, GlyphService.class)
                        .setAction(Constants.ACTION_SYNC_ALWAYS_ON_TOY));
            } catch (Exception e) {
                Log.w(TAG, "Failed to sync Always-On toy on boot: " + e.getMessage());
            }
        }
    }
}
