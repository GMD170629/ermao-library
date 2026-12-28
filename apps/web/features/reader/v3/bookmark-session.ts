import type { ReaderPositionReport } from '@shuku/reader-core';
import {
  normalizeReaderBookmarks, readBookmarkState, readerBookmarkId, removeReaderBookmark, toggleReaderBookmark,
  type ComicBookmarkResolver, type ReaderBookmark, type ReaderBookmarkState, type RemoteReaderBookmarks
} from './bookmarks';

type BookmarkPorts = {
  read: () => string | null;
  write: (state: string) => void;
  load: (signal: AbortSignal) => Promise<RemoteReaderBookmarks>;
  replace: (bookmarks: ReaderBookmark[], etag: string | null, signal: AbortSignal) => Promise<RemoteReaderBookmarks | null>;
  resolvePage?: ComicBookmarkResolver;
  onChange: (state: ReaderBookmarkState) => void;
  onStorageError: () => void;
  onSyncError?: () => void;
  online?: () => boolean;
  exclusive?: (signal: AbortSignal, run: () => Promise<void>) => Promise<void>;
};

/** One reader owns its local snapshot, undo operation and in-flight synchronization. */
export class ReaderBookmarkSession {
  private readonly controller = new AbortController();
  private state: ReaderBookmarkState = { bookmarks: [], pendingIds: [] };
  private undoChange?: { id: string; removed?: ReaderBookmark };
  private inFlight?: Promise<void>;
  private needsRefresh = true;
  private etag: string | null = null;
  private retryRequested = false;

  constructor(private readonly ports: BookmarkPorts) {}

  start() {
    try {
      const local = readBookmarkState(this.ports.read());
      const aliases = new Map(local.bookmarks.map(({ id, position }) => [
        id, this.ports.resolvePage?.(position)?.bookmarkId ?? id
      ]));
      this.state = {
        bookmarks: normalizeReaderBookmarks(local.bookmarks, this.ports.resolvePage),
        pendingIds: [...new Set(local.pendingIds.map((id) => aliases.get(id) ?? id))]
      };
    } catch {
      this.ports.onStorageError();
    }
    this.ports.onChange(this.state);
    return this.synchronize();
  }

  edit(update: (entries: ReaderBookmark[]) => ReaderBookmark[]) {
    const before = this.state.bookmarks;
    const next = update(before);
    const previous = before.find((item) => !next.includes(item));
    const id = previous?.id ?? next.find((item) => !before.includes(item))?.id;
    return id ? this.mutate(id, next, previous) : false;
  }

  close() {
    this.controller.abort();
  }

  toggle(position: ReaderPositionReport, label: string) {
    const id = readerBookmarkId(position, this.ports.resolvePage);
    if (!id) return false;
    const current = this.state.bookmarks;
    const previous = current.find((entry) => entry.id === id);
    return this.mutate(id, toggleReaderBookmark(current, {
      position, label: label.slice(0, 500), createdAt: new Date().toISOString()
    }, this.ports.resolvePage), previous);
  }

  rename(id: string, name: string) {
    const current = this.state.bookmarks;
    const existing = current.find((item) => item.id === id);
    const label = name.trim();
    if (!existing || !label || label.length > 500) return false;
    if (label === existing.label) return true;
    return this.mutate(id, current.map((item) => item.id === id ? { ...item, label } : item), existing);
  }

  saveRegion(position: ReaderPositionReport, label: string) {
    const id = this.ports.resolvePage?.(position)?.bookmarkId;
    if (!id) return false;
    const current = this.state.bookmarks;
    const existing = current.find((item) => item.id === id);
    const updated = existing ? { ...existing, position }
      : { id, position, label: label.slice(0, 500), createdAt: new Date().toISOString() };
    return this.mutate(id, [...removeReaderBookmark(current, id), updated], existing);
  }

  remove(id: string) {
    const removed = this.state.bookmarks.find((entry) => entry.id === id);
    if (!removed) return false;
    return this.mutate(id, removeReaderBookmark(this.state.bookmarks, id), removed);
  }

  undo() {
    const change = this.undoChange;
    if (!change) return false;
    const next = removeReaderBookmark(this.state.bookmarks, change.id);
    if (change.removed) next.push(change.removed);
    if (!this.mutate(change.id, next)) return false;
    this.undoChange = undefined;
    return true;
  }

  private mutate(id: string, bookmarks: ReaderBookmark[], removed?: ReaderBookmark) {
    if (this.controller.signal.aborted) return false;
    const next = {
      bookmarks: normalizeReaderBookmarks(bookmarks, this.ports.resolvePage),
      pendingIds: [...new Set([...this.state.pendingIds, id])]
    };
    if (!this.commit(next)) return false;
    this.undoChange = { id, removed };
    // A server without version support needs a fresh GET before a whole-set PUT.
    void this.synchronize(this.etag === null);
    return true;
  }

  private commit(next: ReaderBookmarkState) {
    try {
      this.ports.write(JSON.stringify(next));
    } catch {
      this.ports.onStorageError();
      return false;
    }
    this.state = next;
    this.ports.onChange(next);
    return true;
  }

  synchronize(refresh = true): Promise<void> {
    if (this.controller.signal.aborted) return Promise.resolve();
    if (this.inFlight) {
      this.retryRequested = true;
      return this.inFlight;
    }
    this.needsRefresh ||= refresh;
    if (this.ports.online?.() === false) return Promise.resolve();
    const run = this.ports.exclusive ? this.ports.exclusive(this.controller.signal, () => this.drain()) : this.drain();
    this.inFlight = run.catch(() => {
      if (!this.controller.signal.aborted) this.ports.onSyncError?.();
    }).finally(() => {
      this.inFlight = undefined;
      if (this.retryRequested) return this.synchronize();
    });
    return this.inFlight;
  }

  private async refreshFromServer(signal: AbortSignal) {
    const response = await this.ports.load(signal);
    if (signal.aborted) return false;
    const remote = normalizeReaderBookmarks(response.bookmarks, this.ports.resolvePage);
    // Capture edits made during the GET, including an ID deleted from an empty list.
    const { bookmarks, pendingIds } = this.state;
    const edited = new Set(pendingIds);
    const combined = normalizeReaderBookmarks([
      ...remote.filter(({ id }) => !edited.has(id)),
      ...bookmarks.filter(({ id }) => edited.has(id))
    ], this.ports.resolvePage);
    const next = { bookmarks: combined, pendingIds };
    if (!this.commit(next)) {
      if (pendingIds.length) return false;
      // A storage warning should not prevent opening a server bookmark.
      this.state = next;
      this.ports.onChange(next);
    }
    this.etag = response.etag;
    this.needsRefresh = false;
    return true;
  }

  private async drain() {
    const { signal } = this.controller;
    this.retryRequested = false;
    let rejected: string | null = null;
    try {
      while (!signal.aborted) {
        if (this.needsRefresh && !await this.refreshFromServer(signal)) return;
        if (!this.state.pendingIds.length) return;
        this.retryRequested = false;
        const before = this.state;
        const acknowledged = await this.ports.replace(before.bookmarks, this.etag, signal);
        if (signal.aborted) return;
        if (!acknowledged) {
          this.needsRefresh = true;
          if (!this.etag || rejected === this.etag) {
            this.ports.onSyncError?.();
            return;
          }
          rejected = this.etag;
          continue;
        }
        this.etag = acknowledged.etag;
        if (before !== this.state) continue;
        this.commit({ bookmarks: normalizeReaderBookmarks(acknowledged.bookmarks, this.ports.resolvePage), pendingIds: [] });
        return;
      }
    } catch {
      if (!signal.aborted) this.ports.onSyncError?.();
      // Keep the durable snapshot. Reconcile untouched pages before the next PUT.
      this.needsRefresh = true;
    }
  }
}
