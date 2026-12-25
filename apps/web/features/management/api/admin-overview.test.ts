import assert from 'node:assert/strict';
import test from 'node:test';
import { resourceTotal, summarizeLibraries, fileSize } from '../model/admin-overview';
import {
  fetchLibraryStorage, fetchLibrarySummary
} from './admin-overview';
import { AdminAccessDenied } from '@/lib/management-api';

const now = '2026-12-21T04:30:00Z';
const library = {
  id: 'lib', name: '自然 & Science', enabled: true, mode: 'VOLUMES', books: 2, added: 1,
  formats: [{ format: 'CBZ', count: 5 }], lastScan: now, scanState: 'SUCCEEDED', scanTaskId: 'scan'
};

test('overview aggregates volumes separately', async (context) => {
  const { signal } = new AbortController();
  const sources = [
    library,
    { ...library, id: 'other', books: 3, added: 0, formats: [{ format: 'EPUB', count: 2 }, { format: 'CBZ', count: 1 }] }
  ];
  context.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    assert.equal(url, '/api/management/library/summary');
    assert.equal(init.signal, signal);
    assert.equal(init.cache, 'no-store');
    return Response.json({ ok: true, data: sources });
  });
  const result = await fetchLibrarySummary(signal);
  assert.equal(resourceTotal(result[0]), 5);
  assert.deepEqual(summarizeLibraries(result), { books: 5, resources: 8, added: 1, formats: [['CBZ', 6], ['EPUB', 2]] });
});

test('offline disks are different from zero free space and units use the active locale', async (context) => {
  const row = { id: 'lib', name: 'test', sizeBytes: 1024, files: 2, disk: null };
  const data = [row, { ...row, id: 'full', disk: { totalBytes: 1024, freeBytes: 0 } }];
  context.mock.method(globalThis, 'fetch', async () => Response.json({ ok: true, data }));
  assert.deepEqual(await fetchLibraryStorage(new AbortController().signal), data);
  assert.equal(fileSize(1024 ** 3 * 1.5, 'en-US'), '1.5 GiB');
  assert.equal(fileSize(0, 'zh-CN'), '0 B');
});

test('malformed responses and a revoked role never appear as an empty library', async (context) => {
  const { signal } = new AbortController();
  const responses = [
    [{ ...library, added: 3 }], [{ ...library, scanTaskId: null }],
    [{ id: 'lib', name: 'test', files: 1, sizeBytes: 5, disk: { totalBytes: 0, freeBytes: 1 } }]
  ];
  context.mock.method(globalThis, 'fetch', async () => responses.length
    ? Response.json({ ok: true, data: responses.shift() }) : new Response(null, { status: 403 }));
  const invalid = /INVALID_LIBRARY_ADMIN_DATA/;
  await assert.rejects(fetchLibrarySummary(signal), invalid);
  await assert.rejects(fetchLibrarySummary(signal), invalid);
  await assert.rejects(fetchLibraryStorage(signal), invalid);
  await assert.rejects(fetchLibrarySummary(signal), AdminAccessDenied);
});
