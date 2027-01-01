# WeiloX Agent Instructions

> 公共架构与协作入口（完整红线/卫生护栏/发布流见 [DEVELOPER_GUIDE.md](DEVELOPER_GUIDE.md)）。
> SSOT：版本 [app/build.gradle.kts](app/build.gradle.kts) · 依赖 [gradle/libs.versions.toml](gradle/libs.versions.toml) · 20 模块边界 [ModuleBoundaryRules.kt](build-logic/convention/src/main/kotlin/com/amplayer/navidrome/buildlogic/ModuleBoundaryRules.kt)。

## 不可妥协铁律

1. **Plugin-First（插件优先）**：WeiloX 是纯本地无损宿主壳（0 插件即完整本地播放器）。任何新功能、UI、播放/歌词/下载/推荐或架构改动，必在同次改动内于 `:core:source` 预留插件接口（`SourceCapabilities`、可选 Facet/钩子、多实例 `serverId`/`scopeKey` 隔离、缺失钩子优雅降级；默认在线插件 0 Room 写入），涉契约变更须同步 6 文件与双语指南。
2. **Automation-First（自动化优先）**：任何 UI、弹层、底栏、设置或流程改动，必在同次改动内补齐 ADB Automation L1/L2 适配（零不可达/不可观测死角）；在模拟器或授权设备上导航、查状态、采诊断或安装/热更 `.wlxplugin` 时，优先使用 `content://com.amplayer.navidrome.debug` 与 `content://com.amplayer.navidrome.plugins`。
3. **严禁裸 `adb`**：所有 `adb` 命令一律显式带 `-s <serial>`，先确认目标序列号，未授权设备严禁操作。
4. **隐私与净室边界**：Git 跟踪文件严禁出现本机路径、用户名、端口、回环/私网 IP、真机序列号、密钥凭据、私有工作流或内置第三方音源脚本；全仓净室 Kotlin/Compose，引用 API/路径先读声明，交付以末改后实跑验证为准。
5. **文档与定制保鲜**：仅当增删 Gradle 模块、变更核心校验命令/铁律或增改 `.agents/skills/` 时，在同次改动内同步更新本文件（保持 ≤60 行）与对应 `SKILL.md`；日常普通需求禁向本文件堆砌细节。

## 模块地图（20 模块）

| 分层 | 模块 | 硬隔离约束 |
| :--- | :--- | :--- |
| **L0 纯 JVM** | `:core:model`, `:core:source`, `:core:media-container` | 0 Android/Compose/OkHttp/Room/Media3 |
| **L1 0-Compose 引擎** | `:core:common`, `:core:automation`, `:core:plugin-runtime`, `:core:network`, `:core:database`, `:core:playback`, `:core:lyrics`, `:core:local-scanner` | 全部 0 Compose；`:core:automation` 禁 Room/Media3/OkHttp；`:core:plugin-runtime`/`:core:network` 禁 Room/Media3 |
| **L2 光学与 UI** | `:core:jelly`, `:core:liquidglass`, `:core:liquidmenu`, `:core:designsystem-am`, `:core:miniplayer`, `:core:contextmenu`, `:core:lyrics-ui` | 仅 `:core:liquidglass` 可依 `backdrop`；除 `:core:designsystem-am` 外全 0 Hilt；0 Room/Media3 |
| **L3 应用壳与基准** | `:app`, `:benchmark` | 本地优先宿主壳；`:source_sandbox` 隔离入口禁提前初始化 DI；`:benchmark` 不入正式包 |

## 文档与按需 Skill 路由

| 场景 | 文档入口 | 轻量入口 Skill |
| :--- | :--- | :--- |
| 完整工程红线、卫生护栏、Room/歌词扩展与发布 | [DEVELOPER_GUIDE.md](DEVELOPER_GUIDE.md) | — |
| 端到端数据流、120Hz、液态玻璃、动效与 UI 审美 | [ARCHITECTURE_INVARIANTS.md](docs/ARCHITECTURE_INVARIANTS.md) | `weilox-motion-taste` |
| 新功能 Automation 适配、调试命令与引擎安全 | [ADAPTATION](docs/ADB_AUTOMATION_ADAPTATION.md) · [GUIDE](docs/ADB_AUTOMATION_GUIDE.md) · [ARCH](docs/ADB_AUTOMATION_ARCHITECTURE.md) | `weilox-automation` |
| 插件接口预留、63+2 契约、流/DRM 与测试 | [GUIDE](docs/PLUGIN_DEVELOPMENT_GUIDE.md) · [ADVANCED](docs/PLUGIN_DEVELOPMENT_ADVANCED.md) · [TEST](docs/PLUGIN_TESTING_GUIDE.md) · [REF](docs/PLUGIN_TESTING_REFERENCE.md) | `weilox-plugin-contract` |
| 模拟器/真机闭环 QA、帧率功耗与交付验收 | [run-emulator-test.sh](scripts/run-emulator-test.sh) · [ADB_AUTOMATION_GUIDE.md](docs/ADB_AUTOMATION_GUIDE.md) | `weilox-device-qa` |

## 核心校验命令（JDK 17）

> **默认交付流（GitHub Actions QA APK + Automation 真机测试计划，本机不编 APK）**：
> 1. 修复完成并通过本地 JVM/门禁校验后，提交并推送至当前非 `main` 分支（如 `fix/**`/`feat/**`），自动触发 [branch-qa-apk.yml](.github/workflows/branch-qa-apk.yml) 构建同正式签名的草稿 QA APK Artifact（不编 Debug、**不改版本号**、不建 Release/Tag；Release 已内置完整 ADB Automation）。
> 2. 等待 Actions 构建完成并核实产出后，将含 QA APK 下载链接（Run/Artifact 链接）、`gh run download`、`adb -s <SERIAL> install -r` 与**充分利用 ADB Automation**（`content://com.amplayer.navidrome.debug`）命令的真机测试计划写入 `qa_test_plan_<short_sha>.md` 并自动投放至本机下载目录（路径见本地指南）。
> 3. 仅在用户真机验收通过并确认后，合入 `main` 递增版本号并推送，触发 [android-build.yml](.github/workflows/android-build.yml) 发布 test release。

```bash
# 模块边界 + 卫生护栏 + 基线防抬高 + 文档完整性 + JVM 单测 + androidTest 编译
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyModuleBoundaries verifyJvm :app:verifyHygieneBaselineHistory -PbaselineTargetBranch=main :app:assembleDebugAndroidTest --no-daemon

# 交付一键校验（verifyJvm + lintVitalRelease；--with-apk 校验 arm64-v8a < 30 MB）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash scripts/verify-delivery.sh --with-apk

# 插件离线校验、契约测试与打包（参考插件 plugins/navidrome 或 demo-plugin-pkg）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:plugin-runtime:verifyPluginScript :core:plugin-runtime:testPluginContract -PpluginFile=plugins/navidrome --no-daemon
```

## 思考度路由规则（用户永久授权：`/swarm` 自动按难度分级）

> 开启 `/swarm` 时，**保持与主代理相同的模型系列**（严禁跨系列换模型），并**显式按任务难度为每个 worker 传对应思考度 `model`**（先查同系列可用档位再派发，覆写默认继承主模型规则，无需二次确认）。
> **防卡死巡检**：每次 `/swarm` 额外保留 1 个同系列 **Low** 思考度子代理（如 `watchdog`）负责巡检停滞（检测全员静默/后台构建状态并仅在卡死时唤醒 `@coordinator` 或对应 worker，正常推进时不刷屏）。

- **Low**：只读检索、简单文档/日志核对、按既定脚本跑模拟器/真机 QA 或巡检监控。
- **Medium**：单模块常规改动、双语文案同步、按清单补齐 Automation 目标或常规单测。
- **High**：跨模块功能实现、插件契约 6 文件同步、Room 迁移与一般缺陷根因修复。
- **XHigh**：高风险架构与并发设计（播放/Media3/DSP、`:source_sandbox`、120Hz/液态玻璃/转场、多实例认证/迁移、疑难排障）。
