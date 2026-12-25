# WeiloX — 架构与开发指南

> 面向参与 **WeiloX**（原生 Android Navidrome / OpenSubsonic、本地无损与隔离插件音源客户端）的开发者与 AI 代理。
> - **唯一可信源（SSOT）**：版本号见 [app/build.gradle.kts](app/build.gradle.kts)，依赖锁定见 [gradle/libs.versions.toml](gradle/libs.versions.toml)，22 模块边界见 [ModuleBoundaryRules.kt](build-logic/convention/src/main/kotlin/com/amplayer/navidrome/buildlogic/ModuleBoundaryRules.kt)。
> - 若本机存在未入库的私有 `DEVELOPER_GUIDE.local.md`，开发与交付须一并遵守；严禁将本机路径、端口、凭据或私有工作流写入 Git 跟踪文件。

### 按需读取与用途导航

| 任务场景 | 必读专题文档 |
| :--- | :--- |
| 使用 ADB 自动化 / 诊断抓包 / MCP | [ADB_AUTOMATION_GUIDE.md](docs/ADB_AUTOMATION_GUIDE.md) |
| 新增功能同步适配自动化与插件 | [ADB_AUTOMATION_ADAPTATION.md](docs/ADB_AUTOMATION_ADAPTATION.md) |
| 维护 `:core:automation` 引擎与安全边界 | [ADB_AUTOMATION_ARCHITECTURE.md](docs/ADB_AUTOMATION_ARCHITECTURE.md) |
| 插件开发入门、核心 51 钩子与热重载 | [PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md) · [Schema](docs/plugin-sdk/plugin.manifest.schema.json) |
| 插件流媒体/DRM/SABR、认证、扩展与排障 | [PLUGIN_DEVELOPMENT_ADVANCED.md](docs/PLUGIN_DEVELOPMENT_ADVANCED.md) / [EN](docs/PLUGIN_DEVELOPMENT_ADVANCED.en.md) |
| 插件离线/真机测试与 51 钩子测试矩阵 | [PLUGIN_TESTING_GUIDE.md](docs/PLUGIN_TESTING_GUIDE.md) · [Reference](docs/PLUGIN_TESTING_REFERENCE.md) |
| 端到端数据流、120Hz、液态玻璃与转场 | [ARCHITECTURE_INVARIANTS.md](docs/ARCHITECTURE_INVARIANTS.md) |

---

## 1. 工程纪律、反屎山与防幻觉验证红线

### 1.1 文档保鲜机制
- **按结构变化更新**：日常功能与版本号递增不改本文档；**仅增删 Gradle 模块、变更跨模块硬不变量或调整构建/发布链路时更新**。
- **机械门禁**：本文档 `<= 16 KB`、全仓相对链接、反引号路径/模块真实性与隐私词零泄漏由 `verifyJvm` 中的 `DocIntegrityTest` 硬校验；各 `docs/*.md` 按用途拆分保单次可读（`<= 40 KB`）。
- **插件契约强同步**：插件契约、运行时、流/DRM/预热或 UI 变动须同步中英插件指南与 `docs/plugin-sdk`（Schema、`weilox-plugin.d.ts`、demo）。

### 1.2 反屎山与根因优先
- **最小改动 = 彻底消除根因所需最小范围**：禁以“小 PR / 改动大 / 不顺手重构”为由堆兜底分支、加布尔开关或写注释交差；“不顺手重构”仅禁改无关邻近模块与风格。
- **宿主壳优先与一次配好（插件 + 自动化分层减负）**：WeiloX 本质为音源/插件宿主壳，新增功能或 UI 须在同次改动内一次配好插件适配（能力门控、可选钩子、缺失降级）与自动化适配：**L1 必选轻注册**（`.automationTarget`、`RegisterAutomationScrollContainer`——自动走 `AppUiAutomationScrollExecutor` 通用渐进滚动扫描无需硬编码索引、局部弹层 `clearAndSetSemantics`+返回关闭、准确条件 `reachable`/状态暴露）与 **L2 按需扩展**（核心渲染/动效/播放管线或插件契约变动再补 `DiagnosticsSource` 或 `plugin.test.*`，详单见 [ADB_AUTOMATION_ADAPTATION.md](docs/ADB_AUTOMATION_ADAPTATION.md)），严禁留存排查盲区。
- **跨边界熔断**：若根因修复涉及跨模块契约重构且超出当前授权范围，立即停止打补丁，向用户汇报根因与改造方案待拍板。
- **机械卫生护栏（`CodeHygieneGuardTest`，随 `verifyJvm`）与基线门禁**：
  - `src/main` 新增 `.kt` 文件 `<= 500` 行，新增 `@Composable` 参数 `<= 15`（存量 5 类棘轮锁于 `app/src/test/resources/hygiene/`，只降不升）；
  - 禁 `TODO()`/`NotImplementedError` 及 `TODO`/`FIXME`/`HACK`/`WORKAROUND`；死代码 `@Suppress` 只降不升，`compose_stability_config.conf` 类名须真实存在；
  - 协程/`suspend` 统一用 `:core:common` 的 `runSuspendCatching`，禁裸 `runCatching` 或宽 `catch` 吞 `CancellationException`；
  - 合并前必过 `:app:verifyHygieneBaselineHistory -PbaselineTargetBranch=main`（校验 HEAD/暂存/工作区零抬高）。

### 1.3 WeiloX 注释三选一准入制
仅允许三类注释：1) **上游/外部约束**（附 URL 或依赖/协议/ROM 版本）；2) **非显然硬不变量**（“约束 + 违背故障”，优先配单测）；3) **跨模块公开契约 KDoc**（限 `:core:source` 与公共 API）。严禁里程碑/阶段编号、外部规划引用、“以前如何现改为如何”、走捷径借口或复述字面逻辑。

### 1.4 防幻觉验证纪律
1. **先读后引**：改/引类名、API、路径或 Gradle task 前须先读取真实声明。
2. **末改后实跑**：任何“已通过/已修复”须在**最后一次编辑后**实跑并附真实输出或 `scripts/verify-delivery.sh` 回执，禁复用旧输出或删弱断言。
3. **独立复核与测试分层**：跨模块、播放/DB、UI 动效变更或 `/swarm` 任务须独立核验真实 `git diff` 与命令输出；区分纯 JVM 单测与真实 Compose/仪器化测试，禁凭状态机单测宣称触摸或无障碍已验，如实报告跳过与既有失败项。
4. **运行时以实测为准**：UI、动效、帧率与功耗须凭真实截帧、`dumpsys gfxinfo`/`top -H`/`logcat`/`meminfo` 验证。

### 1.5 视觉/动效与净室安全
- 改 UI/动效优先检索 `third-party/mochi-compose` 复用物理与控件；细节未明先向用户索要参考视频逐帧对齐。
- 全仓净室 Kotlin/Compose（`GPL-3.0-or-later`，内置 FFmpeg `LGPL-2.1-or-later`），零内置第三方音源脚本或域名。
- 严禁向 Git 跟踪文件写入密钥、密码、API Key、keystore 凭据、本机绝对路径、本地端口或私网 IP。

---

## 2. 模块分层与落位速查（22 模块）

> 全部 22 模块的依赖白名单、纯 JVM / 0-Compose / 0-Hilt、唯一 `io.github.kyant0:backdrop` 隔离及零循环约束由 `verifyModuleBoundaries`（SSOT：[ModuleBoundaryRules.kt](build-logic/convention/src/main/kotlin/com/amplayer/navidrome/buildlogic/ModuleBoundaryRules.kt)）随 `verifyJvm` 构建期硬校验。

| 分层 | 模块 | 职责与新代码落位 | 核心隔离约束 |
| :--- | :--- | :--- | :--- |
| **L0 纯 JVM 底座** | `:core:model`, `:core:source`, `:core:media-container`, `:core:recommendations` | 领域模型、音源与插件契约、容器/二进制解析、每日推荐纯函数排序器 | **纯 JVM（0 Android/Compose/OkHttp/Room/Media3）**；`:core:model` 同步登记 `compose_stability_config.conf` |
| **L1 0-Compose 引擎层** | `:core:common`, `:core:automation`, `:core:plugin-runtime`, `:core:network`, `:core:subsonic`, `:core:database`, `:core:playback`, `:core:lyrics`, `:core:local-scanner` | 协程与诊断门控、ADB 调试自动化、`isolatedProcess` QuickJS 沙箱、宿主 HTTP/TLS/封面缓存/音源存储、OpenSubsonic、Room SSOT/Paging/FTS4、Media3 播放/DSP/离线、歌词 `@IntoSet` 源、本地扫描 | **全部 0 Compose**；`:core:automation` 禁 Room/Media3/OkHttp；`:core:plugin-runtime`/`:core:network`/`:core:subsonic` 禁 Room/Media3；按 `serverId` 隔离 |
| **L2 光学与 UI 组件层** | `:core:jelly`, `:core:liquidglass`, `:core:liquidmenu`, `:core:designsystem-am`, `:core:miniplayer`, `:core:contextmenu`, `:core:lyrics-ui` | Layer-0 纯物理、液态玻璃光学与模糊池、独立液态菜单、Mochi iOS 26 主题/底栏/流体/封面、迷你播放器形变、上下文菜单适配、120Hz 动态歌词 UI | **仅 `:core:liquidglass` 允许直接依赖 `io.github.kyant0:backdrop`**；除 `:core:designsystem-am` 外全部 0 Hilt；全部 0 Room/Media3 |
| **L3 应用壳与基准层** | `:app`, `:benchmark` | 薄壳组装、导航转场状态机、协调器化 ViewModel、插件/设置/播放页 UI、Glance、备份 v5、Debug 工具（Release 空桩）；Macrobenchmark 与 Baseline Profile | `ui/browse`+`ui/plugin`（浏览/插件/播客）、`ui/settings`（设置/存储）、`ui/player`（播放/弹层）、`ui/navigation`（转场状态机）；`:benchmark` 不打入正式 APK |

### 工具链与升级约束
- 统一使用 **JDK 17**；版本号以 [app/build.gradle.kts](app/build.gradle.kts) 为准（`GeneratePluginHostVersionTask` 自动同步插件宿主版本），依赖锁定以 [gradle/libs.versions.toml](gradle/libs.versions.toml) 为准。
- 受 AGP 8.x 与 `compileSdk 36` 约束，**禁止单独升级** `coil3 >= 3.6`、`backdrop >= 2.x`、`lyrics-ui >= 2.x`、`hilt >= 2.59`。

---

## 3. 跨模块硬不变量与扩展检查点

### 3.1 无法从代码直接推演的硬不变量
1. **覆盖升级零损**：永不修改 `applicationId`（`com.amplayer.navidrome`）、包名、`amplayer.*` 前缀与 Room 数据库名；OpenSubsonic 客户端标识保持 `WeiloX`；生产代码严禁 `fallbackToDestructiveMigration()`（`CodeHygieneGuardTest` 硬锁）。
2. **`:source_sandbox` 隔离进程安全**：插件沙箱运行于 `isolatedProcess="true"`，**`AmPlayerApp` 必须在 `onCreate()` 入口 `if (Process.isIsolated()) return` 且严禁字段 `@Inject`**（`CodeHygieneGuardTest` 硬锁）。
3. **并发、隐私与隔离锁**：
   - OpenSubsonic 单服跨通道并发 `<= 4`（`SubsonicRequestBudget`）；
   - 每日推荐隐藏云歌单 **`WeiloX·每日推荐`** 与 **`WeiloX·不推荐`** 强制 `!isPublic`，检出公开即在 `NonCancellable` 锁回私有并抛 `PlaylistPrivacyException`；
   - 插件源（`plugin:*`）禁写 Room 曲库表；Cookie/`userVariables`/`env.storage`/SABR 会话禁入 Backup v5 或明文日志；
   - 插件异步拉取、分页与 SWR 快照须校验 `(epoch, serverId, requestToken, authRevision, isLoggedIn)` 并以 `finally` + `invokeOnCompletion` 清 loading；播客 `episodeResumeMap` 按单集 `episode.serverId` 隔离；
   - 歌词分享退出期由 `NowPlayingFullScreenAnimatedOverlay` 同步屏蔽指针与无障碍，`LyricsShareCardSheet` 经 `actionsEnabled` 阻断新导出且不中断已启动导出；导出封面校验 `<serverId>:<coverArtId>` 归属后冻结（未命中/跨源/无封面回退空占位）；
   - 转场状态机（`IosNavTransitionState`/`AlbumZoomSourceRegistry`/`AlbumZoomFrameResolver`/`AnchorPredictiveBackState`）与存储清理（`StorageManagementCoordinator`）保持所有权清晰与纯函数可测。
4. **体积与双语纯度**：Release `arm64-v8a` APK 严格 `< 30 MB`（CI 与 `scripts/verify-delivery.sh` 硬校验）；全局中英双语由 `BilingualLocalizationPurityTest` 自动发现全仓含 `strings*.xml` 模块并校验 key 对齐、英文零 CJK 与源码零硬编码中文。
5. **120Hz 与低发热 5 条铁律**（详规见 [ARCHITECTURE_INVARIANTS.md](docs/ARCHITECTURE_INVARIANTS.md)）：
   - 进度/弹簧/亮度/IME 经稳定 lambda 延迟至绘制/层阶段，源锚点统一零 `composed` `Modifier.Node`；
   - 底层 Backdrop 单 Pass、顶栏限高录制，全屏页与弹窗打开时停录底层；
   - 重型底栏跨 IME 常驻仅位移、纵向滚动门控，转场期暂停 `toImageBitmap()` 亮度采样；
   - 模糊池复用、遮挡/后台/暂停彻底停动画保静置 `≈0` 帧、`:source_sandbox` 空闲归 0 MB；
   - 形变与转场保持连续液态玻璃不白闪，靠安全钳位、空 `lensEffect` 回退与防递归守卫防崩。

### 3.2 高频扩展检查点
- **插件契约/运行时/流/UI 变动**：改 `:core:source` 与单测 → 同步中英插件指南与 `docs/plugin-sdk` → 跑 `verifyPluginScript`、`testPluginContract` 与 `packPluginZip`。
- **Room 数据库升级**：Entity/DAO 按 `serverId` 隔离 → 升版本 → `core/database/src/main/kotlin/com/amplayer/navidrome/core/database/migration/DatabaseMigrations.kt` 写显式 SQL → 同步 `clearServerData()` → 校验 `core/database/schemas` 导出与迁移单测。
- **新增 OpenSubsonic 接口**：`SubsonicDtos`（全字段默认值）→ `SubsonicMappers` → `SubsonicApiClient` → `DefaultSubsonicApiClient`（经 `httpExecutor.execute` 走 4 并发预算）→ `MockWebServer` 单测。
- **新增 `@IntoSet` 歌词源或状态栏歌词 Sink**：歌词源注册于 `core/lyrics/src/main/kotlin/com/amplayer/navidrome/core/lyrics/provider`（外部源加开关门控）；状态栏 Sink 注册于 `core/playback/src/main/kotlin/com/amplayer/navidrome/core/playback/lyrics/StatusBarLyricsSinks.kt`，IPC 必容错包裹且默认关闭。
- **新增功能（插件与自动化一次配好）**：先落地插件能力/降级适配，再按 §1.2 完成 **L1 必选**（域内 `*Automation.kt` + 滚动容器 + 弹层语义/返回 + 条件 `reachable`/`/v1/state`）与 **L2 按需**（核心管线/契约变动再补 `DiagnosticsSource` 或 `plugin.test.*`），详见 [ADB_AUTOMATION_ADAPTATION.md](docs/ADB_AUTOMATION_ADAPTATION.md) / [PLUGIN_TESTING_GUIDE.md](docs/PLUGIN_TESTING_GUIDE.md)。

### 3.3 高风险改动与实机验收规范
高风险范围：**插件认证/会话/并发分页、跨音源与播客断点、播放队列/Media3/DSP/Direct Bypass、歌词时钟与 NowPlaying/分享手势、AlbumZoom/AnchorCard/IosParallaxNavTransition/预测性返回、液态玻璃/120Hz、缓存与永久下载保护、Room 迁移/Backup v5、跨模块公开 API 与 Gradle 依赖**（改公开 API 先评估调用方与 ABI）。

执行闭环：**可撤销基准 → 单步最小改 → 定向 JVM/Compose 测试 → 核 `git diff` → 同签名 APK 真机实测（截帧/`gfxinfo`/`logcat`）→ 无回归再推进**。禁叠加未验高风险改动，禁以 `git reset --hard`/卸载/清库掩盖回归。

---

## 4. 标准构建、校验、验收与发布命令

> 统一使用 JDK 17（Linux 典型路径 `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64`）。多设备环境**严禁裸 `adb`**，一律显式带 `-s <serial>`。

```bash
# 1. 模块边界 + 卫生护栏 + 基线防抬高 + 文档完整性 + JVM 单测 + androidTest 编译
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyModuleBoundaries verifyJvm :app:verifyHygieneBaselineHistory -PbaselineTargetBranch=main :app:assembleDebugAndroidTest --no-daemon

# 2. 交付一键校验（verifyJvm + lintVitalRelease；--with-apk 编 arm64-v8a 并校验 < 30 MB）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash scripts/verify-delivery.sh --with-apk

# 3. 单独构建 Release APK + lintVitalRelease（keystore.properties 或 CI 自动 v2+v3 签名）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :app:assembleRelease :app:lintVitalRelease --no-daemon

# 4. 无头模拟器（必带 -no-window；或复用 scripts/run-emulator-test.sh）与性能/功耗验收
"$ANDROID_HOME/emulator/emulator" -avd amplayer_api35 -port 5554 \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-x86_64-release.apk
adb -s emulator-5554 shell am start -W -n com.amplayer.navidrome/.Launcher8ManW2
adb -s emulator-5554 shell "dumpsys gfxinfo com.amplayer.navidrome reset && sleep 3 && dumpsys gfxinfo com.amplayer.navidrome | head -n 30"
adb -s emulator-5554 shell "PID=\$(pidof com.amplayer.navidrome); top -b -n 2 -d 1 -H -p \$PID | head -n 20; dumpsys meminfo com.amplayer.navidrome | head -n 25"
adb -s emulator-5554 shell "dumpsys gfxinfo com.amplayer.navidrome framestats | head -n 40"
adb -s emulator-5554 logcat -d | grep -cE 'FATAL EXCEPTION|Fatal signal|ANR in com\.amplayer\.navidrome|SQLiteConnectionPool'

# 5. 发布与晋升：git push origin main 自动发 Test Pre-release（最多留 1 个 Stable + 1 个 Test）；仅用户要求时手动晋升正式版：
gh workflow run android-build.yml --ref main -f mode=promote_stable -f promote_tag=v<version> -f release_notes="<更新汇总>"

# 6. 社区插件离线 QuickJS 校验与打包
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg --no-daemon
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip --no-daemon
```
