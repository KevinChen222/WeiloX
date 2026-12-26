"use strict";

const catalog = require("./catalog");
const sync = require("./sync");
const searchMod = require("./search");
const media = require("./media");
const lyrics = require("./lyrics");
const mutations = require("./mutations");
const queue = require("./queue");
const radio = require("./radio");
const shares = require("./shares");

/** @type {import('../../../docs/plugin-sdk/weilox-plugin').WeiloXPlugin} */
module.exports = {
  // Home, Library & Catalog Discovery
  getHomeSections: catalog.getHomeSections,
  getLibrarySections: catalog.getLibrarySections,
  getLibrarySectionItems: catalog.getLibrarySectionItems,
  search: searchMod.search,
  getAlbumInfo: catalog.getAlbumInfo,
  getArtistWorks: catalog.getArtistWorks,
  getArtistInfo: catalog.getArtistInfo,
  getArtistSections: catalog.getArtistSections,
  getArtistSectionItems: catalog.getArtistSectionItems,
  getMusicSheetInfo: catalog.getMusicSheetInfo,

  // Media Streams, Artwork & Rich Structured Lyrics
  getMediaSource: media.getMediaSource,
  getAvailableQualities: media.getAvailableQualities,
  getCoverArt: media.getCoverArt,
  getAnimatedArtwork: media.getAnimatedArtwork,
  getLyric: lyrics.getLyric,

  // Account Status & User Library
  getAuthStatus: catalog.getAuthStatus,
  getUserPlaylists: catalog.getUserPlaylists,
  getUserLikedSongs: catalog.getUserLikedSongs,
  getUserLikedSongIds: catalog.getUserLikedSongIds,
  getUserSavedAlbums: catalog.getUserSavedAlbums,
  getUserFollowedArtists: catalog.getUserFollowedArtists,

  // Account & Playlist Mutations (including Navidrome privacy lock)
  setSongLiked: mutations.setSongLiked,
  checkCollectionSaved: mutations.checkCollectionSaved,
  setCollectionSaved: mutations.setCollectionSaved,
  setSongRating: mutations.setSongRating,
  createPlaylist: mutations.createPlaylist,
  deletePlaylist: mutations.deletePlaylist,
  addSongsToPlaylist: mutations.addSongsToPlaylist,
  removeSongsFromPlaylist: mutations.removeSongsFromPlaylist,
  renamePlaylist: mutations.renamePlaylist,
  updatePlaylistMetadata: mutations.updatePlaylistMetadata,
  replacePlaylistTracks: mutations.replacePlaylistTracks,

  // Cross-Device Play Queue & Scrobble
  getPlayQueue: queue.getPlayQueue,
  savePlayQueue: queue.savePlayQueue,
  scrobble: mutations.scrobble,

  // Radio & Discovery
  getSimilarSongs: radio.getSimilarSongs,
  getRandomSongs: radio.getRandomSongs,

  // Shares
  getShareLink: shares.getShareLink,
  listShares: shares.listShares,
  deleteShare: shares.deleteShare,

  // Full Catalog Sync Facet
  getMusicFolders: sync.getMusicFolders,
  getGenres: sync.getGenres,
  syncCatalogPage: sync.syncCatalogPage
};
