// The Android tests read a feed made by this engine. If the format changes, refresh their copy with
//   UPDATE_FIXTURE=1 npm test
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import { load } from './load.js';

const FIXTURE = new URL('../../android/app/src/test/resources/suggestion_feed.xml', import.meta.url);
const E = load(['src/Engine.js']);

const pick = {
  id: 'ab12cd34', pickedAt: Date.parse('2026-12-20T12:00:00Z'), why: 'Matches your interest in history.',
  show: { title: 'Example Show', feedUrl: 'https://show.example/feed.xml' },
  episode: {
    title: 'Salt & Empire', link: 'https://show.example/1', audioUrl: 'https://cdn.show.example/1.mp3?a=1&b=2', audioType: 'audio/mpeg', audioBytes: 123,
    durationSec: 3723, published: Date.parse('2026-12-18T08:00:00Z'), description: `<p>${'Original notes. '.repeat(700)}</p>`, image: 'https://show.example/art.jpg',
    fundingUrl: 'https://show.example/support', transcripts: [{ url: 'https://show.example/1.vtt', type: 'text/vtt' }],
    chapters: { url: 'https://show.example/1.json', type: 'application/json+chapters' },
    value: { type: 'lightning', method: 'keysend', recipients: [{ name: 'Host', type: 'node', address: 'abc', split: '100' }] }
  }
};

test('the Android app is tested against the feed this engine really writes', () => {
  const xml = E.renderFeed({ title: 'Eager to Discover', link: 'https://example.com', description: 'Test', author: 'Test', guid: 'g' }, [pick],
    (p) => (s) => `https://script.google.com/macros/s/EXAMPLE/exec?a=r&p=${p.id}&t=TOKEN-_1&s=${s}`) + '\n';
  if (process.env.UPDATE_FIXTURE) writeFileSync(FIXTURE, xml);
  assert.equal(readFileSync(FIXTURE, 'utf8'), xml);
});
