/*
 * Copyright (C) 2026 WeiloX Project
 * Clean-room Linux usbdevfs isochronous audio C++17 JNI bridge with lock-free SPSC ring buffer,
 * multi-URB submission/reaping, async feedback rate tracking, and safe URB discard on flush/close.
 */
#include <android/log.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <pthread.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <time.h>

#include <atomic>
#include <cerrno>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>

#define LOG_TAG "WeiloXUsbAudio"
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))
#define LOGW(...) ((void)__android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__))
#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__))

namespace {

constexpr int32_t kNativeVersion = 1;
constexpr int32_t kWireModePcm = 0;
constexpr int32_t kWireModeDop24 = 1;
constexpr int32_t kWireModeDop32 = 2;
constexpr int32_t kWireModeNativeDsd = 3;

constexpr int32_t kOk = 0;
constexpr int32_t kErrInvalid = -1;
constexpr int32_t kErrDisconnected = -2;

constexpr uint32_t kNumOutUrbs = 8;
constexpr uint32_t kPacketsPerOutUrb = 8;
constexpr uint32_t kNumFeedbackUrbs = 2;
constexpr uint8_t kDsdSilenceByte = 0x69;
constexpr uint8_t kDopMarkerEven = 0x05;
constexpr uint8_t kDopMarkerOdd = 0xFA;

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

uint64_t monotonicNowMs() {
  timespec ts{};
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return static_cast<uint64_t>(ts.tv_sec) * 1000ULL +
         static_cast<uint64_t>(ts.tv_nsec) / 1000000ULL;
}

void initMonotonicCond(pthread_cond_t* cond) {
  pthread_condattr_t attr;
  pthread_condattr_init(&attr);
  pthread_condattr_setclock(&attr, CLOCK_MONOTONIC);
  pthread_cond_init(cond, &attr);
  pthread_condattr_destroy(&attr);
}

timespec monotonicDeadlineMs(uint64_t deltaMs) {
  timespec ts{};
  clock_gettime(CLOCK_MONOTONIC, &ts);
  uint64_t ns = static_cast<uint64_t>(ts.tv_nsec) + (deltaMs % 1000ULL) * 1000000ULL;
  ts.tv_sec += static_cast<time_t>(deltaMs / 1000ULL + ns / 1000000000ULL);
  ts.tv_nsec = static_cast<long>(ns % 1000000000ULL);
  return ts;
}

bool isFatalUsbErrno(int err) {
  return err == ENODEV || err == ESHUTDOWN || err == ENOENT || err == EBADF || err == EPROTO;
}

struct IsoUrbSlot {
  uint8_t* urbStorage = nullptr;
  size_t urbStorageSize = 0;
  uint8_t* payload = nullptr;
  size_t payloadSize = 0;
  bool isFeedback = false;
  bool inFlight = false;
  uint32_t realFrames = 0;

  bool allocate(size_t urbBytes, size_t payloadBytes, bool feedback) {
    isFeedback = feedback;
    urbStorage = static_cast<uint8_t*>(std::calloc(1, urbBytes));
    payload = static_cast<uint8_t*>(std::calloc(1, payloadBytes));
    if (!urbStorage || !payload) {
      release();
      return false;
    }
    urbStorageSize = urbBytes;
    payloadSize = payloadBytes;
    return true;
  }

  void release() {
    std::free(urbStorage);
    std::free(payload);
    urbStorage = nullptr;
    payload = nullptr;
    urbStorageSize = 0;
    payloadSize = 0;
  }

  usbdevfs_urb* urb() {
    return reinterpret_cast<usbdevfs_urb*>(urbStorage);
  }
};

struct WeiloXUsbAudioStream {
  int fd = -1;
  uint8_t outEndpoint = 0;
  uint32_t maxPacketSize = 0;
  uint32_t packetsPerSecond = 1000;
  int32_t sampleRateHz = 0;
  int32_t channelCount = 0;
  int32_t bytesPerSample = 0;
  int32_t frameBytes = 0;
  int32_t wireMode = kWireModePcm;
  uint8_t feedbackEndpoint = 0;
  uint32_t feedbackMaxPacket = 0;
  bool isUac2 = false;

  uint32_t nominalFramesPerPacketQ16 = 0;
  uint32_t minFramesPerPacketQ16 = 0;
  uint32_t maxFramesPerPacketQ16 = 0;
  std::atomic<uint32_t> currentFramesPerPacketQ16{0};
  uint32_t fracAccumQ16 = 0;
  bool dopSilenceOddMarker = false;

  uint32_t ringCapacityFrames = 0;
  uint32_t ringMask = 0;
  uint8_t* ringBuffer = nullptr;

  alignas(64) std::atomic<uint64_t> writeFrames{0};
  alignas(64) std::atomic<uint64_t> readFrames{0};
  alignas(64) std::atomic<uint64_t> completedFrames{0};
  std::atomic<uint32_t> xrunCount{0};
  std::atomic<uint32_t> inFlightCount{0};

  std::atomic<bool> playing{false};
  std::atomic<bool> draining{false};
  std::atomic<bool> flushRequested{false};
  std::atomic<bool> stopThread{false};
  std::atomic<bool> disconnected{false};
  std::atomic<bool> streamActive{false};

  pthread_mutex_t stateMutex{};
  pthread_cond_t stateCv{};
  pthread_cond_t ackCv{};
  uint64_t flushEpoch = 0;
  uint64_t completedFlushEpoch = 0;

  IsoUrbSlot outSlots[kNumOutUrbs]{};
  IsoUrbSlot fbSlots[kNumFeedbackUrbs]{};
  uint32_t activeFbSlotCount = 0;
  pthread_t pumpThread{};
  bool threadStarted = false;

  void init() {
    pthread_mutex_init(&stateMutex, nullptr);
    initMonotonicCond(&stateCv);
    initMonotonicCond(&ackCv);
  }

  void destroy() {
    for (uint32_t i = 0; i < kNumOutUrbs; ++i) {
      outSlots[i].release();
    }
    for (uint32_t i = 0; i < kNumFeedbackUrbs; ++i) {
      fbSlots[i].release();
    }
    std::free(ringBuffer);
    ringBuffer = nullptr;
    pthread_cond_destroy(&ackCv);
    pthread_cond_destroy(&stateCv);
    pthread_mutex_destroy(&stateMutex);
  }

  void fillSilence(uint8_t* dst, uint32_t frames) {
    const size_t totalBytes = static_cast<size_t>(frames) * static_cast<size_t>(frameBytes);
    if (wireMode == kWireModeNativeDsd) {
      std::memset(dst, kDsdSilenceByte, totalBytes);
      return;
    }
    if (wireMode == kWireModeDop24 || wireMode == kWireModeDop32) {
      const bool is32 = (wireMode == kWireModeDop32);
      size_t pos = 0;
      for (uint32_t f = 0; f < frames; ++f) {
        const uint8_t marker = dopSilenceOddMarker ? kDopMarkerOdd : kDopMarkerEven;
        dopSilenceOddMarker = !dopSilenceOddMarker;
        for (int32_t ch = 0; ch < channelCount; ++ch) {
          if (is32) {
            dst[pos++] = 0x00;
          }
          dst[pos++] = kDsdSilenceByte;
          dst[pos++] = kDsdSilenceByte;
          dst[pos++] = marker;
        }
      }
      return;
    }
    std::memset(dst, 0, totalBytes);
  }

  uint32_t pullFramesFromRing(uint8_t* dst, uint32_t requestedFrames, bool* hadUnderrun) {
    const uint64_t r = readFrames.load(std::memory_order_relaxed);
    const uint64_t w = writeFrames.load(std::memory_order_acquire);
    const uint64_t avail = (w > r) ? (w - r) : 0;
    const uint32_t toRead = avail < requestedFrames
                                ? static_cast<uint32_t>(avail)
                                : requestedFrames;

    if (toRead > 0) {
      const uint32_t startIdx = static_cast<uint32_t>(r) & ringMask;
      const uint32_t rem = ringCapacityFrames - startIdx;
      const uint32_t firstFrames = toRead < rem ? toRead : rem;
      const uint32_t secondFrames = toRead - firstFrames;
      const size_t firstBytes = static_cast<size_t>(firstFrames) * static_cast<size_t>(frameBytes);
      std::memcpy(
          dst,
          ringBuffer + static_cast<size_t>(startIdx) * static_cast<size_t>(frameBytes),
          firstBytes);
      if (secondFrames > 0) {
        const size_t secondBytes = static_cast<size_t>(secondFrames) * static_cast<size_t>(frameBytes);
        std::memcpy(dst + firstBytes, ringBuffer, secondBytes);
      }
      readFrames.store(r + toRead, std::memory_order_release);
    }

    if (toRead < requestedFrames) {
      const uint32_t padFrames = requestedFrames - toRead;
      fillSilence(dst + static_cast<size_t>(toRead) * static_cast<size_t>(frameBytes), padFrames);
      if (hadUnderrun && !draining.load(std::memory_order_acquire)) {
        *hadUnderrun = true;
      }
    }
    return toRead;
  }

  bool submitOutUrb(IsoUrbSlot& slot) {
    if (disconnected.load(std::memory_order_acquire)) return false;
    usbdevfs_urb* u = slot.urb();
    std::memset(u, 0, slot.urbStorageSize);

    const uint32_t maxFramesPerPacket = maxPacketSize / static_cast<uint32_t>(frameBytes);
    if (maxFramesPerPacket == 0) {
      disconnected.store(true, std::memory_order_release);
      return false;
    }

    const uint32_t rateQ16 = currentFramesPerPacketQ16.load(std::memory_order_relaxed);
    uint32_t totalBytes = 0;
    uint32_t totalRealFrames = 0;
    bool underrun = false;

    for (uint32_t p = 0; p < kPacketsPerOutUrb; ++p) {
      fracAccumQ16 += rateQ16;
      uint32_t frames = fracAccumQ16 >> 16;
      fracAccumQ16 &= 0xFFFFu;
      if (frames == 0) frames = 1;
      if (frames > maxFramesPerPacket) frames = maxFramesPerPacket;

      const uint32_t pktBytes = frames * static_cast<uint32_t>(frameBytes);
      if (static_cast<size_t>(totalBytes) + pktBytes > slot.payloadSize) {
        break;
      }
      totalRealFrames += pullFramesFromRing(slot.payload + totalBytes, frames, &underrun);
      u->iso_frame_desc[p].length = pktBytes;
      u->iso_frame_desc[p].actual_length = 0;
      u->iso_frame_desc[p].status = 0;
      totalBytes += pktBytes;
    }

    if (underrun) {
      xrunCount.fetch_add(1, std::memory_order_relaxed);
    }

    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = outEndpoint;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = slot.payload;
    u->buffer_length = static_cast<int>(totalBytes);
    u->number_of_packets = static_cast<int>(kPacketsPerOutUrb);
    u->usercontext = &slot;

    if (ioctl(fd, USBDEVFS_SUBMITURB, u) < 0) {
      const int err = errno;
      if (isFatalUsbErrno(err)) {
        LOGE("USBDEVFS_SUBMITURB OUT fatal errno=%d", err);
        disconnected.store(true, std::memory_order_release);
      } else {
        LOGW("USBDEVFS_SUBMITURB OUT failed errno=%d", err);
      }
      return false;
    }
    slot.realFrames = totalRealFrames;
    slot.inFlight = true;
    inFlightCount.fetch_add(1, std::memory_order_relaxed);
    return true;
  }

  bool submitFeedbackUrb(IsoUrbSlot& slot) {
    if (feedbackEndpoint == 0 || feedbackMaxPacket < 3) return false;
    if (disconnected.load(std::memory_order_acquire)) return false;

    usbdevfs_urb* u = slot.urb();
    std::memset(u, 0, slot.urbStorageSize);
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = feedbackEndpoint;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = slot.payload;
    u->buffer_length = static_cast<int>(feedbackMaxPacket);
    u->number_of_packets = 1;
    u->iso_frame_desc[0].length = feedbackMaxPacket;
    u->usercontext = &slot;

    if (ioctl(fd, USBDEVFS_SUBMITURB, u) < 0) {
      const int err = errno;
      if (isFatalUsbErrno(err)) {
        disconnected.store(true, std::memory_order_release);
      }
      return false;
    }
    slot.inFlight = true;
    inFlightCount.fetch_add(1, std::memory_order_relaxed);
    return true;
  }

  void handleFeedbackPayload(const uint8_t* data, uint32_t actualLen) {
    uint32_t rawQ16 = 0;
    if (isUac2 && actualLen >= 4) {
      rawQ16 = static_cast<uint32_t>(data[0]) |
               (static_cast<uint32_t>(data[1]) << 8) |
               (static_cast<uint32_t>(data[2]) << 16) |
               (static_cast<uint32_t>(data[3]) << 24);
    } else if (actualLen >= 3) {
      const uint32_t rawQ14 = static_cast<uint32_t>(data[0]) |
                              (static_cast<uint32_t>(data[1]) << 8) |
                              (static_cast<uint32_t>(data[2]) << 16);
      rawQ16 = rawQ14 << 2;
    } else {
      return;
    }
    if (rawQ16 >= minFramesPerPacketQ16 && rawQ16 <= maxFramesPerPacketQ16) {
      currentFramesPerPacketQ16.store(rawQ16, std::memory_order_relaxed);
    }
  }

  void discardAndReapAllInFlight() {
    for (uint32_t i = 0; i < kNumOutUrbs; ++i) {
      if (outSlots[i].inFlight) {
        ioctl(fd, USBDEVFS_DISCARDURB, outSlots[i].urb());
      }
    }
    for (uint32_t i = 0; i < activeFbSlotCount; ++i) {
      if (fbSlots[i].inFlight) {
        ioctl(fd, USBDEVFS_DISCARDURB, fbSlots[i].urb());
      }
    }

    const uint64_t deadlineMs = monotonicNowMs() + 150ULL;
    while (inFlightCount.load(std::memory_order_acquire) > 0) {
      usbdevfs_urb* reaped = nullptr;
      if (ioctl(fd, USBDEVFS_REAPURBNDELAY, &reaped) == 0 && reaped != nullptr) {
        auto* slot = static_cast<IsoUrbSlot*>(reaped->usercontext);
        if (slot && slot->inFlight) {
          slot->inFlight = false;
          slot->realFrames = 0;
          inFlightCount.fetch_sub(1, std::memory_order_relaxed);
        }
        continue;
      }
      const int err = errno;
      if (err != EAGAIN) {
        if (isFatalUsbErrno(err)) {
          disconnected.store(true, std::memory_order_release);
        }
        break;
      }
      if (monotonicNowMs() >= deadlineMs) {
        break;
      }
      pollfd pfd{fd, POLLOUT, 0};
      poll(&pfd, 1, 10);
    }
    for (uint32_t i = 0; i < kNumOutUrbs; ++i) outSlots[i].inFlight = false;
    for (uint32_t i = 0; i < activeFbSlotCount; ++i) fbSlots[i].inFlight = false;
    inFlightCount.store(0, std::memory_order_release);
  }

  static void* pumpThreadEntry(void* arg) {
    static_cast<WeiloXUsbAudioStream*>(arg)->runPumpLoop();
    return nullptr;
  }

  void runPumpLoop() {
    setpriority(PRIO_PROCESS, 0, -16);

    while (!stopThread.load(std::memory_order_acquire)) {
      if (flushRequested.load(std::memory_order_acquire)) {
        discardAndReapAllInFlight();
        writeFrames.store(0, std::memory_order_release);
        readFrames.store(0, std::memory_order_release);
        completedFrames.store(0, std::memory_order_release);
        fracAccumQ16 = 0;
        dopSilenceOddMarker = false;
        draining.store(false, std::memory_order_release);
        streamActive.store(false, std::memory_order_release);
        pthread_mutex_lock(&stateMutex);
        completedFlushEpoch = flushEpoch;
        flushRequested.store(false, std::memory_order_release);
        pthread_cond_broadcast(&ackCv);
        pthread_mutex_unlock(&stateMutex);
        continue;
      }

      if (disconnected.load(std::memory_order_acquire) || !playing.load(std::memory_order_acquire)) {
        if (inFlightCount.load(std::memory_order_acquire) > 0) {
          discardAndReapAllInFlight();
        }
        streamActive.store(false, std::memory_order_release);
        pthread_mutex_lock(&stateMutex);
        if (!stopThread.load(std::memory_order_acquire) &&
            !flushRequested.load(std::memory_order_acquire) &&
            (!playing.load(std::memory_order_acquire) || disconnected.load(std::memory_order_acquire))) {
          timespec ts = monotonicDeadlineMs(20);
          pthread_cond_timedwait(&stateCv, &stateMutex, &ts);
        }
        pthread_mutex_unlock(&stateMutex);
        continue;
      }

      for (uint32_t i = 0; i < kNumOutUrbs; ++i) {
        if (!outSlots[i].inFlight && !disconnected.load(std::memory_order_acquire)) {
          if (submitOutUrb(outSlots[i])) {
            streamActive.store(true, std::memory_order_release);
          }
        }
      }
      for (uint32_t i = 0; i < activeFbSlotCount; ++i) {
        if (!fbSlots[i].inFlight && !disconnected.load(std::memory_order_acquire)) {
          submitFeedbackUrb(fbSlots[i]);
        }
      }

      if (disconnected.load(std::memory_order_acquire) || inFlightCount.load(std::memory_order_acquire) == 0) {
        continue;
      }

      pollfd pfd{fd, POLLOUT, 0};
      const int pr = poll(&pfd, 1, 12);
      if (pr < 0) {
        if (errno == EINTR) continue;
        if (isFatalUsbErrno(errno)) {
          disconnected.store(true, std::memory_order_release);
        }
        continue;
      }
      if (pr == 0) {
        continue;
      }
      if ((pfd.revents & (POLLERR | POLLHUP | POLLNVAL)) != 0) {
        disconnected.store(true, std::memory_order_release);
        continue;
      }

      while (!stopThread.load(std::memory_order_acquire) &&
             !flushRequested.load(std::memory_order_acquire)) {
        usbdevfs_urb* reaped = nullptr;
        if (ioctl(fd, USBDEVFS_REAPURBNDELAY, &reaped) < 0) {
          const int err = errno;
          if (err == EAGAIN) break;
          if (isFatalUsbErrno(err)) {
            disconnected.store(true, std::memory_order_release);
          }
          break;
        }
        if (!reaped) break;
        auto* slot = static_cast<IsoUrbSlot*>(reaped->usercontext);
        if (!slot) continue;
        if (slot->inFlight) {
          slot->inFlight = false;
          inFlightCount.fetch_sub(1, std::memory_order_relaxed);
        }
        if (slot->isFeedback) {
          if (reaped->status == 0 && reaped->number_of_packets > 0 &&
              reaped->iso_frame_desc[0].status == 0) {
            handleFeedbackPayload(slot->payload, reaped->iso_frame_desc[0].actual_length);
          }
          if (playing.load(std::memory_order_acquire) && !disconnected.load(std::memory_order_acquire)) {
            submitFeedbackUrb(*slot);
          }
        } else {
          if (slot->realFrames > 0) {
            completedFrames.fetch_add(slot->realFrames, std::memory_order_release);
            slot->realFrames = 0;
          }
          if (reaped->status != 0 && isFatalUsbErrno(-reaped->status)) {
            disconnected.store(true, std::memory_order_release);
            break;
          }
          if (playing.load(std::memory_order_acquire) && !disconnected.load(std::memory_order_acquire)) {
            submitOutUrb(*slot);
          }
        }
      }
    }

    discardAndReapAllInFlight();
    streamActive.store(false, std::memory_order_release);
  }
};

jint nativeGetNativeVersion(JNIEnv* /* env */, jclass /* clazz */) {
  return kNativeVersion;
}

jlong nativeOpenStream(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jint fd,
    jint outEndpoint,
    jint maxPacketSize,
    jint packetIntervalUframes,
    jint sampleRateHz,
    jint channelCount,
    jint bytesPerSample,
    jint wireMode,
    jint feedbackEndpoint,
    jint feedbackMaxPacket,
    jboolean isUac2) {
  if (fd < 0 || outEndpoint <= 0 || maxPacketSize <= 0 ||
      sampleRateHz <= 0 || channelCount <= 0 || channelCount > 8 ||
      bytesPerSample <= 0 || bytesPerSample > 8) {
    return 0;
  }

  auto* ctx = static_cast<WeiloXUsbAudioStream*>(std::calloc(1, sizeof(WeiloXUsbAudioStream)));
  if (!ctx) return 0;
  ctx->init();

  ctx->fd = fd;
  ctx->outEndpoint = static_cast<uint8_t>(outEndpoint & 0xFF);
  ctx->maxPacketSize = static_cast<uint32_t>(maxPacketSize);
  const uint32_t uframes = packetIntervalUframes > 1 ? static_cast<uint32_t>(packetIntervalUframes) : 1u;
  const uint32_t rawPps = (isUac2 == JNI_TRUE ? 8000u : 1000u) / uframes;
  ctx->packetsPerSecond = rawPps > 0 ? rawPps : 1u;
  ctx->sampleRateHz = sampleRateHz;
  ctx->channelCount = channelCount;
  ctx->bytesPerSample = bytesPerSample;
  ctx->frameBytes = channelCount * bytesPerSample;
  ctx->wireMode = wireMode;
  ctx->feedbackEndpoint = static_cast<uint8_t>(feedbackEndpoint & 0xFF);
  ctx->feedbackMaxPacket = feedbackMaxPacket > 0 ? static_cast<uint32_t>(feedbackMaxPacket) : 0u;
  ctx->isUac2 = (isUac2 == JNI_TRUE);

  if (ctx->maxPacketSize < static_cast<uint32_t>(ctx->frameBytes)) {
    ctx->destroy();
    std::free(ctx);
    return 0;
  }

  const double nomFrames = static_cast<double>(sampleRateHz) / static_cast<double>(ctx->packetsPerSecond);
  ctx->nominalFramesPerPacketQ16 = static_cast<uint32_t>(std::llround(nomFrames * 65536.0));
  ctx->minFramesPerPacketQ16 = static_cast<uint32_t>(std::llround(nomFrames * 0.95 * 65536.0));
  ctx->maxFramesPerPacketQ16 = static_cast<uint32_t>(std::llround(nomFrames * 1.05 * 65536.0));
  ctx->currentFramesPerPacketQ16.store(ctx->nominalFramesPerPacketQ16, std::memory_order_relaxed);

  const uint32_t quarterSec = static_cast<uint32_t>(sampleRateHz / 4);
  const uint32_t targetRingFrames = quarterSec > 8192u ? quarterSec : 8192u;
  ctx->ringCapacityFrames = nextPowerOfTwo(targetRingFrames);
  ctx->ringMask = ctx->ringCapacityFrames - 1u;
  const size_t ringBytes = static_cast<size_t>(ctx->ringCapacityFrames) * static_cast<size_t>(ctx->frameBytes);
  ctx->ringBuffer = static_cast<uint8_t*>(std::malloc(ringBytes));
  if (!ctx->ringBuffer) {
    ctx->destroy();
    std::free(ctx);
    return 0;
  }
  std::memset(ctx->ringBuffer, wireMode == kWireModeNativeDsd ? kDsdSilenceByte : 0, ringBytes);

  const size_t outUrbBytes = sizeof(usbdevfs_urb) + kPacketsPerOutUrb * sizeof(usbdevfs_iso_packet_desc);
  const size_t outPayloadBytes = static_cast<size_t>(kPacketsPerOutUrb) * static_cast<size_t>(ctx->maxPacketSize);
  for (uint32_t i = 0; i < kNumOutUrbs; ++i) {
    if (!ctx->outSlots[i].allocate(outUrbBytes, outPayloadBytes, false)) {
      ctx->destroy();
      std::free(ctx);
      return 0;
    }
  }

  if (ctx->feedbackEndpoint != 0 && ctx->feedbackMaxPacket >= 3) {
    const size_t fbUrbBytes = sizeof(usbdevfs_urb) + sizeof(usbdevfs_iso_packet_desc);
    for (uint32_t i = 0; i < kNumFeedbackUrbs; ++i) {
      if (!ctx->fbSlots[i].allocate(fbUrbBytes, ctx->feedbackMaxPacket, true)) {
        ctx->destroy();
        std::free(ctx);
        return 0;
      }
    }
    ctx->activeFbSlotCount = kNumFeedbackUrbs;
  }

  if (pthread_create(&ctx->pumpThread, nullptr, &WeiloXUsbAudioStream::pumpThreadEntry, ctx) != 0) {
    ctx->destroy();
    std::free(ctx);
    return 0;
  }
  ctx->threadStarted = true;
  LOGI(
      "Opened USB audio stream: ep=0x%02x maxPkt=%u rate=%d ch=%d bps=%d mode=%d fb=0x%02x uac2=%d",
      ctx->outEndpoint,
      ctx->maxPacketSize,
      ctx->sampleRateHz,
      ctx->channelCount,
      ctx->bytesPerSample,
      ctx->wireMode,
      ctx->feedbackEndpoint,
      ctx->isUac2 ? 1 : 0);

  return reinterpret_cast<jlong>(ctx);
}

jint nativeWrite(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jobject directBuffer,
    jbyteArray byteArray,
    jint offsetBytes,
    jint sizeBytes) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx || offsetBytes < 0 || sizeBytes < 0) return kErrInvalid;
  if (ctx->disconnected.load(std::memory_order_acquire)) return kErrDisconnected;
  if (sizeBytes % ctx->frameBytes != 0) return kErrInvalid;
  if (sizeBytes == 0 || ctx->flushRequested.load(std::memory_order_acquire)) return 0;

  const uint32_t framesRequested = static_cast<uint32_t>(sizeBytes / ctx->frameBytes);
  const uint64_t w = ctx->writeFrames.load(std::memory_order_relaxed);
  const uint64_t r = ctx->readFrames.load(std::memory_order_acquire);
  const uint64_t used = (w >= r) ? (w - r) : 0;
  const uint64_t freeFrames = (ctx->ringCapacityFrames > used) ? (ctx->ringCapacityFrames - used) : 0;
  const uint32_t toWrite = freeFrames < framesRequested
                               ? static_cast<uint32_t>(freeFrames)
                               : framesRequested;
  if (toWrite == 0) return 0;

  const uint32_t writeBytes = toWrite * static_cast<uint32_t>(ctx->frameBytes);
  const uint32_t startIdx = static_cast<uint32_t>(w) & ctx->ringMask;
  const uint32_t rem = ctx->ringCapacityFrames - startIdx;
  const uint32_t firstFrames = toWrite < rem ? toWrite : rem;
  const uint32_t secondFrames = toWrite - firstFrames;
  const size_t firstBytes = static_cast<size_t>(firstFrames) * static_cast<size_t>(ctx->frameBytes);
  const size_t secondBytes = static_cast<size_t>(secondFrames) * static_cast<size_t>(ctx->frameBytes);

  uint8_t* dst1 = ctx->ringBuffer + static_cast<size_t>(startIdx) * static_cast<size_t>(ctx->frameBytes);
  if (directBuffer) {
    const auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(directBuffer));
    if (!base) return kErrInvalid;
    const uint8_t* src = base + offsetBytes;
    std::memcpy(dst1, src, firstBytes);
    if (secondBytes > 0) {
      std::memcpy(ctx->ringBuffer, src + firstBytes, secondBytes);
    }
  } else if (byteArray) {
    env->GetByteArrayRegion(byteArray, offsetBytes, static_cast<jsize>(firstBytes), reinterpret_cast<jbyte*>(dst1));
    if (secondBytes > 0) {
      env->GetByteArrayRegion(
          byteArray,
          offsetBytes + static_cast<jint>(firstBytes),
          static_cast<jsize>(secondBytes),
          reinterpret_cast<jbyte*>(ctx->ringBuffer));
    }
  } else {
    return kErrInvalid;
  }

  ctx->writeFrames.store(w + toWrite, std::memory_order_release);
  return static_cast<jint>(writeBytes);
}

jint nativePlay(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx) return kErrInvalid;
  if (ctx->disconnected.load(std::memory_order_acquire)) return kErrDisconnected;
  ctx->draining.store(false, std::memory_order_release);
  ctx->playing.store(true, std::memory_order_release);
  pthread_mutex_lock(&ctx->stateMutex);
  pthread_cond_broadcast(&ctx->stateCv);
  pthread_mutex_unlock(&ctx->stateMutex);
  return kOk;
}

jint nativePause(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx) return kErrInvalid;
  ctx->playing.store(false, std::memory_order_release);
  pthread_mutex_lock(&ctx->stateMutex);
  pthread_cond_broadcast(&ctx->stateCv);
  pthread_mutex_unlock(&ctx->stateMutex);
  return kOk;
}

jint nativeFlush(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx) return kErrInvalid;
  pthread_mutex_lock(&ctx->stateMutex);
  const uint64_t targetEpoch = ++ctx->flushEpoch;
  ctx->flushRequested.store(true, std::memory_order_release);
  pthread_cond_broadcast(&ctx->stateCv);
  const timespec deadline = monotonicDeadlineMs(250);
  while (ctx->completedFlushEpoch < targetEpoch && !ctx->stopThread.load(std::memory_order_acquire)) {
    if (pthread_cond_timedwait(&ctx->ackCv, &ctx->stateMutex, &deadline) == ETIMEDOUT) {
      break;
    }
  }
  pthread_mutex_unlock(&ctx->stateMutex);
  return ctx->disconnected.load(std::memory_order_acquire) ? kErrDisconnected : kOk;
}

jint nativeStop(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx) return kErrInvalid;
  ctx->draining.store(true, std::memory_order_release);
  return kOk;
}

void nativeClose(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx) return;
  ctx->playing.store(false, std::memory_order_release);
  ctx->stopThread.store(true, std::memory_order_release);
  pthread_mutex_lock(&ctx->stateMutex);
  pthread_cond_broadcast(&ctx->stateCv);
  pthread_cond_broadcast(&ctx->ackCv);
  pthread_mutex_unlock(&ctx->stateMutex);
  if (ctx->threadStarted) {
    pthread_join(ctx->pumpThread, nullptr);
    ctx->threadStarted = false;
  }
  ctx->destroy();
  std::free(ctx);
}

jlong nativeGetPositionUs(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx || ctx->sampleRateHz <= 0) return 0;
  const uint64_t frames = ctx->completedFrames.load(std::memory_order_acquire);
  return static_cast<jlong>((frames * 1'000'000ULL) / static_cast<uint64_t>(ctx->sampleRateHz));
}

jboolean nativeIsDisconnected(JNIEnv* /* env */, jclass /* clazz */, jlong handle) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx) return JNI_TRUE;
  return ctx->disconnected.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

jboolean nativeGetStats(JNIEnv* env, jclass /* clazz */, jlong handle, jintArray outStats) {
  auto* ctx = reinterpret_cast<WeiloXUsbAudioStream*>(handle);
  if (!ctx || !outStats || env->GetArrayLength(outStats) < 6) return JNI_FALSE;
  const uint64_t w = ctx->writeFrames.load(std::memory_order_acquire);
  const uint64_t r = ctx->readFrames.load(std::memory_order_acquire);
  const uint32_t queued = static_cast<uint32_t>(w > r ? (w - r) : 0);
  jint stats[6] = {
      ctx->streamActive.load(std::memory_order_acquire) ? 1 : 0,
      static_cast<jint>(ctx->xrunCount.load(std::memory_order_relaxed)),
      static_cast<jint>(ctx->currentFramesPerPacketQ16.load(std::memory_order_relaxed)),
      ctx->disconnected.load(std::memory_order_acquire) ? 1 : 0,
      static_cast<jint>(ctx->inFlightCount.load(std::memory_order_relaxed)),
      static_cast<jint>(queued),
  };
  env->SetIntArrayRegion(outStats, 0, 6, stats);
  return JNI_TRUE;
}

const JNINativeMethod kMethods[] = {
    {"nativeGetNativeVersion", "()I", reinterpret_cast<void*>(nativeGetNativeVersion)},
    {"nativeOpenStream", "(IIIIIIIIIIZ)J", reinterpret_cast<void*>(nativeOpenStream)},
    {"nativeWrite", "(JLjava/nio/ByteBuffer;[BII)I", reinterpret_cast<void*>(nativeWrite)},
    {"nativePlay", "(J)I", reinterpret_cast<void*>(nativePlay)},
    {"nativePause", "(J)I", reinterpret_cast<void*>(nativePause)},
    {"nativeFlush", "(J)I", reinterpret_cast<void*>(nativeFlush)},
    {"nativeStop", "(J)I", reinterpret_cast<void*>(nativeStop)},
    {"nativeClose", "(J)V", reinterpret_cast<void*>(nativeClose)},
    {"nativeGetPositionUs", "(J)J", reinterpret_cast<void*>(nativeGetPositionUs)},
    {"nativeIsDisconnected", "(J)Z", reinterpret_cast<void*>(nativeIsDisconnected)},
    {"nativeGetStats", "(J[I)Z", reinterpret_cast<void*>(nativeGetStats)},
};

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
  JNIEnv* env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
    return JNI_ERR;
  }
  jclass clazz = env->FindClass("com/amplayer/navidrome/core/playback/usb/UsbAudioNativeBridge");
  if (!clazz) {
    return JNI_ERR;
  }
  if (env->RegisterNatives(clazz, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) != JNI_OK) {
    return JNI_ERR;
  }
  return JNI_VERSION_1_6;
}
