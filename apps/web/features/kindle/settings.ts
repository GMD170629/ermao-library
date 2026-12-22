import { adminData, check, record, text } from '@/lib/management-api';

export async function loadKindleSettings(signal: AbortSignal) {
  const data = await adminData('/api/kindle-settings', signal);
  record(data);
  record(data.kindle);
  record(data.smtp);
  check(typeof data.smtp.configured === 'boolean');
  return { email: text(data.kindle.email), fromEmail: text(data.smtp.fromEmail), configured: data.smtp.configured };
}

export async function saveKindleEmail(email: string, signal: AbortSignal) {
  const data = await adminData('/api/kindle-settings', signal, { method: 'PUT', body: { email } });
  record(data);
  record(data.kindle);
  return text(data.kindle.email);
}
