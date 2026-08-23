# Sonar Music Player

[![Release](https://img.shields.io/github/v/release/norealist/sonar)](https://github.com/norealist/sonar/releases)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-3DDC84.svg?logo=android&logoColor=white)](https://www.android.com)
[![API](https://img.shields.io/badge/API-24%2B-brightgreen.svg)](#)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![C++](https://img.shields.io/badge/C%2B%2B-20-00599C.svg?logo=c%2B%2B&logoColor=white)](#)
[![Read in Russian](https://img.shields.io/badge/Language-Русский-d9534f.svg)](README.ru.md)

Sonar is a native Android music player focused on local audio playback and a custom audio pipeline.

---

<p align="center">
  <img src="repo-content/phone.png" width="200">
  <img src="repo-content/tablet.png" width="600">
</p>

---

## Roadmap

| Status | Priority | Feature | Description |
| :---: | :---: | :--- | :--- |
| ✅ | **Done** | Release v1.1 | |
| ✅ | **Done** | Release v1.2 | Background playback (`MediaPlaybackService`), notification & lock screen widget, Bluetooth controls, and vector branding. |
| ⏳ | **Medium** | **Interactive Like / Favorites** | Functional heart button with persistent local storage and dynamic "Favorites" playlist. |
| ⏳ | **Normal** | **Synchronized Lyrics** | Real-time synced lyrics parsing (`.lrc` & embedded tags) styled with dynamic typography highlighting. |

---

## Current Features

- Local library import from a selected directory with persistent SAF permissions.
- Metadata and embedded artwork extraction from audio files.
- Background playback via foreground `MediaPlaybackService` with wake-lock protection.
- Media notification with dynamic artwork and transport controls (`Prev / Play-Pause / Next / Close`).
- Lock screen playback widget and Bluetooth headset / media button hardware control.
- List and grid library layouts with sorting and search.
- Queue order based on the currently displayed library order.
- Queue sheet that opens at the current track position.
- Previous and next playback controls with automatic track advancement.
- Full track playback to the exact final millisecond with ring and hardware buffer draining.
- Instant pause and resume with zero-latency in-memory PCM preservation.
- Shuffle order without repeating tracks until the queue cycle is complete.
- Repeat modes: `OFF`, `ALL`, and `ONE`.
- Artist Screen with local tracks, collaboration artist matching, Deezer artist statistics, and cached artist artwork.
- Artist Screen grid and list layouts with responsive portrait and expanded layouts.
- Dynamic artwork-derived colors and native Jetpack Compose UI.
- Multilingual interface support (English and Russian).
- High-resolution output preference with runtime device format negotiation (`PCM_32BIT`, `PCM_24BIT`, `PCM_FLOAT`, `PCM_16BIT`).
- Battery optimization prompt and settings integration.
- Crisp vector branding and adaptive launcher icons.
- About screen with project version and source links.

## Architecture

```text
Android Jetpack Compose UI
    -> PlayerViewModel
    -> MediaPlaybackService (Foreground Service & MediaSessionCompat)
    -> AppPlayerController
    -> PlayerGateway
    -> Sonar Core Kotlin API (SonarPlayer)
    -> JNI bridge (NativeBridge / openFd)
    -> C++ PlaybackEngine (SPSC RingBuffer & Decoders)
    -> AudioTrack output (URGENT_AUDIO)
```

The app layer owns library, metadata, queue, navigation, settings, background foreground service, notification/session management, Artist Screen, and Deezer artist data. Sonar Core owns decoding, PCM buffering, output negotiation, and native playback.

## Modules

### `sonar-app`

The Android application module. It contains:

- Compose screens, sheets, and reusable UI components;
- `MediaPlaybackService` foreground service and `MediaSessionCompat` lifecycle;
- library and metadata repositories;
- playback controller, gateway, and `PlayerControllerHolder`;
- queue, shuffle, repeat, sleep timer, and settings state;
- Deezer artist API/cache integration;
- English and Russian string resources and localized typography;
- vector drawables and runtime assets in `src/main/assets`;
- Android font resources in `src/main/res/font`.

### `sonar-core`

The Android library and native audio engine. It contains:

- Kotlin player API (`SonarPlayer`, `AudioTrackWrapper`, `OutputConfigNegotiator`);
- JNI bridge (`NativeBridge` and direct descriptor streaming);
- C++ playback engine and lock-free SPSC ring buffer;
- WAV, MP3, FLAC, Vorbis, and Opus decoder integrations;
- AudioTrack output and runtime output-format fallback;
- Kotlin and native smoke-test suites.

## Deezer Integration

The app uses the Deezer public API directly from Android. No browser CORS proxy is required.

For an artist profile it loads:

- `nb_album`;
- `nb_fan`;
- `picture_xl`;
- artist link and ID.

Artist statistics are cached for 15 minutes. Artist artwork is downloaded once per Deezer artist ID and stored in the app files directory:

```text
filesDir/deezer/artists/<deezer-id>.jpg
```

Deezer track playback and remote track importing are not implemented.

## Runtime Assets

Android runtime assets are stored inside `sonar-app` and are independent from the local visual prototype:

```text
sonar-app/src/main/assets/appicon-vector.svg
sonar-app/src/main/res/drawable/ic_sonar.xml
sonar-app/src/main/assets/deezer-logo.png
sonar-app/src/main/res/font/doto_black.ttf
```

The former repository-level `ui/` directory is ignored by Git and remains available locally as a design/reference workspace. It is not required for an Android build.

## Build

Build the debug APK:

```powershell
.\gradlew.bat :sonar-app:assembleDebug
```

Run Sonar Core unit tests:

```powershell
.\gradlew.bat :sonar-core:testDebugUnitTest
```

Run a clean application build:

```powershell
.\gradlew.bat clean :sonar-app:assembleDebug
```

The debug APK is generated at:

```text
sonar-app/build/outputs/apk/debug/sonar-app-debug.apk
```

## License

Sonar's original code and assets are licensed under the Apache License, Version 2.0.

Copyright 2026 norealist.

See [LICENSE](LICENSE) for the full license text. Third-party libraries and fonts
remain under their respective licenses; see `sonar-core/THIRD_PARTY_NOTICES.md`
and the font license files in `sonar-app/src/main/assets/licenses`. See [NOTICE](NOTICE)
for the Deezer trademark and branding notice.

## Current Limitations

- Remote audio streaming and cloud playlist sync are outside the current scope (local audio player).
- Deezer integration provides artist metadata, statistics, and artwork only; remote Deezer track playback is not implemented.
- Actual hardware bit depth and sample rate delivery depend on device AudioTrack HAL and external DSP/mixer routing.

## Branches

- `master` contains the current stable project state.
- `dev` is the development branch and is synchronized from `master` when a development baseline is created.
