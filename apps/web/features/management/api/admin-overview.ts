import type {
  LibraryAdminStorage, LibraryAdminSummary
} from '@/generated/management';
import { check, count, id, list, record, text, timestamp } from '@/lib/management-api';
import { request, resourceFormats } from './admin-client';

function scanSummary(row: Record<string, unknown>): Pick<LibraryAdminSummary, 'id' | 'name' | 'enabled' | 'scanTaskId' | 'scanState' | 'lastScan'> {
  const { enabled, scanState, lastScan, scanTaskId } = row;
  check(typeof enabled === 'boolean');
  check(scanState === null || scanState === 'RUNNING' || scanState === 'QUEUED' || scanState === 'SUCCEEDED' || scanState === 'FAILED');
  check((lastScan === null) === (scanState === null) && (scanTaskId === null) === (scanState === null));
  return {
    id: id(row.id), name: text(row.name), enabled,
    scanTaskId: scanTaskId === null ? null : id(scanTaskId),
    scanState, lastScan: lastScan === null ? null : timestamp(lastScan)
  };
}

function summary(row: unknown): LibraryAdminSummary {
  record(row);
  const { mode } = row;
  check(mode === 'FLAT' || mode === 'VOLUMES');
  const books = count(row.books);
  const added = count(row.added);
  check(added <= books);
  return {
    ...scanSummary(row), mode, books, added, formats: resourceFormats(row.formats)
  };
}

function storage(row: unknown): LibraryAdminStorage {
  record(row);
  let disk = null;
  if (row.disk !== null) {
    record(row.disk);
    disk = { totalBytes: count(row.disk.totalBytes), freeBytes: count(row.disk.freeBytes) };
    check(disk.freeBytes <= disk.totalBytes);
  }
  return { id: id(row.id), name: text(row.name), files: count(row.files), sizeBytes: count(row.sizeBytes), disk };
}

export async function fetchLibrarySummary(signal: AbortSignal) {
  return list(await request('summary', signal), summary);
}

export async function fetchLibraryStorage(signal: AbortSignal) {
  return list(await request('storage', signal), storage);
}
