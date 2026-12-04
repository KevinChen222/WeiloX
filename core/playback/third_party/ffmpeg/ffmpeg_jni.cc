/*
 * Copyright (C) 2016 The Android Open Source Project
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
#include <android/log.h>
#include <jni.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>

extern "C" {
#ifdef __cplusplus
#define __STDC_CONSTANT_MACROS
#ifdef _STDINT_H
#undef _STDINT_H
#endif
#include <stdint.h>
#endif
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>
#include <libswresample/swresample.h>
}

#define LOG_TAG "ffmpeg_jni"
#define LOGE(...) \
  ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))
#define ERROR_STRING_BUFFER_LENGTH 256

// Output format corresponding to AudioFormat.ENCODING_PCM_16BIT.
static const AVSampleFormat OUTPUT_FORMAT_PCM_16BIT = AV_SAMPLE_FMT_S16;
// Output format corresponding to AudioFormat.ENCODING_PCM_FLOAT.
static const AVSampleFormat OUTPUT_FORMAT_PCM_FLOAT = AV_SAMPLE_FMT_FLT;

// LINT.IfChange
static const int AUDIO_DECODER_ERROR_INVALID_DATA = -1;
static const int AUDIO_DECODER_ERROR_OTHER = -2;
// LINT.ThenChange(../java/androidx/media3/decoder/ffmpeg/FfmpegAudioDecoder.java)

static jmethodID growOutputBufferMethod;

/**
 * Returns the AVCodec with the specified name, or NULL if it is not available.
 */
const AVCodec* getCodecByName(JNIEnv* env, jstring codecName);

/**
 * Allocates and opens a new AVCodecContext for the specified codec, passing the
 * provided extraData as initialization data for the decoder if it is non-NULL.
 * Returns the created context.
 */
AVCodecContext* createContext(JNIEnv* env, const AVCodec* codec,
                              jbyteArray extraData, AVSampleFormat outputFormat,
                              jint rawSampleRate, jint rawChannelCount);

struct AudioConversion {
  SwrContext* resampler;
  AVChannelLayout layout;
  AVSampleFormat format;
  int sampleRate;
};

void releaseAudioConversion(AVCodecContext* context);

struct GrowOutputBufferCallback {
  uint8_t* operator()(int requiredSize) const;

  JNIEnv* env;
  jobject thiz;
  jobject decoderOutputBuffer;
};

/**
 * Decodes the packet into the output buffer, returning the number of bytes
 * written, or a negative AUDIO_DECODER_ERROR constant value in the case of an
 * error.
 */
int decodePacket(AVCodecContext* context, AVPacket* packet,
                 uint8_t* outputBuffer, int outputSize,
                 GrowOutputBufferCallback growBuffer);

/**
 * Transforms ffmpeg AVERROR into a negative AUDIO_DECODER_ERROR constant value.
 */
int transformError(int errorNumber);

/**
 * Outputs a log message describing the avcodec error number.
 */
void logError(const char* functionName, int errorNumber);

/**
 * Releases the specified context.
 */
void releaseContext(AVCodecContext* context);

jstring ffmpegGetVersion(JNIEnv* env, jobject thiz) {
  return env->NewStringUTF(LIBAVCODEC_IDENT);
}

jint ffmpegGetInputBufferPaddingSize(JNIEnv* env, jobject thiz) {
  return (jint)AV_INPUT_BUFFER_PADDING_SIZE;
}

jboolean ffmpegHasDecoder(JNIEnv* env, jobject thiz, jstring codecName) {
  return getCodecByName(env, codecName) != NULL;
}

static jlong initializeAudio(JNIEnv* env, jstring codecName, jbyteArray extraData,
                             AVSampleFormat outputFormat, jint rawSampleRate,
                             jint rawChannelCount) {
  const AVCodec* codec = getCodecByName(env, codecName);
  if (!codec) {
    LOGE("Codec not found.");
    return 0L;
  }
  return (jlong)createContext(env, codec, extraData, outputFormat, rawSampleRate,
                              rawChannelCount);
}

jlong ffmpegInitialize(JNIEnv* env, jobject thiz, jstring codecName,
                       jbyteArray extraData, jboolean outputFloat,
                       jint rawSampleRate, jint rawChannelCount) {
  return initializeAudio(env, codecName, extraData,
                         outputFloat ? OUTPUT_FORMAT_PCM_FLOAT : OUTPUT_FORMAT_PCM_16BIT,
                         rawSampleRate, rawChannelCount);
}

// Resolve the new method by name so the existing RegisterNatives table can also
// load with the original Java decoder class.
extern "C" JNIEXPORT jlong JNICALL
Java_androidx_media3_decoder_ffmpeg_FfmpegAudioDecoder_ffmpegInitializeS32(
    JNIEnv* env, jobject thiz, jstring codecName, jbyteArray extraData,
    jint rawSampleRate, jint rawChannelCount) {
  return initializeAudio(env, codecName, extraData, AV_SAMPLE_FMT_S32,
                         rawSampleRate, rawChannelCount);
}

jint ffmpegDecode(JNIEnv* env, jobject thiz, jlong context, jobject inputData,
                  jint inputSize, jobject decoderOutputBuffer,
                  jobject outputData, jint outputSize) {
  if (!context) {
    LOGE("Context must be non-NULL.");
    return -1;
  }
  if (!inputData || !decoderOutputBuffer || !outputData) {
    LOGE("Input and output buffers must be non-NULL.");
    return -1;
  }
  if (inputSize < 0) {
    LOGE("Invalid input buffer size: %d.", inputSize);
    return -1;
  }
  if (outputSize < 0) {
    LOGE("Invalid output buffer length: %d", outputSize);
    return -1;
  }
  uint8_t* inputBuffer = (uint8_t*)env->GetDirectBufferAddress(inputData);
  uint8_t* outputBuffer = (uint8_t*)env->GetDirectBufferAddress(outputData);
  if (!inputBuffer || !outputBuffer ||
      env->GetDirectBufferCapacity(inputData) <
          (jlong)inputSize + AV_INPUT_BUFFER_PADDING_SIZE ||
      env->GetDirectBufferCapacity(outputData) < outputSize) {
    LOGE("Invalid direct buffer capacity.");
    return AUDIO_DECODER_ERROR_OTHER;
  }
  if (inputSize == 0) {
    return 0;
  }
  // The input buffer can be reused for smaller packets. FFmpeg requires zero padding.
  memset(inputBuffer + inputSize, 0, AV_INPUT_BUFFER_PADDING_SIZE);
  AVPacket* packet = av_packet_alloc();
  if (!packet) {
    LOGE("Failed to allocate packet.");
    return -1;
  }
  packet->data = inputBuffer;
  packet->size = inputSize;
  const int ret =
      decodePacket((AVCodecContext*)context, packet, outputBuffer, outputSize,
                   GrowOutputBufferCallback{env, thiz, decoderOutputBuffer});
  av_packet_free(&packet);
  return ret;
}

uint8_t* GrowOutputBufferCallback::operator()(int requiredSize) const {
  jobject newOutputData = env->CallObjectMethod(
      thiz, growOutputBufferMethod, decoderOutputBuffer, requiredSize);
  if (env->ExceptionCheck()) {
    LOGE("growOutputBuffer() failed");
    env->ExceptionDescribe();
    return nullptr;
  }
  if (!newOutputData) {
    return nullptr;
  }
  uint8_t* address = env->GetDirectBufferCapacity(newOutputData) >= requiredSize
                         ? static_cast<uint8_t*>(env->GetDirectBufferAddress(newOutputData))
                         : nullptr;
  env->DeleteLocalRef(newOutputData);
  return address;
}

jint ffmpegGetChannelCount(JNIEnv* env, jobject thiz, jlong context) {
  if (!context) {
    LOGE("Context must be non-NULL.");
    return -1;
  }
  return ((AVCodecContext*)context)->ch_layout.nb_channels;
}

jint ffmpegGetSampleRate(JNIEnv* env, jobject thiz, jlong context) {
  if (!context) {
    LOGE("Context must be non-NULL.");
    return -1;
  }
  return ((AVCodecContext*)context)->sample_rate;
}

jlong ffmpegReset(JNIEnv* env, jobject thiz, jlong jContext,
                  jbyteArray extraData) {
  AVCodecContext* context = (AVCodecContext*)jContext;
  if (!context) {
    LOGE("Tried to reset without a context.");
    return 0L;
  }

  AVCodecID codecId = context->codec_id;
  if (codecId == AV_CODEC_ID_TRUEHD) {
    AVSampleFormat outputFormat = context->request_sample_fmt;
    // Release and recreate the context if the codec is TrueHD.
    // TODO: Figure out why flushing doesn't work for this codec.
    releaseContext(context);
    const AVCodec* codec = avcodec_find_decoder(codecId);
    if (!codec) {
      LOGE("Unexpected error finding codec %d.", codecId);
      return 0L;
    }
    return (jlong)createContext(env, codec, extraData, outputFormat,
                                /* rawSampleRate= */ -1,
                                /* rawChannelCount= */ -1);
  }

  releaseAudioConversion(context);
  avcodec_flush_buffers(context);
  return (jlong)context;
}

void ffmpegRelease(JNIEnv* env, jobject thiz, jlong context) {
  if (context) {
    releaseContext((AVCodecContext*)context);
  }
}

const AVCodec* getCodecByName(JNIEnv* env, jstring codecName) {
  if (!codecName) {
    return NULL;
  }
  const char* codecNameChars = env->GetStringUTFChars(codecName, NULL);
  if (!codecNameChars) {
    return NULL;
  }
  const AVCodec* codec = avcodec_find_decoder_by_name(codecNameChars);
  env->ReleaseStringUTFChars(codecName, codecNameChars);
  return codec;
}

AVCodecContext* createContext(JNIEnv* env, const AVCodec* codec,
                              jbyteArray extraData, AVSampleFormat outputFormat,
                              jint rawSampleRate, jint rawChannelCount) {
  AVCodecContext* context = avcodec_alloc_context3(codec);
  if (!context) {
    LOGE("Failed to allocate context.");
    return NULL;
  }
  context->request_sample_fmt = outputFormat;
  if (extraData) {
    jsize size = env->GetArrayLength(extraData);
    context->extradata_size = size;
    context->extradata =
        (uint8_t*)av_mallocz((size_t)size + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!context->extradata) {
      LOGE("Failed to allocate extradata.");
      releaseContext(context);
      return NULL;
    }
    env->GetByteArrayRegion(extraData, 0, size, (jbyte*)context->extradata);
    if (env->ExceptionCheck()) {
      releaseContext(context);
      return NULL;
    }
  }
  if (context->codec_id == AV_CODEC_ID_PCM_MULAW ||
      context->codec_id == AV_CODEC_ID_PCM_ALAW) {
    context->sample_rate = rawSampleRate;
    av_channel_layout_default(&context->ch_layout, rawChannelCount);
  }
  if (context->codec_id == AV_CODEC_ID_APE && context->extradata &&
      context->extradata_size >= 8) {
    context->bits_per_coded_sample =
        (int)context->extradata[6] | ((int)context->extradata[7] << 8);
    context->extradata_size = 6;
    memset(context->extradata + 6, 0, AV_INPUT_BUFFER_PADDING_SIZE);
    context->sample_rate = rawSampleRate;
    av_channel_layout_default(&context->ch_layout, rawChannelCount);
  }
  context->err_recognition = AV_EF_IGNORE_ERR;
  int result = avcodec_open2(context, codec, NULL);
  if (result < 0) {
    logError("avcodec_open2", result);
    releaseContext(context);
    return NULL;
  }
  return context;
}

static int configureResampler(AVCodecContext* context, AVFrame* frame) {
  AudioConversion* audio = static_cast<AudioConversion*>(context->opaque);
  if (audio && audio->resampler && audio->format == frame->format &&
      audio->sampleRate == frame->sample_rate &&
      av_channel_layout_compare(&audio->layout, &frame->ch_layout) == 0) {
    return 0;
  }
  if (!audio) {
    audio = static_cast<AudioConversion*>(av_mallocz(sizeof(AudioConversion)));
    if (!audio) {
      return AVERROR(ENOMEM);
    }
    context->opaque = audio;
  }
  swr_free(&audio->resampler);
  av_channel_layout_uninit(&audio->layout);
  int result = av_channel_layout_copy(&audio->layout, &frame->ch_layout);
  if (result < 0) {
    return result;
  }
  audio->format = static_cast<AVSampleFormat>(frame->format);
  audio->sampleRate = frame->sample_rate;
  // Keep the rate and layout unchanged. Only convert the PCM representation.
  result = swr_alloc_set_opts2(&audio->resampler, &audio->layout, context->request_sample_fmt,
                               audio->sampleRate, &audio->layout, audio->format,
                               audio->sampleRate, 0, NULL);
  if (result < 0) {
    return result;
  }
  result = swr_init(audio->resampler);
  if (result < 0) {
    swr_free(&audio->resampler);
  }
  return result;
}

static int appendFrame(AVCodecContext* context, AVFrame* frame,
                       uint8_t*& outputBase, int& outputCapacity, int writtenBytes,
                       GrowOutputBufferCallback growBuffer) {
  int result = configureResampler(context, frame);
  if (result < 0) {
    logError("configureResampler", result);
    return transformError(result);
  }
  SwrContext* resampler = static_cast<AudioConversion*>(context->opaque)->resampler;
  int sampleCapacity = swr_get_out_samples(resampler, frame->nb_samples);
  if (sampleCapacity < 0) {
    logError("swr_get_out_samples", sampleCapacity);
    return transformError(sampleCapacity);
  }
  if (sampleCapacity == 0) {
    return 0;
  }
  AVSampleFormat outputFormat = context->request_sample_fmt;
  int channels = frame->ch_layout.nb_channels;
  int reservedBytes = av_samples_get_buffer_size(NULL, channels, sampleCapacity, outputFormat, 1);
  if (reservedBytes < 0 || writtenBytes > INT_MAX - reservedBytes) {
    LOGE("Decoded PCM exceeds the maximum output buffer size.");
    return AUDIO_DECODER_ERROR_OTHER;
  }
  int requiredBytes = writtenBytes + reservedBytes;
  if (requiredBytes > outputCapacity) {
    uint8_t* grownBase = growBuffer(requiredBytes);
    if (!grownBase) {
      LOGE("Failed to reallocate output buffer.");
      return AUDIO_DECODER_ERROR_OTHER;
    }
    outputBase = grownBase;
    outputCapacity = requiredBytes;
  }
  uint8_t* writeAddress = outputBase + writtenBytes;
  int samplesWritten = swr_convert(resampler, &writeAddress, sampleCapacity,
                                   (const uint8_t**)frame->extended_data, frame->nb_samples);
  if (samplesWritten < 0) {
    logError("swr_convert", samplesWritten);
    return transformError(samplesWritten);
  }
  if (samplesWritten > sampleCapacity) {
    return AUDIO_DECODER_ERROR_OTHER;
  }
  // swr counts samples per channel. The Java buffer is sized in packed PCM bytes.
  return (reservedBytes / sampleCapacity) * samplesWritten;
}

int decodePacket(AVCodecContext* context, AVPacket* packet,
                 uint8_t* outputBuffer, int outputSize,
                 GrowOutputBufferCallback growBuffer) {
  int result = avcodec_send_packet(context, packet);
  if (result < 0) {
    logError("avcodec_send_packet", result);
    return transformError(result);
  }

  AVFrame* frame = av_frame_alloc();
  if (!frame) {
    LOGE("Failed to allocate output frame.");
    return AUDIO_DECODER_ERROR_OTHER;
  }
  int writtenBytes = 0;
  while ((result = avcodec_receive_frame(context, frame)) == 0) {
    int frameBytes = appendFrame(context, frame, outputBuffer, outputSize, writtenBytes, growBuffer);
    av_frame_unref(frame);
    if (frameBytes < 0) {
      av_frame_free(&frame);
      return frameBytes;
    }
    writtenBytes += frameBytes;
  }
  av_frame_free(&frame);
  if (result != AVERROR(EAGAIN) && result != AVERROR_EOF) {
    logError("avcodec_receive_frame", result);
    return transformError(result);
  }
  return writtenBytes;
}

int transformError(int errorNumber) {
  return errorNumber == AVERROR_INVALIDDATA ? AUDIO_DECODER_ERROR_INVALID_DATA
                                            : AUDIO_DECODER_ERROR_OTHER;
}

void logError(const char* functionName, int errorNumber) {
  char buffer[ERROR_STRING_BUFFER_LENGTH];
  av_strerror(errorNumber, buffer, sizeof(buffer));
  LOGE("Error in %s: %s", functionName, buffer);
}

void releaseAudioConversion(AVCodecContext* context) {
  AudioConversion* audio = static_cast<AudioConversion*>(context->opaque);
  if (audio) {
    swr_free(&audio->resampler);
    av_channel_layout_uninit(&audio->layout);
    av_free(audio);
    context->opaque = NULL;
  }
}

void releaseContext(AVCodecContext* context) {
  if (context) {
    releaseAudioConversion(context);
    avcodec_free_context(&context);
  }
}

jint JNI_OnLoad(JavaVM* vm, void* reserved) {
  JNIEnv* env;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
    LOGE("JNI_OnLoad: GetEnv failed");
    return -1;
  }
  jclass clazz =
      env->FindClass("androidx/media3/decoder/ffmpeg/FfmpegAudioDecoder");
  if (!clazz) {
    LOGE("JNI_OnLoad: FindClass failed");
    return -1;
  }
  growOutputBufferMethod =
      env->GetMethodID(clazz, "growOutputBuffer",
                       "(Landroidx/media3/decoder/"
                       "SimpleDecoderOutputBuffer;I)Ljava/nio/ByteBuffer;");
  if (!growOutputBufferMethod) {
    LOGE("JNI_OnLoad: GetMethodID failed");
    return -1;
  }
  static const JNINativeMethod kFfmpegAudioDecoderMethods[] = {
      {"ffmpegInitialize", "(Ljava/lang/String;[BZII)J",
       reinterpret_cast<void*>(ffmpegInitialize)},
      {"ffmpegDecode",
       "(JLjava/nio/ByteBuffer;ILandroidx/media3/decoder/"
       "SimpleDecoderOutputBuffer;Ljava/nio/ByteBuffer;I)I",
       reinterpret_cast<void*>(ffmpegDecode)},
      {"ffmpegGetChannelCount", "(J)I",
       reinterpret_cast<void*>(ffmpegGetChannelCount)},
      {"ffmpegGetSampleRate", "(J)I",
       reinterpret_cast<void*>(ffmpegGetSampleRate)},
      {"ffmpegReset", "(J[B)J", reinterpret_cast<void*>(ffmpegReset)},
      {"ffmpegRelease", "(J)V", reinterpret_cast<void*>(ffmpegRelease)},
  };
  if (env->RegisterNatives(clazz, kFfmpegAudioDecoderMethods,
                           sizeof(kFfmpegAudioDecoderMethods) /
                               sizeof(kFfmpegAudioDecoderMethods[0])) < 0) {
    LOGE("JNI_OnLoad: RegisterNatives failed for FfmpegAudioDecoder");
    return -1;
  }

  jclass libraryClazz =
      env->FindClass("androidx/media3/decoder/ffmpeg/FfmpegLibrary");
  if (!libraryClazz) {
    LOGE("JNI_OnLoad: FindClass failed for FfmpegLibrary");
    return -1;
  }
  static const JNINativeMethod kFfmpegLibraryMethods[] = {
      {"ffmpegGetVersion", "()Ljava/lang/String;",
       reinterpret_cast<void*>(ffmpegGetVersion)},
      {"ffmpegGetInputBufferPaddingSize", "()I",
       reinterpret_cast<void*>(ffmpegGetInputBufferPaddingSize)},
      {"ffmpegHasDecoder", "(Ljava/lang/String;)Z",
       reinterpret_cast<void*>(ffmpegHasDecoder)},
  };
  if (env->RegisterNatives(libraryClazz, kFfmpegLibraryMethods,
                           sizeof(kFfmpegLibraryMethods) /
                               sizeof(kFfmpegLibraryMethods[0])) < 0) {
    LOGE("JNI_OnLoad: RegisterNatives failed for FfmpegLibrary");
    return -1;
  }

  return JNI_VERSION_1_6;
}
