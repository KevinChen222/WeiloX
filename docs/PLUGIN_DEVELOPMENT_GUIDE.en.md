# WeiloX Audio Source Plugin Development Guide (v2.0.42)

> **Language / 语言**: English (Current) · [简体中文完整规范 (`PLUGIN_DEVELOPMENT_GUIDE.md`)](./PLUGIN_DEVELOPMENT_GUIDE.md)

> [!IMPORTANT]
> **Scope & Clean-Room Notice**
> - **Open-Source Host Only**: WeiloX is an open-source audio player host and isolated QuickJS sandbox runtime. It does **not** bundle, host, or ship any third-party platform scripts or streaming endpoints; all plugins are authored and imported independently by developers or users.
> - **Self-Contained Specification (v2.0.42)**: Covers modular `.zip` / `.wlxplugin` packages, `plugin.json` (`schemaVersion = 1`), live zero-reinstall bilingual i18n (`zh-CN` / `en`), all **42 runtime hooks** (MusicFree catalog, account & mutations, first-class Podcasts & Episodes, custom Library/Search/Home extensions, HLS/DASH adaptive streams, Android MediaDrm + `acquireDrmLicense`), 3-mode native authentication, LX Music v2.0+ stream enhancers, sandbox security policies, and CLI verification.
> - **Official Clean-Room SDK Artifacts**:
>   - Manifest JSON Schema (Draft-07): [`docs/plugin-sdk/plugin.manifest.schema.json`](./plugin-sdk/plugin.manifest.schema.json)
>   - TypeScript / JSDoc Definitions: [`docs/plugin-sdk/weilox-plugin.d.ts`](./plugin-sdk/weilox-plugin.d.ts)
>   - Zero-Network Modular `.zip` Starter: [`docs/plugin-sdk/demo-plugin-pkg/`](./plugin-sdk/demo-plugin-pkg/plugin.json)
>   - Zero-Network Single-File `.js` Starter: [`docs/plugin-sdk/demo-plugin.js`](./plugin-sdk/demo-plugin.js)

---

## Table of Contents

1. [Modular `.zip` / `.wlxplugin` Packages & `plugin.json` (`schemaVersion = 1`)](#1-modular-zip--wlxplugin-packages--pluginjson-schemaversion--1)
2. [Bilingual Internationalization & Live Zero-Reinstall Language Switching (`zh-CN` / `en`)](#2-bilingual-internationalization--live-zero-reinstall-language-switching-zh-cn--en)
3. [Security Sandbox, `networkPolicy`, `requestHeaders` & Encrypted Storage](#3-security-sandbox-networkpolicy-requestheaders--encrypted-storage)
4. [Primary Source Contract (42 Hooks, Podcasts, Extensions, Adaptive/DRM Streams)](#4-primary-source-contract-42-hooks-podcasts-extensions-adaptivedrm-streams)
5. [Three-Mode Native Authentication (`userVariables`, `webAuth`, `qrAuth`)](#5-three-mode-native-authentication-uservariables-webauth-qrauth)
6. [LX Music v2.0+ High-Resolution Stream Enhancer (`globalThis.lx`)](#6-lx-music-v20-high-resolution-stream-enhancer-globalthislx)
7. [Built-In Sandbox Shims, Globals & Local Verification CLI](#7-built-in-sandbox-shims-globals--local-verification-cli)
8. [Pre-Flight Checklist](#8-pre-flight-checklist)

---

## 1. Modular `.zip` / `.wlxplugin` Packages & `plugin.json` (`schemaVersion = 1`)

WeiloX supports three plugin formats:

| Format | Recommended Use | Metadata Location | Live Language Switching |
| :--- | :--- | :--- | :--- |
| **Modular `.zip` / `.wlxplugin`** (Recommended) | Production sources with multi-file `require('./...')`, icon, and externalized locales | `plugin.json` + `locales/*.json` | Instant zero-reinstall relocalization from persisted `plugin.json` + `locales/*.json` |
| **Single-File `.js`** (MusicFree-compatible) | Lightweight or legacy scripts | `module.exports` + inline `i18n` | Zero-reinstall relocalization via stored script `i18n` map |
| **LX Enhancer `.js` / `.zip`** | Optional high-res stream URL / lyric resolver attached to a primary source | `/*! @name ... */` header or `plugin.json` (`kind: "lx_enhancer"`) | Live `env.language` / `locales/*.json` |

### Directory Layout

```text
my-music-plugin/
├── plugin.json             # Required manifest (schemaVersion = 1)
├── icon.png                # Optional PNG / WebP / JPEG icon (<= 128 KiB, no SVG)
├── locales/
│   ├── en.json             # English flat key-value string dictionary
│   └── zh-CN.json          # Simplified Chinese flat key-value string dictionary
└── src/
    ├── index.js            # CommonJS entry module ("main": "src/index.js")
    ├── auth.js             # Relative require("./auth")
    ├── catalog.js          # Relative require("./catalog")
    ├── playback.js         # Relative require("./playback")
    └── data.json           # JSON module require("./data.json")
```

### Hard Archive Security Limits (Rejected on Import if Violated)

- Max archive entries: **64**; max total uncompressed size: **4 MiB**; max single text file: **1 MiB**; max icon size: **128 KiB**; max Backup v5 `.zip` payload: **2 MiB**.
- Allowed file extensions: `.js`, `.cjs`, `.json`, `.png`, `.webp`, `.jpg`, `.jpeg` (SVG, `.so`, `.dex`, `.jar`, `.apk`, `.wasm`, symlinks, and Zip-Slip `../` paths are strictly rejected).
- Zero-build relative `require('./...')` resolves exact path → `.js` → `.cjs` → `.json` → `/index.js` → `/index.cjs` → `/index.json`, with safe CommonJS circular-dependency support and SHA-256 QuickJS bytecode LRU caching.

---

## 2. Bilingual Internationalization & Live Zero-Reinstall Language Switching (`zh-CN` / `en`)

Starting in WeiloX **v2.0.38**, users can switch the app language live between **Simplified Chinese (`zh-CN`)** and **English (`en`)** (or Follow System) inside **Settings → General → Language**.

### How Live Language Propagation Works

1. **Dynamic `env.language`**:
   - On every sandbox invocation, `env.language` dynamically reflects WeiloX's active in-app locale (`"zh-CN"` when Chinese is active, `"en"` otherwise — reading Android's `LocaleManager.applicationLocales` on Android 13+/14+ with `Locale.getDefault()` fallback).
   - Never cache `env.language` in persistent storage or hardcode single-language UI copy.
2. **`env.t(...)` Runtime Translation**:
   - `env.t(key, params?)` — looks up `key` (or `@i18n:key`) in the merged catalog (`locales/<lang>.json` + inline `module.exports.i18n`) for the active `env.language`, then interpolates `{param}` placeholders.
   - `env.t(key, fallback, params?)` — optional fallback string when a key is absent from the active locale dictionary.
   - When an explicit `@i18n:<key>` token is missing from the active locale, the runtime automatically falls back to `en` before stripping the prefix so raw `@i18n:` tokens never leak to users.
3. **Zero-Reinstall Metadata Relocalization**:
   - Whenever the user changes the app language in Settings, WeiloX calls `PluginManager.refreshLocalizedMetadata()` across all installed plugins **without reinstalling and without touching encrypted cookies, `userVariables`, or `env.storage`**.
   - The host automatically re-resolves and persists:
     - `name` *(Tip: always set an explicit `"id"` in `plugin.json` when using `"@i18n:plugin.name"`, so `pluginId` stays immutable across locales!)*
     - `description`
     - `userVariables[].name`, `userVariables[].hint`, `userVariables[].options[].label`
     - `webAuth.hint`, `qrAuth.hint`
     - `librarySections[].title`, `librarySections[].subtitle`
     - `customSearchTabs[].title` (alias `customSearchTypes[].title`)
   - Stale cached Home feed snapshots are invalidated and active views refresh immediately so dynamic `getHomeSections()`, `getLibrarySections()`, `getAuthStatus()`, and error messages render in the new language right away.

### Bilingual Best Practices

- **Always ship both `locales/en.json` and `locales/zh-CN.json`** (for `.zip` packages) or both `i18n.en` and `i18n["zh-CN"]` (for single-file `.js` scripts).
- **Never hardcode single-language strings** in `plugin.json`, `getHomeSections()` titles/subtitles, `getLibrarySections()`, `getAuthStatus().message`, `pollQr().message`, or `PluginSourceException` error messages — always route them through `locales/*.json` and `env.t(...)`.

```json
// plugin.json
{
  "schemaVersion": 1,
  "id": "my_bilingual_source",
  "name": "@i18n:plugin.name",
  "description": "@i18n:plugin.description",
  "main": "src/index.js"
}
```

```js
// Runtime usage in src/auth.js or src/library.js
return {
  loggedIn: false,
  message: env.t("auth.guest", "Guest mode")
};
```

---

## 3. Security Sandbox, `networkPolicy`, `requestHeaders` & Encrypted Storage

- **Isolated Process, Watchdog & Per-Eval Cancellation**: Plugins execute inside an isolated `:source_sandbox` Android service running QuickJS (`32 MiB` heap limit, `1 MiB` JS call-stack limit, `3s` single-turn JS watchdog, `20s` total execution watchdog, fresh VM per invocation). In-flight HTTP requests are isolated per sandbox invocation, so cancelling or timing out one eval never aborts unrelated concurrent plugin invocations (switching away from a source still cancels all in-flight work for the previous source).
- **Mandatory `networkPolicy`**:
  ```json
  "networkPolicy": {
    "allowedHosts": ["api.example.com", "*.cdn.example.com"],
    "allowPrivateNetwork": false
  }
  ```
  - Enforced hop-by-hop across redirects, stream URLs, and MediaDrm `licenseUrl`s.
  - Private/loopback/link-local/RFC1918/IPv6-ULA ranges are blocked by default unless `allowPrivateNetwork: true` is explicitly declared and approved by the user.
- **Declarative `requestHeaders` & `{size}` Artwork Templates**:
  - Attach scoped headers for `kinds: ["image"]` or `kinds: ["audio"]` with `{var:<key>}` and `{storage:<key>}` placeholders.
  - Wildcard host `"*"` and framing/hop-by-hop headers (`Host`, `Content-Length`, `Transfer-Encoding`, etc.) are strictly blocked.
  - Cover URLs containing `{size}` or `%7Bsize%7D` are automatically expanded to the optimal pixel dimension.
- **Per-Plugin Encrypted Storage**:
  - Cookies, `userVariables`, and `env.storage` (`128` keys max, `64 KiB` per key, `256 KiB` total) are encrypted with Android Keystore AES-256-GCM, excluded from backups, and wiped on uninstall.

---

## 4. Primary Source Contract (42 Hooks, Podcasts, Extensions, Adaptive/DRM Streams)

### 4.1 Quality Ceiling & `getMediaSource(musicItem, quality, options)`

WeiloX passes both the MusicFree 4-tier `quality` (`"low" | "standard" | "high" | "super"`) and a 3rd parameter `options = { qualityTier, maxTier, forceRefresh, deviceAudioCapabilities, excludeCodecs, preferCompatibleAudio }` carrying the exact 5-tier ceiling, forced-refresh flag (`forceRefresh: true` after HTTP 403/410 expiry, codec fallback retry, or user retry), probed device audio/DRM capabilities, and runtime codec-fallback hints:

| WeiloX Tier | `quality` (arg 2) | `options.qualityTier` / `maxTier` (arg 3) | LX `type` |
| :--- | :--- | :--- | :--- |
| `HI_RES` | `"super"` | `"hires"` | `"flac24bit"` |
| `LOSSLESS` | `"super"` | `"lossless"` | `"flac"` |
| `HIGH` | `"high"` | `"high"` | `"320k"` |
| `STANDARD` | `"standard"` | `"standard"` | `"128k"` |
| `LOW` | `"low"` | `"low"` | `"128k"` |

Treat `tier` as a **ceiling**: fall back downward (`hires → lossless → high → standard → low`) if the requested tier is unavailable.

#### Device Audio Capabilities & Runtime Codec Fallback (`options`)

- **`options.deviceAudioCapabilities`**: Lazily probed and cached once per process via standard Android `MediaCodecList` and `MediaDrm`:
  - `supportedMimeTypes: string[]` — sorted, deduplicated lowercase `audio/*` decoder MIME types (e.g. `["audio/alac", "audio/flac", "audio/mp4a-latm"]`).
  - `supportsDolbyAtmos`, `supportsAc3`, `supportsEac3`, `supportsAlac` — convenience booleans derived from `supportedMimeTypes` (`supportsDolbyAtmos` is `true` when `audio/eac3-joc` or `audio/eac3` is present).
  - `drmSchemes: ("widevine" | "clearkey")[]` — sorted lowercase `MediaDrm` schemes supported on the device.
- **`options.excludeCodecs: string[]`**: Normalized lowercase audio MIME types (e.g. `["audio/eac3-joc"]`, `["audio/ac3"]`, `["audio/alac"]`) that failed to decode at runtime; empty array `[]` on initial resolution. Avoid returning streams that require any excluded codec.
- **`options.preferCompatibleAudio: boolean`**: `true` during runtime codec-fallback retries when the host requests a broadly compatible stereo rendition (e.g. AAC / FLAC / MP3) instead of spatial or specialized codecs.
- **Recommended codec selection strategy**:
  1. When serving HLS, **prefer returning a multi-track HLS master playlist** containing both specialized/spatial tracks and a broadly compatible stereo rendition so Media3 can select a playable track automatically.
  2. When selecting a single rendition inside `getMediaSource`, consult `options.deviceAudioCapabilities` up front and honor `options.excludeCodecs` and `options.preferCompatibleAudio` during fallback retries.

### 4.2 Adaptive Streams (HLS / DASH), Android MediaDrm & Caching

`getMediaSource` returns `MediaSourceResult`:

| Field | Type | Notes |
| :--- | :--- | :--- |
| `url` | `string` (required) | Stream URL (`http://`, `https://`, or `//`). |
| `headers` | `Record<string, string>` | Per-stream headers (override declarative `requestHeaders`). |
| `streamFormat` | `"progressive" \| "hls" \| "dash"` | Alias: `formatType`. Auto-inferred from `.m3u8` / `.mpd` or `mimeType` (`application/x-mpegURL`, `application/vnd.apple.mpegurl`, `application/dash+xml`) when omitted. |
| `drm` | `PluginDrmConfig` | Optional Widevine (`"widevine"`) or ClearKey (`"clearkey"`) MediaDrm config: `{ scheme, licenseUrl, licenseHeaders, serverCertificateBase64, multiSession, usePluginLicenseHook, context }`. `licenseUrl` is strictly validated against `networkPolicy`. Enabling DRM forces `cacheControl = "no-store"`, disk `audioByteCachePolicy = "no-store"`, and `allowDownload = false` (non-preview adaptive/DRM streams still support bounded RAM-only next-track pre-warming unless `allowPreload = false`). |
| `isPreview` | `boolean` | Set `true` for trial/preview clips; forces disk `SimpleCache` bypass, disables offline download, and skips next-track pre-warming. |
| `allowDownload` / `allowPreload` | `boolean` | Per-track overrides. Host always forces `allowDownload = false` for previews, HLS/DASH, and DRM streams; `allowPreload` controls next-track preloading / RAM-only pre-warming (`isPreview: true` always skips pre-warming). |
| `cacheControl` / `audioByteCachePolicy` | `"allow" \| "no-store"` | URL cache and disk `SimpleCache` byte-cache policies. Disk `SimpleCache` is strictly disabled (zero disk writes) for `drm != null`, `hls`/`dash`, and `isPreview: true`. |
| `mimeType`, `bitrateBps`, `sampleRateHz`, `bitDepth`, `quality`, `expiresInSec` | telemetry | Surfaced in Signal Path & audio quality badges. |

#### System DRM Provisioning vs. Song License (`acquireDrmLicense`)

- **Host-Native Provisioning**: Widevine device provisioning (`executeProvisionRequest`) is always executed natively by the host (bounded ~21s total budget with 1 short-backoff retry, redacted stage telemetry, respecting system proxy/DNS without bypassing TLS/SSRF checks) and **never** invokes `acquireDrmLicense`; plugins only handle song-level license requests.
- **Mandatory Hook When Enabled**: When `MediaSourceResult.drm.usePluginLicenseHook === true`, the plugin **must** export `acquireDrmLicense` (otherwise the host fails fast with `UNSUPPORTED` during stream resolution). Media3 routes Android MediaDrm song key challenges into `acquireDrmLicense(request)`:

```js
async function acquireDrmLicense(request) {
  // request = {
  //   scheme, keyRequestBase64, defaultUrl, requestType, context,
  //   licenseUrl?, keyServerUrl?, initDataBase64?, keyIds?
  // }
  const res = await axios.post(
    "https://drm.example.com/widevine",
    { challenge: request.keyRequestBase64, trackCtx: request.context, keyIds: request.keyIds },
    { headers: { Authorization: "Bearer " + env.getUserVariables().apiToken } }
  );
  return { licenseBase64: res.data.licenseBase64 };
}
```

- Optional per-key fields (`licenseUrl`, `keyServerUrl`, `initDataBase64`, `keyIds`) are populated whenever available to correlate multi-session / multi-key license requests.
- License challenges, headers, and returned payloads are **never logged** by the host.
- **Container Zero-`default_KID` Fallback**: For DRM `cbcs` HLS/DASH/fMP4 streams whose container `tenc.default_KID` is all zeros (`00000000...`), the host automatically substitutes the unique non-zero 16-byte `KID` from the active DRM scheme's PSSH (`#EXT-X-KEY` / `moov/pssh`) at demux time (supporting key rotation across segments).

#### Disk `SimpleCache` vs. Memory-Only Next-Track Pre-Warming

- **Disk `SimpleCache`**: Strictly disabled for `drm != null` and `HLS`/`DASH` streams (zero disk writes); used only for full non-preview, non-DRM progressive streams.
- **Memory-Only Next-Track Pre-Warming**: When the next queued item is a non-preview (`isPreview !== true`) adaptive or DRM stream and `allowPreload` is not `false`, the host silently pre-resolves `getMediaSource` and pre-fetches the front-end HLS/DASH manifest, `EXT-X-MAP` init segment, and initial audio segments in RAM for fast manual track switching. Pre-warming is strictly bounded to **1 next track** and **`<= 4 MiB` in RAM**, performs **zero disk writes**, and is auto-evicted on pause, track change, auth change, or system memory trim (`isPreview: true` streams skip pre-warming).
- **Single-Shot HTTP `403` / `410` Refresh**: HTTP `403` / `410` on progressive or HLS/DASH CDN manifests/segments triggers a single automatic URL cache invalidation and retry of `getMediaSource` with `options.forceRefresh = true`.

### 4.3 Core Hook Groups (42 Total)

- **Catalog & Search**: `search`, `getSearchSuggestions`, `getAlbumInfo`, `getMusicSheetInfo`, `getTopLists`, `getTopListDetail`, `getArtistWorks`, `getRecommendSheetTags`, `getRecommendSheetsByTag`, `importMusicSheet`, `importMusicItem`.
- **Playback, DRM & Lyrics**: `getMediaSource`, `acquireDrmLicense`, `getLyric` (supports structured word-timed `lines`, YRC, LRC, TTML, translation), `getAvailableQualities`.
- **Account Library & Mutations**: `getUserPlaylists`, `getUserLikedSongs`, `getUserLikedSongIds`, `getUserSavedAlbums`, `getUserFollowedArtists`, `getUserRecentSongs`, `getDailyRecommendSongs`, `getDailyRecommendPlaylists`, `getPersonalFm`, `setSongLiked`, `checkCollectionSaved`, `setCollectionSaved`, `createPlaylist`, `deletePlaylist`, `addSongsToPlaylist`, `removeSongsFromPlaylist`, `renamePlaylist`, `reorderPlaylistTracks`.
- **Auth**: `qrAuth.createQr`, `qrAuth.pollQr`, `getAuthStatus`, `logout`.
- **First-Class Podcasts**: `getPodcastInfo`, `getPodcastEpisodes`, `getUserSubscribedPodcasts`, `getRecommendPodcasts` (episodes auto-namespace `ep_`, bypass LX enhancers, unlock up to `3.0x` speed & `-15s/+30s` skip, persist resume progress, and fall back to Show Notes when `getLyric` returns `null`).
- **Flexible Declarative Extensions**: `librarySections` / `getLibrarySections`, `getLibrarySectionItems`, `hiddenLibraryCategories`, `customSearchTabs` (alias `customSearchTypes`), `getHomeSections`.

### 4.4 Standard Error Codes (`PluginErrorCode`)

Throw an `Error` with `err.code` set to one of: `AUTH_REQUIRED`, `SETUP_REQUIRED`, `VIP_REQUIRED`, `GEO_BLOCKED`, `RATE_LIMITED`, `NOT_FOUND`, `NETWORK_ERROR`, `UNSUPPORTED`, `INVALID_RESPONSE` — always with a localized `env.t(...)` message.

---

## 5. Three-Mode Native Authentication (`userVariables`, `webAuth`, `qrAuth`)

1. **`userVariables`**: Native form rendered in Plugin Settings supporting `type: "text" | "password" | "select" | "boolean"`, optional `options` (`[{ value, label }]`), and HTTPS `helpUrl`. All labels, hints, and option labels translate live via `locales/*.json` or `i18n`.
2. **`webAuth`**: Isolated Android WebView sign-in (`loginUrl`, `cookieDomains`, `requiredCookies`, `captureCookies`, `targetCookieVariable`, `hint`). Captured cookies are persisted in the plugin's encrypted `CookieJar`.
3. **`qrAuth`**: Native local QR code rendering + polling (`createQr()` → `pollQr(key)` returning `WAITING | SCANNED | EXPIRED | AUTHORIZED | ERROR` with localized `message`).

---

## 6. LX Music v2.0+ High-Resolution Stream Enhancer (`globalThis.lx`)

- Identified automatically by `kind: "lx_enhancer"` in `plugin.json` or `lx.send(lx.EVENT_NAMES.inited, { sources })` in a single-file `.js` script.
- Handles `lx.on(lx.EVENT_NAMES.request, ({ source, action, info }) => ...)` for `musicUrl` / `lyric` / `pic`.
- Attachable to any primary source; falls back seamlessly to the primary source on failure, and is automatically skipped for podcast episodes.

---

## 7. Built-In Sandbox Shims, Globals & Local Verification CLI

- **Built-in `require(...)` modules**: `axios`, `crypto-js` (plus 19 subpaths), `cheerio`, `qs`, `querystring`, `he`, `dayjs`, `big-integer`, `buffer`, `url`.
- **Globals**: `env` (`os`, `language`, `getUserVariables`, `storage`, `t`), `fetch`, `Headers`, `Response`, `AbortController`, `AbortSignal`, `URL`, `URLSearchParams`, `TextEncoder`, `TextDecoder`, `atob`, `btoa`, `Buffer`, `setTimeout`, `clearTimeout`, `console`, `__filename`, `__dirname`.
  - `fetch()` treats HLS/DASH playlist MIME types (`application/vnd.apple.mpegurl`, `application/x-mpegurl`, `audio/mpegurl`, `audio/x-mpegurl`, `application/dash+xml`) as UTF-8 text responses, and isolates HTTP cancellation per sandbox invocation.
  - `URL.hostname` is normalized to lowercase in accordance with the WHATWG URL standard.
- **Local Verification & Packing CLI**:
  ```bash
  # Verify a modular plugin directory, .zip/.wlxplugin archive, or single .js file offline in QuickJS
  ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=/path/to/my-plugin-dir

  # Deterministically pack a validated directory into a clean .zip archive
  ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=/path/to/my-plugin-dir -PoutputZip=/path/to/my-plugin.zip
  ```

---

## 8. Pre-Flight Checklist

- [ ] `plugin.json` validates against `docs/plugin-sdk/plugin.manifest.schema.json` with an explicit stable `id` if `name` is localized.
- [ ] Both `locales/en.json` and `locales/zh-CN.json` (or inline `i18n.en` + `i18n["zh-CN"]`) cover every manifest string, section title, auth hint, and runtime error message via `env.t(...)`.
- [ ] `networkPolicy.allowedHosts` lists every API, CDN, artwork, and DRM license domain (no wildcard `"*"`, `allowPrivateNetwork: false` unless required).
- [ ] `getMediaSource` honors `options.qualityTier` ceiling fallback, marks trial clips with `isPreview: true`, and sets `streamFormat` / `drm` cleanly when using HLS, DASH, or MediaDrm.
- [ ] Offline CLI verification (`verifyPluginScript`) passes with zero errors and zero outbound network attempts during inspection.
