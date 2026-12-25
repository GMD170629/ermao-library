import type { LibraryAdminMove, LibraryAdminMoves } from '@/generated/management';
import { adminData, check, count, id, optional, record, text } from '@/lib/management-api';
import { moveLabels, pageSize } from '../model/admin-import';
import { pageOf, request } from './admin-client';

const root = '/api/management/library/';

function paths(row: unknown) {
  record(row);
  return { source: id(row.source), destination: id(row.destination) };
}

export async function cancelMove(signal: AbortSignal, { id, libraryId }: LibraryAdminMove) {
  const query = new URLSearchParams({ libraryId });
  const result = await adminData(root + 'folders/moves/' + encodeURIComponent(id) + '/cancel?' + query, signal, { method: 'POST' });
  record(result);
  check(result.operationId === id);
}

function move(row: unknown): LibraryAdminMove {
  record(row);
  const status = id(row.status);
  check(Object.hasOwn(moveLabels, status) && typeof row.cancelRequested === 'boolean');
  return {
    ...paths(row), id: id(row.id), libraryId: id(row.libraryId), libraryName: text(row.libraryName),
    createdAtMs: count(row.createdAtMs), status, cancelRequested: row.cancelRequested, errorCode: optional(row.errorCode)
  };
}

export async function fetchMoves(
  signal: AbortSignal, libraryId: string, operationId: string, p: number
): Promise<LibraryAdminMoves> {
  const result = pageOf(await request('folders/moves', signal, {
    libraryId, operationId, page: String(p), pageSize: String(pageSize)
  }), move);
  check(result.items.length <= pageSize && (!operationId || result.items.length <= 1));
  check(result.items.every((row) => (!libraryId || row.libraryId === libraryId) && (!operationId || row.id === operationId)));
  return result;
}
