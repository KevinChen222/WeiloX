"use strict";

const data = require("./data.json");

const IMG_BASE = data.hosts.imgBase;
const AUTH_BASE = data.hosts.authBase;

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
    userAgent: "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
    acceptLanguage: "en-US,en;q=0.9",
    getUserVariables: function () { return {}; },
    storage: {
      get: function (k) {
        return Object.prototype.hasOwnProperty.call(fallbackStore, k) ? fallbackStore[k] : null;
      },
      set: function (k, v) {
        if (v === undefined) delete fallbackStore[k];
        else fallbackStore[k] = v;
      },
      remove: function (k) { delete fallbackStore[k]; },
      keys: function () { return Object.keys(fallbackStore); }
    },
    cookies: {
      get: function () { return {}; },
      getHeader: function () { return ""; }
    },
    t: function (text) { return String(text); }
  };
}

function tr(key, params) {
  return safeEnv().t(key, params);
}

function ensureDeviceId() {
  const store = safeEnv().storage;
  let deviceId = store.get("deviceId");
  if (!deviceId) {
    deviceId = "demo-pkg-device-v2035";
    store.set("deviceId", deviceId);
  }
  return String(deviceId);
}

async function createQr() {
  const key = "demo_pkg_qr_" + Date.now();
  safeEnv().storage.set("qrPollStep", 0);
  return {
    key: key,
    qrUrl: AUTH_BASE + "/qr?key=" + encodeURIComponent(key),
    expiresInSec: 180
  };
}

async function pollQr(key) {
  const store = safeEnv().storage;
  const step = Number(store.get("qrPollStep") || 0) + 1;
  store.set("qrPollStep", step);
  if (step === 1) {
    return { status: "WAITING", message: tr("auth.qr.waiting", { key: key }) };
  }
  if (step === 2) {
    return {
      status: "SCANNED",
      message: tr("auth.qr.scanned"),
      account: {
        nickname: "Demo Listener",
        avatarUrl: IMG_BASE + "/avatars/demo.jpg?w=240&h=240"
      }
    };
  }
  store.set("demoSignedIn", true);
  return {
    status: "AUTHORIZED",
    message: tr("auth.qr.authorized"),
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

async function getAuthStatus() {
  const vars = safeEnv().getUserVariables();
  const signedIn = Boolean(safeEnv().storage.get("demoSignedIn")) || Boolean(vars.apiToken);
  if (!signedIn) {
    return { loggedIn: false, message: tr("auth.guest") };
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
}

async function logout() {
  safeEnv().storage.remove("demoSignedIn");
  safeEnv().storage.remove("qrPollStep");
}

module.exports = {
  createPluginError: createPluginError,
  safeEnv: safeEnv,
  tr: tr,
  ensureDeviceId: ensureDeviceId,
  createQr: createQr,
  pollQr: pollQr,
  getAuthStatus: getAuthStatus,
  logout: logout
};
