package androidx.media3.decoder.ffmpeg;

import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_UNSUPPORTED;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public final class FfmpegMetadataTest {
  @Test
  public void missingAndTruncatedInitializationData() {
    for (String mime : List.of(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_ALAC,
        MimeTypes.AUDIO_VORBIS, MimeTypes.AUDIO_FLAC)) {
      assertNull(FfmpegAudioDecoder.getExtraData(mime, Collections.emptyList()));
      assertNull(FfmpegAudioDecoder.getExtraData(mime, List.of(new byte[0])));
    }
    assertNull(FfmpegAudioDecoder.getExtraData(MimeTypes.AUDIO_ALAC, List.of(new byte[23])));
    assertNull(FfmpegAudioDecoder.getExtraData(MimeTypes.AUDIO_VORBIS, List.of(new byte[] {1})));
    assertNull(FfmpegAudioDecoder.getExtraData(MimeTypes.AUDIO_VORBIS,
        List.of(new byte[1], new byte[65536])));
  }

  @Test
  public void validVorbisInitializationKeepsBothHeaders() {
    assertArrayEquals(new byte[] {0, 1, 1, 0, 0, 0, 2, 5, 7},
        FfmpegAudioDecoder.getExtraData(MimeTypes.AUDIO_VORBIS,
            List.of(new byte[] {1}, new byte[] {5, 7})));
  }

  @Test
  public void flacBitDepthWorksForRawAndFramedStreamInfo() {
    byte[] raw = flacStreamInfo(32);
    byte[] framed = ByteBuffer.allocate(43).putInt(0x664c6143).putInt(0x80000022)
        .put(raw).array();
    assertEquals(32, FfmpegLibrary.getSourceBitDepth(format(MimeTypes.AUDIO_FLAC, raw)));
    Format framedFormat = format(MimeTypes.AUDIO_FLAC, new byte[] {1}, framed);
    assertEquals(32, FfmpegLibrary.getSourceBitDepth(framedFormat));
    assertArrayEquals(raw, FfmpegAudioDecoder.getExtraData(
        MimeTypes.AUDIO_FLAC, framedFormat.initializationData));
    assertEquals(Format.NO_VALUE, FfmpegLibrary.getSourceBitDepth(format(MimeTypes.AUDIO_FLAC,
        ByteBuffer.allocate(41).putInt(0x664c6143).putInt(34).array())));
    assertEquals(Format.NO_VALUE, FfmpegLibrary.getSourceBitDepth(
        format(MimeTypes.AUDIO_FLAC, new byte[34])));
  }

  @Test
  public void alacDepthAndAtomUseTheSameCookie() {
    byte[] cookie = ByteBuffer.allocate(24).putInt(4096).put((byte) 0).put((byte) 32)
        .put((byte) 40).put((byte) 10).put((byte) 14).put((byte) 2)
        .putShort((short) 255).putInt(0).putInt(0).putInt(48000).array();
    Format format = format(MimeTypes.AUDIO_ALAC, cookie);
    assertEquals(32, FfmpegLibrary.getSourceBitDepth(format));
    assertArrayEquals(ByteBuffer.allocate(36).putInt(36).putInt(0x616c6163).putInt(0)
        .put(cookie).array(), FfmpegAudioDecoder.getExtraData(
            MimeTypes.AUDIO_ALAC, format.initializationData));
    assertEquals(Format.NO_VALUE, FfmpegLibrary.getSourceBitDepth(
        format(MimeTypes.AUDIO_ALAC, new byte[6])));
  }

  @Test
  public void apeUsesLocalCookieDepth() {
    for (String mime : List.of("audio/ape", "audio/x-ape")) {
      for (int bits : new int[] {8, 16, 24, 32}) {
        byte[] cookie = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort((short) 3990).putShort((short) 2000).putShort((short) 0)
            .putShort((short) bits).array();
        Format ape = format(mime, cookie);
        assertEquals(bits, FfmpegLibrary.getSourceBitDepth(ape));
        int expected = bits <= 16 ? C.ENCODING_PCM_16BIT : (bits <= 24 ? C.ENCODING_PCM_24BIT : C.ENCODING_PCM_32BIT);
        assertEquals(expected,
            FfmpegAudioRenderer.selectOutputEncoding(ape, encoding -> SINK_FORMAT_SUPPORTED_DIRECTLY));
        assertArrayEquals(cookie, FfmpegAudioDecoder.getExtraData(mime, ape.initializationData));
        assertEquals(Format.NO_VALUE, FfmpegLibrary.getSourceBitDepth(
            format(mime, Arrays.copyOf(cookie, 6))));
        cookie[7] = 1;
        assertEquals(Format.NO_VALUE, FfmpegLibrary.getSourceBitDepth(format(mime, cookie)));
      }
    }
  }

  @Test
  public void preferPcm32OutputsDirectS32For24BitSourcesWhenSupported() {
    Format flac24 = format(MimeTypes.AUDIO_FLAC, flacStreamInfo(24));
    assertEquals(C.ENCODING_PCM_32BIT,
        FfmpegAudioRenderer.selectOutputEncoding(flac24, encoding -> SINK_FORMAT_SUPPORTED_DIRECTLY, true));
    assertEquals(C.ENCODING_PCM_24BIT,
        FfmpegAudioRenderer.selectOutputEncoding(flac24,
            encoding -> encoding == C.ENCODING_PCM_32BIT ? SINK_FORMAT_UNSUPPORTED : SINK_FORMAT_SUPPORTED_DIRECTLY,
            true));
    Format flac16 = format(MimeTypes.AUDIO_FLAC, flacStreamInfo(16));
    assertEquals(C.ENCODING_PCM_16BIT,
        FfmpegAudioRenderer.selectOutputEncoding(flac16, encoding -> SINK_FORMAT_SUPPORTED_DIRECTLY, true));
  }

  @Test
  public void wavPackUsesSecondHeaderForIntegerDepthButPassesOnlyVersionToNative() {
    byte[] version = {0x10, 0x04};
    for (String mime : List.of("audio/wavpack", "audio/x-wavpack")) {
      int[] flags = {1, 2 | (4 << 13), 2, 3};
      int[] expectedDepths = {16, 20, 24, 32};
      int[] expectedEncodings = {
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT
      };
      for (int i = 0; i < flags.length; i++) {
        Format wavPack = format(mime, version, wavPackBlockHeader(flags[i]));
        assertEquals(expectedDepths[i], FfmpegLibrary.getSourceBitDepth(wavPack));
        assertEquals(expectedEncodings[i], FfmpegAudioRenderer.selectOutputEncoding(
            wavPack, encoding -> SINK_FORMAT_SUPPORTED_DIRECTLY));
        assertArrayEquals(version, FfmpegAudioDecoder.getExtraData(mime, wavPack.initializationData));
      }
    }
  }

  @Test
  public void wavPackWithoutKnownIntegerDepthRetainsLegacyOutput() {
    byte[] version = {0x10, 0x04};
    String mime = "audio/x-wavpack";
    for (Format wavPack : List.of(format(mime, version), format(mime, version, new byte[32]),
        format(mime, version, Arrays.copyOf(wavPackBlockHeader(2), 31)),
        format(mime, version, wavPackBlockHeader(3 | 0x80)), // float
        format(mime, version, wavPackBlockHeader(2 | 0x08)), // hybrid
        format(mime, version, wavPackBlockHeader(Integer.MIN_VALUE)))) { // DSD
      assertEquals(Format.NO_VALUE, FfmpegLibrary.getSourceBitDepth(wavPack));
      assertEquals(C.ENCODING_PCM_FLOAT, FfmpegAudioRenderer.selectOutputEncoding(
          wavPack, encoding -> SINK_FORMAT_SUPPORTED_DIRECTLY));
      assertEquals(C.ENCODING_PCM_16BIT, FfmpegAudioRenderer.selectOutputEncoding(wavPack, encoding ->
          encoding == C.ENCODING_PCM_FLOAT ? SINK_FORMAT_UNSUPPORTED : SINK_FORMAT_SUPPORTED_DIRECTLY));
    }
  }

  @Test
  public void packed24RequiresDirectSupportAndFallsBackToS32ThenLegacy() {
    for (int bits : new int[] {17, 20, 24}) {
      Format flac = format(MimeTypes.AUDIO_FLAC, flacStreamInfo(bits));
      assertEquals(C.ENCODING_PCM_24BIT, FfmpegAudioRenderer.selectOutputEncoding(flac, encoding -> {
        assertEquals(C.ENCODING_PCM_24BIT, encoding);
        return SINK_FORMAT_SUPPORTED_DIRECTLY;
      }));
      assertEquals(C.ENCODING_PCM_32BIT, FfmpegAudioRenderer.selectOutputEncoding(flac, encoding ->
          encoding == C.ENCODING_PCM_24BIT
              ? SINK_FORMAT_SUPPORTED_WITH_TRANSCODING : SINK_FORMAT_SUPPORTED_DIRECTLY));
      assertEquals(C.ENCODING_PCM_FLOAT, FfmpegAudioRenderer.selectOutputEncoding(flac, encoding ->
          encoding == C.ENCODING_PCM_FLOAT ? SINK_FORMAT_SUPPORTED_DIRECTLY : SINK_FORMAT_UNSUPPORTED));
      assertEquals(C.ENCODING_PCM_16BIT, FfmpegAudioRenderer.selectOutputEncoding(flac, encoding ->
          encoding == C.ENCODING_PCM_16BIT ? SINK_FORMAT_SUPPORTED_DIRECTLY : SINK_FORMAT_UNSUPPORTED));
      assertEquals(C.ENCODING_INVALID, FfmpegAudioRenderer.selectOutputEncoding(flac, encoding ->
          encoding == C.ENCODING_PCM_24BIT
              ? SINK_FORMAT_SUPPORTED_WITH_TRANSCODING : SINK_FORMAT_UNSUPPORTED));
    }
  }

  @Test
  public void nativeS32OutputRequiresDirectSinkSupport() {
    Format flac = format(MimeTypes.AUDIO_FLAC, flacStreamInfo(32));
    assertEquals(C.ENCODING_PCM_32BIT,
        FfmpegAudioRenderer.selectOutputEncoding(flac, encoding ->
            encoding == C.ENCODING_PCM_32BIT ? SINK_FORMAT_SUPPORTED_DIRECTLY : SINK_FORMAT_UNSUPPORTED));
    assertEquals(C.ENCODING_PCM_FLOAT,
        FfmpegAudioRenderer.selectOutputEncoding(flac, encoding ->
            encoding == C.ENCODING_PCM_32BIT ? SINK_FORMAT_SUPPORTED_WITH_TRANSCODING : SINK_FORMAT_SUPPORTED_DIRECTLY));
    assertEquals(C.ENCODING_PCM_16BIT,
        FfmpegAudioRenderer.selectOutputEncoding(flac, encoding ->
            encoding == C.ENCODING_PCM_16BIT ? SINK_FORMAT_SUPPORTED_DIRECTLY : SINK_FORMAT_UNSUPPORTED));
    assertEquals(C.ENCODING_INVALID,
        FfmpegAudioRenderer.selectOutputEncoding(flac, encoding -> SINK_FORMAT_UNSUPPORTED));
    Format cdFlac = format(MimeTypes.AUDIO_FLAC, flacStreamInfo(16));
    assertEquals(C.ENCODING_PCM_16BIT, FfmpegAudioRenderer.selectOutputEncoding(cdFlac, encoding -> {
      assertEquals(C.ENCODING_PCM_16BIT, encoding);
      return SINK_FORMAT_SUPPORTED_DIRECTLY;
    }));
    assertEquals(C.ENCODING_PCM_FLOAT, FfmpegAudioRenderer.selectOutputEncoding(cdFlac, encoding ->
        encoding == C.ENCODING_PCM_FLOAT ? SINK_FORMAT_SUPPORTED_DIRECTLY : SINK_FORMAT_UNSUPPORTED));
    assertEquals(C.ENCODING_PCM_16BIT, FfmpegAudioRenderer.selectOutputEncoding(
        format(MimeTypes.AUDIO_AC3), encoding -> SINK_FORMAT_SUPPORTED_DIRECTLY));
  }

  @Test
  public void packsS32InPlaceWithoutWritingPastThePackedSamples() {
    byte[] input = {0x67, 0x45, 0x23, 0x01, (byte) 0x99, (byte) 0xba, (byte) 0xdc, (byte) 0xfe,
        0x01, 0x00, 0x00, (byte) 0x80, 0x55};
    for (ByteOrder order : List.of(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
      ByteBuffer direct = ByteBuffer.allocateDirect(input.length).order(order);
      direct.put(input).flip();
      int size = FfmpegAudioDecoder.packS32ToPcm24(direct, 12);
      assertEquals(9, size);
      assertEquals(0, direct.position());
      byte[] output = new byte[input.length];
      direct.get(output);
      assertArrayEquals(new byte[] {0x45, 0x23, 0x01, (byte) 0xba, (byte) 0xdc, (byte) 0xfe,
          0x00, 0x00, (byte) 0x80, 0x00, 0x00, (byte) 0x80, 0x55}, output);
    }
  }

  private static byte[] wavPackBlockHeader(int flags) {
    return ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(0x6b707677).putInt(24).putShort((short) 0x410)
        .putShort((short) 0).putInt(3).putInt(0).putInt(3)
        .putInt(flags | 0x1800 | (10 << 23)).putInt(0).array();
  }

  private static Format format(String mime, byte[]... initializationData) {
    return new Format.Builder().setSampleMimeType(mime)
        .setInitializationData(List.of(initializationData)).build();
  }

  private static byte[] flacStreamInfo(int bits) {
    byte[] streamInfo = new byte[34];
    ByteBuffer.wrap(streamInfo).putInt(10, (48000 << 12) | (1 << 9) | ((bits - 1) << 4));
    return streamInfo;
  }
}
