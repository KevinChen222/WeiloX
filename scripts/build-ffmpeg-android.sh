#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C TZ=UTC

project_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
playback_dir="$project_dir/core/playback"
vendor_dir="$playback_dir/third_party/ffmpeg"
output_dir=${FFMPEG_OUTPUT_DIR:-"$playback_dir/src/main/jniLibs"}
ndk_revision=28.2.13676358
sdk_dir=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-"$HOME/Android/Sdk"}}
ndk_dir=$(cd -- "${ANDROID_NDK_HOME:-"$sdk_dir/ndk/$ndk_revision"}" && pwd)
tools="$ndk_dir/toolchains/llvm/prebuilt/linux-x86_64/bin"
api=29
ffmpeg_version=8.1.2
nasm_version=2.16.03
abis=(arm64-v8a x86_64)
modules=(avcodec avutil swresample)
# Audio decoders named by the Media3 FfmpegLibrary MIME map.
decoders=aac,ac3,eac3,truehd,dca,mp3,vorbis,opus,amrnb,amrwb,flac,alac,pcm_mulaw,pcm_alaw,wavpack,ape

if [[ $# -gt 1 || ( $# -eq 1 && $1 != --verify ) ]]; then
  echo "Usage: $0 [--verify]" >&2
  exit 2
fi
(cd "$ndk_dir" && sha256sum --check "$vendor_dir/NDK-SHA256SUMS")
(cd "$playback_dir" && sha256sum --check "$vendor_dir/SOURCE-SHA256SUMS")

verify_elf() {
  python3 - "$tools" "$1" "$api" "${abis[@]}" <<'PY'
import pathlib
import re
import subprocess
import sys

tools, root, api, *abis = sys.argv[1:]
api_bytes = int(api).to_bytes(4, "little").hex(" ")


def readelf(option, path):
    return subprocess.check_output([f"{tools}/llvm-readelf", option, path], text=True)


platform = {"libc.so", "libdl.so", "liblog.so", "libm.so"}
avutil = "libavutil.so"
avcodec = "libavcodec.so"
swresample = "libswresample.so"
jni = "libffmpegJNI.so"
expected = {
    avutil: set(),
    avcodec: {avutil, swresample},
    swresample: {avutil},
    jni: {avutil, avcodec, swresample},
}
machines = {"arm64-v8a": "AArch64", "x86_64": "Advanced Micro Devices X86-64"}

for abi in abis:
    for name, ffmpeg_deps in expected.items():
        path = pathlib.Path(root) / abi / name
        header = readelf("--file-header", path)
        assert re.search(r"Class:\s+ELF64\b", header), path
        assert re.search(r"Type:\s+DYN\b", header), path
        assert re.search(rf"Machine:\s+{machines[abi]}\s*$", header, re.M), path
        notes = readelf("--notes", path)
        assert "NT_ANDROID_TYPE_IDENT" in notes and f"description data: {api_bytes} " in notes, path
        segments = readelf("--program-headers", path)
        loads = [line.split() for line in segments.splitlines() if line.strip().startswith("LOAD ")]
        assert loads and all(int(fields[-1], 16) >= 0x4000 and
                             (int(fields[1], 16) - int(fields[2], 16)) % 0x4000 == 0
                             for fields in loads), path
        dynamic = readelf("--dynamic", path)
        deps = set(re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", dynamic))
        assert not (deps - platform - ffmpeg_deps) and ffmpeg_deps <= deps, (path, deps)
        assert f"[{name}]" in next(line for line in dynamic.splitlines() if "(SONAME)" in line), path
        assert not re.search(r"\((?:TEXTREL|RPATH|RUNPATH)\)", dynamic), path
        if name == jni:
            symbols = readelf("--dyn-syms", path)
            assert re.search(r"FUNC\s+GLOBAL\s+DEFAULT\s+\d+\s+JNI_OnLoad\b", symbols), path
            assert re.search(r"\bUND\s+avcodec_send_packet\b", symbols), path
        else:
            assert f"{name[:-3]} license: LGPL version 2.1 or later" in readelf("--string-dump=.rodata", path), path
        print(f"{abi}/{name}: ELF64, API {api}, 16 KiB, NEEDED {', '.join(sorted(deps))}")
PY
}

if [[ ${1:-} == --verify ]]; then
  verify_elf "$output_dir"
  (cd "$output_dir" && sha256sum --check "$vendor_dir/BINARIES-SHA256SUMS")
  exit
fi

jobs=${JOBS:-$(nproc)}
work=$(mktemp -d /tmp/amplayer-ffmpeg.XXXXXXXX)
trap 'rm -rf -- "$work"' EXIT
export PATH="$work/host-bin:$tools:$PATH"
mkdir -p "$work/host-bin"

# NASM is a pinned host build tool for the x86-64 SIMD paths.
tar -xf "$vendor_dir/nasm-$nasm_version.tar.xz" -C "$work"
(
  cd "$work/nasm-$nasm_version"
  ./configure --disable-doc
  make -j"$jobs" nasm
  install -m 755 nasm "$work/host-bin/nasm"
) >"$work/nasm.log" 2>&1 || { tail -n 80 "$work/nasm.log" >&2; exit 1; }
nasm -v
clang --version

for abi in "${abis[@]}"; do
  case "$abi" in
    arm64-v8a) arch=aarch64; target=aarch64-linux-android ;;
    x86_64)    arch=x86_64; target=x86_64-linux-android ;;
  esac
  mkdir -p "$work/$abi" "$work/staging/$abi"
  tar -xf "$vendor_dir/ffmpeg-$ffmpeg_version.tar.xz" -C "$work/$abi"
  (
    cd "$work/$abi/ffmpeg-$ffmpeg_version"
    ./configure \
      --target-os=android --arch="$arch" --enable-cross-compile \
      --cc="$target$api-clang" --cxx="$target$api-clang++" \
      --ar=llvm-ar --nm=llvm-nm --ranlib=llvm-ranlib --strip=llvm-strip \
      --extra-ldflags=-Wl,-z,max-page-size=16384 \
      --enable-shared --disable-static --enable-pic --disable-debug \
      --disable-gpl --disable-version3 --disable-nonfree --disable-autodetect \
      --disable-programs --disable-doc --disable-network \
      --disable-avdevice --disable-avformat --disable-avfilter --disable-swscale \
      --disable-everything --enable-avcodec --enable-avutil --enable-swresample \
      --enable-decoder="$decoders"
    for flag in GPL VERSION3 NONFREE; do
      grep -qx "#define CONFIG_$flag 0" config.h
    done
    IFS=, read -ra enabled <<< "$decoders"
    for decoder in "${enabled[@]}"; do
      grep -qx "#define CONFIG_${decoder^^}_DECODER 1" config_components.h
    done
    make -j"$jobs"
    for module in "${modules[@]}"; do
      install -m 644 "lib$module/lib$module.so" "$work/staging/$abi/"
    done
    # Keep the upstream JNI source unchanged and resolve the FFmpeg APIs through DT_NEEDED.
    "$target$api-clang++" -std=c++11 -O2 -fPIC -fvisibility=hidden \
      -fvisibility-inlines-hidden -fno-exceptions -fno-rtti -nostdlib++ \
      -shared -Wl,--no-undefined,-z,max-page-size=16384,-soname,libffmpegJNI.so \
      -I. "$vendor_dir/ffmpeg_jni.cc" -L"$work/staging/$abi" \
      -lavcodec -lswresample -lavutil -llog -o "$work/staging/$abi/libffmpegJNI.so"
    llvm-strip --strip-unneeded "$work/staging/$abi/"*.so
  ) >"$work/$abi.log" 2>&1 || { tail -n 120 "$work/$abi.log" >&2; exit 1; }
  echo "Built FFmpeg and Media3 JNI for $abi (API $api)"
done

verify_elf "$work/staging"
for abi in "${abis[@]}"; do
  mkdir -p "$output_dir/$abi"
  for library in "$work/staging/$abi/"*.so; do
    install -m 644 "$library" "$output_dir/$abi/$(basename -- "$library").new"
    mv -f -- "$output_dir/$abi/$(basename -- "$library").new" "$output_dir/$abi/$(basename -- "$library")"
  done
done
