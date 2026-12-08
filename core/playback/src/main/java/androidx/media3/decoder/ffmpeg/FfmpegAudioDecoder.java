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

import static com.google.common.base.Preconditions.checkNotNull;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoder;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import com.amplayer.navidrome.core.mediacontainer.WavPackBlockReader;
import java.nio.ByteBuffer;
import java.util.List;

/** FFmpeg audio decoder. */
@UnstableApi
public final class FfmpegAudioDecoder
    extends SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FfmpegDecoderException> {

  private static final int INITIAL_OUTPUT_BUFFER_SIZE_16BIT = 65535;
  private static final int INITIAL_OUTPUT_BUFFER_SIZE_32BIT = INITIAL_OUTPUT_BUFFER_SIZE_16BIT * 2;

  private static final int AUDIO_DECODER_ERROR_INVALID_DATA = -1;
  private static final int AUDIO_DECODER_ERROR_OTHER = -2;

  // FLAC parsing constants
  private static final byte[] flacStreamMarker = {'f', 'L', 'a', 'C'};
  private static final int FLAC_METADATA_TYPE_STREAM_INFO = 0;
  private static final int FLAC_METADATA_BLOCK_HEADER_SIZE = 4;
  private static final int FLAC_STREAM_INFO_DATA_SIZE = 34;
  private static final int ALAC_MAGIC_COOKIE_SIZE = 24;
  private static final int ALAC_BIT_DEPTH_OFFSET = 5;

  private final String codecName;
  @Nullable private final byte[] extraData;
  private final @C.PcmEncoding int encoding;
  private int outputBufferSize;

  private long nativeContext; // May be reassigned on resetting the codec.
  private boolean hasOutputFormat;
  private volatile int channelCount;
  private volatile int sampleRate;

  public FfmpegAudioDecoder(
      Format format,
      int numInputBuffers,
      int numOutputBuffers,
      int initialInputBufferSize,
      boolean outputFloat)
      throws FfmpegDecoderException {
    this(
        format,
        numInputBuffers,
        numOutputBuffers,
        initialInputBufferSize,
        outputFloat ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT);
  }

  FfmpegAudioDecoder(
      Format format,
      int numInputBuffers,
      int numOutputBuffers,
      int initialInputBufferSize,
      @C.PcmEncoding int encoding)
      throws FfmpegDecoderException {
    super(new DecoderInputBuffer[numInputBuffers], new SimpleDecoderOutputBuffer[numOutputBuffers]);
    boolean initialized = false;
    try {
      if (!FfmpegLibrary.isAvailable()) {
        throw new FfmpegDecoderException("Failed to load decoder native libraries.");
      }
      checkNotNull(format.sampleMimeType);
      codecName = checkNotNull(FfmpegLibrary.getCodecName(format.sampleMimeType));
      extraData = getExtraData(format.sampleMimeType, format.initializationData);
      this.encoding = encoding;
      outputBufferSize =
          encoding == C.ENCODING_PCM_16BIT
              ? INITIAL_OUTPUT_BUFFER_SIZE_16BIT
              : INITIAL_OUTPUT_BUFFER_SIZE_32BIT;
      boolean outputS32 = encoding == C.ENCODING_PCM_24BIT || encoding == C.ENCODING_PCM_32BIT;
      nativeContext =
          outputS32
              ? ffmpegInitializeS32(codecName, extraData, format.sampleRate, format.channelCount)
              : ffmpegInitialize(
                  codecName,
                  extraData,
                  encoding == C.ENCODING_PCM_FLOAT,
                  format.sampleRate,
                  format.channelCount);
      if (nativeContext == 0) {
        throw new FfmpegDecoderException("Initialization failed.");
      }
      setInitialInputBufferSize(initialInputBufferSize);
      initialized = true;
    } finally {
      if (!initialized) {
        release();
      }
    }
  }

  @Override
  public String getName() {
    return "ffmpeg" + FfmpegLibrary.getVersion() + "-" + codecName;
  }

  @Override
  protected DecoderInputBuffer createInputBuffer() {
    return new DecoderInputBuffer(
        DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT,
        FfmpegLibrary.getInputBufferPaddingSize());
  }

  @Override
  protected SimpleDecoderOutputBuffer createOutputBuffer() {
    return new SimpleDecoderOutputBuffer(this::releaseOutputBuffer);
  }

  @Override
  protected FfmpegDecoderException createUnexpectedDecodeException(Throwable error) {
    return new FfmpegDecoderException("Unexpected decode error", error);
  }

  @Override
  @Nullable
  protected FfmpegDecoderException decode(
      DecoderInputBuffer inputBuffer, SimpleDecoderOutputBuffer outputBuffer, boolean reset) {
    if (reset) {
      nativeContext = ffmpegReset(nativeContext, extraData);
      if (nativeContext == 0) {
        return new FfmpegDecoderException("Error resetting (see logcat).");
      }
    }
    ByteBuffer inputData = Util.castNonNull(inputBuffer.data);
    int inputSize = inputData.limit();
    ByteBuffer outputData = outputBuffer.init(inputBuffer.timeUs, outputBufferSize);
    int result =
        ffmpegDecode(
            nativeContext, inputData, inputSize, outputBuffer, outputData, outputBufferSize);
    if (result == AUDIO_DECODER_ERROR_OTHER) {
      return new FfmpegDecoderException("Error decoding (see logcat).");
    } else if (result == AUDIO_DECODER_ERROR_INVALID_DATA) {
      // Treat invalid data errors as non-fatal to match the behavior of MediaCodec. No output will
      // be produced for this buffer, so mark it as skipped to ensure that the audio sink's
      // position is reset when more audio is produced.
      outputBuffer.shouldBeSkipped = true;
      return null;
    } else if (result == 0) {
      // There's no need to output empty buffers.
      outputBuffer.shouldBeSkipped = true;
      return null;
    }
    if (!hasOutputFormat) {
      channelCount = ffmpegGetChannelCount(nativeContext);
      sampleRate = ffmpegGetSampleRate(nativeContext);
      if (sampleRate == 0 && "alac".equals(codecName)) {
        checkNotNull(extraData);
        // ALAC decoder did not set the sample rate in earlier versions of FFmpeg. See
        // https://trac.ffmpeg.org/ticket/6096.
        ParsableByteArray parsableExtraData = new ParsableByteArray(extraData);
        parsableExtraData.setPosition(extraData.length - 4);
        sampleRate = parsableExtraData.readUnsignedIntToInt();
      }
      hasOutputFormat = true;
    }
    // Get a new reference to the output ByteBuffer in case the native decode method reallocated the
    // buffer to grow its size.
    outputData = checkNotNull(outputBuffer.data);
    if (encoding == C.ENCODING_PCM_24BIT) {
      if (result > outputData.capacity() || result % Integer.BYTES != 0
          || channelCount <= 0 || (result / Integer.BYTES) % channelCount != 0) {
        return new FfmpegDecoderException("Invalid S32 output size for packed PCM24.");
      }
      outputData.limit(result);
      result = packS32ToPcm24(outputData, result);
    }
    outputData.position(0);
    outputData.limit(result);
    return null;
  }

  /** Compacts little-endian S32 from index zero, returning the packed PCM24 byte count. */
  static int packS32ToPcm24(ByteBuffer data, int s32Bytes) {
    int write = 0;
    for (int read = 0; read < s32Bytes; read += Integer.BYTES, write += 3) {
      // Drop the low byte of left-aligned S32. Each write ends before the next unread sample.
      data.put(write, data.get(read + 1));
      data.putShort(write + 1, data.getShort(read + 2));
    }
    return write;
  }

  // Called from native code
  @SuppressWarnings("unused")
  private ByteBuffer growOutputBuffer(SimpleDecoderOutputBuffer outputBuffer, int requiredSize) {
    // Use it for new buffer so that hopefully we won't need to reallocate again
    outputBufferSize = requiredSize;
    return outputBuffer.grow(requiredSize);
  }

  @Override
  public void release() {
    super.release();
    if (nativeContext != 0) {
      ffmpegRelease(nativeContext);
      nativeContext = 0;
    }
  }

  /** Returns the channel count of output audio. */
  public int getChannelCount() {
    return channelCount;
  }

  /** Returns the sample rate of output audio. */
  public int getSampleRate() {
    return sampleRate;
  }

  /** Returns the encoding of output audio. */
  public @C.PcmEncoding int getEncoding() {
    return encoding;
  }

  /**
   * Returns FFmpeg-compatible codec-specific initialization data ("extra data"), or {@code null} if
   * not required.
   */
  @Nullable
  static byte[] getExtraData(String mimeType, List<byte[]> initializationData) {
    switch (mimeType) {
      case MimeTypes.AUDIO_AAC:
      case MimeTypes.AUDIO_OPUS:
        return getFirstNonEmptyEntry(initializationData);
      case MimeTypes.AUDIO_ALAC:
        return getAlacExtraData(initializationData);
      case MimeTypes.AUDIO_VORBIS:
        return getVorbisExtraData(initializationData);
      case MimeTypes.AUDIO_FLAC:
        return getFlacExtraData(initializationData);
      case "audio/wavpack":
      case "audio/x-wavpack":
      case "audio/ape":
      case "audio/x-ape":
        return getFirstNonEmptyEntry(initializationData);
      default:
        // Other codecs do not require extra data.
        return null;
    }
  }

  static int getSourceBitDepth(Format format) {
    if (MimeTypes.AUDIO_FLAC.equals(format.sampleMimeType)) {
      for (byte[] entry : format.initializationData) {
        int offset = getFlacStreamInfoOffset(entry);
        if (offset >= 0) {
          // The 5-bit depth-minus-one field follows the 20-bit rate and 3-bit channel count.
          int sampleRate =
              ((entry[offset + 10] & 0xFF) << 12)
                  | ((entry[offset + 11] & 0xFF) << 4)
                  | ((entry[offset + 12] & 0xF0) >> 4);
          int bits = (((entry[offset + 12] & 1) << 4) | ((entry[offset + 13] & 0xF0) >> 4)) + 1;
          if (sampleRate > 0 && bits >= 4) {
            return bits;
          }
        }
      }
    } else if (MimeTypes.AUDIO_ALAC.equals(format.sampleMimeType)) {
      byte[] cookie = getFirstNonEmptyEntry(format.initializationData);
      if (cookie != null && cookie.length >= ALAC_MAGIC_COOKIE_SIZE) {
        int bits = cookie[ALAC_BIT_DEPTH_OFFSET] & 0xFF;
        if (bits == 16 || bits == 20 || bits == 24 || bits == 32) {
          return bits;
        }
      }
    } else if ("audio/ape".equals(format.sampleMimeType)
        || "audio/x-ape".equals(format.sampleMimeType)) {
      byte[] cookie = getFirstNonEmptyEntry(format.initializationData);
      if (cookie != null && cookie.length == 8) {
        // The local extractor appends a little-endian depth to FFmpeg's six-byte APE config.
        int bits = (cookie[6] & 0xFF) | ((cookie[7] & 0xFF) << 8);
        if (bits == 8 || bits == 16 || bits == 24 || bits == 32) {
          return bits;
        }
      }
    } else if (("audio/wavpack".equals(format.sampleMimeType)
            || "audio/x-wavpack".equals(format.sampleMimeType))
        && format.initializationData.size() >= 2
        && format.initializationData.get(0).length == 2) {
      // Only the version cookie (entry zero) is passed to JNI.
      byte[] block = format.initializationData.get(1);
      if (block.length == WavPackBlockReader.HEADER_SIZE) {
        WavPackBlockReader.Header header = WavPackBlockReader.INSTANCE.readHeader(block);
        if (header != null) {
          Integer bits = header.getIntegerBitDepth();
          if (bits != null) {
            return bits;
          }
        }
      }
    }
    return Format.NO_VALUE;
  }

  @Nullable
  private static byte[] getFirstNonEmptyEntry(List<byte[]> initializationData) {
    return initializationData.isEmpty() || initializationData.get(0).length == 0
        ? null
        : initializationData.get(0);
  }

  @Nullable
  private static byte[] getAlacExtraData(List<byte[]> initializationData) {
    // FFmpeg's ALAC decoder expects an ALAC atom, which contains the ALAC "magic cookie", as extra
    // data. Media3's initializationData[0] starts with the 24-byte ALACSpecificConfig.
    byte[] magicCookie = getFirstNonEmptyEntry(initializationData);
    if (magicCookie == null
        || magicCookie.length < ALAC_MAGIC_COOKIE_SIZE
        || magicCookie.length > Integer.MAX_VALUE - 12) {
      return null;
    }
    int alacAtomLength = 12 + magicCookie.length;
    ByteBuffer alacAtom = ByteBuffer.allocate(alacAtomLength);
    alacAtom.putInt(alacAtomLength);
    alacAtom.putInt(0x616c6163); // type=alac
    alacAtom.putInt(0); // version=0, flags=0
    alacAtom.put(magicCookie);
    return alacAtom.array();
  }

  @Nullable
  private static byte[] getVorbisExtraData(List<byte[]> initializationData) {
    if (initializationData.size() < 2) {
      return null;
    }
    byte[] header0 = initializationData.get(0);
    byte[] header1 = initializationData.get(1);
    // This extradata representation has a 16-bit length field per header.
    if (header0.length == 0 || header0.length > 0xFFFF
        || header1.length == 0 || header1.length > 0xFFFF) {
      return null;
    }
    byte[] extraData = new byte[header0.length + header1.length + 6];
    extraData[0] = (byte) (header0.length >> 8);
    extraData[1] = (byte) (header0.length & 0xFF);
    System.arraycopy(header0, 0, extraData, 2, header0.length);
    extraData[header0.length + 2] = 0;
    extraData[header0.length + 3] = 0;
    extraData[header0.length + 4] = (byte) (header1.length >> 8);
    extraData[header0.length + 5] = (byte) (header1.length & 0xFF);
    System.arraycopy(header1, 0, extraData, header0.length + 6, header1.length);
    return extraData;
  }

  @Nullable
  private static byte[] getFlacExtraData(List<byte[]> initializationData) {
    for (int i = 0; i < initializationData.size(); i++) {
      byte[] entry = initializationData.get(i);
      int offset = getFlacStreamInfoOffset(entry);
      if (offset >= 0) {
        byte[] streamInfo = new byte[FLAC_STREAM_INFO_DATA_SIZE];
        System.arraycopy(entry, offset, streamInfo, 0, FLAC_STREAM_INFO_DATA_SIZE);
        return streamInfo;
      }
    }
    return null;
  }

  private static int getFlacStreamInfoOffset(byte[] data) {
    int offset = arrayStartsWith(data, flacStreamMarker) ? flacStreamMarker.length : 0;
    if (data.length - offset == FLAC_STREAM_INFO_DATA_SIZE) {
      return offset;
    }

    if (data.length - offset >= FLAC_METADATA_BLOCK_HEADER_SIZE + FLAC_STREAM_INFO_DATA_SIZE) {
      int type = data[offset] & 0x7F;
      int length =
          ((data[offset + 1] & 0xFF) << 16)
              | ((data[offset + 2] & 0xFF) << 8)
              | (data[offset + 3] & 0xFF);
      if (type == FLAC_METADATA_TYPE_STREAM_INFO && length == FLAC_STREAM_INFO_DATA_SIZE) {
        return offset + FLAC_METADATA_BLOCK_HEADER_SIZE;
      }
    }
    return -1;
  }

  private static boolean arrayStartsWith(byte[] data, byte[] prefix) {
    if (data.length < prefix.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if (data[i] != prefix[i]) {
        return false;
      }
    }
    return true;
  }

  private native long ffmpegInitialize(
      String codecName,
      @Nullable byte[] extraData,
      boolean outputFloat,
      int rawSampleRate,
      int rawChannelCount);

  private native long ffmpegInitializeS32(
      String codecName, @Nullable byte[] extraData, int rawSampleRate, int rawChannelCount);

  private native int ffmpegDecode(
      long context,
      ByteBuffer inputData,
      int inputSize,
      SimpleDecoderOutputBuffer decoderOutputBuffer,
      ByteBuffer outputData,
      int outputSize);

  private native int ffmpegGetChannelCount(long context);

  private native int ffmpegGetSampleRate(long context);

  private native long ffmpegReset(long context, @Nullable byte[] extraData);

  private native void ffmpegRelease(long context);
}
