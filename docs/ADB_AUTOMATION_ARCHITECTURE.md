# WeiloX ADB 自动化引擎与安全架构

> **ADB 自动化文档套件（按用途查阅）**
> - **引擎维护与安全模型（本文）**：`:core:automation` 内部架构、调用方信任与预授权模型、12 项权限范围、5 类中断语义、`SelfElevationGuard`、幂等账本与限流冷却、14 项内置诊断数据源与直读快照、ZIP 二进制归档结构及回环 MCP 安全守卫。
> - **日常使用与命令速查**：[ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md)
> - **新增功能协同适配**：[ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md)
> - **插件测试（`plugin.*` 工具与离线 CLI）**：[PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · **仓库开发规范**：[DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md)。

---

## 1. 架构总览

- **`:core:automation`（L1 零 Compose 引擎层）**：零 Compose、零 Room/Media3/OkHttp 依赖，核心组件包括：
  - `AdbAutomationSessionManager` — 内存态会话状态机、基于单调时钟的 TTL 过期控制、独立权限开关、按账号维度的歌单授权、插件开发白名单，以及内存态 256-bit MCP Bearer Token 的哈希与校验。
  - `AdbPreAuthStore` 与 `AdbPreAuthSessionController` — 基于 `noBackupFilesDir` 的原子非敏感预授权存储（`adb_automation_preauth.json`），以及强制执行前台、解锁、有效期与权限上限校验的 ADB 会话自动启动/自动续期控制器。
  - `AdbPluginInstallCoordinator` — 串行化的二进制插件预览/安装管线，在 `openFile("w")` 返回前原子注册 `PENDING` 状态与上传屏障（消除上传/解析窗口的竞态误报），强制执行载荷大小限制、`contentSha256` 未变更短路、五项安全二次确认触发器、支持 `?waitMs=0` 非阻塞查询与 `GET /v1/install/pending` 在途列表，并返回脱敏 JSON 结果。
  - `DiagnosticsSnapshotReader` — 单源诊断直读器，支撑 `GET /v1/diagnostics/snapshot/<sourceId>` 与 `diagnostics.snapshot` 工具；经 `gateMutex` 串行按需临时置位单个 `DiagnosticsGate` 比特并在 `finally` 精确恢复，免走 `prepare`/`start`/ZIP 编排。
  - `UiWaitConditionEvaluator` — 为 `wait`/`assert` 解耦求值播放状态（`playback_state`、`position_gte_ms`）与脱敏诊断计数（`scrobble_delivered_gte`、`scrobble_pending_eq`、`drm_prewarm_hits_gte`），零 Media3/Room 依赖。
  - `AutomationLifecycleGuard` — 面向 120Hz 触摸分发的 volatile 快路径空闲守卫，以及横跨触摸、前后台、窗口焦点、锁屏、屏幕交互状态与敏感页面的严格 5 类中断隔离机制。
  - `SelfElevationGuard` — 硬策略边界，禁止自动化修改 `settings.adb_test_session*` 或任何预授权控件、提升权限范围、突破授权上限延长有效期、代点插件提权确认弹窗、开关 MCP 或读取明文 Bearer Token。
  - `AutomationRequestRegistry` — 有界内存请求追踪器（`RUNNING`、`AWAITING_USER_CONFIRMATION`、`SUCCEEDED`、`FAILED`、`CANCELLED`），支持通过 `waitMs` 阻塞等待结果。
  - `AdbCallerGuard` — 仅限 Shell UID `2000` 的调用方校验、`requestId` 合法性校验（`^[A-Za-z0-9._-]{1,64}$`，拒绝 `.` 与 `..`），以及异步 UTF-8 `ParcelFileDescriptor` 管道流式输出（`openUtf8ReadPipe`），避免 Binder 管道死锁。
  - `DebugProviderDispatcher` 与 `DebugSessionCallHandler` — 可纯 JVM 单测的 URI 与 `call` 路由器，处理 `session_status`、`start_session`、`renew_session`、`stop_session`、`act` 与 `cancel`，并委派至可选的 `AutomationHostStateProvider`、`@IntoSet AutomationCommandExtension` 与 `AutomationDiagnosticsCatalog`。
- **`:core:common` 诊断原语**：
  - `DiagnosticsGate` — 单一 `@Volatile` 位掩码（空闲时为 `BIT_NONE`），确保未开启诊断时生产热路径零内存分配。
  - `DiagnosticsSource`（`@IntoSet`）与 `DiagnosticsCorrelationContext` — 可插拔诊断数据源，支持按源配置的脱敏策略与请求关联 ID。
- **`:app` 宿主集成**：
  - 两个 `ContentProvider` 均注册在 `app/src/main/AndroidManifest.xml` 中，**Debug 与已签名正式 Release 构建均内置**且默认严格关闭：自动化总控 `WeiloDebugContentProvider`（Authority `${applicationId}.debug` -> `com.amplayer.navidrome.debug`）与插件开发热重载 `WeiloPluginDevContentProvider`（Authority `${applicationId}.plugins` -> `com.amplayer.navidrome.plugins`），均由 `AdbCallerGuard` 严格限定为非隔离进程的 `adb shell`（UID `2000`）并受会话/预授权门控。
  - `AppAutomationStateProvider` 向 `/v1/state` 注入纯宿主壳实时观测字段：`serverKind`（`none` / `local_folder` / `plugin` / `legacy_subsonic`）、`pluginPackageId`、`pluginInstanceId`、`installedPluginCount`、`hasPendingLegacyMigration`、`supportsFullCatalogSync`、播放连接与队列状态、外观与动效只读基线（`themeMode`、`animatedArtworkEnabled`、`animatedArtworkWifiOnly`、`animatedArtworkExternalEnabled`、`effectiveReduceMotion`）、动态专辑封面遥测（`animatedArtworkOwner`/`State`/`ActiveDecoders`/`CacheHit`/`VisualActive`/`PauseReason`）、歌词翻译/注音能力与开关态（`lyricsShowTranslation`/`lyricsShowRomanization`/`lyricsHasTranslation`/`lyricsHasRomanization`/`lyricsHasFurigana`）以及当前 UI/艺人页样式变体。
  - 各业务域贡献者（`ServersAndOnboardingAutomationContributor`、`SettingsAutomationContributor`、`PlayerAutomationContributor`、`LibraryAutomationContributor`、`PluginAutomationContributor`）经 `@IntoSet` 注册全部引导、音源管理、公开分享、外观主题（含 `settings.appearance -> settings.appearance.theme_mode` 导航边与跨页 `set_option`、`themeMode`/`isDarkTheme` 观测）与多实例插件目标及导航边；`AppUiAutomationAlbumZoomOpener` 结合 `library.albums` 有序索引解析器（同时适配 Room Paging3 与 Plugin `savedAlbums`）将视口外专辑先滚入安全视口再触发真实 Zoom 锚点展开并上报 `albumZoomUsed`，消除不可达/不可观测死角。
  - `AppAutomationTouchInjector` 为全局 `ui.viewport` 及 `library.album.detail`/`player`/`player.controls` 提供 `UiNavActions.DRAG = "drag"` 120Hz `withFrameNanos` 步进单调 `MotionEvent` 注入（直接派发至 `Activity.dispatchTouchEvent`）；强制校验活跃会话、`ui_act`、前台/获焦/解锁/可交互态与 `!lifecycleGuard.state.value.isSensitiveScreenActive`（敏感屏返回 `sensitive_screen_active` 且 0 派发，异常或中断在 `finally` 补发 `ACTION_CANCEL`）。`MainActivity.dispatchTouchEvent` 仅在 `!automationLifecycleGuard.isFastPathIdle()` 慢路径检查 `!AppAutomationTouchInjector.isDispatchingSyntheticTouch`，保证空闲 0 开销且合成触摸不误触发自毁，真实人工触摸仍立即中断。
  - `AnimatedArtworkTestFaultPolicy`（`:core:playback`，0 Compose / 0 Room）提供 `@Volatile` 零开销测试策略钩子（默认 `null`，生产态单次 volatile 空读、0 分配），配合 `:app` 独立 `@IntoSet AutomationToolContributor`（`AnimatedArtworkAutomationTools`，要求 `ui_act` + `diagnostics` 双 scope，不改动用户设置页 UI）暴露 `artwork.animated.clear_cache`（主线程有界释放解码器 + 清空 handoff / resolver / warmCache / diskCache，守卫 C7 零泄漏）与 `artwork.animated.fault_inject`（硬上限 `60_000ms` TTL 自动过期，并注册 `sessionManager.addRevocationListener` 在会话撤销/过期时自动归零）。
  - 设置入口位于 **设置 -> 系统 -> ADB 测试会话**（`SettingsSubPage.ADB_TEST_SESSION`），提供仅限人工操作的手动会话控制、可选的 ADB 自动启动预授权（时长 `15` / `30` / `60` / `120` 分钟；有效期 `1 天` / `7 天` / `30 天` / `永久`）、各项权限范围开关、开发白名单插件标签撤销，以及两项独立的撤销操作。

---

## 2. Authority、调用方安全与预授权模型

- **ContentProvider Authorities**（均注册在 `app/src/main/AndroidManifest.xml`，Debug 与正式 Release APK 均可用，默认关闭）：
  - `com.amplayer.navidrome.debug`（`${applicationId}.debug`）— ADB 自动化状态查询、导航与动作分发、诊断采集、`plugin.*`/歌单工具调用与会话生命周期控制。
  - `com.amplayer.navidrome.plugins`（`${applicationId}.plugins`）— 原生二进制插件预览/安装/热重载与结果查询通道。
- **允许的调用方（仅限 Shell UID `2000`）**：`AdbCallerGuard` 默认**仅放行 `adb shell`（UID `2000`）**（仅在显式允许本地仪器化测试时额外放行宿主应用自身 UID）。`root`（UID `0`）、隔离进程（`Process.isIsolated()` 或 UID `99000..99999`，含 `:source_sandbox`）以及所有第三方应用默认一律以 `caller_denied` / `SecurityException` 拒绝。
- **`Binder.getCallingUid()` 的信任边界**：Android 仅能上报调用方的 UID（`adb shell` 为 `2000`），而无法区分具体是哪台已配对的电脑。任何持有该设备活跃 USB 或无线 ADB Shell 的主机都共享 UID `2000`。因此，预授权应视为受“设备已解锁 + 应用在前台”约束的本地开发便利机制，而非按主机区分的密码学身份认证。
- **纯内存活跃会话 vs. `noBackupFilesDir` 预授权**：
  - 活跃会话状态、实时授权记录与 MCP Bearer Token **严格仅驻留内存**，在手动撤销、TTL 到期或进程退出时立即销毁。
  - 可选的 ADB 自动启动预授权（`AdbPreAuthConfig`）以原子方式写入私有目录 `context.noBackupFilesDir/adb_automation_preauth.json`。其中**仅包含非敏感边界配置**（默认关闭；单次时长预设 `15`/`30`/`60`/`120` 分钟，默认 `30` 分钟；有效期预设 `1d`/`7d`/`30d`/`permanent`，默认 `7d`；`allowAutoRenew` 默认关闭；允许范围默认 `ui_read_nav` + `diagnostics` + `screenshots`；可选持久化开发白名单 `allowedPluginIds`；可选非破坏性插件测试白名单 `allowedPluginTestIds`；以及按范围约束的 `allowedPlaylistReadAccounts`）。
  - 由于存放在 `noBackupFilesDir`，预授权文件会被 Android Auto Backup、WeiloX Backup v6、DataStore 与 SharedPreferences 自动排除，确保授权绝不随备份或换机迁移。
- **硬性禁止预授权的范围（`PREAUTH_FORBIDDEN_SCOPES`）**：`playlist_write`、`playlist_nav`、`mcp_loopback` 与 `plugin_test_playback` **永远不能**被预授权；即便磁盘文件被篡改，`AdbPreAuthConfig.sanitized()` 也会将其剥离，`start_session` 亦会以 `self_elevation_forbidden` 拒绝。
- **两项独立的撤销操作**：
  1. **结束当前会话**（界面按钮或 `stop_session`）：仅终止当前内存中的活跃会话，保留预授权配置。
  2. **撤销自动启动授权**（仅限人工点击的界面按钮，调用 `revokeAutoStartAuthorization()`）：立即终止当前活跃会话，**同时**关闭预授权并清空持久化的 `allowedPluginIds`、`allowedPluginTestIds` 与 `allowedPlaylistReadAccounts`。

---

## 3. 十二项独立权限范围（Scopes）

在 **ADB 测试会话** 中启动会话时，默认仅开启 `ui_read_nav`；其余十一项权限范围默认全部关闭，须由用户逐项单独开启。

| Scope 枚举 | 协议名称 | 用途与约束 |
| :--- | :--- | :--- |
| `UI_READ_NAV` | `ui_read_nav` | 启动会话时默认开启。授予 `/v1/state` 与只读路由/状态检查权限。 |
| `UI_ACT` | `ui_act` | 对非受保护目标执行 `call act` 动作分发所需的基础权限。 |
| `DIAGNOSTICS` | `diagnostics` | 授予 `/v1/diagnostics/sources` 与诊断数据源检查权限。 |
| `SCREENSHOTS` | `screenshots` | 允许在应用前台、获焦、已解锁且未处于敏感页面时触发自动化截图。 |
| `SCREENRECORD` | `screenrecord` | 在同等生命周期守卫下允许录屏。**隐私警告**：录屏期间可能录入系统通知、悬浮窗或其他可见内容。 |
| `PLUGIN_INSTALL` | `plugin_install` | 允许对白名单内插件执行开发热更新；关闭该开关会清空开发白名单。任何提权变更始终需要人工确认。 |
| `PLAYLIST_READ` | `playlist_read` | 独立的歌单读取权限；同时需要匹配的 `(serverId, accountRef)` 逐账号授权。 |
| `PLAYLIST_WRITE` | `playlist_write` | 独立的歌单写入权限；同时需要匹配的 `(serverId, accountRef)` 逐账号授权。属于 `PREAUTH_FORBIDDEN_SCOPES`。 |
| `PLAYLIST_NAV` | `playlist_nav` | 独立的写入后跳转歌单页权限；同时需要匹配的 `(serverId, accountRef)` 逐账号授权。属于 `PREAUTH_FORBIDDEN_SCOPES`。 |
| `MCP_LOOPBACK` | `mcp_loopback` | 默认关闭。可选的本地回环桥接，仅绑定 `localhost`，由内存态 256-bit Bearer Token 经恒定时间 SHA-256 校验保护。属于 `PREAUTH_FORBIDDEN_SCOPES`。 |
| `PLUGIN_TEST_READ` | `plugin_test_read` | 全部 13 项 `plugin.*` 检查、能力探测、契约/运行时测试、实体元数据、报告与脱敏日志工具及 `scrobble.status` 的基础权限。支持可选的按 `pluginId` 维度的非破坏性预授权，严格限定于 `allowedPluginTestIds`。 |
| `PLUGIN_TEST_PLAYBACK` | `plugin_test_playback` | 执行真实播放与 Scrobble 验证（`runtime.playback.e2e`、`runtime.playback.scrobble_e2e`、`runtime.hook.scrobble`、`playback.control`、`scrobble.flush`、`scrobble.outbox.clear`、`integration.ui.playback_sync`，支持 `muteDuringTest` 与播放上下文自动恢复）所需权限。硬编码列入 `PREAUTH_FORBIDDEN_SCOPES`（永不可预授权）。 |

关闭全部三项歌单权限范围会清空当前活跃的歌单授权；切换某音源服务器的登录账号时，会通过 `onServerAccountChanged` 立即作废旧账号的所有授权。

---

## 4. 五类中断与状态保留隔离机制

`AutomationLifecycleGuard` 严格区分以下五类结果（`AutomationInterruptCategory`）：

1. **`session_revoked`**：由手动撤销、TTL 过期或进程退出触发。清空所有权限范围、授权与 Token，并终止所有活跃自动化任务。
2. **`navigation_interrupted`**：由真实用户触摸（`onUserTouchDown`；自动化 `drag` 仅在慢路径豁免 `isDispatchingSyntheticTouch` 自身派发，帧间与真实人工触摸仍立即中断并补发 `ACTION_CANCEL`）、退至后台、失去窗口焦点、锁屏或屏幕进入非交互态触发。仅中断当前活跃导航；绝不撤销会话，也绝不取消待用户确认的弹窗。
3. **`visual_capture_interrupted`**：由退至后台、失去窗口焦点、锁屏、屏幕非交互态或进入敏感页面触发。仅阻断/停止视觉采集，不干扰其他无关状态。
4. **`awaiting_user_confirmation`**：待人工审批的弹窗（如插件安装或权限确认对话框）在用户触摸和 `cancel` 调用期间均予以保留。
5. **`committed_mutation_preserved`**：一旦状态变更已提交落盘/落远端，即便后续请求被取消或导航被中断，其脱敏结果摘要仍会完整保留。

---

## 5. 防自提权边界（Self-Elevation Boundary）

当任何自动化调用尝试执行以下操作时，`SelfElevationGuard` 均直接返回 `self_elevation_forbidden`（`403`）：

- 定位或变更 `settings.adb_test_session*`、`adb_test_session*`、`automation_session*`、`plugin_privilege*`、`plugin_permission_confirm*`、`mcp_bridge*` 或任何预授权控件（`preauth`、`pre_auth`、`auto_start`、`autostart`、`auto_renew`、`autorenew`、`allowed_plugin`、`allowed_plugin_test`、`plugin_test_preauth`、`plugin_test_allowlist`、`revoke_preauth`、`preauth_expiry`、`allowed_playlist_read`），以及任何在目标目录中声明了 `protectedFromMutation = true` 的敏感控件（如引导/迁移破坏性操作、插件登录认证面板、密码/令牌变量保存与清空、插件导入确认、USB DAC 设备授权选择器 `usb_device_picker`、外部动态封面端点 URL `animated_artwork_external_url`、删除实例/卸载/重置本地目录、删除远端分享等）。
- 发起任何修改预授权设置、授予/扩大权限范围（包括 `grant_plugin_test`、`enable_plugin_test`、`set_plugin_test`）、批准插件安装或权限升级，或开关/轮换 MCP 桥接配置的动作。
- 读取、复制、展示或导出原始 MCP Bearer Token（包括通过 `/v1/state?target=...`）。

对 `settings.adb_test_session` 的只读状态检查仍然允许；但所有预授权配置（包括 `allowedPluginTestIds` 与 `plugin_test_playback` 的手动会话授权）及完整撤销均必须由用户在设置界面中亲自操作。

---

## 6. 歌单工具授权、Local-First 后端、幂等账本与 `Retry-After` 解耦

全部六项歌单工具均通过 `AgentPluginToolDispatcher` 委派至 Local-First 实现 `AppAgentPlaylistBackend` 执行，同时覆盖**本地文件夹曲库（`local_folder` + `LibraryRepository`）**与**已启用的一级插件实例（含多实例 `plugin:<pkg>@<inst>`）**，无论经由 ADB `--method invoke` 还是可选的回环 MCP 桥接调用，均享有完全一致的参数校验、配额记账与脱敏逻辑。

### 按 `(serverId, accountRef)` 维度的授权与隔离
- **独立内存态授权**：用户在 **设置 -> 系统 -> ADB 测试会话 -> 逐账号歌单授权** 中，可为每个音源实例 `(serverId, accountRef)` 独立开关 **读取（`playlist_read`）**、**写入（`playlist_write`）** 与 **写入后打开（`playlist_nav`）**。
- **写入/跳转绝不预授权**：逐账号授权严格仅在当前活跃会话的内存中有效，与测试/插件安装权限彻底解耦，并在会话撤销、TTL 过期、退出登录或切换账号（`onServerAccountChanged`）时立即失效。
- **静默后台写入**：歌单读写通过 `LibraryRepository`（本地源）或 `SourceRegistry`（插件实例）直接作用于任意已授权的 `serverId`，不会切换当前活跃音源，也不会打断播放。写入后的 UI 跳转（`openAfterWrite`，默认 `true`）仅在已授予 `playlist_nav`、设备已解锁、WeiloX 位于前台且无阻塞弹窗时执行；若目标音源非当前活跃源且 `allowServerSwitch` 为 `false`（默认），则 `navigationStatus` 返回 `skipped_server_switch_disallowed`，而 `mutationStatus` 保持已提交状态（`created` / `completed`）。

### 脱敏幂等账本（`noBackupFilesDir/adb_mutation_ledger.json`）
- 写入类工具（`create_playlist`、`modify_playlist_tracks`）要求调用方传入 `requestId`，并将脱敏后的事务摘要（哈希后的 `accountRef`、`argsFingerprint`、`createdPlaylistId`、`mutationStatus` 以及各曲目 ID 列表——绝不含 Cookie、Token 或插件不透明载荷）持久化到私有文件 `context.noBackupFilesDir/adb_mutation_ledger.json`（不参与 Android Auto Backup 与 WeiloX Backup v6）。
- 以相同参数重放同一 `requestId` 时，直接返回已保留的结果（`already_completed`、`partial` 或 `unverified`），避免重复创建歌单或重复写入；若以不同参数复用同一 `requestId`，则返回 `request_id_conflict`。
- 发生瞬时断连后，`/v1/result/<requestId>` 也可从本地账本恢复已落定的变更摘要。

### 完整 `Retry-After` 冷却与任务等待预算解耦
- 自动化歌单调用运行在 `LOW` 优先级流量通道上，并受单任务 HTTP 请求次数与等待时长预算（`budgetUsed`）约束。
- 上游 `429` 或插件 `RATE_LIMITED` 信号会在 `PluginRateLimitStateStore` 中记录服务端返回的**完整** `Retry-After` 冷却窗口（宿主绝不截断）。当剩余冷却时长超出当前任务的等待预算时，工具立即快速失败，返回 `mutationStatus = "rate_limited"`、`errorCode = "rate_limited"` 以及精确的 `retryAfterMs`（若服务端未给出恢复窗口，则标记 `unknownRecovery = true`）。
- 插件处于冷却期时，`CatalogMutationCoordinator` 仅更新本地内存状态，跳过强制远端自动刷新，确保在 `Retry-After` 期间零隐性请求发出。

---

## 7. 诊断门控、14 项内置诊断源、直读快照与 ZIP 归档结构

诊断采集严格遵循按需开启，由 `DiagnosticsGate` 统一门控。无活跃采集会话时，全部 14 项诊断源均处于空闲态（`activeGateMask == 0`）：`NavTransitionDiagnosticSource`（`nav.transition`）与 `FrameTimingDiagnosticSource`（`ui.frame_timing`）会反注册其 `Choreographer` 与 `Window.OnFrameMetricsAvailableListener` 回调，各核心桥接在入口第一行即短路返回，而 `RuntimePerfDiagnosticSource`（`perf.runtime`）严格仅在步骤边界采样内存/GC（`sampleNow`），确保空闲 120Hz 渲染零开销。

### 单源直读快照（`GET /v1/diagnostics/snapshot/<sourceId>` 与 `diagnostics.snapshot`）

当测试仅需读取单个诊断源的脱敏状态（如 `playback.scrobble`、`playback.drm_cache`、`plugin.http_cache`）而无需逐帧/截图/录屏时，可直接调用 `GET /v1/diagnostics/snapshot/<sourceId>`（可选 `?correlationId=<id>&maxBytes=<1024..262144>`）或工具 `diagnostics.snapshot`（同受 `diagnostics` scope 门控）：
- `DiagnosticsSnapshotReader` 在 `gateMutex` 内检查目标源的 `gateBit`：若尚未开启则单次临时置位并在 `finally` 中严格恢复（保留其他活跃采集的门控位）。
- 直接返回结构化 JSON（`sourceId`、`domain`、`gateBit`、`schemaVersion`、`redactionPolicy`、`gateTransientlyEnabled`、`snapshot`），同时被 `UiWaitConditionEvaluator` 复用于 `wait`/`assert` 的 `scrobble_*` 与 `drm_prewarm_hits_gte` 条件求值。

### 可发现的诊断数据源与按源位掩码隔离（`/v1/diagnostics/sources`）

全部 14 项诊断源均通过 `@IntoSet` 绑定至 `DiagnosticsSource`（前 9 项同时绑定 `DiagnosticsFrameSourceSampler` 参与逐帧/步骤采样，后 5 项提供按需脱敏快照）。在 `prepare` 或 `goto` 中传入 `--extra sources:s:<csv>` 时，**仅**激活所请求的诊断源并置位对应的 `DiagnosticsGate` 比特位，无关子系统保持 `0`。

| 数据源 ID | 所属域 | 门控位 | 采样触发方式 | 采集遥测内容 |
| :--- | :--- | :--- | :--- | :--- |
| `nav.transition` | `navigation` | `BIT_NAVIGATION` | Choreographer + 步骤边界 | 路由、资料库滚动折叠度、标题叠层/行内/大标题透明度、标题缩放、专辑缩放、播放器抽屉进度、返回栈深度。 |
| `ui.frame_timing` | `render` | `BIT_RENDER_METRICS` | `Window.OnFrameMetricsAvailableListener`（非 UI 线程 `HandlerThread`） | 屏幕刷新率 Hz、帧预算 ms、帧耗时拆解（layout/draw/sync/GPU）、卡顿帧计数、回调丢弃数；`start(sink)` 含 `250ms` 主线程挂接屏障，`stop()` 按「有界反注册 -> `150ms` `metricsHandler` 排空栅栏 -> 停用并 `quitSafely`」有序退出，并对异常/早于锚点的 `VSYNC_TIMESTAMP` 做单调归一化，防止有效动作帧误归 `PRE_SESSION`。 |
| `artwork.cover` | `artwork` | `BIT_ARTWORK_COVER` | 步骤边界（`CoverCacheDiagnosticsHook` + `ArtworkDiagnosticsBridge`） | 封面缓存 `requestGen`、层级、命中/未命中分类与计数、解码与首帧绘制耗时 ms、`deferColdLoad`、`animatedVideoCoverStatus`。 |
| `artwork.fluid` | `artwork` | `BIT_ARTWORK_FLUID` | 步骤边界（`ArtworkDiagnosticsBridge`） | 流体背景乒乓缓冲 `activeSlot`、`incomingProgress`、`paletteRevision`、`seedArgb`、当前管线、`isAchromatic`。 |
| `glass.backdrop` | `render` | `BIT_GLASS_BACKDROP` | 步骤边界（`LiquidGlassDiagnosticsBridge`） | 追踪背景数、总冻结次数、当前 `layer0DrawEpoch` / `lastBakedDrawEpoch`、冻结状态/时长、`blurRadiusPx`、`samplingScale`、亮度触发/色调。 |
| `gesture.nav` | `navigation` | `BIT_GESTURE_NAV` | 步骤边界（`UiAutomationRegistry`） | `predictiveBackEnabled`、`backStackDepth`、`activeOverlay`（`none`/`context_menu`/`player_sheet`/modal）、`inTransition`、`canPopBrowseRoute`。 |
| `playback.core` | `playback` | `BIT_PLAYBACK` | 步骤边界（`PlaybackDiagnosticsBridge` + `PlaybackController`） | `queueItemId`、`queueIndex`、`queueSize`、`isPlaying`、`isBuffering`、`decoderMode`、`xRunCount`、`resolvedQualityTier`、`errorCode`、`hasError`。 |
| `plugin.runtime` | `plugin` | `BIT_PLUGIN_SANDBOX` | 步骤边界（`PluginManager` + `PluginRateLimitInspector`） | 已安装/已启用插件数、活跃限流冷却数与最大剩余 ms、`authRevision`、关联 `stepId`（已脱敏，零凭据/Cookie）。 |
| `perf.runtime` | `performance` | `BIT_PERF_RUNTIME` | 仅步骤边界（`sampleNow`，绝不在 UI 线程循环采样） | `Debug.MemoryInfo`（`pssTotalKb`、`dalvikKb`、`nativeKb`、`graphicsKb`）、ART GC 增量（`gc-count`、`gc-time`、`blocking-gc-count`）及 `collectorOverheadUs`。 |
| `playback.usb_audio` | `playback` | `BIT_PLAYBACK` | 按需脱敏快照（`UsbAudioDiagnosticsBridge`） | USB DAC 连接状态、协商模式（PCM/DoP/Native DSD）、线缆采样率/位深、bitPerfect、xruns、隐私安全 `VID:PID` 键与脱敏回退/断连原因（绝不含序列号、路径或凭据 URL）。 |
| `artwork.animated` | `artwork` | `BIT_ARTWORK_COVER` | 按需脱敏快照（`AnimatedArtworkDiagnosticsBridge`） | 动态专辑封面当前归属（`owner`）、播放阶段（`state`）、活跃解码器数（`<= 1`）、首帧渲染标志、最近暂停原因与交接/错误计数（绝不含视频 URL、路径或标题）。 |
| `playback.scrobble` | `playback` | `BIT_PLAYBACK` | 按需脱敏快照（`ScrobbleDiagnostics` + `SyncMutationRepository`） | 全局与按音源播放记录同步开关、全部 `supportsScrobble` 音源枚举（含 `isAuthenticated` 与 `policySummary`）、待补传队列条数、最近结果与失败码（含 `SCROBBLE_REJECTED_FALSE`/`AUTH_EXPIRED`/`RATE_LIMITED`）、认证暂停/限流冷却状态、已投递/隔离计数与脱敏 `activeSession`（绝不含曲目标题或凭据）。 |
| `playback.drm_cache` | `playback` | `BIT_PLAYBACK` | 按需脱敏快照（`DrmCacheDiagnosticsSource` + `EncryptedSegmentCacheController`） | 加密 HLS 密文分片缓存开关、配额与已用字节数、条目数、`segmentHitCount`/`segmentMissCount`/`segmentBypassCount`、P1 `prewarmAttemptCount`/`prewarmHitCount` 与临近切歌 DRM 会话预热计数（绝不含 URL、曲目名或凭据）。 |
| `plugin.http_cache` | `plugin` | `BIT_PLUGIN_SANDBOX` | 按需脱敏快照（`PluginHttpCacheDiagnosticsSource` + `PluginReadOnlyHttpCacheManager`） | 只读插件 HTTP 磁盘缓存按 `(pluginId, accountScopeHash)` 聚合的 `hitCount`/`revalidatedCount`/`missCount`/`bypassCount`、`hitRatio`、`bytesUsed` 与配额上限（门控关闭时零磁盘扫描，绝不含 URL、Token、Cookie 或原始账号标识）。 |

### ZIP 归档结构（`/v1/artifacts/<requestId>`）

归档包缓存于私有目录 `context.cacheDir/adb_diag`（支持 LRU 淘汰、TTL 过期及 `Application.onTrimMemory` / `onLowMemory` 裁剪），并以 `application/zip` 直接流式传输，不在内存中缓存整包。`video` 模式会预先校验设备解锁状态、前台状态、`>= 120 MiB` 可用缓存空间以及 `screenrecord`/编码器可用性——若不满足则返回 `captureStatus = "unavailable"` / `not_ready:screenrecord_unavailable`，**绝不**静默回退至 `MediaProjection`。

| 条目 | 压缩方式 | 内容说明 |
| :--- | :--- | :--- |
| `manifest.json` | `DEFLATED` | Schema 版本、`requestId`、`captureMode`、分离的 `navigationStatus` 与 `captureStatus`、时钟锚点（`t0MonoNanos`、`t0BootNanos`、`t0WallEpochMs`、`wallClockJumped`）、起止路由、计数、`hasVideo`、显式主视频路径 `videoFile`（`"screen.mp4"` 或 `null`）与 `videoIndexFile`（`"video-index.jsonl"` 或 `null`）、`videoRedactedDropped` 及文件清单。 |
| `steps.jsonl` | `DEFLATED` | 每个导航步骤一行紧凑 JSON（`step`、`action`、`from`、`to`、`tStartMs`、`tEndMs`、`durationMs`、`ok`、`checkpoint`、`errorCode`、`preRollMs`、`postRollMs`）。 |
| `frames.jsonl` | `DEFLATED` | 字段级增量记录与周期性自愈关键帧（`seq`、`tMs`、`keyframe`、`gap`、`droppedFrames`、`stepIndex`、`janky`、`frameDurationMs`、`changed`、`removed`），覆盖 `library.title.overlay.alpha`、`library.title.inline.alpha`、`library.title.large.alpha`、`album.zoom.progress` 与 `frame.*` 指标。 |
| `logs.jsonl` | `DEFLATED` | 会话期间实时产生的脱敏 `PluginDiagnosticLogger` 事件（按 `requestId` 关联），以及 `DiagnosticsSource` 起止快照与生命周期中止记录。 |
| `summary.json` | `DEFLATED` | 基于规则生成的 `DiagnosticsSummary`：提供有效执行期帧耗时与掉帧指标（`timedFrameCount`、`missedVsyncFrames`、`telemetryDroppedFrames`、`uiDroppedFrames = missedVsyncFrames + telemetryDroppedFrames`、`p50FrameMs`、`p95FrameMs`、`p99FrameMs`、`maxFrameMs`、`maxFrameIntervalMs`）；单次 `trace` 模式将 `runStartedAtRelativeMs` 对齐至 `0L` 并配合 `waitForSettled` 前 2 帧 `withFrameNanos` 启动屏障与步骤边界对齐，稳定产出 `timedFrameCount > 0` 与 `actionMetrics`，同时保留 `video` 模式的 `preSessionMetrics` 隔离（排除 `prepare -> start` 噪音，不污染顶层 `jankyFrameCount` 与 `jank_burst_suspect`）及 `preRollMetrics`/`actionMetrics`/`postRollMetrics` 分阶段指标；严格分离实测 `observations` 与视觉推断 `inferences`（如带 `requiresPixelVerification = true` 的 `dual_title_overlap_suspect`、`jank_burst_suspect`、`telemetry_sampling_gap`）及可选 `suggestedNextCaptureMode`。 |
| `shots/<node>_<checkpoint>.png` | `STORED` | `shots` 模式下采集并校验过的 PNG 截图，以预计算的 `CRC32` 与字节长度无压缩存储。 |
| `shot-index.jsonl` | `DEFLATED` | 逐张截图元数据（`node`、`checkpoint`、`fileName`、`stepIndex`、`tRequestedMs`、`tCapturedMs`、`width`、`height`、`sizeBytes`、`crc32`、`alignmentUncertain`、`status`）。 |
| `screen.mp4` | `STORED` | 一次性上传的 `screenrecord` MP4（`<= 100 MiB`，已校验 `ftyp` + `moov`），以预计算的 `CRC32` 与精确字节长度无压缩存储（零二次压缩），并在 `manifest.json.videoFile` 显式声明为 `"screen.mp4"`。若期间触发敏感页面则自动剔除并标记 `videoRedactedDropped = true`、`videoFile = null`。 |
| `video-index.jsonl` | `DEFLATED` | 零解码 `MediaExtractor` PTS 摘要（`frameCount`、`keyFrameCount`、`durationMs`、`avgFrameIntervalMs`、`syncMethod`、`syncUncertain`、`syncErrorMs`、`syncFailureReason`）、逐步对齐记录（`stepIndex`、`action`、`tStartMs`、`tEndMs`、`frameRange`、`coverageStatus`=`covered\|partial\|out_of_range`、`frameCount`、`syncMethod`、`syncUncertain`、`syncErrorMs`；完全落于视频 PTS 区间外时 `frameRange = null`、`frameCount = 0`，绝不静默坍缩到末帧）及逐帧采样时间戳（`ptsMs`、`frameIntervalMs`、`isKeyFrame`）。 |

#### 同步对齐诚实度声明（`coarse_window` vs. `syncMarker`）
- **默认模式（`coarse_window`）**：零解码 PTS 扫描不会解码像素去寻找视觉起始标记，按有效执行窗 `[runStartedAtRelativeMs, doneSignaledAtRelativeMs]` 计算有符号偏移（排除 `prepare -> start` 空等），并如实上报 `syncMethod = "coarse_window"`、`syncUncertain = true` 以及反映窗口余量与帧量化的有界 `syncErrorMs`。
- **可选 16x16 px 角落同步标记（`--extra syncMarker:s:true`）**：在 `video` 采集时显式启用后，`DiagnosticsSyncMarkerOverlay` 仅在采集运行期间于宿主壳右上角内边距 `4 px` 处渲染 `16x16 px` 黑色边框 + `8x8 px` `#00FF00` 核心标记（抗 YUV420 色度子采样与 `--size` 缩放，位于液态玻璃背景源之外，未启用时零节点、零帧开销）。上传 `screen.mp4` 时由 Hilt 注入的 `AndroidSyncMarkerAlignmentVerifier`（基于 `MediaMetadataRetriever` 仅裁剪右上角 `32x32` ROI 并立即 `recycle()`）调用纯 JVM 算法 `SyncMarkerAlignmentAlgorithm` 执行粗扫 + 二分搜索定位上升/下降沿并校验脉宽，成功则以有符号偏移写入 `syncMethod = "sync_marker"`、`syncUncertain = false`；若检测失败则回退 `coarse_window` 并在摘要中写入结构化 `syncFailureReason`（`marker_never_detected` / `marker_always_on_no_edge` / `duration_mismatch` / `decode_failed`）。

---

## 8. 回环 MCP 安全守卫与生命周期销毁

- **仅限回环的 `Host` 校验（防 DNS 重绑定）**：任何携带非回环 `Host` 请求头的请求均直接返回 `403 Forbidden`。
- **浏览器 CSRF 防护**：任何携带非空 `Origin` 请求头的请求均直接返回 `403 Forbidden`。
- **恒定时间 Bearer 鉴权**：缺失或无效的 `Authorization: Bearer <token>` 请求头经 SHA-256 + `MessageDigest.isEqual` 校验失败后返回 `401 Unauthorized`；原始 Token 绝不写入日志。
- **帧大小与并发上限**：`5s` Socket 读取超时、请求头 `<= 8 KiB`（`431`）、请求体 `<= 256 KiB`（`413`）、仅接受 `POST /mcp`（`404`/`405`），且最大并发连接数为 `4`（超限返回 `503`）。
- **即时销毁**：关闭 `mcp_loopback`、轮换/撤销会话或到达 TTL 过期时间时，立即关闭监听中的 `ServerSocket` 与全部活跃客户端连接。
