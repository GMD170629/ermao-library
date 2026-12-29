import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
import { DEFAULT_READER_PREFERENCES, READER_PDF_STRIP, READER_PDF_PAPER, READER_SAFETY_BUDGETS, type ReaderCommand } from '@shuku/reader-core';
import type {
  PDFDocumentLoadingTask,
  PDFDocumentProxy,
  PDFPageProxy,
  RenderTask,
  TextLayer
} from 'pdfjs-dist/legacy/build/pdf.mjs';
import { PdfReaderAdapter, resolvedPdfPageRotation } from './pdf-adapter';
import { readerSpeech } from '../reader-speech';
import pdfReader from '../../../../../../packages/reader-contracts/fixtures/pdf-reader-v1.json';
import type { PdfView } from './pdf-view-storage';
import pdfFixture from '../../../../../../packages/reader-contracts/fixtures/reader-v5/pdf.json';

type FakeListener = (event: Event) => void;

const PDF_FIXTURE_BYTES = new TextEncoder().encode('%PDF-1.7\nreader range fixture');
const PDF_FIXTURE_HASH = `sha256:${'1'.repeat(64)}`;
const PDF_FIXTURE_ETAG = `"${PDF_FIXTURE_HASH}"`;

class FakePdfDataRangeTransport {
  constructor(
    readonly length: number,
    readonly initialData: Uint8Array | null
  ) {}
  onDataRange() {}
  requestDataRange() {}
  abort() {}
}

function pdfRangeFixture() {
  return {
    rangeAccess: {
      url: '/book.pdf',
      length: PDF_FIXTURE_BYTES.byteLength,
      etag: PDF_FIXTURE_ETAG,
      identity: {
        serverIdentity: 'https://reader.test',
        userId: 'user-1',
        authorizationVersion: 1,
        resourceId: 'resource-1',
        assetId: 'asset-1',
      },
    },
    fetch: async (_input: RequestInfo | URL, init?: RequestInit) => {
      const headers = new Headers({
        'Accept-Ranges': 'bytes',
        'Content-Length': String(PDF_FIXTURE_BYTES.byteLength),
        'Content-Type': 'application/pdf',
        ETag: PDF_FIXTURE_ETAG
      });
      if (init?.method === 'HEAD') return new Response(null, { status: 200, headers });
      const range = new Headers(init?.headers).get('Range');
      const match = /^bytes=(\d+)-(\d+)$/u.exec(range ?? '');
      assert.ok(match);
      const begin = Number(match[1]);
      const end = Number(match[2]);
      headers.set('Content-Range', `bytes ${begin}-${end}/${PDF_FIXTURE_BYTES.byteLength}`);
      headers.set('Content-Length', String(end - begin + 1));
      return new Response(PDF_FIXTURE_BYTES.slice(begin, end + 1), { status: 206, headers });
    }
  };
}

test('PDF page rotation preserves each page intrinsic orientation and adds the reader preference', () => {
  assert.equal(resolvedPdfPageRotation(0, 0), 0);
  assert.equal(resolvedPdfPageRotation(180, 0), 180);
  assert.equal(resolvedPdfPageRotation(270, 90), 0);
  assert.equal(resolvedPdfPageRotation(-90, 180), 90);
  assert.equal(resolvedPdfPageRotation(Number.NaN, 270), 270);
});

class FakeStyle {
  [key: string]: unknown;

  setProperty(name: string, value: string) {
    this[name] = value;
  }
}

class FakeElement {
  readonly dataset: Record<string, string> = {};
  readonly style = new FakeStyle();
  readonly children: FakeElement[] = [];
  readonly listeners = new Map<string, Set<FakeListener>>();
  ownerDocument: FakeDocument;
  parentElement: FakeElement | null = null;
  clientHeight = 600;
  clientWidth = 800;
  className = '';
  textContent = '';
  width = 0;
  height = 0;
  scrollLeft = 0;
  scrollTop = 0;

  get childElementCount() {
    return this.children.length;
  }

  get firstElementChild() {
    return this.children[0] ?? null;
  }

  get lastElementChild(): FakeElement | null {
    return this.children.at(-1) ?? null;
  }

  insertBefore(node: FakeElement, reference: FakeElement | null) {
    node.remove();
    node.parentElement = this;
    this.children.splice(reference ? this.children.indexOf(reference) : this.children.length, 0, node);
  }

  get offsetHeight() {
    return Number.parseFloat(String(this.style.height ?? this.style.minHeight ?? 0)) || 0;
  }

  get offsetTop() {
    if (!this.parentElement) return 0;
    const index = this.parentElement.children.indexOf(this);
    return this.parentElement.children.slice(0, Math.max(0, index))
      .reduce((height, child) => height + child.offsetHeight, 0);
  }

  constructor(ownerDocument: FakeDocument) {
    this.ownerDocument = ownerDocument;
  }

  append(...nodes: FakeElement[]) {
    nodes.forEach((node) => {
      node.remove();
      node.parentElement = this;
      this.children.push(node);
    });
  }

  replaceChildren(...nodes: FakeElement[]) {
    this.children.forEach((child) => {
      child.parentElement = null;
    });
    this.children.splice(0);
    this.append(...nodes);
  }

  remove() {
    if (!this.parentElement) return;
    const index = this.parentElement.children.indexOf(this);
    if (index >= 0) this.parentElement.children.splice(index, 1);
    this.parentElement = null;
  }

  addEventListener(type: string, listener: FakeListener) {
    const listeners = this.listeners.get(type) ?? new Set<FakeListener>();
    listeners.add(listener);
    this.listeners.set(type, listeners);
  }

  removeEventListener(type: string, listener: FakeListener) {
    this.listeners.get(type)?.delete(listener);
  }

  painted: number[] = [];
  bands: number[] = [];
  getContext() {
    return {
      getImageData: (_x: number, _y: number, _width: number, height: number) => {
        this.bands.push(height);
        return { data: new Uint8ClampedArray([255, 255, 255, 255, 254, 0, 0, 255]) };
      },
      putImageData: (pixels: { data: Uint8ClampedArray }) => { this.painted = [...pixels.data]; }
    };
  }

  getBoundingClientRect() { return { left: 0, top: 0, width: this.clientWidth, height: this.clientHeight }; }
  querySelector(selector: string): FakeElement | null {
    if (selector === '[data-pdf-mark="speech"]' && this.dataset.pdfMark === 'speech') return this;
    for (const child of this.children) {
      const result = child.querySelector(selector);
      if (result) return result;
    }
    return null;
  }
  setAttribute() {}
}

test('PDF above the former page count limit keeps zoom and resets the viewport on navigation', async () => {
  const originalResizeObserver = globalThis.ResizeObserver;
  const originalWindow = globalThis.window;
  const ownerDocument = new FakeDocument();
  const container = new FakeElement(ownerDocument);
  const page = {
    getViewport: ({ scale }: { scale: number }) => ({ width: 600 * scale, height: 900 * scale }),
    render: () => ({ promise: Promise.resolve(), cancel() {} }) as RenderTask,
    streamTextContent: () => ({}),
    cleanup() {}
  } as unknown as PDFPageProxy;
  const targetRender = deferred();
  const targetStarted = deferred();
  const document = {
    setReadingWindow: async () => undefined,
    numPages: READER_SAFETY_BUDGETS.pdfPageMaxCount + 1,
    getPage: async (index: number) => index !== 4 ? page : {
      ...page,
      render() {
        targetStarted.resolve();
        return { promise: targetRender.promise, cancel() {} };
      },
      streamTextContent() { throw new Error('malformed optional text stream'); }
    }
  } as unknown as PDFDocumentProxy;
  const loadingTask = {
    promise: Promise.resolve(document),
    destroy: async () => undefined,
    onPassword: undefined
  } as unknown as PDFDocumentLoadingTask;
  class FakeTextLayer {
    render() { return Promise.resolve(); }
    cancel() {}
  }
  const pdfjs = {
    GlobalWorkerOptions: {},
    getDocument: (parameters: unknown) => {
      assert.ok(parameters !== null && typeof parameters === 'object');
      assert.equal(Reflect.get(parameters, 'wasmUrl'), '/vendor/pdfjs/wasm/');
      assert.equal(Reflect.get(parameters, 'cMapUrl'), '/vendor/pdfjs/cmaps/');
      assert.equal(Reflect.get(parameters, 'standardFontDataUrl'), '/vendor/pdfjs/standard_fonts/');
      assert.equal(Reflect.get(parameters, 'stopAtErrors'), false);
      assert.equal(Reflect.get(parameters, 'enableXfa'), false);
      assert.deepEqual(Reflect.get(parameters, 'data'), PDF_FIXTURE_BYTES);
      return loadingTask;
    },
    TextLayer: FakeTextLayer as unknown as typeof TextLayer,
    AnnotationMode: { DISABLE: 0 },
    PasswordResponses: { INCORRECT_PASSWORD: 2 },
    PDFDataRangeTransport: FakePdfDataRangeTransport
  } as unknown as typeof import('pdfjs-dist/legacy/build/pdf.mjs');
  Object.assign(globalThis, {
    ResizeObserver: FakeResizeObserver,
    window: { devicePixelRatio: 1, innerWidth: 800, innerHeight: 600 }
  });
  const adapter = new PdfReaderAdapter({
    container: container as unknown as HTMLElement,
    ...pdfRangeFixture(),
    loadPdfJs: async () => pdfjs
  });

  try {
    await adapter.open({
      sessionId: 'pdf-session',
      operation: { sessionId: 'pdf-session', kind: 'bootstrap', sequence: 1 },
      signal: new AbortController().signal,
      source: {
        resourceId: 'resource-1',
        bookId: 'book-1',
        kind: 'pdf',
        contentUrl: '/book.pdf',
        totalPages: 2
      },
      initialLocation: null,
      preferences: {
        ...DEFAULT_READER_PREFERENCES,
        pdf: { ...DEFAULT_READER_PREFERENCES.pdf, fit: 'width', zoom: 2, pageWidth: 700 }
      }
    });
    // Auto margins center short pages, but must collapse on both axes when zoomed.
    assert.equal(container.style.display, 'flex');
    assert.equal(container.style.flexDirection, 'column');
    assert.equal(container.children[0]?.style.margin, 'auto');
    assert.equal(container.children[0]?.style.flex, 'none');
    assert.equal(container.children[0]?.style.width, '1400px');
    container.scrollTop = 420;

    const acknowledged = await adapter.execute({ type: 'next' }, {
      operation: { sessionId: 'pdf-session', kind: 'navigation', sequence: 2 },
      signal: new AbortController().signal
    });

    assert.equal(acknowledged.accepted, true);
    assert.equal(container.scrollTop, 0);
    const visible = container.firstElementChild;
    const jump = adapter.execute({ type: 'go-to-index', index: 4 }, {
      operation: { sessionId: 'pdf-session', kind: 'navigation', sequence: 3 },
      signal: new AbortController().signal
    });
    await targetStarted.promise;
    const retained = container.firstElementChild === visible;
    targetRender.resolve();
    const result = await jump;
    assert.equal(retained, true, 'keep the visible page during a cold jump');
    assert.equal(result.accepted, true, 'a broken text stream should not hide the rendered canvas');
    assert.notEqual(container.firstElementChild, visible);
    assert.equal(container.firstElementChild?.children.length, 2);
  } finally {
    await adapter.dispose();
    Object.assign(globalThis, {
      ResizeObserver: originalResizeObserver,
      window: originalWindow
    });
  }
});

function fakePdfJs(numPages: number,
  load?: (index: number, page: PDFPageProxy) => Promise<PDFPageProxy>,
  activate?: (index: number) => Promise<void>) {
  const page = {
    getViewport: ({ scale }: { scale: number }) => ({ width: 600 * scale, height: 900 * scale }),
    render: () => ({ promise: Promise.resolve(), cancel() {} }) as RenderTask,
    streamTextContent: () => ({}),
    cleanup() {}
  } as unknown as PDFPageProxy;
  const document = {
    setReadingWindow: activate ?? (async () => undefined),
    numPages,
    getPage: (index: number) => load ? load(index, page) : Promise.resolve(page)
  } as unknown as PDFDocumentProxy;
  const loadingTask = {
    promise: Promise.resolve(document),
    destroy: async () => undefined,
    onPassword: undefined
  } as unknown as PDFDocumentLoadingTask;
  class FakeTextLayer {
    readonly textDivs;
    readonly textContentItemsStr;
    constructor({ textContentSource }: { textContentSource: { rows?: string[] } }) {
      this.textContentItemsStr = textContentSource.rows ?? [];
      this.textDivs = this.textContentItemsStr.map((textContent, line) => ({
        firstChild: { textContent, line, nodeType: 3 }, nextElementSibling: { tagName: 'BR' }, closest: () => null
      }));
    }
    render() { return Promise.resolve(); }
    cancel() {}
  }
  const pdfjs = {
    GlobalWorkerOptions: {},
    getDocument: () => loadingTask,
    TextLayer: FakeTextLayer as unknown as typeof TextLayer,
    AnnotationMode: { DISABLE: 0 },
    PasswordResponses: { INCORRECT_PASSWORD: 2 },
    PDFDataRangeTransport: FakePdfDataRangeTransport
  } as unknown as typeof import('pdfjs-dist/legacy/build/pdf.mjs');
  return pdfjs;
}

test('PDF continuous mode presents adjacent pages and restores physical page locators', async () => {
  const originalResizeObserver = globalThis.ResizeObserver;
  const originalWindow = globalThis.window;
  const ownerDocument = new FakeDocument();
  const container = new FakeElement(ownerDocument);
  const pdfjs = fakePdfJs(7);
  Object.assign(globalThis, {
    ResizeObserver: FakeResizeObserver,
    window: { devicePixelRatio: 1, innerWidth: 800, innerHeight: 600 }
  });
  const adapter = new PdfReaderAdapter({
    container: container as unknown as HTMLElement,
    ...pdfRangeFixture(),
    loadPdfJs: async () => pdfjs
  });

  try {
    await adapter.open({
      sessionId: 'pdf-continuous-session',
      operation: { sessionId: 'pdf-continuous-session', kind: 'bootstrap', sequence: 1 },
      signal: new AbortController().signal,
      source: {
        resourceId: 'resource-1',
        bookId: 'book-1',
        kind: 'pdf',
        contentUrl: '/book.pdf',
        totalPages: 7
      },
      initialLocation: null,
      preferences: {
        ...DEFAULT_READER_PREFERENCES,
        pdf: { ...DEFAULT_READER_PREFERENCES.pdf, flow: 'continuous' }
      }
    });
    assert.equal(adapter.getCapabilities().supportsScrolling, true);
    const pages = () => container.firstElementChild?.children.map((slot) => slot.firstElementChild?.dataset.pageNumber);
    await waitFor(() => pages()?.[1] === '2', 'next PDF page did not become visible');
    assert.deepEqual(pages(), ['1', '2']);

    const acknowledged = await adapter.execute({ type: 'go-to-index', index: 4 }, {
      operation: { sessionId: 'pdf-continuous-session', kind: 'navigation', sequence: 2 },
      signal: new AbortController().signal
    });

    assert.equal(acknowledged.accepted, true);
    assert.equal(container.children.length, 1);
    await waitFor(() => pages()?.[0] === '3', 'previous page did not become visible');
    assert.deepEqual(pages(), ['3', '4', '5']);

    const standardPosition = {
      ...pdfFixture.position,
      locator: {
        ...pdfFixture.position.locator,
        locations: { ...pdfFixture.position.locator.locations, position: 5, progression: 0.5, totalProgression: 0.6 }
      },
      presentation: { ...pdfFixture.position.presentation, displayPercent: 66, totalProgression: 0.66, page: { number: 5, total: 7 } }
    } as const;
    const restoredV5 = await adapter.execute({ type: 'go-to-position', position: standardPosition }, {
      operation: { sessionId: 'pdf-continuous-session', kind: 'navigation', sequence: 3 },
      signal: new AbortController().signal
    });
    assert.equal(restoredV5.accepted, true);
    assert.equal(restoredV5.position?.locator && 'kind' in restoredV5.position.locator, false);
    assert.equal(restoredV5.position?.presentation.page?.number, 5);
  } finally {
    await adapter.dispose();
    Object.assign(globalThis, {
      ResizeObserver: originalResizeObserver,
      window: originalWindow
    });
  }
});

class FakeDocument extends EventTarget {
  readonly body = new FakeElement(this);
  createRange() {
    let start = 0;
    let end = 0;
    let top = 0;
    return {
      setStart(node: { line: number }, offset: number) { start = offset; top = 70 + node.line * 40; },
      setEnd(_: unknown, offset: number) { end = offset; },
      getClientRects() {
        return [{ top, bottom: top + 20, left: 10 + start * 10, right: 10 + end * 10, width: (end - start) * 10, height: 20 }];
      }
    };
  }
  createElement() {
    return new FakeElement(this);
  }
}

class FakeResizeObserver {
  static latest: FakeResizeObserver | null = null;

  constructor(private readonly callback: ResizeObserverCallback) {
    FakeResizeObserver.latest = this;
  }

  observe() {}
  disconnect() {}

  trigger() {
    this.callback([], this as unknown as ResizeObserver);
  }
}

function deferred() {
  let resolve!: () => void;
  const promise = new Promise<void>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

async function waitFor(predicate: () => boolean, message: string) {
  const startedAt = Date.now();
  while (!predicate()) {
    if (Date.now() - startedAt > 1_000) throw new Error(message);
    await new Promise<void>((resolve) => setTimeout(resolve, 5));
  }
}

test('PDF resize and preference rerenders keep the committed page visible until replacement', async () => {
  const originalResizeObserver = globalThis.ResizeObserver;
  const originalRequestAnimationFrame = globalThis.requestAnimationFrame;
  const originalCancelAnimationFrame = globalThis.cancelAnimationFrame;
  const originalWindow = globalThis.window;
  const replacementRender = deferred();
  const preferenceRender = deferred();
  const ownerDocument = new FakeDocument();
  const container = new FakeElement(ownerDocument);
  let renderCalls = 0;

  const page = {
    getViewport: ({ scale }: { scale: number }) => ({ width: 600 * scale, height: 900 * scale }),
    render: () => {
      renderCalls += 1;
      return {
        promise: renderCalls === 1
          ? Promise.resolve()
          : renderCalls === 2
            ? replacementRender.promise
            : preferenceRender.promise,
        cancel() {}
      } as RenderTask;
    },
    streamTextContent: () => ({}),
    cleanup() {}
  } as unknown as PDFPageProxy;
  const document = {
    setReadingWindow: async () => undefined,
    numPages: 1,
    getPage: async () => page
  } as unknown as PDFDocumentProxy;
  const loadingTask = {
    promise: Promise.resolve(document),
    destroy: async () => undefined,
    onPassword: undefined
  } as unknown as PDFDocumentLoadingTask;
  class FakeTextLayer {
    render() {
      return Promise.resolve();
    }

    cancel() {}
  }
  const pdfjs = {
    GlobalWorkerOptions: {},
    getDocument: () => loadingTask,
    TextLayer: FakeTextLayer as unknown as typeof TextLayer,
    AnnotationMode: { DISABLE: 0 },
    PasswordResponses: { INCORRECT_PASSWORD: 2 },
    PDFDataRangeTransport: FakePdfDataRangeTransport
  } as unknown as typeof import('pdfjs-dist/legacy/build/pdf.mjs');

  Object.assign(globalThis, {
    ResizeObserver: FakeResizeObserver,
    requestAnimationFrame: (callback: FrameRequestCallback) => {
      setImmediate(() => callback(Date.now()));
      return 1;
    },
    cancelAnimationFrame: () => undefined,
    window: { devicePixelRatio: 1, innerWidth: 800, innerHeight: 600 }
  });

  const adapter = new PdfReaderAdapter({
    container: container as unknown as HTMLElement,
    ...pdfRangeFixture(),
    loadPdfJs: async () => pdfjs
  });

  try {
    await adapter.open({
      sessionId: 'pdf-session',
      operation: { sessionId: 'pdf-session', kind: 'bootstrap', sequence: 1 },
      signal: new AbortController().signal,
      source: {
        resourceId: 'resource-1',
        bookId: 'book-1',
        kind: 'pdf',
        contentUrl: '/book.pdf',
        totalPages: 1
      },
      initialLocation: null,
      preferences: DEFAULT_READER_PREFERENCES
    });
    const committedPage = container.children[0];
    assert.ok(committedPage);

    container.clientWidth = 700;
    assert.ok(FakeResizeObserver.latest);
    FakeResizeObserver.latest.trigger();
    await waitFor(() => renderCalls === 2, 'resize render did not start');

    assert.equal(container.children[0], committedPage);
    replacementRender.resolve();
    await waitFor(() => container.children[0] !== committedPage, 'replacement page was not committed');
    assert.equal(container.children.length, 1);

    const resizedPage = container.children[0];
    FakeResizeObserver.latest.trigger();
    await new Promise<void>((resolve) => setImmediate(resolve));
    await new Promise<void>((resolve) => setImmediate(resolve));
    assert.equal(renderCalls, 2);

    await adapter.applyPreferences(DEFAULT_READER_PREFERENCES, {
      operation: { sessionId: 'pdf-session', kind: 'preferences', sequence: 1 },
      signal: new AbortController().signal
    });
    assert.equal(container.style.touchAction, 'pan-y');
    assert.equal(renderCalls, 2, 'keep the bitmap for unchanged geometry');

    const preferenceUpdate = adapter.applyPreferences({
      ...DEFAULT_READER_PREFERENCES,
      pdf: { ...DEFAULT_READER_PREFERENCES.pdf, zoom: 1.2 }
    }, {
      operation: { sessionId: 'pdf-session', kind: 'preferences', sequence: 2 },
      signal: new AbortController().signal
    });
    await waitFor(() => renderCalls === 3, 'preference render did not start');
    assert.equal(container.children[0], resizedPage);
    preferenceRender.resolve();
    await preferenceUpdate;
    assert.notEqual(container.children[0], resizedPage);
    assert.equal(container.children.length, 1);
  } finally {
    await adapter.dispose();
    Object.assign(globalThis, {
      ResizeObserver: originalResizeObserver,
      requestAnimationFrame: originalRequestAnimationFrame,
      cancelAnimationFrame: originalCancelAnimationFrame,
      window: originalWindow
    });
    FakeResizeObserver.latest = null;
  }
});

test('PDF rejects lost locator pages and invalid destinations without emitting a replacement position', async () => {
  const originalWindow = globalThis.window;
  Object.assign(globalThis, { window: { devicePixelRatio: 1, innerWidth: 800, innerHeight: 600 } });
  const container = new FakeElement(new FakeDocument());
  const adapter = new PdfReaderAdapter({
    container: container as unknown as HTMLElement, ...pdfRangeFixture(),
    loadPdfJs: async () => fakePdfJs(pdfReader.pageCount)
  });
  const changes: number[] = [];
  const unsubscribe = adapter.subscribe((event) => {
    if (event.type === 'location-changed' && event.location.kind === 'pdf') changes.push(event.location.pageIndex);
  });
  let sequence = 0;
  const operation = (kind: 'bootstrap' | 'navigation') => ({
    operation: { sessionId: 'pdf-navigation', sequence: ++sequence, kind }, signal: new AbortController().signal
  });
  const open = {
    sessionId: 'pdf-navigation', source: { resourceId: 'resource-1', bookId: 'book-1', kind: 'pdf', contentUrl: '/book.pdf' },
    preferences: DEFAULT_READER_PREFERENCES, initialLocation: null
  } as const;
  try {
    for (const position of [null, 0, 5]) {
      const invalid = { ...pdfFixture.position, locator: { ...pdfFixture.position.locator, locations: { position } } };
      await assert.rejects(adapter.open({ ...open, ...operation('bootstrap'), initialPosition: invalid }), /LOCATION_RESTORE_FAILED/);
    }
    await assert.rejects(adapter.open({ ...open, ...operation('bootstrap'),
      initialLocation: { kind: 'pdf', pageIndex: 4, pageProgression: 0 } }), /LOCATION_RESTORE_FAILED/);
    assert.deepEqual(changes, []);
    await adapter.open({ ...open, ...operation('bootstrap') });
    for (const { progress, pageIndex } of pdfReader.seeks) {
      await adapter.execute({ type: 'go-to-progress', progression: progress }, operation('navigation'));
      assert.equal(adapter.getViewModel().pageNumber, pageIndex + 1);
    }
    const before = [...changes];
    await assert.rejects(adapter.execute({ type: 'go-to-position', position: pdfFixture.position }, operation('navigation')), /LOCATION_RESTORE_FAILED/);
    assert.equal((await adapter.execute({ type: 'go-to-index', index: 0 }, operation('navigation'))).accepted, false);
    assert.equal(adapter.getViewModel().pageNumber, 4);
    assert.deepEqual(changes, before);
  } finally {
    unsubscribe();
    await adapter.dispose();
    Object.assign(globalThis, { window: originalWindow });
  }
});

test('crop precedes fit, pinch previews before redraw, and reopening keeps only the matching viewport', async () => {
  const originalWindow = globalThis.window;
  Object.assign(globalThis, { window: { devicePixelRatio: 1, innerWidth: 800, innerHeight: 600 } });
  const container = new FakeElement(new FakeDocument());
  const pdf = { ...DEFAULT_READER_PREFERENCES.pdf, cropMargins: 'manual', cropLeft: 25, cropRight: 25, cropTop: 25, cropBottom: 25, fit: 'width' } as const;
  let next: PdfView['settings'] = pdf;
  let saved: PdfView | null = null;
  const adapter = new PdfReaderAdapter({
    container: container as unknown as HTMLElement, ...pdfRangeFixture(),
    loadPdfJs: async () => fakePdfJs(4),
    onPdfViewChange: (value) => { next = value; },
    viewStorage: {
      load: () => saved,
      save: (revision, value) => { assert.equal(revision, PDF_FIXTURE_ETAG); saved = value; }
    }
  });
  let sequence = 0;
  const operation = (kind: 'bootstrap' | 'preferences' | 'navigation') => ({
    operation: { sessionId: 'pdf-zoom', sequence: ++sequence, kind }, signal: new AbortController().signal
  });
  const open = (page: number | null, fromStart = false) => adapter.open({
    ...operation('bootstrap'), sessionId: 'pdf-zoom',
    source: { resourceId: 'resource-1', bookId: 'book-1', kind: 'pdf', contentUrl: '/book.pdf' },
    initialLocation: fromStart ? { kind: 'pdf', pageIndex: 0, pageProgression: 0 } : null,
    initialPosition: page === null ? null
      : { ...pdfFixture.position, locator: { ...pdfFixture.position.locator, locations: { position: page } } },
    preferences: { ...DEFAULT_READER_PREFERENCES, pdf }
  });
  const apply = () => adapter.applyPreferences({ ...DEFAULT_READER_PREFERENCES, pdf: next }, operation('preferences'));
  const pinch = (type: string, xs: number[]) => {
    const event = Object.assign(new Event(type), { touches: xs.map(clientX => ({ clientX, clientY: 200 })) });
    container.listeners.get(type)?.forEach((listener) => listener(event));
  };
  try {
    await open(2);
    const first = container.firstElementChild;
    assert.equal(first?.style.width, '800px');
    container.scrollTop = 100;
    pinch('touchstart', [200, 400]);
    pinch('touchmove', [150, 650]);
    assert.equal(container.firstElementChild, first);
    assert.equal(first?.style.width, '2000px');
    assert.equal(container.scrollLeft, 350);
    assert.equal(container.scrollTop, 550);
    pinch('touchend', []);
    assert.equal(next.zoom, 2.5);
    await apply();
    assert.notEqual(container.firstElementChild, first);
    assert.equal(container.firstElementChild?.children[1].width, 2000);
    assert.equal(container.scrollLeft, 350);
    assert.equal(container.scrollTop, 550);
    container.scrollLeft = container.scrollTop = 0;
    await open(2);
    assert.equal(container.scrollLeft, 350);
    assert.equal(container.scrollTop, 550);
    adapter.zoomAt(300, 200);
    await apply();
    assert.equal(adapter.getViewModel().zoom, 1);
    adapter.zoomAt(300, 200);
    await apply();
    assert.equal(adapter.getViewModel().zoom, 2.5);
    await adapter.execute({ type: 'next' }, operation('navigation'));
    assert.equal(adapter.getViewModel().zoom, 2.5);
    assert.equal(container.scrollLeft, 0);
    assert.equal(container.scrollTop, 0);
    await adapter.execute({ type: 'first' }, operation('navigation'));
    container.scrollTop = 300;
    container.listeners.get('scroll')?.forEach((listener) => listener(new Event('scroll')));
    await waitFor(() => saved?.page === 1 && saved.center.y === 0.2, 'first page viewport not saved');
    container.scrollTop = 0;
    await open(null);
    assert.equal(container.scrollTop, 300, 'first page without a progress record retains its local viewport');
    container.scrollTop = 0;
    await open(null, true);
    assert.equal(container.scrollTop, 0, 'explicit start-over ignores the previous viewport');
  } finally {
    await adapter.dispose();
    Object.assign(globalThis, { window: originalWindow });
  }
});

test('PDF redraws only the visible high-resolution region within budget below the selectable text layer', async () => {
  const originalWindow = globalThis.window;
  Object.assign(globalThis, { window: { devicePixelRatio: 3, innerWidth: 800, innerHeight: 600 } });
  const container = new FakeElement(new FakeDocument());
  const adapter = new PdfReaderAdapter({
    container: container as unknown as HTMLElement, ...pdfRangeFixture(),
    loadPdfJs: async () => fakePdfJs(2)
  });
  try {
    await adapter.open({
      sessionId: 'pdf-detail',
      operation: { sessionId: 'pdf-detail', sequence: 1, kind: 'bootstrap' },
      signal: new AbortController().signal, initialLocation: null,
      source: { resourceId: 'resource-1', bookId: 'book-1', kind: 'pdf', contentUrl: '/book.pdf' },
      preferences: { ...DEFAULT_READER_PREFERENCES, pdf: { ...DEFAULT_READER_PREFERENCES.pdf, fit: 'width', zoom: 5 } }
    });
    const wrapper = container.firstElementChild!;
    const base = wrapper.children[1];
    const text = wrapper.lastElementChild;
    assert.equal(text?.className, 'textLayer');
    await waitFor(() => wrapper.childElementCount === 4, 'no high-resolution region after settling');
    const detail = wrapper.children[2];
    assert.equal(wrapper.lastElementChild, text);
    assert.equal(detail.width, 2400);
    assert.equal(detail.height, 1800);
    assert.ok(base.width * base.height + detail.width * detail.height <= READER_SAFETY_BUDGETS.pdfRenderMaxPixels);
    container.scrollLeft = 150;
    container.scrollTop = 380;
    container.listeners.get('scroll')?.forEach((listener) => listener(new Event('scroll')));
    await waitFor(() => wrapper.children[2]?.style.top === '380px', 'detail did not follow the viewport');
    assert.equal(wrapper.children[2].style.left, '150px');
    assert.equal(detail.parentElement, null);
    assert.equal(wrapper.lastElementChild, text);
    assert.equal(wrapper.children[1], base);
    assert.equal(wrapper.childElementCount, 4);
  } finally {
    await adapter.dispose();
    Object.assign(globalThis, { window: originalWindow });
  }
});

function stripTest(t: TestContext, load?: Parameters<typeof fakePdfJs>[1]) {
  const original = { window: globalThis.window, requestAnimationFrame: globalThis.requestAnimationFrame,
    cancelAnimationFrame: globalThis.cancelAnimationFrame };
  Object.assign(globalThis, {
    window: { devicePixelRatio: 1, innerWidth: 800, innerHeight: 600 },
    requestAnimationFrame: (callback: FrameRequestCallback) => setTimeout(() => callback(0), 1),
    cancelAnimationFrame: clearTimeout
  });
  const container = new FakeElement(new FakeDocument());
  const activations: number[] = [];
  const changes: { page: number; cause?: string }[] = [];
  let settings: PdfView['settings'] = { ...DEFAULT_READER_PREFERENCES.pdf, flow: 'continuous', fit: 'width' };
  const pdfjs = fakePdfJs(10_000, load, async (index) => { activations.push(index); });
  const adapter = new PdfReaderAdapter({
    container: container as unknown as HTMLElement, ...pdfRangeFixture(),
    loadPdfJs: async () => pdfjs,
    onPdfViewChange: (next) => { settings = next; }
  });
  adapter.subscribe((event) => {
    if (event.type === 'location-changed' && event.location.kind === 'pdf') {
      changes.push({ page: event.location.pageIndex + 1, cause: event.cause });
    }
  });
  t.after(async () => {
    await adapter.dispose();
    Object.assign(globalThis, original);
  });
  let sequence = 0;
  const sessionId = 'pdf-strip';
  const operation = (kind: 'bootstrap' | 'navigation' | 'preferences') => ({
    operation: { sessionId, sequence: ++sequence, kind }, signal: new AbortController().signal
  });
  const slot = (page: number) => container.firstElementChild?.children
    .find((child) => child.dataset.pdfContinuousSlot === String(page));
  return {
    adapter, container, activations, changes, slot,
    open: async (page = 1, prefs?: Partial<PdfView['settings']>) => {
      settings = { ...settings, ...prefs };
      await adapter.open({
        ...operation('bootstrap'), sessionId,
        source: { resourceId: 'resource-1', bookId: 'book-1', kind: 'pdf', contentUrl: '/book.pdf' },
        initialLocation: { kind: 'pdf', pageIndex: page - 1, pageProgression: 0 },
        preferences: { ...DEFAULT_READER_PREFERENCES, pdf: settings }
      });
    },
    apply: (prefs?: Partial<PdfView['settings']>, theme = DEFAULT_READER_PREFERENCES.appearance.theme) => {
      settings = { ...settings, ...prefs };
      return adapter.applyPreferences({ ...DEFAULT_READER_PREFERENCES, pdf: settings,
        appearance: { ...DEFAULT_READER_PREFERENCES.appearance, theme } }, operation('preferences'));
    },
    scroll: (top: number) => {
      container.scrollTop = top;
      container.listeners.get('scroll')?.forEach((listener) => listener(new Event('scroll')));
    },
    execute: (command: ReaderCommand) => adapter.execute(command, operation('navigation'))
  };
}

test('continuous PDF keeps the physical reading point through mixed heights, steps and local return', async (t) => {
  const previous = deferred();
  const env = stripTest(t, async (index, base) => {
    if (index !== 1) return base;
    await previous.promise;
    return { ...base, getViewport: ({ scale }: { scale: number }) => ({ width: 900 * scale, height: 450 * scale }) } as PDFPageProxy;
  });
  await env.open(2, { lockHorizontal: true, zoom: 2 });
  const { container, slot, execute, adapter } = env;
  assert.equal(container.style.overflowX, 'hidden');
  assert.equal(container.style.touchAction, 'pan-y');
  const offset = () => Number.parseFloat(String(slot(2)?.style.top)) - container.scrollTop;
  assert.equal(offset(), 0);
  container.scrollLeft = 270;
  env.scroll(container.scrollTop + 200);
  await waitFor(() => env.changes.at(-1)?.cause === 'scroll', 'missing user scroll position');
  previous.resolve();
  await waitFor(() => slot(1)?.style.height === '800px', 'delayed landscape page not measured');
  assert.equal(offset(), -200);
  assert.equal(container.scrollLeft, 270);
  const before = adapter.capturePdfView()!;
  assert.equal(before.page, 2);
  assert.equal((await execute({ type: 'next' })).accepted, true);
  assert.equal(offset(), -728);
  assert.equal((await execute({ type: 'previous' })).accepted, true);
  assert.equal(offset(), -200);
  assert.equal((await execute({ type: 'go-to-index', index: 9999 })).accepted, true);
  assert.ok(container.firstElementChild!.childElementCount <= READER_PDF_STRIP.windowMaxPages);
  await env.apply({ paper: 'dark', zoom: 1, lockHorizontal: false });
  await execute({ type: 'go-to-index', index: before.page, pdfView: before });
  const restored = adapter.capturePdfView()!;
  assert.equal(restored.settings.paper, 'dark');
  assert.equal(restored.settings.zoom, 2);
  assert.equal(restored.settings.lockHorizontal, false);
  assert.deepEqual(restored.center, before.center);
  assert.equal(offset(), -200);
  assert.equal(container.scrollLeft, 270);
  await env.apply({ flow: 'paged' });
  assert.equal(container.firstElementChild?.dataset.pageNumber, '2');
  assert.equal(container.scrollLeft, 270);
  assert.equal(container.scrollTop, 200);
  await env.apply({ flow: 'continuous' });
  assert.equal(offset(), -200);
});

test('the locked PDF column survives wider neighbors, distant returns and temporary narrow strips', async (t) => {
  const env = stripTest(t, async (page, base) => {
    const [width, height] = page === 2 ? [1000, 1000] : page >= 4 && page <= 6 ? [400, 1000] : [2000, 600];
    return {
      ...base,
      getViewport: ({ scale, rotation }: { scale: number; rotation: number }) => rotation === 90
        ? { width: height * scale, height: width * scale } : { width: width * scale, height: height * scale }
    } as PDFPageProxy;
  });
  const { adapter, container, execute, slot } = env;
  const loaded = (page: number) => waitFor(() => !!slot(page)?.firstElementChild, 'missing page ' + page);
  const scrollTo = (page: number) => env.scroll(Number.parseFloat(String(slot(page)!.style.top)));
  const column = () => {
    const width = Number.parseFloat(String(container.firstElementChild!.style.width));
    return Math.round(container.scrollLeft - (width - container.clientWidth) / 2);
  };
  await env.open(2, { fit: 'page', lockHorizontal: true, zoom: 2 });
  await loaded(3);
  container.scrollLeft = 560;
  env.scroll(container.scrollTop + 100);
  await waitFor(() => env.changes.at(-1)?.cause === 'scroll', 'initial column not applied');
  const origin = adapter.capturePdfView()!;
  assert.equal(column(), 160);

  await execute({ type: 'go-to-index', index: 88 });
  await loaded(89);
  assert.equal(column(), 160);
  await execute({ type: 'go-to-index', index: 2, pdfView: origin });
  await loaded(3);
  assert.equal(column(), 160);
  assert.deepEqual(adapter.capturePdfView()?.center, origin.center);

  await execute({ type: 'go-to-index', index: 4 });
  await loaded(5);
  scrollTo(5);
  await loaded(6);
  assert.equal(container.scrollLeft, 0);
  scrollTo(6);
  await loaded(7);
  assert.equal(column(), 160);

  await execute({ type: 'go-to-index', index: 8 });
  await loaded(9);
  const before = adapter.capturePdfView()!;
  await env.apply({ rotation: 90 });
  await loaded(9);
  assert.equal(container.scrollLeft, 0);
  await env.apply({ rotation: 0 });
  await loaded(9);
  assert.equal(column(), 160);
  assert.deepEqual(adapter.capturePdfView()?.center, before.center);
});

test('rapid scroll drops late pages, and retry redraws the failed sheet without refreshing its neighbors', async (t) => {
  const delayed = deferred();
  const requests: number[] = [];
  let failed = false;
  const env = stripTest(t, async (index, base) => {
    requests.push(index);
    if (index === 8) await delayed.promise;
    if (index === 16 && !failed) { failed = true; throw new Error('page 16 unavailable'); }
    return base;
  });
  await env.open(1);
  const stride = 1200 + READER_PDF_STRIP.pageGap;
  env.scroll(7 * stride);
  await waitFor(() => requests.includes(8), 'page 8 never requested');
  env.scroll(14 * stride);
  await waitFor(() => env.slot(16)?.dataset.pdfFailure === 'true', 'adjacent failure not localized');
  await waitFor(() => !!env.slot(14)?.firstElementChild, 'page 14 missing');
  delayed.resolve();
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(env.slot(8), undefined);
  assert.equal(env.adapter.getViewModel().pageNumber, 15);
  const before = requests.length;
  const beforeChanges = env.changes.length;
  const current = env.slot(15)?.firstElementChild;
  const button = env.slot(16)!.firstElementChild!.lastElementChild!;
  button.listeners.get('click')?.forEach((listener) => listener(new Event('click')));
  await waitFor(() => env.slot(16)?.firstElementChild?.dataset.pageNumber === '16', 'retry missing');
  assert.deepEqual(requests.slice(before), [16]);
  assert.equal(env.changes.length, beforeChanges);
  assert.equal(env.slot(15)?.firstElementChild, current);
  assert.equal(env.container.scrollTop, 14 * stride);
});

test('active retries publish a deferred seek or scroll once, leaving restore and cancelled moves untouched', async (t) => {
  const failOnce = new Set([1, 17, 18, 37]);
  const env = stripTest(t, async (page, base) => {
    if (failOnce.delete(page)) throw new Error('unavailable page');
    return base;
  });
  const writes = () => env.changes.filter(({ cause }) => cause !== 'layout').map(({ page }) => page);
  const retry = async (page: number) => {
    await waitFor(() => env.slot(page)?.dataset.pdfFailure === 'true', 'missing local failure');
    const button = env.slot(page)!.firstElementChild!.lastElementChild!;
    button.listeners.get('click')?.forEach((listener) => listener(new Event('click')));
    await waitFor(() => env.slot(page)?.firstElementChild?.dataset.pageNumber === String(page), 'retry missing');
  };
  await env.open(1);
  await retry(1);
  assert.deepEqual(writes(), []);
  await env.execute({ type: 'go-to-index', index: 17 });
  assert.deepEqual(writes(), []);
  await retry(17);
  assert.deepEqual(writes(), [17]);
  await waitFor(() => env.slot(18)?.dataset.pdfFailure === 'true', 'missing failed neighbor');
  env.scroll(Number.parseFloat(String(env.slot(18)!.style.top)));
  await waitFor(() => env.adapter.getViewModel().pageNumber === 18, 'failed page did not become current');
  assert.deepEqual(writes(), [17]);
  await retry(18);
  assert.deepEqual(writes(), [17, 18]);
  await env.execute({ type: 'go-to-index', index: 37 });
  await env.execute({ type: 'cancel' });
  await retry(37);
  assert.deepEqual(writes(), [17, 18]);
});

test('invalid PDF geometry rejects the publication even on a background page or thumbnail', async (t) => {
  for (const source of ['current', 'neighbor', 'thumbnail'] as const) {
    await t.test(source, async (t) => {
      const badPage = source === 'neighbor' ? 2 : 17;
      const env = stripTest(t, async (index, base) => index === badPage ? {
        ...base, getViewport: () => ({ width: Number.NaN, height: 100 })
      } as PDFPageProxy : base);
      const errors: string[] = [];
      env.adapter.subscribe((event) => {
        if (event.type === 'error' && !event.error.recoverable) errors.push(event.error.code);
      });
      if (source === 'neighbor') await assert.rejects(env.open(1), { code: 'PDF_PAGE_LIMIT' });
      else await env.open(1);
      if (source === 'current') {
        const ack = await env.execute({ type: 'go-to-index', index: badPage });
        assert.equal(ack.accepted, false);
      }
      if (source === 'thumbnail') {
        await assert.rejects(env.adapter.renderThumbnail(badPage, new AbortController().signal), { code: 'PDF_PAGE_LIMIT' });
      }
      await waitFor(() => errors.length > 0, 'expected publication rejection');
      assert.deepEqual(errors, ['PDF_PAGE_LIMIT']);
      assert.equal(env.adapter.getViewModel().status, 'error');
      assert.equal(env.slot(badPage)?.dataset.pdfFailure, undefined);
      assert.equal((await env.execute({ type: 'retry' })).accepted, false);
      assert.equal((await env.execute({ type: 'next' })).accepted, false);
      assert.equal(env.changes.some(({ cause }) => cause !== 'layout'), false);
    });
  }
});

test('thumbnail cancellation, bounded paper tint and page preview never navigate or alter active Range ownership', async (t) => {
  const pending = deferred();
  const started = deferred();
  const env = stripTest(t, async (index, base) => {
    if (index === 12) { started.resolve(); await pending.promise; }
    return base;
  });
  await env.open(1, { paper: 'dark' });
  const { adapter } = env;
  const initial = adapter.capturePdfView();
  const events = env.changes.slice();
  const activeWindows = env.activations.slice();
  const page = env.slot(1)!.firstElementChild!;
  assert.equal(page.lastElementChild?.className, 'textLayer');
  assert.deepEqual(page.children[1].painted, [...READER_PDF_PAPER.dark.paper, 255, 254, 0, 0, 255]);
  assert.equal(Math.max(...page.children[1].bands), 64);
  const stopped = new AbortController();
  const request = adapter.renderThumbnail(12, stopped.signal);
  await started.promise;
  stopped.abort();
  pending.resolve();
  await assert.rejects(request, { name: 'AbortError' });
  const signal = new AbortController().signal;
  await assert.rejects(adapter.renderThumbnail(0, signal), /LOCATION_RESTORE_FAILED/);
  const canvas = await adapter.renderThumbnail(20, signal) as unknown as FakeElement;
  assert.equal(Math.max(canvas.width, canvas.height), READER_PDF_STRIP.thumbnailLongEdge);
  assert.deepEqual(canvas.painted, page.children[1].painted);
  assert.equal(canvas.parentElement, null);
  assert.deepEqual(env.activations, activeWindows);
  assert.deepEqual(env.changes, events);
  assert.deepEqual(adapter.capturePdfView(), initial);
  await env.apply({ paper: 'warm', preserveColors: false });
  const warm = env.slot(1)!.firstElementChild!.children[1];
  assert.deepEqual(warm.painted.slice(0, 3), READER_PDF_PAPER.warm.paper);
  assert.notDeepEqual(warm.painted.slice(4, 7), [254, 0, 0]);
  await env.apply({ paper: 'original' });
  assert.deepEqual(env.slot(1)!.firstElementChild!.children[1].bands, []);
});

test('only an explicit retry or navigation after a network break may restart a same-version PDF worker', async (t) => {
  for (const fault of ['network', 'changed', 'forbidden', 'cancel', 'return', 'seek', 'turn', 'return-changed'] as const) {
    await t.test(fault, async (t) => {
      const originalWindow = globalThis.window;
      Object.assign(globalThis, { window: { devicePixelRatio: 1, innerWidth: 800, innerHeight: 600 } });
      const chunk = READER_SAFETY_BUDGETS.pdfRangeChunkBytes;
      const length = chunk * 3;
      const container = new FakeElement(new FakeDocument());
      let heads = 0;
      let firstReads = 0;
      let workers = 0;
      const errors: string[] = [];
      const calls: number[] = [];
      const abandoned = deferred();
      let terminated = 0;
      let range: { requestDataRange: (begin: number, end: number) => void; abort: () => void };
      const navigate = fault === 'return' || fault === 'turn' || fault === 'seek' || fault === 'return-changed';
      const pdfjs = fakePdfJs(navigate ? 9 : 3, async (page, base) => {
        calls.push(page);
        if (page === (navigate ? 8 : 2) && workers === 1) {
          range.requestDataRange(chunk, chunk * 2);
          await abandoned.promise;
          throw new Error('unexpected page resolution');
        }
        return base;
      });
      const load = pdfjs.getDocument;
      const adapter = new PdfReaderAdapter({
        container: container as unknown as HTMLElement,
        rangeAccess: { url: '/book.pdf', length },
        fetch: async (_, init) => {
          const changed = fault === 'changed' || fault === 'return-changed';
          const revision = changed && heads && init?.method === 'HEAD' ? '"another-edition"' : PDF_FIXTURE_ETAG;
          const headers = new Headers({
            'Accept-Ranges': 'bytes', 'Content-Length': String(length), ETag: revision
          });
          if (init?.method === 'HEAD') {
            heads++;
            return new Response(null, { headers });
          }
          if (new Headers(init?.headers).get('Range') === 'bytes=0-' + (chunk - 1)) {
            firstReads++;
            headers.set('Content-Range', 'bytes 0-' + (chunk - 1) + '/' + length);
            headers.set('Content-Length', String(chunk));
            return new Response(new Uint8Array(chunk), { status: 206, headers });
          }
          if (fault === 'forbidden') return new Response(null, { status: 403 });
          throw new TypeError('offline');
        },
        loadPdfJs: async () => ({
          ...pdfjs,
          PDFWorker: class { destroy() { terminated++; } },
          getDocument: (params: { range: typeof range; enableXfa: boolean }) => {
            workers++;
            range = params.range;
            assert.equal(params.enableXfa, false);
            return {
              ...load(),
              promise: workers === 2 && fault === 'cancel' ? abandoned.promise : load().promise,
              // In the pinned SDK graceful teardown waits for the missing Range.
              destroy: async () => { if (workers === 1) await abandoned.promise; }
            };
          }
        } as unknown as typeof pdfjs)
      });
      t.after(async () => {
        await adapter.dispose();
        Object.assign(globalThis, { window: originalWindow });
      });
      const writes: number[] = [];
      adapter.subscribe((event) => {
        if (event.type === 'error') errors.push(event.error.code);
        if (event.type === 'location-changed' && event.location.kind === 'pdf' && event.cause !== 'layout') {
          writes.push(event.location.pageIndex + 1);
        }
      });
      const sessionId = 'pdf-worker';
      let sequence = 1;
      const run = (command: ReaderCommand) => adapter.execute(command, {
        operation: { sessionId, kind: 'navigation', sequence: ++sequence }, signal: new AbortController().signal
      });
      await adapter.open({
        operation: { sessionId, kind: 'bootstrap', sequence: 1 }, signal: new AbortController().signal,
        sessionId, initialLocation: null, source: { resourceId: 'resource-1', bookId: 'book-1', kind: 'pdf', contentUrl: '/book.pdf' },
        preferences: { ...DEFAULT_READER_PREFERENCES, pdf: { ...DEFAULT_READER_PREFERENCES.pdf, flow: 'continuous' } }
      });
      if (navigate) {
        const origin = adapter.capturePdfView()!;
        assert.equal((await run({ type: 'go-to-index', index: 8 })).accepted, true);
        assert.equal(adapter.getViewModel().pageNumber, 8);
        assert.equal(adapter.capturePdfView(), null);
        assert.equal((await run({ type: 'go-to-index', index: 0 })).accepted, false);
        assert.equal(heads, 1, 'invalid destinations cannot restart the worker');
        assert.deepEqual(writes, []);
        const ack = await run(fault === 'turn' ? { type: 'previous' } : fault === 'seek'
          ? { type: 'go-to-index', index: 4 } : { type: 'go-to-index', index: origin.page, pdfView: origin });
        assert.equal(heads, 2, 'one HEAD per explicit restart');
        if (fault === 'return-changed') {
          assert.equal(ack.accepted, false);
          assert.deepEqual(errors, ['PDF_RANGE_INVALID']);
          assert.equal(workers, 1);
          assert.equal(firstReads, 1);
          assert.deepEqual(writes, []);
          return;
        }
        const expectedPage = fault === 'turn' ? 7 : fault === 'seek' ? 4 : origin.page;
        assert.equal(ack.accepted, true);
        assert.equal(workers, 2);
        assert.equal(adapter.capturePdfView()?.page, expectedPage);
        if (fault === 'return') assert.deepEqual(adapter.capturePdfView()?.center, origin.center);
        assert.deepEqual(writes, [expectedPage]);
        return;
      }
      const first = container.firstElementChild!.firstElementChild!.firstElementChild;
      const second = container.firstElementChild!.children[1];
      if (fault === 'forbidden') {
        await waitFor(() => errors.includes('FORBIDDEN'), 'authorization error was lost');
        assert.equal(second.dataset.pdfFailure, undefined);
        assert.equal((await run({ type: 'go-to-index', index: 3 })).accepted, false);
        assert.equal(heads, 1);
        assert.equal(workers, 1);
        return;
      }
      await waitFor(() => second.dataset.pdfFailure === 'true', 'expected local failure');
      assert.equal(heads, 1);
      assert.equal(terminated, 1);
      second.firstElementChild!.lastElementChild!.listeners.get('click')?.forEach((listener) => listener(new Event('click')));
      if (fault === 'cancel') {
        await waitFor(() => workers === 2, 'did not start replacement');
        await adapter.execute({ type: 'cancel' }, {
          operation: { sessionId, kind: 'navigation', sequence: 2 }, signal: new AbortController().signal
        });
        await waitFor(() => terminated === 2, 'cancel did not interrupt replacement');
        await waitFor(() => second.dataset.pdfFailure === 'true', 'cancel left the retry button disabled');
        assert.equal(heads, 2);
        assert.equal(errors.length, 0);
      } else if (fault === 'changed') {
        await waitFor(() => heads === 2 && errors.includes('PDF_RANGE_INVALID'), 'retry must reject the new version');
        assert.equal(second.childElementCount, 0, 'a terminal version error cannot offer another local retry');
        assert.equal(adapter.getViewModel().status, 'error');
        assert.equal(workers, 1);
        assert.equal(firstReads, 1);
        assert.ok(errors.includes('PDF_RANGE_INVALID'));
      } else {
        await waitFor(() => second.firstElementChild?.dataset.pageNumber === '2', 'retry did not restore the missing page');
        assert.equal(workers, 2);
        assert.deepEqual(calls, [1, 2, 2]);
      }
      assert.equal(container.firstElementChild!.firstElementChild!.firstElementChild, first);
      assert.equal(adapter.getViewModel().pageNumber, 1);
    });
  }
});

test('a locked continuous PDF can pinch on the next visible sheet without losing the focal point', async (t) => {
  const { container, open, slot, apply, adapter, scroll, changes } = stripTest(t);
  await open(1, { lockHorizontal: true });
  await waitFor(() => !!slot(2)?.firstElementChild, 'second page missing');
  scroll(780);
  await waitFor(() => changes.at(-1)?.cause === 'scroll', 'initial pan not applied');
  const touch = (type: string, xs: number[], y: number) => {
    const event = Object.assign(new Event(type), { touches: xs.map(clientX => ({ clientX, clientY: y })) });
    container.listeners.get(type)?.forEach((listener) => listener(event));
  };
  const offset = () => Number.parseFloat(String(slot(2)?.style.top)) - container.scrollTop;
  const focalY = 540 - offset();
  touch('touchstart', [200, 400], 540);
  touch('touchmove', [150, 550], 350);
  assert.equal(container.scrollLeft, 250);
  assert.equal(offset(), 350 - 2 * focalY);
  touch('touchcancel', [], 0);
  assert.equal(container.scrollTop, 780);
  assert.equal(container.scrollLeft, 0);
  touch('touchstart', [200, 400], 540);
  touch('touchmove', [150, 550], 350);
  touch('touchend', [], 0);
  await apply();
  assert.equal(adapter.getViewModel().pageNumber, 2);
  assert.equal(adapter.getViewModel().zoom, 2);
  assert.equal(container.scrollLeft, 250);
  assert.equal(offset(), 350 - 2 * focalY);
  assert.equal(container.style.touchAction, 'pan-y');
  assert.equal(changes.at(-1)?.cause, 'layout');
});

test('automatic PDF paper follows effective themes on the base, detail and thumbnail without replacing the user choice', async (t) => {
  const env = stripTest(t);
  await env.open(1, { zoom: 3 });
  const sheet = () => env.slot(1)!.firstElementChild!;
  const initial = sheet();
  assert.deepEqual(initial.children[1].bands, []);
  await env.apply({}, 'night');
  assert.notEqual(sheet(), initial);
  const darkSheet = sheet();
  const dark = [...READER_PDF_PAPER.dark.paper, 255, 254, 0, 0, 255];
  assert.deepEqual(darkSheet.children[1].painted, dark);
  await waitFor(() => darkSheet.children.length === 4, 'missing sharp detail after changing paper');
  assert.deepEqual(darkSheet.children[2].painted, dark);
  const preview = await env.adapter.renderThumbnail(4, new AbortController().signal) as unknown as FakeElement;
  assert.deepEqual(preview.painted, dark);
  assert.equal(env.adapter.capturePdfView()?.settings.paper, 'auto');
  await env.apply({}, 'black');
  assert.equal(sheet(), darkSheet, 'equivalent dark themes should not trigger another render');
  await env.apply({ paper: 'original' }, 'night');
  assert.deepEqual(sheet().children[1].bands, []);
  assert.equal(env.adapter.capturePdfView()?.settings.paper, 'original');
  const original = await env.adapter.renderThumbnail(4, new AbortController().signal) as unknown as FakeElement;
  assert.deepEqual(original.bands, []);
  await env.apply({ paper: 'auto' }, 'night');
  assert.deepEqual(sheet().children[1].painted, dark);
  await env.apply();
  assert.deepEqual(sheet().children[1].bands, []);
  assert.equal(env.adapter.capturePdfView()?.settings.paper, 'auto');
});

test('PDF text tools reuse visible text, cancel cold searches and never navigate while scanning', async t => {
  const blocked = deferred();
  const entered = deferred();
  const fetched: number[] = [];
  const env = stripTest(t, async (number, page) => {
    fetched.push(number);
    if (number === 4) { entered.resolve(); await blocked.promise; }
    const rows = number === 2 ? ['A calm river', 'at dawn.'] : number === 3 ? ['Across the river'] : [];
    return { ...page, streamTextContent: () => ({ rows }) } as unknown as PDFPageProxy;
  });
  await env.open(2);
  await waitFor(() => !!env.slot(3)?.firstElementChild, 'neighbor not ready');
  const { adapter } = env;
  const active = adapter.capturePdfView();
  const before = env.activations.length;
  const search = { keyword: 'river at dawn', chapterOnly: true, caseSensitive: false, exact: false };
  assert.equal(await adapter.hasPageText(1, new AbortController().signal), true);
  const matches = await Array.fromAsync(adapter.search(search, new AbortController().signal));
  assert.equal(matches[0][0].quote, 'river\nat dawn');
  assert.equal(matches[0][0].anchor.spine, 1);
  assert.equal(adapter.searchHasText, true);
  assert.equal(env.activations.length, before);
  assert.equal(adapter.positionForAnchor({ ...matches[0][0].anchor, edition: 'stale' }), null);
  const controller = new AbortController();
  const result = Array.fromAsync(adapter.search({ ...search, keyword: 'across', chapterOnly: false }, controller.signal));
  await entered.promise;
  controller.abort();
  assert.equal((await result)[0][0].anchor.spine, 2);
  assert.equal(fetched.includes(5), false);
  assert.equal(env.activations.at(-1), 1);
  blocked.resolve();
  assert.deepEqual(adapter.capturePdfView(), active);
  assert.equal(env.changes.some(({ cause }) => cause !== 'layout'), false);
  assert.equal((await env.execute({ type: 'go-to-position', position: adapter.positionForAnchor(matches[0][0].anchor)! })).accepted, true);
  const overlays = () => env.slot(2)?.firstElementChild?.children.find(child => child.dataset.pdfMarks === 'true');
  assert.ok(overlays());
  const note = { ...matches[0][0], color: 'yellow' as const, style: 'highlight' as const,
    createdAt: 1, updatedAt: 1, body: '', tags: [] };
  adapter.marks.showNotes([note]);
  adapter.focusAnchor(note.anchor);
  assert.ok(overlays()?.children.some(child => child.dataset.pdfMark === 'focus'));
  adapter.marks.showNotes([{ ...note, quote: 'Replaced text' }]);
  assert.equal(overlays(), undefined);
  adapter.marks.showHits(matches[0], matches[0][0]);
  assert.ok(overlays()?.children.some(child => child.dataset.pdfMark === 'active'));
  adapter.marks.showHits([]);
  assert.equal(overlays(), undefined);
  await env.execute({ type: 'go-to-index', index: 1 });
  assert.equal(await adapter.hasPageText(0, new AbortController().signal), false);
  assert.deepEqual(await Array.fromAsync(adapter.search(search, new AbortController().signal)), []);
  assert.equal(adapter.searchHasText, false);
});

test('PDF recognition renders one original sheet without tint, crop, active content or navigation', async t => {
  let capture: { rotation?: number; mode: number; canvas: FakeElement } | undefined;
  const env = stripTest(t, async (number, page) => ({
    ...page,
    getViewport: ({ scale, rotation }: { scale: number; rotation: number }) => ({ width: scale * 600, height: scale * 900, rotation }),
    render: (request: { viewport: { rotation: number }; annotationMode: number; canvas: FakeElement }) => {
      assert.equal(request.annotationMode, 0);
      if (number === 2 && request.viewport.rotation === 0) {
        capture = { rotation: request.viewport.rotation, mode: request.annotationMode, canvas: request.canvas };
        Object.assign(request.canvas, { toBlob(done: BlobCallback, type: string) {
          done(new Blob([JSON.stringify([request.canvas.width, request.canvas.height])], { type }));
        } });
      }
      return { promise: Promise.resolve(), cancel() {} };
    }
  } as unknown as PDFPageProxy));
  await env.open(2, { rotation: 90, cropMargins: 'manual', zoom: 3, paper: 'dark' });
  const before = env.adapter.capturePdfView();
  const blob = await env.adapter.readOriginal(1, new AbortController().signal);
  assert.equal(blob.type, 'image/png');
  assert.equal(await blob.text(), '[1800,2700]');
  assert.deepEqual(capture?.canvas.bands, []);
  assert.equal(capture?.canvas.width, 0);
  await assert.rejects(env.adapter.readOriginal(0, new AbortController().signal), { name: 'StaleReaderOperationError' });
  await assert.rejects(env.adapter.readOriginal(1, AbortSignal.abort()), { name: 'AbortError' });
  assert.deepEqual(env.adapter.capturePdfView(), before);
});

test('current-page PDF speech stops on a turn and a scanned page does not skip to another page', async t => {
  const env = stripTest(t, async (number, page) => ({ ...page,
    streamTextContent: () => ({ rows: number === 2 ? ['River opens.', 'Wind stops.'] : [] })
  } as unknown as PDFPageProxy));
  const original = globalThis.SpeechSynthesisUtterance;
  const spoken: SpeechSynthesisUtterance[] = [];
  class Utterance { constructor(readonly text: string) {} }
  Object.assign(globalThis.window, { SpeechSynthesisUtterance: Utterance,
    speechSynthesis: { getVoices: () => [{ lang: 'en', localService: true }],
      speak(value: SpeechSynthesisUtterance) { spoken.push(value); }, cancel() {} } });
  Object.assign(globalThis, { SpeechSynthesisUtterance: Utterance });
  t.after(() => { readerSpeech.stop(); Object.assign(globalThis, { SpeechSynthesisUtterance: original }); });
  await env.open(2);
  const positions: unknown[] = [];
  const identity = { userId: 'u', namespace: 'server', resourceId: 'r', save: (value: unknown) => positions.push(value) };
  env.adapter.startSpeech(identity);
  await waitFor(() => spoken.length === 1, 'first speech passage missing');
  assert.equal(spoken[0].text, 'River opens.');
  spoken[0].onstart?.call(spoken[0], {} as SpeechSynthesisEvent);
  await env.adapter.showSpeech(readerSpeech.current()?.position);
  assert.ok(env.slot(2)?.firstElementChild?.children.some((child) => child.dataset.pdfMarks === 'true'));
  assert.equal(JSON.stringify(positions).includes('River'), false);
  await env.execute({ type: 'go-to-index', index: 1 });
  spoken[0].onend?.call(spoken[0], {} as SpeechSynthesisEvent);
  assert.equal(readerSpeech.current(), null);
  env.adapter.startSpeech(identity);
  await waitFor(() => readerSpeech.forReader('r', 'u')?.problem === 'content', 'missing scan notice');
  assert.equal(spoken.length, 1);
  assert.equal(env.adapter.getViewModel().pageNumber, 1);
});

test('automatic PDF movement waits for the page, advances a continuous strip and stops at a failed page', async t => {
  const env = stripTest(t, async (n, page) => {
    if (n === 8) throw new Error('failed');
    return page;
  });
  assert.equal(env.adapter.automaticState(), 'waiting');
  await env.open(1);
  assert.equal(env.adapter.automaticState(true), 'ready');
  assert.equal(env.adapter.automaticState(false), 'waiting');
  assert.equal(env.adapter.scrollAutomatically(35), true);
  assert.equal(env.container.scrollTop, 35);
  await env.execute({ type: 'go-to-index', index: 8 });
  assert.equal(env.adapter.automaticState(), 'failed');
  assert.equal(env.adapter.scrollAutomatically(50), false);
});
