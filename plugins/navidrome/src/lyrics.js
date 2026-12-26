"use strict";

const auth = require("./auth");
const capabilities = require("./capabilities");
const http = require("./http");
const mappers = require("./mappers");

const NAVIDROME_BG_AGENT_PREFIX = "__nd_bg__|";
const WHITESPACE_GAP_REGEX = /[\s\u00A0\u1680\u2000-\u200A\u202F\u205F\u3000]/;

function nonNegLong(val) {
  if (typeof val !== "number" || !isFinite(val)) return null;
  return Math.max(0, Math.trunc(val));
}

function finiteInt(val) {
  if (typeof val !== "number" || !isFinite(val)) return null;
  return Math.trunc(val);
}

function buildAgentRoleMap(agents) {
  const map = Object.create(null);
  if (!Array.isArray(agents) || agents.length === 0) return map;
  let genericPersonIndex = 0;
  for (let i = 0; i < agents.length; i++) {
    const agent = agents[i];
    if (!agent || typeof agent !== "object") continue;
    const id = mappers.nonBlankString(agent.id);
    if (!id) continue;
    const rawRole = mappers.nonBlankString(agent.role);
    const normRole = rawRole ? rawRole.toLowerCase() : "";
    const lowerId = id.toLowerCase();
    let mappedRole;
    if (normRole === "person" || normRole === "other" || !normRole) {
      if (lowerId.startsWith(NAVIDROME_BG_AGENT_PREFIX)) {
        mappedRole = "bg";
      } else if (lowerId === "v2") {
        mappedRole = "secondary";
      } else if (lowerId === "v1") {
        mappedRole = "main";
      } else if (genericPersonIndex >= 1) {
        mappedRole = "secondary";
      } else {
        mappedRole = "main";
      }
      if (!lowerId.startsWith(NAVIDROME_BG_AGENT_PREFIX)) {
        genericPersonIndex++;
      }
    } else {
      mappedRole = rawRole;
    }
    map[id] = mappedRole;
  }
  return map;
}

function voiceSortPriority(resolvedAgent) {
  const norm = String(resolvedAgent || "").trim().toLowerCase();
  if (norm === "x-bg" || norm === "bg" || norm === "background" || norm.startsWith(NAVIDROME_BG_AGENT_PREFIX)) {
    return 2;
  }
  if (norm === "v2" || norm === "secondary" || norm === "duet" || norm === "voice" || norm === "group" || norm === "chorus") {
    return 1;
  }
  return 0;
}

function resolveCueLineAgent(cueLine, fallbackLineAgent, agentRoleById) {
  const explicitRole = mappers.nonBlankString(cueLine.role);
  const rawAgentId = mappers.nonBlankString(cueLine.agentId) || mappers.nonBlankString(cueLine.agent);
  if (rawAgentId && Object.prototype.hasOwnProperty.call(agentRoleById, rawAgentId)) {
    return agentRoleById[rawAgentId];
  }
  if (rawAgentId && rawAgentId.toLowerCase().startsWith(NAVIDROME_BG_AGENT_PREFIX)) {
    return "bg";
  }
  return explicitRole || rawAgentId || fallbackLineAgent || null;
}

function detectExclusiveByteEnd(cues, lineBuf) {
  if (!lineBuf || lineBuf.length === 0) return false;
  for (let i = 0; i < cues.length; i++) {
    const cue = cues[i];
    if (!cue || typeof cue !== "object") continue;
    const s = finiteInt(cue.byteStart);
    const e = finiteInt(cue.byteEnd);
    if (s === null || e === null) continue;
    const explicit = (typeof cue.value === "string" && cue.value.length > 0)
      ? cue.value
      : ((typeof cue.text === "string" && cue.text.length > 0) ? cue.text : null);
    if (explicit !== null) {
      const len = Buffer.byteLength(explicit, "utf8");
      if (e - s === len) return true;
      if (e - s + 1 === len) return false;
    }
    if (e === lineBuf.length && e > s) return true;
    if (s === e) return false;
  }
  for (let i = 0; i < cues.length - 1; i++) {
    const curStart = finiteInt(cues[i] && cues[i].byteStart);
    const curEnd = finiteInt(cues[i] && cues[i].byteEnd);
    const nextStart = finiteInt(cues[i + 1] && cues[i + 1].byteStart);
    if (curStart === null || curEnd === null || nextStart === null) continue;
    if (curEnd > curStart && curEnd === nextStart) return true;
  }
  return false;
}

function sliceCueTextFromBytes(lineBuf, cue, usesExclusiveByteEnd) {
  if (!lineBuf || lineBuf.length === 0 || !cue) return null;
  const byteStart = finiteInt(cue.byteStart);
  const byteEnd = finiteInt(cue.byteEnd);
  if (byteStart === null || byteEnd === null) return null;
  if (byteStart < 0 || byteStart >= lineBuf.length || byteEnd < byteStart) return null;

  let exclusiveEnd;
  if (usesExclusiveByteEnd) {
    exclusiveEnd = Math.min(lineBuf.length, Math.max(byteStart, byteEnd));
  } else {
    let candidate = Math.min(lineBuf.length, byteEnd + 1);
    // Advance past UTF-8 continuation bytes so multi-byte characters are never split.
    while (candidate < lineBuf.length && (lineBuf[candidate] & 0xC0) === 0x80) {
      candidate++;
    }
    exclusiveEnd = Math.min(lineBuf.length, Math.max(byteStart, candidate));
  }
  if (exclusiveEnd <= byteStart) return null;
  return lineBuf.toString("utf8", byteStart, exclusiveEnd);
}

function hasWhitespaceGap(lineBuf, currentCue, currentText, nextCue, usesExclusiveByteEnd) {
  const byteStart = finiteInt(currentCue && currentCue.byteStart);
  const byteEnd = finiteInt(currentCue && currentCue.byteEnd);
  const nextByteStart = finiteInt(nextCue && nextCue.byteStart);
  if (byteStart === null || byteEnd === null || nextByteStart === null) return false;
  if (byteStart < 0 || byteEnd < byteStart || nextByteStart <= byteStart) return false;

  const textByteLen = Buffer.byteLength(currentText, "utf8");
  let gapStart;
  if (usesExclusiveByteEnd && byteEnd - byteStart === textByteLen) {
    gapStart = byteEnd;
  } else if (!usesExclusiveByteEnd && byteEnd - byteStart + 1 === textByteLen) {
    gapStart = byteEnd + 1;
  } else if (byteEnd - byteStart === textByteLen) {
    gapStart = byteEnd;
  } else if (byteEnd - byteStart + 1 === textByteLen) {
    gapStart = byteEnd + 1;
  } else {
    return false;
  }
  if (gapStart >= nextByteStart || gapStart < 0 || nextByteStart > lineBuf.length) return false;
  const gap = lineBuf.toString("utf8", gapStart, nextByteStart);
  return WHITESPACE_GAP_REGEX.test(gap);
}

function toCueWords(cues, referenceText) {
  if (!Array.isArray(cues) || cues.length === 0) return [];
  const lineBuf = typeof referenceText === "string" ? Buffer.from(referenceText, "utf8") : null;
  const usesExclusiveByteEnd = detectExclusiveByteEnd(cues, lineBuf);
  const nonEmpty = [];

  for (let i = 0; i < cues.length; i++) {
    const cue = cues[i];
    if (!cue || typeof cue !== "object") continue;
    const explicitText = (typeof cue.value === "string" && cue.value.length > 0)
      ? cue.value
      : ((typeof cue.text === "string" && cue.text.length > 0) ? cue.text : null);
    const text = explicitText !== null
      ? explicitText
      : sliceCueTextFromBytes(lineBuf, cue, usesExclusiveByteEnd);
    if (!text) continue;
    nonEmpty.push({ cue: cue, text: text });
  }
  if (nonEmpty.length === 0) return [];

  const result = [];
  for (let i = 0; i < nonEmpty.length; i++) {
    const cur = nonEmpty[i];
    const next = i + 1 < nonEmpty.length ? nonEmpty[i + 1] : null;
    const rawText = cur.text;
    let finalText = rawText;
    if (
      lineBuf &&
      next &&
      !rawText.endsWith(" ") &&
      !rawText.endsWith("\t") &&
      !next.text.startsWith(" ") &&
      !next.text.startsWith("\t") &&
      hasWhitespaceGap(lineBuf, cur.cue, rawText, next.cue, usesExclusiveByteEnd)
    ) {
      finalText = rawText + " ";
    }
    const startMs = nonNegLong(cur.cue.start);
    const rawEndMs = nonNegLong(cur.cue.end);
    const endMs = rawEndMs === null
      ? null
      : (startMs !== null && rawEndMs < startMs ? startMs : rawEndMs);
    result.push({
      text: finalText,
      startMs: startMs,
      endMs: endMs
    });
  }
  return result;
}

function toCueLyricLines(baseLine, cueLines, agentRoleById) {
  const baseLineAgent = mappers.nonBlankString(baseLine && baseLine.agent) ||
    mappers.nonBlankString(baseLine && baseLine.role);
  const resolved = [];
  const seenAgentKeys = Object.create(null);

  for (let i = 0; i < cueLines.length; i++) {
    const cueLine = cueLines[i];
    if (!cueLine || typeof cueLine !== "object") continue;
    const referenceText = typeof cueLine.value === "string"
      ? cueLine.value
      : (baseLine && typeof baseLine.value === "string" ? baseLine.value : null);
    const words = toCueWords(cueLine.cue, referenceText);
    const hasNonBlankWord = words.some(function (w) { return w.text.trim().length > 0; });
    if (!hasNonBlankWord) continue;

    const rawAgentKey =
      mappers.nonBlankString(cueLine.agentId) ||
      mappers.nonBlankString(cueLine.agent) ||
      mappers.nonBlankString(cueLine.role) ||
      "__null__";
    if (seenAgentKeys[rawAgentKey]) continue;
    seenAgentKeys[rawAgentKey] = true;

    const resolvedAgent = resolveCueLineAgent(cueLine, baseLineAgent, agentRoleById);
    const joinedWords = words.map(function (w) { return w.text; }).join("");
    const lineText =
      (typeof cueLine.value === "string" && cueLine.value.trim().length > 0 ? cueLine.value : null) ||
      (joinedWords.trim().length > 0 ? joinedWords : null) ||
      (baseLine && typeof baseLine.value === "string" ? baseLine.value : "");

    const startMs =
      nonNegLong(cueLine.start) !== null
        ? nonNegLong(cueLine.start)
        : (words[0].startMs !== null ? words[0].startMs : nonNegLong(baseLine && baseLine.start));
    const lastWordEnd = words[words.length - 1].endMs;
    const rawEndMs =
      nonNegLong(cueLine.end) !== null
        ? nonNegLong(cueLine.end)
        : (lastWordEnd !== null ? lastWordEnd : nonNegLong(baseLine && baseLine.end));
    const endMs = rawEndMs === null
      ? (startMs !== null ? startMs : 0)
      : (startMs !== null && rawEndMs < startMs ? startMs : rawEndMs);
    const safeStartMs = startMs !== null ? startMs : 0;

    const mappedWords = words.map(function (w) {
      const ws = w.startMs !== null ? w.startMs : safeStartMs;
      const we = w.endMs !== null ? Math.max(ws, w.endMs) : ws;
      return { startMs: ws, endMs: we, text: w.text };
    });

    const lineObj = {
      startMs: safeStartMs,
      endMs: Math.max(safeStartMs, endMs),
      text: lineText,
      words: mappedWords
    };
    if (resolvedAgent) lineObj.voiceAgent = resolvedAgent;

    resolved.push({
      sortPriority: voiceSortPriority(resolvedAgent),
      order: i,
      line: lineObj
    });
  }

  if (resolved.length <= 1) {
    return resolved.map(function (r) { return r.line; });
  }
  resolved.sort(function (a, b) {
    return a.sortPriority !== b.sortPriority ? a.sortPriority - b.sortPriority : a.order - b.order;
  });
  return resolved.map(function (r) { return r.line; });
}

function toStructuredLyricWord(dto, fallbackStartMs) {
  if (!dto || typeof dto !== "object") return null;
  const text = typeof dto.value === "string" ? dto.value : (typeof dto.text === "string" ? dto.text : null);
  if (!text) return null;
  const startMs = nonNegLong(dto.start);
  const safeStart = startMs !== null ? startMs : (fallbackStartMs || 0);
  const rawEnd = nonNegLong(dto.end);
  const safeEnd = rawEnd !== null ? Math.max(safeStart, rawEnd) : safeStart;
  return { startMs: safeStart, endMs: safeEnd, text: text };
}

function toStructuredLyricLine(dto, agentRoleById) {
  if (!dto || typeof dto !== "object") return null;
  const rawSegments = Array.isArray(dto.words) && dto.words.length > 0
    ? dto.words
    : (Array.isArray(dto.syllables) ? dto.syllables : []);
  const lineStart = nonNegLong(dto.start);
  const words = [];
  for (let i = 0; i < rawSegments.length; i++) {
    const w = toStructuredLyricWord(rawSegments[i], lineStart);
    if (w) words.push(w);
  }
  const lineText = typeof dto.value === "string"
    ? dto.value
    : (words.length > 0 ? words.map(function (w) { return w.text; }).join("") : null);
  const startMs = lineStart !== null ? lineStart : (words.length > 0 ? words[0].startMs : null);
  const rawEndMs = nonNegLong(dto.end) !== null
    ? nonNegLong(dto.end)
    : (words.length > 0 ? words[words.length - 1].endMs : null);
  const rawAgent = mappers.nonBlankString(dto.agent);
  const agent = (rawAgent && Object.prototype.hasOwnProperty.call(agentRoleById, rawAgent)
    ? agentRoleById[rawAgent]
    : rawAgent) || mappers.nonBlankString(dto.role);

  if (lineText === null && startMs === null && words.length === 0) return null;
  const safeStart = startMs !== null ? startMs : 0;
  const safeEnd = rawEndMs !== null ? Math.max(safeStart, rawEndMs) : safeStart;
  const out = {
    startMs: safeStart,
    endMs: safeEnd,
    text: lineText || ""
  };
  if (agent) out.voiceAgent = agent;
  if (words.length > 0) out.words = words;
  return out;
}

function mapStructuredTrack(dto) {
  if (!dto || typeof dto !== "object") return null;
  const agentRoleById = buildAgentRoleMap(dto.agents);
  const rawLines = Array.isArray(dto.line) ? dto.line : [];
  const rawCueLines = Array.isArray(dto.cueLine) ? dto.cueLine : [];

  const cueLinesByIndex = Object.create(null);
  const unindexedCueLines = [];
  for (let i = 0; i < rawCueLines.length; i++) {
    const cl = rawCueLines[i];
    if (!cl || typeof cl !== "object") continue;
    const idx = finiteInt(cl.index);
    if (idx !== null && idx >= 0 && idx < rawLines.length) {
      if (!cueLinesByIndex[idx]) cueLinesByIndex[idx] = [];
      cueLinesByIndex[idx].push(cl);
    } else if (idx === null) {
      unindexedCueLines.push(cl);
    }
  }

  const lines = [];
  for (let i = 0; i < rawLines.length; i++) {
    const lineDto = rawLines[i];
    const matched = cueLinesByIndex[i];
    if (matched && matched.length > 0) {
      const mappedCue = toCueLyricLines(lineDto, matched, agentRoleById);
      if (mappedCue.length > 0) {
        for (let k = 0; k < mappedCue.length; k++) lines.push(mappedCue[k]);
        continue;
      }
    }
    const plainLine = toStructuredLyricLine(lineDto, agentRoleById);
    if (plainLine) lines.push(plainLine);
  }

  if (unindexedCueLines.length > 0) {
    for (let i = 0; i < unindexedCueLines.length; i++) {
      const cl = unindexedCueLines[i];
      const base = {
        start: cl.start,
        end: cl.end,
        value: cl.value,
        agent: cl.agentId || cl.agent,
        role: cl.role
      };
      const mapped = toCueLyricLines(base, [cl], agentRoleById);
      for (let k = 0; k < mapped.length; k++) lines.push(mapped[k]);
    }
  } else if (lines.length === 0 && rawLines.length === 0 && rawCueLines.length > 0) {
    const groups = Object.create(null);
    const groupOrder = [];
    for (let i = 0; i < rawCueLines.length; i++) {
      const cl = rawCueLines[i];
      if (!cl || typeof cl !== "object") continue;
      const key = String(cl.index != null ? cl.index : ("_" + i));
      if (!groups[key]) {
        groups[key] = [];
        groupOrder.push(key);
      }
      groups[key].push(cl);
    }
    for (let g = 0; g < groupOrder.length; g++) {
      const group = groups[groupOrder[g]];
      const first = group[0];
      const base = {
        start: first.start,
        end: first.end,
        value: first.value,
        agent: first.agentId || first.agent,
        role: first.role
      };
      const mapped = toCueLyricLines(base, group, agentRoleById);
      for (let k = 0; k < mapped.length; k++) lines.push(mapped[k]);
    }
  }

  if (lines.length === 0) return null;

  const track = {
    synced: Boolean(dto.synced),
    offsetMs: typeof dto.offset === "number" && isFinite(dto.offset) ? Math.trunc(dto.offset) : 0,
    lines: lines
  };
  const lang = mappers.nonBlankString(dto.lang);
  const kind = mappers.nonBlankString(dto.kind);
  const displayTitle = mappers.nonBlankString(dto.displayTitle);
  const displayArtist = mappers.nonBlankString(dto.displayArtist);
  if (lang) track.lang = lang;
  if (kind) track.kind = kind;
  if (displayTitle) track.displayTitle = displayTitle;
  if (displayArtist) track.displayArtist = displayArtist;
  return track;
}

function mapStructuredLyricsList(lyricsListDto) {
  if (!lyricsListDto || !Array.isArray(lyricsListDto.structuredLyrics)) return [];
  const out = [];
  for (let i = 0; i < lyricsListDto.structuredLyrics.length; i++) {
    const mapped = mapStructuredTrack(lyricsListDto.structuredLyrics[i]);
    if (mapped) out.push(mapped);
  }
  return out;
}

/**
 * Exact parity with `DefaultSubsonicApiClient.isEnhancedLyricsParamUnsupported`:
 * retries without `enhanced=true` ONLY on parameter/protocol incompatibility,
 * NEVER on 5xx, network, rate-limit, or auth failures.
 */
function isEnhancedLyricsParamUnsupported(err) {
  if (!err || typeof err !== "object") return false;
  if (err.retryAfterMs != null) return false;
  if (err.code === "AUTH_EXPIRED" || err.code === "AUTH_REQUIRED") return false;

  if (err.isHttpStatusError) {
    return err.httpStatus === 400 || err.httpStatus === 422 || err.httpStatus === 501;
  }
  if (typeof err.subsonicCode === "number") {
    const httpOk =
      err.httpStatus == null ||
      err.httpStatus === 400 ||
      err.httpStatus === 422 ||
      err.httpStatus === 501;
    const codeOk =
      err.subsonicCode === http.SUBSONIC_ERR_GENERIC ||
      err.subsonicCode === http.SUBSONIC_ERR_MISSING_PARAMETER ||
      err.subsonicCode === http.SUBSONIC_ERR_INCOMPATIBLE_CLIENT ||
      err.subsonicCode === http.SUBSONIC_ERR_INCOMPATIBLE_SERVER;
    return httpOk && codeOk;
  }
  return false;
}

function isLegacyLyricsFallbackAllowed(err) {
  if (!err || typeof err !== "object") return false;
  if (err.retryAfterMs != null) return false;
  if (err.code === "AUTH_EXPIRED" || err.code === "AUTH_REQUIRED" || err.code === "SETUP_REQUIRED") {
    return false;
  }
  if (err.isHttpStatusError) {
    return err.httpStatus === 404 || err.httpStatus === 501;
  }
  if (typeof err.subsonicCode === "number") {
    return (
      err.subsonicCode === http.SUBSONIC_ERR_GENERIC ||
      err.subsonicCode === http.SUBSONIC_ERR_MISSING_PARAMETER ||
      err.subsonicCode === http.SUBSONIC_ERR_INCOMPATIBLE_CLIENT ||
      err.subsonicCode === http.SUBSONIC_ERR_INCOMPATIBLE_SERVER ||
      err.subsonicCode === http.SUBSONIC_ERR_NOT_FOUND
    );
  }
  return false;
}

function pickPrimaryTrack(tracks) {
  if (!Array.isArray(tracks) || tracks.length === 0) return null;
  let best = tracks[0];
  let bestScore = -1;
  for (let i = 0; i < tracks.length; i++) {
    const t = tracks[i];
    const kind = String(t.kind || "").toLowerCase();
    const isPrimaryKind = !kind || kind === "lyrics";
    const hasWords = t.lines.some(function (l) { return Array.isArray(l.words) && l.words.length > 0; });
    const score = (isPrimaryKind ? 1000 : 0) + (hasWords ? 200 : 0) + (t.synced ? 100 : 0) + Math.min(t.lines.length, 99);
    if (score > bestScore) {
      bestScore = score;
      best = t;
    }
  }
  return best;
}

async function getLyric(musicItem) {
  const songId = mappers.idString(musicItem && musicItem.id);
  let tracks = [];

  if (songId) {
    let caps = capabilities.getCachedCapabilities();
    if (Number(caps.songLyrics) < 2 && !capabilities.isCacheFresh(caps)) {
      caps = await capabilities.ensureCapabilities();
    }
    const requestEnhanced = Number(caps.songLyrics) >= 2;
    const params = [["id", songId]];
    if (requestEnhanced) {
      params.push(["enhanced", "true"]);
    }

    try {
      let res;
      try {
        res = await http.executeSubsonicRequest({
          endpoint: "getLyricsBySongId",
          params: params
        });
      } catch (err) {
        if (!requestEnhanced || !isEnhancedLyricsParamUnsupported(err)) {
          throw err;
        }
        res = await http.executeSubsonicRequest({
          endpoint: "getLyricsBySongId",
          params: [["id", songId]]
        });
      }
      tracks = mapStructuredLyricsList(res.response && res.response.lyricsList);
    } catch (err) {
      if (!isLegacyLyricsFallbackAllowed(err)) {
        throw err;
      }
      tracks = [];
    }
  }

  if (tracks.length > 0) {
    const primary = pickPrimaryTrack(tracks);
    // Each structured track carries its own offsetMs; top-level offsetMs stays 0 so host normalization never double-applies it.
    const out = {
      structuredTracks: tracks,
      offsetMs: 0
    };
    if (primary && primary.lang) out.lang = primary.lang;
    if (primary && primary.synced && primary.lines.length > 0) {
      out.lines = primary.lines;
    }
    return out;
  }

  // Fallback to legacy `/rest/getLyrics?artist=...&title=...`
  const artist = mappers.nonBlankString(musicItem && (musicItem.displayArtist || musicItem.artist));
  const title = mappers.nonBlankString(musicItem && (musicItem.title || musicItem.name));
  if (!artist && !title) return null;

  const legacyParams = [];
  if (artist) legacyParams.push(["artist", artist]);
  if (title) legacyParams.push(["title", title]);

  let legacyRes;
  try {
    legacyRes = await http.executeSubsonicRequest({
      endpoint: "getLyrics",
      params: legacyParams
    });
  } catch (err) {
    if (
      (err && err.subsonicCode === http.SUBSONIC_ERR_NOT_FOUND) ||
      (err && err.isHttpStatusError && err.httpStatus === 404)
    ) {
      return null;
    }
    throw err;
  }
  const legacyText = mappers.nonBlankString(
    legacyRes.response && legacyRes.response.lyrics && legacyRes.response.lyrics.value
  );
  if (!legacyText) return null;
  return { rawLrc: legacyText };
}

module.exports = {
  buildAgentRoleMap,
  detectExclusiveByteEnd,
  sliceCueTextFromBytes,
  toCueWords,
  mapStructuredTrack,
  mapStructuredLyricsList,
  isEnhancedLyricsParamUnsupported,
  getLyric
};
