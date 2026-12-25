"use strict";

const { createPluginError, readUserVariables, safeTranslate } = require("./auth");

function hasExplicitPort(trimmedUrl) {
  const schemeIdx = trimmedUrl.indexOf("://");
  if (schemeIdx < 0) return false;
  const authStart = schemeIdx + 3;
  let authEnd = trimmedUrl.length;
  for (let i = authStart; i < trimmedUrl.length; i++) {
    const ch = trimmedUrl.charAt(i);
    if (ch === "/" || ch === "\\" || ch === "?" || ch === "#") {
      authEnd = i;
      break;
    }
  }
  const authority = trimmedUrl.slice(authStart, authEnd);
  const atIdx = authority.lastIndexOf("@");
  const hostAndPort = atIdx >= 0 ? authority.slice(atIdx + 1) : authority;
  let portPart = "";
  if (hostAndPort.startsWith("[")) {
    const closeIdx = hostAndPort.indexOf("]");
    if (closeIdx < 0 || closeIdx + 1 >= hostAndPort.length || hostAndPort.charAt(closeIdx + 1) !== ":") {
      return false;
    }
    portPart = hostAndPort.slice(closeIdx + 2);
  } else {
    const colonIdx = hostAndPort.indexOf(":");
    if (colonIdx < 0) return false;
    portPart = hostAndPort.slice(colonIdx + 1);
  }
  return portPart.length > 0 && /^\d+$/.test(portPart);
}

function defaultPortForScheme(scheme) {
  if (scheme === "https") return "443";
  if (scheme === "http") return "80";
  return "";
}

/**
 * Validates and normalizes a Subsonic/Navidrome server base URL while strictly preserving
 * reverse-proxy subpaths (such as a `/navidrome` prefix).
 * Rejects embedded credentials, `?query`, `#fragment`, and strips an accidental trailing `/rest`.
 */
function normalizeBaseUrl(rawUrl, allowInsecureHttp) {
  const allowHttp = allowInsecureHttp !== false;
  const trimmed = String(rawUrl == null ? "" : rawUrl).trim();
  if (!trimmed) {
    throw createPluginError("SETUP_REQUIRED", "Server URL must not be blank");
  }
  let parsed;
  try {
    parsed = new URL(trimmed);
  } catch (_) {
    throw createPluginError("SETUP_REQUIRED", "Invalid server URL: " + trimmed);
  }
  if (parsed.username || parsed.password) {
    throw createPluginError("SETUP_REQUIRED", "Server URL must not contain embedded credentials");
  }
  if (parsed.search || parsed.hash || trimmed.indexOf("?") >= 0 || trimmed.indexOf("#") >= 0) {
    throw createPluginError("SETUP_REQUIRED", "Server URL must not contain query or fragment components");
  }
  const scheme = String(parsed.protocol || "").replace(/:$/, "").toLowerCase();
  if (scheme !== "https" && scheme !== "http") {
    throw createPluginError("SETUP_REQUIRED", "Unsupported server URL scheme: " + scheme);
  }
  if (scheme === "http" && !allowHttp) {
    throw createPluginError("SETUP_REQUIRED", "Plaintext HTTP is disabled for this endpoint");
  }

  const rawSegments = String(parsed.pathname || "").split("/");
  const cleanedSegments = [];
  for (let i = 0; i < rawSegments.length; i++) {
    if (rawSegments[i].length > 0) cleanedSegments.push(rawSegments[i]);
  }
  if (cleanedSegments.length > 0 && cleanedSegments[cleanedSegments.length - 1] === "rest") {
    cleanedSegments.pop();
  }

  let portSuffix = "";
  if (parsed.port) {
    portSuffix = ":" + parsed.port;
  } else if (hasExplicitPort(trimmed)) {
    const defPort = defaultPortForScheme(scheme);
    if (defPort) portSuffix = ":" + defPort;
  }

  const pathSuffix = cleanedSegments.length > 0 ? "/" + cleanedSegments.join("/") : "";
  return scheme + "://" + parsed.hostname + portSuffix + pathSuffix;
}

/**
 * Builds `<normalizedBaseUrl>/rest/<endpoint>` preserving any reverse-proxy subpath.
 */
function buildEndpointUrl(baseUrl, endpoint, allowInsecureHttp) {
  const normalizedBase = normalizeBaseUrl(baseUrl, allowInsecureHttp);
  let cleaned = String(endpoint == null ? "" : endpoint).trim().replace(/^\/+|\/+$/g, "");
  if (cleaned.startsWith("rest/")) {
    cleaned = cleaned.slice(5).replace(/^\/+|\/+$/g, "");
  }
  if (!cleaned) {
    throw createPluginError("SCRIPT_ERROR", "Subsonic endpoint must not be blank");
  }
  const segments = cleaned.split("/").filter(Boolean).map(encodeURIComponent);
  return normalizedBase + "/rest/" + segments.join("/");
}

function normalizeEndpointEntry(entry, index) {
  if (!entry) return null;
  if (typeof entry === "string") {
    const raw = entry.trim();
    if (!raw) return null;
    try {
      const normalizedUrl = normalizeBaseUrl(raw, true);
      return {
        id: index === 0 ? "primary" : "endpoint_" + index,
        label: "",
        url: raw,
        normalizedUrl: normalizedUrl,
        allowInsecureHttp: normalizedUrl.startsWith("http://"),
        hasPinnedCert: false,
        networkScope: "ANY",
        isPreferred: index === 0,
        isActive: index === 0
      };
    } catch (_) {
      return null;
    }
  }
  if (typeof entry !== "object") return null;
  if (entry.enabled === false) return null;
  const rawUrl = String(entry.url || "").trim();
  if (!rawUrl) return null;
  const allowInsecureHttp = entry.allowInsecureHttp !== false;
  let normalizedUrl;
  try {
    normalizedUrl = normalizeBaseUrl(rawUrl, allowInsecureHttp);
  } catch (_) {
    return null;
  }
  const id = String(entry.id || (index === 0 ? "primary" : "endpoint_" + index)).trim();
  return {
    id: id,
    label: String(entry.label || "").trim(),
    url: rawUrl,
    normalizedUrl: normalizedUrl,
    allowInsecureHttp: allowInsecureHttp,
    hasPinnedCert: Boolean(entry.hasPinnedCert || (entry.tlsMode === "PINNED_SHA256" && entry.pinnedCertSha256)),
    networkScope: String(entry.networkScope || "ANY"),
    isPreferred: Boolean(entry.isPreferred),
    isActive: Boolean(entry.isActive)
  };
}

function parseEndpointsFromUserVariable() {
  const vars = readUserVariables();
  const raw = String(vars.endpoints == null ? "" : vars.endpoints).trim();
  if (!raw) return [];

  if (raw.startsWith("http://") || raw.startsWith("https://")) {
    const single = normalizeEndpointEntry(raw, 0);
    return single ? [single] : [];
  }

  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch (_) {
    return [];
  }

  if (Array.isArray(parsed)) {
    const out = [];
    for (let i = 0; i < parsed.length; i++) {
      const ep = normalizeEndpointEntry(parsed[i], i);
      if (ep) out.push(ep);
    }
    return out;
  }

  if (parsed && typeof parsed === "object" && Array.isArray(parsed.endpoints)) {
    const routeMode = String(parsed.routeMode || "AUTO").toUpperCase();
    const preferredId = parsed.preferredEndpointId ? String(parsed.preferredEndpointId).trim() : null;
    const all = [];
    for (let i = 0; i < parsed.endpoints.length; i++) {
      const ep = normalizeEndpointEntry(parsed.endpoints[i], i);
      if (ep) {
        if (preferredId && ep.id === preferredId) ep.isPreferred = true;
        all.push(ep);
      }
    }
    if (preferredId) {
      const preferredIdx = all.findIndex(function (e) { return e.id === preferredId; });
      if (preferredIdx >= 0) {
        if (routeMode === "LOCK_PINNED") {
          return [all[preferredIdx]];
        }
        if (preferredIdx > 0 && (routeMode === "PREFER_PINNED" || routeMode === "AUTO")) {
          const picked = all.splice(preferredIdx, 1)[0];
          all.unshift(picked);
        }
      }
    }
    return all;
  }
  return [];
}

/**
 * Returns ordered candidate endpoints from host `env.endpoints` (already sorted by
 * `ServerEndpointResolver`), falling back to parsing `userVariables.endpoints` JSON.
 */
function getCandidateEndpoints() {
  const out = [];
  const seen = Object.create(null);

  if (typeof env !== "undefined" && env && Array.isArray(env.endpoints) && env.endpoints.length > 0) {
    for (let i = 0; i < env.endpoints.length; i++) {
      const ep = normalizeEndpointEntry(env.endpoints[i], i);
      if (ep && !seen[ep.id + "|" + ep.normalizedUrl]) {
        seen[ep.id + "|" + ep.normalizedUrl] = true;
        out.push(ep);
      }
    }
  }

  if (out.length === 0) {
    const fallback = parseEndpointsFromUserVariable();
    for (let i = 0; i < fallback.length; i++) {
      const ep = fallback[i];
      if (ep && !seen[ep.id + "|" + ep.normalizedUrl]) {
        seen[ep.id + "|" + ep.normalizedUrl] = true;
        out.push(ep);
      }
    }
  }

  if (out.length === 0) {
    throw createPluginError(
      "SETUP_REQUIRED",
      safeTranslate("err.setupEndpoints", "Please configure at least one server endpoint in plugin settings.")
    );
  }
  return out;
}

function getEndpointsFingerprint() {
  try {
    const list = getCandidateEndpoints();
    return list.map(function (e) { return e.normalizedUrl; }).sort().join("|");
  } catch (_) {
    return "";
  }
}

function reportEndpointOutcome(endpointId, result) {
  if (!endpointId) return;
  try {
    if (typeof env !== "undefined" && env && typeof env.reportEndpointOutcome === "function") {
      env.reportEndpointOutcome(String(endpointId), {
        ok: Boolean(result && result.ok),
        latencyMs: result && typeof result.latencyMs === "number" && isFinite(result.latencyMs)
          ? Math.max(0, Math.floor(result.latencyMs))
          : 0,
        statusCode: result && typeof result.statusCode === "number" && isFinite(result.statusCode)
          ? Math.floor(result.statusCode)
          : 0,
        errorCode: result && result.errorCode ? String(result.errorCode) : null
      });
    }
  } catch (_) {}
}

module.exports = {
  normalizeBaseUrl,
  buildEndpointUrl,
  getCandidateEndpoints,
  getEndpointsFingerprint,
  reportEndpointOutcome
};
