'use client';

import { ArrowRight, ChevronDown, Columns2, CornerRightUp, X } from 'lucide-react';
import Link from 'next/link';
import { useEffect, useState } from 'react';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { libraryBatchActions, LibraryBatchDialog, type LibraryBatchAction } from '../../library/public';
import { comparisonHref } from '../model/admin-catalog';
import { actionLink, panel, subtle } from './admin-controls';
import { iconButton, metadata } from './catalog-controls';
import { TrashSelected } from './trash-confirmation';
import type { BookSelection } from './catalog-panel';

export function SelectedActions({ selection, bulkHref, onApplied }: { selection: BookSelection; bulkHref: string; onApplied: () => void }) {
  const { t, formatNumber } = useI18n();
  const { selected, clear } = selection;
  if (!selected.size) return null;
  return (
    <aside aria-label={t('已选图书')} className="sticky bottom-3 z-20 mx-auto flex w-fit max-w-full flex-wrap items-center justify-center gap-2 rounded-2xl bg-[#302D29] py-2 pl-4 pr-2 text-sm text-white shadow-xl sm:gap-4">
      <span aria-live="polite">{selected.size === 1 ? t('已选 1 本') : t('已选 {value0} 本', { value0: formatNumber(selected.size) })}</span>
      {selected.size >= 2 && selected.size <= 4 &&
        <Link prefetch={false} href={comparisonHref(selected)} className="inline-flex min-h-10 items-center gap-1.5 hover:underline">
          <Columns2 size={15} className="hidden sm:block" />{t('对比版本')}
        </Link>}
      <TrashSelected className="inline-flex min-h-10 items-center gap-1 hover:underline" selection={selection} onApplied={onApplied} />
      <Link prefetch={false} href={bulkHref} className="inline-flex min-h-10 items-center gap-1 rounded-xl bg-[var(--visual-color-app-action-accent)] px-3 font-medium hover:bg-[var(--visual-color-app-brand-hover)]">
        {t('批量编辑')}<ArrowRight size={15} />
      </Link>
      <button className={cn(iconButton, '!text-white hover:!bg-white/10')} onClick={clear} aria-label={t('清空选择')} title={t('清空选择')}>
        <X size={18} />
      </button>
    </aside>
  );
}

export function BulkShortcut({ count }: { count: number }) {
  const { t, formatNumber } = useI18n();
  const [visible, setVisible] = useState(false);
  useEffect(() => {
    const target = document.getElementById('batch-options');
    if (!target) return;
    const observer = new IntersectionObserver(([entry]) => {
      setVisible(!entry.isIntersecting && entry.boundingClientRect.bottom <= 0);
    });
    observer.observe(target);
    return () => observer.disconnect();
  }, []);

  if (!visible) return null;
  return (
    <div className="sticky bottom-3 z-10 mx-auto w-fit rounded-2xl bg-[#302D29] px-4 py-3 text-white shadow-lg">
      <a href="#batch-options" className={cn(metadata, 'inline-flex items-center gap-2 !text-white')}>
        {t('处理已选的 {count} 本图书', { count: formatNumber(count) })}<CornerRightUp size={16} />
      </a>
    </div>
  );
}

export function BulkPanel({ selection, onApplied }: { selection: BookSelection; onApplied: () => void }) {
  const { selected, clear, remove } = selection;
  const { t, formatNumber } = useI18n();
  const [action, setAction] = useState<LibraryBatchAction | null>(null);
  return (
    <section className={panel + ' p-3.5 sm:p-5'} id="batch-options" tabIndex={-1}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="text-lg font-semibold" aria-live="polite">
          {!selected.size ? t('选择要处理的图书') : selected.size === 1 ? t('已选 1 本') : t('已选 {value0} 本', { value0: formatNumber(selected.size) })}
        </h2>
        {selected.size > 0 && <div className="flex flex-wrap items-center gap-4">
          <TrashSelected selection={selection} onApplied={onApplied} className={actionLink + ' min-h-10'} />
          <button className={actionLink} onClick={clear}>{t('清空选择')}</button>
        </div>}
      </div>
      {selected.size === 0 ? (
        <p className={subtle + ' mt-1'}>{t('在下方勾选图书，可跨页选择，最多 500 本。')}</p>
      ) : (
        <details className="group mt-2">
          <summary className="flex min-h-9 cursor-pointer list-none items-center gap-1.5 text-sm text-[#706A64] [&::-webkit-details-marker]:hidden">
            <ChevronDown className="shrink-0 group-open:rotate-180" size={15} />
            {t('核对已选清单，包含其他页和筛选范围内的图书')}
          </summary>
          <ul className="mt-2 grid max-h-52 overflow-y-auto rounded-xl bg-[#FAF8F5] p-2 sm:grid-cols-2">
            {Array.from(selected.values(), (book) => (
              <li key={book.id} className="flex min-w-0 items-center gap-2 px-2 py-1">
                <div className="min-w-0 flex-1" data-i18n-skip>
                  <div className="truncate text-sm font-medium">{book.title}</div>
                  <div className={metadata + ' truncate'}>{[book.author, book.libraryName].filter(Boolean).join(' · ')}</div>
                </div>
                <button className={iconButton} onClick={() => remove(book.id)} aria-label={t('取消选择《{title}》', { title: book.title })}>
                  <X size={15} />
                </button>
              </li>
            ))}
          </ul>
        </details>
      )}
      <div className="mt-3 grid grid-cols-2 gap-2.5 lg:grid-cols-3">
        {libraryBatchActions.map(({ value, label, shortLabel, icon: Icon, description }) => (
          <button key={value} type="button" aria-label={t(label)} disabled={!selected.size} onClick={() => setAction(value)}
            className={cn('flex items-start gap-2.5 rounded-2xl border border-[#EBE6DF] p-3 text-left max-[360px]:flex-col max-[360px]:gap-1.5 transition enabled:hover:border-[#EEAF9F] enabled:hover:bg-[#FFF9F6] disabled:cursor-not-allowed disabled:bg-[#FCFBF9] disabled:text-[#706A64] sm:p-4',
              value === 'delete' && 'text-red-700')}>
            <Icon size={18} className={cn('mt-0.5 shrink-0', value !== 'delete' && 'text-[#C44325]')} />
            <span className="min-w-0">
              <span className="hidden text-sm font-semibold sm:block">{t(label)}</span>
              <span className="block text-sm font-semibold sm:hidden">{t(shortLabel)}</span>
              <span className={metadata + ' mt-0.5 hidden sm:block'}>{t(description)}</span>
            </span>
          </button>
        ))}
      </div>
      {action && <LibraryBatchDialog action={action} selectedIds={Array.from(selected.keys())} canManageSystem
        onActionChange={setAction} onClose={() => setAction(null)}
        onApplied={() => { setAction(null); clear(); onApplied(); }} />}
    </section>
  );
}
