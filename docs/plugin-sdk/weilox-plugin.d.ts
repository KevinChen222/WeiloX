/**
 * WeiloX Community Plugin SDK — TypeScript / JSDoc Type Declarations (v2.0.74)
 *
 * Clean-room type definitions matching WeiloX `:core:model`, `:core:source`, and `:core:plugin-runtime` v2.0.74
 * (`isolatedProcess` QuickJS ES2020+ sandbox, supporting both multi-file `.zip`/`.wlxplugin`
 * modular plugin packages with `plugin.json` + relative `require('./...')` and classic single-file `.js` scripts,
 * including First-Class Podcasts, Declarative Library/Search/Home Extensions, HLS/DASH/SABR v1 VoD audio streams,
 * MediaDrm, and native-grade authenticated HTTP/WebView/CookieJar parity).
 *
 * Zero-build IDE autocomplete in plain JavaScript plugins:
 * ```js
 * /** @type {import('../weilox-plugin').WeiloXPlugin} *\/
 * module.exports = {
 *   // In a `.zip` package, static metadata (`name`, `minHostVersion`, `networkPolicy`, ...) lives in `plugin.json`.
 *   // In a single-file `.js` plugin, declare `platform`, `minHostVersion`, etc. directly on `module.exports`.
 *   ...require("./catalog"),
 *   ...require("./playback"),
 * };
 * ```
 *
 * Verify any plugin script, `.zip`/`.wlxplugin` archive, or unpacked package folder locally:
 *   ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg
 *
 * Run offline JVM contract tests (emitting the shared `PluginTestRunReport` JSON schema):
 *   ./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg
 *
 * Pack a modular plugin folder into a distributable `.zip`:
 *   ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip
 */

// ============================================================================
// 1. Common Types, Policies, Security & Error Codes
// ============================================================================

export type PluginSearchType = "music" | "album" | "artist" | "sheet" | "podcast" | "podcast_episode";

export type PluginItemType = "song" | "album" | "artist" | "playlist" | "podcast" | "podcast_episode";

export type PluginIconToken =
  | "cloud"
  | "radio"
  | "mic"
  | "headset"
  | "disc"
  | "music"
  | "folder"
  | "sparkles"
  | "clock"
  | "heart"
  | "list"
  | "star"
  | "bookmark"
  | "flame"
  | "globe"
  | "layers"
  | "download";

export type PluginHiddenLibraryCategory =
  | "playlists"
  | "favorites"
  | "songs"
  | "albums"
  | "artists"
  | "podcasts";

export type PodcastEpisodeSortOrder = "newest" | "oldest";

export type MusicFreeQuality = "low" | "standard" | "high" | "super";

export type AudioQualityTier = "low" | "standard" | "high" | "lossless" | "hires";

export type LxAudioQuality = "128k" | "320k" | "flac" | "flac24bit";

export type UrlCachePolicy = "allow" | "no-store" | "no_store";

export type AudioByteCachePolicy = "allow" | "no-store" | "no_store";

export type PluginRequestHeaderKind = "image" | "audio";

export type PluginVariableType = "text" | "password" | "boolean" | "select" | "endpoint_list";

export interface PluginEndpointListSpec {
  maxEndpoints?: number;
  allowInsecureHttp?: boolean;
  supportsTofuPinning?: boolean;
  defaultRouteMode?: "AUTO" | "PREFER_PINNED" | "LOCK_PINNED";
  defaultUrlPlaceholder?: string;
}

export type StreamPurpose = "play" | "download";

export type StreamNetworkType = "wifi" | "cellular" | "vpn" | "ethernet" | "unknown";

export interface StreamTranscodeHint {
  format: string;
  maxBitRateKbps: number;
  isOriginalStream: boolean;
}

export interface CoverArtResultObject {
  url: string;
  headers?: Record<string, string>;
  endpointId?: string;
  expiresInSec?: number;
  cacheControl?: UrlCachePolicy;
  candidates?: Array<{ url: string; endpointId?: string; headers?: Record<string, string> }>;
}

export type CoverArtResult = string | CoverArtResultObject | null | undefined;

export type ScrobbleSourceType =
  | "album"
  | "playlist"
  | "artist"
  | "genre"
  | "liked_songs"
  | "library_songs"
  | "search"
  | "radio"
  | "offline_downloads"
  | "daily_recommendations"
  | "podcast";

export interface ScrobbleSourceContext {
  type: ScrobbleSourceType;
  sourceId?: string;
  title?: string;
}

export type ScrobbleEndReason = "completed" | "skipped" | "stopped" | "replaced" | "error";

export type ScrobbleEventType = "now_playing" | "threshold" | "ended" | "progress";

export type ScrobbleMediaType = "song" | "podcast_episode";

export type ScrobbleSubmissionTiming = "threshold" | "track_end";

export interface PluginScrobblePolicy {
  /** Whether to send real-time `submission: false` (`now_playing`) notifications (default `true`). */
  supportsNowPlaying?: boolean;
  /** When to emit final playback submissions: `"threshold"` (default, Subsonic/Navidrome legacy) or `"track_end"`. */
  submissionTiming?: ScrobbleSubmissionTiming;
  /** Maximum number of items sent per offline replay batch (host-clamped to `1..50`, default `50`). */
  maxBatchSize?: number;
  /** Minimum effective listen seconds before a track qualifies (host-clamped to `5..240`, default `30`). */
  minListenSeconds?: number;
  /** Minimum effective listen ratio (`0.0..1.0`, default `0.5`). */
  minListenRatio?: number;
  /** When `true`, lifts the default podcast scrobble filter and emits `"progress"` / `"ended"` events for episodes. */
  supportsPodcastProgress?: boolean;
  /** Periodic interval in seconds for podcast `"progress"` syncs (host-clamped to `15..600`, default `60`). */
  podcastProgressIntervalSec?: number;
  /** When `true` (default), skips scrobble calls & outbox queueing while the plugin is unauthenticated. */
  requiresAuth?: boolean;
}

export interface ScrobbleItem {
  /** Full track or episode metadata including preserved `sourcePayloadJson` (both online and offline replay). */
  song: MusicItem;
  /** Backward-compatible playback start timestamp in epoch milliseconds. */
  playedAtEpochMs?: number;
  /** Explicit playback round start timestamp in epoch milliseconds. */
  startedAtEpochMs?: number;
  /** Explicit playback round end timestamp in epoch milliseconds. */
  endedAtEpochMs?: number;
  /** Effective listened duration in milliseconds (excludes pauses, buffering, and seek jumps). */
  playedDurationMs?: number;
  /** Total track or episode duration in milliseconds. */
  durationMs?: number;
  /** Playback start position in milliseconds. */
  startPositionMs?: number;
  /** Playback end or checkpoint position in milliseconds. */
  endPositionMs?: number;
  /** Effective playback speed multiplier (e.g. `1.0`, `1.5`). */
  playbackSpeed?: number;
  /** Why this playback round ended (populated for `"ended"` / `"track_end"` submissions). */
  endReason?: ScrobbleEndReason;
  /** Lifecycle event kind (`"now_playing"`, `"threshold"`, `"ended"`, or `"progress"`). */
  eventType?: ScrobbleEventType;
  /** Media classification (`"song"` or `"podcast_episode"`). */
  mediaType?: ScrobbleMediaType;
  /** Originating playback container context (omitted for priority queue inserts; `"radio"` without `sourceId` for autoplay). */
  sourceContext?: ScrobbleSourceContext;
  /** Whether the track was played from offline storage / offline mode. */
  isOfflinePlayback?: boolean;
}

export interface ScrobbleRequest {
  items: ScrobbleItem[];
  submission: boolean;
}

export interface RandomSongsOptions {
  size?: number;
  genre?: string;
  musicFolderId?: string;
}

export interface PlaylistMetadataPatch {
  title?: string;
  name?: string;
  description?: string;
  comment?: string;
  isPrivate?: boolean;
}

export interface PlaylistReplaceOptions {
  name?: string;
  isPrivate?: boolean;
  enforcePrivateLock?: boolean;
}

export interface ShareCreateOptions {
  ids?: string[];
  description?: string;
  expiresEpochMs?: number;
}

export interface PluginShareItem {
  id: string;
  url: string;
  description?: string;
  username?: string;
  createdAtEpochMs?: number;
  expiresAtEpochMs?: number;
  lastVisitedAtEpochMs?: number;
  visitCount?: number;
  entries?: MusicItem[];
}

export interface PluginMusicFolder {
  id: string;
  name: string;
}

export interface PluginGenre {
  name: string;
  songCount?: number;
  albumCount?: number;
}

export type CatalogSyncScope = "artists" | "albums" | "songs" | "playlists" | "starred" | "albumList";

export interface CatalogSyncPageRequest {
  scope: CatalogSyncScope;
  cursor?: string | null;
  limit?: number;
  musicFolderId?: string | null;
  albumListType?: string | null;
  genre?: string | null;
  fromYear?: number | null;
  toYear?: number | null;
  background?: boolean;
}

export interface CatalogSyncPageResult {
  scope?: CatalogSyncScope;
  songs?: MusicItem[];
  albums?: AlbumItem[];
  artists?: ArtistItem[];
  playlists?: SheetItem[];
  starred?: { songs?: MusicItem[]; albums?: AlbumItem[]; artists?: ArtistItem[] };
  data?: Array<MusicItem | AlbumItem | ArtistItem | SheetItem>;
  nextCursor?: string | null;
  isEnd?: boolean;
  totalCount?: number;
  serverModifiedEpochMs?: number;
}

export type PluginCollectionType = "sheet" | "album" | "artist" | "podcast";

export type PluginShareTargetType = "song" | "album" | "playlist" | "artist" | "podcast" | "podcast_episode";

export interface PluginShareLinkObject {
  /** Strictly validated `http://` or `https://` URL. */
  url: string;
  title?: string;
  text?: string;
}

export type PluginShareLinkResult = string | PluginShareLinkObject | null | undefined;

/**
 * Context passed to `getPlaybackContinuation(musicItem, context?)`.
 */
export interface PluginPlaybackContinuationContext {
  /** Entry surface initiating single-song playback (e.g. `"search"` or `"home"`). */
  entryPoint?: string;
  /** Host-bounded maximum number of continuation tracks to append. */
  maxItems?: number;
}

/**
 * Optional queue source attribution returned alongside `getPlaybackContinuation` tracks.
 */
export interface PluginPlaybackContinuationSourceContext {
  title: string;
  type?: ScrobbleSourceType | "sheet";
  sourceId?: string;
}

export interface PluginPlaybackContinuationResultObject {
  songs?: MusicItem[];
  data?: MusicItem[];
  items?: MusicItem[];
  sourceContext?: PluginPlaybackContinuationSourceContext | null;
}

export type PluginPlaybackContinuationResult =
  | MusicItem[]
  | PluginPlaybackContinuationResultObject
  | null
  | undefined;

export interface RemotePlayQueueResult {
  entries?: MusicItem[];
  entry?: MusicItem[];
  songs?: MusicItem[];
  items?: MusicItem[];
  data?: MusicItem[];
  currentIndex?: number | null;
  currentSongId?: string | null;
  current?: string | null;
  positionMs?: number;
  position?: number;
  changedEpochMs?: number;
  changed?: string;
  changedIso?: string;
  changedBy?: string;
  client?: string;
  device?: string;
}

export interface SavePlayQueuePayload {
  songs: MusicItem[];
  songIds: string[];
  currentIndex?: number | null;
  currentSongId?: string | null;
  positionMs: number;
}

export type PluginQrStatus = "WAITING" | "SCANNED" | "EXPIRED" | "AUTHORIZED" | "ERROR";

export type PluginErrorCode =
  | "AUTH_REQUIRED"
  | "AUTH_EXPIRED"
  | "VERIFICATION_REQUIRED"
  | "SUBSCRIPTION_REQUIRED"
  | "GEO_RESTRICTED"
  | "STREAM_PROTECTION_REQUIRED"
  | "SETUP_REQUIRED"
  | "RATE_LIMITED"
  | "UNAVAILABLE"
  | "UNSUPPORTED"
  | "NETWORK"
  | "TIMEOUT"
  | "INVALID_RESPONSE"
  | "SCRIPT_ERROR";

/**
 * Structured error recognized by WeiloX's sandbox bridge (`__hostRejectResult`).
 * Throw an `Error` with `err.code = "AUTH_EXPIRED"`, `"VERIFICATION_REQUIRED"`, `"RATE_LIMITED"`,
 * or `"SETUP_REQUIRED"` so host UI and automation preserve the exact failure classification.
 */
export interface PluginError extends Error {
  code: PluginErrorCode;
  /** Optional upstream HTTP status code (e.g. `429`, `401`, `403`). */
  httpStatus?: number;
  /** Optional server-provided cooldown duration in milliseconds (`>= 0`); enforced in full by the host without truncation. */
  retryAfterMs?: number;
  /** Set `true` when rate-limited without a known recovery window so host automatic retries halt immediately. */
  unknownRecovery?: boolean;
}

/**
 * Host-enforced outbound network access policy (`P0-1`).
 *
 * - Every initial HTTP request AND every `301/302/303/307/308` redirect hop is validated against
 *   `allowedHosts` (exact host such as `"api.example.com"` or subdomain wildcard `"*.cdn.example.com"`).
 * - Private/loopback/link-local/CGNAT/reserved IP ranges (and DNS-rebinding results) are blocked by
 *   SSRF protection unless `allowPrivateNetwork: true` is explicitly declared and confirmed by the user.
 * - Remote updates that add new domains or relax `allowPrivateNetwork` trigger a confirmation dialog.
 */
export interface PluginNetworkPolicy {
  allowedHosts?: string[];
  allowPrivateNetwork?: boolean;
  /** When `true`, host derives exact allowed hosts from user-configured `endpoint_list` variables (fail-closed when empty). */
  deriveHostsFromEndpointVariables?: boolean;
}

/**
 * Declarative media request header rule (`P0-2`) applied by the host when fetching artwork (`"image"`)
 * or audio streams (`"audio"`).
 *
 * - Bare `"*"` wildcard hosts, framing/hop-by-hop headers (`Host`, `Content-Length`, etc.), and CR/LF
 *   characters are rejected during inspection.
 * - Every host pattern must remain within the plugin's declared/allowed network scope.
 * - Header values support lazy placeholders `{var:<key>}` (from encrypted `userVariables`) and
 *   `{storage:<key>}` (from encrypted `env.storage`). Any header whose placeholder resolves empty is
 *   omitted automatically. Sensitive headers (`Cookie`, `Authorization`, `Proxy-Authorization`) are
 *   stripped on cross-host redirects.
 */
export interface PluginRequestHeaderRule {
  hosts: string[];
  kinds: PluginRequestHeaderKind[];
  headers: Record<string, string>;
}

/**
 * Optional per-plugin rate-limiting and capability policy enforced by `OkHttpPluginHttpProxy`.
 * Note: Read-only `GET`/`HEAD` HTTP calls made via `axios`/`fetch` may also be served from a
 * host-managed per-(plugin, account) disk HTTP cache that respects `Cache-Control`, `ETag`, and
 * `no-store`, bypasses write/auth/license/scrobble/media responses, and clears on logout/account switch.
 */
export interface PluginRequestPolicy {
  /** Clamped by host to `1..8` (default `3`). */
  maxConcurrentRequests?: number;
  /** Minimum pacing interval in ms (`0..5000` default interactive range; stricter values are honored without downward truncation). */
  minRequestIntervalMs?: number;
  /** Enforces full HTTP 429 `Retry-After` cooldowns without truncation; fails fast when remaining cooldown exceeds the caller's wait budget (default `true`). */
  respectRetryAfter?: boolean;
  /** Explicitly overrides `SourceCapabilities.supportsPreload` (next-track progressive preload and adaptive/DRM RAM-only pre-warming). */
  allowPreload?: boolean | null;
  /** Explicitly overrides `SourceCapabilities.supportsDownload` (offline downloads). */
  allowDownload?: boolean | null;
  /** Maximum tracks per sequential playlist write batch, clamped by host to `1..100` (default `25`). */
  maxPlaylistBatchSize?: number | null;
}

/**
 * Inline translation table (`P2-2`), keyed by BCP-47 locale tag (e.g. `"zh-CN"`, `"zh-TW"`, `"en"`).
 * Used automatically by `env.t(text, params?)` and during `INSPECT_PLUGIN` to localize
 * `description`/`hint`, `webAuth.hint`, `qrAuth.hint`, and `userVariables` labels/hints/options.
 */
export type PluginI18nDictionary = Record<string, string>;
export type PluginI18nCatalog = Record<string, PluginI18nDictionary>;

// ============================================================================
// 2. Three-State Authentication & Typed User Variables
// ============================================================================

export interface PluginVariableOption {
  value: string;
  label?: string;
}

/**
 * Configurable user parameter rendered in WeiloX's native Mochi `PluginAuthSheet` (`P0-3`).
 * All values are stored encrypted as strings (`"true"` / `"false"` for `"boolean"`).
 */
export interface PluginUserVariableSpec {
  key: string;
  name?: string;
  hint?: string;
  /** Forces masked password input (`effectiveType = "password"`). */
  secret?: boolean;
  /** Control kind: `"text"` (default), `"password"`, `"boolean"`, `"select"`, or `"endpoint_list"`. */
  type?: PluginVariableType;
  /** Allowed choices when `type === "select"`. Strings are normalized to `{ value, label }`. */
  options?: Array<PluginVariableOption | string>;
  /** Configuration options when `type === "endpoint_list"`. */
  endpointListSpec?: PluginEndpointListSpec;
  /** Optional HTTPS-only helper link (`https://...`); non-HTTPS URLs are ignored. */
  helpUrl?: string;
  /** Alias for `helpUrl`. */
  link?: string;
}

export interface PluginWebAuthSpec {
  loginUrl: string;
  /** Optional custom User-Agent override. When omitted, WeiloX strips `; wv` / `Version/4.0` from the system WebView UA and shares the captured identity with subsequent plugin HTTP calls. */
  userAgent?: string;
  /** Prefer a single root parent domain (e.g. `["example.com"]`) to avoid duplicate cookies. */
  cookieDomains?: string[];
  requiredCookies?: string[];
  captureCookies?: string[];
  targetCookieVariable?: string;
  hint?: string;
  /** Optional URL prefix, substring, or `*` wildcard patterns that must match before automatic cookie capture triggers (manual Extract Session always remains available). */
  successUrlPatterns?: string[];
  /** Controls whether cookies are submitted automatically on page load/history updates (default `true`; set `false` for multi-step SSO/2FA/account-picker flows). */
  autoCapture?: boolean;
}

export interface PluginAccountInfo {
  id?: string;
  nickname?: string;
  name?: string;
  avatarUrl?: string;
  avatar?: string;
  vipLabel?: string;
}

export interface PluginQrSession {
  key: string;
  /** Encoded locally on device via ISO/IEC 18004 QR encoder (max 520 UTF-8 bytes). */
  qrUrl: string;
  expiresInSec?: number;
}

export interface PluginQrPollResult {
  status: PluginQrStatus;
  message?: string;
  account?: PluginAccountInfo;
  nickname?: string;
  avatarUrl?: string;
  cookies?: Record<string, string>;
  cookieHeader?: string;
  /** Prefer a single root parent domain (e.g. `["example.com"]`). */
  cookieDomains?: string[];
  userVariables?: Record<string, string>;
}

export interface PluginQrAuthSpec {
  /** Minimum `500 ms` (UI effective floor `1000 ms`, default `2000 ms`). */
  pollIntervalMs?: number;
  hint?: string;
  createQr(): Promise<PluginQrSession> | PluginQrSession;
  pollQr(key: string): Promise<PluginQrPollResult> | PluginQrPollResult;
}

export interface PluginAuthStatusResult {
  loggedIn: boolean;
  account?: PluginAccountInfo;
  message?: string;
}

// ============================================================================
// 3. Domain Entities (Lossless `sourcePayloadJson` Passthrough <= 64 KiB)
// ============================================================================

export interface ArtistRef {
  id: string;
  name: string;
}

/**
 * Standard track entity. Any extra plugin-private fields (e.g. `mediaKey`, `lxSource`, `songmid`,
 * `hash`) are preserved in `sourcePayloadJson` (up to 64 KiB) and passed back verbatim into
 * `getMediaSource`, `getLyric`, and playlist mutation hooks.
 *
 * Cover URLs (`artwork` / `coverImg` / `picUrl`) may include `{size}` or `%7Bsize%7D` placeholders
 * (e.g. `"https://img.example.com/cover.jpg?w={size}&h={size}"`), which the host substitutes with
 * the target rendering size (clamped `64..4096`, default `640`) and pairs with matched `requestHeaders`.
 */
export interface MusicItem {
  id: string;
  title: string;
  name?: string;
  artist?: string;
  singer?: string;
  artistId?: string;
  artists?: ArtistRef[];
  album?: string;
  albumId?: string;
  artwork?: string;
  coverImg?: string;
  picUrl?: string;
  /** Recommended in seconds (`<= 36000` treated as seconds; `> 36000` treated as milliseconds). */
  duration?: number;
  trackNumber?: number;
  discNumber?: number;
  disc?: number;
  year?: number;
  /** Precision-preserving ISO release date (`YYYY`, `YYYY-MM`, or `YYYY-MM-DD`). */
  date?: string;
  releaseDate?: string;
  originalReleaseDate?: string;
  genres?: string[];
  genre?: string;
  /** Explicit content indicator (boolean, `1`/`0`, or `"true"`/`"false"`/`"1"`/`"0"`). */
  isExplicit?: boolean | number | string;
  explicit?: boolean | number | string;
  /** Explicit content status (`"explicit"` -> `true`; `"clean"`/`"notExplicit"`/`"none"` -> `false`). */
  explicitStatus?: "explicit" | "clean" | "notExplicit" | "none" | string;
  /** Content rating alias (`"explicit"` -> `true`; `"clean"` -> `false`). */
  contentRating?: "explicit" | "clean" | string;
  recordLabel?: string;
  label?: string;
  recordLabels?: Array<string | { name?: string; title?: string; label?: string; value?: string }>;
  company?: string;
  publisher?: string;
  catalogNumber?: string;
  releaseVersion?: string;
  edition?: string;
  version?: string;
  musicBrainzId?: string;
  /** Optional 1..5 star rating (`0` or out-of-range values are treated as unrated). */
  userRating?: number;
  /** Optional external `http(s)://` share URL (aliases: `webUrl`, `externalUrl`, `shareLink`). */
  shareUrl?: string;
  webUrl?: string;
  externalUrl?: string;
  shareLink?: string;
  qualities?: Array<AudioQualityTier | MusicFreeQuality | LxAudioQuality | string> | Record<string, unknown>;
  qualitys?: Array<AudioQualityTier | MusicFreeQuality | LxAudioQuality | string> | Record<string, unknown>;
  recommendReason?: string;
  reason?: string;
  /**
   * Optional declarative hint: when `true` and `albumId` is non-blank (and the plugin does not
   * export `getPlaybackContinuation`), single-song playback from Search/Home fetches `getAlbumInfo`
   * and appends tracks strictly after this item into `QueueSection.CONTINUATION`.
   */
  expandAlbumOnSinglePlay?: boolean;
  lxSource?: string;
  [extra: string]: unknown;
}

export interface AlbumItem {
  id: string;
  title: string;
  name?: string;
  artist?: string;
  singer?: string;
  artistId?: string;
  artists?: ArtistRef[];
  albumArtists?: ArtistRef[];
  artwork?: string;
  coverImg?: string;
  picUrl?: string;
  /** Precision-preserving ISO release date (`YYYY`, `YYYY-MM`, or `YYYY-MM-DD`). */
  date?: string;
  releaseDate?: string;
  originalReleaseDate?: string;
  year?: number;
  worksNum?: number;
  songCount?: number;
  trackCount?: number;
  /** Total album duration in seconds (`durationSec`, or `duration` in seconds / ms when `> 86400`). */
  durationSec?: number;
  duration?: number;
  /** Album description preserving natural paragraphs. Aliases: `editorialNotes`, `notes`, `comment`, `summary`, `intro`, `desc`. */
  description?: string;
  /** Editorial notes as plain text or `{ standard?, short? }` (prefers non-blank `standard`, then `short`). */
  editorialNotes?: string | { standard?: string; short?: string };
  notes?: string;
  comment?: string;
  summary?: string;
  intro?: string;
  desc?: string;
  /**
   * Tri-state explicit content indicator (`true` / `false` / omitted `null` when unknown).
   * Accepts boolean, numeric `1`/`0`, or string `"true"`/`"false"`/`"1"`/`"0"`.
   */
  isExplicit?: boolean | number | string;
  explicit?: boolean | number | string;
  /** Tri-state explicit status (`"explicit"` -> `true`; `"clean"`/`"notExplicit"`/`"none"` -> `false`). */
  explicitStatus?: "explicit" | "clean" | "notExplicit" | "none" | string;
  /** Tri-state content rating alias (`"explicit"` -> `true`; `"clean"` -> `false`). */
  contentRating?: "explicit" | "clean" | string;
  /** Verbatim copyright text (multiline preserved). Aliases: `copyrightText`, or `pLine` + `cLine`. */
  copyright?: string;
  copyrightText?: string;
  pLine?: string;
  cLine?: string;
  /** Record label(s). Aliases: `label`, `recordLabels` (string/object array), `company`, `publisher`. */
  recordLabel?: string;
  label?: string;
  recordLabels?: Array<string | { name?: string; title?: string; label?: string; value?: string }>;
  company?: string;
  publisher?: string;
  catalogNumber?: string;
  /** Release edition / version label (aliases: `edition`, `version`). */
  releaseVersion?: string;
  edition?: string;
  version?: string;
  musicBrainzId?: string;
  genres?: string[];
  genre?: string;
  isCompilation?: boolean;
  /** Optional OpenSubsonic / MusicBrainz release type tags (e.g. `["album", "live"]`, `["ep"]`, `["single"]`). */
  releaseTypes?: string[];
  /** Optional per-disc subtitles keyed by 1-based disc number or `{ disc|discNumber, title|name }[]`. */
  discTitles?: Record<string, string> | Array<{ disc?: number; discNumber?: number; title?: string; name?: string }>;
  shareUrl?: string;
  webUrl?: string;
  externalUrl?: string;
  shareLink?: string;
  [extra: string]: unknown;
}

export interface ArtistItem {
  id: string;
  name: string;
  title?: string;
  avatar?: string;
  artwork?: string;
  picUrl?: string;
  /** Preferred album count field (`albumNum` -> `albumCount` -> `worksNum`). */
  albumNum?: number;
  albumCount?: number;
  worksNum?: number;
  shareUrl?: string;
  webUrl?: string;
  externalUrl?: string;
  shareLink?: string;
  [extra: string]: unknown;
}

export interface SheetItem {
  id: string;
  title: string;
  name?: string;
  coverImg?: string;
  artwork?: string;
  picUrl?: string;
  description?: string;
  copywriter?: string;
  artist?: string;
  createUserName?: string;
  worksNum?: number;
  songCount?: number;
  isPrivate?: boolean;
  isLiked?: boolean;
  subscribed?: boolean;
  isSubscribed?: boolean;
  isCreated?: boolean;
  group?: "liked" | "liked_songs" | "created" | "subscribed";
  shareUrl?: string;
  webUrl?: string;
  externalUrl?: string;
  shareLink?: string;
  [extra: string]: unknown;
}

/**
 * First-class Podcast / Audio Show entity (v2.0.36+).
 * All plugin-private fields are preserved in `sourcePayloadJson` (<= 64 KiB) and restored verbatim
 * when WeiloX invokes `getPodcastInfo`, `getPodcastEpisodes`, `checkCollectionSaved("podcast", ...)`,
 * or `setCollectionSaved("podcast", ...)`.
 */
export interface PodcastItem {
  id: string;
  title: string;
  name?: string;
  /** Host / creator display name (aliases: `author`, `artist`, `dj`). */
  host?: string;
  author?: string;
  artist?: string;
  hostId?: string;
  dj?: string | { id?: string; userId?: string; name?: string; nickname?: string };
  description?: string;
  desc?: string;
  summary?: string;
  category?: string;
  /** Cover URL supporting `{size}` / `%7Bsize%7D` templates (aliases: `coverImg`, `picUrl`, `coverUrl`). */
  artwork?: string;
  coverImg?: string;
  picUrl?: string;
  coverUrl?: string;
  episodeCount?: number;
  programCount?: number;
  worksNum?: number;
  subscriberCount?: number;
  subCount?: number;
  playCount?: number;
  /** Latest episode publish timestamp in epoch milliseconds. */
  latestEpisodeTimeMs?: number;
  lastUpdateTime?: number;
  lastProgramCreateTime?: number;
  subscribed?: boolean;
  subed?: boolean;
  shareUrl?: string;
  webUrl?: string;
  externalUrl?: string;
  shareLink?: string;
  [extra: string]: unknown;
}

/**
 * First-class Podcast Episode entity (v2.0.36+).
 *
 * - Host automatically namespaces `id` with `"ep_"` when missing to prevent collisions with music track IDs,
 *   and stamps `mediaType: "podcast_episode"` + `__weiloxMediaType: "podcast_episode"` into `sourcePayloadJson`.
 * - Podcast episodes automatically bypass attached LX stream/lyrics enhancers, disable crossfade, skip scrobble
 *   by default (unless `scrobblePolicy.supportsPodcastProgress: true`), skip music recommendation signals, unlock playback speed up to 3.0x with -15s/+30s skip controls, persist
 *   per-episode resume progress, and fall back to Show Notes (`episodeDescription`) when no lyrics exist.
 */
export interface PodcastEpisodeItem extends MusicItem {
  /** Recommended prefixed with `"ep_"` (host auto-prefixes `"ep_"` if omitted). */
  id: string;
  title: string;
  /** Explicit media type marker (`"podcast_episode"`). */
  mediaType?: "podcast_episode";
  /** Canonical unprefixed episode ID (defaults to `id` with `"ep_"` stripped). */
  episodeId?: string;
  /** Parent podcast ID (aliases: `radioId`, `albumId`; inherited in `getPodcastInfo`/`getPodcastEpisodes`). */
  podcastId?: string;
  radioId?: string;
  /** Parent podcast title (aliases: `podcastName`, `album`; inherited in `getPodcastInfo`/`getPodcastEpisodes`). */
  podcastTitle?: string;
  podcastName?: string;
  /** Episode host display name (aliases: `artist`, `author`, `dj`; inherited from parent podcast). */
  host?: string;
  hostId?: string;
  coverUrl?: string;
  /**
   * Episode duration in **integer seconds** (recommended, e.g. `1845` for 30m 45s).
   * Values `<= 86400` are treated as seconds; values `> 86400` are treated as milliseconds.
   */
  duration?: number;
  /** Explicit duration in milliseconds (takes precedence over `duration`). */
  durationMs?: number;
  /** Full Show Notes / episode summary displayed when no lyrics are returned. */
  episodeDescription?: string;
  description?: string;
  desc?: string;
  /** Publish timestamp in epoch milliseconds (aliases: `publishedAt`, `scheduledPublishTime`, `createTime`). */
  publishedAtEpochMs?: number;
  publishedAt?: number;
  /** 1-based episode number (alias: `serialNum`, valid range `1..999_999_999`). */
  episodeNumber?: number;
  serialNum?: number;
  playCount?: number;
  listenerCount?: number;
}

export interface PodcastInfoOptions {
  sortOrder?: PodcastEpisodeSortOrder;
}

export interface PodcastInfoResult {
  isEnd?: boolean;
  podcastItem?: Partial<PodcastItem>;
  podcast?: Partial<PodcastItem>;
  data?: PodcastEpisodeItem[];
  episodes?: PodcastEpisodeItem[];
  musicList?: PodcastEpisodeItem[];
  totalCount?: number;
  totalEpisodeCount?: number;
  total?: number;
  episodeCount?: number;
  programCount?: number;
}

/**
 * Declarative custom Library section spec (v2.0.36+, max 12 per plugin).
 * Static declarations in `plugin.json` / `module.exports.librarySections` automatically translate
 * `title` and `subtitle` via `locales/*.json` / `i18n`.
 */
export interface PluginLibrarySectionSpec {
  /** Unique non-blank section ID passed to `getLibrarySectionItems(sectionId, page)`. */
  id: string;
  /** Display title or i18n key. */
  title: string;
  /** Optional subtitle or i18n key. */
  subtitle?: string;
  /** Curated Mochi icon token (defaults to `"folder"`). */
  icon?: PluginIconToken;
  /** Canonical schema of items returned by `getLibrarySectionItems` (defaults to `"song"`). */
  itemType?: PluginItemType;
  /** When true, prompts guest users to sign in before loading items. */
  requiresAuth?: boolean;
  /** When true, also appears as a tab inside Library → Favorites. */
  showInFavorites?: boolean;
  /** When true and `itemType` is `"song"` or `"podcast_episode"`, enables Play All / Shuffle header controls. */
  supportsPlayAll?: boolean;
}

/**
 * Declarative custom Search tab spec (v2.0.36+, max 6 per plugin).
 * `id` must not collide with built-in search types or their aliases, and is passed as `type` to `search(query, page, type)`.
 */
export interface PluginCustomSearchTab {
  id: string;
  /** Display tab label or i18n key. */
  title: string;
  /** Canonical schema used to parse and render results returned by `search(query, page, id)` (defaults to `"song"`). */
  itemType?: PluginItemType;
}

export interface PluginLibrarySectionItemsResult<
  T = MusicItem | AlbumItem | ArtistItem | SheetItem | PodcastItem | PodcastEpisodeItem
> {
  isEnd?: boolean;
  totalCount?: number;
  total?: number;
  data?: T[];
  items?: T[];
  musicList?: T[];
}

export type PluginHomeShelfItemInput = (
  | MusicItem
  | AlbumItem
  | ArtistItem
  | SheetItem
  | PodcastItem
  | PodcastEpisodeItem
) & {
  /** Optional per-item type override (defaults to section `itemType`, or `"playlist"` for `heroItems`). */
  itemType?: PluginItemType;
  type?: PluginItemType;
  eyebrow?: string;
  subtitleOverride?: string;
  /** Optional explicit-content marker rendered as an inline `E` badge on Home cards. */
  isExplicit?: boolean | number | string;
  explicit?: boolean | number | string;
  explicitStatus?: "explicit" | "clean" | "notExplicit" | "none" | string;
  contentRating?: "explicit" | "clean" | string;
};

/**
 * Advisory Home shelf presentation hint for `PluginHomeSectionSpec.displayStyle`.
 * Unknown values fall back to `"auto"`.
 */
export type PluginHomeSectionDisplayStyle = "auto" | "square_rail" | "portrait_editorial";

/**
 * Optional source-attribution header metadata rendered above a Home rail (e.g. "More Like / Album")
 * with a 40x40 rounded thumbnail and clickable destination when `targetType` + `targetId` are present.
 */
export interface PluginSectionAttribution {
  /** Grey eyebrow label above the title (e.g. "More Like"). */
  label: string;
  /** Bold target title (e.g. album or artist name). */
  title: string;
  /** Optional artwork URL or opaque coverArtId for the 40x40 thumbnail. */
  coverArtId?: string;
  artwork?: string;
  coverImg?: string;
  /** Target item type opened when tapping the attributed header. */
  targetType?: PluginItemType;
  /** Target entity ID paired with `targetType`. */
  targetId?: string;
}

/**
 * Declarative Home shelf section returned by `getHomeSections()` (v2.0.36+).
 */
export interface PluginHomeSectionSpec {
  /** Stable section ID (if matching an existing default section ID when `replaceDefault: false`, replaces it in place). */
  id?: string;
  title: string;
  subtitle?: string;
  /** Default item schema for items inside `items` / `data` (defaults to `"playlist"`). */
  itemType?: PluginItemType;
  /** Advisory layout hint (`"auto"` | `"square_rail"` | `"portrait_editorial"`). */
  displayStyle?: PluginHomeSectionDisplayStyle;
  /** Optional two-line source-attributed header with thumbnail and destination. */
  attribution?: PluginSectionAttribution;
  /** Indicates a "See All" destination exists (shows trailing chevron only when host resolves a route). */
  hasMore?: boolean;
  /** Optional custom library section ID (`getLibrarySections()`) opened by the header chevron. */
  seeAllTargetId?: string;
  items?: PluginHomeShelfItemInput[];
  data?: PluginHomeShelfItemInput[];
}

/**
 * Declarative Home composition returned by `getHomeSections()` (v2.0.36+).
 */
export interface PluginHomeSectionsResult {
  /** When `true`, replaces default Home shelves (still keeps `dailyRecommendPlaylists` / fallback hero items if `heroItems` is omitted). */
  replaceDefault?: boolean;
  /** Optional hero carousel cards (clamped to max 6). */
  heroItems?: PluginHomeShelfItemInput[];
  sections?: PluginHomeSectionSpec[];
  data?: PluginHomeSectionSpec[];
}

export interface PaginatedResult<T> {
  isEnd?: boolean;
  data: T[];
}

export interface RecommendTag {
  id: string;
  title: string;
}

export interface RecommendTagGroup {
  title: string;
  data: RecommendTag[];
}

export interface RecommendTagGroups {
  pinned?: RecommendTag[];
  data?: RecommendTagGroup[];
}

export interface TopListGroup {
  title: string;
  data: SheetItem[];
}

export interface AlbumInfoResult {
  isEnd?: boolean;
  total?: number;
  worksNum?: number;
  songCount?: number;
  albumItem?: Partial<AlbumItem>;
  /** Alias for `albumItem`. */
  album?: Partial<AlbumItem>;
  musicList?: MusicItem[];
  data?: MusicItem[];
}

export interface ArtistWorksResult<T = MusicItem | AlbumItem> extends PaginatedResult<T> {
  /** Optional hydrated artist metadata (e.g., portrait `avatar`/`artwork`/`picUrl` and `albumNum`). */
  artistItem?: Partial<ArtistItem>;
  /** Alias for `artistItem`. */
  artist?: Partial<ArtistItem>;
}

export interface PluginNormalizedPoint {
  x: number;
  y: number;
}

export interface PluginNormalizedRect {
  left: number;
  top: number;
  right: number;
  bottom: number;
}

export interface PluginArtistHeroImage {
  url: string;
  width?: number;
  height?: number;
  aspectRatio?: number;
  focalPoint?: PluginNormalizedPoint;
  safeBox?: PluginNormalizedRect;
}

export type PluginArtistFollowCapability = "unspecified" | "readOnly" | "readWrite" | "none";

export interface PluginArtistActionCapabilities {
  canPlay?: boolean;
  canShare?: boolean;
  followCapability?: PluginArtistFollowCapability;
  isFollowed?: boolean;
  requiresAuthToFollow?: boolean;
}

export interface ArtistInfoResult {
  biography?: string;
  bio?: string;
  similarArtists?: ArtistItem[];
  musicBrainzId?: string;
  /** Validated `http://` or `https://` artist page URL (alias: `lastFmUrl`). */
  externalUrl?: string;
  lastFmUrl?: string;
  /** Optional artist portrait URL (`//` normalized to `https:`; aliases: `portraitUrl`, `artwork`, `picUrl`). */
  avatar?: string;
  portraitUrl?: string;
  artwork?: string;
  picUrl?: string;
  /** Optional artist object fallback supplying `avatar`/`artwork`/`picUrl` (alias: `artist`). */
  artistItem?: Partial<ArtistItem>;
  artist?: Partial<ArtistItem>;
  /** Optional high-resolution hero image candidates (`heroImage` singular alias also supported). */
  heroImages?: Array<PluginArtistHeroImage | string>;
  heroImage?: PluginArtistHeroImage | string;
  /** Optional alternate artist names (alias: `aliasNames`). */
  aliases?: string[];
  aliasNames?: string[];
  region?: string;
  genres?: string[];
  genre?: string;
  origin?: string;
  /** ISO birth/formation date (`YYYY`, `YYYY-MM`, or `YYYY-MM-DD`). */
  birthDate?: string;
  /** Explicit latest release overriding heuristic date inference. */
  latestRelease?: AlbumItem | null;
  /** Editorial featured release distinct from latest release. */
  featuredRelease?: AlbumItem | null;
  /** Ranked top songs for the artist. */
  topSongs?: MusicItem[];
  /** Explicit per-artist action capabilities. */
  actions?: PluginArtistActionCapabilities;
}

export type PluginArtistSectionKind =
  | "topSongs"
  | "latestRelease"
  | "albums"
  | "singlesAndEps"
  | "singles"
  | "eps"
  | "compilations"
  | "live"
  | "remixes"
  | "mixtapes"
  | "appearsOn"
  | "essentialAlbums"
  | "playlists"
  | "editorial"
  | "similarArtists"
  | "custom";

export type PluginArtistPaginationMode = "page" | "cursor";

export type PluginArtistSectionItem =
  | MusicItem
  | AlbumItem
  | ArtistItem
  | SheetItem
  | PodcastItem
  | PodcastEpisodeItem;

export interface PluginArtistSectionSpec {
  id: string;
  kind?: PluginArtistSectionKind | string;
  title: string;
  subtitle?: string;
  itemType: PluginItemType;
  items?: PluginArtistSectionItem[];
  data?: PluginArtistSectionItem[];
  isEnd?: boolean;
  hasMore?: boolean;
  paginationMode?: PluginArtistPaginationMode;
  nextPage?: number | null;
  nextCursor?: string | null;
}

export interface PluginArtistSectionsResult {
  sections?: PluginArtistSectionSpec[];
  data?: PluginArtistSectionSpec[];
  latestRelease?: AlbumItem | null;
  featuredRelease?: AlbumItem | null;
  heroImages?: Array<PluginArtistHeroImage | string>;
  heroImage?: PluginArtistHeroImage | string;
}

export interface PluginArtistSectionPage {
  sectionId?: string;
  itemType?: PluginItemType;
  items?: PluginArtistSectionItem[];
  data?: PluginArtistSectionItem[];
  musicList?: MusicItem[];
  page?: number | null;
  nextPage?: number | null;
  nextCursor?: string | null;
  isEnd?: boolean;
  hasMore?: boolean;
}

export interface MusicSheetInfoResult {
  isEnd?: boolean;
  sheetItem?: Partial<SheetItem>;
  musicList?: MusicItem[];
  data?: MusicItem[];
}

export interface TopListDetailResult {
  isEnd?: boolean;
  topListItem?: Partial<SheetItem>;
  musicList?: MusicItem[];
  data?: MusicItem[];
}

export interface UserPlaylistsResult {
  isEnd?: boolean;
  likedPlaylist?: SheetItem;
  liked?: SheetItem;
  created?: SheetItem[];
  subscribed?: SheetItem[];
  data?: SheetItem[];
}

export interface DailyRecommendSongsResult {
  title?: string;
  subtitle?: string;
  dateLabel?: string;
  reasonBySongId?: Record<string, string>;
  data?: MusicItem[];
  songs?: MusicItem[];
  musicList?: MusicItem[];
}

export interface MutationResult {
  ok?: boolean;
  message?: string;
  liked?: boolean;
  saved?: boolean;
}

export interface PlaylistCreateOptions {
  title: string;
  description?: string;
  isPrivate: boolean;
  initialSongs?: MusicItem[];
  songIds?: string[];
  musicItems?: MusicItem[];
}

export interface PlaylistCreateResult {
  ok?: boolean;
  message?: string;
  playlist?: SheetItem;
  sheetItem?: SheetItem;
}

export interface PlaylistRenameResult {
  ok?: boolean;
  message?: string;
  id?: string;
  title?: string;
  playlist?: SheetItem;
  sheetItem?: SheetItem;
}

export type SearchSuggestionsResult =
  | string[]
  | {
      data?: Array<string | { keyword?: string; text?: string; title?: string; name?: string }>;
      suggestions?: Array<string | { keyword?: string; text?: string; title?: string; name?: string }>;
      items?: Array<string | { keyword?: string; text?: string; title?: string; name?: string }>;
    };

// ============================================================================
// 4. Media Stream & Lyrics Contracts
// ============================================================================

/**
 * Probed local device audio decoder and MediaDrm capabilities passed in
 * `getMediaSource(item, quality, options).deviceAudioCapabilities`.
 *
 * Plugins delivering spatial/multi-codec audio should either return a multi-track HLS master
 * playlist (so Media3 picks a supported audio rendition automatically) or consult
 * `deviceAudioCapabilities` to select a compatible codec up front.
 */
export interface DeviceAudioCapabilities {
  /** Normalized, sorted lowercase `audio/*` decoder MIME types reported by Android `MediaCodecList` (e.g. `"audio/mp4a-latm"`, `"audio/flac"`, `"audio/alac"`, `"audio/eac3-joc"`). */
  supportedMimeTypes: string[];
  /** `true` when the device advertises an E-AC-3 / E-AC-3-JOC decoder (`audio/eac3-joc` or `audio/eac3`). */
  supportsDolbyAtmos: boolean;
  /** `true` when the device advertises an AC-3 decoder (`audio/ac3`). */
  supportsAc3: boolean;
  /** `true` when the device advertises an E-AC-3 decoder (`audio/eac3`). */
  supportsEac3: boolean;
  /** `true` when the device advertises an ALAC decoder (`audio/alac`). */
  supportsAlac: boolean;
  /** Sorted lowercase Android `MediaDrm` scheme keys supported on this device (e.g. `["clearkey", "widevine"]`). */
  drmSchemes: PluginDrmScheme[];
  /** Host SABR protocol version supported by the playback pipeline (currently `1`), or `undefined` on older hosts. */
  supportedSabrVersion?: number;
  /** Canonical audio container MIME types supported for SABR VoD playback (e.g. `["audio/mp4", "audio/webm"]`). */
  sabrAudioContainers?: string[];
}

/**
 * Host-to-plugin SABR capability advertisement and active-session reload parameters passed inside
 * `options.sabr` of `getMediaSource(item, quality, options)`.
 * Present ONLY when the active playback pipeline supports SABR VoD audio.
 */
export interface SabrResolutionHints {
  /** Supported SABR launch contract version (currently `1`). */
  version: 1;
  /** Supported audio container MIME types (canonical: `["audio/mp4", "audio/webm"]`). */
  audioContainers: string[];
  /** Current playback position in milliseconds when the host requests a SABR session reload. */
  positionMs?: number;
  /** Base64-encoded opaque `ReloadPlaybackContext` payload forwarded from a `RELOAD_PLAYER_RESPONSE` UMP part. */
  reloadContextBase64?: string;
  /** Decoded `reload_playback_params.token` convenience string extracted from `ReloadPlaybackContext`, if present. */
  reloadToken?: string;
}

export interface MediaSourceOptions {
  /** Requested ceiling tier (`"low"` | `"standard"` | `"high"` | `"lossless"` | `"hires"`). */
  qualityTier: AudioQualityTier;
  /** Alias matching `qualityTier`. */
  maxTier: AudioQualityTier;
  /** `true` when the host requests a fresh resolution bypassing cached ephemeral URLs (e.g. single-shot automatic refresh after progressive or HLS/DASH HTTP 403/410 expiry, SABR reload, codec fallback retry, or user retry). */
  forceRefresh?: boolean;
  /** Lazily probed local device audio decoder & MediaDrm capabilities so plugins can pick playable codecs up front. */
  deviceAudioCapabilities?: DeviceAudioCapabilities;
  /** Normalized lowercase audio MIME types that failed to decode at runtime (e.g. `["audio/eac3-joc"]`). Plugins should avoid returning streams requiring these codecs. */
  excludeCodecs?: string[];
  /** `true` during runtime codec-fallback retries when the host prefers broadly compatible stereo audio (e.g. AAC / FLAC / MP3) over specialized codecs. */
  preferCompatibleAudio?: boolean;
  /** Present when the playback pipeline supports SABR v1 VoD audio; also carries `positionMs` / `reloadContextBase64` / `reloadToken` during session reloads. */
  sabr?: SabrResolutionHints;
  /** Whether this request is for live playback (`"play"`) or offline file download (`"download"`). */
  purpose?: StreamPurpose;
  /** Host-observed active network transport class. */
  networkType?: StreamNetworkType;
  /** Requested server-side transcoding preference. */
  transcodeProfile?: StreamTranscodeHint;
  /** Optional seek start offset in seconds for server-side transcode offset seeking. */
  timeOffsetSec?: number;
  /** When `true`, requests an estimated `Content-Length` header for transcoded streams. */
  estimateContentLength?: boolean;
}

export type StreamMediaFormat = "progressive" | "hls" | "dash" | "sabr";

/**
 * Client identification forwarded inside SABR `StreamerContext.client_info`.
 */
export interface PluginSabrClientInfo {
  /** Positive integer upstream client identifier. */
  clientName: number;
  /** Non-blank client version string. */
  clientVersion: string;
  /** Optional BCP-47 language tag (e.g. `"en"`, `"zh-CN"`). */
  hl?: string;
  deviceMake?: string;
  deviceModel?: string;
  osName?: string;
  osVersion?: string;
}

/**
 * Single candidate VoD audio format descriptor inside `MediaSourceResult.sabr.audioFormats`.
 * Unsigned 64-bit `lastModified` MUST be passed as a decimal string (`"0"`..`18446744073709551615`)
 * so `"0"` is never confused with absent (`undefined`).
 */
export interface PluginSabrAudioFormat {
  itag: number;
  /** Unsigned 64-bit decimal string (e.g. `"1700000000000000"` or `"0"`); omit if absent. */
  lastModified?: string;
  xtags?: string;
  /** Container MIME type (`"audio/mp4"` or `"audio/webm"`; embedded `; codecs="..."` is normalized by host). */
  mimeType: string;
  /** Codec string (e.g. `"mp4a.40.2"`, `"opus"`). */
  codecs: string;
  bitrateBps: number;
  averageBitrateBps?: number;
  sampleRateHz?: number;
  channels?: number;
  approxDurationMs?: number;
  audioQuality?: string;
  language?: string;
  audioTrackId?: string;
  audioTrackDisplayName?: string;
  isOriginal?: boolean;
  /** Preferred flag indicating the default audio track (alias: `isDefaultAudioTrack`). */
  isDefault?: boolean;
  isDefaultAudioTrack?: boolean;
  isDrc?: boolean;
  isVb?: boolean;
  loudnessDb?: number;
  contentLengthBytes?: number;
  initRangeStart?: number;
  initRangeEnd?: number;
  indexRangeStart?: number;
  indexRangeEnd?: number;
}

/**
 * Optional bounded short-lived, memory-only initial SABR context entry.
 * Never persisted to disk or written to diagnostic logs.
 */
export interface PluginSabrContextEntry {
  type: number;
  valueBase64: string;
  sendByDefault?: boolean;
}

/**
 * Read-only SABR v1 VoD audio launch configuration returned on `MediaSourceResult.sabr` when
 * `streamFormat === "sabr"`.
 *
 * Host enforces strictly:
 * - HTTPS-only `url` validated against `networkPolicy` & SSRF guard; explicit `expiresInSec >= 10` (clamped `<= 21600`).
 * - `drm` must be omitted (non-DRM VoD MVP); live streams are unsupported.
 * - Forced `no-store` for URL & audio bytes, `allowPreload = false`, `allowDownload = false`, `preferChunkedRange = false`.
 * - Never include raw player JSON, browser cookies, OAuth refresh tokens, or executable scripts.
 * - Decoded caps: `videoPlaybackUstreamerConfigBase64 <= 32 KiB`, `poTokenBase64 <= 8 KiB`,
 *   `initialPlaybackCookieBase64 <= 8 KiB`, `initialSabrContexts <= 8` (`<= 8 KiB` each), `audioFormats` `1..64`.
 */
export interface PluginSabrConfig {
  version: 1;
  /** Non-blank media identifier (`1..128` chars). */
  videoId: string;
  /** Optional positive VoD duration in milliseconds. */
  durationMs?: number;
  /** Base64-encoded opaque `videoPlaybackUstreamerConfig` bytes (`<= 32 KiB` decoded). */
  videoPlaybackUstreamerConfigBase64: string;
  clientInfo: PluginSabrClientInfo;
  /** At least 1 valid candidate audio format (`1..64`). */
  audioFormats: PluginSabrAudioFormat[];
  /** Optional short-lived Base64 integrity token (`<= 8 KiB` decoded), memory-only. */
  poTokenBase64?: string;
  /** Optional short-lived initial SABR context entries (`<= 8` entries, `<= 8 KiB` decoded each), memory-only. */
  initialSabrContexts?: PluginSabrContextEntry[];
  /** Optional short-lived Base64 initial playback cookie (`<= 8 KiB` decoded), memory-only. */
  initialPlaybackCookieBase64?: string;
}

export type PluginDrmScheme = "widevine" | "clearkey";

/**
 * Declarative per-stream Android MediaDrm configuration returned by `getMediaSource()`.
 * - `licenseUrl` is strictly enforced against the plugin's `networkPolicy` & SSRF guard.
 * - DRM streams permanently enforce `cacheControl = "no-store"` (signed `.m3u8` playlists are never
 *   persisted on disk), `allowDownload = false`, zero plaintext `SimpleCache` writes, and live
 *   Widevine/MediaDrm license validation on every playback session.
 * - Next-track adaptive/DRM pre-warming is enabled by default (`allowPreload` defaults to `true`;
 *   set `allowPreload: false` to opt out).
 * - For non-preview DRM HLS streams, `audioByteCachePolicy` defaults to `"allow"` and governs ONLY
 *   the isolated encrypted-ciphertext-only HLS transport segment cache (cleared on logout/account
 *   switch/uninstall; never stores decrypted audio or `.m3u8` playlists). Set
 *   `audioByteCachePolicy: "no-store"` (manifest or per-track) to disable encrypted segment caching.
 * - Widevine device provisioning (`executeProvisionRequest`) is always executed natively by the host
 *   (bounded ~21s budget with 1 short-backoff retry, respecting system proxy/DNS without bypassing TLS/SSRF)
 *   and never invokes `acquireDrmLicense`; plugins only handle song license requests.
 * - When `usePluginLicenseHook === true`, the plugin MUST export `acquireDrmLicense` (otherwise the host
 *   fails fast with `UNSUPPORTED`).
 * - For `cbcs` HLS/DASH/fMP4 streams whose container `tenc.default_KID` is all zeros, the host automatically
 *   substitutes the unique non-zero 16-byte `KID` from the active DRM scheme's PSSH (`#EXT-X-KEY` / `moov/pssh`)
 *   at demux time (supporting key rotation across segments).
 */
export interface PluginDrmConfig {
  scheme: PluginDrmScheme;
  /** Standard MediaDrm license server URL (alias: `url`). */
  licenseUrl?: string;
  url?: string;
  /** Extra HTTP headers sent to `licenseUrl` (alias: `headers`). Never logged. */
  licenseHeaders?: Record<string, string>;
  headers?: Record<string, string>;
  /** Optional Base64 service certificate for Widevine provisioning (alias: `serverCertificate`). */
  serverCertificateBase64?: string;
  serverCertificate?: string;
  /** Enables multi-session key rotation when required by the stream. */
  multiSession?: boolean;
  /** When `true`, routes key acquisition challenges to `acquireDrmLicense(request)` instead of direct HTTP POST. */
  usePluginLicenseHook?: boolean;
  /** Arbitrary JSON context forwarded to `acquireDrmLicense(request).context` (alias: `keyRequestContextJson`). */
  context?: JsonValue;
  keyRequestContextJson?: string;
}

/**
 * Song-level MediaDrm key request passed to `acquireDrmLicense(request)` when
 * `MediaSourceResult.drm.usePluginLicenseHook === true`.
 * Widevine device provisioning (`executeProvisionRequest`) is handled natively by the host and never calls this hook.
 */
export interface PluginDrmLicenseRequest {
  scheme: PluginDrmScheme;
  /** Base64-encoded MediaDrm key request challenge bytes. */
  keyRequestBase64: string;
  /** Default license URL from PSSH / manifest or fallback `drm.licenseUrl`, if any. */
  defaultUrl?: string;
  /** Media3 key request type (`"initial"` | `"renewal"` | `"release"` | `"update"`). */
  requestType: string;
  /** Context payload supplied in `MediaSourceResult.drm.context`. */
  context?: JsonValue;
  /** Stream-level license server URL declared in `MediaSourceResult.drm.licenseUrl`, if any. */
  licenseUrl?: string;
  /** Raw per-key `KeyRequest.licenseServerUrl` extracted from PSSH / manifest, if any. */
  keyServerUrl?: string;
  /** Base64-encoded PSSH / initData associated with this key session, if captured. */
  initDataBase64?: string;
  /** Lowercase hex key IDs (KIDs) parsed from this key session's PSSH, if captured. */
  keyIds?: string[];
}

export type PluginDrmLicenseResult =
  | string
  | {
      /** Base64-encoded raw MediaDrm license response bytes (alias: `license`). */
      licenseBase64?: string;
      license?: string;
    };

export interface MediaSourceResult {
  url: string;
  /** Explicit stream headers override declarative `requestHeaders` (`kinds: ["audio"]`). */
  headers?: Record<string, string>;
  /** Preview clips (`true`) always bypass Media3 `SimpleCache`, disable offline downloads, and skip next-track pre-warming. */
  isPreview?: boolean;
  /** Controls ephemeral URL cache reuse; decoupled from `audioByteCachePolicy`. */
  cacheControl?: UrlCachePolicy;
  urlCachePolicy?: UrlCachePolicy;
  /**
   * Controls audio byte caching (default `"allow"`):
   * - Non-DRM progressive streams: Media3 plaintext `SimpleCache` persistence.
   * - DRM HLS streams: isolated encrypted-ciphertext-only HLS transport segment cache (plaintext
   *   `SimpleCache` and `.m3u8` disk persistence remain strictly disabled; live MediaDrm license
   *   validation is always required; set `"no-store"` to opt out).
   * - Preview clips (`isPreview: true`), clear HLS/DASH, DRM DASH, and SABR streams never write bytes to disk.
   */
  audioByteCachePolicy?: AudioByteCachePolicy;
  /** Stream transport format (`"progressive"` | `"hls"` | `"dash"` | `"sabr"`; alias: `formatType`). Explicit `"sabr"` requires a valid `sabr` launch config (never falls back to `"progressive"`); unknown non-blank formats fail with `UNSUPPORTED`. */
  streamFormat?: StreamMediaFormat;
  formatType?: StreamMediaFormat;
  /** Read-only SABR v1 VoD audio launch config (required when `streamFormat === "sabr"`). Forces `no-store`, `allowDownload = false`, `allowPreload = false`, `preferChunkedRange = false`, and HTTPS-only URL. */
  sabr?: PluginSabrConfig;
  /** Optional Android MediaDrm (Widevine / ClearKey) configuration (mutually exclusive with `sabr`). */
  drm?: PluginDrmConfig;
  /** Per-track offline download opt-out (permanently `false` for previews, HLS/DASH, SABR, and DRM streams). */
  allowDownload?: boolean;
  /** Per-track next-track progressive preload / adaptive & DRM pre-warming switch (default `true`; opt-out with `false`; forced `false` for previews and SABR streams). */
  allowPreload?: boolean;
  /**
   * Optional sanitized cache partition key (`<= 160` printable ASCII chars; control/whitespace/path
   * separators stripped) allowing plugins to distinguish quality tiers, masterings, or stream variants
   * inside the host's encrypted segment / stream caches.
   */
  cacheIdentityKey?: string;
  /**
   * Controls bounded chunked HTTP `Range` fetching for seekable progressive HTTP(S) streams.
   * Default (`undefined`/`true`) enables chunked `Range` requests with seamless `200 OK` fallback;
   * set `false` to force a single unbounded `GET`.
   */
  preferChunkedRange?: boolean;
  /** Optional positive chunk size in bytes when `preferChunkedRange !== false` (clamped to `[256 KiB, 4 MiB]`, default `1 MiB`). */
  chunkSizeBytes?: number;
  expiresInSec?: number;
  expires?: number;
  quality?: AudioQualityTier | MusicFreeQuality | LxAudioQuality | string;
  mimeType?: string;
  contentType?: string;
  bitrateBps?: number;
  bitrate?: number;
  br?: number;
  bitrateKbps?: number;
  sampleRateHz?: number;
  sampleRate?: number;
  sr?: number;
  bitDepth?: number;
  bitsPerSample?: number;
  /** Endpoint identifier from `env.endpoints` that served this stream URL. */
  endpointId?: string;
  /** `true` when the returned transcoded stream honors `options.timeOffsetSec` seeking. */
  supportsTranscodeOffsetSeek?: boolean;
  /** Ordered failover stream candidates for multi-endpoint retry. */
  fallbackCandidates?: Array<{ url: string; endpointId?: string; headers?: Record<string, string> }>;
}

/**
 * Single timed syllable/word span inside `StructuredLyricLine` (millisecond timestamps).
 */
export interface StructuredLyricWord {
  startMs?: number;
  start?: number;
  endMs?: number;
  end?: number;
  duration?: number;
  text?: string;
  word?: string;
  /** Optional toggleable per-word pronunciation (e.g. Japanese romaji or Cantonese jyutping with tone digits). */
  romanization?: string;
  romaji?: string;
  roma?: string;
  pronunciation?: string;
  jyutping?: string;
  /** Optional inline ruby reading anchored to this word (e.g. Japanese kana furigana). */
  ruby?: string;
  furigana?: string;
}

/**
 * Structured word-timed lyric line (`P1-2`) consumed directly by `:core:lyrics` `PluginLyricsProvider`
 * without LRC/YRC text round-tripping. If `text` is omitted, it is synthesized from `words`.
 */
export interface StructuredLyricLine {
  startMs?: number;
  start?: number;
  time?: number;
  endMs?: number;
  end?: number;
  duration?: number;
  text?: string;
  translation?: string;
  tlyric?: string;
  romanization?: string;
  romaji?: string;
  voiceAgent?: "main" | "v1" | "secondary" | "v2" | "duet" | "bg" | "x-bg" | "chorus" | "group" | string;
  words?: StructuredLyricWord[];
  backgroundLines?: StructuredLyricLine[];
}

export interface StructuredLyricTrack {
  lang?: string;
  kind?: "lyrics" | "translation" | "romanization" | string;
  synced?: boolean;
  offsetMs?: number;
  displayTitle?: string;
  displayArtist?: string;
  lines: StructuredLyricLine[];
}

export interface LyricResult {
  /** Highest-priority multi-track structured lyrics (OpenSubsonic v1/v2 parity). */
  structuredTracks?: StructuredLyricTrack[];
  /** Single-track structured word-timed JSON lines (millisecond timestamps). */
  lines?: StructuredLyricLine[];
  /** Word-timed YRC string (`[lineStartMs,dur](wordStartMs,dur,0)word`). */
  rawYrc?: string;
  yrc?: string;
  /** Standard LRC, Enhanced LRC, TTML, SRT, or plain text lyrics. */
  rawLrc?: string;
  lrc?: string;
  /** Standard LRC translation merged within `±600 ms` tolerance. */
  translation?: string;
  tlyric?: string;
  /** Standard LRC romanization merged within `±600 ms` tolerance. */
  romanization?: string;
  /** Global timing offset in milliseconds applied to timestamps. */
  offsetMs?: number;
  /** BCP-47 language code for primary lyrics. */
  lang?: string;
}

export type AnimatedArtworkSourceKind = "native_server" | "local_sidecar" | "plugin_external";

/**
 * Optional animated album artwork descriptor returned by `getAnimatedArtwork(albumItem)`.
 * Ordinary static albums should return `null` so the host preserves its static artwork pipeline.
 */
export interface AnimatedArtworkResult {
  /** Square (1:1) looping motion artwork video URL (`http://` or `https://`, MP4 or HLS). */
  squareVideoUrl?: string;
  /** Tall / portrait (e.g. 3:4) looping motion artwork video URL (`http://` or `https://`). */
  tallVideoUrl?: string;
  /** Square URL aliases, in fallback order after `squareVideoUrl`. */
  squareUrl?: string;
  square_url?: string;
  url?: string;
  uri?: string;
  /** Portrait URL aliases, in fallback order after `tallVideoUrl`. */
  tallUrl?: string;
  url_tall?: string;
  tall_url?: string;
  portraitVideoUrl?: string;
  /** Natural video width/height aspect ratio (e.g. `1.0` or `0.75`). */
  aspectRatio?: number;
  /** Video MIME type such as `"video/mp4"` or `"application/x-mpegURL"`. */
  mimeType?: string;
  /** Optional per-request HTTP headers merged over declarative `requestHeaders`. */
  headers?: Record<string, string>;
  /** Optional first-frame poster image URL for pre-handoff edge sampling. */
  previewFrameUrl?: string;
  /** Cache policy (`"allow"` default; `"no-store"` bypasses `cacheDir/animated_artwork_cache`). */
  cacheControl?: UrlCachePolicy;
  /** Provenance classification (`"native_server"` default or `"plugin_external"`). */
  sourceKind?: AnimatedArtworkSourceKind;
}

// ============================================================================
// 5. Primary MusicFree + WeiloX Plugin Definition (`module.exports`)
// ============================================================================

/**
 * Declarative `plugin.json` manifest for WeiloX v2.0.35+ multi-file `.zip` / `.wlxplugin` packages.
 * See `plugin.manifest.schema.json` for Draft-07 JSON Schema validation and IDE autocomplete.
 */
export interface WeiloXPluginManifest {
  $schema?: string;
  schemaVersion?: 1;
  /** Optional explicit plugin id (`^[a-zA-Z0-9][a-zA-Z0-9._-]{1,63}$`, no `..`). Omit to match single-file `platform` slug for zero-loss in-place upgrades. */
  id?: string;
  name: string;
  version?: string;
  author?: string;
  description?: string;
  kind?: "primary" | "lx_enhancer";
  /** Relative POSIX path to CommonJS entry module (default `"index.js"`, e.g. `"src/index.js"`). */
  main?: string;
  /** Relative POSIX path to PNG/WebP/JPEG icon (`<= 128 KiB`, SVG/XML rejected). */
  icon?: string;
  minHostVersion?: string;
  minAppVersion?: string;
  srcUrl?: string;
  cacheControl?: UrlCachePolicy | "cache" | "no-cache";
  audioByteCachePolicy?: AudioByteCachePolicy;
  supportedSearchType?: PluginSearchType[];
  primaryKey?: string[];
  networkPolicy?: PluginNetworkPolicy;
  requestPolicy?: PluginRequestPolicy;
  scrobblePolicy?: PluginScrobblePolicy;
  requestHeaders?: PluginRequestHeaderRule[];
  userVariables?: PluginUserVariableSpec[];
  webAuth?: PluginWebAuthSpec;
  qrAuth?: Pick<PluginQrAuthSpec, "pollIntervalMs" | "hint">;
  /** Declarative custom Library sections (max 12, v2.0.36+). */
  librarySections?: PluginLibrarySectionSpec[];
  /** Built-in Library categories to hide when this plugin is active (v2.0.36+). */
  hiddenLibraryCategories?: PluginHiddenLibraryCategory[];
  /** Declarative custom Search tabs (max 6, v2.0.36+). */
  customSearchTypes?: PluginCustomSearchTab[];
  /** Alias for `customSearchTypes`. */
  customSearchTabs?: PluginCustomSearchTab[];
  /** When `true`, users can create multiple isolated server/account instances sharing this installed package. */
  supportsMultiInstance?: boolean;
}

export interface WeiloXPlugin {
  /** Required display name for single-file `.js` scripts; optional in `.zip` packages when declared via `plugin.json` `name`. */
  platform?: string;
  author?: string;
  version?: string;
  appVersion?: string;
  description?: string;
  hint?: string;
  /** Remote script HTTPS URL for one-tap and 24h throttled update checks. */
  srcUrl?: string;
  /** Minimum compatible WeiloX host version (SemVer, e.g. `"2.0.36"`). */
  minHostVersion?: string;
  /** Alias for `minHostVersion`. */
  minAppVersion?: string;
  /** Controls ephemeral stream URL reuse (`"no-store"` does NOT block audio byte caching). */
  cacheControl?: UrlCachePolicy;
  /** Default disk audio byte cache policy for full non-preview tracks (default `"allow"`). */
  audioByteCachePolicy?: AudioByteCachePolicy;
  /** Host-enforced outbound host allowlist & SSRF configuration (`P0-1`). */
  networkPolicy?: PluginNetworkPolicy;
  /** Declarative `image` / `audio` request headers with `{var:*}` / `{storage:*}` templates (`P0-2`). */
  requestHeaders?: PluginRequestHeaderRule[];
  /** Rate limiting and preload/download capability overrides. */
  requestPolicy?: PluginRequestPolicy;
  /** Optional listening history (scrobble) lifecycle & podcast progress sync policy. */
  scrobblePolicy?: PluginScrobblePolicy;
  supportedSearchType?: PluginSearchType[];
  /** Declarative custom Library sections (max 12, v2.0.36+; in `.zip` packages declare in `plugin.json`). */
  librarySections?: PluginLibrarySectionSpec[];
  /** Built-in Library categories to hide when this plugin is active (v2.0.36+). */
  hiddenLibraryCategories?: PluginHiddenLibraryCategory[];
  /** Declarative custom Search tabs (max 6, v2.0.36+). */
  customSearchTypes?: PluginCustomSearchTab[];
  /** Alias for `customSearchTypes`. */
  customSearchTabs?: PluginCustomSearchTab[];
  /** Inline multi-locale dictionary (`zh-CN`, `zh-TW`, `en`, ...). */
  i18n?: PluginI18nCatalog;
  /** When `true`, users can create multiple isolated server/account instances sharing this package. */
  supportsMultiInstance?: boolean;

  // --- Three-State Authentication ---
  userVariables?: PluginUserVariableSpec[];
  webAuth?: PluginWebAuthSpec;
  qrAuth?: PluginQrAuthSpec;
  getAuthStatus?(): Promise<PluginAuthStatusResult> | PluginAuthStatusResult;
  logout?(): Promise<void> | void;

  // --- Search, Suggestions & Discovery ---
  search?(
    query: string,
    page: number,
    type: PluginSearchType | string
  ): Promise<
    PaginatedResult<MusicItem | AlbumItem | ArtistItem | SheetItem | PodcastItem | PodcastEpisodeItem>
  > | PaginatedResult<MusicItem | AlbumItem | ArtistItem | SheetItem | PodcastItem | PodcastEpisodeItem>;
  getSearchSuggestions?(query: string): Promise<SearchSuggestionsResult> | SearchSuggestionsResult;
  getRecommendSheetTags?(): Promise<RecommendTagGroups> | RecommendTagGroups;
  getRecommendSheetsByTag?(
    tag: RecommendTag,
    page: number
  ): Promise<PaginatedResult<SheetItem>> | PaginatedResult<SheetItem>;
  getTopLists?(): Promise<TopListGroup[]> | TopListGroup[];
  getTopListDetail?(
    topListItem: SheetItem,
    page: number
  ): Promise<TopListDetailResult> | TopListDetailResult;

  // --- Catalog Detail & Artist Discography Pagination ---
  getAlbumInfo?(albumItem: AlbumItem, page: number): Promise<AlbumInfoResult> | AlbumInfoResult;
  getMusicSheetInfo?(sheetItem: SheetItem, page: number): Promise<MusicSheetInfoResult> | MusicSheetInfoResult;
  /**
   * Paginated artist works query (1-based `page`).
   * WeiloX paginates BOTH `type === "album"` and `type === "music"` across pages `1, 2, 3...`
   * until `isEnd === true` (or `data` is empty). Return accurate `isEnd: false` whenever more
   * pages remain so prolific artists' full discographies load completely.
   * May optionally include `artistItem` (alias `artist`) to hydrate artist photo & metadata.
   */
  getArtistWorks?(
    artistItem: ArtistItem,
    page: number,
    type: "music" | "album"
  ): Promise<ArtistWorksResult<MusicItem | AlbumItem>> | ArtistWorksResult<MusicItem | AlbumItem>;
  /**
   * Optional artist biography, similar artists, photo (`avatar`/`artwork`/`picUrl`/`artistItem`),
   * MusicBrainz ID, and external URL hook.
   * Returned biography HTML is sanitized by the host; `externalUrl`/`lastFmUrl` must use `http://` or `https://`.
   */
  getArtistInfo?(
    artistItem: ArtistItem
  ): Promise<ArtistInfoResult | null | undefined> | ArtistInfoResult | null | undefined;
  /**
   * Optional declarative artist page sections hook returning ordered shelves (e.g. `topSongs`,
   * `editorial`, `playlists`, `albums`, `singlesAndEps`, `similarArtists`) plus optional
   * `latestRelease`, `featuredRelease`, and `heroImages`.
   */
  getArtistSections?(
    artistItem: ArtistItem
  ): Promise<PluginArtistSectionsResult | PluginArtistSectionSpec[] | null | undefined>
    | PluginArtistSectionsResult
    | PluginArtistSectionSpec[]
    | null
    | undefined;
  /**
   * Optional per-section pagination hook for a declarative section returned by `getArtistSections`.
   * Receives either a 1-based `page` number or an opaque `cursor` string depending on the section's
   * `paginationMode`.
   */
  getArtistSectionItems?(
    artistItem: ArtistItem,
    sectionId: string,
    pageOrCursor: number | string
  ): Promise<PluginArtistSectionPage | PluginArtistSectionItem[] | null | undefined>
    | PluginArtistSectionPage
    | PluginArtistSectionItem[]
    | null
    | undefined;
  importMusicSheet?(
    urlLike: string
  ): Promise<MusicItem[] | MusicSheetInfoResult> | MusicItem[] | MusicSheetInfoResult;
  importMusicItem?(urlLike: string): Promise<MusicItem> | MusicItem;
  /**
   * Optional hook returning an external `http://` or `https://` share URL (or `{ url, title?, text? }`)
   * for a track, album, playlist, artist, podcast, or podcast episode. Non-HTTP(S) schemes are rejected.
   */
  getShareLink?(
    itemType: PluginShareTargetType,
    item: { id: string; [extra: string]: unknown },
    options?: ShareCreateOptions
  ): Promise<PluginShareLinkResult> | PluginShareLinkResult;
  /** Alias for `getShareLink`. */
  getShareUrl?(
    itemType: PluginShareTargetType,
    item: { id: string; [extra: string]: unknown },
    options?: ShareCreateOptions
  ): Promise<PluginShareLinkResult> | PluginShareLinkResult;

  // --- Playback Stream, Adaptive/DRM & Lyrics ---
  getMediaSource?(
    musicItem: MusicItem,
    quality: MusicFreeQuality,
    options?: MediaSourceOptions
  ): Promise<MediaSourceResult | null | undefined> | MediaSourceResult | null | undefined;
  /**
   * Song-level MediaDrm custom license exchange hook. MUST be exported whenever `getMediaSource()`
   * returns `drm.usePluginLicenseHook = true` (otherwise the host fails fast with `UNSUPPORTED`).
   * Widevine device provisioning is always executed natively by the host and never calls this hook.
   * Must return Base64-encoded raw license response bytes.
   */
  acquireDrmLicense?(
    request: PluginDrmLicenseRequest
  ): Promise<PluginDrmLicenseResult> | PluginDrmLicenseResult;
  getLyric?(musicItem: MusicItem): Promise<LyricResult | null | undefined> | LyricResult | null | undefined;
  getAvailableQualities?(
    musicItem: MusicItem
  ): Promise<string[] | { qualities?: string[]; data?: string[] } | Record<string, unknown>>
    | string[]
    | { qualities?: string[]; data?: string[] }
    | Record<string, unknown>;

  // --- Account Library & Official Daily Recommendations (In-Memory + SWR Snapshot) ---
  getUserPlaylists?(
    page: number
  ): Promise<UserPlaylistsResult | SheetItem[]> | UserPlaylistsResult | SheetItem[];
  getUserLikedSongs?(
    page: number
  ): Promise<PaginatedResult<MusicItem> | MusicItem[]> | PaginatedResult<MusicItem> | MusicItem[];
  getUserLikedSongIds?(): Promise<string[] | { ids?: string[]; data?: string[] }> | string[] | { ids?: string[]; data?: string[] };
  getUserSavedAlbums?(
    page: number
  ): Promise<PaginatedResult<AlbumItem> | AlbumItem[]> | PaginatedResult<AlbumItem> | AlbumItem[];
  getUserFollowedArtists?(
    page: number
  ): Promise<PaginatedResult<ArtistItem> | ArtistItem[]> | PaginatedResult<ArtistItem> | ArtistItem[];
  getUserRecentSongs?(
    limit: number
  ): Promise<MusicItem[] | { data?: MusicItem[]; list?: MusicItem[]; songs?: MusicItem[] }>
    | MusicItem[]
    | { data?: MusicItem[]; list?: MusicItem[]; songs?: MusicItem[] };
  getDailyRecommendSongs?(): Promise<DailyRecommendSongsResult | MusicItem[]> | DailyRecommendSongsResult | MusicItem[];
  getDailyRecommendPlaylists?(): Promise<SheetItem[] | { data?: SheetItem[]; playlists?: SheetItem[] }>
    | SheetItem[]
    | { data?: SheetItem[]; playlists?: SheetItem[] };
  getPersonalFm?(): Promise<MusicItem[] | { data?: MusicItem[]; songs?: MusicItem[] }>
    | MusicItem[]
    | { data?: MusicItem[]; songs?: MusicItem[] };
  /**
   * Reads the remote cross-device play queue snapshot (return `null` when none exists).
   */
  getPlayQueue?(): Promise<RemotePlayQueueResult | null> | RemotePlayQueueResult | null;

  // --- Account Mutations ---
  setSongLiked?(
    musicItem: MusicItem,
    liked: boolean
  ): Promise<boolean | MutationResult> | boolean | MutationResult;
  /**
   * Sets (`1..5`) or clears (`0`) a star rating on a track.
   */
  setSongRating?(
    musicItem: MusicItem,
    rating: number
  ): Promise<boolean | MutationResult> | boolean | MutationResult;
  /**
   * Persists the bounded local play queue snapshot back to the remote service.
   */
  savePlayQueue?(
    payload: SavePlayQueuePayload
  ): Promise<boolean | MutationResult> | boolean | MutationResult;
  checkCollectionSaved?(
    type: PluginCollectionType,
    item: { id: string; [extra: string]: unknown }
  ): Promise<boolean | { saved?: boolean; isSub?: boolean; followed?: boolean; subscribed?: boolean; subed?: boolean }>
    | boolean
    | { saved?: boolean; isSub?: boolean; followed?: boolean; subscribed?: boolean; subed?: boolean };
  setCollectionSaved?(
    type: PluginCollectionType,
    item: { id: string; [extra: string]: unknown },
    saved: boolean
  ): Promise<boolean | MutationResult> | boolean | MutationResult;
  createPlaylist?(
    options: PlaylistCreateOptions
  ): Promise<SheetItem | PlaylistCreateResult> | SheetItem | PlaylistCreateResult;
  deletePlaylist?(sheetItem: SheetItem): Promise<boolean | MutationResult> | boolean | MutationResult;
  addSongsToPlaylist?(
    sheetItem: SheetItem,
    musicItems: MusicItem[]
  ): Promise<boolean | MutationResult> | boolean | MutationResult;
  removeSongsFromPlaylist?(
    sheetItem: SheetItem,
    musicItems: MusicItem[],
    options?: { songIndexes?: number[] }
  ): Promise<boolean | MutationResult> | boolean | MutationResult;
  renamePlaylist?(
    sheetItem: SheetItem,
    newTitle: string
  ): Promise<boolean | SheetItem | PlaylistRenameResult> | boolean | SheetItem | PlaylistRenameResult;
  reorderPlaylistTracks?(
    sheetItem: SheetItem,
    fromIndex: number,
    toIndex: number
  ): Promise<boolean | MutationResult> | boolean | MutationResult;

  // --- First-Class Podcasts (v2.0.36+) ---
  /**
   * Fetches Podcast detail metadata and a 1-based page of episodes.
   * Respects `options.sortOrder` (`"newest"` | `"oldest"`).
   */
  getPodcastInfo?(
    podcastItem: PodcastItem,
    page: number,
    options?: PodcastInfoOptions
  ): Promise<PodcastInfoResult> | PodcastInfoResult;
  /**
   * Fetches a 1-based page of episodes for a Podcast (optional; host falls back to `getPodcastInfo` when unexported).
   */
  getPodcastEpisodes?(
    podcastItem: PodcastItem,
    page: number,
    options?: PodcastInfoOptions
  ): Promise<PaginatedResult<PodcastEpisodeItem> | PodcastEpisodeItem[]>
    | PaginatedResult<PodcastEpisodeItem>
    | PodcastEpisodeItem[];
  /** Returns paginated podcasts subscribed by the signed-in user (1-based `page`). */
  getUserSubscribedPodcasts?(
    page: number
  ): Promise<PaginatedResult<PodcastItem> | PodcastItem[]> | PaginatedResult<PodcastItem> | PodcastItem[];
  /** Returns paginated recommended podcasts (auto-surfaced as `"plugin_recommend_podcasts"` on Home). */
  getRecommendPodcasts?(
    page: number
  ): Promise<PaginatedResult<PodcastItem> | PodcastItem[]> | PaginatedResult<PodcastItem> | PodcastItem[];

  // --- Flexible Declarative Extensions (v2.0.36+) ---
  /**
   * Optionally overrides static `librarySections` at runtime (e.g. account-gated sections).
   * Use `env.t(...)` for localized titles/subtitles when returning dynamic specs.
   */
  getLibrarySections?(): Promise<
    | PluginLibrarySectionSpec[]
    | {
        data?: PluginLibrarySectionSpec[];
        sections?: PluginLibrarySectionSpec[];
        librarySections?: PluginLibrarySectionSpec[];
      }
  > | PluginLibrarySectionSpec[] | {
    data?: PluginLibrarySectionSpec[];
    sections?: PluginLibrarySectionSpec[];
    librarySections?: PluginLibrarySectionSpec[];
  };
  /**
   * Returns a 1-based page of items for a declared custom Library section.
   * Items are mapped according to the section's `itemType`.
   */
  getLibrarySectionItems?(
    sectionId: string,
    page: number
  ): Promise<
    | PluginLibrarySectionItemsResult
    | Array<MusicItem | AlbumItem | ArtistItem | SheetItem | PodcastItem | PodcastEpisodeItem>
  > | PluginLibrarySectionItemsResult | Array<MusicItem | AlbumItem | ArtistItem | SheetItem | PodcastItem | PodcastEpisodeItem>;
  /**
   * Returns declarative Home shelf sections (and optional `heroItems`) to append to or replace (`replaceDefault: true`)
   * the default Listen Now feed.
   */
  getHomeSections?(): Promise<PluginHomeSectionsResult | PluginHomeSectionSpec[]>
    | PluginHomeSectionsResult
    | PluginHomeSectionSpec[];

  // --- Cover Art, Scrobble, Radio, Playlist Metadata/Replace, Shares & Catalog Sync ---
  getCoverArt?(coverArtId: string, sizePx?: number | null): Promise<CoverArtResult> | CoverArtResult;
  scrobble?(request: ScrobbleRequest): Promise<boolean | MutationResult> | boolean | MutationResult;
  getSimilarSongs?(musicItem: MusicItem, count?: number): Promise<MusicItem[] | { data?: MusicItem[]; songs?: MusicItem[] }> | MusicItem[] | { data?: MusicItem[]; songs?: MusicItem[] };
  getRandomSongs?(options?: RandomSongsOptions): Promise<MusicItem[] | { data?: MusicItem[]; songs?: MusicItem[] }> | MusicItem[] | { data?: MusicItem[]; songs?: MusicItem[] };
  updatePlaylistMetadata?(sheetItem: SheetItem, patch: PlaylistMetadataPatch): Promise<boolean | SheetItem | PlaylistRenameResult> | boolean | SheetItem | PlaylistRenameResult;
  replacePlaylistTracks?(sheetItem: SheetItem, musicItems: MusicItem[], options?: PlaylistReplaceOptions): Promise<boolean | MusicSheetInfoResult | MutationResult> | boolean | MusicSheetInfoResult | MutationResult;
  listShares?(): Promise<PluginShareItem[] | { data?: PluginShareItem[]; shares?: PluginShareItem[] }> | PluginShareItem[] | { data?: PluginShareItem[]; shares?: PluginShareItem[] };
  deleteShare?(shareId: string): Promise<boolean | MutationResult> | boolean | MutationResult;
  getMusicFolders?(): Promise<PluginMusicFolder[] | { data?: PluginMusicFolder[]; folders?: PluginMusicFolder[] }> | PluginMusicFolder[] | { data?: PluginMusicFolder[]; folders?: PluginMusicFolder[] };
  getGenres?(): Promise<PluginGenre[] | { data?: PluginGenre[]; genres?: PluginGenre[] }> | PluginGenre[] | { data?: PluginGenre[]; genres?: PluginGenre[] };
  syncCatalogPage?(request: CatalogSyncPageRequest): Promise<CatalogSyncPageResult> | CatalogSyncPageResult;
  /**
   * Optional hook resolving looping animated album artwork video URLs (MP4/HLS) for Album Detail
   * and full-screen Now Playing. Return `null` for ordinary static albums.
   */
  getAnimatedArtwork?(albumItem: AlbumItem): Promise<AnimatedArtworkResult | null | undefined> | AnimatedArtworkResult | null | undefined;
  /**
   * Optional hook returning ordered continuation tracks (e.g. remaining multi-P parts, chapters,
   * or collection tracks) to append into `QueueSection.CONTINUATION` after playing a single song
   * from Search or Home. Takes precedence over `MusicItem.expandAlbumOnSinglePlay`.
   */
  getPlaybackContinuation?(
    musicItem: MusicItem,
    context?: PluginPlaybackContinuationContext
  ): Promise<PluginPlaybackContinuationResult> | PluginPlaybackContinuationResult;
}

/** Alias matching MusicFree ecosystem naming. */
export type IPluginDefine = WeiloXPlugin;

// ============================================================================
// 6. LX Music v2.0+ Enhancer Contracts (`globalThis.lx`)
// ============================================================================

export interface LxEventNames {
  readonly request: "request";
  readonly inited: "inited";
  readonly updateAlert: "updateAlert";
}

export interface LxScriptInfo {
  name: string;
  description: string;
  version: string;
  author: string;
  homepage: string;
  rawScript: string;
}

export interface LxSourceConfig {
  name: string;
  type: "music";
  actions: Array<"musicUrl" | "lyric">;
  qualitys: LxAudioQuality[];
}

export interface LxInitedPayload {
  openDevTools?: boolean;
  minHostVersion?: string;
  minAppVersion?: string;
  audioByteCachePolicy?: AudioByteCachePolicy;
  networkPolicy?: PluginNetworkPolicy;
  requestHeaders?: PluginRequestHeaderRule[];
  sources: Record<string, LxSourceConfig>;
}

export interface LxMusicInfo {
  id: string;
  songmid: string;
  hash: string;
  strMediaMid: string;
  name: string;
  singer: string;
  albumName: string;
  albumId: string;
  interval: string;
  source: string;
  meta: {
    songId: string;
    albumName: string;
    picUrl?: string;
    rawPayload?: Record<string, unknown>;
  };
}

export interface LxRequestEvent {
  source: string;
  action: "musicUrl" | "lyric" | string;
  info: {
    type?: LxAudioQuality;
    musicInfo: LxMusicInfo;
  };
}

export type LxMusicUrlResult =
  | string
  | {
      url: string;
      headers?: Record<string, string>;
      type?: LxAudioQuality | AudioQualityTier | string;
      quality?: LxAudioQuality | AudioQualityTier | string;
      expiresInSec?: number;
      isPreview?: boolean;
      cacheControl?: UrlCachePolicy;
      urlCachePolicy?: UrlCachePolicy;
      audioByteCachePolicy?: AudioByteCachePolicy;
      /** Default (`undefined`/`true`) enables bounded chunked `Range` fetching with `200 OK` fallback; set `false` for single unbounded GET. */
      preferChunkedRange?: boolean;
      /** Optional positive chunk size in bytes (clamped to `[256 KiB, 4 MiB]`, default `1 MiB`). */
      chunkSizeBytes?: number;
      mimeType?: string;
      bitrateBps?: number;
      bitrate?: number;
      br?: number;
      bitrateKbps?: number;
      sampleRateHz?: number;
      sampleRate?: number;
      sr?: number;
      bitDepth?: number;
      bitsPerSample?: number;
    };

export interface LxLyricResult {
  lines?: StructuredLyricLine[];
  lyric?: string;
  rawLrc?: string;
  tlyric?: string;
  translation?: string;
  lxlyric?: string;
  rawYrc?: string;
}

export interface LxRequestOptions {
  method?: string;
  headers?: Record<string, string>;
  form?: Record<string, unknown>;
  body?: string | Uint8Array | ArrayBufferView | Record<string, unknown>;
  timeout?: number;
  follow_max?: number;
  withCredentials?: boolean;
  saveResponseCookies?: boolean;
}

export interface LxResponse<T = unknown> {
  statusCode: number;
  statusMessage: string;
  headers: Record<string, string | string[]>;
  body: T;
  raw: string;
}

export interface LxGlobal {
  readonly EVENT_NAMES: LxEventNames;
  readonly version: "2.0.0";
  readonly env: "mobile";
  readonly currentScriptInfo: LxScriptInfo;
  on(
    eventName: "request" | string,
    handler: (event: LxRequestEvent) => Promise<LxMusicUrlResult | LxLyricResult | null> | LxMusicUrlResult | LxLyricResult | null
  ): void;
  send(eventName: "inited", data: LxInitedPayload): Promise<void>;
  send(eventName: string, data?: unknown): Promise<void>;
  request<T = unknown>(
    url: string,
    options: LxRequestOptions | ((err: Error | null, resp: LxResponse<T> | null, body: T | null) => void),
    callback?: (err: Error | null, resp: LxResponse<T> | null, body: T | null) => void
  ): () => void;
  utils: {
    buffer: {
      from(input: string | Uint8Array | ArrayBuffer | ArrayBufferView, encoding?: string): WeiloXBuffer;
      bufToString(buf: Uint8Array | ArrayBuffer | ArrayBufferView | string, encoding?: string): string;
    };
    crypto: {
      aesEncrypt(
        buffer: Uint8Array | string,
        mode: string,
        key: Uint8Array | string,
        iv?: Uint8Array | string
      ): WeiloXBuffer;
      rsaEncrypt(buffer: Uint8Array | string, pemPublicKey: string): WeiloXBuffer;
      randomBytes(size?: number): WeiloXBuffer;
      md5(str: string | Uint8Array): string;
    };
    zlib: {
      inflate(buf: Uint8Array | ArrayBuffer | string): Promise<WeiloXBuffer>;
      deflate(buf: Uint8Array | ArrayBuffer | string): Promise<WeiloXBuffer>;
    };
  };
}

// ============================================================================
// 7. Sandbox Globals, Encrypted Storage, Web API Shims & Built-in Modules
// ============================================================================

export type JsonPrimitive = string | number | boolean | null;
export type JsonValue = JsonPrimitive | JsonValue[] | { [key: string]: JsonValue };

/**
 * Per-plugin Android Keystore AES-256-GCM encrypted KV store (`kv_storage.enc`, `P1-1`).
 *
 * Quotas enforced synchronously in JS and atomically in host:
 * - Max keys: `128` (key length `<= 256` chars)
 * - Per-key serialized UTF-8 size: `<= 64 KiB`
 * - Total serialized UTF-8 size: `<= 256 KiB`
 * - Excluded from Android Auto Backup & Backup v5; wiped on uninstall.
 */
export interface WeiloXStorage {
  get<T extends JsonValue = JsonValue>(key: string): T | null;
  set(key: string, value: JsonValue | undefined): void;
  remove(key: string): void;
  keys(): string[];
}

/**
 * Read-only, host-enforced lookup into the plugin's encrypted `CookieJar` (`env.cookies`).
 * Enforces `networkPolicy` allowlist and RFC 6265 domain/path/`Secure` matching, returning live
 * cookies including values rotated by upstream `Set-Cookie` headers during the current call.
 */
export interface WeiloXCookies {
  /** Returns matching cookie `name -> value` pairs for an allowed URL or domain. */
  get(urlOrDomain: string): Record<string, string>;
  /** Returns matching cookies serialized as a `k1=v1; k2=v2` header string (or `""` if none). */
  getHeader(urlOrDomain: string): string;
}

export interface WeiloXEndpointInfo {
  readonly id: string;
  readonly label: string;
  readonly url: string;
  readonly networkScope: "ANY" | "WIFI_OR_LAN" | "CELLULAR" | "VPN" | string;
  readonly allowInsecureHttp: boolean;
  readonly hasPinnedCert: boolean;
  readonly isPreferred: boolean;
  readonly isActive: boolean;
  readonly status: string;
  readonly latencyMs: number | null;
}

export interface WeiloXNetworkInfo {
  readonly type: "wifi" | "cellular" | "vpn" | "ethernet" | "offline" | "unknown" | string;
  readonly isMetered: boolean;
  readonly label: string;
}

export interface WeiloXEnv {
  readonly os: "android";
  /**
   * Active WeiloX in-app UI language tag (e.g. `"zh-CN"` or `"en"`), dynamically updated whenever
   * the user switches language in Settings without reinstalling plugins.
   */
  readonly language: string;
  /** Effective sanitized session/device browser `User-Agent` (matching `webAuth` login when captured). */
  readonly userAgent: string;
  /** Effective RFC 9110 `Accept-Language` header matching the active session/app locale. */
  readonly acceptLanguage: string;
  /** Base plugin package identifier without any `@<instanceId>` suffix. */
  readonly packageId: string;
  /** Optional instance identifier suffix when running as a multi-instance server/account. */
  readonly instanceId: string | null;
  /** Deep-frozen list of host-ordered user-configured endpoints (best/active endpoint at index 0). */
  readonly endpoints: readonly WeiloXEndpointInfo[];
  /** Frozen host-observed network state. */
  readonly network: WeiloXNetworkInfo;
  /** Reports a non-TLS endpoint reachability/latency outcome back to the host endpoint resolver. */
  reportEndpointOutcome(
    endpointId: string,
    result: { ok: boolean; latencyMs?: number; statusCode?: number; errorCode?: string }
  ): void;
  /** Returns a shallow copy of the plugin's encrypted `userVariables`. */
  getUserVariables(): Record<string, string>;
  /** Encrypted persistent KV store piggybacked on IPC with zero extra round-trips. */
  readonly storage: WeiloXStorage;
  /** Live, `networkPolicy`-scoped read-only lookup into the plugin's encrypted `CookieJar`. */
  readonly cookies: WeiloXCookies;
  /**
   * Translates `text` (plain key or `@i18n:<key>`) against `locales/<lang>.json` / `module.exports.i18n`
   * for the active `env.language`, interpolating `{param}` placeholders.
   */
  t(text: string, params?: Record<string, string | number | boolean | null | undefined>): string;
  /**
   * Translates `text` (plain key or `@i18n:<key>`) with an explicit fallback string if the key is
   * absent from the active locale dictionary, interpolating `{param}` placeholders.
   */
  t(
    text: string,
    fallback: string,
    params?: Record<string, string | number | boolean | null | undefined>
  ): string;
}

export interface WeiloXAbortSignal {
  readonly aborted: boolean;
  readonly reason: unknown;
  onabort: ((event: { type: "abort"; target: WeiloXAbortSignal }) => void) | null;
  addEventListener(
    type: "abort",
    listener: (event: { type: "abort"; target: WeiloXAbortSignal }) => void,
    options?: boolean | { once?: boolean }
  ): void;
  removeEventListener(
    type: "abort",
    listener: (event: { type: "abort"; target: WeiloXAbortSignal }) => void
  ): void;
  throwIfAborted(): void;
}

export interface WeiloXAbortSignalConstructor {
  new (): WeiloXAbortSignal;
  abort(reason?: unknown): WeiloXAbortSignal;
  timeout(ms: number): WeiloXAbortSignal;
}

export interface WeiloXAbortController {
  readonly signal: WeiloXAbortSignal;
  abort(reason?: unknown): void;
}

export type WeiloXHeadersInit =
  | WeiloXHeaders
  | Array<[string, string]>
  | Record<string, string | string[] | undefined>;

export interface WeiloXHeaders extends Iterable<[string, string]> {
  append(name: string, value: string): void;
  set(name: string, value: string): void;
  get(name: string): string | null;
  getSetCookie(): string[];
  has(name: string): boolean;
  delete(name: string): void;
  forEach(callback: (value: string, key: string, headers: WeiloXHeaders) => void, thisArg?: unknown): void;
  entries(): IterableIterator<[string, string]>;
  keys(): IterableIterator<string>;
  values(): IterableIterator<string>;
}

export interface WeiloXResponse {
  readonly status: number;
  readonly statusText: string;
  readonly ok: boolean;
  readonly url: string;
  readonly redirected: boolean;
  readonly type: string;
  readonly headers: WeiloXHeaders;
  readonly bodyUsed: boolean;
  text(): Promise<string>;
  json<T = unknown>(): Promise<T>;
  arrayBuffer(): Promise<ArrayBuffer>;
  bytes(): Promise<Uint8Array>;
  clone(): WeiloXResponse;
}

export interface WeiloXFetchInit {
  method?: string;
  headers?: WeiloXHeadersInit;
  body?: string | URLSearchParams | ArrayBuffer | ArrayBufferView | null;
  /** `"omit"` disables CookieJar injection & saving; `"include"` enables both (default: send unless Cookie is `""`). */
  credentials?: "omit" | "include" | "same-origin";
  redirect?: "follow" | "manual";
  signal?: WeiloXAbortSignal;
  /** Clamped by host to `500..15000 ms` (default `10000 ms`). */
  timeout?: number;
}

export interface WeiloXBuffer extends Uint8Array {
  toString(encoding?: "utf8" | "utf-8" | "hex" | "base64" | "base64url" | "latin1" | "binary" | "ascii"): string;
  write(str: string, offset?: number, length?: number, encoding?: string): number;
  copy(target: Uint8Array, targetStart?: number, sourceStart?: number, sourceEnd?: number): number;
  equals(other: Uint8Array): boolean;
  readUInt16BE(offset?: number): number;
  readUInt16LE(offset?: number): number;
  readUInt32BE(offset?: number): number;
  readUInt32LE(offset?: number): number;
  readInt32BE(offset?: number): number;
  readInt32LE(offset?: number): number;
  writeUInt32BE(value: number, offset?: number): number;
  writeUInt32LE(value: number, offset?: number): number;
}

export interface WeiloXAxiosConfig {
  url?: string;
  baseURL?: string;
  method?: string;
  headers?: Record<string, string>;
  params?: Record<string, unknown> | URLSearchParams;
  data?: unknown;
  responseType?: "json" | "text" | "arraybuffer" | "bytes" | "uint8array";
  timeout?: number;
  maxRedirects?: number;
  validateStatus?: (status: number) => boolean;
  /** `false` disables CookieJar injection and defaults `saveResponseCookies` to `false`. */
  withCredentials?: boolean;
  saveResponseCookies?: boolean;
  signal?: WeiloXAbortSignal;
}

export interface WeiloXAxiosResponse<T = unknown> {
  data: T;
  status: number;
  statusText: string;
  headers: Record<string, string | string[]>;
  config: WeiloXAxiosConfig;
  request: {
    responseURL: string;
    res: { responseUrl: string };
  };
}

export interface WeiloXAxiosInstance {
  <T = unknown>(urlOrConfig: string | WeiloXAxiosConfig, config?: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  defaults: WeiloXAxiosConfig;
  request<T = unknown>(config: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  get<T = unknown>(url: string, config?: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  delete<T = unknown>(url: string, config?: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  head<T = unknown>(url: string, config?: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  options<T = unknown>(url: string, config?: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  post<T = unknown>(url: string, data?: unknown, config?: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  put<T = unknown>(url: string, data?: unknown, config?: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  patch<T = unknown>(url: string, data?: unknown, config?: WeiloXAxiosConfig): Promise<WeiloXAxiosResponse<T>>;
  create(defaults?: WeiloXAxiosConfig): WeiloXAxiosInstance;
  isAxiosError(err: unknown): boolean;
  default: WeiloXAxiosInstance;
}

declare global {
  const env: WeiloXEnv;
  const lx: LxGlobal;
  /**
   * Sandbox console captured per evaluation (up to 64 lines, 1024 chars/line) and forwarded into
   * WeiloX's privacy-redacted Plugin Runtime Diagnostic Log (exportable in Plugin Detail & Settings).
   */
  const console: {
    log(...args: unknown[]): void;
    info(...args: unknown[]): void;
    warn(...args: unknown[]): void;
    error(...args: unknown[]): void;
    debug(...args: unknown[]): void;
  };
  /** Current module's POSIX path inside a multi-file `.zip` package (e.g. `"src/catalog.js"`). */
  const __filename: string;
  /** Current module's POSIX directory inside a multi-file `.zip` package (e.g. `"src"`). */
  const __dirname: string;

  /**
   * Web Fetch shim backed by the host proxy (`networkPolicy` & per-eval cancellation isolated).
   * Treats HLS/DASH playlist MIME types (`application/vnd.apple.mpegurl`, `application/x-mpegurl`,
   * `audio/mpegurl`, `audio/x-mpegurl`, `application/dash+xml`) as UTF-8 text responses.
   */
  function fetch(
    input: string | URL | { url: string; [key: string]: unknown },
    init?: WeiloXFetchInit
  ): Promise<WeiloXResponse>;

  const Headers: {
    new (init?: WeiloXHeadersInit): WeiloXHeaders;
  };

  const Response: {
    new (
      body?: string | ArrayBuffer | ArrayBufferView | null,
      init?: {
        status?: number;
        statusText?: string;
        url?: string;
        redirected?: boolean;
        type?: string;
        headers?: WeiloXHeadersInit;
      }
    ): WeiloXResponse;
  };

  const AbortSignal: WeiloXAbortSignalConstructor;
  const AbortController: { new (): WeiloXAbortController };

  function require(id: "axios"): WeiloXAxiosInstance;
  function require(
    id:
      | "crypto-js"
      | "crypto-js/md5"
      | "crypto-js/sha1"
      | "crypto-js/sha256"
      | "crypto-js/sha512"
      | "crypto-js/hmac-md5"
      | "crypto-js/hmac-sha1"
      | "crypto-js/hmac-sha256"
      | "crypto-js/hmac-sha512"
      | "crypto-js/aes"
      | "crypto-js/enc-utf8"
      | "crypto-js/enc-hex"
      | "crypto-js/enc-base64"
      | "crypto-js/enc-latin1"
      | "crypto-js/mode-cbc"
      | "crypto-js/mode-ecb"
      | "crypto-js/mode-ctr"
      | "crypto-js/pad-pkcs7"
      | "crypto-js/pad-nopadding"
      | "crypto-js/pad-zeropadding"
      | "cheerio"
      | "qs"
      | "querystring"
      | "he"
      | "dayjs"
      | "big-integer"
      | "buffer"
      | "url"
  ): any;
  /** Relative CommonJS module import inside multi-file `.zip` packages (`.js`, `.cjs`, `.json`, `/index.js`). */
  function require(relativePath: `./${string}` | `../${string}`): any;
}
