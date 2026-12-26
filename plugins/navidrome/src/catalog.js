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
const ARTIST_SECTION_PAGE_SIZE = 20;
const HOME_SHELF_SIZE = 12;
const HOME_FETCH_SIZE = 16;
const HOME_MAX_CONCURRENCY = 4;
const HOME_REQUEST_TIMEOUT_MS = 8000;
const MAX_HERO_ITEMS = 6;
const MAX_HERO_PER_ARTIST = 2;

const LEGACY_SYSTEM_PLAYLIST_NAMES = {
  "WeiloX·每日推荐": true,
  "WeiloX·不推荐": true
};

function isLegacySystemPlaylist(playlist) {
  if (!playlist || typeof playlist !== "object") return false;
  const name = mappers.nonBlankString(playlist.title || playlist.name);
  return Boolean(name && LEGACY_SYSTEM_PLAYLIST_NAMES[name]);
}

function hash32(str) {
  let h = 2166136261;
  const s = String(str || "");
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h >>> 0;
}

async function runWithConcurrency(taskFns, maxConcurrent) {
  const limit = Math.max(1, Math.min(maxConcurrent || 4, taskFns.length || 1));
  const results = new Array(taskFns.length);
  let nextIndex = 0;

  async function worker() {
    while (true) {
      const idx = nextIndex;
      nextIndex += 1;
      if (idx >= taskFns.length) break;
      try {
        const value = await taskFns[idx]();
        results[idx] = { ok: true, value: value };
      } catch (err) {
        results[idx] = { ok: false, error: err };
      }
    }
  }

  const workers = [];
  for (let i = 0; i < limit; i++) {
    workers.push(worker());
  }
  await Promise.all(workers);
  return results;
}

function isFatalAuthOrLimitError(err) {
  if (!err || typeof err !== "object") return false;
  const code = String(err.code || "").toUpperCase();
  return (
    code === "AUTH_EXPIRED" ||
    code === "AUTH_REQUIRED" ||
    code === "SETUP_REQUIRED" ||
    code === "RATE_LIMITED"
  );
}

async function fetchAlbumListPage(type, size, offset, extra) {
  const safeSize = Math.max(1, Math.floor(Number(size) || 20));
  const params = [
    ["type", type],
    ["size", String(safeSize)],
    ["offset", String(Math.max(0, Math.floor(Number(offset) || 0)))]
  ];
  const folderId = (extra && mappers.nonBlankString(extra.musicFolderId)) || auth.getDefaultMusicFolderId();
  if (folderId) params.push(["musicFolderId", folderId]);
  if (extra && mappers.nonBlankString(extra.genre)) {
    params.push(["genre", mappers.nonBlankString(extra.genre)]);
  }
  const reqOpts = {
    endpoint: "getAlbumList2",
    params: params
  };
  if (extra && typeof extra.timeoutMs === "number" && extra.timeoutMs > 0) {
    reqOpts.timeoutMs = extra.timeoutMs;
  }
  const res = await http.executeSubsonicRequest(reqOpts);
  const rawList = (res.response && res.response.albumList2 && res.response.albumList2.album) || [];
  const rawCount = Array.isArray(rawList) ? rawList.length : 0;
  const albums = Array.isArray(rawList) ? rawList.map(mappers.mapAlbum).filter(Boolean) : [];
  return {
    albums: albums,
    rawCount: rawCount,
    isEnd: rawCount < safeSize
  };
}

function albumArtistKey(album) {
  if (!album || typeof album !== "object") return "";
  const id = mappers.idString(album.artistId);
  if (id) return "id:" + id;
  const name = mappers.nonBlankString(album.displayArtist || album.artist);
  return name ? "name:" + name.toLowerCase() : "";
}

function albumCoverKey(album) {
  if (!album || typeof album !== "object") return "";
  const cover = mappers.idString(album.coverArtId || album.artwork);
  return cover ? cover : "";
}

function orderBucketCandidates(albums, bucketName, daySeed, mode) {
  if (!Array.isArray(albums) || albums.length === 0) return [];
  const indexed = albums.map(function (album, idx) {
    return {
      album: album,
      idx: idx,
      hasCover: albumCoverKey(album) ? 1 : 0,
      rating: typeof album.userRating === "number" ? album.userRating : 0,
      playCount: typeof album.playCount === "number" ? album.playCount : 0,
      seedScore: hash32(String(daySeed) + "|" + bucketName + "|" + String(album.id || idx))
    };
  });

  indexed.sort(function (a, b) {
    if (a.hasCover !== b.hasCover) return b.hasCover - a.hasCover;
    if (mode === "highest") {
      if (a.rating !== b.rating) return b.rating - a.rating;
      return a.seedScore - b.seedScore;
    }
    if (mode === "frequent") {
      if (a.playCount !== b.playCount) return b.playCount - a.playCount;
      return a.seedScore - b.seedScore;
    }
    if (mode === "newest") {
      const aFresh = a.idx < 6 ? 0 : 1;
      const bFresh = b.idx < 6 ? 0 : 1;
      if (aFresh !== bFresh) return aFresh - bFresh;
      return a.seedScore - b.seedScore;
    }
    if (mode === "random") {
      const aHasGenre = Array.isArray(a.album.genres) && a.album.genres.length > 0 ? 1 : 0;
      const bHasGenre = Array.isArray(b.album.genres) && b.album.genres.length > 0 ? 1 : 0;
      if (aHasGenre !== bHasGenre) return bHasGenre - aHasGenre;
      return a.seedScore - b.seedScore;
    }
    return a.seedScore - b.seedScore;
  });

  return indexed.map(function (entry) { return entry.album; });
}

function resolveHeroEyebrow(bucketKey, album) {
  if (bucketKey === "highest") {
    return auth.safeTranslate("home.hero.eyebrow.topRated", "TOP RATED");
  }
  if (bucketKey === "starred") {
    return auth.safeTranslate("home.hero.eyebrow.favorite", "FAVORITE");
  }
  if (bucketKey === "frequent") {
    return auth.safeTranslate("home.hero.eyebrow.heavyRotation", "HEAVY ROTATION");
  }
  if (bucketKey === "newest") {
    return auth.safeTranslate("home.hero.eyebrow.newlyAdded", "NEWLY ADDED");
  }
  if (bucketKey === "recent") {
    return auth.safeTranslate("home.hero.eyebrow.recent", "RECENTLY PLAYED");
  }
  const genre = Array.isArray(album && album.genres) && album.genres.length > 0
    ? mappers.nonBlankString(album.genres[0])
    : null;
  return genre || auth.safeTranslate("home.hero.eyebrow.discover", "DISCOVER");
}

/**
 * Multi-signal deterministic daily-seeded Hero carousel builder:
 * combines Top Rated, Starred, Heavy Rotation, Newly Added, and Discovery albums,
 * strictly deduplicating by album ID and coverArtId, capping at 2 per artist,
 * and avoiding the top-2 Recently Played albums unless the library is tiny.
 */
function buildCuratedHeroItems(signals, daySeed) {
  const recent = Array.isArray(signals.recent) ? signals.recent : [];
  const top2RecentIds = Object.create(null);
  for (let i = 0; i < Math.min(2, recent.length); i++) {
    const id = mappers.idString(recent[i] && recent[i].id);
    if (id) top2RecentIds[id] = true;
  }

  const buckets = {
    highest: orderBucketCandidates(signals.highest, "highest", daySeed, "highest"),
    starred: orderBucketCandidates(signals.starred, "starred", daySeed, "starred"),
    frequent: orderBucketCandidates(signals.frequent, "frequent", daySeed, "frequent"),
    newest: orderBucketCandidates(signals.newest, "newest", daySeed, "newest"),
    random: orderBucketCandidates(signals.random, "random", daySeed, "random")
  };

  const heroItems = [];
  const usedAlbumIds = Object.create(null);
  const usedCoverIds = Object.create(null);
  const artistCounts = Object.create(null);

  function tryAdd(album, bucketKey, rules) {
    if (heroItems.length >= MAX_HERO_ITEMS) return false;
    if (!album || typeof album !== "object") return false;
    const id = mappers.idString(album.id);
    if (!id || usedAlbumIds[id]) return false;
    if (rules.avoidTop2Recent && top2RecentIds[id]) return false;
    if (rules.avoidSlot1Recent && recent[0] && mappers.idString(recent[0].id) === id) return false;

    const coverKey = albumCoverKey(album);
    if (rules.dedupCover && coverKey && usedCoverIds[coverKey]) return false;

    const artistKey = albumArtistKey(album);
    if (rules.enforceArtistCap && artistKey && (artistCounts[artistKey] || 0) >= MAX_HERO_PER_ARTIST) {
      return false;
    }

    usedAlbumIds[id] = true;
    if (coverKey) usedCoverIds[coverKey] = true;
    if (artistKey) artistCounts[artistKey] = (artistCounts[artistKey] || 0) + 1;

    heroItems.push(
      Object.assign({}, album, {
        itemType: "album",
        eyebrow: resolveHeroEyebrow(bucketKey, album)
      })
    );
    return true;
  }

  function pickOneFromBucket(bucketKey, list, rules) {
    for (let i = 0; i < list.length; i++) {
      if (tryAdd(list[i], bucketKey, rules)) return true;
    }
    return false;
  }

  const strictRules = {
    avoidTop2Recent: true,
    avoidSlot1Recent: true,
    dedupCover: true,
    enforceArtistCap: true
  };

  // Pass 1: 1 pick from each of the 5 signals in priority order.
  const primaryOrder = ["highest", "starred", "frequent", "newest", "random"];
  for (let i = 0; i < primaryOrder.length && heroItems.length < MAX_HERO_ITEMS; i++) {
    const key = primaryOrder[i];
    pickOneFromBucket(key, buckets[key], strictRules);
  }

  // Pass 2: Round-robin fill remaining strict slots across signals.
  const secondaryOrder = ["starred", "frequent", "highest", "newest", "random"];
  let madeProgress = true;
  while (heroItems.length < MAX_HERO_ITEMS && madeProgress) {
    madeProgress = false;
    for (let i = 0; i < secondaryOrder.length && heroItems.length < MAX_HERO_ITEMS; i++) {
      const key = secondaryOrder[i];
      if (pickOneFromBucket(key, buckets[key], strictRules)) {
        madeProgress = true;
      }
    }
  }

  // Pass 3 (small library fallback): allow recent[2..], then recent[1], avoiding recent[0] first.
  if (heroItems.length < MAX_HERO_ITEMS) {
    const avoidSlot1Only = {
      avoidTop2Recent: false,
      avoidSlot1Recent: true,
      dedupCover: true,
      enforceArtistCap: true
    };
    const fallbackBuckets = [
      { key: "highest", list: buckets.highest },
      { key: "starred", list: buckets.starred },
      { key: "frequent", list: buckets.frequent },
      { key: "newest", list: buckets.newest },
      { key: "random", list: buckets.random },
      { key: "recent", list: recent.slice(2) },
      { key: "recent", list: recent.slice(1, 2) }
    ];
    for (let b = 0; b < fallbackBuckets.length && heroItems.length < MAX_HERO_ITEMS; b++) {
      const entry = fallbackBuckets[b];
      for (let i = 0; i < entry.list.length && heroItems.length < MAX_HERO_ITEMS; i++) {
        tryAdd(entry.list[i], entry.key, avoidSlot1Only);
      }
    }
  }

  // Pass 4 (tiny library fallback): relax cover/artist caps and finally allow recent[0] if still underfilled.
  if (heroItems.length < MAX_HERO_ITEMS) {
    const relaxedRules = {
      avoidTop2Recent: false,
      avoidSlot1Recent: false,
      dedupCover: false,
      enforceArtistCap: false
    };
    const allPools = [
      { key: "highest", list: buckets.highest },
      { key: "starred", list: buckets.starred },
      { key: "frequent", list: buckets.frequent },
      { key: "newest", list: buckets.newest },
      { key: "random", list: buckets.random },
      { key: "recent", list: recent.slice(1) },
      { key: "recent", list: recent.slice(0, 1) }
    ];
    for (let p = 0; p < allPools.length && heroItems.length < MAX_HERO_ITEMS; p++) {
      const entry = allPools[p];
      for (let i = 0; i < entry.list.length && heroItems.length < MAX_HERO_ITEMS; i++) {
        tryAdd(entry.list[i], entry.key, relaxedRules);
      }
    }
  }

  return heroItems;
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

function albumDateSortKey(album) {
  if (!album || typeof album !== "object") return "";
  const iso = mappers.nonBlankString(album.originalReleaseDate);
  if (iso) return iso;
  if (typeof album.year === "number" && isFinite(album.year) && album.year > 0) {
    const y = Math.trunc(album.year);
    if (y < 10) return "000" + y;
    if (y < 100) return "00" + y;
    if (y < 1000) return "0" + y;
    return String(y);
  }
  return "";
}

function sortAlbumsNewestFirst(albums) {
  if (!Array.isArray(albums) || albums.length <= 1) return Array.isArray(albums) ? albums.slice() : [];
  return albums.slice().sort(function (a, b) {
    const da = albumDateSortKey(a);
    const db = albumDateSortKey(b);
    if (da && db && da !== db) return db.localeCompare(da);
    if (da && !db) return -1;
    if (!da && db) return 1;
    const ca = typeof a.createdAtEpochMs === "number" ? a.createdAtEpochMs : 0;
    const cb = typeof b.createdAtEpochMs === "number" ? b.createdAtEpochMs : 0;
    if (ca !== cb) return cb - ca;
    return String(a.title || "").localeCompare(String(b.title || ""));
  });
}

function selectLatestRelease(sortedAlbums) {
  if (!Array.isArray(sortedAlbums) || sortedAlbums.length === 0) return null;
  for (let i = 0; i < sortedAlbums.length; i++) {
    const a = sortedAlbums[i];
    if (!a) continue;
    const types = Array.isArray(a.releaseTypes) ? a.releaseTypes : [];
    const isComp = a.isCompilation === true || types.indexOf("compilation") >= 0;
    if (!isComp && albumDateSortKey(a)) {
      return a;
    }
  }
  for (let i = 0; i < sortedAlbums.length; i++) {
    if (sortedAlbums[i] && albumDateSortKey(sortedAlbums[i])) {
      return sortedAlbums[i];
    }
  }
  return sortedAlbums[0];
}

function partitionArtistAlbums(albums) {
  const sorted = sortAlbumsNewestFirst(albums);
  const hasReleaseTypeSignals = sorted.some(function (a) {
    return (Array.isArray(a.releaseTypes) && a.releaseTypes.length > 0) || a.isCompilation === true;
  });

  if (!hasReleaseTypeSignals) {
    return {
      all: sorted,
      albums: sorted,
      singlesAndEps: [],
      live: [],
      compilations: []
    };
  }

  const studioAlbums = [];
  const singlesAndEps = [];
  const live = [];
  const compilations = [];

  for (let i = 0; i < sorted.length; i++) {
    const album = sorted[i];
    const types = Array.isArray(album.releaseTypes) ? album.releaseTypes : [];
    const hasLive = types.indexOf("live") >= 0;
    const hasComp = album.isCompilation === true || types.indexOf("compilation") >= 0;
    const hasSingleOrEp = types.indexOf("single") >= 0 || types.indexOf("ep") >= 0;

    if (hasLive) {
      live.push(album);
    } else if (hasComp) {
      compilations.push(album);
    } else if (hasSingleOrEp) {
      singlesAndEps.push(album);
    } else {
      studioAlbums.push(album);
    }
  }

  return {
    all: sorted,
    albums: studioAlbums,
    singlesAndEps: singlesAndEps,
    live: live,
    compilations: compilations
  };
}

function extractArtistHeroImages(infoDto, artistDto) {
  const candidates = [
    infoDto && infoDto.largeImageUrl,
    infoDto && infoDto.mediumImageUrl,
    artistDto && artistDto.artistImageUrl
  ];
  const seen = Object.create(null);
  const out = [];
  for (let i = 0; i < candidates.length; i++) {
    let raw = mappers.nonBlankString(candidates[i]);
    if (!raw) continue;
    if (raw.startsWith("//")) raw = "https:" + raw;
    if (!/^https?:\/\//i.test(raw)) continue;
    if (!seen[raw]) {
      seen[raw] = true;
      out.push({ url: raw });
    }
  }
  return out;
}

function aggregateArtistGenres(albums) {
  if (!Array.isArray(albums) || albums.length === 0) return [];
  const counts = Object.create(null);
  const displayNames = Object.create(null);
  for (let i = 0; i < albums.length; i++) {
    const genres = albums[i] && albums[i].genres;
    if (!Array.isArray(genres)) continue;
    for (let j = 0; j < genres.length; j++) {
      const g = mappers.nonBlankString(genres[j]);
      if (!g) continue;
      const key = g.toLowerCase();
      counts[key] = (counts[key] || 0) + 1;
      if (!displayNames[key]) displayNames[key] = g;
    }
  }
  return Object.keys(counts)
    .sort(function (a, b) {
      return counts[b] !== counts[a] ? counts[b] - counts[a] : displayNames[a].localeCompare(displayNames[b]);
    })
    .slice(0, 5)
    .map(function (k) { return displayNames[k]; });
}

async function fetchArtistRecord(artistId) {
  if (!artistId) return { dto: null, artist: null, albums: [] };
  const res = await http.executeSubsonicRequest({
    endpoint: "getArtist",
    params: [["id", artistId]]
  });
  const dto = res.response && res.response.artist;
  if (!dto) return { dto: null, artist: null, albums: [] };
  const mappedArtist = mappers.mapArtist(dto);
  const rawAlbums = Array.isArray(dto.album) ? dto.album : [];
  const albums = rawAlbums.map(mappers.mapAlbum).filter(Boolean);
  return { dto: dto, artist: mappedArtist, albums: albums };
}

async function fetchArtistTopSongs(artistName, count) {
  const cleanName = mappers.nonBlankString(artistName);
  if (!cleanName) return [];
  const safeCount = Math.max(1, Math.min(100, Math.floor(Number(count) || 50)));
  const res = await http.executeSubsonicRequest({
    endpoint: "getTopSongs",
    params: [
      ["artist", cleanName],
      ["count", String(safeCount)]
    ]
  });
  const rawSongs = (res.response && res.response.topSongs && res.response.topSongs.song) || [];
  return Array.isArray(rawSongs)
    ? rawSongs.map(mappers.mapSong).filter(Boolean).slice(0, safeCount)
    : [];
}

async function fetchArtistInfo2(artistId, similarCount) {
  if (!artistId) return null;
  const safeCount = Math.max(1, Math.min(50, Math.floor(Number(similarCount) || 20)));
  const res = await http.executeSubsonicRequest({
    endpoint: "getArtistInfo2",
    params: [
      ["id", artistId],
      ["count", String(safeCount)]
    ]
  });
  const info = res.response && res.response.artistInfo2;
  return info && typeof info === "object" ? info : null;
}

function buildPaginatedArtistSection(id, kind, title, itemType, fullList) {
  const list = Array.isArray(fullList) ? fullList : [];
  if (list.length === 0) return null;
  const pageItems = list.slice(0, ARTIST_SECTION_PAGE_SIZE);
  const hasMore = list.length > ARTIST_SECTION_PAGE_SIZE;
  return {
    id: id,
    kind: kind,
    title: title,
    itemType: itemType,
    items: pageItems,
    paginationMode: "page",
    isEnd: !hasMore,
    hasMore: hasMore,
    nextPage: hasMore ? 2 : null
  };
}

function sliceArtistSectionPage(sectionId, itemType, fullList, page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  const list = Array.isArray(fullList) ? fullList : [];
  const start = (safePage - 1) * ARTIST_SECTION_PAGE_SIZE;
  const items = list.slice(start, start + ARTIST_SECTION_PAGE_SIZE);
  const hasMore = start + items.length < list.length;
  return {
    sectionId: sectionId,
    itemType: itemType,
    items: items,
    page: safePage,
    nextPage: hasMore ? safePage + 1 : null,
    isEnd: !hasMore || items.length === 0,
    hasMore: hasMore && items.length > 0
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
    const record = await fetchArtistRecord(artistId);
    if (!record.dto) {
      throw auth.createPluginError("INVALID_RESPONSE", "Subsonic getArtist response missing 'artist' payload");
    }
    return {
      isEnd: true,
      artistItem: record.artist || artistItem,
      data: sortAlbumsNewestFirst(record.albums)
    };
  }

  let artistName = mappers.nonBlankString(artistItem && (artistItem.name || artistItem.title));
  if (!artistName && artistId) {
    const record = await fetchArtistRecord(artistId);
    artistName = mappers.nonBlankString(record.dto && record.dto.name);
  }
  if (!artistName) {
    return { isEnd: true, data: [] };
  }
  const songs = await fetchArtistTopSongs(artistName, 50);
  return {
    isEnd: true,
    data: songs
  };
}

async function getArtistInfo(artistItem) {
  const artistId = mappers.idString(artistItem && artistItem.id);
  let artistName = mappers.nonBlankString(artistItem && (artistItem.name || artistItem.title));
  if (!artistId && !artistName) return null;

  const tasks = [
    async function () { return artistId ? fetchArtistInfo2(artistId, 20) : null; },
    async function () { return artistId ? fetchArtistRecord(artistId) : { dto: null, artist: null, albums: [] }; },
    async function () { return artistName ? fetchArtistTopSongs(artistName, 20) : []; }
  ];
  const results = await runWithConcurrency(tasks, 3);

  const info = results[0].ok ? results[0].value : null;
  const record = results[1].ok && results[1].value ? results[1].value : { dto: null, artist: null, albums: [] };
  let topSongs = results[2].ok && Array.isArray(results[2].value) ? results[2].value : [];

  if (!artistName && record.dto) {
    artistName = mappers.nonBlankString(record.dto.name);
    if (artistName) {
      try {
        topSongs = await fetchArtistTopSongs(artistName, 20);
      } catch (_) {}
    }
  }

  const out = {};
  if (info) {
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
  }

  if (record.artist) {
    out.artistItem = record.artist;
    if (!out.musicBrainzId && record.artist.musicBrainzId) {
      out.musicBrainzId = record.artist.musicBrainzId;
    }
    if (!out.avatar && record.artist.artistImageUrl) {
      out.avatar = record.artist.artistImageUrl;
    }
  }

  const heroImages = extractArtistHeroImages(info, record.dto);
  if (heroImages.length > 0) out.heroImages = heroImages;

  const sortedAlbums = sortAlbumsNewestFirst(record.albums);
  const latestRelease = selectLatestRelease(sortedAlbums);
  if (latestRelease) out.latestRelease = latestRelease;

  const genres = aggregateArtistGenres(sortedAlbums);
  if (genres.length > 0) out.genres = genres;

  if (topSongs.length > 0) out.topSongs = topSongs;

  if (record.artist || topSongs.length > 0 || sortedAlbums.length > 0 || info) {
    const actions = {
      canPlay: topSongs.length > 0 || sortedAlbums.length > 0,
      canShare: Boolean(artistId),
      followCapability: artistId ? "readWrite" : "none",
      requiresAuthToFollow: false
    };
    if (record.artist) {
      actions.isFollowed = Boolean(record.artist.isStarred);
    }
    out.actions = actions;
  }

  return Object.keys(out).length > 0 ? out : null;
}

async function getArtistSections(artistItem) {
  const artistId = mappers.idString(artistItem && artistItem.id);
  let artistName = mappers.nonBlankString(artistItem && (artistItem.name || artistItem.title));

  const tasks = [];
  if (artistId) {
    tasks.push({ key: "record", run: async function () { return fetchArtistRecord(artistId); } });
  }
  if (artistName) {
    tasks.push({ key: "topSongs", run: async function () { return fetchArtistTopSongs(artistName, 50); } });
  }
  if (artistId) {
    tasks.push({ key: "info", run: async function () { return fetchArtistInfo2(artistId, 30); } });
  }
  const results = await runWithConcurrency(
    tasks.map(function (t) { return t.run; }),
    3
  );

  let anySucceeded = false;
  let firstError = null;
  let record = { dto: null, artist: null, albums: [] };
  let topSongs = [];
  let info = null;
  for (let i = 0; i < tasks.length; i++) {
    const res = results[i];
    if (res && res.ok) {
      anySucceeded = true;
      if (tasks[i].key === "record" && res.value) record = res.value;
      else if (tasks[i].key === "topSongs" && Array.isArray(res.value)) topSongs = res.value;
      else if (tasks[i].key === "info") info = res.value;
    } else if (res && res.error) {
      if (isFatalAuthOrLimitError(res.error)) throw res.error;
      if (!firstError) firstError = res.error;
    }
  }
  if (tasks.length > 0 && !anySucceeded && firstError) {
    throw firstError;
  }

  if (!artistName && record.dto) {
    artistName = mappers.nonBlankString(record.dto.name);
    if (artistName) {
      try {
        topSongs = await fetchArtistTopSongs(artistName, 50);
      } catch (_) {}
    }
  }

  const partitioned = partitionArtistAlbums(record.albums);
  const latestRelease = selectLatestRelease(partitioned.all);
  const heroImages = extractArtistHeroImages(info, record.dto);
  const similarArtists = info && Array.isArray(info.similarArtist)
    ? info.similarArtist.map(mappers.mapArtist).filter(Boolean)
    : [];

  const sections = [];
  const addSection = function (sec) {
    if (sec) sections.push(sec);
  };

  addSection(
    buildPaginatedArtistSection(
      "top_songs",
      "topSongs",
      auth.safeTranslate("artist.section.topSongs.title", "Top Songs"),
      "song",
      topSongs
    )
  );
  addSection(
    buildPaginatedArtistSection(
      "albums",
      "albums",
      auth.safeTranslate("artist.section.albums.title", "Albums"),
      "album",
      partitioned.albums
    )
  );
  addSection(
    buildPaginatedArtistSection(
      "singles_and_eps",
      "singlesAndEps",
      auth.safeTranslate("artist.section.singlesAndEps.title", "Singles & EPs"),
      "album",
      partitioned.singlesAndEps
    )
  );
  addSection(
    buildPaginatedArtistSection(
      "live",
      "live",
      auth.safeTranslate("artist.section.live.title", "Live Albums"),
      "album",
      partitioned.live
    )
  );
  addSection(
    buildPaginatedArtistSection(
      "compilations",
      "compilations",
      auth.safeTranslate("artist.section.compilations.title", "Compilations"),
      "album",
      partitioned.compilations
    )
  );
  addSection(
    buildPaginatedArtistSection(
      "similar_artists",
      "similarArtists",
      auth.safeTranslate("artist.section.similarArtists.title", "Similar Artists"),
      "artist",
      similarArtists
    )
  );

  const out = { sections: sections };
  if (latestRelease) out.latestRelease = latestRelease;
  if (heroImages.length > 0) out.heroImages = heroImages;
  return out;
}

async function getArtistSectionItems(artistItem, sectionId, pageOrCursor) {
  const secId = String(sectionId || "").trim();
  const safePage = Math.max(1, parseInt(String(pageOrCursor == null ? "1" : pageOrCursor), 10) || 1);
  const artistId = mappers.idString(artistItem && artistItem.id);
  let artistName = mappers.nonBlankString(artistItem && (artistItem.name || artistItem.title));

  if (secId === "top_songs") {
    if (!artistName && artistId) {
      const record = await fetchArtistRecord(artistId);
      artistName = mappers.nonBlankString(record.dto && record.dto.name);
    }
    const topSongs = artistName ? await fetchArtistTopSongs(artistName, 100) : [];
    return sliceArtistSectionPage(secId, "song", topSongs, safePage);
  }

  if (secId === "albums" || secId === "singles_and_eps" || secId === "live" || secId === "compilations") {
    const record = artistId ? await fetchArtistRecord(artistId) : { albums: [] };
    const partitioned = partitionArtistAlbums(record.albums);
    const bucket =
      secId === "albums"
        ? partitioned.albums
        : secId === "singles_and_eps"
          ? partitioned.singlesAndEps
          : secId === "live"
            ? partitioned.live
            : partitioned.compilations;
    return sliceArtistSectionPage(secId, "album", bucket, safePage);
  }

  if (secId === "similar_artists") {
    const info = artistId ? await fetchArtistInfo2(artistId, 50) : null;
    const similar = info && Array.isArray(info.similarArtist)
      ? info.similarArtist.map(mappers.mapArtist).filter(Boolean)
      : [];
    return sliceArtistSectionPage(secId, "artist", similar, safePage);
  }

  return {
    sectionId: secId,
    itemType: "album",
    items: [],
    page: safePage,
    nextPage: null,
    isEnd: true,
    hasMore: false
  };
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

function resolveCachedUsernameSync() {
  try {
    const cfg = auth.getAuthConfig();
    if (cfg.authMode === auth.AUTH_MODE_TOKEN_SALT) return cfg.username;
    return mutations.readCachedTokenUsername(cfg.apiKey) || cfg.username || null;
  } catch (_) {
    return null;
  }
}

async function fetchHomePlaylists() {
  const res = await http.executeSubsonicRequest({
    endpoint: "getPlaylists",
    params: [],
    timeoutMs: HOME_REQUEST_TIMEOUT_MS
  });
  const list = (res.response && res.response.playlists && res.response.playlists.playlist) || [];
  if (!Array.isArray(list) || list.length === 0) return [];

  const username = resolveCachedUsernameSync();
  const playlists = [];
  for (let i = 0; i < list.length; i++) {
    const mapped = mappers.mapPlaylist(list[i], username);
    if (!mapped || isLegacySystemPlaylist(mapped)) continue;
    playlists.push(mapped);
  }

  playlists.sort(function (a, b) {
    const aHasSongs = (a.songCount || 0) > 0 ? 1 : 0;
    const bHasSongs = (b.songCount || 0) > 0 ? 1 : 0;
    if (aHasSongs !== bHasSongs) return bHasSongs - aHasSongs;
    const ta = a.changedAtEpochMs || a.createdAtEpochMs || 0;
    const tb = b.changedAtEpochMs || b.createdAtEpochMs || 0;
    if (ta !== tb) return tb - ta;
    return String(a.title || "").localeCompare(String(b.title || ""));
  });

  return playlists.slice(0, HOME_SHELF_SIZE);
}

async function getHomeSections() {
  endpoints.getCandidateEndpoints();
  auth.getAuthConfig();

  const homeOpts = { timeoutMs: HOME_REQUEST_TIMEOUT_MS };
  const tasks = [
    async function () { return (await fetchAlbumListPage("recent", HOME_FETCH_SIZE, 0, homeOpts)).albums; },
    async function () { return (await fetchAlbumListPage("newest", HOME_FETCH_SIZE, 0, homeOpts)).albums; },
    async function () { return (await fetchAlbumListPage("frequent", HOME_FETCH_SIZE, 0, homeOpts)).albums; },
    async function () { return (await fetchAlbumListPage("starred", HOME_FETCH_SIZE, 0, homeOpts)).albums; },
    async function () { return (await fetchAlbumListPage("highest", HOME_FETCH_SIZE, 0, homeOpts)).albums; },
    async function () { return (await fetchAlbumListPage("random", HOME_FETCH_SIZE, 0, homeOpts)).albums; },
    async function () { return fetchHomePlaylists(); }
  ];

  const results = await runWithConcurrency(tasks, HOME_MAX_CONCURRENCY);

  const anySucceeded = results.some(function (r) { return r && r.ok; });
  if (!anySucceeded) {
    let firstError = null;
    for (let i = 0; i < results.length; i++) {
      if (results[i] && results[i].error) {
        if (isFatalAuthOrLimitError(results[i].error)) {
          throw results[i].error;
        }
        if (!firstError) firstError = results[i].error;
      }
    }
    if (firstError) {
      throw firstError;
    }
  }

  const recent = results[0].ok ? results[0].value : [];
  const newest = results[1].ok ? results[1].value : [];
  const frequent = results[2].ok ? results[2].value : [];
  const starred = results[3].ok ? results[3].value : [];
  const highest = results[4].ok ? results[4].value : [];
  const random = results[5].ok ? results[5].value : [];
  const playlists = results[6].ok ? results[6].value : [];

  const daySeed = Math.floor(Date.now() / 86400000);
  const heroItems = buildCuratedHeroItems(
    {
      highest: highest,
      starred: starred,
      frequent: frequent,
      newest: newest,
      recent: recent,
      random: random
    },
    daySeed
  );

  const sections = [];
  if (recent.length > 0) {
    sections.push({
      id: "navidrome_recent",
      title: auth.safeTranslate("home.recentAlbums.title", "Recently Played"),
      subtitle: auth.safeTranslate("home.recentAlbums.subtitle", "Pick up where you left off"),
      itemType: "album",
      items: recent.slice(0, HOME_SHELF_SIZE)
    });
  }
  if (newest.length > 0) {
    sections.push({
      id: "navidrome_newest",
      title: auth.safeTranslate("home.newestAlbums.title", "Recently Added"),
      subtitle: auth.safeTranslate("home.newestAlbums.subtitle", "Latest additions to your library"),
      itemType: "album",
      items: newest.slice(0, HOME_SHELF_SIZE)
    });
  }
  if (frequent.length > 0) {
    sections.push({
      id: "navidrome_frequent",
      title: auth.safeTranslate("home.frequentAlbums.title", "Most Played"),
      subtitle: auth.safeTranslate("home.frequentAlbums.subtitle", "Heavy rotation albums"),
      itemType: "album",
      items: frequent.slice(0, HOME_SHELF_SIZE)
    });
  }
  if (highest.length > 0) {
    sections.push({
      id: "navidrome_highest",
      title: auth.safeTranslate("home.highestAlbums.title", "Top Rated"),
      subtitle: auth.safeTranslate("home.highestAlbums.subtitle", "Your highest-rated albums"),
      itemType: "album",
      items: highest.slice(0, HOME_SHELF_SIZE)
    });
  }
  if (starred.length > 0) {
    sections.push({
      id: "navidrome_starred",
      title: auth.safeTranslate("home.starredAlbums.title", "Starred Albums"),
      subtitle: auth.safeTranslate("home.starredAlbums.subtitle", "Your favorited releases"),
      itemType: "album",
      items: starred.slice(0, HOME_SHELF_SIZE)
    });
  }
  if (playlists.length > 0) {
    sections.push({
      id: "navidrome_playlists",
      title: auth.safeTranslate("home.playlists.title", "Playlists"),
      subtitle: auth.safeTranslate("home.playlists.subtitle", "Personal and shared playlists"),
      itemType: "playlist",
      items: playlists
    });
  }
  if (random.length > 0) {
    sections.push({
      id: "navidrome_random",
      title: auth.safeTranslate("home.randomAlbums.title", "Discover"),
      subtitle: auth.safeTranslate("home.randomAlbums.subtitle", "Random selection from your server"),
      itemType: "album",
      items: random.slice(0, HOME_SHELF_SIZE)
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
      id: "highest_rated",
      title: auth.safeTranslate("section.highestRated.title", "Top Rated Albums"),
      subtitle: auth.safeTranslate("section.highestRated.subtitle", "Your highest-rated albums"),
      icon: "star",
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
    const res = await fetchAlbumListPage("newest", SECTION_PAGE_SIZE, offset);
    return { isEnd: res.isEnd, data: res.albums };
  }
  if (id === "recent_albums") {
    const res = await fetchAlbumListPage("recent", SECTION_PAGE_SIZE, offset);
    return { isEnd: res.isEnd, data: res.albums };
  }
  if (id === "frequent_albums") {
    const res = await fetchAlbumListPage("frequent", SECTION_PAGE_SIZE, offset);
    return { isEnd: res.isEnd, data: res.albums };
  }
  if (id === "highest_rated") {
    const res = await fetchAlbumListPage("highest", SECTION_PAGE_SIZE, offset);
    return { isEnd: res.isEnd, data: res.albums };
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

async function fetchStarred2Raw() {
  const folderId = auth.getDefaultMusicFolderId();
  const params = folderId ? [["musicFolderId", folderId]] : [];
  const res = await http.executeSubsonicRequest({
    endpoint: "getStarred2",
    params: params
  });
  return (res.response && res.response.starred2) || null;
}

async function getUserLikedSongs(page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) return { isEnd: true, data: [] };
  const raw = await fetchStarred2Raw();
  return { isEnd: true, data: mappers.mapStarredSongs(raw) };
}

async function getUserLikedSongIds() {
  const raw = await fetchStarred2Raw();
  return mappers.mapStarredSongIds(raw);
}

async function getUserSavedAlbums(page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) return { isEnd: true, data: [] };
  const raw = await fetchStarred2Raw();
  return { isEnd: true, data: mappers.mapStarredAlbums(raw) };
}

async function getUserFollowedArtists(page) {
  const safePage = Math.max(1, Math.floor(Number(page) || 1));
  if (safePage > 1) return { isEnd: true, data: [] };
  const raw = await fetchStarred2Raw();
  return { isEnd: true, data: mappers.mapStarredArtists(raw) };
}

module.exports = {
  buildCuratedHeroItems,
  isLegacySystemPlaylist,
  partitionArtistAlbums,
  selectLatestRelease,
  getHomeSections,
  getLibrarySections,
  getLibrarySectionItems,
  getAlbumInfo,
  getArtistWorks,
  getArtistInfo,
  getArtistSections,
  getArtistSectionItems,
  getMusicSheetInfo,
  getAuthStatus,
  getUserPlaylists,
  getUserLikedSongs,
  getUserLikedSongIds,
  getUserSavedAlbums,
  getUserFollowedArtists
};
