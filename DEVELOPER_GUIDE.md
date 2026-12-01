# WeiloX — 架构与开发指南

> 本文档面向所有参与 **WeiloX**（原生 Android Navidrome / OpenSubsonic & 本地无损音乐客户端）的开发者与 AI 代理。通读一次即可掌握固定工作节奏、15 模块依赖边界、全量源码结构、核心数据流、动效/光学参数、性能红线与构建发布命令。

---

## 0. 新会话开工速查（硬性工作节奏，必读）

1. **当前版本与自动递增**：当前版本 **`1.18`**（`versionCode = 19`，`app/build.gradle.kts`）。每次代码/功能/动效更新交付时，自动递增 `versionName` **`+0.01`**（固定两位小数 `X.YY`）并同步 `versionCode` **`+1`**，且必须同步更新本文档（含 `pi-web` 协作产出）。
2. **标准交付顺序（严禁颠倒）**：
   - ① 本地运行全模块/相关模块 JVM 单测，编译 `arm64-v8a` Debug + Release APK（含 `:app:lintVitalRelease`）；
   - ② 将 `arm64-v8a` 包复制覆盖至本机 SFTP 手机发送目录（`<apk-export-dir>`，**绝不投递 `x86_64`**）：
     - `app-arm64-v8a-debug.apk`
     - `WeiloX-v<versionName>-arm64-v8a-release.apk`
   - ③ 同步更新 `DEVELOPER_GUIDE.md` 并推送至 `origin/main`（https://github.com/KevinChen222/WeiloX）；
   - ④ 手动触发 GitHub Actions `Build APK`（`workflow_dispatch`，`publish_release=true`）构建并发布 GitHub Release（仅展示带版本号的 Release APK + `SHA256SUMS.txt`，绝不混入 Debug 包；CI 严格仅保留 `workflow_dispatch`，严禁添加 `push`/`pull_request` 自动触发）。
3. **无头模拟器验收纪律**：
   - 宿主机常挂无线调试物理手机，**严禁执行裸 `adb`**，所有模拟器操作必须显式带 `-s emulator-5554`（或 `ADB_SERIAL=emulator-5554`）。
   - 启动模拟器**必须带 `-no-window` 后台无头运行**（绝不弹出桌面窗口），优先复用 [scripts/run-emulator-test.sh](scripts/run-emulator-test.sh) 中的启动参数与 `pm_ready` / `wm dismiss-keyguard` 逻辑；用守护进程启动避免 shell 退出被回收。
   - 日常验收聚焦：**安装启动 + 新增核心功能生效 + 主页流畅滑动 + 0 崩溃/0 ANR**，不做冗长逐帧录屏（逻辑由 JVM 单测覆盖，高刷手感留真机）。
4. **`pi-web` 子代理协作纪律**：
   - 将 `pi-web` 视作与 swarm 成员同等重要的子代理；其产出由主代理基于源码与测试核验，并**像自己开发的一样同步写入 `DEVELOPER_GUIDE.md`**。
   - 统一通过**内置浏览器**打开 `http://127.0.0.1:30141/?cwd=%2Fhome%2Fkevin-chen%2Fpi-cwd%2F20261013` 发起对话（方便用户实时查看）；提示词中**明文告知允许其使用子代理**；保持 `pi-web` **默认模型与默认思考度**，并划定与主代理互不重叠的文件边界避免写冲突。
5. **视觉/动效视频驱动与净室纪律**：
   - WeiloX 拥有独立成熟的自有视觉与动效体系，不设第三方应用标杆。凡视觉、交互或动效细节未明确，**先向用户索要短参考视频逐帧对齐再动手**，严禁臆测。
   - 全部功能净室独立 Kotlin/Compose 编写；严禁将真实服务器密码、API Key 或私网/Tailscale IP 写入仓库。

---

## 1. 项目定位、工具链锁定与核心避坑

- **品牌与升级兼容**：正式名 **WeiloX**（开源协议 `GPL-3.0-or-later`，内置 FFmpeg 8.1.2 采用 `LGPL-2.1-or-later` 并随仓提供源码与构建脚本）；全链路网络请求统一上报 `User-Agent: WeiloX/<versionName> (Android)`、`X-Client: WeiloX` 与 OpenSubsonic 参数 `c=WeiloX`。为保证平滑覆盖升级与数据零损，刻意保留既有 `applicationId`（`com.amplayer.navidrome`）、包名、插件前缀 `amplayer.*` 与 Room 库名。
- **核心架构特征**：100% Jetpack Compose + Material 3 + Room v4 SSOT + Paging 3 + FTS4 + Media3 ExoPlayer（`MediaLibraryService` 与 Compose 零耦合）+ 实时光学液态玻璃（`:core:liquidglass` 私有封装 `kyant0:backdrop:1.0.6`，API 29–32 静态透明优雅回退）+ Layer-0 果冻物理（`:core:jelly`）+ 60/120fps 逐字歌词 + Debug 工具 R8 零字节残留。

### 1.1 锁定工具链（`gradle/libs.versions.toml`）

| 组件 | 锁定版本 | 说明 / 避坑 |
| :--- | :--- | :--- |
| **JDK / Gradle** | **JDK 17** (`/usr/lib/jvm/java-17-openjdk-amd64`) | NTFS/挂载目录统一用 `JAVA_HOME=... bash ./gradlew ... --no-daemon` |
| **Android SDK / AGP** | `compileSdk 36` / `targetSdk 35` / `minSdk 29` / AGP `8.13.2` | 启用 R8 Full Mode、`nonTransitiveRClass`；`configuration-cache=false` |
| **Kotlin / KSP / Compose** | Kotlin `2.3.21` / KSP `2.3.14` / Compose BOM `2026.05.01` (`1.11.2`) | K2 + Strong Skipping；挂载 `compose_stability_config.conf` |
| **Hilt** | `2.58` (`androidx.hilt` `1.3.0`) | `AndroidHiltConventionPlugin` 强制对齐 `kotlin-metadata-jvm:2.3.21` |
| **Media3 / Room / Paging** | Media3 `1.11.1` / Room `2.8.5` (`exportSchema=true`) / Paging `3.4.2` | 禁用 `fallbackToDestructiveMigration()` |
| **OkHttp / Coil 3** | OkHttp `5.3.2` / Coil `3.5.0` | 共享连接池 + 去盐封面缓存 |
| **视觉 / 歌词 / 基准** | Capsule `2.1.3` / Backdrop `1.0.6` / Lyrics `0.5.1 & 1.0.19` / Glance `1.2.0` / Benchmark `1.5.0` | **切勿单独升级** `coil3>=3.6`、`backdrop>=2.x`、`lyrics-ui>=2.x`、`hilt>=2.59`（均需 AGP 9 + SDK 37）；已全仓移除死依赖 `haze` |

---

## 2. 15 模块全景拓扑与硬性架构边界

### 2.1 模块依赖图

```mermaid
flowchart TD
    APP[":app (Shell, UI, ViewModels, Widgets, Shortcuts, Backup, Debug Lab)"]
    BENCH[":benchmark (Macrobenchmark & BaselineProfile)"]

    MINI[":core:miniplayer (MiniPlayerBar, MorphEngine, SheetState, UnifiedHost)"]
    CTX[":core:contextmenu (WeiloX Context Menu Adapter over :core:liquidmenu)"]
    LM[":core:liquidmenu (Standalone Liquid Menu Engine, Droplet, Sliding Lens)"]
    LYRUI[":core:lyrics-ui (Dynamic Lyrics UI, Physics, Share Card, AutoHide)"]
    DS[":core:designsystem-am (Theme, BottomChrome, Fluid AGSL, Coil 3, Motion)"]
    LG[":core:liquidglass (Liquid Glass Optics, BlurPool, Touch Physics, Buttons)"]
    JLY[":core:jelly (Layer-0 Pure Jelly Physics, TimeScale, Bloom & Zoom Math)"]
    LS[":core:local-scanner (0-Compose Multi-Folder Scan, 4-Way Parse, CUE/M3U)"]
    LYR[":core:lyrics (0-Compose Parsers, @IntoSet Providers, Room Cache)"]
    PB[":core:playback (0-Compose Media3 Service, Cache, Offline, Scrobble, DSP)"]
    DB[":core:database (Room v4 SSOT, Paging 3, FTS4, Local Playlists)"]
    SUB[":core:subsonic (OpenSubsonic REST, Auth, TOFU TLS, <=4 Sync Cap)"]
    MDL[":core:model (Pure JVM Domain Models, 0 Android Deps)"]

    BENCH -. "targetProjectPath" .-> APP
    APP --> MINI & CTX & LYRUI & DS & LS & LYR & PB & DB & SUB & MDL
    MINI --> DS
    CTX --> LM & DS
    LM --> LG
    LYRUI --> DS & MDL
    DS --> LG & SUB & MDL
    LG --> JLY
    LS --> DB & LYR & MDL
    LYR --> DB & SUB & MDL
    PB --> DB & SUB & MDL
    DB --> SUB & MDL
    SUB --> MDL
```

### 2.2 模块职责与硬性边界矩阵

| 模块 | 约定插件 | 直接依赖 | 硬性边界约束 |
| :--- | :--- | :--- | :--- |
| `:core:model` | `amplayer.jvm.library` | 无 | **纯 Kotlin JVM，0 Android 依赖**；全部模型在 `compose_stability_config.conf` 标记 Stable |
| `:core:jelly` | `android.library`, `library.compose` | 无 | **Layer-0 纯物理底座**：0 `:core:designsystem-am`/`:core:model`/Hilt/M3/Coil/`backdrop` 依赖；收口 `JellyTimeScale`（`k'=k·f²`）、`JellyPhysics`、`JellyBloomMath`、`JellyZoomTransitionMath` |
| `:core:subsonic` | `android.library`, `hilt` | `api(:core:model)` | OpenSubsonic 协议、动态盐/API Key 鉴权、TOFU TLS、双链路容灾、全局在线同步并发上限 **`<= 4`**；0 UI/DB 依赖 |
| `:core:database` | `android.library`, `hilt`, `room` | `api(:core:model)`, `api(:core:subsonic)` | Room v4 SSOT（22 表/12 DAO）；全部按 `serverId` 隔离；含设备本地歌单兜底（Subsonic 50 / HTTP 403 自动降级）与 `pending_scrobbles` |
| `:core:playback` | `android.library`, `hilt` | `api(:core:model)`, `api(:core:database)`, `impl(:core:subsonic)` | **严格 0 Compose 依赖**；独立前景 `MediaLibraryService`、双层缓存/离线、`.cue` 切片/APE/FFmpeg 回退、Scrobble、DSP 与 Android Auto |
| `:core:lyrics` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:subsonic)`, `impl(:core:database)` | **严格 0 Compose / 0 `:core:designsystem-am`**；多格式解析器、Hilt `@IntoSet` 多源回退、Room 缓存 |
| `:core:local-scanner` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:database)`, `impl(:core:lyrics)` | **严格 0 Compose / 0 `:core:designsystem-am`**；本地多文件夹清单、4 路并行增量解析、Poweramp 风格扫描规则、`.cue`/`.m3u`；与在线服完全隔离 |
| `:core:liquidglass` | `android.library`, `library.compose` | `api(:core:jelly)` | **底层液态玻璃光学引擎**：0 业务/设计系统/Hilt/M3/Coil/Haze 依赖；**全仓唯一私有封装 `kyant0:backdrop:1.0.6` 模块**，下游 0 `com.kyant.backdrop.*` 泄漏 |
| `:core:liquidmenu` | `android.library`, `library.compose` | `api(:core:liquidglass)` | 独立浮层菜单引擎（按压泛光、拖拽直开/滑选、水滴形变、统一滑选透镜与橡皮筋面板）；0 设计系统/业务/Hilt/M3 依赖 |
| `:core:designsystem-am` | `android.library`, `library.compose`, `hilt` | `api(:core:model)`, `api(:core:liquidglass)`, `impl(:core:subsonic)` | 主题/字体/色彩/封面管线、分体底栏（含 4 态搜索变形）、AGSL 流体背景与 `AmMotion`/`AmJellyPhysics` 兼容门面 |
| `:core:miniplayer` | `android.library`, `library.compose` | `api(:core:designsystem-am)` | 独立迷你播放器与单容器果冻形变宿主；0 `backdrop`/Room/Subsonic/Playback/Hilt 依赖 |
| `:core:contextmenu` | `android.library`, `library.compose` | `api(:core:liquidmenu)`, `api(:core:designsystem-am)` | 面向 WeiloX 的菜单薄适配层（`244dp` / `34dp` 面板、顶部三列快捷条、组间细线）；0 业务/Hilt 依赖 |
| `:core:lyrics-ui` | `android.library`, `library.compose` | `api(:core:model)`, `impl(:core:designsystem-am)` | 动态歌词 UI、60/120Hz 物理排版、逐字绘制、分享卡片、双 5s 焦点模式与 `LyricsControlsSheet`；0 `:core:lyrics`/Playback/Hilt 依赖 |
| `:app` | `android.application`, `application.compose`, `hilt`, `aboutlibraries` | 全部 13 个 `:core:*` | 薄壳组装、导航、领域 ViewModel、页面 UI、Glance Widget、Shortcuts、SAF 备份与 Debug 隔离工具 |
| `:benchmark` | `com.android.test`, `baselineprofile` | `targetProjectPath=":app"` | Macrobenchmark 与 Baseline Profile 生成器，不打入正式 APK |

### 2.3 `build-logic` 约定插件（`build-logic/convention/src/main/kotlin/`）

- `amplayer.android.application` / `amplayer.android.library`：统一 SDK 36/35/29 与 JVM 17。
- `amplayer.android.application.compose` / `amplayer.android.library.compose`：统一 Compose BOM、`compose_stability_config.conf` 与 `-PcomposeCompilerReports=true`。
- `amplayer.android.hilt`：KSP + Hilt + 强制对齐 `kotlin-metadata-jvm`。
- `amplayer.jvm.library`：纯 JVM 模块配置（`:core:model`）。

---

## 3. 逐模块精准源码地图

### 3.1 `:core:model`（`com.amplayer.navidrome.core.model`）
- `ServerConfig.kt`（`ServerId`、`ServerConfig`、`AuthMode`、`OpenSubsonicCapabilities`）、`MusicModels.kt`（`Song`、`Album`、`Artist`、`ArtistRef`、`Playlist`、`Genre`、`MusicFolder`）、`AlbumSortOrder.kt`（`LibraryAlbumSortOrder`、`ArtistAlbumSortOrder`、`AlbumSortComparators` 缺失年份恒置末）、`AudioQuality.kt`、`PlaybackModels.kt`（`RepeatMode`、`QueueItem`、`QueueSection`、`QueueSourceContext`、`ReplayGainMode`）、`LyricsModels.kt`（`LyricsTrack`、`LyricLine`、`LyricWord`、`VoiceAgent`、`LyricsSource`、`LyricsDisplayPreferences`）。

### 3.2 `:core:subsonic`（`com.amplayer.navidrome.core.subsonic`）
- **接口与池**：`SubsonicApiClient.kt`、`CoverArtUrlProvider.kt`、`ServerRepository.kt`、`ServerDraft.kt`、`SubsonicExceptions.kt`、`SubsonicUrlNormalizer.kt`、`SharedOkHttpClient.kt`、`StreamingOkHttpClient.kt`（共享连接池，延长超时至 15s/25s/30s 应对 NAS 唤醒）、`di/SubsonicModule.kt`。
- **鉴权/安全/存储**：`auth/SubsonicAuthGenerator.kt`（动态盐 MD5 / API Key + `tokenInfo` 写权限校验）、`CredentialCipher.kt`（Keystore AES-GCM）、`storage/DataStoreServerRepository.kt` & `ServerBackupValidation.kt`（v2 备份导入导出并重加密落盘）、`tls/TofuTlsManager.kt`（SHA-256 指纹钉扎）。
- **网络与映射**：`network/ServerEndpointResolver.kt`（LAN→WAN 自动切换）、`network/SubsonicHttpExecutor.kt`（`formPost` 协商）、`network/DefaultSubsonicApiClient.kt`（`songLyrics` v2 自动带 `enhanced=true` + 能力探活回写；在线同步并发上限 `<= 4`）、`network/DefaultCoverArtUrlProvider.kt`、`dto/SubsonicDtos.kt` & `SubsonicMappers.kt`、`dto/SubsonicLyricsDtos.kt` & `SubsonicLyricsMapper.kt`（Navidrome `cueLine`/`agents` UTF-8 字节偏移还原与旧结构兼容）。

### 3.3 `:core:database`（`com.amplayer.navidrome.core.database`）
- `AmPlayerDatabase.kt`（v4，22 表 / 12 DAO）、`migration/DatabaseMigrations.kt`（`MIGRATION_1_2`..`3_4`）、`schemas/.../1.json..4.json`。
- `dao/AlbumDao.kt`、`paging/AlbumRemoteMediator.kt` & `AlbumReleaseYearRemoteMediator.kt`（独立 `RELEASE_YEAR_SYNC` 键按发行年分页）、`repository/OfflineFirstLibraryRepository.kt`（含按 `serverId` 隔离的设备本地歌单持久化）、`search/FtsQuerySanitizer.kt` & `SearchCoordinator.kt`（本地 FTS4 + 远端 `search3` 合并去重）、`repository/RoomPlaybackPersistenceRepository.kt`、`RoomLyricsCacheRepository.kt`、`RoomOfflineDownloadStore.kt`、`RoomSyncMutationRepository.kt`。

### 3.4 `:core:playback`（`com.amplayer.navidrome.core.playback`，0 Compose）
- **服务与时钟**：`PlaybackService.kt`（前景 `MediaLibraryService`）、`PlaybackEngine.kt`、`PlaybackPositionInterpolator.kt`（单调锁相插值时钟，250ms 轮询实现零回跳 60/120Hz 歌词消费）、`DefaultPlaybackController.kt`、`PlaybackController.kt`、`PlaybackUiState.kt`（含按 period 透传的实际编码/解码器/AudioTrack 遥测 `audioTelemetry`）、`PlaybackSettings.kt`、`DataStorePlaybackSettingsRepository.kt`。
- **流媒体/离线/缓存**：`stream/SubsonicMediaSourceFactory.kt`（`.cue` Media3 `ClippingConfiguration` 切片 + APE）、`DurationInjectingMediaSource.kt`、`TranscodeOffsetSeekController.kt`、`cache/*`、`buffer/AmLoadControlFactory.kt`（12 MB 上限）、`network/NetworkStreamPolicy.kt`（Wi-Fi 与蜂窝默认 `ORIGINAL` 原画直出）、`NasResilientLoadErrorPolicy.kt`（1/2/4/8s 退避）、`download/`（`OfflineStorageDirs` 严格隔离永久下载与 `SimpleCache`、`DynamicLruCacheEvictor`、`StreamCacheController`、`OfflineRangeDownloader`、`OfflineDownloadManager` 并发 2 + 缓存零流量拷贝、`UnifiedAudioDataSourceFactory`）。
- **队列/同步/DSP/生态**：`queue/DualTierQueueManager.kt`、`crossfade/CrossfadeEngine.kt`、`autoplay/AutoplayRadioController.kt`、`sync/ScrobbleTracker.kt`（起播即报 NowPlaying、单调累计真实听歌时长、持久化优先 `pending_scrobbles`，日志标签 `WeiloXScrobble`）、`StarSyncManager.kt`、`OfflineSyncWorker.kt`、`dsp/`（`AmRenderersFactory` MediaCodec 优先 + FFmpeg 后备、`ReplayGainAudioProcessor`、`PlaybackSpeedConfig`、`AudioEffectsManager`）、`timer/SleepTimerController.kt`、`auto/*`、`lyrics/StatusBarLyricsBridge.kt` & `StatusBarLyricsSinks.kt`（默认关闭 0 IPC）、`compat/PromotedOngoingCompat.kt`、`media/MediaMetadataMapper.kt`、`media/WavEmbeddedArtworkExtractor.kt` & `media/probe/*`（ISO BMFF `stsz`/`stts` 精准码率探测）。

### 3.5 `:core:lyrics`（`com.amplayer.navidrome.core.lyrics`，0 Compose）
- `parser/`（`LrcParser`、逐字 `EnhancedLrcParser` / `YrcParser` / `QrcParser` / `TtmlParser`、`LyricsParserRegistry`、`LyricsInterludeInjector`）。
- `provider/`（`LyricsProvider` `@IntoSet`：`OpenSubsonicLyricsProvider` → `EmbeddedTagLyricsProvider` → 可选 `AmllTtmlDbLyricsProvider` → 可选 `LrcLibLyricsProvider`）。
- `repository/DefaultLyricsRepository.kt`、`prefs/DataStoreLyricsPreferencesRepository.kt`、`di/LyricsModule.kt`。

### 3.6 `:core:local-scanner`（`com.amplayer.navidrome.core.localscanner`，0 Compose）
- 多文件夹清单管理（`LocalFolderManifest` 启停/追加/统计）、4 路并行元数据解析与增量缓存复用、散落单曲归类与封面回退（内嵌→同名图→目录封面→专辑回填）、RIFF/RF64 WAV 标签解析、Poweramp 风格扫描规则（多值 Chip 词边界分隔符、`UnSplit` 白名单、旧标签编码自动/手动切换、`.m3u` UTF-8 开关、`.cue` 虚拟分轨专辑）。

### 3.7 `:core:jelly`（`com.amplayer.navidrome.core.jelly`，Layer-0）
- `JellyTimeScale.kt`（唯一 `k' = k · f²` 慢放与 `LocalJellyTimeScale`）、`JellyPhysics.kt`（曲线、橡皮筋阻尼、越界分解、120Hz 谐振仿真）、`JellyBloomTransition.kt`（领域无关 `JellyOverlayTransition` 契约 + `JellyBloomMath` C0 连续散开/收拢）、`JellyZoomTransitionMath.kt`（专辑共享封面缩放展开/回缩与 2D 封面甩动回弹纯数学核）。

### 3.8 `:core:liquidglass`（`com.amplayer.navidrome.core.liquidglass`）
- `tuning/`：`LiquidGlassTuning.kt`（`masterBrightnessScale = 0.45f` / `lensSheenBrightnessScale = 0.50f`、`gateDockRestingLens = true`、各角色光学预设）、`BottomBarBlurDefaults.kt`（`0..32 dp`，默认 `10 dp`）。
- `tokens/`：`LiquidGlassEnvironment.kt`、`LiquidGlassTier.kt`（统一路由 API 33+ `LIQUID_GLASS_BACKDROP` 与 API 29–32 `FEATHER_STATIC`）、`DynamicGlassTint.kt`。
- `optics/`：`LiquidGlassSafety.kt`（尺寸/SDF 钳位 + `ThreadLocal` 防递归守卫）、`LiquidBackdropHost.kt`（不透明 `LiquidBackdrop` 与 `liquidGlassSource`）、`BackdropLuminanceSampler.kt`（事件驱动 0 滚动采样，滚动停 140ms / 离散切换 220ms 采样 + 32 桶直方图 + `[0.50, 0.64]` 迟滞 + `760ms` 统一过渡）、`LiquidGlassLensPrimitive.kt`（全仓唯一 `drawBackdrop` 封装）、`LiquidSlidingLens.kt`、`QuantizedBlurEffectPool.kt`（共享单 Pass 量化模糊池）。
- `physics/` & `components/`：`LiquidTouchMath.kt`、`LiquidButtonState.kt`、`LiquidButtonGesture.kt`、`LiquidInteractiveHighlight.kt`、`LiquidGlassSurface.kt`、`LiquidGlassButton.kt`（`LiquidGlassButton` / `LiquidGlassCircleButton` / `liquidInteractiveGlass`）。

### 3.9 `:core:liquidmenu` & `:core:contextmenu`
- `:core:liquidmenu`：独立可复用液态玻璃菜单引擎（按压泛光与拖拽直开/滑选触发器 `liquidMenuTrigger`、`EjectSpring`/`AbsorbSpring` 物理水滴形变、`LiquidMenuSlidingLensOverlay` 统一滑选折射透镜、居中轴 Q 弹橡皮筋面板、零全屏背景模糊/暗幕）。
- `:core:contextmenu`：WeiloX 薄适配层（`AmContextMenuHost`、`amContextMenuTrigger`、`244dp`/`34dp` 局部磨砂折射面板、顶栏三列快捷条、组间缩进细线）。

### 3.10 `:core:designsystem-am`（`com.amplayer.navidrome.core.designsystem`）
- **主题/色彩/物理 (`theme/`, `motion/`)**：`AppleMusicTheme.kt`（桥接 `LocalAmCustomFontFamily`、`LocalJellyTimeScale`、`LocalLiquidGlassEnvironment`）、`AmThemeMode.kt`、`AmColors.kt`、`AmTypography.kt`、`AmShapesAndSpacing.kt`（G2 超椭圆；`tabBarHeight = 54.dp`、`miniPlayerHeight = 44.dp`、`bottomChromeGap = 7.dp`）、`ArtworkPaletteExtractor.kt`（双套独立取色：专辑页与明暗解耦的纯色外缘聚类 `AlbumBackdropPalette` + 播放页多色流体 `ArtworkPalette`）、`motion/AmMotion.kt`、`AmJellyPhysics.kt`、`AmSheetReboundPhysics.kt`。
- **底栏与核心组件 (`components/`)**：
  - `AmMiniPlayerChromeMotion.kt`：双通道重叠弹簧规划器（`AmMiniPlayerChromeState`）。
  - `AmBottomChrome.kt` + `AmBottomTabCapsule.kt` + `AmBottomChromeMath.kt`：三文件高内聚分体底栏——展开态 `54dp` 主胶囊 + `54dp` 搜索圆钮 + `7dp` 间距，滚缩态 `44dp` 等高三件套；**4 态搜索无缝变形联动**（`AmDockSearchConfig`、`AmLiquidGlassSearchCapsule`、`AmCircularGlassCloseButton`、`computeSplitDockSearchRowGeometry` 恒定 `7dp` 间距、`computeDockSearchImeLiftPx` C1 连续布局相 IME 跟随、左侧胶囊支持 `collapsedTabOverride` 回跳上一主标签、键盘弹出时 MiniPlayer 淡出并布局相反向偏移防误触；非搜索态新增通道恒为 `0`，对原有动画 0 干扰/0 掉帧）；`adaptiveBackdrop` 同步驱动胶囊底色、静息遮罩与 5 阶底部渐变阴影。
  - `AmMarqueeText.kt`、`AmPlaybackMotion.kt`（可逆 Play/Pause 形变、3 三角 Hermite 切歌丝带、收藏弹跳）、`AmTrackRowPress.kt`、`AmElasticSlider.kt`、`AmNowPlayingArtwork.kt`、`AppleMusicCollapsingTopBar.kt`、`AmHaptics.kt`、`AmFoundationComponents.kt`、`AmIcons.kt`（圆润实心小房子 `ListenNow` 等全套 SF Symbols 风格粗圆头矢量图标）、`AmImmersiveColorBackdrop.kt`、`AmNowPlayingEqualizerBars.kt`。
- **封面与流体背景 (`cover/`, `fluid/`)**：`SubsonicCoverRequest.kt`、`SubsonicCoverFetcher.kt`（去盐缓存键 `cover:<serverId>:<coverArtId>:<sizePx>`）、`WavEmbeddedArtworkExtractor.kt`、`AmImageLoaderFactory.kt`（磁盘缓存配额 `64..2048 MB`，默认 `256 MB`）、`AmCoverArtwork.kt`、`fluid/FluidArtworkBackground.kt`（60fps 7 门控 AGSL 真实封面多层流体背景 + 16 槽预热 LRU + API 31–32/29–30 回退）。

### 3.11 `:core:miniplayer` & `:core:lyrics-ui`
- `:core:miniplayer`：`MiniPlayerModels.kt`（`LocalMiniPlayerContentRevealProvider`）、`MiniPlayerMorphEngine.kt`（非对称四边果冻 + 速度自适应着陆回弹 + 双向一致光学交接）、`MiniPlayerSheetState.kt`（零壳层重组状态机 + 原子交接防叠暗 + `marqueeResetEpoch`）、`MiniPlayerBar.kt`、`UnifiedMiniPlayerHost.kt`。
- `:core:lyrics-ui`：`NowPlayingLyricsSlot.kt`、`LyricsControlsAutoHide.kt`（与 `LyricManualScrollState` 解耦的双 5s 焦点状态机）、`LyricsControlsSheet.kt`（液态玻璃浮层，由歌词页 `•••` 唤起）、`AppleMusicLyricsView.kt`、`LyricsSpringPlacement.kt`（`LookaheadScope` + 逐行弹簧 + `+50ms`/行波浪级联）、`LyricsDepthBlurPool.kt`（96 槽量化景深模糊）、`LyricsLineRow.kt`、`KaraokeWordText.kt`（零 `saveLayer` 扫字：边缘词双槽乒乓 AGSL `RuntimeShader` + 长音节柔和辉光）、`InterludeDotsRow.kt`、`share/*`（无权限导出 PNG 歌词卡片）。

### 3.12 `:app`（`com.amplayer.navidrome`）
- **入口与壳层**：`AmPlayerApp.kt`（Coil 初始化 + 启动器双图标别名自检）、`MainActivity.kt`（高刷锁 + Edge-to-Edge + Shortcuts + `onStop` 裁剪图片内存缓存）、`ui/AppleMusicAppShell.kt`（顶层壳层，提供 `LocalCustomAvatarPath` / `LocalLiquidBackdrop` / `LocalAmBottomChromePadding` 等）、`ui/AppShellBrowseHost.kt`（Layer 0 浏览宿主 + `SignedInBrowseBackHandler` 含搜索分级返回）、`ui/AppShellOverlayHosts.kt`（`AppShellBottomDockHost` 组装 `AmDockSearchConfig` 与零重组 IME 偏移、模态宿主、全屏播放页宿主与全局弹窗）、`ui/AmbientArtworkLoader.kt`。
- **导航与状态 (`ui/navigation/`)**：`AppShellNavigationState.kt`（`selectedTab`、`lastPrimaryTab`、`isSearchActive`、`searchAutoFocusToken`、`searchCommitToken`、`BrowseDetailScrollStates` LRU 保活）、`BrowseBackStack.kt`（去环防嵌套）、`IosParallaxNavTransition.kt`（确定性双层 `Animatable` 视差导航）、`DockScrollMinimization.kt`（高阈值快滑展开）、`AlbumZoomTransitionState.kt` & `AlbumZoomTransitionHost.kt`（共享封面缩放展开 + 2D 拖拽甩动回弹 + 视口裁剪 + 滚动关闭交叉淡变）。
- **领域 ViewModel 与数据**：`ServerSessionViewModel.kt`、`LibraryBrowseViewModel.kt`（`RouteDetailStateCache` 路由隔离 + Room Paging 3 排序）、`UiSettingsViewModel.kt`（主题/底栏模糊/字体/用户头像/缓存配额/播放设置）、`ServerSessionCoordinator.kt`、`downloads/DownloadsViewModel.kt`、`lyrics/LyricsViewModel.kt`、`playlists/PlaylistEditor*.kt`、`settings/BackupViewModel.kt`、`data/AppUiPreferences.kt`（含 `customAvatarPath`）、`data/CustomFontManager.kt`、`data/CustomAvatarManager.kt`（**经 `pi-web` 协作实现**：32 MB 流式校验、`ImageDecoder` 软件中心裁切至最大 `512×512`（全景长边上限 `2048px`）、`ATOMIC_MOVE` + `fsync` 原子落盘至 `filesDir/custom_avatars/`、`Mutex` 串行与旧文件清理）。
- **核心页面**：
  - `ListenNowScreen.kt`（主页下拉刷新、自由横滑 Hero、`UserAvatarButton` 读取 `LocalCustomAvatarPath` 经 Coil 3 `AsyncImage(ContentScale.Crop)` 渲染自定义圆形头像，缺省/失败无缝回退首字，覆盖主页/资料库/搜索页三处入口）、`LibraryScreen.kt`（统一 22dp 线框图标、`ALL_ALBUMS` 发行时间排序、缩放锚点）、`SearchScreen.kt`（与底栏内置搜索胶囊 4 态联动：`!isSearchActive` 呈流派浏览网格，`isSearchActive` 呈最近搜索纵向列表或分组结果，不触发底栏滚缩）。
  - `AlbumDetailScreen.kt`（纯色沉浸封面底 + 独立状态栏极性适配 + 最多双曲风 `AlbumMetadataFormatter`）、`ArtistDetailScreen.kt`（1:1 顶满 Hero + 2 列按发行年专辑网格）、`PlaylistDetailScreen.kt`、`OnboardingServerScreen.kt`（支持首次启动直接导入 v2 备份）、`ServerManagementSheet.kt` & `AddServerScreen.kt`（支持 `imePadding`）。
  - `SettingsCenterSheet.kt` & `ui/settings/`（外观、双图标切换 `LauncherIconSwitcher`、`CustomAvatarSettingsSection`（**经 `pi-web` 协作新增**：`PickVisualMedia(ImageOnly)` 选图 + 一键恢复默认）、`CustomFontSettingsSection`、音质/播放效果、双配额存储、备份恢复、ColorOS 保活）及 `ui/local/LocalFolderManagerSection.kt` & `LocalScannerSettingsSection.kt`、`AppleMusicContextMenus.kt`（全应用 14 处歌单入口 + 歌词控件菜单项）、`common/ShareMediaHelper.kt`、`OpenSourceLicensesScreen.kt`。
- **播放页 (`ui/player/`)**：`PlayerSheetScaffold.kt`（桥接 `:core:miniplayer`）、`NowPlayingFullScreen.kt` & `NowPlayingGoToSheet.kt`（竖屏三态共享常驻底部控台 + 3 枚纯图标底栏 + 歌名/歌手无底板 `liquidMenuTrigger` 直滑前往）、`NowPlayingControlsView.kt`、`NowPlayingCompactHeader.kt`、`NowPlayingQueueView.kt` & `NowPlayingDetailMotionMath.kt`（拖拽排序 + 歌词↔队列零重组切换）、`NowPlayingIcons.kt`（含 `Dolby Atmos` 双 D）、`PlayerMediaInfo*.kt`、`AudioQualityDialog.kt`（真实英文编码徽章 + 探测状态）、`PlayerExtrasSheet.kt`。
- **生态与隔离**：`widget/AmGlanceWidget.kt`、`shortcuts/AmAppShortcuts.kt`、`backup/BackupManager.kt` & `BackupTransfer.kt`、`app/src/debug/.../debug/`（`DebugPerfHudOverlay`、`DebugEventRecorder`、`MotionLab*`）与 `app/src/release/.../debug/` 空桩、`app/src/main/baseline-prof.txt`。

### 3.13 `:benchmark`
- `BenchmarkJourneys.kt`、`BaselineProfileGenerator.kt`、`StartupAndMotionBenchmark.kt`。

---

## 4. 五条核心端到端数据流

1. **认证、TOFU 与 LAN→WAN 故障转移**：`OnboardingServerScreen` / `AddServerScreen` → `SubsonicUrlNormalizer` 保留子路径 → `TofuTlsManager` 首次指纹确认并钉扎 → `getOpenSubsonicExtensions` 探测能力 → 每请求动态盐/API Key + Keystore AES-GCM 持久化 → 主 URL 失败自动切备 URL。
2. **Room v4 SSOT + Paging 3 + FTS4 + 去盐封面**：UI 仅观察 Room `Flow`/`PagingData`；搜索由 `SearchCoordinator` 先查 FTS4 毫秒出屏再异步合并 `search3`；封面用 `SubsonicCoverRequest` + `SubsonicCoverKeyer` 生成无盐键 `cover:<serverId>:<coverArtId>:<sizePx>`，四档解码（`240/400/640/64`）。
3. **Media3 三级音频路由、DSP 与可靠 Scrobble**：
```mermaid
flowchart LR
    REQ["PlaybackStreamUri"] --> ROUTE["UnifiedAudioDataSourceFactory"]
    ROUTE -->|"1. 永久下载"| FILE["filesDir/offline_downloads"]
    ROUTE -->|"2. 离线模式"| CACHE_OFF["SimpleCache 只读 (0 网络)"]
    ROUTE -->|"3. 在线缓存"| CACHE_ON["cacheDir/audio_stream_cache"]
    CACHE_ON -->|"Miss"| NET["@StreamingOkHttpClient (NAS 1/2/4/8s 重试)"]
    ROUTE -->|"4. timeOffset / 配额=0"| NET
    FILE & CACHE_OFF & CACHE_ON & NET --> EXO["ExoPlayer (12MB LoadControl + ReplayGain + Crossfade + FFmpeg Fallback)"]
    EXO --> SCROB["ScrobbleTracker (Persist-First)"] --> DBQ["Room pending_scrobbles / stars"] --> WORKER["OfflineSyncWorker"]
```
4. **歌词多源回退与 120Hz 零重组渲染**：`LyricsViewModel` 先查 Room `song_lyrics_cache` → 顺序回退 `@IntoSet` 源 → 注入间奏点落库；UI 通过稳定 `PositionProvider` 函数引用驱动，绝不将高频 `positionMs` 放进 Compose `State`；`LookaheadScope` 波浪弹簧 + 96 槽景深模糊 + 双 5s 焦点状态机 + `LyricsControlsSheet` 浮层。
5. **分体底栏 4 态搜索 + 果冻单容器转场 + 统一 Liquid Glass**：
   - **搜索 4 态**：常规态 `[主页|资料库][🔍]` ↔ 搜索浏览态 `[回原Tab圆钮][搜索框]`（MiniPlayer 原位不动、恒定 `7dp` 间距、不强弹键盘）↔ 输入态 `[搜索框][✕]`（隐藏左圆钮与 MiniPlayer，layout phase `offset` 零重组跟随键盘）↔ 收键盘活跃态 `[回原Tab圆钮][搜索框][✕]`（恢复 MiniPlayer）；点 `✕` 回浏览态，点左圆钮回上一主标签。
   - **MiniPlayer ↔ 播放页**：单一 `MiniPlayerSheetState` + `MiniPlayerMorphEngine` 驱动非对称果冻形变与共享封面；`finalizeCollapseHandoff` 同帧原子切换零双层叠暗。
   - **Liquid Glass 分层隔离**：Layer 0、详情页与全屏播放页各自维护独立 `LiquidBackdrop`，配合尺寸钳位与 `ThreadLocal` 递归守卫保证形变与转场全程通透零闪烁。

---

## 5. 核心动效参数、Motion Lab 与 120Hz/低发热红线

### 5.1 现行核心物理与几何参数

| 组件 / Token | 关键参数 | 用途 |
| :--- | :--- | :--- |
| `AmShapesAndSpacing` | `tabBarHeight = 54dp`, `miniPlayerHeight = 44dp`, `gap = 7dp`, 滚缩态 `44dp` 齐高 | 分体底栏与 MiniPlayer 几何 |
| `DOCK_SEARCH_MORPH` / `AUX_CIRCLE` | `ζ=0.85, k=340` / `ζ=0.88, k=420` | 底栏搜索框展开收拢与左圆钮/`✕` 显现 |
| `AmMiniPlayerChromeState` | 收起 X 先 `0.72/0.42s` → `+60ms` Y+X `0.76/0.49s`；展开 Y 先 `0.72/0.35s` → `+60ms` X+Y `0.72/0.42s` | MiniPlayer 常规 ↔ 滚动内联双通道形变 |
| `MiniPlayerExpand` / `Collapse` / `QuickSettle` | `0.80/114` / `0.745/118`（快滑动态至 `0.64/148`）/ `0.88/280` | MiniPlayer ↔ 全屏播放页果冻形变 |
| `TabLensSpring` / `DOCK_PRESS_RELEASE` | `0.80/140` / 临界阻尼 `1.0/220` | 底栏折射滑块与按压释放防二次反弹 |
| `PagePushSpring` / `Pop` | `0.94/155` / Pop `0.85x ≈ 132` | iOS 视差页面推入返回 |
| `JellyZoomTransitionMath` | Open `1.20/759` / Close `1.20/327` / Fling `0.95/160` | 专辑卡片共享封面缩放与甩动回弹 |
| `LyricsSpringPlacement` | `0.90/165` + `+50ms`/行（上限 400ms） | 逐行歌词渐近弹簧与波浪级联 |
| **慢放公式 (`JellyTimeScale`)** | $k' = \max(k \cdot f^2,\ 0.5)$，阻尼比 $\zeta$ 恒定 | Motion Lab `0.25x / 0.5x / 1.0x` 保形慢放 |

- **Motion Lab**：安装 Debug APK 后点击顶部性能 HUD 的 **`LAB`** 进入 6 个隔离动效场景实时调参；Release 源集提供空桩，R8 Full Mode 0 字节残留。
- **Android 15/16 & ColorOS 适配**：`HighRefreshRate.kt` 前台锁最高刷新率、`onStop()` 释放刷新率并清空图片内存缓存；`PromotedOngoingCompat` 适配 Android 16 与 ColorOS 媒体胶囊；`StatusBarLyricsBridge` 默认关闭（0 IPC）；`ColorOsKeepAliveHelper` 跳转电池白名单。

### 5.2 120Hz 零掉帧与低发热红线（不可违背）

1. **零高频顶层重组**：播放毫秒进度、弹簧值、IME 高度等高频变化一律经稳定 lambda（`() -> Float` / `() -> Int`）延迟到 `graphicsLayer` / `offset { }` / `drawBehind` 阶段读取。
2. **禁止帧内分配 G2 Path 与缩放全屏 `liquidGlassSource`**：模态转场统一纯 GPU `translationY` + `alpha`；Layer 0 `liquidGlassSource` 保持 `scale = 1.0f` 静止。
3. **重型底栏跨 IME 常驻挂载**：`AmSplitGlassBottomDock` 在键盘弹起期间保持挂载，仅靠布局偏移与透明度切换。
4. **单 Pass GPU 模糊与时钟门控**：统一复用 `rememberQuantizedBlurEffectPool()`，退场归零 `renderEffect = null`；AGSL 流体背景与歌词绘制时钟在不可见/暂停/被遮挡时立刻停转。
5. **不降级玻璃白闪**：形变与转场期间保持连续液态玻璃，依靠安全钳位与递归守卫防崩溃。
6. **APK 体积与并发预算**：Release `arm64-v8a` 预算 `< 20 MB`（当前 `v1.18` 为 **11 MB**，含 FFmpeg `.so` 与 Baseline Profile）；在线 Navidrome/OpenSubsonic 同步并发严格 **`<= 4`**。

---

## 6. 常用构建、测试、无头模拟器与发布一键命令

```bash
# 1. 全模块 JVM 单元测试（14 个测试模块）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :core:model:test :core:jelly:testDebugUnitTest :core:subsonic:testDebugUnitTest \
  :core:database:testDebugUnitTest :core:playback:testDebugUnitTest \
  :core:liquidglass:testDebugUnitTest :core:liquidmenu:testDebugUnitTest \
  :core:designsystem-am:testDebugUnitTest :core:miniplayer:testDebugUnitTest \
  :core:contextmenu:testDebugUnitTest :core:local-scanner:testDebugUnitTest \
  :core:lyrics:testDebugUnitTest :core:lyrics-ui:testDebugUnitTest \
  :app:testDebugUnitTest --no-daemon

# 2. 本地编译 Debug + Release + lintVitalRelease，并投递 arm64-v8a 至手机 SFTP 目录（不投递 x86_64）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :app:assembleDebug :app:assembleRelease :app:lintVitalRelease --no-daemon && \
cp -f app/build/outputs/apk/debug/app-arm64-v8a-debug.apk <apk-export-dir>/app-arm64-v8a-debug.apk && \
cp -f app/build/outputs/apk/release/app-arm64-v8a-release.apk <apk-export-dir>/WeiloX-v<versionName>-arm64-v8a-release.apk

# 3. 无头模拟器后台启动（必须带 -no-window；或直接复用 scripts/run-emulator-test.sh）
"$ANDROID_HOME/emulator/emulator" -avd amplayer_api35 -port 5554 \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot

# 4. 模拟器精简验收（严禁裸 adb，必带 -s emulator-5554）
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-x86_64-release.apk
adb -s emulator-5554 shell am start -W -n com.amplayer.navidrome/.Launcher8Man
# 验证核心功能、主页滑动与 0 崩溃/0 ANR：
adb -s emulator-5554 logcat -d | grep -cE 'FATAL EXCEPTION|Fatal signal|ANR in com\.amplayer\.navidrome'

# 5. 推送后手动触发 GitHub Actions 构建并发布 Release（严禁靠 push 自动触发）
gh workflow run "Build APK" --ref main -f build_variant=release -f run_unit_tests=true -f publish_release=true

# 6. 校验纯引擎 0 Compose 依赖
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :core:playback:dependencies :core:lyrics:dependencies :core:local-scanner:dependencies \
  --configuration releaseRuntimeClasspath --no-daemon | grep -i compose || echo "ZERO_COMPOSE_VERIFIED"
```

---

## 7. 新功能架构落位与高频扩展 Cookbook

### 7.1 模块落位决策矩阵

| 新增功能类型 | 归属模块 | 硬性约束 |
| :--- | :--- | :--- |
| 纯领域模型 / 枚举 | `:core:model` | 0 Android 依赖，同步登记 `compose_stability_config.conf` |
| 通用弹簧 / 曲线 / 转场纯数学 | `:core:jelly` | Layer-0，0 业务/设计系统/Hilt/M3/`backdrop` 依赖 |
| 光学折射 / 玻璃原语 / 模糊池 | `:core:liquidglass` | 全仓唯一允许接触 `com.kyant.backdrop.*` 的模块 |
| 独立动效/浮层交互模块 | 复用 `:core:liquidmenu` 或新建 `:core:<feature>` | 优先仅依赖 `:core:liquidglass`（自动透传 `:core:jelly`），复用 `build-logic` 约定插件 |
| 纯后台/扫描/解析/音频/同步引擎 | 对应 0-Compose 模块（`:core:subsonic`/`database`/`playback`/`lyrics`/`local-scanner`） | **严格 0 Compose 依赖**，在线同步并发 `<= 4`，本地与在线严格隔离 |
| 跨页通用组件 / 图标 / 主题 | `:core:designsystem-am` | 不引入业务页或 Room/Playback 依赖 |
| 页面组装 / 路由 / ViewModel / 系统入口 | `:app`（薄壳） | 单文件目标 300–500 行，新状态域建独立 State Holder / ViewModel，不往大文件堆砌 |

### 7.2 高频扩展要点
- **新增 OpenSubsonic 接口**：`dto/SubsonicDtos.kt`（字段全给默认值）→ `SubsonicMappers.kt` → `SubsonicApiClient.kt` → `DefaultSubsonicApiClient.kt`（走 `httpExecutor.execute` 自动继承动态盐与容灾）→ `MockWebServer` JVM 单测。
- **新增 Room Schema 迁移**：Entity/DAO 必须含 `serverId` → 升版本号 → `DatabaseMigrations.kt` 写显式 SQL 迁移（禁破坏性迁移）→ `clearServerData()` 同步清理 → 导出并核对 `schemas/*.json`。
- **新增 `@IntoSet` 歌词源**：在 `:core:lyrics/provider/` 实现 `LyricsProvider` 并在 `LyricsModule.kt` 用 `@IntoSet` 绑定，外部在线源须受用户开关门控。
- **新增状态栏歌词 Sink**：在 `:core:playback/lyrics/StatusBarLyricsSinks.kt` 实现 `StatusBarLyricsSink`，所有系统 IPC 包裹 `runCatching` 并保持默认关闭 0 IPC。
- **新增 Jelly + LiquidGlass 浮层动效**：实现 Layer-0 `JellyOverlayTransition`（输出几何帧 + `glassOpticsWeight` / `backdropBlurFraction`）并通过 `CompositionLocal` 或参数插槽注入，统一消费 `LocalJellyTimeScale` 与 `rememberReducedMotion()`，复用 `rememberQuantizedBlurEffectPool()`。
- **交付闭环**：纯 JVM 单测全绿 → 架构边界与 `lintVitalRelease` 通过 → 本地编译 `arm64-v8a` 并 SFTP 投递手机 → 无头模拟器核验 0 崩溃/0 ANR → 同步本文档 → 推送并按需手动触发 GitHub Release。
