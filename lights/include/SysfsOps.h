/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <string>
#include <vector>
#include <cstdint>
#include <android-base/file.h>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

/**
 * Sysfs operations for Glyph Matrix LED control.
 */
class SysfsOps {
public:
    // Write a string value to a sysfs node
    static bool writeString(const std::string& path, const std::string& value);

    // Read current matrix power state from kernel (1 = on, 0 = off, -1 = error)
    static int32_t readPower();

    // Write matrix power state
    static bool writePower(bool on);

    // Write light ID info
    static bool writeLightIdInfo(int32_t lightId, bool stream);

    // Write all brightness
    static bool writeAllBrightness(int32_t brightness);

    // Write frame brightness data
    static bool writeFrameBrightness(const std::string& frameData);

    // Clear frame brightness (write zeros)
    static bool clearFrameBrightness();

private:
    SysfsOps() = delete;
};

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl