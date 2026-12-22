import assert from 'node:assert/strict';
import test from 'node:test';
import { AdminAccessDenied } from '@/lib/management-api';
import { analyticsFilters, bandLabel, readingCounts, sizeBands, trendSummary } from '../model/admin-analytics';
import { catalogHref, resourceFilters } from '../model/admin-catalog';
import { facetBooksHref } from '../model/admin-metadata';
import { fetchFormats, fetchResources } from './admin-catalog';
import { fetchReading, fetchSpace, fetchStats, fetchTrends } from './admin-analytics';

const libraryId = '书库/一 + A&B';
const book = { id: 'b', title: '山海记', author: null, libraryName: '书房' };
const at = '2026-12-01T10:30:05Z';
const points = [0, 1, 1, 2, 0, 0, 1].map((added, i) => ({
  start: '2026-12-0' + (i + 1), added, cumulative: [5, 6, 7, 9, 9, 9, 10][i]
}));
const ranges = [0, 1, 10, 100, 1024];
const bands = sizeBands.map((band, i) => ({
  band, minBytes: ranges[i] * 1024 ** 2, files: i ? 0 : 1, sizeBytes: i ? 0 : 256
}));
const ranking = { total: 0, top: [] };
const reading = { ...book, status: 'READING', progressAt: at, progressPercent: 22.25 };
const ok = (data: unknown) => Response.json({ ok: true, data });

test('analytics filters round-trip scoped URLs and discard invalid calendar days and out-of-bounds values', () => {
  const href = catalogHref('trends', { libraryId, p: 3, period: '7d', bucket: '2024-02-29' });
  const scope = analyticsFilters(new URL(href, 'https://example.test').searchParams);
  assert.deepEqual(scope, { libraryId, p: 3, period: '7d', bucket: '2024-02-29', status: undefined, band: undefined });
  assert.deepEqual(analyticsFilters(new URLSearchParams('p=-1&period=60d&status=all&bucket=2026-02-29&band=bad')),
    { libraryId: '', p: 1, period: '30d', bucket: '', band: undefined, status: undefined });
  const series = new URL(facetBooksHref({ kind: 'SERIES', name: 'A+B', id: 's' }, libraryId), 'https://example.test');
  assert.equal(series.pathname, '/settings/table');
  assert.deepEqual(Object.fromEntries(series.searchParams), {
    libraryId, facetName: 'A+B', facetKind: 'SERIES', facetId: 's', sort: 'series_index'
  });
});

test('analytics requests are scoped, cancellable and keep volume, calendar, actor and file counts distinct', async (context) => {
  const { signal } = new AbortController();
  const requests: URL[] = [];
  context.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    const target = new URL(url, 'https://example.test');
    requests.push(target);
    assert.equal(init.signal, signal);
    assert.equal(init.cache, 'no-store');
    assert.equal(target.searchParams.get('libraryId'), libraryId);
    switch (target.pathname) {
      case '/api/management/library/analytics/stats':
        return ok({ libraries: [{ id: 'a', name: '书房', books: 1 }], formats: [{ format: 'CBZ', count: 3 }],
          authors: ranking, tags: ranking, series: ranking });
      case '/api/management/library/analytics/trends':
        return ok({ previous: 0, selected: points[3].start, points, items: [{ ...book, addedAt: at }] });
      case '/api/management/library/analytics/reading':
        return ok({ libraries: [{ id: 'l1', name: 'A', reading: 1, finished: 3, unread: 2 },
          { id: 'l2', name: 'B', reading: 0, finished: 1, unread: 0 }], items: [reading] });
      case '/api/management/library/analytics/space':
        return ok({ bands, libraries: [{ id: 'a', name: '书房', files: 1, sizeBytes: 256 }], largestBytes: 256,
          items: [{ sourceNodeId: 'f', path: '文档/A&B.pdf', libraryName: '书房', resources: 2, sizeBytes: 256 }] });
      default: throw new Error('Unexpected analytics endpoint');
    }
  });
  const stats = await fetchStats(signal, libraryId);
  assert.equal(stats.libraries[0].books, 1);
  assert.equal(stats.formats[0].count, 3);
  const trends = await fetchTrends(signal, libraryId, '7d', points[3].start, 1);
  assert.deepEqual(trendSummary(trends), { added: 5, difference: 5, peak: 2, active: 4, matching: 2 });
  assert.equal(trendSummary({ ...trends, selected: points[4].start }).matching, 0);
  assert.deepEqual(Object.fromEntries(requests[1].searchParams), {
    libraryId, period: '7d', page: '1', pageSize: '8', bucket: points[3].start, timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone
  });
  const activity = await fetchReading(signal, libraryId, 'READING', 1);
  assert.deepEqual(readingCounts(activity.libraries), { READING: 1, FINISHED: 4, UNREAD: 2, total: 7 });
  assert.equal(activity.items[0].progressPercent, 22.25);
  assert.equal(requests[2].searchParams.get('status'), 'READING');
  const space = await fetchSpace(signal, libraryId, 'xs', 1);
  assert.equal(space.items[0].resources, 2);
  assert.equal(requests[3].searchParams.get('band'), 'xs');
  assert.equal(bandLabel(space.bands, 0, 'en-US'), '< 1 MiB');
  assert.equal(bandLabel(space.bands, 4, 'zh-CN'), '≥ 1 GiB');
});

test('file links keep the exact source node through inventory filters and never embed a file path', async (context) => {
  const sourceNodeId = 'source + A&B';
  const { signal } = new AbortController();
  const href = catalogHref('resources', { libraryId, state: 'readable', sourceNodeId });
  const filters = resourceFilters(new URL(href, 'https://example.test').searchParams);
  const calls: URL[] = [];
  context.mock.method(globalThis, 'fetch', async (value: string) => {
    const url = new URL(value, 'https://example.test');
    calls.push(url);
    return ok(url.pathname.endsWith('resource-formats') ? ['PDF'] : { items: [], hasMore: false });
  });
  await fetchFormats(signal, filters.libraryId, filters.bookId, filters.sourceNodeId);
  await fetchResources(signal, { ...filters, format: 'PDF', p: 2 });
  assert.deepEqual(Object.fromEntries(calls[0].searchParams), { libraryId, sourceNodeId });
  assert.deepEqual(Object.fromEntries(calls[1].searchParams), {
    libraryId, sourceNodeId, state: 'readable', page: '2', format: 'PDF', order: 'recent'
  });
});

test('reject impossible trend, status, size and ranking payloads and preserve access errors', async (context) => {
  const { signal } = new AbortController();
  const values = [
    { previous: 0, selected: null, points: [...points.slice(1), points[6]], items: [] },
    { libraries: [], items: [{ ...reading, status: 'UNREAD' }] },
    { libraries: [], items: [{ ...reading, progressPercent: 110 }] },
    { bands: bands.slice(1), libraries: [], largestBytes: 0, items: [] },
    { libraries: [], formats: [], authors: ranking, series: ranking, tags: { total: 0, top: [{ id: 't', name: 'x', books: 2 }] } }
  ];
  context.mock.method(globalThis, 'fetch', async () => values.length ? ok(values.shift()) : Response.json({}, { status: 403 }));
  const invalid = /INVALID_LIBRARY_ADMIN_DATA/;
  await assert.rejects(fetchTrends(signal, '', '7d', '', 1), invalid);
  await assert.rejects(fetchReading(signal, '', undefined, 1), invalid);
  await assert.rejects(fetchReading(signal, '', undefined, 1), invalid);
  await assert.rejects(fetchSpace(signal, '', undefined, 1), invalid);
  await assert.rejects(fetchStats(signal, ''), invalid);
  await assert.rejects(fetchStats(signal, ''), AdminAccessDenied);
});
