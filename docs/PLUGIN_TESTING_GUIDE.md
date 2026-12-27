# WeiloX 插件测试指南（日常使用与工作流）

> **插件测试文档导航（按用途查阅）**
> - **日常测试与工作流（本文）**：离线 JVM 契约测试 CLI（`:core:plugin-runtime:testPluginContract`）、18 个真机插件/播放/Scrobble ADB/MCP 工具（13 项 `plugin.*` + 4 项 `scrobble.*`/`runtime.playback.scrobble_e2e` + 1 项 `playback.control`）、内置用例 ID，以及可直接复制的 Bash/zsh、Windows CMD 与回环 MCP 工作流。
> - **深度参考与框架扩展**：[PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md) — 模块分层、安全保证、三层/五类能力/九大套件/根因分类体系、完整 63 钩子 + 2 LX（共 65 项）矩阵、多实例与自建服校验、`entityRef` 链式引用、播放上下文恢复、`PluginLyricsParseInspector`、JSON Schema，以及贡献者新增钩子 6 文件对齐清单。
> - **相关指南**：[WeiloX-Plugin-SDK](https://github.com/KevinChen222/WeiloX-Plugin-SDK) · [ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md) · [ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md) · [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](./PLUGIN_DEVELOPMENT_GUIDE.en.md) · [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md)。

---

## 1. 安全边界与权限 Scope 速览

- **兼容正式 Release APK 且默认关闭**：`WeiloDebugContentProvider`（`com.amplayer.navidrome.debug`）与 `WeiloPluginDevContentProvider`（`com.amplayer.navidrome.plugins`）均注册在 `app/src/main/AndroidManifest.xml` 中，直接支持 Debug 与已签名的正式 Release APK，仅限 Shell UID `2000`（`adb shell`）调用，且默认**严格关闭**，必须由人工在**设置 -> 系统 -> ADB 测试会话**中开启会话或配置预授权。只要存在活跃 ADB 会话或预授权，**安装/热更新与测试插件一律优先走 `content://com.amplayer.navidrome.plugins` 直推版本化 `.wlxplugin` 与 `plugin.*` 工具**，避免手工从下载目录导入或盲点 UI。
- **权限 Scope**：
  - `plugin_test_read` — 全部 13 个 `plugin.*` 工具与 `scrobble.status` 的基础必需权限（支持按 `pluginId` 可选预授权，范围受 `allowedPluginTestIds` 约束）。
  - `plugin_test_playback` — 真实播放与 Scrobble 端到端验证必需（`runtime.playback.e2e`、`runtime.playback.scrobble_e2e`、`runtime.hook.scrobble`、`playback.control`、`scrobble.flush`、`scrobble.outbox.clear`、`integration.ui.playback_sync`，支持 `muteDuringTest` 与原播放上下文自动恢复）；**严禁**预授权。
  - `playlist_write` + 按 `(serverId, accountRef)` 维度的写入授权 — 13 个账号/歌单/分享写操作钩子必需（`scrobble` 已解耦至 `plugin_test_playback`，不再依赖歌单写授权）；**严禁**预授权。
- **零任意代码执行与零凭据泄漏**：仅执行宿主已注册的 `caseId`；所有日志与报告自动剥离密钥、Cookie、Token、明文 `userVariables`、`sourcePayloadJson` 与 DRM 密钥。测试按 `LOW` 优先级流量串行执行，遇到 `RATE_LIMITED` / `429`、`VERIFICATION_REQUIRED` 或 `AUTH_EXPIRED` 立即熔断。

完整安全架构、权限规则与分类体系详见 [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md)。

---

## 2. 离线 JVM 契约测试（`:core:plugin-runtime:testPluginContract`）

将插件推送至真机前，先运行 `:core:plugin-runtime` 下的隔离 JVM 契约测试任务。它在真实 QuickJS 沙箱中加载 `.js`、`.zip`/`.wlxplugin` 或未打包的插件目录，配合离线 HTTP 代理（`OfflineContractHttpProxy`，零外网请求），输出与真机 `:core:automation` **完全一致**的 `PluginTestRunReport` JSON Schema（`:core:source`）。

### Gradle 参数（`core/plugin-runtime/build.gradle.kts`）

| 参数 | 必填 | 说明 |
| :--- | :-: | :--- |
| `-PpluginFile=<path>` | 是 | `.js` 脚本、`.zip`/`.wlxplugin` 插件包或未打包插件目录路径（如 `docs/plugin-sdk/demo-plugin-pkg`）。 |
| `-Plang=<lang>` | 否 | 传入沙箱的语言标签（`--lang`，默认 `en`）。 |
| `-PhostVersion=<ver>` | 否 | 覆写宿主 SemVer 版本（`--host-version`，默认取自 `app/build.gradle.kts` 的 `versionName`）。 |
| `-PoutputReport=<file>` | 否 | 将格式化后的 `PluginTestRunReport` JSON 写入 `<file>`（`--output-report`）。 |
| `-Pjson=true` | 否 | 向 stdout 输出完整 `PluginTestRunReport` JSON，替代文本摘要（`--json`）。 |

`PluginContractTestCli` 退出码：`0` = 全部契约步骤通过，`1` = 契约校验失败，`2` = 缺少或参数非法。

**Bash / zsh**：
```bash
# 1. 沙箱脚本与清单校验（支持 demo-plugin-pkg 与独立多实例自建参考插件 plugins/navidrome）
./gradlew :core:plugin-runtime:verifyPluginScript \
  -PpluginFile=docs/plugin-sdk/demo-plugin-pkg
./gradlew :core:plugin-runtime:verifyPluginScript \
  -PpluginFile=plugins/navidrome

# 2. 离线契约测试并输出统一 PluginTestRunReport JSON
./gradlew :core:plugin-runtime:testPluginContract \
  -PpluginFile=docs/plugin-sdk/demo-plugin-pkg \
  -Plang=en \
  -PoutputReport=build/reports/demo-contract-report.json \
  -Pjson=true
./gradlew :core:plugin-runtime:testPluginContract \
  -PpluginFile=plugins/navidrome \
  -Plang=zh-CN \
  -PoutputReport=build/reports/navidrome-contract-report.json \
  -Pjson=true

# 3. 校验并将模块化目录打包为规范版本化 .wlxplugin 插件包（<id>-v<version>.wlxplugin）
./gradlew :core:plugin-runtime:packPluginZip \
  -PpluginDir=docs/plugin-sdk/demo-plugin-pkg \
  -PoutputZip=build/outputs/weilox-sdk-modular-demo-v1.2.0.wlxplugin
./gradlew :core:plugin-runtime:packPluginZip \
  -PpluginDir=plugins/navidrome \
  -PoutputZip=build/outputs/weilox-navidrome-v1.0.0.wlxplugin
```

**Windows CMD**：
```cmd
gradlew.bat :core:plugin-runtime:verifyPluginScript -PpluginFile=docs\plugin-sdk\demo-plugin-pkg
gradlew.bat :core:plugin-runtime:testPluginContract -PpluginFile=docs\plugin-sdk\demo-plugin-pkg -Plang=en -PoutputReport=build\reports\demo-contract-report.json -Pjson=true
gradlew.bat :core:plugin-runtime:packPluginZip -PpluginDir=docs\plugin-sdk\demo-plugin-pkg -PoutputZip=build\outputs\weilox-sdk-modular-demo-v1.2.0.wlxplugin
gradlew.bat :core:plugin-runtime:verifyPluginScript -PpluginFile=plugins\navidrome
gradlew.bat :core:plugin-runtime:testPluginContract -PpluginFile=plugins\navidrome -Plang=zh-CN -PoutputReport=build\reports\navidrome-contract-report.json -Pjson=true
gradlew.bat :core:plugin-runtime:packPluginZip -PpluginDir=plugins\navidrome -PoutputZip=build\outputs\weilox-navidrome-v1.0.0.wlxplugin
```

---

## 3. 完整接口参考：13 个 `plugin.*` + 5 个 Scrobble / 播放控制工具

全部 `18` 个插件/播放/Scrobble 测试工具（加上 6 项歌单工具、`source.activate` 与 `diagnostics.snapshot`，`ToolRegistry` 共 26 项内置工具）均通过 `@IntoSet AutomationToolContributor` 注册，在以下三个通道中形态完全一致：
- **ADB 发现**：`content read --uri content://com.amplayer.navidrome.debug/v1/tools`
- **ADB 调用**：`content call --uri content://com.amplayer.navidrome.debug --method invoke --arg <toolId> --extra requestId:s:<reqId> ...`（含冒号、JSON、空格或非 ASCII 参数时务必使用 `--extra argsJsonB64:s:<base64>`，详见 [ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md#2-自由文本与含冒号参数的强制-argsjsonb64-规范)）
- **回环 MCP**：`POST http://localhost:<LOCAL_PORT>/mcp`（`tools/list` 与 `tools/call`）。

每次调用均要求会话处于活跃状态、提供合法 `requestId`（`^[A-Za-z0-9._-]{1,64}$`，不含 `.` 与 `..`），并具备工具所需的 Scope。

| 工具 ID | 基础必需 Scope | 副作用等级 | 参数（`*` = 必填） | 返回 DTO |
| :--- | :--- | :--- | :--- | :--- |
| `plugin.list` | `plugin_test_read` | `read_only` | *(无)* — 预授权上限生效时（`preAuthCeilingActive: true`）自动按 `allowedPluginTestIds` 过滤。 | `PluginListToolResponse` |
| `plugin.inspect` | `plugin_test_read` | `read_only` | `pluginId`*（`string`，多实例插件传入实例 `scopeKey` `<packageId>@<instanceId>`）— 返回清单元数据、`supportsMultiInstance`/`supportsFullCatalogSync`/`supportsScrobble`、**`scrobblePolicy`**、**`autoUpdatePreAuthorized`**、实际 `exportedHooks`/`lxEnhancerActions`、`networkPolicyAllowedHosts`、认证/限流/缓存状态及 `userVariablePresence`（零明文凭据）。 | `PluginInspectToolResponse` |
| `plugin.capabilities` | `plugin_test_read` | `read_only` | `pluginId`*（`string`）、`hasSeedData`（`bool`，可选，默认 `false`）— 基于真实导出生成的逐钩子 `PluginHookAvailability` 列表。 | `PluginCapabilitiesToolResponse` |
| `plugin.test.catalog` | `plugin_test_read` | `read_only` | `suite`、`layer`（`contract`\|`runtime`\|`integration`）、`pluginKind`（`PRIMARY`\|`LX_ENHANCER`）— 均为可选过滤条件。 | `PluginTestCatalogToolResponse` |
| `plugin.test.schema` | `plugin_test_read` | `read_only` | *(无)* — 返回 `schemaVersion`（`1`）、枚举清单及 Draft-07 JSON Schema。 | `PluginTestSchemaToolResponse` |
| `plugin.test.run` | `plugin_test_read`（+ 步骤所需 Scope） | `local_state` | 传 `planJson` **或** `pluginId` + `caseId`；可选 `paramsJson`、扁平 `param.<key>`（如 `param.eventType`、`param.itemsJson`）、`entityRef`、`query`、`restorePlaybackContext`（默认 `true`）。步骤报告附带前 5 条脱敏 **`emittedEntityPreview`**（`{ref,type,entityId}`）。 | `PluginTestRunToolResponse` |
| `plugin.test.suite` | `plugin_test_read`（+ 步骤所需 Scope） | `local_state` | `pluginId`*、`suite`（默认 `smoke`）、`layer`、`paramsJson`/`param.<key>`、`entityRef`、`query`、`restorePlaybackContext`（默认 `true`）、`stopOnFirstFailure`（默认 `false`）、`maxHttpRequests`（`1..200`，默认 `40`）。 | `PluginTestRunToolResponse` |
| `plugin.test.status` | `plugin_test_read` | `read_only` | `runId` 或 `targetRequestId`（至少填一项）— 返回进行中或终态执行状态与步骤计数。 | `PluginTestStatusToolResponse` |
| `plugin.test.result` | `plugin_test_read` | `read_only` | `runId` 或 `targetRequestId`（至少填一项）— 返回完整脱敏后的 `PluginTestRunReport`。 | `PluginTestRunToolResponse` |
| `plugin.test.cancel` | `plugin_test_read` | `local_state` | `runId` 或 `targetRequestId`（至少填一项）、`reason`（可选，默认 `cancelled_by_caller`）。 | `PluginTestCancelToolResponse` |
| `plugin.test.report` | `plugin_test_read` | `read_only` | `runId` 或 `targetRequestId`（至少填一项）、`format`（`json`\|`markdown`\|`both`，默认 `json`）。 | `PluginTestReportToolResponse` |
| `plugin.test.entity_meta` | `plugin_test_read` | `read_only` | `entityRef`*（`string`）— 读取宿主缓存中某不透明引用的脱敏元数据（`ref`、`type`、`entityId`、`pluginId`、`serverId`、`title`、`subtitle`、`hasSourcePayload`、`runId`、`remainingTtlMs`；严禁泄漏 `sourcePayloadJson`/URL/Token）。 | `PluginTestEntityMetaToolResponse` |
| `plugin.logs` | `plugin_test_read` | `read_only` | `pluginId`、`startMs`、`endMs`、`limit`（`1..1000`，默认 `200`）、**`order`**（`desc`\|`asc`，默认 `desc` 最新优先）、**`tail`**（`true`\|`false`，默认 `true`）、**`minLevel`**（`DEBUG`\|`INFO`\|`WARN`\|`ERROR`）、**`categories`**（逗号分隔 `PluginLogCategory`）、**`event`**（子串过滤，含宿主 Scrobble 状态机事件）、**`filterRequestId`**（别名 `targetRequestId`/`logRequestId`）、**`sinceSeq`**（增量拉取游标）。返回含 `order`、`nextSeq`、`truncated`。 | `PluginLogsToolResponse` |
| `scrobble.status` | `plugin_test_read` | `read_only` | 可选 `serverId` / `pluginId` — 返回脱敏的待补传/隔离计数、`activeSession` 与按音源投递状态。 | `ScrobbleStatusToolResponse` |
| `scrobble.flush` | `plugin_test_playback` | `remote_write` | 可选 `serverId` / `pluginId`、`timeoutMs`（`500..60000`，默认 `15000`）— 立即触发宿主进程内 Scrobble 补传并返回 `deliveredDelta`。 | `ScrobbleFlushToolResponse` |
| `scrobble.outbox.clear` | `plugin_test_playback` | `local_state` | 可选 `serverId` / `pluginId`、`includePending`（默认 `true`）、`includeQuarantined`（默认 `true`）— 测试前后清理 outbox/隔离队列。 | `ScrobbleOutboxClearToolResponse` |
| `runtime.playback.scrobble_e2e` | `plugin_test_read` + `plugin_test_playback` | `remote_write` | `pluginId`/`serverId`、`entityRef` 或 `songId`、`listenMs`、`fastSeekBeforeEndMs`（默认 `2500`，`0` 禁用）、`finishMode`（`natural`\|`skip`\|`stop`\|`none`，默认 `natural`）、`flushAfterEnd`（默认 `true`）、`requireDelivery`（默认 `true`）、`restorePlaybackContext`（默认 `true`）、`muteDuringTest`（默认 `false`）、`timeoutMs`（默认 `30000`）。 | `ScrobbleE2eToolResponse` |
| `playback.control` | `plugin_test_playback` | `local_state` | `action`*（`play_track`\|`pause`\|`resume`\|`seek_ms`\|`next`\|`previous`\|`stop`）、`entityRef`/`songId` + `pluginId`/`serverId`（`play_track` 用）、`positionMs`（`seek_ms` 必填，别名 `seekMs`/`targetMs`）、`muteDuringTest`（默认 `false`）、`waitForStateMs`（`0..30000`）。 | `PlaybackControlToolResponse` |

### 3.1 内置测试用例 ID 与专项参数（63 项主钩子 + 2 项 LX = 65 项）

- **一级音源钩子用例**（63 个钩子 × 2 层 = 126 个用例）：`contract.hook.<hookName>` 与 `runtime.hook.<hookName>`。
  - **`runtime.hook.scrobble`（已解耦至 `plugin_test_playback`，不再依赖 `playlist_write`）**：支持 `entityRef` 或 `songId`/`title`/`artist` + 完整 20 字段 Schema（`submission`、`eventType`、`endReason`、`mediaType`、`playedAtEpochMs`、`startedAtEpochMs`、`endedAtEpochMs`、`playedDurationMs`、`durationMs`、`startPositionMs`、`endPositionMs`、`playbackSpeed`、`sourceType`、`sourceId`、`sourceTitle`、`isOfflinePlayback`、`itemsJson` 最多 50 条批量数组，以及单步 `param.<key>` 扁平传参）。
- **LX Music v2.0+ 增强器用例**（4 个用例）：`contract.lx.musicUrl`、`runtime.lx.musicUrl`、`contract.lx.lyric`、`runtime.lx.lyric`。
- **非钩子契约用例**：`contract.manifest`（含 `scrobblePolicy` 静态校验）、`contract.capabilities`、`contract.compatibility`、`contract.lx.{manifest,capabilities,compatibility}`。
- **专项运行时用例**：
  - `runtime.playback.e2e` — 真实 `PlaybackController` 播放验证（`entityRef`* 必填；可选 `seekTargetMs`、`verifyPauseResume` 默认 `true`、`verifyLyricsSync` 默认 `false`、`muteDuringTest` 默认 `false`；需 `plugin_test_read` + `plugin_test_playback`）。
  - `runtime.playback.scrobble_e2e` — 走完整宿主 `PlaybackController` -> `ScrobbleTracker` -> `OfflineSyncDelivery` 的加速 Scrobble E2E（支持快进至临近结尾自然播完/切歌、`muteDuringTest` 与上下文自动恢复；既可作为独立工具直接 `invoke`，也可纳入 `plugin.test.run`/`plugin.test.suite` 的 `playback`/`regression`/`full` 套件）。
  - `runtime.lyrics.parse` — 调用 `getLyric` 并通过 `PluginLyricsParseInspector` 对比宿主解析结果（`entityRef`* 必填；需 `plugin_test_read`）。
  - `runtime.regression.cache_isolation` — 以 `bypassCache=true` 调用 `search` 并断言 `cacheHit=false`（可选 `query` 默认 `"test"`、`type` 默认 `"music"`）。
- **集成测试用例**（可选 `capture`：`trace`\|`shots`\|`video`，默认 `trace`）：`integration.ui.plugin_browse`、`integration.ui.search_consistency`（需 `plugin_test_read`、`ui_read_nav`、`diagnostics`）与 `integration.ui.playback_sync`（额外需 `plugin_test_playback`）。
- **`muteDuringTest` 静音守卫**：在 `runtime.playback.e2e`、`runtime.playback.scrobble_e2e` 与 `playback.control` 中传入 `muteDuringTest=true` 时，宿主保存当前 `STREAM_MUSIC` 音量并静音，结束后在 `NonCancellable` `finally` 中 100% 恢复原音量。
- **宿主 Scrobble 状态机脱敏日志（`plugin.logs`）**：宿主自动将 `scrobble_threshold_reached`、`scrobble_draft_promoted`、`scrobble_enqueued`、`scrobble_delivered_ok`、`scrobble_returned_false`、`scrobble_backoff`、`scrobble_quarantined`、`scrobble_now_playing_ok`、`scrobble_now_playing_failed` 写入 `PluginDiagnosticLogger`（分类 `PLAYBACK`），可通过 `plugin.logs` 传入 `categories=PLAYBACK` 或 `event=scrobble_` 倒序直查。

### 3.2 常见工具错误码（`AutomationErrorCodes`）

| 错误码 | 含义 |
| :--- | :--- |
| `session_inactive` | 无活跃 ADB 自动化会话，或会话 TTL 已过期。 |
| `scope_denied` | 缺少 `plugin_test_read` / 步骤所需 Scope、缺少按账号歌单写授权，或 `pluginId` 超出预授权上限 `allowedPluginTestIds`。 |
| `self_elevation_forbidden` | 操作、目标或参数企图读取或修改会话/预授权/提权/MCP 控制项。 |
| `bad_request` | `planJson`/`paramsJson` 非法、未知 suite/layer/caseId、包含禁止的执行类或敏感参数键，或存在前向/未知 `outputRefAlias`。 |
| `not_found` | 未找到目标 `pluginId`、`runId`、`targetRequestId` 或对应套件用例。 |
| `invalid_request_id` | `requestId` 未通过 `^[A-Za-z0-9._-]{1,64}$` 校验。 |
| `caller_denied` | 调用方 UID 不是 Shell UID `2000`。 |

---

## 4. 可直接复制的端到端开发者与 PC Agent 工作流

务必显式传入 `-s <SERIAL>`（先执行 `adb devices -l` 查看）。MCP 端口转发一律使用 `localhost`（严禁使用裸回环 IP 字面量或 `0.0.0.0`）。

### 4.1 Bash / zsh 完整闭环（开发 -> 离线契约 -> 热重载 -> 测试 -> 诊断 -> 回归）

```bash
SERIAL="<DEVICE_SERIAL_OR_IP_PORT>"
PLUGIN_DIR="docs/plugin-sdk/demo-plugin-pkg"
PLUGIN_ZIP="build/outputs/weilox-sdk-modular-demo-v1.2.0.wlxplugin"
PLUGIN_ID="weilox_sdk_modular_demo"

# 1. 离线 JVM 沙箱校验、契约测试与 ZIP 打包
./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile="$PLUGIN_DIR"
./gradlew :core:plugin-runtime:testPluginContract \
  -PpluginFile="$PLUGIN_DIR" \
  -PoutputReport="build/reports/contract.json" \
  -Pjson=true
./gradlew :core:plugin-runtime:packPluginZip \
  -PpluginDir="$PLUGIN_DIR" \
  -PoutputZip="$PLUGIN_ZIP"

# 2. 检查 ADB 会话与预授权状态（若已启用预授权则启动只读测试会话）
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method session_status

adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start_session \
  --extra durationMin:s:30 \
  --extra scopes:s:plugin_install,plugin_test_read

# 3. 二进制热重载安装（需要活跃会话 + plugin_install 权限）
cat "$PLUGIN_ZIP" | adb -s "$SERIAL" exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/install/req-install-001"
adb -s "$SERIAL" shell content read \
  --uri content://com.amplayer.navidrome.plugins/v1/install/req-install-001/result

# 4. 发现已装插件、检查清单与实际导出、能力分级、用例目录与 Schema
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

# 5. 执行单个已注册用例（search -> 查看返回的 emittedEntityRefs，如 ref_1）
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.run --extra requestId:s:ptf-search-001 \
  --extra pluginId:s:"$PLUGIN_ID" \
  --extra caseId:s:runtime.hook.search \
  --extra query:s:"Nocturne"

# 6. 执行链式声明式 JSON 计划（推荐使用 argsJsonB64 传入含冒号/JSON 的参数）
PLAN_B64=$(printf '{"requestId":"ptf-chain-001","planJson":"{\\"schemaVersion\\":1,\\"planId\\":\\"e2e_chain_01\\",\\"pluginId\\":\\"%s\\",\\"restorePlaybackContext\\":true,\\"steps\\":[{\\"stepId\\":\\"s1\\",\\"caseId\\":\\"runtime.hook.search\\",\\"params\\":{\\"query\\":\\"Nocturne\\",\\"type\\":\\"music\\"},\\"outputRefAlias\\":\\"song1\\"},{\\"stepId\\":\\"s2\\",\\"caseId\\":\\"runtime.hook.getMediaSource\\",\\"inputRefBindings\\":{\\"entityRef\\":\\"song1\\"}},{\\"stepId\\":\\"s3\\",\\"caseId\\":\\"runtime.playback.e2e\\",\\"inputRefBindings\\":{\\"entityRef\\":\\"song1\\"},\\"params\\":{\\"verifyPauseResume\\":\\"true\\",\\"muteDuringTest\\":\\"true\\"}},{\\"stepId\\":\\"s4\\",\\"caseId\\":\\"runtime.lyrics.parse\\",\\"inputRefBindings\\":{\\"entityRef\\":\\"song1\\"}}]}"}' "$PLUGIN_ID" | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.run --extra argsJsonB64:s:"$PLAN_B64"

# 6b. 加速 Scrobble E2E、独立播放控制与 Scrobble 队列检查（需 plugin_test_playback）
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg runtime.playback.scrobble_e2e --extra requestId:s:ptf-scr-001 \
  --extra pluginId:s:"$PLUGIN_ID" --extra entityRef:s:ref_1 \
  --extra fastSeekBeforeEndMs:s:2500 --extra finishMode:s:natural --extra muteDuringTest:s:true

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg scrobble.status --extra requestId:s:ptf-scr-stat-001 \
  --extra pluginId:s:"$PLUGIN_ID"

adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.entity_meta --extra requestId:s:ptf-meta-001 \
  --extra entityRef:s:ref_1

# 7. 运行内置套件（smoke、lyrics、regression）
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.suite --extra requestId:s:ptf-smoke-001 \
  --extra pluginId:s:"$PLUGIN_ID" \
  --extra suite:s:smoke \
  --extra maxHttpRequests:s:40

# 8. 查询执行状态、完整结果、导出 JSON+Markdown 报告，或取消活跃运行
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

# 9. 默认倒序拉取最新脱敏插件诊断日志（支持 categories/event/minLevel/sinceSeq 过滤）
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.logs --extra requestId:s:ptf-logs-001 \
  --extra pluginId:s:"$PLUGIN_ID" --extra categories:s:PLAYBACK \
  --extra event:s:scrobble_ --extra limit:s:50

# 10. 修复根因后：重新打包、热重载安装（第 3 步），再重跑 regression 回归套件
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.test.suite --extra requestId:s:ptf-reg-002 \
  --extra pluginId:s:"$PLUGIN_ID" \
  --extra suite:s:regression \
  --extra query:s:"Nocturne"
```

### 4.2 Windows CMD 可复制命令

```cmd
set SERIAL=<DEVICE_SERIAL_OR_IP_PORT>
set PLUGIN_ID=weilox_sdk_modular_demo

REM 1. 离线校验、契约测试与打包
gradlew.bat :core:plugin-runtime:verifyPluginScript -PpluginFile=docs\plugin-sdk\demo-plugin-pkg
gradlew.bat :core:plugin-runtime:testPluginContract -PpluginFile=docs\plugin-sdk\demo-plugin-pkg -PoutputReport=build\reports\contract.json
gradlew.bat :core:plugin-runtime:packPluginZip -PpluginDir=docs\plugin-sdk\demo-plugin-pkg -PoutputZip=build\outputs\weilox-sdk-modular-demo-v1.2.0.wlxplugin

REM 2. 检查会话状态并启动预授权会话
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method session_status
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method start_session --extra durationMin:s:30 --extra scopes:s:plugin_install,plugin_test_read

REM 3. 二进制热重载安装并读取安装结果
type build\outputs\weilox-sdk-modular-demo-v1.2.0.wlxplugin | adb -s %SERIAL% exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/install/req-install-001"
adb -s %SERIAL% shell content read --uri content://com.amplayer.navidrome.plugins/v1/install/req-install-001/result

REM 4. 检查插件清单并分级能力
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.list --extra requestId:s:ptf-list-001
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.inspect --extra requestId:s:ptf-inspect-001 --extra pluginId:s:%PLUGIN_ID%
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.capabilities --extra requestId:s:ptf-caps-001 --extra pluginId:s:%PLUGIN_ID% --extra hasSeedData:s:true

REM 5. 运行 smoke 套件、导出 Markdown+JSON 报告并拉取脱敏日志
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.test.suite --extra requestId:s:ptf-smoke-001 --extra pluginId:s:%PLUGIN_ID% --extra suite:s:smoke --extra query:s:Nocturne
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.test.report --extra requestId:s:ptf-rep-001 --extra targetRequestId:s:ptf-smoke-001 --extra format:s:both
adb -s %SERIAL% shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.logs --extra requestId:s:ptf-logs-001 --extra pluginId:s:%PLUGIN_ID% --extra limit:s:100
```

### 4.3 回环 MCP 调用（`http://localhost:<LOCAL_PORT>/mcp`）

在**设置 -> 系统 -> ADB 测试会话**中手动开启 **MCP 回环桥接**（`mcp_loopback`）并勾选 `plugin_test_read`（以及可选的 `plugin_test_playback`）后，转发设备临时端口即可通过 MCP Streamable HTTP 调用完全相同的 `plugin.*` 工具：

**Bash / zsh**：
```bash
SERIAL="<DEVICE_SERIAL_OR_IP_PORT>"
LOCAL_PORT="<LOCAL_PORT>"
DEVICE_PORT="<BOUND_DEVICE_PORT>"
TOKEN="<COPIED_IN_MEMORY_BEARER_TOKEN>"

adb -s "$SERIAL" forward "tcp:${LOCAL_PORT}" "tcp:${DEVICE_PORT}"

# 1. 发现按 Scope 过滤后的工具列表（含全部 13 个 plugin.* + 5 个 scrobble/playback 工具）
curl -sS -X POST "http://localhost:${LOCAL_PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'

# 2. 检查插件清单与导出状态
curl -sS -X POST "http://localhost:${LOCAL_PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"plugin.inspect","arguments":{"requestId":"mcp-ins-001","pluginId":"weilox_sdk_modular_demo"}}}'

# 3. 运行 smoke 套件
curl -sS -X POST "http://localhost:${LOCAL_PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"plugin.test.suite","arguments":{"requestId":"mcp-smoke-001","pluginId":"weilox_sdk_modular_demo","suite":"smoke","query":"Nocturne"}}}'

# 4. 导出 Markdown + JSON 报告
curl -sS -X POST "http://localhost:${LOCAL_PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"plugin.test.report","arguments":{"requestId":"mcp-rep-001","targetRequestId":"mcp-smoke-001","format":"both"}}}'
```

**Windows CMD**：
```cmd
adb -s <SERIAL> forward tcp:<LOCAL_PORT> tcp:<DEVICE_PORT>
curl -sS -X POST "http://localhost:<LOCAL_PORT>/mcp" -H "Authorization: Bearer <TOKEN>" -H "Content-Type: application/json" -d "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"plugin.list\",\"arguments\":{\"requestId\":\"mcp-list-001\"}}}"
```

---

## 5. 解读报告与进阶参考

离线与真机测试均输出统一的 `PluginTestRunReport` Schema，包含 `layerSummaries`、`rootCauseCounts`、逐步骤的 `failedStage` / `rootCauseCategory` / `verifiableFixHints`，以及用于精确关联 `plugin.logs` 的 `logWindowStartMs`..`logWindowEndMs`。

如需查阅完整 JSON Schema、63 主钩子 + 2 LX（共 65 项）覆盖矩阵、多实例与自建全库同步插件集成校验、不透明 `entityRef` 链式规则、播放上下文恢复语义、`PluginLyricsParseInspector` 及新增钩子测试的 6 文件同步贡献者指南，请见 [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md)。
