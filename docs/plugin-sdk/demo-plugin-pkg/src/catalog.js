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
  const artistAlbums = data.albums.filter(function (a) { return a.artistId === found.id; });
  const artistTracks = data.tracks.filter(function (t) { return t.artistId === found.id; });
  const heroUrl = data.hosts.imgBase + "/artists/" + encodeURIComponent(found.id) + "-hero.jpg?w={size}&h={size}";
  return {
    biography: found.description || (found.name + " clean-room SDK reference artist profile."),
    portraitUrl: found.avatar || (data.hosts.imgBase + "/artists/" + encodeURIComponent(found.id) + ".jpg?w={size}&h={size}"),
    heroImages: [
      {
        url: heroUrl,
        width: 1600,
        height: 1200,
        aspectRatio: 1.3333,
        focalPoint: { x: 0.5, y: 0.28 },
        safeBox: { left: 0.15, top: 0.08, right: 0.85, bottom: 0.72 }
      }
    ],
    similarArtists: similar,
    aliases: [found.name],
    region: "Global",
    genres: ["Electronic", "Ambient"],
    latestRelease: artistAlbums[0] || null,
    topSongs: artistTracks.slice(0, 5),
    actions: {
      canPlay: true,
      canShare: true,
      followCapability: "readWrite",
      isFollowed: false,
      requiresAuthToFollow: true
    },
    externalUrl: data.hosts.apiBase + "/artists/" + encodeURIComponent(found.id)
  };
}

async function getArtistSections(artistItem) {
  const artistId = String((artistItem && artistItem.id) || "ar_aurora");
  const found = data.artists.find(function (a) { return a.id === artistId; }) || data.artists[0];
  const artistTracks = data.tracks.filter(function (t) { return t.artistId === found.id; });
  const artistAlbums = data.albums.filter(function (a) { return a.artistId === found.id; });
  const topPage1 = artistTracks.slice(0, 3);
  const hasMoreTop = artistTracks.length > topPage1.length;
  return {
    latestRelease: artistAlbums[0] || null,
    heroImages: [
      {
        url: data.hosts.imgBase + "/artists/" + encodeURIComponent(found.id) + "-hero.jpg?w={size}&h={size}",
        width: 1600,
        height: 1200,
        focalPoint: { x: 0.5, y: 0.28 }
      }
    ],
    sections: [
      {
        id: "top",
        kind: "topSongs",
        title: "Top Songs",
        itemType: "song",
        items: topPage1,
        isEnd: !hasMoreTop,
        hasMore: hasMoreTop,
        paginationMode: "cursor",
        nextCursor: hasMoreTop ? "page2" : null
      },
      {
        id: "picks",
        kind: "editorial",
        title: "Artist Picks",
        itemType: "playlist",
        items: data.sheets.map(library.toPublicSheet),
        isEnd: true,
        hasMore: false
      }
    ]
  };
}

async function getArtistSectionItems(artistItem, sectionId, pageOrCursor) {
  const artistId = String((artistItem && artistItem.id) || "ar_aurora");
  const found = data.artists.find(function (a) { return a.id === artistId; }) || data.artists[0];
  const artistTracks = data.tracks.filter(function (t) { return t.artistId === found.id; });
  if (sectionId === "top") {
    if (pageOrCursor === "page2" || pageOrCursor === 2) {
      return {
        sectionId: sectionId,
        itemType: "song",
        items: artistTracks.slice(3),
        isEnd: true,
        nextCursor: null
      };
    }
    return {
      sectionId: sectionId,
      itemType: "song",
      items: artistTracks.slice(0, 3),
      isEnd: artistTracks.length <= 3,
      nextCursor: artistTracks.length > 3 ? "page2" : null
    };
  }
  return {
    sectionId: sectionId,
    itemType: "playlist",
    items: [],
    isEnd: true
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

async function getSimilarSongs(musicItem, count) {
  const max = Math.max(1, Math.min(50, Number(count) || 10));
  const excludeId = musicItem && musicItem.id ? String(musicItem.id) : "";
  const list = data.tracks.filter(function (t) { return t.id !== excludeId; });
  return { songs: list.slice(0, max) };
}

async function getPlaybackContinuation(musicItem, context) {
  const max = Math.max(1, Math.min(100, Number((context && context.maxItems) || 50)));
  const seedId = musicItem && musicItem.id ? String(musicItem.id) : "";
  const seedTrack = data.tracks.find(function (t) { return t.id === seedId; }) || musicItem;
  const albumId = seedTrack && seedTrack.albumId ? String(seedTrack.albumId) : "";
  if (!albumId) return { songs: [] };
  const albumTracks = data.tracks.filter(function (t) { return t.albumId === albumId; });
  const seedIdx = albumTracks.findIndex(function (t) { return t.id === seedId; });
  const trailing = seedIdx >= 0 ? albumTracks.slice(seedIdx + 1, seedIdx + 1 + max) : [];
  const album = data.albums.find(function (a) { return a.id === albumId; });
  return {
    songs: trailing,
    sourceContext: album ? { title: album.title, type: "album", sourceId: album.id } : null
  };
}

async function getRandomSongs(options) {
  const size = Math.max(1, Math.min(50, Number((options && options.size) || 10)));
  return { songs: data.tracks.slice(0, size) };
}

async function getMusicFolders() {
  return [
    { id: "folder_main", name: "Main Demo Library" }
  ];
}

async function getGenres() {
  return [
    { name: "Electronic", songCount: 4, albumCount: 3 },
    { name: "Ambient", songCount: 3, albumCount: 2 }
  ];
}

async function syncCatalogPage(request) {
  const scope = (request && request.scope) || "songs";
  const limit = Math.max(1, Math.min(500, Number((request && request.limit) || 50)));
  if (scope === "artists") {
    return { scope: "artists", artists: data.artists.slice(0, limit), isEnd: true, totalCount: data.artists.length };
  }
  if (scope === "albums" || scope === "albumList") {
    return { scope: scope, albums: data.albums.slice(0, limit), isEnd: true, totalCount: data.albums.length };
  }
  if (scope === "playlists") {
    const sheets = data.sheets.map(library.toPublicSheet);
    return { scope: "playlists", playlists: sheets.slice(0, limit), isEnd: true, totalCount: sheets.length };
  }
  if (scope === "starred") {
    return {
      scope: "starred",
      starred: {
        songs: data.tracks.slice(0, 2),
        albums: data.albums.slice(0, 1),
        artists: data.artists.slice(0, 1)
      },
      isEnd: true
    };
  }
  return { scope: "songs", songs: data.tracks.slice(0, limit), isEnd: true, totalCount: data.tracks.length };
}

async function listShares() {
  return {
    shares: [
      {
        id: "share_demo_1",
        url: data.hosts.apiBase + "/share/demo/1",
        description: "Demo SDK Share",
        username: "demo-user",
        visitCount: 3,
        entries: [data.tracks[0]]
      }
    ]
  };
}

async function deleteShare(shareId) {
  return { ok: Boolean(String(shareId || "").trim()) };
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
  getArtistSections: getArtistSections,
  getArtistSectionItems: getArtistSectionItems,
  importMusicSheet: importMusicSheet,
  importMusicItem: importMusicItem,
  getShareLink: getShareLink,
  getSimilarSongs: getSimilarSongs,
  getPlaybackContinuation: getPlaybackContinuation,
  getRandomSongs: getRandomSongs,
  getMusicFolders: getMusicFolders,
  getGenres: getGenres,
  syncCatalogPage: syncCatalogPage,
  listShares: listShares,
  deleteShare: deleteShare
};
