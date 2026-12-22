// Joins the engine, the app and a taste profile into the one file you paste into Google Apps Script.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const own = join(here, 'profile.private.js');
const profile = process.argv[2] || (existsSync(own) ? own : join(here, 'profile.example.js'));
const out = process.argv[3] || join(here, 'dist', 'EagerToDiscover.gs');
const parts = [profile, join(here, 'src/Engine.js'), join(here, 'src/App.js')].map((f) => readFileSync(f, 'utf8'));
mkdirSync(dirname(out), { recursive: true });
writeFileSync(out, `// Eager to Discover. Copyright 2026 Michael Scott Eger. GPL-3.0-only.\n\n${parts.join('\n')}`);
console.log(`Built ${out} with ${profile}`);
