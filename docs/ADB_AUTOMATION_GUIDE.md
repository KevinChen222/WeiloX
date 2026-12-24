# WeiloX ADB Automation Guide (Daily Usage & Command Cookbook)

> **ADB Automation Doc Suite (Read by Purpose)**
> - **Daily usage & commands (this file)**: connecting, session lifecycle, `goto`/`act`/`wait`/`assert`/`invoke`, plugin hot-reload, diagnostics `trace`/`shots`/`video`, and Loopback MCP commands.
> - **Adding a new feature**: [ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md) — mandatory Automation & Plugin co-adaptation guide (`@IntoSet` contributors, scroll containers, overlays, state observability, diagnostics, and source parity).
> - **Maintaining `:core:automation` & security model**: [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md) — engine internals, UID 2000 & pre-auth, 12 scopes, 5 interrupt categories, `SelfElevationGuard`, idempotency ledger, 9 diagnostic sources, and ZIP archive layout.
> - **Plugin testing (`plugin.*` tools & offline CLI)**: [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · **Repository rules**: [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md).

---

## 1. Endpoints & `call` Methods Quick Reference

Debug automation uses ContentProvider authority `com.amplayer.navidrome.debug` (debug builds only, Shell UID `2000`). Plugin dev hot-reload uses `com.amplayer.navidrome.plugins` (`${applicationId}.plugins`). For scope definitions and security boundaries, see [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md).

### Read Endpoints (`content read --uri content://com.amplayer.navidrome.debug<path>`)

| Endpoint | Required Scope | Behavior |
| :--- | :--- | :--- |
| `/v1/capabilities` | None (permitted UID) | Reports `sessionActive`, `sessionId`, `remainingDurationMs`, `grantedScopes`, supported endpoints/methods, `mcpBridgeEnabled`, `diagnosticsGateMask`, and registered sources/extensions. |
| `/v1/state` | `ui_read_nav` | Reports session status, lifecycle flags (`isForeground`, `hasWindowFocus`, `isKeyguardLocked`, `isInteractive`, `sensitiveScreenActive`, `awaitingUserConfirmationCount`), `navigationStatus`, `captureStatus`, `mutationStatus`, `currentRoute`, `activeServerId`, `playbackState`, and `activeRequestCount`. |
| `/v1/requests` | Active session + any scope | Lists recent tracked automation requests (optional `?limit=<n>`). |
| `/v1/result/<id>` | Active session + any scope | Returns completed JSON result for `<id>` (optional `?waitMs=<ms>`). Returns `202` (`result_not_ready`) while pending or `404` (`request_not_found`) if unknown. |
| `/v1/diagnostics/sources` | `diagnostics` | Returns `activeGateMask` and metadata for all registered `@IntoSet DiagnosticsSource`s. |
| `/v1/ready/<requestId>` | `diagnostics`, `screenshots`, or `screenrecord` | Plain-text LF readiness check (`ready\n` or `not_ready:<reason>\n`). |
| `/v1/next-shot/<requestId>` | `screenshots` | Blocking plain-text LF checkpoint feed emitting `<node>\n` for each requested screenshot and `done\n` on finish. |
| `/v1/done/<id>` | `screenrecord` | Blocking plain-text LF completion signal for `video` mode (`done\n` or `aborted:<reason>\n`). |
| `/v1/artifacts/<requestId>` | `diagnostics`, `screenshots`, or `screenrecord` | Streams finalized binary ZIP (`application/zip`) over the provider pipe (`adb -s <SERIAL> exec-out ... > diag.zip`). |
| `/v1/shots/<requestId>/<node>` (`content write`, `w`) | `screenshots` | Accepts raw PNG stream (`screencap -p`) for positive integer `<node>`. |
| `/v1/recording/<id>` (`content write`, `w`) | `screenrecord` | Single-use binary MP4 upload stream (`<= 100 MiB`; never accepts local file paths). |
| `/v1/targets` | `ui_read_nav` | Lists canonical UI targets with live reachability (`?q=<filter>&cursor=<c>&limit=<n>`). |
| `/v1/targets/<targetId>` | `ui_read_nav` | Returns full parameter spec, supported actions, and live availability for one target. |
| `/v1/visible` | `ui_read_nav` | Returns currently visible targets and open context-menu items with dp bounds, `entryId`, `occurrence`, and `menuOwner`. |
| `/v1/children/<parentId>` | `ui_read_nav` | Paginated read-only listing of dynamic children (`plugin.library.section`, `plugin.library.section.item`, `library.playlists`, `library.playlist.track`, `library.albums`, `library.artists`, `library.songs`, `player.queue.item`). |
| `/v1/actions` | `ui_read_nav` | Returns built-in `AutomationTargetType` action sets plus registered `@IntoSet AutomationActionAdapter`s. |
| `/v1/tools` | Active session + any scope | Lists self-describing business tools (`id`, `description`, `parametersSchema`, `returnSchema`, `requiredScopes`, `sideEffectLevel`, `sourcePluginId`). |

### Call Methods (`content call --uri content://com.amplayer.navidrome.debug --method <method>`)

| Method | Required Scope / Gate | Arguments & Behavior |
| :--- | :--- | :--- |
| `session_status` | Shell UID `2000` | Returns redacted `AdbSessionStatusSnapshot` (works even when session is inactive). |
| `start_session` | Pre-auth active + unlocked + foreground | Optional `--extra durationMin:s:<N>` and `--extra scopes:s:<csv>` (must be subset of pre-authorized scopes). |
| `renew_session` | Active session + pre-auth + `allowAutoRenew` + unlocked + foreground | Optional `--extra durationMin:s:<N>`. Extends live session TTL. |
| `stop_session` | Shell UID `2000` | Optional `--arg <reason>` or `--extra reason:s:<text>`. Ends active session while preserving pre-authorization. |
| `act` | `ui_act` (+ extension scopes) | Dispatches `click`, `long_click`, `scroll`, `back`, `input_text`, or `set_slider` on a visible non-protected target (`--arg <targetId>`, `--extra action:s:<verb>`, optional `inputMode:s:coords_only`, `entryId`, `occurrence`). |
| `plan` | `ui_read_nav` | Computes deterministic normal-path step sequence to `--arg <targetId>` without mutating UI state. |
| `goto` | `ui_read_nav` (+ capture scope if capturing) | Executes planned normal-path transitions to `--arg <targetId>` and waits for settle (`actionExecuted = false`). Supports `align`, `offsetDp`, `stickyState`, `entryId`, `occurrence`, and one-shot diagnostics extras (`diagnose`, `capture`, `syncMarker`, `checkpoints`, `preRollMs`, `postRollMs`, `requestId`). |
| `prepare` | Capture scope (+ `ui_read_nav` if target set) | Prepares a diagnostics capture session (`--extra capture:s:trace\|shots\|video`, optional `sources`, `checkpoints`, `preRollMs`, `postRollMs`, `syncMarker`, `requestId`). |
| `start` | Active prepared session | Runs a prepared diagnostics session (`--arg <requestId>`), commits the ZIP bundle, and returns `summary` + `artifactUri`. |
| `wait` | `ui_read_nav` | Polls until `condition` (`visible`, `gone`, `enabled`, `settled`, `page`, `menu_open`, `menu_closed`, `checked`, `selected`) holds on `--arg <targetId>` within `timeoutMs`. |
| `assert` | `ui_read_nav` | Evaluates property expectations (`visible`, `enabled`, `checked`, `selected`, `occluded`, `settled`, `label`, `page`, `menuOwner`, `entryId`, `stickyPinned`) on `--arg <targetId>`. |
| `invoke` | Tool's `requiredScopes` (+ per-account / `allowedPluginTestIds` grants) | Invokes a host-audited business tool (`--arg <toolId>`, `--extra requestId:s:<id>`, plus tool extras). Supports all 6 playlist tools and all 12 `plugin.*` tools identically over ADB and loopback MCP. |
| `cancel` | Active session | Cancels an in-flight request (`--arg <requestId>`, optional `reason`). Preserves committed mutations and pending user confirmations. |

### Plugin Dev Endpoints (`content://com.amplayer.navidrome.plugins`, `${applicationId}.plugins`)

Requires Shell UID `2000`, active session, and `plugin_install` scope. Full Bash/zsh & Windows CMD binary pipe examples, JSON schema, hot-reload rules, and security triggers are in [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](./PLUGIN_DEVELOPMENT_GUIDE.en.md).

| Endpoint | Mode | Behavior |
| :--- | :--- | :--- |
| `/v1/preview/<requestId>` | `w` (`content write`) | Streams `.js` (`<= 2 MiB`) or `.zip`/`.wlxplugin` (`<= 4.25 MiB`) for dry-run inspection without installing. |
| `/v1/install/<requestId>` | `w` (`content write`) | Streams binary plugin payload; short-circuits identical `contentSha256` as `unchanged`, auto-updates allowlisted plugins when no security trigger fires, or opens local human confirmation. |
| `/v1/preview/<requestId>/result` | `r` (`content read`) | Awaits upload completion and returns redacted `schemaVersion: 1` JSON result. |
| `/v1/install/<requestId>/result` | `r` (`content read`) | Awaits upload completion and returns redacted `schemaVersion: 1` JSON result (read-only; never re-installs). |

---

## 2. Copyable USB & Wireless `adb` Commands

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
```

---

## 3. Host-Audited Agent Playlist Tools (`--method invoke`)

Discover all six playlist tools and their schemas via `/v1/tools`. Per-`(serverId, accountRef)` memory-only grants, idempotency ledger (`adb_mutation_ledger.json`), and `Retry-After` cooldown rules are documented in [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md#6-playlist-tool-authorization-idempotency-ledger--retry-after-decoupling).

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

## 4. Host-Audited Plugin Testing Tools (`plugin.*`)

`:core:automation` registers **12 host-audited `plugin.*` tools** (`plugin.list`, `plugin.inspect`, `plugin.capabilities`, `plugin.test.catalog`, `plugin.test.schema`, `plugin.logs`, `plugin.test.run`, `plugin.test.suite`, `plugin.test.status`, `plugin.test.result`, `plugin.test.cancel`, `plugin.test.report`), exposed identically over `/v1/tools`, ADB `--method invoke`, and loopback MCP. All 12 require `plugin_test_read` (bounded to `allowedPluginTestIds` under pre-auth); real playback E2E (`runtime.playback.e2e`) additionally requires manually granted `plugin_test_playback`.

For daily offline/live commands, see [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md). For the 51-hook matrix and schemas, see [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md).

---

## 5. Diagnostics Capture Workflows (`trace`, `shots`, `video`)

Diagnostics collection is opt-in and zero-overhead when idle (`DiagnosticsGate`). For the 9 built-in diagnostic sources, ZIP bundle layout, and `coarse_window` vs. `syncMarker` alignment details, see [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md#7-diagnostics-gate-9-built-in-sources--zip-archive-layout).

| Mode | Required Scope | Summary |
| :--- | :--- | :--- |
| `off` | None | Default. Normal navigation without diagnostics overhead. |
| `trace` | `diagnostics` (+ `ui_read_nav` if navigating) | Clock anchor, `steps.jsonl`, delta-encoded `frames.jsonl`, redacted `logs.jsonl`, and `summary.json`. |
| `shots` | `screenshots` (+ `ui_read_nav` if navigating) | `trace` + checkpoint-synchronized PNG screenshots streamed via `/v1/shots/<requestId>/<node>`. |
| `video` | `screenrecord` (+ `ui_read_nav` if navigating) | `trace` + `screenrecord` MP4 uploaded via `/v1/recording/<id>` and indexed in `video-index.jsonl`. Aborts and drops video on sensitive screens. |

### Selective Source Capture Example

Pass `--extra sources:s:<csv>` on `prepare` or `goto` to activate only specific `DiagnosticsSource`s (leaving all unrelated gate bits at `0`):

```bash
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method goto \
  --arg player.controls \
  --extra capture:s:trace \
  --extra sources:s:perf.runtime,playback.core \
  --extra requestId:s:trace-perf-playback-001
```

### A. Multi-line `trace` Capture (One-Shot `goto` + Pull ZIP)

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

### B. Single-line `trace` Capture + Pull ZIP

```bash
adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method goto --arg library.header.title --extra stickyState:s:after --extra diagnose:s:true --extra requestId:s:trace-001 && adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/trace-001" > trace-001.zip
```

### C. Multi-line `shots` Capture (`prepare` -> `ready` -> Upload Loop + `start` -> Pull ZIP)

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

# 5. Stream finalized ZIP bundle
adb -s "$SERIAL" exec-out \
  "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" \
  > "${REQ_ID}.zip"

unzip -l "${REQ_ID}.zip"
```

### D. Single-line `shots` Capture + Pull ZIP

```bash
REQ_ID=shots-001; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method prepare --arg library.header.title --extra capture:s:shots --extra stickyState:s:after --extra requestId:s:$REQ_ID && (while NODE=$(adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/next-shot/$REQ_ID | tr -d '\r\n') && [ -n "$NODE" ] && [ "$NODE" != "done" ]; do adb -s <SERIAL> shell "screencap -p | content write --uri content://com.amplayer.navidrome.debug/v1/shots/$REQ_ID/$NODE"; done) & PID=$!; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method start --arg $REQ_ID; wait $PID; adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > ${REQ_ID}.zip
```

### E. Multi-line `video` Capture (`prepare` -> `ready` -> `screenrecord` + `/v1/done` + `SIGINT` + `/v1/recording` -> Pull ZIP)

> **Privacy Warning (`screenrecord` scope)**: `screenrecord` records the entire visible Android screen, including system notifications and overlays. Always keep the cleanup `trap` so `screenrecord` receives `SIGINT` and temporary device files are removed on exit or interrupt.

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

# 3. Record inside an on-device shell with mandatory SIGINT + temp-dir cleanup trap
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

### F. Single-line `video` Capture + Pull ZIP (with Mandatory Cleanup `trap`)

```bash
REQ_ID=video-001; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method prepare --arg library.header.title --extra capture:s:video --extra stickyState:s:after --extra preRollMs:s:300 --extra postRollMs:s:500 --extra requestId:s:$REQ_ID && [ "$(adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID | tr -d '\r\n')" = "ready" ] && adb -s <SERIAL> shell "d=/data/local/tmp/weilox_vid_${REQ_ID}_\$\$; mkdir -p \"\$d\"; rec=\"\"; trap 'kill -INT \"\$rec\" 2>/dev/null; wait \"\$rec\" 2>/dev/null; rm -rf \"\$d\"' EXIT INT TERM HUP; screenrecord --time-limit 60 \"\$d/screen.mp4\" & rec=\$!; content call --uri content://com.amplayer.navidrome.debug --method start --arg $REQ_ID & sp=\$!; done_line=\$(content read --uri content://com.amplayer.navidrome.debug/v1/done/$REQ_ID | tr -d '\r\n'); kill -INT \"\$rec\" 2>/dev/null; wait \"\$rec\" 2>/dev/null; rec=\"\"; wait \"\$sp\"; [ \"\$done_line\" = \"done\" ] && [ -s \"\$d/screen.mp4\" ] && content write --uri content://com.amplayer.navidrome.debug/v1/recording/$REQ_ID < \"\$d/screen.mp4\"" && adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > ${REQ_ID}.zip
```

---

## 6. Optional Loopback MCP Adapter

WeiloX includes an optional, zero-dependency loopback MCP Streamable HTTP adapter (`LoopbackMcpServer`) bound strictly to `localhost` on an ephemeral port (never `0.0.0.0`). Security guards (DNS rebinding, CSRF, constant-time Bearer auth, framing/concurrency limits, immediate teardown) are detailed in [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md#8-loopback-mcp-security-guards--lifecycle-teardown).

### Enabling & Forwarding

1. Open **Settings -> System -> ADB Test Session**, start an active session, and enable **MCP Loopback Bridge** (`mcp_loopback`, always OFF by default and never pre-authorized).
2. Copy the port-forward command and in-memory Bearer token from the **Loopback MCP Bridge** card:

```bash
adb -s <SERIAL> forward tcp:<PORT> tcp:<PORT>
```

### MCP Streamable HTTP Protocol (`POST http://localhost:<PORT>/mcp`)

All requests must use `POST http://localhost:<PORT>/mcp` with `Host: localhost:<PORT>` and `Authorization: Bearer <TOKEN>`.

- **`initialize`**: returns `protocolVersion` (`2025-03-26`), `capabilities: {"tools": {}}`, and `serverInfo: {"name": "WeiloX", "version": "1"}`.
- **`notifications/initialized`**: returns HTTP `202 Accepted` with an empty body.
- **`tools/list`**: enumerates scope-filtered tools from `ToolRegistry` (6 playlist tools, 12 `plugin.*` tools, plus `get_state`, `list_targets`, `plan_navigation`, `goto_target`).
- **`tools/call`**: enforces `SelfElevationGuard` and dispatches directly to the shared `@Singleton` dispatchers (`ToolRegistry` / `AgentPluginToolDispatcher` / `PluginTestToolDispatcher` / `UiAutomationEngine`).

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
