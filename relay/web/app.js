import { importKey, open, seal, openImage, parseInvite, token, uuid, unb64u, textBytes, isCode, MAX_TEXT } from './crypto.js';
import { Model, cleanLabel } from './model.js';

// ---------- small helpers ----------
const $ = (sel, root = document) => root.querySelector(sel);
function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null || v === false) continue;
    if (k === 'class') node.className = v;
    else if (k === 'text') node.textContent = v;
    else if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
    else if (k === 'dataset') Object.assign(node.dataset, v);
    else node.setAttribute(k, v === true ? '' : v);
  }
  for (const c of children.flat()) if (c !== null && c !== undefined && c !== false) node.append(c.nodeType ? c : document.createTextNode(String(c)));
  return node;
}
const ICON = {
  copy: '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="8" y="8" width="12" height="12" rx="2.5"/><path d="M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2"/></svg>',
  pin: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M9 4h6l-1 6 4 4H6l4-4z"/><path d="M12 14v6"/></svg>',
  grip: '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="9" cy="7" r="1.4"/><circle cx="15" cy="7" r="1.4"/><circle cx="9" cy="12" r="1.4"/><circle cx="15" cy="12" r="1.4"/><circle cx="9" cy="17" r="1.4"/><circle cx="15" cy="17" r="1.4"/></svg>',
};
function icon(name) { const s = el('span', { class: 'icon' }); s.innerHTML = ICON[name]; return s; }
function ago(time) {
  if (!time) return '';
  const s = Math.max(0, (Date.now() - time) / 1000);
  if (s < 45) return 'just now';
  if (s < 3600) return Math.round(s / 60) + ' min ago';
  if (s < 86400) return Math.round(s / 3600) + ' h ago';
  if (s < 86400 * 7) return Math.round(s / 86400) + ' d ago';
  return new Date(time).toLocaleDateString(undefined, { day: 'numeric', month: 'short' });
}
let toastTimer;
function toast(text, kind = '') {
  const t = $('#toast'); t.textContent = text; t.className = 'toast show ' + kind;
  clearTimeout(toastTimer); toastTimer = setTimeout(() => { t.className = 'toast'; }, kind === 'error' ? 6000 : 2600);
}
function deviceName() {
  const ua = navigator.userAgent;
  const browser = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'Browser';
  const where = /iPhone/.test(ua) ? 'iPhone' : /iPad/.test(ua) ? 'iPad' : /Android/.test(ua) ? 'Android' : /Mac OS X/.test(ua) ? 'Mac' : /Windows/.test(ua) ? 'Windows' : /Linux/.test(ua) ? 'Linux' : '';
  return (browser + (where ? ' on ' + where : '')).slice(0, 60);
}

// ---------- saved pairing (IndexedDB; the key is stored as a key this page can use but never read) ----------
const DB = 'clipboard-web';
function db() {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB, 1);
    req.onupgradeneeded = () => req.result.createObjectStore('kv');
    req.onsuccess = () => resolve(req.result); req.onerror = () => reject(req.error);
  });
}
async function kv(mode, fn) {
  const d = await db();
  return new Promise((resolve, reject) => {
    const tx = d.transaction('kv', mode), req = fn(tx.objectStore('kv'));
    tx.oncomplete = () => { d.close(); resolve(req?.result); }; tx.onerror = () => { d.close(); reject(tx.error); };
  });
}
const loadPairing = () => kv('readonly', s => s.get('pairing'));
const savePairing = value => kv('readwrite', s => s.put(value, 'pairing'));
const clearPairing = () => kv('readwrite', s => s.delete('pairing'));

// ---------- state ----------
let me = null;          // {url, group, id, token, name, key: CryptoKey, clock}
let model = new Model();
let socket = null, ready = false, everReady = false, failures = 0, reconnectTimer = 0, pingTimer = 0, chain = Promise.resolve();
let leader = false, releaseLead = null, screen = 'loading';
let tab = 'pinned', query = '', selected = null, showAll = false, dragging = null, renderQueued = false, tabChosen = false;
const outbox = [];      // envelopes waiting to reach the relay: {envelope, live, what}
let flushing = false;
const images = new Map(); // blob -> {state: 'loading'|'ready'|'gone'|'error', url}
let imageSlots = 0; const imageWaiting = [];
const channel = 'BroadcastChannel' in window ? new BroadcastChannel('clipboard-web') : null;

// ---------- relay ----------
async function api(path, method = 'GET', body) {
  const res = await fetch(path, {
    method, cache: 'no-store', credentials: 'omit',
    headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + me.token, 'X-Device': me.id, 'X-Group': me.group },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  let data = {}; try { data = await res.json(); } catch { /* empty */ }
  if (!res.ok) { const err = new Error(data.error || 'relay_' + res.status); err.status = res.status; err.reason = data.error; throw err; }
  return data;
}
function setStatus() {
  const s = $('#status'); if (!me || screen !== 'home') { s.hidden = true; return; }
  s.hidden = false;
  const waiting = outbox.length ? ` · ${outbox.length} waiting to send` : '';
  s.className = 'status ' + (ready ? 'on' : 'off');
  $('.words', s).textContent = (ready ? 'Live' : everReady ? 'Reconnecting…' : 'Connecting…') + waiting;
}
async function connect() {
  if (!me || socket || !leader || screen === 'removed') return;
  clearTimeout(reconnectTimer); setStatus();
  let ticket;
  try { ticket = (await api('/v1/ticket', 'POST', {})).ticket; }
  catch (e) { if (e.status === 401 || e.status === 403) return removed(); return retry(); }
  if (!leader || socket) return;
  const url = location.origin.replace(/^http/, 'ws') + `/v1/socket?ticket=${encodeURIComponent(ticket)}&after=${model.cursor}&images=1&order=1&deletes=1`;
  const ws = new WebSocket(url); socket = ws; ready = false;
  const opened = Date.now();
  ws.onmessage = ev => { if (socket !== ws) return; const text = ev.data; if (text === 'pong') return; chain = chain.then(() => message(JSON.parse(text))).catch(err => { console.error('Clipboard: message failed', err); if (socket === ws) ws.close(4100, 'Retry'); }); };
  ws.onclose = ev => {
    if (socket !== ws) return;
    socket = null; ready = false; clearInterval(pingTimer); setStatus();
    if (ev.code === 4003 || ev.code === 4001) return removed();
    if (ev.code === 4000) return; // replaced by this same browser in another place: the lock keeps one tab live
    if (Date.now() - opened > 30000) failures = 0;
    retry();
  };
  ws.onopen = () => { clearInterval(pingTimer); pingTimer = setInterval(() => { try { ws.send('ping'); } catch { /* closed */ } }, 45000); };
}
// The browser knows at once when the network goes: the page stops claiming Live (and Delete waits), instead of
// finding out only when the socket dies. Back online, it reconnects straight away.
addEventListener('offline', () => { if (!socket) return; disconnect(); setStatus(); queueRender(); retry(); });
addEventListener('online', () => { if (!me || socket || !leader) return; failures = 0; clearTimeout(reconnectTimer); connect(); });
function retry() {
  if (!leader || !me) return;
  clearTimeout(reconnectTimer);
  const delay = Math.min(30000, 1000 * 2 ** Math.min(failures++, 5));
  reconnectTimer = setTimeout(connect, document.hidden ? Math.max(delay, 5000) : delay);
}
function disconnect() {
  clearTimeout(reconnectTimer); clearInterval(pingTimer);
  if (socket) { const ws = socket; socket = null; try { ws.close(1000, 'Done'); } catch { /* closed */ } }
  ready = false;
}
async function openRow(row, snapshot) {
  if (row.envelope.group !== me.group) throw new Error('Wrong clipboard group');
  let payload;
  try { payload = await open(me.key, row.envelope); }
  catch (e) { console.warn('Clipboard: skipped an unreadable item', e); if (!snapshot && row.seq > model.cursor) model.cursor = row.seq; return; }
  model.apply(row.envelope, payload, { seq: row.seq, time: row.time || 0, snapshot });
}
async function message(m) {
  if (m.type === 'devices') { model.devices = m.devices || []; queueRender(); return; }
  if (m.type === 'snapshot' || m.type === 'batch') {
    for (const row of m.events || []) { if (m.type === 'batch' && row.seq <= model.cursor) continue; await openRow(row, m.type === 'snapshot'); }
    if (everReady) queueRender();
    return;
  }
  if (m.type === 'event') {
    if (m.seq <= model.cursor) return;
    const isNew = !model.clips.has(m.envelope.clip) && m.envelope.kind === 'copy';
    await openRow({ seq: m.seq, time: m.time || m.sentAt || Date.now(), envelope: m.envelope }, false);
    if (isNew && m.envelope.origin !== me.id) fresh.add(m.envelope.clip);
    queueRender(); acknowledge(); return;
  }
  if (m.type === 'ready') {
    if (m.head > model.cursor) model.cursor = m.head;
    ready = true; failures = 0;
    if (!everReady) { everReady = true; if (!tabChosen) tab = model.pinned().length ? 'pinned' : 'recent'; }
    acknowledge(); flush(); show('home');
  }
}
const fresh = new Set();
let ackTimer = 0;
function acknowledge() {
  clearTimeout(ackTimer);
  ackTimer = setTimeout(() => { if (ready && me) api('/v1/ack', 'POST', { cursor: model.cursor }).catch(() => {}); }, 1500);
}
/** Seals and queues one change; it is applied here at once and goes to the relay in order. Returns `{ accepted }`, a
 * promise that settles true once the relay has it, false if it refused it (wrapped, so awaiting send() itself never
 * waits for the relay). */
async function send(kind, clip, payload, { v = 1, blob, live = false, what = 'change' } = {}) {
  const header = { v, group: me.group, id: uuid(), origin: me.id, clip, kind, clock: model.nextClock() };
  if (blob) header.blob = blob;
  const envelope = await seal(me.key, header, { ...payload, name: me.name });
  // A deletion made here takes what is shown now (time 0: whatever its time); the relay's echo judges the rest.
  model.apply(envelope, { ...payload, name: me.name }, { seq: 0, time: kind === 'delete' ? 0 : Date.now() });
  me.clock = model.clock; savePairing(me).catch(() => {});
  let done; const accepted = new Promise(resolve => { done = resolve; });
  outbox.push({ envelope, live, what, done }); setStatus(); queueRender(); flush();
  return { accepted };
}
// A change still waiting for the relay lives only in this tab: closing it would lose it, so the browser asks first.
addEventListener('beforeunload', e => { if (outbox.length) { e.preventDefault(); e.returnValue = ''; } });
async function flush() {
  if (flushing || !ready) return;
  flushing = true;
  try {
    while (outbox.length && ready) {
      const item = outbox[0];
      try { await api('/v1/events', 'POST', { envelope: item.envelope, live: item.live }); outbox.shift(); item.done?.(true); }
      catch (e) {
        if (e.status === 401 || e.status === 403) { removed(); return; }
        if (e.status >= 400 && e.status < 500) {
          outbox.shift(); item.done?.(false);
          toast(e.reason === 'pinned' ? 'Not deleted: it is pinned on your devices. Unpin it first.' :
            e.reason === 'image_missing' ? 'That picture has expired on the relay, so it can\'t be pinned. Copy it again on the phone.' :
            e.reason === 'pin_limit' ? 'Your devices already share 500 pins, the most they can.' : `Your ${item.what} wasn't accepted (${e.reason || e.status}).`, 'error');
          resync(); return;
        }
        break; // offline or relay trouble: it stays queued and goes on the next connection
      }
    }
  } finally { flushing = false; setStatus(); }
}
/** Starts again from the relay's own history, dropping changes it refused. */
function resync() { const clock = model.clock; model = new Model(); model.observe(clock); everReady = everReady && true; disconnect(); connect(); }
async function removed() {
  clearTimeout(ackTimer); disconnect(); for (const item of outbox) item.done?.(false); outbox.length = 0; me = null; model = new Model();
  try { await clearPairing(); } catch { /* storage gone already */ }
  channel?.postMessage({ type: 'signed-out' });
  show('removed');
}

// ---------- pictures ----------
function picture(info) {
  let entry = images.get(info.blob);
  if (entry) return entry;
  entry = { state: 'loading', url: null }; images.set(info.blob, entry);
  const run = async () => {
    try {
      const res = await fetch('/v1/images/' + info.blob, { cache: 'no-store', credentials: 'omit', headers: { 'Authorization': 'Bearer ' + me.token, 'X-Device': me.id, 'X-Group': me.group } });
      if (res.status === 404) { entry.state = 'gone'; return; }
      if (!res.ok) throw new Error('image ' + res.status);
      const plain = await openImage(me.key, me.group, info, new Uint8Array(await res.arrayBuffer()));
      entry.blob = new Blob([plain], { type: info.mime }); entry.url = URL.createObjectURL(entry.blob); entry.state = 'ready';
    } catch (e) { console.warn('Clipboard: picture failed', e); entry.state = 'error'; }
    finally { imageSlots--; queueRender(); const next = imageWaiting.shift(); if (next) { imageSlots++; next(); } }
  };
  if (imageSlots < 3) { imageSlots++; run(); } else imageWaiting.push(run);
  return entry;
}
function pictureNode(c, big = false) {
  const entry = picture(c.image);
  if (entry.state === 'ready') return el('img', { class: big ? 'shot big' : 'shot', src: entry.url, alt: big ? `Picture, ${c.image.width} × ${c.image.height}` : 'Picture', draggable: 'false' });
  return el('div', { class: 'shot placeholder' + (big ? ' big' : ''), text: entry.state === 'gone' ? 'Picture expired on the relay' : entry.state === 'error' ? 'Picture couldn\'t be opened' : 'Loading picture…' });
}

// ---------- copying ----------
async function copyClip(c) {
  try {
    if (c.image) {
      const entry = picture(c.image);
      if (entry.state !== 'ready') { toast(entry.state === 'loading' ? 'The picture is still loading. Try again in a moment.' : 'This picture can\'t be copied: it is no longer on the relay.', 'error'); return; }
      const png = c.image.mime === 'image/png' ? Promise.resolve(entry.blob) : toPng(entry.url);
      await navigator.clipboard.write([new ClipboardItem({ 'image/png': png })]);
    } else {
      try { await navigator.clipboard.writeText(c.text); }
      catch (e) { if (!legacyCopy(c.text)) throw e; }
    }
    toast(c.image ? 'Picture copied' : 'Copied');
  } catch (e) {
    console.warn('Clipboard: copy failed', e);
    toast('This browser blocked copying. Select the text in the preview and copy it yourself.', 'error');
    selected = c.id; queueRender();
    requestAnimationFrame(() => { const pre = $('.detail pre'); if (pre) { const r = document.createRange(); r.selectNodeContents(pre); const s = getSelection(); s.removeAllRanges(); s.addRange(r); } });
  }
}
function legacyCopy(text) {
  const area = el('textarea', { class: 'offscreen', readonly: true }); area.value = text; document.body.append(area);
  area.select(); let ok = false; try { ok = document.execCommand('copy'); } catch { ok = false; }
  area.remove(); return ok;
}
function toPng(url) {
  return new Promise((resolve, reject) => {
    const img = new Image(); img.onload = () => {
      const canvas = el('canvas'); canvas.width = img.naturalWidth; canvas.height = img.naturalHeight;
      canvas.getContext('2d').drawImage(img, 0, 0); canvas.toBlob(b => b ? resolve(b) : reject(new Error('png')), 'image/png');
    }; img.onerror = reject; img.src = url;
  });
}

// ---------- actions ----------
function pinPayload(c, extra = {}) { return c.image ? { text: '', image: c.image, ...extra } : { text: c.text, ...extra }; }
const pinOpts = (c, what) => c.image ? { v: 2, blob: c.image.blob, what } : { what };
async function setPinned(c, pinned) {
  await send(pinned ? 'pin' : 'unpin', c.id, pinPayload(c), pinOpts(c, pinned ? 'pin' : 'unpin'));
  if (pinned) {
    // A new pin goes on top everywhere, like a pin made on a phone (the group's order says so too).
    if (model.order) await sendOrder(model.orderAfterMove(c.id, 0));
    toast('Pinned on every device');
  } else toast('Unpinned on every device');
}
async function rename(c) {
  const typed = prompt('Name this pin (empty removes the name). It changes on every device.', c.label || '');
  if (typed === null) return;
  const label = cleanLabel(typed);
  if (label === (c.label || '')) return;
  await send('pin', c.id, pinPayload(c, { label }), pinOpts(c, 'name'));
  toast(label ? 'Renamed on every device' : 'Name removed on every device');
}
async function sendOrder(list) {
  await send('order', me.group, { text: '', order: list.slice(0, 500) }, { v: 4, what: 'new order' });
}
async function movePin(c, index) {
  const list = model.orderAfterMove(c.id, index);
  if (list.join() === model.pinned().map(x => x.id).join()) return;
  await sendOrder(list);
}
async function deleteClip(c) {
  const what = c.image ? 'this picture' : 'this clip';
  const question = c.shared ? `Unpin and delete ${what} on every device?\n\nIt leaves the history of your phones, Mac and iPhone too. This can't be undone.`
    : `Delete ${what} on every device?\n\nIt leaves the history of your phones, Mac and iPhone too. This can't be undone.`;
  // Offline, a deletion would only wait in this tab and be lost with it: it waits for the relay instead.
  if (!ready) { toast('Not deleted: this page is offline. Try again once it says Live.', 'error'); return; }
  if (!confirm(question)) return;
  if (!ready) { toast('Not deleted: this page went offline. Try again once it says Live.', 'error'); return; }
  const sent = [];
  if (c.shared) sent.push((await send('unpin', c.id, pinPayload(c), pinOpts(c, 'unpin'))).accepted);
  const targets = model.sameContent(c);
  if (!targets.some(x => x.id === c.id)) targets.push(c);
  for (const x of targets) sent.push((await send('delete', x.id, c.image ? { text: '', sha256: c.image.sha256 } : { text: c.text }, { v: 5, what: 'deletion' })).accepted);
  if (selected === c.id) selected = null;
  // Said only once the relay has it; a refusal says why (in flush) and puts the clip back.
  const slow = setTimeout(() => toast('Deleting… keep this page open until it says Deleted.'), 1500);
  const results = await Promise.all(sent); clearTimeout(slow);
  if (results.every(Boolean)) toast('Deleted on every device');
}
async function sendText(text) {
  if (!text.trim()) return false;
  if (textBytes(text) > MAX_TEXT) { toast('That is too long to send (24 KB at most).', 'error'); return false; }
  if (isCode(text)) { toast('That is a pairing code. It is private, so it isn\'t sent.', 'error'); return false; }
  const existing = model.findText(text);
  await send('copy', existing ? existing.id : uuid(), { text }, { live: true, what: 'text' });
  toast(ready ? 'Sent to your devices' : 'Offline: it goes to your devices when this page is back online. Keep it open.'); return true;
}
async function signOut() {
  if (!confirm('Sign this browser out?\n\nIt forgets the pairing and leaves your device list. To use it again you will need a new code from the Pixel.')) return;
  try { await api('/v1/devices/remove', 'POST', { id: me.id }); }
  catch (e) { if (e.status !== 401) toast(`Couldn't reach the relay. Remove "${me.name}" from the Pixel's device list.`, 'error'); }
  await removed(); show('pair');
}

// ---------- screens ----------
function show(name) { screen = name; setStatus(); render(); }
function queueRender() { if (renderQueued) return; renderQueued = true; requestAnimationFrame(() => { renderQueued = false; render(); }); }
function render() {
  const main = $('#main');
  $('#devicesButton').hidden = !(me && screen === 'home');
  if (dragging) return; // a drag in progress keeps its rows; the drop renders
  if (screen === 'home' && $('.home', main)) return renderHome();
  main.replaceChildren(
    screen === 'pair' ? pairScreen() :
    screen === 'removed' ? removedScreen() :
    screen === 'elsewhere' ? elsewhereScreen() :
    screen === 'home' ? homeScreen() :
    el('p', { class: 'loading', text: me ? 'Unlocking your clips…' : 'Opening…' }));
  if (screen === 'home') renderHome();
}
function pairScreen() {
  const hash = new URLSearchParams(location.hash.slice(1)).get('pair') || '';
  if (hash) history.replaceState(null, '', location.pathname); // the code never stays in the address bar or history
  const name = el('input', { id: 'pairName', maxlength: '60', autocomplete: 'off', spellcheck: 'false' }); name.value = deviceName();
  const code = el('textarea', { id: 'pairCode', rows: '3', autocomplete: 'off', spellcheck: 'false', placeholder: 'clipboard://pair#…' }); code.value = hash;
  const error = el('p', { class: 'error', role: 'alert' });
  const button = el('button', { class: 'primary', type: 'submit', text: hash ? 'Pair this browser' : 'Pair' });
  const scan = 'BarcodeDetector' in window && navigator.mediaDevices?.getUserMedia ? el('button', { type: 'button', class: 'ghost', text: 'Scan the code with this camera', onclick: () => scanCode(code, form) }) : null;
  const form = el('form', { class: 'pair card', onsubmit: async ev => {
    ev.preventDefault(); error.textContent = ''; button.disabled = true; button.textContent = 'Pairing…';
    try { await pair(code.value, name.value); }
    catch (e) { error.textContent = e.message; button.disabled = false; button.textContent = 'Pair'; }
  } },
  el('h1', { text: 'Your clips, in this browser' }),
  el('p', { class: 'muted', text: 'Find anything you copied on your phones, Mac or iPhone, copy it here, and pin, rename, arrange or delete it on every device. Clips are unlocked only inside this browser; the relay never sees them.' }),
  el('ol', { class: 'steps' },
    el('li', {}, 'On the Pixel: Clipboard → ', el('b', { text: 'Across your devices' }), ' → ', el('b', { text: 'Add a browser' }), '.'),
    el('li', { text: 'Scan its code with the camera of the phone you want to use (it opens this site), or copy the code and paste it below.' })),
  el('label', { for: 'pairCode', text: 'Pairing code' }), code,
  el('label', { for: 'pairName', text: 'This browser\'s name' }), name,
  error, el('div', { class: 'row' }, button, scan),
  el('p', { class: 'fine', text: 'A paired browser counts as one of your 25 devices. Signing out, or removing it on the Pixel, frees the slot.' }));
  if (hash) setTimeout(() => button.focus(), 0);
  return el('div', { class: 'center' }, form);
}
async function scanCode(code, form) {
  let stream;
  const video = el('video', { playsinline: true, muted: true, class: 'scanner' });
  const box = el('div', { class: 'scan' }, video, el('button', { type: 'button', class: 'ghost', text: 'Stop', onclick: () => stop() }));
  const stop = () => { stream?.getTracks().forEach(t => t.stop()); box.remove(); };
  try {
    stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } });
    form.append(box); video.srcObject = stream; await video.play();
    const detector = new BarcodeDetector({ formats: ['qr_code'] });
    while (box.isConnected) {
      const found = (await detector.detect(video).catch(() => [])).find(b => /pair/i.test(b.rawValue));
      if (found) { code.value = found.rawValue; stop(); form.requestSubmit(); return; }
      await new Promise(r => setTimeout(r, 250));
    }
  } catch (e) { stop(); toast('The camera couldn\'t be opened here. Paste the code instead.', 'error'); }
}
async function pair(code, name) {
  const invite = parseInvite(code, location.origin);
  name = String(name || '').trim(); if (!name || name.length > 60) throw new Error('Give this browser a name (up to 60 characters).');
  const key = await importKey(unb64u(invite.key));
  const candidate = { url: location.origin, group: invite.group, id: uuid(), token: token(), name, key, clock: 0 };
  const res = await fetch('/v1/join', { method: 'POST', cache: 'no-store', credentials: 'omit', headers: { 'Content-Type': 'application/json', 'Authorization': 'Invite ' + invite.secret },
    body: JSON.stringify({ id: candidate.id, token: candidate.token, name, group: invite.group, invite: invite.invite, kind: 'web' }) });
  let data = {}; try { data = await res.json(); } catch { /* empty */ }
  if (!res.ok) throw new Error(data.error === 'device_limit' ? 'All 25 device slots are taken. Remove a device on the Pixel first.' :
    data.error === 'invite_used' ? 'That code was already used. Make a new one on the Pixel.' :
    data.error === 'invite_expired' ? 'That code has expired. Make a new one on the Pixel.' : 'Pairing failed (' + (data.error || res.status) + '). Make a new code and try again.');
  try { await savePairing(candidate); } catch { toast('This browser won\'t remember the pairing (storage is off). It works until you close the tab.', 'error'); }
  me = candidate; model = new Model(); everReady = false; tabChosen = false;
  channel?.postMessage({ type: 'paired' });
  show('loading'); connect();
}
function removedScreen() {
  return el('div', { class: 'center' }, el('div', { class: 'card pair' },
    el('h1', { text: 'This browser is signed out' }),
    el('p', { class: 'muted', text: 'It was removed from your devices (on the Pixel, by signing out, or by a pairing reset), so it forgot the pairing and every clip it showed.' }),
    el('button', { class: 'primary', text: 'Pair again', onclick: () => show('pair') })));
}
function elsewhereScreen() {
  return el('div', { class: 'center' }, el('div', { class: 'card pair' },
    el('h1', { text: 'Clipboard is open in another tab' }),
    el('p', { class: 'muted', text: 'Only one tab stays live at a time, so they don\'t keep knocking each other offline.' }),
    el('button', { class: 'primary', text: 'Use it here', onclick: takeOver })));
}

// ---------- home ----------
function homeScreen() {
  const area = el('textarea', { id: 'sendText', rows: '1', placeholder: 'Send text to your devices', 'aria-label': 'Text to send to your devices' });
  const sendButton = el('button', { class: 'primary', type: 'submit', text: 'Send' });
  const grow = () => { area.style.height = 'auto'; area.style.height = Math.min(area.scrollHeight, 180) + 'px'; };
  area.addEventListener('input', grow);
  area.addEventListener('keydown', ev => { if (ev.key === 'Enter' && (ev.metaKey || ev.ctrlKey)) { ev.preventDefault(); form.requestSubmit(); } });
  const form = el('form', { class: 'send', onsubmit: async ev => { ev.preventDefault(); sendButton.disabled = true; try { if (await sendText(area.value)) { area.value = ''; grow(); } } finally { sendButton.disabled = false; } } }, area, sendButton);
  const search = el('input', { id: 'search', type: 'search', placeholder: 'Search every clip', 'aria-label': 'Search every clip', autocomplete: 'off', spellcheck: 'false' });
  search.value = query;
  search.addEventListener('input', () => { query = search.value; showAll = false; renderHome(); });
  const tabs = el('div', { class: 'tabs', role: 'tablist' },
    el('button', { type: 'button', role: 'tab', dataset: { tab: 'pinned' }, onclick: () => { tab = 'pinned'; tabChosen = true; showAll = false; $('#list').scrollTop = 0; renderHome(); } }),
    el('button', { type: 'button', role: 'tab', dataset: { tab: 'recent' }, onclick: () => { tab = 'recent'; tabChosen = true; showAll = false; $('#list').scrollTop = 0; renderHome(); } }));
  return el('div', { class: 'home' },
    el('section', { class: 'listPane' }, form, el('div', { class: 'bar' }, tabs, search), el('div', { id: 'list', class: 'list' })),
    el('section', { id: 'detail', class: 'detailPane' }));
}
function visibleClips() { return query.trim() ? model.search(query) : tab === 'pinned' ? model.pinned() : model.recent(); }
function renderHome() {
  const pinnedCount = model.pinned().length, recentCount = model.recent().length;
  for (const b of document.querySelectorAll('.tabs button')) {
    const on = !query.trim() && b.dataset.tab === tab;
    b.setAttribute('aria-selected', on ? 'true' : 'false'); b.classList.toggle('on', on);
    b.textContent = b.dataset.tab === 'pinned' ? `Pinned · ${pinnedCount}` : `Recent · ${recentCount}`;
  }
  const list = $('#list'); if (!list) return;
  const clips = visibleClips();
  if (selected && !model.clips.has(selected)) selected = null;
  const limit = showAll ? clips.length : 300;
  const arranging = !query.trim() && tab === 'pinned' && clips.length > 1;
  // Rows are kept and reused while nothing about them changed, so a picture arriving or a live copy never replaces the
  // row under a finger or the mouse.
  const kept = new Map();
  const rows = clips.slice(0, limit).map(c => {
    const sig = rowSignature(c, arranging), old = rowCache.get(c.id);
    const node = old && old.sig === sig ? old.node : clipRow(c, arranging);
    kept.set(c.id, { sig, node }); return node;
  });
  rowCache = kept;
  const scroll = list.scrollTop;
  if (!clips.length) {
    list.replaceChildren(el('div', { class: 'empty' }, query.trim() ? `No clips match “${query.trim()}”.` :
      tab === 'pinned' ? 'Nothing pinned yet. Pin a clip here or on any device and it shows on all of them.' :
      'Nothing here yet. Copy something on any of your devices, or send text from the box above.'));
  } else {
    let ol = list.querySelector(':scope > ol.clips');
    if (!ol) { ol = el('ol', { class: 'clips' }); list.replaceChildren(ol); }
    ol.className = 'clips' + (arranging ? ' arranging' : '');
    const current = [...ol.children];
    if (current.length !== rows.length || current.some((n, i) => n !== rows[i])) ol.replaceChildren(...rows);
    let more = list.querySelector(':scope > button.more');
    if (clips.length > limit) {
      if (!more) { more = el('button', { class: 'ghost more', type: 'button', onclick: () => { showAll = true; renderHome(); } }); list.append(more); }
      more.textContent = `Show all ${clips.length}`;
    } else more?.remove();
  }
  list.scrollTop = scroll;
  renderDetail();
  fresh.clear();
}
let rowCache = new Map();
function rowSignature(c, arranging) {
  const pictureState = c.image ? images.get(c.image.blob)?.state || 'new' : '';
  return [c.label, c.shared, c.id === selected, fresh.has(c.id), arranging, c.source, c.shared ? '' : ago(c.time), pictureState, c.text.length].join('\u0001');
}
function clipRow(c, arranging) {
  const lines = c.image ? null : c.text.length > 600 ? c.text.slice(0, 600) + '…' : c.text;
  const li = el('li', { class: 'clip' + (c.shared ? ' pinned' : '') + (c.id === selected ? ' selected' : '') + (fresh.has(c.id) ? ' fresh' : ''), dataset: { id: c.id }, tabindex: '0',
    'aria-label': (c.label ? c.label + ': ' : '') + (c.image ? 'Picture' : c.text.slice(0, 120)),
    onclick: ev => { if (ev.target.closest('button,.grip')) return; selected = c.id; document.body.classList.add('reading'); renderHome(); },
    onkeydown: ev => { if (ev.key === 'Enter') { ev.preventDefault(); copyClip(c); } } },
    arranging ? grip(c) : null,
    el('div', { class: 'body' },
      c.label ? el('div', { class: 'label', text: c.label }) : null,
      c.image ? pictureNode(c) : el('div', { class: 'text', text: lines || ' ' }),
      el('div', { class: 'meta' }, c.shared ? icon('pin') : null, el('span', { text: c.source + (c.time && !c.shared ? ' · ' + ago(c.time) : '') }))),
    el('button', { class: 'copy', type: 'button', title: 'Copy', 'aria-label': 'Copy', onclick: () => copyClip(c) }, icon('copy')));
  return li;
}
function grip(c) {
  const handle = el('span', { class: 'grip', title: 'Drag to rearrange', 'aria-hidden': 'true' }, icon('grip'));
  handle.addEventListener('pointerdown', ev => startDrag(ev, c, handle));
  return handle;
}
function startDrag(ev, c, handle) {
  ev.preventDefault();
  const li = handle.closest('li'), ol = li.parentElement;
  dragging = { id: c.id, pointer: ev.pointerId };
  li.classList.add('dragging');
  // Listened for on the window, not captured on the handle: moving the row in the list would drop a capture.
  const move = e => {
    if (e.pointerId !== dragging?.pointer) return;
    const rows = [...ol.children].filter(x => x !== li);
    let before = null;
    for (const row of rows) { const r = row.getBoundingClientRect(); if (e.clientY < r.top + r.height / 2) { before = row; break; } }
    if (before !== li.nextSibling) ol.insertBefore(li, before);
    const box = $('#list').getBoundingClientRect();
    if (e.clientY < box.top + 40) $('#list').scrollTop -= 12; else if (e.clientY > box.bottom - 40) $('#list').scrollTop += 12;
  };
  const end = async e => {
    if (e.pointerId !== dragging?.pointer) return;
    window.removeEventListener('pointermove', move); window.removeEventListener('pointerup', end); window.removeEventListener('pointercancel', end);
    li.classList.remove('dragging');
    const index = [...ol.children].indexOf(li);
    dragging = null;
    try { await movePin(c, index); } finally { render(); }
  };
  window.addEventListener('pointermove', move); window.addEventListener('pointerup', end); window.addEventListener('pointercancel', end);
}
function renderDetail() {
  const pane = $('#detail'); if (!pane) return;
  const c = selected && model.clips.get(selected);
  document.body.classList.toggle('reading', !!c && document.body.classList.contains('reading'));
  if (!c) { pane.replaceChildren(el('div', { class: 'placeholderText', text: 'Choose a clip to read it in full.' })); return; }
  const pinnedList = model.pinned(), place = pinnedList.findIndex(x => x.id === c.id);
  const link = !c.image && /^https?:\/\/\S+$/i.test(c.text.trim()) ? c.text.trim() : null;
  const actions = el('div', { class: 'actions' },
    el('button', { class: 'primary', type: 'button', onclick: () => copyClip(c) }, icon('copy'), c.image ? 'Copy picture' : 'Copy'),
    link ? el('a', { class: 'button ghost', href: link, target: '_blank', rel: 'noopener noreferrer', text: 'Open link' }) : null,
    el('button', { class: 'ghost', type: 'button', text: c.shared ? 'Unpin' : 'Pin', onclick: () => setPinned(c, !c.shared) }),
    c.shared ? el('button', { class: 'ghost', type: 'button', text: c.label ? 'Rename' : 'Name', onclick: () => rename(c) }) : null,
    c.shared && place > 0 ? el('button', { class: 'ghost', type: 'button', text: 'Move to top', onclick: () => movePin(c, 0) }) : null,
    c.shared && place > 0 ? el('button', { class: 'ghost', type: 'button', text: 'Move up', onclick: () => movePin(c, place - 1) }) : null,
    c.shared && place >= 0 && place < pinnedList.length - 1 ? el('button', { class: 'ghost', type: 'button', text: 'Move down', onclick: () => movePin(c, place + 1) }) : null,
    el('button', { class: 'danger', type: 'button', text: 'Delete everywhere', onclick: () => deleteClip(c) }));
  pane.replaceChildren(el('div', { class: 'detail' },
    el('button', { class: 'back ghost', type: 'button', text: '‹ Back', onclick: () => { document.body.classList.remove('reading'); selected = null; renderHome(); } }),
    c.label ? el('h2', { text: c.label }) : null,
    el('div', { class: 'meta' }, c.shared ? icon('pin') : null,
      el('span', { text: (c.shared ? 'Pinned · ' : '') + 'from ' + c.source + (c.time ? ' · ' + ago(c.time) : '') + (c.image ? ` · ${c.image.width} × ${c.image.height}` : ` · ${c.text.length.toLocaleString()} characters`) })),
    actions,
    c.image ? pictureNode(c, true) : el('pre', { class: looksLikeCode(c.text) ? 'code' : null, text: c.text })));
}

/** Code keeps its columns in a fixed-width font; prose reads better in the normal one. */
function looksLikeCode(text) { return /\n/.test(text) && (/^( {2,}|\t)\S/m.test(text) || /[{};]\s*$/m.test(text) || /^\s*(<\/?[a-z]|#include|import |def |function |const |SELECT )/im.test(text)); }

// ---------- devices ----------
function devicesDialog() {
  const list = el('ul', { class: 'devices' }, model.devices.map(d => el('li', {},
    el('span', { class: 'kind', text: d.kind === 'web' ? 'Browser' : 'App' }),
    el('span', { class: 'name', text: d.name }),
    d.id === me.id ? el('span', { class: 'tag', text: 'this browser' }) : d.owner ? el('span', { class: 'tag', text: 'manages pairing' }) : null)));
  const dialog = el('dialog', { class: 'card' },
    el('h2', { text: `Your devices · ${model.devices.length} of 25` }), list,
    el('p', { class: 'muted', text: 'Remove a device, a lost phone or a browser you no longer use from the Pixel: Clipboard → Across your devices → Your devices.' }),
    el('div', { class: 'row' }, el('button', { class: 'danger', type: 'button', text: 'Sign this browser out', onclick: () => { dialog.close(); signOut(); } }),
      el('button', { class: 'primary', type: 'button', text: 'Close', onclick: () => dialog.close() })));
  dialog.addEventListener('close', () => dialog.remove());
  document.body.append(dialog); dialog.showModal();
}

// ---------- one live tab ----------
function holdLead() { leader = true; start(); return new Promise(resolve => { releaseLead = resolve; }); }
function takeOver() {
  channel?.postMessage({ type: 'take-over' });
  if (navigator.locks) navigator.locks.request('clipboard-web-live', () => holdLead());
  else { leader = true; start(); }
}
channel?.addEventListener('message', ev => {
  const m = ev.data || {};
  if (m.type === 'take-over' && leader) { leader = false; disconnect(); releaseLead?.(); releaseLead = null; show('elsewhere'); }
  if (m.type === 'signed-out' && me) { disconnect(); me = null; model = new Model(); show(leader ? 'removed' : 'elsewhere'); }
  if (m.type === 'paired' && !me && leader) start();
});
async function start() {
  model = new Model(); everReady = false; images.clear();
  try { me = await loadPairing() || null; } catch { me = null; }
  if (!me) { show('pair'); return; }
  model.observe(me.clock || 0);
  show('loading'); connect();
}

// ---------- page ----------
$('#devicesButton').addEventListener('click', () => devicesDialog());
window.addEventListener('hashchange', () => { if (screen === 'pair' && /pair=/.test(location.hash)) render(); else if (/pair=/.test(location.hash)) history.replaceState(null, '', location.pathname); });
document.addEventListener('keydown', ev => {
  if (screen !== 'home') return;
  const typing = /^(INPUT|TEXTAREA)$/.test(document.activeElement?.tagName);
  if (ev.key === '/' && !typing) { ev.preventDefault(); $('#search')?.focus(); }
  if (ev.key === 'Escape') {
    if (document.body.classList.contains('reading')) { document.body.classList.remove('reading'); selected = null; renderHome(); }
    else if (query) { query = ''; const s = $('#search'); if (s) s.value = ''; renderHome(); }
  }
  if ((ev.key === 'ArrowDown' || ev.key === 'ArrowUp') && !typing) {
    const clips = visibleClips(); if (!clips.length) return;
    ev.preventDefault();
    const i = clips.findIndex(c => c.id === selected), next = clips[Math.max(0, Math.min(clips.length - 1, i + (ev.key === 'ArrowDown' ? 1 : -1)))];
    selected = next.id; renderHome(); document.querySelector(`li[data-id="${next.id}"]`)?.focus();
  }
});
document.addEventListener('visibilitychange', () => { if (!document.hidden && me && leader && !socket) { failures = 0; connect(); } });
window.addEventListener('online', () => { if (me && leader && !socket) { failures = 0; connect(); } });
window.addEventListener('beforeunload', ev => { if (outbox.length) { ev.preventDefault(); ev.returnValue = ''; } });
setInterval(() => { if (screen === 'home' && !dragging) renderHome(); }, 60000); // "min ago" stays true

if (navigator.locks) {
  navigator.locks.request('clipboard-web-live', { ifAvailable: true }, lock => lock ? holdLead() : show('elsewhere'));
} else { leader = true; start(); }

// For the browser checks (relay/test/web-e2e.mjs): read-only view of what the page shows.
window.__clipboard = { get model() { return model; }, get ready() { return ready; }, get outbox() { return outbox.length; }, get screen() { return screen; } };
