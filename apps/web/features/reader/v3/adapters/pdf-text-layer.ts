import type { TextLayer } from 'pdfjs-dist/legacy/build/pdf.mjs';
import type { SelectionExcerpt } from '../text-search';
import { pdfSourceRect, pdfTextAnchor, pdfQuoteLimit, type PdfSheet, type PdfRect } from './pdf-text';

type Run = { node: Text; start: number; end: number };
export type PdfTextIndex = { text: string; runs: Run[] };

/** The SDK places runs in content order, with separate BRs for end-of-line.
 * Tagged artifacts such as decorative headers do not belong to the reading text. */
export function pdfTextIndex(layer?: TextLayer | null): PdfTextIndex {
  let text = '';
  const runs: Run[] = [];
  for (const span of layer?.textDivs ?? []) {
    const node = span.firstChild;
    if (!node || node.nodeType !== 3 || !node.textContent || span.closest('.markedContent[aria-hidden="true"]')) continue;
    const start = text.length;
    text += node.textContent;
    runs.push({ node: node as Text, start, end: text.length });
    if (span.nextElementSibling?.tagName === 'BR') text += '\n';
  }
  return { text, runs };
}

function firstIntersecting(runs: Run[], offset: number) {
  let low = 0;
  let high = runs.length;
  while (low < high) {
    const mid = (low + high) >>> 1;
    if (runs[mid].end <= offset) low = mid + 1;
    else high = mid;
  }
  return low;
}

// A line can contain many PDF text objects. Join contiguous portions of a
// baseline, never the white space separating columns or distinct lines.
function adjoining(a: DOMRectReadOnly, b: DOMRectReadOnly, vertical: boolean) {
  const line = vertical ? Math.min(a.width, b.width) : Math.min(a.height, b.height);
  const overlapX = Math.min(a.right, b.right) - Math.max(a.left, b.left);
  const overlapY = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
  return (vertical ? overlapX : overlapY) > line / 2 && (vertical ? overlapY : overlapX) >= -line / 2;
}

function pdfTextBoxes(sheet: PdfSheet, index: PdfTextIndex, start: number, end: number) {
  const { wrapper, cropBox, settings } = sheet;
  const bounds = wrapper.getBoundingClientRect();
  const range = wrapper.ownerDocument.createRange();
  const lines: { bounds: DOMRectReadOnly; start: number; end: number }[] = [];
  for (let i = firstIntersecting(index.runs, start); i < index.runs.length; i++) {
    const run = index.runs[i];
    if (run.start >= end) break;
    const from = Math.max(start, run.start);
    const to = Math.min(end, run.end);
    // pdf.js inserts synthetic space runs that can span an entire column gutter.
    if (!index.text.slice(from, to).trim()) continue;
    range.setStart(run.node, from - run.start);
    range.setEnd(run.node, to - run.start);
    for (const rect of range.getClientRects()) {
      if (!rect.width || !rect.height) continue;
      const line = lines.at(-1);
      if (line && adjoining(line.bounds, rect, settings.rotation % 180 !== 0)) {
        const last = line.bounds;
        line.end = to;
        const left = Math.min(last.left, rect.left);
        const top = Math.min(last.top, rect.top);
        line.bounds = new DOMRectReadOnly(left, top, Math.max(last.right, rect.right) - left,
          Math.max(last.bottom, rect.bottom) - top);
      } else lines.push({ bounds: rect, start: from, end: to });
    }
  }
  return lines.flatMap((line) => {
    const rect = pdfSourceRect(bounds, line.bounds, cropBox, settings.rotation);
    return rect ? [{ start: line.start, end: line.end, rect }] : [];
  });
}

export function pdfTextRects(sheet: PdfSheet, index: PdfTextIndex, start: number, end: number): PdfRect[] {
  return pdfTextBoxes(sheet, index, start, end).map(line => line.rect);
}

export function pdfSelection(
  sheet: PdfSheet & { textLayer: TextLayer | null }, range: Range, edition: string, chapter: string
): SelectionExcerpt | null {
  const index = pdfTextIndex(sheet.textLayer);
  let start = -1;
  let end = 0;
  for (const run of index.runs) {
    if (!range.intersectsNode(run.node)) continue;
    if (start < 0) start = run.start + (range.startContainer === run.node ? range.startOffset : 0);
    end = range.endContainer === run.node ? run.start + range.endOffset : run.end;
  }
  if (start < 0 || end <= start) return null;
  const raw = index.text.slice(start, end);
  const quote = raw.trim();
  if (!quote) return null;
  if (quote.length > pdfQuoteLimit) throw new RangeError('PDF_TEXT_ANCHOR_INVALID');
  start += raw.length - raw.trimStart().length;
  const rects = pdfTextRects(sheet, index, start, start + quote.length);
  if (!rects.length) return null;
  const anchor = pdfTextAnchor(edition, sheet.number, start, quote, rects);
  const { left, top, right, bottom } = range.getBoundingClientRect();
  return { chapter, quote, anchor, rect: { left, top, right, bottom } };
}

export function* pdfSpeechRanges(text: string) {
  const segmenter = typeof Intl.Segmenter === 'function' ? new Intl.Segmenter(undefined, { granularity: 'sentence' }) : null;
  const parts = segmenter?.segment(text) ?? [{ segment: text, index: 0 }];
  for (const part of parts) {
    const phrase = part.segment.trim();
    const start = part.index + part.segment.length - part.segment.trimStart().length;
    for (let i = 0; i < phrase.length;) {
      let end = Math.min(phrase.length, i + pdfQuoteLimit);
      if (end < phrase.length && /[\uD800-\uDBFF]/.test(phrase[end - 1])) end--;
      yield { start: start + i, end: start + end, quote: phrase.slice(i, end) };
      i = end;
    }
  }
}

// PDF.js may join columns separated by a synthetic space into one text line.
// Measure the ink runs before segmentation. Preserve authored order unless
// both sides of a gutter have overlapping, multi-line blocks.
export function pdfSpeechLines(sheet: PdfSheet, index: PdfTextIndex, previous: ReadonlySet<string>) {
  const lines: { start: number; text: string; rect: PdfRect }[] = [];
  const margins = new Set<string>();
  let lastEnd = 0;
  for (const run of pdfTextBoxes(sheet, index, 0, index.text.length)) {
    // Bidi text can have more than one client rectangle for a single run.
    const offset = Math.max(lastEnd, run.start);
    if (run.end <= offset) continue;
    lastEnd = run.end;
    const source = index.text.slice(offset, run.end);
    const text = source.trim();
    if (!text) continue;
    const start = offset + source.length - source.trimStart().length;
    const { rect } = run;
    if (rect[3] <= 0.09 || rect[1] >= 0.91) {
      const key = (rect[1] < 0.5 ? 't' : 'b') + text.replace(/[\s\p{Nd}]/gu, '');
      margins.add(key);
      if (previous.has(key) || /^[–—-]?\s*(?:page\s*|第\s*)?\d+(?:\s*(?:\/|of)\s*\d+)?\s*页?\s*[–—-]?$/iu.test(text)) continue;
    }
    lines.push({ start, text, rect });
  }
  const side = ({ rect }: typeof lines[number]) => rect[2] <= 0.49 ? -1 : rect[0] >= 0.51 ? 1 : 0;
  for (let first = 0; first < lines.length;) {
    let end = first;
    while (end < lines.length && side(lines[end])) end++;
    if (end - first >= 4) {
      const left = { rows: [] as typeof lines, top: 1, bottom: 0 };
      const right = { rows: [] as typeof lines, top: 1, bottom: 0 };
      for (let i = first; i < end; i++) {
        const line = lines[i];
        const column = side(line) < 0 ? left : right;
        column.rows.push(line);
        column.top = Math.min(column.top, line.rect[1]);
        column.bottom = Math.max(column.bottom, line.rect[3]);
      }
      if (left.rows.length >= 2 && right.rows.length >= 2 && left.bottom > right.top && right.bottom > left.top) {
        let at = first;
        for (const line of left.rows) lines[at++] = line;
        for (const line of right.rows) lines[at++] = line;
      }
    }
    first = end + 1;
  }
  return { lines, margins };
}
