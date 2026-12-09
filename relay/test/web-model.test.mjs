// The website's clip model judges a deletion by the relay's times, like the apps (review 2026-12-09).
import test from 'node:test';
import assert from 'node:assert/strict';
import { Model } from '../web/model.js';

const id = n => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const ev = (kind, clip, clock, origin = id(900)) => ({ kind, clip, clock, origin });

test('a copy made 30 seconds after a deletion stays; one made before goes', () => {
  const m = new Model(), t = 1_000_000;
  m.apply(ev('copy', id(1), 1), { text: 'old', name: 'Pixel' }, { seq: 1, time: t - 5000 });
  m.apply(ev('copy', id(2), 2), { text: 'again', name: 'Pixel' }, { seq: 2, time: t + 30_000 });
  m.apply(ev('delete', id(1), 3), { text: 'old' }, { seq: 3, time: t });
  m.apply(ev('delete', id(9), 4), { text: 'again' }, { seq: 4, time: t });
  assert.equal(m.clips.has(id(1)), false);
  assert.equal(m.clips.has(id(2)), true, 'copied 30 s after the deletion');
});
test('pinned, unpinned and deleted: gone; a pin stays', () => {
  const m = new Model(), t = 2_000_000;
  m.apply(ev('pin', id(3), 1), { text: 'p', name: 'Pixel' }, { seq: 1, time: t });
  m.apply(ev('unpin', id(3), 2), { text: 'p', name: 'Pixel' }, { seq: 2, time: t + 10_000 });
  m.apply(ev('pin', id(4), 3), { text: 'kept pin', name: 'Pixel' }, { seq: 3, time: t });
  m.apply(ev('delete', id(3), 4), { text: 'p' }, { seq: 4, time: t + 60_000 });
  m.apply(ev('delete', id(4), 5), { text: 'kept pin' }, { seq: 5, time: t + 60_000 });
  assert.equal(m.clips.has(id(3)), false);
  assert.equal(m.clips.get(id(4))?.shared, true);
});

test('a browser running 2 s fast: its own copy, echoed by the relay, is judged on the relay clock', () => {
  const m = new Model(), relay = 3_000_000;
  const e = ev('copy', id(5), 1, id(901));
  m.apply(e, { text: 'sent here', name: 'Chrome' }, { seq: 0, time: relay + 2000 }); // shown at once, browser clock
  m.apply(e, { text: 'sent here', name: 'Chrome' }, { seq: 7, time: relay });          // the relay's echo
  m.apply(ev('delete', id(5), 2), { text: 'sent here' }, { seq: 8, time: relay + 1000 }); // deleted elsewhere 1 s later
  assert.equal(m.clips.has(id(5)), false);
});
test('a deletion made here takes what is shown, whatever its time', () => {
  const m = new Model();
  m.apply(ev('copy', id(6), 1), { text: 'x', name: 'Pixel' }, { seq: 1, time: 9_999_999_999 });
  m.apply(ev('delete', id(6), 2), { text: 'x' }, { seq: 0, time: 0 });
  assert.equal(m.clips.has(id(6)), false);
});

test('a fast browser that missed the echo of its own copy still drops it when a later deletion replays', () => {
  const m = new Model(), relay = 4_000_000;
  const e = ev('copy', id(7), 1, id(901));
  m.apply(e, { text: 'echo missed', name: 'Chrome' }, { seq: 0, time: relay + 2000 }); // sent here, browser 2 s fast
  m.apply(ev('delete', id(7), 2), { text: 'echo missed' }, { seq: 9, time: relay + 1000 }); // replay: only the deletion
  assert.equal(m.clips.has(id(7)), false);
});
test('a copy sent here after the deletion comes back with its echo', () => {
  const m = new Model(), relay = 5_000_000;
  const e = ev('copy', id(8), 3, id(901));
  m.apply(e, { text: 'sent after', name: 'Chrome' }, { seq: 0, time: relay + 500 });
  m.apply(ev('delete', id(8), 2), { text: 'sent after' }, { seq: 10, time: relay });
  m.apply(e, { text: 'sent after', name: 'Chrome' }, { seq: 11, time: relay + 400 }); // its echo, after the deletion
  assert.equal(m.clips.has(id(8)), true);
});
