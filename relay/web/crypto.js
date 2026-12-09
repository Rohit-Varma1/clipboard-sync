// The same AES-256-GCM envelopes as the apps (SyncCrypto.java, Protocol.swift). The group key never leaves this
// browser: it is imported as a key the page itself can't read back, and the relay only ever sees ciphertext.
const encoder = new TextEncoder(), decoder = new TextDecoder();
export const MAX_TEXT = 24 * 1024, MAX_ORDER = 500, MAX_IMAGE = 8 * 1024 * 1024;
const UUID = /^[a-f0-9-]{36}$/, HEX64 = /^[a-f0-9]{64}$/;

export function b64u(bytes) {
  let s = ''; for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
}
export function unb64u(text) {
  if (typeof text !== 'string' || !/^[A-Za-z0-9_-]*$/.test(text)) throw new Error('Not base64url');
  const padded = text.replaceAll('-', '+').replaceAll('_', '/') + '='.repeat((4 - text.length % 4) % 4);
  const s = atob(padded), out = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
  return out;
}
export const random = n => crypto.getRandomValues(new Uint8Array(n));
export const token = () => b64u(random(32));
export const uuid = () => crypto.randomUUID();
export const textBytes = text => encoder.encode(text).length;
export async function sha256(bytes) {
  return [...new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))].map(b => b.toString(16).padStart(2, '0')).join('');
}
export function importKey(raw) {
  if (raw.length !== 32) throw new Error('Invalid group key');
  return crypto.subtle.importKey('raw', raw, { name: 'AES-GCM' }, false, ['encrypt', 'decrypt']);
}
export function aad(e) {
  return encoder.encode(`${e.v}|${e.group}|${e.id}|${e.origin}|${e.clip}|${e.kind}|${e.clock}` + (e.v === 2 || e.v === 3 ? '|' + e.blob : ''));
}
function validImage(image) {
  return image && UUID.test(image.blob) && ['image/png', 'image/jpeg'].includes(image.mime) && Number.isInteger(image.size) &&
    image.size > 0 && image.size <= MAX_IMAGE && Number.isInteger(image.width) && Number.isInteger(image.height) &&
    image.width > 0 && image.height > 0 && image.width <= 16384 && image.height <= 16384 && image.width * image.height <= 32_000_000 &&
    HEX64.test(image.sha256);
}
/** Mirrors the apps' payload rules, so this page never sends what they would refuse, nor trusts what they would. */
export function validate(e, p) {
  const bad = why => { throw new Error('Invalid envelope: ' + why); };
  if (!p || typeof p.text !== 'string' || textBytes(p.text) > MAX_TEXT) bad('text');
  if (e.v === 4) {
    if (e.kind !== 'order' || e.blob !== undefined || p.image || p.video || p.text !== '' || !Array.isArray(p.order) ||
      p.order.length > MAX_ORDER || !p.order.every(id => typeof id === 'string' && UUID.test(id))) bad('order');
    return;
  }
  if (e.kind === 'order' || p.order !== undefined) bad('order outside version 4');
  if (e.v === 5) {
    if (e.kind !== 'delete' || e.blob !== undefined || p.image || p.video || p.label !== undefined ||
      (p.sha256 !== undefined && !HEX64.test(p.sha256))) bad('delete');
    return;
  }
  if (e.kind === 'delete' || p.sha256 !== undefined) bad('delete outside version 5');
  if (e.v === 3) { if (!p.video || p.image || p.text !== '' || e.kind !== 'copy' || p.video.blob !== e.blob) bad('recording'); return; }
  if (p.video) bad('recording version');
  if (e.v === 2) { if (!validImage(p.image) || p.text !== '' || p.image.blob !== e.blob) bad('image'); return; }
  if (p.image || e.blob !== undefined) bad('image version');
  if (e.v !== 1) bad('version');
}
export async function seal(key, header, payload) {
  validate(header, payload);
  const plain = encoder.encode(JSON.stringify(payload));
  if (plain.length > MAX_TEXT + 1024) throw new Error('Too large to sync');
  const nonce = random(12);
  const data = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: aad(header), tagLength: 128 }, key, plain));
  return { ...header, nonce: b64u(nonce), data: b64u(data) };
}
export async function open(key, e) {
  if (![1, 2, 3, 4, 5].includes(e.v) || !['copy', 'pin', 'unpin', 'order', 'delete'].includes(e.kind) ||
    !Number.isSafeInteger(e.clock) || e.clock < 1 || e.clock > 1e12 || ![e.group, e.id, e.origin, e.clip].every(x => UUID.test(x)))
    throw new Error('Invalid envelope');
  const nonce = unb64u(e.nonce), data = unb64u(e.data);
  if (nonce.length !== 12 || data.length < 16 || data.length > MAX_TEXT + 1040) throw new Error('Invalid envelope size');
  const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: nonce, additionalData: aad(e), tagLength: 128 }, key, data);
  const payload = JSON.parse(decoder.decode(plain));
  validate(e, payload);
  return payload;
}
export async function openImage(key, group, image, encrypted) {
  if (!validImage(image) || encrypted.length !== image.size + 28) throw new Error('Invalid image size');
  const plain = new Uint8Array(await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: encrypted.slice(0, 12), additionalData: encoder.encode(`clipboard-image-v1|${group}|${image.blob}`), tagLength: 128 },
    key, encrypted.slice(12)));
  if (await sha256(plain) !== image.sha256) throw new Error('Image checksum mismatch');
  return plain;
}
/** Reads a pairing code in any of its forms: clipboard://pair#CODE, a link ending in #pair=CODE, or CODE alone.
 * `origin` is this site: a code for another relay can't be used here. */
export function parseInvite(input, origin, now = Date.now()) {
  let raw = String(input || '').trim();
  if (!raw) throw new Error('Paste the pairing code first.');
  const hash = raw.lastIndexOf('#'); if (hash >= 0) raw = raw.slice(hash + 1);
  raw = raw.replace(/^pair=/, '').replace(/\s+/g, '');
  let invite;
  try { invite = JSON.parse(decoder.decode(unb64u(raw))); } catch { throw new Error('That isn\'t a pairing code. Make one on the Pixel: Clipboard → Across your devices → Add a browser.'); }
  if (invite.v !== 1 || !UUID.test(invite.group || '') || !UUID.test(invite.invite || '') || typeof invite.secret !== 'string' ||
    !/^[A-Za-z0-9_-]{43}$/.test(invite.secret) || typeof invite.key !== 'string' || unb64u(invite.key).length !== 32 || typeof invite.url !== 'string')
    throw new Error('That pairing code is damaged. Make a new one.');
  if (!(invite.expires > now)) throw new Error('That pairing code has expired. Make a new one (they last 10 minutes).');
  if (origin && invite.url.replace(/\/$/, '') !== origin) throw new Error('That code is for a different relay than this site.');
  return invite;
}
/** Text that is (or carries) a pairing code: private, never sent as a clip (as Invitation.isCode on the Mac and iPhone). */
export function isCode(text) {
  if (/clipboard:\/\/pair/i.test(text)) return true;
  for (const word of String(text).split(/[^A-Za-z0-9_+/-]+/)) {
    if (word.length < 150) continue;
    try { const o = JSON.parse(new TextDecoder().decode(unb64u(word.replaceAll('+', '-').replaceAll('/', '_')))); if (typeof o.key === 'string' && typeof o.secret === 'string' && typeof o.invite === 'string') return true; } catch { /* not a code */ }
  }
  return false;
}
