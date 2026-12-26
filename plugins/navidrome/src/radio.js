"use strict";

const auth = require("./auth");
const http = require("./http");
const mappers = require("./mappers");

function mapAudioSongs(rawSongs) {
  if (!Array.isArray(rawSongs) || rawSongs.length === 0) return [];
  const out = [];
  for (let i = 0; i < rawSongs.length; i++) {
    const child = rawSongs[i];
    if (!child || child.isDir === true || child.isVideo === true) continue;
    const ct = String(child.contentType || "").trim().toLowerCase();
    if (ct.startsWith("video/")) continue;
    const mapped = mappers.mapSong(child);
    if (mapped) out.push(mapped);
  }
  return out;
}

async function getSimilarSongs(musicItem, count) {
  const songId = mappers.idString(musicItem && musicItem.id);
  if (!songId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing song id for getSimilarSongs");
  }
  const safeCount = Math.max(1, Math.min(500, Math.floor(Number(count) || 20)));
  const res = await http.executeSubsonicRequest({
    endpoint: "getSimilarSongs2",
    params: [
      ["id", songId],
      ["count", String(safeCount)]
    ]
  });
  const songs = mapAudioSongs(res.response && res.response.similarSongs2 && res.response.similarSongs2.song);
  return { data: songs, songs: songs };
}

async function getRandomSongs(options) {
  const opts = options && typeof options === "object" ? options : {};
  const size = Math.max(1, Math.min(500, Math.floor(Number(opts.size) || 20)));
  const params = [["size", String(size)]];
  const genre = mappers.nonBlankString(opts.genre);
  if (genre) params.push(["genre", genre]);
  const folderId = mappers.nonBlankString(opts.musicFolderId) || auth.getDefaultMusicFolderId();
  if (folderId) params.push(["musicFolderId", folderId]);

  const res = await http.executeSubsonicRequest({
    endpoint: "getRandomSongs",
    params: params
  });
  const songs = mapAudioSongs(res.response && res.response.randomSongs && res.response.randomSongs.song);
  return { data: songs, songs: songs };
}

module.exports = {
  getSimilarSongs,
  getRandomSongs
};
