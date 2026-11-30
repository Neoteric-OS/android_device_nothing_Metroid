/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.tiles;

import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;

public class GlyphTorchTileService extends TileService {
    private boolean mActive;
    @Override public void onClick() {
        super.onClick();
        mActive = !mActive;
        GlyphService service = GlyphService.getInstance();
        if (service != null) {
            service.setTorchActive(mActive);
        } else {
            Intent intent = new Intent(this, GlyphService.class);
            intent.setAction(Constants.ACTION_SET_GLYPH_TORCH);
            intent.putExtra(Constants.EXTRA_GLYPH_TORCH_ACTIVE, mActive);
            startService(intent);
        }
        updateTile();
    }
    @Override public void onStartListening() {
        super.onStartListening();
        mActive = GlyphService.isTorchActive();
        updateTile();
    }
    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(mActive ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
