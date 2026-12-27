import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createId } from '../../../lib/reader/v5-storage';
import type { ReaderBootstrap } from './api';
import { browserNotebook, emptyNotebook, notebookScope } from './browser-notebook';
import { changeNote, resolveNote, visibleNotes, type Annotation, type Notebook } from './notebook';

type Edit = (current: Notebook) => Notebook;
type Owner = { edit: (change: Edit, send: boolean) => Promise<boolean>; retry: () => void };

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
    const { access, channel, sync } = browserNotebook(scope, identity, signal, setValue);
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
    const edit = async (change?: Edit, send = true) => {
      try {
        let applied = !change;
        await access(change && ((current) => {
          const next = change(current);
          applied = next !== current;
          return next;
        }));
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
    const retry = () => { if (!document.hidden) void edit(); };
    owner.current = { edit, retry };
    const stop = () => { owner.current = null; lifetime.abort(); };
    channel?.addEventListener('message', () => { void edit(undefined, false); }, { signal });
    window.addEventListener('online', retry, { signal });
    document.addEventListener('visibilitychange', retry, { signal });
    window.addEventListener('shuku:private-data-clearing', stop, { once: true, signal });
    void edit();
    return stop;
  }, [identity, enabled, scope]);
  const edit = useCallback((change: Edit, send = true) => owner.current?.edit(change, send) ?? Promise.resolve(false), []);
  const notes = useMemo(() => visibleNotes(value), [value]);
  return {
    notes, history: value.history, retrieved, localFailed, syncFailed,
    pending: value.entries.some((entry) => entry.pending && !entry.conflict),
    conflicts: value.entries.filter((entry) => entry.conflict),
    save: (id: string, content: Annotation, original?: Annotation) => edit((current) => changeNote(current, id, content, createId('edit'), original)),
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
