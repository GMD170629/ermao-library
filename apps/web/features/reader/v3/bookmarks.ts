import type { ReaderPositionReport } from '@shuku/reader-core';
import { samePublicationResource } from './adapters/readium-navigation';
import { parseReaderV5PositionReport, readerPositionDigest } from '../../../lib/reader/v5-wire';

export type ReaderBookmark = {
  id: string;
  position: ReaderPositionReport;
  label: string;
  createdAt: string;
};

export type BookmarkPageResolver = (position: ReaderPositionReport) => {
  pageIndex: number; bookmarkId: string; preserveId?: boolean;
} | null;

export function customPageBookmarkName(label: string, pageIndex: number) {
  if (label.trim() === String(pageIndex + 1)) return '';
  return /^(?:第\s*\d+(?:\s*\/\s*\d+)?\s*页|Page\s+\d+(?:\s*(?:\/|of)\s*\d+)?)$/i.test(label.trim()) ? '' : label;
}

export function bookmarkKey(entry: ReaderBookmark, resolvePage?: BookmarkPageResolver) {
  const page = resolvePage?.(entry.position);
  // Local edits to PDF pages must not claim the wire ID of an unrelated record.
  return page?.preserveId ? 'page:' + page.bookmarkId : page?.bookmarkId ?? entry.id;
}

export function readerBookmarkStorageKey(userId: string, resourceId: string, assetId?: string, revision?: string | null) {
  const key = ['shuku', 'reader-bookmarks', 'v5', userId, resourceId].join(':');
  return revision ? [key, assetId ?? '', revision].join(':') : key;
}

export function readerBookmarkId(position: ReaderPositionReport | null | undefined, resolvePage?: BookmarkPageResolver) {
  if (position && resolvePage) return resolvePage(position)?.bookmarkId ?? null;
  const parsed = parseReaderV5PositionReport(position);
  return parsed ? readerPositionDigest(parsed) : null;
}

export function parseReaderBookmarks(value: unknown): ReaderBookmark[] | null {
  if (!Array.isArray(value)) return null;
  const bookmarks: ReaderBookmark[] = [];
  for (const entry of value) {
    if (!entry || typeof entry !== 'object' || !('position' in entry)
        || !('id' in entry) || typeof entry.id !== 'string' || !entry.id.trim()
        || entry.id.length > 5000 || !('createdAt' in entry) || typeof entry.createdAt !== 'string' || !Number.isFinite(Date.parse(entry.createdAt))
        || !('label' in entry) || typeof entry.label !== 'string' || Array.from(entry.label).length > 500) continue;
    const position = parseReaderV5PositionReport(entry.position);
    if (!position) continue;
    // Native bookmark IDs are opaque. The position digest is only our local ID generator.
    bookmarks.push({ id: entry.id, position, label: entry.label, createdAt: entry.createdAt });
  }
  return bookmarks;
}

export function readReaderBookmarks(raw: string | null): ReaderBookmark[] {
  if (!raw) return [];
  try { return parseReaderBookmarks(JSON.parse(raw)) ?? []; }
  catch { return []; }
}

export function parseReaderBookmark(value: unknown): ReaderBookmark | null {
  return parseReaderBookmarks([value])?.[0] ?? null;
}

export type ReaderBookmarkState = {
  bookmarks: ReaderBookmark[];
  // Marks additions as well as deletions. An empty collection can still be pending.
  pendingIds: string[];
};

export type RemoteReaderBookmarks = {
  bookmarks: ReaderBookmark[];
  etag: string | null;
};

export function readBookmarkState(raw: string | null): ReaderBookmarkState {
  if (!raw) return { bookmarks: [], pendingIds: [] };
  const data: unknown = JSON.parse(raw);
  if (Array.isArray(data)) {
    // Legacy Web additions used the digest. Other IDs came from a server GET and
    // must not resurrect a remotely deleted mobile bookmark during an upgrade.
    const bookmarks = data.map(parseReaderBookmark).filter((entry) => entry !== null);
    const pendingIds = bookmarks.filter((item) => item.id === readerPositionDigest(item.position)).map((item) => item.id);
    return { bookmarks, pendingIds };
  }
  if (data && typeof data === 'object' && 'bookmarks' in data && Array.isArray(data.bookmarks)
    && 'pendingIds' in data && Array.isArray(data.pendingIds) && data.pendingIds.every((id) => typeof id === 'string')) {
    const bookmarks = data.bookmarks.map(parseReaderBookmark);
    if (bookmarks.every((entry) => entry !== null)) return { bookmarks, pendingIds: data.pendingIds };
  }
  throw new Error('INVALID_BOOKMARK_STATE');
}

export function normalizeReaderBookmarks(bookmarks: ReaderBookmark[], resolvePage?: BookmarkPageResolver) {
  const merged = new Map<string, ReaderBookmark>();
  const order = new Map<string, number>();
  for (const bookmark of bookmarks) {
    const page = resolvePage?.(bookmark.position);
    // Preserve an unresolvable old entry so the reader can report a failed jump or remove it.
    const id = page?.bookmarkId ?? bookmark.id;
    // An opaque legacy ID can equal the canonical key of an unrelated page.
    const mergeKey = page ? 'page:' + id : 'id:' + id;
    const previous = merged.get(mergeKey);
    if (previous) {
      const dateOrder = Date.parse(previous.createdAt) - Date.parse(bookmark.createdAt);
      if (page?.preserveId) {
        const previousNamed = !!customPageBookmarkName(previous.label, page.pageIndex);
        const currentNamed = !!customPageBookmarkName(bookmark.label, page.pageIndex);
        if (previousNamed !== currentNamed ? previousNamed : (dateOrder > 0 || (!dateOrder && previous.id <= bookmark.id))) continue;
      } else if (dateOrder >= 0) continue;
    }
    const entry = id === bookmark.id || page?.preserveId ? bookmark : { ...bookmark, id };
    merged.set(mergeKey, entry);
    order.set(entry.id, resolvePage ? page?.pageIndex ?? Infinity : bookmark.position.presentation.displayPercent);
  }
  return [...merged.values()].sort((left, right) => (
    (order.get(left.id) ?? 0) - (order.get(right.id) ?? 0)
    || left.createdAt.localeCompare(right.createdAt)
    || left.id.localeCompare(right.id)
  ));
}

export function toggleReaderBookmark(bookmarks: ReaderBookmark[], next: Omit<ReaderBookmark, 'id'>, resolvePage?: BookmarkPageResolver) {
  const id = readerBookmarkId(next.position, resolvePage);
  if (!id) return bookmarks;
  const existing = bookmarks.find((bookmark) => readerBookmarkId(bookmark.position, resolvePage) === id);
  if (existing) {
    return removeReaderBookmark(bookmarks, existing.id);
  }
  if (bookmarks.some((entry) => entry.id === id)) return bookmarks;
  return [...bookmarks, { ...next, id }];
}

export function hasReaderBookmark(bookmarks: ReaderBookmark[], position: ReaderPositionReport | null | undefined) {
  const id = readerBookmarkId(position);
  return Boolean(id && bookmarks.some((bookmark) => readerBookmarkId(bookmark.position) === id));
}

export function removeReaderBookmark(bookmarks: ReaderBookmark[], id: string) {
  return bookmarks.filter((bookmark) => bookmark.id !== id);
}

export function bookmarkExcerpt(bookmark: ReaderBookmark) {
  const text = bookmark.position.locator.text;
  return text && typeof text === 'object' && 'highlight' in text && typeof text.highlight === 'string' ? text.highlight : '';
}

export function isTextBookmark(bookmark: ReaderBookmark) {
  const { href, type } = bookmark.position.locator;
  const current = bookmark.position.presentation.currentHref;
  return typeof href === 'string' && !!href.trim() && typeof type === 'string' && !!type.trim()
    && (!current || samePublicationResource(current, href));
}
