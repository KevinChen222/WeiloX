# Open-Source License & Third-Party Attribution Notice

## 1. Project License

This project (**WeiloX**, a native Android Navidrome / OpenSubsonic & local lossless music player) is free, non-commercial, open-source software licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)**.

The full text of the GNU General Public License Version 3 is provided in the repository root file [`LICENSE`](./LICENSE).

Under `GPL-3.0-or-later`, this project lawfully integrates permissive third-party dependencies (`Apache-2.0`, `MIT`, `BSD`, `CC0-1.0`, `LGPL-2.1`) and selectively references or ports modules from compatible `GPL-3.0` / `GPL-3.0-or-later` open-source projects while preserving original copyright notices, author attributions, and modification notices.

---

## 2. Compliance & License Isolation Rules

To keep the project strictly compliant with `GPL-3.0-or-later`, the following isolation rules apply across the entire repository and all build artifacts:

1. **`dddevid/Musly` (`CC BY-NC-SA 4.0`) — STRICTLY PROHIBITED (Zero Code Reuse)**
   - `CC BY-NC-SA 4.0` imposes a non-commercial (`NC`) restriction that is legally incompatible with `GPL-3.0-or-later`.
   - **No source code, UI layout, shader, asset, or direct translation from `dddevid/Musly` may be copied or introduced into this repository.** It is treated solely as a public black-box feature benchmark.

2. **`amll-dev/applemusic-like-lyrics` (`AGPL-3.0`) — ZERO CODE IMPORT**
   - The upstream `amll-dev/applemusic-like-lyrics` repository is licensed under `AGPL-3.0` (and targets Web/TypeScript/WebGL/Rust).
   - **Zero source code from `amll-dev/applemusic-like-lyrics` is imported or ported.** Only publicly documented mathematical physics constants (spring stiffness, damping ratios, cascade stagger cadence, and interlude timing) are referenced for original Kotlin/Compose implementations, built on top of the `Apache-2.0` native Android library `6xingyv/accompanist-lyrics-ui`.

3. **Closed-Source / Proprietary Applications — ZERO REVERSE ENGINEERING**
   - Proprietary applications (such as `Symfonium` and the closed-source `Salt Player` application) are never decompiled or reverse-engineered. Only public technical write-ups and explicitly open-sourced libraries (such as `Moriafly/SaltUI`, `Apache-2.0`) are referenced.

4. **External Lyrics Database (`amll-dev/amll-ttml-db`, `CC0-1.0`) — RUNTIME FETCH ONLY**
   - Lyrics from `amll-dev/amll-ttml-db` are optionally queried over the network on user opt-in and cached locally on device. **No third-party lyrics files are ever bundled into the APK or committed to this repository.**

5. **Runtime In-App Disclosure**
   - In addition to this `NOTICE.md`, the `:app` module uses `com.mikepenz.aboutlibraries` to display resolved Maven dependency licenses and the bundled Media3 FFmpeg decoder and FFmpeg licenses in the application settings screen.

---

## 3. Direct Upstream Maven Dependencies & Vendored Composite Builds

All direct Maven dependencies and vendored composite builds used across the 16 Gradle modules (`:app`, `:core:model`, `:core:media-container`, `:core:jelly`, `:core:subsonic`, `:core:database`, `:core:playback`, `:core:liquidglass`, `:core:liquidmenu`, `:core:designsystem-am`, `:core:miniplayer`, `:core:contextmenu`, `:core:local-scanner`, `:core:lyrics`, `:core:lyrics-ui`, `:benchmark`) plus `third-party/mochi-compose` are compatible with `GPL-3.0-or-later`:

| Library / Artifact | License | Role in Project |
| :--- | :--- | :--- |
| **`feice11/mochi-compose`** (`third-party/mochi-compose`: `:mochi-compose`, `:mochi-ios`, `:mochi-icons`) | Apache-2.0 / MIT | Core iOS 26 UI components, G2 continuity geometry (`MochiContinuity`/`MochiConcentric`), spring physics (`MochiSprings`/`MochiMotionTokens`), smooth gradients, Dynamic Island toast, theme reveal, and Ionicons baseline (clean-room composite build) |
| **`Nevodev/Cresto`** (vendored in `third-party/mochi-compose`) | Apache-2.0 | Exponential rubber-band overscroll physics (`OffsetOverscrollEffect`) |
| **`ionic-team/ionicons`** `8.1.0` (vendored in `third-party/mochi-compose:mochi-icons`) | MIT | Vector icon assets for iOS 26 UI chrome |
| **Kotlin Stdlib / `kotlinx.coroutines` / `kotlinx.serialization` / `kotlinx.collections.immutable`** | Apache-2.0 | Language runtime, concurrency, zero-reflection JSON serialization, Compose-stable immutable collections |
| **AndroidX Jetpack** (`Core`, `Activity`, `Lifecycle`, `Compose`, `Room`, `Paging 3`, `DataStore`, `WorkManager`, `Glance`, `Palette`, `WindowSizeClass`, `Metrics Performance`, `Macrobenchmark`, `ProfileInstaller`) | Apache-2.0 | Native Android UI, offline-first SSOT persistence, pagination, widgets, performance profiling, Baseline Profiles |
| **AndroidX Media3** (`exoplayer`, `session`, `datasource-okhttp`, `database`) | Apache-2.0 | Background `MediaLibraryService`, audio playback, Gapless pipeline, `SimpleCache`, Android Auto integration |
| **Material Color Utilities (`HCT` / `QuantizerCelebi`)** | Apache-2.0 | Perceptual album cover color extraction with luminance/chroma clamping |
| **Dagger Hilt** (`hilt-android`, `hilt-compiler`) | Apache-2.0 | Compile-time dependency injection |
| **OkHttp / Okio / Retrofit / Ktor Client** | Apache-2.0 | Shared single HTTP connection pool for OpenSubsonic REST, Coil 3, and Media3 |
| **Coil 3** (`coil-compose`, `coil-network-okhttp`) | Apache-2.0 | Hardware-bitmap album artwork pipeline with salt-stripped stable cache keys |
| **`io.github.kyant0:capsule`** (`Kyant0/Capsule`) | Apache-2.0 | Continuous G2 curvature superellipse shapes (Squircle) |
| **`io.github.kyant0:backdrop`** (`Kyant0/AndroidLiquidGlass`) | Apache-2.0 | Optional API 33+ optical lens refraction and Liquid Glass backdrop effects |
| **`com.mocharealm.accompanist`** (`lyrics-core`, `lyrics-ui`, from `6xingyv/accompanist-lyrics-ui`) | Apache-2.0 | Native Compose TTML / ELRC / LRC model and word-by-word lyrics foundation (`minSdk = 29`) |
| **`io.github.moriafly:salt-ui`** (`Moriafly/SaltUI`, optional / reference) | Apache-2.0 | Low-recomposition gesture controls and adaptive window patterns |
| **`com.mikepenz.aboutlibraries`** (`mikepenz/AboutLibraries`) | Apache-2.0 | Compile-time license aggregation and in-app open-source attribution screen |
| **`square/leakcanary`** (`debugImplementation` only) | Apache-2.0 | Debug-only memory leak detection (completely excluded from Release builds) |
| **`tomakino/lyricon`** / **`xiaowine/Lyric-Getter`** | Apache-2.0 | Optional status-bar / live-island lyric provider APIs |
| **`HChenX/SuperLyricApi`** | LGPL-2.1 | Optional status-bar lyric provider API |
| **JUnit 4** (`junit:junit`, test scope only) | EPL-1.0 | JVM unit testing framework |

### Vendored `mochi-compose` Clean-Room Composite Build

- WeiloX integrates **[`feice11/mochi-compose`](https://github.com/feice11/mochi-compose)** as a local Gradle Composite Build (`third-party/mochi-compose`) under **Apache-2.0** (core & iOS modules, plus **Cresto** overscroll) and **MIT** (`ionic-team/ionicons` `8.1.0`).
- To maintain strict `GPL-3.0-or-later` compatibility, all 5 upstream non-open-source liquid glass files and their shader/uniform drivers were completely removed and replaced with a clean-room **Apache-2.0** implementation built on `io.github.kyant0:backdrop:1.0.6`. Full details and license texts are located in [`third-party/mochi-compose/THIRD_PARTY_NOTICES.md`](./third-party/mochi-compose/THIRD_PARTY_NOTICES.md) and [`third-party/mochi-compose/LICENSE`](./third-party/mochi-compose/LICENSE).

### Bundled FFmpeg audio fallback

- The **AndroidX Media3 `decoder_ffmpeg` 1.11.1** Java renderer and JNI bridge are **Apache-2.0**, copyright The Android Open Source Project. The source is pinned to commit `8c6678b657ede1e7883fc164ef73ed483c7796c3`. [Apache-2.0 license](./core/playback/third_party/ffmpeg/LICENSE-Media3-Apache-2.0.txt)
- **FFmpeg 8.1.2** supplies the separately replaceable shared libraries `libavcodec.so`, `libavutil.so`, and `libswresample.so` for `arm64-v8a` and `x86_64` under **LGPL-2.1-or-later**, copyright the FFmpeg developers. GPL, version 3, nonfree, and external libraries are disabled. The complete corresponding FFmpeg source, upstream signature, checksums, and build and replacement instructions accompany these libraries. [LGPL 2.1 license](./core/playback/third_party/ffmpeg/COPYING.LGPLv2.1) · [Corresponding source and instructions](./core/playback/third_party/ffmpeg/README.md)

---

## 4. Module-Level Open-Source Reference & Porting Attribution

Whenever code or architectural patterns are adapted from the following upstream repositories, original copyright headers and modification notes must be preserved in the respective source files:

| Upstream Project | License | Target Module(s) | Scope & Boundary |
| :--- | :--- | :--- | :--- |
| **`android/nowinandroid`** | Apache-2.0 | `build-logic` | Multi-module Gradle Kotlin DSL Convention Plugins structure |
| **`CraftWorksMC/Chora`** | Apache-2.0 | `:core:subsonic`, `:core:playback` | OpenSubsonic REST DTO modeling, salt/token authentication patterns, home aggregation, and Android Auto `MediaLibrarySession.Callback` browse tree |
| **`MeiloX/MeiloX`** | GPL-3.0 | `:core:designsystem-am`, `:core:playback`, `:app` | Compose full-screen player container layering, AGSL fluid cover shader tuning, and status-bar lyric bridge (third-party streaming plugins excluded) |
| **`OuterTune/OuterTune`** & **`mostafaalagamy/Metrolist`** | GPL-3.0 | `:core:playback`, `:core:database` | Media3 dual `SimpleCache` separation (streaming cache vs. offline downloads), Room queue persistence/restore state machine, audio focus handling, and `DefaultLoadControl` tuning (InnerTube protocol excluded) |
| **`emylfy/Accord`** & **`FoedusProgramme/Gramophone`** | GPL-3.0 / GPL-3.0-or-later | `:core:playback`, `:core:lyrics`, `:app` | Backend-only reference/porting for Media3 service lifecycle, Gapless playback, ReplayGain audio processing, TTML/LRC parsing, and R8 Full Mode shrinking rules (XML/View UI is not copied) |
| **`eddyizm/tempus`** & **`ultrasonic/ultrasonic`** | GPL-3.0 | `:core:subsonic`, `:core:database` | Backend-only reference for offline scrobble persistence/retry queue, self-signed SSL certificate handling, reverse-proxy subpath normalization, and multi-folder Subsonic compatibility (XML/View UI is not copied) |
| **`Moriafly/SaltUI`** | Apache-2.0 | `:core:designsystem-am` | Collapsing large-title top bar behavior and low-recomposition gesture slider ideas |
| **`amll-dev/amll-ttml-db`** | CC0-1.0 | `:core:lyrics` | Optional runtime-only online TTML lyric source (never packaged inside the APK) |
