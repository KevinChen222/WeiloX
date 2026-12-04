package androidx.media3.decoder.ffmpeg;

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
import java.util.Base64;
import java.util.Collections;
import org.junit.Test;

public final class FfmpegJniAudioTest {
  private static final int SAMPLE_RATE = 48000;
  private static final int[] EXACT_PCM = {
    0x01234567, -0x01234567, 0x01020305, Integer.MIN_VALUE + 1, Integer.MAX_VALUE - 1, 0x40000003
  };
  // STREAMINFO and one stereo FLAC frame encoded from EXACT_PCM at 32 bits.
  private static final String FLAC_STREAM_INFO = "EgASAAAAJAAAJAu4A/AAAAADdAwDAavx11VUUj1ZbkyIXA==";
  private static final String FLAC_FRAME = "//hqjgACXwIBI0VnAQIDBX////4CASNFZyBAgMEH////YJ7P";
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
  public void alacS32PreservesPlanarIntegerLowBits() throws Exception {
    byte[] cookie = ByteBuffer.allocate(24).putInt(EXACT_PCM.length)
        .put((byte) 0).put((byte) 32).put((byte) 40).put((byte) 10).put((byte) 14).put((byte) 1)
        .putShort((short) 255).putInt(0).putInt(0).putInt(SAMPLE_RATE).array();
    FfmpegAudioDecoder decoder = new FfmpegAudioDecoder(
        format(MimeTypes.AUDIO_ALAC, 1, cookie), 2, 2, 64, C.ENCODING_PCM_32BIT);
    try {
      // Mono ALAC element with uncompressed 32-bit samples and an end element.
      StringBuilder bits = new StringBuilder("00000000000000000000001");
      for (int value : EXACT_PCM) {
        for (int bit = 31; bit >= 0; bit--) {
          bits.append((value >>> bit) & 1);
        }
      }
      bits.append("111");
      while (bits.length() % 8 != 0) {
        bits.append('0');
      }
      byte[] frame = new byte[bits.length() / 8];
      for (int i = 0; i < frame.length; i++) {
        frame[i] = (byte) Integer.parseInt(bits.substring(i * 8, i * 8 + 8), 2);
      }
      assertArrayEquals(exactPcmBytes(), decode(decoder, frame));
    } finally {
      decoder.release();
    }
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

  private static byte[] exactPcmBytes() {
    ByteBuffer pcm = ByteBuffer.allocate(EXACT_PCM.length * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    for (int sample : EXACT_PCM) {
      pcm.putInt(sample);
    }
    return pcm.array();
  }

  private static byte[] decodeBase64(String data) {
    return Base64.getDecoder().decode(data);
  }
}
