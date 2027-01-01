import { ReaderResourceError } from '../../api/client';
import {
  applyPdfPaperRgba,
  effectivePdfPaper,
  READER_SCROLL_VIEWPORT_FRACTION,
  READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS,
  READER_PDF_CROP,
  READER_PDF_STRIP,
  READER_PDF_TEXT,
  READER_SAFETY_RULES,
  READER_SAFETY_RULE_IDS,
  quantizePageProgression,
  type PdfLocation,
  type PdfReaderErrorCode,
  type ReaderAdapter,
  type ReaderAdapterOpenContext,
  type ReaderAdapterOperationContext,
  type ReaderCapabilities,
  type ReaderCommand,
  type ReaderCommandAck,
  type ReaderPreferences,
  type ReaderPositionReport
} from '@shuku/reader-core';
import { readerPinchZoom } from '../input-router';
import { pdfPageAtProgress } from '../direct-page-target';
import { pdfBookmarkPage } from './pdf-locator';
import { PdfMarks } from './pdf-marks';
import { pdfDisplayRect, pdfLocatorTarget, pdfTextAnchor, type PdfSheet, type PdfTextTarget } from './pdf-text';
import { pdfTextIndex, pdfSelection, pdfTextRects, pdfSpeechRanges, pdfSpeechLines, type PdfTextIndex } from './pdf-text-layer';
import { textMatcher, type SearchOptions, type SelectionExcerpt, type SearchHit } from '../text-search';
import type { TextAnchor } from '../notebook';
import { readerSpeech, type SpeechPassage, type SpeechSource } from '../reader-speech';
import { effectiveReaderPageWidth } from '../page-width';
import type {
  PDFDocumentLoadingTask,
  PDFDocumentProxy,
  PDFPageProxy,
  PDFWorker,
  RenderTask,
  TextLayer
} from 'pdfjs-dist/legacy/build/pdf.mjs';
import { withBasePath } from '../../../../lib/base-path';
import { normalizeLocale } from '../../../../i18n/config';
import { translateMessage } from '../../../../i18n/messages';
import { emitReaderDebug } from '../../../../lib/reader/debug';
import { readerThemeSurfaces } from '../../reader-theme';
import { ReaderAdapterBase, StaleReaderOperationError, errorMessage, isAbortError } from './adapter-base';
import { computePdfRenderBudget, pdfPageBudget, pdfPageScale, type PdfRenderBudget } from './pdf-render-budget';
import {
  detectPdfCropBox, PdfStripLayout, pdfCropBox, pdfDoubleTapTarget, pdfFocusAfterLayout, pdfFocusAt, pdfScrollFor,
  type PdfCropBox, type PdfMagnification, type PdfPoint
} from './pdf-layout';
import type { PdfView, PdfViewStorage } from './pdf-view-storage';
import {
  PdfRangeByteSource,
  PdfRangeError,
  createPdfJsDocumentSource,
  type PdfRangeAccess
} from './pdf-range-transport';
import {
  ReaderSafetyPolicyError,
  readerSafetyFailure,
  rejectReaderSafety
} from '../security/reader-safety-policy';
import {
  createStandardReaderLocator,
  LOCATION_RESTORE_FAILED,
  parseStandardReaderLocator,
  standardLocatorProgression
} from '../../../../lib/reader/v5-locator';

type PdfJsModule = typeof import('pdfjs-dist/legacy/build/pdf.mjs');

const PDF_PAGE_POLICY_ERROR_CODE =
  READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.PDF_PAGE_VALIDITY].errorCode;
const PDF_DRM_POLICY_ERROR_CODE =
  READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.COMMON_DRM_REJECTED].errorCode;

class PdfAdapterFailure extends Error {
  constructor(readonly code: PdfReaderErrorCode, message: string, options?: ErrorOptions) {
    super(message, options);
    this.name = 'PdfAdapterFailure';
  }
}

type RenderedPdfPage = {
  number: number;
  page: PDFPageProxy;
  settings: ReaderPreferences['pdf'];
  cropBox: PdfCropBox;
  paper: ReturnType<typeof effectivePdfPaper>;
  placement?: { center: PdfPoint; left: number; top: number; width: number; height: number };
  detail?: { budget: PdfRenderBudget; cropX: number; cropY: number; viewport: ReturnType<PDFPageProxy['getViewport']> };
  width: number;
  height: number;
  zoom: number;
  wrapper: HTMLDivElement;
  bitmap: HTMLCanvasElement;
  renderTask: RenderTask;
  textLayer: TextLayer | null;
  settled: boolean;
};

type PdfPageCandidate = {
  entry: RenderedPdfPage;
  previous: RenderedPdfPage | null;
  fresh: boolean;
};

export type PdfViewModel = {
  status: 'idle' | 'loading' | 'password' | 'ready' | 'error';
  pageNumber: number;
  pageCount: number;
  zoom: number;
  fit: 'width' | 'page';
  passwordReason?: 'need-password' | 'incorrect-password';
  error?: string;
};

type SpeechTurn = (command: ReaderCommand, signal: AbortSignal) => Promise<boolean>;

export type PdfAdapterOptions = {
  container: HTMLElement;
  rangeAccess: PdfRangeAccess;
  assetId?: string;
  publicationTitle?: string;
  fetch?: typeof globalThis.fetch;
  loadPdfJs?: () => Promise<PdfJsModule>;
  onViewModel?: (model: PdfViewModel) => void;
  viewStorage?: PdfViewStorage;
  onPdfViewChange?: (settings: ReaderPreferences['pdf']) => void;
};

function isRangeNetworkFailure(error: Error | null) {
  return error instanceof PdfRangeError && error.code === 'NETWORK_UNAVAILABLE';
}

function paperOf(preferences: ReaderPreferences) {
  return effectivePdfPaper(preferences.pdf.paper, preferences.appearance.theme);
}

function tintPdfCanvas(canvas: HTMLCanvasElement, paper: ReturnType<typeof effectivePdfPaper>, preserveColors: boolean) {
  if (paper === 'original') return;
  const context = canvas.getContext('2d');
  if (!context) throw new Error('PDF_RENDER_FAILED');
  // Bound the readback buffer independently of zoom and full-page canvas size.
  for (let top = 0; top < canvas.height; top += 64) {
    const strip = context.getImageData(0, top, canvas.width, Math.min(64, canvas.height - top));
    applyPdfPaperRgba(strip.data, paper, preserveColors);
    context.putImageData(strip, 0, top);
  }
}

function clampPage(page: number, pageCount: number) {
  return Math.max(1, Math.min(Math.max(1, pageCount), Math.round(page || 1)));
}

export function resolvedPdfPageRotation(
  pageRotation: number,
  userRotation: ReaderPreferences['pdf']['rotation']
): number {
  const intrinsicRotation = Number.isFinite(pageRotation) ? pageRotation : 0;
  return ((intrinsicRotation + userRotation) % 360 + 360) % 360;
}

const pdfTextLayerStyles = `
  .shuku-pdf-page > canvas, .shuku-pdf-page .textLayer {
    transform-origin: 0 0;
    scale: var(--pdf-preview, 1);
  }
  .shuku-pdf-page .textLayer {
    --scale-round-x: 1px; --scale-round-y: 1px;
    position: absolute; inset: 0; overflow: clip; opacity: 1; line-height: 1;
    letter-spacing: normal; word-spacing: normal; transform-origin: 0 0;
    text-align: initial; text-size-adjust: none; forced-color-adjust: none;
    --min-font-size: 1; --text-scale-factor: calc(var(--total-scale-factor) * var(--min-font-size));
    --min-font-size-inv: calc(1 / var(--min-font-size));
  }
  .shuku-pdf-page .textLayer :is(span, br) {
    color: transparent; position: absolute; white-space: pre; cursor: text;
    transform-origin: 0% 0%; user-select: text;
  }
  .shuku-pdf-page .textLayer > :not(.markedContent),
  .shuku-pdf-page .textLayer .markedContent span:not(.markedContent) {
    z-index: 1; --font-height: 0; --scale-x: 1; --rotate: 0deg;
    font-size: calc(var(--text-scale-factor) * var(--font-height));
    transform: rotate(var(--rotate)) scaleX(var(--scale-x)) scale(var(--min-font-size-inv));
  }
  .shuku-pdf-page .textLayer .markedContent { display: contents; }
  .shuku-pdf-page .textLayer ::selection { background: rgba(37, 99, 235, 0.28); color: transparent; }
  .shuku-pdf-page .textLayer .endOfContent { display: block; position: absolute; inset: 100% 0 0; }
`;

export class PdfReaderAdapter extends ReaderAdapterBase implements ReaderAdapter {
  private readonly container: HTMLElement;
  private readonly fetcher: typeof globalThis.fetch;
  private readonly loadPdfJs: () => Promise<PdfJsModule>;
  private readonly rangeAccess: PdfRangeAccess;
  private readonly viewStorage?: PdfViewStorage;
  private readonly onPdfViewChange?: PdfAdapterOptions['onPdfViewChange'];
  private viewTimer?: ReturnType<typeof setTimeout>;
  private restoredCenter?: PdfPoint;
  private preview?: { entry: RenderedPdfPage; start: PdfPoint; focus: PdfPoint; distance: number };
  private previousMagnification: PdfMagnification | null = null;
  private detailTimer?: ReturnType<typeof setTimeout>;
  private detail?: { task: RenderTask; canvas: HTMLCanvasElement; fallback?: HTMLCanvasElement };
  private rangeSource: PdfRangeByteSource | null = null;
  private documentFailure: Error | null = null;
  private rangeWorker?: { worker: PDFWorker; stop: AbortController; source: PdfRangeByteSource };
  private readonly viewListeners = new Set<(model: PdfViewModel) => void>();
  private pdfjs: PdfJsModule | null = null;
  private loadingTask: PDFDocumentLoadingTask | null = null;
  private document: PDFDocumentProxy | null = null;
  private preferences: ReaderPreferences | null = null;
  private openContext: ReaderAdapterOpenContext | null = null;
  private pageNumber = 1;
  private pageProgression = 0;
  private pageCount = 0;
  private lastDirection: 1 | -1 = 1;
  private renderEpoch = 0;
  private renderedPages = new Map<number, RenderedPdfPage>();
  private pendingPages = new Set<RenderedPdfPage>();
  private pendingCropTasks = new Set<RenderTask>();
  private resizeObserver: ResizeObserver | null = null;
  private resizeFrame: number | null = null;
  private resizeController: AbortController | null = null;
  private observedViewportSize: { width: number; height: number } | null = null;
  private renderTail: Promise<void> = Promise.resolve();
  private cropBoxes = new Map<number, PdfCropBox | null>();
  private scrollFrame: number | null = null;
  private continuousRenderController: AbortController | null = null;
  private continuousSlots = new Map<number, HTMLElement>();
  private strip?: PdfStripLayout;
  private stripRoot?: HTMLElement;
  private stripWidth = 0;
  private stripScroll?: { left: number; top: number; column: number };
  private thumbnailTail: Promise<void> = Promise.resolve();
  private thumbnailTask?: RenderTask;
  private returnView?: PdfView;
  private continuousFailures = new Set<number>();
  private pendingStripPosition?: number;
  private autoRemainder = 0;
  readonly marks = new PdfMarks(() => this.renderedPages.values(), () => this.pageCount);
  private readonly assetId?: string;
  private readonly publicationTitle: string;
  private textLifetime = new AbortController();
  private searchController?: AbortController;
  private manualFlow?: ReaderPreferences['pdf']['flow'];
  private cancelSpeech?: () => void;
  private speechSignal?: AbortSignal;
  private speechTurn?: ReaderCommand;
  private selectionTimer?: ReturnType<typeof setTimeout>;
  private holdTimer?: ReturnType<typeof setTimeout>;
  private press?: PdfPoint & { number: number };
  onSelection?: (value: SelectionExcerpt | null) => void;
  onFind?: () => void;
  onTextUnavailable?: () => void;
  onTextLimit?: () => void;
  searchHasText?: boolean;
  private passwordCallback: ((password: string) => void) | null = null;
  private passwordReason: PdfViewModel['passwordReason'];
  private status: PdfViewModel['status'] = 'idle';
  private error: string | undefined;
  private readonly handleScroll = () => {
    if (this.status !== 'ready' || this.preview) return;
    if (this.strip) {
      if (this.stripScroll?.top === this.container.scrollTop && this.stripScroll.left === this.container.scrollLeft) return;
      if (this.scrollFrame !== null) return;
      this.scrollFrame = requestAnimationFrame(() => {
        this.scrollFrame = null;
        if (!this.strip || this.status !== 'ready' || this.preview) return;
        if (this.stripScroll?.top === this.container.scrollTop && this.stripScroll.left === this.container.scrollLeft) return;
        const oldPage = this.pageNumber;
        const oldProgression = this.pageProgression;
        this.readStripPosition();
        if (oldPage !== this.pageNumber || oldProgression !== this.pageProgression) {
          this.emitLocation(this.currentOperation(), 'scroll');
          this.emitView();
        }
        if (oldPage !== this.pageNumber) this.refreshStrip();
        this.rememberScroll();
      });
    } else {
      this.rememberScroll();
    }
  };

  private rememberScroll() {
    const entry = this.renderedPages.get(this.pageNumber);
    if (entry && this.isVisible(entry)) this.rememberPlacement(entry);
    clearTimeout(this.viewTimer);
    this.viewTimer = setTimeout(this.saveView, 120);
    this.scheduleDetail();
  }

  private readStripPosition() {
    const strip = this.strip;
    if (!strip) return;
    const line = this.container.scrollTop + this.container.clientHeight / 2;
    const page = strip.pageAt(line);
    this.lastDirection = page < this.pageNumber ? -1 : 1;
    if (page !== this.pageNumber) this.interruptSpeech();
    this.pageNumber = page;
    this.pageProgression = quantizePageProgression((line - strip.top(page)) / strip.height(page));
    this.rememberStripScroll();
  }

  // Every sheet is centered in the strip. Keep the displacement from that
  // center even when a temporary narrow window clamps the browser's scrollLeft.
  private stripColumn() {
    const { scrollLeft, clientWidth } = this.container;
    return this.stripScroll?.left === scrollLeft
      ? this.stripScroll.column : scrollLeft - (this.stripWidth - clientWidth) / 2;
  }

  private placeStripColumn(column: number) {
    const maximum = this.stripWidth - this.container.clientWidth;
    this.container.scrollLeft = Math.max(0, Math.min(maximum, maximum / 2 + column));
  }

  private rememberStripScroll(column = this.stripColumn()) {
    this.stripScroll = { left: this.container.scrollLeft, top: this.container.scrollTop, column };
  }

  private refreshStrip(retryPage?: number) {
    this.continuousRenderController?.abort();
    const controller = new AbortController();
    this.continuousRenderController = controller;
    const generation = this.currentGeneration();
    const refresh = async () => {
      if (retryPage !== undefined) {
        await this.recoverRangeWorker(generation, controller.signal);
        this.assertActive(generation, controller.signal);
        this.continuousFailures.delete(retryPage);
      }
      await this.renderContinuousWindow(generation, controller.signal);
      if (this.isActive(generation, controller.signal) && this.pendingStripPosition === this.pageNumber
        && (retryPage === undefined || retryPage === this.pageNumber) && this.renderedPages.has(this.pageNumber)) {
        this.saveView();
        this.emitLocation(this.currentOperation(), 'scroll');
      }
    };
    void refresh().catch((reason) => {
      if (!this.isActive(generation)) return;
      const cancelled = controller.signal.aborted || reason instanceof StaleReaderOperationError
        || this.isRenderingCancelled(reason) || isAbortError(reason);
      if (retryPage !== undefined && this.continuousRenderController === controller
        && !this.terminalFailure
        && !this.renderedPages.has(retryPage) && (!cancelled || this.continuousFailures.has(retryPage))) {
        this.continuousFailures.add(retryPage);
        const slot = this.continuousSlots.get(retryPage);
        if (slot) this.renderContinuousFailure(slot, retryPage);
      }
      if (!cancelled) emitReaderDebug('warning', 'PDF_STRIP_RENDER_FAILED', { reason: errorMessage(reason, 'PDF_RENDER_FAILED') });
    });
  }

  constructor(options: PdfAdapterOptions) {
    super();
    this.container = options.container;
    this.assetId = options.assetId;
    this.publicationTitle = options.publicationTitle ?? '';
    this.viewStorage = options.viewStorage;
    this.onPdfViewChange = options.onPdfViewChange;
    this.container.ownerDocument?.defaultView?.addEventListener('pagehide', this.saveView);
    this.rangeAccess = options.rangeAccess;
    this.fetcher = options.fetch ?? globalThis.fetch.bind(globalThis);
    this.loadPdfJs = options.loadPdfJs ?? (() => import('pdfjs-dist/legacy/build/pdf.mjs'));
    if (options.onViewModel) this.viewListeners.add(options.onViewModel);
    this.container.ownerDocument?.addEventListener?.('selectionchange', this.selectionChanged);
    this.container.addEventListener('pointerdown', this.startPress);
    this.container.addEventListener('pointermove', this.movePress);
    this.container.addEventListener('pointerup', this.finishPress);
    this.container.addEventListener('pointercancel', this.cancelPress);
    this.container.addEventListener('touchend', this.consumeNoteTouch, { passive: false });
    this.container.addEventListener('click', this.activateNote);
    this.container.addEventListener('scroll', this.handleScroll, { passive: true });
    this.container.addEventListener('touchstart', this.beginPinch, { passive: false });
    this.container.addEventListener('touchmove', this.movePinch, { passive: false });
    this.container.addEventListener('touchend', this.finishPinch);
    this.container.addEventListener('touchcancel', this.cancelZoom);
  }

  subscribeView(listener: (model: PdfViewModel) => void) {
    this.viewListeners.add(listener);
    listener(this.viewModel());
    return () => this.viewListeners.delete(listener);
  }

  getViewModel() {
    return this.viewModel();
  }

  get assetRevision() {
    return this.rangeSource?.assetRevision ?? null;
  }

  getCapabilities(): ReaderCapabilities {
    return {
      canGoNext: this.pageNumber < this.pageCount || Boolean(this.strip && this.container.scrollTop + READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS < this.strip.maxScroll),
      canGoPrevious: this.pageNumber > 1 || Boolean(this.strip && this.container.scrollTop > 0),
      canJumpToProgress: true,
      canJumpToHref: false,
      canJumpToIndex: true,
      canZoom: true,
      canSelectText: true,
      supportsPagination: true,
      supportsScrolling: this.preferences?.pdf.flow === 'continuous',
      supportsSpreads: false,
      readingDirection: 'ltr'
    };
  }


  private chapterLabel(page: number) {
    const locale = normalizeLocale(documentOwner(this.container).documentElement?.lang);
    return translateMessage(locale, '第 {value0} 页', { value0: page.toLocaleString(locale) });
  }

  clearSelection() {
    const selected = this.container.ownerDocument?.getSelection?.();
    if (selected?.anchorNode && this.container.contains(selected.anchorNode)) selected.removeAllRanges();
    this.onSelection?.(null);
  }

  private readonly selectionChanged = () => {
    clearTimeout(this.selectionTimer);
    if (!this.onSelection) return;
    this.selectionTimer = setTimeout(() => {
      const selected = this.container.ownerDocument.getSelection();
      if (!selected || !selected.rangeCount || selected.isCollapsed || this.preview || this.status !== 'ready') {
        this.onSelection?.(null);
        return;
      }
      const range = selected.getRangeAt(0);
      const sheet = [...this.renderedPages.values()].find((page) => page.wrapper.contains(range.startContainer));
      if (!sheet) { this.onSelection?.(null); return; }
      if (!sheet.wrapper.contains(range.endContainer)) {
        this.onSelection?.(null);
        this.onTextLimit?.();
        return;
      }
      try {
        this.onSelection?.(pdfSelection(sheet, range, this.marks.edition, this.chapterLabel(sheet.number)));
      } catch (error) {
        if (!(error instanceof RangeError)) throw error;
        this.onSelection?.(null);
        this.onTextLimit?.();
      }
    }, 110);
  };

  private readonly startPress = (event: PointerEvent) => {
    this.cancelPress();
    if (!event.isPrimary || event.button || this.preview || this.status !== 'ready') return;
    const sheet = [...this.renderedPages.values()].find((entry) => entry.wrapper.contains(event.target as Node));
    if (!sheet) return;
    this.press = { x: event.clientX, y: event.clientY, number: sheet.number };
    if (!this.onTextUnavailable || sheet.textLayer?.textContentItemsStr?.some((item) => item.trim())) return;
    this.holdTimer = setTimeout(() => {
      if (this.press && !this.preview && this.isVisible(sheet)) this.onTextUnavailable?.();
    }, 480);
  };
  private readonly movePress = (event: PointerEvent) => {
    if (this.press && Math.hypot(event.clientX - this.press.x, event.clientY - this.press.y) > 9) this.cancelPress();
  };
  private readonly finishPress = () => { clearTimeout(this.holdTimer); };
  private readonly cancelPress = () => { this.finishPress(); this.press = undefined; };
  private readonly consumeNoteTouch = (event: TouchEvent) => {
    const point = event.changedTouches?.[0];
    if (!point || event.touches.length || !this.press) return;
    const sheet = this.renderedPages.get(this.press.number);
    if (sheet && this.marks.noteAt(sheet, point.clientX, point.clientY)) event.stopPropagation();
  };
  private readonly activateNote = (event: MouseEvent) => {
    const press = this.press;
    this.cancelPress();
    if (!press || this.preview || this.container.ownerDocument.getSelection()?.toString().trim()) return;
    const sheet = this.renderedPages.get(press.number);
    const id = sheet && this.marks.noteAt(sheet, event.clientX, event.clientY);
    if (!id) return;
    event.stopPropagation();
    this.marks.onActivate?.(id);
  };

  positionForAnchor(anchor: TextAnchor): ReaderPositionReport | null {
    const target = this.marks.target(anchor);
    if (!target) return null;
    return this.positionReport(target.page, anchor.locator);
  }

  focusAnchor(anchor: TextAnchor) {
    const target = this.marks.target(anchor);
    if (target) this.marks.showFocus(target);
  }

  private revealText(target: PdfTextTarget) {
    const sheet = this.renderedPages.get(target.page);
    if (!sheet || !this.isVisible(sheet)) return;
    const [left, top, right, bottom] = pdfDisplayRect(target.rects[0], sheet.cropBox, sheet.settings.rotation);
    const center = { x: Math.max(0, Math.min(1, (left + right) / 2)), y: Math.max(0, Math.min(1, (top + bottom) / 2)) };
    this.positionAt(sheet, center);
    this.rememberPlacement(sheet, center);
    if (this.strip) this.refreshStrip();
    this.scheduleDetail();
  }

  // Search owns at most one detached text layer and never a page bitmap.
  // Mount it for geometry only when the query actually matches that page.
  private async inspectPageText<T>(number: number, signal: AbortSignal,
    inspect: (index: PdfTextIndex, measure: () => PdfSheet) => T): Promise<T> {
    const generation = this.currentGeneration();
    this.assertActive(generation, signal);
    if (this.documentFailure) throw this.documentFailure;
    const pdfjs = this.pdfjs;
    const doc = this.document;
    if (!pdfjs || !doc || !Number.isSafeInteger(number) || number < 1 || number > this.pageCount) throw new Error(LOCATION_RESTORE_FAILED);
    const visible = this.renderedPages.get(number);
    if (visible && this.isVisible(visible)) return inspect(pdfTextIndex(visible.textLayer), () => visible);
    // Evict parsed page objects using the pinned SDK's existing window. The
    // reader's active page and Range source ownership remain unchanged.
    await this.inWorker(doc.setReadingWindow(number - 1), signal);
    this.assertActive(generation, signal);
    const page = await this.inWorker(doc.getPage(number), signal);
    const owner = documentOwner(this.container);
    const wrapper = owner.createElement('div');
    let layer: TextLayer | undefined;
    const cancel = () => layer?.cancel();
    try {
      this.assertActive(generation, signal);
      const viewport = page.getViewport({ scale: 1, rotation: 0 });
      this.assertPageGeometry(viewport);
      wrapper.className = 'shuku-pdf-page';
      wrapper.setAttribute('aria-hidden', 'true');
      Object.assign(wrapper.style, { position: 'fixed', inset: '0 auto auto 0', contain: 'strict', visibility: 'hidden',
        width: viewport.width + 'px', height: viewport.height + 'px', pointerEvents: 'none' });
      const css = owner.createElement('style');
      css.textContent = pdfTextLayerStyles;
      const container = owner.createElement('div');
      container.className = 'textLayer';
      container.style.setProperty('--total-scale-factor', String(page.userUnit || 1));
      wrapper.append(css, container);
      layer = new pdfjs.TextLayer({ textContentSource: page.streamTextContent({ includeMarkedContent: true }), container, viewport });
      signal.addEventListener('abort', cancel, { once: true });
      await this.inWorker(layer.render(), signal);
      this.assertActive(generation, signal);
      return inspect(pdfTextIndex(layer), () => {
        if (!wrapper.isConnected) owner.body.append(wrapper);
        // This private layer is unrotated. Project to the intrinsic PDF page.
        return { number, wrapper, settings: { rotation: -resolvedPdfPageRotation(page.rotate, 0) },
          cropBox: { left: 0, top: 0, right: 1, bottom: 1 } };
      });
    } finally {
      signal.removeEventListener('abort', cancel);
      layer?.cancel();
      wrapper.remove();
      if (!this.renderedPages.has(number)) page.cleanup();
    }
  }

  private async restoreTextWindow(doc: PDFDocumentProxy | null) {
    if (doc && this.document === doc && !this.documentFailure && !this.searchController) {
      await this.inWorker(doc.setReadingWindow(this.pageNumber - 1));
    }
  }

  async hasPageText(index: number, signal: AbortSignal): Promise<boolean> {
    const doc = this.document;
    const cold = !this.renderedPages.has(index + 1);
    try {
      return await this.inspectPageText(index + 1, AbortSignal.any([signal, this.textLifetime.signal]), (text) => !!text.text.trim());
    } finally {
      if (cold) await this.restoreTextWindow(doc);
    }
  }

  async *search(options: SearchOptions, signal: AbortSignal): AsyncGenerator<SearchHit[]> {
    this.searchController?.abort();
    const controller = new AbortController();
    this.searchController = controller;
    this.searchHasText = undefined;
    const request = AbortSignal.any([signal, controller.signal, this.textLifetime.signal]);
    const doc = this.document;
    const first = options.chapterOnly ? this.pageNumber : 1;
    const last = options.chapterOnly ? this.pageNumber : this.pageCount;
    const match = textMatcher(options);
    let total = 0;
    let cold = false;
    let anyText = false;
    let started = performance.now();
    try {
      if (!options.keyword.trim()) return;
      for (let number = first; number <= last && !request.aborted; number++) {
        if (!this.renderedPages.has(number)) cold = true;
        const hits = await this.inspectPageText(number, request, (index, measure) => {
          const results: SearchHit[] = [];
          if (!index.text.trim()) return results;
          anyText = true;
          let sheet: PdfSheet | undefined;
          for (const { start, end } of match(index.text.replace(/\n/g, ' '))) {
            sheet ??= measure();
            const rects = pdfTextRects(sheet, index, start, end);
            if (!rects.length) continue;
            const quote = index.text.slice(start, end);
            const anchor = pdfTextAnchor(this.marks.edition, number, start, quote, rects);
            results.push({ id: number + '-' + start, chapterKey: String(number), chapter: this.chapterLabel(number),
              anchor, quote, before: index.text.slice(Math.max(0, start - 48), start), after: index.text.slice(end, end + 48) });
            if (++total === READER_PDF_TEXT.maxHits) break;
          }
          return results;
        });
        if (request.aborted) return;
        this.searchHasText = anyText;
        if (hits.length) yield hits;
        if (total === READER_PDF_TEXT.maxHits) return;
        if (performance.now() - started > 14) {
          await new Promise((resume) => setTimeout(resume, 0));
          started = performance.now();
        }
      }
    } catch (error) {
      if (request.aborted) return;
      if (error instanceof RangeError) this.onTextLimit?.();
      throw error;
    } finally {
      if (this.searchController === controller) {
        this.searchController = undefined;
        if (cold) await this.restoreTextWindow(doc);
      }
    }
  }

  get supportsSpeech() { return !!this.document && !this.terminalFailure; }

  private interruptSpeech(command?: ReaderCommand) {
    if (this.speechTurn && (!command || command === this.speechTurn)) return;
    if (!readerSpeech.yieldPausedSource(this.speechSignal)) this.stopSpeech();
  }

  private stopSpeech() {
    this.cancelSpeech?.();
  }

  private async *speechPassages(
    number: number, signal: AbortSignal, advance?: SpeechTurn, selection?: TextAnchor
  ): AsyncGenerator<SpeechPassage> {
    if (selection) {
      const position = this.positionForAnchor(selection);
      const target = this.marks.target(selection);
      if (target && position && target.page === number) {
        for (const { quote } of pdfSpeechRanges(target.quote)) {
          if (signal.aborted || number !== this.pageNumber) return;
          yield { text: quote, position };
        }
      }
      return;
    }
    let margins = new Set<string>();
    let spoken = false;
    while (!signal.aborted && number === this.pageNumber) {
      let sheet = this.renderedPages.get(number);
      if (!sheet || !this.isVisible(sheet)) return;
      let index = pdfTextIndex(sheet.textLayer);
      let found = false;
      const reading = pdfSpeechLines(sheet, index, margins);
      margins = reading.margins;
      for (const line of reading.lines) {
        for (const sentence of pdfSpeechRanges(line.text)) {
          if (signal.aborted || number !== this.pageNumber) return;
          const current = this.renderedPages.get(number);
          if (!current || !this.isVisible(current)) return;
          if (current !== sheet) {
            sheet = current;
            index = pdfTextIndex(sheet.textLayer);
          }
          const start = line.start + sentence.start;
          const rects = pdfTextRects(sheet, index, start, line.start + sentence.end);
          if (!rects.length) continue;
          const anchor = pdfTextAnchor(this.marks.edition, number, start, sentence.quote, rects);
          const position = this.positionForAnchor(anchor);
          if (!position) continue;
          spoken = found = true;
          yield { text: sentence.quote, position };
        }
      }
      // An empty starting page is reported by ReaderSpeech. An empty subsequent page
      // stops here as well, even if there is text on a later page.
      if (!found) {
        if (spoken && !signal.aborted) this.onTextUnavailable?.();
        return;
      }
      if (!advance || signal.aborted || number >= this.pageCount || number !== this.pageNumber) return;
      const command = { type: 'go-to-index' as const, index: ++number };
      this.speechTurn = command;
      try {
        if (!await advance(command, signal)) return;
      } finally {
        if (this.speechTurn === command) this.speechTurn = undefined;
      }
    }
  }

  startSpeech(
    identity: Pick<SpeechSource, 'userId' | 'resourceId' | 'namespace' | 'save'>, advance?: SpeechTurn, selection?: TextAnchor
  ) {
    if (!this.preferences || !this.supportsSpeech) return;
    this.stopSpeech();
    const controller = new AbortController();
    const { signal } = controller;
    const doc = this.container.ownerDocument;
    this.speechSignal = signal;
    const cancel = () => this.stopSpeech();
    const interrupt = () => this.interruptSpeech();
    doc.addEventListener('visibilitychange', () => { if (doc.hidden) cancel(); }, { signal });
    doc.defaultView?.addEventListener('pagehide', cancel, { signal });
    this.container.addEventListener('wheel', interrupt, { signal, passive: true });
    this.container.addEventListener('touchmove', interrupt, { signal, passive: true });
    const passages = this.speechPassages(this.pageNumber, signal, advance, selection);
    let savedPage = 0;
    this.cancelSpeech = readerSpeech.start({
      ...identity, title: this.publicationTitle, passages, localOnly: true, signal,
      restore: async (position) => {
        const target = pdfLocatorTarget(position.locator, this.pageCount);
        if (!target || signal.aborted) return false;
        savedPage = 0;
        if (advance && target.page !== this.pageNumber) {
          const command = { type: 'go-to-position' as const, position };
          this.speechTurn = command;
          try {
            if (!await advance(command, signal)) return false;
          } finally {
            if (this.speechTurn === command) this.speechTurn = undefined;
          }
        }
        if (signal.aborted || target.page !== this.pageNumber) return false;
        await this.showSpeech(position);
        return true;
      },
      // Passage text and its transient rectangles stay out of reading progress.
      save: () => {
        if (signal.aborted || this.pageNumber === savedPage) return;
        savedPage = this.pageNumber;
        identity.save(this.positionReport());
      },
      release: () => {
        controller.abort();
        this.cancelSpeech = undefined;
        this.speechSignal = undefined;
        this.marks.showSpeech();
        void passages.return(undefined).catch((error) => console.error('PDF speech cleanup failed', error));
      }
    }, this.preferences.speech);
  }

  async showSpeech(position?: ReaderPositionReport) {
    const target = position && pdfLocatorTarget(position.locator, this.pageCount);
    if (target && target.page === this.pageNumber) {
      this.marks.showSpeech(target);
      const span = this.container.querySelector('[data-pdf-mark="speech"]');
      const bounds = span?.getBoundingClientRect();
      const view = this.container.getBoundingClientRect();
      if (bounds && (bounds.top < view.top || bounds.bottom > view.bottom ||
        bounds.left < view.left || bounds.right > view.right)) this.revealText(target);
    } else this.marks.showSpeech();
  }

  automaticState(continuous?: boolean): 'waiting' | 'ready' | 'failed' {
    if (this.status === 'error' || this.documentFailure || this.continuousFailures.has(this.pageNumber)) return 'failed';
    if (this.status !== 'ready' || this.preview) return 'waiting';
    // The user's choice can arrive one frame before applyPreferences builds the strip.
    // A missing strip is not the end of the book and must not trigger a page turn.
    if (continuous !== undefined && continuous !== Boolean(this.strip)) return 'waiting';
    const page = this.renderedPages.get(this.pageNumber);
    return page?.settled && this.isVisible(page) ? 'ready' : 'waiting';
  }

  scrollAutomatically(distance: number) {
    if (!this.strip || this.automaticState() !== 'ready' || !Number.isFinite(distance) || distance < 0) return false;
    const before = this.container.scrollTop;
    if (before + READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS >= this.strip.maxScroll) return false;
    // Retain subpixel movement across frames on browsers with integral offsets.
    const delta = distance + this.autoRemainder;
    this.container.scrollTop = Math.min(this.strip.maxScroll, before + delta);
    this.autoRemainder = delta - (this.container.scrollTop - before);
    return true;
  }

  async readOriginal(index: number, signal: AbortSignal): Promise<Blob> {
    const generation = this.currentGeneration();
    const page = index + 1;
    const canvas = await this.renderPageImage(page, signal, true);
    try {
      const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/png'));
      this.assertActive(generation, signal);
      if (page !== this.pageNumber) throw new StaleReaderOperationError();
      if (!blob) throw new Error('PDF_RENDER_FAILED');
      return blob;
    } finally {
      canvas.width = canvas.height = 0;
    }
  }

  renderThumbnail(pageNumber: number, signal: AbortSignal): Promise<HTMLCanvasElement> {
    return this.renderPageImage(pageNumber, signal, false);
  }

  private renderPageImage(pageNumber: number, signal: AbortSignal, original: boolean) {
    const generation = this.currentGeneration();
    const task = this.thumbnailTail.then(async () => {
      this.assertActive(generation, signal);
      const pdfjs = this.pdfjs;
      if (this.documentFailure) throw this.documentFailure;
      const settings = this.preferences?.pdf;
      if (!this.document || !pdfjs || !this.preferences || !settings || !Number.isSafeInteger(pageNumber)
        || pageNumber < 1 || pageNumber > this.pageCount) throw new Error(LOCATION_RESTORE_FAILED);
      if (original && pageNumber !== this.pageNumber) throw new StaleReaderOperationError();
      // A preview may fetch only its own page. It never moves the reading window.
      const page = await this.inWorker(this.document.getPage(pageNumber));
      const canvas = documentOwner(this.container).createElement('canvas');
      try {
        this.assertActive(generation, signal);
        if (original && pageNumber !== this.pageNumber) throw new StaleReaderOperationError();
        const rotation = resolvedPdfPageRotation(page.rotate, original ? 0 : settings.rotation);
        const base = page.getViewport({ scale: 1, rotation });
        this.assertPageGeometry(base);
        // The recognition sheet uses the whole intrinsic page, before display
        // rotation, crop or paper tint. Rasterize at 216 dpi within the same limits.
        const scale = original ? 3 : READER_PDF_STRIP.thumbnailLongEdge / Math.max(base.width, base.height);
        const budget = computePdfRenderBudget({ cssWidth: base.width * scale, cssHeight: base.height * scale,
          devicePixelRatio: 1, maxDimension: original ? undefined : READER_PDF_STRIP.thumbnailLongEdge });
        const viewport = page.getViewport({ scale: scale * budget.outputScale, rotation });
        canvas.width = budget.pixelWidth;
        canvas.height = budget.pixelHeight;
        const task = page.render({ canvas, viewport, annotationMode: pdfjs.AnnotationMode.DISABLE, background: '#ffffff' });
        this.thumbnailTask = task;
        const cancel = () => task.cancel();
        signal.addEventListener('abort', cancel, { once: true });
        try {
          await this.inWorker(task.promise);
          this.assertActive(generation, signal);
          if (!original) tintPdfCanvas(canvas, paperOf(this.preferences), this.preferences.pdf.preserveColors);
          return canvas;
        } finally {
          signal.removeEventListener('abort', cancel);
          if (this.thumbnailTask === task) this.thumbnailTask = undefined;
        }
      } catch (error) {
        canvas.width = canvas.height = 0;
        this.assertActive(generation, signal);
        throw error;
      } finally {
        if (!this.renderedPages.has(pageNumber)) page.cleanup();
      }
    });
    this.thumbnailTail = task.then(() => undefined, () => undefined);
    return task;
  }

  // PDF.js promises such as getPage can remain unresolved when a Range fails.
  // Only the calls in the failed worker's lifetime should observe its termination.
  private async inWorker<T>(request: Promise<T>, operation?: AbortSignal): Promise<T> {
    const worker = this.rangeWorker?.stop.signal;
    const signal = worker && operation ? AbortSignal.any([worker, operation]) : operation ?? worker;
    if (!signal) return request;
    let reject!: (reason: unknown) => void;
    const stopped = new Promise<never>((_, fail) => { reject = fail; });
    const stop = () => reject(signal.reason);
    signal.addEventListener('abort', stop, { once: true });
    try {
      return await Promise.race([request, stopped]);
    } finally {
      signal.removeEventListener('abort', stop);
    }
  }

  private assertPageGeometry({ width, height }: { width: number; height: number }) {
    if (Number.isFinite(width) && Number.isFinite(height) && width > 0 && height > 0) return;
    // PAGE_VALIDITY rejects the entire publication, including discoveries in
    // thumbnails and adjacent sheets rendered outside the navigation promise.
    try {
      rejectReaderSafety(READER_SAFETY_RULE_IDS.PDF_PAGE_VALIDITY);
    } catch (error) {
      if (error instanceof ReaderSafetyPolicyError) this.reportDocumentFailure(error);
      throw error;
    }
  }

  private get terminalFailure() {
    return isRangeNetworkFailure(this.documentFailure) ? null : this.documentFailure;
  }

  private reportDocumentFailure(error: Error) {
    this.documentFailure = error;
    if (!this.document || isRangeNetworkFailure(error)) return;
    this.pendingStripPosition = undefined;
    for (const page of this.continuousFailures) {
      const slot = this.continuousSlots.get(page);
      if (!slot) continue;
      delete slot.dataset.pdfFailure;
      slot.replaceChildren();
    }
    this.continuousFailures.clear();
    this.status = 'error';
    this.error = this.pdfErrorMessage(error);
    this.emitView();
    this.emit({ type: 'error', error: {
      code: this.pdfErrorCode(error), message: this.error, recoverable: false,
      ...(error instanceof ReaderSafetyPolicyError ? { safeContext: { ruleId: error.ruleId, action: error.action } } : {})
    } });
  }

  private abortRangeWorker(source: PdfRangeByteSource, reason: unknown) {
    const owner = this.rangeWorker;
    if (owner?.source !== source) return;
    this.loadingTask = null;
    this.rangeWorker = undefined;
    owner.stop.abort(reason);
    owner.source.abort();
    owner.worker.destroy();
  }

  private async loadDocument(pdfjs: PdfJsModule, rangeSource: PdfRangeByteSource, initialData: Uint8Array,
    generation: number, signal: AbortSignal) {
    // PDF.js's graceful Terminate waits for outstanding operator-list requests.
    // A failed range cannot complete them, so own the Range worker explicitly.
    const owner = initialData.byteLength < rangeSource.length
      ? { worker: new pdfjs.PDFWorker(), stop: new AbortController(), source: rangeSource } : undefined;
    this.rangeWorker = owner;
    const source = createPdfJsDocumentSource(pdfjs, rangeSource, initialData, (error) => {
      if (this.loadingTask !== loadingTask || !this.isActive(generation)) return;
      this.reportDocumentFailure(error);
      this.cancelPendingRenders();
      this.thumbnailTask?.cancel();
      this.clearDetail();
      this.abortRangeWorker(rangeSource, error);
    });
    const loadingTask = pdfjs.getDocument({
      ...source,
      worker: owner?.worker,
      useWorkerFetch: true,
      wasmUrl: withBasePath('/vendor/pdfjs/wasm/'),
      cMapUrl: withBasePath('/vendor/pdfjs/cmaps/'),
      standardFontDataUrl: withBasePath('/vendor/pdfjs/standard_fonts/'),
      // Use the renderer's standard recovery for missing fonts and minor content errors.
      stopAtErrors: false,
      // The reader never evaluates PDF actions or XFA content. Links and
      // annotations are deliberately not rendered below either, leaving the
      // canvas plus selectable text as the complete execution surface.
      enableXfa: false
    });
    this.loadingTask = loadingTask;
    loadingTask.onPassword = () => {
      if (!this.isActive(generation, signal) || this.loadingTask !== loadingTask) return;
      const failure = readerSafetyFailure(READER_SAFETY_RULE_IDS.COMMON_DRM_REJECTED);
      this.passwordCallback = null;
      this.passwordReason = undefined;
      this.status = 'error';
      this.error = '加密或密码保护的 PDF 暂不支持阅读';
      this.emitView();
      this.emit({
        type: 'error',
        error: {
          code: failure.code,
          message: this.error,
          recoverable: false,
          safeContext: { ruleId: failure.ruleId, action: failure.action }
        }
      }, this.currentOperation());
      void loadingTask.destroy();
    };
    const cancel = () => this.abortRangeWorker(rangeSource, signal.reason);
    if (owner) signal.addEventListener('abort', cancel, { once: true });
    try {
      const document = await this.inWorker(loadingTask.promise);
      this.assertActive(generation, signal);
      this.passwordCallback = null;
      this.passwordReason = undefined;
      if (!Number.isSafeInteger(document.numPages) || document.numPages <= 0) {
        rejectReaderSafety(READER_SAFETY_RULE_IDS.PDF_PAGE_VALIDITY);
      }
      return document;
    } catch (reason) {
      this.abortRangeWorker(rangeSource, reason);
      throw reason;
    } finally {
      signal.removeEventListener('abort', cancel);
    }
  }

  private async recoverRangeWorker(generation: number, signal: AbortSignal) {
    const failure = this.documentFailure;
    const revision = this.rangeSource?.assetRevision;
    const pdfjs = this.pdfjs;
    if (!isRangeNetworkFailure(failure) || !revision || !pdfjs) return;
    this.assertActive(generation, signal);
    const replacement = new PdfRangeByteSource(this.rangeAccess, this.fetcher);
    try {
      const initial = await replacement.prepare(signal, revision, this.rangeSource?.assetVersion);
      this.assertActive(generation, signal);
      // Keep the dead document inaccessible during the replacement handshake.
      const doc = await this.loadDocument(pdfjs, replacement, initial, generation, signal);
      this.assertActive(generation, signal);
      if (doc.numPages !== this.pageCount) rejectReaderSafety(READER_SAFETY_RULE_IDS.PDF_PAGE_VALIDITY);
      this.document = doc;
      this.rangeSource = replacement;
      this.documentFailure = null;
    } catch (reason) {
      this.abortRangeWorker(replacement, reason);
      replacement.abort();
      if (this.isActive(generation, signal) && !isAbortError(reason) && this.documentFailure === failure) {
        this.reportDocumentFailure(reason instanceof Error ? reason : new Error('PDF_RENDER_FAILED', { cause: reason }));
      }
      throw reason;
    }
  }

  async open(context: ReaderAdapterOpenContext) {
    await this.cleanupEngine();
    const generation = this.beginSession(context.sessionId, context.operation);
    this.openContext = context;
    this.preferences = context.preferences;
    const restoredPage = context.initialPosition && pdfBookmarkPage(context.initialPosition);
    const direct = context.initialLocation?.kind === 'pdf' ? context.initialLocation.pageIndex + 1 : 1;
    this.pageNumber = restoredPage ? restoredPage.pageIndex + 1 : direct;
    this.pageProgression = this.progressionFromPosition(context.initialPosition)
      ?? (context.initialLocation?.kind === 'pdf' ? context.initialLocation.pageProgression : 0);
    this.status = 'loading';
    this.error = undefined;
    this.container.dataset.readerEngine = 'pdf-v3';
    this.applySurface();
    this.emitView();
    this.emit({ type: 'phase-changed', phase: 'loading-content' }, context.operation);

    try {
      if ((context.initialPosition && !restoredPage) || !Number.isSafeInteger(this.pageNumber) || this.pageNumber < 1) {
        throw new Error(LOCATION_RESTORE_FAILED);
      }
      if (this.assetId !== undefined && (!this.assetId.trim() || this.assetId === '.' || this.assetId === '..'
        || this.rangeAccess.url !== withBasePath('/api/assets/' + encodeURIComponent(this.assetId)))) {
        throw new PdfAdapterFailure('PDF_INVALID', 'PDF_INVALID');
      }
      const pdfjs = await this.loadPdfJs();
      this.assertActive(generation, context.signal);
      this.pdfjs = pdfjs;
      pdfjs.GlobalWorkerOptions.workerSrc = withBasePath('/vendor/pdfjs/pdf.worker.legacy.mjs?v=6.1.200-streaming-1');
      const rangeSource = new PdfRangeByteSource(this.rangeAccess, this.fetcher);
      this.rangeSource = rangeSource;
      const initialData = await rangeSource.prepare(context.signal);
      this.assertActive(generation, context.signal);
      const saved = rangeSource.assetRevision ? this.viewStorage?.load(rangeSource.assetRevision) : null;
      this.previousMagnification = saved?.previous ?? null;
      if (saved) {
        this.preferences = { ...this.preferences, pdf: saved.settings };
        if (!context.initialLocation && saved.page === this.pageNumber) this.restoredCenter = saved.center;
        this.applySurface();
      }
      const document = await this.loadDocument(pdfjs, rangeSource, initialData, generation, context.signal);
      this.document = document;
      this.pageCount = document.numPages;
      this.marks.edition = this.assetId ? this.assetId + ':' + (rangeSource.assetVersion ?? rangeSource.assetRevision)
        : rangeSource.assetRevision ?? '';
      this.marks.update();
      if (this.pageNumber > this.pageCount) throw new Error(LOCATION_RESTORE_FAILED);
      this.emit({ type: 'metadata-changed', totalPages: this.pageCount }, context.operation);
      this.installResizeObserver(generation);
      this.status = 'loading';
      this.emit({ type: 'phase-changed', phase: 'rendering' }, context.operation);
      await this.queueRender(generation, context.signal);
      this.assertActive(generation, context.signal);
      if (this.terminalFailure) throw this.terminalFailure;
      this.status = 'ready';
      if (saved) this.onPdfViewChange?.(saved.settings);
      this.emitLocation(context.operation, 'layout');
      this.emitView();
      this.emit({ type: 'ready', capabilities: this.getCapabilities(), location: this.location(), position: this.positionReport() }, context.operation);
    } catch (reason) {
      if (isAbortError(reason) || reason instanceof StaleReaderOperationError) return;
      const effectiveReason = this.documentFailure ?? reason;
      if (this.document && this.terminalFailure) throw effectiveReason;
      this.status = 'error';
      this.error = this.pdfErrorMessage(effectiveReason);
      this.emitView();
      this.emit({
        type: 'error',
        error: {
          code: this.pdfErrorCode(effectiveReason),
          message: this.error,
          recoverable: !this.terminalFailure && !(effectiveReason instanceof ReaderSafetyPolicyError),
          ...(effectiveReason instanceof ReaderSafetyPolicyError
            ? { safeContext: { ruleId: effectiveReason.ruleId, action: effectiveReason.action } }
            : {})
        }
      }, context.operation);
      throw effectiveReason;
    }
  }

  providePassword(password: string | null) {
    const callback = this.passwordCallback;
    this.passwordCallback = null;
    if (!callback) return false;
    if (password === null) {
      void this.loadingTask?.destroy();
      this.status = 'error';
      this.error = '已取消 PDF 密码输入';
      this.emitView();
      return true;
    }
    callback(password);
    this.status = 'loading';
    this.emitView();
    return true;
  }

  private async resumeNavigation(context: ReaderAdapterOperationContext) {
    // An explicit, validated move may replace a disconnected worker once.
    // Scroll, layout and speculative neighbor rendering never come through here.
    const generation = this.currentGeneration();
    this.continuousRenderController?.abort();
    try {
      await this.recoverRangeWorker(generation, context.signal);
      this.assertActive(generation, context.signal);
      if (this.documentFailure) return this.failOperation(context, this.pdfErrorCode(this.documentFailure));
    } catch (error) {
      return this.failOperation(context, errorMessage(error, 'retry-failed'));
    }
  }

  async execute(command: ReaderCommand, context: ReaderAdapterOperationContext): Promise<ReaderCommandAck> {
    try {
      this.beginOperation(context);
    } catch {
      return this.failOperation(context, 'stale-session');
    }
    this.cancelZoom();
    if (command.type !== 'cancel' && this.terminalFailure) {
      return this.failOperation(context, this.pdfErrorCode(this.terminalFailure));
    }
    if (command.type === 'retry' && (!this.document || (!this.strip && !this.renderedPages.size && !this.documentFailure))) {
      const previous = this.openContext;
      const preferences = this.preferences;
      if (!previous || !preferences) return this.failOperation(context, 'retry-context-unavailable');
      try {
        await this.open({
          ...previous,
          sessionId: context.operation.sessionId,
          operation: context.operation,
          signal: context.signal,
          preferences
        });
        return context.signal.aborted
          ? this.failOperation(context, 'operation-cancelled')
          : this.ack(context.operation, true, { location: this.location() });
      } catch (reason) {
        return this.failOperation(context, errorMessage(reason, 'retry-failed'));
      }
    }
    if (!this.document || !this.preferences) return this.failOperation(context, 'not-ready');
    if (command.type === 'go-to-href') return this.failOperation(context, 'unsupported-command');
    if (command.type === 'cancel') {
      this.pendingStripPosition = undefined;
      this.continuousRenderController?.abort();
      this.cancelRenders();
      return this.ack(context.operation, true, { location: this.location() });
    }
    const previousSettings = this.preferences;
    let forceRender = false;
    let seek = false;
    let pageChanged = false;
    let textTarget: PdfTextTarget | null = null;
    if (this.strip && (command.type === 'next' || command.type === 'previous')) {
      const direction = command.type === 'next' ? 1 : -1;
      const top = this.container.scrollTop;
      const next = Math.max(0, Math.min(this.strip.maxScroll,
        top + direction * this.container.clientHeight * READER_SCROLL_VIEWPORT_FRACTION));
      if (Math.abs(next - top) < READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS) {
        return this.failOperation(context, direction === 1 ? 'end-of-document' : 'start-of-document');
      }
      if (this.documentFailure) {
        const failure = await this.resumeNavigation(context);
        if (failure) return failure;
      }
      const before = this.pageNumber;
      this.container.scrollTop = next;
      this.readStripPosition();
      this.continuousFailures.delete(this.pageNumber);
      pageChanged = before !== this.pageNumber;
    } else if (command.type === 'set-zoom') {
      this.preferences = { ...this.preferences, pdf: { ...this.preferences.pdf, zoom: Math.max(0.6, Math.min(5, command.zoom)) } };
      forceRender = true;
    } else {
      let target = this.pageNumber;
      let targetProgression = 0;
      const view = command.type === 'go-to-index' ? command.pdfView : undefined;
      if (command.type === 'next') target += 1;
      else if (command.type === 'previous') target -= 1;
      else if (command.type === 'first') target = 1;
      else if (command.type === 'last') target = this.pageCount;
      else if (command.type === 'go-to-progress') {
        if (!Number.isFinite(command.progression)) return this.failOperation(context, LOCATION_RESTORE_FAILED);
        target = pdfPageAtProgress(command.progression, this.pageCount);
      } else if (command.type === 'go-to-index') {
        if (!Number.isSafeInteger(command.index) || command.index < 1 || command.index > this.pageCount) {
          return this.failOperation(context, LOCATION_RESTORE_FAILED);
        }
        target = command.index;
        if (view && (view.page !== target || !(view.center.x >= 0 && view.center.x <= 1 && view.center.y >= 0 && view.center.y <= 1)
          || !(view.settings.zoom >= 0.6 && view.settings.zoom <= 5))) return this.failOperation(context, LOCATION_RESTORE_FAILED);
      } else if (command.type === 'go-to-position') {
        const page = pdfBookmarkPage(command.position, this.pageCount);
        if (!page) throw new Error(LOCATION_RESTORE_FAILED);
        target = page.pageIndex + 1;
        if (parseStandardReaderLocator(command.position.locator)?.locations.pdfRects !== undefined) {
          textTarget = pdfLocatorTarget(command.position.locator, this.pageCount);
          if (!textTarget) throw new Error(LOCATION_RESTORE_FAILED);
        }
        targetProgression = this.progressionFromPosition(command.position) ?? 0;
      } else if (command.type === 'retry') {
        forceRender = !this.strip;
      }
      const clamped = clampPage(target, this.pageCount);
      if (clamped === this.pageNumber && targetProgression === this.pageProgression && command.type !== 'retry'
        && !view && !textTarget && !this.continuousFailures.has(clamped)) {
        if (command.type === 'go-to-position') {
          return this.ack(context.operation, true, { location: this.location(), position: this.positionReport() });
        }
        if (command.type === 'next') this.emitLocation(context.operation);
        return this.failOperation(context, command.type === 'next' ? 'end-of-document' : command.type === 'previous' ? 'start-of-document' : 'no-op');
      }
      if (this.documentFailure) {
        const failure = await this.resumeNavigation(context);
        if (failure) return failure;
      }
      this.continuousFailures.delete(clamped);
      if (view) {
        this.returnView = view;
        const pdf = { ...this.preferences.pdf, zoom: view.settings.zoom, fit: view.settings.fit };
        forceRender = pdf.zoom !== this.preferences.pdf.zoom || pdf.fit !== this.preferences.pdf.fit;
        this.preferences = { ...this.preferences, pdf };
      }
      this.lastDirection = clamped >= this.pageNumber ? 1 : -1;
      pageChanged = clamped !== this.pageNumber;
      this.pageNumber = clamped;
      this.pageProgression = targetProgression;
      seek = command.type !== 'retry';
    }

    if (pageChanged || seek) {
      this.interruptSpeech(command);
      this.clearSelection();
      this.marks.showFocus();
    }
    if (forceRender) this.applySurface();
    this.emit({ type: 'activity' }, context.operation);
    this.status = 'loading';
    this.emitView();
    try {
      await this.queueRender(this.currentGeneration(), context.signal, forceRender, seek);
      if (this.terminalFailure) throw this.terminalFailure;
      if (this.returnView) {
        this.previousMagnification = this.returnView.previous;
        this.returnView = undefined;
        if (forceRender) this.onPdfViewChange?.(this.storedPdf(this.preferences.pdf));
      } else if (pageChanged && this.preferences.pdf.flow === 'paged') {
        this.container.scrollLeft = 0;
        this.container.scrollTop = 0;
      }
      this.status = 'ready';
      this.error = undefined;
      if (textTarget) {
        this.revealText(textTarget);
        this.marks.showFocus(textTarget);
      }
      this.saveView();
      const layoutOnly = this.strip && (command.type === 'set-zoom'
        || (command.type === 'retry' && this.pendingStripPosition !== this.pageNumber));
      this.emitLocation(context.operation, layoutOnly ? 'layout' : undefined);
      this.emitView();
      return this.ack(context.operation, true, { location: this.location(), position: this.positionReport() });
    } catch (reason) {
      if (this.returnView) {
        this.returnView = undefined;
        this.preferences = previousSettings;
        this.applySurface();
      }
      if (isAbortError(reason) || reason instanceof StaleReaderOperationError || this.isRenderingCancelled(reason)) {
        return this.failOperation(context, 'operation-cancelled');
      }
      if (this.terminalFailure) {
        return this.failOperation(context, this.pdfErrorCode(this.terminalFailure));
      }
      this.status = 'error';
      this.error = this.pdfErrorMessage(reason);
      this.emitView();
      this.emit({
        type: 'error',
        error: { code: 'PDF_RENDER_FAILED', message: this.error, recoverable: true }
      }, context.operation);
      return this.failOperation(context, this.error);
    }
  }

  async applyPreferences(preferences: ReaderPreferences, context: ReaderAdapterOperationContext): Promise<ReaderCommandAck> {
    try {
      this.beginOperation(context);
    } catch {
      return this.failOperation(context, 'stale-session');
    }
    const previous = this.preferences?.pdf;
    const previousFlow = this.manualFlow;
    const { pdf } = preferences;
    this.manualFlow = context.manualPreferences?.pdf.flow ?? pdf.flow;
    const cropChanged = pdf.rotation !== previous?.rotation || pdf.cropMargins !== previous?.cropMargins
      || (pdf.cropMargins === 'manual' && (pdf.cropLeft !== previous.cropLeft || pdf.cropTop !== previous.cropTop
        || pdf.cropRight !== previous.cropRight || pdf.cropBottom !== previous.cropBottom));
    const paper = paperOf(preferences);
    const needsRedraw = cropChanged || pdf.flow !== previous?.flow || !this.preferences || paper !== paperOf(this.preferences)
      || (paper !== 'original' && pdf.preserveColors !== previous?.preserveColors)
      || pdf.pageWidth !== previous?.pageWidth
      || pdf.fit !== previous?.fit || pdf.zoom !== previous?.zoom;
    if (this.strip && (this.preview || pdf.flow !== previous?.flow)) this.readStripPosition();
    this.preferences = preferences;
    this.applySurface();
    if (this.document && needsRedraw) {
      try {
        await this.queueRender(this.currentGeneration(), context.signal, true);
        this.emitLocation(context.operation, 'layout');
      } catch (error) {
        this.cancelZoom();
        if (previous && this.preferences === preferences) {
          this.preferences = { ...preferences, pdf: previous };
          this.manualFlow = previousFlow;
          this.applySurface();
        }
        throw error;
      }
    }
    this.saveView();
    this.emitView();
    return this.ack(context.operation, true, { location: this.location() });
  }

  async dispose() {
    if (!this.markDisposed()) return;
    this.container.ownerDocument?.defaultView?.removeEventListener('pagehide', this.saveView);
    const metrics = this.rangeSource?.metrics();
    if (metrics) emitReaderDebug('info', 'reader_pdf_range_session', { ...metrics });
    await this.cleanupEngine();
    this.container.ownerDocument?.removeEventListener?.('selectionchange', this.selectionChanged);
    this.container.removeEventListener('pointerdown', this.startPress);
    this.container.removeEventListener('pointermove', this.movePress);
    this.container.removeEventListener('pointerup', this.finishPress);
    this.container.removeEventListener('pointercancel', this.cancelPress);
    this.container.removeEventListener('touchend', this.consumeNoteTouch);
    this.container.removeEventListener('click', this.activateNote);
    this.container.removeEventListener('scroll', this.handleScroll);
    this.container.removeEventListener('touchstart', this.beginPinch);
    this.container.removeEventListener('touchmove', this.movePinch);
    this.container.removeEventListener('touchend', this.finishPinch);
    this.container.removeEventListener('touchcancel', this.cancelZoom);
    this.viewListeners.clear();
  }

  private isVisible(entry: RenderedPdfPage) {
    return this.strip ? this.continuousSlots.get(entry.number)?.firstElementChild === entry.wrapper
      : this.container.firstElementChild === entry.wrapper;
  }

  private focusAt(entry: RenderedPdfPage, point: PdfPoint): PdfPoint {
    const ratio = entry.zoom / entry.settings.zoom;
    const { scrollLeft, scrollTop, clientWidth, clientHeight } = this.container;
    if (this.strip) {
      return {
        x: pdfFocusAt(scrollLeft, point.x, entry.width * ratio, this.stripWidth),
        y: pdfFocusAt(scrollTop - this.strip.top(entry.number), point.y, entry.height * ratio, 0)
      };
    }
    return {
      x: pdfFocusAt(scrollLeft, point.x, entry.width * ratio, clientWidth),
      y: pdfFocusAt(scrollTop, point.y, entry.height * ratio, clientHeight)
    };
  }

  private centerOf(entry: RenderedPdfPage) {
    const { clientWidth, clientHeight, scrollLeft, scrollTop } = this.container;
    const placed = entry.placement;
    const actual = this.focusAt(entry, { x: clientWidth / 2, y: clientHeight / 2 });
    if (!placed || this.preview) return actual;
    // The browser may clamp scroll offsets before ResizeObserver runs. Keep the last user
    // focus on an axis which is temporarily centered, including during the return rotation.
    if (clientWidth !== placed.width || clientHeight !== placed.height) return placed.center;
    return {
      x: scrollLeft === placed.left ? placed.center.x : actual.x,
      y: scrollTop === placed.top ? placed.center.y : actual.y
    };
  }

  private rememberPlacement(entry: RenderedPdfPage, center?: PdfPoint) {
    const { clientWidth: width, clientHeight: height, scrollLeft: left, scrollTop: top } = this.container;
    entry.placement = { width, height, left, top, center: center ?? this.centerOf(entry) };
  }

  private positionAt(entry: RenderedPdfPage, focus: PdfPoint, point?: PdfPoint) {
    const { clientWidth, clientHeight } = this.container;
    const ratio = entry.zoom / entry.settings.zoom;
    const x = point?.x ?? clientWidth / 2;
    const y = point?.y ?? clientHeight / 2;
    if (this.strip) {
      const column = (focus.x - 0.5) * entry.width * ratio + clientWidth / 2 - x;
      const top = this.strip.top(entry.number) + focus.y * entry.height * ratio - y;
      this.placeStripColumn(column);
      this.container.scrollTop = Math.max(0, Math.min(this.strip.maxScroll, top));
      this.rememberStripScroll(column);
      return;
    }
    this.container.scrollLeft = pdfScrollFor(focus.x, x, entry.width * ratio, clientWidth);
    this.container.scrollTop = pdfScrollFor(focus.y, y, entry.height * ratio, clientHeight);
  }

  private storedPdf(settings: ReaderPreferences['pdf']) {
    return this.manualFlow && settings.flow !== this.manualFlow ? { ...settings, flow: this.manualFlow } : settings;
  }

  capturePdfView(): PdfView | null {
    const entry = this.renderedPages.get(this.pageNumber);
    if (!entry || !this.preferences || this.preview || this.status !== 'ready' || !this.isVisible(entry)) return null;
    return {
      page: this.pageNumber, settings: this.storedPdf(this.preferences.pdf), center: this.centerOf(entry),
      previous: entry.zoom !== 1 ? { fit: entry.settings.fit, zoom: entry.zoom } : this.previousMagnification
    };
  }

  private readonly saveView = () => {
    clearTimeout(this.viewTimer);
    this.viewTimer = undefined;
    const revision = this.rangeSource?.assetRevision;
    const view = this.capturePdfView();
    if (!view || !revision) return;
    this.previousMagnification = view.previous;
    this.viewStorage?.save(revision, view);
  };

  private layoutCenter(entry: RenderedPdfPage, previous?: RenderedPdfPage | null) {
    if (this.returnView) {
      const { center, page, settings } = this.returnView;
      return pdfFocusAfterLayout(center, pdfCropBox(settings, this.cropBoxes.get(page) ?? null),
        entry.cropBox, entry.settings.rotation - settings.rotation);
    }
    if (this.restoredCenter) return this.restoredCenter;
    if (previous && this.isVisible(previous)) {
      return pdfFocusAfterLayout(this.centerOf(previous), previous.cropBox, entry.cropBox,
        entry.settings.rotation - previous.settings.rotation);
    }
  }

  private touchPoint(x: number, y: number): PdfPoint {
    const bounds = this.container.getBoundingClientRect();
    return { x: x - bounds.left, y: y - bounds.top };
  }

  private startZoom(point: PdfPoint, distance: number) {
    const page = this.strip?.pageAt(this.container.scrollTop + point.y) ?? this.pageNumber;
    const entry = this.renderedPages.get(page);
    if (!entry || this.preview || this.status !== 'ready' || !this.onPdfViewChange) return;
    this.clearDetail();
    this.continuousRenderController?.abort();
    const start = { x: this.container.scrollLeft, y: this.container.scrollTop };
    this.preview = { entry, start, focus: this.focusAt(entry, point), distance };
  }

  private drawZoom(entry: RenderedPdfPage, zoom: number) {
    const ratio = zoom / entry.settings.zoom;
    for (const page of this.strip ? this.renderedPages.values() : [entry]) {
      page.zoom = page.settings.zoom * ratio;
      page.wrapper.style.setProperty('--pdf-preview', String(ratio));
      page.wrapper.style.width = page.width * ratio + 'px';
      page.wrapper.style.height = page.height * ratio + 'px';
      this.strip?.setHeight(page.number, page.height * ratio);
    }
    this.layoutStrip();
  }

  private readonly beginPinch = (event: TouchEvent) => {
    if (event.touches.length !== 2) return;
    const [a, b] = [event.touches[0], event.touches[1]];
    this.startZoom(this.touchPoint((a.clientX + b.clientX) / 2, (a.clientY + b.clientY) / 2),
      Math.hypot(b.clientX - a.clientX, b.clientY - a.clientY));
    if (this.preview && event.cancelable) event.preventDefault();
  };

  private readonly movePinch = (event: TouchEvent) => {
    if (!this.preview || event.touches.length !== 2) return;
    if (event.cancelable) event.preventDefault();
    const { entry, focus, distance } = this.preview;
    const [a, b] = [event.touches[0], event.touches[1]];
    const next = Math.hypot(b.clientX - a.clientX, b.clientY - a.clientY);
    this.drawZoom(entry, readerPinchZoom(entry.settings.zoom, distance, next, 5));
    this.positionAt(entry, focus, this.touchPoint((a.clientX + b.clientX) / 2, (a.clientY + b.clientY) / 2));
  };

  private readonly finishPinch = (event: TouchEvent) => {
    if (event.touches.length < 2) this.commitZoom();
  };

  private readonly cancelZoom = () => {
    if (!this.preview) return;
    const { entry, start } = this.preview;
    this.preview = undefined;
    this.drawZoom(entry, entry.settings.zoom);
    this.container.scrollLeft = start.x;
    this.container.scrollTop = start.y;
    if (this.strip) this.rememberStripScroll(start.x - (this.stripWidth - this.container.clientWidth) / 2);
    this.scheduleDetail();
  };

  private commitZoom() {
    if (!this.preview) return;
    const { entry } = this.preview;
    const zoom = Number(entry.zoom.toFixed(2));
    if (zoom === entry.settings.zoom) {
      this.preview = undefined;
      this.drawZoom(entry, zoom);
      if (this.strip) {
        const oldPage = this.pageNumber;
        const oldProgression = this.pageProgression;
        this.readStripPosition();
        if (oldPage !== this.pageNumber || oldProgression !== this.pageProgression) {
          this.emitLocation(this.currentOperation(), 'scroll');
          this.emitView();
        }
        this.refreshStrip();
      }
      this.scheduleDetail();
      this.saveView();
      return;
    }
    // The settings owner serializes the final PDF.js redraw. Until it commits,
    // retain the transformed bitmap and its matching selectable text layer.
    this.onPdfViewChange?.({ ...this.storedPdf(this.preferences!.pdf), zoom });
  }

  zoomAt(x: number, y: number) {
    if (this.preview) return;
    const point = this.touchPoint(x, y);
    this.startZoom(point, 0);
    this.toggleZoom(point);
  }

  private toggleZoom(point: PdfPoint) {
    if (!this.preview) return;
    const { entry, focus } = this.preview;
    const containerWidth = effectiveReaderPageWidth(entry.settings.pageWidth, this.container.clientWidth);
    const containerHeight = this.container.clientHeight;
    const target = pdfDoubleTapTarget(this.previousMagnification, entry.width, entry.height, containerWidth, containerHeight);
    if (target.fit === 'width' && target.zoom === 1) {
      this.previousMagnification = { fit: entry.settings.fit, zoom: entry.settings.zoom };
    }
    // During the preview, scale the existing crop. Its old fit can differ from the target fit.
    const scale = pdfPageScale({ pageWidth: entry.width, pageHeight: entry.height, containerWidth, containerHeight, ...target });
    this.drawZoom(entry, entry.settings.zoom * scale);
    this.positionAt(entry, focus, point);
    this.onPdfViewChange?.({ ...this.storedPdf(this.preferences!.pdf), ...target });
  }

  private clearDetail() {
    clearTimeout(this.detailTimer);
    this.detailTimer = undefined;
    const previous = this.detail;
    this.detail = undefined;
    if (!previous) return;
    previous.task.cancel();
    if (previous.fallback) previous.canvas.replaceWith(previous.fallback);
    else previous.canvas.remove();
  }

  private scheduleDetail() {
    clearTimeout(this.detailTimer);
    const entry = this.renderedPages.get(this.pageNumber);
    if (!entry?.detail || this.preview || this.detail?.fallback === entry.bitmap) return;
    this.detailTimer = setTimeout(() => this.paintDetail(entry), 100);
  }

  private paintDetail(entry: RenderedPdfPage) {
    const pdfjs = this.pdfjs;
    if (!entry.detail || !pdfjs || !this.isVisible(entry) || this.preview || this.documentFailure) return;
    this.clearDetail();
    const { budget, cropX, cropY, viewport } = entry.detail;
    const left = this.strip ? (this.stripWidth - entry.width) / 2 : 0;
    const top = this.strip?.top(entry.number) ?? 0;
    const x = Math.max(0, Math.min(this.container.scrollLeft - left, entry.width - budget.cssWidth));
    const y = Math.max(0, Math.min(this.container.scrollTop - top, entry.height - budget.cssHeight));
    const canvas = documentOwner(this.container).createElement('canvas');
    canvas.width = budget.pixelWidth;
    canvas.height = budget.pixelHeight;
    canvas.setAttribute('aria-hidden', 'true');
    Object.assign(canvas.style, {
      position: 'absolute', pointerEvents: 'none', left: x + 'px', top: y + 'px',
      width: budget.cssWidth + 'px', height: budget.cssHeight + 'px'
    });
    const scale = budget.outputScale;
    // Keep one bounded detail surface. Swap a full-page render atomically, overlay only partial views.
    try {
      const task = entry.page.render({
        canvas, viewport, annotationMode: pdfjs.AnnotationMode.DISABLE, background: '#ffffff',
        transform: [scale, 0, 0, scale, -(cropX + x) * scale, -(cropY + y) * scale]
      });
      this.detail = { task, canvas };
      void this.inWorker(task.promise).then(() => {
        if (this.detail?.task === task && this.isVisible(entry)) {
          tintPdfCanvas(canvas, entry.paper, entry.settings.preserveColors);
          if (this.strip && budget.cssWidth === entry.width && budget.cssHeight === entry.height) {
            canvas.removeAttribute('aria-hidden');
            canvas.setAttribute('aria-label', entry.bitmap.getAttribute('aria-label')!);
            entry.bitmap.replaceWith(canvas);
            this.detail.fallback = entry.bitmap;
          } else {
            entry.wrapper.insertBefore(canvas, entry.textLayer ? entry.wrapper.lastElementChild : null);
          }
        }
      }).catch((reason) => {
        if (this.detail?.task !== task) return;
        this.detail = undefined;
        emitReaderDebug('warning', 'PDF_DETAIL_RENDER_FAILED', { reason: errorMessage(reason, 'PDF_RENDER_FAILED') });
      });
    } catch (reason) {
      emitReaderDebug('warning', 'PDF_DETAIL_RENDER_FAILED', { reason: errorMessage(reason, 'PDF_RENDER_FAILED') });
    }
  }

  private async activateReadingWindow(generation: number, epoch: number, signal: AbortSignal) {
    if (this.terminalFailure) throw this.terminalFailure;
    if (this.documentFailure) return;
    const index = this.pageNumber - 1;
    await this.rangeSource?.activateUnit(index, this.preferences?.pdf.flow);
    this.assertRenderActive(generation, epoch, signal);
    if (this.document) await this.inWorker(this.document.setReadingWindow(index));
    this.assertRenderActive(generation, epoch, signal);
  }

  private async renderCurrentAndNeighbor(generation: number, signal: AbortSignal, force = false) {
    this.assertActive(generation, signal);
    const epoch = ++this.renderEpoch;
    this.cancelPendingRenders();
    await this.activateReadingWindow(generation, epoch, signal);
    const neighbor = this.neighborPage();
    // Keep the committed canvas visible while a cold page is fetched and drawn.
    for (const [page, entry] of this.renderedPages) {
      if (entry.wrapper !== this.container.firstElementChild && page !== this.pageNumber
        && (force || page !== neighbor)) this.releasePage(page);
    }
    const current = await this.renderPage(this.pageNumber, generation, epoch, signal, force);
    try {
      this.assertRenderActive(generation, epoch, signal);
    } catch (reason) {
      this.discardCandidate(current);
      throw reason;
    }
    const center = this.layoutCenter(current.entry, current.previous);
    this.preview = undefined;
    this.restoredCenter = undefined;
    this.clearDetail();
    this.clearStrip();
    this.container.replaceChildren(current.entry.wrapper);
    if (center) this.positionAt(current.entry, center);
    this.rememberPlacement(current.entry, center);
    this.commitPage(this.pageNumber, current);
    this.scheduleDetail();
    for (const page of this.renderedPages.keys()) {
      if (page !== this.pageNumber && (force || page !== neighbor)) this.releasePage(page);
    }
    if (neighbor) {
      void this.renderPage(neighbor, generation, epoch, signal, force)
        .then((candidate) => {
          try {
            this.assertRenderActive(generation, epoch, signal);
          } catch (reason) {
            this.discardCandidate(candidate);
            throw reason;
          }
          this.commitPage(neighbor, candidate);
        })
        .catch((reason) => {
          if (epoch === this.renderEpoch && !this.isRenderingCancelled(reason) && !isAbortError(reason) && !(reason instanceof StaleReaderOperationError)) {
            this.releasePage(neighbor);
          }
        });
    }
  }

  private clearStrip() {
    this.continuousSlots.clear();
    this.strip = undefined;
    this.stripRoot = undefined;
    this.stripScroll = undefined;
    this.stripWidth = 0;
    this.autoRemainder = 0;
  }

  private layoutStrip() {
    const strip = this.strip;
    const root = this.stripRoot;
    if (!strip || !root) return;
    this.stripWidth = Math.max(this.container.clientWidth,
      ...Array.from(this.renderedPages.values(), (entry) => entry.width * entry.zoom / entry.settings.zoom));
    root.style.width = this.stripWidth + 'px';
    root.style.height = strip.total + 'px';
    for (const [page, slot] of this.continuousSlots) {
      slot.style.top = strip.top(page) + 'px';
      slot.style.height = strip.height(page) + 'px';
    }
  }

  private updateStripSlots(scrollTop = this.container.scrollTop) {
    const strip = this.strip!;
    const root = this.stripRoot!;
    const pages = strip.pages(this.pageNumber, scrollTop);
    for (const [page, slot] of this.continuousSlots) {
      if (pages.includes(page)) continue;
      slot.remove();
      this.continuousSlots.delete(page);
      this.releasePage(page);
    }
    for (const page of [...pages].sort((a, b) => a - b)) {
      let slot = this.continuousSlots.get(page);
      if (!slot) {
        slot = documentOwner(this.container).createElement('section');
        slot.dataset.pdfContinuousSlot = String(page);
        Object.assign(slot.style, { position: 'absolute', width: '100%', overflow: 'hidden' });
        this.continuousSlots.set(page, slot);
        const next = pages.filter((value) => value > page && this.continuousSlots.has(value));
        root.insertBefore(slot, this.continuousSlots.get(Math.min(...next)) ?? null);
      }
      const entry = this.renderedPages.get(page);
      if (entry) {
        delete slot.dataset.pdfFailure;
        if (slot.firstElementChild !== entry.wrapper) slot.replaceChildren(entry.wrapper);
      } else if (this.continuousFailures.has(page)) {
        this.renderContinuousFailure(slot, page);
      }
    }
    this.layoutStrip();
    return pages;
  }

  private async stripCandidate(page: number, generation: number, epoch: number, signal: AbortSignal, force: boolean) {
    if (this.continuousFailures.has(page)) return null;
    try {
      const candidate = await this.renderPage(page, generation, epoch, signal, force);
      try { this.assertRenderActive(generation, epoch, signal); }
      catch (reason) { this.discardCandidate(candidate); throw reason; }
      return candidate;
    } catch (reason) {
      this.assertRenderActive(generation, epoch, signal);
      if (!this.documentFailure && (this.isRenderingCancelled(reason) || isAbortError(reason) || reason instanceof StaleReaderOperationError)) throw reason;
      // Page-local failures stay in the strip until the user explicitly retries them.
      emitReaderDebug('warning', 'PDF_STRIP_PAGE_FAILED', { page, reason: errorMessage(reason, 'PDF_RENDER_FAILED') });
      this.continuousFailures.add(page);
      return null;
    }
  }

  private async renderContinuousWindow(generation: number, signal: AbortSignal, force = false, seek = false) {
    this.assertActive(generation, signal);
    const epoch = ++this.renderEpoch;
    this.cancelPendingRenders();
    const page = this.pageNumber;
    this.clearDetail();
    await this.activateReadingWindow(generation, epoch, signal);
    const current = await this.stripCandidate(page, generation, epoch, signal, force);
    try { this.assertRenderActive(generation, epoch, signal); }
    catch (reason) { if (current) this.discardCandidate(current); throw reason; }

    const { clientWidth, clientHeight, scrollLeft, scrollTop } = this.container;
    const prior = this.strip;
    const priorColumn = prior && this.stripColumn();
    const reset = !prior || force;
    const relative = prior && !seek ? (scrollTop + clientHeight / 2 - prior.top(page)) / prior.height(page) : null;
    const entry = current?.entry;
    const center = entry && this.layoutCenter(entry, reset && !seek ? current?.previous : null);
    this.preview = undefined;
    this.restoredCenter = undefined;
    if (reset) {
      for (const number of this.renderedPages.keys()) {
        if (number !== page || !current) this.releasePage(number);
      }
      this.clearStrip();
      this.strip = new PdfStripLayout(this.pageCount, clientHeight, entry?.height ?? Math.max(1, clientHeight), page);
      this.stripRoot = documentOwner(this.container).createElement('div');
      Object.assign(this.stripRoot.style, { position: 'relative', overflowAnchor: 'none', flex: 'none' });
      this.container.replaceChildren(this.stripRoot);
    }
    const strip = this.strip!;
    strip.recenter(page);
    if (current) {
      this.commitPage(page, current);
      strip.setHeight(page, current.entry.height);
    }
    // Compute the destination first so the previous window's wider neighbors
    // no longer contribute to the width when positioning the reading column.
    const ratio = center?.y ?? relative ?? (this.pageProgression > 0 ? this.pageProgression
      : Math.min(0.5, clientHeight / (2 * strip.height(page))));
    const top = Math.max(0, Math.min(strip.maxScroll, strip.top(page) + ratio * strip.height(page) - clientHeight / 2));
    this.updateStripSlots(top);
    const column = center && entry ? (center.x - 0.5) * entry.width
      : priorColumn ?? scrollLeft - (this.stripWidth - clientWidth) / 2;
    this.container.scrollTop = top;
    this.placeStripColumn(column);
    this.rememberStripScroll(column);
    if (entry) this.rememberPlacement(entry, center);
    this.scheduleDetail();

    // The visible page is committed before any adjacent page can delay it.
    void this.fillStrip(generation, epoch, signal).catch((reason) => {
      if (this.isActive(generation, signal) && epoch === this.renderEpoch
        && !this.isRenderingCancelled(reason) && !isAbortError(reason) && !(reason instanceof StaleReaderOperationError)) {
        emitReaderDebug('warning', 'PDF_STRIP_RENDER_FAILED', { reason: errorMessage(reason, 'PDF_RENDER_FAILED') });
      }
    });
  }

  private async fillStrip(generation: number, epoch: number, signal: AbortSignal) {
    const strip = this.strip!;
    while (this.isActive(generation, signal) && epoch === this.renderEpoch && !this.preview && !this.documentFailure) {
      const next = strip.pages(this.pageNumber, this.container.scrollTop)
        .find((page) => !this.renderedPages.has(page) && !this.continuousFailures.has(page));
      if (!next) return;
      const candidate = await this.stripCandidate(next, generation, epoch, signal, false);
      if (this.preview || !this.isActive(generation, signal) || epoch !== this.renderEpoch) {
        if (candidate) this.discardCandidate(candidate);
        return;
      }
      // Capture at commit time. A drag can move the viewport during PDF.js rendering.
      const active = this.renderedPages.get(this.pageNumber);
      const oldOffset = strip.top(this.pageNumber) - this.container.scrollTop;
      const oldLeft = this.container.scrollLeft;
      const oldWidth = this.stripWidth;
      const column = this.stripColumn();
      const center = active && this.centerOf(active);
      const moving = this.stripScroll?.top !== this.container.scrollTop || this.stripScroll.left !== oldLeft;
      if (candidate) {
        this.commitPage(next, candidate);
        strip.setHeight(next, candidate.entry.height);
      }
      this.updateStripSlots();
      this.container.scrollTop = Math.max(0, Math.min(strip.maxScroll, strip.top(this.pageNumber) - oldOffset));
      if (oldWidth !== this.stripWidth) {
        this.placeStripColumn(column);
        this.scheduleDetail();
      }
      if (active) this.rememberPlacement(active, center);
      if (!moving) this.rememberStripScroll(column);
    }
  }

  private renderContinuousFailure(slot: HTMLElement, page: number) {
    if (slot.dataset.pdfFailure) return;
    slot.dataset.pdfFailure = 'true';
    const document = documentOwner(this.container);
    const locale = normalizeLocale(document.documentElement?.lang);
    const failure = document.createElement('div');
    failure.dataset.readerControl = 'true';
    failure.setAttribute('role', 'alert');
    failure.className = 'flex h-full flex-col items-center justify-center gap-3 p-3 text-sm';
    const message = document.createElement('p');
    message.textContent = translateMessage(locale, 'PDF 页面加载失败');
    const retry = document.createElement('button');
    retry.type = 'button';
    retry.className = 'shuku-reader-accent-solid min-h-11 rounded-xl px-4';
    retry.textContent = translateMessage(locale, '重试本页');
    retry.addEventListener('click', () => {
      if (this.continuousSlots.get(page) !== slot || !this.continuousFailures.has(page) || retry.disabled) return;
      retry.disabled = true;
      delete slot.dataset.pdfFailure;
      this.refreshStrip(page);
    });
    failure.append(message, retry);
    slot.replaceChildren(failure);
  }

  private queueRender(generation: number, signal: AbortSignal, force = false, seek = false) {
    const run = async () => {
      this.assertActive(generation, signal);
      this.continuousRenderController?.abort();
      const abortRender = () => this.cancelRenders();
      signal.addEventListener('abort', abortRender, { once: true });
      try {
        if (this.preferences?.pdf.flow === 'continuous') await this.renderContinuousWindow(generation, signal, force, seek);
        else await this.renderCurrentAndNeighbor(generation, signal, force);
      } finally {
        signal.removeEventListener('abort', abortRender);
      }
    };
    const task = this.renderTail.catch(() => undefined).then(run);
    this.renderTail = task.catch(() => undefined);
    return task;
  }

  private async renderPage(
    pageNumber: number,
    generation: number,
    epoch: number,
    signal: AbortSignal,
    force = false
  ): Promise<PdfPageCandidate> {
    const cached = this.renderedPages.get(pageNumber);
    if (cached?.settled && !force) {
      return { entry: cached, previous: null, fresh: false };
    }
    if (this.documentFailure) throw this.documentFailure;
    const document = this.document;
    const pdfjs = this.pdfjs;
    const preferences = this.preferences;
    if (!document || !pdfjs || !preferences) throw new Error('PDF is not ready');
    let page: PDFPageProxy;
    try {
      page = await this.inWorker(document.getPage(pageNumber));
    } catch (cause) {
      if (cause instanceof PdfRangeError) throw cause;
      throw new PdfAdapterFailure('PDF_PAGE_LOAD_FAILED', 'PDF 页面加载失败', { cause });
    }
    this.assertRenderActive(generation, epoch, signal);
    const rotation = resolvedPdfPageRotation(page.rotate, preferences.pdf.rotation);
    const baseViewport = page.getViewport({ scale: 1, rotation });
    this.assertPageGeometry(baseViewport);
    const detected = preferences.pdf.cropMargins === 'auto'
      ? await this.resolveCropBox(pageNumber, page, generation, epoch, signal)
      : null;
    this.assertRenderActive(generation, epoch, signal);
    const cropBox = pdfCropBox(preferences.pdf, detected);
    const widthRatio = cropBox.right - cropBox.left;
    const heightRatio = cropBox.bottom - cropBox.top;
    const visibleContainerWidth = Math.max(1, this.container.clientWidth || window.innerWidth || baseViewport.width);
    const containerWidth = effectiveReaderPageWidth(preferences.pdf.pageWidth, visibleContainerWidth);
    const containerHeight = Math.max(1, this.container.clientHeight || window.innerHeight || baseViewport.height);
    const scale = pdfPageScale({
      pageWidth: baseViewport.width * widthRatio,
      pageHeight: baseViewport.height * heightRatio,
      containerWidth,
      containerHeight,
      fit: preferences.pdf.fit,
      zoom: preferences.pdf.zoom
    });
    const viewport = page.getViewport({ scale, rotation });
    this.assertPageGeometry(viewport);
    // Remove floating-point noise before the canvas budget floors device pixels.
    const width = Number((viewport.width * widthRatio).toFixed(6));
    const height = Number((viewport.height * heightRatio).toFixed(6));
    const offsetX = viewport.width * cropBox.left;
    const offsetY = viewport.height * cropBox.top;
    const { page: budget, detail } = pdfPageBudget({
      cssWidth: width,
      cssHeight: height,
      devicePixelRatio: window.devicePixelRatio || 1
    }, this.container.clientWidth, this.container.clientHeight, preferences.pdf.flow === 'continuous');
    const wrapper = documentOwner(this.container).createElement('div');
    wrapper.className = 'shuku-pdf-page';
    wrapper.dataset.pageNumber = String(pageNumber);
    Object.assign(wrapper.style, {
      background: '#ffffff',
      height: `${height}px`,
      flex: 'none',
      margin: 'auto',
      position: 'relative',
      overflow: 'hidden',
      width: `${width}px`
    });
    const style = documentOwner(this.container).createElement('style');
    style.textContent = pdfTextLayerStyles;
    const canvas = documentOwner(this.container).createElement('canvas');
    canvas.width = budget.pixelWidth;
    canvas.height = budget.pixelHeight;
    canvas.style.display = 'block';
    canvas.style.height = height + 'px';
    canvas.style.width = width + 'px';
    const locale = normalizeLocale(documentOwner(this.container).documentElement?.lang);
    const number = pageNumber.toLocaleString(locale);
    canvas.setAttribute('aria-label', translateMessage(locale, 'PDF 第 {value0} 页', { value0: number }));
    const textLayerElement = documentOwner(this.container).createElement('div');
    textLayerElement.className = 'textLayer';
    textLayerElement.setAttribute('aria-label', translateMessage(locale, 'PDF 第 {value0} 页文本', { value0: number }));
    textLayerElement.style.setProperty('--total-scale-factor', String(scale * (page.userUnit || 1)));
    // PDF.js lays text out in unrotated page coordinates.
    const tx = (rotation === 90 || rotation === 180 ? viewport.width : 0) - offsetX;
    const ty = (rotation === 180 || rotation === 270 ? viewport.height : 0) - offsetY;
    textLayerElement.style.transform = 'translate(' + tx + 'px, ' + ty + 'px) rotate(' + rotation + 'deg)';
    wrapper.append(style, canvas, textLayerElement);

    const renderTask = page.render({
      canvas,
      viewport,
      transform: [budget.outputScale, 0, 0, budget.outputScale, -offsetX * budget.outputScale, -offsetY * budget.outputScale],
      annotationMode: pdfjs.AnnotationMode.DISABLE,
      background: '#ffffff'
    });
    const entry: RenderedPdfPage = {
      number: pageNumber, page, wrapper, bitmap: canvas, renderTask, textLayer: null, settled: false, settings: preferences.pdf,
      width, height, cropBox, paper: paperOf(preferences), zoom: preferences.pdf.zoom,
      detail: detail && { budget: detail, cropX: offsetX, cropY: offsetY, viewport }
    };
    this.pendingPages.add(entry);
    try {
      await this.inWorker(renderTask.promise);
      this.assertRenderActive(generation, epoch, signal);
      tintPdfCanvas(canvas, entry.paper, preferences.pdf.preserveColors);
      try {
        entry.textLayer = new pdfjs.TextLayer({
          textContentSource: page.streamTextContent({ includeMarkedContent: true }),
          container: textLayerElement,
          viewport
        });
        await this.inWorker(entry.textLayer.render());
        this.assertRenderActive(generation, epoch, signal);
      } catch (reason) {
        if (this.documentFailure) throw this.documentFailure;
        if (reason instanceof PdfRangeError || isAbortError(reason) || reason instanceof StaleReaderOperationError || this.isRenderingCancelled(reason)) throw reason;
        // A malformed text stream should not hide an otherwise renderable page.
        entry.textLayer?.cancel();
        textLayerElement.remove();
        entry.textLayer = null;
      }
      entry.settled = true;
      this.pendingPages.delete(entry);
      return { entry, previous: cached ?? null, fresh: true };
    } catch (reason) {
      this.pendingPages.delete(entry);
      this.releaseEntry(entry);
      if (isAbortError(reason) || reason instanceof StaleReaderOperationError || this.isRenderingCancelled(reason)
        || reason instanceof PdfRangeError || reason instanceof PdfAdapterFailure) throw reason;
      throw new PdfAdapterFailure(
        reason instanceof RangeError ? 'OUT_OF_MEMORY_RISK' : 'PDF_RENDER_FAILED',
        reason instanceof RangeError ? 'PDF 页面尺寸过大，无法安全渲染' : 'PDF 页面渲染失败',
        { cause: reason }
      );
    }
  }

  private async resolveCropBox(
    pageNumber: number,
    page: PDFPageProxy,
    generation: number,
    epoch: number,
    signal: AbortSignal
  ): Promise<PdfCropBox | null> {
    if (this.cropBoxes.has(pageNumber)) return this.cropBoxes.get(pageNumber) ?? null;
    const pdfjs = this.pdfjs;
    if (!pdfjs) return null;
    const rotation = resolvedPdfPageRotation(page.rotate, 0);
    const native = page.getViewport({ scale: 1, rotation });
    const scale = READER_PDF_CROP.sampleLongEdge / Math.max(native.width, native.height);
    const viewport = page.getViewport({ scale, rotation });
    const canvas = documentOwner(this.container).createElement('canvas');
    canvas.width = Math.max(1, Math.round(viewport.width));
    canvas.height = Math.max(1, Math.round(viewport.height));
    const context = canvas.getContext('2d', { willReadFrequently: true });
    if (!context) return null;
    const task = page.render({ canvas, viewport, annotationMode: pdfjs.AnnotationMode.DISABLE, background: '#ffffff' });
    this.pendingCropTasks.add(task);
    const cancel = () => task.cancel();
    signal.addEventListener('abort', cancel, { once: true });
    try {
      await this.inWorker(task.promise);
      this.assertRenderActive(generation, epoch, signal);
      const pixels = context.getImageData(0, 0, canvas.width, canvas.height).data;
      const crop = detectPdfCropBox(pixels, canvas.width, canvas.height);
      this.cropBoxes.set(pageNumber, crop);
      return crop;
    } catch (reason) {
      if (this.documentFailure) throw this.documentFailure;
      if (reason instanceof PdfRangeError || reason instanceof ReaderSafetyPolicyError
        || this.isRenderingCancelled(reason) || isAbortError(reason) || reason instanceof StaleReaderOperationError) throw reason;
      this.cropBoxes.set(pageNumber, null);
      return null;
    } finally {
      this.pendingCropTasks.delete(task);
      signal.removeEventListener('abort', cancel);
      canvas.remove();
    }
  }

  private installResizeObserver(generation: number) {
    if (typeof ResizeObserver === 'undefined') return;
    this.resizeObserver?.disconnect();
    this.observedViewportSize = this.viewportSize();
    this.resizeObserver = new ResizeObserver((entries) => {
      const entry = entries[entries.length - 1];
      const nextSize = entry
        ? {
            width: Math.round(entry.contentRect.width),
            height: Math.round(entry.contentRect.height)
          }
        : this.viewportSize();
      if (
        this.observedViewportSize
        && nextSize.width === this.observedViewportSize.width
        && nextSize.height === this.observedViewportSize.height
      ) return;
      this.observedViewportSize = nextSize;
      if (this.resizeFrame !== null) cancelAnimationFrame(this.resizeFrame);
      this.resizeFrame = requestAnimationFrame(() => {
        this.resizeFrame = null;
        if (!this.isActive(generation) || !this.document) return;
        this.resizeController?.abort();
        const controller = new AbortController();
        this.resizeController = controller;
        void this.queueRender(generation, controller.signal, true).catch(() => undefined);
      });
    });
    this.resizeObserver.observe(this.container);
  }

  private viewportSize() {
    return {
      width: Math.round(this.container.clientWidth),
      height: Math.round(this.container.clientHeight)
    };
  }

  private commitPage(pageNumber: number, candidate: PdfPageCandidate) {
    if (!candidate.fresh) return;
    this.renderedPages.set(pageNumber, candidate.entry);
    this.marks.paint(candidate.entry);
    if (candidate.previous) this.releaseEntry(candidate.previous);
  }

  private discardCandidate(candidate: PdfPageCandidate) {
    if (candidate.fresh) this.releaseEntry(candidate.entry);
  }

  private emitLocation(operation = this.currentOperation(), cause?: 'layout' | 'scroll') {
    const percent = this.pageCount > 1 ? ((this.pageNumber - 1) / (this.pageCount - 1)) * 100 : 100;
    // Keep the shell's active page accurate, but never persist an empty or failed slot.
    const unloaded = this.strip && !this.renderedPages.has(this.pageNumber);
    // Only an actual navigation can owe a position. A later move supersedes it,
    // and rendering neighbors or reflowing the same page cannot consume it.
    if (cause !== 'layout' || this.pendingStripPosition !== this.pageNumber) {
      this.pendingStripPosition = unloaded && cause !== 'layout' ? this.pageNumber : undefined;
    }
    const eventCause = unloaded ? 'layout' : cause;
    this.emit({ type: 'location-changed', location: this.location(), percent, position: this.positionReport(), cause: eventCause }, operation);
    this.emit({ type: 'capabilities-changed', capabilities: this.getCapabilities() }, operation);
  }

  private location(): PdfLocation {
    return { kind: 'pdf', pageIndex: this.pageNumber - 1, pageProgression: this.pageProgression };
  }

  private positionReport(page = this.pageNumber, locator?: ReaderPositionReport['locator']): ReaderPositionReport {
    const percent = this.pageCount > 1 ? ((page - 1) / (this.pageCount - 1)) * 100 : 100;
    return {
      locator: locator ?? createStandardReaderLocator({
        href: 'document.pdf',
        type: 'application/pdf',
        position: this.pageNumber,
        progression: this.pageProgression,
        totalProgression: Math.max(0, Math.min(1, percent / 100))
      }),
      presentation: {
        displayPercent: Math.max(0, Math.min(100, percent)),
        totalProgression: Math.max(0, Math.min(1, percent / 100)),
        currentHref: typeof locator?.href === 'string' ? locator.href : 'document.pdf',
        chapter: null,
        page: { number: page, total: this.pageCount || null },
        playback: null
      }
    };
  }

  private progressionFromPosition(position: ReaderPositionReport | null | undefined): number | null {
    const locator = parseStandardReaderLocator(position?.locator);
    return locator ? standardLocatorProgression(locator) : null;
  }

  private neighborPage() {
    const requested = this.pageNumber + this.lastDirection;
    if (requested >= 1 && requested <= this.pageCount) return requested;
    const opposite = this.pageNumber - this.lastDirection;
    return opposite >= 1 && opposite <= this.pageCount ? opposite : null;
  }

  private assertRenderActive(generation: number, epoch: number, signal: AbortSignal) {
    this.assertActive(generation, signal);
    if (epoch !== this.renderEpoch) throw new StaleReaderOperationError();
    if (this.terminalFailure) throw this.terminalFailure;
  }

  private cancelRenders(incrementEpoch = true) {
    if (incrementEpoch) this.renderEpoch += 1;
    this.renderedPages.forEach((entry) => {
      entry.renderTask.cancel();
      entry.textLayer?.cancel();
    });
    this.cancelPendingRenders();
  }

  private cancelPendingRenders() {
    this.pendingPages.forEach((entry) => {
      entry.renderTask.cancel();
      entry.textLayer?.cancel();
    });
    this.pendingCropTasks.forEach((task) => task.cancel());
  }

  private releasePage(pageNumber: number) {
    const entry = this.renderedPages.get(pageNumber);
    if (!entry) return;
    this.renderedPages.delete(pageNumber);
    this.releaseEntry(entry);
  }

  private releaseEntry(entry: RenderedPdfPage) {
    entry.renderTask.cancel();
    entry.textLayer?.cancel();
    entry.page.cleanup();
    entry.wrapper.remove();
  }

  private releaseAllPages() {
    Array.from(this.renderedPages.keys()).forEach((page) => this.releasePage(page));
  }

  private isRenderingCancelled(reason: unknown) {
    return Boolean(this.pdfjs?.RenderingCancelledException && reason instanceof this.pdfjs.RenderingCancelledException);
  }

  private pdfErrorCode(reason: unknown) {
    if (reason instanceof Error && reason.message === LOCATION_RESTORE_FAILED) return LOCATION_RESTORE_FAILED;
    if (reason instanceof ReaderSafetyPolicyError) return reason.code;
    if (reason instanceof PdfRangeError || reason instanceof ReaderResourceError) return reason.code;
    if (reason instanceof PdfAdapterFailure) return reason.code;
    const pdfjs = this.pdfjs;
    if (pdfjs && reason instanceof pdfjs.InvalidPDFException) return 'PDF_INVALID';
    if (pdfjs && reason instanceof pdfjs.PasswordException) {
      return readerSafetyFailure(READER_SAFETY_RULE_IDS.COMMON_DRM_REJECTED).code;
    }
    if (pdfjs && reason instanceof pdfjs.ResponseException) return 'PUBLICATION_RESPONSE_INVALID';
    return 'READER_ENGINE_ERROR';
  }

  private pdfErrorMessage(reason: unknown) {
    const code = this.pdfErrorCode(reason);
    if (code === LOCATION_RESTORE_FAILED) return '保存的位置无法在当前文档中恢复';
    if (code === 'PDF_INVALID') return 'PDF 文件已损坏或格式无效';
    if (code === PDF_PAGE_POLICY_ERROR_CODE) return 'PDF 页数或页面尺寸超过安全策略限制';
    if (code === PDF_DRM_POLICY_ERROR_CODE) return '加密或密码保护的 PDF 暂不支持阅读';
    if (code === 'NETWORK_UNAVAILABLE') return 'PDF 网络请求失败';
    if (code === 'PDF_PAGE_LOAD_FAILED') return 'PDF 页面加载失败';
    if (code === 'PDF_RENDER_FAILED') return 'PDF 页面渲染失败';
    if (code === 'OUT_OF_MEMORY_RISK') return 'PDF 页面尺寸过大，无法安全渲染';
    if (reason instanceof PdfRangeError) return reason.message;
    return '阅读引擎失败，未提供详细原因。';
  }

  private viewModel(): PdfViewModel {
    return {
      status: this.status,
      pageNumber: this.pageNumber,
      pageCount: this.pageCount,
      zoom: this.preferences?.pdf.zoom ?? 1,
      fit: this.preferences?.pdf.fit ?? 'page',
      passwordReason: this.passwordReason,
      error: this.error
    };
  }

  private emitView() {
    const model = this.viewModel();
    this.viewListeners.forEach((listener) => listener(model));
  }

  private applySurface() {
    if (!this.preferences) return;
    Object.assign(this.container.style, {
      alignItems: '',
      background: readerThemeSurfaces[this.preferences.appearance.theme].background,
      display: this.preferences.pdf.flow === 'paged' ? 'flex' : 'block',
      flexDirection: 'column',
      height: '100%',
      justifyContent: '',
      overflowAnchor: 'none',
      overflowY: 'auto',
      overflowX: this.preferences.pdf.lockHorizontal ? 'hidden' : 'auto',
      overscrollBehaviorY: 'none',
      touchAction: !this.preferences.pdf.lockHorizontal && this.preferences.pdf.zoom > 1 ? 'pan-x pan-y' : 'pan-y',
      width: '100%'
    });
  }

  private async cleanupEngine() {
    if (this.viewTimer) this.saveView();
    this.preview = undefined;
    this.restoredCenter = undefined;
    this.renderEpoch += 1;
    if (this.scrollFrame !== null) cancelAnimationFrame(this.scrollFrame);
    this.scrollFrame = null;
    this.continuousRenderController?.abort();
    this.continuousRenderController = null;
    if (this.resizeFrame !== null) cancelAnimationFrame(this.resizeFrame);
    this.resizeFrame = null;
    this.resizeController?.abort();
    this.resizeController = null;
    this.resizeObserver?.disconnect();
    this.resizeObserver = null;
    this.observedViewportSize = null;
    this.clearDetail();
    this.cancelPendingRenders();
    this.releaseAllPages();
    const loadingTask = this.loadingTask;
    const owner = this.rangeWorker;
    const interrupted = owner?.source.pendingReads;
    this.loadingTask = null;
    this.rangeWorker = undefined;
    owner?.stop.abort();
    owner?.source.abort();
    this.document = null;
    this.pdfjs = null;
    this.passwordCallback = null;
    this.passwordReason = undefined;
    this.openContext = null;
    this.preferences = null;
    this.manualFlow = undefined;
    this.pageNumber = 1;
    this.pageProgression = 0;
    this.rangeSource?.abort();
    this.rangeSource = null;
    this.documentFailure = null;
    this.pageCount = 0;
    this.cropBoxes.clear();
    this.clearStrip();
    this.returnView = undefined;
    this.thumbnailTask?.cancel();
    this.thumbnailTask = undefined;
    this.thumbnailTail = Promise.resolve();
    this.continuousFailures.clear();
    this.textLifetime.abort();
    this.textLifetime = new AbortController();
    this.searchController?.abort();
    this.stopSpeech();
    this.marks.clear();
    clearTimeout(this.selectionTimer);
    this.cancelPress();
    this.pendingStripPosition = undefined;
    this.status = 'idle';
    this.error = undefined;
    try {
      if (!interrupted) await loadingTask?.destroy();
    } catch {
      // The worker may already be gone after an aborted network request.
    } finally {
      owner?.worker.destroy();
    }
    this.container.replaceChildren();
    delete this.container.dataset.readerEngine;
  }
}

function documentOwner(element: Element) {
  return element.ownerDocument ?? document;
}

export function createPdfAdapter(options: PdfAdapterOptions) {
  return new PdfReaderAdapter(options);
}
