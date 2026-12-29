import { READER_PDF_TEXT, type ReaderOpaqueLocator } from '@shuku/reader-core';
import type { TextAnchor } from '../notebook';
import { parseStandardReaderLocator, standardLocatorPosition } from '../../../../lib/reader/v5-locator';
import { rotatePdfPoint, type PdfCropBox } from './pdf-layout';

export type PdfRect = [left: number, top: number, right: number, bottom: number];
export type PdfTextTarget = { page: number; rects: PdfRect[]; quote: string };
export type PdfSheet = { number: number; cropBox: PdfCropBox; settings: { rotation: number }; wrapper: HTMLElement };

export const pdfQuoteLimit = READER_PDF_TEXT.maxQuoteUnits;
const pdfRectLimit = READER_PDF_TEXT.maxRects;

function validRect(value: unknown): value is PdfRect {
  if (!Array.isArray(value) || value.length !== 4) return false;
  const [l, t, r, b] = value;
  return value.every(Number.isFinite) && 0 <= l && l < r && r <= 1 && 0 <= t && t < b && b <= 1;
}

function validQuote(text: unknown): text is string {
  // In unicode mode paired surrogate code units are consumed as one scalar.
  return typeof text === 'string' && text.length <= pdfQuoteLimit && !!text.trim() && !/[\uD800-\uDFFF]/u.test(text);
}

export function pdfLocatorTarget(locator: ReaderOpaqueLocator, count: number): PdfTextTarget | null {
  const item = parseStandardReaderLocator(locator);
  if (!item || item.type !== 'application/pdf' || item.href !== 'publication.pdf') return null;
  const page = standardLocatorPosition(item);
  const rects = item.locations.pdfRects;
  const quote = (locator.text as { highlight?: unknown } | undefined)?.highlight;
  if (!page || page > count || !validQuote(quote) || !Array.isArray(rects) || !rects.length
    || rects.length > pdfRectLimit || !Array.from(rects).every(validRect) || item.locations.progression !== rects[0][1]) return null;
  return { page, rects, quote };
}

export function pdfAnchorTarget(anchor: TextAnchor, edition: string, count: number, expectedQuote?: string) {
  if (!edition || anchor.edition !== edition || !Number.isSafeInteger(anchor.spine) || anchor.spine < 0
    || (anchor.offset !== null && (!Number.isSafeInteger(anchor.offset) || anchor.offset < 0))) return null;
  const target = pdfLocatorTarget(anchor.locator, count);
  return target?.page === anchor.spine + 1 && (expectedQuote === undefined || target.quote === expectedQuote) ? target : null;
}

export function pdfTextAnchor(edition: string, page: number, offset: number | null, quote: string, rects: PdfRect[]): TextAnchor {
  const anchor = {
    edition, spine: page - 1, offset, locator: {
      href: 'publication.pdf', type: 'application/pdf',
      locations: { position: page, progression: rects[0]?.[1], pdfRects: rects },
      text: { highlight: quote }
    }
  };
  if (!pdfAnchorTarget(anchor, edition, page)) throw new RangeError('PDF_TEXT_ANCHOR_INVALID');
  return anchor;
}

function rotated(rect: PdfRect, angle: number): PdfRect {
  const a = rotatePdfPoint({ x: rect[0], y: rect[1] }, angle);
  const b = rotatePdfPoint({ x: rect[2], y: rect[3] }, angle);
  return [Math.min(a.x, b.x), Math.min(a.y, b.y), Math.max(a.x, b.x), Math.max(a.y, b.y)];
}

// CSS dimensions include the displayed crop and any live pinch preview. Only
// the reader rotation is inverted: the PDF's intrinsic orientation is canonical.
export function pdfSourceRect(bounds: DOMRectReadOnly, rect: DOMRectReadOnly, crop: PdfCropBox, angle: number): PdfRect | null {
  const x = (v: number) => Math.min(1, Math.max(0, crop.left + (v - bounds.left) * (crop.right - crop.left) / bounds.width));
  const y = (v: number) => Math.min(1, Math.max(0, crop.top + (v - bounds.top) * (crop.bottom - crop.top) / bounds.height));
  const result = rotated([x(rect.left), y(rect.top), x(rect.right), y(rect.bottom)], -angle);
  return validRect(result) ? result : null;
}

export function pdfDisplayRect(rect: PdfRect, crop: PdfCropBox, angle: number): PdfRect {
  const [l, t, r, b] = rotated(rect, angle);
  return [(l - crop.left) / (crop.right - crop.left), (t - crop.top) / (crop.bottom - crop.top),
    (r - crop.left) / (crop.right - crop.left), (b - crop.top) / (crop.bottom - crop.top)];
}
