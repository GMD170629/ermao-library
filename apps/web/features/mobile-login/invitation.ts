import type { Invitation } from './api';

/** Only the current deployment is advertised. The phone creates its own proof. */
export function invitationText(invite: Invitation, current: string): string | null {
  let url: URL;
  try {
    url = new URL(current);
  } catch {
    return null;
  }
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) return null;
  const path = url.pathname.replace(/\/+$/u, '');
  return JSON.stringify({
    v: 1, kind: 'ermao.pair', invitationId: invite.invitationId,
    serverIdentity: invite.serverIdentity, endpoints: [url.origin + path]
  });
}
