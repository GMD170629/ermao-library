import assert from 'node:assert/strict';
import test from 'node:test';
import series from '../../../../../packages/reader-contracts/fixtures/reader-volume-order-v1.json';
import { bookContentRanks, rememberBookContentOrder, type BookContentEntry } from '../../books/model/book-contents';
import { adjacentVolume, compareReadingOrder, readingVolumes } from './reader-volume-order';
import type { ReaderBootstrap, ReaderResource } from './api';

test('volume order uses full indices, includes extras and preserves backwards navigation', () => {
  const volumes = series.entries.slice().sort(compareReadingOrder).map((row) => ({
    ...row, resourceCompleted: row.id === 'fraction'
  } as ReaderResource));
  assert.deepEqual(volumes.map((row) => row.id), series.order);
  const skip = { skipRead: true, skipDuplicates: true };
  assert.equal(adjacentVolume(volumes, 1, true, skip)?.id, 'ten');
  assert.equal(adjacentVolume(volumes, 4, false, skip)?.id, 'fraction');
  assert.equal(adjacentVolume(volumes, 5, true, skip)?.id, 'extra-b');
  assert.equal(adjacentVolume(volumes, 0, false), undefined);
  assert.equal(adjacentVolume(volumes, volumes.length - 1, true), undefined);
  assert.equal(adjacentVolume(volumes, -1, true), undefined);
});

test('detail pages break ties only within each volume number and stay scoped to their book and reader', () => {
  for (const [index, ids] of series.detailPages.entries()) {
    rememberBookContentOrder('reader', 'name-desc', {
      bookId: 'book', currentSourceNodeId: null, pageSize: 3, page: index + 1,
      entries: ids.map((resourceId) => ({ resourceId } as BookContentEntry))
    });
  }
  const bootstrap = {
    book: { id: 'book' }, readerType: 'comic', userId: 'reader',
    availableResources: series.entries.map((row) => ({ ...row, readerType: 'comic', bookId: 'book' }))
  } as ReaderBootstrap;
  const ordered = readingVolumes(bootstrap, bookContentRanks('reader', 'book'));
  assert.deepEqual(ordered.map((row) => row.id), series.detailOrder);
  assert.equal(bookContentRanks('reader', 'other').size, 0);
  assert.equal(bookContentRanks('other', 'book').size, 0);
});
