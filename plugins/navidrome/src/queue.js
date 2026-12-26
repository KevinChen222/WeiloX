"use strict";

const capabilities = require("./capabilities");
const http = require("./http");
const mappers = require("./mappers");

function isIndexBasedQueueUnsupported(err) {
  if (!err || typeof err !== "object") return false;
  if (err.retryAfterMs != null) return false;
  if (err.code === "AUTH_EXPIRED" || err.code === "AUTH_REQUIRED" || err.code === "SETUP_REQUIRED") {
    return false;
  }
  if (err.isHttpStatusError) {
    return err.httpStatus === 400 || err.httpStatus === 404 || err.httpStatus === 501;
  }
  if (typeof err.subsonicCode === "number") {
    return (
      err.subsonicCode === http.SUBSONIC_ERR_GENERIC ||
      err.subsonicCode === http.SUBSONIC_ERR_MISSING_PARAMETER ||
      err.subsonicCode === http.SUBSONIC_ERR_INCOMPATIBLE_CLIENT ||
      err.subsonicCode === http.SUBSONIC_ERR_INCOMPATIBLE_SERVER
    );
  }
  return false;
}

async function getPlayQueue() {
  let caps = capabilities.getCachedCapabilities();
  if (Number(caps.indexBasedQueue) < 1 && !capabilities.isCacheFresh(caps)) {
    caps = await capabilities.ensureCapabilities();
  }
  const tryIndexQueue = Number(caps.indexBasedQueue) >= 1;

  if (tryIndexQueue) {
    try {
      const res = await http.executeSubsonicRequest({
        endpoint: "getPlayQueueByIndex",
        params: []
      });
      if (res.response && res.response.playQueueByIndex) {
        return mappers.mapPlayQueue(res.response.playQueueByIndex, true);
      }
      if (res.response && res.response.playQueue) {
        return mappers.mapPlayQueue(res.response.playQueue, false);
      }
      return null;
    } catch (err) {
      if (err && err.subsonicCode === http.SUBSONIC_ERR_NOT_FOUND) {
        return null;
      }
      if (!isIndexBasedQueueUnsupported(err)) {
        throw err;
      }
    }
  }

  try {
    const res = await http.executeSubsonicRequest({
      endpoint: "getPlayQueue",
      params: []
    });
    return mappers.mapPlayQueue(res.response && res.response.playQueue, false);
  } catch (err) {
    if (err && err.subsonicCode === http.SUBSONIC_ERR_NOT_FOUND) {
      return null;
    }
    throw err;
  }
}

async function savePlayQueue(payload) {
  const data = payload && typeof payload === "object" ? payload : {};
  const songIds = [];
  if (Array.isArray(data.songIds)) {
    for (let i = 0; i < data.songIds.length; i++) {
      const id = mappers.idString(data.songIds[i]);
      if (id) songIds.push(id);
    }
  } else if (Array.isArray(data.songs)) {
    for (let i = 0; i < data.songs.length; i++) {
      const id = mappers.idString(data.songs[i] && data.songs[i].id);
      if (id) songIds.push(id);
    }
  }

  const positionMs = typeof data.positionMs === "number" && isFinite(data.positionMs) && data.positionMs >= 0
    ? Math.trunc(data.positionMs)
    : null;
  const rawIdx = typeof data.currentIndex === "number" && isFinite(data.currentIndex)
    ? Math.trunc(data.currentIndex)
    : null;
  const currentIndex = rawIdx !== null && rawIdx >= 0 && rawIdx < songIds.length ? rawIdx : null;
  const currentSongId =
    mappers.idString(data.currentSongId) ||
    (currentIndex !== null ? songIds[currentIndex] : null);

  let caps = capabilities.getCachedCapabilities();
  if (Number(caps.indexBasedQueue) < 1 && !capabilities.isCacheFresh(caps)) {
    caps = await capabilities.ensureCapabilities();
  }
  const tryIndexQueue = Number(caps.indexBasedQueue) >= 1;

  if (tryIndexQueue) {
    const byIndexParams = [];
    for (let i = 0; i < songIds.length; i++) {
      byIndexParams.push(["id", songIds[i]]);
    }
    if (currentIndex !== null) {
      byIndexParams.push(["currentIndex", String(currentIndex)]);
    }
    if (positionMs !== null) {
      byIndexParams.push(["position", String(positionMs)]);
    }
    try {
      await http.executeSubsonicRequest({
        endpoint: "savePlayQueueByIndex",
        params: byIndexParams
      });
      return { ok: true };
    } catch (err) {
      if (!isIndexBasedQueueUnsupported(err)) {
        throw err;
      }
    }
  }

  const legacyParams = [];
  for (let i = 0; i < songIds.length; i++) {
    legacyParams.push(["id", songIds[i]]);
  }
  if (currentSongId) {
    legacyParams.push(["current", currentSongId]);
  }
  if (positionMs !== null) {
    legacyParams.push(["position", String(positionMs)]);
  }
  await http.executeSubsonicRequest({
    endpoint: "savePlayQueue",
    params: legacyParams
  });
  return { ok: true };
}

module.exports = {
  getPlayQueue,
  savePlayQueue
};
