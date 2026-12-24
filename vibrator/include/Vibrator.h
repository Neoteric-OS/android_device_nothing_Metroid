/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#pragma once

#include <aidl/android/hardware/vibrator/BnVibrator.h>
#include <android-base/thread_annotations.h>

#include <array>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace aidl {
namespace android {
namespace hardware {
namespace vibrator {

// Must match kernel drivers/misc/haptic_hv/haptic_hv.h (AAC_RICHTAP_SUPPORT).
#pragma pack(push, 4)
struct RichtapMmapBuf {
    uint8_t status;
    uint8_t bit;
    int16_t length;
    uint32_t reserve;
    RichtapMmapBuf* kernel_next;
    RichtapMmapBuf* user_next;
    uint8_t data[1000];
};
#pragma pack(pop)

static_assert(sizeof(RichtapMmapBuf) == 1024, "RichtapMmapBuf size mismatch with kernel");

class Vibrator : public BnVibrator {
  public:
    Vibrator();
    ~Vibrator();

    ndk::ScopedAStatus getCapabilities(int32_t* _aidl_return) override;
    ndk::ScopedAStatus off() override;
    ndk::ScopedAStatus on(int32_t timeoutMs,
                          const std::shared_ptr<IVibratorCallback>& callback) override;
    ndk::ScopedAStatus perform(Effect effect, EffectStrength strength,
                               const std::shared_ptr<IVibratorCallback>& callback,
                               int32_t* _aidl_return) override;
    ndk::ScopedAStatus performVendorEffect(
            const VendorEffect& effect,
            const std::shared_ptr<IVibratorCallback>& callback) override;
    ndk::ScopedAStatus getSupportedEffects(std::vector<Effect>* _aidl_return) override;
    ndk::ScopedAStatus setAmplitude(float amplitude) override;
    ndk::ScopedAStatus setExternalControl(bool enabled) override;
    ndk::ScopedAStatus getCompositionDelayMax(int32_t* maxDelayMs) override;
    ndk::ScopedAStatus getCompositionSizeMax(int32_t* maxSize) override;
    ndk::ScopedAStatus getSupportedPrimitives(std::vector<CompositePrimitive>* supported) override;
    ndk::ScopedAStatus getPrimitiveDuration(CompositePrimitive primitive,
                                            int32_t* durationMs) override;
    ndk::ScopedAStatus compose(const std::vector<CompositeEffect>& composite,
                               const std::shared_ptr<IVibratorCallback>& callback) override;
    ndk::ScopedAStatus getSupportedAlwaysOnEffects(std::vector<Effect>* _aidl_return) override;
    ndk::ScopedAStatus alwaysOnEnable(int32_t id, Effect effect,
                                      EffectStrength strength) override;
    ndk::ScopedAStatus alwaysOnDisable(int32_t id) override;
    ndk::ScopedAStatus getResonantFrequency(float* resonantFreqHz) override;
    ndk::ScopedAStatus getQFactor(float* qFactor) override;
    ndk::ScopedAStatus getFrequencyResolution(float* freqResolutionHz) override;
    ndk::ScopedAStatus getFrequencyMinimum(float* freqMinimumHz) override;
    ndk::ScopedAStatus getBandwidthAmplitudeMap(std::vector<float>* _aidl_return) override;
    ndk::ScopedAStatus getPwlePrimitiveDurationMax(int32_t* durationMs) override;
    ndk::ScopedAStatus getPwleCompositionSizeMax(int32_t* maxSize) override;
    ndk::ScopedAStatus getSupportedBraking(std::vector<Braking>* supported) override;
    ndk::ScopedAStatus composePwle(const std::vector<PrimitivePwle>& composite,
                                   const std::shared_ptr<IVibratorCallback>& callback) override;
    ndk::ScopedAStatus getFrequencyToOutputAccelerationMap(
            std::vector<FrequencyAccelerationMapEntry>* _aidl_return) override;
    ndk::ScopedAStatus getPwleV2PrimitiveDurationMaxMillis(int32_t* maxDurationMs) override;
    ndk::ScopedAStatus getPwleV2PrimitiveDurationMinMillis(int32_t* minDurationMs) override;
    ndk::ScopedAStatus getPwleV2CompositionSizeMax(int32_t* maxSize) override;
    ndk::ScopedAStatus composePwleV2(const CompositePwleV2& composite,
                                     const std::shared_ptr<IVibratorCallback>& callback) override;

  private:
    enum class StepType {
        WAIT,
        RAM,
        LOOP_RAMP,
        RTP_BURST,
    };

    struct RtpEvent {
        int32_t delayMs = 0;  // internal silence before this primitive inside the burst
        CompositePrimitive primitive = CompositePrimitive::NOOP;
        float scale = 0.0f;
        const std::vector<int8_t>* customWave = nullptr;  // prebaked RTP wave (HEAVY_CLICK / POP)
    };

    struct JobStep {
        int32_t delayMs = 0;
        int32_t durationMs = 0;
        StepType type = StepType::WAIT;
        int waveIndex = 1;
        uint8_t repeatCount = 0;
        uint8_t gain = 0x80;
        std::vector<uint8_t> rampGains;
        std::vector<RtpEvent> rtpEvents;
    };

    struct Job {
        uint64_t generation = 0;
        std::chrono::steady_clock::time_point startTime;
        std::vector<JobStep> steps;
    };

    mutable std::mutex mMutex;
    std::condition_variable mCv;
    std::thread mWorker;
    std::thread mExternalThread;

    uint64_t mGeneration GUARDED_BY(mMutex) = 0;
    bool mStopping GUARDED_BY(mMutex) = false;
    bool mHasJob GUARDED_BY(mMutex) = false;
    bool mJobActive GUARDED_BY(mMutex) = false;
    bool mRamActive GUARDED_BY(mMutex) = false;
    bool mLoopActive GUARDED_BY(mMutex) = false;
    bool mSysfsWorkPending GUARDED_BY(mMutex) = false;
    bool mLoopTimerActive GUARDED_BY(mMutex) = false;
    bool mRtpActive GUARDED_BY(mMutex) = false;
    bool mRtpStreamActive GUARDED_BY(mMutex) = false;
    bool mExternalControl GUARDED_BY(mMutex) = false;
    bool mExternalRtpActive GUARDED_BY(mMutex) = false;
    size_t mExternalSlotIdx GUARDED_BY(mMutex) = 0;
    std::chrono::steady_clock::time_point mLastSysfsWorkTime GUARDED_BY(mMutex){};
    std::chrono::steady_clock::time_point mLastExternalSlotConsumedTime GUARDED_BY(mMutex){};
    std::chrono::steady_clock::time_point mRtpHardwareEndTime GUARDED_BY(mMutex){};
    std::chrono::steady_clock::time_point mRtpProtectedEndTime GUARDED_BY(mMutex){};
    int mExternalListenFd = -1;
    int mExternalWakeFd = -1;
    Job mPendingJob GUARDED_BY(mMutex);
    std::shared_ptr<IVibratorCallback> mActiveCallback GUARDED_BY(mMutex) = nullptr;

    bool mIsOnMode GUARDED_BY(mMutex) = false;
    float mCurrentAmplitude GUARDED_BY(mMutex) = 1.0f;

    bool mRamReady GUARDED_BY(mMutex) = false;
    bool mSeq1Cleared GUARDED_BY(mMutex) = false;
    int mRamNum GUARDED_BY(mMutex) = 4;
    bool mHasAutoBrake = false;
    bool mAutoBrakeEnabled GUARDED_BY(mMutex) = true;
    uint8_t mLastGain GUARDED_BY(mMutex) = 0;
    float mResonantFreqHz = 170.0f;

    // 24 kHz RichTap RTP engine (/dev/aw86927_haptic)
    static constexpr size_t kPrimitiveCount = static_cast<size_t>(CompositePrimitive::LOW_TICK) + 1;
    int mRtpFd GUARDED_BY(mMutex) = -1;
    RichtapMmapBuf* mRtpMap GUARDED_BY(mMutex) = nullptr;
    size_t mRtpMapSize GUARDED_BY(mMutex) = 0;
    std::vector<uint8_t> mRtpOneShotBuf GUARDED_BY(mMutex);
    std::vector<uint8_t> mRtpSilentFlushBuf GUARDED_BY(mMutex);
    bool mRtpInitAttempted GUARDED_BY(mMutex) = false;
    std::array<std::vector<int8_t>, kPrimitiveCount> mPrimitiveWaves;
    std::vector<int8_t> mHeavyClickWave;
    std::vector<int8_t> mPopWave;

    bool nodeExists(const std::string& node) const;
    bool writeNode(const std::string& node, const std::string& value);
    std::string readNode(const std::string& node) const;

    void initPrimitiveWaves();
    const std::vector<int8_t>* getPrimitiveWave(CompositePrimitive primitive) const;
    bool ensureRtpReadyLocked() REQUIRES(mMutex);
    void waitProtectedRtpPulseLocked() REQUIRES(mMutex);
    void flushRtpFifoSilentLocked() REQUIRES(mMutex);
    void stopRtpLocked(bool force = false) REQUIRES(mMutex);
    bool waitUntilCancelledLocked(std::unique_lock<std::mutex>& lock, uint64_t gen,
                                  std::chrono::steady_clock::time_point deadline) REQUIRES(mMutex);
    bool streamRtpBurstLocked(std::unique_lock<std::mutex>& lock, uint64_t gen,
                              const std::vector<RtpEvent>& events, int32_t totalDurationMs,
                              std::chrono::steady_clock::time_point burstStart) REQUIRES(mMutex);

    void ensureRamReadyLocked() REQUIRES(mMutex);
    void setGainLocked(uint8_t gain) REQUIRES(mMutex);
    void setAutoBrakeLocked(bool enable) REQUIRES(mMutex);
    void stopHardwareLocked() REQUIRES(mMutex);
    void drainSysfsWorkLocked() REQUIRES(mMutex);
    void playRamLocked(int waveIndex, uint8_t repeatCount, uint8_t gain) REQUIRES(mMutex);
    void playLoopLocked(int32_t durationMs, uint8_t gain) REQUIRES(mMutex);

    void workerLoop();
    void externalAudioLoop();
    void handleExternalPcmLocked(const uint8_t* data, size_t len) REQUIRES(mMutex);
    void stopExternalRtpLocked() REQUIRES(mMutex);
    static bool isTransientTapBurst(const std::vector<RtpEvent>& events);
    static std::vector<JobStep> buildRtpComposeSteps(const std::vector<CompositeEffect>& composite);
    static std::vector<JobStep> buildFallbackComposeSteps(
            const std::vector<CompositeEffect>& composite);
    static void notifyCallback(const std::shared_ptr<IVibratorCallback>& callback);
    static uint8_t scaleToClickGain(float scale);
    static uint8_t scaleToLoopGain(float scale);
    static uint8_t strengthToClickGain(EffectStrength strength);
    static uint8_t strengthToThudGain(EffectStrength strength);
    static float strengthToRtpScale(EffectStrength strength);
    float readResonantFrequency() const;
};

}  // namespace vibrator
}  // namespace hardware
}  // namespace android
}  // namespace aidl
