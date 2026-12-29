import { pdfBookmarkPage } from './adapters/pdf-locator';
import { PdfRangeByteSource } from './adapters/pdf-range-transport';
import { emitReaderDebug } from '../../../lib/reader/debug';
import { currentReaderServerIdentity } from '../../../lib/reader/v5-storage';
import { currentAuthorizationVersion, currentUserId } from '../../../lib/user-preferences';
import { fetchReaderBookmarks, fetchReaderBootstrap, saveReaderBookmarks, type ReaderBootstrap } from './api';
import { ReaderBookmarkSync, parseBookmarkRecord, type BookmarkSnapshot } from './bookmark-sync';
import { isTextBookmark, readerBookmarkStorageKey, type BookmarkPageResolver, type ReaderBookmark } from './bookmarks';

export function browserBookmarkSync(
  bootstrap: ReaderBootstrap, notify: (snapshot: BookmarkSnapshot) => void,
  supports?: (position: ReaderBookmark['position']) => boolean, resolvePage?: BookmarkPageResolver, pdfRevision?: string
) {
  const { userId, source, resource: { id } } = bootstrap;
  if (bootstrap.readerType === 'pdf' && !pdfRevision) throw new Error('PDF_REVISION_MISSING');
  const original = source.kind === 'reflowable' ? source.originalResource : null;
  const format = original?.sourceFormat ?? null;
  const resourceKey = readerBookmarkStorageKey(userId, id);
  const scope = [
    currentReaderServerIdentity(), bootstrap.offlineAuthorizationVersion ?? currentAuthorizationVersion(userId),
    original?.assetId ?? bootstrap.primaryAsset?.id
  ];
  const scopedKey = (revision: string | null) => resourceKey + ':' + JSON.stringify([...scope, revision]);
  const key = scopedKey(pdfRevision ?? original?.assetVersion ?? bootstrap.comicRevision);
  const read = () => {
    const current = localStorage.getItem(key);
    if (!pdfRevision) return current ?? localStorage.getItem(resourceKey);
    if (current !== null) return current;
    // The previous reader keyed PDF edits by asset alone. Adopt them once, after a validated HEAD.
    const priorKey = scopedKey(null);
    const prior = localStorage.getItem(priorKey);
    const legacy = prior ?? localStorage.getItem(resourceKey);
    if (legacy === null || !parseBookmarkRecord(legacy)) return legacy;
    localStorage.setItem(key, legacy);
    localStorage.removeItem(prior === null ? resourceKey : priorKey);
    return legacy;
  };
  const sync = new ReaderBookmarkSync({
    resolvePage: resolvePage ?? (bootstrap.readerType === 'pdf' ? (position) => pdfBookmarkPage(position, bootstrap.resource.pageCount) : undefined),
    read,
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
      let pdfRevision: string | undefined;
      if (bootstrap.readerType === 'pdf') {
        const asset = bootstrap.primaryAsset;
        if (!asset) continue;
        const bytes = new PdfRangeByteSource({ url: asset.url, length: asset.sizeBytes });
        try { pdfRevision = await bytes.probeRevision(signal); }
        finally { bytes.abort(); }
        if (signal.aborted || currentUserId() !== userId) return;
      }
      const { key, sync } = browserBookmarkSync(bootstrap, () => {}, undefined, undefined, pdfRevision);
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
