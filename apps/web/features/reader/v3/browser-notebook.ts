import { currentReaderServerIdentity, readerNotebooks } from '../../../lib/reader/v5-storage';
import { currentAuthorizationVersion, currentUserId } from '../../../lib/user-preferences';
import {
  changedMarkAppearance, markAppearance, markColors, markStyles, receiveNotes, visibleNotes, type Annotation, type LibraryNote,
  type Notebook, type NoteChange
} from './notebook';

function object(item: unknown): item is Record<string, unknown> {
  return Boolean(item && typeof item === 'object' && !Array.isArray(item));
}

function isSummary(item: unknown): item is Omit<Annotation, 'anchor'> & Record<string, unknown> {
  return object(item) && typeof item.body === 'string' && typeof item.chapter === 'string'
    && typeof item.quote === 'string' && !!item.quote && Array.isArray(item.tags)
    && item.tags.every((tag) => typeof tag === 'string')
    && markColors.some((color) => color === item.color) && markStyles.some((style) => style === item.style)
    && Number.isSafeInteger(item.createdAt) && Number.isSafeInteger(item.updatedAt);
}

function isChange(row: unknown): row is NoteChange {
  if (!object(row) || typeof row.id !== 'string' || !row.id || typeof row.mutationId !== 'string'
    || !row.mutationId || !Number.isSafeInteger(row.revision) || Number(row.revision) < 0) return false;
  const value = row.value;
  if (value === null) return true;
  if (!isSummary(value) || !('anchor' in value) || !object(value.anchor)) return false;
  const anchor = value.anchor;
  return object(anchor.locator) && typeof anchor.locator.href === 'string' && typeof anchor.edition === 'string'
    && Number.isSafeInteger(anchor.spine) && Number(anchor.spine) >= 0
    && (anchor.offset === null || (Number.isSafeInteger(anchor.offset) && Number(anchor.offset) >= 0));
}

function isNotebook(raw: unknown): raw is Notebook {
  return object(raw) && typeof raw.resourceId === 'string' && typeof raw.bookId === 'string'
    && typeof raw.title === 'string' && Number.isSafeInteger(raw.cursor)
    && Array.isArray(raw.history) && raw.history.every((word) => typeof word === 'string')
    && Array.isArray(raw.entries) && raw.entries.every((e: unknown) =>
      object(e) && typeof e.id === 'string' && (e.remote === undefined || isChange(e.remote))
      && (e.pending === undefined || isChange(e.pending)));
}

async function requestItems(path: string, signal: AbortSignal, mutation?: NoteChange): Promise<unknown[]> {
  const response = await fetch('/api/reader/v5/' + path, {
    signal, credentials: 'same-origin', cache: 'no-store',
    ...mutation ? { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(mutation) } : {}
  });
  if (response.ok) {
    const result: unknown = await response.json();
    if (object(result) && result.ok === true && object(result.data) && Array.isArray(result.data.items)) return result.data.items;
  }
  throw new Error('READER_ANNOTATIONS_RESPONSE_INVALID');
}

export function notebookScope(userId: string, version = currentAuthorizationVersion(userId)) {
  return JSON.stringify([currentReaderServerIdentity(), userId, version]);
}

type BookIdentity = Pick<Notebook, 'resourceId' | 'bookId' | 'title'>;
export function emptyNotebook(identity: BookIdentity): Notebook {
  return { ...identity, cursor: 0, entries: [], history: [] };
}

export function browserNotebook(scope: string, identity: BookIdentity, signal: AbortSignal, notify: (book: Notebook) => void) {
  const { resourceId, bookId, title } = identity;
  const name = 'reader-notes:' + scope + ':' + resourceId;
  const channel = typeof BroadcastChannel === 'function' ? new BroadcastChannel(name) : null;
  signal.addEventListener('abort', () => channel?.close(), { once: true });
  const read = (raw: unknown): Notebook => {
    if (raw === undefined) return emptyNotebook({ resourceId, bookId, title });
    if (!isNotebook(raw) || raw.resourceId !== resourceId) throw new Error('READER_NOTEBOOK_INVALID');
    return raw;
  };
  async function markStyle() {
    signal.throwIfAborted();
    const raw = await readerNotebooks.markStyle(scope);
    signal.throwIfAborted();
    return markAppearance(raw);
  }
  async function access(edit?: (value: Notebook) => Notebook, markId?: string) {
    signal.throwIfAborted();
    let changed = false;
    const result = await readerNotebooks.access(scope, resourceId, edit ? (raw) => {
      signal.throwIfAborted();
      const current = read(raw);
      const next = edit(current);
      changed = current !== next;
      if (!changed) return { book: raw };
      return {
        book: { ...next, bookId, title },
        markStyle: markId ? changedMarkAppearance(current, next, markId) : undefined
      };
    } : undefined);
    signal.throwIfAborted();
    const book = read(result);
    notify(book);
    if (changed) channel?.postMessage('changed');
    return book;
  }
  function authorized() {
    signal.throwIfAborted();
    if (currentUserId() && scope !== notebookScope(currentUserId())) throw new Error('READER_ACCOUNT_CHANGED');
  }
  async function transfer(after: number, mutation?: NoteChange) {
    authorized();
    const path = 'resources/' + encodeURIComponent(resourceId) + '/annotations';
    const rows = await requestItems(path + (mutation ? '' : '?after=' + after), signal, mutation);
    authorized();
    if (!rows.every(isChange) || rows.some((row) => row.revision <= after)
      || (mutation && (rows.length !== 1 || rows[0].id !== mutation.id))) throw new Error('READER_NOTE_CHANGE_INVALID');
    if (rows.length) await access((book) => receiveNotes(book, rows, !mutation));
  }
  async function sync(pull: boolean) {
    async function run() {
      if (pull) await transfer((await access()).cursor);
      while (navigator.onLine) {
        let mutation: NoteChange | undefined;
        await access((book) => {
          const next = book.entries.find((entry) => entry.pending && !entry.conflict);
          mutation = next?.pending;
          if (!next || !mutation || next.sent === mutation.mutationId) return book;
          const sent = mutation.mutationId;
          return { ...book, entries: book.entries.map((entry) => entry === next ? { ...entry, sent } : entry) };
        });
        if (!mutation) return;
        await transfer(mutation.revision, mutation);
      }
    }
    if (!navigator.onLine) return;
    if (navigator.locks) await navigator.locks.request(name, { signal }, run);
    else await run();
  }
  return { access, markStyle, sync, channel };
}

export async function flushPendingReaderNotes(userId: string, signal: AbortSignal) {
  const scope = notebookScope(userId);
  const books = await readerNotebooks.list(scope);
  for (const book of books) {
    if (signal.aborted || !navigator.onLine || currentUserId() !== userId) return;
    if (!isNotebook(book) || !book.entries.some((e) => e.pending && !e.conflict)) continue;
    const lifetime = new AbortController();
    const stop = () => lifetime.abort();
    signal.addEventListener('abort', stop, { once: true });
    try { await browserNotebook(scope, book, lifetime.signal, () => {}).sync(true); }
    catch (error) { if (!signal.aborted) console.warn('Reader notes sync unavailable', error); }
    finally { signal.removeEventListener('abort', stop); stop(); }
  }
}

export async function libraryNotes(scope: string, signal: AbortSignal) {
  const remote = navigator.onLine ? await requestItems('annotations', signal).catch((error) => {
    signal.throwIfAborted();
    console.warn('Reader notes center offline', error);
    return null;
  }) : null;
  const results = new Map<string, LibraryNote>();
  for (const item of remote ?? []) {
    if (!object(item) || !isSummary(item) || typeof item.title !== 'string' || typeof item.id !== 'string'
      || typeof item.resourceId !== 'string' || typeof item.bookId !== 'string') throw new Error('READER_NOTE_SUMMARY_INVALID');
    results.set(JSON.stringify([item.resourceId, item.id]), { ...item, title: item.title, id: item.id, resourceId: item.resourceId, bookId: item.bookId });
  }
  for (const book of await readerNotebooks.list(scope)) {
    if (!isNotebook(book)) continue;
    const pending = new Set(book.entries.filter((e) => e.pending).map((e) => e.id));
    for (const id of pending) results.delete(JSON.stringify([book.resourceId, id]));
    for (const note of visibleNotes(book)) {
      if (!remote || pending.has(note.id)) results.set(JSON.stringify([book.resourceId, note.id]), {
        ...note, resourceId: book.resourceId, bookId: book.bookId, title: book.title
      });
    }
  }
  return { notes: [...results.values()].sort((a, b) => b.updatedAt - a.updatedAt), offline: !remote };
}
