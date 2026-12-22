import assert from 'node:assert/strict';
import test from 'node:test';
import { fetchMetadataProviders, fetchProviderSettings, missingProviderFields, saveProvider, saveProviderOrder, testProvider } from './providers';

const { signal } = new AbortController();
const first = {
  id: 'a', name: 'Source A', enabled: true, priority: 1, mode: 'lookup', description: 'Lookup', version: 'builtin',
  configFields: [
    { key: 'token', label: 'Token', required: false, secret: true, kind: 'password' },
    { key: 'baseUrl', label: 'Endpoint', required: true, secret: false, kind: 'text' }
  ],
  config: { token: 'sensitive', baseUrl: 'https://example.test' }, configuredSecrets: { token: true },
  automaticRateLimit: { periodSeconds: 0.5, requests: 1 }, lastTestAt: null, lastTestStatus: null, lastError: null
};
const second = { ...first, id: 'b', priority: 2, name: 'Source B', enabled: false };
const invalid = /INVALID_LIBRARY_ADMIN_DATA/;
const ok = (data: unknown) => Response.json({ ok: true, data });

test('shared provider readers sort by priority, strip credentials and expose only option fields to book search', async (context) => {
  context.mock.method(globalThis, 'fetch', async (_: string, init: RequestInit) => {
    assert.equal(init.signal, signal);
    return ok({ providers: [second, first] });
  });
  const providers = await fetchProviderSettings(signal);
  assert.deepEqual(providers.map(({ id }) => id), ['a', 'b']);
  assert.deepEqual(providers[0].config, { baseUrl: first.config.baseUrl });
  assert.deepEqual(providers[0].configuredSecrets, { token: true });
  const required = { ...providers[0], configFields: providers[0].configFields.map((field) => ({ ...field, required: true })) };
  assert.deepEqual(missingProviderFields(required), []);
  assert.deepEqual(missingProviderFields(required, required.config, ['token']).map(({ key }) => key), ['token']);
  assert.deepEqual(missingProviderFields(required, { baseUrl: '   ' }).map(({ key }) => key), ['baseUrl']);
  assert.equal(JSON.stringify(providers).includes('sensitive'), false);
  const options = await fetchMetadataProviders(signal);
  assert.deepEqual(options.providers[0], { id: 'a', name: 'Source A', enabled: true, mode: 'lookup', priority: 1 });
});

test('unranked manual search options come last and cannot be used to reorder configured sources', async (context) => {
  const unranked = { ...second, priority: undefined, enabled: true };
  context.mock.method(globalThis, 'fetch', async () => ok({ providers: [unranked, first] }));
  const { providers } = await fetchMetadataProviders(signal);
  assert.deepEqual(providers.map((item) => item.id), ['a', 'b']);
  assert.equal(providers[1].enabled, true);
  await assert.rejects(fetchProviderSettings(signal), invalid);
});

test('reordering only sends IDs and switches, explicit secret removal is separate from an empty draft', async (context) => {
  const changes: unknown[] = [];
  context.mock.method(globalThis, 'fetch', async (path: string, init: RequestInit) => {
    if (!init.method) return ok({ providers: [first, second] });
    changes.push([path, init.method, JSON.parse(String(init.body))]);
    return init.method === 'PUT' ? ok({ providers: [first, second] }) : ok({ provider: first });
  });
  const [a, b] = await fetchProviderSettings(signal);
  await saveProviderOrder([b, a], signal);
  await saveProvider('a', { config: { token: '' }, clearSecrets: ['token'] }, signal);
  assert.deepEqual(changes, [
    ['/api/metadata/provider-order', 'PUT', { items: [{ providerId: 'b', enabled: false }, { providerId: 'a', enabled: true }] }],
    ['/api/metadata/providers/a', 'PATCH', { config: { token: '' }, clearSecrets: ['token'] }]
  ]);
});

test('provider responses reject duplicate IDs, unsafe field flags, misdirected test results and malformed status', async (context) => {
  const result = { ok: false, message: 'Failed' };
  const responses = [
    { providers: [first, first] }, { providers: [{ ...first, configuredSecrets: { token: 'secret' } }] },
    { provider: second }, { provider: second, result }, { provider: first, result: { ...result, ok: 'true' } },
    { provider: first, result }
  ];
  context.mock.method(globalThis, 'fetch', async () => ok(responses.shift()));
  await assert.rejects(fetchProviderSettings(signal), invalid);
  await assert.rejects(fetchProviderSettings(signal), invalid);
  await assert.rejects(saveProvider('a', { config: {} }, signal), invalid);
  await assert.rejects(testProvider('a', signal), invalid);
  await assert.rejects(testProvider('a', signal), invalid);
  assert.deepEqual((await testProvider('a', signal)).result, result);
});
