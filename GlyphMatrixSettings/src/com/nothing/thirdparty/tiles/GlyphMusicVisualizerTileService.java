/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.tiles;

import android.content.Intent;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.services.GlyphMusicVisualizerService;

public class GlyphMusicVisualizerTileService extends TileService {
    @Override public void onStartListening() { super.onStartListening(); updateTile(); }
    @Override public void onClick() {
        boolean enabled = Settings.Secure.getInt(getContentResolver(), Constants.MUSIC_VISUALIZER_ENABLED, 0) == 1;
        enabled = !enabled;
        Settings.Secure.putInt(getContentResolver(), Constants.MUSIC_VISUALIZER_ENABLED, enabled ? 1 : 0);
        startService(new Intent(this, GlyphMusicVisualizerService.class));
        getQsTile().setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        getQsTile().updateTile();
    }
    private void updateTile() {
        boolean enabled = Settings.Secure.getInt(getContentResolver(), Constants.MUSIC_VISUALIZER_ENABLED, 0) == 1;
        getQsTile().setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        getQsTile().updateTile();
    }
}
