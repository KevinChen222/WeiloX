# WeiloX — 架构与开发指南

> 面向所有参与 **WeiloX**（原生 Android Navidrome / OpenSubsonic、本地无损与隔离插件音源客户端）的开发者与 AI 代理。通读一次即可掌握工作节奏、20 模块边界、源码地图、7 条核心数据流、动效/光学参数、120Hz 红线与构建发布命令。社区插件协议与净室 SDK 见 [docs/PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md)、[docs/PLUGIN_DEVELOPMENT_GUIDE.en.md](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md)、[docs/plugin-sdk/plugin.manifest.schema.json](docs/plugin-sdk/plugin.manifest.schema.json) 与 [docs/plugin-sdk/demo-plugin-pkg/](docs/plugin-sdk/demo-plugin-pkg/plugin.json)。

---

## 0. 新会话开工速查（硬性工作节奏，必读）

> - 若根目录存在未入库的 `DEVELOPER_GUIDE.local.md`（受 `.gitignore` 忽略），本机开发与 AI 协作时须**一并读取并遵守**其中的本机交付、设备调试与协作约定；严禁将本机路径、端口、密钥或私有工作流写回本公开文档。
> - **文档保鲜与零截断纪律（硬性）**：**每次功能/架构/配置更新均须同步更新本文档**；**凡涉及插件契约、运行时、网络/DRM/自适应流、预热或插件 UI/导航行为的改动，必须同步更新中英双语插件指南与 SDK 类型/Schema**；更新时须删除过时、被替代或重复的旧述，将现行架构直接融入主体章节，**全篇严格控制在 `<= 42 KB` 且 `<= 400` 行**以保证单次读取零截断。

1. **当前版本与递增**：当前版本 **`2.0.48`**（`versionCode = 113`，`app/build.gradle.kts`；`GeneratePluginHostVersionTask` 自动同步 `DEFAULT_HOST_VERSION`）。日常功能/动效更新交付时自动递增 `versionName` 末位并同步 `versionCode` **`+1`**，同时同步精简本文档。
2. **标准构建与发布顺序**：
   - ① 本地运行相关/全模块 JVM 单测，编译 `arm64-v8a` Debug + Release APK（含 `:app:lintVitalRelease`）；根目录存在未入库的 `keystore.properties`（或 `SIGNING_KEYSTORE_*` 环境变量）时 `:app:assembleRelease` 自动正式签名（v2+v3），否则回退 `debug` 签名，CI 侧用 Secrets 重签；
   - ② 同步更新 `DEVELOPER_GUIDE.md`，commit 说明简述本次变更，**默认仅推送至 `origin/main`**（`https://github.com/KevinChen222/WeiloX`），**不自动触发 `gh workflow run "Build APK"`**；
   - ③ **仅在用户明确要求发布 GitHub Release 时**，再手动触发 `Build APK`（`workflow_dispatch`，`publish_release=true`）：强制 `:app:lintVitalRelease`、校验正式证书 SHA-256（拒签 Debug）、防覆盖既有 tag；`-f release_notes="..."` 须完整汇总自上一 Release 至当前版本的全部更新（仅附 Release APK + `SHA256SUMS.txt`；CI 严禁加 `push`/`pull_request` 自动触发）。
3. **模拟器与真机性能/功耗验收**：
   - 多设备并存时**严禁裸 `adb`**，一律显式带 `-s <serial>`；[scripts/run-emulator-test.sh](scripts/run-emulator-test.sh) 严格绑定目标 `emulator-*` 不跨设备回退。启动模拟器**须带 `-no-window` 后台无头守护运行**。
   - **必跑核查**：安装启动 + 新增功能生效 + 主页上下/左右滑动 `framestats` + **前台静置 3–5s `gfxinfo`（`≈0` 帧）与 `top -H` 逐线程 CPU 归零** + `logcat` **`0` 崩溃 / `0` ANR / `0` 条 `SQLiteConnectionPool` 阻塞警告** + `dumpsys meminfo` 内存水位。
4. **视觉/动效与净室安全纪律**：
   - 改动 UI 控件与动效前先检查 `third-party/mochi-compose` 既有实现并优先复用；WeiloX 拥有独立自有视觉与动效体系，不设第三方应用标杆，细节未明确时**先向用户索要短参考视频逐帧对齐**。
   - 全仓净室 Kotlin/Compose 编写；严禁将真实服务器密码、API Key、本机路径/端口、keystore 凭据或私网/Tailscale IP 写入仓库。

---

## 1. 项目定位、工具链锁定与核心避坑

- **品牌与兼容**：正式名 **WeiloX**（`GPL-3.0-or-later`，内置 FFmpeg 8.1.2 为 `LGPL-2.1-or-later` 并随仓附源码与脚本）；全链路网络请求上报 `User-Agent: WeiloX/<versionName> (Android)`、`X-Client: WeiloX` 与 OpenSubsonic `c=WeiloX`。为保覆盖升级零损，刻意保留 `applicationId`（`com.amplayer.navidrome`）、包名、`amplayer.*` 前缀与 Room 库名。
- **核心架构**：100% Jetpack Compose + iOS 26 / Mochi Compose（`third-party/mochi-compose` 净室 Composite Build，0 M3 残留）+ **全局中英双语**（Android 14+ `LocaleManager`、`BilingualLocalizationPurityTest` 锁死，插件免重装重本地化）+ Room v14 SSOT + Paging 3 + FTS4 + 隔离插件音源（`:core:source` 纯 JVM + `:core:plugin-runtime` `isolatedProcess` QuickJS 45s 归 0 MB + Keystore AES-256-GCM，零内置第三方音源）+ Media3 ExoPlayer（0 Compose，HLS/DASH + `MediaDrm` Widevine/ClearKey、`libweilox_aaudio.so` AAudio MMAP/Bit-Perfect、32 段 PEQ）+ 实时液态玻璃（`:core:liquidglass` 唯一私有封装 `kyant0:backdrop:1.0.6`）+ Layer-0 果冻物理（`:core:jelly`）+ 60/120fps 逐字歌词 + Debug 工具 R8 零残留。

### 1.1 锁定工具链（`gradle/libs.versions.toml`）

| 组件 | 锁定版本 | 说明 / 避坑 |
| :--- | :--- | :--- |
| **JDK / Gradle** | **JDK 17** (`/usr/lib/jvm/java-17-openjdk-amd64`) | 统一 `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew ... --no-daemon` |
| **Android SDK / AGP** | `compileSdk 36` / `targetSdk 35` / `minSdk 34` / AGP `8.13.2` | R8 Full Mode、`nonTransitiveRClass`；`configuration-cache=false` |
| **Kotlin / KSP / Compose** | Kotlin `2.3.21` / KSP `2.3.14` / Compose BOM `2026.05.01` (`1.11.2`) | K2 + Strong Skipping；挂载 `compose_stability_config.conf` |
| **Hilt** | `2.58` (`androidx.hilt` `1.3.0`) | `AndroidHiltConventionPlugin` 强制对齐 `kotlin-metadata-jvm:2.3.21` |
| **Media3 / Room / Paging** | Media3 `1.11.1`（含 `hls`/`dash`）/ Room `2.8.5` (`exportSchema=true`) / Paging `3.4.2` | 禁用 `fallbackToDestructiveMigration()` |
| **OkHttp / Coil 3** | OkHttp `5.3.2` / Coil `3.5.0` | 共享连接池 + 去盐封面缓存 |
| **视觉 / 歌词 / 基准** | Capsule `2.1.3` / Backdrop `1.0.6` / Mochi `0.3.0`（`kotlinx-collections-immutable:0.5.2`）/ Lyrics `0.5.1 & 1.0.19` / Glance `1.2.0` / Benchmark `1.5.0` | **切勿单独升级** `coil3>=3.6`、`backdrop>=2.x`、`lyrics-ui>=2.x`、`hilt>=2.59`（均需 AGP 9 + SDK 37）；`mochi-compose` 使用净室 `kyant0:backdrop` |
| **插件沙箱** | `quickjs-kt` `1.0.5`（JVM 单测 `quickjs-kt-jvm`）/ Jsoup `1.24.1` | 仅 `:core:plugin-runtime` 依赖；Android 端运行于 `isolatedProcess` `:source_sandbox` |

---

## 2. 20 模块全景拓扑与硬性架构边界

### 2.1 模块依赖图

```mermaid
flowchart TD
    APP[":app (Shell, UI, VMs, Plugin UI, Widgets, Backup v5)"]
    BENCH[":benchmark (Macrobenchmark & BaselineProfile)"]
    MINI[":core:miniplayer (MiniPlayer, MorphEngine, UnifiedHost)"]
    CTX[":core:contextmenu (ContextMenu Adapter over :core:liquidmenu)"]
    LM[":core:liquidmenu (Standalone Liquid Menu Engine)"]
    LYRUI[":core:lyrics-ui (Dynamic Lyrics UI & Share Card)"]
    DS[":core:designsystem-am (Theme, BottomChrome, Fluid AGSL, Mochi)"]
    LG[":core:liquidglass (Optics, SDF/Pyramid Blur, Touch Physics)"]
    JLY[":core:jelly (Layer-0 Pure Jelly Physics & Zoom Math)"]
    LS[":core:local-scanner (0-Compose Local Scan, CUE/M3U, DSD)"]
    LYR[":core:lyrics (0-Compose Parsers, @IntoSet Providers, Cache)"]
    PB[":core:playback (0-Compose Media3, Stream/DRM, Offline, DSP)"]
    DB[":core:database (Room v14 SSOT, Paging 3, FTS4, Recs)"]
    SUB[":core:subsonic (OpenSubsonic REST, TOFU, 4-Slot, PluginOkHttp)"]
    PR[":core:plugin-runtime (0-Compose QuickJS Sandbox & Keystore)"]
    SRC[":core:source (Pure JVM MusicSource & Plugin Contracts)"]
    REC[":core:recommendations (Pure JVM Daily Rec Ranker)"]
    MC[":core:media-container (Pure JVM ISO/WAV/FLAC/DSD Reader)"]
    COM[":core:common (0-Compose Shared Coroutine Qualifiers)"]
    MDL[":core:model (Pure JVM Domain Models)"]

    BENCH -. "targetProjectPath" .-> APP
    APP --> MINI & CTX & LYRUI & DS & LS & LYR & PB & DB & SUB & PR & SRC & REC & MDL
    MINI --> DS
    CTX --> LM & DS
    LM --> LG
    LYRUI --> DS & MDL
    DS --> LG & SUB & SRC & MC & MDL
    LG --> JLY
    LS --> DB & LYR & MC & MDL
    LYR --> DB & SUB & SRC & MDL
    PB --> DB & SUB & SRC & MC & MDL
    DB --> SUB & MDL
    SUB --> SRC & MDL
    PR --> SRC & MDL
    SRC --> MDL
    REC --> MDL
```

> `:core:common` 可被任意 Android 模块按需依赖；以上 20 模块依赖白名单与零循环约束由 `verifyModuleBoundaries`（`amplayer.module.boundaries`）在构建期硬校验。

### 2.2 模块职责与硬性边界矩阵

| 模块 | 约定插件 | 直接依赖 | 硬性边界约束 |
| :--- | :--- | :--- | :--- |
| `:core:model` | `amplayer.jvm.library` | 无 | **纯 JVM，0 Android 依赖**；全模型登记于 `compose_stability_config.conf` |
| `:core:source` | `amplayer.jvm.library` | `api(:core:model)` | **纯 JVM，0 Android/Compose/OkHttp/Room/Media3**；定义音源、插件、流/DRM 与三态认证契约 |
| `:core:plugin-runtime` | `android.library`, `hilt`, `serialization` | `api(:core:source,:core:model)`, `impl(:core:common)` | **0 Compose/Room/Media3**；`isolatedProcess` QuickJS 沙箱（45s 归 0 MB）、OkHttp 代理与 Keystore 加密 |
| `:core:media-container` | `amplayer.jvm.library` | 无 | **纯 JVM，0 Android/Compose/`:core:model`**；ISO/WAV/FLAC/DSD 容器原语 |
| `:core:recommendations` | `amplayer.jvm.library` | `impl(:core:model)` | **纯 JVM，0 Android/Compose/DB**；每日推荐排序器与召回规划 |
| `:core:common` | `android.library`, `hilt` | 无 | **0 Compose/Room/Media3/OkHttp**；共享协程限定符 |
| `:core:jelly` | `android.library`, `library.compose` | 无 | **Layer-0 纯物理底座**；0 业务/设计系统/Hilt/M3/Coil/`backdrop` |
| `:core:subsonic` | `android.library`, `hilt` | `api(:core:model)`, `impl(:core:source)` | OpenSubsonic REST、TOFU、多备容灾、按服 **4 并发**与 `@PluginOkHttpClient`；0 UI/DB |
| `:core:database` | `android.library`, `hilt`, `room` | `api(:core:model,:core:subsonic)` | Room v14 SSOT（35 表/18 DAO，禁破坏性迁移），按 `serverId` 隔离 |
| `:core:playback` | `android.library`, `hilt` | `api(:core:model,:core:database)`, `impl(:core:source,:core:subsonic,:core:media-container)` | **0 Compose**；Media3 服务、惰性流/HLS/DASH/DRM、AAudio/PEQ DSP 与离线 |
| `:core:lyrics` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:source,:core:subsonic,:core:database)` | **0 Compose/设计系统**；多格式解析、`@IntoSet` 多源回退与 Room 缓存 |
| `:core:local-scanner` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:database,:core:lyrics,:core:media-container)` | **0 Compose/设计系统**；多文件夹 4 路增量扫描、CUE/M3U/DSD；与在线服隔离 |
| `:core:liquidglass` | `android.library`, `library.compose` | `api(:core:jelly)` | **唯一私有封装 `kyant0:backdrop:1.0.6`**；0 业务/设计系统/Hilt/M3/Coil/Haze，下游 0 泄漏 |
| `:core:liquidmenu` | `android.library`, `library.compose` | `api(:core:liquidglass)` | 独立浮层菜单引擎；0 设计系统/业务/Hilt/M3 |
| `:core:designsystem-am` | `android.library`, `library.compose`, `hilt` | `api(:core:model,:core:liquidglass,mochi-compose/icons)`, `impl(mochi-ios,:core:source,:core:subsonic,:core:media-container)` | 主题/色彩/封面、Mochi iOS 26 适配桥、分体底栏、AGSL 流体与动效门面 |
| `:core:miniplayer` | `android.library`, `library.compose` | `api(:core:designsystem-am)` | 独立迷你播放器与果冻形变宿主；0 `backdrop`/Room/Subsonic/Playback/Hilt |
| `:core:contextmenu` | `android.library`, `library.compose` | `api(:core:liquidmenu,:core:designsystem-am)` | WeiloX 菜单适配层（`254dp`、Mochi 浮层与快捷条）；0 业务/Hilt |
| `:core:lyrics-ui` | `android.library`, `library.compose` | `api(:core:model)`, `impl(:core:designsystem-am)` | 动态歌词 UI、60/120Hz 物理排版与分享卡片；0 `:core:lyrics`/Playback/Hilt |
| `:app` | `android.application`, `application.compose`, `hilt`, `aboutlibraries` | 各 `:core:*` 业务/UI 模块 | 薄壳组装、导航转场、ViewModel、插件 UI、页面、Glance、备份 v5 与 Debug Lab |
| `:benchmark` | `com.android.test`, `baselineprofile` | `targetProjectPath=":app"` | Macrobenchmark 与 Baseline Profile 生成器，不打入正式 APK |

### 2.3 `build-logic` 约定插件（`build-logic/convention/src/main/kotlin/`）

- `amplayer.android.{application,library}[.compose]`：统一 SDK 36/35/34、JVM 17、Compose BOM、`compose_stability_config.conf` 与 `-PcomposeCompilerReports=true`。
- `amplayer.android.hilt`：KSP + Hilt + 强制对齐 `kotlin-metadata-jvm`。
- `amplayer.jvm.library`：纯 JVM 模块配置，自动接入根 `verifyJvm`。
- `amplayer.module.boundaries`：注册 `verifyModuleBoundaries` 并挂载至 `verifyJvm`，硬校验 20 模块依赖白名单、纯 JVM/0-Compose/0-Hilt/唯一 `backdrop` 隔离及零循环。

---

## 3. 逐模块精准源码地图

### 3.1 `:core:model`、`:core:source`、`:core:plugin-runtime`、`:core:media-container`、`:core:recommendations` & `:core:common`
- **`:core:model`**：`ServerConfig`（`ServerKind.PLUGIN`）、`MusicModels`（含 `sourcePayloadJson`、发烧字段、`LocalFolderNodeSummary`/`LibraryTechFilter`）、`PodcastModels`（`ep_` 命名空间）、`LibraryAggregates`、`AlbumSortOrder`、`AudioQuality`、`HiFiAudioModels`、`CachePolicy`、`PlaybackModels`、`LyricsModels`、`DailyRecommendationRollover`（本地 04:00 跨日）。
- **`:core:source`（纯 JVM）**：`SourceCapabilities`、`PluginNetworkPolicy`（`HostAllowlistMatcher`/SSRF）、`PluginRequestHeaders`/`Policy`、`PluginHostVersionComparator`、`StreamContracts`（`DeviceAudioCapabilities`/`StreamResolutionHints`/`StreamMediaFormat`/`PluginDrmScheme`/`PluginDrmConfig`/`PluginDrmLicenseResolver`/`ResolvedStreamMedia`〔DRM 恒禁缓存/下载；可选 `preferChunkedRange`/`chunkSizeBytes`〕/`PluginSandboxKeepAlive`/`StreamUrlResolver`/`ArtworkUrlResolver`）、`PluginDiagnosticsContracts`（`Logger`/`Redactor`/`ReportFormatter`）、`PluginCatalogContracts`、`PluginAuthContracts`、`PluginSnapshotContracts`、`MusicSource`、`PluginManager`。
- **`:core:plugin-runtime`（0 Compose/Room/Media3）**：`pkg/` & `security/` & `cache/`（`PluginPackageManifest`/`ZipExtractor`/`PackageStorage`/`RegistryStore` v5/AES-256-GCM 异步合并刷盘存储/CookieJar/SnapshotCache）；`sandbox/` & `aidl/`（`QuickJsSandboxService` + `IsolatedSandboxPluginJsEngine` 活跃播放 10m 保活、空闲 45s 归 0 MB + `(codeSha256, modulePath)` 字节码缓存 + 取消传播、`QuickJsScriptExecutor` 3s/20s/32 MiB/4 线程/42 钩子含 `acquireDrmLicense`、`InProcessQuickJsEngine`、`sandbox_bootstrap.js`）；`diagnostics/PluginDiagnosticLogStore`（1,500 条环形缓冲 + 1 MiB 滚动 JSONL + `console.*` 1024B 采集 + 自动脱敏）；`bridge/`、`http/`（`OkHttpPluginHttpProxy` + `PluginTrafficController` 播放高优通道 + SSRF 守卫 + `LoopbackBypassProxySelector`）、`media/DeviceAudioCapabilitiesProvider`、`adapter/`（`MusicFreePluginAdapter`、`LxEnhancerAdapter`）、`auth/`、`manager/`（`DefaultPluginManager`/`ManagedPluginMusicSource`/`PluginStreamAndLyricsCoordinator` 引用计数单飞取消）、`verifier/`。
- **`:core:media-container`（纯 JVM）**：`IsoContainerWalker`、`IsoBox`、`WavEmbeddedArtworkReader`、`FlacCuesheetReader`、`DsdAudioHeaderReader`。
- **`:core:recommendations`（纯 JVM）**：`DailyRecommendationRanker` + `AffinityProfileBuilder`/`CandidateScorer`/`SlotDiversificationSelector`、`DailyRecommendationWeights`、`TargetedRecallPlanner`、`OfflineRecommendationEvaluator`。
- **`:core:common`**：`CoroutineQualifiers`、`CommonCoroutinesModule`。

### 3.2 `:core:subsonic` & `:core:database`
- **`:core:subsonic`**：`SubsonicApiClient`/`DefaultSubsonicApiClient`、`SubsonicHttpExecutor`、`ServerEndpointResolver`、`network/SubsonicRequestBudget`（按服 4 并发）、`HttpRetryAfter`、`auth/SubsonicAuthGenerator`、`CredentialCipher`、`tls/TofuTlsManager`、`storage/DataStoreServerRepository` + 协作者、`SharedOkHttpClient`/`StreamingOkHttpClient`/`PluginOkHttpClient`（含 `LoopbackBypassProxySelector`/`createDrmClient`/`PluginOutboundUrlGuard`）、`CoverArtUrlProvider`/`CoverArtwork*`（含 `trimMemory`）、`dto/*`。
- **`:core:database`**：`AmPlayerDatabase`（**v14**，35 表/18 DAO，`PRAGMA busy_timeout = 10000`）、`migration/*`、`schemas/1..14.json`、`dao/*`、`paging/Album*RemoteMediator`、`repository/{CatalogFullSyncRunner,OfflineFirstLibraryRepository,RoomOtherCacheRepository,RoomLyricsCacheRepository,RoomSyncMutationRepository}`、`search/{FtsQuerySanitizer,SearchCoordinator}`、`recommendations/DailyRecommendationStore*`、`OfflineDownloadStore`。

### 3.3 `:core:playback`、`:core:lyrics` & `:core:local-scanner`（均 0 Compose）
- **`:core:playback`**：`PlaybackController`、`PlaybackService`（双播放器原地晋升）、`PlaybackEngine` + 协作者（`QueueRestoreCoordinator`、`CrossfadeAndTicker`、`AudioOutputFallbackCoordinator`〔输出/DRM 恢复 + 插件 2 步 `excludeCodecs`/降质回退〕、`AutoplayQueueFeeder`、`LyricsMetadataPublisher`〔插件曲目外显歌词延后至 `STATE_READY`〕；驱动 `PluginSandboxKeepAlive`）、`PlaybackSpeedConfig`（上限 `3.0f` + 单播客倍速）、`PlaybackUiState`/`Analytics`/`Settings`（`STANDARD.bufferForPlaybackMs = 900ms`）；`cache/`（`PlaybackStreamUri`、`ChunkedRangeDataSource` 1 MiB 分段 Range + 200 OK 回退、`StreamResolvingDataSourceFactory` 含 403/410 单次刷新、`NextTrackStreamPreloader`、`AdaptiveNextTrackPrewarmer` ≤ 4 MiB RAM）；`stream/`（`PluginAdaptiveMediaSource` 原地更新元数据不撕毁 DRM、`PluginMediaDrmCallback`、`DrmZeroKeyIdFallback`、`SubsonicMediaSourceFactory`〔完整 `SimpleCache` 严格命中旁路，15s 预载绝不旁路〕、`PlaybackFailureDiagnostics`）；可选注入 `PluginDiagnosticLogger`；`download/`、`cpp/aaudio/`、`output/*`、`dsp/*`、`queue/`、`crossfade/*`、`sync/*`、`auto/*`、`media/probe/*`。
- **`:core:lyrics`**：`parser/*`（LRC/ELRC/TTML/SRT/Plain/Interlude）、`provider/*`（`@IntoSet` 优先级：OpenSubsonic 10 → `PluginLyricsProvider` 15 → Embedded 20 → AMLL 30 → LrcLib 40）、`repository/DefaultLyricsRepository`、`prefs/*`。
- **`:core:local-scanner`**：`LocalRootScanner`/`RoomLocalRootCatalog`、4 路增量解析、`LocalIsoAudioTrackReader`、`LogicalFileSlice`、`LocalHiFiTagReader`/`LocalContainerCopyrightReader`/`WavRiffTagReader` + 共享 `Id3v2TagDecoder`、`.m3u`、`LocalCueParser`、`.dsf`/`.dff`。

### 3.4 `:core:jelly`、`:core:liquidglass`、`:core:liquidmenu` & `:core:contextmenu`
- **`:core:jelly`（Layer-0）**：`JellyTimeScale`（`k'=k·f²`）、`JellyPhysics`、`JellyBloomTransition`、`JellyZoomTransitionMath`。
- **`:core:liquidglass`**：
  - `tuning/` & `tokens/`：`LiquidGlassTuning`（iOS 26 **Clear (`ULTRA_LIQUID_GLASS` 默认) / Tinted (`BALANCED_HAZE`)** 预设、全局模糊强度 `0%–200%` 缩放、暗色抗过曝无分支亮度压缩 roll-off 与解耦透镜色散）、`BottomBarBlurDefaults`、`LiquidGlassEnvironment`/`LiquidGlassTier`/`DynamicGlassTint`。
  - `optics/`：`LiquidGlassSafety`、`LiquidBackdropHost`、`LiquidSharedBlurredBackdrop`（全档位常驻共享条带 + 批处理合帧）、`BackdropLuminanceSampler*`、`LiquidGlassLensPrimitive` + `HalfResLiquidBackdropNode`（缓存 G2 `Outline.Generic` 裁剪）/`LiquidMorphVesselBackdropNode`（三层预烘焙零每帧模糊）/`ExteriorShadowPainter`/`LensShaders`（**API 33+ 两级混合金字塔：`1.0x` L0 锐利边缘 + `0.5x` Nyquist 无损 L1/L2 模糊 + `SrcOver` 免 `mask0`**、AABB/SDF 早退、FP16 预乘防 NaN）、`LiquidProgressiveBlur`（5/9-tap 低 sigma 快分支）、`LiquidSlidingLens`、`QuantizedBlurEffectPool`。
  - `physics/` & `components/`：`LiquidTouchMath`、`LiquidButtonState`/`Gesture`、`LiquidInteractiveHighlight`、`LiquidGlassSurface`/`Button`。
- **`:core:liquidmenu` & `:core:contextmenu`**：`:core:liquidmenu` 提供 `LiquidMenuAnchorTrigger*`/`LiquidMenuDragSession`/`LiquidMenuSurface`；`:core:contextmenu` 提供 `AmContextMenuHost` 与 `AM_CONTEXT_MENU_WIDTH_DP = 254dp`，托管 `mochi-compose` `MochiAnchoredMenuOverlay` 与 `GlassBody`（Metaball 水滴颈部、内容揭开模糊、`LiveScreenSpaceGlassNode` 菜单 Stage-1 均匀模糊 + 实时透镜折射，非实时 `GlassBody` 3 级 SDF 金字塔 + `MochiVarBlurShaderCache` 缓存、Cover/Detach 与三列快捷条）。

### 3.5 `:core:designsystem-am`、`:core:miniplayer` & `:core:lyrics-ui`
- **`:core:designsystem-am`**：`theme/`（`AppleMusicTheme`/`AmThemeMode`/`AmColors`/`AmTypography`/`AmShapesAndSpacing`/`ArtworkPaletteExtractor*`）、`motion/`（`AmMotion`/`AmJellyPhysics`/`AmSheetReboundPhysics`）、`mochi/`（`WeiloMochiThemeBridge` 全局向 Mochi 玻璃/菜单/浮层传播 Tinted/Clear 与模糊强度、`WeiloMochiControls*`/`Toast`/`Dialogs`/`Lists`/`MotionWidgets`/`Icons`）、`components/`（`AmBottomChrome*`〔含无小白条底距 `HIDDEN_PILL_MIN_BOTTOM_INSET_DP = 16dp` 与加粗搜索图标〕、`AmMiniPlayerChromeMotion`、`AmMarqueeText`、`AmElasticSlider`、`AmDynamicVolumeIcon`、`AmNowPlayingArtwork`、`AppleMusicCollapsingTopBar`、`AmNowPlayingEqualizerBars`）、`cover/`（Coil 3 去盐封面管线）、`fluid/`（`OklabColorMath`、`FluidArtworkBackground`/`Processor`）。
- **`:core:miniplayer`**：`MiniPlayerModels`、`MiniPlayerMorphEngine`、`MiniPlayerSheetState`、`MiniPlayerBar`、`UnifiedMiniPlayerHost`（同步无小白条底距与暗色抗过曝光学）。
- **`:core:lyrics-ui`**：`NowPlayingLyricsSlot`、`LyricsControlsAutoHide`、`LyricsFloatingActionControls`、`LyricsControlsSheet`、`AppleMusicLyricsView`、`LyricsSpringPlacement`、`LyricsDepthBlurPool`、`LyricsLineRow`、`Karaoke*`、`InterludeDotsRow`、`share/*`。

### 3.6 `:app` & `:benchmark`
- **入口、语言与壳层**：`AmPlayerApp`（`if (Process.isIsolated()) return`，严禁字段级 `@Inject`，主进程 `onTrimMemory` 级联清理）、`MainActivity`、`AppLocaleController`（Android 14+ `LocaleManager`）、`AppUiPreferences`（`ULTRA_LIQUID_GLASS` 透明默认 / `BALANCED_HAZE` 着色、`glass_blur_strength` `[0f, 2f]`、`AppLanguagePreference`）、`UiSettingsViewModel`、`AppleMusicAppShell`、`AppShellBrowseHost`、`AppShellOverlayHosts`（`BottomDock`/`ModalSheets`/`NowPlayingOverlay`）、`TrackSwipeActionRow`（右滑插播 `#626FFE`，左滑队尾 `#FF9F0A`）。
- **导航与容器转场 (`ui/navigation/`)**：`AppShellNavigationState`、`BrowseBackStack`、`BrowseNavigator`、`DockScrollMinimization`、**`AnchorCardTransition.kt`**（Phase 1 锚点卡片容器转场，采用 `Modifier.Node` `anchorCardSource` 懒注册每日推荐卡与资料库分类行）、**`IosParallaxNavTransition.kt`**（Phase 1 锚点转场 + Phase 2 预测性返回悬浮卡，单一无条件组合槽位防重建）、**`AlbumZoom*`**（`AlbumZoomController`/`TransitionHost`/`Math`/`Modifiers`/`TransitionState`：并行退场飞行 `MAX_RETIRING_FLIGHTS = 3`、C0 底层连续缩放、连续 `k<=4` 底层 `mochiBlur` 模糊、顶栏实时模糊一致与 `shouldProxySourceTopChrome` 门控）。
- **业务、页面与生态**：`ui/plugin/*`（插件管理/导入/三态登录/扩展/**`PluginDiagnosticLogExporter` 单/全插件脱敏日志分享与 SAF 导出**）、`ui/browse/*`（`PluginLibraryCoordinator` 代际令牌 + `try/finally` 防锁死） & `LibraryBrowseViewModel`、`DailyRecommendations*`（空态按需加载与防死锁刷新）、`ListenNowScreen`/`LibraryScreen`/`SearchScreen`/`AlbumDetailScreen`（动态 ≥100 轨号槽宽与统一 Mochi Tonal 动作圆钮）/`ArtistDetailScreen`/`PlaylistDetailScreen`/`PodcastDetailScreen`/`LocalFolderBrowserScreen`/`DetailCornerGlassControls`、`ServerManagementSheet`/`SettingsCenterSheet`（Clear/Tinted 风格、模糊滑块、全局插件日志导出）/`AppleMusicContextMenus`、`ui/player/*`（播放页/队列/HifiDspSheet/播客倍速/Dolby Atmos 中轴对齐矢量）、`widget/`、`shortcuts/`、`backup/` v5、`res/values{,-zh-rCN}/strings*.xml`（`BilingualLocalizationPurityTest` 锁死）、`debug/` 与 `release/` 空桩。
- **`:benchmark`**：`BenchmarkMockSubsonicServer`、`BenchmarkJourneys`、`BenchmarkJourneyContractTest`、`BaselineProfileGenerator`、`StartupAndMotionBenchmark`。

---

## 4. 七条核心端到端数据流

1. **认证、TOFU、多备容灾与 4 并发预算**：`Onboarding`/`AddServer` → `SubsonicUrlNormalizer` 保留子路径 → `TofuTlsManager` 主备指纹钉扎 → `getOpenSubsonicExtensions` 探活 → 动态盐/API Key + AES-GCM 持久化 → `ServerEndpointResolver` 按序主备容灾；全链路经 `SubsonicRequestBudget` 共享按服 **4 并发**与 `HttpRetryAfter` 退避。
2. **Room v14 SSOT + 可控全库同步 + 400k 曲库抗竞争**：UI 仅观察 Room `Flow`/`PagingData`，`PRAGMA busy_timeout = 10000`；`sourcePayloadJson` 支撑插件曲目无损透传。资料库根页/`ALL_ALBUMS`/搜索走轻量 `COUNT(*)` 解耦 `libraryOverview`，单曲走 Paging 3（200 轨窗口），艺人走索引 `UNION`；在线服默认开启按服可控的 `CatalogFullSyncRunner`（350ms 节流 + 429 退避 + `remote_keys` 续传 + `catalogGeneration` 栅栏）；插件源（`plugin:*`）禁全库同步，主页与搜索纯内存运行零写入目录表。
3. **Media3 三级音频路由、插件惰性解析与离线 206 校验**：
```mermaid
flowchart LR
    REQ["PlaybackStreamUri (含 qualityTier)"] --> ROUTE["UnifiedAudioDataSourceFactory"]
    ROUTE -->|"1. 永久下载(206校验/可取消)"| FILE["filesDir/offline_downloads"]
    ROUTE -->|"2. 离线模式"| CACHE_OFF["SimpleCache 只读 (0 网络)"]
    ROUTE -->|"3. 在线缓存"| CACHE_ON["cacheDir/audio_stream_cache"]
    CACHE_ON -->|"Miss"| COMP["StreamResolvingDataSourceFactory"]
    ROUTE -->|"4. timeOffset / NO_STORE / 试听 / DRM"| COMP
    COMP -->|"Subsonic"| NET["@StreamingOkHttpClient (4并发+退避)"]
    COMP -->|"plugin:* (403/410单次重解)"| PNET["StreamUrlResolver → @PluginOkHttpClient"]
    FILE & CACHE_OFF & CACHE_ON & NET & PNET --> EXO["ExoPlayer / Media3"]
    LOCAL["本地 SAF / CUE"] --> EXO
    EXO --> DSP["Direct / 32段PEQ"] --> OUT["AudioTrack / AAudio → 输出设备"]
    EXO --> SCROB["ScrobbleTracker (Persist-First)"] --> DBQ["Room pending_scrobbles"] --> WORKER["OfflineSyncWorker"]
```
4. **歌词自动预加载、负缓存与 120Hz 渲染**：`LyricsViewModel` 在起播/缓冲即预加载（插件音源延后至 `STATE_READY` 避让首帧取流，仅歌词面板显式可见时立即拉取；200ms 快速切歌去抖、点开 0ms 唤醒、冷启暂停维持 `CACHE_ONLY`）；`@IntoSet` 多源回退落库并维护负缓存；UI 由稳定 `PositionProvider` 驱动，`LyricsWaveSpringChain` GPU `translationY` 波浪弹簧（`112dp` `keepAliveZone`，0 `LookaheadScope`/热路径 `BoxWithConstraints`）+ `LyricsLineLayoutCache` + 4 槽 `KaraokeSweepShaderPool` + 封顶 `MAX_RENDER_BLUR_PX = 18f`（`1.5px` 步进/`TileMode.Clamp`）景深模糊池 + 歌词稳定期 ~5Hz `activeNowPlayingBackdrop` 节流 + 双 5s 自动隐藏；M4A 原文件探测延迟至打开音频质量弹窗按需触发并 LRU 缓存。
5. **分体底栏 4 态搜索 + 果冻/容器转场 + 统一 Liquid Glass 与全量 G2 圆角**：
   - **搜索 4 态**：常规 `[主页|资料库][🔍]` ↔ 搜索浏览 `[回原Tab][搜索框]`（MiniPlayer 原位、`7dp` 间距、不强弹键盘）↔ 输入态 `[搜索框][✕]`（隐藏左圆钮与 MiniPlayer，layout phase `offset` 零重组跟键盘）↔ 收键盘活跃态 `[回原Tab][搜索框][✕]`（恢复 MiniPlayer）。
   - **页面与播放页转场**：MiniPlayer ↔ 全屏播放页由单一 `MiniPlayerSheetState` + `MiniPlayerMorphEngine` 驱动等比飞行封面与 `finalizeCollapseHandoff` 同帧原子切换；每日推荐卡与资料库分类走 Phase 1 `AnchorCardTransition` 容器转场，支持 Phase 2 预测性返回悬浮卡（`IosParallaxNavTransition` 单一组合槽位零重建）；专辑卡走 `AlbumZoom`（支持最多 3 路并行退场、C0 底层连续缩放、连续 `k<=4` 底层模糊与顶栏实时模糊一致）。
   - **Liquid Glass 分层隔离与全量 G2 圆角**：Layer 0（稳定弹窗/全屏展开停录）、`topBarBackdrop`（`maxRecordHeightPxProvider` + 滚停门控）、详情页、弹层/设置页（`ProvideWeiloMochiBackdrop` + `LocalModalBackdropDemandTracker`）与播放页独立维护 `LiquidBackdrop`；默认 **Clear（透明）**（可选 **Tinted**）+ **0%–200%** 模糊滑块；API 33+ 两级混合金字塔（`1.0x` L0 锐利边缘 + `0.5x` L1/L2 模糊 + `SrcOver` 免 `mask0`）配合全仓 `MochiContinuity` 凸路径 G2 圆角、抗过曝 roll-off 与防递归守卫，全程 120Hz 通透零闪烁。
6. **每日推荐与多端云同步**：
   - **纯函数排序（v3）**：融合事件、收藏/歌单及服务器 `playedAtEpochMs`/`userRating`（`max()` 去重），永久 `DISLIKE` 不受 90 天窗口限制始终硬过滤；24 首按「前 6 探索 + 熟悉 10/邻近 8 交替」排布，严控艺人/专辑/流派上限与近 7 天轮换，按流派占比做专属度折减；点踩/秒切/短试听累积负分（已喜欢休 21 天，未喜欢 90 天冷却），过滤未交互 Remix/Live/伴奏/Demo，歌单曲 30 天硬排除、新曲 30 天/熟悉曲 7 天冷却后线性恢复；本地定向召回走索引 rowid 窗口。
   - **04:00 跨日与隐私锁**：逻辑日由 `DailyRecommendationRollover` 按本地 04:00 切分，当日快照落盘 Room 零重建；服务器信号 6h 节流刷新；`DailyRecommendationCloudSync` 维护隐藏私有歌单 **`WeiloX·每日推荐`**（按 `alg→ord→at→gen` 幂等收敛，离线待补报落 `SharedPrefsDailyRecommendationPendingSyncStore`）与 **`WeiloX·不推荐`**（双向同步永久 `DISLIKE`），全程强制 `!isPublic`，写后若检出公开立即在 `NonCancellable` 锁回私有并抛 `PlaylistPrivacyException`。
7. **隔离插件音源、一级播客与扩展**：SAF/URL/确认式 `weilox://install-plugin` 经 `:source_sandbox` 预检（`<= 4 MiB`/64 文件/禁二进制/42 项钩子）落盘 `noBackupFilesDir/weilox_plugins/`（`registry.json` v5 支持同名原地升级保凭据）；出站经 `OkHttpPluginHttpProxy` 做白名单/SSRF、跨主机脱敏、并发/429 节流与单飞去重；自适应/DRM 流走纯内存 ≤ 4 MiB 预热并旁路磁盘缓存。一级播客（`ep_`）绕过 LX 增强器、禁 Crossfade/Scrobble/音乐推荐、支持 `-15s/+30s`、最高 `3.0×` 与单播客倍速、Show Notes 兜底及 SWR 快照；支持自定义资料库/搜索页签与主页货架。

---

## 5. 核心动效参数、Motion Lab 与 120Hz/低发热红线

### 5.1 现行核心物理与几何参数

| 组件 / Token | 关键参数 | 用途 |
| :--- | :--- | :--- |
| `AmShapesAndSpacing` / `AmBottomChromeMath` | `tabBarHeight = 54dp`, `miniPlayerHeight = 44dp`, `gap = 7dp`, 滚缩 `44dp` 齐高；`HIDDEN_PILL_MIN_BOTTOM_INSET_DP = 16dp` | 分体底栏与 MiniPlayer 几何（含隐藏手势条安全高度） |
| `ContextMenuModels` | `AM_CONTEXT_MENU_WIDTH_DP = 254dp` | iOS 26 上下文菜单标准面板宽度（配合 Metaball 水滴颈部与内容揭开模糊） |
| `TrackSwipeActionMath` | 右滑插播 `#626FFE` + 白图标；左滑队尾 **`#FF9F0A`** + 白图标 | 单曲列表双向滑动加队统一配色 |
| `DOCK_SEARCH_MORPH` / `AUX_CIRCLE` | `ζ=0.85, k=340` / `ζ=0.88, k=420` | 底栏搜索框展开收拢与左圆钮/`✕` 显现 |
| `AmMiniPlayerChromeState` | 收起 X `0.72/0.42s` → `+60ms` Y+X `0.76/0.49s`；展开 Y `0.72/0.35s` → `+60ms` X+Y `0.72/0.42s` | MiniPlayer 常规 ↔ 滚动内联双通道形变 |
| `MiniPlayerExpand` / `Collapse` / `QuickSettle` | 拖拽释放 `0.88/92`（快滑至 `148`）/ `0.88/280`；程序化 `1.2x`（`k'=1.44k`） | MiniPlayer ↔ 全屏播放页果冻形变 |
| `TabLensSpring` / `DOCK_PRESS_RELEASE` | `0.80/140` / 临界阻尼 `1.0/220` | 底栏折射滑块与按压释放防二次反弹 |
| `PagePushSpring` / `Pop` | `0.98/310` / Pop `0.98x ≈ 304` | iOS 视差推入返回（含 Phase 2 预测性返回悬浮卡） |
| `AnchorCardTransition` / `JellyZoomTransitionMath` | 锚点卡片容器转场（每日推荐/资料库分类）；AlbumZoom Open `1.20/759` / Close `1.20/327` / Fling `0.95/160`（并行退场 `<=3`，`k<=4` 连续底层模糊） | 卡片容器展开/收起与专辑共享封面缩放 |
| `LyricsSpringPlacement` | `0.90/165` + `+50ms`/行（上限 `400ms`） | `LyricsWaveSpringChain` GPU 位移逐行歌词波浪级联 |
| **慢放公式 (`JellyTimeScale`)** | $k' = \max(k \cdot f^2,\ 0.5)$，阻尼比 $\zeta$ 恒定 | Motion Lab `0.25x / 0.5x / 1.0x` 保形慢放 |

- **Motion Lab**：Debug APK 点击顶部 HUD **`LAB`** 进入 7 个隔离场景（1–6 动效调参 + 第 7 场景组件一致性对照页）；Release 源集空桩，R8 0 字节残留。
- **Android 15/16/17 & ColorOS 适配**：`HighRefreshRate` 前台锁高刷、`onStop()` 释放并清图片缓存；`PromotedOngoingCompat` 适配 Android 16+ 实况通知；`ColorOsLyricInfoFormatter` 驱动 ColorOS 15–17 流体云时间轴歌词（0 轮询）；「锁屏歌词」经 `LockscreenLyricsTimeline` 事件驱动更新副标题并在解锁/息屏恢复；`StatusBarLyricsBridge` 兼容 Lyricon/SuperLyric/LyricGetter/Flyme（默认关 0 IPC）；`ColorOsKeepAliveHelper` 跳转电池白名单。

### 5.2 120Hz 零掉帧与低发热红线（不可违背）

1. **零高频顶层重组、零 `composed{}` 热点与零滚动期坐标遍历**：进度、弹簧、亮度与 IME 高度经稳定 lambda 延迟到 `graphicsLayer`/`offset { }`/`drawBehind` 读取；列表卡片（`albumZoomSourceArtwork`、`anchorCardSource`、`LiquidMenuAnchorTrigger`）一律用 **`Modifier.Node`** 零空闲 `graphicsLayer`，`onPlaced` 仅缓存 `LayoutCoordinates`，点击/长按/转场时再算 `boundsInRoot()`，`onDetach()` 清理注册；转场宿主（`IosParallaxNavTransition`）须保持单一无条件组合槽位，禁止按模式 `if/else` 拆毁子页状态。
2. **单 Pass 录制、两级混合金字塔玻璃与 GPU 凸路径 G2 圆角**：Layer 0 `FreezableLayerBackdropNode` 单 Pass 录制并锁 `scale = 1.0f`；`topBarBackdrop` 启用 `maxRecordHeightPxProvider` 裁剪与滚停门控；`AppShellBrowseHost` 在全屏展开与弹窗遮挡下停录底层，弹层与设置页经 `LocalModalBackdropDemandTracker` 按需激活；API 33+ WeiloX 与非实时 Mochi `GlassBody` 用**两级混合金字塔（`1.0x` L0 锐利边缘 + `0.5x` L1/L2 模糊 + `SrcOver` 免 `mask0`）**与 AABB/SDF 早退（底栏三胶囊全档位共用 `LocalSharedBlurredBackdrop` 并批处理合帧，`LiquidMorphVesselBackdropNode` 三层预烘焙零每帧模糊，`LiveScreenSpaceGlassNode` 走 `0.5x` Stage-1 + 实时折射），静置跳过重烘焙；AGSL 守预乘 Alpha 与 FP16 防 NaN；全应用采用 `MochiContinuity` 凸路径 G2 圆角（0.5px 量化 128 槽 LRU + 2-hit 过滤，Skia `isConvex=true` 零 CPU Path Mask 上传）。
3. **重型底栏跨 IME 常驻、纵向门控与遮挡停采**：`AmSplitGlassBottomDock` 在键盘弹起期间常驻挂载仅靠偏移/透明度切换；`browseNestedScrollConnection` 仅纵向滚动触发底栏亮度采样（横滑零回读），全屏播放页遮挡后 `canSampleBackdrop` 暂停采样。
4. **单 Pass GPU 模糊、低耗流体、遮挡停摆、沙箱动态保活/45s 归零与 `onTrimMemory`**：复用 `rememberQuantizedBlurEffectPool()`，歌词景深模糊封顶 `18f`（`1.5px` 步进/`TileMode.Clamp`）退场归零；`FluidArtworkProcessor` 合成 `RGBA_F16` `48×48` 流体纹理，歌词稳定期 `activeNowPlayingBackdrop` ~5Hz 节流；遮挡/后台/暂停态停摆跑马灯、EQ 柱与流体时钟确保静置 ≈0 帧；`:source_sandbox` 活跃插件播放期保活 10 分钟、暂停/停止/切非插件源后 45s 解绑归 0 MB，`AmPlayerApp.onTrimMemory` 级联清缓存；Room 大库估算走 `WITH` CTE + 单飞合并。
5. **不降级玻璃白闪**：形变与转场期间保持连续液态玻璃，依靠安全钳位、空 `lensEffect` 回退与递归守卫防闪烁崩溃。
6. **APK 体积与并发预算**：Release `arm64-v8a` `< 30 MB`（含 FFmpeg `.so` 与 Baseline Profile）；单服跨通道并发严格 **`<= 4`**（`SubsonicRequestBudget`）。

---

## 6. 常用构建、测试、无头模拟器与发布一键命令

```bash
# 1. 模块边界硬校验 + 全模块 JVM 单元测试（聚合 verifyModuleBoundaries 与全部 19 个测试模块）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyJvm --no-daemon

# 2. 本地默认仅编译 Release + lintVitalRelease（存在未入库 keystore.properties 时自动正式签名；仅调试/Motion Lab 必要时再编 :app:assembleDebug）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :app:assembleRelease :app:lintVitalRelease --no-daemon

# 3. 无头模拟器后台启动（必带 -no-window；或直接复用 scripts/run-emulator-test.sh）
"$ANDROID_HOME/emulator/emulator" -avd amplayer_api35 -port 5554 \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot

# 4. 模拟器/真机必跑性能与功耗验收（严禁裸 adb，必带 -s <serial>）
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-x86_64-release.apk
adb -s emulator-5554 shell am start -W -n com.amplayer.navidrome/.Launcher8ManW2
adb -s emulator-5554 shell "dumpsys gfxinfo com.amplayer.navidrome reset && sleep 3 && dumpsys gfxinfo com.amplayer.navidrome | head -n 30"
adb -s emulator-5554 shell "PID=\$(pidof com.amplayer.navidrome); top -b -n 2 -d 1 -H -p \$PID | head -n 20; dumpsys meminfo com.amplayer.navidrome | head -n 25"
adb -s emulator-5554 logcat -d | grep -cE 'FATAL EXCEPTION|Fatal signal|ANR in com\.amplayer\.navidrome|SQLiteConnectionPool'

# 5. 默认仅 git push origin main；仅用户明确要求发布 GitHub Release 时再手动触发：
gh workflow run "Build APK" --ref main -f build_variant=release -f run_unit_tests=true -f publish_release=true -f release_notes="<简要更新说明>"

# 6. 校验纯引擎 0 Compose 依赖
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :core:plugin-runtime:dependencies :core:playback:dependencies :core:lyrics:dependencies \
  :core:local-scanner:dependencies :core:subsonic:dependencies :core:database:dependencies \
  --configuration releaseRuntimeClasspath --no-daemon | grep -i compose || echo "ZERO_COMPOSE_VERIFIED"

# 7. 本地 JVM QuickJS 沙箱校验社区插件与一键打包
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg --no-daemon
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip --no-daemon
```

---

## 7. 新功能架构落位与高频扩展 Cookbook

### 7.1 模块落位决策矩阵

| 新增功能类型 | 归属模块 | 硬性约束 |
| :--- | :--- | :--- |
| 纯领域模型 / 枚举 | `:core:model` | 0 Android 依赖，同步登记 `compose_stability_config.conf` |
| 音源抽象与插件宿主契约 | `:core:source` | 纯 JVM（仅依赖 `:core:model`），0 Android/Compose/OkHttp/Room/Media3 |
| 插件沙箱、JS 垫片与加密存储 | `:core:plugin-runtime` | **0 Compose/Room/Media3**；严禁内置任何第三方平台域名/脚本/签名逻辑 |
| 纯 JVM 媒体容器/二进制遍历 | `:core:media-container` | 0 Android/Compose/`:core:model` 依赖 |
| 通用弹簧 / 曲线 / 转场数学 | `:core:jelly` | Layer-0，0 业务/设计系统/Hilt/M3/`backdrop` 依赖 |
| 光学折射 / 玻璃原语 / 模糊池 | `:core:liquidglass` | 全仓唯一允许接触 `com.kyant.backdrop.*` 的模块 |
| 独立动效/浮层交互模块 | `:core:liquidmenu` 或新建 `:core:<feature>` | 优先仅依赖 `:core:liquidglass`（透传 `:core:jelly`），复用 `build-logic` |
| 跨 Android 模块共享协程限定符 | `:core:common` | 0 Compose/Room/Media3/OkHttp |
| 纯后台/扫描/解析/音频/同步引擎 | `:core:{subsonic,database,playback,lyrics,local-scanner}` | **严格 0 Compose**，在线并发 `<= 4`，本地与在线严格隔离 |
| 跨页通用组件 / 图标 / 主题 | `:core:designsystem-am` | 不引入业务页或 Room/Playback 依赖 |
| 页面组装 / 路由 / ViewModel / 入口 | `:app`（薄壳） | 单文件目标 300–500 行，新状态域建独立 State Holder / ViewModel |

### 7.2 高频扩展要点
- **插件改动必同步双语插件指南**：涉及契约、垫片、网络/DRM/自适应流、预热或插件 UI/导航行为时，先在 `:core:source` 声明契约并补齐 `InProcessQuickJsEngine` + `MockWebServer` JVM 单测，同步更新 [docs/PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md)、[docs/PLUGIN_DEVELOPMENT_GUIDE.en.md](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md) 及 SDK Schema/`weilox-plugin.d.ts`/demo，运行 `verifyPluginScript` / `packPluginZip`。
- **新增 OpenSubsonic 接口**：`SubsonicDtos`（全字段默认值）→ `SubsonicMappers` → `SubsonicApiClient` → `DefaultSubsonicApiClient`（经 `httpExecutor.execute` 继承动态盐与容灾）→ `MockWebServer` 单测。
- **新增 Room Schema 迁移**：Entity/DAO 必须含 `serverId` → 升版本号 → `DatabaseMigrations.kt` 显式 SQL（禁破坏性迁移）→ `clearServerData()` 同步清理 → 导出并核对 `schemas/*.json`。
- **新增 `@IntoSet` 歌词源 / 状态栏歌词 Sink**：歌词源在 `:core:lyrics/provider/` 实现并 `@IntoSet` 绑定（外部源受开关门控）；状态栏 Sink 在 `:core:playback/lyrics/StatusBarLyricsSinks.kt` 实现，`runCatching` 包裹 IPC 并默认关闭 0 IPC。
- **新增 Jelly + LiquidGlass 浮层动效**：实现 Layer-0 `JellyOverlayTransition` 并通过 `CompositionLocal`/插槽注入，统一消费 `LocalJellyTimeScale` 与 `rememberReducedMotion()`，复用 `rememberQuantizedBlurEffectPool()`。
- **交付闭环**：JVM 单测全绿 → 架构边界与 `lintVitalRelease` 通过 → 本地 `arm64-v8a` APK → 性能/功耗/0 崩溃验收 → 同步本文档 → 默认仅推送 `origin/main`（仅用户明确要求时手动触发 GitHub Release）。
