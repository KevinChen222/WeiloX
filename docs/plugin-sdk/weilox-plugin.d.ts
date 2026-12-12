/**
 * WeiloX Community Plugin SDK — TypeScript / JSDoc Type Declarations (v2.0.35)
 *
 * Clean-room type definitions matching WeiloX `:core:source` and `:core:plugin-runtime` v2.0.35
 * (`isolatedProcess` QuickJS ES2020+ sandbox, supporting both multi-file `.zip`/`.wlxplugin`
 * modular plugin packages with `plugin.json` + relative `require('./...')` and classic single-file `.js` scripts).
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
 * Pack a modular plugin folder into a distributable `.zip`:
 *   ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip
 */

// ============================================================================
// 1. Common Types, Policies, Security & Error Codes
// ============================================================================

export type PluginSearchType = "music" | "album" | "artist" | "sheet";

export type MusicFreeQuality = "low" | "standard" | "high" | "super";

export type AudioQualityTier = "low" | "standard" | "high" | "lossless" | "hires";

export type LxAudioQuality = "128k" | "320k" | "flac" | "flac24bit";

export type UrlCachePolicy = "allow" | "no-store" | "no_store";

export type AudioByteCachePolicy = "allow" | "no-store" | "no_store";

export type PluginRequestHeaderKind = "image" | "audio";

export type PluginVariableType = "text" | "password" | "boolean" | "select";

export type PluginCollectionType = "sheet" | "album" | "artist";

export type PluginQrStatus = "WAITING" | "SCANNED" | "EXPIRED" | "AUTHORIZED" | "ERROR";

export type PluginErrorCode =
  | "AUTH_REQUIRED"
  | "AUTH_EXPIRED"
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
 * Throw an `Error` with `err.code = "AUTH_EXPIRED"` or `"SETUP_REQUIRED"` so host UI surfaces
 * one-tap sign-in or plugin parameter remediation actions.
 */
export interface PluginError extends Error {
  code: PluginErrorCode;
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
 */
export interface PluginRequestPolicy {
  /** Clamped by host to `1..8` (default `3`). */
  maxConcurrentRequests?: number;
  /** Clamped by host to `0..5000` ms (default `0`). */
  minRequestIntervalMs?: number;
  /** Honors HTTP 429 `Retry-After` up to `10,000 ms` (default `true`). */
  respectRetryAfter?: boolean;
  /** Explicitly overrides `SourceCapabilities.supportsPreload` (next-track stream preloading). */
  allowPreload?: boolean | null;
  /** Explicitly overrides `SourceCapabilities.supportsDownload` (offline downloads). */
  allowDownload?: boolean | null;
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
  /** Control kind: `"text"` (default), `"password"`, `"boolean"`, or `"select"`. */
  type?: PluginVariableType;
  /** Allowed choices when `type === "select"`. Strings are normalized to `{ value, label }`. */
  options?: Array<PluginVariableOption | string>;
  /** Optional HTTPS-only helper link (`https://...`); non-HTTPS URLs are ignored. */
  helpUrl?: string;
  /** Alias for `helpUrl`. */
  link?: string;
}

export interface PluginWebAuthSpec {
  loginUrl: string;
  userAgent?: string;
  /** Prefer a single root parent domain (e.g. `["example.com"]`) to avoid duplicate cookies. */
  cookieDomains?: string[];
  requiredCookies?: string[];
  captureCookies?: string[];
  targetCookieVariable?: string;
  hint?: string;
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
  year?: number;
  qualities?: Array<AudioQualityTier | MusicFreeQuality | LxAudioQuality | string> | Record<string, unknown>;
  qualitys?: Array<AudioQualityTier | MusicFreeQuality | LxAudioQuality | string> | Record<string, unknown>;
  recommendReason?: string;
  reason?: string;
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
  artwork?: string;
  coverImg?: string;
  picUrl?: string;
  date?: string;
  year?: number;
  worksNum?: number;
  songCount?: number;
  description?: string;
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
  [extra: string]: unknown;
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
  albumItem?: Partial<AlbumItem>;
  musicList?: MusicItem[];
  data?: MusicItem[];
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

export interface MediaSourceOptions {
  /** Requested ceiling tier (`"low"` | `"standard"` | `"high"` | `"lossless"` | `"hires"`). */
  qualityTier: AudioQualityTier;
  /** Alias matching `qualityTier`. */
  maxTier: AudioQualityTier;
}

export interface MediaSourceResult {
  url: string;
  /** Explicit stream headers override declarative `requestHeaders` (`kinds: ["audio"]`). */
  headers?: Record<string, string>;
  /** Preview clips (`true`) always bypass Media3 `SimpleCache`. */
  isPreview?: boolean;
  /** Controls ephemeral URL cache reuse; decoupled from `audioByteCachePolicy`. */
  cacheControl?: UrlCachePolicy;
  urlCachePolicy?: UrlCachePolicy;
  /** Controls disk `SimpleCache` persistence for full non-preview audio bytes (default `"allow"`). */
  audioByteCachePolicy?: AudioByteCachePolicy;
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
  words?: StructuredLyricWord[];
}

export interface LyricResult {
  /** Highest-priority structured word-timed JSON lines (millisecond timestamps). */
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
  requestHeaders?: PluginRequestHeaderRule[];
  userVariables?: PluginUserVariableSpec[];
  webAuth?: PluginWebAuthSpec;
  qrAuth?: Pick<PluginQrAuthSpec, "pollIntervalMs" | "hint">;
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
  /** Minimum compatible WeiloX host version (SemVer, e.g. `"2.0.32"`). */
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
  supportedSearchType?: PluginSearchType[];
  /** Inline multi-locale dictionary (`zh-CN`, `zh-TW`, `en`, ...). */
  i18n?: PluginI18nCatalog;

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
    type: PluginSearchType
  ): Promise<PaginatedResult<MusicItem | AlbumItem | ArtistItem | SheetItem>> | PaginatedResult<MusicItem | AlbumItem | ArtistItem | SheetItem>;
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
   */
  getArtistWorks?(
    artistItem: ArtistItem,
    page: number,
    type: "music" | "album"
  ): Promise<PaginatedResult<MusicItem | AlbumItem>> | PaginatedResult<MusicItem | AlbumItem>;
  importMusicSheet?(
    urlLike: string
  ): Promise<MusicItem[] | MusicSheetInfoResult> | MusicItem[] | MusicSheetInfoResult;
  importMusicItem?(urlLike: string): Promise<MusicItem> | MusicItem;

  // --- Playback Stream & Lyrics ---
  getMediaSource?(
    musicItem: MusicItem,
    quality: MusicFreeQuality,
    options?: MediaSourceOptions
  ): Promise<MediaSourceResult | null | undefined> | MediaSourceResult | null | undefined;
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

  // --- Account Mutations ---
  setSongLiked?(
    musicItem: MusicItem,
    liked: boolean
  ): Promise<boolean | MutationResult> | boolean | MutationResult;
  checkCollectionSaved?(
    type: PluginCollectionType,
    item: { id: string; [extra: string]: unknown }
  ): Promise<boolean | { saved?: boolean; isSub?: boolean; followed?: boolean; subscribed?: boolean }>
    | boolean
    | { saved?: boolean; isSub?: boolean; followed?: boolean; subscribed?: boolean };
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
    musicItems: MusicItem[]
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

export interface WeiloXEnv {
  readonly os: "android";
  /** Normalized device language tag (e.g. `"zh-CN"`, `"zh-TW"`, `"en"`). */
  readonly language: string;
  /** Returns a shallow copy of the plugin's encrypted `userVariables`. */
  getUserVariables(): Record<string, string>;
  /** Encrypted persistent KV store piggybacked on IPC with zero extra round-trips. */
  readonly storage: WeiloXStorage;
  /** Translates `text` against `module.exports.i18n` for `env.language`, interpolating `{param}` placeholders. */
  t(text: string, params?: Record<string, string | number | boolean | null | undefined>): string;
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
  responseType?: "json" | "text" | "arraybuffer";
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
  /** Current module's POSIX path inside a multi-file `.zip` package (e.g. `"src/catalog.js"`). */
  const __filename: string;
  /** Current module's POSIX directory inside a multi-file `.zip` package (e.g. `"src"`). */
  const __dirname: string;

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
