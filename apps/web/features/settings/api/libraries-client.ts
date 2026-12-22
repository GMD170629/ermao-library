import { adminData, check, count, id, list, optional, record, text } from '../../../lib/management-api';
import type { OrganizationMode } from '../model/organization-mode';

export type DirectoryNode = {
  mountedOnly?: boolean;
  name: string;
  path: string;
  readable: boolean;
  mountRoot?: string | null;
  error?: string | null;
  children: Array<{ name: string; path: string; readable: boolean; mountRoot?: string | null }>;
};

export class LibraryApiError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'LibraryApiError';
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function parseDirectoryNode(value: unknown): DirectoryNode | null {
  if (!isRecord(value) || typeof value.name !== 'string'
    || typeof value.path !== 'string' || typeof value.readable !== 'boolean'
    || !Array.isArray(value.children)) return null;
  const children = value.children.map((child) => {
    if (!isRecord(child) || typeof child.name !== 'string'
      || typeof child.path !== 'string' || typeof child.readable !== 'boolean') return null;
    if (child.mountRoot != null && typeof child.mountRoot !== 'string') return null;
    return { name: child.name, path: child.path, readable: child.readable, mountRoot: child.mountRoot ?? null };
  });
  if (children.some((child) => child === null)) return null;
  if (value.mountRoot != null && typeof value.mountRoot !== 'string') return null;
  if (value.mountedOnly != null && typeof value.mountedOnly !== 'boolean') return null;
  return {
    name: value.name,
    mountedOnly: value.mountedOnly === true,
    path: value.path,
    readable: value.readable,
    mountRoot: value.mountRoot ?? null,
    error: typeof value.error === 'string' || value.error === null ? value.error : null,
    children: children.filter((child) => child !== null)
  };
}

export async function loadLibraryDirectory(
  path?: string,
  signal?: AbortSignal
): Promise<DirectoryNode> {
  const query = path ? `?path=${encodeURIComponent(path)}` : '';
  const response = await fetch(`/api/libraries/tree${query}`, {
    cache: 'no-store', credentials: 'same-origin', signal
  });
  const payload: unknown = await response.json();
  const data = isRecord(payload) && isRecord(payload.data) ? payload.data : null;
  const node = parseDirectoryNode(data?.node);
  if (!response.ok || !isRecord(payload) || payload.ok !== true || !node) {
    const message = isRecord(payload) && isRecord(payload.error)
      && typeof payload.error.message === 'string'
      ? payload.error.message : '读取目录树失败';
    throw new Error(message);
  }
  return node;
}

export type LibraryRules = {
  name: string;
  rootPath: string;
  organizationMode: OrganizationMode;
  filenameTemplate?: string | null;
  ignorePatterns: string | null;
  ignoreHidden: boolean;
  minFileSizeBytes: number;
  allowEmptyLibraryCleanup: boolean;
};

export type ConfiguredLibrary = LibraryRules & { id: string; enabled: boolean };

function parseSource(value: unknown): ConfiguredLibrary {
  record(value);
  const { organizationMode, enabled, ignoreHidden, allowEmptyLibraryCleanup } = value;
  check(organizationMode === 'FLAT' || organizationMode === 'VOLUMES');
  check(typeof enabled === 'boolean' && typeof ignoreHidden === 'boolean' && typeof allowEmptyLibraryCleanup === 'boolean');
  return {
    id: id(value.id), name: text(value.name), rootPath: id(value.rootPath), organizationMode, enabled,
    filenameTemplate: optional(value.filenameTemplate ?? null), ignorePatterns: optional(value.ignorePatterns ?? null),
    ignoreHidden, minFileSizeBytes: count(value.minFileSizeBytes), allowEmptyLibraryCleanup
  };
}

export async function loadConfiguredLibraries(signal: AbortSignal): Promise<ConfiguredLibrary[]> {
  const data = await adminData('/api/libraries', signal);
  record(data);
  return list(data.libraries, parseSource);
}

export async function saveLibrary(
  libraryId: string | null, changes: LibraryRules | { enabled: boolean }, signal: AbortSignal
): Promise<ConfiguredLibrary> {
  const path = libraryId ? '/api/libraries/' + encodeURIComponent(libraryId) : '/api/libraries';
  const result = await adminData(path, signal, { method: libraryId ? 'PATCH' : 'POST', body: changes });
  record(result);
  const library = parseSource(result.library);
  check(!libraryId || library.id === libraryId);
  if ('enabled' in changes) check(library.enabled === changes.enabled);
  return library;
}

export async function reorderLibraries(libraryIds: string[], signal?: AbortSignal): Promise<void> {
  const data = await adminData('/api/libraries/order', signal, { method: 'PUT', body: { libraryIds } });
  record(data);
  const rows = list(data.libraries, parseSource);
  check(rows.length === libraryIds.length && rows.every((row, index) => row.id === libraryIds[index]));
}

export async function deleteLibrary(libraryId: string, signal?: AbortSignal): Promise<void> {
  try {
    const data = await adminData('/api/libraries/' + encodeURIComponent(libraryId), signal, { method: 'DELETE' });
    record(data);
    check(data.deleted === true && data.id === libraryId);
  } catch (error) {
    if (signal?.aborted) throw error;
    throw new LibraryApiError(error instanceof Error ? error.message : '删除书库失败');
  }
}
