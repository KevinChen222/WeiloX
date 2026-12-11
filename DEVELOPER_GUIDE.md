# WeiloX — 架构与开发指南

> 本文档面向所有参与 **WeiloX**（原生 Android Navidrome / OpenSubsonic & 本地无损音乐客户端）的开发者与 AI 代理。通读一次即可掌握固定工作节奏、18 模块依赖边界、全量源码结构、核心数据流、动效/光学参数、性能红线与构建发布命令。

---

## 0. 新会话开工速查（硬性工作节奏，必读）

> - 若仓库根目录存在本地未入库的 `DEVELOPER_GUIDE.local.md`（受 `.gitignore` 忽略），本机开发与 AI 协作时请**一并读取并遵守**其中的本机交付、设备调试与子代理协作约定；切勿将本机路径、端口、密钥或私有工作流写回本公开文档。
> - **文档保鲜与防截断纪律（硬性）**：**每次功能/架构/配置更新都必须同步更新本文档**；更新时必须顺手排查并**删去已过时、被替代或重复的旧条目**，用现行架构与结论替换历史过程，以单次读取零截断、要求表达清晰完整为准（建议控制在 **500 行以内**），避免文档无限膨胀。

1. **当前版本与自动递增**：当前版本 **`2.0.28`**（`versionCode = 93`，`app/build.gradle.kts`）。后续日常代码/功能/动效更新交付时，自动递增 `versionName` 末位并同步 `versionCode` **`+1`**，且必须同步更新并精简本文档。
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
- **核心架构特征**：100% Jetpack Compose + iOS 26 / Mochi Compose（`third-party/mochi-compose` Apache-2.0/MIT 净室 Composite Build，全局 Cresto 越界回弹、平滑渐隐遮罩与四态主题揭开动效，全仓 0 M3 控件残留）+ Room v13 SSOT + Paging 3 + FTS4 + Media3 ExoPlayer（`MediaLibraryService` 与 Compose 零耦合，含自研 `libweilox_aaudio.so` AAudio MMAP/Bit-Perfect 输出与 32 段 PEQ DSP 链）+ 实时光学液态玻璃（`:core:liquidglass` 私有封装 `kyant0:backdrop:1.0.6`，API 29–32 静态透明优雅回退）+ Layer-0 果冻物理（`:core:jelly`）+ 60/120fps 逐字歌词 + Debug 工具 R8 零字节残留。

### 1.1 锁定工具链（`gradle/libs.versions.toml`）

| 组件 | 锁定版本 | 说明 / 避坑 |
| :--- | :--- | :--- |
| **JDK / Gradle** | **JDK 17** (`/usr/lib/jvm/java-17-openjdk-amd64`) | NTFS/挂载目录统一用 `JAVA_HOME=... bash ./gradlew ... --no-daemon` |
| **Android SDK / AGP** | `compileSdk 36` / `targetSdk 35` / `minSdk 29` / AGP `8.13.2` | 启用 R8 Full Mode、`nonTransitiveRClass`；`configuration-cache=false` |
| **Kotlin / KSP / Compose** | Kotlin `2.3.21` / KSP `2.3.14` / Compose BOM `2026.05.01` (`1.11.2`) | K2 + Strong Skipping；挂载 `compose_stability_config.conf` |
| **Hilt** | `2.58` (`androidx.hilt` `1.3.0`) | `AndroidHiltConventionPlugin` 强制对齐 `kotlin-metadata-jvm:2.3.21` |
| **Media3 / Room / Paging** | Media3 `1.11.1` / Room `2.8.5` (`exportSchema=true`) / Paging `3.4.2` | 禁用 `fallbackToDestructiveMigration()` |
| **OkHttp / Coil 3** | OkHttp `5.3.2` / Coil `3.5.0` | 共享连接池 + 去盐封面缓存 |
| **视觉 / 歌词 / 基准** | Capsule `2.1.3` / Backdrop `1.0.6` / Mochi `0.3.0`（`third-party/mochi-compose` Apache-2.0/MIT Composite Build，`kotlinx-collections-immutable:0.5.2`）/ Lyrics `0.5.1 & 1.0.19` / Glance `1.2.0` / Benchmark `1.5.0` | **切勿单独升级** `coil3>=3.6`、`backdrop>=2.x`、`lyrics-ui>=2.x`、`hilt>=2.59`（均需 AGP 9 + SDK 37）；`mochi-compose` 以净室 Apache-2.0 `kyant0:backdrop` 实现替换专有着色器 |

---

## 2. 18 模块全景拓扑与硬性架构边界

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
    DB[":core:database (Room v13 SSOT, Paging 3, FTS4, Recommendations, Local Playlists)"]
    SUB[":core:subsonic (OpenSubsonic REST, Auth, TOFU TLS, 4-Slot Budget)"]
    REC[":core:recommendations (Pure JVM Daily Recommendation Ranker, 0 Android Deps)"]
    MC[":core:media-container (Pure JVM ISO BMFF & WAV Artwork Reader, 0 Android Deps)"]
    COM[":core:common (0-Compose Shared Coroutine Qualifiers & ApplicationScope)"]
    MDL[":core:model (Pure JVM Domain Models, 0 Android Deps)"]

    BENCH -. "targetProjectPath" .-> APP
    APP --> MINI & CTX & LYRUI & DS & LS & LYR & PB & DB & SUB & REC & MDL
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
    REC --> MDL
```

> `:core:common` 可被任意 Android 模块按需依赖；以上 18 模块拓扑与零循环约束由根任务 `verifyModuleBoundaries`（`amplayer.module.boundaries`）在构建期硬校验。

### 2.2 模块职责与硬性边界矩阵

| 模块 | 约定插件 | 直接依赖 | 硬性边界约束 |
| :--- | :--- | :--- | :--- |
| `:core:model` | `amplayer.jvm.library` | 无 | **纯 Kotlin JVM，0 Android 依赖**；全部模型在 `compose_stability_config.conf` 标记 Stable |
| `:core:media-container` | `amplayer.jvm.library` | 无 | **纯 Kotlin JVM，0 Android / 0 Compose / 0 `:core:model` 依赖**；承载 ISO BMFF 容器遍历、`WavEmbeddedArtworkReader`、FLAC `CUESHEET`/`PICTURE`/Vorbis 解析与 DSF/DFF 头部读取 |
| `:core:recommendations` | `amplayer.jvm.library` | `impl(:core:model)` | **纯 Kotlin JVM，0 Android / 0 Compose / 0 DB 依赖**；纯函数每日推荐排序器（全量事件偏好、永久 `DISLIKE` 硬过滤与扣减、多维去重及按日确定性分道）与定向召回规划 |
| `:core:common` | `android.library`, `hilt` | 无 | **0 Compose / 0 Room / 0 Media3 / 0 OkHttp**；承载全仓共享协程限定符（`@ApplicationScope`/`@IoDispatcher`/`@DefaultDispatcher`/`@MainDispatcher`）与 `CommonCoroutinesModule`；允许被各 Android 模块按需依赖 |
| `:core:jelly` | `android.library`, `library.compose` | 无 | **Layer-0 纯物理底座**：0 `:core:designsystem-am`/`:core:model`/Hilt/M3/Coil/`backdrop` 依赖；收口 `JellyTimeScale`（`k'=k·f²`）、`JellyPhysics`、`JellyBloomMath`、`JellyZoomTransitionMath` |
| `:core:subsonic` | `android.library`, `hilt` | `api(:core:model)` | OpenSubsonic 协议、动态盐/API Key 鉴权、TOFU TLS、有序多备用线路容灾、按服跨线路统一 **4 并发**预算与同专辑封面复用缓存；0 UI/DB 依赖 |
| `:core:database` | `android.library`, `hilt`, `room` | `api(:core:model)`, `api(:core:subsonic)` | Room v13 SSOT（35 表/18 DAO，禁用破坏性迁移）；按 `serverId` 隔离；含 `songs.playedAtEpochMs`、每日推荐 7 表、`local_folder_nodes`、`cache_freshness_ledger`、`song_lyrics_user_offsets`、`remote_track_probe_cache`、专辑版权/发烧字段、设备本地歌单、`PUBLISHING`/`DELETING` 与 `pending_scrobbles` |
| `:core:playback` | `android.library`, `hilt` | `api(:core:model)`, `api(:core:database)`, `impl(:core:subsonic)`, `impl(:core:media-container)` | **严格 0 Compose 依赖**；独立前景 `MediaLibraryService`、AAudio MMAP/低延迟与 Android 14+ Bit-Perfect 输出、蓝牙编码观测、外设独立配置、全套 DSP、DSD/WavPack/APE 解码、双层缓存/离线、Scrobble 与 Android Auto |
| `:core:lyrics` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:subsonic)`, `impl(:core:database)` | **严格 0 Compose / 0 `:core:designsystem-am`**；多格式解析器、Hilt `@IntoSet` 多源回退、Room 缓存 |
| `:core:local-scanner` | `android.library`, `hilt`, `serialization` | `api(:core:model)`, `impl(:core:database)`, `impl(:core:lyrics)`, `impl(:core:media-container)` | **严格 0 Compose / 0 `:core:designsystem-am`**；本地多文件夹清单、4 路增量扫描、75fps 整数帧 CUE/FLAC 内嵌 `CUESHEET`、ReplayGain/发烧标签与 `.dsf`/`.dff` 发现；与在线服隔离 |
| `:core:liquidglass` | `android.library`, `library.compose` | `api(:core:jelly)` | **底层液态玻璃光学引擎**：0 业务/设计系统/Hilt/M3/Coil/Haze 依赖；**全仓唯一私有封装 `kyant0:backdrop:1.0.6` 模块**，下游 0 `com.kyant.backdrop.*` 泄漏 |
| `:core:liquidmenu` | `android.library`, `library.compose` | `api(:core:liquidglass)` | 独立浮层菜单引擎（按压泛光、拖拽直开/滑选、水滴形变、统一滑选透镜与橡皮筋面板）；0 设计系统/业务/Hilt/M3 依赖 |
| `:core:designsystem-am` | `android.library`, `library.compose`, `hilt` | `api(:core:model)`, `api(:core:liquidglass)`, `api(mochi-compose/icons)`, `impl(mochi-ios/:core:subsonic/:core:media-container)` | 主题/字体/色彩/封面管线、Mochi iOS 26 适配层（`mochi/`）、分体底栏（含 4 态搜索变形）、AGSL 流体背景与 `AmMotion`/`AmJellyPhysics` 兼容门面 |
| `:core:miniplayer` | `android.library`, `library.compose` | `api(:core:designsystem-am)` | 独立迷你播放器与单容器果冻形变宿主；0 `backdrop`/Room/Subsonic/Playback/Hilt 依赖 |
| `:core:contextmenu` | `android.library`, `library.compose` | `api(:core:liquidmenu)`, `api(:core:designsystem-am)` | 面向 WeiloX 的菜单适配层（托管 Mochi `MochiAnchoredMenuOverlay`，Cover 齐边防误触 / Detach 分离布局、顶部三列快捷条与组间细线）；0 业务/Hilt 依赖 |
| `:core:lyrics-ui` | `android.library`, `library.compose` | `api(:core:model)`, `impl(:core:designsystem-am)` | 动态歌词 UI、60/120Hz 物理排版、整词换行逐字绘制、按轨道可用性条件显隐的无框/白底翻译与发音按钮、分享卡片、双 5s 焦点模式与精简 `LyricsControlsSheet`；0 `:core:lyrics`/Playback/Hilt 依赖 |
| `:app` | `android.application`, `application.compose`, `hilt`, `aboutlibraries` | 各 `:core:*` 业务/UI 模块 | 薄壳组装、导航、领域 ViewModel、页面 UI、Glance Widget、Shortcuts、SAF 备份与 Debug 隔离工具 |
| `:benchmark` | `com.android.test`, `baselineprofile` | `targetProjectPath=":app"` | Macrobenchmark 与 Baseline Profile 生成器，不打入正式 APK |

### 2.3 `build-logic` 约定插件（`build-logic/convention/src/main/kotlin/`）

- `amplayer.android.application` / `amplayer.android.library`：统一 SDK 36/35/29 与 JVM 17。
- `amplayer.android.application.compose` / `amplayer.android.library.compose`：统一 Compose BOM、`compose_stability_config.conf` 与 `-PcomposeCompilerReports=true`。
- `amplayer.android.hilt`：KSP + Hilt + 强制对齐 `kotlin-metadata-jvm`。
- `amplayer.jvm.library`：纯 JVM 模块配置（`:core:model`、`:core:media-container`、`:core:recommendations`，自动接入根 `verifyJvm`）。
- `amplayer.module.boundaries`：根构建期模块边界硬校验插件，注册 `verifyModuleBoundaries` 并挂载至 `verifyJvm`，强制校验 18 模块依赖白名单、纯 JVM/0-Compose/0-Hilt/唯一 `kyant0:backdrop` 隔离及零循环依赖。

---

## 3. 逐模块精准源码地图

### 3.1 `:core:model`、`:core:media-container`、`:core:recommendations` & `:core:common`
- **`:core:model`（`com.amplayer.navidrome.core.model`）**：`ServerConfig.kt`、`MusicModels.kt`（`Song`/`Album` 含版权/厂牌/目录号/发行版/MBID/DR、`LocalFolderNodeSummary`、`LocalDirectoryListing`、`LibraryTechFilter`、`LocalTechFacets`）、`AlbumSortOrder.kt`（含 `LibrarySongSortOrder` 与 `SongSortComparators`）、`AudioQuality.kt`（含 `.dsf`/`.dff` 归类 `Hi-Res Lossless` 与 `.wv`/`.ape`）、`HiFiAudioModels.kt`（输出后端/缓冲档位/外设分类/`DsdOutputMode`〔`PCM`/`DoP`〕/`DsdDeliveryMode`/32 段 PEQ/AutoEQ/Crossfeed/Limiter/TPDF Dither/外设独立配置）、`CachePolicy.kt`、`PlaybackModels.kt`、`LyricsModels.kt`、`DailyRecommendationRollover.kt`（设备本地 04:00 跨日边界纯 Kotlin 共享工具，夏令时安全）。
- **`:core:media-container`（`com.amplayer.navidrome.core.mediacontainer`）**：`IsoContainerWalker.kt`、`IsoBox.kt`、`WavEmbeddedArtworkReader.kt`（含统一 `extractFromFileUriOrPath` 供 `:core:designsystem-am` 与 `:core:playback` 复用）、`FlacCuesheetReader.kt`（`STREAMINFO`/`VORBIS_COMMENT`/`CUESHEET`/`PICTURE`）与 `DsdAudioHeaderReader.kt`（`.dsf`/`.dff` 头部与内嵌 ID3 偏移）。
- **`:core:recommendations`（`com.amplayer.navidrome.core.recommendations`）**：`DailyRecommendationRanker.kt` & `DailyRecommendationWeights.kt`（纯函数打分、权重配置与多样性分道；基于全量事件及池外 `signalSongs` 计算艺人/流派/年代/作曲/厂牌/BPM 偏好与冷启动口径，融合服务器 `playedAtEpochMs`/`userRating` 并以 `max()` 去重，永久 `DISLIKE` 不受 90 天窗口影响且硬过滤并扣减偏好）、`RecommendationDebugSnapshot.kt`（无凭据/无 URL、CUE 路径 SHA-256 脱敏的 `.json.gz` 流式编解码 DTO）与 `RecommendationTrackTraits.kt`（版本变体识别、无标签/古典/原声类别与按文字脚本推断语言）、`TargetedRecallPlanner.kt`（按收藏/歌单/收听证据选出 Top 16 艺人与 Top 8 流派种子，并生成按日确定的索引窗口起点；生产与离线共用）、`OfflineRecommendationEvaluator.kt`（纯 JVM 离线评估器：`PRODUCTION_SAMPLED` 复现旧抽样、`TARGETED_RECALL` 复现现行生产召回、`FULL_CATALOG` 全库对照，并输出画像、风格负分与内容类型统计），配套 `DailyRecommendationEvaluationTest.kt`（35 天连续回放评估）与 `OfflineSnapshotEvaluatorTest.kt`（`-PrecoSnapshot=... -PrecoMode=sampled|targeted|full` 单日报告、`profileConfiguredSnapshot` 画像与 `-PrecoReplayDays=N` 多日回放）。
- **`:core:common`（`com.amplayer.navidrome.core.common`）**：`CoroutineQualifiers.kt`（`@ApplicationScope`/`@IoDispatcher`/`@DefaultDispatcher`/`@MainDispatcher`）与 `CommonCoroutinesModule.kt`（`@Singleton` `SupervisorJob + Dispatchers.Default` 与三套 Dispatcher 绑定）。

### 3.2 `:core:subsonic`（`com.amplayer.navidrome.core.subsonic`）
- **接口、预算与同专辑封面复用**：`SubsonicApiClient.kt`（含 `search3Background`/`getAlbumList2Background`）、`CoverArtUrlProvider.kt`、`ServerRepository.kt`（含 `updateBackgroundCatalogSyncEnabled`）、`ServerDraft.kt`（含 `backgroundCatalogSyncEnabled`）、`SubsonicUrlNormalizer.kt`（保留显式默认端口如 `:443`、拒绝 `?`/`#` 与内嵌凭证，提供统一去重与 HTTPS 权威键）、`SharedOkHttpClient.kt`、`StreamingOkHttpClient.kt`（15/25/30s 超时）、`network/SubsonicRequestBudget.kt`（按服跨主备共享 **4 并发**，非播控上限 3 槽永留第 4 槽给播放，分级优先级 `PLAYBACK > INTERACTIVE > BACKGROUND/DOWNLOAD`）、`HttpRetryAfter.kt`、`CoverArtworkAlbum.kt` + `CoverArtworkMemoryStore.kt` + `CoverArtworkCache.kt` + `CoverArtworkDiskStore.kt`（纳入 Hilt DI `@Singleton` 经 `di/SubsonicModule.kt` 统一注入，保留旧静态兼容入口共享同一单例与 `inMemory()` 测试工厂；按 `(serverId, albumId)` 与 NFKC 归一化 `(albumTitle, albumArtist)` 复用同专辑编码封面，`original-` 原图档 40 MB 上限与缩略图缓存分离、`.meta` 分离验证时间与 LRU、超期 SWR 条件校验 304/200、本地严格隔离及 85% 远程封面配额）、`di/SubsonicModule.kt`。
- **鉴权/安全/网络**：`auth/SubsonicAuthGenerator.kt`（动态盐 MD5 / API Key + `tokenInfo` 校验）、`CredentialCipher.kt`（AES-GCM）、`storage/DataStoreServerRepository.kt` & `ServerBackupValidation.kt`（构造期单次监听完成注册表/路由/并发预算同步，`servers` 保持无副作用纯映射流；持久化单服 `backgroundCatalogSyncEnabled` 默认 `true`，共享 `SubsonicUrlNormalizer` 统一校验与规范化，`restoreBackupServers` 持久化规范化 URL，保留 v2 单备用向后兼容与重加密）、`tls/TofuTlsManager.kt`（主/备全链路 SHA-256 指纹钉扎）、`network/ServerEndpointResolver.kt`（主地址→有序 `fallbackUrls` 依次故障转移）、`network/SubsonicHttpExecutor.kt`（`formPost`）、`network/DefaultSubsonicApiClient.kt`（`getAlbum` 归一缺失/不一致 `song.albumId` 与 `album.id`，空曲目或错误 70 自动回退 `getMusicDirectory` 并支持 1 层多碟子目录有界递归〔上限 8 请求〕；增强歌词收窄回退避免掩盖 429/网络异常）、`dto/SubsonicDtos.kt` & `SubsonicMappers.kt`（含专辑 `copyright` 提取与目录子项映射）、`dto/SubsonicLyricsDtos.kt` & `SubsonicLyricsMapper.kt`。

### 3.3 `:core:database`（`com.amplayer.navidrome.core.database`）
- `AmPlayerDatabase.kt` & `di/DatabaseModule.kt`（v13，35 表 / 18 DAO，显式迁移，`onOpen` 配置 `PRAGMA busy_timeout = 10000`）、`migration/DatabaseMigrations.kt` & `DailyRecommendationMigration.kt`（`MIGRATION_1_2`..`12_13`，含 `songs.playedAtEpochMs`、每日推荐 7 表、`local_folder_nodes`、`cache_freshness_ledger`、`song_lyrics_user_offsets` 与 `remote_track_probe_cache`）、`schemas/.../1.json..13.json`。
- `dao/SongDao.kt` & `dao/AlbumDao.kt`（全库单曲 5 路 `PagingSource` 分页与 `COUNT(*)` 400k 级首字母偏移直跳、艺人专辑/单曲改用索引 `UNION` 子查询消除 400k 全表扫描、轻量 `COUNT(*)` 计数与分文件夹清收藏、摘要 upsert 保留详情发烧字段与收藏态、`playedAtEpochMs`/`userRating` 融合更新）、`dao/ArtistDao.kt` & `PlaylistDao.kt` & `GenreDao.kt` & `MusicFolderDao.kt`（轻量 `COUNT(*)` 观察与按 ID 差分更新）、`dao/LocalFolderBrowseDao.kt`（数值索引直查与 `SELECT DISTINCT` 规格面）、`LocalFolderNodeBuilder.kt`、`dao/OtherCacheSql.kt`（自底向上 `WITH` CTE 线性删除与 O(1) `COUNT(*)` 估算）、`OtherCacheRepository.kt` & `repository/RoomOtherCacheRepository.kt`（持久已同步曲库索引与「其他缓存」彻底解耦，`FreshRequestCache` 单飞合并估算）、`LibraryRepository.kt`（含一次直读 `getAlbumDetail`/`getArtistDetail`/`getPlaylistDetail`、`observeStarredSongs`/`observeStarredAlbums`/`observeStarredArtists`、轻量计数观察、`pagedAllSongs`、`findSongIndexOffsetForInitial`、`observeAlbumCount`、`refreshAllAlbums`、`refreshRecommendationServerSignals`、`rebuildServerCatalogIndex` 与在线/设备歌单单曲移除 `removeSongFromOnlinePlaylist`/`removeSongFromDevicePlaylist`）、`paging/AlbumRemoteMediator.kt`（`APPEND` 跨页去重保 `sortOrder`）& `AlbumReleaseYearRemoteMediator.kt`、`repository/CatalogFullSyncRunner.kt`（统一全量分页同步骨架：分域互斥锁、游标断点续传/重置、350ms 页间节流、HTTP 429 `retryAfterMs` 退避、重复页/循环边界防死循环、page-0 回退与 `catalogGeneration` 事务栅栏）& `repository/OfflineFirstLibraryRepository.kt`（全 9 路写入统一 `catalogGeneration` 事务栅栏；`refreshAllSongs`/`refreshAllAlbums` 委托 `CatalogFullSyncRunner`；`refreshAlbumDetail` 空轨不误删既有曲目，`refreshArtists`/`Genres`/`MusicFolders` 防瞬态空返清表且艺人差分保留收藏/头像，`reconcileStarredInRoom` 事务化同步并保留艺人元数据；多文件夹收藏同步按目录清理）、`search/FtsQuerySanitizer.kt` & `SearchCoordinator.kt`（在线融合仅跑索引 FTS4 零 400k `LIKE` 全表扫描，离线回退保留完整 FTS4+LIKE）、`recommendations/DailyRecommendationStore.kt` & `dao/DailyRecommendationDao.kt`（`readInput` 只读无写事务、批量读池外事件曲目、单事务批量 `recordIntents`、永久 `DISLIKE` 免裁剪、按日确定性收藏/歌单抽样、备份 90 天+永久 `DISLIKE` 事件导出/幂等导入及游标分批快照只读事务读取）、`OfflineDownloadStore.kt`、`RoomLyricsCacheRepository.kt`（歌词与偏移单事务原子读写）、`SyncMutationRepository.kt` & `RoomSyncMutationRepository.kt`（含 `SELECT COUNT(*)` `countPendingSyncMutations`）。

### 3.4 `:core:playback`（`com.amplayer.navidrome.core.playback`，0 Compose）
- **服务、时钟、原生歌词与低功耗后台**：`PlaybackController.kt`（拆分为 `PlaybackTransportController`/`PlaybackDownloadController`/`PlaybackCacheController`/`PlaybackAudioOutputController`/`PlaybackLyricsBridgeController` 五组窄父接口并经 `PlaybackModule` 独立提供 Hilt 绑定，`DefaultPlaybackController` 显式实现全量成员）、`PlaybackService.kt`（前景 `MediaLibraryService`，`onDestroy()` 恒定取消 `serviceScope` 并安全注销锁屏广播；以 `ManagedPlayerHandle` + `GatedUsbMixerNegotiator` 管理主副双播放器独立 DSP/遥测，监听亮/息屏与 `ACTION_USER_PRESENT` 同步锁屏态；交叉淡入完成时通过同 `MUSIC_AUDIO_ATTRIBUTES` 零重开音频焦点移交、`MediaLibrarySession.setPlayer(...)` 热切换与输出遥测回放原地晋升副播放器为主播放器，再静默释放旧主播放器；副播放器未晋升时 `WAKE_MODE_NONE` 且暂停/取消时释放）、`PlaybackEngine.kt`（会话与队列代次校验 + 队列项 ID 增量同步防切歌竞态，息屏 5s 合并轮询，含 `playSingleSongOnly`、`onAudioOutputStallFallback` 停摆回退前置播放位置回卷防丢帧跳播、`attachGeneration` 睡眠定时跨晋升绑定及 `NextTrackStreamPreloader` 生命周期协同；交叉淡入结束时原地晋升副播放器并用 `addMediaItems(0, before)`/`addMediaItems(after)` 补齐队列窗口，对在播曲目零 `seekTo`/零 `prepare`/零 `release`；元数据发布与播放行为上报委托两内部协作者）、`LyricsMetadataPublisher.kt`（承载 `@MainThread` `CurrentTrackMetadataOverlay` 合并封面、`lyricInfo` 与锁屏副标题覆写防互覆、按需订阅 `ExternalLyricsSource`、ColorOS 15+ `ColorOsLyricInfoFormatter` 单次写入与关闭清缓存、`LockscreenLyricsTimeline` 5 条件门控事件定时切换，0 息屏定时、默认关闭 0 IPC）、`ScrobbleRecommendationSync.kt` & `sync/RecommendationListenTracker.kt`（承载 `ScrobbleTracker` 与推荐听歌事件追踪生命周期、discontinuity/repeat/skip 结算与内部变更前后同步桥接；`scrobble` ACK 后乐观更新 `songs.playedAtEpochMs` 与播放次数）、`PlaybackPositionInterpolator.kt`（单调锁相插值时钟，250ms 轮询零回跳 60/120Hz 歌词消费）、`PlaybackUiState.kt`（按 period 透传 `audioTelemetry`）、`PlaybackSettings.kt` & `DataStorePlaybackSettingsRepository.kt`、`media/MediaMetadataMapper.kt`（构造注入 `CoverArtworkCache`）、`media/WavEmbeddedArtworkExtractor.kt`（文件/路径分支委托 `:core:media-container` `WavEmbeddedArtworkReader`）。
- **流媒体/离线/无损解码**：`stream/SubsonicMediaSourceFactory.kt`（`.cue` 切片 + 纯 Kotlin `DsdExtractor` 查表 Blackman-sinc FIR 低通〔按活跃 USB DAC 支持采样率自适应抽取〕、`DSD_EXTRACTOR` 信号路径上报与基于实测 `BIT_PERFECT` 能力的 fail-closed `DopEncapsulator`/`DopSafetyGate`〔DSF/DFF 24/32-bit 立体声 DoP v1.1，在 `PcmDspOutput` 写边界实时门控静音并重准备回落 `DSD_TO_PCM`〕+ `WavPackExtractor` / `ApeExtractor` + LGPL-2.1 FFmpeg 8.1.2。FLAC、ALAC、整数无损 WavPack 与 APE〔含 32-bit APE〕从流头读取有效位深，Direct 或 USB DAC 活跃时优先走内置 FFmpeg 8.1.2 整型直解〔32-bit DAC 支持直出 S32〕并拦截系统 MediaCodec 的 `>16→16-bit` 静默截断；`PcmOutputProvider` 结合 USB DAC 能力做无损容器提升〔`S16→S24/S32`、`S24→S32`、`Float32→S32/S24`〕，并在采样率超出外设上限时经纯 Kotlin 32-tap Blackman-Harris 多相重采样器 `PcmResampler` 优雅降采与完整 EOS 排空；信号路径分别显示解码器返回的 PCM、实际输出与外设能力/协商格式）、`buffer/AmLoadControlFactory.kt`（`STANDARD` 12 MB / `HIRES_RESILIENT` 32 MB）、`network/NetworkStreamPolicy.kt`、`NasResilientLoadErrorPolicy.kt`、`download/OfflineDownloadManager.kt` & `cache/SubsonicResolvingDataSourceFactory.kt`（播放加载线程零 `runBlocking`，纯非阻塞读取后台 Flow 同步的内存离线索引与鉴权路由缓存，并提供共享鉴权缓存的 `SubsonicTraffic.BACKGROUND` 无健康记账预加载上游工厂）、`cache/NextTrackStreamPreloader.kt`（当前曲目进入 `STATE_READY` 且在播稳定 `1.5s` 后，按码率/格式精确估算队列下一曲前 15 秒字节预算〔`[256 KiB, 6 MiB]`〕，以 `BACKGROUND` 优先级在 `Dispatchers.IO` 通过 `CacheWriter` 预热至共享 `SimpleCache` / `AudioCacheKeyFactory`，内置本地/离线/已缓存/禁用缓存/断网/`REPEAT_MODE_ONE`/同曲跳过守卫与切歌/改队/暂停/停播即时取消与错误隔离）、`UnifiedAudioDataSourceFactory`。
- **AAudio / DSP / 队列 / 同步**：`cpp/aaudio/weilox_aaudio_jni.cpp` + `scripts/build-aaudio-android.sh`（16KB 对齐 `libweilox_aaudio.so`，SPSC 环形缓冲有界容量钳位、`MMAP EXCLUSIVE`/`SHARED`、EOS 尾帧排空、XRun 观测与 `requestStart` 失败断连诊断）、`output/`（`Android14MixerAttributeNegotiator` 仅对 `MIXER_BEHAVIOR_BIT_PERFECT` 生效、拒绝 `MIXER_BEHAVIOR_DEFAULT` 覆写并保持同格式幂等续租；`AaudioAudioOutputProvider` 与 `AaudioAudioOutput` 延迟至异步 `AudioOutput.Listener.onReleased()` 后清理混音器租约、为协商成功的 USB DAC 固定 `setPreferredDevice`、将请求 `bufferCapacityFrames` 上限钳位为 `max(250ms, 4096)` 并对冷启动起播实施 `250ms`/`500ms` 写入节流，并内置按设备混音器/AAudio 熔断器与 1.5s 播放头卡滞/500ms 停摆看门狗在 Media3 10s 超时前自动回退标准 `AudioTrack`〔`AmRenderersFactory` 显式配置 `AudioTrackAudioOutputProvider.Builder.setMaxPlaybackSpeed(PlaybackSpeedConfig.MAX_SPEED)` 避免高倍速倍增缓冲〕并联动 `PlaybackEngine.onAudioOutputStallFallback` 回卷至停摆前位置；`PlaybackOutputRoutes` 含 USB 多端点路由决胜、API 31 `AudioProfile`/API 34 `BIT_PERFECT` 能力探测、未冲突前保留混音器遥测与实测 DoP 门控；`BluetoothCodecObserver`、`PerDeviceProfileCoordinator`；见 [docs/stage5-usb-dac/README.md](docs/stage5-usb-dac/README.md)）、`dsp/`（`DspProcessorChain` 含 ReplayGain + 32 段 PEQ + Crossfeed/Balance/Mono + Limiter + TPDF Dither，`Direct` 100% 旁路并保留 S24→S32 无损整型直通与位深/采样率）、`queue/DualTierQueueManager.kt`、`crossfade/CrossfadeEngine.kt`（120ms 提前量对数交叉淡入淡出 + 独立 `PlaybackAudioSourceObservation` + 完成时无损移交在播 `PlayerAudioChain` 零卡顿晋升）、`sync/`、`auto/*`、`media/probe/*`。

### 3.5 `:core:lyrics`（`com.amplayer.navidrome.core.lyrics`，0 Compose）
- `parser/`（`LrcParser`、逐字 `EnhancedLrcParser` / `YrcParser` / `QrcParser` / `TtmlParser`〔含 BCP-47 翻译语言评分匹配〕、`LyricsParserRegistry`、`LyricsInterludeInjector`）。
- `provider/`（`LyricsHttp` 外源请求守卫、`LyricsProvider` `@IntoSet`：`OpenSubsonicLyricsProvider` 收窄回退与 cue 行解析 → `EmbeddedTagLyricsProvider` & `EmbeddedAudioLyricsExtractor` 有界 WAV `id3 ` 及 DSF/DFF 内嵌 ID3 `USLT` 同步歌词提取 → 可选 `AmllTtmlDbLyricsProvider`〔嵌套 JSONL 解析修复与 `amll-dev/amll-ttml-db`〕→ 可选 `LrcLibLyricsProvider`〔404 自动回退 `/api/search`〕）。
- `data/LyricsRepository.kt` & `repository/DefaultLyricsRepository.kt`（支持 `CACHE_ONLY`/`LOCAL_ONLY`/`ONLINE` 按需查找、持久 TTL 14/30/60d SWR 刷新、6/12/24h 负缓存与变体失效；用户手调偏移独立落库不受清缓存影响）、`prefs/DataStoreLyricsPreferencesRepository.kt`、`di/LyricsModule.kt`。

### 3.6 `:core:local-scanner`（`com.amplayer.navidrome.core.localscanner`，0 Compose）
- 多文件夹清单管理（稳定 `rootId`、`LocalRootScanner` 按根完整扫描并构建 `local_folder_nodes` 目录树，`RoomLocalRootCatalog` 事务发布；失联或枚举不完整时保留快照）、4 路并行增量解析、`LocalIsoAudioTrackReader`、`LogicalFileSlice` & `BoundedSeekableByteChannel`、`LocalHiFiTagReader` & `LocalContainerCopyrightReader` & `WavRiffTagReader`（提取 ReplayGain、厂牌/目录号/发行版/原发行日/MBID/DR 与专辑版权）、散落单曲归类与封面回退、Poweramp 风格扫描规则、`.m3u` UTF-8、75fps 整数帧 `LocalCueParser`（含 `INDEX 00/01`、`PREGAP`/`POSTGAP` 与 FLAC 内嵌 `CUESHEET` 自动拆轨）及 `.dsf`/`.dff` 发现解析。

### 3.7 `:core:jelly`（`com.amplayer.navidrome.core.jelly`，Layer-0）
- `JellyTimeScale.kt`（唯一 `k' = k · f²` 慢放与 `LocalJellyTimeScale`）、`JellyPhysics.kt`（曲线、橡皮筋阻尼、越界分解、120Hz 谐振仿真）、`JellyBloomTransition.kt`（领域无关 `JellyOverlayTransition` 契约 + `JellyBloomMath` C0 连续散开/收拢）、`JellyZoomTransitionMath.kt`（专辑共享封面缩放展开/回缩与 2D 封面甩动回弹纯数学核）。

### 3.8 `:core:liquidglass`（`com.amplayer.navidrome.core.liquidglass`）
- `tuning/`：`LiquidGlassTuning.kt`（`masterBrightnessScale = 0.45f` / `lensSheenBrightnessScale = 0.50f`、`gateDockRestingLens = true`、全局默认 `chromaticAberration = false` 去彩虹色散；统一 `UNIFIED_BLUR_RADIUS = 5.dp`〔Clear `onArtworkButton = 2.dp`、`pinnedTopBar(5,0,0)`〕，内置 Glasmio Apache-2.0 `LiquidGlassFaceRecipe`〔`LightRegular`/`DarkSmall`/`OledDarkSmall`/`DarkLarge`/`OledDarkLarge`/`Clear` 及 `lerp(light, dark, darkFraction)` 连续插值：前置最大亮度滚降 `lumaRollOff` + 色度补偿 + 面色阶/饱和度矩阵 + 浅色白雾混合〕与双射线外缘折射参数 `LiquidOpticsSpec`〔`dockCapsule`/`miniPlayerCapsule` `14/28dp`、`contextMenuPanel` `20/48dp`、`outerRefraction 16/16dp @ 0.60`〕）、`BottomBarBlurDefaults.kt`（`1.2dp → 0dp` 连续无跳变小透镜曲线）。
- `tokens/`：`LiquidGlassEnvironment.kt`（含 `isOled` 透传）、`LiquidGlassTier.kt`（统一路由 API 33+ `LIQUID_GLASS_BACKDROP` 与 API 29–32 `FEATHER_STATIC`）、`DynamicGlassTint.kt`（API 33+ 实光面罩去雾降透：底栏/MiniPlayer 浅 `0.06–0.10` / 深 `0.00–0.06` / 封面染 `0.10–0.16`、`CLEAR_CONTROL` 浅 `0.04–0.08` / 深 `0.01–0.06`、`CONTEXT_MENU` 浅 `0.16–0.22` / 深 `0.14–0.20` 配合 AGSL 面矩阵防双层起雾；API 29–32 经 `resolveStaticFallbackFill` 回退高可读静态磨砂 `#F8F8FA @ 0.64` / `#1C1C1E @ 0.54` / OLED `#121216 @ 0.62`）。
- `optics/`：`LiquidGlassSafety.kt`（尺寸/SDF 钳位、`LIQUID_GLASS_MIN_BLUR_PX = 0.05f` 连续模糊下限、`resolveBackdropSamplingScale` 0.5x 半分辨率阈值 + per-backdrop identity token 嵌套防递归守卫）、`LiquidBackdropHost.kt`（不透明 `LiquidBackdrop` 及零泄漏原始桥接 `LiquidBackdrop.asRawBackdrop()` / 就绪与代次探针 `LiquidBackdrop.backdropEpoch()`，`liquidGlassSource` 在 API 33+ 常驻挂载 `FreezableLayerBackdropElement` 并原地切换 `enabled`/`isSourceEnabled` 避免手势中途卸载触发 `HitPathTracker` 取消，配合单 Pass 录制回放、与上游 `kyant0:backdrop` `inverseTransformAtTopLeft` 严格对齐的 `applyInverseLayerTransform`〔零重复平移/枢轴偏移〕、写变快照态 `hasRecorded`/`isSourceEnabled` 与 Layer-0 绘制/滚动/触控活跃门控 `layer0DrawEpoch`/`layer0ActiveUntilNs` 的 `FreezableLayerBackdrop`）、`LiquidSharedBlurredBackdrop.kt`（共享底栏单条 `0.5x` 离屏模糊带 + `LocalSharedBlurredBackdrop` 4 槽不相交胶囊注册与单 Pass `LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL` 融合内外双射线折射与 Glasmio 面色彩矩阵，将底栏多胶囊离屏层从 4 降至 1，并由 Layer-0 活跃门控在静置/仅 Layer-1 播控动画时跳过重烘焙）、`BackdropLuminanceSampler.kt`（事件驱动 0 滚动采样，滚动停 320ms 去抖 + 650ms 冷却防高频回读；单次 `24×8` 离线探针 + `Dispatchers.Default` 2D 文字区 ROI 加权与玻璃面罩合成 WCAG 对比度优选 + 32 桶加权中位/均值直方图 + `[0.46, 0.55]` 对称迟滞 + 统一 `760ms` 柔和反色渐变与 `BackdropTransitionPreviewSession` 零回读进退页预览 + draw 阶段 lambda 提供器零组合重组）、`LiquidGlassLensPrimitive.kt`（全仓唯一 `drawBackdrop` 封装，含 `HalfResLiquidBackdropNode`、共享带直绘与形态切换自动回退、平面 `LIQUID_GLASS_PLANAR_FACE_AGSL`、形变容器零重模糊 `0.5x` 缓存模糊 + 动态矩形双射线折射 `liquidMorphVesselBackdrop`、带 `Y +8dp` 物理下偏 `uOffset` 的单 Pass 解析式 `erfc()` 外阴影 `LiquidGlassExteriorShadowPainter`、内缩羽化缓冲与垂直主/补光立体环）、`LiquidProgressiveBlur.kt`（`ProgressiveTopBlurNode` 零 `OnPreDrawListener` `0.5x` 半分辨率双 Pass 可分离双线性配对 AGSL 变半径顶栏渐进模糊，顶部平滑递减至底沿 `0` 并在最底 28% `[0.72, 1.0]` 做 C1 羽化消接缝，API 29–32 自动优雅回退纯渐变）、`LiquidSlidingLens.kt`（去彩边中性高光）、`QuantizedBlurEffectPool.kt`（共享单 Pass 量化模糊池）。
- `physics/` & `components/`：`LiquidTouchMath.kt`、`LiquidButtonState.kt`、`LiquidButtonGesture.kt`、`LiquidInteractiveHighlight.kt`（`LiquidGlassOutlineCache` 缓存内外轮廓、垂直 `0°` 上主光/下补光高光、`0.533dp` 水平侧翼深色接触描边与 `0.06` 顶部内深度唇缘画刷，零分配且 API 29–32 安全；两段式按压辉光含松手 4× 扩散 `LittleGlow`；胶囊硬件 `drawRoundRect` 快路径 + `drawInsetFeatheredGlassVeilInRect` / `drawDualContrastGlassContourInRect`）、`LiquidGlassSurface.kt`（默认启用 `0.5x` 半分辨率背景 + 解析式 `Y +8dp` 外阴影〔小胶囊 `6–8dp` / 大菜单 `24dp`〕+ `resolveStaticFallbackGlassMaxAlpha` `0.64/0.54`；`canSampleBackdrop` 仅门控离屏采样/折射，支持 `faceDarkFractionProvider` 驱动底栏明暗面矩阵平滑插值）、`LiquidGlassButton.kt`（`LiquidGlassButton` / `LiquidGlassCircleButton` / `liquidInteractiveGlass`，浅色 `CLEAR` 正确启用浅面轮廓与高光，支持 `faceDarkFractionProvider` 与转场首帧阴影连续）。

### 3.9 `:core:liquidmenu` & `:core:contextmenu`
- `:core:liquidmenu`：独立可复用液态玻璃菜单引擎（零 `composed{}` `Modifier.Node` `LiquidMenuAnchorTrigger` 统一支持短按、按住 `280ms`/`320ms` 定时展开且保持 pointer 会话无缝滑选与可选 `mergeDescendants` 合并语义、`LiquidMenuLongPressTriggerNode` 以 `LayoutModifierNode` 零空闲层快路径在预览浮层覆盖期间驱动 `LiquidMenuDragSession.sourceVisibilityAlpha` 连续显隐原触发卡片；`LiquidMenuDragSession` 通过严格 `matchesLiveAnchor`〔显式 `anchorId` / 实节点 `triggerToken` 恒等优先、无令牌回退要求 `IoU >= 0.5f` 且跨锚点切换自动清理陈旧令牌〕与按轴界定的 `matchesReopenSuppression` 杜绝视口裁切相邻卡片或全宽行误隐藏/误抑制；按钮原位齐边（0dp）无缝变形展开并隐藏原触发源；`LiquidMenuSurface` 采用全程连续的硬件 `RoundedCornerShape`（`CachedMenuShapeHolder`）与内联 `LiquidMenuRimSpec` 镜面描边（`highlight = null` 走 `drawPlainBackdrop`，彻底消除停稳帧 `BlendMode.Plus` 边缘闪烁与圆角轮廓跳变，浅色背景附加 `0.5dp` 轻外接触描边）；对齐 Mochi `Ios27Menu` `32dp` 外圆角 / `22dp` 同心高亮、展开 `0.30s/0.80` 弹簧与 `100ms` 快速内容退场、临界阻尼无闪回关闭；守住 5 重原按钮防误触保护〔Cover 复点窄锚点关闭不误触顶部项、`0.85x` 宽触发不屏蔽、锚点内微抖抬手关闭、跨阈值离界无缝滑选、`280ms` 重开抑制与 `0.45f` 展开门控〕与零全屏模糊/暗幕）。
- `:core:contextmenu`：WeiloX 上下文菜单适配层，由 `AmContextMenuHost` 统一托管至 Mochi `MochiAnchoredMenuOverlay` + `MochiAnchoredMenuController`（经 `mochiBackdropFromRaw(backdrop?.asRawBackdrop())` 零重录桥接实时背景、0 `com.kyant.backdrop.*` 泄漏，直接观测 `MochiAnchoredMenuController.isMenuReadyForScrub` 避免每帧唤醒 `snapshotFlow`）；默认按钮菜单走 `MochiOpenMode.Cover`（0dp 齐边覆盖触发源并隐藏原按钮），自动启用 Mochi `MochiCoverDismissPolicy` 锚点防误触（`0.85x` 窄锚点复点关闭、`6dp` 拖拽迟滞与 `280ms` 重开抑制），显式间距浮窗（如 MiniPlayer 长按菜单）走 `MochiOpenMode.Detach` + `preferAbove`；专辑卡片长按经 `AmContextMenuAlbumPreview` 与 `ContextMenuAlbumPreviewCard`（统一 `FRAMED_SQUARE` 对称 `12dp` 四边紧凑排版、首帧同步读取 `cachedHeroPreview?.asPainter` 零占位闪烁，仅冷缓存或 `THUMBNAIL_240→GRID_400` 静默无淡入升级；外卡底/描边与页脚文字在绘制期随飞行进度淡入淡出，内封圆角按起始缩放比补偿从 `sourceCornerRadiusDp` 平滑插值至 `10dp`；竖向精选封面源支持绘制期硬件圆角裁切 `0.00..0.52` 竖幅↔方幅无缩放跳变形变，并以原静置尺寸挂载 `heroOverlayContent` 使模糊/暗幕/文字/播放键在 `0.00..0.40` 与页脚 `0.50..0.84` 严格不相交丝滑交叉淡化，停稳态统一为无模糊干净封面）接入 `MochiAnchoredMenuOverlay` Layer-3 前景 `MochiFloatingPreviewSpec`（基于 `TransformOrigin(0, 0)` + `artworkInsetDp` 的精确封面到封面 0px 落位变换、支持 `artworkAspectRatio` 锁定竖向长宽比与 `openStartPressScale` 衔接按压缩放连续起飞、先测实高再起飞、全屏 9 区安全钳位与横屏比例缩放、读取 `LocalPreviewChromeOccluders` 实时快照并按实时飞行包络精确门控底栏胶囊 `ClipOp.Difference` 避让〔不重叠帧零全屏模板开销〕与顶部渐进模糊带/玻璃按钮 `BlendMode.DstIn`/`DstOut` 柔化遮挡、Layer-2 运动期采用硬件 `FastRectClipShape` + `ModulateAlpha` 停稳切回 `G2RectClipShape`、收起末段 `flight <= 0.12f` 连续拉起 `sourceVisibilityAlpha` 防底/顶半透玻璃 1 帧色跳及卸载门控防卸载清零、下方 `10dp` Detach 液态玻璃菜单及零模糊暗幕；**点击悬浮预览卡无缝交接**：经 `onPreviewClick(liveArtworkBoundsInRoot)` 同步将精确实时封面矩形交给 `AlbumZoomTransitionHost` `openingBoundsInRoot` 与 `openingScrimAlpha`，锁住预览卡不反向回飞并在 `110ms` 内原地淡出外框/菜单同时以 `ClipOp.Difference` 挖空内封面区防重影，返回/拖退时自动回落至原列表/网格卡位）；完整衔接 `LocalLiquidMenuDragSession` 零抬指拖拽滑选、顶部三列快捷条、分组细线、`dispatchAmContextMenuAction` 与 `resolveAmContextMenuSurfaceTokens`。

### 3.10 `:core:designsystem-am`（`com.amplayer.navidrome.core.designsystem`）
- **主题/色彩/物理 (`theme/`, `motion/`, `mochi/`)**：`AppleMusicTheme.kt`（桥接 `LocalAmCustomFontFamily`、`LocalJellyTimeScale`、`LocalLiquidGlassEnvironment`〔含 `isOled`〕与 `WeiloMochiThemeBridge`）、`AmThemeMode.kt`、`AmColors.kt`（`brandText`/`brandPrimary`、`OLED_BLACK` `#0C0C0E`/`#16161A` 深度）、`AmTypography.kt`（全 20 槽 Mochi 字体桥接）、`AmShapesAndSpacing.kt`（`AmArtworkRadii` 单一真相源 G2 连续曲率〔与 `AlbumZoomTransition` 强同步〕+ **`AmHardwareShapes` / `Shape.toHardwareClipShape()`** 供高频滚动卡片/封面/表单走 HWUI `setClipToOutline` 硬件快路径消除 `SW Path Mask` 膨胀、`tabBarHeight = 54.dp`、`miniPlayerHeight = 44.dp`、`bottomChromeGap = 7.dp`）、`ArtworkPaletteExtractor.kt`、`motion/AmMotion.kt`（对齐 Mochi iOS 26 弹簧与 `scaledMochiSpring`）、`AmJellyPhysics.kt`、`AmSheetReboundPhysics.kt`；`mochi/` 适配子包（`WeiloMochiThemeBridge.kt` 融合四态 `AmThemeMode`、品牌红、自定义字体、API 29–32 降级、`LocalMochiGlassTuning`〔`buildWeiloMochiGlassTuning(liquidTuning, isOled)` 接入 Glasmio `5/6dp` 模糊、去雾面罩 `0.04/0.02` & `0.16/0.14`、OLED 深黑面矩阵、垂直高光 + `0.53dp` 接触描边与 `Y +8dp` `24dp` 投影，恒保持 `allowAdaptiveLumaSampling = false`；`GlassBody` 与两阶段 1:1 屏幕空间实时形变渲染器 `LiveScreenSpaceGlassBody`（Stage 1 按增长式 `sweep` ROI 在 1:1 未缩放屏幕坐标下以 `0.5x`/`1.0x` 单次烘焙模糊 + `MOCHI_GLASMIO_FACE_AGSL` 并由 `backdropEpoch()` 防冷态空烘焙与形变期重复模糊；Stage 2 逐帧在实时 `liveRect` 区域内绘制解析式 `erfc` 外阴影、UV 边界钳位 SDF 边缘透镜折射 `MOCHI_LIVE_LENS_AGSL`、1.0x 硬件圆角裁切、面罩与 1:1 镜面描边，彻底消除菜单/浮窗开合时背景随面板缩放与停稳闪烁；API 31–32 保留屏幕空间硬件模糊，API 29–30 回退 `0.64/0.54` 静态磨砂）；含 `ProvideWeiloMochiBackdrop` 零重复录制外源背景桥接、`GlassBody`/`MenuPanel` 微小尺寸安全钳位、`GlassSpecularRimCache`/`GlassMergeOutlineCache` 帧内零分配缓存与 `MochiPrerendered` 串行回读锁〕，并导出 **`WeiloThemeRevealHost` / `LocalWeiloThemeRevealState` / `triggerWeiloThemeChange`**〔极性翻转→点击点物理圆角揭开且 `animate = !isRevealing`、`DARK↔OLED_BLACK`→500ms 柔焦交叉淡化、系统昼夜→420ms Oklab 插值〕；`WeiloMochiIcons.kt` 提供 35 枚 `mochi-icons` 与 28+ Apple Music 专属图标，0 裸字符图标；`WeiloMochiControls.kt` 提供全量 Mochi 控件门面〔全仓 0 M3 控件残留，分段胶囊固定槽位几何 + `placeWithLayer` 零文字漂移、零空闲分配惰性高光 `mochiLazyPressGlow`〕；`WeiloMochiToast.kt` 顶部灵动岛 `WeiloMochiToastHost`；`WeiloMochiDialogs.kt` `38dp` G2 同心弹窗与 `holdToConfirm`；`WeiloMochiLists.kt` `26dp` `WeiloMochiListSection`/`Card`（`mochiListSection`，默认 `animateHeight = false` 保 `LazyColumn` 120Hz）与 `52dp` `WeiloMochiListRow`；`WeiloMochiMotionWidgets.kt`（`WeiloMochiStepper`/`MochiStepper`、`WeiloMochiButtonGroup`/`MochiButtonGroup`、微缩主题卡选择器与指尖揭开联动）；`WeiloMochiDownloadAndSkeleton.kt`（`WeiloMochiDownloadButton`/`MochiDownloadButton` 与 `WeiloMochiTrackListSkeleton`/`MochiSkeleton`）；`WeiloMochiRound2Widgets.kt`（`WeiloMochiHoldButton`/`MochiHoldButton` 与 `WeiloMochiListSliderRow`）；`PreviewChromeOccluders.kt`（零重组 `PreviewChromeOccluderRegistry` + `LocalPreviewChromeOccluders` 与零 `composed{}` `Modifier.Node` 修饰符，按需快照 MiniPlayer、底栏胶囊/搜索圆钮、`AmTopProgressiveScrim`/`AmPinnedGlassTopBar` 与顶栏玻璃按钮窗口坐标供预览浮层遮挡））。
- **底栏与核心组件 (`components/`)**：
  - `AmMiniPlayerChromeMotion.kt`：双通道重叠弹簧规划器（`AmMiniPlayerChromeState`）。
  - `AmBottomChrome.kt` + `AmBottomTabCapsule.kt` + `AmBottomChromeMath.kt`（仅保留 16 个对外使用/返回类型符号为 `public`，其余 58 个内部计算符号收窄为 `internal`）：分体底栏——宿主统一提供 `LocalSharedBlurredBackdrop` 单条 `0.5x` 共享融合模糊带，三胶囊外壳零独立离屏层直绘并读 `optics.dockCapsule(5/14/28)`、动态 `backdropDarkness` 驱动 Glasmio 浅↔深面矩阵插值与 `Y +8dp` 解析式外阴影；选签滑块对齐 Mochi `TabBarState` 双弹簧前后沿拖尾（`trail = 0.55f`、交叉轴收窄 `<= 16%`、端点 `rubberBand(0.35f)`、切换 `mochiBounce` 轻弹、选中权重 `State<Float>` 延迟至 `ColorProducer`/`graphicsLayer` 绘制期零组合重组、运动期字重交叉淡化与静止单层零开销）；展开态 `54dp`、滚缩态 `44dp` 等高三件套，滚缩全员共用单一 Mochi `MochiMotionTokens.Present`（`0.86 / 0.42s`）弹簧时钟并按 `MochiTabBar` `tabBarFrame` + `placedAt` 布局阶段直排（左标签胶囊与迷你播放器全程 `scaleX == scaleY == 1f` 零横向拉伸/裁切重组，左胶囊去除 `BoxWithConstraints` 并按展开全宽裁切淡出、收起图标锚左原位淡入），同步导出 `LocalDockCollapseProgressProvider`；底部渐隐 `BottomEdgeScrimBrushCache` 用 `MochiSmoothGradient.vertical` 16 段无色带缓存；**4 态搜索无缝变形联动**；进出专辑页与主页滚动共用同一 `760ms` 连续明暗渐变。
  - `AmMarqueeText.kt`（`derivedStateOf` 隔绝容器连续变宽时的无效重组与跑马灯重置，并支持 draw 期 `edgeFadeWidthDpProvider` 连续渐隐）、`AmPlaybackMotion.kt`、`AmTrackRowPress.kt`、`AmElasticSlider.kt`（保留无拇指极简条与 `value: () -> Float` 绘制期零重组，接入 Mochi `rubberBand` 越界与 `PressDown`/`PressRelease` 弹簧）、`AmNowPlayingArtwork.kt`（`AmGaussianShadowPainter` 解析式高斯投影与公开 `computeAmbientShadowAlpha`，与 `UnifiedMiniPlayerHost` `p=0.990f` 及 `NowPlayingSubViewArtworkMorph` 零跳变交接）、`AppleMusicCollapsingTopBar.kt`（`AmTopChromeMetrics(TopOffset = 6.dp, ControlRowHeight = 44.dp)`、`AmTopProgressiveScrim` 接入 `liquidProgressiveTopBlur(12.dp)` 真 `0.5x` 变半径渐进模糊 + 双缓存 `MochiSmoothGradient.vertical`〔实糊 `0.78→0f` / API 29–32 回退 `0.94→0f`〕、`AmPinnedGlassTopBar` 含 `18.dp` 柔化下延、标题 `mochiBlurReveal` + `Text(minFontScale = 0.85f)` 防截断与淡出保活回调）、`AmHaptics.kt`、`AmFoundationComponents.kt`、`AmIcons.kt`（含 Apple Music `14×9` 书法体三波纹无损矢量 `AmIcons.Lossless`/`LosslessBadge` 单一真相源）、`AmImmersiveColorBackdrop.kt`、`AmNowPlayingEqualizerBars.kt`。
- **封面与流体背景 (`cover/`, `fluid/`)**：`SubsonicCoverRequest.kt`（列表 4 档缩略图 + 详情/播放页 `CoverArtTier.ORIGINAL` 原图档，`3072px` 安全上限且与缩略图缓存隔离）、`SubsonicCoverFetcher.kt`（含 DSF/DFF 内嵌封面读取与原图 40 MB 上限）、`WavEmbeddedArtworkExtractor.kt`、`AmImageLoaderFactory.kt`、`AmCoverArtwork.kt`（硬件 `RoundedCornerShape` `setClipToOutline` + `drawWithCache` 解析 `drawRoundRect` 描边）、`fluid/FluidArtworkBackground.kt`（60fps 7 门控 AGSL 流体背景）& `fluid/FluidArtworkProcessor.kt`（同包纯位图缩放/模糊处理器与 `FluidTextureLruCache`）。

### 3.11 `:core:miniplayer` & `:core:lyrics-ui`
- `:core:miniplayer`：`MiniPlayerModels.kt`（含 `MiniPlayerChromeSpec.computeCollapseChrome` 连续滚缩间距/渐隐/下一曲收拢数学、`MiniPlayerLongPressMenuCallbacks` 回调契约、`LocalMiniPlayerContentRevealProvider`、`LocalMiniPlayerHeroArtworkVisibleProvider`、`MiniPlayerGestureArbitration` 320ms 静止长按与滑动仲裁）、`MiniPlayerMorphEngine.kt`（非对称四边果冻 + 速度自适应着陆回弹 + 等比封面变换 + `p=0.48→0.04` 连续外阴影聚散 + `|p|<=0.0012f` 亚像素回弹落位交接防底栏/文字回跳）、`MiniPlayerSheetState.kt`（拖拽释放保持速度自适应 `92/0.88` ~ `148`，单击展开/返回关闭程序化弹簧精确提速 `1.2x`〔`k'=1.44k`、阻尼不变〕+ 零壳层重组状态机）、`MiniPlayerBar.kt`（消费 `LocalDockCollapseProgressProvider` 在布局/绘制期连续插值封面间距 `9.5dp→8.5dp`、边缘渐隐 `10dp→12dp` 与下一曲 Mochi 柔焦缩放收拢，按压高亮/缓冲旋转/封面描边与横滑显隐全部延迟至绘制期 `tintColorProvider`/`graphicsLayer`/`drawWithCache`/`derivedStateOf` 零组合重组，切歌标题走 `MochiBlurCrossfade`/`MochiBlurText`，全程保持封面与歌名 1:1 零放大跳动；读 `optics.miniPlayerCapsule(5/14/28)`、`LocalDockBackdropDarkness` 驱动统一外阴影与文字/图标动态反色、长按透传 `MiniPlayerLongPressMenuCallbacks`）、`UnifiedMiniPlayerHost.kt`（`liquidMorphVesselBackdrop` 零重模糊 `0.5x` 缓存模糊 + `p<0.50f` 动态边缘折射、`drawInsetFeatheredGlassVeilInRect` 精确 SrcOver 面罩叠色、共享 `LiquidGlassExteriorShadowPainter` 与 `drawDualContrastGlassContourInRect` 实现与 `MiniPlayerBar` 1:1 零闪烁交接，同步 `backdropDarkness` 前景取色、高斯飞行阴影聚散、硬件解析圆角裁切与自然宽高比等比飞行封面）。
- `:core:lyrics-ui`：`NowPlayingLyricsSlot.kt`、`LyricsControlsAutoHide.kt`（双 5s 焦点状态机）、`LyricsFloatingActionControls.kt`（双语切换图标 `mochiBounce`）、`LyricsControlsSheet.kt`（对齐 `26dp` G2 同心浮卡、`WeiloMochiButton`/`IconButton(onDarkGlass)`、`MochiStepper` 歌词偏移步进、`MochiButtonGroup` 与 `MochiBlurVisibility`）、`AppleMusicLyricsView.kt`（PLL 平滑锁相时钟 + 点击行乐观预览跳转；手动滑动歌词全程纯净无横线与时间戳胶囊，保留流畅去模糊滚动与松手自动回位）、`LyricsSpringPlacement.kt`（节奏自适应弹簧）、`LyricsDepthBlurPool.kt`、`LyricsLineRow.kt`（切行零重组延迟读取状态）、`KaraokeWordWrapping.kt`（DP 均衡换行 + 中英文微距排版）+ `KaraokeSyllableLayout.kt` + `KaraokeWordText.kt`、`InterludeDotsRow.kt`、`share/*`（`32dp`/`26dp` G2 同心分享卡、`MochiCarousel` 预览轮播 + 可滑动 `MochiPageControl` 与主题胶囊双向同步、`WeiloMochiChipGroup`/`ListCard` 与统一按压高光）。

### 3.12 `:app`（`com.amplayer.navidrome`）
- **入口与壳层**：`AmPlayerApp.kt`（启动 `GlanceWidgetSync` 与后台 `Dispatchers.IO` 异步预热 `MochiIonicons.preload`）、`MainActivity.kt`（状态栏与底部导航手势条极性解耦）、`di/CatalogueArtworkModule.kt`（Hilt 绑定目录封面检索）、`ui/AppleMusicAppShell.kt`（根节点挂载 `WeiloThemeRevealHost`、`ProvideWeiloMochiBackdrop(liquidBackdrop)`、`LocalPreviewChromeOccluders`、`LocalSongActions`、`LocalCelebrationEdgeGlow`、`ProvideMochiOverscroll(0.65f, 150f, 1f)`〔受 `ENABLE_MOCHI_OVERSCROLL` 回滚开关控制〕、非交互 `AppShellCelebrationEdgeGlowHost`〔`MochiEdgeGlow` ~1.2s 专辑主色边缘微脉冲，仅在 USB DAC Bit-Perfect/独占握手建立〔三态信号跨切歌防误触〕或手动刷新每日推荐成功时触发，0 静置帧、0 触控拦截并遵循 `mochiReduceMotion`〕与全局 `WeiloMochiToastHost`〔全仓 0 `Toast.makeText`/0 `AlertDialog`〕，`AdaptiveAppShellSystemBarEffect` 在主题揭开期于截屏后第 2 帧同步系统栏极性零闪动并保持全屏播放/专辑页 `AlbumBackdropPolarityRegistry` 优先级）、`ui/AppShellBrowseHost.kt`（上下文菜单激活期经 `freezeRecording` 冻结 Layer-0 离屏录制避免原卡显隐触发全屏重录与底栏重烘焙）、`ui/AppShellOverlayHosts.kt`（含 MiniPlayer 长按快捷菜单、模态宿主与全屏播放页宿主）、`ui/AmbientArtworkLoader.kt`、`ui/common/SongActions.kt`（`@Stable SongActions` + `LocalSongActions` 统一跨屏歌曲操作回调）、`util/CancellableResult.kt`（`runCatchingCancellable`/`findCause`）与 `ui/common/ErrorMessages.kt`（统一走 `R.string` 错误文案）。
- **导航与状态 (`ui/navigation/`)**：`AppShellNavigationState.kt`（含 `PlayerMorphAnchorState.openQueueRequestEpoch` 与底栏复点状态机 `handleTabTap`/`tabReselectEvents`：滚缩首击仅展开底栏、子页/缩放态回退至 Tab 根页、根页复点按位置触发平滑回顶或主页顶刷/资料库无操作）、`BrowseBackStack.kt`、`BrowseNavigator.kt`（`@Stable` 统一详情打开与压栈）、`IosParallaxNavTransition.kt`（双层 `Animatable` 视差导航，`POP_STIFFNESS_SCALE = 0.98f`）、`DockScrollMinimization.kt`（含 C1 缓入 + 指数落位无瞬移 `SmoothScrollToTopMath`/`smoothScrollToTop` 与回顶期防滚缩保护）、`AlbumDockBackdropCoordinator.kt`（专辑进/退/打断回弹/艺人交接与冷启动取色期零闪动同步底栏 `760ms` 反色预览与父页快照）、`AlbumZoomTransitionState.kt`（状态模型与 CompositionLocal，含 `openingBoundsInRoot`/`openingCornerRadiusDp`/`openingScrimAlpha` 悬浮预览直开交接字段）+ `AlbumZoomMath.kt`（纯几何与弹簧数学）+ `AlbumZoomController.kt`（阶段状态机与 `dragSnapJob` 统一追踪确保打断/取消回弹终态 100% 归位）+ `AlbumZoomModifiers.kt`（零 `composed{}`/零空闲 `graphicsLayer` 的 `Modifier.Node` `albumZoomSourceArtwork`）& `AlbumZoomTransitionHost.kt`（`Layer D` 预录顶栏代理 + `FreezableLayerBackdrop` 离屏补丁消除开合首帧黑闪与白洞折射跳变，悬浮预览点击从实时封面直开、返回/拖退自动回落原网格卡位）。
- **领域 ViewModel 与数据**：`ServerSessionViewModel.kt`（含 `setBackgroundCatalogSyncEnabled` 与 `COUNT(*)` 删服影响核算）& `ServerSessionCoordinator.kt`、`LibraryBrowseViewModel.kt` + `ListenNowLoader.kt`（独立加载/合并首页推荐分栏与元数据批量刷新）+ `DetailRefreshEngine.kt`（泛型详情刷新状态机、共用 `commitLock` 代次/会话守卫、`freshDetails` 淘汰与 `reconcileDetailStar`；`LibraryBrowseViewModel` 以偏好流驱动专辑排序单一真相源〔`selectedAlbumListType` 同步派生〕、独立监听单服 `backgroundCatalogSyncEnabled` 启停先专辑后单曲串行后台同步、`rebuildActiveServerCatalogIndex()` 显式重建远端索引、单事务批量 `recordIntents`、本地目录排序统一复用 core `LocalDirectorySortOrder`、轻量 `COUNT(*)` `libraryCounts: StateFlow<LibraryCountsState>` / `libraryGenres` 解耦重型 `libraryOverview`、`starredItems` 支撑「我的收藏」单曲/专辑/艺人三分类、Paging 3 `pagedAllSongs: Flow<PagingData<Song>>` 支撑 400k 曲库零 OOM 浏览）+ `LibraryPlayIntentCoordinator.kt` + `DetailRouteStarOverlay.kt` & `AlbumCacheCompleteness.kt`、`DailyRecommendationsViewModel.kt` & `DailyRecommendationsScreen.kt`（订阅无 `positionMs` 的 `activeTrackIndicator`，当前播放曲目序号位以品牌红 `AmNowPlayingEqualizerBars` 替代并高亮歌名，与专辑详情页一致） + `data/recommendations/DailyRecommendationCloudSync.kt`（含 `SharedPrefsDailyRecommendationPendingSyncStore` 离线待补报队列）、`DailyRecommendationsData.kt`（每日推荐多端同步、每日常规发现召回与系统歌单隔离）& `DailyRecommendationSnapshotExporter.kt`（`Dispatchers.IO` 流式导出无凭据/无 URL `.json.gz` 推荐诊断快照：全服范围按 1000 条 keyset 分页并按 ID 区间批量读取艺人/流派关系，128 KB 缓冲 + `Deflater.BEST_SPEED`，设置页每 5000 首刷新进度）、`UiSettingsViewModel.kt`、`downloads/DownloadsViewModel.kt`、`lyrics/LyricsViewModel.kt`（在播/缓冲即自动经 `LyricsRepository` 预加载歌词，默认 200ms 快速切歌去抖、打开歌词面板 0ms 即刻唤醒且与手动刷新解耦零重复请求）& `lyrics/AppExternalLyricsSource.kt`（应用级 Hilt 桥接 `:core:lyrics` → `:core:playback` `ExternalLyricsSource`，保持两核心模块 0 交叉依赖）、`playlists/PlaylistEditor*.kt`、`settings/BackupViewModel.kt`、`data/AppUiPreferences.kt`（持久化专辑/艺人/本地目录/单曲排序、`library_album_view_mode` 网格/列表视图及含 `DOWNLOADS`「已下载与缓存」的可编辑 `library_category_order` 与隐藏集合，旧数据自动前置补全）、`data/CustomFontManager.kt`、`data/CustomAvatarManager.kt`、`data/CustomArtworkManager.kt`。
- **核心页面**：
  - `ListenNowScreen.kt`（`ListenNowPinnedTopBar` + 独立 `topBarBackdrop` `AmPinnedGlassTopBar` 渐进模糊、首页栏目顺序固定为「为你精选 → 最近播放 → 最近添加 → 常听精选 → 收藏 → 随机漫游」、`MochiPullRefresh` 共享 `MochiOverscrollEffect`、横滑 `LazyRow` 独立 `mochiContainedScroll` 隔离不触返回并由 `HomeCarouselCardLayoutMetrics` 锁定像素级行高与 `LineHeightStyle.Mode.Tight` 对齐消除中英混排高度跳动、`HeroAlbumCard` 硬件圆角裁切 + `0.5x` 离屏缓存底部高斯模糊条〔`MochiSmoothGradient` S 曲线遮罩〕、外层包裹锚点触发器排序保证长按按压缩放与 `FRAMED_SQUARE` 悬浮预览无缝交接〔弹出/收起期平滑过渡竖幅模糊与编辑文字并在停稳态呈现与其他专辑一致的干净方形封面与页脚，点击预览卡以 `10dp` 圆角直交 `AlbumZoomTransitionHost`〕、提升高频图标与延迟 `boundsInRoot()`、底栏复点回顶/刷新）、`LibraryScreen.kt` & `LibrarySubPageScaffold.kt` + `LibrarySubPages.kt` + `LibraryAlbumBrowseSection.kt`（独立资料库子页与共用 `LibrarySubPageScaffold`、顶栏渐进模糊与单 Pass 滚动、`onDrawOverlay` 仅专辑缩放期启用、直连轻量 `libraryCounts`、「我的收藏」三分类 `WeiloMochiSegmentedControl`〔单曲/专辑/艺人〕与全应用 Mochi 星标 `WeiloMochiIcons.star` 统一收藏图标、全局 `ProvideMochiOverscroll`、`26dp` 分类编辑卡常驻挂载 `mochiReorderable(enabled = editMode)` + 逐行独立 `mochiListDivider` + `.clipToBounds().layout` 槽位揭示与 `MochiCheckCircle`、下载入口 `MochiBadge` 计数、硬件圆角行裁切 + 提升图标、`MochiIndexBar`）、`LibrarySongsScreen.kt`（Paging 3 + `MochiIndexBar` 400k 级 SQLite 偏移秒跳 + 硬件圆角占位行 + 品牌红 `WeiloMochiButton`）、`ui/local/LocalFolderBrowserScreen.kt` & `LocalTechFilterBar.kt`（面包屑横滑 `mochiContainedScroll` + `mochiScrollFadeMask(20dp)`、规格筛选活跃计数 `MochiBadge` 与曲目长按菜单）、`SearchScreen.kt`（直连 `libraryGenres`、`WeiloMochiSegmentedControl`、`MochiSkeleton` 骨架屏与硬件圆角卡片）。
  - `DetailCornerGlassControls.kt`（顶栏与角部玻璃按钮按实际采样背景极性切换自适应 Glasmio `faceRecipe`，并联动 `MiniPlayerBar`/`UnifiedMiniPlayerHost`/`LiquidSlidingLens` 统一消除跨明暗极性泛白；底层玻璃轮廓与高光以连续 `lightSurfaceWeight` 插值消除跳变，配合各页及弹层转场中 `freezeRecording` 在缩放/推入/菜单收起期间保留冻结背景帧消除退场跳闪）、`AlbumDetailScreen.kt`（`AlbumZoomTransition` 拖退期间动态门控越界回弹、`Text(minFontScale = 0.85f)` 标题自适应、`MochiButtonGroup` 播放操作、`MochiSkeleton` 加载占位、`AlbumDescriptionBlock` `MochiSmoothGradient.horizontal` 渐隐、硬件圆角封面/按钮/行、5 态曲目区与 `TrackSwipeActionRow.kt`）、`ArtistDetailScreen.kt`（`Text(minFontScale = 0.85f)`、`MochiSmoothGradient.vertical` 112dp/220dp 沉浸融合渐变、液态玻璃三键与最新发行卡长按）、`PlaylistDetailScreen.kt`（`MochiButtonGroup`、`MochiSkeleton`、可写歌单接入右侧单向 `MochiSwipeRow` 左滑移除并直连 `PlaylistEditor` 本地/在线歌单移除同步）、`ServerManagementSheet.kt` & `AddServerScreen.kt` & `OnboardingServerScreen.kt` & `ui/server/ServerEndpointsEditor.kt` & `ui/server/QuickSourceSwitcher.kt` & `ui/server/QuickRoutePickerOverlay.kt`（硬件圆角分组卡与胶囊、多备用线路 `MochiReorder` 拖拽排优先级、`WeiloMochiDialog(holdToConfirm = true)` 危险确认、切服/切线灵动岛播报、`ServerHttpToggleRow` 无行级阴影框；`QuickSourceSwitcherOverlay`/`QuickRoutePickerOverlay`/`AddSourceChooserOverlay` 全面迁移至 Mochi `MochiAnchoredMenuOverlay` `Cover` 齐边防误触模式）、`SettingsCenterSheet.kt`（硬件圆角顶壳 + `ProvideWeiloMochiBackdrop(settingsMenuBackdrop)` + `SettingsPopoverBackdropTracker` 按需录制消除空载开销、顶部下拉关闭与底部弹性回弹分级协同、微缩主题卡接入 `ThemeMiniatureBitmapCache` 错峰预渲染与点击 `triggerWeiloThemeChange` 指尖四态揭开、全仓开关行 `indication = null` 仅由 `WeiloMochiSwitch` 响应按压无整行方形阴影框；内置 `IosParallaxNavHost` 承载二级子页 `SettingsSubPage.HIFI_DSP`）& `ui/settings/`（`AudioSettingsSections.kt` & `HifiDspSettingsPage.kt`〔Mochi 风格 DSP & EQ 二级设置页，含 RBJ 双二阶交互式 PEQ 频响曲线、一键归平、Direct 旁路、`mochiContainedScroll` 滑块隔离与实时液态玻璃 `AudiophileTermPopoverButton` 音频术语浮窗（严格保持 `MochiOpenMode.Detach` + `liquidCover = false` 不遮挡 `ⓘ` 按钮）〕、`SettingsValueControls.kt`〔统一 `WeiloMochiListSliderRow` 与复位操作〕、`CustomFontSettingsSection.kt`〔仅预览区局部挂载 `LocalMochiFontCrossfade`〕、`SettingsCacheQuotaBlock`〔`MochiCounterText` 滚动字节读数 + `MochiLinearGauge` 配额条〕/`SettingsBackupSection`/`LauncherIconSwitcher`〔四款图标包默认 `8MAN-W2` `.Launcher8ManW2` + `.Launcher8ManN`/`.Launcher8ManW`/`.Launcher8Man`，2×2 `WeiloMochiSelectFrame` 选择器与跨版本别名收敛防双图标〕）、`ui/downloads/DownloadsScreen.kt`（右侧单向 `MochiSwipeRow` 左滑删除、`WeiloMochiDownloadButton`、`MochiLinearGauge` 流缓存配额条、`WeiloMochiChipGroup` 内含 `mochiContainedScroll` + 边缘渐隐、开关行无阴影框）、`OpenSourceLicensesScreen.kt`、`AppleMusicContextMenus.kt`（`showAlbumMenu` 在 `ListenNowScreen`/`LibraryScreen`/`LibraryAlbumBrowseSection`/`LibrarySubPages`/`ArtistDetailScreen`/`SearchScreen` 全部专辑卡与行长按经 `AlbumTileBoundsRef.currentUnclippedBoundsInRoot()` 传递精确无裁切方形封面坐标接入悬浮预览卡，保留 `AlbumDetailScreen` 及行尾 `...` 按钮 Cover 模式）、`ui/playlists/PlaylistEditorDialog.kt`、`ui/common/HorizontalSwipeLock.kt`（`TrackSwipeActionRow` 与 `NowPlayingQueueSwipe` 共用横滑手势锁与 post-slop 位移核算）、`ui/common/AmTrackMoreButton.kt`、`ui/common/CustomArtworkComponents.kt`。
- **播放页 (`ui/player/`)**：`PlayerSheetScaffold.kt`（保留 `MiniPlayerSheetState` 专属果冻手势）、`NowPlayingGlassOverlayHost.kt`（`NowPlayingAnchoredGlassOverlay` 指针屏障在亚 `touchSlop` 阶段不抢占 `PointerEventPass.Main` 确保子内容纵向滚动 100% 响应，配合 `NowPlayingSheetPullToDismissConnection` 仅于顶部下拉越界或拖动手柄时触发收起并阻断向播放页透传，采用 `highlight = null` + `LiquidGlassOutlineCache` 连续 Fresnel 镜面描边消除停稳边缘闪烁，支持点击空白或系统返回关闭）、`NowPlayingFullScreen.kt`（外层通过 `resolveNowPlayingLiquidGlassEnvironment` 锁定暗色 `LocalLiquidGlassEnvironment` 光学极性并挂载 `ProvideWeiloMochiBackdrop(nowPlayingMenuBackdrop)`，结合 `NowPlayingSubViewArtworkMorph.kt` 在竖屏歌词/队列收放期经 `0.00005f` 亚像素（`<0.07px`）绘制期原子交接〔`isAnimating` 挂载包络 + `hideArtworkForSubViewMorphProvider` 零重组切换〕、G2 `MochiRoundedRectangle` 裁切/描边与 `(w/qW, h/qH)` 轮廓量化补偿、前置 `computeControlsChromeAlpha`〔`coverProgress=0.92f` 提前达 `1.0f` 释放离屏 FBO〕、`CoverArtTier.ORIGINAL` 同步升级及连续环境光晕/`AmGaussianShadowPainter` 解析式高斯投影，彻底消除收起末帧封面/圆角/阴影闪动）& `NowPlayingActionHolders.kt`（`@Stable` 分组操作回调）、`NowPlayingDetailPanelHost.kt` & `NowPlayingGoToSheet.kt`（迁移至 Mochi `MochiAnchoredMenuOverlay` `Cover` 防误触模式）、`NowPlayingControlsView.kt`（切歌标题/歌手与音质徽标 `MochiBlurCrossfade`、`NowPlayingIcons.Lossless`/`DolbyAtmosWordmark` Apple Music 无损三波纹与完整杜比全景声矢量字标〔与专辑详情页及音频质量弹窗共用〕、`NowPlayingTimestampRow` 常规 1 Hz 播放走静态等宽 `Text` 仅拖拽进度条时切换 `MochiCounterText` 滚动数字、收藏 `mochiBounce`，并以纯色高对比环境染色 `resolveNowPlayingVibrantColors` 提亮歌手/时间戳/音量图标，0 `backdrop` 泄漏）& `AudioQualityDialog.kt` & `SignalPathState.kt`（Mochi 暗玻璃重构，顶部 5 阶段信号流总览条「音源→解码→DSP→输出→设备」+ 分段状态胶囊，展示 USB DAC 实测支持采样率/位深、HAL Bit-Perfect 支持、实际协商/硬件输出格式与 DoP 回退原因）、`NowPlayingCompactHeader.kt`（歌词/队列紧凑顶栏圆形按钮绑定 `NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE` 防浅色主题静态泛白）、`NowPlayingQueueView.kt`（顶部循环胶囊 `MochiMorphIcon`、拖拽排序期锁定越界回弹、以局部 `mochiScrollFadeMask(listState, 28.dp)` 替代全视口 `DstIn` 大幅降 FBO 带宽、硬件圆角行）+ `NowPlayingQueueSwipe.kt`、`PlayerMediaInfo*.kt` & `PlayerSourceProbeViewModel.kt`、`PlayerExtrasSheet.kt`（`MochiStepper` 语速调节 + 紧凑 3 行 `MochiWheelPicker` 定时关闭滚轮，与信号路径/HiFi DSP 面板共用外层顶部越界下拉收起协同）& `HifiDspSheet.kt`（Mochi 暗玻璃共享 DSP/PEQ 面板，含 RBJ 频响曲线、`WeiloMochiListSliderRow`、`WeiloMochiHoldButton` 长按归平与 `mochiContainedScroll` 防滑块冲突）。
- **生态与隔离**：`widget/AmGlanceWidget.kt` & `widget/GlanceWidgetSync.kt`（应用级低功耗同步，仅订阅不含 `positionMs` 的播放切片并 `distinctUntilChanged`）、`shortcuts/AmAppShortcuts.kt`、`backup/BackupManager.kt` & `BackupTransfer.kt`（SAF 备份 v4：含各服 90 天本地听歌行为与全量永久 `DISLIKE`、按 `serverId` 与规范化 `(url|username)` 跨设备重绑、16 MB 上限、完整兼容 v1–v3 与 v2 降级剥离；设置页同期提供 `.json.gz` 推荐诊断快照 SAF 导出）、`app/src/debug/.../debug/`（`DebugPerfHudOverlay`、`MotionLab*`）与 `app/src/release/.../debug/` 空桩、`app/src/main/baseline-prof.txt`。

### 3.13 `:benchmark`
- `BenchmarkMockSubsonicServer.kt`（回环本地 WAV/歌词/队列夹具）、`BenchmarkJourneys.kt`（`benchmarkRelease` 严格 4 终态播放页测量旅程：展开→歌词→队列→收起，以及 Profile 非严格路径）、`BenchmarkJourneyContractTest.kt`（空数据必报缺失步骤契约测试）、`BaselineProfileGenerator.kt`、`StartupAndMotionBenchmark.kt`。

---

## 4. 六条核心端到端数据流

1. **认证、TOFU、多备用容灾与统一 4 并发预算**：`OnboardingServerScreen` / `AddServerScreen` → `SubsonicUrlNormalizer` 保留子路径 → `TofuTlsManager` 主备全链路指纹钉扎 → `getOpenSubsonicExtensions` 探活 → 动态盐/API Key + AES-GCM 持久化 → `ServerEndpointResolver` 按序主备容灾；全链路 REST/封面/流/下载/歌词经 `SubsonicRequestBudget` 跨主备线路共享按服 **4 并发**与 `HttpRetryAfter` 退避。
2. **Room v13 SSOT + 单服可控全库后台同步 + 400k 曲库抗竞争架构**：UI 仅观察 Room `Flow`/`PagingData`，`DatabaseModule` 启用 `PRAGMA busy_timeout = 10000`；资料库根页、`ALL_ALBUMS` 与搜索页消费轻量 `COUNT(*)` `libraryCounts` 与 `libraryGenres` 彻底解耦重型 `libraryOverview`，「单曲」页走 Paging 3 `pagedAllSongs`（200 轨有界播放窗口），艺人页走索引 `UNION` 子查询；在线服默认开启 `backgroundCatalogSyncEnabled`（可按服独立关闭并随 `BackupManager` 备份恢复），激活 2s 后由 `CatalogFullSyncRunner` 以 `BACKGROUND` 低优先级先专辑（`getAlbumList2` 500 条/页，完成后 `realAlbumCount` 展示准确总数）后单曲（`search3` 空查询 500 条/页 + 首页回退 `getRandomSongs` 落标完成）串行分页同步（350ms 温和节流 + 429 `retryAfterMs` 退避 + `remote_keys` 断点续传 + 重复页/循环边界防死循环守卫）；全 9 路目录写入统一 `catalogGeneration` 栅栏且摘要 upsert 保留详情字段与收藏态；详情加载由 `DetailRefreshEngine` 统一驱动（读库前同步 `markLoading`、常规走一次直读 DAO、`force=true` 强制重试跳过读库与锁阻塞直发网络），拉取自动归一缺失/不一致 `song.albumId` 与 `album.id` 并在空轨或错误 70 时回退 `getMusicDirectory`（含 1 层多碟子目录有界递归），空轨远程专辑绝不跳过校验且不误删既有缓存；持久已同步曲库索引与「其他缓存」彻底解耦，仅显式「重建当前服务器曲库索引」时按服安全重索引；在线搜索融合仅走索引 FTS4（远端优先 + 本地补充，离线/超时无感回退 FTS4+LIKE）；封面经 Hilt `@Singleton` `CoverArtworkCache` 按 `(serverId, albumId)` 及归一化标签复用，列表四档缩略图与详情/播放页原图档（`CoverArtTier.ORIGINAL`，`3072px` 上限）缓存隔离。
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
4. **歌词自动预加载、负缓存与 120Hz 渲染**：`LyricsViewModel` 在歌曲起播或缓冲时即经 `LyricsRepository` 自动预加载当前曲目歌词（即使未展开歌词页且关闭锁屏/状态栏歌词，内置 200ms 快速切歌去抖、点开歌词页 0ms 即刻唤醒并与手动重试解耦零重复请求；冷启动暂停态维持 `CACHE_ONLY`）；`@IntoSet` 多源回退落库并维护缺失负缓存；UI 由稳定 `PositionProvider` 驱动，`LookaheadScope` 波浪弹簧 + 96 槽景深模糊 + 底部左右对称翻译/发音浮层按钮与双 5s 自动隐藏联动；M4A 原文件探测延迟至打开音频质量弹窗按需触发并 LRU 缓存。
5. **分体底栏 4 态搜索 + 果冻单容器转场 + 统一 Liquid Glass**：
   - **搜索 4 态**：常规态 `[主页|资料库][🔍]` ↔ 搜索浏览态 `[回原Tab圆钮][搜索框]`（MiniPlayer 原位不动、恒定 `7dp` 间距、不强弹键盘）↔ 输入态 `[搜索框][✕]`（隐藏左圆钮与 MiniPlayer，layout phase `offset` 零重组跟随键盘）↔ 收键盘活跃态 `[回原Tab圆钮][搜索框][✕]`（恢复 MiniPlayer）；点 `✕` 回浏览态，点左圆钮回上一主标签。
   - **MiniPlayer ↔ 播放页**：单一 `MiniPlayerSheetState` + `MiniPlayerMorphEngine` 驱动非对称果冻形变与硬件圆角裁切下的自然比例严格等比飞行封面（`scaleX == scaleY`，全程零拉伸、收缩/拖拽原子交接零重影）；`finalizeCollapseHandoff` 同帧原子切换零双层叠暗。
   - **Liquid Glass 分层隔离**：Layer 0、5 处门控真 `5.dp` 吸顶栏、详情页与全屏播放页各自维护独立 `LiquidBackdrop`，配合 Glasmio 双射线折射/面矩阵、尺寸钳位与 per-backdrop identity token 嵌套防递归守卫保证形变与吸顶滚动全程通透零闪烁。
6. **每日推荐与服务器多端同步（`DailyRecommendationRanker` + `DailyRecommendationCloudSync`）**：
   - **纯函数排序与永久 `DISLIKE`**：`:core:recommendations` 的 `DailyRecommendationRanker` + `DailyRecommendationWeights`（算法版本 3）综合全量听歌事件（含池外 `signalSongs`）、收藏/歌单、以及服务器 `songs.playedAtEpochMs` / `userRating` 信号（以 `max()` 去重融合），输出确定性按日分道榜单；永久 `DISLIKE` 不受 90 天窗口裁剪限制，始终硬过滤。
   - **分道与多样性**：24 首按「前 6 首探索 + 熟悉/邻近交替」排列（熟悉 10 / 邻近 8 / 探索 6）。探索只取无正向艺人亲和、非收藏艺人、非服务器相似曲的新艺人，同一流派最多 2 首、同一艺人 1 首；邻近取与流派或艺人有交集的非熟悉曲，熟悉位不足时由邻近曲补位。每日同一主艺人最多 2 首、同专辑最多 2 首、同流派最多 6 首（仅小曲库无法凑满时逐级放宽）；近 7 天同一艺人曝光越多，非熟悉曲扣分越多（第 6 首起扣满）。
   - **风格学习**：正负证据按艺人/流派先相减再饱和。点踩、秒切（`EARLY_SKIP`）、中途放弃与短试听（`QUALIFIED` 收听 < 45 s 且 < 全曲 35%）对「无流派且无年份 / 古典 / 原声·动漫·游戏」三个类别及主艺人累积负分，类别只记负分不加正分；对已喜欢过的歌这些信号视为听腻，不扣风格分而让该曲休息 21 天，未喜欢过的歌被切后 90 天内不再推荐。流派亲和度按曲库占比做专属度折减（占比 ≤ 12% 不折减，下限 0.35）；非熟悉曲按推断语言加减分（日语 −0.06、拉丁字母 +0.01）。
   - **版本过滤与冷却**：Remix/Mix、Live/现场与 Live 专辑、Instrumental/Inst./伴奏/Karaoke/Off Vocal、Voice-over/旁白/Interview、Demo、Orchestra(l) Version 在未被收藏、加入歌单或正向收听时剔除。历史快照保留 45 天；自建歌单曲 30 天内曝光过即硬排除；其他新曲 30 天冷却、歌单外熟悉曲 7 天冷却，冷却后第 31–45 天（熟悉曲第 8–22 天）线性恢复，小曲库非冷却候选不足时按距今最久回退补齐。`ADD_TO_PLAYLIST` 事件权重 2.5（半衰期 60 天）。
   - **本地候选召回**：`DailyRecommendationsData.readRankingInput` 先取 `DailyRecommendationStore.readInput()` 的信号曲目与 256 首游标抽样，再按 `TargetedRecallPlanner` 种子调用 `readTargetedCandidates`：每位种子艺人读 4 个窗口 × 6 首、每个种子流派（含全部大小写拼写）读 12 个窗口 × 4 首，窗口起点按 `song_artist_cross_ref` / `song_genre_cross_ref` 的 rowid 区间定位，走 `(serverId, artistId)` / `(serverId, genreName)` 索引并遵守全服/文件夹/本地根范围；同时读取近 7 天曝光曲元数据用于艺人轮换、按候选流派统计全服占比用于专属度折减。
   - **服务器信号刷新与乐观更新**：`LibraryRepository.refreshRecommendationServerSignals` 按 **6 小时节流**拉取远端近期播放、常听与高评分信号入库；`ScrobbleRecommendationSync` / `RecommendationListenTracker` 在播放达标后落库并经 `scrobble` ACK 乐观更新 `songs.playedAtEpochMs` 与播放次数。
   - **04:00 本地跨日与稳定缓存**：逻辑日统一由 `:core:model` `DailyRecommendationRollover` 按设备本地墙上时间 **04:00**（`00:00–03:59` 归属前一日，DST 安全）切分，全链路（`DailyRecommendationsViewModel` 04:00 定时器、`DailyRecommendationsData`、`DailyRecommendationStore`、`DailyRecommendationRanker`）共享同一口径；当日当前版本有效快照落盘 Room 后，冷启动、前后台切换与服务端能力探活均直接复用缓存零重建，直至用户手动刷新或次日 04:00 跨日。
   - **多端云同步、离线待补报队列与系统歌单严格隐私锁**：`DailyRecommendationCloudSync` 在 OpenSubsonic 侧维护两条受隔离的系统歌单——**`WeiloX·每日推荐`** 采用先生成者发布、后进入端采纳同级或更高算法版本、并发写后读回按 **`alg` 优先 → `ord` 更高 → `at` 更早 → `gen` 字典序**幂等收敛的策略（永不降级采纳旧版 `alg`）；在线 `UPGRADE`/`REPAIR` 与常规构建均直接推云（与发现召回开关解耦），离线或瞬态失败的 dislike IDs 与按 `(serverId, day)` 仅保留末次的待发布记录落盘至 `SharedPrefsDailyRecommendationPendingSyncStore`，下次联网优先补报（仅当远端 `alg` 更高或同 `alg` 且 `ord` 不低于本地待补报时才采纳远端并过滤本地 dislike 合并，隐私拒绝绝不入重试队列）。**`WeiloX·不推荐`** 与本地永久 `DISLIKE` 集合双向同步。两条系统歌单全程受严格隐私锁约束：列表匹配与 `getPlaylist` 读回均拒绝任何公开歌单（`!isPublic`），`DefaultSubsonicApiClient.createPlaylist(playlistId)` 覆写前校验非公开并附带 `public=false`，写后若检测到 `public=true` 立即在 `NonCancellable` 中尝试调用 `updatePlaylist(public=false)` 锁回私有并抛 `PlaylistPrivacyException`，全部 `updatePlaylist` 显式传入 `isPublic=false`。两条系统歌单在资料库/歌单列表与搜索 UI 中全程隔离隐藏，且每日推荐额外融合每日常规发现召回保证冷启动与老用户均有新鲜度。

---

## 5. 核心动效参数、Motion Lab 与 120Hz/低发热红线

### 5.1 现行核心物理与几何参数

| 组件 / Token | 关键参数 | 用途 |
| :--- | :--- | :--- |
| `AmShapesAndSpacing` | `tabBarHeight = 54dp`, `miniPlayerHeight = 44dp`, `gap = 7dp`, 滚缩态 `44dp` 齐高 | 分体底栏与 MiniPlayer 几何 |
| `DOCK_SEARCH_MORPH` / `AUX_CIRCLE` | `ζ=0.85, k=340` / `ζ=0.88, k=420` | 底栏搜索框展开收拢与左圆钮/`✕` 显现 |
| `AmMiniPlayerChromeState` | 收起 X 先 `0.72/0.42s` → `+60ms` Y+X `0.76/0.49s`；展开 Y 先 `0.72/0.35s` → `+60ms` X+Y `0.72/0.42s` | MiniPlayer 常规 ↔ 滚动内联双通道形变 |
| `MiniPlayerExpand` / `Collapse` / `QuickSettle` | 拖拽释放 `0.88/92`（快滑至 `148`）/ `0.88/280`；程序化点开/返回 `1.2x`（`k'=1.44k`） | MiniPlayer ↔ 全屏播放页速度自适应果冻形变 |
| `TabLensSpring` / `DOCK_PRESS_RELEASE` | `0.80/140` / 临界阻尼 `1.0/220` | 底栏折射滑块与按压释放防二次反弹 |
| `PagePushSpring` / `Pop` | `0.98/310` / Pop `0.98x ≈ 304` | iOS 视差页面推入返回 |
| `JellyZoomTransitionMath` | Open `1.20/759` / Close `1.20/327` / Fling `0.95/160` | 专辑卡片共享封面缩放与甩动回弹 |
| `LyricsSpringPlacement` | `0.90/165` + `+50ms`/行（上限 400ms） | 逐行歌词渐近弹簧与波浪级联 |
| **慢放公式 (`JellyTimeScale`)** | $k' = \max(k \cdot f^2,\ 0.5)$，阻尼比 $\zeta$ 恒定 | Motion Lab `0.25x / 0.5x / 1.0x` 保形慢放 |

- **Motion Lab**：安装 Debug APK 后点击顶部性能 HUD 的 **`LAB`** 进入 7 个隔离场景（1–6 动效实时调参 + 第 7 场景「组件一致性对照页」，含纯 `Canvas` 校准底图、4 组正式组件并排对照、第 5 组 Mochi iOS 26 开关/按钮/玻璃样品及 4 组开关）；Release 源集提供空桩，R8 Full Mode 0 字节残留。
- **Android 15/16/17 & ColorOS 适配**：`HighRefreshRate.kt` 前台锁最高刷新率、`onStop()` 释放刷新率并清空图片内存缓存；`PromotedOngoingCompat` 适配 Android 16+ 实况通知；`ColorOsLyricInfoFormatter` + `MediaMetadata["lyricInfo"]` 驱动 ColorOS 15–17 流体云展开卡片原生时间轴歌词（0 后台轮询）；可选「锁屏歌词」在锁屏亮屏播放时通过 `LockscreenLyricsTimeline` 事件驱动在系统锁屏媒体卡片副标题显示实时歌词并在解锁/息屏自动恢复歌手名；`StatusBarLyricsBridge` 保留 Lyricon/SuperLyric/LyricGetter/非 ColorOS Flyme 兼容（默认关闭 0 IPC）；`ColorOsKeepAliveHelper` 跳转电池白名单。

### 5.2 120Hz 零掉帧与低发热红线（不可违背）

1. **零高频顶层重组、零 `composed{}` 热点修饰符与零滚动期坐标树遍历**：播放毫秒进度、弹簧值、亮度自适应与 IME 高度等高频变化一律经稳定 lambda（`() -> Float` / `() -> Int`）延迟到 `graphicsLayer` / `offset { }` / `drawBehind` 阶段读取；滚动列表卡片使用 `Modifier.Node`（`albumZoomSourceArtwork`、`LiquidMenuAnchorTrigger`）零空闲 `graphicsLayer` 与合并语义 + `BasicText`，仅缓存 `LayoutCoordinates` 引用并按需在点击/长按/激活转场时延迟计算 `boundsInRoot()`。
2. **单 Pass 录制、共享 `0.5x` 融合玻璃带与硬件解析圆角**：Layer 0 `FreezableLayerBackdropNode` 单 Pass 录制回放并保持 `scale = 1.0f` 静止；底栏三胶囊共用 `LocalSharedBlurredBackdrop` 单条 `0.5x` 离屏模糊+4 槽融合折射带（离屏层 4→1），由 Layer-0 活跃门控在静置/仅 Layer-1 动画时跳过重烘焙；形变锁定静止尺寸纯靠 GPU `layerBlock` / `offset` 驱动；`LiquidGlassOutlineCache` 缓存描边轮廓与渐变画刷，外阴影走单 Pass 解析式 `erfc()` AGSL 着色器，卡片/胶囊裁切统一采用硬件 `RoundedCornerShape`/`CircleShape` + `drawRoundRect`（禁止帧内分配 G2 Path）。
3. **重型底栏跨 IME 常驻挂载、纵向门控与遮挡停采**：`AmSplitGlassBottomDock` 在键盘弹起期间保持挂载，仅靠布局偏移与透明度切换；`browseNestedScrollConnection` 仅对纵向滚动触发底栏亮度采样门控（横滑零回读），全屏播放页遮挡后经 `canSampleBackdrop` 暂停背景采样。
4. **单 Pass GPU 模糊、零 SQLite 嵌套循环与时钟门控**：统一复用 `rememberQuantizedBlurEffectPool()`，退场归零 `renderEffect = null`；AGSL 流体背景与歌词绘制时钟在不可见/暂停/被遮挡时立刻停转；Room 大库估算与清理禁止相关嵌套 `EXISTS`（统一走线性 `WITH` CTE + 单飞合并），后台同步串行温和节流并防重复页死循环，大型列表 `StateFlow` 离页即清缓存防常驻堆膨胀。
5. **不降级玻璃白闪**：形变与转场期间保持连续液态玻璃，依靠安全钳位与递归守卫防崩溃。
6. **APK 体积与并发预算**：Release `arm64-v8a` 预算 `< 30 MB`（含 FFmpeg `.so` 与 Baseline Profile，独立可选解码器另计）；单服跨通道网络并发严格 **`<= 4`**（`SubsonicRequestBudget`）。

---

## 6. 常用构建、测试、无头模拟器与发布一键命令

```bash
# 1. 模块边界硬校验 + 全模块 JVM 单元测试（聚合 verifyModuleBoundaries 与全部 17 个测试模块）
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
  :core:playback:dependencies :core:lyrics:dependencies :core:local-scanner:dependencies \
  :core:subsonic:dependencies :core:database:dependencies \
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
| 跨 Android 模块共享协程限定符 / 作用域 | `:core:common` | 0 Compose / 0 Room / 0 Media3 / 0 OkHttp，按需供 Android 模块依赖 |
| 纯后台/扫描/解析/音频/同步引擎 | 对应 0-Compose 模块（`:core:subsonic`/`database`/`playback`/`lyrics`/`local-scanner`） | **严格 0 Compose 依赖**，在线同步并发 `<= 4`，本地与在线严格隔离 |
| 跨页通用组件 / 图标 / 主题 | `:core:designsystem-am` | 不引入业务页或 Room/Playback 依赖 |
| 页面组装 / 路由 / ViewModel / 系统入口 | `:app`（薄壳） | 单文件目标 300–500 行，新状态域建独立 State Holder / ViewModel，不往大文件堆砌 |

### 7.2 高频扩展要点
- **新增 OpenSubsonic 接口**：`dto/SubsonicDtos.kt`（字段全给默认值）→ `SubsonicMappers.kt` → `SubsonicApiClient.kt` → `DefaultSubsonicApiClient.kt`（走 `httpExecutor.execute` 自动继承动态盐与容灾）→ `MockWebServer` JVM 单测。
- **新增 Room Schema 迁移**：Entity/DAO 必须含 `serverId` → 升版本号 → `DatabaseMigrations.kt` 写显式 SQL 迁移（禁破坏性迁移）→ `clearServerData()` 同步清理 → 导出并核对 `schemas/*.json`。
- **新增 `@IntoSet` 歌词源**：在 `:core:lyrics/provider/` 实现 `LyricsProvider` 并在 `LyricsModule.kt` 用 `@IntoSet` 绑定，外部在线源须受用户开关门控。
- **新增状态栏歌词 Sink**：在 `:core:playback/lyrics/StatusBarLyricsSinks.kt` 实现 `StatusBarLyricsSink`，所有系统 IPC 包裹 `runCatching` 并保持默认关闭 0 IPC。
- **新增 Jelly + LiquidGlass 浮层动效**：实现 Layer-0 `JellyOverlayTransition`（输出几何帧 + `glassOpticsWeight` / `backdropBlurFraction`）并通过 `CompositionLocal` 或参数插槽注入，统一消费 `LocalJellyTimeScale` 与 `rememberReducedMotion()`，复用 `rememberQuantizedBlurEffectPool()`。
- **交付闭环**：纯 JVM 单测全绿 → 架构边界与 `lintVitalRelease` 通过 → 本地编译 `arm64-v8a` APK → 性能/功耗/0 崩溃验收 → 同步本文档 → 默认仅推送 `origin/main`（仅用户明确要求时手动触发 GitHub Release）。
