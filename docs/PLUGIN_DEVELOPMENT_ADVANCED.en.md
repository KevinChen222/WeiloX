# WeiloX Plugin Development Advanced Guide (Streaming/DRM/SABR, Auth, Extensions & Shims)

> **Language / 语言**: English (Current) · [简体中文进阶指南 (`PLUGIN_DEVELOPMENT_ADVANCED.md`)](./PLUGIN_DEVELOPMENT_ADVANCED.md)
>
> **Plugin Development Doc Suite (Read by Purpose)**:
> - **Advanced contracts & troubleshooting (this file)**: `getMediaSource` (HLS/DASH/SABR v1/MediaDrm/chunked Range/pre-warming), `getLyric`, podcast guardrails & declarative UI extensions, 3-mode auth, LX enhancers, `requestPolicy`, built-in shims, redacted diagnostic log export, and pre-flight checklist.
> - **Quickstart, manifest, core 49 hooks & ADB hot-reload**: [PLUGIN_DEVELOPMENT_GUIDE.en.md](./PLUGIN_DEVELOPMENT_GUIDE.en.md)
> - **Automated plugin testing**: [PLUGIN_TESTING_GUIDE.md](./PLUGIN_TESTING_GUIDE.md) · [PLUGIN_TESTING_REFERENCE.md](./PLUGIN_TESTING_REFERENCE.md)

---

## 1. `getMediaSource(musicItem, quality, options)`, Adaptive/SABR v1 Streams & MediaDrm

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

---

## 2. `getLyric(musicItem)`

Return `LyricResult | null` (**return `null` for podcast episodes without transcripts** to display Show Notes `episodeDescription`):
1. **`lines`** (priority 1, **ms**): `[{ startMs(start|time), endMs(end|dur), text?, translation?(tlyric), words?: [{ startMs(start), endMs(end|dur), text(word) }] }]` (keep trailing space on English words, e.g. `"Glass "`).
2. **`rawYrc`** (`yrc`, priority 2): `[lineStartMs,dur](wordStartMs,dur,0)word`.
3. **`rawLrc`** (`lrc`, priority 3): LRC / Enhanced LRC (`v1:`/`v2:`/`bg:`) / TTML / SRT / plain text.
4. **`translation`** (`tlyric`): Standard LRC merged within **`±600 ms`** tolerance.

---

## 3. Podcast Guardrails & Flexible Extensions (v2.0.36+)

- **Podcasts**: Auto-enabled when `supportedSearchType` includes `"podcast"`/`"podcast_episode"` or any podcast hook is exported. Episodes bypass LX enhancers, disable crossfade/scrobble, unlock `3.0x` speed & `-15s/+30s` skip, persist resume progress, and fall back to Show Notes. **Paid/locked stub guard**: never return HTTP 200 locked-notice voice clips as full episodes — throw `UNAVAILABLE` (or mark genuine trials `isPreview: true, audioByteCachePolicy: "no-store"`).
- **Extensions**:
  - **6 `PluginItemType`s**: `"song"` (default), `"album"`, `"artist"`, `"playlist"`, `"podcast"`, `"podcast_episode"`.
  - **`librarySections` (max 12)** + `getLibrarySectionItems`: **17 `PluginIconToken`s**: `cloud`, `radio`, `mic`, `headset`, `disc`, `music`, `folder` (default), `sparkles`, `clock`, `heart`, `list`, `star`, `bookmark`, `flame`, `globe`, `layers`, `download`.
  - **`hiddenLibraryCategories`**: `"playlists"`, `"favorites"`, `"songs"`, `"albums"`, `"artists"`, `"podcasts"`.
  - **`customSearchTypes` (max 6, alias `customSearchTabs`)**: `id` MUST NOT collide (case-insensitive) with 17 built-ins: `music`, `song`, `track`, `album`, `artist`, `singer`, `sheet`, `playlist`, `podcast`, `radio`, `djradio`, `show`, `voicelist`, `podcast_episode`, `episode`, `voice`, `program`.
  - **Declarative Home (`getHomeSections`)**: Each section `{ id?, title, subtitle?, itemType? (def "playlist"), items|data (<= 20) }`. Prefer stable section `id`s so per-plugin custom Home ordering persists across updates.

---

## 4. Three-Mode Native Authentication (`userVariables`, `webAuth`, `qrAuth`)

1. **`userVariables`**: Native form (`text`, `password`/`secret: true`, `boolean` stored as `"true"`/`"false"`, `select` with `options`, HTTPS-only `helpUrl`). Read via `env.getUserVariables()`.
2. **`webAuth`**: Isolated WebView (`loginUrl`, optional `userAgent` — default strips `; wv` & `Version/4.0` to avoid OAuth blocks and propagates captured `User-Agent`/`Accept-Language` to subsequent plugin HTTP requests, `cookieDomains` — **prefer a single root parent domain**, `requiredCookies`, `captureCookies`, `targetCookieVariable`, optional `successUrlPatterns` & `autoCapture` for multi-step SSO/2FA/account-picker flows, `hint`). Popups (`window.open`) route into the same isolated HTTP(S) WebView; cookies/storage clear on open/close, and re-login cleanly replaces old cookies (`clearBeforeImport = true`).
3. **`qrAuth`**: Static `{ pollIntervalMs? (>= 500, UI floor 1000, def 2000), hint? }` in `plugin.json`; runtime `createQr()` → `{ key, qrUrl (<= 520 UTF-8 bytes, drawn locally), expiresInSec? }` and `pollQr(key)` → `{ status: "WAITING"|"SCANNED"|"EXPIRED"|"AUTHORIZED"|"ERROR", message?, account?, cookies?, cookieHeader?, cookieDomains?, userVariables? }`.
   - **Mandatory Anonymous QR Rule**: Every request in `createQr`/`pollQr` MUST pass `withCredentials: false, saveResponseCookies: false, headers: { Cookie: "" }`; skip empty/`Max-Age=0` `Set-Cookie` entries; declare a single root domain in `cookieDomains`.
   - **False-Positive Guard**: `AUTHORIZED` succeeds only if `account` is present, `getAuthStatus().loggedIn === true`, or cookies satisfy `webAuth.requiredCookies`.
4. **`getAuthStatus()` & `logout()`**: Profile info (`id`, `nickname`, `avatarUrl`, `vipLabel`) is returned from `getAuthStatus()` / `pollQr()` (no separate `getUserInfo` hook). `logout()` always wipes CookieJar, `userVariables`, snapshots, and stream caches.

---

## 5. LX Music v2.0+ Stream Enhancer (`globalThis.lx`) & `requestPolicy`

- **LX Enhancer**: Identified by `kind: "lx_enhancer"` or `lx.send(lx.EVENT_NAMES.inited, { sources, ... })` + `lx.on(lx.EVENT_NAMES.request, async ({ source, action, info }) => ...)`. Provides `lx.request`, `lx.utils.buffer`, `lx.utils.crypto` (`aesEncrypt`, `rsaEncrypt`, `randomBytes`, `md5`), and `lx.utils.zlib` (`inflate`/`deflate`, `Promise<Buffer>`, `<= 8 MiB`). Auto-falls back to primary source on error; skipped for podcasts.
- **`requestPolicy` & Three-Tier Priority Lanes**: Host enforces per-plugin concurrency semaphore (`maxConcurrentRequests`: `1..8`, def `3`) with **three priority lanes** (`HIGH` playback/auth > `NORMAL` interactive browse/lyrics > `LOW` background automation), pacing (`minRequestIntervalMs`: `0..5000` interactive clamp while stricter plugin-declared intervals are honored intact and automation enforces a conservative floor), **ref-counted cancellable single-flight** stream/lyric deduplication, **full `Retry-After` cooldown enforcement** (`respectRetryAfter`: def `true` — host never truncates server-provided cooldown windows; requests whose wait budget is smaller than the remaining cooldown fail fast with `retryAfterMs`, unknown recovery windows halt automatic retries, and cooldown-aware guards suppress stealth auto-refreshes), `maxPlaylistBatchSize` (`1..100`, def `25` tracks per sequential playlist write batch), and `allowPreload`/`allowDownload` overrides. Never batch-call `getMediaSource` during list/search rendering.

---

## 6. Built-In Sandbox Shims, Globals & Diagnostic Log Export

- **Built-in `require(...)`** (strips `node:`): `axios` (supports binary `data` and `responseType: "json"|"text"|"arraybuffer"|"bytes"|"uint8array"`), `crypto-js` (Java JCA: hashes, HMAC, PBKDF2, AES CBC/ECB/CTR/CFB/OFB/GCM + **19 exact subpaths**: `md5`, `sha1`, `sha256`, `sha512`, `hmac-{md5,sha1,sha256,sha512}`, `aes`, `enc-{utf8,hex,base64,latin1}`, `mode-{cbc,ecb,ctr}`, `pad-{pkcs7,nopadding,zeropadding}`), `cheerio` (Jsoup, max 32 docs/call), `qs`/`querystring`, `he`, `dayjs`, `big-integer`, `buffer`, `url`.
- **Globals**: `env` (`os`, `language`, `userAgent`, `acceptLanguage`, `getUserVariables`, `storage`, `cookies.{get,getHeader}`, `t`), `fetch` (HLS/DASH MIME decoded as UTF-8 text; binary `body` & `bytes()`/`arrayBuffer()`), `Headers` (`getSetCookie()`), `Response`, `AbortController`/`AbortSignal`, `URL` (lowercase `hostname`)/`URLSearchParams`, `TextEncoder`/`TextDecoder`, `atob`/`btoa`, `Buffer`, `setTimeout`/`clearTimeout` (`0..5000 ms`, max 64), `process`, `console` (`log`/`info`/`warn`/`error`/`debug`, last 64 entries/eval, **1024 chars**/line, auto-captured into the host diagnostic log), `__filename`, `__dirname`, `lx` (incl. `lx.utils.zlib.{inflate,deflate}`).
- **Forbidden / Absent**: `fs`, `path`, `os`, `child_process`, `cluster`, `vm`, `worker_threads`, `stream`, `events`, `zlib` (`require('zlib')` unavailable; use `lx.utils.zlib` or pure JS), `net`, `tls`, `http`, `https`, `dns`, `dgram`, Node `crypto`, `XMLHttpRequest`, `WebSocket`, `ReadableStream`, `window`, `document`, `localStorage`, `sessionStorage`, `navigator`, `crypto.subtle`, `setInterval`.
- **Runtime Diagnostic Log Export & Automatic Redaction**: WeiloX records a bounded rolling log (`1,500` entries, ~`1 MiB` persisted in app cache across restarts/sandbox resets, with an aligned `768 KiB` `.log` export timeline budget and all-category error-anchored windowing) covering JS `console.*`, sandbox lifecycle/timeouts, HTTP status/latency/SSRF & allowlist blocks/429 backoff, auth events, resolved stream & correlation-ID SABR session summaries, DRM stages, and ExoPlayer/codec-fallback errors, along with device/ABI/`DeviceAudioCapabilities` and installed plugin metadata. Sensitive headers (`Authorization`, `Cookie`, `Set-Cookie`, `Media-User-Token`, `Music-User-Token`, `X-API-Key`, auth/token/session/visitor headers), secret query parameters, `Bearer`/`Basic` tokens, JWTs, cookie pairs, and SABR opaque fields are automatically redacted to `[REDACTED len=N]`, and `userVariables` report key names & `SET`/`EMPTY` presence only. Export or share `.log` reports from **Plugin Detail → Diagnostic Logs** (single plugin) or **Settings → System → Export All Plugin Runtime Logs** (all plugins).

---

## 7. Pre-Flight Checklist

- [ ] `plugin.json` validates against `plugin.manifest.schema.json` (`schemaVersion: 1`, explicit `id` if `name` is localized, PNG/WebP/JPEG icon `<= 128 KiB`, `<= 64` files, `<= 4 MiB` unpacked).
- [ ] Both `locales/en.json` and `locales/zh-CN.json` cover every manifest and runtime `env.t(...)` string.
- [ ] `networkPolicy.allowedHosts` covers every API, CDN, artwork, redirect, and DRM license domain (no bare `"*"`, `allowPrivateNetwork: false` for public services).
- [ ] Pagination is 1-based with accurate `isEnd: true`; `duration` is in seconds; `getMediaSource` honors `options.qualityTier` ceiling & marks trials `isPreview: true`; SABR v1 returns HTTPS URL + explicit `expiresInSec >= 10` + valid `sabr` launch config (no cookies/tokens/scripts); errors use the 14 standard `PluginErrorCode`s.
- [ ] Both `verifyPluginScript` and `testPluginContract` pass for `en` and `zh-CN` with zero errors, zero warnings, and zero top-level network calls.
