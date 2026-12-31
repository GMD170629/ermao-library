import assert from 'node:assert/strict';
import test from 'node:test';
import { AdminAccessDenied } from '@/lib/management-api';
import { actOnOrganizeJob, fetchOrganizeJob, fetchOrganizeJobs } from './jobs';

const signal = new AbortController().signal;
const ok = (data: unknown) => Response.json({ ok: true, data });
const date = '2026-11-14T17:10:09Z';
const row = {
  id: 'job', createdAt: date, updatedAt: date, trigger: 'MANUAL', metadataSources: ['test'],
  statusCategory: 'SUCCESS', issueCodes: [], reasonCodes: ['MANUAL_SELECTED'],
  book: { id: 'b', title: '书简', author: '作者', coverUrl: '/api/books/b/cover?v=123&size=small' }
};
const counts = { SUCCESS: 1, FAILED: 0, WAITING: 0, RECOGNIZING: 0 };
const page = {
  jobs: [row], statusCounts: counts, providerNames: { test: '来源' }, page: 1, totalPages: 1, total: 1, pageSize: 20
};

test('organize history passes through scope and rejects invalid categories, pages and counts', async (ctx) => {
  const params = new URLSearchParams({ runId: 'a #1', libraryId: 'L', status: 'SUCCESS' });
  let response: unknown = page;
  ctx.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    assert.equal(url, '/api/organize/jobs?' + params);
    assert.equal(init.signal, signal);
    return ok(response);
  });
  assert.deepEqual(await fetchOrganizeJobs(signal, params), page);
  for (const overrides of [
    { jobs: [{ ...row, statusCategory: 'PUBLISHED' }] }, { page: 0 }, { total: 0 },
    { statusCounts: { ...counts, SUCCESS: -1 } }, { providerNames: { test: false } }
  ]) {
    response = { ...page, ...overrides };
    await assert.rejects(fetchOrganizeJobs(signal, params), /INVALID_LIBRARY_ADMIN_DATA/);
  }
});

test('job details allow incomplete books and reject unrelated jobs and external attachment links', async (ctx) => {
  const book = {
    id: 'b', title: '书简', description: null, author: null, coverStatus: 'MISSING', coverUrl: '', metadataQuality: 0,
    seriesIndex: null, addedAt: null, resources: [{ format: 'EPUB', assets: [{ downloadUrl: '/api/assets/a/download' }] }]
  };
  const job = { ...row, book, summary: null, errorSummary: null, metadataLookupError: '超时' };
  let current: unknown = job;
  ctx.mock.method(globalThis, 'fetch', async () => ok({ job: current }));
  const read = () => fetchOrganizeJob(signal, 'job');
  const result = await read();
  assert.equal(result.book.author, '');
  assert.equal(result.book.seriesIndex, null);
  assert.deepEqual(result.book.tags, []);
  assert.equal(result.error, '超时');
  assert.deepEqual(result.book.resources[0]?.assets, book.resources[0]?.assets);
  current = { ...job, id: 'other' };
  await assert.rejects(read(), /INVALID_LIBRARY_ADMIN_DATA/);
  current = { ...job, book: { ...book, resources: [{ format: 'EPUB', assets: [{ downloadUrl: '//external.test/file' }] }] } };
  await assert.rejects(read(), /INVALID_LIBRARY_ADMIN_DATA/);
});

test('retry and removal must acknowledge the requested job and propagate loss of access', async (ctx) => {
  const writes: string[] = [];
  let response = () => ok({ job: { id: 'a + b' } });
  ctx.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    writes.push(init.method + ' ' + url);
    return response();
  });
  await actOnOrganizeJob(signal, 'a + b', 'recognize');
  response = () => ok({ id: 'other', deleted: true });
  await assert.rejects(actOnOrganizeJob(signal, 'a + b', 'delete'), /INVALID_LIBRARY_ADMIN_DATA/);
  assert.deepEqual(writes, ['POST /api/organize/jobs/a%20%2B%20b/recognize', 'DELETE /api/organize/jobs/a%20%2B%20b']);
  response = () => Response.json({ ok: false, error: { code: 'DENIED', message: '禁止访问' } }, { status: 403 });
  await assert.rejects(actOnOrganizeJob(signal, 'a + b', 'delete'), AdminAccessDenied);
});
