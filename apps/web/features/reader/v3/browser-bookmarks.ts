import { emitReaderDebug } from '../../../lib/reader/debug';
import { currentReaderServerIdentity } from '../../../lib/reader/v5-storage';
import { currentAuthorizationVersion, currentUserId } from '../../../lib/user-preferences';
import { fetchReaderBookmarks, fetchReaderBootstrap, saveReaderBookmarks, type ReaderBootstrap } from './api';
import { ReaderBookmarkSync, parseBookmarkRecord, type BookmarkSnapshot } from './bookmark-sync';
import { isTextBookmark, readerBookmarkStorageKey, type ComicBookmarkResolver, type ReaderBookmark } from './bookmarks';

export function browserBookmarkSync(
  bootstrap: ReaderBootstrap, notify: (snapshot: BookmarkSnapshot) => void,
  supports?: (position: ReaderBookmark['position']) => boolean, resolvePage?: ComicBookmarkResolver
) {
  const { userId, source, resource: { id } } = bootstrap;
  const original = source.kind === 'reflowable' ? source.originalResource : null;
  const format = original?.sourceFormat ?? null;
  const resourceKey = readerBookmarkStorageKey(userId, id);
  const key = resourceKey + ':' + JSON.stringify([
    currentReaderServerIdentity(), bootstrap.offlineAuthorizationVersion ?? currentAuthorizationVersion(userId),
    original?.assetId ?? bootstrap.primaryAsset?.id, original?.assetVersion ?? bootstrap.comicRevision
  ]);
  const sync = new ReaderBookmarkSync({
    resolvePage,
    read: () => localStorage.getItem(key) ?? localStorage.getItem(resourceKey),
    supported: original ? (item) => isTextBookmark(item) && (!supports || supports(item.position)) : undefined,
    write: (data) => {
      localStorage.setItem(key, data);
    },
    fetch: (signal) => fetchReaderBookmarks(id, format, signal),
    save: (bookmarks, etag, signal) => saveReaderBookmarks(id, format, bookmarks, etag, signal),
    online: () => navigator.onLine,
    exclusive: navigator.locks ? async (signal, run) => { await navigator.locks.request(key, { signal }, run); } : undefined
  }, notify);
  return { key, sync };
}

/** Reconnect on the shelf. Never replay a pending set against a changed file or account. */
export async function flushPendingReaderBookmarks(userId: string, signal: AbortSignal) {
  if (!navigator.onLine || currentUserId() !== userId) return;
  const prefix = readerBookmarkStorageKey(userId, '');
  const scope = ':[' + JSON.stringify(currentReaderServerIdentity()) + ',' + currentAuthorizationVersion(userId) + ',';
  const pending = new Map<string, string[]>();
  for (let n = 0; n < localStorage.length; n++) {
    const key = localStorage.key(n);
    if (!key?.startsWith(prefix)) continue;
    const end = key.indexOf(scope, prefix.length);
    if (end <= prefix.length) continue;
    try {
      if (!parseBookmarkRecord(localStorage.getItem(key))?.pending) continue;
      const id = key.slice(prefix.length, end);
      pending.set(id, [...pending.get(id) ?? [], key]);
    } catch { emitReaderDebug('warning', 'READER_BOOKMARK_STORAGE_INVALID', {}); }
  }
  for (const [id, keys] of pending) {
    if (signal.aborted || currentUserId() !== userId) return;
    try {
      const bootstrap = await fetchReaderBootstrap(id, signal);
      if (signal.aborted || currentUserId() !== userId || bootstrap.userId !== userId) return;
      const { key, sync } = browserBookmarkSync(bootstrap, () => {});
      if (!keys.includes(key)) continue;
      const stop = () => sync.stop();
      signal.addEventListener('abort', stop, { once: true });
      try { await sync.flushPending(); }
      finally {
        signal.removeEventListener('abort', stop);
        stop();
      }
    } catch (error) {
      if (signal.aborted) return;
      emitReaderDebug('warning', 'READER_BOOKMARK_SYNC_FAILED', { cause: error instanceof Error ? error.name : 'unknown' });
    }
  }
}
