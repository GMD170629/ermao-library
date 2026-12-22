import { catalogCsv } from './catalog-csv';
import type { AdminBook, BookSort } from './admin-catalog';

export const tableColumns = [
  { key: 'title', label: '书名', sort: 'title' },
  { key: 'author', label: '作者', sort: 'author' },
  { key: 'seriesName', label: '系列', sort: 'series' },
  { key: 'seriesIndex', label: '系列序号', sort: 'series_index' },
  { key: 'libraryName', label: '所属书库' },
  { key: 'formats', label: '格式' },
  { key: 'ready', label: '可读资源' },
  { key: 'tags', label: '标签' },
  { key: 'statusValue', label: '阅读状态' },
  { key: 'lastReadAt', label: '最近阅读', sort: 'recent_read' },
  { key: 'importedAt', label: '入库时间', sort: 'recent_import' }
] as const satisfies ReadonlyArray<{ key: keyof AdminBook | 'ready'; label: string; sort?: BookSort }>;

export type ColumnKey = typeof tableColumns[number]['key'];
export const defaultColumns: readonly ColumnKey[] = ['title', 'author', 'seriesName', 'libraryName', 'formats', 'importedAt'];

export function parseColumns(input: string | null): readonly ColumnKey[] {
  if (!input) return defaultColumns;
  const choices = input.split(',');
  const keys = tableColumns.filter(({ key }) => key === 'title' || choices.includes(key)).map(({ key }) => key);
  return choices.includes('title') ? keys : defaultColumns;
}

export function cellText(book: AdminBook, key: ColumnKey, format: {
  t: (label: string) => string; formatDate: (date: string) => string; formatNumber: (value: number) => string;
}) {
  switch (key) {
    case 'ready': return format.formatNumber(book.resourceImportSummary.ready);
    case 'formats': case 'tags': return book[key].join(', ');
    case 'statusValue': return format.t(({ UNREAD: '未读', READING: '在读', FINISHED: '已读' })[book.statusValue]);
    case 'seriesIndex': return book.seriesIndex === null ? '' : format.formatNumber(book.seriesIndex);
    case 'lastReadAt': case 'importedAt': {
      const date = book[key];
      return date ? format.formatDate(date) : '';
    }
    default: return book[key] ?? '';
  }
}

export function booksCsv(books: AdminBook[], keys: readonly ColumnKey[], format: Parameters<typeof cellText>[2]) {
  const columns = tableColumns.filter(({ key }) => keys.includes(key));
  const rows = [
    columns.map(({ label }) => format.t(label)),
    ...books.map((book) => columns.map(({ key }) => cellText(book, key, format)))
  ];
  return catalogCsv(rows);
}
