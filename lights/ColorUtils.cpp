/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include "ColorUtils.h"
#include "MatrixConstants.h"

namespace aidl {
namespace android {
namespace hardware {
namespace light {

uint32_t ColorUtils::calculateLuminance(uint32_t r, uint32_t g, uint32_t b) {
    return (MatrixConstants::LUMA_RED_WEIGHT * r +
            MatrixConstants::LUMA_GREEN_WEIGHT * g +
            MatrixConstants::LUMA_BLUE_WEIGHT * b) / MatrixConstants::LUMA_DIVISOR;
}

int32_t ColorUtils::argbToLuminance4095(uint32_t argb) {
    if ((argb & MatrixConstants::ARGB_ALPHA_MASK) == 0) {
        return 0;
    }

    uint32_t a = (argb >> MatrixConstants::ALPHA_SHIFT) & 0xff;
    uint32_t r = (argb >> MatrixConstants::RED_SHIFT) & 0xff;
    uint32_t g = (argb >> MatrixConstants::GREEN_SHIFT) & 0xff;
    uint32_t b = (argb >> MatrixConstants::BLUE_SHIFT) & 0xff;

    if (a == 0) return 0;

    uint32_t lum = calculateLuminance(r, g, b);
    return static_cast<int32_t>((static_cast<int64_t>(lum * a) / MatrixConstants::ALPHA_MAX) *
                                MatrixConstants::MAX_BRIGHTNESS_4095 / MatrixConstants::ALPHA_MAX);
}

int32_t ColorUtils::applyBrightnessScaling(int32_t rawVal, int32_t brightness) {
    if (brightness <= 0) return 0;

    if ((static_cast<uint32_t>(rawVal) & MatrixConstants::ARGB_ALPHA_MASK) != 0) {
        rawVal = argbToLuminance4095(static_cast<uint32_t>(rawVal));
    }

    int32_t w20 = calculateW20(brightness);
    int32_t val = static_cast<int32_t>((static_cast<int64_t>(std::max(0, rawVal)) * w20) / 4096);
    val = val % 10000;
    if (val > MatrixConstants::MAX_BRIGHTNESS_2047) val = MatrixConstants::MAX_BRIGHTNESS_2047;
    if (val < 0) val = 0;
    return val;
}

int32_t ColorUtils::calculateW20(int32_t brightness) {
    int32_t w20 = static_cast<int32_t>((static_cast<int64_t>(brightness) * MatrixConstants::BRIGHTNESS_SCALE_NUM) /
                                       MatrixConstants::BRIGHTNESS_SCALE_DEN);
    if (w20 > MatrixConstants::MAX_BRIGHTNESS_2047) w20 = MatrixConstants::MAX_BRIGHTNESS_2047;
    if (w20 < 0) w20 = 0;
    return w20;
}

int32_t ColorUtils::luminanceFromArgb(uint32_t argb) {
    return argbToLuminance4095(argb);
}

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl