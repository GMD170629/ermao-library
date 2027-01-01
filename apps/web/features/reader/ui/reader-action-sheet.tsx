'use client';

import { Check, ChevronLeft, X } from 'lucide-react';
import { useId, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { useI18n } from '@/i18n/provider';

type ReaderActionSheetProps = {
  kind: 'bindings' | 'devices' | 'auto' | 'search' | 'note' | 'quote' | 'image' | 'footnote' | 'voice' | 'font' | 'theme' | 'rename' | 'password' | 'confirm' | 'preferences' | 'paper' | 'comic' | 'ocr' | 'lookup';
  comicMode?: string;
  title: string;
  parent?: string;
  backLabel?: string;
  iconOnlyBack?: boolean;
  close: () => void;
  closeLabel?: string;
  action?: ReactNode;
  children: ReactNode;
};

function ParentPageLabel({ page }: { page: string }) {
  const { t } = useI18n();
  const label = useRef<HTMLSpanElement>(null);
  const [compact, setCompact] = useState(false);
  useLayoutEffect(() => {
    const node = label.current!;
    const measure = () => setCompact(node.scrollWidth > node.clientWidth);
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(node);
    return () => observer.disconnect();
  }, [page]);

  // Keep measuring the full label even while the shorter one is visible.
  return <span className="grid min-w-0 text-start" aria-hidden>
    <span ref={label} className="col-start-1 row-start-1 truncate" style={{ visibility: compact ? 'hidden' : 'visible' }}>{page}</span>
    {compact && <span className="col-start-1 row-start-1">{t('返回')}</span>}
  </span>;
}

// Each native dialog owns one top-layer entry and restores focus to its opener.
export function ReaderActionSheet({ kind, comicMode, title, parent, backLabel, iconOnlyBack, close, closeLabel, action, children }: ReaderActionSheetProps) {
  const { t } = useI18n();
  const heading = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const drag = useRef<number | null>(null);
  useLayoutEffect(() => {
    const sheet = dialog.current;
    if (!sheet) return;
    sheet.showModal();
    sheet.querySelector<HTMLElement>('[data-reader-focus]')?.focus({ preventScroll: true });
    return () => sheet.close();
  }, []);
  return <dialog ref={dialog} data-reader-control="true" data-reader-detail={kind} data-comic-tools={comicMode}
    aria-labelledby={heading}
    className="reader-action-sheet shuku-reader-control-border pointer-events-auto fixed overflow-hidden border text-inherit open:flex open:flex-col"
    onCancel={(event) => { event.stopPropagation(); event.preventDefault(); close(); }}
    onClick={(event) => {
      event.stopPropagation();
      if (event.target !== event.currentTarget) return;
      const rect = event.currentTarget.getBoundingClientRect();
      if (event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom) close();
    }}>
    <header className="shuku-reader-control-border shrink-0 border-b px-3 pb-2 pt-1 sm:py-3">
      <div aria-hidden="true" className="flex h-5 touch-none items-center justify-center sm:hidden"
        onPointerDown={(e) => { drag.current = e.clientY; e.currentTarget.setPointerCapture(e.pointerId); }}
        onPointerCancel={() => { drag.current = null; }}
        onPointerUp={(e) => { if (drag.current !== null && e.clientY - drag.current > 40) close(); drag.current = null; }}>
        <span className="h-1 w-9 rounded-full bg-current opacity-25"/>
      </div>
      <div className="grid grid-cols-[minmax(4rem,1fr)_auto_minmax(4rem,1fr)] items-center gap-x-2">
        {parent ? <button type="button" className={iconOnlyBack ? 'grid size-11 place-items-center justify-self-start rounded-full hover:bg-current/5'
          : 'shuku-reader-accent-text flex min-h-11 min-w-11 max-w-full items-center gap-0.5 justify-self-start rounded-xl px-1.5 text-sm hover:bg-current/5'}
          aria-label={backLabel ?? t('返回{page}', { page: parent })}
          onClick={close}><ChevronLeft className="shrink-0" size={18}/>{!iconOnlyBack && <ParentPageLabel page={parent}/>}</button> : <span/>}
        <h2 id={heading} className="min-w-0 text-balance break-words text-center text-base font-semibold">{title}</h2>
        <div className="flex justify-self-end">
          {action}
          <button type="button" aria-label={closeLabel ?? t('关闭')} onClick={close} className="grid size-11 place-items-center rounded-full hover:bg-current/5"><X size={19}/></button>
        </div>
      </div>
    </header>
    {children}
  </dialog>;
}

export function ReaderConfirmation({ title, message, parent, label, close, confirm }: {
  title: string; message: string; parent: string; label: string; close: () => void; confirm: () => void;
}) {
  const { t } = useI18n();
  return <ReaderActionSheet kind="confirm" title={title} parent={parent} close={close}>
    <div className="space-y-4 overflow-auto overscroll-contain p-4 text-sm sm:p-5" data-pwa-scroll="true">
      <p className="break-words leading-relaxed">{message}</p>
      <div className="reader-action-row">
        <button type="button" data-reader-focus onClick={close}><X/>{t('取消')}</button>
        <button type="button" data-destructive onClick={confirm}><Check/>{label}</button>
      </div>
    </div>
  </ReaderActionSheet>;
}
