import type {
  LibraryAdminField, LibraryAdminFieldBook, LibraryAdminFieldBooks, LibraryAdminFieldValues, LibraryAdminFields,
  LibraryAdminNewField, LibraryAdminPublisherChange, LibraryAdminPublisherResource, LibraryAdminPublisherResources,
  LibraryAdminRenameField
} from '@/generated/management';
import { adminData, check, count, id, list, optional, record, text, timestamp } from '@/lib/management-api';
import { deleteLibraryFacet, fetchLibraryFacets, mergeLibraryFacets, renameLibraryFacet } from '../../organize/public';
import {
  editable, metadataPageSize, names, type FieldStatus, type MetadataOrder, type NameEdit, type NameItem, type NamesTab, type Publisher
} from '../model/admin-metadata';
import { request } from './admin-client';

type PageQuery = { p: number; search: string };
const prefix = '/api/management/library/';

function pageParams({ p, search }: PageQuery) {
  return { page: String(p), pageSize: String(metadataPageSize), search };
}

function parsePage<T>(data: unknown, parse: (row: unknown) => T) {
  record(data);
  const total = count(data.total);
  const items = list(data.items, parse);
  check(items.length <= Math.min(total, metadataPageSize));
  return { items, total };
}

function publisher(row: unknown): Publisher {
  record(row);
  const books = count(row.books);
  const resources = count(row.resources);
  check(resources >= books && books > 0);
  return { id: id(row.name), name: id(row.name), kind: 'PUBLISHER', books, resources, updatedAt: timestamp(row.updatedAt) };
}

export async function fetchNames(
  signal: AbortSignal, tab: NamesTab, filters: PageQuery & { order: MetadataOrder; libraryId: string }
): Promise<{ items: NameItem[]; total: number }> {
  const { kind } = names[tab];
  const { libraryId, order, search, p } = filters;
  if (kind === 'PUBLISHER') {
    const data = await request('publishers', signal, { ...pageParams(filters), libraryId, order });
    return parsePage(data, publisher);
  }
  const { facets, total } = await fetchLibraryFacets({ signal, libraryId, search, order, kind, page: p, pageSize: metadataPageSize });
  const items = facets.map(({ id, name, bookCount, updatedAt, aliases, editVersion }) => ({
    id, name, books: bookCount, kind, updatedAt, aliases, editVersion: editVersion ?? null
  }));
  return { items, total };
}

export async function fetchPublisherResources(
  signal: AbortSignal, name: string, libraryId: string, page: number
): Promise<LibraryAdminPublisherResources> {
  const data = await request('publishers/resources', signal, {
    name, libraryId, page: String(page), pageSize: String(metadataPageSize)
  });
  return parsePage(data, (row): LibraryAdminPublisherResource => {
    record(row);
    return {
      id: id(row.id), bookId: id(row.bookId), bookTitle: optional(row.bookTitle), libraryName: text(row.libraryName),
      title: text(row.title), format: id(row.format), isbn: optional(row.isbn), updatedAt: timestamp(row.updatedAt)
    };
  });
}

export async function saveNames(
  signal: AbortSignal, libraryId: string, edit: NameEdit, target: string
): Promise<void> {
  const items = edit.mode === 'merge' ? edit.items : [edit.item];
  const main = edit.mode === 'merge' ? items.find((item) => item.id === target) : edit.item;
  check(main && items.every((item) => item.kind === main.kind && editable(item)));
  const sources = edit.mode === 'merge' ? items.filter(({ id }) => id !== target) : [];
  check(edit.mode !== 'merge' || sources.length > 0);
  if (main.kind === 'PUBLISHER') {
    const selection = (sources.length ? sources : [main]).map((item) => {
      check(item.kind === 'PUBLISHER');
      return { name: item.name, resources: item.resources, updatedAt: item.updatedAt };
    });
    const body: LibraryAdminPublisherChange = {
      selection, libraryId: libraryId || null, resourceId: edit.mode === 'merge' ? null : edit.resourceId ?? null,
      name: edit.mode === 'remove' ? null : edit.mode === 'merge' ? main.name : target.trim()
    };
    const result = await adminData(prefix + 'publishers/change', signal, { method: 'POST', body });
    record(result);
    check(result.updated === selection.reduce((sum, item) => sum + item.resources, 0));
    return;
  }
  const scope = { signal, libraryId };
  if (edit.mode === 'remove') return deleteLibraryFacet(main, scope);
  if (edit.mode === 'rename') return renameLibraryFacet(main, target.trim(), scope);
  check(sources.every((item) => item.kind !== 'PUBLISHER'));
  return mergeLibraryFacets(main, sources, scope);
}

function parseField(row: unknown): LibraryAdminField {
  record(row);
  const { kind } = row;
  check(kind === 'TEXT' || kind === 'NUMBER' || kind === 'BOOLEAN' || kind === 'DATE');
  const revision = count(row.revision);
  check(revision > 0);
  return { id: id(row.id), name: id(row.name), kind, revision, filled: count(row.filled) };
}

export async function fetchFields(signal: AbortSignal, search: string, p: number): Promise<LibraryAdminFields> {
  return parsePage(await request('custom-fields', signal, pageParams({ p, search })), parseField);
}

function fieldPath(fieldId: string) {
  check(fieldId && fieldId !== '.' && fieldId !== '..' && fieldId.length <= 191);
  return 'custom-fields/' + encodeURIComponent(fieldId);
}

export async function fetchFieldBooks(
  signal: AbortSignal, fieldId: string, filters: PageQuery & { libraryId: string; status: FieldStatus }
): Promise<LibraryAdminFieldBooks> {
  const data = await request(fieldPath(fieldId) + '/books', signal, {
    ...pageParams(filters), libraryId: filters.libraryId, status: filters.status
  });
  record(data);
  const field = parseField(data.field);
  check(field.id === fieldId);
  const page = parsePage(data, (row): LibraryAdminFieldBook => {
    record(row);
    const value = optional(row.value);
    if (field.kind === 'BOOLEAN') check(value === null || value === 'true' || value === 'false');
    return { id: id(row.id), title: text(row.title), author: optional(row.author), libraryName: text(row.libraryName), value };
  });
  return { field, ...page };
}

export async function createField(signal: AbortSignal, body: LibraryAdminNewField) {
  const result = await adminData(prefix + 'custom-fields', signal, { method: 'POST', body });
  record(result);
  return id(result.id);
}

export async function renameField(signal: AbortSignal, field: LibraryAdminField, name: string) {
  const body: LibraryAdminRenameField = { revision: field.revision, name };
  const result = await adminData(prefix + fieldPath(field.id), signal, { method: 'PATCH', body });
  record(result);
  check(result.id === field.id);
}

export async function removeField(signal: AbortSignal, field: LibraryAdminField) {
  const params = new URLSearchParams({ revision: String(field.revision), filled: String(field.filled) });
  const result = await adminData(prefix + fieldPath(field.id) + '?' + params, signal, { method: 'DELETE' });
  record(result);
  check(result.id === field.id);
}

export async function setFieldValues(signal: AbortSignal, fieldId: string, body: LibraryAdminFieldValues) {
  const result = await adminData(prefix + fieldPath(fieldId) + '/values', signal, { method: 'PUT', body });
  record(result);
  check(result.id === fieldId);
}
