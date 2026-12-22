import type {
  LibraryAdminCandidate, LibraryAdminCandidates, LibraryAdminEntry, LibraryAdminFolder,
  LibraryAdminMove, LibraryAdminMoveConfirmation, LibraryAdminMovePreview,
  LibraryAdminMoveRequest, LibraryAdminMoves, LibraryAdminRun, LibraryAdminSelection
} from '@/generated/management';
import { adminData, check, count, id, list, optional, record, text } from '@/lib/management-api';
import { type candidateFilters, moveLabels, organizeLimit, pageSize } from '../model/admin-import';
import { pageOf, request } from './admin-client';

const root = '/api/management/library/';

function candidate(row: unknown): LibraryAdminCandidate {
  record(row);
  check(typeof row.unrecognized === 'boolean' && typeof row.missingMetadata === 'boolean');
  return {
    id: id(row.id), title: text(row.title), author: optional(row.author), libraryName: text(row.libraryName),
    unrecognized: row.unrecognized, missingMetadata: row.missingMetadata
  };
}

function pageItems<T extends { id: string }>(data: Record<string, unknown>, parse: (row: unknown) => T) {
  const total = count(data.total);
  const items = list(data.items, parse);
  check(items.length <= Math.min(total, pageSize) && new Set(items.map((row) => row.id)).size === items.length);
  return { total, items };
}

export async function fetchRecommendedCount(signal: AbortSignal) {
  const data = await request('organize', signal, { mode: 'rules', pageSize: '1' });
  record(data);
  return count(data.total);
}

export async function fetchCandidates(
  signal: AbortSignal, { libraryId, search, mode, p }: ReturnType<typeof candidateFilters>
): Promise<LibraryAdminCandidates> {
  const data = await request('organize', signal, { libraryId, search, mode, page: String(p), pageSize: String(pageSize) });
  record(data);
  return pageItems(data, candidate);
}

export async function startOrganize(signal: AbortSignal, bookIds: string[]): Promise<LibraryAdminRun> {
  check(bookIds.length > 0 && bookIds.length <= organizeLimit && new Set(bookIds).size === bookIds.length);
  const body: LibraryAdminSelection = { bookIds };
  const data = await adminData(root + 'organize', signal, { method: 'POST', body });
  record(data);
  const queued = count(data.queued);
  check(queued <= bookIds.length);
  return { runId: id(data.runId), queued };
}

function entry(row: unknown): LibraryAdminEntry {
  record(row);
  const { physicalKind } = row;
  check(physicalKind === 'DIRECTORY' || physicalKind === 'REGULAR_FILE' || physicalKind === 'SYMLINK' || physicalKind === 'OTHER');
  return {
    id: id(row.id), name: id(row.name), physicalKind,
    observedSizeBytes: row.observedSizeBytes === null ? null : count(row.observedSizeBytes)
  };
}

export async function fetchFolder(
  signal: AbortSignal, libraryId: string, parentId: string, p: number
): Promise<LibraryAdminFolder> {
  const data = await request('folders', signal, { libraryId, parentId, page: String(p), pageSize: String(pageSize) });
  record(data);
  const path = text(data.path);
  check(Boolean(path) === Boolean(parentId) && typeof data.canMove === 'boolean');
  const upId = data.upId === null ? null : id(data.upId);
  check(!upId || (parentId && parentId !== upId));
  return { ...pageItems(data, entry), path, upId, canMove: data.canMove };
}

function paths(row: unknown) {
  record(row);
  return { source: id(row.source), destination: id(row.destination) };
}

export async function previewMove(
  signal: AbortSignal, body: LibraryAdminMoveRequest, source: string
): Promise<LibraryAdminMovePreview> {
  const data = await adminData(root + 'folders/preview', signal, { method: 'POST', body });
  record(data);
  const moves = list(data.paths, paths);
  check(moves.length && moves[0].source === source && moves[0].destination === body.destination);
  return {
    planId: id(data.planId), expiresAtMs: count(data.expiresAtMs), paths: moves, directories: list(data.directories, id),
    files: count(data.files), books: count(data.books), sizeBytes: count(data.sizeBytes)
  };
}

export async function confirmMove(signal: AbortSignal, body: LibraryAdminMoveConfirmation) {
  const result = await adminData(root + 'folders/moves', signal, { method: 'POST', body });
  record(result);
  return id(result.operationId);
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
