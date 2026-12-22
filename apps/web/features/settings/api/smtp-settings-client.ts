import { adminData, check, record, text } from '@/lib/management-api';

export type SmtpSettings = {
  host: string;
  port: number;
  security: 'starttls' | 'ssl' | 'none';
  username: string;
  fromEmail: string;
  fromName: string;
  maxAttachmentMb: number | null;
  passwordConfigured: boolean;
};

type Update = {
  smtp: Omit<SmtpSettings, 'passwordConfigured'> & { password?: string };
  clearSmtpPassword: boolean;
};

function parseSmtp(data: unknown): SmtpSettings {
  record(data);
  const row = data.smtp;
  record(row);
  const { port, security, maxAttachmentMb, passwordConfigured } = row;
  check(typeof port === 'number' && Number.isInteger(port));
  check(security === 'starttls' || security === 'ssl' || security === 'none');
  check(maxAttachmentMb === null || (typeof maxAttachmentMb === 'number' && Number.isFinite(maxAttachmentMb)));
  check(typeof passwordConfigured === 'boolean');
  return {
    host: text(row.host), port, security, username: text(row.username), fromEmail: text(row.fromEmail),
    fromName: text(row.fromName), maxAttachmentMb, passwordConfigured
  };
}

export async function loadSmtpSettings(signal: AbortSignal) {
  return parseSmtp(await adminData('/api/email-settings', signal));
}

export function smtpUpdate(draft: SmtpSettings & { password: string }, clear: boolean): Update {
  const { host, port, security, username, fromName, fromEmail, maxAttachmentMb, password } = draft;
  return {
    smtp: { host, port, security, username, fromName, fromEmail, maxAttachmentMb,
      ...(!clear && password.trim() ? { password } : {}) },
    clearSmtpPassword: clear
  };
}

export async function saveSmtpSettings(update: Update, signal: AbortSignal) {
  return parseSmtp(await adminData('/api/email-settings', signal, { method: 'PUT', body: update }));
}

export async function testSmtpConnection(update: Update, signal: AbortSignal) {
  const result = await adminData('/api/email-settings/smtp-test', signal, { method: 'POST', body: update });
  record(result);
  return text(result.message);
}
