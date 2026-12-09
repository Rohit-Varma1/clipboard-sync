// The browser's picture of the group's clips, built from the relay's events the same way the apps build theirs
// (Storage.swift's StoreState, ClipStore.java): copies, shared pins with names, the group's pin order, deletions.
// Nothing here is saved: a page load replays the relay's history, so plain text never lands in browser storage.

/** A name as saved: trimmed and at most 60 characters. */
export function cleanLabel(typed) {
  return Array.from(String(typed).trim()).slice(0, 60).join('').trim();
}
/** The later pin version wins; on the same clock a pin beats an unpin, then the larger device id. */
export function newerPin(a, b) {
  return a.clock > b.clock || (a.clock === b.clock && ((a.pinned && !b.pinned) || (a.pinned === b.pinned && a.origin > b.origin)));
}
export function newerOrder(a, b) { return a.clock > b.clock || (a.clock === b.clock && a.origin > b.origin); }

export class Model {
  constructor() {
    this.clips = new Map(); this.pins = new Map(); this.order = null;
    this.clock = 0; this.cursor = 0; this.devices = [];
  }
  observe(clock) { if (clock > this.clock) this.clock = clock; }
  nextClock() { return ++this.clock; }
  /** Applies one opened event. `time`: when the relay got it (0 for a pin snapshot, which has no time). */
  apply(e, p, { seq = 0, time = 0, snapshot = false } = {}) {
    this.observe(e.clock);
    if (e.kind === 'copy') { if (!p.video) this.copy(e.clip, p, time, seq); }
    else if (e.kind === 'pin' || e.kind === 'unpin') this.pin(e, p, time, seq);
    else if (e.kind === 'order') {
      const order = { clock: e.clock, origin: e.origin, list: p.order };
      if (!this.order || newerOrder(order, this.order)) this.order = order;
    } else if (e.kind === 'delete') this.remove(e.clip, p, time);
    if (!snapshot && seq > this.cursor) this.cursor = seq;
  }
  copy(id, p, time, seq) {
    const c = this.clips.get(id);
    if (c) {
      // The same clip copied again: it comes back to the top. A reused id with other content is ignored, as the apps do.
      if (c.text !== p.text || (c.image?.sha256 || null) !== (p.image?.sha256 || null)) return;
      // This page's own copy shows at once with the browser's clock; the relay's echo (seq > 0) replaces that time
      // with its own, so a deletion, judged on the relay's clock, never meets a browser that runs fast or slow.
      if (seq > 0 && c.provisional) { c.time = time; c.provisional = false; } else c.time = Math.max(c.time, time);
      if (seq === 0) c.provisional = true;
      c.seq = Math.max(c.seq, seq); if (p.name) c.source = p.name;
    } else this.clips.set(id, { id, text: p.text, image: p.image || null, source: p.name || 'Another device', time, seq, shared: false, label: null, pinClock: 0, pinOrigin: '', provisional: seq === 0 });
  }
  pin(e, p, time, seq) {
    const version = { clock: e.clock, pinned: e.kind === 'pin', origin: e.origin };
    const old = this.pins.get(e.clip);
    if (old && !newerPin(version, old)) return;
    this.pins.set(e.clip, version);
    let c = this.clips.get(e.clip);
    if (!c) {
      if (!version.pinned) return;
      c = { id: e.clip, text: p.text, image: p.image || null, source: p.name || 'Another device', time, seq, shared: false, label: null, pinClock: 0, pinOrigin: '' };
      this.clips.set(e.clip, c);
    } else if (c.text !== p.text || (c.image?.sha256 || null) !== (p.image?.sha256 || null)) return;
    if (p.label !== undefined) c.label = cleanLabel(p.label) || null;
    c.shared = version.pinned; c.pinClock = version.clock; c.pinOrigin = version.origin;
  }
  /** A clip deleted everywhere: that clip, and any unpinned clip with the same text or picture. Pins always stay, and
   * so does a clip copied after the deletion (`time`, the relay's; 0 when unknown), even a second after. A clip's
   * `time` here is always the relay's time of its latest copy or pin, so a replay judges it the same way. */
  remove(id, p, time = 0) {
    for (const c of [...this.clips.values()]) {
      if (c.shared) continue;
      // A copy sent from this page whose echo it hasn't seen still has the browser's clock, which can't be compared with
      // the relay's (the echo may never come: a deleted copy isn't replayed). It goes; if it really came after the
      // deletion, its echo (seq after the deletion's) brings it back.
      if (time > 0 && !c.provisional && c.time > time) continue;
      if (c.id === id || (p.text && !c.image && c.text === p.text) || (p.sha256 && c.image?.sha256 === p.sha256)) this.clips.delete(c.id);
    }
  }
  /** Every unpinned clip with the same content as `c` (the clip itself included): what a delete removes. */
  sameContent(c) {
    return [...this.clips.values()].filter(x => !x.shared && (x.id === c.id || (c.image ? x.image?.sha256 === c.image.sha256 : !x.image && x.text === c.text)));
  }
  /** Shared pins, top first: ones the group's order doesn't name come first (newest pin first, ties by the larger
   * device id), then the order's own, as on every app. */
  pinned() {
    const place = new Map(); (this.order?.list || []).forEach((id, i) => { if (!place.has(id)) place.set(id, i); });
    const shared = [...this.clips.values()].filter(c => c.shared);
    const unnamed = shared.filter(c => !place.has(c.id)).sort((a, b) => b.pinClock - a.pinClock || (b.pinOrigin > a.pinOrigin ? 1 : b.pinOrigin < a.pinOrigin ? -1 : 0));
    const named = shared.filter(c => place.has(c.id)).sort((a, b) => place.get(a.id) - place.get(b.id));
    return unnamed.concat(named);
  }
  /** Unpinned clips, newest first. */
  recent() { return [...this.clips.values()].filter(c => !c.shared).sort((a, b) => b.time - a.time || b.seq - a.seq); }
  /** Every clip whose text, name or device matches, pins first in their order. */
  search(query) {
    const q = query.trim().toLocaleLowerCase(); if (!q) return [];
    const hit = c => c.text.toLocaleLowerCase().includes(q) || (c.label || '').toLocaleLowerCase().includes(q) || c.source.toLocaleLowerCase().includes(q) ||
      (c.image && 'image picture screenshot'.includes(q));
    return this.pinned().filter(hit).concat(this.recent().filter(hit));
  }
  /** The shared pins' order with `id` moved to `index` (top is 0). */
  orderAfterMove(id, index) {
    const list = this.pinned().map(c => c.id), from = list.indexOf(id);
    if (from < 0) return list;
    list.splice(from, 1); list.splice(Math.max(0, Math.min(index, list.length)), 0, id);
    return list;
  }
  /** A clip with exactly this text that is still here: sending it again reuses its id, so no device shows it twice. */
  findText(text) { for (const c of this.clips.values()) if (!c.image && c.text === text) return c; return null; }
}
