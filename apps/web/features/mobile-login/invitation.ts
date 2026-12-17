import type { Invitation } from './api';

function endpoint(text: string, gateway: string): string | null {
  if (/^[a-z\d](?:[a-z\d-]*[a-z\d])?$/iu.test(text)) {
    return 'https://' + text.toLowerCase() + '.fnos.net' + gateway;
  }
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return null;
  }
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) return null;
  const path = url.pathname.replace(/\/+$/u, '');
  if (url.hostname === 'fnos.net') return /^\/[a-z\d-]+$/iu.test(path) ? endpoint(path.slice(1), gateway) : null;
  if (url.hostname.endsWith('.fnos.net') && !path) return url.origin + gateway;
  return url.origin + path;
}

/** The invitation identifies a request. The phone creates its own proof after scanning. */
export function invitationText(invite: Invitation, current: string, extra: string): string | null {
  const endpoints = new Set<string>();
  for (const candidate of [current, ...extra.split(/\s+/u)]) {
    if (!candidate) continue;
    const address = endpoint(candidate, invite.fnosGateway);
    if (!address) return null;
    endpoints.add(address);
  }
  return JSON.stringify({
    v: 1, kind: 'ermao.pair', invitationId: invite.invitationId,
    serverIdentity: invite.serverIdentity, endpoints: [...endpoints]
  });
}
