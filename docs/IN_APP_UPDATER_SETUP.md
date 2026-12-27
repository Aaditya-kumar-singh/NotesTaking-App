# In-App APK Updater Setup & Release Guide

NotesTaking App includes a cryptographically verified GitHub Releases APK updater (`core/update`, `platform/update`, `ui/UpdateDialog.kt`). Until trust pins are provisioned, the updater remains safely disabled and never trusts unverified manifests.

## 1. One-Time Trust Provisioning

1. **Generate an offline ECDSA P-256 manifest signing keypair** (never commit the private key):
   ```bash
   openssl ecparam -name prime256v1 -genkey -noout -out manifest-signing-private.pem
   openssl pkey -in manifest-signing-private.pem -pubout -outform DER -out manifest-signing-public.der
   ```
2. **Compute `keyId` and `spkiBase64`:**
   ```bash
   sha256sum manifest-signing-public.der
   base64 -w 0 manifest-signing-public.der
   ```
3. **Update `app/src/main/java/com/notestaking/app/platform/update/UpdateTrustPins.kt`:**
   - Set `CERTIFICATE_SHA256` to your lowercase 64-char hex `ANDROID_RELEASE_CERT_SHA256` release signing fingerprint.
   - Add `keyId to spkiBase64` to `MANIFEST_PUBLIC_KEYS`.

## 2. Publishing Each Release

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, tag `v<versionName>`, and run the **Signed Android Release** workflow (`.github/workflows/android-release.yml`).
   - The draft GitHub Release automatically attaches `app-release.apk`, `app.apk`, and `app-release.apk.sha256`.
2. Download the signed `app-release.apk` from the workflow artifact and generate `channels/production.json`:
   ```bash
   python3 tools/update/prepare_update_manifest.py \
     --apk app-release.apk \
     --version-code 2 \
     --version-name 0.2.0 \
     --min-supported 1 \
     --revision 1 \
     --cert-sha256 <64-char-hex-cert> \
     --private-key manifest-signing-private.pem \
     --note "Redmi Tab rendering & stylus compatibility" \
     --output channels/production.json
   ```
3. Publish the GitHub Release, then commit `channels/production.json` to `main`. Installed release builds will detect, verify, download, and stage the update automatically.
