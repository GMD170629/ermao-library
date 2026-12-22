import { withBasePath } from '@/lib/base-path';

export class ManagementError extends Error {
  constructor(readonly code: string, message: string) {
    super(message);
  }
}

export class AdminAccessDenied extends ManagementError {}

export function check(condition: unknown): asserts condition {
  if (!condition) throw new Error('INVALID_LIBRARY_ADMIN_DATA');
}

export function record(value: unknown): asserts value is Record<string, unknown> {
  check(value && typeof value === 'object' && !Array.isArray(value));
}

export function list<T>(value: unknown, parse: (row: unknown) => T): T[] {
  check(Array.isArray(value));
  return value.map(parse);
}

export function count(value: unknown) {
  check(typeof value === 'number' && Number.isSafeInteger(value) && value >= 0);
  return value;
}

export function text(value: unknown) {
  check(typeof value === 'string');
  return value;
}

export function id(value: unknown) {
  check(typeof value === 'string' && value.trim());
  return value;
}

export function timestamp(value: unknown) {
  check(typeof value === 'string' && Number.isFinite(Date.parse(value)));
  return value;
}

export function optional(value: unknown) {
  return value === null ? null : text(value);
}

export async function adminData(
  path: string, signal?: AbortSignal,
  write?: { method: 'POST' | 'PATCH' | 'PUT' | 'DELETE'; body?: object }
): Promise<unknown> {
  const response = await fetch(withBasePath(path), {
    credentials: 'same-origin', cache: 'no-store', signal,
    ...(write && { method: write.method }),
    ...(write?.body && { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(write.body) })
  });
  const payload: unknown = await response.json().catch(() => null);
  if (!response.ok) {
    const error = payload && typeof payload === 'object' && 'error' in payload ? payload.error : null;
    const code = error && typeof error === 'object' && 'code' in error && typeof error.code === 'string'
      ? error.code : 'MANAGEMENT_REQUEST_FAILED';
    const message = error && typeof error === 'object' && 'message' in error && typeof error.message === 'string'
      ? error.message : '请求失败，请稍后重试';
    if (response.status === 403) throw new AdminAccessDenied(code, message);
    throw new ManagementError(code, message);
  }
  record(payload);
  check(payload.ok === true && 'data' in payload);
  return payload.data;
}
