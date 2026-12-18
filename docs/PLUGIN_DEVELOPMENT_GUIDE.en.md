# WeiloX Audio Source Plugin Development Guide (v2.0.48)

> **Language / 语言**: English (Current) · [简体中文完整规范 (`PLUGIN_DEVELOPMENT_GUIDE.md`)](./PLUGIN_DEVELOPMENT_GUIDE.md)

> [!IMPORTANT]
> **Scope & Clean-Room Notice**
> - **Open-Source Host Only**: WeiloX is an open-source audio player host and isolated QuickJS sandbox runtime. It does **not** bundle, host, or ship any third-party platform scripts or streaming endpoints; all plugins are authored and imported independently by developers or users. All `*.example.com` hosts in this guide are fictional placeholders.
> - **Self-Contained Specification (v2.0.48)**: Covers modular `.zip` / `.wlxplugin` packages, `plugin.json` (`schemaVersion = 1`), live zero-reinstall bilingual i18n (`zh-CN` / `en`), all **42 runtime hooks**, first-class Podcasts & Episodes, declarative Library/Search/Home extensions, HLS/DASH adaptive streams, bounded chunked Range streaming, Android MediaDrm + `acquireDrmLicense`, redacted runtime diagnostic log export, 3-mode native authentication, LX Music v2.0+ enhancers, sandbox security policies, shims, and CLI verification.
> - **Official Clean-Room SDK Artifacts**: Schema [`plugin.manifest.schema.json`](./plugin-sdk/plugin.manifest.schema.json) · Types [`weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts) · Modular Starter [`demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json) · Single-File Starter [`demo-plugin.js`](./plugin-sdk/demo-plugin.js).

---

## 1. Plugin Formats, `plugin.json` (`schemaVersion = 1`) & Archive Security

### 1.1 Formats (Host detects `.zip`/`.wlxplugin` via magic bytes `PK\x03\x04`, else UTF-8 `.js`)

| Format | Recommended Use | Metadata Location | Key Capabilities |
| :--- | :--- | :--- | :--- |
| **Modular `.zip` / `.wlxplugin`** (Recommended) | Production sources with icons, podcasts, extensions & multi-file `require('./...')` | `plugin.json` + `locales/*.json` | Zero-build relative `require` (`.js`/`.cjs`/`.json`), live relocalization, `primary` or `lx_enhancer` |
| **Single-File `.js`** | Lightweight or legacy MusicFree-compatible scripts | `module.exports` + inline `i18n` | All 42 hooks, live relocalization, 3-mode auth |
| **LX Enhancer `.js` / `.zip`** | High-res stream URL / lyric resolver attached to a primary source | JSDoc `@name` header or `plugin.json` (`kind: "lx_enhancer"`) | Seamless fallback to primary source; auto-skipped for podcasts |

**Directory Layout** (unique top-level wrapper folder is auto-stripped; `__MACOSX/`, `.DS_Store`, `Thumbs.db` ignored):
```text
my-music-plugin/
├── plugin.json             # Required manifest (schemaVersion = 1)
├── icon.png                # Optional PNG / WebP / JPEG icon (<= 128 KiB, 128x128 rec.)
├── locales/                # Optional flat BCP-47 string maps: en.json, zh-CN.json (opt. zh-TW.json)
└── src/                    # CommonJS modules pointed to by "main" (e.g. "src/index.js")
```

### 1.2 `plugin.json` Manifest Fields (`additionalProperties: false`)

Static fields in `plugin.json` override `main` JS `module.exports` (falling back to JS when omitted); runtime hooks and `qrAuth.{createQr, pollQr}` are exported by `main` JS.

| Field | Type | Req | Default | Rules / Notes |
| :--- | :--- | :-: | :--- | :--- |
| `$schema` | `string` | No | — | IDE validation only (ignored at runtime) |
| `schemaVersion` | `integer` | No | `1` | Must be `1` |
| `id` | `string` | No | Derived from `name` | `^[a-zA-Z0-9][a-zA-Z0-9._-]{1,63}$`, no `..` (lowercased). Set explicit `id` when localizing `name`; omit when upgrading legacy `.js` with matching `platform` |
| `name` | `string` | **Yes** | — | Non-blank display name, i18n key, or `@i18n:<key>` |
| `version` / `author` / `description` | `string` | No | — | SemVer recommended; `description` supports i18n key |
| `kind` | `string` | No | `"primary"` | `"primary"` \| `"lx_enhancer"` |
| `main` | `string` | No | `"index.js"` | Relative POSIX `.js`/`.cjs` path (no leading `/` or `..`) |
| `icon` | `string` | No | — | Relative POSIX `.png`/`.webp`/`.jpg`/`.jpeg` (`<= 128 KiB`, SVG/XML rejected) |
| `minHostVersion` | `string` | No | — | Minimum WeiloX SemVer (alias `minAppVersion`; `"2.0.36"` for podcasts/extensions, `"2.0.38"` for live bilingual i18n) |
| `srcUrl` | `string` | No | — | `http(s)://` URL for 24h throttled update checks |
| `cacheControl` | `string` | No | `"no-store"` | Ephemeral URL memory reuse: `"cache"`/`"allow"`/`"no-cache"`/`"no-store"`/`"no_store"` |
| `audioByteCachePolicy` | `string` | No | `"allow"` | Disk `SimpleCache` policy for full non-preview, non-DRM progressive audio: `"allow"` \| `"no-store"` |
| `supportedSearchType` | `string[]` | No | `["music"]` | `"music"`, `"album"`, `"artist"`, `"sheet"`, `"podcast"`, `"podcast_episode"` |
| `primaryKey` | `string[]` | No | — | Optional MusicFree compatibility keys (e.g. `["id"]`) |
| `networkPolicy` / `requestPolicy` / `requestHeaders` | `object`/`array` | No | See §2 & §6 | Host allowlist, concurrency/rate limits, and image/audio header rules |
| `userVariables` / `webAuth` / `qrAuth` | `array`/`object` | No | — | Three-mode native authentication declarations (see §4) |
| `librarySections` / `hiddenLibraryCategories` / `customSearchTypes` | `array` | No | `[]` | Declarative extensions (v2.0.36+, see §3.6; alias `customSearchTabs`) |

### 1.3 Deterministic `pluginId`, Live Bilingual i18n (v2.0.38+) & Relative `require`

- **Zero-Loss In-Place Upgrades**: When `id` is omitted, `normalized = name.trim().toLowerCase()`, non-ASCII alphanumerics collapse to `_` (trimmed, max 24 chars → `slug`). If `slug.length >= 3`, `pluginId = "<prefix>_<slug>"`, else `"<prefix>_<sha256_12>"` (`mf` for primary, `lx` for enhancer). Matches single-file `platform` identically, preserving encrypted cookies, `userVariables`, `env.storage`, and attached enhancers.
- **Live Zero-Reinstall Language Switching (`zh-CN` / `en`)**: Ship both `locales/en.json` and `locales/zh-CN.json` (or inline `i18n` for `.js`). When users switch language in Settings, `env.language` updates live and WeiloX relocalizes `name`, `description`, `userVariables[].{name,hint,options[].label}`, `webAuth.hint`, `qrAuth.hint`, `librarySections[].{title,subtitle}`, and `customSearchTypes[].title` without reinstalling or clearing credentials (missing `@i18n:` keys fall back to `en`). Always use `env.t(key, [fallback,] params?)` at runtime.
- **Relative `require('./...')`**: Built-in shims resolve first (stripping `node:` prefix; **no `node_modules`**). Relative paths resolve exact → `.js` → `.cjs` → `.json` → `/index.js` → `/index.cjs` → `/index.json`, with safe CommonJS cycles and SHA-256 QuickJS bytecode LRU caching.

### 1.4 Hard Archive Security Limits (Rejected on Import)

- Raw ZIP `<= 4.5 MiB` (Backup v5 local embed cap: `<= 2 MiB`, zero credentials ever exported); uncompressed total `<= 4 MiB` (stream-metered); single text file `<= 1 MiB` UTF-8; single `.js` `<= 2 MiB`; max **64** files; icon `<= 128 KiB` with strict **PNG/WebP/JPEG** magic bytes.
- Blocks Zip Slip (`../`, leading `/`, `\`, control chars), UNIX symlinks, forbidden extensions (`.so`, `.dex`, `.jar`, `.apk`, `.exe`, `.sh`, `.wasm`, `.svg`, `.xml`, `.html`), and embedded ELF/DEX/ZIP magic bytes.

---

## 2. Security Sandbox, `networkPolicy`, `requestHeaders` & Encrypted Storage

- **Isolated Process, Worker Pool & Quotas**: Runs in `:source_sandbox` (`isolatedProcess="true"`) on QuickJS ES2020+ using a **4-thread worker pool** (`MAX_WORKER_THREADS = 4`) with a **fresh VM per call** (no cross-call globals) and package-level `(codeSha256, modulePath)` bytecode caching. Active plugin playback extends idle sandbox keep-alive to **10 minutes** (re-arming **45 s** reclaim on pause, stop, or switching to a non-plugin source). Limits: **`3,000 ms`** sync JS turn watchdog (`WATCHDOG_SINGLE_CALL_TIMEOUT`), **`20,000 ms`** total wall-clock (`WATCHDOG_TOTAL_TIMEOUT`), **`32 MiB`** JS heap, **`1 MiB`** stack, **`12 MiB`** IPC frame, HTTP timeout clamped **`500–15,000 ms`** (def `10,000 ms`), **`8 MiB`** HTTP response body. In-flight HTTP cancellation is isolated per invocation; `env.storage` uses async coalescing encrypted flushes.
- **`networkPolicy`**: `{ allowedHosts: ["api.example.com", "*.cdn.example.com"], allowPrivateNetwork: false }`. Enforced on initial requests, every `301/302/303/307/308` redirect hop, stream URLs, and MediaDrm `licenseUrl`s. Avoid bare `"*"`. Blocks loopback/LAN/link-local/CGNAT/reserved IPs & DNS rebinding unless `allowPrivateNetwork: true` is user-approved. Strips `Cookie`/`Authorization`/`Proxy-Authorization` on cross-host/port/HTTPS→HTTP redirects.
- **`requestHeaders` & `{size}`**: Rules `[{ hosts, kinds: ("image"|"audio")[], headers }]`. No bare `"*"` or hop-by-hop headers (`Host`, `Content-Length`, `Transfer-Encoding`, `Connection`, `Upgrade`, `TE`, `Trailer`, `Proxy-Connection`) or `\r\n\0`. Supports lazy `{var:<key>}` and `{storage:<key>}` (omitted if empty). Artwork URLs with `{size}`/`%7Bsize%7D` expand to `64..4096` (default `640`); use fixed sizes (e.g. `240`) for `account.avatarUrl`.
- **Encrypted Cookies, `env.storage` & SWR Snapshots**: Per-plugin Android Keystore AES-256-GCM `CookieJar` (explicit `Cookie` merges unless `headers["X-WeiloX-Replace-Cookie"] = "true"` or `withCredentials: false` / `credentials: "omit"` / `Cookie: ""`; response `headers['set-cookie']` is `string[]`). `env.storage.{get,set,remove,keys}` limits: **`128` keys, `<= 256` char key, `<= 64 KiB`/key, `<= 256 KiB` total** (`STORAGE_QUOTA_EXCEEDED`). SWR snapshots are account-scoped, never enter Room or Backup v5, and wipe on logout/uninstall.

---

## 3. Primary Source Contract (6 Entities, 42 Hooks, Media/DRM, Lyrics, Podcasts, Extensions)

### 3.1 Six Domain Entities & Lossless `sourcePayloadJson` (`<= 64 KiB`)

Host preserves the entire returned JSON object (up to **64 KiB**, pruning nested arrays `> 16` if exceeded) in `sourcePayloadJson` and restores all custom private fields verbatim on downstream hooks. Leading `//` URLs auto-upgrade to `https:`.

- **`MusicItem`**: `id` (req), `title` (`name`, req), `artist` (`singer`), `artistId`, `artists: [{id, name}]`, `album`, `albumId`, `artwork` (`coverImg`/`picUrl`), `duration` (**seconds**; `> 36000` treated as ms), `trackNumber`, `year`, `qualities` (`qualitys`), `recommendReason` (`reason`), `lxSource` (`source`).
- **`AlbumItem`**: `id` (req), `title` (`name`, req), `artist`, `artistId`, `artists`, `artwork`, `date` (`YYYY-MM-DD`), `year`, `worksNum` (`songCount`/`trackCount`), `description`.
- **`ArtistItem`**: `id` (req), `name` (`title`, req), `avatar` (`artwork`/`picUrl`), `albumNum` (priority `albumNum` → `albumCount` → `worksNum`; **album count, not song count**).
- **`SheetItem`**: `id` (req), `title` (`name`, req), `coverImg` (`artwork`/`picUrl`), `description` (`copywriter`), `artist` (`createUserName`), `worksNum` (`songCount`), `isPrivate`, optional flat-list grouping `isLiked`/`subscribed`/`isSubscribed`/`isCreated`/`group`.
- **`PodcastItem`**: `id` (req), `title` (`name`, req), `host` (`author`/`artist`/`dj`), `hostId`, `description` (`desc`/`summary`), `category`, `artwork` (`coverImg`/`picUrl`/`coverUrl`), `episodeCount` (`programCount`/`worksNum`), `subscriberCount` (`subCount`), `playCount`, `latestEpisodeTimeMs` (epoch ms), `subscribed` (`subed`).
- **`PodcastEpisodeItem`**: `id` (req, **prefix `ep_`**; host auto-prefixes if omitted), `title` (req), `mediaType: "podcast_episode"` (host stamps `__weiloxMediaType`), `episodeId`, `podcastId` (`radioId`/`albumId`), `podcastTitle` (`podcastName`/`album`), `host`, `hostId`, `artwork`, `duration` (**integer seconds**; `<= 86400` treated as sec, `> 86400` as ms; `durationMs` takes precedence), `episodeDescription` (`description`/`desc`, Show Notes), `publishedAtEpochMs` (ms), `episodeNumber` (`serialNum`), `playCount`.

### 3.2 `getMediaSource(musicItem, quality, options)`, Adaptive Streams & MediaDrm

- **Arguments**: `quality` (`"low" | "standard" | "high" | "super"`) + 3rd arg `options = { qualityTier, maxTier, forceRefresh, deviceAudioCapabilities, excludeCodecs, preferCompatibleAudio }`.
  - Read `const tier = (options && (options.qualityTier || options.maxTier)) || quality || "high";` and treat as a **ceiling** (`hires` [`super`/LX `flac24bit`] → `lossless` [`super`/`flac`] → `high` [`high`/`320k`] → `standard` [`standard`/`128k`] → `low` [`low`/`128k`]).
  - `forceRefresh: true`: single-shot auto-refresh on HTTP 403/410 expiry, codec fallback, or manual retry → bypass ephemeral caches.
  - `deviceAudioCapabilities`: `{ supportedMimeTypes, supportsDolbyAtmos, supportsAc3, supportsEac3, supportsAlac, drmSchemes }`. Honor `excludeCodecs` and `preferCompatibleAudio: true` (prefer multi-track HLS master playlists when serving spatial audio).
- **Return (`MediaSourceResult | null`)**:
  - `url` (req, `http(s)://` or `//`), `headers` (overrides `requestHeaders`), `isPreview` (**must be `true` for trial clips**), `cacheControl` (`urlCachePolicy`), `audioByteCachePolicy` (`"allow"` | `"no-store"`), `streamFormat` (`formatType`: `"progressive"` | `"hls"` | `"dash"`), `drm` (`{ scheme: "widevine"|"clearkey", licenseUrl|url?, licenseHeaders|headers?, serverCertificateBase64|serverCertificate?, multiSession?, usePluginLicenseHook?, context|keyRequestContextJson? }`), `allowDownload`, `allowPreload`, `preferChunkedRange` (default `null`/`true` enables bounded chunked `Range` fetching with seamless `200 OK` fallback for seekable progressive HTTP(S) streams; set `false` for single unbounded `GET`), `chunkSizeBytes` (positive bytes clamped to **`[256 KiB, 4 MiB]`**, default **`1 MiB`**), `expiresInSec` (`expires`, def `600`), `quality`, `mimeType` (`contentType`), `bitrateBps` (`bitrate`/`br`/`bitrateKbps`×1000), `sampleRateHz` (`sampleRate`/`sr`), `bitDepth` (`bitsPerSample`).
  - **Caching, Bypass & Pre-Warming**: A **100% complete `SimpleCache` hit** bypasses `getMediaSource` directly (never on partial 15 s preloads), and auto-lyrics preload defers until `STATE_READY`. Disk `SimpleCache` is strictly disabled (zero disk writes) for `drm != null`, `hls`/`dash`, and `isPreview: true`. Non-preview adaptive/DRM streams support bounded RAM-only next-track pre-warming (`<= 1` track, `<= 4 MiB` RAM, zero disk writes) unless `allowPreload: false`.
- **`acquireDrmLicense(request)`**: Required when `drm.usePluginLicenseHook === true` (else `UNSUPPORTED`). Widevine provisioning is always host-native and never calls this hook. Receives `{ scheme, keyRequestBase64, defaultUrl, requestType, context, licenseUrl?, keyServerUrl?, initDataBase64?, keyIds? }`; returns Base64 string or `{ licenseBase64 | license }` (never logged; `cbcs` zero `default_KID` auto-falls back to PSSH KID).

### 3.3 `getLyric(musicItem)`

Return `LyricResult | null` (**return `null` for podcast episodes without transcripts** to display Show Notes `episodeDescription`):
1. **`lines`** (priority 1, **ms**): `[{ startMs(start|time), endMs(end|dur), text?, translation?(tlyric), words?: [{ startMs(start), endMs(end|dur), text(word) }] }]` (keep trailing space on English words, e.g. `"Glass "`).
2. **`rawYrc`** (`yrc`, priority 2): `[lineStartMs,dur](wordStartMs,dur,0)word`.
3. **`rawLrc`** (`lrc`, priority 3): LRC / Enhanced LRC (`v1:`/`v2:`/`bg:`) / TTML / SRT / plain text.
4. **`translation`** (`tlyric`): Standard LRC merged within **`±600 ms`** tolerance.

### 3.4 All 42 Runtime Hooks (1-based `page`; omitted `isEnd` = `true`; empty array forces `isEnd = true`; never repeat pages)

- **Search & Suggestions (2)**: `search(query, page, type)`, `getSearchSuggestions(query)` (max 20).
- **Discovery & Charts (4)**: `getRecommendSheetTags()`, `getRecommendSheetsByTag(tag, page)`, `getTopLists()`, `getTopListDetail(topListItem, page)`.
- **Details & Import (5)**: `getAlbumInfo(albumItem, page)`, `getMusicSheetInfo(sheetItem, page)`, `getArtistWorks(artistItem, page, type: "music"|"album")`, `importMusicSheet(urlLike)`, `importMusicItem(urlLike)`.
- **Playback, DRM & Lyrics (4)**: `getMediaSource(item, quality, options)`, `acquireDrmLicense(request)`, `getAvailableQualities(item)`, `getLyric(item)`.
- **Auth (2)**: `getAuthStatus()`, `logout()` *(plus `qrAuth: { createQr, pollQr }`)*.
- **Account Library & Daily (9)**: `getUserPlaylists(page)`, `getUserLikedSongs(page)`, `getUserLikedSongIds()`, `getUserSavedAlbums(page)`, `getUserFollowedArtists(page)`, `getUserRecentSongs(limit /* 1..500 */)`, `getDailyRecommendSongs()`, `getDailyRecommendPlaylists()`, `getPersonalFm()`.
- **Bidirectional Mutations (9)**: `setSongLiked(item, liked)`, `checkCollectionSaved(type: "sheet"|"album"|"artist"|"podcast", item)`, `setCollectionSaved(type, item, saved)`, `createPlaylist({ title, description?, isPrivate })`, `deletePlaylist(sheet)`, `addSongsToPlaylist(sheet, items)`, `removeSongsFromPlaylist(sheet, items)`, `renamePlaylist(sheet, newTitle)`, `reorderPlaylistTracks(sheet, fromIdx, toIdx)` (0-based).
- **First-Class Podcasts (4 · v2.0.36+)**: `getPodcastInfo(podcast, page, { sortOrder: "newest"|"oldest" })`, `getPodcastEpisodes(podcast, page, opts)` (optional fallback), `getUserSubscribedPodcasts(page)`, `getRecommendPodcasts(page)` (auto-surfaces `"plugin_recommend_podcasts"` on Home).
- **Flexible Extensions (3 · v2.0.36+)**: `getLibrarySections()`, `getLibrarySectionItems(sectionId, page)`, `getHomeSections()` (`replaceDefault?: bool`, `heroItems? <= 6`, `sections|data?`).

### 3.5 Podcast Guardrails & 3.6 Flexible Extensions (v2.0.36+)

- **Podcasts**: Auto-enabled when `supportedSearchType` includes `"podcast"`/`"podcast_episode"` or any podcast hook is exported. Episodes bypass LX enhancers, disable crossfade/scrobble, unlock `3.0x` speed & `-15s/+30s` skip, persist resume progress, and fall back to Show Notes. **Paid/locked stub guard**: never return HTTP 200 locked-notice voice clips as full episodes — throw `UNAVAILABLE` (or mark genuine trials `isPreview: true, audioByteCachePolicy: "no-store"`).
- **Extensions**:
  - **6 `PluginItemType`s**: `"song"` (default), `"album"`, `"artist"`, `"playlist"`, `"podcast"`, `"podcast_episode"`.
  - **`librarySections` (max 12)** + `getLibrarySectionItems`: **17 `PluginIconToken`s**: `cloud`, `radio`, `mic`, `headset`, `disc`, `music`, `folder` (default), `sparkles`, `clock`, `heart`, `list`, `star`, `bookmark`, `flame`, `globe`, `layers`, `download`.
  - **`hiddenLibraryCategories`**: `"playlists"`, `"favorites"`, `"songs"`, `"albums"`, `"artists"`, `"podcasts"`.
  - **`customSearchTypes` (max 6, alias `customSearchTabs`)**: `id` MUST NOT collide (case-insensitive) with 17 built-ins: `music`, `song`, `track`, `album`, `artist`, `singer`, `sheet`, `playlist`, `podcast`, `radio`, `djradio`, `show`, `voicelist`, `podcast_episode`, `episode`, `voice`, `program`.

### 3.7 Standard Error Codes (`PluginErrorCode`)

Throw `Error` with `err.code` set to one of these **10** codes (case-insensitive, `-` → `_`) and a localized `env.t(...)` message:
`AUTH_REQUIRED` · `AUTH_EXPIRED` · `SETUP_REQUIRED` · `RATE_LIMITED` · `UNAVAILABLE` · `UNSUPPORTED` · `NETWORK` · `TIMEOUT` · `INVALID_RESPONSE` · `SCRIPT_ERROR`.

---

## 4. Three-Mode Native Authentication (`userVariables`, `webAuth`, `qrAuth`)

1. **`userVariables`**: Native form (`text`, `password`/`secret: true`, `boolean` stored as `"true"`/`"false"`, `select` with `options`, HTTPS-only `helpUrl`). Read via `env.getUserVariables()`.
2. **`webAuth`**: Isolated WebView (`loginUrl`, optional desktop `userAgent`, `cookieDomains` — **prefer a single root parent domain**, `requiredCookies`, `captureCookies`, `targetCookieVariable`, `hint`). WebView cookies/storage are cleared on open/close.
3. **`qrAuth`**: Static `{ pollIntervalMs? (>= 500, UI floor 1000, def 2000), hint? }` in `plugin.json`; runtime `createQr()` → `{ key, qrUrl (<= 520 UTF-8 bytes, drawn locally), expiresInSec? }` and `pollQr(key)` → `{ status: "WAITING"|"SCANNED"|"EXPIRED"|"AUTHORIZED"|"ERROR", message?, account?, cookies?, cookieHeader?, cookieDomains?, userVariables? }`.
   - **Mandatory Anonymous QR Rule**: Every request in `createQr`/`pollQr` MUST pass `withCredentials: false, saveResponseCookies: false, headers: { Cookie: "" }`; skip empty/`Max-Age=0` `Set-Cookie` entries; declare a single root domain in `cookieDomains`.
   - **False-Positive Guard**: `AUTHORIZED` succeeds only if `account` is present, `getAuthStatus().loggedIn === true`, or cookies satisfy `webAuth.requiredCookies`.
4. **`getAuthStatus()` & `logout()`**: Profile info (`id`, `nickname`, `avatarUrl`, `vipLabel`) is returned from `getAuthStatus()` / `pollQr()` (no separate `getUserInfo` hook). `logout()` always wipes CookieJar, `userVariables`, snapshots, and stream caches.

---

## 5. LX Music v2.0+ Stream Enhancer (`globalThis.lx`) & 6. `requestPolicy`

- **LX Enhancer**: Identified by `kind: "lx_enhancer"` or `lx.send(lx.EVENT_NAMES.inited, { sources, ... })` + `lx.on(lx.EVENT_NAMES.request, async ({ source, action, info }) => ...)`. Provides `lx.request`, `lx.utils.buffer`, `lx.utils.crypto` (`aesEncrypt`, `rsaEncrypt`, `randomBytes`, `md5`), and `lx.utils.zlib` (`inflate`/`deflate`, Promise<Buffer>, <= 8 MiB). Auto-falls back to primary source on error; skipped for podcasts.
- **`requestPolicy` & High-Priority Lane**: Host enforces per-plugin concurrency semaphore (`maxConcurrentRequests`: `1..8`, def `3`) with a **high-priority playback lane** (`getMediaSource`, `acquireDrmLicense`, and LX `musicUrl` preempt background `getLyric` / catalog traffic), pacing (`minRequestIntervalMs`: `0..5000`, def `0`), **ref-counted cancellable single-flight** stream/lyric deduplication, HTTP 429 `Retry-After` cooldown (`respectRetryAfter`: def `true`, cap `10,000 ms`), and `allowPreload`/`allowDownload` overrides. Never batch-call `getMediaSource` during list/search rendering.

---

## 7. Built-In Sandbox Shims, Globals & Local Verification CLI

- **Built-in `require(...)`** (strips `node:`): `axios`, `crypto-js` (Java JCA: hashes, HMAC, PBKDF2, AES CBC/ECB/CTR/CFB/OFB/GCM + **19 exact subpaths**: `md5`, `sha1`, `sha256`, `sha512`, `hmac-{md5,sha1,sha256,sha512}`, `aes`, `enc-{utf8,hex,base64,latin1}`, `mode-{cbc,ecb,ctr}`, `pad-{pkcs7,nopadding,zeropadding}`), `cheerio` (Jsoup, max 32 docs/call), `qs`/`querystring`, `he`, `dayjs`, `big-integer`, `buffer`, `url`.
- **Globals**: `env` (`os`, `language`, `getUserVariables`, `storage`, `t`), `fetch` (HLS/DASH MIME decoded as UTF-8 text), `Headers` (`getSetCookie()`), `Response`, `AbortController`/`AbortSignal`, `URL` (lowercase `hostname`)/`URLSearchParams`, `TextEncoder`/`TextDecoder`, `atob`/`btoa`, `Buffer`, `setTimeout`/`clearTimeout` (`0..5000 ms`, max 64), `process`, `console` (`log`/`info`/`warn`/`error`/`debug`, last 64 entries/eval, **1024 chars**/line, auto-captured into the host diagnostic log), `__filename`, `__dirname`, `lx` (incl. `lx.utils.zlib.{inflate,deflate}`).
- **Runtime Diagnostic Log Export & Automatic Redaction**: WeiloX records a bounded rolling log (`1,500` entries, ~`1 MiB` persisted in app cache across restarts/sandbox resets) covering JS `console.*`, sandbox lifecycle/timeouts, HTTP status/latency/SSRF & allowlist blocks/429 backoff, auth events, resolved stream summaries, DRM stages, and ExoPlayer/codec-fallback errors, along with device/ABI/`DeviceAudioCapabilities` (Widevine/ClearKey/Atmos/EAC3/AC3/ALAC/FLAC) and installed plugin metadata. Sensitive headers (`Authorization`, `Cookie`, `Set-Cookie`, `Media-User-Token`, `Music-User-Token`, `X-API-Key`, etc.), secret query parameters (`token`, `key`, `auth`, `sig`, `password`, `secret`, `cookie`, `mut`, etc.), `Bearer`/`Basic` tokens, JWTs, and cookie pairs are automatically redacted to `[REDACTED len=N]`, and `userVariables` report key names & `SET`/`EMPTY` presence only. Users can export or one-tap share `.log` reports from **Plugin Detail → Diagnostic Logs** (single plugin) or **Settings → System → Export All Plugin Runtime Logs** (all plugins).
- **Forbidden / Absent**: `fs`, `path`, `os`, `child_process`, `cluster`, `vm`, `worker_threads`, `stream`, `events`, `zlib` (`require('zlib')` unavailable; use `lx.utils.zlib` or pure JS), `net`, `tls`, `http`, `https`, `dns`, `dgram`, Node `crypto`, `XMLHttpRequest`, `WebSocket`, `ReadableStream`, `window`, `document`, `localStorage`, `sessionStorage`, `navigator`, `crypto.subtle`, `setInterval`.
- **CLI Verification & Packing**:
  ```bash
  ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -PhostVersion=2.0.48 -Plang=en --no-daemon
  ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip --no-daemon
  ```

---

## 8. Pre-Flight Checklist

- [ ] `plugin.json` validates against `plugin.manifest.schema.json` (`schemaVersion: 1`, explicit `id` if `name` is localized, PNG/WebP/JPEG icon `<= 128 KiB`, `<= 64` files, `<= 4 MiB` unpacked).
- [ ] Both `locales/en.json` and `locales/zh-CN.json` cover every manifest and runtime `env.t(...)` string.
- [ ] `networkPolicy.allowedHosts` covers every API, CDN, artwork, redirect, and DRM license domain (no bare `"*"`, `allowPrivateNetwork: false` for public services).
- [ ] Pagination is 1-based with accurate `isEnd: true`; `duration` is in seconds; `getMediaSource` honors `options.qualityTier` ceiling & marks trials `isPreview: true`; errors use the 10 standard `PluginErrorCode`s.
- [ ] `verifyPluginScript` passes for both `en` and `zh-CN` with zero errors, zero warnings, and zero top-level network calls.
