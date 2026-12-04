// Host test. Compile with clang++ -std=c++17 -ffunction-sections -fdata-sections
// -Wl,--gc-sections -Wno-writable-strings, JDK JNI headers and the NDK's aaudio/
// and android/ directories (isolated so libc headers come from the host).
#define __INTRODUCED_IN(api)
#define __BIONIC_AVAILABILITY_GUARD(api) 1
#include "../../../main/cpp/aaudio/weilox_aaudio_jni.cpp"

#include <cassert>
#include <cstdio>

struct AAudioStreamStruct {
  aaudio_stream_state_t state = AAUDIO_STREAM_STATE_STARTED;
  int64_t written = 0;
  int64_t endpoint = 0;
  int stops = 0;
  int starts = 0;
  bool failTransition = false;
};

int64_t AAudioStream_getFramesWritten(AAudioStream* stream) { return stream->written; }
int64_t AAudioStream_getFramesRead(AAudioStream* stream) { return stream->endpoint; }
aaudio_stream_state_t AAudioStream_getState(AAudioStream* stream) { return stream->state; }

AAUDIO_API aaudio_result_t AAudioStream_requestStart(AAudioStream* stream) {
  stream->state = AAUDIO_STREAM_STATE_STARTED;
  ++stream->starts;
  return AAUDIO_OK;
}

AAUDIO_API aaudio_result_t AAudioStream_requestStop(AAudioStream* stream) {
  stream->state = AAUDIO_STREAM_STATE_STOPPED;
  ++stream->stops;
  return AAUDIO_OK;
}

AAUDIO_API aaudio_result_t AAudioStream_requestPause(AAudioStream* stream) {
  stream->state = AAUDIO_STREAM_STATE_PAUSING;
  return AAUDIO_OK;
}

AAUDIO_API aaudio_result_t AAudioStream_requestFlush(AAudioStream* stream) {
  assert(stream->state == AAUDIO_STREAM_STATE_PAUSED || stream->state == AAUDIO_STREAM_STATE_STOPPED);
  stream->state = AAUDIO_STREAM_STATE_FLUSHING;
  stream->endpoint = stream->written; // Flush may advance endpoint counters.
  return AAUDIO_OK;
}

AAUDIO_API aaudio_result_t AAudioStream_waitForStateChange(AAudioStream* stream,
    aaudio_stream_state_t current, aaudio_stream_state_t* next, int64_t) {
  if (stream->failTransition) return AAUDIO_ERROR_TIMEOUT;
  assert(stream->state == current);
  switch (current) {
    case AAUDIO_STREAM_STATE_PAUSING:
      stream->state = AAUDIO_STREAM_STATE_PAUSED;
      break;
    case AAUDIO_STREAM_STATE_FLUSHING:
      stream->state = AAUDIO_STREAM_STATE_FLUSHED;
      break;
    default:
      assert(false);
  }
  *next = stream->state;
  return AAUDIO_OK;
}

const char* AAudio_convertResultToText(aaudio_result_t) { return "test error"; }
int __android_log_print(int, const char*, const char*, ...) { return 0; }

namespace {

struct Fixture {
  AAudioStream stream;
  WeiloXAaudioStream ctx;
  const jlong handle = reinterpret_cast<jlong>(&ctx);

  Fixture() {
    ctx.stream = &stream;
    ctx.frameBytes = 2;
    ctx.channelCount = 1;
    ctx.format = AAUDIO_FORMAT_PCM_I16;
    ctx.sampleRate = 48'000;
    ctx.ringCapacityFrames = 8;
    ctx.ringMask = 7;
    ctx.ringBuffer.assign(16, 1);
    ctx.paused.store(false);
    ctx.shouldBePlaying.store(true);
  }

  void callback(int frames, int realFrames) {
    uint8_t audio[16] = {};
    assert(frames * ctx.frameBytes <= static_cast<int>(sizeof(audio)));
    assert(aaudioDataCallback(&stream, &ctx, audio, frames) == AAUDIO_CALLBACK_RESULT_CONTINUE);
    for (int i = 0; i < frames * ctx.frameBytes; ++i) {
      assert(audio[i] == (i < realFrames * ctx.frameBytes ? 1 : 0));
    }
    stream.written += frames;
  }

  jlong positionUs() const { return nativeGetPositionUs(nullptr, nullptr, handle); }
  void eos() const { assert(nativeStop(nullptr, nullptr, handle) == AAUDIO_OK); }
  bool stalled() const { return nativeIsStalled(nullptr, nullptr, handle); }
};

void drainsRingAndEndpointWithTrailingSilence() {
  Fixture f;
  f.callback(8, 0); // An empty running ring is not a stall.
  assert(!f.stalled());
  f.ctx.writeFrames.store(5);
  f.eos();
  assert(f.stream.stops == 0);
  f.callback(4, 4);
  f.callback(4, 1); // Three frames of callback padding.
  f.stream.endpoint = 12;
  assert(f.positionUs() == 83); // Media3 rounds 83 us up to four frames at 48 kHz.
  f.stream.endpoint = 13;
  assert(f.positionUs() == 83); // The latest callback has not published a submitted boundary.
  assert(f.stream.stops == 0);
  assert(!f.stalled());
  f.stream.endpoint = 12;
  f.callback(4, 0);
  assert(f.positionUs() == 83);
  f.stream.endpoint = 13;
  assert(f.positionUs() == 104);
  assert(f.stream.stops == 1);
  f.eos();
  assert(nativePlay(nullptr, nullptr, f.handle) == AAUDIO_OK);
  assert(f.stream.starts == 0);
  assert(f.stream.stops == 1);
}

void eosAfterTailWasAlreadySubmitted() {
  Fixture f;
  f.ctx.writeFrames.store(1);
  f.callback(4, 1);
  f.callback(4, 0);
  f.callback(4, 0);
  f.eos();
  assert(f.stream.stops == 0);
  f.stream.endpoint = 1;
  assert(f.positionUs() == 20);
  assert(f.stream.stops == 1);
}

void flushingCancelsPendingEosAndResetsHead() {
  Fixture f;
  f.ctx.writeFrames.store(6);
  f.callback(4, 4);
  f.callback(1, 1);
  f.stream.endpoint = 2;
  assert(f.positionUs() == 41);
  f.eos();
  assert(nativeFlush(nullptr, nullptr, f.handle) == AAUDIO_OK);
  assert(f.positionUs() == 0 && f.stream.starts == 1 && f.stream.stops == 0);
  f.ctx.writeFrames.store(1);
  f.callback(4, 1);
  f.callback(4, 0);
  assert(f.positionUs() == 0);
  f.stream.endpoint = 6;
  assert(f.positionUs() == 20 && f.stream.stops == 0);
  f.eos();
  assert(f.stream.stops == 1);
}

void pausedDrainCanResume() {
  Fixture f;
  f.ctx.writeFrames.store(2);
  assert(nativePause(nullptr, nullptr, f.handle) == AAUDIO_OK);
  f.eos();
  assert(f.positionUs() == 0 && f.stream.stops == 0);
  assert(nativePlay(nullptr, nullptr, f.handle) == AAUDIO_OK);
  f.callback(4, 2);
  f.callback(4, 0);
  f.stream.endpoint = 2;
  assert(f.positionUs() == 41 && f.stream.stops == 1);
}

void disconnectUnblocksEos() {
  Fixture f;
  f.ctx.writeFrames.store(5);
  f.eos();
  f.stream.state = AAUDIO_STREAM_STATE_DISCONNECTED;
  assert(f.positionUs() == 104);
  assert(f.stalled() && f.stream.stops == 0);
  assert(nativeWrite(nullptr, nullptr, f.handle, nullptr, nullptr, 0, 2) == -2);
  assert(nativeFlush(nullptr, nullptr, f.handle) == AAUDIO_ERROR_DISCONNECTED);
}

void frameResidueAndFailurePaths() {
  Fixture f;
  assert(nativeWrite(nullptr, nullptr, f.handle, nullptr, nullptr, 0, 3) == -1);
  assert(f.ctx.writeFrames.load() == 0);
  f.eos();
  assert(f.positionUs() == 0 && f.stream.stops == 1);

  Fixture flushFailure;
  flushFailure.ctx.writeFrames.store(5);
  flushFailure.stream.failTransition = true;
  assert(nativeFlush(nullptr, nullptr, flushFailure.handle) == AAUDIO_ERROR_TIMEOUT);
  assert(flushFailure.ctx.writeFrames.load() == 5 && flushFailure.stalled());

  Fixture callbackFailure;
  callbackFailure.ctx.writeFrames.store(1);
  callbackFailure.eos();
  aaudioErrorCallback(&callbackFailure.stream, &callbackFailure.ctx, AAUDIO_ERROR_TIMEOUT);
  assert(callbackFailure.positionUs() == 20 && callbackFailure.stalled());
}

}  // namespace

int main() {
  drainsRingAndEndpointWithTrailingSilence();
  eosAfterTailWasAlreadySubmitted();
  flushingCancelsPendingEosAndResetsHead();
  pausedDrainCanResume();
  disconnectUnblocksEos();
  frameResidueAndFailurePaths();
  std::puts("6 AAudio native drain tests passed");
}
