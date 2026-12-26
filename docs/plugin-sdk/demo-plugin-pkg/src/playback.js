"use strict";

const data = require("./data.json");
const auth = require("./auth");

const CDN_BASE = data.hosts.cdnBase;

async function getMediaSource(musicItem, quality, options) {
  const vars = auth.safeEnv().getUserVariables();
  if (vars.requireTokenForStream === "true" && !vars.apiToken) {
    throw auth.createPluginError("SETUP_REQUIRED", auth.tr("err.setup"));
  }
  auth.ensureDeviceId();
  const tier = (options && (options.qualityTier || options.maxTier)) || quality || "high";
  const key = (musicItem && (musicItem.mediaKey || musicItem.id)) || "demo-track";
  const sabrHints = options && options.sabr;
  if (sabrHints && sabrHints.version === 1 && musicItem && musicItem.preferSabrDemo === true) {
    // Clean-room synthetic SABR v1 VoD audio launch config example (no cookies/tokens/scripts).
    return {
      url: CDN_BASE + "/sabr/audio?v=" + encodeURIComponent(String(key)),
      streamFormat: "sabr",
      expiresInSec: 600,
      quality: "high",
      isPreview: false,
      sabr: {
        version: 1,
        videoId: String(key),
        durationMs: Number(musicItem.duration || 214) * 1000,
        videoPlaybackUstreamerConfigBase64: "ZGVtby11c3RyZWFtZXItY29uZmln",
        clientInfo: {
          clientName: 67,
          clientVersion: "1.20260401.01.00",
          hl: auth.safeEnv().language || "en"
        },
        audioFormats: [
          {
            itag: 251,
            lastModified: "1700000000000000",
            mimeType: "audio/webm",
            codecs: "opus",
            bitrateBps: 160000,
            sampleRateHz: 48000,
            channels: 2,
            isDefault: true
          },
          {
            itag: 140,
            lastModified: "1700000000000000",
            mimeType: "audio/mp4",
            codecs: "mp4a.40.2",
            bitrateBps: 128000,
            sampleRateHz: 44100,
            channels: 2
          }
        ]
      }
    };
  }
  const isEpisode = Boolean(
    musicItem && (musicItem.mediaType === "podcast_episode" || musicItem.__weiloxMediaType === "podcast_episode")
  );
  if (isEpisode) {
    // Podcast episodes automatically bypass attached LX enhancers on the host and resolve directly here.
    return {
      url: CDN_BASE + "/podcasts/" + encodeURIComponent(String(key)) + "/audio.m4a",
      headers: {
        "X-Demo-Media-Type": "podcast_episode"
      },
      quality: "high",
      isPreview: false,
      audioByteCachePolicy: "allow",
      expiresInSec: 600,
      mimeType: "audio/mp4",
      bitrateBps: 128000,
      sampleRateHz: 44100
    };
  }
  const isHiRes = tier === "hires" || tier === "super";
  const isLossless = tier === "lossless";
  return {
    url: CDN_BASE + "/audio/" + encodeURIComponent(String(key)) + "/" + encodeURIComponent(tier) + ".flac",
    headers: {
      "X-Demo-Quality": tier
    },
    quality: tier,
    isPreview: false,
    audioByteCachePolicy: "allow",
    expiresInSec: 600,
    mimeType: isHiRes || isLossless ? "audio/flac" : "audio/mpeg",
    bitrateBps: isHiRes ? 2822400 : (isLossless ? 960000 : 320000),
    sampleRateHz: isHiRes ? 96000 : 44100,
    bitDepth: isHiRes ? 24 : 16
  };
}

async function getAvailableQualities(musicItem) {
  if (musicItem && Array.isArray(musicItem.qualities) && musicItem.qualities.length > 0) {
    return musicItem.qualities;
  }
  return ["hires", "lossless", "high", "standard"];
}

async function acquireDrmLicense(request) {
  if (!request || !request.keyRequestBase64) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing DRM keyRequestBase64 payload");
  }
  // Clean-room synthetic ClearKey license payload encoded as Base64 for SDK contract testing.
  return {
    licenseBase64: "eyJrZXlzIjpbXSwidHlwZSI6InRlbXBvcmFyeSJ9"
  };
}

async function getCoverArt(coverArtId, sizePx) {
  const id = String(coverArtId || "default").trim() || "default";
  const size = Math.max(64, Math.min(4096, Number(sizePx) || 640));
  const url = data.hosts.imgBase + "/covers/" + encodeURIComponent(id) + ".jpg?w=" + size + "&h=" + size;
  return {
    url: url,
    endpointId: "primary",
    expiresInSec: 3600,
    cacheControl: "allow",
    candidates: [
      { url: url, endpointId: "primary" }
    ]
  };
}

async function getAnimatedArtwork(albumItem) {
  const id = String((albumItem && albumItem.id) || "default").trim() || "default";
  const encoded = encodeURIComponent(id);
  return {
    squareVideoUrl: CDN_BASE + "/animated-artwork/" + encoded + "/square.mp4",
    tallVideoUrl: CDN_BASE + "/animated-artwork/" + encoded + "/tall.mp4",
    aspectRatio: 1,
    mimeType: "video/mp4",
    previewFrameUrl: data.hosts.imgBase + "/covers/" + encoded + ".jpg?w=640&h=640",
    cacheControl: "allow",
    sourceKind: "native_server"
  };
}

module.exports = {
  getMediaSource: getMediaSource,
  getCoverArt: getCoverArt,
  getAnimatedArtwork: getAnimatedArtwork,
  getAvailableQualities: getAvailableQualities,
  acquireDrmLicense: acquireDrmLicense
};
