import { unlockedComicRequest, type ComicRequest } from './comic-request';
import {
  READER_SAFETY_RULE_IDS,
  normalizeReaderPreferences,
  parseSupportedReaderSourceFormat,
  readerFormatCapability,
  type ReaderLocation,
  type ReaderOriginalResource,
  type ReaderPositionReport,
  type ReaderSource,
  type ReflowableFormat,
  type SupportedReaderSourceFormat
} from '@shuku/reader-core';
import { withBasePath } from '../../../lib/base-path';
import type { ReaderAssetSummary } from '../../../generated/reader-v5';
import { fetchLibraryResource } from '../../books/public';
import { parseReaderV5PositionReport, parseReaderV5ProgressSnapshot, type ReaderV5ProgressSnapshot } from '../../../lib/reader';
import { parseReaderBookmark, parseReaderBookmarks, type ReaderBookmark, type RemoteReaderBookmarks } from './bookmarks';
import {
  rejectReaderSafety,
  type ReaderSafetyFailure
} from './security/reader-safety-policy';

type VisualReaderType = 'reflowable' | 'comic' | 'pdf';

export type ReaderResource = Readonly<{
  id: string;
  bookId: string;
  title: string;
  resourceIndex: number | null;
  sortOrder: number;
  format: string;
  readerType: VisualReaderType | 'audio';
  pageCount: number | null;
  chapterCount: number | null;
  durationMs: number | null;
  trackCount: number | null;
  progress: number;
  resourceCompleted: boolean;
  lastReadAt: string | null;
}>;

export type ReaderUnit = Readonly<{
  id: string;
  index: number;
  title: string;
  href: string | null;
  assetId: string | null;
  startMs: number | null;
  endMs: number | null;
  durationMs: number | null;
  metadata: Record<string, unknown>;
}>;

export type ReaderPage = Readonly<{
  pageIndex: number;
  chapterHref?: string;
  chapterProgression?: number;
  resourceHref: string;
  title: string | null;
  mimeType: string | null;
  width: number | null;
  height: number | null;
  size: number | null;
  safetyError?: ReaderSafetyFailure;
}>;

type ReaderBootstrapAsset = Readonly<Pick<ReaderAssetSummary, 'id' | 'role' | 'mimeType' | 'sizeBytes' | 'sortOrder' | 'url'> & {
  durationMs: number | null;
  discNumber: number | null;
  trackNumber: number | null;
}>;

export type ReaderBootstrap = Readonly<{
  requestedChapterKey?: string;
  volumeTurn?: import('./reader-volume-order').VolumeTurn;
  offlineAuthorizationVersion?: number;
  schemaVersion: 5;
  userId: string;
  readerType: VisualReaderType;
  sourceFormat: SupportedReaderSourceFormat;
  book: Readonly<{ id: string; title: string; author: string | null; coverUrl: string | null }>;
  resource: ReaderResource;
  resourceCompleted: boolean;
  availableResources: ReaderResource[];
  assets: ReadonlyArray<ReaderBootstrapAsset>;
  primaryAsset: ReaderBootstrapAsset | null;
  units: ReaderUnit[];
  pages: ReaderPage[];
  comicRevision: string | null;
  comicRequest?: ComicRequest;
  offlineComic?: import('./offline-comic').OfflineComic;
  offlineCopy?: boolean;
  comicReadingDirection?: 'ltr' | 'rtl' | null;
  capabilities: import('@shuku/reader-core').ReaderCapabilities;
  progressPercent: number;
  serverProgressSnapshot: ReaderV5ProgressSnapshot | null;
  resourceUrl: string;
  source: ReaderSource;
  initialLocation: ReaderLocation | null;
  initialPosition: ReaderPositionReport | null;
  serverPreferences: Readonly<{ settings: import('@shuku/reader-core').ReaderPreferences; updatedAt: string | null }>;
}>;

export class ReaderBootstrapError extends Error {
  constructor(readonly code: string, message: string) {
    super(message);
    this.name = 'ReaderBootstrapError';
  }
}

function record(value: unknown): Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
}

function stringValue(value: unknown, fallback = ''): string {
  return typeof value === 'string' ? value : fallback;
}

function nullableString(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value : null;
}

function numberValue(value: unknown, fallback = 0): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
}

function nullableNumber(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

function visualReaderType(value: unknown): VisualReaderType | null {
  return value === 'reflowable' || value === 'comic' || value === 'pdf' ? value : null;
}

function mapResource(value: unknown): ReaderResource | null {
  const item = record(value);
  const id = stringValue(item.id).trim();
  const bookId = stringValue(item.bookId).trim();
  const readerType = item.readerType === 'audio' ? 'audio' : visualReaderType(item.readerType);
  if (!id || !bookId || !readerType) return null;
  return {
    id,
    bookId,
    title: stringValue(item.title, id),
    resourceIndex: nullableNumber(item.resourceIndex),
    sortOrder: numberValue(item.sortOrder),
    format: stringValue(item.format),
    readerType,
    pageCount: nullableNumber(item.pageCount),
    chapterCount: nullableNumber(item.chapterCount),
    durationMs: nullableNumber(item.durationMs),
    trackCount: nullableNumber(item.trackCount),
    progress: Math.max(0, Math.min(100, numberValue(item.progress))),
    resourceCompleted: item.resourceCompleted === true,
    lastReadAt: nullableString(item.lastReadAt)
  };
}

function mapUnits(value: unknown): ReaderUnit[] {
  const units = (Array.isArray(value) ? value : []).map((raw) => {
    const item = record(raw);
    const id = stringValue(item.id).trim();
    const index = numberValue(item.index, -1);
    if (!id || !Number.isInteger(index) || index < 0) {
      throw new ReaderBootstrapError('READER_BOOTSTRAP_INVALID', 'Reader navigation unit is invalid');
    }
    return { id, index, title: stringValue(item.title).trim() || id, href: nullableString(item.href), assetId: nullableString(item.assetId), startMs: nullableNumber(item.startMs), endMs: nullableNumber(item.endMs), durationMs: nullableNumber(item.durationMs), metadata: record(item.metadata) };
  });
  units.sort((left, right) => left.index - right.index);
  if (new Set(units.map((unit) => unit.id)).size !== units.length
    || new Set(units.map((unit) => unit.index)).size !== units.length) {
    throw new ReaderBootstrapError('READER_BOOTSTRAP_INVALID', 'Reader navigation units must be unique');
  }
  return units;
}

function assetVersion(sizeBytes: number, mtimeMs: number): ReaderOriginalResource['assetVersion'] {
  return `${sizeBytes}:${mtimeMs}`;
}

async function originalResourceDescriptor(
  resourceId: string,
  format: ReflowableFormat,
  signal: AbortSignal
): Promise<ReaderOriginalResource> {
  const descriptor = await fetchLibraryResource(resourceId, signal);
  if (descriptor.readerType !== 'reflowable' || descriptor.format.toLowerCase() !== format) {
    throw new ReaderBootstrapError('ORIGINAL_DESCRIPTOR_FORMAT_MISMATCH', 'ORIGINAL_DESCRIPTOR_FORMAT_MISMATCH');
  }
  const exactFormat = format.toUpperCase();
  const asset = descriptor.assets.find((candidate) => (
    candidate.role === 'PRIMARY'
    && candidate.resourceId === resourceId
    && candidate.sourceFormat === exactFormat
  ));
  if (!asset || asset.sizeBytes < 0 || asset.mtimeMs < 0 || !asset.mimeType || !asset.downloadUrl) {
    throw new ReaderBootstrapError('ORIGINAL_DESCRIPTOR_INVALID', 'ORIGINAL_DESCRIPTOR_INVALID');
  }
  return {
    resourceId,
    assetId: asset.id,
    assetVersion: assetVersion(asset.sizeBytes, asset.mtimeMs),
    sourceFormat: format,
    mimeType: asset.mimeType,
    sizeBytes: asset.sizeBytes,
    mtimeMs: asset.mtimeMs,
    downloadUrl: asset.downloadUrl
  };
}

async function fetchComicManifest(
  manifestUrl: string,
  resourceId: string,
  sourceFormat: SupportedReaderSourceFormat,
  signal: AbortSignal,
  request: ComicRequest = fetch
): Promise<Readonly<{ revision: string; pages: ReaderPage[]; readingDirection: 'ltr' | 'rtl' | null }>> {
  const response = await request(withBasePath(manifestUrl), { credentials: 'same-origin', cache: 'no-cache', signal });
  const bytes = new Uint8Array(await response.arrayBuffer());
  const payload: unknown = (() => {
    try { return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes)); }
    catch { return null; }
  })();
  const envelope = record(payload);
  if (response.status === 422) {
    const code = record(envelope.error).code;
    if (code === 'COMIC_PASSWORD_REQUIRED' || code === 'COMIC_PASSWORD_INVALID') {
      throw new ReaderBootstrapError(code, code);
    }
  }
  const manifest = record(envelope.data);
  const readingOrder = Array.isArray(manifest.readingOrder) ? manifest.readingOrder : [];
  const revision = stringValue(manifest.revision);
  if (!/^sha256:[a-f0-9]{64}$/.test(revision)) {
    rejectReaderSafety(READER_SAFETY_RULE_IDS.COMIC_MANIFEST_REVISION);
  }
  if (!response.ok || envelope.ok !== true
    || manifest.schemaVersion !== 2
    || manifest.kind !== 'comic'
    || manifest.resourceId !== resourceId
    || manifest.sourceFormat !== sourceFormat
    || numberValue(manifest.pageCount, -1) !== readingOrder.length
    || readingOrder.length === 0) {
    throw new ReaderBootstrapError('READER_COMIC_MANIFEST_INVALID', '漫画页面清单无效');
  }
  const pages = readingOrder.map((raw, index) => {
    const page = record(raw);
    const resourceHref = stringValue(page.resourceHref);
    const mimeType = nullableString(page.mediaType)?.toLowerCase() ?? null;
    const size = nullableNumber(page.sizeBytes);
    if (page.pageIndex !== index || resourceHref !== `pages/${index}`) {
      throw new ReaderBootstrapError('READER_COMIC_INDEX_INVALID', '漫画页面顺序无效');
    }
    if (size === null || !Number.isSafeInteger(size) || size < 0) {
      throw new ReaderBootstrapError('READER_COMIC_MANIFEST_INVALID', '漫画页面清单包含无效的页面大小');
    }
    return {
      pageIndex: index,
      resourceHref,
      title: nullableString(page.title),
      mimeType,
      width: nullableNumber(page.width),
      height: nullableNumber(page.height),
      size
    };
  });
  const direction = manifest.readingDirection;
  return { revision, pages, readingDirection: direction === 'ltr' || direction === 'rtl' ? direction : null };
}

export async function fetchReaderBootstrap(resourceId: string, signal: AbortSignal, password?: string): Promise<ReaderBootstrap> {
  const response = await fetch(`/api/reader/v5/resources/${encodeURIComponent(resourceId)}/bootstrap`, { credentials: 'same-origin', cache: 'no-store', signal });
  const payload: unknown = await response.json().catch(() => null);
  const envelope = record(payload);
  if (!response.ok || envelope.ok !== true) {
    const error = record(envelope.error);
    const code = stringValue(error.code, `READER_BOOTSTRAP_HTTP_${response.status}`);
    throw new ReaderBootstrapError(
      code,
      stringValue(error.message) || stringValue(envelope.detail) || `读取阅读器启动信息失败（${response.status}）`
    );
  }
  const data = record(envelope.data);
  return decodeReaderBootstrap(data, resourceId, signal, undefined, password);
}

async function decodeReaderBootstrap(
  data: Record<string, unknown>,
  resourceId: string,
  signal: AbortSignal,
  local?: { original: ReaderOriginalResource; authorizationVersion: number },
  password?: string
): Promise<ReaderBootstrap> {
  if (data.schemaVersion !== 5) throw new Error('当前客户端不支持该阅读协议');
  const readerType = visualReaderType(data.readerType);
  const resource = mapResource(data.resource);
  const book = record(data.book);
  const bookId = stringValue(book.id).trim();
  if (!readerType || !resource || !bookId || resource.id !== resourceId || resource.bookId !== bookId) throw new Error('阅读器启动信息不完整');
  const resourceUrl = stringValue(data.resourceUrl).trim();
  const expectedResourceUrl = `/api/reader/v5/resources/${encodeURIComponent(resource.id)}/publication`;
  if (resourceUrl !== expectedResourceUrl) {
    throw new ReaderBootstrapError('READER_PUBLICATION_PROTOCOL_INVALID', '阅读器内容资源地址无效');
  }
  const format = parseSupportedReaderSourceFormat(data.sourceFormat);
  if (!format) throw new ReaderBootstrapError('RESOURCE_FORMAT_UNSUPPORTED', '当前文件格式不受阅读器支持');
  if (readerFormatCapability(format).readerKind !== readerType) {
    throw new ReaderBootstrapError('READER_FORMAT_MORPHOLOGY_MISMATCH', '阅读器格式与排版形态不匹配');
  }
  const units = mapUnits(data.units);
  const publicationAccess = record(data.publication);
  const assets: ReaderBootstrapAsset[] = (Array.isArray(data.assets) ? data.assets : []).flatMap((raw) => {
    const asset = record(raw);
    const id = stringValue(asset.id).trim();
    if (!id) return [];
    return [{ id, role: stringValue(asset.role), mimeType: stringValue(asset.mimeType), sizeBytes: numberValue(asset.sizeBytes), durationMs: nullableNumber(asset.durationMs), discNumber: nullableNumber(asset.discNumber), trackNumber: nullableNumber(asset.trackNumber), sortOrder: numberValue(asset.sortOrder), url: withBasePath(stringValue(asset.url, `/api/assets/${encodeURIComponent(id)}`)) }];
  });
  const primaryAsset = assets.find((asset) => asset.role === 'PRIMARY' && asset.url) ?? null;
  if (readerType === 'pdf') {
    if (!primaryAsset || primaryAsset.sizeBytes <= 0) {
      throw new ReaderBootstrapError('PDF_INVALID', 'PDF 阅读信息缺少准确大小');
    }
  }
  const requiresContentAsset = readerType === 'pdf'
    || (readerType === 'comic' && format !== 'image_dir');
  const contentAsset = requiresContentAsset ? primaryAsset : null;
  if (requiresContentAsset && assets.length > 0 && !contentAsset) {
    rejectReaderSafety(READER_SAFETY_RULE_IDS.COMMON_EXACT_FORMAT_MIME);
  }
  if (requiresContentAsset && (!contentAsset || !contentAsset.url)) {
    throw new Error('阅读器启动信息缺少内容资产');
  }
  if (contentAsset && requiresContentAsset) {
    if (!Number.isSafeInteger(contentAsset.sizeBytes) || contentAsset.sizeBytes <= 0) {
      throw new ReaderBootstrapError('READER_BOOTSTRAP_INVALID', '阅读资产大小无效');
    }
  }
  const capabilities = record(data.capabilities);
  const comicManifestUrl = readerType === 'comic' ? nullableString(publicationAccess.manifestUrl) : null;
  const comicPageUrlTemplate = readerType === 'comic' ? nullableString(publicationAccess.pageUrlTemplate) : null;
  const expectedComicManifestUrl = `/api/reader/v5/resources/${encodeURIComponent(resource.id)}/comic/manifest`;
  const expectedComicPageTemplate = `/api/reader/v5/resources/${encodeURIComponent(resource.id)}/comic/pages/{pageIndex}`;
  if (readerType === 'comic' && (
    publicationAccess.kind !== 'comic'
    || comicManifestUrl !== expectedComicManifestUrl
    || comicPageUrlTemplate !== expectedComicPageTemplate
    || !Array.isArray(publicationAccess.imageVariants)
    || publicationAccess.imageVariants.join(',') !== 'original,data-saver'
  )) {
    throw new ReaderBootstrapError('READER_COMIC_PROTOCOL_INVALID', '漫画流式阅读协议无效');
  }
  const comicRequest = password && comicManifestUrl
    ? unlockedComicRequest(withBasePath(comicManifestUrl), password)
    : undefined;
  const comicManifest = readerType === 'comic'
    ? await fetchComicManifest(comicManifestUrl ?? '', resource.id, format, signal, comicRequest)
    : null;
  const pages = (comicManifest?.pages ?? []).map((page) => ({
    ...page,
    title: page.title
      ?? units.find((unit) => unit.metadata.pageIndex === page.pageIndex)?.title
      ?? String(page.pageIndex + 1)
  }));
  if (data.schemaVersion !== 5 || !Object.prototype.hasOwnProperty.call(data, 'progressSnapshot')) {
    throw new ReaderBootstrapError('READER_PROGRESS_RESPONSE_INVALID', '阅读器启动信息缺少有效的 v5 阅读进度');
  }
  const serverProgressSnapshot = data.progressSnapshot === null
    ? null
    : parseReaderV5ProgressSnapshot(data.progressSnapshot);
  if (data.progressSnapshot !== null && !serverProgressSnapshot) {
    throw new ReaderBootstrapError('READER_PROGRESS_RESPONSE_INVALID', '阅读器启动信息包含无效的 v5 阅读进度');
  }
  let source: ReaderSource;
  if (readerType === 'reflowable') {
    const originalResource = local?.original ?? await originalResourceDescriptor(resource.id, format as ReflowableFormat, signal);
    source = {
      bookId,
      resourceId: resource.id,
      kind: 'reflowable',
      sourceFormat: format as ReflowableFormat,
      originalResource,
      navigation: [],
      totalPages: resource.pageCount
    };
  } else if (readerType === 'comic') {
    source = {
      bookId,
      resourceId: resource.id,
      kind: 'comic',
      sourceFormat: format as 'cbz' | 'zip' | 'cbr' | 'rar' | 'cb7' | '7z' | 'image_dir',
      contentUrl: withBasePath(resourceUrl),
      comicManifestUrl: withBasePath(comicManifestUrl ?? ''),
      comicPageUrlTemplate: withBasePath(comicPageUrlTemplate ?? ''),
      totalPages: pages.length
    };
  } else {
    source = {
      bookId,
      resourceId: resource.id,
      kind: 'pdf',
      contentUrl: withBasePath(resourceUrl),
      totalPages: resource.pageCount
    };
  }
  return {
    schemaVersion: 5,
    userId: stringValue(data.userId),
    offlineAuthorizationVersion: local?.authorizationVersion,
    readerType,
    sourceFormat: format,
    book: { id: stringValue(book.id, bookId), title: stringValue(book.title, '未命名图书'), author: nullableString(book.author), coverUrl: nullableString(book.coverUrl) },
    resource,
    resourceCompleted: resource.resourceCompleted,
    availableResources: (Array.isArray(data.availableResources) ? data.availableResources : []).map(mapResource).filter((item): item is ReaderResource => item !== null),
    assets,
    primaryAsset,
    units,
    pages,
    comicRevision: comicManifest?.revision ?? null,
    comicRequest,
    comicReadingDirection: comicManifest?.readingDirection ?? null,
    capabilities: {
      canGoNext: capabilities.canGoNext === true,
      canGoPrevious: capabilities.canGoPrevious === true,
      canJumpToProgress: capabilities.canJumpToProgress === true,
      canJumpToHref: capabilities.canJumpToHref === true,
      canJumpToIndex: capabilities.canJumpToIndex === true,
      canZoom: capabilities.canZoom === true,
      canSelectText: capabilities.canSelectText === true,
      supportsPagination: capabilities.supportsPagination === true,
      supportsScrolling: capabilities.supportsScrolling === true,
      supportsSpreads: capabilities.supportsSpreads === true,
      readingDirection: 'ltr'
    },
    progressPercent: serverProgressSnapshot?.position.presentation.displayPercent ?? 0,
    serverProgressSnapshot,
    resourceUrl: withBasePath(resourceUrl),
    source,
    initialLocation: null,
    initialPosition: serverProgressSnapshot?.position ?? null,
    serverPreferences: { settings: normalizeReaderPreferences({}), updatedAt: null }
  };
}

export function readerOpening(bootstrap: ReaderBootstrap, authorizationVersion: number) {
  if (bootstrap.source.kind !== 'reflowable') return null;
  const { userId, book, resource, availableResources, capabilities, sourceFormat } = bootstrap;
  return {
    userId, authorizationVersion, schemaVersion: 5, readerType: 'reflowable', sourceFormat,
    book: { id: book.id, title: book.title, author: book.author }, resource, availableResources, capabilities,
    original: bootstrap.source.originalResource, progressSnapshot: bootstrap.serverProgressSnapshot
  };
}

export async function decodeReaderOpening(value: unknown, signal: AbortSignal) {
  const data = record(value);
  const version = numberValue(data.authorizationVersion, -1);
  const raw = record(data.original);
  const resourceId = stringValue(raw.resourceId);
  const sizeBytes = numberValue(raw.sizeBytes, -1);
  const mtimeMs = numberValue(raw.mtimeMs, -1);
  const format = parseSupportedReaderSourceFormat(data.sourceFormat);
  if (!format || readerFormatCapability(format).readerKind !== 'reflowable'
      || data.readerType !== 'reflowable' || raw.sourceFormat !== format
      || !stringValue(data.userId) || !Number.isSafeInteger(version) || version < 0
      || !resourceId || !stringValue(raw.assetId) || !Number.isSafeInteger(sizeBytes) || sizeBytes < 0
      || !Number.isSafeInteger(mtimeMs) || mtimeMs < 0 || raw.assetVersion !== assetVersion(sizeBytes, mtimeMs)) {
    throw new ReaderBootstrapError('ORIGINAL_DESCRIPTOR_INVALID', 'ORIGINAL_DESCRIPTOR_INVALID');
  }
  const original: ReaderOriginalResource = {
    resourceId, assetId: stringValue(raw.assetId), sourceFormat: format as ReflowableFormat,
    sizeBytes, mtimeMs, assetVersion: assetVersion(sizeBytes, mtimeMs),
    mimeType: stringValue(raw.mimeType), downloadUrl: stringValue(raw.downloadUrl)
  };
  return decodeReaderBootstrap({
    ...data, resourceUrl: `/api/reader/v5/resources/${encodeURIComponent(resourceId)}/publication`
  }, resourceId, signal, { original, authorizationVersion: version });
}

export function readerBookmarkFromWire(
  value: unknown,
  _resourceId: string,
  _format: ReflowableFormat | null
): ReaderBookmark | null {
  return parseReaderBookmark(value);
}

export function readerBookmarkToWire(entry: ReaderBookmark) {
  if (!entry.position) throw new Error('书签缺少 Reader v5 位置');
  return {
    id: entry.id,
    position: entry.position,
    label: entry.label,
    createdAt: entry.createdAt
  };
}

export async function fetchReaderBookmarks(resourceId: string, _format: ReflowableFormat | null, signal?: AbortSignal): Promise<RemoteReaderBookmarks> {
  const response = await fetch(`/api/reader/v5/resources/${encodeURIComponent(resourceId)}/bookmarks`, { credentials: 'same-origin', cache: 'no-store', signal });
  const payload: unknown = await response.json().catch(() => null);
  const root = record(payload);
  const data = record(root.data);
  if (!response.ok || root.ok !== true || !Array.isArray(data.bookmarks)) throw new Error(stringValue(record(root.error).message, '读取书签失败'));
  return { bookmarks: parseReaderBookmarks(data.bookmarks) ?? [], etag: response.headers.get('etag') };
}

export async function saveReaderBookmarks(
  resourceId: string, _format: ReflowableFormat | null, bookmarks: ReaderBookmark[], etag: string | null, signal: AbortSignal
): Promise<RemoteReaderBookmarks | null> {
  const wireBookmarks = bookmarks.map(readerBookmarkToWire);
  const response = await fetch(`/api/reader/v5/resources/${encodeURIComponent(resourceId)}/bookmarks`, {
    method: 'PUT', credentials: 'same-origin', signal,
    headers: { 'Content-Type': 'application/json', ...(etag ? { 'If-Match': etag } : {}) },
    body: JSON.stringify({ bookmarks: wireBookmarks })
  });
  if (response.status === 412) return null;
  const payload: unknown = await response.json().catch(() => null);
  const root = record(payload);
  const data = record(root.data);
  if (!response.ok || root.ok !== true || !Array.isArray(data.bookmarks)) throw new Error(stringValue(record(root.error).message, '保存书签失败'));
  return { bookmarks: parseReaderBookmarks(data.bookmarks) ?? [], etag: response.headers.get('etag') };
}
