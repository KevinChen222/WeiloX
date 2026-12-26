"use strict";

const auth = require("./auth");
const endpoints = require("./endpoints");
const capabilities = require("./capabilities");

const SUBSONIC_ERR_GENERIC = 0;
const SUBSONIC_ERR_MISSING_PARAMETER = 10;
const SUBSONIC_ERR_INCOMPATIBLE_CLIENT = 20;
const SUBSONIC_ERR_INCOMPATIBLE_SERVER = 30;
const SUBSONIC_ERR_WRONG_CREDENTIALS = 40;
const SUBSONIC_ERR_TOKEN_AUTH_NOT_SUPPORTED = 41;
const SUBSONIC_ERR_INVALID_API_KEY = 44;
const SUBSONIC_ERR_NOT_AUTHORIZED = 50;
const SUBSONIC_ERR_TRIAL_OVER = 60;
const SUBSONIC_ERR_NOT_FOUND = 70;

/**
 * Encodes `[key, value]` pairs with repeated keys (`id=1&id=2`), never bracket syntax.
 */
function encodeParams(pairs) {
  if (!Array.isArray(pairs) || pairs.length === 0) return "";
  const parts = [];
  for (let i = 0; i < pairs.length; i++) {
    const pair = pairs[i];
    if (!pair || pair.length < 2) continue;
    if (pair[1] === undefined || pair[1] === null) continue;
    parts.push(encodeURIComponent(String(pair[0])) + "=" + encodeURIComponent(String(pair[1])));
  }
  return parts.join("&");
}

/**
 * Parses an HTTP `Retry-After` header (integer delay-seconds or RFC-1123 HTTP-date) into milliseconds.
 */
function parseRetryAfterMs(headerValue, nowMs) {
  const raw = String(headerValue == null ? "" : headerValue).trim();
  if (!raw) return null;
  if (/^\d+$/.test(raw)) {
    const sec = parseInt(raw, 10);
    if (!isFinite(sec)) return null;
    return Math.max(0, sec) * 1000;
  }
  const parsedDate = Date.parse(raw);
  if (!isFinite(parsedDate)) return null;
  const now = typeof nowMs === "number" ? nowMs : Date.now();
  return Math.max(0, parsedDate - now);
}

function mapSubsonicErrorCode(subsonicCode, httpStatus, retryAfterMs) {
  if (httpStatus === 429 || retryAfterMs != null) return "RATE_LIMITED";
  if (
    subsonicCode === SUBSONIC_ERR_WRONG_CREDENTIALS ||
    subsonicCode === SUBSONIC_ERR_TOKEN_AUTH_NOT_SUPPORTED ||
    subsonicCode === SUBSONIC_ERR_INVALID_API_KEY ||
    httpStatus === 401
  ) {
    return "AUTH_EXPIRED";
  }
  if (subsonicCode === SUBSONIC_ERR_NOT_AUTHORIZED || httpStatus === 403) {
    return "AUTH_REQUIRED";
  }
  if (subsonicCode === SUBSONIC_ERR_TRIAL_OVER) {
    return "SUBSCRIPTION_REQUIRED";
  }
  if (
    subsonicCode === SUBSONIC_ERR_INCOMPATIBLE_CLIENT ||
    subsonicCode === SUBSONIC_ERR_INCOMPATIBLE_SERVER
  ) {
    return "UNSUPPORTED";
  }
  if (subsonicCode === SUBSONIC_ERR_NOT_FOUND) {
    return "UNAVAILABLE";
  }
  return "INVALID_RESPONSE";
}

function tryExtractSubsonicError(bodyText) {
  if (!bodyText) return null;
  try {
    const parsed = JSON.parse(bodyText);
    const resp = parsed && parsed["subsonic-response"];
    if (resp && resp.error && typeof resp.error === "object") {
      return {
        code: typeof resp.error.code === "number" ? resp.error.code : SUBSONIC_ERR_GENERIC,
        message: resp.error.message ? String(resp.error.message).trim() : ""
      };
    }
  } catch (_) {}
  return null;
}

function summarizeParseError(parseErr) {
  if (parseErr === null) return "null";
  if (parseErr === undefined) return "undefined";
  if (typeof parseErr === "object") {
    try {
      const name = typeof parseErr.name === "string" ? parseErr.name.trim() : "";
      const msg = typeof parseErr.message === "string" ? parseErr.message.trim() : "";
      let summary = "";
      if (name && msg) {
        summary = msg.indexOf(name) === 0 ? msg : name + ": " + msg;
      } else if (msg) {
        summary = msg;
      } else if (name) {
        summary = name;
      } else {
        summary = String(parseErr).trim();
      }
      if (!summary) return "error";
      return summary.length > 240 ? summary.slice(0, 240) + "..." : summary;
    } catch (_) {
      return "error";
    }
  }
  try {
    const text = String(parseErr).trim();
    if (!text) return typeof parseErr;
    return text.length > 240 ? text.slice(0, 240) + "..." : text;
  } catch (_) {
    return typeof parseErr;
  }
}

function parseSubsonicHttpResponse(status, statusText, bodyText, retryAfterMs) {
  if (status < 200 || status >= 300) {
    const subsonicErr = tryExtractSubsonicError(bodyText);
    if (subsonicErr) {
      const code = mapSubsonicErrorCode(subsonicErr.code, status, retryAfterMs);
      throw auth.createPluginError(
        code,
        subsonicErr.message || ("Subsonic error " + subsonicErr.code),
        {
          httpStatus: status,
          retryAfterMs: retryAfterMs,
          subsonicCode: subsonicErr.code
        }
      );
    }
    if (status === 403) {
      throw auth.createPluginError("AUTH_REQUIRED", "HTTP 403 Forbidden", {
        httpStatus: 403,
        retryAfterMs: retryAfterMs,
        subsonicCode: SUBSONIC_ERR_NOT_AUTHORIZED
      });
    }
    if (status === 401) {
      throw auth.createPluginError("AUTH_EXPIRED", "HTTP 401 Unauthorized", {
        httpStatus: 401,
        retryAfterMs: retryAfterMs
      });
    }
    if (status === 429) {
      throw auth.createPluginError("RATE_LIMITED", "HTTP 429 Too Many Requests", {
        httpStatus: 429,
        retryAfterMs: retryAfterMs,
        unknownRecovery: retryAfterMs == null,
        isHttpStatusError: true
      });
    }
    const errCode = status >= 500 ? "NETWORK" : "INVALID_RESPONSE";
    throw auth.createPluginError(
      errCode,
      ("HTTP " + status + " " + String(statusText || "")).trim(),
      {
        httpStatus: status,
        retryAfterMs: retryAfterMs,
        isHttpStatusError: true
      }
    );
  }

  let parsed;
  try {
    parsed = JSON.parse(bodyText || "");
  } catch (parseErr) {
    const detail = summarizeParseError(parseErr);
    const len = typeof bodyText === "string" ? bodyText.length : String(bodyText == null ? "" : bodyText).length;
    throw auth.createPluginError(
      "INVALID_RESPONSE",
      "Invalid JSON in Subsonic response (" + detail + ", bytes=" + len + ")",
      {
        httpStatus: status,
        retryAfterMs: retryAfterMs,
        isHttpStatusError: retryAfterMs != null
      }
    );
  }

  const payload = parsed && parsed["subsonic-response"];
  if (!payload || typeof payload !== "object") {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing subsonic-response envelope", {
      httpStatus: status
    });
  }

  if (String(payload.status || "").toLowerCase() !== "ok" || payload.error) {
    const errCodeNum = payload.error && typeof payload.error.code === "number"
      ? payload.error.code
      : SUBSONIC_ERR_GENERIC;
    const errMsg = (payload.error && payload.error.message && String(payload.error.message).trim()) ||
      ("Subsonic request failed (status=" + String(payload.status || "failed") + ")");
    const pluginCode = mapSubsonicErrorCode(errCodeNum, null, retryAfterMs);
    throw auth.createPluginError(pluginCode, errMsg, {
      retryAfterMs: retryAfterMs,
      subsonicCode: errCodeNum
    });
  }

  return payload;
}

function isCertUntrustedError(err) {
  if (!err) return false;
  if (err.isCertUntrusted === true) return true;
  const code = String(err.code || "").toUpperCase();
  if (code === "CERT_UNTRUSTED" || code === "SSL_ERROR" || code === "TLS_ERROR") return true;
  const msg = String(err.message || "").toLowerCase();
  return (
    msg.indexOf("cert_untrusted") >= 0 ||
    msg.indexOf("certificate pin mismatch") >= 0 ||
    msg.indexOf("untrusted certificate") >= 0 ||
    msg.indexOf("self-signed") >= 0 ||
    msg.indexOf("sslpeerunverified") >= 0 ||
    msg.indexOf("certpathvalidator") >= 0
  );
}

function normalizeTransportError(err) {
  if (!err || typeof err !== "object") {
    return auth.createPluginError("NETWORK", String(err || "Network request failed"));
  }
  if (err.subsonicCode !== undefined || err.isHttpStatusError) {
    return err;
  }
  if (isCertUntrustedError(err)) {
    return auth.createPluginError("NETWORK", "CERT_UNTRUSTED: " + String(err.message || "Untrusted TLS certificate"), {
      isCertUntrusted: true
    });
  }
  const rawCode = String(err.code || "").toUpperCase();
  if (rawCode === "TIMEOUT" || rawCode === "ETIMEDOUT" || err.name === "TimeoutError" || err.name === "AbortError") {
    return auth.createPluginError("TIMEOUT", err.message || "Request timed out", {
      httpStatus: err.httpStatus,
      retryAfterMs: err.retryAfterMs
    });
  }
  if (rawCode === "RATE_LIMITED" || err.httpStatus === 429) {
    return auth.createPluginError("RATE_LIMITED", err.message || "Rate limited", {
      httpStatus: err.httpStatus || 429,
      retryAfterMs: err.retryAfterMs,
      unknownRecovery: err.unknownRecovery === true || err.retryAfterMs == null
    });
  }
  if (
    rawCode === "AUTH_EXPIRED" ||
    rawCode === "AUTH_REQUIRED" ||
    rawCode === "SETUP_REQUIRED" ||
    rawCode === "INVALID_RESPONSE" ||
    rawCode === "UNSUPPORTED" ||
    rawCode === "UNAVAILABLE" ||
    rawCode === "SUBSCRIPTION_REQUIRED" ||
    rawCode === "SCRIPT_ERROR"
  ) {
    return err;
  }
  return auth.createPluginError("NETWORK", err.message || "Network request failed", {
    httpStatus: err.httpStatus,
    retryAfterMs: err.retryAfterMs
  });
}

function isFailoverAllowed(err) {
  if (!err) return false;
  if (isCertUntrustedError(err)) return false;
  if (err.retryAfterMs != null) return false;
  if (typeof err.subsonicCode === "number") return false;
  const code = String(err.code || "").toUpperCase();
  if (
    code === "AUTH_EXPIRED" ||
    code === "AUTH_REQUIRED" ||
    code === "RATE_LIMITED" ||
    code === "SETUP_REQUIRED" ||
    code === "SUBSCRIPTION_REQUIRED" ||
    code === "UNSUPPORTED" ||
    code === "UNAVAILABLE" ||
    code === "INVALID_RESPONSE" ||
    code === "SCRIPT_ERROR"
  ) {
    return false;
  }
  if (err.isHttpStatusError) {
    const st = Number(err.httpStatus) || 0;
    return st >= 502 && st <= 504;
  }
  if (typeof err.httpStatus === "number" && err.httpStatus > 0) {
    return err.httpStatus >= 502 && err.httpStatus <= 504;
  }
  return code === "NETWORK" || code === "TIMEOUT";
}

function classifyOutcomeErrorCode(err) {
  if (!err) return "UNREACHABLE";
  if (err.code === "RATE_LIMITED" || err.httpStatus === 429 || err.retryAfterMs != null) {
    return "RATE_LIMITED";
  }
  if (
    err.code === "AUTH_EXPIRED" ||
    err.code === "AUTH_REQUIRED" ||
    err.httpStatus === 401 ||
    err.httpStatus === 403 ||
    err.subsonicCode === SUBSONIC_ERR_WRONG_CREDENTIALS ||
    err.subsonicCode === SUBSONIC_ERR_TOKEN_AUTH_NOT_SUPPORTED ||
    err.subsonicCode === SUBSONIC_ERR_INVALID_API_KEY ||
    err.subsonicCode === SUBSONIC_ERR_NOT_AUTHORIZED
  ) {
    return "AUTH_FAILED";
  }
  return "UNREACHABLE";
}

/**
 * Executes an OpenSubsonic REST request with automatic `formPost` negotiation,
 * multi-endpoint failover (only on eligible reachability / 502-504 errors),
 * fresh salt per attempt, and non-TLS endpoint telemetry reporting.
 */
async function executeSubsonicRequest(options) {
  const opts = options || {};
  const endpoint = String(opts.endpoint || "").trim();
  const extraParams = Array.isArray(opts.params) ? opts.params : [];
  const authenticated = opts.authenticated !== false;
  const allowFailover = opts.allowFailover !== false && !opts.singleAttemptEndpoint;
  const followRedirects = opts.followRedirects !== false;
  const explicitTimeoutMs = typeof opts.timeoutMs === "number" && opts.timeoutMs > 0 ? opts.timeoutMs : null;
  const defaultTimeoutMs = explicitTimeoutMs || 12000;

  const authConfig = authenticated ? auth.getAuthConfig() : null;
  const candidateList = opts.singleAttemptEndpoint
    ? [opts.singleAttemptEndpoint]
    : endpoints.getCandidateEndpoints();

  const cachedCaps = capabilities.getCachedCapabilities();
  const useFormPost = typeof opts.useFormPost === "boolean"
    ? opts.useFormPost
    : (authenticated && Number(cachedCaps.formPost) >= 1);

  let lastError = null;
  const maxAttempts = allowFailover ? candidateList.length : 1;

  for (let i = 0; i < maxAttempts; i++) {
    const ep = candidateList[i];
    const startMs = Date.now();
    const attemptTimeoutMs =
      !explicitTimeoutMs && maxAttempts > 1 && i < maxAttempts - 1
        ? Math.min(defaultTimeoutMs, 7500)
        : defaultTimeoutMs;
    try {
      const baseParams = authenticated
        ? auth.buildAuthenticatedParams(authConfig)
        : auth.buildUnauthenticatedParams();
      const allParams = baseParams.concat(extraParams);
      const endpointUrl = endpoints.buildEndpointUrl(ep.normalizedUrl, endpoint, ep.allowInsecureHttp);
      const encoded = encodeParams(allParams);

      let requestUrl = endpointUrl;
      const fetchOpts = {
        method: useFormPost ? "POST" : "GET",
        headers: {
          Accept: "application/json"
        },
        redirect: followRedirects ? "follow" : "manual",
        timeout: attemptTimeoutMs
      };
      if (useFormPost) {
        fetchOpts.headers["Content-Type"] = "application/x-www-form-urlencoded; charset=utf-8";
        fetchOpts.body = encoded;
      } else if (encoded) {
        requestUrl = endpointUrl + "?" + encoded;
      }

      const resp = await fetch(requestUrl, fetchOpts);
      const retryAfterHeader = resp.headers && typeof resp.headers.get === "function"
        ? resp.headers.get("retry-after")
        : null;
      const retryAfterMs = parseRetryAfterMs(retryAfterHeader);
      const bodyText = await resp.text();
      const payload = parseSubsonicHttpResponse(resp.status, resp.statusText, bodyText, retryAfterMs);
      const latencyMs = Math.max(0, Date.now() - startMs);

      capabilities.observeResponseMetadata(payload);
      endpoints.reportEndpointOutcome(ep.id, {
        ok: true,
        latencyMs: latencyMs,
        statusCode: resp.status,
        errorCode: null
      });

      return {
        response: payload,
        endpoint: ep,
        latencyMs: latencyMs
      };
    } catch (rawErr) {
      const err = normalizeTransportError(rawErr);
      lastError = err;
      const latencyMs = Math.max(0, Date.now() - startMs);

      // Host OkHttpPluginHttpProxy owns CERT_UNTRUSTED telemetry; JS never overwrites TLS trust state.
      if (!isCertUntrustedError(err)) {
        const shouldReport =
          isFailoverAllowed(err) ||
          err.code === "AUTH_EXPIRED" ||
          err.code === "AUTH_REQUIRED" ||
          err.code === "RATE_LIMITED" ||
          err.httpStatus === 401 ||
          err.httpStatus === 403 ||
          err.httpStatus === 429 ||
          err.retryAfterMs != null;
        if (shouldReport) {
          endpoints.reportEndpointOutcome(ep.id, {
            ok: false,
            latencyMs: latencyMs,
            statusCode: err.httpStatus || 0,
            errorCode: classifyOutcomeErrorCode(err)
          });
        }
      }

      const hasNext = i + 1 < maxAttempts;
      if (!hasNext || !isFailoverAllowed(err)) {
        throw err;
      }
    }
  }

  throw lastError || auth.createPluginError("NETWORK", "No reachable server endpoint");
}

module.exports = {
  SUBSONIC_ERR_GENERIC,
  SUBSONIC_ERR_MISSING_PARAMETER,
  SUBSONIC_ERR_INCOMPATIBLE_CLIENT,
  SUBSONIC_ERR_INCOMPATIBLE_SERVER,
  SUBSONIC_ERR_WRONG_CREDENTIALS,
  SUBSONIC_ERR_TOKEN_AUTH_NOT_SUPPORTED,
  SUBSONIC_ERR_INVALID_API_KEY,
  SUBSONIC_ERR_NOT_AUTHORIZED,
  SUBSONIC_ERR_TRIAL_OVER,
  SUBSONIC_ERR_NOT_FOUND,
  encodeParams,
  parseRetryAfterMs,
  parseSubsonicHttpResponse,
  normalizeTransportError,
  isCertUntrustedError,
  isFailoverAllowed,
  executeSubsonicRequest
};
