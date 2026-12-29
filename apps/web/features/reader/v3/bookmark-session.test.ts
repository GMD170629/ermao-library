import assert from 'node:assert/strict';
import test from 'node:test';
import pdfReader from '../../../../../packages/reader-contracts/fixtures/pdf-reader-v1.json';
import { pdfBookmarkPage } from './adapters/pdf-locator';
import fixture from '../../../../../packages/reader-contracts/fixtures/comic-bookmarks-v1.json';
import enhancements from '../../../../../packages/reader-contracts/fixtures/comic-enhancements-v1.json';
import { comicBookmarkRegion, comicPageResolver } from './adapters/comic-locator';
import { comicTapIntent } from './input-router';
import { ReaderBookmarkSession } from './bookmark-session';
import { readBookmarkState, readerBookmarkId, type ReaderBookmark, type ReaderBookmarkState, type RemoteReaderBookmarks } from './bookmarks';

function response(bookmarks: ReaderBookmark[], etag: string | null = '"v1"'): RemoteReaderBookmarks {
  return { bookmarks, etag };
}

const resolvePage = comicPageResolver(Array.from({ length: 42 }, (_, pageIndex) => ({
  pageIndex, resourceHref: `pages/${pageIndex}`
})));

function entry(number: number): ReaderBookmark {
  const href = `pages/${number - 1}`;
  return {
    id: `comic:position:${href}:${number - 1}`,
    label: `Page ${number}`,
    createdAt: '2026-07-19T00:00:00.000Z',
    position: {
      locator: { href, type: 'image/jpeg', locations: { progression: 0 }, extension: [42, 'keep'] },
      presentation: {
        currentHref: href, chapter: null, playback: null, page: { number, total: 42 },
        displayPercent: 0, totalProgression: 0
      }
    }
  };
}

function setup(local: ReaderBookmark[] = [], pendingIds: string[] = []) {
  let raw = JSON.stringify({ bookmarks: local, pendingIds });
  const writes: ReaderBookmark[][] = [];
  let state: ReaderBookmarkState = { bookmarks: [], pendingIds: [] };
  const ports = {
    resolvePage,
    read: () => raw,
    write: (value: string) => { raw = value; },
    load: async () => response([]),
    replace: async (next: ReaderBookmark[]) => {
      writes.push(next);
      return response(next);
    },
    onChange: (value: ReaderBookmarkState) => { state = value; },
    onStorageError: () => assert.fail('storage error')
  };
  return { ports, writes, state: () => state, saved: () => readBookmarkState(raw) };
}

test('tap layouts and canonical image fragments match the shared mobile samples', () => {
  for (const { x, y, layout, zones, rtl, vertical, action } of enhancements.taps) {
    const result = comicTapIntent(x, y, layout as Parameters<typeof comicTapIntent>[2],
      zones as Parameters<typeof comicTapIntent>[3], rtl, vertical);
    assert.equal(result, action === 'controls' ? 'toggle-controls' : action);
  }
  for (const { fragment, rect } of enhancements.areas) {
    const position = entry(18).position;
    const area = comicBookmarkRegion({
      ...position, locator: { href: 'pages/17', type: 'image/jpeg', locations: { fragments: ['legacy', fragment] } }
    });
    assert.deepEqual(area && [area.left, area.top, area.right, area.bottom], rect);
  }
});

test('renaming a legacy area bookmark keeps its original locator and supports undo', async () => {
  const page = entry(18);
  const original: ReaderBookmark = {
    ...page,
    position: {
      ...page.position,
      locator: { href: 'pages/17', type: 'image/jpeg', locations: { fragments: ['xywh=percent:10,20,40,30'] } }
    }
  };
  const env = setup();
  env.ports.load = async () => response([original]);
  const owner = new ReaderBookmarkSession(env.ports);
  await owner.start();
  assert.equal(owner.rename(original.id, '  '), false);
  assert.equal(owner.rename(original.id, '  城市地图  '), true);
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(env.writes.at(-1), [{ ...original, label: '城市地图' }]);
  assert.equal(owner.undo(), true);
  assert.deepEqual(env.state().bookmarks, [original]);
  owner.close();
});

for (const sample of fixture.cases) {
  test(`comic bookmarks · ${sample.id}`, async () => {
    const env = setup(sample.local.map(entry), sample.pending.map((number) => entry(number).id));
    env.ports.load = async () => response(sample.remote.map(entry));
    const session = new ReaderBookmarkSession(env.ports);
    await session.start();
    const expected = sample.expected.map(entry);
    assert.deepEqual(env.saved(), { bookmarks: expected, pendingIds: [] });
    assert.deepEqual(env.writes, sample.pending.length ? [expected] : []);
    session.close();
  });
}

test('offline deletion of the last bookmark survives reopening and reconnect', async () => {
  const env = setup();
  const first = new ReaderBookmarkSession({
    ...env.ports, load: async () => response([entry(18)]),
    replace: async () => { throw new Error('offline'); }
  });
  await first.start();
  assert.equal(first.remove(entry(18).id), true);
  await new Promise((resolve) => setImmediate(resolve));
  first.close();
  assert.deepEqual(env.saved(), { bookmarks: [], pendingIds: [entry(18).id] });
  let offline = true;
  const reopened = new ReaderBookmarkSession({
    ...env.ports, load: async () => {
      if (offline) throw new Error('offline');
      return response([entry(18)]);
    }
  });
  await reopened.start();
  assert.deepEqual(env.state(), env.saved());
  offline = false;
  await reopened.synchronize();
  assert.deepEqual(env.writes, [[]]);
  assert.deepEqual(env.saved().pendingIds, []);
  reopened.close();
});

test('latest changes win during both GET and PUT, with one PUT at a time and undo scoped to the edited page', async () => {
  const env = setup();
  let release!: () => void;
  const first = new Promise<void>((resolve) => { release = resolve; });
  const session = new ReaderBookmarkSession({
    ...env.ports,
    load: async () => response([entry(2)]),
    replace: async (values) => {
      env.writes.push(values);
      if (env.writes.length === 1) await first;
      return response(values);
    }
  });
  const opening = session.start();
  assert.ok(session.toggle(entry(18).position, '18'));
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(env.writes[0].map((item) => item.id), [entry(2).id, entry(18).id]);
  session.remove(entry(18).id);
  session.remove(entry(2).id);
  assert.ok(session.undo());
  assert.equal(env.writes.length, 1);
  assert.deepEqual(env.saved().bookmarks, [entry(2)]);
  release();
  await opening;
  assert.deepEqual(env.writes[1], [entry(2)]);
  assert.deepEqual(env.saved(), { bookmarks: [entry(2)], pendingIds: [] });
  session.close();
});

test('old web and native IDs refer to one physical page, preserve the full Locator, and cannot commit after close', async () => {
  const env = setup();
  const original = entry(18);
  const session = new ReaderBookmarkSession({
    ...env.ports,
    read: () => JSON.stringify([{ ...original, id: 'old-web-digest' }, original]),
    load: async () => response([original])
  });
  const pending = session.start();
  assert.deepEqual(env.state().bookmarks, [original]);
  assert.ok(session.toggle({
    locator: { ...original.position.locator, locations: { position: 18, totalProgression: 0.42 } },
    presentation: { ...original.position.presentation, displayPercent: 42 }
  }, 'page'));
  session.close();
  await pending;
  assert.deepEqual(env.saved().bookmarks, []);
  assert.equal(env.writes.length, 0);
});

test('upgrading cached mobile bookmarks does not resurrect a deletion or lose an old Web addition', async () => {
  const env = setup();
  const addition = entry(33);
  const old = { ...addition, id: readerBookmarkId(addition.position) };
  const session = new ReaderBookmarkSession({
    ...env.ports, read: () => JSON.stringify([entry(18), old]), load: async () => response([entry(2)])
  });
  await session.start();
  assert.deepEqual(env.saved(), { bookmarks: [entry(2), addition], pendingIds: [] });
  assert.deepEqual(env.writes, [[entry(2), addition]]);
  session.close();
});

test('a stale open reader retries only its own deletion after another device replaces the collection', async () => {
  const env = setup();
  let server = response([entry(2), entry(18)]);
  const headers: Array<string | null> = [];
  const session = new ReaderBookmarkSession({
    ...env.ports,
    load: async () => server,
    replace: async (bookmarks, etag) => {
      headers.push(etag);
      if (etag !== server.etag) return null;
      server = response(bookmarks, '"v3"');
      return server;
    }
  });
  await session.start();
  server = response([entry(18), entry(33)], '"v2"');
  assert.ok(session.remove(entry(18).id));
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(headers, ['"v1"', '"v2"']);
  assert.deepEqual(server.bookmarks, [entry(33)]);
  assert.deepEqual(env.saved(), { bookmarks: [entry(33)], pendingIds: [] });
  assert.ok(session.undo());
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(server.bookmarks, [entry(18), entry(33)]);
  session.close();
});

test('a legacy server is refreshed before replacing bookmarks in an open reader', async () => {
  const env = setup();
  let server = [entry(2), entry(18)];
  const session = new ReaderBookmarkSession({ ...env.ports, load: async () => response(server, null) });
  await session.start();
  server = [entry(18), entry(33)];
  assert.ok(session.remove(entry(18).id));
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(env.writes, [[entry(33)]]);
  session.close();
});

test('unavailable local storage still allows viewing remote bookmarks and never reports unsaved edits as successful', async () => {
  const env = setup();
  let failures = 0;
  const session = new ReaderBookmarkSession({
    ...env.ports,
    load: async () => response([entry(18)]),
    write: () => { throw new Error('quota'); },
    onStorageError: () => { failures++; }
  });
  await session.start();
  assert.deepEqual(env.state().bookmarks, [entry(18)]);
  assert.equal(session.remove(entry(18).id), false);
  assert.deepEqual(env.state().bookmarks, [entry(18)]);
  assert.equal(env.writes.length, 0);
  assert.equal(failures, 2);
  session.close();
});

test('PDF bookmark identity is the physical page in the engine locator only', () => {
  for (const { href, position, id } of pdfReader.bookmarks) {
    const report = { ...entry(1).position, locator: { href, type: 'application/pdf', locations: { position } } };
    assert.equal(pdfBookmarkPage(report, pdfReader.pageCount)?.bookmarkId ?? null, id);
  }
});

test('PDF offline edits retain a custom native ID, undo and remove competing aliases on reconnect', async () => {
  const native = {
    ...entry(2), id: 'ios-legacy', label: '速查表',
    position: { ...entry(2).position,
      locator: { href: 'publication.pdf', type: 'application/pdf', locations: { position: 2 }, extension: [42] } }
  };
  const web = { ...native, id: 'v5:old', label: '第 2 / 4 页', createdAt: '2026-08-01T00:00:00Z',
    position: { ...entry(1).position, locator: { href: 'document.pdf', type: 'application/pdf', locations: { position: 2 } } } };
  const env = setup([native, web]);
  let online = false;
  const ports = {
    ...env.ports, resolvePage: pdfBookmarkPage,
    online: () => online,
    load: async () => response([web, native])
  };
  const owner = new ReaderBookmarkSession(ports);
  await owner.start();
  assert.deepEqual(env.state().bookmarks, [native]);
  assert.ok(owner.rename(native.id, '  新名称  '));
  assert.deepEqual(env.saved().bookmarks, [{ ...native, label: '新名称' }]);
  assert.ok(owner.toggle(web.position, 'Page 2'));
  assert.deepEqual(env.saved(), { bookmarks: [], pendingIds: ['page:pdf:position:1'] });
  assert.ok(owner.undo());
  assert.deepEqual(env.saved().bookmarks, [{ ...native, label: '新名称' }]);
  assert.ok(owner.remove(native.id));
  owner.close();
  online = true;
  const reopened = new ReaderBookmarkSession(ports);
  await reopened.start();
  assert.deepEqual(env.writes, [[]]);
  assert.ok(reopened.toggle(native.position, 'Page 2'));
  assert.equal(env.saved().bookmarks[0]?.id, 'pdf:position:1');
  assert.ok(reopened.undo());
  assert.deepEqual(env.saved().bookmarks, []);
  reopened.close();
});

test('PDF offline deletion follows the physical page when another device reuses a wire ID', async () => {
  const mark = (id: string, position: number) => ({ ...entry(position), id,
    position: { ...entry(position).position, locator: {
      href: 'document.pdf', type: 'application/pdf', locations: { position }
    } }
  });
  for (const id of ['legacy', 'pdf:position:1']) {
    const env = setup([mark(id, 2)]);
    const offline = new ReaderBookmarkSession({ ...env.ports, resolvePage: pdfBookmarkPage, online: () => false });
    await offline.start();
    assert.ok(offline.remove(id));
    offline.close();
    const other = mark(id, 4);
    const reopened = new ReaderBookmarkSession({ ...env.ports, resolvePage: pdfBookmarkPage,
      load: async () => response([mark('replacement', 2), other]) });
    await reopened.start();
    assert.deepEqual(env.writes, [[other]]);
    assert.deepEqual(env.saved(), { bookmarks: [other], pendingIds: [] });
    reopened.close();
  }
});

test('PDF rejects adding a bookmark when a different page or unresolved locator owns its generated ID', async () => {
  const target = { ...entry(2).position, locator: {
    href: 'document.pdf', type: 'application/pdf', locations: { position: 2 }
  } };
  for (const locations of [{ position: 3 }, { progression: 0 }]) {
    const legacy = { ...entry(3), id: 'pdf:position:1', label: '不能覆盖',
      position: { ...target, locator: { ...target.locator, locations } } };
    const env = setup([legacy]);
    const owner = new ReaderBookmarkSession({ ...env.ports, resolvePage: pdfBookmarkPage, online: () => false });
    await owner.start();
    assert.equal(owner.toggle(target, 'Page 2'), false);
    assert.equal(owner.undo(), false);
    assert.deepEqual(env.state(), { bookmarks: [legacy], pendingIds: [] });
    assert.deepEqual(env.saved(), env.state());
    owner.close();

    const alias = { ...entry(2), id: 'ios-legacy', position: target };
    const both = setup([alias, legacy]);
    const records = new ReaderBookmarkSession({ ...both.ports, resolvePage: pdfBookmarkPage,
      load: async () => response([alias, legacy], null) });
    await records.start();
    assert.deepEqual(both.state().bookmarks, [alias, legacy]);
    assert.ok(records.toggle(target, 'Page 2'));
    await new Promise((resolve) => setImmediate(resolve));
    assert.deepEqual(both.writes, [[legacy]]);
    assert.deepEqual(both.saved().bookmarks, [legacy]);
    assert.ok(records.undo());
    assert.deepEqual(both.saved().bookmarks, [alias, legacy]);
    records.close();

    const conflict = setup([{ ...alias, id: legacy.id }], [legacy.id]);
    let conflicts = 0;
    const stale = new ReaderBookmarkSession({ ...conflict.ports, resolvePage: pdfBookmarkPage,
      load: async () => response([legacy]), onSyncError: () => { conflicts++; } });
    await stale.start();
    assert.equal(conflicts, 1);
    assert.deepEqual(conflict.writes, []);
    assert.deepEqual(conflict.saved().pendingIds, [legacy.id]);
    stale.close();
  }
});
