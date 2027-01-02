# WeiloX 音源插件开发指南（入门、核心契约与 ADB 热重载）

> **Language / 语言**：简体中文（当前） · [English Guide (`PLUGIN_DEVELOPMENT_GUIDE.en.md`)](./PLUGIN_DEVELOPMENT_GUIDE.en.md)
>
> **插件开发文档导航（按用途查阅）**：
> - **入门、清单、核心 64 钩子与 ADB 热重载（本文）**：插件形态、`plugin.json`、安全沙箱与网络策略、6 大实体与全量 64 项运行时钩子、14 项错误码、本地校验打包与无线/USB ADB 热重载。
> - **进阶契约与排障**：[PLUGIN_DEVELOPMENT_ADVANCED.md](./PLUGIN_DEVELOPMENT_ADVANCED.md) — `getMediaSource`（HLS/DASH/SABR v1/MediaDrm/分段 Range/预热）、`getLyric`、播客与灵活 UI 扩展、三态认证、LX 增强器、`requestPolicy`、内置垫片、运行日志脱敏导出、高频故障速查与交付自检。
> - **插件自动化测试**：[PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md)（日常命令） · [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md)（64 钩子测试矩阵与 Schema）。
> - **官方独立工具包与参考插件**：[`KevinChen222/WeiloX-Plugin-SDK`](https://github.com/KevinChen222/WeiloX-Plugin-SDK)（推荐，无需克隆宿主仓） · Schema [`plugin.manifest.schema.json`](./plugin-sdk/plugin.manifest.schema.json) · 类型 [`weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts) · 全 64 钩子示例 [`demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json) · 单文件示例 [`demo-plugin.js`](./plugin-sdk/demo-plugin.js) · **独立多实例自建服参考插件（Navidrome / OpenSubsonic）**：[`plugins/navidrome/`](../plugins/navidrome/plugin.json)。

> [!IMPORTANT]
> **净室声明**：WeiloX 仅提供开源播放器宿主与隔离脚本运行时，不内置、不托管任何第三方平台脚本或音源接口；所有插件均由开发者或用户自主编写导入。文档中 `*.example.com` 均为虚构占位域名。当前宿主版本以 [`app/build.gradle.kts`](../app/build.gradle.kts) / `DEFAULT_HOST_VERSION` 为准。

---

## 1. 插件形态、`plugin.json` 清单与打包安全限制

### 1.1 三种插件形态（宿主按文件头 `PK\x03\x04` 自动区分 `.zip`/`.wlxplugin` 与单文件 `.js`）

| 形态 | 后缀 | 适用场景 | 特色能力 |
| :--- | :--- | :--- | :--- |
| **模块化插件包（推荐）** | `.zip` / `.wlxplugin` | 中大型插件、自定义图标、播客与灵活扩展 | `plugin.json` 声明式清单、`icon.png`、`locales/*.json`、零构建相对 `require('./...')`（`.js`/`.cjs`/`.json`）、支持 `primary` 与 `lx_enhancer` |
| **单文件一级音源** | `.js` | 轻量插件、兼容 MusicFree 社区脚本 | `module.exports = { platform, ... }`，支持全部 64 项一级钩子（62 顶层 + `qrAuth.{createQr,pollQr}`）、内联 `i18n` 与三态认证 |
| **LX 高音质增强器** | `.js` / `.zip` | 挂载至任意主音源补充高音质流或歌词 | `kind: "lx_enhancer"` 或 `globalThis.lx`（`musicUrl` / `lyric` 2 项动作），失败自动回退主音源（播客自动跳过） |

**模块化包目录布局**（自动剥离唯一顶层包装目录并忽略 `__MACOSX/`、`.DS_Store`、`Thumbs.db`）：
```text
my-plugin-pkg/
├── plugin.json          # 必填（schemaVersion = 1）
├── icon.png             # 可选（PNG/WebP/JPEG，<= 128 KiB，推荐 128x128）
├── locales/             # 可选：zh-CN.json、en.json（可选 zh-TW.json）
└── src/                 # CommonJS 模块目录（main 指向入口，如 "src/index.js"）
```

### 1.2 `plugin.json` 清单规范（`schemaVersion = 1`，`additionalProperties: false`）

静态元数据在 `plugin.json` 与 `main` JS 同时存在时**以 `plugin.json` 为准**，缺省回退 JS 导出；运行时钩子与 `qrAuth.{createQr, pollQr}` 由 `main` JS 导出。

| 字段 | 类型 | 必填 | 默认值 | 校验规则与说明 |
| :--- | :--- | :-: | :--- | :--- |
| `$schema` | `string` | 否 | — | 仅 IDE 补全，运行时忽略 |
| `schemaVersion` | `integer` | 否 | `1` | **必须为 `1`** |
| `id` | `string` | 否 | 由 `name` 推导 | `^[a-zA-Z0-9][a-zA-Z0-9._-]{1,63}$`，禁 `..`（自动转小写）。本地化 `name` 时建议显式指定；单文件升级时**省略**以保原 `pluginId` |
| `name` | `string` | **是** | — | 非空白显示名，支持 i18n 键或 `@i18n:<key>` |
| `version` / `author` | `string` | 否 | — | 推荐 SemVer（如 `"1.0.0"`）与作者名 |
| `description` | `string` | 否 | — | 简介或 i18n 键（单文件兼容别名 `hint`） |
| `kind` | `string` | 否 | `"primary"` | `"primary"`（兼容 `"musicfree"`）\| `"lx_enhancer"`（兼容 `"lx"`/`"enhancer"`） |
| `main` | `string` | 否 | `"index.js"` | 包内相对 POSIX `.js`/`.cjs` 路径，禁前导 `/` 或 `..` |
| `icon` | `string` | 否 | — | 相对 POSIX `.png`/`.webp`/`.jpg`/`.jpeg` 路径，`<= 128 KiB`，严禁 SVG/XML |
| `minHostVersion` | `string` | 否 | — | 最低宿主 SemVer（别名 `minAppVersion`；播客/扩展填 `"2.0.36"`，实时双语填 `"2.0.38"`，SABR v1 与原生登录态能力填 `"2.0.51"`，多实例/`endpoint_list`/`CatalogSyncFacet`/62 钩子填 `"2.0.73"`）；不足拒装报 `UNSUPPORTED` |
| `srcUrl` | `string` | 否 | — | `http(s)://` 直链，用于 24h 节流更新探测与一键更新 |
| `cacheControl` | `string` | 否 | `"no-store"` | 短时效流 URL 内存复用：`"cache"`/`"allow"`/`"no-cache"`/`"no-store"`/`"no_store"`（与磁盘字节缓存解耦） |
| `audioByteCachePolicy` | `string` | 否 | `"allow"` | 磁盘字节缓存策略：`"allow"` \| `"no-store"`（兼容 `"no_store"`）；非 DRM 渐进流写入明文 `SimpleCache`，DRM HLS 流用于独立加密密文分片缓存池（明文与 `.m3u8` 恒禁） |
| `supportedSearchType` | `string[]` | 否 | `["music"]` | 合法枚举：`"music"`, `"album"`, `"artist"`, `"sheet"`, `"podcast"`, `"podcast_episode"` |
| `primaryKey` | `string[]` | 否 | — | 可选 MusicFree 主键列表（如 `["id"]`） |
| `networkPolicy` | `object` | 否 | 公网（拦私网） | `{ allowedHosts?: string[], allowPrivateNetwork?: boolean, deriveHostsFromEndpointVariables?: boolean }`（见 §2.2） |
| `requestPolicy` | `object` | 否 | 并发3/间隔0/429开/批25 | `{ maxConcurrentRequests?: 1..8, minRequestIntervalMs?: 0..5000, respectRetryAfter?: boolean, allowPreload?: bool\|null, allowDownload?: bool\|null, maxPlaylistBatchSize?: 1..100 }` |
| `scrobblePolicy` | `object` | 否 | 阈值上报/批50/播客关/需登录 | `{ supportsNowPlaying?: bool, submissionTiming?: "threshold"\|"track_end", maxBatchSize?: 1..50, minListenSeconds?: 5..240, minListenRatio?: 0..1, supportsPodcastProgress?: bool, podcastProgressIntervalSec?: 15..600, requiresAuth?: bool }`（省略即保持 Navidrome/Subsonic 传统行为） |
| `requestHeaders` | `array` | 否 | `[]` | `[{ hosts: string[], kinds: ("image"\|"audio")[], headers: Record<string,string> }]`（见 §2.3） |
| `userVariables` | `array` | 否 | `[]` | `[{ key, name?, hint?, secret?, type? ("text"\|"password"\|"boolean"\|"select"\|"endpoint_list"), options?, endpointListSpec?, helpUrl? }]`（见 [进阶指南](./PLUGIN_DEVELOPMENT_ADVANCED.md#4-三态认证契约原生-mochi-登录-ui)） |
| `webAuth` / `qrAuth` | `object` | 否 | — | 网页登录与二维码静态配置（见 [进阶指南](./PLUGIN_DEVELOPMENT_ADVANCED.md#4-三态认证契约原生-mochi-登录-ui)） |
| `librarySections` | `array` | 否 | `[]` | 最多 **12** 项自定义资料库栏目（见 [进阶指南](./PLUGIN_DEVELOPMENT_ADVANCED.md#3-一级播客护栏与灵活插件扩展v2036)） |
| `hiddenLibraryCategories` | `string[]` | 否 | `[]` | 隐藏内置分类：`"playlists"` \| `"favorites"` \| `"songs"` \| `"albums"` \| `"artists"` \| `"podcasts"` |
| `customSearchTypes` | `array` | 否 | `[]` | 最多 **6** 项自定义搜索标签（别名 `customSearchTabs`，禁与 17 个内置键冲突） |
| `supportsMultiInstance` | `boolean` | 否 | `false` | 设为 `true` 时允许用户基于同一安装包创建多个隔离服务器/账号实例（`plugin:<pkg>@<inst>`），共享只读代码与字节码缓存，完全隔离凭据、端点、Cookie、存储与曲库作用域 |

### 1.3 确定性 `pluginId`、零重装双语 `locales/*.json` 与相对 `require`

- **原地无损升级（保留登录态）**：省略 `id` 时按 `name.trim().toLowerCase()` 将非 ASCII 字母数字替换为 `_`、去首尾 `_` 截前 24 字符得 `slug`；`slug.length >= 3` 时 `pluginId = "<prefix>_<slug>"`，否则 `"<prefix>_<sha256前12位>"`（`primary` 前缀 `mf`，`lx_enhancer` 前缀 `lx`）。与单文件 `platform` 算法一致，同名升级 100% 保留 Cookie、`userVariables`、`env.storage` 与增强器绑定。
- **零重装实时双语（v2.0.38+）**：在 `locales/zh-CN.json`、`locales/en.json`（可选 `zh-TW.json`）提供扁平键值字典（单文件用 `i18n`）。用户切换应用语言时，宿主实时更新 `env.language` 并原地重译 `name`、`description`、`userVariables[].{name,hint,options[].label}`、`webAuth.hint`、`qrAuth.hint`、`librarySections[].{title,subtitle}`、`customSearchTypes[].title`（支持裸键与 `@i18n:` 前缀，缺失回退 `en`）。运行期一律通过 `env.t(key, [fallback,] params?)` 翻译。
- **相对 `require('./...')`**：非相对模块先查内置垫片（自动去 `node:` 前缀，**不支持 `node_modules`**）；相对路径按 `__dirname` 归一化（禁越包根）依次探测：精确路径 → `.js` → `.cjs` → `.json` → `/index.js` → `/index.cjs` → `/index.json`，支持安全循环引用与 SHA-256 QuickJS 字节码 LRU 缓存。

### 1.4 安全打包硬红线（违反任一条导入即拒）

- **体积**：原始 ZIP **`<= 4.25 MiB`**（`4,456,448` 字节；Backup v6 本地嵌入上限 `<= 2 MiB`，且绝不导出凭据）；解压总计 **`<= 4 MiB`**（流式计量防炸弹）；单文本/JS/JSON 文件 **`<= 1 MiB`**（合法 UTF-8）；单文件 `.js` `<= 2 MiB`。
- **图标与文件数**：图标 **`<= 128 KiB`** 且严格校验魔数 **PNG**（`89 50 4E 47 0D 0A 1A 0A`）/ **WebP**（`RIFF....WEBP`）/ **JPEG**（`FF D8 FF`）；有效文件总数 **`<= 64`**。
- **路径与二进制防护**：拦截 Zip Slip（`..`、前导 `/`、`\`、控制字符）与符号链接；严禁 `.so`/`.dex`/`.jar`/`.apk`/`.exe`/`.sh`/`.wasm`/`.svg`/`.xml`/`.html` 及文本内 ELF/DEX/嵌套 ZIP 魔数。

---

## 2. 安全沙箱配额、网络策略、请求头与存储隔离

插件运行在独立隔离进程 `:source_sandbox`（`isolatedProcess="true"`）的 QuickJS ES2020+ 沙箱中，**每次钩子调用均在全新隔离 VM 执行**（模块级全局变量不跨次保留）。

### 2.1 运行时看门狗、线程池与硬配额

| 约束项 | 硬限额 | 超限错误码 / 行为 |
| :--- | :--- | :--- |
| 单次同步 JS 执行 | **`3,000 ms`**（不含 HTTP/timer 等待） | 终止进程，抛 `WATCHDOG_SINGLE_CALL_TIMEOUT` |
| 单次调用总墙钟 | **`20,000 ms`**（含多跳 HTTP） | 终止进程，抛 `WATCHDOG_TOTAL_TIMEOUT` |
| JS 堆 / 调用栈 / IPC 帧 | **`32 MiB`** / **`1 MiB`** / **`12 MiB`** | `JS_OUT_OF_MEMORY` / `JS_STACK_OVERFLOW` |
| 单次 HTTP 超时 / 响应体 | 钳位 **`500–15,000 ms`**（默认 10s）/ **`8 MiB`** | 按调用独立取消在途 HTTP，不误伤并发调用 |

- **沙箱性能机制**：`:source_sandbox` 内置 **4 线程 QuickJS 工作池**（`MAX_WORKER_THREADS = 4`）并发执行；多文件模块按包级 `(codeSha256, modulePath)` 键复用 QuickJS 字节码缓存；插件曲目活跃播放时沙箱空闲保活自动延长至 **10 分钟**（暂停、停止或切回非插件源后重新计时 **45 秒**释放进程）；`env.storage` 采用异步合并刷盘以减少加密 I/O 抖动。

### 2.2 `networkPolicy`、动态端点白名单、通用 TOFU TLS 与跨通道流量预算

- `allowedHosts`：精确域名（`"api.example.com"`）或子域通配（`"*.cdn.example.com"`，不匹配根域本身，避免裸 `"*"`），仅放行 `http://`/`https://`。
- **动态端点白名单（`deriveHostsFromEndpointVariables: true`）与通用 TOFU TLS**：自建/私有服务器插件（如 [`plugins/navidrome/`](../plugins/navidrome/plugin.json)）可在 `userVariables` 中声明 `type: "endpoint_list"`（配置 `endpointListSpec: { maxEndpoints, allowInsecureHttp, supportsTofuPinning, defaultRouteMode, defaultUrlPlaceholder }`）并在 `networkPolicy` 开启 `deriveHostsFromEndpointVariables: true`。宿主会自动从用户配置的端点列表派生精确白名单主机（未配置端点时 fail-closed 拒绝出站），原生提供内网/外网多地址故障转移、`TofuCertificateRegistry` 通用自签证书首次信任指纹钉扎，并通过只读 `env.endpoints`、`env.network` 与 `env.reportEndpointOutcome(endpointId, { ok, latencyMs?, statusCode?, errorCode? })` 向脚本同步实时端点健康与排序。
- **首跳 + 逐跳重定向校验**：对 `301/302/303/307/308`（及 SABR 重定向）每跳重检白名单与 DNS 解析后 IP；默认 `allowPrivateNetwork: false` 拦截回环/私网/链路本地/CGNAT/保留网段及 DNS 重绑定（兼容公网域名经代理 TUN Fake-IP `198.18.0.0/15`）。跨主机、跨端口或 HTTPS→HTTP 降级时自动剥离**全部敏感认证头**（`Cookie`/`Authorization`/`Proxy-Authorization` 及所有 token/auth/session/secret/key 类自定义头）。URL 更新新增域名或放宽私网时弹窗要求用户确认。
- **跨通道流量预算（`PerSourceTrafficBudget`）**：QuickJS HTTP 代理、Media3 音频流、Coil 封面拉取与离线下载按 `ServerId` 统一共享四级优先级流量预算（`PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND`，默认单源 4 并发并预留播放专属槽位），防止低配 NAS 或反代雪崩。

### 2.3 声明式 `requestHeaders` 与 `{size}` 封面模板

- `hosts` 禁裸 `"*"` 且须在 `networkPolicy` 内；`kinds` 仅允许 `"image"` / `"audio"`；严禁 `Host`、`Content-Length`、`Transfer-Encoding`、`Connection`、`Upgrade`、`TE`、`Trailer`、`Proxy-Connection` 及 `\r`/`\n`/`\0`。
- 支持惰性占位符 `{var:<key>}`、`{storage:<key>}`（解析为空自动省略该头）；音频流中 `getMediaSource` 返回的同名 `headers` 优先级更高。
- 封面 URL 含 `{size}` 或 `%7Bsize%7D` 时宿主自动替换为像素值（钳位 `64..4096`，默认 `640`）；登录头像 `account.avatarUrl` 建议用固定尺寸（如 `240`）。

### 2.4 Cookie 隔离、`env.storage` 与 SWR 快照

- **加密 CookieJar 与原生级请求身份**：每插件独立 Android Keystore AES-256-GCM 加密，保留 `SameSite` 并对 `__Secure-*`/`__Host-*` 强制 `Secure`/`hostOnly` 语义。常规请求默认携带与 WebView 登录一致的去 `; wv` 浏览器 `User-Agent` 与应用 `Accept-Language`（插件显式头始终优先，支持 `Accept-Encoding: identity` 透传），不额外注入宿主专属标识头；显式 `Cookie` 与 CookieJar 合并（显式优先）；传入 `headers["X-WeiloX-Replace-Cookie"] = "true"`（发出前自动剥离）则仅发显式 `Cookie`；传入 `withCredentials: false` / `credentials: "omit"` / `Cookie: ""` 则不带旧 Cookie 且默认不保存 `Set-Cookie`（可用 `saveResponseCookies: true` 覆盖）。响应 `headers['set-cookie']` 为 `string[]`。脚本可通过 `env.cookies.get(urlOrDomain)` / `env.cookies.getHeader(urlOrDomain)` 实时读取受 `networkPolicy` 与 RFC 6265 约束的最新 Cookie，并通过 `env.userAgent` / `env.acceptLanguage` 读取当前会话身份。
- **加密 KV `env.storage`**：`get(k)`、`set(k, jsonVal)`、`remove(k)`、`keys()`；硬限额：**最多 `128` 键、键名 `<= 256` 字符、单值 `<= 64 KiB`、总计 `<= 256 KiB`**（超限抛 `STORAGE_QUOTA_EXCEEDED`）。
- **隐私、多实例与 `CatalogSyncFacet` Room 镜像门控**：
  - 当 `supportsMultiInstance: true` 时，宿主按 `scopeKey`（`<packageId>@<instanceId>`，对应 `ServerId = plugin:<pkg>@<inst>`）完全隔离每个实例的 `userVariables`、CookieJar、`env.storage`、TOFU 证书与快照，并向脚本注入 `env.packageId` 与 `env.instanceId`。
  - 默认流媒体插件（`supportsFullCatalogSync == false`）严禁写入 Room 曲库表（0 Room 写入），主页、日推（04:00 跨日）、资料库、订阅播客与单集断点（最近 200 条）按 `(scopeKey, accountScope)` 存轻量 SWR 快照，登出/卸载即清；**仅当插件显式导出 `syncCatalogPage`（及可选 `getMusicFolders`/`getGenres`）启用 `CatalogSyncFacet`（`supportsFullCatalogSync == true`）时**，宿主才允许将清洗后的曲库按 `serverId` 镜像至 Room v18 以支持离线全文检索与大曲库分页。
  - Cookie、凭据、明文 `userVariables` 与 `env.storage` **绝不进 Backup v6**（Backup v6 仅可选保存非敏感的多实例配置拓扑）。

---

## 3. 一级独立音源核心契约（6 大实体、全量 64 钩子与 14 错误码）

> 音频流（HLS/DASH/SABR v1/MediaDrm/分段 Range）、歌词、播客护栏与灵活扩展详规见 [PLUGIN_DEVELOPMENT_ADVANCED.md](./PLUGIN_DEVELOPMENT_ADVANCED.md)。

### 3.1 六大实体规范与 64 KiB 无损 `sourcePayloadJson` 透传

宿主将返回的**完整原始 JSON**（上限 **64 KiB**，超限裁剪长度 `> 16` 的嵌套数组）保存为 `sourcePayloadJson`，并在后续调用 `getMediaSource`/`getLyric`/详情/收藏/分享/写入钩子时**原样还原所有私有字段**。`//` 封面自动补 `https:`。任意实体均可附带可选 `shareUrl`（别名 `webUrl`/`externalUrl`/`shareLink`，仅接受 `http://`/`https://`），即使未导出 `getShareLink` 钩子宿主也可直接提取用于分享链接。

| 实体 | 必填字段 | 常用推荐字段与关键单位/别名 |
| :--- | :--- | :--- |
| **`MusicItem`** | `id`, `title`(`name`) | `artist`(`singer`), `artistId`, `artists:[{id,name}]`, `album`, `albumId`, `artwork`(`coverImg`/`picUrl`), `duration`(**秒**；`> 36000` 按 ms), `trackNumber`, `discNumber`(`disc`), `year`, `originalReleaseDate`(`releaseDate`/`date`), `genres`(`genre`), `isExplicit`/`explicit`(`bool`/`1`/`0`/`"true"`/`"false"`)/`explicitStatus`(`"explicit"`\|`"clean"`\|`"notExplicit"`\|`"none"`)/`contentRating`(`"explicit"`\|`"clean"`), `recordLabel`(`label`/`recordLabels`/`company`/`publisher`), `catalogNumber`, `releaseVersion`(`edition`/`version`), `musicBrainzId`, `userRating`(**`1..5`**，`0` 或越界按未评分), `shareUrl`(`webUrl`/`externalUrl`/`shareLink`), `qualities`(`qualitys`), `recommendReason`(`reason`), `expandAlbumOnSinglePlay`(**bool**，未导出 `getPlaybackContinuation` 时单曲播放自动调 `getAlbumInfo` 追加后续分 P/曲目), `lxSource`(`source`) |
| **`AlbumItem`** | `id`, `title`(`name`) | `artist`, `artistId`, `artists`, `albumArtists`, `artwork`, `originalReleaseDate`(`releaseDate`/`date`, 保留 `YYYY`/`YYYY-MM`/`YYYY-MM-DD` 精度), `year`, `worksNum`(`songCount`/`trackCount`), `durationSec`(`duration`), `genres`(`genre`), `isCompilation`, `releaseTypes`(`string[]`, 如 `["album","live"]`/`["ep"]`/`["single"]`), `discTitles`, **三态显式标记** `isExplicit`/`explicit`(`true`/`false`/缺省 `null`；兼容 `1`/`0`/`"true"`/`"false"`)/`explicitStatus`/`contentRating`, **专辑简介** `description`/`editorialNotes`(纯文本或 `{ standard?, short? }`)/`notes`/`comment`/`summary`/`intro`/`desc`（保留自然段落，禁止原始 JSON 转储）, **版权与发行信息** `copyright`(`copyrightText` 或 `pLine`+`cLine` 换行拼接，原样保留不虚构符号/年份)、`recordLabel`(`label`/`recordLabels`/`company`/`publisher`，去重并排除与 `copyright` 重复项)、`releaseVersion`(`edition`/`version`)、`catalogNumber`、`musicBrainzId` |
| **`ArtistItem`** | `id`, `name`(`title`) | `avatar`(`artwork`/`picUrl`), `albumNum`(优先级 `albumNum`→`albumCount`→`worksNum`，**填专辑数勿填单曲数**) |
| **`SheetItem`** | `id`, `title`(`name`) | `coverImg`(`artwork`/`picUrl`), `description`(`copywriter`), `artist`(`createUserName`), `worksNum`(`songCount`), `isPrivate`, 扁平分组用 `isLiked`/`subscribed`/`isSubscribed`/`isCreated`/`group` |
| **`PodcastItem`** | `id`, `title`(`name`) | `host`(`author`/`artist`/`dj`), `hostId`, `description`(`desc`/`summary`), `category`, `artwork`(`coverImg`/`picUrl`/`coverUrl`), `episodeCount`(`programCount`/`worksNum`), `subscriberCount`(`subCount`), `playCount`, `latestEpisodeTimeMs`(`lastUpdateTime`, **ms**), `subscribed`(`subed`) |
| **`PodcastEpisodeItem`** | `id`(**推荐 `ep_` 前缀**, 缺省宿主自动补), `title` | `mediaType: "podcast_episode"`(宿主双写 `__weiloxMediaType`), `episodeId`, `podcastId`(`radioId`/`albumId`), `podcastTitle`(`podcastName`/`album`), `host`, `hostId`, `artwork`, `duration`(**整数秒**；`<= 86400` 按秒，`> 86400` 按 ms；`durationMs` 优先), `episodeDescription`(`description`/`desc`, Show Notes), `publishedAtEpochMs`(ms), `episodeNumber`(`serialNum`), `playCount` |

### 3.2 全量 64 项运行时钩子总表（`page` 均从 1 起；`isEnd` 缺省 `true`，空数组强制 `true`，禁重复末页）

| 分类（64 项） | 钩子签名与返回契约 |
| :--- | :--- |
| **搜索与联想（2）** | `search(query, page, type)` → `{ isEnd?, data: Item[] }`（内置 6 类型或 `customSearchTypes[].id`）；`getSearchSuggestions(query)` → `string[]` 或 `{ data\|suggestions\|items }`（最多 20 条） |
| **发现与榜单（6）** | `getRecommendSheetTags()` → `{ pinned?: Tag[], data?: { title, data: Tag[] }[] }`；`getRecommendSheetsByTag(tag, page)` → `{ isEnd?, data: SheetItem[] }`（首页默认传 `{ id: "", title: "默认" }`）；`getTopLists()` → `{ title, data: SheetItem[] }[]`；`getTopListDetail(item, page)` → `{ isEnd?, total?, topListItem?, musicList\|data: MusicItem[] }`；`getSimilarSongs(item, count?)` → `MusicItem[]`\|`{ songs\|data }`；`getRandomSongs({ size?, genre?, musicFolderId? })` → `MusicItem[]`\|`{ songs\|data }` |
| **详情、导入与分享（11）** | `getAlbumInfo(album, page)` → `{ isEnd?, total?, albumItem?\|album?, musicList\|data }`（同时兼容 `albumItem` 与 `album` 载荷，分页 `page > 1` 保持首页专辑元数据不被清空）；`getMusicSheetInfo(sheet, page)` → `{ isEnd?, total?, sheetItem?, musicList\|data }`；`getArtistWorks(artist, page, type: "music"\|"album")` → `{ isEnd?, artistItem?\|artist?, data }`（可选 `artistItem`/`artist` 回填艺人头像与元数据；作品 `originalReleaseDate`/`releaseDate`/`date` 按 `YYYY` / `YYYY-MM` / `YYYY-MM-DD` 保留原始精度不虚构月日）；`getArtistInfo(artist)` → `{ biography?\|bio?, similarArtists?: ArtistItem[], musicBrainzId?, externalUrl?\|lastFmUrl?, avatar?\|portraitUrl?\|artwork?\|picUrl?, artistItem?\|artist?, heroImages?\|heroImage?, aliases?\|aliasNames?, region?, genres?, origin?, birthDate?, latestRelease?, featuredRelease?, topSongs?, actions? }` 或 `null`；`getArtistSections(artist)` → `ArtistSectionSpec[]` 或 `{ sections\|data?, latestRelease?, featuredRelease?, heroImages? }`（未知 `itemType` 自动跳过，空终态栏目自动收起）；`getArtistSectionItems(artist, sectionId, pageOrCursor)` → `{ items\|data\|musicList, itemType?, nextPage?, nextCursor?, isEnd?, hasMore? }`；`importMusicSheet(urlLike)` → `MusicItem[]` 或 `{ id?, title?, coverImg?, sheetItem?, musicList\|data }`；`importMusicItem(urlLike)` → `MusicItem`；`getShareLink(itemType, item, options?)`（别名 `getShareUrl`）→ `http(s)://` 字符串或 `{ url, title?, text? }`（未导出或返回空时自动回退实体 `shareUrl`/`webUrl`/`externalUrl`）；`listShares()` → `PluginShareItem[]`\|`{ shares\|data }`；`deleteShare(shareId)` → `bool`\|`{ ok, message? }` |
| **流、封面、续播、DRM 与歌词（7）** | `getMediaSource(item, quality, options)`（支持 `purpose`/`networkType`/`transcodeProfile`/`timeOffsetSec`/`estimateContentLength` 与 `fallbackCandidates`）；`getCoverArt(coverArtId, sizePx?)` → `http(s)://` 字符串或 `{ url, headers?, endpointId?, expiresInSec?, cacheControl?, candidates? }`（导出后允许实体携带不透明 `coverArtId`）；`getAnimatedArtwork(albumItem)` → `{ squareVideoUrl?, tallVideoUrl?, aspectRatio?, mimeType?, headers?, previewFrameUrl?, cacheControl?, sourceKind? }` 或 `null`（普通静态专辑返回 `null`）；`getPlaybackContinuation(item, { entryPoint?, maxItems? }?)` → `MusicItem[]` \| `{ songs\|data?, sourceContext?: { title, type?, sourceId? } }`（单曲播放后异步追加后续分 P/合集曲目至常规 `CONTINUATION` 队列，不受自动播放开关限制，优先于 `expandAlbumOnSinglePlay`）；`acquireDrmLicense(req)`；`getAvailableQualities(item)` → `string[]` \| `{ qualities\|data }` \| `Record`；`getLyric(item)`（支持多轨 `structuredTracks`、`romanization`、`voiceAgent`、`backgroundLines`、`offsetMs`） |
| **认证状态（4）** | `getAuthStatus()` → `{ loggedIn, account?, message? }`；`logout()`；`qrAuth.createQr()`；`qrAuth.pollQr(key)` |
| **账号曲库、云队列与日推（10）** | `getUserPlaylists(page)` → `{ isEnd?, likedPlaylist\|liked?, created?, subscribed? }` 或扁平数组；`getUserLikedSongs(page)`；`getUserLikedSongIds()` → `string[]`\|`{ ids\|data }`；`getUserSavedAlbums(page)`；`getUserFollowedArtists(page)`；`getUserRecentSongs(limit /* 1..500 */)`；`getDailyRecommendSongs()` → `MusicItem[]`\|`{ title?, subtitle?, dateLabel?, reasonBySongId?, data\|songs\|musicList }`；`getDailyRecommendPlaylists()`；`getPersonalFm()`；`getPlayQueue()` → `{ entries\|entry\|songs: MusicItem[], currentIndex?, currentSongId\|current?, positionMs\|position?, changedEpochMs\|changed?, changedBy? }` 或 `null` |
| **双向写入与播放记录（14）** | `setSongLiked(item, liked)`；`setSongRating(item, rating /* 0..5, 0 清除 */)` → `bool`\|`{ ok, message? }`；`scrobble({ items, submission })`（向后兼容；每个 `ScrobbleItem` 除 `song`（在线与离线回放均完整保留元数据与 `sourcePayloadJson`）与 `playedAtEpochMs?` 外，还可选携带 `startedAtEpochMs`/`endedAtEpochMs`/`playedDurationMs`/`durationMs`/`startPositionMs`/`endPositionMs`/`playbackSpeed`/`endReason`/`eventType`/`mediaType`/`sourceContext`/`isOfflinePlayback`；返回 `false` 视作拒绝并触发有界重试/隔离，绝不静默丢弃）→ `bool`\|`{ ok, message? }`；`savePlayQueue({ songs, songIds, currentIndex?, currentSongId?, positionMs })` → `bool`\|`{ ok, message? }`；`checkCollectionSaved(type: "sheet"\|"album"\|"artist"\|"podcast", item)` → `bool`\|`{ saved\|isSub\|followed\|subscribed\|subed }`；`setCollectionSaved(type, item, saved)`；`createPlaylist({ title, description?, isPrivate, initialSongs? })` → `SheetItem`\|`{ ok?, playlist\|sheetItem?, message? }`；`deletePlaylist(sheet)`；`addSongsToPlaylist(sheet, items)`；`removeSongsFromPlaylist(sheet, items, { songIndexes? }?)`；`renamePlaylist(sheet, newTitle)`；`updatePlaylistMetadata(sheet, { title?, description?, isPrivate? })`；`replacePlaylistTracks(sheet, items, { name?, isPrivate?, enforcePrivateLock? }?)`；`reorderPlaylistTracks(sheet, fromIdx, toIdx)`（0-based）。写入失败返回 `false` 或 `{ ok: false, message? }` 触发回滚 |
| **目录分类与全库同步（3）** | `getMusicFolders()` → `PluginMusicFolder[]`\|`{ folders\|data }`；`getGenres()` → `PluginGenre[]`\|`{ genres\|data }`；`syncCatalogPage({ scope, cursor?, limit?, musicFolderId?, albumListType?, genre?, fromYear?, toYear?, background? })` → `{ scope?, songs?, albums?, artists?, playlists?, starred?, nextCursor?, isEnd?, totalCount?, serverModifiedEpochMs? }`（导出后启用 `supportsFullCatalogSync`） |
| **一级播客（4 · v2.0.36+）** | `getPodcastInfo(podcast, page, { sortOrder: "newest"\|"oldest" })` → `{ isEnd?, podcastItem\|podcast?, data\|episodes\|musicList, totalCount\|total? }`；`getPodcastEpisodes(podcast, page, opts)`；`getUserSubscribedPodcasts(page)`；`getRecommendPodcasts(page)` |
| **灵活扩展（3 · v2.0.36+）** | `getLibrarySections()`；`getLibrarySectionItems(sectionId, page)`；`getHomeSections()` → `HomeSection[]` 或 `{ replaceDefault?: bool, heroItems?: Item[] (<=6), sections\|data?: HomeSection[] }`（栏目可选 `displayStyle?: "auto"\|"square_rail"\|"portrait_editorial"`、`attribution?: { label, title, coverArtId?, targetType?, targetId? }`、`hasMore?`、`seeAllTargetId?`；条目可选 `isExplicit?`） |

`getAnimatedArtwork` 与外部动态封面元数据源按顺序取每组首个有效地址。方形视频依次取 `squareVideoUrl`、`squareUrl`、`square_url`、`url`（插件还支持 `uri`），竖版视频依次取 `tallVideoUrl`、`tallUrl`、`url_tall`、`tall_url`、`portraitVideoUrl`。专辑页优先播放竖版，只有方形视频时等比居中裁切。

### 3.3 标准结构化错误码（14 项 `PluginErrorCode`）

抛出带 `err.code`（及可选 `err.httpStatus` / `err.retryAfterMs` / `err.unknownRecovery`）的 `Error`（大小写不敏感，`-` 转 `_`，内置常见同义别名自动归一），在主页、搜索、详情、自动化工具与**全屏播放页错误栏**均完整透传：
- **限流上报约定**：上游返回 HTTP `429` 或业务风控限流时，抛出 `err.code = "RATE_LIMITED"` 并附带 `err.httpStatus` 与 `err.retryAfterMs`（毫秒）；若上游未给出明确恢复时间，设 `err.unknownRecovery = true`（省略 `retryAfterMs`），宿主立即进入进程级冷却并停止自动重试。
- **可一键引导修复**：`AUTH_REQUIRED` · `AUTH_EXPIRED` · `VERIFICATION_REQUIRED` · `STREAM_PROTECTION_REQUIRED` · `SETUP_REQUIRED`。
- **明确分类提示**：`SUBSCRIPTION_REQUIRED` · `GEO_RESTRICTED` · `RATE_LIMITED` · `UNAVAILABLE` · `UNSUPPORTED` · `NETWORK` · `TIMEOUT` · `INVALID_RESPONSE` · `SCRIPT_ERROR`。

---

## 4. 校验打包工具链与原生 ADB 插件热重载

### 4.1 命令行校验与打包（完整模板见 [`docs/plugin-sdk/demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json)）

```bash
# 1. Node 语法与 JSON 预检（无需宿主仓库）
for f in my-plugin-pkg/src/*.js; do node --check "$f"; done
node -e 'JSON.parse(require("fs").readFileSync("my-plugin-pkg/plugin.json","utf8"))'

# 2. 纯命令行打包（plugin.json 位于 ZIP 根目录；推荐版本化命名 <id>-v<version>.wlxplugin）
(cd my-plugin-pkg && zip -r -X ../my-plugin-v1.0.0.wlxplugin plugin.json icon.png locales src -x "*.DS_Store" "*__MACOSX*" "*Thumbs.db")

# 3. WeiloX 真实 JVM QuickJS 沙箱离线校验（支持目录、.zip/.wlxplugin、.js；也可直接验证独立参考插件 plugins/navidrome）
./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -Plang=zh-CN --no-daemon
./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=plugins/navidrome -Plang=zh-CN --no-daemon

# 4. 离线 JVM 契约测试（与设备端共享 PluginTestRunReport JSON 契约）
./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -Plang=zh-CN --no-daemon
./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=plugins/navidrome -Plang=zh-CN --no-daemon

# 5. 校验并确定性打包版本化 .wlxplugin（有错误自动拒绝打包）
./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/weilox-sdk-modular-demo-v1.2.0.wlxplugin --no-daemon
./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=plugins/navidrome -PoutputZip=/tmp/weilox-navidrome-v1.0.0.wlxplugin --no-daemon

# 6. 可选 TypeScript / 第三方纯 JS 库 esbuild 打包（保持内置垫片 external）
npx esbuild src/index.ts --bundle --platform=neutral --format=cjs --target=es2020 \
  --external:axios --external:crypto-js --external:cheerio --external:qs --external:querystring \
  --external:he --external:dayjs --external:big-integer --external:buffer --external:url \
  --outfile=dist/src/index.js
```

> [!TIP]
> **真机自动化插件测试（ADB / Loopback MCP）**：完成离线 `verifyPluginScript` / `testPluginContract` 后，可直接通过 `plugin.*` 工具在 Release APK 真机上执行全 64 项主音源钩子 + 2 项 LX 动作（共 66 项）的契约/运行期/集成自动化测试、不透明 `entityRef` 链式流转、带自动上下文恢复的真实播放验证与歌词解析核对。详见 **[插件自动化测试指南 (`PLUGIN_TESTING_GUIDE.md`)](./PLUGIN_TESTING_GUIDE.md)**。

### 4.2 原生无线 / USB ADB 插件安装、校验与同版本热重载

WeiloX 暴露原生 `ContentProvider` 通道（Authority：`com.amplayer.navidrome.plugins`，即 `${applicationId}.plugins`，注册于 `app/src/main/AndroidManifest.xml`，Debug 与已签名正式 Release APK 均可用），支持通过 USB 或 Android 无线调试将本地 `<id>-v<version>.wlxplugin` / `.zip` / `.js` 二进制包直接管道写入设备完成干跑校验（`preview`）、安装或同版本热重载，并查询脱敏的结构化 JSON 结果。在模拟器或已授权设备上只要存在活跃 ADB 会话或预授权，**开发与测试阶段应一律优先通过此通道直推安装/更新插件**，替代手工从下载目录导入或盲点 UI。完整会话与预授权规则见 [ADB 自动化指南](./ADB_AUTOMATION_GUIDE.md)。

| 端点 URI | 模式 | 行为 |
| :--- | :--- | :--- |
| `content://com.amplayer.navidrome.plugins/v1/preview/<REQ_ID>` | 写入 (`w`) | 上传二进制包执行静态与沙箱预检，**不修改**任何已安装插件。 |
| `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>` | 写入 (`w`) | 上传二进制包执行预检，按安全策略自动更新或唤起本机人工确认框。 |
| `content://com.amplayer.navidrome.plugins/v1/preview/<REQ_ID>/result` | 只读 (`r`) | 读取预检 JSON 结果（纯只读，可安全轮询）。 |
| `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>/result` | 只读 (`r`) | 读取安装/热重载 JSON 结果（纯只读，**绝不重复触发安装**）。 |

- **门槛与上限**：仅接受 `adb shell`（UID `2000`）+ 活跃 ADB 会话 + `plugin_install` 权限；`<REQ_ID>` 满足 `^[A-Za-z0-9._-]{1,64}$`（不可复用，结果保留 15 分钟）；`.js <= 2 MiB`，`.zip`/`.wlxplugin <= 4.25 MiB`（`4,456,448` 字节）。

```bash
# Bash / zsh：多设备环境一律显式传 -s <SERIAL>
adb devices -l

# 若已开启预授权且允许 plugin_install（设备须解锁且 WeiloX 位于前台）
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start_session \
  --extra scopes:s:ui_read_nav,diagnostics,plugin_install

# 1. 干跑预检（不安装）
REQ_ID="preview-$(date +%s)"
cat my-plugin-v1.0.0.wlxplugin | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/preview/${REQ_ID}"
adb -s <SERIAL> shell content read \
  --uri "content://com.amplayer.navidrome.plugins/v1/preview/${REQ_ID}/result"

# 2. 安装或同版本热重载（.wlxplugin / .zip / .js）
REQ_ID="install-$(date +%s)"
cat my-plugin-v1.0.0.wlxplugin | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/install/${REQ_ID}"
adb -s <SERIAL> shell content read \
  --uri "content://com.amplayer.navidrome.plugins/v1/install/${REQ_ID}/result"
```

```cmd
REM Windows CMD：使用 < 重定向文件流，勿用 echo
set REQ_ID=preview-001
adb -s <SERIAL> exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/preview/%REQ_ID%" < my-plugin-v1.0.0.wlxplugin
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.plugins/v1/preview/%REQ_ID%/result

set REQ_ID=install-001
adb -s <SERIAL> exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/install/%REQ_ID%" < my-plugin-v1.0.0.wlxplugin
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.plugins/v1/install/%REQ_ID%/result
```

- **Agent JSON 契约与热重载要点**：`/result` 返回脱敏 `schemaVersion: 1` JSON（`ok`、`status`、`pluginId`、`version`、`contentSha256`、`contentChanged`、`securityDelta`、`errorCode`、`failedStage`、`hint`）。`contentSha256` 相同返回 `unchanged` 零重装；同 `version` 不同 `contentSha256` 自动热重载并刷新 UI；触发 5 类安全变更（`network_scope_expanded`、`sensitive_capability_or_headers_added`、`auth_method_changed`、`version_downgrade`、`source_conflict`）强制弹窗人工复核。

---

## 下一步

- 音频流/SABR v1/MediaDrm、歌词、播客、灵活 UI 扩展、三态认证、LX 增强器、内置垫片、运行日志导出与故障速查，请继续阅读 **[PLUGIN_DEVELOPMENT_ADVANCED.md](./PLUGIN_DEVELOPMENT_ADVANCED.md)**。
