import { test } from 'node:test';
import assert from 'node:assert/strict';
import { run } from './simulation.js';

const LISTENERS = 60;
const late = (mode) => {
  let hits = 0;
  for (let s = 0; s < LISTENERS; s++) hits += run(s, mode).slice(30).reduce((a, b) => a + b, 0);
  return hits / (LISTENERS * 30);
};

test('after 30 ratings, picks land far more often than chance, and reasons do no harm', () => {
  const random = late('random'), thumbs = late('thumbs'), reasons = late('reasons');
  assert.ok(thumbs > random + 0.15, `thumbs ${thumbs} vs random ${random}`);
  assert.ok(reasons > thumbs - 0.02, `reasons ${reasons} vs thumbs ${thumbs}`);
});
