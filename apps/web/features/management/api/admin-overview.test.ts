import assert from 'node:assert/strict';
import test from 'node:test';
import { catalogHref } from '../model/admin-catalog';
import { issueCount, overviewFilters, resourceTotal, summarizeLibraries, fileSize } from '../model/admin-overview';
import {
  fetchChanges, fetchIssueCounts, fetchIssues, fetchLibraryStorage, fetchLibrarySummary
} from './admin-overview';
import { AdminAccessDenied } from '@/lib/management-api';

const now = '2026-12-21T04:30:00Z';
const library = {
  id: 'lib', name: '自然 & Science', enabled: true, mode: 'VOLUMES', books: 2, added: 1,
  formats: [{ format: 'CBZ', count: 5 }], lastScan: now, scanState: 'SUCCEEDED', scanTaskId: 'scan'
};

test('overview aggregates volumes separately and preserves library filters, even with URL characters', async (context) => {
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
  const filters = { libraryId: '书库+1&2', kind: 'scan', days: '0', p: 2 };
  const href = new URL(catalogHref('changes', filters), 'https://example.test');
  assert.deepEqual(overviewFilters(href.searchParams), { libraryId: filters.libraryId, kind: 'scan', days: '0', page: 2, issue: undefined });
  assert.equal(catalogHref('issues', { libraryId: '', issue: undefined, p: 1 }), '/settings/issues');
  assert.deepEqual(overviewFilters(new URLSearchParams('p=-1&kind=bad&issue=constructor&days=NaN')),
    { libraryId: '', kind: 'all', issue: undefined, days: '30', page: 1 });
});

test('issues and changes request a single scoped page without leaking stale filters', async (context) => {
  const { signal } = new AbortController();
  const paths: string[] = [];
  const row = { id: 'scan', libraryName: '书库', at: now, title: null };
  const responses = [
    { failed: 2, unreadable: 1, author: 0, cover: 1, review: 0 },
    { items: [row], kind: 'import', hasMore: false },
    { items: [{ ...row, kind: 'scan_failed', author: null }], hasMore: true }
  ];
  context.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    paths.push(url);
    assert.equal(init.signal, signal);
    return Response.json({ ok: true, data: responses.shift() });
  });
  const counts = await fetchIssueCounts(signal, 'lib&2');
  assert.equal(issueCount(counts, 'import'), 2);
  assert.deepEqual((await fetchIssues(signal, 'lib&2', 'import', 2)).items, [row]);
  const changes = await fetchChanges(signal, '', 'scan', '0', 1);
  assert.equal(changes.hasMore, true);
  assert.equal(changes.items[0].id, 'scan');
  assert.deepEqual(paths, [
    '/api/management/library/issue-counts?libraryId=lib%262',
    '/api/management/library/issues?libraryId=lib%262&kind=import&page=2',
    '/api/management/library/changes?kind=scan&days=0&page=1'
  ]);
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
    { items: [], hasMore: false, kind: 'author' },
    { items: [{ id: 'x', libraryName: 'lib', title: null, author: null, kind: 'scanned', at: 'invalid' }], hasMore: false },
    { failed: 0, review: 1, unreadable: -1, author: 0, cover: 0 },
    [{ id: 'lib', name: 'test', files: 1, sizeBytes: 5, disk: { totalBytes: 0, freeBytes: 1 } }]
  ];
  context.mock.method(globalThis, 'fetch', async () => responses.length
    ? Response.json({ ok: true, data: responses.shift() }) : new Response(null, { status: 403 }));
  const invalid = /INVALID_LIBRARY_ADMIN_DATA/;
  await assert.rejects(fetchLibrarySummary(signal), invalid);
  await assert.rejects(fetchLibrarySummary(signal), invalid);
  await assert.rejects(fetchIssues(signal, '', 'cover', 1), invalid);
  await assert.rejects(fetchChanges(signal, '', 'all', '30', 1), invalid);
  await assert.rejects(fetchIssueCounts(signal, ''), invalid);
  await assert.rejects(fetchLibraryStorage(signal), invalid);
  await assert.rejects(fetchLibrarySummary(signal), AdminAccessDenied);
});
