/**
 * Eager to Discover: the engine.
 *
 * Pure functions only: no Google services, no network, no clock except what is passed in.
 * Google Apps Script loads this file as globals; the tests load the same file in Node.
 *
 * How it learns: Bayesian linear regression over features of an episode (its topics, show, length,
 * how it was found). Every pick is one Thompson sample: draw one plausible version of your taste
 * from what is known so far, then take the best episode for that version. Uncertain things get
 * tried now and then, and disproved things fade.
 */

var NOISE_VARIANCE = 0.25;

/** How far each kind of feature may drift from its starting weight before any feedback. */
var PRIOR_SD = { topic: 0.35, show: 0.35, len: 0.2, src: 0.12, fmt: 0.15, bias: 0.25, other: 0.15 };

/**
 * How boldly to try uncertain things: 1 is textbook Thompson sampling, 0 always plays safe. At one or
 * so picks a day, 1 spends months exploring. In test/simulation.js 0.2 wins by a wide margin and still
 * leaves room for surprises. The "adventurousness" setting overrides it.
 */
var EXPLORATION = 0.2;

/**
 * What each signal teaches, as [scope, reward, weight]. A reason is a dislike plus detail: extra blame
 * on the part you named, and a little evidence that the other part was fine. (Blaming only the named
 * part, or crediting the rest, learned worse than a plain thumbs-down in test/simulation.js.)
 */
var SIGNALS = {
  // Verdicts: the latest one per pick counts.
  like:      { group: 'verdict', label: 'More like this',          learn: [['all', 1, 1]] },
  dislike:   { group: 'verdict', label: 'Not for me',              learn: [['all', -0.7, 0.7]] },
  not_topic: { group: 'verdict', label: 'Wrong topic',             learn: [['all', -0.7, 0.7], ['topic', -0.7, 1], ['show', 0, 0.3]] },
  not_show:  { group: 'verdict', label: 'Wrong show',              learn: [['all', -0.7, 0.7], ['show', -0.7, 1], ['topic', 0, 0.3]] },
  too_long:  { group: 'verdict', label: 'Wrong length',            learn: [['all', -0.7, 0.7], ['len', -0.7, 1], ['topic', 0, 0.3]] },
  heard:     { group: 'verdict', label: 'Already heard it',        learn: [['topic', 0.4, 0.4]] },
  // Flags: count on top of a verdict.
  follow:    { group: 'follow',  label: 'Follow this show',        learn: [['all', 1, 1], ['show', 1, 1]] },
  guest:     { group: 'guest',   label: 'Guest idea for my show',  learn: [['topic', 0.6, 0.5]] },
  // Listening progress, sent by Eager to Listen when allowed. Weak, and dropped once there is a verdict.
  finished:  { group: 'progress', label: 'Finished' },
  left:      { group: 'progress', label: 'Stopped early' },
  // Set by the tool itself when a pick expires with no word at all.
  ignored:   { group: 'progress', label: 'No feedback' }
};

/** Signals that settle a pick, so the next one may be drawn. */
function settlesPick(signal) {
  var s = SIGNALS[signal];
  // Stopping early doesn't: you may just have parked the car. The timer moves on if you never return.
  return !!s && (s.group === 'verdict' || s.group === 'follow' || signal === 'finished');
}

/** Listening progress as [scope, reward, weight]. `fraction` is how much was played, 0 to 1. */
function progressLesson(signal, fraction) {
  if (signal === 'ignored') return ['all', -0.15, 0.15];
  if (signal === 'finished') return ['all', 0.6, 0.5];
  var f = Number(fraction);
  if (!isFinite(f)) return null;
  if (f < 0.1) return ['all', -0.2, 0.2]; // barely started: maybe just the wrong moment
  if (f < 0.5) return ['all', -0.4, 0.4];
  if (f < 0.9) return ['all', 0.1, 0.2];
  return ['all', 0.6, 0.5];
}

// ---------------------------------------------------------------------------------------------
// Features
// ---------------------------------------------------------------------------------------------

/** topics: [{name, weight, keywords: 'a, b c, d*'}]. A trailing * matches any word ending. */
function compileTopics(topics) {
  return topics.filter(function (t) { return t.name && String(t.keywords || '').trim(); }).map(function (t) {
    var parts = String(t.keywords).split(',').map(function (k) { return k.trim().toLowerCase(); })
      .filter(Boolean).map(function (k) {
        var open = k.slice(-1) === '*';
        if (open) k = k.slice(0, -1);
        k = k.replace(/[.*+?^${}()|[\]\\\/]/g, '\\$&').replace(/\s+/g, '\\s+');
        return k + (open ? '[a-z0-9]*' : '');
      });
    return { name: t.name, re: new RegExp('(?:^|[^a-z0-9])(?:' + parts.join('|') + ')(?![a-z0-9])', 'gi') };
  });
}

function countHits(re, text) {
  if (!text) return 0;
  var m = String(text).match(re);
  if (!m) return 0;
  var seen = {};
  m.forEach(function (x) { seen[x.toLowerCase().replace(/^[^a-z0-9]+/, '')] = 1; });
  return Object.keys(seen).length; // distinct keywords, so one repeated word can't dominate
}

/** Topic strengths for a show or episode, scaled so a long, buzzword-heavy text gains nothing. */
function matchTopics(compiled, parts) {
  var out = {}, sumSq = 0;
  compiled.forEach(function (t) {
    var s = countHits(t.re, parts.title) * 1 +
      Math.min(countHits(t.re, parts.text) * 0.35, 1) +
      countHits(t.re, parts.show) * 0.6 +
      Math.min(countHits(t.re, parts.showText) * 0.25, 0.5);
    s = Math.min(s, 1);
    if (s >= 0.4) { // one passing mention in the notes is not a topic
      out[t.name] = s;
      sumSq += s * s;
    }
  });
  var norm = Math.max(1, Math.sqrt(sumSq));
  Object.keys(out).forEach(function (k) { out[k] = out[k] / norm; });
  return out;
}

function lengthBucket(sec) {
  if (!sec) return null;
  var m = sec / 60;
  return m < 20 ? 'under20' : m < 45 ? '20to45' : m < 90 ? '45to90' : 'over90';
}

function showFeatures(show, compiled) {
  var x = { bias: 1 };
  var t = matchTopics(compiled, { show: show.title + ' ' + (show.author || ''), showText: (show.categories || '') + ' ' + (show.description || '') });
  Object.keys(t).forEach(function (k) { x['topic:' + k] = t[k]; });
  x['show:' + show.feedUrl] = 1;
  if (show.source) x['src:' + show.source] = 1;
  return x;
}

function episodeFeatures(ep, show, compiled) {
  var x = { bias: 1 };
  var t = matchTopics(compiled, {
    title: ep.title, text: stripHtml(ep.description || '').slice(0, 1500),
    show: show.title, showText: (show.categories || '') + ' ' + (show.description || '')
  });
  Object.keys(t).forEach(function (k) { x['topic:' + k] = t[k]; });
  x['show:' + show.feedUrl] = 1;
  if (show.source) x['src:' + show.source] = 1;
  var len = lengthBucket(ep.durationSec);
  if (len) x['len:' + len] = 1;
  if (/\b(interview|joins (us|me)|sits down with|talks? (with|to)|in conversation with|my guest|guest:)/i.test(ep.title + ' ' + (ep.description || ''))) x['fmt:interview'] = 1;
  if (ep.fundingUrl || (ep.value && ep.value.length)) x['fmt:listener_supported'] = 1;
  return x;
}

// ---------------------------------------------------------------------------------------------
// Model
// ---------------------------------------------------------------------------------------------

function priorSd(name) { return PRIOR_SD[name.split(':')[0]] || PRIOR_SD.other; }

/**
 * Turns the feedback log into observations.
 * picks: {id: {features}}, events: [{pick, signal, value}] oldest first.
 */
function buildObservations(picks, events) {
  var byPick = {};
  events.forEach(function (e) {
    var s = SIGNALS[e.signal];
    if (!s || !picks[e.pick]) return;
    var slot = byPick[e.pick] || (byPick[e.pick] = {});
    // "No feedback" never overwrites real listening progress
    if (e.signal === 'ignored' && slot.progress) return;
    slot[s.group] = e;
  });
  var obs = [];
  Object.keys(byPick).forEach(function (id) {
    var slot = byPick[id], x = picks[id].features, lessons = [];
    ['verdict', 'follow', 'guest'].forEach(function (g) {
      if (slot[g]) lessons = lessons.concat(SIGNALS[slot[g].signal].learn);
    });
    if (slot.progress && !slot.verdict && !slot.follow) {
      var l = progressLesson(slot.progress.signal, slot.progress.value);
      if (l) lessons.push(l);
    }
    lessons.forEach(function (l) {
      var scoped = {}, any = false;
      Object.keys(x).forEach(function (f) {
        if (l[0] === 'all' || f.split(':')[0] === l[0]) { scoped[f] = x[f]; any = true; }
      });
      if (any) obs.push({ x: scoped, y: l[1], w: l[2] });
    });
  });
  return obs;
}

/** priors: {feature: startingWeight}. Returns the posterior, ready for scoring and sampling. */
function fitModel(obs, priors) {
  var names = [], index = {};
  obs.forEach(function (o) {
    Object.keys(o.x).forEach(function (f) { if (!(f in index)) { index[f] = names.length; names.push(f); } });
  });
  var n = names.length, A = [], b = [];
  for (var i = 0; i < n; i++) {
    var p = 1 / Math.pow(priorSd(names[i]), 2);
    A.push(new Array(n).fill(0));
    A[i][i] = p;
    b.push(p * (priors[names[i]] || 0));
  }
  obs.forEach(function (o) {
    var k = o.w / NOISE_VARIANCE, fs = Object.keys(o.x);
    fs.forEach(function (f) {
      var r = index[f];
      b[r] += k * o.y * o.x[f];
      fs.forEach(function (g) { A[r][index[g]] += k * o.x[f] * o.x[g]; });
    });
  });
  var L = cholesky(A);
  return { names: names, index: index, L: L, mean: backSolve(L, forwardSolve(L, b)), priors: priors || {} };
}

function cholesky(A) {
  var n = A.length, L = [];
  for (var i = 0; i < n; i++) {
    L.push(new Array(n).fill(0));
    for (var j = 0; j <= i; j++) {
      var s = A[i][j];
      for (var k = 0; k < j; k++) s -= L[i][k] * L[j][k];
      L[i][j] = i === j ? Math.sqrt(Math.max(s, 1e-9)) : s / L[j][j];
    }
  }
  return L;
}
function forwardSolve(L, b) {
  var y = [];
  for (var i = 0; i < b.length; i++) {
    var s = b[i];
    for (var k = 0; k < i; k++) s -= L[i][k] * y[k];
    y.push(s / L[i][i]);
  }
  return y;
}
function backSolve(L, y) {
  var n = y.length, x = new Array(n).fill(0);
  for (var i = n - 1; i >= 0; i--) {
    var s = y[i];
    for (var k = i + 1; k < n; k++) s -= L[k][i] * x[k];
    x[i] = s / L[i][i];
  }
  return x;
}

function gaussian(rng) {
  return Math.sqrt(-2 * Math.log(1 - rng())) * Math.cos(2 * Math.PI * rng());
}

/** Best current estimate of one feature's weight. */
function weightOf(model, f) {
  return f in model.index ? model.mean[model.index[f]] : (model.priors[f] || 0);
}

/** One plausible version of the listener's taste. Returns a function from feature to weight. */
function sampleTaste(model, rng, spread) {
  var k = spread === undefined ? EXPLORATION : spread;
  var z = model.names.map(function () { return k * gaussian(rng); });
  var d = backSolve(model.L, z), lazy = {};
  return function (f) {
    if (f in model.index) return model.mean[model.index[f]] + d[model.index[f]];
    if (!(f in lazy)) lazy[f] = (model.priors[f] || 0) + k * priorSd(f) * gaussian(rng);
    return lazy[f];
  };
}

function score(x, weight) {
  return Object.keys(x).reduce(function (s, f) { return s + x[f] * weight(f); }, 0);
}

// ---------------------------------------------------------------------------------------------
// Picking
// ---------------------------------------------------------------------------------------------

var DAY = 86400000;

/**
 * Draws one episode.
 * pool: [{episode, show, features}], recent: newest-first past picks [{feedUrl, features}].
 * opts: {rng, now, exploration, showCooldown, newsMaxAgeDays, seen: {guidOrAudio: true}}.
 */
function drawPick(pool, model, recent, opts) {
  var cooling = {};
  recent.slice(0, opts.showCooldown).forEach(function (r) { cooling[r.feedUrl] = true; });
  var tired = {};
  recent.slice(0, 3).forEach(function (r) {
    Object.keys(r.features).forEach(function (f) { if (f.indexOf('topic:') === 0) tired[f] = (tired[f] || 0) + 0.1; });
  });
  var ok = pool.filter(function (c) {
    if (opts.seen[c.episode.guid] || opts.seen[c.episode.audioUrl]) return false;
    if (/^(followed|blocked)$/.test(c.show.status)) return false;
    return !(isNewsShow(c.show) && opts.now - c.episode.published > opts.newsMaxAgeDays * DAY);
  });
  // Rather than run dry, relax the show cooldown when nothing else is left
  var rested = ok.filter(function (c) { return !cooling[c.show.feedUrl]; });
  if (rested.length) ok = rested;
  if (!ok.length) return null;

  var taste = sampleTaste(model, opts.rng, opts.exploration);
  var mean = function (f) { return weightOf(model, f); };
  ok.forEach(function (c) {
    var fatigue = Object.keys(c.features).reduce(function (s, f) { return s + (tired[f] || 0) * c.features[f]; }, 0);
    c.sampled = score(c.features, taste) - fatigue;
    c.expected = score(c.features, mean);
  });
  var best = ok.reduce(function (a, c) { return c.sampled > a.sampled ? c : a; });
  var better = ok.filter(function (c) { return c.expected > best.expected; }).length;
  best.wildcard = ok.length >= 8 && better > ok.length * 0.5;
  best.why = explain(best, model);
  return best;
}

function isNewsShow(show) { return /\b(news|daily|sports)\b/i.test(show.categories || ''); }

function prettyTopic(f) { return f.replace(/^topic:/, '').replace(/_/g, ' '); }

function explain(c, model) {
  var topics = Object.keys(c.features).filter(function (f) { return f.indexOf('topic:') === 0; })
    .map(function (f) { return { f: f, v: c.features[f] * weightOf(model, f) }; })
    .sort(function (a, b) { return b.v - a.v; });
  var liked = topics.filter(function (t) { return t.v > 0.03; }).slice(0, 2).map(function (t) { return prettyTopic(t.f); });
  var how = c.show.source === 'podroll' ? ' Another podcaster you trust recommends this show.' :
    c.show.source === 'catalog' ? ' Found by searching the Podcast Index catalog.' : '';
  if (liked.length === 2 && topics[1].v < topics[0].v * 0.6) liked.pop(); // name only what drove the pick
  if (c.wildcard) return 'Wild card: not an obvious match, so your answer teaches it a lot.' + how;
  if (liked.length) return 'Matches your interest in ' + liked.join(' and ') + '.' + how;
  return 'Something new, to find out if it fits.' + how;
}

// ---------------------------------------------------------------------------------------------
// Reading feeds. Tolerant on purpose: real feeds are often not valid XML.
// ---------------------------------------------------------------------------------------------

function decodeEntities(s) {
  return String(s).replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos|nbsp);/gi, function (m, e) {
    e = e.toLowerCase();
    if (e[0] === '#') {
      var n = e[1] === 'x' ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
      return n > 0 && n <= 0x10ffff ? String.fromCodePoint(n) : '';
    }
    return { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ' }[e];
  });
}
function tagText(xml, tag) {
  var m = xml.match(new RegExp('<' + tag + '(?:\\s[^>]*)?>([\\s\\S]*?)</' + tag + '>', 'i'));
  if (!m) return '';
  var cdata = m[1].match(/^\s*<!\[CDATA\[([\s\S]*?)\]\]>\s*$/);
  return (cdata ? cdata[1] : decodeEntities(m[1])).trim();
}
function tagAttrs(xml, tag) {
  var out = [], re = new RegExp('<' + tag + '(\\s[^>]*?)/?>', 'gi'), m;
  while ((m = re.exec(xml))) {
    var a = {}, ar = /([\w:-]+)\s*=\s*("([^"]*)"|'([^']*)')/g, k;
    while ((k = ar.exec(m[1]))) a[k[1]] = decodeEntities(k[3] !== undefined ? k[3] : k[4]);
    out.push(a);
  }
  return out;
}
/** Addresses from other people's feeds end up as links you tap, so only web ones get through. */
function webOnly(url) { return /^https?:\/\//i.test(url || '') ? url : ''; }
function parseDuration(s) {
  if (!s) return 0;
  var p = String(s).trim().split(':').map(Number);
  if (p.some(isNaN)) return 0;
  return Math.round(p.reduce(function (t, v) { return t * 60 + v; }, 0));
}
function stripHtml(s) {
  return decodeEntities(String(s).replace(/<(script|style)[\s\S]*?<\/\1>/gi, ' ').replace(/<[^>]+>/g, ' ')).replace(/\s+/g, ' ').trim();
}
function readValue(xml) {
  var m = xml.match(/<podcast:value\s[^>]*>[\s\S]*?<\/podcast:value>/i);
  if (!m) return null;
  var head = tagAttrs(m[0], 'podcast:value')[0] || {};
  var rec = tagAttrs(m[0].split(/<podcast:valueTimeSplit/i)[0], 'podcast:valueRecipient')
    .filter(function (r) { return r.address && r.split; }).slice(0, 12);
  return rec.length ? { type: head.type || 'lightning', method: head.method || 'keysend', recipients: rec } : null;
}

/** Feed text to {show, episodes, podroll}. Reads at most maxItems episodes. */
function parseFeed(xml, maxItems) {
  var first = xml.search(/<item[\s>]/i);
  var head = first < 0 ? xml : xml.slice(0, first);
  if (!/<(rss|channel)[\s>]/i.test(head)) return null;
  var roll = (xml.match(/<podcast:podroll[\s>][\s\S]*?<\/podcast:podroll>/i) || [''])[0];
  var img = tagAttrs(head, 'itunes:image')[0];
  var showFunding = (tagAttrs(head, 'podcast:funding')[0] || {}).url || '';
  var showValue = readValue(head);
  var show = {
    title: tagText(head, 'title'), author: tagText(head, 'itunes:author'),
    description: stripHtml(tagText(head, 'description')).slice(0, 600),
    language: tagText(head, 'language').toLowerCase(),
    image: img ? img.href : tagText(tagText(head, 'image') || '', 'url'),
    link: tagText(head, 'link'),
    categories: tagAttrs(head, 'itunes:category').map(function (c) { return c.text; }).filter(Boolean).join(', ').toLowerCase()
  };
  var episodes = [], re = /<item[\s>][\s\S]*?<\/item>/gi, m;
  while (episodes.length < (maxItems || 300) && (m = re.exec(xml))) {
    var it = m[0], enc = tagAttrs(it, 'enclosure')[0];
    if (!enc || !/^https?:/i.test(enc.url || '') || /^video\//i.test(enc.type || '')) continue;
    if (/^(trailer|bonus)$/i.test(tagText(it, 'itunes:episodeType'))) continue;
    var body = tagText(it, 'content:encoded') || tagText(it, 'description') || tagText(it, 'itunes:summary');
    var eimg = tagAttrs(it, 'itunes:image')[0];
    var published = Date.parse(tagText(it, 'pubDate'));
    episodes.push({
      guid: tagText(it, 'guid') || enc.url, title: stripHtml(tagText(it, 'title')) || 'Untitled episode',
      audioUrl: enc.url, audioType: enc.type || 'audio/mpeg', audioBytes: Number(enc.length) || 0,
      published: isFinite(published) ? published : 0, durationSec: parseDuration(tagText(it, 'itunes:duration')),
      link: webOnly(tagText(it, 'link')), image: eimg && eimg.href || show.image, description: body.slice(0, 6000),
      explicit: /^(yes|true|explicit)$/i.test(tagText(it, 'itunes:explicit')),
      transcripts: tagAttrs(it, 'podcast:transcript').filter(function (t) { return t.url; }).slice(0, 3),
      chapters: tagAttrs(it, 'podcast:chapters')[0] || null,
      fundingUrl: webOnly((tagAttrs(it, 'podcast:funding')[0] || {}).url || showFunding),
      value: null
    });
    var v = readValue(it) || showValue;
    if (v) episodes[episodes.length - 1].value = v;
  }
  return {
    show: show, episodes: episodes,
    podroll: tagAttrs(roll, 'podcast:remoteItem').map(function (r) { return { feedUrl: r.feedUrl || '', guid: r.feedGuid || '' }; })
      .filter(function (r) { return r.feedUrl || r.guid; })
  };
}

/** From one feed, the episodes worth pooling: the latest, plus a dip into the back catalog. */
function chooseEpisodes(parsed, show, opts) {
  var eps = parsed.episodes.filter(function (e) {
    return e.published <= opts.now && !opts.seen[e.guid] && !opts.seen[e.audioUrl] && !(e.durationSec && e.durationSec < 300);
  }).sort(function (a, b) { return b.published - a.published; });
  if (isNewsShow(show)) return eps.filter(function (e) { return opts.now - e.published <= opts.newsMaxAgeDays * DAY; }).slice(0, 2);
  var out = eps.slice(0, 2), rest = eps.slice(2);
  for (var i = 0; i < 3 && rest.length; i++) out.push(rest.splice(Math.floor(opts.rng() * rest.length), 1)[0]);
  return out;
}

function parseOpml(xml) {
  return tagAttrs(xml, 'outline').filter(function (o) { return /^https?:/i.test(o.xmlUrl || ''); })
    .map(function (o) { return { feedUrl: o.xmlUrl, title: o.title || o.text || o.xmlUrl }; });
}

/** The same feed listed as http/https or with a trailing slash is one show. */
function feedKey(url) { return String(url).trim().toLowerCase().replace(/^https?:\/\/(www\.)?/, '').replace(/\/+$/, ''); }

// ---------------------------------------------------------------------------------------------
// Writing the feed
// ---------------------------------------------------------------------------------------------

function esc(s) {
  return String(s == null ? '' : s)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}
function hms(sec) {
  var h = Math.floor(sec / 3600), m = Math.floor(sec % 3600 / 60), s = sec % 60;
  return (h ? h + ':' + ('0' + m).slice(-2) : m) + ':' + ('0' + s).slice(-2);
}

/**
 * Show notes for a pick. The rating links come first: some apps cut long notes, and Eager to
 * Listen finds its rating address by the #etl-rate marker.
 */
function pickNotes(pick, rateUrl) {
  var e = pick.episode, link = function (s, text) { return '<a href="' + esc(rateUrl(s)) + '#etl-rate">' + text + '</a>'; };
  var more = [];
  if (e.link) more.push('<a href="' + esc(e.link) + '">Episode page</a>');
  if (e.fundingUrl) more.push('<a href="' + esc(e.fundingUrl) + '">Support this show</a>');
  more.push('<a href="' + esc(pick.show.feedUrl) + '">Show feed</a>');
  return '<p><strong>Rate this pick to get the next one</strong></p>' +
    '<p>' + link('like', '👍 More like this') + '</p><p>' + link('dislike', '👎 Not for me') + '</p>' +
    '<p>' + link('heard', '✅ Already heard it') + '</p><p>' + link('follow', '➕ Follow this show') + '</p>' +
    '<p>' + link('guest', '🎙️ Guest idea for my show') + '</p>' +
    '<p><strong>Why this one:</strong> ' + esc(pick.why) + '</p>' +
    '<p>From <strong>' + esc(pick.show.title) + '</strong>' + (e.published ? ', ' + new Date(e.published).toISOString().slice(0, 10) : '') + '. ' + more.join(' · ') + '</p><hr/>' +
    (/<[a-z]/i.test(e.description) && e.description.length < 6000 ? e.description.replace(/<(script|style|iframe)[\s\S]*?<\/\1>/gi, '') : '<p>' + esc(stripHtml(e.description)) + '</p>');
}

function renderFeed(channel, picks, rateUrlFor) {
  var tag = function (name, attrs) {
    return '<' + name + Object.keys(attrs).filter(function (k) { return attrs[k] !== '' && attrs[k] != null; })
      .map(function (k) { return ' ' + k + '="' + esc(attrs[k]) + '"'; }).join('');
  };
  var items = picks.map(function (p) {
    var e = p.episode;
    return ['<item>',
      '<title>' + esc(e.title + ' · ' + p.show.title) + '</title>',
      '<guid isPermaLink="false">etd-' + esc(p.id) + '</guid>',
      '<pubDate>' + new Date(p.pickedAt).toUTCString() + '</pubDate>',
      e.link ? '<link>' + esc(e.link) + '</link>' : '',
      '<description><![CDATA[' + pickNotes(p, rateUrlFor(p)).replace(/]]>/g, ']]&gt;') + ']]></description>',
      // The creator's own audio address, untouched, so the play counts in their stats
      tag('enclosure', { url: e.audioUrl, length: String(e.audioBytes || 0), type: e.audioType }) + '/>',
      e.durationSec ? '<itunes:duration>' + hms(e.durationSec) + '</itunes:duration>' : '',
      '<itunes:author>' + esc(p.show.title) + '</itunes:author>',
      '<itunes:explicit>' + (e.explicit ? 'true' : 'false') + '</itunes:explicit>',
      e.image ? tag('itunes:image', { href: e.image }) + '/>' : '',
      tag('source', { url: p.show.feedUrl }) + '>' + esc(p.show.title) + '</source>',
      e.fundingUrl ? tag('podcast:funding', { url: e.fundingUrl }) + '>Support ' + esc(p.show.title).slice(0, 100) + '</podcast:funding>' : '',
      (e.transcripts || []).map(function (t) { return tag('podcast:transcript', { url: t.url, type: t.type || 'text/plain' }) + '/>'; }).join(''),
      e.chapters && e.chapters.url ? tag('podcast:chapters', { url: e.chapters.url, type: e.chapters.type || 'application/json+chapters' }) + '/>' : '',
      // Value4Value splits pass through whole: boosts go to the creators, nothing to this feed
      e.value ? tag('podcast:value', { type: e.value.type, method: e.value.method }) + '>' + e.value.recipients.map(function (r) {
        return tag('podcast:valueRecipient', { name: r.name, type: r.type, address: r.address, split: r.split, customKey: r.customKey, customValue: r.customValue, fee: r.fee }) + '/>';
      }).join('') + '</podcast:value>' : '',
      '</item>'].filter(Boolean).join('\n');
  });
  return ['<?xml version="1.0" encoding="UTF-8"?>',
    '<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:podcast="https://podcastindex.org/namespace/1.0">',
    '<channel>', '<title>' + esc(channel.title) + '</title>', '<link>' + esc(channel.link) + '</link>',
    '<description>' + esc(channel.description) + '</description>', '<language>en</language>',
    '<itunes:author>' + esc(channel.author) + '</itunes:author>', '<itunes:explicit>true</itunes:explicit>',
    '<itunes:category text="Leisure"/>', channel.image ? tag('itunes:image', { href: channel.image }) + '/>' : '',
    // A personal feed: keep it out of every directory
    '<itunes:block>Yes</itunes:block>', '<podcast:block>yes</podcast:block>', '<podcast:locked>yes</podcast:locked>',
    '<podcast:guid>' + esc(channel.guid) + '</podcast:guid>'].filter(Boolean).concat(items, ['</channel>', '</rss>']).join('\n')
    .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\uFFFE\uFFFF]/g, ''); // not allowed in XML, and one would break the feed
}
