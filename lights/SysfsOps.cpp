/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "vendor.hardware.lights-sysfs"

#include "SysfsOps.h"
#include "MatrixConstants.h"
#include <android-base/file.h>
#include <android-base/logging.h>
#include <cerrno>
#include <cstring>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

bool SysfsOps::writeString(const std::string& path, const std::string& value) {
    if (!::android::base::WriteStringToFile(value, path)) {
        LOG(ERROR) << "Failed to write " << value << " to " << path << ": " << strerror(errno);
        return false;
    }
    return true;
}

int32_t SysfsOps::readPower() {
    std::string value;
    if (!::android::base::ReadFileToString(MatrixConstants::SYSFS_POWER, &value) || value.empty()) {
        return -1;
    }
    if (value[0] == '1') return 1;
    if (value[0] == '0') return 0;
    return -1;
}

bool SysfsOps::writePower(bool on) {
    return writeString(MatrixConstants::SYSFS_POWER, on ? "1" : "0");
}

bool SysfsOps::writeLightIdInfo(int32_t lightId, bool stream) {
    std::string value = std::to_string(lightId) + " " + (stream ? "1\n" : "0\n");
    return writeString(MatrixConstants::SYSFS_LIGHT_ID_INFO, value);
}

bool SysfsOps::writeAllBrightness(int32_t brightness) {
    return writeString(MatrixConstants::SYSFS_ALL_BRIGHTNESS, std::to_string(brightness));
}

bool SysfsOps::writeFrameBrightness(const std::string& frameData) {
    return writeString(MatrixConstants::SYSFS_FRAME_BRIGHTNESS, frameData);
}

bool SysfsOps::clearFrameBrightness() {
    std::string zeroBuffer;
    zeroBuffer.reserve(MatrixConstants::MATRIX_PHYSICAL_LEDS * 2 + 2);
    for (int i = 0; i < MatrixConstants::MATRIX_PHYSICAL_LEDS; ++i) {
        zeroBuffer += (i + 1 == MatrixConstants::MATRIX_PHYSICAL_LEDS) ? "0\n" : "0 ";
    }
    return writeString(MatrixConstants::SYSFS_FRAME_BRIGHTNESS, zeroBuffer);
}

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl