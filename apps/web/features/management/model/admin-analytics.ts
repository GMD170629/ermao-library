import type {
  LibraryAdminCollectionTrend, LibraryAdminFileCount, LibraryAdminReadingBook, LibraryAdminReadingLibrary
} from '@/generated/management';
import { commonFilters } from './admin-catalog';
import { fileSize } from './admin-overview';

export const analyticsPageSize = 8;
export const periods = [
  { value: '7d', label: '近 7 天', short: '7 天', length: 7 },
  { value: '30d', label: '近 30 天', short: '30 天', length: 30 },
  { value: '12m', label: '近 12 个月', short: '12 个月', length: 12 }
] as const;
export type Period = typeof periods[number]['value'];
export type ReadingStatus = LibraryAdminReadingBook['status'];
export const readingStates = ['READING', 'FINISHED', 'UNREAD'] as const satisfies readonly ReadingStatus[];
export const readingLabels = { READING: '在读', FINISHED: '已读', UNREAD: '未读' } satisfies Record<ReadingStatus, string>;
export type SizeBand = LibraryAdminFileCount['band'];
export const sizeBands = ['xs', 'sm', 'md', 'lg', 'xl'] as const satisfies readonly SizeBand[];

export function calendarDay(value: string | null): value is string {
  if (!value || value.startsWith('0000') || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(value);
  return Number.isFinite(date.valueOf()) && date.toISOString().slice(0, 10) === value;
}

export function analyticsFilters(params: Pick<URLSearchParams, 'get'>) {
  const { libraryId, p } = commonFilters(params);
  const bucket = params.get('bucket');
  return {
    libraryId, p, bucket: calendarDay(bucket) ? bucket : '',
    period: periods.find(({ value }) => value === params.get('period'))?.value ?? '30d',
    status: readingStates.find((value) => value === params.get('status')),
    band: sizeBands.find((value) => value === params.get('band'))
  };
}

export type AnalyticsFilters = ReturnType<typeof analyticsFilters>;

export function trendSummary({ points, previous, selected }: LibraryAdminCollectionTrend) {
  const added = points.reduce((sum, point) => sum + point.added, 0);
  return {
    added, difference: added - previous,
    active: points.filter((point) => point.added > 0).length,
    peak: Math.max(...points.map((point) => point.added)),
    matching: points.find((point) => point.start === selected)?.added ?? added
  };
}

export function readingCounts(libraries: LibraryAdminReadingLibrary[]) {
  const counts = { READING: 0, FINISHED: 0, UNREAD: 0 };
  for (const library of libraries) {
    counts.READING += library.reading;
    counts.FINISHED += library.finished;
    counts.UNREAD += library.unread;
  }
  return { ...counts, total: counts.READING + counts.FINISHED + counts.UNREAD };
}

export function bandLabel(bands: LibraryAdminFileCount[], index: number, locale: string) {
  const start = fileSize(bands[index].minBytes, locale);
  const next = bands[index + 1];
  if (!next) return '≥ ' + start;
  const end = fileSize(next.minBytes, locale);
  return index === 0 ? '< ' + end : start + ' – < ' + end;
}
