import { comicPageUrl, portablePageType, type ComicRequest } from '../comic-request';
import type {
  ComicLocation,
  ReaderAdapter,
  ReaderAdapterOpenContext,
  ReaderAdapterOperationContext,
  ReaderCapabilities,
  ReaderCommand,
  ReaderCommandAck,
  ReaderPreferences,
  ReaderPositionReport
} from '@shuku/reader-core';
import { readerThemeSurfaces } from '../../reader-theme';
import { isReaderControlTarget, readerPinchZoom, readerSwipeIntent } from '../input-router';
import { PagedTrackController } from '../paged-track/paged-track-controller';
import type { PageStep, PagedTrackCommitRequest, PagedTrackPointerInput } from '../paged-track/paged-track-types';
import { ReaderAdapterBase, StaleReaderOperationError, errorMessage, isAbortError } from './adapter-base';
import { ComicSpreadTrackDriver, type ComicTrackSpread, type ComicTrackView } from './comic-track';
import { fetchComicImage, originalComicPayload } from './comic-page-image';
import { ComicGuide, comicSourcePoint, type ComicGuideView } from './comic-guide';
import type { ComicGuidePosition } from '../../../../lib/reader-device-preferences';
import { ComicContinuousController } from './comic-continuous';
import { effectiveReaderPageWidth } from '../page-width';
import { createStandardReaderLocator, LOCATION_RESTORE_FAILED } from '../../../../lib/reader/v5-locator';
import { comicPageOffset, comicPageResolver } from './comic-locator';
import type { ReaderAdapterInputHandler, ReaderInteractiveAdapter, ReaderInteractionPolicy } from './reader-interaction';
import {
  COMIC_RESOURCE_CHANGED,
  comicDisplayLayout,
  comicOrderedPages,
  comicPageForProgress,
  type ComicDisplayUnit,
  type ComicPageMeta
} from './comic-model';

export type ComicPageView = ComicPageMeta & {
  url: string;
};

export type ComicViewModel = {
  status: 'idle' | 'loading' | 'ready' | 'error';
  currentPage: number;
  pageCount: number;
  visiblePages: ComicPageView[];
  guide?: ComicGuideView;
  direction: 'ltr' | 'rtl';
  mode: 'single' | 'double';
  imageFit: ReaderPreferences['comic']['imageFit'];
  zoom: number;
  error?: string;
};

export type ComicAdapterOptions = {
  request?: ComicRequest;
  container: HTMLElement;
  onInputIntent?: ReaderAdapterInputHandler;
  onBoundary?: (forward: boolean) => void;
  startAtEnd?: boolean;
  pageUrl?: (context: ReaderAdapterOpenContext, pageIndex: number, preferences: ReaderPreferences, retry: number) => string;
  initialPages?: ComicPageMeta[];
  resolvePage?: ReturnType<typeof comicPageResolver>;
  revision: string;
  onViewModel?: (model: ComicViewModel) => void;
  singlePages?: number[];
  initialGuide?: ComicGuidePosition;
  titles?: { book: string; volume: string };
};

function clampPage(page: number, pageCount: number) {
  return Math.max(0, Math.min(Math.max(0, pageCount - 1), Math.round(Number.isFinite(page) ? page : 0)));
}

function defaultPageUrl(
  context: ReaderAdapterOpenContext,
  pageIndex: number,
  preferences: ReaderPreferences,
  retry: number,
  revision: string
) {
  if (context.source.kind !== 'comic') throw new Error('COMIC_SOURCE_INVALID');
  return comicPageUrl(context.source.comicPageUrlTemplate, pageIndex, preferences.comic.imageVariant, revision, retry);
}

export class ComicReaderAdapter extends ReaderAdapterBase implements ReaderAdapter, ReaderInteractiveAdapter {
  private readonly container: HTMLElement;
  readonly request?: ComicRequest;
  private readonly pageUrl: NonNullable<ComicAdapterOptions['pageUrl']>;
  private readonly initialPages?: ComicPageMeta[];
  private readonly resolvePage: ReturnType<typeof comicPageResolver>;
  private readonly revision: string;
  private readonly titles: ComicAdapterOptions['titles'];
  private readonly onInputIntent?: ComicAdapterOptions['onInputIntent'];
  private readonly onBoundary?: ComicAdapterOptions['onBoundary'];
  private startAtEnd: boolean;
  private readonly initialGuide?: ComicGuidePosition;
  private guide?: ComicGuide;
  private overviewTimer?: ReturnType<typeof setTimeout>;
  private readonly track: ComicSpreadTrackDriver;
  private readonly continuous: ComicContinuousController;
  private readonly trackController: PagedTrackController;
  private readonly viewListeners = new Set<(model: ComicViewModel) => void>();
  private lifecycleController: AbortController | null = null;
  private openContext: ReaderAdapterOpenContext | null = null;
  private preferences: ReaderPreferences | null = null;
  private pageMeta = new Map<number, ComicPageMeta>();
  private pages: number[] = [];
  private currentPage = 0;
  private pageOffset = 0;
  private units: ComicDisplayUnit[] = [];
  private firstUnit: number[] = [];
  private currentUnit = 0;
  private readonly widePages = new Set<number>();
  private singlePages: Set<number>;
  private checkingRevision?: Promise<boolean>;
  private retryCounts = new Map<number, number>();
  private status: ComicViewModel['status'] = 'idle';
  private error: string | undefined;
  private zoom = 1;
  private suppressClickUntil = 0;
  private resizeObserver: ResizeObserver | null = null;
  private viewportWidth = 0;
  private viewportHeight = 0;
  private layoutPending = false;
  private revisionChanged = false;
  private readonly originals = new Map<number, { blob: Blob; url: string; visible: boolean }>();

  private get scrolled() {
    return !this.guide && this.preferences?.comic.flow === 'scrolled';
  }

  get verticalPaging() {
    return !this.guide && this.preferences?.comic.flow === 'paginated' && this.preferences.comic.verticalPaging;
  }

  automaticState(): 'waiting' | 'ready' | 'failed' {
    if (this.status === 'error') return 'failed';
    if (this.status !== 'ready') return 'waiting';
    if (this.scrolled) return this.continuous.automaticState();
    const frame = this.container.querySelector('[data-comic-view="true"]');
    if (frame?.querySelector('[role="alert"]')) return 'failed';
    const images = frame?.querySelectorAll('img');
    return images?.length && Array.from(images).every((image) => image.complete && image.naturalWidth > 0)
      ? 'ready' : 'waiting';
  }

  scrollAutomatically(distance: number) {
    return this.status === 'ready' && this.scrolled
      && this.continuous.scrollAutomatically(distance);
  }

  pageInfo(index = this.currentPage) {
    const page = this.pageMeta.get(index);
    if (!page || !this.preferences) return null;
    const image = this.container.querySelector<HTMLImageElement>(
      `[data-comic-view="true"] [data-comic-page-index="${index}"] img, [data-comic-continuous-page="${index}"] img`
    ) ?? undefined;
    const dataSaver = this.preferences.comic.imageVariant === 'data-saver';
    const original = !dataSaver || image?.dataset.comicVariant === 'original';
    const fallback = originalComicPayload(image);
    const source = page.safetyError ? null : fallback && image ? image.src : this.pageSource(index, true);
    return {
      source, original, dataSaver, request: this.request,
      originalBlob: fallback ?? this.originals.get(index)?.blob
    };
  }

  /** Export, clipboard, cover and one-page upgrade use one original until leaving this spread. */
  async readOriginal(index: number, signal: AbortSignal, raw = false): Promise<Blob> {
    const info = this.pageInfo(index);
    if (!info?.source || !this.lifecycleController) throw new StaleReaderOperationError();
    const needsRaw = raw && portablePageType(this.pageMeta.get(index)?.mimeType);
    if (!needsRaw && info.originalBlob) return info.originalBlob;
    const page = this.currentPage;
    const request = this.combineSignals(signal, this.lifecycleController.signal);
    try {
      const url = needsRaw ? this.pageSource(index, true, true) : info.source;
      const { blob, variant } = await fetchComicImage(url, request.signal, 'high', undefined, this.request);
      request.signal.throwIfAborted();
      if (page !== this.currentPage || variant === 'data-saver') throw new StaleReaderOperationError();
      if (needsRaw) return blob;
      const cached = this.originals.get(index);
      if (cached) return cached.blob;
      this.originals.set(index, { blob, url: URL.createObjectURL(blob), visible: false });
      return blob;
    } catch (error) {
      if (!request.signal.aborted && error instanceof Error && error.message === COMIC_RESOURCE_CHANGED) {
        this.revisionChanged = true;
        this.notifyView();
      }
      throw error;
    } finally {
      request.cleanup();
    }
  }

  showOriginal(index: number) {
    const original = this.originals.get(index);
    if (!original || original.visible) return;
    original.visible = true;
    // Keep the existing scale, reading line and viewport. Only this page changes URL.
    const slot = this.track.getSlotElement('current');
    const { scrollLeft, scrollTop } = slot;
    this.emitView();
    slot.scrollLeft = scrollLeft;
    slot.scrollTop = scrollTop;
  }
  private pan?: { pointerId: number; x: number; y: number; left: number; top: number; time: number; edge: number };
  private pinch?: { x: number; y: number; distance: number; zoom: number; exit?: boolean };

  setGuided(enabled: boolean, x?: number, y?: number) {
    if (!this.preferences || this.status !== 'ready' || enabled === Boolean(this.guide)) return false;
    const target = enabled && x !== undefined && y !== undefined ? comicSourcePoint(this.container, x, y) : undefined;
    this.trackController.interrupt();
    this.resetTouch();
    this.guide?.clear();
    const previous = this.currentPage;
    this.currentPage = target?.page ?? previous;
    this.guide = enabled ? new ComicGuide(this.currentPage, 0, target?.point) : undefined;
    this.zoom = enabled ? 1 : this.preferences.comic.zoom;
    if (this.currentPage !== previous) this.pageOffset = 0;
    this.regroup();
    this.emitView();
    if (!this.scrolled) this.track.recenter(true);
    if (this.currentPage !== previous) this.emitLocation();
    else this.emit({ type: 'capabilities-changed', capabilities: this.getCapabilities() });
    return true;
  }

  private get reducedMotion() {
    return this.preferences?.comic.pageTurnAnimation === 'off'
      || (typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches);
  }

  private presentGuide(animate = false) {
    if (this.guide && this.preferences) {
      this.guide.present(this.track.getSlotElement('current'), this.preferences.comic, this.reducedMotion, animate);
    }
  }

  zoomAt(x: number, y: number) {
    if (this.status === 'ready') this.focusZoom(this.zoom > 1 ? 1 : 2, x, y);
  }

  private focusZoom(zoom: number, x: number, y: number, previousX = x, previousY = y) {
    const slot = this.track.getSlotElement('current');
    const surface = this.scrolled ? this.continuous.zoomSurface()
      : { viewport: slot, frame: slot.children[0] as HTMLElement };
    if (!surface?.frame) return;
    const before = surface.frame.getBoundingClientRect();
    if (before.width <= 0 || before.height <= 0) return;
    const focusX = (previousX - before.left) / before.width;
    const focusY = (previousY - before.top) / before.height;
    this.zoom = this.guide ? Math.max(1, zoom) : zoom;
    this.emitView();
    const after = surface.frame.getBoundingClientRect();
    surface.viewport.scrollLeft += after.left + focusX * after.width - x;
    surface.viewport.scrollTop += after.top + focusY * after.height - y;
  }

  private resetTouch() {
    clearTimeout(this.overviewTimer);
    this.guide?.peek(false, this.reducedMotion);
    this.pinch = undefined;
    this.pan = undefined;
  }

  private readonly handlePinch = (event: TouchEvent) => {
    if (this.status !== 'ready' || event.touches.length < 2) {
      if (this.pinch) {
        const exit = this.guide && this.pinch.zoom === 1 && this.pinch.exit && event.type !== 'touchcancel';
        this.resetTouch();
        if (exit) this.setGuided(false);
        this.suppressClickUntil = Date.now() + 450;
      }
      return;
    }
    const [a, b] = [event.touches[0], event.touches[1]];
    const x = (a.clientX + b.clientX) / 2;
    const y = (a.clientY + b.clientY) / 2;
    const distance = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY);
    if (event.cancelable) event.preventDefault();
    if (!this.pinch) {
      this.pan = undefined;
      this.trackController.interrupt();
      this.pinch = { x, y, distance, zoom: this.zoom };
      if (this.guide && this.zoom === 1) {
        this.overviewTimer = setTimeout(() => this.guide?.peek(true, this.reducedMotion), 200);
      }
      return;
    }
    if (this.guide) {
      if (Math.abs(distance - this.pinch.distance) < 8 && this.pinch.zoom === this.zoom) return;
      clearTimeout(this.overviewTimer);
      this.guide.peek(false, this.reducedMotion);
      this.pinch.exit = distance < this.pinch.distance * 0.78;
    }
    this.focusZoom(readerPinchZoom(this.pinch.zoom, this.pinch.distance, distance), x, y, this.pinch.x, this.pinch.y);
    this.pinch.x = x;
    this.pinch.y = y;
  };

  private readonly handlePointerDown = (event: PointerEvent) => {
    if (this.pinch || isReaderControlTarget(event.target)) return;
    // Suppress the synthetic click of the completed swipe, never a new pointer gesture.
    if (event.isPrimary && event.button === 0) this.suppressClickUntil = 0;
    if ((this.guide || this.zoom > 1) && this.status === 'ready' && event.button === 0 && event.isPrimary) {
      const slot = this.track.getSlotElement('current');
      const edge = this.verticalPaging
        ? slot.scrollTop <= 1 ? -1 : slot.scrollTop + slot.clientHeight >= slot.scrollHeight - 1 ? 1 : 0
        : slot.scrollLeft <= 1 ? -1 : slot.scrollLeft + slot.clientWidth >= slot.scrollWidth - 1 ? 1 : 0;
      this.pan = { pointerId: event.pointerId, x: event.clientX, y: event.clientY,
        left: slot.scrollLeft, top: slot.scrollTop, time: event.timeStamp, edge };
      this.capturePointer(event.pointerId);
      return;
    }
    if (
      !this.onInputIntent
      || this.preferences?.interaction.swipePageTurn === false
      || this.zoom > 1
      || this.status !== 'ready'
      || event.button !== 0
      || !event.isPrimary
    ) return;
    const result = this.trackController.pointerDown(this.pointerInput(event));
    if (!result.handled) return;
    this.capturePointer(event.pointerId);
  };
  private capturePointer(pointerId: number) {
    try {
      this.track.getViewportElement().setPointerCapture(pointerId);
    } catch {
      // Pointer capture is best-effort on older WebKit.
    }
  };
  private readonly handlePointerMove = (event: PointerEvent) => {
    if (this.pinch) return;
    const pan = this.pan;
    if (pan?.pointerId === event.pointerId) {
      const dx = event.clientX - pan.x;
      const dy = event.clientY - pan.y;
      const [along, across] = this.verticalPaging ? [dy, dx] : [dx, dy];
      if (pan.edge * along > 6 || Math.abs(across) > Math.max(12, Math.abs(along))) pan.edge = 0;
      const slot = this.track.getSlotElement('current');
      if (this.zoom > 1) {
        slot.scrollLeft = pan.left - dx;
        slot.scrollTop = pan.top - dy;
      }
      if (Math.hypot(dx, dy) > 8) {
        if (event.cancelable) event.preventDefault();
        event.stopPropagation();
      }
      return;
    }
    const result = this.trackController.pointerMove(this.pointerInput(event));
    if (!result.claimed) return;
    if (result.preventDefault && event.cancelable) event.preventDefault();
    event.stopPropagation();
  };
  private readonly handlePointerUp = (event: PointerEvent) => {
    if (this.pinch) return;
    const pan = this.pan;
    if (pan?.pointerId === event.pointerId) {
      this.pan = undefined;
      this.releasePointerCapture(event.pointerId);
      const dx = event.clientX - pan.x;
      const dy = event.clientY - pan.y;
      if (Math.hypot(dx, dy) < 10) return;
      this.suppressClickUntil = Date.now() + 450;
      if (event.cancelable) event.preventDefault();
      event.stopPropagation();
      const [along, across] = this.verticalPaging ? [dy, dx] : [dx, dy];
      if (this.guide) {
        if (this.zoom === 1 && this.preferences &&
            (this.preferences.interaction.swipePageTurn || this.preferences.comic.flow === 'scrolled')) {
          const vertical = Math.abs(dy) > Math.abs(dx);
          const intent = readerSwipeIntent(vertical ? dy : dx, vertical ? dx : dy, event.timeStamp - pan.time,
            vertical ? 'ltr' : this.preferences.comic.direction);
          if (intent === 'next' || intent === 'previous') this.onInputIntent?.({ type: 'command', command: { type: intent } });
        }
        return;
      }
      if (pan.edge * along < 0 && this.preferences?.interaction.swipePageTurn) {
        const intent = readerSwipeIntent(along, across, event.timeStamp - pan.time, this.verticalPaging ? 'ltr' : this.preferences.comic.direction);
        if (intent === 'next' || intent === 'previous') this.onInputIntent?.({ type: 'command', command: { type: intent } });
      }
      return;
    }
    const beforeRelease = this.trackController.snapshot();
    const released = this.trackController.pointerUp(this.pointerInput(event));
    const claimed = beforeRelease.claimed
      || (beforeRelease.phase === 'priming' && this.trackController.snapshot().phase !== 'idle');
    if (claimed) {
      this.suppressClickUntil = Date.now() + 500;
      if (event.cancelable) event.preventDefault();
      event.stopPropagation();
    }
    void released.finally(() => {
      this.releasePointerCapture(event.pointerId);
    });
  };
  private readonly handlePointerCancel = (event: PointerEvent) => {
    if (this.pan?.pointerId === event.pointerId) this.pan = undefined;
    const claimed = this.trackController.snapshot().claimed;
    if (claimed) {
      this.suppressClickUntil = Date.now() + 500;
      event.stopPropagation();
    }
    void this.trackController.pointerCancel(event.pointerId).finally(() => {
      this.releasePointerCapture(event.pointerId);
    });
  };
  private readonly handleLostPointerCapture = (event: PointerEvent) => {
    if (this.pan?.pointerId === event.pointerId) this.pan = undefined;
    void this.trackController.pointerCancel(event.pointerId);
  };
  private readonly suppressCompatibilityClick = (event: MouseEvent) => {
    if (Date.now() >= this.suppressClickUntil) return;
    event.preventDefault();
    event.stopPropagation();
  };

  constructor(options: ComicAdapterOptions) {
    super();
    this.titles = options.titles;
    this.request = options.request;
    this.container = options.container;
    if (!/^sha256:[a-f0-9]{64}$/.test(options.revision)) throw new Error('READER_COMIC_MANIFEST_INVALID');
    this.revision = options.revision;
    this.pageUrl = options.pageUrl ?? ((context, pageIndex, preferences, retry) => (
      defaultPageUrl(context, pageIndex, preferences, retry, this.revision)
    ));
    this.initialPages = options.initialPages;
    this.singlePages = new Set(options.singlePages);
    this.resolvePage = options.resolvePage ?? comicPageResolver(options.initialPages ?? []);
    this.onInputIntent = options.onInputIntent;
    this.onBoundary = options.onBoundary;
    this.startAtEnd = options.startAtEnd === true;
    this.initialGuide = options.initialGuide;
    this.track = new ComicSpreadTrackDriver(this.container, {
      getView: () => this.trackView(),
      request: options.request,
      prepare: (step, signal) => this.prepareTrackSpread(step, signal),
      promote: (step, signal) => this.promoteTrackSpread(step, signal),
      retry: (page) => this.retryPage(page)
    });
    this.trackController = new PagedTrackController(this.track, {
      requestCommit: (request) => this.requestTrackCommit(request),
      boundaryCommitSteps: [-1, 1]
    });
    this.continuous = new ComicContinuousController(this.container, (page, offset) => {
      if (!this.scrolled || (page === this.currentPage && offset === this.pageOffset)) return;
      this.pageOffset = offset;
      this.selectPage(clampPage(page, this.pages.length));
      this.emitLocation(this.currentOperation(), 'scroll');
      this.notifyView();
    }, (page) => this.retryPage(page), () => {
      if (this.status === 'ready' && this.scrolled) this.emitLocation(this.currentOperation(), 'layout');
    }, options.request, (forward) => {
      if (this.status === 'ready' && this.zoom <= 1 && this.scrolled
        && this.automaticState() === 'ready') this.onBoundary?.(forward);
    });
    const viewport = this.track.getViewportElement();
    for (const event of ['touchstart', 'touchmove', 'touchend', 'touchcancel'] as const) {
      this.container.addEventListener(event, this.handlePinch, { passive: false });
    }
    viewport.addEventListener('pointerdown', this.handlePointerDown);
    viewport.addEventListener('pointermove', this.handlePointerMove, { passive: false });
    viewport.addEventListener('pointerup', this.handlePointerUp, { passive: false });
    viewport.addEventListener('pointercancel', this.handlePointerCancel);
    viewport.addEventListener('lostpointercapture', this.handleLostPointerCapture);
    viewport.addEventListener('click', this.suppressCompatibilityClick, true);
    if (options.onViewModel) this.viewListeners.add(options.onViewModel);
    const ResizeObserverConstructor = this.container.ownerDocument.defaultView?.ResizeObserver ?? globalThis.ResizeObserver;
    if (typeof ResizeObserverConstructor === 'function') {
      this.viewportWidth = viewport.clientWidth || this.container.clientWidth;
      this.viewportHeight = viewport.clientHeight || this.container.clientHeight;
      this.resizeObserver = new ResizeObserverConstructor(() => this.handleViewportResize());
      this.resizeObserver.observe(viewport);
      this.resizeObserver.observe(this.container);
    }
  }

  subscribeView(listener: (model: ComicViewModel) => void) {
    this.viewListeners.add(listener);
    listener(this.viewModel());
    return () => { this.viewListeners.delete(listener); };
  }

  getViewModel() {
    return this.viewModel();
  }

  getInteractionPolicy(): ReaderInteractionPolicy {
    if (this.scrolled) return { horizontalPaging: 'none' };
    if (this.preferences?.interaction.swipePageTurn === false) return { horizontalPaging: 'none' };
    if (this.zoom > 1) return { horizontalPaging: 'none' };
    return { horizontalPaging: this.onInputIntent ? 'adapter-interactive' : 'shell-discrete' };
  }

  getCapabilities(): ReaderCapabilities {
    return {
      canGoNext: this.guide?.canStep(1) || this.adjacentSpread(1) !== null || this.verticalStep(1) !== null,
      canGoPrevious: this.guide?.canStep(-1) || this.adjacentSpread(-1) !== null || this.verticalStep(-1) !== null,
      canJumpToProgress: this.pages.length > 1 || this.verticalStep(1) !== null || this.verticalStep(-1) !== null,
      canJumpToHref: false,
      canJumpToIndex: true,
      canZoom: true,
      canSelectText: false,
      supportsPagination: true,
      supportsScrolling: this.scrolled,
      supportsSpreads: !this.scrolled,
      readingDirection: this.preferences?.comic.direction ?? 'ltr'
    };
  }

  async open(context: ReaderAdapterOpenContext) {
    this.cleanupEngine();
    const generation = this.beginSession(context.sessionId, context.operation);
    this.lifecycleController = new AbortController();
    const combinedSignal = this.combineSignals(context.signal, this.lifecycleController.signal);
    const { signal } = combinedSignal;
    this.openContext = context;
    this.preferences = context.preferences;
    this.zoom = context.preferences.comic.zoom;
    this.status = 'loading';
    this.error = undefined;
    this.container.dataset.readerEngine = 'comic-v3';
    this.container.style.background = readerThemeSurfaces[context.preferences.appearance.theme].background;
    this.emitView();
    this.emit({ type: 'phase-changed', phase: 'loading-content' }, context.operation);

    try {
      const pages = this.initialPages;
      let pageCount = context.source.totalPages ?? pages?.length ?? 0;
      this.assertActive(generation, signal);
      if (!pages?.length) throw new Error('READER_COMIC_MANIFEST_INVALID');
      for (const page of pages) {
        this.pageMeta.set(page.pageIndex, page);
        if (page.width && page.height && page.width > page.height) this.widePages.add(page.pageIndex);
        pageCount = Math.max(pageCount, page.pageIndex + 1);
      }
      if (pageCount <= 0) throw new Error('漫画资源没有可读取页面');
      this.pages = comicOrderedPages(pageCount);
      const restored = context.initialPosition && this.resolvePage(context.initialPosition);
      if (context.initialPosition && !restored) throw new Error(LOCATION_RESTORE_FAILED);
      const initialPage = restored?.pageIndex
        ?? (context.initialLocation?.kind === 'comic' ? context.initialLocation.pageIndex : 0);
      this.currentPage = clampPage(initialPage, pageCount);
      if (this.initialGuide) {
        const saved = this.initialGuide.page === this.currentPage ? this.initialGuide : undefined;
        this.guide = new ComicGuide(this.currentPage, this.startAtEnd ? -1 : saved?.index, this.startAtEnd ? undefined : saved?.point);
        this.zoom = 1;
      }
      this.pageOffset = context.preferences.comic.flow !== 'scrolled' ? 0
        : context.initialPosition ? comicPageOffset(context.initialPosition) : this.startAtEnd ? 1 : 0;
      this.regroup();
      this.assertActive(generation, signal);
      this.status = 'ready';
      this.emitView();
      this.emitLocation(context.operation);
      if (!this.scrolled) this.track.recenter(true);
      this.emit({ type: 'ready', capabilities: this.getCapabilities(), location: this.location(), position: this.positionReport() }, context.operation);
    } catch (reason) {
      if (isAbortError(reason) || reason instanceof StaleReaderOperationError) return;
      this.status = 'error';
      this.error = errorMessage(reason, '漫画加载失败');
      this.emitView();
      this.emit({
        type: 'error',
        error: {
          code: reason instanceof Error && reason.message === LOCATION_RESTORE_FAILED
            ? LOCATION_RESTORE_FAILED
            : 'COMIC_OPEN_FAILED',
          message: this.error,
          recoverable: true
        }
      }, context.operation);
      throw reason;
    } finally {
      combinedSignal.cleanup();
    }
  }

  async execute(command: ReaderCommand, context: ReaderAdapterOperationContext): Promise<ReaderCommandAck> {
    try {
      this.beginOperation(context);
    } catch {
      return this.failOperation(context, 'stale-session');
    }
    if (command.type === 'retry' && this.status !== 'ready') {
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
    if (this.status !== 'ready' || !this.openContext || !this.preferences || !this.pages.length) return this.failOperation(context, 'not-ready');
    if (command.type === 'go-to-href' || command.type === 'set-fit') return this.failOperation(context, 'unsupported-command');
    if (command.type === 'cancel') {
      this.trackController.interrupt();
      return this.ack(context.operation, true, { location: this.location() });
    }
    if (command.type === 'set-zoom') {
      this.zoom = Math.max(this.guide ? 1 : 0.6, Math.min(2.4, command.zoom));
      this.trackController.interrupt();
      this.emitView();
      if (!this.scrolled) this.track.recenter();
      return this.ack(context.operation, true, { location: this.location() });
    }

    if (command.type === 'next' || command.type === 'previous') {
      if (this.guide) {
        const step = command.type === 'next' ? 1 : -1;
        if (!this.guide.view.count && this.automaticState() !== 'failed') return this.failOperation(context, 'page-not-ready');
        if (this.guide.canStep(step)) {
          this.guide.step(step);
          if (this.zoom !== 1) {
            this.zoom = 1;
            this.track.render();
            this.track.recenter(true);
            this.container.dataset.comicZoom = '1';
          }
          this.notifyView(true);
          this.emit({ type: 'capabilities-changed', capabilities: this.getCapabilities() }, context.operation);
          return this.ack(context.operation, true);
        }
      }
      if (this.scrolled) {
        return this.executeContinuousAdjacentStep(command.type === 'next' ? 1 : -1, context);
      }
      return this.executeAdjacentStep(command.type === 'next' ? 1 : -1, context);
    }

    this.trackController.interrupt();
    let nextPage = this.currentPage;
    let offset = command.type === 'retry' ? this.pageOffset : 0;
    const continuous = this.scrolled;
    if (continuous && command.type === 'go-to-position') offset = comicPageOffset(command.position);
    if (continuous && command.type === 'go-to-progress' && this.pages.length === 1) {
      offset = this.continuous.offsetForProgress(0, command.progression);
    }
    if (command.type === 'first') nextPage = this.pages[0];
    else if (command.type === 'last') nextPage = this.pages[this.pages.length - 1];
    else if (command.type === 'go-to-progress') nextPage = comicPageForProgress(command.progression, this.pages);
    else if (command.type === 'go-to-index') nextPage = clampPage(command.index, this.pages.length);
    else if (command.type === 'go-to-position') {
      const page = this.resolvePage(command.position)?.pageIndex;
      if (page === undefined) throw new Error(LOCATION_RESTORE_FAILED);
      if (page === this.currentPage && offset === this.pageOffset) {
        return this.ack(context.operation, true, { location: this.location(), position: this.positionReport() });
      }
      nextPage = page;
    } else if (command.type === 'retry') {
      this.units[this.currentUnit]?.pages.forEach((page) => {
        const original = this.originals.get(page);
    if (original) {
      URL.revokeObjectURL(original.url);
      this.originals.delete(page);
    }
    this.retryCounts.set(page, (this.retryCounts.get(page) ?? 0) + 1);
      });
    }

    if (nextPage === undefined || nextPage === this.currentPage && offset === this.pageOffset && command.type !== 'retry'
      && !(command.type === 'last' && this.currentUnit !== this.units.length - 1)) {
      return this.failOperation(context, 'no-op');
    }

    this.pageOffset = offset;
    if (command.type !== 'retry') {
      this.startAtEnd = command.type === 'last';
      this.guide?.seek(nextPage, this.startAtEnd);
      this.selectPage(nextPage);
      if (!continuous) this.zoom = this.guide ? 1 : this.preferences.comic.zoom;
    }
    if (command.type === 'last') this.currentUnit = this.units.length - 1;
    this.emit({ type: 'activity' }, context.operation);
    this.status = 'ready';
    this.emitView();
    if (this.scrolled) this.continuous.scrollToPage(this.currentPage, this.pageOffset);
    else this.track.recenter(true);
    this.emitLocation(context.operation);
    return this.ack(context.operation, true, { location: this.location(), position: this.positionReport() });
  }

  async applyPreferences(preferences: ReaderPreferences, context: ReaderAdapterOperationContext): Promise<ReaderCommandAck> {
    try {
      this.beginOperation(context);
    } catch {
      return this.failOperation(context, 'stale-session');
    }
    // A zoomed page handles panning natively. Pointer input is gated at
    // pointerdown, while buttons and keyboard still use the same track.
    this.trackController.interrupt();
    const previousFlow = this.preferences?.comic.flow;
    const modeChanged = preferences.comic.spreadMode !== this.preferences?.comic.spreadMode
      || preferences.comic.flow !== this.preferences?.comic.flow
      || preferences.comic.direction !== this.preferences?.comic.direction
      || preferences.comic.widePageMode !== this.preferences?.comic.widePageMode
      || preferences.comic.coverSingle !== this.preferences?.comic.coverSingle;
    if (preferences.comic.imageVariant !== this.preferences?.comic.imageVariant) this.releaseOriginals();
    this.preferences = preferences;
    if (preferences.comic.flow !== previousFlow) this.pageOffset = 0;
    if (modeChanged) this.regroup();
    this.zoom = this.guide ? 1 : preferences.comic.zoom;
    this.container.style.background = readerThemeSurfaces[preferences.appearance.theme].background;
    if (this.status === 'ready' && this.openContext && this.pages.length) {
      this.assertActive(this.currentGeneration(), context.signal);
      this.emitView();
      if (this.scrolled) {
        if (previousFlow !== 'scrolled') this.continuous.scrollToPage(this.currentPage);
      } else {
        this.track.recenter();
      }
    }
    if (this.status !== 'ready') return this.failOperation(context, 'not-ready');
    if (modeChanged || this.scrolled) this.emitLocation(context.operation, 'layout');
    else this.emit({ type: 'capabilities-changed', capabilities: this.getCapabilities() }, context.operation);
    return this.ack(context.operation, true, { location: this.location() });
  }

  dispose() {
    if (!this.markDisposed()) return;
    this.resizeObserver?.disconnect();
    this.resizeObserver = null;
    this.cleanupEngine();
    const viewport = this.track.getViewportElement();
    for (const event of ['touchstart', 'touchmove', 'touchend', 'touchcancel'] as const) {
      this.container.removeEventListener(event, this.handlePinch);
    }
    viewport.removeEventListener('pointerdown', this.handlePointerDown);
    viewport.removeEventListener('pointermove', this.handlePointerMove);
    viewport.removeEventListener('pointerup', this.handlePointerUp);
    viewport.removeEventListener('pointercancel', this.handlePointerCancel);
    viewport.removeEventListener('lostpointercapture', this.handleLostPointerCapture);
    viewport.removeEventListener('click', this.suppressCompatibilityClick, true);
    this.trackController.dispose();
    this.track.destroy();
    this.continuous.destroy();
    this.viewListeners.clear();
  }

  private handleViewportResize() {
    const viewport = this.track.getViewportElement();
    const width = viewport.clientWidth || this.container.clientWidth;
    const height = viewport.clientHeight || this.container.clientHeight;
    if (!Number.isFinite(width) || width <= 0 ||
      (Math.abs(width - this.viewportWidth) < 0.5 && height === this.viewportHeight)) return;
    this.viewportWidth = width;
    this.viewportHeight = height;
    this.trackController.interrupt();
    if (this.scrolled) {
      this.renderContinuous();
      if (this.status === 'ready') this.emitLocation(this.currentOperation(), 'layout');
    } else {
      this.track.render();
      this.track.recenter();
      if (this.guide) {
        this.notifyView();
        this.emit({ type: 'capabilities-changed', capabilities: this.getCapabilities() });
      }
    }
  }

  private async executeAdjacentStep(step: PageStep, context: ReaderAdapterOperationContext): Promise<ReaderCommandAck> {
    if (this.adjacentSpread(step) === null) {
      this.onBoundary?.(step === 1);
      return this.failOperation(context, step === 1 ? 'end-of-resource' : 'start-of-resource');
    }

    this.emit({ type: 'activity' }, context.operation);
    this.status = 'loading';
    this.notifyView();
    try {
      const pending = this.trackController.snapshot();
      let moved = false;
      if (pending.pendingStep !== null) {
        if (pending.pendingStep !== step) {
          await this.trackController.rejectPending(pending.pendingGestureId ?? undefined, { signal: context.signal });
          this.status = 'ready';
          this.notifyView();
          return this.failOperation(context, 'pending-gesture-direction-mismatch');
        }
        moved = await this.trackController.acceptPending(step, {
          gestureId: pending.pendingGestureId ?? undefined,
          signal: context.signal
        });
      } else {
        moved = await this.trackController.step(step, { signal: context.signal });
      }
      if (!moved) {
        this.status = 'ready';
        this.notifyView();
        if (context.signal.aborted) return this.failOperation(context, 'operation-cancelled');
        return this.failOperation(context, 'page-not-ready');
      }

      this.status = 'ready';
      this.emitLocation(context.operation);
      this.notifyView();
      return this.ack(context.operation, true, { location: this.location() });
    } catch (reason) {
      if (isAbortError(reason) || reason instanceof StaleReaderOperationError) {
        this.status = 'ready';
        this.notifyView();
        return this.failOperation(context, 'operation-cancelled');
      }
      this.status = 'ready';
      const message = errorMessage(reason, '漫画加载失败');
      this.notifyView();
      return this.failOperation(context, message);
    }
  }

  private verticalStep(step: PageStep) {
    if (!this.scrolled) return null;
    return this.continuous.stepOffset(this.currentPage, this.pageOffset, step);
  }

  private async executeContinuousAdjacentStep(
    step: PageStep,
    context: ReaderAdapterOperationContext
  ): Promise<ReaderCommandAck> {
    const offset = this.verticalStep(step);
    if (offset !== null) {
      this.emit({ type: 'activity' }, context.operation);
      this.pageOffset = offset;
      this.continuous.turnTo(this.currentPage, offset, step);
      this.emitLocation(context.operation);
      return this.ack(context.operation, true, { location: this.location(), position: this.positionReport() });
    }
    const target = this.adjacentSpread(step);
    if (target === null) {
      this.onBoundary?.(step === 1);
      return this.failOperation(context, step === 1 ? 'end-of-resource' : 'start-of-resource');
    }
    this.emit({ type: 'activity' }, context.operation);
    this.pageOffset = step < 0 ? this.continuous.offsetForProgress(this.units[target].anchor, 1) : 0;
    this.selectUnit(target);
    this.status = 'ready';
    this.continuous.turnTo(this.currentPage, this.pageOffset, step);
    this.notifyView();
    this.emitLocation(context.operation);
    return this.ack(context.operation, true, { location: this.location() });
  }

  private emitLocation(operation = this.currentOperation(), cause?: 'scroll' | 'layout') {
    this.emit({
      type: 'location-changed', ...(cause ? { cause } : {}),
      location: this.location(),
      percent: this.displayPercent(),
      position: this.positionReport()
    }, operation);
    this.emit({ type: 'capabilities-changed', capabilities: this.getCapabilities() }, operation);
  }

  private location(): ComicLocation {
    const resourceId = this.openContext?.source.resourceId;
    if (!resourceId) throw new Error('comic-resource-id-missing');
    return {
      kind: 'comic',
      resourceId,
      pageIndex: this.currentPage,
      ...(this.pageMeta.get(this.currentPage)?.resourceHref
        ? { resourceHref: this.pageMeta.get(this.currentPage)?.resourceHref }
        : {})
    };
  }

  private positionReport(index = this.currentPage): ReaderPositionReport {
    const resourceId = this.openContext?.source.resourceId;
    if (!resourceId) throw new Error('comic-resource-id-missing');
    const percent = index === this.currentPage ? this.displayPercent() : (index + 1) / this.pages.length * 100;
    const resourceHref = this.pageMeta.get(index)?.resourceHref ?? null;
    const page = this.pageMeta.get(index);
    return {
      locator: {
        ...createStandardReaderLocator({
          href: resourceHref ?? `pages/${index}`,
          type: page?.mimeType ?? 'image/jpeg',
          position: index + 1,
          chapterProgression: page?.chapterProgression,
          progression: index === this.currentPage ? this.pageOffset : 0,
          totalProgression: Math.max(0, Math.min(1, percent / 100))
        })
      },
      presentation: {
        displayPercent: percent,
        totalProgression: Math.max(0, Math.min(1, percent / 100)),
        currentHref: resourceHref,
        chapter: null,
        page: { number: index + 1, total: this.pages.length || null },
        playback: null
      }
    };
  }

  private viewModel(): ComicViewModel {
    const preferences = this.preferences;
    const visiblePages = preferences && this.units.length ? this.trackSpread(this.currentUnit).pages : [];
    return {
      status: this.status,
      currentPage: this.currentPage,
      pageCount: this.pages.length,
      visiblePages,
      guide: this.guide?.view,
      direction: preferences?.comic.direction ?? 'ltr',
      mode: this.comicMode(preferences),
      imageFit: preferences?.comic.imageFit ?? 'width',
      zoom: this.zoom,
      error: this.error
    };
  }

  private emitView() {
    const vertical = this.scrolled;
    this.container.dataset.comicZoom = String(this.zoom);
    if (this.guide) this.container.dataset.comicGuided = 'true';
    else delete this.container.dataset.comicGuided;
    this.track.getViewportElement().style.display = vertical ? 'none' : 'block';
    this.continuous.setEnabled(vertical, this.guide ? this.currentPage : undefined);
    if (vertical) {
      this.container.style.touchAction = 'pan-x pan-y';
      this.renderContinuous();
    } else this.track.render();
    this.notifyView();
  }

  private notifyView(animate = false) {
    if (this.status === 'ready') {
      if (this.revisionChanged) this.reportRevisionChange();
      else if (this.layoutPending) {
        this.layoutPending = false;
        this.regroup();
        this.track.render();
        this.emitLocation(this.currentOperation(), 'layout');
      }
    }
    this.presentGuide(animate);
    if (!this.viewListeners.size) return;
    const model = this.viewModel();
    this.viewListeners.forEach((listener) => listener(model));
  }

  private trackView(): ComicTrackView {
    const preferences = this.preferences;
    const mode = this.comicMode(preferences);
    const previous = this.adjacentSpread(-1);
    const next = this.adjacentSpread(1);
    return {
      previous: previous === null ? null : this.trackSpread(previous),
      current: this.units.length ? this.trackSpread(this.currentUnit) : null,
      next: next === null ? null : this.trackSpread(next),
      direction: preferences?.comic.direction ?? 'ltr',
      vertical: this.verticalPaging,
      mode,
      imageFit: preferences?.comic.imageFit ?? 'width',
      zoom: this.zoom,
      guided: Boolean(this.guide),
      pageWidth: this.guide ? this.container.clientWidth : effectiveReaderPageWidth(
        preferences?.comic.pageWidth ?? 1350,
        this.viewportWidth || this.container.clientWidth || 1350
      ),
      pageGap: preferences?.comic.pageGap ?? 0,
      reducedMotion: Boolean(this.guide) || this.reducedMotion,
      error: this.error
    };
  }

  private trackSpread(index: number): ComicTrackSpread {
    const unit = this.units[index];
    return {
      anchor: unit.anchor, slice: unit.slice,
      pages: unit.visualPages.map((page) => ({
        pageIndex: page, ...this.pageMeta.get(page), url: this.pageSource(page),
        titles: this.titles, trimMargins: !this.guide && this.preferences?.comic.trimMargins,
        onImageReady: this.recordImageSize, onImageFailure: this.checkPageFailure
      }))
    };
  }

  private displayPercent() {
    if (this.scrolled) {
      return this.continuous.position(this.currentPage, this.pageOffset).progress(this.currentPage, this.pages.length) * 100;
    }
    const last = this.units[this.currentUnit]?.pages.at(-1) ?? this.currentPage;
    return this.pages.length <= 1 ? 100 : last / (this.pages.length - 1) * 100;
  }

  private selectPage(page: number) {
    this.currentPage = page;
    this.currentUnit = this.firstUnit[page] ?? 0;
    this.releaseOriginalOffPage();
  }

  private selectUnit(unit: number) {
    this.startAtEnd = false;
    this.currentUnit = unit;
    this.currentPage = this.units[unit].anchor;
    this.releaseOriginalOffPage();
  }

  private releaseOriginalOffPage() {
    const changed = this.releaseOriginals(this.units[this.currentUnit]?.pages);
    if (changed && this.scrolled) this.renderContinuous();
  }

  private releaseOriginals(keep: readonly number[] = []) {
    let changed = false;
    for (const [page, item] of this.originals) {
      if (keep.includes(page)) continue;
      URL.revokeObjectURL(item.url);
      this.originals.delete(page);
      changed ||= item.visible;
    }
    return changed;
  }

  private regroup() {
    const previous = this.units[this.currentUnit];
    const layout = comicDisplayLayout(this.pages, this.guide ? undefined : this.preferences?.comic, this.widePages, this.singlePages);
    this.units = layout.units;
    this.firstUnit = layout.firstUnit;
    this.selectPage(this.currentPage);
    const other = this.units[this.currentUnit + 1];
    // The final image may be recognized as a wide page only after it has decoded.
    if (this.startAtEnd && this.currentPage === this.pages.length - 1) this.currentUnit = this.units.length - 1;
    else if (other && other.anchor === this.currentPage && previous?.slice === other.slice) this.currentUnit++;
  }

  setSinglePages(pages: number[]) {
    if (pages.length === this.singlePages.size && pages.every((page) => this.singlePages.has(page))) return;
    this.singlePages = new Set(pages);
    if (!this.pages.length || this.status !== 'ready') return;
    this.trackController.interrupt();
    this.regroup();
    this.emitView();
    this.emit({ type: 'capabilities-changed', capabilities: this.getCapabilities() });
  }

  private readonly recordImageSize = (page: number, image: HTMLImageElement) => {
    if (this.guide && page === this.currentPage && this.track.getSlotElement('current').contains(image)) {
      this.notifyView();
      this.emit({ type: 'capabilities-changed', capabilities: this.getCapabilities() });
    }
    if (image.naturalWidth <= image.naturalHeight || this.widePages.has(page)) return;
    const signal = this.lifecycleController?.signal;
    queueMicrotask(() => {
      if (!signal || signal.aborted || this.widePages.has(page)) return;
      this.widePages.add(page);
      if (this.guide || this.scrolled ||
          (this.comicMode() === 'single' && this.preferences?.comic.widePageMode === 'whole')) return;
      // A preloaded page can decode while its neighbor is still sliding.
      // Rebuild only after the active turn has committed or settled back.
      this.layoutPending = true;
      this.notifyView();
    });
  };

  private adjacentSpread(step: PageStep) {
    const target = this.currentUnit + step;
    return target < 0 || target >= this.units.length ? null : target;
  }

  private comicMode(preferences = this.preferences): 'single' | 'double' {
    if (this.guide || !preferences || preferences.comic.flow === 'scrolled') return 'single';
    return preferences.comic.spreadMode;
  }

  private renderContinuous() {
    const preferences = this.preferences;
    const context = this.openContext;
    if (!preferences || !context) return;
    this.continuous.render({
      stripInset: preferences.comic.stripInset,
      stripGap: preferences.comic.stripGap,
      currentPage: this.currentPage,
      offset: this.pageOffset,
      pageCount: this.pages.length,
      zoom: this.zoom,
      pageWidth: effectiveReaderPageWidth(
        preferences.comic.pageWidth,
        this.viewportWidth || this.container.clientWidth || 1350
      ),
      pages: this.pages.map((page) => {
        return {
          pageIndex: page,
          ...this.pageMeta.get(page),
          url: this.pageSource(page),
          titles: this.titles, trimMargins: preferences.comic.trimMargins,
          onImageFailure: this.checkPageFailure
        };
      })
    });
  }

  private async prepareTrackSpread(step: -1 | 1, signal: AbortSignal) {
    this.assertActive(this.currentGeneration(), signal);
    return this.preferences !== null && this.adjacentSpread(step) !== null;
  }

  private promoteTrackSpread(step: -1 | 1, signal: AbortSignal) {
    this.assertActive(this.currentGeneration(), signal);
    if (!this.preferences) throw new StaleReaderOperationError();
    const target = this.adjacentSpread(step);
    if (target === null) throw new Error(step === 1 ? 'end-of-resource' : 'start-of-resource');
    this.selectUnit(target);
    if (this.guide) this.continuous.setEnabled(false);
    this.guide?.seek(this.currentPage, step < 0);
    this.pageOffset = 0;
    this.zoom = this.guide ? 1 : this.preferences.comic.zoom;
    this.container.dataset.comicZoom = String(this.zoom);
    this.status = 'ready';
    this.error = undefined;
  }

  private pageSource(page: number, original = this.originals.get(page)?.visible === true, raw = false) {
    const context = this.openContext;
    const preferences = this.preferences;
    if (!context || !preferences) throw new StaleReaderOperationError();
    if (this.pageMeta.get(page)?.safetyError) return '';
    const cached = !raw && original && this.originals.get(page);
    if (cached) return cached.url;
    const effective = original ? { ...preferences, comic: { ...preferences.comic, imageVariant: 'original' as const } } : preferences;
    const url = this.pageUrl(context, page, effective, this.retryCounts.get(page) ?? 0);
    return !raw && portablePageType(this.pageMeta.get(page)?.mimeType) && !url.startsWith('blob:')
      ? url + (url.includes('?') ? '&' : '?') + 'portable=true' : url;
  }

  private readonly checkPageFailure = async (image: HTMLImageElement, retry: HTMLButtonElement) => {
    const signal = this.lifecycleController?.signal;
    const source = this.openContext?.source;
    if (!signal || signal.aborted || source?.kind !== 'comic') return;
    // An <img> event has no HTTP status. Use timing metadata on supporting
    // browsers, otherwise revalidate only the manifest, never the page itself.
    const resource = this.container.ownerDocument.defaultView?.performance?.getEntriesByName(image.src).at(-1);
    const status = Number(image.dataset.comicStatus) || (resource as PerformanceResourceTiming | undefined)?.responseStatus;
    image.dataset.comicError = status && status >= 400 ? `HTTP ${status}` : 'COMIC_PAGE_DECODE_FAILED';
    let changed = status === 412;
    if (!status && source.comicManifestUrl) {
      retry.disabled = true;
      this.checkingRevision ??= this.revalidateManifest(source.comicManifestUrl, signal)
        .finally(() => { this.checkingRevision = undefined; });
      changed = await this.checkingRevision;
      if (signal.aborted) return;
      retry.disabled = false;
    }
    if (!changed || signal.aborted) return;
    this.revisionChanged = true;
    retry.disabled = true;
    this.notifyView();
  };

  private reportRevisionChange() {
    this.status = 'error';
    this.error = COMIC_RESOURCE_CHANGED;
    this.trackController.interrupt();
    this.emit({ type: 'error', error: { code: this.error, message: this.error, recoverable: true } });
  }

  private async revalidateManifest(url: string, signal: AbortSignal) {
    try {
      const previous = `"comic-manifest-${this.revision.slice('sha256:'.length)}"`;
      const response = await (this.request ?? fetch)(url, {
        signal, credentials: 'same-origin', cache: 'no-store', headers: { 'If-None-Match': previous }
      });
      if (!response.ok) return false;
      const etag = response.headers.get('ETag');
      if (etag) return etag !== previous;
      const manifest = await response.json();
      return typeof manifest?.data?.revision === 'string' && manifest.data.revision !== this.revision;
    } catch {
      return false;
    }
  }

  private retryPage(page: number) {
    if (this.status !== 'ready') return;
    if (!this.lifecycleController || this.lifecycleController.signal.aborted || this.pageMeta.get(page)?.safetyError) return;
    this.retryCounts.set(page, (this.retryCounts.get(page) ?? 0) + 1);
    if (this.scrolled) this.renderContinuous();
    else this.track.render();
  }

  private requestTrackCommit(request: PagedTrackCommitRequest) {
    if (!this.onInputIntent) return false;
    return this.onInputIntent({
      type: 'command',
      command: { type: request.step === 1 ? 'next' : 'previous' }
    });
  }

  private pointerInput(event: PointerEvent): PagedTrackPointerInput {
    return {
      pointerId: event.pointerId,
      clientX: this.verticalPaging ? event.clientY : event.clientX,
      clientY: this.verticalPaging ? event.clientX : event.clientY,
      timeMs: event.timeStamp,
      isPrimary: event.isPrimary
    };
  }

  private releasePointerCapture(pointerId: number) {
    const viewport = this.track.getViewportElement();
    try {
      if (viewport.hasPointerCapture(pointerId)) viewport.releasePointerCapture(pointerId);
    } catch {
      // The browser may release capture before the async settle completes.
    }
  }

  private combineSignals(first: AbortSignal, second: AbortSignal) {
    if (typeof AbortSignal.any === 'function') {
      return { signal: AbortSignal.any([first, second]), cleanup: () => undefined };
    }
    const controller = new AbortController();
    let listening = false;
    const cleanup = () => {
      if (!listening) return;
      listening = false;
      first.removeEventListener('abort', abort);
      second.removeEventListener('abort', abort);
    };
    const abort = () => {
      cleanup();
      controller.abort();
    };
    if (first.aborted || second.aborted) controller.abort();
    else {
      listening = true;
      first.addEventListener('abort', abort, { once: true });
      second.addEventListener('abort', abort, { once: true });
      if (first.aborted || second.aborted) abort();
    }
    return { signal: controller.signal, cleanup };
  }

  private cleanupEngine() {
    this.trackController.interrupt();
    this.lifecycleController?.abort();
    this.lifecycleController = null;
    this.openContext = null;
    this.preferences = null;
    this.pages = [];
    this.units = [];
    this.firstUnit = [];
    this.currentUnit = 0;
    this.layoutPending = false;
    this.revisionChanged = false;
    this.releaseOriginals();
    this.widePages.clear();
    this.pageMeta.clear();
    this.retryCounts.clear();
    this.currentPage = 0;
    this.pageOffset = 0;
    this.status = 'idle';
    this.error = undefined;
    this.resetTouch();
    this.guide?.clear();
    this.guide = undefined;
    this.track.reset();
    delete this.container.dataset.comicGuided;
    delete this.container.dataset.comicZoom;
    delete this.container.dataset.readerEngine;
  }
}

export function createComicAdapter(options: ComicAdapterOptions) {
  return new ComicReaderAdapter(options);
}
