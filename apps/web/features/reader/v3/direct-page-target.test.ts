import assert from 'node:assert/strict';
import test from 'node:test';
import { pdfChapterTargets, requestedPageNumber } from './direct-page-target';

test('PDF direct page targets accept only bounded positive integers', () => {
  assert.equal(requestedPageNumber('7', 20), 7);
  assert.equal(requestedPageNumber('0', 20), null);
  assert.equal(requestedPageNumber('7.5', 20), null);
  assert.equal(requestedPageNumber('21', 20), null);
  assert.equal(requestedPageNumber('7', null), 7);
  for (const value of ['1e1', '0x10', '+2', '1 page', '2147483648', '', null, Number.NaN]) {
    assert.equal(requestedPageNumber(value, null), null);
  }
  assert.equal(requestedPageNumber(1, 0), null);
  assert.equal(requestedPageNumber(1, Number.NaN), null);
});

function unit(href: string | null, index: number, pageNumber?: unknown) {
  return {
    id: String(index), index, title: 'Section ' + index, href, assetId: null,
    startMs: null, endMs: null, durationMs: null, metadata: { pageNumber }
  };
}

test('PDF contents jump to the chapter destination, not its order in the list', () => {
  const units = ['#page=2', '#page=7', '#page=7', '#page=18'].map((href, index) => unit(href, index));
  const targets = pdfChapterTargets(units, 12);
  assert.deepEqual(targets.map(item => [item.navigationKey, item.index]), [['0', 2], ['1', 7], ['2', 7]]);
});

test('PDF accepts numeric legacy page metadata and prioritizes explicit destinations', () => {
  const targets = pdfChapterTargets([
    unit('page-1', 0, 3), unit(null, 1, 4), unit('  #page=02  ', 2, 1),
    unit(null, 3, '2'), unit(null, 4, true), unit('', 5, 2.5), unit(null, 6, 5), unit(null, 7, 0)
  ], 4);
  assert.deepEqual(targets.map(({ navigationKey, index, href }) => [navigationKey, index, href]), [
    ['0', 3, '#page=3'], ['1', 4, '#page=4'], ['2', 2, '#page=2']
  ]);
});

test('invalid PDF fragments never fall back to another metadata page', () => {
  const invalid = ['#page=', '#page=0', '#page=5', '#page=-1', '#page=1junk', '#page=1.5', '#page= 3'];
  assert.deepEqual(pdfChapterTargets(invalid.map((href, index) => unit(href, index, 2)), 4), []);
  assert.deepEqual(pdfChapterTargets([unit('#page=2147483649', 0, 1)], null), []);
});

test('an empty PDF outline stays bounded while the page field reaches the last physical page', () => {
  const pages = 1_000_000;
  assert.deepEqual(pdfChapterTargets([], pages), []);
  assert.deepEqual(pdfChapterTargets([unit('page-1', 0), unit('#page=1000001', 1)], pages), []);
  assert.equal(requestedPageNumber('1000000', pages), pages);
  assert.equal(requestedPageNumber('1000001', pages), null);
});
