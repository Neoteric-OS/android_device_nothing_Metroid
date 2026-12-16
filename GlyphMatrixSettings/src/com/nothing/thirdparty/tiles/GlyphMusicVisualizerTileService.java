/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.tiles;

import android.content.Intent;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.services.GlyphMusicVisualizerService;

public class GlyphMusicVisualizerTileService extends TileService {
    @Override public void onStartListening() { super.onStartListening(); updateTile(); }
    @Override public void onClick() {
        super.onClick();
        int defaultVal = getResources().getBoolean(R.bool.default_glyph_music_visualizer_enabled) ? 1 : 0;
        boolean enabled = Settings.Secure.getInt(getContentResolver(), Constants.MUSIC_VISUALIZER_ENABLED, defaultVal) != 1;
        Settings.Secure.putInt(getContentResolver(), Constants.MUSIC_VISUALIZER_ENABLED, enabled ? 1 : 0);
        if (enabled) {
            startService(new Intent(this, GlyphMusicVisualizerService.class));
        }
        updateTile(enabled);
    }
    private void updateTile() {
        int defaultVal = getResources().getBoolean(R.bool.default_glyph_music_visualizer_enabled) ? 1 : 0;
        boolean enabled = Settings.Secure.getInt(getContentResolver(), Constants.MUSIC_VISUALIZER_ENABLED, defaultVal) == 1;
        updateTile(enabled);
    }
    private void updateTile(boolean enabled) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
