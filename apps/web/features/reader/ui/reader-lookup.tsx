import { READER_PDF_TEXT } from '@shuku/reader-core';
import { BookOpen, Check, ChevronDown, ChevronLeft, ChevronRight, FileText, History, List, RotateCcw, Search, Square, Trash2, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { useI18n } from '@/i18n/provider';
import { ReaderSegmentedControl } from './reader-control-primitives';
import type { TextActions, TextTools } from '../v3/use-text-tools';

export const readerAction = 'inline-flex min-h-11 min-w-11 shrink-0 items-center justify-center gap-1.5 rounded-xl px-2 text-sm transition-colors hover:bg-current/5 disabled:opacity-40';
export const readerField = 'shuku-reader-control-border min-h-11 min-w-0 rounded-xl border bg-transparent px-3 py-2 text-base text-inherit placeholder:text-current/60 focus-visible:outline-current sm:text-sm';

export function LookupField({ value, update, label, focus, submit, trailing, library = false }: {
  value: string; update: (value: string) => void; label: string; focus?: boolean; submit?: () => void; trailing?: React.ReactNode; library?: boolean;
}) {
  const { t } = useI18n();
  const field = useRef<HTMLInputElement>(null);
  return <form className={library
    ? readerField + ' flex w-full shrink-0 items-center gap-2 !py-0 !pr-0 focus-within:ring-1 focus-within:ring-current'
    : 'reader-list-search w-full'}
    role="search" onSubmit={(event) => { event.preventDefault(); submit?.(); }}>
    <Search aria-hidden className={library ? "shrink-0 opacity-65" : "reader-list-icon"} size={17} />
    <input ref={field} data-reader-focus={focus || undefined} value={value} onChange={(event) => update(event.target.value)}
      type="text" inputMode="search" enterKeyHint="search" autoComplete="off" aria-label={label} placeholder={label}
      className="min-h-11 min-w-0 flex-1 bg-transparent text-inherit outline-none placeholder:text-current/60" />
    {value && <button type="button" className={readerAction} aria-label={t('清空搜索')} onClick={() => {
      update(''); field.current?.focus();
    }}><X size={16}/></button>}
    {trailing}
  </form>;
}

// Keep the original positions of adjacent hits, even when a chapter title is repeated.
export function ReaderChapterList<T extends { id: string; chapterKey?: string; chapter: string; anchor: { spine: number } }>({
  items, children
}: { items: T[]; children: (item: T, index: number) => React.ReactNode }) {
  const { t } = useI18n();
  const groups: { id: string; key: string; heading: string; start: number; rows: T[] }[] = [];
  items.forEach((item, index) => {
    const heading = item.chapter || t('第 {index} 节', { index: item.anchor.spine + 1 });
    const key = item.chapterKey ?? heading;
    const previous = groups.at(-1);
    if (previous?.key === key) previous.rows.push(item);
    else groups.push({ id: item.id, key, heading, start: index, rows: [item] });
  });
  return groups.map(({ id, heading, start, rows }) => <section key={id} className="mb-3">
    <h3 className="reader-list-meta mb-1.5 truncate px-1">{heading}</h3>
    <div className="reader-setting-group">{rows.map((item, index) => children(item, start + index))}</div>
  </section>);
}

export function SearchResults({ actions, tools, dark }: { actions: TextActions; tools: TextTools; dark: boolean }) {
  const { t, formatNumber } = useI18n();
  const { hits, query, phase, active, run, go, cancel } = actions;
  const { history, clearHistory } = tools.notebook;
  const pdf = 'hasPageText' in tools.reader ? tools.reader : null;
  const [limit, setLimit] = useState((active ?? 0) + 60);
  const list = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (active === null) { setLimit(60); list.current?.scrollTo(0, 0); return; }
    list.current?.querySelector('[aria-current]')?.scrollIntoView({ block: 'center' });
  }, [active, query]);
  return <section className="flex min-h-0 flex-1 flex-col gap-1 overflow-y-auto overscroll-contain p-4 text-sm sm:p-5" data-reader-search data-pwa-scroll="true">
    <LookupField focus value={query.keyword} label={t('搜索书中内容')}
      update={(keyword) => run({ ...query, keyword })} submit={() => {
        if (phase === 'complete' && hits.length) void go(active ?? 0);
        else run(query, true);
      }} />
    <div className="flex shrink-0 flex-wrap items-center gap-x-3">
      <ReaderSegmentedControl ariaLabel={t('搜索本书')} value={query.chapterOnly ? 'chapter' : 'book'} dark={dark}
        className="flex-[1_1_11rem]" options={[
          { value: 'book', icon: BookOpen, label: t('全书') },
          { value: 'chapter', icon: FileText, label: pdf ? t('本页') : t('本章') }
        ]} onChange={(scope) => run({ ...query, chapterOnly: scope === 'chapter' }, true)}/>
      <div className="flex flex-auto flex-wrap justify-around gap-x-2">
        {(['caseSensitive', 'exact'] as const).map((key) => <button type="button" key={key}
          className={'reader-setting-value inline-flex min-h-11 items-center gap-1.5 ' + (query[key] ? 'shuku-reader-accent-text' : 'opacity-75')}
          aria-pressed={query[key]} onClick={() => run({ ...query, [key]: !query[key] }, true)}>
          <span className="reader-list-check" aria-hidden>{query[key] && <Check size={13} strokeWidth={2.5}/>}</span>
          {key === 'caseSensitive' ? t('区分大小写') : t('精确匹配')}
        </button>)}
      </div>
    </div>
    {phase !== 'idle' && <div className="reader-setting-value flex min-h-7 shrink-0 items-center justify-between px-1">
      <span role="status" className="opacity-75">{phase === 'searching' ? t('搜索中，已找到 {count} 处', { count: formatNumber(hits.length) })
        : phase === 'failed' ? t('搜索中断，已保留找到的结果')
        : phase === 'cancelled' ? t('已停止，找到 {count} 处', { count: formatNumber(hits.length) })
        : pdf && hits.length >= READER_PDF_TEXT.maxHits ? t('已显示前 {count} 处，请缩小搜索范围', { count: formatNumber(hits.length) })
        : pdf?.searchHasText === false ? t('没有可搜索的文字，可手动识别页面')
        : !hits.length ? t('没有匹配的内容') : t('找到 {count} 处', { count: formatNumber(hits.length) })}</span>
      {phase !== 'complete' && <button type="button" className="reader-list-action"
        onClick={() => phase === 'searching' ? cancel() : run(query, true)}>
        {phase === 'searching' ? <Square aria-hidden/> : <RotateCcw aria-hidden/>}
        {phase === 'searching' ? t('停止搜索') : t('重新搜索')}</button>}
    </div>}
    <div ref={list} data-pwa-scroll="true" className="min-h-24 flex-1 overflow-y-auto overscroll-contain"
      onScroll={(event) => {
        const list = event.currentTarget;
        if (limit < hits.length && list.scrollHeight - list.scrollTop - list.clientHeight < 400) setLimit(limit + 60);
      }}>
      {phase === 'idle' && history.length > 0 && <>
        <div className="flex items-center justify-between">
          <span className="reader-list-meta px-1">{t('最近搜索')}</span>
          <button type="button" className="reader-list-action" onClick={() => void clearHistory()}>
            <Trash2 aria-hidden/>{t('清除记录')}
          </button>
        </div>
        <div className="reader-setting-group">
          {history.map((keyword) => <button key={keyword} type="button" className="reader-setting-row hover:bg-current/5"
            onClick={() => run({ ...query, keyword }, true)}>
            <History className="reader-list-icon" aria-hidden/><span className="truncate">{keyword}</span>
          </button>)}
        </div>
      </>}
      <ReaderChapterList items={hits.slice(0, limit)}>{(hit, index) => (
        <button key={hit.id} type="button" data-reader-result={index} aria-current={active === index ? 'location' : undefined}
          onClick={() => void go(index)} className={'reader-setting-row ' + (active === index ? 'shuku-reader-accent-selected' : 'hover:bg-current/5')}>
          <Search aria-hidden className="reader-list-icon mt-2 self-start"/>
          <span className="min-w-0 break-words py-1.5 leading-6">{hit.before}<mark className="rounded bg-amber-400/40 text-inherit">{hit.quote}</mark>{hit.after}</span>
        </button>
      )}</ReaderChapterList>
      {hits.length > limit && <button type="button" className="reader-list-action w-full" onClick={() => setLimit(limit + 60)}>
        <ChevronDown aria-hidden/>{t('更多结果')}
      </button>}
    </div>
  </section>;
}

export function MatchStepper({ actions, showList }: { actions: TextActions; showList: () => void }) {
  const { t, formatNumber } = useI18n();
  const { active, hits, go } = actions;
  if (active === null) return null;
  return <div className="shuku-reader-control-border flex items-center justify-center gap-1 border-b">
    <button type="button" className={readerAction} aria-label={t('上一个结果')} disabled={active === 0}
      onClick={() => void go(active - 1)}><ChevronLeft size={18}/></button>
    <button type="button" className={readerAction + ' !shrink tabular-nums'} aria-label={t('返回搜索结果')} onClick={showList}>
      <List size={15}/><span className="max-w-24 truncate">{actions.query.keyword}</span>
      <span>{formatNumber(active + 1)} / {formatNumber(hits.length)}</span>
    </button>
    <button type="button" className={readerAction} aria-label={t('下一个结果')} disabled={active + 1 >= hits.length}
      onClick={() => void go(active + 1)}><ChevronRight size={18}/></button>
  </div>;
}
