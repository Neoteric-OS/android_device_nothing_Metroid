/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.tiles;
import com.nothing.thirdparty.GlyphService;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public class GlyphTorchTileService extends TileService {
    private boolean mActive;
    @Override public void onClick() {
        super.onClick();
        mActive = !mActive;
        GlyphService service = GlyphService.getInstance();
        if (service != null) service.setTorchActive(mActive);
        getQsTile().setState(mActive ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        getQsTile().updateTile();
    }
    @Override public void onStartListening() {
        super.onStartListening();
        mActive = GlyphService.isTorchActive();
        getQsTile().setState(mActive ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        getQsTile().updateTile();
    }
}
