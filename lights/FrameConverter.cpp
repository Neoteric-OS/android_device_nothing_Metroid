/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include "FrameConverter.h"
#include "MatrixConstants.h"

namespace aidl {
namespace android {
namespace hardware {
namespace light {

namespace {

template <typename Container>
std::vector<int32_t> mapGridToPhysicalImpl(const Container& grid625) {
    std::vector<int32_t> physical;
    physical.reserve(MatrixConstants::MATRIX_PHYSICAL_LEDS);

    for (int r = 0; r < MatrixConstants::MATRIX_GRID_SIZE; ++r) {
        int offset = MatrixConstants::ROW_OFFSETS[r];
        int count = MatrixConstants::MATRIX_GRID_SIZE - 2 * offset;
        for (int c = 0; c < count; ++c) {
            int srcIdx = r * MatrixConstants::MATRIX_GRID_SIZE + offset + c;
            physical.push_back(grid625[srcIdx]);
        }
    }
    return physical;
}

}  // namespace

std::vector<int32_t> FrameConverter::gridToPhysical(const std::vector<int32_t>& grid625) {
    if (grid625.size() != MatrixConstants::MATRIX_TOTAL_CHANNELS) {
        return grid625;
    }
    return mapGridToPhysicalImpl(grid625);
}

std::vector<int32_t> FrameConverter::gridToPhysical(const std::array<int32_t, 625>& grid625) {
    return mapGridToPhysicalImpl(grid625);
}

std::vector<int32_t> FrameConverter::normalizeFrame(const std::vector<int32_t>& frame) {
    if (frame.size() == MatrixConstants::MATRIX_TOTAL_CHANNELS) {
        return gridToPhysical(frame);
    } else if (frame.size() == MatrixConstants::MATRIX_PHYSICAL_LEDS) {
        return frame;
    } else if (!frame.empty()) {
        std::vector<int32_t> normalized = frame;
        normalized.resize(MatrixConstants::MATRIX_PHYSICAL_LEDS, 0);
        return normalized;
    }
    return std::vector<int32_t>(MatrixConstants::MATRIX_PHYSICAL_LEDS, 0);
}

std::string FrameConverter::formatFrameForSysfs(const std::vector<int32_t>& frame) {
    std::string result;
    result.reserve(frame.size() * 5); // ~5 chars per value

    for (size_t i = 0; i < frame.size(); ++i) {
        result += std::to_string(frame[i]);
        result += (i + 1 == frame.size()) ? "\n" : " ";
    }
    return result;
}

}  // namespace light
}  // namespace hardware
}  // namespace android
}  // namespace aidl