"use strict";

const auth = require("./auth");
const endpoints = require("./endpoints");
const capabilities = require("./capabilities");
const http = require("./http");
const mappers = require("./mappers");

function mimeForTranscodeFormat(format) {
  const fmt = String(format || "").trim().toLowerCase();
  if (fmt === "mp3") return "audio/mpeg";
  if (fmt === "opus") return "audio/opus";
  if (fmt === "aac") return "audio/mp4a-latm";
  if (fmt === "flac") return "audio/flac";
  if (fmt === "ogg") return "audio/ogg";
  return undefined;
}

function qualityTierForTranscode(format, maxBitRateKbps) {
  const fmt = String(format || "raw").trim().toLowerCase();
  const br = Number(maxBitRateKbps) || 0;
  if (fmt === "raw" && br <= 0) return "lossless";
  if (fmt === "flac") return "lossless";
  if (br >= 256) return "high";
  if (br >= 160) return "standard";
  return "low";
}

function pickCompatibleTranscodeProfile(excludeCodecs) {
  const excluded = Object.create(null);
  if (Array.isArray(excludeCodecs)) {
    for (let i = 0; i < excludeCodecs.length; i++) {
      const m = String(excludeCodecs[i] || "").split(";")[0].trim().toLowerCase();
      if (m) excluded[m] = true;
    }
  }
  if (!excluded["audio/mpeg"]) {
    return { isOriginal: false, format: "mp3", maxBitRateKbps: 320 };
  }
  if (!excluded["audio/opus"]) {
    return { isOriginal: false, format: "opus", maxBitRateKbps: 256 };
  }
  return { isOriginal: false, format: "aac", maxBitRateKbps: 320 };
}

function isTrackMimeExcluded(musicItem, excludeCodecs) {
  if (!Array.isArray(excludeCodecs) || excludeCodecs.length === 0) return false;
  const rawMime = mappers.nonBlankString(musicItem && (musicItem.mimeType || musicItem.contentType));
  if (!rawMime) return false;
  const baseMime = rawMime.split(";")[0].trim().toLowerCase();
  if (!baseMime) return false;
  for (let i = 0; i < excludeCodecs.length; i++) {
    const ex = String(excludeCodecs[i] || "").split(";")[0].trim().toLowerCase();
    if (ex && ex === baseMime) return true;
  }
  return false;
}

function resolveRequestedProfile(musicItem, quality, options) {
  const opts = options && typeof options === "object" ? options : {};
  const explicit = opts.transcodeProfile && typeof opts.transcodeProfile === "object"
    ? opts.transcodeProfile
    : null;

  if (explicit) {
    const fmt = String(explicit.format || "raw").trim().toLowerCase() || "raw";
    const maxBitRate = Math.max(0, Math.floor(Number(explicit.maxBitRateKbps) || 0));
    const isOriginal = Boolean(explicit.isOriginalStream) || (fmt === "raw" && maxBitRate <= 0);
    return {
      isOriginal: isOriginal,
      format: isOriginal ? "raw" : fmt,
      maxBitRateKbps: isOriginal ? 0 : maxBitRate
    };
  }

  const tier = String(opts.qualityTier || opts.maxTier || quality || "lossless").trim().toLowerCase();
  let profile;
  if (tier === "hires" || tier === "lossless" || tier === "super" || tier === "raw") {
    profile = { isOriginal: true, format: "raw", maxBitRateKbps: 0 };
  } else if (tier === "high") {
    profile = { isOriginal: false, format: "mp3", maxBitRateKbps: 320 };
  } else if (tier === "standard") {
    profile = { isOriginal: false, format: "mp3", maxBitRateKbps: 192 };
  } else if (tier === "low") {
    profile = { isOriginal: false, format: "mp3", maxBitRateKbps: 128 };
  } else {
    profile = { isOriginal: true, format: "raw", maxBitRateKbps: 0 };
  }

  if (
    profile.isOriginal &&
    (opts.preferCompatibleAudio === true || isTrackMimeExcluded(musicItem, opts.excludeCodecs))
  ) {
    return pickCompatibleTranscodeProfile(opts.excludeCodecs);
  }
  return profile;
}

function buildStreamCandidateUrl(ep, endpointName, authConfig, streamParams) {
  const baseUrl = endpoints.buildEndpointUrl(ep.normalizedUrl, endpointName, ep.allowInsecureHttp);
  // Fresh salt per candidate URL so fallback attempts never reuse stale tokens.
  const allParams = auth.buildAuthenticatedParams(authConfig).concat(streamParams);
  return baseUrl + "?" + http.encodeParams(allParams);
}

async function getMediaSource(musicItem, quality, options) {
  const songId = mappers.idString(musicItem && musicItem.id);
  if (!songId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing song id for getMediaSource");
  }

  const opts = options && typeof options === "object" ? options : {};
  const purpose = String(opts.purpose || "play").trim().toLowerCase();
  const profile = resolveRequestedProfile(musicItem, quality, opts);
  const authConfig = auth.getAuthConfig();
  const candidateEndpoints = endpoints.getCandidateEndpoints();
  let caps = capabilities.getCachedCapabilities();
  if (Number(caps.transcodeOffset) < 1 && !capabilities.isCacheFresh(caps)) {
    caps = await capabilities.ensureCapabilities();
  }

  const useDownloadEndpoint = purpose === "download" && profile.isOriginal;
  const endpointName = useDownloadEndpoint ? "download" : "stream";
  const streamParams = [["id", songId]];

  if (!useDownloadEndpoint) {
    if (profile.isOriginal) {
      streamParams.push(["format", "raw"]);
      streamParams.push(["maxBitRate", "0"]);
    } else {
      streamParams.push(["format", profile.format]);
      if (profile.maxBitRateKbps > 0) {
        streamParams.push(["maxBitRate", String(profile.maxBitRateKbps)]);
      }
      if (opts.estimateContentLength === true) {
        streamParams.push(["estimateContentLength", "true"]);
      }
      if (typeof opts.timeOffsetSec === "number" && isFinite(opts.timeOffsetSec) && opts.timeOffsetSec > 0) {
        streamParams.push(["timeOffset", String(Math.floor(opts.timeOffsetSec))]);
      }
    }
  }

  const builtCandidates = candidateEndpoints.map(function (ep) {
    return {
      url: buildStreamCandidateUrl(ep, endpointName, authConfig, streamParams),
      endpointId: ep.id,
      headers: {}
    };
  });

  const primary = builtCandidates[0];
  const fallbackCandidates = builtCandidates.slice(1);
  const isHiRes = Boolean(musicItem && musicItem.isHiRes);
  const effectiveQuality = profile.isOriginal
    ? (isHiRes ? "hires" : "lossless")
    : qualityTierForTranscode(profile.format, profile.maxBitRateKbps);

  const result = {
    url: primary.url,
    endpointId: primary.endpointId,
    headers: {},
    streamFormat: "progressive",
    quality: effectiveQuality,
    cacheControl: "no-store",
    audioByteCachePolicy: "allow",
    allowDownload: true,
    allowPreload: true,
    supportsTranscodeOffsetSeek: Number(caps.transcodeOffset) >= 1,
    fallbackCandidates: fallbackCandidates
  };

  if (profile.isOriginal) {
    const mime = mappers.nonBlankString(musicItem && (musicItem.mimeType || musicItem.contentType));
    if (mime) result.mimeType = mime;
    const br = Number(musicItem && (musicItem.bitRateKbps || musicItem.bitRate));
    if (isFinite(br) && br > 0) result.bitrateKbps = Math.trunc(br);
    const sr = Number(musicItem && (musicItem.samplingRateHz || musicItem.samplingRate));
    if (isFinite(sr) && sr > 0) result.sampleRateHz = Math.trunc(sr);
    const bd = Number(musicItem && musicItem.bitDepth);
    if (isFinite(bd) && bd > 0) result.bitDepth = Math.trunc(bd);
  } else {
    const transcodeMime = mimeForTranscodeFormat(profile.format);
    if (transcodeMime) result.mimeType = transcodeMime;
    if (profile.maxBitRateKbps > 0) result.bitrateKbps = profile.maxBitRateKbps;
  }

  return result;
}

async function getAvailableQualities(musicItem) {
  const tiers = ["low", "standard", "high", "lossless"];
  const item = musicItem && typeof musicItem === "object" ? musicItem : {};
  const sr = Number(item.samplingRateHz || item.samplingRate) || 0;
  const isHiRes =
    item.isHiRes === true ||
    mappers.computeIsHiRes(item.suffix, item.contentType || item.mimeType, sr);
  if (isHiRes) {
    tiers.push("hires");
  }
  return tiers;
}

async function getCoverArt(coverArtId, sizePx) {
  const cleanId = mappers.nonBlankString(coverArtId);
  if (!cleanId) return null;

  // Pass through already-qualified HTTP(S) or protocol-relative external portrait URLs (e.g. Last.fm artistImageUrl).
  if (/^https?:\/\//i.test(cleanId) || cleanId.startsWith("//")) {
    const qualifiedUrl = cleanId.startsWith("//") ? "https:" + cleanId : cleanId;
    return {
      url: qualifiedUrl,
      cacheControl: "allow",
      expiresInSec: 3600
    };
  }

  const authConfig = auth.getAuthConfig();
  const candidateEndpoints = endpoints.getCandidateEndpoints();
  const coverParams = [["id", cleanId]];
  const parsedSize = Number(sizePx);
  if (isFinite(parsedSize) && parsedSize > 0) {
    const clamped = Math.max(64, Math.min(4096, Math.floor(parsedSize)));
    coverParams.push(["size", String(clamped)]);
  }

  const candidates = candidateEndpoints.map(function (ep) {
    return {
      url: buildStreamCandidateUrl(ep, "getCoverArt", authConfig, coverParams),
      endpointId: ep.id,
      headers: {}
    };
  });

  const primary = candidates[0];
  return {
    url: primary.url,
    endpointId: primary.endpointId,
    headers: {},
    cacheControl: "allow",
    expiresInSec: 3600,
    candidates: candidates
  };
}

const ANIMATED_ARTWORK_NAMES = [
  "animated_cover.mp4",
  "cover_animated.mp4",
  "motion.mp4",
  "cover.mp4",
  "cover.mov"
];

function extractExplicitAnimatedUrl(obj) {
  if (!obj || typeof obj !== "object") return null;
  const keys = ["animatedCoverUrl", "animatedArtworkUrl", "videoCoverUrl", "motionCoverUrl"];
  for (let i = 0; i < keys.length; i++) {
    const val = mappers.nonBlankString(obj[keys[i]]);
    if (val && /^https?:\/\//i.test(val)) return val;
  }
  return null;
}

function matchAnimatedSidecarChild(children) {
  if (!Array.isArray(children)) return null;
  for (let p = 0; p < ANIMATED_ARTWORK_NAMES.length; p++) {
    const targetName = ANIMATED_ARTWORK_NAMES[p];
    for (let i = 0; i < children.length; i++) {
      const child = children[i];
      if (!child || typeof child !== "object" || child.isDir === true) continue;
      const rawName = mappers.nonBlankString(child.path || child.title || "");
      if (!rawName) continue;
      const baseName = rawName.split(/[\\/]/).pop().toLowerCase();
      if (baseName === targetName) return child;
    }
  }
  return null;
}

async function getAnimatedArtwork(albumItem) {
  const explicit = extractExplicitAnimatedUrl(albumItem);
  if (explicit) {
    return {
      squareVideoUrl: explicit,
      mimeType: /\.m3u8(\?|$)/i.test(explicit) ? "application/x-mpegURL" : "video/mp4",
      cacheControl: "allow",
      sourceKind: "native_server"
    };
  }
  const albumId = mappers.idString(albumItem && albumItem.id);
  if (!albumId) return null;

  try {
    const authConfig = auth.getAuthConfig();
    const candidateEndpoints = endpoints.getCandidateEndpoints();
    if (!candidateEndpoints || candidateEndpoints.length === 0) return null;
    const dirRes = await http.executeSubsonicRequest({
      endpoint: "getMusicDirectory",
      params: [["id", albumId]]
    });
    const children = dirRes.response && dirRes.response.directory && dirRes.response.directory.child;
    const match = matchAnimatedSidecarChild(children);
    const childId = match && mappers.idString(match.id);
    if (!childId) return null;
    const url = buildStreamCandidateUrl(candidateEndpoints[0], "download", authConfig, [["id", childId]]);
    const lowerPath = String(match.path || match.title || "").toLowerCase();
    return {
      squareVideoUrl: url,
      mimeType: lowerPath.endsWith(".mov") ? "video/quicktime" : "video/mp4",
      cacheControl: "allow",
      sourceKind: "native_server"
    };
  } catch (_) {
    // Ordinary static albums or servers without directory video entries gracefully degrade to null.
    return null;
  }
}

module.exports = {
  getMediaSource,
  getAvailableQualities,
  getCoverArt,
  getAnimatedArtwork
};
