# HomeTunes Mobile Server (Android)

A standalone Android app (Kotlin + Jetpack Compose) that turns an old Android
phone into the HomeTunes music server for the **MyMusic** phone app. It reuses
the same Rust server modules as the laptop server (HTTP API, pairing rules,
library scanner, Range streaming, cover thumbnails) through a JNI bridge built
with `cargo-ndk`.

The Windows laptop server in `../MyMusicLaptopServer` is left untouched and
separate. This repository contains its own copy of the platform-neutral Rust
server modules plus the Android lifecycle layer; the Windows-only desktop
window (`eframe`), file dialogs (`rfd`), built-in Tailscale sidecar and
`HomeTunes.exe` binary are not part of it.

```
MyMusicMobileServer/
├─ Cargo.toml, src/                 Rust server library (JNI + mobile bridge)
├─ tests/                           Rust API, library and mobile-bridge tests
├─ android-server/                  Gradle project: Compose UI, service, JNI
│  └─ app/src/main/java/com/mymusic/server/
│     ├─ NativeBridge.kt            JNI declarations
│     ├─ HomeTunesScreen.kt         dark Compose UI (folder, status, QR, code)
│     ├─ ServerService.kt           foreground service + wake/Wi-Fi locks
│     ├─ NetworkAddresses.kt        Wi-Fi / Tailscale address detection
│     ├─ FolderPaths.kt             SAF folder -> real filesystem path
│     └─ ...                        controller, permissions, boot receiver
└─ .github/workflows/android-server.yml
```

## What it does

- Scans a chosen folder recursively for `.mp3` and `.m4a` files and serves the
  complete library, cover art and Range-capable audio streams.
- Keeps the existing API contract used by MyMusic:
  `GET /api/v1/status`, `POST /api/v1/pair`, `DELETE /api/v1/pair`,
  `GET /api/v1/songs`, `GET /api/v1/search?q=`,
  `GET /api/v1/songs/{id}/cover?key=...` (also `&size=...`),
  `GET /api/v1/songs/{id}/stream?key=...` (Range / 206 / 416).
- Shows a 6-digit pairing code, a QR code and the deep link
  `hometunes://pair?host=...&port=...&code=...`.
- Enforces the one-phone rule, key hashing, 5-attempt lockout/code rotation
  and immediate key revocation on **Remove phone**.
- Prefers the Tailscale `100.64.0.0/10` address when Tailscale is active on the
  phone, otherwise the home Wi-Fi address. Listeners follow network changes
  while the server is running.
- Runs in a foreground service with a partial wake lock and a high-performance
  Wi-Fi lock, keeps the server state in its notification, offers an optional
  **Start after reboot** switch and guides the user to disable battery
  optimisation.
- Uses a simple dark Compose UI: choose folder, Start/Stop, status, address,
  code, QR, song count, paired phone and Remove phone.

## Requirements

| Tool | Version / notes |
| --- | --- |
| JDK | 21 (CI uses Temurin 21; Android Studio's bundled JDK also works) |
| Android SDK | Platform **android-35**, build-tools **35.0.0**, platform-tools |
| Android NDK | **27.2.12479018** (set `ANDROID_NDK_HOME` or install via `sdkmanager`) |
| Rust | stable, with targets `aarch64-linux-android` and `armv7-linux-androideabi` |
| cargo-ndk | `4.1.2` (`cargo install cargo-ndk --version 4.1.2 --locked`) |
| Gradle | Wrapper included (Gradle 8.11.1, AGP 8.7.2, Kotlin 2.0.21) |
| Device | Android 10+ (minSdk 29), `arm64-v8a` or `armeabi-v7a` |

The app builds both `arm64-v8a` and `armeabi-v7a` native libraries.

## Setup and local build

1. Install Rust targets and `cargo-ndk`:

   ```bash
   rustup target add aarch64-linux-android armv7-linux-androideabi
   cargo install cargo-ndk --version 4.1.2 --locked
   ```

2. Install the Android SDK/NDK packages (Android Studio or command line):

   ```bash
   sdkmanager "platforms;android-35" "build-tools;35.0.0" "platform-tools" "ndk;27.2.12479018"
   ```

3. Create `android-server/local.properties` (or set `ANDROID_HOME` /
   `ANDROID_SDK_ROOT` and `ANDROID_NDK_HOME`):

   ```properties
   sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk
   ```

   This file is git-ignored. The Gradle task looks for `ANDROID_NDK_HOME`, then
   `ndk.dir` in `local.properties`, then the newest NDK under the SDK's `ndk/`
   folder.

4. Build the APK. Gradle automatically runs `cargo ndk` and copies
   `libhometunes_server.so` for both ABIs into `app/src/main/jniLibs/`:

   ```bash
   cd android-server
   ./gradlew testDebugUnitTest assembleDebug
   ```

   On Windows use `.\gradlew.bat testDebugUnitTest assembleDebug`.

   Output: `android-server/app/build/outputs/apk/debug/app-debug.apk`.

   To run the Rust build manually instead:

   ```bash
   cargo ndk -t arm64-v8a -t armeabi-v7a \
     -o android-server/app/src/main/jniLibs \
     build --release --lib
   cd android-server
   ./gradlew assembleDebug -PskipRustBuild=true
   ```

5. Run Rust tests from the repository root:

   ```bash
   cargo test
   ```

6. Install on a phone (USB debugging enabled or copy the APK to the phone and
   allow installing unknown apps):

   ```bash
   adb install -r android-server/app/build/outputs/apk/debug/app-debug.apk
   ```

## Using the app

1. Open **HomeTunes Server**. Allow music access (`READ_MEDIA_AUDIO` on Android
   13+, `READ_EXTERNAL_STORAGE` on Android 10–12) and notifications. The app
   also asks to run without battery optimisation; allowing it prevents Android
   from cutting off the server while the screen is off.
2. **Choose folder** opens Android's folder picker. Pick the top folder of your
   music on internal storage or an SD card. The app converts the SAF tree to a
   real path (`/storage/emulated/0/Music`, `/storage/1A2B-3C4D/Music`, …) and
   passes it to the Rust scanner. Cloud-only document providers have no real
   path and are rejected with a message.
3. Press **Start server**. The foreground notification shows the address, code
   and song count.
4. On the phone running **MyMusic**, scan the QR code or enter the 6-digit code
   to pair. The server listens on the Wi-Fi address and, when Tailscale is
   active on the server phone, advertises the `100.x` Tailscale address so
   playback works away from home. If Tailscale is active, the home Wi-Fi
   address is still bound and shown as a secondary note.
5. **Rescan** picks up songs added while the server is running. **Remove phone**
   revokes the paired key immediately and rotates the pairing code. **Stop
   server** closes the listeners and stops the foreground service.
6. Optional: enable **Start after reboot**. After a phone restart (once
   unlocked) the boot receiver starts the server with the saved folder and
   port, if a folder was previously chosen.

Notes:

- The foreground service uses `foregroundServiceType="specialUse"` with the
  `FOREGROUND_SERVICE_SPECIAL_USE` permission and holds `PARTIAL_WAKE_LOCK` +
  `WIFI_MODE_FULL_HIGH_PERF`. The notification has a **Stop server** action.
- Tailscale detection looks for `100.64.0.0/10` on `tun*` / `tailscale*` /
  `wg*` interfaces and Android VPN networks; mobile-data CGNAT addresses on
  `rmnet*` interfaces are ignored. Network callbacks and a periodic refresh
  update the bindings without restarting the server.
- Settings and pairing state are stored in the app's private files directory
  (`settings.json`); only the key hash is saved, never the raw key.

## Signing and GitHub Actions

The workflow `.github/workflows/android-server.yml` runs on every push and on
manual **Run workflow**:

1. runs `cargo test --locked` on Ubuntu;
2. installs JDK 21, Android SDK/NDK and Rust Android targets;
3. builds both native libraries with `cargo-ndk`;
4. runs `./gradlew testDebugUnitTest`;
5. builds and uploads an APK artifact:
   - if the signing secrets below exist: a **signed release APK**
     (`HomeTunesServer-release.apk`);
   - otherwise: a **debug APK** (`HomeTunesServer-debug.apk`).

### Optional release-signing secrets

Add these under **Settings → Secrets and variables → Actions** in the GitHub
repository:

| Secret | Meaning |
| --- | --- |
| `HOMETUNES_KEYSTORE_BASE64` | Base64 of the release `.jks` keystore file |
| `HOMETUNES_KEYSTORE_PASSWORD` | Keystore password |
| `HOMETUNES_KEY_ALIAS` | Key alias inside the keystore |
| `HOMETUNES_KEY_PASSWORD` | Key password |

Create a keystore locally and encode it (never commit the keystore or
passwords — they are in `.gitignore`):

```bash
keytool -genkeypair -v -keystore hometunes-release.jks \
  -alias hometunes -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 hometunes-release.jks > hometunes-release.jks.b64
```

PowerShell equivalent for the base64 step:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("hometunes-release.jks")) > hometunes-release.jks.b64
```

Paste the single-line contents of `hometunes-release.jks.b64` into
`HOMETUNES_KEYSTORE_BASE64`. The workflow decodes it into `$RUNNER_TEMP`
outside the checkout, builds `assembleRelease` with `HOMETUNES_KEYSTORE`
pointing at that temporary file, and uploads the signed APK. Without the
secrets it builds `assembleDebug` instead and never needs a keystore.

To build a signed release locally (optional):

```bash
export HOMETUNES_KEYSTORE=/absolute/path/to/hometunes-release.jks
export HOMETUNES_KEYSTORE_PASSWORD=...
export HOMETUNES_KEY_ALIAS=hometunes
export HOMETUNES_KEY_PASSWORD=...
cd android-server
./gradlew assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

Do not commit keystores, `.b64` files or passwords.

## Verification status

Tested locally on Windows (Rust 1.100.1, NDK 27.2.12479018, cargo-ndk 4.1.2,
JDK 21, Gradle 8.11.1):

- `cargo test`: **56 tests passed** — 22 unit tests, 18 API integration tests,
  13 library tests (including the Windows junction test) and 3 mobile-bridge
  integration tests exercising pairing, `?key=` stream/cover links, Range
  requests, rescan, network changes, Tailscale preference, settings restore and
  Remove phone.
- `cargo ndk -t arm64-v8a -t armeabi-v7a ... build --release --lib`: builds
  `libhometunes_server.so` for both ABIs; all nine
  `Java_com_mymusic_server_NativeBridge_*` JNI symbols are exported.
- `./gradlew testDebugUnitTest assembleDebug`: **13 Android unit tests passed**
  (address selection, SAF path mapping, snapshot parsing/status text) and the
  debug APK was assembled with both native libraries packaged.
- `assembleRelease` was verified locally with a temporary throwaway keystore
  (signed APK produced, `apksigner verify` succeeded). The throwaway keystore
  was deleted afterwards; no signing material is in this repository.

Not tested here (no Android device/emulator was available):

- Installing/launching the APK on a physical phone, the actual SAF folder
  picker results on Android 10–15, runtime permission dialogs, foreground
  service notification/locks, battery-optimisation intent, real Tailscale
  `tun0` detection, real streaming playback from the MyMusic app, and
  auto-start after reboot.
- The GitHub Actions workflow itself was not executed here (no push), so its
  secret decoding, `cargo-ndk` setup on a fresh Ubuntu runner, and artifact
  upload steps remain unverified.
