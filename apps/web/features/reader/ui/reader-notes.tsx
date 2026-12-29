import { ReaderConfirmation } from './reader-action-sheet';
import { useCallback, useEffect, useRef, useState } from 'react';
import Link from 'next/link';
import { BookOpen, CalendarDays, Tag, Check, ChevronDown, CloudDownload, Copy, FileDown, Highlighter, ListChecks, NotebookPen, Pencil, RefreshCw, Search, SlidersHorizontal, Trash2, X } from 'lucide-react';
import { ContextActionMenu, type ContextActionMenuItem } from '@/components/ui/context-action-menu';
import { useToast } from '@/components/ui/feedback';
import { useI18n } from '@/i18n/provider';
import { libraryNotes } from '../v3/browser-notebook';
import { groupLibraryNotes, type NoteGrouping, type MarkColor, type MarkStyle, markTint, noteMatches, type ReaderNote, type LibraryNote } from '../v3/notebook';
import { copyText, exportNotes } from '../v3/note-sharing';
import type { TextActions, TextTools } from '../v3/use-text-tools';
import { LookupField, ReaderChapterList, readerAction } from './reader-lookup';
import { MarkChoices, useMarkLabels } from './reader-note-editor';

function useNoteFilter(library = false) {
  const { t, formatNumber } = useI18n();
  const [keyword, setKeyword] = useState('');
  const [color, setColor] = useState<MarkColor | ''>('');
  const [style, setStyle] = useState<MarkStyle | ''>('');
  const [expanded, expand] = useState(false);
  const count = Number(!!color) + Number(!!style);
  const label = count ? t('筛选 · {count}', { count: formatNumber(count) }) : t('筛选');
  return {
    match: (note: Omit<ReaderNote, 'anchor'>) => noteMatches(note, keyword, color, style),
    search: <div className="shrink-0">
      <LookupField library={library} value={keyword} update={setKeyword} label={library ? t('搜索书名、书摘、批注或标签') : t('搜索书摘、批注和标签')}
        trailing={<button type="button" aria-label={label} title={label} aria-expanded={expanded} onClick={() => expand(!expanded)}
          className={readerAction + ' relative ' + (expanded || count ? 'shuku-reader-accent-text' : 'opacity-75')}>
          <span className="shuku-reader-control-border absolute left-0 h-5 border-l"/>
          <SlidersHorizontal size={18}/>
          {!!count && <span className="absolute right-1.5 top-1.5 size-1.5 rounded-full bg-current"/>}
        </button>}/>
      {expanded && <div className={library ? 'mx-auto max-w-sm' : 'reader-note-filters mx-auto max-w-sm'}>
        <MarkChoices filter value={{ color, style }} pickColor={setColor} pickStyle={setStyle}/>
      </div>}
    </div>
  };
}

type NoteStatus = { label: string; detail: string; retry?: () => void };
type ToolbarProps = {
  notes: (ReaderNote | LibraryNote)[];
  title: string;
  status?: NoteStatus;
} & ({ manage: () => void; mode?: never } | { mode: NoteGrouping; group: (mode: NoteGrouping) => void });

function NoteToolbar(props: ToolbarProps) {
  const { t, formatNumber } = useI18n();
  const { notes, title, status } = props;
  const [menu, setMenu] = useState<{ anchor: HTMLElement; group: boolean; x: number; y: number }>();
  const close = useCallback(() => setMenu(undefined), []);
  function showMenu(anchor: HTMLElement, group: boolean) {
    const { right, bottom } = anchor.getBoundingClientRect();
    setMenu({ anchor, group, x: right, y: bottom });
  }
  const modes = { timeline: t('按时间'), books: t('按图书'), topics: t('按标签') };
  const menuTitle = menu?.group ? t('浏览方式') : t('导出');
  return <div className="flex min-h-11 shrink-0 items-center">
    <div role="status" className={'mr-auto flex min-w-0 flex-wrap items-center gap-x-1 ' + (props.mode ? 'text-xs' : 'reader-setting-value')}>
      <span className="opacity-70">{t('{count} 条标注', { count: formatNumber(notes.length) })}</span>
      {status && <>
        <span className="opacity-70" title={status.detail}><span aria-hidden>· {status.label}</span><span className="sr-only">{status.detail}</span></span>
        {status.retry && <button type="button" className="reader-list-action" onClick={status.retry}><RefreshCw aria-hidden/>{t('重试')}</button>}
      </>}
    </div>
    {props.mode ? <button type="button" aria-haspopup="menu" aria-expanded={!!menu?.group} className={readerAction + ' opacity-75'}
      onClick={(e) => showMenu(e.currentTarget, true)}>{modes[props.mode]}<ChevronDown size={16}/></button> :
      <button type="button" disabled={!notes.length} className="reader-list-action shrink-0" onClick={props.manage}><ListChecks aria-hidden/>{t('管理')}</button>}
    <button type="button" aria-haspopup="menu" aria-expanded={menu?.group === false}
      disabled={!notes.length} className={props.mode ? readerAction + ' opacity-75' : 'reader-list-action shrink-0'} onClick={(e) => showMenu(e.currentTarget, false)}>
      {!props.mode && <FileDown aria-hidden/>}{t('导出')}{props.mode && <ChevronDown size={16}/>}
    </button>
    {menu && <ContextActionMenu<NoteGrouping | 'md' | 'txt'> title={menuTitle} ariaLabel={menuTitle}
      width="compact" horizontalAlign="end" position={menu} returnFocusTo={menu.anchor}
      items={menu.group ? [
        { action: 'timeline', label: modes.timeline, icon: CalendarDays },
        { action: 'books', label: modes.books, icon: BookOpen },
        { action: 'topics', label: modes.topics, icon: Tag }
      ] : [
        { action: 'md', label: t('导出 Markdown'), icon: FileDown },
        { action: 'txt', label: t('导出纯文本'), icon: FileDown }
      ]}
      onClose={close} onSelect={(key) => {
        close();
        menu.anchor.focus();
        if (key === 'md' || key === 'txt') exportNotes(notes, title, key === 'md');
        else if (props.mode) props.group(key);
      }}/>}
  </div>;
}

type RowActions = { quote: string; edit?: () => void; select?: () => void };
function useNoteMenu() {
  const { t } = useI18n();
  const toast = useToast();
  const [menu, setMenu] = useState<RowActions & { anchor: HTMLElement; x: number; y: number }>();
  const close = useCallback(() => setMenu(undefined), []);
  const timeout = useRef<number | undefined>(undefined);
  const consumed = useRef(false);
  const cancel = () => window.clearTimeout(timeout.current);
  useEffect(() => cancel, []);
  function bind(row: RowActions) {
    function show(anchor: HTMLElement, x: number, y: number) {
      cancel();
      consumed.current = true;
      setMenu({ ...row, anchor, x, y });
    }
    return {
      onPointerDown(event: React.PointerEvent<HTMLElement>) {
        cancel();
        consumed.current = false;
        if (!event.isPrimary || event.button !== 0) return;
        const { currentTarget, clientX, clientY } = event;
        timeout.current = window.setTimeout(() => show(currentTarget, clientX, clientY), 500);
      },
      onPointerCancel: cancel, onPointerLeave: cancel, onPointerUp: cancel,
      onContextMenu(event: React.MouseEvent<HTMLElement>) {
        event.preventDefault();
        show(event.currentTarget, event.clientX, event.clientY);
      },
      onKeyDown(event: React.KeyboardEvent<HTMLElement>) {
        if ((event.shiftKey && event.key === 'F10') || event.key === 'ContextMenu') {
          event.preventDefault();
          const rect = event.currentTarget.getBoundingClientRect();
          show(event.currentTarget, rect.left, rect.top);
        }
      },
      onClickCapture(event: React.MouseEvent) {
        if (consumed.current && event.detail) {
          event.preventDefault();
          event.stopPropagation();
          consumed.current = false;
        }
      }
    };
  }
  const items: ContextActionMenuItem<'edit' | 'go' | 'copy' | 'select'>[] = [];
  if (menu?.edit) items.push({ action: 'edit', label: t('编辑标注'), icon: Pencil });
  items.push({ action: 'go', label: t('查看原文'), icon: BookOpen }, { action: 'copy', label: t('复制书摘'), icon: Copy });
  if (menu?.select) items.push({ action: 'select', label: t('多选'), icon: ListChecks });
  return { bind, actions: menu && <ContextActionMenu position={menu} title={t('更多操作')} ariaLabel={t('更多操作')}
    width="compact" returnFocusTo={menu.anchor} items={items} onClose={close} onSelect={(action) => {
      close();
      menu.anchor.focus();
      if (action === 'edit') menu.edit?.();
      if (action === 'go') menu.anchor.click();
      if (action === 'select') menu.select?.();
      if (action === 'copy') void copyText(menu.quote).then(() => toast.success(t('已复制')), () => toast.error(t('操作未完成，请重试')));
    }}/> };
}

function Summary({ note, source, compact = false }: { note: Omit<ReaderNote, 'anchor'>; source?: string; compact?: boolean }) {
  const { formatDate } = useI18n();
  const labels = useMarkLabels();
  const stamp = new Date(note.updatedAt).toDateString() === new Date().toDateString()
    ? formatDate(note.updatedAt, { timeStyle: 'short' }) : formatDate(note.updatedAt, { dateStyle: 'medium', timeStyle: 'short' });
  return <span className="block min-w-0 flex-1 break-words border-l-[3px] pl-3" style={{ borderColor: markTint[note.color] }}>
    {source && <span className="mb-2 line-clamp-2 text-xs opacity-70">{source}</span>}
    <span className={'line-clamp-4 whitespace-pre-line leading-6 ' + (compact ? 'reader-list-title' : 'text-base')}>{note.quote}</span>
    {note.body && <span className={'line-clamp-3 whitespace-pre-wrap text-sm leading-6 ' + (compact ? 'mt-1 opacity-85' : 'mt-2 font-medium')}>{note.body}</span>}
    {note.tags.length > 0 && <span className={'mt-1 block leading-5 opacity-75 ' + (compact ? 'reader-setting-value shuku-reader-accent-text' : 'text-xs')}>
      {note.tags.map((tag) => '#' + tag).join('  ')}</span>}
    <span className={compact ? 'reader-list-meta mt-1 block' : 'mt-2 block truncate text-xs opacity-65'}>
      {labels[note.color]} · {labels[note.style]} · {stamp}
    </span>
  </span>;
}

type Props = { tools: TextTools; actions: TextActions };
function Conflicts({ tools: { notebook } }: Props) {
  const { t } = useI18n();
  return <>
    {notebook.conflicts.map(({ id, pending, remote }) =>
      <section key={id} className="shuku-reader-control-border my-2 space-y-1 rounded-xl border p-3 text-sm">
        <h3 className="font-semibold">{t('其他设备也改动了这条笔记')}</h3>
        {([pending, remote] as const).map((version, index) => <div key={index} className="py-1">
          <h4 className="mb-1 text-xs opacity-70">{index ? t('同步版本') : t('本机')}</h4>
          {version?.value ? <Summary note={{ ...version.value, id }} /> : t('已删除')}
        </div>)}
        <div className="reader-action-row">
          <button type="button" data-destructive={!pending?.value || undefined} onClick={() => void notebook.resolve(id, true)}>
            {pending?.value ? <><Copy/>{t('保留本机副本')}</> : <><Trash2/>{t('仍然删除')}</>}</button>
          <button type="button" onClick={() => void notebook.resolve(id, false)}><CloudDownload/>{t('采用同步版本')}</button>
        </div>
      </section>)}
  </>;
}

export function ReaderNotes(props: Props) {
  const { t, formatNumber } = useI18n();
  const { tools, actions } = props;
  const { notes, conflicts, localFailed, pending, syncFailed, retry } = tools.notebook;
  const status = syncFailed ? { label: t('未同步'), detail: t('同步未完成，本机笔记已保留'), retry }
    : pending ? { label: t('待同步'), detail: t('笔记已存到本机，等待同步') } : undefined;
  const { search, match } = useNoteFilter();
  const [selected, select] = useState<string[] | null>(null);
  const menu = useNoteMenu();
  const [confirm, setConfirm] = useState(false);
  const list = notes.filter(match);
  const chosen = list.filter((item) => selected?.includes(item.id));
  const finish = () => { select(null); setConfirm(false); };
  function toggle(id: string) {
    setConfirm(false);
    select((current) => current?.includes(id) ? current.filter((key) => key !== id) : [...current ?? [], id]);
  }
  return <section role="tabpanel" aria-label={t('标注')} data-pwa-scroll="true" className="mt-2 flex min-h-0 flex-1 flex-col overflow-y-auto overscroll-contain">
    {!selected && <>
      {search}
      {(!!notes.length || !!status) && <NoteToolbar notes={list} title={tools.title} status={status} manage={() => select([])}/>}
      {menu.actions}
    </>}
    {selected && <div className="flex shrink-0 items-center justify-between text-sm">
      <button type="button" className="reader-list-action" onClick={() => { setConfirm(false); select(chosen.length === list.length ? [] : list.map((item) => item.id)); }}>
        {chosen.length === list.length ? <X aria-hidden/> : <ListChecks aria-hidden/>}
        {chosen.length === list.length ? t('取消全选') : t('全选')}</button>
      <span aria-live="polite" className="reader-list-meta">{t('已选 {count} 条', { count: formatNumber(chosen.length) })}</span>
      <button type="button" className="reader-list-action" onClick={finish}><Check aria-hidden/>{t('完成')}</button>
    </div>}
    <div data-pwa-scroll="true" className="min-h-28 flex-1 overflow-y-auto overscroll-contain">
      {localFailed && <div role="status" className="flex items-center justify-between gap-2 text-xs">
        {t('未能保存，请检查本机可用空间')}
        <button type="button" className="reader-list-action" onClick={retry}><RefreshCw aria-hidden/>{t('重试')}</button>
      </div>}
      <Conflicts {...props}/>
      {!list.length && <div className="mx-auto flex min-h-32 flex-col items-center justify-center gap-2 py-4 text-center text-sm opacity-70">
        <Highlighter size={22}/>{notes.length ? t('没有匹配的标注') : t('选中正文，就能划线或写笔记')}
      </div>}
      <ReaderChapterList items={list}>{(note) => {
        const changed = note.anchor.edition !== tools.reader.marks.edition;
        const missing = changed || actions.missingPdfTarget(note);
        const Icon = note.body ? NotebookPen : Highlighter;
        return <div key={note.id} data-reader-note className="reader-setting-row reader-list-row flex-col">
          <button type="button" aria-keyshortcuts={selected ? undefined : 'Shift+F10'} {...(!selected && menu.bind({ quote: note.quote, edit: () => actions.openEditor(note), select: () => select([note.id]) }))}
            className="flex w-full select-none items-start gap-2.5 px-3.5 py-3 text-left hover:bg-current/5 aria-pressed:bg-[color-mix(in_srgb,var(--shuku-reader-accent)_8%,transparent)] [-webkit-touch-callout:none]"
            aria-pressed={selected ? selected.includes(note.id) : undefined}
            onClick={() => selected ? toggle(note.id) : missing ? actions.openEditor(note) : void actions.preview(note, true)}>
            {selected ? <span className="reader-list-check mt-1" aria-hidden>
              {selected.includes(note.id) && <Check size={13} strokeWidth={2.5}/>}</span> : <Icon aria-hidden className="reader-list-icon mt-0.5"/>}
            <Summary note={note} compact/>
          </button>
          {missing && <div className="reader-setting-value flex w-full items-center justify-between gap-2 px-3">
            <span>{changed ? t('原书版本已变，已保留书摘') : t('找不到原文，书摘仍保留在笔记里')}</span>
            <button type="button" className="reader-list-action" onClick={() => actions.find(note.quote)}><Search aria-hidden/>{t('查找原文')}</button>
          </div>}
        </div>;
      }}</ReaderChapterList>
    </div>
    {selected && <div className="shuku-reader-control-border reader-action-row shrink-0 border-t pt-2">
      {confirm && <ReaderConfirmation title={t('删除选中标注')} parent={t('笔记')} label={t('确认删除')}
        message={t('删除选中的 {count} 条标注？', { count: chosen.length })} close={() => setConfirm(false)}
        confirm={() => {
          setConfirm(false);
          void tools.notebook.remove(chosen.map((item) => item.id)).then((saved) => { if (saved) finish(); });
        }}/>}
        <button type="button" disabled={!chosen.length} aria-label={t('导出 Markdown')}
          onClick={() => exportNotes(chosen, tools.title, true)}><FileDown/>Markdown</button>
        <button type="button" disabled={!chosen.length} aria-label={t('导出纯文本')}
          onClick={() => exportNotes(chosen, tools.title, false)}><FileDown/>TXT</button>
        <button type="button" disabled={!chosen.length || conflicts.some((item) => selected.includes(item.id))}
          aria-label={t('删除选中标注')} data-destructive onClick={() => setConfirm(true)}><Trash2/>{t('删除')}</button>
    </div>}
  </section>;
}

export function LibraryNotes({ scope }: { scope: string }) {
  const { t, formatDate, formatNumber } = useI18n();
  const { search, match } = useNoteFilter(true);
  const [mode, setMode] = useState<NoteGrouping>('timeline');
  const menu = useNoteMenu();
  const [result, setResult] = useState<{ notes: LibraryNote[]; offline: boolean }>();
  const [failed, setFailed] = useState(false);
  const [refresh, reload] = useState(0);
  useEffect(() => {
    const lifetime = new AbortController();
    const retry = () => reload((n) => n + 1);
    window.addEventListener('online', retry, { signal: lifetime.signal });
    window.addEventListener('shuku:private-data-clearing', () => { lifetime.abort(); setResult(undefined); }, { signal: lifetime.signal });
    void libraryNotes(scope, lifetime.signal).then((data) => {
      if (!lifetime.signal.aborted) { setResult(data); setFailed(false); }
    }).catch(() => { if (!lifetime.signal.aborted) setFailed(true); });
    return () => lifetime.abort();
  }, [scope, refresh]);
  const notes = result?.notes.filter(match) ?? [];
  const groups = groupLibraryNotes(notes, mode, (date) => formatDate(date));
  const retry = () => reload((n) => n + 1);
  return <section className="mt-2 flex min-h-0 flex-1 flex-col">
    {search}
    {result && <NoteToolbar notes={notes} title={t('阅读笔记')} mode={mode} group={setMode}
      status={result.offline && !failed ? { label: t('仅本机'), detail: t('当前仅显示本机笔记'), retry } : undefined}/>}
    {menu.actions}
    {failed && <div className="flex items-center justify-between text-xs">
      {t('笔记加载失败')}
      <button type="button" className={readerAction} onClick={retry}>{t('重试')}</button>
    </div>}
    <div key={mode} data-pwa-scroll="true" className="min-h-0 flex-1 overflow-y-auto overscroll-contain">
      {!failed && !notes.length && <p role="status" className="py-6 text-center text-sm opacity-70">{!result ? t('正在读取笔记…') : result.notes.length ? t('没有匹配的标注') : t('选中正文，就能划线或写笔记')}</p>}
      {groups.map((group) => <section key={mode + group.key}>
        <h2 className="mt-2 flex items-center gap-2 text-sm font-semibold">
          <span className="truncate">{mode !== 'topics' ? group.title : group.title ? '#' + group.title : t('未加标签')}</span>
          {groups.length > 1 && <span className="ml-auto text-xs font-normal tabular-nums opacity-65">{formatNumber(group.notes.length)}</span>}
        </h2>
        {group.notes.map((note) => {
          const source = mode === 'books' ? note.chapter : [note.title, note.chapter].filter(Boolean).join(' · ');
          const body = <Summary note={note} source={source}/>;
          const className = 'shuku-reader-control-border block w-full select-none border-b py-4 text-left hover:bg-current/5 [-webkit-touch-callout:none]';
          const gestures = { ...menu.bind({ quote: note.quote }), 'aria-keyshortcuts': 'Shift+F10' };
          return <Link key={note.resourceId + '/' + note.id} {...gestures} className={className} prefetch={false}
            href={'/reader/' + encodeURIComponent(note.resourceId) + '?note=' + encodeURIComponent(note.id)}>{body}</Link>;
        })}
      </section>)}
    </div>
  </section>;
}
