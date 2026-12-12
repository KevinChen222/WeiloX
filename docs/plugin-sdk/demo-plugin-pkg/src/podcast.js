"use strict";

const data = require("./data.json");
const auth = require("./auth");

const DEFAULT_SUBSCRIBED_PODCASTS = ["pod_signal_lab"];

function loadSubscribedPodcastIds() {
  const stored = auth.safeEnv().storage.get("subscribedPodcasts");
  return Array.isArray(stored) ? stored.map(String) : DEFAULT_SUBSCRIBED_PODCASTS.slice();
}

function saveSubscribedPodcastIds(ids) {
  auth.safeEnv().storage.set("subscribedPodcasts", ids);
}

function isPodcastSubscribed(podcastId) {
  return loadSubscribedPodcastIds().indexOf(String(podcastId)) >= 0;
}

function setPodcastSubscribed(podcastId, saved) {
  const id = String(podcastId);
  const next = loadSubscribedPodcastIds().filter(function (x) { return x !== id; });
  if (saved) next.unshift(id);
  saveSubscribedPodcastIds(next);
  return { ok: true, saved: Boolean(saved) };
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

function matchesQuery(text, query) {
  if (!query) return true;
  return String(text || "").toLowerCase().indexOf(String(query).toLowerCase()) >= 0;
}

function withSubscriptionState(podcast) {
  return Object.assign({}, podcast, {
    subscribed: isPodcastSubscribed(podcast.id)
  });
}

function sortEpisodes(episodes, sortOrder) {
  const order = sortOrder === "oldest" ? "oldest" : "newest";
  return episodes.slice().sort(function (a, b) {
    const ta = Number(a.publishedAtEpochMs || 0);
    const tb = Number(b.publishedAtEpochMs || 0);
    return order === "oldest" ? ta - tb : tb - ta;
  });
}

async function searchPodcasts(query, page) {
  const q = String(query || "").trim();
  const filtered = (data.podcasts || [])
    .filter(function (p) {
      return matchesQuery(p.title, q) ||
        matchesQuery(p.host, q) ||
        matchesQuery(p.category, q) ||
        matchesQuery(p.description, q);
    })
    .map(withSubscriptionState);
  return paginate(filtered, page, 10);
}

async function searchPodcastEpisodes(query, page) {
  const q = String(query || "").trim();
  const filtered = (data.podcastEpisodes || []).filter(function (ep) {
    return matchesQuery(ep.title, q) ||
      matchesQuery(ep.podcastTitle, q) ||
      matchesQuery(ep.host, q) ||
      matchesQuery(ep.episodeDescription, q);
  });
  return paginate(filtered, page, 10);
}

async function getPodcastInfo(podcastItem, page, options) {
  const id = String((podcastItem && podcastItem.id) || "");
  const found = (data.podcasts || []).find(function (p) { return p.id === id; }) || data.podcasts[0];
  const sortOrder = (options && options.sortOrder) || "newest";
  const allEpisodes = sortEpisodes(
    (data.podcastEpisodes || []).filter(function (ep) { return ep.podcastId === found.id; }),
    sortOrder
  );
  const paged = paginate(allEpisodes, page, 20);
  return {
    isEnd: paged.isEnd,
    podcastItem: withSubscriptionState(found),
    data: paged.data,
    totalCount: allEpisodes.length
  };
}

async function getPodcastEpisodes(podcastItem, page, options) {
  const detail = await getPodcastInfo(podcastItem, page, options);
  return {
    isEnd: detail.isEnd,
    data: detail.data
  };
}

async function getUserSubscribedPodcasts(page) {
  const subscribedIds = loadSubscribedPodcastIds();
  const list = (data.podcasts || [])
    .filter(function (p) { return subscribedIds.indexOf(p.id) >= 0; })
    .map(function (p) { return Object.assign({}, p, { subscribed: true }); });
  return paginate(list, page, 20);
}

async function getRecommendPodcasts(page) {
  const list = (data.podcasts || []).map(withSubscriptionState);
  return paginate(list, page, 20);
}

module.exports = {
  isPodcastSubscribed: isPodcastSubscribed,
  setPodcastSubscribed: setPodcastSubscribed,
  withSubscriptionState: withSubscriptionState,
  searchPodcasts: searchPodcasts,
  searchPodcastEpisodes: searchPodcastEpisodes,
  getPodcastInfo: getPodcastInfo,
  getPodcastEpisodes: getPodcastEpisodes,
  getUserSubscribedPodcasts: getUserSubscribedPodcasts,
  getRecommendPodcasts: getRecommendPodcasts
};
