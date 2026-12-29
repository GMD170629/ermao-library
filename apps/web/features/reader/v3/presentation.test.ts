import assert from 'node:assert/strict';
import test from 'node:test';
import { applyPdfPaperRgba, changeReaderSetting, DEFAULT_READER_PREFERENCES, effectivePdfPaper, normalizeReaderPreferences } from '@shuku/reader-core';
import pdfReader from '../../../../../packages/reader-contracts/fixtures/pdf-reader-v1.json';
import { PdfStripLayout } from './adapters/pdf-layout';
import { locationProgress, preferencesToReaderSettings, readerSettingsToPreferences } from './presentation';

test('round trips the complete book-scoped preference snapshot', () => {
  const settings = preferencesToReaderSettings(DEFAULT_READER_PREFERENCES);
  assert.deepEqual(readerSettingsToPreferences(settings), DEFAULT_READER_PREFERENCES);
});

test('PDF paper, horizontal lock and continuous layout survive a partial update and presentation round trip', () => {
  const defaults = normalizeReaderPreferences({ pdf: { rotation: 270, cropLeft: 7 } });
  assert.equal(defaults.pdf.flow, 'paged');
  assert.equal(defaults.pdf.paper, 'auto');
  assert.equal(effectivePdfPaper(defaults.pdf.paper, 'warm'), 'original');
  assert.equal(effectivePdfPaper(defaults.pdf.paper, 'night'), 'dark');
  assert.equal(effectivePdfPaper(defaults.pdf.paper, 'black'), 'dark');
  assert.equal(effectivePdfPaper('original', 'night'), 'original');
  assert.equal(effectivePdfPaper('warm', 'black'), 'warm');
  assert.equal(defaults.pdf.preserveColors, true);
  const layout = changeReaderSetting(changeReaderSetting(defaults, 'pdfFlow', 'continuous'), 'pdfLockHorizontal', 'true');
  const paper = changeReaderSetting(changeReaderSetting(layout, 'pdfPaper', 'dark'), 'pdfPreserveColors', 'false');
  const settings = preferencesToReaderSettings(paper);
  assert.deepEqual(readerSettingsToPreferences(settings).pdf, { ...defaults.pdf,
    flow: 'continuous', paper: 'dark', preserveColors: false, lockHorizontal: true });
});

test('PDF page paper transforms match native scans, text backgrounds and saturated illustrations', () => {
  for (const variant of ['rgb', 'dark', 'warm', 'mono'] as const) {
    const pixels = new Uint8ClampedArray(pdfReader.paper.flatMap(({ rgb }) => [...rgb, 255]));
    applyPdfPaperRgba(pixels, variant === 'rgb' ? 'original' : variant === 'mono' ? 'dark' : variant, variant !== 'mono');
    assert.deepEqual([...pixels], pdfReader.paper.flatMap(item => [...item[variant], 255]));
  }
});

test('PDF strip and native readers choose the same physical page on mixed sizes and short first and last pages', () => {
  const { heights, tops, maxScroll, positions, viewport } = pdfReader.strip;
  const strip = new PdfStripLayout(heights.length, viewport, viewport, 1);
  heights.forEach((height, index) => strip.setHeight(index + 1, height));
  assert.deepEqual(heights.map((_, i) => strip.top(i + 1)), tops);
  assert.equal(strip.maxScroll, maxScroll);
  for (const [y, page] of positions) assert.equal(strip.pageAt(y + viewport / 2), page, String(y));
});

test('projects discriminated locations into the existing visual progress model', () => {
  assert.deepEqual(locationProgress({ kind: 'pdf', pageIndex: 2, pageProgression: 0 }, 20, 11), {
    page: 3,
    total: 11,
    percent: 20,
    position: '3',
    label: '第 3 / 11 页'
  });
});

test('never presents the EPUB table of contents as chapters or physical pages', () => {
  assert.deepEqual(locationProgress({
    kind: 'reflowable',
    format: 'epub',
    cfi: 'epubcfi(/6/482!/4/2/8:12)',
    href: 'all-chapters.xhtml#chapter-241',
    spineIndex: 4,
    progression: 0.31
  }, 31, 779), {
    page: 1,
    total: null,
    percent: 31,
    position: 'epubcfi(/6/482!/4/2/8:12)',
    label: '全书 31%'
  });
});

test('projects a reflowable location without inventing layout pages', () => {
  assert.deepEqual(locationProgress({
    kind: 'reflowable',
    format: 'txt',
    cfi: 'epubcfi(/6/8!/4/2:3)',
    progression: 0.72
  }, 72, 200), {
    page: 1,
    total: null,
    percent: 72,
    position: 'epubcfi(/6/8!/4/2:3)',
    label: '全书 72%'
  });
});
