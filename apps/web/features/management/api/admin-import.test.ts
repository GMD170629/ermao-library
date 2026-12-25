import assert from 'node:assert/strict';
import test from 'node:test';
import { taskHref } from '../model/admin-import';
import { cancelMove, fetchMoves } from './admin-import';

const signal = new AbortController().signal;
const data = (value: unknown) => Response.json({ ok: true, data: value });
const params = (url: string) => new URL(url, 'http://localhost').searchParams;
const path = { source: 'A/B.epub', destination: 'C/B.epub' };
const task = {
  ...path, id: 'op', libraryId: 'lib', libraryName: '个人书库', createdAtMs: 10, status: 'QUEUED',
  cancelRequested: false, errorCode: null
};

test('task links preserve encoded identifiers', () => {
  assert.equal(params(taskHref('job# & 1')).get('taskId'), 'job# & 1');
  assert.equal(params(taskHref(null)).has('taskId'), false);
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
