# WeiloX ADB 自动化指南（日常使用与命令速查）

> **ADB 自动化文档套件（按用途查阅）**
> - **日常使用与命令速查（本文）**：设备连接、会话生命周期、`goto`/`act`/`wait`/`assert`/`invoke`、插件热重载、诊断采集（`trace`/`shots`/`video`）与回环 MCP 命令示例。
> - **新增功能协同适配**：[ADB_AUTOMATION_ADAPTATION.md](./ADB_AUTOMATION_ADAPTATION.md) — 强制执行的自动化与插件协同适配指南（`@IntoSet` 贡献者、滚动容器、弹层、状态可观测性、诊断与跨源对齐）。
> - **维护 `:core:automation` 与安全模型**：[ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md) — 引擎内部架构、UID `2000` 与预授权、12 项权限范围、5 类中断语义、`SelfElevationGuard`、幂等账本、12 项诊断源与 ZIP 归档结构。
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
| `/v1/state` | `ui_read_nav` | 上报会话状态、生命周期标志、导航/采集/变更状态、`currentRoute`、`activeServerId`、`playbackState`、16 项播放/歌词/弹层实时字段与宿主 `extras`（含 `serverKind`、`installedPluginCount`、`queueSize`、`offlineMode`、`uiRevision`、`artistPageStyle`、`activeOverlay`、`updateDialogKind`、`animatedArtworkOwner`/`State`/`ActiveDecoders`、`usbAudio*` 与 `scrobble*` 状态）。 |
| `/v1/requests` | 活跃会话 + 任意范围 | 列出近期追踪的自动化请求（可选 `?limit=<n>`）。 |
| `/v1/result/<id>` | 活跃会话 + 任意范围 | 返回 `<id>` 的已完成 JSON 结果（可选 `?waitMs=<ms>`）。进行中返回 `202`（`result_not_ready`），不存在返回 `404`（`request_not_found`）。 |
| `/v1/diagnostics/sources` | `diagnostics` | 返回 `activeGateMask` 与所有已注册 `@IntoSet DiagnosticsSource` 的元数据。 |
| `/v1/ready/<requestId>` | `diagnostics`、`screenshots` 或 `screenrecord` | 纯文本 LF 就绪状态检查（`ready\n` 或 `not_ready:<reason>\n`）。 |
| `/v1/next-shot/<requestId>` | `screenshots` | 阻塞式纯文本 LF 检查点事件流：每需一次截图输出 `<node>\n`，结束时输出 `done\n`。 |
| `/v1/done/<id>` | `screenrecord` | 面向 `video` 模式的阻塞式纯文本 LF 完成信号（`done\n` 或 `aborted:<reason>\n`）。 |
| `/v1/artifacts/<requestId>` | `diagnostics`、`screenshots` 或 `screenrecord` | 通过 Provider 管道流式输出已落定的二进制 ZIP（`application/zip`）（`adb -s <SERIAL> exec-out ... > diag.zip`）。 |
| `/v1/shots/<requestId>/<node>`（`content write`，`w`） | `screenshots` | 接收对应正整数 `<node>` 的原始 PNG 截图流（`screencap -p`）。 |
| `/v1/recording/<id>`（`content write`，`w`） | `screenrecord` | 一次性二进制 MP4 上传流（`<= 100 MiB`；绝不接受本地文件路径）。 |
| `/v1/targets` | `ui_read_nav` | 列出规范 UI 目标及其当前可达性（不可达时返回 `unreachableReason`），支持 `?q=<filter>&cursor=<c>&limit=<n>`，涵盖首页/资料库/搜索/设置/开源许可/播放页/迷你播放器/队列/歌词与 `LyricsControlsSheet`/信号路径/工具箱/本地优先引导/音源管理与多实例插件详情。 |
| `/v1/targets/<targetId>` | `ui_read_nav` | 返回单个目标的完整参数规范、支持的动作以及实时可用状态（含 `unreachableReason` 与 `activeOverlay`）。 |
| `/v1/visible` | `ui_read_nav` | 返回当前可见目标（含 `home`/`search`/`library`/弹层内元素）与已打开的上下文菜单项，附带 `boundsDp`、`occluded`（弹层覆盖时底层标为 `true`）、`activeOverlay`、`entryId`、`occurrence` 与 `menuOwner`。 |
| `/v1/children/<parentId>` | `ui_read_nav` | 动态子项的分页只读列表（含 `totalCount`、`cachedCount`、`isPartial` 远端未全量加载提示），支持 `plugin.library.section(.item)`、`library.{playlists,playlist.track,albums,artists,songs}`、`player.queue.item`（含 `index`/`isCurrent`）与 `settings.licenses`。 |
| `/v1/actions` | `ui_read_nav` | 返回内置 `AutomationTargetType` 默认动作集及已注册的 `@IntoSet AutomationActionAdapter`。 |
| `/v1/tools` | 活跃会话 + 任意范围 | 列出自描述业务工具（`id`、`description`、`parametersSchema`、`returnSchema`、`requiredScopes`、`sideEffectLevel`、`sourcePluginId`）。 |

### `call` 方法（`content call --uri content://com.amplayer.navidrome.debug --method <method>`）

| 方法 | 所需权限范围 / 门控 | 参数与行为说明 |
| :--- | :--- | :--- |
| `session_status` | Shell UID `2000` | 返回脱敏后的 `AdbSessionStatusSnapshot`（即使当前无活跃会话也可调用）。 |
| `start_session` | 已开启预授权 + 已解锁 + 前台 | 可选 `--extra durationMin:s:<N>` 与 `--extra scopes:s:<csv>`（必须是预授权范围的子集）。 |
| `renew_session` | 活跃会话 + 预授权 + `allowAutoRenew` + 已解锁 + 前台 | 可选 `--extra durationMin:s:<N>`。采用**累加 TTL 语义**（例如剩余 18m 时续期 30m，总剩余时长变为 48m，受单次/总上限约束）。 |
| `stop_session` | Shell UID `2000` | 可选 `--arg <reason>` 或 `--extra reason:s:<text>`。结束当前活跃会话，但保留预授权配置。 |
| `act` | `ui_act`（+ 扩展/采集所需范围） | 对可见、未被遮挡且非受保护的目标分发 `click`、`long_click`、`toggle`/`enable`/`disable`（等待异步 DataStore 提交后返回真实 `checked`）、`set_option`（幂等选项设置，如 `ios26`/`ios27`、`theme_mode`）、`set_slider`（`0.0..1.0` 或 `positionMs`）、`input_text`（支持 `submit:s:true`）、`submit`、`scroll`（支持 `direction` + `distanceDp`）、`dismiss`（支持 `mode:s:scrim\|back\|button`）与 `back`；亦支持直接附加 `capture:s:trace\|shots\|video`、`preRollMs`、`postRollMs` 进行单步诊断采集。所有 `call` 方法均支持 `--extra argsJsonB64:s:<base64>` 传入含冒号（如 `plugin:<id>`）的结构化 JSON 参数。 |
| `plan` | `ui_read_nav` | 计算到达 `--arg <targetId>` 的确定性正常路径步骤序列，不修改 UI 状态。 |
| `goto` | `ui_read_nav`（若开启采集则需对应采集范围） | 按规划的正常路径导航至 `--arg <targetId>` 并等待稳定（`actionExecuted = false`）。支持 `align`、`offsetDp`、`stickyState`、`entryId`、`occurrence` 及单次诊断附加参数（`diagnose`、`capture`、`syncMarker`、`checkpoints`、`preRollMs`、`postRollMs`、`requestId`）。 |
| `prepare` | 对应采集范围（若指定目标还需 `ui_read_nav`） | 准备诊断采集会话（`--extra capture:s:trace\|shots\|video`，可选 `sources`、`checkpoints`、`preRollMs`、`postRollMs`、`syncMarker`、`requestId`）。 |
| `start` | 已准备好的活跃会话 | 执行已准备好的诊断会话（`--arg <requestId>`），提交 ZIP 归档包并返回 `summary` 与 `artifactUri`。 |
| `wait` | `ui_read_nav` | 在 `timeoutMs` 内轮询，直至 `--arg <targetId>` 满足 `condition`（`visible`、`gone`、`enabled`、`settled`、`page`、`menu_open`、`menu_closed`、`checked`、`selected`）。 |
| `assert` | `ui_read_nav` | 校验 `--arg <targetId>` 的属性预期（`visible`、`enabled`、`checked`、`selected`、`occluded`、`settled`、`label`、`page`、`menuOwner`、`entryId`、`stickyPinned`）。 |
| `invoke` | 工具的 `requiredScopes`（+ 逐账号 / `allowedPluginTestIds` 授权） | 调用宿主审计的业务工具（`--arg <toolId>`、`--extra requestId:s:<id>` 及工具参数）。在 ADB 与回环 MCP 上以完全一致的方式支持全部 6 项歌单工具与 12 项 `plugin.*` 工具。 |
| `cancel` | 活跃会话 | 取消在途请求（`--arg <requestId>`，可选 `reason`）。保留已提交的变更与待用户确认的弹窗。 |

### 插件开发端点（`content://com.amplayer.navidrome.plugins`，`${applicationId}.plugins`）

需要 Shell UID `2000`、活跃会话与 `plugin_install` 权限范围。完整的 Bash/zsh 与 Windows CMD 二进制管道示例、JSON Schema、热重载规则与安全触发条件详见 [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](./PLUGIN_DEVELOPMENT_GUIDE.en.md)。

| 端点 | 模式 | 行为说明 |
| :--- | :--- | :--- |
| `/v1/preview/<requestId>` | `w`（`content write`） | 流式写入 `.js`（`<= 2 MiB`）或 `.zip`/`.wlxplugin`（`<= 4.25 MiB`）执行预检而不安装。 |
| `/v1/install/<requestId>` | `w`（`content write`） | 流式写入二进制插件载荷；`contentSha256` 一致时短路返回 `unchanged`，白名单插件未触发安全规则时自动热更新，否则弹出本地人工确认框。 |
| `/v1/preview/<requestId>/result` | `r`（`content read`） | 等待上传完成并返回脱敏后的 `schemaVersion: 1` JSON 结果。 |
| `/v1/install/<requestId>/result` | `r`（`content read`） | 等待上传完成并返回脱敏后的 `schemaVersion: 1` JSON 结果（纯只读，绝不重复安装）。 |

---

## 2. 可直接复制的 USB 与无线 `adb` 命令

始终显式传入 `-s <SERIAL>`（当本机可能连接多台真机或模拟器时，切勿运行裸 `adb`）。

```bash
# 1. 查看已连接设备的序列号（USB 或无线）
adb devices -l

# 可选：无线调试配对与连接
adb pair <DEVICE_IP>:<PAIR_PORT>
adb connect <DEVICE_IP>:<DEBUG_PORT>

# 2. 检查能力清单与会话/预授权状态（无活跃会话时同样可用）
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/capabilities
adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method session_status

# 2b. 自动启动、续期与停止预授权会话（需设备已解锁且 WeiloX 在前台）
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

# 2c. 流式推送版本化插件包（<id>-v<version>.wlxplugin / .zip / .js）预览或热重载安装（需活跃会话 + plugin_install）
cat my-plugin-v1.0.0.wlxplugin | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/install/req-plugin-001"
adb -s <SERIAL> shell content read \
  --uri content://com.amplayer.navidrome.plugins/v1/install/req-plugin-001/result

# 3. 读取宿主与生命周期状态（需活跃会话且含 ui_read_nav）
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/state

# 4. 列出已注册的诊断数据源（需 diagnostics）
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/diagnostics/sources

# 5. 列出已追踪的请求并获取指定请求结果
# 注意：adb shell 外层引号会被宿主 shell 剥离，URI 含 `&` 时必须双层引用（"'content://...?a=1&b=2'"），否则设备端 /system/bin/sh 会将 `&` 截断为后台命令！
adb -s <SERIAL> shell content read --uri "'content://com.amplayer.navidrome.debug/v1/requests?limit=20'"
adb -s <SERIAL> shell content read --uri "'content://com.amplayer.navidrome.debug/v1/result/<REQUEST_ID>?waitMs=2000'"

# 6. 发现 UI 目标、默认动作、业务工具、当前可见元素与动态子项
adb -s <SERIAL> shell content read --uri "'content://com.amplayer.navidrome.debug/v1/targets?q=playlist&limit=20'"
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/targets/library.playlist.track.more.cache
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/actions
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/tools
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/visible
adb -s <SERIAL> shell content read --uri "'content://com.amplayer.navidrome.debug/v1/children/library.playlist.track?playlistId=<PLAYLIST_ID>&limit=50'"

# 7. 对规范 UI 目标执行路径规划（plan）、导航（goto）、等待（wait）与断言（assert）（需 ui_read_nav）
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

# 8. 分发 UI 动作（需 ui_act；仅限非受保护目标）
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method act \
  --arg settings.gestures.predictive_back \
  --extra action:s:click \
  --extra requestId:s:req-001

# 9. 取消在途请求
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method cancel \
  --arg req-001 \
  --extra reason:s:user_abort

# 10. 可选：为 localhost MCP 桥接建立本地回环端口转发（严禁暴露至 0.0.0.0）
adb -s <SERIAL> forward tcp:<LOCAL_PORT> tcp:<DEVICE_LOCALHOST_PORT>
```

---

## 3. 宿主审计的代理歌单工具（`--method invoke`，Local-First + 多实例插件）

可通过 `/v1/tools` 发现全部六项歌单工具及其参数 Schema。`AppAgentPlaylistBackend` 原生遵循 **Local-First 纯宿主壳**模型，同时支持**本地文件夹曲库歌单**（`sourceKind = "local_folder"`，直连 `LibraryRepository`）与**已启用的一级插件实例**（`sourceKind = "plugin"`，`serverId = "plugin:<packageId>"` 或多实例 `"plugin:<packageId>@<instanceId>"`），不再假定存在内置 Subsonic 服务器。按 `(serverId, accountRef)` 维度的内存态授权、幂等账本（`adb_mutation_ledger.json`）与 `Retry-After` 冷却规则详见 [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md#6-歌单工具授权幂等账本与-retry-after-解耦)。

> [!IMPORTANT]
> **冒号参数与 `argsJsonB64` 规范**：Android `adb shell content call --extra key:s:value` 按冒号分割绑定，直接传 `--extra serverId:s:plugin:<id>` 会触发 `[ERROR] Binding not well formed`。凡参数值含冒号（如 `plugin:<id>` 或 `plugin:<pkg>@<inst>`），**务必**将 JSON 对象做 Base64（标准或 URL-safe 均可）编码后经 `--extra argsJsonB64:s:<base64>` 传入；显式 `--extra` 优先级高于 `argsJsonB64`。

```bash
SERIAL="<DEVICE_IP>:<DEBUG_PORT>"
SERVER_ID="plugin:<PLUGIN_ID>"
ACCOUNT_REF="<ACCOUNT_REF>"

# 0. 发现工具 Schema
adb -s "$SERIAL" shell content read --uri content://com.amplayer.navidrome.debug/v1/tools

# 1. list_sources（需 playlist_read）
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg list_sources \
  --extra requestId:s:pl-sources-001

# 2. search_catalog（使用 argsJsonB64 传入含冒号的 serverId）
ARGS_B64=$(printf '{"requestId":"pl-search-001","serverId":"%s","accountRef":"%s","query":"Nocturne","page":1,"limit":10}' "$SERVER_ID" "$ACCOUNT_REF" | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg search_catalog \
  --extra argsJsonB64:s:"$ARGS_B64"

# 3. list_user_playlists（需 playlist_read + 逐账号读取授权）
ARGS_B64=$(printf '{"requestId":"pl-list-001","serverId":"%s","accountRef":"%s","page":1,"limit":20}' "$SERVER_ID" "$ACCOUNT_REF" | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg list_user_playlists \
  --extra argsJsonB64:s:"$ARGS_B64"

# 4. get_playlist_tracks（需 playlist_read + 逐账号读取授权）
ARGS_B64=$(printf '{"requestId":"pl-tracks-001","serverId":"%s","accountRef":"%s","playlistId":"<PLAYLIST_ID>","page":1,"limit":50}' "$SERVER_ID" "$ACCOUNT_REF" | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg get_playlist_tracks \
  --extra argsJsonB64:s:"$ARGS_B64"

# 5. create_playlist（需 playlist_write + 逐账号写入授权；songIds 必须来自当前会话缓存）
ARGS_B64=$(printf '{"requestId":"pl-create-001","serverId":"%s","accountRef":"%s","name":"Late Night Mix","songIds":"<SONG_ID_1>,<SONG_ID_2>","openAfterWrite":true,"allowServerSwitch":false}' "$SERVER_ID" "$ACCOUNT_REF" | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg create_playlist \
  --extra argsJsonB64:s:"$ARGS_B64"

# 6. modify_playlist_tracks（需 playlist_write + 逐账号写入授权）
ARGS_B64=$(printf '{"requestId":"pl-modify-001","serverId":"%s","accountRef":"%s","playlistId":"<PLAYLIST_ID>","addSongIds":"<SONG_ID_3>","removeSongIds":"<SONG_ID_1>","openAfterWrite":false}' "$SERVER_ID" "$ACCOUNT_REF" | base64 | tr -d '\n')
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method invoke \
  --arg modify_playlist_tracks \
  --extra argsJsonB64:s:"$ARGS_B64"
```

---

## 4. 宿主审计的插件测试工具（`plugin.*`）

`:core:automation` 注册了 **12 项宿主审计的 `plugin.*` 工具**（`plugin.list`、`plugin.inspect`、`plugin.capabilities`、`plugin.test.catalog`、`plugin.test.schema`、`plugin.logs`、`plugin.test.run`、`plugin.test.suite`、`plugin.test.status`、`plugin.test.result`、`plugin.test.cancel`、`plugin.test.report`），并通过 `/v1/tools`、ADB `--method invoke` 与回环 MCP 以完全一致的方式暴露。全部 12 项工具均需 `plugin_test_read`（预授权模式下严格限定于 `allowedPluginTestIds`）；真实播放端到端验证（`runtime.playback.e2e`）还需额外手动授予 `plugin_test_playback`。

日常离线/真机测试命令见 [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md)；全量 63 项一级钩子 + 2 项 LX 动作（共 65 项）测试矩阵与 Schema 见 [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md)。

### 4.1 引导、音源管理、分享与多实例插件常用目标速查（`ServersAndOnboardingAutomation`）

| 区域 | 代表规范 `targetId` | 说明与保护策略 |
| :--- | :--- | :--- |
| **本地优先引导** | `onboarding.root`、`onboarding.local_folder`、`onboarding.import_plugin`、`onboarding.add_plugin_instance`、`onboarding.restore_backup`、`onboarding.saved_source`、`onboarding.plugin_import.{file,url}` | 零插件冷启即可走本地文件夹或按需导入插件/恢复 Backup v6 |
| **音源管理与迁移** | `servers.manage.list`、`servers.manage.{add_source,source_row,switch_source,shares}`、`servers.quick_switcher.{trigger,panel}`、`servers.legacy_migration.{banner,action}` | `servers.legacy_migration.action`、`servers.legacy.delete` 与确认框标记 `protectedFromMutation = true` |
| **公开分享管理** | `servers.shares.{sheet,refresh,item,copy,send,delete}` | 支持刷新与复制/发送远端分享链接；`servers.shares.delete` 为受保护操作 |
| **多实例插件详情与端点** | `servers.plugin.{section,add_instance,item}`、`servers.plugin.detail.{screen,activate,variables,rename_instance,enabled,share_logs,export_logs}`、`servers.plugin.variables.{pane,endpoints,toggle,field}` | 鉴权面板（`servers.plugin.auth.*`）、敏感密码项（`secret_field`）、保存/清空变量与删除实例/卸载均标记 `protectedFromMutation = true` |
| **播放器、迷你播放器与歌词** | `player.{play_pause,previous,next,seek_bar,favorite,more,signal_path,toolbox,lyrics_button,queue_button}`、`mini_player.{root,artwork,play_pause,next}`、`player.lyrics.{canvas,more,controls_sheet,offset_minus,offset_value,offset_plus,blur_toggle,keep_screen_on_toggle,refetch,share_button,controls_close}` | `player.controls`/`player.seek_bar` `set_slider` 支持 `value`（`0.0..1.0`）或 `positionMs`；弹层打开时底层标 `occluded: true` 并上报 `activeOverlay` |
| **队列、菜单、弹层与设置** | `player.queue.{shuffle,repeat,autoplay,history,item}`、`player.menu.*`、`library.playlist.track.more.*`、`player.signal_path.{sheet,quality_cap,badge_mode,done}`、`player.toolbox.{sheet,sleep_timer.*,crossfade.*,done}`、`app.update.dialog.*`、`settings.{about.licenses,licenses,licenses.dialog,licenses.dialog.close,appearance.theme_mode,appearance.animated_artwork_*,personalization.artist_page_style,personalization.play_pause_fade*,audio.usb_*,playback.scrobble_history_sync,storage.encrypted_segment_cache_quota,storage.encrypted_segment_cache_usage,storage.encrypted_segment_cache_clear,system.export_plugin_logs,system.background_keepalive}`、`servers.plugin.detail.scrobble_sync`、`library.{row.*,edit,starred.tab,downloads.offline_mode,downloads.wifi_only,downloads.clear_cache,artist.detail.section_header}`、`tab.{home,library,search}` | `settings.personalization.artist_page_style`、`settings.appearance.theme_mode` 与 `settings.storage.encrypted_segment_cache_quota` 支持幂等 `set_option`；`settings.audio.usb_device_picker` 与 `settings.appearance.animated_artwork_external_url` 标记 `protectedFromMutation = true`；弹层/菜单支持 `dismiss`（`mode: scrim\|back\|button`）；实况着色器/歌词页切勿依赖 `uiautomator dump`（常因连续动画报 `could not get idle state`），一律优先使用 `/v1/visible` + `/v1/state` |

---

## 5. 诊断采集工作流（`trace`、`shots`、`video`）

诊断采集按需开启，空闲时保持零开销（`DiagnosticsGate`）。13 项内置诊断数据源、ZIP 归档结构以及 `coarse_window` 与 `syncMarker` 对齐细节详见 [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md#7-诊断门控13-项内置诊断源与-zip-归档结构)。

> [!IMPORTANT]
> **转场动效 / 共享元素 / 预测性返回验证铁律**：验证页面展开与收起动画、共享元素形变（shared-element morph / Mochi card-expand）或系统预测性返回（predictive back）时，**必须走真实用户交互路径**（通过 `act` 点击可见入口行与返回按钮，或直接注入真机触控 / 系统返回手势；`goto library.downloads` 在资料库行可见时亦优先走真实 `library.row.downloads` 点击以触发 `mochiCardExpandRegistry` 锚点捕获，而非直接跳过转场）。`goto` 主要用于静态落地页巡检、滚动状态定位或准备前置页面状态；实时着色器/歌词页不建议依赖 `uiautomator dump`。
>
> **采集增强说明**：`capture:trace|shots|video` 同时支持 `goto` 与任意 `act` 命令并在 `steps.jsonl` 中记录 `preRollMs`/`postRollMs`；`shots` 模式在 `summary.json` 中单独统计宿主截图等待期（`hostWaitDurationMs`、`hostWaitDroppedFrames`、`hostWaitGapEvents`）与真实 UI 掉帧（`uiDroppedFrames`）；`logs.jsonl` 以原生 JSON 对象输出 `snapshot` 字段（不再双重转义）。

| 模式 | 所需权限范围 | 摘要说明 |
| :--- | :--- | :--- |
| `off` | 无 | 默认模式。普通导航，无任何诊断开销。 |
| `trace` | `diagnostics`（若导航则需 `ui_read_nav`） | 时钟锚点、`steps.jsonl`、增量编码的 `frames.jsonl`、脱敏 `logs.jsonl` 与 `summary.json`。 |
| `shots` | `screenshots`（若导航则需 `ui_read_nav`） | `trace` + 经由 `/v1/shots/<requestId>/<node>` 流式回传的检查点同步 PNG 截图。 |
| `video` | `screenrecord`（若导航则需 `ui_read_nav`） | `trace` + 经由 `/v1/recording/<id>` 上传并在 `video-index.jsonl` 中建立索引的 `screenrecord` MP4。进入敏感页面时自动中止并丢弃视频。 |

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

### A. 多行 `trace` 采集（单次 `goto` + 拉取 ZIP）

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

### B. 单行 `trace` 采集 + 拉取 ZIP

```bash
adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method goto --arg library.header.title --extra stickyState:s:after --extra diagnose:s:true --extra requestId:s:trace-001 && adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/trace-001" > trace-001.zip
```

### C. 多行 `shots` 采集（`prepare` -> `ready` -> 上传循环 + `start` -> 拉取 ZIP）

```bash
SERIAL="<DEVICE_IP>:<DEBUG_PORT>"
REQ_ID="shots-lib-001"

# 1. 准备 shots 会话
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method prepare \
  --arg library.header.title \
  --extra capture:s:shots \
  --extra stickyState:s:after \
  --extra preRollMs:s:100 \
  --extra postRollMs:s:150 \
  --extra requestId:s:"$REQ_ID"

# 2. 校验就绪状态（预期返回 "ready"）
adb -s "$SERIAL" shell content read \
  --uri "content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID"

# 3. 启动后台截图上传循环，监听 /v1/next-shot/<requestId>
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

# 4. 启动导航与诊断会话
adb -s "$SERIAL" shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start \
  --arg "$REQ_ID"

wait "$SHOT_LOOP_PID"

# 5. 流式拉取最终 ZIP 归档包
adb -s "$SERIAL" exec-out \
  "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" \
  > "${REQ_ID}.zip"

unzip -l "${REQ_ID}.zip"
```

### D. 单行 `shots` 采集 + 拉取 ZIP

```bash
REQ_ID=shots-001; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method prepare --arg library.header.title --extra capture:s:shots --extra stickyState:s:after --extra requestId:s:$REQ_ID && (while NODE=$(adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/next-shot/$REQ_ID | tr -d '\r\n') && [ -n "$NODE" ] && [ "$NODE" != "done" ]; do adb -s <SERIAL> shell "screencap -p | content write --uri content://com.amplayer.navidrome.debug/v1/shots/$REQ_ID/$NODE"; done) & PID=$!; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method start --arg $REQ_ID; wait $PID; adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > ${REQ_ID}.zip
```

### E. 多行 `video` 采集（`prepare` -> `ready` -> `screenrecord` + `/v1/done` + `SIGINT` + `/v1/recording` -> 拉取 ZIP）

> **隐私警告（`screenrecord` 权限范围）**：`screenrecord` 会录制整个可见 Android 屏幕，包括系统通知与悬浮窗。务必保留清理 `trap`，确保在退出或中断时向 `screenrecord` 发送 `SIGINT` 并删除设备上的临时文件。

```bash
SERIAL="<DEVICE_IP>:<DEBUG_PORT>"
REQ_ID="video-lib-001"

# 1. 准备 video 会话（可选 --extra syncMarker:s:true 启用 8x8 px 角落同步圆点）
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

# 2. 校验就绪状态（预期返回 "ready"；若设备不支持则失败并返回 "not_ready:screenrecord_unavailable"）
adb -s "$SERIAL" shell content read \
  --uri "content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID"

# 3. 在设备端 Shell 内录屏，务必携带 SIGINT 与临时目录清理 trap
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

# 4. 拉取最终 ZIP 归档包（自动等待 /v1/recording 入库与 PTS 提取屏障完成）
adb -s "$SERIAL" exec-out \
  "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" \
  > "${REQ_ID}.zip"

unzip -l "${REQ_ID}.zip"
```

### F. 单行 `video` 采集 + 拉取 ZIP（含强制清理 `trap`）

```bash
REQ_ID=video-001; adb -s <SERIAL> shell content call --uri content://com.amplayer.navidrome.debug --method prepare --arg library.header.title --extra capture:s:video --extra stickyState:s:after --extra preRollMs:s:300 --extra postRollMs:s:500 --extra requestId:s:$REQ_ID && [ "$(adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.debug/v1/ready/$REQ_ID | tr -d '\r\n')" = "ready" ] && adb -s <SERIAL> shell "d=/data/local/tmp/weilox_vid_${REQ_ID}_\$\$; mkdir -p \"\$d\"; rec=\"\"; trap 'kill -INT \"\$rec\" 2>/dev/null; wait \"\$rec\" 2>/dev/null; rm -rf \"\$d\"' EXIT INT TERM HUP; screenrecord --time-limit 60 \"\$d/screen.mp4\" & rec=\$!; content call --uri content://com.amplayer.navidrome.debug --method start --arg $REQ_ID & sp=\$!; done_line=\$(content read --uri content://com.amplayer.navidrome.debug/v1/done/$REQ_ID | tr -d '\r\n'); kill -INT \"\$rec\" 2>/dev/null; wait \"\$rec\" 2>/dev/null; rec=\"\"; wait \"\$sp\"; [ \"\$done_line\" = \"done\" ] && [ -s \"\$d/screen.mp4\" ] && content write --uri content://com.amplayer.navidrome.debug/v1/recording/$REQ_ID < \"\$d/screen.mp4\"" && adb -s <SERIAL> exec-out "content read --uri content://com.amplayer.navidrome.debug/v1/artifacts/$REQ_ID" > ${REQ_ID}.zip
```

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

所有请求均须使用 `POST http://localhost:<PORT>/mcp`，并携带 `Host: localhost:<PORT>` 与 `Authorization: Bearer <TOKEN>`。

- **`initialize`**：返回 `protocolVersion`（`2025-03-26`）、`capabilities: {"tools": {}}` 与 `serverInfo: {"name": "WeiloX", "version": "1"}`。
- **`notifications/initialized`**：返回 HTTP `202 Accepted` 且响应体为空。
- **`tools/list`**：从 `ToolRegistry` 枚举按权限范围过滤后的工具列表（6 项歌单工具、12 项 `plugin.*` 工具，外加 `get_state`、`list_targets`、`plan_navigation`、`goto_target`）。
- **`tools/call`**：强制执行 `SelfElevationGuard` 校验，并直接分发至共享的 `@Singleton` 分发器（`ToolRegistry` / `AgentPluginToolDispatcher` / `PluginTestToolDispatcher` / `UiAutomationEngine`）。

```bash
TOKEN="<COPIED_IN_MEMORY_TOKEN>"
PORT="<BOUND_PORT>"

# 1. 初始化 MCP 会话
curl -sS -X POST "http://localhost:${PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}'

# 2. 发送 initialized 通知（预期返回 HTTP 202）
curl -i -sS -X POST "http://localhost:${PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","method":"notifications/initialized"}'

# 3. 发现按权限范围过滤后的工具列表
curl -sS -X POST "http://localhost:${PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'

# 4. 调用工具（例如已授予 playlist_read 时调用 list_sources）
curl -sS -X POST "http://localhost:${PORT}/mcp" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_sources","arguments":{"requestId":"mcp-sources-001"}}}'
```

---

### 备份 v6 与已装插件原包流式通道（绕开系统 SAF）

> 注意：含 `&` 的 URI 必须使用双层引号（如 `"'content://...&...'"`），避免设备端 shell 截断查询参数。

| 端点 | 模式 | 所需权限 / 安全门控 | 说明 |
| :--- | :--- | :--- | :--- |
| `content://com.amplayer.navidrome.debug/v1/backup/export?sections=<csv>&include_local_scripts=true\|false` | `r` | 活跃会话 + `diagnostics` | 流式导出**强制零明文凭据** Backup v6 JSON（自动剥离服务器密码、API Key、自建多实例插件凭据、Cookie、Token、`userVariables` 与 `env.storage`；`sections` 支持 `all` / `appearance_and_prefs` / `audio_and_hifi` / `local_folders` / `plugins`，兼容忽略已废弃的 `listening`）。 |
| `content://com.amplayer.navidrome.plugins/v1/plugins/export?packageId=<id>`（亦支持 `.debug` 同路径） | `r` | 活跃会话 + `plugin_install` 或 `plugin_test_read` | 直接流式导出指定已装插件的当前版本原包（`.wlxplugin` / `.zip` / `.js`），严格校验 `packageId` 零路径穿越，绝不读取 `secrets/`。 |
| `content://com.amplayer.navidrome.debug/v1/backup/import?sections=<csv>&confirm=OVERWRITE_DEVICE_DATA&confirm_token=<token>&requestId=<id>` | `w` | 活跃会话 + 高危范围（`ui_act` + `plugin_install`）+ 前台解锁 + 本地签发的一次性 `confirm_token` | 受控按分类流式恢复 Backup v6；默认会话与预授权会话一律拒绝；`confirm_token` 绑定当前会话与授权分类且单次消费。完成后经 `/v1/backup/import/result?requestId=<id>` 读取脱敏回执。 |

```bash
# 一行导出无凭据 Backup v6（含本地插件完整包体）到电脑
adb -s "$SERIAL" exec-out \
  "content read --uri 'content://com.amplayer.navidrome.debug/v1/backup/export?sections=all&include_local_scripts=true'" \
  > WeiloX_backup_v6.json

# 一行提取手机当前已装插件原包到电脑
adb -s "$SERIAL" exec-out \
  "content read --uri 'content://com.amplayer.navidrome.plugins/v1/plugins/export?packageId=weilox.navidrome'" \
  > weilox.navidrome.wlxplugin

# 受控流式恢复（需先在设备端人工签发一次性 confirm_token）
cat WeiloX_backup_v6.json | adb -s "$SERIAL" exec-in \
  "content write --uri 'content://com.amplayer.navidrome.debug/v1/backup/import?sections=appearance_and_prefs,audio_and_hifi&confirm=OVERWRITE_DEVICE_DATA&confirm_token=<ONE_TIME_TOKEN>&requestId=imp-001'"
adb -s "$SERIAL" shell content read \
  --uri "'content://com.amplayer.navidrome.debug/v1/backup/import/result?requestId=imp-001'"
```
