import type {
  LibraryAdminHistory, LibraryAdminIndex, LibraryAdminIndexCheck, LibraryAdminIndexRepair,
  LibraryAdminOperation, LibraryAdminTrash, LibraryAdminTrashRequest
} from '@/generated/management';
import { adminData, check, count, id, list, optional, record, text, timestamp } from '@/lib/management-api';
import { request } from './admin-client';
import { scanSummary } from './admin-overview';

const root = '/api/management/library/';
export const maintenancePageSize = 20;
export type OperationStatus = LibraryAdminOperation['status'] | 'all';

function indexRow(row: unknown): LibraryAdminIndex {
  record(row);
  return {
    ...scanSummary(row), books: count(row.books), files: count(row.files),
    ready: count(row.ready), pending: count(row.pending), failed: count(row.failed),
    activeTasks: count(row.activeTasks)
  };
}

export async function fetchIndexes(libraryId: string, signal: AbortSignal) {
  const data = await request('index', signal, { libraryId });
  record(data);
  const libraries = list(data.libraries, indexRow);
  check(!libraryId || libraries.every((row) => row.id === libraryId));
  return libraries;
}

function parseCheck(data: unknown): LibraryAdminIndexCheck {
  record(data);
  const checked = count(data.checked);
  const staleIds = list(data.staleIds, id);
  const nextAfter = data.nextAfter === null ? null : id(data.nextAfter);
  check(staleIds.length <= checked && checked <= 1000 && (!nextAfter || checked > 0));
  return { checked, staleIds, nextAfter };
}

export async function checkIndex(libraryId: string, signal: AbortSignal, progress: (checked: number) => void) {
  const stale = new Set<string>();
  const cursors = new Set<string>();
  let checked = 0;
  let after = '';
  do {
    signal.throwIfAborted();
    const page = parseCheck(await request('index/check', signal, { libraryId, after }));
    signal.throwIfAborted();
    checked += page.checked;
    for (const key of page.staleIds) {
      check(!stale.has(key));
      stale.add(key);
    }
    progress(checked);
    after = page.nextAfter ?? '';
    check(!cursors.has(after));
    cursors.add(after);
  } while (after);
  return { checked, staleIds: Array.from(stale) };
}

export async function repairIndex(libraryId: string, staleIds: string[], signal: AbortSignal) {
  let repaired = 0;
  for (let offset = 0; offset < staleIds.length; offset += 100) {
    signal.throwIfAborted();
    const body: LibraryAdminIndexRepair = { libraryId, bookIds: staleIds.slice(offset, offset + 100) };
    const result = await adminData(root + 'index/repair', signal, { method: 'POST', body });
    record(result);
    const changed = count(result.repaired);
    check(changed <= body.bookIds.length);
    repaired += changed;
  }
  return repaired;
}

function operation(row: unknown): LibraryAdminOperation {
  record(row);
  const { status } = row;
  const moveId = row.moveId === null ? null : id(row.moveId);
  check(moveId === null || row.action === 'MOVE_FILES');
  check(status === 'available' || status === 'closed' || status === 'undone');
  const expiresAt = row.expiresAt === null ? null : timestamp(row.expiresAt);
  const undoneAt = row.undoneAt === null ? null : timestamp(row.undoneAt);
  check(status !== 'available' || (expiresAt !== null && undoneAt === null));
  return {
    status, moveId, expiresAt, undoneAt, id: id(row.id), action: id(row.action),
    actor: optional(row.actor), summary: text(row.summary), createdAt: timestamp(row.createdAt)
  };
}

export async function fetchHistory(
  search: string, action: string, status: OperationStatus, page: number, signal: AbortSignal
): Promise<LibraryAdminHistory> {
  const data = await request('history', signal, { search, action, status, page: String(page), pageSize: String(maintenancePageSize) });
  record(data);
  check(typeof data.ownOnly === 'boolean');
  const items = list(data.items, operation);
  const total = count(data.total);
  check(items.length <= Math.min(maintenancePageSize, total));
  return { items, total, ownOnly: data.ownOnly, actions: list(data.actions, id) };
}

export async function undoOperation(key: string, signal: AbortSignal) {
  const data = await adminData(`/api/library/operations/${encodeURIComponent(key)}/undo`, signal, { method: 'POST' });
  record(data);
  record(data.operation);
  check(data.restored === true && data.operation.id === key && data.operation.status === 'UNDONE');
}

export async function fetchTrash(libraryId: string, search: string, page: number, signal: AbortSignal): Promise<LibraryAdminTrash> {
  const data = await request('trash', signal, { libraryId, search, page: String(page), pageSize: String(maintenancePageSize) });
  record(data);
  const items = list(data.items, (row) => {
    record(row);
    return {
      id: id(row.id), title: optional(row.title), author: optional(row.author),
      libraryName: text(row.libraryName), updatedAt: timestamp(row.updatedAt)
    };
  });
  const total = count(data.total);
  check(items.length <= Math.min(maintenancePageSize, total));
  return { items, total };
}

export async function changeTrash(body: LibraryAdminTrashRequest, signal: AbortSignal) {
  const data = await adminData(root + 'trash', signal, { method: 'POST', body });
  record(data);
  check(count(data.changed) === body.bookIds.length);
}
