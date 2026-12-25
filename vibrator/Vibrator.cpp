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

#include "Vibrator.h"
#include "HapticsSocketProtocol.h"

#include <android-base/file.h>
#include <android-base/logging.h>
#include <android-base/parseint.h>
#include <android-base/strings.h>
#include <cutils/sockets.h>

#include <fcntl.h>
#include <poll.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstddef>
#include <cstring>

namespace aidl {
namespace android {
namespace hardware {
namespace vibrator {

// AW8693x sysfs nodes under /sys/class/leds/vibrator_nt/
static constexpr const char* kVibratorSysfsRoot = "/sys/class/leds/vibrator_nt/";
static constexpr const char* kNodeActivate      = "activate";
static constexpr const char* kNodeBrightness    = "brightness";
static constexpr const char* kNodeDuration      = "duration";
static constexpr const char* kNodeGain          = "gain";
static constexpr const char* kNodeIndex         = "index";
static constexpr const char* kNodeLoop          = "loop";
static constexpr const char* kNodeSeq           = "seq";
static constexpr const char* kNodeVmax          = "vmax";
static constexpr const char* kNodeRamNum        = "ram_num";
static constexpr const char* kNodeLkF0          = "lk_f0";
static constexpr const char* kNodeChipId        = "chip_id";
static constexpr const char* kNodeAutoBrake     = "auto_brake";

// RichTap 24 kHz RTP miscdevice (/dev/aw86927_haptic)
static constexpr const char* kRichtapDevPath      = "/dev/aw86927_haptic";
static constexpr uint8_t kRichtapIoctlGroup       = 0x52;
static constexpr unsigned int kRichtapRtpMode     = _IO(kRichtapIoctlGroup, 0x09);
static constexpr unsigned int kRichtapStreamMode  = _IO(kRichtapIoctlGroup, 0x0A);
static constexpr unsigned int kRichtapStopMode    = _IO(kRichtapIoctlGroup, 0x12);
static constexpr uint8_t kMmapBufDataValid        = 0x55;
static constexpr uint8_t kMmapBufDataFinished     = 0xAA;
static constexpr uint8_t kMmapBufDataInvalid      = 0xFF;
static constexpr size_t kRichtapMmapBufSize       = 1000;
static constexpr size_t kRichtapMmapBufSum        = 16;
static constexpr size_t kRichtapOneShotBufBytes   = kRichtapMmapBufSize * kRichtapMmapBufSum;
static constexpr size_t kRichtapOneShotMaxSamples = 2048;  // AW8693x SRAM FIFO (~85 ms @ 24 kHz)
static constexpr size_t kRichtapMmapPageOrder     = 2;
static constexpr int32_t kRtpSlotTimeoutMs        = 500;

static_assert(offsetof(RichtapMmapBuf, data) == 24, "RichtapMmapBuf layout mismatch with kernel");

// RTP timing and scaling parameters
static constexpr int32_t kRtpSampleRateHz          = 24000;
static constexpr int32_t kRtpSamplesPerMs          = kRtpSampleRateHz / 1000;
static constexpr int32_t kRtpMaxInlineGapMs        = 20;
static constexpr int32_t kRtpDrainMarginMs         = 2;
static constexpr int32_t kRtpMinUninterruptibleMs  = 15;
static constexpr int32_t kRtpOneShotLeadInMs       = 4;   // 96-byte FIFO pre-buffer before pulse
static constexpr size_t kRtpOneShotLeadInSamples   = kRtpOneShotLeadInMs * kRtpSamplesPerMs;
static constexpr int32_t kRtpOneShotI2cBytesPerMs  = 85;
static constexpr int32_t kRtpHardwareFifoMs        = 90;
static constexpr int32_t kRtpHardwareDrainSlackMs  = 40;
static constexpr int32_t kSysfsWorkDrainMs         = 6;
static constexpr int32_t kSysfsTimerDrainMs        = 12;
static constexpr int32_t kExternalIdleTimeoutMs    = 150;
static constexpr int32_t kExternalStallRestartMs   = 150;
static constexpr float kRtpScaleExponent           = 0.72f;
static constexpr float kRtpSilentScaleThreshold    = 0.015f;
static constexpr float kRtpQuietAccentRatio        = 0.5f;
static constexpr float kRtpQuietAccentRiseBoost    = 1.6f;
static constexpr float kRtpQuietAccentFallBoost    = 2.9f;
static constexpr double kLraNominalQ               = 8.0;

// Hardware boost voltage and PLAYCFG2 gain limits (0x80 = 1.0x)
static constexpr uint32_t kDefaultVmaxMv    = 9000;
static constexpr uint8_t kMinGain           = 0x01;
static constexpr uint8_t kMaxClickGain      = 0xFF;
static constexpr uint8_t kMaxLoopGain       = 0x98;
static constexpr uint8_t kDefaultGain       = 0x80;
static constexpr uint8_t kRtpTransientGain  = 0xE0;  // 1.75x headroom for transient clicks/ticks

// Boot-calibrated F0 defaults (kernel units: 0.1 Hz)
static constexpr float kDefaultResonantFreqHz = 170.0f;
static constexpr uint32_t kMinValidF0DeciHz   = 1530;
static constexpr uint32_t kMaxValidF0DeciHz   = 1870;

// RAM waveform indices used by on()
static constexpr int kWaveClick    = 1;
static constexpr int kWaveLoopSine = 4;
static constexpr int32_t kShortDurationMs = 100;

// Pixel CS40L26-calibrated 24 kHz RTP durations (ms)
static constexpr int32_t kPrimClickDurationMs     = 12;
static constexpr int32_t kPrimLightTickDurationMs = 8;
static constexpr int32_t kPrimLowTickDurationMs   = 12;
static constexpr int32_t kPrimThudDurationMs      = 50;
static constexpr int32_t kPrimQuickRiseDurationMs = 150;
static constexpr int32_t kPrimSlowRiseDurationMs  = 500;
static constexpr int32_t kPrimQuickFallDurationMs = 100;
static constexpr int32_t kPrimSpinDurationMs      = 133;
static constexpr int32_t kRtpHeavyClickDurationMs = 14;
static constexpr int32_t kRtpPopDurationMs        = 12;
static constexpr int32_t kDoubleClickGapMs        = 75;

// Composition limits
static constexpr int32_t kComposeSizeMax    = 512;
static constexpr int32_t kComposeDelayMaxMs = 1000;
static constexpr size_t kLowTickCoalesceMin = 8;

namespace {

constexpr double kTwoPi = 6.28318530717958647692;
constexpr double kPi    = 3.14159265358979323846;

bool getPrimitiveDurationInternal(CompositePrimitive p, int32_t* durationMs) {
    switch (p) {
        case CompositePrimitive::NOOP:
            *durationMs = 0;
            return true;
        case CompositePrimitive::CLICK:
            *durationMs = kPrimClickDurationMs;
            return true;
        case CompositePrimitive::THUD:
            *durationMs = kPrimThudDurationMs;
            return true;
        case CompositePrimitive::SPIN:
            *durationMs = kPrimSpinDurationMs;
            return true;
        case CompositePrimitive::QUICK_RISE:
            *durationMs = kPrimQuickRiseDurationMs;
            return true;
        case CompositePrimitive::SLOW_RISE:
            *durationMs = kPrimSlowRiseDurationMs;
            return true;
        case CompositePrimitive::QUICK_FALL:
            *durationMs = kPrimQuickFallDurationMs;
            return true;
        case CompositePrimitive::LIGHT_TICK:
            *durationMs = kPrimLightTickDurationMs;
            return true;
        case CompositePrimitive::LOW_TICK:
            *durationMs = kPrimLowTickDurationMs;
            return true;
        default:
            return false;
    }
}

int8_t clampPcmSample(double v) {
    return static_cast<int8_t>(std::clamp(static_cast<int>(std::lround(v)), -127, 127));
}

// Inverse 2nd-order LRA drive: u(t) = x(t) + x'(t)/(w0*Q) + x''(t)/w0^2
// Injects counter-phase active braking automatically for compact-support target displacement x(t).
std::vector<int8_t> inverseLraDrive(const std::vector<double>& targetX, int32_t totalMs,
                                    double f0Hz, double peakAmp) {
    const size_t totalSamples = static_cast<size_t>(totalMs) * kRtpSamplesPerMs;
    const size_t activeSamples = std::min(totalSamples, targetX.size());
    std::vector<int8_t> out(totalSamples, 0);
    if (activeSamples == 0) {
        return out;
    }

    const double dt = 1.0 / static_cast<double>(kRtpSampleRateHz);
    const double w0 = kTwoPi * f0Hz;
    const double invW0Q = 1.0 / (w0 * kLraNominalQ);
    const double invW0Sq = 1.0 / (w0 * w0);

    std::vector<double> drive(activeSamples, 0.0);
    double maxAbs = 0.0;
    for (size_t i = 0; i < activeSamples; ++i) {
        const double xm = (i > 0) ? targetX[i - 1] : 0.0;
        const double x0 = targetX[i];
        const double xp = (i + 1 < activeSamples) ? targetX[i + 1] : 0.0;
        const double dx = (xp - xm) / (2.0 * dt);
        const double ddx = (xp - 2.0 * x0 + xm) / (dt * dt);
        drive[i] = x0 + dx * invW0Q + ddx * invW0Sq;
        maxAbs = std::max(maxAbs, std::fabs(drive[i]));
    }

    if (maxAbs < 1e-12) {
        return out;
    }
    const double scale = peakAmp / maxAbs;
    for (size_t i = 0; i < activeSamples; ++i) {
        out[i] = clampPcmSample(drive[i] * scale);
    }
    return out;
}

std::vector<int8_t> synthCrispPulse(int32_t totalMs, double activeMs, double freqStartHz,
                                    double freqEndHz, double f0Hz, double peakAmp, bool useCos,
                                    double asym) {
    const size_t totalSamples = static_cast<size_t>(totalMs) * kRtpSamplesPerMs;
    const size_t activeSamples = std::min(
            totalSamples, static_cast<size_t>(std::lround(activeMs * kRtpSamplesPerMs)));
    if (activeSamples < 2) {
        return std::vector<int8_t>(totalSamples, 0);
    }

    std::vector<double> targetX(activeSamples, 0.0);
    double phase = 0.0;
    const double dt = 1.0 / static_cast<double>(kRtpSampleRateHz);
    const double denom = static_cast<double>(activeSamples - 1);

    for (size_t i = 0; i < activeSamples; ++i) {
        const double u = static_cast<double>(i) / denom;
        phase += kTwoPi * (freqStartHz + (freqEndHz - freqStartHz) * u) * dt;
        const double uEnv = (asym > 0.0) ? std::pow(u, 1.0 - asym) : u;
        const double s = std::sin(kPi * uEnv);
        targetX[i] = (s * s) * (useCos ? std::cos(phase) : std::sin(phase));
    }
    return inverseLraDrive(targetX, totalMs, f0Hz, peakAmp);
}

std::vector<int8_t> synthChirp(int32_t totalMs, double activeMs, double freqStartHz,
                               double freqEndHz, double ampStart, double ampEnd, double fadeInMs,
                               double fadeOutMs, double f0Hz, double peakAmp) {
    const size_t totalSamples = static_cast<size_t>(totalMs) * kRtpSamplesPerMs;
    const size_t activeSamples = std::min(
            totalSamples, static_cast<size_t>(std::lround(activeMs * kRtpSamplesPerMs)));
    if (activeSamples < 2) {
        return std::vector<int8_t>(totalSamples, 0);
    }

    std::vector<double> targetX(activeSamples, 0.0);
    double phase = 0.0;
    const double dt = 1.0 / static_cast<double>(kRtpSampleRateHz);
    const double activeSec = activeMs / 1000.0;
    const double fadeInSec = fadeInMs / 1000.0;
    const double fadeOutSec = fadeOutMs / 1000.0;
    const double denom = static_cast<double>(activeSamples - 1);
    const bool falling = (ampStart > ampEnd);

    for (size_t i = 0; i < activeSamples; ++i) {
        const double t = static_cast<double>(i) * dt;
        const double u = static_cast<double>(i) / denom;
        phase += kTwoPi * (freqStartHz + (freqEndHz - freqStartHz) * u) * dt;

        const double w = falling ? (1.0 - u) : u;
        const double curve = falling ? std::pow(w, 1.4) : (w * (0.35 + 0.65 * w));
        const double amp = falling ? (ampEnd + (ampStart - ampEnd) * curve)
                                   : (ampStart + (ampEnd - ampStart) * curve);
        double edge = 1.0;
        if (fadeInSec > 0.0 && t < fadeInSec) {
            const double s = std::sin(0.5 * kPi * (t / fadeInSec));
            edge *= s * s;
        }
        if (fadeOutSec > 0.0 && t > activeSec - fadeOutSec) {
            const double s = std::sin(0.5 * kPi * ((activeSec - t) / fadeOutSec));
            edge *= s * s;
        }
        targetX[i] = amp * edge * std::sin(phase);
    }
    return inverseLraDrive(targetX, totalMs, f0Hz, peakAmp);
}

// Pixel CS40L26-style two-lobe SPIN (44 ms lobe -> 40 ms valley -> 44 ms lobe).
std::vector<int8_t> synthSpin(int32_t totalMs, double f0Hz) {
    const size_t totalSamples = static_cast<size_t>(totalMs) * kRtpSamplesPerMs;
    const size_t activeSamples =
            (totalMs > 5) ? static_cast<size_t>(totalMs - 5) * kRtpSamplesPerMs : totalSamples;
    if (activeSamples < 2) {
        return std::vector<int8_t>(totalSamples, 0);
    }

    std::vector<double> targetX(activeSamples, 0.0);
    double phase = 0.0;
    const double dt = 1.0 / static_cast<double>(kRtpSampleRateHz);
    constexpr double kLobeSec = 0.044;
    constexpr double kGapSec  = 0.040;

    for (size_t i = 0; i < activeSamples; ++i) {
        const double t = static_cast<double>(i) * dt;
        double freq = f0Hz * 0.70;
        double env = 0.0;
        if (t < kLobeSec) {
            const double arch = std::max(0.0, std::sin(kPi * (t / kLobeSec)));
            freq = f0Hz * (0.70 + 0.32 * arch);
            env = std::pow(arch, 1.6);
        } else if (t >= kLobeSec + kGapSec) {
            const double u = std::min(1.0, (t - (kLobeSec + kGapSec)) / kLobeSec);
            const double arch = std::max(0.0, std::sin(kPi * u));
            freq = f0Hz * (0.70 + 0.32 * arch);
            env = std::pow(arch, 1.6);
        }
        phase += kTwoPi * freq * dt;
        targetX[i] = env * std::sin(phase);
    }
    return inverseLraDrive(targetX, totalMs, f0Hz, 48.0);
}

}  // namespace

Vibrator::Vibrator() {
    const std::string chipId = readNode(kNodeChipId);
    mHasAutoBrake = nodeExists(kNodeAutoBrake);
    mResonantFreqHz = readResonantFrequency();
    initPrimitiveWaves();

    bool rtpReady = false;
    {
        std::lock_guard lock(mMutex);
        writeNode(kNodeVmax, std::to_string(kDefaultVmaxMv));
        setGainLocked(kDefaultGain);
        setAutoBrakeLocked(false);
        ensureRamReadyLocked();
        rtpReady = ensureRtpReadyLocked();
    }

    mExternalWakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    mExternalListenFd = android_get_control_socket(nothing::haptics::kHapticsSocketName);
    if (mExternalListenFd >= 0 && listen(mExternalListenFd, 2) < 0) {
        LOG(ERROR) << "Vibrator HAL: listen failed: " << strerror(errno);
        close(mExternalListenFd);
        mExternalListenFd = -1;
    }

    LOG(INFO) << "Vibrator HAL: init (chip=" << (chipId.empty() ? "unknown" : chipId)
              << ", f0=" << mResonantFreqHz << " Hz, auto_brake=" << mHasAutoBrake
              << ", rtp=" << rtpReady
              << ", audio_haptics=" << (mExternalListenFd >= 0) << ")";

    mWorker = std::thread(&Vibrator::workerLoop, this);
    if (mExternalListenFd >= 0) {
        mExternalThread = std::thread(&Vibrator::externalAudioLoop, this);
    }
}

Vibrator::~Vibrator() {
    {
        std::lock_guard lock(mMutex);
        mStopping = true;
        ++mGeneration;
        mHasJob = false;
        mJobActive = false;
        mRamActive = false;
        mLoopActive = false;
        mExternalControl = false;
        mActiveCallback = nullptr;
        stopRtpLocked(/*force=*/true);
        stopHardwareLocked();
    }
    mCv.notify_all();
    if (mExternalWakeFd >= 0) {
        const uint64_t wake = 1;
        (void)write(mExternalWakeFd, &wake, sizeof(wake));
    }
    if (mExternalThread.joinable()) {
        mExternalThread.join();
    }
    if (mWorker.joinable()) {
        mWorker.join();
    }
    if (mExternalListenFd >= 0) {
        close(mExternalListenFd);
        mExternalListenFd = -1;
    }
    if (mExternalWakeFd >= 0) {
        close(mExternalWakeFd);
        mExternalWakeFd = -1;
    }

    std::lock_guard lock(mMutex);
    if (mRtpMap != nullptr) {
        munmap(mRtpMap, mRtpMapSize);
        mRtpMap = nullptr;
        mRtpMapSize = 0;
    }
    if (mRtpFd >= 0) {
        close(mRtpFd);
        mRtpFd = -1;
    }
}

void Vibrator::initPrimitiveWaves() {
    const double f0 = static_cast<double>(mResonantFreqHz);
    auto setWave = [this](CompositePrimitive p, std::vector<int8_t>&& wave) {
        mPrimitiveWaves[static_cast<size_t>(p)] = std::move(wave);
    };

    setWave(CompositePrimitive::CLICK,
            synthCrispPulse(kPrimClickDurationMs, 8.5, f0 * 1.20, f0 * 1.02, f0, 127.0, true, 0.0));
    setWave(CompositePrimitive::LIGHT_TICK,
            synthCrispPulse(kPrimLightTickDurationMs, 6.5, f0 * 1.32, f0 * 1.15, f0, 82.0, false,
                            0.0));
    setWave(CompositePrimitive::LOW_TICK,
            synthCrispPulse(kPrimLowTickDurationMs, 6.5, f0 * 1.00, f0 * 0.88, f0, 64.0, false,
                            0.0));
    setWave(CompositePrimitive::THUD,
            synthCrispPulse(kPrimThudDurationMs, 44.0, f0 * 0.85, f0 * 0.50, f0, 125.0, false,
                            0.45));
    setWave(CompositePrimitive::QUICK_RISE,
            synthChirp(kPrimQuickRiseDurationMs, 144.0, f0 * 0.62, f0 * 1.04, 0.05, 1.00, 12.0,
                       18.0, f0, 44.0));
    setWave(CompositePrimitive::SLOW_RISE,
            synthChirp(kPrimSlowRiseDurationMs, 490.0, f0 * 0.55, f0 * 1.04, 0.03, 1.00, 25.0,
                       30.0, f0, 42.0));
    setWave(CompositePrimitive::QUICK_FALL,
            synthChirp(kPrimQuickFallDurationMs, 53.0, f0 * 1.17, f0 * 0.83, 1.00, 0.05, 9.5,
                       9.5, f0, 98.0));
    setWave(CompositePrimitive::SPIN, synthSpin(kPrimSpinDurationMs, f0));

    mHeavyClickWave = synthCrispPulse(kRtpHeavyClickDurationMs, 10.0, f0 * 1.12, f0 * 0.95, f0,
                                      88.0, true, 0.0);
    mPopWave = synthCrispPulse(kRtpPopDurationMs, 8.5, f0 * 0.92, f0 * 1.28, f0, 92.0, false,
                               0.15);
}

const std::vector<int8_t>* Vibrator::getPrimitiveWave(CompositePrimitive primitive) const {
    const int32_t idx = static_cast<int32_t>(primitive);
    if (idx < 0 || static_cast<size_t>(idx) >= mPrimitiveWaves.size()) {
        return nullptr;
    }
    const auto& wave = mPrimitiveWaves[static_cast<size_t>(idx)];
    return wave.empty() ? nullptr : &wave;
}

bool Vibrator::ensureRtpReadyLocked() {
    if (mRtpFd >= 0 && mRtpMap != nullptr) {
        return true;
    }
    if (mRtpInitAttempted) {
        return false;
    }

    int fd = open(kRichtapDevPath, O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        if (errno != ENOENT) {
            mRtpInitAttempted = true;
            LOG(WARNING) << "Vibrator HAL: open " << kRichtapDevPath << " failed: "
                         << strerror(errno);
        }
        return false;
    }

    const size_t mapSize = static_cast<size_t>(getpagesize()) << kRichtapMmapPageOrder;
    void* ptr = (mapSize >= sizeof(RichtapMmapBuf) * kRichtapMmapBufSum)
                        ? mmap(nullptr, mapSize, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0)
                        : MAP_FAILED;
    if (ptr == MAP_FAILED) {
        LOG(WARNING) << "Vibrator HAL: mmap " << kRichtapDevPath << " failed";
        close(fd);
        mRtpInitAttempted = true;
        return false;
    }

    mRtpFd = fd;
    mRtpMap = reinterpret_cast<RichtapMmapBuf*>(ptr);
    mRtpMapSize = mapSize;
    mRtpOneShotBuf.assign(kRichtapOneShotBufBytes, 0);
    mRtpInitAttempted = true;
    return true;
}

void Vibrator::waitProtectedRtpPulseLocked() {
    const auto now = std::chrono::steady_clock::now();
    if (now < mRtpProtectedEndTime) {
        const auto maxTarget =
                now + std::chrono::milliseconds(kRtpMinUninterruptibleMs + kRtpOneShotLeadInMs +
                                                kRtpDrainMarginMs);
        std::this_thread::sleep_until(std::min(mRtpProtectedEndTime, maxTarget));
    }
    mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
}

void Vibrator::stopRtpLocked(bool force) {
    const auto now = std::chrono::steady_clock::now();
    if (!force && !mStopping && !mRtpStreamActive && !mExternalRtpActive &&
        now < mRtpProtectedEndTime) {
        // Let short transient pulses finish their braking tail instead of stopping mid-swing.
        mRtpActive = false;
        return;
    }
    const bool mayBePlaying =
            mRtpActive || mRtpStreamActive || mExternalRtpActive || (now < mRtpHardwareEndTime);
    if (mRtpFd >= 0 && (force || mayBePlaying)) {
        if (ioctl(mRtpFd, kRichtapStopMode, 0) < 0) {
            LOG(ERROR) << "Vibrator HAL: RICHTAP_STOP_MODE failed: " << strerror(errno);
        }
    }
    mRtpActive = false;
    mRtpStreamActive = false;
    mExternalRtpActive = false;
    mExternalSlotIdx = 0;
    mRtpHardwareEndTime = std::chrono::steady_clock::time_point{};
    mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
}

bool Vibrator::waitUntilCancelledLocked(std::unique_lock<std::mutex>& lock, uint64_t gen,
                                        std::chrono::steady_clock::time_point deadline) {
    ::android::base::ScopedLockAssertion lockAssertion(mMutex);
    return mCv.wait_until(lock, deadline, [this, gen]() {
        ::android::base::ScopedLockAssertion predLock(mMutex);
        return mStopping || mGeneration != gen;
    });
}

bool Vibrator::isTransientTapBurst(const std::vector<RtpEvent>& events) {
    float maxTransientScale = 0.0f;
    for (const auto& ev : events) {
        if (ev.customWave != nullptr || ev.primitive == CompositePrimitive::CLICK ||
            ev.primitive == CompositePrimitive::LIGHT_TICK ||
            ev.primitive == CompositePrimitive::LOW_TICK) {
            maxTransientScale = std::max(maxTransientScale, ev.scale);
        }
    }
    if (maxTransientScale <= 0.0f) {
        return false;
    }

    bool seenTransient = false;
    for (size_t i = 0; i < events.size(); ++i) {
        if (events[i].customWave != nullptr) {
            seenTransient = true;
            continue;
        }
        const auto p = events[i].primitive;
        if (p == CompositePrimitive::QUICK_RISE || p == CompositePrimitive::QUICK_FALL) {
            if (seenTransient && i + 1 == events.size() && events[i].delayMs == 0 &&
                events[i].scale <= maxTransientScale * kRtpQuietAccentRatio) {
                continue;
            }
            return false;
        }
        if (p != CompositePrimitive::CLICK && p != CompositePrimitive::LIGHT_TICK &&
            p != CompositePrimitive::LOW_TICK) {
            return false;
        }
        seenTransient = true;
        if (p == CompositePrimitive::LOW_TICK && i + 1 < events.size() &&
            events[i + 1].primitive == CompositePrimitive::LOW_TICK &&
            events[i + 1].delayMs == 0) {
            return false;
        }
    }
    return seenTransient;
}

bool Vibrator::streamRtpBurstLocked(std::unique_lock<std::mutex>& lock, uint64_t gen,
                                    const std::vector<RtpEvent>& events, int32_t totalDurationMs,
                                    std::chrono::steady_clock::time_point burstStart) {
    ::android::base::ScopedLockAssertion lockAssertion(mMutex);

    auto playStart = burstStart;
    int32_t effectiveDurationMs = totalDurationMs;
    auto waitUntilBurstEnd = [&](int32_t marginMs) -> bool {
        ::android::base::ScopedLockAssertion waitLock(mMutex);
        return waitUntilCancelledLocked(
                lock, gen, playStart + std::chrono::milliseconds(effectiveDurationMs + marginMs));
    };

    if (events.empty() || totalDurationMs <= 0) {
        return false;
    }
    if (mRtpFd < 0 || mRtpMap == nullptr) {
        return waitUntilBurstEnd(0);
    }

    const bool transientTap = isTransientTapBurst(events);
    const uint8_t targetGain = transientTap ? kRtpTransientGain : kDefaultGain;
    const size_t estimatedSamples = static_cast<size_t>(totalDurationMs) * kRtpSamplesPerMs;
    const bool useOneShot = (estimatedSamples > 0) &&
                            (estimatedSamples <= kRichtapOneShotMaxSamples) &&
                            (mRtpOneShotBuf.size() == kRichtapOneShotBufBytes);
    const size_t leadInSamples =
            (useOneShot && estimatedSamples + kRtpOneShotLeadInSamples <= kRichtapOneShotMaxSamples)
                    ? kRtpOneShotLeadInSamples
                    : 0;
    const int32_t leadInMs = (leadInSamples > 0) ? kRtpOneShotLeadInMs : 0;
    effectiveDurationMs = totalDurationMs + leadInMs;

    const int32_t hwDrainSlackMs =
            std::max<int32_t>(kRtpHardwareDrainSlackMs, effectiveDurationMs / 20);

    if (!useOneShot) {
        if (std::chrono::steady_clock::now() < mRtpProtectedEndTime) {
            if (waitUntilCancelledLocked(lock, gen, mRtpProtectedEndTime)) {
                return true;
            }
            mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
        }
        stopRtpLocked();
        drainSysfsWorkLocked();
        setAutoBrakeLocked(false);
        setGainLocked(targetGain);
        mLoopActive = false;
        mRamActive = false;

        if (ioctl(mRtpFd, kRichtapStreamMode, 0) < 0) {
            LOG(ERROR) << "Vibrator HAL: RICHTAP_STREAM_MODE failed: " << strerror(errno);
            stopRtpLocked(/*force=*/true);
            return waitUntilBurstEnd(0);
        }
        playStart = std::max(burstStart, std::chrono::steady_clock::now());
        mRtpActive = true;
        mRtpStreamActive = true;
        mRtpHardwareEndTime =
                playStart + std::chrono::milliseconds(effectiveDurationMs + hwDrainSlackMs);
        mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
    }

    enum class SlotWaitResult { READY, CANCELLED, TIMEOUT };
    size_t slotIdx = 0;
    size_t slotPos = 0;
    size_t oneShotLen = 0;
    uint8_t staging[kRichtapMmapBufSize];

    auto waitSlotFree = [&]() -> SlotWaitResult {
        ::android::base::ScopedLockAssertion waitLock(mMutex);
        RichtapMmapBuf* slot = &mRtpMap[slotIdx];
        const auto deadline =
                std::chrono::steady_clock::now() + std::chrono::milliseconds(kRtpSlotTimeoutMs);
        while (__atomic_load_n(&slot->status, __ATOMIC_ACQUIRE) != kMmapBufDataInvalid) {
            if (mCv.wait_for(lock, std::chrono::milliseconds(4), [this, gen]() {
                    ::android::base::ScopedLockAssertion predLock(mMutex);
                    return mStopping || mGeneration != gen;
                })) {
                return SlotWaitResult::CANCELLED;
            }
            if (mStopping || mGeneration != gen) {
                return SlotWaitResult::CANCELLED;
            }
            if (std::chrono::steady_clock::now() >= deadline) {
                LOG(ERROR) << "Vibrator HAL: timed out waiting for RTP ring slot " << slotIdx;
                return SlotWaitResult::TIMEOUT;
            }
        }
        return SlotWaitResult::READY;
    };

    auto flushStaging = [&]() -> SlotWaitResult {
        ::android::base::ScopedLockAssertion flushLock(mMutex);
        if (slotPos == 0) {
            return SlotWaitResult::READY;
        }
        if (useOneShot) {
            const size_t avail = (oneShotLen < kRichtapOneShotMaxSamples)
                                         ? (kRichtapOneShotMaxSamples - oneShotLen)
                                         : 0;
            const size_t copyLen = std::min(slotPos, avail);
            if (copyLen > 0) {
                std::memcpy(mRtpOneShotBuf.data() + sizeof(int32_t) + oneShotLen, staging, copyLen);
                oneShotLen += copyLen;
            }
            slotPos = 0;
            return SlotWaitResult::READY;
        }
        const SlotWaitResult res = waitSlotFree();
        if (res != SlotWaitResult::READY) {
            return res;
        }
        RichtapMmapBuf* slot = &mRtpMap[slotIdx];
        std::memcpy(slot->data, staging, slotPos);
        slot->length = static_cast<int16_t>(slotPos);
        __atomic_store_n(&slot->status, kMmapBufDataValid, __ATOMIC_RELEASE);
        slotIdx = (slotIdx + 1) % kRichtapMmapBufSum;
        slotPos = 0;
        return SlotWaitResult::READY;
    };

    auto pushZeros = [&](size_t count) -> SlotWaitResult {
        while (count > 0) {
            const size_t chunk = std::min(count, kRichtapMmapBufSize - slotPos);
            std::memset(staging + slotPos, 0, chunk);
            slotPos += chunk;
            count -= chunk;
            if (slotPos == kRichtapMmapBufSize) {
                const SlotWaitResult res = flushStaging();
                if (res != SlotWaitResult::READY) {
                    return res;
                }
            }
        }
        return SlotWaitResult::READY;
    };

    auto pushScaledWave = [&](const std::vector<int8_t>& wave, float scale,
                              bool isClickWave) -> SlotWaitResult {
        const float clamped = std::clamp(scale, 0.0f, 1.0f);
        float effScale;
        if (transientTap) {
            effScale = isClickWave
                               ? ((clamped <= 0.70f)
                                          ? (clamped * 0.78f)
                                          : (0.546f + (clamped - 0.70f) * (0.454f / 0.30f)))
                               : clamped;
        } else {
            effScale = std::pow(clamped, kRtpScaleExponent);
        }
        size_t offset = 0;
        while (offset < wave.size()) {
            const size_t chunk = std::min(wave.size() - offset, kRichtapMmapBufSize - slotPos);
            for (size_t k = 0; k < chunk; ++k) {
                const int val = static_cast<int>(std::lround(wave[offset + k] * effScale));
                staging[slotPos + k] =
                        static_cast<uint8_t>(static_cast<int8_t>(std::clamp(val, -127, 127)));
            }
            slotPos += chunk;
            offset += chunk;
            if (slotPos == kRichtapMmapBufSize) {
                const SlotWaitResult res = flushStaging();
                if (res != SlotWaitResult::READY) {
                    return res;
                }
            }
        }
        return SlotWaitResult::READY;
    };

    auto pushContinuousLowTickRun = [&](size_t startIdx, size_t runLen) -> SlotWaitResult {
        const size_t segSamples = static_cast<size_t>(kPrimLowTickDurationMs) * kRtpSamplesPerMs;
        const size_t totalSamples = runLen * segSamples;
        const size_t fadeSamples =
                std::min<size_t>(15 * static_cast<size_t>(kRtpSamplesPerMs), totalSamples / 3);
        const double f0 = static_cast<double>(mResonantFreqHz);
        const double freqRatio = 0.76;
        const double freq = f0 * freqRatio;
        const double dt = 1.0 / static_cast<double>(kRtpSampleRateHz);
        const double w0 = kTwoPi * f0;
        const double invW0Q = 1.0 / (w0 * kLraNominalQ);
        const double invW0Sq = 1.0 / (w0 * w0);
        const double invGain = std::max(
                0.2, std::hypot(1.0 - freqRatio * freqRatio, freqRatio / kLraNominalQ));
        const double scaleFactor = 95.0 / invGain;

        auto xAt = [&](size_t idx) -> double {
            const size_t seg = idx / segSamples;
            const double rem =
                    static_cast<double>(idx % segSamples) / static_cast<double>(segSamples);
            const double s0 = static_cast<double>(events[startIdx + seg].scale);
            const double s1 = (seg + 1 < runLen)
                                      ? static_cast<double>(events[startIdx + seg + 1].scale)
                                      : s0;
            const double amp = std::clamp(s0 + (s1 - s0) * rem, 0.0, 1.0);
            double edge = 1.0;
            if (fadeSamples > 0) {
                if (idx < fadeSamples) {
                    const double s = std::sin(0.5 * kPi * static_cast<double>(idx) /
                                              static_cast<double>(fadeSamples));
                    edge *= s * s;
                }
                if (idx >= totalSamples - fadeSamples) {
                    const double s =
                            std::sin(0.5 * kPi * static_cast<double>(totalSamples - 1 - idx) /
                                     static_cast<double>(fadeSamples));
                    edge *= s * s;
                }
            }
            return amp * edge * std::sin(kTwoPi * freq * static_cast<double>(idx) * dt);
        };

        double xm = 0.0;
        double x0 = xAt(0);
        for (size_t idx = 0; idx < totalSamples; ++idx) {
            const double xp = (idx + 1 < totalSamples) ? xAt(idx + 1) : 0.0;
            const double dx = (xp - xm) / (2.0 * dt);
            const double ddx = (xp - 2.0 * x0 + xm) / (dt * dt);
            staging[slotPos++] =
                    static_cast<uint8_t>(clampPcmSample((x0 + dx * invW0Q + ddx * invW0Sq) *
                                                        scaleFactor));
            xm = x0;
            x0 = xp;
            if (slotPos == kRichtapMmapBufSize) {
                const SlotWaitResult res = flushStaging();
                if (res != SlotWaitResult::READY) {
                    return res;
                }
            }
        }
        return SlotWaitResult::READY;
    };

    SlotWaitResult status = SlotWaitResult::READY;
    if (leadInSamples > 0) {
        // Prepend 4 ms of leading silence so the AW8693x SRAM FIFO buffers ahead of the active
        // pulse during I2C transfer before the LRA starts moving.
        status = pushZeros(leadInSamples);
    }

    for (size_t i = 0; status == SlotWaitResult::READY && i < events.size();) {
        const auto& ev = events[i];
        if (ev.delayMs > 0) {
            status = pushZeros(static_cast<size_t>(ev.delayMs) * kRtpSamplesPerMs);
            if (status != SlotWaitResult::READY) {
                break;
            }
        }
        if (ev.customWave != nullptr) {
            if (ev.scale > 0.0f) {
                status = pushScaledWave(*ev.customWave, ev.scale, /*isClickWave=*/false);
            }
            ++i;
            continue;
        }
        if (ev.primitive == CompositePrimitive::LOW_TICK && ev.scale > 0.0f) {
            size_t j = i + 1;
            bool sameScale = true;
            while (j < events.size() && events[j].primitive == CompositePrimitive::LOW_TICK &&
                   events[j].delayMs == 0 && events[j].scale > 0.0f) {
                if (std::fabs(events[j].scale - ev.scale) > 1e-4f) {
                    sameScale = false;
                }
                ++j;
            }
            const size_t runLen = j - i;
            if (runLen >= 2 && !sameScale) {
                status = pushContinuousLowTickRun(i, runLen);
                i = j;
                continue;
            }
            if (runLen >= 2 && sameScale) {
                const auto* tickWave = getPrimitiveWave(CompositePrimitive::LIGHT_TICK);
                if (tickWave != nullptr) {
                    const size_t tickSamples = tickWave->size();
                    const size_t totalRunSamples =
                            runLen * static_cast<size_t>(kPrimLowTickDurationMs) * kRtpSamplesPerMs;
                    const size_t strideSamples =
                            (runLen < kLowTickCoalesceMin)
                                    ? totalRunSamples
                                    : static_cast<size_t>(4 * kPrimLowTickDurationMs) *
                                              kRtpSamplesPerMs;

                    size_t emitted = 0;
                    if (i > 0 && ev.delayMs == 0 && totalRunSamples > strideSamples) {
                        const size_t leadGap = std::min(
                                totalRunSamples,
                                static_cast<size_t>(3 * kPrimLowTickDurationMs) * kRtpSamplesPerMs);
                        status = pushZeros(leadGap);
                        emitted += leadGap;
                    }

                    const float microTickScale = std::min(1.0f, ev.scale * 1.35f);
                    while (status == SlotWaitResult::READY &&
                           emitted + tickSamples <= totalRunSamples) {
                        status = pushScaledWave(*tickWave, microTickScale, false);
                        if (status != SlotWaitResult::READY) {
                            break;
                        }
                        emitted += tickSamples;
                        const size_t remaining = totalRunSamples - emitted;
                        const size_t stepPad =
                                (strideSamples > tickSamples) ? (strideSamples - tickSamples) : 0;
                        if (remaining < stepPad + tickSamples) {
                            const size_t tailPad =
                                    (j < events.size())
                                            ? remaining
                                            : std::min(remaining,
                                                       static_cast<size_t>(2 * kRtpSamplesPerMs));
                            if (tailPad > 0) {
                                status = pushZeros(tailPad);
                            }
                            break;
                        }
                        status = pushZeros(stepPad);
                        emitted += stepPad;
                    }
                }
                i = j;
                continue;
            }
        }

        const auto* wave = getPrimitiveWave(ev.primitive);
        if (wave == nullptr || ev.scale <= 0.0f) {
            int32_t durMs = 0;
            if (getPrimitiveDurationInternal(ev.primitive, &durMs) && durMs > 0) {
                status = pushZeros(static_cast<size_t>(durMs) * kRtpSamplesPerMs);
            }
            ++i;
            continue;
        }

        float eventScale = ev.scale;
        if (transientTap && (ev.primitive == CompositePrimitive::QUICK_RISE ||
                             ev.primitive == CompositePrimitive::QUICK_FALL)) {
            const float boost = (ev.primitive == CompositePrimitive::QUICK_RISE)
                                        ? kRtpQuietAccentRiseBoost
                                        : kRtpQuietAccentFallBoost;
            eventScale = std::min(1.0f, eventScale * boost);
        }
        status = pushScaledWave(*wave, eventScale, ev.primitive == CompositePrimitive::CLICK);
        ++i;
    }

    if (status == SlotWaitResult::READY) {
        status = flushStaging();
    }

    if (useOneShot) {
        if (status != SlotWaitResult::READY || oneShotLen == 0) {
            return waitUntilBurstEnd(0);
        }
        if (std::chrono::steady_clock::now() < mRtpProtectedEndTime) {
            if (waitUntilCancelledLocked(lock, gen, mRtpProtectedEndTime)) {
                return true;
            }
            mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
        }
        const bool gainChanging = (mLastGain != targetGain);
        const bool hwDraining =
                mRtpActive || (std::chrono::steady_clock::now() < mRtpHardwareEndTime);
        if (mRtpStreamActive || mExternalRtpActive || (gainChanging && hwDraining)) {
            stopRtpLocked(/*force=*/true);
        }
        drainSysfsWorkLocked();
        // Enable hardware auto_brake on transient clicks/ticks so even a rare I2C FIFO underrun
        // is caught and braked cleanly instead of free-ringing; keep disabled for sliders/swells.
        setAutoBrakeLocked(transientTap);
        setGainLocked(targetGain);
        mLoopActive = false;
        mRamActive = false;

        const int32_t payloadLen = static_cast<int32_t>(oneShotLen);
        std::memcpy(mRtpOneShotBuf.data(), &payloadLen, sizeof(payloadLen));
        if (ioctl(mRtpFd, kRichtapRtpMode, mRtpOneShotBuf.data()) < 0) {
            LOG(ERROR) << "Vibrator HAL: RICHTAP_RTP_MODE failed: " << strerror(errno);
            stopRtpLocked(/*force=*/true);
            return waitUntilBurstEnd(0);
        }
        const auto nowAfterStart = std::chrono::steady_clock::now();
        const int32_t overlappedI2cMs = std::min<int32_t>(
                effectiveDurationMs / 2,
                static_cast<int32_t>(oneShotLen / kRtpOneShotI2cBytesPerMs));
        playStart = std::max(burstStart,
                             nowAfterStart - std::chrono::milliseconds(overlappedI2cMs));
        mRtpActive = true;
        mRtpStreamActive = false;
        mRtpHardwareEndTime =
                playStart + std::chrono::milliseconds(effectiveDurationMs + hwDrainSlackMs);
        if (transientTap && totalDurationMs <= kRtpMinUninterruptibleMs) {
            mRtpProtectedEndTime = nowAfterStart +
                                   std::chrono::milliseconds(effectiveDurationMs +
                                                             kRtpDrainMarginMs);
        } else {
            mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
        }
    } else if (status == SlotWaitResult::READY) {
        status = waitSlotFree();
        if (status == SlotWaitResult::READY) {
            RichtapMmapBuf* endSlot = &mRtpMap[slotIdx];
            endSlot->length = 0;
            __atomic_store_n(&endSlot->status, kMmapBufDataFinished, __ATOMIC_RELEASE);
            const auto minTailEnd = std::chrono::steady_clock::now() +
                                    std::chrono::milliseconds(
                                            std::min<int32_t>(effectiveDurationMs,
                                                              kRtpHardwareFifoMs) +
                                            kRtpHardwareDrainSlackMs);
            mRtpHardwareEndTime = std::max(mRtpHardwareEndTime, minTailEnd);
        }
    }

    if (status == SlotWaitResult::CANCELLED) {
        return true;
    }
    if (status == SlotWaitResult::TIMEOUT) {
        stopRtpLocked(/*force=*/true);
        return waitUntilBurstEnd(0);
    }

    const bool cancelled = waitUntilBurstEnd(kRtpDrainMarginMs);
    if (!cancelled && !mStopping && mGeneration == gen) {
        mRtpActive = false;
    }
    return cancelled;
}

bool Vibrator::nodeExists(const std::string& node) const {
    return access((std::string(kVibratorSysfsRoot) + node).c_str(), F_OK) == 0;
}

bool Vibrator::writeNode(const std::string& node, const std::string& value) {
    const std::string path = std::string(kVibratorSysfsRoot) + node;
    if (!::android::base::WriteStringToFile(value, path)) {
        LOG(ERROR) << "Vibrator HAL: write '" << value << "' -> " << path
                   << " failed: " << strerror(errno);
        return false;
    }
    return true;
}

std::string Vibrator::readNode(const std::string& node) const {
    std::string buf;
    if (!::android::base::ReadFileToString(std::string(kVibratorSysfsRoot) + node, &buf)) {
        return "";
    }
    return ::android::base::Trim(buf);
}

float Vibrator::readResonantFrequency() const {
    const std::string raw = readNode(kNodeLkF0);
    uint32_t f0DeciHz = 0;
    if (!raw.empty() && ::android::base::ParseUint(raw, &f0DeciHz) &&
        f0DeciHz >= kMinValidF0DeciHz && f0DeciHz <= kMaxValidF0DeciHz) {
        return static_cast<float>(f0DeciHz) / 10.0f;
    }
    return kDefaultResonantFreqHz;
}

void Vibrator::ensureRamReadyLocked() {
    if (mRamReady) {
        return;
    }
    const std::string raw = readNode(kNodeRamNum);
    if (raw.empty()) {
        return;
    }
    const auto eqPos = raw.find('=');
    const std::string numStr =
            (eqPos != std::string::npos) ? ::android::base::Trim(raw.substr(eqPos + 1)) : raw;
    int parsed = 0;
    if (::android::base::ParseInt(numStr, &parsed) && parsed > 0) {
        mRamNum = parsed;
        mRamReady = true;
        // Prime kernel's static index_init once ram_init is ready.
        writeNode(kNodeActivate, "0");
        if (writeNode(kNodeSeq, "1 0")) {
            mSeq1Cleared = true;
        }
        LOG(INFO) << "Vibrator HAL: RAM firmware ready (ram_num=" << mRamNum << ")";
    }
}

void Vibrator::setGainLocked(uint8_t gain) {
    const uint8_t clamped = std::clamp(gain, kMinGain, kMaxClickGain);
    if (mLastGain == clamped) {
        return;
    }
    if (writeNode(kNodeGain, std::to_string(static_cast<unsigned>(clamped)))) {
        mLastGain = clamped;
    }
}

void Vibrator::setAutoBrakeLocked(bool enable) {
    if (!mHasAutoBrake || mAutoBrakeEnabled == enable) {
        return;
    }
    if (writeNode(kNodeAutoBrake, enable ? "1" : "0")) {
        mAutoBrakeEnabled = enable;
    }
}

void Vibrator::stopHardwareLocked() {
    writeNode(kNodeActivate, "0");
    mSysfsWorkPending = true;
    mLastSysfsWorkTime = std::chrono::steady_clock::now();
    mLastGain = 0;
}

void Vibrator::drainSysfsWorkLocked() {
    if (!mSysfsWorkPending) {
        return;
    }
    const auto minDeadline = mLastSysfsWorkTime + std::chrono::milliseconds(kSysfsWorkDrainMs);
    const auto maxDeadline = mLastSysfsWorkTime + std::chrono::milliseconds(kSysfsTimerDrainMs);

    auto cur = std::chrono::steady_clock::now();
    while (cur < minDeadline) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
        cur = std::chrono::steady_clock::now();
    }
    while (mLoopTimerActive && cur < maxDeadline) {
        const std::string dur = readNode(kNodeDuration);
        if (dur.empty() || dur.find("= 0ms") != std::string::npos) {
            break;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
        cur = std::chrono::steady_clock::now();
    }

    mSysfsWorkPending = false;
    mLoopTimerActive = false;
    mLastGain = 0;
}

void Vibrator::playRamClickLocked(uint8_t gain) {
    waitProtectedRtpPulseLocked();
    stopRtpLocked();
    setAutoBrakeLocked(false);

    writeNode(kNodeIndex, std::to_string(std::clamp(kWaveClick, 1, std::max(1, mRamNum))));
    if (!mSeq1Cleared && writeNode(kNodeSeq, "1 0")) {
        mSeq1Cleared = true;
    }
    writeNode(kNodeLoop, "0 0");
    setGainLocked(gain);
    writeNode(kNodeBrightness, "1");
    mRamActive = true;
    mLoopActive = false;
    mSysfsWorkPending = true;
    mLoopTimerActive = false;
    mLastSysfsWorkTime = std::chrono::steady_clock::now();
}

void Vibrator::playLoopLocked(int32_t durationMs, uint8_t gain) {
    waitProtectedRtpPulseLocked();
    stopRtpLocked();
    writeNode(kNodeDuration, std::to_string(durationMs));
    writeNode(kNodeIndex, std::to_string(std::min(kWaveLoopSine, std::max(1, mRamNum))));
    if (!mSeq1Cleared && writeNode(kNodeSeq, "1 0")) {
        mSeq1Cleared = true;
    }
    setGainLocked(gain);
    writeNode(kNodeActivate, "1");
    mAutoBrakeEnabled = false;
    mLastGain = 0;
    mRamActive = false;
    mLoopActive = true;
    mSysfsWorkPending = true;
    mLoopTimerActive = true;
    mLastSysfsWorkTime = std::chrono::steady_clock::now();
}

uint8_t Vibrator::scaleToClickGain(float scale) {
    const float clamped = std::clamp(scale, 0.0f, 1.0f);
    const float gainF = (clamped <= 0.70f)
                                ? ((clamped / 0.70f) * static_cast<float>(kDefaultGain))
                                : (static_cast<float>(kDefaultGain) +
                                   ((clamped - 0.70f) / 0.30f) *
                                           static_cast<float>(kMaxClickGain - kDefaultGain));
    return static_cast<uint8_t>(
            std::clamp<int>(static_cast<int>(std::lround(gainF)), kMinGain, kMaxClickGain));
}

uint8_t Vibrator::scaleToLoopGain(float scale) {
    const float clamped = std::clamp(scale, 0.0f, 1.0f);
    return static_cast<uint8_t>(std::clamp<int>(
            static_cast<int>(std::lround(clamped * kMaxLoopGain)), kMinGain, kMaxLoopGain));
}

float Vibrator::strengthToRtpScale(EffectStrength strength) {
    switch (strength) {
        case EffectStrength::LIGHT:
            return 0.40f;
        case EffectStrength::MEDIUM:
            return 0.70f;
        case EffectStrength::STRONG:
        default:
            return 1.00f;
    }
}

void Vibrator::notifyCallback(const std::shared_ptr<IVibratorCallback>& callback) {
    if (callback && !callback->onComplete().isOk()) {
        LOG(ERROR) << "Vibrator HAL: failed to call onComplete";
    }
}

void Vibrator::workerLoop() {
    while (true) {
        std::shared_ptr<IVibratorCallback> callback;
        {
            std::unique_lock<std::mutex> lock(mMutex);
            ::android::base::ScopedLockAssertion lockAssertion(mMutex);
            mCv.wait(lock, [this]() {
                ::android::base::ScopedLockAssertion predLock(mMutex);
                return mStopping || mHasJob;
            });
            if (mStopping) {
                return;
            }

            Job job = std::move(mPendingJob);
            mHasJob = false;

            auto deadline = job.startTime;
            bool cancelled = false;

            for (const auto& step : job.steps) {
                if (step.delayMs > 0) {
                    deadline += std::chrono::milliseconds(step.delayMs);
                    if (waitUntilCancelledLocked(lock, job.generation, deadline)) {
                        cancelled = true;
                        break;
                    }
                }
                if (mStopping || mGeneration != job.generation) {
                    cancelled = true;
                    break;
                }

                if (step.type == StepType::WAIT) {
                    if (step.durationMs > 0) {
                        deadline += std::chrono::milliseconds(step.durationMs);
                        cancelled = waitUntilCancelledLocked(lock, job.generation, deadline);
                    }
                } else {
                    const auto burstStart = deadline;
                    cancelled = streamRtpBurstLocked(lock, job.generation, step.rtpEvents,
                                                     step.durationMs, burstStart);
                    deadline = burstStart + std::chrono::milliseconds(step.durationMs);
                }
                if (cancelled) {
                    break;
                }
            }

            if (!cancelled && !mStopping && mGeneration == job.generation) {
                if (mLoopActive) {
                    mSysfsWorkPending = true;
                    mLoopTimerActive = true;
                    mLastSysfsWorkTime = std::chrono::steady_clock::now();
                    mLastGain = 0;
                }
                mJobActive = false;
                mRamActive = false;
                mLoopActive = false;
                mIsOnMode = false;
                callback = std::move(mActiveCallback);
            }
        }
        notifyCallback(callback);
    }
}

void Vibrator::stopExternalRtpLocked() {
    if (mExternalRtpActive) {
        stopRtpLocked(/*force=*/true);
    }
}

void Vibrator::handleExternalPcmLocked(const uint8_t* data, size_t len) {
    if (!mExternalControl || mJobActive || mStopping || data == nullptr || len == 0 ||
        len > kRichtapMmapBufSize) {
        return;
    }
    if (!ensureRtpReadyLocked() || mRtpFd < 0 || mRtpMap == nullptr) {
        return;
    }

    const auto now = std::chrono::steady_clock::now();
    auto startExternalStream = [&]() -> bool {
        ::android::base::ScopedLockAssertion startLock(mMutex);
        waitProtectedRtpPulseLocked();
        stopRtpLocked(/*force=*/mExternalRtpActive);
        drainSysfsWorkLocked();
        setAutoBrakeLocked(false);
        setGainLocked(kDefaultGain);
        mLoopActive = false;
        mRamActive = false;
        if (ioctl(mRtpFd, kRichtapStreamMode, 0) < 0) {
            LOG(ERROR) << "Vibrator HAL: external RICHTAP_STREAM_MODE failed: " << strerror(errno);
            stopRtpLocked(/*force=*/true);
            return false;
        }
        mRtpActive = true;
        mRtpStreamActive = true;
        mExternalRtpActive = true;
        mExternalSlotIdx = 0;
        mLastExternalSlotConsumedTime = now;
        return true;
    };

    if (!mExternalRtpActive && !startExternalStream()) {
        return;
    }

    RichtapMmapBuf* slot = &mRtpMap[mExternalSlotIdx];
    if (__atomic_load_n(&slot->status, __ATOMIC_ACQUIRE) != kMmapBufDataInvalid) {
        if (now - mLastExternalSlotConsumedTime >
            std::chrono::milliseconds(kExternalStallRestartMs)) {
            if (!startExternalStream()) {
                return;
            }
            slot = &mRtpMap[mExternalSlotIdx];
        } else {
            return;
        }
    } else {
        mLastExternalSlotConsumedTime = now;
    }

    std::memcpy(slot->data, data, len);
    slot->length = static_cast<int16_t>(len);
    __atomic_store_n(&slot->status, kMmapBufDataValid, __ATOMIC_RELEASE);
    mExternalSlotIdx = (mExternalSlotIdx + 1) % kRichtapMmapBufSum;
    mRtpHardwareEndTime =
            now + std::chrono::milliseconds(kRtpHardwareFifoMs + kRtpHardwareDrainSlackMs);
}

void Vibrator::externalAudioLoop() {
    using nothing::haptics::HapticsPacketHeader;
    using nothing::haptics::HapticsPacketType;
    using nothing::haptics::kHapticsMaxPayloadBytes;
    using nothing::haptics::kHapticsPacketMagic;

    constexpr size_t kMaxFrameBytes = sizeof(HapticsPacketHeader) + kHapticsMaxPayloadBytes;
    uint8_t rxBuf[kMaxFrameBytes * 2];
    size_t rxLen = 0;
    int clientFd = -1;

    auto closeClient = [&]() {
        if (clientFd >= 0) {
            close(clientFd);
            clientFd = -1;
        }
        rxLen = 0;
        std::lock_guard lock(mMutex);
        stopExternalRtpLocked();
    };

    while (true) {
        bool externalRtpActive = false;
        {
            std::lock_guard lock(mMutex);
            if (mStopping) {
                break;
            }
            externalRtpActive = mExternalRtpActive;
        }

        struct pollfd fds[3];
        nfds_t nfds = 0;
        fds[nfds++] = {.fd = mExternalWakeFd, .events = POLLIN, .revents = 0};
        fds[nfds++] = {.fd = mExternalListenFd, .events = POLLIN, .revents = 0};
        if (clientFd >= 0) {
            fds[nfds++] = {.fd = clientFd, .events = POLLIN, .revents = 0};
        }

        const int rc = poll(fds, nfds, externalRtpActive ? kExternalIdleTimeoutMs : -1);
        if (rc < 0) {
            if (errno == EINTR) {
                continue;
            }
            break;
        }
        if (rc == 0) {
            std::lock_guard lock(mMutex);
            stopExternalRtpLocked();
            continue;
        }
        if (fds[0].revents & POLLIN) {
            uint64_t val = 0;
            (void)read(mExternalWakeFd, &val, sizeof(val));
            std::lock_guard lock(mMutex);
            if (mStopping) {
                break;
            }
        }
        if (fds[1].revents & POLLIN) {
            int newFd = accept4(mExternalListenFd, nullptr, nullptr, SOCK_NONBLOCK | SOCK_CLOEXEC);
            if (newFd >= 0) {
                closeClient();
                clientFd = newFd;
            }
        }
        if (nfds == 3 && (fds[2].revents & (POLLIN | POLLHUP | POLLERR))) {
            while (clientFd >= 0) {
                const ssize_t n =
                        recv(clientFd, rxBuf + rxLen, sizeof(rxBuf) - rxLen, MSG_DONTWAIT);
                if (n < 0) {
                    if (errno == EAGAIN || errno == EWOULDBLOCK) {
                        break;
                    }
                    if (errno == EINTR) {
                        continue;
                    }
                    closeClient();
                    break;
                }
                if (n == 0) {
                    closeClient();
                    break;
                }
                rxLen += static_cast<size_t>(n);

                size_t consumed = 0;
                bool framingError = false;
                while (rxLen - consumed >= sizeof(HapticsPacketHeader)) {
                    HapticsPacketHeader hdr{};
                    std::memcpy(&hdr, rxBuf + consumed, sizeof(hdr));
                    if (hdr.magic != kHapticsPacketMagic || hdr.length > kHapticsMaxPayloadBytes) {
                        framingError = true;
                        break;
                    }
                    const size_t frameSize = sizeof(HapticsPacketHeader) + hdr.length;
                    if (rxLen - consumed < frameSize) {
                        break;
                    }
                    const uint8_t* payload = rxBuf + consumed + sizeof(HapticsPacketHeader);
                    {
                        std::lock_guard lock(mMutex);
                        if (hdr.type == static_cast<uint8_t>(HapticsPacketType::PCM_24K_S8) &&
                            hdr.length > 0) {
                            handleExternalPcmLocked(payload, hdr.length);
                        } else if (hdr.type == static_cast<uint8_t>(HapticsPacketType::STOP)) {
                            stopExternalRtpLocked();
                        }
                    }
                    consumed += frameSize;
                }
                if (framingError) {
                    closeClient();
                    break;
                }
                if (consumed > 0) {
                    const size_t remaining = rxLen - consumed;
                    if (remaining > 0) {
                        std::memmove(rxBuf, rxBuf + consumed, remaining);
                    }
                    rxLen = remaining;
                }
            }
        }
    }

    closeClient();
}

ndk::ScopedAStatus Vibrator::getCapabilities(int32_t* _aidl_return) {
    *_aidl_return = IVibrator::CAP_ON_CALLBACK |
                    IVibrator::CAP_PERFORM_CALLBACK |
                    IVibrator::CAP_AMPLITUDE_CONTROL |
                    IVibrator::CAP_EXTERNAL_CONTROL |
                    IVibrator::CAP_COMPOSE_EFFECTS |
                    IVibrator::CAP_GET_RESONANT_FREQUENCY |
                    IVibrator::CAP_GET_Q_FACTOR;
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::off() {
    std::shared_ptr<IVibratorCallback> callback;
    {
        std::lock_guard lock(mMutex);
        const auto now = std::chrono::steady_clock::now();
        const bool protectedShortPulse =
                !mRtpStreamActive && !mExternalRtpActive && (now < mRtpProtectedEndTime);
        const bool wasRtp = mRtpActive || mRtpStreamActive || mExternalRtpActive ||
                            (now < mRtpHardwareEndTime);
        const bool shouldStopHw = mRamActive || mLoopActive;
        ++mGeneration;
        mHasJob = false;
        mJobActive = false;
        mRamActive = false;
        mLoopActive = false;
        mIsOnMode = false;
        mCurrentAmplitude = 1.0f;
        callback = std::move(mActiveCallback);
        if (protectedShortPulse) {
            mRtpActive = false;
        } else if (wasRtp) {
            stopRtpLocked(/*force=*/true);
        } else if (shouldStopHw) {
            stopHardwareLocked();
        }
    }
    mCv.notify_all();
    notifyCallback(callback);
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::on(int32_t timeoutMs,
                                const std::shared_ptr<IVibratorCallback>& callback) {
    if (timeoutMs <= 0) {
        return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_ILLEGAL_ARGUMENT));
    }

    std::shared_ptr<IVibratorCallback> prevCallback;
    {
        std::lock_guard lock(mMutex);
        ++mGeneration;
        prevCallback = std::move(mActiveCallback);
        mActiveCallback = callback;
        ensureRamReadyLocked();
        mIsOnMode = true;

        if (timeoutMs <= kShortDurationMs) {
            playRamClickLocked(scaleToClickGain(mCurrentAmplitude));
        } else {
            playLoopLocked(timeoutMs, scaleToLoopGain(mCurrentAmplitude));
        }

        JobStep step;
        step.type = StepType::WAIT;
        step.durationMs = timeoutMs;

        Job job;
        job.generation = mGeneration;
        job.startTime = std::chrono::steady_clock::now();
        job.steps = {std::move(step)};
        mPendingJob = std::move(job);
        mHasJob = true;
        mJobActive = true;
    }
    mCv.notify_all();
    notifyCallback(prevCallback);
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::perform(Effect effect, EffectStrength strength,
                                     const std::shared_ptr<IVibratorCallback>& callback,
                                     int32_t* _aidl_return) {
    if (strength != EffectStrength::LIGHT && strength != EffectStrength::MEDIUM &&
        strength != EffectStrength::STRONG) {
        return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
    }

    const float rtpScale = strengthToRtpScale(strength);
    int32_t resultDurationMs = 0;
    std::vector<JobStep> steps;

    auto pushBurst = [&](int32_t delayMs, int32_t durationMs, CompositePrimitive prim, float scale,
                         const std::vector<int8_t>* customWave = nullptr) {
        JobStep burst;
        burst.delayMs = delayMs;
        burst.durationMs = durationMs;
        burst.type = StepType::RTP_BURST;
        burst.rtpEvents.push_back({0, prim, scale, customWave});
        steps.push_back(std::move(burst));
    };

    switch (effect) {
        case Effect::CLICK:
            resultDurationMs = kPrimClickDurationMs;
            pushBurst(0, kPrimClickDurationMs, CompositePrimitive::CLICK, rtpScale);
            break;
        case Effect::DOUBLE_CLICK:
            resultDurationMs = kPrimClickDurationMs * 2 + kDoubleClickGapMs;
            pushBurst(0, kPrimClickDurationMs, CompositePrimitive::CLICK, rtpScale);
            pushBurst(kDoubleClickGapMs, kPrimClickDurationMs, CompositePrimitive::CLICK, rtpScale);
            break;
        case Effect::TICK:
            resultDurationMs = kPrimLightTickDurationMs;
            pushBurst(0, kPrimLightTickDurationMs, CompositePrimitive::LIGHT_TICK, rtpScale);
            break;
        case Effect::TEXTURE_TICK:
            resultDurationMs = kPrimLightTickDurationMs;
            pushBurst(0, kPrimLightTickDurationMs, CompositePrimitive::LIGHT_TICK, rtpScale * 0.85f);
            break;
        case Effect::THUD:
            resultDurationMs = kPrimThudDurationMs;
            pushBurst(0, kPrimThudDurationMs, CompositePrimitive::THUD, rtpScale);
            break;
        case Effect::HEAVY_CLICK:
            resultDurationMs = kRtpHeavyClickDurationMs;
            pushBurst(0, kRtpHeavyClickDurationMs, CompositePrimitive::NOOP, rtpScale,
                      &mHeavyClickWave);
            break;
        case Effect::POP:
            resultDurationMs = kRtpPopDurationMs;
            pushBurst(0, kRtpPopDurationMs, CompositePrimitive::NOOP, rtpScale, &mPopWave);
            break;
        default:
            return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
    }

    std::shared_ptr<IVibratorCallback> prevCallback;
    {
        std::lock_guard lock(mMutex);
        ensureRtpReadyLocked();
        ++mGeneration;
        prevCallback = std::move(mActiveCallback);
        mActiveCallback = callback;
        mIsOnMode = false;

        if (mRtpStreamActive || mExternalRtpActive) {
            stopRtpLocked(/*force=*/true);
        }
        if (mRamActive || mLoopActive) {
            stopHardwareLocked();
            mRamActive = false;
            mLoopActive = false;
        }

        Job job;
        job.generation = mGeneration;
        job.startTime = std::chrono::steady_clock::now();
        job.steps = std::move(steps);
        mPendingJob = std::move(job);
        mHasJob = true;
        mJobActive = true;
    }

    *_aidl_return = resultDurationMs;
    mCv.notify_all();
    notifyCallback(prevCallback);
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getSupportedEffects(std::vector<Effect>* _aidl_return) {
    *_aidl_return = {
            Effect::CLICK,
            Effect::DOUBLE_CLICK,
            Effect::TICK,
            Effect::THUD,
            Effect::POP,
            Effect::HEAVY_CLICK,
            Effect::TEXTURE_TICK,
    };
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::setAmplitude(float amplitude) {
    if (!(amplitude > 0.0f && amplitude <= 1.0f)) {
        return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_ILLEGAL_ARGUMENT));
    }
    std::lock_guard lock(mMutex);
    mCurrentAmplitude = amplitude;
    if (mIsOnMode) {
        setGainLocked(mLoopActive ? scaleToLoopGain(amplitude) : scaleToClickGain(amplitude));
    }
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::setExternalControl(bool enabled) {
    LOG(INFO) << "Vibrator HAL: setExternalControl(" << (enabled ? "true" : "false") << ")";
    std::shared_ptr<IVibratorCallback> prevCallback;
    {
        std::lock_guard lock(mMutex);
        if (mExternalControl == enabled) {
            return ndk::ScopedAStatus::ok();
        }
        ++mGeneration;
        mHasJob = false;
        mJobActive = false;
        mIsOnMode = false;
        prevCallback = std::move(mActiveCallback);

        if (enabled) {
            waitProtectedRtpPulseLocked();
        }
        stopRtpLocked(/*force=*/mExternalRtpActive);
        if (mRamActive || mLoopActive) {
            stopHardwareLocked();
            mRamActive = false;
            mLoopActive = false;
        }

        mExternalControl = enabled;
        if (enabled) {
            ensureRtpReadyLocked();
            setAutoBrakeLocked(false);
            setGainLocked(kDefaultGain);
        }
    }
    mCv.notify_all();
    notifyCallback(prevCallback);
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getCompositionDelayMax(int32_t* maxDelayMs) {
    *maxDelayMs = kComposeDelayMaxMs;
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getCompositionSizeMax(int32_t* maxSize) {
    *maxSize = kComposeSizeMax;
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getSupportedPrimitives(std::vector<CompositePrimitive>* supported) {
    *supported = {
            CompositePrimitive::NOOP,
            CompositePrimitive::CLICK,
            CompositePrimitive::THUD,
            CompositePrimitive::SPIN,
            CompositePrimitive::QUICK_RISE,
            CompositePrimitive::SLOW_RISE,
            CompositePrimitive::QUICK_FALL,
            CompositePrimitive::LIGHT_TICK,
            CompositePrimitive::LOW_TICK,
    };
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getPrimitiveDuration(CompositePrimitive primitive,
                                                  int32_t* durationMs) {
    if (!getPrimitiveDurationInternal(primitive, durationMs)) {
        return ndk::ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }
    return ndk::ScopedAStatus::ok();
}

std::vector<Vibrator::JobStep> Vibrator::buildRtpComposeSteps(
        const std::vector<CompositeEffect>& composite) {
    std::vector<JobStep> steps;
    int32_t pendingSilentMs = 0;
    JobStep curBurst;
    curBurst.type = StepType::RTP_BURST;
    bool inBurst = false;

    auto flushBurst = [&]() {
        if (inBurst) {
            steps.push_back(std::move(curBurst));
            curBurst = JobStep{};
            curBurst.type = StepType::RTP_BURST;
            inBurst = false;
        }
    };

    for (const auto& e : composite) {
        int32_t durMs = 0;
        getPrimitiveDurationInternal(e.primitive, &durMs);

        if (e.primitive == CompositePrimitive::NOOP || e.scale <= kRtpSilentScaleThreshold) {
            pendingSilentMs += e.delayMs + durMs;
            continue;
        }

        const int32_t gapMs = pendingSilentMs + e.delayMs;
        pendingSilentMs = 0;

        if (inBurst && gapMs <= kRtpMaxInlineGapMs) {
            curBurst.rtpEvents.push_back({gapMs, e.primitive, e.scale, nullptr});
            curBurst.durationMs += gapMs + durMs;
        } else {
            flushBurst();
            curBurst.delayMs = gapMs;
            curBurst.durationMs = durMs;
            curBurst.rtpEvents.push_back({0, e.primitive, e.scale, nullptr});
            inBurst = true;
        }
    }
    flushBurst();

    if (pendingSilentMs > 0) {
        JobStep tailWait;
        tailWait.type = StepType::WAIT;
        tailWait.durationMs = pendingSilentMs;
        steps.push_back(std::move(tailWait));
    }
    return steps;
}

ndk::ScopedAStatus Vibrator::compose(const std::vector<CompositeEffect>& composite,
                                     const std::shared_ptr<IVibratorCallback>& callback) {
    if (composite.size() > static_cast<size_t>(kComposeSizeMax)) {
        return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
    }
    for (const auto& e : composite) {
        if (e.delayMs < 0 || e.delayMs > kComposeDelayMaxMs ||
            !(e.scale >= 0.0f && e.scale <= 1.0f)) {
            return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
        }
        int32_t durMs = 0;
        if (!getPrimitiveDurationInternal(e.primitive, &durMs)) {
            return ndk::ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
        }
    }

    std::shared_ptr<IVibratorCallback> prevCallback;
    {
        std::lock_guard lock(mMutex);
        ensureRtpReadyLocked();
        std::vector<JobStep> steps = buildRtpComposeSteps(composite);

        ++mGeneration;
        prevCallback = std::move(mActiveCallback);
        mActiveCallback = callback;
        mIsOnMode = false;

        if (mRtpStreamActive || mExternalRtpActive || steps.empty() || steps[0].delayMs > 0 ||
            steps[0].type != StepType::RTP_BURST) {
            stopRtpLocked();
        }
        if (mLoopActive || mRamActive) {
            stopHardwareLocked();
            mLoopActive = false;
            mRamActive = false;
        }

        Job job;
        job.generation = mGeneration;
        job.startTime = std::chrono::steady_clock::now();
        job.steps = std::move(steps);
        mPendingJob = std::move(job);
        mHasJob = true;
        mJobActive = true;
    }
    mCv.notify_all();
    notifyCallback(prevCallback);
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getResonantFrequency(float* resonantFreqHz) {
    *resonantFreqHz = mResonantFreqHz;
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getQFactor(float* qFactor) {
    *qFactor = static_cast<float>(kLraNominalQ);
    return ndk::ScopedAStatus::ok();
}

// Unsupported AIDL V4 endpoints
ndk::ScopedAStatus Vibrator::performVendorEffect(const VendorEffect&,
                                                 const std::shared_ptr<IVibratorCallback>&) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getSupportedAlwaysOnEffects(std::vector<Effect>*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::alwaysOnEnable(int32_t, Effect, EffectStrength) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::alwaysOnDisable(int32_t) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getFrequencyResolution(float*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getFrequencyMinimum(float*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getBandwidthAmplitudeMap(std::vector<float>*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getPwlePrimitiveDurationMax(int32_t*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getPwleCompositionSizeMax(int32_t*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getSupportedBraking(std::vector<Braking>*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::composePwle(const std::vector<PrimitivePwle>&,
                                         const std::shared_ptr<IVibratorCallback>&) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getFrequencyToOutputAccelerationMap(
        std::vector<FrequencyAccelerationMapEntry>*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getPwleV2PrimitiveDurationMaxMillis(int32_t*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getPwleV2PrimitiveDurationMinMillis(int32_t*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::getPwleV2CompositionSizeMax(int32_t*) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}
ndk::ScopedAStatus Vibrator::composePwleV2(const CompositePwleV2&,
                                           const std::shared_ptr<IVibratorCallback>&) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

}  // namespace vibrator
}  // namespace hardware
}  // namespace android
}  // namespace aidl
