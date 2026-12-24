# WeiloX New-Feature Automation & Plugin Co-Adaptation Guide

> **ADB Automation Doc Suite (Read by Purpose)**
> - **Adding a new feature (this file)**: host-shell-first "configure once" (`一次配好`) co-adaptation rule and tiered L1/L2 automation checklist so routine feature work stays lightweight while eliminating automation blind spots.
> - **Daily usage & commands**: [ADB_AUTOMATION_GUIDE.md](./ADB_AUTOMATION_GUIDE.md)
> - **Engine maintenance & security model**: [ADB_AUTOMATION_ARCHITECTURE.md](./ADB_AUTOMATION_ARCHITECTURE.md)
> - **Plugin testing (`plugin.*` tools & offline CLI)**: [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · **Repository rules**: [DEVELOPER_GUIDE.md](../DEVELOPER_GUIDE.md).

---

## 1. Host-Shell-First Principle ("一次配好")

WeiloX is fundamentally a **music-source and plugin host shell**. Every new feature, page, or UI control must prioritize **Plugin adaptation** and **ADB Automation adaptation** upfront in the **same change** rather than bolting them on afterward:

1. **Plugin adaptation first**: design around `:core:source` contracts, capability gates, optional hooks, `serverId` isolation, and explicit graceful degradation when a plugin does not implement a capability.
2. **Tiered ADB Automation adaptation (burden-reduced)**: wire lightweight **L1 mandatory registration points** on every new page/control so automation can deterministically reach, scroll to, operate, and assert state; add **L2 on-demand extensions** only when introducing or modifying core rendering/motion/playback pipelines or plugin contracts.

---

## 2. Five Pluggable `@IntoSet` Registries

`:core:automation` exposes five Hilt `@IntoSet`-extensible registries so new features integrate inside their owning domain without editing central core routers:

1. **`TargetRegistry`** (`TargetCatalogContributor`): merges built-in catalog targets with domain contributors (`ui/settings/SettingsAutomation.kt`, `ui/player/PlayerAutomation.kt`, `ui/library/LibraryAutomation.kt`, `ui/plugin/PluginAutomation.kt`).
2. **`ActionRegistry`** (`AutomationActionAdapter`): combines `AutomationTargetType` defaults (`button`, `switch`, `slider`, `list`, `text_field`, `album_card`, `dialog`, `section`, `page`, `menu_item`, `custom`) with custom action adapters.
3. **`NavigationRegistry`** (`NavigationNodeContributor`): resolves declared `(nodeId -> parentId, entryAction)` edges dynamically inside `UiNavigationPlanner`.
4. **`ToolRegistry`** (`AutomationToolContributor` + host-audited plugin tools): exposes self-describing business tools with `requiredScopes` and `ToolSideEffectLevel` (`read_only`, `local_state`, `remote_write`, `destructive`) over `/v1/tools`.
5. **`DiagnosticRegistry`** (`DiagnosticsSource`): exposes `DiagnosticsGate`-gated diagnostic sources over `/v1/diagnostics/sources` and diagnostics ZIP bundles.

---

## 3. Tier 1 (L1) Mandatory Registration — Lightweight, Always Required

Complete these four lightweight steps once when shipping any new page, control, list item, or local overlay:

### 3.1 Canonical Target & Route (`Modifier.automationTarget`)
- Assign a canonical, language- and theme-independent `targetId` and attach `Modifier.automationTarget(id, type)` (or `automationTargetId` on reusable primitives such as `SettingsToggleRow`).
- Declare `UiTargetCatalogSpec` and `NavigationNodeEdge` in the owning domain's `*Automation.kt` contributor so `/v1/targets`, `plan`, and `goto` discover the feature automatically.
- For dynamic repeating/server-backed items that automation needs to enumerate, wire `/v1/children/<parentId>` in `AppUiAutomationChildrenProvider` with stable `entryId`s and `occurrence` indices.

### 3.2 Scroll Container Registration (`RegisterAutomationScrollContainer`)
- Every scrollable screen, sheet, or overlay (`LazyColumn`, `LazyGrid`, or `ScrollState`) hosting automation targets **must** call `RegisterAutomationScrollContainer("<containerTargetId>", ...)`.
- **Zero hardcoded scroll indices**: `AppUiAutomationScrollExecutor` automatically discovers registered `LazyListState` containers and performs generic progressive scroll-scanning to bring off-screen targets into view. Routine new list items only need `.automationTarget(...)` inside a registered container—do **not** hardcode item indices in `AppUiAutomationScrollExecutor`.

### 3.3 Local Overlays: Semantics Blocking & Back-Dismiss Registration
- **Block underlying content**: whenever a local-state overlay, full-list sheet, or modal is open, suppress underlying content from accessibility and automation hit-testing (`clearAndSetSemantics {}` / pointer blocking) so background controls do not leak as `occluded = false` in `/v1/visible`.
- **Register overlay & intercept back**: call `RegisterAutomationOverlay(overlayId, occludedTargetPrefix, onBack)` so underlying targets under `occludedTargetPrefix` automatically report `occluded = true` / `interactive = false` and `act navigation.back` invokes `onBack` to close the overlay cleanly instead of popping the parent route. Also attach `Modifier.automationTarget(...)` to the overlay's own interactive controls (including its back/close button).

### 3.4 Accurate Conditional `reachable` & Live State Exposure
- Pass live `enabled`, `checked`, `selected`, `entryId`, and `occurrence` to `automationTarget`, and expose key mode/loading/empty/error/degraded states in `/v1/state` and `assert` so automation can distinguish in-flight loading, empty data, unsupported capabilities, and real failures.
- **Style & layout variant parity**: when a screen supports multiple visual styles or layouts (e.g., iOS 26 vs. iOS 27), either bind the same canonical `targetId`s across all variants or report conditional `reachable` accurately in `/v1/targets` and expose the active style in `/v1/state`.
- **Security bounds**: mark human-only security/auth/pre-auth controls `protectedFromMutation = true` (`SelfElevationGuard`).

---

## 4. Tier 2 (L2) On-Demand Extensions — Core Pipelines & Plugin Contracts Only

Only implement L2 extensions when your change introduces or modifies core rendering, motion, playback, async I/O pipelines, or plugin contracts:

1. **Diagnostics & redacted telemetry**: wire a `DiagnosticsGate`-gated `@IntoSet DiagnosticsSource` (zero overhead when `activeGateMask == 0`) and emit structured, redacted failure reasons and `requestId` correlation IDs into `logs.jsonl` / `plugin.logs` / tool responses. Never leak cookies, tokens, `userVariables`, or `sourcePayloadJson`.
2. **Plugin contract & test hooks**: when adding or changing a `:core:source` plugin hook or capability, follow the mandatory 6-file parity checklist in [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md) (update `docs/plugin-sdk/weilox-plugin.d.ts`, `PluginHookRegistry.kt`, `PluginTestHookCatalog.kt`, runtime SPI dispatchers, `demo-plugin-pkg`, and bilingual plugin guides) and verify with `:core:plugin-runtime:testPluginContract` and `plugin.*` tools ([PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md)).
3. **Business tools**: if exposing a new host-audited tool via `@IntoSet AutomationToolContributor`, declare exact `requiredScopes` and `ToolSideEffectLevel`.

---

## 5. Plugin-Source & Subsonic/Local-Source Parity

For every browse, detail, playback, lyrics, or library feature:

- **Capability gating & graceful degradation**: if a `plugin:*` source does not implement an optional hook or capability, render a deterministic degraded state (and reflect it in automation state) rather than hanging in loading, crashing, or showing misleading errors.
- **Cross-source isolation**: respect `serverId` scoping, never write `plugin:*` items into Room library tables, and guard async fetches with `(epoch, serverId, requestToken, authRevision, isLoggedIn)`.

---

## 6. Pre-Merge Co-Adaptation Checklist

**L1 Mandatory (every new page / control / overlay)**:
- [ ] Canonical `targetId` + `Modifier.automationTarget` on all new controls, local overlays, and active style variants.
- [ ] `UiTargetCatalogSpec` & `NavigationNodeEdge` declared in the domain's `*Automation.kt`.
- [ ] Every scrollable container hosting targets calls `RegisterAutomationScrollContainer(...)` (no hardcoded indices in `AppUiAutomationScrollExecutor`).
- [ ] Local overlays block underlying semantics (`clearAndSetSemantics`), wire back-dismiss so `act navigation.back` closes the overlay, and attach `automationTarget` to their own controls.
- [ ] Conditional `reachable`, live `enabled`/`checked`/`selected`, and key mode/loading/error states are accurately exposed to `/v1/targets`, `/v1/state`, `/v1/visible`, and `assert`.
- [ ] Plugin-source capability gating, graceful degradation, and `serverId` isolation handled alongside Subsonic/local sources.

**L2 On-Demand (core rendering/motion/playback pipelines or plugin contract changes)**:
- [ ] `DiagnosticsGate`-gated `@IntoSet DiagnosticsSource` / redacted failure logs wired with zero secret leakage.
- [ ] Plugin contract hooks synced across `docs/plugin-sdk`, bilingual guides, and `plugin.test.*` parity checks.
