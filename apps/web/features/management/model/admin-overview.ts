import type { LibraryAdminCounts, LibraryAdminIssues, LibraryAdminSummary } from '@/generated/management';

export type IssueKind = LibraryAdminIssues['kind'];
export const issueKinds: readonly IssueKind[] = ['import', 'review', 'unreadable', 'author', 'cover'];
export const changeKinds = ['all', 'added', 'metadata', 'scan'] as const;
export type ChangeKind = typeof changeKinds[number];

export function issueCount(counts: LibraryAdminCounts, kind: IssueKind) {
  return counts[kind === 'import' ? 'failed' : kind];
}

export function overviewFilters(params: Pick<URLSearchParams, 'get'>) {
  const page = Number(params.get('p'));
  const days = params.get('days');
  return {
    libraryId: params.get('libraryId') ?? '',
    page: Number.isSafeInteger(page) && page > 0 && page <= 1_000_000 ? page : 1,
    days: days === '0' || days === '7' ? days : '30',
    kind: changeKinds.find((item) => item === params.get('kind')) ?? 'all',
    issue: issueKinds.find((item) => item === params.get('issue'))
  };
}

export function overviewHref(tab: 'issues' | 'changes', filters: Record<string, string | number | undefined>) {
  const params = new URLSearchParams({ page: tab });
  for (const [key, value] of Object.entries(filters)) {
    if (value !== undefined && value !== '' && !(key === 'p' && value === 1)) params.set(key, String(value));
  }
  return `/admin?${params}`;
}

export function resourceTotal(library: LibraryAdminSummary) {
  return library.formats.reduce((sum, item) => sum + item.count, 0);
}

export function summarizeLibraries(libraries: LibraryAdminSummary[]) {
  const formats = new Map<string, number>();
  let books = 0;
  let added = 0;
  let resources = 0;
  for (const library of libraries) {
    books += library.books;
    added += library.added;
    for (const item of library.formats) {
      resources += item.count;
      formats.set(item.format, (formats.get(item.format) ?? 0) + item.count);
    }
  }
  return {
    books, added, resources,
    formats: [...formats].sort((a, b) => b[1] - a[1])
  };
}

export function fileSize(bytes: number, locale: string) {
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB', 'PiB'];
  let unit = 0;
  while (bytes >= 1024 && unit < units.length - 1) {
    bytes /= 1024;
    unit++;
  }
  return `${new Intl.NumberFormat(locale, { maximumFractionDigits: 2 }).format(bytes)} ${units[unit]}`;
}

export const scanLabels = { QUEUED: '等待扫描', RUNNING: '扫描中', FAILED: '扫描失败', SUCCEEDED: '扫描完成' };
