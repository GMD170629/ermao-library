import assert from 'node:assert/strict';
import test from 'node:test';
import { DEFAULT_READER_PREFERENCES, normalizeReaderPreferences } from '@shuku/reader-core';
import {
  readDeviceReaderPreferences, writeDeviceReaderPreferences, clearDeviceReaderPreferences, READER_DEVICE_PREFERENCES_KEY,
  followsComicDeviceDirection, readComicDoubleTap, readComicGuide, readComicSinglePages, rememberComicGuide,
  toggleComicSinglePage, writeComicDoubleTap
} from './reader-device-preferences';
import { userDevicePreferenceKey } from './user-preferences';

function withComicStorage(run: (records: Map<string, string>) => void) {
  const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
  const records = new Map<string, string>();
  Object.defineProperty(globalThis, 'window', { configurable: true, value: {
    localStorage: {
      getItem: (key: string) => records.get(key) ?? null,
      setItem: (key: string, value: string) => records.set(key, value),
      removeItem: (key: string) => records.delete(key)
    },
    dispatchEvent: () => true
  } });
  try {
    run(records);
  } finally {
    if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow);
    else Reflect.deleteProperty(globalThis, 'window');
  }
}

test('book overrides survive rotation, follow explicit reading direction and isolate insert pages by volume', () => {
  withComicStorage(() => {
    const scope = { bookId: 'book', resourceId: 'first', landscape: true, direction: 'rtl' } as const;
    const portrait = { ...scope, landscape: false };
    const other = { ...scope, bookId: 'other', resourceId: 'third' };
    const second = { ...scope, resourceId: 'second', direction: 'ltr' } as const;
    const initial = readDeviceReaderPreferences('alice', {}, scope);
    assert.equal(followsComicDeviceDirection('alice', scope, scope.direction), false);
    assert.equal(followsComicDeviceDirection('alice', scope), true);
    assert.equal(initial.comic.direction, 'rtl');
    const landscape = normalizeReaderPreferences({ comic: {
      ...initial.comic, imageFit: 'contain', spreadMode: 'double', trimMargins: true, widePageMode: 'rtl'
    } });
    writeDeviceReaderPreferences('alice', landscape, scope);
    assert.deepEqual(readDeviceReaderPreferences('alice', {}, scope), landscape);
    const line = { ...scope, resumeAtLine: true };
    assert.equal(readDeviceReaderPreferences('bob', {}, line).comic.flow, 'scrolled');
    assert.equal(readDeviceReaderPreferences('alice', {}, line).comic.flow, 'paginated');
    const rotated = readDeviceReaderPreferences('alice', {}, portrait);
    assert.equal(rotated.comic.trimMargins, true);
    assert.equal(rotated.comic.spreadMode, initial.comic.spreadMode);
    assert.equal(rotated.comic.imageFit, initial.comic.imageFit);
    assert.equal(readDeviceReaderPreferences('alice', {}, second).comic.direction, 'ltr');
    assert.deepEqual(readDeviceReaderPreferences('alice', {}, other), initial);
    writeDeviceReaderPreferences('alice', { ...rotated, comic: { ...rotated.comic, direction: 'ltr' } }, portrait);
    assert.equal(followsComicDeviceDirection('alice', scope), false);
    assert.equal(readDeviceReaderPreferences('alice', {}, scope).comic.direction, 'ltr');
    assert.equal(readDeviceReaderPreferences('bob', {}, scope).comic.direction, 'rtl');
    assert.deepEqual(toggleComicSinglePage('alice', scope, 14), [14]);
    assert.deepEqual(readComicSinglePages('alice', second), []);
    assert.deepEqual(toggleComicSinglePage('alice', other, 5), [5]);
    clearDeviceReaderPreferences('alice', {}, scope);
    assert.deepEqual(readDeviceReaderPreferences('alice', {}, scope), initial);
    assert.deepEqual(readComicSinglePages('alice', scope), []);
    assert.deepEqual(toggleComicSinglePage('alice', other, 5), []);
  });
});

test('guidance belongs to the book, focus belongs to a volume and double tap is an account preference', () => {
  withComicStorage(records => {
    const scope = { bookId: 'book', resourceId: 'first' };
    const position = { page: 3, index: 2, point: { x: 0.125, y: 0.75 } };
    assert.equal(readComicDoubleTap('alice'), 'off');
    rememberComicGuide('alice', scope, position);
    toggleComicSinglePage('alice', scope, 4);
    writeComicDoubleTap('alice', 'zoom');
    assert.equal(readComicDoubleTap('alice'), 'zoom');
    const gestureKey = [...records.keys()].find(key => key.endsWith(':comic-double-tap'))!;
    records.set(gestureKey, 'invalid');
    assert.equal(readComicDoubleTap('alice'), 'off');
    records.set(gestureKey, 'guide'); // Existing opt-in from the old toggle.
    assert.deepEqual(readComicGuide('alice', scope), position);
    assert.deepEqual(readComicGuide('alice', { ...scope, resourceId: 'next' }), { page: 0, index: 0 });
    assert.equal(readComicGuide('alice', { ...scope, bookId: 'other' }), undefined);
    assert.equal(readComicGuide('bob', scope), undefined);
    assert.equal(readComicDoubleTap('bob'), 'off');
    const key = [...records.keys()].find(key => key.endsWith(':comic:book'))!;
    const record = JSON.parse(records.get(key)!);
    record.guide.point.x = -1;
    records.set(key, JSON.stringify(record));
    assert.deepEqual(readComicGuide('alice', scope), { page: 3, index: 2 });
    record.guide.page = 0.5;
    records.set(key, JSON.stringify(record));
    assert.equal(readComicGuide('alice', scope), undefined);
    rememberComicGuide('alice', scope);
    assert.deepEqual(readComicSinglePages('alice', scope), [4]);
    assert.equal(readComicDoubleTap('alice'), 'guide');
    rememberComicGuide('alice', scope, position);
    clearDeviceReaderPreferences('alice', {}, scope);
    assert.equal(readComicGuide('alice', scope), undefined);
    assert.equal(readComicDoubleTap('alice'), 'off');
  });
});

test('device storage ignores non-V6 snapshots without rewriting them', () => {
  const records = new Map<string, string>();
  const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
  let writes = 0;
  Object.defineProperty(globalThis, 'window', { configurable: true, value: {
    localStorage: {
      getItem: (key: string) => records.get(key) ?? null,
      setItem: () => { writes += 1; },
      removeItem: () => undefined
    }
  } });
  try {
    const key = userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, 'alice');
    for (const snapshot of [{ epub: { fontSize: 24 } }, { ...DEFAULT_READER_PREFERENCES, schemaVersion: 5 }]) {
      const encoded = JSON.stringify(snapshot);
      records.set(key, encoded);
      assert.deepEqual(readDeviceReaderPreferences('alice', {}), DEFAULT_READER_PREFERENCES);
      assert.equal(records.get(key), encoded);
    }
    assert.equal(writes, 0);
  } finally {
    if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow);
    else Reflect.deleteProperty(globalThis, 'window');
  }
});

test('existing V6 controls survive reopening a book and editing another format', () => {
  withComicStorage((records) => {
    const key = userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, 'alice');
    const zones = ['none', 'menu', 'next', 'previous', 'menu', 'next', 'auto', 'search', 'bookmark'];
    const keys = { PageUp: 'next', wheelDown: 'contents' };
    records.set(key, JSON.stringify({
      schemaVersion: 6, interaction: { tapZones: 'reversed', swipePageTurn: false, keyboardPageTurn: false },
      epub: { comfort: { zones, keys } }
    }));
    const book = { bookId: 'one', resourceId: 'volume', landscape: false };
    const original = readDeviceReaderPreferences('alice', {}, book);
    writeDeviceReaderPreferences('alice', { ...original, comic: { ...original.comic, tapLayout: 'left' } }, book);
    const text = readDeviceReaderPreferences('alice', {});
    writeDeviceReaderPreferences('alice', { ...text, epub: { ...text.epub, fontSize: 21 } });
    const reopened = readDeviceReaderPreferences('alice', {}, book);
    assert.equal(reopened.comic.tapLayout, 'left');
    assert.equal(readDeviceReaderPreferences('alice', {}, { ...book, bookId: 'two' }).comic.tapLayout, 'edges');
    assert.equal(reopened.interaction.tapZones, 'reversed');
    assert.equal(reopened.interaction.keyboardPageTurn, false);
    assert.equal(reopened.interaction.swipePageTurn, false);
    assert.deepEqual(reopened.epub.comfort.zones, zones);
    assert.deepEqual(reopened.epub.comfort.keys, keys);
    assert.deepEqual(reopened.epub.comfort.profiles, {});
  });
});

test('reader reset preserves unrelated layouts and text auto-reading timing', () => {
  const saved = normalizeReaderPreferences({
    epub: { fontSize: 26, comfort: {
      turnSeconds: 23, scrollSpeed: 44, showTitle: true,
      profiles: {
        comic: { preset: 'left', zones: [], keys: { j: 'next' } },
        pdf: { preset: 'grid', zones: [], keys: {} }
      }
    } },
    comic: { zoom: 1.7 }, pdf: { rotation: 90 }
  });
  withComicStorage(() => {
    writeDeviceReaderPreferences('alice', saved);
    clearDeviceReaderPreferences('alice', {}, undefined, 'pdf');
    const next = readDeviceReaderPreferences('alice', {});
    assert.equal(next.epub.fontSize, 26);
    assert.equal(next.epub.comfort.turnSeconds, 23);
    assert.equal(next.epub.comfort.scrollSpeed, 44);
    assert.equal(next.epub.comfort.showTitle, false);
    assert.deepEqual(next.epub.comfort.profiles, { comic: saved.epub.comfort.profiles.comic });
    assert.equal(next.comic.zoom, 1.7);
    assert.equal(next.pdf.rotation, 90);
  });
});

test('local preferences and global-format reset are account-isolated and make no network requests', () => {
  const records = new Map<string, string>();
  const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
  const originalFetch = globalThis.fetch;
  let writes = 0;
  const events: Event[] = [];
  const windowPort = {
    localStorage: {
      getItem: (key: string) => records.get(key) ?? null,
      setItem: (key: string, value: string) => { writes += 1; records.set(key, value); },
      removeItem: (key: string) => records.delete(key)
    },
    dispatchEvent: (event: Event) => { events.push(event); return true; }
  };
  Object.defineProperty(globalThis, 'window', { configurable: true, value: windowPort });
  globalThis.fetch = () => { throw new Error('Reader preferences must never synchronize'); };
  try {
    const key = userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, 'alice');
    records.set(key, JSON.stringify(DEFAULT_READER_PREFERENCES));
    records.set('download-record', 'original-book');
    records.set('progress-record', 'exact-location-v4');
    assert.deepEqual(readDeviceReaderPreferences('alice', {}), DEFAULT_READER_PREFERENCES);
    assert.equal(writes, 0);
    const customized = normalizeReaderPreferences({ epub: { fontSize: 24 }, comic: { zoom: 1.7 }, pdf: { rotation: 90 } });
    writeDeviceReaderPreferences('bob', customized);
    writeDeviceReaderPreferences('alice', customized);
    clearDeviceReaderPreferences('alice');
    assert.deepEqual(readDeviceReaderPreferences('alice', {}), DEFAULT_READER_PREFERENCES);
    assert.deepEqual(readDeviceReaderPreferences('bob', {}), customized);
    assert.equal(records.get('download-record'), 'original-book');
    assert.equal(records.get('progress-record'), 'exact-location-v4');
    records.set(key, '{invalid');
    const writesBeforeFailure = writes;
    readDeviceReaderPreferences('alice', {});
    assert.equal(records.get(key), '{invalid');
    assert.equal(writes, writesBeforeFailure);
    assert.equal(events.length, 3);
    const fonts = [{ id: 'font1', name: 'Imported' }];
    writeDeviceReaderPreferences('alice', normalizeReaderPreferences({ epub: {
      fontSize: 24, personal: { fonts, chineseFont: 'font1' }
    } }));
    clearDeviceReaderPreferences('alice');
    const reset = readDeviceReaderPreferences('alice', {});
    assert.deepEqual(reset.epub.personal.fonts, fonts);
    assert.equal(reset.epub.personal.chineseFont, '');
    assert.equal(reset.epub.fontSize, DEFAULT_READER_PREFERENCES.epub.fontSize);
  } finally {
    globalThis.fetch = originalFetch;
    if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow);
    else Reflect.deleteProperty(globalThis, 'window');
  }
});
