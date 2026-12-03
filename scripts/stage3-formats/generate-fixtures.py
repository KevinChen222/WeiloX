#!/usr/bin/env python3
"""Generate two tracks split from one stereo signal and independent PCM references."""

import argparse
import math
from pathlib import Path
import struct
import subprocess

RATE = 48000
FRAMES = (50173, 47291)
FFMPEG = ("ffmpeg", "-nostdin", "-v", "error", "-y")
FORMATS = {
    "flac": ("flac", "flac"),
    "alac": ("m4a", "alac"),
    "wav": ("wav", "pcm_s16le"),
    "wav24": ("wav", "pcm_s24le"),
    "float": ("wav", "pcm_f32le"),
    "aiff": ("aiff", "pcm_s16be"),
    "aifc": ("aifc", "pcm_f32be"),
    "opus": ("opus", "libopus"),
    "aac": ("m4a", "aac"),
    "wavpack": ("wv", "wavpack"),
}


def box(name, payload):
    return struct.pack(">I4s", len(payload) + 8, name) + payload


def boxes(data):
    offset = 0
    while offset < len(data):
        size, kind = struct.unpack_from(">I4s", data, offset)
        if not 8 <= size <= len(data) - offset:
            raise ValueError(f"Invalid MP4 box {kind} of size {size}")
        yield kind, data[offset:offset + size]
        offset += size


def write_itunes_gapless(path, frames, delay, padding):
    value = f" 00000000 {delay:08X} {padding:08X} {frames:016X}".encode("ascii")
    entry = box(b"----", box(b"mean", bytes(4) + b"com.apple.iTunes")
                + box(b"name", bytes(4) + b"iTunSMPB")
                + box(b"data", struct.pack(">II", 1, 0) + value))
    udta = box(b"udta", box(b"meta", bytes(4) + box(b"ilst", entry)))
    top = list(boxes(path.read_bytes()))
    if top[-1][0] != b"moov":
        raise ValueError("Expected moov at EOF so sample offsets stay valid")
    children = b"".join(value for kind, value in boxes(top[-1][1][8:]) if kind != b"udta")
    path.write_bytes(b"".join(value for _, value in top[:-1]) + box(b"moov", children + udta))


def make_dsf(path):
    # Stereo DSD64, one 4096-byte block per channel with a balanced repeating pattern.
    payload = bytes([0x69, 0x96]) * 4096
    fmt = struct.pack("<4sQIIIIIIQII", b"fmt ", 52, 1, 0, 2, 2, 2822400, 1, 32768, 4096, 0)
    path.write_bytes(struct.pack("<4sQQQ", b"DSD ", 28, 28 + 52 + 12 + len(payload), 0)
                     + fmt + struct.pack("<4sQ", b"data", len(payload) + 12) + payload)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    output = parser.parse_args().output
    output.mkdir(parents=True, exist_ok=True)
    boundary = FRAMES[0]
    impulses = {0: 14001, boundary - 11: 17003, boundary - 2: -15007,
                boundary: 22001, boundary + 7: -19009, sum(FRAMES) - 1: 13001}
    samples = [round(11303 * math.sin(2 * math.pi * 997 * frame / RATE))
               if channel == 0 else impulses.get(frame, 0)
               for frame in range(sum(FRAMES)) for channel in range(2)]
    pcm = struct.pack(f"<{len(samples)}h", *samples)
    (output / "signal.s16").write_bytes(pcm)
    # Add exactly representable low bits below the PCM16 LSB for the high-resolution fixtures.
    hi = b"".join(struct.pack("<i", (sample * 256 + (index % 241) - 120) * 256)
                  for index, sample in enumerate(samples))
    (output / "signal.s32").write_bytes(hi)
    start = 0
    for track, frames in enumerate(FRAMES):
        for name, (extension, codec) in FORMATS.items():
            high_resolution = name in {"wav24", "float", "aifc"}
            stride = 8 if high_resolution else 4
            source = (hi if high_resolution else pcm)[start * stride:(start + frames) * stride]
            path = output / f"{name}-{track}.{extension}"
            extra = ("-b:a", "256k") if name in {"opus", "aac"} else ()
            if name == "aac":
                extra += ("-use_editlist", "0")  # Keep coded samples and use iTunSMPB for trimming.
            if name == "opus" and track == 0:
                # Exercise the HTTP tail range while keeping the encoded signal and granules identical.
                extra += ("-metadata", "comment=" + "p" * 60000, "-metadata", "description=" + "q" * 60000)
            if name == "aifc":
                extra = ("-f", "aiff")
            subprocess.run((*FFMPEG, "-f", "s32le" if high_resolution else "s16le", "-ar", str(RATE),
                            "-ac", "2", "-i", "pipe:0", "-map_metadata", "-1", "-c:a", codec, *extra,
                            "-metadata", "title=Stage 3 fixture", path), input=source, check=True)
            if name in {"opus", "aac"}:
                decoded = subprocess.check_output((*FFMPEG, "-i", path, "-f", "s16le", "pipe:1"))
                if name == "aac":
                    delay, padding = 1024, (-frames) % 1024
                    assert len(decoded) == 4 * (delay + frames + padding), (name, track, len(decoded))
                    decoded = decoded[4 * delay:4 * (delay + frames)]
                    write_itunes_gapless(path, frames, delay, padding)
                assert len(decoded) == 4 * frames, (name, track, len(decoded))
                (output / f"{name}-{track}.s16").write_bytes(decoded)
        start += frames
    make_dsf(output / "dsd.dsf")
    # A third item lets the sink drain the second lossy track as a playlist transition.
    subprocess.run((*FFMPEG, "-f", "s16le", "-ar", str(RATE), "-ac", "2", "-i", "pipe:0",
                    output / "silence.wav"), input=bytes(4800 * 4), check=True)


if __name__ == "__main__":
    main()
