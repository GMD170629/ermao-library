import type { LibraryAdminField, LibraryAdminPublisher, LibraryFacetView } from '@/generated/management';
import { catalogHref, commonFilters } from './admin-catalog';

export const metadataPageSize = 20;
export const names = {
  authors: { kind: 'AUTHOR', label: '作者', search: '搜索作者或别名' },
  series: { kind: 'SERIES', label: '系列', search: '搜索系列或别名' },
  tags: { kind: 'TAG', label: '标签', search: '搜索标签或别名' },
  publishers: { kind: 'PUBLISHER', label: '出版社', search: '搜索出版社' }
} as const;
export type NamesTab = keyof typeof names;
export const metadataOrders = [
  { value: 'books', label: '图书数量' }, { value: 'name', label: '名称排序' }, { value: 'updated', label: '最近更新' }
] as const;
export type MetadataOrder = typeof metadataOrders[number]['value'];
export const fieldKinds = {
  TEXT: '文本', NUMBER: '数字', DATE: '日期', BOOLEAN: '是非'
} as const;
export const fieldStatus = [
  { value: 'all', label: '全部图书' }, { value: 'filled', label: '已填写' }, { value: 'empty', label: '未填写' },
  { value: 'true', label: '是' }, { value: 'false', label: '否' }
] as const;
export type FieldStatus = typeof fieldStatus[number]['value'];
export type FieldKind = LibraryAdminField['kind'];

export type Publisher = LibraryAdminPublisher & { kind: 'PUBLISHER'; id: string };
export type Facet = {
  id: string; kind: LibraryFacetView['kind']; name: string; books: number;
  updatedAt: string; aliases: string[]; editVersion: string | null;
};
export type NameItem = Facet | Publisher;
export type NameEdit =
  | { mode: 'rename' | 'remove'; item: NameItem; resourceId?: string; title?: string }
  | { mode: 'merge'; items: NameItem[] };

export function editable(item: NameItem) {
  return item.kind === 'PUBLISHER' || Boolean(item.editVersion);
}

export function nameFilters(params: Pick<URLSearchParams, 'get'>) {
  const order = metadataOrders.find(({ value }) => value === params.get('order'))?.value ?? 'books';
  return { ...commonFilters(params), order };
}

export function fieldBookFilters(params: Pick<URLSearchParams, 'get'>) {
  const status = fieldStatus.find(({ value }) => value === params.get('status'))?.value ?? 'all';
  return { ...commonFilters(params), status };
}

export function relatedBooksHref(item: NameItem, filters: ReturnType<typeof nameFilters>) {
  if (item.kind === 'PUBLISHER') return catalogHref('publishers', { ...filters, publisher: item.name, from: filters.p, p: 1 });
  return facetBooksHref(item, filters.libraryId);
}

export function facetBooksHref(item: Pick<Facet, 'kind' | 'id' | 'name'>, libraryId: string) {
  return catalogHref('table', {
    libraryId, facetKind: item.kind, facetId: item.id, facetName: item.name,
    sort: item.kind === 'SERIES' ? 'series_index' : 'title'
  });
}

export function fieldValueLabel(value: string, kind: FieldKind, locale: string) {
  if (kind === 'DATE') {
    const date = new Date(value + 'T00:00:00Z');
    if (Number.isFinite(date.valueOf())) return new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeZone: 'UTC' }).format(date);
  }
  if (kind === 'NUMBER') {
    // Avoid converting an exact number (for example a price) to a JS double.
    const [integer, decimal] = value.split('.');
    if (/^-?[0-9]+$/.test(integer)) {
      const whole = new Intl.NumberFormat(locale).format(BigInt(integer));
      return (integer === '-0' ? '-' : '') + whole + (decimal ? '.' + decimal : '');
    }
  }
  return value;
}
