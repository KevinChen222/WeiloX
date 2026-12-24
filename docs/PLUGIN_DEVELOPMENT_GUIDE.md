# WeiloX 音源插件开发指南（现行宿主契约完整规范）

> **Language / 语言**：简体中文（当前） · [English Guide (`PLUGIN_DEVELOPMENT_GUIDE.en.md`)](./PLUGIN_DEVELOPMENT_GUIDE.en.md)
>
> **面向插件开发者的正式入口已迁至独立仓库 [`KevinChen222/WeiloX-Plugin-SDK`](https://github.com/KevinChen222/WeiloX-Plugin-SDK)**（含 6 套模板、本地 QuickJS 校验/契约/打包 CLI 与原生 ADB 联调手册，无需克隆本 Android 宿主仓）。本文件仅作为宿主契约上游参考源保留并同步至 SDK。

> [!IMPORTANT]
> **净室声明与配套 SDK**
> - **纯开源播放器宿主**：WeiloX 仅提供开源播放器宿主与隔离脚本运行时，不内置、不托管任何第三方平台脚本或音源接口；所有插件均由开发者或用户自主编写导入。文档中 `*.example.com` 均为虚构占位域名。
> - **100% 独立自包含规范（当前宿主版本以 [`app/build.gradle.kts`](../app/build.gradle.kts) / `DEFAULT_HOST_VERSION` 为准）**：涵盖模块化 `.zip`/`.wlxplugin` 包、`plugin.json`、`locales/*.json` 零重装双语、**49 项一级音源钩子**（47 项顶层钩子 + `qrAuth.createQr` / `qrAuth.pollQr`）与 **2 项 LX 增强器动作**（`musicUrl` / `lyric`）、播客与灵活扩展、HLS/DASH/**SABR v1 点播音频**与 MediaDrm、分段 `Range` 读取、原生级登录态请求一致性（`env.userAgent`/`env.acceptLanguage`/`env.cookies`）、运行诊断日志导出与自动脱敏、三态认证、LX 增强器、沙箱垫片及本地/真机自动化测试。
> - **官方净室配套**：独立工具包 [**WeiloX-Plugin-SDK**](https://github.com/KevinChen222/WeiloX-Plugin-SDK)（推荐，无需克隆宿主工程） · Schema [`plugin.manifest.schema.json`](./plugin-sdk/plugin.manifest.schema.json) · 类型 [`weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts) · 全 49 钩子模块化示例 [`demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json) · 单文件示例 [`demo-plugin.js`](./plugin-sdk/demo-plugin.js) · 自动化测试指南 [`PLUGIN_TESTING_GUIDE.md`](./PLUGIN_TESTING_GUIDE.md)。

---

## 1. 插件形态、`plugin.json` 清单与打包安全限制

### 1.1 三种插件形态（宿主按文件头 `PK\x03\x04` 自动区分 `.zip`/`.wlxplugin` 与单文件 `.js`）

| 形态 | 后缀 | 适用场景 | 特色能力 |
| :--- | :--- | :--- | :--- |
| **模块化插件包（推荐）** | `.zip` / `.wlxplugin` | 中大型插件、自定义图标、播客与灵活扩展 | `plugin.json` 声明式清单、`icon.png`、`locales/*.json`、零构建相对 `require('./...')`（`.js`/`.cjs`/`.json`）、支持 `primary` 与 `lx_enhancer` |
| **单文件一级音源** | `.js` | 轻量插件、兼容 MusicFree 社区脚本 | `module.exports = { platform, ... }`，支持全部 49 项一级钩子（47 顶层 + `qrAuth.{createQr,pollQr}`）、内联 `i18n` 与三态认证 |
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
| `minHostVersion` | `string` | 否 | — | 最低宿主 SemVer（别名 `minAppVersion`；播客/扩展填 `"2.0.36"`，实时双语填 `"2.0.38"`，SABR v1 与原生登录态能力填 `"2.0.51"`）；不足拒装报 `UNSUPPORTED` |
| `srcUrl` | `string` | 否 | — | `http(s)://` 直链，用于 24h 节流更新探测与一键更新 |
| `cacheControl` | `string` | 否 | `"no-store"` | 短时效流 URL 内存复用：`"cache"`/`"allow"`/`"no-cache"`/`"no-store"`/`"no_store"`（与磁盘字节缓存解耦） |
| `audioByteCachePolicy` | `string` | 否 | `"allow"` | 完整非试听、非 DRM 渐进流磁盘 `SimpleCache` 策略：`"allow"` \| `"no-store"`（兼容 `"no_store"`） |
| `supportedSearchType` | `string[]` | 否 | `["music"]` | 合法枚举：`"music"`, `"album"`, `"artist"`, `"sheet"`, `"podcast"`, `"podcast_episode"` |
| `primaryKey` | `string[]` | 否 | — | 可选 MusicFree 主键列表（如 `["id"]`） |
| `networkPolicy` | `object` | 否 | 公网（拦私网） | `{ allowedHosts?: string[], allowPrivateNetwork?: boolean }`（见 §2.2） |
| `requestPolicy` | `object` | 否 | 并发3/间隔0/429开/批25 | `{ maxConcurrentRequests?: 1..8, minRequestIntervalMs?: 0..5000, respectRetryAfter?: boolean, allowPreload?: bool\|null, allowDownload?: bool\|null, maxPlaylistBatchSize?: 1..100 }` |
| `requestHeaders` | `array` | 否 | `[]` | `[{ hosts: string[], kinds: ("image"\|"audio")[], headers: Record<string,string> }]`（见 §2.3） |
| `userVariables` | `array` | 否 | `[]` | `[{ key, name?, hint?, secret?, type?, options?, helpUrl? }]`（见 §4.1） |
| `webAuth` / `qrAuth` | `object` | 否 | — | 网页登录与二维码静态配置（见 §4.2–4.3） |
| `librarySections` | `array` | 否 | `[]` | 最多 **12** 项自定义资料库栏目（见 §3.6） |
| `hiddenLibraryCategories` | `string[]` | 否 | `[]` | 隐藏内置分类：`"playlists"` \| `"favorites"` \| `"songs"` \| `"albums"` \| `"artists"` \| `"podcasts"` |
| `customSearchTypes` | `array` | 否 | `[]` | 最多 **6** 项自定义搜索标签（别名 `customSearchTabs`，禁与 17 个内置键冲突，见 §3.6） |

### 1.3 确定性 `pluginId`、零重装双语 `locales/*.json` 与相对 `require`

- **原地无损升级（保留登录态）**：省略 `id` 时按 `name.trim().toLowerCase()` 将非 ASCII 字母数字替换为 `_`、去首尾 `_` 截前 24 字符得 `slug`；`slug.length >= 3` 时 `pluginId = "<prefix>_<slug>"`，否则 `"<prefix>_<sha256前12位>"`（`primary` 前缀 `mf`，`lx_enhancer` 前缀 `lx`）。与单文件 `platform` 算法一致，同名升级 100% 保留 Cookie、`userVariables`、`env.storage` 与增强器绑定。
- **零重装实时双语（v2.0.38+）**：在 `locales/zh-CN.json`、`locales/en.json`（可选 `zh-TW.json`）提供扁平键值字典（单文件用 `i18n`）。用户切换应用语言时，宿主实时更新 `env.language` 并原地重译 `name`、`description`、`userVariables[].{name,hint,options[].label}`、`webAuth.hint`、`qrAuth.hint`、`librarySections[].{title,subtitle}`、`customSearchTypes[].title`（支持裸键与 `@i18n:` 前缀，缺失回退 `en`）。运行期一律通过 `env.t(key, [fallback,] params?)` 翻译。
- **相对 `require('./...')`**：非相对模块先查内置垫片（自动去 `node:` 前缀，**不支持 `node_modules`**）；相对路径按 `__dirname` 归一化（禁越包根）依次探测：精确路径 → `.js` → `.cjs` → `.json` → `/index.js` → `/index.cjs` → `/index.json`，支持安全循环引用与 SHA-256 QuickJS 字节码 LRU 缓存。

### 1.4 安全打包硬红线（违反任一条导入即拒）

- **体积**：原始 ZIP `<= 4.5 MiB`（Backup v5 本地嵌入上限 `<= 2 MiB`，且绝不导出凭据）；解压总计 **`<= 4 MiB`**（流式计量防炸弹）；单文本/JS/JSON 文件 **`<= 1 MiB`**（合法 UTF-8）；单文件 `.js` `<= 2 MiB`。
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

### 2.2 `networkPolicy`（强制白名单与 SSRF 防护）

- `allowedHosts`：精确域名（`"api.example.com"`）或子域通配（`"*.cdn.example.com"`，不匹配根域本身，避免裸 `"*"`），仅放行 `http://`/`https://`。
- **首跳 + 逐跳重定向校验**：对 `301/302/303/307/308`（及 SABR 重定向）每跳重检白名单与 DNS 解析后 IP；默认 `allowPrivateNetwork: false` 拦截回环/私网/链路本地/CGNAT/保留网段及 DNS 重绑定（兼容公网域名经代理 TUN Fake-IP `198.18.0.0/15`）。跨主机、跨端口或 HTTPS→HTTP 降级时自动剥离**全部敏感认证头**（`Cookie`/`Authorization`/`Proxy-Authorization` 及所有 token/auth/session/secret/key 类自定义头）。URL 更新新增域名或放宽私网时弹窗要求用户确认。

### 2.3 声明式 `requestHeaders` 与 `{size}` 封面模板

- `hosts` 禁裸 `"*"` 且须在 `networkPolicy` 内；`kinds` 仅允许 `"image"` / `"audio"`；严禁 `Host`、`Content-Length`、`Transfer-Encoding`、`Connection`、`Upgrade`、`TE`、`Trailer`、`Proxy-Connection` 及 `\r`/`\n`/`\0`。
- 支持惰性占位符 `{var:<key>}`、`{storage:<key>}`（解析为空自动省略该头）；音频流中 `getMediaSource` 返回的同名 `headers` 优先级更高。
- 封面 URL 含 `{size}` 或 `%7Bsize%7D` 时宿主自动替换为像素值（钳位 `64..4096`，默认 `640`）；登录头像 `account.avatarUrl` 建议用固定尺寸（如 `240`）。

### 2.4 Cookie 隔离、`env.storage` 与 SWR 快照

- **加密 CookieJar 与原生级请求身份**：每插件独立 Android Keystore AES-256-GCM 加密，保留 `SameSite` 并对 `__Secure-*`/`__Host-*` 强制 `Secure`/`hostOnly` 语义。常规请求默认携带与 WebView 登录一致的去 `; wv` 浏览器 `User-Agent` 与应用 `Accept-Language`（插件显式头始终优先，支持 `Accept-Encoding: identity` 透传），不额外注入宿主专属标识头；显式 `Cookie` 与 CookieJar 合并（显式优先）；传入 `headers["X-WeiloX-Replace-Cookie"] = "true"`（发出前自动剥离）则仅发显式 `Cookie`；传入 `withCredentials: false` / `credentials: "omit"` / `Cookie: ""` 则不带旧 Cookie 且默认不保存 `Set-Cookie`（可用 `saveResponseCookies: true` 覆盖）。响应 `headers['set-cookie']` 为 `string[]`。脚本可通过 `env.cookies.get(urlOrDomain)` / `env.cookies.getHeader(urlOrDomain)` 实时读取受 `networkPolicy` 与 RFC 6265 约束的最新 Cookie（含本轮调用内上游 `Set-Cookie` 轮换后的值），并通过 `env.userAgent` / `env.acceptLanguage` 读取当前会话身份。
- **加密 KV `env.storage`**：`get(k)`、`set(k, jsonVal)`、`remove(k)`、`keys()`；硬限额：**最多 `128` 键、键名 `<= 256` 字符、单值 `<= 64 KiB`、总计 `<= 256 KiB`**（超限抛 `STORAGE_QUOTA_EXCEEDED`）。
- **隐私与快照**：主页、日推（04:00 跨日）、资料库、订阅播客与单集断点（最近 200 条）按 `(pluginId, accountScope)` 存轻量 SWR 快照，**绝不入 Room 曲库、绝不进 Backup v5**，登出/卸载即清。

---

## 3. 一级独立音源契约（6 大实体、47 项钩子、流与歌词、播客、扩展）

### 3.1 六大实体规范与 64 KiB 无损 `sourcePayloadJson` 透传

宿主将返回的**完整原始 JSON**（上限 **64 KiB**，超限裁剪长度 `> 16` 的嵌套数组）保存为 `sourcePayloadJson`，并在后续调用 `getMediaSource`/`getLyric`/详情/收藏/分享/写入钩子时**原样还原所有私有字段**。`//` 封面自动补 `https:`。任意实体均可附带可选 `shareUrl`（别名 `webUrl`/`externalUrl`/`shareLink`，仅接受 `http://`/`https://`），即使未导出 `getShareLink` 钩子宿主也可直接提取用于分享链接。

| 实体 | 必填字段 | 常用推荐字段与关键单位/别名 |
| :--- | :--- | :--- |
| **`MusicItem`** | `id`, `title`(`name`) | `artist`(`singer`), `artistId`, `artists:[{id,name}]`, `album`, `albumId`, `artwork`(`coverImg`/`picUrl`), `duration`(**秒**；`> 36000` 按 ms), `trackNumber`, `year`, `userRating`(**`1..5`**，`0` 或越界按未评分), `shareUrl`(`webUrl`/`externalUrl`/`shareLink`), `qualities`(`qualitys`), `recommendReason`(`reason`), `lxSource`(`source`) |
| **`AlbumItem`** | `id`, `title`(`name`) | `artist`, `artistId`, `artists`, `artwork`, `date`(`"YYYY-MM-DD"`), `year`, `worksNum`(`songCount`/`trackCount`), `description`, `releaseTypes`(`string[]`, 如 `["album","live"]`/`["ep"]`/`["single"]`) |
| **`ArtistItem`** | `id`, `name`(`title`) | `avatar`(`artwork`/`picUrl`), `albumNum`(优先级 `albumNum`→`albumCount`→`worksNum`，**填专辑数勿填单曲数**) |
| **`SheetItem`** | `id`, `title`(`name`) | `coverImg`(`artwork`/`picUrl`), `description`(`copywriter`), `artist`(`createUserName`), `worksNum`(`songCount`), `isPrivate`, 扁平分组用 `isLiked`/`subscribed`/`isSubscribed`/`isCreated`/`group` |
| **`PodcastItem`** | `id`, `title`(`name`) | `host`(`author`/`artist`/`dj`), `hostId`, `description`(`desc`/`summary`), `category`, `artwork`(`coverImg`/`picUrl`/`coverUrl`), `episodeCount`(`programCount`/`worksNum`), `subscriberCount`(`subCount`), `playCount`, `latestEpisodeTimeMs`(`lastUpdateTime`, **ms**), `subscribed`(`subed`) |
| **`PodcastEpisodeItem`** | `id`(**推荐 `ep_` 前缀**, 缺省宿主自动补), `title` | `mediaType: "podcast_episode"`(宿主双写 `__weiloxMediaType`), `episodeId`, `podcastId`(`radioId`/`albumId`), `podcastTitle`(`podcastName`/`album`), `host`, `hostId`, `artwork`, `duration`(**整数秒**；`<= 86400` 按秒，`> 86400` 按 ms；`durationMs` 优先), `episodeDescription`(`description`/`desc`, Show Notes), `publishedAtEpochMs`(ms), `episodeNumber`(`serialNum`), `playCount` |

### 3.2 音频流解析 `getMediaSource(musicItem, quality, options)`、SABR v1 与 MediaDrm

- **入参**：`quality` 为 MusicFree 4 档（`low`/`standard`/`high`/`super`）；第 3 参 `options` 含 `{ qualityTier, maxTier, forceRefresh, deviceAudioCapabilities, excludeCodecs, preferCompatibleAudio, sabr? }`：
  - **档位上限（Ceiling）**：`const tier = (options && (options.qualityTier || options.maxTier)) || quality || "high";` — 对应 `hires`(`super`/LX `flac24bit`) → `lossless`(`super`/`flac`) → `high`(`high`/`320k`) → `standard`(`standard`/`128k`) → `low`(`low`/`128k`)，无高档顺次向下回落。
  - **`forceRefresh`**：HTTP 403/410 单次自动刷新、SABR 会话重载、解码回退或手动重试时为 `true`，须绕过短时效缓存。
  - **本机解码/DRM 能力**：`deviceAudioCapabilities = { supportedMimeTypes, supportsDolbyAtmos, supportsAc3, supportsEac3, supportsAlac, drmSchemes, supportedSabrVersion?, sabrAudioContainers? }`；收到 `excludeCodecs`（小写 MIME 列表）或 `preferCompatibleAudio: true` 时应避开失败编码并降级通用立体声（HLS 优先返回含多音轨的 Master Playlist）。
  - **SABR 能力与重载提示（`options.sabr`）**：**仅当当前播放链路完整支持 SABR 点播音频时**下发 `{ version: 1, audioContainers: ["audio/mp4", "audio/webm"], positionMs?, reloadContextBase64?, reloadToken? }`；会话重载时会携带当前播放位置 `positionMs` 及上游 `RELOAD_PLAYER_RESPONSE` 下发的 `reloadContextBase64` 与解码后的便捷字段 `reloadToken`（此时自动跳过 LX 增强器）。
- **返回值 `MediaSourceResult | null`**：

| 字段 | 兼容别名 | 说明与默认行为 |
| :--- | :--- | :--- |
| `url`（必填） | — | `http://`、`https://` 或 `//` 音频流直链（**SABR 强制 `https://` 且过 `networkPolicy` 校验**） |
| `headers` | — | 透传 Media3 与下载器，同名键优先于 `requestHeaders` |
| `isPreview` | — | 默认 `false`；试听片段**务必设 `true`**（绕过 `SimpleCache`、禁下载、跳过预热） |
| `cacheControl` / `audioByteCachePolicy` | `urlCachePolicy` | URL 缓存与磁盘字节缓存策略（`drm != null`、HLS/DASH、**SABR** 及 `isPreview` 强制禁磁盘 `SimpleCache`） |
| `streamFormat` | `formatType` | `"progressive"` \| `"hls"` \| `"dash"` \| **`"sabr"`**（缺省按 `.m3u8`/`.mpd` 或 `mimeType` 自动识别；显式 `"sabr"` 绝不回退 `"progressive"`；未知非空值报 `UNSUPPORTED`） |
| `sabr` | — | **SABR v1 点播音频只读启动配置**（`streamFormat === "sabr"` 必填，且与 `drm` 互斥）：`{ version: 1, videoId (1..128), durationMs?, videoPlaybackUstreamerConfigBase64 (<=32 KiB), clientInfo: { clientName (>0), clientVersion, hl?, deviceMake?, deviceModel?, osName?, osVersion? }, audioFormats: [{ itag (>0), lastModified? (无符号64位十进制字符串，区分缺省与"0"), xtags?, mimeType, codecs, bitrateBps (>0), sampleRateHz?, channels?, language?, audioTrackId?, isOriginal?, isDefault(isDefaultAudioTrack)?, isDrc?, isVb? }] (1..64), poTokenBase64? (<=8 KiB), initialSabrContexts? (<=8条, <=8 KiB/条), initialPlaybackCookieBase64? (<=8 KiB) }`；强制要求显式 `expiresInSec >= 10`（上限 21600s），强制 `no-store`、`allowDownload=false`、`allowPreload=false`、`preferChunkedRange=false`，绝不落盘或记入日志；**严禁塞入原始 player JSON、浏览器 Cookie、OAuth 刷新令牌或可执行脚本** |
| `drm` | — | `{ scheme: "widevine"\|"clearkey", licenseUrl\|url?, licenseHeaders\|headers?, serverCertificateBase64\|serverCertificate?, multiSession?, usePluginLicenseHook?, context\|keyRequestContextJson? }`；`licenseUrl` 受 `networkPolicy` 校验；启用 DRM 强制禁磁盘缓存与下载 |
| `allowDownload` / `allowPreload` | — | 单曲覆盖（非试听 HLS/DASH/DRM 支持受限纯内存下一曲预热：`<= 1` 曲、`<= 4 MiB`、零磁盘写入；**SABR 恒禁预热与离线下载**） |
| `preferChunkedRange` / `chunkSizeBytes` | — | 渐进 HTTP(S) 流分段 `Range` 读取开关与分片字节数：`preferChunkedRange` 缺省（`null`/`true`）启用分段 `Range` 并对 `200 OK` 无感回退，设 `false` 强制单次无界 `GET`；`chunkSizeBytes` 钳位 **`[256 KiB, 4 MiB]`**（默认 **`1 MiB`**；SABR 恒关闭） |
| `expiresInSec`, `quality`, `mimeType`, `bitrateBps`, `sampleRateHz`, `bitDepth` | `expires`, `contentType`, `bitrate`/`br`/`bitrateKbps`(×1000), `sampleRate`/`sr`, `bitsPerSample` | 有效期（常规默认 600s，SABR 必填 `>= 10s` 上限 `21600s`）与信号路径元数据 |

- **完整缓存直通与歌词延迟预载**：当渐进流已 **100% 完整命中 `SimpleCache`** 时，播放直接读本地缓存并绕过 `getMediaSource`（仅 15s 局部预载绝不绕过）；自动歌词预载延迟至播放器进入 `STATE_READY` 后触发，避免首帧与取流争抢带宽。

- **`acquireDrmLicense(request)`**：当 `drm.usePluginLicenseHook === true` 时**必须导出**（否则报 `UNSUPPORTED`）。Widevine 设备激活（Provisioning）始终由宿主原生执行，绝不调用此钩子；仅歌曲密钥挑战路由至此。`request = { scheme, keyRequestBase64, defaultUrl, requestType, context, licenseUrl?, keyServerUrl?, initDataBase64?, keyIds? }`，返回 Base64 字符串或 `{ licenseBase64 | license }`（全程脱敏不打日志；`cbcs` 全零 `default_KID` 宿主自动从 PSSH 回退替换）。

### 3.3 歌词契约 `getLyric(musicItem)`

返回 `LyricResult | null`（播客单集无字幕时**直接返回 `null`** 触发 Show Notes 展示 `episodeDescription`）：
1. **`lines`**（优先级 1，**毫秒**结构化逐字 JSON）：`[{ startMs(start|time), endMs(end|dur), text?, translation?(tlyric), words?: [{ startMs(start), endMs(end|dur), text(word) }] }]`（英文词间空格留在 `text` 末尾，如 `"Glass "`）。
2. **`rawYrc`**（优先级 2，别名 `yrc`）：`[lineStartMs,dur](wordStartMs,dur,0)词`。
3. **`rawLrc`**（优先级 3，别名 `lrc`）：LRC / Enhanced LRC（支持 `v1:`/`v2:`/`bg:`）/ TTML / SRT / 纯文本。
4. **`translation`**（别名 `tlyric`）：标准 LRC 译文，按最邻近时间戳合并（最大容差 **`±600 ms`**）。

### 3.4 全量 49 项运行时钩子总表（`page` 均从 1 起；`isEnd` 缺省 `true`，空数组强制 `true`，禁重复末页）

| 分类（49 项） | 钩子签名与返回契约 |
| :--- | :--- |
| **搜索与联想（2）** | `search(query, page, type)` → `{ isEnd?, data: Item[] }`（内置 6 类型或 `customSearchTypes[].id`）；`getSearchSuggestions(query)` → `string[]` 或 `{ data\|suggestions\|items }`（最多 20 条） |
| **发现与榜单（4）** | `getRecommendSheetTags()` → `{ pinned?: Tag[], data?: { title, data: Tag[] }[] }`；`getRecommendSheetsByTag(tag, page)` → `{ isEnd?, data: SheetItem[] }`（首页默认传 `{ id: "", title: "默认" }`）；`getTopLists()` → `{ title, data: SheetItem[] }[]`；`getTopListDetail(item, page)` → `{ isEnd?, total?, topListItem?, musicList\|data: MusicItem[] }` |
| **详情、导入与分享（9）** | `getAlbumInfo(album, page)` → `{ isEnd?, total?, albumItem?, musicList\|data }`；`getMusicSheetInfo(sheet, page)` → `{ isEnd?, total?, sheetItem?, musicList\|data }`；`getArtistWorks(artist, page, type: "music"\|"album")` → `{ isEnd?, artistItem?\|artist?, data }`（可选 `artistItem`/`artist` 回填艺人头像与元数据；作品 `originalReleaseDate`/`releaseDate`/`date` 按 `YYYY` / `YYYY-MM` / `YYYY-MM-DD` 保留原始精度不虚构月日）；`getArtistInfo(artist)` → `{ biography?\|bio?, similarArtists?: ArtistItem[], musicBrainzId?, externalUrl?\|lastFmUrl?, avatar?\|portraitUrl?\|artwork?\|picUrl?, artistItem?\|artist?, heroImages?\|heroImage?, aliases?\|aliasNames?, region?, genres?, origin?, birthDate?, latestRelease?, featuredRelease?, topSongs?, actions? }` 或 `null`（简介自动去 HTML 实体净化，`externalUrl`/`lastFmUrl` 仅接受 `http(s)://`，头像/头图 `//` 自动补 `https:`）；`getArtistSections(artist)` → `ArtistSectionSpec[]` 或 `{ sections\|data?, latestRelease?, featuredRelease?, heroImages? }`（声明式艺人页栏目，未知 `itemType` 自动跳过，空终态栏目自动收起）；`getArtistSectionItems(artist, sectionId, pageOrCursor)` → `{ items\|data\|musicList, itemType?, nextPage?, nextCursor?, isEnd?, hasMore? }`（支持 1-based 页码或游标按栏独立翻页）；`importMusicSheet(urlLike)` → `MusicItem[]` 或 `{ id?, title?, coverImg?, sheetItem?, musicList\|data }`；`importMusicItem(urlLike)` → `MusicItem`；`getShareLink(itemType, item)`（别名 `getShareUrl`，`itemType` 为 `"song"\|"album"\|"playlist"\|"artist"\|"podcast"\|"podcast_episode"`）→ `http(s)://` 字符串或 `{ url, title?, text? }`（拒绝非 `http(s)` 协议；未导出或返回空时自动回退实体 `shareUrl`/`webUrl`/`externalUrl`） |
| **流、DRM 与歌词（4）** | `getMediaSource(item, quality, options)`；`acquireDrmLicense(req)`；`getAvailableQualities(item)` → `string[]` \| `{ qualities\|data }` \| `Record`（未导出读 `item.qualities`）；`getLyric(item)` |
| **认证状态（2）** | `getAuthStatus()` → `{ loggedIn, account?, message? }`；`logout()`（另在 `module.exports.qrAuth` 导出 `{ createQr, pollQr }`） |
| **账号曲库、云队列与日推（10）** | `getUserPlaylists(page)` → `{ isEnd?, likedPlaylist\|liked?, created?, subscribed? }` 或扁平数组；`getUserLikedSongs(page)`；`getUserLikedSongIds()` → `string[]`\|`{ ids\|data }`；`getUserSavedAlbums(page)`；`getUserFollowedArtists(page)`；`getUserRecentSongs(limit /* 1..500 */)`；`getDailyRecommendSongs()` → `MusicItem[]`\|`{ title?, subtitle?, dateLabel?, reasonBySongId?, data\|songs\|musicList }`；`getDailyRecommendPlaylists()`；`getPersonalFm()`；`getPlayQueue()` → `{ entries\|entry\|songs: MusicItem[], currentIndex?, currentSongId\|current?, positionMs\|position?, changedEpochMs\|changed?, changedBy? }` 或 `null` |
| **双向写入（11）** | `setSongLiked(item, liked)`；`setSongRating(item, rating /* 0..5, 0 清除 */)` → `bool`\|`{ ok, message? }`；`savePlayQueue({ songs, songIds, currentIndex?, currentSongId?, positionMs })` → `bool`\|`{ ok, message? }`；`checkCollectionSaved(type: "sheet"\|"album"\|"artist"\|"podcast", item)` → `bool`\|`{ saved\|isSub\|followed\|subscribed\|subed }`；`setCollectionSaved(type, item, saved)`；`createPlaylist({ title, description?, isPrivate })` → `SheetItem`\|`{ ok?, playlist\|sheetItem?, message? }`；`deletePlaylist(sheet)`；`addSongsToPlaylist(sheet, items)`；`removeSongsFromPlaylist(sheet, items)`；`renamePlaylist(sheet, newTitle)`；`reorderPlaylistTracks(sheet, fromIdx, toIdx)`（0-based）。写入失败返回 `false` 或 `{ ok: false, message? }` 触发回滚 |
| **一级播客（4 · v2.0.36+）** | `getPodcastInfo(podcast, page, { sortOrder: "newest"\|"oldest" })` → `{ isEnd?, podcastItem\|podcast?, data\|episodes\|musicList, totalCount\|total? }`；`getPodcastEpisodes(podcast, page, opts)`（可选，未导出回退 `getPodcastInfo`）；`getUserSubscribedPodcasts(page)`；`getRecommendPodcasts(page)`（自动注入主页货架 `"plugin_recommend_podcasts"`） |
| **灵活扩展（3 · v2.0.36+）** | `getLibrarySections()` → 动态覆盖 `librarySections`（须用 `env.t()` 翻译）；`getLibrarySectionItems(sectionId, page)` → `{ isEnd?, totalCount\|total?, data\|items\|musicList }`；`getHomeSections()` → `HomeSection[]` 或 `{ replaceDefault?: bool, heroItems?: Item[] (<=6), sections\|data?: HomeSection[] }` |

### 3.5 一级播客护栏（v2.0.36+）

- **自动激活**：`supportedSearchType` 含 `"podcast"`/`"podcast_episode"` 或导出 4 个播客钩子之一即激活。单集自动绕过 LX 增强器、禁用 Crossfade/Scrobble、启用 `-15s/+30s`、最高 `3.0×` 倍速、断点续播与 Show Notes。
- **付费/锁集占位语音拦截（必做）**：上游返回 HTTP 200 短提示语音时，**严禁当作整集返回**（会污染磁盘缓存与续播进度）；不可播锁集直接抛 `UNAVAILABLE`，合法试听标 `isPreview: true, audioByteCachePolicy: "no-store"`。

### 3.6 灵活插件扩展框架（v2.0.36+）

- **6 项规范实体类型 `PluginItemType`**：`"song"`（默认）、`"album"`、`"artist"`、`"playlist"`、`"podcast"`、`"podcast_episode"`。
- **自定义资料库栏目 `librarySections`（最多 12 项）**：`{ id, title, subtitle?, icon?, itemType?, requiresAuth?, showInFavorites?, supportsPlayAll? }`，须导出 `getLibrarySectionItems`。17 枚合法 `PluginIconToken`：`cloud`, `radio`, `mic`, `headset`, `disc`, `music`, `folder`(默认), `sparkles`, `clock`, `heart`, `list`, `star`, `bookmark`, `flame`, `globe`, `layers`, `download`（未知令牌降级 `folder` 并报警告）。
- **隐藏内置分类 `hiddenLibraryCategories`**：`"playlists"`, `"favorites"`, `"songs"`, `"albums"`, `"artists"`, `"podcasts"`。
- **自定义搜索标签 `customSearchTypes`（最多 6 项，别名 `customSearchTabs`）**：`{ id, title, itemType? }`，`id` 严禁与 17 个内置键/别名冲突（不区分大小写）：`music`, `song`, `track`, `album`, `artist`, `singer`, `sheet`, `playlist`, `podcast`, `radio`, `djradio`, `show`, `voicelist`, `podcast_episode`, `episode`, `voice`, `program`。
- **声明式主页 `getHomeSections()`**：每栏 `{ id?, title, subtitle?, itemType? /* 默认 "playlist" */, items|data /* <=20 项，单项可覆写 itemType/eyebrow/subtitleOverride */ }`。`replaceDefault: false`（默认）追加或按同 `id` 原地覆写默认货架；`true` 整页替换（仍保留日推与默认 Hero 防留白）。建议为每个栏目提供稳定的 `id`，以便用户的自定义插件主页排序在插件更新后持久保留。

### 3.7 标准结构化错误码（14 项 `PluginErrorCode`）

抛出带 `err.code`（及可选 `err.httpStatus` / `err.retryAfterMs` / `err.unknownRecovery`）的 `Error`（大小写不敏感，`-` 转 `_`，内置常见同义别名自动归一），在主页、搜索、详情、自动化工具与**全屏播放页错误栏**均完整透传，绝不塌陷为泛化错误：
- **限流上报约定**：上游返回 HTTP `429` 或业务风控限流时，抛出 `err.code = "RATE_LIMITED"` 并附带 `err.httpStatus` 与 `err.retryAfterMs`（毫秒）；若上游未给出明确恢复时间，设 `err.unknownRecovery = true`（省略 `retryAfterMs`），宿主会立即进入进程级冷却并停止自动重试。
- **可一键引导修复**：`AUTH_REQUIRED`（未登录 → 一键登录） · `AUTH_EXPIRED`（凭据过期 → 一键重登） · `VERIFICATION_REQUIRED`（需二次验证/风控挑战 → 一键打开网页验证） · `STREAM_PROTECTION_REQUIRED`（上游流保护/完整性校验拒播 → 引导重验会话或更新插件） · `SETUP_REQUIRED`（缺必填参数 → 直拉参数页）。
- **明确分类提示**：`SUBSCRIPTION_REQUIRED`（需会员/订阅） · `GEO_RESTRICTED`（地区受限） · `RATE_LIMITED`（429/风控限流） · `UNAVAILABLE`（版权/锁集/下架不可用） · `UNSUPPORTED`（不支持的格式/直播/宿主版本不足） · `NETWORK`（网络或白名单拦截） · `TIMEOUT`（超时） · `INVALID_RESPONSE`（响应或 SABR 配置无效） · `SCRIPT_ERROR`（脚本内部错误）。

---

## 4. 三态认证契约（原生 Mochi 登录 UI）

1. **`userVariables`（参数与凭据表单）**：支持 `type`: `"text"`(默认) / `"password"`(或 `secret: true`) / `"boolean"`(存为 `"true"`/`"false"`) / `"select"`(`options`: `string` 或 `{ value, label }`)，及仅限 `https://` 的 `helpUrl`(别名 `link`)。脚本通过 `env.getUserVariables()` 同步读取；若声明了 `webAuth.cookieDomains`，保存时自动同步 Cookie 字段至 `CookieJar`。
2. **`webAuth`（隔离 WebView 提取）**：`{ loginUrl (必填), userAgent?, cookieDomains?, requiredCookies?, captureCookies?, targetCookieVariable?, successUrlPatterns?, autoCapture?, hint? }`。每次开关自动清空系统 WebView Cookie/Storage、阻断非 `http(s)://` 外跳并把 SSO/OAuth 弹窗（`window.open`）安全收拢到同一隔离 WebView。缺省 `userAgent` 时宿主自动剥离 `; wv` 与 `Version/4.0` 防止 OAuth 拒登，并在提取 Cookie 时同步保存当次会话的 `User-Agent` 与 `Accept-Language` 供后续插件请求沿用，同时先清空旧账号 Cookie（防串号）再写入新 Cookie。多步 SSO/2FA/账号选择流程可配 `successUrlPatterns`（前缀/子串/`*` 通配）或设 `autoCapture: false` 防止中途误提取。`cookieDomains` **强烈建议只填单一公共父根域**（如 `["example.com"]`）。
3. **`qrAuth`（本地二维码与五态轮询）**：`plugin.json` 配 `{ pollIntervalMs? (>=500, UI 下限 1000, 默认 2000), hint? }`，JS 导出 `qrAuth: { createQr, pollQr }`：
   - `createQr()` → `{ key, qrUrl (纯端侧编码，最大 520 UTF-8 字节), expiresInSec? }`。
   - `pollQr(key)` → `{ status: "WAITING" | "SCANNED" | "EXPIRED" | "AUTHORIZED" | "ERROR", message?, account?: { id?, nickname?, name?, avatarUrl?, avatar?, vipLabel? }, cookies?: Record<string,string>, cookieHeader?, cookieDomains?, userVariables? }`。
   - **防假阳性**：`AUTHORIZED` 仅在返回 `account`、`getAuthStatus().loggedIn === true` 或写入 Cookie 满足 `webAuth.requiredCookies` 时生效，否则转 `ERROR`。
   - **匿名防风控铁律**：`createQr`/`pollQr` 所有请求**必须设 `withCredentials: false, saveResponseCookies: false, headers: { Cookie: "" }`**；解析 `headers['set-cookie']` 跳过空值与 `Max-Age=0` 取最后一条有效值；`cookieDomains` 仅写单一父根域。
4. **`getAuthStatus()` 与 `logout()`**：账号头像/昵称/会员标签由 `getAuthStatus()` 和 `pollQr()` 返回（无独立 `getUserInfo` 钩子）；`logout()` 执行后宿主强制清空 CookieJar、`userVariables`、快照与流缓存。

---

## 5. LX Music v2.0+ 高音质流解析增强器（`globalThis.lx`）

- **识别**：`.zip` 在 `plugin.json` 设 `"kind": "lx_enhancer"`；单文件 `.js` 不导出 `platform` 且调用 `lx.send(lx.EVENT_NAMES.inited, payload)` 或 `lx.on(lx.EVENT_NAMES.request, fn)`（头部前 4096 字符 JSDoc `@name`/`@description`/`@version`/`@author`/`@homepage`/`@minHostVersion`）。
- **核心 API**：`lx.EVENT_NAMES`（`request`/`inited`/`updateAlert`）、`lx.version`（`'2.0.0'`）、`lx.env`（`'mobile'`）、`lx.currentScriptInfo`、`lx.on('request', async ({ source, action, info }) => ...)`、`lx.send('inited', { minHostVersion?, audioByteCachePolicy?, networkPolicy?, requestHeaders?, sources: { [key]: { name, type: 'music', actions: ['musicUrl','lyric'?], qualitys: ['128k','320k','flac','flac24bit'] } } })`。
- **工具**：`lx.request(url, opts, cb)`（返回 `cancel()`）、`lx.utils.buffer.{from, bufToString}`、`lx.utils.crypto.{aesEncrypt, rsaEncrypt, randomBytes, md5}`、`lx.utils.zlib.{inflate, deflate}`（返回 `Promise<Buffer>`，支持 zlib/raw deflate/gzip，上限 8 MiB）。
- **源键与降级**：按 `musicItem.lxSource`/`source` 匹配 `sources`，档位沿 `flac24bit→flac→320k→128k` 回落；失败无感回退主音源；播客单集自动跳过增强器。

---

## 6. 并发控制、高优先通道与防风控（`requestPolicy`）

宿主内置多层防护与调度：每插件独立并发信号量（默认 3，钳位 `1..8`）、**三级优先通道**（`HIGH` 播放/鉴权 > `NORMAL` 交互浏览/歌词 > `LOW` 后台自动化，保留专属高优槽位）、**引用计数取消传播的宿主级单飞去重**（同曲同档取流/取歌词合并，全部等待者取消时级联取消在途执行）以及**完整 `Retry-After` 冷却执行**——宿主完整尊重上游 HTTP 429 或插件上报的 `Retry-After` 冷却时长（绝不截断缩短），当剩余冷却时间超过单次任务等待上限时立即快速失败并回传 `retryAfterMs`，无恢复时间（`unknownRecovery: true`）时立即停止自动重试并阻止冷却期内隐式刷新。可通过 `requestPolicy` 细调 `maxConcurrentRequests`、`minRequestIntervalMs`（交互基线 `0..5000`，更严格声明按原值生效；后台自动化额外叠加保守间隔下限）、`respectRetryAfter`、`allowPreload`、`allowDownload` 与 `maxPlaylistBatchSize`（歌单批量写入单批曲目上限，钳位 `1..100`，默认 `25`）。列表页严禁 `Promise.all` 批量预调 `getMediaSource`。

---

## 7. 沙箱内置依赖垫片（Shims）与全局对象

- **内置 `require(...)`（自动去 `node:` 前缀）**：
  - `axios`：完整请求/实例/拦截器替代品，支持 `baseURL`/`headers`/`params`/`data`（含二进制 `Uint8Array`/`ArrayBuffer`）/`responseType`（`json`/`text`/`arraybuffer`/`bytes`/`uint8array`）/`timeout`/`maxRedirects: 0`/`validateStatus`/`signal`/`withCredentials`/`saveResponseCookies`/`X-WeiloX-Replace-Cookie`，响应 `headers['set-cookie']` 为 `string[]`。
  - `crypto-js`（Java JCA 原生实现）：`MD5`/`SHA1`/`SHA256`/`SHA384`/`SHA512`、`Hmac*`、`PBKDF2`（上限 500k 轮）、`AES`（模式 `CBC`/`ECB`/`CTR`/`CFB`/`OFB`/`GCM`；填充 `Pkcs7`/`NoPadding`/`ZeroPadding`/`Iso10126`/`Iso97971`）、`enc.{Utf8,Hex,Base64,Base64url,Latin1}`、`format.{OpenSSL,Hex}`、`lib.{WordArray,CipherParams}`、`algo.*`；以及 **19 个精确子路径**：`crypto-js/{md5,sha1,sha256,sha512,hmac-md5,hmac-sha1,hmac-sha256,hmac-sha512,aes,enc-utf8,enc-hex,enc-base64,enc-latin1,mode-cbc,mode-ecb,mode-ctr,pad-pkcs7,pad-nopadding,pad-zeropadding}`。
  - `cheerio`（Jsoup 原生，单次最多 32 份文档）：`load`、选择器与常用遍历/取值方法。
  - `qs` / `querystring`、`he`、`dayjs`、`big-integer`（ES2020 `BigInt`）、`buffer`（`{ Buffer }`）、`url`（`{ URL, URLSearchParams }`）。
- **全局对象**：`env`（`os`, `language`, `userAgent`, `acceptLanguage`, `getUserVariables()`, `t()`, `storage`, `cookies.{get,getHeader}`）、`fetch`（HLS/DASH MIME 按 UTF-8 文本解码，支持二进制 `body` 与 `bytes()`/`arrayBuffer()`）、`Headers`（含 `getSetCookie()`）、`Response`、`AbortController` / `AbortSignal`（含 `.abort`/`.timeout`）、`Buffer`、`URL`（`hostname` 规范小写）/ `URLSearchParams`、`TextEncoder` / `TextDecoder`、`atob` / `btoa`、`setTimeout` / `clearTimeout`（`0..5000 ms`，最多 64 个）、`process`（`env`/`version`/`platform`/`nextTick`）、`console`（`log`/`info`/`warn`/`error`/`debug`，单次调用保留最近 64 条、单条上限 **1024 字符**并自动归入宿主诊断日志）、`__filename` / `__dirname`、`lx`（含原生 `lx.utils.zlib.{inflate, deflate}`）。
- **明确禁用 / 不存在**：`fs`、`path`、`os`、`child_process`、`cluster`、`vm`、`worker_threads`、`stream`、`events`、`zlib`（`require('zlib')` 不可用；需要解压可用 `lx.utils.zlib` 或纯 JS 实现）、`net`、`tls`、`http`、`https`、`dns`、`dgram`、Node 原生 `crypto`、`XMLHttpRequest`、`WebSocket`、`ReadableStream`、`window`、`document`、`localStorage`、`sessionStorage`、`navigator`、`crypto.subtle`、`setInterval`/`clearInterval`。

---

## 8. 校验打包工具链、故障排查与交付自检

### 8.1 命令行校验与打包（完整模板见 [`docs/plugin-sdk/demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json)）

```bash
# 1. Node 语法与 JSON 预检（无需宿主仓库）
for f in my-plugin-pkg/src/*.js; do node --check "$f"; done
node -e 'JSON.parse(require("fs").readFileSync("my-plugin-pkg/plugin.json","utf8"))'

# 2. 纯命令行打包（plugin.json 位于 ZIP 根目录）
(cd my-plugin-pkg && zip -r -X ../my-plugin.zip plugin.json icon.png locales src -x "*.DS_Store" "*__MACOSX*" "*Thumbs.db")

# 3. WeiloX 真实 JVM QuickJS 沙箱离线校验（支持目录、.zip/.wlxplugin、.js；默认读取 app/build.gradle.kts 宿主版本，可用 -PhostVersion=<semver> 覆盖）
./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -Plang=zh-CN --no-daemon

# 4. 离线 JVM 契约测试（与设备端共享 PluginTestRunReport JSON 契约，校验真实导出钩子与策略边界；支持 -PoutputReport=<file> 与 -Pjson=true）
./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -Plang=zh-CN --no-daemon

# 5. 校验并确定性打包 .zip（有错误自动拒绝打包）
./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip --no-daemon

# 6. 可选 TypeScript / 第三方纯 JS 库 esbuild 打包（保持内置垫片 external）
npx esbuild src/index.ts --bundle --platform=neutral --format=cjs --target=es2020 \
  --external:axios --external:crypto-js --external:cheerio --external:qs --external:querystring \
  --external:he --external:dayjs --external:big-integer --external:buffer --external:url \
  --outfile=dist/src/index.js
```

> [!TIP]
> **真机自动化插件测试（ADB / Loopback MCP）**：完成离线 `verifyPluginScript` / `testPluginContract` 后，可直接通过 `plugin.*` 工具（`plugin.list`、`plugin.inspect`、`plugin.capabilities`、`plugin.test.run`、`plugin.test.suite`、`plugin.test.report`、`plugin.logs` 等）在 Release APK 真机上执行全 49 项主音源钩子 + 2 项 LX 动作的契约/运行期/集成自动化测试、不透明 `entityRef` 链式实体流转、带自动上下文恢复的真实播放验证以及 `PluginLyricsParseInspector` 宿主歌词解析核对。详见 **[插件自动化测试指南 (`PLUGIN_TESTING_GUIDE.md`)](./PLUGIN_TESTING_GUIDE.md)**。

### 8.2 原生无线 / USB ADB 插件安装、校验与同版本热重载

WeiloX 暴露原生 `ContentProvider` 通道（Authority：`com.amplayer.navidrome.plugins`，即 `${applicationId}.plugins`），支持通过 USB 或 Android 无线调试将本地 `.js` / `.zip` / `.wlxplugin` 二进制包直接管道写入设备完成干跑校验（`preview`）、安装或同版本热重载，并查询脱敏的结构化 JSON 结果。完整会话与预授权规则见 [ADB 自动化与诊断指南](./ADB_AUTOMATION_GUIDE.md)。

#### 端点与前提条件

| 端点 URI | 模式 | 行为 |
| :--- | :--- | :--- |
| `content://com.amplayer.navidrome.plugins/v1/preview/<REQ_ID>` | 写入 (`w`) | 上传二进制包执行静态与沙箱预检，**不修改**任何已安装插件。 |
| `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>` | 写入 (`w`) | 上传二进制包执行预检，按安全策略自动更新或唤起本机人工确认框。 |
| `content://com.amplayer.navidrome.plugins/v1/preview/<REQ_ID>/result` | 只读 (`r`) | 读取预检 JSON 结果（纯只读，可安全轮询）。 |
| `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>/result` | 只读 (`r`) | 读取安装/热重载 JSON 结果（纯只读，**绝不重复触发安装**）。 |

- **身份与会话门槛**：仅接受 `adb shell`（UID `2000`）调用，且须存在活跃的 ADB 测试会话并已开启 `plugin_install` 权限（在 **设置 → 系统 → ADB 测试会话** 手动启动，或开启预授权后通过 `start_session` 自动启动）。
- **请求 ID 与体积上限**：`<REQ_ID>` 须满足 `^[A-Za-z0-9._-]{1,64}$`（不可为 `.` 或 `..`），同一 ID 不可复用（冲突返回 `request_id_conflict`），结果保留 15 分钟（过期返回 `request_expired`）；单文件 `.js` 上限 **2 MiB**，`.zip`/`.wlxplugin` 原始归档上限 **4.25 MiB**（`4,456,448` 字节），禁止空负载。

#### 可复制命令（Bash/zsh 与 Windows CMD）

多设备环境一律显式传 `-s <SERIAL>`：

```bash
# Bash / zsh：发现设备（或先通过无线调试 adb pair / adb connect 连接）
adb devices -l

# 若已在本机开启预授权且允许 plugin_install，可直接拉起会话（设备须解锁且 WeiloX 位于前台）
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start_session \
  --extra scopes:s:ui_read_nav,diagnostics,plugin_install

# 1. 干跑预检（不安装、不改动现有插件）
REQ_ID="preview-$(date +%s)"
cat my-plugin.zip | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/preview/${REQ_ID}"
adb -s <SERIAL> shell content read \
  --uri "content://com.amplayer.navidrome.plugins/v1/preview/${REQ_ID}/result"

# 2. 安装或同版本热重载（支持 .zip / .wlxplugin / .js）
REQ_ID="install-$(date +%s)"
cat my-plugin.zip | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/install/${REQ_ID}"
adb -s <SERIAL> shell content read \
  --uri "content://com.amplayer.navidrome.plugins/v1/install/${REQ_ID}/result"
```

```cmd
REM Windows CMD：二进制重定向（使用 < 重定向文件流，勿用 echo）
set REQ_ID=preview-001
adb -s <SERIAL> exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/preview/%REQ_ID%" < my-plugin.zip
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.plugins/v1/preview/%REQ_ID%/result

set REQ_ID=install-001
adb -s <SERIAL> exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/install/%REQ_ID%" < my-plugin.zip
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.plugins/v1/install/%REQ_ID%/result
```

#### Agent 判定 JSON 契约与错误规则

`/result` 端点返回 `schemaVersion: 1` 的脱敏 UTF-8 JSON（**绝不包含脚本源码、Cookie、令牌、请求头值或 `userVariables` 明文**）：

- **核心字段**：`schemaVersion`、`requestId`、`ok`、`status`、`pluginId`、`previousVersion`、`version`、`contentSha256`、`contentChanged`、`enabled`、`securityDelta`（`{ requiresReconfirmation, triggers }`）、`warnings`、`errorCode`、`failedStage`（`auth` / `upload` / `validate` / `preview` / `confirmation` / `install`）、`hint`（如 `app_not_in_foreground`、`awaiting_user_confirmation`）。
- **成功状态（`ok: true`）**：`installed`（首次安装完成）、`updated`（已覆盖更新并热重载）、`unchanged`（`contentSha256` 与已装版本完全一致，零重装、零打断播放）、`validated`（`preview` 预检通过）。
- **等待或失败状态（`ok: false`）**：
  - `confirmation_required`：需要本机人工点击确认框；若 `hint` 为 `app_not_in_foreground`，先将 WeiloX 切回前台再请用户确认，随后轮询同一 `/result` URI 直至终态。
  - `rejected_by_user`：用户取消了安装确认。
  - `request_expired`：请求超过 15 分钟 TTL 已过期，需使用新 `<REQ_ID>` 重试。
  - `failed`：按 `errorCode` 与 `failedStage` 排障（常见：`session_inactive`、`scope_denied`、`invalid_request_id`、`request_id_conflict`、`payload_empty`、`payload_too_large`、`preview_failed`、`install_failed`、`upload_failed`、`upload_timeout`、`session_revoked`）。

#### 同版本热重载机制

- 宿主按安装版本号目录与 `contentSha256` 原子提交插件更新：
  - 若新包 `contentSha256` 与已装插件完全一致，立即短路返回 `status: "unchanged"`、`contentChanged: false`，不重启沙箱、不清空快照、不中断播放。
  - 若 **`version` 字符串不变但 `contentSha256` 发生变化**，宿主会自动取消该插件在途任务、清理快照与流缓存，保留既有 `srcUrl` 与 LX 增强器启用状态，并立刻触发插件首页与曲库 UI 强制刷新，开发联调无需反复递增 `version`。

#### 五类强制人工复核安全触发器（`PluginSecurityTrigger`）

即使插件已加入开发期自动更新白名单，只要新包触发以下任意一项，宿主都会强制弹出人工确认框（`securityDelta.requiresReconfirmation = true`）：

1. **`network_scope_expanded`**（`NETWORK_SCOPE_EXPANDED`）：新增出站域名、取消域名白名单，或放宽 `allowPrivateNetwork`。
2. **`sensitive_capability_or_headers_added`**（`SENSITIVE_CAPABILITY_OR_HEADERS_ADDED`）：变更插件 `kind`、扩展声明式 `requestHeaders`，或新增认证/写操作/委托 DRM 等敏感能力。
3. **`auth_method_changed`**（`AUTH_METHOD_CHANGED`）：修改 `webAuth`、`qrAuth` 或敏感/机密 `userVariables` 定义。
4. **`version_downgrade`**（`VERSION_DOWNGRADE`）：新包语义化版本低于当前已安装版本。
5. **`source_conflict`**（`SOURCE_CONFLICT`）：已装插件绑定了远程 `srcUrl`，而新包来自本地或指向不同 URL。

#### 预授权下的跨重启开发插件自动更新

- 首次安装或触发安全复核时，本机确认框提供 **仅本次安装**、**本次会话允许更新**、**允许跨重启自动更新**（仅在开启 ADB 自动启动预授权时显示）与 **取消**。
- 选择 **允许跨重启自动更新** 后，该 `pluginId` 会写入应用私有 `noBackupFilesDir` 预授权白名单（不进入 Android 自动备份或 WeiloX 备份 v5）；后续只要处于活跃会话、启用 `plugin_install` 且未触发上述 5 类安全变更，即可静默热重载。
- 开发者可随时在 **设置 → 系统 → ADB 测试会话** 点击单个插件标签单独撤销，或点击 **撤销自动启动授权** 一键清空并立即结束当前会话。

### 8.3 运行时诊断日志导出与自动脱敏（远程排障）

- **自动采集范围**：宿主环形缓冲（最近 `1,500` 条，滚动持久化于应用缓存目录约 `1 MiB`，`.log` 导出时间线预算对齐为 `768 KiB` 并支持全分类错误锚定窗口，跨重启与沙箱异常保留）持续采集 JS `console.{log,info,warn,error,debug}`、沙箱绑定/超时/方法异常、HTTP 状态码/耗时/白名单与 SSRF 拦截/429 冷却、认证流程摘要、流解析与 **SABR 会话（按关联 ID 记录状态与阶段）**、DRM 阶段/HTTP 状态与 ExoPlayer 播放/解码回退事件；报告头部自动附带宿主版本、Android/设备/ABI、`DeviceAudioCapabilities`（Widevine/ClearKey、`SabrSupport: v1` 容器列表、Atmos/EAC3/AC3/ALAC/FLAC 支持）及已装插件清单。
- **零泄密脱敏规则**：入库与导出双重脱敏，自动将敏感请求头（`Authorization`、`Cookie`、`Set-Cookie`、`Media-User-Token`、`Music-User-Token`、`X-API-Key` 及各类 auth/token/session/visitor 头）、URL 敏感查询参数、`Bearer`/`Basic` 令牌、JWT、Cookie 键值对及 **SABR 敏感字段**（`videoPlaybackUstreamerConfig`、`ustreamerConfig`、`poToken`、`playbackCookie`、`reloadContext`、`reloadToken`、`sabrContext` 等）替换为 `[REDACTED len=N]`；`userVariables` 仅输出键名与 `SET`/`EMPTY` 状态，绝不输出明文值。
- **用户导出入口**：
  - 单插件排障：**音源管理 → 插件详情 → 诊断日志**（一键分享 `.log` 文件、SAF 保存到本地文件、清空该插件日志）。
  - 全局排障：**设置 → 系统 → 导出全部插件运行日志**（一键分享、保存到文件或清空全部日志）。

### 8.4 高频故障速查

| 现象 / 错误 | 根因与修复 |
| :--- | :--- |
| ZIP / `plugin.json` 被拒 | 检查 `schemaVersion: 1`、非空 `name`、图标魔数与 `<= 128 KiB`、解压 `<= 4 MiB`、文件 `<= 64`、无禁止后缀与 `..` |
| 升级 `.zip` 后登录态丢失 | 省略 `id` 并保持 `name` 与原单文件 `platform` 完全一致（或保持显式 `id` 不变） |
| `WATCHDOG_*_TIMEOUT` / `OOM` | 同步计算超 3s 改用 `cheerio`/`crypto-js`；总耗时超 20s 合并并行请求；启用分页防 8 MiB 响应超限 |
| 跨调用全局变量丢失 | 每次调用为全新 VM；持久化改用 `env.storage`，曲目私有数据挂实体经 `sourcePayloadJson` 透传 |
| 时长放大 1000 倍或为 0 | `MusicItem.duration` 传**秒**（`> 36000` 按 ms）；`PodcastEpisodeItem.duration` 传**整数秒**（`> 86400` 按 ms） |
| 切 Hi-Res 仍拿无损 / 译文不显示 | `getMediaSource` 优先读 `options.qualityTier || options.maxTier`；译文时间戳对齐 `±600 ms` 内或内联 `lines[].translation` |
| 扫码风控或假阳性 | 扫码请求必设 `withCredentials: false, saveResponseCookies: false, headers: { Cookie: "" }`；`cookieDomains` 仅单一父域 |
| 播客锁集播短提示语音 | 检测锁集标志/异常短时长直接抛 `UNAVAILABLE`，试听显式标 `isPreview: true, audioByteCachePolicy: "no-store"` |

### 8.5 交付前自检清单

- [ ] `plugin.json` 合法（`schemaVersion: 1`、合理 `minHostVersion`、无尾逗号/注释）、图标 PNG/WebP/JPEG `<= 128 KiB`、无禁止后缀与垃圾文件。
- [ ] `locales/zh-CN.json` 与 `locales/en.json` 键完整对齐；运行期文案全部走 `env.t(...)`，无硬编码单语种。
- [ ] `networkPolicy.allowedHosts` 完整覆盖所有 API/CDN/封面/DRM/重定向域名（无裸 `"*"`，公网保持 `allowPrivateNetwork: false`）；`requestHeaders` 无禁用传输头。
- [ ] 全部分页 1-based、末页返回 `isEnd: true` 不重复上一页；试听流标 `isPreview: true`；错误均带标准 `PluginErrorCode`。
- [ ] 本地运行 `verifyPluginScript` 与 `testPluginContract`（`zh-CN` 与 `en`）零错误零警告，未硬编码任何个人凭据。
