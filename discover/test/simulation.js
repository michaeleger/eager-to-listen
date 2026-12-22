// A made-up listener with fixed hidden tastes, to check that the tool learns them.
import { load, seeded } from './load.js';

export const E = load(['src/Engine.js']);
const DAY = 86400000, TOPICS = ['history', 'tech', 'media', 'health', 'crime', 'sport', 'business', 'comedy'];

export function listener(seed) {
  const r = seeded(seed), g = () => E.gaussian(r);
  const topic = Object.fromEntries(TOPICS.map((t) => [t, g() * 0.6]));
  const shows = Array.from({ length: 60 }, (_, i) => ({
    feedUrl: `s${i}`, source: 'catalog', categories: '', host: g() * 0.45, topics: [TOPICS[i % 8], TOPICS[Math.floor(r() * 8)]]
  }));
  return { topic, shows, r };
}

/** mode: 'random' | 'thumbs' | 'reasons'. Returns a list of 1 (liked) or 0. */
export function run(seed, mode, rounds = 60) {
  const { topic, shows, r } = listener(seed), rng = seeded(seed + 999), noise = seeded(seed + 5000);
  const picks = {}, events = [], recent = [], results = [], seen = {};
  let n = 0;
  for (let t = 0; t < rounds; t++) {
    const pool = Array.from({ length: 80 }, () => {
      const show = shows[Math.floor(r() * shows.length)], x = { bias: 1, ['show:' + show.feedUrl]: 1, 'src:catalog': 1 };
      show.topics.forEach((k) => { x['topic:' + k] = 0.7; });
      const id = 'e' + n++;
      return { episode: { guid: id, audioUrl: id, published: 0 }, show, features: x };
    });
    const c = mode === 'random' ? pool[Math.floor(rng() * pool.length)]
      : E.drawPick(pool, E.fitModel(E.buildObservations(picks, events), {}), recent, { rng, now: DAY, showCooldown: 6, newsMaxAgeDays: 7, seen });
    const fit = c.show.topics.reduce((s, k) => s + 0.7 * topic[k], 0), liked = fit + c.show.host + E.gaussian(noise) * 0.3 > 0;
    results.push(liked ? 1 : 0);
    picks[c.episode.guid] = { features: c.features };
    recent.unshift({ feedUrl: c.show.feedUrl, features: c.features });
    const signal = liked ? 'like' : mode === 'reasons' ? (fit > c.show.host ? 'not_show' : 'not_topic') : 'dislike';
    events.push({ pick: c.episode.guid, signal });
  }
  return results;
}

if (process.argv[1]?.endsWith('simulation.js')) {
  console.log('Share of picks liked, 100 made-up listeners\n');
  console.log('picks    random  thumbs  with reasons');
  const runs = Object.fromEntries(['random', 'thumbs', 'reasons'].map((m) => [m, Array.from({ length: 100 }, (_, s) => run(s, m))]));
  for (const [a, b] of [[0, 10], [10, 20], [20, 40], [40, 60]]) {
    const share = (m) => runs[m].reduce((t, r) => t + r.slice(a, b).reduce((x, y) => x + y, 0), 0) / (100 * (b - a));
    console.log(`${a + 1}-${b}`.padEnd(9) + Object.keys(runs).map((m) => (share(m) * 100).toFixed(0).padStart(5) + '%').join('  '));
  }
}
