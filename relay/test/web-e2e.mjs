// The website against a local relay, in real browser engines (Playwright's Chromium and WebKit), with a scripted
// "Pixel" that owns the group. Run from relay/:
//   PLAYWRIGHT=/tmp/cbweb/node_modules/playwright-core node test/web-e2e.mjs [--shots DIR]
// It starts its own wrangler dev on a free port with throwaway state, and prints PASS/FAIL per case.
import { randomBytes, randomUUID } from 'node:crypto';
import { readFile, writeFile, mkdtemp, mkdir, rm } from 'node:fs/promises';
import { resolve } from 'node:path';
import { spawn } from 'node:child_process';
import { deflateSync } from 'node:zlib';
import { createRequire } from 'node:module';
import net from 'node:net';
import WebSocket from 'ws';
import * as C from '../web/crypto.js';

const require = createRequire(import.meta.url);
const { chromium, webkit } = require(process.env.PLAYWRIGHT || 'playwright-core');
const shotsAt = process.argv.includes('--shots') ? process.argv[process.argv.indexOf('--shots') + 1] : null;
const results = []; let failed = 0;
const check = (name, ok, detail = '') => { results.push([name, !!ok, detail]); if (!ok) failed++; console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail ? ' · ' + detail : ''}`); };
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function until(predicate, timeout = 8000, step = 50) { const start = Date.now(); for (;;) { const v = await predicate(); if (v) return v; if (Date.now() - start > timeout) return false; await sleep(step); } }

// ---------- local relay ----------
const server = net.createServer(); await new Promise(r => server.listen(0, '127.0.0.1', r)); const port = server.address().port; await new Promise(r => server.close(r));
const base = 'http://127.0.0.1:' + port, setup = randomBytes(32).toString('base64url');
await mkdir('.test-state', { recursive: true }); const stateDir = await mkdtemp('.test-state/web-');
const config = JSON.parse(await readFile('wrangler.jsonc', 'utf8')); config.main = resolve('src/worker.js'); config.assets.directory = resolve('web');
await writeFile(stateDir + '/wrangler.json', JSON.stringify(config)); await writeFile(stateDir + '/.dev.vars', 'SETUP_SECRET=' + setup + '\n', { mode: 0o600 });
let workerLog = '';
const child = spawn(process.execPath, ['node_modules/wrangler/bin/wrangler.js', 'dev', '--config', stateDir + '/wrangler.json', '--port', String(port), '--persist-to', stateDir + '/data'], { stdio: ['ignore', 'pipe', 'pipe'], env: { ...process.env, WRANGLER_SEND_METRICS: 'false' } });
child.stdout.on('data', b => workerLog += b); child.stderr.on('data', b => workerLog += b);
if (!await until(async () => { try { return (await fetch(base + '/health')).ok; } catch { return false; } }, 30000, 200)) { console.log(workerLog); process.exit(1); }

// ---------- the scripted Pixel (group owner) ----------
const group = randomUUID(), keyRaw = randomBytes(32), key = await C.importKey(new Uint8Array(keyRaw));
const pixel = { id: randomUUID(), token: randomBytes(32).toString('base64url'), name: 'Pixel 11 Pro' };
let clock = 0;
const H = d => ({ 'Content-Type': 'application/json', Authorization: 'Bearer ' + d.token, 'X-Device': d.id, 'X-Group': group });
async function req(path, method = 'GET', body, who = pixel, extra = {}) {
  const r = await fetch(base + path, { method, headers: { ...H(who), ...extra }, body: body === undefined ? undefined : JSON.stringify(body) });
  return { status: r.status, body: await r.json().catch(() => ({})) };
}
await req('/v1/create', 'POST', { ...pixel, group }, pixel, { Authorization: 'Bearer ' + setup });
async function emit(kind, clip, payload, opts = {}) {
  const header = { v: opts.v || 1, group, id: randomUUID(), origin: pixel.id, clip, kind, clock: ++clock };
  if (opts.blob) header.blob = opts.blob;
  const envelope = await C.seal(key, header, { name: pixel.name, ...payload });
  const r = await req('/v1/events', 'POST', { envelope, live: opts.live ?? true });
  if (r.status >= 300) throw new Error('emit ' + kind + ' ' + JSON.stringify(r.body));
  return envelope;
}
const copy = (text, clip = randomUUID()) => emit('copy', clip, { text }).then(() => clip);
// A pixel's socket that understands deletions, to see what the browser sends.
const heard = [];
function listen() {
  const ws = new WebSocket(base.replace('http', 'ws') + '/v1/socket?after=0&images=1&order=1&deletes=1', { headers: H(pixel) });
  ws.on('message', async d => { const m = JSON.parse(d.toString()); if (m.type === 'event') { const p = await C.open(key, m.envelope); clock = Math.max(clock, m.envelope.clock); heard.push({ ...m, payload: p }); } });
  ws.on('error', () => {});
  return ws;
}
async function invite() {
  const id = randomUUID(), secret = randomBytes(32).toString('base64url');
  const r = await req('/v1/invite', 'POST', { id, token: secret });
  const code = C.b64u(new TextEncoder().encode(JSON.stringify({ v: 1, url: base, group, key: C.b64u(new Uint8Array(keyRaw)), invite: id, secret, expires: r.body.expires })));
  return 'clipboard://pair#' + code;
}
function png(w, h, rgb) {
  const crcTable = [...Array(256)].map((_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; return c >>> 0; });
  const crc = buf => { let c = 0xffffffff; for (const b of buf) c = crcTable[(c ^ b) & 255] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; };
  const chunk = (type, data) => { const len = Buffer.alloc(4); len.writeUInt32BE(data.length); const td = Buffer.concat([Buffer.from(type), data]); const c = Buffer.alloc(4); c.writeUInt32BE(crc(td)); return Buffer.concat([len, td, c]); };
  const ihdr = Buffer.alloc(13); ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 2;
  const raw = Buffer.alloc((w * 3 + 1) * h); for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) { const o = y * (w * 3 + 1) + 1 + x * 3; raw[o] = (rgb[0] + x) & 255; raw[o + 1] = (rgb[1] + y) & 255; raw[o + 2] = rgb[2]; }
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr), chunk('IDAT', deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}
async function copyImage(bytes) {
  const blob = randomUUID(), sha256 = await C.sha256(bytes);
  const image = { blob, mime: 'image/png', size: bytes.length, sha256, width: 160, height: 90 };
  const nonce = randomBytes(12);
  const sealed = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: new TextEncoder().encode(`clipboard-image-v1|${group}|${blob}`) }, key, bytes));
  const r = await fetch(base + '/v1/images/' + blob, { method: 'PUT', headers: { ...H(pixel), 'Content-Type': 'application/octet-stream' }, body: Buffer.concat([nonce, Buffer.from(sealed)]) });
  if (r.status >= 300) throw new Error('image upload ' + r.status);
  const clip = randomUUID(); await emit('copy', clip, { text: '', image }, { v: 2, blob });
  return { clip, image };
}

// ---------- seed history like Rohit's ----------
const texts = {
  hindi: 'नमस्ते, कल मिलते हैं 🙏 हिंदी में पता: 12 गली नंबर 4',
  code: 'function add(a, b) {\n  return a + b; // sum\n}\n\nconsole.log(add(2, 3));',
  html: '<img src=x onerror="window.__xss=1"><script>window.__xss=2</script> & "quotes"',
  link: 'https://example.com/path?q=clipboard&x=1',
  long: ('Long note line. '.repeat(40) + '\n').repeat(30),
  emoji: '🎉🔥 Party at 8 · 👨‍👩‍👧‍👦 family emoji',
};
const ids = {};
for (let i = 0; i < 40; i++) await copy('Older copy number ' + i);
for (const [k, v] of Object.entries(texts)) ids[k] = await copy(v);
const pic = await copyImage(png(160, 90, [200, 60, 120]));
const pinA = await copy('Wi-Fi password: purple-elephant-42'), pinB = await copy('Home address: 221B Baker Street'), pinC = await copy('Passport number X1234567');
await emit('pin', pinA, { text: 'Wi-Fi password: purple-elephant-42', label: 'Wi-Fi' });
await emit('pin', pinB, { text: 'Home address: 221B Baker Street', label: 'Home' });
await emit('pin', pinC, { text: 'Passport number X1234567' });
await emit('order', group, { text: '', order: [pinB, pinC, pinA] }, { v: 4 });
const pixelSocket = listen(); await sleep(300);

const browserChromium = await chromium.launch({ executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', headless: true });
const desktop = await browserChromium.newContext({ viewport: { width: 1280, height: 820 }, permissions: ['clipboard-read', 'clipboard-write'] });
const page = await desktop.newPage();
let removing = false;
const pageErrors = []; page.on('pageerror', e => pageErrors.push(String(e))); page.on('console', m => { if (m.type() === 'error' && !/ERR_INTERNET_DISCONNECTED/.test(m.text()) && !(removing && /status of 401/.test(m.text()))) pageErrors.push(m.text()); });
const shot = async (p, name) => { if (shotsAt) await p.screenshot({ path: `${shotsAt}/${name}.png` }); };
const devicesCount = async () => (await req('/v1/devices')).body.devices.length;
const state = (p = page) => p.evaluate(() => ({ screen: window.__clipboard.screen, ready: window.__clipboard.ready, clips: window.__clipboard.model.clips.size, outbox: window.__clipboard.outbox }));
const listTexts = (p = page) => p.$$eval('#list li.clip', lis => lis.map(li => (li.querySelector('.label')?.textContent || '') + '|' + (li.querySelector('.text')?.textContent || (li.querySelector('img,.shot') ? '[picture]' : ''))));

try {
  // ---------- pairing ----------
  await page.goto(base + '/');
  check('a fresh browser opens on the pairing screen', await until(() => page.$('#pairCode')));
  await page.fill('#pairCode', 'not a code'); await page.click('form.pair button[type=submit]');
  check('a wrong code says so', await until(async () => /isn't a pairing code/.test(await page.textContent('.error'))));
  const before = await devicesCount();
  const code = await invite();
  await page.goto(base + '/#pair=' + code.split('#')[1]);
  check('a link with the code fills it in and clears it from the address bar', await until(async () => (await page.inputValue('#pairCode')).length > 100 && !page.url().includes('pair=')));
  await page.fill('#pairName', 'Chrome on Mac (test)');
  await shot(page, '01-pair');
  await page.click('form.pair button[type=submit]');
  check('pairing opens the clips', await until(async () => (await state()).ready, 10000));
  check('the browser took one slot', await devicesCount() === before + 1, `${before} → ${await devicesCount()}`);
  const listed = (await req('/v1/devices')).body.devices.find(d => d.name === 'Chrome on Mac (test)');
  check('the Pixel sees it as a browser', listed?.kind === 'web');
  const used = await (async () => { await page.goto(base + '/'); return true; })();
  void used;
  // ---------- what it shows ----------
  await until(async () => (await state()).ready, 10000);
  const pinnedRows = await listTexts();
  check('opens on Pinned, in the group\'s order, with names', pinnedRows.join('\n') === ['Home|Home address: 221B Baker Street', '|Passport number X1234567', 'Wi-Fi|Wi-Fi password: purple-elephant-42'].join('\n'), pinnedRows.join(' / '));
  await shot(page, '02-pinned');
  await page.click('.tabs button[data-tab=recent]');
  const recentRows = await listTexts();
  check('Recent is newest first and leaves pins out', recentRows[0] === '|[picture]' && recentRows[1].startsWith('|' + texts.emoji.slice(0, 5)) && !recentRows.some(r => r.includes('Baker')), recentRows.slice(0, 3).join(' / '));
  check('every copy is there once', recentRows.length === 40 + Object.keys(texts).length + 1, String(recentRows.length));
  check('text that looks like HTML shows as text, nothing runs', await page.evaluate(() => window.__xss === undefined) && recentRows.some(r => r.includes('<img src=x')) && !(await page.$('#list li img:not(.shot)')));
  check('the picture loads and is decrypted', await until(() => page.evaluate(() => { const i = document.querySelector('#list img.shot'); return i && i.complete && i.naturalWidth === 160; })));
  await shot(page, '03-recent');
  // ---------- copy ----------
  const row = k => `#list li[data-id="${ids[k]}"]`;
  await page.click(`${row('code')} button.copy`);
  check('Copy puts the exact text on the clipboard (multiline code)', await until(async () => (await page.evaluate(() => navigator.clipboard.readText())) === texts.code));
  await page.click(`${row('hindi')} button.copy`);
  check('Hindi and emoji copy exactly', await until(async () => (await page.evaluate(() => navigator.clipboard.readText())) === texts.hindi));
  await page.click(`#list li[data-id="${pic.clip}"] button.copy`);
  check('a picture copies as an image', await until(() => page.evaluate(async () => { const items = await navigator.clipboard.read(); return items.some(i => i.types.includes('image/png')); })));
  // ---------- reading in full ----------
  await page.click(`${row('long')} .body`);
  const pre = await page.textContent('.detail pre');
  check('the preview shows the whole long text beside the list', pre === texts.long && await page.isVisible('#list'));
  await shot(page, '04-detail-long');
  await page.click(`${row('link')} .body`);
  check('a link gets Open link, which opens safely', (await page.getAttribute('.detail a.button', 'rel')) === 'noopener noreferrer');
  // ---------- search ----------
  await page.fill('#search', 'गली');
  check('search finds Hindi', (await listTexts()).length === 1);
  await page.fill('#search', 'wi-fi');
  check('search covers pins and names from any tab', (await listTexts())[0]?.startsWith('Wi-Fi|'));
  await page.fill('#search', 'zzzz-nothing');
  check('no results says so', /No clips match/.test(await page.textContent('#list')));
  await page.fill('#search', '');
  // ---------- live ----------
  const liveClip = await copy('Copied on the Pixel just now');
  check('a copy on the Pixel shows at the top within a second or two', await until(async () => (await listTexts())[0] === '|Copied on the Pixel just now', 3000));
  await copy('Copied on the Pixel just now', liveClip);
  await sleep(500);
  check('copied again it stays one card', (await listTexts()).filter(r => r.includes('just now')).length === 1);
  // ---------- send ----------
  heard.length = 0;
  await page.fill('#sendText', 'Sent from the browser ✓\nline two');
  await page.click('form.send button');
  check('Send reaches the Pixel as a live copy with the exact text', await until(() => heard.find(m => m.envelope.kind === 'copy' && m.payload.text === 'Sent from the browser ✓\nline two' && m.live === true)));
  check('the sent text shows in Recent once', await until(async () => (await listTexts()).filter(r => r.includes('Sent from the browser')).length === 1));
  heard.length = 0;
  await page.fill('#sendText', 'here: ' + (await invite()).replace('clipboard://pair#', base + '/#pair='));
  await page.click('form.send button'); await sleep(600);
  check('a pairing link pasted into Send is refused, never sent', /pairing code/.test(await page.textContent('#toast')) && !heard.some(m => m.envelope.kind === 'copy'));
  await page.fill('#sendText', '');
  // ---------- pin, name, arrange, unpin from the browser ----------
  heard.length = 0;
  await page.click(`${row('emoji')} .body`); await page.click('.detail button:has-text("Pin")');
  check('Pin goes to the Pixel', await until(() => heard.find(m => m.envelope.kind === 'pin' && m.envelope.clip === ids.emoji)));
  await page.click('.tabs button[data-tab=pinned]');
  check('a new pin goes on top', (await listTexts())[0].includes('Party at 8'));
  page.once('dialog', d => d.accept('Party'));
  await page.click(`#list li[data-id="${ids.emoji}"] .body`); await page.click('.detail button:has-text("Name")');
  check('Name reaches the Pixel with the label', await until(() => heard.find(m => m.envelope.kind === 'pin' && m.payload.label === 'Party')));
  heard.length = 0;
  await page.click('.detail button:has-text("Move down")');
  const order = await until(() => heard.find(m => m.envelope.kind === 'order'));
  check('Move down sends the new order', order && order.payload.order[1] === ids.emoji, order ? order.payload.order.join(',') : '');
  // drag: the last pin to the top
  heard.length = 0;
  const rowsBefore = await page.$$('#list li.clip');
  const last = rowsBefore[rowsBefore.length - 1], first = rowsBefore[0];
  const lastId = await last.getAttribute('data-id');
  const gb = await (await last.$('.grip')).boundingBox(), fb = await first.boundingBox();
  await page.mouse.move(gb.x + gb.width / 2, gb.y + gb.height / 2); await page.mouse.down();
  for (let i = 1; i <= 12; i++) await page.mouse.move(gb.x + gb.width / 2, gb.y + (fb.y + 4 - gb.y) * i / 12);
  await page.mouse.up();
  const dragOrder = await until(() => heard.find(m => m.envelope.kind === 'order'));
  check('dragging a pin to the top sends that order', dragOrder && dragOrder.payload.order[0] === lastId);
  check('and the list shows it there', (await page.getAttribute('#list li.clip', 'data-id')) === lastId);
  await shot(page, '05-arranged');
  heard.length = 0;
  await page.click(`#list li[data-id="${ids.emoji}"] .body`); await page.click('.detail button:has-text("Unpin")');
  check('Unpin goes to the Pixel', await until(() => heard.find(m => m.envelope.kind === 'unpin' && m.envelope.clip === ids.emoji)));
  // ---------- changes from the Pixel while reading ----------
  await page.click(`#list li[data-id="${pinB}"] .body`);
  await emit('pin', pinB, { text: 'Home address: 221B Baker Street', label: 'Home (old)' });
  check('a rename on the Pixel shows while reading it', await until(async () => (await page.textContent('.detail h2')) === 'Home (old)'));
  await emit('order', group, { text: '', order: [pinA, pinC, pinB] }, { v: 4 });
  check('an order from the Pixel rearranges the list', await until(async () => (await page.getAttribute('#list li.clip', 'data-id')) === pinA));
  await emit('unpin', pinC, { text: 'Passport number X1234567' });
  check('an unpin on the Pixel moves it out of Pinned', await until(async () => !(await page.$(`#list li[data-id="${pinC}"]`))));
  // ---------- delete everywhere ----------
  await page.click('.tabs button[data-tab=recent]');
  heard.length = 0;
  page.once('dialog', d => d.accept());
  await page.click(`${row('html')} .body`); await page.click('.detail button:has-text("Delete everywhere")');
  check('Delete everywhere reaches the Pixel', await until(() => heard.find(m => m.envelope.kind === 'delete' && m.envelope.clip === ids.html && m.payload.text === texts.html)));
  check('and leaves the list', !(await page.$(row('html'))));
  check('it says Deleted only once the relay has it', await until(async () => /Deleted on every device/.test(await page.textContent('#toast'))));
  page.once('dialog', d => d.dismiss());
  await page.click(`${row('link')} .body`); await page.click('.detail button:has-text("Delete everywhere")');
  await sleep(400);
  check('Cancel keeps it', !!(await page.$(row('link'))) && !heard.some(m => m.envelope.clip === ids.link && m.envelope.kind === 'delete'));
  heard.length = 0;
  await page.click('.tabs button[data-tab=pinned]');
  page.once('dialog', d => d.accept());
  await page.click(`#list li[data-id="${pinA}"] .body`); await page.click('.detail button:has-text("Delete everywhere")');
  check('deleting a pin unpins it first, then deletes', await until(() => heard.findIndex(m => m.envelope.kind === 'unpin' && m.envelope.clip === pinA) >= 0 && heard.findIndex(m => m.envelope.kind === 'delete' && m.envelope.clip === pinA) > heard.findIndex(m => m.envelope.kind === 'unpin' && m.envelope.clip === pinA)));
  // ---------- reload, second tab ----------
  const slots = await devicesCount();
  await page.reload();
  check('reloading keeps the pairing and shows the same clips', await until(async () => (await state()).ready, 10000) && !(await page.$(row('html'))) && !!(await page.$('#list li.clip, #list .empty')));
  check('reloading takes no new slot', await devicesCount() === slots);
  const second = await desktop.newPage(); second.on('pageerror', e => pageErrors.push('tab2 ' + e));
  await second.goto(base + '/');
  check('a second tab says Clipboard is open in another tab', await until(async () => (await state(second)).screen === 'elsewhere'));
  await shot(second, '06-second-tab');
  await second.click('button:has-text("Use it here")');
  check('Use it here moves the live connection to that tab', await until(async () => (await state(second)).ready && (await state(page)).screen === 'elsewhere', 10000));
  await sleep(3000);
  check('no tab keeps knocking the other offline', (await state(second)).ready && (await state(page)).screen === 'elsewhere' && await devicesCount() === slots);
  await page.click('button:has-text("Use it here")');
  await until(async () => (await state(page)).ready, 10000);
  await second.close();
  // ---------- offline and back ----------
  await desktop.setOffline(true);
  await page.evaluate(() => window.dispatchEvent(new Event('offline')));
  const offlineClips = [];
  for (let i = 0; i < 3; i++) offlineClips.push(await copy('While the browser was offline ' + i));
  // Offline, Delete refuses instead of saying Deleted and losing it with the tab (review 2026-12-09).
  await until(async () => !(await state()).ready, 10000);
  let asked = false; const ask = d => { asked = true; d.dismiss(); }; page.on('dialog', ask);
  await page.click('.tabs button[data-tab=recent]');
  await page.click(`${row('link')} .body`); await page.click('.detail button:has-text("Delete everywhere")');
  check('offline, Delete says so and keeps the clip', await until(async () => /offline/.test(await page.textContent('#toast'))) && !!(await page.$(row('link'))) && !asked);
  page.off('dialog', ask);
  const unload = () => page.evaluate(() => { const e = new Event('beforeunload', { cancelable: true }); dispatchEvent(e); return e.defaultPrevented; });
  check('closing the tab with nothing waiting doesn\'t ask', !(await unload()));
  await page.fill('#sendText', 'Sent while offline'); await page.keyboard.press(process.platform === 'darwin' ? 'Meta+Enter' : 'Control+Enter');
  check('closing the tab with a change still waiting asks first', await until(async () => (await state()).outbox > 0) && await unload());
  heard.length = 0;
  await sleep(1500);
  await desktop.setOffline(false);
  await page.evaluate(() => window.dispatchEvent(new Event('online')));
  await page.click('.tabs button[data-tab=recent]');
  check('what was sent offline goes once back online', await until(() => heard.find(m => m.envelope.kind === 'copy' && m.payload.text === 'Sent while offline'), 40000));
  check('after a drop it catches up, each copy once', await until(async () => { const r = await listTexts(); return offlineClips.every((_, i) => r.filter(x => x === '|While the browser was offline ' + i).length === 1); }, 40000));
  // ---------- copying blocked, picture expired ----------
  await page.evaluate(() => { navigator.clipboard.writeText = () => Promise.reject(new Error('blocked')); document.execCommand = () => false; });
  await page.click(`${row('code')} button.copy`);
  check('when the browser blocks copying it says so and selects the text', await until(async () => /blocked copying/.test(await page.textContent('#toast')) && (await page.evaluate(() => getSelection().toString())) === texts.code));
  // ---------- removed from the Pixel ----------
  const me = (await req('/v1/devices')).body.devices.find(d => d.kind === 'web');
  removing = true; // from here a last request with the revoked pass is expected to get 401
  await req('/v1/devices/remove', 'POST', { id: me.id });
  check('removed on the Pixel, the page signs out within seconds', await until(async () => (await state()).screen === 'removed', 8000));
  await shot(page, '07-removed');
  await page.reload();
  check('and it forgot the pairing', await until(() => page.$('#pairCode')));
  // ---------- sign out from the page ----------
  await page.fill('#pairCode', await invite()); await page.click('form.pair button[type=submit]');
  await until(async () => (await state()).ready, 10000);
  const withBrowser = await devicesCount();
  page.once('dialog', d => d.accept());
  await page.click('#devicesButton');
  check('Devices lists every device with this browser marked', /this browser/.test(await page.textContent('dialog')) && /Pixel 11 Pro/.test(await page.textContent('dialog')));
  await shot(page, '08-devices');
  await page.click('dialog button:has-text("Sign this browser out")');
  check('Sign out frees the slot and returns to pairing', await until(async () => await devicesCount() === withBrowser - 1 && !!(await page.$('#pairCode'))));
  const usedCode = await invite();
  await page.fill('#pairCode', usedCode); await page.click('form.pair button[type=submit]'); await until(async () => (await state()).ready, 10000);
  const otherCtx = await browserChromium.newContext(); const again = await otherCtx.newPage(); await again.goto(base + '/');
  await again.waitForSelector('#pairCode'); await again.fill('#pairCode', usedCode); await again.click('form.pair button[type=submit]');
  check('a used code is refused in another browser', await until(async () => /already used/.test(await again.textContent('.error'))));
  await otherCtx.close();
  check('no page errors in Chromium', pageErrors.length === 0, pageErrors.slice(0, 3).join(' | '));
} catch (e) { check('desktop run finished', false, e.stack); }

// ---------- phone sizes in WebKit (iPhone) and Chromium (Oppo, Fold) ----------
const wk = await webkit.launch();
for (const [name, engine, viewport] of [['iPhone', wk, { width: 390, height: 844 }], ['Fold folded', browserChromium, { width: 344, height: 882 }], ['Fold open', browserChromium, { width: 673, height: 841 }], ['Oppo', browserChromium, { width: 412, height: 915 }]]) {
  try {
    const ctx = await engine.newContext({ viewport, isMobile: engine !== wk ? true : undefined, hasTouch: true, deviceScaleFactor: 2 });
    const p = await ctx.newPage(); const errs = []; p.on('pageerror', e => errs.push(String(e)));
    await p.goto(base + '/#pair=' + (await invite()).split('#')[1]);
    await p.waitForSelector('#pairCode'); await p.click('form.pair button[type=submit]');
    const ok = await until(async () => (await state(p)).ready, 15000);
    check(`${name}: pairs and opens`, ok);
    if (shotsAt) await p.screenshot({ path: `${shotsAt}/10-${name.replace(/ /g, '-')}-list.png` });
    await p.click('.tabs button[data-tab=recent]');
    await p.locator(`#list li[data-id="${ids.long}"] .body`).tap();
    const covers = async () => { const b = await (await p.$('#detail')).boundingBox(); return b && b.x <= 0 && b.y <= 0 && b.width >= viewport.width && b.height >= viewport.height; };
    check(`${name}: tapping a clip opens it full screen with Back`, await until(() => p.isVisible('.detail .back')) && await covers());
    const copyButton = await p.$('.detail .actions button.primary');
    const box = await copyButton.boundingBox();
    check(`${name}: Copy is on screen in the preview`, box && box.y >= 0 && box.y + box.height <= viewport.height && box.x + box.width <= viewport.width);
    const overflow = await p.evaluate(() => document.documentElement.scrollWidth > innerWidth + 1);
    check(`${name}: nothing spills sideways`, !overflow);
    if (shotsAt) await p.screenshot({ path: `${shotsAt}/11-${name.replace(/ /g, '-')}-detail.png` });
    await p.tap('.detail .back');
    check(`${name}: Back returns to the list`, await until(() => p.isVisible('#list')));
    check(`${name}: no page errors`, errs.length === 0, errs.join(' | '));
    const meNow = (await req('/v1/devices')).body.devices.filter(d => d.kind === 'web');
    for (const d of meNow) await req('/v1/devices/remove', 'POST', { id: d.id });
    await ctx.close();
  } catch (e) { check(`${name} run finished`, false, e.stack); }
}

// ---------- a full history: 2000 events ----------
try {
  for (let i = 0; i < 1900; i++) await emit('copy', randomUUID(), { text: 'Bulk copy ' + i + ' ' + 'x'.repeat(200) }, { live: false });
  const ctx = await browserChromium.newContext({ viewport: { width: 1280, height: 820 } });
  const p = await ctx.newPage();
  await p.goto(base + '/#pair=' + (await invite()).split('#')[1]); await p.waitForSelector('#pairCode');
  const t0 = Date.now(); await p.click('form.pair button[type=submit]');
  const ok = await until(async () => (await state(p)).ready, 30000);
  const took = Date.now() - t0;
  await p.click('.tabs button[data-tab=recent]');
  const shown = await p.$$eval('#list li.clip', l => l.length);
  check('2000 events load and show (first 300, then Show all)', ok && shown === 300 && await p.isVisible('button.more'), `${took} ms to open, ${shown} rows`);
  await ctx.close();
} catch (e) { check('bulk run finished', false, e.stack); }

await wk.close(); await browserChromium.close(); pixelSocket.close();
child.kill('SIGTERM'); await sleep(500); await rm(stateDir, { recursive: true, force: true });
console.log(`\n${results.length - failed}/${results.length} passed`);
process.exit(failed ? 1 : 0);
