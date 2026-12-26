"use strict";

const auth = require("./auth");
const http = require("./http");
const mappers = require("./mappers");

async function getShareLink(itemType, item, options) {
  const opts = options && typeof options === "object" ? options : {};
  const ids = [];
  if (Array.isArray(opts.ids) && opts.ids.length > 0) {
    for (let i = 0; i < opts.ids.length; i++) {
      const id = mappers.idString(opts.ids[i]);
      if (id) ids.push(id);
    }
  } else {
    const fallbackId = mappers.idString(item && item.id);
    if (fallbackId) ids.push(fallbackId);
  }
  if (ids.length === 0) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing item id for createShare");
  }

  const params = [];
  for (let i = 0; i < ids.length; i++) {
    params.push(["id", ids[i]]);
  }
  const description = mappers.nonBlankString(opts.description);
  if (description) params.push(["description", description]);
  if (typeof opts.expiresEpochMs === "number" && isFinite(opts.expiresEpochMs) && opts.expiresEpochMs > 0) {
    params.push(["expires", String(Math.trunc(opts.expiresEpochMs))]);
  }

  const res = await http.executeSubsonicRequest({
    endpoint: "createShare",
    params: params
  });
  const rawShares = (res.response && res.response.shares && res.response.shares.share) || [];
  const mapped = Array.isArray(rawShares) ? rawShares.map(mappers.mapShare).filter(Boolean) : [];
  if (mapped.length === 0) {
    throw auth.createPluginError("INVALID_RESPONSE", "Subsonic createShare response missing 'shares.share' payload");
  }

  const share = mapped[0];
  let resolvedUrl = share.url;
  if (!/^https?:\/\//i.test(resolvedUrl) && res.endpoint && res.endpoint.normalizedUrl) {
    try {
      const origin = new URL(res.endpoint.normalizedUrl).origin;
      if (resolvedUrl.startsWith("/")) {
        resolvedUrl = origin + resolvedUrl;
      } else {
        resolvedUrl = res.endpoint.normalizedUrl.replace(/\/+$/, "") + "/" + resolvedUrl;
      }
    } catch (_) {}
  }
  const out = { url: resolvedUrl };
  const title = mappers.nonBlankString(item && (item.title || item.name));
  if (title) out.title = title;
  if (share.description) out.text = share.description;
  return out;
}

async function listShares() {
  const res = await http.executeSubsonicRequest({
    endpoint: "getShares",
    params: []
  });
  const rawShares = (res.response && res.response.shares && res.response.shares.share) || [];
  const shares = Array.isArray(rawShares) ? rawShares.map(mappers.mapShare).filter(Boolean) : [];
  return { shares: shares, data: shares };
}

async function deleteShare(shareId) {
  const cleanId = mappers.idString(shareId);
  if (!cleanId) {
    throw auth.createPluginError("INVALID_RESPONSE", "Missing shareId for deleteShare");
  }
  await http.executeSubsonicRequest({
    endpoint: "deleteShare",
    params: [["id", cleanId]]
  });
  return { ok: true };
}

module.exports = {
  getShareLink,
  listShares,
  deleteShare
};
