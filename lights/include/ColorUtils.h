/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <cstdint>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

/**
 * Color conversion utilities for Glyph Matrix.
 * Handles ARGB to luminance conversion and brightness scaling.
 */
class ColorUtils {
public:
    // Calculate luminance from RGB (0.299R + 0.587G + 0.114B)
    static uint32_t calculateLuminance(uint32_t r, uint32_t g, uint32_t b);

    // Convert ARGB pixel to luminance on 4095 scale
    static int32_t argbToLuminance4095(uint32_t argb);

    // Apply brightness scaling to raw value using stock formula
    // w20 = (brightness * 2047) / 4096
    // val = (rawVal * w20) / 4096
    // val = val % 10000; clamp to [0, 2047]
    static int32_t applyBrightnessScaling(int32_t rawVal, int32_t brightness);

    // Calculate w20 = (brightness * 2047) / 4096
    static int32_t calculateW20(int32_t brightness);

    // Calculate luminance from ARGB with alpha weighting
    static int32_t luminanceFromArgb(uint32_t argb);

private:
    ColorUtils() = delete;
};

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl