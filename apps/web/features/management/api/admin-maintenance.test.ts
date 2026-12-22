import assert from 'node:assert/strict';
import test from 'node:test';
import { AdminAccessDenied, ManagementError } from '@/lib/management-api';
import {
  changeTrash, checkIndex, fetchHistory, fetchIndexes, fetchTrash, repairIndex, undoOperation
} from './admin-maintenance';

const scope = '书房 & 1+2';
const at = '2026-12-16T22:51:00Z';
const ok = (data: unknown) => Response.json({ ok: true, data });

test('index checks use the cursor in the selected library and repair in bounded batches', async (context) => {
  const controller = new AbortController();
  const progress: number[] = [];
  const ids = Array.from({ length: 103 }, (_, n) => 'book-' + n);
  let checked = 0;
  let repaired = 0;
  context.mock.method(globalThis, 'fetch', (input: string, init: RequestInit) => {
    const url = new URL(input, 'https://example.test');
    assert.equal(init.cache, 'no-store');
    assert.equal(init.signal, controller.signal);
    if (init.method === 'POST') {
      assert.equal(url.pathname, '/api/management/library/index/repair');
      const expected = ids.slice(repaired, repaired + 100);
      assert.deepEqual(JSON.parse(String(init.body)), { libraryId: scope, bookIds: expected });
      repaired += expected.length;
      return ok({ repaired: expected.length });
    }
    assert.equal(url.searchParams.get('libraryId'), scope);
    if (url.pathname.endsWith('/index')) return ok({ libraries: [{
      id: scope, name: 'Test', enabled: true, books: 104, ready: 100, files: 108, pending: 0, failed: 4,
      scanTaskId: 't', scanState: 'SUCCEEDED', lastScan: at, activeTasks: 0
    }] });
    assert.equal(url.searchParams.get('after'), checked ? 'marker +&' : null);
    if (++checked === 1) return ok({ checked: 101, staleIds: ids.slice(0, 100), nextAfter: 'marker +&' });
    return ok({ checked: 3, staleIds: ids.slice(100), nextAfter: null });
  });
  assert.equal((await fetchIndexes(scope, controller.signal))[0].ready, 100);
  const report = await checkIndex(scope, controller.signal, (n) => progress.push(n));
  assert.deepEqual(progress, [101, 104]);
  assert.equal(report.checked, 104);
  assert.equal(await repairIndex(scope, report.staleIds, controller.signal), 103);
  assert.equal(repaired, 103);
});

test('stale cursors stop the index walk and abort prevents subsequent requests', async (context) => {
  const controller = new AbortController();
  let calls = 0;
  context.mock.method(globalThis, 'fetch', () => {
    calls++;
    return ok({ checked: 1, staleIds: [], nextAfter: 'same' });
  });
  await assert.rejects(checkIndex(scope, controller.signal, () => {}), /INVALID_LIBRARY_ADMIN_DATA/);
  assert.equal(calls, 2);
  await assert.rejects(checkIndex(scope, controller.signal, () => controller.abort()), { name: 'AbortError' });
  assert.equal(calls, 3);
});

test('trash and history preserve the requested filters and validate write confirmations', async (context) => {
  const signal = new AbortController().signal;
  context.mock.method(globalThis, 'fetch', (input: string, init: RequestInit) => {
    const url = new URL(input, 'https://example.test');
    if (url.pathname.endsWith('/undo')) {
      assert.equal(init.method, 'POST');
      assert.equal(url.pathname, '/api/library/operations/one%20%26%20two/undo');
      return ok({ restored: true, operation: { id: 'one & two', status: 'UNDONE' } });
    }
    if (init.method === 'POST') {
      assert.deepEqual(JSON.parse(String(init.body)), { bookIds: ['a', 'b'], action: 'restore' });
      return ok({ changed: 1 });
    }
    assert.equal(url.searchParams.get('search'), '50%+');
    assert.equal(url.searchParams.get('page'), '2');
    if (url.pathname.endsWith('/trash')) {
      assert.equal(url.searchParams.get('libraryId'), scope);
      return ok({ items: [{ id: 'b', title: '50%+', author: null, libraryName: scope, updatedAt: at }], total: 21 });
    }
    assert.equal(url.searchParams.get('action'), 'RENAME_FACET');
    assert.equal(url.searchParams.get('status'), 'available');
    assert.equal(url.searchParams.has('libraryId'), false);
    return ok({ items: [{ id: 'one & two', action: 'RENAME_FACET', summary: 'renamed', actor: null, moveId: null,
      status: 'available', createdAt: at, expiresAt: at, undoneAt: null }], total: 21, actions: ['RENAME_FACET'], ownOnly: true });
  });
  assert.equal((await fetchTrash(scope, '50%+', 2, signal)).items[0].title, '50%+');
  await assert.rejects(changeTrash({ action: 'restore', bookIds: ['a', 'b'] }, signal), /INVALID_LIBRARY_ADMIN_DATA/);
  const history = await fetchHistory('50%+', 'RENAME_FACET', 'available', 2, signal);
  assert.equal(history.ownOnly, true);
  await undoOperation(history.items[0].id, signal);
});

test('maintenance rejects unauthorized and unconfirmed results', async (context) => {
  const signal = new AbortController().signal;
  const failures = [
    Response.json({ ok: false, error: { code: 'FORBIDDEN', message: 'denied' } }, { status: 403 }),
    Response.json({ ok: false, error: { code: 'TRASH_SELECTION_CHANGED', message: 'changed' } }, { status: 409 }),
    ok({ restored: true, operation: { id: 'different', status: 'UNDONE' } }),
    ok({ items: [], total: -1 }),
    ok({ libraries: [{}] })
  ];
  context.mock.method(globalThis, 'fetch', () => failures.shift());
  await assert.rejects(fetchHistory('', '', 'all', 1, signal), AdminAccessDenied);
  await assert.rejects(changeTrash({ action: 'trash', bookIds: ['a'] }, signal), (reason: unknown) =>
    reason instanceof ManagementError && reason.code === 'TRASH_SELECTION_CHANGED');
  await assert.rejects(undoOperation('a', signal), /INVALID_LIBRARY_ADMIN_DATA/);
  await assert.rejects(fetchTrash(scope, '', 1, signal), /INVALID_LIBRARY_ADMIN_DATA/);
  await assert.rejects(fetchIndexes(scope, signal), /INVALID_LIBRARY_ADMIN_DATA/);
});
