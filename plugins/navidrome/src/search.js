"use strict";

const auth = require("./auth");
const http = require("./http");
const mappers = require("./mappers");

const PAGE_SIZE = 30;

async function search(query, page, type) {
  const q = String(query == null ? "" : query).trim();
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  const offset = (safePage - 1) * PAGE_SIZE;
  const normType = String(type || "music").trim().toLowerCase();
  const folderId = auth.getDefaultMusicFolderId();

  // OpenSubsonic search3 does not index playlists; filter getPlaylists client-side.
  if (normType === "sheet" || normType === "playlist") {
    if (safePage > 1) return { isEnd: true, data: [] };
    const res = await http.executeSubsonicRequest({
      endpoint: "getPlaylists",
      params: []
    });
    const list = (res.response && res.response.playlists && res.response.playlists.playlist) || [];
    const lowerQ = q.toLowerCase();
    const matched = [];
    if (Array.isArray(list)) {
      for (let i = 0; i < list.length; i++) {
        const pl = mappers.mapPlaylist(list[i]);
        if (!pl) continue;
        if (
          !lowerQ ||
          String(pl.title || "").toLowerCase().indexOf(lowerQ) >= 0 ||
          String(pl.description || "").toLowerCase().indexOf(lowerQ) >= 0 ||
          String(pl.owner || "").toLowerCase().indexOf(lowerQ) >= 0
        ) {
          matched.push(pl);
        }
      }
    }
    return { isEnd: true, data: matched };
  }

  const params = [["query", q]];
  if (normType === "album") {
    params.push(
      ["artistCount", "0"],
      ["artistOffset", "0"],
      ["albumCount", String(PAGE_SIZE)],
      ["albumOffset", String(offset)],
      ["songCount", "0"],
      ["songOffset", "0"]
    );
  } else if (normType === "artist") {
    params.push(
      ["artistCount", String(PAGE_SIZE)],
      ["artistOffset", String(offset)],
      ["albumCount", "0"],
      ["albumOffset", "0"],
      ["songCount", "0"],
      ["songOffset", "0"]
    );
  } else {
    params.push(
      ["artistCount", "0"],
      ["artistOffset", "0"],
      ["albumCount", "0"],
      ["albumOffset", "0"],
      ["songCount", String(PAGE_SIZE)],
      ["songOffset", String(offset)]
    );
  }
  if (folderId) params.push(["musicFolderId", folderId]);

  const res = await http.executeSubsonicRequest({
    endpoint: "search3",
    params: params
  });
  const sr = (res.response && res.response.searchResult3) || {};

  if (normType === "album") {
    const raw = Array.isArray(sr.album) ? sr.album : [];
    const data = raw.map(mappers.mapAlbum).filter(Boolean);
    return { isEnd: raw.length < PAGE_SIZE, data: data };
  }
  if (normType === "artist") {
    const raw = Array.isArray(sr.artist) ? sr.artist : [];
    const data = raw.map(mappers.mapArtist).filter(Boolean);
    return { isEnd: raw.length < PAGE_SIZE, data: data };
  }

  const rawSongs = Array.isArray(sr.song) ? sr.song : [];
  const songs = [];
  for (let i = 0; i < rawSongs.length; i++) {
    const child = rawSongs[i];
    if (!child || child.isDir === true || child.isVideo === true) continue;
    const ct = String(child.contentType || "").trim().toLowerCase();
    if (ct.startsWith("video/")) continue;
    const mapped = mappers.mapSong(child);
    if (mapped) songs.push(mapped);
  }
  return { isEnd: rawSongs.length < PAGE_SIZE, data: songs };
}

module.exports = {
  search
};
