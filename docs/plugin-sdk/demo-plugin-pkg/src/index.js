/**
 * WeiloX Clean-Room Multi-File Modular Plugin Package Entry (`src/index.js`)
 *
 * Static metadata (`name`, `version`, `minHostVersion`, `icon`, `networkPolicy`,
 * `requestPolicy`, `requestHeaders`, `userVariables`, `webAuth`, `qrAuth` config,
 * `librarySections`, `customSearchTypes`) lives declaratively in `../plugin.json`, and
 * localized strings live in `../locales/*.json`. This entry wires all 64 runtime hooks across
 * focused CommonJS modules via relative `require()`.
 *
 * Verify locally inside WeiloX's real JVM QuickJS sandbox:
 *   ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg
 *
 * Pack into a ready-to-import `.zip` plugin package:
 *   ./gradlew :core:plugin-runtime:packPluginZip \
 *     -PpluginDir=docs/plugin-sdk/demo-plugin-pkg \
 *     -PoutputZip=/tmp/weilox-sdk-demo.zip
 */
"use strict";

const auth = require("./auth");
const catalog = require("./catalog");
const library = require("./library");
const playback = require("./playback");
const lyrics = require("./lyrics");
const podcast = require("./podcast");

/** @type {import('../../weilox-plugin').WeiloXPlugin} */
module.exports = {
  // Authentication runtime hooks (declarative webAuth/qrAuth/userVariables metadata lives in plugin.json)
  qrAuth: {
    createQr: auth.createQr,
    pollQr: auth.pollQr
  },
  getAuthStatus: auth.getAuthStatus,
  logout: auth.logout,

  // Search, discovery, charts, details, share & multi-page pagination
  search: catalog.search,
  getSearchSuggestions: catalog.getSearchSuggestions,
  getRecommendSheetTags: catalog.getRecommendSheetTags,
  getRecommendSheetsByTag: catalog.getRecommendSheetsByTag,
  getTopLists: catalog.getTopLists,
  getTopListDetail: catalog.getTopListDetail,
  getAlbumInfo: catalog.getAlbumInfo,
  getMusicSheetInfo: catalog.getMusicSheetInfo,
  getArtistWorks: catalog.getArtistWorks,
  getArtistInfo: catalog.getArtistInfo,
  getArtistSections: catalog.getArtistSections,
  getArtistSectionItems: catalog.getArtistSectionItems,
  importMusicSheet: catalog.importMusicSheet,
  importMusicItem: catalog.importMusicItem,
  getShareLink: catalog.getShareLink,

  // Playback stream resolution, cover art, DRM license hook & structured word-timed lyrics
  getMediaSource: playback.getMediaSource,
  getCoverArt: playback.getCoverArt,
  getAnimatedArtwork: playback.getAnimatedArtwork,
  acquireDrmLicense: playback.acquireDrmLicense,
  getAvailableQualities: playback.getAvailableQualities,
  getLyric: lyrics.getLyric,

  // Radio discovery, playback continuation, share management & full catalog sync
  getSimilarSongs: catalog.getSimilarSongs,
  getPlaybackContinuation: catalog.getPlaybackContinuation,
  getRandomSongs: catalog.getRandomSongs,
  getMusicFolders: catalog.getMusicFolders,
  getGenres: catalog.getGenres,
  syncCatalogPage: catalog.syncCatalogPage,
  listShares: catalog.listShares,
  deleteShare: catalog.deleteShare,

  // Account library, official daily recommendations, cloud play queue & bidirectional mutations
  getUserPlaylists: library.getUserPlaylists,
  getUserLikedSongIds: library.getUserLikedSongIds,
  getUserLikedSongs: library.getUserLikedSongs,
  getUserSavedAlbums: library.getUserSavedAlbums,
  getUserFollowedArtists: library.getUserFollowedArtists,
  getUserRecentSongs: library.getUserRecentSongs,
  getDailyRecommendSongs: library.getDailyRecommendSongs,
  getDailyRecommendPlaylists: library.getDailyRecommendPlaylists,
  getPersonalFm: library.getPersonalFm,
  getPlayQueue: library.getPlayQueue,
  savePlayQueue: library.savePlayQueue,
  setSongLiked: library.setSongLiked,
  setSongRating: library.setSongRating,
  checkCollectionSaved: library.checkCollectionSaved,
  setCollectionSaved: library.setCollectionSaved,
  createPlaylist: library.createPlaylist,
  deletePlaylist: library.deletePlaylist,
  addSongsToPlaylist: library.addSongsToPlaylist,
  removeSongsFromPlaylist: library.removeSongsFromPlaylist,
  renamePlaylist: library.renamePlaylist,
  updatePlaylistMetadata: library.updatePlaylistMetadata,
  replacePlaylistTracks: library.replacePlaylistTracks,
  reorderPlaylistTracks: library.reorderPlaylistTracks,
  scrobble: library.scrobble,

  // First-class Podcasts (v2.0.36+)
  getPodcastInfo: podcast.getPodcastInfo,
  getPodcastEpisodes: podcast.getPodcastEpisodes,
  getUserSubscribedPodcasts: podcast.getUserSubscribedPodcasts,
  getRecommendPodcasts: podcast.getRecommendPodcasts,

  // Flexible Declarative Library & Home Extensions (v2.0.36+)
  getLibrarySections: library.getLibrarySections,
  getLibrarySectionItems: library.getLibrarySectionItems,
  getHomeSections: library.getHomeSections
};
