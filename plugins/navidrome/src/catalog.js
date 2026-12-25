"use strict";

const auth = require("./auth");
const endpoints = require("./endpoints");
const capabilities = require("./capabilities");
const http = require("./http");
const mappers = require("./mappers");
const radio = require("./radio");
const mutations = require("./mutations");

const MAX_DIRECTORY_FALLBACK_REQUESTS = 8;
const SECTION_PAGE_SIZE = 30;
const HOME_SHELF_SIZE = 12;

async function fetchAlbumList(type, size, offset, extra) {
  const params = [
    ["type", type],
    ["size", String(Math.max(1, Math.floor(Number(size) || 20)))],
    ["offset", String(Math.max(0, Math.floor(Number(offset) || 0)))]
  ];
  const folderId = (extra && mappers.nonBlankString(extra.musicFolderId)) || auth.getDefaultMusicFolderId();
  if (folderId) params.push(["musicFolderId", folderId]);
  if (extra && mappers.nonBlankString(extra.genre)) {
    params.push(["genre", mappers.nonBlankString(extra.genre)]);
  }
  const res = await http.executeSubsonicRequest({
    endpoint: "getAlbumList2",
    params: params
  });
  const list = (res.response && res.response.albumList2 && res.response.albumList2.album) || [];
  return Array.isArray(list) ? list.map(mappers.mapAlbum).filter(Boolean) : [];
}

/**
 * Bounded 1-level `/rest/getMusicDirectory` disc fallback matching
 * `DefaultSubsonicApiClient.tryGetAlbumFromMusicDirectory` (<= 8 total requests).
 */
async function tryGetAlbumFromMusicDirectory(albumId, fallbackAlbum) {
  try {
    const rootRes = await http.executeSubsonicRequest({
      endpoint: "getMusicDirectory",
      params: [["id", albumId]]
    });
    const rootDir = rootRes.response && rootRes.response.directory;
    if (!rootDir) return null;

    const visitedDirs = Object.create(null);
    visitedDirs[albumId] = true;
    const collectedTracks = [];
    const subDirs = [];
    const rootChildren = Array.isArray(rootDir.child) ? rootDir.child : [];

    for (let i = 0; i < rootChildren.length; i++) {
      const child = rootChildren[i];
      if (!child || typeof child !== "object") continue;
      if (child.isDir === true) {
        const childId = mappers.idString(child.id);
        if (childId && !visitedDirs[childId]) {
          visitedDirs[childId] = true;
          subDirs.push(childId);
        }
      } else {
        collectedTracks.push(child);
      }
    }

    let remainingBudget = MAX_DIRECTORY_FALLBACK_REQUESTS - 1;
    for (let i = 0; i < subDirs.length && remainingBudget > 0; i++) {
      remainingBudget--;
      try {
        const subRes = await http.executeSubsonicRequest({
          endpoint: "getMusicDirectory",
          params: [["id", subDirs[i]]]
        });
        const subChildren = (subRes.response && subRes.response.directory && subRes.response.directory.child) || [];
        if (Array.isArray(subChildren)) {
          for (let j = 0; j < subChildren.length; j++) {
            const subChild = subChildren[j];
            if (subChild && subChild.isDir !== true) {
              collectedTracks.push(subChild);
            }
          }
        }
      } catch (_) {
        // Ignore individual disc directory errors so remaining discs still load.
      }
    }

    return mappers.mapAlbumWithSongsFromDirectory(rootDir, collectedTracks, albumId, fallbackAlbum);
  } catch (_) {
    return null;
  }
}

async function getAlbumInfo(albumItem, page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) {
    return { isEnd: true, albumItem: albumItem, musicList: [] };
  }
  const albumId = mappers.idString(albumItem && albumItem.id);
  if (!albumId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing album id for getAlbumInfo");
  }

  let primaryDetail = null;
  try {
    const res = await http.executeSubsonicRequest({
      endpoint: "getAlbum",
      params: [["id", albumId]]
    });
    const albumDto = res.response && res.response.album;
    if (!albumDto) {
      throw auth.createPluginError("INVALID_RESPONSE", "Subsonic getAlbum response missing 'album' payload");
    }
    primaryDetail = mappers.mapAlbumWithSongs(albumDto, albumId);
  } catch (err) {
    if (err && err.subsonicCode === http.SUBSONIC_ERR_NOT_FOUND) {
      const fallback = await tryGetAlbumFromMusicDirectory(albumId, null);
      if (fallback) {
        return {
          isEnd: true,
          albumItem: fallback.album,
          musicList: fallback.songs
        };
      }
    }
    throw err;
  }

  if (!primaryDetail || primaryDetail.songs.length === 0) {
    const fallback = await tryGetAlbumFromMusicDirectory(
      albumId,
      primaryDetail ? primaryDetail.album : null
    );
    if (fallback) {
      return {
        isEnd: true,
        albumItem: fallback.album,
        musicList: fallback.songs
      };
    }
  }

  return {
    isEnd: true,
    albumItem: primaryDetail ? primaryDetail.album : albumItem,
    musicList: primaryDetail ? primaryDetail.songs : []
  };
}

async function getArtistWorks(artistItem, page, type) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) {
    return { isEnd: true, data: [] };
  }
  const artistId = mappers.idString(artistItem && artistItem.id);
  const normType = String(type || "music").trim().toLowerCase();

  if (normType === "album") {
    if (!artistId) {
      throw auth.createPluginError("INVALID_RESPONSE", "Missing artist id for getArtistWorks(album)");
    }
    const res = await http.executeSubsonicRequest({
      endpoint: "getArtist",
      params: [["id", artistId]]
    });
    const artistDto = res.response && res.response.artist;
    if (!artistDto) {
      throw auth.createPluginError("INVALID_RESPONSE", "Subsonic getArtist response missing 'artist' payload");
    }
    const mappedArtist = mappers.mapArtist(artistDto);
    const rawAlbums = Array.isArray(artistDto.album) ? artistDto.album : [];
    const albums = rawAlbums.map(mappers.mapAlbum).filter(Boolean);
    return {
      isEnd: true,
      artistItem: mappedArtist || artistItem,
      data: albums
    };
  }

  // type === "music" -> OpenSubsonic getTopSongs by artist name
  let artistName = mappers.nonBlankString(artistItem && (artistItem.name || artistItem.title));
  if (!artistName && artistId) {
    const res = await http.executeSubsonicRequest({
      endpoint: "getArtist",
      params: [["id", artistId]]
    });
    artistName = mappers.nonBlankString(res.response && res.response.artist && res.response.artist.name);
  }
  if (!artistName) {
    return { isEnd: true, data: [] };
  }
  const res = await http.executeSubsonicRequest({
    endpoint: "getTopSongs",
    params: [
      ["artist", artistName],
      ["count", "50"]
    ]
  });
  const rawSongs = (res.response && res.response.topSongs && res.response.topSongs.song) || [];
  const songs = Array.isArray(rawSongs) ? rawSongs.map(mappers.mapSong).filter(Boolean) : [];
  return {
    isEnd: true,
    data: songs
  };
}

async function getArtistInfo(artistItem) {
  const artistId = mappers.idString(artistItem && artistItem.id);
  if (!artistId) return null;

  const res = await http.executeSubsonicRequest({
    endpoint: "getArtistInfo2",
    params: [
      ["id", artistId],
      ["count", "20"]
    ]
  });
  const info = res.response && res.response.artistInfo2;
  if (!info || typeof info !== "object") return null;

  const out = {};
  const bio = mappers.nonBlankString(info.biography);
  if (bio) out.biography = bio;
  const mbid = mappers.nonBlankString(info.musicBrainzId);
  if (mbid) out.musicBrainzId = mbid;
  const lastFmUrl = mappers.nonBlankString(info.lastFmUrl);
  if (lastFmUrl) {
    out.lastFmUrl = lastFmUrl;
    out.externalUrl = lastFmUrl;
  }
  const avatar =
    mappers.nonBlankString(info.largeImageUrl) ||
    mappers.nonBlankString(info.mediumImageUrl) ||
    mappers.nonBlankString(info.smallImageUrl);
  if (avatar) out.avatar = avatar;

  const similar = Array.isArray(info.similarArtist)
    ? info.similarArtist.map(mappers.mapArtist).filter(Boolean)
    : [];
  if (similar.length > 0) out.similarArtists = similar;

  return Object.keys(out).length > 0 ? out : null;
}

function isFatalCatalogError(err) {
  if (!err || typeof err !== "object") return false;
  return (
    err.code === "SETUP_REQUIRED" ||
    err.code === "AUTH_REQUIRED" ||
    err.code === "AUTH_EXPIRED"
  );
}

const NON_STUDIO_RELEASE_TYPES = {
  live: true,
  "live album": true,
  compilation: true,
  remix: true,
  remixes: true,
  mixtape: true,
  "mixtape/street": true,
  "mixtape / street": true,
  ep: true,
  "e.p.": true,
  single: true,
  singles: true
};

function isPrimaryStudioAlbum(album, artistId) {
  if (!album || typeof album !== "object") return false;
  if (album.isCompilation === true) return false;
  if (artistId) {
    const hasAlbumArtists = Array.isArray(album.albumArtists) && album.albumArtists.length > 0;
    if (hasAlbumArtists) {
      const matchesAlbumArtist = album.albumArtists.some(function (a) { return a && a.id === artistId; });
      if (!matchesAlbumArtist && album.artistId !== artistId) return false;
    } else if (album.artistId && album.artistId !== artistId) {
      const matchesArtist = Array.isArray(album.artists) && album.artists.some(function (a) { return a && a.id === artistId; });
      if (!matchesArtist) return false;
    }
  }
  const types = Array.isArray(album.releaseTypes) ? album.releaseTypes : [];
  for (let i = 0; i < types.length; i++) {
    const token = String(types[i] || "").trim().toLowerCase();
    if (NON_STUDIO_RELEASE_TYPES[token]) return false;
  }
  return true;
}

async function getArtistSections(artistItem) {
  const artistId = mappers.idString(artistItem && artistItem.id);
  let artistName = mappers.nonBlankString(artistItem && (artistItem.name || artistItem.title));

  let attempted = 0;
  let succeeded = 0;
  let firstError = null;

  let albums = [];
  if (artistId) {
    attempted++;
    try {
      const artistRes = await http.executeSubsonicRequest({
        endpoint: "getArtist",
        params: [["id", artistId]]
      });
      succeeded++;
      const dto = artistRes.response && artistRes.response.artist;
      if (dto) {
        if (!artistName) artistName = mappers.nonBlankString(dto.name);
        albums = Array.isArray(dto.album) ? dto.album.map(mappers.mapAlbum).filter(Boolean) : [];
      }
    } catch (err) {
      if (isFatalCatalogError(err)) throw err;
      if (!firstError) firstError = err;
    }
  }

  let topSongs = [];
  if (artistName) {
    attempted++;
    try {
      const topRes = await http.executeSubsonicRequest({
        endpoint: "getTopSongs",
        params: [
          ["artist", artistName],
          ["count", "50"]
        ]
      });
      succeeded++;
      const rawTop = (topRes.response && topRes.response.topSongs && topRes.response.topSongs.song) || [];
      topSongs = Array.isArray(rawTop) ? rawTop.map(mappers.mapSong).filter(Boolean) : [];
    } catch (err) {
      if (isFatalCatalogError(err)) throw err;
      if (!firstError) firstError = err;
    }
  }

  if (attempted > 0 && succeeded === 0 && firstError) {
    throw firstError;
  }

  // Keep only primary studio albums in kind="albums" so singles, EPs, compilations, live albums,
  // and guest appearances are not duplicated against the host's ArtistDiscographyGrouper rails.
  const studioAlbums = albums.filter(function (album) {
    return isPrimaryStudioAlbum(album, artistId);
  });

  const sections = [];
  if (topSongs.length > 0) {
    sections.push({
      id: "top_songs",
      kind: "topSongs",
      title: auth.safeTranslate("artist.section.topSongs.title", "Top Songs"),
      itemType: "song",
      items: topSongs,
      isEnd: true
    });
  }
  if (studioAlbums.length > 0) {
    sections.push({
      id: "albums",
      kind: "albums",
      title: auth.safeTranslate("artist.section.albums.title", "Albums"),
      itemType: "album",
      items: studioAlbums,
      isEnd: true
    });
  }
  return { sections: sections };
}

async function getMusicSheetInfo(sheetItem, page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) {
    return { isEnd: true, sheetItem: sheetItem, musicList: [] };
  }
  const playlistId = mappers.idString(sheetItem && sheetItem.id);
  if (!playlistId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing playlist id for getMusicSheetInfo");
  }
  const res = await http.executeSubsonicRequest({
    endpoint: "getPlaylist",
    params: [["id", playlistId]]
  });
  const dto = res.response && res.response.playlist;
  if (!dto) {
    throw auth.createPluginError("INVALID_RESPONSE", "Subsonic getPlaylist response missing 'playlist' payload");
  }
  const mappedPlaylist = mappers.mapPlaylist(dto);
  const songs = Array.isArray(dto.entry) ? dto.entry.map(mappers.mapSong).filter(Boolean) : [];
  return {
    isEnd: true,
    sheetItem: mappedPlaylist || sheetItem,
    musicList: songs
  };
}

async function getHomeSections() {
  const safeFetch = async function (type) {
    try {
      return { ok: true, items: await fetchAlbumList(type, HOME_SHELF_SIZE, 0), error: null };
    } catch (err) {
      return { ok: false, items: [], error: err };
    }
  };

  const results = await Promise.all([
    safeFetch("recent"),
    safeFetch("newest"),
    safeFetch("frequent"),
    safeFetch("random"),
    safeFetch("starred")
  ]);

  let succeededCount = 0;
  let firstError = null;
  for (let i = 0; i < results.length; i++) {
    if (results[i].ok) {
      succeededCount++;
    } else if (results[i].error) {
      if (isFatalCatalogError(results[i].error)) {
        throw results[i].error;
      }
      if (!firstError) firstError = results[i].error;
    }
  }
  if (succeededCount === 0 && firstError) {
    throw firstError;
  }

  const recent = results[0].items;
  const newest = results[1].items;
  const frequent = results[2].items;
  const random = results[3].items;
  const starred = results[4].items;

  const heroSource = recent.length > 0 ? recent : newest;
  const heroItems = heroSource.slice(0, 6).map(function (album) {
    return Object.assign({}, album, { itemType: "album" });
  });

  const sections = [];
  if (recent.length > 0) {
    sections.push({
      id: "navidrome_recent",
      title: auth.safeTranslate("home.recentAlbums.title", "Recently Played"),
      subtitle: auth.safeTranslate("home.recentAlbums.subtitle", "Pick up where you left off"),
      itemType: "album",
      items: recent
    });
  }
  if (newest.length > 0) {
    sections.push({
      id: "navidrome_newest",
      title: auth.safeTranslate("home.newestAlbums.title", "Recently Added"),
      subtitle: auth.safeTranslate("home.newestAlbums.subtitle", "Latest additions to your library"),
      itemType: "album",
      items: newest
    });
  }
  if (frequent.length > 0) {
    sections.push({
      id: "navidrome_frequent",
      title: auth.safeTranslate("home.frequentAlbums.title", "Most Played"),
      subtitle: auth.safeTranslate("home.frequentAlbums.subtitle", "Heavy rotation albums"),
      itemType: "album",
      items: frequent
    });
  }
  if (starred.length > 0) {
    sections.push({
      id: "navidrome_starred",
      title: auth.safeTranslate("home.starredAlbums.title", "Starred Albums"),
      subtitle: auth.safeTranslate("home.starredAlbums.subtitle", "Your favorited releases"),
      itemType: "album",
      items: starred
    });
  }
  if (random.length > 0) {
    sections.push({
      id: "navidrome_random",
      title: auth.safeTranslate("home.randomAlbums.title", "Discover"),
      subtitle: auth.safeTranslate("home.randomAlbums.subtitle", "Random selection from your server"),
      itemType: "album",
      items: random
    });
  }

  return {
    replaceDefault: true,
    heroItems: heroItems,
    sections: sections
  };
}

async function getLibrarySections() {
  return [
    {
      id: "newest_albums",
      title: auth.safeTranslate("section.newestAlbums.title", "Recently Added"),
      subtitle: auth.safeTranslate("section.newestAlbums.subtitle", "Newest albums added to your server"),
      icon: "sparkles",
      itemType: "album",
      requiresAuth: false,
      showInFavorites: false,
      supportsPlayAll: false
    },
    {
      id: "recent_albums",
      title: auth.safeTranslate("section.recentAlbums.title", "Recently Played"),
      subtitle: auth.safeTranslate("section.recentAlbums.subtitle", "Albums you listened to recently"),
      icon: "clock",
      itemType: "album",
      requiresAuth: false,
      showInFavorites: false,
      supportsPlayAll: false
    },
    {
      id: "frequent_albums",
      title: auth.safeTranslate("section.frequentAlbums.title", "Most Played"),
      subtitle: auth.safeTranslate("section.frequentAlbums.subtitle", "Your most frequently played albums"),
      icon: "flame",
      itemType: "album",
      requiresAuth: false,
      showInFavorites: false,
      supportsPlayAll: false
    },
    {
      id: "random_songs",
      title: auth.safeTranslate("section.randomSongs.title", "Random Mix"),
      subtitle: auth.safeTranslate("section.randomSongs.subtitle", "Shuffle tracks from across your library"),
      icon: "radio",
      itemType: "song",
      requiresAuth: false,
      showInFavorites: false,
      supportsPlayAll: true
    }
  ];
}

async function getLibrarySectionItems(sectionId, page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  const offset = (safePage - 1) * SECTION_PAGE_SIZE;
  const id = String(sectionId || "").trim();

  if (id === "newest_albums") {
    const albums = await fetchAlbumList("newest", SECTION_PAGE_SIZE, offset);
    return { isEnd: albums.length < SECTION_PAGE_SIZE, data: albums };
  }
  if (id === "recent_albums") {
    const albums = await fetchAlbumList("recent", SECTION_PAGE_SIZE, offset);
    return { isEnd: albums.length < SECTION_PAGE_SIZE, data: albums };
  }
  if (id === "frequent_albums") {
    const albums = await fetchAlbumList("frequent", SECTION_PAGE_SIZE, offset);
    return { isEnd: albums.length < SECTION_PAGE_SIZE, data: albums };
  }
  if (id === "random_songs") {
    if (safePage > 1) return { isEnd: true, data: [] };
    const result = await radio.getRandomSongs({ size: SECTION_PAGE_SIZE });
    return { isEnd: true, data: result.data || [] };
  }
  return { isEnd: true, data: [] };
}

async function getAuthStatus() {
  try {
    endpoints.getCandidateEndpoints();
    auth.getAuthConfig();
  } catch (_) {
    return {
      loggedIn: false,
      message: auth.safeTranslate("auth.notConfigured", "Server endpoint or credentials not configured")
    };
  }

  let probed = capabilities.getCachedCapabilities();
  try {
    probed = await capabilities.probeCapabilities({ gracefulOnLegacy: true });
  } catch (_) {}

  try {
    const pingRes = await http.executeSubsonicRequest({
      endpoint: "ping",
      params: []
    });
    const merged = capabilities.mergePingResponse(probed, pingRes.response);
    capabilities.saveCapabilities(merged);

    const username = await mutations.resolveCurrentUsername(pingRes.endpoint);
    const displayName = username || "Subsonic";
    return {
      loggedIn: true,
      account: {
        id: displayName,
        nickname: displayName,
        name: displayName
      },
      message: auth.safeTranslate("auth.connected", "Connected to server")
    };
  } catch (err) {
    if (
      err &&
      (err.code === "AUTH_EXPIRED" ||
        err.code === "AUTH_REQUIRED" ||
        err.code === "SETUP_REQUIRED" ||
        http.isCertUntrustedError(err))
    ) {
      return {
        loggedIn: false,
        message: err.message || auth.safeTranslate("auth.invalidCredentials", "Authentication failed")
      };
    }
    throw err;
  }
}

async function getUserPlaylists(page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) {
    return { isEnd: true, created: [], subscribed: [] };
  }
  const res = await http.executeSubsonicRequest({
    endpoint: "getPlaylists",
    params: []
  });
  const username = await mutations.resolveCurrentUsername(res.endpoint);
  const list = (res.response && res.response.playlists && res.response.playlists.playlist) || [];
  const created = [];
  const subscribed = [];
  if (Array.isArray(list)) {
    for (let i = 0; i < list.length; i++) {
      const mapped = mappers.mapPlaylist(list[i], username);
      if (!mapped) continue;
      if (username && mapped.owner && mapped.owner !== username) {
        subscribed.push(mapped);
      } else {
        created.push(mapped);
      }
    }
  }
  return {
    isEnd: true,
    created: created,
    subscribed: subscribed
  };
}

async function fetchStarred2() {
  const folderId = auth.getDefaultMusicFolderId();
  const params = folderId ? [["musicFolderId", folderId]] : [];
  const res = await http.executeSubsonicRequest({
    endpoint: "getStarred2",
    params: params
  });
  return mappers.mapStarredItems(res.response && res.response.starred2);
}

async function getUserLikedSongs(page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) return { isEnd: true, data: [] };
  const starred = await fetchStarred2();
  return { isEnd: true, data: starred.songs };
}

async function getUserLikedSongIds() {
  const starred = await fetchStarred2();
  return starred.songs.map(function (s) { return s.id; });
}

async function getUserSavedAlbums(page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) return { isEnd: true, data: [] };
  const starred = await fetchStarred2();
  return { isEnd: true, data: starred.albums };
}

async function getUserFollowedArtists(page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) return { isEnd: true, data: [] };
  const starred = await fetchStarred2();
  return { isEnd: true, data: starred.artists };
}

module.exports = {
  getHomeSections,
  getLibrarySections,
  getLibrarySectionItems,
  getAlbumInfo,
  getArtistWorks,
  getArtistInfo,
  getArtistSections,
  getMusicSheetInfo,
  getAuthStatus,
  getUserPlaylists,
  getUserLikedSongs,
  getUserLikedSongIds,
  getUserSavedAlbums,
  getUserFollowedArtists
};
