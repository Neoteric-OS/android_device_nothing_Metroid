/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <aidl/vendor/hardware/light/BnLightsExtension.h>
#include <aidl/vendor/hardware/light/HwExtLight.h>
#include <aidl/vendor/hardware/light/IGlyphTouchCallback.h>
#include <aidl/vendor/hardware/light/ILightsExtensionStateListener.h>
#include <aidl/vendor/hardware/light/LightBatteryState.h>
#include <aidl/vendor/hardware/light/LightExclamationState.h>
#include <aidl/vendor/hardware/light/LightMusicState.h>
#include <aidl/vendor/hardware/light/LightRearCamState.h>
#include <aidl/vendor/hardware/light/LightSettingState.h>

#include "StreamManager.h"

#include <array>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <thread>
#include <vector>

namespace aidl {
namespace vendor {
namespace hardware {
namespace light {

// Local headers moved to aidl::android::hardware::light namespace
using ::aidl::android::hardware::light::StreamManager;

class LightsExtension : public BnLightsExtension {
  public:
    LightsExtension();
    ~LightsExtension() override;

    ::ndk::ScopedAStatus setLightExtensionState(int32_t id, int64_t state, int32_t brightness) override;
    ::ndk::ScopedAStatus setLightFrame(int32_t id, bool enable, const std::vector<int32_t>& frame, int32_t brightness) override;
    ::ndk::ScopedAStatus setLightMusicState(int32_t id, const LightMusicState& state) override;
    ::ndk::ScopedAStatus setLightBatteryState(int32_t id, const LightBatteryState& state) override;
    ::ndk::ScopedAStatus setLightRearCameraState(int32_t id, const LightRearCamState& state) override;
    ::ndk::ScopedAStatus setLightExclamationState(int32_t id, const LightExclamationState& state) override;
    ::ndk::ScopedAStatus setLightSettingState(int32_t id, const LightSettingState& state) override;
    ::ndk::ScopedAStatus registerStateListener(const std::shared_ptr<ILightsExtensionStateListener>& listener) override;
    ::ndk::ScopedAStatus unregisterStateListener(const std::shared_ptr<ILightsExtensionStateListener>& listener) override;
    ::ndk::ScopedAStatus registerTouchCallback(const std::shared_ptr<IGlyphTouchCallback>& callback) override;
    ::ndk::ScopedAStatus unregisterTouchCallback(const std::shared_ptr<IGlyphTouchCallback>& callback) override;
    ::ndk::ScopedAStatus getTempCsvBuildID(const std::string& str, int32_t* _aidl_return) override;
    ::ndk::ScopedAStatus getLights(std::vector<HwExtLight>* _aidl_return) override;

    // Handles NTCamera LIGHT_ID_CAMERA_FILLIN (106) timer countdown, shutter, and fill-in commands.
    void setCameraFillInCommand(uint32_t color);

  private:
    enum class CameraMode {
        NONE,
        COUNTDOWN,
        SHUTTER_FLASH,
        FILL_IN,
    };

    void notifyListeners(int32_t state, int32_t param);
    void notifyTouchCallbacks(int32_t keyCode, bool pressed);
    bool ensureMatrixPowerOn();
    void cancelDelayedPowerOff();
    void scheduleDelayedPowerOff();
    void powerOffThreadLoop();
    void cameraCountdownThreadLoop();
    bool renderCameraMatrixGrid(const std::array<int32_t, 625>& grid625);
    void releaseCameraMatrixOwnership();
    int openAw9380TouchDevice();
    void touchInputThreadLoop();
    void setStreamMode(bool stream, int32_t lightId);
    bool writeMatrixFrame(const std::vector<int32_t>& frame489, int32_t brightness);

    std::mutex mLock;
    std::vector<HwExtLight> mLights;
    std::vector<std::shared_ptr<ILightsExtensionStateListener>> mListeners;
    std::vector<std::shared_ptr<IGlyphTouchCallback>> mTouchCallbacks;
    StreamManager mStreamManager;
    bool mToyMirrorActive = false;
    bool mCameraCountdownActive = false;
    std::vector<float> mMirrorPrevFrame;

    std::mutex mPowerThreadMutex;
    std::condition_variable mPowerThreadCv;
    std::thread mPowerOffThread;
    bool mPowerOffPending = false;
    bool mStopPowerThread = false;
    uint64_t mPowerOffGeneration = 0;

    std::mutex mCountdownMutex;
    std::condition_variable mCountdownCv;
    std::thread mCountdownThread;
    bool mStopCountdownThread = false;
    CameraMode mCameraMode = CameraMode::NONE;
    int32_t mCountdownTotalSeconds = 0;
    uint64_t mCameraSessionGen = 0;
    std::chrono::steady_clock::time_point mCameraStartTime{};

    std::mutex mTouchThreadMutex;
    std::condition_variable mTouchThreadCv;
    std::thread mTouchInputThread;
    bool mStopTouchThread = false;
};

}  // namespace light
}  // namespace hardware
}  // namespace vendor
}  // namespace aidl
