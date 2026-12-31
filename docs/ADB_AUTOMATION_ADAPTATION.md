# WeiloX 新功能插件接口预留与自动化协同适配指南

> **ADB 自动化文档套件（按用途查阅）**
> - **新增功能与每次更新必读（本文）**：不可妥协的**两条工程铁律**（插件接口预留 + Automation 零死角适配）、五大 `@IntoSet` 注册表、L1/L2 分层清单与三态音源对齐规范。
> - **日常使用与命令速查**：[ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md)
> - **引擎维护与安全模型**：[ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md)
> - **插件测试（`plugin.*` 工具与离线 CLI）**：[PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · **仓库开发规范**：[DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md)。

---

## 1. 两条不可妥协的工程铁律（每次更新必须同步执行）

> [!CAUTION]
> **铁律 1：每次更新必须为插件考虑，为插件留出必要接口（Plugin-First Host Shell）**
>
> WeiloX 是**纯本地无损优先的播放器宿主壳**（0 插件 = 完整本地音乐播放器），所有远端、自建与在线音源均由插件承载。**每一次新增功能、UI 流程、播放/歌词/推荐/下载能力或架构改动，都必须主动在 `:core:source` 设计并预留插件接入接口**——包括 `SourceCapabilities` 能力标志、可选 Facet / 钩子、多实例 `serverId` / `scopeKey` 隔离、插件未实现该钩子时的确定性优雅降级，以及 6 文件 SDK 契约 + `docs/plugin-sdk/` + 中英双语指南的同步更新。**严禁交付只硬编码本地曲库或单一音源、未给插件留接口的宿主功能！**

> [!CAUTION]
> **铁律 2：Automation 综合优先（开发零盲区 + 测试/装插件优先用 Automation）**
>
> 1. **开发覆盖零盲区**：**每一次新增或修改任何页面、抽屉、弹窗、对话框、底栏项、设置项、模式、布局变体或用户流程，都必须在同一次改动内同步更新 ADB Automation**，确保应用内**永远不存在** Automation 无法到达、无法点击/输入/滚动操作、或无法通过 `/v1/state` / `/v1/targets` / `/v1/visible` / `assert` 观测的死角：
>    - **L1 必选（每次 UI / 交互变动）**：规范 `Modifier.automationTarget(...)`、所属业务域 `*Automation.kt`（`TargetCatalogContributor` + `NavigationNodeContributor`）、滚动容器 `RegisterAutomationScrollContainer(...)`、局部弹层/弹窗 `RegisterAutomationOverlay(...)` + `clearAndSetSemantics`、动态列表 `/v1/children/<parentId>`、准确条件 `reachable` 与实时 `/v1/state` 暴露、以及鉴权/凭据/破坏性控件 `protectedFromMutation = true`。
>    - **L2 按需（核心管线或插件契约变动）**：`DiagnosticsGate` 门控的 `@IntoSet DiagnosticsSource`、`plugin.test.*` 契约/运行期/集成测试钩子与 6 文件对齐护栏单测。
> 2. **测试与操作优先用 Automation**：在模拟器或已授权真机上进行 UI 导航、状态检查、诊断采集或**安装/热更新/测试插件**时，只要存在活跃 ADB 会话或预授权，**一律优先调用内置 `content://com.amplayer.navidrome.debug` 与 `content://com.amplayer.navidrome.plugins`**（如通过 `content write ... /v1/install/<REQ_ID>` 直接流式推送 `<id>-v<version>.wlxplugin`），严禁舍近求远手工盲点坐标或让用户手动从下载目录导入文件。

---

## 2. 五大可插拔 `@IntoSet` 注册表

`:core:automation` 暴露五个可通过 Hilt `@IntoSet` 扩展的注册表，使新功能只需在所属业务域内完成接入，无需修改中央核心路由器：

1. **`TargetRegistry`**（`TargetCatalogContributor`）：合并内置目标目录与各业务域贡献者（`ui/server/ServersAndOnboardingAutomation.kt`、`ui/settings/SettingsAutomation.kt`、`ui/player/PlayerAutomation.kt`、`ui/library/LibraryAutomation.kt`、`ui/plugin/PluginAutomation.kt`）。
2. **`ActionRegistry`**（`AutomationActionAdapter`）：组合 `AutomationTargetType` 默认动作集（`button`、`switch`、`slider`、`list`、`text_field`、`album_card`、`dialog`、`section`、`page`、`menu_item`、`custom`）与自定义动作适配器。
3. **`NavigationRegistry`**（`NavigationNodeContributor`）：在 `UiNavigationPlanner` 中动态解析声明的 `(nodeId -> parentId, entryAction)` 导航边（涵盖引导页、音源管理、分享弹层、多实例插件详情与各设置子页）。
4. **`ToolRegistry`**（`AutomationToolContributor` + 宿主审计的插件工具）：通过 `/v1/tools` 暴露带 `requiredScopes` 与 `ToolSideEffectLevel`（`read_only`、`local_state`、`remote_write`、`destructive`）的自描述业务工具。
5. **`DiagnosticRegistry`**（`DiagnosticsSource`）：通过 `/v1/diagnostics/sources` 与诊断 ZIP 归档包暴露受 `DiagnosticsGate` 门控的诊断数据源。

---

## 3. 第一层（L1）必选注册 — 每次 UI / 流程改动零例外必做

交付任何新页面、控件、弹窗、引导步骤、列表项、样式变体或局部弹层时，必须在同次提交中完成以下全部五项：

### 3.1 规范目标与导航边（`Modifier.automationTarget` + `*Automation.kt`）
- 分配与语言和主题无关的规范 `targetId`，并挂载 `Modifier.automationTarget(id, type)`（或在 `SettingsToggleRow` 等可复用基础组件上传递 `automationTargetId`）。
- 在所属业务域的 `*Automation.kt` 贡献者（如 `ServersAndOnboardingAutomation.kt`、`SettingsAutomation.kt`、`PlayerAutomation.kt`、`LibraryAutomation.kt`、`PluginAutomation.kt`）中同时声明 `UiTargetDescriptor`（`TargetCatalogContributor`）与 `NavigationNodeEdge`（`NavigationNodeContributor`），确保 `/v1/targets`、`plan` 与 `goto` 均可确定性到达该页面或控件。
- 对于需要由自动化枚举的动态重复项或服务端数据项，在 `AppUiAutomationChildrenProvider` 中接入 `/v1/children/<parentId>`，并提供稳定的 `entryId` 与 `occurrence` 序号。

### 3.2 滚动容器注册（`RegisterAutomationScrollContainer`）
- **滚动容器与兼容别名**：所有承载自动化目标的可滚动页面、抽屉、弹窗或表单面板（`LazyColumn`、`LazyGrid` 或 `ScrollState`）**必须**调用 `RegisterAutomationScrollContainer("<containerTargetId>", aliasId = ...)`（如专辑详情统一使用 `"library.album.detail"` 并保留 `"album.detail"` 作为兼容 `aliasId`），同时在 `AppUiAutomationDetailAndServerSupport` 中上报吸顶/滚动遥测（`albumDetailFirstVisibleIndex`、`albumDetailTopBarPinned`、`stickyPinned`）。
- **零硬编码滚动索引与自动定位**：`AppUiAutomationScrollExecutor` 会自动发现已注册的滚动容器并执行渐进式滚动扫描将屏外目标滚入可视区域；对已知实体键的列表动作（如 `servers.manage.switch_source`、`library.album.detail.track`、`library.album.detail.track_more`），支持按 `serverId`/`songId`/`title`/`index` 先自动 `scrollToItem` 定位后再触发点击。**严禁**在 `AppUiAutomationScrollExecutor` 中硬编码无关列表项索引。

### 3.3 局部弹层 / 对话框：语义屏蔽与返回关闭注册
- **屏蔽底层内容**：每当局部状态弹层、完整列表抽屉、选择面板或模态对话框打开时，必须对底层内容屏蔽无障碍语义与自动化命中测试（`clearAndSetSemantics {}` / 指针拦截），避免底层控件在 `/v1/visible` 中以 `occluded = false` 泄漏。
- **注册弹层并拦截返回**：调用 `RegisterAutomationOverlay(overlayId, occludedTargetPrefix, onBack)`，使 `occludedTargetPrefix` 下的底层目标自动上报 `occluded = true` / `interactive = false`，并让 `act navigation.back` 或 `dismiss` 调用 `onBack` 干净关闭弹层，而非误弹出父路由。同时为弹层自身的交互控件（含关闭/确认/取消按钮）挂载 `Modifier.automationTarget(...)`（或跨模块 `:core:lyrics-ui` 中的 `Modifier.automationTargetHook(...)`）。
- **典型 UI 目标注册约定**：
  - **专辑与歌单详情**：统一注册 `library.album.detail.{back,share,more,play,shuffle,artist,track,track_more}` 与 `library.playlist.detail.{play,shuffle}`；首页 Hero 卡片注册 `home.hero.card` 并与 `home.section.item` 走真实点击/Zoom 导航，严禁静默空转。
  - **歌词开关与分享歌词弹层**：歌词页悬浮/底栏开关挂载 `player.lyrics.toggle_{translation,romanization}`（支持 `read`/`click`/`toggle`/`enable`/`disable`，并在 `/v1/state` 同步暴露 `lyricsShow*`/`lyricsHas*`）；分享歌词弹层统一挂载 `player.lyrics.share.{sheet,close,selector,line,theme,toggle_translation,save_gallery,system_send,status}` 与 `dismiss`（`back`/`button`），明确区别于 `player.lyrics.controls_sheet`（歌词设置弹层）。
  - **全屏播放页语义收起、快捷切源与预测性返回**：全屏播放页挂载 `player.collapse` 并支持 `act --arg player --extra action:s:dismiss` 触发真实收起过渡动效（可联动 `capture:s:video`）；快捷切源弹层为每个音源项暴露 `servers.quick_switcher.item`（支持 `entryId`/`serverId`/`title`）；任何接入 `BackHandler` / `PredictiveBackHandler` 的路由或全屏页均可通过 `act --arg ui.viewport --extra action:s:edge_back`（`edge` / `peakProgress` / `releaseMode=commit|cancel`）经 `ComponentActivity.onBackPressedDispatcher` 闭环验证（不依赖会被 Android 14–17 `InputDispatcher` 拦截的 `drag(startXFrac=0.01)`，且内置根页防退出守卫与 `dagger.Lazy` 懒加载）。

### 3.4 准确的条件 `reachable` 与实时 `/v1/state` 可观测性
- 将实时的 `enabled`、`checked`、`selected`、`entryId` 与 `occurrence` 传入 `automationTarget`。
- 在 `/v1/state`（`AppAutomationStateProvider`）与 `assert` 中实时暴露关键状态：当前模式/路由、加载中/空态/错误/降级状态、音源类型（`serverKind`：`none`/`local_folder`/`plugin`/`legacy_subsonic`）、多实例标识（`pluginPackageId`/`pluginInstanceId`）、已装插件数（`installedPluginCount`）、待迁移状态（`hasPendingLegacyMigration`）及全库同步能力（`supportsFullCatalogSync`），使自动化能明确区分加载中、空数据、能力不支持与真实故障。
- **视觉样式与布局变体一致**：当页面支持多种视觉样式或布局变体（例如 iOS 26 与 iOS 27 艺人页）时，要么在所有变体上绑定相同的规范 `targetId`，要么在 `/v1/targets` 中准确上报条件 `reachable` 并在 `/v1/state` 中暴露当前激活样式。

### 3.5 安全与防自提权标记（`protectedFromMutation = true`）
- 所有仅限人工操作的安全、鉴权、登录（QR/WebView/密码变量）、凭据保存/清空、插件导入确认、破坏性删除/卸载/重置以及会话预授权控件，**必须**标记 `protectedFromMutation = true`（受 `SelfElevationGuard` 强制保护），保证自动化“可观测、不可代操作”。

---

## 4. 第二层（L2）按需扩展 — 核心管线与插件契约变动必做

每当改动引入或修改核心渲染、动效、播放、异步 I/O 管线或插件契约时，必须在同次改动内实现 L2 扩展：

1. **诊断数据源、单源直读与 `wait`/`assert` SPI**：接入受 `DiagnosticsGate` 门控的 `@IntoSet DiagnosticsSource`（当 `activeGateMask == 0` 时零开销）；新注册的源自动被 `DiagnosticsSnapshotReader` 暴露至 `GET /v1/diagnostics/snapshot/<sourceId>` 与 `diagnostics.snapshot` 工具，并可供 `UiWaitConditionEvaluator` 扩展声明式 `wait`/`assert` 条件（如 `playback_state`、`position_gte_ms`、`scrobble_delivered_gte`、`scrobble_pending_eq`、`drm_prewarm_hits_gte`）。同时将结构化脱敏事件与 `requestId` 写入 `logs.jsonl` / `plugin.logs`，严禁泄漏 Cookie、Token、`userVariables` 或 `sourcePayloadJson`。
2. **插件契约与测试钩子（6 文件强制对齐）**：新增或修改 `:core:source` 插件钩子、Facet 或 `SourceCapabilities` 时，必须遵循 [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md) 中的 6 文件强制同步清单（同步更新 `docs/plugin-sdk/weilox-plugin.d.ts`、`PluginHookRegistry.kt`、`PluginTestHookCatalog.kt`、宿主运行时 SPI 分发器、`docs/plugin-sdk/demo-plugin-pkg` 及中英双语插件指南），并通过 `PluginTestingFrameworkCoverageGuardTest`、`:core:plugin-runtime:testPluginContract` 与 `plugin.*` 工具完成验证（详见 [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md)）。
3. **业务工具与窄宿主 SPI**：若通过 `@IntoSet AutomationToolContributor` 暴露新的宿主审计工具（如 `source.activate`、`diagnostics.snapshot`、`scrobble.*`、`playback.control`），须在 `:core:automation` 定义 `@BindsOptionalOf` 窄 SPI（如 `SourceActivationSpi`、`ScrobbleAutomationSpi`、`PlaybackControlSpi`），在 `:app` 绑定实现，并声明精确的 `requiredScopes` 与 `ToolSideEffectLevel`。
4. **R8 Full Mode 协程状态机、冷启动爆炸半径与 Release APK 冒烟防线**：
   - **协程状态机防 `VerifyError` 红线**：`verifyJvm`（HotSpot JVM）与 `:app:assembleDebugAndroidTest`（未开 R8）**均不覆盖 R8 Full Mode + ART 字节码验证**。严禁在单个 `suspend fun` 的 `try/finally` 块内同时叠加多个循环、多路 early `return` 与大量跨挂起点局部变量（容易触发 Kotlin 协程状态机 + R8 寄存器分配生成未定义寄存器拷贝，导致 Release 包在 ART 上抛出 `java.lang.VerifyError`）；统一将跨挂起状态收敛进轻量状态对象（如 `DragLoopState`），并将循环体拆为独立小 `suspend fun`，使 `try/finally` 仅包裹单一挂起点且内部零 early `return`。
   - **收窄 `Application.onCreate()` 爆炸半径**：非首屏必需的自动化/测试专用重型执行器优先通过 `dagger.Lazy<T>`（或按需解析）延迟实例化，避免在 `AmPlayerApp.onCreate()` 急加载阶段拖死主进程冷启动。
   - **Release R8 产包交付前冒烟**：凡新增或大改复杂 `suspend fun` 或改动 `Application.onCreate()` 单例依赖链，交付真机 QA 前必须对 GitHub Actions 产出的 **Release R8 APK** 用 `dexdump -d` 复核目标类与 `ContinuationImpl` 零非法寄存器路径，并在真机/模拟器首步执行冷启动 + `content read .../v1/capabilities` 冒烟确认 `0 VerifyError` 后再展开完整套件。

---

## 5. 本地源 / 自建全库同步插件 / 在线插件三态体验对齐

针对每一项浏览、搜索、详情、播放、歌词、推荐、下载或资料库功能，必须在以下三类音源下全部闭环验证：

1. **本地源（0 插件纯本地无损模式，`serverKind = "local_folder"`）**：无任何插件安装时，应用仍是完整可用的本地无损播放器，全部本地浏览、文件夹树、CUE/DSD 播放、本地歌单、下载/缓存管理与引导流程不得假定存在远端服务器。
2. **自建全库同步插件（`supportsFullCatalogSync == true`，如 `plugins/navidrome/`）**：支持多实例 `plugin:<pkg>@<inst>`、`endpoint_list` 多端点容灾、通用 TOFU TLS、通过 `CatalogSyncFacet` 将宿主清洗后的曲库镜像入 Room（按 `serverId` 严格隔离）以及可选云歌单/分享/Scrobble 能力。
3. **在线流媒体插件（`supportsFullCatalogSync == false`）**：**严禁写入 Room 曲库目录表**（0 Room 写入），纯内存 + 按账号隔离 SWR 快照运行；未导出可选钩子时必须呈现确定性的优雅降级状态（并在 `/v1/state` 与自动化目标中如实体现），绝不卡死在加载态、崩溃或展示误导性报错。
- **跨源与异步守卫**：全部音源严格遵守 `serverId` / `scopeKey` 隔离边界，所有异步拉取、分页与 SWR 回填必须校验 `(epoch, serverId, requestToken, authRevision, isLoggedIn)`。

---

## 6. 合并前双铁律强自检清单

**铁律 1 · 插件接口预留与三态对齐（每次更新必检）**：
- [ ] 已评估新功能/UI/管线如何向插件开放，并在 `:core:source` 预留了必要的 `SourceCapabilities` 标志、可选 Facet 或钩子（绝无仅硬编码本地或单一音源的闭环逻辑）。
- [ ] 已验证三态音源行为：本地源（0 插件）、自建全库同步插件（多实例 `plugin:<pkg>@<inst>` + `CatalogSyncFacet`）、在线插件（0 Room 写入 + 缺失钩子优雅降级）。
- [ ] 若新增或变更插件契约，已完成 6 文件同步（`weilox-plugin.d.ts`、`PluginHookRegistry`、`PluginTestHookCatalog`、宿主 SPI、`demo-plugin-pkg`、中英指南与 Schema）并通过 `PluginTestingFrameworkCoverageGuardTest` 与 `testPluginContract`。

**铁律 2 · Automation 零死角适配（每次更新必检）**：
- [ ] **L1 必选**：所有新增/改动页面、弹窗、抽屉、底栏、设置项及样式变体均已绑定规范 `targetId` 与 `Modifier.automationTarget`，无不可达或不可操作死角。
- [ ] **L1 必选**：已在所属业务域 `*Automation.kt`（含 `ServersAndOnboardingAutomation.kt` 等）声明 `UiTargetDescriptor` 与 `NavigationNodeEdge`；动态列表项已接入 `/v1/children/<parentId>`。
- [ ] **L1 必选**：每个承载目标的可滚动容器均已调用 `RegisterAutomationScrollContainer(...)`（未在 `AppUiAutomationScrollExecutor` 中硬编码索引）。
- [ ] **L1 必选**：每个局部弹层/对话框已屏蔽底层语义（`clearAndSetSemantics`）、调用 `RegisterAutomationOverlay(...)` 接入返回关闭，并为自身控件挂载 `automationTarget`。
- [ ] **L1 必选**：条件 `reachable`、实时 `enabled`/`checked`/`selected` 与 `/v1/state`（模式/加载/空态/错误/降级/多实例/迁移状态）准确暴露；鉴权、凭据与破坏性控件均已标记 `protectedFromMutation = true`。
- [ ] **L2 按需**：核心渲染/动效/播放管线或插件契约变动已接入 `DiagnosticsGate` 门控的 `@IntoSet DiagnosticsSource` / 脱敏日志与 `plugin.test.*` 覆盖，零敏感信息泄漏。
- [ ] **R8 与冷启动安全**：新增/大改 `suspend fun` 不在 `try/finally` 内叠加多循环 + 多路 early `return` + 高局部状态；重型自动化执行器不无故拖累 `AmPlayerApp.onCreate()`；交付 Release R8 QA 包前已复核字节码/冷启动冒烟（`0 VerifyError` 且 `/v1/capabilities` 可达）。
- [ ] **优先验证闭环**：在模拟器或已授权设备上验收 UI/状态/诊断或安装测试插件时，已优先通过 `content://com.amplayer.navidrome.debug` 与 `content://com.amplayer.navidrome.plugins`（流式推送 `.wlxplugin`）完成闭环验证。
