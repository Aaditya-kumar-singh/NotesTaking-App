# In-App APK Updater Setup & Release Guide

NotesTaking App includes a cryptographically verified GitHub Releases APK updater (`core/update`, `platform/update`, `ui/UpdateDialog.kt`).

## Identical Behavior for Local & GitHub Actions Builds

Both local Gradle builds and GitHub Actions builds read the same checked-in public trust file (`app/updater-trust.properties`) into `BuildConfig`:
- **Release builds (`com.notestaking.app`)** use `updater.production.*` (`channel = production`).
- **Debug/QA builds (`com.notestaking.app.debug`)** use `updater.test.*` (`channel = test`).
- **Certificate safety:** If an APK is signed with a different/ad-hoc keystore than the pinned `certSha256`, the updater stays cleanly disabled instead of throwing verification errors.
- **Same keystore locally + in GitHub Actions:** Put the same release keystore in local gitignored `keystore.properties` as in GitHub Actions secrets (`ANDROID_KEYSTORE_BASE64`), and locally built release APKs will behave identically to GitHub Actions release APKs and update seamlessly from GitHub Releases.
- **Optional local-only override:** Create a gitignored `updater-trust.local.properties` in the repo root to test a separate staging repo or key without modifying tracked files.

## 1. One-Time Trust Provisioning

1. **Generate an offline ECDSA P-256 manifest signing keypair** (gitignored; never commit the private key):
   ```bash
   openssl ecparam -name prime256v1 -genkey -noout -out manifest-signing-private.pem
   openssl pkey -in manifest-signing-private.pem -pubout -outform DER -out manifest-signing-public.der
   ```
2. **Compute `keyId` and `spkiBase64`:**
   ```bash
   sha256sum manifest-signing-public.der
   base64 -w 0 manifest-signing-public.der
   ```
3. **Update `app/updater-trust.properties`:**
   - Set `updater.production.certSha256` to your lowercase 64-char hex `ANDROID_RELEASE_CERT_SHA256` fingerprint.
   - Set `updater.production.keyId` and `updater.production.spkiBase64`.
   - Commit `app/updater-trust.properties` (these are public values only).

## 2. Publishing Each Release

For an encrypted offline manifest private key, set `NT_MANIFEST_PASS` in your local process environment before invoking the manifest generator. It is passed to OpenSSL through the environment, not in the command line. Never commit the private key, passphrase, APK keystore or `keystore.properties`. Keep an independently recoverable encrypted backup of both keys and their credentials. Build production from a release branch/tag with the same public pins; debug APKs use a different app ID and cannot update to the production package in place.

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, tag `v<versionName>`, and run **Signed Android Release** (`.github/workflows/android-release.yml`)—or build locally with the same `keystore.properties`.
   - The workflow verifies `app/updater-trust.properties` matches `ANDROID_RELEASE_CERT_SHA256` and attaches `app-release.apk`, `app.apk`, and `app-release.apk.sha256`.
2. Generate and sign `channels/production.json` from the signed APK:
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
3. Publish the GitHub Release, then commit `channels/production.json` to `main`. Both locally built and GitHub Actions–built APKs signed with your release keystore will detect, verify, download, and install the update identically.
