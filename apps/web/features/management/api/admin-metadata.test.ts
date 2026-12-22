import assert from 'node:assert/strict';
import test from 'node:test';
import { ManagementError } from '@/lib/management-api';
import { bookFilters, bookParams } from '../model/admin-catalog';
import {
  fieldBookFilters, fieldValueLabel, nameFilters, relatedBooksHref, type Facet, type Publisher
} from '../model/admin-metadata';
import { fetchFieldBooks, fetchNames, removeField, saveNames, setFieldValues } from './admin-metadata';

const { signal } = new AbortController();
const updatedAt = '2026-11-01T08:00:00Z';
const entry: Facet = {
  id: 'f & 2', kind: 'SERIES', name: 'A & B + 中文', books: 1, updatedAt, aliases: ['A'], editVersion: 'a:1'
};
const publisher: Publisher = { id: '甲社', name: '甲社', kind: 'PUBLISHER', books: 1, resources: 2, updatedAt };
const field = { id: 'a/1', name: 'Signed', kind: 'BOOLEAN' as const, revision: 4, filled: 1 };
const invalid = /INVALID_LIBRARY_ADMIN_DATA/;
const ok = (data: unknown) => Response.json({ ok: true, data });

test('linked books carry a stable facet ID and scope, never a display name as a search condition', () => {
  const filters = nameFilters(new URLSearchParams({ order: 'x', search: ' old ', libraryId: '书+1', p: '3' }));
  assert.equal(filters.order, 'books');
  const link = new URL(relatedBooksHref(entry, filters), 'http://localhost');
  const parsed = bookFilters(link.searchParams);
  assert.equal(link.pathname, '/settings/table');
  assert.equal(link.searchParams.has('page'), false);
  assert.equal(parsed.facetName, entry.name);
  assert.deepEqual(Object.fromEntries(new URLSearchParams(bookParams(parsed))), {
    sort: 'series_index', sortDirection: 'asc', libraryId: '书+1', facetKind: 'SERIES', facetId: entry.id
  });
  for (const value of ['facetKind=x&facetId=1', 'facetKind=AUTHOR', 'facetKind=TAG&facetId=' + 'a'.repeat(192)]) {
    assert.equal(bookParams(bookFilters(new URLSearchParams(value))).includes('facet'), false);
  }
  const resources = new URL(relatedBooksHref(publisher, filters), 'http://localhost');
  assert.equal(resources.pathname, '/settings/publishers');
  assert.deepEqual(Object.fromEntries(resources.searchParams), {
    order: 'books', libraryId: '书+1', search: 'old', from: '3', publisher: publisher.name
  });
});

test('field values retain numeric precision, sign and calendar date in both locales', () => {
  assert.equal(fieldValueLabel('-0.125', 'NUMBER', 'zh-CN'), '-0.125');
  assert.equal(fieldValueLabel('9007199254740993.1234567890123456', 'NUMBER', 'en-US'), '9,007,199,254,740,993.1234567890123456');
  assert.equal(fieldValueLabel('2024-02-29', 'DATE', 'en-US'), 'Feb 29, 2024');
  assert.equal(fieldValueLabel('00123', 'TEXT', 'zh-CN'), '00123');
  assert.equal(fieldBookFilters(new URLSearchParams('status=other')).status, 'all');
  assert.equal(fieldBookFilters(new URLSearchParams('status=false')).status, 'false');
});

test('management requests search aliases and reject entries from another kind or with incorrect counts', async (context) => {
  const row = { ...entry, normalizedName: 'a', bookCount: 1 };
  const facets = [row, { ...row, kind: 'TAG' }];
  context.mock.method(globalThis, 'fetch', async (path: string, init: RequestInit) => {
    assert.equal(init.signal, signal);
    const url = new URL(path, 'http://localhost');
    if (url.pathname.endsWith('/publishers')) return ok({ items: [{ ...publisher, resources: 0 }], total: 1 });
    assert.deepEqual(Object.fromEntries(url.searchParams), {
      libraryId: 'a', management: 'true', order: 'updated', search: 'A', page: '1', pageSize: '20', kind: 'SERIES'
    });
    return ok({ facets: [facets.shift()], total: 1, page: 1, pageSize: 20, totalPages: 1 });
  });
  const filters = nameFilters(new URLSearchParams('libraryId=a&search=A&order=updated'));
  assert.deepEqual(await fetchNames(signal, 'series', filters), { items: [entry], total: 1 });
  await assert.rejects(fetchNames(signal, 'series', filters), invalid);
  await assert.rejects(fetchNames(signal, 'publishers', filters), invalid);
});

test('merging locks the target first and never submits mixed or read-only selections', async (context) => {
  const other = { ...entry, id: 'f1', editVersion: 'b:2' };
  const fetch = context.mock.method(globalThis, 'fetch', async (path: string, init: RequestInit) => {
    const url = new URL(path, 'http://localhost');
    assert.equal(url.pathname, '/api/library/facets/merge');
    assert.equal(url.searchParams.get('libraryId'), 'a');
    assert.deepEqual(url.searchParams.getAll('version'), ['b:2', 'a:1']);
    assert.deepEqual(JSON.parse(String(init.body)), { kind: 'SERIES', targetId: other.id, sourceIds: [entry.id] });
    return ok({ targetId: other.id, mergedIds: [entry.id] });
  });
  const merge = (item: Facet | Publisher) => saveNames(signal, 'a', { mode: 'merge', items: [item, other] }, other.id);
  await merge(entry);
  await assert.rejects(merge({ ...entry, editVersion: null }), invalid);
  await assert.rejects(merge(publisher), invalid);
  assert.equal(fetch.mock.callCount(), 1);
});

test('publisher changes only send the affected resources and detect partial updates', async (context) => {
  const bodies: unknown[] = [];
  context.mock.method(globalThis, 'fetch', async (_: string, init: RequestInit) => {
    bodies.push(JSON.parse(String(init.body)));
    return ok({ updated: 1 });
  });
  const single = { ...publisher, resources: 1 };
  await saveNames(signal, 'a', { mode: 'remove', item: single, resourceId: 'r1' }, '');
  const other = { ...publisher, name: '乙社', id: '乙社' };
  await assert.rejects(saveNames(signal, '', { mode: 'merge', items: [publisher, other] }, other.id), invalid);
  assert.deepEqual(bodies, [
    { name: null, libraryId: 'a', resourceId: 'r1', selection: [{ name: '甲社', resources: 1, updatedAt }] },
    { name: '乙社', libraryId: null, resourceId: null, selection: [{ name: '甲社', resources: 2, updatedAt }] }
  ]);
});

test('fields distinguish false from unset and check response identity', async (context) => {
  const book = { id: '1', title: 'Title', author: null, libraryName: 'A', value: 'false' };
  const reads = [
    { field, items: [book] }, { field: { ...field, id: 'other' }, items: [] }, { field, items: [{ ...book, value: 'no' }] }
  ];
  const writes: unknown[] = [];
  context.mock.method(globalThis, 'fetch', async (path: string, init: RequestInit) => {
    assert.ok(path.startsWith('/api/management/library/custom-fields/a%2F1/'));
    if (!init.method) return ok({ ...reads.shift(), total: 1 });
    writes.push(JSON.parse(String(init.body)));
    return ok({ id: field.id });
  });
  const read = () => fetchFieldBooks(signal, field.id, fieldBookFilters(new URLSearchParams()));
  assert.deepEqual((await read()).items, [book]);
  await assert.rejects(read(), invalid);
  await assert.rejects(read(), invalid);
  const changes = ['false', null].map((value) => ({ revision: field.revision, bookIds: [book.id], value }));
  for (const change of changes) await setFieldValues(signal, field.id, change);
  assert.deepEqual(writes, changes);
});

test('field deletion sends the displayed revision and count and surfaces stale writes', async (context) => {
  context.mock.method(globalThis, 'fetch', async (path: string, init: RequestInit) => {
    assert.equal(init.method, 'DELETE');
    assert.equal(path, '/api/management/library/custom-fields/a%2F1?revision=4&filled=1');
    return Response.json({ ok: false, error: { code: 'STALE_FIELD', message: 'refresh' } }, { status: 409 });
  });
  await assert.rejects(removeField(signal, field), (error) => error instanceof ManagementError && error.code === 'STALE_FIELD');
});
