import type { ReaderPositionReport } from '@shuku/reader-core';
import { samePublicationResource } from './adapters/readium-navigation';
import { parseReaderV5PositionReport, readerPositionDigest } from '../../../lib/reader/v5-wire';

export type ReaderBookmark = {
  id: string;
  position: ReaderPositionReport;
  label: string;
  createdAt: string;
};

export function readerBookmarkStorageKey(userId: string, resourceId: string) {
  return ['shuku', 'reader-bookmarks', 'v5', userId, resourceId].join(':');
}

export function readerBookmarkId(position: ReaderPositionReport | null | undefined) {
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

export function mergeReaderBookmarks(...groups: ReaderBookmark[][]) {
  const merged = new Map<string, ReaderBookmark>();
  groups.flat().forEach((bookmark) => {
    const existing = merged.get(bookmark.id);
    if (!existing || bookmark.createdAt > existing.createdAt) merged.set(bookmark.id, bookmark);
  });
  return [...merged.values()].sort((left, right) => (
    left.position.presentation.displayPercent - right.position.presentation.displayPercent
    || left.createdAt.localeCompare(right.createdAt)
  ));
}

export function toggleReaderBookmark(bookmarks: ReaderBookmark[], next: Omit<ReaderBookmark, 'id'>) {
  const id = readerBookmarkId(next.position);
  if (!id) return bookmarks;
  const existing = bookmarks.find((bookmark) => readerBookmarkId(bookmark.position) === id);
  if (existing) {
    return removeReaderBookmark(bookmarks, existing.id);
  }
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
