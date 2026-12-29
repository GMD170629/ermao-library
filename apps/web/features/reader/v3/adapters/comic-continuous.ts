import { addPageIssueAction, loadComicImage, releaseComicImage } from './comic-page-image';
import { applyComicRegion } from './comic-image-region';
import { comicImageSizing, comicSafetyPlaceholderMessage } from './comic-model';
import type { ComicTrackPage } from './comic-track';
import { normalizeLocale } from '../../../../i18n/config';
import { translateMessage } from '../../../../i18n/messages';
import { continuousItemAtReadingLine } from './continuous-layout';
import { bindScrollBoundaryInput, createScrollViewportPlan } from './scroll-page-turn';

export type ComicContinuousView = {
  currentPage: number;
  offset?: number;
  pageCount: number;
  zoom: number;
  pageWidth: number;
  stripInset?: number;
  stripGap?: number;
  pages: ComicTrackPage[];
};

type ComicPageSlot = {
  element: HTMLElement;
  contentKey: string;
  image: HTMLImageElement | null;
  loaded: boolean;
};

function pageHeight(page: ComicTrackPage, availableWidth: number, viewportHeight: number) {
  const width = typeof page.width === 'number' && page.width > 0 ? page.width : null;
  const height = typeof page.height === 'number' && page.height > 0 ? page.height : null;
  if (width && height) return Math.max(1, Math.round(availableWidth * height / width));
  return Math.max(240, Math.round(viewportHeight * 0.9));
}

/** The locator uses an image-relative reading line. Display progress includes
 * the visible viewport so that the last screen can reach 100%. */
export function comicScrollPosition(top: number, height: number, viewport: number) {
  const extent = height > viewport && viewport > 0 ? 1 - viewport / height : 0;
  const withinPage = extent ? Math.max(0, Math.min(1, top / height)) : 0;
  const metrics = { current: top, maximum: height - viewport, viewport };
  const forward = createScrollViewportPlan(metrics, 'next');
  return {
    withinPage,
    step(direction: -1 | 1) {
      const step = direction > 0 ? forward : createScrollViewportPlan(metrics, 'previous');
      return !extent || step.atBoundary ? null : step.target / height;
    },
    progress(index: number, count: number) {
      if (!extent) return count <= 1 ? 1 : index / (count - 1);
      return (index + (forward.atBoundary ? 1 : Math.min(1, withinPage / extent))) / Math.max(1, count);
    }
  };
}

export class ComicContinuousController {
  private readonly container: HTMLElement;
  private readonly root: HTMLElement;
  private readonly document: Document;
  private readonly onCurrentPage: (page: number, offset: number) => void;
  private readonly onRetryPage: (page: number) => void;
  private readonly slots = new Map<number, ComicPageSlot>();
  private readonly preloadObserver: IntersectionObserver | null;
  private currentPage = 0;
  private programmaticTop: number | null = null;
  private currentOffset = 0;
  private viewportPage?: HTMLElement;
  private viewportPageTop = 0;
  private marker?: HTMLDivElement;
  private markerTimer?: ReturnType<typeof setTimeout>;
  private autoRemainder = 0;
  private readonly input = new AbortController();

  constructor(
    container: HTMLElement,
    onCurrentPage: (page: number, offset: number) => void,
    onRetryPage: (page: number) => void,
    private readonly onMeasurement: () => void,
    private readonly request?: import('../comic-request').ComicRequest,
    onBoundary?: (forward: boolean) => void
  ) {
    this.container = container;
    this.document = container.ownerDocument;
    this.onCurrentPage = onCurrentPage;
    this.onRetryPage = onRetryPage;
    this.root = this.document.createElement('div');
    this.root.dataset.comicContinuous = 'true';
    Object.assign(this.root.style, {
      display: 'none',
      height: '100%',
      overflowX: 'hidden',
      overflowY: 'auto',
      overflowAnchor: 'none',
      overscrollBehavior: 'contain',
      position: 'relative',
      scrollBehavior: 'auto',
      width: '100%'
    });
    this.root.addEventListener('scroll', this.handleScroll, { passive: true });
    if (onBoundary) bindScrollBoundaryInput(this.root, this.input.signal, () => ({ root: this.root }), onBoundary);
    container.append(this.root);
    const IntersectionObserverConstructor = this.document.defaultView?.IntersectionObserver
      ?? globalThis.IntersectionObserver;
    const ImageElementConstructor = this.document.defaultView?.HTMLImageElement;
    this.preloadObserver = typeof IntersectionObserverConstructor === 'function'
      && typeof ImageElementConstructor === 'function'
      ? new IntersectionObserverConstructor((entries, observer) => {
          entries.forEach((entry) => {
            if (!entry.isIntersecting || !(entry.target instanceof ImageElementConstructor)) return;
            const image = entry.target;
            image.loading = 'eager';
            if (image.dataset.comicUrl) loadComicImage(image, image.dataset.comicUrl,
              image.parentElement?.dataset.comicContinuousPage === String(this.currentPage) ? 'high' : 'low', this.request);
            image.dataset.comicContinuousPreloaded = 'true';
            observer.unobserve(image);
          });
        }, {
          root: this.root,
          rootMargin: '200% 0px',
          threshold: 0
        })
      : null;
  }

  setEnabled(enabled: boolean, guidedPage?: number) {
    if (this.root.parentElement !== this.container) this.container.append(this.root);
    this.root.style.display = enabled ? 'block' : 'none';
    if (!enabled && this.slots.size) {
      clearTimeout(this.markerTimer);
      this.marker?.remove();
      // A temporary focus on this page must preserve the exact visible line, even across a gap.
      // Release the strip as soon as a different physical page is selected.
      if (guidedPage === this.currentPage) return;
      for (const slot of this.slots.values()) releaseComicImage(slot.image);
      this.viewportPage = undefined;
      this.slots.clear();
      this.root.replaceChildren();
      this.preloadObserver?.disconnect();
    }
  }

  render(view: ComicContinuousView) {
    const hadSlots = this.slots.size > 0;
    const anchor = this.slots.get(view.currentPage)?.element;
    const previousWidth = anchor?.style.width;
    const previousHeight = anchor?.offsetHeight;
    const previousTop = anchor?.offsetTop;
    this.currentPage = view.currentPage;
    this.root.dataset.comicContinuousCurrent = String(view.currentPage);
    this.root.style.paddingBlock = '0px';
    const viewportWidth = Math.max(1, this.root.clientWidth || this.container.clientWidth);
    const viewportHeight = this.root.clientHeight;
    const availableWidth = Math.max(1, Math.round(Math.min(view.pageWidth, viewportWidth - 2 * (view.stripInset ?? 0)) * view.zoom));
    const widthChanged = previousWidth !== `${availableWidth}px`;
    this.root.style.overflowX = availableWidth > viewportWidth ? 'auto' : 'hidden';
    const knownPages = new Set(view.pages.map((page) => page.pageIndex));
    for (const [page, slot] of this.slots) {
      if (knownPages.has(page)) continue;
      if (slot.image) this.preloadObserver?.unobserve(slot.image);
      releaseComicImage(slot.image);
      slot.element.remove();
      this.slots.delete(page);
    }
    view.pages.forEach((page) => {
      const slot = this.slotFor(page.pageIndex);
      slot.element.style.maxWidth = 'none';
      slot.element.style.width = `${availableWidth}px`;
      slot.element.style.marginInline = 'auto';
      slot.element.style.marginBlockEnd = page.pageIndex === view.pages.at(-1)?.pageIndex ? '0px' : `${view.stripGap ?? 0}px`;
      this.renderSlot(slot, page);
      if (!slot.loaded) slot.element.style.minHeight = `${pageHeight(page, availableWidth, viewportHeight)}px`;
      if (slot.element.parentElement !== this.root) this.root.append(slot.element);
    });
    if (!hadSlots || widthChanged) {
      this.scrollToPage(view.currentPage, view.offset ?? 0);
    } else if (previousHeight !== anchor?.offsetHeight || previousTop !== anchor?.offsetTop) {
      if (this.programmaticTop === null || this.root.scrollTop !== this.programmaticTop) {
        this.preserveViewport();
        return;
      }
      this.scrollToPage(view.currentPage, view.offset ?? 0);
    }
  }

  scrollToPage(page: number, offsetRatio = 0) {
    const target = this.slots.get(page)?.element;
    if (!target) return;
    this.currentPage = page;
    this.currentOffset = offsetRatio;
    this.root.dataset.comicContinuousCurrent = String(page);
    const image = this.slots.get(page)?.image;
    if (image?.dataset.comicUrl) {
      loadComicImage(image, image.dataset.comicUrl, 'high', this.request);
    }
    this.alignReadingLine(target);
  }

  private alignReadingLine(target: HTMLElement) {
    // A backwards turn may request the bottom before the image is measured.
    const extent = Math.max(0, target.offsetHeight - this.root.clientHeight);
    const offset = Math.min(this.currentOffset * target.offsetHeight, extent);
    const top = Math.max(0, target.offsetTop + offset);
    if (this.root.scrollTop !== top) this.root.scrollTop = top;
    this.programmaticTop = this.root.scrollTop;
    this.viewportPage = target;
    this.viewportPageTop = target.offsetTop;
  }

  private preserveViewport() {
    const page = this.viewportPage;
    if (!page) return;
    const shift = page.offsetTop - this.viewportPageTop;
    this.viewportPageTop = page.offsetTop;
    if (shift) this.root.scrollTop += shift;
  }

  zoomSurface() {
    const page = this.slots.get(this.currentPage)?.element;
    return page ? { viewport: this.root, frame: page } : null;
  }

  offsetForProgress(page: number, fraction: number) {
    const slot = this.slots.get(page);
    if (fraction === 1 && slot && !slot.loaded) return 1;
    const height = slot?.element.offsetHeight ?? 0;
    return height > this.root.clientHeight ? fraction * (height - this.root.clientHeight) / height : 0;
  }

  position(page: number, offset: number) {
    const height = this.slots.get(page)?.element.offsetHeight ?? 0;
    return comicScrollPosition(offset * height, height, this.root.clientHeight);
  }

  stepOffset(page: number, offset: number, step: -1 | 1): number | null {
    return this.position(page, offset).step(step);
  }

  automaticState() {
    const slot = this.slots.get(this.currentPage);
    if (slot?.loaded) return 'ready';
    return slot?.element.querySelector('[role="alert"]') ? 'failed' : 'waiting';
  }

  scrollAutomatically(distance: number) {
    if (this.root.scrollTop + this.root.clientHeight >= this.root.scrollHeight - 1) return false;
    const delta = distance + this.autoRemainder;
    const before = this.root.scrollTop;
    this.programmaticTop = null;
    this.root.scrollTop += delta;
    this.autoRemainder = delta - (this.root.scrollTop - before);
    return true;
  }

  turnTo(page: number, offsetRatio: number, step: -1 | 1) {
    const previousTop = this.root.scrollTop;
    this.scrollToPage(page, offsetRatio);
    const distance = Math.abs(this.root.scrollTop - previousTop);
    const overlap = this.root.clientHeight - distance;
    if (distance < 1 || overlap < 1 || !this.container.isConnected) return;
    const line = this.marker ??= this.document.createElement('div');
    line.dataset.comicReadingLine = 'true';
    line.setAttribute('aria-hidden', 'true');
    Object.assign(line.style, {
      position: 'absolute', pointerEvents: 'none', left: '0', right: '0', height: '2px',
      top: `${step > 0 ? overlap : distance}px`, background: 'var(--shuku-reader-accent, #c56a29)', opacity: '.65'
    });
    this.container.append(line);
    clearTimeout(this.markerTimer);
    this.markerTimer = setTimeout(() => line.remove(), 650);
  }

  destroy() {
    this.input.abort();
    clearTimeout(this.markerTimer);
    this.marker?.remove();
    for (const slot of this.slots.values()) releaseComicImage(slot.image);
    this.root.removeEventListener('scroll', this.handleScroll);
    this.preloadObserver?.disconnect();
    this.slots.clear();
    this.root.remove();
  }

  private slotFor(page: number) {
    const existing = this.slots.get(page);
    if (existing) return existing;
    const element = this.document.createElement('section');
    element.dataset.comicContinuousPage = String(page);
    Object.assign(element.style, {
      alignItems: 'center',
      display: 'flex',
      justifyContent: 'center',
      overflow: 'visible',
      position: 'relative',
      width: '100%'
    });
    const slot = { element, contentKey: '', image: null, loaded: false };
    this.slots.set(page, slot);
    return slot;
  }

  private renderSlot(slot: ComicPageSlot, page: ComicTrackPage) {
    slot.element.dataset.comicTrim = String(Boolean(page.trimMargins));
    const contentKey = page.safetyError
      ? `blocked:${page.safetyError.ruleId}`
      : page.url
        ? `ready:${page.url}`
        : page.error
          ? `failed:${page.error}`
          : 'placeholder';
    if (slot.contentKey !== contentKey) {
      if (slot.image) this.preloadObserver?.unobserve(slot.image);
      releaseComicImage(slot.image);
      slot.contentKey = contentKey;
      slot.image = null;
      slot.loaded = false;
      delete slot.element.dataset.comicContinuousLoaded;
      if (page.safetyError) {
        this.renderFailure(
          slot,
          page.pageIndex,
          translateMessage(
            normalizeLocale(this.document.documentElement.lang),
            comicSafetyPlaceholderMessage(page.safetyError.code)
          ),
          false, page
        );
        slot.element.dataset.readerSafetyRuleId = page.safetyError.ruleId;
        slot.element.dataset.readerSafetyErrorCode = page.safetyError.code;
      } else if (page.url) {
        const image = this.document.createElement('img');
        image.alt = translateMessage(normalizeLocale(this.document.documentElement.lang), '第 {value0} 页', { value0: page.pageIndex + 1 });
        image.decoding = 'async';
        image.loading = 'lazy';
        image.addEventListener('load', () => {
          if (slot.image !== image) return;
          this.preloadObserver?.unobserve(image);
          slot.loaded = true;
          slot.element.dataset.comicContinuousLoaded = 'true';
          slot.element.style.minHeight = '0px';
          applyComicRegion(slot.element, image, slot.element.dataset.comicTrim === 'true', 'whole', true);
          // Keep the logical anchor when intrinsic image heights replace the placeholders above it.
          if (page.pageIndex <= this.currentPage && this.root.style.display !== 'none') {
            const anchor = this.slots.get(this.currentPage)?.element;
            if (!anchor) return;
            if (this.programmaticTop !== null && this.root.scrollTop === this.programmaticTop) {
              this.alignReadingLine(anchor);
            } else {
              this.preserveViewport();
            }
            if (page.pageIndex === this.currentPage) this.onMeasurement();
          }
        }, { once: true });
        image.addEventListener('error', () => {
          if (slot.image !== image) return;
          this.preloadObserver?.unobserve(image);
          slot.loaded = false;
          delete slot.element.dataset.comicContinuousLoaded;
          this.renderFailure(slot, page.pageIndex, translateMessage(
            normalizeLocale(this.document.documentElement.lang),
            '本页加载失败'
          ), true, page);
        }, { once: true });
        slot.image = image;
        image.dataset.comicUrl = page.url;
        slot.element.replaceChildren(image);
        const current = this.currentPage === page.pageIndex;
        if (current || !this.preloadObserver || !page.url.includes('imageVariant=data-saver')) {
          loadComicImage(image, page.url, current ? 'high' : 'low', this.request);
        }
        this.preloadObserver?.observe(image);
      } else if (page.error) {
        this.renderFailure(slot, page.pageIndex, page.error);
      } else {
        slot.element.replaceChildren();
      }
    }
    if (slot.image) {
      // Continuous comics have one vertical reading line.  Keep the persisted
      // fit preference available to the view model, but apply the canonical
      // width-fit rule to every image in the stream.
      Object.assign(slot.image.style, comicImageSizing('width'));
      slot.image.style.transform = '';
      slot.image.style.transformOrigin = '';
      if (slot.image.complete && slot.image.naturalWidth > 0) {
        slot.loaded = true;
        slot.element.dataset.comicContinuousLoaded = 'true';
        slot.element.style.minHeight = '0px';
        applyComicRegion(slot.element, slot.image, Boolean(page.trimMargins), 'whole', true);
      }
    }
  }

  private renderFailure(slot: ComicPageSlot, page: number, messageText: string, retryable = true, meta?: ComicTrackPage) {
    const failure = this.document.createElement('div');
    failure.setAttribute('role', 'alert');
    const message = this.document.createElement('p');
    message.textContent = messageText;
    failure.append(message);
    if (retryable) {
      const retry = this.document.createElement('button');
      retry.type = 'button';
      retry.textContent = translateMessage(normalizeLocale(this.document.documentElement.lang), '重试第 {value0} 页', { value0: page + 1 });
      retry.className = 'mt-2 min-h-11 rounded-xl bg-stone-500/15 px-4';
      if (slot.image) meta?.onImageFailure?.(slot.image, retry);
      retry.addEventListener('click', () => this.onRetryPage(page));
      failure.append(retry);
    }
    addPageIssueAction(failure, meta?.titles, page, () => meta?.safetyError?.code ?? slot.image?.dataset.comicError ?? 'COMIC_PAGE_DECODE_FAILED');
    slot.element.replaceChildren(failure);
  }

  private readonly handleScroll = () => {
    const { scrollTop, scrollHeight, clientHeight } = this.root;
    if (!clientHeight || this.root.style.display === 'none') return;
    if (this.programmaticTop !== null && Math.abs(this.programmaticTop - scrollTop) < 1) return;
    this.programmaticTop = null;
    const pages = this.root.children as HTMLCollectionOf<HTMLElement>;
    const index = scrollHeight > clientHeight && scrollTop + clientHeight >= scrollHeight - 1
      ? pages.length - 1
      : continuousItemAtReadingLine(pages, scrollTop, clientHeight);
    const page = Number(pages[index]?.dataset.comicContinuousPage);
    if (!Number.isFinite(page)) return;
    const item = pages[index];
    // Progress can already refer to the next page while the previous one is still visible.
    this.viewportPage = item.offsetTop <= scrollTop
      ? item : pages[continuousItemAtReadingLine(pages, scrollTop, clientHeight, 0)];
    this.viewportPageTop = this.viewportPage.offsetTop;
    const offset = comicScrollPosition(scrollTop - item.offsetTop, item.offsetHeight, clientHeight).withinPage;
    if (page === this.currentPage && Math.abs(offset - this.currentOffset) < Number.EPSILON) return;
    this.currentPage = page;
    this.currentOffset = offset;
    this.root.dataset.comicContinuousCurrent = String(page);
    this.onCurrentPage(page, offset);
  };
}
