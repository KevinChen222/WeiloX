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

module.exports = {
  getMediaSource: getMediaSource,
  getAvailableQualities: getAvailableQualities
};
