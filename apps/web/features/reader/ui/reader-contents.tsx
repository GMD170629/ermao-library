'use client';

import { ReaderOutline, type ReaderCommand } from '@shuku/reader-core';
import { Bookmark, Highlighter, Check, ChevronDown, ChevronRight, ChevronsDownUp, ChevronsUpDown, LocateFixed, BookOpen, FileText, Folder, Library } from 'lucide-react';
import { useEffectEvent, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { Select } from '@/components/ui/select';
import { visualTokens } from '@/generated/visual-tokens';
import { LookupField } from './reader-lookup';
import { useI18n } from '@/i18n/provider';
import { ReaderVolumeList } from './reader-volumes';
import type { ReaderBookmark } from '../v3/bookmarks';
import type { ReaderNote } from '../v3/notebook';
import type { ReaderResourceNavigation } from '../reader-shell';
import type { ReaderJourneyControls } from '../v3/use-reader-journey';
import type { PublicationNavigationRole } from '../v3/original-publication/local-publication';

const rowHeight = visualTokens.components.readerControls.settingRowHeight;
const iconButton = 'inline-flex size-11 shrink-0 items-center justify-center rounded-full hover:bg-current/5 disabled:opacity-40';
type Section = 'toc' | 'volumes' | PublicationNavigationRole;
type Row = { id: string; title: string; depth: number; navigable: boolean; href?: string; bookmarks?: number; notes?: number };

function OutlineRows({ rows, outline, filtered, folded, query, active, locate, visited, toggle, open }: {
  rows: Row[]; outline: ReaderOutline; filtered: number[]; folded: ReadonlySet<string>; query: string;
  active: number; locate: number; visited: ReadonlySet<string>; toggle: (id: string) => void; open: (row: Row) => void;
}) {
  const { t } = useI18n();
  const list = useRef<HTMLDivElement>(null);
  const [viewport, setViewport] = useState({ top: 0, height: 360 });
  const [focus, setFocus] = useState<number | null>(null);
  const activeRow = useEffectEvent(() => filtered.indexOf(active));
  const center = useRef<number | null>(null);
  const stopCentering = () => { center.current = null; };
  const measure = (element: HTMLDivElement) => {
    if (center.current !== null) {
      element.scrollTop = Math.max(0, (center.current + 0.5) * rowHeight - element.clientHeight / 2);
    }
    setViewport({ top: element.scrollTop, height: element.clientHeight });
  };
  useLayoutEffect(() => {
    const element = list.current;
    if (!element) return;
    // Opening the mobile sheet changes its height over several frames.
    // Follow its actual viewport until the reader takes over scrolling.
    const observer = new ResizeObserver(() => measure(element));
    observer.observe(element);
    measure(element);
    return () => observer.disconnect();
  }, []);
  // Center on entry and on explicit requests only. Page events never pull a browsing thumb away.
  useLayoutEffect(() => {
    const element = list.current;
    if (!element) return;
    const targetIndex = activeRow();
    center.current = !query && targetIndex >= 0 ? targetIndex : null;
    if (center.current === null) element.scrollTop = 0;
    measure(element);
  }, [locate, query, outline]);
  useLayoutEffect(() => {
    if (focus === null) return;
    list.current?.querySelector<HTMLButtonElement>('[data-row="' + focus + '"]')?.focus({ preventScroll: true });
    setFocus(null);
  }, [focus]);
  const first = Math.max(0, Math.floor(viewport.top / rowHeight) - 5);
  const last = Math.min(filtered.length, Math.ceil((viewport.top + viewport.height) / rowHeight) + 5);
  function keyboard(event: KeyboardEvent<HTMLDivElement>, index: number) {
    const next = event.key === 'ArrowDown' ? index + 1 : event.key === 'ArrowUp' ? index - 1
      : event.key === 'Home' ? 0 : event.key === 'End' ? filtered.length - 1 : null;
    const element = list.current;
    if (next === null || !element || next < 0 || next >= filtered.length) return;
    event.preventDefault();
    if (next * rowHeight < element.scrollTop) element.scrollTop = next * rowHeight;
    else if ((next + 1) * rowHeight > element.scrollTop + element.clientHeight) {
      element.scrollTop = (next + 1) * rowHeight - element.clientHeight;
    }
    setViewport({ top: element.scrollTop, height: element.clientHeight });
    setFocus(next);
  }
  return <div ref={list} className="min-h-0 flex-1 overflow-y-auto overscroll-contain rounded-[.9rem]" data-reader-contents-list="true" data-pwa-scroll="true"
    onPointerDownCapture={stopCentering} onWheelCapture={stopCentering} onKeyDownCapture={stopCentering}
    onScroll={(e) => setViewport({ top: e.currentTarget.scrollTop, height: e.currentTarget.clientHeight })}>
    {!filtered.length && <div role="status" className="py-6 text-center text-sm opacity-70">
      {query ? t('没有找到匹配的条目') : t('暂无可跳转章节')}
    </div>}
    <div className="reader-setting-group" role="list" style={{ height: filtered.length * rowHeight, paddingTop: first * rowHeight }}>
      {filtered.slice(first, last).map((index, n) => {
        const row = rows[index]!;
        const current = index === active;
        const isGroup = outline.branches.has(row.id);
        const collapsed = folded.has(row.id);
        const Icon = current ? BookOpen : isGroup ? Folder : FileText;
        const visitedRow = !current && visited.has(row.id);
        return <div role="listitem" aria-posinset={first + n + 1} aria-setsize={filtered.length} key={row.id}
          className={'reader-setting-row reader-list-row ' + (current ? 'shuku-reader-accent-selected' : 'hover:bg-current/5')}
          onKeyDown={(event) => keyboard(event, first + n)}
          style={{ height: rowHeight, paddingInlineStart: query ? 0 : 'min(' + row.depth * 14 + 'px, 30%)' }}>
          <button type="button" data-row={first + n} data-reader-navigation-level={row.depth}
            className={'flex h-full min-w-0 flex-1 items-center gap-2.5 px-3.5 text-left ' + (current || isGroup ? 'font-medium' : '')}
            title={row.title} aria-current={current ? 'location' : undefined}
            disabled={!row.navigable && !isGroup} onClick={() => row.navigable ? open(row) : toggle(row.id)}>
            <Icon aria-hidden className="reader-list-icon"/>
            <span className="line-clamp-2 min-w-0 flex-1 break-words">{row.title}</span>
            {!!row.bookmarks && <span className="reader-list-meta flex shrink-0 items-center gap-0.5" aria-label={t('{count} 个书签', { count: row.bookmarks })}><Bookmark size={13}/>{row.bookmarks}</span>}
            {!!row.notes && <span className="reader-list-meta flex shrink-0 items-center gap-0.5" aria-label={t('{count} 条标注', { count: row.notes })}><Highlighter size={13}/>{row.notes}</span>}
            {visitedRow && <span className="reader-list-meta flex shrink-0 items-center gap-0.5"><Check size={15} /><span className="max-[400px]:sr-only">{t('读过')}</span></span>}
          </button>
          {!query && isGroup && <button type="button" aria-expanded={!collapsed} aria-label={collapsed ? t('展开 {title}', { title: row.title }) : t('折叠 {title}', { title: row.title })}
            className={iconButton} onClick={() => toggle(row.id)}>{collapsed ? <ChevronRight size={15}/> : <ChevronDown size={15}/>}</button>}
        </div>;
      })}
    </div>
  </div>;
}

export function ReaderContents({ navigation, journey, activeId, close, bookmarks, notes }: {
  bookmarks?: ReaderBookmark[]; notes?: ReaderNote[];
  navigation: ReaderResourceNavigation; journey: ReaderJourneyControls; activeId?: string;
  close: (immersive: boolean) => void;
}) {
  const { t, formatNumber } = useI18n();
  const [selected, setSection] = useState<Section>('toc');
  const [query, setQuery] = useState('');
  const [locate, setLocate] = useState(0);
  const [folded, setFolded] = useState<Set<string>>(() => new Set());
  const { directory } = journey;
  const titles: Record<Section, string> = {
    toc: t('章节'), volumes: t('全部卷册'), pageList: t('纸书页码'), loi: t('插图'),
    lot: t('表格'), loa: t('音频'), lov: t('视频')
  };
  const sections = (Object.keys(titles) as Section[]).filter((key) => key === 'volumes' ? Boolean(navigation.volumes)
    : key === 'toc' ? navigation.pages.length > 0 : directory[key]?.length);
  const section = sections.includes(selected) ? selected : sections[0] ?? 'toc';
  const rows = useMemo<Row[]>(() => {
    if (section === 'toc') {
      const byKey = new Map<string, number>();
      const byTitle = new Map<string, number>();
      for (const bookmark of bookmarks ?? []) {
        const key = bookmark.position.presentation.chapter?.navigationKey;
        if (key) byKey.set(key, (byKey.get(key) ?? 0) + 1);
      }
      for (const note of notes ?? []) byTitle.set(note.chapter, (byTitle.get(note.chapter) ?? 0) + 1);
      return navigation.pages.map((item) => ({
        id: item.navigationKey ?? String(item.index), title: item.title, depth: item.level ?? 0,
        navigable: Boolean(item.href), href: item.href, bookmarks: byKey.get(item.navigationKey ?? ''), notes: byTitle.get(item.title)
      }));
    }
    if (section === 'volumes') return [];
    return (directory[section] ?? []).map((item, index) => ({ ...item, id: section + index, depth: 0, navigable: true }));
  }, [directory, navigation.pages, section, bookmarks, notes]);
  const outline = useMemo(() => new ReaderOutline(rows), [rows]);
  const active = rows.findIndex((row) => row.id === activeId);
  const filtered = useMemo(() => outline.visible(query, folded), [query, outline, folded]);
  function align(index: number) {
    const visible = new Set(folded);
    outline.ancestors(index).forEach((id) => visible.delete(id));
    if (index !== active) visible.delete(rows[index]!.id);
    setFolded(visible);
    setQuery('');
    setLocate((value) => value + 1);
  }
  async function open(row: Row) {
    if (!row.href) return;
    const command: ReaderCommand = { type: 'go-to-href', href: row.href };
    const distance = active >= 0 ? Math.abs(rows.indexOf(row) - active) : 1;
    const skipChapters = section === 'toc' && distance > 1;
    const kind = section === 'pageList' || skipChapters ? 'seek' : section === 'toc' && distance ? 'chapter' : 'jump';
    if (await journey.move(kind, command)) {
      const visit = journey.getSnapshot();
      close(Boolean(visit.origin || visit.quickReturn));
    }
  }
  const searchTitle = section === 'toc' ? t('搜索章节名或章号') : t('搜索{section}', { section: titles[section] });
  const expanded = !!outline.branches.size && folded.size >= outline.branches.size;
  return <div className="mt-2 flex min-h-0 flex-1 flex-col">
    <div className="mb-2 flex shrink-0 flex-wrap items-center gap-x-1 gap-y-1">
      {sections.length > 1 && <Select<Section> tone="reader" ariaLabel={t('导航类型')} value={section}
        className="max-w-[42%] shrink-0" triggerClassName="px-3"
        options={sections.map((key) => ({ value: key, label: titles[key], translate: false }))}
        onChange={(next) => {
          setSection(next); setQuery(''); setFolded(new Set());
        }} />}
      {section === 'volumes' && navigation.volumes && <span className="min-w-0 flex-1 truncate text-sm">{navigation.volumes.entries[navigation.volumes.current]?.title}</span>}
      {rows.length > 0 && section !== 'volumes' && <div className="min-w-0 flex-[1_1_11rem]">
        <LookupField label={searchTitle} value={query} update={setQuery}
          submit={() => { if (query && filtered.length === 1) void open(rows[filtered[0]!]!); }}/>
      </div>}
      {section !== 'volumes' && navigation.volumes && !query &&
        <button type="button" className={iconButton} aria-label={t('卷册')} title={t('卷册')} onClick={() => setSection('volumes')}>
          <Library aria-hidden className="reader-list-icon"/>
        </button>}
      {section !== 'volumes' && !query && outline.branches.size > 0 && <button type="button" className={iconButton} aria-label={expanded ? t('展开全部') : t('折叠全部')}
            title={expanded ? t('展开全部') : t('折叠全部')} onClick={() => setFolded(expanded ? new Set() : new Set(outline.branches))}>
            {expanded ? <ChevronsUpDown className="reader-list-icon"/> : <ChevronsDownUp className="reader-list-icon"/>}
          </button>}
      {section !== 'volumes' && active >= 0 && <button type="button" className={iconButton} aria-label={t('当前章')} title={t('当前章')} onClick={() => align(active)}>
        <LocateFixed className="reader-list-icon"/>
      </button>}
    </div>
    {section === 'volumes' && navigation.volumes
      ? <ReaderVolumeList volumes={navigation.volumes} showCurrent={() => setSection('toc')} />
      : <>
      {query && <span role="status" className="reader-list-meta mb-2 px-1">{t('{count} 项结果', { count: formatNumber(filtered.length) })}</span>}
      <OutlineRows rows={rows} outline={outline} filtered={filtered} query={query} active={active} visited={journey.visited}
        locate={locate} folded={folded} toggle={(id) => {
          if (query) { align(rows.findIndex((item) => item.id === id)); return; }
          const next = new Set(folded);
          if (next.has(id)) next.delete(id); else next.add(id);
          setFolded(next);
        }} open={open} />
      </>}
  </div>;
}
