import type {
  LibraryAdminDuplicateGroup, LibraryAdminDuplicates, LibraryAdminFileBatch, LibraryAdminFileFinding,
  LibraryAdminHealthBook, LibraryAdminHealthReport, LibraryAdminVolumeGap, LibraryAdminVolumeGaps
} from '@/generated/management';
import { check, count, id, list, optional, record, text } from '@/lib/management-api';
import {
  fileProblems, healthPageSize, reportIssues, type duplicateFilters, type FileIssue,
  type gapFilters, type HealthIssue, type reportFilters, type ReportTab
} from '../model/admin-health';
import { pageOf, request } from './admin-client';

function duplicateGroup(row: unknown): LibraryAdminDuplicateGroup {
  record(row);
  const books = count(row.books);
  const members = list(row.members, (item) => {
    record(item);
    return {
      id: id(item.id), title: text(item.title), author: optional(item.author),
      libraryName: text(item.libraryName), path: text(item.path)
    };
  });
  check(members.length >= 2 && members.length <= Math.min(4, books));
  check(new Set(members.map((member) => member.id)).size === members.length);
  return { key: id(row.key), books, members };
}

export async function fetchDuplicates(
  signal: AbortSignal, { match, libraryId, group, search, p }: ReturnType<typeof duplicateFilters>
): Promise<LibraryAdminDuplicates> {
  const data = await request('health/duplicates', signal, { match, libraryId, group, search, page: String(p) });
  const page = pageOf(data, duplicateGroup);
  check(!group || (page.items.length <= 1 && page.items.every((item) => item.key === group)));
  return page;
}

function gap(row: unknown): LibraryAdminVolumeGap {
  record(row);
  const previous = count(row.previous);
  const following = count(row.following);
  check(previous > 0 && following > previous + 1);
  const { source } = row;
  check(source === 'series' || source === 'volumes');
  const bookId = row.bookId === null ? null : id(row.bookId);
  const libraryName = optional(row.libraryName);
  check(source === 'series' ? !bookId && libraryName === null : bookId && libraryName !== null);
  return { source, bookId, name: text(row.name), libraryName, previous, following };
}

export async function fetchGaps(
  signal: AbortSignal, { source, libraryId, search, p }: ReturnType<typeof gapFilters>
): Promise<LibraryAdminVolumeGaps> {
  return pageOf(await request('health/gaps', signal, {
    source, libraryId, search, page: String(p), pageSize: String(healthPageSize)
  }), gap);
}

export async function fetchReport(
  signal: AbortSignal, tab: ReportTab, { libraryId, issue, search, p }: ReturnType<typeof reportFilters>
): Promise<LibraryAdminHealthReport> {
  const data = await request('health/' + tab, signal, {
    issue, libraryId, search, page: String(p), pageSize: String(healthPageSize)
  });
  record(data);
  const parseIssue = (value: unknown): HealthIssue => {
    const key = reportIssues[tab].find((option) => option === value);
    check(key);
    return key;
  };
  const affected = count(data.affected);
  const counts = list(data.counts, (row) => {
    record(row);
    const found = count(row.count);
    check(found <= affected);
    return { issue: parseIssue(row.issue), count: found };
  });
  const totals = new Map(counts.map((item) => [item.issue, item.count]));
  check(totals.size === counts.length && totals.size === reportIssues[tab].length);
  const total = count(data.total);
  check(total === (issue === 'all' ? affected : totals.get(issue)));
  const items = list(data.items, (row): LibraryAdminHealthBook => {
    record(row);
    const issues = list(row.issues, parseIssue);
    check(issues.length > 0 && new Set(issues).size === issues.length && (issue === 'all' || issues.includes(issue)));
    return {
      id: id(row.id), title: text(row.title), author: optional(row.author), libraryName: text(row.libraryName), issues
    };
  });
  check(items.length <= Math.min(total, healthPageSize));
  return { affected, counts, total, items };
}

function knownIssue(issue: unknown): issue is FileIssue {
  return typeof issue === 'string' && Object.hasOwn(fileProblems, issue);
}

function finding(row: unknown): LibraryAdminFileFinding {
  record(row);
  check(knownIssue(row.issue));
  return {
    bookId: id(row.bookId), title: text(row.title), libraryName: text(row.libraryName),
    path: text(row.path), issue: row.issue
  };
}

export async function fetchFileBatch(
  signal: AbortSignal, libraryId: string, after: string
): Promise<LibraryAdminFileBatch> {
  const data = await request('health/files', signal, { libraryId, after });
  record(data);
  const checked = count(data.checked);
  const textSamples = count(data.textSamples);
  const total = data.total === null ? null : count(data.total);
  const nextCursor = data.nextCursor === null ? null : id(data.nextCursor);
  const items = list(data.items, finding);
  check((total === null) === Boolean(after));
  check(items.length <= checked && (nextCursor === null || (checked > 0 && nextCursor > after)));
  check(textSamples <= checked && items.filter((item) => fileProblems[item.issue].category === 'quality').length <= textSamples);
  return { total, checked, textSamples, nextCursor, items };
}
