# WeiloX 插件测试框架参考（矩阵、Schema 与扩展）

> **插件测试文档导航（按用途查阅）**
> - **深度参考与框架扩展（本文）**：架构与安全保证、三层/五类能力/九大套件/根因分类体系、完整 64 钩子 + 2 LX 增强器（共 66 项）矩阵、多实例与自建服集成检查、不透明 `entityRef` 链式引用、播放上下文恢复、`PluginLyricsParseInspector`、JSON Schema，以及贡献者新增钩子 6 文件对齐清单。
> - **日常测试与工作流**：[PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md)
> - **相关指南**：[ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md) · [ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md) · [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](./PLUGIN_DEVELOPMENT_GUIDE.en.md) · [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md)。

---

## 1. 架构与安全保证

### 1.1 模块分层

插件测试框架严格遵循 WeiloX 的单向模块依赖图：

| 模块 | 在插件测试中的职责 |
| :--- | :--- |
| `:core:source` | 纯 JVM 共享契约（`PluginTestCoreContracts.kt`、`PluginTestReportContracts.kt`）、规范 64 项一级钩子 + 2 项 LX 增强器动作目录（`PluginTestHookCatalog`）与隐私脱敏器（`PluginTestSanitizer`）。 |
| `:core:plugin-runtime` | 离线 JVM QuickJS 契约测试 CLI（`PluginContractTestCli` / `PluginContractTestRunner`，Gradle 任务 `:core:plugin-runtime:testPluginContract`）与 `PluginRuntimeTestBridge`。 |
| `:core:lyrics` | 真实宿主歌词解析检查器（`PluginLyricsParseInspector`），对比原始 `PluginRawLyrics` 与解析后的 `LyricsTrack` 并检测时间戳异常。 |
| `:core:automation` | 0-Compose 引擎，承载 `PluginTestCaseRegistry`（`@IntoSet PluginTestCaseContributor`）、`PluginTestPlanValidator`、`PluginTestEntityRefCache`、串行 `PluginTestRunner`、`PluginTestToolDispatcher`、`ScrobbleAutomationToolDispatcher`、`PlaybackControlToolDispatcher`，以及 18 个多重绑定的插件/播放/Scrobble `AutomationToolContributor` 工具（13 项 `plugin.*` + 4 项 `scrobble.*`/`runtime.playback.scrobble_e2e` + 1 项 `playback.control`；`ToolRegistry` 共 26 项内置工具）。 |
| `:app` | 窄宿主 SPI 实现（`AppPluginTestRuntimeSpi`、`AppPluginPlaybackTestSpi`、`AppPluginScrobbleTestSpi`、`AppPlaybackControlSpi`、`AppPluginIntegrationTestSpi`）、设置页 UI 控件（`AdbPluginTestScopeSection`），以及兼容正式包的 `WeiloDebugContentProvider` / `WeiloPluginDevContentProvider`。 |

### 1.2 硬安全与生产防护保证

- **兼容正式 Release APK 且默认关闭**：`WeiloDebugContentProvider`（`${applicationId}.debug` -> `com.amplayer.navidrome.debug`）与 `WeiloPluginDevContentProvider`（`${applicationId}.plugins` -> `com.amplayer.navidrome.plugins`）均注册在 `app/src/main/AndroidManifest.xml` 中，使插件测试无需特制测试包即可在已签名 Release APK 上工作；同时默认**严格关闭**，必须由人工在**设置 -> 系统 -> ADB 测试会话**中显式开启会话或配置预授权。
- **仅限 Shell UID `2000`**：`AdbCallerGuard` **仅放行 `adb shell`（UID `2000`）**（仅在本地仪器化测试显式允许时放行宿主自身 UID）。`root`（UID `0`）、隔离进程（`:source_sandbox`，UID `99000..99999`）及所有第三方应用一律以 `caller_denied` 拒绝。
- **零任意代码、文件或网络执行**：`PluginTestPlanValidator` 仅放行宿主已注册的 `caseId`，并拦截所有禁用参数键（`__eval`、`eval`、`script`、`code`、`js`、`javascript`、`function`、`fn`、`filepath`、`file_path`、`localpath`、`local_path`、`rawurl`、`raw_url`、`arbitraryurl`、`arbitrary_url`、`shell`、`command`、`cmd`）。不提供任意 JS eval、本地文件系统访问或无限制 HTTP 代理。
- **零凭据与不透明载荷外泄**：`PluginTestSanitizer` 与 `PluginDiagnosticRedactor` 会从全部工具参数、诊断日志与测试报告中剥离 Cookie、Token、`Authorization`、密码、密钥、明文 `userVariables`、`sourcePayloadJson`、`rawPayload`、DRM 密钥/许可证载荷、`poToken`、`ustreamer` 与 `protectedMediaBytes`。`plugin.inspect` 仅暴露布尔存在性映射（`userVariablePresence`），并新增脱敏字段 **`scrobblePolicy`** 与 **`autoUpdatePreAuthorized`**。
- **限流与流量隔离**：
  - `PluginTestRunner` 串行执行所有运行（`serialMutex`），绝不对上游服务器并发洪泛。
  - 自动化测试流量使用 `PluginTrafficPriority.LOW`（`PriorityPermitGate.MAX_LOW_CONCURRENT_PERMITS = 1`），让位于前台用户请求（`HIGH` / `NORMAL`）。
  - 单次运行 HTTP 请求预算默认 `40`（上限 `200`；单步上限 `8`）。
  - 上游返回 `429` / `RATE_LIMITED` 时，在 `PluginRateLimitStateStore` 中记录服务端下发的**完整** `Retry-After` 冷却窗口。
  - 遇到任何 `RATE_LIMITED` / HTTP `429`、`VERIFICATION_REQUIRED` 或 `AUTH_EXPIRED` 信号即立即**熔断**本次运行（`circuitBroken = true`），将剩余步骤标为 `blocked`，不再发起后续上游请求。

### 1.3 独立 Scope、按 `pluginId` 预授权与 `SelfElevationGuard`

| Scope 枚举 | 协议线名 | 用途与预授权策略 |
| :--- | :--- | :--- |
| `PLUGIN_TEST_READ` | `plugin_test_read` | 全部 `13` 个 `plugin.*` 工具（含 `plugin.test.entity_meta`）与 `scrobble.status` 的基础必需权限。支持按 **`pluginId` 可选预授权**，允许列表 `allowedPluginTestIds` 原子写入私有 `context.noBackupFilesDir/adb_automation_preauth.json`（排除出 Android Auto Backup 与 WeiloX Backup v6）。 |
| `PLUGIN_TEST_PLAYBACK` | `plugin_test_playback` | 真实播放与 Scrobble 验证（`runtime.playback.e2e`、`runtime.playback.scrobble_e2e`、`runtime.hook.scrobble`、`playback.control`、`scrobble.flush`、`scrobble.outbox.clear`、`integration.ui.playback_sync`）必需。**预授权硬禁止**（`PREAUTH_FORBIDDEN_SCOPES`）：由 `AdbPreAuthConfig.sanitized()` 剥离，且 `start_session` 会以 `self_elevation_forbidden` 拒绝。 |
| `PLAYLIST_WRITE` | `playlist_write` | 13 个账号/歌单/分享写操作钩子必需（`scrobble` 已解耦至 `plugin_test_playback`），须同时具备 `plugin_test_read` **以及**内存态按 `(serverId, accountRef)` 维度的歌单写入授权。**预授权硬禁止**（`PREAUTH_FORBIDDEN_SCOPES`）。 |

- **预授权上限强制约束**：当 ADB 会话通过预授权自动启动并携带 `plugin_test_read` 时，`AdbPreAuthSessionController.activePreAuthPluginTestCeiling()` 将全部 `plugin.*` 操作严格限制在 `allowedPluginTestIds` 范围内（其他 `pluginId` 一律返回 `scope_denied`）。在设置界面手动开启的 `plugin_test_read` 会话不受预授权插件白名单上限限制。
- **防自我提权保护**：任何自动化调用或计划参数若企图触碰 `allowed_plugin_test`、`plugin_test_preauth`、`plugin_test_allowlist`、`grant_plugin_test`、`enable_plugin_test`、`set_plugin_test` 或任意会话/预授权/MCP 控制项，`SelfElevationGuard` 一律返回 `self_elevation_forbidden`（`403`）。在设置界面撤销自动启动授权会立即终止当前活跃会话并清空 `allowedPluginTestIds`。

---

## 2. 三层架构、五类能力分级、九大套件与根因分类体系

### 2.1 严格三层隔离（`PluginTestLayer`）

加载/清单校验、沙箱执行与完整 UI/诊断一致性绝不混为一谈：

| 层级（`wireName`） | 测试内容 | 网络 / 播放 / UI 影响 |
| :--- | :--- | :--- |
| `contract` | 包完整性、清单元数据、`minHostVersion` SemVer 兼容性、`networkPolicy` 与实际导出钩子签名。 | 零业务写操作；可通过 `:core:plugin-runtime:testPluginContract` 离线运行。 |
| `runtime` | 真实 QuickJS 沙箱执行导出钩子、解耦的真实播放生命周期（`runtime.playback.e2e`）、宿主歌词解析对比（`runtime.lyrics.parse`）及 `bypassCache=true` 隔离（`runtime.regression.cache_isolation`）。 | 受配额约束的 `LOW` 优先级 HTTP 请求（及可选带上下文恢复的真实播放）。 |
| `integration` | 通过 `integration.ui.plugin_browse`、`integration.ui.search_consistency` 与 `integration.ui.playback_sync` 验证端到端宿主 UI 一致性与可选诊断包关联（`trace` / `shots` / `video`）。 | 需要 `ui_read_nav` + `diagnostics`（播放同步额外需要 `plugin_test_playback`）。 |

未指定 `layer` 过滤运行内置套件时，`PluginTestCaseRegistry.casesForSuite` 始终按 `contract` -> `runtime` -> `integration` 顺序排列，确保故障清晰分层隔离。

### 2.2 五类能力分级（`PluginHookAvailability`）

`plugin.capabilities` 严格依据**真实探测到的钩子导出**（绝不从粗粒度能力开关推断）、已授予 Scope、登录态与 `hasSeedData` 对每个钩子分级：

| 分级（`wireName`） | 含义 |
| :--- | :--- |
| `auto_supported` | 钩子已导出，所需 Scope 与认证状态均满足，当前可直接自动执行。 |
| `requires_seed_data` | 钩子已导出且已授权，但需要不透明 `entityRef` 或显式种子参数（`hasSeedData = false`）。 |
| `requires_extra_scope` | 钩子已导出，但当前活跃会话缺少必需 Scope（如 `playlist_write`）。 |
| `requires_human_interaction` | 钩子本质上需要人工直接交互（`logout`、`qrAuth.createQr`、`qrAuth.pollQr`），或要求已登录插件账号而当前 `authLoggedIn = false`。 |
| `unsupported_with_reason` | 插件未导出该钩子（或 LX 增强器动作）；`reason` 指明缺失的导出项。 |

### 2.3 九大内置测试套件（`PluginTestSuiteId`）

| 套件（`wireName`） | 用途 |
| :--- | :--- |
| `smoke` | 默认套件。快速校验清单、能力探测及非破坏性一级只读冒烟检查。 |
| `search` | 搜索、联想建议、发现榜单/标签与目录详情钩子。 |
| `playback` | 播放流解析（`getMediaSource` / `lx.musicUrl`）、音质列表、DRM 许可证契约与真实播放端到端验证（`runtime.playback.e2e`）。 |
| `lyrics` | 歌词钩子契约（`getLyric` / `lx.lyric`）、宿主歌词解析对比（`runtime.lyrics.parse`）与播放歌词同步集成检查。 |
| `library` | 账号资料库读取、播客、自定义资料库/主页栏目，以及已授权的歌单/账号写操作。 |
| `auth` | 登录状态（`getAuthStatus`）、账号资料库鉴权检查，以及人工交互边界检查（`logout`、`qrAuth.*`）。 |
| `compatibility` | 清单 Schema、`minHostVersion` SemVer 范围、网络策略、`getShareLink`/`getShareUrl` 别名、DRM 与声明式扩展兼容性。 |
| `regression` | 链式不透明实体流、`bypassCache=true` 脏缓存隔离（`runtime.regression.cache_isolation`）、播放/歌词回归与限流安全。 |
| `full` | 覆盖当前插件类型全部可用层级与钩子的完整套件。 |

### 2.4 失败根因分类体系（`PluginTestRootCauseCategory`）

`PluginTestHookCatalog.classifyRootCause` 将执行信号确定性映射到 11 类已验证根因；证据不足时一律回退至 `unverified_root_cause`：

| 根因（`wireName`） | 触发信号 |
| :--- | :--- |
| `manifest_error` | 清单或包校验失败（`failedStage` 含 `manifest` / `package`），或 SemVer 不兼容。 |
| `js_syntax_or_runtime_error` | `SCRIPT_ERROR` 或 `failedStage` 含 `js_` / `sandbox`。 |
| `hook_implementation_error` | `UNAVAILABLE`、`UNSUPPORTED` 或 `failedStage` 含 `hook`。 |
| `upstream_platform_error` | `NETWORK`、`TIMEOUT`、`GEO_RESTRICTED`、`SUBSCRIPTION_REQUIRED`、HTTP `403` 或 HTTP `>= 500`。 |
| `auth_expired_or_missing` | `AUTH_EXPIRED`、`AUTH_REQUIRED`、`VERIFICATION_REQUIRED`、HTTP `401` 或未登录调用账号钩子。 |
| `rate_limited` | `RATE_LIMITED` 或 HTTP `429`（触发运行立即熔断）。 |
| `contract_mismatch` | `PluginTestContractCheck` 失败、声明式断言失败、未知/跨作用域 `entityRef` 或未识别的钩子导出。 |
| `host_parse_failure` | `INVALID_RESPONSE`、宿主歌词解析失败（`PluginLyricsParseInspector`）或 `failedStage` 含 `parse`。 |
| `stale_cache_interference` | `bypassCache=true` 仍返回 `cacheHit=true`，或 `entityRef` 在宿主缓存中已过期。 |
| `playback_engine_error` | `PlaybackController` / Media3 错误、`playingObserved=false` 或 `failedStage` 含 `playback_engine` / `media3`。 |
| `ui_or_data_inconsistency` | 集成检查发现 UI 状态与插件数据不一致（`uiConsistent=false`）。 |
| `unverified_root_cause` | 无确定性信号匹配时的兜底值，绝不臆造具体根因。 |

**运行与步骤状态**：
- `PluginTestRunStatus`：`running`、`succeeded`、`failed`、`cancelled`、`partial`。
- `PluginTestStepStatus`：`passed`、`failed`、`skipped`、`blocked`、`cancelled`。

---

## 3. 完整钩子覆盖矩阵（64 项一级钩子 + 2 项 LX 增强器动作 = 共 66 项）

唯一数据源为 `PluginTestHookCatalog`（`core/source/src/main/kotlin/com/amplayer/navidrome/core/source/plugin/testing/PluginTestHookCatalog.kt`），由 `PluginTestingFrameworkCoverageGuardTest` 持续与 `docs/plugin-sdk/weilox-plugin.d.ts`、`PluginHookRegistry.kt`、`AppPluginTestRuntimeSpi` 及 `docs/plugin-sdk/demo-plugin-pkg` 交叉守护对齐。多实例插件（`supportsMultiInstance: true`，如 [`plugins/navidrome/`](../plugins/navidrome/plugin.json)）的每个实例按 `scopeKey`（`<packageId>@<instanceId>`）在 `plugin.inspect`、`plugin.capabilities` 与 `PluginTestEntityRefCache` 中独立隔离校验，并覆盖自建服全库同步（`syncCatalogPage` / `getMusicFolders` / `getGenres`）、`getCoverArt`、`scrobble`、`savePlayQueue` 与 `listShares`/`deleteShare` 等完整自建能力链路。

### 3.1 64 项一级插件钩子（62 顶层 + 2 项 `qrAuth` 嵌套）

| # | 钩子名（别名） | 领域 | 种子 | 登录 | 人工 | 写操作 | 必需 Scope | 默认套件 |
| :-: | :--- | :--- | :-: | :-: | :-: | :-: | :--- | :--- |
| 1 | `search` | `search` | 否 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `search`, `regression`, `full` |
| 2 | `getSearchSuggestions` | `search` | 否 | 否 | 否 | 否 | `plugin_test_read` | `search`, `full` |
| 3 | `getRecommendSheetTags` | `discovery` | 否 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `search`, `full` |
| 4 | `getRecommendSheetsByTag` | `discovery` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `full` |
| 5 | `getTopLists` | `discovery` | 否 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `search`, `full` |
| 6 | `getTopListDetail` | `discovery` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `full` |
| 7 | `getAlbumInfo` | `catalog` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `regression`, `full` |
| 8 | `getMusicSheetInfo` | `catalog` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `library`, `full` |
| 9 | `getArtistWorks` | `catalog` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `regression`, `full` |
| 10 | `getArtistInfo` | `catalog` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `full` |
| 11 | `getArtistSections` | `catalog` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `compatibility`, `full` |
| 12 | `getArtistSectionItems` | `catalog` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `full` |
| 13 | `importMusicSheet` | `import` | 是 | 否 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 14 | `importMusicItem` | `import` | 是 | 否 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 15 | `getShareLink` (`getShareUrl`) | `share` | 是 | 否 | 否 | 否 | `plugin_test_read` | `compatibility`, `full` |
| 16 | `getMediaSource` | `playback` | 是 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `playback`, `regression`, `full` |
| 17 | `acquireDrmLicense` | `playback` | 是 | 否 | 否 | 否 | `plugin_test_read` | `playback`, `compatibility`, `full` |
| 18 | `getLyric` | `lyrics` | 是 | 否 | 否 | 否 | `plugin_test_read` | `lyrics`, `regression`, `full` |
| 19 | `getAvailableQualities` | `playback` | 是 | 否 | 否 | 否 | `plugin_test_read` | `playback`, `full` |
| 20 | `getAuthStatus` | `auth` | 否 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `auth`, `full` |
| 21 | `logout` | `auth` | 否 | 是 | 是 | 是 | `plugin_test_read` | `auth`, `full` |
| 22 | `qrAuth.createQr` | `auth` | 否 | 否 | 是 | 否 | `plugin_test_read` | `auth`, `full` |
| 23 | `qrAuth.pollQr` | `auth` | 是 | 否 | 是 | 否 | `plugin_test_read` | `auth`, `full` |
| 24 | `getUserPlaylists` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `auth`, `full` |
| 25 | `getUserLikedSongs` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 26 | `getUserLikedSongIds` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 27 | `getUserSavedAlbums` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 28 | `getUserFollowedArtists` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 29 | `getUserRecentSongs` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 30 | `getDailyRecommendSongs` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 31 | `getDailyRecommendPlaylists` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 32 | `getPersonalFm` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 33 | `getPlayQueue` | `library` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 34 | `setSongLiked` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 35 | `setSongRating` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 36 | `savePlayQueue` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 37 | `checkCollectionSaved` | `library` | 是 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 38 | `setCollectionSaved` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 39 | `createPlaylist` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 40 | `deletePlaylist` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 41 | `addSongsToPlaylist` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 42 | `removeSongsFromPlaylist` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 43 | `renamePlaylist` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 44 | `reorderPlaylistTracks` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 45 | `getPodcastInfo` | `podcast` | 是 | 否 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 46 | `getPodcastEpisodes` | `podcast` | 是 | 否 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 47 | `getUserSubscribedPodcasts` | `podcast` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 48 | `getRecommendPodcasts` | `podcast` | 否 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `library`, `full` |
| 49 | `getLibrarySections` | `extension` | 否 | 否 | 否 | 否 | `plugin_test_read` | `library`, `compatibility`, `full` |
| 50 | `getLibrarySectionItems` | `extension` | 是 | 否 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 51 | `getHomeSections` | `extension` | 否 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `library`, `compatibility`, `full` |
| 52 | `getCoverArt` | `playback` | 是 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `playback`, `full` |
| 53 | `scrobble` | `playback` | 是 | 是 | 否 | 是 | `plugin_test_playback` | `playback`, `library`, `full`（已解耦歌单写授权；支持 `param.<key>` 扁平传参、20 字段 Schema：`songId`/`title`/`artist`/`submission`/`eventType`/`endReason`/`mediaType`/`playedAtEpochMs`/`startedAtEpochMs`/`endedAtEpochMs`/`playedDurationMs`/`durationMs`/`startPositionMs`/`endPositionMs`/`playbackSpeed`/`sourceType`/`sourceId`/`sourceTitle`/`isOfflinePlayback`/`itemsJson` 最多 50 条批量提交；`verifyPluginScript` 同步校验 `scrobblePolicy`） |
| 54 | `getSimilarSongs` | `discovery` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `full` |
| 55 | `getRandomSongs` | `discovery` | 否 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `search`, `full` |
| 56 | `updatePlaylistMetadata` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 57 | `replacePlaylistTracks` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 58 | `listShares` | `share` | 否 | 是 | 否 | 否 | `plugin_test_read` | `library`, `full` |
| 59 | `deleteShare` | `mutation` | 是 | 是 | 否 | 是 | `playlist_write` | `library`, `full` |
| 60 | `getMusicFolders` | `catalog` | 否 | 否 | 否 | 否 | `plugin_test_read` | `search`, `library`, `full` |
| 61 | `getGenres` | `catalog` | 否 | 否 | 否 | 否 | `plugin_test_read` | `search`, `library`, `full` |
| 62 | `syncCatalogPage` | `catalog` | 否 | 否 | 否 | 否 | `plugin_test_read` | `smoke`, `search`, `library`, `full` |
| 63 | `getAnimatedArtwork` | `playback` | 是 | 否 | 否 | 否 | `plugin_test_read` | `playback`, `compatibility`, `full` |
| 64 | `getPlaybackContinuation` | `playback` | 是 | 否 | 否 | 否 | `plugin_test_read` | `search`, `full` |

### 3.2 2 项 LX Music v2.0+ 增强器动作

| # | 动作名（别名） | 领域 | 种子 | 必需 Scope | 默认套件 |
| :-: | :--- | :--- | :-: | :--- | :--- |
| 1 | `lx.musicUrl` (`musicUrl`) | `lx_enhancer` | 是 | `plugin_test_read` | `smoke`, `playback`, `compatibility`, `full` |
| 2 | `lx.lyric` (`lyric`) | `lx_enhancer` | 是 | `plugin_test_read` | `smoke`, `lyrics`, `compatibility`, `full` |

---

## 4. 不透明 `entityRef` 链式引用、播放恢复与歌词解析检查

### 4.1 不透明 `entityRef` 缓存（`PluginTestEntityRefCache`）

链式测试流（`search` -> `getAlbumInfo` / `getArtistWorks` -> `getMediaSource` -> `runtime.playback.e2e` -> `runtime.lyrics.parse`）往往依赖插件内部不透明载荷（`sourcePayloadJson`）。WeiloX 将 `sourcePayloadJson` 严格保留在宿主内存中：
- 产出的实体以不透明句柄（`ref_1`、`ref_2` 等）缓存，并通过 `step.emittedEntityRefs` 返回；同时每个步骤自动附带前 5 条脱敏预览 **`step.emittedEntityPreview`**（`[{ref, type, entityId}]`），并可通过只读工具 **`plugin.test.entity_meta(entityRef)`** 查询 `title`/`subtitle`/`hasSourcePayload`/`runId`/`remainingTtlMs`（严禁泄漏 `sourcePayloadJson`/URL/Token）。
- 每个句柄绑定到 `(pluginId, serverId, accountRef)`，拥有 5 分钟单调时钟 TTL（`DEFAULT_TTL_MS = 300_000`），容量上限为 `32` 个作用域 × 每作用域 `128` 条。
- 跨插件、跨服务器或跨账号复用句柄会在 `entity_ref_isolation` 阶段立即失败（`contract_mismatch`）。
- 会话撤销、插件重载（`invalidatePlugin`）、账号切换（`onAccountChanged`）或运行取消（`invalidateRun`）时，所有相关缓存句柄立即失效。
- 在 `PluginDeclarativeTestPlan` 中，于产出步骤设置 `outputRefAlias`（绑定其首个产出句柄），并在后续步骤通过 `inputRefBindings` 引用（如 `{"entityRef": "first_song"}`）。前向或未知别名会在执行前即被拦截。

### 4.2 取消安全的播放恢复、`muteDuringTest` 与 Scrobble 加速 E2E

当运行包含需要 `plugin_test_playback` 的步骤（`runtime.playback.e2e`、`runtime.playback.scrobble_e2e`、`playback.control`）时：
1. **播放上下文恢复（`restorePlaybackContext = true`）**：`PluginTestRunner` 在执行前通过 `AppPluginPlaybackTestSpi.capturePlaybackContext()` 快照原队列、`currentIndex`、`sourceContext`、`wasPlaying`、`positionMs` 与 `shuffleEnabled`，并在 `finally` 的 `withContext(NonCancellable)` 中无条件恢复。
2. **静音守卫（`muteDuringTest = true`）**：`TestStreamMusicMuteGuard` 在测试期保存当前 `STREAM_MUSIC` 音量并静音，在 `NonCancellable` `finally` 中 100% 恢复原音量（支持 `runtime.playback.e2e`、`runtime.playback.scrobble_e2e` 与独立 `playback.control`）。
3. **Scrobble 引擎与加速 E2E**：`scrobble.status` / `scrobble.flush` / `scrobble.outbox.clear` 提供脱敏状态观测、进程内立即补传与队列清理；`runtime.playback.scrobble_e2e` 走完整 `PlaybackController` -> `ScrobbleTracker` -> `OfflineSyncDelivery` 链路，支持 `fastSeekBeforeEndMs` 快进至临近结尾以 `natural`/`skip`/`stop`/`none` 收尾。宿主状态机事件（`scrobble_threshold_reached`、`scrobble_draft_promoted`、`scrobble_enqueued`、`scrobble_delivered_ok`、`scrobble_returned_false`、`scrobble_backoff`、`scrobble_quarantined`、`scrobble_now_playing_ok`、`scrobble_now_playing_failed`）以 `PLAYBACK` 分类脱敏写入 `PluginDiagnosticLogger`，可通过 `plugin.logs`（默认 `order=desc`、`tail=true`，支持 `minLevel`/`categories`/`event`/`filterRequestId`/`sinceSeq`，返回 `nextSeq`/`truncated`）实时查询。

### 4.3 宿主歌词解析对比（`PluginLyricsParseInspector`）

`runtime.lyrics.parse` 调用插件 `getLyric` 并将原始结果交给 `PluginLyricsParseInspector`（`:core:lyrics`），对比 `PluginLyricsRawSummary`（`hasStructuredLines`、`structuredLineCount`、`hasRawYrc`、`hasRawLrc`、`hasTranslation`、`hasRomanization`、`structuredTrackCount`、`isEmpty`）与真实宿主解析的 `LyricsTrack`（`PluginLyricsParseComparison`）：
- **识别的 `parserFormat` 取值**：`structured_word`、`structured_line`、`yrc`、`lrc`、`elrc`、`ttml`、`srt`、`plain`、`empty`、`unparsed`。
- **解析指标**：`totalLineCount`、`contentLineCount`、`interludeLineCount`、`isSynced`、`isWordByWord`、`wordTimedLineCount`、`translatedLineCount`、`romanizedLineCount`、`hasTranslation`、`hasRomanization`。
- **时间戳异常检测**：检测行 `startTimeMs` 非单调递增、`endTimeMs < startTimeMs`、逐字时间戳早于行起始（超出 1s 容差）或倒退、时间戳超过 24 小时，以及仅含间奏行的结果。解析为空或出现时间戳异常均在 `host_lyrics_parse` 阶段失败，归类为 `rootCauseCategory = "host_parse_failure"`。

---

## 5. 机器可读 Schema 与示例

运行时调用 `plugin.test.schema` 可获取实时 Draft-07 JSON Schema（`declarativePlanSchemaJson` 与 `reportSchemaJson`）。

### 5.1 `PluginDeclarativeTestPlan` 约束与示例

- **限额**：`schemaVersion` 必须为 `1`；`steps` 数量 `1..64`（`MAX_ALLOWED_STEPS`）；`maxHttpRequests` `1..200`（`DEFAULT_MAX_HTTP_REQUESTS = 40`）。
- **允许的 `assertions[].field`**：`status`、`entityCount`、`httpStatus`、`businessErrorCode`、`contractAllPassed`、`cacheHit`、`layer`、`actual`。
- **允许的 `assertions[].operator`**：`eq`、`neq`、`gte`、`lte`、`contains`、`not_empty`。

```json
{
  "schemaVersion": 1, "planId": "e2e_search_play_lyrics_01", "pluginId": "weilox_sdk_modular_demo",
  "stopOnFirstFailure": false, "restorePlaybackContext": true, "maxHttpRequests": 25,
  "steps": [
    { "stepId": "s1_search", "caseId": "runtime.hook.search", "params": { "query": "Nocturne", "type": "music" }, "outputRefAlias": "first_song", "assertions": [{ "field": "entityCount", "operator": "gte", "expected": "1" }] },
    { "stepId": "s2_media", "caseId": "runtime.hook.getMediaSource", "inputRefBindings": { "entityRef": "first_song" }, "assertions": [{ "field": "contractAllPassed", "operator": "eq", "expected": "true" }] },
    { "stepId": "s3_playback", "caseId": "runtime.playback.e2e", "inputRefBindings": { "entityRef": "first_song" }, "params": { "seekTargetMs": "15000", "verifyPauseResume": "true", "muteDuringTest": "true" } },
    { "stepId": "s4_lyrics", "caseId": "runtime.lyrics.parse", "inputRefBindings": { "entityRef": "first_song" } }
  ]
}
```

### 5.2 `PluginTestRunReport` 与 `PluginTestStepReport` 示例

离线 `:core:plugin-runtime:testPluginContract` 与真机 `plugin.test.{run,suite,result,report}` 均输出此统一 `:core:source` Schema：

```json
{
  "protocolVersion": 1, "requestId": "ptf-req-001", "runId": "ptf_1",
  "pluginId": "weilox_sdk_modular_demo", "pluginVersion": "1.2.0", "status": "succeeded",
  "durationMs": 4210, "totalSteps": 4, "passedSteps": 4, "failedSteps": 0, "circuitBroken": false,
  "layerSummaries": [{ "layer": "runtime", "total": 4, "passed": 4, "failed": 0, "skipped": 0, "blocked": 0, "cancelled": 0 }],
  "rootCauseCounts": {},
  "steps": [{
    "stepId": "s1_search", "caseId": "runtime.hook.search", "hookName": "search", "layer": "runtime",
    "status": "passed", "durationMs": 320, "httpRequestCount": 1, "httpStatus": 200, "cacheHit": false,
    "entityCount": 10, "emittedEntityRefs": ["ref_1", "ref_2"],
    "emittedEntityPreview": [{ "ref": "ref_1", "type": "song", "entityId": "song_001" }],
    "contractChecks": [{ "checkId": "search_items_valid", "passed": true, "expected": ">= 1 song", "actual": "10 songs" }],
    "logWindowStartMs": 1766489000000, "logWindowEndMs": 1766489000320
  }],
  "logWindowStartMs": 1766489000000, "logWindowEndMs": 1766489004210
}
```

---

## 6. 贡献者指南：为新插件钩子添加测试

测试框架采用**零中心修改可扩展架构**（`@IntoSet PluginTestCaseContributor`），并由 `PluginTestingFrameworkCoverageGuardTest` 持续守护覆盖一致性。

### 6.1 通过 `@IntoSet PluginTestCaseContributor` 添加业务领域用例

无需修改中央路由器，在所属功能模块实现 `PluginTestCaseContributor` 并以 `@Binds @IntoSet` 绑定至 Hilt `SingletonComponent`，新用例即自动接入 `plugin.test.{catalog,schema,run,suite}`：

```kotlin
@Singleton
class MyFeaturePluginTestContributor @Inject constructor() : PluginTestCaseContributor {
    override val contributorId = "feature.my_feature.plugin_tests"
    override fun cases() = listOf(
        PluginTestCaseDefinition(
            caseId = "runtime.my_feature.probe", title = "Verify my_feature hook",
            description = "Runs myNewHook with sanitized seed params", hookName = "myNewHook",
            pluginKind = PluginKind.PRIMARY, layer = PluginTestLayer.RUNTIME,
            suites = setOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.FULL),
            requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
            executor = { PluginTestCaseExecutionResult(status = PluginTestStepStatus.PASSED, expected = "valid", actual = "ok") },
        ),
    )
}
```

### 6.2 新增插件钩子必检 6 文件对齐清单（落实插件接口预留铁律）

每当引入新的规范 WeiloX 插件钩子（或 LX 动作）时，须同步更新以下 6 处，使 `PluginTestingFrameworkCoverageGuardTest` 保持 100% 对齐：

1. **SDK 声明**：`docs/plugin-sdk/weilox-plugin.d.ts`（`WeiloXPlugin` / `PluginQrAuthSpec` / `LxSourceConfig.actions`）。
2. **运行时注册表**：`core/plugin-runtime/.../adapter/PluginHookRegistry.kt`（加入 `ALL_HOOKS`）。
3. **共享测试目录**：`core/source/.../plugin/testing/PluginTestHookCatalog.kt`（`PRIMARY_HOOKS` / `LX_ENHANCER_ACTIONS`）。
4. **宿主运行时 SPI**：`app/.../automation/plugintest/AppPluginTestCatalogHooks.kt` 或 `AppPluginTestAccountAndMutationHooks.kt`（二者 `SUPPORTED_HOOKS` 互斥，禁止静默穿透）。
5. **净室参考插件与双语文档**：`docs/plugin-sdk/demo-plugin-pkg/src/index.js`（仅用 `example.com`）、中英插件指南，涉自建服能力同步维护 `plugins/navidrome/`。
6. **验证**：
   ```bash
   ./gradlew :app:testDebugUnitTest --tests "*PluginTestingFrameworkCoverageGuardTest" \
     :core:plugin-runtime:verifyPluginScript :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg
   ./gradlew :core:plugin-runtime:verifyPluginScript :core:plugin-runtime:testPluginContract -PpluginFile=plugins/navidrome
   ```
