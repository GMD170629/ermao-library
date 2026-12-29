import { READER_PDF_STRIP, READER_PDF_CROP, type ReaderPreferences } from '@shuku/reader-core';
import { ContinuousOffsetIndex } from './continuous-layout';
import { pdfPageScale } from './pdf-render-budget';

export type PdfCropBox = Readonly<{ left: number; top: number; right: number; bottom: number }>;

// Only a bounded stretch of the document needs native scroll coordinates. As the
// reader approaches either end we shift this stretch around the same visible page.
// This avoids both per-page DOM and browsers' maximum scroll height on long PDFs.
export class PdfStripLayout {
  private first = 1;
  private offsets = new ContinuousOffsetIndex([]);
  private readonly measured = new Map<number, number>();
  private readonly span = 256;
  constructor(readonly count: number, readonly viewport: number, private estimate: number, page: number) {
    this.recenter(page);
  }

  recenter(page: number) {
    const margin = READER_PDF_STRIP.windowMaxPages;
    if (this.offsets.length && (page - this.first >= margin || this.first === 1)
      && (this.first + this.offsets.length - page > margin || this.first + this.offsets.length > this.count)) return;
    this.first = Math.max(1, Math.min(this.count - this.span + 1, page - Math.floor(this.span / 2)));
    this.offsets = new ContinuousOffsetIndex(Array.from({ length: Math.min(this.count, this.span) },
      (_, index) => (this.measured.get(this.first + index) ?? this.estimate) + READER_PDF_STRIP.pageGap));
  }

  setHeight(page: number, height: number) {
    const size = Math.max(1, height);
    this.measured.set(page, size);
    this.offsets.set(page - this.first, size + READER_PDF_STRIP.pageGap);
  }

  height(page: number) {
    return this.measured.get(page) ?? this.estimate;
  }

  private get inset() {
    return this.first === 1 ? Math.max(0, (this.viewport - this.height(1)) / 2) : 0;
  }
  top(page: number) {
    return this.inset + this.offsets.prefix(page - this.first);
  }
  get total() {
    const end = this.first + this.offsets.length > this.count ? Math.max(0, (this.viewport - this.height(this.count)) / 2) : 0;
    return this.inset + this.offsets.total() - READER_PDF_STRIP.pageGap + end;
  }
  get maxScroll() { return Math.max(0, this.total - this.viewport); }
  pageAt(line: number) {
    return this.first + this.offsets.indexAtOffset(line - this.inset + READER_PDF_STRIP.pageGap / 2);
  }

  /** Reading page first, then other visible sheets, then one adjacent page on either side. */
  pages(page: number, scrollTop: number) {
    const first = Math.max(1, this.pageAt(scrollTop) - 1);
    const end = scrollTop + this.viewport;
    const boundary = this.pageAt(end);
    const last = this.top(boundary) >= end ? boundary : Math.min(this.count, boundary + 1);
    const result = [page];
    for (let delta = 1; result.length < READER_PDF_STRIP.windowMaxPages; delta++) {
      if (page + delta > last && page - delta < first) break;
      if (page + delta <= last) result.push(page + delta);
      if (page - delta >= first && result.length < READER_PDF_STRIP.windowMaxPages) result.push(page - delta);
    }
    return result;
  }
}

export function detectPdfCropBox(pixels: Uint8ClampedArray, width: number, height: number): PdfCropBox | null {
  if (width <= 0 || height <= 0 || pixels.length < width * height * 4) return null;
  const { whiteThreshold, marginFraction, minimumAreaFraction, paddingPixels: padding } = READER_PDF_CROP;
  let left = width;
  let top = height;
  let right = -1;
  let bottom = -1;
  for (let y = 0; y < height; y += 1) {
    for (let x = 0; x < width; x += 1) {
      const offset = (y * width + x) * 4;
      if ((pixels[offset] ?? 255) > whiteThreshold && (pixels[offset + 1] ?? 255) > whiteThreshold && (pixels[offset + 2] ?? 255) > whiteThreshold) continue;
      left = Math.min(left, x);
      top = Math.min(top, y);
      right = Math.max(right, x);
      bottom = Math.max(bottom, y);
    }
  }
  const contentArea = right >= left && bottom >= top ? (right - left + 1) * (bottom - top + 1) : 0;
  const marginDetected = left > width * marginFraction || top > height * marginFraction
    || right + 1 < width * (1 - marginFraction) || bottom + 1 < height * (1 - marginFraction);
  if (contentArea <= width * height * minimumAreaFraction || !marginDetected) return null;
  return {
    left: Math.max(0, left - padding) / width,
    top: Math.max(0, top - padding) / height,
    right: Math.min(width, right + padding + 1) / width,
    bottom: Math.min(height, bottom + padding + 1) / height
  };
}

type PdfSettings = ReaderPreferences['pdf'];
export type PdfMagnification = Pick<PdfSettings, 'fit' | 'zoom'>;
export type PdfPoint = Readonly<{ x: number; y: number }>;

// The cropped paper might be much narrower than the viewport at whole-page fit.
// Keep the old fit with its multiplier so a second tap can recover the original view.
export function pdfDoubleTapTarget(
  previous: PdfMagnification | null,
  pageWidth: number, pageHeight: number, containerWidth: number, containerHeight: number
): PdfMagnification {
  if (Math.abs(pageWidth - containerWidth) > 1) return { fit: 'width', zoom: 1 };
  if (previous) {
    const scale = pdfPageScale({ pageWidth, pageHeight, containerWidth, containerHeight, ...previous });
    if (Math.abs(pageWidth * scale - containerWidth) > 1) return previous;
  }
  return { fit: 'width', zoom: 2 };
}

export function rotatePdfPoint({ x, y }: PdfPoint, angle: number): PdfPoint {
  switch ((angle + 360) % 360) {
    case 90: return { x: 1 - y, y: x };
    case 180: return { x: 1 - x, y: 1 - y };
    case 270: return { x: y, y: 1 - x };
    default: return { x, y };
  }
}

/** Convert the focus through the original sheet so adjusting one margin does not move the text. */
export function pdfFocusAfterLayout(center: PdfPoint, from: PdfCropBox, to: PdfCropBox, angle: number): PdfPoint {
  const point = rotatePdfPoint({
    x: from.left + center.x * (from.right - from.left),
    y: from.top + center.y * (from.bottom - from.top)
  }, angle);
  return {
    x: Math.max(0, Math.min(1, (point.x - to.left) / (to.right - to.left))),
    y: Math.max(0, Math.min(1, (point.y - to.top) / (to.bottom - to.top)))
  };
}

/** Both the sample and manual margins refer to the intrinsically oriented page. */
export function pdfCropBox(settings: PdfSettings, detected: PdfCropBox | null): PdfCropBox {
  const box = settings.cropMargins === 'manual' ? {
    left: settings.cropLeft / 100, top: settings.cropTop / 100,
    right: 1 - settings.cropRight / 100, bottom: 1 - settings.cropBottom / 100
  } : settings.cropMargins === 'auto' ? detected : null;
  if (!box) return { left: 0, top: 0, right: 1, bottom: 1 };
  const a = rotatePdfPoint({ x: box.left, y: box.top }, settings.rotation);
  const b = rotatePdfPoint({ x: box.right, y: box.bottom }, settings.rotation);
  return {
    left: Math.min(a.x, b.x), top: Math.min(a.y, b.y),
    right: Math.max(a.x, b.x), bottom: Math.max(a.y, b.y)
  };
}

// Each axis is either centered by auto margins or scrollable. Preserve the
// actual point under the fingers as the page crosses that threshold.
export function pdfFocusAt(scroll: number, touch: number, page: number, viewport: number) {
  return Math.max(0, Math.min(1, (scroll + touch - Math.max(0, viewport - page) / 2) / page));
}

export function pdfScrollFor(focus: number, touch: number, page: number, viewport: number) {
  return Math.max(0, Math.min(page - viewport, page * focus - touch));
}
