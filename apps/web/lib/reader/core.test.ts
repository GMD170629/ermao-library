import assert from 'node:assert/strict';
import test from 'node:test';
import {
  DEFAULT_READER_PREFERENCES,
  createReaderSessionState,
  nextOperationToken,
  normalizeReaderPreferences,
  readerSessionReducer,
  type ReaderAdapterEvent,
  type ReaderCapabilities
} from '@shuku/reader-core';

const capabilities: ReaderCapabilities = {
  readingDirection: 'ltr',
  canGoNext: true,
  canGoPrevious: true,
  canJumpToProgress: true,
  canJumpToHref: true,
  canJumpToIndex: true,
  canZoom: false,
  canSelectText: true,
  supportsPagination: true,
  supportsScrolling: false,
  supportsSpreads: false
};

test('normalizes a partial V6 preference snapshot and invalid current values', () => {
  const preferences = normalizeReaderPreferences({
    schemaVersion: 6,
    appearance: { theme: 'warm' },
    epub: {
      fontSize: 80,
      lineHeight: 1.87,
      pageWidth: 2000,
      fontFamily: 'not-a-font',
      pageTurnAnimation: 'off'
    },
    comic: {
      direction: 'rtl',
      spreadMode: 'double',
      imageFit: 'contain',
      imageVariant: 'data-saver',
      zoom: 1.63
    },
    pdf: { zoom: 1.63 }
  });

  assert.deepEqual(preferences, {
    schemaVersion: 6,
    appearance: { theme: 'warm', themeMode: 'manual' },
    speech: { speed: 1, voice: null },
    display: { progressStyle: 'auto', showClock: false },
    interaction: {
      tapZones: 'standard',
      swipePageTurn: true,
      keyboardPageTurn: true,
      volumeKeyPageTurn: false,
      keepScreenAwake: false
    },
    epub: {
      readingProgression: 'ltr',
      writingMode: 'horizontal',
      fontSize: 30,
      lineHeight: 1.87,
      pageWidth: 1350,
      fontFamily: 'pingfang',
      fontWeight: 400,
      letterSpacing: 0,
      pageMargin: 'standard',
      spreadMode: 'single',
      pageTurnAnimation: 'off',
      flow: 'paginated',
      comfort: DEFAULT_READER_PREFERENCES.epub.comfort,
      design: DEFAULT_READER_PREFERENCES.epub.design,
      personal: DEFAULT_READER_PREFERENCES.epub.personal,
      typography: {
        paragraphIndent: 2,
        paragraphSpacing: 0,
        textAlign: 'publisher',
        preservePublisherStyles: false,
      },
      optimization: {
        enabled: true,
        deduplicateIndent: true,
        indentUnindented: true
      }
    },
    comic: {
      direction: 'rtl',
      spreadMode: 'double',
      pageTurnAnimation: 'slide',
      imageFit: 'contain',
      imageVariant: 'data-saver',
      zoom: 1.63,
      pageWidth: 1350,
      flow: 'paginated',
      widePageMode: 'whole',
      verticalPaging: false,
      stripInset: 0,
      stripGap: 0,
      tapLayout: 'edges',
      turnSeconds: 8,
      scrollSpeed: 36,
      brightness: 100,
      contrast: 100,
      whiteBalance: false,
      sharpen: false,
      descreen: false,
      skipRead: false,
      skipDuplicates: false,
      trimMargins: false,
      coverSingle: false,
      pageGap: 0
    },
    pdf: { zoom: 1.63, pageWidth: 1350, fit: 'page', flow: 'paged', lockHorizontal: false, paper: 'auto',
      turnSeconds: 8, scrollSpeed: 36,
      preserveColors: true, rotation: 0, cropMargins: 'off', cropLeft: 5, cropTop: 5, cropRight: 5, cropBottom: 5 }
  });
});

test('PDF timer and scrolling speed stay within the catalog bounds independently of comics', () => {
  const result = normalizeReaderPreferences({
    pdf: { turnSeconds: 180, scrollSpeed: 0 }, comic: { turnSeconds: 12, scrollSpeed: 55 }
  });
  assert.equal(result.pdf.turnSeconds, 120);
  assert.equal(result.pdf.scrollSpeed, 5);
  assert.equal(result.comic.turnSeconds, 12);
  assert.equal(result.comic.scrollSpeed, 55);
});

test('preserves an explicitly saved PDF width fit preference', () => {
  const preferences = normalizeReaderPreferences({
    pdf: { fit: 'width' }
  });

  assert.equal(preferences.pdf.fit, 'width');
});

test('rejects an unsupported preference schema version', () => {
  assert.throws(() => normalizeReaderPreferences({ schemaVersion: 5 }), /schema version/);
});

test('rejects unsupported preference fields and values', () => {
  assert.throws(() => normalizeReaderPreferences({ theme: 'warm' }), /preference fields/);
  assert.throws(() => normalizeReaderPreferences({ schemaVersion: 6, comic: { mode: 'double' } }), /preference fields/);
  assert.throws(() => normalizeReaderPreferences({ schemaVersion: 6, epub: { pageTurnAnimation: 'kindle' } }), /page-turn animation/);
  assert.throws(() => normalizeReaderPreferences({ schemaVersion: 6, comic: { flow: 'vertical' } }), /comic reader flow/);
  assert.throws(() => normalizeReaderPreferences({ schemaVersion: 6, pdf: { flow: 'scrolled' } }), /PDF reader flow/);
});

test('normalizes V6 display, theme, EPUB, comic, and PDF settings', () => {
  const preferences = normalizeReaderPreferences({
    schemaVersion: 6,
    appearance: { theme: 'green', themeMode: 'system' },
    display: { progressStyle: 'remaining', showClock: true },
    interaction: { keepScreenAwake: true },
    epub: { readingProgression: 'rtl', writingMode: 'vertical', fontWeight: 700, letterSpacing: 0.08, pageMargin: 'wide', spreadMode: 'auto' },
    comic: { flow: 'scrolled', coverSingle: true, pageGap: 16 },
    pdf: { flow: 'paged', rotation: 270, cropMargins: 'auto' }
  });

  assert.equal(preferences.appearance.theme, 'green');
  assert.equal(preferences.appearance.themeMode, 'system');
  assert.deepEqual(preferences.display, { progressStyle: 'remaining', showClock: true });
  assert.equal(preferences.interaction.keepScreenAwake, true);
  assert.equal(preferences.epub.readingProgression, 'rtl');
  assert.equal(preferences.epub.writingMode, 'vertical');
  assert.deepEqual(
    { fontWeight: preferences.epub.fontWeight, letterSpacing: preferences.epub.letterSpacing, pageMargin: preferences.epub.pageMargin, spreadMode: preferences.epub.spreadMode },
    { fontWeight: 700, letterSpacing: 0.08, pageMargin: 'wide', spreadMode: 'auto' }
  );
  assert.deepEqual(
    { flow: preferences.comic.flow, coverSingle: preferences.comic.coverSingle, pageGap: preferences.comic.pageGap },
    { flow: 'scrolled', coverSingle: true, pageGap: 16 }
  );
  assert.deepEqual(
    { flow: preferences.pdf.flow, rotation: preferences.pdf.rotation, cropMargins: preferences.pdf.cropMargins },
    { flow: 'paged', rotation: 270, cropMargins: 'auto' }
  );
});

test('normalizes interaction and smart typography preferences without weakening safe defaults', () => {
  const preferences = normalizeReaderPreferences({
    interaction: {
      tapZones: 'reversed',
      swipePageTurn: false,
      keyboardPageTurn: false,
      volumeKeyPageTurn: true
    },
    epub: {
      typography: {
        paragraphIndent: 8,
        paragraphSpacing: 0.76,
        textAlign: 'justify',
        preservePublisherStyles: true,
      },
      optimization: {
        enabled: false,
        deduplicateIndent: false,
        indentUnindented: false
      }
    }
  });

  assert.deepEqual(preferences.interaction, {
    tapZones: 'reversed',
    swipePageTurn: false,
    keyboardPageTurn: false,
    volumeKeyPageTurn: true,
    keepScreenAwake: false
  });
  assert.deepEqual(preferences.epub.typography, {
    paragraphIndent: 4,
    paragraphSpacing: 0.76,
    textAlign: 'justify',
    preservePublisherStyles: true,
  });
  assert.deepEqual(preferences.epub.optimization, {
    enabled: false,
    deduplicateIndent: false,
    indentUnindented: false
  });
});

test('session reducer rejects stale operations and events from another session', () => {
  let state = createReaderSessionState('session-current', normalizeReaderPreferences(null), 'reflowable');
  const bootstrap = nextOperationToken(state, 'bootstrap');
  state = readerSessionReducer(state, { type: 'operation/begin', operation: bootstrap });
  state = readerSessionReducer(state, {
    type: 'adapter/event',
    event: {
      type: 'phase-changed',
      sessionId: state.sessionId,
      operation: bootstrap,
      occurredAt: 1,
      phase: 'loading-content'
    }
  });
  assert.equal(state.phase, 'loading-content');
  state = readerSessionReducer(state, {
    type: 'adapter/event',
    event: {
      type: 'phase-changed',
      sessionId: state.sessionId,
      operation: bootstrap,
      occurredAt: 1,
      phase: 'generating-pagination'
    }
  });
  state = readerSessionReducer(state, {
    type: 'adapter/event',
    event: {
      type: 'pagination-progress',
      sessionId: state.sessionId,
      operation: bootstrap,
      occurredAt: 1,
      completed: 12,
      total: 20,
      percent: 60
    }
  });
  assert.deepEqual(state.paginationProgress, { completed: 12, total: 20, percent: 60 });
  const ready: ReaderAdapterEvent = {
    type: 'ready',
    sessionId: state.sessionId,
    operation: bootstrap,
    occurredAt: 1,
    capabilities,
    location: { kind: 'reflowable', format: 'epub', cfi: 'epubcfi(/6/2)' }
  };
  state = readerSessionReducer(state, { type: 'adapter/event', event: ready });
  assert.equal(state.lifecycle, 'ready');
  assert.equal(state.paginationProgress, null);
  state = readerSessionReducer(state, {
    type: 'adapter/event',
    event: { type: 'metadata-changed', sessionId: state.sessionId, operation: bootstrap, occurredAt: 1, totalPages: 321 }
  });
  assert.equal(state.totalPages, 321);
  state = readerSessionReducer(state, {
    type: 'adapter/event',
    event: {
      type: 'navigation-changed',
      sessionId: state.sessionId,
      operation: bootstrap,
      occurredAt: 1,
      items: [{ id: 'chapter-1', label: 'Chapter 1', href: 'chapter-1.xhtml' }]
    }
  });
  assert.deepEqual(state.navigationItems, [{ id: 'chapter-1', label: 'Chapter 1', href: 'chapter-1.xhtml' }]);

  const firstNavigation = nextOperationToken(state, 'navigation');
  state = readerSessionReducer(state, { type: 'operation/begin', operation: firstNavigation });
  const currentNavigation = nextOperationToken(state, 'navigation');
  state = readerSessionReducer(state, { type: 'operation/begin', operation: currentNavigation });

  const beforeStale = state;
  state = readerSessionReducer(state, {
    type: 'adapter/event',
    event: {
      type: 'location-changed',
      sessionId: state.sessionId,
      operation: firstNavigation,
      occurredAt: 2,
      location: { kind: 'reflowable', format: 'epub', cfi: 'epubcfi(/6/4)' },
      percent: 20
    }
  });
  assert.strictEqual(state, beforeStale);

  state = readerSessionReducer(state, {
    type: 'adapter/event',
    event: {
      type: 'location-changed',
      sessionId: state.sessionId,
      operation: currentNavigation,
      occurredAt: 3,
      location: { kind: 'reflowable', format: 'epub', cfi: 'epubcfi(/6/8)' },
      percent: 150
    }
  });
  assert.deepEqual(state.location, { kind: 'reflowable', format: 'epub', cfi: 'epubcfi(/6/8)' });
  assert.equal(state.percent, 100);

  const beforeForeign = state;
  state = readerSessionReducer(state, {
    type: 'adapter/event',
    event: { ...ready, sessionId: 'session-old' }
  });
  assert.strictEqual(state, beforeForeign);
});

test('disposed sessions are immutable', () => {
  const initial = createReaderSessionState('session', normalizeReaderPreferences(null), 'pdf');
  const disposed = readerSessionReducer(initial, { type: 'session/dispose' });
  const operation = nextOperationToken(disposed, 'render');
  assert.strictEqual(readerSessionReducer(disposed, { type: 'operation/begin', operation }), disposed);
});
