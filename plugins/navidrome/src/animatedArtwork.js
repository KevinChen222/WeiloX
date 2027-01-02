"use strict";

const auth = require("./auth");
const endpoints = require("./endpoints");
const capabilities = require("./capabilities");
const http = require("./http");
const mappers = require("./mappers");

const STORAGE_KEY_CACHE = "navidrome_anim_cache_v1";
const MEM_CACHE_MAX = 128;
const STORAGE_CACHE_MAX = 64;
const STORAGE_MAX_CHARS = 48 * 1024;
const POSITIVE_TTL_MS = 24 * 60 * 60 * 1000;
const NEGATIVE_TTL_MS = 15 * 60 * 1000;
const REQUEST_TIMEOUT_MS = 4000;
const MIN_ASPECT_RATIO = 0.25;
const MAX_ASPECT_RATIO = 4.0;

const MODE_AUTO = "auto";
const MODE_CUSTOM_ENDPOINT = "custom_endpoint";
const MODE_OFF = "off";

const ANIMATED_ARTWORK_NAMES = [
  "animated_cover.mp4",
  "cover_animated.mp4",
  "motion.mp4",
  "cover.mp4",
  "cover.mov"
];

const PLACEHOLDER_REGEX = /\{(albumId|coverArtId|album|artist|year)\}/g;

const memCache = new Map();

function normalizeMode(raw) {
  const s = String(raw == null ? "" : raw).trim().toLowerCase();
  if (s === MODE_OFF) return MODE_OFF;
  if (s === MODE_CUSTOM_ENDPOINT || s === "custom") return MODE_CUSTOM_ENDPOINT;
  return MODE_AUTO;
}

function getAnimatedArtworkConfig() {
  const vars = auth.readUserVariables();
  const mode = normalizeMode(vars.animatedArtworkMode);
  const path = String(vars.animatedArtworkPath == null ? "" : vars.animatedArtworkPath).trim();
  const token = String(vars.animatedArtworkToken == null ? "" : vars.animatedArtworkToken).trim();
  // Never store raw token text inside cache keys or env.storage.
  const tokenDigest = token ? auth.apiKeyCachePrefix(token) : "";
  const configHash = auth.apiKeyCachePrefix(mode + "\n" + path + "\n" + tokenDigest);
  return {
    mode: mode,
    path: path,
    token: token,
    configHash: configHash
  };
}

function stripQueryAndFragment(url) {
  return String(url == null ? "" : url).split("#")[0].split("?")[0].trim().toLowerCase();
}

function inferMimeTypeFromUrl(url) {
  const clean = stripQueryAndFragment(url);
  if (!clean) return "video/mp4";
  if (clean.endsWith(".m3u8")) return "application/x-mpegURL";
  if (clean.endsWith(".mov")) return "video/quicktime";
  if (clean.endsWith(".webm")) return "video/webm";
  if (clean.endsWith(".mp4") || clean.endsWith(".m4v")) return "video/mp4";
  return "video/mp4";
}

function isDirectVideoExtension(url) {
  const clean = stripQueryAndFragment(url);
  return (
    clean.endsWith(".mp4") ||
    clean.endsWith(".m4v") ||
    clean.endsWith(".mov") ||
    clean.endsWith(".webm") ||
    clean.endsWith(".m3u8")
  );
}

function isHlsExtension(url) {
  return stripQueryAndFragment(url).endsWith(".m3u8");
}

function parseBaseContentType(rawHeader) {
  const s = String(rawHeader == null ? "" : rawHeader).split(";")[0].trim().toLowerCase();
  return s;
}

function isVideoOrHlsContentType(baseType) {
  if (!baseType) return false;
  if (baseType.indexOf("video/") === 0) return true;
  return (
    baseType === "application/vnd.apple.mpegurl" ||
    baseType === "application/x-mpegurl" ||
    baseType === "audio/mpegurl"
  );
}

function normalizeMimeType(rawMime, fallbackUrl) {
  const base = parseBaseContentType(rawMime);
  if (
    base === "application/vnd.apple.mpegurl" ||
    base === "application/x-mpegurl" ||
    base === "audio/mpegurl"
  ) {
    return "application/x-mpegURL";
  }
  if (base && base.indexOf("video/") === 0) {
    return base;
  }
  const trimmed = mappers.nonBlankString(rawMime);
  if (trimmed && !isDisallowedVideoContentType(base) && base !== "application/octet-stream" && base !== "binary/octet-stream") {
    return trimmed;
  }
  return inferMimeTypeFromUrl(fallbackUrl);
}

function isDisallowedVideoContentType(baseType) {
  if (!baseType) return false;
  return (
    baseType === "text/html" ||
    baseType === "application/xhtml+xml" ||
    baseType === "application/json" ||
    baseType === "text/xml" ||
    baseType === "application/xml" ||
    baseType === "text/plain"
  );
}

function normalizeAspectRatio(val) {
  if (typeof val === "boolean" || val === null || val === undefined || val === "") return undefined;
  const n = Number(val);
  if (!isFinite(n) || n < MIN_ASPECT_RATIO || n > MAX_ASPECT_RATIO) return undefined;
  return n;
}

function normalizeCacheControl(val) {
  const s = String(val == null ? "" : val).trim().toLowerCase();
  if (s === "no-store" || s === "no_store") return "no-store";
  return "allow";
}

function normalizeSourceKind(val, fallback) {
  const s = String(val == null ? "" : val).trim().toLowerCase();
  if (s === "native_server") return "native_server";
  if (s === "plugin_external") return "plugin_external";
  return fallback || "plugin_external";
}

function sanitizeHeaders(rawHeaders) {
  if (!rawHeaders || typeof rawHeaders !== "object" || Array.isArray(rawHeaders)) return undefined;
  const out = {};
  const keys = Object.keys(rawHeaders);
  let count = 0;
  for (let i = 0; i < keys.length; i++) {
    const k = String(keys[i] || "").trim();
    if (!k || /[\r\n]/.test(k)) continue;
    const v = rawHeaders[keys[i]];
    if (v === undefined || v === null || typeof v === "object") continue;
    const val = String(v).trim();
    if (!val || /[\r\n]/.test(val)) continue;
    out[k] = val;
    count++;
  }
  return count > 0 ? out : undefined;
}

function hasHeaderCaseInsensitive(headers, targetLower) {
  if (!headers || typeof headers !== "object") return false;
  const keys = Object.keys(headers);
  for (let i = 0; i < keys.length; i++) {
    if (keys[i].toLowerCase() === targetLower) return true;
  }
  return false;
}

function stripSensitiveHeadersForStorage(spec) {
  if (!spec || typeof spec !== "object") return spec;
  const copy = Object.assign({}, spec);
  if (copy.headers && typeof copy.headers === "object") {
    const clean = {};
    const keys = Object.keys(copy.headers);
    let count = 0;
    for (let i = 0; i < keys.length; i++) {
      const lower = keys[i].toLowerCase();
      if (lower === "authorization" || lower === "proxy-authorization" || lower === "cookie") {
        continue;
      }
      clean[keys[i]] = copy.headers[keys[i]];
      count++;
    }
    if (count > 0) {
      copy.headers = clean;
    } else {
      delete copy.headers;
    }
  }
  return copy;
}

function cloneSpecWithToken(spec, attachBearerToken, token) {
  if (!spec || typeof spec !== "object") return null;
  const out = Object.assign({}, spec);
  if (spec.headers && typeof spec.headers === "object") {
    out.headers = Object.assign({}, spec.headers);
  }
  if (attachBearerToken && token) {
    if (!out.headers) out.headers = {};
    if (!hasHeaderCaseInsensitive(out.headers, "authorization")) {
      out.headers.Authorization = "Bearer " + token;
    }
  }
  return out;
}

function parseHostname(url) {
  try {
    const parsed = new URL(url);
    return String(parsed.hostname || "").toLowerCase();
  } catch (_) {
    return "";
  }
}

function sameHost(urlA, urlB) {
  const hostA = parseHostname(urlA);
  const hostB = parseHostname(urlB);
  return Boolean(hostA && hostB && hostA === hostB);
}

function isHostInCandidateEndpoints(hostname, candidateEndpoints) {
  if (!hostname || !Array.isArray(candidateEndpoints)) return false;
  const target = hostname.toLowerCase();
  for (let i = 0; i < candidateEndpoints.length; i++) {
    const ep = candidateEndpoints[i];
    if (!ep || !ep.normalizedUrl) continue;
    if (parseHostname(ep.normalizedUrl) === target) return true;
  }
  return false;
}

function resolveMaybeSameOriginUrl(rawUrl, activeEndpoint) {
  const s = mappers.nonBlankString(rawUrl);
  if (!s) return null;
  if (/^https?:\/\//i.test(s)) return s;
  if (s.startsWith("//")) return null;
  if (s.startsWith("/") && activeEndpoint && activeEndpoint.normalizedUrl) {
    return activeEndpoint.normalizedUrl + s;
  }
  return null;
}

function extractExplicitAnimatedSpec(albumItem) {
  if (!albumItem || typeof albumItem !== "object") return null;
  const nested = albumItem.animatedArtwork && typeof albumItem.animatedArtwork === "object"
    ? albumItem.animatedArtwork
    : null;

  const tallVideoUrl =
    mappers.httpUrlString(albumItem.tallVideoUrl) ||
    mappers.httpUrlString(albumItem.tallUrl) ||
    mappers.httpUrlString(albumItem.portraitVideoUrl) ||
    (nested && (
      mappers.httpUrlString(nested.tallVideoUrl) ||
      mappers.httpUrlString(nested.tallUrl) ||
      mappers.httpUrlString(nested.portraitVideoUrl)
    )) ||
    null;

  const squareVideoUrl =
    mappers.httpUrlString(albumItem.squareVideoUrl) ||
    mappers.httpUrlString(albumItem.squareUrl) ||
    mappers.httpUrlString(albumItem.animatedCoverUrl) ||
    mappers.httpUrlString(albumItem.animatedArtworkUrl) ||
    mappers.httpUrlString(albumItem.videoCoverUrl) ||
    mappers.httpUrlString(albumItem.motionCoverUrl) ||
    (nested && (
      mappers.httpUrlString(nested.squareVideoUrl) ||
      mappers.httpUrlString(nested.squareUrl) ||
      mappers.httpUrlString(nested.url)
    )) ||
    null;

  if (!tallVideoUrl && !squareVideoUrl) return null;

  const primaryUrl = tallVideoUrl || squareVideoUrl;
  const previewFrameUrl =
    mappers.httpUrlString(albumItem.previewFrameUrl) ||
    mappers.httpUrlString(albumItem.previewUrl) ||
    mappers.httpUrlString(albumItem.posterUrl) ||
    (nested && (
      mappers.httpUrlString(nested.previewFrameUrl) ||
      mappers.httpUrlString(nested.previewUrl) ||
      mappers.httpUrlString(nested.posterUrl)
    )) ||
    null;

  const spec = {
    mimeType: normalizeMimeType(
      albumItem.animatedArtworkMimeType || (nested && nested.mimeType),
      primaryUrl
    ),
    cacheControl: normalizeCacheControl(nested && nested.cacheControl),
    sourceKind: normalizeSourceKind(nested && nested.sourceKind, "native_server")
  };
  if (squareVideoUrl) spec.squareVideoUrl = squareVideoUrl;
  if (tallVideoUrl) spec.tallVideoUrl = tallVideoUrl;
  if (previewFrameUrl) spec.previewFrameUrl = previewFrameUrl;
  const aspectRatio = normalizeAspectRatio(nested && nested.aspectRatio);
  if (aspectRatio !== undefined) spec.aspectRatio = aspectRatio;
  const headers = sanitizeHeaders(nested && nested.headers);
  if (headers) spec.headers = headers;

  return spec;
}

function getAlbumTemplateValues(albumItem) {
  const item = albumItem && typeof albumItem === "object" ? albumItem : {};
  const albumId = mappers.idString(item.id) || "";
  const coverArtId = mappers.idString(item.coverArtId || item.artwork || item.coverArt) || "";
  const album = mappers.nonBlankString(item.title || item.name) || "";
  const artist = mappers.nonBlankString(item.displayArtist || item.artist) || "";
  const rawYear = Number(item.year);
  const year = isFinite(rawYear) && rawYear > 0 ? String(Math.trunc(rawYear)) : "";
  return {
    albumId: albumId,
    coverArtId: coverArtId,
    album: album,
    artist: artist,
    year: year
  };
}

function buildCustomArtworkUrl(template, activeEndpoint, albumItem, candidateEndpoints) {
  const rawTemplate = String(template == null ? "" : template).trim();
  if (!rawTemplate || rawTemplate.startsWith("//")) return null;
  if (!activeEndpoint || !activeEndpoint.normalizedUrl) return null;

  const values = getAlbumTemplateValues(albumItem);
  let hasPlaceholder = false;
  let missingPathPlaceholder = false;

  const qIdx = rawTemplate.indexOf("?");
  const rendered = rawTemplate.replace(PLACEHOLDER_REGEX, function (match, name, offset) {
    hasPlaceholder = true;
    const val = values[name] || "";
    if (!val && (qIdx < 0 || offset < qIdx)) {
      missingPathPlaceholder = true;
    }
    return encodeURIComponent(val);
  });

  if (missingPathPlaceholder) return null;

  let fullUrl;
  if (/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(rendered)) {
    if (!/^https?:\/\//i.test(rendered)) return null;
    if (/^http:\/\//i.test(rendered) && activeEndpoint.allowInsecureHttp === false) return null;
    const host = parseHostname(rendered);
    const allowedEndpoints = Array.isArray(candidateEndpoints) && candidateEndpoints.length > 0
      ? candidateEndpoints
      : [activeEndpoint];
    // Scheme B keeps networkPolicy strictly scoped to user-configured endpoint hosts.
    if (!isHostInCandidateEndpoints(host, allowedEndpoints)) return null;
    fullUrl = rendered;
  } else {
    const normalizedPath = rendered.startsWith("/") ? rendered : "/" + rendered;
    fullUrl = activeEndpoint.normalizedUrl + normalizedPath;
  }

  // Validate final URL syntax before issuing fetch.
  try {
    const parsed = new URL(fullUrl);
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") return null;
  } catch (_) {
    return null;
  }

  if (!hasPlaceholder && !isDirectVideoExtension(fullUrl)) {
    const queryPairs = [];
    if (values.album) queryPairs.push(["album", values.album]);
    if (values.artist) queryPairs.push(["artist", values.artist]);
    if (values.year) queryPairs.push(["year", values.year]);
    if (values.albumId) queryPairs.push(["id", values.albumId]);
    if (queryPairs.length > 0) {
      const sep = fullUrl.indexOf("?") >= 0 ? "&" : "?";
      fullUrl = fullUrl + sep + http.encodeParams(queryPairs);
    }
  }

  return fullUrl;
}

function unwrapMetadataPayload(parsed) {
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
  const candidateKeys = ["data", "result", "artwork", "animatedArtwork"];
  for (let i = 0; i < candidateKeys.length; i++) {
    const nested = parsed[candidateKeys[i]];
    if (nested && typeof nested === "object" && !Array.isArray(nested)) {
      const nestedSpec = extractMetadataObjectFields(nested);
      if (nestedSpec) return nestedSpec;
    }
  }
  return extractMetadataObjectFields(parsed);
}

function extractMetadataObjectFields(obj) {
  if (!obj || typeof obj !== "object" || Array.isArray(obj)) return null;
  const hasAny =
    obj.tallVideoUrl || obj.tallUrl || obj.portraitVideoUrl ||
    obj.squareVideoUrl || obj.squareUrl || obj.url || obj.uri ||
    obj.animatedCoverUrl || obj.animatedArtworkUrl || obj.videoCoverUrl || obj.motionCoverUrl;
  return hasAny ? obj : null;
}

function parseMetadataJson(parsed, activeEndpoint, token) {
  const obj = unwrapMetadataPayload(parsed);
  if (!obj) return null;

  const tallVideoUrl =
    resolveMaybeSameOriginUrl(obj.tallVideoUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.tallUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.portraitVideoUrl, activeEndpoint);

  const squareVideoUrl =
    resolveMaybeSameOriginUrl(obj.squareVideoUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.squareUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.url, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.uri, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.animatedCoverUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.animatedArtworkUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.videoCoverUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.motionCoverUrl, activeEndpoint);

  if (!tallVideoUrl && !squareVideoUrl) return null;

  const primaryUrl = tallVideoUrl || squareVideoUrl;
  const previewFrameUrl =
    resolveMaybeSameOriginUrl(obj.previewFrameUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.previewUrl, activeEndpoint) ||
    resolveMaybeSameOriginUrl(obj.posterUrl, activeEndpoint);

  const spec = {
    mimeType: normalizeMimeType(obj.mimeType, primaryUrl),
    cacheControl: normalizeCacheControl(obj.cacheControl),
    sourceKind: normalizeSourceKind(obj.sourceKind, "plugin_external")
  };
  if (squareVideoUrl) spec.squareVideoUrl = squareVideoUrl;
  if (tallVideoUrl) spec.tallVideoUrl = tallVideoUrl;
  if (previewFrameUrl) spec.previewFrameUrl = previewFrameUrl;
  const aspectRatio = normalizeAspectRatio(obj.aspectRatio);
  if (aspectRatio !== undefined) spec.aspectRatio = aspectRatio;

  const headers = sanitizeHeaders(obj.headers);
  if (headers) spec.headers = headers;

  const attachBearerToken = Boolean(
    token &&
    activeEndpoint &&
    sameHost(primaryUrl, activeEndpoint.normalizedUrl) &&
    !hasHeaderCaseInsensitive(spec.headers, "authorization")
  );

  return {
    spec: spec,
    attachBearerToken: attachBearerToken
  };
}

function readRespHeader(resp, name) {
  if (!resp || !resp.headers) return "";
  if (typeof resp.headers.get === "function") {
    return resp.headers.get(name) || "";
  }
  const lower = String(name || "").toLowerCase();
  const keys = Object.keys(resp.headers);
  for (let i = 0; i < keys.length; i++) {
    if (keys[i].toLowerCase() === lower) {
      return String(resp.headers[keys[i]] || "");
    }
  }
  return "";
}

async function queryCustomEndpoint(config, activeEndpoint, candidateEndpoints, albumItem) {
  const requestUrl = buildCustomArtworkUrl(config.path, activeEndpoint, albumItem, candidateEndpoints);
  if (!requestUrl) {
    return { status: "skipped" };
  }

  const baseHeaders = {
    Accept: "application/json, video/mp4, application/vnd.apple.mpegurl;q=0.9, application/x-mpegurl;q=0.9"
  };
  if (config.token) {
    baseHeaders.Authorization = "Bearer " + config.token;
  }

  const directExt = isDirectVideoExtension(requestUrl);
  let resp;
  try {
    if (directExt) {
      resp = await fetch(requestUrl, {
        method: "HEAD",
        headers: baseHeaders,
        redirect: "follow",
        timeout: REQUEST_TIMEOUT_MS
      });
      if (resp && (resp.status === 405 || resp.status === 501)) {
        const fallbackHeaders = Object.assign({}, baseHeaders);
        if (!isHlsExtension(requestUrl)) {
          fallbackHeaders.Range = "bytes=0-0";
        }
        resp = await fetch(requestUrl, {
          method: "GET",
          headers: fallbackHeaders,
          redirect: "follow",
          timeout: REQUEST_TIMEOUT_MS
        });
      }
    } else {
      resp = await fetch(requestUrl, {
        method: "GET",
        headers: baseHeaders,
        redirect: "follow",
        timeout: REQUEST_TIMEOUT_MS
      });
    }
  } catch (_) {
    return { status: "transient_error" };
  }

  if (!resp || typeof resp.status !== "number") {
    return { status: "transient_error" };
  }

  if (resp.status === 404 || resp.status === 410 || resp.status === 204) {
    return { status: "not_found" };
  }
  if (resp.status < 200 || resp.status >= 300) {
    return { status: "transient_error" };
  }

  const finalUrl = mappers.httpUrlString(resp.url) || requestUrl;
  const contentType = readRespHeader(resp, "content-type");
  const baseType = parseBaseContentType(contentType);

  if (directExt) {
    if (isDisallowedVideoContentType(baseType)) {
      if (baseType === "text/plain" && isHlsExtension(finalUrl)) {
        // Some servers serve .m3u8 playlists as text/plain.
      } else {
        return { status: "not_found" };
      }
    }
    const spec = {
      squareVideoUrl: finalUrl,
      mimeType: normalizeMimeType(contentType, finalUrl),
      cacheControl: "allow",
      sourceKind: "plugin_external"
    };
    const attachBearerToken = Boolean(config.token && sameHost(finalUrl, requestUrl));
    return {
      status: "hit",
      spec: spec,
      attachBearerToken: attachBearerToken
    };
  }

  if (isVideoOrHlsContentType(baseType)) {
    const spec = {
      squareVideoUrl: finalUrl,
      mimeType: normalizeMimeType(contentType, finalUrl),
      cacheControl: "allow",
      sourceKind: "plugin_external"
    };
    const attachBearerToken = Boolean(config.token && sameHost(finalUrl, requestUrl));
    return {
      status: "hit",
      spec: spec,
      attachBearerToken: attachBearerToken
    };
  }

  let bodyText = "";
  try {
    bodyText = typeof resp.text === "function" ? await resp.text() : "";
  } catch (_) {
    return { status: "transient_error" };
  }

  const trimmedBody = String(bodyText || "").trim();
  if (!trimmedBody) {
    return { status: "not_found" };
  }

  if (trimmedBody.indexOf("#EXTM3U") === 0) {
    const hlsSpec = {
      squareVideoUrl: finalUrl,
      mimeType: "application/x-mpegURL",
      cacheControl: "allow",
      sourceKind: "plugin_external"
    };
    const attachBearerToken = Boolean(config.token && sameHost(finalUrl, requestUrl));
    return {
      status: "hit",
      spec: hlsSpec,
      attachBearerToken: attachBearerToken
    };
  }

  let parsed;
  try {
    parsed = JSON.parse(trimmedBody);
  } catch (_) {
    return { status: "not_found" };
  }

  const parsedResult = parseMetadataJson(parsed, activeEndpoint, config.token);
  if (!parsedResult) {
    return { status: "not_found" };
  }

  return {
    status: "hit",
    spec: parsedResult.spec,
    attachBearerToken: parsedResult.attachBearerToken
  };
}

function matchAnimatedSidecarChild(children) {
  if (!Array.isArray(children)) return null;
  for (let p = 0; p < ANIMATED_ARTWORK_NAMES.length; p++) {
    const targetName = ANIMATED_ARTWORK_NAMES[p];
    for (let i = 0; i < children.length; i++) {
      const child = children[i];
      if (!child || typeof child !== "object" || child.isDir === true) continue;
      const rawName = mappers.nonBlankString(child.path || child.title || "");
      if (!rawName) continue;
      const baseName = rawName.split(/[\\/]/).pop().toLowerCase();
      if (baseName === targetName) return child;
    }
  }
  return null;
}

function buildSubsonicDownloadUrl(ep, authConfig, childId) {
  const baseUrl = endpoints.buildEndpointUrl(ep.normalizedUrl, "download", ep.allowInsecureHttp);
  const allParams = auth.buildAuthenticatedParams(authConfig).concat([["id", childId]]);
  return baseUrl + "?" + http.encodeParams(allParams);
}

async function queryDirectorySidecar(activeEndpoint, albumId) {
  if (!albumId || !activeEndpoint) {
    return { status: "skipped" };
  }
  const caps = capabilities.getCachedCapabilities();
  if (capabilities.isNavidromeServer(caps)) {
    // Stock Navidrome only indexes audio files in getMusicDirectory; skip redundant probe.
    return { status: "skipped" };
  }

  try {
    const authConfig = auth.getAuthConfig();
    const dirRes = await http.executeSubsonicRequest({
      endpoint: "getMusicDirectory",
      params: [["id", albumId]],
      allowFailover: false,
      singleAttemptEndpoint: activeEndpoint,
      timeoutMs: REQUEST_TIMEOUT_MS
    });
    const children = dirRes.response && dirRes.response.directory && dirRes.response.directory.child;
    const match = matchAnimatedSidecarChild(children);
    const childId = match && mappers.idString(match.id);
    if (!childId) {
      return { status: "not_found" };
    }
    const url = buildSubsonicDownloadUrl(activeEndpoint, authConfig, childId);
    const lowerPath = String(match.path || match.title || "").toLowerCase();
    return {
      status: "hit",
      spec: {
        squareVideoUrl: url,
        mimeType: lowerPath.endsWith(".mov") ? "video/quicktime" : "video/mp4",
        cacheControl: "allow",
        sourceKind: "native_server"
      },
      attachBearerToken: false
    };
  } catch (err) {
    if (err && (err.code === "UNAVAILABLE" || err.subsonicCode === http.SUBSONIC_ERR_NOT_FOUND || err.httpStatus === 404)) {
      return { status: "not_found" };
    }
    return { status: "transient_error" };
  }
}

function buildCacheKey(endpointFingerprint, configHash, albumItem) {
  const albumId = mappers.idString(albumItem && albumItem.id);
  const identity = albumId || (
    "meta:" +
    (mappers.nonBlankString(albumItem && (albumItem.title || albumItem.name)) || "") + "|" +
    (mappers.nonBlankString(albumItem && (albumItem.displayArtist || albumItem.artist)) || "") + "|" +
    String(albumItem && albumItem.year ? albumItem.year : "")
  );
  return endpointFingerprint + "|" + configHash + "|" + identity;
}

function readStorageCacheObject() {
  try {
    if (typeof env !== "undefined" && env && env.storage && typeof env.storage.get === "function") {
      const stored = env.storage.get(STORAGE_KEY_CACHE);
      if (stored && typeof stored === "object" && !Array.isArray(stored)) {
        return stored;
      }
    }
  } catch (_) {}
  return null;
}

function writeStorageCacheObject(obj) {
  try {
    if (typeof env !== "undefined" && env && env.storage && typeof env.storage.set === "function") {
      env.storage.set(STORAGE_KEY_CACHE, obj);
    }
  } catch (_) {}
}

function memCachePut(key, entry) {
  if (memCache.has(key)) {
    memCache.delete(key);
  }
  memCache.set(key, entry);
  while (memCache.size > MEM_CACHE_MAX) {
    const oldestKey = memCache.keys().next().value;
    if (oldestKey === undefined) break;
    memCache.delete(oldestKey);
  }
}

function lookupCache(key, nowMs) {
  const memEntry = memCache.get(key);
  if (memEntry) {
    if (nowMs < memEntry.expiresAt) {
      // Refresh LRU order
      memCache.delete(key);
      memCache.set(key, memEntry);
      return memEntry;
    }
    memCache.delete(key);
  }

  const stored = readStorageCacheObject();
  if (stored && Object.prototype.hasOwnProperty.call(stored, key)) {
    const item = stored[key];
    if (item && typeof item === "object" && typeof item.expiresAt === "number" && nowMs < item.expiresAt) {
      memCachePut(key, item);
      return item;
    }
  }
  return null;
}

function saveCacheEntry(key, hit, spec, attachBearerToken, nowMs) {
  const ttlMs = hit ? POSITIVE_TTL_MS : NEGATIVE_TTL_MS;
  const sanitizedSpec = hit ? stripSensitiveHeadersForStorage(spec) : null;
  const entry = {
    hit: Boolean(hit),
    spec: sanitizedSpec,
    attachBearerToken: Boolean(hit && attachBearerToken),
    expiresAt: nowMs + ttlMs,
    updatedAt: nowMs
  };
  memCachePut(key, entry);

  const existing = readStorageCacheObject() || {};
  const activePairs = [];
  const existingKeys = Object.keys(existing);
  for (let i = 0; i < existingKeys.length; i++) {
    const k = existingKeys[i];
    if (k === key) continue;
    const item = existing[k];
    if (!item || typeof item !== "object" || typeof item.expiresAt !== "number" || item.expiresAt <= nowMs) {
      continue;
    }
    activePairs.push([k, item]);
  }
  activePairs.push([key, entry]);
  activePairs.sort(function (a, b) {
    return (Number(b[1].updatedAt) || 0) - (Number(a[1].updatedAt) || 0);
  });
  if (activePairs.length > STORAGE_CACHE_MAX) {
    activePairs.length = STORAGE_CACHE_MAX;
  }

  let persisted = {};
  for (let i = 0; i < activePairs.length; i++) {
    persisted[activePairs[i][0]] = activePairs[i][1];
  }

  // Guard against QuickJS env.storage 64 KiB per-key limit.
  try {
    let serialized = JSON.stringify(persisted);
    while (serialized.length > STORAGE_MAX_CHARS && activePairs.length > 1) {
      activePairs.pop();
      persisted = {};
      for (let i = 0; i < activePairs.length; i++) {
        persisted[activePairs[i][0]] = activePairs[i][1];
      }
      serialized = JSON.stringify(persisted);
    }
  } catch (_) {
    return;
  }

  writeStorageCacheObject(persisted);
}

async function getAnimatedArtwork(albumItem) {
  if (!albumItem || typeof albumItem !== "object") return null;

  try {
    const config = getAnimatedArtworkConfig();
    if (config.mode === MODE_OFF) {
      return null;
    }

    // 1. Explicit animated artwork URLs on albumItem (0 network requests).
    const explicitSpec = extractExplicitAnimatedSpec(albumItem);
    if (explicitSpec) {
      return explicitSpec;
    }

    let candidateEndpoints;
    try {
      candidateEndpoints = endpoints.getCandidateEndpoints();
    } catch (_) {
      return null;
    }
    if (!candidateEndpoints || candidateEndpoints.length === 0) return null;

    const activeEndpoint = candidateEndpoints[0];
    const endpointFp = endpoints.getEndpointsFingerprint();
    const cacheKey = buildCacheKey(endpointFp + "@" + activeEndpoint.normalizedUrl, config.configHash, albumItem);
    const nowMs = Date.now();

    const cached = lookupCache(cacheKey, nowMs);
    if (cached) {
      if (cached.hit && cached.spec) {
        return cloneSpecWithToken(cached.spec, cached.attachBearerToken, config.token);
      }
      return null;
    }

    let hadTransientError = false;
    let attemptedAnyLookup = false;

    // 2. Same-origin custom animated artwork path / template.
    if (config.path) {
      const customRes = await queryCustomEndpoint(config, activeEndpoint, candidateEndpoints, albumItem);
      if (customRes.status === "hit" && customRes.spec) {
        saveCacheEntry(cacheKey, true, customRes.spec, customRes.attachBearerToken, Date.now());
        return cloneSpecWithToken(customRes.spec, customRes.attachBearerToken, config.token);
      }
      if (customRes.status === "transient_error") {
        hadTransientError = true;
      } else if (customRes.status === "not_found") {
        attemptedAnyLookup = true;
      }
    }

    // 3. Optional getMusicDirectory sidecar fallback (auto mode only; skipped on stock Navidrome).
    const albumId = mappers.idString(albumItem.id);
    if (config.mode === MODE_AUTO && albumId) {
      const sidecarRes = await queryDirectorySidecar(activeEndpoint, albumId);
      if (sidecarRes.status === "hit" && sidecarRes.spec) {
        saveCacheEntry(cacheKey, true, sidecarRes.spec, false, Date.now());
        return cloneSpecWithToken(sidecarRes.spec, false, "");
      }
      if (sidecarRes.status === "transient_error") {
        hadTransientError = true;
      } else if (sidecarRes.status === "not_found") {
        attemptedAnyLookup = true;
      }
    }

    if (!hadTransientError && attemptedAnyLookup) {
      saveCacheEntry(cacheKey, false, null, false, Date.now());
    }
    return null;
  } catch (_) {
    // Never throw out of getAnimatedArtwork and block album detail rendering.
    return null;
  }
}

function clearMemoryCache() {
  memCache.clear();
}

module.exports = {
  STORAGE_KEY_CACHE,
  POSITIVE_TTL_MS,
  NEGATIVE_TTL_MS,
  REQUEST_TIMEOUT_MS,
  getAnimatedArtworkConfig,
  extractExplicitAnimatedSpec,
  buildCustomArtworkUrl,
  parseMetadataJson,
  matchAnimatedSidecarChild,
  getAnimatedArtwork,
  clearMemoryCache
};
