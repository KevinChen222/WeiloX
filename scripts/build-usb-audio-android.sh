#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C TZ=UTC

project_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
playback_dir="$project_dir/core/playback"
src_file="$playback_dir/src/main/cpp/usbaudio/weilox_usbaudio_jni.cpp"
output_dir=${USB_AUDIO_OUTPUT_DIR:-"$playback_dir/src/main/jniLibs"}
ndk_revision=28.2.13676358

resolve_ndk_dir() {
  if [[ -n ${ANDROID_NDK_HOME:-} && -d "$ANDROID_NDK_HOME" ]]; then
    (cd -- "$ANDROID_NDK_HOME" && pwd)
    return 0
  fi
  local sdk_candidate=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
  if [[ -n "$sdk_candidate" && -d "$sdk_candidate/ndk/$ndk_revision" ]]; then
    (cd -- "$sdk_candidate/ndk/$ndk_revision" && pwd)
    return 0
  fi
  for candidate in \
    "$HOME/Android/Sdk/ndk/$ndk_revision" \
    "$HOME/development/bettbox-toolchains/android-sdk/ndk/$ndk_revision"; do
    if [[ -d "$candidate" ]]; then
      (cd -- "$candidate" && pwd)
      return 0
    fi
  done
  echo "ERROR: Android NDK $ndk_revision not found. Set ANDROID_NDK_HOME or ANDROID_SDK_ROOT." >&2
  exit 1
}

ndk_dir=$(resolve_ndk_dir)
tools="$ndk_dir/toolchains/llvm/prebuilt/linux-x86_64/bin"
api=29
abis=(arm64-v8a x86_64)

verify_elf() {
  python3 - "$tools" "$1" "$api" "${abis[@]}" <<'PY'
import pathlib
import re
import subprocess
import sys

tools, root, api, *abis = sys.argv[1:]
api_bytes = int(api).to_bytes(4, "little").hex(" ")

def readelf(option, path):
    return subprocess.check_output([f"{tools}/llvm-readelf", option, str(path)], text=True)

allowed_deps = {"liblog.so", "libc.so", "libm.so", "libdl.so"}
machines = {"arm64-v8a": "AArch64", "x86_64": "Advanced Micro Devices X86-64"}
name = "libweilox_usbaudio.so"
max_size_bytes = 100 * 1024

for abi in abis:
    path = pathlib.Path(root) / abi / name
    assert path.is_file(), f"Missing {path}"
    size = path.stat().st_size
    assert size <= max_size_bytes, f"{path} too large: {size} B > {max_size_bytes} B"
    header = readelf("--file-header", path)
    assert re.search(r"Class:\s+ELF64\b", header), path
    assert re.search(r"Type:\s+DYN\b", header), path
    assert re.search(rf"Machine:\s+{machines[abi]}\s*$", header, re.M), path
    notes = readelf("--notes", path)
    assert "NT_ANDROID_TYPE_IDENT" in notes and f"description data: {api_bytes} " in notes, path
    segments = readelf("--program-headers", path)
    loads = [line.split() for line in segments.splitlines() if line.strip().startswith("LOAD ")]
    assert loads and all(
        int(fields[-1], 16) >= 0x4000 and (int(fields[1], 16) - int(fields[2], 16)) % 0x4000 == 0
        for fields in loads
    ), path
    dynamic = readelf("--dynamic", path)
    deps = set(re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", dynamic))
    assert not (deps - allowed_deps), (path, deps)
    assert "liblog.so" in deps and "libc.so" in deps, (path, deps)
    assert f"[{name}]" in next(line for line in dynamic.splitlines() if "(SONAME)" in line), path
    assert not re.search(r"\((?:TEXTREL|RPATH|RUNPATH)\)", dynamic), path
    symbols = readelf("--dyn-syms", path)
    assert re.search(r"FUNC\s+GLOBAL\s+DEFAULT\s+\d+\s+JNI_OnLoad\b", symbols), path
    print(f"{abi}/{name}: ELF64, API {api}, 16 KiB aligned, size={size} B, NEEDED {', '.join(sorted(deps))}")
PY
}

if [[ ${1:-} == --verify ]]; then
  verify_elf "$output_dir"
  exit 0
fi

export PATH="$tools:$PATH"
for abi in "${abis[@]}"; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android ;;
    x86_64)    target=x86_64-linux-android ;;
  esac
  mkdir -p "$output_dir/$abi"
  tmp_out="$output_dir/$abi/libweilox_usbaudio.so.new"
  "$target$api-clang++" \
    -std=c++17 -O2 -fPIC -fvisibility=hidden -fvisibility-inlines-hidden \
    -ffunction-sections -fdata-sections -fno-exceptions -fno-rtti -nostdlib++ \
    -shared -Wl,--gc-sections,--no-undefined,-z,max-page-size=16384,-soname,libweilox_usbaudio.so \
    "$src_file" \
    -llog -ldl -lm \
    -o "$tmp_out"
  llvm-strip --strip-unneeded "$tmp_out"
  mv -f -- "$tmp_out" "$output_dir/$abi/libweilox_usbaudio.so"
done

verify_elf "$output_dir"
