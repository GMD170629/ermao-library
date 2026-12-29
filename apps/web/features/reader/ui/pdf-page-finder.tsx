'use client';

import { Grid3X3, ListTree } from 'lucide-react';
import { useEffect, useLayoutEffect, useRef, useState, type ReactNode, type RefObject } from 'react';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { ReaderSegmentedControl } from './reader-control-primitives';
import { ReaderPageJump } from './reader-page-jump';

export type PdfThumbnailRenderer = (page: number, signal: AbortSignal) => Promise<HTMLCanvasElement>;

export function PdfThumbnail({ page, render, scrub = false }: {
  page: number; render: PdfThumbnailRenderer; scrub?: boolean;
}) {
  const { t } = useI18n();
  const slot = useRef<HTMLSpanElement>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    const target = slot.current;
    if (!target) return;
    const controller = new AbortController();
    const { signal } = controller;
    let image: HTMLCanvasElement | undefined;
    const paint = async () => {
      try {
        const canvas = await render(page, signal);
        if (signal.aborted) {
          canvas.width = canvas.height = 0;
          return;
        }
        image = canvas;
        canvas.className = 'max-h-full max-w-full object-contain shadow-sm';
        target.replaceChildren(canvas);
      } catch {
        if (!signal.aborted) setFailed(true);
      }
    };
    // The thumb can cross hundreds of pages per second on a long book.
    const timer = window.setTimeout(() => { void paint(); }, scrub ? 75 : 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
      if (image) {
        image.remove();
        image.width = image.height = 0;
      }
    };
  }, [page, render, scrub]);

  return <span aria-hidden="true" className="pointer-events-none absolute inset-0 flex items-center justify-center p-1" ref={slot}>
    {failed && <span className="text-xs opacity-70">{t('暂无预览')}</span>}
  </span>;
}

export type PdfPageFinderProps = {
  total: number; current: number; render: PdfThumbnailRenderer; thumbnailVersion: string;
  expand: () => void;
  jump: (page: number) => Promise<boolean>; close: () => void;
};
const rowHeight = 144;

/** Only mount the visible thumbnail rows and their immediate neighbors. The directory
 * owns the scrollbar, including the page field and the book's other resources. */
function PdfPageGrid({ current, total, render, jump, close, thumbnailVersion, header }: PdfPageFinderProps & {
  header: RefObject<HTMLDivElement | null>;
}) {
  const { t, formatNumber } = useI18n();
  const grid = useRef<HTMLDivElement>(null);
  const [layout, setLayout] = useState({ columns: 3, first: 0, end: 0 });
  const [pending, setPending] = useState(false);
  const [failed, setFailed] = useState(false);
  const focus = useRef<number | null>(null);
  const inset = useRef(0);
  const { first, end, columns } = layout;

  useLayoutEffect(() => {
    const element = grid.current;
    const scroll = element?.closest<HTMLElement>('[data-pwa-scroll]');
    const toolbar = header.current;
    if (!element || !scroll || !toolbar) return;
    const padding = scroll.style.scrollPaddingTop;
    let count = 0;
    const update = () => {
      const hidden = scroll.getBoundingClientRect().top - element.getBoundingClientRect().top;
      const first = Math.max(0, Math.floor((hidden + inset.current) / rowHeight) - 1) * count;
      const end = Math.min(total, Math.max(0, Math.ceil((scroll.clientHeight + hidden) / rowHeight) + 1) * count);
      setLayout(previous => previous.columns === count && previous.first === first && previous.end === end
        ? previous : { columns: count, first, end });
    };
    const resize = () => {
      const columns = Math.max(2, Math.min(6, Math.floor(element.clientWidth / 100)));
      const occupied = getComputedStyle(toolbar).position === 'sticky' ? toolbar.offsetHeight : 0;
      if (count !== columns || inset.current !== occupied) {
        count = columns;
        inset.current = occupied;
        scroll.style.scrollPaddingTop = occupied + 'px';
        element.style.height = Math.ceil(total / count) * rowHeight + 'px';
        // The sheet can still be expanding. Its pinned jump controls cover part
        // of the scrollport even if the first row intersects the sheet.
        const top = Math.floor((current - 1) / count) * rowHeight
          + element.getBoundingClientRect().top - scroll.getBoundingClientRect().top;
        if (top + rowHeight > scroll.clientHeight || top < occupied) {
          scroll.scrollTop += top - occupied - Math.max(0, (scroll.clientHeight - occupied - rowHeight) / 2);
        }
      }
      update();
    };
    const observer = new ResizeObserver(resize);
    observer.observe(element);
    observer.observe(toolbar);
    observer.observe(scroll);
    scroll.addEventListener('scroll', update, { passive: true });
    resize();
    return () => {
      observer.disconnect();
      scroll.removeEventListener('scroll', update);
      scroll.style.scrollPaddingTop = padding;
    };
  }, [current, total, header]);

  useLayoutEffect(() => {
    if (focus.current === null) return;
    const button = grid.current?.querySelector<HTMLButtonElement>('[data-pdf-thumbnail="' + focus.current + '"]');
    if (button) {
      focus.current = null;
      button.focus();
    }
  }, [layout]);

  return <>
    {failed && <p role="status" className="mb-2 text-sm">{t('无法打开这一页，请重试。')}</p>}
    <div ref={grid} className="relative mt-2" role="group" aria-label={t('缩略图')}>
      <div className="absolute inset-x-0 grid gap-x-2"
        style={{ top: Math.floor(first / columns) * rowHeight, gridTemplateColumns: 'repeat(' + columns + ',minmax(0,1fr))' }}>
        {Array.from({ length: Math.max(0, end - first) }, (_, i) => {
          const page = first + i + 1;
          return <button type="button" key={page} data-pdf-thumbnail={page}
            className={cn('relative mb-2 flex min-w-0 flex-col items-center overflow-hidden rounded-xl border p-1 text-sm tabular-nums',
              current === page ? 'shuku-reader-accent-selected border-current' : 'shuku-reader-control-border hover:bg-current/5')}
            style={{ height: rowHeight - 8 }} aria-current={current === page ? 'page' : undefined}
            aria-label={t('跳转到第 {value0} 页', { value0: formatNumber(page) })} disabled={pending}
            onKeyDown={event => {
              const keys: Partial<Record<string, number>> = { ArrowDown: page + columns, ArrowUp: page - columns,
                ArrowLeft: page - 1, ArrowRight: page + 1, Home: 1, End: total };
              const target = keys[event.key];
              if (target === undefined) return;
              event.preventDefault();
              event.stopPropagation();
              if (target < 1 || target > total) return;
              const mounted = grid.current?.querySelector<HTMLButtonElement>('[data-pdf-thumbnail="' + target + '"]');
              if (mounted) {
                mounted.focus({ preventScroll: true });
                mounted.scrollIntoView({ block: 'nearest' });
                return;
              }
              const scroll = grid.current?.closest<HTMLElement>('[data-pwa-scroll]');
              if (!scroll || !grid.current) return;
              focus.current = target;
              scroll.scrollTop += grid.current.getBoundingClientRect().top - scroll.getBoundingClientRect().top
                + Math.floor((target - 1) / columns) * rowHeight - inset.current;
            }}
            onClick={async () => {
              if (page === current) return close();
              setPending(true);
              const accepted = await jump(page);
              if (!grid.current) return;
              setPending(false);
              if (accepted) close();
              else setFailed(true);
            }}>
            <span className="relative w-full flex-1"><PdfThumbnail key={thumbnailVersion} page={page} render={render}/></span>
            <span>{formatNumber(page)}</span>
          </button>;
        })}
      </div>
    </div>
  </>;
}

export function PdfPageFinder({ dark, chapters, ...props }: PdfPageFinderProps & { dark: boolean; chapters?: ReactNode }) {
  const { t } = useI18n();
  const [section, setSection] = useState<'outline' | 'grid'>('outline');
  const grid = !chapters || section === 'grid';
  const header = useRef<HTMLDivElement>(null);
  return <>
    <div ref={header} className="sticky top-0 z-10 bg-[var(--shuku-reader-surface)] pb-1 [@media(max-height:440px)]:static">
      <ReaderPageJump current={props.current} total={props.total} jump={props.jump} close={props.close} compact/>
      {chapters && <ReaderSegmentedControl dark={dark} ariaLabel={t('目录')} value={section}
        options={[{ value: 'outline', icon: ListTree, label: t('章节') }, { value: 'grid', icon: Grid3X3, label: t('缩略图') }]}
        onChange={next => {
          if (next === 'grid') props.expand();
          setSection(next);
        }} className="w-full"/>}
    </div>
    {grid ? <PdfPageGrid {...props} header={header}/> : chapters}
  </>;
}
