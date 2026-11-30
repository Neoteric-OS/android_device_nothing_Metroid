/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <vector>
#include <string>
#include <cstdint>
#include <array>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

/**
 * Frame conversion utilities for Glyph Matrix.
 * Handles grid-to-physical mapping and frame data formatting.
 */
class FrameConverter {
public:
    // Convert 625-channel grid to 489 physical LEDs
    static std::vector<int32_t> gridToPhysical(const std::vector<int32_t>& grid625);

    // Convert 625-channel grid to 489 physical LEDs (array version)
    static std::vector<int32_t> gridToPhysical(const std::array<int32_t, 625>& grid625);

    // Validate and normalize frame size to 489
    static std::vector<int32_t> normalizeFrame(const std::vector<int32_t>& frame);

    // Format frame data for sysfs write
    static std::string formatFrameForSysfs(const std::vector<int32_t>& frame);

private:
    FrameConverter() = delete;
};

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl