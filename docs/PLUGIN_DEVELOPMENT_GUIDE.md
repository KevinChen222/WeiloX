# WeiloX 音源插件开发指南

> [!IMPORTANT]
> **项目定位与净室免责声明**
> - **WeiloX 仅作为纯开源播放器宿主，不内置、不提供、不托管任何第三方平台脚本或音源接口；所有插件均由社区或用户自主开发并按需导入。**
> - 本指南面向社区插件开发者，完整说明 WeiloX `v2.0.33` 隔离插件运行时的契约规范、安全沙箱与网络策略、内置依赖垫片（含 `fetch` / `AbortController` / `env.storage` / `i18n`）、三态账号认证协议与本地校验工具链。
> - **官方净室 SDK**：TypeScript / JSDoc 类型定义见 [`docs/plugin-sdk/weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts)，全能力零网络可运行模板见 [`docs/plugin-sdk/demo-plugin.js`](./plugin-sdk/demo-plugin.js)。
> - 文档中所有域名、端点与示例脚本均采用虚构占位地址（如 `https://api.example.com`），不指向任何真实在线音乐平台。开发者与用户应自行确保所编写或导入的脚本符合适用法律法规与相关服务条款。

---

## 目录

1. [宿主架构与安全沙箱边界](#1-宿主架构与安全沙箱边界)
2. [一级独立音源插件规范（MusicFree `IPluginDefine`）](#2-一级独立音源插件规范musicfree-iplugindefine)
3. [MeiloX 风格三态认证契约（原生 Mochi 登录 UI）](#3-meilox-风格三态认证契约原生-mochi-登录-ui)
4. [高音质流解析增强器规范（LX Music v2.0+ `globalThis.lx`）](#4-高音质流解析增强器规范lx-music-v20-globalthislx)
5. [并发控制与防风控最佳实践（`requestPolicy`、单飞去重与 429 退避）](#5-并发控制与防风控最佳实践requestpolicy单飞去重与-429-退避)
6. [沙箱内置依赖垫片（Shims）与全局对象完整清单](#6-沙箱内置依赖垫片shims与全局对象完整清单)
7. [最小可运行插件模板](#7-最小可运行插件模板)
8. [导入、更新、测试与常见故障排查清单](#8-导入更新测试与常见故障排查清单)

---

## 1. 宿主架构与安全沙箱边界

WeiloX 的插件系统分为纯 JVM 契约层（`:core:source`）与隔离运行宿主层（`:core:plugin-runtime`），所有用户导入的 JavaScript 脚本均运行在系统级隔离进程中，无法直接访问应用主进程内存、数据库、本地文件或系统网络栈。

```mermaid
flowchart LR
    UI["WeiloX UI / Media3 / Lyrics"] --> PM["DefaultPluginManager<br/>(主进程宿主)"]
    PM -->|"AIDL + PFD 管道 (<=12 MiB)"| SB["QuickJsSandboxService<br/>(isolatedProcess :source_sandbox)"]
    SB -->|"IPluginHostBridge"| HTTP["OkHttpPluginHttpProxy<br/>(独立连接池 + 每插件加密 CookieJar)"]
    PM --> SEC["Android Keystore AES-256-GCM<br/>(noBackupFilesDir/weilox_plugins)"]
    PM -->|"惰性解析 URL + Headers"| M3["Media3 / @PluginOkHttpClient<br/>(HTTP 403/410 自动单次刷新)"]
```

### 1.1 运行时配额与看门狗限制

每次插件方法调用都在**全新创建的 QuickJS 运行时实例**中执行，严格受以下硬性边界约束：

| 约束维度 | 默认限额 / 策略 | 超限或违规行为 |
| :--- | :--- | :--- |
| **进程隔离** | Android `isolatedProcess="true"`（独立进程 `:source_sandbox`，`exported="false"`） | 内核级剥离网络、存储与跨应用权限；所有 HTTP 必须经宿主代理 |
| **JS 引擎与字节码缓存** | QuickJS（ES2020+，支持 `async/await`、`Promise`、`BigInt`、`Uint8Array`）；进程内按 SHA-256 缓存 `sandbox_bootstrap.js` 与最多 **8 份**插件源码的预编译字节码（LRU） | 每次调用仍创建独立纯净 VM 执行预编译字节码，**既消除重复词法/语法解析开销，又保证零跨次全局状态泄漏**；需跨调用持久化请使用 `env.storage` |
| **单次 JS 同步执行看门狗** | **3,000 ms（3 秒）**（不含等待宿主 HTTP I/O 或 `setTimeout` 的挂起时间） | 立即取消在途请求、强制 `Process.killProcess` 终止沙箱进程并抛出 `WATCHDOG_SINGLE_CALL_TIMEOUT` |
| **单次调用总墙钟超时** | **20,000 ms（20 秒）**（含多跳串行/并行 HTTP 请求，宿主另附 1.5 秒宽限） | 取消全部在途请求、终止沙箱进程并抛出 `WATCHDOG_TOTAL_TIMEOUT`；下次调用自动重连新沙箱进程 |
| **JS 堆内存上限** | **32 MiB** | 抛出 `JS_OUT_OF_MEMORY` |
| **JS 调用栈上限** | **1 MiB**（运行于独立 2 MiB OS 栈工作线程，防 ART 原生栈溢出） | 抛出标准 `RangeError` / `JS_STACK_OVERFLOW` |
| **IPC 帧体上限** | **12 MiB**（长度前缀 `ParcelFileDescriptor` 管道，规避 1 MiB Binder 限制） | 拒绝超长请求/响应载荷 |
| **本地导入脚本体积** | **2 MiB** | 导入预览前直接拦截提示超限 |
| **切源即时取消** | 通过 `PluginSessionIsolator` 监听活跃音源切换 | 切换至其他音源时立即取消旧插件全部在途 JS 任务与 HTTP 请求 |

### 1.2 宿主网络代理与独立连接池

- **插件脚本 HTTP 代理（`OkHttpPluginHttpProxy`）**：
  - 使用独立 OkHttp 连接池（总并发上限 `32`，单主机上限 `8`，连接保活 3 分钟），**与 Navidrome / OpenSubsonic 的 4 并发预算和 TOFU TLS 指纹钉扎完全隔离**；同时按插件独立执行 `PluginRequestPolicy` 并发信号量（默认 **3 并发**，钳位 `1..8`）、最小发包间隔（`0..5000 ms`）与 HTTP `429` `Retry-After` 冷却退避（上限 `10,000 ms`，详见第 5 节）。
  - **强制网络白名单、逐跳重定向校验与 SSRF 防护（`networkPolicy`）**：仅放行 `http://` 与 `https://` 协议；对**首跳请求及每一跳 `301/302/303/307/308` 重定向目标主机**执行 `HostAllowlistMatcher` 校验（精确主机或 `*.domain`）与 DNS 解析后私网检测，默认拦截回环/私网/链路本地/RFC 6598 CGNAT/保留地址（`127.0.0.0/8`、`::1`、`10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16`、`169.254.0.0/16`、`fc00::/7`、`fe80::/10` 等），除非脚本显式声明 `allowPrivateNetwork: true` 并经用户确认（对公网域名的 TUN Fake-IP `198.18.0.0/15` DNS 解析结果兼容放行，直接访问字面量 IP 仍保持拦截）。跨主机/跨端口或 HTTPS 降级重定向时自动剥离 `Cookie`、`Authorization` 与 `Proxy-Authorization`。
  - 单次请求超时钳位在 **`500 ms – 15,000 ms`**（默认 `10,000 ms`，OkHttp 总 `callTimeout` 额外加 `2,000 ms`）；单次响应体上限 **`8 MiB`**。
  - `Content-Length`、`Host`、`Accept-Encoding` 由 OkHttp 自动安全托管（自动处理 gzip 解压）；未指定 `User-Agent` 时注入标准移动浏览器 UA。
  - **Cookie 自动合并、匿名隔离与域卫生**：每个插件独享独立的 RFC-6265 加密 `CookieJar`；服务端返回的 `Set-Cookie` 自动落盘，同时在响应 `headers['set-cookie']` 以数组返回。
  - **常规请求**：若脚本显式传入非空 `Cookie` 请求头，宿主默认将其与持久化 `CookieJar` 合并（**显式请求头同名字段优先**）；若同时传入 `X-WeiloX-Replace-Cookie: "true"`（发出前由宿主剥离）或设置 `withCredentials: false` / `credentials: "omit"`，则仅发送显式 `Cookie` 头而不合并旧 Cookie。
  - **匿名请求隔离（如扫码接口）**：在 `axios`、`fetch` 或 `lx.request` 中设置 `withCredentials: false` / `credentials: "omit"` 或显式传空 `headers: { Cookie: "" }` 时，宿主置 `sendCookies = false`，**不附带任何 `CookieJar` 中的历史 Cookie**，且默认不将响应 `Set-Cookie` 自动写入 `CookieJar`（可用 `saveResponseCookies: true` / `credentials: "include"` 显式开启），避免过期凭据污染匿名接口。
  - **去重与父域收敛**：`PluginEncryptedCookieJar` 在出站时按 Cookie 名称去重（优先级：`hostOnly` > 更长域名 > 更长路径 > 最新写入时间），导入时自动折叠被父域覆盖的冗余子域记录，杜绝重复发送同名 Cookie。
- **媒体流与封面独立连接池（`@PluginOkHttpClient`）、声明式头注入与 `{size}` 封面模板**：
  - 播放音频流、离线下载与加载封面图均走独立 `@PluginOkHttpClient`（系统标准 TLS，超时 15s / 25s / 30s，原样透传插件返回与声明式匹配的请求头，并在跨主机/跨端口/HTTPS 降级重定向时自动剥离 `Cookie`、`Authorization`、`Proxy-Authorization` 防凭据外泄）。
  - **声明式 `requestHeaders` 与 `{size}` 封面缩放**：插件声明的 `requestHeaders`（按 `hosts` + `kinds: ["image" | "audio"]` 匹配，支持 `{var:<key>}` 与 `{storage:<key>}` 惰性占位符）会自动注入到封面抓取与音频流请求（音频流显式返回的 `headers` 优先级高于声明式默认头）；封面 URL 中的 `{size}` / `%7Bsize%7D` 占位符由宿主按渲染档位自动替换（钳位 `64..4096`，缺省 `640`）。
  - **规范化插件封面缓存（Normalized Plugin Cover Caching）**：针对 `plugin:*` 封面 URL，`CoverArtworkCache` 与 `PluginCoverKeyNormalizer` 会严格隔离不同尺寸档位与原图档（`sizePx == null`），同时对同档位无签名的纯缩放变体归一化命中磁盘缓存；封面占用按 `ServerId` 计入分源缓存明细，支持单源清理而不影响其他音源。

### 1.3 加密存储、SWR 磁盘快照、隐私隔离与 Backup v5 规则

- **本地目录与加密**：所有插件数据位于 `context.noBackupFilesDir/weilox_plugins/`（系统级排除 Android Auto Backup 与云端自动备份）。
  - `registry.json`（**v4**，旧版启动升级时自动静默重检以刷新新能力、网络策略与请求头声明并 100% 保留已加密凭据，同时记录远端更新探测的 `etag` / `lastModified` / `lastUpdateCheckMs` / `availableUpdateVersion`）与 `scripts/<pluginId>.js` 仅存放脚本与公开元数据，**绝不包含任何凭据**。
  - `secrets/<pluginId>/cookies.enc`、`user_variables.enc`、`auth_state.enc` 与 **`kv_storage.enc`**（`env.storage` 加密 KV 存储）均通过 **Android Keystore AES-256-GCM**（随机 IV、128-bit 认证标签）原子落盘加密。
  - **加密 `env.storage` 零额外 IPC 往返与硬配额**：单插件硬限额为**总容量 ≤ `256 KiB`**、**单键 ≤ `64 KiB`**、**最多 `128` 键**（键名 ≤ `256` 字符）；调用前随请求携带只读快照，沙箱内同步读写，调用结束时将脏变更补丁随返回结果一次性原子落盘。**绝不进入 Backup v5**，卸载插件时彻底删除。
- **按 `(pluginId, accountScopeKey)` 隔离的轻量 SWR 磁盘快照（`PluginSnapshotCacheStore`）**：
  - 存放于 `context.cacheDir/plugin_snapshots/<pluginId>/<sha256(loggedIn+accountId)>/`，**严格隔离于 Room 数据库、`noBackupFilesDir` 与 Backup 备份之外**，落盘前自动剥离任何敏感凭据与原始流 URL 字段。
  - 持久化主页货架、官方每日推荐曲目（遵循本地 04:00 跨日边界）、用户歌单、收藏专辑 / 关注艺人 / 喜欢单曲首页、喜欢歌曲 ID 集合，以及最多 24 条去重后的「最近播放的专辑与歌单」。切换回插件源时可首帧即时呈现，同时遵循用户设置的缓存刷新策略在后台静默 SWR 刷新。
  - 按 `(loggedIn, accountId)` 哈希作用域隔离，切换账号或退出登录时自动失效清空；支持在「设置 → 存储与缓存」中查看按音源分组的占用并按当前音源或全部音源清理。
- **可选分项备份（Backup v5）**：WeiloX Backup v5 支持 6 大分类按需勾选导出与恢复。勾选「已安装插件清单」时默认仅包含无敏感信息的元数据清单 `PluginBackupEntry`（`pluginId`、`name`、`srcUrl`、`version`、`enabled`、`attachedEnhancerId`、`kind`）；若用户主动打开嵌套的**默认关闭**选项「包含本地导入的插件脚本文本」（`includeLocalScripts = true`），宿主仅会为无远端直链（`srcUrl` 为空）的本地导入插件额外嵌入脚本源码 `localScriptSource`，以便换机恢复时自动经沙箱预检装回（优先恢复 LX 增强器并还原挂载关系与启用态）。**无论是否勾选本地脚本文本，Cookie、Token、`userVariables` 与登录态均绝不导出**，恢复后需用户重新认证。
- **卸载彻底清理**：卸载插件时会原子删除脚本、加密目录、关联的增强器绑定、Room 存根记录，并通过 `PluginUninstallCleanupListener` 自动清理该 `plugin:<id>` 专属的音频字节缓存、封面缓存、Room 其他缓存与 SWR 快照，不影响其他音乐源。

---

## 2. 一级独立音源插件规范（MusicFree `IPluginDefine`）

WeiloX 兼容 MusicFree 风格的 CommonJS 插件导出格式（支持 `module.exports = { ... }` 或 `module.exports.default = { ... }`）。导入时宿主会在沙箱中静默加载脚本并自动探测导出的元数据、能力方法与认证配置。

### 2.1 顶层元数据字段

| 字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :---: | :--- |
| `platform` | `string` | 是 | 插件显示名称，也是确定性 `pluginId` 的生成依据：规范化 ASCII 长度 ≥ 3 时生成 `mf_<slug>`，否则生成 `mf_<sha256前12位>`，并以 `plugin:<pluginId>` 作为 WeiloX 的 `ServerId`。**重装同名 `platform` 插件会原地覆盖更新并保留已登录凭据与增强器挂载。** |
| `author` | `string` | 否 | 作者名称，展示在导入预览与插件详情页 |
| `version` | `string` | 否 | 版本号（未提供时回退读取 `appVersion`） |
| `description` | `string` | 否 | 插件简介（未提供时回退读取 `hint`） |
| `srcUrl` | `string` | 否 | 远端脚本直链；若提供（或通过 URL 导入），将参与 24 小时节流自动检查更新，并在插件详情页展示「检查更新 / 从 URL 更新脚本」入口 |
| `minHostVersion` | `string` | 否 | 最低兼容 WeiloX 宿主版本（SemVer，如 `"2.0.32"`，兼容别名 `minAppVersion`）；宿主版本不足时安装预检将拒绝并返回明确升级提示（`UNSUPPORTED`） |
| `cacheControl` | `string` | 否 | 仅控制**短时效流 URL 的内存复用策略**（设为 `"no-store"` 表示不跨次复用临时签名 URL，超时或 403/410 即重新解析），**与音频字节磁盘缓存解耦，不再阻止完整曲目进入 `SimpleCache`** |
| `audioByteCachePolicy` | `string` | 否 | 控制**完整非试听音频字节的 Media3 `SimpleCache` 磁盘缓存策略**：`"allow"`（**默认**）或 `"no-store"`（兼容 `"no_store"`）。默认 `"allow"` 时宿主派生 `supportsStreamCache = true`，跨音源切回可 0 网络直击缓存；设为 `"no-store"` 或单曲 `isPreview: true` 时强制绕过 `SimpleCache` |
| `networkPolicy` | `Object` | 否 | 宿主强制执行的出站网络策略（`{ allowedHosts?: string[], allowPrivateNetwork?: boolean }`，详见第 2.7 节） |
| `requestHeaders` | `Array` | 否 | 声明式媒体请求头规则数组（`[{ hosts, kinds: ["image" \| "audio"], headers }]`，支持 `{var:*}` / `{storage:*}` 占位符，详见第 2.7 节） |
| `requestPolicy` | `Object` | 否 | 可选请求频率与能力策略（`maxConcurrentRequests`、`minRequestIntervalMs`、`respectRetryAfter`、`allowPreload`、`allowDownload`，详见第 5 节） |
| `supportedSearchType` | `string[]` | 否 | 声明支持的搜索分类：`"music"`、`"album"`、`"artist"`、`"sheet"`（同时兼容别名 `"song"`/`"track"`、`"singer"`、`"playlist"`）。若未声明但导出了 `search` 方法，默认仅开启 `["music"]` |
| `i18n` | `Object` | 否 | 内联多语言字典（`{ "zh-CN": {...}, "en": {...} }`），供 `env.t(text, params?)` 及导入预检期自动本地化插件描述、变量标签与登录提示（详见第 2.7 节） |
| `userVariables` | `Array` | 否 | 声明类型化原生配置参数表单（`text`/`password`/`boolean`/`select` + `helpUrl`，详见第 3.1 节） |
| `webAuth` | `Object` | 否 | 声明隔离 WebView 网页登录配置（详见第 3.2 节） |
| `qrAuth` | `Object` | 否 | 声明扫码登录轮询配置与钩子（详见第 3.3 节） |

> [!TIP]
> **声明域名透明披露**：导入确认弹窗会自动扫描 `webAuth.loginUrl`、`webAuth.cookieDomains` 以及脚本源码中出现的 `http(s)://` 域名（最多展示 24 个），向用户明确告知该脚本将访问的网络域名。

### 2.2 数据对象标准字段与无损 `sourcePayloadJson` 透传

WeiloX 映射曲目、专辑、艺人、歌单时，除提取以下标准展示字段外，会将插件返回的**完整原始 JSON 对象**自动序列化保存至领域模型与 Room v14 的 `sourcePayloadJson` 列中：

- **上限与裁剪**：单个对象的 `sourcePayloadJson` 上限为 **65,536 字符（64 KiB）**；若超限，宿主会自动剔除长度超过 16 项的嵌套数组，同时完整保留全部标量字段与小型嵌套对象。
- **回调原样还原**：当宿主后续调用 `getMediaSource`、`getLyric`、`getAlbumInfo`、`getMusicSheetInfo`、`getTopListDetail`、`getArtistWorks` 时，会先将 `sourcePayloadJson` 反序列化为完整 JS 对象传回插件，仅对缺失的标准字段补齐默认值。
- **推荐做法**：把后续取流/取歌词/分页所需的私有字段（如 `mediaId`、`hash`、`albumMid`、`lxSource`、`signHint` 等）直接附在返回对象上即可，**不要依赖模块级全局变量暂存**。

各实体标准字段映射规则如下（`|` 表示从左到右依次兼容的别名；图片 URL 若以 `//` 开头会自动补全 `https:`，且目录封面 URL 支持 `{size}` / `%7Bsize%7D` 像素占位符）：

| 实体 | 必填字段 | 常用可选字段与映射规则 |
| :--- | :--- | :--- |
| **曲目 (`MusicItem`)** | `id`, `title \| name` | `artist \| singer`、`artistId`、`artists`（可选数组 `[{ id, name }]`，用于驱动多艺人「前往艺人」选择器）、`album`、`albumId`、`artwork \| coverImg \| picUrl`（支持 `{size}` 模板）、`duration`（**数值 `> 36000` 视为毫秒，否则视为秒并乘以 `1000`**）、`trackNumber`、`year`、`qualities \| qualitys`（可选支持音质列表或映射，供宿主零网络提示可用音质） |
| **专辑 (`AlbumItem`)** | `id`, `title \| name` | `artist \| singer`、`artistId`、`artists`（可选数组 `[{ id, name }]`）、`artwork \| coverImg \| picUrl`（支持 `{size}` 模板）、`date`（取前 4 位年份）或 `year`、`worksNum \| songCount` |
| **艺人 (`ArtistItem`)** | `id`, `name \| title` | `avatar \| artwork \| picUrl`（支持 `{size}` 模板）、`albumNum \| albumCount \| worksNum`（优先读取专辑数 `albumNum`/`albumCount`，无则回退 `worksNum`） |
| **歌单 / 榜单 (`SheetItem`)** | `id`, `title \| name` | `coverImg \| artwork \| picUrl`（支持 `{size}` 模板）、`description \| copywriter`、`artist \| createUserName`（创建者）、`worksNum \| songCount`、`isPrivate`（可选布尔，用于自建歌单可见性） |

### 2.3 基础方法契约清单

导入检查（`INSPECT_PLUGIN`）会自动扫描多达 **34 个**导出方法（以下 14 个基础目录/取流/歌词/认证方法，加上第 2.5、2.6 节的 20 个账号资料库、官方每日推荐、双向写入、搜索联想、歌单重命名/排序与音质查询可选钩子）并派生 `SourceCapabilities`。宿主在 `registry.json` 升级（至 v4）时会对已安装插件静默重检能力，**无需用户重新导入，且 100% 保留已加密凭据与 `env.storage`**。

#### 1) `search(query, page, type)`
- **参数**：`query: string`、`page: number`（从 `1` 开始）、`type: "music" | "album" | "artist" | "sheet"`。
- **返回**：`{ isEnd: boolean, data: Array<Item> }`。

#### 2) `getMediaSource(musicItem, quality, options)`
- **参数**：
  - `musicItem`：含 `sourcePayloadJson` 全部私有字段的曲目对象。
  - `quality`：兼容传统 MusicFree 协议的 4 档字符串键（`"low"` / `"standard"` / `"high"` / `"super"`）。
  - `options`（第 3 参数，可选）：WeiloX 扩展对象 **`{ qualityTier, maxTier }`**，传入宿主 5 档标准键（`"low"` / `"standard"` / `"high"` / `"lossless"` / `"hires"`）。
    - **为什么需要第 3 参数**：传统 MusicFree 仅将无损与 Hi-Res 都映射为 `"super"`；WeiloX 保留第 2 参数为 `"super"` 以 **100% 向后兼容存量脚本**，同时通过 `options.qualityTier` / `options.maxTier` 精准区分 `"hires"` 与 `"lossless"`。推荐写法：`const tier = (options && (options.qualityTier || options.maxTier)) || quality;`。
    - **音质上限语义（Ceiling）与实时切换**：插件音源由设置页与正在播放页「信号路径」顶置液态玻璃菜单双向同步的 **`流媒体 / 插件音质上限`**（`PlaybackSettings.streamingQualityCeiling`，默认 `HI_RES`）驱动。插件应将该档位视为**最高上限**，若目标曲目无该档资源则自动向下回落（如 `hires → lossless → high → standard`）。用户在信号路径或设置中切换上限时，宿主会自动失效该曲短时效流缓存并在当前播放位置无缝重准备起播。

| WeiloX 逻辑档位 (`AudioQualityTier`) | 音质上限展示文案 | 第 2 参 `quality`（MusicFree 兼容） | 第 3 参 `options.qualityTier` / `maxTier` | 对应 LX `type` 键 |
| :--- | :--- | :--- | :--- | :--- |
| `HI_RES` | `高解析度无损 · Hi-Res`（默认） | `"super"` | `"hires"` | `"flac24bit"` |
| `LOSSLESS` | `无损 · FLAC` | `"super"` | `"lossless"` | `"flac"` |
| `HIGH` | `极高 · 320k` | `"high"` | `"high"` | `"320k"` |
| `STANDARD` | `标准 · 128k` | `"standard"` | `"standard"` | `"128k"` |
| `LOW` | `流畅 · 省流` | `"low"` | `"low"` | `"128k"` |

- **返回**：
  ```js
  {
    url: "https://cdn.example.com/audio/track-101.flac?token=...", // 必填，仅支持 http(s):// 或 //...
    headers: {                                                     // 可选，透传至 Media3 与离线下载器
      Referer: "https://api.example.com/",
      "User-Agent": "ExampleClient/1.0"
    },
    isPreview: false,                 // 可选；为 true（试听片段）时宿主强制绕过 SimpleCache 磁盘缓存
    audioByteCachePolicy: "allow",    // 可选；"allow"（默认）允许完整曲目缓存音频字节，"no-store" 禁止落盘
    expiresInSec: 600,                // 可选（别名 expires）；流链接有效秒数，默认 600s
    quality: "hires",           // 可选；实际下发音质键（low/standard/high/super/lossless/hires/128k/320k/flac/flac24bit）
    mimeType: "audio/flac",     // 可选（别名 contentType）
    bitrateBps: 2450000,        // 可选（别名 bitrate / br，或 bitrateKbps 自动乘 1000）；正整数，单位 bps
    sampleRateHz: 96000,        // 可选（别名 sampleRate / sr）；正整数，单位 Hz
    bitDepth: 24                // 可选（别名 bitsPerSample）；正整数，位深
  }
  ```
  - **可选音频遥测字段**：若接口已返回码率、采样率或位深（`bitrateBps` / `sampleRateHz` / `bitDepth`），WeiloX 会将其并入信号路径第 1 阶段遥测（`PlaybackAudioTelemetry`），在 Media3 完成深探前即可展示精准的音源规格与实际下发档位。
- **URL 复用与音频字节缓存解耦、跨源直击与 HTTP 403/410 自动刷新**：
  - **两层独立策略**：
    1. **短时效流 URL 层（`cacheControl` / `ResolvedStreamMedia.cachePolicy`）**：原始流链接**永不写入 Room 数据库或持久化队列**，Media3 仅持有逻辑 URI `amplayer://stream?serverId=plugin:...&songId=...&qualityTier=...`，起播时才惰性调用解析；`StreamResolvingDataSourceFactory` 将内存短时效缓存上限钳位至 **15 分钟**并预留 **10 秒提前过期安全窗**。
    2. **音频字节磁盘缓存层（`audioByteCachePolicy` / `ResolvedStreamMedia.audioByteCachePolicy`）**：默认 `"allow"`，**与 `cacheControl: "no-store"` 完全解耦**。只要曲目满足 `!isPreview && audioByteCachePolicy == "allow" && supportsStreamCache`（且非 `DELEGATED_DRM`），完整曲目字节即按 `audio:<serverId>:<songId>:<profile>:<qualityTier>` 写入跨源共享的 `SimpleCache`。当用户从插件切换至其他音源（如 Subsonic/本地）后再切回该插件并以相同音质上限重播已完整缓存的歌曲时，宿主直接命中 `SimpleCache` 完成 **0 网络、0 `getMediaSource` 调用**瞬时播放。
  - **试听零污染保证**：凡 `isPreview: true` 的试听片段、显式声明 `audioByteCachePolicy: "no-store"` 的插件/单曲或 `DELEGATED_DRM` 流，均强制绕过 `SimpleCache`（0 字节写入），杜绝试听片污染正式曲目缓存。
  - **HTTP 403/410 自动单次刷新**：若音频 CDN 在起播、拖动进度或离线下载期间返回 **HTTP `403` 或 `410`**，宿主会自动清空该曲短时效 URL 缓存并以 `forceRefresh = true` **重新调用一次** `getMediaSource`（或已挂载的 LX 增强器）无缝续播/续传。

#### 3) `getLyric(musicItem)`
- **返回**：`{ lines?, rawYrc?, rawLrc?, translation? }`（兼容别名 `yrc`、`lrc`、`tlyric`）。
- **解析优先级与 120Hz 逐字渲染**：
  - `PluginLyricsProvider` 以 `priority = 15` 接入 `:core:lyrics`（在 OpenSubsonic `10` 之后、本地内嵌 `20` / AMLL `30` / LRCLIB `40` 之前），仅针对 `plugin:*` 曲目触发。
  - **结构化逐字 JSON `lines`（最高优先，零文本往返）**：支持直接返回毫秒级结构化数组，免去手动拼装 YRC 字符串：
    ```js
    {
      lines: [
        {
          startMs: 1000,       // 别名 start / time（毫秒）
          endMs: 4200,         // 别名 end / duration（可省略，默认取末词 endMs）
          text: "Glass light", // 可省略；为空时自动拼接 words[].text
          translation: "琉璃微光", // 可选，别名 tlyric；亦可搭配外层 translation LRC 按 ±600ms 合并
          words: [
            { startMs: 1000, endMs: 1600, text: "Glass " }, // 别名 start/end/duration/word
            { startMs: 1600, endMs: 4200, text: "light" }
          ]
        }
      ]
    }
    ```
    `:core:lyrics` 直接将其映射为 `LyricLine` / `LyricWord` 并自动通过 `LyricsInterludeInjector` 注入间奏点，120Hz 渲染零解析开销。
  - **逐字 YRC（次优先）**：未提供 `lines` 且 `rawYrc` 非空时走逐字 YRC 解析器，严格匹配行格式：
    ```text
    [lineStartMs,lineDurationMs](wordStartMs,wordDurationMs,0)逐(wordStart2,dur2,0)字
    ```
    自动忽略 `{...}` JSON 元信息行，保留末尾空格标志（`isTrailingSpace`），直接驱动 WeiloX 120Hz 零重组逐字渲染与长音节辉光。
  - **ELRC / LRC / TTML 自动识别**：未提供 `lines` 与 `rawYrc` 时，`rawLrc` 交由 `LyricsParserRegistry` 依次支持 TTML、Enhanced LRC（`[mm:ss.xx]<mm:ss.xx>word`，含 `v1:` / `v2:` / `bg:` 多声部前缀）、标准 LRC（含 `[offset:ms]`、多时间戳展开与同时间戳双语合并）、SRT 与纯文本，并由 `LyricsInterludeInjector` 自动注入间奏动画点。
  - **双语翻译毫秒对齐提示**：单独返回 `translation`（标准 LRC 格式）时，宿主会将其按最邻近时间戳合并至主歌词行，**最大匹配容差为 `±600 ms`**。若使用 `lines`（行内未填 `translation`）或 `rawYrc` 搭配外层 `translation`，请确保译文行的时间戳与对应行 `startMs` 偏差在 `600 ms` 以内，且过滤掉纯空行或制作人员信息行，避免错行吸附。

#### 4) 详情、榜单、推荐与链接导入方法

| 方法签名 | 返回格式 | 说明 |
| :--- | :--- | :--- |
| `getAlbumInfo(albumItem, page)` | `{ isEnd?, albumItem?, musicList? \| data? }` | 专辑详情与**全量多页分页曲目（`page = 1, 2, 3...`）**；返回 `albumItem` 可补充完整封面、年份、总曲目数与简介（宿主会合并保留初始 `sourcePayloadJson` 私有字段）。对于多碟或超过单页上限的大专辑，当 `isEnd: false` 且 `musicList` 非空时，宿主会在滚动接近底部自动翻页并支持「加载更多曲目」兜底及播放时有界展开；建议仅在第 1 页缺失时自动推算 `trackNumber`，多页曲目应返回真实 `trackNumber`（或留空交由宿主按行顺排） |
| `getMusicSheetInfo(sheetItem, page)` | `{ isEnd?, sheetItem?, musicList? \| data? }` | 歌单详情与**全量多页分页曲目（`page = 1, 2, 3...`）**；返回 `sheetItem` 可更新歌单描述、封面与真实总曲目数 `worksNum`（宿主会合并保留初始 `sourcePayloadJson` 私有字段）。针对超过 100 首曲目的歌单，当 `isEnd: false` 且 `musicList` 非空时，WeiloX 会在滚动接近底部（提前约 18 首）自动预取下一页，提供 Mochi「加载更多曲目」兜底按钮，并在用户点击「播放 / 随机播放 / 插播 / 随后播放」时按上限（最多 10 页 / 1,000 首）顺序拉取剩余分页以完整入队。**务必准确计算 `isEnd`（末页或空页返回 `isEnd: true`）并避免整页重复返回上一页数据** |
| `getArtistWorks(artistItem, page, type)` | `{ isEnd?, data: Array }` | `type` 为 `"music"` 或 `"album"`，**支持全量多页分页（`page = 1, 2, 3...`）**。打开艺人详情页时宿主先请求第 1 页 `"music"` 与 `"album"`；当返回 `isEnd: false` 且 `data` 非空时，WeiloX 会在滚动接近专辑列表底部自动翻页加载并展示「加载更多专辑」兜底入口，直至 `isEnd: true`（或返回空页）。**务必准确计算 `isEnd` 并避免跨页重复 `id`**，以确保多产艺人的全部专辑完整呈现 |
| `getTopLists()` | `Array<{ title: string, data: SheetItem[] }>` | 排行榜分组列表，每组下为榜单歌单条目 |
| `getTopListDetail(topListItem, page)` | `{ isEnd?, topListItem?, musicList? \| data? }` | 榜单曲目详情（**支持 `page = 1, 2, 3...` 多页分页**）；打开来自 `getTopLists` 的歌单及翻页加载时优先调用此方法，失败时自动回退至 `getMusicSheetInfo`；若单次直接返回全部曲目（如 200 首）请返回 `isEnd: true`，若按每页 100 首分页请准确设置 `isEnd: false/true` |
| `getRecommendSheetTags()` | `{ pinned?: Tag[], data?: Array<{ title: string, data: Tag[] }> }` | 推荐歌单分类目录，`Tag` 结构为 `{ id: string, title: string }` |
| `getRecommendSheetsByTag(tag, page)` | `{ isEnd?, data: SheetItem[] }` | 默认首页加载时 `tag` 为 `{ id: "", title: "默认" }`；若返回空且实现了 `getRecommendSheetTags`，宿主自动回退使用 `pinned[0]` 重试 |
| `importMusicSheet(urlLike)` | `MusicItem[]` 或 `{ id?, title?, coverImg?, sheetItem?, musicList? \| data? }` | 通过分享链接/ID 导入歌单 |
| `importMusicItem(urlLike)` | `MusicItem` | 通过分享链接/ID 导入单曲 |

### 2.4 宿主原生界面映射方式

插件无需编写任何 UI 代码，WeiloX 会将标准数据模型直接映射至现有界面并保持 120Hz 动效与**零 Room 曲库污染**：

- **主页（Listen Now）**：`loadHomeFeed()` 在已登录且支持 `getDailyRecommendPlaylists` 时，优先把最多 6 个官方每日推荐歌单置入顶部大图精选卡片（Hero `1..N` **不添加 `eyebrow = "每日推荐"` 标签**，仅展示干净的歌单名与创作者/副标题；「每日推荐」标签专属于 Slot 0 官方日推）并添加「每日推荐歌单」货架（`id = "plugin_daily_playlists"`）；随后依次补齐去重后的 `getRecommendSheetsByTag`（「推荐歌单」，每组最多 20 项）与 `getTopLists` 各排行榜分组货架。主页「最近播放」统一只展示专辑与歌单卡片（聚合最近播放/打开记录、由 `getUserRecentSongs` 按 `albumId` 去重归并的专辑以及活跃的自建/收藏歌单），不展示散落单曲；所有歌单卡片长按与专辑一致，均弹出悬浮画框预览卡与 Detach 液态玻璃菜单。切回插件源时先从按 `(pluginId, accountScopeKey)` 隔离的 SWR 磁盘快照首帧渲染，并在后台按刷新策略静默更新；若未登录或遇 `AUTH_REQUIRED`，自动平滑回退至公开推荐与榜单。
- **搜索页（Search）**：全程使用纯内存分页状态（`PluginSearchUiState`），按 `supportedSearchType` 呈现「单曲 / 专辑 / 艺人 / 歌单」切换胶囊，滚动到底部自动加载下一页并按 `id` 去重。
- **详情页（Album / Playlist / Artist）**：实时拉取并复用原生沉浸式详情页、共享封面缩放转场与液态玻璃长按菜单；歌单（含榜单）、大专辑与艺人专辑列表均支持多页滚动触底预取、Mochi 加载状态/「加载更多」兜底与返回路由保留已加载页，点击歌单或专辑「播放 / 随机播放」会自动按有界顺序展开剩余分页（最多 10 页 / 1,000 首）完整入队；仅在实际播放、收藏或离线下载时写入轻量按需曲目存根（含 `sourcePayloadJson`），不执行全量曲库同步。

### 2.5 账号资料库与官方每日推荐契约（可选）

若上游服务提供登录后的个人资料库与官方每日推荐，插件只需按需导出以下可选方法即可原生接管 WeiloX 的主页首卡（Slot 0）与资料库全部视图。所有账号数据均驻留在会话级内存状态（`PluginLibraryState`）及按 `(pluginId, accountScopeKey)` 隔离的轻量 SWR 磁盘快照（`cacheDir/plugin_snapshots/`，切回音源首帧水合、后台静默更新，登出/卸载即清）中，**绝不写入 Room 目录表或 Backup 备份**；账号登录/退出或刷新凭据（`PluginManager.authRevision` 递增）时自动刷新。

| 方法签名 | 参数 | 返回格式与兼容别名 | 派生能力标志 (`SourceCapabilities`) |
| :--- | :--- | :--- | :--- |
| `getUserPlaylists(page)` | `page: number`（1 起） | **推荐分组格式**：`{ isEnd?, likedPlaylist?: SheetItem, created?: SheetItem[], subscribed?: SheetItem[] }`（兼容 `liked` 别名）<br/>**也兼容扁平格式**：`SheetItem[]` 或 `{ isEnd?, data: SheetItem[] }`，单项可带 `isLiked: true` / `group: "liked" \| "liked_songs"`、`subscribed \| isSubscribed: true` / `isCreated: false` / `group: "subscribed"` | `supportsUserPlaylists` |
| `getUserLikedSongs(page)` | `page: number`（1 起） | `{ isEnd?, data \| musicList \| items: MusicItem[] }` 或 `MusicItem[]`（映射后自动标记 `isStarred = true`） | `supportsUserLikedSongs` |
| `getUserLikedSongIds()` | 无 | `string[]` 或 `{ ids \| data: string[] }`（轻量 ID 集合，用于全应用歌曲行与播放页即时红心叠加） | `supportsUserLikedSongs` |
| `getUserSavedAlbums(page)` | `page: number`（1 起） | `{ isEnd?, data \| musicList \| items: AlbumItem[] }` 或 `AlbumItem[]` | `supportsUserSavedAlbums` |
| `getUserFollowedArtists(page)` | `page: number`（1 起） | `{ isEnd?, data \| musicList \| items: ArtistItem[] }` 或 `ArtistItem[]` | `supportsUserFollowedArtists` |
| `getUserRecentSongs(limit)` | `limit: number`（宿主钳位 `1..500`） | `MusicItem[]` 或 `{ data \| list \| songs: MusicItem[] }` | `supportsUserRecentSongs` |
| `getDailyRecommendSongs()` | 无 | `MusicItem[]` 或 `{ title?, subtitle?, dateLabel?, reasonBySongId?: Record<string, string>, data \| songs \| musicList: MusicItem[] }`；每首 `MusicItem` 亦可附带 `recommendReason`（或 `reason`） | `supportsDailyRecommendSongs` |
| `getDailyRecommendPlaylists()` | 无 | `SheetItem[]` 或 `{ data \| playlists: SheetItem[] }` | `supportsDailyRecommendPlaylists` |
| `getPersonalFm()` | 无 | `MusicItem[]` 或 `{ data \| songs: MusicItem[] }` | `supportsPersonalFm` |

#### WeiloX 原生界面 1:1 复用规则

- **主页 Slot 0 官方每日推荐**：当 `supportsDailyRecommendSongs` 为真且用户已登录时，主页首位自动挂载原生 `DailyRecommendationsHeroCard`（全主页唯一带「每日推荐」标签的 Hero 卡片）；点击直接复用采用统一双色自适应液态玻璃顶栏的 `DailyRecommendationsScreen`（展示曲目列表、全部播放/随机播放、上下文菜单与逐曲 `reasonBySongId` / `recommendReason` 推荐理由），完全不依赖本地 Room `DailyRecommendationStore`。未登录或不支持时自动隐藏。
- **主页「最近播放」与「每日推荐歌单」**：主页「最近播放」横向轮播仅渲染专辑与歌单卡片——优先展示最近播放/打开记录（按 `(pluginId, accountScopeKey)` 持久化最多 24 项），记录稀疏时自动由 `getUserRecentSongs` 去重归并有效封面的专辑并补齐活跃自建/收藏歌单；`getDailyRecommendPlaylists` 自动前置到主页 Hero（`1..N`，不附带「每日推荐」角标）与「每日推荐歌单」货架，且所有歌单卡片均支持长按弹出悬浮画框封面预览与 Detach 液态玻璃菜单。
- **资料库根页（Library Root）**：在插件源下自动隐藏仅属于 Subsonic/本地的「流派」与「音乐文件夹」，按真实账号数量展示「播放列表 / 专辑 / 艺人 / 单曲 / 收藏 / 已下载」；底部双列网格直接复用 `LibraryGridAlbumCard` 展示「收藏专辑」。若插件支持登录但当前为游客态，仅渲染一张紧凑 Mochi 登录提示卡，一键唤起 `PluginAuthSheet`。
- **资料库各子页与分页**：
  - **播放列表**：原生分为 3 段——置顶 `我喜欢的音乐`（当 `likedPlaylist` 存在）、**`自建歌单`**（当 `supportsPlaylistEditTracks` 为真时自动标记 `isReadOnly = false`，并在 `getMusicSheetInfo` 刷新时保留可编辑状态；`supportsPlaylistCreate` 为真时显示顶栏 `+` 新建按钮）与 **`收藏歌单`**。
  - **专辑 / 艺人 / 单曲 / 收藏**：分别复用原生 2 列专辑网格、圆形头像 + A–Z 索引条艺人列表、带播放/随机键的喜欢单曲页与三段「收藏」页，均支持滚动触底自动翻页。

### 2.6 双向收藏、歌单编辑可选钩子与标准错误码

插件可按上游接口能力按需实现以下写入与音质查询钩子；WeiloX 严格按对应 `SourceCapabilities` 门控菜单项与交互入口，并对乐观更新失败自动回滚且弹出提示。

| 方法签名 | 参数 | 返回格式与判定规则 | 派生能力标志 |
| :--- | :--- | :--- | :--- |
| `setSongLiked(musicItem, liked)` | `(MusicItem, boolean)` | `boolean` 或 `{ ok?: boolean, liked?: boolean, message?: string }`；`ok === false` 视为失败并回滚红心 | `supportsSongLikeMutation` |
| `checkCollectionSaved(type, item)` | `("sheet" \| "album" \| "artist", { id })` | `boolean` 或 `{ saved \| isSub \| followed \| subscribed: boolean }`；打开专辑/艺人/歌单详情页时按需校验收藏状态 | 配合 `setCollectionSaved` 使用 |
| `setCollectionSaved(type, item, saved)` | `("sheet" \| "album" \| "artist", { id }, boolean)` | `boolean` 或 `{ ok?: boolean, saved?: boolean, message?: string }`；对应详情页收藏/关注/订阅开关及长按取消收藏 | `supportsCollectionSaveMutation` |
| `createPlaylist(options)` | `{ title: string, description?: string, isPrivate: boolean }` | `SheetItem` 或 `{ ok?: boolean, playlist \| sheetItem: SheetItem, message?: string }` | `supportsPlaylistCreate` |
| `deletePlaylist(sheetItem)` | `SheetItem`（含 `sourcePayloadJson`） | `boolean` 或 `{ ok?: boolean, message?: string }`；返回 `false` 或 `ok === false` 视为失败 | `supportsPlaylistDelete` |
| `addSongsToPlaylist(sheetItem, musicItems)` | `(SheetItem, MusicItem[])` | `boolean` 或 `{ ok?: boolean, message?: string }`；对应「添加到歌单」在线歌单写入 | `supportsPlaylistEditTracks` |
| `removeSongsFromPlaylist(sheetItem, musicItems)` | `(SheetItem, MusicItem[])` | `boolean` 或 `{ ok?: boolean, message?: string }`；对应自建歌单详情页曲目菜单「从歌单移除」 | `supportsPlaylistEditTracks` |
| `renamePlaylist(sheetItem, newTitle)` | `(SheetItem, string)` | `boolean`、`SheetItem` 或 `{ ok?: boolean, playlist \| sheetItem?: SheetItem, message?: string }`；对应自建歌单详情页「重命名歌单」 | `supportsPlaylistRename` |
| `reorderPlaylistTracks(sheetItem, fromIndex, toIndex)` | `(SheetItem, number, number)` | `boolean` 或 `{ ok?: boolean, message?: string }`（0-based 索引）；对应自建歌单曲目顺序调整 | `supportsPlaylistReorder` |
| `getSearchSuggestions(query)` | `string` | `string[]` 或 `{ data \| suggestions \| items: Array<string \| { keyword \| text \| title \| name }> }`（最多取 20 条去重）；驱动搜索页输入期防抖联想建议 | `supportsSearchSuggestions` |
| `getAvailableQualities(musicItem)` | `MusicItem` | `string[]`（如 `["hires","lossless","high","standard"]`）、`{ qualities \| data: string[] }` 或键值对象 `{ hires: {...}, lossless: {...} }`；未导出或返回空时，宿主自动零网络读取 `musicItem.qualities` / `musicItem.qualitys` | `supportsQualityCatalog` |

#### 标准结构化错误码（`PluginErrorCode`）

在任何插件方法中遇到登录过期、未登录、缺少必填配置、限流或资源不可用等场景时，推荐抛出带 `code` 字符串属性的 `Error` 或普通对象，宿主沙箱会将其结构化映射为 `PluginSourceException(code, message)`，便于 UI 展示精准引导操作而非原始堆栈文本：

```js
function createPluginError(code, message) {
  const err = new Error(message || code);
  err.code = code;
  return err;
}

// 示例：上游返回未登录、会话过期或缺少必填参数
if (data.code === 401) {
  throw createPluginError("AUTH_EXPIRED", "登录态已过期，请重新登录");
}
if (!env.getUserVariables().apiToken) {
  throw createPluginError("SETUP_REQUIRED", "请先在插件参数中填写 API Token");
}
```

| 标准 `code`（大小写不敏感，`-` 自动归一化为 `_`） | 语义说明与宿主 UI 联动动作 |
| :--- | :--- |
| `"AUTH_REQUIRED"` | 接口需要登录但当前无账号会话；UI 展示「前往登录」主按钮直拉 `PluginAuthSheet` 登录标签 |
| `"AUTH_EXPIRED"` | 既有 Cookie / Token 已失效；UI 展示「前往登录」主按钮引导重新登录并刷新会话 |
| `"SETUP_REQUIRED"` | 插件缺少必填配置参数（兼容别名 `ERR_SETUP`、`SETUP`、`CONFIG_REQUIRED`、`SETTINGS_REQUIRED`）；UI 展示「配置插件参数」按钮直拉 `PluginAuthSheet` 参数标签 |
| `"RATE_LIMITED"` | 触发上游风控或频控（HTTP 429 / 业务限流码） |
| `"UNAVAILABLE"` | 目标资源版权下架、地区不可用或需要更高权限 |
| `"UNSUPPORTED"` | 该插件、账号类型或宿主版本（如不满足 `minHostVersion`）不支持当前操作 |
| `"NETWORK"` | 上游网络不可达、被 `networkPolicy`/SSRF 拦截或连接异常 |
| `"TIMEOUT"` | 上游接口响应超时 |
| `"INVALID_RESPONSE"` | 上游返回了非预期结构、空数据或解包失败 |
| `"SCRIPT_ERROR"` | 插件脚本内部逻辑异常 |

### 2.7 安全网络策略（`networkPolicy`）、声明式请求头（`requestHeaders`）与内联多语言（`i18n`）

#### 1) 强制网络白名单与 SSRF 防护（`networkPolicy`）

```js
networkPolicy: {
  allowedHosts: ["api.example.com", "*.cdn.example.com", "img.example.com"],
  allowPrivateNetwork: false // 默认 false：拦截回环/局域网/链路本地/CGNAT 地址及 DNS 重绑定
}
```

- **逐跳校验**：`OkHttpPluginHttpProxy` 在首跳与每一跳 `301/302/303/307/308` 重定向均按 `HostAllowlistMatcher` 校验目标主机（支持精确主机与 `*.domain` 子域通配；`*.example.com` 仅匹配子域而不匹配 `example.com` 本身或 `evil-example.com`）。未声明 `allowedHosts` 时以旧版公网兼容模式运行，但仍默认强制拦截内网/回环地址（SSRF 防护）。
- **更新增权确认**：通过 URL 更新脚本时，宿主对比前后 `declaredDomains` 与 `networkPolicy`；若新增了域名、将白名单放宽至 `*` 或将 `allowPrivateNetwork` 从 `false` 放宽为 `true`，宿主会暂停静默更新并在确认弹窗高亮展示新增权限，经用户手动确认后再落盘。

#### 2) 声明式媒体请求头（`requestHeaders`）与 `{size}` 封面模板

```js
requestHeaders: [
  {
    hosts: ["img.example.com"],
    kinds: ["image"],
    headers: { Referer: "https://api.example.com/" }
  },
  {
    hosts: ["cdn.example.com", "*.cdn.example.com"],
    kinds: ["audio"],
    headers: {
      Referer: "https://api.example.com/",
      Authorization: "Bearer {var:apiToken}",
      "X-Device-Id": "{storage:deviceId}"
    }
  }
]
```

- **加载期安全校验**：禁止使用裸 `*` 通配主机、禁止设置 `Host`/`Content-Length`/`Transfer-Encoding`/`Connection`/`Upgrade`/`TE`/`Trailer`/`Proxy-Connection` 与包含 CR/LF/NUL 的头值，且规则主机必须落在插件的 `networkPolicy` 或声明域名范围内。
- **动态占位符惰性求值**：支持 `{var:<key>}`（读取加密 `userVariables`）与 `{storage:<key>}`（读取加密 `env.storage`）；占位符为空（如尚未登录）时宿主自动省略该请求头，绝不把凭据拼进 URL；音频流 `getMediaSource` 返回的显式 `headers` 优先级高于声明式规则；跨主机重定向自动剥离 `Cookie`/`Authorization`/`Proxy-Authorization`。
- **`{size}` 封面按需缩放**：在曲目/专辑/艺人/歌单的封面 URL 中嵌入 `{size}` 或 `%7Bsize%7D`（例如 `https://img.example.com/cover.jpg?w={size}&h={size}`），宿主会按渲染档位替换为规范像素值（`64..4096`，缺省 `640`），减少列表缩略图流量与解码内存（注意：登录态 `account.avatarUrl` 由表单直接加载，建议使用具体尺寸如 `240`）。

#### 3) 内联多语言（`i18n` + `env.language` / `env.t`）

```js
i18n: {
  "zh-CN": {
    "plugin.desc": "示例多语言插件",
    "var.region.name": "线路区域",
    "daily.sub": "当前语言：{lang}"
  },
  en: {
    "plugin.desc": "Example multilingual plugin",
    "var.region.name": "Region",
    "daily.sub": "Locale: {lang}"
  }
}
```

- 宿主在导入预检与调用期注入规范化设备语言标签 `env.language`（`"zh-CN"` / `"zh-TW"` / `"en"` 等，支持精确匹配与主语言前缀回退），并自动翻译顶层 `description`/`hint`、`webAuth.hint`、`qrAuth.hint` 及 `userVariables` 的 `name`/`hint`/`options[].label`；脚本运行期可调用 `env.t(text, params?)` 完成动态文案翻译与 `{param}` 插值。

---

## 3. MeiloX 风格三态认证契约（原生 Mochi 登录 UI）

只要插件声明了 `qrAuth`、`webAuth`、`userVariables` 任意一种认证形态（或导出 `getAuthStatus`），WeiloX 会在「插件管理 → 账号与登录」中自动渲染 100% 原生 Mochi Compose 登录表单，按声明动态展示最多三个分段标签：**扫码登录 · 网页登录 · 参数 / 凭据**。

### 3.1 形态一：`userVariables`（类型化原生参数与凭据表单）

```js
userVariables: [
  {
    key: "apiToken",
    name: "API Token",
    hint: "在示例服务设置页生成",
    type: "password",                           // "text" | "password" | "boolean" | "select"
    secret: true,
    helpUrl: "https://docs.example.com/tokens"  // 仅放行 https:// 帮助外链（兼容别名 link）
  },
  {
    key: "region",
    name: "线路区域",
    hint: "选择首选接入节点",
    type: "select",
    options: [
      { value: "global", label: "全球默认" },
      { value: "east", label: "东亚节点" }
    ]
  },
  {
    key: "skipPreview",
    name: "跳过试听片段",
    hint: "开启后不返回受限试听流",
    type: "boolean"
  },
  { key: "cookie", name: "手动 Cookie", hint: "可选，粘贴完整 Cookie 字符串", type: "password", secret: true }
]
```

- **原生 Mochi 类型化渲染**：`PluginAuthSheet` 按 `type` 渲染对应控件——`"password"`（或 `secret: true`）渲染密文输入框，`"boolean"` 渲染 `WeiloMochiSwitch` 开关，`"select"` 渲染 Mochi 液态选项菜单（`options` 为空时优雅回退为文本输入），`"text"` 渲染标准文本输入；提供 `https://` `helpUrl`（别名 `link`）时在字段旁展示安全外链入口。`name`、`hint` 与 `options[].label` 均自动支持内联 `i18n` 翻译。
- **统一字符串持久化**：所有类型底层仍统一加密保存为字符串（`"boolean"` 存 `"true"` / `"false"`），向后 100% 兼容存量脚本；脚本内通过 `env.getUserVariables()` 同步读取浅拷贝。
- **自动联动 CookieJar**：若插件同时声明了 `webAuth.cookieDomains`，用户保存 `userVariables` 时，宿主会自动把 `webAuth.targetCookieVariable`（或键名为 `cookie` / `Cookie` 的变量）以及键名命中 `captureCookies` / `requiredCookies` 的字段一并导入加密 `CookieJar`，随后调用 `getAuthStatus()` 刷新状态。

### 3.2 形态二：`webAuth`（隔离 WebView Cookie 提取）

```js
webAuth: {
  loginUrl: "https://auth.example.com/login",
  userAgent: "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
  cookieDomains: ["example.com"], // 推荐仅填写单一公共父域，避免与子域重复写入导致 Cookie 冲突
  requiredCookies: ["session_id"],
  captureCookies: ["session_id", "csrf_token"],
  targetCookieVariable: "cookie",
  hint: "请在下方登录示例账号，完成后将自动提取登录态。"
}
```

| 字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :---: | :--- |
| `loginUrl` | `string` | 是 | WebView 初始加载的登录页 URL |
| `userAgent` | `string` | 否 | 覆盖 WebView 默认 User-Agent（适合需要桌面/移动特定登录页的场景） |
| `cookieDomains` | `string[]` | 否 | 除当前页与 `loginUrl` 外，额外需要扫描提取 Cookie 的域名列表（自动归并至 `https://<domain>/`） |
| `requiredCookies` | `string[]` | 否 | 全部非空时即判定登录完成并自动触发提取；若留空则检查 `captureCookies` 任一非空（再留空则任一 Cookie 非空） |
| `captureCookies` | `string[]` | 否 | 允许提取的 Cookie 白名单（始终自动包含 `requiredCookies`）；留空表示提取目标域下全部 Cookie |
| `targetCookieVariable` | `string` | 否 | 若配置，宿主会将提取到的 `k1=v1; k2=v2` 合并串同步写入对应的 `userVariables` 键，方便脚本直接经 `env.getUserVariables()` 读取 |
| `hint` | `string` | 否 | 展示在 WebView 顶部的操作提示文案 |

> [!NOTE]
> **WebView 会话隔离保障**：每次打开与关闭 `PluginWebViewAuthPane` 时，宿主都会彻底清空系统 `CookieManager` 与 `WebStorage`、禁用文件/内容协议访问与密码表单保存，并阻断非 `http(s)://` 外部 App 拉起，确保多个插件之间零 Cookie 交叉污染。

### 3.3 形态三：`qrAuth`（原生二维码生成与状态机轮询）

```js
qrAuth: {
  pollIntervalMs: 2000, // 最小生效轮询间隔 1000ms（契约校验 >= 500ms），默认 2000ms
  hint: "请使用示例客户端扫描二维码并确认授权",

  async createQr() {
    // 强烈建议：扫码创建接口务必设置 withCredentials: false 与显式 Cookie: ""，防止旧 Cookie 污染匿名扫码会话
    const { data } = await axios.post(
      "https://api.example.com/v1/auth/qr/create",
      null,
      { withCredentials: false, saveResponseCookies: false, headers: { Cookie: "" } }
    );
    return {
      key: String(data.key),
      qrUrl: String(data.qrUrl),
      expiresInSec: Number(data.expiresInSec || 180) // 可选；提供后 UI 自动展示倒计时进度环
    };
  },

  async pollQr(key) {
    // 轮询同样保持匿名，并从 resp.headers["set-cookie"] 或响应体提取新凭据
    const resp = await axios.get("https://api.example.com/v1/auth/qr/poll", {
      params: { key: key },
      withCredentials: false,
      saveResponseCookies: false,
      headers: { Cookie: "" }
    });
    const data = resp.data || {};
    if (data.state === "scanned") {
      return {
        status: "SCANNED",
        message: "请在客户端确认授权",
        // 可选：SCANNED 状态亦可附带扫码账号昵称/头像（支持 account 对象或顶层 nickname/avatarUrl）
        account: data.user ? { nickname: data.user.nickname, avatarUrl: data.user.avatarUrl } : undefined
      };
    }
    return {
      status: "AUTHORIZED", // "WAITING" | "SCANNED" | "EXPIRED" | "AUTHORIZED" | "ERROR"
      message: "登录成功",
      account: { id: "u_1001", nickname: "Demo User", avatarUrl: "https://cdn.example.com/avatar.png", vipLabel: "PRO" },
      cookies: { session_id: "sess_abc" },         // 可选：键值映射，自动写入加密 CookieJar
      cookieHeader: "session_id=sess_abc; uid=1",  // 可选：原始 Cookie 串，自动解析写入 CookieJar
      cookieDomains: ["example.com"],              // 推荐单一父根域；缺省回退 webAuth.cookieDomains
      userVariables: { apiToken: "tok_xyz" }       // 可选：自动合并写入加密 userVariables
    };
  }
}
```

- **端侧纯本地二维码绘制与单机相册保存**：`qrUrl` 由纯 Kotlin ISO/IEC 18004 编码器（Version 1–15，最大 **520 字节 UTF-8**，规范 **4 模块**静区）直接在设备端绘制，零外部二维码 API；底板内置 **「保存二维码」** 按钮（写入系统相册 `Pictures/WeiloX`），方便单手机用户切至官方客户端从相册扫码。
- **生命周期感知与弱网容错轮询**：当用户切至外部应用扫码导致 WeiloX 退入后台时，`PluginAuthSheet` 会自动暂停轮询，返回前台瞬间立即触发一次补查；对切后台引起的短暂断网/超时，宿主连续容错最多 **5 次**瞬态异常后才切入 `ERROR`，不会一次网络抖动就杀死轮询。
- **`pollQr(key)` 五态流转规则**：

| `status` 值 | UI 表现与宿主动作 |
| :--- | :--- |
| `"WAITING"` | 保持二维码清晰展示与倒计时进度环，继续按 `pollIntervalMs` 轮询 |
| `"SCANNED"` | 二维码叠加半透明遮罩与绿色勾选徽标；若返回了 `account`（或顶层 `nickname`/`avatarUrl`）同步展示扫码者昵称/头像，继续轮询 |
| `"EXPIRED"` | 停止轮询，二维码置暗并叠加「刷新二维码」按钮，点击后重新调用 `createQr()` |
| `"AUTHORIZED"` | 先原子清空旧插件 Cookie（`clearBeforeImport = true`）再导入新 `cookies` / `cookieHeader` / `userVariables`，失效流缓存并递增 `authRevision` 自动刷新主页与资料库。**严格凭据校验**：仅当返回了 `account`、`getAuthStatus()` 返回 `loggedIn: true`，或新写入的凭据满足 `webAuth.requiredCookies` 时才确认成功，否则转为 `ERROR`（`未获取到有效登录凭据，请重试`），杜绝假阳性登录 |
| `"ERROR"` | 停止轮询，二维码置暗并叠加「刷新二维码」按钮与 `message` 错误提示，点击即可重新生成二维码 |

> [!TIP]
> **扫码与 Cookie 域卫生最佳实践（防风控 / 防重复 Cookie）**
> 1. **匿名扫码绝不带旧 Cookie**：`qrAuth.createQr()` 与 `qrAuth.pollQr()` 务必传入 `withCredentials: false` 与 `headers: { Cookie: "" }`（以及 `saveResponseCookies: false`）。若上游在 `803` / 授权响应中先后下发了多条同名 `Set-Cookie`（如先置空再写新值），应跳过空值或 `Max-Age=0` 的清理头并取**最后一条非空有效值**。
> 2. **`cookieDomains` 仅声明单一父根域**：始终写 `["example.com"]` 而非同时列举 `["example.com", "api.example.com", "sub.example.com"]`。虽然宿主 `PluginEncryptedCookieJar` 已内置同域折叠与按名去重保护，但从脚本源头保持单一父域最为干净可靠。

### 3.4 状态校验与退出钩子

- **`getAuthStatus()`**：返回 `{ loggedIn: boolean, account?: { id?, nickname?, avatarUrl?, vipLabel? }, message? }`（兼容 `account.name`、`account.avatar`）。点击登录弹窗「校验状态」或在保存参数/捕获 Cookie 后自动触发。若插件未实现该方法或调用出错，宿主会依据本地 `CookieJar`（匹配 `webAuth.requiredCookies`）与 `userVariables` 自动推断 `loggedIn`。
- **`logout()`**：用户确认退出登录时，宿主先尝试调用插件 `logout()`（容错不阻断），随后强制清空该插件专属加密 `CookieJar`、`userVariables`、持久化账号信息与内存流缓存。

---

## 4. 高音质流解析增强器规范（LX Music v2.0+ `globalThis.lx`）

除一级独立音源外，WeiloX 原生支持导入 **LX Music v2.0+** 格式的自定义流解析脚本作为**高音质解析增强器**，并按需挂载到任意主音源上。

### 4.1 识别规则与头部注释元数据

当脚本**未导出**非空 `module.exports.platform`，且在初始化微任务阶段调用了 `lx.send(lx.EVENT_NAMES.inited, ...)` 或注册了 `lx.on(lx.EVENT_NAMES.request, ...)` 时，宿主自动识别其为 `LX_ENHANCER`（`pluginId` 前缀为 `lx_`）。

宿主会从脚本前 4096 字符的 JSDoc 注释块中解析以下元数据并同步暴露给 `lx.currentScriptInfo`：

```js
/**
 * @name Example High-Res Resolver
 * @description 示例高音质流解析增强器
 * @version 1.0.0
 * @author Community Author
 * @homepage https://example.com/resolver
 * @minHostVersion 2.0.32
 */
```

### 4.2 支持的 `globalThis.lx` API 一览

| API | 说明 |
| :--- | :--- |
| `lx.EVENT_NAMES` | `{ request: 'request', inited: 'inited', updateAlert: 'updateAlert' }` |
| `lx.version` / `lx.env` | 固定为 `'2.0.0'` 与 `'mobile'` |
| `lx.currentScriptInfo` | `{ name, description, version, author, homepage, rawScript }` |
| `lx.on(eventName, handler)` | 注册 `'request'` 异步回调：`async ({ source, action, info }) => ...` |
| `lx.send(eventName, data)` | 上报 `'inited'` 声明支持的源键、音质列表与可选策略：`{ minHostVersion?, audioByteCachePolicy?: 'allow' \| 'no-store', networkPolicy?, requestHeaders?, sources: { [sourceKey]: { name, type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac', 'flac24bit'] } } }` |
| `lx.request(url, options, callback)` | 走宿主 OkHttp 代理发起请求；支持 `method`、`headers`、`form`、`body`、`timeout`、`follow_max: 0`；回调为 `(err, resp, body)`（`resp` 含 `statusCode`、`statusMessage`、`headers`、`body`、`raw`）；返回值是取消函数 `cancel()` |
| `lx.utils.buffer` | `from(input, enc)`、`bufToString(buf, enc)` |
| `lx.utils.crypto` | `aesEncrypt(buf, mode, key, iv)`（默认 `aes-128-cbc`/PKCS7）、`rsaEncrypt(buf, pemKey)`（支持 X.509 与 PKCS#1 PEM 公钥，默认无填充大数模幂）、`randomBytes(size)`、`md5(str)` |
| `lx.utils.zlib` | `inflate(buf)` / `deflate(buf)`（均返回 `Promise<Buffer>`；`inflate` 自动兼容 zlib / raw deflate / gzip，解压上限 **8 MiB**） |

### 4.3 挂载机制、参数透传与优雅降级

1. **挂载入口**：导入增强器后，在目标主音源的「插件管理 → 高音质流解析增强器」中勾选挂载。
2. **源键匹配（`source`）**：优先读取主音源曲目 `sourcePayloadJson` 中的 `lxSource` 或 `source`（小写匹配增强器 `sources` 键集合）；未命中时回退至增强器声明的首个非 `"local"` 源键（或 `"local"`）。
3. **音质自动向下兼容**：若请求的 `type`（`128k` / `320k` / `flac` / `flac24bit`）不在增强器该源键的 `qualitys` 中，宿主自动沿 `flac24bit → flac → 320k → 128k` 向下回落至首个受支持档位。
4. **`action: "musicUrl"` 传入载荷与返回格式**：
   - `info.musicInfo` 包含：`id`、`songmid`（取 payload `songmid`/`mid`/`bvid` 或回退 `song.id`）、`hash`、`strMediaMid`、`name`、`singer`、`albumName`、`albumId`、`interval`（`mm:ss`）、`source` 以及 `meta: { songId, albumName, picUrl?, rawPayload? }`。
   - 返回值可为纯 URL 字符串，或对象 `{ url, headers?, type?, quality?, expiresInSec?, isPreview?, audioByteCachePolicy?, mimeType?, bitrateBps?, sampleRateHz?, bitDepth? }`（短时效 URL 默认有效 10 分钟且默认不跨次复用 `cachePolicy = NO_STORE`；音频字节缓存 `audioByteCachePolicy` 默认 `"allow"`，非试听完整曲目可写入 `SimpleCache` 供跨源直击复用，设为 `"no-store"` 或 `isPreview: true` 时强制绕过；支持与主音源一致的音频遥测字段及别名）。
5. **可选歌词回退（`action: "lyric"`）**：主音源未导出 `getLyric` 或返回为空时，宿主会尝试调用挂载增强器的 `action: "lyric"`，读取 `{ lines?, lyric | rawLrc, tlyric | translation, lxlyric | rawYrc }`（同样支持结构化逐字歌词 `lines`）。
6. **无感降级**：若增强器抛出异常、返回空值、被停用或卸载，宿主自动回退至主音源自身的 `getMediaSource`，不影响正常播放。

---

## 5. 并发控制与防风控最佳实践（`requestPolicy`、单飞去重与 429 退避）

为了防止高频并发请求触发上游接口限流或风控拦截，WeiloX 在宿主层内置了一套**默认生效、对插件透明且支持声明式调优**的限频保护体系（契约见 `:core:source` `PluginRequestPolicy`）。

### 5.1 宿主默认内置的三重防护

即使插件脚本未声明任何流控配置，宿主也会自动执行以下三项保护：

1. **按插件保守并发闸门（默认 `3` 并发）**：`OkHttpPluginHttpProxy` 为每个 `pluginId` 维护独立的并发信号量，默认上限为 **`3`**，所有超出上限的出站请求自动排队，避免主页多货架、封面或并发详情瞬间打爆上游接口。
2. **宿主级单飞去重（Single-Flight Deduplication）**：`DefaultPluginManager` 对同一 `(pluginId, songId, qualityTier)` 的并发 `resolveStream` 以及同一 `(pluginId, songId)` 的并发 `fetchRawLyrics` 请求自动复用在途 `Deferred`——快速连点切歌、预加载与起播重叠、或歌词面板与后台预取同时触发时，仅实际执行一次沙箱调用与网络请求。
3. **HTTP `429 Too Many Requests` `Retry-After` 自动冷却**：当上游返回 HTTP `429` 且启用了 `respectRetryAfter`（默认开启）时，宿主自动解析响应头中的 `Retry-After`（支持秒数或 HTTP-date，并安全钳位至最高 **`10,000 ms`**），让同一插件后续出站请求先等待冷却窗口结束再发出，避免在触发限流后继续高频撞墙。

### 5.2 插件可选 `module.exports.requestPolicy` 声明

若目标上游有更严格的频率限制，插件可在 `module.exports` 中声明可选的 `requestPolicy` 对象；宿主始终会对数值字段执行硬范围钳位，防止异常脚本破坏稳定性或饿死连接池：

```js
module.exports = {
  platform: "Example Music",
  requestPolicy: {
    maxConcurrentRequests: 3,   // 宿主硬钳位：1..8，默认 3
    minRequestIntervalMs: 120,  // 宿主硬钳位：0..5000 ms，默认 0
    respectRetryAfter: true,    // 默认 true（冷却上限 10,000 ms）
    allowPreload: false,        // 可选 boolean：覆写 supportsPreload，关闭下一曲提前预热
    allowDownload: true         // 可选 boolean：覆写 supportsDownload，控制是否允许离线下载
  },
  // ...
};
```

| 字段 | 类型 | 默认值 | 宿主钳位 / 生效规则 |
| :--- | :--- | :--- | :--- |
| `maxConcurrentRequests` | `number` | `3` | 钳位至 **`1..8`**；驱动 `OkHttpPluginHttpProxy` 按插件独立并发信号量 |
| `minRequestIntervalMs` | `number` | `0` | 钳位至 **`0..5000` ms**；强制同一插件相邻出站请求的最小间隔节流 |
| `respectRetryAfter` | `boolean` | `true` | 为 `true` 时遵循 HTTP `429` 的 `Retry-After` 冷却窗（安全上限 `10,000 ms`） |
| `allowPreload` | `boolean \| null` | `null`（跟随能力默认） | 显式设为 `false` 时关闭队列下一曲前 15 秒流预热，减少非必要取流请求 |
| `allowDownload` | `boolean \| null` | `null`（跟随能力默认） | 显式设为 `false` 时向 UI 与下载器声明该音源不提供离线下载 |

> [!TIP]
> 导入预览确认弹窗会在插件声明自定义 `requestPolicy` 时（即不同于宿主默认值时）以简洁摘要展示策略（例如 `并发 ≤ 3 · 间隔 120ms`），方便用户一眼了解该脚本的请求节奏。

### 5.3 插件侧防风控编写建议

- **按接口敏感度设置温和节流**：对于对突发流量敏感的上游，建议设置 `maxConcurrentRequests: 2` 或 `3`、`minRequestIntervalMs: 120`~`300`、`respectRetryAfter: true`；若上游对单账号短时间连续取流较敏感，可进一步设置 `allowPreload: false` 避免后台提前解析下一曲流链接。
- **杜绝脚本内「风暴式」批量展开**：不要在 `search` 或 `getMusicSheetInfo` 内用 `Promise.all` 对几十首曲目逐首补查详情或提前调用 `getMediaSource`；列表阶段仅返回基础元数据与私有 ID（经 `sourcePayloadJson` 透传），流与歌词一律交由宿主在真正播放时惰性触发。
- **准确返回 `expiresInSec` 配合短时效缓存**：在 `getMediaSource` 中填写贴合实际的 `expiresInSec`，让拖动进度或短时间内重复播放直接复用宿主短时效缓存；仅在真实遇到 HTTP `403`/`410` 时再依赖宿主自动单次 `forceRefresh = true` 重解析。
- **优先使用宿主加密 `CookieJar` 维持稳定会话**：通过 `webAuth` / `qrAuth` 或 `Set-Cookie` 维持稳定登录态与设备指纹 Cookie，避免每次请求都以匿名冷会话触发验证码或拦截。

---

## 6. 沙箱内置依赖垫片（Shims）与全局对象完整清单

`sandbox_bootstrap.js` 在 QuickJS 启动时预注入以下 CommonJS 模块与全局对象。`require()` 会自动剥离 `node:` 前缀。

### 6.1 内置 CommonJS 模块（`require(...)`）

| 模块名（及支持子路径） | 底层实现 | 核心支持 API |
| :--- | :--- | :--- |
| `axios` | 宿主 `OkHttpPluginHttpProxy` | `axios(urlOrCfg, cfg?)`、`request`、`get`/`post`/`put`/`patch`/`delete`/`head`/`options`、`create(defaults)`、`defaults.headers`、`isAxiosError`；支持 `baseURL`、`params`（含 `URLSearchParams`）、`data`（string / JSON / `x-www-form-urlencoded` / `Uint8Array` / `ArrayBuffer`）、`responseType`（`json` / `text` / `arraybuffer`）、`timeout`、`maxRedirects: 0`、`validateStatus`、`signal`（`AbortSignal` 取消在途请求）、**`withCredentials`（`false` 时禁用 CookieJar 注入与落盘）**、**`saveResponseCookies`（显式控制响应 `Set-Cookie` 是否落盘）** 与 `headers["X-WeiloX-Replace-Cookie"]: "true"`（仅发显式 `Cookie` 不合并旧 Cookie，代理发出前自动剥离） |
| `crypto-js` 及 19 个子路径 | 宿主 **Java JCA** 原生桥接 | 完整模块：`MD5`/`SHA1`/`SHA256`/`SHA384`/`SHA512`、`HmacMD5`/`HmacSHA1`/`HmacSHA256`/`HmacSHA384`/`HmacSHA512`、`PBKDF2`（`SHA1`/`SHA256`/`SHA512`，迭代上限 50 万）、`AES.encrypt`/`AES.decrypt`（支持 `CBC`/`ECB`/`CTR`/`CFB`/`OFB`/`GCM` 与 `Pkcs7`/`NoPadding`/`ZeroPadding`/`Iso10126`/`Iso97971`，支持字符串口令 OpenSSL EVP KDF 与 `WordArray` 密钥）、`enc.{Utf8, Hex, Base64, Base64url, Latin1}`、`format.{OpenSSL, Hex}`、`lib.{WordArray, CipherParams}`（含 `WordArray.random`）。<br/>支持精确子路径：`crypto-js/{md5, sha1, sha256, sha512, hmac-md5, hmac-sha1, hmac-sha256, hmac-sha512, aes, enc-utf8, enc-hex, enc-base64, enc-latin1, mode-cbc, mode-ecb, mode-ctr, pad-pkcs7, pad-nopadding, pad-zeropadding}` |
| `cheerio` | 宿主 **Jsoup** DOM 桥接 | `cheerio.load(html)` 返回 `$`（单次会话最多缓存 32 份文档）；支持 `$(selector, context)`、`$.html`、`$.text`、`$.root`，选集方法覆盖 `find`、`children`、`parent`、`closest`、`next`、`prev`、`filter`、`not`、`eq`、`first`、`last`、`slice`、`text`、`html`、`attr`、`data`、`val`、`hasClass`、`is`、`each`、`map`、`toArray`、`get`、`length` 及索引访问 |
| `qs` / `querystring` | 纯 JS 垫片 | `stringify(obj, { encode, delimiter, arrayFormat: 'indices'\|'brackets'\|'repeat'\|'comma', skipNulls, addQueryPrefix, allowDots })`、`parse(str, { delimiter, ignoreQueryPrefix })` |
| `he` | 纯 JS 垫片 | `decode` / `unescape`（常见命名实体 + 十进制/十六进制数字字符引用）、`encode` / `escape` |
| `dayjs` | 纯 JS 垫片 | `dayjs(input)`、`dayjs.unix(sec)`、`dayjs.extend`（空桩）；实例支持 `isValid`、`valueOf`、`unix`、`toDate`、`toISOString`、`year`/`month`/`date`/`day`/`hour`/`minute`/`second`/`millisecond`、`add`/`subtract`/`startOf`/`diff`、`isBefore`/`isAfter`/`isSame`、`format`（含 `YYYY/YY/MMMM/MMM/MM/M/DD/D/dddd/ddd/dd/d/HH/H/hh/h/mm/m/ss/s/SSS/A/a/Z/ZZ` 与 `[字面量]`） |
| `big-integer` | 原生 QuickJS ES2020 `BigInt` | `bigInt(value, base?)`、常量 `zero`/`one`/`minusOne`、`isInstance`；实例支持 `add`/`plus`、`subtract`/`minus`、`multiply`/`times`、`divide`/`over`、`mod`/`remainder`、`pow`、`modPow`、`abs`、`negate`、`shiftLeft`/`shiftRight`、`and`/`or`/`xor`/`not`、`compare`/`equals`/`notEquals`/`greater`/`greaterOrEquals`/`lesser`/`lesserOrEquals`、`isZero`/`isNegative`/`isPositive`/`isEven`/`isOdd`、`toJSNumber`/`valueOf`/`toString(radix)` |
| `buffer` | 暴露全局 `Buffer` | `{ Buffer }` |
| `url` | 暴露全局 `URL` / `URLSearchParams` | `{ URL, URLSearchParams }` |

> [!NOTE]
> **`axios` 与 `lx.request` 的 Cookie 发送与保存优先级**
> - 默认 `withCredentials !== false` 且未显式传空 `Cookie: ""`：`sendCookies = true`、`saveResponseCookies = true`，自动附带并更新该插件加密 `CookieJar`。
> - 传入 `withCredentials: false` 或显式 `headers: { Cookie: "" }`：`sendCookies = false`，请求**绝不携带** `CookieJar` 中的历史 Cookie，且 `saveResponseCookies` 默认跟随为 `false`（响应 `headers['set-cookie']` 数组仍完整返回给 JS；如需让匿名响应落盘可额外传 `saveResponseCookies: true`）。
> - 同时传入非空 `headers.Cookie` 与 `withCredentials: false`（或 `headers["X-WeiloX-Replace-Cookie"] = "true"`）：仅按显式 `Cookie` 头发送，不合并旧 `CookieJar` 内容，适合扫码后用全新凭据做账号验活。

### 6.2 全局对象（Globals）

| 全局标识符 | 支持详情与限制 |
| :--- | :--- |
| `Buffer` | 继承自 `Uint8Array`；支持 `isBuffer`、`from`（`utf8`/`hex`/`base64`/`base64url`/`latin1`/`binary`/`ascii`/ArrayBuffer/TypedArray/Array）、`alloc`、`allocUnsafe`、`concat`、`byteLength`、`toString`、`slice`、`write`、`copy`、`equals` 及 `read/writeUInt16BE/LE`、`read/writeUInt32BE/LE`、`readInt32BE/LE` |
| `URL` / `URLSearchParams` | 完整解析 `protocol`、`username`、`password`、`hostname`、`port`、`host`、`origin`、`pathname`、`search`、`searchParams`、`hash`、`href`（支持相对基准 `base`）；`URLSearchParams` 支持 `append`/`delete`/`get`/`getAll`/`has`/`set`/`forEach`/`entries`/`keys`/`values`/`toString` |
| `atob` / `btoa` | 标准 Latin-1 Base64 编解码 |
| `TextEncoder` / `TextDecoder` | `TextEncoder`（UTF-8）；`TextDecoder` 支持 `utf-8` 及 `latin1` / `iso-8859-1` / `windows-1252` |
| `env` | `env.os`（`'android'`）、`env.language`（规范化设备语言如 `'zh-CN'`/`'zh-TW'`/`'en'`）、`env.getUserVariables()`（返回加密变量浅拷贝）、**`env.storage`**（AES-256-GCM 加密 KV：`get(key)` 缺失返回 `null`、`set(key, jsonVal)` 传 `undefined` 等价删除、`remove(key)`、`keys()`；限额 128 键 / 单键 64 KiB / 总计 256 KiB，随 IPC 零额外往返落盘）、**`env.t(text, params?)`**（按 `module.exports.i18n` 与 `env.language` 翻译并支持 `{param}` 插值） |
| `fetch` / `Headers` / `Response` | 标准轻量 Web Fetch API，复用宿主 `OkHttpPluginHttpProxy`（含 `networkPolicy`/SSRF、流控、429 冷却与加密 `CookieJar`）：`fetch(input, init)` 支持 `method`/`headers`/`body`（string/`URLSearchParams`/`ArrayBuffer`/`TypedArray`）/`credentials`（`'omit'` \| `'include'` \| `'same-origin'`）/`redirect`（`'follow'` \| `'manual'`）/`signal`/`timeout`；`Headers` 支持 `append`/`set`/`get`/`getSetCookie`/`has`/`delete`/`forEach`/迭代；`Response` 支持 `ok`/`status`/`statusText`/`url`/`redirected`/`headers`/`bodyUsed`/`text()`/`json()`/`arrayBuffer()`/`bytes()`/`clone()` |
| `AbortController` / `AbortSignal` | 标准中断信号：`new AbortController()`、`controller.abort(reason?)`、`signal.aborted`/`reason`/`onabort`/`addEventListener`/`removeEventListener`/`throwIfAborted()`、`AbortSignal.abort(reason?)`、`AbortSignal.timeout(ms)`；接入 `fetch` 与 `axios` 的 `signal` 后可立即触发 `__hostHttpCancel` 取消在途 HTTP 请求 |
| `process` | `process.env`（空对象 `{}`）、`process.version`（`'v18.0.0'`）、`process.platform`（`'android'`）、`process.nextTick(fn, ...args)` |
| `setTimeout` / `clearTimeout` | 宿主异步延迟驱动；单次延迟钳位至 **`0 – 5,000 ms`**，单次调用最多 **64 个并发定时器** |
| `console` | `log` / `info` / `warn` / `error` / `debug`（沙箱内最多保留最近 64 条、单条截断 512 字符） |
| `lx` | LX Music v2.0+ 增强器全局命名空间 |

### 6.3 明确禁用 / 不可用的 Node 与浏览器 API

为保证隔离安全与确定性，以下 API **不存在或调用 `require()` 将直接抛错**：
- **文件系统与系统调用**：`fs`、`path`、`os`、`child_process`、`cluster`、`vm`、`worker_threads`
- **底层网络与原生加密模块**：`net`、`tls`、`http`、`https`、`dns`、`dgram`、Node 原生 `crypto`（请改用 `require('crypto-js')` 或 `lx.utils.crypto`）
- **浏览器网络/DOM API**：`XMLHttpRequest`、`WebSocket`、`ReadableStream`、`window`、`document`、`localStorage`（HTTP 请使用全局 `fetch`、`require('axios')` 或 `lx.request`，持久化 KV 请使用 `env.storage`，HTML 解析请使用 `require('cheerio')`）
- **周期定时器**：`setInterval` / `clearInterval`（禁止在单次调用中常驻轮询）

---

## 7. 最小可运行插件模板

> [!TIP]
> **官方净室 SDK 与零网络全能力模板**
> - 类型定义（在 `.js` 顶行添加 `/** @type {import('./weilox-plugin').WeiloXPlugin} */` 即可获得零构建 IDE 补全）：[`docs/plugin-sdk/weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts)
> - 完整 34 钩子零网络可运行示例（可直接导入 WeiloX 或运行 `verifyPluginScript` 校验）：[`docs/plugin-sdk/demo-plugin.js`](./plugin-sdk/demo-plugin.js)

### 7.1 一级独立音源插件模板（CommonJS）

以下完整模板仅使用虚构的 `https://api.example.com` 接口，涵盖 `minHostVersion`、`networkPolicy`、声明式 `requestHeaders`、`{size}` 封面模板、类型化 `userVariables`、内联 `i18n`、`env.storage`、多页 `getArtistWorks` 专辑分页、搜索联想、歌单重命名与排序、第 3 参数 `options.qualityTier`（区分 `hires` 与 `lossless`）流解析与音频遥测、结构化逐字歌词 `lines`、`SETUP_REQUIRED` 与匿名三态认证，可直接作为新插件开发脚手架：

```js
"use strict";

const axios = require("axios");
const CryptoJS = require("crypto-js");

const API_BASE = "https://api.example.com/v1";

function createPluginError(code, message) {
  const err = new Error(message || code);
  err.code = code;
  return err;
}

function createClient(anonymous) {
  const vars = anonymous ? {} : env.getUserVariables();
  const headers = {
    "User-Agent": "ExampleMusicPlugin/2.0",
    Referer: "https://api.example.com/"
  };
  if (anonymous) {
    headers.Cookie = "";
  } else if (vars.apiToken) {
    headers.Authorization = "Bearer " + vars.apiToken;
  }
  return axios.create({
    baseURL: API_BASE,
    timeout: 8000,
    headers: headers,
    withCredentials: !anonymous,
    saveResponseCookies: !anonymous
  });
}

function assertAuthedResponse(resp) {
  if (resp.status === 401 || (resp.data && resp.data.code === 401)) {
    throw createPluginError("AUTH_EXPIRED", "登录已过期，请重新登录");
  }
  if (resp.status === 403 || (resp.data && resp.data.code === 403)) {
    throw createPluginError("AUTH_REQUIRED", "请先登录示例账号");
  }
  if (resp.status === 429) {
    throw createPluginError("RATE_LIMITED", "请求过于频繁，请稍后重试");
  }
  return resp.data || {};
}

function mapTrack(raw) {
  const artists = Array.isArray(raw.artists)
    ? raw.artists.map(function (a) { return { id: String(a.id), name: a.name || "" }; })
    : (raw.artistId ? [{ id: String(raw.artistId), name: raw.artistName || "Unknown Artist" }] : []);
  return {
    id: String(raw.id),
    title: raw.title || "Untitled",
    artist: raw.artistName || artists.map(function (a) { return a.name; }).join(" / ") || "Unknown Artist",
    artistId: raw.artistId ? String(raw.artistId) : (artists[0] ? artists[0].id : undefined),
    artists: artists,
    album: raw.albumTitle || "",
    albumId: raw.albumId ? String(raw.albumId) : undefined,
    artwork: raw.coverUrl || "",
    duration: Number(raw.durationSec || 0),
    qualities: Array.isArray(raw.qualities) ? raw.qualities : undefined,
    recommendReason: raw.recommendReason || undefined,
    // 以下私有字段会自动经 sourcePayloadJson 无损透传给 getMediaSource / getLyric / LX 增强器
    mediaKey: raw.mediaKey || String(raw.id),
    lxSource: "example"
  };
}

function mapSheet(raw) {
  return {
    id: String(raw.id),
    title: raw.title || "Untitled Playlist",
    coverImg: raw.coverUrl || "",
    description: raw.description || raw.copywriter || "",
    artist: raw.creatorName || "",
    worksNum: Number(raw.trackCount || 0),
    isPrivate: Boolean(raw.isPrivate)
  };
}

/** @type {import('./plugin-sdk/weilox-plugin').WeiloXPlugin} */
module.exports = {
  platform: "Example Music",
  author: "Community Developer",
  version: "2.1.0",
  description: "plugin.desc",
  srcUrl: "https://api.example.com/plugins/example-music.js",
  minHostVersion: "2.0.32",
  cacheControl: "no-store",        // 临时签名流 URL 不跨会话复用
  audioByteCachePolicy: "allow",   // 允许完整非试听曲目的音频字节进入 SimpleCache 跨源复用
  networkPolicy: {
    allowedHosts: ["example.com", "api.example.com", "cdn.example.com", "img.example.com", "auth.example.com", "docs.example.com"],
    allowPrivateNetwork: false
  },
  requestHeaders: [
    {
      hosts: ["img.example.com"],
      kinds: ["image"],
      headers: { Referer: "https://api.example.com/" }
    },
    {
      hosts: ["cdn.example.com"],
      kinds: ["audio"],
      headers: {
        Referer: "https://api.example.com/",
        Authorization: "Bearer {var:apiToken}"
      }
    }
  ],
  requestPolicy: {
    maxConcurrentRequests: 3,
    minRequestIntervalMs: 120,
    respectRetryAfter: true
  },
  supportedSearchType: ["music", "album", "artist", "sheet"],
  i18n: {
    "zh-CN": {
      "plugin.desc": "符合 WeiloX v2.0.32 规范的净室示例音源模板",
      "var.token.name": "API Token",
      "var.token.hint": "可选，填入示例服务访问令牌",
      "var.region.name": "线路区域",
      "var.region.global": "全球默认",
      "var.region.east": "东亚节点"
    },
    en: {
      "plugin.desc": "Clean-room example plugin template for WeiloX v2.0.32",
      "var.token.name": "API Token",
      "var.token.hint": "Optional access token for Example Music",
      "var.region.name": "Region",
      "var.region.global": "Global",
      "var.region.east": "East"
    }
  },

  // ==================== 三态认证与类型化参数声明 ====================
  userVariables: [
    {
      key: "apiToken",
      name: "var.token.name",
      hint: "var.token.hint",
      type: "password",
      secret: true,
      helpUrl: "https://docs.example.com/tokens"
    },
    {
      key: "region",
      name: "var.region.name",
      type: "select",
      options: [
        { value: "global", label: "var.region.global" },
        { value: "east", label: "var.region.east" }
      ]
    },
    { key: "skipPreview", name: "跳过试听片段", type: "boolean" },
    { key: "cookie", name: "Cookie", hint: "网页登录或扫码登录后自动同步", type: "password", secret: true }
  ],

  webAuth: {
    loginUrl: "https://auth.example.com/login",
    cookieDomains: ["example.com"],
    requiredCookies: ["example_sid"],
    captureCookies: ["example_sid", "example_uid"],
    targetCookieVariable: "cookie",
    hint: "请在页面中完成示例账号登录，完成后自动提取凭据。"
  },

  qrAuth: {
    pollIntervalMs: 2000,
    hint: "请使用示例 App 扫描二维码（可保存至相册后扫码）",
    async createQr() {
      const client = createClient(true);
      const { data } = await client.post("/auth/qr/create");
      return {
        key: String(data.key),
        qrUrl: String(data.qrUrl),
        expiresInSec: Number(data.expiresInSec || 180)
      };
    },
    async pollQr(key) {
      const client = createClient(true);
      const { data } = await client.get("/auth/qr/poll", { params: { key: key } });
      if (data.state === "authorized") {
        return {
          status: "AUTHORIZED",
          message: "授权成功",
          account: {
            id: String(data.user.id),
            nickname: data.user.nickname,
            avatarUrl: data.user.avatarUrl,
            vipLabel: data.user.tier || undefined
          },
          cookies: { example_sid: data.sessionId },
          cookieDomains: ["example.com"],
          userVariables: data.apiToken ? { apiToken: data.apiToken } : undefined
        };
      }
      if (data.state === "scanned") {
        return {
          status: "SCANNED",
          message: "请在手机端确认",
          account: data.user ? { nickname: data.user.nickname, avatarUrl: data.user.avatarUrl } : undefined
        };
      }
      if (data.state === "expired") return { status: "EXPIRED", message: "二维码已过期" };
      if (data.state === "waiting") return { status: "WAITING" };
      return { status: "ERROR", message: data.message || "扫码登录失败" };
    }
  },

  async getAuthStatus() {
    const client = createClient(false);
    const { data } = await client.get("/auth/profile", {
      validateStatus: function (s) { return s < 500; }
    });
    if (!data || !data.authenticated) {
      return { loggedIn: false, message: "未登录" };
    }
    return {
      loggedIn: true,
      account: {
        id: String(data.user.id),
        nickname: data.user.nickname,
        avatarUrl: data.user.avatarUrl,
        vipLabel: data.user.tier || undefined
      }
    };
  },

  async logout() {
    const client = createClient(false);
    await client.post("/auth/logout").catch(function () {});
  },

  // ==================== 检索与主页货架 ====================
  async search(query, page, type) {
    const client = createClient(false);
    const { data } = await client.get("/search", {
      params: { q: query, page: page, type: type }
    });
    const list = Array.isArray(data.items) ? data.items : [];
    const mapped = list.map(function (item) {
      if (type === "music") return mapTrack(item);
      if (type === "album") {
        return {
          id: String(item.id),
          title: item.title,
          artist: item.artistName || "",
          artistId: item.artistId ? String(item.artistId) : undefined,
          artwork: item.coverUrl || "",
          date: item.releaseDate || "",
          worksNum: Number(item.trackCount || 0)
        };
      }
      if (type === "artist") {
        return {
          id: String(item.id),
          name: item.name,
          avatar: item.avatarUrl || "",
          worksNum: Number(item.albumCount || 0)
        };
      }
      return mapSheet(item);
    });
    return { isEnd: !data.hasMore, data: mapped };
  },

  async getSearchSuggestions(query) {
    const client = createClient(false);
    const { data } = await client.get("/search/suggest", { params: { q: query } });
    return Array.isArray(data.suggestions) ? data.suggestions : [];
  },

  async getRecommendSheetTags() {
    return {
      pinned: [
        { id: "featured", title: "精选" },
        { id: "acoustic", title: "原声" }
      ],
      data: [
        {
          title: "风格",
          data: [
            { id: "pop", title: "流行" },
            { id: "jazz", title: "爵士" }
          ]
        }
      ]
    };
  },

  async getRecommendSheetsByTag(tag, page) {
    const client = createClient(false);
    const { data } = await client.get("/playlists/recommend", {
      params: { tag: (tag && tag.id) || "featured", page: page }
    });
    return {
      isEnd: !data.hasMore,
      data: (data.items || []).map(mapSheet)
    };
  },

  async getTopLists() {
    const client = createClient(false);
    const { data } = await client.get("/charts");
    return (data.groups || []).map(function (g) {
      return {
        title: g.title,
        data: (g.charts || []).map(function (c) {
          return {
            id: String(c.id),
            title: c.title,
            coverImg: c.coverUrl || "",
            description: c.updateText || ""
          };
        })
      };
    });
  },

  async getTopListDetail(topListItem, page) {
    return this.getMusicSheetInfo(topListItem, page);
  },

  // ==================== 账号资料库与官方每日推荐（可选） ====================
  async getUserPlaylists(page) {
    const client = createClient(false);
    const resp = await client.get("/me/playlists", {
      params: { page: page },
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return {
      isEnd: !data.hasMore,
      likedPlaylist: data.likedPlaylist ? mapSheet(data.likedPlaylist) : undefined,
      created: (data.created || []).map(mapSheet),
      subscribed: (data.subscribed || []).map(mapSheet)
    };
  },

  async getUserLikedSongIds() {
    const client = createClient(false);
    const resp = await client.get("/me/likes/ids", {
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return { ids: (data.ids || []).map(String) };
  },

  async getUserLikedSongs(page) {
    const client = createClient(false);
    const resp = await client.get("/me/likes/songs", {
      params: { page: page },
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return { isEnd: !data.hasMore, data: (data.items || []).map(mapTrack) };
  },

  async getUserSavedAlbums(page) {
    const client = createClient(false);
    const resp = await client.get("/me/albums", {
      params: { page: page },
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return {
      isEnd: !data.hasMore,
      data: (data.items || []).map(function (a) {
        return {
          id: String(a.id),
          title: a.title,
          artist: a.artistName || "",
          artistId: a.artistId ? String(a.artistId) : undefined,
          artwork: a.coverUrl || "",
          date: a.releaseDate || "",
          worksNum: Number(a.trackCount || 0)
        };
      })
    };
  },

  async getUserFollowedArtists(page) {
    const client = createClient(false);
    const resp = await client.get("/me/artists", {
      params: { page: page },
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return {
      isEnd: !data.hasMore,
      data: (data.items || []).map(function (a) {
        return {
          id: String(a.id),
          name: a.name,
          avatar: a.avatarUrl || "",
          worksNum: Number(a.albumCount || 0)
        };
      })
    };
  },

  async getUserRecentSongs(limit) {
    const client = createClient(false);
    const resp = await client.get("/me/recent", {
      params: { limit: limit || 50 },
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return { data: (data.items || []).map(mapTrack) };
  },

  async getDailyRecommendSongs() {
    const client = createClient(false);
    const resp = await client.get("/me/daily/songs", {
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return {
      title: data.title || "每日推荐",
      subtitle: data.subtitle || "根据你的示例账号口味每日更新",
      dateLabel: data.dateLabel || undefined,
      data: (data.items || []).map(mapTrack)
    };
  },

  async getDailyRecommendPlaylists() {
    const client = createClient(false);
    const resp = await client.get("/me/daily/playlists", {
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return { data: (data.items || []).map(mapSheet) };
  },

  async getPersonalFm() {
    const client = createClient(false);
    const resp = await client.get("/me/fm", {
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return { data: (data.items || []).map(mapTrack) };
  },

  // ==================== 双向收藏、歌单编辑与可用音质（可选） ====================
  async setSongLiked(musicItem, liked) {
    const client = createClient(false);
    const resp = await client.post("/me/likes/songs", { id: musicItem.id, liked: Boolean(liked) }, {
      validateStatus: function (s) { return s < 500; }
    });
    assertAuthedResponse(resp);
    return { ok: true, liked: Boolean(liked) };
  },

  async checkCollectionSaved(type, item) {
    const client = createClient(false);
    const resp = await client.get("/me/saved/check", {
      params: { type: type, id: item.id },
      validateStatus: function (s) { return s < 500; }
    });
    const data = assertAuthedResponse(resp);
    return { saved: Boolean(data.saved) };
  },

  async setCollectionSaved(type, item, saved) {
    const client = createClient(false);
    const resp = await client.post("/me/saved", { type: type, id: item.id, saved: Boolean(saved) }, {
      validateStatus: function (s) { return s < 500; }
    });
    assertAuthedResponse(resp);
    return { ok: true, saved: Boolean(saved) };
  },

  async createPlaylist(options) {
    const client = createClient(false);
    const resp = await client.post("/me/playlists", {
      title: options.title,
      description: options.description || "",
      isPrivate: Boolean(options.isPrivate)
    }, { validateStatus: function (s) { return s < 500; } });
    const data = assertAuthedResponse(resp);
    return mapSheet(data.playlist || data);
  },

  async deletePlaylist(sheetItem) {
    const client = createClient(false);
    const resp = await client.delete("/me/playlists/" + encodeURIComponent(sheetItem.id), {
      validateStatus: function (s) { return s < 500; }
    });
    assertAuthedResponse(resp);
    return { ok: true };
  },

  async addSongsToPlaylist(sheetItem, musicItems) {
    const client = createClient(false);
    const resp = await client.post("/me/playlists/" + encodeURIComponent(sheetItem.id) + "/tracks", {
      ids: (musicItems || []).map(function (m) { return String(m.id); })
    }, { validateStatus: function (s) { return s < 500; } });
    assertAuthedResponse(resp);
    return { ok: true };
  },

  async removeSongsFromPlaylist(sheetItem, musicItems) {
    const client = createClient(false);
    const resp = await client.delete("/me/playlists/" + encodeURIComponent(sheetItem.id) + "/tracks", {
      data: { ids: (musicItems || []).map(function (m) { return String(m.id); }) },
      validateStatus: function (s) { return s < 500; }
    });
    assertAuthedResponse(resp);
    return { ok: true };
  },

  async renamePlaylist(sheetItem, newTitle) {
    const client = createClient(false);
    const resp = await client.patch("/me/playlists/" + encodeURIComponent(sheetItem.id), {
      title: newTitle
    }, { validateStatus: function (s) { return s < 500; } });
    const data = assertAuthedResponse(resp);
    return { ok: true, playlist: mapSheet(data.playlist || Object.assign({}, sheetItem, { title: newTitle })) };
  },

  async reorderPlaylistTracks(sheetItem, fromIndex, toIndex) {
    const client = createClient(false);
    const resp = await client.post("/me/playlists/" + encodeURIComponent(sheetItem.id) + "/reorder", {
      fromIndex: fromIndex,
      toIndex: toIndex
    }, { validateStatus: function (s) { return s < 500; } });
    assertAuthedResponse(resp);
    return { ok: true };
  },

  async getAvailableQualities(musicItem) {
    if (Array.isArray(musicItem.qualities) && musicItem.qualities.length > 0) {
      return musicItem.qualities;
    }
    return ["hires", "lossless", "high", "standard"];
  },

  // ==================== 详情页 ====================
  async getAlbumInfo(albumItem, page) {
    const safePage = Math.max(1, Number(page) || 1);
    const client = createClient(false);
    const { data } = await client.get("/albums/" + encodeURIComponent(albumItem.id), {
      params: { page: safePage }
    });
    const tracks = (data.tracks || []).map(mapTrack);
    return {
      isEnd: !data.hasMore || tracks.length === 0,
      albumItem: {
        id: String(albumItem.id),
        title: data.title || albumItem.title,
        artist: data.artistName || albumItem.artist,
        artwork: data.coverUrl || albumItem.artwork,
        date: data.releaseDate || albumItem.date,
        worksNum: Number(data.totalTracks) || albumItem.worksNum || tracks.length
      },
      musicList: tracks
    };
  },

  async getMusicSheetInfo(sheetItem, page) {
    const safePage = Math.max(1, Number(page) || 1);
    const client = createClient(false);
    const { data } = await client.get("/playlists/" + encodeURIComponent(sheetItem.id), {
      params: { page: safePage }
    });
    const tracks = (data.tracks || []).map(mapTrack);
    return {
      isEnd: !data.hasMore || tracks.length === 0,
      sheetItem: {
        id: String(sheetItem.id),
        title: data.title || sheetItem.title,
        coverImg: data.coverUrl || sheetItem.coverImg,
        description: data.description || sheetItem.description,
        worksNum: Number(data.totalTracks) || sheetItem.worksNum || tracks.length
      },
      musicList: tracks
    };
  },

  async getArtistWorks(artistItem, page, type) {
    const client = createClient(false);
    const { data } = await client.get("/artists/" + encodeURIComponent(artistItem.id) + "/works", {
      params: { page: page, type: type }
    });
    const list = (data.items || []).map(function (item) {
      return type === "album"
        ? { id: String(item.id), title: item.title, artist: artistItem.name, artwork: item.coverUrl || "" }
        : mapTrack(item);
    });
    return { isEnd: !data.hasMore, data: list };
  },

  // ==================== 音频流（支持第 3 参数音质上限与遥测）与逐字歌词 ====================
  async getMediaSource(musicItem, quality, options) {
    const client = createClient(false);
    // 优先读取 WeiloX 第 3 参数 options.qualityTier（精准区分 hires 与 lossless），回退兼容 MusicFree 第 2 参数
    const requestedTier = (options && (options.qualityTier || options.maxTier)) || quality || "high";
    const ts = String(Math.floor(Date.now() / 1000));
    const sig = CryptoJS.SHA256(musicItem.mediaKey + ":" + requestedTier + ":" + ts).toString(CryptoJS.enc.Hex);
    const { data } = await client.get("/stream/" + encodeURIComponent(musicItem.mediaKey), {
      params: { maxTier: requestedTier, ts: ts, sig: sig }
    });
    if (!data || !data.url) return null;
    return {
      url: data.url,
      headers: { Referer: "https://api.example.com/" },
      quality: data.actualQuality || requestedTier,
      isPreview: !!data.isPreview,
      audioByteCachePolicy: data.isPreview ? "no-store" : "allow",
      expiresInSec: Number(data.ttlSec || 300),
      mimeType: data.mimeType || undefined,
      bitrateBps: Number(data.bitrateBps || 0) || undefined,
      sampleRateHz: Number(data.sampleRateHz || 0) || undefined,
      bitDepth: Number(data.bitDepth || 0) || undefined
    };
  },

  async getLyric(musicItem) {
    const client = createClient(false);
    const { data } = await client.get("/lyrics/" + encodeURIComponent(musicItem.id));
    return {
      // 若存在结构化逐字 JSON lines，宿主以最高优先级零解析开销直连 120Hz 歌词渲染；其次为 rawYrc / rawLrc
      lines: Array.isArray(data.lines) ? data.lines : undefined,
      rawYrc: data.yrc || undefined,
      rawLrc: data.lrc || undefined,
      translation: data.translationLrc || undefined
    };
  }
};
```

### 7.2 LX Music v2.0+ 增强器最小模板

```js
/**
 * @name Example Stream Enhancer
 * @description 适用于示例音源的 LX Music v2.0+ 高音质流解析增强器
 * @version 1.0.0
 * @author Community Developer
 * @homepage https://resolver.example.com/enhancer.js
 * @minHostVersion 2.0.32
 */
"use strict";

const { EVENT_NAMES, on, send, request } = globalThis.lx;

function httpGetJson(url, headers) {
  return new Promise(function (resolve, reject) {
    request(url, { method: "GET", headers: headers, timeout: 8000 }, function (err, resp, body) {
      if (err) return reject(err);
      if (resp.statusCode < 200 || resp.statusCode >= 300) {
        return reject(new Error("HTTP " + resp.statusCode));
      }
      resolve(body);
    });
  });
}

on(EVENT_NAMES.request, async function ({ source, action, info }) {
  if (action !== "musicUrl") {
    throw new Error("Unsupported action: " + action);
  }
  const track = info && info.musicInfo;
  const targetId = (track && (track.songmid || track.id)) || "";
  const data = await httpGetJson(
    "https://resolver.example.com/resolve?source=" +
      encodeURIComponent(source) +
      "&id=" +
      encodeURIComponent(targetId) +
      "&quality=" +
      encodeURIComponent(info.type || "320k"),
    { "User-Agent": "ExampleEnhancer/1.0" }
  );
  if (!data || !data.url) {
    throw new Error("No stream URL available");
  }
  return {
    url: data.url,
    headers: data.headers || {},
    type: data.quality || info.type,
    isPreview: !!data.isPreview,
    audioByteCachePolicy: data.isPreview ? "no-store" : "allow",
    expiresInSec: Number(data.ttlSec || 300)
  };
});

send(EVENT_NAMES.inited, {
  openDevTools: false,
  minHostVersion: "2.0.32",
  networkPolicy: {
    allowedHosts: ["resolver.example.com"],
    allowPrivateNetwork: false
  },
  sources: {
    example: {
      name: "Example Music",
      type: "music",
      actions: ["musicUrl"],
      qualitys: ["128k", "320k", "flac", "flac24bit"]
    }
  }
});
```

---

## 8. 导入、更新、测试与常见故障排查清单

### 8.1 导入、更新检测与确认式 Deep Link 流程

1. **导入方式**：打开 WeiloX「音乐源管理」（点击顶部液态玻璃切源胶囊 → 管理音乐源），在「音源插件」区块选择：
   - **导入本地插件 (.js)**：通过系统文件选择器导入 UTF-8 `.js` 文件（上限 2 MiB）。
   - **从 URL 导入插件**：输入 `http(s)://` 直链下载脚本（超时 12 秒）。
   - **确认式 Deep Link**：支持通过 `weilox://install-plugin?url=<https-url>`（仅接受 `https://` 链接）唤起导入预览确认弹窗，执行完整的 `INSPECT_PLUGIN` 沙箱预检、域名/网络策略披露与净室免责声明，**绝不静默安装**。
2. **沙箱预检与版本门控**：宿主在隔离沙箱内执行 `INSPECT_PLUGIN`，自动校验 `minHostVersion`（宿主版本不足时拒绝并返回清晰升级提示），向用户展示名称、类型（一级独立音源 / 高音质流链接增强器）、作者、版本、支持能力、登录方式、`networkPolicy` 白名单与私网状态、声明域名及警告；用户确认后完成安装。
3. **24 小时节流更新检测与增权确认更新**：
   - 打开「音乐源管理」且距上次检查 ≥ 24 小时（或手动点击「检查更新」）时，宿主对带 `srcUrl` 的插件执行低优先级条件请求（`ETag` / `Last-Modified`），发现新版本后展示「可更新」标签。
   - 更新时对比 `declaredDomains` 与 `networkPolicy`：若权限未扩张则平滑原地更新；若新增域名或放宽 `allowPrivateNetwork`，则弹出增权差异确认弹窗高亮展示新增权限，经用户确认后落盘。所有原地更新均 100% 保留已加密 Cookie、`userVariables`、`env.storage` 与增强器挂载配置，并自动清空旧流 URL 缓存。

### 8.2 本地开发、SDK 与 QuickJS 沙箱校验 CLI

- **社区插件 SDK（`docs/plugin-sdk/`）**：
  - [`docs/plugin-sdk/weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts)：完整 TypeScript / JSDoc 类型声明，在 `.js` 中添加 `/** @type {import('./weilox-plugin').WeiloXPlugin} */` 即可获得零构建自动补全与类型检查。
  - [`docs/plugin-sdk/demo-plugin.js`](./plugin-sdk/demo-plugin.js)：100% 合成数据、零网络依赖的全能力示例插件，可直接导入 WeiloX 调试全部视图与交互。
- **语法预检**：在导入真机前，先用 `node --check your-plugin.js` 确认零语法错误，且不引入第 6.3 节列出的受限 API。
- **一键本地 QuickJS 沙箱校验任务（`verifyPluginScript`）**：使用 `:core:plugin-runtime` 内置的 JVM QuickJS 原生库，在本地数秒内完成沙箱加载、能力扫描、`minHostVersion` 检查、域名覆盖与 `networkPolicy` / `requestHeaders` / `requestPolicy` 审计：
  ```bash
  ./gradlew :core:plugin-runtime:verifyPluginScript \
    -PpluginFile=docs/plugin-sdk/demo-plugin.js \
    -PhostVersion=2.0.32 \
    -Plang=zh-CN --no-daemon
  ```
- **运行完整插件运行时单元测试**：
  ```bash
  ./gradlew :core:plugin-runtime:testDebugUnitTest --no-daemon
  ```

### 8.3 常见故障排查清单

| 现象 / 错误码 | 常见原因 | 排查与修复方案 |
| :--- | :--- | :--- |
| `WATCHDOG_SINGLE_CALL_TIMEOUT` | 单次同步 JS 计算超过 **3 秒**（如死循环、巨型正则回溯或大 HTML 纯 JS 遍历） | 使用 Jsoup 桥接的 `cheerio` 选择器替代复杂正则；避免在 JS 侧做重型纯软件加解密，改用 JCA 桥接的 `crypto-js` |
| `WATCHDOG_TOTAL_TIMEOUT` | 整次调用（含串行多跳 HTTP）超过 **20 秒** | 合并冗余请求，对独立接口使用 `Promise.all` 并行拉取，并合理设置 `axios`/`fetch` `timeout` 或使用 `AbortSignal.timeout(ms)` |
| `JS_OUT_OF_MEMORY` / `JS_STACK_OVERFLOW` | 单次响应体或中间字符串接近 **32 MiB** 堆上限，或递归过深超过 **1 MiB** 栈 | 避免拉取未分页的巨型 JSON；改用迭代替代深递归；单次 HTTP 响应需 ≤ 8 MiB |
| `UNSETTLED_PROMISE` | 返回的 `Promise` 既未 `resolve` 也未 `reject`（例如 `lx.request` 回调漏调 `resolve`/`reject`） | 确保所有错误分支与超时分支都正确 `resolve` 或 `reject` |
| 请求被 `networkPolicy` 或 SSRF 防护拦截 | 目标主机（含 `301/302/307/308` 重定向目标）不在 `networkPolicy.allowedHosts` 中，或解析到私网/回环地址 | 使用 `verifyPluginScript` 核对 `Domains` 与 `allowedHosts` 完全覆盖（含子域 `*.cdn.example.com` 与重定向落点）；仅自建局域网服务才显式声明 `allowPrivateNetwork: true` |
| 导入时提示宿主版本过低（`UNSUPPORTED`） | 脚本声明的 `minHostVersion` 高于当前已安装 WeiloX 版本 | 升级 WeiloX 至满足要求的版本，或检查脚本 `minHostVersion` 是否写得过高 |
| `STORAGE_QUOTA_EXCEEDED` / `RangeError` | `env.storage` 超出硬限额（128 键 / 单键 64 KiB / 总计 256 KiB） | 仅在 `env.storage` 存放轻量状态（设备 ID、令牌、游标、少量自定义状态），切勿缓存整份歌单或媒体二进制 |
| `SETUP_REQUIRED` | 插件依赖的必填配置尚未填写 | 在错误卡点击「配置插件参数」直达参数面板补全对应 `userVariables`；插件侧用 `err.code = "SETUP_REQUIRED"` 抛出精准提示 |
| 上一次调用存的变量下一次变成 `undefined` | 每次调用都在全新 QuickJS 实例中运行 | 凭据统一走加密 `CookieJar` / `userVariables`，轻量持久化状态请改用 **`env.storage`**；曲目附加信息直接附在返回的曲目对象上（经 `sourcePayloadJson` 透传） |
| 歌手详情页只显示第一页专辑或专辑数量偏大 | `getArtistWorks(artist, page, "album")` 提前返回 `isEnd: true`，或 `ArtistItem` 仅传了单曲总数 `worksNum` | 准确按分页返回 `isEnd: false`（`page = 1, 2, 3...`）并避免跨页重复 `id`；在 `ArtistItem` 提供准确的 `albumNum` / `albumCount` |
| 播放时报 HTTP 403 / 410 或中途断流 | CDN 鉴权头缺失或防盗链 URL 过期 | 在 `getMediaSource` 返回正确的 `headers`（如 `Referer` / `User-Agent`）与准确的 `expiresInSec`；403/410 时宿主会自动触发一次重新取流 |
| 接口频繁触发 HTTP 429 限流或风控验证 | 单插件瞬时并发偏高或后台预热触发连续取流 | 声明 `requestPolicy`（如 `maxConcurrentRequests: 2`、`minRequestIntervalMs: 150~300`、`respectRetryAfter: true`、`allowPreload: false`），并移除列表页的循环预取请求 |
| 曲目时长显示为 0 或异常放大 1000 倍 | 混淆秒与毫秒 | `duration` 推荐统一传**秒**（如 `215`）；宿主仅在数值 `> 36000` 时按毫秒解析 |
| `webAuth` 登录完未自动提取 Cookie | `cookieDomains` 漏填关键根域或 `requiredCookies` 大小写/键名不匹配 | 核对登录接口 `Set-Cookie` 实际写入的根域（推荐仅填单一父根域如 `["example.com"]`），必要时测试手动点击顶部「提取登录态」 |
| `qrAuth` 扫码触发风控或授权后返回无效凭据 | 扫码接口携带了旧 `CookieJar` 中的历史 Cookie，或 `cookieDomains` 重复填写子域导致陈旧 Cookie 覆盖 | 在 `createQr` / `pollQr` 中设置 `withCredentials: false`、`saveResponseCookies: false` 与 `headers: { Cookie: "" }`；`cookieDomains` 仅填写单一父根域；解析 `set-cookie` 数组时跳过空值/过期清理头并取最后一条非空值 |
| 信号路径切到 `Hi-Res` 仍只拿到无损流 | 插件仅读取了第 2 参 `quality`（`"super"`），未读取第 3 参 `options.qualityTier` | 在 `getMediaSource(musicItem, quality, options)` 中优先读取 `(options && options.qualityTier) || quality`，区分 `"hires"` 与 `"lossless"` |
| 登录插件后主页无官方日推或资料库无歌单 | 插件未导出 `getDailyRecommendSongs` / `getUserPlaylists`，或 `getAuthStatus()` 返回 `loggedIn: false` | 核对导出方法名与第 2.5 节一致，确保登录后 `getAuthStatus()` 返回 `{ loggedIn: true, account }`；会话失效时抛出带 `code: "AUTH_EXPIRED"` 的错误 |
| `rawYrc` 逐字歌词正常但双语译文未显示 | 译文时间戳与 `rawYrc` 行首时间戳偏差超过 `600 ms`，或译文非标准 LRC 时间戳行 | 将译文整理为标准 `[mm:ss.xx]译文` 格式，确保与对应原文 `lineStartMs` 对齐在 `±600 ms` 内 |
| 切源后重播已听过的完整曲目未命中缓存 | 曲目返回了 `isPreview: true`（试听片段永不缓存）、插件顶层/单曲返回了 `audioByteCachePolicy: "no-store"`，或切换了音质上限档位 | 确认非试听完整曲目返回 `isPreview: false` 且未设置 `audioByteCachePolicy: "no-store"`（可显式声明 `"allow"`）；`cacheControl: "no-store"` 不再阻止完整音频字节进入 `SimpleCache` |
| 挂载 LX 增强器后未生效而回退主音源 | 主音源曲目未提供匹配的 `lxSource` / `songmid` / `hash`，或增强器内抛出未捕获异常 | 在主音源曲目对象中附带 `lxSource`（对应增强器 `sources` 中的键名）与所需 ID 字段；检查增强器是否对不支持的 `action` 正确处理 |
