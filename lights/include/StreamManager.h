/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <cstdint>
#include <sys/ioctl.h>
#include <fcntl.h>
#include <unistd.h>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

/**
 * Stream mode management for Glyph Matrix.
 * Handles LED_STRIPS_ALWAYS_ON ioctl and light_id_info sysfs.
 */
class StreamManager {
public:
    StreamManager();
    ~StreamManager();

    // Set stream mode (enable/disable streaming to matrix)
    bool setStreamMode(bool stream, int32_t lightId);

    // Check if currently streaming
    bool isStreaming() const { return mIsStreaming; }

    // Get current stream light ID
    int32_t getStreamLightId() const { return mStreamLightId; }

    // Ensure device file descriptor is open
    bool ensureDeviceOpen();

private:
    static bool needsAlwaysOnIoctl(int32_t lightId);

    int mDevFd = -1;
    bool mIsStreaming = false;
    bool mAlwaysOnActive = false;
    int32_t mStreamLightId = 0;

    StreamManager(const StreamManager&) = delete;
    StreamManager& operator=(const StreamManager&) = delete;
};

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl