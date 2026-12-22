// Loads the Apps Script files the way Google does: as globals in one shared scope.
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

export function load(files, globals = {}) {
  const ctx = vm.createContext({ console, ...globals });
  for (const f of files) vm.runInContext(readFileSync(new URL(`../${f}`, import.meta.url), 'utf8'), ctx, { filename: f });
  return ctx;
}

/** Repeatable random numbers (mulberry32), so a failing run can be replayed. */
export function seeded(a) {
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** Objects made inside the vm have foreign prototypes, which deepEqual rejects. */
export const plain = (o) => JSON.parse(JSON.stringify(o));
