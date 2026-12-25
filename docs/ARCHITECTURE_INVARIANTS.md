# WeiloX — 架构不变量与 120Hz 渲染深水区

> 本专题文档供修改端到端数据流、纯本地优先宿主壳、通用网络与流量预算、多实例插件沙箱、Room v16 / Backup v6、液态玻璃光学、容器转场或高刷低发热机制时**按需查阅**。总纲与工程纪律见 [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md)；插件契约细则见 [PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md)。
>
> **关于易变数值**：弹簧刚度/阻尼比、防抖时长、缓存容量上限与 UI 尺寸等具体常量一律以源码 token（如 `AmMotion`、`LiquidGlassTuning`、`AmShapesAndSpacing`、`CacheRuntimePolicy`）为唯一可信源，本文仅沉淀架构级不变量与“改错即踩坑”的深水区契约。

---

## 1. 七条核心端到端数据流

### 1.1 纯本地优先宿主壳、通用 `:core:network`、TOFU 与四级流量预算
- **纯本地优先宿主壳（0 插件 = 完整本地无损播放器）**：宿主 APK 仅内置本地文件夹曲库扫描与高保真播放能力，**不内置任何远端音乐服务器协议实现**；Navidrome / OpenSubsonic 等自建与在线音源均作为独立插件运行（净室参考实现位于 `plugins/navidrome/`）。
- **多端点规范化、通用 TOFU TLS 与动态白名单（`:core:network`）**：
  - 端点 URL 经 `ServerUrlNormalizer` 规范化并**完整保留反向代理子路径**；
  - HTTPS 自签证书由通用 `TofuCertificateRegistry` 与 `TofuPinConflictValidator` 按端点独立指纹钉扎（对所有声明 `endpoint_list` 且启用 `supportsTofuPinning` 的多实例插件生效）；
  - 当插件在 `networkPolicy` 声明 `deriveHostsFromEndpointVariables: true` 时，宿主仅放行从用户已配置 `endpoint_list` 动态派生的精确主机（未配置端点时 fail-closed 拒绝出站），并经 `ServerEndpointResolver` 按网络制式（`AUTO` / `PREFER_PINNED` / `LOCK_PINNED`）与插件回传的 `env.reportEndpointOutcome` 执行内网主址 / 外网备址故障转移；
  - 凭据与变量经 `CredentialCipher`（Android Keystore AES-256-GCM）按实例隔离加密存储。
- **跨通道四级流量预算（`PerSourceTrafficBudget`）**：QuickJS HTTP 代理、Media3 音频流、Coil 封面拉取与离线下载统一按 `ServerId` 共享 `PerSourceTrafficBudget`（默认单源 `4` 并发、预留 `PLAYBACK` 专属槽位、下载受限于 `max(1, total - 2)`），按严格优先级 `PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND` 排队，并统一遵循 `HttpRetryAfter` 退避，防止低配 NAS 或反代雪崩。

### 1.2 Room v16 SSOT、能力门控 `CatalogSyncFacet` 与无损迁移
- **Room v16 SSOT 与大曲库抗竞争**：UI 仅观察 Room `Flow` / `PagingData` 单一可信源（SSOT）；数据库启用 WAL 与 `busy_timeout`，大曲库读快照走 WAL `deferredTransaction` + 单飞去重与轻量 `COUNT(*)` / 索引 `UNION` / Paging 3 窗口，避免全表扫与长锁阻塞 `SQLiteConnectionPool`。
- **多实例 `plugin:<pkg>@<inst>` 隔离与能力门控镜像**：
  - 支持 `supportsMultiInstance: true` 的插件通过 `plugin:<packageId>@<instanceId>`（`ServerId` / `scopeKey`）严格隔离每一实例的端点、凭据、CookieJar、`env.storage`、封面缓存、SWR 快照与播放历史；
  - **Room 写入门控不变量**：默认在线流媒体插件（`SourceCapabilities.supportsFullCatalogSync == false`）**严禁写入 Room 曲库目录表**（0 Room 写入），主页与搜索纯内存运行并配按账号隔离的轻量 SWR 快照；**仅显式导出 `syncCatalogPage` 并声明 `supportsFullCatalogSync == true` 的插件**，才允许通过 `CatalogSyncFacet` 与 `CatalogFullSyncRunner` 将宿主清洗后的实体按 `serverId` 镜像入 Room（支持 429 退避、`remote_keys` 续传与 `catalogGeneration` 栅栏，重扫保留评分与发行类型等派生元数据）；
  - 插件曲目通过 `sourcePayloadJson` 无损透传原始字段。
- **Room v16 无损迁移账本（`source_migration_ledger`）与 Backup v6**：
  - `MIGRATION_15_16` 新增 `source_migration_ledger` 表，配合 `LegacySubsonicMigrationCoordinator` 将历史旧版服务器记录、曲库元数据、本地歌单、评分、听歌画像、离线下载文件与封面缓存无损重映射到目标多实例 `plugin:<pkg>@<inst>` `ServerId`，全过程幂等且可追踪；
  - **Backup v6**（`AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION = 6`，向后兼容 v1–v5）新增 `BackupPluginInstanceConfig` 多实例插件实例拓扑与非敏感路由元数据导出/恢复，同时**严禁导出**任何 Cookie、Token、密钥、密码、加密 `userVariables` 或 `env.storage`。

### 1.3 Media3 三级音频路由、插件惰性解析与离线校验
```mermaid
flowchart LR
    REQ["PlaybackStreamUri (含 qualityTier)"] --> ROUTE["UnifiedAudioDataSourceFactory"]
    ROUTE -->|"1. 永久下载(206校验/可取消)"| FILE["filesDir/offline_downloads"]
    ROUTE -->|"2. 离线模式"| CACHE_OFF["SimpleCache 只读 (0 网络)"]
    ROUTE -->|"3. 在线缓存"| CACHE_ON["cacheDir/audio_stream_cache"]
    CACHE_ON -->|"Miss"| COMP["StreamResolvingDataSourceFactory"]
    ROUTE -->|"4. timeOffset / NO_STORE / 试听 / DRM / SABR"| COMP
    COMP -->|"plugin:* (403/410重解 / 多端点fallback)"| PNET["StreamUrlResolver → @PluginOkHttpClient (PerSourceTrafficBudget)"]
    FILE & CACHE_OFF & CACHE_ON & PNET --> EXO["ExoPlayer / Media3"]
    LOCAL["本地 SAF / CUE / DSD"] --> EXO
    EXO --> DSP["Direct / 32段PEQ / Automix"] --> OUT["AudioTrack / AAudio → 输出设备"]
    EXO --> SCROB["ScrobbleTracker (Persist-First)"] --> DBQ["Room pending_scrobbles"] --> WORKER["OfflineSyncWorker"]
```
- **缓存与下载严格分层**：`SimpleCache`（边听边存）与永久离线下载目录物理隔离，清理或限容时 100% 保护永久下载、设备本地歌单与歌词偏移。
- **插件流惰性解析与零磁盘写红线**：完整命中 `SimpleCache` 直接绕过 `getMediaSource`；HTTP 403/410 触发单次 `forceRefresh` 重解并支持 `fallbackCandidates` 多端点容灾与服务端转码 `timeOffsetSec` 跳转；试听、DRM、HLS/DASH 与 SABR 均严格旁路磁盘 `SimpleCache`（零磁盘写入）；非试听 HLS/DASH/DRM 仅做有界纯内存下一曲预热，**SABR 永远禁用磁盘缓存、预热与离线下载**。
- **Scrobble 持久化优先**：播放上报先落 Room `pending_scrobbles`，再由 `OfflineSyncWorker` 经目标音源 `scrobble` 能力异步补发；一级播客（`ep_`）跳过 Crossfade、LX 增强器与音乐 Scrobble。

### 1.4 歌词预加载、多轨结构化歌词与低耗 120Hz 渲染
- 起播/缓冲阶段按需预加载歌词（插件曲目延迟至 `STATE_READY` 防抢占首包带宽，冷启暂停态仅查 `CACHE_ONLY`）；`@IntoSet` 多源提供者（插件/本地内嵌/AMLL/LRCLIB）按优先级依次回退并写 Room 正/负缓存；插件 `getLyric` 支持最高优先级多轨 `structuredTracks`（含多声部 `voiceAgent`、和声 `backgroundLines`、翻译与音译及 `offsetMs`）。
- 歌词界面经 `PositionProvider` 与边界轮询驱动 GPU `translationY` 级联弹簧（零 `LookaheadScope`）、布局缓存、着色器池与有界景深模糊；仅在换行或滚动突发期经 `preferredFrameRate` 与 `HighRefreshBurstController` 投票 120Hz，静置立即释放；Focus Mode 冻结底层流体录制并自动隐藏悬浮控件；无歌词的播客单集自动展示 Show Notes。

### 1.5 分体底栏 4 态搜索、容器转场与统一 Liquid Glass
- **分体底栏 4 态**：常规 `[主页 | 最多 +2 自定义分类 | 资料库][🔍]`（主页恒居最左、资料库恒居最右）↔ 浏览 `[回原Tab][搜索框]`（MiniPlayer 原位、不强弹键盘）↔ 输入 `[搜索框][✕]`（隐藏左钮与 MiniPlayer，零重组 `offset` 跟键盘）↔ 收键盘 `[回原Tab][搜索框][✕]`（恢复 MiniPlayer）。
- **页面与播放页容器转场**：
  - MiniPlayer ↔ 播放页经 `MiniPlayerSheetState` 与 `MiniPlayerMorphEngine` 做等比封面形变，并在同帧完成 `finalizeCollapseHandoff` 交接；
  - 日推/歌单走 `AnchorCardTransition`（可打断追踪与预测性返回）；
  - 资料库分类/流派/多级本地文件夹/下载弹层走 `LibraryTitleZoom`（标题与图标锚定飞行、保留底衬与分隔线、按 `entryId` 重进归顶）；
  - 专辑与播客卡（含长按预览）共用 `AlbumZoom`（外置 `Offscreen` 快照、`effectiveVisualProgress` C0 连续交接、并行退场控数）。
- **Liquid Glass 分层隔离**：Layer 0（全屏页或弹窗打开时停录）、`topBarBackdrop`（滚停门控 + 限高录制）、详情页、弹层/设置页与播放页各自维护独立 `LiquidBackdrop`，支持 Clear / Tinted 双模式与全局模糊强度，API 33+ 采用混合两级金字塔（全分辨率 `1.0x` 锐边 + 半分辨率 `0.5x` 模糊 + `SrcOver`）配 G2 连续曲率圆角与防递归守卫。

### 1.6 每日推荐纯函数排序、04:00 跨日与云端隐私锁
- 排序核位于纯 JVM `:core:recommendations`（无 Android/Room 依赖），融合播放事件、收藏/歌单及音源历史与评分信号（去重取大），永久 `DISLIKE` 硬过滤；按探索/熟悉/邻近配比与冷却窗口多样化选曲，并过滤未交互的 Remix/Live/伴奏/Demo 噪声变体。
- 逻辑日按本地 **04:00** 由 `DailyRecommendationRollover` 切分，当日快照落 Room 避免反复重建。
- `DailyRecommendationCloudSync` 通过支持远端歌单替换写入的插件能力维护隐藏私有歌单 **`WeiloX·每日推荐`**（幂等同步 + 离线待补报队列）与 **`WeiloX·不推荐`**（双向同步永久 `DISLIKE`），强制 `!isPublic` 与 `enforcePrivateLock`；**一旦检测到歌单被外部改为公开，必须在 `NonCancellable` 上下文中立即锁回私有并抛出 `PlaylistPrivacyException`**。

### 1.7 隔离插件音源、多实例运行、SABR 点播与一级播客
- 导入的 `.zip` / `.wlxplugin` / `.js` 先在 `:source_sandbox`（`isolatedProcess="true"`）完成格式、体积、防 Zip Slip、禁二进制与钩子预检，落盘于 `noBackupFilesDir`；沙箱每次调用使用全新隔离 VM（复用包级 QuickJS 字节码缓存），内核无网络与文件权限。
- 多实例插件共享同一只读安装包与字节码缓存，运行态按 `scopeKey`（`<packageId>@<instanceId>`）注入冻结的 `env.packageId`、`env.instanceId`、`env.endpoints`、`env.network` 与 `env.reportEndpointOutcome(...)`，并按实例完全隔离凭据、CookieJar、`env.storage` 与 TOFU 证书指纹。
- 全部出站请求经宿主 `OkHttpPluginHttpProxy` 执行：首跳及每次重定向强制校验 `networkPolicy` 静态白名单或动态派生白名单（`deriveHostsFromEndpointVariables`）与 SSRF/DNS 重绑定防护；跨主机/跨端口/HTTPS 降级自动剥离敏感认证头；默认对齐去 `; wv` 浏览器会话 `User-Agent` 与 `Accept-Language`，Cookie 经 Keystore AES-256-GCM 按实例隔离。
- **SABR v1** 仅支持净室 UMP/Protobuf 点播音频（fMP4/AAC 与 WebM/Opus），强制 `https://`、`no-store`、与 DRM 互斥、禁磁盘缓存/预热/下载，敏感字段全链路脱敏。

---

## 2. 120Hz 零掉帧、低发热与系统适配深水区陷阱

### 2.1 零高频重组与滚动期零坐标遍历
- 播放进度、弹簧值、亮度采样与 IME 高度必须通过稳定 lambda 读取并延迟到 `graphicsLayer`、`offset` 或 `drawBehind`，严禁在顶层 Composable 读取造成整树高频重组。
- 传入 UI 的纯值快照必须保持稳定并在需要时登记于 `compose_stability_config.conf`。
- 列表/卡片源锚点修饰符（`albumZoomSourceArtwork`、`anchorCardSource`、`libraryTitleZoom*`、`liquidMenuTrigger`）统一用**零 `composed` 的 `Modifier.Node`** 且空闲态零 `graphicsLayer`：`onPlaced` 仅缓存坐标引用，仅在点击或转场瞬间计算 `boundsInRoot()`，`onDetach()` 必须清理注册表防内存泄漏。
- 动态裁剪须使用不可变值语义 `Shape` 防 `OutlineResolver` 冻结；动画渐变严禁跨帧复用可变 `ShaderBrush` 缓存；`IosParallaxNavTransition` 维持单一无条件槽位，防条件包裹 `pointerInput` 引起子树重建。

### 2.2 单 Pass 录制、顶栏限高与 `Offscreen` 顺序铁律
- Layer 0 Backdrop 必须保持单 Pass 录制，禁止嵌套或递归采集自身导致 GPU 帧时间倍增或崩溃。
- `topBarBackdrop` 必须同时具备**滚停门控**与**最大录制高度限制**（`rememberTopChromeBackdropMaxRecordHeightPxProvider`），避免整屏离屏重绘。
- `mochiBlur` 锁定降采样下限（`minDownsample = 4`）；容器关闭动画的 `Offscreen` 合成层**必须位于外层变换 `.graphicsLayer` 之前**，确保退场首帧即可见而不闪白；卡片阴影采用解析式高斯投影（`AmGaussianShadowPainter`）替代昂贵实时模糊。
- `LiquidGlass` 与 `Mochi` 共享底栏光学通道并配合 `MochiContinuity` G2 圆角、亮色深底柔白膜、白底去双黑边、暗色抗过曝 roll-off 与 FP16 防 NaN 守卫。

### 2.3 底栏跨 IME 常驻与采样停摆
- `AmSplitGlassBottomDock` 在软键盘弹起/收起期间必须保持挂载（仅通过位移隐藏/跟随），禁止因条件卸载再重建液态玻璃管线导致 IME 动画卡顿。
- 底栏隐藏/展开的 `NestedScrollConnection` 仅消费纵向滚动；全屏播放页、`IosParallaxNavHost` 与 `AlbumZoom` 转场期间暂停 `toImageBitmap()` 亮度采样，落位防抖后再恢复采集。

### 2.4 模糊池、全画质流体、遮挡停摆与内存回收
- 模糊 `RenderEffect` 统一复用 `rememberQuantizedBlurEffectPool()`，避免每帧新建 GPU 着色器管线；歌词景深模糊保持封顶上限与分级量化。
- `FluidArtworkBackground` 默认全分辨率 `RGBA_F16` 60fps 渲染（120Hz 突发期按需分配离屏缓存避免奇帧重复计算，60Hz 常态零离屏层常驻），Focus Mode 下冻结底层录制。
- 被遮挡、切后台或暂停态必须彻底停止跑马灯、均衡器柱与流体时钟，确保前台静置 3–5s `dumpsys gfxinfo` 渲染帧数接近 `0`、`top -H` CPU 回落低位。
- `:source_sandbox` 播放期保活、空闲超时自动回收归 0 MB；`AmPlayerApp.onTrimMemory` 清理可再生缓存。

### 2.5 不降级白闪与 Android 15–17 / ColorOS 机制
- 形变、滑动与转场期间**不得为了省事把液态玻璃降级成纯色白块**，应依赖参数安全钳位、空 `lensEffect` 安全回退与防递归守卫保证稳定。
- **高刷与系统集成**：
  - `HighRefreshRate` 选择 `<= 120Hz` 显示模式避开部分机型 `144Hz` 冲突；`HighRefreshBurstController` 仅在滚动/歌词切行突发期经 `View.setRequestedFrameRate` + `SurfaceControl.Transaction.setFrameRate` 投票 120Hz，静置或 `onStop()` 立即释放；
  - `PromotedOngoingCompat` 适配 Android 16+ 实况通知；
  - `ColorOsLyricInfoFormatter` 遵循 ColorOS 15–17 流体云 `MediaMetadata["lyricInfo"]` 零轮询契约；
  - `LockscreenLyricsTimeline`、`StatusBarLyricsBridge`（默认关、零 IPC）与 `ColorOsKeepAliveHelper` 均按需激活并隔离 ROM 差异。
