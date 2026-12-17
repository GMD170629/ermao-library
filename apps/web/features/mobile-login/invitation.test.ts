import assert from 'node:assert/strict';
import test from 'node:test';
import { type Invitation, mobileLoginApi } from './api';
import { invitationText } from './invitation';

const invite: Invitation = {
  invitationId: 'a'.repeat(43), serverIdentity: 'library-id',
  expiresAt: 1_800_000_000_000, pollIntervalMs: 2000, fnosGateway: '/app/ermao-login-check'
};

test('phone invitation preserves the deployment and de-duplicates official FN ID forms', () => {
  const payload = invitationText(
    invite, 'http://192.168.1.20:13021/books/',
    'My-Nas https://fnos.net/my-nas https://My-Nas.fnos.net/ https://library.example:8443/prefix/'
  );
  assert.ok(payload);
  assert.deepEqual(JSON.parse(payload), {
    v: 1, kind: 'ermao.pair', serverIdentity: invite.serverIdentity, invitationId: invite.invitationId,
    endpoints: [
      'http://192.168.1.20:13021/books',
      'https://my-nas.fnos.net/app/ermao-login-check',
      'https://library.example:8443/prefix'
    ]
  });
});

test('QR codes never embed credentials, parameters or fragments from an invalid address', () => {
  for (const bad of [
    'https://user:pass@host.example', 'https://host.example/?t=value', 'https://host.example/#state',
    'javascript:alert(1)', 'https://fnos.net/user/other', '//invalid', 'bad.example/path'
  ]) assert.equal(invitationText(invite, 'https://books.example', bad), null, bad);
});

test('web poll uses the owner view, keeps identifiers out of the URL and validates applicants', async t => {
  const controller = new AbortController();
  const requestLog: Request[] = [];
  const applicant = { device: 'Phone', code: '000124', applicationId: 'b'.repeat(43) };
  const replies = [
    invite, { state: 'waiting', applications: [applicant] },
    { accepted: true }, { state: 'waiting', applications: [{ ...applicant, code: '124' }] },
    { accepted: true }
  ];
  t.mock.method(globalThis, 'fetch', async (path: string, init: RequestInit) => {
    requestLog.push(new Request(new URL(path, 'https://test.example'), init));
    return Response.json({ ok: true, data: replies.shift() });
  });

  const current = await mobileLoginApi.start(controller.signal);
  assert.deepEqual(current, invite);
  const status = await mobileLoginApi.status(current.invitationId, controller.signal);
  assert.deepEqual(status.applications, [applicant]);
  await mobileLoginApi.decide(current.invitationId, applicant.applicationId, false, controller.signal);
  await assert.rejects(mobileLoginApi.status(current.invitationId, controller.signal), /INVALID_RESPONSE/);
  await mobileLoginApi.cancel(current.invitationId);
  for (const request of requestLog) {
    assert.equal(request.credentials, 'same-origin');
    assert.equal(request.cache, 'no-store');
    assert.equal(new URL(request.url).search, '');
    assert.ok(!request.url.includes(current.invitationId));
  }
  assert.equal(requestLog[1].headers.get('X-Ermao-Invitation'), current.invitationId);
  assert.equal(requestLog[1].headers.has('X-Ermao-Application'), false);
  assert.deepEqual(await requestLog[2].json(), {
    invitationId: current.invitationId, applicationId: applicant.applicationId, approve: false
  });
  assert.equal(requestLog.at(-1)?.keepalive, true);
});

test('web unbind is scoped to the selected binding and reports server errors', async t => {
  const binding = { bindingId: 'c'.repeat(43), username: 'My NAS' };
  let confirmation: unknown;
  t.mock.method(globalThis, 'fetch', async (path: string, init: RequestInit) => {
    if (path.endsWith('/fnos/bindings')) return Response.json({ ok: true, data: { bindings: [binding] } });
    assert.ok(path.endsWith('/fnos/unbind'));
    confirmation = JSON.parse(String(init.body));
    return Response.json({ ok: false, error: { code: 'UNAUTHORIZED' } }, { status: 401 });
  });
  const { signal } = new AbortController();
  assert.deepEqual(await mobileLoginApi.bindings(signal), [binding]);
  await assert.rejects(mobileLoginApi.unbind(binding.bindingId, signal), /UNAUTHORIZED/);
  assert.deepEqual(confirmation, { bindingId: binding.bindingId });
});
