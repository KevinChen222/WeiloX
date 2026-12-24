# WeiloX 新功能自动化与插件协同适配指南

> **ADB 自动化文档套件（按用途查阅）**
> - **新增功能时（本文）**：宿主壳优先“一次配好”协同适配规范与 L1/L2 分层自动化清单，确保常规功能开发保持轻量，同时彻底消除自动化排查盲区。
> - **日常使用与命令速查**：[ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md)
> - **引擎维护与安全模型**：[ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md)
> - **插件测试（`plugin.*` 工具与离线 CLI）**：[PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · **仓库开发规范**：[DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md)。

---

## 1. 宿主壳优先原则（“一次配好”）

WeiloX 本质上是一个**音源与插件宿主壳**。每一个新增功能、页面或 UI 控件，都必须在**同一次改动**中优先前置完成**插件适配**与 **ADB 自动化适配**，而不能事后再打补丁：

1. **插件适配优先**：围绕 `:core:source` 契约、能力门控、可选钩子、`serverId` 隔离以及插件未实现某项能力时的显式优雅降级进行设计。
2. **ADB 自动化分层适配（减负落地）**：在每个新页面/控件上接入轻量的 **L1 必选注册点**，使自动化能够确定性地到达、滚动定位、操作并断言状态；仅在新增或修改核心渲染/动效/播放管线或插件契约时，再按需补充 **L2 按需扩展**。

---

## 2. 五大可插拔 `@IntoSet` 注册表

`:core:automation` 暴露五个可通过 Hilt `@IntoSet` 扩展的注册表，使新功能只需在所属业务域内完成接入，无需修改中央核心路由器：

1. **`TargetRegistry`**（`TargetCatalogContributor`）：合并内置目标目录与各业务域贡献者（`ui/settings/SettingsAutomation.kt`、`ui/player/PlayerAutomation.kt`、`ui/library/LibraryAutomation.kt`、`ui/plugin/PluginAutomation.kt`）。
2. **`ActionRegistry`**（`AutomationActionAdapter`）：组合 `AutomationTargetType` 默认动作集（`button`、`switch`、`slider`、`list`、`text_field`、`album_card`、`dialog`、`section`、`page`、`menu_item`、`custom`）与自定义动作适配器。
3. **`NavigationRegistry`**（`NavigationNodeContributor`）：在 `UiNavigationPlanner` 中动态解析声明的 `(nodeId -> parentId, entryAction)` 导航边。
4. **`ToolRegistry`**（`AutomationToolContributor` + 宿主审计的插件工具）：通过 `/v1/tools` 暴露带 `requiredScopes` 与 `ToolSideEffectLevel`（`read_only`、`local_state`、`remote_write`、`destructive`）的自描述业务工具。
5. **`DiagnosticRegistry`**（`DiagnosticsSource`）：通过 `/v1/diagnostics/sources` 与诊断 ZIP 归档包暴露受 `DiagnosticsGate` 门控的诊断数据源。

---

## 3. 第一层（L1）必选注册 — 轻量、所有功能必做

交付任何新页面、控件、列表项或局部弹层时，一次性完成以下四项轻量步骤：

### 3.1 规范目标与路由（`Modifier.automationTarget`）
- 分配与语言和主题无关的规范 `targetId`，并挂载 `Modifier.automationTarget(id, type)`（或在 `SettingsToggleRow` 等可复用基础组件上传递 `automationTargetId`）。
- 在所属业务域的 `*Automation.kt` 贡献者中声明 `UiTargetCatalogSpec` 与 `NavigationNodeEdge`，使 `/v1/targets`、`plan` 与 `goto` 能够自动发现该功能。
- 对于需要由自动化枚举的动态重复项或服务端数据项，在 `AppUiAutomationChildrenProvider` 中接入 `/v1/children/<parentId>`，并提供稳定的 `entryId` 与 `occurrence` 序号。

### 3.2 滚动容器注册（`RegisterAutomationScrollContainer`）
- 所有承载自动化目标的可滚动页面、抽屉或弹层（`LazyColumn`、`LazyGrid` 或 `ScrollState`）**必须**调用 `RegisterAutomationScrollContainer("<containerTargetId>", ...)`。
- **零硬编码滚动索引**：`AppUiAutomationScrollExecutor` 会自动发现已注册的 `LazyListState` 容器，并执行通用的渐进式滚动扫描，将屏外目标滚入可视区域。常规新增列表项只需在已注册容器内挂载 `.automationTarget(...)`——**严禁**在 `AppUiAutomationScrollExecutor` 中硬编码列表项索引。

### 3.3 局部弹层：语义屏蔽与返回关闭注册
- **屏蔽底层内容**：每当局部状态弹层、完整列表抽屉或模态框打开时，必须对底层内容屏蔽无障碍语义与自动化命中测试（`clearAndSetSemantics {}` / 指针拦截），避免底层控件在 `/v1/visible` 中以 `occluded = false` 泄漏。
- **注册弹层并拦截返回**：调用 `RegisterAutomationOverlay(overlayId, occludedTargetPrefix, onBack)`，使 `occludedTargetPrefix` 下的底层目标自动上报 `occluded = true` / `interactive = false`，并让 `act navigation.back` 调用 `onBack` 干净关闭弹层，而非误弹出父路由。同时为弹层自身的交互控件（含返回/关闭按钮）挂载 `Modifier.automationTarget(...)`。

### 3.4 准确的条件 `reachable` 与实时状态暴露
- 将实时的 `enabled`、`checked`、`selected`、`entryId` 与 `occurrence` 传入 `automationTarget`，并在 `/v1/state` 与 `assert` 中暴露关键模式/加载中/空态/错误/降级状态，使自动化能明确区分加载中、空数据、能力不支持与真实故障。
- **视觉样式与布局变体一致**：当页面支持多种视觉样式或布局（例如 iOS 26 与 iOS 27）时，要么在所有变体上绑定相同的规范 `targetId`，要么在 `/v1/targets` 中准确上报条件 `reachable` 并在 `/v1/state` 中暴露当前激活样式。
- **安全边界**：所有仅限人工操作的安全/认证/预授权控件必须标记 `protectedFromMutation = true`（`SelfElevationGuard`）。

---

## 4. 第二层（L2）按需扩展 — 仅限核心管线与插件契约变动

仅当改动引入或修改了核心渲染、动效、播放、异步 I/O 管线或插件契约时，才需要实现 L2 扩展：

1. **诊断数据源与脱敏遥测**：接入受 `DiagnosticsGate` 门控的 `@IntoSet DiagnosticsSource`（当 `activeGateMask == 0` 时保持零开销），并将结构化、脱敏后的失败原因与 `requestId` 关联 ID 输出到 `logs.jsonl` / `plugin.logs` / 工具响应中。严禁泄漏 Cookie、Token、`userVariables` 或 `sourcePayloadJson`。
2. **插件契约与测试钩子**：新增或修改 `:core:source` 插件钩子或能力时，必须遵循 [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md) 中的 6 文件强制同步清单（同步更新 `docs/plugin-sdk/weilox-plugin.d.ts`、`PluginHookRegistry.kt`、`PluginTestHookCatalog.kt`、运行时 SPI 分发器、`demo-plugin-pkg` 及中英双语插件指南），并通过 `:core:plugin-runtime:testPluginContract` 与 `plugin.*` 工具完成验证（详见 [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md)）。
3. **业务工具**：若通过 `@IntoSet AutomationToolContributor` 暴露新的宿主审计工具，必须声明精确的 `requiredScopes` 与 `ToolSideEffectLevel`。

---

## 5. 插件源与 Subsonic / 本地源体验对齐

针对每一项浏览、详情、播放、歌词或资料库功能：

- **能力门控与优雅降级**：当 `plugin:*` 音源未实现某项可选钩子或能力时，应渲染确定性的降级状态（并在自动化状态中如实体现），而非一直卡在加载态、崩溃或展示误导性报错。
- **跨源隔离**：严格遵守 `serverId` 隔离边界，严禁将 `plugin:*` 数据写入 Room 曲库表，并使用 `(epoch, serverId, requestToken, authRevision, isLoggedIn)` 守卫所有异步拉取任务。

---

## 6. 合并前协同适配自检清单

**L1 必选（每个新页面 / 控件 / 弹层）**：
- [ ] 所有新增控件、局部弹层与当前生效的样式变体均已绑定规范 `targetId` 与 `Modifier.automationTarget`。
- [ ] 已在所属业务域的 `*Automation.kt` 中声明 `UiTargetCatalogSpec` 与 `NavigationNodeEdge`。
- [ ] 每个承载目标的可滚动容器均已调用 `RegisterAutomationScrollContainer(...)`（未在 `AppUiAutomationScrollExecutor` 中硬编码索引）。
- [ ] 局部弹层已屏蔽底层语义（`clearAndSetSemantics`）、接入返回关闭（使 `act navigation.back` 关闭弹层），并为自身控件挂载 `automationTarget`。
- [ ] 条件 `reachable`、实时 `enabled`/`checked`/`selected` 以及关键模式/加载/错误状态均已准确暴露至 `/v1/targets`、`/v1/state`、`/v1/visible` 与 `assert`。
- [ ] 已与 Subsonic / 本地源同步处理好插件源的能力门控、优雅降级与 `serverId` 隔离。

**L2 按需（核心渲染/动效/播放管线或插件契约变动）**：
- [ ] 已接入受 `DiagnosticsGate` 门控的 `@IntoSet DiagnosticsSource` / 脱敏故障日志，确保零敏感信息泄漏。
- [ ] 插件契约钩子已在 `docs/plugin-sdk`、双语指南与 `plugin.test.*` 一致性校验中同步对齐。
