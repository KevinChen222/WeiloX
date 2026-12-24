# WeiloX Plugin Testing Guide (Daily Usage & Workflows)

> **Plugin Testing Doc Suite (Read by Purpose)**
> - **Daily testing & workflows (this file)**: offline JVM contract CLI (`:core:plugin-runtime:testPluginContract`), the 12 on-device `plugin.*` ADB/MCP tools, built-in case IDs, and copyable Bash/zsh, Windows CMD, and Loopback MCP workflows.
> - **Deep reference & framework extension**: [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md) — module layering, security guarantees, 3-layer/5-capability/9-suite/root-cause taxonomy, full 51-hook + 2 LX matrix, `entityRef` chaining, playback context restore, `PluginLyricsParseInspector`, JSON schemas, and the contributor 6-file hook parity checklist.
> - **Related guides**: [WeiloX-Plugin-SDK](https://github.com/KevinChen222/WeiloX-Plugin-SDK) · [ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md) · [ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md) · [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](./PLUGIN_DEVELOPMENT_GUIDE.en.md) · [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md).

---

## 1. Safety & Scope Quick Summary

- **Release APK compatible & default OFF**: Works on signed Release APKs via `com.amplayer.navidrome.debug` and `com.amplayer.navidrome.plugins`, restricted to Shell UID `2000` (`adb shell`) and strictly OFF until a human starts a session or configures pre-authorization in **Settings -> System -> ADB Test Session**.
- **Scopes**:
  - `plugin_test_read` — required by all 12 `plugin.*` tools (supports optional per-`pluginId` pre-auth bounded to `allowedPluginTestIds`).
  - `plugin_test_playback` — required for real playback E2E (`runtime.playback.e2e` / `integration.ui.playback_sync`, with automatic playback context restore); **never** pre-authorized.
  - `playlist_write` + per-`(serverId, accountRef)` write grant — required for the 10 account/playlist mutation hooks; **never** pre-authorized.
- **Zero arbitrary code & zero secret leakage**: Only registered host `caseId`s execute; secrets, cookies, tokens, plaintext `userVariables`, `sourcePayloadJson`, and DRM keys are stripped from all logs and reports. Runs execute serially on `LOW` priority traffic and circuit-break immediately on `RATE_LIMITED` / `429`, `VERIFICATION_REQUIRED`, or `AUTH_EXPIRED`.

Full security architecture, scope rules, and taxonomy tables are in [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md).

---

## 2. Offline JVM Contract Testing (`:core:plugin-runtime:testPluginContract`)

Before pushing any plugin to a device, run the hermetic JVM contract test task in `:core:plugin-runtime`. It evaluates `.js`, `.zip`/`.wlxplugin`, or unpacked plugin directories inside the real QuickJS sandbox with an offline HTTP proxy (`OfflineContractHttpProxy` — zero outbound network traffic) and emits the **exact same** `PluginTestRunReport` JSON schema (`:core:source`) used by on-device `:core:automation`.

### Gradle Properties (`core/plugin-runtime/build.gradle.kts`)

| Property | Required | Description |
| :--- | :-: | :--- |
| `-PpluginFile=<path>` | Yes | Path to `.js` script, `.zip`/`.wlxplugin` package, or unpacked plugin directory (e.g., `docs/plugin-sdk/demo-plugin-pkg`). |
| `-Plang=<lang>` | No | Locale tag passed to the sandbox (`--lang`, default `en`). |
| `-PhostVersion=<ver>` | No | Host SemVer override (`--host-version`, defaults to `versionName` extracted from `app/build.gradle.kts`). |
| `-PoutputReport=<file>` | No | Writes the pretty-printed `PluginTestRunReport` JSON to `<file>` (`--output-report`). |
| `-Pjson=true` | No | Prints full `PluginTestRunReport` JSON to stdout instead of the text summary (`--json`). |

Exit codes from `PluginContractTestCli`: `0` = all contract steps succeeded, `1` = contract failure, `2` = missing/invalid arguments.

**Bash / zsh**:
```bash
# 1. Sandbox script & manifest verifier
./gradlew :core:plugin-runtime:verifyPluginScript \
  -PpluginFile=docs/plugin-sdk/demo-plugin-pkg

# 2. Offline contract test emitting shared PluginTestRunReport JSON
./gradlew :core:plugin-runtime:testPluginContract \
  -PpluginFile=docs/plugin-sdk/demo-plugin-pkg \
  -Plang=en \
  -PoutputReport=build/reports/demo-contract-report.json \
  -Pjson=true

# 3. Validate & pack modular directory into a clean .zip archive
./gradlew :core:plugin-runtime:packPluginZip \
  -PpluginDir=docs/plugin-sdk/demo-plugin-pkg \
  -PoutputZip=build/outputs/demo-plugin.zip
```

**Windows CMD**:
```cmd
gradlew.bat :core:plugin-runtime:verifyPluginScript -PpluginFile=docs\plugin-sdk\demo-plugin-pkg
gradlew.bat :core:plugin-runtime:testPluginContract -PpluginFile=docs\plugin-sdk\demo-plugin-pkg -Plang=en -PoutputReport=build\reports\demo-contract-report.json -Pjson=true
gradlew.bat :core:plugin-runtime:packPluginZip -PpluginDir=docs\plugin-sdk\demo-plugin-pkg -PoutputZip=build\outputs\demo-plugin.zip
```

---

## 3. Complete Interface Reference: All 12 `plugin.*` Tools

All `12` tools are registered via `@IntoSet AutomationToolContributor` (`PluginTestToolContributors` -> `PluginTestAutomationModule`). They appear identically in:
- **ADB discovery**: `content read --uri content://com.amplayer.navidrome.debug/v1/tools`
- **ADB execution**: `content call --uri content://com.amplayer.navidrome.debug --method invoke --arg <toolId> --extra requestId:s:<reqId> ...`
- **Loopback MCP**: `POST http://localhost:<LOCAL_PORT>/mcp` (`tools/list` and `tools/call`).

Every invocation requires an active session, a valid `requestId` (`^[A-Za-z0-9._-]{1,64}$`, excluding `.` and `..`), and at least `plugin_test_read`.

| Tool ID | Required Base Scope | Side-Effect Level | Parameters (`*` = required) | Return DTO |
| :--- | :--- | :--- | :--- | :--- |
| `plugin.list` | `plugin_test_read` | `read_only` | *(none)* — automatically filtered to `allowedPluginTestIds` when pre-auth ceiling is active (`preAuthCeilingActive: true`). | `PluginListToolResponse` |
| `plugin.inspect` | `plugin_test_read` | `read_only` | `pluginId`* (`string`) — returns manifest metadata, actual `exportedHooks` / `lxEnhancerActions`, `networkPolicyAllowedHosts`, auth/rate-limit/cache state, and `userVariablePresence` (zero secrets). | `PluginInspectToolResponse` |
| `plugin.capabilities` | `plugin_test_read` | `read_only` | `pluginId`* (`string`), `hasSeedData` (`bool`, optional, default `false`) — per-hook `PluginHookAvailability` list from real exports. | `PluginCapabilitiesToolResponse` |
| `plugin.test.catalog` | `plugin_test_read` | `read_only` | `suite` (`smoke`\|`search`\|`playback`\|`lyrics`\|`library`\|`auth`\|`compatibility`\|`regression`\|`full`), `layer` (`contract`\|`runtime`\|`integration`), `pluginKind` (`PRIMARY`\|`LX_ENHANCER`) — all optional filters. | `PluginTestCatalogToolResponse` |
| `plugin.test.schema` | `plugin_test_read` | `read_only` | *(none)* — returns `schemaVersion` (`1`), enum lists, and Draft-07 JSON schemas (`declarativePlanSchemaJson`, `reportSchemaJson`). | `PluginTestSchemaToolResponse` |
| `plugin.test.run` | `plugin_test_read` (+ step scopes) | `local_state` | Either `planJson` (`PluginDeclarativeTestPlan` JSON) **or** `pluginId` + `caseId` with optional `paramsJson` (JSON object), `entityRef`, `query`, `restorePlaybackContext` (`bool`, default `true`). | `PluginTestRunToolResponse` |
| `plugin.test.suite` | `plugin_test_read` (+ step scopes) | `local_state` | `pluginId`* (`string`), `suite` (default `smoke`), `layer` (optional), `paramsJson` (optional JSON object), `entityRef`, `query`, `restorePlaybackContext` (`bool`, default `true`), `stopOnFirstFailure` (`bool`, default `false`), `maxHttpRequests` (`int`, `1..200`, default `40`). | `PluginTestRunToolResponse` |
| `plugin.test.status` | `plugin_test_read` | `read_only` | `runId` or `targetRequestId` (at least one required) — live/terminal run status and step counters. | `PluginTestStatusToolResponse` |
| `plugin.test.result` | `plugin_test_read` | `read_only` | `runId` or `targetRequestId` (at least one required) — full sanitized `PluginTestRunReport`. | `PluginTestRunToolResponse` |
| `plugin.test.cancel` | `plugin_test_read` | `local_state` | `runId` or `targetRequestId` (at least one required), `reason` (`string`, optional, default `cancelled_by_caller`) — cancels active run and invalidates its cached entity refs. | `PluginTestCancelToolResponse` |
| `plugin.test.report` | `plugin_test_read` | `read_only` | `runId` or `targetRequestId` (at least one required), `format` (`json`\|`markdown`\|`both`, default `json`). | `PluginTestReportToolResponse` |
| `plugin.logs` | `plugin_test_read` | `read_only` | `pluginId` (optional), `startMs` (`int` epoch-ms, optional), `endMs` (`int` epoch-ms, optional), `limit` (`int`, `1..1000`, default `200`). | `PluginLogsToolResponse` |

### 3.1 Built-In Test Case ID Conventions

- **Primary hook cases** (51 hooks x 2 layers = 102 cases): `contract.hook.<hookName>` and `runtime.hook.<hookName>` (e.g., `contract.hook.search`, `runtime.hook.getMediaSource`, `contract.hook.qrAuth.createQr`).
- **LX Music v2.0+ enhancer cases** (2 actions x 2 layers = 4 cases): `contract.lx.musicUrl`, `runtime.lx.musicUrl`, `contract.lx.lyric`, `runtime.lx.lyric`.
- **Non-hook contract cases**: `contract.manifest`, `contract.capabilities`, `contract.compatibility`, `contract.lx.manifest`, `contract.lx.capabilities`, `contract.lx.compatibility`.
- **Specialized runtime cases**:
  - `runtime.playback.e2e` — Real `PlaybackController` verification (`entityRef`* required; optional `seekTargetMs`, `verifyPauseResume` default `true`, `verifyLyricsSync` default `false`; requires `plugin_test_read` + `plugin_test_playback`).
  - `runtime.lyrics.parse` — Fetches `getLyric` and runs `PluginLyricsParseInspector` (`entityRef`* required; requires `plugin_test_read`).
  - `runtime.regression.cache_isolation` — Runs `search` with `bypassCache=true` and asserts `cacheHit=false` (optional `query` default `"test"`, `type` default `"music"`).
- **Integration cases** (optional `capture`: `trace`\|`shots`\|`video`, default `trace`):
  - `integration.ui.plugin_browse` (requires `plugin_test_read`, `ui_read_nav`, `diagnostics`).
  - `integration.ui.search_consistency` (requires `plugin_test_read`, `ui_read_nav`, `diagnostics`).
  - `integration.ui.playback_sync` (requires `plugin_test_read`, `plugin_test_playback`, `ui_read_nav`, `diagnostics`).

### 3.2 Common Tool Error Codes (`AutomationErrorCodes`)

| Error Code | Meaning |
| :--- | :--- |
| `session_inactive` | No active ADB automation session or TTL expired. |
| `scope_denied` | Missing `plugin_test_read` / step scope, missing per-account playlist write grant, or `pluginId` outside `allowedPluginTestIds` pre-auth ceiling. |
| `self_elevation_forbidden` | Action, target, or parameter attempted to access or mutate session/pre-auth/privilege/MCP controls. |
| `bad_request` | Invalid `planJson`/`paramsJson`, unknown suite/layer/caseId, forbidden execution/sensitive param key, or forward/unknown `outputRefAlias`. |
| `not_found` | Target `pluginId`, `runId`, `targetRequestId`, or suite cases not found. |
| `invalid_request_id` | `requestId` failed `^[A-Za-z0-9._-]{1,64}$` validation. |
| `caller_denied` | Calling UID is not Shell UID `2000`. |

---

## 4. Copyable End-to-End Developer & PC Agent Workflows

Always pass `-s <SERIAL>` explicitly (run `adb devices -l` first). Always use `localhost` (never a raw loopback IP literal or `0.0.0.0`) for MCP port forwarding.

### 4.1 Bash / zsh Full Loop (Develop -> Offline Contract -> Hot-Reload -> Test -> Diagnose -> Regress)

```bash
SERIAL="<DEVICE_SERIAL_OR_IP_PORT>"
PLUGIN_DIR="docs/plugin-sdk/demo-plugin-pkg"
PLUGIN_ZIP="build/outputs/demo-plugin.zip"
PLUGIN_ID="demo_music_source"

# 1. Offline JVM sandbox verification, contract test, and ZIP packaging
./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile="$PLUGIN_DIR"
./gradlew :core:plugin-runtime:testPluginContract \
  -PpluginFile="$PLUGIN_DIR" \
  -PoutputReport="build/reports/contract.json" \
  -Pjson=true
./gradlew :core:plugin-runtime:packPluginZip \
  -PpluginDir="$PLUGIN_DIR" \
  -PoutputZip="$PLUGIN_ZIP"

# 2. Check ADB session & pre-auth status (start pre-authorized read session if enabled)
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method session_status

adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start_session \
  --extra durationMin:s:30 \
  --extra scopes:s:plugin_install,plugin_test_read

# 3. Binary hot-reload install (requires active session + plugin_install)
cat "$PLUGIN_ZIP" | adb -s "$SERIAL" exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/install/req-install-001"
adb -s "$SERIAL" shell content read \
  --uri content://com.amplayer.navidrome.plugins/v1/install/req-install-001/result

# 4. Discover installed plugins, manifest/export inspection, capabilities, catalog & schemas
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.list --extra requestId:s:ptf-list-001

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.inspect --extra requestId:s:ptf-inspect-001 \
  --extra pluginId:s:"$PLUGIN_ID"

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.capabilities --extra requestId:s:ptf-caps-001 \
  --extra pluginId:s:"$PLUGIN_ID" --extra hasSeedData:s:true

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.catalog --extra requestId:s:ptf-cat-001 \
  --extra suite:s:smoke

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.schema --extra requestId:s:ptf-schema-001

# 5. Execute a single registered test case (search -> inspect emittedEntityRefs such as ref_1)
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.run --extra requestId:s:ptf-search-001 \
  --extra pluginId:s:"$PLUGIN_ID" \
  --extra caseId:s:runtime.hook.search \
  --extra query:s:"Nocturne"

# 6. Execute a chained declarative JSON plan (search -> getMediaSource -> real playback -> lyrics parse)
#    Note: runtime.playback.e2e requires plugin_test_playback manually enabled in Settings UI.
#    Note: Android's `content call --extra` splits on unescaped `:`, so escape `:` as `\:` inside JSON
#    values (`planJson` / `paramsJson`) and single-quote the extra inside the remote `adb shell` command.
PLAN_JSON='{"schemaVersion":1,"planId":"e2e_chain_01","pluginId":"demo_music_source","restorePlaybackContext":true,"steps":[{"stepId":"s1","caseId":"runtime.hook.search","params":{"query":"Nocturne","type":"music"},"outputRefAlias":"song1"},{"stepId":"s2","caseId":"runtime.hook.getMediaSource","inputRefBindings":{"entityRef":"song1"}},{"stepId":"s3","caseId":"runtime.playback.e2e","inputRefBindings":{"entityRef":"song1"},"params":{"verifyPauseResume":"true","verifyLyricsSync":"true"}},{"stepId":"s4","caseId":"runtime.lyrics.parse","inputRefBindings":{"entityRef":"song1"}}]}'
PLAN_ESCAPED="${PLAN_JSON//:/\\:}"
adb -s "$SERIAL" shell "content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.test.run --extra requestId:s:ptf-chain-001 --extra 'planJson:s:${PLAN_ESCAPED}'"

# 7. Run built-in suites (smoke, lyrics, regression)
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.suite --extra requestId:s:ptf-smoke-001 \
  --extra pluginId:s:"$PLUGIN_ID" \
  --extra suite:s:smoke \
  --extra maxHttpRequests:s:40

# 8. Query run status, full result, export JSON+Markdown report, or cancel an active run
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.status --extra requestId:s:ptf-stat-001 \
  --extra targetRequestId:s:ptf-chain-001

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.result --extra requestId:s:ptf-res-001 \
  --extra targetRequestId:s:ptf-chain-001

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.report --extra requestId:s:ptf-rep-001 \
  --extra targetRequestId:s:ptf-chain-001 \
  --extra format:s:both

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.cancel --extra requestId:s:ptf-can-001 \
  --extra targetRequestId:s:ptf-chain-001 \
  --extra reason:s:user_abort

# 9. Correlate redacted plugin diagnostic logs using logWindowStartMs / logWindowEndMs from report
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.logs --extra requestId:s:ptf-logs-001 \
  --extra pluginId:s:"$PLUGIN_ID" \
  --extra startMs:s:<LOG_WINDOW_START_MS> \
  --extra endMs:s:<LOG_WINDOW_END_MS> \
  --extra limit:s:100

# 10. After fixing root cause: re-pack, hot-reload install (step 3), and re-run regression suite
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.suite --extra requestId:s:ptf-reg-002 \
  --extra pluginId:s:"$PLUGIN_ID" \
  --extra suite:s:regression \
  --extra query:s:"Nocturne"
```

### 4.2 Windows CMD Copyable Commands

```cmd
set SERIAL=<DEVICE_SERIAL_OR_IP_PORT>
set PLUGIN_ID=demo_music_source

REM 1. Offline verification, contract test, and packaging
gradlew.bat :core:plugin-runtime:verifyPluginScript -PpluginFile=docs\plugin-sdk\demo-plugin-pkg
gradlew.bat :core:plugin-runtime:testPluginContract -PpluginFile=docs\plugin-sdk\demo-plugin-pkg -PoutputReport=build\reports\contract.json
gradlew.bat :core:plugin-runtime:packPluginZip -PpluginDir=docs\plugin-sdk\demo-plugin-pkg -PoutputZip=build\outputs\demo-plugin.zip

REM 2. Check session status & start pre-authorized session
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method session_status
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method start_session --extra durationMin:s:30 --extra scopes:s:plugin_install,plugin_test_read

REM 3. Binary hot-reload install & read result
type build\outputs\demo-plugin.zip | adb -s %SERIAL% exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/install/req-install-001"
adb -s %SERIAL% shell content read --uri content://com.amplayer.navidrome.plugins/v1/install/req-install-001/result

REM 4. Inspect plugin & classify capabilities
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.list --extra requestId:s:ptf-list-001
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.inspect --extra requestId:s:ptf-inspect-001 --extra pluginId:s:%PLUGIN_ID%
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.capabilities --extra requestId:s:ptf-caps-001 --extra pluginId:s:%PLUGIN_ID% --extra hasSeedData:s:true

REM 5. Run smoke suite, export Markdown+JSON report, and pull redacted logs
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.test.suite --extra requestId:s:ptf-smoke-001 --extra pluginId:s:%PLUGIN_ID% --extra suite:s:smoke --extra query:s:Nocturne
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.test.report --extra requestId:s:ptf-rep-001 --extra targetRequestId:s:ptf-smoke-001 --extra format:s:both
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.logs --extra requestId:s:ptf-logs-001 --extra pluginId:s:%PLUGIN_ID% --extra limit:s:100
```

### 4.3 Loopback MCP Invocation (`http://localhost:<LOCAL_PORT>/mcp`)

When **MCP Loopback Bridge** (`mcp_loopback`) is manually enabled in **Settings -> System -> ADB Test Session** alongside `plugin_test_read` (and optionally `plugin_test_playback`), forward the ephemeral device port and call the exact same `plugin.*` tools over MCP Streamable HTTP:

**Bash / zsh**:
```bash
SERIAL="<DEVICE_SERIAL_OR_IP_PORT>"
LOCAL_PORT="<LOCAL_PORT>"
DEVICE_PORT="<BOUND_DEVICE_PORT>"
TOKEN="<COPIED_IN_MEMORY_BEARER_TOKEN>"

adb -s "$SERIAL" forward "tcp:${LOCAL_PORT}" "tcp:${DEVICE_PORT}"

# 1. Discover scope-filtered tools (includes all 12 plugin.* tools when plugin_test_read is granted)
curl -sS -X POST "http://localhost:${LOCAL_PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'

# 2. Inspect plugin
curl -sS -X POST "http://localhost:${LOCAL_PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"plugin.inspect","arguments":{"requestId":"mcp-ins-001","pluginId":"demo_music_source"}}}'

# 3. Run smoke suite
curl -sS -X POST "http://localhost:${LOCAL_PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"plugin.test.suite","arguments":{"requestId":"mcp-smoke-001","pluginId":"demo_music_source","suite":"smoke","query":"Nocturne"}}}'

# 4. Export Markdown + JSON report
curl -sS -X POST "http://localhost:${LOCAL_PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"plugin.test.report","arguments":{"requestId":"mcp-rep-001","targetRequestId":"mcp-smoke-001","format":"both"}}}'
```

**Windows CMD**:
```cmd
adb -s <SERIAL> forward tcp:<LOCAL_PORT> tcp:<DEVICE_PORT>
curl -sS -X POST "http://localhost:<LOCAL_PORT>/mcp" -H "Authorization: Bearer <TOKEN>" -H "Content-Type: application/json" -d "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"plugin.list\",\"arguments\":{\"requestId\":\"mcp-list-001\"}}}"
```

---

## 5. Reading Reports & Next Steps

Every offline and on-device run emits the shared `PluginTestRunReport` schema with `layerSummaries`, `rootCauseCounts`, per-step `failedStage` / `rootCauseCategory` / `verifiableFixHints`, and `logWindowStartMs`..`logWindowEndMs` for exact `plugin.logs` correlation.

For the full JSON schemas, 51-hook coverage matrix, opaque `entityRef` chaining rules, playback restore semantics, `PluginLyricsParseInspector`, and contributor instructions for adding new hook tests, see [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md).
