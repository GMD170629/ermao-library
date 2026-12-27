import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReaderBootstrap } from './api';
import { ReaderBookmarkSync, type BookmarkSnapshot } from './bookmark-sync';
import type { ReaderBookmark } from './bookmarks';
import { browserBookmarkSync } from './browser-bookmarks';

export function useReaderBookmarks(bootstrap: ReaderBootstrap, enabled: boolean, supports?: (position: ReaderBookmark['position']) => boolean) {
  const [snapshot, setSnapshot] = useState<BookmarkSnapshot>({ bookmarks: [], status: 'saved' });
  const owner = useRef<ReaderBookmarkSync | null>(null);
  useEffect(() => {
    if (!enabled) return;
    const { key, sync } = browserBookmarkSync(bootstrap, setSnapshot, supports);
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
  }, [bootstrap, enabled, supports]);

  const persistBookmarks = useCallback((update: (entries: ReaderBookmark[]) => ReaderBookmark[]) => owner.current?.edit(update), []);
  return {
    ...snapshot, persistBookmarks,
    undoBookmark: () => owner.current?.undo(),
    retryBookmarks: () => { void owner.current?.sync(); }
  };
}
