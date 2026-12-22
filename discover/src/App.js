/**
 * Eager to Discover: the Google Apps Script half. Storage, web addresses, schedule and pages.
 *
 * Everything lives in one private Google Sheet in your Drive. The Feedback tab is the memory: the
 * model is rebuilt from it every time, so deleting or fixing a row there really does unteach it.
 */

var DEFAULTS = {
  feedTitle: 'Eager to Discover',
  daysBeforeMovingOn: 2,      // no feedback for this long: count a faint "no" and pick again
  showCooldownPicks: 6,       // a show can't come back within this many picks
  newsMaxAgeDays: 7,          // news and daily shows go stale after this
  adventurousness: 0.2,       // 0 plays safe, 1 tries anything
  language: 'en',
  feedImage: 'https://raw.githubusercontent.com/michaeleger/eager-to-listen/main/public/app-icon-512.png',
  picksKeptInFeed: 10,        // past picks stay so an episode never vanishes while you're mid-listen
  catalogUrl: 'https://raw.githubusercontent.com/michaeleger/eager-to-listen/main/desktop/src/assets/podcastindex-catalog.tsv.gz',
  skipShowsMentioning: 'jellypod, podagen, for sleep, asmr'
};
var TABS = {
  Taste: ['topic', 'startingWeight', 'keywords', 'why'],
  Shows: ['feedUrl', 'title', 'status', 'source', 'categories', 'lastFetched', 'note'],
  Picks: ['id', 'pickedAt', 'title', 'show', 'why', 'status', 'json'],
  Feedback: ['at', 'pick', 'signal', 'value', 'via', 'title'],
  Settings: ['name', 'value'],
  Pool: ['json']
};
var POOL_LIMIT = 200, SHOWS_PER_FILL = 10, CELL_LIMIT = 49000;

// ------------------------------------------------------------------------------------- set-up

/** Run this once from the editor. Safe to run again: it never overwrites what is there. */
function setup() {
  var props = PropertiesService.getScriptProperties();
  if (!props.getProperty('KEY')) {
    props.setProperties({ KEY: Utilities.getUuid().replace(/-/g, ''), GUID: Utilities.getUuid(), SECRET: Utilities.getUuid() + Utilities.getUuid() });
  }
  if (!props.getProperty('SHEET')) {
    var created = SpreadsheetApp.create('Eager to Discover');
    props.setProperty('SHEET', created.getId());
  }
  var ss = book();
  Object.keys(TABS).forEach(function (name) {
    var sh = ss.getSheetByName(name);
    if (sh) return;
    sh = ss.insertSheet(name);
    // Plain text, so Sheets never turns an episode called "=..." or "3-4" into a formula or date
    sh.getRange(1, 1, sh.getMaxRows(), TABS[name].length).setNumberFormat('@');
    sh.appendRow(TABS[name]);
    sh.setFrozenRows(1);
    if (name === 'Taste') append(name, PROFILE.topics);
    if (name === 'Shows') append(name, PROFILE.shows.map(function (s) { return [s[0], s[1], s[2], 'seed', s[3] || '', '', '']; }));
    if (name === 'Settings') append(name, Object.keys(DEFAULTS).map(function (k) { return [k, String((PROFILE.settings || {})[k] || DEFAULTS[k])]; }));
    if (name === 'Pool') sh.hideSheet();
  });
  var blank = ss.getSheetByName('Sheet1');
  if (blank) ss.deleteSheet(blank);
  if (!ScriptApp.getProjectTriggers().some(function (t) { return t.getHandlerFunction() === 'tick'; })) {
    ScriptApp.newTrigger('tick').timeBased().everyHours(1).create();
  }
  tick();
  console.log('Ready. Next: Deploy > New deployment > Web app, then open the web app address once.\nYour sheet: ' + ss.getUrl());
}

/** Run this if your private feed address ever leaks. Then subscribe to the new one. */
function newPrivateAddress() {
  PropertiesService.getScriptProperties().setProperty('KEY', Utilities.getUuid().replace(/-/g, ''));
  console.log('Done. Your new feed address: ' + feedUrl());
}

// ----------------------------------------------------------------------------------- schedule

/** Hourly: keep the pool fresh, move on from a pick that got no answer, look for new shows weekly. */
function tick() {
  var props = PropertiesService.getScriptProperties(), now = Date.now();
  try {
    if (now - Number(props.getProperty('SCOUTED') || 0) > 7 * DAY) {
      props.setProperty('SCOUTED', String(now));
      scoutCatalog();
    }
  } catch (e) { console.warn('Catalog search failed, will retry next week: ' + e); }
  if (now - Number(props.getProperty('FILLED') || 0) > 6 * 3600000 || rows('Pool').length < 30) {
    fillPool();
    props.setProperty('FILLED', String(now));
  }
  withLock(function () {
    var pick = currentPick(), s = settings();
    if (pick && pick.status === 'live' && now - pick.pickedAt > Number(s.daysBeforeMovingOn) * DAY) {
      append('Feedback', [[new Date(now).toISOString(), pick.id, 'ignored', '', 'timer', pick.episode.title]]);
      setPickStatus(pick.id, 'ignored');
      pick = null;
    }
    if (!pick || pick.status !== 'live') makePick();
  });
}

// ------------------------------------------------------------------------------------ picking

function makePick() {
  var s = settings(), picks = allPicks(), topics = compiledTopics();
  var shows = {};
  rows('Shows').forEach(function (r) { shows[feedKey(r.feedUrl)] = r.status; });
  var pool = rows('Pool').map(function (r) { return JSON.parse(r.json); }).map(function (c) {
    c.show.status = shows[feedKey(c.show.feedUrl)] || '';
    // Topics may have been edited in the sheet since this was pooled
    c.features = episodeFeatures(c.episode, c.show, topics);
    return c;
  });
  var chosen = drawPick(pool, learnedModel(), picks.map(function (p) { return { feedUrl: p.show.feedUrl, features: p.features }; }), {
    rng: Math.random, now: Date.now(), exploration: Number(s.adventurousness), showCooldown: Number(s.showCooldownPicks), newsMaxAgeDays: Number(s.newsMaxAgeDays), seen: seenEpisodes(picks)
  });
  if (!chosen) return null;
  var pick = { id: Utilities.getUuid().slice(0, 8), pickedAt: Date.now(), episode: chosen.episode, show: chosen.show, features: chosen.features, why: chosen.why };
  append('Picks', [[pick.id, new Date(pick.pickedAt).toISOString(), pick.episode.title, pick.show.title, pick.why, 'live', fitCell(pick)]]);
  pick.status = 'live';
  return pick;
}

/** The posterior over your taste: starting weights from the Taste tab, evidence from Feedback. */
function learnedModel() {
  var priors = {}, topics = compiledTopics(), byId = {};
  rows('Taste').forEach(function (r) {
    if (r.topic) priors[(r.keywords ? 'topic:' : '') + r.topic] = Number(r.startingWeight) || 0;
  });
  allPicks().forEach(function (p) { byId[p.id] = p; });
  var obs = buildObservations(byId, rows('Feedback'));
  // Shows you already follow are quiet evidence about topics
  rows('Shows').forEach(function (r) {
    if (r.status !== 'followed') return;
    var x = showFeatures(r, topics), t = {};
    Object.keys(x).forEach(function (f) { if (f.indexOf('topic:') === 0) t[f] = x[f]; });
    if (Object.keys(t).length) obs.push({ x: t, y: 0.5, w: 0.15 });
  });
  return fitModel(obs, priors);
}

// ---------------------------------------------------------------------------------- discovery

/** Reads a few promising feeds and adds their episodes to the pool the picks are drawn from. */
function fillPool() {
  var s = settings(), now = Date.now(), topics = compiledTopics(), model = learnedModel(), taste = sampleTaste(model, Math.random, Number(s.adventurousness));
  var known = rows('Shows'), seen = seenEpisodes(allPicks());
  var due = known.filter(function (r) {
    // Followed shows are never suggested, but their hosts' own recommendations are worth reading
    return /^https?:/i.test(r.feedUrl) && !/^(blocked|broken)$/.test(r.status) &&
      now - (Date.parse(r.lastFetched) || 0) > (r.status === 'followed' ? 30 : 2) * DAY;
  }).map(function (r) {
    return { row: r, score: score(showFeatures(r, topics), taste) + (r.lastFetched ? 0 : 0.1) };
  }).sort(function (a, b) { return b.score - a.score; })
    // The first fill reads more, so the first week isn't all one show
    .slice(0, rows('Pool').length ? SHOWS_PER_FILL : SHOWS_PER_FILL * 3).map(function (d) { return d.row; });

  var fresh = [], newShows = [], updates = {};
  fetchAll(due.map(function (r) { return r.feedUrl; })).forEach(function (text, i) {
    var row = due[i], parsed = text && parseFeed(text, 300), change = updates[row.feedUrl] = { lastFetched: new Date(now).toISOString() };
    if (!parsed || !parsed.episodes.length) {
      // Two misses in a row and it stops wasting a slot
      change.note = 'could not read the feed';
      if (row.note === change.note && row.status !== 'followed') change.status = 'broken';
      return;
    }
    change.note = '';
    var show = { feedUrl: row.feedUrl, title: parsed.show.title || row.title, author: parsed.show.author, description: parsed.show.description, categories: parsed.show.categories || row.categories, source: row.source, link: parsed.show.link };
    change.title = show.title;
    change.categories = show.categories;
    if (row.status !== 'blocked') parsed.podroll.slice(0, 15).forEach(function (p) { newShows.push([p.feedUrl || 'guid:' + p.guid, '', 'candidate', 'podroll', '', '', 'recommended by ' + show.title]); });
    if (row.status === 'followed') return;
    if (s.language && parsed.show.language && parsed.show.language.indexOf(s.language) !== 0) { change.status = 'blocked'; change.note = 'language: ' + parsed.show.language; return; }
    chooseEpisodes(parsed, show, { now: now, rng: Math.random, newsMaxAgeDays: Number(s.newsMaxAgeDays), seen: seen }).forEach(function (e) {
      fresh.push({ episode: e, show: show });
    });
  });

  withLock(function () {
    updateShows(updates);
    addShows(newShows);
    var have = {}, kept = fresh.concat(rows('Pool').map(function (r) { return JSON.parse(r.json); })).filter(function (c) {
      if (have[c.episode.audioUrl]) return false;
      have[c.episode.audioUrl] = true;
      return !(isNewsShow(c.show) && now - c.episode.published > Number(s.newsMaxAgeDays) * DAY);
    }).slice(0, POOL_LIMIT);
    var sh = tab('Pool');
    if (sh.getLastRow() > 1) sh.getRange(2, 1, sh.getLastRow() - 1, 1).clearContent();
    append('Pool', kept.map(function (c) { return [fitCell(c)]; }));
  });
}

/** Weekly: searches the 25,000-show Podcast Index snapshot that ships with Eager to Listen. */
function scoutCatalog() {
  var s = settings(), topics = compiledTopics(), model = learnedModel(), taste = sampleTaste(model, Math.random, Number(s.adventurousness));
  var res = UrlFetchApp.fetch(s.catalogUrl, { muteHttpExceptions: true });
  if (res.getResponseCode() !== 200) throw new Error('catalog answered ' + res.getResponseCode());
  var text = Utilities.ungzip(res.getBlob().setContentType('application/x-gzip')).getDataAsString('UTF-8');
  var avoid = String(s.skipShowsMentioning || '').toLowerCase().split(',').map(function (w) { return w.trim(); }).filter(Boolean);
  var byGuid = {}, found = [];
  text.split('\n').forEach(function (line) {
    var c = line.split('\t');
    if (line[0] === '#' || c.length < 5) return;
    if (c[6]) byGuid[c[6]] = c;
    var low = (c[0] + ' ' + c[1] + ' ' + c[2] + ' ' + c[4]).toLowerCase();
    // The catalog doesn't say the language. For English, letters like é or я are a fair hint
    if ((s.language === 'en' && /[\u00c0-\u1fff\u2c00-\ud7ff]/.test(c[0])) || avoid.some(function (w) { return low.indexOf(w) >= 0; })) return;
    var x = showFeatures({ feedUrl: c[2], title: c[0], author: c[1], categories: c[4].replace(/\|/g, ', '), source: 'catalog' }, topics);
    var best = Object.keys(x).filter(function (f) { return f.indexOf('topic:') === 0; })
      .map(function (f) { return { f: f, v: x[f] * weightOf(model, f) }; }).sort(function (a, b) { return b.v - a.v; })[0];
    if (best && best.v > 0) found.push({ c: c, topic: best.f, score: score(x, taste) });
  });
  // At most a handful per topic, or the biggest topic in the catalog would crowd out the rest
  var perTopic = {};
  found = found.sort(function (a, b) { return b.score - a.score; }).filter(function (f) {
    return (perTopic[f.topic] = (perTopic[f.topic] || 0) + 1) <= 4;
  });
  withLock(function () {
    // Podroll entries that only carried a show ID get their address from the catalog
    var lookups = {};
    rows('Shows').forEach(function (r) {
      var hit = r.feedUrl.indexOf('guid:') === 0 && byGuid[r.feedUrl.slice(5)];
      if (hit) lookups[r.feedUrl] = { feedUrl: hit[2], title: hit[0], categories: hit[4].replace(/\|/g, ', ') };
    });
    updateShows(lookups);
    addShows(found.slice(0, 30).map(function (f) { return [f.c[2], f.c[0], 'candidate', 'catalog', f.c[4].replace(/\|/g, ', '), '', '']; }));
  });
}

function fetchAll(urls) {
  var opts = function (u) { return { url: u, muteHttpExceptions: true, followRedirects: true, headers: { 'User-Agent': 'EagerToDiscover/1.0 (personal podcast feed reader)' } }; };
  var read = function (r) { return r.getResponseCode() === 200 ? r.getContentText('UTF-8') : ''; };
  if (!urls.length) return [];
  try { return UrlFetchApp.fetchAll(urls.map(opts)).map(read); } catch (e) {
    // One dead host makes fetchAll throw for the whole batch, so go one at a time
    return urls.map(function (u) { try { return read(UrlFetchApp.fetch(u, opts(u))); } catch (e2) { return ''; } });
  }
}

// ------------------------------------------------------------------------------ web addresses

function doGet(e) {
  var q = (e && e.parameter) || {}, props = PropertiesService.getScriptProperties();
  if (!props.getProperty('KEY')) return page('Almost there', '<p>Run <b>setup</b> in the script editor first.</p>');
  if (!props.getProperty('URL')) {
    var here = ScriptApp.getService().getUrl();
    if (/\/exec$/.test(here || '')) {
      props.setProperty('URL', here);
      // The private address goes in your sheet, not on this page: anyone could be the first visitor
      append('Settings', [['YOUR FEED ADDRESS', feedUrl()], ['YOUR HOME PAGE', homeUrl()]]);
    }
  }
  if (q.a === 'r') return rate(q);
  if (!q.k || q.k !== props.getProperty('KEY')) {
    return page('Eager to Discover', '<p>This is a private podcast feed. If it is yours, open the <b>Settings</b> tab of your Eager to Discover sheet: your feed address and home page are at the bottom.</p>');
  }
  if (q.a === 'feed') {
    var s = settings();
    return ContentService.createTextOutput(renderFeed({
      title: s.feedTitle, author: 'Eager to Discover', guid: props.getProperty('GUID'), link: 'https://eagertobehealthy.com/eager-to-listen', image: s.feedImage || '',
      description: 'One episode at a time, picked for you. Rate it from the show notes and the next one arrives.'
    }, allPicks().slice(0, Number(s.picksKeptInFeed)), function (p) {
      return function (signal) { return rateUrl(p.id, signal); };
    })).setMimeType(ContentService.MimeType.RSS);
  }
  if (q.a === 'next') withLock(function () {
    var c = currentPick();
    if (c && c.id === q.p) { setPickStatus(c.id, 'skipped'); makePick(); }
  });
  return homePage();
}

function doPost(e) {
  var q = (e && e.parameter) || {};
  if (!q.k || q.k !== PropertiesService.getScriptProperties().getProperty('KEY')) return page('Not found', '');
  var shows = parseOpml(q.opml || '');
  withLock(function () {
    var updates = {}, keys = {};
    shows.forEach(function (s) { keys[feedKey(s.feedUrl)] = true; });
    rows('Shows').forEach(function (r) { if (keys[feedKey(r.feedUrl)]) updates[r.feedUrl] = { status: 'followed' }; });
    updateShows(updates);
    addShows(shows.map(function (s) { return [s.feedUrl, s.title, 'followed', 'seed', '', '', 'from OPML']; }));
  });
  return homePage(shows.length ? shows.length + ' shows marked as already followed. They won\'t be suggested.' : 'No shows found in that text. Paste the whole OPML file.');
}

/** One tap. Each link carries a code for its own pick only, so a shared note can't open your feed. */
function rate(q) {
  var asJson = q.o === 'json', known = SIGNALS.hasOwnProperty(q.s) && SIGNALS[q.s];
  var reply = function (ok, message) {
    return asJson ? ContentService.createTextOutput(JSON.stringify({ ok: ok, message: message })).setMimeType(ContentService.MimeType.JSON) : page(ok ? 'Thanks' : 'That didn\'t work', '<p>' + esc(message) + '</p>');
  };
  if (!q.p || q.t !== token(q.p) || !known || q.s === 'ignored') return reply(false, 'This rating link isn\'t valid any more.');
  var pick, next;
  withLock(function () {
    pick = allPicks().filter(function (p) { return p.id === q.p; })[0];
    if (!pick) return;
    var value = q.f === undefined ? '' : String(Math.max(0, Math.min(1, Number(q.f) || 0)));
    append('Feedback', [[new Date().toISOString(), pick.id, q.s, value, asJson ? 'Eager to Listen' : 'link', pick.episode.title]]);
    if (q.s === 'follow') {
      var u = {}; u[pick.show.feedUrl] = { status: 'followed' };
      updateShows(u);
    }
    if (settlesPick(q.s) && pick.status === 'live') {
      setPickStatus(pick.id, q.s);
      next = makePick();
    }
  });
  if (!pick) return reply(false, 'That pick is no longer in the sheet.');
  if (asJson) return reply(true, known.label);
  return ratedPage(pick, q.s, next);
}

// -------------------------------------------------------------------------------------- pages

function ratedPage(pick, signal, next) {
  var b = function (s, text) { return '<a class="b" target="_top" href="' + esc(rateUrl(pick.id, s)) + '">' + text + '</a>'; };
  var ask = '';
  if (signal === 'dislike') {
    ask = '<h2>What was off?</h2><p>One more tap, so it learns the right lesson.</p>' +
      b('not_topic', 'The topic') + b('not_show', 'The show or host') + b('too_long', 'The length');
  } else if (signal === 'like') {
    ask = '<h2>Go further?</h2>' + b('follow', '➕ Follow this show') + b('guest', '🎙️ Guest idea for my show');
  }
  var body = '<p class="ep">' + esc(pick.episode.title) + '<br><span>' + esc(pick.show.title) + '</span></p>' + ask;
  if (signal === 'follow') body += '<p>Add it to your app: <a target="_top" href="' + esc(pick.show.feedUrl) + '">show feed</a>. It won\'t be suggested again.</p>';
  if (next) body += '<h2>Next pick</h2><p class="ep">' + esc(next.episode.title) + '<br><span>' + esc(next.show.title) + '</span></p><p>' + esc(next.why) + ' Refresh the feed to get it.</p>';
  body += '<details><summary>Change my answer</summary>' + b('like', '👍 More like this') + b('dislike', '👎 Not for me') + b('heard', '✅ Already heard it') + '</details>';
  return page('Saved: ' + SIGNALS[signal].label, body);
}

function homePage(message) {
  var pick = currentPick(), model = learnedModel();
  var learned = rows('Taste').filter(function (r) { return r.keywords; }).map(function (r) {
    return { name: r.topic.replace(/_/g, ' '), start: Number(r.startingWeight) || 0, now: weightOf(model, 'topic:' + r.topic) };
  }).sort(function (a, b) { return b.now - a.now; });
  var b = function (s, text) { return '<a class="b" target="_top" href="' + esc(rateUrl(pick.id, s)) + '">' + text + '</a>'; };
  var body = message ? '<p class="note">' + esc(message) + '</p>' : '';
  body += '<h2>Now in your feed</h2>' + (pick ? '<p class="ep">' + esc(pick.episode.title) + '<br><span>' + esc(pick.show.title) + '</span></p><p>' + esc(pick.why) + '</p>' +
    (pick.status === 'live' ? b('like', '👍 More like this') + b('dislike', '👎 Not for me') + b('heard', '✅ Already heard it') + '<a class="b" target="_top" href="' + esc(homeUrl() + '&a=next&p=' + pick.id) + '">Swap it, no opinion</a>' : '<p>Looking for the next one. Check back within the hour.</p>')
    : '<p>Nothing yet. The first pick arrives within the hour.</p>');
  body += '<h2>What it thinks you like</h2><table>' + learned.map(function (t) {
    var moved = t.now - t.start;
    return '<tr><td>' + esc(t.name) + '</td><td><i class="' + (t.now < 0 ? 'neg' : '') + '" style="width:' + Math.round(Math.min(Math.abs(t.now), 1) * 100) + '%"></i></td><td>' + (Math.abs(moved) < 0.02 ? '' : moved > 0 ? 'up' : 'down') + '</td></tr>';
  }).join('') + '</table><p>Orange: more of this. Grey: less. The bars start from the Taste tab of your sheet and move with your ratings.</p>';
  body += '<h2>Your feed address</h2><p>Add this to any podcast app. Keep it private.</p><input readonly onclick="this.select()" value="' + esc(feedUrl()) + '">' +
    '<h2>Shows you already follow</h2><p>Export OPML from your podcast app, open the file and paste its text. Those shows won\'t be suggested, and they show what you like.</p>' +
    '<form method="post" target="_top" action="' + esc(webUrl()) + '"><input type="hidden" name="k" value="' + esc(PropertiesService.getScriptProperties().getProperty('KEY')) + '"><textarea name="opml" rows="4" aria-label="OPML text"></textarea><button class="b">Import</button></form>';
  return page('Eager to Discover', body);
}

function page(title, body) {
  return HtmlService.createHtmlOutput('<style>' +
    'body{margin:0;background:#0C1611;color:#F1F5F2;font:17px/1.5 system-ui,sans-serif}main{max-width:34rem;margin:0 auto;padding:24px 20px 48px}' +
    'h1{font-size:1.6rem;line-height:1.2;margin:0 0 16px}h2{font-size:1.1rem;margin:32px 0 8px}p{margin:0 0 12px}a{color:#FF9A66}' +
    '.b{display:block;box-sizing:border-box;width:100%;min-height:52px;margin:0 0 10px;padding:13px 16px;border:1px solid #3A5548;border-radius:12px;background:#1C2E25;color:#F1F5F2;font:inherit;text-align:left;text-decoration:none;cursor:pointer}' +
    '.b:focus-visible,.b:hover{border-color:#EB5E17}.ep{padding:14px 16px;border-radius:12px;background:#14211A;font-weight:600}.ep span{font-weight:400;color:#B4C4BB}.note{padding:12px 16px;border-radius:12px;background:#1C2E25}' +
    'table{width:100%;border-collapse:collapse}td{padding:5px 0;vertical-align:middle}td:nth-child(2){width:45%}td:last-child{width:3.2rem;text-align:right;color:#B4C4BB;font-size:.85rem}td i{display:block;height:10px;min-width:3px;border-radius:5px;background:#EB5E17}td i.neg{background:#5F7A6C}' +
    'input,textarea{box-sizing:border-box;width:100%;margin:0 0 10px;padding:12px;border:1px solid #3A5548;border-radius:12px;background:#14211A;color:#F1F5F2;font:15px ui-monospace,monospace}summary{margin:28px 0 12px;cursor:pointer;color:#B4C4BB}' +
    '</style><main><h1>' + esc(title) + '</h1>' + body + '</main>')
    .setTitle(title).addMetaTag('viewport', 'width=device-width, initial-scale=1');
}

// ------------------------------------------------------------------------------------ storage

function webUrl() { return PropertiesService.getScriptProperties().getProperty('URL') || ScriptApp.getService().getUrl() || ''; }
function homeUrl() { return webUrl() + '?k=' + PropertiesService.getScriptProperties().getProperty('KEY'); }
function feedUrl() { return homeUrl() + '&a=feed'; }
function rateUrl(id, signal) { return webUrl() + '?a=r&p=' + id + '&t=' + token(id) + '&s=' + signal; }
function token(id) {
  // Uses its own secret: changing your private address must not kill the links in past picks
  return Utilities.base64EncodeWebSafe(Utilities.computeHmacSha256Signature(String(id), PropertiesService.getScriptProperties().getProperty('SECRET'))).slice(0, 16);
}
function withLock(fn) {
  var lock = LockService.getScriptLock();
  lock.waitLock(25000);
  try { var r = fn(); SpreadsheetApp.flush(); return r; } finally { lock.releaseLock(); }
}
var openBook = null;
function book() { return openBook || (openBook = SpreadsheetApp.openById(PropertiesService.getScriptProperties().getProperty('SHEET'))); }
/** Titles come from strangers' feeds: one that starts like a formula must stay text. rows() trims the space. */
function asText(v) { v = v == null ? '' : String(v); return /^[=+]/.test(v) ? ' ' + v : v; }
function tab(name) { return book().getSheetByName(name); }
function rows(name) {
  var sh = tab(name), last = sh.getLastRow(), cols = TABS[name];
  if (last < 2) return [];
  return sh.getRange(2, 1, last - 1, cols.length).getValues().map(function (v) {
    var o = {};
    cols.forEach(function (c, i) { o[c] = v[i] === null ? '' : String(v[i]).trim(); });
    return o;
  }).filter(function (o) { return o[cols[0]]; });
}
function append(name, list) {
  if (!list.length) return;
  var sh = tab(name), w = TABS[name].length, at = sh.getLastRow() + 1;
  if (at + list.length - 1 > sh.getMaxRows()) sh.insertRowsAfter(sh.getMaxRows(), list.length + 50);
  sh.getRange(at, 1, list.length, w).setNumberFormat('@').setValues(list.map(function (r) {
    return TABS[name].map(function (_, i) { return asText(r[i]); });
  }));
}
function settings() {
  var s = {};
  Object.keys(DEFAULTS).forEach(function (k) { s[k] = DEFAULTS[k]; });
  rows('Settings').forEach(function (r) { s[r.name] = r.value; });
  return s;
}
function compiledTopics() {
  return compileTopics(rows('Taste').map(function (r) { return { name: r.topic, keywords: r.keywords }; }));
}
/** Newest first. */
function allPicks() {
  return rows('Picks').filter(function (r) { return r.json; }).map(function (r) {
    var p = JSON.parse(r.json);
    p.status = r.status;
    return p;
  }).reverse();
}
function currentPick() { return allPicks()[0] || null; }
function seenEpisodes(picks) {
  var seen = {};
  picks.forEach(function (p) { seen[p.episode.guid] = seen[p.episode.audioUrl] = true; });
  return seen;
}
function setPickStatus(id, status) {
  var list = rows('Picks');
  for (var i = 0; i < list.length; i++) if (list[i].id === id) tab('Picks').getRange(i + 2, TABS.Picks.indexOf('status') + 1).setValue(status);
}
/** updates: {feedUrl: {column: value}} */
function updateShows(updates) {
  if (!Object.keys(updates).length) return;
  var sh = tab('Shows'), last = sh.getLastRow();
  if (last < 2) return;
  var range = sh.getRange(2, 1, last - 1, TABS.Shows.length), v = range.getValues();
  v.forEach(function (r) {
    var u = updates[String(r[0]).trim()];
    if (u) Object.keys(u).forEach(function (k) { r[TABS.Shows.indexOf(k)] = asText(u[k]); });
  });
  range.setValues(v);
}
function addShows(list) {
  var have = {};
  rows('Shows').forEach(function (r) { have[feedKey(r.feedUrl)] = true; });
  append('Shows', list.filter(function (r) {
    var k = feedKey(r[0]);
    if (have[k]) return false;
    return (have[k] = true);
  }));
}
/** A Sheets cell holds 50,000 characters. Long show notes are the only thing that can get there. */
function fitCell(o) {
  var s = JSON.stringify(o);
  if (s.length <= CELL_LIMIT) return s;
  var c = JSON.parse(s);
  c.episode.description = stripHtml(c.episode.description).slice(0, 1500);
  c.episode.value = null;
  return JSON.stringify(c);
}
