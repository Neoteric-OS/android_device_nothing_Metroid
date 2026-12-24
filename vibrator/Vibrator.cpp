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
#include <cstdio>
#include <cstring>

namespace aidl {
namespace android {
namespace hardware {
namespace vibrator {

// Sysfs nodes exposed by drivers/misc/haptic_hv (aw8693x) under /sys/class/leds/vibrator_nt/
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

// RichTap 24 kHz RTP miscdevice exposed by drivers/misc/haptic_hv (AAC_RICHTAP_SUPPORT)
static constexpr const char* kRichtapDevPath = "/dev/aw86927_haptic";
static constexpr uint8_t kRichtapIoctlGroup  = 0x52;
static constexpr unsigned int kRichtapRtpMode    = _IO(kRichtapIoctlGroup, 0x09);
static constexpr unsigned int kRichtapStreamMode = _IO(kRichtapIoctlGroup, 0x0A);
static constexpr unsigned int kRichtapStopMode   = _IO(kRichtapIoctlGroup, 0x12);
static constexpr uint8_t kMmapBufDataValid    = 0x55;
static constexpr uint8_t kMmapBufDataFinished = 0xAA;
static constexpr uint8_t kMmapBufDataInvalid  = 0xFF;
static constexpr size_t kRichtapMmapBufSize   = 1000;
static constexpr size_t kRichtapMmapBufSum    = 16;
static constexpr size_t kRichtapOneShotBufBytes = kRichtapMmapBufSize * kRichtapMmapBufSum;
static constexpr size_t kRichtapOneShotMaxSamples = 2048;  // AW8693x SRAM FIFO (base_addr=2048, ~85 ms)
static constexpr size_t kRichtapMmapPageOrder = 2;
static constexpr int32_t kRtpSlotTimeoutMs    = 500;

static_assert(offsetof(RichtapMmapBuf, data) == 24, "RichtapMmapBuf layout mismatch with kernel");

// AW8693x RTP sample rate (configured via AW_PWM_24K in haptic_hv.c)
static constexpr int32_t kRtpSampleRateHz    = 24000;
static constexpr int32_t kRtpSamplesPerMs    = kRtpSampleRateHz / 1000;  // 24 samples/ms
static constexpr int32_t kRtpMaxInlineGapMs  = 20;   // split longer pauses so 9 V boost shuts off & I2C doesn't stall on zeros
static constexpr int32_t kRtpDrainMarginMs   = 2;
static constexpr int32_t kRtpMinUninterruptibleMs = 15;  // let CLICK/TICK/LOW_TICK finish software active-braking tail
static constexpr int32_t kRtpOneShotI2cBytesPerMs = 85;  // conservative AW8693x I2C write rate (~700-800 kHz)
static constexpr int32_t kRtpHardwareFifoMs  = 90;  // 2048-byte AW8693x SRAM FIFO (~85.3 ms @ 24 kHz)
static constexpr int32_t kRtpHardwareDrainSlackMs = 40;  // kernel workqueue + RTP_GO startup slack
static constexpr int32_t kRtpSilentFlushSamples = 48;    // 2 ms @ 24 kHz silent zero flush
static constexpr int32_t kRtpSilentFlushWaitMs  = 3;     // wait for zero flush to hit FF_EMPTY
static constexpr int32_t kSysfsWorkDrainMs   = 6;   // wait for async kernel vibrator_work before RTP
static constexpr int32_t kSysfsTimerDrainMs  = 12;  // upper bound while loop hrtimer is cancelling
static constexpr int32_t kExternalIdleTimeoutMs = 150;   // stop RTP boost if audio stream goes idle
static constexpr int32_t kExternalStallRestartMs = 150;  // restart RTP worker if ring stalls on underrun
static constexpr float kRtpScaleExponent        = 0.72f;
static constexpr float kRtpSilentScaleThreshold = 0.015f;
static constexpr float kRtpQuietAccentRatio     = 0.5f;
// Quiet quick rise/fall accents attached to a tap (e.g. lockscreen shortcut toggle) run on the
// boosted transient gain path, which scales linearly. Give QUICK_FALL a higher lift because its
// peak immediately follows the leading TICK and gets partially masked by it.
static constexpr float kRtpQuietAccentRiseBoost = 1.6f;
static constexpr float kRtpQuietAccentFallBoost = 2.9f;
static constexpr double kLraNominalQ            = 8.0;

// Hardware boost voltage (matches AW_LCC_DEFAULT_BST_9V in haptic_hv.h / aw8693x.c)
static constexpr uint32_t kDefaultVmaxMv = 9000;

// AW8693x PLAYCFG2 gain scale: 0x80 (128) = 1.0x, up to 0xFF (~2.0x rail-clamped by 9 V boost).
// Short single-shot RAM clicks use up to 0xFF for full crisp punch; RTP uses 0x80 for swells/
// sliders/chirps and 0xE0 for standalone transient clicks/ticks; AW_RAM_LOOP_MODE caps at 0x98
// (152) so kernel ram_vbat_comp (gain * 4200 / vbat, clamped at 179) stays strictly linear
// across LOW/MEDIUM/HIGH even on a low battery; boosted RAM THUD caps at 0x80.
static constexpr uint8_t kMinGain          = 0x01;
static constexpr uint8_t kMaxClickGain     = 0xFF;
static constexpr uint8_t kMaxLoopGain      = 0x98;
static constexpr uint8_t kMaxThudGain      = 0x80;
static constexpr uint8_t kDefaultGain      = 0x80;
static constexpr uint8_t kRtpTransientGain = 0xE0;  // 1.75x headroom for crisp CLICK/TICK punch

// EffectStrength -> gain byte for single-shot RAM clicks (linear ~36% / 67% / 100% physical G)
static constexpr uint8_t kClickGainLight  = 0x40;
static constexpr uint8_t kClickGainMedium = 0x78;
static constexpr uint8_t kClickGainStrong = 0xFF;

// EffectStrength -> gain byte for multi-cycle boosted resonant THUD (Wave 4 x 3)
static constexpr uint8_t kThudGainLight  = 0x30;
static constexpr uint8_t kThudGainMedium = 0x58;
static constexpr uint8_t kThudGainStrong = kMaxThudGain;

// Resonant frequency defaults and valid range from haptic_hv.h (units: 0.1 Hz in kernel)
static constexpr float kDefaultResonantFreqHz = 170.0f;  // DEFAULT_F0 = 1700 (tuna-qrd.dtsi)
static constexpr uint32_t kMinValidF0DeciHz   = 1530;    // AW_RT_F0_MIN
static constexpr uint32_t kMaxValidF0DeciHz   = 1870;    // AW_RT_F0_MAX

// RAM waveform indices in vendor/firmware/haptic_ram.bin (24 kHz):
//   1: 249 samples (10.38 ms), ~193 Hz, peak 127 — sharp crisp click
//   2: 351 samples (14.62 ms), ~205 Hz, peak  98 — fuller heavy click
//   3: 160 samples ( 6.67 ms), ~300 Hz, peak 127 — ultra-short crisp texture tick
//   4: 141 samples ( 5.88 ms), ~170 Hz, peak  74 — 1-cycle resonant sine (thud / loop)
static constexpr int kWaveClick      = 1;
static constexpr int kWaveHeavyClick = 2;
static constexpr int kWaveShortTick  = 3;
static constexpr int kWaveLoopSine   = 4;

// Prebaked RAM effect durations in ms (auto_brake disabled in AW_RAM_MODE per Awinic driver)
static constexpr int32_t kTextureTickDurationMs = 10;  // Wave 3 (6.67 ms)
static constexpr int32_t kClickDurationMs       = 15;  // Wave 1 (10.38 ms)
static constexpr int32_t kHeavyClickDurationMs  = 20;  // Wave 2 (14.62 ms)
static constexpr int32_t kRamThudDurationMs     = 25;  // 3 cycles of Wave 4 (17.6 ms)
static constexpr uint8_t kThudRepeatCount       = 2;   // repeat=2 => 3 cycles
static constexpr int32_t kDoubleClickGapMs      = 75;  // 15 + 75 = 90 ms pulse-to-pulse

// Pixel CS40L26-calibrated composition primitive & prebaked RTP durations in ms (24 kHz RTP)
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

// Max duration for short/keyboard one-shot clicks (use single boosted RAM click)
static constexpr int32_t kShortDurationMs = 100;

// Composition limits (large enough for Launcher3 / Circle to Search full compositions)
static constexpr int32_t kComposeSizeMax    = 512;
static constexpr int32_t kComposeDelayMaxMs = 1000;
static constexpr size_t kLowTickCoalesceMin = 8;  // min run length for continuous LOW_TICK swell

namespace {

constexpr double kTwoPi = 6.28318530717958647692;
constexpr double kPi    = 3.14159265358979323846;

struct EffectSpec {
    int waveIndex;
    uint8_t repeatCount;
    int32_t durationMs;
    float gainScale;
    bool isDoubleClick;
    bool isThud;
};

bool getEffectSpec(Effect effect, EffectSpec* out) {
    switch (effect) {
        case Effect::CLICK:
            *out = {kWaveClick, 0, kClickDurationMs, 1.0f, false, false};
            return true;
        case Effect::DOUBLE_CLICK:
            *out = {kWaveClick, 0, kClickDurationMs * 2 + kDoubleClickGapMs, 1.0f, true, false};
            return true;
        case Effect::TICK:
            *out = {kWaveShortTick, 0, kTextureTickDurationMs, 0.90f, false, false};
            return true;
        case Effect::THUD:
            *out = {kWaveLoopSine, kThudRepeatCount, kRamThudDurationMs, 1.0f, false, true};
            return true;
        case Effect::POP:
            *out = {kWaveHeavyClick, 0, kHeavyClickDurationMs, 0.88f, false, false};
            return true;
        case Effect::HEAVY_CLICK:
            *out = {kWaveHeavyClick, 0, kHeavyClickDurationMs, 1.0f, false, false};
            return true;
        case Effect::TEXTURE_TICK:
            *out = {kWaveShortTick, 0, kTextureTickDurationMs, 0.75f, false, false};
            return true;
        default:
            return false;
    }
}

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
    const int rounded = static_cast<int>(std::lround(v));
    return static_cast<int8_t>(std::clamp(rounded, -127, 127));
}

// Convert a compact-support target LRA displacement x(t) (with x=x'=0 at boundaries) into an
// active-braked drive waveform via the inverse 2nd-order LRA model:
//   u(t) = x(t) + x'(t) / (w0 * Q) + x''(t) / w0^2
// Because x(T)=x'(T)=0, this automatically injects the counter-phase braking pulse needed to
// arrest the LRA mass cleanly with near-zero residual ringing even with auto_brake disabled.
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

// Synthesize an active-braked Pixel-style crisp impulse (CLICK / LIGHT_TICK / LOW_TICK / THUD).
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
        const double freq = freqStartHz + (freqEndHz - freqStartHz) * u;
        phase += kTwoPi * freq * dt;
        const double uEnv = (asym > 0.0) ? std::pow(u, 1.0 - asym) : u;
        const double s = std::sin(kPi * uEnv);
        const double env = s * s;  // C1 compact-support Hann displacement envelope
        targetX[i] = env * (useCos ? std::cos(phase) : std::sin(phase));
    }
    return inverseLraDrive(targetX, totalMs, f0Hz, peakAmp);
}

// Synthesize an active-braked Pixel-style chirp (QUICK_RISE / SLOW_RISE / QUICK_FALL).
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
        const double freq = freqStartHz + (freqEndHz - freqStartHz) * u;
        phase += kTwoPi * freq * dt;

        // Mirror the rise curve for falling chirps with a tighter decay (w^1.4) so the release
        // snaps down cleanly above the sluggish sub-resonant zone with zero lingering tail.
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

// Synthesize a Pixel CS40L26-style SPIN (133 ms two-lobe rotational "whirr-whirr" momentum sweep
// matching AOSP MSDL SPIN_TIMINGS: ~44 ms lobe -> ~40 ms valley -> ~44 ms lobe).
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
            const double u = t / kLobeSec;
            const double arch = std::max(0.0, std::sin(kPi * u));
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

std::vector<uint8_t> buildRampGains(const std::vector<float>& profile, float scale,
                                    uint8_t (*toGain)(float)) {
    std::vector<uint8_t> gains;
    gains.reserve(profile.size());
    for (float p : profile) {
        gains.push_back(toGain(p * scale));
    }
    return gains;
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
        // Disable hardware auto_brake for RAM/RTP mode (matches standard Awinic AW_RAM_MODE;
        // RAM & synthesized RTP waveforms are already shaped and auto_brake causes ~12-15 ms
        // STATE_BRAKE stalls in aw8693x_wait_enter_standby() during rapid ticks/sliders).
        setAutoBrakeLocked(false);
        ensureRamReadyLocked();
        rtpReady = ensureRtpReadyLocked();
    }

    mExternalWakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    mExternalListenFd = android_get_control_socket(nothing::haptics::kHapticsSocketName);
    if (mExternalListenFd >= 0) {
        if (listen(mExternalListenFd, 2) < 0) {
            LOG(ERROR) << "Vibrator HAL: listen on " << nothing::haptics::kHapticsSocketName
                       << " failed: " << strerror(errno);
            close(mExternalListenFd);
            mExternalListenFd = -1;
        }
    } else {
        LOG(WARNING) << "Vibrator HAL: control socket " << nothing::haptics::kHapticsSocketName
                     << " unavailable; external audio-haptics disabled";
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

    // Pixel CS40L26-calibrated 24 kHz active-braked primitive templates anchored to calibrated F0:
    // - CLICK (12 ms): razor-crisp active-braked mechanical snap (~209 -> 178 Hz, stops in ~8.5 ms)
    setWave(CompositePrimitive::CLICK,
            synthCrispPulse(kPrimClickDurationMs, 8.5, f0 * 1.20, f0 * 1.02, f0, 127.0, true, 0.0));
    // - LIGHT_TICK (8 ms): light, airy high-pitched micro-tap (~230 -> 200 Hz, ~53% of CLICK G)
    setWave(CompositePrimitive::LIGHT_TICK,
            synthCrispPulse(kPrimLightTickDurationMs, 6.5, f0 * 1.32, f0 * 1.15, f0, 82.0, false,
                            0.0));
    // - LOW_TICK (12 ms): crisp, ultra-tight warm tick (~174 -> 153 Hz, stops in ~6.5 ms)
    setWave(CompositePrimitive::LOW_TICK,
            synthCrispPulse(kPrimLowTickDurationMs, 6.5, f0 * 1.00, f0 * 0.88, f0, 64.0, false,
                            0.0));
    // - THUD (50 ms): deep downward-sweeping sub-resonant hollow knock (~148 -> 87 Hz)
    setWave(CompositePrimitive::THUD,
            synthCrispPulse(kPrimThudDurationMs, 44.0, f0 * 0.85, f0 * 0.50, f0, 125.0, false,
                            0.45));
    // - QUICK_RISE (150 ms) / SLOW_RISE (500 ms) / QUICK_FALL (100 ms): Pixel CS40L26-matched
    //   durations and smooth raised-cosine fade edges so inverseLraDrive avoids onset/braking
    //   spikes and delivers silky, symmetrical ~2.1 G sweeps.
    setWave(CompositePrimitive::QUICK_RISE,
            synthChirp(kPrimQuickRiseDurationMs, 144.0, f0 * 0.62, f0 * 1.04, 0.05, 1.00, 12.0,
                       18.0, f0, 44.0));
    setWave(CompositePrimitive::SLOW_RISE,
            synthChirp(kPrimSlowRiseDurationMs, 490.0, f0 * 0.55, f0 * 1.04, 0.03, 1.00, 25.0,
                       30.0, f0, 42.0));
    setWave(CompositePrimitive::QUICK_FALL,
            synthChirp(kPrimQuickFallDurationMs, 53.0, f0 * 1.17, f0 * 0.83, 1.00, 0.05, 9.5,
                       9.5, f0, 98.0));
    // - SPIN (133 ms): two-lobe rotational momentum sweep matching Pixel MSDL SPIN
    setWave(CompositePrimitive::SPIN, synthSpin(kPrimSpinDurationMs, f0));

    // Prebaked-only RTP waveforms (HEAVY_CLICK / POP): active-braked at 24 kHz so long-presses
    // and UI pops stay crisp without RAM Wave 2 ringing or vibrator_work drain stalls.
    // - HEAVY_CLICK (14 ms): fuller, deeper snap (~195 -> 165 Hz, +24% travel vs CLICK, ~3.6% ring)
    mHeavyClickWave = synthCrispPulse(kRtpHeavyClickDurationMs, 10.0, f0 * 1.12, f0 * 0.95, f0,
                                      88.0, true, 0.0);
    // - POP (12 ms): crisp upward-pitching bubbly pop (~160 -> 223 Hz, stops in ~8.5 ms, ~2.2% ring)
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
        // Retry later if device node doesn't exist yet at early boot; stop retrying on EACCES.
        if (errno != ENOENT) {
            mRtpInitAttempted = true;
            LOG(WARNING) << "Vibrator HAL: open " << kRichtapDevPath
                         << " failed (" << strerror(errno) << "), falling back to RAM mode";
        }
        return false;
    }

    const size_t mapSize = static_cast<size_t>(getpagesize()) << kRichtapMmapPageOrder;
    if (mapSize < sizeof(RichtapMmapBuf) * kRichtapMmapBufSum) {
        LOG(ERROR) << "Vibrator HAL: unexpected RTP mmap size " << mapSize;
        close(fd);
        mRtpInitAttempted = true;
        return false;
    }

    void* ptr = mmap(nullptr, mapSize, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (ptr == MAP_FAILED) {
        LOG(WARNING) << "Vibrator HAL: mmap " << kRichtapDevPath
                     << " failed (" << strerror(errno) << "), falling back to RAM mode";
        close(fd);
        mRtpInitAttempted = true;
        return false;
    }

    mRtpFd = fd;
    mRtpMap = reinterpret_cast<RichtapMmapBuf*>(ptr);
    mRtpMapSize = mapSize;
    mRtpOneShotBuf.assign(kRichtapOneShotBufBytes, 0);
    mRtpSilentFlushBuf.assign(kRichtapOneShotBufBytes, 0);
    const int32_t flushLen = kRtpSilentFlushSamples;
    std::memcpy(mRtpSilentFlushBuf.data(), &flushLen, sizeof(flushLen));
    mRtpInitAttempted = true;
    return true;
}

void Vibrator::waitProtectedRtpPulseLocked() {
    const auto now = std::chrono::steady_clock::now();
    if (now < mRtpProtectedEndTime) {
        const auto maxTarget =
                now + std::chrono::milliseconds(kRtpMinUninterruptibleMs + kRtpDrainMarginMs);
        std::this_thread::sleep_until(std::min(mRtpProtectedEndTime, maxTarget));
    }
    mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
}

void Vibrator::flushRtpFifoSilentLocked() {
    if (mRtpFd < 0 || mRtpSilentFlushBuf.size() != kRichtapOneShotBufBytes) {
        return;
    }
    // After stopping RICHTAP_STREAM_MODE (e.g. cancelled CTS 50x LOW_TICK), aw8693x_stop() uses
    // PLAY_MODE_STOP without draining the SRAM RTP FIFO to FF_EMPTY. Run a silent (gain=0x01)
    // 2 ms zero-filled RICHTAP_RTP_MODE burst and stop cleanly so no stale stream bytes can fire
    // at 0xE0 gain on the next transient click.
    setGainLocked(kMinGain);
    if (ioctl(mRtpFd, kRichtapRtpMode, mRtpSilentFlushBuf.data()) == 0) {
        std::this_thread::sleep_for(std::chrono::milliseconds(kRtpSilentFlushWaitMs));
    }
    if (ioctl(mRtpFd, kRichtapStopMode, 0) < 0) {
        LOG(ERROR) << "Vibrator HAL: post-flush RICHTAP_STOP_MODE failed: " << strerror(errno);
    }
}

void Vibrator::stopRtpLocked(bool force) {
    const auto now = std::chrono::steady_clock::now();
    if (!force && !mStopping && !mRtpStreamActive && !mExternalRtpActive &&
        now < mRtpProtectedEndTime) {
        // Let a short active-braked transient pulse (CLICK/TICK/LOW_TICK, <= 15 ms) finish its
        // software counter-phase braking tail cleanly instead of cutting it mid-swing with
        // aw8693x_stop() (which with auto_brake=0 leaves the LRA free-ringing as a heavy thud).
        mRtpActive = false;
        return;
    }
    const bool wasStream = mRtpStreamActive || mExternalRtpActive;
    const bool mayBePlaying =
            mRtpActive || wasStream || (now < mRtpHardwareEndTime);
    if (mRtpFd >= 0 && (force || mayBePlaying)) {
        if (ioctl(mRtpFd, kRichtapStopMode, 0) < 0) {
            LOG(ERROR) << "Vibrator HAL: RICHTAP_STOP_MODE failed: " << strerror(errno);
        }
        if (wasStream && !mStopping) {
            flushRtpFifoSilentLocked();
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
        if (ev.customWave != nullptr ||
            ev.primitive == CompositePrimitive::CLICK ||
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
            // A quiet quick rise/fall that terminates a tap burst is a directional accent of the
            // tap, not a standalone swell or a mid-gesture transition. Keep the transient headroom
            // for the whole burst so the accent doesn't drag the composition onto the softer
            // unity-gain path and dilute the initial punch.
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
    auto waitUntilBurstEnd = [&](int32_t marginMs) -> bool {
        ::android::base::ScopedLockAssertion waitLock(mMutex);
        return waitUntilCancelledLocked(
                lock, gen, playStart + std::chrono::milliseconds(totalDurationMs + marginMs));
    };

    if (events.empty() || totalDurationMs <= 0) {
        return false;
    }
    if (mRtpFd < 0 || mRtpMap == nullptr) {
        return waitUntilBurstEnd(0);
    }

    // Use 1.75x PLAYCFG2 headroom (0xE0) for transient tap bursts (CLICK/TICK/LOW_TICK, plus any
    // quiet quick rise/fall accents attached to them) so primitive clicks and taps match prebaked
    // RAM CLICK/TICK strength, while keeping sliders, swells, chirps, and spins at unity 1.0x
    // (0x80) for unclipped dynamic range and delicate texture.
    const bool transientTap = isTransientTapBurst(events);
    const uint8_t targetGain = transientTap ? kRtpTransientGain : kDefaultGain;
    const size_t estimatedSamples = static_cast<size_t>(totalDurationMs) * kRtpSamplesPerMs;
    const bool useOneShot = (estimatedSamples > 0) &&
                            (estimatedSamples <= kRichtapOneShotMaxSamples) &&
                            (mRtpOneShotBuf.size() == kRichtapOneShotBufBytes);

    const int32_t hwDrainSlackMs =
            std::max<int32_t>(kRtpHardwareDrainSlackMs, totalDurationMs / 20);

    if (!useOneShot) {
        if (std::chrono::steady_clock::now() < mRtpProtectedEndTime) {
            if (waitUntilCancelledLocked(lock, gen, mRtpProtectedEndTime)) {
                return true;
            }
            mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
        }
        // Always halt any active or still-draining RTP stream via RICHTAP_STOP_MODE before
        // touching PLAYCFG2 gain or entering RICHTAP_STREAM_MODE. Kernel RICHTAP_STREAM_MODE
        // resets the ring to MMAP_BUF_DATA_INVALID (not FINISHED), so calling it while
        // richtap_rtp_work() is running stalls cancel_work_sync() until the AW8693x hardware
        // FIFO drains — and if gain was boosted, leftover waves blast out as a loud thud.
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
        const auto nowAfterStart = std::chrono::steady_clock::now();
        playStart = std::max(burstStart, nowAfterStart);
        mRtpActive = true;
        mRtpStreamActive = true;
        mRtpHardwareEndTime =
                playStart + std::chrono::milliseconds(totalDurationMs + hwDrainSlackMs);
        mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
    }

    enum class SlotWaitResult {
        READY,
        CANCELLED,
        TIMEOUT,
    };

    size_t slotIdx = 0;
    size_t slotPos = 0;
    size_t oneShotLen = 0;
    uint8_t staging[kRichtapMmapBufSize];

    auto waitSlotFree = [&]() -> SlotWaitResult {
        ::android::base::ScopedLockAssertion waitLock(mMutex);
        RichtapMmapBuf* slot = &mRtpMap[slotIdx];
        const auto slotDeadline =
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
            if (std::chrono::steady_clock::now() >= slotDeadline) {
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
            // Unclipped waves (TICK peak=84, LOW_TICK peak=64) scale linearly at 0xE0;
            // CLICK (peak=127) clips above ~0.57 at 0xE0, so piecewise-linear mapping keeps
            // physical G strictly linear across 0.40 / 0.70 / 1.00 (~42% / 74% / 100%).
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
                staging[slotPos + k] = static_cast<uint8_t>(
                        static_cast<int8_t>(std::clamp(val, -127, 127)));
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

    // Stream a ramping back-to-back LOW_TICK run (delayMs == 0, !sameScale, e.g. 50x CTS navbar
    // swell) as a single phase-continuous, active-braked sub-resonant wave with smooth
    // sample-by-sample scale interpolation.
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
            const double t = static_cast<double>(idx) * dt;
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
            return amp * edge * std::sin(kTwoPi * freq * t);
        };

        double xm = 0.0;
        double x0 = xAt(0);
        for (size_t idx = 0; idx < totalSamples; ++idx) {
            const double xp = (idx + 1 < totalSamples) ? xAt(idx + 1) : 0.0;
            const double dx = (xp - xm) / (2.0 * dt);
            const double ddx = (xp - 2.0 * x0 + xm) / (dt * dt);
            const double drv = (x0 + dx * invW0Q + ddx * invW0Sq) * scaleFactor;
            staging[slotPos++] = static_cast<uint8_t>(clampPcmSample(drv));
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
    for (size_t i = 0; i < events.size();) {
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
                if (status != SlotWaitResult::READY) {
                    break;
                }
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
                // Ramping LOW_TICK runs (e.g. Circle to Search 50x navbar swell):
                // stream as a smooth phase-continuous sub-resonant wave with zero chopping.
                status = pushContinuousLowTickRun(i, runLen);
                if (status != SlotWaitResult::READY) {
                    break;
                }
                i = j;
                continue;
            }
            if (runLen >= 2 && sameScale) {
                // Uniform-scale LOW_TICK runs (brightness/volume slider 5x, CTS circle drawing
                // 249x): render as discrete, crisp active-braked micro-ticks separated by clean
                // silence so they feel tactile and crisp rather than a motor hum or chainsaw.
                const auto* tickWave = getPrimitiveWave(CompositePrimitive::LIGHT_TICK);
                if (tickWave != nullptr) {
                    const size_t tickSamples = tickWave->size();
                    const size_t totalRunSamples =
                            runLen * static_cast<size_t>(kPrimLowTickDurationMs) * kRtpSamplesPerMs;
                    const size_t strideSamples =
                            (runLen < kLowTickCoalesceMin)
                                    ? totalRunSamples
                                    : static_cast<size_t>(4 * kPrimLowTickDurationMs) *
                                              kRtpSamplesPerMs;  // 48 ms (~21 crisp ticks/s)

                    size_t emitted = 0;
                    // Avoid double-tapping when immediately preceded by an onset TICK/CLICK
                    // (e.g. CTS drawing starts with TICK(0.28), LOW_TICK(0.14) x 249).
                    if (i > 0 && ev.delayMs == 0 && totalRunSamples > strideSamples) {
                        const size_t leadGap = std::min(
                                totalRunSamples,
                                static_cast<size_t>(3 * kPrimLowTickDurationMs) * kRtpSamplesPerMs);
                        status = pushZeros(leadGap);
                        if (status != SlotWaitResult::READY) {
                            break;
                        }
                        emitted += leadGap;
                    }

                    const float microTickScale = std::min(1.0f, ev.scale * 1.35f);
                    while (emitted + tickSamples <= totalRunSamples) {
                        status = pushScaledWave(*tickWave, microTickScale, false);
                        if (status != SlotWaitResult::READY) {
                            break;
                        }
                        emitted += tickSamples;

                        const size_t remaining = totalRunSamples - emitted;
                        const size_t stepPad =
                                (strideSamples > tickSamples) ? (strideSamples - tickSamples) : 0;
                        const bool isLastTick = (remaining < stepPad + tickSamples);
                        if (isLastTick) {
                            // If nothing follows in this burst, stop after a 2 ms drain pad so
                            // boost shuts off early while waitUntilBurstEnd preserves timing.
                            const size_t tailPad =
                                    (j < events.size())
                                            ? remaining
                                            : std::min(remaining,
                                                       static_cast<size_t>(2 * kRtpSamplesPerMs));
                            if (tailPad > 0) {
                                status = pushZeros(tailPad);
                            }
                            emitted = totalRunSamples;
                            break;
                        }
                        status = pushZeros(stepPad);
                        if (status != SlotWaitResult::READY) {
                            break;
                        }
                        emitted += stepPad;
                    }
                    if (status != SlotWaitResult::READY) {
                        break;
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
                if (status != SlotWaitResult::READY) {
                    break;
                }
            }
            ++i;
            continue;
        }
        float eventScale = ev.scale;
        if (transientTap &&
            (ev.primitive == CompositePrimitive::QUICK_RISE ||
             ev.primitive == CompositePrimitive::QUICK_FALL)) {
            const float accentBoost = (ev.primitive == CompositePrimitive::QUICK_RISE)
                                              ? kRtpQuietAccentRiseBoost
                                              : kRtpQuietAccentFallBoost;
            eventScale = std::min(1.0f, eventScale * accentBoost);
        }
        status = pushScaledWave(*wave, eventScale, ev.primitive == CompositePrimitive::CLICK);
        if (status != SlotWaitResult::READY) {
            break;
        }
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
        // Stop any streaming richtap_rtp_work (not cancelled by RICHTAP_RTP_MODE) or any
        // still-draining hardware playback if gain is changing, before updating PLAYCFG2.
        const bool gainChanging = (mLastGain != targetGain);
        const bool hwDraining =
                mRtpActive || (std::chrono::steady_clock::now() < mRtpHardwareEndTime);
        if (mRtpStreamActive || mExternalRtpActive || (gainChanging && hwDraining)) {
            stopRtpLocked(/*force=*/true);
        }
        drainSysfsWorkLocked();
        setAutoBrakeLocked(false);
        setGainLocked(targetGain);
        mLoopActive = false;
        mRamActive = false;

        // Play short bursts (<= 2048 bytes / ~85 ms) via synchronous RICHTAP_RTP_MODE: avoids
        // richtap_rtp_work() async polling/cancel races (where richtap_rtp_work can emit a brief
        // unbraked pulse after RICHTAP_STOP_MODE) and eliminates double play_stop() on rapid taps.
        const int32_t payloadLen = static_cast<int32_t>(oneShotLen);
        std::memcpy(mRtpOneShotBuf.data(), &payloadLen, sizeof(payloadLen));
        if (ioctl(mRtpFd, kRichtapRtpMode, mRtpOneShotBuf.data()) < 0) {
            LOG(ERROR) << "Vibrator HAL: RICHTAP_RTP_MODE failed: " << strerror(errno);
            stopRtpLocked(/*force=*/true);
            return waitUntilBurstEnd(0);
        }
        const auto nowAfterStart = std::chrono::steady_clock::now();
        // Hardware starts draining byte 0 inside richtap_rtp_start() while set_rtp_data() is still
        // transferring the payload over I2C; subtract a conservative overlapped I2C time so we don't
        // double-count the I2C transfer on top of totalDurationMs.
        const int32_t overlappedI2cMs = std::min<int32_t>(
                totalDurationMs / 2,
                static_cast<int32_t>(oneShotLen / kRtpOneShotI2cBytesPerMs));
        playStart = std::max(burstStart,
                             nowAfterStart - std::chrono::milliseconds(overlappedI2cMs));
        mRtpActive = true;
        mRtpStreamActive = false;
        mRtpHardwareEndTime =
                playStart + std::chrono::milliseconds(totalDurationMs + hwDrainSlackMs);
        if (transientTap && totalDurationMs <= kRtpMinUninterruptibleMs) {
            // Anchor protection to nowAfterStart (not the overlappedI2cMs-shifted playStart) so
            // fast I2C transfers never shave safety margin off the active-braking tail.
            mRtpProtectedEndTime =
                    nowAfterStart + std::chrono::milliseconds(totalDurationMs + kRtpDrainMarginMs);
        } else {
            mRtpProtectedEndTime = std::chrono::steady_clock::time_point{};
        }
    } else if (status == SlotWaitResult::READY) {
        // Signal end-of-stream to richtap_rtp_work().
        status = waitSlotFree();
        if (status == SlotWaitResult::READY) {
            RichtapMmapBuf* endSlot = &mRtpMap[slotIdx];
            endSlot->length = 0;
            __atomic_store_n(&endSlot->status, kMmapBufDataFinished, __ATOMIC_RELEASE);
            const auto minTailEnd = std::chrono::steady_clock::now() +
                                    std::chrono::milliseconds(
                                            std::min<int32_t>(totalDurationMs, kRtpHardwareFifoMs) +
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

    // Wait for hardware FIFO to finish draining.
    const bool cancelled = waitUntilBurstEnd(kRtpDrainMarginMs);
    if (!cancelled && !mStopping && mGeneration == gen) {
        mRtpActive = false;
    }
    return cancelled;
}

bool Vibrator::nodeExists(const std::string& node) const {
    const std::string path = std::string(kVibratorSysfsRoot) + node;
    return access(path.c_str(), F_OK) == 0;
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
    // Reading lk_f0 returns boot/UEFI-calibrated F0 in 0.1 Hz without vibrating the actuator.
    const std::string raw = readNode(kNodeLkF0);
    if (!raw.empty()) {
        uint32_t f0DeciHz = 0;
        if (::android::base::ParseUint(raw, &f0DeciHz) &&
            f0DeciHz >= kMinValidF0DeciHz && f0DeciHz <= kMaxValidF0DeciHz) {
            return static_cast<float>(f0DeciHz) / 10.0f;
        }
    }
    return kDefaultResonantFreqHz;
}

void Vibrator::ensureRamReadyLocked() {
    if (mRamReady) {
        return;
    }

    // Kernel ram_work loads haptic_ram.bin asynchronously (AW_RAM_WORK_DELAY_INTERVAL = 8s).
    // ram_num_show returns "ram_num = N" (0 until ram_init is true).
    const std::string raw = readNode(kNodeRamNum);
    if (raw.empty()) {
        return;
    }

    std::string numStr = raw;
    const auto eqPos = raw.find('=');
    if (eqPos != std::string::npos) {
        numStr = ::android::base::Trim(raw.substr(eqPos + 1));
    }

    int parsed = 0;
    if (::android::base::ParseInt(numStr, &parsed) && parsed > 0) {
        mRamNum = parsed;
        mRamReady = true;
        // Prime kernel's static index_init in activate_store() once after ram_init becomes true,
        // preventing the first activate=1 from silently overwriting aw_haptic->index to 1.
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

    // brightness=1 / activate=1 / activate=0 / loop hrtimer expiry all enqueue kernel
    // vibrator_work asynchronously on aw_haptic->work_queue. Wait briefly so the kworker
    // enters aw_haptic->lock (and cancels any loop hrtimer) before we issue an RTP ioctl;
    // clearing mLastGain forces the next setGainLocked() to acquire aw_haptic->lock in
    // gain_store(), serializing RTP start strictly after vibrator_work_routine() finishes.
    const auto now = std::chrono::steady_clock::now();
    const auto minDeadline = mLastSysfsWorkTime + std::chrono::milliseconds(kSysfsWorkDrainMs);
    const auto maxDeadline = mLastSysfsWorkTime + std::chrono::milliseconds(kSysfsTimerDrainMs);

    auto cur = now;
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

void Vibrator::playRamLocked(int waveIndex, uint8_t repeatCount, uint8_t gain) {
    const int idx = std::clamp(waveIndex, 1, std::max(1, mRamNum));
    const uint8_t rep = std::min<uint8_t>(repeatCount, 0x0E);

    waitProtectedRtpPulseLocked();
    stopRtpLocked();
    setAutoBrakeLocked(false);

    // Use index + loop to keep kernel aw_haptic->index in sync with WAVCFG1,
    // and ensure WAVCFG2 (seq slot 1) is cleared so playback stops after slot 0.
    writeNode(kNodeIndex, std::to_string(idx));
    if (!mSeq1Cleared && writeNode(kNodeSeq, "1 0")) {
        mSeq1Cleared = true;
    }

    char buf[16];
    std::snprintf(buf, sizeof(buf), "0 %x", static_cast<unsigned>(rep));
    writeNode(kNodeLoop, buf);

    setGainLocked(gain);
    // brightness_set() runs AW_RAM_MODE (9 V boost, single-shot sequencer).
    writeNode(kNodeBrightness, "1");
    mRamActive = true;
    mLoopActive = false;
    mSysfsWorkPending = true;
    mLoopTimerActive = false;
    mLastSysfsWorkTime = std::chrono::steady_clock::now();
}

void Vibrator::playLoopLocked(int32_t durationMs, uint8_t gain) {
    const int idx = std::min(kWaveLoopSine, std::max(1, mRamNum));

    waitProtectedRtpPulseLocked();
    stopRtpLocked();
    writeNode(kNodeDuration, std::to_string(durationMs));
    writeNode(kNodeIndex, std::to_string(idx));
    if (!mSeq1Cleared && writeNode(kNodeSeq, "1 0")) {
        mSeq1Cleared = true;
    }
    setGainLocked(gain);
    // activate_store() runs aw_haptic->info.mode (AW_RAM_LOOP_MODE = 5: bypass mode + hrtimer),
    // which clears PLAYCFG3.BRK_EN and runs ram_vbat_comp() (modifying PLAYCFG2 in hardware).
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
    // Wave 1 is unclipped up to 0x80 (~71% of 0xFF physical G) and rail-clips above 0x80;
    // piecewise-linear mapping yields linear physical G (~41% / 71% / 100% at 0.4 / 0.7 / 1.0).
    const float gainF = (clamped <= 0.70f)
                                ? ((clamped / 0.70f) * static_cast<float>(kDefaultGain))
                                : (static_cast<float>(kDefaultGain) +
                                   ((clamped - 0.70f) / 0.30f) *
                                           static_cast<float>(kMaxClickGain - kDefaultGain));
    return static_cast<uint8_t>(std::clamp<int>(
            static_cast<int>(std::lround(gainF)), kMinGain, kMaxClickGain));
}

uint8_t Vibrator::scaleToLoopGain(float scale) {
    const float clamped = std::clamp(scale, 0.0f, 1.0f);
    // Wave 4 (peak 74/127) stays unclipped up to kMaxLoopGain (0x98) and below kernel
    // ram_vbat_comp's 179 cap, so linear scaling gives exact physical linearity across all levels.
    return static_cast<uint8_t>(std::clamp<int>(
            static_cast<int>(std::lround(clamped * kMaxLoopGain)), kMinGain, kMaxLoopGain));
}

uint8_t Vibrator::strengthToClickGain(EffectStrength strength) {
    switch (strength) {
        case EffectStrength::LIGHT:
            return kClickGainLight;
        case EffectStrength::STRONG:
            return kClickGainStrong;
        case EffectStrength::MEDIUM:
        default:
            return kClickGainMedium;
    }
}

uint8_t Vibrator::strengthToThudGain(EffectStrength strength) {
    switch (strength) {
        case EffectStrength::LIGHT:
            return kThudGainLight;
        case EffectStrength::STRONG:
            return kThudGainStrong;
        case EffectStrength::MEDIUM:
        default:
            return kThudGainMedium;
    }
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
    if (!callback) {
        return;
    }
    LOG(VERBOSE) << "Vibrator HAL: notifying callback onComplete";
    if (!callback->onComplete().isOk()) {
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

            for (size_t stepIdx = 0; stepIdx < job.steps.size(); ++stepIdx) {
                const auto& step = job.steps[stepIdx];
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

                switch (step.type) {
                    case StepType::WAIT: {
                        if (step.durationMs > 0) {
                            deadline += std::chrono::milliseconds(step.durationMs);
                            cancelled = waitUntilCancelledLocked(lock, job.generation, deadline);
                        }
                        break;
                    }
                    case StepType::RAM: {
                        playRamLocked(step.waveIndex, step.repeatCount, step.gain);
                        deadline += std::chrono::milliseconds(step.durationMs);
                        cancelled = waitUntilCancelledLocked(lock, job.generation, deadline);
                        break;
                    }
                    case StepType::LOOP_RAMP: {
                        const auto stepStart = deadline;
                        const size_t n = step.rampGains.size();
                        if (n == 0 || step.durationMs <= 0) {
                            break;
                        }
                        uint8_t lastGain = step.rampGains[0];
                        playLoopLocked(step.durationMs, lastGain);
                        for (size_t i = 0; i < n; ++i) {
                            if (i > 0 && step.rampGains[i] != lastGain) {
                                lastGain = step.rampGains[i];
                                setGainLocked(lastGain);
                            }
                            const int32_t offsetMs =
                                    (i + 1 == n)
                                            ? step.durationMs
                                            : static_cast<int32_t>(
                                                      (static_cast<int64_t>(step.durationMs) *
                                                       static_cast<int64_t>(i + 1)) /
                                                      static_cast<int64_t>(n));
                            const auto segDeadline =
                                    stepStart + std::chrono::milliseconds(offsetMs);
                            if (waitUntilCancelledLocked(lock, job.generation, segDeadline)) {
                                cancelled = true;
                                break;
                            }
                        }
                        deadline = stepStart + std::chrono::milliseconds(step.durationMs);
                        if (!cancelled && stepIdx + 1 < job.steps.size()) {
                            const auto& next = job.steps[stepIdx + 1];
                            if (next.delayMs > 0 || next.type == StepType::WAIT) {
                                stopHardwareLocked();
                                mLoopActive = false;
                            }
                        }
                        break;
                    }
                    case StepType::RTP_BURST: {
                        const auto burstStart = deadline;
                        cancelled = streamRtpBurstLocked(lock, job.generation, step.rtpEvents,
                                                         step.durationMs, burstStart);
                        deadline = burstStart + std::chrono::milliseconds(step.durationMs);
                        break;
                    }
                }

                if (cancelled) {
                    break;
                }
            }

            if (!cancelled && !mStopping && mGeneration == job.generation) {
                if (mLoopActive) {
                    // Kernel vibrator_timer_func() queues vibrator_work(state=0) at loop expiry.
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
        LOG(INFO) << "Vibrator HAL: started external audio-haptics RTP stream";
        return true;
    };

    if (!mExternalRtpActive) {
        if (!startExternalStream()) {
            return;
        }
    }

    RichtapMmapBuf* slot = &mRtpMap[mExternalSlotIdx];
    if (__atomic_load_n(&slot->status, __ATOMIC_ACQUIRE) != kMmapBufDataInvalid) {
        if (now - mLastExternalSlotConsumedTime >
            std::chrono::milliseconds(kExternalStallRestartMs)) {
            // Kernel richtap_rtp_work() likely exited after a FIFO underrun; restart cleanly.
            if (!startExternalStream()) {
                return;
            }
            slot = &mRtpMap[mExternalSlotIdx];
        } else {
            // Ring temporarily full; drop this frame to stay synchronized with live audio.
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

        const int timeoutMs = externalRtpActive ? kExternalIdleTimeoutMs : -1;
        const int rc = poll(fds, nfds, timeoutMs);
        if (rc < 0) {
            if (errno == EINTR) {
                continue;
            }
            LOG(ERROR) << "Vibrator HAL: external audio poll failed: " << strerror(errno);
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
                const ssize_t n = recv(clientFd, rxBuf + rxLen, sizeof(rxBuf) - rxLen, MSG_DONTWAIT);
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
                        LOG(WARNING) << "Vibrator HAL: invalid external haptics packet (magic=0x"
                                     << std::hex << static_cast<unsigned>(hdr.magic) << std::dec
                                     << ", len=" << hdr.length << ")";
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
    LOG(VERBOSE) << "Vibrator HAL: off()";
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
            // Short active-braked pulse (<= 15 ms) will finish its own braking tail and enter
            // standby naturally within a few ms; keep mRtpProtectedEndTime intact so any immediate
            // follow-up effect waits for standby instead of chopping it mid-swing.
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
    LOG(VERBOSE) << "Vibrator HAL: on(" << timeoutMs << " ms)";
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
            playRamLocked(kWaveClick, 0, scaleToClickGain(mCurrentAmplitude));
        } else {
            playLoopLocked(timeoutMs, scaleToLoopGain(mCurrentAmplitude));
        }

        JobStep step;
        step.type = StepType::WAIT;
        step.durationMs = timeoutMs;

        Job job;
        job.generation = mGeneration;
        job.startTime = std::chrono::steady_clock::now();
        job.steps = {step};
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
    LOG(VERBOSE) << "Vibrator HAL: perform(" << static_cast<int>(effect) << ")";

    EffectSpec spec;
    if (!getEffectSpec(effect, &spec)) {
        return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
    }
    if (strength != EffectStrength::LIGHT && strength != EffectStrength::MEDIUM &&
        strength != EffectStrength::STRONG) {
        return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
    }

    int32_t resultDurationMs = spec.durationMs;
    std::shared_ptr<IVibratorCallback> prevCallback;
    {
        std::lock_guard lock(mMutex);
        ++mGeneration;
        prevCallback = std::move(mActiveCallback);
        mActiveCallback = callback;
        mIsOnMode = false;

        // Route all prebaked effects through our 24 kHz active-braked RTP engine so they get 3x
        // less ringing than overdriven RAM waves, stay consistent with composition primitives, and
        // avoid async vibrator_work drain stalls; fall back to RAM only if RTP is unavailable.
        const bool useRtp = ensureRtpReadyLocked();
        bool rtpHandled = false;
        std::vector<JobStep> steps;

        if (useRtp) {
            const float rtpScale = strengthToRtpScale(strength);
            auto pushSingleBurst = [&](int32_t delayMs, int32_t durationMs,
                                       CompositePrimitive prim, float scale,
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
                    pushSingleBurst(0, kPrimClickDurationMs, CompositePrimitive::CLICK, rtpScale);
                    rtpHandled = true;
                    break;
                case Effect::DOUBLE_CLICK:
                    resultDurationMs = kPrimClickDurationMs * 2 + kDoubleClickGapMs;
                    pushSingleBurst(0, kPrimClickDurationMs, CompositePrimitive::CLICK, rtpScale);
                    pushSingleBurst(kDoubleClickGapMs, kPrimClickDurationMs,
                                    CompositePrimitive::CLICK, rtpScale);
                    rtpHandled = true;
                    break;
                case Effect::TICK:
                    resultDurationMs = kPrimLightTickDurationMs;
                    pushSingleBurst(0, kPrimLightTickDurationMs, CompositePrimitive::LIGHT_TICK,
                                    rtpScale);
                    rtpHandled = true;
                    break;
                case Effect::TEXTURE_TICK:
                    resultDurationMs = kPrimLightTickDurationMs;
                    pushSingleBurst(0, kPrimLightTickDurationMs, CompositePrimitive::LIGHT_TICK,
                                    rtpScale * 0.85f);
                    rtpHandled = true;
                    break;
                case Effect::THUD:
                    resultDurationMs = kPrimThudDurationMs;
                    pushSingleBurst(0, kPrimThudDurationMs, CompositePrimitive::THUD, rtpScale);
                    rtpHandled = true;
                    break;
                case Effect::HEAVY_CLICK:
                    resultDurationMs = kRtpHeavyClickDurationMs;
                    pushSingleBurst(0, kRtpHeavyClickDurationMs, CompositePrimitive::NOOP,
                                    rtpScale, &mHeavyClickWave);
                    rtpHandled = true;
                    break;
                case Effect::POP:
                    resultDurationMs = kRtpPopDurationMs;
                    pushSingleBurst(0, kRtpPopDurationMs, CompositePrimitive::NOOP,
                                    rtpScale, &mPopWave);
                    rtpHandled = true;
                    break;
                default:
                    break;
            }

            if (rtpHandled) {
                if (mRtpStreamActive || mExternalRtpActive) {
                    stopRtpLocked(/*force=*/true);
                }
                if (mRamActive || mLoopActive) {
                    stopHardwareLocked();
                    mRamActive = false;
                    mLoopActive = false;
                }
            }
        }

        if (!rtpHandled) {
            ensureRamReadyLocked();
            const uint8_t maxGain = spec.isThud ? kMaxThudGain : kMaxClickGain;
            const uint8_t baseGain =
                    spec.isThud ? strengthToThudGain(strength) : strengthToClickGain(strength);
            const uint8_t gain = static_cast<uint8_t>(std::clamp<int>(
                    static_cast<int>(std::lround(baseGain * spec.gainScale)), kMinGain, maxGain));

            // Fire the first RAM pulse synchronously so hardware starts before perform() returns.
            playRamLocked(spec.waveIndex, spec.repeatCount, gain);

            if (spec.isDoubleClick) {
                JobStep firstWait;
                firstWait.type = StepType::WAIT;
                firstWait.durationMs = kClickDurationMs;
                steps.push_back(firstWait);

                JobStep secondClick;
                secondClick.type = StepType::RAM;
                secondClick.delayMs = kDoubleClickGapMs;
                secondClick.durationMs = kClickDurationMs;
                secondClick.waveIndex = spec.waveIndex;
                secondClick.repeatCount = spec.repeatCount;
                secondClick.gain = gain;
                steps.push_back(secondClick);
            } else {
                JobStep waitStep;
                waitStep.type = StepType::WAIT;
                waitStep.durationMs = spec.durationMs;
                steps.push_back(waitStep);
            }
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

ndk::ScopedAStatus Vibrator::performVendorEffect(
        const VendorEffect& /*effect*/,
        const std::shared_ptr<IVibratorCallback>& /*callback*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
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
    // Pack consecutive primitives into gapless 24 kHz RTP bursts (Pixel OWT style),
    // splitting only on long silences (> kRtpMaxInlineGapMs) to keep 9 V boost off.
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

        const bool isSilent = (e.primitive == CompositePrimitive::NOOP ||
                               e.scale <= kRtpSilentScaleThreshold);
        if (isSilent) {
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

std::vector<Vibrator::JobStep> Vibrator::buildFallbackComposeSteps(
        const std::vector<CompositeEffect>& composite) {
    // RAM/Loop fallback if /dev/aw86927_haptic is unavailable.
    std::vector<JobStep> steps;
    steps.reserve(composite.size());
    for (size_t i = 0; i < composite.size();) {
        const auto& e = composite[i];
        if (e.primitive == CompositePrimitive::LOW_TICK && e.scale > 0.0f) {
            size_t j = i + 1;
            bool sameScale = true;
            while (j < composite.size() && composite[j].primitive == CompositePrimitive::LOW_TICK &&
                   composite[j].delayMs == 0 && composite[j].scale > 0.0f) {
                if (std::fabs(composite[j].scale - e.scale) > 1e-4f) {
                    sameScale = false;
                }
                ++j;
            }
            const size_t runLen = j - i;
            if (runLen >= kLowTickCoalesceMin) {
                JobStep step;
                step.type = StepType::LOOP_RAMP;
                step.delayMs = e.delayMs;
                step.durationMs = static_cast<int32_t>(runLen) * kPrimLowTickDurationMs;
                step.rampGains.reserve(runLen);
                for (size_t k = i; k < j; ++k) {
                    step.rampGains.push_back(scaleToLoopGain(composite[k].scale));
                }
                steps.push_back(std::move(step));
                i = j;
                continue;
            }
            if (runLen >= 2 && sameScale) {
                JobStep step;
                step.type = StepType::RAM;
                step.delayMs = e.delayMs;
                step.durationMs = static_cast<int32_t>(runLen) * kPrimLowTickDurationMs;
                step.waveIndex = kWaveShortTick;
                step.repeatCount = 0;
                step.gain = scaleToClickGain(e.scale);
                steps.push_back(std::move(step));
                i = j;
                continue;
            }
        }

        int32_t durMs = 0;
        getPrimitiveDurationInternal(e.primitive, &durMs);

        JobStep step;
        step.delayMs = e.delayMs;
        step.durationMs = durMs;

        if (e.primitive == CompositePrimitive::NOOP || e.scale == 0.0f) {
            step.type = StepType::WAIT;
            steps.push_back(std::move(step));
            ++i;
            continue;
        }

        switch (e.primitive) {
            case CompositePrimitive::CLICK:
                step.type = StepType::RAM;
                step.waveIndex = kWaveClick;
                step.repeatCount = 0;
                step.gain = scaleToClickGain(e.scale);
                break;
            case CompositePrimitive::THUD:
                step.type = StepType::RAM;
                step.waveIndex = kWaveLoopSine;
                step.repeatCount = kThudRepeatCount;
                step.gain = static_cast<uint8_t>(std::clamp<int>(
                        static_cast<int>(std::lround(e.scale * kMaxThudGain)), kMinGain,
                        kMaxThudGain));
                break;
            case CompositePrimitive::LIGHT_TICK:
                step.type = StepType::RAM;
                step.waveIndex = kWaveShortTick;
                step.repeatCount = 0;
                step.gain = scaleToClickGain(e.scale * 0.85f);
                break;
            case CompositePrimitive::LOW_TICK:
                step.type = StepType::RAM;
                step.waveIndex = kWaveShortTick;
                step.repeatCount = 0;
                step.gain = scaleToClickGain(e.scale);
                break;
            case CompositePrimitive::QUICK_RISE:
                step.type = StepType::LOOP_RAMP;
                step.rampGains =
                        buildRampGains({0.25f, 0.50f, 0.75f, 1.00f}, e.scale, scaleToLoopGain);
                break;
            case CompositePrimitive::SLOW_RISE:
                step.type = StepType::LOOP_RAMP;
                step.rampGains = buildRampGains({0.15f, 0.30f, 0.48f, 0.66f, 0.84f, 1.00f},
                                                e.scale, scaleToLoopGain);
                break;
            case CompositePrimitive::QUICK_FALL:
                step.type = StepType::LOOP_RAMP;
                step.rampGains =
                        buildRampGains({1.00f, 0.72f, 0.44f, 0.18f}, e.scale, scaleToLoopGain);
                break;
            case CompositePrimitive::SPIN:
                step.type = StepType::LOOP_RAMP;
                step.rampGains = buildRampGains({0.20f, 0.55f, 1.00f, 0.55f, 0.20f}, e.scale,
                                                scaleToLoopGain);
                break;
            default:
                step.type = StepType::WAIT;
                break;
        }
        steps.push_back(std::move(step));
        ++i;
    }
    return steps;
}

ndk::ScopedAStatus Vibrator::compose(const std::vector<CompositeEffect>& composite,
                                     const std::shared_ptr<IVibratorCallback>& callback) {
    if (composite.size() > static_cast<size_t>(kComposeSizeMax)) {
        return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
    }

    for (const auto& e : composite) {
        if (e.delayMs < 0 || e.delayMs > kComposeDelayMaxMs) {
            return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
        }
        if (!(e.scale >= 0.0f && e.scale <= 1.0f)) {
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
        const bool useRtp = ensureRtpReadyLocked();
        if (!useRtp) {
            ensureRamReadyLocked();
        }
        std::vector<JobStep> steps =
                useRtp ? buildRtpComposeSteps(composite) : buildFallbackComposeSteps(composite);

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

ndk::ScopedAStatus Vibrator::getSupportedAlwaysOnEffects(std::vector<Effect>* /*_aidl_return*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::alwaysOnEnable(int32_t /*id*/, Effect /*effect*/,
                                            EffectStrength /*strength*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::alwaysOnDisable(int32_t /*id*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getResonantFrequency(float* resonantFreqHz) {
    *resonantFreqHz = mResonantFreqHz;
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getQFactor(float* qFactor) {
    *qFactor = static_cast<float>(kLraNominalQ);
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Vibrator::getFrequencyResolution(float* /*freqResolutionHz*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getFrequencyMinimum(float* /*freqMinimumHz*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getBandwidthAmplitudeMap(std::vector<float>* /*_aidl_return*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getPwlePrimitiveDurationMax(int32_t* /*durationMs*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getPwleCompositionSizeMax(int32_t* /*maxSize*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getSupportedBraking(std::vector<Braking>* /*supported*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::composePwle(const std::vector<PrimitivePwle>& /*composite*/,
                                         const std::shared_ptr<IVibratorCallback>& /*callback*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getFrequencyToOutputAccelerationMap(
        std::vector<FrequencyAccelerationMapEntry>* /*_aidl_return*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getPwleV2PrimitiveDurationMaxMillis(int32_t* /*maxDurationMs*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getPwleV2PrimitiveDurationMinMillis(int32_t* /*minDurationMs*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::getPwleV2CompositionSizeMax(int32_t* /*maxSize*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

ndk::ScopedAStatus Vibrator::composePwleV2(const CompositePwleV2& /*composite*/,
                                           const std::shared_ptr<IVibratorCallback>& /*callback*/) {
    return ndk::ScopedAStatus(AStatus_fromExceptionCode(EX_UNSUPPORTED_OPERATION));
}

}  // namespace vibrator
}  // namespace hardware
}  // namespace android
}  // namespace aidl
