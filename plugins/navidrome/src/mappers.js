"use strict";

const GENERIC_CONTAINER_MIMES = {
  "audio/mp4": true,
  "video/mp4": true,
  "application/mp4": true,
  "audio/m4a": true,
  "audio/x-m4a": true,
  "application/octet-stream": true
};

const EXPLICIT_COPYRIGHT_REGEX = /(?:[©℗]|\([cp]\)|\bcopyright\b|版权|all rights reserved)/i;
const HI_RES_MIN_SAMPLING_RATE_HZ = 88200;

function nonBlankString(val) {
  if (val === undefined || val === null) return null;
  if (typeof val === "boolean") return null;
  const s = String(val).trim();
  return s.length > 0 ? s : null;
}

function httpUrlString(val) {
  const s = nonBlankString(val);
  if (!s || !/^https?:\/\//i.test(s)) return null;
  return s;
}

function idString(val) {
  if (val === undefined || val === null || typeof val === "boolean") return null;
  if (typeof val === "number") {
    if (!isFinite(val)) return null;
    return String(val);
  }
  const s = String(val).trim();
  return s.length > 0 ? s : null;
}

function musicFolderIdString(val) {
  if (typeof val === "string") {
    const s = val.trim();
    return s.length > 0 ? s : null;
  }
  if (typeof val === "number" && isFinite(val)) {
    return String(Math.trunc(val));
  }
  return null;
}

function positiveInt(val) {
  if (typeof val === "boolean" || val === null || val === undefined || val === "") return null;
  const n = Number(val);
  if (!isFinite(n)) return null;
  const i = Math.trunc(n);
  return i > 0 ? i : null;
}

function nonNegInt(val, fallback) {
  if (typeof val === "boolean" || val === null || val === undefined || val === "") {
    return fallback !== undefined ? fallback : 0;
  }
  const n = Number(val);
  if (!isFinite(n)) return fallback !== undefined ? fallback : 0;
  return Math.max(0, Math.trunc(n));
}

function parseIsoTimestampMs(raw) {
  if (raw === undefined || raw === null) return null;
  if (typeof raw === "number") {
    return isFinite(raw) && raw > 0 ? Math.trunc(raw) : null;
  }
  const trimmed = String(raw).trim();
  if (!trimmed) return null;
  if (/^\d+$/.test(trimmed)) {
    const n = Number(trimmed);
    return isFinite(n) && n > 0 ? Math.trunc(n) : null;
  }
  let normalized = trimmed;
  // LocalDateTime without timezone indicator (e.g. "2024-05-01T12:00:00") is interpreted as UTC
  const hasT = normalized.indexOf("T") >= 0 || normalized.indexOf("t") >= 0;
  if (hasT) {
    const tIdx = Math.max(normalized.indexOf("T"), normalized.indexOf("t"));
    const tail = normalized.slice(tIdx + 1);
    const hasZone = /[Zz]$/.test(tail) || /[+-]\d{2}:?\d{2}$/.test(tail);
    if (!hasZone) {
      normalized = normalized + "Z";
    }
  }
  const ms = Date.parse(normalized);
  return isFinite(ms) ? ms : null;
}

function daysInMonth(year, month) {
  if (month === 1 || month === 3 || month === 5 || month === 7 || month === 8 || month === 10 || month === 12) return 31;
  if (month === 4 || month === 6 || month === 9 || month === 11) return 30;
  if (month === 2) {
    return (year % 4 === 0 && year % 100 !== 0) || (year % 400 === 0) ? 29 : 28;
  }
  return 0;
}

function pad2(n) {
  return n < 10 ? "0" + n : String(n);
}

function pad4(n) {
  if (n < 10) return "000" + n;
  if (n < 100) return "00" + n;
  if (n < 1000) return "0" + n;
  return String(n);
}

function toNormalizedReleaseDate(itemDate) {
  if (!itemDate || typeof itemDate !== "object") return null;
  const year = positiveInt(itemDate.year);
  if (!year || year < 1 || year > 9999) return null;
  const rawMonth = positiveInt(itemDate.month);
  const month = rawMonth && rawMonth >= 1 && rawMonth <= 12 ? rawMonth : null;
  const rawDay = month ? positiveInt(itemDate.day) : null;
  const day = month && rawDay && rawDay >= 1 && rawDay <= daysInMonth(year, month) ? rawDay : null;
  const precision = month && day ? 3 : month ? 2 : 1;
  const iso = month && day
    ? pad4(year) + "-" + pad2(month) + "-" + pad2(day)
    : month
      ? pad4(year) + "-" + pad2(month)
      : pad4(year);
  return { year: year, month: month, day: day, precision: precision, iso: iso };
}

function resolveSubsonicReleaseDate(releaseDate, originalReleaseDate) {
  const primary = toNormalizedReleaseDate(releaseDate);
  const original = toNormalizedReleaseDate(originalReleaseDate);
  if (!primary) return original;
  if (original && original.year === primary.year && original.precision > primary.precision) {
    return original;
  }
  return primary;
}

function detectDolbyAtmosProfile(raw) {
  if (!raw) return null;
  const parts = String(raw).split(",");
  for (let i = 0; i < parts.length; i++) {
    let cleaned = parts[i].trim().replace(/^["']+|["']+$/g, "").toLowerCase();
    cleaned = cleaned
      .replace(/^audio\//, "")
      .replace(/^video\//, "")
      .replace(/^application\//, "")
      .replace(/^\./, "")
      .trim();
    if (!cleaned) continue;
    if (cleaned === "ec+3") return "EAC3_JOC";
    if (cleaned === "ac-4.02.02" || cleaned.startsWith("ac-4.02.02.")) return "AC4_IMS";
    if (cleaned === "ac-4.02.01" || cleaned.startsWith("ac-4.02.01.")) return "AC4_A_JOC";
    const compact = cleaned.replace(/[^a-z0-9]/g, "");
    if (compact === "eac3joc" || compact === "ec3joc") return "EAC3_JOC";
    if (compact === "ac4ims") return "AC4_IMS";
    if (compact === "ac4ajoc") return "AC4_A_JOC";
  }
  return null;
}

function resolveContentType(rawContentType, codecHint) {
  const cleanedMime = nonBlankString(rawContentType);
  const hint = nonBlankString(codecHint);
  if (!hint) return cleanedMime;

  const baseMime = cleanedMime ? cleanedMime.split(";")[0].trim().toLowerCase() : null;
  const isGenericContainer = !baseMime || Boolean(GENERIC_CONTAINER_MIMES[baseMime]);
  if (!isGenericContainer) return cleanedMime;

  const atmos = detectDolbyAtmosProfile(hint);
  if (atmos === "EAC3_JOC") return "audio/eac3-joc";
  if (atmos === "AC4_IMS") return "audio/ac4; codecs=ac-4.02.02";
  if (atmos === "AC4_A_JOC") return "audio/ac4; codecs=ac-4.02.01";

  const norm = hint.toLowerCase().replace(/^audio\//, "");
  if (norm === "alac") return "audio/alac";
  if (norm === "aac" || norm.startsWith("mp4a.40")) return "audio/mp4a-latm";
  if (norm === "flac") return "audio/flac";
  if (norm === "opus") return "audio/opus";
  if (norm === "vorbis") return "audio/vorbis";
  if (norm === "mp3") return "audio/mpeg";
  if (norm === "eac3" || norm === "ec-3" || norm === "e-ac3") return "audio/eac3";
  if (norm === "ac3" || norm === "ac-3") return "audio/ac3";
  if (norm === "ac4" || norm === "ac-4") return "audio/ac4";
  return cleanedMime;
}

function isLosslessAudio(suffix, contentType) {
  const ext = String(suffix || "").trim().toLowerCase().replace(/^\./, "");
  const mime = String(contentType || "").split(";")[0].trim().toLowerCase();
  if (ext === "flac" || ext === "alac" || ext === "wav" || ext === "wave" || ext === "aiff" || ext === "aif" || ext === "wv" || ext === "ape") {
    return true;
  }
  return mime.indexOf("flac") >= 0 || mime.indexOf("alac") >= 0 || mime.indexOf("wav") >= 0 || mime.indexOf("aiff") >= 0;
}

function isDsdAudio(suffix, contentType) {
  const ext = String(suffix || "").trim().toLowerCase().replace(/^\./, "");
  const mime = String(contentType || "").toLowerCase();
  return ext === "dsf" || ext === "dff" || ext === "dsd" || mime.indexOf("dsd") >= 0 || mime.indexOf("dsf") >= 0;
}

function computeIsHiRes(suffix, contentType, samplingRateHz) {
  if (!samplingRateHz || samplingRateHz <= 0) return false;
  if (isDsdAudio(suffix, contentType)) return true;
  return isLosslessAudio(suffix, contentType) && samplingRateHz >= HI_RES_MIN_SAMPLING_RATE_HZ;
}

function mapArtistRefs(rawList) {
  if (!Array.isArray(rawList) || rawList.length === 0) return [];
  const out = [];
  for (let i = 0; i < rawList.length; i++) {
    const item = rawList[i];
    if (!item || typeof item !== "object") continue;
    const id = idString(item.id);
    const name = nonBlankString(item.name);
    if (id && name) out.push({ id: id, name: name });
  }
  return out;
}

function resolveGenres(multiGenres, legacyGenre) {
  const seen = Object.create(null);
  const out = [];
  if (Array.isArray(multiGenres)) {
    for (let i = 0; i < multiGenres.length; i++) {
      const g = multiGenres[i];
      const name = typeof g === "string" ? nonBlankString(g) : (g && nonBlankString(g.name));
      if (name && !seen[name]) {
        seen[name] = true;
        out.push(name);
      }
    }
  }
  if (out.length === 0) {
    const single = nonBlankString(legacyGenre);
    if (single) out.push(single);
  }
  return out;
}

function resolveReleaseTypes(raw) {
  if (!Array.isArray(raw) || raw.length === 0) return [];
  const seen = Object.create(null);
  const out = [];
  for (let i = 0; i < raw.length; i++) {
    const norm = String(raw[i] == null ? "" : raw[i]).trim().toLowerCase();
    if (norm && !seen[norm]) {
      seen[norm] = true;
      out.push(norm);
    }
  }
  return out;
}

function cleanCopyrightText(raw) {
  if (typeof raw !== "string" || !raw) return null;
  const cleaned = raw.replace(/\u0000/g, "").replace(/\uFEFF/g, "").trim();
  return cleaned.length > 0 ? cleaned : null;
}

function resolveAlbumCopyright(albumCopyright, songCopyrights, recordLabels) {
  const direct = cleanCopyrightText(albumCopyright);
  if (direct) return direct;

  if (Array.isArray(songCopyrights) && songCopyrights.length > 0) {
    const counts = Object.create(null);
    let bestText = null;
    let bestCount = 0;
    for (let i = 0; i < songCopyrights.length; i++) {
      const cleaned = cleanCopyrightText(songCopyrights[i]);
      if (!cleaned) continue;
      const key = cleaned.toLowerCase();
      if (!counts[key]) {
        counts[key] = { text: cleaned, count: 1 };
      } else {
        counts[key].count += 1;
      }
      if (counts[key].count > bestCount) {
        bestCount = counts[key].count;
        bestText = counts[key].text;
      }
    }
    if (bestText) return bestText;
  }

  if (Array.isArray(recordLabels) && recordLabels.length > 0) {
    const seen = Object.create(null);
    const notices = [];
    for (let i = 0; i < recordLabels.length; i++) {
      const entry = recordLabels[i];
      const cleaned = cleanCopyrightText(typeof entry === "string" ? entry : (entry && entry.name));
      if (!cleaned || !EXPLICIT_COPYRIGHT_REGEX.test(cleaned)) continue;
      const key = cleaned.toLowerCase();
      if (!seen[key]) {
        seen[key] = true;
        notices.push(cleaned);
      }
    }
    if (notices.length > 0) return notices.join(" · ");
  }
  return null;
}

function mapReplayGain(dto) {
  if (!dto || typeof dto !== "object") return undefined;
  const num = function (v) {
    if (typeof v !== "number" || !isFinite(v)) return undefined;
    return v;
  };
  const info = {};
  const trackGainDb = num(dto.trackGain);
  const albumGainDb = num(dto.albumGain);
  const trackPeak = num(dto.trackPeak);
  const albumPeak = num(dto.albumPeak);
  const baseGainDb = num(dto.baseGain);
  const fallbackGainDb = num(dto.fallbackGain);
  if (trackGainDb !== undefined) info.trackGainDb = trackGainDb;
  if (albumGainDb !== undefined) info.albumGainDb = albumGainDb;
  if (trackPeak !== undefined) info.trackPeak = trackPeak;
  if (albumPeak !== undefined) info.albumPeak = albumPeak;
  if (baseGainDb !== undefined) info.baseGainDb = baseGainDb;
  if (fallbackGainDb !== undefined) info.fallbackGainDb = fallbackGainDb;
  return Object.keys(info).length > 0 ? info : undefined;
}

function resolveComposers(contributors, legacyComposer) {
  const seen = Object.create(null);
  const out = [];
  if (Array.isArray(contributors)) {
    for (let i = 0; i < contributors.length; i++) {
      const entry = contributors[i];
      if (!entry || typeof entry !== "object") continue;
      const role = String(entry.role || "").trim().toLowerCase();
      if (role !== "composer") continue;
      const name = entry.artist && nonBlankString(entry.artist.name);
      if (name && !seen[name]) {
        seen[name] = true;
        out.push(name);
      }
    }
  }
  if (out.length === 0) {
    const single = nonBlankString(legacyComposer);
    if (single) out.push(single);
  }
  return out;
}

function mapSong(dto) {
  if (!dto || typeof dto !== "object") return null;
  const id = idString(dto.id);
  if (!id) return null;

  const title = nonBlankString(dto.title) || "Untitled";
  const artists = mapArtistRefs(dto.artists);
  const albumArtists = mapArtistRefs(dto.albumArtists);
  const displayArtist =
    nonBlankString(dto.displayArtist) ||
    nonBlankString(dto.artist) ||
    (artists.length > 0 ? artists.map(function (a) { return a.name; }).join(", ") : null) ||
    (albumArtists.length > 0 ? albumArtists.map(function (a) { return a.name; }).join(", ") : null) ||
    "Unknown Artist";

  const artistId =
    idString(dto.artistId) ||
    (artists.length > 0 ? artists[0].id : null) ||
    (albumArtists.length > 0 ? albumArtists[0].id : null);

  const resolvedDate = resolveSubsonicReleaseDate(dto.releaseDate, dto.originalReleaseDate);
  const suffix = nonBlankString(dto.suffix);
  const contentType = resolveContentType(dto.contentType, nonBlankString(dto.audioCodec) || nonBlankString(dto.codec));
  const samplingRateHz = positiveInt(dto.samplingRate);
  const bitDepth = positiveInt(dto.bitDepth);
  const bitRateKbps = positiveInt(dto.bitRate);
  const channelCount = positiveInt(dto.channelCount);
  const durationSec = nonNegInt(dto.duration, 0);
  const sizeBytes = nonNegInt(dto.size, 0);
  const coverArtId = idString(dto.coverArt);
  const rawRating = positiveInt(dto.userRating);
  const userRating = rawRating && rawRating >= 1 && rawRating <= 5 ? rawRating : undefined;
  const rawBpm = positiveInt(dto.bpm);
  const bpm = rawBpm && rawBpm >= 20 && rawBpm <= 300 ? rawBpm : undefined;
  const starredAtEpochMs = parseIsoTimestampMs(dto.starred);
  const isStarred = Boolean(nonBlankString(dto.starred));
  const replayGain = mapReplayGain(dto.replayGain);
  const genres = resolveGenres(dto.genres, dto.genre);
  const isHiRes = computeIsHiRes(suffix, contentType, samplingRateHz);
  const musicFolderId = musicFolderIdString(dto.musicFolderId);

  const out = {
    id: id,
    title: title,
    artist: displayArtist,
    displayArtist: displayArtist,
    duration: durationSec,
    discNumber: Math.max(1, positiveInt(dto.discNumber) || 1),
    size: sizeBytes,
    sizeBytes: sizeBytes,
    playCount: nonNegInt(dto.playCount, 0),
    isStarred: isStarred,
    starred: isStarred,
    isExplicit: String(dto.explicitStatus || "").toLowerCase() === "explicit",
    explicit: String(dto.explicitStatus || "").toLowerCase() === "explicit",
    isHiRes: isHiRes
  };

  const albumId = idString(dto.albumId);
  const albumTitle = nonBlankString(dto.album);
  if (albumId) out.albumId = albumId;
  if (albumTitle) out.album = albumTitle;
  if (artistId) out.artistId = artistId;
  if (artists.length > 0) out.artists = artists;
  if (albumArtists.length > 0) out.albumArtists = albumArtists;
  const displayAlbumArtist = nonBlankString(dto.displayAlbumArtist);
  if (displayAlbumArtist) out.displayAlbumArtist = displayAlbumArtist;
  if (genres.length > 0) out.genres = genres;
  if (coverArtId) {
    out.coverArtId = coverArtId;
    out.artwork = coverArtId;
  }
  const trackNumber = positiveInt(dto.track);
  if (trackNumber) out.trackNumber = trackNumber;
  const year = positiveInt(dto.year) || (resolvedDate ? resolvedDate.year : null);
  if (year) out.year = year;
  if (resolvedDate) out.originalReleaseDate = resolvedDate.iso;
  if (suffix) out.suffix = suffix;
  if (contentType) {
    out.contentType = contentType;
    out.mimeType = contentType;
  }
  if (bitRateKbps) {
    out.bitRate = bitRateKbps;
    out.bitRateKbps = bitRateKbps;
  }
  if (bitDepth) out.bitDepth = bitDepth;
  if (samplingRateHz) {
    out.samplingRate = samplingRateHz;
    out.samplingRateHz = samplingRateHz;
  }
  if (channelCount) out.channelCount = channelCount;
  if (replayGain) out.replayGain = replayGain;
  if (starredAtEpochMs != null) out.starredAtEpochMs = starredAtEpochMs;
  if (userRating !== undefined) out.userRating = userRating;
  const path = nonBlankString(dto.path);
  if (path) out.path = path;
  if (musicFolderId) out.musicFolderId = musicFolderId;
  if (bpm !== undefined) out.bpm = bpm;
  const playedAtEpochMs = parseIsoTimestampMs(dto.played);
  if (playedAtEpochMs != null) out.playedAtEpochMs = playedAtEpochMs;
  const createdAtEpochMs = parseIsoTimestampMs(dto.created);
  if (createdAtEpochMs != null) out.createdAtEpochMs = createdAtEpochMs;
  const mbid = nonBlankString(dto.musicBrainzId);
  if (mbid) out.musicBrainzId = mbid;
  const composers = resolveComposers(dto.contributors, dto.composer);
  if (composers.length > 0) out.composers = composers;
  const releaseVersion = nonBlankString(dto.version || dto.releaseVersion);
  if (releaseVersion) out.releaseVersion = releaseVersion;
  const catalogNumber = nonBlankString(dto.catalogNumber);
  if (catalogNumber) out.catalogNumber = catalogNumber;

  return out;
}

function mapAlbum(dto) {
  if (!dto || typeof dto !== "object") return null;
  const id = idString(dto.id);
  if (!id) return null;

  const title = nonBlankString(dto.name) || nonBlankString(dto.title) || "Unknown Album";
  const artists = mapArtistRefs(dto.artists);
  const albumArtists = mapArtistRefs(dto.albumArtists);
  const displayArtist =
    nonBlankString(dto.displayArtist) ||
    nonBlankString(dto.artist) ||
    (albumArtists.length > 0 ? albumArtists.map(function (a) { return a.name; }).join(", ") : null) ||
    (artists.length > 0 ? artists.map(function (a) { return a.name; }).join(", ") : null) ||
    "Unknown Artist";
  const artistId =
    idString(dto.artistId) ||
    (albumArtists.length > 0 ? albumArtists[0].id : null) ||
    (artists.length > 0 ? artists[0].id : null);

  const genres = resolveGenres(dto.genres, dto.genre);
  const discTitles = {};
  let hasDiscTitles = false;
  if (Array.isArray(dto.discTitles)) {
    for (let i = 0; i < dto.discTitles.length; i++) {
      const entry = dto.discTitles[i];
      if (!entry || typeof entry !== "object") continue;
      const disc = positiveInt(entry.disc);
      const discTitle = nonBlankString(entry.title);
      if (disc && discTitle) {
        discTitles[String(disc)] = discTitle;
        hasDiscTitles = true;
      }
    }
  }

  const songList = Array.isArray(dto.song) ? dto.song : [];
  const songCopyrights = songList.map(function (s) { return s && s.copyright; });
  const copyright = resolveAlbumCopyright(dto.copyright, songCopyrights, dto.recordLabels);
  const resolvedDate = resolveSubsonicReleaseDate(dto.releaseDate, dto.originalReleaseDate);
  const songCount = nonNegInt(dto.songCount != null ? dto.songCount : songList.length, 0);
  const durationSec = nonNegInt(dto.duration, 0);
  const coverArtId = idString(dto.coverArt);
  const isStarred = Boolean(nonBlankString(dto.starred));
  const starredAtEpochMs = parseIsoTimestampMs(dto.starred);
  const createdAtEpochMs = parseIsoTimestampMs(dto.created);
  const releaseTypes = resolveReleaseTypes(dto.releaseTypes);
  const recordLabel = Array.isArray(dto.recordLabels) && dto.recordLabels.length > 0
    ? nonBlankString(dto.recordLabels[0] && dto.recordLabels[0].name)
    : null;

  const out = {
    id: id,
    title: title,
    name: title,
    artist: displayArtist,
    displayArtist: displayArtist,
    songCount: songCount,
    worksNum: songCount,
    duration: durationSec,
    durationSec: durationSec,
    playCount: nonNegInt(dto.playCount, 0),
    isStarred: isStarred,
    starred: isStarred,
    isCompilation: dto.isCompilation === true
  };

  const sortName = nonBlankString(dto.sortName);
  if (sortName) out.sortName = sortName;
  if (artistId) out.artistId = artistId;
  if (artists.length > 0) out.artists = artists;
  if (albumArtists.length > 0) out.albumArtists = albumArtists;
  if (coverArtId) {
    out.coverArtId = coverArtId;
    out.artwork = coverArtId;
  }
  const year = positiveInt(dto.year) || (resolvedDate ? resolvedDate.year : null);
  if (year) out.year = year;
  if (resolvedDate) out.originalReleaseDate = resolvedDate.iso;
  if (genres.length > 0) out.genres = genres;
  if (starredAtEpochMs != null) out.starredAtEpochMs = starredAtEpochMs;
  if (createdAtEpochMs != null) out.createdAtEpochMs = createdAtEpochMs;
  if (hasDiscTitles) out.discTitles = discTitles;
  const musicFolderId = musicFolderIdString(dto.musicFolderId);
  if (musicFolderId) out.musicFolderId = musicFolderId;
  if (copyright) out.copyright = copyright;
  if (recordLabel) out.recordLabel = recordLabel;
  if (releaseTypes.length > 0) out.releaseTypes = releaseTypes;
  const rawAlbumRating = positiveInt(dto.userRating);
  if (rawAlbumRating && rawAlbumRating >= 1 && rawAlbumRating <= 5) {
    out.userRating = rawAlbumRating;
  }
  const releaseVersion = nonBlankString(dto.version || dto.releaseVersion);
  if (releaseVersion) out.releaseVersion = releaseVersion;
  const catalogNumber = nonBlankString(dto.catalogNumber);
  if (catalogNumber) out.catalogNumber = catalogNumber;
  const mbid = nonBlankString(dto.musicBrainzId);
  if (mbid) out.musicBrainzId = mbid;

  const animatedUrlFields = [
    "animatedCoverUrl",
    "animatedArtworkUrl",
    "tallVideoUrl",
    "tallUrl",
    "portraitVideoUrl",
    "squareVideoUrl",
    "squareUrl",
    "videoCoverUrl",
    "motionCoverUrl",
    "previewFrameUrl",
    "previewUrl",
    "posterUrl"
  ];
  for (let i = 0; i < animatedUrlFields.length; i++) {
    const field = animatedUrlFields[i];
    const url = httpUrlString(dto[field]);
    if (url) out[field] = url;
  }

  return out;
}

function mapAlbumWithSongs(dto, requestedAlbumId) {
  const rawAlbum = mapAlbum(dto);
  if (!rawAlbum) return null;
  const targetId = nonBlankString(requestedAlbumId) || rawAlbum.id;
  const rawSongs = Array.isArray(dto.song) ? dto.song : [];
  const songs = [];
  for (let i = 0; i < rawSongs.length; i++) {
    const mapped = mapSong(rawSongs[i]);
    if (!mapped) continue;
    mapped.albumId = targetId;
    if (!mapped.album) mapped.album = rawAlbum.title;
    songs.push(mapped);
  }
  rawAlbum.id = targetId;
  rawAlbum.songCount = Math.max(rawAlbum.songCount || 0, songs.length);
  rawAlbum.worksNum = rawAlbum.songCount;
  return { album: rawAlbum, songs: songs };
}

function mapAlbumWithSongsFromDirectory(dirDto, collectedTracks, requestedAlbumId, fallbackAlbum) {
  const tracks = [];
  for (let i = 0; i < collectedTracks.length; i++) {
    const child = collectedTracks[i];
    if (!child || child.isDir === true) continue;
    const mapped = mapSong(child);
    if (mapped) tracks.push(mapped);
  }
  if (tracks.length === 0) return null;

  const firstTrack = tracks[0];
  const fallbackTitle = fallbackAlbum && nonBlankString(fallbackAlbum.title);
  const albumTitle =
    (fallbackTitle && fallbackTitle !== "Unknown Album" ? fallbackTitle : null) ||
    nonBlankString(dirDto && dirDto.name) ||
    nonBlankString(firstTrack.album) ||
    "Unknown Album";

  for (let i = 0; i < tracks.length; i++) {
    tracks[i].albumId = requestedAlbumId;
    if (!tracks[i].album) tracks[i].album = albumTitle;
  }

  let totalDurationSec = 0;
  for (let i = 0; i < tracks.length; i++) {
    totalDurationSec += nonNegInt(tracks[i].duration, 0);
  }

  let album;
  if (fallbackAlbum) {
    album = Object.assign({}, fallbackAlbum, {
      id: requestedAlbumId,
      title: albumTitle,
      name: albumTitle,
      songCount: Math.max(nonNegInt(fallbackAlbum.songCount, 0), tracks.length),
      worksNum: Math.max(nonNegInt(fallbackAlbum.songCount, 0), tracks.length),
      duration: positiveInt(fallbackAlbum.duration) || totalDurationSec,
      durationSec: positiveInt(fallbackAlbum.durationSec || fallbackAlbum.duration) || totalDurationSec,
      originalReleaseDate: fallbackAlbum.originalReleaseDate || firstTrack.originalReleaseDate
    });
  } else {
    const firstRawTrack = collectedTracks.find(function (c) { return c && c.isDir !== true; });
    const releaseTypes = resolveReleaseTypes(firstRawTrack && firstRawTrack.releaseTypes);
    album = {
      id: requestedAlbumId,
      title: albumTitle,
      name: albumTitle,
      artist: firstTrack.displayAlbumArtist || firstTrack.displayArtist || "Unknown Artist",
      displayArtist: firstTrack.displayAlbumArtist || firstTrack.displayArtist || "Unknown Artist",
      songCount: tracks.length,
      worksNum: tracks.length,
      duration: totalDurationSec,
      durationSec: totalDurationSec
    };
    if (firstTrack.artistId) album.artistId = firstTrack.artistId;
    if (firstTrack.artists) album.artists = firstTrack.artists;
    if (firstTrack.albumArtists) album.albumArtists = firstTrack.albumArtists;
    if (firstTrack.coverArtId) {
      album.coverArtId = firstTrack.coverArtId;
      album.artwork = firstTrack.coverArtId;
    }
    if (firstTrack.year) album.year = firstTrack.year;
    if (firstTrack.genres) album.genres = firstTrack.genres;
    if (firstTrack.musicFolderId) album.musicFolderId = firstTrack.musicFolderId;
    if (firstTrack.originalReleaseDate) album.originalReleaseDate = firstTrack.originalReleaseDate;
    if (releaseTypes.length > 0) album.releaseTypes = releaseTypes;
  }

  return { album: album, songs: tracks };
}

function mapArtist(dto) {
  if (!dto || typeof dto !== "object") return null;
  const id = idString(dto.id);
  if (!id) return null;

  const name = nonBlankString(dto.name) || "Unknown Artist";
  const albumCount = nonNegInt(dto.albumCount, 0);
  const coverArtId = idString(dto.coverArt);
  const artistImageUrl = nonBlankString(dto.artistImageUrl);
  const isStarred = Boolean(nonBlankString(dto.starred));
  const starredAtEpochMs = parseIsoTimestampMs(dto.starred);
  const roles = Array.isArray(dto.roles)
    ? dto.roles.map(nonBlankString).filter(Boolean)
    : [];

  const out = {
    id: id,
    name: name,
    albumCount: albumCount,
    albumNum: albumCount,
    isStarred: isStarred,
    starred: isStarred
  };

  const sortName = nonBlankString(dto.sortName);
  if (sortName) out.sortName = sortName;
  if (coverArtId) {
    out.coverArtId = coverArtId;
    out.artwork = coverArtId;
  }
  if (artistImageUrl) {
    out.artistImageUrl = artistImageUrl;
    out.avatar = artistImageUrl;
  } else if (coverArtId) {
    out.avatar = coverArtId;
  }
  if (starredAtEpochMs != null) out.starredAtEpochMs = starredAtEpochMs;
  if (roles.length > 0) out.roles = roles;
  const mbid = nonBlankString(dto.musicBrainzId);
  if (mbid) out.musicBrainzId = mbid;

  return out;
}

function mapPlaylist(dto, currentUsername) {
  if (!dto || typeof dto !== "object") return null;
  const id = idString(dto.id);
  if (!id) return null;

  const name = nonBlankString(dto.name) || "Untitled Playlist";
  const comment = nonBlankString(dto.comment);
  const owner = nonBlankString(dto.owner);
  const isPublic = dto.public === true;
  const isSmart = Boolean(dto.isSmart === true || dto.smart === true || dto.smartPlaylist === true);
  const isReadOnly = Boolean(dto.readonly === true || dto.readOnly === true || dto.isReadOnly === true);
  const entries = Array.isArray(dto.entry) ? dto.entry : [];
  const songCount = nonNegInt(dto.songCount != null ? dto.songCount : entries.length, 0);
  const durationSec = nonNegInt(dto.duration, 0);
  const coverArtId = idString(dto.coverArt);
  const createdAtEpochMs = parseIsoTimestampMs(dto.created);
  const changedAtEpochMs = parseIsoTimestampMs(dto.changed);

  const out = {
    id: id,
    title: name,
    name: name,
    isPublic: isPublic,
    isPrivate: !isPublic,
    songCount: songCount,
    worksNum: songCount,
    duration: durationSec,
    durationSec: durationSec,
    isSmart: isSmart,
    isReadOnly: isReadOnly
  };

  if (comment) {
    out.description = comment;
    out.comment = comment;
  }
  if (owner) {
    out.owner = owner;
    out.artist = owner;
    out.createUserName = owner;
  }
  if (coverArtId) {
    out.coverArtId = coverArtId;
    out.coverImg = coverArtId;
    out.artwork = coverArtId;
  }
  if (createdAtEpochMs != null) out.createdAtEpochMs = createdAtEpochMs;
  if (changedAtEpochMs != null) out.changedAtEpochMs = changedAtEpochMs;

  if (currentUsername && owner) {
    const owned = owner === currentUsername;
    out.isCreated = owned;
    out.subscribed = !owned;
    out.group = owned ? "created" : "subscribed";
  }

  return out;
}

function mapGenre(dto) {
  if (!dto || typeof dto !== "object") return null;
  const name = nonBlankString(dto.value) || nonBlankString(dto.name);
  if (!name) return null;
  return {
    name: name,
    songCount: nonNegInt(dto.songCount, 0),
    albumCount: nonNegInt(dto.albumCount, 0)
  };
}

function mapMusicFolder(dto) {
  if (!dto || typeof dto !== "object") return null;
  const id = idString(dto.id);
  if (!id) return null;
  const name = nonBlankString(dto.name) || ("Folder " + id);
  return { id: id, name: name };
}

function mapShare(dto) {
  if (!dto || typeof dto !== "object") return null;
  const id = idString(dto.id);
  const url = nonBlankString(dto.url);
  if (!id || !url) return null;
  const entries = Array.isArray(dto.entry) ? dto.entry.map(mapSong).filter(Boolean) : [];
  const out = {
    id: id,
    url: url,
    visitCount: nonNegInt(dto.visitCount, 0),
    entries: entries
  };
  const description = nonBlankString(dto.description);
  const username = nonBlankString(dto.username);
  const createdAtEpochMs = parseIsoTimestampMs(dto.created);
  const expiresAtEpochMs = parseIsoTimestampMs(dto.expires);
  const lastVisitedAtEpochMs = parseIsoTimestampMs(dto.lastVisited);
  if (description) out.description = description;
  if (username) out.username = username;
  if (createdAtEpochMs != null) out.createdAtEpochMs = createdAtEpochMs;
  if (expiresAtEpochMs != null) out.expiresAtEpochMs = expiresAtEpochMs;
  if (lastVisitedAtEpochMs != null) out.lastVisitedAtEpochMs = lastVisitedAtEpochMs;
  return out;
}

function mapPlayQueue(dto, isByIndex) {
  if (!dto || typeof dto !== "object") return null;
  const rawEntries = Array.isArray(dto.entry) ? dto.entry : [];
  const entries = rawEntries.map(mapSong).filter(Boolean);

  let currentIndex = null;
  let currentSongId = null;
  if (isByIndex) {
    if (typeof dto.currentIndex === "number" && dto.currentIndex >= 0 && dto.currentIndex < entries.length) {
      currentIndex = Math.trunc(dto.currentIndex);
      currentSongId = entries[currentIndex].id;
    }
  } else {
    currentSongId = idString(dto.current);
    if (currentSongId) {
      const idx = entries.findIndex(function (s) { return s.id === currentSongId; });
      if (idx >= 0) currentIndex = idx;
    }
  }

  const changedIso = nonBlankString(dto.changed);
  const changedEpochMs = parseIsoTimestampMs(changedIso);
  const out = {
    entries: entries,
    currentIndex: currentIndex,
    currentSongId: currentSongId,
    positionMs: nonNegInt(dto.position, 0)
  };
  if (changedIso) out.changedIso = changedIso;
  if (changedEpochMs != null) out.changedEpochMs = changedEpochMs;
  const changedBy = nonBlankString(dto.changedBy);
  if (changedBy) out.changedBy = changedBy;
  return out;
}

function toDtoArray(val) {
  if (Array.isArray(val)) return val;
  if (val && typeof val === "object") return [val];
  return [];
}

function mapStarredSongIds(dto) {
  const src = dto && typeof dto === "object" ? dto : {};
  const rawSongs = toDtoArray(src.song);
  const ids = [];
  for (let i = 0; i < rawSongs.length; i++) {
    const item = rawSongs[i];
    if (!item || typeof item !== "object") continue;
    const id = idString(item.id);
    if (id) ids.push(id);
  }
  return ids;
}

function mapStarredSongs(dto) {
  const src = dto && typeof dto === "object" ? dto : {};
  const rawSongs = toDtoArray(src.song);
  const out = [];
  for (let i = 0; i < rawSongs.length; i++) {
    const mapped = exported.mapSong(rawSongs[i]);
    if (mapped) out.push(mapped);
  }
  return out;
}

function mapStarredAlbums(dto) {
  const src = dto && typeof dto === "object" ? dto : {};
  const rawAlbums = toDtoArray(src.album);
  const out = [];
  for (let i = 0; i < rawAlbums.length; i++) {
    const mapped = exported.mapAlbum(rawAlbums[i]);
    if (mapped) out.push(mapped);
  }
  return out;
}

function mapStarredArtists(dto) {
  const src = dto && typeof dto === "object" ? dto : {};
  const rawArtists = toDtoArray(src.artist);
  const out = [];
  for (let i = 0; i < rawArtists.length; i++) {
    const mapped = exported.mapArtist(rawArtists[i]);
    if (mapped) out.push(mapped);
  }
  return out;
}

function mapStarredItems(dto) {
  return {
    artists: exported.mapStarredArtists(dto),
    albums: exported.mapStarredAlbums(dto),
    songs: exported.mapStarredSongs(dto)
  };
}

const exported = {
  nonBlankString,
  httpUrlString,
  idString,
  parseIsoTimestampMs,
  toNormalizedReleaseDate,
  resolveSubsonicReleaseDate,
  detectDolbyAtmosProfile,
  resolveContentType,
  isLosslessAudio,
  isDsdAudio,
  computeIsHiRes,
  resolveAlbumCopyright,
  mapReplayGain,
  mapSong,
  mapAlbum,
  mapAlbumWithSongs,
  mapAlbumWithSongsFromDirectory,
  mapArtist,
  mapPlaylist,
  mapGenre,
  mapMusicFolder,
  mapShare,
  mapPlayQueue,
  mapStarredSongIds,
  mapStarredSongs,
  mapStarredAlbums,
  mapStarredArtists,
  mapStarredItems
};

module.exports = exported;
