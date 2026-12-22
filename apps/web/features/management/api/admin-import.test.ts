import assert from 'node:assert/strict';
import test from 'node:test';
import { AdminAccessDenied, ManagementError } from '@/lib/management-api';
import { candidateFilters, folderHref, moveInputError, taskHref } from '../model/admin-import';
import { cancelMove, confirmMove, fetchCandidates, fetchFolder, fetchMoves, previewMove, startOrganize } from './admin-import';

const signal = new AbortController().signal;
const data = (value: unknown) => Response.json({ ok: true, data: value });
const params = (url: string) => new URL(url, 'http://localhost').searchParams;
const book = { id: 'b', title: '未命名', libraryName: '书库', author: null, unrecognized: true, missingMetadata: true };
const path = { source: 'A/B.epub', destination: 'C/B.epub' };
const plan = {
  planId: 'p', expiresAtMs: 100, paths: [path], directories: ['C'], files: 1, books: 1, sizeBytes: 921
};
const task = {
  ...path, id: 'op', libraryId: 'lib', libraryName: '个人书库', createdAtMs: 10, status: 'QUEUED',
  cancelRequested: false, errorCode: null
};

test('folder and task links preserve encoded identifiers and never expand bad filters', () => {
  const folder = params(folderHref('a+b', 'id & /', 2));
  assert.equal(folder.get('libraryId'), 'a+b');
  assert.equal(folder.get('parentId'), 'id & /');
  assert.equal(folder.get('p'), '2');
  assert.equal(params(taskHref('job# & 1')).get('taskId'), 'job# & 1');
  assert.equal(params(taskHref(null)).has('taskId'), false);
  assert.deepEqual(candidateFilters(new URLSearchParams('mode=hidden&p=-2')), { mode: 'rules', p: 1, libraryId: '', search: '' });
});

test('organize pages use canonical filters, reject duplicate rows and only send explicit selections', async (ctx) => {
  const filters = { libraryId: 'A + B', p: 2, search: '秋 & 冬', mode: 'all' as const };
  let rows = [book];
  let submitted = 0;
  ctx.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    assert.equal(init.signal, signal);
    if (init.method === 'POST') {
      submitted++;
      assert.deepEqual(JSON.parse(String(init.body)), { bookIds: ['b'] });
      return data({ runId: 'r1', queued: 1 });
    }
    assert.deepEqual(Object.fromEntries(params(url)), {
      libraryId: 'A + B', search: '秋 & 冬', mode: 'all', page: '2', pageSize: '20'
    });
    return data({ total: 22, items: rows });
  });
  assert.deepEqual(await fetchCandidates(signal, filters), { total: 22, items: [book] });
  rows = [book, book];
  await assert.rejects(fetchCandidates(signal, filters));
  for (const invalid of [[], ['b', 'b'], Array.from({ length: 101 }, (_, i) => String(i))]) {
    await assert.rejects(startOrganize(signal, invalid));
  }
  assert.deepEqual(await startOrganize(signal, ['b']), { runId: 'r1', queued: 1 });
  assert.equal(submitted, 1);
});

test('folder payloads cannot substitute the root, recurse to themselves or invent file types', async (ctx) => {
  const entry = { id: 'n', name: 'A', observedSizeBytes: null, physicalKind: 'DIRECTORY' };
  let page = { path: '', upId: null as string | null, items: [entry], total: 1, canMove: true };
  ctx.mock.method(globalThis, 'fetch', async () => data(page));
  assert.deepEqual(await fetchFolder(signal, 'lib', '', 1), page);
  await assert.rejects(fetchFolder(signal, 'lib', 'parent', 1));
  page = { ...page, path: 'nested', upId: 'parent' };
  await assert.rejects(fetchFolder(signal, 'lib', 'parent', 1));
  page = { ...page, upId: null, items: [{ ...entry, physicalKind: 'RAW' }] };
  await assert.rejects(fetchFolder(signal, 'lib', 'parent', 1));
});

test('preview pins the original and destination, confirmation only sends the frozen plan', async (ctx) => {
  const request = { libraryId: 'lib', nodeId: 'n', destination: path.destination };
  let preview = plan;
  let confirmations = 0;
  ctx.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    assert.equal(init.method, 'POST');
    const body = JSON.parse(String(init.body));
    if (url.endsWith('/preview')) {
      assert.deepEqual(body, request);
      return data(preview);
    }
    assert.equal(url, '/api/management/library/folders/moves');
    assert.deepEqual(body, { libraryId: 'lib', planId: 'p' });
    confirmations++;
    return data({ operationId: 'op' });
  });
  await assert.rejects(previewMove(signal, request, 'wrong.epub'));
  preview = { ...plan, paths: [{ ...path, destination: 'wrong.epub' }] };
  await assert.rejects(previewMove(signal, request, path.source));
  assert.equal(confirmations, 0);
  preview = plan;
  const { planId } = await previewMove(signal, request, path.source);
  assert.equal(await confirmMove(signal, { libraryId: 'lib', planId }), 'op');
  assert.equal(confirmations, 1);
});

test('movement status and cancellation must match the requested operation and library', async (ctx) => {
  let item = task;
  ctx.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    assert.equal(params(url).get('libraryId'), 'lib');
    if (init.method === 'POST') {
      assert.match(url, /\/op\/cancel\?/);
      return data({ operationId: item.id });
    }
    return data({ items: [item], hasMore: false });
  });
  const load = () => fetchMoves(signal, 'lib', 'op', 1);
  assert.deepEqual((await load()).items, [task]);
  for (const change of [{ libraryId: 'private' }, { status: 'UNKNOWN' }, { id: 'someone-else' }]) {
    item = { ...task, ...change };
    await assert.rejects(load());
  }
  await assert.rejects(cancelMove(signal, task));
});

test('permission and stale-selection errors retain their API identity', async (ctx) => {
  let status = 403;
  ctx.mock.method(globalThis, 'fetch', async () =>
    Response.json({ ok: false, error: { code: 'ORGANIZE_SELECTION_CHANGED' } }, { status }));
  await assert.rejects(fetchMoves(signal, '', '', 1), AdminAccessDenied);
  status = 409;
  await assert.rejects(startOrganize(signal, ['b']),
    (error) => error instanceof ManagementError && error.code === 'ORGANIZE_SELECTION_CHANGED');
});

test('move feedback rejects paths outside the library, nested moves and extension changes', () => {
  const source = '原目录/飞鸟.epub';
  for (const dir of ['../书库', '/绝对路径', '文库/./路径', '文库//子目录', '文库/..', 'C:\\Books']) {
    assert.match(moveInputError(source, dir, '飞鸟.epub', false), /相对路径/);
  }
  assert.match(moveInputError('书库', '书库/子目录', '新目录', true), /原目录内部/);
  assert.match(moveInputError(source, '', '飞鸟.pdf', false), /扩展名/);
  assert.match(moveInputError(source, '其他', '飞鸟/诗集.epub', false), /名称中不能包含/);
  assert.equal(moveInputError(source, '', '诗集.EPUB', false), '');
  assert.equal(moveInputError('A.B', 'A.B 续', 'A.C', true), '');
});
