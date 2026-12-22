import assert from 'node:assert/strict';
import test from 'node:test';
import {
  bookFilters, bookParams, catalogHref, comparisonHref, resourceFilters, toggleSelection,
  type AdminBook, type Selection
} from '../model/admin-catalog';
import { booksCsv, defaultColumns, parseColumns } from '../model/book-table';
import { fetchAdminBooks, fetchAssets, fetchEditions, fetchGroups, fetchResources } from './admin-catalog';
import { AdminAccessDenied } from '@/lib/management-api';

const book: AdminBook = {
  projection: 'management', id: 'book/1', title: '“Sea” & 陆', libraryName: '资料 + 文学',
  author: 'Chen', coverUrl: '', coverStatus: 'PENDING', seriesName: null, seriesIndex: 2.5,
  gradient: '', tags: ['书', 'Sci-Fi'], formats: ['EPUB', 'TXT'],
  resourceImportSummary: { ready: 2, pending: 0, failed: 1, failedFiles: 2 },
  statusValue: 'UNREAD', lastReadAt: null, importedAt: '2026-09-01T00:00:00Z'
};

test('admin book lists send only scoped list parameters and keep compatible filters on tab changes', async (context) => {
  const { signal } = new AbortController();
  const filters = JSON.stringify({ combinator: 'ALL', conditions: [{ field: 'author', operator: 'is_empty' }] });
  const parsed = bookFilters(new URLSearchParams({ sort: 'title', p: '3', size: '50', libraryId: '书+1/乙', search: ' a&b ', filters }));
  assert.equal(parsed.direction, 'asc');
  const url = new URL(catalogHref('table', parsed), 'http://localhost');
  assert.deepEqual(bookFilters(url.searchParams), parsed);
  context.mock.method(globalThis, 'fetch', async (path: string, init: RequestInit) => {
    const request = new URL(path, 'http://localhost');
    assert.equal(request.pathname, '/api/books');
    assert.deepEqual(Object.fromEntries(request.searchParams), {
      view: 'admin', page: '3', pageSize: '50', libraryId: '书+1/乙', search: 'a&b', sort: 'title', sortDirection: 'asc', filters
    });
    assert.equal(init.signal, signal);
    assert.equal(init.cache, 'no-store');
    return Response.json({ ok: true, data: { books: [book], total: 101, pageSize: 50, totalPages: 3, page: 3 } });
  });
  const result = await fetchAdminBooks(signal, bookParams(parsed), parsed.p, parsed.size);
  assert.deepEqual(result.books, [book]);
  assert.equal(result.total, 101);
  assert.deepEqual(bookFilters(new URLSearchParams('p=Infinity&size=500&sort=injected&direction=1')), bookFilters(new URLSearchParams()));
});

test('selection is ordered, keeps off-page books, removes a checked page and refuses over-limit pages atomically', () => {
  let selected: Selection = new Map();
  const second = { ...book, id: 'b & 2' };
  selected = toggleSelection(selected, [second]);
  selected = toggleSelection(selected, [book]);
  const url = new URL(comparisonHref(selected), 'http://localhost');
  assert.deepEqual(url.searchParams.getAll('bookId'), [second.id, book.id]);
  assert.deepEqual(Array.from(selected.values())[0], {
    id: second.id, author: second.author, title: second.title, libraryName: second.libraryName
  });
  selected = toggleSelection(selected, [book]);
  assert.deepEqual(Array.from(selected.keys()), [second.id]);
  const page = Array.from({ length: 499 }, (_, index) => ({ ...book, id: String(index) }));
  selected = toggleSelection(selected, page);
  assert.equal(selected.size, 500);
  assert.equal(toggleSelection(selected, [book, page[0]]), selected);
  assert.equal(toggleSelection(selected, page).size, 1);
});

test('CSV preserves visible column order and protects spreadsheet cells and multi-line metadata', () => {
  assert.deepEqual(parseColumns('title,unknown,title,seriesIndex'), ['title', 'seriesIndex']);
  assert.deepEqual(parseColumns('broken'), defaultColumns);
  const csv = booksCsv([{
    ...book, author: '  +1', title: '=A1,"hello"\nnext', tags: ['@reference']
  }], ['tags', 'title', 'author'], { t: (v) => v, formatDate: String, formatNumber: String });
  assert.equal(csv, '\uFEFF"书名","作者","标签"\r\n"\'=A1,""hello""\nnext","\'  +1","\'@reference"\r\n');
  assert.ok(!csv.includes(book.libraryName));
});

test('file discovery and comparisons never reuse unrelated filters or expand original files on their own', async (context) => {
  const calls: URL[] = [];
  context.mock.method(globalThis, 'fetch', async (path: string) => {
    calls.push(new URL(path, 'http://localhost'));
    return Response.json({ ok: true, data: { items: [], hasMore: false } });
  });
  const params = new URLSearchParams({ p: '2', bookId: book.id, format: 'EPUB', filters: 'draft', state: 'failed', order: 'path' });
  const { signal } = new AbortController();
  await fetchResources(signal, resourceFilters(params));
  await fetchEditions(signal, 'bookId=second&bookId=first&page=1&key=');
  await fetchAssets(signal, 'files/2', 2);
  assert.deepEqual(calls.map(({ pathname }) => pathname), ['resources', 'editions', 'assets'].map((item) => '/api/management/library/' + item));
  assert.deepEqual(Object.fromEntries(calls[0].searchParams), {
    page: '2', format: 'EPUB', bookId: book.id, state: 'failed', order: 'path'
  });
  assert.deepEqual(calls[1].searchParams.getAll('bookId'), ['second', 'first']);
  assert.equal(calls[1].searchParams.has('key'), false);
  assert.deepEqual(Object.fromEntries(calls[2].searchParams), { resourceId: 'files/2', page: '2' });
});

test('malformed counts, unavailable files marked downloadable and revoked access surface as errors', async (context) => {
  const cases = [
    { books: [{ ...book, seriesIndex: '1' }], pageSize: 20, page: 1, total: 1, totalPages: 1 },
    { items: [{ key: 'a', title: 'A', books: 1, libraries: 1, author: null, authors: 0 }], hasMore: false },
    { items: [{ id: 'a1', path: 'abc', state: 'FAILED', role: 'PRIMARY', sizeBytes: null, canDownload: true }], hasMore: false }
  ];
  context.mock.method(globalThis, 'fetch', async () => cases.length
    ? Response.json({ ok: true, data: cases.shift() }) : new Response(null, { status: 403 }));
  const { signal } = new AbortController();
  const invalid = /INVALID_LIBRARY_ADMIN_DATA/;
  await assert.rejects(fetchAdminBooks(signal, '', 1, '20'), invalid);
  await assert.rejects(fetchGroups(signal, '', '', 1), invalid);
  await assert.rejects(fetchAssets(signal, 'r1', 1), invalid);
  await assert.rejects(fetchAdminBooks(signal, '', 1, '20'), AdminAccessDenied);
});
