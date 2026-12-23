# WeiloX ADB Automation & Diagnostics Guide

Reference guide for the `:core:automation` engine, debug-only ADB `ContentProvider` transport, scope model, lifecycle interrupt guarantees, and `adb -s <SERIAL>` commands. See [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md) for module layering and repository rules.

---

## 1. Architecture Overview

- **`:core:automation` (L1 0-Compose engine)**: Zero Compose, zero Room/Media3/OkHttp dependencies. Houses:
  - `AdbAutomationSessionManager` — in-memory session state machine, TTL expiry on a monotonic clock, independent scope toggles, per-account playlist grants, plugin dev allowlist, and in-memory 256-bit MCP bearer token hashing/verification.
  - `AutomationLifecycleGuard` — volatile fast-path idle guard for 120Hz touch dispatch and strict 5-category interrupt separation across touch, foreground, window focus, keyguard lock, display interactivity, and sensitive screens.
  - `SelfElevationGuard` — hard policy boundary preventing automation from modifying `settings.adb_test_session*`, escalating scopes, extending expiry, approving plugin privilege prompts, toggling MCP, or reading raw bearer tokens.
  - `AutomationRequestRegistry` — bounded in-memory request tracking (`RUNNING`, `AWAITING_USER_CONFIRMATION`, `SUCCEEDED`, `FAILED`, `CANCELLED`) with `waitMs` result awaiting.
  - `AdbCallerGuard` — caller UID/isolation verification, `requestId` validation (`^[A-Za-z0-9._-]{1,64}$`, rejecting `.` and `..`), and asynchronous UTF-8 `ParcelFileDescriptor` pipe streaming (`openUtf8ReadPipe`) to prevent binder pipe deadlocks.
  - `DebugProviderDispatcher` — pure JVM-testable URI and `call` router delegating to optional `AutomationHostStateProvider`, `@IntoSet AutomationCommandExtension`, and `AutomationDiagnosticsCatalog`.
- **`:core:common` diagnostics primitives**:
  - `DiagnosticsGate` — single `@Volatile` bitmask (`BIT_NONE` when idle) so production hot paths incur zero allocation when diagnostics are inactive.
  - `DiagnosticsSource` (`@IntoSet`) and `DiagnosticsCorrelationContext` — pluggable diagnostic sources with per-source redaction policies and request correlation IDs.
- **`:app` host integration**:
  - Debug-only `ContentProvider` with authority `com.amplayer.navidrome.debug` (absent from release builds).
  - Settings entry at **Settings -> System -> ADB Test Session** (`SettingsSubPage.ADB_TEST_SESSION`) for human-only session start, duration selection (`15 min` / `30 min` / `60 min`), scope toggles, and immediate revocation.

---

## 2. Authority & Caller Security

- **ContentProvider authority**: `com.amplayer.navidrome.debug`
- **Permitted callers**: `adb shell` (UID `2000`) and `root` (UID `0`), plus the host app's own UID when explicitly permitted for local instrumentation.
- **Rejected callers**: Any isolated process (`Process.isIsolated()` or UID `99000..99999`, including `:source_sandbox`) and all third-party applications receive `caller_denied`.
- **Memory-only lifecycle**: Session state, grants, and bearer tokens are never persisted to disk and clear immediately on revocation, expiry, or process exit.

---

## 3. Endpoints & `call` Methods

### Read Endpoints (`content read --uri content://com.amplayer.navidrome.debug<path>`)

| Endpoint | Required Scope | Behavior |
| :--- | :--- | :--- |
| `/v1/capabilities` | None (always readable by permitted UID) | Reports `sessionActive`, `sessionId` (when active), `remainingDurationMs`, `grantedScopes`, supported endpoints/methods, `mcpBridgeEnabled`, `diagnosticsGateMask`, and (when active with `ui_read_nav` or `diagnostics`) registered diagnostics sources and extensions. |
| `/v1/state` | `ui_read_nav` | Reports session status, lifecycle flags (`isForeground`, `hasWindowFocus`, `isKeyguardLocked`, `isInteractive`, `sensitiveScreenActive`, `awaitingUserConfirmationCount`), `navigationStatus`, `captureStatus`, `mutationStatus`, `currentRoute`, `activeServerId`, `playbackState`, and `activeRequestCount`. Optional `?target=<id>` is checked against `SelfElevationGuard.checkReadTarget`. |
| `/v1/requests` | Active session + any granted scope | Lists recent tracked automation requests (optional `?limit=<n>`). |
| `/v1/result/<id>` | Active session + any granted scope | Returns completed JSON result for `<id>` (optional `?waitMs=<ms>`). Returns HTTP `202` (`result_not_ready`, retryable) while pending or `404` (`request_not_found`) if unknown. |
| `/v1/diagnostics/sources` | `diagnostics` | Returns `activeGateMask` and metadata for every registered `@IntoSet DiagnosticsSource`. |

### Call Methods (`content call --uri content://com.amplayer.navidrome.debug --method <method>`)

| Method | Required Scope | Arguments & Behavior |
| :--- | :--- | :--- |
| `act` | `ui_act` (+ extension `requiredScopes`) | Dispatches an action to a registered `AutomationCommandExtension`. Uses `--arg` as `target` (or `--extra target:s:<id>`), `--extra action:s:<action>` (defaults to `click`), and optional `--extra requestId:s:<id>`. Both `--arg` and all `--extra` entries pass through `SelfElevationGuard.checkAction`. |
| `cancel` | Active session | Cancels an in-flight request identified by `--arg <requestId>` or `--extra requestId:s:<id>` (optional `--extra reason:s:<text>`). Preserves committed mutations and pending user confirmations. |

---

## 4. Ten Independent Scopes

Starting a session from **ADB Test Session** enables `ui_read_nav` only; all other nine scopes default to OFF and must be enabled individually by the user.

| Scope Enum | Wire Name | Purpose & Constraints |
| :--- | :--- | :--- |
| `UI_READ_NAV` | `ui_read_nav` | Default ON on session start. Grants `/v1/state` and read-only route/state inspection. |
| `UI_ACT` | `ui_act` | Required base scope for `call act` dispatch on non-protected targets. |
| `DIAGNOSTICS` | `diagnostics` | Grants `/v1/diagnostics/sources` and diagnostic source inspection. |
| `SCREENSHOTS` | `screenshots` | Permits automation-triggered screenshots while foreground, focused, unlocked, and off sensitive screens. |
| `SCREENRECORD` | `screenrecord` | Permits screen recording under the same lifecycle guards. **Privacy warning**: system notifications, overlays, or other visible content may be captured during recording. |
| `PLUGIN_INSTALL` | `plugin_install` | Permits allowlisted plugin dev updates; disabling clears the dev allowlist. Privilege escalations always require human confirmation. |
| `PLAYLIST_READ` | `playlist_read` | Independent playlist read scope; also requires a matching per-`(serverId, accountRef)` grant. |
| `PLAYLIST_WRITE` | `playlist_write` | Independent playlist write scope; also requires a matching per-`(serverId, accountRef)` grant. |
| `PLAYLIST_NAV` | `playlist_nav` | Independent post-write playlist navigation scope; also requires a matching per-`(serverId, accountRef)` grant. |
| `MCP_LOOPBACK` | `mcp_loopback` | Default OFF. Optional local loopback bridge bound to `localhost`, protected by a 256-bit in-memory bearer token verified with constant-time SHA-256 comparison. |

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

- Target or mutate `settings.adb_test_session*`, `adb_test_session*`, `automation_session*`, `plugin_privilege*`, `plugin_permission_confirm*`, or `mcp_bridge*`.
- Invoke actions that start/extend/renew sessions, grant/expand scopes, approve plugin installs or privilege escalations, or toggle/rotate MCP bridge settings.
- Read, copy, reveal, or export raw MCP bearer tokens (including via `/v1/state?target=...`).

Read-only inspection of `settings.adb_test_session` remains permitted; all authorization changes require direct human interaction in the Settings UI.

---

## 7. Copyable USB & Wireless `adb` Commands

Always pass `-s <SERIAL>` explicitly (never run bare `adb` when multiple devices or emulators may be attached).

```bash
# 1. Discover device serials (USB or wireless)
adb devices -l

# Optional: pair and connect over wireless debugging
adb pair <DEVICE_IP>:<PAIR_PORT>
adb connect <DEVICE_IP>:<DEBUG_PORT>

# 2. Check capabilities & current session state (works even when session is inactive)
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/capabilities

# 3. Read host & lifecycle state (requires active session with ui_read_nav)
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/state

# 4. List registered diagnostics sources (requires diagnostics)
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/diagnostics/sources

# 5. List tracked requests and fetch a specific result
adb -s <SERIAL> shell content read --uri "content://com.amplayer.navidrome.debug/v1/requests?limit=20"
adb -s <SERIAL> shell content read --uri "content://com.amplayer.navidrome.debug/v1/result/<REQUEST_ID>?waitMs=2000"

# 6. Dispatch a UI action (requires ui_act; non-protected target only)
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method act \
  --arg <TARGET_ID> \
  --extra action:s:click \
  --extra requestId:s:req-001

# 7. Cancel an in-flight request
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method cancel \
  --arg req-001 \
  --extra reason:s:user_abort

# 8. Optional local loopback forwarding for localhost MCP bridge (never expose on 0.0.0.0)
adb -s <SERIAL> forward tcp:<LOCAL_PORT> tcp:<DEVICE_LOCALHOST_PORT>
# Connect client strictly to http://localhost:<LOCAL_PORT> with the in-memory bearer token
```
