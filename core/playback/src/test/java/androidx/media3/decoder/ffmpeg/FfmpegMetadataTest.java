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
  public void highDepthIntegerOutputRequiresDirectSinkSupport() {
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
