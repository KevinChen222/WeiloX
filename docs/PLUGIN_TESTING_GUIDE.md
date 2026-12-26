# WeiloX 插件测试指南（日常使用与工作流）

> **插件测试文档导航（按用途查阅）**
> - **日常测试与工作流（本文）**：离线 JVM 契约测试 CLI（`:core:plugin-runtime:testPluginContract`）、12 个真机 `plugin.*` ADB/MCP 工具、内置用例 ID，以及可直接复制的 Bash/zsh、Windows CMD 与回环 MCP 工作流。
> - **深度参考与框架扩展**：[PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md) — 模块分层、安全保证、三层/五类能力/九大套件/根因分类体系、完整 63 钩子 + 2 LX（共 65 项）矩阵、多实例与自建服校验、`entityRef` 链式引用、播放上下文恢复、`PluginLyricsParseInspector`、JSON Schema，以及贡献者新增钩子 6 文件对齐清单。
> - **相关指南**：[WeiloX-Plugin-SDK](https://github.com/KevinChen222/WeiloX-Plugin-SDK) · [ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md) · [ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md) · [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](./PLUGIN_DEVELOPMENT_GUIDE.en.md) · [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md)。

---

## 1. 安全边界与权限 Scope 速览

- **兼容正式 Release APK 且默认关闭**：`WeiloDebugContentProvider`（`com.amplayer.navidrome.debug`）与 `WeiloPluginDevContentProvider`（`com.amplayer.navidrome.plugins`）均注册在 `app/src/main/AndroidManifest.xml` 中，直接支持 Debug 与已签名的正式 Release APK，仅限 Shell UID `2000`（`adb shell`）调用，且默认**严格关闭**，必须由人工在**设置 -> 系统 -> ADB 测试会话**中开启会话或配置预授权。只要存在活跃 ADB 会话或预授权，**安装/热更新与测试插件一律优先走 `content://com.amplayer.navidrome.plugins` 直推版本化 `.wlxplugin` 与 `plugin.*` 工具**，避免手工从下载目录导入或盲点 UI。
- **权限 Scope**：
  - `plugin_test_read` — 全部 12 个 `plugin.*` 工具的基础必需权限（支持按 `pluginId` 可选预授权，范围受 `allowedPluginTestIds` 约束）。
  - `plugin_test_playback` — 真实播放端到端验证必需（`runtime.playback.e2e` / `integration.ui.playback_sync`，自动恢复原播放上下文）；**严禁**预授权。
  - `playlist_write` + 按 `(serverId, accountRef)` 维度的写入授权 — 14 个账号/歌单/分享/播放记录写操作钩子必需；**严禁**预授权。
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

## 3. 完整接口参考：全部 12 个 `plugin.*` 工具

全部 `12` 个工具均通过 `@IntoSet AutomationToolContributor`（`PluginTestToolContributors` -> `PluginTestAutomationModule`）注册，在以下三个通道中形态完全一致：
- **ADB 发现**：`content read --uri content://com.amplayer.navidrome.debug/v1/tools`
- **ADB 调用**：`content call --uri content://com.amplayer.navidrome.debug --method invoke --arg <toolId> --extra requestId:s:<reqId> ...`
- **回环 MCP**：`POST http://localhost:<LOCAL_PORT>/mcp`（`tools/list` 与 `tools/call`）。

每次调用均要求会话处于活跃状态、提供合法 `requestId`（`^[A-Za-z0-9._-]{1,64}$`，不含 `.` 与 `..`），并至少拥有 `plugin_test_read` 权限。

| 工具 ID | 基础必需 Scope | 副作用等级 | 参数（`*` = 必填） | 返回 DTO |
| :--- | :--- | :--- | :--- | :--- |
| `plugin.list` | `plugin_test_read` | `read_only` | *(无)* — 预授权上限生效时（`preAuthCeilingActive: true`）自动按 `allowedPluginTestIds` 过滤。 | `PluginListToolResponse` |
| `plugin.inspect` | `plugin_test_read` | `read_only` | `pluginId`*（`string`，多实例插件传入实例 `scopeKey` `<packageId>@<instanceId>`）— 返回清单元数据、`supportsMultiInstance` / `supportsFullCatalogSync`、实际 `exportedHooks` / `lxEnhancerActions`、`networkPolicyAllowedHosts`、认证/限流/缓存状态及 `userVariablePresence`（零明文凭据）。 | `PluginInspectToolResponse` |
| `plugin.capabilities` | `plugin_test_read` | `read_only` | `pluginId`*（`string`）、`hasSeedData`（`bool`，可选，默认 `false`）— 基于真实导出生成的逐钩子 `PluginHookAvailability` 列表。 | `PluginCapabilitiesToolResponse` |
| `plugin.test.catalog` | `plugin_test_read` | `read_only` | `suite`（`smoke`\|`search`\|`playback`\|`lyrics`\|`library`\|`auth`\|`compatibility`\|`regression`\|`full`）、`layer`（`contract`\|`runtime`\|`integration`）、`pluginKind`（`PRIMARY`\|`LX_ENHANCER`）— 均为可选过滤条件。 | `PluginTestCatalogToolResponse` |
| `plugin.test.schema` | `plugin_test_read` | `read_only` | *(无)* — 返回 `schemaVersion`（`1`）、枚举清单及 Draft-07 JSON Schema（`declarativePlanSchemaJson`、`reportSchemaJson`）。 | `PluginTestSchemaToolResponse` |
| `plugin.test.run` | `plugin_test_read`（+ 步骤所需 Scope） | `local_state` | 传 `planJson`（`PluginDeclarativeTestPlan` JSON）**或** `pluginId` + `caseId`，可选 `paramsJson`（JSON 对象）、`entityRef`、`query`、`restorePlaybackContext`（`bool`，默认 `true`）。 | `PluginTestRunToolResponse` |
| `plugin.test.suite` | `plugin_test_read`（+ 步骤所需 Scope） | `local_state` | `pluginId`*（`string`）、`suite`（默认 `smoke`）、`layer`（可选）、`paramsJson`（可选 JSON 对象）、`entityRef`、`query`、`restorePlaybackContext`（`bool`，默认 `true`）、`stopOnFirstFailure`（`bool`，默认 `false`）、`maxHttpRequests`（`int`，`1..200`，默认 `40`）。 | `PluginTestRunToolResponse` |
| `plugin.test.status` | `plugin_test_read` | `read_only` | `runId` 或 `targetRequestId`（至少填一项）— 返回进行中或终态执行状态与步骤计数。 | `PluginTestStatusToolResponse` |
| `plugin.test.result` | `plugin_test_read` | `read_only` | `runId` 或 `targetRequestId`（至少填一项）— 返回完整脱敏后的 `PluginTestRunReport`。 | `PluginTestRunToolResponse` |
| `plugin.test.cancel` | `plugin_test_read` | `local_state` | `runId` 或 `targetRequestId`（至少填一项）、`reason`（`string`，可选，默认 `cancelled_by_caller`）— 取消活跃运行并立即失效其缓存的实体引用。 | `PluginTestCancelToolResponse` |
| `plugin.test.report` | `plugin_test_read` | `read_only` | `runId` 或 `targetRequestId`（至少填一项）、`format`（`json`\|`markdown`\|`both`，默认 `json`）。 | `PluginTestReportToolResponse` |
| `plugin.logs` | `plugin_test_read` | `read_only` | `pluginId`（可选）、`startMs`（`int` 毫秒时间戳，可选）、`endMs`（`int` 毫秒时间戳，可选）、`limit`（`int`，`1..1000`，默认 `200`）。 | `PluginLogsToolResponse` |

### 3.1 内置测试用例 ID 命名规范（63 项主钩子 + 2 项 LX = 65 项）

- **一级音源钩子用例**（63 个钩子 × 2 层 = 126 个用例）：`contract.hook.<hookName>` 与 `runtime.hook.<hookName>`（如 `contract.hook.search`、`runtime.hook.getMediaSource`、`runtime.hook.syncCatalogPage`、`runtime.hook.getCoverArt`、`runtime.hook.getAnimatedArtwork`、`contract.hook.qrAuth.createQr`）。
- **LX Music v2.0+ 增强器用例**（2 个动作 × 2 层 = 4 个用例）：`contract.lx.musicUrl`、`runtime.lx.musicUrl`、`contract.lx.lyric`、`runtime.lx.lyric`。
- **非钩子契约用例**：`contract.manifest`（含 `scrobblePolicy` 字段范围与 `scrobble` 钩子一致性静态校验）、`contract.capabilities`、`contract.compatibility`、`contract.lx.manifest`、`contract.lx.capabilities`、`contract.lx.compatibility`。
- **专项运行时用例**：
  - `runtime.playback.e2e` — 真实 `PlaybackController` 播放验证（`entityRef`* 必填；可选 `seekTargetMs`、`verifyPauseResume` 默认 `true`、`verifyLyricsSync` 默认 `false`；需 `plugin_test_read` + `plugin_test_playback`）。
  - `runtime.lyrics.parse` — 调用 `getLyric` 并通过 `PluginLyricsParseInspector` 对比宿主解析结果（`entityRef`* 必填；需 `plugin_test_read`）。
  - `runtime.regression.cache_isolation` — 以 `bypassCache=true` 调用 `search` 并断言 `cacheHit=false`（可选 `query` 默认 `"test"`、`type` 默认 `"music"`）。
- **集成测试用例**（可选 `capture`：`trace`\|`shots`\|`video`，默认 `trace`）：
  - `integration.ui.plugin_browse`（需 `plugin_test_read`、`ui_read_nav`、`diagnostics`）。
  - `integration.ui.search_consistency`（需 `plugin_test_read`、`ui_read_nav`、`diagnostics`）。
  - `integration.ui.playback_sync`（需 `plugin_test_read`、`plugin_test_playback`、`ui_read_nav`、`diagnostics`）。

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

# 6. 执行链式声明式 JSON 计划（search -> getMediaSource -> 真实播放 -> 歌词解析）
#    注意：runtime.playback.e2e 需要在设置界面手动开启 plugin_test_playback。
#    注意：Android 的 `content call --extra` 会按未转义的 `:` 分隔，因此需将 JSON 值
#    （`planJson` / `paramsJson`）中的 `:` 转义为 `\:`，并在远端 `adb shell` 命令中用单引号包裹。
PLAN_JSON='{"schemaVersion":1,"planId":"e2e_chain_01","pluginId":"weilox_sdk_modular_demo","restorePlaybackContext":true,"steps":[{"stepId":"s1","caseId":"runtime.hook.search","params":{"query":"Nocturne","type":"music"},"outputRefAlias":"song1"},{"stepId":"s2","caseId":"runtime.hook.getMediaSource","inputRefBindings":{"entityRef":"song1"}},{"stepId":"s3","caseId":"runtime.playback.e2e","inputRefBindings":{"entityRef":"song1"},"params":{"verifyPauseResume":"true","verifyLyricsSync":"true"}},{"stepId":"s4","caseId":"runtime.lyrics.parse","inputRefBindings":{"entityRef":"song1"}}]}'
PLAN_ESCAPED="${PLAN_JSON//:/\\:}"
adb -s "$SERIAL" shell "content call --uri content://com.amplayer.navidrome.debug --method invoke --arg plugin.test.run --extra requestId:s:ptf-chain-001 --extra 'planJson:s:${PLAN_ESCAPED}'"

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

# 9. 使用报告中的 logWindowStartMs / logWindowEndMs 关联拉取脱敏插件诊断日志
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method invoke --arg plugin.logs --extra requestId:s:ptf-logs-001 \
  --extra pluginId:s:"$PLUGIN_ID" \
  --extra startMs:s:<LOG_WINDOW_START_MS> \
  --extra endMs:s:<LOG_WINDOW_END_MS> \
  --extra limit:s:100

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

# 1. 发现按 Scope 过滤后的工具列表（授予 plugin_test_read 时包含全部 12 个 plugin.* 工具）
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
