"use strict";

const data = require("./data.json");

async function getLyric(musicItem) {
  if (
    musicItem &&
    (musicItem.mediaType === "podcast_episode" || musicItem.__weiloxMediaType === "podcast_episode")
  ) {
    // Returning null for podcast episodes lets WeiloX display episodeDescription as Show Notes.
    return null;
  }
  return {
    // Highest-priority structured word-timed JSON lines (millisecond timestamps).
    lines: data.wordTimedLyrics,
    rawLrc: "[00:01.00]Glass light bends across the quiet sky\n[00:05.00]Every note stays clear in lossless time",
    translation: "[00:01.00]琉璃微光掠过静谧天际\n[00:05.00]每个音符在无损时光里澄澈回响"
  };
}

module.exports = {
  getLyric: getLyric
};
