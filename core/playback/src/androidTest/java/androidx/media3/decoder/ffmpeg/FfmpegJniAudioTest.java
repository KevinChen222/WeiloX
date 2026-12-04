package androidx.media3.decoder.ffmpeg;

import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY;
import static androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_UNSUPPORTED;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.function.IntUnaryOperator;
import org.junit.Test;

public final class FfmpegJniAudioTest {
  private static final int SAMPLE_RATE = 48000;
  private static final int[] EXACT_PCM = {
    0x01234567, -0x01234567, 0x01020305, Integer.MIN_VALUE + 1, Integer.MAX_VALUE - 1, 0x40000003
  };
  // STREAMINFO and one stereo FLAC frame encoded from EXACT_PCM at 32 bits.
  private static final String FLAC_STREAM_INFO = "EgASAAAAJAAAJAu4A/AAAAADdAwDAavx11VUUj1ZbkyIXA==";
  private static final String FLAC_FRAME = "//hqjgACXwIBI0VnAQIDBX////4CASNFZyBAgMEH////YJ7P";
  // The same stereo samples truncated to 16 or 24 bits and encoded with ffmpeg.
  private static final String FLAC16_STREAM_INFO = "EgASAAAAGAAAGAu4AvAAAAADXbbyxunlMx6ZhHurIw30uQ==";
  private static final String FLAC16_FRAME = "//hqiAACIgIBIwECf/8CASOgQIf/4EXz";
  private static final String FLAC24_STREAM_INFO = "EgASAAAAHgAAHgu4A3AAAAADfKsTdmPefbvpYpFhaudfUg==";
  private static final String FLAC24_FRAME = "//hqjAACiQIBI0UBAgN///8CASNFoECAx///4E+9";
  // WavPack CLI 5.6.0 encoded the 24-bit WAV as 24 stored bits (header flags 0x155c1832).
  private static final String WAVPACK24_BLOCK =
      "d3Zwa5wAAAAQBAAAAwAAAAAAAAADAAAAMhhcFc6EE/5oAndhdgAhFlJJRkY2AAAAV0FWRWZtdCAQAAAAAQACAIC7AAAAZQQABgAYAGRhdGESAAAAQgNXV0dWSAADBAEAAQAAAAEABAQR6Xfo/RWTFgUGCRzXFugVkhueFkcVZQIAAAAAKgCKCgAAVkIFAACAosj/2AXE94/Z9XAy/P8vAq0lSHA=";
  // FFmpeg encoded the full 32-bit PCM and the separate float fixture.
  private static final String WAVPACK32_BLOCK =
      "d3Zwa3oAAAAQBAAAAwAAAAAAAAADAAAAMxlcBc6EE/4CAVdWAwIBAAEABAQR6Xfo/RWTFgUG6AToBOgE6AQABFIECQIIAAAAihQAAP///v/PSCj///3//7sjBvT/7///b7nh///v//93G8D5//f//w/fDwiMBQAAVLiKDmeZBQH+Aw==";
  private static final String WAVPACK_FLOAT_BLOCK =
      "d3Zwa0oAAAAQBAAAAwAAAAAAAAADAAAAsxgQBfX8//8CAVdWAwIBAAEABAQAAgABAAAAAAUG6AToBFIE6AQABFIECAIAFH9/igMAAP/8/3zjBw==";
  // The same 24-bit integer samples encoded with JMAC 1.74, with the local extractor's
  // eight-byte cookie and packet prefix (block count and skip).
  private static final String APE24_COOKIE = "lg/QBwAAGAA=";
  private static final String APE24_PACKET =
      "AwAAAAAAAADnznAhAP//AItGAgDsHRMA3e0A4g1Loic/Nj4E4wcalJbgq4ZqsBAAAAAATgAAAAA=";
  // Two 48 kHz stereo MP3 frames cut from a generated sine wave with bit reservoir disabled.
  private static final byte[][] MP3_FRAMES = {
    decodeBase64("//sUZAAAAGAGV60MAA4AAA0goAABA/gzUBmhAAAAADSDAAAAAQADu7uegABgYGH7cJh2njuvQNTwqEM4xBRUQyChFD0asfR8CifCiLhU7lUxBTUUzLjEwMAAAAAAAAAA"),
    decodeBase64("//sUZAAP8HMGUwdkAAoAAA0g4AABA0AhLgx3RCgAADSAAAAE/948lS+jfnPIUvczKeS1aCA24KHijAqLJhN8py+JkyqWBMVY9CZ68smIKaimZcYmBgAAAAAAAAAAAAAA")
  };

  @Test
  public void flacS32PreservesLowBitsAcrossReset() throws Exception {
    Format format = format(MimeTypes.AUDIO_FLAC, 2, decodeBase64(FLAC_STREAM_INFO));
    byte[] frame = decodeBase64(FLAC_FRAME);
    FfmpegAudioDecoder decoder = new FfmpegAudioDecoder(format, 2, 2, 64, C.ENCODING_PCM_32BIT);
    try {
      assertArrayEquals(exactPcmBytes(), decode(decoder, frame));
      assertEquals(C.ENCODING_PCM_32BIT, decoder.getEncoding());
      assertEquals(2, decoder.getChannelCount());
      assertEquals(SAMPLE_RATE, decoder.getSampleRate());
      decoder.flush();
      assertArrayEquals(exactPcmBytes(), decode(decoder, frame));
    } finally {
      decoder.release();
    }
  }

  @Test
  public void flacS16UsesTwoBytesPerSample() throws Exception {
    assertDecodedPcm(format(MimeTypes.AUDIO_FLAC, 2, decodeBase64(FLAC16_STREAM_INFO)),
        decodeBase64(FLAC16_FRAME), C.ENCODING_PCM_16BIT, expectedPcmBytes(2, 2, EXACT_PCM.length));
  }

  @Test
  public void flacPacked24AndS32FallbackHaveExactBytesAcrossReset() throws Exception {
    Format format = format(MimeTypes.AUDIO_FLAC, 2, decodeBase64(FLAC24_STREAM_INFO));
    byte[] frame = decodeBase64(FLAC24_FRAME);
    assertDecodedPcm(format, frame, C.ENCODING_PCM_24BIT, expectedPcmBytes(3, 3, EXACT_PCM.length));
    assertDecodedPcm(format, frame, C.ENCODING_PCM_32BIT, expectedPcmBytes(3, 4, EXACT_PCM.length),
        encoding -> encoding == C.ENCODING_PCM_24BIT
            ? SINK_FORMAT_UNSUPPORTED : SINK_FORMAT_SUPPORTED_DIRECTLY);
  }

  @Test
  public void alacS32PreservesPlanarIntegerLowBits() throws Exception {
    assertDecodedPcm(monoAlac(32, EXACT_PCM.length), alacFrame(32, EXACT_PCM.length),
        C.ENCODING_PCM_32BIT, exactPcmBytes());
  }

  @Test
  public void alacPacked24CompactsOddMonoSampleCountAfterNativeGrowth() throws Exception {
    // The S32 staging size exceeds the initial capacity of 131070 bytes.
    int samples = 32769;
    assertDecodedPcm(monoAlac(24, samples), alacFrame(24, samples),
        C.ENCODING_PCM_24BIT, expectedPcmBytes(3, 3, samples));
  }

  @Test
  public void apePacked24PreservesSignedStereoSamples() throws Exception {
    assertDecodedPcm(format("audio/ape", 2, decodeBase64(APE24_COOKIE)), decodeBase64(APE24_PACKET),
        C.ENCODING_PCM_24BIT, expectedPcmBytes(3, 3, EXACT_PCM.length));
  }

  @Test
  public void wavPackIntegerUsesPacked24OrS32AccordingToSourceDepth() throws Exception {
    byte[] packed24 = decodeBase64(WAVPACK24_BLOCK);
    Format format24 = wavPackFormat(packed24);
    assertEquals(24, FfmpegLibrary.getSourceBitDepth(format24));
    assertDecodedPcm(format24, packed24,
        C.ENCODING_PCM_24BIT, expectedPcmBytes(3, 3, EXACT_PCM.length));
    byte[] s32 = decodeBase64(WAVPACK32_BLOCK);
    Format format32 = wavPackFormat(s32);
    assertEquals(32, FfmpegLibrary.getSourceBitDepth(format32));
    assertDecodedPcm(format32, s32, C.ENCODING_PCM_32BIT, exactPcmBytes());
  }

  @Test
  public void wavPackFloatKeepsFloatOutputWithWideIntegerSupport() throws Exception {
    byte[] block = decodeBase64(WAVPACK_FLOAT_BLOCK);
    ByteBuffer expected = ByteBuffer.allocate(6 * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    for (float sample : new float[] {0.125f, -0.375f, 0f, -1f, 0.75f, 0.5f}) {
      expected.putFloat(sample);
    }
    assertDecodedPcm(wavPackFormat(block), block, C.ENCODING_PCM_FLOAT, expected.array());
  }

  @Test
  public void multipleFramesInOnePacketAppendAcrossGrowth() throws Exception {
    for (boolean outputFloat : new boolean[] {false, true}) {
      Format format = format(MimeTypes.AUDIO_MPEG, 2, null);
      FfmpegAudioDecoder separate = new FfmpegAudioDecoder(format, 2, 2, 64, outputFloat);
      FfmpegAudioDecoder together = new FfmpegAudioDecoder(format, 2, 2, 64, outputFloat);
      int frameBytes = 1152 * 2 * (outputFloat ? Float.BYTES : Short.BYTES);
      try {
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        for (int i = 0; i < 18; i++) {
          byte[] frame = MP3_FRAMES[i % MP3_FRAMES.length];
          byte[] pcm = decode(separate, frame);
          assertEquals(frameBytes, pcm.length);
          expected.write(pcm);
          packet.write(frame);
        }
        boolean hasNonZeroPcm = false;
        byte[] expectedPcm = expected.toByteArray();
        for (byte value : expectedPcm) {
          hasNonZeroPcm |= value != 0;
        }
        assertTrue(hasNonZeroPcm);
        // The packet exceeds the initial PCM buffer and forces repeated growth in both encodings.
        assertArrayEquals(expectedPcm, decode(together, packet.toByteArray()));
      } finally {
        separate.release();
        together.release();
      }
    }
  }

  @Test
  public void missingRequiredInitDataRaisesDecoderException() throws Exception {
    assertTrue(FfmpegLibrary.isAvailable());
    try {
      new FfmpegAudioDecoder(format(MimeTypes.AUDIO_ALAC, 1, null), 2, 2, 64, false).release();
      fail("Expected ALAC initialization to fail without a magic cookie");
    } catch (FfmpegDecoderException expected) {
      assertEquals("Initialization failed.", expected.getMessage());
    }
  }

  private static byte[] decode(FfmpegAudioDecoder decoder, byte[] packet) throws Exception {
    DecoderInputBuffer input = decoder.dequeueInputBuffer();
    assertNotNull(input);
    input.ensureSpaceForWrite(packet.length);
    input.data.put(packet);
    input.flip();
    decoder.queueInputBuffer(input);
    long deadline = System.nanoTime() + 5_000_000_000L;
    while (System.nanoTime() < deadline) {
      SimpleDecoderOutputBuffer output = decoder.dequeueOutputBuffer();
      if (output != null) {
        try {
          assertNotNull(output.data);
          assertEquals(0, output.data.position());
          byte[] pcm = new byte[output.data.remaining()];
          output.data.get(pcm);
          return pcm;
        } finally {
          output.release();
        }
      }
      Thread.sleep(1);
    }
    throw new AssertionError("Timed out waiting for FFmpeg PCM output");
  }

  private static Format format(String mime, int channels, byte[] metadata) {
    return new Format.Builder().setSampleMimeType(mime).setChannelCount(channels)
        .setSampleRate(SAMPLE_RATE).setInitializationData(metadata == null
            ? Collections.emptyList() : Collections.singletonList(metadata)).build();
  }

  private static void assertDecodedPcm(
      Format format, byte[] packet, int encoding, byte[] expected) throws Exception {
    assertDecodedPcm(format, packet, encoding, expected, pcm -> SINK_FORMAT_SUPPORTED_DIRECTLY);
  }

  private static void assertDecodedPcm(
      Format format, byte[] packet, int encoding, byte[] expected, IntUnaryOperator sinkSupport)
      throws Exception {
    int selected = FfmpegAudioRenderer.selectOutputEncoding(format, sinkSupport);
    assertEquals(encoding, selected);
    FfmpegAudioDecoder decoder = new FfmpegAudioDecoder(format, 2, 1, 64, selected);
    try {
      assertArrayEquals(expected, decode(decoder, packet));
      assertEquals(encoding, decoder.getEncoding());
      assertEquals(format.channelCount, decoder.getChannelCount());
      assertEquals(SAMPLE_RATE, decoder.getSampleRate());
      decoder.flush();
      assertArrayEquals(expected, decode(decoder, packet));
    } finally {
      decoder.release();
    }
  }

  private static Format wavPackFormat(byte[] block) {
    return new Format.Builder().setSampleMimeType("audio/x-wavpack").setChannelCount(2)
        .setSampleRate(SAMPLE_RATE).setInitializationData(List.of(
            Arrays.copyOfRange(block, 8, 10), Arrays.copyOf(block, 32))).build();
  }

  private static Format monoAlac(int depth, int samples) {
    byte[] cookie = ByteBuffer.allocate(24).putInt(samples)
        .put((byte) 0).put((byte) depth).put((byte) 40).put((byte) 10).put((byte) 14).put((byte) 1)
        .putShort((short) 255).putInt(0).putInt(0).putInt(SAMPLE_RATE).array();
    return format(MimeTypes.AUDIO_ALAC, 1, cookie);
  }

  private static byte[] alacFrame(int depth, int samples) {
    // Mono element, uncompressed, with the frame size taken from the cookie.
    int samplesEnd = 23 + depth * samples;
    byte[] frame = new byte[(samplesEnd + 3 + 7) / 8];
    frame[2] = 0x02; // Uncompressed flag at bit 22.
    int offset = 23;
    for (int i = 0; i < samples; i++) {
      int sample = EXACT_PCM[i % EXACT_PCM.length];
      for (int bit = 31; bit >= 32 - depth; bit--, offset++) {
        frame[offset / 8] |= ((sample >>> bit) & 1) << (7 - offset % 8);
      }
    }
    for (; offset < samplesEnd + 3; offset++) {
      frame[offset / 8] |= 1 << (7 - offset % 8); // End element (111).
    }
    return frame;
  }

  private static byte[] exactPcmBytes() {
    return expectedPcmBytes(4, 4, EXACT_PCM.length);
  }

  private static byte[] expectedPcmBytes(int sourceBytes, int outputBytes, int samples) {
    byte[] pcm = new byte[samples * outputBytes];
    for (int i = 0; i < samples; i++) {
      int sample = EXACT_PCM[i % EXACT_PCM.length];
      for (int b = Math.max(0, outputBytes - sourceBytes); b < outputBytes; b++) {
        pcm[i * outputBytes + b] = (byte) (sample >>> (8 * (Integer.BYTES - outputBytes + b)));
      }
    }
    return pcm;
  }

  private static byte[] decodeBase64(String data) {
    return Base64.getDecoder().decode(data);
  }
}
