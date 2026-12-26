/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "android.hardware.lights-service.nothing"

#include "Lights.h"
#include "LightsExtension.h"
#include "MatrixConstants.h"
#include "ColorUtils.h"
#include "SysfsOps.h"
#include "MatrixFrameState.h"

#include <chrono>

#include <android-base/file.h>
#include <android-base/logging.h>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

namespace {
constexpr auto kVideoLedOnDuration = std::chrono::milliseconds(420);
constexpr auto kVideoLedOffDuration = std::chrono::milliseconds(440);
}  // namespace

Lights::Lights() {
    mLights.push_back({.id = LIGHT_ID_BACKLIGHT, .ordinal = 0, .type = LightType::BACKLIGHT});
    mLights.push_back({.id = LIGHT_ID_BATTERY, .ordinal = 0, .type = LightType::BATTERY});
    mLights.push_back({.id = LIGHT_ID_NOTIFICATIONS, .ordinal = 0, .type = LightType::NOTIFICATIONS});
    mLights.push_back({.id = LIGHT_ID_ATTENTION, .ordinal = 0, .type = LightType::ATTENTION});
    mLights.push_back({.id = LIGHT_ID_MICRO_LED, .ordinal = 0, .type = static_cast<LightType>(8)});
    mLights.push_back({.id = LIGHT_ID_GLYPH_EXTRA, .ordinal = 1, .type = static_cast<LightType>(8)});
    mLights.push_back({.id = LIGHT_ID_GLYPH_APP_MATRIX, .ordinal = 2, .type = static_cast<LightType>(8)});
    mLights.push_back({.id = LIGHT_ID_VIDEO, .ordinal = 3, .type = static_cast<LightType>(8)});
    mLights.push_back({.id = LIGHT_ID_TOY_MIRROR, .ordinal = 4, .type = static_cast<LightType>(8)});
    mLights.push_back({.id = LIGHT_ID_CAMERA_FILLIN, .ordinal = 5, .type = static_cast<LightType>(8)});
}

void Lights::setLightsExtension(
        std::shared_ptr<::aidl::vendor::hardware::light::LightsExtension> ext) {
    std::lock_guard<std::mutex> lock(mLock);
    mLightsExtension = std::move(ext);
}

Lights::~Lights() {
    {
        std::lock_guard<std::mutex> lock(mVideoMutex);
        mVideoThreadStop = true;
        mVideoActive = false;
    }
    mVideoCv.notify_all();
    if (mVideoThread.joinable()) {
        mVideoThread.join();
    }
}

void Lights::setVideoLightState(bool active) {
    std::lock_guard<std::mutex> lock(mVideoMutex);
    if (!mVideoThread.joinable() && active) {
        mVideoThreadStop = false;
        mVideoThread = std::thread(&Lights::videoBlinkLoop, this);
    }
    if (mVideoActive != active) {
        mVideoActive = active;
        mVideoCv.notify_all();
    }
}

void Lights::videoBlinkLoop() {
    std::unique_lock<std::mutex> lock(mVideoMutex);
    bool ledLit = false;
    while (!mVideoThreadStop) {
        if (!mVideoActive) {
            if (ledLit) {
                lock.unlock();
                SysfsOps::writeString(MatrixConstants::SYSFS_RED_BRIGHTNESS, "0");
                lock.lock();
                ledLit = false;
            }
            mVideoCv.wait(lock, [this] { return mVideoThreadStop || mVideoActive; });
            continue;
        }

        lock.unlock();
        SysfsOps::writeString(MatrixConstants::SYSFS_RED_BRIGHTNESS, "255");
        lock.lock();
        ledLit = true;
        if (mVideoCv.wait_for(lock, kVideoLedOnDuration,
                [this] { return mVideoThreadStop || !mVideoActive; })) {
            continue;
        }

        lock.unlock();
        SysfsOps::writeString(MatrixConstants::SYSFS_RED_BRIGHTNESS, "0");
        lock.lock();
        ledLit = false;
        mVideoCv.wait_for(lock, kVideoLedOffDuration,
                [this] { return mVideoThreadStop || !mVideoActive; });
    }
    if (ledLit) {
        lock.unlock();
        SysfsOps::writeString(MatrixConstants::SYSFS_RED_BRIGHTNESS, "0");
    }
}

::ndk::ScopedAStatus Lights::setLightState(int32_t id, const HwLightState& state) {
    if (id == LIGHT_ID_VIDEO) {
        setVideoLightState(state.color != 0);
        return ::ndk::ScopedAStatus::ok();
    }

    if (id == LIGHT_ID_CAMERA_FILLIN) {
        std::shared_ptr<::aidl::vendor::hardware::light::LightsExtension> ext;
        {
            std::lock_guard<std::mutex> lock(mLock);
            ext = mLightsExtension;
        }
        if (ext != nullptr) {
            ext->setCameraFillInCommand(static_cast<uint32_t>(state.color));
        }
        return ::ndk::ScopedAStatus::ok();
    }

    if (id == LIGHT_ID_TOY_MIRROR) {
        return ::ndk::ScopedAStatus::ok();
    }

    std::lock_guard<std::mutex> lock(mLock);
    std::lock_guard<std::mutex> matrixLock((gMatrixControlMutex));

    uint32_t color = state.color;
    // Calculate brightness from RGB channels (0.299R + 0.587G + 0.114B)
    uint32_t r = (color >> 16) & 0xff;
    uint32_t g = (color >> 8) & 0xff;
    uint32_t b = color & 0xff;
    uint32_t brightness = ColorUtils::calculateLuminance(r, g, b);

    switch (id) {
        case LIGHT_ID_BACKLIGHT:
            // Display backlight on SM8750 is handled directly by DRM / Display Composer HAL
            return ::ndk::ScopedAStatus::ok();

        case LIGHT_ID_MICRO_LED:
        case LIGHT_ID_GLYPH_EXTRA: {
            if (gMatrixFrameActive.load()) {
                // Android's standard light controller sends OFF updates for
                // these IDs during normal lifecycle changes. That write uses
                // all_brightness and replaces the SDK's per-LED frame.
                return ::ndk::ScopedAStatus::ok();
            }
            // Scale brightness to matrix hardware scale (0 - 2047)
            uint32_t matrixBr = (brightness * MatrixConstants::MAX_BRIGHTNESS_2047) / MatrixConstants::ALPHA_MAX;
            if (brightness > 0 && SysfsOps::readPower() != 1) {
                SysfsOps::writePower(true);
            }
            SysfsOps::writeAllBrightness(matrixBr);
            return ::ndk::ScopedAStatus::ok();
        }

        case LIGHT_ID_GLYPH_APP_MATRIX:
            return ::ndk::ScopedAStatus::ok();

        case LIGHT_ID_BATTERY:
            // Do NOT power on red LED during charging
            return ::ndk::ScopedAStatus::ok();

        case LIGHT_ID_NOTIFICATIONS:
        case LIGHT_ID_ATTENTION:
            return ::ndk::ScopedAStatus::ok();

        default:
            return ::ndk::ScopedAStatus::ok();
    }
}

::ndk::ScopedAStatus Lights::getLights(std::vector<HwLight>* _aidl_return) {
    if (_aidl_return == nullptr) {
        return ::ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
    }
    *_aidl_return = mLights;
    return ::ndk::ScopedAStatus::ok();
}

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl