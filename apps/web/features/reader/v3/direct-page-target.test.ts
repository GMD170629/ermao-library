import assert from 'node:assert/strict';
import test from 'node:test';
import { pdfChapterTargets, requestedPdfPage } from './direct-page-target';

test('PDF direct page targets accept only bounded positive integers', () => {
  assert.equal(requestedPdfPage('7', 20), 7);
  assert.equal(requestedPdfPage('0', 20), null);
  assert.equal(requestedPdfPage('7.5', 20), null);
  assert.equal(requestedPdfPage('21', 20), null);
  assert.equal(requestedPdfPage('7', null), 7);
});

test('PDF contents jump to the chapter destination, not its order in the list', () => {
  const units = ['#page=2', '#page=7', '#page=7', '#page=18'].map((href, index) => ({
    id: String(index), index, title: 'Section ' + index, href, assetId: null,
    startMs: null, endMs: null, durationMs: null, metadata: {}
  }));
  const targets = pdfChapterTargets(units, 12);
  assert.deepEqual(targets.map(item => [item.navigationKey, item.index]), [['0', 2], ['1', 7], ['2', 7]]);
});
