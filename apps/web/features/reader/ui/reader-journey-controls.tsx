'use client';

import { ChevronDown, ChevronLeft, ChevronRight, ChevronUp, Expand, Minimize2 } from 'lucide-react';
import { ReaderActionSheet } from './reader-action-sheet';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useI18n } from '@/i18n/provider';
import type { ReaderJourneyControls } from '../v3/use-reader-journey';
import { isAllowedReadiumExternalHref } from '../v3/adapters/readium-navigation';

const action = 'inline-flex min-h-11 min-w-11 shrink-0 items-center justify-center gap-1 rounded-xl px-1.5 text-sm hover:bg-current/5 disabled:opacity-35';
const surface = 'shuku-reader-control-border rounded-2xl border bg-[var(--shuku-reading-paper)] p-1 shadow-lg';

export function VisitBar({ journey, visible, prev, next, locate, results }: {
  journey: ReaderJourneyControls; visible: boolean; prev: () => void; next: () => void; locate: () => void; results?: ReactNode
}) {
  const { t, formatNumber } = useI18n();
  const { origin, recovery, pending, excerpt } = journey.state;
  const [minimized, setMinimized] = useState(false);
  const expand = useRef<HTMLButtonElement>(null);
  const minimize = useRef<HTMLButtonElement>(null);
  useEffect(() => { if (!origin || recovery) setMinimized(false); }, [origin, recovery]);
  if (!origin || pending && !recovery) return null;
  if (minimized && !recovery) return <button ref={expand} data-reader-control="true" type="button"
    className="pointer-events-auto absolute inset-x-0 z-30 mx-auto flex min-h-11 w-fit items-center px-2 text-xs"
    style={{ bottom: visible ? 'calc(var(--shuku-safe-area-bottom) + clamp(6rem, 18vh, 10.25rem))' : 'var(--shuku-safe-area-bottom)' }}
    aria-label={t('展开查阅工具栏')} onClick={(event) => {
      event.stopPropagation();
      setMinimized(false);
      if (event.detail === 0) requestAnimationFrame(() => minimize.current?.focus());
    }}>
    <span className={surface + ' flex items-center gap-1 px-3 shadow-sm'}>{t('查阅中')}<ChevronUp size={14}/></span>
  </button>;
  return <aside data-reader-control="true" aria-label={t('临时查阅')} onClick={(event) => event.stopPropagation()}
    className={surface + ' pointer-events-auto absolute inset-x-2 z-30 mx-auto w-fit max-w-[95vw]'}
    style={{ bottom: visible ? 'calc(var(--shuku-safe-area-bottom) + clamp(6rem, 18vh, 10.25rem))' : 'calc(var(--shuku-safe-area-bottom) + 0.75rem)' }}>
    {!recovery && results}
    {recovery && <div className="max-w-md px-3 py-2 text-sm" role="status">
      <p className="font-semibold">{t('无法恢复原位置，已保留原进度')}</p>
      <p className="line-clamp-2 opacity-75">
        {[origin.presentation.chapter?.title, formatNumber(origin.presentation.displayPercent, { maximumFractionDigits: 1 }) + '%', excerpt].filter(Boolean).join(' · ')}
      </p>
    </div>}
    <div className="flex items-center justify-center gap-0.5">
      {!recovery && !results && <button className={action} disabled={pending} type="button" aria-label={t('查阅上一页')} onClick={prev}><ChevronLeft size={18} /></button>}
      {recovery ? <button type="button" className={action + ' !shrink px-1 text-balance'} disabled={pending} onClick={locate}>{t('手动定位')}</button>
        : <button className={action + ' !shrink px-1 text-balance'} disabled={pending} type="button" onClick={() => void journey.move('return')}>{t('返回原位置')}</button>}
      <button className={action + ' !shrink px-1 text-balance'} disabled={pending} type="button" onClick={journey.commit}>{t('从这里继续读')}</button>
      {!recovery && !results && <button className={action} disabled={pending} type="button" aria-label={t('查阅下一页')} onClick={next}><ChevronRight size={18} /></button>}
      {!recovery && <button ref={minimize} className={action} type="button" aria-label={t('收起查阅工具栏')} title={t('收起查阅工具栏')}
        onClick={(event) => {
          setMinimized(true);
          if (event.detail === 0) requestAnimationFrame(() => expand.current?.focus());
        }}><ChevronDown size={17} /></button>}
    </div>
  </aside>;
}

export function ReaderFootnoteSheet({ journey }: { journey: ReaderJourneyControls }) {
  const { t } = useI18n();
  const scroll = useRef<HTMLDivElement>(null);
  const [expanded, setExpanded] = useState(false);
  const [long, setLong] = useState(false);
  const note = journey.footnote;
  useEffect(() => {
    const body = scroll.current;
    if (!note || !body) return;
    body.scrollTop = 0;
    setLong(body.scrollHeight > body.clientHeight);
  }, [note]);
  if (!note) return null;
  const consult = (href: string) => { void journey.move('consult', { type: 'go-to-href', href }); };
  return <ReaderActionSheet kind="footnote" title={t('脚注')} close={journey.closeNote} closeLabel={t('关闭脚注')}
    action={(long || expanded) && <button className={action} type="button" onClick={() => setExpanded(!expanded)}
      aria-label={expanded ? t('收起脚注') : t('展开脚注')}>{expanded ? <Minimize2 size={17}/> : <Expand size={17}/>}</button>}>
    <div ref={scroll} tabIndex={0} data-pwa-scroll="true"
      className={'overflow-y-auto overscroll-contain whitespace-pre-line break-words p-4 text-base leading-relaxed ' + (expanded ? 'max-h-[68dvh]' : 'max-h-[30dvh]')}>
      {note.content.map(({ text, href }, index) => !href ? text : isAllowedReadiumExternalHref(href)
        ? <a key={index} href={href} target="_blank" rel="noopener noreferrer" className="shuku-reader-accent-text underline">{text}</a>
        : <button key={index} type="button" className="shuku-reader-accent-text inline text-left underline" onClick={() => consult(href)}>{text}</button>)}
    </div>
    <div className="shuku-reader-control-border flex justify-end border-t">
      <button type="button" className={action + ' shuku-reader-accent-text'} onClick={() => {
        if (note.inReadingOrder) consult(note.href);
        else { setExpanded(true); void journey.openNote(note.href, true); }
      }}>{t('查看脚注原文')}<ChevronRight size={15} /></button>
    </div>
  </ReaderActionSheet>;
}
