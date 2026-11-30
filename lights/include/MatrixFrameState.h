/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <atomic>
#include <mutex>

namespace aidl {
namespace android {
namespace hardware {
namespace light {

// The standard Lights HAL and the vendor frame extension are separate Binder
// objects, but both control the same physical matrix. Keep standard light
// updates from replacing a frame while an extension client owns the display.
inline std::atomic_bool gMatrixFrameActive{false};
inline std::mutex gMatrixControlMutex;

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl
