import type { PagedTrackDriver, PagedTrackDriverSnapshot, PageStep } from '../paged-track/paged-track-types';
import { comicImageSizing, comicPageSlotSizing, comicSafetyPlaceholderMessage, type ComicImageFit, type ComicPageMeta } from './comic-model';
import { addPageIssueAction, loadComicImage, releaseComicImage } from './comic-page-image';
import { applyComicRegion } from './comic-image-region';
import type { ComicSlice } from './comic-model';
import { normalizeLocale } from '../../../../i18n/config';
import { translateMessage } from '../../../../i18n/messages';

export type ComicTrackPage = ComicPageMeta & {
  trimMargins?: boolean;
  titles?: { book: string; volume: string };
  onImageReady?: (page: number, image: HTMLImageElement) => void;
  onImageFailure?: (image: HTMLImageElement, retry: HTMLButtonElement) => void;
  url: string;
  error?: string;
};

export type ComicTrackSpread = {
  anchor: number;
  slice?: ComicSlice;
  pages: ComicTrackPage[];
};

export type ComicTrackView = {
  previous: ComicTrackSpread | null;
  current: ComicTrackSpread | null;
  next: ComicTrackSpread | null;
  direction: 'ltr' | 'rtl';
  vertical?: boolean;
  guided?: boolean;
  mode: 'single' | 'double';
  imageFit: ComicImageFit;
  zoom: number;
  pageWidth: number;
  pageGap?: 0 | 8 | 16 | 24;
  reducedMotion: boolean;
  error?: string;
};

export type ComicTrackSource = {
  request?: import('../comic-request').ComicRequest;
  getView: () => ComicTrackView;
  prepare: (step: PageStep, signal: AbortSignal) => Promise<boolean>;
  promote: (step: PageStep, signal: AbortSignal) => Promise<void> | void;
  retry: (page: number) => void;
};

type ComicTrackSlot = 'previous' | 'current' | 'next';

function abortError() {
  return new DOMException('The operation was aborted', 'AbortError');
}

function throwIfAborted(signal: AbortSignal) {
  if (signal.aborted) throw abortError();
}

function frameRequest(callback: FrameRequestCallback) {
  if (typeof requestAnimationFrame === 'function') return requestAnimationFrame(callback);
  return setTimeout(() => callback(Date.now()), 16) as unknown as number;
}

function frameCancel(handle: number) {
  if (typeof cancelAnimationFrame === 'function') cancelAnimationFrame(handle);
  else clearTimeout(handle);
}

function now() {
  return typeof performance === 'object' && typeof performance.now === 'function' ? performance.now() : Date.now();
}

function easeOutQuint(value: number) {
  return 1 - Math.pow(1 - value, 5);
}

function spreadKey(spread: ComicTrackSpread | null, view: ComicTrackView, role: ComicTrackSlot) {
  if (!spread) return role === 'current' && view.error ? `error:${view.error}` : 'empty';
  return JSON.stringify({
    anchor: spread.anchor,
    mode: view.mode,
    pages: spread.pages.map((page) => [page.pageIndex, page.url, page.safetyError?.ruleId])
  });
}

/**
 * Persistent three-slot comic track. The source owns page identity; this
 * class only owns presentation, physical direction and deterministic motion.
 */
export class ComicSpreadTrackDriver implements PagedTrackDriver {
  private readonly container: HTMLElement;
  private readonly document: Document;
  private readonly source: ComicTrackSource;
  private readonly viewport: HTMLElement;
  private readonly track: HTMLElement;
  private slots: Record<ComicTrackSlot, HTMLElement>;
  private readonly renderedKeys = new WeakMap<HTMLElement, string>();
  private physicalSign = 1;
  private vertical = false;
  private readonly requests = new Map<HTMLImageElement, { url: string; slot: HTMLElement }>();
  private animationHandle: number | null = null;
  private animationTimeout: ReturnType<typeof setTimeout> | null = null;
  private rejectAnimation: ((reason: unknown) => void) | null = null;
  private removeAnimationAbortListener: (() => void) | null = null;

  constructor(container: HTMLElement, source: ComicTrackSource) {
    const ownerDocument = container.ownerDocument ?? (typeof document === 'object' ? document : null);
    if (!ownerDocument) throw new Error('comic-track-document-unavailable');
    this.container = container;
    this.document = ownerDocument;
    this.source = source;
    this.viewport = this.document.createElement('div');
    this.track = this.document.createElement('div');
    this.slots = {
      previous: this.createSlot('previous'),
      current: this.createSlot('current'),
      next: this.createSlot('next')
    };
    this.viewport.dataset.comicViewport = 'true';
    this.track.dataset.comicTrack = 'true';
    Object.assign(this.viewport.style, {
      height: '100%',
      overflow: 'hidden',
      overscrollBehavior: 'contain',
      position: 'relative',
      width: '100%'
    });
    Object.assign(this.track.style, {
      display: 'flex',
      height: '100%',
      width: '100%'
    });
    this.viewport.append(this.track);
    this.mount();
  }

  getViewportElement() {
    return this.viewport;
  }

  /** Exposed for focused DOM tests and reader diagnostics. */
  getSlotElement(slot: ComicTrackSlot) {
    return this.slots[slot];
  }

  snapshot(): PagedTrackDriverSnapshot {
    const view = this.source.getView();
    return {
      phase: 'idle',
      readingDirection: view.vertical ? 'ltr' : view.direction,
      viewportWidth: this.viewportWidth(),
      hasPrevious: Boolean(view.previous),
      hasNext: Boolean(view.next),
      reducedMotion: view.reducedMotion
    };
  }

  async prepare(step: PageStep, signal: AbortSignal) {
    throwIfAborted(signal);
    const prepared = await this.source.prepare(step, signal);
    throwIfAborted(signal);
    return prepared;
  }

  setLogicalOffset(offsetPx: number) {
    const center = this.viewportWidth();
    this.offset = Math.max(0, Math.min(center * 2, center + offsetPx * this.physicalSign));
  }

  animateTo(target: -1 | 0 | 1, durationMs: number, signal: AbortSignal) {
    this.stopAnimation(abortError());
    throwIfAborted(signal);
    const width = this.viewportWidth();
    const destination = Math.max(0, Math.min(width * 2, width + target * width * this.physicalSign));
    const start = this.offset;
    if (durationMs <= 0 || Math.abs(destination - start) < 0.5) {
      this.offset = destination;
      return Promise.resolve();
    }
    const startedAt = now();
    return new Promise<void>((resolve, reject) => {
      let settled = false;
      this.rejectAnimation = reject;
      const abort = () => this.stopAnimation(abortError());
      signal.addEventListener('abort', abort, { once: true });
      this.removeAnimationAbortListener = () => signal.removeEventListener('abort', abort);
      const finish = () => {
        if (settled) return;
        settled = true;
        if (this.animationHandle !== null) frameCancel(this.animationHandle);
        this.animationHandle = null;
        if (this.animationTimeout !== null) clearTimeout(this.animationTimeout);
        this.animationTimeout = null;
        this.removeAnimationAbortListener?.();
        this.removeAnimationAbortListener = null;
        this.rejectAnimation = null;
        this.offset = destination;
        resolve();
      };
      const tick = () => {
        if (signal.aborted) {
          abort();
          return;
        }
        const progress = Math.min(1, (now() - startedAt) / durationMs);
        this.offset = start + (destination - start) * easeOutQuint(progress);
        if (progress >= 1) finish();
        else this.animationHandle = frameRequest(tick);
      };
      this.animationTimeout = setTimeout(finish, durationMs + 96);
      this.animationHandle = frameRequest(tick);
    });
  }

  async promote(step: PageStep, signal: AbortSignal) {
    throwIfAborted(signal);
    await this.source.promote(step, signal);
    throwIfAborted(signal);
    this.rotateSlots(step);
    this.render(this.source.getView());
    this.recenter(true);
  }

  recenter(resetVerticalToStart = false) {
    this.stopAnimation(abortError());
    this.offset = this.viewportWidth();
    const current = this.slots.current;
    if (resetVerticalToStart) {
      current.scrollLeft = Math.max(0, (current.scrollWidth - current.clientWidth) / 2);
      current.scrollTop = 0;
    }
  }

  cancel() {
    this.stopAnimation(abortError());
  }

  render(view = this.source.getView()) {
    this.mount();
    this.vertical = Boolean(view.vertical);
    const touchAction = view.guided || view.zoom > 1 ? 'none' : this.vertical ? 'pan-x' : 'pan-y';
    Object.assign(this.container.style, { display: 'block', overflow: 'hidden', touchAction });
    this.viewport.style.touchAction = touchAction;
    this.track.style.flexDirection = this.vertical ? 'column' : 'row';
    const direction = this.vertical ? 'ltr' : view.direction;
    this.physicalSign = direction === 'rtl' ? -1 : 1;
    this.orderSlots(direction);
    this.renderSlot('current', view.current, view);
    this.renderSlot('previous', view.previous, view);
    this.renderSlot('next', view.next, view);
    for (const [image, request] of this.requests) {
      if (image.parentElement?.parentElement?.parentElement !== request.slot) {
        releaseComicImage(image);
        this.requests.delete(image);
      }
    }
    this.prioritizeCurrent();
  }

  /** A jump must not compete with speculative transfers. Keep placeholders
   * mounted for swipes and start neighbours after the current spread settles. */
  private prioritizeCurrent() {
    let waiting = false;
    for (const [image, { url, slot }] of this.requests) {
      if (slot !== this.slots.current) continue;
      loadComicImage(image, url, 'high', this.source.request);
      if (!image.dataset.comicSettled && (!image.complete || !image.naturalWidth)) waiting = true;
    }
    if (!waiting) {
      for (const [image, { url, slot }] of this.requests) {
        if (slot !== this.slots.current) loadComicImage(image, url, 'low', this.source.request);
      }
    }
  }

  reset() {
    this.cancel();
    for (const image of this.requests.keys()) releaseComicImage(image);
    this.requests.clear();
    this.renderedKeys.delete(this.slots.previous);
    this.renderedKeys.delete(this.slots.current);
    this.renderedKeys.delete(this.slots.next);
    this.slots.previous.replaceChildren();
    this.slots.current.replaceChildren();
    this.slots.next.replaceChildren();
    this.mount();
    this.recenter();
  }

  destroy() {
    this.reset();
    this.viewport.remove();
  }

  private mount() {
    if (this.viewport.parentElement !== this.container) this.container.append(this.viewport);
  }

  private createSlot(role: ComicTrackSlot) {
    const slot = this.document.createElement('div');
    slot.dataset.comicSpreadSlot = role;
    Object.assign(slot.style, {
      alignItems: 'stretch',
      boxSizing: 'border-box',
      display: 'flex',
      flex: '0 0 100%',
      height: '100%',
      minWidth: '100%',
      overflow: 'hidden',
      scrollSnapAlign: 'center',
      width: '100%'
    });
    return slot;
  }

  private get offset() {
    return this.vertical ? this.viewport.scrollTop : this.viewport.scrollLeft;
  }

  private set offset(value: number) {
    this.viewport.scrollLeft = this.vertical ? 0 : value;
    this.viewport.scrollTop = this.vertical ? value : 0;
  }

  private viewportWidth() {
    if (this.vertical) return Math.max(1, this.viewport.clientHeight || this.container.clientHeight || 1);
    return Math.max(1, this.viewport.clientWidth || this.container.clientWidth || 1);
  }

  private orderSlots(direction: 'ltr' | 'rtl') {
    const left = direction === 'rtl' ? this.slots.next : this.slots.previous;
    const right = direction === 'rtl' ? this.slots.previous : this.slots.next;
    if (!this.track.children.length) {
      this.track.append(left, this.slots.current, right);
      return;
    }
    // Rotate only the off-screen slot. Re-appending all three interrupts
    // painting of the image that has just slid into view.
    if (this.track.children[0] === right) this.track.append(right);
    if (this.track.children[0] !== left) this.track.prepend(left);
  }

  private rotateSlots(step: PageStep) {
    const previous = this.slots.previous;
    const current = this.slots.current;
    const next = this.slots.next;
    this.slots = step === 1
      ? { previous: current, current: next, next: previous }
      : { previous: next, current: previous, next: current };
    (Object.keys(this.slots) as ComicTrackSlot[]).forEach((role) => {
      this.slots[role].dataset.comicSpreadSlot = role;
    });
  }

  private renderSlot(role: ComicTrackSlot, spread: ComicTrackSpread | null, view: ComicTrackView) {
    const slot = this.slots[role];
    slot.dataset.comicSpreadSlot = role;
    if (spread) slot.dataset.comicSpreadAnchor = String(spread.anchor);
    else delete slot.dataset.comicSpreadAnchor;
    const magnified = role === 'current' && view.zoom > 1;
    slot.style.overflow = magnified ? 'auto' : 'hidden';
    // Browser touch-action negotiation stops at the first scroll container.
    slot.style.background = view.guided ? 'black' : '';
    slot.style.color = view.guided ? 'white' : '';
    slot.style.touchAction = view.guided || magnified ? 'none' : view.vertical ? 'pan-x' : 'pan-y';
    const key = spreadKey(spread, view, role);
    const existing = this.renderedKeys.get(slot) === key ? slot.children[0] as HTMLElement | undefined : undefined;
    const previous = existing ? [] : Array.from(slot.children[0]?.children ?? []) as HTMLElement[];
    if (!existing) slot.replaceChildren();
    this.renderedKeys.set(slot, key);
    if (!spread && !(view.error && role === 'current')) return;
    const frame = existing ?? this.document.createElement('div');
    if (role === 'current') frame.dataset.comicView = 'true';
    else delete frame.dataset.comicView;
    Object.assign(frame.style, {
      alignItems: 'center',
      boxSizing: 'border-box',
      display: 'flex',
      flex: 'none',
      gap: `${view.pageGap ?? 0}px`,
      height: `${view.zoom * 100}%`,
      justifyContent: 'center',
      margin: 'auto',
      maxWidth: `${view.pageWidth * view.zoom}px`,
      overflow: 'visible',
      width: `${view.zoom * 100}%`
    });
    const pages = spread?.pages ?? [];
    const slice = spread?.slice ?? 'whole';
    const layoutMode = view.mode === 'double' && pages.length === 2 ? 'double' : 'single';
    const arrangeImage = (slot: HTMLElement, image: HTMLImageElement, page: ComicTrackPage) => {
      slot.dataset.comicSlice = slice;
      slot.dataset.comicTrim = String(Boolean(page.trimMargins));
      slot.dataset.comicFit = view.imageFit;
      Object.assign(image.style, comicImageSizing(view.imageFit, layoutMode));
      applyComicRegion(slot, image, Boolean(page.trimMargins), slice, false, view.imageFit === 'original');
    };
    if (existing) {
      pages.forEach((page, index) => {
        const image = frame.children[index]?.children[0];
        if (!page.safetyError && image) arrangeImage(frame.children[index] as HTMLElement, image as HTMLImageElement, page);
      });
      return;
    }
    if (view.error && role === 'current' && !spread?.pages.length) {
      const message = this.document.createElement('div');
      message.setAttribute('role', 'alert');
      message.textContent = view.error;
      message.style.color = '#ef4444';
      frame.append(message);
    } else {
      pages.forEach((page, index) => {
        // A URL changes only on the failed side of a retried spread.
        const retained = previous[index];
        if (retained && page.url && retained.dataset.sourceUrl === page.url
          && retained.dataset.comicPageIndex === String(page.pageIndex) && previous.length === pages.length) {
          if (retained.children[0]) arrangeImage(retained, retained.children[0] as HTMLImageElement, page);
          frame.append(retained);
          return;
        }
        const pageSlot = this.document.createElement('div');
        pageSlot.dataset.sourceUrl = page.url;
        pageSlot.dataset.comicPageIndex = String(page.pageIndex);
        const sizing = comicPageSlotSizing(layoutMode);
        Object.assign(pageSlot.style, {
          alignItems: 'center',
          boxSizing: 'border-box',
          display: 'flex',
          flex: sizing.flex,
          height: '100%',
          justifyContent: layoutMode === 'double' ? (index === 0 ? 'flex-end' : 'flex-start') : 'center',
          maxWidth: sizing.maxWidth,
          minWidth: '0',
          overflow: 'hidden',
          position: 'relative',
          width: sizing.width
        });
        const locale = normalizeLocale(this.document.documentElement.lang);
        const image = this.document.createElement('img');
        const placeholder = this.document.createElement('div');
        placeholder.dataset.comicPagePlaceholder = String(page.pageIndex);
        placeholder.setAttribute('role', 'status');
        placeholder.textContent = translateMessage(locale, '加载中');
        Object.assign(placeholder.style, {
          alignItems: 'center',
          display: 'flex',
          height: '100%',
          justifyContent: 'center',
          opacity: '0.7',
          padding: '24px',
          position: 'absolute',
          inset: '0'
        });
        if (page.safetyError) {
          placeholder.dataset.readerSafetyRuleId = page.safetyError.ruleId;
          placeholder.dataset.readerSafetyErrorCode = page.safetyError.code;
          placeholder.setAttribute('role', 'alert');
          placeholder.textContent = translateMessage(locale, comicSafetyPlaceholderMessage(page.safetyError.code));
          placeholder.style.flexDirection = 'column';
          addPageIssueAction(placeholder, page.titles, page.pageIndex, () => page.safetyError!.code);
          pageSlot.append(placeholder);
          frame.append(pageSlot);
          return;
        }
        image.alt = translateMessage(locale, '第 {value0} 页', { value0: page.pageIndex + 1 });
        image.decoding = 'async';
        image.draggable = false;
        image.style.visibility = 'hidden';
        arrangeImage(pageSlot, image, page);
        const cleanup = () => {
          image.removeEventListener('load', handleLoad);
          image.removeEventListener('error', handleError);
        };
        const handleLoad = () => {
          cleanup();
          if (!this.requests.has(image)) return;
          image.dataset.comicSettled = 'true';
          this.prioritizeCurrent();
          applyComicRegion(pageSlot, image, pageSlot.dataset.comicTrim === 'true', pageSlot.dataset.comicSlice as ComicSlice, false, pageSlot.dataset.comicFit === 'original');
          page.onImageReady?.(page.pageIndex, image);
          image.style.visibility = 'visible';
          placeholder.remove();
        };
        const handleError = () => {
          cleanup();
          if (!this.requests.has(image)) return;
          image.dataset.comicSettled = 'true';
          this.prioritizeCurrent();
          const failure = this.document.createElement('div');
          failure.setAttribute('role', 'alert');
          const message = this.document.createElement('p');
          message.textContent = translateMessage(locale, '本页加载失败');
          const retry = this.document.createElement('button');
          retry.type = 'button';
          retry.textContent = translateMessage(locale, '重试第 {value0} 页', { value0: page.pageIndex + 1 });
          retry.className = 'mt-2 min-h-11 rounded-xl bg-stone-500/15 px-4';
          page.onImageFailure?.(image, retry);
          retry.addEventListener('click', () => this.source.retry(page.pageIndex), { once: true });
          failure.append(message, retry);
          addPageIssueAction(failure, page.titles, page.pageIndex, () => image.dataset.comicError ?? 'COMIC_PAGE_DECODE_FAILED');
          placeholder.replaceChildren(failure);
        };
        image.addEventListener('load', handleLoad, { once: true });
        image.addEventListener('error', handleError, { once: true });
        pageSlot.append(image, placeholder);
        this.requests.set(image, { url: page.url, slot });
        frame.append(pageSlot);
      });
    }
    slot.append(frame);
  }

  private stopAnimation(reason: unknown) {
    if (this.animationHandle !== null) frameCancel(this.animationHandle);
    this.animationHandle = null;
    if (this.animationTimeout !== null) clearTimeout(this.animationTimeout);
    this.animationTimeout = null;
    this.removeAnimationAbortListener?.();
    this.removeAnimationAbortListener = null;
    const reject = this.rejectAnimation;
    this.rejectAnimation = null;
    reject?.(reason);
  }
}
