"use strict";

const auth = require("./auth");
const endpoints = require("./endpoints");
const capabilities = require("./capabilities");
const http = require("./http");
const mappers = require("./mappers");

const TOKEN_USER_STORAGE_PREFIX = "navidrome_token_user_";

function readCachedTokenUsername(apiKey) {
  try {
    if (typeof env !== "undefined" && env && env.storage && typeof env.storage.get === "function") {
      const key = TOKEN_USER_STORAGE_PREFIX + auth.apiKeyCachePrefix(apiKey);
      const val = env.storage.get(key);
      if (typeof val === "string" && val.trim()) return val.trim();
    }
  } catch (_) {}
  return null;
}

function writeCachedTokenUsername(apiKey, username) {
  if (!username) return;
  try {
    if (typeof env !== "undefined" && env && env.storage && typeof env.storage.set === "function") {
      const key = TOKEN_USER_STORAGE_PREFIX + auth.apiKeyCachePrefix(apiKey);
      env.storage.set(key, String(username).trim());
    }
  } catch (_) {}
}

/**
 * Resolves the authenticated username for playlist ownership checks.
 * In `api_key` mode, calls `/rest/tokenInfo` and caches the username keyed by a non-reversible
 * SHA-256 prefix of the API key (never persisting the raw API key in `env.storage`).
 */
async function resolveCurrentUsername(pinnedEndpoint) {
  const cfg = auth.getAuthConfig();
  if (cfg.authMode === auth.AUTH_MODE_TOKEN_SALT) {
    return cfg.username;
  }
  const cached = readCachedTokenUsername(cfg.apiKey);
  if (cached) return cached;

  try {
    const res = await http.executeSubsonicRequest({
      endpoint: "tokenInfo",
      params: [],
      singleAttemptEndpoint: pinnedEndpoint || null
    });
    const rawUser = res.response && res.response.tokenInfo && res.response.tokenInfo.username;
    const resolved = typeof rawUser === "string" && rawUser.trim() ? rawUser.trim() : null;
    if (resolved) {
      writeCachedTokenUsername(cfg.apiKey, resolved);
      return resolved;
    }
  } catch (_) {}
  return cfg.username || null;
}

/**
 * Exact parity with `PlaylistWritePolicy.kt`: checks SMART, READ_ONLY, and NOT_OWNER restrictions.
 */
function checkPlaylistWriteRestriction(playlistDto, username) {
  if (!playlistDto || typeof playlistDto !== "object") return "NOT_OWNER";
  const isSmart = Boolean(
    playlistDto.isSmart === true || playlistDto.smart === true || playlistDto.smartPlaylist === true
  );
  if (isSmart) return "SMART";
  const isReadOnly = Boolean(
    playlistDto.readonly === true || playlistDto.readOnly === true || playlistDto.isReadOnly === true
  );
  if (isReadOnly) return "READ_ONLY";
  const owner = mappers.nonBlankString(playlistDto.owner);
  if (!owner || !username || owner !== username) return "NOT_OWNER";
  return null;
}

async function ensureServerTypeKnown(pinnedEndpoint) {
  let caps = await capabilities.ensureCapabilities();
  if (!caps.serverType) {
    try {
      const pingRes = await http.executeSubsonicRequest({
        endpoint: "ping",
        params: [],
        singleAttemptEndpoint: pinnedEndpoint || null
      });
      caps = capabilities.saveCapabilities(capabilities.mergePingResponse(caps, pingRes.response));
    } catch (_) {}
  }
  return caps;
}

async function setSongLiked(musicItem, liked) {
  const songId = mappers.idString(musicItem && musicItem.id);
  if (!songId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing song id for setSongLiked");
  }
  const isLiked = Boolean(liked);
  await http.executeSubsonicRequest({
    endpoint: isLiked ? "star" : "unstar",
    params: [["id", songId]]
  });
  return { ok: true, liked: isLiked };
}

function isNotFoundError(err) {
  if (!err || typeof err !== "object") return false;
  if (err.subsonicCode === http.SUBSONIC_ERR_NOT_FOUND) return true;
  if (err.subsonicCode === undefined && err.httpStatus === 404) return true;
  return false;
}

async function checkCollectionSaved(type, item) {
  const targetId = typeof item === "string" || typeof item === "number"
    ? mappers.idString(item)
    : mappers.idString(item && item.id);
  if (!targetId) return false;
  const normType = String(type || "").trim().toLowerCase();

  if (normType === "album") {
    try {
      const res = await http.executeSubsonicRequest({
        endpoint: "getAlbum",
        params: [["id", targetId]]
      });
      const dto = res.response && res.response.album;
      return Boolean(dto && mappers.nonBlankString(dto.starred));
    } catch (err) {
      if (isNotFoundError(err)) return false;
      throw err;
    }
  }

  if (normType === "artist") {
    try {
      const res = await http.executeSubsonicRequest({
        endpoint: "getArtist",
        params: [["id", targetId]]
      });
      const dto = res.response && res.response.artist;
      return Boolean(dto && mappers.nonBlankString(dto.starred));
    } catch (err) {
      if (isNotFoundError(err)) return false;
      throw err;
    }
  }

  return false;
}

async function setCollectionSaved(type, item, saved) {
  const targetId = mappers.idString(item && item.id);
  if (!targetId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing target id for setCollectionSaved");
  }
  const normType = String(type || "").trim().toLowerCase();
  const isSaved = Boolean(saved);
  let paramKey;
  if (normType === "album") {
    paramKey = "albumId";
  } else if (normType === "artist") {
    paramKey = "artistId";
  } else {
    throw auth.createPluginError("UNSUPPORTED", "Unsupported collection type: " + normType);
  }
  await http.executeSubsonicRequest({
    endpoint: isSaved ? "star" : "unstar",
    params: [[paramKey, targetId]]
  });
  return { ok: true, saved: isSaved };
}

async function setSongRating(musicItem, rating) {
  const songId = mappers.idString(musicItem && musicItem.id);
  if (!songId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing song id for setSongRating");
  }
  const num = Math.trunc(Number(rating));
  if (!isFinite(num) || num < 0 || num > 5) {
    throw auth.createPluginError("INVALID_RESPONSE", "Rating must be an integer between 0 and 5");
  }
  await http.executeSubsonicRequest({
    endpoint: "setRating",
    params: [
      ["id", songId],
      ["rating", String(num)]
    ]
  });
  return { ok: true };
}

function extractSongIdsFromItems(musicItems, explicitSongIds) {
  const ids = [];
  if (Array.isArray(explicitSongIds)) {
    for (let i = 0; i < explicitSongIds.length; i++) {
      const id = mappers.idString(explicitSongIds[i]);
      if (id) ids.push(id);
    }
  } else if (Array.isArray(musicItems)) {
    for (let i = 0; i < musicItems.length; i++) {
      const item = musicItems[i];
      const id = typeof item === "string" || typeof item === "number"
        ? mappers.idString(item)
        : mappers.idString(item && item.id);
      if (id) ids.push(id);
    }
  }
  return ids;
}

/**
 * Creates a remote playlist with Navidrome private-playlist lock parity:
 * - When `isPrivate === true`, requires a confirmed Navidrome server before sending `createPlaylist`.
 * - Sends `public=false` and any initial `songId` entries on a single pinned endpoint.
 * - Verifies returned `public` status; if privacy cannot be confirmed, deletes the newly created
 *   playlist and throws `INVALID_RESPONSE`.
 */
async function createPlaylist(options) {
  const opts = options && typeof options === "object" ? options : {};
  const title = mappers.nonBlankString(opts.title || opts.name);
  if (!title) {
    throw auth.createPluginError("INVALID_RESPONSE", "Playlist title must not be blank");
  }
  const description = mappers.nonBlankString(opts.description || opts.comment);
  const isPrivate = opts.isPrivate !== false;
  const initialSongIds = extractSongIdsFromItems(opts.initialSongs || opts.musicItems, opts.songIds);
  const pinnedEndpoint = endpoints.getCandidateEndpoints()[0];

  if (isPrivate) {
    const caps = await ensureServerTypeKnown(pinnedEndpoint);
    if (!capabilities.isNavidromeServer(caps)) {
      throw auth.createPluginError(
        "UNSUPPORTED",
        auth.safeTranslate(
          "err.privatePlaylistUnsupported",
          "Private playlist creation is only supported on Navidrome servers."
        )
      );
    }
  }

  const params = [
    ["name", title],
    ["public", isPrivate ? "false" : "true"]
  ];
  for (let i = 0; i < initialSongIds.length; i++) {
    params.push(["songId", initialSongIds[i]]);
  }

  const res = await http.executeSubsonicRequest({
    endpoint: "createPlaylist",
    params: params,
    singleAttemptEndpoint: pinnedEndpoint
  });

  const payload = res.response || {};
  const dto = payload.playlist;
  const createdId = mappers.idString(dto && dto.id);
  if (!dto || !createdId) {
    throw auth.createPluginError(
      "INVALID_RESPONSE",
      "Create response did not identify the remote playlist"
    );
  }

  if (isPrivate) {
    // Navidrome versions with `public,omitempty` omit `public: false` from JSON.
    const respType = mappers.nonBlankString(payload.type);
    const expectedServer = !respType || respType.toLowerCase() === "navidrome";
    if (dto.public === true || (dto.public == null && !expectedServer)) {
      let cleanupOk = false;
      try {
        await http.executeSubsonicRequest({
          endpoint: "deletePlaylist",
          params: [["id", createdId]],
          singleAttemptEndpoint: pinnedEndpoint
        });
        cleanupOk = true;
      } catch (_) {}
      throw auth.createPluginError(
        "INVALID_RESPONSE",
        cleanupOk
          ? auth.safeTranslate("err.playlistPrivacyUnconfirmed", "Playlist privacy could not be confirmed.") + " The remote playlist was deleted."
          : auth.safeTranslate("err.playlistPrivacyUnconfirmed", "Playlist privacy could not be confirmed.") + " The remote playlist could not be deleted."
      );
    }
  }

  if (description) {
    try {
      await http.executeSubsonicRequest({
        endpoint: "updatePlaylist",
        params: [
          ["playlistId", createdId],
          ["comment", description],
          ["public", isPrivate ? "false" : "true"]
        ],
        singleAttemptEndpoint: pinnedEndpoint
      });
      dto.comment = description;
    } catch (_) {}
  }

  const username = await resolveCurrentUsername(pinnedEndpoint);
  const mapped = mappers.mapPlaylist(dto, username);
  return { ok: true, playlist: mapped };
}

async function deletePlaylist(sheetItem) {
  const playlistId = mappers.idString(sheetItem && sheetItem.id);
  if (!playlistId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing playlist id for deletePlaylist");
  }
  const pinnedEndpoint = endpoints.getCandidateEndpoints()[0];
  await loadAndVerifyWritablePlaylist(playlistId, pinnedEndpoint);
  await http.executeSubsonicRequest({
    endpoint: "deletePlaylist",
    params: [["id", playlistId]],
    singleAttemptEndpoint: pinnedEndpoint
  });
  return { ok: true };
}

async function loadAndVerifyWritablePlaylist(playlistId, pinnedEndpoint) {
  const username = await resolveCurrentUsername(pinnedEndpoint);
  if (!username) {
    throw auth.createPluginError("AUTH_REQUIRED", "Could not verify the playlist account", {
      subsonicCode: http.SUBSONIC_ERR_NOT_AUTHORIZED
    });
  }
  const res = await http.executeSubsonicRequest({
    endpoint: "getPlaylist",
    params: [["id", playlistId]],
    singleAttemptEndpoint: pinnedEndpoint
  });
  const dto = res.response && res.response.playlist;
  if (!dto || mappers.idString(dto.id) !== playlistId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Subsonic getPlaylist did not return the requested playlist");
  }
  const restriction = checkPlaylistWriteRestriction(dto, username);
  if (restriction) {
    throw auth.createPluginError(
      "AUTH_REQUIRED",
      auth.safeTranslate("err.playlistNotWritable", "Playlist is not writable") + ": " + restriction,
      { subsonicCode: http.SUBSONIC_ERR_NOT_AUTHORIZED }
    );
  }
  return { dto: dto, username: username };
}

async function addSongsToPlaylist(sheetItem, musicItems) {
  const playlistId = mappers.idString(sheetItem && sheetItem.id);
  if (!playlistId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing playlist id for addSongsToPlaylist");
  }
  const songIds = extractSongIdsFromItems(musicItems, null);
  if (songIds.length === 0) return { ok: true };

  const pinnedEndpoint = endpoints.getCandidateEndpoints()[0];
  await loadAndVerifyWritablePlaylist(playlistId, pinnedEndpoint);

  const params = [["playlistId", playlistId]];
  for (let i = 0; i < songIds.length; i++) {
    params.push(["songIdToAdd", songIds[i]]);
  }
  await http.executeSubsonicRequest({
    endpoint: "updatePlaylist",
    params: params,
    singleAttemptEndpoint: pinnedEndpoint
  });
  return { ok: true };
}

/**
 * Removes songs from a playlist using exact descending `songIndexToRemove` indices
 * so earlier deletions never shift subsequent track positions.
 */
async function removeSongsFromPlaylist(sheetItem, musicItems, options) {
  const playlistId = mappers.idString(sheetItem && sheetItem.id);
  if (!playlistId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing playlist id for removeSongsFromPlaylist");
  }
  const opts = options && typeof options === "object" ? options : {};
  const pinnedEndpoint = endpoints.getCandidateEndpoints()[0];
  const verified = await loadAndVerifyWritablePlaylist(playlistId, pinnedEndpoint);
  const currentEntries = Array.isArray(verified.dto.entry) ? verified.dto.entry : [];

  const indexSet = Object.create(null);
  const indexes = [];

  if (Array.isArray(opts.songIndexes) && opts.songIndexes.length > 0) {
    for (let i = 0; i < opts.songIndexes.length; i++) {
      const idx = Math.trunc(Number(opts.songIndexes[i]));
      if (!isFinite(idx) || idx < 0 || idx >= currentEntries.length) {
        throw auth.createPluginError(
          "INVALID_RESPONSE",
          "Song index out of range for playlist: " + String(opts.songIndexes[i])
        );
      }
      if (!indexSet[idx]) {
        indexSet[idx] = true;
        indexes.push(idx);
      }
    }
  } else {
    const targetIds = extractSongIdsFromItems(musicItems, null);
    const consumed = Object.create(null);
    for (let t = 0; t < targetIds.length; t++) {
      const targetId = targetIds[t];
      for (let e = 0; e < currentEntries.length; e++) {
        if (consumed[e]) continue;
        if (mappers.idString(currentEntries[e] && currentEntries[e].id) === targetId) {
          consumed[e] = true;
          if (!indexSet[e]) {
            indexSet[e] = true;
            indexes.push(e);
          }
          break;
        }
      }
    }
  }

  if (indexes.length === 0) return { ok: true };

  // Sort strictly descending so removing higher indices never shifts lower ones.
  indexes.sort(function (a, b) { return b - a; });

  const params = [["playlistId", playlistId]];
  for (let i = 0; i < indexes.length; i++) {
    params.push(["songIndexToRemove", String(indexes[i])]);
  }
  await http.executeSubsonicRequest({
    endpoint: "updatePlaylist",
    params: params,
    singleAttemptEndpoint: pinnedEndpoint
  });
  return { ok: true };
}

async function updatePlaylistMetadata(sheetItem, patch) {
  const playlistId = mappers.idString(sheetItem && sheetItem.id);
  if (!playlistId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing playlist id for updatePlaylistMetadata");
  }
  const p = patch && typeof patch === "object" ? patch : {};
  const rawTitle = p.title !== undefined ? p.title : p.name;
  const name = rawTitle !== undefined && rawTitle !== null ? mappers.nonBlankString(rawTitle) : null;
  if (rawTitle !== undefined && rawTitle !== null && !name) {
    throw auth.createPluginError("INVALID_RESPONSE", "Playlist title must not be blank");
  }
  const hasDesc = p.description !== undefined || p.comment !== undefined;
  const comment = hasDesc ? String(p.description !== undefined ? p.description : p.comment) : null;
  const hasPrivate = typeof p.isPrivate === "boolean";
  const isPublic = hasPrivate ? !p.isPrivate : null;

  const changes = [];
  if (name !== null) changes.push(["name", name]);
  if (comment !== null) changes.push(["comment", comment]);
  if (isPublic !== null) changes.push(["public", isPublic ? "true" : "false"]);
  if (changes.length === 0) {
    return { ok: true, playlist: sheetItem };
  }

  const pinnedEndpoint = endpoints.getCandidateEndpoints()[0];
  const verified = await loadAndVerifyWritablePlaylist(playlistId, pinnedEndpoint);

  await http.executeSubsonicRequest({
    endpoint: "updatePlaylist",
    params: [["playlistId", playlistId]].concat(changes),
    singleAttemptEndpoint: pinnedEndpoint
  });

  const updatedDto = Object.assign({}, verified.dto);
  if (name !== null) updatedDto.name = name;
  if (comment !== null) updatedDto.comment = comment;
  if (isPublic !== null) updatedDto.public = isPublic;

  const mapped = mappers.mapPlaylist(updatedDto, verified.username);
  return { ok: true, playlist: mapped };
}

async function renamePlaylist(sheetItem, newTitle) {
  const trimmed = mappers.nonBlankString(newTitle);
  if (!trimmed) {
    throw auth.createPluginError("INVALID_RESPONSE", "New playlist title must not be blank");
  }
  return updatePlaylistMetadata(sheetItem, { title: trimmed });
}

/**
 * Atomically replaces all tracks of an existing playlist via `/rest/createPlaylist?playlistId=...`.
 * When `options.enforcePrivateLock === true`:
 * 1. Fetches current playlist first and refuses to overwrite if `existing.public === true`.
 * 2. Sends `public=false`.
 * 3. Re-verifies returned playlist `public` status; if `public === true`, forces
 *    `/rest/updatePlaylist?playlistId=...&public=false` and throws `INVALID_RESPONSE`.
 */
async function replacePlaylistTracks(sheetItem, musicItems, options) {
  const playlistId = mappers.idString(sheetItem && sheetItem.id);
  if (!playlistId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing playlist id for replacePlaylistTracks");
  }
  const opts = options && typeof options === "object" ? options : {};
  const enforcePrivateLock = opts.enforcePrivateLock === true;
  const desiredPrivate = enforcePrivateLock ? true : (typeof opts.isPrivate === "boolean" ? opts.isPrivate : true);
  const songIds = extractSongIdsFromItems(musicItems, null);
  const pinnedEndpoint = endpoints.getCandidateEndpoints()[0];

  const existingRes = await http.executeSubsonicRequest({
    endpoint: "getPlaylist",
    params: [["id", playlistId]],
    singleAttemptEndpoint: pinnedEndpoint
  });
  const existingDto = existingRes.response && existingRes.response.playlist;
  if (!existingDto) {
    throw auth.createPluginError("INVALID_RESPONSE", "Subsonic getPlaylist response missing 'playlist' payload");
  }

  if (enforcePrivateLock && existingDto.public === true) {
    throw auth.createPluginError(
      "INVALID_RESPONSE",
      auth.safeTranslate("err.playlistOverwritePublic", "Refusing to overwrite a public playlist.")
    );
  }

  const username = await resolveCurrentUsername(pinnedEndpoint);
  if (username) {
    const restriction = checkPlaylistWriteRestriction(existingDto, username);
    if (restriction) {
      throw auth.createPluginError(
        "AUTH_REQUIRED",
        auth.safeTranslate("err.playlistNotWritable", "Playlist is not writable") + ": " + restriction,
        { subsonicCode: http.SUBSONIC_ERR_NOT_AUTHORIZED }
      );
    }
  }

  const params = [["playlistId", playlistId]];
  const nextName = mappers.nonBlankString(opts.name);
  if (nextName) params.push(["name", nextName]);
  params.push(["public", desiredPrivate ? "false" : "true"]);
  for (let i = 0; i < songIds.length; i++) {
    params.push(["songId", songIds[i]]);
  }

  const replaceRes = await http.executeSubsonicRequest({
    endpoint: "createPlaylist",
    params: params,
    singleAttemptEndpoint: pinnedEndpoint
  });

  let resultDto = replaceRes.response && replaceRes.response.playlist;
  if (!resultDto) {
    const refetchRes = await http.executeSubsonicRequest({
      endpoint: "getPlaylist",
      params: [["id", playlistId]],
      singleAttemptEndpoint: pinnedEndpoint
    });
    resultDto = refetchRes.response && refetchRes.response.playlist;
  }
  if (!resultDto) {
    throw auth.createPluginError("INVALID_RESPONSE", "Subsonic getPlaylist response missing 'playlist' payload");
  }

  const resolvedId = mappers.idString(resultDto.id) || playlistId;
  if ((enforcePrivateLock || desiredPrivate) && resultDto.public === true) {
    let relockOk = false;
    try {
      await http.executeSubsonicRequest({
        endpoint: "updatePlaylist",
        params: [
          ["playlistId", resolvedId],
          ["public", "false"]
        ],
        singleAttemptEndpoint: pinnedEndpoint
      });
      relockOk = true;
    } catch (_) {}
    throw auth.createPluginError(
      "INVALID_RESPONSE",
      relockOk
        ? "Overwritten playlist became public. Privacy was forced back to private."
        : "Overwritten playlist became public and could not be forced back to private."
    );
  }

  const mappedPlaylist = mappers.mapPlaylist(resultDto, username);
  const mappedSongs = Array.isArray(resultDto.entry)
    ? resultDto.entry.map(mappers.mapSong).filter(Boolean)
    : [];
  return {
    ok: true,
    sheetItem: mappedPlaylist,
    musicList: mappedSongs
  };
}

/**
 * Single-attempt scrobble submission with zero mid-request failover so a lost response
 * never causes duplicate scrobbles. Updates route health for subsequent calls.
 */
async function scrobble(request) {
  const req = request && typeof request === "object" ? request : {};
  const rawItems = Array.isArray(req.items) ? req.items : [];
  if (rawItems.length === 0) {
    throw auth.createPluginError("INVALID_RESPONSE", "Scrobble request items must not be empty");
  }

  const songIds = [];
  const times = [];
  for (let i = 0; i < rawItems.length; i++) {
    const item = rawItems[i];
    const songObj = item && item.song ? item.song : item;
    const songId = mappers.idString(songObj && songObj.id);
    if (!songId) {
      throw auth.createPluginError("INVALID_RESPONSE", "Scrobble item missing song id");
    }
    songIds.push(songId);
    if (item && typeof item.playedAtEpochMs === "number" && isFinite(item.playedAtEpochMs) && item.playedAtEpochMs > 0) {
      times.push(String(Math.trunc(item.playedAtEpochMs)));
    }
  }

  const params = [];
  for (let i = 0; i < songIds.length; i++) {
    params.push(["id", songIds[i]]);
  }
  // OpenSubsonic requires `time` count to either be 0 or match `id` count 1-for-1.
  if (times.length === songIds.length) {
    for (let i = 0; i < times.length; i++) {
      params.push(["time", times[i]]);
    }
  }
  const submission = req.submission !== false;
  params.push(["submission", submission ? "true" : "false"]);

  const pinnedEndpoint = endpoints.getCandidateEndpoints()[0];
  await http.executeSubsonicRequest({
    endpoint: "scrobble",
    params: params,
    singleAttemptEndpoint: pinnedEndpoint,
    allowFailover: false,
    followRedirects: false
  });
  return { ok: true };
}

module.exports = {
  readCachedTokenUsername,
  resolveCurrentUsername,
  checkPlaylistWriteRestriction,
  setSongLiked,
  checkCollectionSaved,
  setCollectionSaved,
  setSongRating,
  createPlaylist,
  deletePlaylist,
  addSongsToPlaylist,
  removeSongsFromPlaylist,
  renamePlaylist,
  updatePlaylistMetadata,
  replacePlaylistTracks,
  scrobble
};
