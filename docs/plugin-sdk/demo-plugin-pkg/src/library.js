"use strict";

const data = require("./data.json");
const auth = require("./auth");
const podcast = require("./podcast");

const IMG_BASE = data.hosts.imgBase;

function coverTemplate(slug) {
  return IMG_BASE + "/covers/" + slug + ".jpg?w={size}&h={size}";
}

function loadState() {
  const store = auth.safeEnv().storage;
  const likedIds = store.get("likedIds");
  const savedAlbums = store.get("savedAlbums");
  const followedArtists = store.get("followedArtists");
  const savedSheets = store.get("savedSheets");
  const createdPlaylists = store.get("createdPlaylists");
  return {
    likedIds: Array.isArray(likedIds) ? likedIds.slice() : ["tr_101", "tr_201"],
    savedAlbums: Array.isArray(savedAlbums) ? savedAlbums.slice() : ["al_aurora_1", "al_harbor_1"],
    followedArtists: Array.isArray(followedArtists) ? followedArtists.slice() : ["ar_aurora"],
    savedSheets: Array.isArray(savedSheets) ? savedSheets.slice() : ["pl_featured_1"],
    createdPlaylists: Array.isArray(createdPlaylists)
      ? createdPlaylists.slice()
      : [
          {
            id: "pl_user_1",
            title: "My Demo Mix",
            coverImg: coverTemplate("pl-user-1"),
            description: "Editable synthetic playlist supporting rename and reorder.",
            artist: "Demo Listener",
            isPrivate: false,
            trackIds: ["tr_101", "tr_102", "tr_103"]
          }
        ]
  };
}

function saveStateKey(key, value) {
  auth.safeEnv().storage.set(key, value);
}

function findTrackById(id) {
  for (let i = 0; i < data.tracks.length; i++) {
    if (data.tracks[i].id === String(id)) return data.tracks[i];
  }
  return null;
}

function toPublicSheet(pl) {
  return {
    id: pl.id,
    title: pl.title,
    coverImg: pl.coverImg || coverTemplate("pl-default"),
    description: pl.description || "",
    artist: pl.artist || "Demo Listener",
    worksNum: Array.isArray(pl.trackIds) ? pl.trackIds.length : Number(pl.worksNum || 0),
    isPrivate: Boolean(pl.isPrivate)
  };
}

function paginate(items, page, pageSize) {
  const p = Math.max(1, Number(page) || 1);
  const start = (p - 1) * pageSize;
  const slice = items.slice(start, start + pageSize);
  return {
    isEnd: start + pageSize >= items.length,
    data: slice
  };
}

async function getUserPlaylists(page) {
  const state = loadState();
  const subscribed = data.sheets
    .filter(function (s) { return state.savedSheets.indexOf(s.id) >= 0; })
    .map(toPublicSheet);
  return {
    isEnd: true,
    likedPlaylist: {
      id: "pl_liked",
      title: "Liked Demo Songs",
      coverImg: coverTemplate("pl-liked"),
      worksNum: state.likedIds.length
    },
    created: state.createdPlaylists.map(toPublicSheet),
    subscribed: subscribed
  };
}

async function getUserLikedSongIds() {
  return { ids: loadState().likedIds };
}

async function getUserLikedSongs(page) {
  const tracks = loadState().likedIds.map(findTrackById).filter(Boolean);
  return paginate(tracks, page, 20);
}

async function getUserSavedAlbums(page) {
  const saved = loadState().savedAlbums;
  const albums = data.albums.filter(function (a) { return saved.indexOf(a.id) >= 0; });
  return paginate(albums, page, 20);
}

async function getUserFollowedArtists(page) {
  const followed = loadState().followedArtists;
  const artists = data.artists.filter(function (a) { return followed.indexOf(a.id) >= 0; });
  return paginate(artists, page, 20);
}

async function getUserRecentSongs(limit) {
  const max = Math.max(1, Math.min(50, Number(limit) || 10));
  return { data: data.tracks.slice(0, max) };
}

async function getDailyRecommendSongs() {
  return {
    title: auth.tr("daily.title"),
    subtitle: auth.tr("daily.subtitle", { lang: auth.safeEnv().language }),
    dateLabel: "SDK",
    reasonBySongId: {
      tr_101: "Hi-Res Demo Pick",
      tr_102: "Word-Timed Lyrics Showcase",
      tr_201: "Acoustic Reference"
    },
    data: [data.tracks[0], data.tracks[1], data.tracks[6]]
  };
}

async function getDailyRecommendPlaylists() {
  return { data: data.sheets.map(toPublicSheet) };
}

async function getPersonalFm() {
  return { data: data.tracks.slice(0, 4) };
}

async function setSongLiked(musicItem, liked) {
  const id = String(musicItem.id);
  const state = loadState();
  const next = state.likedIds.filter(function (x) { return x !== id; });
  if (liked) next.unshift(id);
  saveStateKey("likedIds", next);
  return { ok: true, liked: Boolean(liked) };
}

async function checkCollectionSaved(type, item) {
  const id = String(item.id);
  if (type === "podcast") {
    return { saved: podcast.isPodcastSubscribed(id) };
  }
  const state = loadState();
  const list = type === "album"
    ? state.savedAlbums
    : (type === "artist" ? state.followedArtists : state.savedSheets);
  return { saved: list.indexOf(id) >= 0 };
}

async function setCollectionSaved(type, item, saved) {
  const id = String(item.id);
  if (type === "podcast") {
    return podcast.setPodcastSubscribed(id, saved);
  }
  const state = loadState();
  const key = type === "album"
    ? "savedAlbums"
    : (type === "artist" ? "followedArtists" : "savedSheets");
  const next = state[key].filter(function (x) { return x !== id; });
  if (saved) next.unshift(id);
  saveStateKey(key, next);
  return { ok: true, saved: Boolean(saved) };
}

async function getLibrarySectionItems(sectionId, page) {
  if (sectionId === "cloud_vault") {
    const paged = paginate(data.tracks, page, 20);
    return {
      isEnd: paged.isEnd,
      totalCount: data.tracks.length,
      data: paged.data
    };
  }
  return { isEnd: true, totalCount: 0, data: [] };
}

async function getHomeSections() {
  const podcasts = (data.podcasts || []).map(podcast.withSubscriptionState);
  return {
    replaceDefault: false,
    sections: [
      {
        id: "sdk_studio_podcasts",
        title: auth.tr("home.studioPodcasts.title"),
        subtitle: auth.tr("home.studioPodcasts.subtitle"),
        itemType: "podcast",
        displayStyle: "square_rail",
        hasMore: false,
        items: podcasts
      }
    ]
  };
}

async function createPlaylist(options) {
  const state = loadState();
  const created = {
    id: "pl_user_" + (state.createdPlaylists.length + 2),
    title: String(options.title || "Untitled Playlist").trim(),
    coverImg: coverTemplate("pl-user-new"),
    description: String(options.description || ""),
    artist: "Demo Listener",
    isPrivate: Boolean(options.isPrivate),
    trackIds: []
  };
  state.createdPlaylists.push(created);
  saveStateKey("createdPlaylists", state.createdPlaylists);
  return toPublicSheet(created);
}

async function deletePlaylist(sheetItem) {
  const id = String(sheetItem.id);
  const state = loadState();
  const next = state.createdPlaylists.filter(function (p) { return p.id !== id; });
  saveStateKey("createdPlaylists", next);
  return { ok: true };
}

async function addSongsToPlaylist(sheetItem, musicItems) {
  const id = String(sheetItem.id);
  const state = loadState();
  const target = state.createdPlaylists.find(function (p) { return p.id === id; });
  if (!target) return { ok: false, message: "Playlist not found" };
  const incoming = (musicItems || []).map(function (m) { return String(m.id); });
  for (let i = 0; i < incoming.length; i++) {
    if (target.trackIds.indexOf(incoming[i]) < 0) target.trackIds.push(incoming[i]);
  }
  saveStateKey("createdPlaylists", state.createdPlaylists);
  return { ok: true };
}

async function removeSongsFromPlaylist(sheetItem, musicItems) {
  const id = String(sheetItem.id);
  const state = loadState();
  const target = state.createdPlaylists.find(function (p) { return p.id === id; });
  if (!target) return { ok: false, message: "Playlist not found" };
  const removeSet = (musicItems || []).map(function (m) { return String(m.id); });
  target.trackIds = target.trackIds.filter(function (tid) { return removeSet.indexOf(tid) < 0; });
  saveStateKey("createdPlaylists", state.createdPlaylists);
  return { ok: true };
}

async function renamePlaylist(sheetItem, newTitle) {
  const id = String(sheetItem.id);
  const trimmed = String(newTitle || "").trim();
  if (!trimmed) return { ok: false, message: "Title must not be blank" };
  const state = loadState();
  const target = state.createdPlaylists.find(function (p) { return p.id === id; });
  if (!target) return { ok: false, message: "Playlist not found" };
  target.title = trimmed;
  saveStateKey("createdPlaylists", state.createdPlaylists);
  return { ok: true, playlist: toPublicSheet(target) };
}

async function reorderPlaylistTracks(sheetItem, fromIndex, toIndex) {
  const id = String(sheetItem.id);
  const state = loadState();
  const target = state.createdPlaylists.find(function (p) { return p.id === id; });
  if (!target || !Array.isArray(target.trackIds)) return { ok: false, message: "Playlist not found" };
  const len = target.trackIds.length;
  if (fromIndex < 0 || fromIndex >= len || toIndex < 0 || toIndex >= len) {
    return { ok: false, message: "Index out of bounds" };
  }
  const moved = target.trackIds.splice(fromIndex, 1)[0];
  target.trackIds.splice(toIndex, 0, moved);
  saveStateKey("createdPlaylists", state.createdPlaylists);
  return { ok: true };
}

async function setSongRating(musicItem, rating) {
  const id = String((musicItem && musicItem.id) || "");
  if (!id) return { ok: false, message: "Track id is required" };
  const store = auth.safeEnv().storage;
  const rawRatings = store.get("songRatings");
  const ratings = rawRatings && typeof rawRatings === "object" ? Object.assign({}, rawRatings) : {};
  if (rating === null || rating === undefined) {
    delete ratings[id];
  } else {
    const clamped = Math.max(1, Math.min(5, Math.round(Number(rating) || 1)));
    ratings[id] = clamped;
  }
  store.set("songRatings", ratings);
  return { ok: true, rating: ratings[id] || null };
}

async function getPlayQueue() {
  const store = auth.safeEnv().storage;
  const saved = store.get("playQueue");
  if (saved && typeof saved === "object" && Array.isArray(saved.songIds)) {
    const entries = saved.songIds.map(findTrackById).filter(Boolean);
    return {
      entries: entries,
      currentIndex: typeof saved.currentIndex === "number" ? saved.currentIndex : 0,
      currentSongId: saved.currentSongId || (entries[0] ? entries[0].id : null),
      positionMs: Number(saved.positionMs || 0),
      changedEpochMs: Number(saved.changedEpochMs || 0),
      changedBy: "WeiloX Demo"
    };
  }
  const defaults = data.tracks.slice(0, 2);
  return {
    entries: defaults,
    currentIndex: 0,
    currentSongId: defaults[0] ? defaults[0].id : null,
    positionMs: 0,
    changedEpochMs: 1700000000000,
    changedBy: "WeiloX Demo"
  };
}

async function savePlayQueue(payload) {
  const rawIds = payload && Array.isArray(payload.songIds)
    ? payload.songIds.map(String)
    : (payload && Array.isArray(payload.songs) ? payload.songs.map(function (s) { return String(s.id); }) : []);
  const snapshot = {
    songIds: rawIds,
    currentIndex: payload && typeof payload.currentIndex === "number" ? payload.currentIndex : 0,
    currentSongId: payload && payload.currentSongId ? String(payload.currentSongId) : (rawIds[0] || null),
    positionMs: Math.max(0, Number((payload && payload.positionMs) || 0)),
    changedEpochMs: Date.now()
  };
  saveStateKey("playQueue", snapshot);
  return { ok: true };
}

async function getLibrarySections() {
  return [
    {
      id: "cloud_vault",
      title: auth.tr("section.cloudVault.title"),
      subtitle: auth.tr("section.cloudVault.subtitle"),
      icon: "cloud",
      itemType: "song",
      requiresAuth: false,
      showInFavorites: false,
      supportsPlayAll: true
    }
  ];
}

async function scrobble(request) {
  const items = request && Array.isArray(request.items) ? request.items : [];
  if (items.length === 0) return { ok: false, message: "No scrobble items" };
  const normalized = [];
  for (let i = 0; i < items.length; i++) {
    const item = items[i];
    if (!item || !item.song || !item.song.id) {
      return { ok: false, message: "Each scrobble item must include song.id" };
    }
    normalized.push({
      songId: String(item.song.id),
      submission: Boolean(request.submission),
      eventType: item.eventType || (request.submission ? "threshold" : "now_playing"),
      endReason: item.endReason || null,
      mediaType: item.mediaType || "song",
      playedDurationMs: typeof item.playedDurationMs === "number" ? item.playedDurationMs : null,
      durationMs: typeof item.durationMs === "number" ? item.durationMs : null,
      startPositionMs: typeof item.startPositionMs === "number" ? item.startPositionMs : null,
      endPositionMs: typeof item.endPositionMs === "number" ? item.endPositionMs : null,
      playbackSpeed: typeof item.playbackSpeed === "number" ? item.playbackSpeed : null,
      startedAtEpochMs: typeof item.startedAtEpochMs === "number" ? item.startedAtEpochMs : (item.playedAtEpochMs || null),
      endedAtEpochMs: typeof item.endedAtEpochMs === "number" ? item.endedAtEpochMs : null,
      sourceContext: item.sourceContext && item.sourceContext.type ? {
        type: String(item.sourceContext.type),
        sourceId: item.sourceContext.sourceId ? String(item.sourceContext.sourceId) : null,
        title: item.sourceContext.title ? String(item.sourceContext.title) : null
      } : null,
      isOfflinePlayback: Boolean(item.isOfflinePlayback)
    });
  }
  saveStateKey("lastScrobbleBatch", normalized.slice(0, 10));
  return { ok: true };
}

async function updatePlaylistMetadata(sheetItem, patch) {
  const id = String((sheetItem && sheetItem.id) || "");
  const state = loadState();
  const target = state.createdPlaylists.find(function (p) { return p.id === id; });
  if (!target) {
    return {
      ok: true,
      playlist: Object.assign({}, sheetItem || { id: id || "pl_demo", title: "Demo Playlist" }, {
        title: (patch && (patch.title || patch.name)) || (sheetItem && sheetItem.title) || "Demo Playlist",
        description: patch && patch.description !== undefined ? String(patch.description) : "",
        isPrivate: patch && typeof patch.isPrivate === "boolean" ? patch.isPrivate : false
      })
    };
  }
  if (patch && (patch.title || patch.name)) target.title = String(patch.title || patch.name).trim();
  if (patch && patch.description !== undefined) target.description = String(patch.description);
  if (patch && typeof patch.isPrivate === "boolean") target.isPrivate = patch.isPrivate;
  saveStateKey("createdPlaylists", state.createdPlaylists);
  return { ok: true, playlist: toPublicSheet(target) };
}

async function replacePlaylistTracks(sheetItem, musicItems, options) {
  const id = String((sheetItem && sheetItem.id) || "");
  const state = loadState();
  const target = state.createdPlaylists.find(function (p) { return p.id === id; });
  if (options && options.enforcePrivateLock === true && target && !target.isPrivate) {
    return { ok: false, message: "Public playlists cannot be overwritten when enforcePrivateLock is enabled" };
  }
  const incoming = Array.isArray(musicItems) ? musicItems : [];
  if (target) {
    target.trackIds = incoming.map(function (m) { return String(m.id); });
    if (options && options.name) target.title = String(options.name).trim();
    if (options && typeof options.isPrivate === "boolean") target.isPrivate = options.isPrivate;
    saveStateKey("createdPlaylists", state.createdPlaylists);
    return { ok: true, playlist: toPublicSheet(target), songs: incoming };
  }
  return { ok: true, playlist: sheetItem || { id: id || "pl_demo", title: "Demo Playlist" }, songs: incoming };
}

module.exports = {
  loadState: loadState,
  findTrackById: findTrackById,
  toPublicSheet: toPublicSheet,
  paginate: paginate,
  getUserPlaylists: getUserPlaylists,
  getUserLikedSongIds: getUserLikedSongIds,
  getUserLikedSongs: getUserLikedSongs,
  getUserSavedAlbums: getUserSavedAlbums,
  getUserFollowedArtists: getUserFollowedArtists,
  getUserRecentSongs: getUserRecentSongs,
  getDailyRecommendSongs: getDailyRecommendSongs,
  getDailyRecommendPlaylists: getDailyRecommendPlaylists,
  getPersonalFm: getPersonalFm,
  setSongLiked: setSongLiked,
  setSongRating: setSongRating,
  checkCollectionSaved: checkCollectionSaved,
  setCollectionSaved: setCollectionSaved,
  createPlaylist: createPlaylist,
  deletePlaylist: deletePlaylist,
  addSongsToPlaylist: addSongsToPlaylist,
  removeSongsFromPlaylist: removeSongsFromPlaylist,
  renamePlaylist: renamePlaylist,
  updatePlaylistMetadata: updatePlaylistMetadata,
  replacePlaylistTracks: replacePlaylistTracks,
  reorderPlaylistTracks: reorderPlaylistTracks,
  scrobble: scrobble,
  getPlayQueue: getPlayQueue,
  savePlayQueue: savePlayQueue,
  getLibrarySections: getLibrarySections,
  getLibrarySectionItems: getLibrarySectionItems,
  getHomeSections: getHomeSections
};
