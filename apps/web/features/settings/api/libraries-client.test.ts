import assert from 'node:assert/strict';
import test from 'node:test';

import { deleteLibrary, LibraryApiError, loadConfiguredLibraries, saveLibrary } from './libraries-client';


test('deletes a library only when the API confirms deletion', async (context) => {
  const originalFetch = globalThis.fetch;
  context.after(() => { globalThis.fetch = originalFetch; });
  globalThis.fetch = async (input, init) => {
    assert.equal(input, '/api/libraries/library-1');
    assert.equal(init?.method, 'DELETE');
    return new Response(JSON.stringify({ ok: true, data: { deleted: true, id: 'library-1' } }));
  };

  await deleteLibrary('library-1');
});


test('surfaces a failed library deletion instead of reporting success', async (context) => {
  const originalFetch = globalThis.fetch;
  context.after(() => { globalThis.fetch = originalFetch; });
  globalThis.fetch = async () => new Response(
    JSON.stringify({ ok: false, error: { message: '任务取消失败' } }),
    { status: 409 }
  );

  await assert.rejects(
    deleteLibrary('library-1'),
    (reason: unknown) => reason instanceof LibraryApiError && reason.message === '任务取消失败'
  );
});

test('the source list and toggle require complete and matching server confirmations', async (context) => {
  const signal = new AbortController().signal;
  const library = {
    id: 'lib 1', name: 'My books', rootPath: '/library', enabled: true, organizationMode: 'FLAT',
    ignorePatterns: null, ignoreHidden: true, minFileSizeBytes: 0, filenameTemplate: null, allowEmptyLibraryCleanup: false
  };
  context.mock.method(globalThis, 'fetch', (input: string, init: RequestInit) => {
    assert.equal(init.signal, signal);
    if (input === '/api/libraries') return Response.json({ ok: true, data: { libraries: [library] } });
    assert.equal(input, '/api/libraries/lib%201');
    assert.equal(init.method, 'PATCH');
    return Response.json({ ok: true, data: { library } });
  });
  assert.deepEqual(await loadConfiguredLibraries(signal), [library]);
  await assert.rejects(saveLibrary(library.id, { enabled: false }, signal), /INVALID_LIBRARY_ADMIN_DATA/);
  assert.equal((await saveLibrary(library.id, { enabled: true }, signal)).enabled, true);
});
