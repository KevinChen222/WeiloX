# WeiloX — 架构与开发指南

> 面向参与 **WeiloX**（原生 Android Navidrome / OpenSubsonic、本地无损与隔离插件音源客户端）的开发者与 AI 代理。
> - **唯一可信源（SSOT）**：版本号见 [app/build.gradle.kts](app/build.gradle.kts)，依赖锁定见 [gradle/libs.versions.toml](gradle/libs.versions.toml)，21 模块依赖白名单见 [ModuleBoundaryRules.kt](build-logic/convention/src/main/kotlin/com/amplayer/navidrome/buildlogic/ModuleBoundaryRules.kt)。
> - **按需专题文档**：端到端数据流与 120Hz/液态玻璃/转场深水区见 [docs/ARCHITECTURE_INVARIANTS.md](docs/ARCHITECTURE_INVARIANTS.md)；插件契约与 SDK 见 [docs/PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md)、[docs/PLUGIN_DEVELOPMENT_GUIDE.en.md](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md) 与 [docs/plugin-sdk/plugin.manifest.schema.json](docs/plugin-sdk/plugin.manifest.schema.json)；ADB 自动化见 [docs/ADB_AUTOMATION_GUIDE.md](docs/ADB_AUTOMATION_GUIDE.md)。
> - 若本机存在未入库的私有 `DEVELOPER_GUIDE.local.md`，开发与交付须一并遵守；严禁将本机路径、端口、凭据或私有工作流写回任何 Git 跟踪文件。

---

## 1. 工程纪律、反屎山与防幻觉验证红线

### 1.1 文档保鲜机制
- **废除“每次发版/小改动必同步本文档”**：日常功能迭代与版本号递增不再修改本文档；**仅在增删 Gradle 模块、变更跨模块硬不变量或调整构建/发布链路时更新本文档**。
- **机械门禁**：本文档体量（`<= 16 KB`）、全仓文档相对路径链接、反引号路径/模块真实性与隐私词零泄漏均由 `verifyJvm` 中的 `DocIntegrityTest` 硬校验。
- **插件契约强同步**：凡涉及插件契约、运行时、网络/DRM/自适应流、预热或插件 UI 变动，必须同步更新中英双语插件指南与 `docs/plugin-sdk`（Schema、`weilox-plugin.d.ts`、demo）。

### 1.2 反屎山与根因优先
- **最小改动 = 彻底消除根因所需的最小范围**：严禁以“小 PR / 改动太大 / 不顺手重构”为借口，在症状处堆叠兜底分支、塞入新布尔开关或写注释交差。“不顺手重构”仅禁止改动与当前根因无关的邻近模块或代码风格。
- **跨边界熔断**：若根因修复涉及跨模块契约重构且超出当前授权范围，立即停止打补丁，向用户汇报根因与改造方案待拍板。
- **机械卫生护栏（`CodeHygieneGuardTest`，挂入 `verifyJvm`）与历史防抬高门禁**：
  - 生产源码（`src/main`）新增 `.kt` 文件硬上限 `<= 500` 行，新增 `@Composable` 函数参数上限 `<= 15`（存量 5 类棘轮基线锁于 `app/src/test/resources/hygiene/`，只降不升）；
  - 严禁出现 `TODO()`、`NotImplementedError` 及 `TODO`/`FIXME`/`HACK`/`WORKAROUND` 占位注释；死代码 `@Suppress` 只降不升，`compose_stability_config.conf` 显式类名必须真实存在；
  - 协程与 `suspend` 内统一复用 `:core:common` 的 `runSuspendCatching`，严禁裸 `runCatching` 或宽泛 `catch` 静默吞掉 `CancellationException`；
  - 合并前必过 `:app:verifyHygieneBaselineHistory -PbaselineTargetBranch=main`，强校验 HEAD、暂存区与工作区无任何基线抬高或违规新增。

### 1.3 WeiloX 注释三选一准入制
仅允许写入以下三类注释，其余一律不写：
1. **上游/外部不可控约束**：附可验证 URL 或精确依赖/协议/ROM 版本（如 ColorOS 私有属性、AGSL/SQLite/Media3 底层行为）；
2. **非显然硬不变量**：一句话说明“必须守住的约束 + 违背会引发的具体故障”，优先配套单测锁定；
3. **跨模块公开契约 KDoc**：限 `:core:source` 与跨模块公共 API。

**注释硬禁区**：严禁里程碑/阶段/日程编号（如 `M6.x`/`Stage`/`Day 2`）、引用外部或已删规划文档、记录“以前如何现改为如何”、为走捷径写借口，或复述代码字面逻辑。

### 1.4 防幻觉验证纪律
1. **先读后引**：严禁凭记忆猜类名、API、文件路径或 Gradle task；修改或引用前必须用工具读取真实声明。
2. **末改后实跑**：任何“已通过/已修复”声明必须在**最后一次编辑后**实跑命令，并附真实输出或 `scripts/verify-delivery.sh` 机器回执；严禁复用旧输出或删弱断言。
3. **独立复核与测试分层**：跨模块、播放/DB、UI 动效变更或 `/swarm` 多代理任务，须由独立核验视角对照真实 `git diff` 与原始命令输出复核；区分纯 JVM 状态测试与真实 Compose/仪器化交互测试，禁止仅凭状态机单测宣称触摸或无障碍路径已验证，且须如实报告所有跳过或既有失败项。
4. **运行时以实测为准**：UI、动效、帧率与功耗必须凭真实截帧、`dumpsys gfxinfo`/`top -H`/`logcat`/`meminfo` 验证，禁止凭读代码臆断。

### 1.5 视觉/动效与净室安全
- 修改或修复 UI/动效前优先检索 `third-party/mochi-compose`，复用其既有物理与控件实现；视觉或交互细节未明先向用户索要短参考视频逐帧对齐，不凭空臆测。
- 全仓净室独立 Kotlin/Compose 编写（`GPL-3.0-or-later`，内置 FFmpeg `LGPL-2.1-or-later` 随仓附源码与脚本），零内置第三方音源脚本或域名。
- 严禁向 Git 跟踪文件写入密钥、密码、API Key、keystore 凭据、本机绝对路径、本地端口或私网 IP。

---

## 2. 模块分层与落位速查（21 模块）

> 全部 21 模块的依赖白名单、纯 JVM / 0-Compose / 0-Hilt、唯一 `io.github.kyant0:backdrop` 隔离及零循环约束由 `verifyModuleBoundaries`（SSOT：[ModuleBoundaryRules.kt](build-logic/convention/src/main/kotlin/com/amplayer/navidrome/buildlogic/ModuleBoundaryRules.kt)）随 `verifyJvm` 构建期硬校验。

| 分层 | 模块 | 职责与新代码落位 | 核心隔离约束 |
| :--- | :--- | :--- | :--- |
| **L0 纯 JVM 底座** | `:core:model`, `:core:source`, `:core:media-container`, `:core:recommendations` | 领域模型、音源与插件契约、容器/二进制解析、每日推荐纯函数排序器 | **纯 JVM（0 Android/Compose/OkHttp/Room/Media3）**；`:core:model` 同步登记 `compose_stability_config.conf` |
| **L1 0-Compose 引擎层** | `:core:common`, `:core:automation`, `:core:plugin-runtime`, `:core:subsonic`, `:core:database`, `:core:playback`, `:core:lyrics`, `:core:local-scanner` | 协程与诊断门控、ADB 调试自动化、`isolatedProcess` QuickJS 沙箱、OpenSubsonic、Room SSOT/Paging/FTS4、Media3 播放/DSP/离线、歌词 `@IntoSet` 源、本地扫描 | **全部 0 Compose**；`:core:automation` 禁 Room/Media3/OkHttp；`:core:plugin-runtime`/`:core:subsonic` 禁 Room/Media3；按 `serverId` 隔离 |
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
   - 歌词分享退出期由 `NowPlayingFullScreenAnimatedOverlay` 同步屏蔽指针（`blockPointersWhenOutgoing`）与无障碍（`clearAndSetSemantics`），`LyricsShareCardSheet` 经 `actionsEnabled` 阻断新导出且不打断已启动导出；导出封面校验 `<serverId>:<coverArtId>` 归属后冻结（冷未命中/跨源/无封面回退空占位）；
   - 转场状态机（`IosNavTransitionState`/`AlbumZoomSourceRegistry`/`AlbumZoomFrameResolver`/`AnchorPredictiveBackState`）与存储清理（`StorageManagementCoordinator`）保持所有权清晰与纯函数可测。
4. **体积与双语纯度**：Release `arm64-v8a` APK 严格 `< 30 MB`（CI 与 `scripts/verify-delivery.sh` 硬校验）；全局中英双语由 `BilingualLocalizationPurityTest` 自动发现全仓含 `strings*.xml` 模块并校验 key 对齐、英文零 CJK 与源码零硬编码中文。
5. **120Hz 与低发热 5 条核心铁律**（7 条端到端数据流、液态玻璃金字塔、容器转场与 ColorOS 机制见 [docs/ARCHITECTURE_INVARIANTS.md](docs/ARCHITECTURE_INVARIANTS.md)）：
   - 零高频顶层重组与滚动期坐标遍历：进度/弹簧/亮度/IME 经稳定 lambda 延迟至绘制/层阶段，源锚点统一零 `composed` `Modifier.Node`；
   - 单 Pass 录制与作用域隔离：底层 Backdrop 单 Pass 录制、顶栏限高录制，全屏页与弹窗打开时停录底层；
   - 重型底栏跨 IME 常驻仅位移、纵向滚动门控，且转场期暂停 `toImageBitmap()` 亮度采样；
   - 模糊效果池复用、遮挡/后台/暂停彻底停摆动画保静置 `≈0` 帧、`:source_sandbox` 空闲自动归 0 MB；
   - 形变与转场保持连续液态玻璃不降级白闪，靠安全钳位、空 `lensEffect` 回退与防递归守卫防崩。

### 3.2 高频扩展检查点
- **插件契约/运行时/流/UI 变动**：先改 `:core:source` 与单测 → 同步中英 [PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md) / [PLUGIN_DEVELOPMENT_GUIDE.en.md](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md)、`docs/plugin-sdk`（Schema、`weilox-plugin.d.ts`、demo）→ 跑 `verifyPluginScript` 与 `packPluginZip`。
- **Room 数据库升级**：Entity/DAO 按 `serverId` 隔离 → 升版本 → `core/database/src/main/kotlin/com/amplayer/navidrome/core/database/migration/DatabaseMigrations.kt` 写显式 SQL → 同步 `clearServerData()` → 校验 `core/database/schemas` 导出与迁移单测。
- **新增 OpenSubsonic 接口**：`SubsonicDtos`（全字段默认值）→ `SubsonicMappers` → `SubsonicApiClient` → `DefaultSubsonicApiClient`（经 `httpExecutor.execute` 走 4 并发预算）→ `MockWebServer` 单测。
- **新增 `@IntoSet` 歌词源或状态栏歌词 Sink**：歌词源注册于 `core/lyrics/src/main/kotlin/com/amplayer/navidrome/core/lyrics/provider`（外部源加开关门控）；状态栏 Sink 注册于 `core/playback/src/main/kotlin/com/amplayer/navidrome/core/playback/lyrics/StatusBarLyricsSinks.kt`，IPC 必容错包裹且默认关闭。
- **新增自动化页面/控件**：在所属域 `*Automation.kt` 实现 `@IntoSet` 贡献器并按 [ADB_AUTOMATION_GUIDE.md](docs/ADB_AUTOMATION_GUIDE.md) 6 项清单接入。

### 3.3 高风险改动与实机验收规范
高风险范围：**插件认证/会话隔离/并发分页、跨音源与播客断点隔离、播放队列/Media3/DSP/Direct Bypass、歌词时钟与 NowPlaying/分享弹层手势、AlbumZoom/AnchorCard/IosParallaxNavTransition/预测性返回、液态玻璃与 120Hz 渲染、缓存清理与永久下载保护、Room 迁移与 Backup v5、跨模块公开 API 与 Gradle 依赖**（`:core:playback`/`:core:database` 下载模型与 `:core:designsystem-am`/`:core:subsonic` 封面契约保持共享边界，改动跨模块公开 API 须先评估全部调用方与 ABI）。

执行闭环：**可独立撤销基准 → 单步最小修改 → 定向 JVM 与真实 Compose/仪器化测试 → 核查 `git diff` → 构建同签名候选 APK 并完成真机实测与截帧/`gfxinfo`/`logcat` 核验 → 确认无回归后再推进**。严禁叠加未验证高风险改动，严禁用 `git reset --hard` / 卸载应用 / 清库掩盖回归。

---

## 4. 标准构建、校验、验收与发布命令

> 统一使用 JDK 17（Linux 典型路径 `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64`）。多设备环境**严禁裸 `adb`**，一律显式带 `-s <serial>`。

```bash
# 1. 模块边界 + 卫生护栏 + 历史基线防抬高 + 文档完整性 + 全模块 JVM 单测 + androidTest 编译
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyModuleBoundaries verifyJvm :app:verifyHygieneBaselineHistory -PbaselineTargetBranch=main :app:assembleDebugAndroidTest --no-daemon

# 2. 交付一键校验与机器回执（verifyJvm + lintVitalRelease；加 --with-apk 编 arm64-v8a Release 并校验 < 30 MB）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash scripts/verify-delivery.sh --with-apk

# 3. 单独构建 Release APK + lintVitalRelease（本地 keystore.properties 或 CI Secrets 自动 v2+v3 签名）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :app:assembleRelease :app:lintVitalRelease --no-daemon

# 4. 无头模拟器启动（必带 -no-window；或复用 scripts/run-emulator-test.sh）与 4 项性能/功耗验收
"$ANDROID_HOME/emulator/emulator" -avd amplayer_api35 -port 5554 \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-x86_64-release.apk
adb -s emulator-5554 shell am start -W -n com.amplayer.navidrome/.Launcher8ManW2
adb -s emulator-5554 shell "dumpsys gfxinfo com.amplayer.navidrome reset && sleep 3 && dumpsys gfxinfo com.amplayer.navidrome | head -n 30"
adb -s emulator-5554 shell "PID=\$(pidof com.amplayer.navidrome); top -b -n 2 -d 1 -H -p \$PID | head -n 20; dumpsys meminfo com.amplayer.navidrome | head -n 25"
adb -s emulator-5554 shell "dumpsys gfxinfo com.amplayer.navidrome framestats | head -n 40"
adb -s emulator-5554 logcat -d | grep -cE 'FATAL EXCEPTION|Fatal signal|ANR in com\.amplayer\.navidrome|SQLiteConnectionPool'

# 5. 发布与晋升：git push origin main 自动触发 .github/workflows/android-build.yml 发 Test Pre-release
#    （保留最多 1 个置顶 Latest Stable + 1 个最新 Test Pre-release）；仅用户明确要求发正式版时手动晋升：
gh workflow run android-build.yml --ref main -f mode=promote_stable -f promote_tag=v<version> -f release_notes="<更新汇总>"

# 6. 社区插件离线 QuickJS 校验与打包
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg --no-daemon
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip --no-daemon
```
