# Vox Studio (`io.voxbunny.chatterbox`)

On-device neural voice synthesis and speaker-cloning studio built for **Google Pixel 11 Pro** (**Tensor G6 NPU** + **ARMv9 CPU SIMD** execution providers) running **Chatterbox** and **Kokoro** ONNX Runtime pipelines completely offline on Android.

## Toolchain & Target Matrix

| Component | Version / Configuration |
| :--- | :--- |
| Application ID | `io.voxbunny.chatterbox` |
| Hardware Target | Pixel 11 Pro (Tensor G6 NPU acceleration + ARMv9 NEON/SVE2 CPU SIMD fallback) |
| Inference Engines | ONNX Runtime Mobile (Chatterbox 4-session KV-cache voice cloning & Kokoro multi-speaker TTS) + LiteRT-LM |
| Android Gradle Plugin (AGP) | `9.1.1` |
| Gradle | `9.3.1` |
| Kotlin | `2.4.21` |
| JDK | Eclipse Temurin `21` |
| `compileSdk` | `36.1` (`compileSdk { version = release(36) { minorApiLevel = 1 } }`) |
| `targetSdk` / `minSdk` | `36` / `24` |
| Required SDK Packages | `platform-tools`, `platforms;android-36.1`, `platforms;android-36`, `build-tools;36.1.0`, `build-tools;36.0.0` |

## Local CLI Build Runbook

### 1. Install Prerequisites & Android SDK 36.1 Packages

Ensure **JDK 21 (Temurin)**, **Gradle 9.3.1**, and the **Android SDK Command-Line Tools** are installed, with `ANDROID_HOME` pointing to your SDK root:

```bash
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/36.1.0:$PATH"

# Write SDK license hashes explicitly (cmdline-tools 20.0+ makes `sdkmanager --licenses` a no-op)
mkdir -p "$ANDROID_HOME/licenses"
printf '%s\n' \
  "8933bad161af4178b1185d1a37fbf41ea5269c55" \
  "d56f5187479451eabf01fb78af6dfcb131a6481e" \
  "24333f8a63b6825ea9c5514f83c2829b004d1fee" \
  "859f317696f67ef3d7f30a50a5560e7834b43903" \
  > "$ANDROID_HOME/licenses/android-sdk-license"

sdkmanager --sdk_root="$ANDROID_HOME" \
  "platform-tools" \
  "platforms;android-36.1" \
  "platforms;android-36" \
  "build-tools;36.1.0" \
  "build-tools;36.0.0"
```

### 2. Generate Local Debug & Release Keystores

`app/build.gradle.kts` expects `${rootDir}/debug.keystore` (`androiddebugkey` / `android`) for debug and unit-test builds, and `${rootDir}/my-upload-key.jks` (`KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`, `keyAlias = "upload"`) for release builds. Keystores are never committed to Git.

```bash
keytool -genkeypair \
  -keystore ./debug.keystore \
  -storetype PKCS12 \
  -alias androiddebugkey \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -storepass android \
  -keypass android \
  -dname "CN=Android Debug,O=Android,C=US"

keytool -genkeypair \
  -keystore ./my-upload-key.jks \
  -storetype PKCS12 \
  -alias upload \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -storepass "CHANGE_ME_STORE_PASS" \
  -keypass "CHANGE_ME_KEY_PASS" \
  -dname "CN=Vox Studio Upload,OU=Mobile,O=VoxBunny,C=US"
```

### 3. Run Unit Tests, Build APKs/AAB & Verify Signatures

```bash
export KEYSTORE_PATH="$PWD/my-upload-key.jks"
export STORE_PASSWORD="CHANGE_ME_STORE_PASS"
export KEY_PASSWORD="CHANGE_ME_KEY_PASS"
export KEY_ALIAS="upload"

gradle :app:testDebugUnitTest --no-daemon --stacktrace
gradle :app:assembleDebug :app:assembleRelease :app:bundleRelease --no-daemon --stacktrace

"$ANDROID_HOME/build-tools/36.1.0/apksigner" verify --verbose --print-certs \
  app/build/outputs/apk/release/app-release.apk

adb install -r app/build/outputs/apk/release/app-release.apk
```

## GitHub Actions CI/CD Pipeline

`.github/workflows/build-android.yml` builds, signs, verifies, and publishes Vox Studio on every push to `main`/`master`, pull request, or manual `workflow_dispatch`:

1. **Zero `android-actions/setup-android@v3` Dependency**: `ubuntu-latest` (`ubuntu-26.04`) ships `/usr/local/lib/android/sdk/cmdline-tools/latest` at `Pkg.Revision=20.0`, whereas `setup-android@v3` attempts to fetch non-existent `commandlinetools-linux-16_latest.zip` URLs (HTTP 404). The workflow uses the preinstalled runner SDK directly and dynamically resolves the latest Linux archive from `https://dl.google.com/android/repository/repository2-1.xml` only if `sdkmanager` is ever absent.
2. **Explicit License Provisioning for `cmdline-tools` 20.0+**: Because `sdkmanager` 20.0+ delegates to `android --sdk=... sdk install ...` and turns `--licenses` into a warning without writing `$ANDROID_HOME/licenses/android-sdk-license`, the workflow writes the official license hashes directly so AGP `9.1.1` never halts on missing license files.
3. **Android 36.1 Minor API Level Support**: Installs `platforms;android-36.1`, `platforms;android-36`, `build-tools;36.1.0`, and `build-tools;36.0.0` alongside Temurin JDK `21`, Gradle `9.3.1` (`gradle/actions/setup-gradle@v4`), and `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24=true`.
4. **Artifact Verification & Automated Releases**: Produces and verifies three versioned outputs per run and publishes a GitHub Release via `softprops/action-gh-release@v2` on `main`/`master`:
   - `VoxStudio-v1.0.0-<RUN_NUMBER>.apk` (Signed Release APK)
   - `VoxStudio-v1.0.0-debug-<RUN_NUMBER>.apk` (Signed Debug APK)
   - `VoxStudio-v1.0.0-<RUN_NUMBER>.aab` (Signed Release Android App Bundle)

### GitHub Actions Release Signing Secrets

Configure these secrets under **Settings -> Secrets and variables -> Actions** for persistent release signatures (if omitted, CI generates a masked ephemeral `upload` keystore):

| Secret Name | Required Value |
| :--- | :--- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded single-line string of `my-upload-key.jks` (`base64 -w 0 my-upload-key.jks`) |
| `KEYSTORE_PASSWORD` | Keystore password (`STORE_PASSWORD` for `my-upload-key.jks`) |
| `KEY_ALIAS` | Key alias inside the keystore (use `upload` to match `app/build.gradle.kts`) |
| `KEY_PASSWORD` | Private key password (`KEY_PASSWORD` for the `upload` key entry) |

## Reusable Google AI Studio Export Prompt

```text
Configure `.github/workflows/build-android.yml` and `README.md` for this Android repository (`AGP 9.1.1`, `Gradle 9.3.1`, `Kotlin 2.4.21`, `compileSdk { version = release(36) { minorApiLevel = 1 } }`, `minSdk = 24`, `targetSdk = 36`):
1. NEVER use `android-actions/setup-android@v3` (it crashes with HTTP 404 on `ubuntu-26.04` where `cmdline-tools` is `Pkg.Revision=20.0`). Use the preinstalled `/usr/local/lib/android/sdk` directly with `repository2-1.xml` fallback.
2. Explicitly write `$ANDROID_HOME/licenses/android-sdk-license` before and after `sdkmanager` (guarding `yes | sdkmanager ...` against `pipefail` SIGPIPE).
3. Install `platform-tools`, `platforms;android-36.1`, `platforms;android-36`, `build-tools;36.1.0`, and `build-tools;36.0.0`.
4. Generate `debug.keystore` via `keytool` if missing, prepare `my-upload-key.jks` from secrets or an ephemeral `upload` key, run `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:assembleRelease`, and `:app:bundleRelease`, verify signatures with `apksigner`, upload artifacts, and publish a GitHub Release via `softprops/action-gh-release@v2`.
```
