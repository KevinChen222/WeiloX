# WeiloX — 架构与开发指南

> 本文档面向所有参与 **WeiloX**（原生 Android Navidrome / OpenSubsonic、本地无损与隔离插件音源客户端）的开发者与 AI 代理。通读一次即可掌握固定工作节奏、20 模块依赖边界、全量源码结构、核心数据流、动效/光学参数、性能红线与构建发布命令。面向社区插件开发者的 100% 独立外部协议规范与净室模块化 SDK 另见 [docs/PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md)、[docs/plugin-sdk/plugin.manifest.schema.json](docs/plugin-sdk/plugin.manifest.schema.json) 与 [docs/plugin-sdk/demo-plugin-pkg/](docs/plugin-sdk/demo-plugin-pkg/plugin.json)。

---

## 0. 新会话开工速查（硬性工作节奏，必读）

> - 若仓库根目录存在本地未入库的 `DEVELOPER_GUIDE.local.md`（受 `.gitignore` 忽略），本机开发与 AI 协作时请**一并读取并遵守**其中的本机交付、设备调试与子代理协作约定；切勿将本机路径、端口、密钥或私有工作流写回本公开文档。
> - **文档保鲜与防截断纪律（硬性）**：**每次功能/架构/配置更新都必须同步更新本文档**；**凡涉及插件相关的任何更新（契约、运行时、网络/DRM/自适应流、预热或插件 UI/导航行为）均必须同步更新中英双语插件开发指南（[docs/PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md) / [docs/PLUGIN_DEVELOPMENT_GUIDE.en.md](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md)）及对应 SDK 类型/Schema**；更新时必须顺手排查并**删去已过时、被替代或重复的旧条目**，用现行架构与结论替换历史过程，以单次读取零截断、要求表达清晰完整为准（建议控制在 **500 行以内**），避免文档无限膨胀。

1. **当前版本与自动递增**：当前版本 **`2.0.46`**（`versionCode = 111`，`app/build.gradle.kts`；`GeneratePluginHostVersionTask` 自动同步 `DEFAULT_HOST_VERSION`）。后续日常代码/功能/动效更新交付时，自动递增 `versionName` 末位并同步 `versionCode` **`+1`**，且必须同步更新并精简本文档。
2. **标准构建与发布顺序**：
   - ① 本地运行全模块/相关模块 JVM 单测，编译 `arm64-v8a` Debug + Release APK（含 `:app:lintVitalRelease`）；本地存在未入库的 `keystore.properties`（或对应 `SIGNING_KEYSTORE_*` 环境变量）时，`:app:assembleRelease` 自动使用正式发布 Keystore（v2+v3）签名，与 GitHub Release 保持同签；未配置时回退 `debug` 签名，CI 侧由仓库 `SIGNING_KEYSTORE_*` Secrets 重签；
   - ② 同步更新 `DEVELOPER_GUIDE.md`（删除过期旧述，已实现功能直接融入主体架构章节），提交时在 commit 信息中简要说明本次更新内容，并**默认仅推送至 `origin/main`**（https://github.com/KevinChen222/WeiloX），**不自动或默认触发 `gh workflow run "Build APK"`**；
   - ③ **仅在用户明确要求发布 GitHub Release 时**，再手动触发 GitHub Actions `Build APK`（`workflow_dispatch`，`publish_release=true`）：强制执行 `:app:lintVitalRelease`、校验正式签名与证书 SHA-256（拒签 Debug 证书）、防覆盖既有 tag 并走草稿→校验→发布流；`-f release_notes="..."` **须完整汇总自上一个已发布 GitHub Release 版本至当前版本之间的全部更新简要内容**（仅附 Release APK + `SHA256SUMS.txt`；CI 严禁添加 `push`/`pull_request` 自动触发）。
3. **模拟器与真机性能/功耗验收纪律**：
   - 多设备并存时**严禁执行裸 `adb`**，所有操作必须显式带 `-s <serial>`（模拟器如 `-s emulator-5554`）；[scripts/run-emulator-test.sh](scripts/run-emulator-test.sh) 强制严格绑定目标 `emulator-*` 序列号、不跨设备回退。启动模拟器**必须带 `-no-window` 后台无头运行**并用守护进程启动避免回收。
   - **必跑性能与功耗红线核查**：安装启动 + 新增功能生效 + 主页上下/左右滑动 `framestats` + **前台静置 3–5s `gfxinfo`（`≈0` 帧）与 `top -H` 逐线程 CPU 归零** + `logcat` **`0` 崩溃 / `0` ANR / `0` 条 `SQLiteConnectionPool` 阻塞警告** + `dumpsys meminfo` 内存水位核查。
4. **视觉/动效与净室安全纪律**：
   - 修改或修复 UI 控件与动效时，先检查 `third-party/mochi-compose` 既有实现（如 `MochiTabBar`/`TabBarAccessory`、`MochiBlurText`、`MochiMotionTokens` 等），优先复用其逻辑与动效规范。
   - WeiloX 拥有独立成熟的自有视觉与动效体系，不设第三方应用标杆。凡视觉、交互或动效细节未明确，**先向用户索要短参考视频逐帧对齐再动手**，严禁臆测。
   - 全部功能净室独立 Kotlin/Compose 编写；严禁将真实服务器密码、API Key、本机路径、本机端口、keystore 凭据或私网/Tailscale IP 写入仓库。

---

## 1. 项目定位、工具链锁定与核心避坑

- **品牌与升级兼容**：正式名 **WeiloX**（开源协议 `GPL-3.0-or-later`，内置 FFmpeg 8.1.2 采用 `LGPL-2.1-or-later` 并随仓提供源码与构建脚本）；全链路网络请求统一上报 `User-Agent: WeiloX/<versionName> (Android)`、`X-Client: WeiloX` 与 OpenSubsonic 参数 `c=WeiloX`。为保证平滑覆盖升级与数据零损，刻意保留既有 `applicationId`（`com.amplayer.navidrome`）、包名、插件前缀 `amplayer.*` 与 Room 库名。
- **核心架构特征**：100% Jetpack Compose + iOS 26 / Mochi Compose（`third-party/mochi-compose` Apache-2.0/MIT 净室 Composite Build，全局 Cresto 越界回弹、平滑渐隐遮罩与四态主题揭开动效，全仓 0 M3 控件残留）+ **全局中英双语**（Android 14+ 原生 `LocaleManager` 实时切换、默认跟随系统、6 模块 1,761 组 EN/ZH-CN 资源 100% 对齐且由 `BilingualLocalizationPurityTest` 回归锁死，插件免重装动态重本地化）+ Room v14 SSOT（含无损 `sourcePayloadJson` 透传）+ Paging 3 + FTS4 + 隔离插件音源运行时（`:core:source` 纯 JVM 契约 + `:core:plugin-runtime` `isolatedProcess` QuickJS 沙箱与 45s 空闲自动解绑归 0 MB + Keystore AES-256-GCM 加密凭据，纯开源宿主零内置第三方音源）+ Media3 ExoPlayer（`MediaLibraryService` 与 Compose 零耦合，支持通用净室 HLS/DASH + Android `MediaDrm` Widevine/ClearKey 与 `acquireDrmLicense` 钩子、自研 `libweilox_aaudio.so` AAudio MMAP/Bit-Perfect 输出与 32 段 PEQ DSP 链）+ 实时光学液态玻璃（`:core:liquidglass` 私有封装 `kyant0:backdrop:1.0.6`）+ Layer-0 果冻物理（`:core:jelly`）+ 60/120fps 逐字歌词 + Debug 工具 R8 零字节残留。

### 1.1 锁定工具链（`gradle/libs.versions.toml`）

| 组件 | 锁定版本 | 说明 / 避坑 |
| :--- | :--- | :--- |
| **JDK / Gradle** | **JDK 17** (`/usr/lib/jvm/java-17-openjdk-amd64`) | 统一使用 `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew ... --no-daemon` |
| **Android SDK / AGP** | `compileSdk 36` / `targetSdk 35` / `minSdk 34`（Android 14+）/ AGP `8.13.2` | 启用 R8 Full Mode、`nonTransitiveRClass`；`configuration-cache=false` |
| **Kotlin / KSP / Compose** | Kotlin `2.3.21` / KSP `2.3.14` / Compose BOM `2026.05.01` (`1.11.2`) | K2 + Strong Skipping；挂载 `compose_stability_config.conf` |
| **Hilt** | `2.58` (`androidx.hilt` `1.3.0`) | `AndroidHiltConventionPlugin` 强制对齐 `kotlin-metadata-jvm:2.3.21` |
| **Media3 / Room / Paging** | Media3 `1.11.1`（含 `exoplayer-hls`/`exoplayer-dash`）/ Room `2.8.5` (`exportSchema=true`) / Paging `3.4.2` | 禁用 `fallbackToDestructiveMigration()` |
| **OkHttp / Coil 3** | OkHttp `5.3.2` / Coil `3.5.0` | 共享连接池 + 去盐封面缓存 |
| **视觉 / 歌词 / 基准** | Capsule `2.1.3` / Backdrop `1.0.6` / Mochi `0.3.0`（`third-party/mochi-compose` Apache-2.0/MIT Composite Build，`kotlinx-collections-immutable:0.5.2`）/ Lyrics `0.5.1 & 1.0.19` / Glance `1.2.0` / Benchmark `1.5.0` | **切勿单独升级** `coil3>=3.6`、`backdrop>=2.x`、`lyrics-ui>=2.x`、`hilt>=2.59`（均需 AGP 9 + SDK 37）；`mochi-compose` 以净室 Apache-2.0 `kyant0:backdrop` 实现替换专有着色器 |
| **插件沙箱运行时** | `quickjs-kt` `1.0.5`（含 JVM 单测用 `quickjs-kt-jvm`）/ Jsoup `1.24.1` | 仅限 `:core:plugin-runtime` 依赖；Android 端运行于 `isolatedProcess` `:source_sandbox`（45s 空闲解绑），JVM 单测自动解压宿主原生库运行同构引擎 |

---

## 2. 20 模块全景拓扑与硬性架构边界

### 2.1 模块依赖图

```mermaid
flowchart TD
    APP[":app (Shell, UI, ViewModels, Plugin UI, Widgets, Shortcuts, Backup v5, Debug Lab)"]
    BENCH[":benchmark (Macrobenchmark & BaselineProfile)"]

    MINI[":core:miniplayer (MiniPlayerBar, MorphEngine, SheetState, UnifiedHost)"]
    CTX[":core:contextmenu (WeiloX Context Menu Adapter over :core:liquidmenu)"]
    LM[":core:liquidmenu (Standalone Liquid Menu Engine, Droplet, Sliding Lens)"]
    LYRUI[":core:lyrics-ui (Dynamic Lyrics UI, Physics, Share Card, AutoHide)"]
    DS[":core:designsystem-am (Theme, BottomChrome, Fluid AGSL, Coil 3, Motion)"]
    LG[":core:liquidglass (Liquid Glass Optics, BlurPool, Touch Physics, Buttons)"]
    JLY[":core:jelly (Layer-0 Pure Jelly Physics, TimeScale, Bloom & Zoom Math)"]
    LS[":core:local-scanner (0-Compose Multi-Folder Scan, 4-Way Parse, CUE/M3U)"]
    LYR[":core:lyrics (0-Compose Parsers, @IntoSet Providers incl. Plugin, Room Cache)"]
    PB[":core:playback (0-Compose Media3 Service, StreamResolving, Cache, Offline, DSP)"]
    DB[":core:database (Room v14 SSOT, Paging 3, FTS4, Recommendations, Local Playlists)"]
    SUB[":core:subsonic (OpenSubsonic REST, Auth, TOFU TLS, 4-Slot Budget, PluginOkHttp)"]
    PR[":core:plugin-runtime (0-Compose Isolated QuickJS Sandbox, Shims, Auth, Keystore)"]
    SRC[":core:source (Pure JVM MusicSource, PluginManager, Stream & Auth Contracts)"]
    REC[":core:recommendations (Pure JVM Daily Recommendation Ranker, 0 Android Deps)"]
    MC[":core:media-container (Pure JVM ISO BMFF & WAV Artwork Reader, 0 Android Deps)"]
    COM[":core:common (0-Compose Shared Coroutine Qualifiers & ApplicationScope)"]
    MDL[":core:model (Pure JVM Domain Models, 0 Android Deps)"]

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

> `:core:common` 可被任意 Android 模块按需依赖；以上 20 模块拓扑与零循环约束由根任务 `verifyModuleBoundaries`（`amplayer.module.boundaries`）在构建期硬校验。

### 2.2 模块职责与硬性边界矩阵

| 模块 | 约定插件 | 直接依赖 | 硬性边界约束 |
| :--- | :--- | :--- | :--- |
| `:core:model` | `amplayer.jvm.library` | 无 | **纯 Kotlin JVM，0 Android 依赖**；全部模型在 `compose_stability_config.conf` 标记 Stable |
| `:core:source` | `amplayer.jvm.library` | `api(:core:model)` | **纯 Kotlin JVM，0 Android / 0 Compose / 0 OkHttp / 0 Room / 0 Media3 依赖**；定义 `MusicSource`、`SourceRegistry`、`PluginManager`、`StreamUrlResolver`、`ArtworkUrlResolver`、`PluginLyricsResolver`、`PluginSessionIsolator` 与三态认证/流契约 |
| `:core:plugin-runtime` | `android.library`, `hilt`, `serialization` | `api(:core:source)`, `api(:core:model)`, `impl(:core:common)` | **严格 0 Compose / 0 Room / 0 Media3 依赖**；承载 `isolatedProcess` QuickJS 沙箱（`:source_sandbox`）、AIDL + PFD 管道、双看门狗、OkHttp 代理、JCA/Jsoup 垫片、MusicFree/LX 适配器、三态认证协调器与 Keystore AES-256-GCM 加密存储 |
| `:core:media-container` | `amplayer.jvm.library` | 无 | **纯 Kotlin JVM，0 Android / 0 Compose / 0 `:core:model` 依赖**；承载 ISO BMFF 容器遍历、`WavEmbeddedArtworkReader`、FLAC `CUESHEET`/`PICTURE`/Vorbis 解析与 DSF/DFF 头部读取 |
| `:core:recommendations` | `amplayer.jvm.library` | `impl(:core:model)` | **纯 Kotlin JVM，0 Android / 0 Compose / 0 DB 依赖**；纯函数每日推荐排序器（全量事件偏好、永久 `DISLIKE` 硬过滤与扣减、多维去重及按日确定性分道）与定向召回规划 |
| `:core:common` | `android.library`, `hilt` | 无 | **0 Compose / 0 Room / 0 Media3 / 0 OkHttp**；承载全仓共享协程限定符（`@ApplicationScope`/`@IoDispatcher`/`@DefaultDispatcher`/`@MainDispatcher`）与 `CommonCoroutinesModule`；允许被各 Android 模块按需依赖 |
| `:core:jelly` | `android.library`, `library.compose` | 无 | **Layer-0 纯物理底座**：0 `:core:designsystem-am`/`:core:model`/Hilt/M3/Coil/`backdrop` 依赖；收口 `JellyTimeScale`（`k'=k·f²`）、`JellyPhysics`、`JellyBloomMath`、`JellyZoomTransitionMath` |
| `:core:subsonic` | `android.library`, `hilt` | `api(:core:model)`, `impl(:core:source)` | OpenSubsonic 协议、动态盐/API Key 鉴权、TOFU TLS、有序多备用线路容灾、按服跨线路统一 **4 并发**预算、同专辑封面复用缓存、独立 `@PluginOkHttpClient` 与可选 `ArtworkUrlResolver` 桥接；0 UI/DB 依赖 |
| `:core:database` | `android.library`, `hilt`, `room` | `api(:core:model)`, `api(:core:subsonic)` | Room v14 SSOT（35 表/18 DAO，禁用破坏性迁移）；按 `serverId` 隔离；含 `songs`/`albums`/`artists`/`playlists` 无损 `sourcePayloadJson` 列、`songs.playedAtEpochMs`、每日推荐 7 表、`local_folder_nodes`、`cache_freshness_ledger`、`song_lyrics_user_offsets`、`remote_track_probe_cache`、专辑版权/发烧字段、设备本地歌单、`PUBLISHING`/`DELETING` 与 `pending_scrobbles` |
| `:core:playback` | `android.library`, `hilt` | `api(:core:model)`, `api(:core:database)`, `impl(:core:source)`, `impl(:core:subsonic)`, `impl(:core:media-container)` | **严格 0 Compose 依赖**；独立前景 `MediaLibraryService`、Subsonic + 插件复合惰性流解析（`StreamResolvingDataSourceFactory` 含 HTTP 403/410 单次刷新）、AAudio MMAP/低延迟与 Android 14+ Bit-Perfect 输出、蓝牙编码观测、外设独立配置、全套 DSP、DSD/WavPack/APE 解码、双层缓存/离线、Scrobble 与 Android Auto |
| `:core:lyrics` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:source)`, `impl(:core:subsonic)`, `impl(:core:database)` | **严格 0 Compose / 0 `:core:designsystem-am`**；多格式解析器、Hilt `@IntoSet` 多源回退（含优先级 15 `PluginLyricsProvider` 与 YRC 逐字解析）、Room 缓存 |
| `:core:local-scanner` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:database)`, `impl(:core:lyrics)`, `impl(:core:media-container)` | **严格 0 Compose / 0 `:core:designsystem-am`**；本地多文件夹清单、4 路增量扫描、75fps 整数帧 CUE/FLAC 内嵌 `CUESHEET`、ReplayGain/发烧标签与 `.dsf`/`.dff` 发现；与在线服隔离 |
| `:core:liquidglass` | `android.library`, `library.compose` | `api(:core:jelly)` | **底层液态玻璃光学引擎**：0 业务/设计系统/Hilt/M3/Coil/Haze 依赖；**全仓唯一私有封装 `kyant0:backdrop:1.0.6` 模块**，下游 0 `com.kyant.backdrop.*` 泄漏 |
| `:core:liquidmenu` | `android.library`, `library.compose` | `api(:core:liquidglass)` | 独立浮层菜单引擎（按压泛光、拖拽直开/滑选、水滴形变、统一滑选透镜与橡皮筋面板）；0 设计系统/业务/Hilt/M3 依赖 |
| `:core:designsystem-am` | `android.library`, `library.compose`, `hilt` | `api(:core:model)`, `api(:core:liquidglass)`, `api(mochi-compose/icons)`, `impl(mochi-ios/:core:source/:core:subsonic/:core:media-container)` | 主题/字体/色彩/封面管线、Mochi iOS 26 适配层（`mochi/`）、分体底栏（含 4 态搜索变形）、AGSL 流体背景与 `AmMotion`/`AmJellyPhysics` 兼容门面 |
| `:core:miniplayer` | `android.library`, `library.compose` | `api(:core:designsystem-am)` | 独立迷你播放器与单容器果冻形变宿主；0 `backdrop`/Room/Subsonic/Playback/Hilt 依赖 |
| `:core:contextmenu` | `android.library`, `library.compose` | `api(:core:liquidmenu)`, `api(:core:designsystem-am)` | 面向 WeiloX 的菜单适配层（托管 Mochi `MochiAnchoredMenuOverlay`，Cover 齐边防误触 / Detach 分离布局、顶部三列快捷条与组间细线）；0 业务/Hilt 依赖 |
| `:core:lyrics-ui` | `android.library`, `library.compose` | `api(:core:model)`, `impl(:core:designsystem-am)` | 动态歌词 UI、60/120Hz 物理排版、整词换行逐字绘制、按轨道可用性条件显隐的无框/白底翻译与发音按钮、分享卡片、双 5s 焦点模式与精简 `LyricsControlsSheet`；0 `:core:lyrics`/Playback/Hilt 依赖 |
| `:app` | `android.application`, `application.compose`, `hilt`, `aboutlibraries` | 各 `:core:*` 业务/UI 模块 | 薄壳组装、导航、领域 ViewModel、插件管理/导入/三态登录 UI、页面 UI、Glance Widget、Shortcuts、SAF 备份 v5 与 Debug 隔离工具 |
| `:benchmark` | `com.android.test`, `baselineprofile` | `targetProjectPath=":app"` | Macrobenchmark 与 Baseline Profile 生成器，不打入正式 APK |

### 2.3 `build-logic` 约定插件（`build-logic/convention/src/main/kotlin/`）

- `amplayer.android.application` / `amplayer.android.library`：统一 SDK 36/35/34 与 JVM 17。
- `amplayer.android.application.compose` / `amplayer.android.library.compose`：统一 Compose BOM、`compose_stability_config.conf` 与 `-PcomposeCompilerReports=true`。
- `amplayer.android.hilt`：KSP + Hilt + 强制对齐 `kotlin-metadata-jvm`。
- `amplayer.jvm.library`：纯 JVM 模块配置（`:core:model`、`:core:source`、`:core:media-container`、`:core:recommendations`，自动接入根 `verifyJvm`）。
- `amplayer.module.boundaries`：根构建期模块边界硬校验插件，注册 `verifyModuleBoundaries` 并挂载至 `verifyJvm`，强制校验 20 模块依赖白名单、纯 JVM/0-Compose/0-Hilt/唯一 `kyant0:backdrop` 隔离及零循环依赖。

---

## 3. 逐模块精准源码地图

### 3.1 `:core:model`、`:core:source`、`:core:plugin-runtime`、`:core:media-container`、`:core:recommendations` & `:core:common`
- **`:core:model`（`com.amplayer.navidrome.core.model`）**：`ServerConfig.kt`（含 `ServerKind.PLUGIN`、`ServerId.isPluginId`）、`MusicModels.kt`（`Song`/`Album`/`Artist`/`Playlist` 含无损 `sourcePayloadJson`、版权/厂牌/MBID/DR、`LocalFolderNodeSummary`/`LibraryTechFilter`）、`PodcastModels.kt`（一级 `Podcast`/`PodcastEpisodeMeta`/`ep_` 命名空间）、`LibraryAggregates.kt`、`AlbumSortOrder.kt`（英文默认标签，UI 由 `:app` `ModelLocalizationExtensions.kt` `@StringRes` 本地化）、`AudioQuality.kt`、 `HiFiAudioModels.kt`、`CachePolicy.kt`、`PlaybackModels.kt`、`LyricsModels.kt`、`DailyRecommendationRollover.kt`（本地 04:00 跨日边界）。
- **`:core:source`（`com.amplayer.navidrome.core.source`，纯 JVM）**：`SourceCapabilities.kt`、`PluginNetworkPolicy.kt`（`HostAllowlistMatcher` 含 `isLoopbackHost` 与精确/`*.domain`/SSRF 分类）、`PluginRequestHeaders.kt`、`PluginHostVersionComparator.kt`、`PluginRequestPolicy.kt`、`StreamContracts.kt`（`AudioQualityTier`、`StreamCachePolicy`、**`DeviceAudioCapabilities`、`StreamResolutionHints`〔设备音频解码能力与兼容回退 `excludeCodecs` 提示〕**、**`StreamMediaFormat`〔`PROGRESSIVE`/`HLS`/`DASH` + `infer`〕、`PluginDrmScheme`〔`WIDEVINE`/`CLEARKEY`〕、`PluginDrmConfig`、`PluginDrmLicenseRequest`〔含 `licenseUrl`/`keyServerUrl`/`initDataBase64`/`keyIds` 等 PSSH/KID 元数据〕、`PluginDrmLicenseResolver`**、`ResolvedStreamMedia`〔`drm != null` 恒禁 `allowAudioByteCache`/`allowDownload`/`allowPreload`〕、`ResolvedArtworkMedia`、`StreamUrlResolver`、`ArtworkUrlResolver`）、`PluginCatalogContracts.kt`、`PluginAuthContracts.kt`、`PluginSnapshotContracts.kt`、`MusicSource.kt`、`PluginManager.kt`（含 `refreshLocalizedMetadata()`、`authRevision`、`PluginPackageFormat` 与 Backup v5 契约）。
- **`:core:plugin-runtime`（`com.amplayer.navidrome.core.pluginruntime`，0 Compose / 0 Room / 0 Media3）**：
  - **包管理与存储 (`pkg/`, `security/`, `cache/`)**：`PluginPackageManifest.kt`、`PluginZipExtractor.kt`、`PluginCodeBundle.kt`、`PluginPackageStorage.kt`（惰性读盘）、`PluginRegistryStore.kt`（`registry.json` v5）、`AndroidKeystorePluginSecretCipher.kt`、`PluginEncryptedFileStore.kt`、`PluginEncryptedStorage.kt`、`PluginSnapshotCacheStore.kt`、`PluginEncryptedCookieJar.kt`、`PluginUserVariablesStore.kt`。
  - **隔离沙箱与 IPC (`sandbox/`, `aidl/`)**：`QuickJsSandboxService`（`isolatedProcess="true"`、`:source_sandbox`）+ `IsolatedSandboxPluginJsEngine`（**45s 空闲自动解绑归 0 MB** + 内容寻址字节码缓存 + 按次求值取消传播）+ `IQuickJsSandbox.aidl`/`IPluginHostBridge.aidl` + `PipePayloadCodec` + `QuickJsScriptExecutor`（3s/20s 看门狗、32 MiB 堆、**42 项**方法含 `acquireDrmLicense` 与求值取消中断）+ `InProcessQuickJsEngine`；模块化 JS 垫片分片拼接为 `sandbox_bootstrap.js`（含 `Buffer` `base64url`、`CryptoJS.enc.Base64url`、`env.language`/`env.t`、`@i18n:`）。
  - **代理、适配、管理与 CLI (`bridge/`, `http/`, `adapter/`, `auth/`, `media/`, `manager/`, `verifier/`, `di/`)**：`PluginCryptoBridge`、`PluginCheerioBridge`、`OkHttpPluginHttpProxy` & `PluginRedirectAndSsrfGuard`（含 OS 代理主机 DNS 放行守卫、直连目标 SSRF 拦截、`LoopbackBypassProxySelector` 直连 `127.0.0.1`、回环 `ECONNREFUSED` 语义错误、按次求值在途 HTTP 取消与票据脱敏）、`PluginRequestHeadersMatcher`、`media/DeviceAudioCapabilitiesProvider.kt`（探测本机 `MediaCodecList` 音频解码能力并封装 `DeviceAudioCapabilities` 透传至插件 `getMediaSource`）、`MusicFreePluginAdapter` + 拆分委托（`PluginHookRegistry`/`PluginInspector`/`PluginMediaDelegate`〔透传 `forceRefresh` 与 `StreamResolutionHints`、解析 `streamFormat`/`drm` 并校验 `drm.licenseUrl` 白名单与 `usePluginLicenseHook`/`acquireDrmLicense` 导出一致性、向 `acquireDrmLicense` 传递 PSSH `initDataBase64`/`keyIds`/`licenseUrl`/`keyServerUrl`〕/`PluginCatalogDelegate`/`PluginPodcastAndExtensionsDelegate`/`PluginPayloadCodec`）、`LxEnhancerAdapter`、`PluginAuthCoordinator`、`DefaultPluginManager` + `ManagedPluginMusicSource`（按次求值取消透传）+ `PluginStreamAndLyricsCoordinator`（实现 `PluginDrmLicenseResolver` 与 `refreshLocalizedMetadata()` 零重装实时双语切换、认证变更取消在途流解析）+ `PluginRuntimeModule`（注入 Android 14+ `LocaleManager` 动态 `languageProvider`）、`PluginScriptVerifier`/`PluginScriptVerifierCli`。独立双语规范见 [docs/PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md) 与 [docs/PLUGIN_DEVELOPMENT_GUIDE.en.md](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md)。
- **`:core:media-container`（`com.amplayer.navidrome.core.mediacontainer`）**：`IsoContainerWalker.kt`、`IsoBox.kt`、`WavEmbeddedArtworkReader.kt`、`FlacCuesheetReader.kt`、`DsdAudioHeaderReader.kt`。
- **`:core:recommendations`（`com.amplayer.navidrome.core.recommendations`，纯 JVM）**：`DailyRecommendationRanker.kt` + 拆分协作者（`AffinityProfileBuilder.kt`、`CandidateScorer.kt`、`SlotDiversificationSelector.kt`）、`DailyRecommendationWeights.kt`、`RecommendationDebugSnapshot.kt`、`RecommendationTrackTraits.kt`、`TargetedRecallPlanner.kt`、`OfflineRecommendationEvaluator.kt`。
- **`:core:common`（`com.amplayer.navidrome.core.common`）**：`CoroutineQualifiers.kt` 与 `CommonCoroutinesModule.kt`。

### 3.2 `:core:subsonic`（`com.amplayer.navidrome.core.subsonic`）
- **接口、预算与同专辑封面复用**：`SubsonicApiClient.kt`、`CoverArtUrlProvider.kt` & `network/DefaultCoverArtUrlProvider.kt`、`ServerRepository.kt`、`ServerDraft.kt`、`SubsonicUrlNormalizer.kt`、`SharedOkHttpClient.kt`、`StreamingOkHttpClient.kt`、`PluginOkHttpClient.kt`（`@PluginOkHttpClient` 独立池，含 `LoopbackBypassProxySelector`〔记录系统代理主机供 DNS 放行代理跳，同时维持直连 SSRF 拦截与回环直连〕、`PluginOkHttpClientFactory.createDrmClient` 有界超时 DRM 派生客户端、`PluginOutboundUrlGuard` 与 `PluginLocalHelperUnavailableException` 回环 `ECONNREFUSED` 识别）、`network/SubsonicRequestBudget.kt`（按服 **4 并发**）、`HttpRetryAfter.kt`、`PluginCoverKeyNormalizer.kt`、`CoverArtworkAlbum.kt` + `CoverArtworkMemoryStore.kt` + `CoverArtworkCache.kt` + `CoverArtworkDiskStore.kt`（含 `trimMemory` 与按源清理）、`di/SubsonicModule.kt`、`res/values{,-zh-rCN}/strings.xml`。
- **鉴权/安全/存储/网络**：`auth/SubsonicAuthGenerator.kt`、`CredentialCipher.kt`、`storage/DataStoreServerRepository.kt` + 拆分协作者（`ServerEndpointProbeHelper.kt`、`ServerStorageJsonCodec.kt`）& `ServerBackupValidation.kt`、`tls/TofuTlsManager.kt`、`network/ServerEndpointResolver.kt`、`network/SubsonicHttpExecutor.kt`、`network/DefaultSubsonicApiClient.kt`、`dto/SubsonicDtos.kt` & `SubsonicMappers.kt`、`dto/SubsonicLyricsDtos.kt` & `SubsonicLyricsMapper.kt`。

### 3.3 `:core:database`（`com.amplayer.navidrome.core.database`）
- `AmPlayerDatabase.kt` & `di/DatabaseModule.kt`（**v14**，35 表 / 18 DAO，`PRAGMA busy_timeout = 10000`）、`migration/DatabaseMigrations.kt` & `DailyRecommendationMigration.kt`、`schemas/.../1.json..14.json`。
- `dao/*`、`LocalFolderNodeBuilder.kt`、`OtherCacheRepository.kt` & `repository/RoomOtherCacheRepository.kt`、`LibraryRepository.kt`、`paging/AlbumRemoteMediator.kt` & `AlbumReleaseYearRemoteMediator.kt`、`repository/CatalogFullSyncRunner.kt`、`repository/OfflineFirstLibraryRepository.kt` + 拆分协作者（`StarredReconciliationCoordinator.kt`、`LocalFolderCatalogStore.kt`、`OfflineCatalogSearchDelegate.kt`、`RecommendationSignalSyncDelegate.kt`、`RemoteCatalogSyncDelegate.kt`）、`search/FtsQuerySanitizer.kt` & `SearchCoordinator.kt`、`recommendations/DailyRecommendationStore.kt` + 拆分协作者（`DailyRecommendationSnapshotReader.kt`、`DailyRecommendationEventLedger.kt`、`DailyRecommendationRemoteSyncStore.kt`、`DailyRecommendationModels.kt`）& `dao/DailyRecommendationDao.kt`、`OfflineDownloadStore.kt`、`RoomLyricsCacheRepository.kt`、`SyncMutationRepository.kt` & `RoomSyncMutationRepository.kt`。

### 3.4 `:core:playback`（`com.amplayer.navidrome.core.playback`，0 Compose）
- **服务、引擎与低功耗后台**：`PlaybackController.kt`（含 `retryCurrentPlayback()` 仅重建当前曲目媒体源原地重试）、`PlaybackService.kt`（双播放器原地晋升 + 双语自定义按钮）、`PlaybackEngine.kt` + 拆分协作者（`QueueRestoreCoordinator.kt`、`PlaybackCrossfadeAndTicker.kt`、`AudioOutputFallbackCoordinator.kt`〔协调输出与系统 DRM/网络故障恢复，及插件流 0 选中音轨/加密解码失败时的有界 2 步兼容音频回退：`excludeCodecs` 排除重解 + 音质上限降级回退，耗尽后显式停止报错防无声走进度〕、`AutoplayQueueFeeder.kt`；含 `authRevision` 联动缓存/队列作废、`isCurrentItemSeekable` 与实际试听片段时长同步、非 Subsonic 永不拼 `timeOffsetSec`）、`PlaybackSpeedConfig.kt`（上限 `3.0f`，配合 `PlaybackSettings.perPodcastPlaybackSpeeds` 实现单播客倍速隔离）、`LyricsMetadataPublisher.kt`、`ScrobbleRecommendationSync.kt`、`PlaybackPositionInterpolator.kt`、`PlaybackUiState.kt`（含 `isCurrentItemSeekable`、`isPodcastOnlySpeedEnabled`）、`PlaybackAudioAnalytics.kt`（优先 Media3 实际解码 `Format`，`audio/alac` 标 `ALAC`，试听显式透传 `isPreview`）、`PlaybackSettings.kt` & `DataStorePlaybackSettingsRepository.kt`、`media/MediaMetadataMapper.kt`、`res/values{,-zh-rCN}/strings.xml`。
- **流媒体/HLS+DASH+MediaDrm/插件惰性解析/离线**：`cache/PlaybackStreamUri.kt`、`cache/AudioCacheKeyFactory.kt`、`cache/StreamResolvingDataSourceFactory.kt` + `cache/PluginStreamResolutionCache.kt`（HTTP 403/410 单次 `forceRefresh` 重解、30s `no-store` 交接 TTL、`invalidateCachedStreams`、`NO_STORE`/`DRM` 旁路 `SimpleCache`）、`cache/NextTrackStreamPreloader.kt`（非 DRM 渐进流写入磁盘预热，自适应/DRM 流转交内存预热器）、`cache/InMemoryAdaptivePrefetchCache.kt` + `cache/AdaptiveNextTrackPrewarmer.kt`（严格纯内存 ≤ 4 MiB 的自适应/DRM 下一曲预热，零落盘并在 `onTrimMemory`/认证变更/播放器释放时即刻清空）、`stream/DrmZeroKeyIdFallback.kt`（针对加密 HLS/DASH/Progressive 流中全零 `tenc.default_KID` 提供通用 PSSH `KID` 回退解析与注入）、`stream/PluginMediaDrmCallback.kt`（含 `PluginDrmSessionManagerFactory`：Widevine/ClearKey 系统 DRM 与不支持设备安全降级 `DummyExoMediaDrm`、`createDrmClient` 有界置备/许可超时与重试、跨重试保留 PSSH `initDataBase64`/`keyIds`/`keyServerUrl` 元数据、异常链 URL/查询参数脱敏与 `usePluginLicenseHook` 调 `PluginDrmLicenseResolver`）、`stream/PluginAdaptiveMediaSource.kt`（惰性异步解析 `amplayer://stream` 自动路由自适应 `HlsMediaSource`/`DashMediaSource`/`ProgressiveMediaSource`、消费内存预热缓存与系统 DRM 会话交接；支持 `canUpdateMediaItem`/`updateMediaItem` 元数据原地更新并在子 `Timeline` 刷新时保留外层 `amplayer://stream` `MediaItem` 与 `tag` 身份，防止封面/歌词叠加替换撕毁活跃自适应 DRM 会话）、`stream/SubsonicMediaSourceFactory.kt`（`AudioExtractorsFactory` 支持无 `Content-Length`/`sidx`/`206` 分片 fMP4 AAC/ALAC、`.cue`、DSD/DoP、WavPack/APE、`FfmpegAudioRenderer` 拒收加密样本保 DRM 走 `MediaCodecAudioRenderer`）、`stream/PlaybackFailureDiagnostics.kt`（细分容器探测、解码、Widevine/6002 系统 DRM 置备/许可与本机助手 `ECONNREFUSED` 故障并提供双语提示）、`download/OfflineDownloadManager.kt` + 拆分协作者（`OfflineCompletedFileIndex.kt`、`PluginOfflineDownloadExecutor.kt`，拒下 DRM/HLS/DASH/`!allowDownload`）、`download/StreamCacheController.kt`、`download/UnifiedAudioDataSourceFactory.kt`。
- **AAudio / DSP / 队列 / 同步**：`cpp/aaudio/weilox_aaudio_jni.cpp`、`output/*`、`dsp/*`（`EqPreset` 含 `@StringRes`）、`queue/DualTierQueueManager.kt`、`crossfade/*`、`sync/*`、`auto/*`（双语媒体树）、`media/probe/*`。

### 3.5 `:core:lyrics`（`com.amplayer.navidrome.core.lyrics`，0 Compose）
- `parser/*`（LRC/ELRC/TTML/SRT/Plain/Interlude）、`provider/*`（`@IntoSet` 优先级链：OpenSubsonic 10 → `PluginLyricsProvider` 15 → Embedded 20 → AMLL 30 → LrcLib 40）、`data/LyricsRepository.kt` & `repository/DefaultLyricsRepository.kt`、`prefs/DataStoreLyricsPreferencesRepository.kt`、`di/LyricsModule.kt`。

### 3.6 `:core:local-scanner`（`com.amplayer.navidrome.core.localscanner`，0 Compose）
- 多文件夹清单管理（`LocalRootScanner`、`RoomLocalRootCatalog`）、4 路并行增量解析、`LocalIsoAudioTrackReader`、`LogicalFileSlice` & `BoundedSeekableByteChannel`、`LocalHiFiTagReader` & `LocalContainerCopyrightReader` & `WavRiffTagReader` + 共享 **`Id3v2TagDecoder.kt`**（ID3v2.2/v2.3/v2.4 与 `LocalHiFiTagReader`/`LocalLegacyTagReader` 复用）、Poweramp 风格规则、`.m3u`、`LocalCueParser` 与 `.dsf`/`.dff` 发现解析。

### 3.7 `:core:jelly`（`com.amplayer.navidrome.core.jelly`，Layer-0）
- `JellyTimeScale.kt`（`k' = k · f²`）、`JellyPhysics.kt`、`JellyBloomTransition.kt`、`JellyZoomTransitionMath.kt`。

### 3.8 `:core:liquidglass`（`com.amplayer.navidrome.core.liquidglass`）
- `tuning/`：`LiquidGlassTuning.kt`（含暗色主题高亮背景底限与解耦透镜色散参数）、`BottomBarBlurDefaults.kt`；`tokens/`：`LiquidGlassEnvironment.kt`、`LiquidGlassTier.kt`、`DynamicGlassTint.kt`。
- `optics/`：`LiquidGlassSafety.kt`、`LiquidBackdropHost.kt`、`LiquidSharedBlurredBackdrop.kt`、`BackdropLuminanceSampler.kt` + 同包物理拆分（`BackdropLuminanceTransitionSession.kt`、`BackdropLuminanceHistogramMath.kt`、`BackdropLuminancePixelCopyPool.kt`）、`LiquidGlassLensPrimitive.kt` + 同包物理拆分（`LiquidMorphVesselBackdropNode.kt`、`HalfResLiquidBackdropNode.kt`、`LiquidGlassExteriorShadowPainter.kt`、`LiquidGlassLensShaders.kt`〔半精度 `half` 着色器、预乘 Alpha 与 `fp16` NaN 底限保护〕）、`LiquidProgressiveBlur.kt`、`LiquidSlidingLens.kt`（支持解耦色散控制）、`QuantizedBlurEffectPool.kt`。
- `physics/` & `components/`：`LiquidTouchMath.kt`、`LiquidButtonState.kt`、`LiquidButtonGesture.kt`、`LiquidInteractiveHighlight.kt`、`LiquidGlassSurface.kt`、`LiquidGlassButton.kt`。

### 3.9 `:core:liquidmenu` & `:core:contextmenu`
- `:core:liquidmenu`：独立液态玻璃菜单引擎，`LiquidMenuAnchorTrigger.kt` + 同包物理拆分（`LiquidMenuTriggerBloom.kt`、`LiquidMenuLongPressTriggerNode.kt`、`LiquidMenuPointerGestureEngine.kt`）、`LiquidMenuDragSession.kt`、`LiquidMenuSurface.kt`。
- `:core:contextmenu`：WeiloX 上下文菜单适配层（`AmContextMenuHost` 托管 Mochi `MochiAnchoredMenuOverlay`，Cover 齐边防误触 / Detach 分离布局、专辑/歌单 `FRAMED_SQUARE` 悬浮预览无缝交接与顶部三列快捷条）。

### 3.10 `:core:designsystem-am`（`com.amplayer.navidrome.core.designsystem`）
- **主题/色彩/Mochi (`theme/`, `motion/`, `mochi/`)**：`AppleMusicTheme.kt`、`AmThemeMode.kt`、`AmColors.kt`、`AmTypography.kt`、`AmShapesAndSpacing.kt`、`ArtworkPaletteExtractor.kt` + 同包物理拆分（`ArtworkPaletteModels.kt`、`ArtworkPaletteColorMath.kt`、`ArtworkPalettePipelines.kt`）、`motion/AmMotion.kt`、`AmJellyPhysics.kt`、`AmSheetReboundPhysics.kt`、`mochi/WeiloMochiThemeBridge.kt`、`WeiloMochiIcons.kt`、`WeiloMochiControls.kt` + 同包物理拆分（`WeiloMochiSegmentedControls.kt`、`WeiloMochiButtonsAndInputs.kt`）、`WeiloMochiToast.kt`、`WeiloMochiDialogs.kt`、`WeiloMochiLists.kt`、`WeiloMochiMotionWidgets.kt`、`WeiloMochiDownloadAndSkeleton.kt`、`WeiloMochiRound2Widgets.kt`、`PreviewChromeOccluders.kt`、`res/values{,-zh-rCN}/strings.xml`。
- **底栏与核心组件 (`components/`)**：`AmMiniPlayerChromeMotion.kt`、`AmBottomChrome.kt`、`AmBottomTabCapsule.kt` + 同包物理拆分（`AmBottomTabCapsuleItems.kt`、`AmBottomTabCapsuleSearch.kt`）、`AmBottomChromeMath.kt`（含无小白条舒适底栏单一真相源 `HIDDEN_PILL_MIN_BOTTOM_INSET_DP = 16f` / `resolveEffectiveDockNavigationBarBottom*` 与暗色高亮背景底限）+ 同包物理拆分（`AmBottomChromeTabLensMath.kt`、`AmBottomChromeSearchMorphMath.kt`、`AmBottomChromeScrimMath.kt`）、`AmMarqueeText.kt`（遮挡停摆）、`AmPlaybackMotion.kt`、`AmTrackRowPress.kt`、`AmElasticSlider.kt`、`AmDynamicVolumeIcon.kt`（零分配动态音量波纹图标）、`AmNowPlayingArtwork.kt`（物理弹簧缩放/切换过渡）、`AppleMusicCollapsingTopBar.kt`、`AmHaptics.kt`、`AmFoundationComponents.kt`、`AmIcons.kt`、`AmImmersiveColorBackdrop.kt`、`AmNowPlayingEqualizerBars.kt`（5 柱弹性均衡器与遮挡停摆）。
- **封面与流体背景 (`cover/`, `fluid/`)**：`SubsonicCoverRequest.kt`、`SubsonicCoverFetcher.kt`、`WavEmbeddedArtworkExtractor.kt`、`AmImageLoaderFactory.kt`、`AmCoverArtwork.kt`、`fluid/OklabColorMath.kt`（零分配 Oklab 感知均匀色彩插值）、`fluid/FluidArtworkBackground.kt`（Oklab AGSL 流体混合与遮挡停摆）& `fluid/FluidArtworkProcessor.kt`（含 `trimMemory`）。

### 3.11 `:core:miniplayer` & `:core:lyrics-ui`
- `:core:miniplayer`：`MiniPlayerModels.kt`、`MiniPlayerMorphEngine.kt`、`MiniPlayerSheetState.kt`、`MiniPlayerBar.kt`（物理弹簧切换与滑动落位竞态防护）、`UnifiedMiniPlayerHost.kt`（冷态兜底 `computeDefaultMiniPlayerBottomMarginPx` 同步无小白条最小底距与暗色高亮背景底限）、`res/values{,-zh-rCN}/strings.xml`。
- `:core:lyrics-ui`：`NowPlayingLyricsSlot.kt`（物理弹簧切换与竖屏空歌词底部控台留白）、`LyricsControlsAutoHide.kt`、`LyricsFloatingActionControls.kt`、`LyricsControlsSheet.kt`、`AppleMusicLyricsView.kt`、`LyricsSpringPlacement.kt`、`LyricsDepthBlurPool.kt`、`LyricsLineRow.kt`（物理弹簧焦点过渡）、`LyricsViewportOverlays.kt`、`KaraokeWordWrapping.kt`、`KaraokeSyllableLayout.kt`、`KaraokeWordText.kt`、`InterludeDotsRow.kt`、`share/*`、`res/values{,-zh-rCN}/strings.xml`。

### 3.12 `:app`（`com.amplayer.navidrome`）
- **入口、语言与壳层**：`AmPlayerApp.kt`（`onCreate`/`onTrimMemory`/`onLowMemory` 入口 `if (Process.isIsolated()) return`，严禁新增字段级 `@Inject`，主进程全链路多缓存 `trimMemory` 级联清理〔含清空 `InMemoryAdaptivePrefetchCache`〕、同步 `AppLocaleController`、`GlanceWidgetSync` 与 `PluginSessionIsolator`）、`MainActivity.kt`、`data/AppLocaleController.kt`（Android 14+ 原生 `LocaleManager` 实时切换，配合 `res/xml/locales_config.xml`）、`data/AppUiPreferences.kt`（含 `AppLanguagePreference`）、`ui/common/ModelLocalizationExtensions.kt`、`di/CatalogueArtworkModule.kt` & `di/PluginSourceAppModule.kt`（桥接 `PluginDrmLicenseResolver` 等插件契约）、`ui/AppleMusicAppShell.kt`（底栏高度联动 `resolveEffectiveDockNavigationBarBottom`）、`ui/AppShellBrowseHost.kt`、`ui/AppShellOverlayHosts.kt` + 拆分宿主（`AppShellBottomDockHost.kt`〔底栏无小白条安全高度与 IME 上抬联动〕、`AppShellModalSheetsHost.kt`、`AppShellNowPlayingOverlayHost.kt`）、`ui/AmbientArtworkLoader.kt`、`ui/HomeShelfModels.kt`、`ui/common/SongActions.kt`、`ui/common/TrackSwipeActionRow.kt`（右滑插播 `#626FFE`，左滑队尾 **`#FF9F0A`**）、`ui/common/ErrorMessages.kt`（含回环本机助手 `ECONNREFUSED` 双语提示）。
- **插件管理与三态登录 (`ui/plugin/`)**：`PluginSourceViewModel.kt`、`PluginIconBadge.kt`、`PluginImportDialog.kt`、`PluginDetailScreen.kt`、`PluginAuthSheet.kt` + 拆分面板（`PluginQrAuthPane.kt`、`PluginWebViewAuthPane.kt`、`PluginVariablesAuthPane.kt`）、`PluginQrCodeCanvas.kt` & `QrCodeMatrixEncoder.kt`、`PluginDeepLinkParser.kt`、`PluginErrorRemediation.kt`、`PluginLibraryState.kt`/`PluginLibraryComponents.kt`、`PluginSearchState.kt`。
- **导航、领域 ViewModel 与浏览协调 (`ui/navigation/`, `ui/browse/`, `data/`)**：`AppShellNavigationState.kt`、`BrowseBackStack.kt`、`BrowseNavigator.kt`、`IosParallaxNavTransition.kt`、`DockScrollMinimization.kt`、`AlbumZoom*`、`ServerSessionViewModel.kt` & `ServerSessionCoordinator.kt`、`LibraryBrowseViewModel.kt` + 拆分协调器（`ui/browse/{CatalogMutationCoordinator,CatalogSyncAndLocalCoordinator,DetailRouteCoordinator,QuickPlayQueueCoordinator,SearchBrowseCoordinator,BrowseSharedSupport}.kt`）、`ListenNowLoader.kt`、`DetailRefreshEngine.kt`、`LibraryPlayIntentCoordinator.kt`、`DailyRecommendationsViewModel.kt`/`DailyRecommendationsScreen.kt` & `data/recommendations/*`、`UiSettingsViewModel.kt`（语言切换联动快捷方式/小组件/插件 `refreshLocalizedMetadata()`）、`downloads/*`、`lyrics/*`、`playlists/*`、`settings/BackupViewModel.kt`、`data/CustomFontManager.kt`/`CustomAvatarManager.kt`/`CustomArtworkManager.kt`。
- **核心页面**：
  - `ListenNowScreen.kt` + `ui/home/{DailyRecHeroCard,PluginHomeSectionShelves,SubsonicHomeCarousels}.kt`、`LibraryScreen.kt` + `ui/library/*`、`LibrarySongsScreen.kt`、`PodcastDetailScreen.kt`、`PluginCustomLibrarySectionScreen.kt`、`ui/local/LocalFolderBrowserScreen.kt` & `LocalTechFilterBar.kt`、`SearchScreen.kt` + `ui/search/{CatalogSearchContent,PluginSearchContent,SearchRowComponents}.kt`。
  - `AlbumDetailScreen.kt` + `ui/album/{AlbumHeroSection,ImmersiveAlbumTrackRow,AlbumMetadataAndStatusBlocks}.kt`、`ArtistDetailScreen.kt` + `ui/ArtistDetailMenuHelpers.kt` + `ui/artist/{ArtistHeroAndActions,ArtistContentSections,ArtistAlbumsSection}.kt`、`PlaylistDetailScreen.kt`、`DetailCornerGlassControls.kt`、`ServerManagementSheet.kt` + `ui/server/*`、`AddServerScreen.kt`、`LocalSourceDetailScreen.kt`、`OnboardingServerScreen.kt`、`SettingsCenterSheet.kt` + `ui/settings/{ThemeModeMiniatureSelector,SettingsRowPrimitives,AudioSettingsSections,HifiDspSettingsPage,SettingsSubPageChrome,SettingsValueControls,CustomFontSettingsSection,CustomAvatarSettingsSection,SettingsCacheQuotaBlock,SettingsBackupSection,LauncherIconSwitcher}.kt`、`OpenSourceLicensesScreen.kt`、`AppleMusicContextMenus.kt` + `ui/{ContextMenuEntityMenus,ContextMenuActionDialogs}.kt`。
- **播放页 (`ui/player/`)**：`PlayerSheetScaffold.kt`、`NowPlayingGlassOverlayHost.kt`、`NowPlayingFullScreen.kt`（错误横幅提供一键重试 `retryCurrentPlayback` 与关闭动作）+ 拆分（`NowPlayingPodcastShowNotesView.kt`、`NowPlayingLandscapeLayout.kt`、`NowPlayingPortraitStage.kt`〔竖屏空歌词态保留底部控台安全边距〕、`NowPlayingOverlaysAndMenus.kt`、`NowPlayingSubViewArtworkMorph.kt`）、`NowPlayingControlsView.kt`（集成动态音量图标）+ 拆分（`NowPlayingScrubberSection.kt`〔`!isCurrentItemSeekable` 禁拖与试听徽标〕、`NowPlayingTransportRow.kt`）、`NowPlayingCompactHeader.kt`、`NowPlayingDetailPanelHost.kt`、`NowPlayingGoToSheet.kt`、`NowPlayingQueueView.kt` + `NowPlayingQueueSwipe.kt`、`AudioQualityDialog.kt` & `SignalPathState.kt`、`PlayerMediaInfo*.kt`、`PlayerExtrasSheet.kt`（含播客专属「仅用于本播客」倍速开关）、`HifiDspSheet.kt` + 拆分（`HifiDspPeqControls.kt`、`PeqFrequencyResponseChart.kt`）。
- **生态、国际化与隔离**：`res/values{,-zh-rCN}/strings*.xml`（1,671 组 EN/ZH-CN 键 100% 对齐，配合 `app/src/test/.../i18n/BilingualLocalizationPurityTest.kt` 锁死零漏翻/零 EN CJK/零硬编码 CJK）、`widget/AmGlanceWidget.kt` & `GlanceWidgetSync.kt`、`shortcuts/AmAppShortcuts.kt`、`backup/{BackupManager,BackupTransfer,BackupSectionSelection}.kt`、`app/src/debug/.../debug/` 与 `app/src/release/.../debug/` 空桩、`app/src/main/baseline-prof.txt`。

### 3.13 `:benchmark`
- `BenchmarkMockSubsonicServer.kt`（回环本地 WAV/歌词/队列夹具）、`BenchmarkJourneys.kt`（`benchmarkRelease` 严格 4 终态播放页测量旅程：展开→歌词→队列→收起，以及 Profile 非严格路径）、`BenchmarkJourneyContractTest.kt`（空数据必报缺失步骤契约测试）、`BaselineProfileGenerator.kt`、`StartupAndMotionBenchmark.kt`。

---

## 4. 七条核心端到端数据流

1. **认证、TOFU、多备用容灾与统一 4 并发预算**：`OnboardingServerScreen` / `AddServerScreen` → `SubsonicUrlNormalizer` 保留子路径 → `TofuTlsManager` 主备全链路指纹钉扎 → `getOpenSubsonicExtensions` 探活 → 动态盐/API Key + AES-GCM 持久化 → `ServerEndpointResolver` 按序主备容灾；全链路 REST/封面/流/下载/歌词经 `SubsonicRequestBudget` 跨主备线路共享按服 **4 并发**与 `HttpRetryAfter` 退避。
2. **Room v14 SSOT + 单服可控全库后台同步 + 400k 曲库抗竞争架构**：UI 仅观察 Room `Flow`/`PagingData`，`DatabaseModule` 启用 `PRAGMA busy_timeout = 10000`；`MIGRATION_13_14` 为 `songs`/`albums`/`artists`/`playlists` 新增 `sourcePayloadJson` 支撑插件曲目按需存根无损透传。资料库根页、`ALL_ALBUMS` 与搜索页消费轻量 `COUNT(*)` `libraryCounts` 与 `libraryGenres` 彻底解耦重型 `libraryOverview`，「单曲」页走 Paging 3 `pagedAllSongs`（200 轨有界播放窗口），艺人页走索引 `UNION` 子查询；在线服默认开启 `backgroundCatalogSyncEnabled`（可按服独立关闭并随 `BackupManager` 备份恢复），由 `CatalogFullSyncRunner` 低优先级串行分页同步（350ms 节流 + 429 退避 + `remote_keys` 断点续传 + `catalogGeneration` 事务栅栏）；插件源（`plugin:*`）关闭全库同步，主页与搜索纯内存运行零写入 Room 目录表。
3. **Media3 三级音频路由、插件惰性解析与离线 206 校验**：
```mermaid
flowchart LR
    REQ["PlaybackStreamUri (含 qualityTier)"] --> ROUTE["UnifiedAudioDataSourceFactory"]
    ROUTE -->|"1. 永久下载(206校验/可取消)"| FILE["filesDir/offline_downloads"]
    ROUTE -->|"2. 离线模式"| CACHE_OFF["SimpleCache 只读 (0 网络)"]
    ROUTE -->|"3. 在线缓存"| CACHE_ON["cacheDir/audio_stream_cache"]
    CACHE_ON -->|"Miss"| COMP["StreamResolvingDataSourceFactory"]
    ROUTE -->|"4. timeOffset / 字节 NO_STORE / 试听"| COMP
    COMP -->|"Subsonic"| NET["@StreamingOkHttpClient (4并发 + 退避)"]
    COMP -->|"plugin:* (403/410自动重解析)"| PNET["StreamUrlResolver → @PluginOkHttpClient"]
    FILE & CACHE_OFF & CACHE_ON & NET & PNET --> EXO["ExoPlayer / Media3"]
    LOCAL["本地 SAF / CUE"] --> EXO
    EXO --> DSP["Direct 或播放效果"] --> OUT["AudioTrack / AAudio → 系统设备"]
    EXO --> SCROB["ScrobbleTracker (Persist-First)"] --> DBQ["Room pending_scrobbles / stars"] --> WORKER["OfflineSyncWorker"]
```
4. **歌词自动预加载、负缓存与 120Hz 渲染**：`LyricsViewModel` 在歌曲起播或缓冲时即经 `LyricsRepository` 自动预加载当前曲目歌词（即使未展开歌词页且关闭锁屏/状态栏歌词，内置 200ms 快速切歌去抖、点开歌词页 0ms 即刻唤醒并与手动重试解耦零重复请求；冷启动暂停态维持 `CACHE_ONLY`）；`@IntoSet` 多源回退落库并维护缺失负缓存；UI 由稳定 `PositionProvider` 驱动，`LyricsWaveSpringChain` GPU `translationY` 波浪弹簧（`112.dp` `keepAliveZone`，零 `LookaheadScope`/逐行 `ApproachLayout` 与热路径 `BoxWithConstraints`）+ `LyricsLineLayoutCache` 空闲预热 + 共享 4 槽 `KaraokeSweepShaderPool` + 封顶 `MAX_RENDER_BLUR_PX = 18f`（`1.5px` 步进 / `TileMode.Clamp`）景深模糊池 + 歌词页稳定期 ~5Hz `activeNowPlayingBackdrop` 节流 + 底部左右对称翻译/发音浮层按钮与双 5s 自动隐藏联动；M4A 原文件探测延迟至打开音频质量弹窗按需触发并 LRU 缓存。
5. **分体底栏 4 态搜索 + 果冻单容器转场 + 统一 Liquid Glass**：
   - **搜索 4 态**：常规态 `[主页|资料库][🔍]` ↔ 搜索浏览态 `[回原Tab圆钮][搜索框]`（MiniPlayer 原位不动、恒定 `7dp` 间距、不强弹键盘）↔ 输入态 `[搜索框][✕]`（隐藏左圆钮与 MiniPlayer，layout phase `offset` 零重组跟随键盘）↔ 收键盘活跃态 `[回原Tab圆钮][搜索框][✕]`（恢复 MiniPlayer）；点 `✕` 回浏览态，点左圆钮回上一主标签。
   - **MiniPlayer ↔ 播放页**：单一 `MiniPlayerSheetState` + `MiniPlayerMorphEngine` 驱动非对称果冻形变与硬件圆角裁切下的自然比例严格等比飞行封面（`scaleX == scaleY`，全程零拉伸、收缩/拖拽原子交接零重影）；`finalizeCollapseHandoff` 同帧原子切换零双层叠暗。
   - **Liquid Glass 分层隔离**：Layer 0（稳定弹窗/全屏展开自动停录）、`maxRecordHeightPxProvider` 仅顶栏条带与滚停门控 `topBarBackdrop`、详情页、`AppShellModalOverlayHost` / Settings / Servers / 全局叠加层（各自注入 `ProvideWeiloMochiBackdrop` + `LocalModalBackdropDemandTracker` 按需激活防跨层透视资料库）与全屏播放页各自维护独立 `LiquidBackdrop`，配合 Glasmio 双射线折射/面矩阵、尺寸钳位与 per-backdrop identity token 嵌套防递归守卫保证形变与吸顶滚动全程通透零闪烁。
6. **每日推荐与服务器多端同步（`DailyRecommendationRanker` + `DailyRecommendationCloudSync`）**：
   - **纯函数排序与永久 `DISLIKE`**：`:core:recommendations` 的 `DailyRecommendationRanker` + `DailyRecommendationWeights`（算法版本 3）综合全量听歌事件（含池外 `signalSongs`）、收藏/歌单、以及服务器 `songs.playedAtEpochMs` / `userRating` 信号（以 `max()` 去重融合），输出确定性按日分道榜单；永久 `DISLIKE` 不受 90 天窗口裁剪限制，始终硬过滤。
   - **分道与多样性**：24 首按「前 6 首探索 + 熟悉/邻近交替」排列（熟悉 10 / 邻近 8 / 探索 6）。探索只取无正向艺人亲和、非收藏艺人、非服务器相似曲的新艺人，同一流派最多 2 首、同一艺人 1 首；邻近取与流派或艺人有交集的非熟悉曲，熟悉位不足时由邻近曲补位。每日同一主艺人最多 2 首、同专辑最多 2 首、同流派最多 6 首（仅小曲库无法凑满时逐级放宽）；近 7 天同一艺人曝光越多，非熟悉曲扣分越多（第 6 首起扣满）。
   - **风格学习**：正负证据按艺人/流派先相减再饱和。点踩、秒切（`EARLY_SKIP`）、中途放弃与短试听（`QUALIFIED` 收听 < 45 s 且 < 全曲 35%）对「无流派且无年份 / 古典 / 原声·动漫·游戏」三个类别及主艺人累积负分，类别只记负分不加正分；对已喜欢过的歌这些信号视为听腻，不扣风格分而让该曲休息 21 天，未喜欢过的歌被切后 90 天内不再推荐。流派亲和度按曲库占比做专属度折减（占比 ≤ 12% 不折减，下限 0.35）；非熟悉曲按推断语言加减分（日语 −0.06、拉丁字母 +0.01）。
   - **版本过滤与冷却**：Remix/Mix、Live/现场与 Live 专辑、Instrumental/Inst./伴奏/Karaoke/Off Vocal、Voice-over/旁白/Interview、Demo、Orchestra(l) Version 在未被收藏、加入歌单或正向收听时剔除。历史快照保留 45 天；自建歌单曲 30 天内曝光过即硬排除；其他新曲 30 天冷却、歌单外熟悉曲 7 天冷却，冷却后第 31–45 天（熟悉曲第 8–22 天）线性恢复，小曲库非冷却候选不足时按距今最久回退补齐。`ADD_TO_PLAYLIST` 事件权重 2.5（半衰期 60 天）。
   - **本地候选召回**：`DailyRecommendationsData.readRankingInput` 先取 `DailyRecommendationStore.readInput()` 的信号曲目与 256 首游标抽样，再按 `TargetedRecallPlanner` 种子调用 `readTargetedCandidates`：每位种子艺人读 4 个窗口 × 6 首、每个种子流派（含全部大小写拼写）读 12 个窗口 × 4 首，窗口起点按 `song_artist_cross_ref` / `song_genre_cross_ref` 的 rowid 区间定位，走 `(serverId, artistId)` / `(serverId, genreName)` 索引并遵守全服/文件夹/本地根范围；同时读取近 7 天曝光曲元数据用于艺人轮换、按候选流派统计全服占比用于专属度折减。
   - **服务器信号刷新与乐观更新**：`LibraryRepository.refreshRecommendationServerSignals` 按 **6 小时节流**拉取远端近期播放、常听与高评分信号入库；`ScrobbleRecommendationSync` / `RecommendationListenTracker` 在播放达标后落库并经 `scrobble` ACK 乐观更新 `songs.playedAtEpochMs` 与播放次数。
   - **04:00 本地跨日与稳定缓存**：逻辑日统一由 `:core:model` `DailyRecommendationRollover` 按设备本地墙上时间 **04:00**（`00:00–03:59` 归属前一日，DST 安全）切分，全链路（`DailyRecommendationsViewModel` 04:00 定时器、`DailyRecommendationsData`、`DailyRecommendationStore`、`DailyRecommendationRanker`）共享同一口径；当日当前版本有效快照落盘 Room 后，冷启动、前后台切换与服务端能力探活均直接复用缓存零重建，直至用户手动刷新或次日 04:00 跨日。
   - **多端云同步、离线待补报队列与系统歌单严格隐私锁**：`DailyRecommendationCloudSync` 在 OpenSubsonic 侧维护两条受隔离的系统歌单——**`WeiloX·每日推荐`** 采用先生成者发布、后进入端采纳同级或更高算法版本、并发写后读回按 **`alg` 优先 → `ord` 更高 → `at` 更早 → `gen` 字典序**幂等收敛的策略（永不降级采纳旧版 `alg`）；在线 `UPGRADE`/`REPAIR` 与常规构建均直接推云（与发现召回开关解耦），离线或瞬态失败的 dislike IDs 与按 `(serverId, day)` 仅保留末次的待发布记录落盘至 `SharedPrefsDailyRecommendationPendingSyncStore`，下次联网优先补报（仅当远端 `alg` 更高或同 `alg` 且 `ord` 不低于本地待补报时才采纳远端并过滤本地 dislike 合并，隐私拒绝绝不入重试队列）。**`WeiloX·不推荐`** 与本地永久 `DISLIKE` 集合双向同步。两条系统歌单全程受严格隐私锁约束：列表匹配与 `getPlaylist` 读回均拒绝任何公开歌单（`!isPublic`），`DefaultSubsonicApiClient.createPlaylist(playlistId)` 覆写前校验非公开并附带 `public=false`，写后若检测到 `public=true` 立即在 `NonCancellable` 中尝试调用 `updatePlaylist(public=false)` 锁回私有并抛 `PlaylistPrivacyException`，全部 `updatePlaylist` 显式传入 `isPublic=false`。两条系统歌单在资料库/歌单列表与搜索 UI 中全程隔离隐藏，且每日推荐额外融合每日常规发现召回保证冷启动与老用户均有新鲜度。
7. **隔离音源插件运行时、一级播客管线与灵活声明式扩展框架**：`ServerManagementSheet` / `PluginSourceViewModel` 通过本地 SAF（`.zip`/`.wlxplugin` ≤ 4.5 MiB 或 `.js` ≤ 2 MiB）、URL 或确认式 `weilox://install-plugin` Deep Link 经 `previewPluginFromBytes` 在 `:source_sandbox`（`isolatedProcess="true"`）预检 `PluginZipExtractor` 安全红线（`<= 4 MiB` / `64` 文件 / 禁二进制 / 图标 `<= 128 KiB`）、`PluginPackageManifest`、`locales/*.json`、`minHostVersion`、`networkPolicy`、`requestHeaders`、`requestPolicy`、`audioByteCachePolicy`、**42 项**运行时钩子及灵活扩展声明（`librarySections` ≤ 12 / 17 枚安全图标、`hiddenLibraryCategories` 6 项枚举、`customSearchTypes` ≤ 6 防内置冲突）；确认后由 `DefaultPluginManager` 持久化至 `noBackupFilesDir/weilox_plugins/`（`registry.json` **v5** 支持同名 `SINGLE_JS → ZIP_PACKAGE` 原地升级 100% 保留加密凭据与 `kv_storage.enc`，24h 节流更新与增权确认）并注册 `plugin:<id>`。出站请求经 `OkHttpPluginHttpProxy` 执行首跳/逐跳 `HostAllowlistMatcher` 与 SSRF 拦截、跨主机敏感头剥离、按插件并发/间隔/HTTP 429 冷却及匿名隔离，对同曲流与歌词执行单飞去重。**一级播客管线**（零 Room 变更）：单集经 `ep_` 命名空间与 `mediaType: "podcast_episode"` 标识，`resolveStream()`/`fetchRawLyrics()` 强制绕过已挂载 LX 增强器，`:core:playback` 自动禁 Crossfade、免 Scrobble/音乐推荐/自动电台、支持 `-15s / +30s` 跳跃、最高 `3.0×` 倍速与单播客独立倍速开关、Show Notes 兜底及按 `(pluginId, accountScopeKey)` 隔离的 `SUBSCRIBED_PODCASTS` / `EPISODE_RESUME`（≤200 条）SWR 快照。**灵活扩展框架**：`librarySections`/`getLibrarySections` + `getLibrarySectionItems` 驱动自定义资料库与收藏页签，`customSearchTypes` 经 `searchCustomTab` 分发至 `search(q, page, tab.id)`，`getHomeSections()` 故障隔离注入或 `replaceDefault` 替代主页多类型货架；非试听完整流在 `audioByteCachePolicy == ALLOW` 时写入跨源 `SimpleCache` 并支持 403/410 单次自愈。

---

## 5. 核心动效参数、Motion Lab 与 120Hz/低发热红线

### 5.1 现行核心物理与几何参数

| 组件 / Token | 关键参数 | 用途 |
| :--- | :--- | :--- |
| `AmShapesAndSpacing` / `AmBottomChromeMath` | `tabBarHeight = 54dp`, `miniPlayerHeight = 44dp`, `gap = 7dp`, 滚缩态 `44dp` 齐高；无小白条最小底距 `HIDDEN_PILL_MIN_BOTTOM_INSET_DP = 16dp`（4 处联动单一真相源） | 分体底栏与 MiniPlayer 几何（含隐藏手势条悬浮高度对齐） |
| `TrackSwipeActionMath` | 右滑插播 `#626FFE` + 白图标；左滑添加到队尾 **`#FF9F0A`** + 白图标 | 全应用单曲列表双向滑动加队统一配色 |
| `DOCK_SEARCH_MORPH` / `AUX_CIRCLE` | `ζ=0.85, k=340` / `ζ=0.88, k=420` | 底栏搜索框展开收拢与左圆钮/`✕` 显现 |
| `AmMiniPlayerChromeState` | 收起 X 先 `0.72/0.42s` → `+60ms` Y+X `0.76/0.49s`；展开 Y 先 `0.72/0.35s` → `+60ms` X+Y `0.72/0.42s` | MiniPlayer 常规 ↔ 滚动内联双通道形变 |
| `MiniPlayerExpand` / `Collapse` / `QuickSettle` | 拖拽释放 `0.88/92`（快滑至 `148`）/ `0.88/280`；程序化点开/返回 `1.2x`（`k'=1.44k`） | MiniPlayer ↔ 全屏播放页速度自适应果冻形变 |
| `TabLensSpring` / `DOCK_PRESS_RELEASE` | `0.80/140` / 临界阻尼 `1.0/220` | 底栏折射滑块与按压释放防二次反弹 |
| `PagePushSpring` / `Pop` | `0.98/310` / Pop `0.98x ≈ 304` | iOS 视差页面推入返回 |
| `JellyZoomTransitionMath` | Open `1.20/759` / Close `1.20/327` / Fling `0.95/160` | 专辑卡片共享封面缩放与甩动回弹 |
| `LyricsSpringPlacement` | `0.90/165` + `+50ms`/行（上限 400ms） | `LyricsWaveSpringChain` GPU 位移逐行歌词波浪级联（0 `LookaheadScope`） |
| **慢放公式 (`JellyTimeScale`)** | $k' = \max(k \cdot f^2,\ 0.5)$，阻尼比 $\zeta$ 恒定 | Motion Lab `0.25x / 0.5x / 1.0x` 保形慢放 |

- **Motion Lab**：安装 Debug APK 后点击顶部性能 HUD 的 **`LAB`** 进入 7 个隔离场景（1–6 动效实时调参 + 第 7 场景「组件一致性对照页」，含纯 `Canvas` 校准底图、4 组正式组件并排对照、第 5 组 Mochi iOS 26 开关/按钮/玻璃样品及 4 组开关）；Release 源集提供空桩，R8 Full Mode 0 字节残留。
- **Android 15/16/17 & ColorOS 适配**：`HighRefreshRate.kt` 前台锁最高刷新率、`onStop()` 释放刷新率并清空图片内存缓存；`PromotedOngoingCompat` 适配 Android 16+ 实况通知；`ColorOsLyricInfoFormatter` + `MediaMetadata["lyricInfo"]` 驱动 ColorOS 15–17 流体云展开卡片原生时间轴歌词（0 后台轮询）；可选「锁屏歌词」在锁屏亮屏播放时通过 `LockscreenLyricsTimeline` 事件驱动在系统锁屏媒体卡片副标题显示实时歌词并在解锁/息屏自动恢复歌手名；`StatusBarLyricsBridge` 保留 Lyricon/SuperLyric/LyricGetter/非 ColorOS Flyme 兼容（默认关闭 0 IPC）；`ColorOsKeepAliveHelper` 跳转电池白名单。

### 5.2 120Hz 零掉帧与低发热红线（不可违背）

1. **零高频顶层重组、零 `composed{}` 热点修饰符与零滚动期坐标树遍历**：播放毫秒进度、弹簧值、亮度自适应与 IME 高度等高频变化一律经稳定 lambda（`() -> Float` / `() -> Int`）延迟到 `graphicsLayer` / `offset { }` / `drawBehind` 阶段读取；滚动列表卡片使用 `Modifier.Node`（`albumZoomSourceArtwork`、`LiquidMenuAnchorTrigger`）零空闲 `graphicsLayer` 与合并语义 + `BasicText`，仅缓存 `LayoutCoordinates` 引用并按需在点击/长按/激活转场时延迟计算 `boundsInRoot()`。
2. **单 Pass 录制、共享 `0.5x` 融合玻璃带与硬件解析圆角**：Layer 0 `FreezableLayerBackdropNode` 单 Pass 录制回放并保持 `scale = 1.0f` 静止；仅顶栏消费的 `topBarBackdrop` 启用 `maxRecordHeightPxProvider` 顶部条带裁剪录制与滚停/置顶门控，`AppShellBrowseHost` 在全屏展开与已稳定弹窗遮挡（`isOccludedByModal`）下停录底层，各弹层与设置子页通过 `LocalModalBackdropDemandTracker` 仅在开合期唤醒局部背板；底栏三胶囊共用 `LocalSharedBlurredBackdrop` 单条 `0.5x` 离屏模糊+4 槽融合折射带（离屏层 4→1），由 Layer-0 活跃门控在静置/仅 Layer-1 动画时跳过重烘焙；形变锁定静止尺寸纯靠 GPU `layerBlock` / `offset` 驱动；`LiquidGlassOutlineCache` 缓存描边轮廓与渐变画刷，外阴影走单 Pass 解析式 `erfc()` AGSL 着色器；`AmArtworkRadii`（≤`10.dp` 封面）与 `AmElasticSlider` 等高热组件统一走硬件 `RoundedCornerShape`/`CircleShape` + `drawRoundRect`/`clipRect`（禁止帧内分配 G2 Path）。
3. **重型底栏跨 IME 常驻挂载、纵向门控与遮挡停采**：`AmSplitGlassBottomDock` 在键盘弹起期间保持挂载，仅靠布局偏移与透明度切换；`browseNestedScrollConnection` 仅对纵向滚动触发底栏亮度采样门控（横滑零回读），全屏播放页遮挡后经 `canSampleBackdrop` 暂停背景采样。
4. **单 Pass GPU 模糊、低耗流体、遮挡停摆、沙箱 45s 归零与全链路 `onTrimMemory`**：统一复用 `rememberQuantizedBlurEffectPool()`，歌词景深模糊封顶 `MAX_RENDER_BLUR_PX = 18f`（`1.5px` 步进 / `TileMode.Clamp`）并在退场归零 `renderEffect = null`；`FluidArtworkProcessor` 以平滑暗部正则化色调映射与 `smoothstep` 调色板融合合成 `RGBA_F16` `48×48` 流体纹理，配合 AGSL 帧常量与 `[-π, π]` 归一化相位 Uniform、`fp16` 域变形/单采、`fp32` Oklab 混色与明暗着色及整数格点 1-LSB 双轴 TPDF IGN 抖动，歌词稳定期 `activeNowPlayingBackdrop` 按 ~5Hz 节流录制；遮挡/后台/暂停态自动停摆跑马灯、EQ 柱与流体节拍时钟确保前台静置 ≈0 帧；`:source_sandbox` 空闲 45s 自动解绑归 0 MB、`PluginPackageStorage` 惰性读盘、`AmPlayerApp.onTrimMemory` 级联清理图片/封面/流体/非活跃插件缓存；Room 大库估算与清理走线性 `WITH` CTE + 单飞合并，大型列表 `StateFlow` 离页即清缓存防常驻堆膨胀。
5. **不降级玻璃白闪**：形变与转场期间保持连续液态玻璃，依靠安全钳位与递归守卫防崩溃。
6. **APK 体积与并发预算**：Release `arm64-v8a` 预算 `< 30 MB`（含 FFmpeg `.so` 与 Baseline Profile，独立可选解码器另计）；单服跨通道网络并发严格 **`<= 4`**（`SubsonicRequestBudget`）。

---

## 6. 常用构建、测试、无头模拟器与发布一键命令

```bash
# 1. 模块边界硬校验 + 全模块 JVM 单元测试（聚合 verifyModuleBoundaries 与全部 19 个测试模块）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyJvm --no-daemon

# 2. 本地编译 Debug + Release + lintVitalRelease（根目录存在未入库 keystore.properties 时自动正式签名）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :app:assembleDebug :app:assembleRelease :app:lintVitalRelease --no-daemon

# 3. 无头模拟器后台启动（必须带 -no-window；或直接复用 scripts/run-emulator-test.sh）
"$ANDROID_HOME/emulator/emulator" -avd amplayer_api35 -port 5554 \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot

# 4. 模拟器/真机必跑性能与功耗验收（严禁裸 adb，必带 -s <serial>）
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-x86_64-release.apk
adb -s emulator-5554 shell am start -W -n com.amplayer.navidrome/.Launcher8ManW2
# 验证前台静置 3s ≈0 帧、逐线程 CPU 归零、内存水位、以及 0 崩溃/0 ANR/0 SQLiteConnectionPool 阻塞：
adb -s emulator-5554 shell "dumpsys gfxinfo com.amplayer.navidrome reset && sleep 3 && dumpsys gfxinfo com.amplayer.navidrome | head -n 30"
adb -s emulator-5554 shell "PID=\$(pidof com.amplayer.navidrome); top -b -n 2 -d 1 -H -p \$PID | head -n 20; dumpsys meminfo com.amplayer.navidrome | head -n 25"
adb -s emulator-5554 logcat -d | grep -cE 'FATAL EXCEPTION|Fatal signal|ANR in com\.amplayer\.navidrome|SQLiteConnectionPool'

# 5. 默认仅 git push origin main；仅在用户明确要求发布 GitHub Release 时再手动触发（严禁靠 push 自动触发）：
gh workflow run "Build APK" --ref main -f build_variant=release -f run_unit_tests=true -f publish_release=true -f release_notes="<简要更新说明>"

# 6. 校验纯引擎 0 Compose 依赖
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :core:plugin-runtime:dependencies :core:playback:dependencies :core:lyrics:dependencies \
  :core:local-scanner:dependencies :core:subsonic:dependencies :core:database:dependencies \
  --configuration releaseRuntimeClasspath --no-daemon | grep -i compose || echo "ZERO_COMPOSE_VERIFIED"

# 7. 本地 JVM QuickJS 沙箱校验社区插件（支持 .js / .zip / .wlxplugin / 未打包目录）与一键打包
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
| 音源抽象与插件宿主契约 | `:core:source` | 纯 JVM（仅依赖 `:core:model`），0 Android / 0 Compose / 0 OkHttp / 0 Room / 0 Media3 |
| 插件沙箱、JS 垫片与加密凭据存储 | `:core:plugin-runtime` | **严格 0 Compose / 0 Room / 0 Media3**；严禁内置任何第三方平台域名/脚本/签名逻辑 |
| 纯 JVM 媒体容器/二进制遍历 | `:core:media-container` | 0 Android / 0 Compose / 0 `:core:model` 依赖，仅提供容器级原语 |
| 通用弹簧 / 曲线 / 转场纯数学 | `:core:jelly` | Layer-0，0 业务/设计系统/Hilt/M3/`backdrop` 依赖 |
| 光学折射 / 玻璃原语 / 模糊池 | `:core:liquidglass` | 全仓唯一允许接触 `com.kyant.backdrop.*` 的模块 |
| 独立动效/浮层交互模块 | 复用 `:core:liquidmenu` 或新建 `:core:<feature>` | 优先仅依赖 `:core:liquidglass`（自动透传 `:core:jelly`），复用 `build-logic` 约定插件 |
| 跨 Android 模块共享协程限定符 / 作用域 | `:core:common` | 0 Compose / 0 Room / 0 Media3 / 0 OkHttp，按需供 Android 模块依赖 |
| 纯后台/扫描/解析/音频/同步引擎 | 对应 0-Compose 模块（`:core:subsonic`/`database`/`playback`/`lyrics`/`local-scanner`） | **严格 0 Compose 依赖**，在线同步并发 `<= 4`，本地与在线严格隔离 |
| 跨页通用组件 / 图标 / 主题 | `:core:designsystem-am` | 不引入业务页或 Room/Playback 依赖 |
| 页面组装 / 路由 / ViewModel / 系统入口 | `:app`（薄壳） | 单文件目标 300–500 行，新状态域建独立 State Holder / ViewModel，不往大文件堆砌 |

### 7.2 高频扩展要点
- **插件相关更新必同步插件开发指南（硬性）**：凡涉及插件契约、运行时垫片、网络/代理策略、DRM/自适应流播放、预热或插件 UI/导航行为的任何改动，先在纯 JVM `:core:source` 声明契约（如涉及）、于对应模块净室实现并补齐 `InProcessQuickJsEngine` + `MockWebServer` 等 JVM 单测，**均必须同步更新** [docs/PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md)、[docs/PLUGIN_DEVELOPMENT_GUIDE.en.md](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md)，并按需更新 [docs/plugin-sdk/plugin.manifest.schema.json](docs/plugin-sdk/plugin.manifest.schema.json)、[docs/plugin-sdk/weilox-plugin.d.ts](docs/plugin-sdk/weilox-plugin.d.ts) 与 [docs/plugin-sdk/demo-plugin-pkg/](docs/plugin-sdk/demo-plugin-pkg/plugin.json)，运行 `verifyPluginScript` / `packPluginZip`（严禁引入任何真实第三方平台名称、域名或脚本）。
- **新增 OpenSubsonic 接口**：`dto/SubsonicDtos.kt`（字段全给默认值）→ `SubsonicMappers.kt` → `SubsonicApiClient.kt` → `DefaultSubsonicApiClient.kt`（走 `httpExecutor.execute` 自动继承动态盐与容灾）→ `MockWebServer` JVM 单测。
- **新增 Room Schema 迁移**：Entity/DAO 必须含 `serverId` → 升版本号 → `DatabaseMigrations.kt` 写显式 SQL 迁移（禁破坏性迁移）→ `clearServerData()` 同步清理 → 导出并核对 `schemas/*.json`。
- **新增 `@IntoSet` 歌词源**：在 `:core:lyrics/provider/` 实现 `LyricsProvider` 并在 `LyricsModule.kt` 用 `@IntoSet` 绑定，外部在线源须受用户开关门控。
- **新增状态栏歌词 Sink**：在 `:core:playback/lyrics/StatusBarLyricsSinks.kt` 实现 `StatusBarLyricsSink`，所有系统 IPC 包裹 `runCatching` 并保持默认关闭 0 IPC。
- **新增 Jelly + LiquidGlass 浮层动效**：实现 Layer-0 `JellyOverlayTransition`（输出几何帧 + `glassOpticsWeight` / `backdropBlurFraction`）并通过 `CompositionLocal` 或参数插槽注入，统一消费 `LocalJellyTimeScale` 与 `rememberReducedMotion()`，复用 `rememberQuantizedBlurEffectPool()`。
- **交付闭环**：纯 JVM 单测全绿 → 架构边界与 `lintVitalRelease` 通过 → 本地编译 `arm64-v8a` APK → 性能/功耗/0 崩溃验收 → 同步本文档 → 默认仅推送 `origin/main`（仅用户明确要求时手动触发 GitHub Release）。
