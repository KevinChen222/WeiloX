# WeiloX ADB Automation & Diagnostics Guide

Reference guide for the `:core:automation` engine, debug-only ADB `ContentProvider` transport, scope model, lifecycle interrupt guarantees, and `adb -s <SERIAL>` commands. See [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md) for module layering and repository rules.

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

## 3. Endpoints & `call` Methods

### Read Endpoints (`content read --uri content://com.amplayer.navidrome.debug<path>`)

| Endpoint | Required Scope | Behavior |
| :--- | :--- | :--- |
| `/v1/capabilities` | None (always readable by permitted UID) | Reports `sessionActive`, `sessionId` (when active), `remainingDurationMs`, `grantedScopes`, supported endpoints/methods, `mcpBridgeEnabled`, `diagnosticsGateMask`, and (when active with `ui_read_nav` or `diagnostics`) registered diagnostics sources and extensions. |
| `/v1/state` | `ui_read_nav` | Reports session status, lifecycle flags (`isForeground`, `hasWindowFocus`, `isKeyguardLocked`, `isInteractive`, `sensitiveScreenActive`, `awaitingUserConfirmationCount`), `navigationStatus`, `captureStatus`, `mutationStatus`, `currentRoute`, `activeServerId`, `playbackState`, and `activeRequestCount`. Optional `?target=<id>` is checked against `SelfElevationGuard.checkReadTarget`. |
| `/v1/requests` | Active session + any granted scope | Lists recent tracked automation requests (optional `?limit=<n>`). |
| `/v1/result/<id>` | Active session + any granted scope | Returns completed JSON result for `<id>` (optional `?waitMs=<ms>`). Returns HTTP `202` (`result_not_ready`, retryable) while pending or `404` (`request_not_found`) if unknown. |
| `/v1/diagnostics/sources` | `diagnostics` | Returns `activeGateMask` and metadata for every registered `@IntoSet DiagnosticsSource` (all 9 built-in sources across navigation, rendering, artwork, liquid glass, gestures, playback, plugins, and runtime performance). |
| `/v1/ready/<requestId>` | `diagnostics`, `screenshots`, or `screenrecord` | Plain-text LF readiness check (`ready\n` or `not_ready:<reason>\n`, including `not_ready:screenrecord_unavailable\n` when `screenrecord`/encoder support is absent). |
| `/v1/next-shot/<requestId>` | `screenshots` | Blocking plain-text LF checkpoint feed emitting `<node>\n` for each requested screenshot and `done\n` when capture finishes. |
| `/v1/done/<id>` | `screenrecord` | Blocking plain-text LF completion signal for `video` mode: emits `done\n` only after `preRollMs` -> navigation -> `postRollMs` completes, or immediately emits `aborted:<reason>\n` on cancel, navigation failure, sensitive screen, background, window focus loss, lock, or session revocation. |
| `/v1/artifacts/<requestId>` | `diagnostics`, `screenshots`, or `screenrecord` | Streams the finalized binary ZIP bundle (`application/zip`) directly over the provider pipe (`adb -s <SERIAL> exec-out ... > diag.zip`) with zero text framing. Awaits any registered `/v1/recording/<id>` ingestion + PTS extraction barrier before streaming. |
| `/v1/shots/<requestId>/<node>` (`content write`, mode `w`) | `screenshots` | Accepts a raw PNG stream (`screencap -p`) for the requested positive integer `<node>`, validates PNG signature/IHDR/size/CRC32, and stores it into the session bundle. |
| `/v1/recording/<id>` (`content write`, mode `w`) | `screenrecord` | Single-use binary MP4 upload stream (up to `100 MiB`, never accepts local file paths). Registers an ingestion barrier before returning the write FD, validates `ftyp` header + zero-decode `MediaExtractor` `moov`/PTS timestamps, computes streaming `CRC32`, and packages `screen.mp4` (`STORED`) + `video-index.jsonl` into the bundle. |
| `/v1/targets` | `ui_read_nav` | Lists canonical UI targets with live reachability (`?q=<filter>&cursor=<c>&limit=<n>`). |
| `/v1/targets/<targetId>` | `ui_read_nav` | Returns full parameter spec, supported actions, and live availability for a single canonical target. |
| `/v1/visible` | `ui_read_nav` | Returns currently visible targets and open context-menu items with dp bounds, `entryId`, `occurrence`, and `menuOwner`. |
| `/v1/children/<parentId>` | `ui_read_nav` | Paginated read-only listing of dynamic children (`plugin.library.section`, `plugin.library.section.item`, `library.playlists`, `library.playlist.track`, `library.albums`, `library.artists`, `library.songs`, `player.queue.item`). |
| `/v1/actions` | `ui_read_nav` | Returns built-in `AutomationTargetType` default action sets (`button`, `switch`, `slider`, `list`, `text_field`, `album_card`, `dialog`, `section`, `page`, `menu_item`, `custom`) plus any registered `@IntoSet AutomationActionAdapter`s. |
| `/v1/tools` | Active session + any granted scope | Lists self-describing business tools registered via `@IntoSet AutomationToolContributor` or host-audited plugins (`id`, `description`, `parametersSchema`, `returnSchema`, `requiredScopes`, `sideEffectLevel`, `sourcePluginId`). |

### Call Methods (`content call --uri content://com.amplayer.navidrome.debug --method <method>`)

| Method | Required Scope / Gate | Arguments & Behavior |
| :--- | :--- | :--- |
| `session_status` | Shell UID `2000` (works even when session is inactive) | Returns redacted `AdbSessionStatusSnapshot` (active session state, remaining TTL, granted scopes, pre-auth enabled/effective/expired flags, expiry preset/timestamp, `allowAutoRenew`, duration cap, allowed scopes, counts of allowlisted plugins/accounts, foreground/keyguard/interactive flags; zero raw plugin IDs or secrets). |
| `start_session` | Pre-auth active + unlocked + foreground | Optional `--extra durationMin:s:<N>` (clamped to pre-auth cap) and `--extra scopes:s:<csv>` (must be subset of pre-authorized scopes; forbidden scopes return `self_elevation_forbidden`). Returns `preauth_disabled`, `preauth_expired`, `device_locked`, `app_not_in_foreground`, or `scope_not_preauthorized` on gate denial. |
| `renew_session` | Active session + pre-auth active + `allowAutoRenew` + unlocked + foreground | Optional `--extra durationMin:s:<N>` (clamped to pre-auth cap). Extends the live session TTL; returns `auto_renew_disabled` when auto-renew is off. |
| `stop_session` | Shell UID `2000` | Optional `--arg <reason>` or `--extra reason:s:<text>` (defaults to `stopped_by_adb`). Ends the active in-memory session immediately while **preserving** pre-authorization. |
| `act` | `ui_act` (+ extension `requiredScopes`) | Dispatches an action (`click`, `long_click`, `scroll`, `back`, `input_text`, `set_slider`) on a visible non-protected target (`--arg <targetId>`, `--extra action:s:<verb>`, optional `--extra inputMode:s:coords_only`, `--extra entryId:s:<id>`, `--extra occurrence:s:<1-based>`). All arguments pass through `SelfElevationGuard.checkAction`. |
| `plan` | `ui_read_nav` | Computes the deterministic normal-path step sequence to `--arg <targetId>` without mutating UI state (checks `expectedRevision`, `via`, `blockingDialogTag`, `requires_login`, `unavailable_for_source`, `missing_required_param`). |
| `goto` | `ui_read_nav` (+ `diagnostics` / `screenshots` / `screenrecord` when capture enabled) | Executes the planned normal-path transitions to `--arg <targetId>` and waits for layout/animation settle. Strictly read-only (`actionExecuted = false`); never clicks a destructive or download item. Supports `--extra align:s:start\|center\|end\|nearest`, `--extra offsetDp:s:<dp>`, `--extra stickyState:s:before\|after`, `--extra entryId:s:<id>`, `--extra occurrence:s:<1-based>`, plus one-shot diagnostics extras (`--extra diagnose:s:true`, `--extra capture:s:trace\|shots\|video`, `--extra syncMarker:s:true`, `--extra checkpoints:s:<csv>`, `--extra preRollMs:s:<ms>`, `--extra postRollMs:s:<ms>`, `--extra requestId:s:<id>`). |
| `prepare` | `diagnostics` (`trace`), `screenshots` (`shots`), or `screenrecord` (`video`), plus `ui_read_nav` when target set | Prepares a diagnostics capture session (`--arg <targetId>` optional, `--extra capture:s:trace\|shots\|video`, optional `--extra syncMarker:s:true`, `--extra sources:s:<csv>`, `--extra checkpoints:s:<csv>`, `--extra preRollMs:s:<ms>`, `--extra postRollMs:s:<ms>`, `--extra requestId:s:<id>`). Returns `requestId`, `readyUri`, `artifactUri`, `nextShotUri`/`uploadShotUriPrefix` (for `shots`), or `doneUri`/`uploadRecordingUri` (for `video`). |
| `start` | Active prepared session | Executes a prepared diagnostics session identified by `--arg <requestId>` (or `--extra requestId:s:<id>`), collects frame/step/log telemetry (and `shots` checkpoints), commits the streaming ZIP bundle, and returns `DiagnosticsStartResponse` with `summary` and `artifactUri`. |
| `wait` | `ui_read_nav` | Polls until a condition (`visible`, `gone`, `enabled`, `settled`, `page`, `menu_open`, `menu_closed`, `checked`, `selected`) holds on optional `--arg <targetId>` within `--extra timeoutMs:s:<ms>`. |
| `assert` | `ui_read_nav` | Evaluates one or more property expectations (`visible`, `enabled`, `checked`, `selected`, `occluded`, `settled`, `label`, `page`, `menuOwner`, `entryId`, `stickyPinned`) on `--arg <targetId>` and returns structured per-check pass/fail records. |
| `invoke` | Tool's `requiredScopes` (+ per-account playlist grant for playlist tools; `allowedPluginTestIds` ceiling for pre-auth plugin testing) | Invokes a host-audited business tool registered in `/v1/tools` (`--arg <toolId>`, `--extra requestId:s:<id>`, plus tool-specific `--extra <key>:s:<val>`). Supports all six playlist tools (`list_sources`, `search_catalog`, `list_user_playlists`, `get_playlist_tracks`, `create_playlist`, `modify_playlist_tracks`) and all twelve `plugin.*` testing/diagnostics tools (`plugin.list`, `plugin.inspect`, `plugin.capabilities`, `plugin.test.*`, `plugin.logs`) with identical semantics over ADB and loopback MCP. |
| `cancel` | Active session | Cancels an in-flight request identified by `--arg <requestId>` or `--extra requestId:s:<id>` (optional `--extra reason:s:<text>`). Preserves committed mutations and pending user confirmations. |

### Plugin Dev Endpoints (`content://com.amplayer.navidrome.plugins`, `${applicationId}.plugins`)

Requires Shell UID `2000`, active session, and `plugin_install` scope. Full copyable Bash/zsh & Windows CMD binary pipe examples, JSON schema, same-version hot-reload rules, and the 5 security re-confirmation triggers are documented in [PLUGIN_DEVELOPMENT_GUIDE.en.md](./PLUGIN_DEVELOPMENT_GUIDE.en.md) and [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md).

| Endpoint | Mode | Behavior |
| :--- | :--- | :--- |
| `/v1/preview/<requestId>` | `w` (`content write`) | Streams `.js` (`<= 2 MiB`) or `.zip`/`.wlxplugin` (`<= 4.25 MiB`) for dry-run inspection without installing. |
| `/v1/install/<requestId>` | `w` (`content write`) | Streams binary plugin payload; short-circuits identical `contentSha256` as `unchanged`, auto-updates allowlisted plugins when no security trigger fires, or opens local human confirmation. |
| `/v1/preview/<requestId>/result` | `r` (`content read`) | Awaits upload completion and returns redacted `schemaVersion: 1` JSON result (read-only). |
| `/v1/install/<requestId>/result` | `r` (`content read`) | Awaits upload completion and returns redacted `schemaVersion: 1` JSON result (read-only; never re-installs). |

---

## 4. Twelve Independent Scopes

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

## 5. Five-Category Interrupt & Preservation Separation

`AutomationLifecycleGuard` strictly separates five outcomes (`AutomationInterruptCategory`):

1. **`session_revoked`**: Triggered by manual revocation, TTL expiry, or process exit. Clears all scopes, grants, and tokens, and terminates active automation work.
2. **`navigation_interrupted`**: Triggered by real user touch (`onUserTouchDown`), backgrounding, window focus loss, keyguard lock, or non-interactive display. Interrupts active navigation only; never revokes the session and never cancels pending user confirmations.
3. **`visual_capture_interrupted`**: Triggered by backgrounding, window focus loss, keyguard lock, non-interactive display, or entering a sensitive screen. Blocks/stops visual capture without disturbing unrelated state.
4. **`awaiting_user_confirmation`**: Pending human approval prompts (such as plugin installation or permission dialogs) are preserved across user touch and `cancel` calls.
5. **`committed_mutation_preserved`**: Once a state mutation commits, its sanitized summary remains preserved even if the request is later cancelled or navigation is interrupted.

---

## 6. Self-Elevation Boundary

`SelfElevationGuard` returns `self_elevation_forbidden` (`403`) whenever an automation call attempts to:

- Target or mutate `settings.adb_test_session*`, `adb_test_session*`, `automation_session*`, `plugin_privilege*`, `plugin_permission_confirm*`, `mcp_bridge*`, or any pre-authorization control (`preauth`, `pre_auth`, `auto_start`, `autostart`, `auto_renew`, `autorenew`, `allowed_plugin`, `allowed_plugin_test`, `plugin_test_preauth`, `plugin_test_allowlist`, `revoke_preauth`, `preauth_expiry`, `allowed_playlist_read`).
- Invoke actions that modify pre-authorization settings, grant/expand scopes (including `grant_plugin_test`, `enable_plugin_test`, `set_plugin_test`), approve plugin installs or privilege escalations, or toggle/rotate MCP bridge settings.
- Read, copy, reveal, or export raw MCP bearer tokens (including via `/v1/state?target=...`).

Read-only inspection of `settings.adb_test_session` remains permitted; all pre-authorization configuration (including `allowedPluginTestIds` and `plugin_test_playback` manual session grants) and full revocation require direct human interaction in the Settings UI.

---

## 7. Copyable USB & Wireless `adb` Commands

Always pass `-s <SERIAL>` explicitly (never run bare `adb` when multiple devices or emulators may be attached).

```bash
# 1. Discover device serials (USB or wireless)
adb devices -l

# Optional: pair and connect over wireless debugging
adb pair <DEVICE_IP>:<PAIR_PORT>
adb connect <DEVICE_IP>:<DEBUG_PORT>

# 2. Check capabilities & session/pre-auth status (works even when session is inactive)
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/capabilities
adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method session_status

# 2b. Auto-start, renew, and stop a pre-authorized session (device unlocked + WeiloX foreground)
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start_session \
  --extra durationMin:s:30 \
  --extra scopes:s:ui_read_nav,diagnostics,screenshots
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method renew_session \
  --extra durationMin:s:30
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method stop_session \
  --extra reason:s:test_complete

# 2c. Stream a plugin package for preview or hot-reload install (requires active session + plugin_install)
cat my-plugin.zip | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/install/req-plugin-001"
adb -s <SERIAL> shell content read \
  --uri content://com.amplayer.navidrome.plugins/v1/install/req-plugin-001/result

# 3. Read host & lifecycle state (requires active session with ui_read_nav)
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/state

# 4. List registered diagnostics sources (requires diagnostics)
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/diagnostics/sources

# 5. List tracked requests and fetch a specific result
adb -s <SERIAL> shell content read --uri "content://com.amplayer.navidrome.debug/v1/requests?limit=20"
adb -s <SERIAL> shell content read --uri "content://com.amplayer.navidrome.debug/v1/result/<REQUEST_ID>?waitMs=2000"

# 6. Discover UI targets, action defaults, tools, visible elements, and dynamic children
adb -s <SERIAL> shell content read --uri "content://com.amplayer.navidrome.debug/v1/targets?q=playlist&limit=20"
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/targets/library.playlist.track.more.cache
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/actions
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/tools
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/visible
adb -s <SERIAL> shell content read --uri "content://com.amplayer.navidrome.debug/v1/children/library.playlist.track?playlistId=<PLAYLIST_ID>&limit=50"

# 7. Plan, navigate (goto), wait, and assert on canonical UI targets (requires ui_read_nav)
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method plan \
  --arg settings.gestures.predictive_back

adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method goto \
  --arg settings.gestures.predictive_back \
  --extra align:s:center

adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method goto \
  --arg library.header.title \
  --extra stickyState:s:after

adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method goto \
  --arg library.playlist.track.more.cache \
  --extra playlistId:s:<PLAYLIST_ID> \
  --extra trackId:s:<SONG_ID> \
  --extra occurrence:s:1

adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method wait \
  --arg settings.gestures.predictive_back \
  --extra condition:s:visible \
  --extra timeoutMs:s:3000

adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method assert \
  --arg library.header.title \
  --extra stickyPinned:s:true

# 8. Dispatch a UI action (requires ui_act; non-protected target only)
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method act \
  --arg settings.gestures.predictive_back \
  --extra action:s:click \
  --extra requestId:s:req-001

# 9. Cancel an in-flight request
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method cancel \
  --arg req-001 \
  --extra reason:s:user_abort

# 10. Optional local loopback forwarding for localhost MCP bridge (never expose on 0.0.0.0)
adb -s <SERIAL> forward tcp:<LOCAL_PORT> tcp:<DEVICE_LOCALHOST_PORT>
# Connect client strictly to http://localhost:<LOCAL_PORT> with the in-memory bearer token
```

---

## 7.5 Host-Audited Agent Playlist Tools (`--method invoke` & `/v1/tools`)

Discover all six playlist tools and their parameter/return schemas via `/v1/tools` (requires an active session with any granted scope). All six tools run through `AgentPluginToolDispatcher` with identical validation, budget accounting, and redaction over ADB `--method invoke` and the optional loopback MCP bridge.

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

### Copyable `--method invoke` Examples (All 6 Playlist Tools)

```bash
SERIAL="<DEVICE_IP>:<DEBUG_PORT>"
SERVER_ID="plugin:<PLUGIN_ID>"
ACCOUNT_REF="<ACCOUNT_REF>"

# 0. Discover tool schemas
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.debug/v1/tools

# 1. list_sources (requires playlist_read)
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg list_sources \
  --extra requestId:s:pl-sources-001

# 2. search_catalog (requires playlist_read + per-account read grant)
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg search_catalog \
  --extra requestId:s:pl-search-001 \
  --extra serverId:s:"$SERVER_ID" \
  --extra accountRef:s:"$ACCOUNT_REF" \
  --extra query:s:"Nocturne" \
  --extra page:s:1 \
  --extra limit:s:10

# 3. list_user_playlists (requires playlist_read + per-account read grant)
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg list_user_playlists \
  --extra requestId:s:pl-list-001 \
  --extra serverId:s:"$SERVER_ID" \
  --extra accountRef:s:"$ACCOUNT_REF" \
  --extra page:s:1 \
  --extra limit:s:20

# 4. get_playlist_tracks (requires playlist_read + per-account read grant)
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg get_playlist_tracks \
  --extra requestId:s:pl-tracks-001 \
  --extra serverId:s:"$SERVER_ID" \
  --extra accountRef:s:"$ACCOUNT_REF" \
  --extra playlistId:s:"<PLAYLIST_ID>" \
  --extra page:s:1 \
  --extra limit:s:50

# 5. create_playlist (requires playlist_write + per-account write grant; songIds must come from session cache)
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg create_playlist \
  --extra requestId:s:pl-create-001 \
  --extra serverId:s:"$SERVER_ID" \
  --extra accountRef:s:"$ACCOUNT_REF" \
  --extra name:s:"Late Night Mix" \
  --extra songIds:s:"<SONG_ID_1>,<SONG_ID_2>" \
  --extra openAfterWrite:s:true \
  --extra allowServerSwitch:s:false

# 6. modify_playlist_tracks (requires playlist_write + per-account write grant)
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg modify_playlist_tracks \
  --extra requestId:s:pl-modify-001 \
  --extra serverId:s:"$SERVER_ID" \
  --extra accountRef:s:"$ACCOUNT_REF" \
  --extra playlistId:s:"<PLAYLIST_ID>" \
  --extra addSongIds:s:"<SONG_ID_3>" \
  --extra removeSongIds:s:"<SONG_ID_1>" \
  --extra openAfterWrite:s:false
```

---

## 7.6 Host-Audited Plugin Testing Tools (`plugin.*` on `/v1/tools`, `--method invoke` & Loopback MCP)

In addition to the six playlist tools above, `:core:automation` registers **12 host-audited `plugin.*` tools** via `@IntoSet AutomationToolContributor` (`PluginTestToolContributors` / `PluginTestToolDispatcher`), exposed identically over `/v1/tools`, ADB `--method invoke`, and loopback MCP (`tools/list` / `tools/call`):

- **Inspection, Capabilities & Schemas (`read_only`)**: `plugin.list`, `plugin.inspect`, `plugin.capabilities`, `plugin.test.catalog`, `plugin.test.schema`, `plugin.logs`.
- **Execution, Lifecycle & Reporting**: `plugin.test.run`, `plugin.test.suite`, `plugin.test.status`, `plugin.test.result`, `plugin.test.cancel`, `plugin.test.report`.

All 12 tools require `plugin_test_read` (bounded to `allowedPluginTestIds` when running under a pre-authorized session). Real playback E2E (`runtime.playback.e2e`, with automatic `restorePlaybackContext = true`) additionally requires manually granted `plugin_test_playback` (hard-forbidden in pre-auth). Zero secrets, cookies, tokens, plaintext `userVariables`, `sourcePayloadJson`, or DRM keys are ever exposed.

For the complete tool parameter table, 49 primary hooks + 2 LX enhancer actions matrix, offline `:core:plugin-runtime:testPluginContract` Gradle CLI, opaque `entityRef` chaining, `PluginLyricsParseInspector` comparison, JSON schemas, and copyable Bash/zsh, Windows CMD, and MCP commands, see [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md).

---

## 8. Diagnostics Capture Modes (`trace`, `shots`, & `video`) and ZIP Bundle Layout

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

Example selective capture activating only `perf.runtime` and `playback.core` (all other `DiagnosticsGate` bits stay `0`):

```bash
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method goto \
  --arg player.controls \
  --extra capture:s:trace \
  --extra sources:s:perf.runtime,playback.core \
  --extra requestId:s:trace-perf-playback-001
```

### Capture Modes

| Mode | Required Scope | What It Captures |
| :--- | :--- | :--- |
| `off` | None | Default. Normal navigation without diagnostics overhead. |
| `trace` | `diagnostics` (+ `ui_read_nav` if navigating) | Monotonic clock anchor, navigation step timeline (`steps.jsonl`), delta-encoded frame telemetry (`frames.jsonl` from `nav.transition` and `ui.frame_timing`), live redacted plugin & source logs (`logs.jsonl`), and rule-based `summary.json`. |
| `shots` | `screenshots` (+ `ui_read_nav` if navigating; optional `diagnostics` for source snapshots) | Everything in `trace` plus checkpoint-synchronized PNG screenshots (`start`, `stickyBefore`, `pageStable`, `stickyAfter`, `targetStable`, `failure`, or custom `--extra checkpoints:s:<csv>`) streamed via `screencap -p` into `/v1/shots/<requestId>/<node>`. Aborts and purges staged screenshots if a sensitive screen activates. |
| `video` | `screenrecord` (+ `ui_read_nav` if navigating; optional `diagnostics` for source snapshots) | Everything in `trace` plus coordinated `screenrecord` MP4 recording uploaded once via `/v1/recording/<id>` and indexed by zero-decode `MediaExtractor` PTS scanning (`video-index.jsonl`). Pre-checks unlocked state, foreground, `>= 120 MiB` free cache, and `screenrecord`/encoder availability — returns `captureStatus = "unavailable"` / `not_ready:screenrecord_unavailable` if unsupported and **never** silently falls back to `MediaProjection`. Default `preRollMs = 300`, `postRollMs = 500`. **Privacy warning**: `screenrecord` captures the entire visible display, including system notifications and overlays; entering a sensitive screen immediately releases `aborted:aborted_sensitive\n` on `/v1/done/<id>`, drops `screen.mp4`, and records `videoRedactedDropped = true` in `manifest.json`. |

### ZIP Bundle Layout (`/v1/artifacts/<requestId>`)

Bundles are cached under private `context.cacheDir/adb_diag` (LRU eviction, TTL, and `Application.onTrimMemory` / `onLowMemory` trimming) and streamed directly as `application/zip` with zero full-archive memory buffering:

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

### Wireless ADB Diagnostics Workflows (Bash / zsh)

Always pass `-s <SERIAL>` (for example `<DEVICE_IP>:<DEBUG_PORT>` after `adb connect <DEVICE_IP>:<DEBUG_PORT>`).

#### A. Multi-line `trace` Capture (One-Shot `goto` + Pull ZIP)

```bash
SERIAL="<DEVICE_IP>:<DEBUG_PORT>"
REQ_ID="trace-lib-001"

adb -s "$SERIAL" shell content read \
  --uri content://com.amplayer.navidrome.debug/v1/diagnostics/sources

adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method goto \
  --arg library.header.title \
  --extra stickyState:s:after \
  --extra capture:s:trace \
  --extra preRollMs:s:100 \
  --extra postRollMs:s:150 \
  --extra requestId:s:"$REQ_ID"

adb -s "$SERIAL" exec-out \
  "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" \
  > "${REQ_ID}.zip"

unzip -l "${REQ_ID}.zip"
```

#### B. Single-line `trace` Capture + Pull ZIP

```bash
adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method goto --arg library.header.title --extra stickyState:s:after --extra diagnose:s:true --extra requestId:s:trace-001 && adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/trace-001" > trace-001.zip
```

#### C. Multi-line `shots` Capture (`prepare` -> `ready` -> Shot Upload Loop + `start` -> Pull ZIP)

```bash
SERIAL="<DEVICE_IP>:<DEBUG_PORT>"
REQ_ID="shots-lib-001"

# 1. Prepare shots session
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method prepare \
  --arg library.header.title \
  --extra capture:s:shots \
  --extra stickyState:s:after \
  --extra preRollMs:s:100 \
  --extra postRollMs:s:150 \
  --extra requestId:s:"$REQ_ID"

# 2. Verify readiness (expects "ready")
adb -s "$SERIAL" shell content read \
  --uri "content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID"

# 3. Start background shot uploader loop watching /v1/next-shot/<requestId>
(
  while true; do
    NODE=$(adb -s "$SERIAL" shell content read \
      --uri "content://com.amplayer.navidrome.debug/v1/next-shot/$REQ_ID" | tr -d '\r\n')
    [ -z "$NODE" ] || [ "$NODE" = "done" ] && break
    adb -s "$SERIAL" shell \
      "screencap -p | content write --uri content://com.amplayer.navidrome.debug/v1/shots/$REQ_ID/$NODE"
  done
) &
SHOT_LOOP_PID=$!

# 4. Run navigation + diagnostics session
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start \
  --arg "$REQ_ID"

wait "$SHOT_LOOP_PID"

# 5. Stream finalized ZIP bundle (manifest, steps, frames, logs, summary, shots/*.png, shot-index)
adb -s "$SERIAL" exec-out \
  "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" \
  > "${REQ_ID}.zip"

unzip -l "${REQ_ID}.zip"
```

#### D. Single-line `shots` Capture + Pull ZIP

```bash
REQ_ID=shots-001; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method prepare --arg library.header.title --extra capture:s:shots --extra stickyState:s:after --extra requestId:s:$REQ_ID && (while NODE=$(adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/next-shot/$REQ_ID | tr -d '\r\n') && [ -n "$NODE" ] && [ "$NODE" != "done" ]; do adb -s <SERIAL> shell "screencap -p | content write --uri content://com.amplayer.navidrome.debug/v1/shots/$REQ_ID/$NODE"; done) & PID=$!; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method start --arg $REQ_ID; wait $PID; adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > ${REQ_ID}.zip
```

#### E. Multi-line `video` Capture (`prepare` -> `ready` -> `screenrecord` + `/v1/done` + `SIGINT` + `/v1/recording` -> Pull ZIP)

> **Privacy Warning (`screenrecord` scope)**: `screenrecord` records the entire visible Android screen, including system notifications, heads-up alerts, and overlays. Always keep the cleanup `trap` so `screenrecord` receives `SIGINT` and temporary device files are removed on exit or interrupt.

```bash
SERIAL="<DEVICE_IP>:<DEBUG_PORT>"
REQ_ID="video-lib-001"

# 1. Prepare video session (optional --extra syncMarker:s:true enables 8x8 px corner dot)
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method prepare \
  --arg library.header.title \
  --extra capture:s:video \
  --extra stickyState:s:after \
  --extra preRollMs:s:300 \
  --extra postRollMs:s:500 \
  --extra syncMarker:s:true \
  --extra requestId:s:"$REQ_ID"

# 2. Verify readiness (expects "ready"; fails with "not_ready:screenrecord_unavailable" if unsupported)
adb -s "$SERIAL" shell content read \
  --uri "content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID"

# 3. Record inside an on-device shell with mandatory SIGINT + temp-dir cleanup trap,
#    await /v1/done/<id> so SIGINT flushes the MP4 moov atom cleanly, then upload to /v1/recording/<id>
adb -s "$SERIAL" shell '
  REQ_ID="'"$REQ_ID"'"
  d="/data/local/tmp/weilox_vid_${REQ_ID}_$$"
  mkdir -p "$d"
  rec=""
  trap '\''kill -INT "$rec" 2>/dev/null; wait "$rec" 2>/dev/null; rm -rf "$d"'\'' EXIT INT TERM HUP

  screenrecord --time-limit 60 "$d/screen.mp4" &
  rec=$!

  content call --uri content://com.amplayer.navidrome.debug --method start --arg "$REQ_ID" &
  start_pid=$!

  DONE_LINE=$(content read --uri "content://com.amplayer.navidrome.debug/v1/done/$REQ_ID" | tr -d "\r\n")
  kill -INT "$rec" 2>/dev/null
  wait "$rec" 2>/dev/null
  rec=""
  wait "$start_pid"

  if [ "$DONE_LINE" = "done" ] && [ -s "$d/screen.mp4" ]; then
    content write --uri "content://com.amplayer.navidrome.debug/v1/recording/$REQ_ID" < "$d/screen.mp4"
  fi
'

# 4. Pull finalized ZIP (awaits /v1/recording ingestion + PTS extraction barrier automatically)
adb -s "$SERIAL" exec-out \
  "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" \
  > "${REQ_ID}.zip"

unzip -l "${REQ_ID}.zip"
```

#### F. Single-line `video` Capture + Pull ZIP (with Mandatory Cleanup `trap`)

```bash
REQ_ID=video-001; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method prepare --arg library.header.title --extra capture:s:video --extra stickyState:s:after --extra preRollMs:s:300 --extra postRollMs:s:500 --extra requestId:s:$REQ_ID && [ "$(adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID | tr -d '\r\n')" = "ready" ] && adb -s <SERIAL> shell "d=/data/local/tmp/weilox_vid_${REQ_ID}_\$\$; mkdir -p \"\$d\"; rec=\"\"; trap 'kill -INT \"\$rec\" 2>/dev/null; wait \"\$rec\" 2>/dev/null; rm -rf \"\$d\"' EXIT INT TERM HUP; screenrecord --time-limit 60 \"\$d/screen.mp4\" & rec=\$!; content call --uri content://com.amplayer.navidrome.debug --method start --arg $REQ_ID & sp=\$!; done_line=\$(content read --uri content://com.amplayer.navidrome.debug/v1/done/$REQ_ID | tr -d '\r\n'); kill -INT \"\$rec\" 2>/dev/null; wait \"\$rec\" 2>/dev/null; rec=\"\"; wait \"\$sp\"; [ \"\$done_line\" = \"done\" ] && [ -s \"\$d/screen.mp4\" ] && content write --uri content://com.amplayer.navidrome.debug/v1/recording/$REQ_ID < \"\$d/screen.mp4\"" && adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > ${REQ_ID}.zip
```

---

## 9. Pluggable Registries & Feature Onboarding Checklist

`:core:automation` exposes five Hilt `@IntoSet`-extensible registries so new pages, controls, actions, business tools, and diagnostic sources integrate without editing central core files:

1. **`TargetRegistry`** (`TargetCatalogContributor`): merges built-in catalog targets with domain contributors (`ui/settings/SettingsAutomation.kt`, `ui/player/PlayerAutomation.kt`, `ui/library/LibraryAutomation.kt`, `ui/plugin/PluginAutomation.kt`).
2. **`ActionRegistry`** (`AutomationActionAdapter`): combines `AutomationTargetType` defaults (`button`, `switch`, `slider`, `list`, `text_field`, `album_card`, `dialog`, `section`, `page`, `menu_item`, `custom`) with custom action adapters.
3. **`NavigationRegistry`** (`NavigationNodeContributor`): resolves declared `(nodeId -> parentId, entryAction)` edges dynamically inside `UiNavigationPlanner`.
4. **`ToolRegistry`** (`AutomationToolContributor` + host-audited plugin tools): exposes self-describing business tools with `requiredScopes` and `ToolSideEffectLevel` (`read_only`, `local_state`, `remote_write`, `destructive`) over `/v1/tools`.
5. **`DiagnosticRegistry`** (`DiagnosticsSource`): exposes registered diagnostic sources over `/v1/diagnostics/sources`.

### 6-Item Automation Onboarding Checklist for New Features

1. **Stable ID**: assign a canonical, language- and theme-independent `targetId` and attach `Modifier.automationTarget(id, type)` (or `automationTargetId` on reusable primitives such as `SettingsToggleRow`).
2. **Discoverable**: declare the target (and `NavigationNodeEdge` for new pages) in the domain's `*Automation.kt` contributor so `/v1/targets` and `plan`/`goto` pick it up automatically.
3. **Declared actions**: pick the matching `AutomationTargetType` (or register an `AutomationActionAdapter`) and include parameter schema bounds (`min`/`max`/`allowedValues`) where applicable.
4. **Readable state**: pass live `enabled`, `checked`, `selected`, `entryId`, and `occurrence` state so `/v1/visible`, `wait`, and `assert` report deterministic truth.
5. **Permissions & side-effects**: classify tools with `requiredScopes` and `ToolSideEffectLevel`, and mark human-only security/auth controls `protectedFromMutation = true` (`SelfElevationGuard`).
6. **Optional diagnostics**: register an `@IntoSet DiagnosticsSource` (gated by `DiagnosticsGate`) if the feature produces runtime telemetry useful for debugging.

---

## 10. Optional Loopback MCP Adapter

WeiloX includes an optional, zero-dependency loopback MCP Streamable HTTP adapter (`LoopbackMcpServer`) built on pure JDK `ServerSocket` bound strictly to `localhost` on an ephemeral port (never `0.0.0.0`).

### Enabling & Forwarding

1. Open **Settings -> System -> ADB Test Session**, start an active session, and enable **MCP Loopback Bridge** (`mcp_loopback`). Because `mcp_loopback` is in `PREAUTH_FORBIDDEN_SCOPES`, it is always OFF by default and can never be auto-started via ADB pre-authorization.
2. In the **Loopback MCP Bridge** card, copy the port-forward command and Bearer token (the UI shows only the masked fingerprint `****...<fingerprint>`; raw tokens are kept strictly in memory and read only on explicit human button press):

```bash
adb -s <SERIAL> forward tcp:<PORT> tcp:<PORT>
```

### MCP Streamable HTTP Protocol (`POST http://localhost:<PORT>/mcp`)

All requests must use `POST http://localhost:<PORT>/mcp` with `Host: localhost:<PORT>` and `Authorization: Bearer <TOKEN>`.

- **`initialize`**: Returns `protocolVersion` (`2025-03-26`), `capabilities: {"tools": {}}`, and `serverInfo: {"name": "WeiloX", "version": "1"}`.
- **`notifications/initialized`**: Returns HTTP `202 Accepted` with an empty body.
- **`tools/list`**: Dynamically enumerates tools from `ToolRegistry` (including all six playlist tools and all twelve `plugin.*` testing tools) plus safe read/navigation tools (`get_state`, `list_targets`, `plan_navigation`, `goto_target`), strictly filtered by the active session's `grantedScopes`.
- **`tools/call`**: Enforces `SelfElevationGuard` and dispatches directly to the shared `@Singleton` `ToolRegistry` / `AgentPluginToolDispatcher` / `PluginTestToolDispatcher` / `UiAutomationEngine`, sharing 100% of `AdbAutomationSessionManager`, `PluginTrafficController` rate-limit cooldowns, per-account playlist grants, per-plugin test pre-auth bounds, and `AgentMutationLedgerStore` idempotency.

```bash
TOKEN="<COPIED_IN_MEMORY_TOKEN>"
PORT="<BOUND_PORT>"

# 1. Initialize MCP session
curl -sS -X POST "http://localhost:${PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}'

# 2. Send initialized notification (expects HTTP 202)
curl -i -sS -X POST "http://localhost:${PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","method":"notifications/initialized"}'

# 3. Discover scope-filtered tools
curl -sS -X POST "http://localhost:${PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'

# 4. Invoke a tool (e.g. list_sources when playlist_read is granted)
curl -sS -X POST "http://localhost:${PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_sources","arguments":{"requestId":"mcp-sources-001"}}}'
```

### Security Guards & Lifecycle Teardown

- **Loopback-only `Host` check (DNS rebinding defense)**: Requests with any non-loopback `Host` header are rejected with `403 Forbidden`.
- **Browser CSRF defense**: Requests with any non-empty `Origin` header are rejected with `403 Forbidden`.
- **Constant-time Bearer authentication**: Missing or invalid `Authorization: Bearer <token>` headers fail with `401 Unauthorized` via SHA-256 + `MessageDigest.isEqual`; raw tokens are never logged.
- **Framing & concurrency ceilings**: `5s` socket read timeout, `<= 8 KiB` headers (`431`), `<= 256 KiB` body (`413`), `POST /mcp` only (`404`/`405`), and max `4` concurrent connections (`503`).
- **Immediate teardown**: Turning off `mcp_loopback`, rotating/revoking the session, or reaching TTL expiry immediately closes the listening `ServerSocket` and all active client sockets.
