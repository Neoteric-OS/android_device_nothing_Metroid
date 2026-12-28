/*
 * Copyright (C) 2024 LibreMobileOS Foundation
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#include "CameraProviderExtension.h"
#include <algorithm>
#include <array>
#include <fstream>
#include <string_view>
#define TORCH_BRIGHTNESS "brightness"
#define TOGGLE_SWITCH "/sys/devices/platform/soc/c42d000.qcom,spmi/spmi-0/0-01/c42d000.qcom,spmi:qcom,pmxr2230@1:qcom,flash_led@ee00/leds/led:switch_0/brightness"
#define TOGGLE_SWITCH_TRIGGER "/sys/devices/platform/soc/c42d000.qcom,spmi/spmi-0/0-01/c42d000.qcom,spmi:qcom,pmxr2230@1:qcom,flash_led@ee00/leds/led:switch_0/trigger"
#define SWITCH_TRIGGER_NAME "switch0_trigger"
static std::string kTorchLedPaths[] = {
        "/sys/devices/platform/soc/c42d000.qcom,spmi/spmi-0/0-01/c42d000.qcom,spmi:qcom,pmxr2230@1:qcom,flash_led@ee00/leds/led:torch_0",
        "/sys/devices/platform/soc/c42d000.qcom,spmi/spmi-0/0-01/c42d000.qcom,spmi:qcom,pmxr2230@1:qcom,flash_led@ee00/leds/led:torch_3",
};
/**
 * Write value to path and close file.
 */
template <typename T>
static void set(const std::string& path, const T& value) {
    std::ofstream file(path);
    file << value;
}
/**
 * Read value from the path and close file.
 */
template <typename T>
static T get(const std::string& path, const T& def) {
    std::ifstream file(path);
    T result;
    file >> result;
    return file.fail() ? def : result;
}
bool supportsTorchStrengthControlExt() {
    return true;
}

bool supportsSetTorchModeExt() {
    return false;
}

int32_t getTorchDefaultStrengthLevelExt() {
    return 50;
}
int32_t getTorchMaxStrengthLevelExt() {
    // 105 (out of 500) is a sane max brightness
    return 105;
}
int32_t getTorchStrengthLevelExt() {
    if (get(TOGGLE_SWITCH, 0) == 0)
        return getTorchDefaultStrengthLevelExt();

    // We write same value in the both LEDs,
    // so get from one.
    auto node = kTorchLedPaths[0] + "/" + TORCH_BRIGHTNESS;
    return get(node, 0);
}

void setTorchStrengthLevelExt(int32_t torchStrength, bool enabled) {
    if (!enabled) {
        // The camera HAL normally turns the switch off through its LED
        // trigger. If it did not, force the switch off here. Writing 0
        // to the brightness makes the LED core unbind the default
        // trigger, so always rebind it afterwards; otherwise all
        // subsequent flash/torch trigger events would be ignored until
        // reboot.
        if (get(TOGGLE_SWITCH, 1) != 0)
            set(TOGGLE_SWITCH, 0);
        set(TOGGLE_SWITCH_TRIGGER, SWITCH_TRIGGER_NAME);
        return;
    }

    // Enable switch FIRST, then write torch brightness.
    // Writing brightness while switch is off still marks channels
    // as configured in leds-qti-flash (qti_flash_led_enable sets
    // fnode->configured = true), which breaks subsequent flash firing.
    set(TOGGLE_SWITCH, 255);

    for (auto& path : kTorchLedPaths) {
        auto node = path + "/" + TORCH_BRIGHTNESS;
        set(node, torchStrength);
    }
}

void setTorchModeExt(bool enabled) {
    int32_t strength = getTorchDefaultStrengthLevelExt();
    setTorchStrengthLevelExt(enabled ? strength : 0, enabled);
}

std::string remapCameraIdExt(const std::string& cameraId,
                             const std::string& clientPackageName) {
    if (cameraId != "0" || clientPackageName.empty() || clientPackageName == "<unknown>") {
        return cameraId;
    }

    static constexpr std::array<std::string_view, 9> kExcludedPackages = {
            "com.nothing.camera",
            "org.lineageos.aperture",
            "org.codeaurora.snapcam",
            "android.camera.cts",
            "com.google.android.as",
            "com.android.cts.verifier",
            "android.app.appops.cts",
            "com.google.android.apps.cameralite",
            "media.camera",
    };

    if (std::find(kExcludedPackages.begin(), kExcludedPackages.end(), clientPackageName) !=
        kExcludedPackages.end()) {
        return cameraId;
    }

    // Remap rear camera 0 to logical multi-camera 4 (Wide + Ultrawide + Telephoto SAT)
    // so third-party apps (e.g. Snapchat, Instagram, WhatsApp) can use all rear lenses.
    return "4";
}
