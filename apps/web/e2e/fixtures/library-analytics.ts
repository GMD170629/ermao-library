import type { Page } from '@playwright/test';
import type {
  LibraryAdminCollectionStats, LibraryAdminCollectionTrend, LibraryAdminReadingStats
} from '../../generated/management';
import { adminSession } from './admin-session';

const a = { id: 'a', name: '文库 A' };
const b = { id: 'b', name: '自然与科学' };
const titles = ['潮汐手记', '北方慢车', '日落之前', '溪流与苔藓', '灯塔来信', '月下的花园', '独行的云', '星图'];
const authors = ['方远', '林晓舟', '夏川', '许清', '南枝'];
const at = '2026-12-07T09:00:00Z';
const book = (index: number, library = a) => ({
  id: 'book-' + index, title: titles[index % titles.length], author: authors[index % authors.length], libraryName: library.name
});

export function analyticsStats(scoped: boolean): LibraryAdminCollectionStats {
  return {
    libraries: scoped ? [{ ...a, books: 27 }] : [{ ...a, books: 27 }, { ...b, books: 13 }],
    formats: [{ format: 'EPUB', count: 19 }, { format: 'TXT', count: 9 }, { format: 'PDF', count: scoped ? 2 : 15 }],
    authors: { total: 5, top: authors.map((name, index) => ({ id: String(index), name, books: [10, 8, 6, 4, 3][index] })) },
    series: { total: 1, top: [{ id: 's & 1', name: '西岸纪事', books: 6 }] },
    tags: { total: 2, top: [{ id: 't', name: '山川', books: 11 }, { id: 'q', name: '=1+2', books: 1 }] }
  };
}

function trends(params: URLSearchParams): LibraryAdminCollectionTrend {
  const months = params.get('period') === '12m';
  const values = months ? [1, 2, 1, 4, 2, 3, 1, 5, 4, 3, 2, 6] : params.get('period') === '7d'
    ? [1, 2, 0, 3, 2, 0, 2] : [1, 2, 0, 1, 0, 1, 0, 3, 1, 0, 1, 0, 2, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1, 2, 0, 3, 2, 0, 2];
  const total = params.has('libraryId') ? 27 : 40;
  const counts = months && total === 27 ? values.map((amount) => Math.min(amount, 2)) : values;
  const baseline = total - counts.reduce((sum, value) => sum + value, 0);
  let cumulative = baseline;
  const points = counts.map((added, i) => {
    cumulative += added;
    return { added, cumulative, start: new Date(months ? Date.UTC(2026, i, 1) : Date.UTC(2026, 11, 8 - counts.length + i)).toISOString().slice(0, 10) };
  });
  const selected = params.get('bucket');
  const page = Number(params.get('page'));
  const items = points.slice().reverse().filter((point) => !selected || point.start === selected)
    .flatMap((point) => Array<string>(point.added).fill(point.start))
    .map((day, i) => ({ ...book(i), addedAt: day + 'T09:00:00Z' })).slice((page - 1) * 8, page * 8);
  return { points, previous: Math.min(6, baseline), selected, items };
}

function reading(params: URLSearchParams): LibraryAdminReadingStats {
  const libraries = [{ ...a, unread: 12, reading: 5, finished: 10 }];
  if (!params.has('libraryId')) libraries.push({ ...b, unread: 7, reading: 3, finished: 3 });
  const states = ['READING', 'FINISHED', 'READING', 'READING', 'FINISHED', 'READING', 'FINISHED', 'READING'] as const;
  const status = params.get('status');
  const page = Number(params.get('page'));
  const count = libraries.reduce((sum, row) => sum + (
    status === 'READING' ? row.reading : status === 'UNREAD' ? row.unread : status === 'FINISHED' ? row.finished
      : row.unread + row.reading + row.finished
  ), 0);
  const items: LibraryAdminReadingStats['items'] = Array.from({ length: Math.min(8, Math.max(0, count - (page - 1) * 8)) }, (_, i) => {
    const state = status === 'UNREAD' || status === 'FINISHED' || status === 'READING' ? status : states[i];
    return { ...book(i + (page - 1) * 8, libraries[i % libraries.length]), status: state,
      progressAt: state === 'UNREAD' ? null : new Date(Date.parse(at) - 36000000 * i).toISOString(),
      progressPercent: state === 'UNREAD' ? null : state === 'FINISHED' ? 100 : [67, 44, 52, 23, 86, 78, 48, 31][i] };
  });
  return { libraries, items };
}

export async function analyticsSession(page: Page, locale: string, manager = true) {
  await adminSession(page, locale, manager);
  const requests: URL[] = [];
  await page.route('**/api/management/library/analytics/**', (route) => {
    const url = new URL(route.request().url());
    requests.push(url);
    const params = url.searchParams;
    const data = url.pathname.endsWith('/trends') ? trends(params)
      : url.pathname.endsWith('/reading') ? reading(params) : analyticsStats(params.has('libraryId'));
    return route.fulfill({ json: { ok: true, data } });
  });
  return requests;
}
