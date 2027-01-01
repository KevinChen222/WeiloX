---
name: weilox-automation
description: >-
  Use when adding or modifying WeiloX UI screens, overlays, settings, navigation,
  or core pipelines that require ADB Automation L1/L2 adaptation, or when using
  `content://com.amplayer.navidrome.debug` / `content://com.amplayer.navidrome.plugins`
  for UI navigation, state assertions, diagnostics capture (`trace`/`shots`/`video`),
  plugin hot-reload, or loopback MCP.
---

# WeiloX Automation Entrypoint

> 按需读取专题文档，不依赖记忆复述命令或协议细节。

## 文档路由（按任务按需读取）

| 场景 | 文档 |
| :--- | :--- |
| 新增/修改 UI、弹层、设置、流程或管线的 L1/L2 必选适配与自检清单 | [ADB_AUTOMATION_ADAPTATION.md](../../../docs/ADB_AUTOMATION_ADAPTATION.md) |
| 端点速查、USB/无线 `adb` 命令、`trace`/`shots`/`video` 采集与 MCP | [ADB_AUTOMATION_GUIDE.md](../../../docs/ADB_AUTOMATION_GUIDE.md) |
| 维护 `:core:automation` 引擎、12 项 Scope、防自提权与诊断源架构 | [ADB_AUTOMATION_ARCHITECTURE.md](../../../docs/ADB_AUTOMATION_ARCHITECTURE.md) |
| 使用 `plugin.*` 自动化工具执行插件端到端测试 | [PLUGIN_TESTING_GUIDE.md](../../../docs/PLUGIN_TESTING_GUIDE.md) |

## 开发适配最小流程（零盲区铁律）

1. **L1 必选（每次 UI / 流程改动零例外）**：
   - 挂载语言/主题无关的 `Modifier.automationTarget(id, type)`，并在所属域 `*Automation.kt`（`ui/server/ServersAndOnboardingAutomation.kt`、`ui/settings/SettingsAutomation.kt`、`ui/player/PlayerAutomation.kt`、`ui/library/LibraryAutomation.kt`、`ui/plugin/PluginAutomation.kt`）同步注册 `TargetCatalogContributor` 与 `NavigationNodeContributor`。
   - 动态列表接入 `/v1/children/<parentId>`；可滚动容器调用 `RegisterAutomationScrollContainer`（禁在 `AppUiAutomationScrollExecutor` 硬编码索引）。
   - 局部弹层/对话框屏蔽底层语义（`clearAndSetSemantics`）并调用 `RegisterAutomationOverlay` 接入返回关闭。
   - 准确上报条件 `reachable` 与实时 `/v1/state`；鉴权、凭据、导入确认与破坏性控件标记 `protectedFromMutation = true`。
2. **L2 按需（核心管线或插件契约变动）**：
   - 接入受 `DiagnosticsGate` 门控的 `@IntoSet DiagnosticsSource`（零开销空闲门控、脱敏日志）；新增业务工具须声明 `requiredScopes` 与 `ToolSideEffectLevel`。
   - 详见 [ADB_AUTOMATION_ADAPTATION.md](../../../docs/ADB_AUTOMATION_ADAPTATION.md) 第 3–4 节。

## 操作与调试入口（Automation 优先）

1. **禁裸 `adb`**：先 `adb devices -l` 确认目标，全程显式 `adb -s <SERIAL>`。
2. **会话与探测**：调用 `content://com.amplayer.navidrome.debug` 的 `session_status` / `start_session`、`/v1/capabilities`、`/v1/state`、`/v1/targets`、`/v1/visible`。
3. **导航、交互与采集**：优先使用 `plan` / `goto` / `act` / `wait` / `assert` / `invoke` 与 `prepare` + `start`（`trace`/`shots`/`video`）；流式热装 `.wlxplugin` 走 `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>`。
4. **Shell 转义避坑**：含 `&` 的 URI 须双层引用（`"'content://...?a=1&b=2'"`）；含冒号的 JSON 参数优先用 `argsJsonB64` 或转义 `\:` 后远端单引号包裹。完整命令见 [ADB_AUTOMATION_GUIDE.md](../../../docs/ADB_AUTOMATION_GUIDE.md)。
5. **录屏 `video` 时间轴避坑**：解析或读取 `video` 采集产出的 `screen.mp4` 前，必须确认录制任务已完全落盘，并**以 `video-index.jsonl` 中的 `summary.durationMs` 与步骤级 `frameRange.startPtsMs` / `endPtsMs` 作为视频内时间轴**（严格保证 `0 <= StartTime < durationMs` 且 `EndTime <= durationMs`，预留 `100–200ms` 余量）。**严禁**将 `steps.jsonl` 的会话相对时间戳 `tStartMs` / `tEndMs`（含 `prepare -> start` 间隙，常见 `2500–3800ms`，而 `screen.mp4` 总时长常仅 `1.5–2.5s`）直接传入抽帧或媒体读取工具（防越界触发 `HTTP 400 INVALID_MEDIA / 2011`）；总时长 `< 5s` 的短视频优先从 `0ms` 开始读取。

## 交付前校验

- 逐项核对 [ADB_AUTOMATION_ADAPTATION.md](../../../docs/ADB_AUTOMATION_ADAPTATION.md) 第 6 节双铁律清单。
- 运行 `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew verifyModuleBoundaries verifyJvm --no-daemon`，并在模拟器或授权设备上通过 Automation 跑通受影响流程闭环。
