# WeiloX 音源插件进阶指南（流媒体/DRM/SABR、认证、扩展、垫片与排障）

> **Language / 语言**：简体中文（当前） · [English Advanced Guide (`PLUGIN_DEVELOPMENT_ADVANCED.en.md`)](./PLUGIN_DEVELOPMENT_ADVANCED.en.md)
>
> **插件开发文档导航（按用途查阅）**：
> - **进阶契约与排障（本文）**：`getMediaSource`（HLS/DASH/SABR v1/MediaDrm/多端点容灾/转码偏移跳转/分段 Range/预热）、`getLyric`（多轨 `structuredTracks`）、多实例与 `CatalogSyncFacet` 全库同步、播客与灵活 UI 扩展、三态认证与 `endpoint_list`、LX 增强器、`PerSourceTrafficBudget` 与 `requestPolicy`、沙箱内置垫片、运行诊断日志脱敏导出、高频故障速查与交付前自检。
> - **入门、清单、核心 62 钩子与 ADB 热重载**：[PLUGIN_DEVELOPMENT_GUIDE.md](./PLUGIN_DEVELOPMENT_GUIDE.md) · **自建多实例参考插件**：[`plugins/navidrome/`](../plugins/navidrome/plugin.json)
> - **插件自动化测试**：[PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md)

---

## 1. 音频流解析 `getMediaSource`、SABR v1 与 MediaDrm

- **入参**：`getMediaSource(musicItem, quality, options)` 中 `quality` 为 MusicFree 4 档（`low`/`standard`/`high`/`super`）；第 3 参 `options` 含 `{ qualityTier, maxTier, forceRefresh, deviceAudioCapabilities, excludeCodecs, preferCompatibleAudio, sabr?, purpose?, networkType?, transcodeProfile?, timeOffsetSec?, estimateContentLength? }`：
  - **档位上限（Ceiling）**：`const tier = (options && (options.qualityTier || options.maxTier)) || quality || "high";` — 对应 `hires`(`super`/LX `flac24bit`) → `lossless`(`super`/`flac`) → `high`(`high`/`320k`) → `standard`(`standard`/`128k`) → `low`(`low`/`128k`)，无高档顺次向下回落。
  - **`forceRefresh`**：HTTP 403/410 单次自动刷新、SABR 会话重载、解码回退或手动重试时为 `true`，须绕过短时效缓存。
  - **自建转码与用途提示**：`purpose`（`"play"` | `"download"`）、`networkType`（`"wifi"` | `"cellular"` | `"vpn"` | `"ethernet"` | `"offline"` | `"unknown"`）、`transcodeProfile`（`{ format, maxBitRateKbps }`）、`timeOffsetSec`（服务端转码偏移跳转秒数）与 `estimateContentLength`（请求估算 `Content-Length`）。
  - **本机解码/DRM 能力**：`deviceAudioCapabilities = { supportedMimeTypes, supportsDolbyAtmos, supportsAc3, supportsEac3, supportsAlac, drmSchemes, supportedSabrVersion?, sabrAudioContainers? }`；收到 `excludeCodecs`（小写 MIME 列表）或 `preferCompatibleAudio: true` 时应避开失败编码并降级通用立体声（HLS 优先返回含多音轨的 Master Playlist）。
  - **SABR 能力与重载提示（`options.sabr`）**：**仅当当前播放链路完整支持 SABR 点播音频时**下发 `{ version: 1, audioContainers: ["audio/mp4", "audio/webm"], positionMs?, reloadContextBase64?, reloadToken? }`；会话重载时会携带当前播放位置 `positionMs` 及上游 `RELOAD_PLAYER_RESPONSE` 下发的 `reloadContextBase64` 与解码后的便捷字段 `reloadToken`（此时自动跳过 LX 增强器）。
- **返回值 `MediaSourceResult | null`**：

| 字段 | 兼容别名 | 说明与默认行为 |
| :--- | :--- | :--- |
| `url`（必填） | — | `http://`、`https://` 或 `//` 音频流直链（**SABR 强制 `https://` 且过 `networkPolicy` 校验**） |
| `headers` | — | 透传 Media3 与下载器，同名键优先于 `requestHeaders` |
| `isPreview` | — | 默认 `false`；试听片段**务必设 `true`**（绕过 `SimpleCache`、禁下载、跳过预热） |
| `cacheControl` / `audioByteCachePolicy` | `urlCachePolicy` | URL 缓存策略（`drm != null`/`isPreview`/`sabr` 强制 `no-store`，短期签名 `.m3u8` 绝不落盘）与字节缓存策略（默认 `"allow"`：非 DRM 渐进流写入明文 `SimpleCache`；DRM HLS 流仅用于**独立加密密文分片缓存池**，明文 `SimpleCache` 恒禁，设 `"no-store"` 可关闭；`isPreview` 与 **SABR** 恒禁任何磁盘字节缓存） |
| `streamFormat` | `formatType` | `"progressive"` \| `"hls"` \| `"dash"` \| **`"sabr"`**（缺省按 `.m3u8`/`.mpd` 或 `mimeType` 自动识别；显式 `"sabr"` 绝不回退 `"progressive"`；未知非空值报 `UNSUPPORTED`） |
| `sabr` | — | **SABR v1 点播音频只读启动配置**（`streamFormat === "sabr"` 必填，且与 `drm` 互斥）：`{ version: 1, videoId (1..128), durationMs?, videoPlaybackUstreamerConfigBase64 (<=32 KiB), clientInfo: { clientName (>0), clientVersion, hl?, deviceMake?, deviceModel?, osName?, osVersion? }, audioFormats: [{ itag (>0), lastModified? (无符号64位十进制字符串，区分缺省与"0"), xtags?, mimeType, codecs, bitrateBps (>0), sampleRateHz?, channels?, language?, audioTrackId?, isOriginal?, isDefault(isDefaultAudioTrack)?, isDrc?, isVb? }] (1..64), poTokenBase64? (<=8 KiB), initialSabrContexts? (<=8条, <=8 KiB/条), initialPlaybackCookieBase64? (<=8 KiB) }`；强制要求显式 `expiresInSec >= 10`（上限 21600s），强制 `no-store`、`allowDownload=false`、`allowPreload=false`、`preferChunkedRange=false`，绝不落盘或记入日志；**严禁塞入原始 player JSON、浏览器 Cookie、OAuth 刷新令牌或可执行脚本** |
| `drm` | — | `{ scheme: "widevine"\|"clearkey", licenseUrl\|url?, licenseHeaders\|headers?, serverCertificateBase64\|serverCertificate?, multiSession?, usePluginLicenseHook?, context\|keyRequestContextJson? }`；`licenseUrl` 受 `networkPolicy` 校验；启用 DRM **永久禁止离线下载（`allowDownload=false`）、永久禁止明文 `SimpleCache`、绝不落盘 `.m3u8` 清单且每次播放均须在线完成合法 Widevine/MediaDrm 许可证校验**；默认放行下一曲预热（`allowPreload` 默认 `true`，显式设 `false` 关闭）与独立加密密文 HLS 分片缓存（`audioByteCachePolicy` 默认 `"allow"`，显式设 `"no-store"` 关闭，登出/切号/卸载自动清空） |
| `allowDownload` / `allowPreload` | — | 单曲覆盖：`allowDownload` 对试听、HLS/DASH、DRM 与 SABR 永久强制 `false`；`allowPreload` 默认 `true`（渐进流走 15s `CacheWriter` 预载，非试听 HLS/DASH/DRM 走下一曲预热，插件显式返回 `allowPreload: false` 可关闭；试听与 **SABR** 恒禁） |
| `cacheIdentityKey` | — | 可选缓存分区标识（清洗去空白与非法路径/控制字符，最长 `160` 字符），用于区分同一曲目不同音质/母带/变体的密文分片与流缓存键；缺省由宿主自动按源、账号哈希、曲目、音质档与去签名路径/ByteRange 推导 |
| `preferChunkedRange` / `chunkSizeBytes` | — | 渐进 HTTP(S) 流分段 `Range` 读取开关与分片字节数：`preferChunkedRange` 缺省（`null`/`true`）启用分段 `Range` 并对 `200 OK` 无感回退，设 `false` 强制单次无界 `GET`；`chunkSizeBytes` 钳位 **`[256 KiB, 4 MiB]`**（默认 **`1 MiB`**；SABR 恒关闭） |
| `expiresInSec`, `quality`, `mimeType`, `bitrateBps`, `sampleRateHz`, `bitDepth` | `expires`, `contentType`, `bitrate`/`br`/`bitrateKbps`(×1000), `sampleRate`/`sr`, `bitsPerSample` | 有效期（常规默认 600s，SABR 必填 `>= 10s` 上限 `21600s`）与信号路径元数据 |
| `endpointId` / `supportsTranscodeOffsetSeek` / `fallbackCandidates` | — | 标识来自 `env.endpoints` 的当前端点、声明服务端转码支持 `timeOffsetSec` 偏移跳转，以及多端点容灾候选项 `[{ url, endpointId?, headers? }]` |

- **完整缓存直通与歌词延迟预载**：当渐进流已 **100% 完整命中 `SimpleCache`** 时，播放直接读本地缓存并绕过 `getMediaSource`（仅 15s 局部预载绝不绕过）；自动歌词预载延迟至播放器进入 `STATE_READY` 后触发，避免首帧与取流争抢带宽。
- **`acquireDrmLicense(request)`**：当 `drm.usePluginLicenseHook === true` 时**必须导出**（否则报 `UNSUPPORTED`）。Widevine 设备激活（Provisioning）始终由宿主原生执行，绝不调用此钩子；仅歌曲密钥挑战路由至此。`request = { scheme, keyRequestBase64, defaultUrl, requestType, context, licenseUrl?, keyServerUrl?, initDataBase64?, keyIds? }`，返回 Base64 字符串或 `{ licenseBase64 | license }`（全程脱敏不打日志；`cbcs` 全零 `default_KID` 宿主自动从 PSSH 回退替换）。

---

## 2. 歌词契约 `getLyric(musicItem)`（含多轨 `structuredTracks`）

返回 `LyricResult | null`（播客单集无字幕时**直接返回 `null`** 触发 Show Notes 展示 `episodeDescription`）：
0. **`structuredTracks`**（**最高优先级 0**，多轨结构化逐字/多声部歌词，与 OpenSubsonic `getLyricsBySongId` v1/v2 对等，参考 [`plugins/navidrome/src/lyrics.js`](../plugins/navidrome/src/lyrics.js)）：`[{ lang?, kind?: "lyrics"|"translation"|"romanization", synced?, offsetMs?, displayTitle?, displayArtist?, lines: [{ startMs, endMs?, text?, translation?, romanization?, voiceAgent?, backgroundLines?, words?: [{ startMs, endMs?, text, romanization?, ruby? }] }] }]`（`kind: "romanization"` 轨道携带逐词 `words` 时自动按时间重叠对齐至主词上方，无逐词时间戳则安全回退整行音译）。
1. **`lines`**（优先级 1，单轨**毫秒**结构化逐字 JSON）：`[{ startMs(start|time), endMs(end|dur), text?, translation?(tlyric), romanization?, voiceAgent?, backgroundLines?, words?: [{ startMs(start), endMs(end|dur), text(word), romanization?(romaji|roma|pronunciation|jyutping), ruby?(furigana) }] }]`（英文词间空格留在 `text` 末尾，如 `"Glass "`；粤拼声调数字如 `nei5`/`hou2` 原样保留）。
2. **`rawYrc`**（优先级 2，别名 `yrc`）：`[lineStartMs,dur](wordStartMs,dur,0)词`。
3. **`rawLrc`**（优先级 3，别名 `lrc`）：LRC / Enhanced LRC（支持 `v1:`/`v2:`/`bg:`）/ TTML / SRT / 纯文本。
4. **`translation`**（别名 `tlyric`）与 **`romanization`**（别名 `romalrc`）：标准 LRC 译文/音译，按最邻近时间戳合并（最大容差 **`±600 ms`**）。

---

## 3. 一级播客护栏与灵活插件扩展（v2.0.36+）

### 3.1 一级播客护栏
- **自动激活**：`supportedSearchType` 含 `"podcast"`/`"podcast_episode"` 或导出 4 个播客钩子之一即激活。单集自动绕过 LX 增强器、禁用 Crossfade/Scrobble、启用 `-15s/+30s`、最高 `3.0×` 倍速、断点续播与 Show Notes。
- **付费/锁集占位语音拦截（必做）**：上游返回 HTTP 200 短提示语音时，**严禁当作整集返回**（会污染磁盘缓存与续播进度）；不可播锁集直接抛 `UNAVAILABLE`，合法试听标 `isPreview: true, audioByteCachePolicy: "no-store"`。

### 3.2 灵活插件扩展框架
- **6 项规范实体类型 `PluginItemType`**：`"song"`（默认）、`"album"`、`"artist"`、`"playlist"`、`"podcast"`、`"podcast_episode"`。
- **自定义资料库栏目 `librarySections`（最多 12 项）**：`{ id, title, subtitle?, icon?, itemType?, requiresAuth?, showInFavorites?, supportsPlayAll? }`，须导出 `getLibrarySectionItems`。17 枚合法 `PluginIconToken`：`cloud`, `radio`, `mic`, `headset`, `disc`, `music`, `folder`(默认), `sparkles`, `clock`, `heart`, `list`, `star`, `bookmark`, `flame`, `globe`, `layers`, `download`（未知令牌降级 `folder` 并报警告）。
- **隐藏内置分类 `hiddenLibraryCategories`**：`"playlists"`, `"favorites"`, `"songs"`, `"albums"`, `"artists"`, `"podcasts"`。
- **自定义搜索标签 `customSearchTypes`（最多 6 项，别名 `customSearchTabs`）**：`{ id, title, itemType? }`，`id` 严禁与 17 个内置键/别名冲突（不区分大小写）：`music`, `song`, `track`, `album`, `artist`, `singer`, `sheet`, `playlist`, `podcast`, `radio`, `djradio`, `show`, `voicelist`, `podcast_episode`, `episode`, `voice`, `program`。
- **声明式主页 `getHomeSections()`**：每栏 `{ id?, title, subtitle?, itemType? /* 默认 "playlist" */, items|data /* <=20 项，单项可覆写 itemType/eyebrow/subtitleOverride */ }`。`replaceDefault: false`（默认）追加或按同 `id` 原地覆写默认货架；`true` 整页替换（仍保留日推与默认 Hero 防留白）。建议为每个栏目提供稳定的 `id`，以便用户的自定义插件主页排序在插件更新后持久保留。

---

## 4. 三态认证契约（原生 Mochi 登录 UI）

1. **`userVariables`（参数、凭据与多端点表单）**：支持 `type`: `"text"`(默认) / `"password"`(或 `secret: true`) / `"boolean"`(存为 `"true"`/`"false"`) / `"select"`(`options`: `string` 或 `{ value, label }`) / **`"endpoint_list"`**（原生多端点路由编辑器，配合 `endpointListSpec: { maxEndpoints?, allowInsecureHttp?, supportsTofuPinning?, defaultRouteMode?: "AUTO"|"PREFER_PINNED"|"LOCK_PINNED", defaultUrlPlaceholder? }` 与 `networkPolicy.deriveHostsFromEndpointVariables: true`，支持通用自签 HTTPS TOFU 证书指纹钉扎与多实例按 `scopeKey` 隔离），及仅限 `https://` 的 `helpUrl`(别名 `link`)。脚本通过 `env.getUserVariables()` 与 `env.endpoints` 同步读取；若声明了 `webAuth.cookieDomains`，保存时自动同步 Cookie 字段至 `CookieJar`。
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

## 6. 跨通道流量预算（`PerSourceTrafficBudget`）、并发控制、多端点路由与 `CatalogSyncFacet`

- **跨通道四级流量预算（`PerSourceTrafficBudget`）**：QuickJS HTTP 代理、Media3 音频流、Coil 封面拉取与离线下载按 `ServerId` 统一共享四级优先级通道（`PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND`，默认单源 4 并发、预留播放专属槽位、下载受限于 `max(1, total - 2)`）；同时叠加沙箱侧三级优先队列（`HIGH` 播放/鉴权 > `NORMAL` 交互浏览/歌词 > `LOW` 后台自动化）、**引用计数取消传播的宿主级单飞去重**与**完整 `Retry-After` 冷却执行**（宿主绝不截断服务端冷却时长，剩余冷却超预算时立即快速失败回传 `retryAfterMs`，`unknownRecovery: true` 时停重试并抑制隐式刷新）。可通过 `requestPolicy` 细调 `maxConcurrentRequests`（`1..8`）、`minRequestIntervalMs`（`0..5000`）、`respectRetryAfter`、`allowPreload`、`allowDownload` 与 `maxPlaylistBatchSize`（`1..100`，默认 `25`）。列表页严禁 `Promise.all` 批量预调 `getMediaSource`。
- **插件只读 HTTP 磁盘缓存（`GET`/`HEAD`）**：宿主 HTTP 代理为每个 `（插件 ID + 账号作用域）` 独立隔离有界只读磁盘缓存，自动遵守上游 `Cache-Control`、`ETag`（支持 `304` 复用）与 `no-store`；严格跳过写操作（`POST`/`PUT`/`PATCH`/`DELETE`）、鉴权/登录/令牌/DRM 许可证/Scrobble 端点以及大体积音视频流响应，并在登出、切换账号/地区、清理缓存或卸载插件时立即清空对应作用域目录。
- **多端点健康路由与反馈**：声明 `endpoint_list` 后，宿主向脚本注入已按健康度与当前网络（`env.network = { type, isMetered, label }`）排好序的只读 `env.endpoints`（索引 0 为当前最佳端点），脚本在每次非 TLS 请求完成后调用 `env.reportEndpointOutcome(endpointId, { ok, latencyMs?, statusCode?, errorCode? })` 回报延迟与可达性以驱动自动故障转移。
- **能力门控全库同步（`CatalogSyncFacet`）**：仅当插件导出 `syncCatalogPage`（及可选 `getMusicFolders`/`getGenres`）时启用 `supportsFullCatalogSync = true`，宿主通过游标分页将清洗后的歌曲/专辑/艺人/歌单/星标按 `serverId`（多实例为 `plugin:<pkg>@<inst>`）镜像至 Room v18；未导出的常规流媒体插件保持 `supportsFullCatalogSync = false` 与 **0 Room 写入**。完整自建多实例参考实现见 [`plugins/navidrome/`](../plugins/navidrome/plugin.json)。
- **播放数据回传策略（`scrobblePolicy`）与生命周期**：未声明 `scrobblePolicy` 时完全沿用 Navidrome/Subsonic 默认契约（`submissionTiming: "threshold"`、`supportsNowPlaying: true`、`maxBatchSize: 50`、`minListenSeconds: 30`、`minListenRatio: 0.5`、`supportsPodcastProgress: false`、`requiresAuth: true`）。声明 `submissionTiming: "track_end"` 时，宿主仅统计有效播放时长 `playedDurationMs`（暂停、缓冲与拖动跳转不计入），达阈值后先按 `(serverId, songId, startedAtEpochMs)` 落盘本地防崩溃草稿，并在自然播完/手动切歌/停止/Crossfade/替换队列/单曲循环结束时结算唯一一次终态 `eventType: "ended"`（含 `endReason`、`endPositionMs`、`endedAtEpochMs`）；异常强杀后下次启动自动回放草稿。来源归因 `sourceContext` 仅绑定常规容器队列（`CONTINUATION`/`CURRENT`），优先插队（`UP_NEXT_PRIORITY`）自动省略 `sourceContext`，自动连播（`AUTOPLAY`）标记为 `type: "radio"` 且不携带上一容器 `sourceId`。声明 `supportsPodcastProgress: true` 后解除播客过滤，按 `podcastProgressIntervalSec`（`15..600` 秒）及暂停/切集上报 `eventType: "progress"`，播完上报 `"ended"`。离线出队按 `maxBatchSize` 与 `requestPolicy.minRequestIntervalMs` 节流并还原完整 `song` 快照与 `sourcePayloadJson`；遇到 `RATE_LIMITED` 或 `AUTH_EXPIRED`/`AUTH_REQUIRED` 时立即暂停/冷却且不消耗重试计数；用户可在 **设置 → 播放与音频** 或 **插件详情** 随时关闭全局/单插件“同步播放记录”（关闭即无痕播放，不发 `now_playing` 且不入队）。

---

## 7. 沙箱内置依赖垫片（Shims）、全局对象与诊断日志

### 7.1 内置 `require(...)` 与全局对象
- **内置 `require(...)`（自动去 `node:` 前缀）**：
  - `axios`：完整请求/实例/拦截器替代品，支持 `baseURL`/`headers`/`params`/`data`（含二进制 `Uint8Array`/`ArrayBuffer`）/`responseType`（`json`/`text`/`arraybuffer`/`bytes`/`uint8array`）/`timeout`/`maxRedirects: 0`/`validateStatus`/`signal`/`withCredentials`/`saveResponseCookies`/`X-WeiloX-Replace-Cookie`，响应 `headers['set-cookie']` 为 `string[]`。
  - `crypto-js`（Java JCA 原生实现）：`MD5`/`SHA1`/`SHA256`/`SHA384`/`SHA512`、`Hmac*`、`PBKDF2`（上限 500k 轮）、`AES`（模式 `CBC`/`ECB`/`CTR`/`CFB`/`OFB`/`GCM`；填充 `Pkcs7`/`NoPadding`/`ZeroPadding`/`Iso10126`/`Iso97971`）、`enc.{Utf8,Hex,Base64,Base64url,Latin1}`、`format.{OpenSSL,Hex}`、`lib.{WordArray,CipherParams}`、`algo.*`；以及 **19 个精确子路径**：`crypto-js/{md5,sha1,sha256,sha512,hmac-md5,hmac-sha1,hmac-sha256,hmac-sha512,aes,enc-utf8,enc-hex,enc-base64,enc-latin1,mode-cbc,mode-ecb,mode-ctr,pad-pkcs7,pad-nopadding,pad-zeropadding}`。
  - `cheerio`（Jsoup 原生，单次最多 32 份文档）：`load`、选择器与常用遍历/取值方法。
  - `qs` / `querystring`、`he`、`dayjs`、`big-integer`（ES2020 `BigInt`）、`buffer`（`{ Buffer }`）、`url`（`{ URL, URLSearchParams }`）。
- **全局对象**：`env`（`os`, `language`, `userAgent`, `acceptLanguage`, `packageId`, `instanceId`, `endpoints`, `network`, `reportEndpointOutcome()`, `getUserVariables()`, `t()`, `storage`, `cookies.{get,getHeader}`）、`fetch`（HLS/DASH MIME 按 UTF-8 文本解码，支持二进制 `body` 与 `bytes()`/`arrayBuffer()`）、`Headers`（含 `getSetCookie()`）、`Response`、`AbortController` / `AbortSignal`（含 `.abort`/`.timeout`）、`Buffer`、`URL`（`hostname` 规范小写）/ `URLSearchParams`、`TextEncoder` / `TextDecoder`、`atob` / `btoa`、`setTimeout` / `clearTimeout`（`0..5000 ms`，最多 64 个）、`process`（`env`/`version`/`platform`/`nextTick`）、`console`（`log`/`info`/`warn`/`error`/`debug`，单次调用保留最近 64 条、单条上限 **1024 字符**并自动归入宿主诊断日志）、`__filename` / `__dirname`、`lx`（含原生 `lx.utils.zlib.{inflate, deflate}`）。
- **明确禁用 / 不存在**：`fs`、`path`、`os`、`child_process`、`cluster`、`vm`、`worker_threads`、`stream`、`events`、`zlib`（`require('zlib')` 不可用；需要解压可用 `lx.utils.zlib` 或纯 JS 实现）、`net`、`tls`、`http`、`https`、`dns`、`dgram`、Node 原生 `crypto`、`XMLHttpRequest`、`WebSocket`、`ReadableStream`、`window`、`document`、`localStorage`、`sessionStorage`、`navigator`、`crypto.subtle`、`setInterval`/`clearInterval`。

### 7.2 运行时诊断日志导出与自动脱敏（远程排障）
- **自动采集范围**：宿主环形缓冲（最近 `1,500` 条，滚动持久化于应用缓存目录约 `1 MiB`，`.log` 导出时间线预算对齐为 `768 KiB` 并支持全分类错误锚定窗口，跨重启与沙箱异常保留）持续采集 JS `console.{log,info,warn,error,debug}`、沙箱绑定/超时/方法异常、HTTP 状态码/耗时/白名单与 SSRF 拦截/429 冷却、认证流程摘要、流解析与 **SABR 会话（按关联 ID 记录状态与阶段）**、DRM 阶段/HTTP 状态与 ExoPlayer 播放/解码回退事件；报告头部自动附带宿主版本、Android/设备/ABI、`DeviceAudioCapabilities` 及已装插件清单。
- **零泄密脱敏规则**：入库与导出双重脱敏，自动将敏感请求头（`Authorization`、`Cookie`、`Set-Cookie`、`Media-User-Token`、`Music-User-Token`、`X-API-Key` 及各类 auth/token/session/visitor 头）、URL 敏感查询参数、`Bearer`/`Basic` 令牌、JWT、Cookie 键值对及 **SABR 敏感字段**替换为 `[REDACTED len=N]`；`userVariables` 仅输出键名与 `SET`/`EMPTY` 状态，绝不输出明文值。
- **用户导出入口**：
  - 单插件排障：**音源管理 → 插件详情 → 诊断日志**（一键分享 `.log` 文件、SAF 保存到本地文件、清空该插件日志）。
  - 全局排障：**设置 → 系统 → 导出全部插件运行日志**（一键分享、保存到文件或清空全部日志）。

---

## 8. 高频故障速查与交付前自检

### 8.1 高频故障速查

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

### 8.2 交付前自检清单

- [ ] `plugin.json` 合法（`schemaVersion: 1`、合理 `minHostVersion`、无尾逗号/注释）、图标 PNG/WebP/JPEG `<= 128 KiB`、无禁止后缀与垃圾文件。
- [ ] `locales/zh-CN.json` 与 `locales/en.json` 键完整对齐；运行期文案全部走 `env.t(...)`，无硬编码单语种。
- [ ] `networkPolicy.allowedHosts` 完整覆盖所有 API/CDN/封面/DRM/重定向域名（无裸 `"*"`，公网保持 `allowPrivateNetwork: false`）；`requestHeaders` 无禁用传输头。
- [ ] 全部分页 1-based、末页返回 `isEnd: true` 不重复上一页；试听流标 `isPreview: true`；错误均带标准 `PluginErrorCode`。
- [ ] 本地运行 `verifyPluginScript` 与 `testPluginContract`（`zh-CN` 与 `en`）零错误零警告，未硬编码任何个人凭据。
