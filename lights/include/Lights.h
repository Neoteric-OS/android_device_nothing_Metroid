/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <aidl/android/hardware/light/BnLights.h>
#include <aidl/android/hardware/light/HwLight.h>
#include <aidl/android/hardware/light/HwLightState.h>
#include <condition_variable>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

namespace aidl {
namespace vendor {
namespace hardware {
namespace light {
class LightsExtension;
}
}
}
}

namespace aidl {
namespace android {
namespace hardware {
namespace light {

class Lights : public BnLights {
  public:
    Lights();
    ~Lights() override;
    void setLightsExtension(std::shared_ptr<::aidl::vendor::hardware::light::LightsExtension> ext);
    ::ndk::ScopedAStatus setLightState(int32_t id, const HwLightState& state) override;
    ::ndk::ScopedAStatus getLights(std::vector<HwLight>* _aidl_return) override;

  private:
    void setVideoLightState(bool active);
    void videoBlinkLoop();

    std::mutex mLock;
    std::vector<HwLight> mLights;
    std::shared_ptr<::aidl::vendor::hardware::light::LightsExtension> mLightsExtension;
    std::mutex mVideoMutex;
    std::condition_variable mVideoCv;
    std::thread mVideoThread;
    bool mVideoActive = false;
    bool mVideoThreadStop = false;
    static constexpr int32_t LIGHT_ID_BACKLIGHT = 0;
    static constexpr int32_t LIGHT_ID_KEYBOARD = 1;
    static constexpr int32_t LIGHT_ID_BUTTONS = 2;
    static constexpr int32_t LIGHT_ID_BATTERY = 3;
    static constexpr int32_t LIGHT_ID_NOTIFICATIONS = 4;
    static constexpr int32_t LIGHT_ID_ATTENTION = 5;
    static constexpr int32_t LIGHT_ID_BLUETOOTH = 6;
    static constexpr int32_t LIGHT_ID_WIFI = 7;
    static constexpr int32_t LIGHT_ID_VIDEO = 105;
    static constexpr int32_t LIGHT_ID_CAMERA_FILLIN = 106;
    static constexpr int32_t LIGHT_ID_TOY_MIRROR = 120;
    static constexpr int32_t LIGHT_ID_MICRO_LED = 121;
    static constexpr int32_t LIGHT_ID_GLYPH_EXTRA = 115;
    static constexpr int32_t LIGHT_ID_GLYPH_APP_MATRIX = 123;
};

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl
