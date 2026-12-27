# Auto-Update Channels (`main` Branch)

NotesTaking App's in-app APK updater fetches signed release manifests from the `main` branch of `Aaditya-kumar-singh/NotesTaking-App`:

- **Production:** `channels/production.json` on `main`
- **Test (Debug):** `channels/test.json` on `main`

## Publishing a Release to `main`

1. Build and sign the release tag (e.g. `v0.2.0`) via **Actions → Signed Android Release** (`.github/workflows/android-release.yml`), or build + compress locally:
   ```bash
   ./gradlew :app:assembleRelease
   python3 tools/ci/compress_apk.py \
     --apk app/build/outputs/apk/release/app-release.apk \
     --keystore-properties keystore.properties
   ```
2. Publish the GitHub Release for tag `v0.2.0` so the `app.apk` release asset is live.
3. Generate and sign `channels/production.json` with your offline ECDSA P-256 private key:
   ```bash
   python3 tools/update/prepare_update_manifest.py \
     --apk app/build/outputs/apk/release/app-release.apk \
     --version-code 2 \
     --version-name 0.2.0 \
     --min-supported 1 \
     --revision 1 \
     --cert-sha256 <64-char-hex-ANDROID_RELEASE_CERT_SHA256> \
     --private-key manifest-signing-private.pem \
     --note "In-app signed APK updater, all-in-one compressed APK, and Redmi Tab compatibility fixes" \
     --output channels/production.json
   ```
4. Commit `channels/production.json` to `main` (never commit `manifest-signing-private.pem` or any keystore).
