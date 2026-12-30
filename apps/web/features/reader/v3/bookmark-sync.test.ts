import test from 'node:test';
import assert from 'node:assert/strict';
import { ReaderBookmarkSync, parseBookmarkRecord, type BookmarkSnapshot } from './bookmark-sync';
import { isTextBookmark, type ReaderBookmark } from './bookmarks';

const one: ReaderBookmark = {
  id: 'native-1', createdAt: '2026-12-01T10:00:00Z', label: 'One',
  position: {
    locator: { custom: { exact: '' } },
    presentation: { displayPercent: 5, totalProgression: 0.05, currentHref: 'text.xhtml', chapter: null, page: null, playback: null }
  }
};
const two = { ...one, id: 'native-2' };

function fixture(supported?: (item: ReaderBookmark) => boolean) {
  const state = {
    raw: null as string | null,
    remote: [one],
    snapshot: { bookmarks: [], status: 'saved' } as BookmarkSnapshot,
    online: true,
    reads: 0, writes: [] as ReaderBookmark[][],
    fail: false,
    writable: true
  };
  const open = (wait?: () => Promise<void>) => new ReaderBookmarkSync({
    supported,
    read: () => state.raw,
    write: (raw) => {
      if (!state.writable) throw new Error('unavailable');
      state.raw = raw;
    },
    online: () => state.online,
    fetch: async () => { state.reads++; return { bookmarks: state.remote, etag: '"server"' }; },
    save: async (items) => {
      state.writes.push(items);
      await wait?.();
      if (state.fail) throw new TypeError('offline');
      state.remote = items;
      return { bookmarks: items, etag: '"next"' };
    }
  }, (next) => { state.snapshot = next; });
  return { state, open };
}

test('hides missing chapters after fetch and save without losing other devices’ bookmarks or offline edits', async () => {
  const { state, open } = fixture((item) => item.position.locator.href === 'text.xhtml');
  const current = { ...one, position: { ...one.position, locator: { href: 'text.xhtml', type: 'application/xhtml+xml' } } };
  const missing = { ...two, position: {
    locator: { href: 'missing.xhtml', type: 'application/xhtml+xml' },
    presentation: { ...two.position.presentation, currentHref: 'missing.xhtml' }
  } };
  state.remote = [current, missing];
  const reader = open();
  await reader.start();
  assert.deepEqual(state.snapshot.bookmarks, [current]);
  assert.deepEqual(state.writes, []);

  state.online = false;
  const renamed = { ...current, label: 'Renamed' };
  reader.edit((entries) => entries.map((item) => item.id === current.id ? renamed : item));
  reader.stop();
  const reopened = open();
  await reopened.start();
  assert.deepEqual(state.snapshot, { bookmarks: [renamed], status: 'offline' });
  state.online = true;
  await reopened.sync();
  assert.deepEqual(state.writes, [[renamed, missing]]);
  assert.deepEqual(state.snapshot, { bookmarks: [renamed], status: 'saved' });
});

test('offline empty bookmark set survives close, reopen, failed PUT and a later reconnect', async () => {
  const { state, open } = fixture();
  const initial = open();
  await initial.start();
  state.online = false;
  initial.edit(() => []);
  assert.equal(state.snapshot.status, 'offline');
  initial.stop();
  const second = open();
  await second.start();
  assert.deepEqual(state.snapshot.bookmarks, []);
  state.online = true;
  state.fail = true;
  await second.sync();
  assert.equal(state.snapshot.status, 'failed');
  assert.ok(parseBookmarkRecord(state.raw)?.pending);
  state.fail = false;
  await second.sync();
  assert.equal(state.reads, 3); // Reconcile other devices on reopen and retry.
  assert.deepEqual(state.writes, [[], []]);
  assert.equal(parseBookmarkRecord(state.raw)?.pending, null);
  assert.deepEqual(state.remote, []);
});

test('late save cannot clear or replace a newer edit and undo restores the native id and locator', async () => {
  const { state, open } = fixture();
  const deferred = Promise.withResolvers<void>();
  const sync = open(() => deferred.promise);
  await sync.start();
  sync.edit(() => []);
  sync.undo();
  sync.edit((items) => [...items, two]);
  assert.equal(state.writes.length, 1);
  assert.deepEqual(parseBookmarkRecord(state.raw)?.bookmarks, [one, two]);
  deferred.resolve();
  await sync.sync();
  assert.deepEqual(state.writes, [[], [one, two]]);
  assert.equal(state.snapshot.status, 'saved');
  state.remote = [two];
  await sync.start();
  assert.deepEqual(state.snapshot.bookmarks, [two]);
  assert.equal(state.writes.length, 2);
});

test('uncommitted bookmark edits are visible but never sent before local retry', async () => {
  const { state, open } = fixture();
  const sync = open();
  await sync.start();
  state.writable = false;
  sync.edit(() => []);
  assert.equal(state.snapshot.status, 'storage-error');
  assert.deepEqual(state.writes, []);
  state.writable = true;
  await sync.sync();
  assert.deepEqual(state.remote, []);
});

test('a delayed refresh cannot replace the deletion received from another tab', async () => {
  const { state, open } = fixture();
  const reader = open();
  await reader.start();
  const stale = reader.start();
  const otherTab = open();
  const originallyStored = state.raw;
  state.raw = JSON.stringify({ bookmarks: [], pending: 'latest-change' });
  reader.reload();
  await stale;
  assert.notEqual(state.raw, originallyStored);
  assert.deepEqual(parseBookmarkRecord(state.raw), { bookmarks: [], pending: 'latest-change' });
  await otherTab.flushPending();
  await reader.flushPending();
  assert.deepEqual(state.writes, [[]]);
  assert.equal(state.reads, 2);
});

test('skips incompatible stored bookmarks silently and never uploads a damaged pending set', async () => {
  const { state, open } = fixture();
  state.raw = JSON.stringify({ bookmarks: [{ id: 'old', location: {} }, one], pending: 'old-write' });
  const sync = open();
  state.online = false;
  await sync.start();
  assert.deepEqual(state.snapshot, { bookmarks: [one], status: 'saved' });
  state.online = true;
  await sync.flushPending();
  assert.deepEqual(state.writes, []);
  const old = { ...one, position: { ...one.position, locator: { href: 'different.xhtml', type: 'application/xhtml+xml' } } };
  assert.deepEqual(parseBookmarkRecord(JSON.stringify({ bookmarks: [old], pending: 'stale' }), isTextBookmark),
    { bookmarks: [], pending: null });
  state.raw = '{broken';
  await sync.start();
  assert.equal(state.snapshot.status, 'saved');
  assert.deepEqual(state.writes, []);
});
