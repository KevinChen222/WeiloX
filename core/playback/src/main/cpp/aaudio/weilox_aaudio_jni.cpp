/*
 * Copyright (C) 2026 WeiloX Project
 * Clean-room AAudio C++17 JNI bridge with lock-free SPSC ring buffer.
 */
#include <aaudio/AAudio.h>
#include <android/api-level.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <vector>

#define LOG_TAG "WeiloXAaudio"
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))
#define LOGW(...) ((void)__android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__))
#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__))

namespace {

using IsMMapUsedFn = bool (*)(AAudioStream*);
using GetHwIntFn = int32_t (*)(AAudioStream*);
using GetHwFormatFn = aaudio_format_t (*)(AAudioStream*);

struct AaudioExtraApis {
  IsMMapUsedFn isMMapUsed = nullptr;
  GetHwIntFn getHardwareSampleRate = nullptr;
  GetHwFormatFn getHardwareFormat = nullptr;
};

const AaudioExtraApis& getExtraApis() {
  static const AaudioExtraApis apis = [] {
    AaudioExtraApis resolved;
    void* handle = dlopen("libaaudio.so", RTLD_LAZY | RTLD_NOLOAD);
    if (!handle) {
      handle = dlopen("libaaudio.so", RTLD_LAZY);
    }
    if (handle) {
      resolved.isMMapUsed =
          reinterpret_cast<IsMMapUsedFn>(dlsym(handle, "AAudioStream_isMMapUsed"));
      if (android_get_device_api_level() >= 34) {
        resolved.getHardwareSampleRate = reinterpret_cast<GetHwIntFn>(
            dlsym(handle, "AAudioStream_getHardwareSampleRate"));
        resolved.getHardwareFormat = reinterpret_cast<GetHwFormatFn>(
            dlsym(handle, "AAudioStream_getHardwareFormat"));
      }
    }
    return resolved;
  }();
  return apis;
}

int32_t bytesPerSampleForFormat(aaudio_format_t fmt) {
  switch (fmt) {
    case AAUDIO_FORMAT_PCM_I16:
      return 2;
    case AAUDIO_FORMAT_PCM_I24_PACKED:
      return 3;
    case AAUDIO_FORMAT_PCM_I32:
    case AAUDIO_FORMAT_PCM_FLOAT:
      return 4;
    default:
      return 0;
  }
}

uint32_t nextPowerOfTwo(uint32_t v) {
  if (v < 2) return 2;
  v--;
  v |= v >> 1;
  v |= v >> 2;
  v |= v >> 4;
  v |= v >> 8;
  v |= v >> 16;
  return v + 1;
}

void scaleAndCopySamples(
    uint8_t* dst,
    const uint8_t* src,
    size_t sampleCount,
    aaudio_format_t fmt,
    float gain) {
  if (fmt == AAUDIO_FORMAT_PCM_FLOAT) {
    const auto* in = reinterpret_cast<const float*>(src);
    auto* out = reinterpret_cast<float*>(dst);
    for (size_t i = 0; i < sampleCount; ++i) {
      float s = in[i] * gain;
      out[i] = std::clamp(s, -1.0f, 1.0f);
    }
  } else if (fmt == AAUDIO_FORMAT_PCM_I16) {
    const auto* in = reinterpret_cast<const int16_t*>(src);
    auto* out = reinterpret_cast<int16_t*>(dst);
    for (size_t i = 0; i < sampleCount; ++i) {
      int32_t scaled = static_cast<int32_t>(std::lrintf(static_cast<float>(in[i]) * gain));
      out[i] = static_cast<int16_t>(std::clamp<int32_t>(scaled, -32768, 32767));
    }
  } else if (fmt == AAUDIO_FORMAT_PCM_I32) {
    const auto* in = reinterpret_cast<const int32_t*>(src);
    auto* out = reinterpret_cast<int32_t*>(dst);
    const double dgain = static_cast<double>(gain);
    for (size_t i = 0; i < sampleCount; ++i) {
      double scaled = static_cast<double>(in[i]) * dgain;
      scaled = std::clamp(scaled, -2147483648.0, 2147483647.0);
      out[i] = static_cast<int32_t>(std::llround(scaled));
    }
  } else if (fmt == AAUDIO_FORMAT_PCM_I24_PACKED) {
    const double dgain = static_cast<double>(gain);
    for (size_t i = 0; i < sampleCount; ++i) {
      const size_t idx = i * 3;
      int32_t val = static_cast<int32_t>(src[idx]) |
                    (static_cast<int32_t>(src[idx + 1]) << 8) |
                    (static_cast<int32_t>(static_cast<int8_t>(src[idx + 2])) << 16);
      int64_t scaled = std::llround(static_cast<double>(val) * dgain);
      scaled = std::clamp<int64_t>(scaled, -8388608, 8388607);
      dst[idx] = static_cast<uint8_t>(scaled & 0xFF);
      dst[idx + 1] = static_cast<uint8_t>((scaled >> 8) & 0xFF);
      dst[idx + 2] = static_cast<uint8_t>((scaled >> 16) & 0xFF);
    }
  }
}

enum class DrainState { Idle, Pending, Complete };

struct WeiloXAaudioStream {
  AAudioStream* stream = nullptr;
  int32_t sampleRate = 0;
  int32_t channelCount = 0;
  aaudio_format_t format = AAUDIO_FORMAT_INVALID;
  int32_t frameBytes = 0;
  aaudio_sharing_mode_t sharingMode = AAUDIO_SHARING_MODE_SHARED;
  aaudio_performance_mode_t performanceMode = AAUDIO_PERFORMANCE_MODE_NONE;
  int32_t framesPerBurst = 0;
  int32_t bufferCapacityFrames = 0;
  int32_t bufferSizeFrames = 0;
  int32_t sessionId = AAUDIO_SESSION_ID_NONE;
  int32_t deviceId = 0;
  int32_t hardwareSampleRate = 0;
  int32_t hardwareFormat = AAUDIO_FORMAT_INVALID;
  bool isMmapUsed = false;

  uint32_t ringCapacityFrames = 0;
  uint32_t ringMask = 0;
  std::vector<uint8_t> ringBuffer;

  alignas(64) std::atomic<uint64_t> writeFrames{0};
  alignas(64) std::atomic<uint64_t> readFrames{0};
  // Published by the callback once AAudio has accepted the previous buffer. The stream
  // position includes silence, whereas the ring position counts only application PCM.
  std::atomic<int64_t> submittedStreamEnd{0};
  std::atomic<uint64_t> submittedRealFrames{0};
  int32_t pendingPaddingFrames = -1; // Callback-owned until paused/flushed.

  // These are accessed on the playback thread.
  uint64_t lastReportedPlayedFrames = 0;
  DrainState drainState = DrainState::Idle;

  std::atomic<float> volume{1.0f};
  std::atomic<bool> paused{true};
  std::atomic<bool> shouldBePlaying{false};
  std::atomic<bool> flushing{false};
  std::atomic<bool> disconnected{false};
};

aaudio_data_callback_result_t aaudioDataCallback(
    AAudioStream* stream,
    void* userData,
    void* audioData,
    int32_t numFrames) {
  auto* ctx = static_cast<WeiloXAaudioStream*>(userData);
  if (!ctx || numFrames <= 0) {
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
  }

  auto* outBytes = static_cast<uint8_t*>(audioData);
  const size_t totalBytes = static_cast<size_t>(numFrames) * static_cast<size_t>(ctx->frameBytes);

  if (ctx->flushing.load(std::memory_order_acquire)) {
    std::memset(outBytes, 0, totalBytes);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
  }

  const uint64_t r = ctx->readFrames.load(std::memory_order_relaxed);
  if (ctx->pendingPaddingFrames >= 0) {
    // The preceding callback has returned and AAudio has committed its buffer. Exclude
    // its zero padding so silence after an underrun cannot hold the final PCM frame back.
    const int64_t streamEnd = AAudioStream_getFramesWritten(stream) - ctx->pendingPaddingFrames;
    ctx->submittedStreamEnd.store(streamEnd, std::memory_order_relaxed);
    ctx->submittedRealFrames.store(r, std::memory_order_release);
    ctx->pendingPaddingFrames = -1;
  }
  if (ctx->paused.load(std::memory_order_acquire)) {
    std::memset(outBytes, 0, totalBytes);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
  }

  const uint64_t w = ctx->writeFrames.load(std::memory_order_acquire);
  const uint64_t avail = (w > r) ? (w - r) : 0;
  const uint32_t toRead = static_cast<uint32_t>(std::min<uint64_t>(avail, static_cast<uint64_t>(numFrames)));

  if (toRead > 0) {
    const uint32_t startIdx = static_cast<uint32_t>(r) & ctx->ringMask;
    const uint32_t firstFrames = std::min(toRead, ctx->ringCapacityFrames - startIdx);
    const uint32_t secondFrames = toRead - firstFrames;
    const float gain = ctx->volume.load(std::memory_order_relaxed);
    const bool unity = std::fabs(gain - 1.0f) < 1e-6f;

    const size_t firstBytes = static_cast<size_t>(firstFrames) * static_cast<size_t>(ctx->frameBytes);
    const uint8_t* src1 = ctx->ringBuffer.data() + static_cast<size_t>(startIdx) * static_cast<size_t>(ctx->frameBytes);
    if (unity) {
      std::memcpy(outBytes, src1, firstBytes);
    } else {
      scaleAndCopySamples(
          outBytes,
          src1,
          static_cast<size_t>(firstFrames) * static_cast<size_t>(ctx->channelCount),
          ctx->format,
          gain);
    }

    if (secondFrames > 0) {
      const size_t secondBytes = static_cast<size_t>(secondFrames) * static_cast<size_t>(ctx->frameBytes);
      const uint8_t* src2 = ctx->ringBuffer.data();
      if (unity) {
        std::memcpy(outBytes + firstBytes, src2, secondBytes);
      } else {
        scaleAndCopySamples(
            outBytes + firstBytes,
            src2,
            static_cast<size_t>(secondFrames) * static_cast<size_t>(ctx->channelCount),
            ctx->format,
            gain);
      }
    }

    ctx->pendingPaddingFrames = numFrames - static_cast<int32_t>(toRead);
    ctx->readFrames.store(r + toRead, std::memory_order_release);
  }

  if (toRead < static_cast<uint32_t>(numFrames)) {
    const size_t writtenBytes = static_cast<size_t>(toRead) * static_cast<size_t>(ctx->frameBytes);
    std::memset(outBytes + writtenBytes, 0, totalBytes - writtenBytes);
  }

  return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

void aaudioErrorCallback(
    AAudioStream* /* stream */,
    void* userData,
    aaudio_result_t error) {
  auto* ctx = static_cast<WeiloXAaudioStream*>(userData);
  if (!ctx) return;
  // AAudio can also abandon its callback loop after a write timeout or another fatal error.
  ctx->disconnected.store(true, std::memory_order_release);
  LOGE("AAudio stream error callback: %d (%s)", error, AAudio_convertResultToText(error));
}

aaudio_result_t waitForStreamState(
    AAudioStream* stream,
    aaudio_stream_state_t targetState,
    int64_t timeoutNanos) {
  using Clock = std::chrono::steady_clock;
  const auto deadline = Clock::now() + std::chrono::nanoseconds(timeoutNanos);
  aaudio_stream_state_t state = AAudioStream_getState(stream);
  while (state != targetState) {
    if (state == AAUDIO_STREAM_STATE_DISCONNECTED) return AAUDIO_ERROR_DISCONNECTED;
    const auto remaining = std::chrono::duration_cast<std::chrono::nanoseconds>(deadline - Clock::now());
    if (remaining.count() <= 0) return AAUDIO_ERROR_TIMEOUT;
    const aaudio_result_t result = AAudioStream_waitForStateChange(stream, state, &state, remaining.count());
    if (result != AAUDIO_OK) return result;
  }
  return AAUDIO_OK;
}

AAudioStream* tryOpenStream(
    WeiloXAaudioStream* ctx,
    int32_t sampleRate,
    int32_t channelCount,
    aaudio_format_t format,
    aaudio_sharing_mode_t sharingMode,
    aaudio_performance_mode_t perfMode,
    int32_t deviceId,
    int32_t sessionId,
    int32_t bufferCapacityFrames) {
  AAudioStreamBuilder* builder = nullptr;
  if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder) {
    return nullptr;
  }

  AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
  if (sampleRate > 0) {
    AAudioStreamBuilder_setSampleRate(builder, sampleRate);
  }
  if (channelCount > 0) {
    AAudioStreamBuilder_setChannelCount(builder, channelCount);
  }
  if (format != AAUDIO_FORMAT_UNSPECIFIED && format != AAUDIO_FORMAT_INVALID) {
    AAudioStreamBuilder_setFormat(builder, format);
  }
  AAudioStreamBuilder_setSharingMode(builder, sharingMode);
  AAudioStreamBuilder_setPerformanceMode(builder, perfMode);
  AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
  AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_MUSIC);
  AAudioStreamBuilder_setAllowedCapturePolicy(builder, AAUDIO_ALLOW_CAPTURE_BY_ALL);
  if (deviceId > 0) {
    AAudioStreamBuilder_setDeviceId(builder, deviceId);
  }
  if (sessionId > 0) {
    AAudioStreamBuilder_setSessionId(builder, sessionId);
  } else {
    AAudioStreamBuilder_setSessionId(builder, AAUDIO_SESSION_ID_NONE);
  }
  if (bufferCapacityFrames > 0) {
    AAudioStreamBuilder_setBufferCapacityInFrames(builder, bufferCapacityFrames);
  }
  AAudioStreamBuilder_setDataCallback(builder, aaudioDataCallback, ctx);
  AAudioStreamBuilder_setErrorCallback(builder, aaudioErrorCallback, ctx);

  AAudioStream* stream = nullptr;
  aaudio_result_t res = AAudioStreamBuilder_openStream(builder, &stream);
  AAudioStreamBuilder_delete(builder);
  if (res != AAUDIO_OK || !stream) {
    LOGW(
        "AAudioStreamBuilder_openStream failed: res=%d (%s) rate=%d ch=%d fmt=%d sharing=%d perf=%d deviceId=%d sessionId=%d",
        static_cast<int>(res),
        AAudio_convertResultToText(res),
        sampleRate,
        channelCount,
        static_cast<int>(format),
        static_cast<int>(sharingMode),
        static_cast<int>(perfMode),
        deviceId,
        sessionId);
    if (stream) AAudioStream_close(stream);
    return nullptr;
  }
  const aaudio_format_t actualFmt = AAudioStream_getFormat(stream);
  const int32_t actualChannels = AAudioStream_getChannelCount(stream);
  const int32_t actualRate = AAudioStream_getSampleRate(stream);
  if (actualFmt != format || actualChannels != channelCount || actualRate != sampleRate) {
    LOGW(
        "AAudio stream format/rate mismatch: req=(%dHz,%dch,fmt=%d) got=(%dHz,%dch,fmt=%d) sharing=%d",
        sampleRate,
        channelCount,
        static_cast<int>(format),
        actualRate,
        actualChannels,
        static_cast<int>(actualFmt),
        static_cast<int>(AAudioStream_getSharingMode(stream)));
    AAudioStream_close(stream);
    return nullptr;
  }
  return stream;
}

AAudioStream* openWithFallbackModes(
    WeiloXAaudioStream* ctx,
    int32_t sampleRate,
    int32_t channelCount,
    aaudio_format_t requestedFmt,
    bool preferExclusive,
    aaudio_performance_mode_t perfMode,
    int32_t deviceId,
    int32_t sessionId,
    int32_t bufferCapacityFrames) {
  AAudioStream* stream = nullptr;
  if (preferExclusive) {
    // Exclusive MMAP succeeds best with AAUDIO_SESSION_ID_NONE.
    stream = tryOpenStream(
        ctx,
        sampleRate,
        channelCount,
        requestedFmt,
        AAUDIO_SHARING_MODE_EXCLUSIVE,
        perfMode,
        deviceId,
        0,
        bufferCapacityFrames);
    if (!stream && perfMode != AAUDIO_PERFORMANCE_MODE_NONE) {
      stream = tryOpenStream(
          ctx,
          sampleRate,
          channelCount,
          requestedFmt,
          AAUDIO_SHARING_MODE_EXCLUSIVE,
          AAUDIO_PERFORMANCE_MODE_NONE,
          deviceId,
          0,
          bufferCapacityFrames);
    }
  }
  if (!stream) {
    stream = tryOpenStream(
        ctx,
        sampleRate,
        channelCount,
        requestedFmt,
        AAUDIO_SHARING_MODE_SHARED,
        perfMode,
        deviceId,
        sessionId,
        bufferCapacityFrames);
  }
  if (!stream && perfMode != AAUDIO_PERFORMANCE_MODE_NONE) {
    stream = tryOpenStream(
        ctx,
        sampleRate,
        channelCount,
        requestedFmt,
        AAUDIO_SHARING_MODE_SHARED,
        AAUDIO_PERFORMANCE_MODE_NONE,
        deviceId,
        sessionId,
        bufferCapacityFrames);
  }
  return stream;
}

jlong nativeOpenStream(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jint sampleRate,
    jint channelCount,
    jint aaudioFormat,
    jboolean preferExclusive,
    jboolean lowLatency,
    jint deviceId,
    jint sessionId,
    jint bufferCapacityFrames) {
  auto requestedFmt = static_cast<aaudio_format_t>(aaudioFormat);
  if (bytesPerSampleForFormat(requestedFmt) == 0 || sampleRate <= 0 || channelCount <= 0) {
    return 0;
  }

  auto ctx = std::make_unique<WeiloXAaudioStream>();
  const aaudio_performance_mode_t perfMode =
      lowLatency ? AAUDIO_PERFORMANCE_MODE_LOW_LATENCY : AAUDIO_PERFORMANCE_MODE_NONE;

  AAudioStream* stream = openWithFallbackModes(
      ctx.get(),
      sampleRate,
      channelCount,
      requestedFmt,
      preferExclusive == JNI_TRUE,
      perfMode,
      deviceId,
      sessionId,
      bufferCapacityFrames);
  if (!stream && deviceId > 0) {
    LOGW("Retrying AAudio stream open with AAUDIO_UNSPECIFIED (0) after deviceId=%d failed", deviceId);
    stream = openWithFallbackModes(
        ctx.get(),
        sampleRate,
        channelCount,
        requestedFmt,
        preferExclusive == JNI_TRUE,
        perfMode,
        0,
        sessionId,
        bufferCapacityFrames);
  }
  if (!stream) {
    return 0;
  }

  const aaudio_format_t actualFmt = AAudioStream_getFormat(stream);
  const int32_t sampleBytes = bytesPerSampleForFormat(actualFmt);
  const int32_t actualChannels = AAudioStream_getChannelCount(stream);
  const int32_t actualRate = AAudioStream_getSampleRate(stream);
  if (sampleBytes == 0 || actualChannels <= 0 || actualRate <= 0) {
    AAudioStream_close(stream);
    return 0;
  }

  ctx->stream = stream;
  ctx->sampleRate = actualRate;
  ctx->channelCount = actualChannels;
  ctx->format = actualFmt;
  ctx->frameBytes = actualChannels * sampleBytes;
  ctx->sharingMode = AAudioStream_getSharingMode(stream);
  ctx->performanceMode = AAudioStream_getPerformanceMode(stream);
  ctx->framesPerBurst = std::max(1, AAudioStream_getFramesPerBurst(stream));
  ctx->bufferCapacityFrames = std::max(ctx->framesPerBurst, AAudioStream_getBufferCapacityInFrames(stream));
  ctx->sessionId = AAudioStream_getSessionId(stream);
  ctx->deviceId = AAudioStream_getDeviceId(stream);

  const int32_t desiredBursts = lowLatency ? 2 : 4;
  const int32_t targetBufFrames = std::min(ctx->bufferCapacityFrames, ctx->framesPerBurst * desiredBursts);
  AAudioStream_setBufferSizeInFrames(stream, targetBufFrames);
  ctx->bufferSizeFrames = AAudioStream_getBufferSizeInFrames(stream);

  const auto& apis = getExtraApis();
  ctx->isMmapUsed = apis.isMMapUsed ? apis.isMMapUsed(stream) : false;
  ctx->hardwareSampleRate = apis.getHardwareSampleRate ? apis.getHardwareSampleRate(stream) : 0;
  ctx->hardwareFormat = apis.getHardwareFormat ? static_cast<int32_t>(apis.getHardwareFormat(stream)) : AAUDIO_FORMAT_INVALID;

  const int32_t maxRingSourceFrames = std::max(ctx->sampleRate / 2, 16384);
  const int32_t boundedCapacityFrames = std::min(ctx->bufferCapacityFrames, maxRingSourceFrames);
  const uint32_t minRingFrames = static_cast<uint32_t>(std::max({
      boundedCapacityFrames * 2,
      ctx->framesPerBurst * 16,
      ctx->sampleRate / 5,
      4096,
  }));
  ctx->ringCapacityFrames = nextPowerOfTwo(minRingFrames);
  ctx->ringMask = ctx->ringCapacityFrames - 1;
  ctx->ringBuffer.resize(static_cast<size_t>(ctx->ringCapacityFrames) * static_cast<size_t>(ctx->frameBytes), 0);

  LOGI(
      "Opened AAudio stream: rate=%d ch=%d fmt=%d sharing=%d perf=%d burst=%d cap=%d mmap=%d hwRate=%d",
      ctx->sampleRate,
      ctx->channelCount,
      static_cast<int>(ctx->format),
      static_cast<int>(ctx->sharingMode),
      static_cast<int>(ctx->performanceMode),
      ctx->framesPerBurst,
      ctx->bufferCapacityFrames,
      ctx->isMmapUsed ? 1 : 0,
      ctx->hardwareSampleRate);

  return reinterpret_cast<jlong>(ctx.release());
}

jint nativeWrite(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jobject directBuffer,
    jbyteArray byteArray,
    jint offsetBytes,
    jint sizeBytes) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx || !ctx->stream || offsetBytes < 0 || sizeBytes < 0) return -1;
  if (ctx->disconnected.load(std::memory_order_acquire)) return -2;
  if (ctx->drainState != DrainState::Idle || sizeBytes % ctx->frameBytes != 0) return -1;
  if (sizeBytes == 0 || ctx->flushing.load(std::memory_order_acquire)) return 0;

  const uint32_t framesRequested = static_cast<uint32_t>(sizeBytes / ctx->frameBytes);
  if (framesRequested == 0) return 0;

  const uint64_t w = ctx->writeFrames.load(std::memory_order_relaxed);
  const uint64_t r = ctx->readFrames.load(std::memory_order_acquire);
  const uint64_t used = (w >= r) ? (w - r) : 0;
  const uint64_t freeFrames = (ctx->ringCapacityFrames > used) ? (ctx->ringCapacityFrames - used) : 0;
  const uint32_t toWrite = static_cast<uint32_t>(std::min<uint64_t>(freeFrames, framesRequested));
  if (toWrite == 0) return 0;

  const uint32_t writeBytes = toWrite * static_cast<uint32_t>(ctx->frameBytes);
  const uint32_t startIdx = static_cast<uint32_t>(w) & ctx->ringMask;
  const uint32_t firstFrames = std::min(toWrite, ctx->ringCapacityFrames - startIdx);
  const uint32_t secondFrames = toWrite - firstFrames;
  const size_t firstBytes = static_cast<size_t>(firstFrames) * static_cast<size_t>(ctx->frameBytes);
  const size_t secondBytes = static_cast<size_t>(secondFrames) * static_cast<size_t>(ctx->frameBytes);

  uint8_t* dst1 = ctx->ringBuffer.data() + static_cast<size_t>(startIdx) * static_cast<size_t>(ctx->frameBytes);
  if (directBuffer) {
    const auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(directBuffer));
    if (!base) return -1;
    const uint8_t* src = base + offsetBytes;
    std::memcpy(dst1, src, firstBytes);
    if (secondBytes > 0) {
      std::memcpy(ctx->ringBuffer.data(), src + firstBytes, secondBytes);
    }
  } else if (byteArray) {
    env->GetByteArrayRegion(byteArray, offsetBytes, static_cast<jsize>(firstBytes), reinterpret_cast<jbyte*>(dst1));
    if (secondBytes > 0) {
      env->GetByteArrayRegion(
          byteArray,
          offsetBytes + static_cast<jint>(firstBytes),
          static_cast<jsize>(secondBytes),
          reinterpret_cast<jbyte*>(ctx->ringBuffer.data()));
    }
  } else {
    return -1;
  }

  ctx->writeFrames.store(w + toWrite, std::memory_order_release);
  return static_cast<jint>(writeBytes);
}

jint nativePlay(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx || !ctx->stream) return -1;
  if (ctx->disconnected.load(std::memory_order_acquire)) {
    return AAUDIO_ERROR_DISCONNECTED;
  }
  const aaudio_stream_state_t state = AAudioStream_getState(ctx->stream);
  if (state == AAUDIO_STREAM_STATE_DISCONNECTED ||
      state == AAUDIO_STREAM_STATE_CLOSING ||
      state == AAUDIO_STREAM_STATE_CLOSED) {
    ctx->disconnected.store(true, std::memory_order_release);
    ctx->paused.store(true, std::memory_order_release);
    LOGE("AAudio stream already disconnected before play: state=%d", static_cast<int>(state));
    return AAUDIO_ERROR_DISCONNECTED;
  }
  if (ctx->drainState == DrainState::Complete) return AAUDIO_OK;
  ctx->shouldBePlaying.store(true, std::memory_order_release);
  ctx->paused.store(false, std::memory_order_release);
  if (state == AAUDIO_STREAM_STATE_STARTED || state == AAUDIO_STREAM_STATE_STARTING) {
    return AAUDIO_OK;
  }
  const aaudio_result_t res = AAudioStream_requestStart(ctx->stream);
  if (res != AAUDIO_OK) {
    LOGE(
        "AAudioStream_requestStart failed: res=%d (%s) state=%d rate=%d fmt=%d sharing=%d perf=%d mmap=%d",
        static_cast<int>(res),
        AAudio_convertResultToText(res),
        static_cast<int>(state),
        ctx->sampleRate,
        static_cast<int>(ctx->format),
        static_cast<int>(ctx->sharingMode),
        static_cast<int>(ctx->performanceMode),
        ctx->isMmapUsed ? 1 : 0);
    ctx->disconnected.store(true, std::memory_order_release);
    ctx->paused.store(true, std::memory_order_release);
  }
  return res;
}

jint nativePause(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx || !ctx->stream) return -1;
  ctx->shouldBePlaying.store(false, std::memory_order_release);
  ctx->paused.store(true, std::memory_order_release);
  const aaudio_stream_state_t state = AAudioStream_getState(ctx->stream);
  if (state == AAUDIO_STREAM_STATE_STARTED || state == AAUDIO_STREAM_STATE_STARTING) {
    aaudio_result_t res = AAudioStream_requestPause(ctx->stream);
    if (res == AAUDIO_ERROR_UNIMPLEMENTED) {
      res = AAudioStream_requestStop(ctx->stream);
    } else if (res == AAUDIO_OK) {
      waitForStreamState(ctx->stream, AAUDIO_STREAM_STATE_PAUSED, 40'000'000LL);
    }
    return res;
  }
  return AAUDIO_OK;
}

jint nativeFlush(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx || !ctx->stream) return -1;
  if (ctx->disconnected.load(std::memory_order_acquire)) return AAUDIO_ERROR_DISCONNECTED;
  ctx->flushing.store(true, std::memory_order_release);
  ctx->drainState = DrainState::Idle;
  const bool resume = ctx->shouldBePlaying.load(std::memory_order_acquire) &&
                      !ctx->paused.load(std::memory_order_acquire);

  constexpr int64_t kTransitionTimeoutNanos = 50'000'000;
  aaudio_stream_state_t state = AAudioStream_getState(ctx->stream);
  aaudio_result_t result = AAUDIO_OK;
  if (state == AAUDIO_STREAM_STATE_STARTED || state == AAUDIO_STREAM_STATE_STARTING) {
    result = AAudioStream_requestPause(ctx->stream);
    if (result == AAUDIO_ERROR_UNIMPLEMENTED) {
      result = AAudioStream_requestStop(ctx->stream);
      state = AAUDIO_STREAM_STATE_STOPPING;
    } else {
      state = AAUDIO_STREAM_STATE_PAUSING;
    }
  }
  if (result == AAUDIO_OK && state == AAUDIO_STREAM_STATE_PAUSING) {
    result = waitForStreamState(ctx->stream, AAUDIO_STREAM_STATE_PAUSED, kTransitionTimeoutNanos);
  } else if (result == AAUDIO_OK && state == AAUDIO_STREAM_STATE_STOPPING) {
    result = waitForStreamState(ctx->stream, AAUDIO_STREAM_STATE_STOPPED, kTransitionTimeoutNanos);
  }
  if (result == AAUDIO_OK) {
    result = AAudioStream_requestFlush(ctx->stream);
  }
  if (result == AAUDIO_OK) {
    result = waitForStreamState(ctx->stream, AAUDIO_STREAM_STATE_FLUSHED, kTransitionTimeoutNanos);
  }
  if (result != AAUDIO_OK) {
    // Do not reset ring or callback bookkeeping while a callback may still be in flight.
    ctx->disconnected.store(true, std::memory_order_release);
    return result;
  }

  ctx->writeFrames.store(0, std::memory_order_release);
  ctx->readFrames.store(0, std::memory_order_release);
  ctx->submittedStreamEnd.store(0, std::memory_order_relaxed);
  ctx->submittedRealFrames.store(0, std::memory_order_relaxed);
  ctx->pendingPaddingFrames = -1;
  ctx->lastReportedPlayedFrames = 0;
  ctx->flushing.store(false, std::memory_order_release);

  if (resume && !ctx->disconnected.load(std::memory_order_acquire)) {
    const aaudio_result_t startRes = AAudioStream_requestStart(ctx->stream);
    if (startRes != AAUDIO_OK) {
      LOGE(
          "AAudioStream_requestStart after flush failed: res=%d (%s)",
          static_cast<int>(startRes),
          AAudio_convertResultToText(startRes));
      ctx->disconnected.store(true, std::memory_order_release);
      ctx->paused.store(true, std::memory_order_release);
      return startRes;
    }
  }
  return AAUDIO_OK;
}

bool isDisconnected(WeiloXAaudioStream* ctx) {
  if (ctx->disconnected.load(std::memory_order_acquire)) return true;
  if (AAudioStream_getState(ctx->stream) != AAUDIO_STREAM_STATE_DISCONNECTED) return false;
  ctx->disconnected.store(true, std::memory_order_release);
  return true;
}

uint64_t updatePlayedFrames(WeiloXAaudioStream* ctx) {
  const uint64_t accepted = ctx->writeFrames.load(std::memory_order_relaxed);
  if (isDisconnected(ctx)) {
    // There is no endpoint left to drain. During EOS, let Media3 leave its pending-data loop.
    return ctx->drainState == DrainState::Pending ? accepted : ctx->lastReportedPlayedFrames;
  }
  if (ctx->lastReportedPlayedFrames < accepted) {
    const uint64_t submitted = ctx->submittedRealFrames.load(std::memory_order_acquire);
    const int64_t streamEnd = ctx->submittedStreamEnd.load(std::memory_order_relaxed);
    // A newer end paired with an older submitted count only underestimates playout.
    const int64_t endpoint = AAudioStream_getFramesRead(ctx->stream);
    if (endpoint >= 0) {
      const uint64_t pending = static_cast<uint64_t>(std::max<int64_t>(0, streamEnd - endpoint));
      const uint64_t played = submitted > pending ? submitted - pending : 0;
      ctx->lastReportedPlayedFrames = std::max(ctx->lastReportedPlayedFrames, played);
    }
  }
  if (ctx->drainState == DrainState::Pending && ctx->lastReportedPlayedFrames == accepted) {
    ctx->drainState = DrainState::Complete;
    ctx->shouldBePlaying.store(false, std::memory_order_release);
    ctx->paused.store(true, std::memory_order_release);
    const aaudio_stream_state_t state = AAudioStream_getState(ctx->stream);
    if (state == AAUDIO_STREAM_STATE_STARTED || state == AAUDIO_STREAM_STATE_STARTING ||
        state == AAUDIO_STREAM_STATE_PAUSED) {
      if (AAudioStream_requestStop(ctx->stream) != AAUDIO_OK) {
        ctx->disconnected.store(true, std::memory_order_release);
      }
    }
  }
  return ctx->lastReportedPlayedFrames;
}

jint nativeStop(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx || !ctx->stream) return -1;
  if (ctx->drainState == DrainState::Idle) {
    ctx->drainState = DrainState::Pending;
    updatePlayedFrames(ctx);
  }
  return AAUDIO_OK;
}

void nativeClose(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx) return;
  if (ctx->stream) {
    ctx->paused.store(true, std::memory_order_release);
    AAudioStream_requestStop(ctx->stream);
    AAudioStream_close(ctx->stream);
    ctx->stream = nullptr;
  }
  delete ctx;
}

void nativeSetVolume(JNIEnv* /* env */, jclass /* clazz */, jlong handle, jfloat volume) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx) return;
  float safe = std::isfinite(volume) ? std::clamp(volume, 0.0f, 1.0f) : 1.0f;
  ctx->volume.store(safe, std::memory_order_relaxed);
}

jlong nativeGetPositionUs(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx || !ctx->stream || ctx->sampleRate <= 0) return 0;

  const uint64_t played = updatePlayedFrames(ctx);
  return static_cast<jlong>((played * 1'000'000ULL) / static_cast<uint64_t>(ctx->sampleRate));
}

jboolean nativeIsStalled(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx || !ctx->stream) return JNI_TRUE;
  // An empty ring can be ordinary starvation or EOS with PCM in the endpoint buffer.
  return isDisconnected(ctx) ? JNI_TRUE : JNI_FALSE;
}

jboolean nativeGetStreamInfo(JNIEnv* env, jclass /* clazz */, jlong handle, jintArray outStats) {
  auto* ctx = reinterpret_cast<WeiloXAaudioStream*>(handle);
  if (!ctx || !ctx->stream || !outStats) return JNI_FALSE;
  if (env->GetArrayLength(outStats) < 15) return JNI_FALSE;

  jint stats[15] = {
      ctx->sampleRate,
      ctx->channelCount,
      static_cast<jint>(ctx->format),
      static_cast<jint>(ctx->sharingMode),
      static_cast<jint>(ctx->performanceMode),
      ctx->framesPerBurst,
      ctx->bufferCapacityFrames,
      AAudioStream_getBufferSizeInFrames(ctx->stream),
      AAudioStream_getXRunCount(ctx->stream),
      ctx->isMmapUsed ? 1 : 0,
      ctx->sessionId,
      ctx->deviceId,
      ctx->hardwareSampleRate,
      ctx->hardwareFormat,
      ctx->disconnected.load(std::memory_order_acquire) ? 1 : 0,
  };
  env->SetIntArrayRegion(outStats, 0, 15, stats);
  return JNI_TRUE;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
  JNIEnv* env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
    return JNI_ERR;
  }
  jclass clazz = env->FindClass("com/amplayer/navidrome/core/playback/output/AaudioNativeBridge");
  if (!clazz) {
    LOGE("FindClass failed for AaudioNativeBridge");
    return JNI_ERR;
  }
  static const JNINativeMethod kMethods[] = {
      {"nativeOpenStream", "(IIIZZIII)J", reinterpret_cast<void*>(nativeOpenStream)},
      {"nativeWrite", "(JLjava/nio/ByteBuffer;[BII)I", reinterpret_cast<void*>(nativeWrite)},
      {"nativePlay", "(J)I", reinterpret_cast<void*>(nativePlay)},
      {"nativePause", "(J)I", reinterpret_cast<void*>(nativePause)},
      {"nativeFlush", "(J)I", reinterpret_cast<void*>(nativeFlush)},
      {"nativeStop", "(J)I", reinterpret_cast<void*>(nativeStop)},
      {"nativeClose", "(J)V", reinterpret_cast<void*>(nativeClose)},
      {"nativeSetVolume", "(JF)V", reinterpret_cast<void*>(nativeSetVolume)},
      {"nativeGetPositionUs", "(J)J", reinterpret_cast<void*>(nativeGetPositionUs)},
      {"nativeIsStalled", "(J)Z", reinterpret_cast<void*>(nativeIsStalled)},
      {"nativeGetStreamInfo", "(J[I)Z", reinterpret_cast<void*>(nativeGetStreamInfo)},
  };
  if (env->RegisterNatives(clazz, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) < 0) {
    LOGE("RegisterNatives failed for AaudioNativeBridge");
    return JNI_ERR;
  }
  return JNI_VERSION_1_6;
}
