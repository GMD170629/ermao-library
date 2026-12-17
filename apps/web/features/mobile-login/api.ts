import { withBasePath } from '../../lib/base-path';

export type Invitation = {
  invitationId: string;
  serverIdentity: string;
  expiresAt: number;
  pollIntervalMs: number;
  fnosGateway: string;
};
export type Applicant = { applicationId: string; device: string; code: string };
export type Binding = { bindingId: string; username: string };
const states = ['waiting', 'approved', 'rejected', 'cancelled', 'expired', 'consumed'] as const;
export type PairState = { state: typeof states[number]; applications: Applicant[] };

export class MobileLoginError extends Error {}
const invalid = () => new MobileLoginError('INVALID_RESPONSE');
const object = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null;
const token = (value: unknown): value is string => typeof value === 'string' && /^[\w-]{43}$/u.test(value);
const applicant = (item: unknown): item is Applicant => object(item) && token(item.applicationId) &&
  typeof item.device === 'string' && typeof item.code === 'string' && /^\d{6}$/u.test(item.code);
const binding = (item: unknown): item is Binding => object(item) && token(item.bindingId) && typeof item.username === 'string';

async function request(path: string, init: RequestInit) {
  const response = await fetch(withBasePath('/api/auth/' + path), {
    cache: 'no-store', credentials: 'same-origin', ...init
  });
  const envelope: unknown = await response.json();
  if (!object(envelope)) throw invalid();
  if (!response.ok || envelope.ok !== true) {
    const error = envelope.error;
    throw new MobileLoginError(object(error) && typeof error.code === 'string' ? error.code : 'REQUEST_FAILED');
  }
  if (!object(envelope.data)) throw invalid();
  return envelope.data;
}

async function write(path: string, body: object, signal?: AbortSignal) {
  const data = await request(path, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body), signal, keepalive: path === 'pair/cancel'
  });
  if (data.accepted !== true) throw invalid();
}

export const mobileLoginApi = {
  async start(signal?: AbortSignal): Promise<Invitation> {
    const { invitationId, serverIdentity, expiresAt, pollIntervalMs, fnosGateway } =
      await request('pair/start', { method: 'POST', signal });
    if (!token(invitationId) || !serverIdentity || typeof serverIdentity !== 'string' ||
        typeof fnosGateway !== 'string' || !/^\/app\/[a-z][a-z0-9-]*$/u.test(fnosGateway) ||
        typeof expiresAt !== 'number' || !Number.isSafeInteger(expiresAt) ||
        typeof pollIntervalMs !== 'number' || !Number.isSafeInteger(pollIntervalMs) || pollIntervalMs <= 0) throw invalid();
    return { invitationId, serverIdentity, expiresAt, pollIntervalMs, fnosGateway };
  },
  async status(invitationId: string, signal: AbortSignal): Promise<PairState> {
    const data = await request('pair/status', { headers: { 'X-Ermao-Invitation': invitationId }, signal });
    const state = states.find(candidate => candidate === data.state);
    if (!state || !Array.isArray(data.applications) || !data.applications.every(applicant)) throw invalid();
    return { state, applications: data.applications };
  },
  decide: (invitationId: string, applicationId: string, approve: boolean, signal: AbortSignal) =>
    write('pair/approve', { invitationId, applicationId, approve }, signal),
  cancel: (invitationId: string) => write('pair/cancel', { invitationId }),
  async bindings(signal: AbortSignal): Promise<Binding[]> {
    const { bindings } = await request('fnos/bindings', { signal });
    if (!Array.isArray(bindings) || !bindings.every(binding)) throw invalid();
    return bindings;
  },
  unbind: (bindingId: string, signal: AbortSignal) => write('fnos/unbind', { bindingId }, signal)
};
