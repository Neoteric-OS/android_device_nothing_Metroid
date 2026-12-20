/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <cstddef>
#include <cstdint>

namespace nothing::haptics {

// Init-created Unix stream socket owned by vendor.vibrator-nothing (mode 0660, system:audio).
inline constexpr const char* kHapticsSocketName = "vibrator_haptics";
inline constexpr const char* kHapticsSocketPath = "/dev/socket/vibrator_haptics";

inline constexpr uint8_t kHapticsPacketMagic = 0xA5;
inline constexpr size_t kHapticsMaxPayloadBytes = 1000;  // matches AW8693x RichTap mmap slot size

enum class HapticsPacketType : uint8_t {
    PCM_24K_S8 = 1,  // payload: 1..1000 bytes of signed 8-bit 24 kHz mono PCM
    STOP = 2,        // payload: 0 bytes — halt active external audio-haptic stream
};

struct HapticsPacketHeader {
    uint8_t magic;
    uint8_t type;
    uint16_t length;
};

static_assert(sizeof(HapticsPacketHeader) == 4, "HapticsPacketHeader must be 4 bytes");

}  // namespace nothing::haptics
