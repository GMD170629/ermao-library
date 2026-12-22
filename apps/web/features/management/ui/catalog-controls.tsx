'use client';

import { ArrowUpDown, RefreshCw, Search, X } from 'lucide-react';
import { useState, type ReactNode } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { LibraryPicker, QueryState } from './admin-controls';

export const selectionBar = 'sticky bottom-3 z-20 mx-auto flex w-fit max-w-full flex-wrap items-center justify-center gap-2 rounded-2xl bg-[#302D29] py-2 pl-4 pr-2 text-sm text-white shadow-xl sm:gap-4';
export const iconButton = 'inline-flex size-10 shrink-0 items-center justify-center rounded-xl text-[#706A64] hover:bg-[#F2EEE9] hover:text-[#BC3D21] focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)] disabled:cursor-not-allowed disabled:opacity-50';
export const metadata = 'text-xs leading-5 text-[#706A64]';

export function CatalogState({ query }: { query: { data: unknown; refresh: () => void } }) {
  return <QueryState failed={query.data === null} retry={query.refresh} message="读取图书管理数据失败" />;
}

export function SearchField({ value, label, onSubmit }: { value: string; label: string; onSubmit: (value: string) => void }) {
  const { t } = useI18n();
  const [draft, setDraft] = useState(value);
  return (
    <form role="search" className="col-span-full flex h-11 min-w-0 items-center rounded-xl border border-[var(--visual-color-app-divider-strong)] bg-white focus-within:border-[var(--visual-color-app-focus-ring)] sm:flex-[1_1_15rem]"
      onSubmit={(event) => { event.preventDefault(); onSubmit(draft.trim()); }}>
      <input
        aria-label={t(label)} placeholder={t(label)} maxLength={256} value={draft} onChange={(event) => setDraft(event.target.value)}
        className="h-full min-w-0 flex-1 bg-transparent pl-3.5 text-base outline-none placeholder:text-[#938D86] sm:text-sm"
      />
      {(draft || value) && <button className={iconButton} type="button" aria-label={t('清空搜索')}
        onClick={() => { setDraft(''); onSubmit(''); }}><X size={16} /></button>}
      <button className={cn(iconButton, 'mr-0.5')} type="submit" aria-label={t('搜索')}><Search size={18} /></button>
    </form>
  );
}

export function CatalogToolbar({ search, label, libraryId, onChange, refresh, loading, children, singleBook, compactFilters }: {
  search: string; label: string; libraryId: string; singleBook?: boolean; compactFilters?: boolean; children?: ReactNode;
  onChange: (values: { libraryId?: string; search?: string }) => void;
  refresh: () => void; loading: boolean;
}) {
  const { t } = useI18n();
  return (
    <div className={cn('grid items-center gap-2.5 sm:flex sm:flex-wrap',
      singleBook ? 'grid-cols-[minmax(0,1fr)_auto] [&>form]:col-span-1' : 'grid-cols-[minmax(0,1fr)_auto_auto]',
      compactFilters && 'max-[375px]:grid-cols-[minmax(0,1fr)_4.625rem_2.75rem] max-[375px]:[&>form]:col-span-2')}>
      <SearchField key={search} label={label} value={search} onSubmit={(value) => onChange({ search: value })} />
      {!singleBook && <div className="min-w-0 sm:flex-[0_1_auto]">
        <LibraryPicker value={libraryId} onChange={(value) => onChange({ libraryId: value })} />
      </div>}
      {children}
      <Button icon={RefreshCw} variant="secondary" aria-label={t('刷新')} title={t('刷新')}
        className={cn('ml-auto w-11 !px-0', compactFilters && 'max-[375px]:col-start-3 max-[375px]:row-start-1')}
        onClick={refresh} loading={loading} />
    </div>
  );
}

export function SortIndicator() {
  return <ArrowUpDown size={13} className="shrink-0 text-[#938D86]" aria-hidden="true" />;
}
