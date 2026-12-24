# WeiloX Audio Source Plugin Development Guide (Current Host Contract)

> **Language / 语言**: English (Current) · [简体中文完整规范 (`PLUGIN_DEVELOPMENT_GUIDE.md`)](./PLUGIN_DEVELOPMENT_GUIDE.md)
>
> **For plugin authors, the official standalone toolkit and documentation now live at [`KevinChen222/WeiloX-Plugin-SDK`](https://github.com/KevinChen222/WeiloX-Plugin-SDK)** (6 starter templates, offline QuickJS `verify`/`contract`/`pack` CLI, and native ADB debugging without cloning this Android host repository). This file is retained as the upstream host contract reference synced to the SDK.

> [!IMPORTANT]
> **Scope & Clean-Room Notice**
> - **Open-Source Host Only**: WeiloX is an open-source audio player host and isolated QuickJS sandbox runtime. It does **not** bundle, host, or ship any third-party platform scripts or streaming endpoints; all plugins are authored and imported independently by developers or users. All `*.example.com` hosts in this guide are fictional placeholders.
> - **Self-Contained Specification (Host version SSOT: [`app/build.gradle.kts`](../app/build.gradle.kts) / `DEFAULT_HOST_VERSION`)**: Covers modular `.zip` / `.wlxplugin` packages, `plugin.json` (`schemaVersion = 1`), live zero-reinstall bilingual i18n (`zh-CN` / `en`), all **49 primary hooks** (`47` top-level hooks + `qrAuth.createQr` & `qrAuth.pollQr`) and **2 LX enhancer actions** (`musicUrl`, `lyric`), first-class Podcasts & Episodes, declarative Library/Search/Home extensions, HLS/DASH/**SABR v1 VoD audio**, bounded chunked Range streaming, Android MediaDrm + `acquireDrmLicense`, native-grade authenticated HTTP/WebView/CookieJar parity (`env.userAgent`, `env.acceptLanguage`, `env.cookies`), redacted runtime diagnostic log export, 3-mode native authentication, LX Music v2.0+ enhancers, sandbox security policies, shims, and offline/on-device automated testing.
> - **Official Clean-Room SDK Artifacts**: Standalone Toolkit [**WeiloX-Plugin-SDK**](https://github.com/KevinChen222/WeiloX-Plugin-SDK) (recommended — no Android host checkout required) · Schema [`plugin.manifest.schema.json`](./plugin-sdk/plugin.manifest.schema.json) · Types [`weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts) · Full 49-Hook Modular Starter [`demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json) · Single-File Starter [`demo-plugin.js`](./plugin-sdk/demo-plugin.js) · Automated Testing Guide [`PLUGIN_TESTING_GUIDE.md`](./PLUGIN_TESTING_GUIDE.md).

---

## 1. Plugin Formats, `plugin.json` (`schemaVersion = 1`) & Archive Security

### 1.1 Formats (Host detects `.zip`/`.wlxplugin` via magic bytes `PK\x03\x04`, else UTF-8 `.js`)

| Format | Recommended Use | Metadata Location | Key Capabilities |
| :--- | :--- | :--- | :--- |
| **Modular `.zip` / `.wlxplugin`** (Recommended) | Production sources with icons, podcasts, extensions & multi-file `require('./...')` | `plugin.json` + `locales/*.json` | Zero-build relative `require` (`.js`/`.cjs`/`.json`), live relocalization, `primary` or `lx_enhancer` |
| **Single-File `.js`** | Lightweight or legacy MusicFree-compatible scripts | `module.exports` + inline `i18n` | All 49 primary hooks (`47` top-level + `qrAuth.{createQr,pollQr}`), live relocalization, 3-mode auth |
| **LX Enhancer `.js` / `.zip`** | High-res stream URL / lyric resolver attached to a primary source | JSDoc `@name` header or `plugin.json` (`kind: "lx_enhancer"`) | `musicUrl` & `lyric` actions; seamless fallback to primary source; auto-skipped for podcasts |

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
| `minHostVersion` | `string` | No | — | Minimum WeiloX SemVer (alias `minAppVersion`; `"2.0.36"` for podcasts/extensions, `"2.0.38"` for live bilingual i18n, `"2.0.51"` for SABR v1 & native auth parity) |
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
- **`networkPolicy`**: `{ allowedHosts: ["api.example.com", "*.cdn.example.com"], allowPrivateNetwork: false }`. Enforced on initial requests, every `301/302/303/307/308` & SABR redirect hop, stream URLs, and MediaDrm `licenseUrl`s. Avoid bare `"*"`. Blocks loopback/LAN/link-local/CGNAT/reserved IPs & DNS rebinding unless `allowPrivateNetwork: true` is user-approved. Strips **all sensitive auth/token/cookie headers** (`PluginDiagnosticRedactor.isSensitiveHeader`) on cross-host/port/HTTPS→HTTP redirects.
- **`requestHeaders` & `{size}`**: Rules `[{ hosts, kinds: ("image"|"audio")[], headers }]`. No bare `"*"` or hop-by-hop headers (`Host`, `Content-Length`, `Transfer-Encoding`, `Connection`, `Upgrade`, `TE`, `Trailer`, `Proxy-Connection`) or `\r\n\0`. Supports lazy `{var:<key>}` and `{storage:<key>}` (omitted if empty). Artwork URLs with `{size}`/`%7Bsize%7D` expand to `64..4096` (default `640`); use fixed sizes (e.g. `240`) for `account.avatarUrl`.
- **Encrypted Cookies, Native Client Identity, `env.storage` & SWR Snapshots**: Per-plugin Android Keystore AES-256-GCM `CookieJar` preserving `SameSite` and enforcing `__Secure-`/`__Host-` semantics. Outbound requests default to the sanitized browser/session `User-Agent` (no `; wv`) and active `Accept-Language` (explicit plugin headers always win; `Accept-Encoding: identity` is preserved; no host-identifying `X-Client` header is injected). Explicit `Cookie` merges unless `headers["X-WeiloX-Replace-Cookie"] = "true"` or `withCredentials: false` / `credentials: "omit"` / `Cookie: ""`; response `headers['set-cookie']` is `string[]`. Scripts can read live RFC 6265 / `networkPolicy`-scoped cookies via `env.cookies.{get(urlOrDomain), getHeader(urlOrDomain)}` (including mid-call rotated `Set-Cookie` values) and inspect `env.userAgent` / `env.acceptLanguage`. `env.storage.{get,set,remove,keys}` limits: **`128` keys, `<= 256` char key, `<= 64 KiB`/key, `<= 256 KiB` total** (`STORAGE_QUOTA_EXCEEDED`). SWR snapshots are account-scoped, never enter Room or Backup v5, and wipe on logout/uninstall.

---

## 3. Primary Source Contract (6 Entities, 47 Hooks, Media/DRM, Lyrics, Podcasts, Extensions)

### 3.1 Six Domain Entities & Lossless `sourcePayloadJson` (`<= 64 KiB`)

Host preserves the entire returned JSON object (up to **64 KiB**, pruning nested arrays `> 16` if exceeded) in `sourcePayloadJson` and restores all custom private fields verbatim on downstream hooks. Leading `//` URLs auto-upgrade to `https:`. Any entity may include an optional `shareUrl` (aliases: `webUrl`, `externalUrl`, `shareLink`; strictly validated `http://`/`https://`), which the host can extract directly for link sharing even when `getShareLink` is not exported.

- **`MusicItem`**: `id` (req), `title` (`name`, req), `artist` (`singer`), `artistId`, `artists: [{id, name}]`, `album`, `albumId`, `artwork` (`coverImg`/`picUrl`), `duration` (**seconds**; `> 36000` treated as ms), `trackNumber`, `year`, `userRating` (`1..5`; `0` or out-of-range treated as unrated), `shareUrl` (`webUrl`/`externalUrl`/`shareLink`), `qualities` (`qualitys`), `recommendReason` (`reason`), `lxSource` (`source`).
- **`AlbumItem`**: `id` (req), `title` (`name`, req), `artist`, `artistId`, `artists`, `artwork`, `date` (`YYYY-MM-DD`), `year`, `worksNum` (`songCount`/`trackCount`), `description`, `releaseTypes` (`string[]`, e.g. `["album","live"]`, `["ep"]`, `["single"]`).
- **`ArtistItem`**: `id` (req), `name` (`title`, req), `avatar` (`artwork`/`picUrl`), `albumNum` (priority `albumNum` → `albumCount` → `worksNum`; **album count, not song count**).
- **`SheetItem`**: `id` (req), `title` (`name`, req), `coverImg` (`artwork`/`picUrl`), `description` (`copywriter`), `artist` (`createUserName`), `worksNum` (`songCount`), `isPrivate`, optional flat-list grouping `isLiked`/`subscribed`/`isSubscribed`/`isCreated`/`group`.
- **`PodcastItem`**: `id` (req), `title` (`name`, req), `host` (`author`/`artist`/`dj`), `hostId`, `description` (`desc`/`summary`), `category`, `artwork` (`coverImg`/`picUrl`/`coverUrl`), `episodeCount` (`programCount`/`worksNum`), `subscriberCount` (`subCount`), `playCount`, `latestEpisodeTimeMs` (epoch ms), `subscribed` (`subed`).
- **`PodcastEpisodeItem`**: `id` (req, **prefix `ep_`**; host auto-prefixes if omitted), `title` (req), `mediaType: "podcast_episode"` (host stamps `__weiloxMediaType`), `episodeId`, `podcastId` (`radioId`/`albumId`), `podcastTitle` (`podcastName`/`album`), `host`, `hostId`, `artwork`, `duration` (**integer seconds**; `<= 86400` treated as sec, `> 86400` as ms; `durationMs` takes precedence), `episodeDescription` (`description`/`desc`, Show Notes), `publishedAtEpochMs` (ms), `episodeNumber` (`serialNum`), `playCount`.

### 3.2 `getMediaSource(musicItem, quality, options)`, Adaptive/SABR v1 Streams & MediaDrm

- **Arguments**: `quality` (`"low" | "standard" | "high" | "super"`) + 3rd arg `options = { qualityTier, maxTier, forceRefresh, deviceAudioCapabilities, excludeCodecs, preferCompatibleAudio, sabr? }`.
  - Read `const tier = (options && (options.qualityTier || options.maxTier)) || quality || "high";` and treat as a **ceiling** (`hires` [`super`/LX `flac24bit`] → `lossless` [`super`/`flac`] → `high` [`high`/`320k`] → `standard` [`standard`/`128k`] → `low` [`low`/`128k`]).
  - `forceRefresh: true`: single-shot auto-refresh on HTTP 403/410 expiry, SABR reload, codec fallback, or manual retry → bypass ephemeral caches.
  - `deviceAudioCapabilities`: `{ supportedMimeTypes, supportsDolbyAtmos, supportsAc3, supportsEac3, supportsAlac, drmSchemes, supportedSabrVersion?, sabrAudioContainers? }`. Honor `excludeCodecs` and `preferCompatibleAudio: true` (prefer multi-track HLS master playlists when serving spatial audio).
  - **`options.sabr` (SABR v1 Capability & Reload Hints)**: Present **only when the active playback pipeline supports SABR VoD audio**: `{ version: 1, audioContainers: ["audio/mp4", "audio/webm"], positionMs?, reloadContextBase64?, reloadToken? }`. During active-session reloads, `positionMs`, `reloadContextBase64`, and decoded convenience `reloadToken` are supplied (and LX enhancers are automatically bypassed).
- **Return (`MediaSourceResult | null`)**:
  - `url` (req, `http(s)://` or `//`; **strictly `https://` and `networkPolicy`-validated for SABR**), `headers` (overrides `requestHeaders`), `isPreview` (**must be `true` for trial clips**), `cacheControl` (`urlCachePolicy`), `audioByteCachePolicy` (`"allow"` | `"no-store"`), `streamFormat` (`formatType`: `"progressive"` | `"hls"` | `"dash"` | **`"sabr"`**; explicit `"sabr"` never falls back to `"progressive"`, unknown non-blank formats fail with `UNSUPPORTED`), `drm` (`{ scheme: "widevine"|"clearkey", licenseUrl|url?, licenseHeaders|headers?, serverCertificateBase64|serverCertificate?, multiSession?, usePluginLicenseHook?, context|keyRequestContextJson? }`), `allowDownload`, `allowPreload`, `preferChunkedRange` (default `null`/`true` enables bounded chunked `Range` fetching with seamless `200 OK` fallback for seekable progressive HTTP(S) streams; set `false` for single unbounded `GET`; forced `false` for SABR), `chunkSizeBytes` (positive bytes clamped to **`[256 KiB, 4 MiB]`**, default **`1 MiB`**), `expiresInSec` (`expires`, def `600`; **required `>= 10`..`21600` for SABR**), `quality`, `mimeType` (`contentType`), `bitrateBps` (`bitrate`/`br`/`bitrateKbps`×1000), `sampleRateHz` (`sampleRate`/`sr`), `bitDepth` (`bitsPerSample`).
  - **`sabr` (SABR v1 Read-Only Launch Config — required when `streamFormat === "sabr"`, mutually exclusive with `drm`)**: `{ version: 1, videoId (1..128), durationMs?, videoPlaybackUstreamerConfigBase64 (<= 32 KiB decoded), clientInfo: { clientName (>0), clientVersion, hl?, deviceMake?, deviceModel?, osName?, osVersion? }, audioFormats: [{ itag (>0), lastModified? (unsigned 64-bit decimal string distinguishing absent vs "0"), xtags?, mimeType, codecs, bitrateBps (>0), sampleRateHz?, channels?, language?, audioTrackId?, isOriginal?, isDefault(isDefaultAudioTrack)?, isDrc?, isVb? }] (1..64), poTokenBase64? (<= 8 KiB), initialSabrContexts? (<= 8 entries, <= 8 KiB each), initialPlaybackCookieBase64? (<= 8 KiB) }`. Forces `no-store` for URL & audio bytes, `allowDownload = false`, `allowPreload = false`, `preferChunkedRange = false`; never persisted to Room/queue/disk/logs. Never include raw player JSON, browser cookies, OAuth refresh tokens, or executable scripts.
  - **Caching, Bypass & Pre-Warming**: A **100% complete `SimpleCache` hit** bypasses `getMediaSource` directly (never on partial 15 s preloads), and auto-lyrics preload defers until `STATE_READY`. Disk `SimpleCache` is strictly disabled (zero disk writes) for `drm != null`, `hls`/`dash`, **`sabr`**, and `isPreview: true`. Non-preview HLS/DASH/DRM streams support bounded RAM-only next-track pre-warming (`<= 1` track, `<= 4 MiB` RAM, zero disk writes) unless `allowPreload: false`; **SABR always disables pre-warming and offline downloads**.
- **`acquireDrmLicense(request)`**: Required when `drm.usePluginLicenseHook === true` (else `UNSUPPORTED`). Widevine provisioning is always host-native and never calls this hook. Receives `{ scheme, keyRequestBase64, defaultUrl, requestType, context, licenseUrl?, keyServerUrl?, initDataBase64?, keyIds? }`; returns Base64 string or `{ licenseBase64 | license }` (never logged; `cbcs` zero `default_KID` auto-falls back to PSSH KID).

### 3.3 `getLyric(musicItem)`

Return `LyricResult | null` (**return `null` for podcast episodes without transcripts** to display Show Notes `episodeDescription`):
1. **`lines`** (priority 1, **ms**): `[{ startMs(start|time), endMs(end|dur), text?, translation?(tlyric), words?: [{ startMs(start), endMs(end|dur), text(word) }] }]` (keep trailing space on English words, e.g. `"Glass "`).
2. **`rawYrc`** (`yrc`, priority 2): `[lineStartMs,dur](wordStartMs,dur,0)word`.
3. **`rawLrc`** (`lrc`, priority 3): LRC / Enhanced LRC (`v1:`/`v2:`/`bg:`) / TTML / SRT / plain text.
4. **`translation`** (`tlyric`): Standard LRC merged within **`±600 ms`** tolerance.

### 3.4 All 49 Runtime Hooks (1-based `page`; omitted `isEnd` = `true`; empty array forces `isEnd = true`; never repeat pages)

- **Search & Suggestions (2)**: `search(query, page, type)`, `getSearchSuggestions(query)` (max 20).
- **Discovery & Charts (4)**: `getRecommendSheetTags()`, `getRecommendSheetsByTag(tag, page)`, `getTopLists()`, `getTopListDetail(topListItem, page)`.
- **Details, Import & Share (9)**: `getAlbumInfo(albumItem, page)`, `getMusicSheetInfo(sheetItem, page)`, `getArtistWorks(artistItem, page, type: "music"|"album")` *(returns `{ isEnd?, artistItem?|artist?, data }`; optional `artistItem`/`artist` hydrates artist photo and metadata; `originalReleaseDate`/`releaseDate`/`date` preserves exact `YYYY`/`YYYY-MM`/`YYYY-MM-DD` precision)*, `getArtistInfo(artistItem)` *(returns `{ biography?|bio?, similarArtists?: ArtistItem[], musicBrainzId?, externalUrl?|lastFmUrl?, avatar?|portraitUrl?|artwork?|picUrl?, artistItem?|artist?, heroImages?|heroImage?, aliases?|aliasNames?, region?, genres?, origin?, birthDate?, latestRelease?, featuredRelease?, topSongs?, actions? }` or `null`; biography HTML is sanitized, `externalUrl`/`lastFmUrl` must be `http(s)://`, and portrait/hero URLs normalize `//` to `https:`)*, `getArtistSections(artistItem)` *(returns `ArtistSectionSpec[]` or `{ sections|data?, latestRelease?, featuredRelease?, heroImages? }` for declarative artist-page shelves; unknown `itemType` values are skipped and empty terminal sections collapse automatically)*, `getArtistSectionItems(artistItem, sectionId, pageOrCursor)` *(per-section pagination using either a 1-based page number or an opaque cursor string)*, `importMusicSheet(urlLike)`, `importMusicItem(urlLike)`, `getShareLink(itemType, item)` *(alias `getShareUrl`; `itemType` in `"song"|"album"|"playlist"|"artist"|"podcast"|"podcast_episode"` → `http(s)://` string or `{ url, title?, text? }`; non-HTTP(S) schemes rejected; falls back to entity `shareUrl`/`webUrl`/`externalUrl`)*.
- **Playback, DRM & Lyrics (4)**: `getMediaSource(item, quality, options)`, `acquireDrmLicense(request)`, `getAvailableQualities(item)`, `getLyric(item)`.
- **Auth (2)**: `getAuthStatus()`, `logout()` *(plus `qrAuth: { createQr, pollQr }`)*.
- **Account Library, Cloud Queue & Daily (10)**: `getUserPlaylists(page)`, `getUserLikedSongs(page)`, `getUserLikedSongIds()`, `getUserSavedAlbums(page)`, `getUserFollowedArtists(page)`, `getUserRecentSongs(limit /* 1..500 */)`, `getDailyRecommendSongs()`, `getDailyRecommendPlaylists()`, `getPersonalFm()`, `getPlayQueue()` *(returns `{ entries|entry|songs, currentIndex?, currentSongId|current?, positionMs|position?, changedEpochMs|changed?, changedBy? }` or `null`)*.
- **Bidirectional Mutations (11)**: `setSongLiked(item, liked)`, `setSongRating(item, rating /* 0..5, 0 clears */)` *(returns `boolean` or `{ ok, message? }`)`, `savePlayQueue({ songs, songIds, currentIndex?, currentSongId?, positionMs })` *(returns `boolean` or `{ ok, message? }`)`, `checkCollectionSaved(type: "sheet"|"album"|"artist"|"podcast", item)`, `setCollectionSaved(type, item, saved)`, `createPlaylist({ title, description?, isPrivate })`, `deletePlaylist(sheet)`, `addSongsToPlaylist(sheet, items)`, `removeSongsFromPlaylist(sheet, items)`, `renamePlaylist(sheet, newTitle)`, `reorderPlaylistTracks(sheet, fromIdx, toIdx)` (0-based).
- **First-Class Podcasts (4 · v2.0.36+)**: `getPodcastInfo(podcast, page, { sortOrder: "newest"|"oldest" })`, `getPodcastEpisodes(podcast, page, opts)` (optional fallback), `getUserSubscribedPodcasts(page)`, `getRecommendPodcasts(page)` (auto-surfaces `"plugin_recommend_podcasts"` on Home).
- **Flexible Extensions (3 · v2.0.36+)**: `getLibrarySections()`, `getLibrarySectionItems(sectionId, page)`, `getHomeSections()` (`replaceDefault?: bool`, `heroItems? <= 6`, `sections|data?`; prefer stable section `id`s so per-plugin custom Home ordering persists across updates).

### 3.5 Podcast Guardrails & 3.6 Flexible Extensions (v2.0.36+)

- **Podcasts**: Auto-enabled when `supportedSearchType` includes `"podcast"`/`"podcast_episode"` or any podcast hook is exported. Episodes bypass LX enhancers, disable crossfade/scrobble, unlock `3.0x` speed & `-15s/+30s` skip, persist resume progress, and fall back to Show Notes. **Paid/locked stub guard**: never return HTTP 200 locked-notice voice clips as full episodes — throw `UNAVAILABLE` (or mark genuine trials `isPreview: true, audioByteCachePolicy: "no-store"`).
- **Extensions**:
  - **6 `PluginItemType`s**: `"song"` (default), `"album"`, `"artist"`, `"playlist"`, `"podcast"`, `"podcast_episode"`.
  - **`librarySections` (max 12)** + `getLibrarySectionItems`: **17 `PluginIconToken`s**: `cloud`, `radio`, `mic`, `headset`, `disc`, `music`, `folder` (default), `sparkles`, `clock`, `heart`, `list`, `star`, `bookmark`, `flame`, `globe`, `layers`, `download`.
  - **`hiddenLibraryCategories`**: `"playlists"`, `"favorites"`, `"songs"`, `"albums"`, `"artists"`, `"podcasts"`.
  - **`customSearchTypes` (max 6, alias `customSearchTabs`)**: `id` MUST NOT collide (case-insensitive) with 17 built-ins: `music`, `song`, `track`, `album`, `artist`, `singer`, `sheet`, `playlist`, `podcast`, `radio`, `djradio`, `show`, `voicelist`, `podcast_episode`, `episode`, `voice`, `program`.

### 3.7 Standard Error Codes (14 `PluginErrorCode`s)

Throw `Error` with `err.code` (plus optional `err.httpStatus` / `err.retryAfterMs` / `err.unknownRecovery`) set to one of these **14** codes (case-insensitive, `-` → `_`, common aliases normalized) and a localized `env.t(...)` message — preserved intact across browse, detail, search, automation tools, and **Now Playing** (with one-tap Sign-In / Verify / Configure remediation). For upstream `429` or risk-control throttling, throw `code = "RATE_LIMITED"` with `httpStatus` and `retryAfterMs` (ms); when the server omits a recovery window, set `unknownRecovery = true` so the host halts automatic retries immediately:
`AUTH_REQUIRED` · `AUTH_EXPIRED` · `VERIFICATION_REQUIRED` · `SUBSCRIPTION_REQUIRED` · `GEO_RESTRICTED` · `STREAM_PROTECTION_REQUIRED` · `SETUP_REQUIRED` · `RATE_LIMITED` · `UNAVAILABLE` · `UNSUPPORTED` · `NETWORK` · `TIMEOUT` · `INVALID_RESPONSE` · `SCRIPT_ERROR`.

---

## 4. Three-Mode Native Authentication (`userVariables`, `webAuth`, `qrAuth`)

1. **`userVariables`**: Native form (`text`, `password`/`secret: true`, `boolean` stored as `"true"`/`"false"`, `select` with `options`, HTTPS-only `helpUrl`). Read via `env.getUserVariables()`.
2. **`webAuth`**: Isolated WebView (`loginUrl`, optional `userAgent` — default strips `; wv` & `Version/4.0` to avoid OAuth blocks and propagates captured `User-Agent`/`Accept-Language` to subsequent plugin HTTP requests, `cookieDomains` — **prefer a single root parent domain**, `requiredCookies`, `captureCookies`, `targetCookieVariable`, optional `successUrlPatterns` & `autoCapture` for multi-step SSO/2FA/account-picker flows, `hint`). Popups (`window.open`) route into the same isolated HTTP(S) WebView; cookies/storage clear on open/close, and re-login cleanly replaces old cookies (`clearBeforeImport = true`).
3. **`qrAuth`**: Static `{ pollIntervalMs? (>= 500, UI floor 1000, def 2000), hint? }` in `plugin.json`; runtime `createQr()` → `{ key, qrUrl (<= 520 UTF-8 bytes, drawn locally), expiresInSec? }` and `pollQr(key)` → `{ status: "WAITING"|"SCANNED"|"EXPIRED"|"AUTHORIZED"|"ERROR", message?, account?, cookies?, cookieHeader?, cookieDomains?, userVariables? }`.
   - **Mandatory Anonymous QR Rule**: Every request in `createQr`/`pollQr` MUST pass `withCredentials: false, saveResponseCookies: false, headers: { Cookie: "" }`; skip empty/`Max-Age=0` `Set-Cookie` entries; declare a single root domain in `cookieDomains`.
   - **False-Positive Guard**: `AUTHORIZED` succeeds only if `account` is present, `getAuthStatus().loggedIn === true`, or cookies satisfy `webAuth.requiredCookies`.
4. **`getAuthStatus()` & `logout()`**: Profile info (`id`, `nickname`, `avatarUrl`, `vipLabel`) is returned from `getAuthStatus()` / `pollQr()` (no separate `getUserInfo` hook). `logout()` always wipes CookieJar, `userVariables`, snapshots, and stream caches.

---

## 5. LX Music v2.0+ Stream Enhancer (`globalThis.lx`) & 6. `requestPolicy`

- **LX Enhancer**: Identified by `kind: "lx_enhancer"` or `lx.send(lx.EVENT_NAMES.inited, { sources, ... })` + `lx.on(lx.EVENT_NAMES.request, async ({ source, action, info }) => ...)`. Provides `lx.request`, `lx.utils.buffer`, `lx.utils.crypto` (`aesEncrypt`, `rsaEncrypt`, `randomBytes`, `md5`), and `lx.utils.zlib` (`inflate`/`deflate`, Promise<Buffer>, <= 8 MiB). Auto-falls back to primary source on error; skipped for podcasts.
- **`requestPolicy` & Three-Tier Priority Lanes**: Host enforces per-plugin concurrency semaphore (`maxConcurrentRequests`: `1..8`, def `3`) with **three priority lanes** (`HIGH` playback/auth > `NORMAL` interactive browse/lyrics > `LOW` background automation), pacing (`minRequestIntervalMs`: `0..5000` interactive clamp while stricter plugin-declared intervals are honored intact and automation enforces a conservative floor), **ref-counted cancellable single-flight** stream/lyric deduplication, **full `Retry-After` cooldown enforcement** (`respectRetryAfter`: def `true` — host never truncates server-provided cooldown windows; requests whose wait budget is smaller than the remaining cooldown fail fast with `retryAfterMs`, unknown recovery windows halt automatic retries, and cooldown-aware guards suppress stealth auto-refreshes), `maxPlaylistBatchSize` (`1..100`, def `25` tracks per sequential playlist write batch), and `allowPreload`/`allowDownload` overrides. Never batch-call `getMediaSource` during list/search rendering.

---

## 7. Built-In Sandbox Shims, Globals & Local Verification CLI

- **Built-in `require(...)`** (strips `node:`): `axios` (supports binary `data` and `responseType: "json"|"text"|"arraybuffer"|"bytes"|"uint8array"`), `crypto-js` (Java JCA: hashes, HMAC, PBKDF2, AES CBC/ECB/CTR/CFB/OFB/GCM + **19 exact subpaths**: `md5`, `sha1`, `sha256`, `sha512`, `hmac-{md5,sha1,sha256,sha512}`, `aes`, `enc-{utf8,hex,base64,latin1}`, `mode-{cbc,ecb,ctr}`, `pad-{pkcs7,nopadding,zeropadding}`), `cheerio` (Jsoup, max 32 docs/call), `qs`/`querystring`, `he`, `dayjs`, `big-integer`, `buffer`, `url`.
- **Globals**: `env` (`os`, `language`, `userAgent`, `acceptLanguage`, `getUserVariables`, `storage`, `cookies.{get,getHeader}`, `t`), `fetch` (HLS/DASH MIME decoded as UTF-8 text; binary `body` & `bytes()`/`arrayBuffer()`), `Headers` (`getSetCookie()`), `Response`, `AbortController`/`AbortSignal`, `URL` (lowercase `hostname`)/`URLSearchParams`, `TextEncoder`/`TextDecoder`, `atob`/`btoa`, `Buffer`, `setTimeout`/`clearTimeout` (`0..5000 ms`, max 64), `process`, `console` (`log`/`info`/`warn`/`error`/`debug`, last 64 entries/eval, **1024 chars**/line, auto-captured into the host diagnostic log), `__filename`, `__dirname`, `lx` (incl. `lx.utils.zlib.{inflate,deflate}`).
- **Runtime Diagnostic Log Export & Automatic Redaction**: WeiloX records a bounded rolling log (`1,500` entries, ~`1 MiB` persisted in app cache across restarts/sandbox resets, with an aligned `768 KiB` `.log` export timeline budget and all-category error-anchored windowing) covering JS `console.*`, sandbox lifecycle/timeouts, HTTP status/latency/SSRF & allowlist blocks/429 backoff, auth events, resolved stream & correlation-ID SABR session summaries, DRM stages, and ExoPlayer/codec-fallback errors, along with device/ABI/`DeviceAudioCapabilities` (Widevine/ClearKey, `SabrSupport: v1`, Atmos/EAC3/AC3/ALAC/FLAC) and installed plugin metadata. Sensitive headers (`Authorization`, `Cookie`, `Set-Cookie`, `Media-User-Token`, `Music-User-Token`, `X-API-Key`, auth/token/session/visitor headers), secret query parameters, `Bearer`/`Basic` tokens, JWTs, cookie pairs, and SABR opaque fields (`ustreamerConfig`, `poToken`, `playbackCookie`, `reloadContext`, `reloadToken`, `sabrContext`) are automatically redacted to `[REDACTED len=N]`, and `userVariables` report key names & `SET`/`EMPTY` presence only. Users can export or one-tap share `.log` reports from **Plugin Detail → Diagnostic Logs** (single plugin) or **Settings → System → Export All Plugin Runtime Logs** (all plugins).
- **Forbidden / Absent**: `fs`, `path`, `os`, `child_process`, `cluster`, `vm`, `worker_threads`, `stream`, `events`, `zlib` (`require('zlib')` unavailable; use `lx.utils.zlib` or pure JS), `net`, `tls`, `http`, `https`, `dns`, `dgram`, Node `crypto`, `XMLHttpRequest`, `WebSocket`, `ReadableStream`, `window`, `document`, `localStorage`, `sessionStorage`, `navigator`, `crypto.subtle`, `setInterval`.
- **CLI Verification, Offline Contract Testing & Packing**:
  ```bash
  # Host version defaults to app/build.gradle.kts (override with -PhostVersion=<semver>)
  ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -Plang=en --no-daemon
  # Offline JVM contract test emitting the shared PluginTestRunReport JSON schema (optional -PoutputReport=<file> -Pjson=true)
  ./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -Plang=en --no-daemon
  ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip --no-daemon
  ```
- **On-Device Automated Plugin Testing (ADB & Loopback MCP)**: After offline checks pass, run on-device contract, runtime, and integration tests across all 49 primary hooks + 2 LX enhancer actions using the 12 `plugin.*` tools (`PLUGIN_TEST_READ` / `PLUGIN_TEST_PLAYBACK` scopes, opaque `entityRef` chaining, automatic playback context restore, and `PluginLyricsParseInspector` host lyrics parse comparison). See **[Plugin Testing Guide (`PLUGIN_TESTING_GUIDE.md`)](./PLUGIN_TESTING_GUIDE.md)**.

---

## 8. Native Wireless / USB ADB Plugin Install, Preview & Hot-Reload

WeiloX exposes a native `ContentProvider` channel (authority: `com.amplayer.navidrome.plugins`, i.e. `${applicationId}.plugins`) for streaming local `.js`, `.zip`, or `.wlxplugin` binaries over USB or Android wireless debugging to run dry-run validation (`preview`), install, or same-version hot-reload, then read a redacted machine-readable JSON result. See [ADB Automation & Diagnostics Guide](./ADB_AUTOMATION_GUIDE.md) for the session and pre-authorization model.

### 8.1 Endpoints & Prerequisites

| Endpoint URI | Mode | Behavior |
| :--- | :--- | :--- |
| `content://com.amplayer.navidrome.plugins/v1/preview/<REQ_ID>` | Write (`w`) | Streams plugin bytes for static + sandbox inspection without modifying installed plugins. |
| `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>` | Write (`w`) | Streams plugin bytes for inspection, then auto-updates (if allowlisted and safe) or prompts the local confirmation dialog. |
| `content://com.amplayer.navidrome.plugins/v1/preview/<REQ_ID>/result` | Read (`r`) | Returns the redacted preview JSON result (read-only, safe to poll). |
| `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>/result` | Read (`r`) | Returns the redacted install/hot-reload JSON result (read-only; **never re-triggers install**). |

- **Caller & session gate**: Accepts `adb shell` (UID `2000`) only, and requires an active ADB test session with the `plugin_install` scope enabled (started manually in **Settings → System → ADB Test Session**, or auto-started via `start_session` when pre-authorized).
- **Request ID & payload caps**: `<REQ_ID>` must match `^[A-Za-z0-9._-]{1,64}$` (rejecting `.` and `..`), cannot be reused (`request_id_conflict`), and expires after 15 minutes (`request_expired`). Single `.js` files are capped at **2 MiB**; `.zip`/`.wlxplugin` archives are capped at **4.25 MiB** (`4,456,448` bytes); empty payloads are rejected.

### 8.2 Copyable Binary Pipe Commands (Bash/zsh & Windows CMD)

Always pass `-s <SERIAL>` explicitly:

```bash
# Bash / zsh: discover USB or wireless device (after optional `adb pair` / `adb connect`)
adb devices -l

# Optional: auto-start a session when pre-authorization + plugin_install are enabled
# (device must be unlocked and WeiloX must be in the foreground)
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start_session \
  --extra scopes:s:ui_read_nav,diagnostics,plugin_install

# 1. Dry-run preview (validates package without installing)
REQ_ID="preview-$(date +%s)"
cat my-plugin.zip | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/preview/${REQ_ID}"
adb -s <SERIAL> shell content read \
  --uri "content://com.amplayer.navidrome.plugins/v1/preview/${REQ_ID}/result"

# 2. Install or same-version hot-reload (.zip / .wlxplugin / .js)
REQ_ID="install-$(date +%s)"
cat my-plugin.zip | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/install/${REQ_ID}"
adb -s <SERIAL> shell content read \
  --uri "content://com.amplayer.navidrome.plugins/v1/install/${REQ_ID}/result"
```

```cmd
REM Windows CMD: pipe raw binary bytes with input redirection (<)
set REQ_ID=preview-001
adb -s <SERIAL> exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/preview/%REQ_ID%" < my-plugin.zip
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.plugins/v1/preview/%REQ_ID%/result

set REQ_ID=install-001
adb -s <SERIAL> exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/install/%REQ_ID%" < my-plugin.zip
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.plugins/v1/install/%REQ_ID%/result
```

### 8.3 Agent JSON Contract, Hot-Reload & Security Triggers

- **Redacted JSON Schema (`schemaVersion: 1`)**: Fields include `schemaVersion`, `requestId`, `ok`, `status`, `pluginId`, `previousVersion`, `version`, `contentSha256`, `contentChanged`, `enabled`, `securityDelta` (`{ requiresReconfirmation, triggers }`), `warnings`, `errorCode`, `failedStage` (`auth` | `upload` | `validate` | `preview` | `confirmation` | `install`), and `hint` (`app_not_in_foreground` | `awaiting_user_confirmation`). Responses **never** include raw script source, cookies, tokens, header values, or `userVariables`.
- **Success vs. non-terminal/error statuses**:
  - `ok: true`: `installed` (first install), `updated` (replaced & hot-reloaded), `unchanged` (identical `contentSha256`, short-circuited with zero reinstall and zero playback disruption), `validated` (`preview` passed).
  - `ok: false`: `confirmation_required` (user must approve on device; if `hint == "app_not_in_foreground"`, bring WeiloX to foreground and poll the same `/result` URI until terminal), `rejected_by_user`, `request_expired`, or `failed` (check `errorCode`: `session_inactive`, `scope_denied`, `invalid_request_id`, `request_id_conflict`, `payload_empty`, `payload_too_large`, `preview_failed`, `install_failed`, `upload_failed`, `upload_timeout`, `session_revoked`).
- **Same-Version Hot-Reload**:
  - Installing over an existing plugin uses versioned directories plus `contentSha256` comparison. When the **same `version` string** is uploaded with a **changed `contentSha256`**, WeiloX cancels in-flight plugin tasks, clears plugin snapshots and stream caches, preserves existing `srcUrl` and LX enhancer enabled state, and immediately forces plugin Home/Library UI refresh without requiring a version bump.
- **Five Security Re-Confirmation Triggers (`PluginSecurityTrigger`)**: Even for allowlisted dev plugins, any of these triggers sets `securityDelta.requiresReconfirmation = true` and forces local human approval:
  1. `network_scope_expanded` (`NETWORK_SCOPE_EXPANDED`): adds outbound hosts, removes an allowlist, or relaxes `allowPrivateNetwork`.
  2. `sensitive_capability_or_headers_added` (`SENSITIVE_CAPABILITY_OR_HEADERS_ADDED`): changes `kind`, expands declarative `requestHeaders`, or adds sensitive/write/auth/delegated-DRM capabilities.
  3. `auth_method_changed` (`AUTH_METHOD_CHANGED`): changes `webAuth`, `qrAuth`, or secret/sensitive `userVariables`.
  4. `version_downgrade` (`VERSION_DOWNGRADE`): incoming semantic version is lower than installed.
  5. `source_conflict` (`SOURCE_CONFLICT`): existing plugin is bound to a remote `srcUrl`, while incoming is local or points to a different URL.
- **Persistent Dev Plugin Auto-Update Under Pre-Auth**:
  - The local confirmation dialog offers **Install Once**, **Allow Updates This Session**, **Allow Updates Across Restarts** (when ADB pre-authorization is enabled), and **Cancel**.
  - Persisted dev `pluginId` entries live in private `noBackupFilesDir` (excluded from Android Auto Backup and WeiloX Backup v5) and can be revoked individually by tapping plugin chips in **Settings → System → ADB Test Session**, or cleared globally via **Revoke Auto-Start Authorization**.

---

## 9. Pre-Flight Checklist

- [ ] `plugin.json` validates against `plugin.manifest.schema.json` (`schemaVersion: 1`, explicit `id` if `name` is localized, PNG/WebP/JPEG icon `<= 128 KiB`, `<= 64` files, `<= 4 MiB` unpacked).
- [ ] Both `locales/en.json` and `locales/zh-CN.json` cover every manifest and runtime `env.t(...)` string.
- [ ] `networkPolicy.allowedHosts` covers every API, CDN, artwork, redirect, and DRM license domain (no bare `"*"`, `allowPrivateNetwork: false` for public services).
- [ ] Pagination is 1-based with accurate `isEnd: true`; `duration` is in seconds; `getMediaSource` honors `options.qualityTier` ceiling & marks trials `isPreview: true`; SABR v1 returns HTTPS URL + explicit `expiresInSec >= 10` + valid `sabr` launch config (no cookies/tokens/scripts); errors use the 14 standard `PluginErrorCode`s.
- [ ] Both `verifyPluginScript` and `testPluginContract` pass for `en` and `zh-CN` with zero errors, zero warnings, and zero top-level network calls.
