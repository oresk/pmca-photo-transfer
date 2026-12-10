#!/usr/bin/env node
/**
 * Captures every screen of the web UI into docs/screens/.
 *
 * Drives headless Chrome over CDP with no dependencies (Node 22+ has WebSocket).
 * Run the simulator first (tools/run-host.sh or tools/dev.sh), then:
 *
 *   node tools/screens.mjs                # all screens
 *   node tools/screens.mjs grid viewer    # only the ones whose name matches
 *
 * The screenshots are the review surface: one file per state, named so that the
 * order in the folder is the order in the app.
 */

import { execFileSync, spawn } from 'node:child_process';
import { mkdirSync, readdirSync, renameSync, writeFileSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';

const PORT = Number(process.env.CDP_PORT || 9333);
const BASE = process.env.BASE || 'http://127.0.0.1:8080';
const OUT = new URL('../docs/screens/', import.meta.url).pathname;
const CHROME = process.env.CHROME || 'google-chrome';

// ImageMagick, if it is around: screenshots are 2x on the wire (they are a
// phone's screen) and are written at 1x with a 256-colour palette, which is
// four to eight times smaller and still sharp on the page. Without it the raw
// captures are kept, at ~20x the repository size, so it is a soft dependency.
const MAGICK = has('convert') && has('montage');

function has(command) {
  try {
    execFileSync('sh', ['-c', 'command -v ' + command], { stdio: 'ignore' });
    return true;
  } catch (e) {
    return false;
  }
}

/** 780x1688 TrueColor -> 390x844 PNG8: 1.9 MB -> 180 KB */
function shrink(file) {
  if (!MAGICK) return;
  const tmp = file + '.tmp';
  execFileSync('convert', [file, '-resize', '50%',
    // Floyd-Steinberg rather than the default: 256 colours on a sky gradient
    // bands without it, and a dithered palette is smaller than truecolour
    '-dither', 'FloydSteinberg', '-colors', '256', '-depth', '8',
    'PNG8:' + tmp]);
  renameSync(tmp, file);
}

// a phone, which is what this thing is for
const PHONE = { width: 390, height: 844, deviceScaleFactor: 2, mobile: true };
const DESKTOP = { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false };

const only = process.argv.slice(2);

// ---------------------------------------------------------------- chrome ---

const chrome = spawn(CHROME, [
  '--headless=new',
  `--remote-debugging-port=${PORT}`,
  `--user-data-dir=/tmp/photo-transfer-shots-${PORT}`,
  '--no-first-run',
  '--no-default-browser-check',
  '--hide-scrollbars',
  '--disable-gpu',
  'about:blank',
], { stdio: 'ignore' });
process.on('exit', () => chrome.kill());

async function debuggerUrl() {
  for (let i = 0; i < 100; i++) {
    try {
      const list = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
      const page = list.find(t => t.type === 'page');
      if (page) return page.webSocketDebuggerUrl;
    } catch (e) {
      // port not up yet
    }
    await sleep(150);
  }
  throw new Error('chrome never opened its debugging port');
}

const ws = new WebSocket(await debuggerUrl());
await new Promise(r => ws.addEventListener('open', r, { once: true }));

let seq = 0;
const waiting = new Map();
ws.addEventListener('message', ev => {
  const m = JSON.parse(ev.data);
  const p = waiting.get(m.id);
  if (!p) return;
  waiting.delete(m.id);
  if (m.error) p.reject(new Error(`${p.method}: ${m.error.message}`));
  else p.resolve(m.result);
});

function send(method, params = {}) {
  return new Promise((resolve, reject) => {
    const id = ++seq;
    waiting.set(id, { resolve, reject, method });
    ws.send(JSON.stringify({ id, method, params }));
  });
}

async function evaluate(expression, awaitPromise = false) {
  const r = await send('Runtime.evaluate', { expression, awaitPromise, returnByValue: true });
  if (r.exceptionDetails) throw new Error(r.exceptionDetails.text);
  return r.result && r.result.value;
}

// ---------------------------------------------------------------- helpers ---

let shotCount = 0;
const failures = [];

/** Poll until the page reports the state, rather than guessing with a sleep. */
async function waitFor(expression, timeout = 15000) {
  const until = Date.now() + timeout;
  while (Date.now() < until) {
    const ok = await evaluate('!!(' + expression + ')').catch(() => false);
    if (ok) return true;
    await sleep(100);
  }
  return false;
}

/** Assert the page is actually in the state this screen is meant to show. */
async function is(what, expression) {
  const ok = await evaluate('!!(' + expression + ')').catch(() => false);
  if (!ok) failures.push('not in state: ' + what);
  return ok;
}

async function shoot(name) {
  const { data } = await send('Page.captureScreenshot', { format: 'png' });
  const missing = failures.splice(0);
  missing.forEach(m => console.log('  ! ' + name + ': ' + m));
  const file = OUT + name + '.png';
  writeFileSync(file, Buffer.from(data, 'base64'));
  shrink(file);
  shotCount++;
  console.log('  ' + name + '.png');
}

function wanted(name) {
  return only.length === 0 || only.some(o => name.includes(o));
}

async function theme(value) {
  await send('Emulation.setEmulatedMedia', {
    features: [{ name: 'prefers-color-scheme', value }],
  });
}

async function viewport(v) {
  await send('Emulation.setDeviceMetricsOverride', v);
}

/** Load the page and wait until `ready` is true, or give up politely. */
async function open(ready = "document.querySelectorAll('.tile img').length > 3", timeout = 20000) {
  await send('Page.navigate', { url: BASE + '/?s=' + Date.now() });
  await sleep(300);
  const until = Date.now() + timeout;
  while (Date.now() < until) {
    try {
      if (await evaluate(ready)) return true;
    } catch (e) {
      // mid-navigation
    }
    await sleep(150);
  }
  return false;
}

/** Thumbnails fade in over 220 ms; a screenshot taken mid-fade looks washed out. */
async function settle(ms = 1200) {
  await sleep(ms);
}

async function click(selector) {
  return evaluate(`(function(){
    const el = document.querySelector(${JSON.stringify(selector)});
    if (!el) return 0;
    el.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    return 1;
  })()`);
}

/** Run a snippet before every new document, until removed. */
async function preload(source) {
  const { identifier } = await send('Page.addScriptToEvaluateOnNewDocument', { source });
  return identifier;
}
async function unpreload(identifier) {
  await send('Page.removeScriptToEvaluateOnNewDocument', { identifier });
}

async function dev(name) {
  await evaluate(`fetch('/__dev/scenario?name=${name}').then(r => r.text())`, true);
  await evaluate(`fetch('/__dev/scenario?name=${name}').then(r => r.text())`, true);
}

// ----------------------------------------------------------------- screens ---

mkdirSync(OUT, { recursive: true });
await send('Page.enable');
await viewport(PHONE);
// a document on the target origin, so /__dev/… works even when a single screen
// is captured on its own
await send('Page.navigate', { url: BASE + '/' });
await sleep(400);
await evaluate("try { localStorage.clear(); } catch (e) {}");
await send('Page.navigate', { url: BASE + '/?s=prime' });
await sleep(600);

console.log('capturing into docs/screens/');

// the grid, both themes
if (wanted('grid-dark')) {
  await theme('dark');
  await open();
  await is('.tile rendered', "document.querySelectorAll('.tile').length > 4");
  await settle();
  await shoot('01-grid-dark');
}

if (wanted('grid-light')) {
  await theme('light');
  await open();
  await is('.tile rendered', "document.querySelectorAll('.tile').length > 4");
  await settle();
  await shoot('02-grid-light');
}

// scrolled so a day label is stuck under the filters
if (wanted('grid-stuck')) {
  await theme('dark');
  await open();
  await evaluate(`(function(){
    const h = document.querySelectorAll('.day h2');
    const target = h[2] || h[h.length - 1];
    window.scrollTo(0, target.getBoundingClientRect().top + window.scrollY - 40);
    return 1;
  })()`);
  await sleep(600);
  await is('a day label stuck under the filters', `(function(){
    const f = document.getElementById('filters').getBoundingClientRect().bottom;
    return [...document.querySelectorAll('.day h2')].some(h => {
      const r = h.getBoundingClientRect();
      return Math.abs(r.top - f) < 3;
    });
  })()`);
  await shoot('03-grid-stuck-label');
}

// grouping switched off
if (wanted('grid-flat')) {
  await theme('light');
  await open();
  await click('#group');
  await sleep(500);
  await is('no day labels', "document.querySelectorAll('.day h2').length === 0");
  await settle();
  await shoot('04-grid-flat');
}

// the gold "new" filter - only offered when something is newer than last look
if (wanted('filter-new')) {
  await theme('dark');
  const seed = await preload(`try { localStorage.setItem('phototransfer.lastSeen', String(Date.now() - 90 * 864e5)); } catch (e) {}`);
  await open();
  await unpreload(seed);
  await sleep(500);
  await click('#filters button.new');
  await sleep(700);
  await is('the new filter is on', "/new/i.test((document.querySelector('#filters button.on')||{}).textContent || '')");
  await settle();
  await shoot('05-filter-new');
  await evaluate(`try { localStorage.removeItem('phototransfer.lastSeen'); } catch (e) {}`);
}

// the same page on the smallest phone still in use
if (wanted('small')) {
  await viewport({ width: 320, height: 568, deviceScaleFactor: 2, mobile: true });
  await theme('dark');
  await open();
  await sleep(600);
  await is('.tile rendered', "document.querySelectorAll('.tile').length > 4");
  await settle();
  await shoot('06-grid-small-phone');
  await evaluate(`document.querySelector('.tile').scrollIntoView({ block: 'center' })`);
  await sleep(300);
  await viewport(PHONE);
}

// the viewer, both themes
if (wanted('viewer-dark')) {
  await theme('dark');
  await open();
  await click('.tile:nth-of-type(2), .tile');
  await sleep(1900);
  await is('the viewer is open with a picture', "!document.getElementById('viewer').hidden && document.getElementById('shot').naturalWidth > 0");
  await shoot('07-viewer-dark');
}

if (wanted('viewer-light')) {
  await theme('light');
  await open();
  await click('.tile:nth-of-type(2), .tile');
  await sleep(1900);
  await is('the viewer is open with a picture', "!document.getElementById('viewer').hidden && document.getElementById('shot').naturalWidth > 0");
  await shoot('08-viewer-light');
}

// the photo on its own, chrome hidden
if (wanted('viewer-bare')) {
  await theme('dark');
  await open();
  await click('.tile');
  await sleep(1700);
  await evaluate(`document.getElementById('viewer').classList.add('bare')`);
  await sleep(600);
  await is('the viewer is bare', "document.getElementById('viewer').classList.contains('bare')");
  await is('and has a picture', "document.getElementById('shot').naturalWidth > 0");
  await shoot('09-viewer-photo-only');
}

// the skeleton, before the listing arrives
if (wanted('loading')) {
  await theme('dark');
  await dev('latency&ms=2500');
  await send('Page.navigate', { url: BASE + '/?s=' + Date.now() });
  // the simulator delays even the HTML in this scenario, so poll for the state
  await waitFor("document.querySelectorAll('.tile.waiting').length > 0", 20000);
  await is('still waiting for the listing',
    "document.querySelectorAll('.tile img').length === 0 && document.querySelectorAll('.tile.waiting').length > 0");
  await shoot('10-loading');
  await dev('ok');
}

// an empty card
if (wanted('notice-empty')) {
  await theme('light');
  await dev('empty');
  await evaluate(`fetch('/api/files?refresh=1').then(r => r.text())`, true);
  await open("!document.getElementById('notice').hidden", 20000);
  await sleep(400);
  await is('the empty-card notice is up', "!document.getElementById('notice').hidden");
  await shoot('11-notice-empty-card');
  await dev('ok');
}

// the card will not read
if (wanted('notice-fail')) {
  await theme('dark');
  await dev('fail');
  await evaluate(`fetch('/api/files?refresh=1').then(r => r.text())`, true);
  await open("!document.getElementById('notice').hidden", 40000);
  await sleep(400);
  await is('the failed-card notice is up', "!document.getElementById('notice').hidden");
  await shoot('12-notice-card-failed');
  await dev('ok');
}

// a toast over the grid
if (wanted('toast')) {
  await theme('dark');
  await open();
  await evaluate(`(function(){
    const t = document.getElementById('toast');
    t.textContent = 'No preview for this file \u2014 use Original';
    t.hidden = false;
    return 1;
  })()`);
  await sleep(300);
  await is('the toast is visible', "!document.getElementById('toast').hidden");
  await settle();
  await shoot('13-toast');
}

// sharing on a secure origin (localhost counts), where the button exists
if (wanted('share')) {
  await theme('light');
  // headless desktop Chrome has no Web Share API; a phone does. Stand one up so
  // the screen shows what an actual phone renders.
  const stub = await preload(`try { Object.defineProperty(navigator, 'share', { value: function () { return Promise.resolve(); }, configurable: true }); } catch (e) {}`);
  await open();
  await unpreload(stub);
  await click('.tile');
  await sleep(1900);
  await is('the share button is offered', "document.getElementById('share') && !document.getElementById('share').hidden");
  await shoot('14-viewer-share');
}

// and on a laptop
if (wanted('desktop')) {
  await viewport(DESKTOP);
  await theme('light');
  await open();
  await is('a desktop grid', "document.querySelectorAll('.tile').length > 4");
  await settle();
  await shoot('15-desktop-grid');
  await evaluate(`document.querySelectorAll('.tile')[1].click()`);
  await sleep(1800);
  await shoot('16-desktop-viewer');
  await viewport(PHONE);
}

// one image with every state on it, for the README and for reviewing a change
if (MAGICK && shotCount > 0) {
  const tiles = readdirSync(OUT).filter(f => /^\d\d-.*\.png$/.test(f)).sort()
    .map(f => OUT + f);
  execFileSync('montage', [...tiles,
    '-tile', '4x', '-geometry', '+8+8', '-background', '#17191c',
    '-dither', 'FloydSteinberg', '-colors', '256', '-depth', '8',
    'PNG8:' + OUT + 'contact-sheet.png']);
  console.log('  contact-sheet.png');
}

console.log(`${shotCount} screens in docs/screens/`);
ws.close();
chrome.kill();
process.exit(shotCount === 0 ? 1 : 0);
