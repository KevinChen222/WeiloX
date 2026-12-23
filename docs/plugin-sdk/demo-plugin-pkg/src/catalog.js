"use strict";

const data = require("./data.json");
const library = require("./library");
const podcast = require("./podcast");

function matchesQuery(text, query) {
  if (!query) return true;
  return String(text || "").toLowerCase().indexOf(String(query).toLowerCase()) >= 0;
}

async function search(query, page, type) {
  const q = String(query || "").trim();
  if (type === "podcast") {
    return podcast.searchPodcasts(q, page);
  }
  if (type === "podcast_episode") {
    return podcast.searchPodcastEpisodes(q, page);
  }
  if (type === "hires_masters") {
    const filtered = data.tracks.filter(function (t) {
      const isHiRes = Array.isArray(t.qualities) && t.qualities.indexOf("hires") >= 0;
      return isHiRes && (matchesQuery(t.title, q) || matchesQuery(t.artist, q) || matchesQuery(t.album, q));
    });
    return library.paginate(filtered, page, 4);
  }
  if (type === "album") {
    const filtered = data.albums.filter(function (a) {
      return matchesQuery(a.title, q) || matchesQuery(a.artist, q);
    });
    return library.paginate(filtered, page, 4);
  }
  if (type === "artist") {
    const filtered = data.artists.filter(function (a) { return matchesQuery(a.name, q); });
    return library.paginate(filtered, page, 4);
  }
  if (type === "sheet") {
    const allSheets = data.sheets.concat(library.loadState().createdPlaylists).map(library.toPublicSheet);
    const filtered = allSheets.filter(function (s) {
      return matchesQuery(s.title, q) || matchesQuery(s.description, q);
    });
    return library.paginate(filtered, page, 4);
  }
  const filtered = data.tracks.filter(function (t) {
    return matchesQuery(t.title, q) || matchesQuery(t.artist, q) || matchesQuery(t.album, q);
  });
  return library.paginate(filtered, page, 4);
}

async function getSearchSuggestions(query) {
  const q = String(query || "").trim().toLowerCase();
  return data.suggestions.filter(function (item) {
    return !q || item.toLowerCase().indexOf(q) >= 0;
  });
}

async function getRecommendSheetTags() {
  return {
    pinned: [
      { id: "featured", title: "Featured" },
      { id: "acoustic", title: "Acoustic" }
    ],
    data: [
      {
        title: "Mood",
        data: [
          { id: "focus", title: "Focus" },
          { id: "night", title: "Night" }
        ]
      }
    ]
  };
}

async function getRecommendSheetsByTag(tag, page) {
  return library.paginate(data.sheets.map(library.toPublicSheet), page, 10);
}

async function getTopLists() {
  return [
    {
      title: "SDK Reference Charts",
      data: data.sheets.map(library.toPublicSheet)
    }
  ];
}

async function getMusicSheetInfo(sheetItem, page) {
  const id = String((sheetItem && sheetItem.id) || "");
  const state = library.loadState();
  if (id === "pl_liked") {
    const likedTracks = state.likedIds.map(library.findTrackById).filter(Boolean);
    const pagedLiked = library.paginate(likedTracks, page, 20);
    return {
      isEnd: pagedLiked.isEnd,
      sheetItem: {
        id: "pl_liked",
        title: "Liked Demo Songs",
        worksNum: likedTracks.length
      },
      musicList: pagedLiked.data
    };
  }
  const all = data.sheets.concat(state.createdPlaylists);
  const found = all.find(function (p) { return p.id === id; });
  if (!found) {
    return { isEnd: true, sheetItem: sheetItem, musicList: data.tracks.slice(0, 3) };
  }
  const tracks = (found.trackIds || []).map(library.findTrackById).filter(Boolean);
  const paged = library.paginate(tracks, page, 20);
  return {
    isEnd: paged.isEnd,
    sheetItem: library.toPublicSheet(found),
    musicList: paged.data
  };
}

async function getTopListDetail(topListItem, page) {
  return getMusicSheetInfo(topListItem, page);
}

async function getAlbumInfo(albumItem, page) {
  const id = String((albumItem && albumItem.id) || "");
  const found = data.albums.find(function (a) { return a.id === id; }) || data.albums[0];
  const tracks = data.tracks.filter(function (t) { return t.albumId === found.id; });
  const list = tracks.length > 0 ? tracks : [data.tracks[0]];
  const paged = library.paginate(list, page, 20);
  return {
    isEnd: paged.isEnd,
    albumItem: found,
    musicList: paged.data
  };
}

async function getArtistWorks(artistItem, page, type) {
  const artistId = String((artistItem && artistItem.id) || "ar_aurora");
  if (type === "album") {
    // Aurora Synth has 6 albums -> page 1 returns 4 (`isEnd: false`), page 2 returns 2 (`isEnd: true`).
    const albums = data.albums.filter(function (a) { return a.artistId === artistId; });
    return library.paginate(albums, page, 4);
  }
  const tracks = data.tracks.filter(function (t) { return t.artistId === artistId; });
  return library.paginate(tracks, page, 4);
}

async function getArtistInfo(artistItem) {
  const artistId = String((artistItem && artistItem.id) || "ar_aurora");
  const found = data.artists.find(function (a) { return a.id === artistId; }) || data.artists[0];
  const similar = data.artists.filter(function (a) { return a.id !== found.id; });
  return {
    biography: found.description || (found.name + " clean-room SDK reference artist profile."),
    portraitUrl: found.avatar || (data.hosts.imgBase + "/artists/" + encodeURIComponent(found.id) + ".jpg?w={size}&h={size}"),
    similarArtists: similar,
    aliasNames: [found.name],
    externalUrl: data.hosts.apiBase + "/artists/" + encodeURIComponent(found.id)
  };
}

async function importMusicSheet(urlLike) {
  const first = data.sheets[0];
  return {
    sheetItem: library.toPublicSheet(first),
    musicList: first.trackIds.map(library.findTrackById).filter(Boolean)
  };
}

async function importMusicItem(urlLike) {
  return data.tracks[0];
}

async function getShareLink(targetType, item) {
  const type = String(targetType || "song").trim() || "song";
  const id = String((item && item.id) || "tr_101").trim() || "tr_101";
  const title = (item && (item.title || item.name)) || id;
  return {
    url: data.hosts.apiBase + "/share/" + encodeURIComponent(type) + "/" + encodeURIComponent(id),
    title: String(title),
    text: "Share " + String(title) + " on WeiloX Demo"
  };
}

module.exports = {
  search: search,
  getSearchSuggestions: getSearchSuggestions,
  getRecommendSheetTags: getRecommendSheetTags,
  getRecommendSheetsByTag: getRecommendSheetsByTag,
  getTopLists: getTopLists,
  getTopListDetail: getTopListDetail,
  getAlbumInfo: getAlbumInfo,
  getMusicSheetInfo: getMusicSheetInfo,
  getArtistWorks: getArtistWorks,
  getArtistInfo: getArtistInfo,
  importMusicSheet: importMusicSheet,
  importMusicItem: importMusicItem,
  getShareLink: getShareLink
};
