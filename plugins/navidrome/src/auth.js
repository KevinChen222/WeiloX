"use strict";

const CryptoJS = require("crypto-js");

const API_VERSION = "1.16.1";
const CLIENT_NAME = "WeiloX";
const RESPONSE_FORMAT = "json";
const AUTH_MODE_TOKEN_SALT = "token_salt";
const AUTH_MODE_API_KEY = "api_key";
const SALT_BYTES = 12; // 24 lowercase hex characters (>= 12-char Subsonic requirement)

function createPluginError(code, message, meta) {
  const err = new Error(message || code || "Plugin error");
  if (code) err.code = code;
  if (meta && typeof meta === "object") {
    if (typeof meta.httpStatus === "number" && isFinite(meta.httpStatus) && meta.httpStatus > 0) {
      err.httpStatus = Math.floor(meta.httpStatus);
    }
    if (typeof meta.retryAfterMs === "number" && isFinite(meta.retryAfterMs) && meta.retryAfterMs >= 0) {
      err.retryAfterMs = Math.floor(meta.retryAfterMs);
    }
    if (meta.unknownRecovery === true) {
      err.unknownRecovery = true;
    }
    if (typeof meta.subsonicCode === "number" && isFinite(meta.subsonicCode)) {
      err.subsonicCode = meta.subsonicCode;
    }
    if (meta.isHttpStatusError === true) {
      err.isHttpStatusError = true;
    }
    if (meta.isCertUntrusted === true) {
      err.isCertUntrusted = true;
    }
  }
  return err;
}

function safeTranslate(key, fallback) {
  try {
    if (typeof env !== "undefined" && env && typeof env.t === "function") {
      const translated = env.t(key, fallback);
      if (translated) return translated;
    }
  } catch (_) {}
  return fallback || key;
}

function readUserVariables() {
  try {
    if (typeof env !== "undefined" && env && typeof env.getUserVariables === "function") {
      const vars = env.getUserVariables();
      if (vars && typeof vars === "object") return vars;
    }
  } catch (_) {}
  return {};
}

function normalizeAuthMode(rawMode, vars) {
  const cleaned = String(rawMode == null ? "" : rawMode).trim().toLowerCase();
  if (cleaned === "api_key" || cleaned === "apikey" || cleaned === "open_subsonic_api_key") {
    return AUTH_MODE_API_KEY;
  }
  if (cleaned === "token_salt" || cleaned === "tokensalt" || cleaned === "subsonic_token_salt") {
    return AUTH_MODE_TOKEN_SALT;
  }
  const hasApiKey = Boolean(String(vars.apiKey || "").trim());
  const hasPassword = Boolean(String(vars.password || "").trim());
  if (hasApiKey && !hasPassword) {
    return AUTH_MODE_API_KEY;
  }
  return AUTH_MODE_TOKEN_SALT;
}

function getAuthConfig() {
  const vars = readUserVariables();
  const authMode = normalizeAuthMode(vars.authMode, vars);
  const username = String(vars.username == null ? "" : vars.username).trim();
  const password = String(vars.password == null ? "" : vars.password);
  const apiKey = String(vars.apiKey == null ? "" : vars.apiKey).trim();

  if (authMode === AUTH_MODE_API_KEY) {
    if (!apiKey) {
      throw createPluginError(
        "SETUP_REQUIRED",
        safeTranslate("err.setupCredentials", "Please configure your server credentials in plugin settings.")
      );
    }
    return {
      authMode: AUTH_MODE_API_KEY,
      username: username || null,
      apiKey: apiKey
    };
  }

  if (!username || !password) {
    throw createPluginError(
      "SETUP_REQUIRED",
      safeTranslate("err.setupCredentials", "Please configure your server credentials in plugin settings.")
    );
  }
  return {
    authMode: AUTH_MODE_TOKEN_SALT,
    username: username,
    password: password
  };
}

function getDefaultMusicFolderId() {
  const vars = readUserVariables();
  const raw = String(vars.musicFolderId == null ? "" : vars.musicFolderId).trim();
  return raw || null;
}

/**
 * Generates a cryptographically secure 24-char hex salt via host JCA SecureRandom
 * (`CryptoJS.lib.WordArray.random(12)`).
 */
function generateSalt() {
  const salt = CryptoJS.lib.WordArray.random(SALT_BYTES).toString(CryptoJS.enc.Hex);
  if (!salt || salt.length < 12) {
    throw createPluginError("SCRIPT_ERROR", "Failed to generate cryptographically secure Subsonic salt");
  }
  return salt;
}

function md5Hex(input) {
  return CryptoJS.MD5(String(input == null ? "" : input)).toString(CryptoJS.enc.Hex);
}

/**
 * Computes a non-reversible SHA-256 prefix for keying cached metadata (such as `tokenInfo`
 * username) without ever persisting raw credentials in `env.storage`.
 */
function apiKeyCachePrefix(apiKey) {
  return CryptoJS.SHA256(String(apiKey || "")).toString(CryptoJS.enc.Hex).slice(0, 16);
}

function buildUnauthenticatedParams() {
  return [
    ["v", API_VERSION],
    ["c", CLIENT_NAME],
    ["f", RESPONSE_FORMAT]
  ];
}

/**
 * Builds OpenSubsonic authentication query/form parameters.
 * Plaintext password (`p=`) is never generated.
 */
function buildAuthenticatedParams(authConfig, saltProvider) {
  const cfg = authConfig || getAuthConfig();
  if (cfg.authMode === AUTH_MODE_API_KEY) {
    return [
      ["apiKey", cfg.apiKey],
      ["v", API_VERSION],
      ["c", CLIENT_NAME],
      ["f", RESPONSE_FORMAT]
    ];
  }
  const salt = typeof saltProvider === "function" ? String(saltProvider()) : generateSalt();
  if (salt.length < 12) {
    throw createPluginError("SCRIPT_ERROR", "Subsonic salt must be at least 12 characters");
  }
  const token = md5Hex(cfg.password + salt);
  return [
    ["u", cfg.username],
    ["t", token],
    ["s", salt],
    ["v", API_VERSION],
    ["c", CLIENT_NAME],
    ["f", RESPONSE_FORMAT]
  ];
}

module.exports = {
  API_VERSION,
  CLIENT_NAME,
  RESPONSE_FORMAT,
  AUTH_MODE_TOKEN_SALT,
  AUTH_MODE_API_KEY,
  createPluginError,
  safeTranslate,
  readUserVariables,
  getAuthConfig,
  getDefaultMusicFolderId,
  generateSalt,
  md5Hex,
  apiKeyCachePrefix,
  buildUnauthenticatedParams,
  buildAuthenticatedParams
};
