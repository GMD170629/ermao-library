import { ReaderBookmarkSession } from './bookmark-session';
import { parseReaderBookmarks, readBookmarkState, type BookmarkPageResolver, type ReaderBookmark, type ReaderBookmarkState, type RemoteReaderBookmarks } from './bookmarks';

export type BookmarkSyncStatus = 'saved' | 'pending' | 'offline' | 'failed' | 'storage-error';
export type BookmarkSnapshot = { bookmarks: ReaderBookmark[]; status: BookmarkSyncStatus };
type LocalRecord = { bookmarks: ReaderBookmark[]; pending: string | null; pendingIds?: string[] };
type BookmarkPort = {
  read: () => string | null;
  resolvePage?: BookmarkPageResolver;
  supported?: (item: ReaderBookmark) => boolean;
  write: (data: string) => void;
  fetch: (signal: AbortSignal) => Promise<RemoteReaderBookmarks>;
  save: (bookmarks: ReaderBookmark[], etag: string | null, signal: AbortSignal) => Promise<RemoteReaderBookmarks | null>;
  online: () => boolean;
  exclusive?: (signal: AbortSignal, run: () => Promise<void>) => Promise<void>;
};

export function parseBookmarkRecord(raw: string | null, supported?: (item: ReaderBookmark) => boolean): LocalRecord | null {
  if (!raw) return null;
  let value: unknown;
  try { value = JSON.parse(raw); } catch { return null; }
  if (Array.isArray(value) || (value && typeof value === 'object' && 'pendingIds' in value)) {
    try {
      const state = readBookmarkState(raw);
      // Legacy arrays infer pending additions from IDs. Do not replay a partial migration.
      const bookmarks = Array.isArray(value) && supported ? state.bookmarks.filter(supported) : state.bookmarks;
      const pendingIds = bookmarks.length === state.bookmarks.length ? state.pendingIds : [];
      return { bookmarks, pendingIds, pending: pendingIds.length ? 'edited' : null };
    } catch { return null; }
  }
  if (!value || typeof value !== 'object' || !('bookmarks' in value) || !Array.isArray(value.bookmarks)
      || !('pending' in value) || !(value.pending === null || (typeof value.pending === 'string' && value.pending))) return null;
  const parsed = parseReaderBookmarks(value.bookmarks);
  if (!parsed) return null;
  const bookmarks = supported ? parsed.filter(supported) : parsed;
  // Never replay a partial legacy collection as a replacement, especially an empty one.
  return { bookmarks, pending: bookmarks.length === value.bookmarks.length ? value.pending : null };
}

/** Owns browser storage, tab invalidation and the legacy whole-set outbox. */
export class ReaderBookmarkSync {
  private owner?: ReaderBookmarkSession;
  private stored: string | null = null;
  private failedWrite?: string;
  private snapshot: ReaderBookmark[] = [];
  private stopped = false;

  constructor(private readonly port: BookmarkPort, private readonly notify: (snapshot: BookmarkSnapshot) => void) {}

  private show(status: BookmarkSyncStatus) {
    if (this.stopped) return;
    // Keep the full set for whole-collection PUTs, even when this edition cannot open a chapter.
    const bookmarks = this.port.supported ? this.snapshot.filter(this.port.supported) : this.snapshot;
    this.notify({ bookmarks, status });
  }

  private changed = (state: ReaderBookmarkState) => {
    this.snapshot = state.bookmarks;
    this.show(this.failedWrite ? 'storage-error' : !state.pendingIds.length ? 'saved' : this.port.online() ? 'pending' : 'offline');
  };

  private write = (data: string) => {
    try {
      this.port.write(data);
    } catch (error) {
      this.failedWrite = data;
      this.snapshot = readBookmarkState(data).bookmarks;
      throw error;
    }
    this.stored = data;
    this.failedWrite = undefined;
  };

  private current() {
    if (this.stopped || this.failedWrite) return false;
    if (this.stored === this.port.read()) return true;
    this.reload();
    return false;
  }

  private async open(refresh: boolean, pendingOnly = false) {
    if (this.stopped) return;
    this.owner?.close();
    this.owner = undefined;
    let record: LocalRecord | null;
    try {
      this.stored = this.port.read();
      record = parseBookmarkRecord(this.stored, this.port.supported);
    } catch { this.show('storage-error'); return; }
    if (pendingOnly && !record?.pending) return;
    const local = record?.bookmarks ?? [];
    let legacy = Boolean(record?.pending && !record.pendingIds);
    let initial = false;
    const owner = new ReaderBookmarkSession({
      resolvePage: this.port.resolvePage,
      read: () => JSON.stringify({ bookmarks: local, pendingIds: record?.pendingIds ?? [] }),
      write: this.write,
      onChange: this.changed,
      onStorageError: () => this.show('storage-error'),
      onSyncError: () => this.show(this.port.online() ? 'failed' : 'offline'),
      online: () => (initial || refresh) && this.port.online(),
      exclusive: this.port.exclusive,
      load: async (signal) => {
        if (!this.current()) throw new Error('BOOKMARK_STATE_CHANGED');
        if (legacy) {
          const saved = await this.port.save(local, null, signal);
          if (!saved) throw new Error('BOOKMARK_CONFLICT');
          legacy = false;
          return saved;
        }
        const result = await this.port.fetch(signal);
        if (signal.aborted || !this.current()) throw new Error('BOOKMARK_STATE_CHANGED');
        return result;
      },
      replace: async (entries, etag, signal) => {
        if (!this.current()) throw new Error('BOOKMARK_STATE_CHANGED');
        const saved = await this.port.save(entries, etag, signal);
        if (signal.aborted || !this.current()) throw new Error('BOOKMARK_STATE_CHANGED');
        return saved;
      }
    });
    this.owner = owner;
    const started = owner.start();
    initial = true;
    await started;
  }

  start() { return this.open(true); }
  reload() { if (!this.failedWrite) void this.open(false); }
  flushPending() { return this.open(true, true); }
  edit(update: (entries: ReaderBookmark[]) => ReaderBookmark[]) { return this.owner?.edit(update) ?? false; }
  undo() { return this.owner?.undo() ?? false; }
  async sync() {
    if (this.stopped) return;
    if (this.failedWrite) {
      try { this.write(this.failedWrite); } catch { this.show('storage-error'); return; }
      return this.start();
    }
    if (!this.owner) return this.start();
    await this.owner.synchronize();
  }
  stop() { this.stopped = true; this.owner?.close(); }
}
