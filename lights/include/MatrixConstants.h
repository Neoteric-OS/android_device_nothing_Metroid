/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <cstdint>
#include <array>
#include <sys/ioctl.h>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

/**
 * Centralized constants for Glyph Matrix LED hardware.
 */
namespace MatrixConstants {

// Light IDs
constexpr int32_t LIGHT_ID_CAMERA_FILLIN = 106;
constexpr int32_t LIGHT_ID_TOY_MIRROR = 120;
constexpr int32_t LIGHT_ID_MATRIX = 121;
constexpr int32_t LIGHT_ID_MATRIX_ALT = 115;
constexpr int32_t LIGHT_ID_APP_MATRIX = 123;

// NTCamera LIGHT_ID_CAMERA_FILLIN (106) color command codes
constexpr uint32_t CAM_CMD_COUNTDOWN_OFF = 0x03;
constexpr uint32_t CAM_CMD_COUNTDOWN_ON = 0x07;
constexpr uint32_t CAM_CMD_FILLIN_OFF = 0x0a;
constexpr uint32_t CAM_CMD_FILLIN_ON = 0x0b;
constexpr uint32_t CAM_CMD_HAL_3S_OFF = 0x0e;
constexpr uint32_t CAM_CMD_HAL_3S_ON = 0x0f;
constexpr uint32_t CAM_CMD_HAL_10S_OFF = 0x2a;
constexpr uint32_t CAM_CMD_HAL_10S_ON = 0x2b;
constexpr uint32_t CAM_CMD_SHUTTER_CSV = 0x2f;

// Matrix geometry
constexpr int32_t MATRIX_GRID_SIZE = 25;
constexpr int32_t MATRIX_TOTAL_CHANNELS = 625;
constexpr int32_t MATRIX_PHYSICAL_LEDS = 489;

// Hardware scales
constexpr int32_t MAX_BRIGHTNESS_4095 = 4095;
constexpr int32_t MAX_BRIGHTNESS_2047 = 2047;
constexpr int32_t MAX_BRIGHTNESS_255 = 255;

// Brightness conversion constants
constexpr int64_t BRIGHTNESS_SCALE_NUM = 2047;
constexpr int64_t BRIGHTNESS_SCALE_DEN = 4096;

// Row offsets for 25x25 grid -> circular 489 LED mapping
inline constexpr std::array<int32_t, 25> ROW_OFFSETS = {
    9, 7, 5, 4, 3, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 4, 5, 7, 9
};

// Sysfs paths
inline constexpr const char* SYSFS_POWER = "/sys/class/leds/matrix-leds/led_power_on";
inline constexpr const char* SYSFS_LIGHT_ID_INFO = "/sys/class/leds/matrix-leds/light_id_info";
inline constexpr const char* SYSFS_FRAME_BRIGHTNESS = "/sys/class/leds/matrix-leds/frame_brightness";
inline constexpr const char* SYSFS_ALL_BRIGHTNESS = "/sys/class/leds/matrix-leds/all_brightness";
inline constexpr const char* SYSFS_RED_BRIGHTNESS = "/sys/class/leds/red/brightness";

// Device node
inline constexpr const char* MATRIX_DEVICE = "/dev/matrix_leds";

// Kernel ioctl
constexpr char LED_STRIPS_MAGIC = 'x';
constexpr unsigned long LED_STRIPS_ALWAYS_ON = _IOW(LED_STRIPS_MAGIC, 0x52, uint64_t);

// Color conversion constants
constexpr int32_t LUMA_RED_WEIGHT = 299;
constexpr int32_t LUMA_GREEN_WEIGHT = 587;
constexpr int32_t LUMA_BLUE_WEIGHT = 114;
constexpr int32_t LUMA_DIVISOR = 1000;

// ARGB format detection
constexpr uint32_t ARGB_ALPHA_MASK = 0xFF000000;
constexpr int32_t ALPHA_SHIFT = 24;
constexpr int32_t RED_SHIFT = 16;
constexpr int32_t GREEN_SHIFT = 8;
constexpr int32_t BLUE_SHIFT = 0;
constexpr uint32_t ALPHA_MAX = 255;

// Frame buffer constants
constexpr size_t MAX_FRAME_BUFFER_SIZE = 3072;

}  // namespace MatrixConstants

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl
