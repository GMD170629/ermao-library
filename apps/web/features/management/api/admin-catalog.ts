import type {
  LibraryAdminAsset, LibraryAdminAssets, LibraryAdminEdition, LibraryAdminEditions, LibraryAdminEditionResource,
  LibraryAdminGroup, LibraryAdminGroups, LibraryAdminResource, LibraryAdminResources
} from '@/generated/management';
import { libraryBooksUrl, mapManagementBook } from '../../library/public';
import type { AdminBook, ResourceFilters } from '../model/admin-catalog';
import { adminData, check, count, id, list, optional, record, text, timestamp } from '@/lib/management-api';
import { pageOf, request } from './admin-client';

function index(value: unknown) {
  check(value === null || (typeof value === 'number' && Number.isFinite(value)));
  return value;
}

function book(row: unknown): AdminBook {
  record(row);
  const base = mapManagementBook(row);
  const summary = row.resourceImportSummary;
  record(summary);
  return {
    ...base,
    libraryName: text(row.libraryName), seriesIndex: index(row.seriesIndex), formats: list(row.formats, id),
    resourceImportSummary: {
      ready: count(summary.ready), pending: count(summary.pending), failed: count(summary.failed),
      failedFiles: count(summary.failedFiles ?? 0)
    },
    tags: list(row.tags, text),
    importedAt: row.importedAt === null ? null : timestamp(row.importedAt),
    lastReadAt: row.lastReadAt === null ? null : timestamp(row.lastReadAt)
  };
}

export async function fetchAdminBooks(signal: AbortSignal, query: string, page: number, size: string) {
  const data = await adminData(libraryBooksUrl(query, page, size, 'admin'), signal);
  record(data);
  const total = count(data.total);
  const totalPages = count(data.totalPages);
  const books = list(data.books, book);
  check(data.page === page && data.pageSize === Number(size));
  check(books.length <= Number(size) && books.length <= total && totalPages > 0);
  return { books, total, totalPages };
}

function group(row: unknown): LibraryAdminGroup {
  record(row);
  const books = count(row.books);
  const authors = count(row.authors);
  const libraries = count(row.libraries);
  check(books > 1 && authors <= books && libraries > 0 && libraries <= books);
  return { key: id(row.key), title: text(row.title), books, libraries, author: optional(row.author), authors };
}

function editionResource(row: unknown): LibraryAdminEditionResource {
  record(row);
  return {
    format: id(row.format), title: optional(row.title), publisher: optional(row.publisher),
    isbn: optional(row.isbn), published: optional(row.published), language: optional(row.language),
    pages: row.pages === null ? null : count(row.pages)
  };
}

function edition(row: unknown): LibraryAdminEdition {
  record(row);
  const resources = list(row.resources, editionResource);
  const ready = count(row.ready);
  check(resources.length === Math.min(3, ready));
  return {
    id: id(row.id), title: text(row.title), author: optional(row.author), libraryName: text(row.libraryName),
    path: text(row.path), seriesName: optional(row.seriesName), seriesIndex: index(row.seriesIndex),
    importedAt: timestamp(row.importedAt), ready, resources
  };
}

function state(value: unknown) {
  check(value === 'PENDING' || value === 'READY' || value === 'FAILED');
  return value;
}

function resource(row: unknown): LibraryAdminResource {
  record(row);
  const files = count(row.files);
  const failedFiles = count(row.failedFiles);
  check(typeof row.enabled === 'boolean' && failedFiles <= files);
  return {
    id: id(row.id), bookId: id(row.bookId), bookTitle: optional(row.bookTitle),
    libraryName: text(row.libraryName), title: optional(row.title), format: id(row.format),
    path: text(row.path), enabled: row.enabled, state: state(row.state), files, failedFiles,
    sizeBytes: row.sizeBytes === null ? null : count(row.sizeBytes)
  };
}

function asset(row: unknown): LibraryAdminAsset {
  record(row);
  const { role, canDownload } = row;
  check(typeof canDownload === 'boolean' && (!canDownload || row.state === 'READY'));
  check(role === 'PRIMARY' || role === 'TRACK' || role === 'PAGE' || role === 'SIDECAR' || role === 'SUPPLEMENT');
  return {
    id: id(row.id), path: text(row.path), role, canDownload, state: state(row.state),
    sizeBytes: row.sizeBytes === null ? null : count(row.sizeBytes)
  };
}

export async function fetchGroups(
  signal: AbortSignal, libraryId: string, search: string, page: number
): Promise<LibraryAdminGroups> {
  return pageOf(await request('edition-groups', signal, { libraryId, search, page: String(page) }), group);
}

export async function fetchEditions(
  signal: AbortSignal, params: string
): Promise<LibraryAdminEditions> {
  return pageOf(await request('editions', signal, new URLSearchParams(params)), edition);
}

export async function fetchFormats(signal: AbortSignal, libraryId: string, bookId: string, sourceNodeId: string) {
  return list(await request('resource-formats', signal, { libraryId, bookId, sourceNodeId }), id);
}

export async function fetchResources(
  signal: AbortSignal, { p, ...filters }: ResourceFilters
): Promise<LibraryAdminResources> {
  return pageOf(await request('resources', signal, { ...filters, page: String(p) }), resource);
}

export async function fetchAssets(
  signal: AbortSignal, resourceId: string, page: number
): Promise<LibraryAdminAssets> {
  return pageOf(await request('assets', signal, { resourceId, page: String(page) }), asset);
}
