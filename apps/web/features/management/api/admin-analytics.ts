import type {
  LibraryAdminBookCount, LibraryAdminCollectionStats, LibraryAdminCollectionTrend, LibraryAdminFileCount,
  LibraryAdminReadingBook, LibraryAdminReadingStats, LibraryAdminSpaceStats
} from '@/generated/management';
import { check, count, id, list, optional, record, text, timestamp } from '@/lib/management-api';
import {
  analyticsPageSize, calendarDay, periods, readingStates, sizeBands, type Period, type ReadingStatus, type SizeBand
} from '../model/admin-analytics';
import { request, resourceFormats } from './admin-client';

function bookCount(row: unknown): LibraryAdminBookCount {
  record(row);
  return { id: id(row.id), name: text(row.name), books: count(row.books) };
}

function ranking(row: unknown) {
  record(row);
  const total = count(row.total);
  const top = list(row.top, bookCount);
  check(top.length <= total);
  return { total, top };
}

export async function fetchStats(signal: AbortSignal, libraryId: string): Promise<LibraryAdminCollectionStats> {
  const data = await request('analytics/stats', signal, { libraryId });
  record(data);
  return {
    libraries: list(data.libraries, bookCount), formats: resourceFormats(data.formats),
    authors: ranking(data.authors), series: ranking(data.series), tags: ranking(data.tags)
  };
}

function book(row: Record<string, unknown>) {
  return { id: id(row.id), libraryName: text(row.libraryName), title: optional(row.title), author: optional(row.author) };
}

function paging(libraryId: string, page: number) {
  return { libraryId, page: String(page), pageSize: String(analyticsPageSize) };
}

export async function fetchTrends(
  signal: AbortSignal, libraryId: string, period: Period, bucket: string, page: number
): Promise<LibraryAdminCollectionTrend> {
  const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const data = await request('analytics/trends', signal, { ...paging(libraryId, page), timeZone, period, bucket });
  record(data);
  const points = list(data.points, (row) => {
    record(row);
    const start = text(row.start);
    check(calendarDay(start));
    return { start, added: count(row.added), cumulative: count(row.cumulative) };
  });
  check(points.length === periods.find((item) => item.value === period)?.length);
  const previous = count(data.previous);
  const selected = optional(data.selected);
  check(selected === null || points.some(({ start }) => start === selected));
  for (const [index, point] of points.entries()) {
    const prior = points[index - 1];
    check(prior ? prior.start < point.start && point.cumulative === prior.cumulative + point.added
      : point.cumulative >= previous + point.added);
  }
  const items = list(data.items, (row) => {
    record(row);
    return { ...book(row), addedAt: timestamp(row.addedAt) };
  });
  return { previous, points, selected, items };
}

function readingBook(row: unknown): LibraryAdminReadingBook {
  record(row);
  const status = readingStates.find((value) => value === row.status);
  const { progressPercent, progressAt } = row;
  check(status && (progressPercent === null || (typeof progressPercent === 'number' && progressPercent >= 0 && progressPercent <= 100)));
  check((progressPercent === null) === (progressAt === null));
  check(status !== 'UNREAD' || progressPercent === null);
  return { ...book(row), status, progressPercent, progressAt: progressAt === null ? null : timestamp(progressAt) };
}

export async function fetchReading(
  signal: AbortSignal, libraryId: string, status: ReadingStatus | undefined, page: number
): Promise<LibraryAdminReadingStats> {
  const data = await request('analytics/reading', signal, { ...paging(libraryId, page), status: status ?? '' });
  record(data);
  const libraries = list(data.libraries, (row) => {
    record(row);
    return {
      id: id(row.id), name: text(row.name), reading: count(row.reading), finished: count(row.finished), unread: count(row.unread)
    };
  });
  const items = list(data.items, readingBook);
  check(!status || items.every((item) => item.status === status));
  return { libraries, items };
}

function fileCount(row: Record<string, unknown>) {
  return { files: count(row.files), sizeBytes: count(row.sizeBytes) };
}

export async function fetchSpace(
  signal: AbortSignal, libraryId: string, band: SizeBand | undefined, page: number
): Promise<LibraryAdminSpaceStats> {
  const data = await request('analytics/space', signal, { ...paging(libraryId, page), band: band ?? '' });
  record(data);
  const bands = list(data.bands, (row): LibraryAdminFileCount => {
    record(row);
    const key = sizeBands.find((value) => value === row.band);
    check(key);
    return { ...fileCount(row), band: key, minBytes: count(row.minBytes) };
  });
  check(bands.length === sizeBands.length && bands.every((row, index) =>
    row.band === sizeBands[index] && (index === 0 ? row.minBytes === 0 : row.minBytes > bands[index - 1].minBytes)));
  const libraries = list(data.libraries, (row) => {
    record(row);
    return { ...fileCount(row), id: id(row.id), name: text(row.name) };
  });
  const largestBytes = count(data.largestBytes);
  const items = list(data.items, (row) => {
    record(row);
    const sizeBytes = count(row.sizeBytes);
    const resources = count(row.resources);
    check(sizeBytes <= largestBytes && resources > 0);
    return { sourceNodeId: id(row.sourceNodeId), libraryName: text(row.libraryName), path: text(row.path), sizeBytes, resources };
  });
  return { bands, libraries, largestBytes, items };
}
