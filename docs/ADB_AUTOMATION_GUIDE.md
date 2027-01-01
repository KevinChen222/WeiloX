# WeiloX ADB 自动化指南（日常使用与命令速查）

> **ADB 自动化文档套件（按用途查阅）**
> - **日常使用与命令速查（本文）**：设备连接、会话生命周期、`goto`/`act`/`wait`/`assert`/`invoke`、插件热重载、诊断采集（`trace`/`shots`/`video`）与回环 MCP 命令示例。
> - **新增功能协同适配**：[ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md) — 强制执行的自动化与插件协同适配指南（`@IntoSet` 贡献者、滚动容器、弹层、状态可观测性、诊断与跨源对齐）。
> - **维护 `:core:automation` 与安全模型**：[ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md) — 引擎内部架构、UID `2000` 与预授权、12 项权限范围、5 类中断语义、`SelfElevationGuard`、幂等账本、14 项诊断源与 ZIP 归档结构。
> - **插件测试（`plugin.*` 工具与离线 CLI）**：[PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · **仓库开发规范**：[DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md)。

---

## 1. 端点与 `call` 方法速查

ADB 自动化（`WeiloDebugContentProvider`，Authority `com.amplayer.navidrome.debug`，即 `${applicationId}.debug`）与插件开发热重载（`WeiloPluginDevContentProvider`，Authority `com.amplayer.navidrome.plugins`，即 `${applicationId}.plugins`）均注册在 `app/src/main/AndroidManifest.xml` 中，**Debug 与已签名正式 Release APK 均可直接使用**；二者默认**严格关闭**，且经 `AdbCallerGuard` 仅放行非隔离进程的 `adb shell`（UID `2000`），必须由用户在「设置 -> 系统 -> ADB 测试会话」中手动开启会话或配置预授权。权限范围定义与安全边界详见 [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md)。

> [!TIP]
> **Automation 优先操作原则**：在模拟器或已授权设备上执行 UI 导航、状态检查、诊断抓包或**安装/热更新/测试插件**时，只要存在活跃 ADB 会话或预授权，**一律优先通过 `content://com.amplayer.navidrome.debug` 与 `content://com.amplayer.navidrome.plugins`**（例如直接经 `content write ... /v1/install/<REQ_ID>` 流式推送 `<id>-v<version>.wlxplugin`）完成，避免手工盲点 UI 或要求用户手动从下载目录导入文件。

### 只读与流式端点（`content read --uri content://com.amplayer.navidrome.debug<path>`）

| 端点 | 所需权限范围 | 行为说明 |
| :--- | :--- | :--- |
| `/v1/capabilities` | 无（合法 UID 即可） | 上报 `sessionActive`、`sessionId`、`remainingDurationMs`、`grantedScopes`、支持的端点/方法、`mcpBridgeEnabled`、`diagnosticsGateMask` 以及已注册的诊断源/扩展。 |
| `/v1/state` | `ui_read_nav` | 上报会话状态、生命周期标志、`currentRoute`、`activeServerId`、`playbackState`、播放/歌词/弹层顶层字段（含 **`lyricsOffsetMs`、`lyricsBlurEnabled`、`lyricsImmersive`、`lyricsShowTranslation`、`lyricsShowRomanization`、`lyricsHasTranslation`、`lyricsHasRomanization`、`lyricsHasFurigana`**）与 `hostExtras`（含 `serverKind`、`installedPluginCount`、`queueSize`、`offlineMode`、`uiRevision`、`artistPageStyle`、`activeOverlay`、`updateDialogKind`、外观与动效只读基线 **`themeMode` / `animatedArtworkEnabled` / `animatedArtworkWifiOnly` / `animatedArtworkExternalEnabled` / `effectiveReduceMotion`**、动态封面 **`animatedArtworkOwner` / `animatedArtworkState` / `animatedArtworkActiveDecoders` / `animatedArtworkCacheHit` / `animatedArtworkVisualActive` / `animatedArtworkPauseReason`**、`usbExclusiveState`、`scrobbleHistorySyncEnabled` 与密文缓存配额）。 |
| `/v1/requests` | 活跃会话 + 任意范围 | 列出近期追踪的自动化请求（可选 `?limit=<n>`）。 |
| `/v1/result/<id>` | 活跃会话 + 任意范围 | 返回 `<id>` 的已完成 JSON 结果（可选 `?waitMs=<ms>`）。进行中返回 `202`（`result_not_ready`），不存在返回 `404`（`request_not_found`）。 |
| `/v1/diagnostics/sources` | `diagnostics` | 返回 `activeGateMask` 与全部 14 项内置 `@IntoSet DiagnosticsSource` 元数据（含 `plugin.http_cache`）。 |
| `/v1/diagnostics/snapshot/<sourceId>` | `diagnostics` | **单源直读脱敏快照**（免走 `prepare`/`start`/ZIP；可选 `?correlationId=<id>&maxBytes=<1024..262144>`），按需临时置位单个门控位并在 `finally` 恢复，返回 `sourceId`、`domain`、`gateTransientlyEnabled` 与原生 JSON `snapshot`（如 `playback.scrobble`、`playback.drm_cache`、`plugin.http_cache`）。 |
| `/v1/ready/<requestId>` | `diagnostics`、`screenshots` 或 `screenrecord` | 纯文本 LF 就绪状态检查（`ready\n` 或 `not_ready:<reason>\n`）。 |
| `/v1/next-shot/<requestId>` | `screenshots` | 阻塞式纯文本 LF 检查点事件流：每需一次截图输出 `<node>\n`，结束时输出 `done\n`。 |
| `/v1/done/<id>` | `screenrecord` | 面向 `video` 模式的阻塞式纯文本 LF 完成信号（`done\n` 或 `aborted:<reason>\n`）。 |
| `/v1/artifacts/<requestId>` | `diagnostics`、`screenshots` 或 `screenrecord` | 通过 Provider 管道流式输出已落定的二进制 ZIP（`application/zip`）（`adb -s <SERIAL> exec-out ... > diag.zip`）。 |
| `/v1/shots/<requestId>/<node>`（`content write`，`w`） | `screenshots` | 接收对应正整数 `<node>` 的原始 PNG 截图流（`screencap -p`）。 |
| `/v1/recording/<id>`（`content write`，`w`） | `screenrecord` | 一次性二进制 MP4 上传流（`<= 100 MiB`；绝不接受本地文件路径），打包为 ZIP 根目录 `screen.mp4` 并写入 `manifest.json.videoFile`。 |
| `/v1/targets` | `ui_read_nav` | 列出规范 UI 目标及其当前可达性（不可达时返回 `unreachableReason`），支持 `?q=<filter>&cursor=<c>&limit=<n>`，涵盖首页/资料库/搜索/设置/开源许可/播放页/迷你播放器/队列/歌词与 `LyricsControlsSheet`/信号路径/工具箱/本地优先引导/音源管理与多实例插件详情。 |
| `/v1/targets/<targetId>` | `ui_read_nav` | 返回单个目标的完整参数规范、支持的动作以及实时可用状态（含 `unreachableReason` 与 `activeOverlay`）。 |
| `/v1/visible` | `ui_read_nav` | 返回当前可见目标（含 `home`/`search`/`library`/`library.albums.item`/弹层内元素）与已打开的上下文菜单项，附带 `boundsDp`、`occluded`（Zoom 详情页或弹层覆盖时底层标为 `true`）、`activeOverlay`、`entryId`、`occurrence` 与 `menuOwner`。 |
| `/v1/children/<parentId>` | `ui_read_nav` | 动态子项的分页只读列表（含 `totalCount`、`cachedCount`、`isPartial` 远端未全量加载提示），支持 `plugin.library.section(.item)`、`library.{playlists,playlist.track,albums,artists,songs}`（其中 `library.albums` 附带零副作用只读 `hasCachedAnimatedArtwork` 提示）、`player.queue.item`（含 `index`/`isCurrent`）与 `settings.licenses`。 |
| `/v1/actions` | `ui_read_nav` | 返回内置 `AutomationTargetType` 默认动作集及已注册的 `@IntoSet AutomationActionAdapter`。 |
| `/v1/tools` | 活跃会话 + 任意范围 | 列出自描述业务工具（`id`、`description`、`parametersSchema`、`returnSchema`、`requiredScopes`、`sideEffectLevel`、`sourcePluginId`）。 |

### `call` 方法（`content call --uri content://com.amplayer.navidrome.debug --method <method>`）

| 方法 | 所需权限范围 / 门控 | 参数与行为说明 |
| :--- | :--- | :--- |
| `session_status` | Shell UID `2000` | 返回脱敏后的 `AdbSessionStatusSnapshot`（即使当前无活跃会话也可调用）。 |
| `start_session` | 已开启预授权 + 已解锁 + 前台 | 可选 `--extra durationMin:s:<N>` 与 `--extra scopes:s:<csv>`（必须是预授权范围的子集）。 |
| `renew_session` | 活跃会话 + 预授权 + `allowAutoRenew` + 已解锁 + 前台 | 可选 `--extra durationMin:s:<N>`。采用**累加 TTL 语义**（例如剩余 18m 时续期 30m，总剩余时长变为 48m，受单次/总上限约束）。 |
| `stop_session` | Shell UID `2000` | 可选 `--arg <reason>` 或 `--extra reason:s:<text>`。结束当前活跃会话，但保留预授权配置。 |
| `act` | `ui_act`（+ 采集所需范围） | 对 `--arg <targetId>`（缺 `--arg` 时兼容回退读取 `--extra target:s:...` 或 `--extra targetId:s:...`，但**强烈推荐始终使用 `--arg <targetId>`**）分发 `click`、`long_click`、`toggle`/`enable`/`disable`、`set_option`（`settings.appearance.theme_mode` 支持跨页直接设为 `dark\|light\|system\|oled_black`）、`set_slider`、`input_text`、`submit`、`scroll`、`drag`（对 `ui.viewport`/`library.album.detail`/`player`/`player.controls` 按 120Hz 注入归一化连续触摸手势）、`dismiss`（含 `act --arg player --extra action:s:dismiss` 语义收起全屏播放页）与 `back`；支持可选 `--extra settle:s:false`（亦兼容 `waitForSettled:s:false`，默认 `true`）及附加 `capture:s:trace\|shots\|video`、`preRollMs`、`postRollMs`。 |
| `plan` | `ui_read_nav` | 计算到达 `--arg <targetId>` 的确定性正常路径步骤序列，不修改 UI 状态。 |
| `goto` | `ui_read_nav`（+ 采集范围） | 按正常路径导航至 `--arg <targetId>` 并等待稳定（`actionExecuted = false`），支持 `align`、`offsetDp`、`stickyState`、`entryId`、`occurrence`、可选 `--extra waitForSettled:s:false`（默认 `true`；多步导航中间步仍 settle，仅最终步跳过 settle 返回 `settleReason = "skipped_by_caller"`，用于「快开即拖」回归）及单次诊断参数；导航至 `library.album.detail` 时自动将视口外专辑滚入安全视口走真实 Zoom 锚点并在结果上报 `albumZoomUsed`。 |
| `prepare` | 对应采集范围 | 准备诊断采集会话（`--extra capture:s:trace\|shots\|video`，可选 `sources`、`checkpoints`、`preRollMs`、`postRollMs`、`syncMarker`、`requestId`）。活跃冲突返回 `409 diagnostics_session_already_active`；已中止或已终结且无已提交写变更的旧 `requestId` 会自动清理旧会话与临时目录并允许重新准备（含已提交写变更返回 `409 request_conflict`）。 |
| `start` | 已准备好的活跃会话 | 执行已准备好的诊断会话（`--arg <requestId>`），提交 ZIP 归档包并返回 `summary` 与 `artifactUri`；重复/非法状态精确返回 `409 diagnostics_session_already_started`（运行中）、`409 diagnostics_session_aborted`（已中止）或 `409 diagnostics_session_finalized`（已终结）。 |
| `wait` | `ui_read_nav`（诊断条件另需 `diagnostics`） | 在 `timeoutMs` 内轮询，直至满足 UI 条件（`visible`/`gone`/`enabled`/`settled`/`page`/`menu_open`/`menu_closed`/`checked`/`selected`）或**播放/诊断条件**（`playback_state`、`position_gte_ms`、`scrobble_delivered_gte`、`scrobble_pending_eq`、`drm_prewarm_hits_gte`，支持 `serverId`/`pluginId` 过滤）。 |
| `assert` | `ui_read_nav`（诊断条件另需 `diagnostics`） | 校验 `--arg <targetId>` 的属性预期（`visible`、`enabled`、`checked`、`selected`、`occluded`、`settled`、`label`、`page`、`menuOwner`、`entryId`、`stickyPinned`）及上述播放/诊断条件。 |
| `invoke` | 工具 `requiredScopes` | 调用宿主审计工具（`--arg <toolId>`、`--extra requestId:s:<id>`）。在 ADB 与回环 MCP 上一致暴露全部 **28 项内置工具**：6 项歌单工具、13 项 `plugin.*` 工具、4 项 `scrobble.*`/`runtime.playback.scrobble_e2e`、`playback.control`、`source.activate`、`diagnostics.snapshot` 以及 2 项动态封面测试工具 `artwork.animated.clear_cache`、`artwork.animated.fault_inject`（均需 `ui_act` + `diagnostics`）。 |
| `cancel` | 活跃会话 | 取消在途请求（`--arg <requestId>`，可选 `reason`）。保留已提交的变更与待用户确认的弹窗。 |

### 插件开发端点（`content://com.amplayer.navidrome.plugins`，`${applicationId}.plugins`）

需要 Shell UID `2000`、活跃会话与 `plugin_install` 权限范围。完整的 Bash/zsh 与 Windows CMD 二进制管道示例、JSON Schema、热重载规则与安全触发条件详见 [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](./PLUGIN_DEVELOPMENT_GUIDE.en.md)。

| 端点 | 模式 | 行为说明 |
| :--- | :--- | :--- |
| `/v1/preview/<requestId>` | `w`（`content write`） | 流式写入 `.js`（`<= 2 MiB`）或 `.zip`/`.wlxplugin`（`<= 4.25 MiB`）执行预检而不安装；兼容 `/v1/plugins/preview/<requestId>`。 |
| `/v1/install/<requestId>` | `w`（`content write`） | 流式写入二进制插件载荷（`openFile("w")` 返回前即原子注册 `PENDING`，消除上传/解析期间读 `/result` 误报 `request_not_found`）；`contentSha256` 一致短路返回 `unchanged`，白名单未触发安全规则自动热更新，否则弹出本地人工确认框。 |
| `/v1/preview/<requestId>/result` | `r`（`content read`） | 返回脱敏 `schemaVersion: 1` JSON 结果；支持 **`?waitMs=0`** 立即返回当前非终态（`pending` / `confirmation_required` + `securityDelta` + `remainingTtlMs` + `isForeground`）。 |
| `/v1/install/<requestId>/result` | `r`（`content read`） | 返回脱敏 `schemaVersion: 1` JSON 结果（纯只读，绝不重复安装）；支持 **`?waitMs=0`** 非阻塞轮询。 |
| `/v1/install/pending` | `r`（`content read`） | 列出当前全部在途上传或等待人工确认的插件安装请求（`isForeground`、`totalCount`、`items[]` 含 `requestId`/`status`/`pluginId`/`securityDelta`/`remainingTtlMs`）。 |

---

## 2. 自由文本与含冒号参数的强制 `argsJsonB64` 规范 + 非 `invoke` 语法

> [!IMPORTANT]
> **强制 `argsJsonB64` 规范**：Android `adb shell content call --extra key:s:value` 会按 `:` 切分，且设备端 `/system/bin/sh` 会解析空格、引号、`$()`、`&` 与非 ASCII 字符。**凡参数包含冒号（如 `plugin:<id>`）、JSON 载荷、空格、特殊符号或非 ASCII 文本（中文/日文/韩文等），一律必须将 JSON 参数对象做 Base64（标准或 URL-safe）编码后通过 `--extra argsJsonB64:s:<base64>` 传入**（显式 `--extra` 优先级高于 `argsJsonB64`）。
>
> **非 `invoke` 命令语法（`goto` / `act` / `wait` / `assert`）**：目标 ID **始终通过 `--arg <targetId>` 传入**（而非 `--method invoke`）；虽兼容回退读取 `--extra targetId:s:...`，但显式 `--arg <targetId>` 可避免参数歧义。URI 含 `&` 时务必双层引号 `"'content://...?a=1&b=2'"`。

```bash
# Bash / zsh：安全传递中文搜索词与含冒号 serverId
B64=$(printf '{"requestId":"s-1","serverId":"plugin:weilox.navidrome","query":"夜曲 Nocturne"}' | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg search_catalog --extra argsJsonB64:s:"$B64"
```
```powershell
# PowerShell：UTF-8 Base64 编码后传入
$json = '{"requestId":"s-1","serverId":"plugin:weilox.navidrome","query":"夜曲 Nocturne"}'
$b64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json))
adb -s $SERIAL shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg search_catalog --extra "argsJsonB64:s:$b64"
```
```bash
# 设备端 adb shell 直接调用（非 invoke 命令必须用 --arg <targetId>）
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method goto --arg library.album.detail
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method act --arg player --extra action:s:dismiss
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method wait --extra condition:s:scrobble_delivered_gte --extra expected:s:1 --extra pluginId:s:weilox.navidrome --extra timeoutMs:s:10000
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method assert --arg library.album.detail --extra stickyPinned:s:true
```

## 3. 常用 USB / 无线 `adb` 命令速查

始终显式传入 `-s <SERIAL>`（先执行 `adb devices -l`；切勿运行裸 `adb`）。

```bash
# 1. 检查能力与会话状态；自动启动/续期/停止预授权会话（需解锁且 WeiloX 前台）
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.debug/v1/capabilities
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method session_status
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method start_session --extra durationMin:s:30 --extra scopes:s:ui_read_nav,ui_act,diagnostics,screenshots
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method renew_session --extra durationMin:s:30
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method stop_session --extra reason:s:test_complete

# 2. 流式热安装插件 + 非阻塞查询 (?waitMs=0) + 在途确认列表 (/v1/install/pending)
cat my-plugin-v1.0.0.wlxplugin | adb -s "$SERIAL" exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/install/req-plugin-001"
adb -s "$SERIAL" shell content read --uri "'content://com.amplayer.navidrome.plugins/v1/install/req-plugin-001/result?waitMs=0'"
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.plugins/v1/install/pending

# 3. 实时状态、单源诊断直读（<100ms，免 ZIP）与秒级直切音源（source.activate）
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.debug/v1/state
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.debug/v1/diagnostics/snapshot/playback.scrobble
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.debug/v1/diagnostics/snapshot/plugin.http_cache
B64=$(printf '{"requestId":"src-1","serverId":"plugin:weilox.navidrome","silent":false}' | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg source.activate --extra argsJsonB64:s:"$B64"

# 4. 发现目标/可见元素/工具/动态子项
adb -s "$SERIAL" shell content read --uri "'content://com.amplayer.navidrome.debug/v1/targets?q=album&limit=20'"
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.debug/v1/visible
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.debug/v1/tools
adb -s "$SERIAL" shell content read --uri "'content://com.amplayer.navidrome.debug/v1/children/library.playlist.track?playlistId=<PLAYLIST_ID>&limit=50'"

# 5. 播放控制（含静音守卫）与 Scrobble 队列/加速 E2E
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg playback.control --extra requestId:s:pb-1 --extra action:s:pause --extra muteDuringTest:s:true
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg scrobble.status --extra requestId:s:scr-1
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg scrobble.flush --extra requestId:s:scr-2
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg scrobble.outbox.clear --extra requestId:s:scr-3

# 6. 主题模式切换、快开即拖（120Hz 连续手势）与动态封面清缓存 / 弱网注入
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method act --arg settings.appearance.theme_mode --extra action:s:set_option --extra option:s:dark
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method goto --arg library.album.detail --extra title:s:Lover --extra waitForSettled:s:false
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method act --arg ui.viewport --extra action:s:drag --extra startXFrac:s:0.5 --extra startYFrac:s:0.25 --extra endXFrac:s:0.5 --extra endYFrac:s:0.65 --extra durationMs:s:260 --extra holdMs:s:180 --extra releaseMode:s:up
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg artwork.animated.clear_cache --extra requestId:s:art-clear-1 --extra resetFaultPolicy:s:true
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg artwork.animated.fault_inject --extra requestId:s:art-fault-1 --extra metadataDelayMs:s:800 --extra videoOpenDelayMs:s:1200 --extra failNextVideoLoads:s:1 --extra ttlMs:s:30000

# 7. 取消在途请求 / 回环 MCP 端口转发（仅 localhost）
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method cancel --arg req-001 --extra reason:s:user_abort
adb -s "$SERIAL" forward tcp:<LOCAL_PORT> tcp:<DEVICE_LOCALHOST_PORT>
```

---

## 4. 宿主审计的代理歌单与插件测试工具（`--method invoke`）

- **6 项歌单工具**（`list_sources`、`search_catalog`、`list_user_playlists`、`get_playlist_tracks`、`create_playlist`、`modify_playlist_tracks`）：覆盖本地文件夹曲库（`local_folder`）与已启用一级插件实例（含多实例 `plugin:<pkg>@<inst>`）；按 `(serverId, accountRef)` 授权、幂等账本与 `Retry-After` 冷却详见 [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md#6-歌单工具授权local-first-后端幂等账本与-retry-after-解耦)。传入 `serverId` 时务必使用 `argsJsonB64`：

```bash
B64=$(printf '{"requestId":"pl-list-001","serverId":"plugin:<PLUGIN_ID>","accountRef":"<ACCOUNT_REF>","page":1,"limit":20}' | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method invoke --arg list_user_playlists --extra argsJsonB64:s:"$B64"
```

- **18 项插件/播放/Scrobble 测试工具**（13 项 `plugin.*` + `scrobble.{status,flush,outbox.clear}` + `runtime.playback.scrobble_e2e` + `playback.control`）外加 `source.activate`、`diagnostics.snapshot` 与 **2 项动态封面测试工具**（共 **28 项内置工具**）：插件工具详细参数、离线契约 CLI、63+2 钩子矩阵与工作流见 [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) 与 [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md)。
- **2 项动态封面测试工具**（均严格要求 `ui_act` + `diagnostics` 双 scope，不改动用户设置页 UI）：
  - `artwork.animated.clear_cache`：可选 `resetFaultPolicy`（`bool`，默认 `false`）；按序释放 `videoPool` 解码器（守卫 C7 零泄漏）、清空 `liveHandoff`/`playerHandoff`、`resolver`（含 `warmCache`）与 `diskCache`，返回 `freedBytes`/`bytesBefore`/`bytesAfter` 与各层清理状态。
  - `artwork.animated.fault_inject`：可选 `reset`（`bool`，默认 `false`）、`metadataDelayMs`（`0..15000`）、`videoOpenDelayMs`（`0..15000`）、`failNextVideoLoads`（`0..10`）与 `ttlMs`（`1..60000`，默认 `30000`，硬上限 `60s` 自动过期）；无参调用返回当前策略快照，且注册 `sessionManager.addRevocationListener` 在会话撤销/过期时自动归零。

### 4.1 关键 UI 目标与易混点速查

> [!NOTE]
> **易混目标区分**：`player.lyrics.controls_sheet` 是**歌词设置弹层**（含时间偏移、景深模糊、常亮、重抓与“分享歌词”入口按钮 `player.lyrics.share_button`）；而 `player.menu.share_lyrics` 是播放器/歌词「更多」菜单中**直接打开分享歌词卡片弹层（`player.lyrics.share.sheet`）的菜单项**。

| 区域 | 规范 `targetId` | 说明与保护策略 |
| :--- | :--- | :--- |
| **首页与详情页** | `home.hero.card`、`home.section.item`、`library.albums.item`（网格/列表专辑卡片，走真实 Zoom 锚点展开）、`library.album.detail`（兼容别名 `album.detail`；视口外专辑自动经 `library.albums` 有序索引 `scrollToItem` 或 Paging3 渐进扫描滚入安全视口并等待帧就绪后走真实 Zoom 点击，在 `goto` 与 `inspect library.album.detail` 上报 `albumZoomUsed`）、`library.album.detail.{back,share,more,play,shuffle,artist,track,track_more}`、`library.playlist.detail.{play,shuffle}` | 首页与专辑卡片走真实点击/Zoom 导航；专辑详情上报吸顶遥测（`albumDetailFirstVisibleIndex`、`albumDetailTopBarPinned`、`stickyPinned`）；`track`/`track_more` 支持 `songId`/`trackId`/`title`/`index` 自动滚入可视区后点击 |
| **引导与音源管理** | `onboarding.{root,local_folder,import_plugin,add_plugin_instance,restore_backup,saved_source,plugin_import.file,plugin_import.url}`、`servers.manage.{list,add_source,source_row,switch_source,shares}`、`servers.quick_switcher.{trigger,panel,item}`、`servers.shares.{sheet,refresh,item,copy,send,delete}`、`servers.plugin.{section,add_instance,item,detail.*}` | `servers.quick_switcher.item` 暴露于 `/v1/visible`（支持 `entryId`/`serverId`/`title`）；`servers.manage.switch_source` 自动 `scrollToItem` 定位后再切源；鉴权/凭据/删除/卸载/迁移操作标记 `protectedFromMutation = true` |
| **播放页与歌词** | `player.collapse`（或 `act player --extra action:s:dismiss`）、`player.{play_pause,previous,next,seek_bar,favorite,more,signal_path,toolbox,lyrics_button,queue_button}`、`player.subview.header.{current,more}`（兼容旧别名 `player.queue.current`、`player.lyrics.more`）、`mini_player.{root,artwork,play_pause,next}`、`player.lyrics.{canvas,toggle_translation,toggle_romanization,controls_sheet,offset_minus,offset_value,offset_plus,blur_toggle,keep_screen_on_toggle,refetch,share_button,controls_close}`、`player.lyrics.share.{sheet,close,selector,line,theme,toggle_translation,save_gallery,system_send,status}` | `player.collapse` / `player` `dismiss` 走真实收起过渡动效；歌词专注模式 5 秒自动隐藏底栏后执行 `act` 会自动唤醒底栏控件再点击；`toggle_translation`/`toggle_romanization` 支持 `read`/`click`/`toggle`/`enable`/`disable` 并同步 `/v1/state`；分享弹层支持 `dismiss`（`back`/`button`） |
| **全局视口、队列、菜单与设置** | `ui.viewport`（全局连续手势目标，支持 `read`/`drag`/`edge_back`；`drag` 同样支持 `library.album.detail`/`player`/`player.controls`，归一化参数 `startXFrac`/`startYFrac`/`endXFrac`/`endYFrac` `[0..1]`、`durationMs` `[30..3000]`、`holdMs` `[0..1500]`、`releaseMode` `up\|cancel`、`delayBeforeMs` `[0..5000]`、`settle`；`edge_back` 经 `ComponentActivity.onBackPressedDispatcher` 以 120Hz 驱动 Android 14+ 预测性返回，参数 `edge` `left\|right`、`startYFrac` `[0..1]`、`peakProgress` `(0..1]`、`durationMs`/`holdMs`/`delayBeforeMs`/`settle`、`releaseMode` `commit\|cancel`）、`player.queue.{shuffle,repeat,autoplay,history,item}`、`player.menu.{lyrics_controls,share_lyrics,media_info,goto_album,goto_artist,add_to_playlist,cache,favorite,share}`、`library.playlist.track.more.*`、`player.signal_path.*`、`player.toolbox.*`、`settings.{about.licenses,licenses*,appearance.theme_mode,appearance.animated_artwork_*,personalization.artist_page_style,personalization.play_pause_fade*,audio.usb_*,playback.scrobble_history_sync,storage.encrypted_segment_cache_*,system.export_plugin_logs,system.background_keepalive}`、`library.{row.*,edit,starred.tab,downloads.*}`、`tab.{home,library,search}` | `drag` 与 `edge_back` 均强校验 `ui_act` 与非敏感屏（敏感屏返回 `sensitive_screen_active` 且 0 派发）；`edge_back` 另带根页防退出守卫（无应用内返回消费者时拒绝派发，不将应用切后台），因 Android 14–17 系统边缘返回由 `InputDispatcher` 拦截，应用内 `drag(startXFrac=0.01)` 无法触发系统侧滑返回，验证边缘返回应使用 `action:s:edge_back`；`settings.appearance.theme_mode` 已补齐 `settings.appearance -> settings.appearance.theme_mode` 图边，支持跨页直接 `set_option`（`dark\|light\|system\|oled_black`）并在 `inspect` 暴露 `themeMode`/`isDarkTheme`；实况着色器/歌词页切勿依赖 `uiautomator dump`，一律优先使用 `/v1/visible` + `/v1/state`；`usb_device_picker` 与 `animated_artwork_external_url` 标记 `protectedFromMutation = true` |

---

## 5. 诊断采集工作流（`trace`、`shots`、`video`）

诊断采集按需开启，空闲时保持零开销（`DiagnosticsGate`）。14 项内置诊断数据源、单源直读快照与 ZIP 归档结构详见 [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md#7-诊断门控14-项内置诊断源直读快照与-zip-归档结构)。

> [!IMPORTANT]
> **转场动效 / 共享元素 / 预测性返回验证铁律**：验证页面展开与收起动画、共享元素形变（shared-element morph / Mochi card-expand）或系统预测性返回（predictive back）时，**必须走真实用户交互路径**（通过 `act` 点击可见入口行与返回按钮，或使用 `act --arg ui.viewport --extra action:s:drag` / `action:s:edge_back`；注意在 Android 14–17 上应使用 `action:s:edge_back` 验证预测性边缘返回提交与取消回弹，而非 `drag(startXFrac=0.01)`；`goto library.downloads` 在资料库行可见时亦优先走真实 `library.row.downloads` 点击以触发 `mochiCardExpandRegistry` 锚点捕获，而非直接跳过转场）。`goto` 主要用于静态落地页巡检、滚动状态定位或准备前置页面状态；实时着色器/歌词页不建议依赖 `uiautomator dump`。
>
> **采集增强说明**：`capture:trace|shots|video` 同时支持 `goto` 与任意 `act`（含 `drag` 与 `edge_back`）命令并在 `steps.jsonl` 中记录 `preRollMs`/`postRollMs`；单次 `trace` 模式通过 `FrameTimingDiagnosticSource` 挂接/排空栅栏、`waitForSettled` 前 2 帧启动屏障与 `runStartedAtRelativeMs = 0` 步骤窗口对齐，与 `video` 模式一致稳定产出 `timedFrameCount > 0` 与非空 `actionMetrics`；`summary.json` 统一上报有效执行期帧率与掉帧指标（`timedFrameCount`、`missedVsyncFrames`、`telemetryDroppedFrames`、`uiDroppedFrames = missedVsyncFrames + telemetryDroppedFrames`、`p50FrameMs`、`p95FrameMs`、`p99FrameMs`、`maxFrameMs`、`maxFrameIntervalMs`），并将 `prepare -> start` 准备期噪音隔离到 `preSessionMetrics`（不混入顶层 `jankyFrameCount` 与 `jank_burst_suspect`），同时提供 `preRollMetrics`/`actionMetrics`/`postRollMetrics` 分阶段指标；`shots` 模式额外单独统计宿主截图等待期（`hostWaitDurationMs`、`hostWaitDroppedFrames`、`hostWaitGapEvents`）；`logs.jsonl` 以原生 JSON 对象输出 `snapshot` 字段（不再双重转义）；`video` 模式在 `manifest.json` 中显式声明主视频路径 `videoFile: "screen.mp4"` 与 `videoIndexFile: "video-index.jsonl"`。

| 模式 | 所需权限范围 | 摘要说明 |
| :--- | :--- | :--- |
| `off` | 无 | 默认模式。普通导航，无任何诊断开销。 |
| `trace` | `diagnostics`（导航需 `ui_read_nav`，`act` 需 `ui_act`） | 时钟锚点、`steps.jsonl`、增量编码的 `frames.jsonl`、脱敏 `logs.jsonl` 与 `summary.json`。 |
| `shots` | `screenshots`（导航需 `ui_read_nav`，`act` 需 `ui_act`） | `trace` + 经由 `/v1/shots/<requestId>/<node>` 流式回传的检查点同步 PNG 截图。 |
| `video` | `screenrecord`（导航需 `ui_read_nav`，`act` 需 `ui_act`） | `trace` + 经由 `/v1/recording/<id>` 上传为 `screen.mp4`（`manifest.json.videoFile = "screen.mp4"`）并在 `video-index.jsonl` 中建立索引的 `screenrecord` MP4（支持 `--extra syncMarker:s:true` 120Hz 角落标记自动对齐）。进入敏感页面时自动中止并丢弃视频（`videoFile = null`）。 |

### 按源选择性采集示例

在 `prepare` 或 `goto` 中传入 `--extra sources:s:<csv>`，仅激活指定的 `DiagnosticsSource`（其余无关门控位保持为 `0`）：

```bash
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method goto \
  --arg player.controls \
  --extra capture:s:trace \
  --extra sources:s:perf.runtime,playback.core \
  --extra requestId:s:trace-perf-playback-001
```

### A. `trace` 采集（单次 `goto`/`act` + 拉取 ZIP）

```bash
REQ_ID="trace-lib-001"
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method goto --arg library.header.title --extra stickyState:s:after \
  --extra capture:s:trace --extra preRollMs:s:100 --extra postRollMs:s:150 --extra requestId:s:"$REQ_ID"
adb -s "$SERIAL" exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > "${REQ_ID}.zip"
```

### B. `shots` 采集（`prepare` -> `ready` -> 上传循环 + `start` -> 拉取 ZIP）

```bash
REQ_ID="shots-lib-001"
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method prepare --arg library.header.title --extra capture:s:shots --extra stickyState:s:after --extra requestId:s:"$REQ_ID"
adb -s "$SERIAL" shell content read --uri "content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID"
(
  while NODE=$(adb -s "$SERIAL" shell content read --uri "content://com.amplayer.navidrome.debug/v1/next-shot/$REQ_ID" | tr -d '\r\n') && [ -n "$NODE" ] && [ "$NODE" != "done" ]; do
    adb -s "$SERIAL" shell "screencap -p | content write --uri content://com.amplayer.navidrome.debug/v1/shots/$REQ_ID/$NODE"
  done
) &
SHOT_LOOP_PID=$!
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug --method start --arg "$REQ_ID"
wait "$SHOT_LOOP_PID"
adb -s "$SERIAL" exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > "${REQ_ID}.zip"
```

### C. `video` 采集（`prepare` -> `ready` -> `screenrecord` + `/v1/done` + `SIGINT` + `/v1/recording` -> 拉取 ZIP）

> **隐私警告（`screenrecord` 权限范围）**：`screenrecord` 会录制整个可见 Android 屏幕，务必保留 `trap` 发送 `SIGINT` 并清理临时目录。
>
> **Windows PowerShell 注意事项**：在 PowerShell 中向 `adb -s $SERIAL shell` 传入多行设备端 sh 脚本时，**务必使用单引号 here-string `@' ... '@`**（不要用双引号 `@" ... "@`），防止 PowerShell 提前展开设备端变量（如 `$d`、`$rec`、`$$`、`$sp`、`$DONE_LINE`），并通过 `$script.Replace('__REQ_ID__', $REQ_ID)` 注入请求 ID；同时将 `\r\n` 规范为 `\n` 后再传给 `adb shell`。ZIP 内主录屏路径统一为根目录 **`screen.mp4`**（同步记录于 `manifest.json.videoFile`）。
>
> **录制按钮点击 / 关闭转场（`act` 会话）**：通过 `prepare` + `start` 录制按钮点击或返回动效（如 `library.album.detail.back`、`player.collapse`）时，需传入 `--extra method:s:act --extra action:s:click`（或直接传 `--extra action:s:click`，要求会话具备 `ui_act` 与 `screenrecord` 权限）；未传 `method:s:act` 与 `action` 时 `prepare` 默认执行 `goto`：
> ```bash
> adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
>   --method prepare --arg library.album.detail.back --extra capture:s:video \
>   --extra method:s:act --extra action:s:click --extra preRollMs:s:300 --extra postRollMs:s:500 \
>   --extra syncMarker:s:true --extra requestId:s:"video-album-back-001"
> ```

```bash
REQ_ID="video-lib-001"
adb -s "$SERIAL" shell content call --uri content://com.amplayer.navidrome.debug \
  --method prepare --arg library.header.title --extra capture:s:video --extra stickyState:s:after \
  --extra preRollMs:s:300 --extra postRollMs:s:500 --extra syncMarker:s:true --extra requestId:s:"$REQ_ID"
adb -s "$SERIAL" shell content read --uri "content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID"
adb -s "$SERIAL" shell '
  REQ_ID="'"$REQ_ID"'"
  d="/data/local/tmp/weilox_vid_${REQ_ID}_$$"; mkdir -p "$d"; rec=""
  trap '\''kill -INT "$rec" 2>/dev/null; wait "$rec" 2>/dev/null; rm -rf "$d"'\'' EXIT INT TERM HUP
  screenrecord --time-limit 60 "$d/screen.mp4" & rec=$!
  content call --uri content://com.amplayer.navidrome.debug --method start --arg "$REQ_ID" & sp=$!
  DONE_LINE=$(content read --uri "content://com.amplayer.navidrome.debug/v1/done/$REQ_ID" | tr -d "\r\n")
  kill -INT "$rec" 2>/dev/null; wait "$rec" 2>/dev/null; rec=""; wait "$sp"
  [ "$DONE_LINE" = "done" ] && [ -s "$d/screen.mp4" ] && content write --uri "content://com.amplayer.navidrome.debug/v1/recording/$REQ_ID" < "$d/screen.mp4"
'
adb -s "$SERIAL" exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > "${REQ_ID}.zip"
```

> [!WARNING]
> **区分两套时钟（防读取 `screen.mp4` 越界）**：`steps.jsonl` 记录的是**会话相对时钟**（`tStartMs` / `tEndMs` 包含 `prepare -> start` 准备间隙，常见 `2500–3800ms`），而 `screen.mp4` 往往仅覆盖执行期（常见总时长 `1.5–2.5s`）；`video-index.jsonl` 才是**视频内 PTS 时钟**。解析、抽帧或读取 `screen.mp4` 前，务必先确认录制落盘完整，并以 `video-index.jsonl` 的 `summary.durationMs` 及步骤 `frameRange.startPtsMs` / `endPtsMs` 计算时间窗（保证 `0 <= StartTime < durationMs`、`EndTime <= durationMs` 且留 `100–200ms` 余量；严禁直接套用 `steps.jsonl` 的 `tStartMs`/`tEndMs`，避免越界导致 `HTTP 400 INVALID_MEDIA / 2011`）。总时长 `< 5s` 的短视频优先直接从 `0ms` 起读。

---

## 6. 可选回环 MCP 适配器

WeiloX 内置可选、零外部依赖的回环 MCP Streamable HTTP 适配器（`LoopbackMcpServer`），严格仅绑定于 `localhost` 的临时端口（绝不绑定 `0.0.0.0`）。安全守卫（DNS 重绑定防护、CSRF 防护、恒定时间 Bearer 鉴权、帧与并发上限、即时销毁）详见 [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md#8-回环-mcp-安全守卫与生命周期销毁)。

### 启用与端口转发

1. 打开 **设置 -> 系统 -> ADB 测试会话**，启动活跃会话，并开启 **MCP 回环桥接**（`mcp_loopback`，默认始终关闭且永不可预授权）。
2. 从 **回环 MCP 桥接** 卡片中复制端口转发命令与内存态 Bearer Token：

```bash
adb -s <SERIAL> forward tcp:<PORT> tcp:<PORT>
```

### MCP Streamable HTTP 协议（`POST http://localhost:<PORT>/mcp`）

所有请求须携带 `Host: localhost:<PORT>` 与 `Authorization: Bearer <TOKEN>`：
- **`initialize`**（`protocolVersion: 2025-03-26`）-> **`notifications/initialized`**（HTTP `202`）-> **`tools/list`**（按 Scope 过滤枚举全部 28 项内置工具 + `get_state`/`list_targets`/`plan_navigation`/`goto_target`）-> **`tools/call`**（经 `SelfElevationGuard` 分发至共享 `@Singleton` 分发器）。

```bash
# 示例：初始化 + 发现工具 + 调用工具
curl -sS -X POST "http://localhost:${PORT}/mcp" -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}'
curl -sS -X POST "http://localhost:${PORT}/mcp" -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
curl -sS -X POST "http://localhost:${PORT}/mcp" -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_sources","arguments":{"requestId":"mcp-sources-001"}}}'
```

---

### 备份 v6 与已装插件原包流式通道（绕开系统 SAF）

> 注意：含 `&` 的 URI 必须使用双层引号（如 `"'content://...&...'"`）。

| 端点 | 模式 | 权限门控 | 说明 |
| :--- | :-: | :--- | :--- |
| `.debug/v1/backup/export?sections=<csv>&include_local_scripts=true\|false` | `r` | `diagnostics` | 流式导出**强制零明文凭据** Backup v6 JSON（自动剥离密码/API Key/Cookie/Token/`userVariables`/`env.storage`；`sections` 支持 `all`/`appearance_and_prefs`/`audio_and_hifi`/`local_folders`/`plugins`）。 |
| `.plugins/v1/plugins/export?packageId=<id>`（亦支持 `.debug`） | `r` | `plugin_install` 或 `plugin_test_read` | 流式导出已装插件当前版本原包（`.wlxplugin`/`.zip`/`.js`），零路径穿越、不读 `secrets/`。 |
| `.debug/v1/backup/import?sections=<csv>&confirm=OVERWRITE_DEVICE_DATA&confirm_token=<token>&requestId=<id>` | `w` | `ui_act` + `plugin_install` + 前台解锁 + 一次性 `confirm_token` | 受控按分类流式恢复 Backup v6（默认与预授权会话一律拒绝）；完成后经 `/v1/backup/import/result?requestId=<id>` 读回执。 |

```bash
adb -s "$SERIAL" exec-out "content read --uri 'content://com.amplayer.navidrome.debug/v1/backup/export?sections=all&include_local_scripts=true'" > WeiloX_backup_v6.json
adb -s "$SERIAL" exec-out "content read --uri 'content://com.amplayer.navidrome.plugins/v1/plugins/export?packageId=weilox.navidrome'" > weilox.navidrome.wlxplugin
```
