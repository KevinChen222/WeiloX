# Android FFmpeg audio decoder

The Java sources in `src/main/java/androidx/media3/decoder/ffmpeg/` and `ffmpeg_jni.cc` are based on the AndroidX Media3 `1.11.1` tag (Apache-2.0), commit `8c6678b657ede1e7883fc164ef73ed483c7796c3`. Local changes handle missing initialization data, fix PCM frame accounting and buffer growth, and add direct S32 output. The pinned `consumer-rules.pro` keeps the native methods and the Java buffer-growth callback. [Upstream decoder module](https://github.com/androidx/media/tree/8c6678b657ede1e7883fc164ef73ed483c7796c3/libraries/decoder_ffmpeg)

`ffmpeg-8.1.2.tar.xz` is the complete, unmodified FFmpeg release source. The build enables `libavcodec`, `libavutil`, and `libswresample` as shared libraries under LGPL-2.1-or-later, with `GPL`, `VERSION3`, and `NONFREE` disabled. Keep the license texts and source headers with any redistribution. The detached upstream signature was verified with key fingerprint `FCF9 86EA 15E6 E293 A564 4F10 B432 2F04 D676 58D8`. [FFmpeg release archive](https://ffmpeg.org/releases/ffmpeg-8.1.2.tar.xz) · [FFmpeg license](COPYING.LGPLv2.1) · [Media3 license](LICENSE-Media3-Apache-2.0.txt)

The audio allowlist enables AAC, AC-3, E-AC-3, TrueHD, DTS (DCA), MPEG audio via the `mp3` decoder, Vorbis, Opus, AMR-NB, AMR-WB, FLAC, ALAC, G.711 μ-law/A-law, WavPack (`wavpack`), and Monkey's Audio (`ape`). Media3 supplies demuxed audio packets. Video decoders, encoders, demuxers, protocols, and optional external libraries are disabled.

## PCM output and metadata

The renderer prefers packed S32 for FLAC and ALAC streams with a declared source depth above 16 bits when the sink reports direct support. The JNI bridge converts decoded integer PCM at the same rate and layout and preserves all 32 bits for S32 input. The existing S16 and float choices cover other streams and sinks. Use `FfmpegLibrary.getSourceBitDepth(Format)` to read the source depth independently of decoder availability. The method returns `Format.NO_VALUE` without a recognizable FLAC or ALAC depth field. Attribute the value to the FFmpeg playback path only after identifying the active decoder.

The original JNI entry points and signatures are retained. Package the updated Java code and `libffmpegJNI.so` together for each ABI so the S32 path can resolve the new native entry point.

## Rebuild and verify

Use Linux x86_64 with Bash, a host C compiler, GNU Make, Python 3, and standard archive/core utilities. The reference host uses GCC 13.3.0, GNU Make 4.3 and Python 3.12.3. The build pins Android NDK `28.2.13676358` (`r28c`, Clang `19.0.1`) and API `29` for both `arm64-v8a` and `x86_64`. Google lists SHA-1 `a7b54a5de87fecd125a17d54f73c446199e72a64` for the Linux NDK archive. `NDK-SHA256SUMS` pins the installed compiler and binutils used by the script. NASM `2.16.03` is built from the included source for x86-64 SIMD. Its BSD-2-Clause license is in the NASM archive. [NDK archive](https://dl.google.com/android/repository/android-ndk-r28c-linux.zip) · [NASM source](https://www.nasm.us/pub/nasm/releasebuilds/2.16.03/nasm-2.16.03.tar.xz)

Run from the project root. The script uses `ANDROID_NDK_HOME` when set, then looks under `ANDROID_SDK_ROOT` or `ANDROID_HOME`. The local default SDK is `~/Android/Sdk`. `JOBS` controls parallelism.

```sh
bash scripts/build-ffmpeg-android.sh --verify  # check the checked-in libraries
bash scripts/build-ffmpeg-android.sh          # rebuild all eight libraries into jniLibs
bash scripts/build-ffmpeg-android.sh --verify  # check the rebuilt libraries against the pinned SHA-256
```

Set `FFMPEG_OUTPUT_DIR` to an absolute path in both commands to rebuild and check outside the project. `SOURCE-SHA256SUMS` is relative to `core/playback`. `BINARIES-SHA256SUMS` is relative to `core/playback/src/main/jniLibs`. To verify the upstream signature independently, import the included `ffmpeg-devel.asc` into a temporary GPG keyring and run `gpgv` against `ffmpeg-8.1.2.tar.xz.asc` and the archive.

Ordinary Debug and Release builds consume `src/main/java` and `src/main/jniLibs` directly. The playback module exports the upstream R8 consumer rules for JNI registration and the `growOutputBuffer` callback.

## Replace the shared libraries

`libffmpegJNI.so` links dynamically to `libavcodec.so` (ABI major 62), `libavutil.so` (60), and `libswresample.so` (6). Rebuild or replace these three `.so` files as a group for the target ABI. Preserve their Android SONAMEs and public ABI, or rebuild the JNI bridge against the replacement headers. Use the source and script here to build and sign a version of the app with the replacement libraries. Android signing applies to the app package, so changing installed libraries requires an appropriately signed package.

When distributing the app, publish the corresponding application and FFmpeg source, notices, and this build script alongside the binaries. Recipients may modify or replace the LGPL libraries and reverse engineer the application as needed to debug those modifications under the LGPL terms.
