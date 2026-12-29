import type { ReaderPreferences } from '@shuku/reader-core';
import { panelAt } from '../../../../generated/comic-panels.mjs';
import type { ComicGuidePosition } from '../../../../lib/reader-device-preferences';
import { comicPanelsForImage } from './comic-image-region';

type Point = NonNullable<ComicGuidePosition['point']>;

export type ComicGuideView = ComicGuidePosition & { count: number };

/** Convert a double tap in a cropped, paired, or continuous view to the unsplit source. */
export function comicSourcePoint(container: HTMLElement, x: number, y: number) {
  const images = container.querySelectorAll<HTMLImageElement>(
    '[data-comic-view="true"] [data-comic-page-index] img, [data-comic-continuous-page] img'
  );
  for (const image of images) {
    const slot = image.parentElement;
    if (!slot || !image.naturalWidth || !image.naturalHeight) continue;
    const bounds = slot.getBoundingClientRect();
    if (x < bounds.left || x > bounds.right || y < bounds.top || y > bounds.bottom) continue;
    const frame = image.getBoundingClientRect();
    const scale = Math.min(frame.width / image.naturalWidth, frame.height / image.naturalHeight);
    if (scale <= 0) continue;
    const px = 0.5 + (x - frame.left - frame.width / 2) / (image.naturalWidth * scale);
    const py = 0.5 + (y - frame.top - frame.height / 2) / (image.naturalHeight * scale);
    const page = Number(slot.dataset.comicPageIndex ?? slot.dataset.comicContinuousPage);
    if (Number.isSafeInteger(page) && px >= 0 && px <= 1 && py >= 0 && py <= 1) {
      return { page, point: { x: px, y: py } };
    }
  }
}

/** The adapter owns physical pages and transfers. Only the current decoded image is framed here. */
export class ComicGuide {
  private image?: HTMLImageElement;
  private frame?: HTMLElement;
  private transition?: Animation;
  private panels: Float64Array = new Float64Array(0);
  private layout = '';
  private overview = false;
  private point?: Point;
  private index: number;
  private page: number;

  constructor(page: number, index = 0, point?: Point) {
    this.page = page;
    this.index = index;
    this.point = point;
  }

  private get focus() {
    if (this.point || this.panels.length <= 4) return this.point;
    const i = this.index * 4;
    return { x: (this.panels[i] + this.panels[i + 2]) / 2, y: (this.panels[i + 1] + this.panels[i + 3]) / 2 };
  }

  get view(): ComicGuideView {
    return { page: this.page, index: this.index, count: this.panels.length / 4, point: this.focus };
  }

  canStep(step: number) {
    const next = this.index + step;
    return next >= 0 && next < this.panels.length / 4;
  }

  step(step: number) {
    this.point = undefined;
    this.index += step;
    this.overview = false;
  }

  seek(page: number, last = false) {
    this.clear();
    this.page = page;
    this.index = last ? -1 : 0;
    this.point = undefined;
    this.panels = new Float64Array(0);
  }

  clear() {
    this.transition?.cancel();
    this.frame?.remove();
    this.frame = undefined;
    this.overview = false;
    if (this.image) Object.assign(this.image.style, {
      position: '', left: '', top: '', width: '', height: '', maxWidth: '', maxHeight: '',
      transform: '', transformOrigin: '', clipPath: ''
    });
    this.image = undefined;
    this.layout = '';
  }

  present(slot: HTMLElement, comic: ReaderPreferences['comic'], reducedMotion: boolean, animate = false) {
    const image = slot.querySelector<HTMLImageElement>('[data-comic-page-index="' + this.page + '"] img');
    if (!image?.naturalWidth || !image.naturalHeight || !slot.clientWidth || !slot.clientHeight) return;
    const rtl = comic.direction === 'rtl';
    const spreadRtl = image.naturalWidth > image.naturalHeight
      ? comic.widePageMode === 'whole' ? rtl : comic.widePageMode === 'rtl' : null;
    const ratio = slot.clientWidth * image.naturalHeight / (slot.clientHeight * image.naturalWidth);
    const layout = [rtl, spreadRtl, ratio].join('/');
    if (image !== this.image || this.layout !== layout) {
      this.point = this.focus;
      this.clear();
      this.image = image;
      this.layout = layout;
      this.panels = comicPanelsForImage(image, rtl, spreadRtl, ratio);
      if (this.point) this.index = panelAt(this.panels, this.point.x, this.point.y);
      else if (this.index < 0 || this.index >= this.panels.length / 4) this.index = this.panels.length / 4 - 1;
    }
    this.position(animate && !reducedMotion);
  }

  peek(show: boolean, reducedMotion: boolean) {
    if (this.overview === show || !this.image) return;
    this.overview = show;
    this.position(!reducedMotion);
  }

  private position(animate: boolean) {
    const image = this.image;
    const slot = image?.parentElement;
    if (!image || !slot) return;
    const { naturalWidth: w, naturalHeight: h } = image;
    const i = this.index * 4;
    const l = this.panels[i], t = this.panels[i + 1], r = this.panels[i + 2], b = this.panels[i + 3];
    const [left, top, right, bottom] = this.overview ? [0, 0, 1, 1] : [l, t, r, b];
    const scale = Math.min(slot.clientWidth / (w * (right - left)), slot.clientHeight / (h * (bottom - top)));
    const dx = (slot.clientWidth - (left + right) * w * scale) / 2;
    const dy = (slot.clientHeight - (top + bottom) * h * scale) / 2;
    const transform = 'translate(' + dx + 'px,' + dy + 'px) scale(' + scale + ')';
    const clipPath = 'inset(' + [top, 1 - right, 1 - bottom, left].map(v => v * 100 + '%').join(' ') + ')';
    const previous = animate && image.style.transform ? getComputedStyle(image) : null;
    const before = previous && { transform: previous.transform, clipPath: previous.clipPath };
    this.transition?.cancel();
    Object.assign(image.style, {
      position: 'absolute', left: '0', top: '0', width: w + 'px', height: h + 'px', maxWidth: 'none',
      maxHeight: 'none', transformOrigin: '0 0', transform, clipPath
    });
    if (before && image.animate) {
      this.transition = image.animate([before, { transform, clipPath }], { duration: 240, easing: 'ease-in-out' });
    }
    this.frame?.remove();
    if (this.overview) {
      this.frame = image.ownerDocument.createElement('div');
      this.frame.dataset.comicOverview = 'true';
      Object.assign(this.frame.style, {
        position: 'absolute', pointerEvents: 'none', border: '2px solid white', boxShadow: '0 0 0 100vmax #0008',
        left: dx + l * w * scale + 'px', top: dy + t * h * scale + 'px',
        width: (r - l) * w * scale + 'px', height: (b - t) * h * scale + 'px'
      });
      slot.append(this.frame);
    }
  }
}
