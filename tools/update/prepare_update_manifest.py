#!/usr/bin/env python3
"""
Prepare and sign a NotesTaking App v1 release manifest envelope (ES256-DER).

Usage:
  1. Generate a P-256 manifest signing keypair (keep private key offline):
       openssl ecparam -name prime256v1 -genkey -noout -out manifest-signing-private.pem
       openssl pkey -in manifest-signing-private.pem -pubout -outform DER | base64
     Compute keyId = sha256(spki_der) and pin (keyId -> spki_b64) plus release APK
     signing certificate SHA-256 in UpdateTrustPins.kt.

  2. Build and sign channels/production.json for a release APK:
       python tools/update/prepare_update_manifest.py \
         --apk path/to/app-release.apk \
         --version-code 2 \
         --version-name 0.2.0 \
         --min-supported 1 \
         --revision 1 \
         --cert-sha256 <64-char-hex> \
         --private-key manifest-signing-private.pem \
         --note "Added Redmi Tab compatibility" \
         --output channels/production.json
"""
from __future__ import annotations

import argparse
import base64
import datetime as dt
import hashlib
import json
import os
import subprocess
import tempfile
from pathlib import Path


def sha256_file(path: Path) -> tuple[str, int]:
    digest = hashlib.sha256()
    total = 0
    with path.open("rb") as fh:
        while chunk := fh.read(65536):
            total += len(chunk)
            digest.update(chunk)
    return digest.hexdigest(), total


def key_passin_args() -> list[str]:
    # Do not expose the offline key passphrase in command arguments.
    if os.environ.get("NT_MANIFEST_PASS"):
        return ["-passin", "env:NT_MANIFEST_PASS"]
    return []


def derive_spki_der(private_key: Path) -> bytes:
    proc = subprocess.run(
        ["openssl", "pkey", "-in", str(private_key), *key_passin_args(), "-pubout", "-outform", "DER"],
        check=True,
        capture_output=True,
    )
    return proc.stdout


def sign_es256_der(private_key: Path, payload: bytes) -> bytes:
    with tempfile.NamedTemporaryFile(delete=False) as tmp:
        tmp.write(payload)
        tmp_path = Path(tmp.name)
    try:
        proc = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", str(private_key), *key_passin_args(), str(tmp_path)],
            check=True,
            capture_output=True,
        )
        return proc.stdout
    finally:
        tmp_path.unlink(missing_ok=True)


def main() -> None:
    parser = argparse.ArgumentParser(description="Create and sign NotesTaking App update manifest.")
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--repo", default="Aaditya-kumar-singh/NotesTaking-App")
    parser.add_argument("--channel", choices=("production", "test"), default="production")
    parser.add_argument("--package-name", default="com.notestaking.app")
    parser.add_argument("--version-code", required=True, type=int)
    parser.add_argument("--version-name", required=True)
    parser.add_argument("--min-supported", required=True, type=int)
    parser.add_argument("--revision", required=True, type=int)
    parser.add_argument("--cert-sha256", required=True)
    parser.add_argument("--private-key", required=True, type=Path)
    parser.add_argument("--abis", nargs="+", default=["arm64-v8a", "armeabi-v7a", "x86_64"])
    parser.add_argument("--min-sdk", type=int, default=26)
    parser.add_argument("--rollout", type=int, default=100)
    parser.add_argument("--valid-days", type=int, default=21)
    parser.add_argument("--release-tag", default=None, help="GitHub Release tag (defaults to v<versionName>)")
    parser.add_argument("--disable", action="store_true", help="Publish a disabled kill-switch manifest")
    parser.add_argument("--note", action="append", default=[])
    parser.add_argument("--revoked", nargs="*", type=int, default=[])
    parser.add_argument(
        "--abi-apk",
        action="append",
        default=[],
        metavar="ABI=PATH",
        help="Optional slim per-ABI APK (repeatable), e.g. --abi-apk arm64-v8a=app-arm64-v8a-release.apk",
    )
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    enabled = not args.disable
    if enabled and (args.min_supported > 1 or args.revoked) and args.rollout < 100:
        raise SystemExit("Mandatory updates or revocations require --rollout 100.")

    apk_sha256, apk_size = sha256_file(args.apk)
    now = dt.datetime.now(dt.timezone.utc).replace(microsecond=0)
    expires = now + dt.timedelta(days=args.valid_days)
    release_id = args.release_tag or f"v{args.version_name}"
    apk_url = f"https://github.com/{args.repo}/releases/download/{release_id}/app.apk"

    allowed_abis = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
    abi_artifacts = {}
    for spec in args.abi_apk:
        if "=" not in spec:
            raise SystemExit(f"Invalid --abi-apk value (expected ABI=PATH): {spec}")
        abi, raw_path = spec.split("=", 1)
        abi = abi.strip()
        if abi not in allowed_abis:
            raise SystemExit(f"Unsupported ABI in --abi-apk: {abi}")
        abi_path = Path(raw_path.strip())
        if not abi_path.is_file():
            raise SystemExit(f"ABI APK not found: {abi_path}")
        abi_sha, abi_size = sha256_file(abi_path)
        abi_artifacts[abi] = {
            "apkUrl": f"https://github.com/{args.repo}/releases/download/{release_id}/app-{abi}.apk",
            "sha256": abi_sha,
            "sizeBytes": abi_size,
        }

    payload_obj = {
        "schemaVersion": 1,
        "updaterProtocolVersion": 1,
        "manifestRevision": args.revision,
        "enabled": enabled,
        "channel": args.channel,
        "packageName": args.package_name,
        "versionName": args.version_name,
        "versionCode": args.version_code,
        "minSupportedVersionCode": args.min_supported,
        "releaseId": release_id,
        "publishedAt": now.strftime("%Y-%m-%dT%H:%M:%SZ"),
        "expiresAt": expires.strftime("%Y-%m-%dT%H:%M:%SZ"),
        "sizeBytes": apk_size,
        "minAndroidSdk": args.min_sdk,
        "supportedAbis": args.abis,
        "apkUrl": apk_url,
        "sha256": apk_sha256,
        "signingCertificateSha256": args.cert_sha256.lower(),
        "releaseNotes": args.note or [f"NotesTaking App {args.version_name}"],
        "revokedVersionCodes": args.revoked,
        "rolloutPercentage": args.rollout,
    }
    if abi_artifacts:
        payload_obj["abiArtifacts"] = abi_artifacts
    payload_bytes = json.dumps(payload_obj, separators=(",", ":"), sort_keys=True).encode("utf-8")
    spki_der = derive_spki_der(args.private_key)
    key_id = hashlib.sha256(spki_der).hexdigest()
    signature_der = sign_es256_der(args.private_key, payload_bytes)

    envelope = {
        "algorithm": "ES256-DER",
        "keyId": key_id,
        "payload": base64.b64encode(payload_bytes).decode("ascii"),
        "signature": base64.b64encode(signature_der).decode("ascii"),
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(envelope, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote signed manifest to {args.output}")
    print(f"keyId: {key_id}")
    print(f"spkiBase64: {base64.b64encode(spki_der).decode('ascii')}")


if __name__ == "__main__":
    main()
