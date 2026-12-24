# WeiloX ADB Automation Engine & Security Architecture

> **ADB Automation Doc Suite (Read by Purpose)**
> - **Engine maintenance & security model (this file)**: `:core:automation` internals, caller trust & pre-auth model, 12 scopes, 5 interrupt categories, `SelfElevationGuard`, idempotency ledger & rate-limit cooldowns, 9 diagnostic sources, ZIP binary layout, and Loopback MCP security guards.
> - **Daily usage & commands**: [ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md)
> - **Adding a new feature**: [ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md)
> - **Plugin testing (`plugin.*` tools & offline CLI)**: [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · **Repository rules**: [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md).

---

## 1. Architecture Overview

- **`:core:automation` (L1 0-Compose engine)**: Zero Compose, zero Room/Media3/OkHttp dependencies. Houses:
  - `AdbAutomationSessionManager` — in-memory session state machine, TTL expiry on a monotonic clock, independent scope toggles, per-account playlist grants, plugin dev allowlist, and in-memory 256-bit MCP bearer token hashing/verification.
  - `AdbPreAuthStore` & `AdbPreAuthSessionController` — atomic `noBackupFilesDir`-backed non-secret pre-authorization store (`adb_automation_preauth.json`) and ADB session auto-start/auto-renew controller enforcing foreground, unlocked, expiry, and scope ceiling checks.
  - `AdbPluginInstallCoordinator` — serialized binary plugin preview/install pipeline enforcing payload limits, `contentSha256` unchanged short-circuit, five security re-confirmation triggers, and redacted JSON results.
  - `AutomationLifecycleGuard` — volatile fast-path idle guard for 120Hz touch dispatch and strict 5-category interrupt separation across touch, foreground, window focus, keyguard lock, display interactivity, and sensitive screens.
  - `SelfElevationGuard` — hard policy boundary preventing automation from modifying `settings.adb_test_session*` or any pre-authorization controls, escalating scopes, extending expiry beyond authorized controls, approving plugin privilege prompts, toggling MCP, or reading raw bearer tokens.
  - `AutomationRequestRegistry` — bounded in-memory request tracking (`RUNNING`, `AWAITING_USER_CONFIRMATION`, `SUCCEEDED`, `FAILED`, `CANCELLED`) with `waitMs` result awaiting.
  - `AdbCallerGuard` — Shell-UID-2000-only caller verification, `requestId` validation (`^[A-Za-z0-9._-]{1,64}$`, rejecting `.` and `..`), and asynchronous UTF-8 `ParcelFileDescriptor` pipe streaming (`openUtf8ReadPipe`) to prevent binder pipe deadlocks.
  - `DebugProviderDispatcher` & `DebugSessionCallHandler` — pure JVM-testable URI and `call` router handling `session_status`, `start_session`, `renew_session`, `stop_session`, `act`, and `cancel`, delegating to optional `AutomationHostStateProvider`, `@IntoSet AutomationCommandExtension`, and `AutomationDiagnosticsCatalog`.
- **`:core:common` diagnostics primitives**:
  - `DiagnosticsGate` — single `@Volatile` bitmask (`BIT_NONE` when idle) so production hot paths incur zero allocation when diagnostics are inactive.
  - `DiagnosticsSource` (`@IntoSet`) and `DiagnosticsCorrelationContext` — pluggable diagnostic sources with per-source redaction policies and request correlation IDs.
- **`:app` host integration**:
  - Debug-only `ContentProvider` with authority `com.amplayer.navidrome.debug` (absent from release builds) and plugin dev `ContentProvider` with authority `com.amplayer.navidrome.plugins` (`${applicationId}.plugins`).
  - Settings entry at **Settings -> System -> ADB Test Session** (`SettingsSubPage.ADB_TEST_SESSION`) for human-only manual session control, optional ADB auto-start pre-authorization (`15` / `30` / `60` / `120` min; expiry `1 day` / `7 days` / `30 days` / `Permanent`), scope toggles, allowlisted dev plugin chip revocation, and two distinct revocation controls.

---

## 2. Authority, Caller Security & Pre-Authorization Model

- **ContentProvider authorities**:
  - `com.amplayer.navidrome.debug` — debug automation state, diagnostics, action dispatch, and session lifecycle control.
  - `com.amplayer.navidrome.plugins` (`${applicationId}.plugins`) — native binary plugin preview/install and result-query channel.
- **Permitted callers (Shell UID `2000` only)**: `AdbCallerGuard` permits **only `adb shell` (UID `2000`)** by default (plus the host app's own UID only when explicitly permitted for local instrumentation). `root` (UID `0`), isolated processes (`Process.isIsolated()` or UID `99000..99999`, including `:source_sandbox`), and all third-party applications are rejected by default with `caller_denied` / `SecurityException`.
- **`Binder.getCallingUid()` trust limitation**: Android reports the caller's UID (`2000` for `adb shell`), not the identity of a specific paired PC. Anyone with an active USB or wireless ADB shell on the device shares UID `2000`. Treat pre-authorization as a local developer convenience bounded by unlocked-device and foreground checks, not per-host cryptographic authentication.
- **Memory-only live sessions vs. `noBackupFilesDir` pre-authorization**:
  - Active session state, live grants, and MCP bearer tokens remain **strictly in memory** and vanish on revocation, TTL expiry, or process exit.
  - Optional ADB auto-start pre-authorization (`AdbPreAuthConfig`) is stored atomically in private `context.noBackupFilesDir/adb_automation_preauth.json`. It contains **non-secret bounds only** (default OFF, duration preset `15`/`30`/`60`/`120` min with default `30` min, expiry preset `1d`/`7d`/`30d`/`permanent` with default `7d`, `allowAutoRenew` default OFF, allowed scopes defaulting to `ui_read_nav` + `diagnostics` + `screenshots`, optional persisted dev `allowedPluginIds`, optional non-destructive plugin test allowlist `allowedPluginTestIds`, and scoped `allowedPlaylistReadAccounts`).
  - Because it lives in `noBackupFilesDir`, pre-authorization is excluded from Android Auto Backup, WeiloX Backup v5, DataStore, and SharedPreferences so grants never migrate across devices or backups.
- **Hard-forbidden pre-auth scopes (`PREAUTH_FORBIDDEN_SCOPES`)**: `playlist_write`, `playlist_nav`, `mcp_loopback`, and `plugin_test_playback` can **never** be pre-authorized; `AdbPreAuthConfig.sanitized()` strips them even if modified on disk, and `start_session` rejects them with `self_elevation_forbidden`.
- **Two distinct revocation operations**:
  1. **End Current Session** (UI button or `stop_session`): terminates only the active in-memory session and preserves pre-authorization settings.
  2. **Revoke Auto-Start Authorization** (human-only UI button calling `revokeAutoStartAuthorization()`): immediately terminates any active session **and** disables pre-authorization while clearing persisted `allowedPluginIds`, `allowedPluginTestIds`, and `allowedPlaylistReadAccounts`.

---

## 3. Twelve Independent Scopes

Starting a session from **ADB Test Session** enables `ui_read_nav` only; all other eleven scopes default to OFF and must be enabled individually by the user.

| Scope Enum | Wire Name | Purpose & Constraints |
| :--- | :--- | :--- |
| `UI_READ_NAV` | `ui_read_nav` | Default ON on session start. Grants `/v1/state` and read-only route/state inspection. |
| `UI_ACT` | `ui_act` | Required base scope for `call act` dispatch on non-protected targets. |
| `DIAGNOSTICS` | `diagnostics` | Grants `/v1/diagnostics/sources` and diagnostic source inspection. |
| `SCREENSHOTS` | `screenshots` | Permits automation-triggered screenshots while foreground, focused, unlocked, and off sensitive screens. |
| `SCREENRECORD` | `screenrecord` | Permits screen recording under the same lifecycle guards. **Privacy warning**: system notifications, overlays, or other visible content may be captured during recording. |
| `PLUGIN_INSTALL` | `plugin_install` | Permits allowlisted plugin dev updates; disabling clears the dev allowlist. Privilege escalations always require human confirmation. |
| `PLAYLIST_READ` | `playlist_read` | Independent playlist read scope; also requires a matching per-`(serverId, accountRef)` grant. |
| `PLAYLIST_WRITE` | `playlist_write` | Independent playlist write scope; also requires a matching per-`(serverId, accountRef)` grant. In `PREAUTH_FORBIDDEN_SCOPES`. |
| `PLAYLIST_NAV` | `playlist_nav` | Independent post-write playlist navigation scope; also requires a matching per-`(serverId, accountRef)` grant. In `PREAUTH_FORBIDDEN_SCOPES`. |
| `MCP_LOOPBACK` | `mcp_loopback` | Default OFF. Optional local loopback bridge bound to `localhost`, protected by a 256-bit in-memory bearer token verified with constant-time SHA-256 comparison. In `PREAUTH_FORBIDDEN_SCOPES`. |
| `PLUGIN_TEST_READ` | `plugin_test_read` | Base scope for all twelve `plugin.*` inspection, capability, contract/runtime test, report, and redacted log tools. Supports optional per-`pluginId` non-destructive pre-authorization bounded strictly to `allowedPluginTestIds`. |
| `PLUGIN_TEST_PLAYBACK` | `plugin_test_playback` | Required for real playback E2E verification (`runtime.playback.e2e`) and `integration.ui.playback_sync` (with automatic playback context restore). Hard-listed in `PREAUTH_FORBIDDEN_SCOPES` (never pre-authorized). |

Disabling all three playlist scopes clears active playlist grants; switching accounts on a server immediately invalidates grants belonging to the previous account via `onServerAccountChanged`.

---

## 4. Five-Category Interrupt & Preservation Separation

`AutomationLifecycleGuard` strictly separates five outcomes (`AutomationInterruptCategory`):

1. **`session_revoked`**: Triggered by manual revocation, TTL expiry, or process exit. Clears all scopes, grants, and tokens, and terminates active automation work.
2. **`navigation_interrupted`**: Triggered by real user touch (`onUserTouchDown`), backgrounding, window focus loss, keyguard lock, or non-interactive display. Interrupts active navigation only; never revokes the session and never cancels pending user confirmations.
3. **`visual_capture_interrupted`**: Triggered by backgrounding, window focus loss, keyguard lock, non-interactive display, or entering a sensitive screen. Blocks/stops visual capture without disturbing unrelated state.
4. **`awaiting_user_confirmation`**: Pending human approval prompts (such as plugin installation or permission dialogs) are preserved across user touch and `cancel` calls.
5. **`committed_mutation_preserved`**: Once a state mutation commits, its sanitized summary remains preserved even if the request is later cancelled or navigation is interrupted.

---

## 5. Self-Elevation Boundary

`SelfElevationGuard` returns `self_elevation_forbidden` (`403`) whenever an automation call attempts to:

- Target or mutate `settings.adb_test_session*`, `adb_test_session*`, `automation_session*`, `plugin_privilege*`, `plugin_permission_confirm*`, `mcp_bridge*`, or any pre-authorization control (`preauth`, `pre_auth`, `auto_start`, `autostart`, `auto_renew`, `autorenew`, `allowed_plugin`, `allowed_plugin_test`, `plugin_test_preauth`, `plugin_test_allowlist`, `revoke_preauth`, `preauth_expiry`, `allowed_playlist_read`).
- Invoke actions that modify pre-authorization settings, grant/expand scopes (including `grant_plugin_test`, `enable_plugin_test`, `set_plugin_test`), approve plugin installs or privilege escalations, or toggle/rotate MCP bridge settings.
- Read, copy, reveal, or export raw MCP bearer tokens (including via `/v1/state?target=...`).

Read-only inspection of `settings.adb_test_session` remains permitted; all pre-authorization configuration (including `allowedPluginTestIds` and `plugin_test_playback` manual session grants) and full revocation require direct human interaction in the Settings UI.

---

## 6. Playlist Tool Authorization, Idempotency Ledger & `Retry-After` Decoupling

All six playlist tools run through `AgentPluginToolDispatcher` with identical validation, budget accounting, and redaction over ADB `--method invoke` and the optional loopback MCP bridge.

### Per-`(serverId, accountRef)` Authorization & Isolation
- **Independent memory-only grants**: In **Settings -> System -> ADB Test Session -> Per-Account Playlist Grants**, the user toggles **Read (`playlist_read`)**, **Write (`playlist_write`)**, and **Open After Write (`playlist_nav`)** independently for each signed-in plugin `(serverId, accountRef)`.
- **Never pre-authorized for writes/nav**: Per-account grants live strictly in memory for the active session, are decoupled from testing/plugin-install scopes, and are immediately invalidated on session revocation, TTL expiry, logout, or account switch (`onServerAccountChanged`).
- **Silent background writes**: Playlist reads and writes target any authorized `serverId` via `SourceRegistry` without switching the active source or interrupting playback. Post-write UI navigation (`openAfterWrite`, default `true`) runs only when `playlist_nav` is granted, the device is unlocked, WeiloX is in the foreground, and no blocking dialog is open; if the target source is inactive and `allowServerSwitch` is `false` (default), `navigationStatus` reports `skipped_server_switch_disallowed` while `mutationStatus` remains committed (`created` / `completed`).

### Sanitized Idempotency Ledger (`noBackupFilesDir/adb_mutation_ledger.json`)
- Write tools (`create_playlist`, `modify_playlist_tracks`) require a caller-supplied `requestId` and persist sanitized transaction summaries (hashed `accountRef`, `argsFingerprint`, `createdPlaylistId`, `mutationStatus`, and per-song ID lists — never cookies, tokens, or plugin opaque payloads) in private `context.noBackupFilesDir/adb_mutation_ledger.json` (excluded from Android Auto Backup and WeiloX Backup v5).
- Replaying the same `requestId` with identical arguments returns the preserved outcome (`already_completed`, `partial`, or `unverified`) without duplicating playlists or writes; reusing a `requestId` with different arguments returns `request_id_conflict`.
- `/v1/result/<requestId>` can also recover finalized mutation summaries locally from the ledger after transient disconnects.

### Full `Retry-After` Cooldown vs. Task Wait Decoupling
- Automated playlist calls execute on the `LOW` priority traffic lane with per-task HTTP request and wait-time budgets (`budgetUsed`).
- Upstream `429` / plugin `RATE_LIMITED` signals record the **full** server-provided `Retry-After` cooldown window in `PluginRateLimitStateStore` (never truncated by the host). When the remaining cooldown exceeds the task's wait budget, the tool fails fast with `mutationStatus = "rate_limited"`, `errorCode = "rate_limited"`, and exact `retryAfterMs` (or `unknownRecovery = true` when the server provides no recovery window).
- While a plugin is cooling down, `CatalogMutationCoordinator` updates local in-memory state only and skips forced remote auto-refreshes so zero stealth requests are emitted during `Retry-After`.

---

## 7. Diagnostics Gate, 9 Built-In Sources & ZIP Archive Layout

Diagnostics collection is strictly opt-in and gated by `DiagnosticsGate`. When no capture session is active, all 9 diagnostic sources stay idle (`activeGateMask == 0`): `NavTransitionDiagnosticSource` (`nav.transition`) and `FrameTimingDiagnosticSource` (`ui.frame_timing`) unregister their `Choreographer` and `Window.OnFrameMetricsAvailableListener` callbacks, core bridges short-circuit on their first line, and `RuntimePerfDiagnosticSource` (`perf.runtime`) samples memory/GC strictly at step boundaries (`sampleNow`) so idle 120Hz rendering incurs zero overhead.

### Discoverable Diagnostic Sources & Selective Gate Isolation (`/v1/diagnostics/sources`)

All 9 sources are multibound via `@IntoSet` into both `DiagnosticsSource` and `DiagnosticsFrameSourceSampler`. Passing `--extra sources:s:<csv>` on `prepare` or `goto` activates **only** the requested source(s) and enables **only** their corresponding `DiagnosticsGate` bits while keeping every unrelated subsystem gate bit at `0`.

| Source ID | Domain | Gate Bit | Sampling Trigger | Captured Telemetry |
| :--- | :--- | :--- | :--- | :--- |
| `nav.transition` | `navigation` | `BIT_NAVIGATION` | Choreographer + step boundary | Route, library scroll collapse, title overlay/inline/large alphas, title zoom, album zoom, player sheet progress, back-stack depth. |
| `ui.frame_timing` | `render` | `BIT_RENDER_METRICS` | `Window.OnFrameMetricsAvailableListener` (off-UI `HandlerThread`) | Display refresh Hz, deadline budget ms, frame duration breakdown (layout/draw/sync/GPU), jank counts, dropped callbacks. |
| `artwork.cover` | `artwork` | `BIT_ARTWORK_COVER` | Step boundary (`CoverCacheDiagnosticsHook` + `ArtworkDiagnosticsBridge`) | Cover cache `requestGen`, tier, hit/miss classification and counts, decode & first-painted latency ms, `deferColdLoad`, `animatedVideoCoverStatus`. |
| `artwork.fluid` | `artwork` | `BIT_ARTWORK_FLUID` | Step boundary (`ArtworkDiagnosticsBridge`) | Fluid ping-pong `activeSlot`, `incomingProgress`, `paletteRevision`, `seedArgb`, active pipeline, `isAchromatic`. |
| `glass.backdrop` | `render` | `BIT_GLASS_BACKDROP` | Step boundary (`LiquidGlassDiagnosticsBridge`) | Tracked backdrop count, total freeze count, active `layer0DrawEpoch` / `lastBakedDrawEpoch`, freeze state/duration, `blurRadiusPx`, `samplingScale`, luminance trigger/tone. |
| `gesture.nav` | `navigation` | `BIT_GESTURE_NAV` | Step boundary (`UiAutomationRegistry`) | `predictiveBackEnabled`, `backStackDepth`, `activeOverlay` (`none`/`context_menu`/`player_sheet`/modal), `inTransition`, `canPopBrowseRoute`. |
| `playback.core` | `playback` | `BIT_PLAYBACK` | Step boundary (`PlaybackDiagnosticsBridge` + `PlaybackController`) | `queueItemId`, `queueIndex`, `queueSize`, `isPlaying`, `isBuffering`, `decoderMode`, `xRunCount`, `resolvedQualityTier`, `errorCode`, `hasError`. |
| `plugin.runtime` | `plugin` | `BIT_PLUGIN_SANDBOX` | Step boundary (`PluginManager` + `PluginRateLimitInspector`) | Installed/enabled plugin counts, active rate-limit cooldown counts & max remaining ms, `authRevision`, correlated `stepId` (redacted; zero secrets/cookies). |
| `perf.runtime` | `performance` | `BIT_PERF_RUNTIME` | Step boundary only (`sampleNow`, never UI-thread loop) | `Debug.MemoryInfo` (`pssTotalKb`, `dalvikKb`, `nativeKb`, `graphicsKb`), ART GC deltas (`gc-count`, `gc-time`, `blocking-gc-count`), and `collectorOverheadUs`. |

### ZIP Bundle Layout (`/v1/artifacts/<requestId>`)

Bundles are cached under private `context.cacheDir/adb_diag` (LRU eviction, TTL, and `Application.onTrimMemory` / `onLowMemory` trimming) and streamed directly as `application/zip` with zero full-archive memory buffering. `video` mode pre-checks unlocked state, foreground, `>= 120 MiB` free cache, and `screenrecord`/encoder availability — returning `captureStatus = "unavailable"` / `not_ready:screenrecord_unavailable` if unsupported and **never** silently falling back to `MediaProjection`.

| Entry | Compression | Contents |
| :--- | :--- | :--- |
| `manifest.json` | `DEFLATED` | Schema version, `requestId`, `captureMode`, separate `navigationStatus` and `captureStatus`, clock anchor (`t0MonoNanos`, `t0BootNanos`, `t0WallEpochMs`, `wallClockJumped`), start/end routes, counts, `hasVideo`, `videoRedactedDropped`, and file inventory. |
| `steps.jsonl` | `DEFLATED` | One compact JSON object per navigation step (`step`, `action`, `from`, `to`, `tStartMs`, `tEndMs`, `durationMs`, `ok`, `checkpoint`, `errorCode`). |
| `frames.jsonl` | `DEFLATED` | Field-level delta records with periodic self-healing keyframes (`seq`, `tMs`, `keyframe`, `gap`, `droppedFrames`, `stepIndex`, `janky`, `frameDurationMs`, `changed`, `removed`) covering `library.title.overlay.alpha`, `library.title.inline.alpha`, `library.title.large.alpha`, `album.zoom.progress`, and `frame.*` metrics. |
| `logs.jsonl` | `DEFLATED` | Live redacted `PluginDiagnosticLogger` events emitted during the session (correlated by `requestId`) plus `DiagnosticsSource` start/finish snapshots and lifecycle abort records. |
| `summary.json` | `DEFLATED` | Rule-based `DiagnosticsSummary` separating measured `observations` from visual `inferences` (`dual_title_overlap_suspect`, `jank_burst_suspect`, `telemetry_sampling_gap` with `requiresPixelVerification = true`) and optional `suggestedNextCaptureMode`. |
| `shots/<node>_<checkpoint>.png` | `STORED` | Validated PNG screenshots captured during `shots` mode, stored uncompressed with precomputed `CRC32` and byte length. |
| `shot-index.jsonl` | `DEFLATED` | Per-shot metadata (`node`, `checkpoint`, `fileName`, `stepIndex`, `tRequestedMs`, `tCapturedMs`, `width`, `height`, `sizeBytes`, `crc32`, `alignmentUncertain`, `status`). |
| `screen.mp4` | `STORED` | Single-use uploaded `screenrecord` MP4 (`<= 100 MiB`, `ftyp` + `moov` verified) stored uncompressed with precomputed `CRC32` and exact byte length (zero double compression). Omitted with `videoRedactedDropped = true` if a sensitive screen activated. |
| `video-index.jsonl` | `DEFLATED` | Zero-decode `MediaExtractor` PTS summary (`frameCount`, `keyFrameCount`, `durationMs`, `avgFrameIntervalMs`), per-step alignment records (`stepIndex`, `action`, `tStartMs`, `tEndMs`, `frameRange`, `syncMethod`, `syncUncertain`, `syncErrorMs`), and per-frame sample timestamps (`ptsMs`, `frameIntervalMs`, `isKeyFrame`). |

#### Sync Alignment Honesty (`coarse_window` vs. `syncMarker`)
- **Default (`coarse_window`)**: Zero-decode PTS scanning does not decode pixels to locate a visual start marker, so `video-index.jsonl` honestly reports `syncMethod = "coarse_window"`, `syncUncertain = true`, and a bounded `syncErrorMs` reflecting window slack and frame quantization.
- **Optional 8x8 px Corner Sync Marker (`--extra syncMarker:s:true`)**: When explicitly enabled during a `video` run, `DiagnosticsSyncMarkerOverlay` renders a non-touchable 8x8 px high-contrast corner dot above the shell (outside liquid-glass backdrop sources, rendering zero nodes and zero frames when inactive) strictly while the run is executing. Offline visual tooling or a verified marker detector can align the dot onset to `t0` (`syncMethod = "sync_marker"`, `syncUncertain = false`); without visual marker verification, the index remains honest as `coarse_window`.

---

## 8. Loopback MCP Security Guards & Lifecycle Teardown

- **Loopback-only `Host` check (DNS rebinding defense)**: Requests with any non-loopback `Host` header are rejected with `403 Forbidden`.
- **Browser CSRF defense**: Requests with any non-empty `Origin` header are rejected with `403 Forbidden`.
- **Constant-time Bearer authentication**: Missing or invalid `Authorization: Bearer <token>` headers fail with `401 Unauthorized` via SHA-256 + `MessageDigest.isEqual`; raw tokens are never logged.
- **Framing & concurrency ceilings**: `5s` socket read timeout, `<= 8 KiB` headers (`431`), `<= 256 KiB` body (`413`), `POST /mcp` only (`404`/`405`), and max `4` concurrent connections (`503`).
- **Immediate teardown**: Turning off `mcp_loopback`, rotating/revoking the session, or reaching TTL expiry immediately closes the listening `ServerSocket` and all active client sockets.
