import type { LibraryFacetPagePayload, LibraryFacetView, MergeLibraryFacetsRequest, RenameLibraryFacetRequest } from '@/generated/management';
import { adminData, check, count, id, list, record, text, timestamp } from '@/lib/management-api';

export type LibraryFacetKind = LibraryFacetView['kind'];
export type LibraryFacet = LibraryFacetView & { aliases: string[] };
export type LibraryFacetPage = Omit<LibraryFacetPagePayload, 'facets'> & { facets: LibraryFacet[] };

function parseFacet(value: unknown): LibraryFacet {
  record(value);
  const { kind } = value;
  if (kind !== 'AUTHOR' && kind !== 'TAG' && kind !== 'SERIES') throw new Error('Invalid library facet kind');
  return {
    id: id(value.id), kind, name: id(value.name), normalizedName: text(value.normalizedName),
    aliases: list(value.aliases, text), bookCount: count(value.bookCount), updatedAt: timestamp(value.updatedAt),
    editVersion: value.editVersion == null ? null : id(value.editVersion)
  };
}

export function parseLibraryFacetPage(value: unknown): LibraryFacetPage {
  record(value);
  const facets = list(value.facets, parseFacet);
  const page = count(value.page);
  const pageSize = count(value.pageSize);
  const total = count(value.total);
  const totalPages = count(value.totalPages);
  check(page >= 1 && pageSize >= 1 && facets.length <= Math.min(total, pageSize));
  check(totalPages === Math.max(1, Math.ceil(total / pageSize)));
  return { facets, page, pageSize, total, totalPages };
}

export async function fetchLibraryFacets(options: {
  kind: LibraryFacetKind;
  page: number;
  pageSize: number;
  search?: string;
  libraryId?: string;
  order?: 'books' | 'name' | 'updated';
  signal?: AbortSignal;
}): Promise<LibraryFacetPage> {
  const params = new URLSearchParams({
    kind: options.kind, page: String(options.page), pageSize: String(options.pageSize), management: 'true'
  });
  if (options.search?.trim()) params.set('search', options.search.trim());
  if (options.libraryId) params.set('libraryId', options.libraryId);
  if (options.order) params.set('order', options.order);
  const result = parseLibraryFacetPage(await adminData(`/api/library/facets?${params}`, options.signal));
  check(result.page === options.page && result.pageSize === options.pageSize);
  check(result.facets.every((item) => item.kind === options.kind));
  return result;
}

type FacetRef = Pick<LibraryFacet, 'id' | 'kind' | 'editVersion'>;
type EditScope = { signal: AbortSignal; libraryId?: string };

function endpoint(path: string, selection: FacetRef[], scope: EditScope) {
  const params = new URLSearchParams();
  if (scope.libraryId) params.set('libraryId', scope.libraryId);
  check(new Set(selection.map((item) => item.id)).size === selection.length);
  for (const item of selection) {
    check(item.kind === selection[0].kind && item.id !== '.' && item.id !== '..');
    params.append('version', id(item.editVersion));
  }
  return `/api/library/facets/${path}?${params}`;
}

export async function renameLibraryFacet(item: FacetRef, name: string, scope: EditScope): Promise<void> {
  const body: RenameLibraryFacetRequest = { name };
  const path = endpoint(encodeURIComponent(item.id), [item], scope);
  const result = await adminData(path, scope.signal, { method: 'PATCH', body });
  record(result);
  check(result.facetId === item.id);
}

export async function mergeLibraryFacets(target: FacetRef, sources: FacetRef[], scope: EditScope): Promise<void> {
  check(sources.length > 0);
  const sourceIds = sources.map((item) => item.id);
  const body: MergeLibraryFacetsRequest = { kind: target.kind, targetId: target.id, sourceIds };
  const result = await adminData(endpoint('merge', [target, ...sources], scope), scope.signal, { method: 'POST', body });
  record(result);
  const merged = new Set(list(result.mergedIds, id));
  check(result.targetId === target.id && merged.size === sourceIds.length && sourceIds.every((key) => merged.has(key)));
}

export async function deleteLibraryFacet(item: FacetRef, scope: EditScope): Promise<void> {
  const path = endpoint(encodeURIComponent(item.id), [item], scope);
  const result = await adminData(path, scope.signal, { method: 'DELETE' });
  record(result);
  check(result.facetId === item.id && result.deleted === true);
}
