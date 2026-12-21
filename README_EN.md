# FrameLens

<p align="center"><sub><a href="README.md">简体中文</a> · English</sub></p>

> **A root-free frame-rate and device-telemetry recorder for Android.**

[![License](https://img.shields.io/badge/license-MIT-3da639.svg)](LICENSE)
[![CI](https://github.com/SereinHK/FrameLens/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/SereinHK/FrameLens/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84.svg?logo=android&logoColor=white)](#requirements)
[![Kotlin](https://img.shields.io/badge/Kotlin-K2-7f52ff.svg?logo=kotlin&logoColor=white)](#tech-stack)
[![Shizuku](https://img.shields.io/badge/powered%20by-Shizuku-6b5bd2.svg)](https://shizuku.rikka.app/)
[![Version](https://img.shields.io/badge/version-0.2.1-informational.svg)](https://github.com/SereinHK/FrameLens/releases/tag/v0.2.1)

FrameLens reads SurfaceFlinger's present timestamps through
[Shizuku](https://shizuku.rikka.app/), normally as the system shell identity (root if Shizuku was
started with root). That gives the time each frame **actually reached the display** — real frame
rate, frame time and jank — without root, without hooking the target app, and without a PC attached.
While recording it also samples CPU, GPU, memory bus, thermal and battery telemetry. When you stop,
you can read the report on the phone or export it as a single self-contained HTML file.

## Features

- **Real presented-frame data.** Frame times come from
  `dumpsys SurfaceFlinger --latency <layer>` and use `actualPresentTime` (when the frame reached the
  panel), not app draw completion or an engine-side estimate.
- **Floating readout.** A one-line pill by default (frame rate only); expand it for frame time, panel
  refresh rate, jank percentage and temperatures. Tap the number to start/stop, drag to move; the
  position is remembered and re-clamped on rotation.
- **Event markers.** Mark what you were doing while playing. A curve shows that the rate dropped;
  only the player knows why, and markers make the drop attributable.
- **Device telemetry.** Up to eight CPU cores' frequency and utilisation, DDR/L3/LLCC clocks, CPU/
  GPU/DDR/skin/battery temperatures, battery current, voltage and power, charge level/counter, state
  of health (vendor node), and the kernel's `measured_fps` where the device exposes it.
- **Auto-stop.** Recording ends five seconds after another app takes the foreground; transient
  System UI and permission dialogs are ignored.
- **Session recording.** Every capture leaves three CSVs under `/data/local/tmp/framelens/`, ready
  for `adb pull`.
- **Reports.** Mean/median frame rate, 1% low, jank rate, worst frame, percentiles, time-share by
  frame-rate band, frame-rate curve, frame-rate × skin-temperature dual-axis chart, thermal/frequency/
  utilisation curves, power table, and multi-session comparison.
- **Single-file HTML export** with inline CSS and SVG, no scripts, no external assets.
- **App picker** by icon, label or package name.
- **Offline by construction.** The app declares no `INTERNET` permission.

## How it works

```mermaid
flowchart LR
    A["FrameLens UI<br/>Compose + Miuix"] -->|"AIDL: scalars only"| B["Shizuku UserService<br/>uid 2000 / uid 0"]
    B -->|"--latency"| C["SurfaceFlinger"]
    B -->|"reads"| D["/proc · /sys · dumpsys"]
    B -->|"writes CSV"| E["/data/local/tmp/framelens"]
    E -->|"parses"| F["Sessions and reports"]
    F --> G["Single-file HTML"]
```

1. The app binds a **Shizuku UserService**, started by Shizuku in its own process: shell (uid 2000)
   when Shizuku was started over adb, root (uid 0) when started with root. That identity is why
   SurfaceFlinger, `/proc` and `/sys` are readable; the app itself never requests root.
2. The service polls the latency ring buffer, keeps the presented-frame timeline, and derives frame
   intervals.
3. Bulk data never crosses Binder: the service appends frames and telemetry straight to CSV files and
   exposes only scalars over AIDL.
4. The app parses those CSVs; one `ReportModel` drives both the native report and the HTML export, so
   the two can never disagree.

## Requirements

| Item | Requirement |
| --- | --- |
| Android | 8.0 (API 26) or newer |
| Tool | [Shizuku](https://shizuku.rikka.app/) installed and running (started via adb, wireless debugging or root) |
| Permissions | "Display over other apps"; on Android 13+ allowing notifications in system settings is recommended (the persistent notification keeps the service alive) |
| Root | **Not required** for FrameLens. If Shizuku was started with root, its UserService is root too and can read more nodes |

Shizuku itself has to be started once over adb or root — that is how Shizuku works, not a root
requirement of this app.

## Build and install

### Download

Download `FrameLens-0.2.1.apk` from
[Releases](https://github.com/SereinHK/FrameLens/releases/tag/v0.2.1) and install it.
`SHA256SUMS.txt` can be used to verify the download. Releases are built by GitHub Actions from the
tag and signed with the project's release key, without `android:debuggable`.

If you installed the debug build of 0.2, **uninstall it first** before installing 0.2.1: Android
cannot upgrade across signing keys.

Signing certificate SHA-256: `FF:7F:16:4E:9E:48:26:86:AA:E9:91:44:07:D5:1C:AA:E0:9B:6C:3E:4D:8B:C2:0F:0D:3B:9C:AE:10:29:F1:04`.

### Build from source

Building needs **JDK 17+** and **Android SDK Platform 37**.

```bash
git clone https://github.com/SereinHK/FrameLens.git
cd FrameLens

# Windows
gradlew.bat :app:assembleDebug

# macOS / Linux
./gradlew :app:assembleDebug

adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or open the project in Android Studio and run it.

Two toolchain constraints: AGP 9.4.1 has built-in Kotlin support, so the standalone
`org.jetbrains.kotlin.android` plugin must **not** be applied (it fails the build), and `compileSdk`
must be 37 because Miuix's AAR is compiled against API 37.

### Automation and signing

- `.github/workflows/ci.yml` builds a debug APK and uploads it as an artifact on pushes and pull
  requests.
- `.github/workflows/release.yml` runs for `v*` tags (or manually with an existing tag), builds the
  signed release APK, verifies its signature and creates a GitHub Release with
  `FrameLens-<version>.apk` and `SHA256SUMS.txt`. The tag must match `versionName` in
  `app/build.gradle`.
- Local release builds read signing values from the gitignored `keystore.properties` at the
  repository root; CI reads `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`
  from repository secrets. With no signing configuration the release stays unsigned; a partial
  configuration fails the build.

## Usage

1. Start Shizuku, open FrameLens; the status card follows Shizuku's state and links to authorisation
   or to Shizuku itself.
2. Pick the target app with the app picker (icon and label), or type its package name.
3. Tap **Show overlay** and grant the overlay permission. Keep the persistent notification — it is
   what keeps the foreground service alive while a game is in front (on Android 13+, allow
   notifications in system settings if they are disabled).
4. Open the game and make sure content is moving.
5. Tap the frame-rate number on the overlay to start recording; tap again to stop.
6. Expand the overlay with the chevron and use **Mark event** to record what you were doing.
7. Open **Sessions / Reports** to view one session, compare several, or export HTML.

Capture must be started from the overlay: resolving the render layer requires the target to be
producing frames at that moment, and tapping a button inside the app would background the game and
stop rendering. If the layer cannot be found, let the game render again and retry.

## Data and reports

Each session is a directory named `<package>_<epochMillis>`:

```text
/data/local/tmp/framelens/com.example.game_1765000000000/
├── frames.csv       # Index,FrametimeMs,ElapsedMs
├── telemetry.csv    # 35 columns, one row per second
└── markers.csv      # Time,Elapsed
```

The shared path is used because the writer is the shell-identity UserService, which cannot open the
app's private directory; this path is writable by shell, readable by the app, and easy to pull:

```bash
adb pull /data/local/tmp/framelens/com.example.game_1765000000000
```

`telemetry.csv` groups: `Time`; `CpuTemp`/`GpuTemp`/`DdrTemp`/`SkinTemp`/`BattTemp`; `DDR`/`L3`/
`LLCC`; `BattCurrent`/`BattVoltage`/`BattLevel`/`ChargeCounter`; `Freq0`–`Freq7` and `Util0`–`Util7`;
`KernelFps`, `BattMaNow`, `PowerNowW`, `BattWh`, `BattSoh`, `DumpsysMa`.

Columns keep a fixed shape. Temperature, battery and kernel frame-rate fields are written as empty
strings when the device cannot provide them, rather than 0, because 0 reads as a measurement; CPU and
bus clocks fall back to 0 when a node is missing. Thermal zone names are resolved from the device's
actual `/sys/class/thermal` entries instead of being hardcoded for one vendor.

The report contains KPI cards, share of session time per frame-rate band, a frame-rate curve
(time-bucketed, ~30 points/s), percentiles, worst frame and stall count, a dual-axis frame-rate ×
skin-temperature chart with event markers, thermal/frequency/utilisation charts, a power table, and
— for multiple sessions — a comparison table. The exported HTML is written under the app's external
files directory and handed out through a `FileProvider`; it is never uploaded.

## Measurement notes

These rules were established on real hardware; getting any of them wrong produces numbers that look
plausible but are wrong.

1. **`actualPresentTime` is the time axis, not `frameReadyTime`.** The latter records when the app
   finished drawing and carries CPU scheduling jitter: on the same 120 Hz buffer its coefficient of
   variation was about 28%, versus about 0.014% for `actualPresentTime`, and roughly half of its
   intervals fell below the panel period.
2. **Drop the `Long.MAX_VALUE` sentinel** used for frames queued but not yet presented.
3. **Select layers by populated ring buffer**, not by name — almost every layer in `--list` answers
   with a single placeholder line.
4. **De-duplicate timestamps across polls**: the buffer holds ~128 frames and is re-read every poll.
   New stamps are appended in order; history is never re-sorted.
5. **Bound intervals both relatively and absolutely**: anything beyond 250 ms is a render pause, not
   a frame; anything below half a panel period is a ring-buffer wrap artefact.
6. **Snap the target rate to a real cap** (30/60/90/120/144…) and count a frame as janky above 1.5×
   that budget, so a 30 fps title is not scored against a 120 Hz panel.
7. **Plot a time-bucketed median rate** (~34 ms and at least four frames per bucket), not per-frame
   peaks, so isolated stalls do not paint the chart as constant stutter; stalls are counted and
   reported separately.
8. **Resample temperature onto the frame timeline by linear interpolation**, so sampling steps are
   not read as thermal events.
9. **Blank over fabricated.** Unreadable sensors are written as empty fields with the reason stated
   in the report.

## Limitations

- Shizuku must be running; it does not survive a reboot, so it has to be started again.
- A layer can only be resolved while the target is rendering.
- Vendor kernels differ widely: GPU clocks, skin temperature or kernel frame rate may be unreadable
  and will be left blank.
- `current_now` is mA on some platforms and µA on others; the app guesses by magnitude.
- Some ROMs reclaim background apps or overlays; disable battery optimisation for FrameLens if the
  overlay disappears.
- Only the resolved layer of the selected app is measured — not a system-wide frame rate.
- The UI is currently Chinese.
- FrameLens does not inject or modify the target process, but Shizuku and overlays can still be
  sensitive to some games' anti-cheat policies; use your own judgement.

## Privacy

- No `INTERNET` permission: the app cannot reach the network.
- No accounts, analytics, crash reporting or ads.
- Data stays on the device; it leaves only when you export and share an HTML report.

## Project layout

```text
.github/
├── workflows/ci.yml                          # push/PR: debug build
├── workflows/release.yml                     # v* tags: signed release
└── release-notes/                            # per-tag release notes
app/src/main/
├── aidl/com/framelens/ISamplerService.aidl   # scalar UI <-> UserService interface
├── java/com/framelens/
│   ├── MainActivity.kt / OverlayService.kt   # UI host and overlay foreground service
│   ├── SessionsActivity.kt / ReportActivity.kt
│   ├── SessionStats.kt / ReportModel.kt / ReportBuilder.kt
│   ├── service/
│   │   ├── SamplerUserService.kt             # Shizuku UserService entry point
│   │   ├── FrameReader.kt                    # SurfaceFlinger latency parsing
│   │   ├── Telemetry.kt / ThermalZones.kt
│   │   ├── SessionStore.kt / SessionAdmin.kt / Shell.kt
│   └── ui/                                   # Compose + Miuix screens
└── res/
```

## Tech stack

| Component | Version / notes |
| --- | --- |
| Language | Kotlin (built into AGP 9) |
| UI | Jetpack Compose + [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) 0.9.4 |
| Build | AGP 9.4.1 / Gradle 9.7.1 / JDK 17 |
| SDK | compileSdk 37 · targetSdk 37 · minSdk 26 |
| Privileged channel | [Shizuku](https://github.com/RikkaApps/Shizuku) API 13.1.5 (UserService + AIDL) |
| Release | GitHub Actions (CI + tag-triggered signed release) |
| Version | 0.2.1 |

## Contributing

Issues and pull requests are welcome. Changes to measurement semantics should come with
before/after data or device evidence — that is exactly the kind of change that produces
plausible-looking but wrong numbers. Please keep the app free of network permissions and telemetry
upload.

## License

[MIT](LICENSE) © 2026 FrameLens contributors

## Acknowledgements

- [Shizuku](https://github.com/RikkaApps/Shizuku) for the root-free privileged channel
- [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) for the Compose Multiplatform UI
- [Jetpack Compose](https://developer.android.com/compose) and AndroidX
