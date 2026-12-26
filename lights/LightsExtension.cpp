/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "vendor.hardware.lights-extension.nothing"

#include "LightsExtension.h"
#include "MatrixConstants.h"
#include "SysfsOps.h"
#include "FrameConverter.h"
#include "ColorUtils.h"
#include "StreamManager.h"
#include "MatrixFrameState.h"

#include <android-base/logging.h>
#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <linux/input.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>

namespace aidl {
namespace vendor {
namespace hardware {
namespace light {

using namespace ::aidl::android::hardware::light;

namespace {

bool isMatrixLightId(int32_t id) {
    return id == ::aidl::android::hardware::light::MatrixConstants::LIGHT_ID_MATRIX ||
           id == ::aidl::android::hardware::light::MatrixConstants::LIGHT_ID_MATRIX_ALT ||
           id == ::aidl::android::hardware::light::MatrixConstants::LIGHT_ID_APP_MATRIX ||
           id == ::aidl::android::hardware::light::MatrixConstants::LIGHT_ID_TOY_MIRROR;
}

int32_t decodePixelValue(int32_t rawVal) {
    if ((static_cast<uint32_t>(rawVal) & MatrixConstants::ARGB_ALPHA_MASK) != 0) {
        return std::max(0, ColorUtils::luminanceFromArgb(static_cast<uint32_t>(rawVal)));
    }
    return std::max(0, rawVal);
}

std::vector<int32_t> lightSmoothMirrorGrid25(const std::vector<int32_t>& grid625) {
    constexpr int kSize = MatrixConstants::MATRIX_GRID_SIZE;
    std::vector<int32_t> decoded(grid625.size());
    for (size_t i = 0; i < grid625.size(); ++i) {
        decoded[i] = decodePixelValue(grid625[i]);
    }

    // Light 4-neighbor cross filter (85% center, 15% orthogonal neighbors) to
    // soften single-tap GL aliasing while keeping edges sharp.
    std::vector<int32_t> out(grid625.size(), 0);
    for (int y = 0; y < kSize; ++y) {
        for (int x = 0; x < kSize; ++x) {
            int32_t sum = decoded[y * kSize + x] * 23;
            int32_t weightSum = 23;
            if (x > 0) {
                sum += decoded[y * kSize + (x - 1)];
                weightSum += 1;
            }
            if (x + 1 < kSize) {
                sum += decoded[y * kSize + (x + 1)];
                weightSum += 1;
            }
            if (y > 0) {
                sum += decoded[(y - 1) * kSize + x];
                weightSum += 1;
            }
            if (y + 1 < kSize) {
                sum += decoded[(y + 1) * kSize + x];
                weightSum += 1;
            }
            out[y * kSize + x] = sum / weightSum;
        }
    }
    return out;
}

void enhanceMirrorFrame(std::vector<int32_t>& frame, std::vector<float>& prevFrame) {
    if (frame.empty()) {
        return;
    }

    const size_t n = frame.size();
    bool hasSignal = false;
    for (int32_t& v : frame) {
        v = decodePixelValue(v);
        if (v > 0) {
            hasSignal = true;
        }
    }
    if (!hasSignal) {
        prevFrame.clear();
        return;
    }

    // Subtle temporal blend (86% current, 14% previous) to calm single-pixel
    // shimmer without introducing visible motion lag.
    constexpr float kTemporalAlpha = 0.86f;
    if (prevFrame.size() != n) {
        prevFrame.resize(n);
        for (size_t i = 0; i < n; ++i) {
            prevFrame[i] = static_cast<float>(frame[i]);
        }
    } else {
        for (size_t i = 0; i < n; ++i) {
            prevFrame[i] = kTemporalAlpha * static_cast<float>(frame[i]) +
                           (1.0f - kTemporalAlpha) * prevFrame[i];
        }
    }

    std::vector<float> sorted = prevFrame;
    std::sort(sorted.begin(), sorted.end());
    if (sorted.back() <= 0.0f) {
        return;
    }

    // Match MirrorToyService's adaptive contrast & gamma (1.15). MirrorUINode
    // already subtracts a hardcoded black point (100/255) and scales by 16
    // (0..2480), so cap lo at 256 to preserve surviving shadows while still
    // anchoring blacks in bright scenes.
    const float p5 = sorted[(n * 5) / 100];
    const float p98 = sorted[std::min(n - 1, (n * 98) / 100)];
    const float lo = std::min(p5, 256.0f);
    const float hi = std::max(lo + 640.0f, p98);
    const float invRange = 1.0f / (hi - lo);

    for (size_t i = 0; i < n; ++i) {
        float v = prevFrame[i];
        if (v <= lo) {
            frame[i] = 0;
        } else {
            float norm = std::clamp((v - lo) * invRange, 0.0f, 1.0f);
            frame[i] = static_cast<int32_t>(
                    std::lround(std::pow(norm, 1.15f) * MatrixConstants::MAX_BRIGHTNESS_4095));
        }
    }
}

template <typename InterfaceT>
void removeBinderFromVector(std::vector<std::shared_ptr<InterfaceT>>& items,
                            const std::shared_ptr<InterfaceT>& target) {
    if (target == nullptr) {
        return;
    }
    auto targetBinder = target->asBinder();
    items.erase(
        std::remove_if(items.begin(), items.end(),
                       [&](const std::shared_ptr<InterfaceT>& item) {
                           return item == nullptr || item->asBinder() == targetBinder;
                       }),
        items.end());
}

constexpr int kDigitHeight = 11;
constexpr int kDigitWidthDefault = 7;
constexpr int kDigitWidthOne = 5;

constexpr uint8_t kCountdownDigits[10][kDigitHeight] = {
    // 0 (7x11)
    {0b0111110, 0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b1100011,
     0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b0111110},
    // 1 (5x11, stored in low 5 bits)
    {0b00110, 0b01110, 0b11110, 0b00110, 0b00110, 0b00110,
     0b00110, 0b00110, 0b00110, 0b00110, 0b11111},
    // 2 (7x11)
    {0b0111110, 0b1100011, 0b0000011, 0b0000011, 0b0000110, 0b0011100,
     0b0110000, 0b1100000, 0b1100000, 0b1100000, 0b1111111},
    // 3 (7x11)
    {0b0111110, 0b1100011, 0b0000011, 0b0000011, 0b0011110, 0b0011110,
     0b0000011, 0b0000011, 0b0000011, 0b1100011, 0b0111110},
    // 4 (7x11)
    {0b0000110, 0b0001110, 0b0011110, 0b0110110, 0b1100110, 0b1100110,
     0b1111111, 0b1111111, 0b0000110, 0b0000110, 0b0000110},
    // 5 (7x11)
    {0b1111111, 0b1100000, 0b1100000, 0b1100000, 0b1111110, 0b0000011,
     0b0000011, 0b0000011, 0b0000011, 0b1100011, 0b0111110},
    // 6 (7x11)
    {0b0111110, 0b1100011, 0b1100000, 0b1100000, 0b1111110, 0b1100011,
     0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b0111110},
    // 7 (7x11)
    {0b1111111, 0b1111111, 0b0000011, 0b0000110, 0b0000110, 0b0001100,
     0b0001100, 0b0011000, 0b0011000, 0b0011000, 0b0011000},
    // 8 (7x11)
    {0b0111110, 0b1100011, 0b1100011, 0b1100011, 0b0111110, 0b0111110,
     0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b0111110},
    // 9 (7x11)
    {0b0111110, 0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b0111111,
     0b0000011, 0b0000011, 0b0000011, 0b1100011, 0b0111110},
};

bool isInMatrixCircle(int x, int y) {
    if (x < 0 || x >= MatrixConstants::MATRIX_GRID_SIZE ||
        y < 0 || y >= MatrixConstants::MATRIX_GRID_SIZE) {
        return false;
    }
    int inset = MatrixConstants::ROW_OFFSETS[y];
    return x >= inset && x < (MatrixConstants::MATRIX_GRID_SIZE - inset);
}

bool isPerimeterLed(int x, int y) {
    if (!isInMatrixCircle(x, y)) {
        return false;
    }
    return !isInMatrixCircle(x - 1, y) || !isInMatrixCircle(x + 1, y) ||
           !isInMatrixCircle(x, y - 1) || !isInMatrixCircle(x, y + 1);
}

void drawCountdownDigit(std::array<int32_t, 625>& grid, int digit, int startX, int startY,
                        int32_t brightness) {
    if (digit < 0 || digit > 9) {
        return;
    }
    const int width = (digit == 1) ? kDigitWidthOne : kDigitWidthDefault;
    const auto& rows = kCountdownDigits[digit];
    for (int r = 0; r < kDigitHeight; ++r) {
        uint8_t rowBits = rows[r];
        int y = startY + r;
        if (y < 0 || y >= MatrixConstants::MATRIX_GRID_SIZE) {
            continue;
        }
        for (int c = 0; c < width; ++c) {
            if (((rowBits >> (width - 1 - c)) & 1u) != 0u) {
                int x = startX + c;
                if (isInMatrixCircle(x, y)) {
                    grid[y * MatrixConstants::MATRIX_GRID_SIZE + x] = brightness;
                }
            }
        }
    }
}

std::array<int32_t, 625> buildCountdownGrid(int secondsRemaining, float progress) {
    std::array<int32_t, 625> grid{};
    constexpr int32_t kDigitBrightness = MatrixConstants::MAX_BRIGHTNESS_2047;
    constexpr int32_t kRingBrightness = 1400;
    constexpr float kTwoPi = 6.28318530718f;
    constexpr float kSoftEdge = 0.03f;

    float clampedProgress = std::clamp(progress, 0.0f, 1.0f);

    // Draw clockwise-draining perimeter ring around the circular 25x25 boundary.
    for (int y = 0; y < MatrixConstants::MATRIX_GRID_SIZE; ++y) {
        for (int x = 0; x < MatrixConstants::MATRIX_GRID_SIZE; ++x) {
            if (!isPerimeterLed(x, y)) {
                continue;
            }
            float dx = static_cast<float>(x) - 12.0f;
            float dy = static_cast<float>(y) - 12.0f;
            float angle = std::atan2(dx, -dy);
            if (angle < 0.0f) {
                angle += kTwoPi;
            }
            float normAngle = angle / kTwoPi;
            if (normAngle >= clampedProgress) {
                float edgeFactor = std::clamp((normAngle - clampedProgress) / kSoftEdge, 0.25f, 1.0f);
                grid[y * MatrixConstants::MATRIX_GRID_SIZE + x] =
                        static_cast<int32_t>(std::lround(kRingBrightness * edgeFactor));
            }
        }
    }

    // Draw bold centered countdown numeral (1..10).
    int clampedSec = std::clamp(secondsRemaining, 1, 99);
    const int startY = (MatrixConstants::MATRIX_GRID_SIZE - kDigitHeight) / 2;
    if (clampedSec >= 10) {
        int tens = clampedSec / 10;
        int ones = clampedSec % 10;
        int tensW = (tens == 1) ? kDigitWidthOne : kDigitWidthDefault;
        int onesW = (ones == 1) ? kDigitWidthOne : kDigitWidthDefault;
        constexpr int kGap = 1;
        int totalW = tensW + kGap + onesW;
        int startX = (MatrixConstants::MATRIX_GRID_SIZE - totalW) / 2;
        drawCountdownDigit(grid, tens, startX, startY, kDigitBrightness);
        drawCountdownDigit(grid, ones, startX + tensW + kGap, startY, kDigitBrightness);
    } else {
        int digitW = (clampedSec == 1) ? kDigitWidthOne : kDigitWidthDefault;
        int startX = (MatrixConstants::MATRIX_GRID_SIZE - digitW) / 2;
        drawCountdownDigit(grid, clampedSec, startX, startY, kDigitBrightness);
    }

    return grid;
}

std::array<int32_t, 625> buildSolidMatrixGrid(int32_t brightness) {
    std::array<int32_t, 625> grid{};
    for (int y = 0; y < MatrixConstants::MATRIX_GRID_SIZE; ++y) {
        int inset = MatrixConstants::ROW_OFFSETS[y];
        for (int x = inset; x < MatrixConstants::MATRIX_GRID_SIZE - inset; ++x) {
            grid[y * MatrixConstants::MATRIX_GRID_SIZE + x] = brightness;
        }
    }
    return grid;
}

}  // namespace

LightsExtension::LightsExtension() : mStreamManager() {
    mLights.push_back({.id = MatrixConstants::LIGHT_ID_MATRIX, .type = 8, .ordinal = 0});
    mLights.push_back({.id = MatrixConstants::LIGHT_ID_MATRIX_ALT, .type = 8, .ordinal = 1});
    mLights.push_back({.id = MatrixConstants::LIGHT_ID_APP_MATRIX, .type = 8, .ordinal = 2});
    mLights.push_back({.id = MatrixConstants::LIGHT_ID_TOY_MIRROR, .type = 8, .ordinal = 3});

    mPowerOffThread = std::thread(&LightsExtension::powerOffThreadLoop, this);
    mCountdownThread = std::thread(&LightsExtension::cameraCountdownThreadLoop, this);

    // Start touch input thread for Glyph back touch button (AW9380X scancode 251)
    mTouchInputThread = std::thread(&LightsExtension::touchInputThreadLoop, this);
}

LightsExtension::~LightsExtension() {
    {
        std::lock_guard<std::mutex> lk(mCountdownMutex);
        mStopCountdownThread = true;
        mCameraMode = CameraMode::NONE;
        ++mCameraSessionGen;
    }
    mCountdownCv.notify_all();
    if (mCountdownThread.joinable()) {
        mCountdownThread.join();
    }

    {
        std::lock_guard<std::mutex> lk(mPowerThreadMutex);
        mStopPowerThread = true;
        mPowerOffPending = false;
    }
    mPowerThreadCv.notify_all();
    if (mPowerOffThread.joinable()) {
        mPowerOffThread.join();
    }

    {
        std::lock_guard<std::mutex> lk(mTouchThreadMutex);
        mStopTouchThread = true;
    }
    mTouchThreadCv.notify_all();
    if (mTouchInputThread.joinable()) {
        mTouchInputThread.join();
    }
}

bool LightsExtension::ensureMatrixPowerOn() {
    // Match stock vendor.qti.hardware.lights.service (get_operating_mode):
    // Always query the kernel's actual led_power_on state instead of trusting
    // a cached bool that can desync on early-boot EACCES or all_brightness=0.
    if (SysfsOps::readPower() == 1) {
        return true;
    }
    return SysfsOps::writePower(true);
}

void LightsExtension::cancelDelayedPowerOff() {
    std::lock_guard<std::mutex> lk(mPowerThreadMutex);
    mPowerOffPending = false;
    ++mPowerOffGeneration;
}

void LightsExtension::scheduleDelayedPowerOff() {
    {
        std::lock_guard<std::mutex> lk(mPowerThreadMutex);
        mPowerOffPending = true;
        ++mPowerOffGeneration;
    }
    mPowerThreadCv.notify_one();
}

void LightsExtension::powerOffThreadLoop() {
    // Match stock Lights_power_thread: wait 500ms idle before cutting rail power
    // so rapid back-to-back animations or session handoffs avoid a 70ms+40ms
    // hardware power-cycle glitch.
    while (true) {
        uint64_t generation = 0;
        {
            std::unique_lock<std::mutex> lk(mPowerThreadMutex);
            mPowerThreadCv.wait(lk, [this] { return mStopPowerThread || mPowerOffPending; });
            if (mStopPowerThread) return;
            generation = mPowerOffGeneration;
            bool interrupted = mPowerThreadCv.wait_for(
                    lk, std::chrono::milliseconds(500),
                    [this, generation] {
                        return mStopPowerThread || !mPowerOffPending ||
                               mPowerOffGeneration != generation;
                    });
            if (mStopPowerThread) return;
            if (interrupted || !mPowerOffPending || mPowerOffGeneration != generation) {
                continue;
            }
        }

        // Strict lock order: mLock -> gMatrixControlMutex -> mPowerThreadMutex.
        std::lock_guard<std::mutex> lock(mLock);
        std::lock_guard<std::mutex> matrixLock((gMatrixControlMutex));
        bool shouldPowerOff = false;
        {
            std::lock_guard<std::mutex> lk(mPowerThreadMutex);
            if (!mStopPowerThread && mPowerOffPending && mPowerOffGeneration == generation &&
                !gMatrixFrameActive.load()) {
                mPowerOffPending = false;
                shouldPowerOff = true;
            }
        }
        if (shouldPowerOff && SysfsOps::readPower() == 1) {
            SysfsOps::writePower(false);
        }
    }
}

void LightsExtension::setStreamMode(bool stream, int32_t lightId) {
    mStreamManager.setStreamMode(stream, lightId);
}

void LightsExtension::setCameraFillInCommand(uint32_t color) {
    uint32_t cmd = color & 0xffu;
    LOG(INFO) << "setCameraFillInCommand: color=0x" << std::hex << color
              << " cmd=0x" << cmd << std::dec;
    {
        std::lock_guard<std::mutex> lk(mCountdownMutex);
        switch (cmd) {
            case MatrixConstants::CAM_CMD_HAL_3S_ON:
                mCameraMode = CameraMode::COUNTDOWN;
                mCountdownTotalSeconds = 3;
                mCameraStartTime = std::chrono::steady_clock::now();
                ++mCameraSessionGen;
                break;

            case MatrixConstants::CAM_CMD_HAL_10S_ON:
                mCameraMode = CameraMode::COUNTDOWN;
                mCountdownTotalSeconds = 10;
                mCameraStartTime = std::chrono::steady_clock::now();
                ++mCameraSessionGen;
                break;

            case MatrixConstants::CAM_CMD_SHUTTER_CSV:
                mCameraMode = CameraMode::SHUTTER_FLASH;
                mCountdownTotalSeconds = 0;
                mCameraStartTime = std::chrono::steady_clock::now();
                ++mCameraSessionGen;
                break;

            case MatrixConstants::CAM_CMD_FILLIN_ON:
            case MatrixConstants::CAM_CMD_COUNTDOWN_ON:
                mCameraMode = CameraMode::FILL_IN;
                mCountdownTotalSeconds = 0;
                mCameraStartTime = std::chrono::steady_clock::now();
                ++mCameraSessionGen;
                break;

            case 0x00:
            case MatrixConstants::CAM_CMD_COUNTDOWN_OFF:
            case MatrixConstants::CAM_CMD_FILLIN_OFF:
            case MatrixConstants::CAM_CMD_HAL_3S_OFF:
            case MatrixConstants::CAM_CMD_HAL_10S_OFF:
            default:
                if (mCameraMode != CameraMode::NONE) {
                    mCameraMode = CameraMode::NONE;
                    mCountdownTotalSeconds = 0;
                    ++mCameraSessionGen;
                }
                break;
        }
    }
    mCountdownCv.notify_all();
}

bool LightsExtension::renderCameraMatrixGrid(const std::array<int32_t, 625>& grid625) {
    std::lock_guard<std::mutex> lock(mLock);
    std::lock_guard<std::mutex> matrixLock((gMatrixControlMutex));

    cancelDelayedPowerOff();
    if (!ensureMatrixPowerOn()) {
        return false;
    }
    mStreamManager.setStreamMode(true, MatrixConstants::LIGHT_ID_MATRIX);

    std::vector<int32_t> physicalFrame = FrameConverter::gridToPhysical(grid625);
    if (!writeMatrixFrame(physicalFrame, MatrixConstants::MAX_BRIGHTNESS_4095)) {
        return false;
    }
    bool newlyActive = !mCameraCountdownActive;
    mCameraCountdownActive = true;
    gMatrixFrameActive.store(true);
    if (newlyActive) {
        notifyListeners(1, MatrixConstants::MAX_BRIGHTNESS_4095);
    }
    return true;
}

void LightsExtension::releaseCameraMatrixOwnership() {
    std::lock_guard<std::mutex> lock(mLock);
    std::lock_guard<std::mutex> matrixLock((gMatrixControlMutex));

    if (!mCameraCountdownActive) {
        return;
    }
    mCameraCountdownActive = false;
    if (mToyMirrorActive) {
        // Glyph Mirror is still active; clear the countdown frame and let the
        // next incoming mirror frame take back over immediately.
        SysfsOps::clearFrameBrightness();
        return;
    }
    gMatrixFrameActive.store(false);
    if (mStreamManager.isStreaming()) {
        mStreamManager.setStreamMode(false, MatrixConstants::LIGHT_ID_MATRIX);
    }
    SysfsOps::clearFrameBrightness();
    scheduleDelayedPowerOff();
    notifyListeners(0, 0);
}

void LightsExtension::cameraCountdownThreadLoop() {
    constexpr auto kFrameInterval = std::chrono::milliseconds(33);
    constexpr int64_t kShutterFlashDurationMs = 180;

    bool owningMatrix = false;
    uint64_t activeGen = 0;

    while (true) {
        CameraMode mode = CameraMode::NONE;
        int32_t totalSeconds = 0;
        std::chrono::steady_clock::time_point startTime{};
        uint64_t gen = 0;

        {
            std::unique_lock<std::mutex> lk(mCountdownMutex);
            mCountdownCv.wait(lk, [this, owningMatrix] {
                return mStopCountdownThread || mCameraMode != CameraMode::NONE || owningMatrix;
            });
            if (mStopCountdownThread) {
                break;
            }
            mode = mCameraMode;
            totalSeconds = mCountdownTotalSeconds;
            startTime = mCameraStartTime;
            gen = mCameraSessionGen;
        }

        if (mode == CameraMode::NONE) {
            if (owningMatrix) {
                releaseCameraMatrixOwnership();
                owningMatrix = false;
            }
            continue;
        }

        if (mode == CameraMode::FILL_IN) {
            if (!owningMatrix || activeGen != gen) {
                if (renderCameraMatrixGrid(
                        buildSolidMatrixGrid(MatrixConstants::MAX_BRIGHTNESS_2047))) {
                    owningMatrix = true;
                }
                activeGen = gen;
            }
            std::unique_lock<std::mutex> lk(mCountdownMutex);
            mCountdownCv.wait(lk, [this, gen] {
                return mStopCountdownThread || mCameraSessionGen != gen;
            });
            continue;
        }

        if (mode == CameraMode::SHUTTER_FLASH) {
            auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                    std::chrono::steady_clock::now() - startTime).count();
            if (elapsedMs >= kShutterFlashDurationMs) {
                {
                    std::lock_guard<std::mutex> lk(mCountdownMutex);
                    if (mCameraSessionGen == gen) {
                        mCameraMode = CameraMode::NONE;
                    }
                }
                if (owningMatrix) {
                    releaseCameraMatrixOwnership();
                    owningMatrix = false;
                }
                continue;
            }
            float t = static_cast<float>(elapsedMs) / static_cast<float>(kShutterFlashDurationMs);
            int32_t br = static_cast<int32_t>(
                    std::lround((1.0f - t) * MatrixConstants::MAX_BRIGHTNESS_2047));
            if (renderCameraMatrixGrid(buildSolidMatrixGrid(std::max(0, br)))) {
                owningMatrix = true;
            }
            activeGen = gen;

            std::unique_lock<std::mutex> lk(mCountdownMutex);
            mCountdownCv.wait_for(lk, kFrameInterval, [this, gen] {
                return mStopCountdownThread || mCameraSessionGen != gen;
            });
            continue;
        }

        // CameraMode::COUNTDOWN
        int64_t totalMs = static_cast<int64_t>(totalSeconds) * 1000;
        auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - startTime).count();
        if (totalMs <= 0 || elapsedMs >= totalMs) {
            {
                std::lock_guard<std::mutex> lk(mCountdownMutex);
                if (mCameraSessionGen == gen) {
                    mCameraMode = CameraMode::NONE;
                }
            }
            if (owningMatrix) {
                releaseCameraMatrixOwnership();
                owningMatrix = false;
            }
            continue;
        }

        int64_t remainingMs = totalMs - elapsedMs;
        int secondsRemaining = static_cast<int>((remainingMs + 999) / 1000);
        float progress = static_cast<float>(elapsedMs) / static_cast<float>(totalMs);
        if (renderCameraMatrixGrid(buildCountdownGrid(secondsRemaining, progress))) {
            owningMatrix = true;
        }
        activeGen = gen;

        std::unique_lock<std::mutex> lk(mCountdownMutex);
        mCountdownCv.wait_for(lk, kFrameInterval, [this, gen] {
            return mStopCountdownThread || mCameraSessionGen != gen;
        });
    }

    if (owningMatrix) {
        releaseCameraMatrixOwnership();
    }
}

bool LightsExtension::writeMatrixFrame(const std::vector<int32_t>& frame489, int32_t brightness) {
    if (brightness <= 0) {
        // Do NOT toggle stream mode off here, as toggling stream mode on/off
        // resets the AW9380 hardware PWM clock and introduces visible animation flicker!
        return SysfsOps::clearFrameBrightness();
    }

    std::string frameData = FrameConverter::formatFrameForSysfs(frame489);
    return SysfsOps::writeFrameBrightness(frameData);
}

::ndk::ScopedAStatus LightsExtension::setLightFrame(int32_t id, bool enable,
                                                   const std::vector<int32_t>& frame,
                                                   int32_t brightness) {
    std::lock_guard<std::mutex> lock(mLock);
    std::lock_guard<std::mutex> matrixLock((gMatrixControlMutex));

    if (!isMatrixLightId(id)) {
        LOG(WARNING) << "setLightFrame: unsupported light id: " << id;
        return ::ndk::ScopedAStatus::ok();
    }

    const bool isToyMirror = (id == MatrixConstants::LIGHT_ID_TOY_MIRROR);
    if (mCameraCountdownActive) {
        if (isToyMirror && !enable) {
            mToyMirrorActive = false;
            mMirrorPrevFrame.clear();
        }
        // Hold exclusive matrix ownership while NTCamera's rear timer countdown,
        // shutter flash, or fill-in light is active.
        return ::ndk::ScopedAStatus::ok();
    }
    if (!isToyMirror && mToyMirrorActive) {
        // Hold exclusive matrix ownership while NTCamera's Glyph Mirror is active
        // so GlyphMatrixSettings notifications, toys, or timeouts cannot interrupt it.
        return ::ndk::ScopedAStatus::ok();
    }

    if (!enable) {
        if (isToyMirror) {
            mToyMirrorActive = false;
            mMirrorPrevFrame.clear();
        }
        gMatrixFrameActive.store(false);
        if (mStreamManager.isStreaming()) {
            mStreamManager.setStreamMode(false, id);
        }
        SysfsOps::clearFrameBrightness();
        scheduleDelayedPowerOff();
        notifyListeners(0, 0);
        return ::ndk::ScopedAStatus::ok();
    }

    cancelDelayedPowerOff();
    if (!ensureMatrixPowerOn()) {
        gMatrixFrameActive.store(false);
        return ::ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_STATE);
    }
    mStreamManager.setStreamMode(true, id);

    // Normalize and convert frame
    std::vector<int32_t> physicalFrame;
    int32_t effectiveBrightness = brightness;
    if (isToyMirror) {
        if (frame.size() == static_cast<size_t>(MatrixConstants::MATRIX_TOTAL_CHANNELS)) {
            physicalFrame = FrameConverter::gridToPhysical(lightSmoothMirrorGrid25(frame));
        } else {
            physicalFrame = FrameConverter::normalizeFrame(frame);
        }
        enhanceMirrorFrame(physicalFrame, mMirrorPrevFrame);
        effectiveBrightness = MatrixConstants::MAX_BRIGHTNESS_4095;
    } else {
        physicalFrame = FrameConverter::normalizeFrame(frame);
    }

    // Apply brightness scaling to each pixel
    std::vector<int32_t> scaledFrame;
    scaledFrame.reserve(physicalFrame.size());

    for (int32_t rawVal : physicalFrame) {
        int32_t scaledVal = ColorUtils::applyBrightnessScaling(rawVal, effectiveBrightness);
        scaledFrame.push_back(scaledVal);
    }

    if (!writeMatrixFrame(scaledFrame, effectiveBrightness)) {
        gMatrixFrameActive.store(false);
        return ::ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_STATE);
    }
    if (isToyMirror) {
        mToyMirrorActive = true;
    }
    gMatrixFrameActive.store(true);
    notifyListeners(1, effectiveBrightness);

    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::setLightExtensionState(int32_t id, int64_t state,
                                                            int32_t brightness) {
    std::lock_guard<std::mutex> lock(mLock);
    std::lock_guard<std::mutex> matrixLock((gMatrixControlMutex));

    if (isMatrixLightId(id)) {
        if (mCameraCountdownActive) {
            return ::ndk::ScopedAStatus::ok();
        }
        if (id != MatrixConstants::LIGHT_ID_TOY_MIRROR && mToyMirrorActive) {
            return ::ndk::ScopedAStatus::ok();
        }
        if (state == 0 || brightness <= 0) {
            gMatrixFrameActive.store(false);
            mStreamManager.setStreamMode(false, id);
            SysfsOps::writeAllBrightness(0);
            scheduleDelayedPowerOff();
        } else {
            cancelDelayedPowerOff();
            if (!ensureMatrixPowerOn()) {
                gMatrixFrameActive.store(false);
                return ::ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_STATE);
            }
            gMatrixFrameActive.store(true);
            mStreamManager.setStreamMode(true, id);
            int br = ColorUtils::calculateW20(brightness);
            SysfsOps::writeAllBrightness(br);
        }
        notifyListeners(state ? 1 : 0, brightness);
    }

    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::setLightMusicState(int32_t /*id*/, const LightMusicState& /*state*/) {
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::setLightBatteryState(int32_t /*id*/, const LightBatteryState& /*state*/) {
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::setLightRearCameraState(int32_t /*id*/, const LightRearCamState& /*state*/) {
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::setLightExclamationState(int32_t /*id*/, const LightExclamationState& /*state*/) {
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::setLightSettingState(int32_t /*id*/, const LightSettingState& /*state*/) {
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::registerStateListener(
        const std::shared_ptr<ILightsExtensionStateListener>& listener) {
    std::lock_guard<std::mutex> lock(mLock);
    if (listener != nullptr) {
        mListeners.push_back(listener);
    }
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::unregisterStateListener(
        const std::shared_ptr<ILightsExtensionStateListener>& listener) {
    std::lock_guard<std::mutex> lock(mLock);
    removeBinderFromVector(mListeners, listener);
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::getTempCsvBuildID(const std::string& /*str*/, int32_t* _aidl_return) {
    if (_aidl_return != nullptr) {
        *_aidl_return = 0;
    }
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::getLights(std::vector<HwExtLight>* _aidl_return) {
    if (_aidl_return == nullptr) {
        return ::ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
    }
    *_aidl_return = mLights;
    return ::ndk::ScopedAStatus::ok();
}

void LightsExtension::notifyListeners(int32_t state, int32_t param) {
    for (auto it = mListeners.begin(); it != mListeners.end();) {
        auto listener = *it;
        if (listener != nullptr && listener->isRemote()) {
            auto status = listener->onStateChange(state, param);
            if (!status.isOk()) {
                it = mListeners.erase(it);
                continue;
            }
        }
        ++it;
    }
}

::ndk::ScopedAStatus LightsExtension::registerTouchCallback(
        const std::shared_ptr<IGlyphTouchCallback>& callback) {
    std::lock_guard<std::mutex> lock(mLock);
    if (callback != nullptr) {
        auto it = std::find_if(mTouchCallbacks.begin(), mTouchCallbacks.end(),
                               [&](const std::shared_ptr<IGlyphTouchCallback>& existing) {
                                   return existing != nullptr &&
                                          existing->asBinder() == callback->asBinder();
                               });
        if (it == mTouchCallbacks.end()) {
            mTouchCallbacks.push_back(callback);
        }
    }
    return ::ndk::ScopedAStatus::ok();
}

::ndk::ScopedAStatus LightsExtension::unregisterTouchCallback(
        const std::shared_ptr<IGlyphTouchCallback>& callback) {
    std::lock_guard<std::mutex> lock(mLock);
    removeBinderFromVector(mTouchCallbacks, callback);
    return ::ndk::ScopedAStatus::ok();
}

void LightsExtension::notifyTouchCallbacks(int32_t keyCode, bool pressed) {
    std::vector<std::shared_ptr<IGlyphTouchCallback>> callbacks;
    {
        std::lock_guard<std::mutex> lock(mLock);
        callbacks = mTouchCallbacks;
    }

    std::vector<std::shared_ptr<IGlyphTouchCallback>> deadCallbacks;
    for (const auto& callback : callbacks) {
        if (callback != nullptr && callback->isRemote()) {
            auto status = callback->onTouchKey(keyCode, pressed);
            if (!status.isOk()) {
                deadCallbacks.push_back(callback);
            }
        }
    }

    if (!deadCallbacks.empty()) {
        std::lock_guard<std::mutex> lock(mLock);
        for (const auto& dead : deadCallbacks) {
            removeBinderFromVector(mTouchCallbacks, dead);
        }
    }
}

int LightsExtension::openAw9380TouchDevice() {
    DIR* dir = opendir("/dev/input");
    if (!dir) {
        LOG(ERROR) << "Failed to open /dev/input: " << strerror(errno);
        return -1;
    }

    int primaryFd = -1;
    int fallbackFd = -1;
    std::string primaryPath;
    std::string fallbackPath;

    struct dirent* entry;
    while ((entry = readdir(dir)) != nullptr) {
        if (strncmp(entry->d_name, "event", 5) != 0) {
            continue;
        }
        std::string path = "/dev/input/" + std::string(entry->d_name);
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) {
            continue;
        }

        char name[256] = {0};
        if (ioctl(fd, EVIOCGNAME(sizeof(name)), name) >= 0) {
            std::string devName(name);
            bool isAw9380 = devName.find("aw9380") != std::string::npos ||
                            devName.find("AW9380") != std::string::npos ||
                            devName.find("awinic") != std::string::npos;
            if (isAw9380) {
                // aw9380x exposes per-channel event nodes (aw9380x_0_ch0..ch11, wear),
                // and only ch0 reports PRESS_SCANCODE (251) EV_KEY events.
                if (devName.find("_ch0") != std::string::npos) {
                    primaryFd = fd;
                    primaryPath = path;
                    break;
                }
                if (fallbackFd < 0) {
                    fallbackFd = fd;
                    fallbackPath = path;
                    continue;
                }
            }
        }
        close(fd);
    }
    closedir(dir);

    if (primaryFd >= 0) {
        if (fallbackFd >= 0) {
            close(fallbackFd);
        }
        LOG(INFO) << "Found AW9380X touch device: " << primaryPath;
        return primaryFd;
    }
    if (fallbackFd >= 0) {
        LOG(WARNING) << "AW9380X _ch0 device not found, using fallback: " << fallbackPath;
        return fallbackFd;
    }
    return -1;
}

void LightsExtension::touchInputThreadLoop() {
    int deviceFd = -1;

    while (true) {
        {
            std::lock_guard<std::mutex> lk(mTouchThreadMutex);
            if (mStopTouchThread) {
                break;
            }
        }

        if (deviceFd < 0) {
            deviceFd = openAw9380TouchDevice();
            if (deviceFd < 0) {
                LOG(WARNING) << "AW9380X touch input device not ready, retrying...";
                std::unique_lock<std::mutex> lk(mTouchThreadMutex);
                mTouchThreadCv.wait_for(lk, std::chrono::milliseconds(1000),
                                        [this] { return mStopTouchThread; });
                continue;
            }
        }

        struct pollfd pfd = {
            .fd = deviceFd,
            .events = POLLIN,
            .revents = 0,
        };
        int ret = poll(&pfd, 1, 200);
        if (ret < 0) {
            if (errno == EINTR) {
                continue;
            }
            LOG(ERROR) << "poll() failed on AW9380X input device: " << strerror(errno);
            close(deviceFd);
            deviceFd = -1;
            continue;
        }
        if (ret == 0) {
            continue;
        }

        if (pfd.revents & (POLLERR | POLLHUP | POLLNVAL)) {
            LOG(WARNING) << "AW9380X input device disconnected, reopening";
            close(deviceFd);
            deviceFd = -1;
            continue;
        }

        if (pfd.revents & POLLIN) {
            struct input_event ev;
            while (true) {
                ssize_t n = read(deviceFd, &ev, sizeof(ev));
                if (n == static_cast<ssize_t>(sizeof(ev))) {
                    if (ev.type == EV_KEY && ev.code == 251 && (ev.value == 0 || ev.value == 1)) {
                        bool pressed = (ev.value == 1);
                        LOG(DEBUG) << "AW9380X touch key detected: pressed=" << pressed;
                        notifyTouchCallbacks(251, pressed);
                    }
                } else if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
                    break;
                } else if (n < 0 && errno == EINTR) {
                    continue;
                } else {
                    LOG(ERROR) << "Error reading AW9380X input device: "
                               << (n < 0 ? strerror(errno) : "short read");
                    close(deviceFd);
                    deviceFd = -1;
                    break;
                }
            }
        }
    }

    if (deviceFd >= 0) {
        close(deviceFd);
    }
}

}  // namespace light
}  // namespace hardware
}  // namespace vendor
}  // namespace aidl