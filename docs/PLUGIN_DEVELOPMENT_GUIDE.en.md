# WeiloX Plugin Development Guide (Quickstart, Core Contract & Hot-Reload)

> **Language / 语言**: English (Current) · [简体中文指南 (`PLUGIN_DEVELOPMENT_GUIDE.md`)](./PLUGIN_DEVELOPMENT_GUIDE.md)
>
> **Plugin Development Doc Suite (Read by Purpose)**:
> - **Quickstart, manifest, core 64 hooks & ADB hot-reload (this file)**: plugin formats, `plugin.json`, sandbox & network security, 6 entities, all 64 runtime hooks, 14 error codes, local CLI verification, and native wireless/USB ADB hot-reload.
> - **Advanced contracts & troubleshooting**: [PLUGIN_DEVELOPMENT_ADVANCED.en.md](./PLUGIN_DEVELOPMENT_ADVANCED.en.md) — `getMediaSource` (HLS/DASH/SABR v1/MediaDrm/chunked Range/pre-warming), `getLyric`, podcasts & declarative UI extensions, 3-mode auth, LX enhancers, `requestPolicy`, built-in shims, redacted diagnostic log export, and pre-flight checklist.
> - **Automated plugin testing**: [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) (daily workflows) · [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md) (64-hook matrix & schemas).
> - **Standalone SDK & Reference Plugin**: [**WeiloX-Plugin-SDK**](https://github.com/KevinChen222/WeiloX-Plugin-SDK) (recommended — no Android host checkout required) · Schema [`plugin.manifest.schema.json`](./plugin-sdk/plugin.manifest.schema.json) · Types [`weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts) · Full 64-Hook Starter [`demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json) · Single-File Starter [`demo-plugin.js`](./plugin-sdk/demo-plugin.js) · **Standalone Multi-Instance Self-Hosted Reference Plugin (Navidrome / OpenSubsonic)**: [`plugins/navidrome/`](../plugins/navidrome/plugin.json).

> [!IMPORTANT]
> **Clean-Room Notice**: WeiloX is an open-source audio player host and isolated QuickJS sandbox runtime. It does **not** bundle, host, or ship any third-party platform scripts or streaming endpoints; all plugins are authored and imported independently by developers or users. All `*.example.com` hosts are fictional placeholders. Host version SSOT: [`app/build.gradle.kts`](../app/build.gradle.kts) / `DEFAULT_HOST_VERSION`.

---

## 1. Plugin Formats, `plugin.json` (`schemaVersion = 1`) & Archive Security

### 1.1 Formats (Host detects `.zip`/`.wlxplugin` via magic bytes `PK\x03\x04`, else UTF-8 `.js`)

| Format | Recommended Use | Metadata Location | Key Capabilities |
| :--- | :--- | :--- | :--- |
| **Modular `.zip` / `.wlxplugin`** (Recommended) | Production sources with icons, podcasts, extensions & multi-file `require('./...')` | `plugin.json` + `locales/*.json` | Zero-build relative `require` (`.js`/`.cjs`/`.json`), live relocalization, `primary` or `lx_enhancer` |
| **Single-File `.js`** | Lightweight or legacy MusicFree-compatible scripts | `module.exports` + inline `i18n` | All 64 primary hooks (`62` top-level + `qrAuth.{createQr,pollQr}`), live relocalization, 3-mode auth |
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
| `minHostVersion` | `string` | No | — | Minimum WeiloX SemVer (alias `minAppVersion`; `"2.0.36"` for podcasts/extensions, `"2.0.38"` for live bilingual i18n, `"2.0.51"` for SABR v1 & native auth parity, `"2.0.73"` for multi-instance/`endpoint_list`/`CatalogSyncFacet`/62-hook parity) |
| `srcUrl` | `string` | No | — | `http(s)://` URL for 24h throttled update checks |
| `cacheControl` | `string` | No | `"no-store"` | Ephemeral URL memory reuse: `"cache"`/`"allow"`/`"no-cache"`/`"no-store"`/`"no_store"` |
| `audioByteCachePolicy` | `string` | No | `"allow"` | Disk byte-cache policy: `"allow"` \| `"no-store"` (plaintext `SimpleCache` for non-DRM progressive streams; isolated encrypted HLS ciphertext segment pool for DRM HLS; plaintext & `.m3u8` remain forbidden for DRM) |
| `supportedSearchType` | `string[]` | No | `["music"]` | `"music"`, `"album"`, `"artist"`, `"sheet"`, `"podcast"`, `"podcast_episode"` |
| `primaryKey` | `string[]` | No | — | Optional MusicFree compatibility keys (e.g. `["id"]`) |
| `networkPolicy` / `requestPolicy` / `scrobblePolicy` / `requestHeaders` | `object`/`array` | No | See §2 & Advanced | Host allowlist, concurrency/rate limits, optional listening-history (`scrobble`) lifecycle policy, and image/audio header rules |
| `userVariables` / `webAuth` / `qrAuth` | `array`/`object` | No | — | Three-mode native auth & config (`text`, `password`, `boolean`, `select`, and native `endpoint_list` with `endpointListSpec`; see [Advanced Guide](./PLUGIN_DEVELOPMENT_ADVANCED.en.md)) |
| `librarySections` / `hiddenLibraryCategories` / `customSearchTypes` | `array` | No | `[]` | Declarative extensions (v2.0.36+, see [Advanced Guide](./PLUGIN_DEVELOPMENT_ADVANCED.en.md); alias `customSearchTabs`) |
| `supportsMultiInstance` | `boolean` | No | `false` | When `true`, allows creating multiple isolated server/account instances (`plugin:<pkg>@<inst>`) sharing one read-only package & bytecode cache with isolated credentials, endpoints, cookies, storage, and catalog scope |

### 1.3 Deterministic `pluginId`, Live Bilingual i18n (v2.0.38+) & Relative `require`

- **Zero-Loss In-Place Upgrades**: When `id` is omitted, `normalized = name.trim().toLowerCase()`, non-ASCII alphanumerics collapse to `_` (trimmed, max 24 chars → `slug`). If `slug.length >= 3`, `pluginId = "<prefix>_<slug>"`, else `"<prefix>_<sha256_12>"` (`mf` for primary, `lx` for enhancer). Matches single-file `platform` identically, preserving encrypted cookies, `userVariables`, `env.storage`, and attached enhancers.
- **Live Zero-Reinstall Language Switching (`zh-CN` / `en`)**: Ship both `locales/en.json` and `locales/zh-CN.json` (or inline `i18n` for `.js`). When users switch language in Settings, `env.language` updates live and WeiloX relocalizes `name`, `description`, `userVariables[].{name,hint,options[].label}`, `webAuth.hint`, `qrAuth.hint`, `librarySections[].{title,subtitle}`, and `customSearchTypes[].title` without reinstalling or clearing credentials (missing `@i18n:` keys fall back to `en`). Always use `env.t(key, [fallback,] params?)` at runtime.
- **Relative `require('./...')`**: Built-in shims resolve first (stripping `node:` prefix; **no `node_modules`**). Relative paths resolve exact → `.js` → `.cjs` → `.json` → `/index.js` → `/index.cjs` → `/index.json`, with safe CommonJS cycles and SHA-256 QuickJS bytecode LRU caching.

### 1.4 Hard Archive Security Limits (Rejected on Import)

- Raw ZIP `<= 4.25 MiB` (`4,456,448` bytes; Backup v6 local embed cap: `<= 2 MiB`, zero credentials ever exported); uncompressed total `<= 4 MiB` (stream-metered); single text file `<= 1 MiB` UTF-8; single `.js` `<= 2 MiB`; max **64** files; icon `<= 128 KiB` with strict **PNG/WebP/JPEG** magic bytes.
- Blocks Zip Slip (`../`, leading `/`, `\`, control chars), UNIX symlinks, forbidden extensions (`.so`, `.dex`, `.jar`, `.apk`, `.exe`, `.sh`, `.wasm`, `.svg`, `.xml`, `.html`), and embedded ELF/DEX/ZIP magic bytes.

---

## 2. Security Sandbox, `networkPolicy`, `requestHeaders` & Encrypted Storage

- **Isolated Process, Worker Pool & Quotas**: Runs in `:source_sandbox` (`isolatedProcess="true"`) on QuickJS ES2020+ using a **4-thread worker pool** (`MAX_WORKER_THREADS = 4`) with a **fresh VM per call** (no cross-call globals) and package-level `(codeSha256, modulePath)` bytecode caching. Active plugin playback extends idle sandbox keep-alive to **10 minutes** (re-arming **45 s** reclaim on pause, stop, or switching to a non-plugin source). Limits: **`3,000 ms`** sync JS turn watchdog (`WATCHDOG_SINGLE_CALL_TIMEOUT`), **`20,000 ms`** total wall-clock (`WATCHDOG_TOTAL_TIMEOUT`), **`32 MiB`** JS heap, **`1 MiB`** stack, **`12 MiB`** IPC frame, HTTP timeout clamped **`500–15,000 ms`** (def `10,000 ms`), **`8 MiB`** HTTP response body. In-flight HTTP cancellation is isolated per invocation; `env.storage` uses async coalescing encrypted flushes.
- **`networkPolicy`, Dynamic Endpoint Allowlists, Generic TOFU TLS & `PerSourceTrafficBudget`**: `{ allowedHosts: ["api.example.com", "*.cdn.example.com"], allowPrivateNetwork: false, deriveHostsFromEndpointVariables?: boolean }`. Enforced on initial requests, every `301/302/303/307/308` & SABR redirect hop, stream URLs, and MediaDrm `licenseUrl`s. Self-hosted plugins (see [`plugins/navidrome/`](../plugins/navidrome/plugin.json)) can declare a `userVariables` entry of `type: "endpoint_list"` (`endpointListSpec: { maxEndpoints, allowInsecureHttp, supportsTofuPinning, defaultRouteMode, defaultUrlPlaceholder }`) alongside `deriveHostsFromEndpointVariables: true`: the host derives exact allowed hosts strictly from user endpoints (fail-closed when empty), provides generic per-endpoint TOFU TLS certificate pinning (`TofuCertificateRegistry`), routes multi-endpoint failover (`AUTO`/`PREFER_PINNED`/`LOCK_PINNED`), exposes `env.endpoints`, `env.network`, and `env.reportEndpointOutcome(endpointId, { ok, latencyMs?, statusCode?, errorCode? })`, and coordinates QuickJS HTTP, Media3 streaming, Coil cover fetches, and downloads under a unified `PerSourceTrafficBudget` (`PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND`, default 4 slots with reserved playback lane). Avoid bare `"*"`. Blocks loopback/LAN/link-local/CGNAT/reserved IPs & DNS rebinding unless `allowPrivateNetwork: true` is user-approved, and strips **all sensitive auth/token/cookie headers** on cross-host/port/HTTPS→HTTP redirects.
- **`requestHeaders` & `{size}`**: Rules `[{ hosts, kinds: ("image"|"audio")[], headers }]`. No bare `"*"` or hop-by-hop headers (`Host`, `Content-Length`, `Transfer-Encoding`, `Connection`, `Upgrade`, `TE`, `Trailer`, `Proxy-Connection`) or `\r\n\0`. Supports lazy `{var:<key>}` and `{storage:<key>}` (omitted if empty). Artwork URLs with `{size}`/`%7Bsize%7D` expand to `64..4096` (default `640`); use fixed sizes (e.g. `240`) for `account.avatarUrl`.
- **Encrypted Cookies, Multi-Instance Isolation, `CatalogSyncFacet` & Backup v6**: Per-instance Android Keystore AES-256-GCM `CookieJar` preserving `SameSite` and enforcing `__Secure-`/`__Host-` semantics (isolated by `scopeKey = <packageId>@<instanceId>` when `supportsMultiInstance: true`, exposing `env.packageId` and `env.instanceId`). Outbound requests default to the sanitized browser/session `User-Agent` (no `; wv`) and active `Accept-Language` (explicit plugin headers always win; `Accept-Encoding: identity` is preserved; no host-identifying `X-Client` header is injected). Explicit `Cookie` merges unless `headers["X-WeiloX-Replace-Cookie"] = "true"` or `withCredentials: false` / `credentials: "omit"` / `Cookie: ""`; response `headers['set-cookie']` is `string[]`. Scripts can read live RFC 6265 / `networkPolicy`-scoped cookies via `env.cookies.{get(urlOrDomain), getHeader(urlOrDomain)}` and inspect `env.userAgent` / `env.acceptLanguage`. `env.storage.{get,set,remove,keys}` limits: **`128` keys, `<= 256` char key, `<= 64 KiB`/key, `<= 256 KiB` total** (`STORAGE_QUOTA_EXCEEDED`). Default streaming plugins (`supportsFullCatalogSync == false`) perform **0 Room writes** and keep account-scoped SWR snapshots that wipe on logout/uninstall; **only plugins exporting `syncCatalogPage` (`CatalogSyncFacet`, `supportsFullCatalogSync == true`)** mirror host-sanitized catalog entities into Room v18 scoped by `serverId`. Secrets, cookies, plaintext `userVariables`, and `env.storage` never enter Backup v6 (which only optionally backs up non-sensitive multi-instance topology).

---

## 3. Core Primary Source Contract (6 Entities, All 64 Hooks & 14 Error Codes)

> For streaming/HLS/DASH/SABR v1/MediaDrm, lyrics, podcast guardrails, and declarative UI extensions, see [PLUGIN_DEVELOPMENT_ADVANCED.en.md](./PLUGIN_DEVELOPMENT_ADVANCED.en.md).

### 3.1 Six Domain Entities & Lossless `sourcePayloadJson` (`<= 64 KiB`)

Host preserves the entire returned JSON object (up to **64 KiB**, pruning nested arrays `> 16` if exceeded) in `sourcePayloadJson` and restores all custom private fields verbatim on downstream hooks. Leading `//` URLs auto-upgrade to `https:`. Any entity may include an optional `shareUrl` (aliases: `webUrl`, `externalUrl`, `shareLink`; strictly validated `http://`/`https://`), which the host can extract directly for link sharing even when `getShareLink` is not exported.

- **`MusicItem`**: `id` (req), `title` (`name`, req), `artist` (`singer`), `artistId`, `artists: [{id, name}]`, `album`, `albumId`, `artwork` (`coverImg`/`picUrl`), `duration` (**seconds**; `> 36000` treated as ms), `trackNumber`, `discNumber` (`disc`), `year`, `originalReleaseDate` (`releaseDate`/`date`), `genres` (`genre`), `isExplicit`/`explicit` (bool / `1`/`0` / `"true"`/`"false"`) / `explicitStatus` (`"explicit"`|`"clean"`|`"notExplicit"`|`"none"`) / `contentRating` (`"explicit"`|`"clean"`), `recordLabel` (`label`/`recordLabels`/`company`/`publisher`), `catalogNumber`, `releaseVersion` (`edition`/`version`), `musicBrainzId`, `userRating` (`1..5`; `0` or out-of-range treated as unrated), `shareUrl` (`webUrl`/`externalUrl`/`shareLink`), `qualities` (`qualitys`), `recommendReason` (`reason`), `expandAlbumOnSinglePlay` (`boolean`; fallback album continuation via `getAlbumInfo` when `getPlaybackContinuation` is not exported), `lxSource` (`source`).
- **`AlbumItem`**: `id` (req), `title` (`name`, req), `artist`, `artistId`, `artists`, `albumArtists`, `artwork`, `originalReleaseDate` (`releaseDate`/`date`, preserving `YYYY`/`YYYY-MM`/`YYYY-MM-DD` precision), `year`, `worksNum` (`songCount`/`trackCount`), `durationSec` (`duration`), `genres` (`genre`), `isCompilation`, `releaseTypes` (`string[]`, e.g. `["album","live"]`, `["ep"]`, `["single"]`), `discTitles`, **tri-state explicit** `isExplicit`/`explicit` (`true`/`false`/omitted `null`; also accepts `1`/`0`/`"true"`/`"false"`)/`explicitStatus`/`contentRating`, **editorial description** `description`/`editorialNotes` (plain string or `{ standard?, short? }`)/`notes`/`comment`/`summary`/`intro`/`desc` (natural paragraphs preserved; raw JSON dumps rejected), **commercial metadata** `copyright` (`copyrightText` or `pLine`+`cLine` newline-joined verbatim; never fabricated), `recordLabel` (`label`/`recordLabels`/`company`/`publisher`, deduped & excluding entries identical to `copyright`), `releaseVersion` (`edition`/`version`), `catalogNumber`, `musicBrainzId`.
- **`ArtistItem`**: `id` (req), `name` (`title`, req), `avatar` (`artwork`/`picUrl`), `albumNum` (priority `albumNum` → `albumCount` → `worksNum`; **album count, not song count**).
- **`SheetItem`**: `id` (req), `title` (`name`, req), `coverImg` (`artwork`/`picUrl`), `description` (`copywriter`), `artist` (`createUserName`), `worksNum` (`songCount`), `isPrivate`, optional flat-list grouping `isLiked`/`subscribed`/`isSubscribed`/`isCreated`/`group`.
- **`PodcastItem`**: `id` (req), `title` (`name`, req), `host` (`author`/`artist`/`dj`), `hostId`, `description` (`desc`/`summary`), `category`, `artwork` (`coverImg`/`picUrl`/`coverUrl`), `episodeCount` (`programCount`/`worksNum`), `subscriberCount` (`subCount`), `playCount`, `latestEpisodeTimeMs` (epoch ms), `subscribed` (`subed`).
- **`PodcastEpisodeItem`**: `id` (req, **prefix `ep_`**; host auto-prefixes if omitted), `title` (req), `mediaType: "podcast_episode"` (host stamps `__weiloxMediaType`), `episodeId`, `podcastId` (`radioId`/`albumId`), `podcastTitle` (`podcastName`/`album`), `host`, `hostId`, `artwork`, `duration` (**integer seconds**; `<= 86400` treated as sec, `> 86400` as ms; `durationMs` takes precedence), `episodeDescription` (`description`/`desc`, Show Notes), `publishedAtEpochMs` (ms), `episodeNumber` (`serialNum`), `playCount`.

### 3.2 All 64 Runtime Hooks (1-based `page`; omitted `isEnd` = `true`; empty array forces `isEnd = true`; never repeat pages)

- **Search & Suggestions (2)**: `search(query, page, type)`, `getSearchSuggestions(query)` (max 20).
- **Discovery, Charts & Radio (6)**: `getRecommendSheetTags()`, `getRecommendSheetsByTag(tag, page)`, `getTopLists()`, `getTopListDetail(topListItem, page)`, `getSimilarSongs(item, count?)`, `getRandomSongs({ size?, genre?, musicFolderId? })`.
- **Details, Import & Shares (11)**: `getAlbumInfo(albumItem, page)` *(accepts both `albumItem` and `album` payloads; `page > 1` preserves page-1 album metadata)*, `getMusicSheetInfo(sheetItem, page)`, `getArtistWorks(artistItem, page, type: "music"|"album")` *(optional `artistItem`/`artist` hydrates artist photo & metadata; `originalReleaseDate`/`releaseDate`/`date` preserves exact `YYYY`/`YYYY-MM`/`YYYY-MM-DD` precision)*, `getArtistInfo(artistItem)` *(returns `{ biography?|bio?, similarArtists?: ArtistItem[], musicBrainzId?, externalUrl?|lastFmUrl?, avatar?|portraitUrl?|artwork?|picUrl?, artistItem?|artist?, heroImages?|heroImage?, aliases?|aliasNames?, region?, genres?, origin?, birthDate?, latestRelease?, featuredRelease?, topSongs?, actions? }` or `null`)*, `getArtistSections(artistItem)` *(declarative artist-page shelves; unknown `itemType` skipped, empty terminal sections collapsed)*, `getArtistSectionItems(artistItem, sectionId, pageOrCursor)`, `importMusicSheet(urlLike)`, `importMusicItem(urlLike)`, `getShareLink(itemType, item, options?)` *(alias `getShareUrl`; falls back to entity `shareUrl`/`webUrl`/`externalUrl`)*, `listShares()`, `deleteShare(shareId)`.
- **Playback, Cover Art, Continuation, DRM & Lyrics (7)**: `getMediaSource(item, quality, options)` *(supports `purpose`, `networkType`, `transcodeProfile`, `timeOffsetSec`, `estimateContentLength`, and `fallbackCandidates`)*, `getCoverArt(coverArtId, sizePx?)` *(enables opaque `coverArtId` mapping and multi-endpoint artwork failover)*, `getAnimatedArtwork(albumItem)` *(returns optional `{ squareVideoUrl?, tallVideoUrl?, aspectRatio?, mimeType?, headers?, previewFrameUrl?, cacheControl?, sourceKind? }` or `null` for ordinary static albums)*, `getPlaybackContinuation(item, { entryPoint?, maxItems? }?)` *(returns `MusicItem[]` or `{ songs|data?, sourceContext?: { title, type?, sourceId? } }` to append into `QueueSection.CONTINUATION` after single-song play from Search/Home even with Autoplay off; takes precedence over `expandAlbumOnSinglePlay`)*, `acquireDrmLicense(request)`, `getAvailableQualities(item)`, `getLyric(item)` *(supports multi-track `structuredTracks`, `romanization`, `voiceAgent`, `backgroundLines`, `offsetMs`)*.
- **Auth (4)**: `getAuthStatus()`, `logout()`, `qrAuth.createQr()`, `qrAuth.pollQr(key)`.
- **Account Library, Cloud Queue & Daily (10)**: `getUserPlaylists(page)`, `getUserLikedSongs(page)`, `getUserLikedSongIds()`, `getUserSavedAlbums(page)`, `getUserFollowedArtists(page)`, `getUserRecentSongs(limit /* 1..500 */)`, `getDailyRecommendSongs()`, `getDailyRecommendPlaylists()`, `getPersonalFm()`, `getPlayQueue()`.
- **Bidirectional Mutations & Scrobble (14)**: `setSongLiked(item, liked)`, `setSongRating(item, rating /* 0..5, 0 clears */)`, `scrobble({ items, submission })` *(backward-compatible; each `ScrobbleItem` preserves full `song` metadata + `sourcePayloadJson` both online and offline, plus optional `startedAtEpochMs`, `endedAtEpochMs`, `playedDurationMs`, `durationMs`, `startPositionMs`, `endPositionMs`, `playbackSpeed`, `endReason`, `eventType`, `mediaType`, `sourceContext`, and `isOfflinePlayback`; returning `false` triggers bounded retry/quarantine rather than silent drop)*, `savePlayQueue({ songs, songIds, currentIndex?, currentSongId?, positionMs })`, `checkCollectionSaved(type: "sheet"|"album"|"artist"|"podcast", item)`, `setCollectionSaved(type, item, saved)`, `createPlaylist({ title, description?, isPrivate, initialSongs? })`, `deletePlaylist(sheet)`, `addSongsToPlaylist(sheet, items)`, `removeSongsFromPlaylist(sheet, items, { songIndexes? }?)`, `renamePlaylist(sheet, newTitle)`, `updatePlaylistMetadata(sheet, { title?, description?, isPrivate? })`, `replacePlaylistTracks(sheet, items, { name?, isPrivate?, enforcePrivateLock? }?)`, `reorderPlaylistTracks(sheet, fromIdx, toIdx)` (0-based).
- **Catalog Taxonomy & Full-Catalog Sync (3)**: `getMusicFolders()`, `getGenres()`, `syncCatalogPage({ scope, cursor?, limit?, musicFolderId?, albumListType?, genre?, fromYear?, toYear?, background? })` *(enables `supportsFullCatalogSync`)*.
- **First-Class Podcasts (4 · v2.0.36+)**: `getPodcastInfo(podcast, page, { sortOrder: "newest"|"oldest" })`, `getPodcastEpisodes(podcast, page, opts)`, `getUserSubscribedPodcasts(page)`, `getRecommendPodcasts(page)`.
- **Flexible Extensions (3 · v2.0.36+)**: `getLibrarySections()`, `getLibrarySectionItems(sectionId, page)`, `getHomeSections()` *(sections support optional `displayStyle?: "auto"|"square_rail"|"portrait_editorial"`, `attribution?: { label, title, coverArtId?, targetType?, targetId? }`, `hasMore?`, `seeAllTargetId?`; items support optional `isExplicit?`)*.

`getAnimatedArtwork` and external artwork metadata use the first valid URL in each group. Square videos use `squareVideoUrl`, `squareUrl`, `square_url`, then `url` (plugins also accept `uri`). Portrait videos use `tallVideoUrl`, `tallUrl`, `url_tall`, `tall_url`, then `portraitVideoUrl`. Album pages prefer portrait video and center-crop square video without stretching it.

### 3.3 Standard Error Codes (14 `PluginErrorCode`s)

Throw `Error` with `err.code` (plus optional `err.httpStatus` / `err.retryAfterMs` / `err.unknownRecovery`) set to one of these **14** codes (case-insensitive, `-` → `_`, common aliases normalized) and a localized `env.t(...)` message — preserved intact across browse, detail, search, automation tools, and **Now Playing**:
`AUTH_REQUIRED` · `AUTH_EXPIRED` · `VERIFICATION_REQUIRED` · `SUBSCRIPTION_REQUIRED` · `GEO_RESTRICTED` · `STREAM_PROTECTION_REQUIRED` · `SETUP_REQUIRED` · `RATE_LIMITED` · `UNAVAILABLE` · `UNSUPPORTED` · `NETWORK` · `TIMEOUT` · `INVALID_RESPONSE` · `SCRIPT_ERROR`.

---

## 4. Local Verification CLI & Native ADB Plugin Hot-Reload

### 4.1 CLI Verification, Offline Contract Testing & Packing

```bash
# Host version defaults to app/build.gradle.kts (override with -PhostVersion=<semver>)
./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -Plang=en --no-daemon
./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=plugins/navidrome -Plang=en --no-daemon
# Offline JVM contract test emitting the shared PluginTestRunReport JSON schema (optional -PoutputReport=<file> -Pjson=true)
./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg -Plang=en --no-daemon
./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=plugins/navidrome -Plang=en --no-daemon
# Pack versioned modular archives (<id>-v<version>.wlxplugin recommended)
./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/weilox-sdk-modular-demo-v1.2.0.wlxplugin --no-daemon
./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=plugins/navidrome -PoutputZip=/tmp/weilox-navidrome-v1.0.0.wlxplugin --no-daemon
```

- **On-Device Automated Plugin Testing (ADB & Loopback MCP)**: After offline checks pass, run on-device contract, runtime, and integration tests across all 64 primary hooks + 2 LX enhancer actions using the 12 `plugin.*` tools. See **[Plugin Testing Guide (`PLUGIN_TESTING_GUIDE.md`)](./PLUGIN_TESTING_GUIDE.md)**.

### 4.2 Native Wireless / USB ADB Plugin Install, Preview & Hot-Reload

WeiloX exposes a native `ContentProvider` channel (authority: `com.amplayer.navidrome.plugins`, i.e. `${applicationId}.plugins`, registered in `app/src/main/AndroidManifest.xml` for both Debug and signed Release APKs) for streaming local `<id>-v<version>.wlxplugin`, `.zip`, or `.js` binaries over USB or Android wireless debugging to run dry-run validation (`preview`), install, or same-version hot-reload, then read a redacted machine-readable JSON result. Whenever an ADB session or pre-authorization is available on an emulator or authorized device, **always prioritize streaming plugin packages directly via this channel** instead of manual UI tapping or importing files from Downloads. See [ADB Automation Guide](./ADB_AUTOMATION_GUIDE.md) for the session and pre-authorization model.

| Endpoint URI | Mode | Behavior |
| :--- | :--- | :--- |
| `content://com.amplayer.navidrome.plugins/v1/preview/<REQ_ID>` | Write (`w`) | Streams plugin bytes for static + sandbox inspection without modifying installed plugins. |
| `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>` | Write (`w`) | Streams plugin bytes for inspection, then auto-updates (if allowlisted and safe) or prompts the local confirmation dialog. |
| `content://com.amplayer.navidrome.plugins/v1/preview/<REQ_ID>/result` | Read (`r`) | Returns the redacted preview JSON result (read-only, safe to poll). |
| `content://com.amplayer.navidrome.plugins/v1/install/<REQ_ID>/result` | Read (`r`) | Returns the redacted install/hot-reload JSON result (read-only; **never re-triggers install**). |

- **Caller & limits**: Accepts `adb shell` (UID `2000`) only with an active ADB test session + `plugin_install` scope. `<REQ_ID>` matches `^[A-Za-z0-9._-]{1,64}$`, cannot be reused (`request_id_conflict`), expires after 15 min (`request_expired`). Caps: `.js <= 2 MiB`, `.zip`/`.wlxplugin <= 4.25 MiB` (`4,456,448` bytes).

```bash
# Bash / zsh: always pass -s <SERIAL> explicitly
adb devices -l

# Optional: auto-start a pre-authorized session (device unlocked + WeiloX foreground)
adb -s <SERIAL> shell content call \
  --uri content://com.amplayer.navidrome.debug \
  --method start_session \
  --extra scopes:s:ui_read_nav,diagnostics,plugin_install

# 1. Dry-run preview
REQ_ID="preview-$(date +%s)"
cat my-plugin-v1.0.0.wlxplugin | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/preview/${REQ_ID}"
adb -s <SERIAL> shell content read \
  --uri "content://com.amplayer.navidrome.plugins/v1/preview/${REQ_ID}/result"

# 2. Install or same-version hot-reload (.wlxplugin / .zip / .js)
REQ_ID="install-$(date +%s)"
cat my-plugin-v1.0.0.wlxplugin | adb -s <SERIAL> exec-in \
  "content write --uri content://com.amplayer.navidrome.plugins/v1/install/${REQ_ID}"
adb -s <SERIAL> shell content read \
  --uri "content://com.amplayer.navidrome.plugins/v1/install/${REQ_ID}/result"
```

```cmd
REM Windows CMD: pipe raw binary bytes with input redirection (<)
set REQ_ID=preview-001
adb -s <SERIAL> exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/preview/%REQ_ID%" < my-plugin-v1.0.0.wlxplugin
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.plugins/v1/preview/%REQ_ID%/result

set REQ_ID=install-001
adb -s <SERIAL> exec-in "content write --uri content://com.amplayer.navidrome.plugins/v1/install/%REQ_ID%" < my-plugin-v1.0.0.wlxplugin
adb -s <SERIAL> shell content read --uri content://com.amplayer.navidrome.plugins/v1/install/%REQ_ID%/result
```

- **Agent JSON Contract, Hot-Reload & Security Triggers**: `/result` returns redacted `schemaVersion: 1` JSON (`ok`, `status`, `pluginId`, `version`, `contentSha256`, `contentChanged`, `securityDelta`, `errorCode`, `failedStage`, `hint`). Identical `contentSha256` short-circuits as `unchanged`; same `version` with changed `contentSha256` hot-reloads in place; any of the 5 security triggers (`network_scope_expanded`, `sensitive_capability_or_headers_added`, `auth_method_changed`, `version_downgrade`, `source_conflict`) forces local human confirmation.

---

## Next Steps

- For adaptive/SABR v1/MediaDrm streaming, lyrics, podcasts, UI extensions, 3-mode auth, LX enhancers, `requestPolicy`, built-in shims, redacted diagnostic log export, and the pre-flight checklist, see **[PLUGIN_DEVELOPMENT_ADVANCED.en.md](./PLUGIN_DEVELOPMENT_ADVANCED.en.md)**.
