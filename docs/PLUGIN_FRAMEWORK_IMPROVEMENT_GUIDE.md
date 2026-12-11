# WeiloX 插件框架可行性评估与演进指南（对照 `egoist/mygo-music` 净室调研）

> [!IMPORTANT]
> **净室声明与文档定位**
> - 本文基于对开源项目 [`egoist/mygo-music`](https://github.com/egoist/mygo-music)（AGPL-3.0）仓库源码与公开生态结构特征的净室技术调研，给出**直接兼容性可行性结论**、**P0/P1/P2 架构演进设计**与**长期不可突破的红线边界**。
> - **落地状态（WeiloX `v2.0.32`）**：本文 §3 规划的全部 8 项改进（**P0-1** 强制 `networkPolicy` + 重定向复检/SSRF + 更新增权确认、**P0-2** 声明式 `requestHeaders` + `{size}` 封面模板、**P0-3** 类型化 `userVariables` + `SETUP_REQUIRED`、**P1-1** 加密 `env.storage` + QuickJS 字节码预编译缓存、**P1-2** `fetch`/`Headers`/`Response`/`AbortController` + 结构化逐字歌词 JSON、**P1-3** `minHostVersion` + [`docs/plugin-sdk/`](./plugin-sdk/demo-plugin.js) + `verifyPluginScript` 校验任务、**P2-1** 24h 节流更新检测 + `weilox://install-plugin` 确认流、**P2-2** 内联 `i18n` + `getSearchSuggestions`/`renamePlaylist`/`reorderPlaylistTracks`）均已在 WeiloX **`v2.0.32`** 落地。面向插件开发者的现行完整协议与 SDK 请直接参阅 [《WeiloX 音源插件开发指南》](./PLUGIN_DEVELOPMENT_GUIDE.md) 与 [`docs/plugin-sdk/weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts)。
> - 本文严格遵循净室与版权边界：**仅讨论插件宿主架构、运行时模型、安全隔离、契约设计与开发者体验**，不包含任何第三方在线音乐平台接口、域名、密钥、签名算法或抓取脚本，亦不复用任何 AGPL 源码实现。

---

## §1 结论速览

### 1.1 核心工程判定：不建议直接兼容 `mygo-music` 现成插件

**明确结论**：在 WeiloX 的 Android `isolatedProcess` + QuickJS 沙箱体系内，**试图直接运行 `egoist/mygo-music` 现成社区插件是不现实、且投入产出比（ROI）极低的方案**。

对 GitHub `mygo-music-plugin` 主题下星标前 20 个公开仓库（调研时总计 101 个公开仓库，其中 19 个在根目录含有效 `plugin.json`，17 个在默认分支可直接检出入口 JS）的静态结构抽样表明：

| 阻断因素 | `mygo-music` 热门生态实测占比 | 对 WeiloX Android 隔离沙箱的工程影响 |
| :--- | :---: | :--- |
| **桌面原生子进程 (`permissions.process` / `host.spawn`)** | **8 / 19 (42.1%)** | **OS 级硬阻断**。Android 10+ W^X 策略禁止从应用可写目录 `execve` 下载的二进制；`isolatedProcess` 更在内核层剥离文件系统与进程派生权限。 |
| **外部遥控播放模式 (`playback: "remote"`)** | **3 / 19 (15.8%)** | **架构冲突**。插件不输出音频流 URL，而由外部进程/设备发声并轮询 `remoteState`，绕过 WeiloX 的 Media3、DSP/EQ、USB-DAC、淡入淡出与跨源 `SimpleCache`。 |
| **长驻状态机 + 5 分钟阻塞式 `signIn()` 交互协程** | **17 / 17 (100%)** 用 `host.storage` 与顶层可变态；**13 / 17 (76.5%)** 用 `host.signInPrompt`；**4 / 17 (23.5%)** 用 `host.webSignIn` | **生命周期与安全模型冲突**。WeiloX 采用无状态按次 QuickJS VM + 20 秒总墙钟看门狗 + 原生声明式三态登录；适配阻塞协程需推翻看门狗并引入跨进程双向 UI 回调，且在 Android 切后台扫码时极易断链。 |
| **打包形态、ESM / TypeScript 与 Web API 差异** | **17 / 17 (100%)** ESM 导出与 `fetch()`；**8 / 17 (47.1%)** `AbortController`；部分仓库依赖 `.ts` 或分平台 Release ZIP | **中等改造工作量**。WeiloX 为单文件 CommonJS + `axios`/`lx.request`，QuickJS 不内置 TypeScript 编译器，且当前未提供 `fetch`/`AbortController`/`ReadableStream`/`crypto.subtle`。 |
| **桌面端专属产品域与自由页面树** | **17 / 17 (100%)** `browse({page})` 动态页；**14 / 17 (82.4%)** 电台；**11 / 17 (64.7%)** 评论；**5 / 17 (29.4%)** 播客 | **高昂 UI 维护成本**。WeiloX 采用克制的原生音乐播放器信息架构，无桌面自由侧边栏、播客节目管理与社交评论体系，强行映射会导致核心能力残缺或产品定位漂移。 |

### 1.2 直接兼容性与工作量/ROI 评估矩阵

| 评估维度 | 直接兼容所需工程改造 | 估算工作量 | 长期维护负担 | 实际可用覆盖率 | 综合 ROI 评级 |
| :--- | :--- | :---: | :---: | :---: | :---: |
| **运行时/语言与打包** | ZIP/目录解压安装、QuickJS ESM 模块加载、可选 JS 打包/TS 剥离、多文件 `locales`/`icon` 管理 | 1.5–2 周 | 中（版本与 ZIP 安全边界） | — | 中低 |
| **Web / Host / 原生 API** | 补齐 `fetch`/`Headers`/`Response`/`AbortController`/`ReadableStream`/`crypto.subtle` 与 `host.*` 垫片；**`host.spawn` 在 Android 不可实现** | 1.5–2 周（不含 `spawn`） | 高（Web API 边角语义持续追平） | ≤ 58%（剔除 `spawn`） | 低 |
| **生命周期与状态模型** | 将无状态按次 VM 改为长驻隔离 VM 池或引入状态序列化，放宽看门狗并处理低内存回收 | 2–3 周 | 高（内存泄漏、孤儿任务与热重启边界） | — | 低 |
| **认证与 UI 交互钩子** | 在 AIDL 上实现双向流式 `signInPrompt`、`webSignIn` 阻塞挂起与 `127.0.0.1` 回环回调 | 2–3 周 | 极高（Android 后台保活与 Activity 重建） | 需另降级 `waitForRedirect` | 极低 |
| **播放/歌词/曲库 Schema** | 映射 `offset`/`more` 分页、毫秒时长、3 档音质、结构化逐字歌词、自定义 `Browse` 页面树、播客/电台/评论 | 3–5 周（全量 UI） | 极高（与现有 MusicFree/Subsonic 体系双轨并行） | 不做全量 UI 则核心入口缺失 | 极低 |
| **战略替代方案：定向吸收框架精华** | 保持 MusicFree + LX Music v2.0+ 主生态，按 P0/P1/P2 吸收 `mygo-music` 的安全白名单、声明式 `requestHeaders`、`{size}` 缩放、类型化控件、`env.storage`、`fetch` 垫片与 SDK 工具链 | **2–4 周（分阶段可独立交付）** | **低（完全融入既有 `:core:source` + `:core:plugin-runtime` 架构）** | **100% 服务 WeiloX 全部现有与新建插件** | **极高（强烈推荐）** |

**一句话策略决策**：**不做全量直接兼容，坚持 MusicFree + LX Music v2.0+ 主兼容路线，以 2–4 周分阶段投入吸收 `mygo-music` 的 8 项高价值框架设计**，同时守住 WeiloX 在 Android 隔离安全、原生三态认证、跨源音频缓存与防风控治理上的领先优势。

---

## §2 `mygo-music` 插件框架深度拆解与对比

### 2.1 整体架构对照

```mermaid
flowchart TB
    subgraph MYGO["egoist/mygo-music (桌面 Go 原生宿主)"]
        M_UI["MyGo 原生桌面 UI<br/>动态 Sidebar / Browse / 播客 / 评论"]
        M_VM["进程内常驻 moejs VM (每插件独立)<br/>256 MiB / EventLoop / 编译一次 / 30s(登录5m)"]
        M_API["webapi (fetch + AllowHosts)<br/>host.storage / host.webSignIn / host.spawn"]
        M_UI --> M_VM --> M_API
    end

    subgraph WEILOX["WeiloX v2.0.31 (Android 隔离沙箱宿主)"]
        W_UI["Mochi Compose UI / Media3 / 120Hz 歌词<br/>SWR 磁盘快照 + 跨源 SimpleCache"]
        W_PM["DefaultPluginManager + OkHttpPluginHttpProxy<br/>并发信号量 / 429 冷却 / 单飞去重 / Keystore 加密"]
        W_SB["QuickJsSandboxService (isolatedProcess)<br/>无状态按次 QuickJS 32 MiB / 3s+20s 看门狗"]
        W_UI --> W_PM -->|"AIDL + PFD 管道 (<=12 MiB)"| W_SB
        W_SB -->|"IPluginHostBridge"| W_PM
    end
```

### 2.2 八大核心维度源码级对比

| 对比维度 | `egoist/mygo-music`（基于仓库 `internal/plugin/` & `internal/music/`） | WeiloX `v2.0.31`（基于 `:core:source` & `:core:plugin-runtime`） | 优劣势研判 |
| :--- | :--- | :--- | :--- |
| **1. 运行时与隔离模型** | 纯 Go JS 引擎 [`MoeForge/moejs`](https://github.com/MoeForge/moejs)（ES2023+，内置 `CompileTS`），**进程内按插件常驻独立 VM + EventLoop**；堆上限 `256 MiB`、常规调用超时 `30s`、登录 `5m`、卡死检测 `stuckAfter=1s` 自动 `dropIfStuck` 重启；无 OS 级进程隔离。 | Android **`android:isolatedProcess="true"`** 独立进程（`:source_sandbox`）运行 `quickjs-kt`（QuickJS C 引擎，ES2020+）；**每次调用新建纯净 VM**，堆上限 `32 MiB`、JS 栈 `1 MiB`、单次 JS 同步 `3s` + 总墙钟 `20s` 双看门狗，超限直接 `Process.killProcess`。 | **WeiloX 安全隔离显著更强**（内核剥离存储/网络权限、OOM/死循环零污染主进程）；**`mygo-music` 运行时开销更低**（一次编译常驻，避免每调用冷启动解析 1,600+ 行 bootstrap 与源码）。 |
| **2. 契约风格与能力探测** | 目录包（`plugin.json` + 单模块 `.js`/`.ts` + `locales/` + `icon`）；**ESM 具名函数导出**，统一单对象入参（如 `search({query, kind, offset})`）；编译期即通过 `mod.Exports()` 得到 `Can(method)`，**零代码执行即可门控 UI**。 | 单文件 CommonJS `.js`（`module.exports` / `globalThis.lx`）；导入时在沙箱执行 `INSPECT_PLUGIN` 自动探测 **31 个** MusicFree/扩展钩子与 LX `inited` 声明，派生 `SourceCapabilities`；实体附带 **64 KiB `sourcePayloadJson` 无损透传**，天然规避跨次调用丢私有字段。 | **`mygo-music` 契约极度规整**（单对象命名参数易演进、静态探测无副作用）；**WeiloX 生态兼容广且部署零门槛**（单 `.js` 文件直接分享导入，兼容 MusicFree 与 LX Music v2.0+ 双生态，`sourcePayloadJson` 解耦无状态调用）。 |
| **3. 网络安全与权限治理** | **默认拒绝网络白名单**：`permissions.network`（精确主机 / `*.domain` / `*`），在 `webapi.AllowHosts` 拦截每次 `fetch` **与每一跳重定向**；更新时 `asksForMore()` 检测权限扩张并强制二次确认。但 `permissions.process` 授权后允许派生任意桌面进程并放行本机回环访问，信任边界较宽。 | `OkHttpPluginHttpProxy` 仅校验 `http(s)` 协议；`declaredDomains` 由导入时正则静态提取，**目前仅作透明披露、未在代理层强制拦网**，且 `updatePluginFromUrl` 未对新增域名二次确认。另一方面，WeiloX 内置**三层防风控流控**（按插件 1–8 并发信号量、发包最小间隔、HTTP 429 `Retry-After` 冷却）与**单飞去重**，是 `mygo-music` 所缺失的。 | **强互补**：应吸收 `mygo-music` 的**强制域名白名单 + 重定向复检 + 更新增权提示**，保留 WeiloX 的**独立连接池 + 三层防风控流控 + 绝不开放进程派生**。 |
| **4. 凭据加密与持久化存储** | `host.storage.{get,set,remove}` 与 `settings.json` 均为**本地明文 JSON 原子覆写**（权限 `0600`）；插件可自由保存任意 JSON 键值，跨重启持久存活；卸载插件时默认保留数据目录以便重装复用。 | **Android Keystore AES-256-GCM 硬件级加密**存储 `cookies.enc`、`user_variables.enc`、`auth_state.enc` 于 `noBackupFilesDir`（系统级排除云备份）；独立 RFC-6265 `PluginEncryptedCookieJar`（父域收敛、匿名请求隔离）；Backup v5 **绝不导出凭据**；卸载彻底清理全部加密文件与缓存。但**缺少面向脚本的通用加密 KV 写入接口**。 | **WeiloX 隐私安全与移动端合规远超桌面明文 JSON**；只需在现有 `PluginEncryptedFileStore` 上补齐受限容量加密 `env.storage` 即可消除状态存储短板。 |
| **5. 认证与 UI 交互体验** | 由插件阻塞运行最长 5 分钟的 `signIn()`，期间通过 `host.signInPrompt({qr, text})` 推送二维码/文案、调用 `host.webSignIn` 弹隔离临时 WebView 窗口监听指定 Cookie、或 `host.waitForRedirect` 监听 `127.0.0.1` 回调。 | **原生 Mochi 三态认证框架**：① `qrAuth`（无状态 `createQr`/`pollQr` 五态状态机 + 端侧纯 Kotlin 二维码生成 + **一键保存相册供单手机扫码** + 退后台暂停/回前台补查 + 5 次弱网瞬态容错）；② `webAuth`（隔离 WebView 自动清理 `CookieManager`/`WebStorage`）；③ `userVariables` 原生表单。 | **在 Android 移动端 WeiloX 认证体验显著更优**（无需保持长协程与本地回环端口，天然适配单手机切 App 扫码与系统回收）。`mygo-music` 值得借鉴的是**设置项类型化控件**（`password`/`boolean`/`select` + `link`）与 `ErrSetup` 驱动设置跳转。 |
| **6. 媒体流、封面与缓存** | `stream({id, quality})` 仅 3 档（`standard`/`high`/`lossless`），但原生返回 `gain`/`peak` 响度参数；**声明式 `requestHeaders`** 为宿主自取的 `image`/`audio` 动态注入 `{setting:*}`/`{storage:*}`（绝不拼进 URL、跨主机重定向不透传）；封面支持 **`{size}` 尺寸模板**按需取图；磁盘音频缓存为全局单目录上限。 | **5 档音质上限**（含 `HI_RES` / `LOSSLESS` via 第 3 参数 `options.qualityTier`）+ **LX 增强器热挂载** + 403/410 自动单次刷新；**两层解耦缓存**（短时效 URL 内存策略与完整曲目跨源 `SimpleCache` 音频字节缓存解耦，试听零污染）；**分源存储明细与单源清理**；`(pluginId, accountScopeKey)` SWR 磁盘快照实现切源首帧秒开。但 `resolveArtwork` **当前忽略 `sizePx` 且不支持声明式图片/音频请求头**。 | **WeiloX 播放与缓存体系整体更成熟**（Hi-Res、跨源零网络直击、试听隔离、分源存储治理、SWR 快照）；补齐 `mygo-music` 的**声明式 `requestHeaders` 与 `{size}` 模板**可精准补全最后一块拼图（且下游 `DefaultCoverArtUrlProvider` 已预留 `sizePx` 与 `headers` 通道！）。 |
| **7. 歌词与内容扩展点** | 歌词支持 `{lrc, translation}` 与**结构化逐字 JSON** `{lines: [{start, end, text, translation, words: [{start, end, text}]}]}`；支持自由 `navigation` 侧边栏、`Browse` 任意页面树、播客 `shows`、多电台 `stations`、评论 `comments` 与 `suggest` 搜索联想。 | `PluginLyricsProvider`（priority 15）原生驱动 **120Hz 逐字 YRC / ELRC / TTML / 双语 LRC（±600ms 对齐）** 与间奏点注入；已覆盖主页精选/官方日推 Slot 0/最近播放聚合、资料库全套视图（喜欢/自建/收藏歌单、收藏专辑、关注艺人、单曲）、双向收藏与歌单 CRUD、私人 FM。当前缺少结构化 JSON 逐字歌词、搜索联想、歌单重命名/排序。 | WeiloX 应保持克制的产品边界，**只吸收结构化逐字歌词 JSON 与高通用度曲库小钩子**（搜索联想、重命名/排序），不引入桌面侧边栏、播客与评论区。 |
| **8. 分发、更新与开发体验** | GitHub Topic 生态目录 + `owner/repo`/URL/ZIP/目录/Deep Link（`mygo-music://install-plugin`）安装；`.origin.json` 追踪来源与每日更新检查；`minAppVersion` 门控；`locales/*.json` 双向 i18n；内置全能力净室 `examples/demo-plugin` 与端到端测试。 | 支持本地 `.js` 文件与 HTTPS 直链导入（Onboarding 首屏与音源管理页均可直接进入），支持原地覆盖更新保留凭据与 Backup v5 可选内嵌本地脚本；但**缺少 `minHostVersion` 校验、更新自动检测、`.d.ts` 类型声明包与一键本地校验 CLI**。 | **`mygo-music` 在分发闭环与开发者体验（DX）上领先明显**，几乎所有设计均可无痛迁移到 WeiloX 单文件插件模型。 |

### 2.3 客观总结：各自最强的护城河

- **`egoist/mygo-music` 最值得学习的 5 大亮点**：
  1. **最小权限的声明式安全设计**：默认拒绝 `permissions.network`（含重定向复检）+ 升级增权二次确认 + 声明式 `requestHeaders` 避免凭据拼入 URL 或跨站泄漏。
  2. **极简一致的契约与版本门控**：单对象命名参数、`minAppVersion` 声明、结构化错误码直接驱动宿主 UI 动作（登录/去设置）、结构化逐字歌词 JSON。
  3. **优雅的类型化配置控件**：`text`/`password`/`boolean`/`select` 声明式扩展同时保持底层纯字符串与旧版回退兼容。
  4. **低心智负担的现代 JS 体验**：标准 Web `fetch` + `AbortController` + 持久 `host.storage` + 封面 `{size}` 按需缩略图 + `locales` 双语支持。
  5. **完整闭环的开发者与用户安装流**：全能力净室 `demo-plugin`、来源版本追踪、权限变更 diff 与 Deep Link 预览安装。
- **WeiloX `v2.0.31` 必须坚守并放大的 6 大既有优势**：
  1. **Android 内核级 `isolatedProcess`（`:source_sandbox`）+ 双看门狗强杀**与全链路零 Room 曲库污染。
  2. **Android Keystore AES-256-GCM 硬件加密存储**、`noBackupFilesDir` 隔离与 Backup v5 零凭据导出红线。
  3. **三层防风控网络治理**（`PluginRequestPolicy` 并发闸门、发包节流、HTTP 429 `Retry-After` 冷却 + `resolveStream`/`fetchRawLyrics` 单飞去重）。
  4. **原生 Mochi 三态认证**（尤其单手机可保存二维码 + 切后台暂停/回前台补查 + 5 次瞬态容错）。
  5. **音频流与跨源缓存工程**：5 档 `HI_RES`/`LOSSLESS` 上限、LX 增强器挂载、403/410 单次自愈、URL 缓存与完整曲目 `SimpleCache` 字节缓存解耦（跨源切回零网络秒播、试听零污染）及分源存储管理。
  6. **按账号作用域隔离的 SWR 磁盘快照**（`PluginSnapshotCacheStore`），切源首帧即现。

---

## §3 值得吸收的架构与开发体验改进点（P0 / P1 / P2 落地路线）

所有改进均严格保持 **100% 向后兼容存量 MusicFree 与 LX Music v2.0+ 插件**，不破坏既有 `:core:source` 零 Compose / 零 Room / 零 Media3 模块边界。

### P0 优先级：安全边界加固、媒体头/缩略图补齐与配置控件升级（约 6–8 人日）

#### P0-1：从“域名展示”升级为可强制执行的网络白名单与更新增权复核

- **当前痛点**：
  - `OkHttpPluginHttpProxy`（`core/plugin-runtime/.../http/PluginHttpProxy.kt`）当前仅拦截非 `http(s)` 协议，未限制目标主机与内网/回环/链路本地地址（存在潜在 SSRF 风险）。
  - `MusicFreePluginAdapter.extractDeclaredDomains` 提取的 `declaredDomains` 仅用于导入与详情页展示，运行时不生效；`updatePluginFromUrl` 直接静默覆盖脚本，若远端脚本更新后新增敏感外连域名，用户无法感知。
- **借鉴自 `mygo-music` 的思路**：
  - `permissions.network` + `webapi.AllowHosts` 逐请求与逐跳重定向校验；`internal/app/plugin_install.go` 中 `asksForMore(had, wants)` 在更新扩张权限时中断静默更新并弹出确认框。
- **适配 WeiloX Android/QuickJS 架构的具体落地方案**：
  1. 在 `module.exports` 支持可选声明 `networkPolicy: { allowedHosts: ["api.example.com", "*.cdn.example.com"], allowPrivateNetwork?: false }`（不声明时保持存量插件兼容模式，但默认启用 **SSRF 防护**：拦截 `127.0.0.0/8`、`::1`、`169.254.0.0/16`、`10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16`，除非用户在插件详情页或声明中显式放行局域网自建服务）。
  2. 在 `OkHttpPluginHttpProxy` 通过 OkHttp `Interceptor`（而非仅在入口校验一次）对**首跳及每一跳 `301/302/307/308` 重定向目标主机**执行 `HostAllowlistMatcher` 校验（精确主机或 `*.domain`，禁止通配符隐式绕过私网）。
  3. 在 `DefaultPluginManager.updatePluginFromUrl` 对比 `existing.declaredDomains` / `existing.networkPolicy` 与 `preview` 增量：若无新增域名则直接平滑更新；若新增域名或放宽私网权限，则暂停提交并返回待确认状态，由 `PluginImportConfirmDialog` 高亮展示新增域名列表经用户确认后再落盘。
- **涉及模块与工作量估算**：
  - `:core:source`（新增 `PluginNetworkPolicy` 模型）、`:core:plugin-runtime`（`PluginHttpProxy`、`MusicFreePluginAdapter`、`DefaultPluginManager`）、`:app`（`PluginImportDialog`、`PluginDetailScreen` 增权确认态）。
  - **工作量**：**2–3 人日**（含 `MockWebServer` 重定向拦截与 SSRF 单元测试）。

#### P0-2：声明式 `requestHeaders`（图片/音频防盗链与凭据代注）+ 封面 `{size}` 模板按需缩放

- **当前痛点**：
  - `DefaultCoverArtUrlProvider`（`core/subsonic/.../DefaultCoverArtUrlProvider.kt`）已经把 `sizePx` 传入 `ArtworkUrlResolver.resolveArtwork(serverId, coverArtId, sizePx)` 并把 `ResolvedArtworkMedia.headers` 透传给 `CoverArtworkCache` 与 `@PluginOkHttpClient`；但 `MusicFreePluginAdapter.resolveArtwork` 目前完全忽略 `sizePx` 且恒返回空 `headers`。
  - 结果：① 需要 `Referer` 或会话 `Cookie` 的封面图无法加载；② 插件返回原图 URL 时，列表小图被迫下载数 MB 原图浪费流量与解码内存。
- **借鉴自 `mygo-music` 的思路**：
  - `internal/plugin/headers.go` 的声明式 `requestHeaders` 规则（按 `hosts` + `kinds: ["image", "audio"]` 匹配，支持运行时动态替换 `{var:key}` / `{storage:key}` 占位符，绝不把凭据写入 URL，跨主机重定向绝不透传敏感头，流自返 `headers` 优先级高于规则）。
  - `imageUrl` 支持 `{size}` / `%7Bsize%7D` 占位符，宿主按实际渲染档位填入像素尺寸。
- **适配 WeiloX Android/QuickJS 架构的具体落地方案**：
  1. 支持在 `module.exports` 可选声明 `requestHeaders: [{ hosts: ["img.example.com", "*.cdn.example.com"], kinds: ["image", "audio"], headers: { Referer: "https://example.com/", Authorization: "Bearer {var:apiToken}" } }]`；加载期校验禁止 `Host`/`Content-Length` 与换行符注入，禁止 `*` 通配主机，且约束主机必须落在插件声明/允许域范围内。
  2. 在 `DefaultPluginManager.resolveArtwork(serverId, coverArtId, sizePx)`：
     - 将 URL 中的 `{size}` 与 `%7Bsize%7D` 替换为宿主规范档位像素（未指定时默认 `CoverArtworkCache.DETAIL_SIZE_PX`，即 `640`）；同时确保 `CoverArtworkCache` 对含模板缩放后的 URL 仍能按 `ServerId` 正确计入分源缓存。
     - 通过 `PluginRequestHeadersMatcher` 使用当前 `PluginUserVariablesStore` / 加密存储实时解析 `kinds` 含 `"image"` 的请求头并写入 `ResolvedArtworkMedia.headers`（若占位符值为空如未登录则自动省略该头）。
  3. 在 `DefaultPluginManager.resolveStream` 合并 `kinds` 含 `"audio"` 的默认请求头（仅补充 `getMediaSource` 未显式返回的键，并在 `@PluginOkHttpClient` 的重定向策略中阻止向异域重定向透传 `Cookie`/`Authorization`）。
- **涉及模块与工作量估算**：
  - `:core:source`（`PluginRequestHeaderRule` 契约）、`:core:plugin-runtime`（`MusicFreePluginAdapter`、`DefaultPluginManager`、新建 `PluginRequestHeadersMatcher`）、`:core:subsonic`（跨主机重定向头剥离校验与 `CoverArtworkCache` 协作测试）。
  - **工作量**：**2 人日**。

#### P0-3：类型化 `userVariables` 表单控件（`text` / `password` / `boolean` / `select`）与 `SETUP_REQUIRED` 错误修复闭环

- **当前痛点**：
  - `PluginUserVariableSpec`（`core/source/.../PluginAuthContracts.kt`）仅支持 `key`、`name`、`hint`、`secret: Boolean` 四字段，所有配置均渲染为纯文本输入框；开关项（如“仅解析无损”“上报听歌历史”）或枚举项（如“线路选择”“音质源偏好”）只能靠用户手输字符串。
  - 插件缺少必填配置时，现有 `PluginErrorCode` 仅有 `AUTH_REQUIRED` / `AUTH_EXPIRED`，缺少区分“需要填写设置参数”的语义码。
- **借鉴自 `mygo-music` 的思路**：
  - `Setting.type`（`text` / `password` / `boolean` / `select` + `options: [{value, label}]` + `link` 帮助外链），底层持久化仍统一存字符串（`boolean` 存 `"true"`/`"false"`），遇到未知类型或历史非常规值时优雅回退为文本编辑器，确保向前/向后 100% 兼容。
  - `ErrSetup` 明确引导用户直达插件配置页。
- **适配 WeiloX Android/QuickJS 架构的具体落地方案**：
  1. 扩展 `PluginUserVariableSpec` 增加可选字段：`type: PluginVariableType = TEXT`（`TEXT` / `PASSWORD` / `BOOLEAN` / `SELECT`；`secret = true` 自动归一化为 `PASSWORD`）、`options: ImmutableList<PluginVariableOption>`、`helpUrl: String?`（仅放行 `https://` 外链）。
  2. 在 `PluginAuthSheet` 的「参数 / 凭据」Mochi 面板中按类型渲染纯 Mochi 控件：`BOOLEAN` 渲染 `WeiloMochiSwitch`、`SELECT` 渲染 Mochi 选项菜单、`PASSWORD` 渲染密文输入与显隐开关、`helpUrl` 在字段副标题提供安全外链跳转。
  3. 在 `PluginErrorCode` 新增 `SETUP_REQUIRED`；在主页/搜索/详情页的错误提示卡中统一响应错误码：`AUTH_REQUIRED`/`AUTH_EXPIRED` 显示「前往登录」主按钮直拉 `PluginAuthSheet` 登录标签，`SETUP_REQUIRED` 显示「配置插件参数」按钮直拉参数标签。
- **涉及模块与工作量估算**：
  - `:core:source`、`:core:plugin-runtime`（`QuickJsScriptExecutor` 探测 + `MusicFreePluginAdapter` 解析 + `DefaultPluginManager` `registry.json` v3 向后兼容反序列化）、`:app`（`PluginAuthSheet`、`PluginDetailScreen`、错误卡统一动作路由）。
  - **工作量**：**2–3 人日**。

---

### P1 优先级：沙箱运行时跃升与现代开发者体验（约 7–10 人日）

#### P1-1：加密 KV 存储（`env.storage`）与 QuickJS 字节码预编译加速

- **当前痛点**：
  - 每次插件调用都冷启动一个全新 QuickJS VM，重新解析并编译 1,637 行 `sandbox_bootstrap.js` 与完整插件源码（大型打包插件可达 500+ KB），高频翻页或主页并发加载时冷启动 CPU 开销明显。
  - 插件除 `CookieJar`（仅限 HTTP Cookie）与只读 `env.getUserVariables()` 外，没有任何跨调用持久化空间，无法干净地存储设备 ID、刷新令牌、动态盐值、临时会话游标或轻量鉴权元数据。
- **借鉴自 `mygo-music` 的思路**：
  - `host.storage.{get,set,remove}` 原子持久化 JSON 键值；`moejs.Compile` 一次编译复用于后续调用，避免重复解析语法树。
- **适配 WeiloX Android/QuickJS 架构的具体落地方案**：
  1. **加密 `env.storage`（零额外 IPC 往返设计）**：
     - 宿主在 `PluginEncryptedFileStore` 下为每个插件新增 `kv_storage.enc`（Android Keystore AES-256-GCM 加密，**硬限额**：单插件总容量 ≤ `256 KiB`、单 key ≤ `64 KiB`、最多 `128` 个键，严禁进入 Backup v5，卸载/退出登录策略可控清理）。
     - 执行请求 `PluginJsEvalRequest` 携带当前只读快照 `storageJson`；沙箱内 `env.storage.get(k)` / `set(k, v)` / `remove(k)` / `keys()` 全部在内存同步完成，调用结束时把脏变更集 `storagePatch` 随 `PluginJsEvalResult` 一次性原子回写主进程加密文件——**零额外 AIDL 往返，不破坏 `:source_sandbox` 的无状态确定性！**
  2. **QuickJS 字节码预编译缓存**：
     - 利用 QuickJS 原生 `compile()` API，在 `:source_sandbox` 进程内按 `sha256` 缓存 `sandbox_bootstrap.js` 与已加载插件源码的编译字节码（LRU 上限如 8 份），每次调用仍创建隔离 `QuickJs` 上下文并加载预编译字节码执行——**既保留“零跨次全局状态泄漏”的安全模型，又消除反复 JS 词法/语法解析开销**。
- **涉及模块与工作量估算**：
  - `:core:plugin-runtime`（`PluginEncryptedStorage`、`PluginJsEngine` 请求/响应 DTO、`QuickJsScriptExecutor`、`sandbox_bootstrap.js`、`DefaultPluginManager`）。
  - **工作量**：**3–4 人日**。

#### P1-2：内置标准 Web API 轻量垫片（`fetch` / `Headers` / `Response` / `AbortController`）与结构化逐字歌词 JSON

- **当前痛点**：
  - `sandbox_bootstrap.js` 仅提供 `axios` 与 `lx.request`，熟悉现代 ES/Web 标准的开发者（以及从其他框架迁移脚本的作者）必须改写全部 `fetch` 与 `AbortController` 调用。
  - `getLyric` 逐字歌词当前只能返回 YRC 私有格式字符串（`[lineStart,dur](wordStart,dur,0)word`），对非 YRC 来源的逐字数据需要开发者手动反序列化再拼字符串，容易产生转义或时间误差。
- **借鉴自 `mygo-music` 的思路**：
  - 统一暴露标准 `fetch` + `Headers` + `Response` + `AbortController`；歌词接口同时支持传统 `{ lrc, translation }` 与结构化 `{ lines: [{ start, end, text, translation, words: [{ start, end, text }] }] }`。
- **适配 WeiloX Android/QuickJS 架构的具体落地方案**：
  1. 在 `sandbox_bootstrap.js` 中基于既有 `__hostHttpRequest` 与 `__hostHttpCancel` 封装轻量 `Headers`、`Response`（`ok`/`status`/`statusText`/`url`/`headers`/`text()`/`json()`/`arrayBuffer()`）、`AbortController`/`AbortSignal`（`signal.aborted`、`abort()` 直接触发 `__hostHttpCancel(reqId)`）及全局 `fetch(input, init)`（支持 `credentials: 'omit' | 'include'` 映射到 `sendCookies`）。全部请求天然复用 `OkHttpPluginHttpProxy` 的白名单、流控、429 冷却与加密 `CookieJar`，不引入高内存 `ReadableStream`。
  2. 在 `:core:source` 的 `PluginRawLyrics` 新增可选结构化 `lines: List<PluginStructuredLyricLine>`；`MusicFreePluginAdapter.getLyric` 解析返回对象中的 `lines`（时间单位统一毫秒，未填 `text` 时由 `words` 自动拼接），`PluginLyricsProvider` 将结构化 `lines` 作为最高优先级（或与 `rawYrc` 并列）直接构造 `:core:model` `LyricLine` / `LyricWord` 并复用 `LyricsInterludeInjector` 注入间奏点，120Hz 渲染零额外解析成本。
- **涉及模块与工作量估算**：
  - `:core:source`、`:core:plugin-runtime`（`sandbox_bootstrap.js`、`MusicFreePluginAdapter`）、`:core:lyrics`（`PluginLyricsProvider`）。
  - **工作量**：**2–3 人日**。

#### P1-3：宿主最低版本门控（`minHostVersion`）与社区插件 SDK 工具链（`.d.ts` + 净室 `demo-plugin` + 本地校验命令）

- **当前痛点**：
  - 插件依赖新版本宿主特性（例如 `v2.0.30` 的 `options.qualityTier` 或 `v2.0.31` 的 `audioByteCachePolicy`）在旧版 WeiloX 中会被静默忽略，排障成本高。
  - 社区开发者编写新插件时缺少 IDE 自动补全、类型校验与独立于整机编译的真实沙箱自测入口。
- **借鉴自 `mygo-music` 的思路**：
  - `minAppVersion` 语义化版本检查（`NeedsNewerApp` 在安装与加载前直接阻断并给出明确升级文案）；`examples/demo-plugin` 全能力零网络净室模板 + 自动化契约测试。
- **适配 WeiloX Android/QuickJS 架构的具体落地方案**：
  1. 支持在 `module.exports`（及 LX 注释头 `@minHostVersion`）声明可选 `minHostVersion`（兼容别名 `minAppVersion`，如 `"2.0.31"`）；`MusicFreePluginAdapter.inspectScript` 与启动加载时对比宿主 `BuildConfig.VERSION_NAME`，版本不足时返回清晰本地化提示而非运行期崩坏。
  2. 在仓库内新增 `docs/plugin-sdk/`（或 `tools/plugin-sdk/`）：
     - `weilox-plugin.d.ts`：完整描述 31 个 MusicFree/WeiloX 钩子、LX 增强器接口、三态认证、`requestPolicy`、`requestHeaders`、`env.storage` 与标准错误码，支持在 `.js` 顶行 `/** @type {import('./weilox-plugin').WeiloXPlugin} */` 零构建获得全量 IDE 智能提示。
     - `demo-plugin.js`：纯虚构数据、零网络依赖的全能力净室示例插件（可直接导入真机调试所有 UI 视图）。
     - 提供 Gradle 验证任务（如 `./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=...`），复用 `:core:plugin-runtime` 已有 JVM QuickJS 原生库，在本地 3 秒内完成沙箱加载、能力探测、域名审计与契约断言。
- **涉及模块与工作量估算**：
  - `:core:source`、`:core:plugin-runtime`、`docs/plugin-sdk/`（零 App APK 体积增长）。
  - **工作量**：**3 人日**。

---

### P2 优先级：分发更新体验与精细能力扩展（约 6–9 人日，按节奏择机推进）

#### P2-1：来源版本追踪、24h 节流更新检测与确认式 Deep Link 安装

- **当前痛点**：
  - 当前每次更新均需用户手动进入插件详情页逐个点击「从 URL 更新脚本」，既无法获知哪些插件有新版本，也没有一键从分享链接拉起导入预览的便捷入口。
- **借鉴自 `mygo-music` 的思路**：
  - 来源元数据追踪、24 小时节流检查新版本（含红点/按钮提示）与 `scheme://install-plugin` 确认流（下载预检后展示权限与域名，必须用户手点确认才安装）。
- **适配 WeiloX Android/QuickJS 架构的具体落地方案**：
  1. 在 `registry.json` 为带 `srcUrl` 的插件记录 `etag` / `lastModified` / `lastUpdateCheckMs` / `availableUpdateVersion`；当用户打开「音乐源管理」且距上次检查 ≥ 24 小时（或点击「检查更新」）时，以低优先级 `HEAD` / 条件 `GET`（`If-None-Match`）轻量探测远端脚本变更，发现新版本后在插件行展示「可更新」胶囊，点击复用 P0-1 的**增权差异确认流**完成安全升级。
  2. 可选注册 `weilox://install-plugin?url=<https-url>` Deep Link，打开应用后直接路由至 `PluginImportDialog` 并执行完整的沙箱 `INSPECT_PLUGIN` 预检、净室免责声明与域名/策略审计，**绝不静默安装**。
- **涉及模块与工作量估算**：
  - `:core:source`、`:core:plugin-runtime`（`DefaultPluginManager`）、`:app`（`AndroidManifest.xml`、`PluginDetailScreen`、`PluginImportDialog`）。
  - **工作量**：**3–4 人日**。

#### P2-2：内联多语言支持（`i18n` / `env.language`）与高通用度曲库小钩子

- **当前痛点**：
  - WeiloX 完整支持简体中文与英文，但插件声明的配置标签、提示文案与动态分组标题目前只能固定写死单语种。
  - 部分高频基础曲库交互（搜索联想词、自建歌单重命名、调整自建歌单内曲目顺序）尚未开放可选钩子。
- **借鉴自 `mygo-music` 的思路**：
  - `host.language()` + `host.t(text)` 随宿主语言即时切换，且对菜单项和配置标签自动翻译；细粒度可选钩子 `suggest`、`renamePlaylist`、`movePlaylistTrack` 未导出时自动隐藏入口。
- **适配 WeiloX Android/QuickJS 架构的具体落地方案**：
  1. 坚持单文件 `.js` 零构建形态，允许插件在 `module.exports.i18n` 内联字典（`{ "zh-CN": { ... }, "en": { ... } }`），并在沙箱注入 `env.language`（`"zh-CN"` / `"en"`）与 `env.t(text)`，宿主同步翻译 `userVariables` 的 `name`/`hint`/`options[].label` 与认证提示。
  2. 按需在 `MusicFreePluginAdapter` 与 `SourceCapabilities` 补充三个高通用度可选钩子：`getSearchSuggestions(query)`、`renamePlaylist(sheetItem, newTitle)`、`reorderPlaylistTracks(sheetItem, fromIndex, toIndex)`，无痛融入现有搜索页与自建歌单详情页。
- **涉及模块与工作量估算**：
  - `:core:source`、`:core:plugin-runtime`、`:app`（搜索建议下拉与歌单编辑菜单门控）。
  - **工作量**：**3–5 人日**。

### 3.1 推荐实施节奏总览

| 阶段 | 包含项 | 预估周期 | 里程碑交付价值 |
| :--- | :--- | :---: | :--- |
| **第一阶段（P0）** | P0-1 强制网络白名单与增权复核 + P0-2 `requestHeaders` 与 `{size}` 缩放 + P0-3 类型化配置控件与 `SETUP_REQUIRED` | 1–1.5 周 | 补齐安全最后一公里、解决防盗链封面/流量浪费、大幅提升插件配置易用性 |
| **第二阶段（P1）** | P1-1 加密 `env.storage` 与字节码缓存 + P1-2 `fetch`/`AbortController` 与结构化逐字歌词 + P1-3 `minHostVersion` 与 SDK/校验任务 | 1.5–2 周 | 显著降低沙箱冷启动延迟与新插件编写门槛，形成可回归测试的现代 JS 插件宿主 |
| **第三阶段（P2）** | P2-1 节流更新检测与 Deep Link 预览 + P2-2 内联 i18n 与搜索联想/歌单编辑补全 | 1–1.5 周 | 闭环用户更新与双语体验，完善曲库交互细节 |

---

## §4 若未来决定做轻量适配层（可选边界说明）

如前所述，当前**不建议**为 `mygo-music` 投入直接兼容层；但若未来确实出现“社区存在一批纯 JS、无原生子进程的轻量独立音源（如自建个人归档、开放播单、无认证公开流）且确有引入诉求”的场景，可在完成上述 P0/P1 基建（尤其是 `env.storage`、`fetch`、网络白名单、`requestHeaders`、结构化逐字歌词）之后，**仅以极小成本在可控边界内尝试实验性子集适配**。

### 4.1 允许低成本桥接的最小子集（"Pure-JS Stream Profile"）

仅当目标插件**同时满足以下全部前提**时，才允许进入适配层，导入预检若命中任何禁用项则直接拒绝并清晰说明原因：

1. **包形态约束**：单 `.zip` 包内含根 `plugin.json` 与单个已构建好的 `.js` 入口（非原始 `.ts`、无多文件相对 `import`、无平台二进制目录、总解压体积 ≤ `4 MiB`、严禁符号链接与路径穿越）。
2. **执行与播放模式约束**：`"playback": "stream"` 且 `permissions.process` 为空；无 `host.spawn`、`host.waitForRedirect`、`host.webSignIn`、`host.signInPrompt` 调用。
3. **桥接映射范围**：
   - **运行时垫片**：使用 QuickJS ESM 模块评估（`evaluate(..., asModule = true)`）导出命名函数；将 `host.storage` 映射至 P1-1 的加密 `env.storage`，将 `host.setting` 映射至 `PluginUserVariablesStore`，将 `host.crypto.{md5, aesEcbEncrypt}` 映射至既有 `PluginCryptoBridge`（JCA），将 `fetch` 映射至 P1-2 的 `fetch` 垫片，将 `permissions.network` 与 `requestHeaders` 直接接入 P0-1 / P0-2 宿主机制。
   - **能力与 Schema 映射**：仅映射核心音乐曲库子集——`search({query, kind, offset})`（以固定页宽将 WeiloX 1-based `page` 换算为 `offset`）、`home()`（首节 `tracks` 映射官方日推、其余 `playlists`/`albums` 映射主页货架）、`album`、`artist`、`playlists`、`playlist`、`liked`、`savedAlbums`、`recent`、`like`、`saveAlbum`/`followArtist`/`savePlaylist`、`createPlaylist`/`deletePlaylist`/`addToPlaylist`/`removeFromPlaylist`、`stream({id, quality})`（将 `HI_RES`/`LOSSLESS` 统一传 `"lossless"`）与 `lyrics({id})`（直通 P1-2 结构化逐字歌词）。
   - **配置驱动认证**：仅支持通过 `settings`（API Key / Server URL / Token）认证的无阻塞插件，不桥接交互式 `signIn()`。

> [!WARNING]
> **现实覆盖率预期**：按本文 §1.1 的 Top 20 生态实证，上述严格子集即便投入 2–3 周实现，**对现有热门 `mygo-music` 插件的免改可用率仍不足 10%–15%**（76.5% 依赖长阻塞 `host.signInPrompt`、42.1% 依赖桌面 `host.spawn`、23.5% 依赖阻塞式 `host.webSignIn`）。因此该适配层仅具备小众纯流插件实验价值，**不应被视为替代 MusicFree / LX 生态的主力方案**。

### 4.2 坚决不碰的红线边界（Hard Non-Goals）

无论未来是否评估轻量适配层，以下 6 条架构与合规红线**绝对不可突破**：

1. **坚决不引入 `host.spawn` / `permissions.process` / 下载执行本地二进制**：直接违反 Android SELinux W^X 限制与 `isolatedProcess` 隔离根基，且带来高危恶意代码执行与供应链风险。
2. **坚决不支持 `playback: "remote"` 外部进程遥控播放**：会绕过 WeiloX 的 Media3 ExoPlayer 管线、DSP/EQ、USB-DAC 位精准输出、跨源 `SimpleCache` 与 Android 媒体会话控制。
3. **坚决不引入 5 分钟阻塞 `signIn()` 协程、双向 UI 回调或 `127.0.0.1` 回环监听**：会破坏 `:source_sandbox` 的 20 秒总看门狗，在 Android 切后台扫码与低内存回收场景下极不稳定；所有交互式登录必须保持 WeiloX 原生无状态三态认证模型。
4. **坚决不在客户端内嵌 TypeScript 编译器、Node 原生模块或 `node_modules` 解析器**：会显著膨胀 APK 体积（WeiloX Release APK 当前严格控制在 ~16 MB 级别）并劣化沙箱冷启动性能。
5. **坚决不照搬桌面端自由 `navigation` 侧边栏、播客 `shows` 与评论 `comments` 体系**：避免破坏 WeiloX 聚焦高保真听歌体验的极简界面一致性与长期维护成本。
6. **坚决守住净室与开源许可红线**：不复制任何 AGPL 源码实现，不在宿主代码、配置或文档中内置任何指向特定商业流媒体平台的插件仓库索引、接口地址、密钥或平台特例代码。
