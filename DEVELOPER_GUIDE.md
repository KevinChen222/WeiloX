# WeiloX — 架构与开发指南

> 面向参与 **WeiloX**（纯本地无损优先 Android 播放器宿主壳与隔离插件生态）的开发者与 AI 代理。
> - **唯一可信源（SSOT）**：版本号见 [app/build.gradle.kts](app/build.gradle.kts)，依赖锁定见 [gradle/libs.versions.toml](gradle/libs.versions.toml)，20 模块边界见 [ModuleBoundaryRules.kt](build-logic/convention/src/main/kotlin/com/amplayer/navidrome/buildlogic/ModuleBoundaryRules.kt)。
> - 若本机存在私有 `DEVELOPER_GUIDE.local.md` 须一并遵守；严禁向 Git 跟踪文件写入本机路径、端口、凭据或私有工作流。

### 按需读取与用途导航

| 任务场景 | 必读专题文档 |
| :--- | :--- |
| 使用 ADB 自动化 / 诊断抓包 / MCP | [ADB_AUTOMATION_GUIDE.md](docs/ADB_AUTOMATION_GUIDE.md) |
| 新增功能同步预留插件接口与适配自动化 | [ADB_AUTOMATION_ADAPTATION.md](docs/ADB_AUTOMATION_ADAPTATION.md) |
| 维护 `:core:automation` 引擎与安全边界 | [ADB_AUTOMATION_ARCHITECTURE.md](docs/ADB_AUTOMATION_ARCHITECTURE.md) |
| 插件入门、63 主钩子、多实例与热重载 | [PLUGIN_DEVELOPMENT_GUIDE.md](docs/PLUGIN_DEVELOPMENT_GUIDE.md) / [EN](docs/PLUGIN_DEVELOPMENT_GUIDE.en.md) · [Schema](docs/plugin-sdk/plugin.manifest.schema.json) |
| 流媒体/DRM/SABR、认证、扩展与排障 | [PLUGIN_DEVELOPMENT_ADVANCED.md](docs/PLUGIN_DEVELOPMENT_ADVANCED.md) / [EN](docs/PLUGIN_DEVELOPMENT_ADVANCED.en.md) |
| 插件离线/真机测试与 65 钩子矩阵 | [PLUGIN_TESTING_GUIDE.md](docs/PLUGIN_TESTING_GUIDE.md) · [Reference](docs/PLUGIN_TESTING_REFERENCE.md) |
| 端到端数据流、120Hz、液态玻璃与转场 | [ARCHITECTURE_INVARIANTS.md](docs/ARCHITECTURE_INVARIANTS.md) |

---

## 1. 工程纪律、两条不可妥协铁律与防幻觉红线

### 1.1 文档保鲜机制
- **按结构变化更新**：增删 Gradle 模块、变更跨模块硬不变量或调整构建/发布链路时同步更新本文档。
- **机械门禁**：本文档 `<= 16 KB`、相对链接、反引号路径/模块真实性与隐私零泄漏由 `DocIntegrityTest`（随 `verifyJvm`）硬校验；各 `docs/*.md` `<= 40 KB`。
- **插件契约强同步**：插件契约、运行时、流/DRM/预热或 UI 变动须同步中英插件指南与 `docs/plugin-sdk`。

### 1.2 第一原则（两条不可妥协铁律）与反屎山根因优先
- **第一原则**：以下两条铁律（Plugin-First、Automation-First）为本仓架构与交付最高准则。
- **最小改动 = 彻底消除根因所需最小范围**：禁以“小 PR / 不顺手重构”为由堆兜底分支或加开关；“不顺手重构”仅禁改无关模块与风格。
- **铁律 1 — 插件优先（Plugin-First Shell）**：
  - WeiloX 是**纯本地无损宿主壳**（0 插件 = 完整本地播放器），远端/自建/在线音源均由插件承载（多实例参考见 `plugins/navidrome/`）。
  - **任何新功能、UI、播放/歌词/推荐/下载或架构更新，必在同次改动内于 `:core:source` 预留插件接口**：`SourceCapabilities`、可选 Facet/钩子、多实例 `serverId`/`scopeKey` 隔离、缺失钩子优雅降级，并同步 6 文件契约 + `docs/plugin-sdk` + 双语指南。**严禁仅硬编码本地或单一音源！**
- **铁律 2 — Automation 综合优先（开发零盲区 + 测试/装插件优先用 Automation）**：
  - **开发零盲区**：任何新增或改动页面、弹层、弹窗、底栏、设置、模式、样式变体或流程，必在同次改动内同步更新 ADB Automation，零不可达/不可操作/不可观测死角：
    - **L1 必选**：规范 `Modifier.automationTarget`、域内 `*Automation.kt`（`TargetCatalogContributor` + `NavigationNodeContributor`）、滚动容器 `RegisterAutomationScrollContainer`（自动渐进扫描，禁硬编码索引）、弹层 `RegisterAutomationOverlay` + `clearAndSetSemantics`、动态项 `/v1/children/<parentId>`、条件 `reachable` 与 `/v1/state`、敏感控件 `protectedFromMutation = true`。
    - **L2 按需**（核心管线或插件契约变动）：`DiagnosticsGate` 门控 `@IntoSet DiagnosticsSource`、`plugin.test.*` 与 6 文件对齐单测。详单见 [ADB_AUTOMATION_ADAPTATION.md](docs/ADB_AUTOMATION_ADAPTATION.md)。
  - **操作优先用 Automation**：在模拟器或授权设备导航、查状态、采诊断或**安装/热更/测试插件**时，有活跃会话即**优先用 `content://com.amplayer.navidrome.debug` 与 `content://com.amplayer.navidrome.plugins`**（直推 `.wlxplugin`），替代手工盲点 UI。
- **跨边界熔断**：若根因修复涉及超授权跨模块契约重构，立即停手并汇报待拍板。
- **机械卫生护栏（`CodeHygieneGuardTest`，随 `verifyJvm`）**：
  - `src/main` 新增 `.kt` `<= 500` 行，新增 `@Composable` 参数 `<= 15`（存量棘轮锁于 `app/src/test/resources/hygiene/`，只降不升）；
  - 禁 `TODO()`/`NotImplementedError` 及 `TODO`/`FIXME`/`HACK`/`WORKAROUND`；死代码 `@Suppress` 只降不升，`compose_stability_config.conf` 类名须存在；
  - 协程/`suspend` 统一用 `:core:common` 的 `runSuspendCatching`，禁裸 `runCatching` 吞 `CancellationException`；
  - 合并前必过 `:app:verifyHygieneBaselineHistory -PbaselineTargetBranch=main`（零抬高）。

### 1.3 注释准入与防幻觉验证
- **注释三选一**：仅允许 1) 上游/外部约束（附 URL/版本）；2) 非显然硬不变量（约束+后果）；3) `:core:source` 与公共 API KDoc。禁阶段编号、计划引用或复述代码。
- **防幻觉纪律**：1) 引类/API/路径/task 前先读声明；2) 末改后实跑验证并附真实输出或 `scripts/verify-delivery.sh` 回执，禁复用旧输出或删弱断言；3) 跨模块/播放/DB/动效或 `/swarm` 须独立核 `git diff` 与命令输出，区分纯 JVM 与仪器化测试；4) UI/动效/帧率/功耗凭实测截帧、`gfxinfo`/`top -H`/`logcat`/`meminfo` 验收。
- **视觉与净室安全**：改 UI/动效优先复用 `third-party/mochi-compose`；全仓净室 Kotlin/Compose（`GPL-3.0-or-later`，FFmpeg `LGPL-2.1-or-later`），零内置第三方音源脚本/域名，禁向 Git 写入凭据或本机路径/端口/私网 IP。

---

## 2. 模块分层与落位速查（20 模块）

> 全部 20 模块的依赖白名单、纯 JVM / 0-Compose / 0-Hilt、唯一 `io.github.kyant0:backdrop` 隔离及零循环由 `verifyModuleBoundaries`（SSOT：[ModuleBoundaryRules.kt](build-logic/convention/src/main/kotlin/com/amplayer/navidrome/buildlogic/ModuleBoundaryRules.kt)）随 `verifyJvm` 硬校验。

| 分层 | 模块 | 职责与新代码落位 | 核心隔离约束 |
| :--- | :--- | :--- | :--- |
| **L0 纯 JVM 底座** | `:core:model`, `:core:source`, `:core:media-container` | 领域模型、音源/插件契约（63 主钩子 + 2 LX、`CatalogSyncFacet`）、容器解析 | **纯 JVM（0 Android/Compose/OkHttp/Room/Media3）**；`:core:model` 登记 `compose_stability_config.conf` |
| **L1 0-Compose 引擎层** | `:core:common`, `:core:automation`, `:core:plugin-runtime`, `:core:network`, `:core:database`, `:core:playback`, `:core:lyrics`, `:core:local-scanner` | 协程/诊断门控、ADB 自动化、`isolatedProcess` QuickJS 沙箱、宿主 HTTP/TOFU/动态白名单/`PerSourceTrafficBudget`/封面缓存/音源存储、Room v18 SSOT/Paging/FTS4、Media3 播放/DSP/离线、歌词 `@IntoSet` 源、本地扫描 | **全部 0 Compose**；`:core:automation` 禁 Room/Media3/OkHttp；`:core:plugin-runtime`/`:core:network` 禁 Room/Media3；按 `serverId` 隔离 |
| **L2 光学与 UI 组件层** | `:core:jelly`, `:core:liquidglass`, `:core:liquidmenu`, `:core:designsystem-am`, `:core:miniplayer`, `:core:contextmenu`, `:core:lyrics-ui` | Layer-0 物理、液态玻璃与模糊池、液态菜单、Mochi iOS 26 主题/底栏/流体/封面、迷你播放器形变、上下文菜单、120Hz 歌词 UI | **仅 `:core:liquidglass` 可依赖 `io.github.kyant0:backdrop`**；除 `:core:designsystem-am` 外全 0 Hilt；全 0 Room/Media3 |
| **L3 应用壳与基准层** | `:app`, `:benchmark` | 本地优先纯壳、导航转场状态机、ViewModel、多实例插件/设置/播放页 UI、Glance、Backup v6、Debug 工具；Macrobenchmark 与 Baseline Profile | `ui/browse`+`ui/plugin`+`ui/server`、`ui/settings`、`ui/player`、`ui/navigation`；`:benchmark` 不入正式 APK |

- **工具链**：统一 **JDK 17**；版本以 [app/build.gradle.kts](app/build.gradle.kts) 为准（`GeneratePluginHostVersionTask` 自动同步宿主版本），依赖以 [gradle/libs.versions.toml](gradle/libs.versions.toml) 为准；受 AGP 8.x + `compileSdk 36` 约束，禁单独升级 `coil3 >= 3.6`、`backdrop >= 2.x`、`lyrics-ui >= 2.x`、`hilt >= 2.59`。

---

## 3. 跨模块硬不变量与扩展检查点

### 3.1 硬不变量
1. **覆盖升级零损**：禁改 `applicationId`（`com.amplayer.navidrome`）、包名、`amplayer.*` 与 Room 库名；Room v18 保留全量 Migration 链（含 `source_migration_ledger`）；生产禁 `fallbackToDestructiveMigration()`（`CodeHygieneGuardTest` 硬锁）。
2. **`:source_sandbox` 隔离**：`isolatedProcess="true"` 下 **`AmPlayerApp.onCreate()` 必先 `if (Process.isIsolated()) return` 且禁字段 `@Inject`**（`CodeHygieneGuardTest` 硬锁）。
3. **并发、隐私与跨源隔离**：
   - `:core:network` 的 `PerSourceTrafficBudget` 按 `serverId` 限流（`PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND`，默认 4 并发并预留播放槽）；
   - **Room 镜像红线**：默认在线插件（`supportsFullCatalogSync == false`）**0 Room 写入**；仅导出 `syncCatalogPage` 的插件经 `CatalogSyncFacet` 按 `serverId`（`plugin:<pkg>@<inst>`）镜像入库；Cookie/`userVariables`/`env.storage`/SABR 禁入 Backup v6 或明文日志；
   - 异步拉取/分页/SWR 须校验 `(epoch, serverId, requestToken, authRevision, isLoggedIn)` 并用 `finally`+`invokeOnCompletion` 清 loading；`episodeResumeMap` 按 `episode.serverId` 隔离；
   - 歌词分享退出同步屏蔽指针/无障碍，导出封面验 `<serverId>:<coverArtId>` 后冻结；转场状态机与 `StorageManagementCoordinator` 保持纯函数可测。
4. **体积与双语**：Release `arm64-v8a` `< 30 MB`；`BilingualLocalizationPurityTest` 校验 `strings*.xml` 对齐、英文零 CJK、源码零硬编码中文。
5. **120Hz 与低发热**（见 [ARCHITECTURE_INVARIANTS.md](docs/ARCHITECTURE_INVARIANTS.md)）：进度/弹簧/亮度/IME 经稳定 lambda 延至绘制层、锚点用零 `composed` `Modifier.Node`；Backdrop 单 Pass + 顶栏限高，全屏/弹窗停录底层；底栏跨 IME 仅位移、转场停亮度采样；模糊池复用、遮挡/后台/暂停停动画、`:source_sandbox` 空闲归 0 MB；形变转场不白闪。
6. **R8 Full Mode 协程与冷启动安全**：禁在单 `suspend fun` 的 `try/finally` 内叠加多循环/多路 early `return`/大量跨挂起局部变量（防 ART `VerifyError`），抽状态对象 + 单挂起点 `try/finally`；非首屏自动化执行器优先 `dagger.Lazy<T>` 隔离 `AmPlayerApp.onCreate()` 急加载（见 [ADB_AUTOMATION_ADAPTATION.md](docs/ADB_AUTOMATION_ADAPTATION.md)）。

### 3.2 高频扩展检查点（落实两条铁律）
- **铁律 1 · 插件接口与 6 文件同步**：先在 `:core:source` 补 `SourceCapabilities`/Facet/钩子与多实例/降级 → 按 [PLUGIN_TESTING_REFERENCE.md](docs/PLUGIN_TESTING_REFERENCE.md) 同步 6 处契约（`docs/plugin-sdk/weilox-plugin.d.ts`、`PluginHookRegistry.kt`、`PluginTestHookCatalog.kt`、宿主 SPI、`demo-plugin-pkg`、双语指南）→ 跑 `PluginTestingFrameworkCoverageGuardTest`、`verifyPluginScript`、`testPluginContract`、`packPluginZip`（参考 `plugins/navidrome/`）。
- **铁律 2 · Automation 零死角**：同 PR 完成 **L1**（`Modifier.automationTarget` + `*Automation.kt` 含 `ServersAndOnboardingAutomation.kt` + 滚动容器 + `RegisterAutomationOverlay`/`clearAndSetSemantics` + `/v1/children` + 条件 `reachable`/`/v1/state` + `protectedFromMutation`）与 **L2**（`DiagnosticsSource` / `plugin.test.*`），见 [ADB_AUTOMATION_ADAPTATION.md](docs/ADB_AUTOMATION_ADAPTATION.md)。
- **Room 升级**：按 `serverId` 隔离 → 升版本 → `core/database/src/main/kotlin/com/amplayer/navidrome/core/database/migration/DatabaseMigrations.kt` 写显式 SQL → 同步 `clearServerData()` → 验 `core/database/schemas` 与迁移单测。
- **歌词源 / 状态栏 Sink**：`@IntoSet` 歌词源注册于 `core/lyrics/src/main/kotlin/com/amplayer/navidrome/core/lyrics/provider`（外部源加开关）；状态栏 Sink 注册于 `core/playback/src/main/kotlin/com/amplayer/navidrome/core/playback/lyrics/StatusBarLyricsSinks.kt`（IPC 容错且默认关）。

### 3.3 高风险改动与实机验收
高风险：**插件认证/多实例/并发分页、跨音源与播客断点、播放/Media3/DSP/Direct Bypass、歌词时钟与分享手势、容器转场/预测性返回、液态玻璃/120Hz、缓存与下载保护、Room v18/Backup v6、复杂 `suspend` 协程/启动 DI 链、跨模块公开 API 与 Gradle 依赖**。
闭环：**可撤销基准 → 最小改 → 定向单测 → 核 `git diff` → Release R8 字节码/冷启动冒烟（`0 VerifyError` + `/v1/capabilities` 可达）→ 同签名真机实测（截帧/`gfxinfo`/`logcat`）→ 无回归再推进**，禁以 `git reset --hard`/卸载/清库掩盖回归。

---

## 4. 标准构建、校验、验收与发布命令

> 统一 **JDK 17**（Linux：`JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64`）；多设备**禁裸 `adb`**，一律显式 `-s <serial>`。

```bash
# 1. 模块边界 + 卫生护栏 + 基线防抬高 + 文档完整性 + JVM 单测 + androidTest 编译
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyModuleBoundaries verifyJvm :app:verifyHygieneBaselineHistory -PbaselineTargetBranch=main :app:assembleDebugAndroidTest --no-daemon

# 2. 交付一键校验（verifyJvm + lintVitalRelease；--with-apk 校验 arm64-v8a < 30 MB）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash scripts/verify-delivery.sh --with-apk

# 3. 无头模拟器（必带 -no-window；或 scripts/run-emulator-test.sh）与性能/功耗验收
"$ANDROID_HOME/emulator/emulator" -avd amplayer_api35 -port 5554 \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-x86_64-release.apk
adb -s emulator-5554 shell am start -W -n com.amplayer.navidrome/.Launcher8ManW2
adb -s emulator-5554 shell "dumpsys gfxinfo com.amplayer.navidrome reset && sleep 3 && dumpsys gfxinfo com.amplayer.navidrome | head -n 30"
adb -s emulator-5554 shell "PID=\$(pidof com.amplayer.navidrome); top -b -n 2 -d 1 -H -p \$PID | head -n 20; dumpsys meminfo com.amplayer.navidrome | head -n 25"
adb -s emulator-5554 logcat -d | grep -cE 'FATAL EXCEPTION|Fatal signal|ANR in com\.amplayer\.navidrome|SQLiteConnectionPool|VerifyError'

# 4. GitHub Actions 构建与发布（默认不本地编 APK：修复完推非 main 分支由 branch-qa-apk.yml 产同签名 QA APK 且不改版本号，构建后将下载链接与 ADB Automation 真机测试计划写入 qa_test_plan_<sha>.md 自动投放至系统下载目录；验收后再合 main 改版本号由 android-build.yml 发 test release；3 槽位：stable/plugin-navidrome/test）
gh run download <run-id> -n weilox-qa-<sha>-arm64-v8a-signed -D .\qa-apk
gh workflow run android-build.yml --ref main -f mode=promote_stable -f promote_tag=v<version> -f release_notes="<更新>"
gh workflow run android-build.yml --ref main -f mode=publish_plugin

# 5. 插件离线 QuickJS 校验、契约测试与版本化打包（demo-plugin-pkg 与参考插件 plugins/navidrome）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:plugin-runtime:verifyPluginScript :core:plugin-runtime:testPluginContract -PpluginFile=plugins/navidrome --no-daemon
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=plugins/navidrome -PoutputZip=/tmp/weilox-navidrome-v1.0.0.wlxplugin --no-daemon
```
