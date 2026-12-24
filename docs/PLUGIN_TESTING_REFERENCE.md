# WeiloX Plugin Testing Framework Reference (Matrix, Schemas & Extension)

> **Plugin Testing Doc Suite (Read by Purpose)**
> - **Deep reference & framework extension (this file)**: architecture & safety guarantees, 3-layer/5-capability/9-suite/root-cause taxonomy, complete 51-hook + 2 LX enhancer matrix, opaque `entityRef` chaining, playback context restore, `PluginLyricsParseInspector`, JSON schemas, and contributor 6-file hook parity checklist.
> - **Daily testing & workflows**: [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md)
> - **Related guides**: [ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md) · [ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md) · [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](./PLUGIN_DEVELOPMENT_GUIDE.en.md) · [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md).

---

## 1. Architecture & Safety Guarantees

### 1.1 Module Layering

The plugin testing framework strictly respects WeiloX's unidirectional module graph:

| Module | Role in Plugin Testing |
| :--- | :--- |
| `:core:source` | Pure-JVM shared contracts (`PluginTestCoreContracts.kt`, `PluginTestReportContracts.kt`), canonical 51 primary hooks + 2 LX enhancer actions catalog (`PluginTestHookCatalog`), and privacy sanitizer (`PluginTestSanitizer`). |
| `:core:plugin-runtime` | Offline JVM QuickJS contract test CLI (`PluginContractTestCli` / `PluginContractTestRunner`, Gradle task `:core:plugin-runtime:testPluginContract`) and `PluginRuntimeTestBridge`. |
| `:core:lyrics` | Real host lyrics parser inspection (`PluginLyricsParseInspector`) comparing raw `PluginRawLyrics` against parsed `LyricsTrack` with timestamp anomaly detection. |
| `:core:automation` | 0-Compose engine housing `PluginTestCaseRegistry` (`@IntoSet PluginTestCaseContributor`), `PluginTestPlanValidator`, `PluginTestEntityRefCache`, serial `PluginTestRunner`, `PluginTestToolDispatcher`, and all `12` multibound `plugin.*` `AutomationToolContributor` tools. |
| `:app` | Narrow host SPI implementations (`AppPluginTestRuntimeSpi`, `AppPluginPlaybackTestSpi`, `AppPluginIntegrationTestSpi`) bound via `AppPluginTestSpiModule`, plus Settings UI controls (`AdbPluginTestScopeSection`) and release-compatible `WeiloDebugContentProvider` / `WeiloPluginDevContentProvider`. |

### 1.2 Hard Security & Production Safety Guarantees

- **Release APK compatible & default OFF**: Both `WeiloDebugContentProvider` (`${applicationId}.debug` -> `com.amplayer.navidrome.debug`) and `WeiloPluginDevContentProvider` (`${applicationId}.plugins` -> `com.amplayer.navidrome.plugins`) are registered in `app/src/main/AndroidManifest.xml` so plugin testing works on signed Release APKs without special test builds, while remaining **strictly OFF by default** until a human explicitly starts a session or configures pre-authorization in **Settings -> System -> ADB Test Session**.
- **Shell UID `2000` only**: `AdbCallerGuard` permits **only `adb shell` (UID `2000`)** (and the host app's own UID only when explicitly permitted in local instrumentation). `root` (UID `0`), isolated processes (`:source_sandbox`, UID `99000..99999`), and all third-party applications are rejected with `caller_denied`.
- **Zero arbitrary code, file, or network execution**: `PluginTestPlanValidator` allows only registered host `caseId` entries and rejects forbidden parameter keys (`__eval`, `eval`, `script`, `code`, `js`, `javascript`, `function`, `fn`, `filepath`, `file_path`, `localpath`, `local_path`, `rawurl`, `raw_url`, `arbitraryurl`, `arbitrary_url`, `shell`, `command`, `cmd`). There is no arbitrary JS eval, no local filesystem access, and no unrestricted HTTP proxy.
- **Zero secret or opaque-payload exposure**: `PluginTestSanitizer` and `PluginDiagnosticRedactor` strip cookies, tokens, `Authorization` headers, passwords, secrets, plaintext `userVariables`, `sourcePayloadJson`, `rawPayload`, DRM keys/license payloads (`drmKey`, `licenseBase64`, `keyRequestBase64`), `poToken`, `ustreamer`, and `protectedMediaBytes` from all tool parameters, diagnostic logs, and reports. `plugin.inspect` exposes only boolean key presence (`userVariablePresence: Map<String, Boolean>`).
- **Rate-limit & traffic isolation**:
  - `PluginTestRunner` executes all runs serially (`serialMutex`), never spawning concurrent floods against upstream servers.
  - Automated test traffic runs on `PluginTrafficPriority.LOW` (`PriorityPermitGate.MAX_LOW_CONCURRENT_PERMITS = 1`), yielding to foreground user requests (`HIGH` / `NORMAL`).
  - Per-run HTTP request budget defaults to `40` (max `200`; per-step cap `8`).
  - Upstream `429` / `RATE_LIMITED` responses record the **full** server-provided `Retry-After` cooldown window in `PluginRateLimitStateStore`.
  - Any `RATE_LIMITED` / HTTP `429`, `VERIFICATION_REQUIRED`, or `AUTH_EXPIRED` signal immediately **circuit-breaks** the run (`circuitBroken = true`), marking remaining steps `blocked` without issuing further upstream requests.

### 1.3 Independent Scopes, Per-`pluginId` Pre-Auth & `SelfElevationGuard`

| Scope Enum | Wire Name | Purpose & Pre-Auth Policy |
| :--- | :--- | :--- |
| `PLUGIN_TEST_READ` | `plugin_test_read` | Base scope required by all `12` `plugin.*` tools and non-destructive contract/runtime reads. Supports optional **per-`pluginId` pre-authorization** via `allowedPluginTestIds` stored atomically in private `context.noBackupFilesDir/adb_automation_preauth.json` (excluded from Android Auto Backup and WeiloX Backup v5). |
| `PLUGIN_TEST_PLAYBACK` | `plugin_test_playback` | Required for real playback verification (`runtime.playback.e2e`) and `integration.ui.playback_sync`. **Hard-forbidden in pre-auth** (`PREAUTH_FORBIDDEN_SCOPES`): stripped by `AdbPreAuthConfig.sanitized()` and rejected by `start_session` with `self_elevation_forbidden`. |
| `PLAYLIST_WRITE` | `playlist_write` | Required in addition to `plugin_test_read` **and** an in-memory per-`(serverId, accountRef)` playlist write grant for the 10 account/playlist mutation hooks. **Hard-forbidden in pre-auth** (`PREAUTH_FORBIDDEN_SCOPES`). |

- **Pre-auth ceiling enforcement**: When an ADB session is auto-started via pre-authorization with `plugin_test_read`, `AdbPreAuthSessionController.activePreAuthPluginTestCeiling()` restricts all `plugin.*` operations strictly to plugins in `allowedPluginTestIds` (`scope_denied` for any other `pluginId`). Manually started in-UI sessions with `plugin_test_read` have no pre-auth plugin ceiling.
- **Self-elevation protection**: `SelfElevationGuard` returns `self_elevation_forbidden` (`403`) if any automation call or plan parameter targets `allowed_plugin_test`, `plugin_test_preauth`, `plugin_test_allowlist`, `grant_plugin_test`, `enable_plugin_test`, `set_plugin_test`, or any session/pre-auth/MCP control. Revoking auto-start authorization in Settings UI immediately ends the active session and clears `allowedPluginTestIds`.

---

## 2. Layers, Capability Classifications, Suites & Root-Cause Taxonomy

### 2.1 Strict 3-Layer Separation (`PluginTestLayer`)

Load/manifest validation, sandbox execution, and full UI/diagnostics consistency are never conflated:

| Layer (`wireName`) | What It Tests | Network / Playback / UI Impact |
| :--- | :--- | :--- |
| `contract` | Package integrity, manifest metadata, `minHostVersion` SemVer compatibility, networkPolicy, and actual exported hook signatures. | Zero business mutations; offline-capable via `:core:plugin-runtime:testPluginContract`. |
| `runtime` | Real QuickJS sandbox execution of exported hooks, decoupled real playback lifecycle (`runtime.playback.e2e`), host lyrics parse comparison (`runtime.lyrics.parse`), and `bypassCache=true` isolation (`runtime.regression.cache_isolation`). | Bounded `LOW`-priority HTTP requests (and optional real playback with context restore). |
| `integration` | End-to-end host UI consistency and optional diagnostics bundle correlation (`trace` / `shots` / `video`) via `integration.ui.plugin_browse`, `integration.ui.search_consistency`, and `integration.ui.playback_sync`. | Requires `ui_read_nav` + `diagnostics` (+ `plugin_test_playback` for playback sync). |

When running a built-in suite without a `layer` filter, `PluginTestCaseRegistry.casesForSuite` always orders `contract` first, then `runtime`, then `integration` for clean failure isolation.

### 2.2 Five Capability Classifications (`PluginHookAvailability`)

`plugin.capabilities` classifies every hook strictly from **actual inspected hook exports** (never inferred from coarse capability flags), granted scopes, auth state, and `hasSeedData`:

| Classification (`wireName`) | Meaning |
| :--- | :--- |
| `auto_supported` | Hook is exported, all required scopes and auth state are satisfied, and it can run automatically right now. |
| `requires_seed_data` | Hook is exported and authorized, but needs an opaque `entityRef` or explicit seed parameters (`hasSeedData = false`). |
| `requires_extra_scope` | Hook is exported, but the active session lacks a required scope (e.g., `playlist_write`). |
| `requires_human_interaction` | Hook inherently requires direct user action (`logout`, `qrAuth.createQr`, `qrAuth.pollQr`) or requires an authenticated plugin account while `authLoggedIn = false`. |
| `unsupported_with_reason` | Plugin does not export this hook (or LX enhancer action); `reason` names the missing export. |

### 2.3 Nine Built-In Suites (`PluginTestSuiteId`)

| Suite (`wireName`) | Purpose |
| :--- | :--- |
| `smoke` | Default suite. Fast manifest, capability inspection, and non-destructive primary read sanity checks. |
| `search` | Search, autocomplete suggestions, discovery charts/tags, and catalog detail hooks. |
| `playback` | Stream URL resolution (`getMediaSource` / `lx.musicUrl`), quality catalog, DRM license contract, and real playback E2E (`runtime.playback.e2e`). |
| `lyrics` | Lyric hook contract (`getLyric` / `lx.lyric`), host lyrics parser comparison (`runtime.lyrics.parse`), and playback lyrics sync integration. |
| `library` | Account library reads, podcasts, custom library/home sections, and authorized playlist/account mutations. |
| `auth` | Authentication status (`getAuthStatus`), account library auth checks, and human-interaction boundary checks (`logout`, `qrAuth.*`). |
| `compatibility` | Manifest schema, `minHostVersion` SemVer range, network policy, `getShareLink`/`getShareUrl` alias, DRM, and declarative extension compatibility. |
| `regression` | Chained opaque entity flows, `bypassCache=true` stale-cache isolation (`runtime.regression.cache_isolation`), playback/lyrics regression, and rate-limit safety. |
| `full` | Comprehensive suite spanning all available layers and hooks for the plugin kind. |

### 2.4 Failure Root-Cause Taxonomy (`PluginTestRootCauseCategory`)

`PluginTestHookCatalog.classifyRootCause` deterministically maps execution signals into 11 verified root-cause categories, falling back to `unverified_root_cause` whenever evidence is insufficient:

| Root Cause (`wireName`) | Trigger Signals |
| :--- | :--- |
| `manifest_error` | Manifest or package validation failure (`failedStage` contains `manifest` / `package`), SemVer incompatibility. |
| `js_syntax_or_runtime_error` | `SCRIPT_ERROR` or `failedStage` contains `js_` / `sandbox`. |
| `hook_implementation_error` | `UNAVAILABLE`, `UNSUPPORTED`, or `failedStage` contains `hook`. |
| `upstream_platform_error` | `NETWORK`, `TIMEOUT`, `GEO_RESTRICTED`, `SUBSCRIPTION_REQUIRED`, HTTP `403`, or HTTP `>= 500`. |
| `auth_expired_or_missing` | `AUTH_EXPIRED`, `AUTH_REQUIRED`, `VERIFICATION_REQUIRED`, HTTP `401`, or unauthenticated account hook. |
| `rate_limited` | `RATE_LIMITED` or HTTP `429` (triggers immediate run circuit-break). |
| `contract_mismatch` | Failed `PluginTestContractCheck`, failed declarative assertion, unknown/cross-scope `entityRef`, or unrecognized hook export. |
| `host_parse_failure` | `INVALID_RESPONSE`, host lyrics parser failure (`PluginLyricsParseInspector`), or `failedStage` contains `parse`. |
| `stale_cache_interference` | `bypassCache=true` still returned `cacheHit=true`, or an `entityRef` expired in host cache. |
| `playback_engine_error` | `PlaybackController` / Media3 error, `playingObserved=false`, or `failedStage` contains `playback_engine` / `media3`. |
| `ui_or_data_inconsistency` | Integration check detected UI state inconsistent with plugin data (`uiConsistent=false`). |
| `unverified_root_cause` | Fallback when no deterministic signal matches; never fabricates a specific root cause. |

**Run & Step Statuses**:
- `PluginTestRunStatus`: `running`, `succeeded`, `failed`, `cancelled`, `partial`.
- `PluginTestStepStatus`: `passed`, `failed`, `skipped`, `blocked`, `cancelled`.

---

## 3. Complete Hook Coverage Matrix (51 Primary Hooks + 2 LX Enhancer Actions)

Single-sourced from `PluginTestHookCatalog` (`core/source/src/main/kotlin/com/amplayer/navidrome/core/source/plugin/testing/PluginTestHookCatalog.kt`) and continuously verified against `docs/plugin-sdk/weilox-plugin.d.ts`, `PluginHookRegistry.kt`, `AppPluginTestRuntimeSpi`, and `docs/plugin-sdk/demo-plugin-pkg` by `PluginTestingFrameworkCoverageGuardTest`.

### 3.1 51 Primary Plugin Hooks (49 Top-Level + 2 `qrAuth` Nested)

| # | Hook Name (Aliases) | Domain | Seed | Auth | Human | Mutation | Required Scope | Default Suites |
| :-: | :--- | :--- | :-: | :-: | :-: | :-: | :--- | :--- |
| 1 | `search` | `search` | No | No | No | No | `plugin_test_read` | `smoke`, `search`, `regression`, `full` |
| 2 | `getSearchSuggestions` | `search` | No | No | No | No | `plugin_test_read` | `search`, `full` |
| 3 | `getRecommendSheetTags` | `discovery` | No | No | No | No | `plugin_test_read` | `smoke`, `search`, `full` |
| 4 | `getRecommendSheetsByTag` | `discovery` | Yes | No | No | No | `plugin_test_read` | `search`, `full` |
| 5 | `getTopLists` | `discovery` | No | No | No | No | `plugin_test_read` | `smoke`, `search`, `full` |
| 6 | `getTopListDetail` | `discovery` | Yes | No | No | No | `plugin_test_read` | `search`, `full` |
| 7 | `getAlbumInfo` | `catalog` | Yes | No | No | No | `plugin_test_read` | `search`, `regression`, `full` |
| 8 | `getMusicSheetInfo` | `catalog` | Yes | No | No | No | `plugin_test_read` | `search`, `library`, `full` |
| 9 | `getArtistWorks` | `catalog` | Yes | No | No | No | `plugin_test_read` | `search`, `regression`, `full` |
| 10 | `getArtistInfo` | `catalog` | Yes | No | No | No | `plugin_test_read` | `search`, `full` |
| 11 | `getArtistSections` | `catalog` | Yes | No | No | No | `plugin_test_read` | `search`, `compatibility`, `full` |
| 12 | `getArtistSectionItems` | `catalog` | Yes | No | No | No | `plugin_test_read` | `search`, `full` |
| 13 | `importMusicSheet` | `import` | Yes | No | No | No | `plugin_test_read` | `library`, `full` |
| 14 | `importMusicItem` | `import` | Yes | No | No | No | `plugin_test_read` | `library`, `full` |
| 15 | `getShareLink` (`getShareUrl`) | `share` | Yes | No | No | No | `plugin_test_read` | `compatibility`, `full` |
| 16 | `getMediaSource` | `playback` | Yes | No | No | No | `plugin_test_read` | `smoke`, `playback`, `regression`, `full` |
| 17 | `acquireDrmLicense` | `playback` | Yes | No | No | No | `plugin_test_read` | `playback`, `compatibility`, `full` |
| 18 | `getLyric` | `lyrics` | Yes | No | No | No | `plugin_test_read` | `lyrics`, `regression`, `full` |
| 19 | `getAvailableQualities` | `playback` | Yes | No | No | No | `plugin_test_read` | `playback`, `full` |
| 20 | `getAuthStatus` | `auth` | No | No | No | No | `plugin_test_read` | `smoke`, `auth`, `full` |
| 21 | `logout` | `auth` | No | Yes | Yes | Yes | `plugin_test_read` | `auth`, `full` |
| 22 | `qrAuth.createQr` | `auth` | No | No | Yes | No | `plugin_test_read` | `auth`, `full` |
| 23 | `qrAuth.pollQr` | `auth` | Yes | No | Yes | No | `plugin_test_read` | `auth`, `full` |
| 24 | `getUserPlaylists` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `auth`, `full` |
| 25 | `getUserLikedSongs` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 26 | `getUserLikedSongIds` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 27 | `getUserSavedAlbums` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 28 | `getUserFollowedArtists` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 29 | `getUserRecentSongs` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 30 | `getDailyRecommendSongs` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 31 | `getDailyRecommendPlaylists` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 32 | `getPersonalFm` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 33 | `getPlayQueue` | `library` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 34 | `setSongLiked` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 35 | `setSongRating` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 36 | `savePlayQueue` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 37 | `checkCollectionSaved` | `library` | Yes | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 38 | `setCollectionSaved` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 39 | `createPlaylist` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 40 | `deletePlaylist` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 41 | `addSongsToPlaylist` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 42 | `removeSongsFromPlaylist` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 43 | `renamePlaylist` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 44 | `reorderPlaylistTracks` | `mutation` | Yes | Yes | No | Yes | `playlist_write` | `library`, `full` |
| 45 | `getPodcastInfo` | `podcast` | Yes | No | No | No | `plugin_test_read` | `library`, `full` |
| 46 | `getPodcastEpisodes` | `podcast` | Yes | No | No | No | `plugin_test_read` | `library`, `full` |
| 47 | `getUserSubscribedPodcasts` | `podcast` | No | Yes | No | No | `plugin_test_read` | `library`, `full` |
| 48 | `getRecommendPodcasts` | `podcast` | No | No | No | No | `plugin_test_read` | `smoke`, `library`, `full` |
| 49 | `getLibrarySections` | `extension` | No | No | No | No | `plugin_test_read` | `library`, `compatibility`, `full` |
| 50 | `getLibrarySectionItems` | `extension` | Yes | No | No | No | `plugin_test_read` | `library`, `full` |
| 51 | `getHomeSections` | `extension` | No | No | No | No | `plugin_test_read` | `smoke`, `library`, `compatibility`, `full` |

### 3.2 2 LX Music v2.0+ Enhancer Actions

| # | Action Name (Alias) | Domain | Seed | Required Scope | Default Suites |
| :-: | :--- | :--- | :-: | :--- | :--- |
| 1 | `lx.musicUrl` (`musicUrl`) | `lx_enhancer` | Yes | `plugin_test_read` | `smoke`, `playback`, `compatibility`, `full` |
| 2 | `lx.lyric` (`lyric`) | `lx_enhancer` | Yes | `plugin_test_read` | `smoke`, `lyrics`, `compatibility`, `full` |

---

## 4. Opaque `entityRef` Chaining, Playback Restore & Lyrics Parse Inspection

### 4.1 Opaque `entityRef` Cache (`PluginTestEntityRefCache`)

Chained flows (`search` -> `getAlbumInfo` / `getArtistWorks` -> `getMediaSource` -> `runtime.playback.e2e` -> `runtime.lyrics.parse`) often require plugin-internal opaque payloads (`sourcePayloadJson`). WeiloX keeps `sourcePayloadJson` strictly in host memory:
- Produced entities are cached under opaque handles (`ref_1`, `ref_2`, ...) returned in `step.emittedEntityRefs`.
- Each handle is bound to `(pluginId, serverId, accountRef)` with a 5-minute monotonic TTL (`DEFAULT_TTL_MS = 300_000`), bounded to `32` scopes x `128` entries per scope.
- Cross-plugin, cross-server, or cross-account handle reuse fails immediately at `entity_ref_isolation` (`contract_mismatch`).
- All cached refs are immediately invalidated on session revocation, plugin reload (`invalidatePlugin`), account switch (`onAccountChanged`), or run cancellation (`invalidateRun`).
- Inside a `PluginDeclarativeTestPlan`, set `outputRefAlias` on a producer step (which binds its first emitted ref) and reference it in later steps via `inputRefBindings` (e.g., `{"entityRef": "first_song"}`). Forward or unknown aliases are rejected before execution starts.

### 4.2 Cancellation-Safe Playback Context Restoration (`restorePlaybackContext = true`)

Whenever a run includes a step requiring `plugin_test_playback` (such as `runtime.playback.e2e`) and `restorePlaybackContext` is `true` (default):
1. `PluginTestRunner` calls `AppPluginPlaybackTestSpi.capturePlaybackContext()` before executing steps, snapshotting the user's queue, `currentIndex`, `sourceContext`, `wasPlaying`, `positionMs`, and `shuffleEnabled`.
2. `runtime.playback.e2e` drives the real `PlaybackController` to verify buffering, playing state, real position progression, optional pause/resume (`verifyPauseResume`), optional seek (`seekTargetMs`), and optional lyrics sync (`verifyLyricsSync`) — strictly decoupled from `getMediaSource` URL resolution and never touching DRM keys or protected media bytes.
3. In `finally` under `withContext(NonCancellable)`, `AppPluginPlaybackTestSpi.restorePlaybackContext()` restores the user's prior queue, position, and play/pause state even if the test fails, circuit-breaks, or is cancelled.

### 4.3 Host Lyrics Parser Comparison (`PluginLyricsParseInspector`)

`runtime.lyrics.parse` calls the plugin's `getLyric` hook and hands the raw payload to `PluginLyricsParseInspector` (`:core:lyrics`), comparing `PluginLyricsRawSummary` (`hasStructuredLines`, `structuredLineCount`, `hasRawYrc`, `hasRawLrc`, `hasTranslation`, `isEmpty`) against the real host-parsed `LyricsTrack` (`PluginLyricsParseComparison`):
- **Detected `parserFormat` values**: `structured_word`, `structured_line`, `yrc`, `lrc`, `elrc`, `ttml`, `srt`, `plain`, `empty`, `unparsed`.
- **Parsed metrics**: `totalLineCount`, `contentLineCount`, `interludeLineCount`, `isSynced`, `isWordByWord`, `wordTimedLineCount`, `translatedLineCount`, `romanizedLineCount`, `hasTranslation`, `hasRomanization`.
- **Timestamp anomaly checks**: Detects non-monotonic line `startTimeMs`, `endTimeMs < startTimeMs`, word timestamps preceding line start (beyond 1s tolerance) or regressing, timestamps exceeding 24 hours, and interlude-only results. Any empty parse or timestamp anomaly fails at `host_lyrics_parse` with `rootCauseCategory = "host_parse_failure"`.

---

## 5. Machine-Readable Schemas & Examples

Call `plugin.test.schema` at runtime to retrieve live Draft-07 JSON schemas (`declarativePlanSchemaJson` and `reportSchemaJson`).

### 5.1 `PluginDeclarativeTestPlan` Constraints & Example

- **Limits**: `schemaVersion` must be `1`; `steps` count `1..64` (`MAX_ALLOWED_STEPS`); `maxHttpRequests` `1..200` (`DEFAULT_MAX_HTTP_REQUESTS = 40`).
- **Allowed `assertions[].field`**: `status`, `entityCount`, `httpStatus`, `businessErrorCode`, `contractAllPassed`, `cacheHit`, `layer`, `actual`.
- **Allowed `assertions[].operator`**: `eq`, `neq`, `gte`, `lte`, `contains`, `not_empty`.

```json
{
  "schemaVersion": 1,
  "planId": "e2e_search_play_lyrics_01",
  "pluginId": "demo_music_source",
  "description": "Chain search -> mediaSource -> real playback -> host lyrics parse comparison",
  "stopOnFirstFailure": false,
  "restorePlaybackContext": true,
  "maxHttpRequests": 25,
  "steps": [
    {
      "stepId": "s1_search",
      "caseId": "runtime.hook.search",
      "layer": "runtime",
      "params": { "query": "Nocturne", "type": "music", "page": "1" },
      "outputRefAlias": "first_song",
      "assertions": [
        { "field": "status", "operator": "eq", "expected": "passed" },
        { "field": "entityCount", "operator": "gte", "expected": "1" }
      ]
    },
    {
      "stepId": "s2_media",
      "caseId": "runtime.hook.getMediaSource",
      "layer": "runtime",
      "inputRefBindings": { "entityRef": "first_song" },
      "assertions": [
        { "field": "contractAllPassed", "operator": "eq", "expected": "true" }
      ]
    },
    {
      "stepId": "s3_playback",
      "caseId": "runtime.playback.e2e",
      "layer": "runtime",
      "inputRefBindings": { "entityRef": "first_song" },
      "params": { "seekTargetMs": "15000", "verifyPauseResume": "true", "verifyLyricsSync": "true" }
    },
    {
      "stepId": "s4_lyrics",
      "caseId": "runtime.lyrics.parse",
      "layer": "runtime",
      "inputRefBindings": { "entityRef": "first_song" },
      "assertions": [
        { "field": "status", "operator": "eq", "expected": "passed" },
        { "field": "entityCount", "operator": "gte", "expected": "1" }
      ]
    }
  ]
}
```

### 5.2 `PluginTestRunReport` & `PluginTestStepReport` Example

Both offline `:core:plugin-runtime:testPluginContract` and on-device `plugin.test.run` / `plugin.test.suite` / `plugin.test.result` / `plugin.test.report` emit this shared `:core:source` schema:

```json
{
  "protocolVersion": 1,
  "requestId": "ptf-req-001",
  "runId": "ptf_1",
  "pluginId": "demo_music_source",
  "pluginName": "Demo Music Source",
  "pluginVersion": "1.0.0",
  "contentSha256": "a1b2c3d4e5f6...",
  "hostVersion": "2.0.51",
  "suiteId": null,
  "planId": "e2e_search_play_lyrics_01",
  "status": "succeeded",
  "startedAtEpochMs": 1766489000000,
  "finishedAtEpochMs": 1766489004210,
  "durationMs": 4210,
  "totalSteps": 4,
  "passedSteps": 4,
  "failedSteps": 0,
  "skippedSteps": 0,
  "blockedSteps": 0,
  "cancelledSteps": 0,
  "circuitBroken": false,
  "circuitBreakReason": null,
  "layerSummaries": [
    { "layer": "runtime", "total": 4, "passed": 4, "failed": 0, "skipped": 0, "blocked": 0, "cancelled": 0 }
  ],
  "rootCauseCounts": {},
  "steps": [
    {
      "requestId": "ptf-req-001",
      "runId": "ptf_1",
      "stepId": "s1_search",
      "caseId": "runtime.hook.search",
      "hookName": "search",
      "layer": "runtime",
      "status": "passed",
      "pluginId": "demo_music_source",
      "pluginVersion": "1.0.0",
      "contentSha256": "a1b2c3d4e5f6...",
      "hostVersion": "2.0.51",
      "protocolVersion": 1,
      "sanitizedParams": { "query": "Nocturne", "type": "music", "page": "1" },
      "expected": "non-empty search result",
      "actual": "returned 10 item(s)",
      "durationMs": 320,
      "httpRequestCount": 1,
      "retryCount": 0,
      "networkError": null,
      "httpStatus": 200,
      "businessErrorCode": null,
      "cacheHit": false,
      "cooldownState": null,
      "entityCount": 10,
      "emittedEntityRefs": ["ref_1", "ref_2"],
      "contractChecks": [
        { "checkId": "search_items_valid", "passed": true, "expected": ">= 1 song", "actual": "10 songs", "message": null }
      ],
      "failedStage": null,
      "rootCauseCategory": null,
      "verifiableFixHints": [],
      "logWindowStartMs": 1766489000000,
      "logWindowEndMs": 1766489000320,
      "diagnosticsArtifactUri": null,
      "skipReason": null
    }
  ],
  "logWindowStartMs": 1766489000000,
  "logWindowEndMs": 1766489004210,
  "diagnosticsArtifactUri": null
}
```

---

## 6. Contributor Guide: Adding Tests for New Plugin Hooks

The testing framework is designed for **zero-central-edit extensibility** (`@IntoSet PluginTestCaseContributor`) guarded permanently by `PluginTestingFrameworkCoverageGuardTest`.

### 6.1 Adding Domain-Specific Test Cases via `@IntoSet PluginTestCaseContributor`

To add a custom contract, runtime, or integration test case without modifying `PluginTestRunner`, `PluginTestCaseRegistry`, or `PluginTestToolDispatcher`:

```kotlin
@Singleton
class MyFeaturePluginTestContributor @Inject constructor() : PluginTestCaseContributor {
    override val contributorId: String = "feature.my_feature.plugin_tests"

    override fun cases(): List<PluginTestCaseDefinition> = listOf(
        PluginTestCaseDefinition(
            caseId = "runtime.my_feature.probe",
            title = "Verify my_feature plugin hook output",
            description = "Runs myNewHook with sanitized seed params and checks contract invariants",
            hookName = "myNewHook",
            pluginKind = PluginKind.PRIMARY,
            layer = PluginTestLayer.RUNTIME,
            suites = setOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
            executor = { ctx ->
                PluginTestCaseExecutionResult(
                    status = PluginTestStepStatus.PASSED,
                    expected = "valid output",
                    actual = "ok",
                )
            },
        ),
    )
}
```

Bind it in your feature's Hilt module:

```kotlin
@Binds
@IntoSet
abstract fun bindMyFeaturePluginTestContributor(
    impl: MyFeaturePluginTestContributor,
): PluginTestCaseContributor
```

Once bound, the new case is automatically discovered by `plugin.test.catalog`, described by `plugin.test.schema`, callable by `plugin.test.run`, and included in matching suites of `plugin.test.suite`.

### 6.2 Mandatory 6-File Parity Checklist When Adding a New Plugin Hook

Whenever a new canonical WeiloX plugin hook (or LX enhancer action) is introduced, update all six locations so `PluginTestingFrameworkCoverageGuardTest` passes with 100% parity:

1. **SDK TypeScript declarations**: Add the optional hook signature to `WeiloXPlugin` (or `PluginQrAuthSpec` / `LxSourceConfig.actions`) in `docs/plugin-sdk/weilox-plugin.d.ts`.
2. **Runtime hook registry**: Add the hook constant and register it in `ALL_HOOKS` inside `core/plugin-runtime/src/main/kotlin/com/amplayer/navidrome/core/pluginruntime/adapter/PluginHookRegistry.kt`.
3. **Shared testing catalog**: Add the `PluginTestHookDescriptor` entry to `PRIMARY_HOOKS` (or `LX_ENHANCER_ACTIONS`) in `core/source/src/main/kotlin/com/amplayer/navidrome/core/source/plugin/testing/PluginTestHookCatalog.kt` (`BuiltInPluginContractTestContributor` and `BuiltInPluginRuntimeTestContributor` generate `contract.hook.<name>` and `runtime.hook.<name>` automatically from this catalog).
4. **Host runtime SPI dispatcher**: Add real hook dispatch (never a silent fallthrough) to either `app/src/main/kotlin/com/amplayer/navidrome/automation/plugintest/AppPluginTestCatalogHooks.kt` or `app/src/main/kotlin/com/amplayer/navidrome/automation/plugintest/AppPluginTestAccountAndMutationHooks.kt` (used by `AppPluginTestRuntimeSpi.kt`; the two `SUPPORTED_HOOKS` sets must remain disjoint).
5. **Clean-room reference plugin**: Export a clean-room implementation (using `example.com` only, zero real third-party domains, zero `localhost` IP literals) in `docs/plugin-sdk/demo-plugin-pkg/src/index.js`.
6. **Verify parity & offline contract**:
   ```bash
   ./gradlew :app:testDebugUnitTest --tests "*PluginTestingFrameworkCoverageGuardTest" \
     :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg
   ```
