import type { LibraryAdminBook } from '@/generated/management';
import type { ManagementBookSummary } from '../../library/public';

export type AdminBook = ManagementBookSummary & Pick<LibraryAdminBook, 'libraryName' | 'seriesIndex' | 'formats'>;
export type SelectedBook = Pick<AdminBook, 'id' | 'title' | 'libraryName' | 'author'> & { path?: string };
export type Selection = ReadonlyMap<string, SelectedBook>;
export const selectionLimit = 500;

export function toggleSelection(selected: Selection, books: SelectedBook[]): Selection {
  const remove = books.every((book) => selected.has(book.id));
  const next = new Map(selected);
  for (const { id, title, author, libraryName, path } of books) {
    if (remove) next.delete(id);
    else next.set(id, { id, title, author, libraryName, ...(path ? { path } : {}) });
  }
  return next.size > selectionLimit ? selected : next;
}

export const overviewTabs = ['overview', 'changes', 'issues', 'storage'] as const;

export const maintenanceTabs = ['backups', 'migration'] as const;
export type MaintenanceTab = typeof maintenanceTabs[number];

export const analyticsTabs = ['stats', 'trends', 'reading', 'space'] as const;
export type AnalyticsTab = typeof analyticsTabs[number];

export const importTabs = ['import', 'index', 'folders', 'organize'] as const;
export type ImportTab = typeof importTabs[number];

export const taskTabs = ['tasks', 'queue', 'moves', 'history'] as const;
export type TaskTab = typeof taskTabs[number];

export const healthTabs = ['duplicates', 'damaged', 'missing', 'incomplete', 'gaps', 'quality'] as const;
export type HealthTab = typeof healthTabs[number];

export const metadataTabs = ['authors', 'series', 'tags', 'publishers', 'fields'] as const;
export type MetadataTab = typeof metadataTabs[number];

export const catalogTabs = ['table', 'bulk', 'editions', 'resources', 'trash'] as const;
export type CatalogTab = typeof catalogTabs[number];
export type BookTab = Extract<CatalogTab, 'table' | 'bulk'>;

export function isBookTab(tab: string): tab is BookTab {
  return tab === 'table' || tab === 'bulk';
}

export const bookSorts = [
  { value: 'recent_import', label: '入库时间' }, { value: 'updated', label: '更新时间' },
  { value: 'title', label: '书名' }, { value: 'author', label: '作者' },
  { value: 'series', label: '系列' }, { value: 'series_index', label: '系列序号' },
  { value: 'recent_read', label: '最近阅读' }
] as const;
export type BookSort = typeof bookSorts[number]['value'];
export function initialDirection(sort: BookSort) {
  return sort === 'recent_import' || sort === 'updated' || sort === 'recent_read' ? 'desc' : 'asc';
}

export const resourceStates = [
  { value: 'all', label: '全部状态' }, { value: 'readable', label: '可读资源' }, { value: 'ready', label: '可用' },
  { value: 'pending', label: '处理中' }, { value: 'failed', label: '有异常' },
  { value: 'disabled', label: '已停用' }
] as const;
export const resourceOrders = [
  { value: 'recent', label: '最近入库' }, { value: 'path', label: '按路径排序' },
  { value: 'largest', label: '占用空间从大到小' }
] as const;

type Params = Pick<URLSearchParams, 'get'>;

export function commonFilters(params: Params) {
  const page = Number(params.get('p'));
  return {
    libraryId: params.get('libraryId') ?? '',
    search: (params.get('search') ?? '').trim().slice(0, 256),
    p: Number.isSafeInteger(page) && page > 0 && page <= 1_000_000 ? page : 1
  };
}

export function bookFilters(params: Params) {
  const sort = bookSorts.find((item) => item.value === params.get('sort'))?.value ?? 'recent_import';
  const requested = params.get('direction');
  const direction = requested === 'asc' || requested === 'desc' ? requested : initialDirection(sort);
  const size = params.get('size');
  const facetKind = params.get('facetKind');
  const facetId = params.get('facetId')?.trim() ?? '';
  const hasFacet = (facetKind === 'AUTHOR' || facetKind === 'TAG' || facetKind === 'SERIES') &&
    facetId.length > 0 && facetId.length <= 191;
  return {
    facetKind: hasFacet ? facetKind : '', facetId: hasFacet ? facetId : '',
    facetName: hasFacet ? (params.get('facetName') ?? '').trim().slice(0, 500) : '',
    ...commonFilters(params), sort, direction, size: size === '50' || size === '100' ? size : '20',
    filters: params.get('filters') ?? ''
  };
}

export function resourceFilters(params: Params) {
  return {
    ...commonFilters(params), bookId: params.get('bookId') ?? '', sourceNodeId: params.get('sourceNodeId') ?? '', format: params.get('format') ?? '',
    state: resourceStates.find((option) => option.value === params.get('state'))?.value ?? 'all',
    order: resourceOrders.find((option) => option.value === params.get('order'))?.value ?? 'recent'
  };
}

export type BookFilters = ReturnType<typeof bookFilters>;
export type ResourceFilters = ReturnType<typeof resourceFilters>;

export type ManagementTab = typeof overviewTabs[number] | CatalogTab | MetadataTab | HealthTab | ImportTab | TaskTab | AnalyticsTab | MaintenanceTab;

type Query = Record<string, string | number | readonly string[] | undefined>;
export function catalogHref(tab: ManagementTab, filters: Query = {}): string {
  const path = '/settings/' + tab;
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(filters)) {
    if (value === undefined || value === '' || (key === 'p' && value === 1)) continue;
    if (Array.isArray(value)) {
      for (const item of value) search.append(key, item);
    } else {
      search.set(key, String(value));
    }
  }
  return search.size ? path + '?' + search.toString() : path;
}

export function bookParams(filters: BookFilters) {
  const params = new URLSearchParams({ sort: filters.sort, sortDirection: filters.direction });
  if (filters.libraryId) params.set('libraryId', filters.libraryId);
  if (filters.search) params.set('search', filters.search);
  if (filters.filters) params.set('filters', filters.filters);
  if (filters.facetKind && filters.facetId) {
    params.set('facetKind', filters.facetKind);
    params.set('facetId', filters.facetId);
  }
  return params.toString();
}

export function comparisonHref(selected: Selection) {
  return catalogHref('editions', { bookId: Array.from(selected.keys()) });
}

export function filesHref(bookId: string) {
  return catalogHref('resources', { bookId });
}

export function bookHref(bookId: string) {
  return `/books/${encodeURIComponent(bookId)}`;
}
