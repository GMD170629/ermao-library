import { mergeReaderBookmarks, parseReaderBookmarks, type ReaderBookmark } from './bookmarks';

export type BookmarkSyncStatus = 'saved' | 'pending' | 'offline' | 'failed' | 'storage-error';
export type BookmarkSnapshot = { bookmarks: ReaderBookmark[]; status: BookmarkSyncStatus };
type LocalRecord = { bookmarks: ReaderBookmark[]; pending: string | null };
type BookmarkPort = {
  read: () => string | null;
  supported?: (item: ReaderBookmark) => boolean;
  write: (data: string) => void;
  fetch: (signal: AbortSignal) => Promise<ReaderBookmark[]>;
  save: (bookmarks: ReaderBookmark[], signal: AbortSignal) => Promise<ReaderBookmark[]>;
  online: () => boolean;
  exclusive?: (signal: AbortSignal, run: () => Promise<void>) => Promise<void>;
};

export function parseBookmarkRecord(raw: string | null, supported?: (item: ReaderBookmark) => boolean): LocalRecord | null {
  if (!raw) return null;
  let value: unknown;
  try { value = JSON.parse(raw); } catch { return null; }
  if (!value || typeof value !== 'object' || !('bookmarks' in value) || !Array.isArray(value.bookmarks)
      || !('pending' in value) || !(value.pending === null || (typeof value.pending === 'string' && value.pending))) return null;
  const parsed = parseReaderBookmarks(value.bookmarks);
  if (!parsed) return null;
  const bookmarks = supported ? parsed.filter(supported) : parsed;
  // Never replay a partial legacy collection as a replacement, especially an empty one.
  return { bookmarks, pending: bookmarks.length === value.bookmarks.length ? value.pending : null };
}

/** One durable value contains both the visible set (including []) and the latest write token. */
export class ReaderBookmarkSync {
  private record: LocalRecord = { bookmarks: [], pending: null };
  private stored: string | null = null;
  private flight: Promise<void> | null = null;
  private refreshing: AbortController | null = null;
  private readonly lifetime = new AbortController();
  private unsaved = false;
  private undoEntry: { renamed: ReaderBookmark } | { added: string } | { removed: ReaderBookmark } | null = null;

  constructor(private readonly port: BookmarkPort, private readonly notify: (snapshot: BookmarkSnapshot) => void) {}

  private show(status: BookmarkSyncStatus) {
    if (!this.lifetime.signal.aborted) this.notify({ bookmarks: this.record.bookmarks, status });
  }

  private load() {
    try {
      this.stored = this.port.read();
      this.record = parseBookmarkRecord(this.stored, this.port.supported) ?? { bookmarks: [], pending: null };
      this.show(this.record.pending ? 'pending' : 'saved');
      return true;
    } catch {
      this.show('storage-error');
      return false;
    }
  }

  private commit(next: LocalRecord) {
    this.record = next;
    try {
      const raw = JSON.stringify(next);
      this.port.write(raw);
      this.stored = raw;
      this.unsaved = false;
      this.show(next.pending ? 'pending' : 'saved');
      return true;
    } catch {
      this.unsaved = true;
      this.show('storage-error');
      return false;
    }
  }

  private replace(bookmarks: ReaderBookmark[]) {
    this.refreshing?.abort();
    const pending = Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-');
    if (this.commit({ bookmarks, pending })) return this.sync();
    return Promise.resolve();
  }

  edit(update: (bookmarks: ReaderBookmark[]) => ReaderBookmark[]) {
    const before = this.record.bookmarks;
    const next = update(before);
    const removed = before.find((b) => !next.some((n) => n.id === b.id));
    const added = next.find((b) => !before.some((n) => n.id === b.id));
    const renamed = before.find((b) => next.some((n) => n.id === b.id && n.label !== b.label));
    this.undoEntry = renamed ? { renamed } : removed ? { removed } : added ? { added: added.id } : null;
    if (this.undoEntry) void this.replace(next);
  }

  undo() {
    const entry = this.undoEntry;
    if (!entry) return;
    this.undoEntry = null;
    const current = this.record.bookmarks;
    void this.replace('renamed' in entry ? current.map((b) => b.id === entry.renamed.id ? entry.renamed : b) : 'added' in entry
      ? current.filter((b) => b.id !== entry.added)
      : mergeReaderBookmarks(current, [entry.removed]));
  }

  reload() {
    this.refreshing?.abort();
    if (!this.unsaved) this.load();
  }

  async flushPending() {
    if (this.load() && this.record.pending) await this.sync();
  }

  async start() {
    this.refreshing?.abort();
    if (!this.load()) return;
    if (this.record.pending) return this.sync();
    if (!this.port.online()) return;
    const request = new AbortController();
    this.refreshing = request;
    const before = this.stored;
    try {
      const remote = await this.port.fetch(request.signal);
      if (request.signal.aborted || this.stored !== before || this.port.read() !== before) return;
      this.commit({ bookmarks: this.port.supported ? remote.filter(this.port.supported) : remote, pending: null });
    } catch {
      if (!request.signal.aborted) this.show('failed');
    } finally { if (this.refreshing === request) this.refreshing = null; }
  }

  sync(): Promise<void> {
    if (this.lifetime.signal.aborted) return Promise.resolve();
    if (this.unsaved && !this.commit(this.record)) return Promise.resolve();
    if (!this.record.pending) return this.start();
    if (!this.port.online()) {
      this.show('offline');
      return Promise.resolve();
    }
    if (!this.flight) {
      const work = this.port.exclusive
        ? this.port.exclusive(this.lifetime.signal, () => this.drain())
        : this.drain();
      this.flight = work.catch(() => this.show('failed')).finally(() => {
        this.flight = null;
      });
    }
    return this.flight;
  }

  private async drain() {
    const { signal } = this.lifetime;
    while (this.record.pending && !signal.aborted && !this.unsaved) {
      const sent = this.record;
      this.show('pending');
      try {
        // A different tab may have committed a later set while this writer waited.
        if (this.port.read() !== this.stored) { this.load(); return; }
        const accepted = await this.port.save(sent.bookmarks, signal);
        if (signal.aborted) return;
        if (this.record.pending !== sent.pending) continue;
        if (this.port.read() !== this.stored) { this.load(); return; }
        this.commit({ bookmarks: this.port.supported ? accepted.filter(this.port.supported) : accepted, pending: null });
      } catch {
        if (signal.aborted) return;
        if (this.record.pending !== sent.pending) continue;
        this.show(this.port.online() ? 'failed' : 'offline');
        return;
      }
    }
  }

  stop() {
    this.refreshing?.abort();
    this.lifetime.abort();
  }
}
