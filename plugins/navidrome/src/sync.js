"use strict";

const auth = require("./auth");
const http = require("./http");
const mappers = require("./mappers");

const DEFAULT_PAGE_LIMIT = 250;
const MAX_PAGE_LIMIT = 500;

const ALBUM_LIST_TYPE_MAP = {
  newest: "newest",
  recent: "recent",
  frequent: "frequent",
  alphabeticalbyname: "alphabeticalByName",
  alphabetical_by_name: "alphabeticalByName",
  alphabeticalbyartist: "alphabeticalByArtist",
  alphabetical_by_artist: "alphabeticalByArtist",
  starred: "starred",
  bygenre: "byGenre",
  by_genre: "byGenre",
  byyear: "byYear",
  by_year: "byYear",
  highest: "highest",
  random: "random"
};

function normalizeAlbumListType(raw) {
  const cleaned = String(raw == null ? "" : raw).trim().toLowerCase();
  if (!cleaned) return "alphabeticalByName";
  return ALBUM_LIST_TYPE_MAP[cleaned] || String(raw).trim();
}

function normalizeSyncScope(raw) {
  const cleaned = String(raw == null ? "" : raw).trim().toLowerCase();
  if (cleaned === "artists" || cleaned === "artist") return "artists";
  if (cleaned === "albums" || cleaned === "album") return "albums";
  if (cleaned === "songs" || cleaned === "song" || cleaned === "tracks") return "songs";
  if (cleaned === "playlists" || cleaned === "playlist" || cleaned === "sheets") return "playlists";
  if (cleaned === "starred" || cleaned === "favorites" || cleaned === "liked") return "starred";
  if (cleaned === "albumlist" || cleaned === "album_list") return "albumList";
  return "";
}

function effectiveMusicFolderId(requestedFolderId) {
  const explicit = mappers.nonBlankString(requestedFolderId);
  if (explicit) return explicit;
  return auth.getDefaultMusicFolderId();
}

async function getMusicFolders() {
  const res = await http.executeSubsonicRequest({
    endpoint: "getMusicFolders",
    params: []
  });
  const list = (res.response && res.response.musicFolders && res.response.musicFolders.musicFolder) || [];
  return Array.isArray(list) ? list.map(mappers.mapMusicFolder).filter(Boolean) : [];
}

async function getGenres() {
  const res = await http.executeSubsonicRequest({
    endpoint: "getGenres",
    params: []
  });
  const list = (res.response && res.response.genres && res.response.genres.genre) || [];
  return Array.isArray(list) ? list.map(mappers.mapGenre).filter(Boolean) : [];
}

async function syncCatalogPage(request) {
  const req = request && typeof request === "object" ? request : {};
  const scope = normalizeSyncScope(req.scope);
  if (!scope) {
    throw auth.createPluginError("UNSUPPORTED", "Unsupported catalog sync scope: " + String(req.scope || ""));
  }

  const rawLimit = Number(req.limit);
  const limit = isFinite(rawLimit) && rawLimit > 0
    ? Math.max(1, Math.min(MAX_PAGE_LIMIT, Math.floor(rawLimit)))
    : DEFAULT_PAGE_LIMIT;
  const folderId = effectiveMusicFolderId(req.musicFolderId);

  if (scope === "artists") {
    const params = [];
    if (folderId) params.push(["musicFolderId", folderId]);
    const res = await http.executeSubsonicRequest({
      endpoint: "getArtists",
      params: params
    });
    const indexes = (res.response && res.response.artists && res.response.artists.index) || [];
    const artists = [];
    if (Array.isArray(indexes)) {
      for (let i = 0; i < indexes.length; i++) {
        const group = indexes[i] && indexes[i].artist;
        if (!Array.isArray(group)) continue;
        for (let j = 0; j < group.length; j++) {
          const mapped = mappers.mapArtist(group[j]);
          if (mapped) artists.push(mapped);
        }
      }
    }
    return {
      scope: "artists",
      artists: artists,
      nextCursor: null,
      isEnd: true,
      totalCount: artists.length
    };
  }

  if (scope === "playlists") {
    const res = await http.executeSubsonicRequest({
      endpoint: "getPlaylists",
      params: []
    });
    const list = (res.response && res.response.playlists && res.response.playlists.playlist) || [];
    const playlists = Array.isArray(list) ? list.map(function (p) { return mappers.mapPlaylist(p); }).filter(Boolean) : [];
    return {
      scope: "playlists",
      playlists: playlists,
      nextCursor: null,
      isEnd: true,
      totalCount: playlists.length
    };
  }

  if (scope === "starred") {
    const params = [];
    if (folderId) params.push(["musicFolderId", folderId]);
    const res = await http.executeSubsonicRequest({
      endpoint: "getStarred2",
      params: params
    });
    const starred = mappers.mapStarredItems(res.response && res.response.starred2);
    return {
      scope: "starred",
      starred: starred,
      nextCursor: null,
      isEnd: true
    };
  }

  const offset = Math.max(0, parseInt(String(req.cursor || "0"), 10) || 0);

  if (scope === "albums" || scope === "albumList") {
    const listType = normalizeAlbumListType(req.albumListType);
    const params = [
      ["type", listType],
      ["size", String(limit)],
      ["offset", String(offset)]
    ];
    const genre = mappers.nonBlankString(req.genre);
    if (genre) params.push(["genre", genre]);
    if (folderId) params.push(["musicFolderId", folderId]);
    if (typeof req.fromYear === "number" && isFinite(req.fromYear)) {
      params.push(["fromYear", String(Math.trunc(req.fromYear))]);
    }
    if (typeof req.toYear === "number" && isFinite(req.toYear)) {
      params.push(["toYear", String(Math.trunc(req.toYear))]);
    }
    const res = await http.executeSubsonicRequest({
      endpoint: "getAlbumList2",
      params: params
    });
    const rawAlbums = (res.response && res.response.albumList2 && res.response.albumList2.album) || [];
    const rawCount = Array.isArray(rawAlbums) ? rawAlbums.length : 0;
    const albums = Array.isArray(rawAlbums) ? rawAlbums.map(mappers.mapAlbum).filter(Boolean) : [];
    const isEnd = rawCount < limit;
    return {
      scope: scope,
      albums: albums,
      nextCursor: isEnd ? null : String(offset + rawCount),
      isEnd: isEnd
    };
  }

  // scope === "songs"
  const songParams = [
    ["query", ""],
    ["artistCount", "0"],
    ["artistOffset", "0"],
    ["albumCount", "0"],
    ["albumOffset", "0"],
    ["songCount", String(limit)],
    ["songOffset", String(offset)]
  ];
  if (folderId) songParams.push(["musicFolderId", folderId]);
  const res = await http.executeSubsonicRequest({
    endpoint: "search3",
    params: songParams
  });
  const rawSongs = (res.response && res.response.searchResult3 && res.response.searchResult3.song) || [];
  const songs = [];
  if (Array.isArray(rawSongs)) {
    for (let i = 0; i < rawSongs.length; i++) {
      const child = rawSongs[i];
      if (!child || child.isDir === true || child.isVideo === true) continue;
      const ct = String(child.contentType || "").trim().toLowerCase();
      if (ct.startsWith("video/")) continue;
      const mapped = mappers.mapSong(child);
      if (mapped) songs.push(mapped);
    }
  }
  const isEnd = rawSongs.length < limit;
  return {
    scope: "songs",
    songs: songs,
    nextCursor: isEnd ? null : String(offset + rawSongs.length),
    isEnd: isEnd
  };
}

module.exports = {
  getMusicFolders,
  getGenres,
  syncCatalogPage
};
