/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "PalHapticsShim"

#include <PalApi.h>
#include <HapticsSocketProtocol.h>
#include <log/log.h>

#include <dlfcn.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <unordered_set>

namespace {

using nothing::haptics::HapticsPacketHeader;
using nothing::haptics::HapticsPacketType;
using nothing::haptics::kHapticsMaxPayloadBytes;
using nothing::haptics::kHapticsPacketMagic;
using nothing::haptics::kHapticsSocketPath;

constexpr uint32_t kTargetSampleRateHz = 24000;
constexpr int kSilenceThreshold = 1;
constexpr size_t kSilenceHoldSamples24k = (kTargetSampleRateHz / 1000) * 120;  // 120 ms (>85 ms FIFO)
constexpr int kReconnectCooldownMs = 500;

struct HapticsStream {
    uint32_t sampleRate = 48000;
    uint32_t channels = 1;
    uint32_t bitWidth = 16;
    int sockFd = -1;
    bool streaming = false;
    bool hasConnectAttempt = false;
    size_t silentSamples24k = 0;
    uint32_t rateAccum = 0;
    std::chrono::steady_clock::time_point lastConnectAttempt{};
};

std::mutex gStreamsMutex;
std::unordered_set<const void*> gHapticsStreams;

void* getRealPalLib() {
    static void* const handle = []() -> void* {
        void* h = dlopen("libar-pal.so", RTLD_NOLOAD | RTLD_LAZY);
        if (h == nullptr) {
            h = dlopen("libar-pal.so", RTLD_LAZY);
        }
        if (h == nullptr) {
            ALOGE("Failed to open libar-pal.so: %s", dlerror());
        }
        return h;
    }();
    return handle;
}

template <typename Fn>
Fn resolveRealPal(const char* name) {
    void* lib = getRealPalLib();
    if (lib == nullptr) {
        return nullptr;
    }
    return reinterpret_cast<Fn>(dlsym(lib, name));
}

bool isHapticsHandle(const pal_stream_handle_t* handle) {
    if (handle == nullptr) {
        return false;
    }
    std::lock_guard<std::mutex> lock(gStreamsMutex);
    return gHapticsStreams.find(handle) != gHapticsStreams.end();
}

void closeStreamSocket(HapticsStream* stream) {
    if (stream->sockFd >= 0) {
        close(stream->sockFd);
        stream->sockFd = -1;
    }
    stream->streaming = false;
    stream->silentSamples24k = 0;
}

bool ensureStreamSocket(HapticsStream* stream) {
    if (stream->sockFd >= 0) {
        return true;
    }
    const auto now = std::chrono::steady_clock::now();
    if (stream->hasConnectAttempt &&
        now - stream->lastConnectAttempt < std::chrono::milliseconds(kReconnectCooldownMs)) {
        return false;
    }
    stream->hasConnectAttempt = true;
    stream->lastConnectAttempt = now;

    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (fd < 0) {
        ALOGW("socket() failed: %s", strerror(errno));
        return false;
    }

    const int sndBuf = 32768;
    (void)setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sndBuf, sizeof(sndBuf));

    struct sockaddr_un addr {};
    addr.sun_family = AF_UNIX;
    std::strncpy(addr.sun_path, kHapticsSocketPath, sizeof(addr.sun_path) - 1);

    if (connect(fd, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) < 0) {
        if (errno != EINPROGRESS) {
            ALOGW("connect(%s) failed: %s", kHapticsSocketPath, strerror(errno));
            close(fd);
            return false;
        }
    }
    stream->sockFd = fd;
    ALOGI("Connected to %s", kHapticsSocketPath);
    return true;
}

void sendPacket(HapticsStream* stream, HapticsPacketType type, const uint8_t* payload,
                size_t payloadLen) {
    if (payloadLen > kHapticsMaxPayloadBytes) {
        return;
    }
    if (!ensureStreamSocket(stream)) {
        return;
    }

    uint8_t frame[sizeof(HapticsPacketHeader) + kHapticsMaxPayloadBytes];
    HapticsPacketHeader hdr{
            .magic = kHapticsPacketMagic,
            .type = static_cast<uint8_t>(type),
            .length = static_cast<uint16_t>(payloadLen),
    };
    std::memcpy(frame, &hdr, sizeof(hdr));
    if (payloadLen > 0 && payload != nullptr) {
        std::memcpy(frame + sizeof(hdr), payload, payloadLen);
    }

    const size_t total = sizeof(hdr) + payloadLen;
    const ssize_t sent = send(stream->sockFd, frame, total, MSG_NOSIGNAL | MSG_DONTWAIT);
    if (sent == static_cast<ssize_t>(total)) {
        return;
    }
    if (sent < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
        // Socket buffer full — drop cleanly without breaking framing or stalling FastMixer.
        return;
    }
    if (sent < 0) {
        ALOGW("send(%s) failed: %s", kHapticsSocketPath, strerror(errno));
    }
    // Partial write or disconnected peer — close so framing resets cleanly on next reconnect.
    closeStreamSocket(stream);
}

void sendStop(HapticsStream* stream) {
    if (stream->sockFd >= 0 && stream->streaming) {
        sendPacket(stream, HapticsPacketType::STOP, nullptr, 0);
    }
    stream->streaming = false;
    stream->silentSamples24k = 0;
}

int8_t quantizeSample16(int32_t sample16) {
    const int32_t scaled = (sample16 >= 0) ? ((sample16 + 128) >> 8) : -((-sample16 + 128) >> 8);
    return static_cast<int8_t>(std::clamp<int32_t>(scaled, -127, 127));
}

int32_t readMonoSample16(const uint8_t* framePtr, uint32_t channels, uint32_t bitWidth) {
    int64_t sum = 0;
    for (uint32_t ch = 0; ch < channels; ++ch) {
        if (bitWidth == 16) {
            int16_t s = 0;
            std::memcpy(&s, framePtr + ch * 2, sizeof(s));
            sum += s;
        } else if (bitWidth == 32) {
            int32_t s = 0;
            std::memcpy(&s, framePtr + ch * 4, sizeof(s));
            sum += (s >> 16);
        } else if (bitWidth == 24) {
            const uint8_t* p = framePtr + ch * 3;
            int32_t s = static_cast<int32_t>(p[0]) | (static_cast<int32_t>(p[1]) << 8) |
                        (static_cast<int32_t>(static_cast<int8_t>(p[2])) << 16);
            sum += (s >> 8);
        }
    }
    return static_cast<int32_t>(sum / std::max<uint32_t>(1, channels));
}

void emitChunk(HapticsStream* stream, const uint8_t* chunk, size_t len, int peakAbs) {
    if (len == 0) {
        return;
    }
    if (peakAbs > kSilenceThreshold) {
        stream->silentSamples24k = 0;
        stream->streaming = true;
        sendPacket(stream, HapticsPacketType::PCM_24K_S8, chunk, len);
        return;
    }
    if (!stream->streaming) {
        return;
    }
    stream->silentSamples24k += len;
    if (stream->silentSamples24k < kSilenceHoldSamples24k) {
        sendPacket(stream, HapticsPacketType::PCM_24K_S8, chunk, len);
    } else {
        sendStop(stream);
    }
}

void processAndSendHaptics(HapticsStream* stream, const uint8_t* data, size_t bytes) {
    const uint32_t channels = std::max<uint32_t>(1, stream->channels);
    const uint32_t bitWidth = (stream->bitWidth == 24 || stream->bitWidth == 32) ? stream->bitWidth
                                                                                 : 16;
    const size_t bytesPerFrame = static_cast<size_t>(channels) * (bitWidth / 8);
    if (bytesPerFrame == 0 || bytes < bytesPerFrame) {
        return;
    }
    const size_t frameCount = bytes / bytesPerFrame;

    uint8_t outBuf[kHapticsMaxPayloadBytes];
    size_t outLen = 0;
    int peakAbs = 0;

    auto flushOut = [&]() {
        if (outLen > 0) {
            emitChunk(stream, outBuf, outLen, peakAbs);
            outLen = 0;
            peakAbs = 0;
        }
    };

    if (stream->sampleRate == 48000 && channels == 1 && bitWidth == 16) {
        // Fast exact 2:1 decimation for standard 48 kHz 16-bit mono LAYOUT_STEREO_HAPTIC_A.
        const auto* samples = reinterpret_cast<const int16_t*>(data);
        for (size_t i = 0; i + 1 < frameCount; i += 2) {
            const int32_t avg = (static_cast<int32_t>(samples[i]) +
                                 static_cast<int32_t>(samples[i + 1])) >>
                                1;
            const int8_t q = quantizeSample16(avg);
            peakAbs = std::max(peakAbs, std::abs(static_cast<int>(q)));
            outBuf[outLen++] = static_cast<uint8_t>(q);
            if (outLen == kHapticsMaxPayloadBytes) {
                flushOut();
            }
        }
        flushOut();
        return;
    }

    // General sample-rate converter fallback to 24 kHz 8-bit signed PCM.
    const uint32_t inRate = (stream->sampleRate > 0) ? stream->sampleRate : 48000;
    for (size_t i = 0; i < frameCount; ++i) {
        stream->rateAccum += kTargetSampleRateHz;
        while (stream->rateAccum >= inRate) {
            stream->rateAccum -= inRate;
            const int32_t s = readMonoSample16(data + i * bytesPerFrame, channels, bitWidth);
            const int8_t q = quantizeSample16(s);
            peakAbs = std::max(peakAbs, std::abs(static_cast<int>(q)));
            outBuf[outLen++] = static_cast<uint8_t>(q);
            if (outLen == kHapticsMaxPayloadBytes) {
                flushOut();
            }
        }
    }
    flushOut();
}

}  // namespace

extern "C" {

int32_t pal_stream_open(struct pal_stream_attributes* attributes, uint32_t no_of_devices,
                        struct pal_device* devices, uint32_t no_of_modifiers,
                        struct modifier_kv* modifiers, pal_stream_callback cb, uint64_t cookie,
                        pal_stream_handle_t** stream_handle) {
    if (attributes != nullptr && attributes->type == PAL_STREAM_HAPTICS &&
        stream_handle != nullptr) {
        auto stream = std::make_unique<HapticsStream>();
        if (attributes->out_media_config.sample_rate > 0) {
            stream->sampleRate = attributes->out_media_config.sample_rate;
        }
        if (attributes->out_media_config.ch_info.channels > 0) {
            stream->channels = attributes->out_media_config.ch_info.channels;
        }
        if (attributes->out_media_config.bit_width > 0) {
            stream->bitWidth = attributes->out_media_config.bit_width;
        }
        HapticsStream* raw = stream.release();
        {
            std::lock_guard<std::mutex> lock(gStreamsMutex);
            gHapticsStreams.insert(raw);
        }
        *stream_handle = reinterpret_cast<pal_stream_handle_t*>(raw);
        ALOGI("Opened virtual AW8693x haptics stream (%u Hz, %u ch, %u-bit)", raw->sampleRate,
              raw->channels, raw->bitWidth);
        return 0;
    }

    using Fn = decltype(&pal_stream_open);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_open");
    if (realFn == nullptr) {
        return -ENOSYS;
    }
    return realFn(attributes, no_of_devices, devices, no_of_modifiers, modifiers, cb, cookie,
                  stream_handle);
}

int32_t pal_stream_close(pal_stream_handle_t* stream_handle) {
    if (isHapticsHandle(stream_handle)) {
        auto* stream = reinterpret_cast<HapticsStream*>(stream_handle);
        sendStop(stream);
        closeStreamSocket(stream);
        {
            std::lock_guard<std::mutex> lock(gStreamsMutex);
            gHapticsStreams.erase(stream);
        }
        delete stream;
        return 0;
    }

    using Fn = decltype(&pal_stream_close);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_close");
    return (realFn != nullptr) ? realFn(stream_handle) : -ENOSYS;
}

int32_t pal_stream_set_buffer_size(pal_stream_handle_t* stream_handle,
                                   pal_buffer_config_t* in_buff_cfg,
                                   pal_buffer_config_t* out_buff_cfg) {
    if (isHapticsHandle(stream_handle)) {
        return 0;
    }

    using Fn = decltype(&pal_stream_set_buffer_size);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_set_buffer_size");
    return (realFn != nullptr) ? realFn(stream_handle, in_buff_cfg, out_buff_cfg) : -ENOSYS;
}

int32_t pal_stream_start(pal_stream_handle_t* stream_handle) {
    if (isHapticsHandle(stream_handle)) {
        auto* stream = reinterpret_cast<HapticsStream*>(stream_handle);
        stream->rateAccum = 0;
        stream->silentSamples24k = 0;
        (void)ensureStreamSocket(stream);
        return 0;
    }

    using Fn = decltype(&pal_stream_start);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_start");
    return (realFn != nullptr) ? realFn(stream_handle) : -ENOSYS;
}

int32_t pal_stream_stop(pal_stream_handle_t* stream_handle) {
    if (isHapticsHandle(stream_handle)) {
        sendStop(reinterpret_cast<HapticsStream*>(stream_handle));
        return 0;
    }

    using Fn = decltype(&pal_stream_stop);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_stop");
    return (realFn != nullptr) ? realFn(stream_handle) : -ENOSYS;
}

ssize_t pal_stream_write(pal_stream_handle_t* stream_handle, struct pal_buffer* buf) {
    if (isHapticsHandle(stream_handle)) {
        if (buf == nullptr || buf->buffer == nullptr || buf->size == 0) {
            return 0;
        }
        auto* stream = reinterpret_cast<HapticsStream*>(stream_handle);
        processAndSendHaptics(stream, buf->buffer + buf->offset, buf->size);
        return static_cast<ssize_t>(buf->size);
    }

    using Fn = decltype(&pal_stream_write);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_write");
    return (realFn != nullptr) ? realFn(stream_handle, buf) : -ENOSYS;
}

int32_t pal_stream_pause(pal_stream_handle_t* stream_handle) {
    if (isHapticsHandle(stream_handle)) {
        sendStop(reinterpret_cast<HapticsStream*>(stream_handle));
        return 0;
    }

    using Fn = decltype(&pal_stream_pause);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_pause");
    return (realFn != nullptr) ? realFn(stream_handle) : -ENOSYS;
}

int32_t pal_stream_resume(pal_stream_handle_t* stream_handle) {
    if (isHapticsHandle(stream_handle)) {
        return 0;
    }

    using Fn = decltype(&pal_stream_resume);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_resume");
    return (realFn != nullptr) ? realFn(stream_handle) : -ENOSYS;
}

int32_t pal_stream_flush(pal_stream_handle_t* stream_handle) {
    if (isHapticsHandle(stream_handle)) {
        sendStop(reinterpret_cast<HapticsStream*>(stream_handle));
        return 0;
    }

    using Fn = decltype(&pal_stream_flush);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_flush");
    return (realFn != nullptr) ? realFn(stream_handle) : -ENOSYS;
}

int32_t pal_stream_drain(pal_stream_handle_t* stream_handle, pal_drain_type_t type) {
    if (isHapticsHandle(stream_handle)) {
        sendStop(reinterpret_cast<HapticsStream*>(stream_handle));
        return 0;
    }

    using Fn = decltype(&pal_stream_drain);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_drain");
    return (realFn != nullptr) ? realFn(stream_handle, type) : -ENOSYS;
}

int32_t pal_stream_set_volume(pal_stream_handle_t* stream_handle, struct pal_volume_data* volume) {
    if (isHapticsHandle(stream_handle)) {
        return 0;
    }

    using Fn = decltype(&pal_stream_set_volume);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_set_volume");
    return (realFn != nullptr) ? realFn(stream_handle, volume) : -ENOSYS;
}

int32_t pal_stream_set_mute(pal_stream_handle_t* stream, bool state) {
    if (isHapticsHandle(stream)) {
        if (state) {
            sendStop(reinterpret_cast<HapticsStream*>(stream));
        }
        return 0;
    }

    using Fn = decltype(&pal_stream_set_mute);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_set_mute");
    return (realFn != nullptr) ? realFn(stream, state) : -ENOSYS;
}

int32_t pal_stream_set_param(pal_stream_handle_t* stream_handle, uint32_t param_id,
                             pal_param_payload* param_payload) {
    if (isHapticsHandle(stream_handle)) {
        return 0;
    }

    using Fn = decltype(&pal_stream_set_param);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_set_param");
    return (realFn != nullptr) ? realFn(stream_handle, param_id, param_payload) : -ENOSYS;
}

int32_t pal_stream_get_param(pal_stream_handle_t* stream_handle, uint32_t param_id,
                             pal_param_payload** param_payload) {
    if (isHapticsHandle(stream_handle)) {
        return -ENOTSUP;
    }

    using Fn = decltype(&pal_stream_get_param);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_get_param");
    return (realFn != nullptr) ? realFn(stream_handle, param_id, param_payload) : -ENOSYS;
}

int32_t pal_stream_set_device(pal_stream_handle_t* stream_handle, uint32_t no_of_devices,
                              struct pal_device* devices) {
    if (isHapticsHandle(stream_handle)) {
        return 0;
    }

    using Fn = decltype(&pal_stream_set_device);
    static Fn realFn = resolveRealPal<Fn>("pal_stream_set_device");
    return (realFn != nullptr) ? realFn(stream_handle, no_of_devices, devices) : -ENOSYS;
}

}  // extern "C"
