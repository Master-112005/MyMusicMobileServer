# MyMusicServer for Android

A standalone Android app (Kotlin + Jetpack Compose) that turns an old Android
phone into the **MyMusicServer** music server for the **MyMusic** phone app.
It reuses the same Rust server modules as the MyMusicServer laptop app (HTTP
API, pairing rules, library scanner, Range streaming, cover thumbnails)
through a JNI bridge built with `cargo-ndk`.

The separate `MyMusicLaptopServer` repository is left untouched. This
repository contains its own copy of the platform-neutral Rust server modules
plus the Android lifecycle layer; the Windows-only desktop window (`eframe`),
file dialogs (`rfd`), built-in Tailscale sidecar and `MyMusicServer.exe` binary are
not part of it.

```
MyMusicMobileServer/
├─ Cargo.toml, src/                 Rust server library (JNI + mobile bridge)
├─ tests/                           Rust API, library and mobile-bridge tests
├─ android-server/                  Gradle project: Compose UI, service, JNI
│  └─ app/src/main/java/com/mymusic/server/
│     ├─ NativeBridge.kt            JNI declarations (libmymusic_server.so)
│     ├─ MainActivity.kt            black-glass palette/theme + entry point
│     ├─ MyMusicServerScreen.kt     Compose UI (setup, pair, home views)
│     ├─ MyMusicApp.kt              application setup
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
- Reports `"MyMusicServer"` from `GET /api/v1/status` and in the app name.
- Shows a 6-digit pairing code, a QR code and the deep link
  `hometunes://pair?host=...&port=...&code=...`. The `hometunes://` URI scheme
  is kept as a protocol contract with existing MyMusic clients.
- Enforces the two-phone limit, key hashing, 5-attempt lockout/code rotation
  and immediate per-phone key revocation on **Remove phone** (the other paired
  phone stays connected).
- Prefers the Tailscale `100.64.0.0/10` address when Tailscale is active on the
  phone, otherwise the home Wi-Fi address. Listeners follow network changes
  while the server is running. There is no built-in Tailscale sidecar; the
  Android Tailscale app provides the VPN interface.
- Reuses cached tag metadata for unchanged files on rescans and restarts
  (`library-index.json` next to the settings file), keeps recently served
  covers/thumbnails in a bounded in-memory cache with ETag revalidation, and
  gzip-compresses JSON library pages when the client supports it.
- Shows a live usage graph on Home for server CPU, memory, active streams and
  running state.
- Runs in a foreground service with a partial wake lock and a high-performance
  Wi-Fi lock, keeps the server state in its notification, offers an optional
  **Start after reboot** switch and guides the user to disable battery
  optimisation.

## Interface

The Compose UI follows the MyMusicServer desktop black-glass design and adapts
it to a phone:

- **Header**: a **Settings** gear button sits at the top right of every view.
- **Settings**: music folder (choose/change/rescan), network/Tailscale status
  with the copyable server address, port editor, runtime-permission and
  background/startup cards, **Refresh network**, an **Application update** card
  (installed/latest version, progress, check/download/install actions), and a
  **Server details** card (version, status, folder, library/skipped counts,
  port, Wi-Fi/Tailscale addresses, server address, paired phones). Close with the
  gear or **Done**.
- **Updates**: release APKs check `releases/latest/download/update.json`
  shortly after launch, download in the background into the app cache with
  SHA-256 verification, and open Android's package installer
  (requesting install permission through the system setting when needed). The
  same MyPlayer-style update prompt appears for available and downloaded
  updates.
- **Setup** (stopped): compact summary card with the chosen folder, song count,
  **Start server** and **Server settings**.
- **Pair** (running, no phone paired): QR card (or a pairing-unavailable hint),
  large 6-digit code with copy button, lockout countdown/progress, phone
  waiting card and **Stop server**.
- **Home** (running, at least one phone paired): a **PAIRED PHONES** top row
  with the slot count and a **+** button while a slot is free; pressing **+**
  (shown as **×** while open) shows the pairing QR/code card at the top of
  **Home** so a second phone can be added, and closes automatically when the
  second phone pairs. Below are one connected-phone card per paired phone (up
  to two), each with its own avatar and remove button, a **Live server usage**
  graph (CPU, memory, active streams and server running state as separate
  coloured lines, with a colour legend and latest readings underneath), then
  the song count, **Rescan** and **Stop server**.
- Shared error banner with dismiss, toasts for copy/save/remove/stop actions,
  and a dark modal for removing one paired phone.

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
   `libmymusic_server.so` for both ABIs into `app/src/main/jniLibs/`:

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
     build --release --lib --locked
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

1. Open **MyMusicServer**. Allow music access (`READ_MEDIA_AUDIO` on Android
   13+, `READ_EXTERNAL_STORAGE` on Android 10-12) and notifications. The app
   also asks to run without battery optimisation; allowing it prevents Android
   from cutting off the server while the screen is off.
2. **Settings -> Choose a music folder** opens Android's folder picker. Pick
   the top folder of your music on internal storage or an SD card. The app converts the SAF
   tree to a real path (`/storage/emulated/0/Music`,
   `/storage/1A2B-3C4D/Music`, ...) and passes it to the Rust scanner.
   Cloud-only document providers have no real path and are rejected with a
   message.
3. Press **Done** in Settings, then **Start server** on the stopped screen. The foreground notification shows the address, code
   and song count. While no phone is paired, the Pair view shows the QR code,
   the 6-digit code and any lockout countdown.
4. On the phone running **MyMusic**, scan the QR code or enter the 6-digit code
   to pair. Up to two phones can pair at once; each successful pairing gets its
   own key and rotates the code, and a third phone is refused with
   `409 already_paired` until one is removed. The server listens on the Wi-Fi address and, when Tailscale is
   active on the server phone, advertises the `100.x` Tailscale address so
   playback works away from home. If Tailscale is active, the home Wi-Fi
   address is still bound.
5. Once paired, the Home view shows one card per connected phone and the song
   count. While one phone is paired, press the **+** button in the **PAIRED
   PHONES** row at the top of Home to show the pairing QR code and 6-digit code
   at the top of Home, then scan or enter it on the second phone; the panel
   closes automatically when it pairs and **+** disappears when both slots are
   full. Folder path and skipped-file details are in
   **Settings -> Server details**. **Rescan** picks up songs added while the
   server is running. **Remove phone** on a card asks for confirmation, revokes
   only that phone's key immediately, stops its active streams, leaves any
   other phone connected and rotates the pairing code. **Stop server** closes
   the listeners and stops the foreground service.
6. Optional: enable **Start after reboot**. After a phone restart (once
   unlocked) the boot receiver starts the server with the saved folder and
   port, if a folder was previously chosen.
7. **Updates**: open **Settings -> Application update** to check manually or use
   the automatic startup check. When a newer release is published, the prompt
   offers **Download now**, then **Install now** after the download finishes;
   Android asks to allow installs from MyMusicServer the first time. The
   downloaded APK is cached under the app's private cache directory and exposed
   to the system installer through a `FileProvider`.

Notes:

- The foreground service uses `foregroundServiceType="specialUse"` with the
  `FOREGROUND_SERVICE_SPECIAL_USE` permission and holds `PARTIAL_WAKE_LOCK` +
  `WIFI_MODE_FULL_HIGH_PERF`. The notification has a **Stop server** action.
- In-app updates request `REQUEST_INSTALL_PACKAGES`; the cached APK is shared
  with the system package installer through the `FileProvider` authority
  `<applicationId>.updates` (`res/xml/update_paths.xml`). Android still
  verifies the APK's signature against the installed app before replacing it.
- Tailscale detection looks for `100.64.0.0/10` on `tun*` / `tailscale*` /
  `wg*` interfaces and Android VPN networks; mobile-data CGNAT addresses on
  `rmnet*` interfaces are ignored. Network callbacks and a periodic refresh
  update the bindings without restarting the server.
- Settings and pairing state are stored in the app's private files directory
  (`settings.json`); each paired phone's name and key hash are saved under
  `pairing.devices`, never raw keys. Older single-phone pairing files are
  migrated automatically on load.

## Versioning, signing and GitHub Actions

`android-server/app/build.gradle.kts` defines the version as two top-level
values that the workflow reads and validates:

```kotlin
val appVersionName = "1.7.0"
val appVersionCode = 10700
```

`appVersionCode` must equal `major * 10000 + minor * 100 + patch`. Bump both
values to publish a new release; the tag is `v<appVersionName>`.

The workflow `.github/workflows/android-server.yml` runs on every push, pull
request and manual **Run workflow**:

1. runs `cargo test --locked` in the `rust-tests` job;
2. checks source encoding, reads and validates the app version;
3. installs JDK 21, the Android SDK/NDK and Rust Android targets;
4. builds both native libraries with `cargo-ndk`, including `--locked`;
5. runs `./gradlew testDebugUnitTest`;
6. decodes the signing keystore when `HOMETUNES_KEYSTORE_BASE64` exists and
   builds a signed release APK; otherwise it builds a debug APK, marks it as
   unsigned and does not publish a release;
7. verifies a signed APK with `apksigner verify --verbose --print-certs`;
8. packages the APK and, for signed builds, `update.json` and
   `SHA256SUMS.txt`:
   - signed: `dist/MyMusicServer-<version>.apk`, `dist/update.json`
     (version, APK URL, SHA-256, notes), `dist/SHA256SUMS.txt`;
   - fallback: `dist/MyMusicServer-<version>-debug.apk`;
9. uploads `dist/` as the `MyMusicServer-<version>-apk` artifact;
10. on the repository's **default branch** only, when the build is signed and
    not a pull request, creates a GitHub release tagged `v<version>` with the
    APK, `update.json` and `SHA256SUMS.txt`. If that tag already exists, the
    step records a note and skips publishing instead of overwriting it.

### Release-signing secrets

Add these under **Settings -> Secrets and variables -> Actions** in the GitHub
repository. The secret names keep the legacy `HOMETUNES_` prefix so existing
repository configuration continues to work; they are not user-facing.

| Secret | Meaning |
| --- | --- |
| `HOMETUNES_KEYSTORE_BASE64` | Base64 of the release `.jks` keystore file |
| `HOMETUNES_KEYSTORE_PASSWORD` | Keystore password |
| `HOMETUNES_KEY_ALIAS` | Key alias inside the keystore |
| `HOMETUNES_KEY_PASSWORD` | Key password |

Create a keystore locally and encode it (never commit the keystore or
passwords - they are in `.gitignore`):

```bash
keytool -genkeypair -v -keystore mymusic-server-release.jks \
  -alias mymusicserver -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 mymusic-server-release.jks > mymusic-server-release.jks.b64
```

PowerShell equivalent for the base64 step:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("mymusic-server-release.jks")) |
  Set-Content -Encoding ascii mymusic-server-release.jks.b64
```

Paste the single-line contents of `mymusic-server-release.jks.b64` into
`HOMETUNES_KEYSTORE_BASE64` and set the other three secrets to match. The
workflow decodes the keystore into `$RUNNER_TEMP` outside the checkout and
removes nothing from the repository. The Gradle script reads the file path
from `HOMETUNES_KEYSTORE` and the passwords/alias from the other environment
variables.

To build a signed release locally (optional):

```bash
export HOMETUNES_KEYSTORE=/absolute/path/to/mymusic-server-release.jks
export HOMETUNES_KEYSTORE_PASSWORD=...
export HOMETUNES_KEY_ALIAS=mymusicserver
export HOMETUNES_KEY_PASSWORD=...
cd android-server
./gradlew assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

Do not commit keystores, `.b64` files or passwords.

## Verification status

Tested locally on Windows (Rust 1.100.1, NDK 27.2.12479018, cargo-ndk 4.1.2,
JDK 21, Gradle 8.11.1):

- `cargo test`: **66 tests passed** - 27 unit tests, 19 API integration tests,
  13 library tests (including the Windows junction test), 3 mobile-bridge
  integration tests exercising two-phone pairing, third-phone rejection,
  `?key=` stream/cover links, Range requests, rescan, network changes,
  Tailscale preference, settings restore and per-phone removal, and 4
  performance tests covering unchanged-file reuse, the saved scan index,
  gzip-compressed library pages, cover caching/ETag revalidation and stream
  cancellation after removal. The mobile bridge test expects the
  `"MyMusicServer"` server name and the unchanged `hometunes://` pairing URI.
- `cargo ndk -t arm64-v8a -t armeabi-v7a ... build --release --lib` builds
  `libmymusic_server.so` for both ABIs; all ten
  `Java_com_mymusic_server_NativeBridge_*` JNI symbols (including
  `nativeRemoveDevice`) are exported.
- `./gradlew testDebugUnitTest assembleDebug`: **20 Android unit tests passed**
  (address selection, SAF path mapping, two-phone snapshot parsing/status text,
  update manifest parsing and version comparison) and the
  debug APK was assembled with both native libraries packaged and app label
  `MyMusicServer` (version `1.7.0`, code `10700`).
- The Compose UI was compiled for debug and release with the new
  `MyMusicServer` theme, three-view flow and black-glass palette.
- A signed `assembleRelease` was verified locally with a throwaway keystore:
  `apksigner verify --verbose --print-certs` reported a valid APK Signature
  Scheme v2 signature and the APK packaged `libmymusic_server.so` for both
  ABIs. The throwaway keystore was deleted; release artifacts in `build/` are
  not signed for publication.

Not tested here (no Android device/emulator was available):

- Installing/launching the APK on a physical phone, visually verifying the new
  black-glass Compose layout across screen sizes/insets, the actual SAF folder
  picker results on Android 10-15, runtime permission dialogs, foreground
  service notification/locks, battery-optimisation intent, real Tailscale
  `tun0` detection, real streaming playback from the MyMusic app, and
  auto-start after reboot.
- The end-to-end Android update flow (automatic check against a real GitHub
  release, background APK download, `REQUEST_INSTALL_PACKAGES` setting,
  FileProvider hand-off and package installer) was compiled and unit-tested
  but not exercised on a physical phone here. Laptop update download/replace
  was likewise compiled and manifest-checked, not run through a real release
  installer swap on this machine.
- The GitHub Actions workflow itself was not executed here (no push), so its
  keystore decoding from secrets, `cargo-ndk` setup on a fresh Ubuntu runner,
  artifact upload and GitHub release publishing remain unverified in CI. The
  workflow YAML was parsed locally and the signing, `apksigner` and packaging
  commands were exercised on Windows with a throwaway keystore.
