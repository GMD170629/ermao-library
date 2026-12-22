import assert from 'node:assert/strict';
import test from 'node:test';
import { loadSmtpSettings, smtpUpdate } from './smtp-settings-client';

const smtp = {
  host: 'mail.example', port: 587, security: 'starttls' as const, username: 'sender', fromEmail: 'books@example.com',
  fromName: 'Library', maxAttachmentMb: 25, passwordConfigured: true
};

test('SMTP edits keep private Kindle details and stored secrets out of the editor and payload', async (context) => {
  context.mock.method(globalThis, 'fetch', async () => Response.json({
    ok: true, data: { smtp: { ...smtp, password: 'never-display' }, kindle: { email: 'reader@example.com' } }
  }));
  const visible = await loadSmtpSettings(new AbortController().signal);
  assert.deepEqual(visible, smtp);
  const update = smtpUpdate({ ...visible, password: 'ignored' }, true);
  assert.equal(update.clearSmtpPassword, true);
  assert.equal('password' in update.smtp, false);
  assert.equal('passwordConfigured' in update.smtp, false);
});

test('an unrecognized SMTP security mode never loads as an editable default', async (context) => {
  context.mock.method(globalThis, 'fetch', async () => Response.json({
    ok: true, data: { smtp: { ...smtp, security: 'invalid' } }
  }));
  await assert.rejects(loadSmtpSettings(new AbortController().signal));
});
