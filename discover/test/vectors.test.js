// The Android app has its own copy of this engine, in Kotlin (domain/suggest/TasteEngine.kt).
// This writes down what the engine here answers, and the Android tests must get the same.
// If you change the engine on purpose, refresh the file with
//   UPDATE_FIXTURE=1 npm test
// and then change TasteEngine.kt to match.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import { load, seeded } from './load.js';

const FIXTURE = new URL('../../android/app/src/test/resources/taste_vectors.json', import.meta.url);
const E = load(['src/Engine.js']);
const DAY = 86400000, NOW = 100 * DAY;

const topics = [
  { name: 'history', keywords: 'history, historian*, ancient, civil war' },
  { name: 'science', keywords: 'science, scientist*, physics' },
  { name: 'crime', keywords: 'true crime, murder*' },
  { name: 'food', keywords: 'food, chef*, cooking' }
];
const shows = [
  ['h.example/1', 'Ancient History Hour', 'history, society', 'Historians on empires.'],
  ['s.example/2', 'Lab Notes', 'science, education', 'Physics &amp; more, with working scientists.'],
  ['c.example/3', 'Cold Trail', 'true crime', 'A murder a week.'],
  ['f.example/4', 'Kitchen Table', 'arts, food', 'Chefs talk cooking.'],
  ['n.example/5', 'Morning Brief', 'news, daily', 'The day in ten minutes.'],
  ['m.example/6', 'Odds & Ends', '', '']
].map(([feedUrl, title, categories, description]) => ({ feedUrl, title, categories, description }));
const titles = ['The Civil War, part 2', 'A chef joins us to talk food science', 'Murder in ancient Rome', 'Nothing in particular', 'Interview: a physicist on cooking'];
const notes = ['<p>Historians, historians &amp; one <b>scientist</b>.</p><script>murder</script>', 'Cooking, chefs and food.', '', 'We mention history once.'];

const episodes = shows.flatMap((show, s) => titles.map((title, t) => ({
  show, episode: {
    guid: `e${s}-${t}`, audioUrl: `https://cdn.example/${s}-${t}.mp3`, title, description: notes[(s + t) % notes.length],
    durationSec: [0, 900, 2000, 4000, 7200][(s * 2 + t) % 5], published: NOW - ((s + t) % 4) * 5 * DAY, fundingUrl: (s + t) % 3 ? '' : 'https://fund.example'
  }
})));

const strip = (x) => Object.fromEntries(Object.entries(x).filter(([k]) => !k.startsWith('src:')));

test('the Android copy of the engine is tested against what this one answers', () => {
  const compiled = E.compileTopics(topics), priors = { 'topic:history': 0.4, 'topic:food': 0.4 };
  const pool = episodes.map((c) => ({ ...c, features: strip(E.episodeFeatures(c.episode, c.show, compiled)) }));
  const signals = ['like', 'dislike', 'not_topic', 'not_show', 'too_long', 'heard', 'follow', 'finished', 'left', 'left', 'like', 'left'];
  const fractions = { 8: 0.05, 9: 0.4, 11: 0.95 };
  const events = signals.map((signal, i) => ({ pick: pool[i * 2].episode.guid, signal, value: i in fractions ? fractions[i] : '' }));
  events.push({ pick: pool[0].episode.guid, signal: 'not_topic', value: '' }); // a change of mind
  events.push({ pick: pool[2].episode.guid, signal: 'finished', value: '' }); // outranked by the verdict
  const picks = Object.fromEntries(pool.map((c) => [c.episode.guid, { features: c.features }]));
  const obs = E.buildObservations(picks, events), model = E.fitModel(obs, priors);
  const weights = Object.fromEntries([...new Set(pool.flatMap((c) => Object.keys(c.features)))].map((f) => [f, E.weightOf(model, f)]));

  // A run of draws, each remembering the ones before it
  const r = seeded(42), random = [], rng = () => { const v = r(); random.push(v); return v; };
  const seen = {}, recent = [], draws = [];
  for (let i = 0; i < 12; i++) {
    const c = E.drawPick(pool, model, recent, { rng, now: NOW, showCooldown: 6, newsMaxAgeDays: 7, seen });
    draws.push({ id: c.episode.guid, expected: c.expected, wildcard: c.wildcard, why: c.why });
    seen[c.episode.guid] = true;
    recent.unshift({ feedUrl: c.show.feedUrl, features: c.features });
  }
  const text = JSON.stringify({ now: NOW, topics, priors, events, weights, random, draws, pool: pool.map(({ episode, show, features }) => ({ episode, show, features })) }, null, 1) + '\n';
  if (process.env.UPDATE_FIXTURE) writeFileSync(FIXTURE, text);
  assert.equal(readFileSync(FIXTURE, 'utf8'), text);
});
