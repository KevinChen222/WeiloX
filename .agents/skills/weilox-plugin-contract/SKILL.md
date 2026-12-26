---
name: weilox-plugin-contract
description: >-
  Use when designing or updating host features that must reserve `:core:source`
  plugin interfaces (Plugin-First), adding or changing WeiloX plugin hooks,
  manifest schemas, or runtime SPIs (6-file contract sync), or authoring,
  verifying, packing, and testing `.wlxplugin` packages such as `plugins/navidrome/`.
---

# WeiloX Plugin Contract Entrypoint

> 按需读取插件规范与测试参考，不凭记忆推断钩子签名、错误码或 Schema 字段。

## 文档与 SDK 路由（按任务按需读取）

| 场景 | 文档 / 契约文件 |
| :--- | :--- |
| 插件入门、清单规范、63 主钩子、安全沙箱与 ADB 热重载 | [PLUGIN_DEVELOPMENT_GUIDE.md](../../../docs/PLUGIN_DEVELOPMENT_GUIDE.md) · [EN](../../../docs/PLUGIN_DEVELOPMENT_GUIDE.en.md) |
| 流媒体/DRM/SABR、多轨歌词、播客、三态认证、LX 增强器与排障 | [PLUGIN_DEVELOPMENT_ADVANCED.md](../../../docs/PLUGIN_DEVELOPMENT_ADVANCED.md) · [EN](../../../docs/PLUGIN_DEVELOPMENT_ADVANCED.en.md) |
| 离线契约测试、`plugin.*` 工具与端到端闭环命令 | [PLUGIN_TESTING_GUIDE.md](../../../docs/PLUGIN_TESTING_GUIDE.md) |
| 65 钩子覆盖矩阵、Schema、扩展用例与 6 文件同步详单 | [PLUGIN_TESTING_REFERENCE.md](../../../docs/PLUGIN_TESTING_REFERENCE.md) |
| Manifest JSON Schema 与 TypeScript 声明 | [plugin.manifest.schema.json](../../../docs/plugin-sdk/plugin.manifest.schema.json) · [weilox-plugin.d.ts](../../../docs/plugin-sdk/weilox-plugin.d.ts) |
| 新功能插件预留与三态音源对齐细则 | [ADB_AUTOMATION_ADAPTATION.md](../../../docs/ADB_AUTOMATION_ADAPTATION.md) |

## Plugin-First 与三态对齐原则

1. **接口预留**：新增宿主能力前先在 `:core:source` 评估 `SourceCapabilities`、可选 Facet 或钩子，严禁硬编码本地或单一音源闭环。
2. **三态验证**：
   - 本地源（0 插件纯本地无损模式，`serverKind = "local_folder"`）；
   - 自建全库同步插件（`supportsFullCatalogSync == true`，多实例 `plugin:<pkg>@<inst>` + `CatalogSyncFacet`，参考 `plugins/navidrome/`）；
   - 在线流媒体插件（`supportsFullCatalogSync == false`，**0 Room 写入** + 缺失钩子优雅降级）。
3. **隔离与隐私**：`:source_sandbox` 隔离入口禁提前初始化宿主 DI；严格按 `serverId`/`scopeKey` 隔离；Cookie/`userVariables`/`env.storage`/SABR 严禁入明文日志或 Backup v6；参考插件保持净室（仅用 `example.com`）。

## 新增/变更插件钩子 6 文件同步入口

凡新增或修改规范钩子 / LX 增强器动作，须按 [PLUGIN_TESTING_REFERENCE.md](../../../docs/PLUGIN_TESTING_REFERENCE.md) 第 6.2 节同步以下 6 处：
1. `docs/plugin-sdk/weilox-plugin.d.ts`（并按需同步 `plugin.manifest.schema.json`）
2. `PluginHookRegistry.kt`（`:core:plugin-runtime`）
3. `PluginTestHookCatalog.kt`（`:core:source`）
4. 宿主运行时 SPI 分发器（`AppPluginTestCatalogHooks.kt` / `AppPluginTestAccountAndMutationHooks.kt`）
5. 净室参考实现 `docs/plugin-sdk/demo-plugin-pkg/` 与中英双语插件指南（涉自建服同步维护 `plugins/navidrome/`）
6. 覆盖守卫与离线契约校验（见下方命令）

## 校验、测试与打包命令（JDK 17）

```bash
# 1. 6 文件覆盖一致性守卫 + demo 参考插件校验与离线契约测试
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :app:testDebugUnitTest --tests "*PluginTestingFrameworkCoverageGuardTest" \
  :core:plugin-runtime:verifyPluginScript :core:plugin-runtime:testPluginContract \
  -PpluginFile=docs/plugin-sdk/demo-plugin-pkg --no-daemon

# 2. 自建服参考插件校验、契约测试与打包（装入设备优先用 content://com.amplayer.navidrome.plugins）
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :core:plugin-runtime:verifyPluginScript :core:plugin-runtime:testPluginContract \
  -PpluginFile=plugins/navidrome --no-daemon
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew \
  :core:plugin-runtime:packPluginZip \
  -PpluginDir=plugins/navidrome -PoutputZip=/tmp/weilox-navidrome-v1.0.0.wlxplugin --no-daemon
```
