import assert from 'node:assert/strict';
import test from 'node:test';
import { fetchCandidateCount, fetchOpfQueue, fetchPolicy, savePolicy } from './recognition';

const signal = new AbortController().signal;
const ok = (data: unknown) => Response.json({ ok: true, data });
const writable = {
  enabled: true, scheduleMode: 'INTERVAL', intervalMinutes: 120, autoRunOnNew: false,
  rules: { missingMetadata: true, unrecognized: false }, writeMetadataToFiles: false,
  preferLocalMetadata: true, localMetadataPriority: ['EMBEDDED', 'SIDECAR_OPF', 'PATH']
};
const original = {
  id: 'default', ...writable, autoRunOnNewSince: null, lastScheduledAt: null, nextRunAt: null, updatedAt: null
};

test('recognition settings save writable fields only and preserve the returned metadata priority order', async (ctx) => {
  let puts = 0;
  ctx.mock.method(globalThis, 'fetch', async (url: string, init: RequestInit) => {
    assert.equal(url, '/api/organize/policy');
    assert.equal(init.signal, signal);
    if (init.method !== 'PUT') return ok({ policy: original });
    puts++;
    assert.deepEqual(JSON.parse(String(init.body)), { ...writable, enabled: false, scheduleMode: 'MANUAL' });
    return ok({ policy: { ...original, enabled: false, scheduleMode: 'MANUAL', updatedAt: '2026-09-01T12:00:00Z' } });
  });
  const current = await fetchPolicy(signal);
  assert.deepEqual(current, original);
  assert.equal(puts, 0);
  const saved = await savePolicy({ ...current, enabled: false, scheduleMode: 'MANUAL' }, signal);
  assert.equal(puts, 1);
  assert.deepEqual(saved.localMetadataPriority, writable.localMetadataPriority);
  assert.equal(saved.updatedAt, '2026-09-01T12:00:00Z');
});

test('unconfirmed rule flags, dates, enums, counts and duplicate local priority cannot silently become defaults', async (ctx) => {
  let response: unknown;
  ctx.mock.method(globalThis, 'fetch', async () => ok(response));
  for (const overrides of [
    { rules: {} }, { intervalMinutes: -1 }, { enabled: 0 }, { scheduleMode: 'OTHER' },
    { nextRunAt: 'not-a-date' }, { localMetadataPriority: ['EMBEDDED', 'PATH', 'PATH'] },
    { localMetadataPriority: ['EMBEDDED', 'OTHER', 'PATH'] }
  ]) {
    response = { policy: { ...original, ...overrides } };
    await assert.rejects(fetchPolicy(signal), /INVALID_LIBRARY_ADMIN_DATA/);
  }
  response = { candidates: { total: -1 } };
  await assert.rejects(fetchCandidateCount(signal), /INVALID_LIBRARY_ADMIN_DATA/);
  response = { queue: { pendingTargets: 3, capacity: 80, utilization: -1 } };
  await assert.rejects(fetchOpfQueue(signal), /INVALID_LIBRARY_ADMIN_DATA/);
});
