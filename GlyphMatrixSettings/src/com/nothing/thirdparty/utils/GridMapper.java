/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

import com.nothing.thirdparty.constants.Constants;

/**
 * Grid coordinate mapping and geometric utilities for Glyph Matrix.
 * Handles circular mask calculations, coordinate conversions, and grid geometry.
 */
public final class GridMapper {
    private GridMapper() {}

    /**
     * Checks if a grid coordinate is within the circular LED mask.
     * The Metroid matrix has 489 physical LEDs arranged in a circle within the 25x25 grid.
     *
     * @param x Grid X coordinate (0-24)
     * @param y Grid Y coordinate (0-24)
     * @return true if this grid position has a physical LED
     */
    public static boolean isInCircularMask(int x, int y) {
        if (x < 0 || x >= Constants.MATRIX_GRID_SIZE || y < 0 || y >= Constants.MATRIX_GRID_SIZE) {
            return false;
        }
        int offset = Constants.ROW_OFFSETS[y];
        return x >= offset && x < Constants.MATRIX_GRID_SIZE - offset;
    }

    /**
     * Gets the physical LED index for a grid coordinate.
     * Returns -1 if the coordinate is not in the circular mask.
     */
    public static int gridToPhysicalIndex(int x, int y) {
        if (!isInCircularMask(x, y)) return -1;

        int idx = 0;
        for (int r = 0; r < y; r++) {
            idx += Constants.MATRIX_GRID_SIZE - 2 * Constants.ROW_OFFSETS[r];
        }
        return idx + (x - Constants.ROW_OFFSETS[y]);
    }

    /**
     * Gets the grid coordinate for a physical LED index.
     * Returns (-1, -1) if index is out of bounds.
     */
    public static int[] physicalIndexToGrid(int physicalIdx) {
        if (physicalIdx < 0 || physicalIdx >= Constants.MATRIX_PHYSICAL_LEDS) {
            return new int[]{-1, -1};
        }

        int idx = 0;
        for (int r = 0; r < Constants.MATRIX_GRID_SIZE; r++) {
            int count = Constants.MATRIX_GRID_SIZE - 2 * Constants.ROW_OFFSETS[r];
            if (idx + count > physicalIdx) {
                int offset = Constants.ROW_OFFSETS[r];
                return new int[]{offset + (physicalIdx - idx), r};
            }
            idx += count;
        }
        return new int[]{-1, -1};
    }

    /**
     * Applies a circular mask to a frame (zeros out pixels outside the circular LED region).
     */
    public static void applyCircularMask(int[] frame) {
        if (frame == null || frame.length < Constants.CELLS) return;
        for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
            int offset = Constants.ROW_OFFSETS[y];
            for (int x = 0; x < offset; x++) {
                frame[y * Constants.MATRIX_GRID_SIZE + x] = 0;
            }
            for (int x = Constants.MATRIX_GRID_SIZE - offset; x < Constants.MATRIX_GRID_SIZE; x++) {
                frame[y * Constants.MATRIX_GRID_SIZE + x] = 0;
            }
        }
    }

    /**
     * Computes the radius of the circular LED mask at a given row.
     * Returns the half-width (number of LEDs from center to edge) for the row.
     */
    public static int getRowHalfWidth(int row) {
        if (row < 0 || row >= Constants.MATRIX_GRID_SIZE) return 0;
        return (Constants.MATRIX_GRID_SIZE - 2 * Constants.ROW_OFFSETS[row]) / 2;
    }

    /**
     * Checks if a point is within a circle centered at (12, 12) with the given radius.
     * Used for circular effects and mirror toy circular mask.
     */
    public static boolean isInCircle(int x, int y, float radius) {
        float dx = x - 12f;
        float dy = y - 12f;
        return dx * dx + dy * dy <= radius * radius;
    }

    /**
     * Computes the half-width of a circular cross-section at a given row.
     * Used by MirrorToyService for the circular fallback display.
     *
     * @param y Grid row (0-24)
     * @param radius Circle radius (default ~8 for the mirror toy)
     * @return Half-width (distance from center to edge), or -1 if row is outside circle
     */
    public static int computeCircleHalfWidth(int y, float radius) {
        float dy = y - 12f;
        float radiusSq = radius * radius;
        float dxSq = radiusSq - dy * dy;
        if (dxSq < 0) return -1;
        return (int) Math.round(Math.sqrt(dxSq));
    }

    /**
     * Converts grid coordinate to physical LED index using the standard mapping.
     * This is the same logic used by GlyphMatrixUtils.gridToPhysical but
     * returns a single index rather than the full array.
     */
    public static int gridCoordToPhysical(int x, int y) {
        if (!isInCircularMask(x, y)) return -1;
        int idx = 0;
        for (int r = 0; r < y; r++) {
            idx += Constants.MATRIX_GRID_SIZE - 2 * Constants.ROW_OFFSETS[r];
        }
        return idx + (x - Constants.ROW_OFFSETS[y]);
    }

    /**
     * Iterates over all valid circular mask coordinates, calling the consumer for each.
     */
    public static void forEachValidCoordinate(CoordinateConsumer consumer) {
        for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
            int offset = Constants.ROW_OFFSETS[y];
            for (int x = offset; x < Constants.MATRIX_GRID_SIZE - offset; x++) {
                consumer.accept(x, y);
            }
        }
    }

    /**
     * Functional interface for coordinate iteration.
     */
    @FunctionalInterface
    public interface CoordinateConsumer {
        void accept(int x, int y);
    }

    /**
     * Calculates the bounds of the circular LED region.
     * @return {minX, minY, maxX, maxY} of the circular region
     */
    public static int[] getCircularBounds() {
        int minX = 25, minY = 25, maxX = -1, maxY = -1;
        for (int y = 0; y < Constants.MATRIX_GRID_SIZE; y++) {
            int offset = Constants.ROW_OFFSETS[y];
            int x1 = offset;
            int x2 = Constants.MATRIX_GRID_SIZE - offset - 1;
            if (x1 <= x2) {
                minX = Math.min(minX, x1);
                maxX = Math.max(maxX, x2);
                minY = Math.min(minY, y);
                maxY = Math.max(maxY, y);
            }
        }
        return new int[]{minX, minY, maxX, maxY};
    }

    /**
     * Scales a grid coordinate to a target dimension.
     * Used for mapping 25x25 grid to arbitrary bitmap sizes.
     */
    public static int scaleCoord(int coord, int targetSize) {
        return coord * targetSize / Constants.MATRIX_GRID_SIZE;
    }

    /**
     * Calculates the cell bounds within a scaled bitmap for a grid coordinate.
     * Used for sampling drawable pixels.
     */
    public static int[] getCellBounds(int gridX, int gridY, int bitmapSize) {
        int left = scaleCoord(gridX, bitmapSize);
        int right = scaleCoord(gridX + 1, bitmapSize);
        int top = scaleCoord(gridY, bitmapSize);
        int bottom = scaleCoord(gridY + 1, bitmapSize);
        return new int[]{left, top, right, bottom};
    }
}