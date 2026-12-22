// Small stand-ins for the Google services App.js uses. They copy the behaviour that matters here:
// '@' cells keep text, a leading "=" becomes a formula, locks can't nest, cells cap at 50,000 characters.
import { createHmac, randomUUID } from 'node:crypto';
import { gunzipSync } from 'node:zlib';
import { load } from './load.js';

class Sheet {
  constructor(name) { this.name = name; this.cells = []; this.maxRows = 1000; }
  getName() { return this.name; }
  getMaxRows() { return this.maxRows; }
  insertRowsAfter(_, n) { this.maxRows += n; }
  getLastRow() { let n = this.cells.length; while (n && !(this.cells[n - 1] || []).some((v) => v !== '' && v != null)) n--; return n; }
  setFrozenRows() {}
  hideSheet() { this.hidden = true; }
  appendRow(r) { this.cells[this.getLastRow()] = r.slice(); }
  getRange(row, col, rows = 1, cols = 1) {
    if (row + rows - 1 > this.maxRows) throw new Error('out of bounds');
    const self = this;
    const put = (r, c, v) => {
      if (typeof v === 'string' && v.length > 50000) throw new Error('cell too long');
      if (typeof v === 'string' && v[0] === '=') throw new Error('became a formula: ' + v);
      (self.cells[r] ||= [])[c] = v;
    };
    return {
      setNumberFormat() { return this; },
      getValues: () => Array.from({ length: rows }, (_, i) => Array.from({ length: cols }, (_, j) => self.cells[row - 1 + i]?.[col - 1 + j] ?? '')),
      setValues(v) {
        if (v.length !== rows || v.some((r) => r.length !== cols)) throw new Error('wrong shape');
        v.forEach((r, i) => r.forEach((x, j) => put(row - 1 + i, col - 1 + j, x)));
        return this;
      },
      setValue(v) { put(row - 1, col - 1, v); return this; },
      clearContent() { for (let i = 0; i < rows; i++) for (let j = 0; j < cols; j++) if (self.cells[row - 1 + i]) self.cells[row - 1 + i][col - 1 + j] = ''; return this; }
    };
  }
}

/** web: {url: string | Buffer | Error}. clock: {now}. */
export function google({ files, web = {}, clock = { now: Date.now() }, url = 'https://script.google.com/macros/s/TEST/exec' }) {
  const props = {}, sheets = [], triggers = [], fetched = [];
  let locked = false;
  const answer = (u) => {
    fetched.push(u);
    const body = web[u];
    if (body instanceof Error) throw body;
    return {
      getResponseCode: () => (body === undefined ? 404 : 200),
      getContentText: () => String(body ?? 'not found'),
      getBlob: () => ({ bytes: body, type: '', setContentType(t) { this.type = t; return this; } })
    };
  };
  const book = {
    getUrl: () => 'https://docs.google.com/spreadsheets/d/SHEET', getId: () => 'SHEET',
    getSheetByName: (n) => sheets.find((s) => s.name === n) || null,
    insertSheet: (n) => { const s = new Sheet(n); sheets.push(s); return s; },
    deleteSheet: (s) => sheets.splice(sheets.indexOf(s), 1)
  };
  const store = {
    getProperty: (k) => props[k] ?? null,
    setProperty: (k, v) => { props[k] = String(v); },
    setProperties: (o) => Object.assign(props, o)
  };
  const FakeDate = class extends Date { constructor(...a) { a.length ? super(...a) : super(clock.now); } static now() { return clock.now; } };
  const html = (content) => ({ content, setTitle(t) { this.title = t; return this; }, addMetaTag() { return this; } });
  const ctx = load(files, {
    Date: FakeDate, console: { log() {}, warn() {} },
    PropertiesService: { getScriptProperties: () => store },
    SpreadsheetApp: { create: () => { book.insertSheet('Sheet1'); return book; }, openById: () => book, flush() {} },
    ScriptApp: {
      getProjectTriggers: () => triggers, getService: () => ({ getUrl: () => url }),
      newTrigger: (fn) => ({ timeBased: () => ({ everyHours: () => ({ create: () => triggers.push({ getHandlerFunction: () => fn }) }) }) })
    },
    LockService: { getScriptLock: () => ({ waitLock() { if (locked) throw new Error('lock taken twice'); locked = true; }, releaseLock() { locked = false; } }) },
    UrlFetchApp: { fetch: answer, fetchAll: (r) => r.map((x) => answer(x.url)) },
    Utilities: {
      getUuid: randomUUID, computeHmacSha256Signature: (v, k) => createHmac('sha256', k).update(v).digest(),
      base64EncodeWebSafe: (b) => Buffer.from(b).toString('base64').replace(/\+/g, '-').replace(/\//g, '_'),
      ungzip: (b) => { if (b.type !== 'application/x-gzip') throw new Error('ungzip needs a gzip blob'); return { getDataAsString: () => gunzipSync(b.bytes).toString('utf8') }; }
    },
    HtmlService: { createHtmlOutput: html },
    ContentService: { MimeType: { RSS: 'rss', JSON: 'json' }, createTextOutput: (content) => ({ content, setMimeType(t) { this.type = t; return this; } }) }
  });
  return { ctx, props, book, triggers, fetched, clock, get: (parameter) => ctx.doGet({ parameter }), post: (parameter) => ctx.doPost({ parameter }) };
}
