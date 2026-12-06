# Third-Party Notices

This vendored composite build (`third-party/mochi-compose`) contains **100% open-source code** under Apache-2.0 and MIT licenses, fully compatible with GPL-3.0-or-later.

## Removal of Upstream Non-Open-Source Glass Files

Upstream `mochi-compose` originally included 5 non-open-source files ported from `liquid.refract.im` (`LiquidShaders.kt`, `LiquidRecipe.kt`, `LiquidPress.kt`, `LiquidTracks.kt`, and bloom choreography in `MochiGlassGroup.kt`).

**All 5 of those files and their dependent shader/uniform drivers (`LiquidNode.kt`, `LiquidUniforms.kt`) have been completely removed from this vendored build** and replaced with a clean-room **Apache License 2.0** implementation built on `io.github.kyant0:backdrop:1.0.6` (`GlassBody.kt`, `GlassPressState.kt`, `MochiGlassGroup.kt`, and `MochiGlassTuning.kt`).

## Mochi Compose Core (`mochi-compose`, `mochi-ios`)

- **Project**: https://github.com/feice11/mochi-compose
- **License**: Apache License 2.0 (see [LICENSE](LICENSE))

## Kyant Backdrop (`AndroidLiquidGlass`)

- **Author**: Kyant
- **Artifact**: `io.github.kyant0:backdrop:1.0.6`
- **Project**: https://github.com/Kyant0/AndroidLiquidGlass
- **License**: Apache License 2.0 (see [LICENSE](LICENSE))

Backdrop capture and optical glass rendering in `mochi-compose/src/main/java/ui/feice/mochi/effect/glass/` (`MochiBackdrop.kt`, `GlassMotion.kt`, `MochiVibrant.kt`, `MochiGlassTuning.kt`, `MochiGlassGroup.kt`, `engine/GlassBody.kt`, `engine/GlassPressState.kt`) use `io.github.kyant0:backdrop:1.0.6`, including `MochiCombinedBackdrop` in `GlassMotion.kt`, which adapts upstream `CombinedBackdrop` while exposing constituent layers for rigid-motion tracking.

## Cresto / Glasense Overscroll

- **Authors**: Kyant & Nevoit (Nevodev/Cresto contributors)
- **Repository**: https://github.com/Nevodev/Cresto
- **Pinned revision**: `74564563a686106d76d7d9a403dd994a4fbcb6a7`
- **Source**: https://github.com/Nevodev/Cresto/tree/74564563a686106d76d7d9a403dd994a4fbcb6a7/glasense-ui/src/main/java/com/nevoit/glasense/core/interaction/overscroll
- **License**: Apache License 2.0 (see [`mochi-compose/src/main/resources/META-INF/mochi-compose/LICENSE-Cresto.txt`](mochi-compose/src/main/resources/META-INF/mochi-compose/LICENSE-Cresto.txt))

`mochi-compose/src/main/java/ui/feice/mochi/effect/overscroll/cresto/OffsetOverscrollEffect.kt` adapts `OffsetOverscrollEffect.kt` and the exponential progress formula from `util/ProgressConverter.kt`.

## Ionicons (`mochi-icons` module)

- **Version**: `8.1.0` (npm package `ionicons@8.1.0`, tarball SHA-256 `6ec604a301f9bb1a59ccc72a746cbb369bae87c5b45f6c67904dc878d9efb8b5`)
- **Project**: https://github.com/ionic-team/ionicons
- **License**: MIT, Copyright (c) 2015-present Ionic (see [`mochi-icons/src/main/assets/mochi-icons/LICENSE-ionicons.txt`](mochi-icons/src/main/assets/mochi-icons/LICENSE-ionicons.txt))
