# WeiloX — 架构与开发指南

> 本文档面向所有参与 **WeiloX**（原生 Android Navidrome / OpenSubsonic & 本地无损音乐客户端）的开发者与 AI 代理。通读一次即可掌握固定工作节奏、16 模块依赖边界、全量源码结构、核心数据流、动效/光学参数、性能红线与构建发布命令。

---

## 0. 新会话开工速查（硬性工作节奏，必读）

> - 若仓库根目录存在本地未入库的 `DEVELOPER_GUIDE.local.md`（受 `.gitignore` 忽略），本机开发与 AI 协作时请**一并读取并遵守**其中的本机交付、设备调试与子代理协作约定；切勿将本机路径、端口、密钥或私有工作流写回本公开文档。
> - **文档保鲜与防截断纪律（硬性）**：**每次功能/架构/配置更新都必须同步更新本文档**；更新时必须顺手排查并**删去已过时、被替代或重复的旧条目**，用现行架构与结论替换历史过程，控制全文精炼紧凑（目标保持在 **300 行以内**），避免文档无限膨胀导致后续会话读取截断。

1. **当前版本与自动递增**：当前版本 **`1.38`**（`versionCode = 39`，`app/build.gradle.kts`）。每次代码/功能/动效更新交付时，自动递增 `versionName` **`+0.01`**（固定两位小数 `X.YY`）并同步 `versionCode` **`+1`**，且必须同步更新并精简本文档。
2. **标准构建与发布顺序**：
   - ① 本地运行全模块/相关模块 JVM 单测，编译 `arm64-v8a` Debug + Release APK（含 `:app:lintVitalRelease`）；本地存在未入库的 `keystore.properties`（或对应 `SIGNING_KEYSTORE_*` 环境变量）时，`:app:assembleRelease` 自动使用正式发布 Keystore（v2+v3）签名，与 GitHub Release 保持同签；未配置时回退 `debug` 签名，CI 侧由仓库 `SIGNING_KEYSTORE_*` Secrets 重签；
   - ② 同步更新 `DEVELOPER_GUIDE.md`（删除过期旧述，已实现功能直接融入主体架构章节），提交时在 commit 信息中简要说明本次更新内容，并推送至 `origin/main`（https://github.com/KevinChen222/WeiloX）；
   - ③ 手动触发 GitHub Actions `Build APK`（`workflow_dispatch`，`publish_release=true`）构建并发布 GitHub Release：`publish_release=true` 强制执行 `:app:lintVitalRelease`、必须校验正式签名与证书 SHA-256（拒签 Debug 证书）、防覆盖既有 tag 并走草稿→校验→发布流，**每次发布均须附带简要更新说明**（通过 `-f release_notes="..."` 传入或自动复用本次 commit 说明；仅展示带版本号的 Release APK + `SHA256SUMS.txt`，绝不混入 Debug 包；CI 严格仅保留 `workflow_dispatch`，严禁添加 `push`/`pull_request` 自动触发）。
3. **无头模拟器验收纪律**：
   - 多设备并存时**严禁执行裸 `adb`**，所有模拟器操作必须显式带 `-s emulator-5554`（或 `ADB_SERIAL=emulator-5554`）；[scripts/run-emulator-test.sh](scripts/run-emulator-test.sh) 强制严格绑定目标 `emulator-*` 序列号、不跨模拟器回退且不触碰物理机。
   - 启动模拟器**必须带 `-no-window` 后台无头运行**，优先复用脚本中的启动参数与 `pm_ready` / `wm dismiss-keyguard` 逻辑；用守护进程启动避免 shell 退出被回收。
   - 日常验收聚焦：**安装启动 + 新增核心功能生效 + 主页流畅滑动 + 0 崩溃/0 ANR**，不做冗长逐帧录屏（逻辑由 JVM 单测覆盖，高刷手感留真机）。
4. **视觉/动效与净室安全纪律**：
   - WeiloX 拥有独立成熟的自有视觉与动效体系，不设第三方应用标杆。凡视觉、交互或动效细节未明确，**先向用户索要短参考视频逐帧对齐再动手**，严禁臆测。
   - 全部功能净室独立 Kotlin/Compose 编写；严禁将真实服务器密码、API Key、本机路径、本机端口、keystore 凭据或私网/Tailscale IP 写入仓库。

---

## 1. 项目定位、工具链锁定与核心避坑

- **品牌与升级兼容**：正式名 **WeiloX**（开源协议 `GPL-3.0-or-later`，内置 FFmpeg 8.1.2 采用 `LGPL-2.1-or-later` 并随仓提供源码与构建脚本）；全链路网络请求统一上报 `User-Agent: WeiloX/<versionName> (Android)`、`X-Client: WeiloX` 与 OpenSubsonic 参数 `c=WeiloX`。为保证平滑覆盖升级与数据零损，刻意保留既有 `applicationId`（`com.amplayer.navidrome`）、包名、插件前缀 `amplayer.*` 与 Room 库名。
- **核心架构特征**：100% Jetpack Compose + Material 3 + Room v10 SSOT + Paging 3 + FTS4 + Media3 ExoPlayer（`MediaLibraryService` 与 Compose 零耦合，含自研 `libweilox_aaudio.so` AAudio MMAP/Bit-Perfect 输出与 32 段 PEQ DSP 链）+ 实时光学液态玻璃（`:core:liquidglass` 私有封装 `kyant0:backdrop:1.0.6`，API 29–32 静态透明优雅回退）+ Layer-0 果冻物理（`:core:jelly`）+ 60/120fps 逐字歌词 + Debug 工具 R8 零字节残留。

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

## 2. 16 模块全景拓扑与硬性架构边界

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
    DB[":core:database (Room v10 SSOT, Paging 3, FTS4, Local Playlists)"]
    SUB[":core:subsonic (OpenSubsonic REST, Auth, TOFU TLS, 4-Slot Budget)"]
    MC[":core:media-container (Pure JVM ISO BMFF & WAV Artwork Reader, 0 Android Deps)"]
    MDL[":core:model (Pure JVM Domain Models, 0 Android Deps)"]

    BENCH -. "targetProjectPath" .-> APP
    APP --> MINI & CTX & LYRUI & DS & LS & LYR & PB & DB & SUB & MDL
    MINI --> DS
    CTX --> LM & DS
    LM --> LG
    LYRUI --> DS & MDL
    DS --> LG & SUB & MC & MDL
    LG --> JLY
    LS --> DB & LYR & MC & MDL
    LYR --> DB & SUB & MDL
    PB --> DB & SUB & MC & MDL
    DB --> SUB & MDL
    SUB --> MDL
```

### 2.2 模块职责与硬性边界矩阵

| 模块 | 约定插件 | 直接依赖 | 硬性边界约束 |
| :--- | :--- | :--- | :--- |
| `:core:model` | `amplayer.jvm.library` | 无 | **纯 Kotlin JVM，0 Android 依赖**；全部模型在 `compose_stability_config.conf` 标记 Stable |
| `:core:media-container` | `amplayer.jvm.library` | 无 | **纯 Kotlin JVM，0 Android / 0 Compose / 0 `:core:model` 依赖**；承载 ISO BMFF 容器遍历、`WavEmbeddedArtworkReader`、FLAC `CUESHEET`/`PICTURE`/Vorbis 解析与 DSF/DFF 头部读取 |
| `:core:jelly` | `android.library`, `library.compose` | 无 | **Layer-0 纯物理底座**：0 `:core:designsystem-am`/`:core:model`/Hilt/M3/Coil/`backdrop` 依赖；收口 `JellyTimeScale`（`k'=k·f²`）、`JellyPhysics`、`JellyBloomMath`、`JellyZoomTransitionMath` |
| `:core:subsonic` | `android.library`, `hilt` | `api(:core:model)` | OpenSubsonic 协议、动态盐/API Key 鉴权、TOFU TLS、有序多备用线路容灾、按服跨线路统一 **4 并发**预算与同专辑封面复用缓存；0 UI/DB 依赖 |
| `:core:database` | `android.library`, `hilt`, `room` | `api(:core:model)`, `api(:core:subsonic)` | Room v10 SSOT（28 表/17 DAO，禁用破坏性迁移）；按 `serverId` 隔离；含 `local_folder_nodes`、`cache_freshness_ledger`、`song_lyrics_user_offsets`、`remote_track_probe_cache`、专辑版权/发烧字段、设备本地歌单、`PUBLISHING`/`DELETING` 与 `pending_scrobbles` |
| `:core:playback` | `android.library`, `hilt` | `api(:core:model)`, `api(:core:database)`, `impl(:core:subsonic)`, `impl(:core:media-container)` | **严格 0 Compose 依赖**；独立前景 `MediaLibraryService`、AAudio MMAP/低延迟与 Android 14+ Bit-Perfect 输出、蓝牙编码观测、外设独立配置、全套 DSP、DSD/WavPack/APE 解码、双层缓存/离线、Scrobble 与 Android Auto |
| `:core:lyrics` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:subsonic)`, `impl(:core:database)` | **严格 0 Compose / 0 `:core:designsystem-am`**；多格式解析器、Hilt `@IntoSet` 多源回退、Room 缓存 |
| `:core:local-scanner` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:database)`, `impl(:core:lyrics)`, `impl(:core:media-container)` | **严格 0 Compose / 0 `:core:designsystem-am`**；本地多文件夹清单、4 路增量扫描、75fps 整数帧 CUE/FLAC 内嵌 `CUESHEET`、ReplayGain/发烧标签与 `.dsf`/`.dff` 发现；与在线服隔离 |
| `:core:liquidglass` | `android.library`, `library.compose` | `api(:core:jelly)` | **底层液态玻璃光学引擎**：0 业务/设计系统/Hilt/M3/Coil/Haze 依赖；**全仓唯一私有封装 `kyant0:backdrop:1.0.6` 模块**，下游 0 `com.kyant.backdrop.*` 泄漏 |
| `:core:liquidmenu` | `android.library`, `library.compose` | `api(:core:liquidglass)` | 独立浮层菜单引擎（按压泛光、拖拽直开/滑选、水滴形变、统一滑选透镜与橡皮筋面板）；0 设计系统/业务/Hilt/M3 依赖 |
| `:core:designsystem-am` | `android.library`, `library.compose`, `hilt` | `api(:core:model)`, `api(:core:liquidglass)`, `impl(:core:subsonic)`, `impl(:core:media-container)` | 主题/字体/色彩/封面管线、分体底栏（含 4 态搜索变形）、AGSL 流体背景与 `AmMotion`/`AmJellyPhysics` 兼容门面 |
| `:core:miniplayer` | `android.library`, `library.compose` | `api(:core:designsystem-am)` | 独立迷你播放器与单容器果冻形变宿主；0 `backdrop`/Room/Subsonic/Playback/Hilt 依赖 |
| `:core:contextmenu` | `android.library`, `library.compose` | `api(:core:liquidmenu)`, `api(:core:designsystem-am)` | 面向 WeiloX 的菜单薄适配层（`244dp` / `34dp` 面板、顶部三列快捷条、组间细线）；0 业务/Hilt 依赖 |
| `:core:lyrics-ui` | `android.library`, `library.compose` | `api(:core:model)`, `impl(:core:designsystem-am)` | 动态歌词 UI、60/120Hz 物理排版、整词换行逐字绘制、按轨道可用性条件显隐的无框/白底翻译与发音按钮、分享卡片、双 5s 焦点模式与精简 `LyricsControlsSheet`；0 `:core:lyrics`/Playback/Hilt 依赖 |
| `:app` | `android.application`, `application.compose`, `hilt`, `aboutlibraries` | 各 `:core:*` 业务/UI 模块 | 薄壳组装、导航、领域 ViewModel、页面 UI、Glance Widget、Shortcuts、SAF 备份与 Debug 隔离工具 |
| `:benchmark` | `com.android.test`, `baselineprofile` | `targetProjectPath=":app"` | Macrobenchmark 与 Baseline Profile 生成器，不打入正式 APK |

### 2.3 `build-logic` 约定插件（`build-logic/convention/src/main/kotlin/`）

- `amplayer.android.application` / `amplayer.android.library`：统一 SDK 36/35/29 与 JVM 17。
- `amplayer.android.application.compose` / `amplayer.android.library.compose`：统一 Compose BOM、`compose_stability_config.conf` 与 `-PcomposeCompilerReports=true`。
- `amplayer.android.hilt`：KSP + Hilt + 强制对齐 `kotlin-metadata-jvm`。
- `amplayer.jvm.library`：纯 JVM 模块配置（`:core:model`、`:core:media-container`，自动接入根 `verifyJvm`）。

---

## 3. 逐模块精准源码地图

### 3.1 `:core:model` & `:core:media-container`（纯 JVM，0 Android）
- **`:core:model`（`com.amplayer.navidrome.core.model`）**：`ServerConfig.kt`、`MusicModels.kt`（`Song`/`Album` 含版权/厂牌/目录号/发行版/MBID/DR、`LocalFolderNodeSummary`、`LocalDirectoryListing`、`LibraryTechFilter`、`LocalTechFacets`）、`AlbumSortOrder.kt`（含 `LibrarySongSortOrder` 与 `SongSortComparators`）、`AudioQuality.kt`（含 `.dsf`/`.dff`/`.wv`/`.ape`）、`HiFiAudioModels.kt`（输出后端/缓冲档位/外设分类/`DsdOutputMode`〔`PCM`/`DoP`〕/`DsdDeliveryMode`/32 段 PEQ/AutoEQ/Crossfeed/Limiter/TPDF Dither/外设独立配置）、`CachePolicy.kt`、`PlaybackModels.kt`、`LyricsModels.kt`。
- **`:core:media-container`（`com.amplayer.navidrome.core.mediacontainer`）**：`IsoContainerWalker.kt`、`IsoBox.kt`、`WavEmbeddedArtworkReader.kt`、`FlacCuesheetReader.kt`（`STREAMINFO`/`VORBIS_COMMENT`/`CUESHEET`/`PICTURE`）与 `DsdAudioHeaderReader.kt`（`.dsf`/`.dff` 头部与内嵌 ID3 偏移）。

### 3.2 `:core:subsonic`（`com.amplayer.navidrome.core.subsonic`）
- **接口、预算与同专辑封面复用**：`SubsonicApiClient.kt`、`CoverArtUrlProvider.kt`、`ServerRepository.kt`、`SubsonicUrlNormalizer.kt`（保留显式默认端口如 `:443`、拒绝 `?`/`#` 与内嵌凭证，提供统一去重与 HTTPS 权威键）、`SharedOkHttpClient.kt`、`StreamingOkHttpClient.kt`（15/25/30s 超时）、`network/SubsonicRequestBudget.kt`（按服主备全线路共享 **4 并发**预算）、`HttpRetryAfter.kt`、`CoverArtworkAlbum.kt` + `CoverArtworkMemoryStore.kt` + `CoverArtworkCache.kt` + `CoverArtworkDiskStore.kt`（按 `(serverId, albumId)` 与 NFKC 归一化 `(albumTitle, albumArtist)` 复用同专辑编码封面，`.meta` 分离验证时间与 LRU、超期 SWR 条件校验 304/200、本地严格隔离及 70% 远程封面配额）、`di/SubsonicModule.kt`。
- **鉴权/安全/网络**：`auth/SubsonicAuthGenerator.kt`（动态盐 MD5 / API Key + `tokenInfo` 校验）、`CredentialCipher.kt`（AES-GCM）、`storage/DataStoreServerRepository.kt` & `ServerBackupValidation.kt`（共享 `SubsonicUrlNormalizer` 统一校验与规范化，`restoreBackupServers` 持久化规范化 URL，保留 v2 单备用向后兼容与重加密）、`tls/TofuTlsManager.kt`（主/备全链路 SHA-256 指纹钉扎）、`network/ServerEndpointResolver.kt`（主地址→有序 `fallbackUrls` 依次故障转移）、`network/SubsonicHttpExecutor.kt`（`formPost`）、`network/DefaultSubsonicApiClient.kt`（增强歌词收窄回退：仅无 `Retry-After`、非鉴权/授权错误且属 HTTP `400/422/501` 或协议不支持错误码时回退基础歌词，避免掩盖 429/网络异常）、`dto/SubsonicDtos.kt` & `SubsonicMappers.kt`（含专辑 `copyright` 提取）、`dto/SubsonicLyricsDtos.kt` & `SubsonicLyricsMapper.kt`。

### 3.3 `:core:database`（`com.amplayer.navidrome.core.database`）
- `AmPlayerDatabase.kt` & `di/DatabaseModule.kt`（v10，28 表 / 17 DAO，显式迁移）、`migration/DatabaseMigrations.kt`（`MIGRATION_1_2`..`9_10`，含 `local_folder_nodes`、`cache_freshness_ledger`、`song_lyrics_user_offsets` 与 `remote_track_probe_cache`）、`schemas/.../1.json..10.json`。
- `dao/SongDao.kt`（含全库单曲 5 路排序观察/分页）、`dao/AlbumDao.kt`、`dao/LocalFolderBrowseDao.kt`、`LocalFolderNodeBuilder.kt`、`OtherCacheRepository.kt` & `repository/RoomOtherCacheRepository.kt`、`LibraryRepository.kt`（含纯 Room 本地目录直览/递归查询、全库单曲与技术规格筛选）、`paging/AlbumRemoteMediator.kt` & `AlbumReleaseYearRemoteMediator.kt`、`repository/OfflineFirstLibraryRepository.kt`（含 `clearServerData` 全清理）、`search/FtsQuerySanitizer.kt` & `SearchCoordinator.kt`、`OfflineDownloadStore.kt`、`RoomLyricsCacheRepository.kt`、`RoomSyncMutationRepository.kt`。

### 3.4 `:core:playback`（`com.amplayer.navidrome.core.playback`，0 Compose）
- **服务与时钟**：`PlaybackService.kt`（前景 `MediaLibraryService`，主副播放器独立 DSP）、`PlaybackEngine.kt`（会话与队列代次校验防过期恢复覆盖，含 `playSingleSongOnly` 清空队列仅播单曲并自动关闭自动播放）、`PlaybackPositionInterpolator.kt`（单调锁相插值时钟，250ms 轮询实现零回跳 60/120Hz 歌词消费）、`DefaultPlaybackController.kt`、`PlaybackUiState.kt`（含按 period 透传的 `audioTelemetry`）、`PlaybackSettings.kt` & `DataStorePlaybackSettingsRepository.kt`。
- **流媒体/离线/无损解码**：`stream/SubsonicMediaSourceFactory.kt`（`.cue` 切片 + 纯 Kotlin `DsdExtractor` 查表 Blackman-sinc FIR 低通与 fail-closed `DopEncapsulator`/`DopSafetyGate`〔DSF/DFF 24/32-bit DoP v1.1，仅在 Direct + 1.0x/满音量 + USB DAC Android 14+ `BIT_PERFECT_ACTIVE` 放行，否则回退 `DSD_TO_PCM`〕+ `WavPackExtractor` / `ApeExtractor` + 增编 `wavpack`/`ape` 的 LGPL-2.1 FFmpeg 8.1.2）、`buffer/AmLoadControlFactory.kt`（`STANDARD` 12 MB / `HIRES_RESILIENT` 32 MB）、`network/NetworkStreamPolicy.kt`、`NasResilientLoadErrorPolicy.kt`、`download/`、`UnifiedAudioDataSourceFactory`。
- **AAudio / DSP / 队列 / 同步**：`cpp/aaudio/weilox_aaudio_jni.cpp` + `scripts/build-aaudio-android.sh`（16KB 对齐 `libweilox_aaudio.so`，支持 SPSC 环形缓冲、`MMAP EXCLUSIVE`/`SHARED`、XRun 观测与 `requestStart` 失败即时断连诊断）、`output/`（`AaudioAudioOutputProvider`：USB DAC 与 Android 14+ Mixer 协商生效时优先走 `AudioTrack`，USB 禁用 AAudio MMAP Exclusive/LowLatency，AAudio `requestStart` 失败按设备熔断回退 `AudioTrack`；`PlaybackOutputRoutes` 含热插拔重置、`AudioTrack` 并发释放保护与 API 33+ `SPEAKER` 优先选路；`Android14MixerAttributeNegotiator`、`BluetoothCodecObserver`、`PerDeviceProfileCoordinator`；另见 [docs/stage5-usb-dac/README.md](docs/stage5-usb-dac/README.md)）、`dsp/`（`DspProcessorChain` 含 ReplayGain + 32 段 PEQ + Crossfeed/Balance/Mono + Limiter + TPDF Dither、`Direct` 100% 旁路）、`queue/DualTierQueueManager.kt`、`crossfade/CrossfadeEngine.kt`、`sync/`、`auto/*`、`media/probe/*`。

### 3.5 `:core:lyrics`（`com.amplayer.navidrome.core.lyrics`，0 Compose）
- `parser/`（`LrcParser`、逐字 `EnhancedLrcParser` / `YrcParser` / `QrcParser` / `TtmlParser`、`LyricsParserRegistry`、`LyricsInterludeInjector`）。
- `provider/`（`LyricsHttp` 外源请求守卫、`LyricsProvider` `@IntoSet`：`OpenSubsonicLyricsProvider` 收窄回退与 cue 行解析 → `EmbeddedTagLyricsProvider` & `EmbeddedAudioLyricsExtractor` 有界 WAV `id3 ` 歌词读取 → 可选 `AmllTtmlDbLyricsProvider` → 可选 `LrcLibLyricsProvider`）。
- `data/LyricsRepository.kt` & `repository/DefaultLyricsRepository.kt`（支持 `CACHE_ONLY`/`LOCAL_ONLY`/`ONLINE` 按需查找、持久 TTL 14/30/60d SWR 刷新、6/12/24h 负缓存与变体失效；用户手调偏移独立落库不受清缓存影响）、`prefs/DataStoreLyricsPreferencesRepository.kt`、`di/LyricsModule.kt`。

### 3.6 `:core:local-scanner`（`com.amplayer.navidrome.core.localscanner`，0 Compose）
- 多文件夹清单管理（稳定 `rootId`、`LocalRootScanner` 按根完整扫描并构建 `local_folder_nodes` 目录树，`RoomLocalRootCatalog` 事务发布；失联或枚举不完整时保留快照）、4 路并行增量解析、`LocalIsoAudioTrackReader`、`LogicalFileSlice` & `BoundedSeekableByteChannel`、`LocalHiFiTagReader` & `LocalContainerCopyrightReader` & `WavRiffTagReader`（提取 ReplayGain、厂牌/目录号/发行版/原发行日/MBID/DR 与专辑版权）、散落单曲归类与封面回退、Poweramp 风格扫描规则、`.m3u` UTF-8、75fps 整数帧 `LocalCueParser`（含 `INDEX 00/01`、`PREGAP`/`POSTGAP` 与 FLAC 内嵌 `CUESHEET` 自动拆轨）及 `.dsf`/`.dff` 发现解析。

### 3.7 `:core:jelly`（`com.amplayer.navidrome.core.jelly`，Layer-0）
- `JellyTimeScale.kt`（唯一 `k' = k · f²` 慢放与 `LocalJellyTimeScale`）、`JellyPhysics.kt`（曲线、橡皮筋阻尼、越界分解、120Hz 谐振仿真）、`JellyBloomTransition.kt`（领域无关 `JellyOverlayTransition` 契约 + `JellyBloomMath` C0 连续散开/收拢）、`JellyZoomTransitionMath.kt`（专辑共享封面缩放展开/回缩与 2D 封面甩动回弹纯数学核）。

### 3.8 `:core:liquidglass`（`com.amplayer.navidrome.core.liquidglass`）
- `tuning/`：`LiquidGlassTuning.kt`（`masterBrightnessScale = 0.45f` / `lensSheenBrightnessScale = 0.50f`、`gateDockRestingLens = true`；全仓统一 `UNIFIED_BLUR_RADIUS = 4.dp`，覆盖 `surfaceDefault`/`buttonDefault`/`circleButtonDefault`/`onArtworkButton`/`dockCapsule`/`miniPlayerCapsule`/`contextMenuPanel` 与无折射 `pinnedTopBar(4,0,0)`）、`BottomBarBlurDefaults.kt`（已移除底栏滑块，固定 `4.dp` 基准并提供 `1.2dp → 0dp` 连续无跳变小透镜曲线）。
- `tokens/`：`LiquidGlassEnvironment.kt`、`LiquidGlassTier.kt`（统一路由 API 33+ `LIQUID_GLASS_BACKDROP` 与 API 29–32 `FEATHER_STATIC`）、`DynamicGlassTint.kt`（弹出菜单实时分层：深 `0.42–0.48` / 浅 `0.54–0.60`）。
- `optics/`：`LiquidGlassSafety.kt`（尺寸/SDF 钳位、`LIQUID_GLASS_MIN_BLUR_PX = 0.05f` 连续模糊下限 + per-backdrop identity token 嵌套防递归守卫）、`LiquidBackdropHost.kt`（不透明 `LiquidBackdrop` 与 `liquidGlassSource`）、`BackdropLuminanceSampler.kt`（事件驱动 0 滚动采样，滚动停 140ms / 离散切换 220ms 采样 + 32 桶直方图 + `[0.50, 0.64]` 迟滞 + `760ms` 统一过渡）、`LiquidGlassLensPrimitive.kt`（全仓唯一 `drawBackdrop` 封装）、`LiquidSlidingLens.kt`、`QuantizedBlurEffectPool.kt`（共享单 Pass 量化模糊池）。
- `physics/` & `components/`：`LiquidTouchMath.kt`、`LiquidButtonState.kt`、`LiquidButtonGesture.kt`、`LiquidInteractiveHighlight.kt`、`LiquidGlassSurface.kt`、`LiquidGlassButton.kt`（`LiquidGlassButton` / `LiquidGlassCircleButton` / `liquidInteractiveGlass`，API 29–32 静态回退 `CLEAR` 圆钮与胶囊统一上限浅 `0.36` / 深 `0.42`）。

### 3.9 `:core:liquidmenu` & `:core:contextmenu`
- `:core:liquidmenu`：独立可复用液态玻璃菜单引擎（按压泛光与拖拽直开/滑选触发器 `liquidMenuTrigger` 共享 `performQuickTapActivation` 兼顾触控与 TalkBack `OnClick`、目标与会话一致性守卫、`EjectSpring`/`AbsorbSpring` 物理水滴形变、`LiquidMenuSlidingLensOverlay` 统一滑选折射透镜、居中轴 Q 弹橡皮筋面板、零全屏背景模糊/暗幕；面板统一 `4.dp` 模糊，深色实时 `0.44/0.48`、浅色实时 `0.58/0.54`、API 29–32 回退 `0.86/0.84–0.86`）。
- `:core:contextmenu`：WeiloX 薄适配层（`AmContextMenuHost`、`dispatchAmContextMenuAction` 统一防重/会话校验动作派发、`amContextMenuTrigger` 含 `OnClick`/`OnLongClick` 语义、`244dp`/`34dp` 局部磨砂折射面板、顶栏三列快捷条、组间缩进细线）。

### 3.10 `:core:designsystem-am`（`com.amplayer.navidrome.core.designsystem`）
- **主题/色彩/物理 (`theme/`, `motion/`)**：`AppleMusicTheme.kt`（桥接 `LocalAmCustomFontFamily`、`LocalJellyTimeScale`、`LocalLiquidGlassEnvironment`）、`AmThemeMode.kt`、`AmColors.kt`（含 `brandText` `#CC1429`/`#FB5C74` 及浅色 `labelSecondary@0.74`/`destructive #D70015` WCAG AA 对比度校准）、`AmTypography.kt`、`AmShapesAndSpacing.kt`（G2 超椭圆；`tabBarHeight = 54.dp`、`miniPlayerHeight = 44.dp`、`bottomChromeGap = 7.dp`）、`ArtworkPaletteExtractor.kt`（双套独立取色：专辑页与明暗解耦的纯色外缘聚类 `AlbumBackdropPalette` + 播放页多色流体 `ArtworkPalette`）、`motion/AmMotion.kt`、`AmJellyPhysics.kt`、`AmSheetReboundPhysics.kt`。
- **底栏与核心组件 (`components/`)**：
  - `AmMiniPlayerChromeMotion.kt`：双通道重叠弹簧规划器（`AmMiniPlayerChromeState`）。
  - `AmBottomChrome.kt` + `AmBottomTabCapsule.kt` + `AmBottomChromeMath.kt`：三文件高内聚分体底栏——4 处外壳统一读 `optics.dockCapsule(4/12/24)`，展开态 `54dp` 主胶囊 + `54dp` 搜索圆钮 + `7dp` 间距，滚缩态 `44dp` 等高三件套；**4 态搜索无缝变形联动**（`AmDockSearchConfig`、`AmLiquidGlassSearchCapsule`、`AmCircularGlassCloseButton`、`computeSplitDockSearchRowGeometry` 恒定 `7dp` 间距、`computeDockSearchImeLiftPx` C1 连续布局相 IME 跟随、左侧胶囊支持 `collapsedTabOverride` 回跳上一主标签、键盘弹出时 MiniPlayer 淡出并布局相反向偏移防误触；非搜索态新增通道恒为 `0`，对原有动画 0 干扰/0 掉帧）；`adaptiveBackdrop` 同步驱动胶囊底色、静息遮罩、5 阶底部渐变阴影，并经 `LocalDockBackdropDarkness` + `onBackdropDarknessChanged` 零重组同步给 MiniPlayer 与过渡宿主。
  - `AmMarqueeText.kt`、`AmPlaybackMotion.kt`（可逆 Play/Pause 形变、3 三角 Hermite 切歌丝带、收藏弹跳）、`AmTrackRowPress.kt`、`AmElasticSlider.kt`、`AmNowPlayingArtwork.kt`（按封面原始宽高比居中贴合圆角与阴影，冷加载/隐藏态瞬时对齐比例并保留切歌 420ms 柔和过渡）、`AppleMusicCollapsingTopBar.kt`（真 `4.dp` 无折射实时玻璃吸顶栏 `AmPinnedGlassTopBar` + `LocalAmBrowseBackdropAllowed` 门控）、`AmHaptics.kt`、`AmFoundationComponents.kt`（`AmTintedPillButton` 走 `brandText`、`AmSegmentedControl` 含 `selectableGroup`/`selectable`/键盘焦点描边与 `44dp` 触控高）、`AmIcons.kt`、`AmImmersiveColorBackdrop.kt`、`AmNowPlayingEqualizerBars.kt`。
- **封面与流体背景 (`cover/`, `fluid/`)**：`SubsonicCoverRequest.kt`（提供 `from(song/album, tier)` 透传 `CoverArtworkAlbum`）、`SubsonicCoverFetcher.kt`（去盐缓存键 `cover:<serverId>:<coverArtId>:<sizePx>`、16 MiB 响应体上限，经 `CoverArtworkCache` 同专辑复用与动态本地预览限容）、`WavEmbeddedArtworkExtractor.kt`、`AmImageLoaderFactory.kt`（远程封面与本地预览独立计量/清理与运行时动态配额 `64..2048 MB`，默认 `256 MB`）、`AmCoverArtwork.kt`、`fluid/FluidArtworkBackground.kt`（60fps 7 门控 AGSL 流体背景、16 槽预热 LRU 与 `bitmapIdentity`）。

### 3.11 `:core:miniplayer` & `:core:lyrics-ui`
- `:core:miniplayer`：`MiniPlayerModels.kt`（`LocalMiniPlayerContentRevealProvider`、`LocalMiniPlayerHeroArtworkVisibleProvider`、`MiniPlayerGestureArbitration` 与 CJK/EN 光学垂直排版常量）、`MiniPlayerMorphEngine.kt`（非对称四边果冻 + 速度自适应着陆回弹 + 等比封面变换 `computeMorphArtworkTransform` 与等比容器钳制 + 收缩/拖拽原子可见性交接 + `resolveRestingGlassTokens` 复用底栏 `backdropDarkness` 实时填充与静态回退）、`MiniPlayerSheetState.kt`（零壳层重组状态机 + 原子交接防叠暗 + `marqueeResetEpoch`）、`MiniPlayerBar.kt`（读 `optics.miniPlayerCapsule(4/12/24)` 与 `LocalDockBackdropDarkness`，统一 `viewConfiguration.touchSlop` 与 `change.isConsumed` 手势仲裁、`44dp` 按钮全高热区 + `5dp` 间隙防误展开吞点、单一无障碍播报）、`UnifiedMiniPlayerHost.kt`（`4.dp` 固定尺寸半分辨率过渡 + `backdropDarknessProvider` 绘制相惰性同步 + 硬件解析圆角裁切 + 自然宽高比等比飞行封面 + 独立 1:1 描边叶节点）。
- `:core:lyrics-ui`：`NowPlayingLyricsSlot.kt`、`LyricsControlsAutoHide.kt`（双 5s 焦点状态机 + 底部控件淡隐联动）、`LyricsFloatingActionControls.kt`（进度条上方「A/文」翻译与「ā+声波」发音按钮按轨道实际翻译/注音数据条件显隐：缺失自动隐藏、未激活无底框纯图标、激活白底圆徽，仅 `graphicsLayer` 消费 alpha）、`LyricsControlsSheet.kt`（`4.dp` 玻璃卡 `#1A1A20` 实时 `0.48` / 回退 `0.86` + `onArtworkButton` 4dp 按钮）、`AppleMusicLyricsView.kt`（可见性门控歌词自动滚动，不可见与手动拖动期间不抢滚）、`LyricsSpringPlacement.kt`（`LookaheadScope` + `+50ms`/行波浪级联）、`LyricsDepthBlurPool.kt`（96 槽量化模糊）、`LyricsLineRow.kt`、`KaraokeWordWrapping.kt` + `KaraokeSyllableLayout.kt` + `KaraokeWordText.kt`（整词原子换行与零 `saveLayer` 扫字）、`InterludeDotsRow.kt`、`share/*`（无权限导出 PNG 歌词卡片）。

### 3.12 `:app`（`com.amplayer.navidrome`）
- **入口与壳层**：`AmPlayerApp.kt`（Coil 初始化 + 双图标别名自检，默认 `8MAN-W` 81% 主题比例图标包）、`MainActivity.kt`（高刷锁 + Edge-to-Edge + 根语义 `testTagsAsResourceId = true` 配合 `<profileable android:shell="true" />` + Shortcuts + `onStop` 裁剪图片内存缓存）、`ui/AppleMusicAppShell.kt`（提供 `LocalCustomAvatarPath` / `LocalCustomArtworkState` / `LocalCustomArtworkController` / `LocalLiquidBackdrop` / `LocalAmBottomChromePadding` / `LocalAmBrowseBackdropAllowed`、`dockBackdropDarkness` 零重组桥接与残缺缓存提示宿主）、`ui/AppShellBrowseHost.kt`（Layer 0 浏览宿主 + `SignedInBrowseBackHandler`）、`ui/AppShellOverlayHosts.kt`（`AppShellBottomDockHost`、模态宿主与包裹模态层的 `ServerRemovalOverlayHost` 单步液态确认宿主、全屏播放页宿主与 `navigateToArtistPreservingZoom`）、`ui/AmbientArtworkLoader.kt`（透传 `bitmapIdentity` 驱动流体背景刷新）。
- **导航与状态 (`ui/navigation/`)**：`AppShellNavigationState.kt`（`selectedTab`、`lastPrimaryTab`、`isSearchActive`、`BrowseDetailScrollStates` LRU 保活）、`BrowseBackStack.kt`（去环防嵌套）、`IosParallaxNavTransition.kt`（双层 `Animatable` 视差导航）、`DockScrollMinimization.kt`（高阈值快滑展开）、`AlbumZoomTransitionState.kt` & `AlbumZoomTransitionHost.kt`（共享封面缩放展开、专辑→艺人零白闪视差无缝交接、可打断无闪烁关闭：3-sibling `CLOSING` + `-0.5f` 独立 hit-stop 防中断底层滑动 + 实时动态锚点跟踪 + 滑出屏溶解 + 同专辑 C0 反转）。
- **领域 ViewModel 与数据**：`ServerSessionViewModel.kt` & `ServerSessionCoordinator.kt`、`LibraryBrowseViewModel.kt` + `LibraryPlayIntentCoordinator.kt`（播放意图代次防竞态）+ `DetailRouteStarOverlay.kt` & `AlbumCacheCompleteness.kt`（资料库首页固定锁定 `pagedRecentlyAddedAlbums`，与持久化排序的专辑子页/单曲页/艺人页/本地目录完全隔离，`RouteDetailStateCache` + Room Paging 3 + `MiniPlayerSnapshot` 透传 `coverAlbum`）、`UiSettingsViewModel.kt`（主题/字体/头像/自定义歌单与艺人封面/缓存/排序与分类顺序/播放设置）、`downloads/DownloadsViewModel.kt`、`lyrics/LyricsViewModel.kt`、`playlists/PlaylistEditor*.kt`、`settings/BackupViewModel.kt`、`data/AppUiPreferences.kt`（持久化专辑/艺人/本地目录/单曲 4 项排序及 `library_category_order`，静默忽略遗留键）、`data/CustomFontManager.kt`、`data/CustomAvatarManager.kt`、`data/CustomArtworkManager.kt`（按 `(serverId, id)` 严格隔离）。
- **核心页面**：
  - `ListenNowScreen.kt`、`LibraryScreen.kt`（编辑模式支持分类行尾手柄拖拽重排并持久化，新增「单曲」入口）& `LibraryAlbumBrowseSection.kt`（`LocalTechFilterBar`）、`LibrarySongsScreen.kt`（全部单曲浏览 + 持久化液态排序菜单 + 播放全部/随机播放）、`ui/local/LocalFolderBrowserScreen.kt`（纯 Room 多层级目录直览与递归播放）、`SearchScreen.kt`。
  - `DetailCornerGlassControls.kt`、`AlbumDetailScreen.kt`（发烧元信息/DR 徽标、`NativeArtworkViewerOverlay` 高清封面查看，及 `TrackSwipeActionRow.kt` 单曲双向滑动快捷插播/随后播放与左边缘返回保护）、`ArtistDetailScreen.kt`、`PlaylistDetailScreen.kt`、`ServerManagementSheet.kt`、`SettingsCenterSheet.kt` & `ui/settings/`（独立 `AmContextMenuHost` + `SettingsLiquidMenuRow.kt` 统一尾部对齐可拖拽液态菜单覆盖输出/缓冲/DSD `PCM`&`DoP`/响度/音质/主题/双缓存上限/刷新策略/备份恢复，「音频直通」与「DSP与EQ」精简呈现）、`ui/downloads/`、`ui/local/`、`AppleMusicContextMenus.kt`（单曲菜单含「播放当前单曲」清空队列并关自动播放）、`ui/common/AmTrackMoreButton.kt`。
- **播放页 (`ui/player/`)**：`PlayerSheetScaffold.kt`、`NowPlayingFullScreen.kt`（支持 `NativeArtworkViewerOverlay`）、`NowPlayingDetailPanelHost.kt` & `NowPlayingGoToSheet.kt`、`NowPlayingControlsView.kt` & `AudioQualityDialog.kt`（5 段 Signal Path 展示 AAudio/AudioTrack 后端、缓冲帧/XRun、Android 14+ 混音协商、`PCM`/`DoP` 交付态、蓝牙编码与 DSP 链）、`NowPlayingCompactHeader.kt`、`NowPlayingQueueView.kt` + `NowPlayingQueueSwipe.kt`（无阴影横杠平滑拖拽重排 + 右向左滑过阈值垃圾桶变红松手自动删除）、`PlayerMediaInfo*.kt` & `PlayerSourceProbeViewModel.kt`、`PlayerExtrasSheet.kt` & `HifiDspSheet.kt`（「DSP与EQ」32 段 PEQ、AutoEQ、声学保护与外设独立配置）。
- **生态与隔离**：`widget/AmGlanceWidget.kt`、`shortcuts/AmAppShortcuts.kt`、`backup/BackupManager.kt` & `BackupTransfer.kt`（`ValidatedBackupRestorePlan` 恢复前全量预校验、稳定枚举编解码、`BackupRestoreException` 分阶段恢复错误上报，v3 备份保存多线路与 Direct 设置，支持旧格式导入和显式 v2 降级导出）、`app/src/debug/.../debug/`（`DebugPerfHudOverlay`、`MotionLab*` 含第 7 场景 `ComponentConsistencyLabScene`）与 `app/src/release/.../debug/` 空桩、`app/src/main/baseline-prof.txt`。

### 3.13 `:benchmark`
- `BenchmarkMockSubsonicServer.kt`（回环本地 WAV/歌词/队列夹具）、`BenchmarkJourneys.kt`（`benchmarkRelease` 严格 4 终态播放页测量旅程：展开→歌词→队列→收起，以及 Profile 非严格路径）、`BenchmarkJourneyContractTest.kt`（空数据必报缺失步骤契约测试）、`BaselineProfileGenerator.kt`、`StartupAndMotionBenchmark.kt`。

---

## 4. 五条核心端到端数据流

1. **认证、TOFU、多备用容灾与统一 4 并发预算**：`OnboardingServerScreen` / `AddServerScreen` → `SubsonicUrlNormalizer` 保留子路径 → `TofuTlsManager` 主备全链路指纹钉扎 → `getOpenSubsonicExtensions` 探活 → 动态盐/API Key + AES-GCM 持久化 → `ServerEndpointResolver` 按序主备容灾；全链路 REST/封面/流/下载/歌词经 `SubsonicRequestBudget` 跨主备线路共享按服 **4 并发**与 `HttpRetryAfter` 退避。
2. **Room v10 SSOT + 歌曲缓存/其他缓存 + 分层惰性 TTL**：UI 仅观察 Room `Flow`/`PagingData`；歌曲缓存与「其他缓存（远程封面 SWR 304/200 条件校验 + 目录/主页/详情/远程歌词/音轨探测分层惰性 TTL + 较快/标准/省流三档刷新预设）」分离治理，严格“超期且再点开才拉取”，清理或限容时 100% 保护永久离线下载、设备歌单、本地曲库与歌词手调偏移；搜索先查 FTS4 再合并 `search3`；封面按 `(serverId, albumId)` 及归一化标签复用，四档解码（`240/400/640/64`）。
3. **Media3 三级音频路由、离线 206 校验与按需探测**：
```mermaid
flowchart LR
    REQ["PlaybackStreamUri"] --> ROUTE["UnifiedAudioDataSourceFactory"]
    ROUTE -->|"1. 永久下载(206校验/可取消)"| FILE["filesDir/offline_downloads"]
    ROUTE -->|"2. 离线模式"| CACHE_OFF["SimpleCache 只读 (0 网络)"]
    ROUTE -->|"3. 在线缓存"| CACHE_ON["cacheDir/audio_stream_cache"]
    CACHE_ON -->|"Miss"| NET["@StreamingOkHttpClient (4并发预算 + 1/2/4/8s退避)"]
    ROUTE -->|"4. timeOffset / 配额=0"| NET
    FILE & CACHE_OFF & CACHE_ON & NET --> EXO["ExoPlayer / Media3"]
    LOCAL["本地 SAF / CUE"] --> EXO
    EXO --> DSP["Direct 或播放效果"] --> OUT["AudioTrack → 系统设备"]
    EXO --> SCROB["ScrobbleTracker (Persist-First)"] --> DBQ["Room pending_scrobbles / stars"] --> WORKER["OfflineSyncWorker (SyncRequestBudget)"]
```
4. **歌词按需订阅、负缓存与 120Hz 渲染**：`NowPlayingFullScreen` 将全屏展开+歌词模式+宿主前台状态同步给 `LyricsViewModel.setLyricsPanelVisible`；常态仅走 `CACHE_ONLY`，仅歌词页可见或状态栏歌词开启时按需触发 `@IntoSet` 多源回退并落库（含缺失负缓存）；UI 由稳定 `PositionProvider` 驱动，`LookaheadScope` 波浪弹簧 + 96 槽景深模糊 + 底部左右对称翻译/发音浮层按钮与双 5s 自动隐藏联动；M4A 原文件探测延迟至打开音频质量弹窗按需触发并 LRU 缓存。
5. **分体底栏 4 态搜索 + 果冻单容器转场 + 统一 Liquid Glass**：
   - **搜索 4 态**：常规态 `[主页|资料库][🔍]` ↔ 搜索浏览态 `[回原Tab圆钮][搜索框]`（MiniPlayer 原位不动、恒定 `7dp` 间距、不强弹键盘）↔ 输入态 `[搜索框][✕]`（隐藏左圆钮与 MiniPlayer，layout phase `offset` 零重组跟随键盘）↔ 收键盘活跃态 `[回原Tab圆钮][搜索框][✕]`（恢复 MiniPlayer）；点 `✕` 回浏览态，点左圆钮回上一主标签。
   - **MiniPlayer ↔ 播放页**：单一 `MiniPlayerSheetState` + `MiniPlayerMorphEngine` 驱动非对称果冻形变与硬件圆角裁切下的自然比例严格等比飞行封面（`scaleX == scaleY`，全程零拉伸、收缩/拖拽原子交接零重影）；`finalizeCollapseHandoff` 同帧原子切换零双层叠暗。
   - **Liquid Glass 分层隔离**：Layer 0、5 处门控真 `4.dp` 吸顶栏、详情页与全屏播放页各自维护独立 `LiquidBackdrop`，配合尺寸钳位与 per-backdrop identity token 嵌套防递归守卫保证形变与吸顶滚动全程通透零闪烁。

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

- **Motion Lab**：安装 Debug APK 后点击顶部性能 HUD 的 **`LAB`** 进入 7 个隔离场景（1–6 动效实时调参 + 第 7 场景「组件一致性对照页」，内置纯 `Canvas` 校准底图、4 组正式组件并排对照及浅/深、实时/静态回退、`1.0x/1.5x` 字体、仅无遮挡底图 4 组开关，并自动折叠 K/ζ 条）；Release 源集提供空桩，R8 Full Mode 0 字节残留。
- **Android 15/16 & ColorOS 适配**：`HighRefreshRate.kt` 前台锁最高刷新率、`onStop()` 释放刷新率并清空图片内存缓存；`PromotedOngoingCompat` 适配 Android 16 与 ColorOS 媒体胶囊；`StatusBarLyricsBridge` 默认关闭（0 IPC）；`ColorOsKeepAliveHelper` 跳转电池白名单。

### 5.2 120Hz 零掉帧与低发热红线（不可违背）

1. **零高频顶层重组**：播放毫秒进度、弹簧值、IME 高度等高频变化一律经稳定 lambda（`() -> Float` / `() -> Int`）延迟到 `graphicsLayer` / `offset { }` / `drawBehind` 阶段读取。
2. **禁止帧内重设 `drawBackdrop` 布局尺寸、分配 G2 Path 与缩放全屏 `liquidGlassSource`**：迷你播放器形变容器与液态菜单面板锁定静止尺寸，形变纯靠 GPU `layerBlock` 驱动（避免 Skia Vulkan `VkImage` 逐帧重分配）；活跃形变与大图封面裁切采用硬件 `RoundedCornerShape` + `drawRoundRect`（静止后按需切回 G2 超椭圆），菜单外阴影走单 Pass 解析式 AGSL 着色器，形变模糊启用 API 33+ `0.5x` 奈奎斯特半分辨率模糊；Layer 0 `liquidGlassSource` 保持 `scale = 1.0f` 静止。
3. **重型底栏跨 IME 常驻挂载与遮挡停采**：`AmSplitGlassBottomDock` 在键盘弹起期间保持挂载，仅靠布局偏移与透明度切换；全屏播放页遮挡后经 `canSampleBackdrop` 暂停底栏与迷你播放器背景采样。
4. **单 Pass GPU 模糊与时钟门控**：统一复用 `rememberQuantizedBlurEffectPool()`，退场归零 `renderEffect = null`；AGSL 流体背景与歌词绘制时钟在不可见/暂停/被遮挡时立刻停转。
5. **不降级玻璃白闪**：形变与转场期间保持连续液态玻璃，依靠安全钳位与递归守卫防崩溃。
6. **APK 体积与并发预算**：Release `arm64-v8a` 预算 `< 30 MB`（含 FFmpeg `.so` 与 Baseline Profile，独立可选解码器另计）；单服跨通道网络并发严格 **`<= 4`**（`SubsonicRequestBudget`）。

---

## 6. 常用构建、测试、无头模拟器与发布一键命令

```bash
# 1. 全模块 JVM 单元测试（聚合全部 15 个测试模块）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyJvm --no-daemon

# 2. 本地编译 Debug + Release + lintVitalRelease（根目录存在未入库 keystore.properties 时自动正式签名）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :app:assembleDebug :app:assembleRelease :app:lintVitalRelease --no-daemon

# 3. 无头模拟器后台启动（必须带 -no-window；或直接复用 scripts/run-emulator-test.sh）
"$ANDROID_HOME/emulator/emulator" -avd amplayer_api35 -port 5554 \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot

# 4. 模拟器精简验收（严禁裸 adb，必带 -s emulator-5554）
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-x86_64-release.apk
adb -s emulator-5554 shell am start -W -n com.amplayer.navidrome/.Launcher8ManW
# 验证核心功能、主页滑动与 0 崩溃/0 ANR：
adb -s emulator-5554 logcat -d | grep -cE 'FATAL EXCEPTION|Fatal signal|ANR in com\.amplayer\.navidrome'

# 5. 推送后手动触发 GitHub Actions 构建并发布 Release（严禁靠 push 自动触发；附简要更新说明，省略则复用 commit 说明）
gh workflow run "Build APK" --ref main -f build_variant=release -f run_unit_tests=true -f publish_release=true -f release_notes="<简要更新说明>"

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
| 纯 JVM 媒体容器/二进制遍历 | `:core:media-container` | 0 Android / 0 Compose / 0 `:core:model` 依赖，仅提供容器级原语 |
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
- **交付闭环**：纯 JVM 单测全绿 → 架构边界与 `lintVitalRelease` 通过 → 本地编译 `arm64-v8a` APK → 无头模拟器核验 0 崩溃/0 ANR → 同步本文档 → 推送并按需手动触发 GitHub Release。
