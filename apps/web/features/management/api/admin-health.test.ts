import assert from 'node:assert/strict';
import test from 'node:test';
import type { LibraryAdminFileFinding } from '@/generated/management';
import { AdminAccessDenied } from '@/lib/management-api';
import { bookFilters, catalogHref } from '../model/admin-catalog';
import {
  duplicateFilters, fileFindings, findingsCsv, gapFilters, gapHref, reportFilters, reportIssues
} from '../model/admin-health';
import { appendBatch, initialScan, startScan } from '../model/file-scan';
import { fetchDuplicates, fetchFileBatch, fetchGaps, fetchReport } from './admin-health';

const tab = (href: string) => new URL(href, 'http://localhost').searchParams;
const info = { title: '秋 & 冬', author: 'A', libraryName: '馆 A' };
const book = { ...info, id: 'b1', path: '书/秋.epub' };
const other = { ...book, id: 'b2', path: '秋.pdf' };
const finding: LibraryAdminFileFinding = {
  bookId: 'b1', libraryName: '文库 A', title: ' 秋', path: '=1+1,"a"\n.txt', issue: 'encoding'
};
const gap = {
  name: '旅行 & "风"', libraryName: null, source: 'series', previous: 1, following: 3, bookId: null
} as const;

test('health links keep library scope and reject foreign filters', () => {
  const params = tab(catalogHref('duplicates', { match: 'isbn', group: 'a+/b', search: ' A & B ', libraryId: 'lib 1', p: 3 }));
  assert.deepEqual(duplicateFilters(params), { match: 'isbn', group: 'a+/b', search: 'A & B', libraryId: 'lib 1', p: 3 });
  assert.equal(duplicateFilters(new URLSearchParams({ group: 'x'.repeat(192), p: '1.3' })).group, '');
  assert.equal(gapFilters(new URLSearchParams('source=unsafe&p=-1')).source, 'all');
  assert.equal(reportFilters('quality', new URLSearchParams('issue=cover')).issue, 'all');
  assert.equal(reportFilters('incomplete', new URLSearchParams('issue=seriesIndex')).issue, 'seriesIndex');
  const series = bookFilters(tab(gapHref(gap, 'lib 1')));
  assert.deepEqual(JSON.parse(series.filters), { combinator: 'ALL', conditions: [{ field: 'series', operator: 'equals', value: gap.name }] });
  assert.equal(series.libraryId, 'lib 1');
  assert.equal(series.direction, 'asc');
  assert.equal(series.sort, 'series_index');
  assert.equal(tab(gapHref({ ...gap, source: 'volumes', bookId: 'a+b/书', libraryName: 'A' }, '')).get('bookId'), 'a+b/书');
});

test('duplicate responses must contain distinct books and the selected group', async (context) => {
  let payload = { key: 'k', books: 2, members: [book, other] };
  const read = () => fetchDuplicates(new AbortController().signal, duplicateFilters(new URLSearchParams('match=isbn&group=k')));
  context.mock.method(globalThis, 'fetch', async (path: string) => {
    assert.equal(tab(path).get('match'), 'isbn');
    assert.equal(tab(path).has('libraryId'), false);
    return Response.json({ ok: true, data: { items: [payload], hasMore: false } });
  });
  assert.deepEqual((await read()).items, [payload]);
  payload = { ...payload, key: 'other' };
  await assert.rejects(read, /INVALID_LIBRARY_ADMIN_DATA/);
  payload = { ...payload, key: 'k', members: [book, book] };
  await assert.rejects(read, /INVALID_LIBRARY_ADMIN_DATA/);
});

test('gap endpoints must describe an interior interval and a matching volume source', async (context) => {
  let row: object = gap;
  context.mock.method(globalThis, 'fetch', async () => Response.json({ ok: true, data: { items: [row], hasMore: false } }));
  const read = () => fetchGaps(new AbortController().signal, gapFilters(new URLSearchParams()));
  assert.deepEqual((await read()).items, [gap]);
  for (const invalid of [{ previous: 0 }, { previous: 1.5 }, { following: 2 }, { source: 'volumes' }]) {
    row = { ...gap, ...invalid };
    await assert.rejects(read, /INVALID_LIBRARY_ADMIN_DATA/);
  }
});

test('counts and reasons belong to the current report and selection', async (context) => {
  const counts = reportIssues.incomplete.map((issue) => ({ issue, count: issue === 'tags' ? 1 : 0 }));
  const result = { affected: 1, total: 1, counts, items: [{ id: 'b1', ...info, issues: ['tags'] }] };
  let payload: object = result;
  context.mock.method(globalThis, 'fetch', async () => Response.json({ ok: true, data: payload }));
  const read = () => fetchReport(new AbortController().signal, 'incomplete', reportFilters('incomplete', new URLSearchParams('issue=tags')));
  assert.deepEqual(await read(), result);
  for (const invalid of [{ counts: [] }, { total: 2 }, { items: [{ id: 'b1', ...info, issues: ['audio'] }] },
    { items: [{ ...book, issues: ['title'] }] }]) {
    payload = { ...result, ...invalid };
    await assert.rejects(read, /INVALID_LIBRARY_ADMIN_DATA/);
  }
});

test('the batch client enforces advancing cursors, text counts, cancellation and permission errors', async (context) => {
  const { signal } = new AbortController();
  let response: object = { total: null, checked: 1, textSamples: 1, nextCursor: 'n2', items: [finding] };
  let status = 200;
  context.mock.method(globalThis, 'fetch', async (path: string, options: RequestInit) => {
    assert.equal(options.signal, signal);
    assert.equal(options.cache, 'no-store');
    assert.deepEqual(Object.fromEntries(tab(path)), { libraryId: 'A/B', after: 'n1' });
    return Response.json({ ok: status === 200, data: response }, { status });
  });
  const read = () => fetchFileBatch(signal, 'A/B', 'n1');
  assert.deepEqual(await read(), response);
  const valid = response;
  for (const invalid of [{ checked: 0 }, { total: 8 }, { nextCursor: 'n1' }, { nextCursor: 'n0' }, { textSamples: 0 },
    { textSamples: 2 }, { items: [{ ...finding, issue: 'toString' }] }]) {
    response = { ...valid, ...invalid };
    await assert.rejects(read, /INVALID_LIBRARY_ADMIN_DATA/);
  }
  status = 403;
  await assert.rejects(read, AdminAccessDenied);
});

test('only completed batches advance the saved position and large result sets stop for export', () => {
  const first = startScan(initialScan, true);
  const partial = appendBatch(first, { total: 2200, checked: 64, textSamples: 1, nextCursor: 'n1', items: [finding] });
  assert.equal(first.checked, 0);
  assert.deepEqual(startScan({ ...partial, status: 'failed' }, false), partial);
  const items = Array.from({ length: 1024 }, () => finding);
  const limited = appendBatch(partial, { total: null, checked: 1024, textSamples: 1024, nextCursor: 'n2', items });
  assert.equal(limited.status, 'limited');
  const next = startScan(limited, false);
  assert.equal(next.windowStart, 1088);
  assert.equal(next.after, 'n2');
  assert.deepEqual(next.items, []);
  const done = appendBatch(next, { total: null, checked: 1112, textSamples: 0, nextCursor: null, items: [] });
  assert.equal(done.status, 'complete');
  assert.equal(done.checked, done.total);
  assert.equal(done.textSamples, 1025);
  assert.deepEqual(startScan(done, true), first);
});

test('finding filters keep review separate and escape formulas and quotes in exports', () => {
  const rows = [finding, { ...finding, issue: 'root' as const }];
  assert.deepEqual(fileFindings(rows, 'missing', ''), []);
  assert.deepEqual(fileFindings(rows, 'review', '文库 a'), [rows[1]]);
  assert.deepEqual(fileFindings(rows, 'quality', '.TXT'), [finding]);
  assert.deepEqual(fileFindings(rows, 'damaged', '秋'), []);
  const csv = findingsCsv(rows, (key) => key);
  assert.ok(csv.startsWith('\uFEFF"书库","书名","相对路径","检查结果"\r\n'));
  assert.ok(csv.includes('"\'=1+1,""a""\n.txt","疑似乱码"'));
});
