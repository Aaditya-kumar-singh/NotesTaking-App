#!/usr/bin/env python3
"""Recompress an all-in-one universal Android APK for minimum download size.

What it does:
  1. Recompresses every compressible entry (DEX, compressed JNI .so libs, XML,
     assets, PDFBox resources) using Deflate level 9 (or Zopfli if `zopfli` /
     `advzip` is available) with deterministic timestamps for reproducibility.
  2. Keeps Android-required stored entries (`resources.arsc`) and already-
     compressed media (`.png`, `.webp`, `.jpg`, `.ogg`, `.mp3`, `.mp4`, `.woff2`)
     in their smallest valid form, and strips stale v1 signature files before
     re-signing.
  3. Runs `zipalign -p -f 4` so `resources.arsc` is 4-byte aligned (required on
     Android 11+ / API 30+).
  4. Re-signs with `apksigner sign` when signing credentials are supplied (or
     read from `keystore.properties`) and verifies with `apksigner verify`.

Zero external Python dependencies. Works identically locally and on GitHub Actions.
"""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

# Extensions that are already compressed and rarely shrink with Deflate.
PRECOMPRESSED_EXTS = {
    ".png", ".webp", ".jpg", ".jpeg", ".gif",
    ".ogg", ".mp3", ".m4a", ".mp4", ".webm",
    ".woff2", ".gz", ".xz", ".zst", ".br",
}

# Entries that Android requires to remain uncompressed (ZIP_STORED).
MUST_STORE_NAMES = {
    "resources.arsc",
}

# Deterministic ZIP timestamp (1980-01-01 00:00:00) for reproducible APKs.
FIXED_ZIP_DATE = (1980, 1, 1, 0, 0, 0)


def is_v1_sig_entry(name: str) -> bool:
    if not name.startswith("META-INF/"):
        return False
    upper = name.upper()
    return (
        upper == "META-INF/MANIFEST.MF"
        or upper.endswith(".SF")
        or upper.endswith(".RSA")
        or upper.endswith(".DSA")
        or upper.endswith(".EC")
    )


def load_keystore_properties(path: Path) -> dict[str, str]:
    props: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        props[k.strip()] = v.strip()
    return props


def recompress_zip(src_apk: Path, dst_apk: Path) -> tuple[int, int]:
    """Recompress src_apk -> dst_apk at Deflate level 9. Returns (stored_count, deflated_count)."""
    stored_count = 0
    deflated_count = 0
    with zipfile.ZipFile(src_apk, "r") as zin, zipfile.ZipFile(dst_apk, "w") as zout:
        for info in sorted(zin.infolist(), key=lambda i: i.filename):
            if info.is_dir() or is_v1_sig_entry(info.filename):
                continue
            data = zin.read(info.filename)
            ext = Path(info.filename).suffix.lower()

            new_info = zipfile.ZipInfo(filename=info.filename, date_time=FIXED_ZIP_DATE)
            new_info.create_system = 3  # Unix
            new_info.external_attr = 0o100644 << 16

            if info.filename in MUST_STORE_NAMES or (
                info.compress_type == zipfile.ZIP_STORED and ext in PRECOMPRESSED_EXTS
            ):
                new_info.compress_type = zipfile.ZIP_STORED
                zout.writestr(new_info, data, compress_type=zipfile.ZIP_STORED)
                stored_count += 1
            else:
                new_info.compress_type = zipfile.ZIP_DEFLATED
                zout.writestr(new_info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
                deflated_count += 1
    return stored_count, deflated_count


def find_build_tool(explicit: Path | None, tool_name: str) -> Path | None:
    if explicit is not None:
        return explicit if explicit.is_file() else None
    found = shutil.which(tool_name)
    if found:
        return Path(found)
    sdk_root = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    if sdk_root:
        bt_root = Path(sdk_root) / "build-tools"
        if bt_root.is_dir():
            for version_dir in sorted(bt_root.iterdir(), reverse=True):
                for candidate_name in (tool_name, f"{tool_name}.exe", f"{tool_name}.bat"):
                    cand = version_dir / candidate_name
                    if cand.is_file():
                        return cand
    return None


def main() -> None:
    parser = argparse.ArgumentParser(description="Max-compress, zipalign, and re-sign an all-in-one Android APK.")
    parser.add_argument("--apk", required=True, type=Path, help="Input APK path")
    parser.add_argument("--output", type=Path, default=None, help="Output APK path (defaults to overwriting --apk)")
    parser.add_argument("--zipalign", type=Path, default=None, help="Path to Android zipalign")
    parser.add_argument("--apksigner", type=Path, default=None, help="Path to Android apksigner")
    parser.add_argument("--keystore-properties", type=Path, default=None, help="Path to keystore.properties for signing")
    parser.add_argument("--ks", type=Path, default=None, help="Keystore path (overrides keystore.properties)")
    parser.add_argument("--ks-key-alias", default=None, help="Key alias")
    parser.add_argument("--ks-pass", default=None, help="Keystore password (plain string)")
    parser.add_argument("--key-pass", default=None, help="Key password (plain string)")
    parser.add_argument("--skip-sign", action="store_true", help="Do not sign (produce unsigned aligned APK)")
    args = parser.parse_args()

    src_apk = args.apk.resolve()
    dst_apk = (args.output or args.apk).resolve()
    if not src_apk.is_file():
        raise SystemExit(f"APK not found: {src_apk}")

    zipalign = find_build_tool(args.zipalign, "zipalign")
    if zipalign is None:
        raise SystemExit("Android zipalign not found; pass --zipalign or set ANDROID_SDK_ROOT.")

    ks_path = args.ks
    ks_alias = args.ks_key_alias
    ks_pass = args.ks_pass
    key_pass = args.key_pass
    if not args.skip_sign and ks_path is None and args.keystore_properties and args.keystore_properties.is_file():
        props = load_keystore_properties(args.keystore_properties)
        raw_store = props.get("storeFile", "")
        if raw_store:
            cand = Path(raw_store)
            if not cand.is_absolute():
                # AGP resolves storeFile relative to app/ when defined inside app/build.gradle.kts.
                app_rel = args.keystore_properties.parent / "app" / raw_store
                root_rel = args.keystore_properties.parent / raw_store
                cand = app_rel if app_rel.is_file() else root_rel
            ks_path = cand
        ks_alias = ks_alias or props.get("keyAlias")
        ks_pass = ks_pass or props.get("storePassword")
        key_pass = key_pass or props.get("keyPassword")

    apksigner = None
    if not args.skip_sign:
        if not (ks_path and ks_path.is_file() and ks_alias and ks_pass and key_pass):
            raise SystemExit("Signing credentials missing; pass --keystore-properties or --ks/--ks-key-alias/--ks-pass/--key-pass (or --skip-sign).")
        apksigner = find_build_tool(args.apksigner, "apksigner")
        if apksigner is None:
            raise SystemExit("Android apksigner not found; pass --apksigner or set ANDROID_SDK_ROOT.")

    before_bytes = src_apk.stat().st_size
    with tempfile.TemporaryDirectory(prefix="notestaking-apk-compress-") as tmp_str:
        tmp = Path(tmp_str)
        recompressed = tmp / "recompressed.apk"
        aligned = tmp / "aligned.apk"
        signed = tmp / "signed.apk"

        stored_n, deflated_n = recompress_zip(src_apk, recompressed)

        # Optional advzip (Zopfli) pass if installed on the build machine / CI runner.
        advzip = shutil.which("advzip")
        if advzip:
            subprocess.run([advzip, "-z", "-4", str(recompressed)], check=True)

        # 4-byte align uncompressed entries (required for resources.arsc on Android 11+).
        subprocess.run([str(zipalign), "-p", "-f", "4", str(recompressed), str(aligned)], check=True)

        final_tmp = aligned
        if not args.skip_sign:
            assert apksigner is not None and ks_path is not None
            env = os.environ.copy()
            env["NT_KS_PASS"] = ks_pass or ""
            env["NT_KEY_PASS"] = key_pass or ""
            subprocess.run(
                [
                    str(apksigner), "sign",
                    "--ks", str(ks_path),
                    "--ks-key-alias", ks_alias or "",
                    "--ks-pass", "env:NT_KS_PASS",
                    "--key-pass", "env:NT_KEY_PASS",
                    "--v1-signing-enabled", "true",
                    "--v2-signing-enabled", "true",
                    "--v3-signing-enabled", "true",
                    "--out", str(signed),
                    str(aligned),
                ],
                check=True,
                env=env,
            )
            subprocess.run([str(apksigner), "verify", str(signed)], check=True)
            final_tmp = signed

        after_bytes = final_tmp.stat().st_size
        dst_apk.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(final_tmp, dst_apk)

    saved = before_bytes - after_bytes
    pct = (saved / before_bytes * 100.0) if before_bytes else 0.0
    mode = "Deflate-9 + Zopfli" if shutil.which("advzip") else "Deflate-9"
    print(
        f"Compressed {dst_apk.name} ({mode}, {deflated_n} deflated / {stored_n} stored): "
        f"{before_bytes / (1024 * 1024):.2f} MB -> {after_bytes / (1024 * 1024):.2f} MB "
        f"(saved {saved / (1024 * 1024):.2f} MB, {pct:.1f}%)"
    )


if __name__ == "__main__":
    main()
