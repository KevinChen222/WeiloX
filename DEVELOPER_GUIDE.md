# WeiloX（原 AmPlayer for Navidrome）— 完整架构与开发指南

> 本文档面向所有参与或接手 **WeiloX**（源自 Meilox，曾用名 AmPlayer for Navidrome）的开发者与 AI 工程代理。通读本文一次即可完整掌握项目定位与分发/合规边界、自有视觉/动效体系与视频逐帧对齐规范、工具链锁定策略、15 模块依赖边界、全量源码地图、5 条核心端到端数据流、动效系统与 Motion Lab、Android 15/16 & OPPO ColorOS 专项适配、测试与基准流水线、新增功能（New Feature）架构落地规范与高频扩展 Cookbook，以及后续专项攻关路线图与待办计划表（TODO）。

---

## 1. 项目定位、分发策略与第三方合规边界

### 1.1 项目定位与自有视觉/动效体系

**WeiloX**（源自 Meilox，曾用名 AmPlayer）是一款原生 Android 平台的 **Navidrome / OpenSubsonic** 与本地无损音乐客户端，面向高刷新率（120Hz LTPO）与离线优先（Offline-First）的日常主力听歌体验：

- **统一品牌与网络标识（升级兼容性保护）**：产品正式名称为 **WeiloX**；全链路网络请求（OpenSubsonic REST API、Coil 3 封面拉取、Media3 音频流、离线下载与外部歌词源）统一上报请求头 `User-Agent: WeiloX/<versionName> (Android)`、`X-Client: WeiloX` 以及 OpenSubsonic 客户端标识参数 `c=WeiloX`。为保证既有用户的平滑覆盖升级与本地缓存/曲库数据零损耗，刻意保留现有 Android `applicationId`、Kotlin 包名（`com.amplayer.navidrome.*`）、约定插件前缀（`amplayer.*`）与 Room 数据库文件名。
- **自有视觉与动效体系（视频逐帧驱动，不设第三方视觉标杆）**：WeiloX 已沉淀出成熟、模块化、高可扩展且易于调整的自有视觉与动效底座（涵盖 `:core:jelly`、`:core:liquidglass`、`:core:liquidmenu`、`:core:designsystem-am`、`:core:miniplayer`、`:core:contextmenu` 与 `:core:lyrics-ui`），**不再将任何第三方应用或项目作为视觉或动效标杆**。全量基于 100% Jetpack Compose + Material 3 独立实现，底层仅按需复用 Apache-2.0 技术库——连续 G2 圆角（`Kyant0/Capsule`）与实时光学液态玻璃折射透镜（独立收口于 `:core:liquidglass` 模块私有封装 `kyant0:backdrop:1.0.6`，API 29–32 半透明静态磨砂优雅回退；已彻底移除死依赖 `dev.chrisbanes.haze`），内建方向性触控高光与四通道形变物理、AGSL 流体封面背景、60fps 零重组逐字动态歌词、双通道重叠弹簧 MiniPlayer 形变、单封面连续转场（MiniPlayer ↔ 播放页、Controls ↔ Lyrics/Queue）、3 三角 Hermite 样条切歌、可逆 Play/Pause 形变与无涟漪整行按压高光。**一切视觉、交互、动效存在困惑或细节未明确之处，均须以用户提供的参考视频逐帧分析为准；若用户尚未提供参考视频，必须先主动向用户索要短参考视频（通常约十余秒，逐帧分析开销可控且能保证还原精度）再动手设计与实现。**
- **数据与离线优先**：Room v4 作为单一可信源（SSOT），结合 Paging 3 (`RemoteMediator`) 与 FTS4 本地全文检索；双层存储严格隔离「边听边存 `SimpleCache`」与「永久离线文件」；支持多文件夹本地无损曲库（`:core:local-scanner`）与 `serverId` 隔离的设备本地歌单兜底。
- **音频引擎**：独立前景 `MediaLibraryService`（AndroidX Media3 ExoPlayer + MediaSession），严格与 UI/Compose 解耦，支持 Gapless、ReplayGain、Crossfade、倍速变调、均衡器、睡眠定时器、`.cue` 虚拟分轨切片与 APE 播放、断网 Scrobble/星标补发与 Android Auto。
- **极致克制与可维护性**：严禁巨石文件，按领域拆分为 15 个 Gradle 模块（含 Layer-0 零域依赖果冻物理/散开动画底座 `:core:jelly`、独立底层液态玻璃光学物理引擎 `:core:liquidglass`、独立可复用液态玻璃菜单动效与交互引擎 `:core:liquidmenu`、三大核心交互模块 `:core:miniplayer` / `:core:contextmenu` / `:core:lyrics-ui`，以及 0 Compose 依赖的 `:core:playback`、`:core:lyrics` 与 `:core:local-scanner` 引擎模块）与独立小包；Debug 观测工具（性能 HUD、操作与崩溃日志、Motion Lab、LeakCanary）通过源集隔离与 R8 Full Mode 在 Release 构建中实现 **0 字节残留**。

### 1.2 开源许可与第三方依赖矩阵

**开源分发策略**：**WeiloX** 采用 **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** 正式开源发布，官方代码仓库位于 **https://github.com/KevinChen222/WeiloX**（默认分支 `main`；项目灵感源自 MeiloX，定位为个人兴趣驱动的娱乐向开源作品 `for fun`）。仓库根目录提供 `LICENSE`、`NOTICE.md` 与 `README.md`，并在应用内通过 `AboutLibraries` 完整披露运行时依赖许可；内置 FFmpeg 8.1.2 音频回退解码动态库采用 `LGPL-2.1-or-later` 并随仓附带完整对应源码与构建脚本。所有直接集成的第三方运行期 Maven 依赖均采用宽松或兼容许可（Apache-2.0 / CC0-1.0 / LGPL-2.1 等），并在 `NOTICE.md` 与 `AboutLibraries` 中持续完整追踪：

| 依赖类别 | 代表库 / 构件 | 协议 | 用途与追踪状态 |
| :--- | :--- | :--- | :--- |
| Kotlin / KotlinX | Kotlin Stdlib、`coroutines`、`serialization`、`collections-immutable` | Apache-2.0 | 协程、零反射序列化、Compose 不可变集合 |
| AndroidX & Media3 | Compose、Room、Paging 3、DataStore、WorkManager、Glance、Media3、Macrobenchmark、ProfileInstaller | Apache-2.0 | UI、持久化、后台播放、小组件、性能基准 |
| 网络与图片 | OkHttp 5、Okio、Retrofit、Ktor、Coil 3 | Apache-2.0 | 共享连接池、OpenSubsonic 请求、去盐封面加载 |
| 视觉与歌词 | `kyant0:capsule`、`kyant0:backdrop`（严格封装于 `:core:liquidglass`）、`accompanist-lyrics-core/ui` | Apache-2.0 | G2 超椭圆、API 33+ 实时光学折射透镜（API 29–32 静态透明回退）、歌词模型基础（死依赖 `haze` 已全仓库移除） |
| 依赖注入与诊断 | Dagger Hilt、`AboutLibraries`、`LeakCanary`（仅 Debug） | Apache-2.0 | 编译期 DI、运行时依赖致谢、Debug 泄漏检测 |
| 可选状态栏歌词协议 | Lyricon、Lyric-Getter / SuperLyricApi | Apache-2.0 / LGPL-2.1 | 默认关闭（0 IPC），用户显式开启时广播 |
| 外部歌词源 | `amll-dev/amll-ttml-db` | CC0-1.0 | **仅运行时按需联网拉取**，绝不打包进 APK 或提交到仓库 |
| 单测框架 | JUnit 4（仅 `testImplementation`） | EPL-1.0 | 仅参与本地 JVM 测试，不进入交付产物 |

### 1.3 视频逐帧驱动规范与净室独立实现原则

AmPlayer 的视觉与动效体系已独立成熟，项目以**用户提供的参考视频逐帧分析**作为视觉、交互与动效细节的唯一权威依据，不再依赖任何第三方项目作为视觉标杆；同时严格执行以下净室工程纪律，以保护未来任意分发路线（商业闭源或开源）的知识产权清晰度：

1. **视觉与动效以参考视频逐帧分析为准（无视频先索要）**：一切视觉样式、交互手感、转场节奏或动效曲线存在困惑或细节未明确之处，均须基于用户提供的参考视频进行逐帧拆解对齐。如果某个需求、界面或动效用户尚未提供参考视频，**必须先主动向用户索要参考视频，再动手设计与实现**（不得自行臆测或照搬第三方项目）；此类参考视频通常较短（约十余秒），逐帧分析开销可控且能准确保证还原精度。
2. **净室独立 Kotlin/Compose 实现（Clean-Room Implementation）**：在复用宽松许可技术库（如 `Kyant0/Capsule`、`kyant0:backdrop`）或参考公开技术方案（如 Apache-2.0 开源组件 `NEORUAA/Glasmio` 及社区工程文章）的架构与算法思路时，全部功能均在 AmPlayer 内部采用独立 Kotlin / Compose 代码原创编写，不直接复制外部项目的强传染性（GPL/AGPL）或非商业限制（CC BY-NC-SA）源码与私有资产，确保未来商业闭源与开源双路径均无协议负担。
3. **零逆向原则**：不反编译或逆向闭源商业应用；仅依据用户提供的参考视频、公开产品体验、公开技术文章及宽松协议开源组件进行独立实现。
4. **外部歌词与数据资产运行时隔离**：外部歌词库（如 `amll-dev/amll-ttml-db`、`LRCLIB`）仅在用户显式启用后于运行时按需联网请求，绝不打包进 APK 或提交至版本库。
5. **依赖与归属持续可追溯**：所有新增或变更的第三方依赖、开源库声明及引用说明均需同步维护于 `NOTICE.md`，并通过 `AboutLibraries` 在应用内如实披露。

---

## 2. 开发环境、锁定版本与避坑清单

### 2.1 锁定工具链与核心版本（详见 `gradle/libs.versions.toml`）

| 组件 | 锁定版本 | 关键说明 |
| :--- | :--- | :--- |
| **JDK** | **JDK 17** (`/usr/lib/jvm/java-17-openjdk-amd64`) | 与 AGP 8.13.2 及本地 `build-logic` `JvmTarget.JVM_17` 严格一致 |
| **Android SDK** | `compileSdk = 36` / `targetSdk = 35` / `minSdk = 29` | 覆盖 Android 10–16，兼容 Android 16 API 36 编译期符号 |
| **AGP** | `8.13.2` | 稳定支持 R8 Full Mode 与 Baseline Profile 编译 |
| **Kotlin / KSP** | Kotlin `2.3.21` / KSP `2.3.14` | K2 编译器 + Compose Compiler 插件（Strong Skipping 默认开启） |
| **Compose BOM** | `2026.05.01` (Compose `1.11.2`) | 与 AGP 8.13.2 / compileSdk 36 兼容的最新稳定线 |
| **Media3** | `1.11.1` | `exoplayer`、`session`、`datasource-okhttp`、`database`、`common` |
| **Room / Paging 3** | Room `2.8.5` / Paging `3.4.2` | 开启 `exportSchema = true`（`core/database/schemas/`） |
| **OkHttp / Coil 3** | OkHttp `5.3.2` / Coil `3.5.0` | 共享连接池与去盐图片缓存 |
| **Hilt** | `2.58` (`androidx.hilt` `1.3.0`) | AGP 8.x 最新兼容版（配合强制对齐 `kotlin-metadata-jvm`） |
| **视觉与歌词库** | Capsule `2.1.3` / Backdrop `1.0.6`（私有封装于 `:core:liquidglass`）/ Lyrics `0.5.1 & 1.0.19` | 与 `compileSdk 36` + AGP 8.13.2 全量验证无冲突；死依赖 `dev.chrisbanes.haze` 已全仓库彻底移除 |
| **Glance / Benchmark** | Glance `1.2.0` / Benchmark `1.5.0` / ProfileInstaller `1.4.1` | 2×2 & 4×2 桌面小组件 + 稳定版 `BaselineProfileRule` |

### 2.2 关键避坑清单（接手必读）

1. **为何暂不升级到 `compileSdk 37` / AGP 9.x 依赖线**：
   - `coil3 >= 3.6.0`、`kyant0:backdrop >= 2.x`、`accompanist-lyrics-ui >= 2.0.0-rc.4` 要求 `compileSdk 37` + AGP `9.1.0`；`hilt >= 2.59` 要求 AGP `9.0+`。在未整体迁移至 AGP 9 + SDK 37 前，**切勿单独 bump 上述版本号**。
   - 历史遗留依赖 `dev.chrisbanes.haze` 已确认 0 真实调用并从全仓库（`libs.versions.toml`、`NOTICE.md`、`baseline-prof.txt` 与全部模块源码）彻底移除；`kyant0:backdrop:1.0.6` 严格收口为 `:core:liquidglass` 的 `implementation` 私有实现细节，下游模块严禁直接引入或导入 `com.kyant.backdrop.*`。
2. **Hilt `2.58` + Kotlin `2.3.21` 的 `kotlin-metadata-jvm` 对齐**：
   - `build-logic/convention/src/main/kotlin/AndroidHiltConventionPlugin.kt` 显式向 `ksp` 添加 `kotlin-metadata-jvm:2.3.21`，并在所有 `configurations` 上执行 `resolutionStrategy.force("org.jetbrains.kotlin:kotlin-metadata-jvm:$kotlinVersion")`，避免 Hilt javac 聚合阶段因读取高版本 Kotlin 元数据报错。
3. **共享 NTFS / 挂载目录执行 Gradle**：
   - 若项目位于无 Unix 可执行位的挂载目录（`<project-root>`），执行构建建议使用 **`bash ./gradlew ...`** 并显式导出 `JAVA_HOME` 与 `ANDROID_HOME`：
     ```bash
     JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
     ANDROID_HOME=/path/to/android-sdk \
     bash ./gradlew ... --no-daemon
     ```
4. **ADB 多设备隔离铁律**：
   - 宿主机可能同时挂载无线调试物理手机，**严禁执行裸 `adb` 命令**！所有模拟器操作必须显式携带 `-s emulator-5554`（或脚本环境变量 `ADB_SERIAL=emulator-5554`）。
5. **敏感信息零入库**：
   - 严禁将任何真实服务器密码、API Key 或私有内网/Tailscale IP 写入代码、测试、脚本或文档。配置示例统一使用 `https://music.example.com`、`http://10.0.2.2:4533` 与 `<password>` 占位。
6. **全局构建开关（`gradle.properties`）**：
   - 已启用 `android.enableR8.fullMode=true`、`android.nonTransitiveRClass=true`、`org.gradle.parallel=true`、`org.gradle.caching=true`；因 AGP 8.13 + AboutLibraries/Hilt 兼容考虑，`org.gradle.configuration-cache=false`。
7. **文档同步铁律（含 `pi-web` 协作产出）**：
   - 每次功能、动效、UI 或架构更新后（**无论是主代理亲自开发还是委派 `pi-web` 开发的内容**），必须同步更新 `DEVELOPER_GUIDE.md` 中对应的模块说明、组件行为、物理参数与测试记录，确保开发指南始终与当前代码实现保持一致。
8. **先本地编译 → SFTP 投递手机 → 再 GitHub 构建发布的标准交付铁律**：
   - 每次更新交付必须严格遵循 **「先本地编译 → SFTP 投递至手机 → 再推送并手动触发 GitHub Actions 构建与发布 Release」** 的顺序：
     1. 先在本地完成编译（`assembleDebug` + `assembleRelease` + `lintVitalRelease`），将 `arm64-v8a` 的 **Debug 包**（`app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`）与带版本号的 **Release 包**（`WeiloX-v<versionName>-arm64-v8a-release.apk`）复制并覆盖投递到本地 SFTP 手机同步导出目录 `<apk-export-dir>`（**不投递**仅用于 PC 模拟器的 `x86_64` 包），确保手机实机可第一时间拿到最新包：
        ```bash
        cp -f app/build/outputs/apk/debug/app-arm64-v8a-debug.apk <apk-export-dir>/app-arm64-v8a-debug.apk
        cp -f app/build/outputs/apk/release/app-arm64-v8a-release.apk <apk-export-dir>/WeiloX-v<versionName>-arm64-v8a-release.apk
        ```
     2. 本地编译、核验与 SFTP 投递完成后，再将代码与更新后的 `DEVELOPER_GUIDE.md` 推送至 `origin/main`，并手动触发 GitHub Actions `Build APK`（`workflow_dispatch`）构建并发布 GitHub Release。
9. **虚拟机（模拟器）测试精简验收铁律**：
   - 以后**虚拟机（Android 模拟器）测试依然要做**（默认后台 `-no-window` 无头模式运行，不弹出桌面窗口打扰用户），主要聚焦安装后的界面流畅性与核心功能可用性验证：安装 APK 并启动应用，验证**主页流畅滑动、新增核心功能生效、全程无闪退/ANR**即视为通过（逻辑正确性由全模块纯 JVM 单元测试覆盖，深度视觉与触感体验留待真机实测）。
10. **视觉与动效视频逐帧对齐铁律（无视频先索要）**：
    - AmPlayer 自有的视觉与动效体系已成熟、高可扩展且易于修改，**不再将任何第三方应用或项目作为视觉/动效标杆**。
    - **一切视觉、交互、动效存在困惑或细节未明确之处，均须以用户提供的参考视频逐帧分析为准**，严禁自行臆测或照搬第三方项目。
    - **如果某个需求、界面或动效用户尚未提供参考视频，必须先主动向用户索要参考视频，再动手设计与实现**；此类参考视频通常较短（约十余秒），逐帧分析开销可控且能保证还原精度。
11. **版本号每次更新自动递增 +0.01 铁律**：
    - 每次功能、修复、动效或 UI 更新构建交付时，必须自动将 `app/build.gradle.kts` 中的 `versionName` 递增 **`+0.01`**（固定两位小数格式 `X.YY`，如 `1.01` → … → `1.17` → `1.18`），并同步将 `versionCode` 递增 **`+1`**，同时在 `DEVELOPER_GUIDE.md` 中同步更新当前版本号（当前版本：**`1.18`**，`versionCode = 19`）。
12. **开源仓库、GitHub Actions 仅手动构建与 Release 带版本号规范铁律**：
    - 官方开源仓库为 **https://github.com/KevinChen222/WeiloX**（`origin` 远端，主分支 `main`）；推送前须确认未引入敏感密钥或构建产物（历史内部规划文档与重复图标压缩包由 `.gitignore` 排除）。
    - CI 构建工作流位于 `.github/workflows/android-build.yml`（工作流名 `Build APK`），**触发器必须严格仅保留 `workflow_dispatch`（手动构建）**，**严禁**添加 `push`、`pull_request` 或 `schedule` 等在每次 commit/提交后自动触发构建的配置；若后续修改模块列表、JDK/SDK 版本或签名逻辑，须同步维护该工作流与 `README.md` 中的手动构建说明。
    - **GitHub Release 仅发布带版本号的 Release APK**：构建工作流自动从 `app/build.gradle.kts` 解析 `versionName` 并将产物重命名为 `WeiloX-v<versionName>-<abi>-release.apk`（如 `WeiloX-v1.18-arm64-v8a-release.apk`、`WeiloX-v1.18-x86_64-release.apk`）；发布到 GitHub Release (`v<versionName>`) 时**严格仅展示 Release 版本 APK 与对应 `SHA256SUMS.txt`**，绝不混入 Debug 包。
13. **`pi-web` 子代理协作与可视化浏览器对话铁律**：
    - **`pi-web` 视作与 swarm 成员同等重要的子代理**：凡通过 `pi-web` 开发或修改的功能，主代理须像自己开发的一样逐项基于源码与测试核验，并**完整同步写入 `DEVELOPER_GUIDE.md`**。
    - **固定通过内置浏览器操作功能打开指定链接对话**：统一在 `http://127.0.0.1:30141/?cwd=%2Fhome%2Fkevin-chen%2Fpi-cwd%2F20261013` 发起与推进 `pi-web` 对话，方便用户实时在浏览器侧查看协作全过程。
    - **明文授权子代理 + 默认配置**：每次在 `pi-web` 发起对话时，须在提示词中**明文告知允许其使用子代理**，并始终保持 `pi-web` 自身的**默认模型与默认思考度**（不额外覆盖模型或思考强度），同时明确划定与主代理互不重叠的文件边界以避免写冲突。

---

## 3. 15 模块全景依赖图与严格架构边界

### 3.1 模块依赖拓扑

```mermaid
flowchart TD
    APP[":app (Application Shell, UI, Widgets, Shortcuts, Backup, Debug Lab)"]
    BENCH[":benchmark (Macrobenchmark & BaselineProfile, com.android.test)"]

    MINI[":core:miniplayer (MiniPlayerBar, MiniPlayerMorphEngine, MiniPlayerSheetState, UnifiedMiniPlayerHost)"]
    CTX[":core:contextmenu (WeiloX Context Menu Thin Adapter over :core:liquidmenu, Quick Strip, Unified Pill)"]
    LM[":core:liquidmenu (Standalone Liquid Menu Engine, Trigger Bloom, Droplet Morph, Sliding Pill, Panel Flex)"]
    LYRUI[":core:lyrics-ui (Dynamic Lyrics UI, 60Hz/120Hz Physics, Share Card, AutoHide & NowPlayingLyricsSlot)"]
    DS[":core:designsystem-am (Theme, BottomChrome, Fluid AGSL, Coil 3, AmMotion, AmJellyPhysics Facade)"]
    LG[":core:liquidglass (Pure Liquid Glass Optics, QuantizedBlurEffectPool, Tuning, Touch Physics, Buttons & Sliding Lens)"]
    JLY[":core:jelly (Layer-0 Pure Jelly Physics, JellyTimeScale, Overshoot/RubberBand, JellyBloomMath)"]
    LS[":core:local-scanner (Pure 0-Compose Multi-Folder Scan, 4-Way Parallel Parse, Poweramp Rules, CUE/M3U)"]
    LYR[":core:lyrics (Pure 0-Compose Parsers, @IntoSet Providers, Room Cache, Prefs)"]
    PB[":core:playback (Pure 0-Compose Media3 Service, Cache, Offline, Sync, Scrobble, CUE/APE, DSP, Auto)"]
    DB[":core:database (Room v4 SSOT, Paging 3, FTS4, Device-Local Playlists, Migrations)"]
    SUB[":core:subsonic (OpenSubsonic REST, Auth, TOFU TLS, <=4 Sync Cap, WeiloX Headers)"]
    MDL[":core:model (Pure Kotlin JVM Domain Models, 0 Android Deps)"]

    BENCH -. "self-instrumenting targetProjectPath" .-> APP

    APP --> MINI
    APP --> CTX
    APP --> LYRUI
    APP --> DS
    APP --> LS
    APP --> LYR
    APP --> PB
    APP --> DB
    APP --> SUB
    APP --> MDL

    MINI --> DS
    CTX --> LM
    CTX --> DS

    LM --> LG

    LYRUI --> DS
    LYRUI --> MDL

    DS --> LG
    DS --> SUB
    DS --> MDL

    LG --> JLY

    LS --> DB
    LS --> LYR
    LS --> MDL

    LYR --> DB
    LYR --> SUB
    LYR --> MDL

    PB --> DB
    PB --> SUB
    PB --> MDL

    DB --> SUB
    DB --> MDL

    SUB --> MDL
```

### 3.2 模块职责与硬性边界矩阵

| 模块 | 约定插件 | 直接依赖模块 | 严格边界约束 |
| :--- | :--- | :--- | :--- |
| `:core:model` | `amplayer.jvm.library` | 无 | **纯 Kotlin JVM 模块，0 Android 依赖**；所有数据模型被 `compose_stability_config.conf` 标记为 Compose Stable |
| `:core:jelly` | `amplayer.android.library`, `amplayer.android.library.compose` | 无 | **Layer-0 独立纯果冻物理与弹性散开动效底座**（与 `:core:model` 同层，位于 `:core:liquidglass` 下层）：**0 `:core:designsystem-am` / `:core:model` / `:core:subsonic` / Hilt / Material 3 / Coil / `kyant.backdrop` 依赖**；唯一收口 `JellyTimeScale`（`k' = k * f²` 慢放数学）、`JellyPhysics`（非线性曲线、橡皮筋阻尼、越界分解、120Hz 谐振仿真）与 `JellyBloomMath`（锚点果冻弹性散开/收拢帧内核，天然支持与 `:core:liquidglass` 光学联动） |
| `:core:subsonic` | `amplayer.android.library`, `amplayer.android.hilt` | `api(:core:model)` | 专注 OpenSubsonic 协议、动态鉴权、TOFU TLS、双链路容灾与共享/流媒体 OkHttpClient（统一上报 `User-Agent: WeiloX/<versionName> (Android)`、`X-Client: WeiloX` 与 `c=WeiloX`）；全局在线 Navidrome/OpenSubsonic 同步在途并发严格限流 **`<= 4`**（独立于本地扫描并发）；支持歌单新建私有默认（`public=false`）、只读/他人/智能歌单过滤与 API Key `tokenInfo` 归属校验；不碰 UI 与数据库 |
| `:core:database` | `amplayer.android.library`, `amplayer.android.hilt`, `androidx.room` | `api(:core:model)`, `api(:core:subsonic)` | 唯一本地 SSOT（Room v4）；所有实体按 `serverId` 隔离，禁用 `fallbackToDestructiveMigration()`；内置 `serverId` 隔离的设备本地歌单兜底（Subsonic 错误码 `50` / HTTP `403` 自动降级，远端刷新与本地重扫均持久保留）与持久化优先的 `pending_scrobbles` 队列 |
| `:core:playback` | `amplayer.android.library`, `amplayer.android.hilt` | `api(:core:model)`, `api(:core:database)`, `impl(:core:subsonic)` | **严格 0 Compose 依赖**（已通过 `releaseRuntimeClasspath` 依赖树验证）；独立前后台音频、`.cue` Media3 切片/APE 播放与下载同步后端；具备可靠 Scrobble / Now Playing 追踪（起播/恢复即刻上报 `submission=false`、单调累计真实听歌时长排除暂停/缓冲/Seek、支持单曲循环、持久化优先 `pending_scrobbles` + WorkManager 补发，日志标签 `WeiloXScrobble`） |
| `:core:lyrics` | `amplayer.android.library`, `amplayer.android.hilt`, `kotlin.serialization` | `api(:core:model)`, `impl(:core:subsonic)`, `impl(:core:database)` | **严格 0 Compose / 0 `:core:designsystem-am` 依赖**（镜像 `:core:playback`）；纯数据/多格式解析器/Hilt `@IntoSet` 多源链路/Room 缓存引擎 |
| `:core:local-scanner` | `amplayer.android.library`, `amplayer.android.hilt`, `kotlin.serialization` | `api(:core:model)`, `impl(:core:database)`, `impl(:core:lyrics)` | **严格 0 Compose / 0 `:core:designsystem-am` 依赖**（镜像 `:core:lyrics` / `:core:playback`）；专职本地多文件夹清单管理、4 路并行元数据解析与增量缓存复用、散落单曲归类与封面回退，以及 Poweramp 风格扫描器规则（多值 Chip 词边界分隔符、`UnSplit` 艺人白名单、非 Unicode 旧标签编码自动/手动切换、`.m3u` UTF-8 开关、`.cue` 虚拟分轨专辑）；与在线服务器逻辑严格隔离 |
| `:core:liquidglass` | `amplayer.android.library`, `amplayer.android.library.compose` | `api(:core:jelly)` | **独立底层液态玻璃光学与触控物理引擎**（位于 `:core:designsystem-am` 下层，直接复用 `:core:jelly` 的时间缩放与物理数学）：**0 `:core:designsystem-am` / `:core:model` / `:core:subsonic` / Hilt / Material 3 / Coil / Haze 依赖**；私有封装 `implementation(kyant0:backdrop:1.0.6)`，提供共享 `QuantizedBlurEffectPool`，全仓库下游模块 0 `com.kyant.backdrop.*` 泄漏；任意新动效/浮层模块仅依赖 `:core:liquidglass` 即可同时获得 **Jelly + LiquidGlass** 完整能力 |
| `:core:liquidmenu` | `amplayer.android.library`, `amplayer.android.library.compose` | `api(:core:liquidglass)`（透传 `:core:jelly`） | **独立可复用液态玻璃浮层菜单引擎**：仅依赖 `api(:core:liquidglass)`、Compose UI/Foundation/Animation 与 `kyant.capsule`；**0 `:core:designsystem-am` / `:core:model` / `:core:subsonic` / Hilt / Material 3 / Coil / `kyant.backdrop` 依赖**；收口按压泛光与拖拽直开/滑选触发器、多通道水滴形变、统一连续滑动胶囊与橡皮筋面板弹性形变/边缘高光，零全屏背景模糊/缩放/暗幕 |
| `:core:designsystem-am` | `amplayer.android.library`, `amplayer.android.library.compose`, `amplayer.android.hilt` | `api(:core:model)`, `api(:core:liquidglass)`（透传 `:core:jelly`）, `impl(:core:subsonic)` | WeiloX 自有视觉/动效原语、自定义字体主题（经 `AppleMusicTheme` 统一桥接 `LocalJellyTimeScale` 与 `LocalLiquidGlassEnvironment`）、拆分为 3 个高内聚文件的分体底栏（`AmBottomChrome.kt` / `AmBottomTabCapsule.kt` / `AmBottomChromeMath.kt`）、封面色占比 AGSL 流体渐变、Coil 3 封面管线与 `AmMotionConfig` / `AmJellyPhysics` 兼容门面 |
| `:core:miniplayer` | `amplayer.android.library`, `amplayer.android.library.compose` | `api(:core:designsystem-am)` | 独立迷你播放器与一体式单容器果冻形变模块；仅单向依赖 `:core:designsystem-am`（及透传 `:core:liquidglass` / `:core:jelly`），0 `kyant.backdrop`/Room/Subsonic/Playback/Hilt 依赖 |
| `:core:contextmenu` | `amplayer.android.library`, `amplayer.android.library.compose` | `api(:core:liquidmenu)`, `api(:core:designsystem-am)` | 面向 WeiloX 的薄适配层（基于 `:core:liquidmenu` 构建）；零全屏背景模糊/缩放/暗幕，提供 `244.dp` / `34.dp` 局部磨砂折射玻璃面板、顶栏三列快捷操作条、组间缩进细线与统一滑动胶囊，0 `kyant.backdrop`/Room/Subsonic/Playback/Lyrics/Hilt 依赖 |
| `:core:lyrics-ui` | `amplayer.android.library`, `amplayer.android.library.compose` | `api(:core:model)`, `impl(:core:designsystem-am)` | 独立动态歌词界面、60Hz/120Hz 物理、逐字绘制、分享卡片与播放页歌词槽位/双 5 秒焦点模式模块；0 `kyant.backdrop`/`haze`/`:core:lyrics`/Room/Subsonic/Playback/Hilt 依赖 |
| `:app` | `amplayer.android.application`, `amplayer.android.application.compose`, `amplayer.android.hilt`, `aboutlibraries` | 全部 13 个 `:core:*`（`:core:liquidglass`、`:core:jelly` 与 `:core:liquidmenu` 经 `:core:designsystem-am` / `:core:contextmenu` `api` 透传） | 薄壳组装、导航、ViewModel（含按路由隔离的 `RouteDetailStateCache`、全量 14 处歌单入口、本地文件夹/扫描规则 UI、AlbumDetailScreen 最多双曲风与参考图一致化排版及薄桥接 `LyricsViewModel`）、UI 页面、Glance Widget、App Shortcuts、SAF 备份与 Debug-only 工具 |
| `:benchmark` | `com.android.test`, `kotlin.android`, `androidx.baselineprofile` | `targetProjectPath = ":app"` | 自插桩 Macrobenchmark 与 Baseline Profile 生成器，不参与正式 APK 打包 |

### 3.3 `build-logic` 约定插件一览

位于 `build-logic/convention/src/main/kotlin/`，统一收口全仓库编译选项、SDK 版本、Compose 稳定配置与 Hilt 元数据对齐：

| 插件 ID | 实现类 | 作用 |
| :--- | :--- | :--- |
| `amplayer.android.application` | `AndroidApplicationConventionPlugin` | 配置 `compileSdk 36`、`minSdk 29`、`targetSdk 35`、Java/Kotlin 17 |
| `amplayer.android.application.compose` | `AndroidApplicationComposeConventionPlugin` | 启用 Compose、引入 Compose BOM、挂载 `compose_stability_config.conf` 与可选 `-PcomposeCompilerReports=true` |
| `amplayer.android.library` | `AndroidLibraryConventionPlugin` | 统一 Android Library 模块 SDK 与 Kotlin/Java 17 配置 |
| `amplayer.android.library.compose` | `AndroidLibraryComposeConventionPlugin` | 为 `:core:jelly` / `:core:liquidglass` / `:core:liquidmenu` / `:core:designsystem-am` / `:core:miniplayer` / `:core:contextmenu` / `:core:lyrics-ui` 启用统一 Compose 编译器配置 |
| `amplayer.android.hilt` | `AndroidHiltConventionPlugin` | 应用 KSP + Hilt 插件并强制对齐 `kotlin-metadata-jvm` 版本 |
| `amplayer.jvm.library` | `JvmLibraryConventionPlugin` | 纯 JVM 库配置（用于 `:core:model`） |

---

## 4. 逐模块源码导览（精确到子包与核心文件）

### 4.1 `:core:model`（`com.amplayer.navidrome.core.model`）

纯 Kotlin 领域值对象（6 个文件）：
- `ServerConfig.kt`：`ServerId`、`ServerConfig`、`AuthMode`（`MD5_SALT` / `API_KEY`）、`OpenSubsonicCapabilities`
- `MusicModels.kt`：`Song`、`Album`、`Artist`、`ArtistRef`、`Playlist`、`Genre`、`MusicFolder`
- `AlbumSortOrder.kt`：`LibraryAlbumSortOrder`、`ArtistAlbumSortOrder`（默认 `RELEASE_YEAR_DESC`）与 `AlbumSortComparators`（缺失/`<= 0` 年份恒排末尾，含 `sortName`/`title`/`id` 稳定次级排序）
- `AudioQuality.kt`：`AudioTranscodeProfile`、无损/转码档位与音质徽章模型
- `PlaybackModels.kt`：`RepeatMode`、`QueueItem`、`QueueSection`、`QueueSourceContext`、`QueueSourceType`、`ReplayGainMode`
- `LyricsModels.kt`：`LyricsTrack`、`LyricLine`、`LyricWord`、`VoiceAgent`、`LyricsSource`、`LyricsDisplayPreferences`

### 4.2 `:core:subsonic`（`com.amplayer.navidrome.core.subsonic`）

- **契约与异常处理**：`SubsonicApiClient.kt`（20+ OpenSubsonic 方法，含 `getLyricsBySongId` / `scrobble` / `search3` / `getAlbumList2` / `star` / `unstar` / `createPlaylist` / `updatePlaylist` / `tokenInfo`）、`CoverArtUrlProvider.kt`（`buildCoverArtUrl` / `buildStreamUrl` / `buildDownloadUrl`）、`ServerRepository.kt`、`ServerDraft.kt`、`SubsonicExceptions.kt`、`SubsonicUrlNormalizer.kt`
- **连接池、统一标识与并发限流**：`SharedOkHttpClient.kt`（`@SharedOkHttpClient` 常规 API/封面池）、`StreamingOkHttpClient.kt`（`@StreamingOkHttpClient` 复用同一 `ConnectionPool`/`Dispatcher`/TOFU 路由，但延长 `connectTimeout = 15s / readTimeout = 25s / writeTimeout = 30s` 应对 NAS 硬盘休眠唤醒）、`di/SubsonicModule.kt`；全链路（API / Coil / Media3 / 离线下载 / 歌词）统一注入 `User-Agent: WeiloX/<versionName> (Android)`、`X-Client: WeiloX` 与 OpenSubsonic 参数 `c=WeiloX`；全局在线 Navidrome / OpenSubsonic 同步请求在途并发严格上限 **`<= 4`**（独立于本地扫描器并发）
- **鉴权、歌单权限与安全存储**：`auth/SubsonicAuthGenerator.kt`（每请求动态随机盐 MD5 `t = md5(password + salt)` 或 OpenSubsonic `apiKey`，并支持 `tokenInfo` 归属用户校验用于判断歌单写权限）、`CredentialCipher.kt`（Android Keystore AES-GCM 加密凭据）、`storage/DataStoreServerRepository.kt` & `ServerBackupValidation.kt`（含 `exportBackupServers()` / `restoreBackupServers()`：严格校验备份服务器列表与凭据完整性，导出在线服配置及明文凭据并在恢复端用本地 Keystore 重新 AES-GCM 加密落盘，同时刷新端点缓存与 TOFU 证书钉扎）、`tls/TofuTlsManager.kt`（自签名证书首次信任 SHA-256 指纹钉扎）；歌单新建默认私有（`public=false`），自动过滤只读、他人拥有及智能歌单
- **网络与容灾**：`network/ServerEndpointResolver.kt`（主/备双 URL 探活与 LAN→WAN 自动故障转移）、`network/SubsonicHttpExecutor.kt`（支持 `formPost` 协商 POST + 旧服 GET 兼容）、`network/DefaultSubsonicApiClient.kt`（`getLyricsBySongId` 针对 `songLyrics` v2 自动附带 `enhanced=true`，并对已持久化旧能力配置执行每会话至多一次的 `getOpenSubsonicExtensions` 自动探活与回写）、`network/DefaultCoverArtUrlProvider.kt`、`SubsonicClientFactory.kt`
- **DTO 与映射**：`dto/SubsonicDtos.kt`、`dto/SubsonicMappers.kt`、`dto/SubsonicLyricsDtos.kt`、`dto/SubsonicLyricsMapper.kt`（支持 Navidrome 0.64.2 `songLyrics` v2 曲目级 `cueLine[]`/`agents[]`/`kind` 按 0-based `index` 关联、UTF-8 字节偏移空格还原、多声部主唱/和声/背景人声分离与旧行内 `words`/`syllables` 兼容）、`model/SubsonicModels.kt`、`model/SubsonicLyricsModels.kt`

### 4.3 `:core:database`（`com.amplayer.navidrome.core.database`）

- **数据库与迁移**：`AmPlayerDatabase.kt`（`version = 4`, `exportSchema = true`, 22 张表、12 个 DAO）、`migration/DatabaseMigrations.kt`（`MIGRATION_1_2`、`MIGRATION_2_3`、`MIGRATION_3_4`）、`schemas/.../1.json..4.json`
- **Schema 演进历史**：
  - **v1**：曲库元数据与关联表（`albums`, `songs`, `artists`, `playlists`, `genres`, `music_folders`, `album_list_entries`, `remote_keys`, 多对多 CrossRef 表）、3 张 FTS4 虚拟索引表（`albums_fts`, `songs_fts`, `artists_fts`）、`song_lyrics_cache`
  - **v2 (`MIGRATION_1_2`)**：新增 `playback_queue_state`、`playback_queue_items`、`listening_history`
  - **v3 (`MIGRATION_2_3`)**：为 `song_lyrics_cache` 增加 `userOffsetMs`（单曲用户时间偏移）与 `formatVersion`
  - **v4 (`MIGRATION_3_4`)**：新增 `offline_downloads`、`pending_scrobbles`、`pending_star_mutations`
- **核心仓储与查询**：
  - `dao/AlbumDao.kt` & `paging/AlbumReleaseYearRemoteMediator.kt`：提供 `pagingSourceByReleaseYearDesc/Asc` 与 `observeAlbumsByArtist`/`getAlbumsByArtist` 统一发行时间排序 SQL（`CASE WHEN year IS NULL OR year <= 0 THEN 1 ELSE 0 END ASC`，缺失或非正年份恒置末尾，与 `AlbumSortComparators` 一致）；在线服务器经独立 `RELEASE_YEAR_SYNC` 键按页同步 `albums` 而不污染 `album_list_entries`，本地目录模式直查 Room（不改数据库 Schema 版本）。
  - `repository/OfflineFirstLibraryRepository.kt`（配合 `paging/AlbumRemoteMediator.kt` 与 `paging/AlbumReleaseYearRemoteMediator.kt` 提供 `pagedAlbums(serverId, sortOrder, musicFolderId)` 与 `pagedAlbumsByReleaseYear(...)` 分页离线同步，`clearServerData` 原子清理所有表；支持按 `serverId` 隔离的**设备本地歌单**持久化——当远端返回 Subsonic 错误码 `50` 或 HTTP `403` 时自动降级写入本地歌单，并在远端刷新与本地重扫后保持不丢失）
  - `search/FtsQuerySanitizer.kt` & `search/SearchCoordinator.kt`（本地 FTS4 毫秒级检索 + 远端 `search3` 合并去重）
  - `repository/RoomPlaybackPersistenceRepository.kt`、`repository/RoomLyricsCacheRepository.kt`、`repository/RoomOfflineDownloadStore.kt`、`repository/RoomSyncMutationRepository.kt`（配合持久化优先 `pending_scrobbles` 保障断网/异常后 Scrobble 不丢失）

### 4.4 `:core:playback`（`com.amplayer.navidrome.core.playback`）

> 严格 **0 Compose 依赖**，可独立在纯服务进程生命周期内常驻。

- **服务与总控**：`PlaybackService.kt`（前景 `MediaLibraryService`）、`PlaybackEngine.kt`、`PlaybackPositionInterpolator.kt`（基于 `elapsedRealtimeNanos` 的单调锁相本地时钟插值器：在维持低功耗 `250ms` 引擎轮询的同时按倍速连续推进播放进度，抵抗 DMA 抖动零回跳、Seek/切歌瞬时对齐、暂停/缓冲零漂移，经 `PlaybackController.currentInterpolatedPositionMs()` 供动态歌词消费）、`DefaultPlaybackController.kt`、`PlaybackController.kt`、`PlaybackUiState.kt`、`PlaybackSettings.kt`、`DataStorePlaybackSettingsRepository.kt`、`di/PlaybackModule.kt`
- **音频流、CUE/APE 与缓存**：
  - `stream/SubsonicMediaSourceFactory.kt`（支持 `.cue` 虚拟分轨 Media3 区间切片 `ClippingConfiguration` 与 APE 无损音频解码播放）、`stream/DurationInjectingMediaSource.kt`（为转码流注入准确时长）、`stream/TranscodeOffsetSeekController.kt`（转码 `timeOffset` 拖动寻址）
  - `cache/AudioCacheKeyFactory.kt`、`cache/PlaybackStreamUri.kt`、`cache/SubsonicResolvingDataSourceFactory.kt`
  - `buffer/AmLoadControlFactory.kt`（严格 12 MB 音频缓冲上限与电台预取策略）
  - `network/NetworkStreamPolicy.kt`（Wi-Fi 与蜂窝移动网络默认统一采用 **`原画直出` (`ORIGINAL`)**，支持用户按需下调转码档位）、`network/NasResilientLoadErrorPolicy.kt`（`1s -> 2s -> 4s -> 8s` 4 次退避重试）
- **离线下载与双层缓存 (`download/`)**：`OfflineStorageDirs.kt`（隔离 `filesDir/offline_downloads/` 与 `cacheDir/audio_stream_cache/`）、`DynamicLruCacheEvictor.kt`、`StreamCacheController.kt`（配额 `0 / 512 / 2048 / 5120 / 10240 MB`）、`OfflineRangeDownloader.kt`（HTTP `Range` 断点续传 + `.part` 原子重命名）、`OfflineDownloadManager.kt`（最大并发 `2`、Wi-Fi 自动暂停/恢复、命中完整 `SimpleCache` 时零流量拷贝）、`UnifiedAudioDataSourceFactory.kt`
- **解码与音轨信息**：主播放器与交叉淡入副播放器共用 MediaCodec 优先、FFmpeg 音频 renderer 后备的顺序和 ReplayGain 管线。`PlaybackUiState.audioTelemetry` 按队列项与 Media3 period 传递主播放器的实际输入、解码器和 AudioTrack 输出。`media/probe` 独立解析选中音轨，ISO BMFF 的平均码率使用该轨 `stsz` / `stz2` 样本大小与 `stts` 时间表计算。
- **队列、交叉淡入与自动电台**：`queue/DualTierQueueManager.kt`（插播队列 + 常规队列双层结构）、`crossfade/CrossfadeEngine.kt` & `CrossfadePolicy.kt`（双 ExoPlayer 实例交叠渐入渐出）、`autoplay/AutoplayRadioController.kt`（`getSimilarSongs2` / `getRandomSongs` 无缝续播）
- **离线同步与可靠 Scrobble (`sync/`)**：`ScrobbleTracker.kt`（起播/恢复即刻上报 Now Playing `submission=false`；采用单调时钟累计真实播放时长，严格剔除暂停、缓冲与 Seek 跳过；完整支持单曲循环重播计数；达到提交阈值采用**持久化优先**写入 `pending_scrobbles` 再联网上报并经 WorkManager 兜底重试，统一日志标签 `WeiloXScrobble`）、`StarSyncManager.kt`（曲目/专辑/艺人本地乐观更新 + 离线入队）、`OfflineSyncWorker.kt`（WorkManager `NetworkType.CONNECTED` 联网按序批量补发并校对 `getStarred2`）
- **DSP 与定时器 (`dsp/`, `timer/`)**：`AmRenderersFactory.kt`、`ReplayGainAudioProcessor.kt`（真 PCM 响度归一化 + 防削波限幅）、`PlaybackSpeedConfig.kt`（`0.5x–2.0x` + 音高锁定）、`AudioEffectsManager.kt`（5 段均衡器 + 6 预设 + 外部音效器 `audioSessionId` 广播适配 Wavelet/Poweramp EQ）、`SleepTimerController.kt`（`15/30/45/60m` / 自定义 / 播完本首，最后 10s 对数曲线渐弱后暂停并恢复音量）
- **生态与系统兼容 (`auto/`, `lyrics/`, `compat/`, `media/`)**：`auto/AndroidAutoMediaTree.kt` & `AutoMediaItemBuilder.kt`、`lyrics/StatusBarLyricsBridge.kt` & `StatusBarLyricsSink.kt` & `StatusBarLyricsSinks.kt`、`compat/PromotedOngoingCompat.kt`、`media/MediaMetadataMapper.kt` & `media/WavEmbeddedArtworkExtractor.kt`（本地 `.wav` 媒体通知/锁屏封面 `id3 `/`ID3 ` `APIC`/`PIC` O(1) seek 回退）

### 4.4b `:core:jelly`（`com.amplayer.navidrome.core.jelly`）

> Layer-0 独立纯果冻物理与锚点弹性散开动效底座：**0** `:core:designsystem-am` / `:core:model` / `:core:subsonic` / Hilt / Material 3 / Coil / `kyant.backdrop` 依赖；位于 `:core:liquidglass` 下层并由其 `api` 导出，确保未来任意新动效或浮层模块仅依赖 `:core:jelly` + `:core:liquidglass` 即可无缝联动。

- `JellyTimeScale.kt`（全仓库唯一 `k' = k * f²` 慢放刚度缩放、时长缩放 `scaleDurationMs`、`clampDampingRatio` 与 `LocalJellyTimeScale`）
- `JellyPhysics.kt`（`JellySpringProfile`、`JellyOvershoot`、`JellyDeformation`、非线性曲线 `smoothstep`/`smootherstep`/`cubicBezier1D`/`quadraticBezier2D`、双曲橡皮筋阻尼 `rubberBand`、越界分解 `decomposeOvershoot`、边界体积守恒形变、通用弹簧预设含 `ElasticBloomOpenProfile`/`ElasticBloomCloseProfile` 与 120Hz 谐振仿真器）
- `JellyBloomTransition.kt`（Layer-0 领域无关浮层转场契约 `JellyOverlayTransition` / `JellyOverlayTransitionContext` / `JellyOverlayTransitionFrame`、锚点果冻弹性散开/收拢纯数学核 `JellyBloomMath.computeFrame`（中途反转 C0 零跳变连续）及开箱即用实现 `JellyBloomOverlayTransition`，同步输出非均匀弹性缩放、锚点回拉、内容显现窗口与 `glassOpticsWeight`/`backdropBlurFraction` 供 `:core:liquidglass` 实时联动）
- `JellyZoomTransitionMath.kt`（Layer-0 共享封面专辑缩放展开/回缩与 2D 封面区域跟手拖拽/甩动回弹纯数学内核：固化默认过阻尼弹簧 `OpenProfile(1.20f / 759f, visibilityThreshold = 0.0008f)`、`CloseProfile(1.20f / 327f, visibilityThreshold = 0.0004f)`、`FlingReturnOffsetProfile(0.95f / 160f, visibilityThreshold = 0.5f)`、`CancelReturnProfile(0.92f / 240f)`；容器宽与水平中心由 `p` 直接驱动、高度与垂直中心由 `normalHeightT = p * (0.58 + 0.42 * p)` 驱动，常规展开由 `normalHeightT` 对 `artworkRect` 与 `artworkCornerDp` 执行直接单调插值以保障上/下半屏及竖图卡片四边、宽高与中心严格单调零折返且中途反转 C0 连续；正常稳态关闭采用以 `artworkRect` 为核的同心壳收拢（`marginT = smoothstep(p) * p`，同心圆角防裁切，`cardBackgroundAlpha` 在外壳紧贴封面后于 `0.12..0.04` 柔和溶解）并经 `closingFromMidOpen` 保持中途返回 C0 连续性；详情正文在 `0.60..0.24` 淡出后再于 `0.20..0.02` 淡入竖卡 `FEATURED` 叠层 `sourceOverlayAlpha` 杜绝双文字重叠；支持 `closingFromScrolledHero` 滚动关闭交叉淡入淡出；收紧亚像素交接阈值 `HERO_HANDOFF_REVEAL_PROGRESS = 0.993f`、`SETTLED_HANDOFF_PROGRESS = 0.997f`、`CLOSE_SETTLE_PROGRESS = 0.00075f`、`CLOSE_SETTLE_OFFSET_PX = 0.75f`，配合 `VIEWPORT_CLIP_RELEASE_PROGRESS = 0.38f`、`MID_FLIGHT_CORNER_DP = 32f`、`resolveSourceViewportClipRect`、`JellyZoomFrame.viewportClipRect` 与 `LocalAlbumZoomTopOcclusionPx` 保障半出屏与顶栏下方卡片零挤压、末帧无跳变与松手 C0/C1 连续）
- **单元测试 (`src/test/`)**：29 项纯 JVM 单测（`JellyPhysicsAndBloomTest` + `JellyZoomTransitionMathTest`）

### 4.5 `:core:liquidglass`（`com.amplayer.navidrome.core.liquidglass`）

> 位于 `:core:designsystem-am` 下层、`:core:jelly` 上层的独立液态玻璃光学与触控物理引擎（`api(:core:jelly)`）：**0** `:core:designsystem-am` / `:core:model` / `:core:subsonic` / Hilt / Material 3 / Coil / Haze 依赖；私有封装 `implementation(kyant0:backdrop:1.0.6)`，下游全部模块零 `com.kyant.backdrop.*` 泄漏。

- **集中调参注册表 (`tuning/`)**：
  - `LiquidGlassTuning.kt`（`LiquidGlassTuning` / `LocalLiquidGlassTuning`、`LiquidPressHighlightTuning`（含全局校准缩放 `masterBrightnessScale = 0.45f` / `lensSheenBrightnessScale = 0.50f` 与克制平衡后的外光晕/按压提亮/指尖径向光池/方向高光边/双对比轮廓参数）、`LiquidOpticsPresets`（含 `surfaceDefault` / `buttonDefault` / `circleButtonDefault` / `onArtworkButton` / `dockCapsule` / `miniPlayerCapsule` / `contextMenuPanel`（`blurRadius = 9.dp`、`refractionHeight = 18.dp`、`refractionAmount = 34.dp`、`depthEffect = true`、`chromaticAberration = true`、`vibrancy = true`、`surfaceHighlightAlpha = 0.24f`）及默认开启的静息态纯遮罩门控 `gateDockRestingLens = true`）、`LiquidPhysicsDefaults`）
  - `BottomBarBlurDefaults.kt`（`0..32 dp` 钳位、默认 `10 dp`、`<= 0.5 dp` 安全归零跳过模糊与 `resolveTabLensBlurDp`）
- **环境、色板、档位与动态着色 (`tokens/`)**：
  - `LiquidGlassEnvironment.kt`（主题无关的 `LiquidGlassEnvironment` / `LocalLiquidGlassEnvironment`、`effectiveLiquidStiffness`（直接委托 `:core:jelly` 的 `JellyTimeScale`）、中立氛围色板 `LiquidGlassPalette` / `LocalLiquidGlassPalette` 与 `LocalBottomBarBlurRadiusDp`）
  - `LiquidGlassTier.kt`（保留 `ULTRA_LIQUID_GLASS` / `BALANCED_HAZE` / `FEATHER_STATIC` 枚举名以兼容设置/备份 JSON；单一统一 `resolveGlassEngine` 路由 API 33+ `LIQUID_GLASS_BACKDROP` 与 API 29–32 `FEATHER_STATIC`，已移除不可达 `HAZE_BLUR`）
  - `DynamicGlassTint.kt`（`GlassSurfaceRole`、`DynamicGlassTokens`、`DynamicGlassTint.resolve`，基于 `LiquidGlassPalette` 亮度与色相自适应校准填充透明度、双对比高光边与前景字色）
- **光学引擎、不透明句柄、背景亮度采样、共享 GPU 模糊池与安全守卫 (`optics/`)**：
  - `LiquidGlassSafety.kt`（`SafeLiquidGlassEffects`、`isLiquidGlassLensSupportedShape`、`computeSafeLiquidGlassEffects` 尺寸/SDF 折射钳位与 `LiquidBackdropRecordingGuard` `ThreadLocal` 防自递归采样守卫）
  - `LiquidBackdropHost.kt`（不透明 `@Stable class LiquidBackdrop` 封装 `LayerBackdrop`、`rememberLiquidBackdrop()`、`LocalLiquidBackdrop` 与 `Modifier.liquidGlassSource(backdrop)`）
  - `BackdropLuminanceSampler.kt`（低功耗事件驱动底栏亮度观察器 `rememberAdaptiveDockBackdropState` / `Modifier.dockBackdropProbeTarget` / `BackdropSamplingGate`：彻底取消周期轮询，滚动期间与静止空闲零采样，仅在滚动停止 `140ms`、首次布局落定、路由/Tab/模态/主题/收起态离散变更 `220ms` 及播放页关闭 `<= 0.02f` 后执行单次落定采样；32 桶 O(N) 直方图 `analyzeBackdropPixels` 结合 25% 下四分位亮度与饱和度加权，经 Schmitt 迟滞死区 `[0.50, 0.64]` 分类后，由统一 `760ms` `AdaptiveBackdropTransitionEasing`（`CubicBezierEasing(0.42f, 0.0f, 0.24f, 1.0f)`）同频驱动 `darknessFactor` 与 `smoothedBrightness`；API 33+ 直接下采样 Layer 0 `backdrop.raw.graphicsLayer` 杜绝自采样环路，API 29–32 采用后台 `HandlerThread` 异步 `PixelCopy` 回退）
  - `LiquidGlassLensPrimitive.kt`（全仓库唯一 `drawBackdrop` 底层原语 `Modifier.liquidBackdropSurface(...)`：统一整合 API 33+ 判定、递归守卫、安全钳位、`vibrancy/blur/lens`、`backdropAlpha` 复用 `ThreadLocal<Paint>` `saveLayer` 淡入淡出、`LiquidBackdropHighlight`/`Shadow`/`InnerShadow` 与 API 29–32 半透明回退）
  - `LiquidSlidingLens.kt`（统一滑动折射透镜原语 `Modifier.liquidSlidingLens(...)` 与共享 `DrawScope.drawLiquidSlidingLensOverlay`，内置 `TabBarDefault` 与 `ContextMenuDefault` 预设（`ContextMenuDefault` 采用克制的液态菜单拖拽滑选高光校准：`highlightWidthRest/ActiveDp = 0.90/1.55`、`highlightAlphaRest/Active = 0.40/0.72`、`highlightColorAlphaDark/Light = 0.68/0.76`、`highlightFalloff = 1.05`、`upperSheen` 深色 `0.16/0.32` & 浅色 `0.18/0.36`、叠加态 `BlendMode.Plus` `fingertipCore/Mid/Outer` 深色 `0.26/0.12/0.04` & 浅色 `0.30/0.14/0.05`、`rimWhiteTop` 深色 `0.42/0.74` & 浅色 `0.48/0.76`，在降低强光刺眼感的同时保留折射深度且不影响 `TabBarDefault`），支持 `DEFAULT_SLIDING_LENS_ENGAGE_BAND = 0.52f`、`resolveSlidingLensMode` / `computeSlidingLensActiveWeight` / `computeSlidingLensBackdropAlpha`（Hermite 平滑淡入淡出）/ `computeSlidingLensRestingMaskAlpha`（在 `externalRestingMask = true` 时保持底层静息遮罩于全半透明过渡期满透明度，顶层折射透镜内部 `backdropAlpha = 1f` 并通过外层 `GraphicsLayer.alpha` 原子单调淡出，彻底消除玻璃退回遮罩时的亮度下陷与闪跳）与 `resolveSlidingLensBlurDp`）
  - `QuantizedBlurEffectPool.kt`（共享 API 31+ 有界 LRU 单 Pass 量化硬件 `RenderEffect` 模糊缓存池、`quantizeBlurRadiusPx` 与自动释放 `rememberQuantizedBlurEffectPool()`，供 `:core:contextmenu` 与所有全屏/浮层过渡复用）
- **方向性触控物理与交互高光 (`physics/`)**：
  - `LiquidTouchMath.kt`（纯 Kotlin 0 Android 依赖的四通道数学引擎：`GestureResolution`、`LiquidPhysicsParams`、`LiquidDeformation`、`LiquidTouchMath`）
  - `LiquidButtonState.kt`（按密度缓存 `LiquidPhysicsParams` 消除逐帧分配的 `LiquidButtonState`、`rememberLiquidButtonState()`、`rememberReducedMotion()`）
  - `LiquidButtonGesture.kt`（`Modifier.liquidButtonGesture(...)`：纵向滚动让渡、单次单击防穿透、无障碍语义与内置 `CONFIRM`/`CONTEXT_CLICK` 触感回退）
  - `LiquidInteractiveHighlight.kt`（公开 `DrawScope.drawLiquidInteractiveHighlight` 与 `DrawScope.drawDualContrastGlassContour`：消费 `LiquidPressHighlightTuning`、复用 `ThreadLocal` 裁剪 `Path` 并按真实 `shape.createOutline(...)` 描边）
- **高层玻璃表面与交互按钮 (`components/`)**：
  - `LiquidGlassSurface.kt`（`Modifier.liquidGlassSurface(...)`、`Modifier.onArtworkGlassPill(...)`、`LiquidGlassSurfaceAppearance` / `resolveLiquidGlassSurfaceAppearance`）
  - `LiquidGlassButton.kt`（`LiquidGlassStyle`、`LiquidGlassButton`、`LiquidGlassCircleButton`（共享内部容器）与 `Modifier.liquidInteractiveGlass(...)`）
- **单元测试 (`src/test/`)**：44 项纯 JVM 单测（`BackdropLuminanceSamplerTest`、`DynamicGlassTintTest`、`LiquidGlassTierTest`、`BottomBarBlurDefaultsTest`、`LiquidGlassSafetyAndLensTest`、`QuantizedBlurEffectPoolTest`、`LiquidInteractivePhysicsTest`）

### 4.6 `:core:designsystem-am`（`com.amplayer.navidrome.core.designsystem`）

- **主题与色彩 (`theme/`, `motion/`)**：`AppleMusicTheme.kt`（支持可选 `customFontFamily: FontFamily? = null` 并导出 `LocalAmCustomFontFamily` / `AmTheme.customFontFamily`，同步透传至全部 11 级 `AmTypography` 与 15 级 Material 3 字体样式，并统一桥接 `LocalLiquidGlassEnvironment` 将主题色、`LocalAmMotionConfig.current.slowMotionFactor` 与 `AmHaptics.confirm` 注入 `:core:liquidglass`）、`AmThemeMode.kt`、`AmColors.kt`、`AmTypography.kt`（支持 `createAmTypography(fontFamily)`、`withFontFamily(...)` 与 `tabularNumbers` 等宽数字）、`AmShapesAndSpacing.kt`（基于 `Kyant0/Capsule` G2 连续超椭圆；1:1 像素校准纤薄底栏几何 `tabBarHeight = 54.dp`、`miniPlayerHeight = 44.dp`、`bottomChromeGap = 7.dp`）、`ArtworkPaletteExtractor.kt`（**双套独立取色与缓存体系**：① 专辑页专属 `AlbumBackdropPalette` 与独立缓存 `album:<coverArtId>`——**与明暗模式完全解耦**，采用封面外缘环带空间加权 + CIE L*a*b* 聚类锁定纯色底（纯白/抹茶绿/深色忠实还原不被中心图案污染），经中明度对比盲区避让保证 WCAG `>= 5.0:1` 并自动判定 `isLightBackdrop` 极性；② 播放页专属多色流体 `ArtworkPalette` 与独立缓存 `player:<coverArtId>:<light|dark|oled>`——响应 Light `T ∈ [30, 46.5]` / Dark `T ∈ [16.5, 33.5]`（WCAG `>= 5.2:1`） / OLED `T ∈ [6, 19]` 三档明度带，软拐点色度保持曲线（`knee = 26.0`, `0.94 / 0.42` 斜率；上限 Light `44` / Dark `46` / OLED `36`）兼顾高饱和封面鲜活色池与低饱和封面克制质感，并附带 `albumBackdrop` 快照与 `toLiquidGlassPalette()` 兼容投影）、`motion/AmMotion.kt`（全套从容弹簧常量与 `AmMotionConfig` / `LocalAmMotionConfig`）、`motion/AmJellyPhysics.kt`（通用可复用**果冻模块**：统一收口非线性贝塞尔曲线 `cubicBezier1D` / `quadraticBezier2D`、边界越界双曲橡皮筋阻力、标准弹簧预设 `ContainerExpandProfile` / `ContainerCollapseProfile` / `MiniPlayerExpandProfile` / `MiniPlayerCollapseProfile` / `MiniPlayerQuickSettleProfile` / `PageOverscrollProfile` / `CardPopProfile` 与纯 JVM 120Hz 谐振仿真器）、`motion/AmSheetReboundPhysics.kt`（桥接 `AmJellyPhysics` 并提供整页下拉弹性拉伸 `Modifier.amElasticPullStretch`）
- **底栏与核心动效组件 (`components/`，全量消费 `:core:liquidglass`，0 `kyant.backdrop` / 0 `haze` 依赖)**：
  - `AmMiniPlayerChromeMotion.kt`（双通道重叠弹簧规划器 `AmResponseSpring`、`AmMiniPlayerChromeMath` 与带反向速度延续的 `AmMiniPlayerChromeState`）
  - `AmBottomChrome.kt` + `AmBottomTabCapsule.kt` + `AmBottomChromeMath.kt`（3 文件高内聚同包架构：纯数学、布局令牌、`AmDockBackdropScrollSignal` / `LocalAmDockBackdropScrollSignal`、4 态搜索行几何求解器 `computeSplitDockSearchRowGeometry` 与 C1 连续 IME 抬升公式 `computeDockSearchImeLiftPx` 收口于 `AmBottomChromeMath.kt`，主胶囊滑动折射透镜、持久搜索变形胶囊 `AmLiquidGlassSearchCapsule` 与右侧 `✕` 关闭圆钮 `AmCircularGlassCloseButton` 收口于 `AmBottomTabCapsule.kt`，顶层布局与底部渐变阴影收口于 `AmBottomChrome.kt`；展开态 `54.dp` 主胶囊 + `54.dp` 搜索圆钮 + `7.dp` 间距 + `3.5.dp/3.5.dp` 选中胶囊内缩 + `22.dp` Tab 图标 + `2.dp` 间距 + 精致紧凑中文标签 `9.sp / lineHeight 10.5.sp`（`includeFontPadding = false`）+ `21.dp` 搜索图标，收起态三件套严格等高 `44.dp` + `7.dp` 间距 + `8.dp` 水平内缩 + 左侧 `21.5.dp` 单图标 + 右侧 `20.dp` 搜索图标；**搜索 4 态无缝变形联动（严格零干扰非搜索态动画与零掉帧）**：① 常规态 (A) 点右下 `🔍` → 搜索浏览态 (B)：主胶囊等高 `54.dp` 向左收折为上一个主标签圆钮（主页 `🏠` 或资料库 `🎵`，由 `collapsedTabOverride` 保持）、右侧 `🔍` 持久胶囊向左扩展为搜索框且与左圆钮全程保持恒定 `7.dp` 间距（`DOCK_SEARCH_MORPH_DAMPING = 0.85f / stiffness = 340f`），上方 MiniPlayer 原位不动、不强弹键盘；② 点搜索框 → 搜索输入态 (C)：左侧圆钮淡出收拢、右侧 `✕` 液态圆钮（`DOCK_SEARCH_AUX_CIRCLE_DAMPING = 0.88f / stiffness = 420f`）绽放，MiniPlayer 与底部渐变阴影平滑淡出并经布局相 `offset` 反向锚定于键盘下方防误触，整行 `[搜索框] + [✕]` 通过 layout phase `Modifier.offset` 120Hz 零重组紧贴软键盘上方；③ 收起键盘 → 搜索活跃静息态 (D)：底栏落回底部三件套 `[回原Tab圆钮] + [搜索框] + [✕]`，MiniPlayer 平滑恢复显示；④ 点 `✕` 返回浏览态 (B)，点左圆钮平滑展开回常规态 (A)；按压与折射透镜延续 `1.045x` / `+5.5%` / `DOCK_PRESS_RELEASE_DAMPING = 1.0f / stiffness = 220f` 与 `760ms` 统一 `adaptiveBackdrop` 亮度驱动）
  - `AmMarqueeText.kt`（`AmFadingMarqueeText`：未溢出时零离屏开销，溢出时仅启用 `CompositingStrategy.Offscreen` + `BlendMode.DstIn` 双侧羽化渐变跑马灯，支持 `resetKey` 在回缩交接时复位回 `0f`）
  - `AmPlaybackMotion.kt`（`AmPlayPauseMorphIcon` 60ms 收缩 0.30x 交叉淡变 + 220ms 弹回的可逆播放/暂停形变及 `0.035f` 光学右偏，支持自定义 `playIcon`/`pauseIcon`；`AmSkipRibbonIcon` / `AmSkipRibbonMath` 支持自定义 `triangleIcon`/`spacingFraction` 的 3 三角单调三次 Hermite 样条 520ms 可连击接续切歌丝带；`rememberFavoritePopScale` 1.30x 收藏星标弹跳）
  - `AmTrackRowPress.kt`（`amTrackRowPressIndication`：无涟漪整行按压高光，按下瞬时填充 + 抬手 `120ms LinearOutSlowInEasing` 淡出）
  - `AmElasticSlider.kt`（单外廓胶囊 `clipPath` 平切进度条 + 弹性增粗 + 精调轨道对比度 + 相对增量寻址 + 对数橡皮筋边界过拉与泊松变细）
  - `AmNowPlayingArtwork.kt`（从容播放/暂停呼吸缩放：播放 `1.0f` 弹簧 `ζ=0.65, k=150`，暂停 `0.78f` `560ms` 三次缓出，切歌 `fadeIn+scaleIn(0.92f) togetherWith fadeOut` `420ms` 交叉淡变；`artworkFrameAlpha` 严格绑定裁剪封面帧、`[0.45f..0.95f]` C1 smoothstep 弥散阴影爬坡（上限 `0.42f`）与 `0.10f` 发丝内描边消除展开末帧色环闪烁）
  - `AppleMusicCollapsingTopBar.kt`（大标题折叠顶栏、同时支持 `LazyListState` 与 `LazyGridState` 的 `rememberLargeTitleCollapseState` 与基于 `liquidGlassSurface` 的 `AmPinnedGlassTopBar`）、`AmHaptics.kt`（语义线性马达触感）、`AmFoundationComponents.kt`（`AmPillButtonBase` 接入 `:core:liquidglass` 的 `liquidButtonGesture` 与公开 `drawLiquidInteractiveHighlight`）、`AmIcons.kt`（SF Symbols Semibold/Bold 粗圆头矢量图标集，其中 `AmIcons.ListenNow` 更新为圆润实心小房子图标配底部居中圆角门洞，另含播控、媒体与菜单快捷/列表专用图标）、`AmImmersiveColorBackdrop.kt`（专辑页与专辑缩放卡片专属**无渐变纯色沉浸背景** `resolveAlbumSolidBackdropColor`，跨 Light/Dark/OLED 主题严格不变色并平滑过渡；同时保留 `immersiveBackdropGradientColors` 供播放页低版本渐变回退使用）、`AmNowPlayingEqualizerBars.kt`（注：更多/上下文菜单由 `:core:liquidmenu` 与 `:core:contextmenu` 提供，见 §4.7b 与 §4.8）
- **封面与流体背景 (`cover/`, `fluid/`)**：`SubsonicCoverRequest.kt`（4 档 `CoverArtTier` 与 `SubsonicCoverKeyer`）、`SubsonicCoverFetcher.kt` & `WavEmbeddedArtworkExtractor.kt`（当 Android `MediaMetadataRetriever` 无法提取本地 `.wav` 内嵌封面或遇到 32-bit float `0xFFFE` WAV 时，以 O(1) seek 跳过大 `data` 块直接读取 RIFF/RF64 `id3 `/`ID3 ` 内的 `APIC`/`PIC` 封面，上限 `16 MiB`）、`AmImageLoaderFactory.kt`（独立持久化图片磁盘缓存配额 `64..2048 MB`，默认 `256 MB`，提供 `trimDiskCacheToQuota` / `clearDiskCache` / `getDiskCacheUsedBytes`）、`AmCoverArtwork.kt`、`fluid/FluidArtworkBackground.kt`（播放页专属 **60fps**（`16.67ms` + `1.2ms` VSYNC 抖动容差，时钟 `LaunchedEffect` 排除 `darkenBoost` 防 Controls↔Lyrics 转场重置，保留 7 项零空转门控）API 33+ Light/Dark/OLED 感知 AGSL 真实封面多层流体着色器：`AgslFluidCanvas` 采用缓存 `Paint(ANTI_ALIAS_FLAG or FILTER_BITMAP_FLAG)` 逐帧 `nativePaint.shader = null; nativePaint.shader = shader` 强制 Android 13–16 HWUI 重新快照 `RuntimeShader` 统一变量（根治 `ShaderBrush` 跳过 `setShader` 导致的第 0 帧冻结），并为 `uOldTex`/`uNewTex` `BitmapShader` 显式启用 `FILTER_MODE_LINEAR` 硬件双线性滤波消除缩放锯齿方块；支持传入真实封面位图经 `createCoverFluidPixels`（双线性重采样 → 3-pass `r=4` 可分离盒模糊消除文字与块影 → 色度提拉与 Light/Dark/OLED 亮度守卫 + `bmp`/`pal` 缓存键隔离）与 16 槽线程安全 LRU 预热纹理缓存实现展开第 0 帧零闪跳；着色器在归一化视口空间混合 **62% 三层反向旋转域扭曲真实封面流场（`layerA/B` 空间流掩膜 + `layerC` 发光丝带）** 与 **38% 六瓣轨道色池（`uColor0..uColor3` + 呼吸高光 `colorHi` + 深层暗瓣 `colorLo`，`0.30–0.48 rad/s`）**，辅以 900ms 交叉淡变、鲜活度提拉、保色相可读性上限 `lumaCeiling`（歌词深色区保 ~8:1+ 对比度）、单调底部垂直暗角（`smoothstep(0.48, 0.98, uv.y)`）与三角 PDF 亚最低位抖动消除 OLED 色带；API 31–32 `RenderEffectDriftCanvas` 与 API 29–30 `RadialGradientFluidCanvas` 同步对齐封面驱动漂移与底部暗角）

### 4.7 `:core:miniplayer`（`com.amplayer.navidrome.core.miniplayer`）

- 独立迷你播放器与一体式单容器形变模块（仅单向依赖 `:core:designsystem-am` 及透传 `:core:liquidglass`，0 `kyant.backdrop` 直接依赖，通过 `AmSplitGlassBottomDock(..., miniPlayerSlot = ...)` 注入底部槽位，支持纯 JVM 120Hz 物理单测）：
  - `MiniPlayerModels.kt`（`MiniPlayerChromeSpec` 1:1 共享布局/字号/着色规范、`MiniPlayerUiData`、`MiniPlayerMorphDirection`、`MiniPlayerMorphFrame`、`MiniPlayerVesselOpticalState`、`MiniPlayerRestingGlassTokens`、`MiniPlayerSharedTarget`、`MiniPlayerExpandMelt`，并导出零重组内容显现提供器 `LocalMiniPlayerContentRevealProvider: ProvidableCompositionLocal<() -> Float>`）
  - `MiniPlayerMorphEngine.kt`（单通道 120Hz 果冻物理形变引擎：接入 `AmJellyPhysics` 弹簧预设——展开 `MiniPlayerExpandProfile(ζ=0.80, k=114)` 主扩张 `~310–340ms` + 末端零斜率 `c2=1.0f` 曲线保证 `p=0.990` 交接误差 `< 1px`；回缩采用非零末端斜率（`c2=0.84..0.86`）并移除 `lowerBreach` 死区停顿，使下落动量 C1 连续直入回弹缓冲（零停顿后再弹跳），玻璃底壳与封面/图文共享同心竖向缓冲中心（`76/84/80 dp * breach`），并按松手下滑速度动态映射回弹力度——轻点/缓松采用高阻尼 `ζ=0.77, k=124` 柔和落定，手指快速下滑（`|v| > 0.85..4.5+`）平滑递减阻尼至 `ζ=0.64, k=148` 呈现更重单次弹性回弹（无二次上跳），同时经 `computeTabBarSympathyCushion(rawP, isDockMinimized, compactBlend)` 同步向下挤压已归位的底栏与搜索按钮（底栏收起态 `isDockMinimized == true` 或 `compactBlend -> 1f` 严格零挤压），慢拖/半途放弃走 `MiniPlayerQuickSettleProfile(ζ=0.88, k=280)` 快落定；统一双向共享 C2 曲线 `computeFullBackgroundAlpha`（`smootherstep` 区间 `[0.14f, 0.74f]`）杜绝中途反向拖曳跳色；`computeVesselOpticalState` 在全屏背景仍完全不透明（`fullBackgroundAlpha == 1f`）的 `p ∈ [0.80f, 0.74f]` 区间提前启用实时背景采样/模糊/鲜艳度并锁稳至 `p = 0f`（含底部缓冲 `< 0f`），消除收缩末段色温/亮度跳变；`resolveRestingGlassTokens` 为 API 33+ 与 API 29–32 回退提供单一可信静息玻璃填充与描边令牌）
  - `MiniPlayerSheetState.kt`（单通道 `Animatable` + 全 `derivedStateOf` 零 120Hz 壳层重组状态机：`expandedHandoffLatched` 防展开回弹重触发、`isSettledExpanded` 延迟门控播放页后台预热/流体时钟、`shouldInterceptTouches` 在收缩低于 `p <= 0.14f` 立即透传触控实现 0ms 锁死、`isCollapseReadyForEarlyHandoff` 截断尾段亚像素抖动、`finalizeCollapseHandoff` 同帧原子切换 `hideRestingMiniPlayer = false` 与 `isMorphMounted = false` 杜绝双层半透明玻璃叠暗闪烁，并维护单调递增 `marqueeResetEpoch` 驱动常态栏跑马灯复位）
  - `MiniPlayerBar.kt`（静止态液态玻璃迷你栏：与 `UnifiedMiniPlayerHost` 共用 `MiniPlayerChromeSpec` 与 `MiniPlayerMorphEngine.resolveRestingGlassTokens` 确保 `p = 0f` 像素级一致交接；展开与收起紧凑双形态均为 `44.dp` 高度纯全胶囊外廓 `AmShapes.Pill`（与收起态左右 `44.dp` 圆钮完全齐高），模糊半径实时消费 `LocalBottomBarBlurRadiusDp`；内嵌 `30.dp` 封面采用 `ContinuousRoundedRectangle(6.5.dp)` 并配 `12.dp` 同心左右内缩边距与 `9.5.dp`/`8.5.dp` 图文间距；双形态均展示标题（`13.sp SemiBold / lh 15.sp`）与歌手（`11.5.sp Regular / lh 13.5.sp`，`1.dp` 行距）双侧羽化跑马灯；`34.dp` 触控区配 `20.dp` 播放/暂停键与 `24.dp` 下一曲键（`5.dp` 间距，收起态隐藏下一曲键），右侧下一曲图标恒定使用 `colors.labelPrimary` 不随单曲队列淡化发灰；按压改用微光提亮不缩放矩形以杜绝起手拖拽坐标跳变，支持横滑切歌、`marqueeResetKey` 跑马灯复位；抽出内部共享组件 `MiniPlayerChromeContent`）
  - `UnifiedMiniPlayerHost.kt`（一体式形变宿主：统一采用 `:core:liquidglass` 的 `Modifier.liquidBackdropSurface(...)`、`computeVesselOpticalState` 与 `resolveRestingGlassTokens` 渲染局部动态布局 G2 `ContinuousRoundedRectangle`/`AmShapes.Pill` 光学玻璃容器（回缩时仅叠加居中体积守恒缩放不重复平移，防止玻璃底壳与封面脱节），经 `0.25dp` 量化 `CachedMorphShapeHolder` 与 `data class DynamicMorphContainerShape` 消除逐帧分配；共享封面 `Box` 移除 `drawWithContent` 并将 `1.dp` 发丝描边拆分至带独立 `graphicsLayer {}` 的叶节点 `Spacer.drawBehind`，彻底隔离 120Hz `AsyncImage` DisplayList 失效抖动，配合 `p >= 0.86f` 连续超椭圆平滑过渡至 `AmShapes.ArtworkHero`、`NowPlayingFullScreen` 门控 `activeNowPlayingBackdrop`/`PrewarmQueueArtwork` 以及 `AmbientArtworkLoader` `bmp` 流体纹理键预热消除展开后半段掉帧与交接跳变）
  - `src/test/.../MiniPlayerMorphEngineTest.kt`（15 项 120Hz 离线单元测试，覆盖背景预启用不变量、单调亮度/二阶平滑连续性、双向反转零跳变、力度分级回弹/C1 衔接/壳图同心对齐、右侧下一曲图标主色回归与双形态 1:1 尺寸/歌手显隐不变量）

### 4.7b `:core:liquidmenu`（`com.amplayer.navidrome.core.liquidmenu`）

> 独立可复用液态玻璃菜单动效与交互引擎：仅依赖 `api(:core:liquidglass)`（自动透传 `:core:jelly`）、Compose UI/Graphics/Foundation/Runtime/Animation 与 `kyant.capsule`，**0** `:core:designsystem-am` / `:core:model` / `:core:subsonic` / Material 3 / Coil / Hilt / `kyant.backdrop` 依赖。

- `LiquidMenuModels.kt`（`LiquidMenuAnchor`（含 `DEFAULT_ANCHOR_GAP_DP = 0f`、可选 `anchorId`、`LiquidMenuVerticalPreference`（`PREFER_BELOW` / `PREFER_ABOVE`）与 `hideTriggerSource`）、`LiquidMenuPlacement`、`LiquidMenuPullEdge`、`LiquidMenuTarget`、`LiquidMenuTargetRegistry`（保留严格 `hitTestInRoot` 并提供 `24.dp` 密度缩放间隔桥接的 `hitTestForDragInRoot`/`hitTestForDragLocal`，跨分隔线/快捷条/侧内边距无缝衔接且严格拒绝禁用项、非交互顶栏与包络外坐标）、`LocalLiquidMenuTargetRegistry` 与 `Modifier.liquidMenuTarget` 未变换逻辑坐标命中注册）
- `LiquidMenuPlacement.kt`（`LiquidMenuPlacementMath`：按 `PREFER_BELOW` / `PREFER_ABOVE` 智能上下翻转、`0.dp` 零缝贴合或指定间距锚定触发源、左右触发键齐边对齐、安全内边距钳位、宿主坐标系换算 `computePlacementInHost` 与第 0 帧预估 `estimateInitialPlacement`）
- `LiquidMenuMorphEngine.kt`（真实物理边界水滴形变引擎：直接驱动玻璃外壳实时矩形 `(leftPx, topPx, widthPx, heightPx)` 与圆角/光学/内容通道；精调更轻快且富有果冻回弹的弹簧曲线——展开 `EjectSpring(0.72, 0.26s)` 经 `0.052s` 过圆水滴向目标圆角收敛并叠加 `edgeLensBoost = 1.65x`（`EjectLensOffSpring(1.0, 0.31s)`）与内部瞬态柔焦 `4.5.dp → 0.dp`（支持宽锚点二维水滴 launch 钳位）；关闭 `AbsorbSpring(0.80, 0.38s)` 对称收缩回触发源水滴，内置精确子步边界切分保证全帧率与 `JellyTimeScale` 一致性，支持中途 C0/C1 反转）
- `LiquidMenuPanelFlex.kt`（`LiquidMenuPanelFlexEngine` / `LiquidMenuPanelFlexMath`：以水平居中轴 `pivotX = 0.5f` 为支点的克制软 `tanh` 体积守恒挤压拉伸，严格仅响应整体手指拉拽趋势与越界橡皮筋形变（选项间跳动零果冻抖动、`pulseItemSwitch` 置空），采用收敛自然的 `TrackingSpring(ζ=0.74, r=0.22s)` / `ReleaseSpring(ζ=0.76, r=0.34s)` / `PulseSpring(ζ=0.78, r=0.32s)` 与克制拉伸包络（内拖 `1.0% / 3.2dp`、越界 `3.6% / 13dp`），配纯折射/细边光无内部白雾）
- `LiquidMenuDragSession.kt`（跨触发器与浮层的根坐标拖拽会话桥接 `LiquidMenuDragSession` / `LocalLiquidMenuDragSession`、`SCRUB_READY_PROGRESS = 0.45f` 滑选就绪门控、`updateOverlayVisibility` / `isAnchorCurrentlyOpen` / `dismissActiveMenu`、`immediateDismissEpoch` / `notifyImmediateDismiss()` 瞬时清场信号与 `REOPEN_SUPPRESSION_MS = 280ms` 按锚点重开抑制窗口，以及 `TRIGGER_HANDOFF_PROGRESS = 0.04f` 触发源无缝隐藏与退场恢复交接）
- `LiquidMenuAnchorTrigger.kt`（`LiquidMenuTriggerBloomState`（含 `snapReset()` 防隐藏态空跑衰减弹簧脏化祖先 `liquidGlassSource`，并监听 `immediateDismissEpoch` 在宿主立即退场时同步归零泛光）、`LiquidMenuTriggerPressVisualsMath`（统一解析按钮上浮缩放 `1f..1.35f` 与无胶囊纯文字下压反馈 `bloomLiftScale ∈ 0.85f..1.35f` / `pressedAlpha` / `pressTransformOrigin`）、纯手势策略 `LiquidMenuTriggerGesturePolicy`、`LiquidMenuTapPolicy`（含根坐标距离计算 `rootDistance` 杜绝展开位移动画误判；原触发按钮小区域 `activeTriggerButtonBoundsInRoot`（经锚点 ID 与重叠校验防串味）在 `PointerEventPass.Initial` 保留给原按钮点击收起，且 `shouldClaimDragFromReservedAnchor` 要求位移超过 `max(6.dp, touchSlop)` 并滑出按钮区域后才切入滑选，彻底杜绝播放页 `•••` 重复点击或轻微手指抖动误触「分享歌词」等重叠菜单项）、`Modifier.liquidMenuTrigger` 与 `Modifier.liquidMenuPanelDrag`：展开后再次点击原触发源位置（含非重叠 `8.dp` 间距「前往」菜单与重叠 `0.dp` 间距 `•••` / 排序胶囊）均可靠收起且不重开；支持 `drawBuiltInBloom = false` 仅对触发文字本身提供柔和按压反馈；彻底移除静止长按定时自动展开，仅在快速轻点抬手或按住拖拽时展开）
- `LiquidMenuSurface.kt`（`Modifier.liquidMenuGlassPanel`：封装 `:core:liquidglass` 的 `Modifier.liquidBackdropSurface`，以 `contextMenuPanel` 光学预设渲染通透折射玻璃、动态过拉折射增益（`STRETCH_REFRACTION_BOOST = 0.42`）与克制边缘细光；内置 `LiquidMenuShadowMath`（由 `shadowProgressProvider = { morphFrame.openProgress }` C2 `smootherstep` 连续驱动外扩偏移阴影、背景阴影及 API 29–32 回退阴影从 `0.04f -> 1f` 平滑淡入淡出，彻底消除展开落定后阴影突兀闪烁出现的问题，并采用 GPU 解析 `addRoundRect` + `native.drawRoundRect` 与 `0.25dp` 缓存超椭圆轮廓保障 120Hz 性能）；API 29–32 自动优雅回退）
- `LiquidMenuSlidingPill.kt`（`LiquidMenuSlidingPillState` / `LiquidMenuSlidingLensOverlay` / `LiquidMenuSlidingLensMath`：提供 `computeContinuousDragBounds` 2D 水平行/列带连续插值（跨行与分隔线 1:1 垂直跟手零阻挡、多列快捷条 1:1 横向跟手、外沿 `16%` 指数柔阻与 `smoothstep` 跨带宽/中心形变），并由单一路 120Hz `withFrameNanos` `LiquidMenuSpringChannel` 循环驱动（活跃拖拽临界阻尼 `ζ=1.0, response=0.080s`、抬手落定 `ζ=0.92, response=0.16s`、首次进入即时吸附防飞入、尊重 `LocalJellyTimeScale` 并经 `snapshotFlow` 在落定后零帧回调休眠；纯 GPU `translationX`/`translationY` 零重测，不带 Dock 静息遮罩，`gateRestingLens = false`），配合连续中心速度驱动液态形变（`PRESS_SCALE_X = 1.024f`、`PRESS_SCALE_Y = 1.050f`、`MAX_VELOCITY_STRETCH = 0.068f`）、克制高亮与镜面描边令牌（深色 `bodyTop 0.17..0.22` / `bodyBottom 0.10..0.14` / `upperHighlight 0.09..0.14` / `specularRimTop 0.24..0.36` / `specularRimBottom 0.09..0.16`，浅色 `upperHighlight 0.18..0.26` / `specularRimTop 0.40..0.54` / `specularRimBottom 0.14..0.22`，镜面坡口线宽 `1.0.dp`）及 API 29–32 磨砂高对比回退，跨单行/双行/三列快捷磁贴平滑形变并触发 `onHoveredTargetChanged` 触感）
- `LiquidMenuOverlayHost.kt`（`LiquidMenuOverlayHost`：透明点击关闭层，零全屏背景模糊/缩放/暗幕；支持 `onCollapseFinished` 收拢完成回调与 `immediateDismissEpoch` 0 帧同步卸载（供播放页收起/「前往专辑」跳转即时清场且保留常规轻点外部的 `AbsorbSpring` 回缩动画），嵌套自定义 `Layout` 仅在布局放置阶段读取 `morphFrame`、缓存静息定位几何，并配合 `Modifier.liquidMenuTarget`（`onPlaced` + 相等守卫 + 容器尺寸不变跳过重算）实现 120Hz 零测量抖动与空闲零耗电驱动）
- **单元测试 (`src/test/`)**：49 项纯 JVM 单测（`LiquidMenuPlacementTest`、`LiquidMenuMorphEngineTest`、`LiquidMenuPanelFlexTest`、`LiquidMenuTargetAndSessionTest`、`LiquidMenuTriggerGestureAndCalibrationTest`、`LiquidMenuSlidingLensTest`）

### 4.8 `:core:contextmenu`（`com.amplayer.navidrome.core.contextmenu`）

- 面向 AmPlayer 的液态玻璃更多/上下文菜单薄适配层（依赖 `api(:core:liquidmenu)` 与 `api(:core:designsystem-am)`，0 `kyant.backdrop` / `:core:playback` / `:core:database` / `:core:subsonic` / `:core:lyrics` / Hilt 依赖）：
  - **视觉与交互特性**：零全屏背景模糊、缩放或暗幕，实时折射磨砂玻璃严格裁切在 `244.dp` 宽、`34.dp` 外圆角的连续超椭圆面板内，以 `0.dp` 缝隙从触发源（含专辑页完整 `[📤 | •••]` 胶囊与各处 `•••` 按钮）无缝交接弹出；支持可空 `header`（默认 `null` 直入顶部快捷条）、顶栏 3 列快捷操作条（`68.dp` 高、`22.dp` 图标、`12.sp` 标签、`24.dp` 同心圆角、支持 `isActive`/`activeTint` 激活态着色）、组间 `0.5.dp`（`18.dp` 水平缩进）发丝分隔线、纵向列表行（单行 `46.dp` / 双行 `58.dp`，稳态 `16.sp Medium` 主标题 + `12.5.sp` 副标题）及横跨快捷条与列表行的统一连续滑动胶囊（展开、悬停切换与提交统一触发 `haptics.tick()`）。
  - `ContextMenuModels.kt` & `ContextMenuState.kt`（不可变菜单契约、表面色彩令牌、`AmContextMenuState`（含 `isOverlayMounted`、`isOverlayActive` 与 `dismissImmediately()`：常规外部关闭期间保持 `nowPlayingMenuBackdrop` 持续存活至回缩完毕，播放页折叠或点击「前往专辑/艺人」则同步瞬时卸载并清理残留触发泛光，杜绝主页原曲名位置闪烁残余胶囊）/ `LocalAmContextMenuState`、`findActionById` 与 `toLiquidMenuAnchor()`）
  - `ContextMenuTransition.kt`（兼容 Layer-0 `JellyOverlayTransition` 的转场契约 `ContextMenuTransition` / `LocalContextMenuTransition`，默认 `DefaultContextMenuTransition` 保持 `backdropBlurFraction = 0f`、`backdropRecedeScale = 1f`）
  - `ContextMenuPhysicsEngine.kt`（纯 Kotlin 120Hz 数学与滑选布局/曲线工具，复用 `:core:jelly` `JellyTimeScale` 与 `:core:liquidglass` 量化工具）
  - `ContextMenuHost.kt`（根覆盖宿主 `AmContextMenuHost` 与锚点触发器 `Modifier.amContextMenuAnchorTrigger` / `Modifier.amContextMenuTrigger`，提供 `LocalLiquidMenuDragSession`、沉稳 `0.85f` 阻尼的行/磁贴悬停缩放并将渲染与手势委托至 `LiquidMenuOverlayHost`）
  - **单元测试 (`src/test/`)**：15 项纯 JVM 单测（`ContextMenuPhysicsEngineTest` 11 + `ContextMenuTransitionTest` 4）

### 4.9 `:core:lyrics`（`com.amplayer.navidrome.core.lyrics`）

> 严格 **0 Compose / 0 `:core:designsystem-am` 依赖**（镜像 `:core:playback`，已通过依赖树核验），专注纯歌词解析、多源拉取、序列化与 Room 缓存。

- **契约 (`LyricsModuleContract.kt`)**：歌词源优先级与通用常量；纯值对象 `LyricsPreferences`、`LyricsLoadResult`、`LyricsFetchOptions` 在 `compose_stability_config.conf` 中注册为 Compose Stable，无需引入 Compose 运行时注解。
- **解析器 (`parser/`)**：`LyricsParser.kt`（`LyricsParserRegistry` 统一调度并剥离 UTF-8 BOM）、`TtmlLyricsParser.kt` + `TtmlXmlUtil.kt`（TTML 逐字/翻译/罗马音/和声）、`ElrcLyricsParser.kt`（增强 LRC `<mm:ss.xx>` 与 `[mm:ss.xx]` 逐字、首词保留、前置空格还原、逗号小数与标准 LRC）、`SrtLyricsParser.kt`（SubRip `.srt` 双语同步歌词）、`LyricsBilingualSplitter.kt`（零误判行内双语分隔，支持 `U+2009` 细空格/制表符与跨语种 ` / ` 拆分）、`PlainLyricsParser.kt`、`LyricsTimestampUtil.kt`、`LyricsInterludeInjector.kt`（自动注入长间奏三圆点节点）
- **多源 Provider 链 (`provider/`, `di/LyricsModule.kt`)**：`LyricsProvider.kt`（Hilt `@IntoSet` 开放封闭扩展接口），内置 4 源按 `priority` 依次回退：`OpenSubsonicLyricsProvider`（支持 Navidrome / OpenSubsonic `songLyrics` v1/v2 `cueLine` 逐字时间轴、纯 `byteStart`/`byteEnd` UTF-8 切片、行内 `<mm:ss.xx>` 逐字解析、空行间奏截断、重复 `main` 轨防误拼与 `enhanced=true` 失败自动降级）→ `EmbeddedTagLyricsProvider`（经 `EmbeddedAudioLyricsExtractor` 支持本地目录与离线下载的 FLAC Vorbis Comment、OGG/Opus、MP4/M4A `©lyr`、MP3 ID3v2 `USLT`/`SYLT` 与 WAV 内嵌及同名侧载歌词）→ `AmllTtmlDbLyricsProvider`（需开关开启）→ `LrcLibLyricsProvider`（需开关开启）
- **数据与缓存 (`data/`)**：`LyricsRepository.kt`（`DefaultLyricsRepository` 串联 Room 缓存 `formatVersion = 2` + `userOffsetMs` + Provider 链）、`LyricsTrackSerializer.kt`、`LyricsPreferencesRepository.kt`
- **单元测试 (`src/test/`)**：24 项纯 JVM 单测（`LyricsRecognitionAuditTest` 6、`OpenSubsonicCueLineLyricsTest` 5、`LyricsRepositoryChainTest` 5、`ElrcLyricsParserTest` 3、`LyricsInterludeInjectorTest` 3、`TtmlLyricsParserTest` 2）

### 4.9b `:core:local-scanner`（`com.amplayer.navidrome.local`，namespace `com.amplayer.navidrome.core.localscanner`）

> 严格 **0 Compose / 0 `:core:designsystem-am` 依赖**（镜像 `:core:lyrics` / `:core:playback`，已通过依赖树核验），专职本地无损曲库多文件夹管理、并行扫描解析、散落单曲归类与 Poweramp 风格扫描器规则（与在线 Navidrome/OpenSubsonic 服务器逻辑严格隔离）。

- **多文件夹清单与扫描管线**：`LocalFolderManifest.kt`（`local-folders-v1:` JSON 持久化清单，向下兼容历史单路径字符串，支持追加/启停/移除/替换目录与分目录扫描状态统计）、`LocalFolderLibraryManager.kt`、`LocalFolderDiscovery.kt`、`LocalFolderScanPipeline.kt`、`LocalScanCache.kt`（4 路并行元数据解析与增量文件指纹缓存复用；同步挂载多路 SAF `ContentObserver` 与 `FileObserver` 监听变更；按 `serverId` 写入 Room v4 SSOT 并保留设备本地歌单）
- **标签解析、散落单曲归类与封面回退**：`LocalAudioTagParser.kt`、`LocalAudioMetadataReader.kt`（API 31+ 补全 `METADATA_KEY_BITS_PER_SAMPLE`）、`WavRiffTagReader.kt`（`SeekableByteChannel` O(1) 跳过 WAV 大体积 `data` 块，完整解析 `fmt ` 含 `WAVE_FORMAT_EXTENSIBLE (0xFFFE)` 32-bit float 的 `bitDepth`/`channelCount`、RIFF/RF64 奇数对齐 `id3 `/`ID3 ` 标签、`APIC`/`PIC` 封面检测与 seek 提取（排除 `"-->"` URL 帧、上限 16 MiB）、`USLT`/`ULT` 内嵌歌词入库，以及 `LIST/INFO` 含 `IMUS`/`IWRI`/`IPRO` 回退）、`LocalLegacyTagReader.kt`、`LocalTextDecoder.kt`（自动/手动解码 GB18030 / Shift-JIS / Big5 / Windows-1251 等旧标签编码）、`LocalSidecarReader.kt`（同名 `.lrc` 侧载歌词与按「内嵌封面 → 同名图片 → 目录排序封面 → 专辑回填」四级封面回退，以及两遍目录分类将散落无专辑单曲独立归类）
- **Poweramp 风格扫描规则、`.m3u` 与 `.cue` 分轨**：`LocalScannerConfig.kt` & `LocalScannerConfigStore.kt`（默认规则校准：艺术家分隔符 `["/", "，", ",", "feat.", "&", "with", "×", ";"]`、作曲家分隔符 `["/", "，", ",", "feat.", "&", "with", ";"]`、流派分隔符 `["/", ","]`（保留 `R&B` 不拆分）、不拆分艺术家白名单 5 项 `["AC/DC", "SOIL&\"PIMP\"SESSIONS", "Prince & The Revolution", "Tyler, The Creator", "Black Country, New Road"]`；支持词边界匹配、非 Unicode 标签编码策略、`.m3u` 强制 UTF-8 开关、`.cue` 虚拟专辑开关及一键恢复默认）、`LocalCueParser.kt` & `LocalCueExpander.kt`（解析整轨 `.flac`/`.wav`/`.ape` 配套 `.cue` 生成虚拟分轨专辑与时间戳区间，交由 `:core:playback` Media3 切片播放）、`LocalM3uParser.kt` & `LocalPlaylistCatalog.kt` & `LocalAudioPathIndex.kt`
- **单元测试 (`src/test/`)**：58 项纯 JVM 单测（覆盖多文件夹清单、4 路并行缓存、散落单曲与封面回退、词边界多值拆分、`UnSplit` 白名单、旧编码解码、WAV `0xFFFE`/奇数 `id3 `/`APIC`/`USLT`/`LIST-INFO`、`.m3u` 与 `.cue` 分轨）

### 4.10 `:core:lyrics-ui`（`com.amplayer.navidrome.core.lyrics.ui`）

- 独立动态歌词界面、物理引擎、120Hz 逐字绘制、液态玻璃歌词控件浮层、分享卡片与播放页歌词槽位模块（仅依赖 `api(:core:model)` 与 `implementation(:core:designsystem-am)`，**0** `kyant.backdrop` / `haze` / `:core:lyrics` / Room / Subsonic / Playback / Hilt 依赖，支持独立 60Hz/120Hz 纯 JVM 物理与状态机单测）：
  - **物理与景深模糊 (`physics/`)**：`LyricsPhysicsMath.kt`（聚焦行距解析、近临界阻尼渐近弹簧 `ζ=0.90f, k=165f`、精确 `+50ms`/行自上而下波浪级联延迟（上限 8 步 = `400ms`）、按密度换算的定向 dp 景深模糊阶梯（`d<=-2: 7.5..9.5dp`, `d=-1: 4.8dp`, `d=0` 无论开唱与否统一为 `0dp`（行到达焦点槽位即丝滑去模糊，开唱前保持空心 `GAP_WAITING_LINE_ALPHA = 0.22f` 等待高亮开始，消除开唱瞬间突兀清零模糊）；`d=+1..+5+: 2.8/4.2/6.0/8.0/10.0dp`）、校准 `BlendMode.Plus` 亮度阶梯（已唱实心 `1.00f`、手动浏览 `0.42f`、活跃未唱空心 `0.28f`、空隙等待 `0.22f`、`d=+1..+5` `0.18/0.14/0.11/0.09/0.07f`、`d=-1/-2` `0.13/0.07f`、和声 `0.18→0.56f`）与 `targetRowDepthAlpha` 焦点进入补偿、平滑对焦时长（`isFocused || signedDistance == 0` 入焦 `BLUR_SHARPEN_DURATION_MS = 320ms` 配合 `EaseInOut` 缓动 / 退焦 `150ms`）、零高亮上浮/缩放（`SYLLABLE_LIFT_DP = 0f`、`SYLLABLE_LIFT_PX = 0f`、`LONG_SYLLABLE_MAX_FLOAT_DP = 0f`、`LONG_SYLLABLE_MAX_SCALE_DELTA = 0f`）、保守长音节辉光曲线（`LONG_SYLLABLE_MAX_GLOW_ALPHA = 0.11f`、`LONG_SYLLABLE_GLOW_BLUR_DP = 6.0f`）与零分配 `fillInterludeState`）、`LyricsSweepMath.kt`（单调时间戳保护 `LyricsMonotonicPositionGuard`、重叠词时间轴预清洗 `sanitizeSweepSpans`、逐字区域三分 `classifyWordRegion`、长音节（`>=600ms`）径向光学柔光参数 `computeLongSyllableBloom`（`MIN_OPTICAL_BLOOM_ALPHA = 0.002f` 保障低亮度淡入淡出平滑尾韵）、帧重绘低功耗门控 `shouldRedrawKaraokeFrame` 与三倒计时点自适应 VSync 节拍）、`LyricsDepthBlurPool.kt`（API 31+ 按需惰性构建的 `0.5px` 量化 **`96` 槽** `BlurEffect(r, r, TileMode.Decal)` 复用池，覆盖 `0.5px..48.0px` 满足 3x–4x 屏 `10dp` 模糊且杜绝边界拉伸涂抹，支持关闭歌词页后延迟 `500ms` 与 `DisposableEffect` 主动 `clear()` 回收内存）
  - **动态歌词界面、焦点自动隐藏、歌词控件浮层与宿主槽位 (`ui/`)**：
    - `LyricsUiContract.kt`（时间偏移与分享行边界契约）、`LyricsUiState.kt`（纯 UI 状态模型，由 `:app` 薄 `LyricsViewModel` 映射供数）、`LyricsUiTypes.kt`（含 `PositionProvider = () -> Long` 零重组时钟接口与基于 `ContentObserver` 零逐帧 Binder IPC 的 `rememberAnimationsDisabledState()`）
    - `NowPlayingLyricsSlot.kt`（公开动态歌词页面宿主槽位）与 `LyricsControlsAutoHide.kt`（与 `LyricManualScrollState` 严格解耦的双 5 秒控件自动隐藏状态机：`isAutoHideBlocked` 支持 `showLyricsControlsSheet` 阻塞项；`5000ms` 自动收起仅在展开+竖屏歌词页+播放中+无弹窗/菜单/歌词控件面板+动画开启时生效；支持下半屏轻触切换、`NestedScrollSource.UserInput` 纵向预滚 `< -10f` 隐藏 / `> 10f` 显现，以及 `controlsFadeShift` `0f ↔ 0.6f`（`ζ=1f, k=405f/105f`）平滑推展底部遮罩）
    - `LyricsControlsSheet.kt`（基于 `:core:liquidglass` `liquidGlassSurface` / `LiquidGlassButton` / `LocalLiquidBackdrop` 打造的轻量半透明液态玻璃浮层，由歌词页右上角 `•••` 菜单「歌词控件」唤起：包含「显示」`翻译`/`音译`切换、「时间偏移」`-0.1s` / 点击归零 / `+0.1s`（实时调校不关闭面板，可透过半透明玻璃直接观察歌词同步）及「歌词操作」`分享歌词`/`重新获取歌词`，支持点击遮罩外或返回键关闭）
    - `AppleMusicLyricsView.kt`、`LyricsSpringPlacement.kt`（`LookaheadScope` + `ApproachLayoutModifierNode` 逐行独立近临界阻尼弹簧位移 `ζ=0.90f, k=165f` + 向前自动换句 `+50ms`/行自上而下波浪级联延迟（手动拖拽/Snap/卸载即时取消）；`LazyColumn` 水平 `contentPadding = 0.dp` 以避免行首光晕在 `x=0` 遭裁切，由各行自身内部承接水平留白；聚焦轮询与绘制时钟受 `isPlaying && isLyricsVisiblyActive` 及行动画窗口门控，暂停/缓冲/切出零空转；`DstIn` 顶底羽化淡出严格裁剪至顶部 `68dp` 与底部 `72dp→132dp` 窄带且 `toolbarClearancePx = 0f` 保持活跃行纵坐标恒定）
    - `LyricManualScrollState.kt`（独立手动浏览状态机：拖拽瞬时清零全屏离焦模糊并将全局行亮度统一为 `0.42f`，与惯性滑行并发运行 `5000ms` 自动回位计时器，二次拖拽取消旧计时，点击任意歌词行立即 Seek 并退出浏览态）
    - `LyricsLineRow.kt`（移除行外框 `.clip`，将 `28dp` 水平与 `14dp` 垂直留白移入 `graphicsLayer` 内部避免短词/行首长音节光晕被硬裁出矩形方框；`animatedBlurRadiusPx` / `animatedDistanceAlpha` / `animatedLineSyncHighlight` 在到达焦点槽位（`isFocused || signedDistance == 0`）时采用 `320ms EaseInOut` 丝滑过渡去模糊；`CompositingStrategy.Auto` + `BlendMode.SrcOver` 复用外层 `LazyColumn(Offscreen + Plus)` 避免活跃行多余离屏 FBO、`0.975f ↔ 1.0f` 严格左/右边缘锚定缩放 `TransformOrigin(0f/1f, 0.5f)`、和声副歌词 `64%` 字号与 `260ms/200ms` 展开收起动画及 `0.18→0.56` 从属 `Plus` 亮度；主歌词、和声、音译与翻译全部接入 `LocalAmCustomFontFamily.current ?: FontFamily.Default`）、`KaraokeWordText.kt` & `KaraokeSyllableLayout.kt`（零重组零 `saveLayer` 绘制：仅保留逐字高亮与保守长音节辉光，无词级上浮/缩放；全唱/未唱词直走纯色 `drawText` 且全部传 `Shadow.None`（杜绝 `RuntimeShader + setShadowLayer` Skia 离屏框裁切冲突），非活跃未唱/空隙等待行严格绘制空心 `inactiveColor` 绝不提前实心、已唱过行退焦时仅对已唱字在 `150ms` 内平滑淡出至空心；仅扫字 `17dp` 羽化边缘 1–2 词启用双槽乒乓 **API 33+ AGSL `RuntimeShader`** 解析 cubic smoothstep 并显式 `alpha = 1f` 重置 `AndroidTextPaint` 防二次预乘暗洞，API 29–32 预分配 `LinearGradient + Matrix` 平滑回退；普通音节保持锐利纯白，长音节（`>=600ms`）使用零分配预缓存柔和单位高斯径向渐变（`0.85/0.52/0.18/0.04`，峰值 `0.11f`）在留白内自然衰减至 `0`；重叠词时间戳预清洗保证 C0 连续扫字与零闪烁）、`InterludeDotsRow.kt`（零逐帧对象分配 `fillInterludeState`、`32dp` 左对齐与歌词对齐一致、layout 阶段驱动展开收起高度零重组、平滑入场渐显与 120Hz 面板 60Hz 低功耗节拍 / 60–90Hz 贴合原生 VSync）、`LyricsBottomControls.kt`（保留兼容导出）& `LyricsViewportOverlays.kt`
  - **歌词分享卡片 (`share/`)**：`LyricsShareCardPreview.kt`、`LyricsShareCardRenderer.kt`、`LyricsShareCardSheet.kt`、`LyricsShareExporter.kt`（无权限导出高清 PNG 歌词卡片）
  - **单元测试 (`src/test/`)**：41 项纯 JVM 单测（`LyricsPhysicsMathTest`、`LyricsSweepAndClockTest`、`LyricsDepthBlurPoolTest`、`LyricManualScrollStateTest`、`LyricsControlsAutoHideTest`）

### 4.11 `:app`（`com.amplayer.navidrome`）

- **入口、领域 ViewModel 与外壳**：`AmPlayerApp.kt`（初始化 Coil `SingletonImageLoader`、调用 `LauncherIconSwitcher.reconcileAliasesIfNeeded(this)` 保持单一默认启动器别名与 Debug `DebugEventRecorder`）、`MainActivity.kt`（`requestHighestRefreshRateMode`、Edge-to-Edge、Shortcuts、ARR 提示、`onStop()` 裁剪图片内存缓存）、`ui/AppleMusicAppShell.kt`（顶层壳层，提供 `LocalCustomAvatarPath` 供全应用右上角 `UserAvatarButton` 自动消费自定义头像，配合 `ui/navigation/AppShellNavigationState.kt`（维护 `lastPrimaryTab`、`isSearchActive`、`searchAutoFocusToken`、`searchCommitToken` 及 4 态搜索转换方法 `activateSearchInput` / `exitSearchInput` / `exitSearchToPreviousTab`）、`ui/AppShellBrowseHost.kt`（挂载 `NestedScrollConnection` 兜底与 `BindDockScrollMinimization` 实时驱动 `AmDockBackdropScrollSignal`，使底栏亮度采样严格仅在滚动停止与离散路由/模态/收起变更后执行；`SignedInBrowseBackHandler` 在搜索活跃态优先退出至浏览态、在搜索浏览态返回 `lastPrimaryTab`）与 `ui/AppShellOverlayHosts.kt`（`AppShellBottomDockHost` 组装 `AmDockSearchConfig` 与零重组 `Modifier.offset` IME 跟随并将 `CustomAvatarSettingsSection` 注入 `SettingsModalHost`）将 Tab / 详情路由 / 底栏 / 模态 / 播放页状态订阅下沉至对应子宿主并收紧重组半径；Layer 0 经 `liquidGlassSource` 为底栏与 MiniPlayer 提供实时未模糊背景采样，并维持全应用持久化滚动状态、防嵌套浏览栈与单调 `serverEpoch` 会话隔离）、`ui/AmbientArtworkLoader.kt`（32 槽 `64×64` 软件位图 `AmbientBitmapLruCache` + `±2` 队列邻近封面预热 + 后台预烘焙流体/模糊背景纹理）、**领域拆分 ViewModel**（`ui/ServerSessionViewModel.kt` 负责服务器与本地多目录会话管理、`ui/LibraryBrowseViewModel.kt` 负责温和分阶段刷新 `<= 4` 并发上限、`RouteDetailStateCache` 路由隔离详情缓存、歌单操作、`hasNext` 同步考虑 `RepeatMode.ALL` / `isAutoplayEnabled` 与 `selectedAlbumSortOrder` 驱动 Room Paging 3 发行时间排序、`ui/UiSettingsViewModel.kt` 负责主题/背景/底栏模糊/自定义字体/自定义用户头像（`customAvatarPath` + `AvatarOperation` 状态机）/缓存配额等偏好设置，并经 `ui/ServerSessionCoordinator.kt` 协调跨 ViewModel 切服硬隔离）、`data/AppUiPreferences.kt`（含 `customAvatarPath` 持久化）、`data/CustomFontManager.kt`、`data/CustomAvatarManager.kt`（经 `pi-web` 协作实现：32 MB 流式上限与像素边界校验、`ImageDecoder` 软件中心裁切至最大 `512×512`（全景长边上限 `2048px`）、`ATOMIC_MOVE` + `fsync` 原子落盘至 `filesDir/custom_avatars/`、`Mutex` 串行与 `NonCancellable` 旧文件清理）
- **本地音乐文件夹管理与扫描规则 UI (`ui/local/`)**：纯扫描/标签解析/规则引擎已完整下沉至 0-Compose 模块 `:core:local-scanner`；`:app` 仅保留轻薄界面装配（`LocalFolderManagerSection.kt` 提供多目录追加、逐目录启停开关、曲目/状态徽章、移除与手动重扫；设置页与资料库「文件夹」子页在本地模式下挂载目录管理与 Poweramp 风格扫描规则配置面板，绝不干扰在线服务器配置）
- **导航与页面**：
  - `ui/navigation/IosParallaxNavTransition.kt` & `ui/navigation/DockScrollMinimization.kt`（确定性双层 `Animatable` 导航引擎 `IosNavTransitionState<T>`：单调 `zIndex`、中途 Push ↔ Pop 像素级无缝反转、退场层 `PointerEventPass.Initial` 触控隔离、新鲜 `PUSH` 与 `POP` 均通过 `withFrameNanos` 等待首帧布局完成再启动时钟避免首帧掉帧；`PagePushSpring(0.94f, 155f)`、`POP_STIFFNESS_SCALE = 0.85f`、`ROOT_FADE_DURATION_MS = 320` 提供从容顺滑的导航节奏；页面转场期间绕过嵌套 `LayerBackdrop` 冗余采集以保障 120Hz 帧率稳定；`ROOT_FADE` 主 Tab 切换采用不透明 `bgCanvas` 底层彻底消除亮度下陷闪烁；通用 `BindDockScrollMinimization` 覆盖 `LazyListState` 与 `LazyGridState`，采用**高阈值快速上滑展开策略**（`1850.dp/s` 速度 / `56.dp` 最小突进距离 / `320.dp` 持续上滑距离）确保常规缓速上滑保持底栏紧凑不误弹）
  - `ui/ListenNowScreen.kt`（集成主页顶部下拉刷新 `PullToRefreshBox`，刷新期间 `"主页"` 大标题保持标准字号不异常放大；「为你精选」Hero 轮播采用无吸附线性自由滚动并接入持久化 `ListenNowScrollStates`；`UserAvatarButton` 读取 `LocalCustomAvatarPath`，配置自定义头像时通过 Coil 3 `AsyncImage(ContentScale.Crop)` 异步渲染圆形照片，缺省或加载失败无缝回退渐变圆+首字，覆盖主页/资料库/搜索页三处入口）、`ui/LibraryScreen.kt`（全部分类行统一封装为 `LibraryCategoryRow`，采用一致的 `22.dp` / `2.0f` 描边单色矢量线框图标 `LibraryCategoryIcons` + `AmIcons`；资料库首页「最近添加」网格、`ALL_ALBUMS`（将「发行时间」胶囊 `album_sort_release_year` 置于第 2 位并由 `LibraryBrowseViewModel` 直连 Room Paging 3）与 `GENRE_ALBUMS` 全部专辑入口均已统一接入 `onOpenAlbumWithAnchor` 缩放展开/收缩与实时未裁剪锚点追踪；`ALL_ARTISTS` / `ALL_ALBUMS` / `GENRE_ALBUMS` 均接入提升的 `LibrarySubPageScrollStates`，仅在排序或流派真正变更时重置位置，返回严格保留偏移；「已下载与缓存」入口直达 `ModalOverlay.DOWNLOADS`；接受 `handleSystemBack`）、`ui/SearchScreen.kt`（彻底移除旧版重复悬浮搜索条，与底栏内置持久搜索胶囊 4 态联动：`!isSearchActive` 时呈「搜索」大标题 + 2 列流派浏览卡片（不触发底栏滚缩）；点底栏搜索框后平滑交叉淡变切入活跃搜索态 `isSearchActive`——空词展示「最近搜索 + 清除」纵向列表，非空词展示作用域筛选胶囊与在线 `search3`/离线 `FTS4` 分组结果；滑动列表、点击空白或按返回收起软键盘后保持在活跃搜索态并由底栏呈现 `[回原Tab圆钮] + [搜索框] + [✕]` + MiniPlayer；点 `✕` 清空并返回浏览态；触发播放后记录 `clearSearchQueryOnNextOpen` 下次进入自动清词）、`ui/OnboardingServerScreen.kt`（提供 Navidrome/OpenSubsonic 服务器表单、「本地音乐模式」与顶部并列「导入备份」入口，支持重装/换签名后在首次启动直接一键导入 v2 备份并恢复全部在线服务器与凭据）、`ui/ServerManagementSheet.kt` & `ui/AddServerScreen.kt`（`ServerManagementSheet` 聚焦展示与管理已保存远端服务器及本地多目录监听卡片，支持顶栏/显著入口进入独立子页面 `AddServerScreen` 添加在线服务器、支持 `+ 添加文件夹`、「重新扫描」及硬隔离一键切换，并接受外部 `LazyListState`；`AddServerScreen` 完整接入 `imePadding()` 与焦点自动滚入可视区，避免输入用户名、密码或服务器地址时被软键盘遮挡）、`ui/SettingsCenterSheet.kt` & `ui/settings/`（`SettingsValueControls.kt`、`AudioSettingsSections.kt`、`SettingsCacheQuotaBlock.kt`、`SettingsBackupSection.kt`、`BackupViewModel.kt`、`CustomAvatarSettingsSection.kt`（经 `pi-web` 协作新增「用户头像」卡片：支持 Android `PickVisualMedia(ImageOnly)` 从图库选图导入及一键「恢复默认头像」与实时无障碍反馈）、`CustomFontSettingsSection.kt`）与 `ui/local/LocalScannerSettingsSection.kt`（统一设置交互与精简信息层级：`SettingsChoices` 提供 `48dp` 无障碍最小触控高度与 `Role.RadioButton` 语义并经 `includingCurrent` 保留历史非预设值，`SettingsSlider` 收口拖拽草稿/松手提交/一键重置与实时无障碍 `stateDescription`；「外观」分区提供 `主题模式`、「底栏模糊程度」滑块（`0..32 dp`，默认 `10 dp`）与「应用图标」双图标切换（`LauncherIconSwitcher.kt` 接入 `assets/WeiloX-8MAN-Icon-Pack/`，默认 `EIGHT_MAN` `.Launcher8Man` + 备用 `RED` `.LauncherRed`，`fromNameOrDefault` 向下兼容旧 `PIXEL_04B`，预览格按 Android Adaptive Icon `108/72 = 1.5x` 视口渲染与桌面一致）；「字体」分区提供当前字体状态、中英文与数字实时预览、SAF `.ttf`/`.otf` 导入与「恢复默认」；「在线播放音质」与「播放效果」分离卡片，Wi-Fi 与移动网络默认 `原画直出`；「存储与缓存」集中提供歌曲/图片双配额与带 `LiveRegionMode.Polite` 异步用量回读的独立清理；「备份与恢复」由独立 `BackupViewModel` 收口 `BackupState` 状态机、进度条、导入覆盖二次确认与清晰失败提示，并复用于引导页与设置页；移除当前音乐来源增加二次确认弹窗，并接受提升的 `LazyListState`）、`ui/OpenSourceLicensesScreen.kt`、`ui/AppleMusicContextMenus.kt` & `ui/common/ShareMediaHelper.kt`（提供纯函数构建器 `buildSongMoreMenuSpec`、`buildAlbumMoreMenuSpec` 与 `formatLyricsControlsSubtitle`，并在全应用 **14 处**菜单与快捷入口完整贯通「新建播放列表 / 添加到播放列表」流程：`header = null` 无右箭头，歌曲菜单为 `[添加 | 喜爱 | 共享]` → `添加到播放列表` → `前往专辑`/`前往艺人`/`查看制作人员`/`分享歌词`，且在播放页歌词视图（竖屏/横屏 `isLyricsMode == true`）按需在 Group 2 追加 **`"歌词控件"`**（`id = "lyrics_controls"`，动态副标题如 `"译 · 音 · +0.2s"`），非歌词视图保持原菜单不变；专辑菜单为 `[添加 | 喜爱 | 共享]` → `添加到播放列表` → `插播`/`随后播放`；`ShareMediaHelper` 负责格式化歌曲/专辑分享文本、写入剪贴板并调起 `Intent.ACTION_SEND` 系统分享选择器；`LibraryBrowseViewModel` 同步提供路由级 `toggleFavoriteAlbum`、`playAlbumNext`、`playAlbumLater`）
  - `ui/AlbumDetailScreen.kt`、`ui/AlbumMetadataFormatter.kt`、`ui/ArtistDetailScreen.kt`、`ui/PlaylistDetailScreen.kt`、`ui/navigation/AlbumZoomTransitionState.kt` & `AlbumZoomTransitionHost.kt`：专辑/艺人/歌单三页顶部越界下拉均接入 `Modifier.amElasticPullStretch`（非缩放模式）与 `amTrackRowPressIndication` 无涟漪整行按压高光；`AlbumMetadataFormatter.kt` 负责多分隔符曲风拆分去重并严格截断为**最多 2 个曲风**（`曲风1 / 曲风2`）及统一无损音质徽章与脚注文案；`AlbumDetailScreen` 采用与明暗模式完全解耦的**纯色沉浸封面底色** `AmImmersiveColorBackdrop`（无渐变），并依据 `albumBackdrop.isLightBackdrop` 动态切换整页前景与状态栏图标（经 `AppleMusicAppShell` 的 `AlbumBackdropPolarityRegistry` + `AdaptiveAppShellSystemBarEffect`：浅色沉浸底用深黑文字 + 纯黑播放大胶囊配白字 + 浅色磨砂顶栏胶囊配深黑图标 + 深色状态栏图标；深色沉浸底用纯白文字 + 纯白镂空播放胶囊 + 暗色通透顶栏胶囊配白图标 + 浅色状态栏图标）、左上 `44.dp` 液态玻璃返回圆钮 `<`、右上合并 `104×44.dp` `[Share | •••]` 胶囊、居中 `67.7%` 屏宽 G2 超椭圆封面（`240..304.dp`）、元数据行直接复用 `NowPlayingIcons.Lossless`（`17×10.dp`）、操作栏 `[48dp ⇄]` + `[160×48dp ▶ 播放]` + `[48dp +/✓]`、可选 2 行可折叠专辑简介（末行平滑淡出 `"更多"`）及 `52.dp` 曲目行；`AlbumZoomTransitionState` / `AlbumZoomTransitionHost` 落地 `unclippedBoundsInRoot()`（`localToRoot(0,0)` + `localToRoot(w,h)`）与 `visibleBoundsInRoot` 双矩形锚点追踪、`AnalyticViewportClipShape` 内嵌滚动容器视口平滑裁剪、与 `AlbumDetailScreen` 对齐的默认 Hero 几何（`statusBars + 74.dp`、上限 `304.dp`）、通过 `DisposableEffect` 追踪 `album_hero` 组合状态并按 `heroVisibleTopBoundaryPx = statusBars + 50.dp` 判定滚动关闭交叉淡入淡出（避免滚动后返回弹出整张封面），以及 Layer 3 等比中心裁剪 `AnalyticZoomCardShape`（描边由真实源卡描边平滑过渡至 `heroBorderColor` 消除落地白边闪灭）+ Layer 3b 精选卡片 `HeroAlbumCardEditorialOverlay` 同尺寸平滑淡出/回归（保持主页「为你精选」竖图卡片第 0 帧像素级一致且无拉伸或换行跳动），配合 `CLOSING` 起手即释放状态栏深浅色控制权、视觉落定早收尾（`runClosingSpringsWithEarlySettle`）及 `AppShellBrowseHost` `onPreScroll` 联动在收尾滚动首帧立即释放浮层；`ArtistDetailScreen` 严格逐帧对齐参考视频（`歌手页详细情况.mp4`）——全宽 1:1 艺人 Hero 顶满状态栏配左下 `34.sp` ExtraBold 艺名与右下 `40.dp` 红色圆形播放键、下方回归洁净浅/深 `bgCanvas` 画布并整体包裹于 `.liquidGlassSource(activeGlassBackdrop)`（同步将 `BrowseRoute.ArtistDetail` 移出强制深色状态栏）、悬浮自适应 `42.dp` `<` 与 `98×42.dp` `[☆ | •••]` 液态玻璃顶栏、Hero 下方仅展示 `"专辑"` 2 列网格（默认 `RELEASE_YEAR_DESC` 从新到旧，无单曲/其他分区），并在 `AppShellNavigationState` 中以有界 LRU `BrowseDetailScrollStates` 按路由栈 `entry.id` 跨 push/pop 保活 `LazyListState` 滚动位置与排序偏好，点击与长按菜单均走 `onOpenAlbumWithAnchor` 缩放展开。
- **全屏播放页 (`ui/PlayerSheetScaffold.kt`, `ui/player/`)**：
  - `ui/PlayerSheetScaffold.kt`（轻量兼容桥接层：`typealias PlayerSheetState = MiniPlayerSheetState`，`PlayerSheetOverlay` 与 `PlayerSheetMotionMath` 均直接转发至独立模块 `:core:miniplayer` 的 `UnifiedMiniPlayerHost` 与 `MiniPlayerMorphEngine`）
  - `ui/navigation/BrowseBackStack.kt`（防嵌套浏览返回栈：`Album A → Artist X → Album A` 精准回卷去环、`Album A → Artist X → Album B` 自动驱逐同族旧详情页避免深层嵌套积压，并在弹出时同步恢复目标页 ViewModel 状态）
  - `NowPlayingFullScreen.kt` & `NowPlayingGoToSheet.kt`（展开态将 `FluidArtworkBackground` 上的 `activeNowPlayingBackdrop` 透传至内部控件 `LocalLiquidBackdrop`，同时在全屏播放页根 `Box` 维护独立 `nowPlayingMenuBackdrop` 专供歌曲更多菜单与「前往」菜单折射采样；顶部把手 `54×5.dp @ 0.40f`；全列统一 `NOW_PLAYING_HORIZONTAL_PADDING = 26.dp` 与基于屏幕高度自适应的 `NowPlayingConsoleMetrics.forPortraitStageHeight`；竖屏三态（Controls / Lyrics / Queue）共享底部常驻 `NowPlayingPlaybackConsole` 零跳变；播放页主控台 `NowPlayingTrackInfoRow`（竖屏/横屏）与紧凑顶栏 `NowPlayingCompactHeader` 的歌名/歌手区域均直接挂载 `Modifier.liquidMenuTrigger`（关闭 `drawBuiltInBloom = false` 去除外围胶囊底板与光晕框，采用左中锚定纯文字按压反馈 `alpha 1.0f → 0.55f` / `scale 1.0f → 0.98f`，`TransformOrigin(0f, 0.5f)`；右侧 `•••` 按钮触发胶囊保持不变），支持轻点展开、按压拖拽即开并连续手指滑选「前往专辑」/单或多艺人「前往艺人」松手跳转，复用 `showNowPlayingGoToMenu` + `LiquidMenuOverlayHost` + `GoToTransitionGate` 与 `RouteDetailStateCache` 实现 `t=0ms` 预热与跨专辑零闪现跳转；底部 `NowPlayingBottomDock` 精简为 **3 枚纯图标按钮**（歌词 / 播放设备与音效 `AirPlayOutput` / 待播清单，居中分布 `23.1% / 50.0% / 76.9%`；点按中央编码徽章查看技术详情，`•••` 菜单中的「查看媒体信息」显示曲目资料）；歌词视图（竖屏与横屏）移除底部常驻 `LyricsBottomControls` 工具栏以释放干净歌词视口（`showInternalBottomControls = false`），改由右上角 `•••` 菜单中的 **`"歌词控件"`** 唤起挂载于根叠层的液态玻璃 `LyricsControlsSheet`（联动 `LyricsControlsAutoHide` 阻塞计时、`isSubViewActiveForSheet` 折叠防碰撞与 `BackHandler` 优先关闭）；竖屏全高 `NowPlayingLyricsSlot` 置于底部统一控台叠层之下实现焦点模式零锚点跳动）
  - `NowPlayingIcons.kt`（专职播放页的矢量图标集：`StarOutline`/`StarFilled`、`MoreHorizontal`、三波纹交错 `Lossless`、`SkipTriangle`/`SkipNext`/`SkipPrevious`（`W:H = 1.679` C1 圆角）、`Pause`（`W:H = 0.75`）、`Play`、`VolumeLow`、`VolumeHigh`（三波纹）、`LyricsBubble`/`LyricsBubbleFilled`（EvenOdd `99` 镂空）、`AirPlayOutput` 与 `QueueList`）
  - `NowPlayingControlsView.kt`、`PlayerMediaInfo.kt`、`PlayerMediaInfoRows.kt` & `AudioQualityDialog.kt`（导出可复用 `NowPlayingPlaybackConsole`、`NowPlayingProgressSection`（`7.dp` 弹性进度条 + 等宽时间戳 + `20.dp` 音频编码徽章，冷启暂停与播放态均显示具体英文音频编码/格式名称，如 `M4A`、`AAC`、`FLAC`、`ALAC`、`MP3`、`Opus`、`Vorbis`、`WAV`、`DSD` 等，缺省英文兜底 `"Audio"`、彻底移除「技术详情」与中文「无损/高解析度无损」徽章；`E-AC-3 JOC`、`AC-4 IMS`、`AC-4 A-JOC` 与 Atmos 信号统一显示 `NowPlayingIcons.DolbyDoubleD` 符号 + 前粗后细 **`Dolby`**（`Bold`）**`Atmos`**（`Light`），未探测的 `.m4a` 容器诚实展示 `M4A` 避免误判 `ALAC`；点按展开的 `AudioQualityDialog` 头部同步呈现编码胶囊并在冷启暂停态清晰展示源格式与「解码状态：等待起播」/「预计播放输入」）、`NowPlayingTransportRow`（`42/46/42.dp` 播控）与 `NowPlayingVolumeRow`；竖屏大封面采用上偏置排版与 `420.dp` 上限并与标题/进度/音量列左右齐平）
  - `NowPlayingCompactHeader.kt`（`58dp` 紧凑顶栏与 `32.dp` 无外框磨砂星标/`•••` 圆形按钮 `CircularArtworkPillButton` / `CircularArtworkMenuTriggerButton`，`dynamicRole = null` 精确呈现 `0.14f` 静息 / `0.26f` 收藏填充；仅对非封面的文字+按钮兄弟 `Row` 施加 Stage 1 渐进归位以保持封面零漂移）
  - `NowPlayingQueueView.kt` & `NowPlayingDetailMotionMath.kt`（4 枚高对比液态玻璃切换胶囊 `QueueModeGlassPill` / `QueueModeTextGlassPill`，右上角淡入默认点击切换 `0s ↔ 3s`；头部「继续播放」采用 `weight(1f)` + 单行省略确保长来源标题永不挤压右侧「播放历史 (N)」胶囊换行；历史记录行支持点击回播；无边框 `48dp` 曲目行以跨分区稳定 `queueItemId` 键配合 `animateItem` 弹簧换位、右侧三横线拖拽柄 1:1 跟手抬升/零跳变中点交换/顶底边缘自动滚动与松手弹簧归位；`NowPlayingDetailSwitchMath` 驱动竖屏与横屏歌词页 ↔ 播放列表页双向连续 C0/C1 交叉淡入淡出与轻微视差平滑过渡）
  - `AudioQualityDialog.kt`、`PlayerExtrasSheet.kt`（睡眠定时/变速变调/5 段 EQ）、`ui/lyrics/LyricsViewModel.kt`（薄 Hilt ViewModel 桥接层，串联 `:core:lyrics` 与 `:core:lyrics-ui` 的 `LyricsUiState`，`currentPositionMs()` 读取 `PlaybackController.currentInterpolatedPositionMs()` 单调插值时钟）
- **系统生态 (`widget/`, `shortcuts/`, `backup/`)**：`widget/AmGlanceWidget.kt` & `AmWidgetReceiver.kt`（2×2 & 4×2 零定时器事件驱动小组件）、`shortcuts/AmAppShortcuts.kt`（配合 `res/xml/shortcuts.xml`）、`backup/BackupManager.kt` & `backup/BackupTransfer.kt`（SAF JSON 备份与统一导入/导出执行器：v2 完整迁移全部在线服务器配置、TOFU 指纹、能力缓存及明文密码/API Key，并在恢复设备经 `DataStoreServerRepository` 重新 Keystore 加密落盘；向下兼容 v1 仅恢复偏好设置）
- **Debug / Release 源集隔离**：
  - `app/src/debug/.../debug/`：`DebugPerfHudOverlay.kt`（JankStats 实时帧率 + 展开面板）、`DebugEventRecorder.kt`（300 条环形操作缓冲 + 崩溃落盘 `cacheDir/debug_logs/`）、`DebugLogViewerDialog.kt`、`motionlab/MotionLabHost.kt` & `MotionLabScreen.kt` & `MotionLabScenes.kt`
  - `app/src/release/.../debug/`：同名空操作/直通桩（`DebugEventRecorder.kt`、`DebugPerfHudOverlay.kt`、`motionlab/MotionLabHost.kt`），R8 Full Mode 下完全内联消除（0 字节残留）
- **Baseline Profile**：`app/src/main/baseline-prof.txt`（覆盖 `core/liquidglass`、`core/designsystem`、`kyant.backdrop` / `kyant.capsule` / `kyant.shapes` / `local` / `coil3` 与核心播放页面，已移除死 `haze` 规则，AGP 自动编译打包至 `assets/dexopt/baseline.prof`）

### 4.12 `:benchmark`（`com.amplayer.navidrome.benchmark`）

- `BenchmarkJourneys.kt`：目标包 `com.amplayer.navidrome` 与弹性 UIAutomator 关键旅程封装
- `BaselineProfileGenerator.kt`：基于 `BaselineProfileRule.collect(..., includeInStartupProfile = true)` 覆盖四大热路径（冷启动、主页/资料库滚动、MiniPlayer 展开、实时歌词与队列切换）
- `StartupAndMotionBenchmark.kt`：基于 `MacrobenchmarkRule` 采集冷启动（`CompilationMode.None` vs `BaselineProfileMode.Require`）、温启动 `StartupTimingMetric` 与 120Hz `FrameTimingMetric`

---

## 5. 五条端到端核心业务流

### 5.1 认证、子路径归一化、TOFU 自签证书与 LAN→WAN 故障转移

1. 用户在 `OnboardingServerScreen` / `AddServerScreen`（由 `ServerManagementSheet` 进入）输入主地址（如 `https://music.example.com/navidrome`）、可选备地址与认证方式（`MD5 密码` 或 `API Key`），或直接从首次启动引导页导入 v2 备份恢复全部已保存服务器。
2. `SubsonicUrlNormalizer` 规范化协议头与反向代理子路径（保留 `/navidrome` 前缀，统一拼接 `/rest/<endpoint>.view`），阻止裸 HTTP 除非用户显式勾选允许明文。
3. 首次连接自签名 HTTPS 时，`TofuTlsManager` 拦截不受信任证书并抛出携带 SHA-256 指纹的确认异常；用户确认后将指纹持久化到 `ServerConfig.pinnedCertSha256`，由共享 `OkHttpClient` 的自定义 `X509TrustManager` 按主机校验。
4. `DefaultSubsonicApiClient` 先调用 `getOpenSubsonicExtensions` 探测服务端能力（`formPost`、`songLyrics >= 2`、`transcodeOffset`、`apiKeyAuthentication`）。
5. 每次请求经 `SubsonicAuthGenerator` 生成全新随机盐 `s` 与 `t = md5(password + s)`（或 `apiKey`），凭据仅存于 Keystore AES-GCM 加密的 `DataStoreServerRepository`；当主 URL（LAN）超时或连接失败时，`ServerEndpointResolver` 自动无缝故障转移至备 URL（WAN）并缓存健康路由。

### 5.2 Room v4 SSOT + Paging 3 + FTS4 搜索 + Coil 3 去盐封面缓存

1. **分页与 SSOT**：UI 永远只观察 `Room` 表的 `Flow` / `PagingData`（`OfflineFirstLibraryRepository`）。专辑列表经 `AlbumRemoteMediator` 按 `(serverId, listType)` 维护 `RemoteKeyEntity` 偏移量，联网拉取后在单个 Room 事务内原子写入 `albums`、`album_list_entries` 与关联表，避免刷新闪烁。
2. **混合搜索**：输入关键词后，`SearchCoordinator` 立即通过 `FtsQuerySanitizer` 清洗特殊符号并查本地 `songs_fts` / `albums_fts` / `artists_fts`（毫秒级首屏结果），同时异步请求服务端 `search3` 合并去重并回填本地库。
3. **Coil 3 去盐 3+1 级封面缓存**：
   - OpenSubsonic 的 `getCoverArt` 每次请求带不同随机盐 `s`/`t`，若直接以 URL 作缓存键会导致命中率归零。
   - 本项目使用不可变描述符 `SubsonicCoverRequest(serverId, coverArtId, tier)` + `SubsonicCoverKeyer` 生成完全剥离鉴权参数的稳定键 **`cover:<serverId>:<coverArtId>:<sizePx>`**，仅在真正发起网络请求的 `SubsonicCoverFetcher` 内部动态拼接认证 URL。
   - 四档解码策略：`THUMBNAIL_240`（`RGB_565` + Hardware）、`GRID_400`（Hardware）、`DETAIL_640`（Hardware）、`AMBIENT_64`（`64×64` `ARGB_8888` 软件位图专供 HCT 取色与 AGSL 流体背景）。

### 5.3 Media3 三级音频路由、DSP 管线与离线同步闭环

```mermaid
flowchart LR
    REQ["PlaybackStreamUri (Logical URI)"] --> ROUTE["UnifiedAudioDataSourceFactory"]
    ROUTE -->|"1. Local file exists"| FILE["FileDataSource (filesDir/offline_downloads)"]
    ROUTE -->|"2. OfflineMode=true & no file"| CACHE_OFF["SimpleCache Read-Only (0 Network Probe -> Fast Fail)"]
    ROUTE -->|"3. Online & Cache Enabled"| CACHE_ON["SimpleCache (cacheDir/audio_stream_cache)"]
    CACHE_ON -->|"Cache Miss"| NET["@StreamingOkHttpClient (25s ReadTimeout + NAS 1/2/4/8s Retry)"]
    ROUTE -->|"4. timeOffset>0 or Quota=0"| NET

    FILE --> EXO["ExoPlayer (12MB LoadControl + ReplayGainAudioProcessor + CrossfadeEngine)"]
    CACHE_OFF --> EXO
    CACHE_ON --> EXO
    NET --> EXO

    EXO -->|"Start/Resume NowPlaying / Monotonic Elapsed Submit"| SCROB["ScrobbleTracker (WeiloXScrobble)"]
    SCROB -->|"Persist-First + Online"| API["SubsonicApiClient.scrobble"]
    SCROB -->|"Offline / Retry"| DBQ["Room v4 pending_scrobbles & pending_star_mutations"]
    DBQ -->|"WorkManager NetworkType.CONNECTED"| WORKER["OfflineSyncWorker -> Batch Replay & Reconcile"]
```

- **双层存储绝不混淆**：永久下载落盘于 `filesDir/offline_downloads/`（`OfflineRangeDownloader` 采用 `.part` + HTTP `Range` 断点续传，且命中完整 `SimpleCache` 时直接本地零流量拷贝）；边听边存位于 `cacheDir/audio_stream_cache/`，清理缓存绝不误删永久下载曲目。
- **转码寻址与音质保障**：服务端支持 `transcodeOffset` 时，`TranscodeOffsetSeekController` 在拖动转码流时注入 `timeOffset` 并结合 `DurationInjectingMediaSource` 保持总时长与进度条精确；`ReplayGainAudioProcessor` 在音频渲染器链路内执行实时 PCM 增益与峰值防削波；`CrossfadeEngine` 通过副 ExoPlayer 实例实现无缝交叠淡变。
- **弱网与断网兜底**：`NasResilientLoadErrorPolicy` 为 NAS 休眠唤醒提供 `1s → 2s → 4s → 8s` 4 次退避；断网期间播放记录与收藏操作均写入 `pending_scrobbles` / `pending_star_mutations`，恢复联网后由 `OfflineSyncWorker` 按原始时间戳补发。

### 5.4 歌词多源回退、物理排版与双 5 秒焦点模式

1. **检索与缓存**：`LyricsViewModel` 监听当前播放曲目变化，调用 `DefaultLyricsRepository`：先读 Room `song_lyrics_cache`（保留单曲 `userOffsetMs`；若仅存在 `formatVersion = 0` 的偏移占位行则不跳过远端拉取）；缓存未命中时，按 `priority` 升序遍历 Hilt `@IntoSet` 注入的所有 `LyricsProvider`（`OpenSubsonicLyricsProvider` → `EmbeddedTagLyricsProvider` → 可选 `AmllTtmlDbLyricsProvider` → 可选 `LrcLibLyricsProvider`），经 `LyricsParserRegistry` 统一解析为 `LyricsTrack` 并由 `LyricsInterludeInjector` 注入长间奏点后持久化。
2. **120Hz 零重组逐字渲染、波浪级联弹簧与景深模糊**：
   - `AppleMusicAppShell` 将 `lyricsViewModel::currentPositionMs` 封装为稳定函数引用 `PositionProvider` 传入 `AppleMusicLyricsView`，**绝不把高频毫秒时间戳放进 Compose `State` 触发整棵树重组**。
   - `LyricsSpringPlacement` 在 `LookaheadScope` 内经 `ApproachLayoutModifierNode` 为每行歌词提供近临界阻尼渐近弹簧位移（$\zeta = 0.90,\ k = 165$），向前自动换句施加精确 `+50ms`/行自上而下波浪级联延迟（上限 8 步 = `400ms`，手动拖拽/Snap/卸载即时取消）；近距滚动采用 `scrollBy` 驱动柔和级联，跨屏远跳（$\ge \text{visibleLineCount} + 2$）执行 `120ms/180ms` 淡变重置。
   - `LyricsDepthBlurPool` 对 API 31+ 提供 `0.5px` 量化 **`96` 槽** `BlurEffect(r, r, TileMode.Clamp)`（覆盖 `0.5px..48.0px`，按密度换算定向景深模糊阶梯 `d<=-2: 7.5..9.5dp / d=-1: 4.8dp / d=0: 0dp / d=+1..+5+: 2.8..10.0dp`），结合校准 `BlendMode.Plus` 透明度阶梯、`CompositingStrategy.Auto` 活跃行零多余 FBO、非对称入焦 `200ms` / 退焦 `150ms` 时长、`0.975f ↔ 1.0f` 左/右边缘锚定缩放、`KaraokeWordText` 零 `saveLayer` 扫字管线（全唱/未唱纯色快路径 + 边缘 1–2 词双槽乒乓 API 33+ AGSL `RuntimeShader` 解析 smoothstep / API 29–32 `LinearGradient + Matrix` 回退 + 固定模糊半径 48/64 级平滑调光）以及 `InterludeDotsRow` 零分配自适应节拍间奏三倒计时点。
3. **严格解耦的双 5 秒状态机与液态玻璃「歌词控件」浮层**：
   - **手动浏览自动回位（`LyricManualScrollState`）**：用户拖动歌词时瞬时清零全屏离焦模糊并提亮非焦点行至 `0.72f`，同时与惯性滑行并发运行 `5000ms` 宽限计时器；二次拖拽取消旧计时，点击任意歌词行立即 Seek 并恢复自动跟随。
   - **控件自动隐藏与「歌词控件」浮层（`LyricsControlsAutoHide` + `LyricsControlsSheet`）**：竖屏与横屏歌词视图均移除底部常驻 `LyricsBottomControls` 以释放干净歌词视口（`toolbarClearancePx = 0f`），改由右上角 `•••` 菜单「歌词控件」唤起半透明液态玻璃 `LyricsControlsSheet`（翻译/音译、不关闭面板的实时时间偏移调校、分享与重刷歌词）；播放且无模态弹窗/菜单/歌词控件面板拦截时运行独立 `5000ms` 计时器（或响应纵向预滚 `< -10f` 隐藏 / `> 10f` 显现、下半屏轻触切换），隐藏时通过 `controlsFadeShift`（`0f ↔ 0.6f`，`ζ=1f, k=405f/105f`）将 `appleMusicLyricsControlsFadeRange` 平滑推至视口底部（`72dp → 132dp`），使后续歌词无缝填充回收空间且活跃行 Y 坐标零跳动。

### 5.5 核心转场体系、确定性导航防卡屏、纤薄双通道底栏与统一 Liquid Glass 链路

1. **确定性双层导航引擎与快速返航零卡屏（`IosParallaxNavTransition.kt` + `AppleMusicAppShell.kt`）**：
   - 使用 `IosNavTransitionState<T>` 双层 `Animatable` 管线统一渲染活跃层与退场层，单调锁定顶层移动页 `zIndex = 1f` 与底层页 `0f`，在中途 Push ↔ Pop 打断时以 `pendingStartProgress = 1f - currentProgress` 像素级平滑折返，并对退场层在 `PointerEventPass.Initial` 拦截幽灵点击。
   - `AppleMusicAppShell` 为每条路由分配单调递增 `NavStackEntry(id, route)` 唯一键与 `280ms` 重复入栈防抖，集中维护唯一 `BackHandler` 消除多子页返回监听碰撞；通过 `ListenNowScrollStates` 保留主页纵向与全部横向轮播位置；页面进出保留底栏当前展开/紧凑态，且详情页与底栏在导航和形变期间均保持液态玻璃连续通透而不降级为静态白底。
2. **果冻物理单容器共享封面转场、光学玻璃一致交接与背景虚化（`:core:miniplayer` + `PlayerSheetScaffold.kt` + `AppleMusicAppShell.kt`）**：
   - 维护唯一 `MiniPlayerSheetState`（`Animatable<Float>`），手势松手将垂直指速归一化为 `initialVelocity`（钳制在 `[-6.5f, 6.5f]`）注入基于 `AmJellyPhysics` 的果冻弹簧：`MiniPlayerExpandProfile(ζ=0.80, k=114)`（主扩张 `~310–340ms`）、`MiniPlayerCollapseProfile(ζ=0.745, k=118)`（主下落 `~325ms` + 柔和 Q 弹落定）与慢拖/半途放弃快落定 `MiniPlayerQuickSettleProfile(ζ=0.88, k=280)`，任意帧点击/拖拽零跳变打断接管。
   - `MiniPlayerMorphEngine` 驱动非对称四边果冻形变与双向中途渐进编排：展开期 `miniChromeAlpha ∈ [0.00, 0.24]` 淡出、流体背景 `[0.16, 0.68]` 渐显、播放页控件经 `LocalMiniPlayerContentRevealProvider` 在 `[0.42, 0.88]` 错峰纯 GPU 上浮归位（绝不位移/缩放封面祖先链）；回缩期播放页控件 `[0.94, 0.52]` 干净退场、背景 `[0.72, 0.18]` 退回常态透明玻璃、底栏 `[0.58, 0.18]` 推回归位、目标形态迷你控件（共用 `MiniPlayerChromeContent`，实时同步 `compactMode`/`isBuffering`/`hasNext`，零 `scaleX` 拉伸）在 `[0.54, 0.14]` 平滑显现。
   - 光学玻璃、封面与跑马灯零闪烁交接：独立局部 G2 `ContinuousRoundedRectangle`/`AmShapes.Pill` 玻璃容器在 `p → 0` 平滑启用与 `MiniPlayerBar` 一致的 `vibrancy + blur(LocalAmBottomBarBlurRadiusDp) + lens(12dp*w, 22dp*w) + Highlight(0.65dp, 45°)` 与 `primaryFill` 底色（默认 `10 dp`，支持用户在设置中 `0..32 dp` 自定义且 `0 dp` 安全跳过模糊），并消费 `frame.containerJelly`；`finalizeCollapseHandoff` 同帧原子切换 `hideRestingMiniPlayer=false` 与 `isMorphMounted=false` 彻底消除双层叠暗；共享封面热缓存 `THUMBNAIL_240` 打底 + `DETAIL_640`（`crossfade=0`）杜绝首帧镂空，G2 圆角与 `1.dp/uniformScale` 描边平滑插值；`marqueeResetEpoch` 在回缩交接时将常态栏跑马灯复位至 `0f`；展开期间 Layer 0 在 `amLiquidGlassSource` 外侧施加量化 GPU 渐进模糊（API 31+ 最高 `16.dp`，`scale=1.0f`，静息 `renderEffect=null`）。
3. **播放页 Controls ↔ Lyrics/Queue 竖屏三态统一控台与单封面连续形变（`NowPlayingFullScreen.kt`）**：
   - 竖屏模式由 `detailProgress`（`ζ=0.94f, k=210f`）驱动单枚共享封面在 `NowPlayingControlsView` 大封面与 `NowPlayingCompactHeader` `58dp` 缩略图之间插值边界与连续圆角（`lerp(12f * heroVisualScale, 8f, p)`）；三态（Controls / Lyrics / Queue）共享底部唯一常驻 `NowPlayingPlaybackConsole`（含进度条、统一 `38/44/38.dp` 播控、`NowPlayingVolumeRow` `17.dp` 音量条，`24.dp` 边距与 `10.dp` 间距），仅竖屏歌词态受 `LyricsControlsAutoHide` 自动隐藏，切换零重建、零缩水、零位移。
   - 底部 4 枚 Dock 按钮全量采用纯图标设计（歌词激活态切换 `AmIcons.LyricsBubbleFilled`）；歌词工具栏与浮层全面升级为 `AmLiquidGlassButton` / `amGlassSurface` 与新 `AmIcons`（`Minus`/`Plus`/`Share`/`Play`）；Queue 子视图采用 `BlendMode.DstIn` 垂直边缘渐隐遮罩、4 枚高对比切换胶囊（单曲循环 `AmIcons.RepeatOne`）、无边框 `48dp` 曲目行（`AmIcons.Close` 移除键）并共用常驻底部控台。
4. **双通道重叠弹簧 MiniPlayer 与全向拉伸液态按压透镜（`AmMiniPlayerChromeMotion.kt` + `AmBottomChrome.kt` + `AmBottomTabCapsule.kt`）**：
   - `AmSplitGlassBottomDock` 采用 1:1 像素校准几何（展开态 `tabBarHeight = 60.dp`、`miniPlayerHeight = 48.dp`、`bottomChromeGap = 8.dp`、`bottomMargin = 4.dp`；收起态左侧活跃圆钮、居中 MiniPlayer 与右侧搜索圆钮严格齐高 `48.dp` 并配统一 `8.dp` 间距），通过单一常驻胶囊 `MiniPlayerBar` 配合 `AmMiniPlayerChromeState` 双通道弹簧完成「常规双层 ↔ 滚动内联紧凑」无闪烁形变：
     - **收起（Regular → Inline）**：X/宽度通道先行（`ζ=0.72, response=0.36s`），延迟 `50ms` 后 Y+X 通道收束（`ζ=0.76, response=0.42s`）。
     - **展开（Inline → Regular）**：Y/高度通道先行（`ζ=0.72, response=0.30s`），延迟 `50ms` 后 X+Y 通道收束（`ζ=0.72, response=0.36s`）；短距位移（`<= 15dp`）退化为单段临界阻尼 `1.0 / 0.30s`，且中途反向自动继承瞬时速度（`ContinuityChannel`）。
   - `AmLiquidGlassPrimaryTabCapsule` 将外层背景与前景透镜分离：静息态由同一 `760ms` 事件驱动 `AdaptiveDockBackdropState` 同频驱动胶囊底色、静息遮罩/描边与底部渐变阴影（浅色白底冷灰选中胶囊 `#1C1C22`，暗/彩色内容平滑切至亮透遮罩）；按压及 X/Y/斜向全向拖拽时经 `computeSlidingLensBackdropAlpha` + `resolveSlidingLensBlurDp` 平滑升格上层折射透镜（溢出胶囊上下边界，同步带动外层胶囊壳体 `1.085x` 全向弹性扩张与 `±10.dp` X / `±6.dp` Y 位移耦合），松手时 `pressProgress` 沿临界阻尼 `ζ=1.0f, k=280f` 单调归零杜绝二次反弹闪窗，外框位移沿 `ζ=0.58f, k=260f` 弹性回正；MiniPlayer 胶囊支持垂直轴锁展开与水平左/右滑动切歌。
5. **独立 `:core:liquidglass` 引擎、实时光学折射与安全守卫（`LiquidGlassTuning.kt` + `LiquidGlassTier.kt` + `LiquidGlassSafety.kt` + `LiquidBackdropHost.kt` + `LiquidGlassLensPrimitive.kt` + `LiquidSlidingLens.kt` + `LiquidTouchMath.kt` + `LiquidGlassButton.kt`）**：
   - **统一渲染策略与系统分级回退**：产品界面移除「标准 Haze」与「轻省静态」手动档位，且彻底移除死依赖 `dev.chrisbanes.haze`；API 33+ 统一经 `:core:liquidglass` 私有封装的 `kyant0:backdrop:1.0.6` 运行实时光学折射透镜、轻模糊与色散（`LIQUID_GLASS_BACKDROP`），API 29–32 自动优雅回退为半透明动态着色静态磨砂（`FEATHER_STATIC`）。所有下游模块仅操作不透明句柄 `LiquidBackdrop` 与高层原语（`liquidBackdropSurface` / `liquidSlidingLens` / `liquidGlassSurface` / `LiquidGlassButton`），零 `com.kyant.backdrop.*` 泄漏。
   - **分层本地 `LiquidBackdrop` 防自递归采集**：`AppleMusicAppShell` Layer 0 供底栏/MiniPlayer 折射；专辑/艺人/歌单详情页各自拆分底层背景 `LiquidBackdrop` 与滚动层 `LiquidBackdrop`；全屏播放页展开态将 `FluidArtworkBackground` 作为 `nowPlayingBackdrop` 向下透传至 `LocalLiquidBackdrop`。
   - **四通道方向性按压物理与集中调参**：`LiquidTouchMath` / `LiquidButtonState` / `LiquidInteractiveHighlight` 将一次按压/拖拽拆分为四个解耦通道——① 经本体位移反向补偿的零延迟指尖径向高光与边缘方向提亮（亮度全量收口于 `LiquidPressHighlightTuning` / `masterBrightnessScale`）；② 玻璃轮廓原地微胀及随拖拽方向拉伸与正交泊松变细；③ `tanh` 阻尼饱和的本体微移；④ 前景文本/图标位移严格限制在 `<= 0.30x`（默认 `0.24x`）。支持松手柔弹回正与中途无缝二次接管、减弱动态 `0.28x` 缩放及 `130ms / 1.25` 纵滑让渡。
   - **连续透光与安全防线**：形变与页面导航转场保持液态玻璃连续渲染不回退白底；`computeSafeLiquidGlassEffects()` 拦截 `< 4px` / 非有限尺寸与 `RectangleShape` 并将 `refractionHeightPx` 钳制在 `<= 0.40 * minDim`；`LiquidBackdropRecordingGuard` 以 `ThreadLocal` 深度计数杜绝 `LiquidBackdrop` 递归自绘崩溃。

---

## 6. AmPlayer 动效系统与 Debug「动效实验室（Motion Lab）」使用手册

### 6.1 `AmMotion`、核心动效原语与 `k · f²` 物理慢放数学

全局可调弹簧收口于 `core/designsystem-am/.../motion/AmMotion.kt` 与 `motion/AmSheetReboundPhysics.kt`：

| 动效 Token | 默认 `dampingRatio (ζ)` | 默认 `stiffness (k)` | 应用场景 |
| :--- | :---: | :---: | :--- |
| `AmJellyPhysics.MiniPlayerExpandProfile` / `CollapseProfile` / `QuickSettleProfile` | `0.80f` / `0.745f` / `0.88f` | `114f` / `118f` / `280f` | MiniPlayer ↔ 全屏播放页优雅果冻展开（`~310–340ms`）、回缩 Q 弹落定（`~325ms` 主下落）与慢拖快落定 |
| `AmSheetReboundPhysics.expandSpring` / `collapseSpring` | `0.80f` / `0.78f` | `130f` / `140f` | 通用可打断回弹与着陆缓冲基线（兼容 `AmSheetReboundPhysics` 调用方） |
| `SheetExpandSpring` / `SheetCollapseSpring` | `0.88f` / `0.92f` | `225f` / `250f` | 通用播放页展开/收起默认弹簧基线 |
| `PagePushSpring` / `PagePushOffsetSpring` | `0.94f` | `155f` | iOS 横向视差页面 Push / Pop（Pop 按 `0.85x ≈ 132f`） |
| `TabLensSpring` | `0.80f` | `140f` | 底栏液态玻璃滑块滑动与释放吸附 |
| `ContextMenuSpring` / `DismissSpring` | `0.80f` / `0.92f` | `170f` / `200f` | 长按毛玻璃上下文菜单弹入/收起 |
| `ArtworkBreathPlaySpring` / `PauseSpring` | `0.72f` / `0.88f` | `130f` / `155f` | Motion Lab 自定义覆盖播放/暂停封面呼吸弹簧 |
| `TactilePressSpring` / `LayoutDpSpring` / `SoftFadeSpring` | `0.80f` / `0.86f` / `1.0f` | `230f` / `165f` / `180f` | 按钮按压回弹、布局尺寸过渡与柔和淡变 |
| `AmSheetReboundPhysics.overscrollReboundSpring` | `0.76f` | `175f` | 详情页顶部整页弹性下拉（`amElasticPullStretch`）松手回弹 |

**核心动效机制一览**：

| 机制 / 组件 | 实现文件 | 核心曲线与物理参数 |
| :--- | :--- | :--- |
| **双通道 MiniPlayer 形变** | `AmMiniPlayerChromeMotion.kt` | 响应周期弹簧 `AmResponseSpring`：收起 X 先 `0.72/0.36s` → `+50ms` Y+X `0.76/0.42s`；展开 Y 先 `0.72/0.30s` → `+50ms` X+Y `0.72/0.36s`；反向保留速度 |
| **3 三角 Hermite 切歌丝带** | `AmPlaybackMotion.kt` (`AmSkipRibbonIcon`) | `AmSkipRibbonMath` 520ms 单调三次 Hermite 样条 3 三角队列接替，支持连击无断裂叠加 |
| **可逆播放/暂停形变** | `AmPlaybackMotion.kt` (`AmPlayPauseMorphIcon`) | `60ms EaseOutQuad` 收缩至 `0.30x` 并交叉淡变新图标，随后 `220ms` 弹回 `1.0x`，中途反转无缝接管 |
| **收藏星标弹跳** | `AmPlaybackMotion.kt` (`rememberFavoritePopScale`) | 收藏触发 `180ms` 放大至 `1.30x` → `spring(ζ=0.60, k=300)` 弹性回正 |
| **封面呼吸与切歌交叉淡变** | `AmNowPlayingArtwork.kt` / `AmCoverArtwork.kt` / `SubsonicCoverFetcher.kt` | 播放 `1.0f`（`ζ=0.65, k=150`），暂停 `0.78f`（`560ms` `CubicBezier(0.25, 1, 0.5, 1)`），切歌 `fadeIn+scaleIn(0.92f) / fadeOut` `420ms`；`artworkFrameAlpha` 严格绑定裁剪封面帧，消除展开末帧色环闪烁；封面加载管线具备防丢失兜底与重试可靠性保障 |
| **平切弹性橡皮筋进度条** | `AmElasticSlider.kt` | 单外廓胶囊 `clipPath` 平切激活端，`6dp → 12dp` 弹性增粗（`ζ=0.60, k=220`）+ 泊松变细（`0.24`）+ 联动时间戳缩放 |
| **双侧羽化跑马灯** | `AmMarqueeText.kt` (`AmFadingMarqueeText`) | 未溢出零离屏层；溢出时 `CompositingStrategy.Offscreen` + `BlendMode.DstIn` 10 段平滑边缘渐隐，支持 `resetKey` 回缩复位至 `0f` |
| **iOS 无涟漪整行按压高光** | `AmTrackRowPress.kt` (`amTrackRowPressIndication`) | 触摸瞬时整行高光填充 + 抬手 `120ms LinearOutSlowInEasing` 淡出（Queue / Album / Playlist 曲目行统一接入） |
| **Controls ↔ Lyrics/Queue 单封面形变** | `NowPlayingFullScreen.kt` | `detailProgress` 从容弹簧 `ζ=0.94, k=210` 驱动大封面与 `58dp` 顶栏封面连续边界与圆角（`lerp(12f * heroVisualScale, 8f, p)`）插值；三态共享唯一常驻底部 `NowPlayingPlaybackConsole` |
| **迷你栏果冻形变、双模式推挤与 120Hz 零重栅化** | `MiniPlayerMorphEngine.kt` / `MiniPlayerSheetState.kt` / `UnifiedMiniPlayerHost.kt` / `AmBottomChrome.kt` / `AppleMusicAppShell.kt` | `MiniPlayerExpandProfile(0.80/114)` / `CollapseProfile(0.745/118)` / `QuickSettleProfile(0.88/280)` + 非对称四边果冻 + 双向中途渐进（`LocalMiniPlayerContentRevealProvider`）+ 冷挂载首帧 `withFrameNanos` 让渡防掉帧 + `glassWeight <= 0.01f` 立即门控关闭容器 `drawBackdrop` 采样 + 底栏常规下推 `84dp` / 紧凑左右推挤 `±96dp (scaleX=0.88)` + Layer 0 保持零逐帧全屏 `RenderEffect` 模糊（由 Layer 1 纯色暗幕平滑压暗） |
| **液态玻璃方向性按压与指尖高光** | `AmInteractiveHighlight.kt` / `AmLiquidButton.kt` | 四通道解耦：位移补偿指尖高光 + 方向边缘提亮；轮廓原地膨大 `4.4%` / 方向拉伸 `<= 9.5%` / 泊松变细 `0.34`；`tanh` 阻尼本体微移；前景视差 `<= 0.30x`；`130ms / 1.25` 纵滑让渡与确认单击消费；减弱动态 `0.28x` 缩放 |
| **底栏全向拉伸液态折射透镜滑块** | `AmBottomTabCapsule.kt` / `LiquidSlidingLens.kt` | 展开 `60.dp` 主胶囊（`4.dp` 底边距、`9.5.sp` 紧凑中文标签）、收起 `48.dp` 齐高三件套；事件驱动 `760ms` 统一过渡同频驱动静息遮罩与底部渐变阴影；按压/全向拖拽经 `computeSlidingLensBackdropAlpha` + `resolveSlidingLensBlurDp` 平滑升格折射透镜并带动外框 `1.085x` 扩张与 `±10.dp` X / `±6.dp` Y 位移拉伸，松手 `pressProgress` 临界阻尼 `ζ=1.0f, k=280f` 单调回零、外框位移 `ζ=0.58f, k=260f` 回正 |
| **局部液态玻璃水滴菜单、Dock 同款滑选透镜与 Q 弹橡皮筋面板** | `:core:liquidmenu` + `:core:contextmenu` + `AppleMusicContextMenus.kt` | 零全屏背景模糊/缩放/暗幕，通透折射玻璃（`9.dp` 模糊 / `18.dp` / `34.dp` 折射）严格裁切于 `244.dp` 宽、`34.dp` 外圆角 `ContinuousRoundedRectangle` 面板；`0.dp` 零缝触发源隐藏交接（`anchorId` / `mountedAnchorId`）；静止长按永不自动弹出（仅快速轻点 `< 380ms` 或按住拖拽直开滑选）；真实物理边界水滴展开（`EjectSpring(0.72, 0.26s)` + `0.052s` 过圆水滴 + `1.65x` 边缘折射增益）与对称锁步收缩关闭（`AbsorbSpring(0.80, 0.38s)`）；滑选胶囊升级为 Dock 同款按压实时折射玻璃透镜（`LiquidMenuSlidingLensOverlay` + `LiquidSlidingLensStyle.ContextMenuDefault`，浅/深色双校准高对比度玻璃主体与双对比镜面轮廓、按压胀起 `1.032x/1.085x` 与速度拉伸，`BOUNDS_DAMPING = 0.80 / 1950f`）横跨 3 列快捷磁贴（`68.dp` 高 / `22.dp` 图标 / `12.sp` 标签）与列表行（`46.dp`/`58.dp`、稳态 `16.sp Medium`、`tick()` 展开与悬停触感），配合居中轴 `pivotX = 0.5f` 的增强 Q 弹体积守恒橡皮筋形变（`TrackingSpring(0.38, 0.17s)` / `ReleaseSpring(0.36, 0.52s)` / `PulseSpring(0.42, 0.42s)` + 跨项微震 `pulseItemSwitch(..., timeScale)`，`0.84..1.16` 安全包络，无内部白雾） |
| **120Hz 逐字歌词、波浪级联弹簧与双 5 秒焦点模式** | `KaraokeWordText.kt` / `LyricsSpringPlacement.kt` / `LyricsDepthBlurPool.kt` / `LyricsControlsSheet.kt` / `LyricsControlsAutoHide.kt` | 活跃行默认 `lyricTopOffset = 102.dp` / 多段 `DstIn` 顶 `68dp` 底 `72dp→132dp` 淡出（移除底部常驻 `LyricsBottomControls`，`toolbarClearancePx = 0f`，改由歌词页 `•••` 菜单「歌词控件」唤起半透明液态玻璃 `LyricsControlsSheet`）；逐行弹簧 `ζ=0.90f, k=165f` + 向前自动换句 `+50ms`/行波浪延迟（上限 8 步 = `400ms`，拖拽/Snap/卸载即时取消）；`96` 槽 `0.5px` 量化 `48px` 景深模糊池 + 按密度定向 dp 模糊（`0..10dp`）与 `BlendMode.Plus` 透明度阶梯（入焦 `200ms` / 退焦 `150ms`，手动拖览瞬时清零模糊并提亮 `0.72f`）；120Hz 逐字 `17dp` 5 段羽化擦除 + `-2.0dp` 浮升保持 + 长音节 `>=600ms` 上浮/微胀/柔光；手动浏览 `5000ms` 自动回位与控件 `5000ms` 自动隐藏双状态机严格解耦 |
| **确定性双层视差导航转场** | `IosParallaxNavTransition.kt` (`IosNavTransitionState`) / `AlbumDetailScreen.kt` | 双层 `Animatable` 单调 Z 序（`1f` vs `0f`）、零重组转场调度、中途 Push↔Pop 像素级折返（`1f - p`）、退场层 `PointerEventPass.Initial` 隔离、`ROOT_FADE` 不透明底层零亮度下陷闪烁；`AlbumDetailScreen` 关闭无用流体纹理预热（`prewarmFluidTexture = false`）并改用 `THUMBNAIL_240` 驱动 28dp 模糊背景降带宽 |

**慢放物理原理（`AmMotionConfig.effectiveStiffness`）**：
对于质量 $m = 1$ 的二阶阻尼弹簧系统，固有角频率 $\omega_n = \sqrt{k}$，运动时间尺度与 $1/\omega_n$ 成正比。当用户在 Motion Lab 选择慢放倍率 $f \in \{0.25, 0.5, 1.0\}$ 时，配置器与 `AmResponseSpring.toSpringSpec` 统一按：

$$k' = \max\left(k \cdot f^2,\ 0.5\right)$$

缩放刚度并**保持阻尼比 $\zeta$ 不变**。这样弹簧的过冲幅度、回弹曲线形态 100% 等比保留，仅在时间轴上平滑拉长 $1/f$ 倍（如 `0.25x` = 4 倍慢放），便于肉眼逐帧检视任何过冲、抖动或层级穿帮。

### 6.2 Motion Lab 日常调参工作流

1. 安装 **Debug APK**，无需配置 Navidrome 服务器（在登录引导页即可打开）。
2. 点击屏幕顶部悬浮性能 HUD（`DebugPerfHudOverlay`）展开面板中的 **`LAB`** 按钮，进入 `MotionLabScreen`。
3. 顶部切换全局慢放倍率（`0.25x` / `0.5x` / `1.0x`），横向选择 6 个独立隔离场景之一：
   1. `1. 底栏液态滑块`（横拖与跳跃拉伸）
   2. `2. 封面共享形变`（MiniPlayer ↔ 全屏焦点插值）
   3. `3. 视差推入返回`（iOS 横向页面转场）
   4. `4. 长按毛玻璃菜单`（局部液态玻璃水滴弹出、滑选胶囊与橡皮筋弹性 Context Menu）
   5. `5. 弹性橡皮筋滑块`（进度/音量条增粗与边界过拉）
   6. `6. 逐字歌词间奏`（逐字扫描瀑布流 + 间奏三圆点）
4. 拖动界面上的 **Stiffness (`k`)** 与 **Damping (`ζ`)** 滑块，参数通过 `CompositionLocalProvider(LocalAmMotionConfig provides config)` 实时热驱动当前场景。
5. 调出满意手感后，将数值记录并回填至 `AmMotion` 与 `AmMotionConfig` 默认值即可直接生效于生产业务代码。

### 6.3 Release 零字节残留机制

`MotionLabScreen`、`DebugPerfHudOverlay`、`DebugAlbumZoomTuning`、`DebugEventRecorder` 与 `DebugLogViewerDialog` 全部放在 `app/src/debug/` 源集；`app/src/release/` 仅提供同名空操作或直通桩（如 `@NonRestartableComposable internal fun MotionLabOverlay(...) = Unit`、直通 `JellyZoomTransitionMath.OpenProfile/CloseProfile` 的 `DebugAlbumZoomTuning` 与空 `DebugEventRecorder`）。同时 `LeakCanary` 与 `JankStats` 严格声明为 `debugImplementation`。在 `android.enableR8.fullMode=true` 下，Release 构建经 R8 映射核查实现 **0 字节残留**。

---

## 7. Android 15/16、OPPO ColorOS 适配与性能/低发热工程守则

### 7.1 Android 15/16 与 OPPO ColorOS 专项适配

| 适配领域 | 实现文件 | 核心机制 |
| :--- | :--- | :--- |
| **高刷锁定 & Android 15+ ARR 动态刷新率** | `app/.../ui/HighRefreshRate.kt`、`MainActivity.kt` | 启动与活跃期解析同分辨率最高刷新率 `Display.Mode`（如 90/120/144Hz）并同时锁定 `preferredDisplayModeId` 与 `preferredRefreshRate`（防止 Android 14/15 LTPO 与 ColorOS/HyperOS/OneUI 将音乐应用降回 60Hz），仅在 `onStop()` / 退后台时归零 `0f` 允许面板降频省电 |
| **Media3 通知槽位与 Android 16 预留** | `PlaybackService.kt`、`MediaMetadataMapper.kt`、`PromotedOngoingCompat.kt` | 同时调用 `setMediaButtonPreferences` 与 `setCustomLayout` 暴露红心（♥）与循环模式按钮；封面规范化至 `<= 512px` 适配 ColorOS 锁屏/AOD；`PromotedOngoingCompat` 在 API 36+ 反射探测 `canPostPromotedNotifications` 并附加 `android.requestPromotedOngoing` 与 `oplus.media.capsule.enabled` 标记 |
| **状态栏 / ColorOS 流体云歌词** | `StatusBarLyricsBridge.kt`、`StatusBarLyricsSinks.kt` | 内置 5 路 `StatusBarLyricsSink`：`lyricon`、`super_lyric_api`、`lyric_getter`、`flyme_ticker`、`coloros_fluid_cloud`；**默认关闭 = 0 IPC / 0 广播 / 0 通知**，且仅在播放态由 `LyricsViewModel` 推送去重后的活跃行，暂停/切歌/关闭开关立即清空 |
| **X 轴线性马达 / O-Haptics** | `core/designsystem-am/.../AmHaptics.kt` | 统一封装 `tick` / `segmentTick` / `longPress` / `confirm` / `reject`，API 34+ 优先使用 `SEGMENT_FREQUENT_TICK` / `SEGMENT_TICK`，低版本自动降级至 `CLOCK_TICK` / `GESTURE_START` |
| **ColorOS 后台保活白名单引导** | `app/.../ui/settings/ColorOsKeepAliveHelper.kt` | 识别 OPPO / OnePlus / Realme 设备时优先跳转 `com.oplus.battery` / `com.coloros.safecenter` 电池与自启管理，其余机型或跳转失败时优雅降级至系统 `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` 或应用详情页 |
| **退后台内存裁剪（M7.3）** | `MainActivity.kt` | `MainActivity.onStop()` 主动调用 `SingletonImageLoader.get(this).memoryCache?.clear()` 释放非必要封面位图缓存，降低后台驻留 PSS |

### 7.2 性能优化、低发热控制与「以适度空间换流畅度与低运行内存」工程守则

AmPlayer 将**120Hz 持续高帧率、低运行内存（RAM/PSS）与长时间听歌低发热**置于比极限压榨安装包体积更高的优先级，全体开发者与 AI 代理必须严格遵守以下工程守则：

1. **「以适度空间换最低运行内存、最低 CPU 峰值与最低发热」的 APK 体积策略**：
   - 将 Release APK 体积预算设定为务实的 **`< 20 MB`**（当前 `v1.01` `arm64-v8a` Release 实测为 **`7.71 MB`** / `8,083,723 B`，余量充足）。当引入 AOT Baseline Profile、轻量预热缓存（如 `AmbientBitmapLruCache`、`FluidArtworkProcessor` 16 槽纹理缓存、`RenderEffect` / `ColorMatrix` 量化复用池）、本地封面磁盘缓存或清晰解耦的模块化代码能换取**最低运行内存（RAM/PSS）、最低瞬时 CPU 峰值、最低设备发热**及冷启动/切歌零闪烁时，优先保障运行效率与低功耗而非压榨安装包体积。
   - 体积预算放宽绝不放松发布洁净度：**Release 必须继续维持 0 字节 Debug 工具残留**（`DebugPerfHudOverlay` / `DebugEventRecorder` / `MotionLabScreen` / `DebugLogViewer` / `LeakCanary` / `JankStats` 在 DEX 与 R8 `mapping.txt` 均彻底剔除）。
2. **单 Pass 硬件 GPU `RenderEffect` 优先于多 Pass 离屏实时模糊（且已全仓库清除死依赖 Haze）**：
   - 硬件模糊场景（如 `LiquidMenuOverlayHost` 菜单弹出期内部瞬态内容柔焦、歌词焦外深度模糊 `LyricsDepthBlurPool`、MiniPlayer 慢拖融化 `computeMiniPlayerExpandMelt`）在 API 31+ 上优先使用**单次硬件 `RenderEffect.createBlurEffect(..., Shader.TileMode.CLAMP)`**，并采用离散像素量化缓存（如 `rememberQuantizedBlurEffectPool()` 或 `0.5px` 步进池）避免逐帧分配对象；退出至阈值（如 `p <= 0.005f`）立即将 `renderEffect` 置 `null` 归零空闲开销；历史死依赖 `dev.chrisbanes.haze` 已全仓库移除，严禁重新引入叠加多 Pass 离屏模糊导致 GPU 带宽飙升与机身发热。
3. **禁止在 `graphicsLayer` 内逐帧动态分配 `ContinuousRoundedRectangle` 裁剪路径**：
   - G2 超椭圆路径生成代价远高于矩形矩阵变换。任何全屏模态转场（如 `AppleMusicAppShell` Layer 1.5 `ModalOverlay` 设置/下载/服务器/许可页）严禁在动画每帧内重新创建并裁剪 `ContinuousRoundedRectangle(radius)`，统一采用纯 GPU `translationY` + `alpha` 平移淡入，并在首帧通过 `withFrameNanos {}` 等待布局测量完成后再起跳动画，确保零首帧掉帧与零逐帧 Path GC。
4. **禁止在模态转场期间缩放全屏 `LiquidBackdrop` 容器**：
   - `AppleMusicAppShell` 的 Layer 0 基础舞台容器挂载了全屏 `.liquidGlassSource(liquidBackdrop)`。打开设置/下载/服务器等全屏模态页时，基础舞台必须保持 `scale = 1.0f` 静止不缩放，避免离屏纹理逐帧失效重建引发剧烈掉帧与热升。
5. **重型常驻 Chrome 跨软键盘（IME）切换保持挂载**：
   - 底部液态玻璃分体底栏与 MiniPlayer（`AmSplitGlassBottomDock`）包含实时折射采样与多通道弹簧状态，在搜索页软键盘弹出/收起期间**严禁条件卸载再重建**；必须保持组合树常驻挂载，仅通过 `Modifier.graphicsLayer` 的 `alpha`、`translationY` 及 `PointerEventPass.Initial` 触控屏蔽层控制隐显与交互，确保收起键盘时底栏以 0 重组成本丝滑滑回。
6. **AGSL 流体背景着色器时钟按可见播放态严格门控**：
   - `FluidArtworkBackground` 的 AGSL 流体动画时钟仅在「播放页已展开 ∧ 正在播放 ∧ 前台可见 ∧ 无全屏模态或上下文菜单遮挡」时运行；一旦折叠至 MiniPlayer、暂停播放、退入后台或被全屏层覆盖，必须立即暂停时钟，彻底消除不可见 GPU 空转与续航损耗。
7. **形变与导航转场绝不将 Liquid Glass 降级为不透明白块**：
   - 严禁在底栏形变（`AmMiniPlayerChromeState.isAnimating`）或页面横向滑动（`LocalIsNavTransitioning`）期间将液态玻璃粗暴回退为静态不透明白底造成刺眼白闪；玻璃连续性应与稳定防线并行——依赖尺寸/有限值安全钳位（`computeSafeLiquidGlassEffects`）及 `ThreadLocal` 递归守卫（`LiquidBackdropRecordingGuard`）保证零崩溃、零白屏闪烁。

---

## 8. 构建、测试、Baseline Profile 与实测基准汇总

### 8.1 常用一键命令

> 以下所有命令在仓库根目录执行，均显式指定 JDK 17，且不污染物理 ADB 设备。

```bash
# 1. 全模块 JVM 单元测试（15 模块全覆盖；其中 14 个测试模块 + :benchmark 编译校验）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
bash ./gradlew \
  :core:model:test \
  :core:jelly:testDebugUnitTest \
  :core:subsonic:testDebugUnitTest \
  :core:database:testDebugUnitTest \
  :core:playback:testDebugUnitTest \
  :core:liquidglass:testDebugUnitTest \
  :core:liquidmenu:testDebugUnitTest \
  :core:designsystem-am:testDebugUnitTest \
  :core:miniplayer:testDebugUnitTest \
  :core:contextmenu:testDebugUnitTest \
  :core:local-scanner:testDebugUnitTest \
  :core:lyrics:testDebugUnitTest \
  :core:lyrics-ui:testDebugUnitTest \
  :app:testDebugUnitTest \
  --no-daemon

# 1b. 真机 arm64-v8a Debug + Release APK 构建并复制到本地导出目录（不投递 x86_64）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
bash ./gradlew :app:assembleDebug :app:assembleRelease --no-daemon && \
cp -f app/build/outputs/apk/debug/app-arm64-v8a-debug.apk \
      app/build/outputs/apk/release/app-arm64-v8a-release.apk \
      <apk-export-dir>/

# 2. Release APK + Compose 稳定性报告 + Benchmark 模块编译
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
bash ./gradlew \
  :app:assembleRelease \
  :benchmark:compileNonMinifiedReleaseSources \
  -PcomposeCompilerReports=true \
  --no-daemon

# 3. 校验 Release APK 体积（务实预算 < 20 MB）与 Baseline Profile 打包
ls -lh app/build/outputs/apk/release/app-arm64-v8a-release.apk
unzip -l app/build/outputs/apk/release/app-arm64-v8a-release.apk | grep baseline.prof

# 4. 校验 :core:playback、:core:lyrics 与 :core:local-scanner 严格 0 Compose 依赖
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
bash ./gradlew :core:playback:dependencies :core:lyrics:dependencies :core:local-scanner:dependencies --configuration releaseRuntimeClasspath --no-daemon \
  | grep -i compose || echo "ZERO_COMPOSE_VERIFIED"

# 5. 按需全量回归脚本（仅 Room Schema 迁移或大版本回归时按需运行；日常改动按 §8.1b 精简流畅性验收即可）
ADB_SERIAL=emulator-5554 bash ./scripts/run-emulator-test.sh
```

### 8.1b 虚拟机（模拟器）测试精简验收规范（后续统一执行）

- **执行要求**：后续改动仍需进行虚拟机（Android 模拟器）安装测试，但**仅需做安装后的界面流畅性检测即可**，不再强制执行冗长的逐帧业务交互录屏或全链路 UI 自动化：
  1. 使用 `-s emulator-5554` 安装编译好的 APK 并启动主界面；
  2. 在主页执行常规上下/横向滑动，确认**能以 120Hz 目标帧率流畅滑动且全程无闪退 / ANR**（`logcat` 无 `FATAL EXCEPTION` / `Fatal signal` / ANR）即可收工；
  3. 业务逻辑、物理公式、解析器与边界回归由 14 个测试模块的纯 JVM 单元测试全面把关，深度视觉质感与线性马达手感交由真机实测。

### 8.2 Baseline Profile 与 Macrobenchmark 实机采集

- **从真机/Userdebug 模拟器重新生成 Baseline Profile**（覆盖 `app/src/main/baseline-prof.txt`）：
  ```bash
  JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
  bash ./gradlew :benchmark:connectedNonMinifiedReleaseAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.amplayer.navidrome.benchmark.BaselineProfileGenerator \
    --no-daemon
  ```
- **运行冷启动与 120Hz 帧率 Macrobenchmark**（需在物理 Android 10+ 真机执行，避免软件渲染失真）：
  ```bash
  JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
  bash ./gradlew :benchmark:connectedNonMinifiedReleaseAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.amplayer.navidrome.benchmark.StartupAndMotionBenchmark \
    --no-daemon
  ```

### 8.3 实测验证基准汇总（诚实区分已验证与待真机复测项）

| 验证维度 | 状态 | 实测数据 / 说明 |
| :--- | :---: | :--- |
| **音轨探测与解码路径** | **JVM 与 API 35 模拟器验证** | Media3 `sample_eac3joc.mp4` 的实际音轨平均码率为 `640000 bit/s`，容器总码率为 `643734 bit/s`。同一渲染器顺序下，模拟器的 AAC 由系统 `c2.android.aac.decoder` 解码，ALAC 与 EAC-3 JOC 由内置 FFmpeg 解码并输出 PCM。AC-4 A-JOC 的映射由配置记录单测覆盖。 |
| **全模块 JVM 单元测试** | **已验证 (`:core:subsonic` 46/46 + `:core:lyrics` 18/18 PASS；14 模块基线 738 项)** | `:core:subsonic`（46/46，含 `SubsonicLyricsApiTest` 7 项覆盖 `cueLine` 与旧服能力自动探活）与 `:core:lyrics`（18/18，含 `OpenSubsonicCueLineLyricsTest` 5 项原始 HTTP JSON→`LyricLine.words` 端到端测试）最新实测全量通过（0 失败、0 跳过），且 `:app:assembleDebug` / `:app:assembleRelease` 全量通过；其余 12 个未改动模块基线全绿（`:app` 162、`:core:designsystem-am` 93、`:core:lyrics-ui` 30、`:core:liquidmenu` 48、`:core:contextmenu` 15、`:core:liquidglass` 43、`:core:database` 44、`:core:jelly` 28、`:core:local-scanner` 58、`:core:miniplayer` 14、`:core:model` 23、`:core:playback` 116） |
| **首页/歌手页专辑缩放展开与封面甩动返回 + `+` 缓存液态菜单 + 双图标切换实录验收（`emulator-5554`, API 35 R8 Release）** | **模拟器实录通过 / 真机高刷待复测** | 基于 `v1.02` R8 Release（`app-x86_64-release.apk`, `1080×2400`, `-gpu host`, 0 崩溃/0 ANR）逐帧对比参考视频验证：① 首页与歌手页点开专辑直接从原封面圆角缩放展开，源封面隐藏、底栏与 MiniPlayer 保持顶层，卡片全高填充专辑取色渐变零底边黑缝（歌手页缩放展开 + 封面甩动返回实测 127 帧仅 3 帧掉帧 `2.36%`，p50 `23ms` / p95 `34ms`）；② 封面区域向右/向下拖曳实时跟手缩小，松手甩动沿惯性外飞后加速曲线回弹入源槽位（含松手瞬间 `backdropScrimAlpha` / `topChromeAlpha` 零暗闪 C0 连续及手势中断 `finally` 复位），左上 `<` 与系统侧滑返回平滑回缩；③ 专辑页 `+` 键以液态玻璃菜单展开「是否缓存当前专辑？」横向 `[是 | 否]`，支持按压拖拽直开与点原位收束，本地音乐目录专辑及单曲菜单点缓存均明确提示「当前为本地音乐，无需重复缓存」且不误触收藏或入队下载；④ 播放页 `positionMs`、队列位置刷新与 5Hz 睡眠定时倒计时已全部剥离出顶层 `NowPlayingFullScreen` 重组树（仅进度条绘制相、1Hz 时间标签叶节点与按需打开的 `PlayerExtrasSheet` 更新，且 `AmElasticSlider` 切歌/手势取消自动复位），`UnifiedMiniPlayerHost` 的 `expandOccluded` 判定在布局/光学/高光/图层透明度/回退绘制全链路一致，MiniPlayer 展开与播放中时间戳实时走字流畅（`0:28→0:32`）；⑤ 设置页「应用图标」完成 `像素黑白 → 经典红 → 像素黑白 → 经典红` 双向切换并通过 `dumpsys package` / `resolve-activity` 核验无闪退，默认留存经典红 `LauncherRed`，图标包已保存于 `assets/WeiloX-Dual-Icon-Pack/` |
| **Release & Debug `arm64-v8a` APK 体积与 SHA-256（`v1.18`, `versionCode = 19`）+ 搜索 4 态与自定义头像模拟器验收** | **已验证 (PASS)** | 先本地编译并投递至 `<apk-export-dir>/`（0 `x86_64` 包投递）并校验哈希一致：`WeiloX-v1.18-arm64-v8a-release.apk` **11 MB**（SHA-256 `a781c1379444ed942972d45f64da084cc67f364805ee7ba10c9ad3c1c48df1cb`）；`app-arm64-v8a-debug.apk` **60 MB**（SHA-256 `29f3fb7a21598c3617f89269bca7e3a264dfb197ef9fd5048f8e650c87c9c541`）；`:core:jelly` / `:core:liquidglass` / `:core:designsystem-am`（含 `computeSplitDockSearchRowGeometry` 恒定 `7dp` 间距与 `computeDockSearchImeLiftPx` 单测）/ `:core:miniplayer` / `:app`（含 `AppShellNavigationStateTest` 搜索状态机与 `pi-web` 新增 `CustomAvatarValidationTest` / `CustomAvatarPreferencesTest` / `CustomAvatarOperationsTest`）全量 JVM 单测与 `:app:lintVitalRelease` 零错通过；API 35 无头模拟器（`-s emulator-5554`, R8 Release）实测验证常规态 ↔ 搜索浏览态 `[🏠][搜索框]` ↔ 键盘输入态 `[搜索框][✕]`（隐藏 MiniPlayer 与左圆钮）↔ 收键盘活跃态 `[🏠][搜索框][✕]`（恢复 MiniPlayer）↔ 点 `✕` 回浏览态完整闭环及设置页「用户头像」入口，全程 `0` 崩溃、`0` ANR |
| **Baseline Profile 打包** | **已验证 (PASS)** | `app-arm64-v8a-release.apk` 已内置 `assets/dexopt/baseline.prof`（`6,983 B`）与 `baseline.profm`（`762 B`），覆盖 `core/jelly`、`core/liquidglass`、`core/liquidmenu`、`core/designsystem`、`core/miniplayer`、`core/contextmenu`、`kyant.backdrop` / `kyant.capsule` / `kyant.shapes` / `local` / `coil3` |
| **R8 零残留（`v1.10`）& 模拟器核验** | **R8 0 泄漏通过 / `v1.10` 模拟器离线待补测** | `v1.10` Release R8 Full Mode 构建通过，`mapping.txt` 核验 `DebugAlbumZoomTuning -> R8$$REMOVED$$CLASS`（调用完全内联），`AlbumZoomTunerSection`: 0、`openSpeedScale`/`closeSpeedScale`: 0、`MotionLabScreen`: 0、`DebugLogViewerDialog`: 0、`leakcanary`: 0 零调试 UI/状态泄漏；本轮构建时 `emulator-5554` 未在线（仅见物理无线调试设备，按铁律未触碰），`v1.10` 真机实测与模拟器流畅性待按需补验（前序 `v1.09` 在 `emulator-5554` API 35 已通过主页流畅滑动、AGSL 流动与「前往专辑」0 闪烁实录核验） |
| **架构与液态玻璃/果冻边界隔离** | **已验证 (PASS)** | `:core:jelly` `releaseRuntimeClasspath` 0 Hilt / Material 3 / Coil / OkHttp / `kyant.backdrop` / `:core:model` / `:core:subsonic` / `:core:designsystem-am` 依赖；`:core:liquidmenu` 仅依赖 `api(:core:liquidglass)` + Compose + `kyant.capsule`（0 设计系统/领域模型/M3/Coil/Hilt/`kyant.backdrop` 依赖）；`:core:contextmenu` 0 `kyant.backdrop`/Room/Subsonic/Playback/Lyrics/Hilt 依赖；`:core:playback`、`:core:lyrics` 与 `:core:local-scanner` 均严格 **0 Compose** 依赖；全仓库 `:core:liquidglass` 外部 0 `com.kyant.backdrop.*` 泄漏 |
| **iOS 26 专辑页重绘、整页弹性下拉、歌词下拉锚定与分层返回、双缓存配额及滚动保位实录验收（API 35 R8 Release, `1.0x` 动画）** | **模拟器目视与录屏通过 / 真机高刷待复测** | 基于 R8 Release（`app-x86_64-release.apk`, `1080×2400`, `1.0x` 动画）使用真实本地曲库（`Olivia Rodrigo/GUTS` 与 `方大同/橙月`）完成 8 张关键帧（`v6_01`~`v6_08`）逐帧目视核验与 `14.16s` H.264 实录视频（`v6_polish_demo.mp4`, `0.75 MiB`, 0 崩溃、0 ANR）：① `GUTS` 专辑详情展示粗体圆形 `<`、右上合并磨砂胶囊 `[Share | •••]`、紧凑标题/艺人/元数据行与居中 `[46dp ⇄] [160dp 纯白 ▶ 播放] [46dp +]` 及 SF Symbols 加粗图标；② 顶部下拉时封面、标题、操作栏与曲目列表全元素协同弹性拉伸与松手回弹（无孤立封面放大）；③ MiniPlayer 非线性展开至全屏播放页第 0 帧即呈现预热流体背景且封面外缘零色环闪烁；④ 歌词页中段下拉（`p ~ 0.65`）零巨型封面弹出，仅 `58dp` 紧凑顶栏缩略图随手势平滑收拢；⑤ 歌词页首次 `KEYCODE_BACK` 关闭歌词回到 Controls 主界面，第二次 `KEYCODE_BACK` 折叠回 MiniPlayer；⑥ 设置页「存储与缓存」集中呈现「歌曲缓存上限」（`256 MB / 512 MB / 1 GB / 2 GB`）与「图片缓存上限」（`128 MB / 256 MB / 512 MB / 1 GB`）及独立清理按钮，切换 `512 MB` 后进出子模态或关闭重开设置均像素级保留在「存储与缓存」（`y=812`）不回顶；⑦ 主页顶部下拉触发标准 Pull-to-Refresh 指示器且 `"主页"` 标题不异常放大；⑧ 主页滚动收起底栏后，`240px / 500ms` 缓速上滑保持紧凑，`800px / 140ms` 快速上滑顺滑展开。120Hz 真机流畅度、低发热与线性马达手感待物理高刷机复测 |
| **本地音乐文件夹、多服硬隔离、内联前往气泡与精简设置实录验收（API 35 R8 Release, `1.0x` 动画）** | **模拟器目视与录屏通过 / 真机高刷待复测** | 基于 R8 Release（`app-x86_64-release.apk`, `1080×2400`, `1.0x` 动画）使用真实曲库（`Olivia Rodrigo/GUTS` 文件夹封面 + `.lrc`、`方大同/橙月` 内嵌封面 + `.lrc`）与本地模拟 OpenSubsonic 服务完成 10 张关键帧（`v5_01`~`v5_10`）逐帧目视核验与 `11.25s` H.264 实录视频（`v5_polish_demo.mp4`, `1.10 MiB`, 0 崩溃、0 ANR）：① 启动页「本地音乐模式」经 Android SAF `OpenDocumentTree` 授权 `AmLocalTest` 后自动扫描呈现真实专辑与内嵌/目录封面；② 专辑详情与全屏播放页默认展示封面面积占比 `流体渐变` 背景，切至 `封面模糊` 显示 `28 dp` 滑块并渲染柔焦封面；③ 同名 sidecar `.lrc` 歌词 0ms 即时同步显示；④ 点击曲名原地弹出内联锚定双选项气泡（`前往专辑` / `前往艺人`，无底部弹窗与暗色遮罩），选择后零等待同步收起并推入目标页；⑤ 约 `15%` 屏高短距轻滑顺滑收起播放页；⑥ 主页小幅缓速上滑保持底栏紧凑、长距/快速上滑展开底栏；⑦ 极简设置无 `标准 Haze` / `轻省静态`，Wi-Fi 与移动网络默认 `原画直出`；⑧ 本地曲库 ↔ 模拟 NAS 服务器双向切换实现 0 串台硬隔离与会话重置。120Hz 真机流畅度、低发热与线性马达手感待物理高刷机复测 |
| **浅色 + 深色双模式全量体验与热控优化实录验收（API 35 R8 Release, `1.0x` 动画）** | **模拟器目视与录屏通过 / 真机高刷待复测** | 基于 R8 Release（`app-x86_64-release.apk`, `1080×2400`, `1.0x` 动画, 本地 OpenSubsonic 模拟服务）完成 10 张关键帧（`v4_01`~`v4_10`）逐帧目视核验与 `21.83s` H.264 实录视频（`v4_polish_demo.mp4`，0 崩溃、0 ANR）：① 浅色模式底栏冷灰选中胶囊与全向拖拽外框扩张/溢出折射（零泛白）；② 主页「为你精选」无吸附线性自由横滑 + 滚动收起 MiniPlayer 后进专辑页严格保态不突兀弹出且玻璃持续通透无白闪 + 返回主页横纵向滚动位置一像素不差保留；③ 专辑页与全屏播放页 `⋯` 单 Pass 硬件 GPU `RenderEffect` 背景模糊（深色精致菜单、零白边光晕）；④ 搜索键自动拉起 Gboard 软键盘 + 点击输入胶囊上方空白处一键收起键盘且底栏常驻挂载平滑归位；⑤ MiniPlayer 慢拖单封面无缝起手（零双封面重影、零横向跳变、标题与播控键实时高斯模糊融化淡出）；⑥ 竖屏歌词活跃行舒适下移（`102.dp` 锚点 + `72.dp` 顶部柔隐）；⑦ 点击播放页曲名/歌手弹出「前往」卡片并点击「前往歌手」从容高帧率收起直达艺人页；⑧ 纯 GPU 模态设置页往返与深色模式液态玻璃底栏清晰可读。120Hz 真机流畅度、低发热与线性马达手感待物理高刷机复测 |
| **极速返回防卡屏、纤薄底栏、纯图标播控与双 5 秒歌词实录验收（API 35 R8 Release, `1.0x` 动画）** | **模拟器目视与录屏通过 / 真机高刷待复测** | 基于 R8 Release（`app-x86_64-release.apk`, `1080×2400`, `1.0x` 动画, 本地 OpenSubsonic v2 逐字双语和声模拟服务）完成 7 张关键帧逐帧目视核验与 `19.81s` 实录视频（0 崩溃、0 卡屏）：资料库 5 大子列表（`80–150ms` 极速点入即返回 ×6）+ 主页→专辑（`150ms` ×3）零卡屏零残影、纯图标播控底栏、歌词 `5s` 焦点模式零锚点跳动与手动拖览 `5s` 自动回位。120Hz 真机流畅度与线性马达手感待物理高刷机复测 |
| **Liquid Glass & 方向性按钮 4 步可见触点视频验收（API 35 Release, `show_touches=1`）** | **模拟器实录通过 / 真机高刷待复测** | 基于 R8 Release 完成 4 步可见触点实录与 8 帧逐帧目视审查（0 缺陷、0 崩溃）：Play 按钮斜拖/反向拖拽、从按钮起手竖滑不误播 + 短按启播、底栏选中液态胶囊跨缝横拖悬停与松手吸附、高对比与纯亮/纯暗封面滚过悬浮按钮与底栏的实时光学折射与可读性。120Hz 真机流畅度待物理高刷机复测 |
| **退后台播放与内存（模拟器参考）** | **模拟器参考完成 / 真机待复测** | SwiftShader 软件渲染模拟器下 `onStop()` 后 Dalvik 降低约 5 MB 且 MediaSession 后台播歌零中断；因软件渲染 Native Heap 偏高且 `KEYCODE_HOME` 未销毁 Activity，**需在物理真机 GPU 上复测前台 `< 110 MB` / 纯服务 `< 45 MB` PSS** |
| **Macrobenchmark 120Hz 帧率与冷启动耗时** | **真机待实测** | 用例已就绪，需在物理高刷真机实跑 `StartupAndMotionBenchmark` 获取真实硬件 P95/P99 与冷启动 `< 400ms` 数据 |
| **1 小时后台续航 & ColorOS 真机目视** | **真机待实测** | 需在物理 OPPO ColorOS 真机完成 1 小时 Battery Historian 续航采样、120Hz LTPO 变频观测及流体云歌词实机联调 |

---

## 9. 新增功能（New Feature）架构规范与高频扩展 Cookbook

### 9.0 新增功能（New Feature）架构落地规范（AI 代理与开发者必读）

> 任何新功能（New Feature）在动手写第一行代码前，必须先按本节完成**模块归属判断、契约设计与边界核对**，确保新功能顺着现有 15 模块分层架构自然生长，既能高效复用与联动现有能力，又绝不把项目写回巨石屎山；涉及视觉、交互或动效且细节未明确时，须先按 **§2.2 铁律 #10** 向用户索要参考视频并逐帧对齐后再动手设计与实现。

#### 1. 模块落位决策矩阵（先定层、再落位，严禁一股脑塞进 `:app`）

| 新增功能类型 | 归属模块 / 建模块策略 | 允许直接依赖 | 硬性禁止 |
| :--- | :--- | :--- | :--- |
| **纯领域模型 / 枚举 / 配置数据结构** | `:core:model`（并在 `compose_stability_config.conf` 登记稳定性） | 无（纯 JVM） | 禁止引入任何 Android / Compose / 网络 / Room 依赖 |
| **纯物理 / 弹簧 / 曲线 / 弹性散开数学与通用转场契约** | `:core:jelly`（Layer-0） | 仅 Compose UI / Foundation 基础类型 | 禁止依赖 `:core:designsystem-am` / `:core:model` / Hilt / M3 / Coil / `kyant.backdrop` |
| **光学折射 / 模糊池 / 玻璃材质 / 触控高光原语** | `:core:liquidglass` | `api(:core:jelly)`、`kyant.capsule`、私有 `implementation(kyant.backdrop)` | 禁止依赖业务模块/设计系统/Hilt/M3；**全仓仅此模块可接触 `com.kyant.backdrop.*`** |
| **独立「果冻 + 液态玻璃」新动效 / 交互浮层模块**（如 `:core:liquidmenu` 独立浮层菜单、气泡、手势转场） | 优先评估能否复用 `:core:liquidmenu` 或作为策略插槽接入现有模块；若体量独立或需多处复用，则新建 `:core:<feature>` 并注册到 `settings.gradle.kts` | **优先仅依赖 `:core:liquidglass`**（自动透传 `:core:jelly`）；仅当明确需要主题色/封面/图标时再依赖 `:core:designsystem-am` | 禁止反向依赖 `:app`；禁止同级交互模块间互相耦合（如 `:core:miniplayer` ↔ `:core:contextmenu` ↔ `:core:lyrics-ui`）；禁止直接 import `com.kyant.backdrop.*` |
| **纯后台 / 扫描 / 解析 / 同步 / 音频引擎**（如本地扫描高级规则、离线引擎、新数据源） | 归入对应 0-Compose 引擎模块（`:core:subsonic` / `:core:database` / `:core:playback` / `:core:lyrics` / `:core:local-scanner`），或新建 0-Compose 独立引擎模块 | `:core:model` 及必要的低层数据/网络模块 | **严格 0 Compose / 0 `:core:designsystem-am` 依赖**，严禁把纯解析/IO 逻辑塞进 UI 或 `:app` |
| **跨页面复用的通用视觉组件 / 图标 / 主题令牌** | `:core:designsystem-am` | `:core:model`、`api(:core:liquidglass)`、`impl(:core:subsonic)` | 禁止引入具体业务页面逻辑或 Room / Playback 依赖 |
| **业务页面组装 / 路由导航 / ViewModel / 系统入口（Widget/SAF/Shortcuts）** | `:app`（保持薄壳组装层） | 聚合各 `:core:*` 模块 | 禁止在 `:app` 中堆砌 > 500 行的纯算法、纯解析器或可跨页复用的物理动效引擎 |

#### 2. 模块间联动与扩展铁律（用“契约 + 组合”替代“改宿主 + 堆 if/else”）

1. **优先面向契约插槽扩展，不侵入修改稳定宿主**：
   - **动效与浮层开闭**：实现 `:core:jelly` 导出的 Layer-0 接口 `JellyOverlayTransition`，通过 `CompositionLocalProvider`（如 `LocalContextMenuTransition`）全局注入或经调用参数（`transition = ...`）按场景覆盖，**严禁在 `ContextMenuHost` 等宿主内部用 `if/when` 硬编码多套动画分支**。
   - **多数据源 / 多协议通道**：采用 Hilt `@IntoSet` 或策略注册表模式（参考 `LyricsProvider`、`StatusBarLyricsSink`），新增实现即可按优先级自动接入，零改动调度器。
   - **物理与光学相位锁定联动**：由纯 Kotlin 数学内核在单帧同时输出几何变换（`scaleX/Y`、`translation`、`alpha`）与光学权重（`glassOpticsWeight`、`backdropBlurFraction`），下游在 `graphicsLayer` / `drawBackdrop` 绘制阶段同步消费，实现 120Hz 零重组且视觉严格同步。
2. **强制复用既有基础设施，禁止重复造轮子**：
   - **慢放与物理时间轴**：所有弹簧与时长统一读取 `LocalJellyTimeScale.current`（严格遵循 `k' = k · f²`），确保在 Debug Motion Lab 下 `0.25x` / `0.5x` 慢放自动生效。
   - **无障碍减弱动态**：动效幅度必须通过 `rememberReducedMotion()` 缩放衰减。
   - **单 Pass 硬件 GPU 模糊**：统一复用 `:core:liquidglass` 的 `rememberQuantizedBlurEffectPool()`，严禁再手写独立 `HashMap<Int, RenderEffect>`，更严禁逐帧调用 `AndroidRenderEffect.createBlurEffect(...)` 或重新引入已删除的 `dev.chrisbanes.haze`。
   - **触感与按压高光**：统一复用 `AmHaptics` 与 `:core:liquidglass` 的 `liquidButtonGesture` / `drawLiquidInteractiveHighlight` / `LiquidGlassTuning`。
3. **新模块接入工程脚手架**：
   - 新建 Gradle 模块必须复用 `build-logic` 约定插件（`amplayer.jvm.library` / `amplayer.android.library` / `amplayer.android.library.compose` / `amplayer.android.hilt`），严禁在模块 `build.gradle.kts` 内手写重复的 SDK/Kotlin/Compose 编译器配置。

#### 3. 防屎山代码体量与 120Hz 性能红线

1. **四层拆文件，拒绝巨石文件**：每个新功能模块按「**纯数学/算法内核**（零 Compose 布局耦合、可跑纯 JVM 120Hz 单测）→ **状态机（State/Controller）** → **视觉/光学原语（Glass/Modifier）** → **宿主与界面组装（Host/Screen）**」拆分为高内聚小文件（单文件目标控制在 **300–500 行以内**，参照 `:core:miniplayer` 与 `:core:contextmenu` 结构）。
2. **禁止向已知重型文件继续追加新功能**：`M1LibraryViewModel.kt`、`AppleMusicAppShell.kt`、`AmBottomTabCapsule.kt` 已列入 §10.3 治理清单；新增独立状态域或新交互时，必须新建独立的 State Holder / ViewModel / 子文件并通过组合接入，不得继续向大文件叠加状态字段或业务分支。
3. **120Hz 零重组与低发热硬约束**：
   - 任何高频变化值（播放毫秒进度、弹簧进度、手势偏移）必须通过稳定 lambda（如 `() -> Float` / `PositionProvider`）延迟到 `graphicsLayer` / `drawBehind` / `placeWithLayer` 读取，**禁止放入顶层 Compose State 引发整树重组**；
   - 严禁在动画帧内动态创建 `ContinuousRoundedRectangle` 裁剪路径或对全屏 `liquidGlassSource` 容器做缩放；
   - 不可见/退后台/被遮挡时立即停止所有帧时钟与着色器动画；
   - 涉及在线 Navidrome / OpenSubsonic 扫描或批量同步时，严格遵守并发上限 **`<= 4` 线程**；本地模式专属特性（如本地扫描规则）必须与在线服务器逻辑严格隔离。

#### 4. 新功能交付闭环清单（Definition of Done）

完成任意 New Feature 后，按顺序逐项收口后方可交付：

1. **纯 JVM 单元测试**：为数学内核、状态机、解析器、边界异常（`NaN`、空输入、快速打断反转）编写纯 JVM 单测，运行全模块单元测试全部通过。
2. **架构边界与 Release 洁净度核验**：确认 0 非法模块依赖（0 `kyant.backdrop` 泄漏、纯引擎 0 Compose 依赖）；若涉及 120Hz 热点路径，将包规则追加至 `app/src/main/baseline-prof.txt`；若引入第三方库，确保宽松许可并同步记录到 `NOTICE.md`。
3. **Debug 可视化调参（如涉及新动效/交互）**：优先在 `app/src/debug/.../motionlab/` 挂载隔离场景或模式切换开关（保持 Release 0 字节残留），便于 `0.25x` 慢放检视。
4. **构建、真机包投递与精简模拟器流畅性验收**：编译 `arm64-v8a` Debug + Release APK 并按 §2.2 铁律 #8 导出至 `<apk-export-dir>/`；按 §8.1b 在 `-s emulator-5554` 完成安装后主页 120Hz 流畅滑动、0 崩溃/0 ANR 检查。
5. **文档同步**：同步更新 `DEVELOPER_GUIDE.md` 中对应的模块拓扑/边界矩阵、源码导览、验证记录与 §10.2 TODO 状态。

---

### 9.1 新增一个 OpenSubsonic 接口

1. **定义 DTO 与映射**：在 `core/subsonic/.../dto/SubsonicDtos.kt` 补充 `@Serializable` DTO（字段给足默认值以兼容不同版本 Navidrome/Subsonic），并在 `SubsonicMappers.kt` 编写到 `:core:model` 领域对象的纯函数映射。
2. **声明客户端接口**：在 `core/subsonic/.../SubsonicApiClient.kt` 新增 `suspend fun`（如需向后兼容已有 Fake，提供安全默认实现）。
3. **实现网络调用**：在 `core/subsonic/.../network/DefaultSubsonicApiClient.kt` 通过 `httpExecutor.execute(...)` 发起请求，自动继承动态盐鉴权、`formPost` 协商、子路径归一化与 LAN→WAN 故障转移。
4. **补充 JVM 单测**：在 `core/subsonic/src/test/.../` 用 `MockWebServer` 覆盖正常 JSON、子路径与错误码路径。

### 9.2 新增一个 Room Schema 迁移（如 `v4 → v5`）

1. **新增 Entity / DAO**：在 `core/database/.../entity/` 与 `dao/` 新增表定义（主键与索引**必须包含 `serverId`** 以确保多服务器数据隔离）。
2. **升级版本号**：修改 `AmPlayerDatabase.kt` 的 `entities` 列表，将 `version` 由 `4` 升至 `5`，并在 `DatabaseModule.kt` 提供新 DAO。
3. **编写迁移 SQL**：在 `core/database/.../migration/DatabaseMigrations.kt` 新增 `MIGRATION_4_5` 并追加至 `DatabaseMigrations.ALL`（绝不启用 `fallbackToDestructiveMigration()`）。
4. **更新清理逻辑**：在 `OfflineFirstLibraryRepository.clearServerData()` 同步清理新表中对应 `serverId` 的记录。
5. **导出并测试 Schema**：编译后检查生成的 `core/database/schemas/.../5.json`，在 `core/database/src/androidTest/` 补充 `MigrationTestHelper` `v4 → v5` 迁移验证用例。

### 9.3 新增一个 `@IntoSet` 歌词数据源

1. **实现 `LyricsProvider`**：在 `core/lyrics/.../provider/` 新建类实现 `LyricsProvider`：
   ```kotlin
   class CustomLyricsProvider(
       private val okHttpClient: OkHttpClient,
       private val parserRegistry: LyricsParserRegistry,
   ) : LyricsProvider {
       override val priority: Int = 25 // 越小越先执行
       override val source: LyricsSource = LyricsSource.LRCLIB // 或先在 :core:model/LyricsModels.kt 扩展 LyricsSource 枚举
       override suspend fun fetch(song: Song, options: LyricsFetchOptions): LyricsTrack? {
           // 若属外部在线源，需检查用户 opt-in 开关后再请求网络，返回 parserRegistry.parse(...)
           return null
       }
   }
   ```
2. **注册 Hilt 多重绑定**：在 `core/lyrics/.../di/LyricsModule.kt` 添加 `@Provides @Singleton @IntoSet fun provideCustomLyricsProvider(...) : LyricsProvider`。无需修改 `DefaultLyricsRepository` 任何代码，新源会自动按 `priority` 接入回退链。
3. **编写单测**：在 `core/lyrics/src/test/` 验证开关关闭时 0 网络请求、命中时正确解析并注入间奏点。

### 9.4 新增一个 Debug Motion Lab 隔离场景

1. **编写隔离场景 Composable**：在 `app/src/debug/kotlin/com/amplayer/navidrome/debug/motionlab/MotionLabScenes.kt` 新增独立 `@Composable` 场景，所有动画 Spec 统一读取 `LocalAmMotionConfig.current`（如 `.tactilePressSpring()` 或新增对应配置项）。
2. **接入场景选择栏与参数映射**：在 `app/src/debug/.../motionlab/MotionLabScreen.kt` 将新场景标题追加到 `LabScenes`，并在 `activeStiffness` / `activeDamping` / `updateScenePhysics` 与内容 `when (selectedScene)` 分支中挂载该场景。
3. **验证 Release 隔离**：因为文件仅存在于 `app/src/debug/`，Release 构建无需任何改动；新增测试时在 `M6DailyDriverUiTest` 记得对横向滚动的 Tab 项先调用 `.performScrollTo().performClick()`。

### 9.5 新增一个状态栏歌词 ROM Sink

1. **实现 `StatusBarLyricsSink`**：在 `core/playback/.../lyrics/StatusBarLyricsSinks.kt` 新增实现类（如 `HyperOsStatusBarLyricsSink`），赋予唯一 `id`，在 `onLyricUpdate(payload)` 与 `onClear()` 中发送目标 ROM 协议广播/通知，且**所有系统 IPC 必须包裹在 `runCatching { ... }` 内**，确保异常不影响播放。
2. **注册到默认列表**：将其添加到 `BuiltInStatusBarLyricsSinks.createDefaults(context)`（或运行时通过 `StatusBarLyricsBridge.registerSink(...)` 动态注入）。
3. **零开销与单测验证**：`StatusBarLyricsBridge` 已在入口统一守卫 `if (!_isEnabled.value) return`，天然保证默认关闭时 0 IPC；在 `core/playback/src/test/.../StatusBarLyricsBridgeTest.kt` 补充校验。

### 9.6 复用「果冻模块」（`:core:jelly`）与新增 Jelly + LiquidGlass 联动动效模块规范

项目已将**时间缩放（`JellyTimeScale`）、非线性曲线、双曲橡皮筋阻力、越界果冻形变与锚点弹性散开数学（`JellyBloomMath`）**彻底下沉为 Layer-0 独立基础模块 **`:core:jelly`**（0 业务/设计系统/Hilt/Coil/Subsonic/Material3 依赖），并由 `:core:liquidglass` 通过 `api(projects.core.jelly)` 向上导出（`:core:designsystem-am` 中的 `AmJellyPhysics.kt` 保留兼容门面）：

1. **新增一个「果冻 + 液态玻璃」跨模块联动动效（例如：专辑与全局更多菜单的果冻弹性散开开启/关闭动画）**：
   - **真正轻量模块依赖（0 设计系统 / 0 ContextMenu 耦合）**：新模块（如未来独立的 `:core:jelly-bloom` 或 `:core:popover`）**只需依赖 `:core:liquidglass`**（自动 `api` 透传 `:core:jelly`），直接实现 `:core:jelly` 导出的 Layer-0 接口 **`JellyOverlayTransition`**（`openAnimationSpec(timeScale)` / `closeAnimationSpec(timeScale)` / `computeFrame(context)`），无需依赖 `:core:contextmenu`、`:core:designsystem-am`、Hilt、Coil、Subsonic 或数据库，编译秒级、纯 JVM 可测。
   - **零侵入接入更多菜单（`:core:contextmenu` 与 `:app`）**：在 `computeFrame(context)` 中调用 `JellyBloomMath.computeFrame(...)`（或自定义 C0 连续果冻散开曲线）并输出 `scaleX/scaleY/translation/contentAlpha` 以及同步的 **`glassOpticsWeight` / `backdropBlurFraction`**（直接驱动 `amUnifiedContextMenuGlassSurface` 折射、模糊、高光边、内外阴影与 Layer 0/1 暗幕背景虚化的相位锁定，无需改动 `ContextMenuHost.kt` 任何源码！）。
   - **全局或按场景启用**：
     - 全局切换：在根宿主包裹 `CompositionLocalProvider(LocalContextMenuTransition provides MyJellyBloomTransition)`；
     - 单点试用/分场景定制：在调用 `contextMenuState.show(..., transition = MyJellyBloomTransition)` 或 `showAlbumMenu` / `showSongMenu` / `showPlaylistMenu(..., transition = ...)` 时按需传入；
     - 慢放与减弱动态自动对齐：统一读取 `LocalJellyTimeScale.current`（由 `AppleMusicTheme` 与 `MotionLabScreen` 同步桥接）与 `rememberReducedMotion()`，并在 Debug Motion Lab 场景 4 内置「默认转场 / 果冻散开」实时切换与锚定 `•••` 按钮用于 `0.25x` 慢放检视。
   - **复用共享单 Pass GPU 模糊池**：若新浮层/弹窗需要局部内容或过渡虚化，直接调用 `:core:liquidglass` 的 `rememberQuantizedBlurEffectPool()`（支持归一化 `getOrNull(fraction, maxBlurPx)` 与直接像素半径 `getOrNullForRadiusPx(radiusPx)`，已供 `:core:liquidmenu` 与 `:core:miniplayer` 共用），避免重复手写 `HashMap<Int, RenderEffect>` 并自动在离场时释放原生引用。
2. **标准弹簧预设与核心 API（`:core:jelly` / `AmJellyPhysics`）**：
   - `ContainerExpandProfile` & `ContainerCollapseProfile`：通用容器扩张与收缩边界轻果冻回弹预设。
   - `ElasticBloomOpenProfile`（`ζ = 0.68f, k = 260f`）& `ElasticBloomCloseProfile`（`ζ = 0.88f, k = 380f`）：锚点菜单、气泡与卡片的果冻弹性散开/收拢标准预设。
   - `PageOverscrollProfile`（`ζ = 0.56f, k = 155f`）：全页顶部橡皮筋拉伸回弹（配套 `Modifier.amElasticPullStretch`）。
   - `CardPopProfile`（`ζ = 0.68f, k = 180f`）：弹窗、菜单卡片与浮空胶囊弹出回弹。
   - **边界过拉阻尼**：`JellyPhysics.rubberBand(excess, maxBreach, resistance)` / `applyNormalizedDragRubberBand(unclampedProgress)`。
   - **越界分解与体积守恒形变**：`JellyPhysics.decomposeOvershoot(rawProgress)` + `computeExpandBoundaryJelly` / `computeCollapseBoundaryJelly` / `computeSympathyJelly`。
   - **独立交互模块离线单测**：运行 `./gradlew :core:jelly:testDebugUnitTest :core:liquidmenu:testDebugUnitTest :core:miniplayer:testDebugUnitTest :core:contextmenu:testDebugUnitTest` 即可离线验证 120Hz 物理不变量。

---

## 10. 攻关路线图与待办计划表（TODO）

### 10.1 专项攻关顺位

1. **动态歌词页面模块（`:core:lyrics-ui`）**：
   - 在独立液态玻璃菜单引擎（`:core:liquidmenu` + `:core:contextmenu`）收口后，聚焦独立动态歌词模块开展 60Hz/120Hz 物理排版、逐字渲染、景深模糊、焦点自动隐藏与页面交互的深度视觉与动效攻关。

### 10.2 待办问题与优化计划表（TODO）

| 序号 | 待办事项 | 问题描述与优化目标 / 完成记录 |
| :---: | :--- | :--- |
| **1** | ✅ ~~【高优提前】播放页「前往目标专辑」跨专辑跳转短暂闪烁 Bug~~ | 已完成：`M1LibraryViewModel` 引入按 `DetailRouteKey(serverId, entityId)` 隔离的有界 `RouteDetailStateCache` 替代共享单槽状态，配合 `GoToTransitionGate` 在 `t=0ms` 预热目标专辑/艺人数据并受 `serverId` 守卫单次提交，彻底消除跨专辑跳转时的旧页闪现。 |
| **3** | ✅ ~~底栏渐变阴影未生效~~ | 已完成：在 `AmBottomChrome.kt` / `AmBottomChromeMath.kt` 与 `:core:liquidglass` `BackdropLuminanceSampler.kt` 中落地 5 阶内容亮度自适应底部渐变阴影（不裁剪外扩覆盖至屏底与左右边缘；浅色白底呈洁净雾白，滚入暗/彩色内容平滑过渡至 `~32%` 柔和暗影；深色主题保持 `~70%` 暗角并随亮度微调）。 |
| **4** | ✅ ~~本地音乐文件夹选择自由度与无专辑单曲归类问题~~ | 已完成：`LocalFolderManifest` 支持多目录追加、逐目录启停开关、移除与分目录曲目/状态统计；两遍目录分类将散落无专辑单曲独立归类为单曲专辑，并按「内嵌封面 → 同名图片 → 目录封面 → 专辑回填」优先级兜底展示封面。 |
| **5** | ✅ ~~本地音乐扫描提速 & 在线服务器并发严格限流~~ | 已完成：`:core:local-scanner` 落地 4 路并行元数据解析与增量缓存复用；在线 Navidrome / OpenSubsonic 同步链路独立严格限流至在途并发 `<= 4`。 |
| **6** | ✅ ~~专辑页曲风过多截断展示（仅取前两个）~~ | 已完成：新增 `AlbumMetadataFormatter`，支持多分隔符拆分（保留 `&` / `-`）与大小写不敏感去重，专辑元数据行严格展示至多 2 个曲风（`曲风1 / 曲风2`）。 |
| **7** | ✅ ~~专辑内曲目列表与细节 UI 优化（对齐参考截图）~~ | 已完成：对齐参考图重构 `AlbumDetailScreen` 细节——统一顶栏 `[Share | •••]` 液态玻璃胶囊与 `48dp` 操作栏、新增 2 行可折叠专辑简介、曲目行去除歌手副标题/单曲音质与时长并统一对齐左侧标星点与发丝分隔线。 |
| **8** | ✅ ~~Dock 栏静息态改为半透明遮罩、滑动时升格上层玻璃~~ | 已完成：默认开启 `LiquidOpticsPresets.gateDockRestingLens = true`（`LiquidSlidingLens` 静息态 0 折射/0 透镜/0 阴影纯遮罩，按压/滑动平滑升格折射透镜），联合 `BackdropLuminanceSampler` 实时采样背后 Layer 0 亮度平滑切换深/浅遮罩色调，并将主页图标更新为圆润实心小房子 `AmIcons.ListenNow`。 |
| **9** | ✅ ~~液态玻璃按钮按压高光亮度调暗~~ | 已完成：全应用液态玻璃按钮按压指尖与边缘高光经 `LiquidPressHighlightTuning`（`masterBrightnessScale = 0.45f` / `lensSheenBrightnessScale = 0.50f`）校准收敛，反馈克制自然。 |
| **10** | ✅ ~~本地音乐扫描器高级规则优化（对标 Poweramp 扫描器，仅限本地音乐扫描生效）~~ | 已完成：在 0-Compose 独立模块 `:core:local-scanner` 与本地设置面板完整落地多值标签 Chip 词边界分隔符、`UnSplit` 艺人白名单、非 Unicode 旧标签编码自动/手动切换、`.m3u` 强制 UTF-8 开关、`.cue` 虚拟分轨专辑（含 Media3 切片与 APE 播放）及一键恢复默认，与在线服务器完全隔离。 |

### 10.3 后续架构演进护栏（防屎山治理清单）

已完成 **Layer-0 `:core:jelly` 抽取、`:core:liquidglass` 共享 `QuantizedBlurEffectPool` 与时间缩放统一、`:core:contextmenu` 可插拔 `ContextMenuTransition`、`AmBottomChrome.kt` 三文件高内聚拆分、按路由键隔离的 `RouteDetailStateCache`（根治 TODO #1）、独立 0-Compose 本地扫描引擎 `:core:local-scanner` 抽取，以及以下全部 4 项结构债务收敛**：

1. **✅ ~~按路由键隔离专辑/艺人/歌单详情态 & 按领域拆分 `M1LibraryViewModel.kt`~~**：
   - 已完成：已将原巨石 `M1LibraryViewModel` 拆分为 `ServerSessionViewModel`、`LibraryBrowseViewModel`（含 Room Paging 3 发行时间排序与 `RouteDetailStateCache`）、`UiSettingsViewModel` 及跨 ViewModel 切服硬隔离协调器 `ServerSessionCoordinator`。
2. **✅ ~~收缩 `AppleMusicAppShell.kt` 重组半径~~**：
   - 已完成：抽取 `AppShellNavigationState` 状态持有器以及 `AppShellBrowseHost` / `AppShellOverlayHosts` 子容器宿主，将 Tab / 详情路由 / 底栏 / 模态 / 播放页状态订阅下沉至各自宿主，顶层 `AppleMusicAppShell.kt` 精简至 ~215 行。
3. **✅ ~~下沉本地扫描引擎为 0-Compose 独立模块 `:core:local-scanner`（承接 TODO #4 / #5 / #10）~~**：
   - 已完成：本地多文件夹清单、4 路并行元数据解析与增量缓存复用、散落单曲归类与封面回退、RIFF/RF64 WAV 标签解析及 Poweramp 风格扫描器规则（多值 Chip 词边界拆分、`UnSplit` 白名单、旧标签编码、`.m3u`、`.cue` 虚拟分轨）均已独立收口至 0-Compose 模块 `:core:local-scanner`，并与在线 Navidrome / OpenSubsonic 并发上限 `<= 4` 严格解耦。
4. **✅ ~~清理历史遗留与统一锚点浮层动效~~**：
   - 已完成：已彻底移除废弃死代码 `AmUnifiedPlayerMorph.kt`（全仓 0 引用）；`NowPlayingGoToSheet.kt` 全面迁移至 `:core:liquidmenu` / `:core:contextmenu`（`showNowPlayingGoToMenu` + `LiquidMenuOverlayHost`），消除重复自绘弹出逻辑。
