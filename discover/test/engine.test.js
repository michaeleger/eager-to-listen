import { test } from 'node:test';
import assert from 'node:assert/strict';
import { load, plain, seeded } from './load.js';

const E = load(['src/Engine.js']);
const DAY = 86400000, NOW = Date.parse('2026-12-20T12:00:00Z');

const FEED = `<?xml version="1.0"?><rss><channel><title>Tom &amp; Jo&#8217;s Show</title><language>en-US</language>
<itunes:author>Tom</itunes:author><itunes:category text="Society &amp; Culture"><itunes:category text="Documentary"/></itunes:category>
<itunes:image href="https://x.test/show.jpg"/><podcast:funding url="https://x.test/give">Give</podcast:funding>
<podcast:value type="lightning" method="keysend"><podcast:valueRecipient name="Tom" type="node" address="abc" split="95"/><podcast:valueRecipient name="App" type="node" address="def" split="5" fee="true"/></podcast:value>
<podcast:podroll><podcast:remoteItem feedGuid="g-1" feedUrl="https://y.test/feed"/><podcast:remoteItem feedGuid="g-2"/></podcast:podroll>
<item><title><![CDATA[Rock & Roll]]></title><guid>one</guid><pubDate>Fri, 18 Dec 2026 08:00:00 GMT</pubDate><link>javascript:alert(1)</link>
<description>short</description><content:encoded><![CDATA[<p>Long <b>notes</b></p>]]></content:encoded>
<enclosure url="https://x.test/1.mp3?a=1&amp;b=2" length="123" type="audio/mpeg"/><itunes:duration>1:02:03</itunes:duration>
<podcast:transcript url="https://x.test/1.vtt" type="text/vtt"/><podcast:chapters url="https://x.test/1.json" type="application/json+chapters"/></item>
<item><title>Trailer</title><itunes:episodeType>trailer</itunes:episodeType><enclosure url="https://x.test/t.mp3"/></item>
<item><title>Video</title><enclosure url="https://x.test/v.mp4" type="video/mp4"/></item>
<item><title>No audio</title></item></channel></rss>`;

test('reads a real-world feed: entities, CDATA, value splits, podroll', () => {
  const f = plain(E.parseFeed(FEED));
  assert.equal(f.show.title, 'Tom & Jo\u2019s Show');
  assert.equal(f.show.categories, 'society & culture, documentary');
  assert.equal(f.episodes.length, 1, 'trailers, video and items without audio are skipped');
  const e = f.episodes[0];
  assert.equal(e.title, 'Rock & Roll');
  assert.equal(e.audioUrl, 'https://x.test/1.mp3?a=1&b=2');
  assert.equal(e.durationSec, 3723);
  assert.equal(e.description, '<p>Long <b>notes</b></p>');
  assert.equal(e.link, '', 'non-web links are dropped');
  assert.equal(e.fundingUrl, 'https://x.test/give');
  assert.equal(e.value.recipients.length, 2);
  assert.deepEqual(f.podroll, [{ feedUrl: 'https://y.test/feed', guid: 'g-1' }, { feedUrl: '', guid: 'g-2' }]);
  assert.equal(E.parseFeed('<html><body>404</body></html>'), null);
});

test('topics match whole words, and * matches any ending', () => {
  const c = E.compileTopics([{ name: 'ai', keywords: 'AI, robot*' }, { name: 'blank', keywords: '' }]);
  assert.equal(c.length, 1);
  assert.ok(E.matchTopics(c, { title: 'The AI boom' }).ai);
  assert.ok(E.matchTopics(c, { title: 'Robotics today' }).ai);
  assert.equal(E.matchTopics(c, { title: 'He said it rained in Spain' }).ai, undefined);
});

const PICK = { p: { features: { bias: 1, 'topic:history': 1, 'topic:war': 0.5, 'show:a': 1, 'len:over90': 1 } } };
const learn = (...signals) => {
  const m = E.fitModel(E.buildObservations(PICK, signals.map((s) => ({ pick: 'p', ...(typeof s === 'string' ? { signal: s } : s) }))), {});
  return (f) => E.weightOf(m, f);
};

test('a reason moves the blame to the right place', () => {
  const plainNo = learn('dislike');
  const check = (signal, blamed, spared) => {
    const w = learn('dislike', signal);
    assert.ok(w(blamed) < plainNo(blamed) - 0.03, `${signal} blames ${blamed} more`);
    assert.ok(w(spared) > plainNo(spared), `${signal} goes easier on ${spared}`);
  };
  check('not_show', 'show:a', 'topic:history');
  check('not_topic', 'topic:history', 'show:a');
  check('too_long', 'len:over90', 'topic:history');
});

test('the latest verdict wins, and a verdict outranks listening progress', () => {
  assert.equal(learn('dislike', 'like')('topic:history'), learn('like')('topic:history'));
  assert.equal(learn('like', { signal: 'left', value: '0.05' })('show:a'), learn('like')('show:a'));
  assert.equal(learn({ signal: 'finished' }, 'ignored')('show:a'), learn({ signal: 'finished' })('show:a'));
  assert.ok(learn('like', 'follow')('show:a') > learn('like')('show:a'));
  assert.ok(Math.abs(learn('ignored')('show:a')) < Math.abs(learn('dislike')('show:a')) / 2, 'silence is a faint no');
});

test('what settles a pick', () => {
  assert.deepEqual(['like', 'dislike', 'heard', 'follow', 'finished', 'left', 'guest', 'nonsense'].map((s) => E.settlesPick(s)),
    [true, true, true, true, true, false, false, false]);
});

const cand = (id, feed, o = {}) => ({
  episode: { guid: id, audioUrl: `https://x.test/${id}`, title: id, published: o.published ?? NOW - DAY },
  show: { feedUrl: feed, categories: o.categories || '', status: o.status || '', source: 'seed' }, features: { bias: 1, ['show:' + feed]: 1 }
});
const opts = (o) => ({ rng: seeded(1), now: NOW, showCooldown: 2, newsMaxAgeDays: 7, seen: {}, ...o });

test('never picks seen, followed, blocked or stale news episodes', () => {
  const m = E.fitModel([], {});
  const pool = [cand('seen', 'a'), cand('mine', 'b', { status: 'followed' }), cand('no', 'c', { status: 'blocked' }),
    cand('old', 'd', { categories: 'news, politics', published: NOW - 8 * DAY }), cand('ok', 'e', { published: NOW - 900 * DAY })];
  for (let i = 0; i < 50; i++) assert.equal(E.drawPick(pool, m, [], opts({ rng: seeded(i), seen: { seen: true } })).episode.guid, 'ok');
  assert.equal(E.drawPick(pool.slice(0, 4), m, [], opts({ seen: { seen: true } })), null);
});

test('a show rests after a pick, unless it is all there is', () => {
  const m = E.fitModel([], {}), recent = [{ feedUrl: 'a', features: {} }];
  for (let i = 0; i < 50; i++) assert.equal(E.drawPick([cand('1', 'a'), cand('2', 'b')], m, recent, opts({ rng: seeded(i) })).show.feedUrl, 'b');
  assert.equal(E.drawPick([cand('1', 'a')], m, recent, opts()).episode.guid, '1');
});

test('sampling has the spread the maths promises', () => {
  const m = E.fitModel([{ x: { 'topic:a': 1 }, y: 1, w: 1 }], {}), rng = seeded(4), xs = [];
  for (let i = 0; i < 20000; i++) xs.push(E.sampleTaste(m, rng, 1)('topic:a'));
  const mean = xs.reduce((a, b) => a + b) / xs.length, v = xs.reduce((a, b) => a + (b - mean) ** 2, 0) / xs.length;
  const precision = 1 / 0.35 ** 2 + 1 / 0.25;
  assert.ok(Math.abs(mean - 4 / precision) < 0.01);
  assert.ok(Math.abs(v - 1 / precision) < 0.005);
});

test('OPML import and feed identity', () => {
  assert.deepEqual(plain(E.parseOpml('<outline text="Group"><outline text="A &amp; B" xmlUrl="https://a.test/f"/></outline>')), [{ feedUrl: 'https://a.test/f', title: 'A & B' }]);
  assert.equal(E.feedKey('http://www.a.test/feed/'), E.feedKey('https://A.test/feed'));
});
