import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createId } from '../../../lib/reader/v5-storage';
import type { ReaderBootstrap } from './api';
import { browserNotebook, emptyNotebook, notebookScope } from './browser-notebook';
import {
  changeNote, markAppearance, resolveNote, restyleNote, visibleNotes,
  type Annotation, type MarkChange, type Notebook, type TextExcerpt
} from './notebook';

type Edit = (current: Notebook) => Notebook;
type Owner = {
  edit: (change: Edit, send: boolean, markId?: string) => Promise<boolean>;
  startAnnotation: (excerpt: TextExcerpt, writing: boolean) => Promise<{ id?: string; value: Annotation } | null>;
  retry: () => void;
};

function saveNote(edit: Owner['edit'], id: string, content: Annotation, original?: Annotation) {
  return edit((current) => changeNote(current, id, content, createId('edit'), original), true, id);
}

export function useReaderNotebook(bootstrap: ReaderBootstrap, enabled: boolean) {
  const { userId, book, resource, offlineAuthorizationVersion } = bootstrap;
  const scope = notebookScope(userId, offlineAuthorizationVersion);
  const identity = useMemo(() => ({ bookId: book.id, title: book.title, resourceId: resource.id }), [book.id, book.title, resource.id]);
  const [value, setValue] = useState(() => emptyNotebook(identity));
  const [syncFailed, setSyncFailed] = useState(false);
  const [localFailed, setLocalFailed] = useState(false);
  const [retrieved, setRetrieved] = useState(false);
  const owner = useRef<Owner | null>(null);
  useEffect(() => {
    if (!enabled) return;
    const lifetime = new AbortController();
    const { signal } = lifetime;
    const { access, channel, markStyle, sync } = browserNotebook(scope, identity, signal, setValue);
    let running = false;
    let again = false;
    let refresh = false;
    const flush = async (pull = true) => {
      refresh ||= pull;
      if (running) { again = true; return; }
      running = true;
      do {
        again = false;
        const read = refresh;
        refresh = false;
        try {
          await sync(read);
          if (!signal.aborted) setSyncFailed(false);
        } catch (error) {
          if (!signal.aborted) {
            console.warn('Reader notes unavailable', error);
            setSyncFailed(true);
          }
        } finally {
          if (!signal.aborted) setRetrieved(true);
        }
      } while (again && !signal.aborted);
      running = false;
    };
    const edit = async (change?: Edit, send = true, markId?: string) => {
      try {
        let applied = !change;
        await access(change && ((current) => {
          const next = change(current);
          applied = next !== current;
          return next;
        }), markId);
        if (signal.aborted || !applied) return false;
        setLocalFailed(false);
        if (send) void flush(!change);
        return true;
      } catch (error) {
        if (!signal.aborted) {
          console.error('Reader notebook storage unavailable', error);
          setLocalFailed(true);
        }
        return false;
      }
    };
    const startAnnotation: Owner['startAnnotation'] = async ({ quote, chapter, anchor }, writing) => {
      const appearance = await markStyle().catch((error) => {
        if (!signal.aborted) {
          console.error('Reader mark preference unavailable', error);
          setLocalFailed(true);
        }
        return markAppearance(null);
      });
      if (signal.aborted) return null;
      const now = Date.now();
      const value = { quote, chapter, anchor, body: '', tags: [], ...appearance, createdAt: now, updatedAt: now };
      if (writing) return { value };
      const id = createId('note');
      const saved = await saveNote(edit, id, value);
      if (signal.aborted) return null;
      return saved ? { id, value } : { value };
    };
    const retry = () => { if (!document.hidden) void edit(); };
    owner.current = { edit, startAnnotation, retry };
    const stop = () => { owner.current = null; lifetime.abort(); };
    channel?.addEventListener('message', () => { void edit(undefined, false); }, { signal });
    window.addEventListener('online', retry, { signal });
    document.addEventListener('visibilitychange', retry, { signal });
    window.addEventListener('shuku:private-data-clearing', stop, { once: true, signal });
    void edit();
    return stop;
  }, [identity, enabled, scope]);
  const edit = useCallback((change: Edit, send = true, markId?: string) =>
    owner.current?.edit(change, send, markId) ?? Promise.resolve(false), []);
  const notes = useMemo(() => visibleNotes(value), [value]);
  return {
    notes, history: value.history, retrieved, localFailed, syncFailed,
    pending: value.entries.some((entry) => entry.pending && !entry.conflict),
    conflicts: value.entries.filter((entry) => entry.conflict),
    startAnnotation: (excerpt: TextExcerpt, writing: boolean) => owner.current?.startAnnotation(excerpt, writing),
    save: (id: string, content: Annotation, original?: Annotation) => saveNote(edit, id, content, original),
    restyle: (id: string, change: MarkChange) =>
      edit((current) => restyleNote(current, id, change, createId('edit'), Date.now()), true, id),
    remove: (ids: string[], original?: Annotation) => edit((current) => {
      if (current.entries.some((entry) => entry.conflict && ids.includes(entry.id))) return current;
      return ids.reduce((next, id) => changeNote(next, id, null, createId('edit'), original), current);
    }),
    resolve: (id: string, keep: boolean) => edit((current) => resolveNote(current, id, keep ? createId('note') : null, createId('edit'))),
    retry: () => owner.current?.retry(),
    remember: (keyword: string) => edit((current) => current.history[0] === keyword ? current : ({
      ...current, history: [keyword, ...current.history.filter((word) => word !== keyword)]
    }), false),
    clearHistory: () => edit((current) => ({ ...current, history: [] }), false)
  };
}

export type ReaderNotebook = ReturnType<typeof useReaderNotebook>;
