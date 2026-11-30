/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.tiles;

import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;

public class GlyphMatrixTileService extends TileService {
    @Override public void onStartListening() {
        super.onStartListening();
        updateTile();
    }
    @Override public void onClick() {
        super.onClick();
        boolean enabled = Settings.Global.getInt(getContentResolver(),
                Constants.GLYPH_MATRIX_ENABLE, 1) != 1;
        Settings.Global.putInt(getContentResolver(), Constants.GLYPH_MATRIX_ENABLE, enabled ? 1 : 0);
        GlyphService service = GlyphService.getInstance();
        if (service != null) {
            service.updateSettings();
            if (!enabled) service.turnOffMatrix();
        } else if (enabled) {
            GlyphService.startAllServices(this);
        }
        updateTile(enabled);
    }
    private void updateTile() {
        boolean enabled = Settings.Global.getInt(getContentResolver(),
                Constants.GLYPH_MATRIX_ENABLE, 1) == 1;
        updateTile(enabled);
    }
    private void updateTile(boolean enabled) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
