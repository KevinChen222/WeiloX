/**
 * WeiloX Clean-Room Full-Capability Demo Plugin (Zero-Network Synthetic Data)
 *
 * Demonstrates every WeiloX v2.0.32 plugin runtime capability with 100% synthetic
 * `*.example.com` data and zero outbound network calls:
 * - `minHostVersion` SemVer gating (`"2.0.32"`)
 * - Enforced `networkPolicy` allowlist + SSRF protection (`allowPrivateNetwork: false`)
 * - Declarative `requestHeaders` (`image` / `audio`) with `{var:*}` and `{storage:*}` templates
 * - `{size}` cover artwork URL templating
 * - Typed `userVariables` (`password`, `select`, `boolean`, `text`) + HTTPS `helpUrl` + `SETUP_REQUIRED`
 * - Keystore-encrypted `env.storage` KV persistence across stateless sandbox calls
 * - Inline `i18n` (`zh-CN` / `en`) + `env.language` / `env.t(key, params)`
 * - Multi-page `getArtistWorks(artistItem, page, "album" | "music")` discography pagination
 * - Structured word-timed JSON lyrics (`lines` with `words` + `translation`)
 * - `getSearchSuggestions`, `renamePlaylist`, `reorderPlaylistTracks`, account library & daily recommend
 *
 * Verify locally inside WeiloX's real JVM QuickJS sandbox:
 *   ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin.js
 */
"use strict";

const IMG_BASE = "https://img.example.com";
const CDN_BASE = "https://cdn.example.com";
const API_BASE = "https://api.example.com";

function createPluginError(code, message) {
  const err = new Error(message || code);
  err.code = code;
  return err;
}

function safeEnv() {
  if (typeof env !== "undefined" && env) return env;
  const fallbackStore = {};
  return {
    os: "android",
    language: "en",
    getUserVariables: function () { return {}; },
    storage: {
      get: function (k) { return Object.prototype.hasOwnProperty.call(fallbackStore, k) ? fallbackStore[k] : null; },
      set: function (k, v) { if (v === undefined) delete fallbackStore[k]; else fallbackStore[k] = v; },
      remove: function (k) { delete fallbackStore[k]; },
      keys: function () { return Object.keys(fallbackStore); }
    },
    t: function (text) { return String(text); }
  };
}

function tr(key, params) {
  return safeEnv().t(key, params);
}

function coverTemplate(slug) {
  return IMG_BASE + "/covers/" + slug + ".jpg?w={size}&h={size}";
}

function ensureDeviceId() {
  const store = safeEnv().storage;
  let deviceId = store.get("deviceId");
  if (!deviceId) {
    deviceId = "demo-device-v2032";
    store.set("deviceId", deviceId);
  }
  return String(deviceId);
}

// ============================================================================
// Synthetic Catalog Fixtures (Zero Network, 100% Clean-Room)
// ============================================================================

const DEMO_ARTISTS = [
  {
    id: "ar_aurora",
    name: "Aurora Synth",
    avatar: coverTemplate("artist-aurora"),
    albumNum: 6,
    albumCount: 6,
    worksNum: 6
  },
  {
    id: "ar_harbor",
    name: "Harbor Echoes",
    avatar: coverTemplate("artist-harbor"),
    albumNum: 2,
    albumCount: 2,
    worksNum: 2
  }
];

const DEMO_ALBUMS = [
  {
    id: "al_aurora_1",
    title: "Glass Horizon",
    artist: "Aurora Synth / Harbor Echoes",
    artistId: "ar_aurora",
    artists: [
      { id: "ar_aurora", name: "Aurora Synth" },
      { id: "ar_harbor", name: "Harbor Echoes" }
    ],
    albumArtists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    artwork: coverTemplate("al-aurora-1"),
    originalReleaseDate: "2026-03-15",
    date: "2026-03-15",
    year: 2026,
    worksNum: 4,
    durationSec: 870,
    genres: ["Electronic", "Ambient"],
    releaseTypes: ["album"],
    isExplicit: true,
    copyright: "℗ 2026 Aurora Synth Recordings\n© 2026 Horizon Sound Collective",
    recordLabel: "Aurora Synth Recordings",
    releaseVersion: "Deluxe Hi-Res Master",
    catalogNumber: "ASR-2026-001",
    musicBrainzId: "00000000-0000-4000-8000-000000000101",
    discTitles: { "1": "Disc 1 — Horizon Suite", "2": "Disc 2 — Studio Sessions" },
    description: "Synthetic flagship Hi-Res demo album crafted for multi-disc and editorial metadata verification.\n\nBlends analog polyphonic arpeggios with intimate acoustic reflections across two distinct studio sessions."
  },
  {
    id: "al_aurora_2",
    title: "Midnight Refraction",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    artwork: coverTemplate("al-aurora-2"),
    date: "2025-09-20",
    year: 2025,
    worksNum: 2,
    genres: ["Electronic"],
    releaseTypes: ["ep"],
    isExplicit: false,
    pLine: "℗ 2025 Aurora Synth Recordings",
    cLine: "© 2025 Aurora Synth Recordings",
    recordLabels: ["Aurora Synth Recordings", "Midnight Analog"],
    edition: "Extended EP",
    editorialNotes: {
      standard: "Recorded during late-autumn modular sessions.\n\nExplores sparse polyrhythms and warm tape saturation.",
      short: "Late-autumn modular EP."
    }
  },
  {
    id: "al_aurora_3",
    title: "Northern Pulse",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    artwork: coverTemplate("al-aurora-3"),
    date: "2024-11-08",
    year: 2024,
    worksNum: 2,
    genres: ["Electronic"],
    releaseTypes: ["single"],
    company: "Northern Sound Labs",
    description: "Page-1 synthetic album #3 with unspecified explicit status."
  },
  {
    id: "al_aurora_4",
    title: "Prism Resonance",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    artwork: coverTemplate("al-aurora-4"),
    date: "2023-06-12",
    year: 2023,
    worksNum: 2,
    genres: ["Electronic", "Synthwave"],
    isCompilation: true,
    releaseTypes: ["compilation"],
    explicitStatus: "clean",
    publisher: "Prism Collective",
    description: "Page-1 synthetic compilation anthology."
  },
  {
    id: "al_aurora_5",
    title: "Silver Solitude",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    artwork: coverTemplate("al-aurora-5"),
    date: "2022-04-02",
    year: 2022,
    worksNum: 2,
    genres: ["Ambient"],
    releaseTypes: ["album"],
    description: "Page-2 synthetic album proving multi-page artist album pagination."
  },
  {
    id: "al_aurora_6",
    title: "First Dawn (Archive Edition)",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    artwork: coverTemplate("al-aurora-6"),
    date: "2021-01-19",
    year: 2021,
    worksNum: 2,
    genres: ["Electronic"],
    releaseTypes: ["album"],
    contentRating: "explicit",
    copyrightText: "℗ 2021 Aurora Archive",
    version: "Archive Edition",
    description: "Page-2 classic catalog album."
  },
  {
    id: "al_harbor_1",
    title: "Tidewater Signals",
    artist: "Harbor Echoes",
    artistId: "ar_harbor",
    artists: [{ id: "ar_harbor", name: "Harbor Echoes" }],
    artwork: coverTemplate("al-harbor-1"),
    date: "2025-07-04",
    year: 2025,
    worksNum: 2,
    description: "Ambient acoustic synthetic album."
  },
  {
    id: "al_harbor_2",
    title: "Lantern Pier",
    artist: "Harbor Echoes",
    artistId: "ar_harbor",
    artists: [{ id: "ar_harbor", name: "Harbor Echoes" }],
    artwork: coverTemplate("al-harbor-2"),
    date: "2024-02-14",
    year: 2024,
    worksNum: 1,
    description: "Acoustic late-night sessions."
  }
];

const DEMO_TRACKS = [
  {
    id: "tr_101",
    title: "Refraction Overture",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    album: "Glass Horizon",
    albumId: "al_aurora_1",
    artwork: coverTemplate("al-aurora-1"),
    duration: 214,
    trackNumber: 1,
    discNumber: 1,
    year: 2026,
    isExplicit: true,
    qualities: ["hires", "lossless", "high", "standard"],
    recommendReason: "Hi-Res Demo Pick",
    mediaKey: "aurora-101",
    lxSource: "example"
  },
  {
    id: "tr_102",
    title: "Velvet Drift",
    artist: "Aurora Synth / Harbor Echoes",
    artistId: "ar_aurora",
    artists: [
      { id: "ar_aurora", name: "Aurora Synth" },
      { id: "ar_harbor", name: "Harbor Echoes" }
    ],
    album: "Glass Horizon",
    albumId: "al_aurora_1",
    artwork: coverTemplate("al-aurora-1"),
    duration: 248,
    trackNumber: 2,
    discNumber: 1,
    year: 2026,
    isExplicit: false,
    qualities: ["hires", "lossless", "high", "standard"],
    recommendReason: "Word-Timed Lyrics Showcase",
    mediaKey: "aurora-102",
    lxSource: "example"
  },
  {
    id: "tr_103",
    title: "Clear Signal",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    album: "Glass Horizon",
    albumId: "al_aurora_1",
    artwork: coverTemplate("al-aurora-1"),
    duration: 196,
    trackNumber: 3,
    discNumber: 1,
    year: 2026,
    explicitStatus: "clean",
    qualities: ["lossless", "high", "standard"],
    mediaKey: "aurora-103",
    lxSource: "example"
  },
  {
    id: "tr_104",
    title: "Nightfall Prism",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    album: "Midnight Refraction",
    albumId: "al_aurora_2",
    artwork: coverTemplate("al-aurora-2"),
    duration: 230,
    trackNumber: 1,
    year: 2025,
    qualities: ["hires", "lossless", "high", "standard"],
    mediaKey: "aurora-104",
    lxSource: "example"
  },
  {
    id: "tr_105",
    title: "Silver Solitude Theme",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    album: "Silver Solitude",
    albumId: "al_aurora_5",
    artwork: coverTemplate("al-aurora-5"),
    duration: 262,
    trackNumber: 1,
    year: 2022,
    qualities: ["lossless", "high", "standard"],
    mediaKey: "aurora-105",
    lxSource: "example"
  },
  {
    id: "tr_106",
    title: "First Dawn Prelude",
    artist: "Aurora Synth",
    artistId: "ar_aurora",
    artists: [{ id: "ar_aurora", name: "Aurora Synth" }],
    album: "First Dawn (Archive Edition)",
    albumId: "al_aurora_6",
    artwork: coverTemplate("al-aurora-6"),
    duration: 205,
    trackNumber: 1,
    year: 2021,
    qualities: ["high", "standard"],
    mediaKey: "aurora-106",
    lxSource: "example"
  },
  {
    id: "tr_201",
    title: "Harbor Lights",
    artist: "Harbor Echoes",
    artistId: "ar_harbor",
    artists: [{ id: "ar_harbor", name: "Harbor Echoes" }],
    album: "Tidewater Signals",
    albumId: "al_harbor_1",
    artwork: coverTemplate("al-harbor-1"),
    duration: 221,
    trackNumber: 1,
    year: 2025,
    qualities: ["hires", "lossless", "high", "standard"],
    recommendReason: "Acoustic Reference",
    mediaKey: "harbor-201",
    lxSource: "example"
  },
  {
    id: "tr_202",
    title: "Lantern Glow",
    artist: "Harbor Echoes",
    artistId: "ar_harbor",
    artists: [{ id: "ar_harbor", name: "Harbor Echoes" }],
    album: "Lantern Pier",
    albumId: "al_harbor_2",
    artwork: coverTemplate("al-harbor-2"),
    duration: 189,
    trackNumber: 1,
    year: 2024,
    qualities: ["lossless", "high", "standard"],
    mediaKey: "harbor-202",
    lxSource: "example"
  },
  {
    id: "tr_107",
    title: "Horizon Acoustic Sketch",
    artist: "Aurora Synth / Harbor Echoes",
    artistId: "ar_aurora",
    artists: [
      { id: "ar_aurora", name: "Aurora Synth" },
      { id: "ar_harbor", name: "Harbor Echoes" }
    ],
    album: "Glass Horizon",
    albumId: "al_aurora_1",
    artwork: coverTemplate("al-aurora-1"),
    duration: 212,
    trackNumber: 1,
    discNumber: 2,
    year: 2026,
    isExplicit: false,
    qualities: ["hires", "lossless", "high", "standard"],
    mediaKey: "aurora-107",
    lxSource: "example"
  }
];

const DEMO_SHEETS = [
  {
    id: "pl_featured_1",
    title: "Studio Reference Essentials",
    coverImg: coverTemplate("pl-featured-1"),
    description: "Curated clean-room Hi-Res demo playlist.",
    artist: "WeiloX SDK",
    worksNum: 4,
    trackIds: ["tr_101", "tr_102", "tr_201", "tr_104"]
  },
  {
    id: "pl_featured_2",
    title: "Late Night Acoustics",
    coverImg: coverTemplate("pl-featured-2"),
    description: "Warm synthetic acoustic sessions.",
    artist: "WeiloX SDK",
    worksNum: 3,
    trackIds: ["tr_201", "tr_202", "tr_105"]
  }
];

// ============================================================================
// Persistent Synthetic State Helpers (Backed by Encrypted `env.storage`)
// ============================================================================

function loadState() {
  const store = safeEnv().storage;
  const likedIds = store.get("likedIds");
  const savedAlbums = store.get("savedAlbums");
  const followedArtists = store.get("followedArtists");
  const savedSheets = store.get("savedSheets");
  const createdPlaylists = store.get("createdPlaylists");
  return {
    likedIds: Array.isArray(likedIds) ? likedIds.slice() : ["tr_101", "tr_201"],
    savedAlbums: Array.isArray(savedAlbums) ? savedAlbums.slice() : ["al_aurora_1", "al_harbor_1"],
    followedArtists: Array.isArray(followedArtists) ? followedArtists.slice() : ["ar_aurora"],
    savedSheets: Array.isArray(savedSheets) ? savedSheets.slice() : ["pl_featured_1"],
    createdPlaylists: Array.isArray(createdPlaylists)
      ? createdPlaylists.slice()
      : [
          {
            id: "pl_user_1",
            title: "My Demo Mix",
            coverImg: coverTemplate("pl-user-1"),
            description: "Editable synthetic playlist supporting rename and reorder.",
            artist: "Demo Listener",
            isPrivate: false,
            trackIds: ["tr_101", "tr_102", "tr_103"]
          }
        ]
  };
}

function saveStateKey(key, value) {
  safeEnv().storage.set(key, value);
}

function findTrackById(id) {
  for (let i = 0; i < DEMO_TRACKS.length; i++) {
    if (DEMO_TRACKS[i].id === String(id)) return DEMO_TRACKS[i];
  }
  return null;
}

function toPublicSheet(pl) {
  return {
    id: pl.id,
    title: pl.title,
    coverImg: pl.coverImg || coverTemplate("pl-default"),
    description: pl.description || "",
    artist: pl.artist || "Demo Listener",
    worksNum: Array.isArray(pl.trackIds) ? pl.trackIds.length : Number(pl.worksNum || 0),
    isPrivate: Boolean(pl.isPrivate)
  };
}

function paginate(items, page, pageSize) {
  const p = Math.max(1, Number(page) || 1);
  const start = (p - 1) * pageSize;
  const slice = items.slice(start, start + pageSize);
  return {
    isEnd: start + pageSize >= items.length,
    data: slice
  };
}

function matchesQuery(text, query) {
  if (!query) return true;
  return String(text || "").toLowerCase().indexOf(String(query).toLowerCase()) >= 0;
}

/** @type {import('./weilox-plugin').WeiloXPlugin} */
module.exports = {
  platform: "WeiloX SDK Demo",
  author: "WeiloX Community SDK",
  version: "2.0.32",
  description: "plugin.description",
  srcUrl: API_BASE + "/plugins/weilox-sdk-demo.js",
  minHostVersion: "2.0.32",
  cacheControl: "no-store",
  audioByteCachePolicy: "allow",

  // P0-1: Strict host allowlist covering 100% of referenced domains; private networks blocked (SSRF-safe).
  networkPolicy: {
    allowedHosts: [
      "example.com",
      "api.example.com",
      "cdn.example.com",
      "img.example.com",
      "auth.example.com",
      "docs.example.com"
    ],
    allowPrivateNetwork: false
  },

  // P0-2: Declarative image/audio headers with lazy `{var:*}` and `{storage:*}` resolution.
  requestHeaders: [
    {
      hosts: ["img.example.com"],
      kinds: ["image"],
      headers: {
        Referer: API_BASE + "/",
        "X-Demo-Region": "{var:region}"
      }
    },
    {
      hosts: ["cdn.example.com"],
      kinds: ["audio"],
      headers: {
        Referer: API_BASE + "/",
        Authorization: "Bearer {var:apiToken}",
        "X-Device-Id": "{storage:deviceId}"
      }
    }
  ],

  requestPolicy: {
    maxConcurrentRequests: 3,
    minRequestIntervalMs: 100,
    respectRetryAfter: true,
    allowPreload: true,
    allowDownload: true
  },

  supportedSearchType: ["music", "album", "artist", "sheet"],

  // P2-2: Inline multi-language dictionary (`zh-CN` & `en`).
  i18n: {
    "zh-CN": {
      "plugin.description": "WeiloX v2.0.32 全能力净室示例插件（零网络合成数据，可用于开发调试与契约自测）",
      "var.apiToken.name": "示例 API 令牌",
      "var.apiToken.hint": "选填；开启下方「强制令牌校验」后未填写将演示 SETUP_REQUIRED 跳转",
      "var.region.name": "演示线路区域",
      "var.region.hint": "演示 SELECT 枚举控件与声明式请求头 {var:region}",
      "var.region.global": "全球默认（Global）",
      "var.region.east": "东亚节点（East）",
      "var.requireToken.name": "强制令牌校验（演示 SETUP_REQUIRED）",
      "var.requireToken.hint": "开启后若未填 API 令牌，起播时抛出 SETUP_REQUIRED 引导配置参数",
      "var.displayTag.name": "自定义签名标签",
      "var.displayTag.hint": "演示普通 TEXT 文本输入",
      "auth.web.hint": "示例隔离 WebView 登录说明（纯演示配置）",
      "auth.qr.hint": "演示端侧本地二维码与三步状态机轮询（零网络模拟授权）",
      "daily.title": "每日推荐",
      "daily.subtitle": "示例合成账号每日精选（当前语言：{lang}）",
      "err.setup": "请先在插件参数中填写「示例 API 令牌」，或关闭强制令牌校验。"
    },
    en: {
      "plugin.description": "WeiloX v2.0.32 full-capability clean-room demo plugin (zero-network synthetic catalog)",
      "var.apiToken.name": "Demo API Token",
      "var.apiToken.hint": "Optional; leave empty with strict token check enabled to test SETUP_REQUIRED",
      "var.region.name": "Demo Region",
      "var.region.hint": "Demonstrates SELECT control and declarative header {var:region}",
      "var.region.global": "Global Default",
      "var.region.east": "East Node",
      "var.requireToken.name": "Require API Token (SETUP_REQUIRED demo)",
      "var.requireToken.hint": "When enabled without a token, getMediaSource throws SETUP_REQUIRED",
      "var.displayTag.name": "Custom Tag",
      "var.displayTag.hint": "Demonstrates standard TEXT variable input",
      "auth.web.hint": "Example isolated WebView login hint (synthetic demo config)",
      "auth.qr.hint": "Demonstrates local QR rendering and stateless 3-step polling (offline simulation)",
      "daily.title": "Daily Picks",
      "daily.subtitle": "Synthetic daily mix for your demo account (locale: {lang})",
      "err.setup": "Please configure Demo API Token in plugin parameters or disable strict token check."
    }
  },

  // P0-3: Typed `userVariables` (`password`, `select`, `boolean`, `text`) + HTTPS `helpUrl`.
  userVariables: [
    {
      key: "apiToken",
      name: "var.apiToken.name",
      hint: "var.apiToken.hint",
      type: "password",
      secret: true,
      helpUrl: "https://docs.example.com/plugin-tokens"
    },
    {
      key: "region",
      name: "var.region.name",
      hint: "var.region.hint",
      type: "select",
      options: [
        { value: "global", label: "var.region.global" },
        { value: "east", label: "var.region.east" }
      ]
    },
    {
      key: "requireTokenForStream",
      name: "var.requireToken.name",
      hint: "var.requireToken.hint",
      type: "boolean"
    },
    {
      key: "displayTag",
      name: "var.displayTag.name",
      hint: "var.displayTag.hint",
      type: "text"
    }
  ],

  webAuth: {
    loginUrl: "https://auth.example.com/login",
    cookieDomains: ["example.com"],
    requiredCookies: ["demo_session"],
    captureCookies: ["demo_session"],
    hint: "auth.web.hint"
  },

  qrAuth: {
    pollIntervalMs: 1500,
    hint: "auth.qr.hint",
    async createQr() {
      const key = "demo_qr_" + Date.now();
      safeEnv().storage.set("qrPollStep", 0);
      return {
        key: key,
        qrUrl: "https://auth.example.com/qr?key=" + encodeURIComponent(key),
        expiresInSec: 180
      };
    },
    async pollQr(key) {
      const store = safeEnv().storage;
      const step = Number(store.get("qrPollStep") || 0) + 1;
      store.set("qrPollStep", step);
      if (step === 1) {
        return { status: "WAITING", message: "Waiting for synthetic scan (" + key + ")" };
      }
      if (step === 2) {
        return {
          status: "SCANNED",
          message: "Scanned — confirming...",
          account: {
            nickname: "Demo Listener",
            avatarUrl: IMG_BASE + "/avatars/demo.jpg?w=240&h=240"
          }
        };
      }
      store.set("demoSignedIn", true);
      return {
        status: "AUTHORIZED",
        message: "Signed in",
        account: {
          id: "u_demo_1",
          nickname: "Demo Listener",
          avatarUrl: IMG_BASE + "/avatars/demo.jpg?w=240&h=240",
          vipLabel: "SDK"
        },
        cookies: { demo_session: "synthetic_session_token" },
        cookieDomains: ["example.com"]
      };
    }
  },

  async getAuthStatus() {
    const vars = safeEnv().getUserVariables();
    const signedIn = Boolean(safeEnv().storage.get("demoSignedIn")) || Boolean(vars.apiToken);
    if (!signedIn) {
      return { loggedIn: false, message: "Guest mode" };
    }
    return {
      loggedIn: true,
      account: {
        id: "u_demo_1",
        nickname: vars.displayTag ? "Demo Listener · " + vars.displayTag : "Demo Listener",
        avatarUrl: IMG_BASE + "/avatars/demo.jpg?w=240&h=240",
        vipLabel: "SDK"
      }
    };
  },

  async logout() {
    safeEnv().storage.remove("demoSignedIn");
    safeEnv().storage.remove("qrPollStep");
  },

  // ==================== Search & Suggestions ====================
  async search(query, page, type) {
    const q = String(query || "").trim();
    if (type === "album") {
      const filtered = DEMO_ALBUMS.filter(function (a) {
        return matchesQuery(a.title, q) || matchesQuery(a.artist, q);
      });
      return paginate(filtered, page, 4);
    }
    if (type === "artist") {
      const filtered = DEMO_ARTISTS.filter(function (a) { return matchesQuery(a.name, q); });
      return paginate(filtered, page, 4);
    }
    if (type === "sheet") {
      const allSheets = DEMO_SHEETS.concat(loadState().createdPlaylists).map(toPublicSheet);
      const filtered = allSheets.filter(function (s) {
        return matchesQuery(s.title, q) || matchesQuery(s.description, q);
      });
      return paginate(filtered, page, 4);
    }
    const filtered = DEMO_TRACKS.filter(function (t) {
      return matchesQuery(t.title, q) || matchesQuery(t.artist, q) || matchesQuery(t.album, q);
    });
    return paginate(filtered, page, 4);
  },

  async getSearchSuggestions(query) {
    const q = String(query || "").trim().toLowerCase();
    const pool = [
      "Aurora Synth",
      "Glass Horizon",
      "Refraction Overture",
      "Harbor Echoes",
      "Velvet Drift",
      "Silver Solitude",
      "Studio Reference Essentials"
    ];
    return pool.filter(function (item) {
      return !q || item.toLowerCase().indexOf(q) >= 0;
    });
  },

  // ==================== Home Feed & Charts ====================
  async getRecommendSheetTags() {
    return {
      pinned: [
        { id: "featured", title: "Featured" },
        { id: "acoustic", title: "Acoustic" }
      ],
      data: [
        {
          title: "Mood",
          data: [
            { id: "focus", title: "Focus" },
            { id: "night", title: "Night" }
          ]
        }
      ]
    };
  },

  async getRecommendSheetsByTag(tag, page) {
    return paginate(DEMO_SHEETS.map(toPublicSheet), page, 10);
  },

  async getTopLists() {
    return [
      {
        title: "SDK Reference Charts",
        data: DEMO_SHEETS.map(toPublicSheet)
      }
    ];
  },

  async getTopListDetail(topListItem, page) {
    return this.getMusicSheetInfo(topListItem, page);
  },

  // ==================== Details & Multi-Page Artist Discography ====================
  async getAlbumInfo(albumItem, page) {
    const id = String((albumItem && albumItem.id) || "");
    const found = DEMO_ALBUMS.find(function (a) { return a.id === id; }) || DEMO_ALBUMS[0];
    const tracks = DEMO_TRACKS.filter(function (t) { return t.albumId === found.id; });
    const list = tracks.length > 0 ? tracks : [DEMO_TRACKS[0]];
    return {
      isEnd: true,
      albumItem: found,
      musicList: list
    };
  },

  async getMusicSheetInfo(sheetItem, page) {
    const id = String((sheetItem && sheetItem.id) || "");
    const state = loadState();
    const all = DEMO_SHEETS.concat(state.createdPlaylists);
    const found = all.find(function (p) { return p.id === id; });
    if (!found) {
      return { isEnd: true, sheetItem: sheetItem, musicList: DEMO_TRACKS.slice(0, 3) };
    }
    const tracks = (found.trackIds || []).map(findTrackById).filter(Boolean);
    return {
      isEnd: true,
      sheetItem: toPublicSheet(found),
      musicList: tracks
    };
  },

  async getArtistWorks(artistItem, page, type) {
    const artistId = String((artistItem && artistItem.id) || "ar_aurora");
    if (type === "album") {
      // Aurora Synth has 6 albums -> page 1 returns 4 (`isEnd: false`), page 2 returns 2 (`isEnd: true`).
      const albums = DEMO_ALBUMS.filter(function (a) { return a.artistId === artistId; });
      return paginate(albums, page, 4);
    }
    const tracks = DEMO_TRACKS.filter(function (t) { return t.artistId === artistId; });
    return paginate(tracks, page, 4);
  },

  async importMusicSheet(urlLike) {
    const first = DEMO_SHEETS[0];
    return {
      sheetItem: toPublicSheet(first),
      musicList: first.trackIds.map(findTrackById).filter(Boolean)
    };
  },

  async importMusicItem(urlLike) {
    return DEMO_TRACKS[0];
  },

  // ==================== Stream Resolution & Structured Word-Timed Lyrics ====================
  async getMediaSource(musicItem, quality, options) {
    const vars = safeEnv().getUserVariables();
    if (vars.requireTokenForStream === "true" && !vars.apiToken) {
      throw createPluginError("SETUP_REQUIRED", tr("err.setup"));
    }
    ensureDeviceId();
    const tier = (options && (options.qualityTier || options.maxTier)) || quality || "high";
    const key = (musicItem && (musicItem.mediaKey || musicItem.id)) || "demo-track";
    const isHiRes = tier === "hires" || tier === "super";
    const isLossless = tier === "lossless";
    return {
      url: CDN_BASE + "/audio/" + encodeURIComponent(String(key)) + "/" + encodeURIComponent(tier) + ".flac",
      headers: {
        "X-Demo-Quality": tier
      },
      quality: tier,
      isPreview: false,
      audioByteCachePolicy: "allow",
      expiresInSec: 600,
      mimeType: isHiRes || isLossless ? "audio/flac" : "audio/mpeg",
      bitrateBps: isHiRes ? 2822400 : (isLossless ? 960000 : 320000),
      sampleRateHz: isHiRes ? 96000 : 44100,
      bitDepth: isHiRes ? 24 : 16
    };
  },

  async getLyric(musicItem) {
    return {
      // P1-2: Structured word-timed JSON lines (millisecond timestamps).
      lines: [
        {
          startMs: 1000,
          endMs: 4200,
          text: "Glass light bends across the quiet sky",
          translation: "琉璃微光掠过静谧天际",
          words: [
            { startMs: 1000, endMs: 1450, text: "Glass " },
            { startMs: 1450, endMs: 1950, text: "light " },
            { startMs: 1950, endMs: 2450, text: "bends " },
            { startMs: 2450, endMs: 2950, text: "across " },
            { startMs: 2950, endMs: 3300, text: "the " },
            { startMs: 3300, endMs: 3750, text: "quiet " },
            { startMs: 3750, endMs: 4200, text: "sky" }
          ]
        },
        {
          startMs: 5000,
          endMs: 8400,
          text: "Every note stays clear in lossless time",
          translation: "每个音符在无损时光里澄澈回响",
          words: [
            { startMs: 5000, endMs: 5500, text: "Every " },
            { startMs: 5500, endMs: 6000, text: "note " },
            { startMs: 6000, endMs: 6500, text: "stays " },
            { startMs: 6500, endMs: 7000, text: "clear " },
            { startMs: 7000, endMs: 7300, text: "in " },
            { startMs: 7300, endMs: 7900, text: "lossless " },
            { startMs: 7900, endMs: 8400, text: "time" }
          ]
        }
      ],
      rawLrc: "[00:01.00]Glass light bends across the quiet sky\n[00:05.00]Every note stays clear in lossless time",
      translation: "[00:01.00]琉璃微光掠过静谧天际\n[00:05.00]每个音符在无损时光里澄澈回响"
    };
  },

  async getAvailableQualities(musicItem) {
    if (musicItem && Array.isArray(musicItem.qualities) && musicItem.qualities.length > 0) {
      return musicItem.qualities;
    }
    return ["hires", "lossless", "high", "standard"];
  },

  // ==================== Account Library & Official Daily Recommendations ====================
  async getUserPlaylists(page) {
    const state = loadState();
    const subscribed = DEMO_SHEETS
      .filter(function (s) { return state.savedSheets.indexOf(s.id) >= 0; })
      .map(toPublicSheet);
    return {
      isEnd: true,
      likedPlaylist: {
        id: "pl_liked",
        title: "Liked Demo Songs",
        coverImg: coverTemplate("pl-liked"),
        worksNum: state.likedIds.length
      },
      created: state.createdPlaylists.map(toPublicSheet),
      subscribed: subscribed
    };
  },

  async getUserLikedSongIds() {
    return { ids: loadState().likedIds };
  },

  async getUserLikedSongs(page) {
    const tracks = loadState().likedIds.map(findTrackById).filter(Boolean);
    return paginate(tracks, page, 20);
  },

  async getUserSavedAlbums(page) {
    const saved = loadState().savedAlbums;
    const albums = DEMO_ALBUMS.filter(function (a) { return saved.indexOf(a.id) >= 0; });
    return paginate(albums, page, 20);
  },

  async getUserFollowedArtists(page) {
    const followed = loadState().followedArtists;
    const artists = DEMO_ARTISTS.filter(function (a) { return followed.indexOf(a.id) >= 0; });
    return paginate(artists, page, 20);
  },

  async getUserRecentSongs(limit) {
    const max = Math.max(1, Math.min(50, Number(limit) || 10));
    return { data: DEMO_TRACKS.slice(0, max) };
  },

  async getDailyRecommendSongs() {
    return {
      title: tr("daily.title"),
      subtitle: tr("daily.subtitle", { lang: safeEnv().language }),
      dateLabel: "SDK",
      reasonBySongId: {
        tr_101: "Hi-Res Demo Pick",
        tr_102: "Word-Timed Lyrics Showcase",
        tr_201: "Acoustic Reference"
      },
      data: [DEMO_TRACKS[0], DEMO_TRACKS[1], DEMO_TRACKS[6]]
    };
  },

  async getDailyRecommendPlaylists() {
    return { data: DEMO_SHEETS.map(toPublicSheet) };
  },

  async getPersonalFm() {
    return { data: DEMO_TRACKS.slice(0, 4) };
  },

  // ==================== Account & Playlist Mutations (Persisted in `env.storage`) ====================
  async setSongLiked(musicItem, liked) {
    const id = String(musicItem.id);
    const state = loadState();
    const next = state.likedIds.filter(function (x) { return x !== id; });
    if (liked) next.unshift(id);
    saveStateKey("likedIds", next);
    return { ok: true, liked: Boolean(liked) };
  },

  async checkCollectionSaved(type, item) {
    const id = String(item.id);
    const state = loadState();
    const list = type === "album"
      ? state.savedAlbums
      : (type === "artist" ? state.followedArtists : state.savedSheets);
    return { saved: list.indexOf(id) >= 0 };
  },

  async setCollectionSaved(type, item, saved) {
    const id = String(item.id);
    const state = loadState();
    const key = type === "album"
      ? "savedAlbums"
      : (type === "artist" ? "followedArtists" : "savedSheets");
    const next = state[key].filter(function (x) { return x !== id; });
    if (saved) next.unshift(id);
    saveStateKey(key, next);
    return { ok: true, saved: Boolean(saved) };
  },

  async createPlaylist(options) {
    const state = loadState();
    const created = {
      id: "pl_user_" + (state.createdPlaylists.length + 2),
      title: String(options.title || "Untitled Playlist").trim(),
      coverImg: coverTemplate("pl-user-new"),
      description: String(options.description || ""),
      artist: "Demo Listener",
      isPrivate: Boolean(options.isPrivate),
      trackIds: []
    };
    state.createdPlaylists.push(created);
    saveStateKey("createdPlaylists", state.createdPlaylists);
    return toPublicSheet(created);
  },

  async deletePlaylist(sheetItem) {
    const id = String(sheetItem.id);
    const state = loadState();
    const next = state.createdPlaylists.filter(function (p) { return p.id !== id; });
    saveStateKey("createdPlaylists", next);
    return { ok: true };
  },

  async addSongsToPlaylist(sheetItem, musicItems) {
    const id = String(sheetItem.id);
    const state = loadState();
    const target = state.createdPlaylists.find(function (p) { return p.id === id; });
    if (!target) return { ok: false, message: "Playlist not found" };
    const incoming = (musicItems || []).map(function (m) { return String(m.id); });
    for (let i = 0; i < incoming.length; i++) {
      if (target.trackIds.indexOf(incoming[i]) < 0) target.trackIds.push(incoming[i]);
    }
    saveStateKey("createdPlaylists", state.createdPlaylists);
    return { ok: true };
  },

  async removeSongsFromPlaylist(sheetItem, musicItems) {
    const id = String(sheetItem.id);
    const state = loadState();
    const target = state.createdPlaylists.find(function (p) { return p.id === id; });
    if (!target) return { ok: false, message: "Playlist not found" };
    const removeSet = (musicItems || []).map(function (m) { return String(m.id); });
    target.trackIds = target.trackIds.filter(function (tid) { return removeSet.indexOf(tid) < 0; });
    saveStateKey("createdPlaylists", state.createdPlaylists);
    return { ok: true };
  },

  async renamePlaylist(sheetItem, newTitle) {
    const id = String(sheetItem.id);
    const trimmed = String(newTitle || "").trim();
    if (!trimmed) return { ok: false, message: "Title must not be blank" };
    const state = loadState();
    const target = state.createdPlaylists.find(function (p) { return p.id === id; });
    if (!target) return { ok: false, message: "Playlist not found" };
    target.title = trimmed;
    saveStateKey("createdPlaylists", state.createdPlaylists);
    return { ok: true, playlist: toPublicSheet(target) };
  },

  async reorderPlaylistTracks(sheetItem, fromIndex, toIndex) {
    const id = String(sheetItem.id);
    const state = loadState();
    const target = state.createdPlaylists.find(function (p) { return p.id === id; });
    if (!target || !Array.isArray(target.trackIds)) return { ok: false, message: "Playlist not found" };
    const len = target.trackIds.length;
    if (fromIndex < 0 || fromIndex >= len || toIndex < 0 || toIndex >= len) {
      return { ok: false, message: "Index out of bounds" };
    }
    const moved = target.trackIds.splice(fromIndex, 1)[0];
    target.trackIds.splice(toIndex, 0, moved);
    saveStateKey("createdPlaylists", state.createdPlaylists);
    return { ok: true };
  }
};
