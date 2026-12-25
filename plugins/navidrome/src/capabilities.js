"use strict";

const { API_VERSION } = require("./auth");
const { getEndpointsFingerprint } = require("./endpoints");

const STORAGE_KEY_CAPS = "navidrome_caps_v1";
const CAPS_TTL_MS = 6 * 60 * 60 * 1000; // 6 hours

function createDefaultCapabilities() {
  return {
    endpointFingerprint: "",
    probedAtMs: 0,
    isOpenSubsonic: false,
    serverType: null,
    serverVersion: null,
    apiVersion: API_VERSION,
    formPost: 0,
    transcodeOffset: 0,
    songLyrics: 0,
    indexBasedQueue: 0,
    apiKeyAuthentication: 0,
    extensions: {}
  };
}

function maxVersion(versions) {
  if (!Array.isArray(versions) || versions.length === 0) return 0;
  let max = 0;
  for (let i = 0; i < versions.length; i++) {
    const n = Number(versions[i]);
    if (isFinite(n) && n > max) max = Math.floor(n);
  }
  return max;
}

function parseExtensionsResponse(payload) {
  const caps = createDefaultCapabilities();
  if (!payload || typeof payload !== "object") return caps;

  const extList = Array.isArray(payload.openSubsonicExtensions) ? payload.openSubsonicExtensions : [];
  const extMap = {};
  for (let i = 0; i < extList.length; i++) {
    const item = extList[i];
    if (!item || typeof item !== "object") continue;
    const name = String(item.name || "").trim();
    if (!name) continue;
    const versions = Array.isArray(item.versions)
      ? item.versions.map(Number).filter(function (v) { return isFinite(v); }).sort(function (a, b) { return a - b; })
      : [];
    extMap[name] = versions;
  }

  caps.extensions = extMap;
  caps.isOpenSubsonic = Boolean(payload.openSubsonic) || Object.keys(extMap).length > 0;
  caps.serverType = payload.type ? String(payload.type).trim() || null : null;
  caps.serverVersion = payload.serverVersion ? String(payload.serverVersion).trim() || null : null;
  caps.apiVersion = payload.version ? String(payload.version).trim() || API_VERSION : API_VERSION;
  caps.formPost = maxVersion(extMap.formPost);
  caps.transcodeOffset = maxVersion(extMap.transcodeOffset);
  caps.songLyrics = maxVersion(extMap.songLyrics);
  caps.indexBasedQueue = maxVersion(extMap.indexBasedQueue);
  caps.apiKeyAuthentication = maxVersion(extMap.apiKeyAuthentication);
  caps.probedAtMs = Date.now();
  caps.endpointFingerprint = getEndpointsFingerprint();
  return caps;
}

function mergeCapabilities(base, incoming) {
  const b = Object.assign(createDefaultCapabilities(), base || {});
  const inc = incoming && typeof incoming === "object" ? incoming : {};
  const mergedExtensions = Object.assign({}, b.extensions || {}, inc.extensions || {});
  return {
    endpointFingerprint: inc.endpointFingerprint || b.endpointFingerprint || getEndpointsFingerprint(),
    probedAtMs: inc.probedAtMs || b.probedAtMs || Date.now(),
    isOpenSubsonic: Boolean(b.isOpenSubsonic || inc.isOpenSubsonic),
    serverType: inc.serverType || b.serverType || null,
    serverVersion: inc.serverVersion || b.serverVersion || null,
    apiVersion: inc.apiVersion || b.apiVersion || API_VERSION,
    formPost: Math.max(Number(b.formPost) || 0, Number(inc.formPost) || 0, maxVersion(mergedExtensions.formPost)),
    transcodeOffset: Math.max(Number(b.transcodeOffset) || 0, Number(inc.transcodeOffset) || 0, maxVersion(mergedExtensions.transcodeOffset)),
    songLyrics: Math.max(Number(b.songLyrics) || 0, Number(inc.songLyrics) || 0, maxVersion(mergedExtensions.songLyrics)),
    indexBasedQueue: Math.max(Number(b.indexBasedQueue) || 0, Number(inc.indexBasedQueue) || 0, maxVersion(mergedExtensions.indexBasedQueue)),
    apiKeyAuthentication: Math.max(Number(b.apiKeyAuthentication) || 0, Number(inc.apiKeyAuthentication) || 0, maxVersion(mergedExtensions.apiKeyAuthentication)),
    extensions: mergedExtensions
  };
}

function mergePingResponse(probed, pingPayload) {
  if (!pingPayload || typeof pingPayload !== "object") return probed || createDefaultCapabilities();
  const base = Object.assign(createDefaultCapabilities(), probed || {});
  return Object.assign({}, base, {
    isOpenSubsonic: Boolean(base.isOpenSubsonic || pingPayload.openSubsonic),
    serverType: (pingPayload.type && String(pingPayload.type).trim()) || base.serverType,
    serverVersion: (pingPayload.serverVersion && String(pingPayload.serverVersion).trim()) || base.serverVersion,
    apiVersion: (pingPayload.version && String(pingPayload.version).trim()) || base.apiVersion || API_VERSION,
    endpointFingerprint: getEndpointsFingerprint()
  });
}

function getCachedCapabilities() {
  try {
    if (typeof env !== "undefined" && env && env.storage && typeof env.storage.get === "function") {
      const stored = env.storage.get(STORAGE_KEY_CAPS);
      if (stored && typeof stored === "object") {
        const currentFp = getEndpointsFingerprint();
        if (!currentFp || !stored.endpointFingerprint || stored.endpointFingerprint === currentFp) {
          return Object.assign(createDefaultCapabilities(), stored);
        }
      }
    }
  } catch (_) {}
  return createDefaultCapabilities();
}

function saveCapabilities(caps) {
  if (!caps || typeof caps !== "object") return caps;
  const clean = Object.assign(createDefaultCapabilities(), caps, {
    endpointFingerprint: caps.endpointFingerprint || getEndpointsFingerprint()
  });
  try {
    if (typeof env !== "undefined" && env && env.storage && typeof env.storage.set === "function") {
      env.storage.set(STORAGE_KEY_CAPS, clean);
    }
  } catch (_) {}
  return clean;
}

function isCacheFresh(caps) {
  if (!caps || !caps.probedAtMs) return false;
  const currentFp = getEndpointsFingerprint();
  if (currentFp && caps.endpointFingerprint && caps.endpointFingerprint !== currentFp) {
    return false;
  }
  return Date.now() - Number(caps.probedAtMs) < CAPS_TTL_MS;
}

function observeResponseMetadata(payload) {
  if (!payload || typeof payload !== "object") return;
  const incomingType = payload.type ? String(payload.type).trim() : null;
  const incomingVersion = payload.serverVersion ? String(payload.serverVersion).trim() : null;
  const incomingOpenSubsonic = Boolean(payload.openSubsonic);
  if (!incomingType && !incomingVersion && !incomingOpenSubsonic) return;

  const existing = getCachedCapabilities();
  const changed =
    (incomingType && existing.serverType !== incomingType) ||
    (incomingVersion && existing.serverVersion !== incomingVersion) ||
    (incomingOpenSubsonic && !existing.isOpenSubsonic);
  if (changed) {
    saveCapabilities(mergePingResponse(existing, payload));
  }
}

function isNavidromeServer(caps) {
  return Boolean(caps && caps.serverType && String(caps.serverType).toLowerCase() === "navidrome");
}

async function probeCapabilities(options) {
  const opts = options || {};
  const gracefulOnLegacy = opts.gracefulOnLegacy !== false;
  const http = require("./http");
  let probed;
  try {
    const res = await http.executeSubsonicRequest({
      endpoint: "getOpenSubsonicExtensions",
      params: [],
      authenticated: false,
      useFormPost: false
    });
    probed = parseExtensionsResponse(res.response);
  } catch (err) {
    if (
      gracefulOnLegacy &&
      ((err && err.isHttpStatusError && err.httpStatus === 404) ||
        (err && typeof err.subsonicCode === "number"))
    ) {
      probed = Object.assign(createDefaultCapabilities(), {
        probedAtMs: Date.now(),
        endpointFingerprint: getEndpointsFingerprint()
      });
    } else {
      throw err;
    }
  }

  const existing = getCachedCapabilities();
  const merged = mergeCapabilities(
    existing.endpointFingerprint === probed.endpointFingerprint ? existing : null,
    probed
  );
  return saveCapabilities(merged);
}

async function ensureCapabilities(options) {
  const opts = options || {};
  const cached = getCachedCapabilities();
  if (!opts.forceRefresh && isCacheFresh(cached)) {
    return cached;
  }
  try {
    return await probeCapabilities({ gracefulOnLegacy: true });
  } catch (_) {
    return cached;
  }
}

module.exports = {
  STORAGE_KEY_CAPS,
  createDefaultCapabilities,
  parseExtensionsResponse,
  mergeCapabilities,
  mergePingResponse,
  getCachedCapabilities,
  saveCapabilities,
  isCacheFresh,
  observeResponseMetadata,
  isNavidromeServer,
  probeCapabilities,
  ensureCapabilities
};
