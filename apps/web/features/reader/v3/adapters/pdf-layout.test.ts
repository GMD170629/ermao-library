import assert from 'node:assert/strict';
import test from 'node:test';
import fixture from '../../../../../../packages/reader-contracts/fixtures/pdf-reader-v1.json';
import { normalizeReaderPreferences } from '@shuku/reader-core';
import { parsePdfView } from './pdf-view-storage';
import { detectPdfCropBox, PdfStripLayout, pdfCropBox, pdfDoubleTapTarget,
  pdfScrollFor, pdfFocusAt, pdfFocusAfterLayout } from './pdf-layout';

test('PDF continuous mode prioritizes the current page, one neighbor on each side and a bounded visible window', () => {
  const strip = new PdfStripLayout(20, 600, 600, 1);
  assert.deepEqual(strip.pages(5, strip.top(5)), [5, 6, 4]);
  assert.deepEqual(strip.pages(1, 0), [1, 2]);
  assert.deepEqual(strip.pages(20, strip.maxScroll), [20, 19]);
  const narrow = new PdfStripLayout(1_000_000, 600, 30, 999_999);
  assert.equal(narrow.pages(999_999, narrow.maxScroll).length, 7);
  assert.equal(narrow.pageAt(narrow.maxScroll + 300), 1_000_000);
  narrow.recenter(5);
  assert.equal(narrow.pageAt(narrow.top(5) + 15), 5);
});

test('PDF crop analysis returns a normalized reliable content box', () => {
  const width = 20;
  const height = 20;
  const pixels = new Uint8ClampedArray(width * height * 4).fill(255);
  for (let y = 5; y < 15; y += 1) {
    for (let x = 4; x < 16; x += 1) {
      const offset = (y * width + x) * 4;
      pixels[offset] = 20;
      pixels[offset + 1] = 20;
      pixels[offset + 2] = 20;
    }
  }
  assert.deepEqual(detectPdfCropBox(pixels, width, height), { left: 0.1, top: 0.15, right: 0.9, bottom: 0.85 });
});

test('PDF crop analysis preserves the original page when detection is unreliable', () => {
  const blank = new Uint8ClampedArray(10 * 10 * 4).fill(255);
  assert.equal(detectPdfCropBox(blank, 10, 10), null);
});

test('manual crop rotates with page content using the shared margin convention', () => {
  for (const { rotation, box } of fixture.rotations) {
    const { pdf } = normalizeReaderPreferences({ pdf: { cropMargins: 'manual', rotation, ...fixture.manual } });
    const actual = pdfCropBox(pdf, null);
    [actual.left, actual.top, actual.right, actual.bottom].forEach((edge, i) => assert.ok(Math.abs(edge - box[i]) < 1e-9));
  }
});

test('focus zoom follows the finger from a centered page into a panned viewport', () => {
  const focus = pdfFocusAt(0, 300, 400, 800);
  assert.equal(focus, 0.25);
  const offset = pdfScrollFor(focus, 180, 1600, 800);
  assert.equal(offset, 220);
  assert.equal(pdfFocusAt(offset, 180, 1600, 800), focus);
  assert.equal(pdfScrollFor(focus, 180, 400, 800), 0);
});

test('PDF focus follows the same content through asymmetric crop and rotation', () => {
  const full = { left: 0, top: 0, right: 1, bottom: 1 };
  const rotated = { left: 0.1, top: 0.2, right: 0.9, bottom: 1 };
  const point = { x: 0.4, y: 0.3 };
  const focus = pdfFocusAfterLayout(point, full, rotated, 90);
  assert.ok(Math.abs(focus.x - 0.75) < 1e-9);
  assert.ok(Math.abs(focus.y - 0.25) < 1e-9);
  const restored = pdfFocusAfterLayout(focus, rotated, full, -90);
  assert.ok(Math.abs(restored.x - point.x) < 1e-9);
  assert.ok(Math.abs(restored.y - point.y) < 1e-9);
});

test('double tap alternates between the available width and the previous fit and zoom', () => {
  for (const { content, viewport, previous, target } of fixture.doubleTaps) {
    const saved = previous ? normalizeReaderPreferences({ pdf: previous }).pdf : null;
    const view = saved && { fit: saved.fit, zoom: saved.zoom };
    assert.deepEqual(pdfDoubleTapTarget(view, content[0], content[1], viewport[0], viewport[1]), target);
  }
});

test('a local viewport is bound to the exact asset version, not a progress override', () => {
  const value = { revision: 'v3', settings: { cropMargins: 'manual', zoom: 9, cropLeft: 91, cropTop: -1 },
    page: 3, center: { x: 0.2, y: 0.7 }, previous: { fit: 'page', zoom: 1.8 } };
  assert.equal(parsePdfView(value, 'v2'), null);
  assert.equal(parsePdfView({ ...value, center: { x: 1.2, y: 1 } }, 'v3'), null);
  const saved = parsePdfView(value, 'v3');
  assert.equal(saved?.settings.zoom, 5);
  assert.equal(saved?.settings.cropLeft, 40);
  assert.equal(saved?.settings.cropTop, 0);
  assert.deepEqual(saved?.previous, value.previous);
  assert.equal(parsePdfView({ ...value, previous: { fit: 'width', zoom: 8 } }, 'v3')?.previous, null);
});
