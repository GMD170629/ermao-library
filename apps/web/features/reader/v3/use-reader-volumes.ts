import type { ReaderPreferences } from '@shuku/reader-core';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { bookContentRanks, fetchResourceDetail, RESOURCE_DETAIL_LIST_PAGE_SIZE } from '../../books/public';
import type { ReaderBootstrap, ReaderResource } from './api';
import { adjacentVolume, readingVolumes } from './reader-volume-order';
import { emitReaderDebug, getReaderRuntime } from '../../../lib/reader';
import { currentReaderServerIdentity } from '../../../lib/reader/v5-storage';
import { ensureReaderOriginal, offlineReaderOpenings, readerBootstrapForOpening } from './original-publication/offline-reading';
import { flattenReadiumNavigationEntries, readiumNavigationEntries } from './adapters/readium-navigation';

type Preparation = { status: 'loading'; percent?: number } | { status: 'failed' | 'ready' };
type VolumeSection = { title: string; id: string; key?: string; depth: number };
export type VolumeOutline = { items: VolumeSection[]; page: number; pages: number };
export type ReaderVolumes = {
  entries: ReaderResource[];
  current: number;
  total: number;
  status: Record<string, Preparation>;
  prepare: (id: string) => void;
  cancel: (id: string) => void;
  preview: (id: string, page: number, signal: AbortSignal) => Promise<VolumeOutline>;
  open: (id: string, chapter?: string) => void;
};

export function readerVolumes(bootstrap: ReaderBootstrap) {
  return readingVolumes(bootstrap, bookContentRanks(bootstrap.userId, bootstrap.book.id), 'reflowable');
}

export function useVolumeSequence(bootstrap: ReaderBootstrap, preferences: ReaderPreferences, active: boolean) {
  const ordered = useMemo(() => readingVolumes(bootstrap, bookContentRanks(bootstrap.userId, bootstrap.book.id)), [bootstrap]);
  const current = ordered.findIndex((entry) => entry.id === bootstrap.resource.id);
  const skip = bootstrap.readerType === 'comic' ? preferences.comic : undefined;
  const previous = adjacentVolume(ordered, current, false, skip);
  const first = adjacentVolume(ordered, current, true, skip);
  const [checked, setChecked] = useState<{ origin: ReaderResource; next?: ReaderResource }>();
  const verify = active && skip?.skipRead && first;
  const duplicates = skip?.skipDuplicates;
  useEffect(() => {
    if (!verify) return;
    const controller = new AbortController();
    const { signal } = controller;
    void (async () => {
      let next: ReaderResource | undefined = verify;
      while (next) {
        const pending = await getReaderRuntime().progress.readPendingProgress({
          serverIdentity: currentReaderServerIdentity(), userId: bootstrap.userId, bookId: bootstrap.book.id, resourceId: next.id
        }, signal);
        if (!pending || pending.position.presentation.displayPercent < 100) break;
        next = adjacentVolume(ordered, ordered.indexOf(next), true, { skipRead: true, skipDuplicates: !!duplicates });
      }
      if (!signal.aborted) setChecked({ origin: verify, next });
    })().catch((error) => {
      if (!signal.aborted) emitReaderDebug('warning', 'READER_VOLUME_PROGRESS_UNAVAILABLE', { error });
    });
    return () => controller.abort();
  }, [verify, ordered, duplicates, bootstrap.userId, bootstrap.book.id]);
  return { ordered, previous, next: verify && checked?.origin === verify ? checked.next : first };
}

export function useReaderVolumes(
  bootstrap: ReaderBootstrap, preferences: ReaderPreferences, enabled: boolean, progress: number, offlineReady: boolean,
  open: (id: string, page?: number, chapter?: string) => void
): ReaderVolumes | undefined {
  const entries = useMemo(() => readerVolumes(bootstrap), [bootstrap]);
  const current = entries.findIndex((row) => row.id === bootstrap.resource.id);
  const multiple = enabled && current >= 0 && entries.length > 1;
  const [status, setStatus] = useState<Record<string, Preparation>>({});
  const downloads = useRef(new Map<string, AbortController>());
  const local = useRef(new Map<string, ReaderBootstrap>());
  useEffect(() => {
    if (!multiple) return;
    const controller = new AbortController();
    const active = downloads.current;
    const known = local.current;
    const stop = () => {
      controller.abort();
      active.forEach((download) => download.abort());
      active.clear();
      known.clear();
    };
    window.addEventListener('shuku:private-data-clearing', stop);
    void offlineReaderOpenings(controller.signal).then((rows) => {
      if (controller.signal.aborted) return;
      const saved: Record<string, Preparation> = {};
      for (const row of rows) {
        if (row.book.id !== bootstrap.book.id || row.userId !== bootstrap.userId || row.resource.id === bootstrap.resource.id) continue;
        known.set(row.resource.id, row);
        saved[row.resource.id] = { status: 'ready' };
      }
      setStatus((old) => ({ ...saved, ...old }));
    }).catch((error) => { if (!controller.signal.aborted) console.warn('Offline volumes unavailable', error); });
    return () => { stop(); window.removeEventListener('shuku:private-data-clearing', stop); };
  }, [bootstrap, multiple]);
  const cancel = useCallback((id: string) => {
    const pending = downloads.current.get(id);
    if (!pending) return;
    pending.abort();
    downloads.current.delete(id);
    setStatus((old) => { const copy = { ...old }; delete copy[id]; return copy; });
  }, []);
  const openOriginal = useCallback(async (volume: ReaderBootstrap, data: Blob, signal: AbortSignal) => {
    if (volume.source.kind !== 'reflowable') throw new Error('READIUM_SOURCE_INVALID');
    const { openReadiumPublication } = await import('./adapters/readium-publication');
    signal.throwIfAborted();
    return openReadiumPublication(data, volume.source.sourceFormat, volume.book.title,
      preferences.epub.readingProgression, preferences.epub.writingMode, signal);
  }, [preferences.epub.readingProgression, preferences.epub.writingMode]);

  const prepare = useCallback((id: string) => {
    if (downloads.current.has(id) || !entries.some((entry) => entry.id === id)) return;
    const controller = new AbortController();
    const { signal } = controller;
    downloads.current.set(id, controller);
    const update = (next: Preparation) => { if (!signal.aborted) setStatus((old) => ({ ...old, [id]: next })); };
    update({ status: 'loading' });
    void (async () => {
      const next = await readerBootstrapForOpening(id, signal);
      if (next.userId !== bootstrap.userId || next.book.id !== bootstrap.book.id || next.resource.id !== id) {
        throw new Error('READER_BOOTSTRAP_IDENTITY_MISMATCH');
      }
      const original = await ensureReaderOriginal(next, signal, ({ percent }) => update({ status: 'loading', percent }));
      signal.throwIfAborted();
      const book = await openOriginal(next, original.blob, signal);
      book.close();
      if (!await original.rememberOpening()) throw new Error('READER_OFFLINE_METADATA_FAILED');
      signal.throwIfAborted();
      local.current.set(id, next);
      update({ status: 'ready' });
    })().catch(() => update({ status: 'failed' })).finally(() => {
      if (downloads.current.get(id) === controller) downloads.current.delete(id);
    });
  }, [entries, bootstrap, openOriginal]);

  const preview = useCallback(async (id: string, page: number, signal: AbortSignal): Promise<VolumeOutline> => {
    await Promise.resolve();
    signal.throwIfAborted();
    try {
      const detail = await fetchResourceDetail(bootstrap.book.id, id, page, RESOURCE_DETAIL_LIST_PAGE_SIZE, signal);
      return { items: detail.units.flatMap((unit) => unit.unitType !== 'chapter' ? [] : [{
        id: unit.id, title: unit.title, key: unit.href && unit.navigationKey ? unit.navigationKey : undefined, depth: unit.level ?? 0
      }]), page: detail.page.page, pages: detail.page.totalPages };
    } catch (reason) {
      signal.throwIfAborted();
      const offline = local.current.get(id);
      if (!(reason instanceof TypeError) || offline?.source.kind !== 'reflowable') throw reason;
      const original = await ensureReaderOriginal(offline, signal);
      const book = await openOriginal(offline, original.blob, signal);
      try {
        const rows = flattenReadiumNavigationEntries(readiumNavigationEntries(book.publication));
        return {
          page, pages: Math.ceil(rows.length / RESOURCE_DETAIL_LIST_PAGE_SIZE),
          items: rows.slice((page - 1) * RESOURCE_DETAIL_LIST_PAGE_SIZE, page * RESOURCE_DETAIL_LIST_PAGE_SIZE)
            .map((row) => ({ id: row.id, key: row.href ? row.navigationKey : undefined, title: row.label, depth: row.level }))
        };
      } finally { book.close(); }
    }
  }, [bootstrap.book.id, openOriginal]);

  return multiple ? {
    current,
    entries: entries.map((row, index) => index === current ? { ...row, progress } : row),
    total: entries.reduce((sum, row, index) => sum + (index === current ? progress : row.resourceCompleted ? 100 : row.progress), 0) / entries.length,
    status: offlineReady ? { ...status, [bootstrap.resource.id]: { status: 'ready' } } : status,
    prepare, cancel, preview, open(id, chapter) { cancel(id); open(id, undefined, chapter); },
  } : undefined;
}
