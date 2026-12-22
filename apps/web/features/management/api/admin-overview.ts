import type {
  LibraryAdminChange, LibraryAdminChanges, LibraryAdminCounts, LibraryAdminIssue,
  LibraryAdminIssues, LibraryAdminStorage, LibraryAdminSummary
} from '@/generated/management';
import { check, count, id, list, record, text, timestamp } from '@/lib/management-api';
import { request, resourceFormats } from './admin-client';
import type { ChangeKind, IssueKind } from '../model/admin-overview';

export function scanSummary(row: Record<string, unknown>): Pick<LibraryAdminSummary, 'id' | 'name' | 'enabled' | 'scanTaskId' | 'scanState' | 'lastScan'> {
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

function change(row: unknown): LibraryAdminChange {
  record(row);
  const { kind } = row;
  check(kind === 'added' || kind === 'metadata' || kind === 'scanned' || kind === 'scan_failed');
  return {
    kind, id: id(row.id), libraryName: text(row.libraryName), at: timestamp(row.at),
    title: row.title === null ? null : text(row.title), author: row.author === null ? null : text(row.author)
  };
}

function issue(row: unknown): LibraryAdminIssue {
  record(row);
  return {
    id: id(row.id), libraryName: text(row.libraryName),
    title: row.title === null ? null : text(row.title), at: timestamp(row.at)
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

export async function fetchChanges(
  signal: AbortSignal, libraryId: string, kind: ChangeKind, days: string, page: number
): Promise<LibraryAdminChanges> {
  const row = await request('changes', signal, { libraryId, kind, days, page: String(page) });
  record(row);
  check(typeof row.hasMore === 'boolean');
  return { items: list(row.items, change), hasMore: row.hasMore };
}

export async function fetchIssueCounts(signal: AbortSignal, libraryId: string): Promise<LibraryAdminCounts> {
  const row = await request('issue-counts', signal, { libraryId });
  record(row);
  return {
    failed: count(row.failed), review: count(row.review), unreadable: count(row.unreadable),
    author: count(row.author), cover: count(row.cover)
  };
}

export async function fetchIssues(
  signal: AbortSignal, libraryId: string, kind: IssueKind, page: number
): Promise<LibraryAdminIssues> {
  const row = await request('issues', signal, { libraryId, kind, page: String(page) });
  record(row);
  check(row.kind === kind && typeof row.hasMore === 'boolean');
  return { kind, items: list(row.items, issue), hasMore: row.hasMore };
}

export async function fetchLibraryStorage(signal: AbortSignal) {
  return list(await request('storage', signal), storage);
}
