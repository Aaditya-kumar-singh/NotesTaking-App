#!/usr/bin/env python3
"""Validate APK package identity and expected bundled native libraries.

Designed to run after an Android build on GitHub Actions with Android build-tools.
"""
import argparse
import re
import struct
import subprocess
import sys
import zipfile
from pathlib import Path


def check_elf_alignment(library, name):
    """Check 64-bit Android ELF load segments, independent of ZIP compression."""
    header = library.read(64)
    if len(header) != 64 or header[:6] != b"\x7fELF\x02\x01":
        raise SystemExit(f"{name}: expected a little-endian ELF64 library")
    offset = struct.unpack_from("<Q", header, 32)[0]
    entry_size, count = struct.unpack_from("<HH", header, 54)
    if entry_size != 56 or not 0 < count < 65535:
        raise SystemExit(f"{name}: invalid ELF program header table")
    library.seek(offset)
    found = False
    for index in range(count):
        entry = library.read(entry_size)
        if len(entry) != entry_size:
            raise SystemExit(f"{name}: truncated ELF program header")
        kind, _, file_offset, address, _, _, _, alignment = struct.unpack("<II6Q", entry)
        if kind != 1:  # PT_LOAD
            continue
        found = True
        if (alignment < 16384 or alignment & (alignment - 1)
                or (address - file_offset) % 16384):
            raise SystemExit(f"{name}: LOAD {index} incompatible with 16 KiB pages")
    if not found:
        raise SystemExit(f"{name}: no ELF load segments")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--package", required=True)
    parser.add_argument("--aapt", type=Path, required=True)
    parser.add_argument("--abi", action="append",
                        choices=("arm64-v8a", "armeabi-v7a", "x86_64"),
                        help="Expected native ABI (repeat to override the default three)")
    args = parser.parse_args()

    if not args.apk.is_file():
        parser.error(f"APK not found: {args.apk}")
    if not args.aapt.is_file():
        parser.error(f"Android aapt not found: {args.aapt}")

    with zipfile.ZipFile(args.apk) as z:
        files = set(z.namelist())
        if z.testzip():
            raise SystemExit("APK ZIP CRC verification failed")
        expected_abis = args.abi or ("arm64-v8a", "armeabi-v7a", "x86_64")
        native = ("libnotestakingts.so", "libnotestakingpdf.so")
        missing = [
            f"lib/{abi}/{library}"
            for abi in expected_abis for library in native
            if f"lib/{abi}/{library}" not in files
        ]
        if missing:
            raise SystemExit("Missing APK native libraries: " + ", ".join(missing))
        packaged_abis = {name.split("/")[1] for name in files
                         if name.startswith("lib/") and name.endswith(".so")}
        if packaged_abis != set(expected_abis):
            raise SystemExit(f"Unexpected native ABI set: {sorted(packaged_abis)}; "
                             f"expected {sorted(set(expected_abis))}")
        for name in sorted(files):
            if name.startswith(("lib/arm64-v8a/", "lib/x86_64/")) and name.endswith(".so"):
                with z.open(name) as library:
                    check_elf_alignment(library, name)
        if "classes.dex" not in files:
            raise SystemExit("APK is missing classes.dex")

    result = subprocess.run(
        [str(args.aapt), "dump", "badging", str(args.apk)],
        check=True, text=True, capture_output=True
    )
    match = re.search(r"^package:\s+name='([^']+)'", result.stdout, re.MULTILINE)
    if not match or match.group(1) != args.package:
        raise SystemExit(
            f"APK package mismatch: expected {args.package}, "
            f"found {match.group(1) if match else 'unknown'}"
        )
    print(
        f"Verified APK: {args.apk.name} "
        f"({args.apk.stat().st_size:,} bytes), package {args.package}, "
        f"{len(expected_abis) * len(native)} JNI libraries, ZIP CRC OK."
    )

if __name__ == "__main__":
    try:
        main()
    except (OSError, zipfile.BadZipFile, subprocess.CalledProcessError) as exc:
        print("APK verification failed:", exc, file=sys.stderr)
        sys.exit(1)
