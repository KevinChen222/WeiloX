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
package androidx.media3.decoder.ffmpeg;

import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_UNSUPPORTED;
import static com.google.common.base.Preconditions.checkNotNull;

import android.content.Context;
import android.os.Handler;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.TraceUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DecoderAudioRenderer;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;

/** Decodes and renders audio using FFmpeg. */
@UnstableApi
public final class FfmpegAudioRenderer extends DecoderAudioRenderer<FfmpegAudioDecoder> {

  private static final String TAG = "FfmpegAudioRenderer";

  /** The number of input and output buffers. */
  private static final int NUM_BUFFERS = 16;

  /** The default input buffer size. */
  private static final int DEFAULT_INPUT_BUFFER_SIZE = 960 * 6;

  private final BooleanSupplier preferPcm32ForWideInteger;

  /**
   * @deprecated Use {@link #FfmpegAudioRenderer(Context)} instead.
   */
  @SuppressWarnings("deprecation") // Calling deprecated constructor.
  @Deprecated
  public FfmpegAudioRenderer() {
    this(/* eventHandler= */ null, /* eventListener= */ null);
  }

  /**
   * Creates a new instance.
   *
   * @param context A context.
   */
  public FfmpegAudioRenderer(Context context) {
    this(context, /* eventHandler= */ null, /* eventListener= */ null);
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioProcessors Optional {@link AudioProcessor}s that will process audio before output.
   * @deprecated Use {@link #FfmpegAudioRenderer(Context, Handler, AudioRendererEventListener,
   *     AudioProcessor...)} instead.
   */
  @SuppressWarnings("deprecation") // Calling deprecated constructor.
  @Deprecated
  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioProcessor... audioProcessors) {
    this(
        eventHandler,
        eventListener,
        new DefaultAudioSink.Builder().setAudioProcessors(audioProcessors).build());
  }

  /**
   * Creates a new instance.
   *
   * @param context A context.
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioProcessors Optional {@link AudioProcessor}s that will process audio before output.
   */
  public FfmpegAudioRenderer(
      Context context,
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioProcessor... audioProcessors) {
    this(
        eventHandler,
        eventListener,
        new DefaultAudioSink.Builder(context).setAudioProcessors(audioProcessors).build());
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   */
  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink) {
    this(eventHandler, eventListener, audioSink, () -> false);
  }

  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink,
      BooleanSupplier preferPcm32ForWideInteger) {
    super(eventHandler, eventListener, audioSink);
    this.preferPcm32ForWideInteger = checkNotNull(preferPcm32ForWideInteger);
  }

  @Override
  public String getName() {
    return TAG;
  }

  @Override
  protected @C.FormatSupport int supportsFormatInternal(Format format) {
    String mimeType = checkNotNull(format.sampleMimeType);
    if (!FfmpegLibrary.isAvailable() || !MimeTypes.isAudio(mimeType)) {
      return C.FORMAT_UNSUPPORTED_TYPE;
    } else if (!FfmpegLibrary.supportsFormat(mimeType)
        || getOutputEncoding(format) == C.ENCODING_INVALID) {
      return C.FORMAT_UNSUPPORTED_SUBTYPE;
    } else if (format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null) {
      return C.FORMAT_UNSUPPORTED_DRM;
    } else {
      return C.FORMAT_HANDLED;
    }
  }

  @Override
  public @AdaptiveSupport int supportsMixedMimeTypeAdaptation() {
    return ADAPTIVE_NOT_SEAMLESS;
  }

  @Override
  protected FfmpegAudioDecoder createDecoder(Format format, @Nullable CryptoConfig cryptoConfig)
      throws FfmpegDecoderException {
    TraceUtil.beginSection("createFfmpegAudioDecoder");
    try {
      int initialInputBufferSize =
          format.maxInputSize != Format.NO_VALUE ? format.maxInputSize : DEFAULT_INPUT_BUFFER_SIZE;
      return new FfmpegAudioDecoder(
          format, NUM_BUFFERS, NUM_BUFFERS, initialInputBufferSize, getOutputEncoding(format));
    } finally {
      TraceUtil.endSection();
    }
  }

  @Override
  protected Format getOutputFormat(FfmpegAudioDecoder decoder) {
    checkNotNull(decoder);
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(decoder.getChannelCount())
        .setSampleRate(decoder.getSampleRate())
        .setPcmEncoding(decoder.getEncoding())
        .build();
  }

  private @C.PcmEncoding int getOutputEncoding(Format format) {
    return selectOutputEncoding(
        format,
        encoding -> getSinkFormatSupport(
            Util.getPcmFormat(encoding, format.channelCount, format.sampleRate)),
        preferPcm32ForWideInteger.getAsBoolean());
  }

  static @C.PcmEncoding int selectOutputEncoding(Format format, IntUnaryOperator sinkSupport) {
    return selectOutputEncoding(format, sinkSupport, /* preferPcm32ForWideInteger= */ false);
  }

  static @C.PcmEncoding int selectOutputEncoding(
      Format format, IntUnaryOperator sinkSupport, boolean preferPcm32ForWideInteger) {
    int sourceBits = FfmpegLibrary.getSourceBitDepth(format);
    if (preferPcm32ForWideInteger
        && sourceBits > 16
        && sinkSupport.applyAsInt(C.ENCODING_PCM_32BIT) == SINK_FORMAT_SUPPORTED_DIRECTLY) {
      return C.ENCODING_PCM_32BIT;
    }
    if (sourceBits > 16 && sourceBits <= 24
        && sinkSupport.applyAsInt(C.ENCODING_PCM_24BIT) == SINK_FORMAT_SUPPORTED_DIRECTLY) {
      return C.ENCODING_PCM_24BIT;
    }
    if (sourceBits > 16
        && sinkSupport.applyAsInt(C.ENCODING_PCM_32BIT) == SINK_FORMAT_SUPPORTED_DIRECTLY) {
      return C.ENCODING_PCM_32BIT;
    }
    int intSupport = sinkSupport.applyAsInt(C.ENCODING_PCM_16BIT);
    if (sourceBits > 0 && sourceBits <= 16 && intSupport == SINK_FORMAT_SUPPORTED_DIRECTLY) {
      return C.ENCODING_PCM_16BIT;
    }
    int floatSupport = sinkSupport.applyAsInt(C.ENCODING_PCM_FLOAT);
    if (intSupport == SINK_FORMAT_UNSUPPORTED) {
      return floatSupport == SINK_FORMAT_UNSUPPORTED ? C.ENCODING_INVALID : C.ENCODING_PCM_FLOAT;
    }
    // AC-3 is always 16-bit. For other formats, prefer float if directly supported.
    return floatSupport == SINK_FORMAT_SUPPORTED_DIRECTLY
            && !MimeTypes.AUDIO_AC3.equals(format.sampleMimeType)
        ? C.ENCODING_PCM_FLOAT
        : C.ENCODING_PCM_16BIT;
  }
}
