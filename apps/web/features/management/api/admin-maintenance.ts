import type {
  LibraryAdminHistory,
  LibraryAdminOperation, LibraryAdminTrash, LibraryAdminTrashRequest
} from '@/generated/management';
import { adminData, check, count, id, list, optional, record, text, timestamp } from '@/lib/management-api';
import { request } from './admin-client';

const root = '/api/management/library/';
export const maintenancePageSize = 20;
export type OperationStatus = LibraryAdminOperation['status'] | 'all';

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
