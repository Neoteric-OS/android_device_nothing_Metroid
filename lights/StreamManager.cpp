/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "vendor.hardware.lights-stream"

#include "StreamManager.h"
#include "MatrixConstants.h"
#include <android-base/file.h>
#include <android-base/logging.h>
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <unistd.h>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

StreamManager::StreamManager()
    : mDevFd(-1), mIsStreaming(false), mAlwaysOnActive(false), mStreamLightId(0) {}

StreamManager::~StreamManager() {
    if (mDevFd >= 0) {
        uint8_t mode = 0;
        ioctl(mDevFd, MatrixConstants::LED_STRIPS_ALWAYS_ON, &mode);
        close(mDevFd);
        mDevFd = -1;
    }
}

bool StreamManager::needsAlwaysOnIoctl(int32_t lightId) {
    // Matches stock vendor.qti.hardware.lights.service (111, 113, 115, 121).
    return lightId == MatrixConstants::LIGHT_ID_MATRIX ||
           lightId == MatrixConstants::LIGHT_ID_MATRIX_ALT ||
           lightId == 111 || lightId == 113;
}

bool StreamManager::ensureDeviceOpen() {
    if (mDevFd < 0) {
        mDevFd = open(MatrixConstants::MATRIX_DEVICE, O_RDWR);
        if (mDevFd < 0) {
            LOG(WARNING) << "Failed to open " << MatrixConstants::MATRIX_DEVICE
                         << ": " << strerror(errno);
            return false;
        }
    }
    return true;
}

bool StreamManager::setStreamMode(bool stream, int32_t lightId) {
    if (mIsStreaming == stream && (!stream || mStreamLightId == lightId)) {
        return true;
    }

    bool ioctlOk = true;
    bool wantAlwaysOn = stream && needsAlwaysOnIoctl(lightId);
    if (wantAlwaysOn != mAlwaysOnActive) {
        if (ensureDeviceOpen()) {
            uint8_t mode = wantAlwaysOn ? 1 : 0;
            if (ioctl(mDevFd, MatrixConstants::LED_STRIPS_ALWAYS_ON, &mode) < 0) {
                LOG(WARNING) << "ioctl LED_STRIPS_ALWAYS_ON failed: " << strerror(errno);
                ioctlOk = false;
            } else {
                mAlwaysOnActive = wantAlwaysOn;
            }
        } else {
            ioctlOk = false;
        }
    }

    // Write light ID state to driver node: "%d %d\n"
    std::string lightIdMsg = std::to_string(lightId) + " " + (stream ? "1\n" : "0\n");
    bool sysfsOk = ::android::base::WriteStringToFile(lightIdMsg, MatrixConstants::SYSFS_LIGHT_ID_INFO);
    if (!sysfsOk) {
        LOG(ERROR) << "Failed to write light ID info: " << strerror(errno);
    }

    if (!stream) {
        mIsStreaming = false;
        mStreamLightId = 0;
        return ioctlOk && sysfsOk;
    }

    // Only cache active stream state when the device/ioctl path succeeded so
    // an early-boot EACCES never poisons subsequent frames.
    if (ioctlOk) {
        mIsStreaming = true;
        mStreamLightId = lightId;
    }
    return ioctlOk && sysfsOk;
}

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl