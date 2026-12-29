import assert from 'node:assert/strict';
import test from 'node:test';
import { READER_PDF_TEXT } from '@shuku/reader-core';
import sample from '../../../../../../packages/reader-contracts/fixtures/pdf-reader-v1.json';
import { pdfAnchorTarget, pdfDisplayRect, pdfSourceRect, pdfTextAnchor, type PdfRect } from './pdf-text';
import { pdfSpeechRanges } from './pdf-text-layer';

const { anchor, invalidRects } = sample.text;
const { edition, locator } = anchor;

test('PDF text anchors use the shared physical page, signed-in edition and strict normalized rectangles', () => {
  const read = (value: typeof anchor | Parameters<typeof pdfAnchorTarget>[0]) => pdfAnchorTarget(value, edition, 5);
  const target = read(anchor);
  assert.deepEqual(target, { page: 2, quote: '潮水\n退去', rects: locator.locations.pdfRects });
  assert.deepEqual(pdfTextAnchor(edition, 2, 2, '潮水\n退去', target!.rects), anchor);
  for (const pdfRects of [...invalidRects, [[0, Number.NaN, 1, 1]], [[0, 0.18, Infinity, 1]],
    [[0.6, 0.18, 0.5, 0.21]], Array(READER_PDF_TEXT.maxRects + 1).fill(locator.locations.pdfRects[0])]) {
    assert.equal(read({ ...anchor, locator: { ...locator, locations: { ...locator.locations, pdfRects } } }), null);
  }
  assert.equal(read({ ...anchor, edition: 'different' }), null);
  assert.equal(read({ ...anchor, spine: 2 }), null);
  assert.equal(read({ ...anchor, offset: -1 }), null);
  assert.equal(read({ ...anchor, offset: null })?.page, 2);
  assert.equal(pdfAnchorTarget(anchor, edition, 1), null);
  assert.equal(pdfAnchorTarget(anchor, edition, 5, '另一段文字'), null);
  assert.equal(pdfAnchorTarget(anchor, edition, 5, locator.text.highlight)?.page, 2);
  assert.equal(read({ ...anchor, locator: { ...locator, href: 'elsewhere.pdf' } }), null);
  assert.equal(read({ ...anchor, locator: { ...locator, locations: { ...locator.locations, progression: 0.1 } } }), null);
});

test('a quote cannot lose a surrogate or silently truncate the interactive selection', () => {
  const rectangles: PdfRect[] = [[0.1, 0.15, 0.5, 0.21]];
  const long = '文'.repeat(READER_PDF_TEXT.maxQuoteUnits - 2) + '🌊';
  assert.equal(pdfAnchorTarget(pdfTextAnchor(edition, 2, null, long, rectangles), edition, 2)?.quote, long);
  for (const invalid of [' ', 'x' + long, long.slice(0, -1), '\uDC00']) {
    assert.throws(() => pdfTextAnchor(edition, 2, null, invalid, rectangles), RangeError);
  }
  const whole = '前' + long;
  const parts = Array.from(pdfSpeechRanges(whole));
  assert.equal(parts.map((item) => item.quote).join(''), whole);
  assert.equal(parts[1].quote, '🌊');
  assert.equal(parts[0].end, parts[1].start);
});

test('all user rotations map each quoted line through asymmetrical crop and zoom back to the intrinsic page', () => {
  const crop = { left: 0.07, top: 0.1, right: 0.97, bottom: 0.89 };
  const bounds = { left: -387, top: 211, width: 1931, height: 745 } as DOMRectReadOnly;
  for (const angle of [0, 90, 180, 270]) for (const original of locator.locations.pdfRects as PdfRect[]) {
    const [left, top, right, bottom] = pdfDisplayRect(original, crop, angle);
    const result = pdfSourceRect(bounds, {
      left: bounds.left + left * bounds.width, top: bounds.top + top * bounds.height,
      right: bounds.left + right * bounds.width, bottom: bounds.top + bottom * bounds.height
    } as DOMRectReadOnly, crop, angle);
    assert.ok(result);
    original.forEach((value, i) => assert.ok(Math.abs(result[i] - value) < 1e-10));
  }
});
