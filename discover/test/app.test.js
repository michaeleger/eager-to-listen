import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { gzipSync } from 'node:zlib';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { google } from './google.js';
import { plain } from './load.js';

const FILES = ['profile.example.js', 'src/Engine.js', 'src/App.js'];
const NOW = Date.parse('2026-12-20T12:00:00Z'), HOUR = 3600000, DAY = 24 * HOUR;
const CATALOG = 'https://raw.githubusercontent.com/michaeleger/eager-to-listen/main/desktop/src/assets/podcastindex-catalog.tsv.gz';

const feed = (name, { items = 8, extra = '', lang = 'en-us', title = name } = {}) => `<rss><channel><title>${title}</title><language>${lang}</language>${extra}
${Array.from({ length: items }, (_, i) => `<item><title>${i === 0 ? '=IMPORTXML("x")' : `${name} ${i}: a history of science`}</title><guid>${name}-${i}</guid>
<pubDate>${new Date(NOW - (i + 1) * DAY).toUTCString()}</pubDate><description><![CDATA[<p>Notes ]] &amp; more \u0001</p>]]></description>
<enclosure url="https://cdn.test/${name}/${i}.mp3?x=1&amp;y=2" type="audio/mpeg" length="9"/><itunes:duration>1800</itunes:duration></item>`).join('')}</channel></rss>`;

const catalogRow = (t, url, cats, guid) => [t, 'Someone', url, 'img', cats, '1', guid, '1797722401'].join('\t');
const site = () => ({
  'https://feeds.podcastindex.org/pc20.xml': feed('pc20', { extra: '<podcast:podroll><podcast:remoteItem feedGuid="G-ROLL"/><podcast:remoteItem feedGuid="x" feedUrl="https://friend.test/feed"/></podcast:podroll>' }),
  'https://anchor.fm/s/101adcf44/podcast/rss': feed('fall'),
  'https://feeds.feedburner.com/radiolab': new Error('DNS error'),
  'https://friend.test/feed': feed('friend'),
  'https://hist.test/feed': feed('hist', { title: '=Evil' }),
  'https://es.test/feed': feed('es', { lang: 'es' }),
  [CATALOG]: gzipSync(['#{"version":1}', catalogRow('History Hour', 'https://hist.test/feed', 'history|society', 'G1'),
    catalogRow('Historia y history', 'https://es.test/feed', 'history', 'G2'), catalogRow('Rolled Show', 'https://roll.test/feed', 'comedy', 'G-ROLL'),
    catalogRow('ASMR History', 'https://asmr.test/feed', 'history', 'G3')].join('\n'))
});
const start = (o = {}) => { const g = google({ files: FILES, web: site(), clock: { now: NOW }, ...o }); g.ctx.setup(); g.get({}); return g; };
const linksIn = (text) => [...text.matchAll(/href="([^"]*[?&](?:amp;)?a=r[^"]*)"/g)].map((m) => Object.fromEntries(new URL(m[1].replace(/&amp;/g, '&')).searchParams));
const vote = (g, signal, more = {}) => {
  const pick = g.ctx.currentPick();
  return g.get({ a: 'r', p: pick.id, t: g.ctx.token(pick.id), s: signal, ...more });
};
const live = (g) => g.ctx.allPicks().filter((p) => p.status === 'live');

test('set-up leaves one live pick, and running it again changes nothing', () => {
  const g = start();
  assert.equal(live(g).length, 1);
  assert.equal(g.triggers.length, 1);
  const before = { ...g.props }, taste = g.ctx.rows('Taste').length;
  g.ctx.setup();
  assert.equal(g.props.KEY, before.KEY);
  assert.equal(g.ctx.rows('Taste').length, taste);
  assert.equal(g.triggers.length, 1);
  assert.equal(live(g).length, 1);
});

test('discovery: catalog matches, podroll shows with only an ID, language and skip-word filters', () => {
  const g = start();
  const byUrl = () => Object.fromEntries(g.ctx.rows('Shows').map((r) => [r.feedUrl, r]));
  assert.ok(byUrl()['https://hist.test/feed']);
  assert.ok(byUrl()['https://friend.test/feed'], 'podroll');
  assert.ok(!byUrl()['https://asmr.test/feed']);
  assert.equal(byUrl()['https://es.test/feed'].status, 'blocked');
  g.clock.now += 8 * DAY;
  g.ctx.tick();
  assert.ok(byUrl()['https://roll.test/feed'], 'the show ID was looked up in the catalog');
  g.clock.now += 8 * DAY; g.ctx.tick();
  assert.equal(byUrl()['https://feeds.feedburner.com/radiolab'].status, 'broken', 'a dead feed stops wasting slots, and never sinks the others');
});

test('the feed is valid XML, private, and leaves creators their audio address', () => {
  const g = start();
  assert.ok(!g.get({}).content.includes(g.props.KEY), 'a visitor without the key learns nothing');
  assert.ok(!('type' in g.get({ a: 'feed', k: 'wrong' })));
  assert.ok(g.ctx.rows('Settings').some((r) => r.value === g.ctx.feedUrl()), 'the owner finds the address in the sheet');
  const rss = g.get({ a: 'feed', k: g.props.KEY });
  assert.equal(rss.type, 'rss');
  const file = join(mkdtempSync(join(tmpdir(), 'etd-')), 'feed.xml');
  writeFileSync(file, rss.content);
  execFileSync('python3', ['-I', '-c', 'import sys, xml.dom.minidom as m; m.parse(sys.argv[1])', file]);
  assert.equal(rss.content.match(/<item>/g).length, 1);
  assert.match(rss.content, /<enclosure url="https:\/\/cdn\.test\/\w+\/\d\.mp3\?x=1&amp;y=2"/);
  assert.match(rss.content, /<itunes:block>Yes/);
  assert.ok(!rss.content.includes(g.props.KEY), 'rating links must not give away the feed address');
});

test('rating from the show notes: one tap records it and draws the next pick', () => {
  const g = start(), first = g.ctx.currentPick();
  const like = linksIn(g.get({ a: 'feed', k: g.props.KEY }).content).find((l) => l.s === 'like');
  const page = g.get(like);
  assert.match(page.content, /Saved: More like this/);
  assert.ok(!page.content.includes(g.props.KEY));
  const next = g.ctx.currentPick();
  assert.notEqual(next.id, first.id);
  assert.equal(live(g).length, 1);
  g.get(like);
  assert.equal(g.ctx.currentPick().id, next.id, 'tapping twice does not burn another pick');
  assert.equal(g.get({ a: 'feed', k: g.props.KEY }).content.match(/<item>/g).length, 2, 'the rated episode stays available');
});

test('a dislike asks why, and the answer replaces it', () => {
  const g = start(), pick = g.ctx.currentPick(), page = vote(g, 'dislike');
  const why = linksIn(page.content).find((l) => l.s === 'not_show');
  assert.equal(why.p, pick.id);
  g.get(why);
  const w = (f) => g.ctx.weightOf(g.ctx.learnedModel(), f);
  assert.ok(w('show:' + pick.show.feedUrl) < -0.2);
});

test('bad links are refused', () => {
  const g = start(), id = g.ctx.currentPick().id;
  for (const q of [{ p: id, t: 'nope', s: 'like' }, { p: id, t: g.ctx.token(id), s: 'ignored' }, { p: id, t: g.ctx.token(id), s: 'toString' }, { s: 'like' }]) {
    assert.match(g.get({ a: 'r', ...q }).content, /isn.t valid/);
  }
  assert.equal(g.ctx.rows('Feedback').length, 0);
});

test('Eager to Listen: JSON replies, and only finishing moves on', () => {
  const g = start(), id = g.ctx.currentPick().id;
  assert.deepEqual(JSON.parse(vote(g, 'left', { f: '0.3', o: 'json' }).content), { ok: true, message: 'Stopped early' });
  assert.equal(g.ctx.currentPick().id, id);
  vote(g, 'finished', { f: '1', o: 'json' });
  assert.notEqual(g.ctx.currentPick().id, id);
  assert.deepEqual(plain(g.ctx.rows('Feedback')).map((r) => [r.signal, r.value, r.via]), [['left', '0.3', 'Eager to Listen'], ['finished', '1', 'Eager to Listen']]);
});

test('follow stops a show being suggested', () => {
  const g = start(), show = g.ctx.currentPick().show.feedUrl;
  vote(g, 'follow');
  assert.equal(g.ctx.rows('Shows').find((r) => r.feedUrl === show).status, 'followed');
  for (let i = 0; i < 12; i++) { assert.notEqual(g.ctx.currentPick().show.feedUrl, show); vote(g, 'heard'); if (!live(g).length) break; }
});

test('no feedback for two days moves on by itself', () => {
  const g = start(), id = g.ctx.currentPick().id;
  g.clock.now += 47 * HOUR; g.ctx.tick();
  assert.equal(g.ctx.currentPick().id, id);
  g.clock.now += 2 * HOUR; g.ctx.tick();
  assert.notEqual(g.ctx.currentPick().id, id);
  assert.equal(g.ctx.rows('Feedback')[0].signal, 'ignored');
});

test('swap: no opinion recorded, and a stale swap link does nothing', () => {
  const g = start(), id = g.ctx.currentPick().id, q = { a: 'next', k: g.props.KEY, p: id };
  g.get(q);
  const next = g.ctx.currentPick().id;
  assert.notEqual(next, id);
  g.get(q);
  assert.equal(g.ctx.currentPick().id, next);
  assert.equal(g.ctx.rows('Feedback').length, 0);
});

test('OPML import needs the key and marks shows as followed', () => {
  const g = start(), opml = '<outline text="Fall" xmlUrl="http://anchor.fm/s/101adcf44/podcast/rss/"/><outline text="New" xmlUrl="https://new.test/f"/>';
  g.post({ opml });
  assert.ok(!g.ctx.rows('Shows').some((r) => r.feedUrl === 'https://new.test/f'));
  assert.match(g.post({ opml, k: g.props.KEY }).content, /2 shows marked/);
  const shows = g.ctx.rows('Shows').filter((r) => r.status === 'followed').map((r) => r.feedUrl);
  assert.deepEqual(plain(shows).sort(), ['https://anchor.fm/s/101adcf44/podcast/rss', 'https://new.test/f']);
});

test('changing the private address keeps old rating links working', () => {
  const g = start(), old = g.props.KEY, id = g.ctx.currentPick().id, t = g.ctx.token(id);
  g.ctx.newPrivateAddress();
  assert.ok(!('type' in g.get({ a: 'feed', k: old })));
  assert.match(g.get({ a: 'r', p: id, t, s: 'like' }).content, /Saved/);
});

test('huge show notes still fit in a cell', () => {
  const web = site(), big = `<![CDATA[<p>${'"\\'.repeat(3000)}</p>]]>`;
  const splits = Array.from({ length: 12 }, () => `<podcast:valueRecipient address="${'a'.repeat(4000)}" split="1"/>`).join('');
  for (const u of Object.keys(web)) if (typeof web[u] === 'string') web[u] = web[u].replace(/<!\[CDATA\[[\s\S]*?\]\]>/g, big).replace('<language>', `<podcast:value type="lightning" method="keysend">${splits}</podcast:value><language>`);
  assert.equal(live(start({ web })).length, 1);
});
