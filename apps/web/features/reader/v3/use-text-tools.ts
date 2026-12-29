import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReaderPositionReport } from '@shuku/reader-core';
import { useI18n } from '@/i18n/provider';
import type { PdfReaderAdapter } from './adapters/pdf-adapter';
import { createId } from '../../../lib/reader/v5-storage';
import type { ReadiumWebReaderAdapter } from './adapters/readium-adapter';
import type { QuoteImage } from './note-sharing';
import type { Annotation, ReaderNote, TextAnchor, TextExcerpt } from './notebook';
import type { SearchHit, SearchOptions, SelectionExcerpt } from './text-search';
import type { ReaderJourneyControls } from './use-reader-journey';
import type { ReaderNotebook } from './use-reader-notebook';

export const readerQuickActionMillis = 2_000;

export type TextTools = {
  reader: ReadiumWebReaderAdapter | PdfReaderAdapter;
  visitPdf?: (position: ReaderPositionReport, search: 'first' | 'step' | undefined) => Promise<boolean>;
  speakSelection?: (selection: TextAnchor) => void;
  notebook: ReaderNotebook;
  title: string;
  author: string | null;
  requestedNote?: string | null;
};
export type NoteDraft = { id?: string; value: Annotation; writing: boolean };
type SearchState = 'idle' | 'searching' | 'cancelled' | 'complete' | 'failed';

export function useTextTools(
  tools: TextTools | undefined, journey: ReaderJourneyControls | undefined, searching: boolean,
  showSearch: () => void, dismiss: () => void
) {
  const { t } = useI18n();
  const [selection, select] = useState<SelectionExcerpt | null>(null);
  const [picture, setPicture] = useState<QuoteImage | null>(null);
  const [lookup, setLookup] = useState<string | null>(null);
  const [draft, edit] = useState<NoteDraft | null>(null);
  const [notice, tell] = useState<{ message: string; noteId?: string } | null>(null);
  const [query, setQuery] = useState<SearchOptions>({ keyword: '', caseSensitive: false, chapterOnly: false, exact: false });
  const [hits, setHits] = useState<SearchHit[]>([]);
  const [active, setActive] = useState<number | null>(null);
  const [phase, setPhase] = useState<SearchState>('idle');
  const adapter = tools?.reader;
  const job = useRef<AbortController | null>(null);
  const timer = useRef<number | undefined>(undefined);
  const requested = useRef<string | null>(null);
  const callbacks = useRef({ showSearch, tools, journey, dismiss });
  callbacks.current = { showSearch, tools, journey, dismiss };

  const openEditor = useCallback((note: ReaderNote) => {
    const { id, ...value } = note;
    edit({ id, value, writing: false });
    tell(null);
  }, []);

  useEffect(() => {
    if (!adapter) return;
    adapter.onSelection = select;
    adapter.marks.onActivate = (id) => {
      const note = callbacks.current.tools?.notebook.notes.find((row) => row.id === id);
      if (note && !window.getSelection()?.toString()) openEditor(note);
    };
    const find = () => {
      adapter.clearSelection();
      callbacks.current.showSearch();
    };
    adapter.onFind = find;
    if ('hasPageText' in adapter) {
      adapter.onTextUnavailable = () => tell({ message: t('本页没有可选文字，可手动识别页面') });
      adapter.onTextLimit = () => tell({ message: t('请在同一页内选择较短的文字') });
    }
    const keys = (e: KeyboardEvent) => {
      if (!e.defaultPrevented && (e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f' &&
        !document.querySelector('dialog[open]') && !(e.target instanceof HTMLTextAreaElement)) {
        e.preventDefault();
        find();
      }
    };
    window.addEventListener('keydown', keys);
    return () => {
      adapter.onFind = undefined;
      adapter.onSelection = undefined;
      if ('hasPageText' in adapter) {
        adapter.onTextUnavailable = undefined;
        adapter.onTextLimit = undefined;
      }
      adapter.marks.onActivate = undefined;
      window.removeEventListener('keydown', keys);
      job.current?.abort();
      window.clearTimeout(timer.current);
    };
  }, [adapter, openEditor, t]);

  useEffect(() => {
    if (!notice) return;
    const timer = window.setTimeout(() => tell(null), notice.noteId ? readerQuickActionMillis : 3300);
    return () => window.clearTimeout(timer);
  }, [notice]);

  const notes = tools?.notebook.notes;
  useEffect(() => { if (adapter && notes) adapter.marks.showNotes(notes); }, [adapter, notes]);

  const missingPdfTarget = useCallback(({ anchor, quote }: TextExcerpt) =>
    Boolean(adapter && 'hasPageText' in adapter && !adapter.marks.target(anchor, quote)), [adapter]);
  const preview = useCallback(async (excerpt: TextExcerpt, focus: boolean, stepping = false) => {
    if (!adapter) return false;
    const { anchor } = excerpt;
    const position = !missingPdfTarget(excerpt) && adapter.positionForAnchor(anchor);
    const { journey, tools } = callbacks.current;
    if (journey?.getSnapshot().pending) return false;
    const moved = position && await (tools?.visitPdf
      ? tools.visitPdf(position, focus ? undefined : stepping ? 'step' : 'first')
      : journey?.move('consult', { type: 'go-to-position', position }));
    if (!moved) {
      tell({ message: t('找不到原文，书摘仍保留在笔记里') });
      return false;
    }
    if (focus) {
      setActive(null);
      adapter.focusAnchor(anchor);
    }
    callbacks.current.dismiss();
    return true;
  }, [adapter, t, missingPdfTarget]);

  const request = tools?.requestedNote;
  const retrieved = tools?.notebook.retrieved;
  useEffect(() => {
    if (!request || requested.current === request) return;
    const note = notes?.find((item) => item.id === request);
    if (!note && !retrieved) return;
    requested.current = request;
    if (!note) { tell({ message: t('未找到这条笔记，请在联网后重试') }); return; }
    void preview(note, true).then((moved) => { if (!moved) openEditor(note); });
  }, [retrieved, request, notes, preview, t, openEditor]);

  const cancel = useCallback(() => {
    job.current?.abort();
    window.clearTimeout(timer.current);
    job.current = null;
    setPhase((state) => state === 'searching' ? 'cancelled' : state);
  }, []);

  const run = useCallback((options: SearchOptions, immediate = false) => {
    cancel();
    setQuery(options);
    setActive(null);
    setHits([]);
    if (!adapter || !options.keyword.trim()) { setPhase('idle'); return; }
    if (immediate) void callbacks.current.tools?.notebook.remember(options.keyword.trim());
    const controller = new AbortController();
    job.current = controller;
    setPhase('searching');
    const runQuery = async () => {
      try {
        for await (const batch of adapter.search(options, controller.signal)) {
          if (controller.signal.aborted) return;
          setHits((items) => items.concat(batch));
        }
        if (!controller.signal.aborted) setPhase('complete');
      } catch (error) {
        if (!controller.signal.aborted) {
          console.warn('Reader search interrupted', error);
          setPhase('failed');
        }
      }
    };
    if (immediate) void runQuery();
    else timer.current = window.setTimeout(() => void runQuery(), 270);
  }, [adapter, cancel]);

  const origin = journey?.state.origin;
  useEffect(() => {
    if (!origin) setActive(null);
  }, [origin]);
  useEffect(() => {
    if (!searching && active === null) cancel();
  }, [searching, active, cancel]);
  useEffect(() => {
    adapter?.marks.showHits(searching || active !== null ? hits : [], active === null ? undefined : hits[active]);
  }, [adapter, hits, searching, active]);

  async function go(index: number) {
    const hit = hits[index];
    if (hit && await preview(hit, false, active !== null)) {
      edit(null);
      setActive(index);
      void tools?.notebook.remember(query.keyword.trim());
    }
  }

  async function create(excerpt: TextExcerpt, writing: boolean) {
    const { quote, chapter, anchor } = excerpt;
    const now = Date.now();
    const value: Annotation = { quote, chapter, anchor, body: '', tags: [], color: 'yellow', style: 'highlight', createdAt: now, updatedAt: now };
    if (writing) edit({ value, writing });
    else {
      const id = createId('note');
      if (!await tools?.notebook.save(id, value)) { tell({ message: t('未能保存，请检查本机可用空间') }); return; }
      tell({ message: t('已划线'), noteId: id });
    }
    adapter?.clearSelection();
  }
  return {
    selection, picture, setPicture, lookup, setLookup, draft, edit, openEditor, notice, tell, create, preview, missingPdfTarget,
    query, run, phase, cancel, hits, active, go, endMatch: () => setActive(null),
    find: (keyword: string) => {
      adapter?.clearSelection();
      run({ ...query, keyword, chapterOnly: false }, true);
      showSearch();
    }
  };
}

export type TextActions = ReturnType<typeof useTextTools>;
