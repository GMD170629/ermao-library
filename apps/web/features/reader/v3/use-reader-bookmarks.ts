import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReaderBootstrap } from './api';
import { ReaderBookmarkSync, type BookmarkSnapshot } from './bookmark-sync';
import type { BookmarkPageResolver, ReaderBookmark } from './bookmarks';
import { browserBookmarkSync } from './browser-bookmarks';

export function useReaderBookmarks(bootstrap: ReaderBootstrap, enabled: boolean,
  supports?: (position: ReaderBookmark['position']) => boolean, resolvePage?: BookmarkPageResolver, pdfRevision?: string) {
  const [snapshot, setSnapshot] = useState<BookmarkSnapshot>({ bookmarks: [], status: 'saved' });
  const owner = useRef<ReaderBookmarkSync | null>(null);
  useEffect(() => {
    if (!enabled || (bootstrap.readerType === 'pdf' && !pdfRevision)) return;
    const { key, sync } = browserBookmarkSync(bootstrap, setSnapshot, supports, resolvePage, pdfRevision);
    owner.current = sync;
    const refresh = () => { if (document.visibilityState === 'visible') void sync.sync(); };
    const stop = () => { sync.stop(); owner.current = null; };
    const change = (event: StorageEvent) => { if (event.key === key) sync.reload(); };
    window.addEventListener('storage', change);
    window.addEventListener('online', refresh);
    document.addEventListener('visibilitychange', refresh);
    window.addEventListener('shuku:private-data-clearing', stop);
    void sync.start();
    return () => {
      stop();
      window.removeEventListener('storage', change);
      window.removeEventListener('online', refresh);
      document.removeEventListener('visibilitychange', refresh);
      window.removeEventListener('shuku:private-data-clearing', stop);
    };
  }, [bootstrap, enabled, supports, resolvePage, pdfRevision]);

  const persistBookmarks = useCallback((update: (entries: ReaderBookmark[]) => ReaderBookmark[]) => owner.current?.edit(update) ?? false, []);
  return {
    ...snapshot, persistBookmarks,
    undoBookmark: () => owner.current?.undo(),
    retryBookmarks: () => { void owner.current?.sync(); }
  };
}
