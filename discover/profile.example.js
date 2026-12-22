/**
 * Starting taste. Copy to profile.private.js (git ignores it), make it yours, run `node build.mjs`.
 * After setup, edit the Taste, Shows and Settings tabs of the sheet instead of this file.
 */
var PROFILE = {
  // topic, starting weight from -1 to 1, keywords (a trailing * matches any ending), why.
  // Leave keywords empty to set the weight of a built-in feature such as len:over90.
  topics: [
    ['podcasting', 0.4, 'podcaster*, podcasting, rss, podcast index', 'Example'],
    ['history', 0.2, 'history, historian*, empire*, ancient', 'Example'],
    ['science', 0.2, 'science, scientist*, physics, biology', 'Example']
  ],
  // feed address, title, status (candidate = may be suggested, followed = never), categories
  shows: [
    ['https://feeds.podcastindex.org/pc20.xml', 'Podcasting 2.0', 'candidate', 'news, technology'],
    ['https://anchor.fm/s/101adcf44/podcast/rss', 'Fall of Civilizations Podcast', 'candidate', 'history'],
    ['https://feeds.feedburner.com/radiolab', 'Radiolab', 'candidate', 'science, society, culture']
  ],
  settings: {}
};
