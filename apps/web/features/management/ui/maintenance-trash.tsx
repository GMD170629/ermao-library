'use client';

import { ArchiveRestore, ArrowUpRight } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { Button } from '@/components/ui/button';
import type { LibraryAdminTrashedBook } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { fetchTrash, maintenancePageSize } from '../api/admin-maintenance';
import { catalogHref, commonFilters } from '../model/admin-catalog';
import { actionLink, PagedPanel, QueryState, subtle } from './admin-controls';
import { checkStyle } from './admin-dialog';
import { CatalogToolbar, metadata } from './catalog-controls';
import { TrashConfirmation } from './trash-confirmation';
import { useAdminQuery } from './use-admin-query';

function TrashRows({ items, total, onChanged }: {
  items: LibraryAdminTrashedBook[]; total: number; onChanged: (count: number) => void;
}) {
  const { t, formatDateTime, formatNumber } = useI18n();
  const [selection, setSelection] = useState<Set<string>>(new Set());
  const [restore, setRestore] = useState<LibraryAdminTrashedBook[] | null>(null);
  const selected = items.filter((book) => selection.has(book.id));
  const all = selected.length > 0 && selected.length === items.length;
  return <>
    <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#EEEAE4] bg-[#F9F7F4] px-3 py-2.5 sm:px-5">
      <label className="flex min-h-10 items-center gap-3 text-sm">
        <input type="checkbox" className={checkStyle} checked={all}
          ref={(node) => { if (node) node.indeterminate = !all && selected.length > 0; }}
          onChange={() => setSelection(new Set(all ? [] : items.map(({ id }) => id)))} />
        {t('全选本页')}<span className={metadata}>{t('共 {count} 本', { count: formatNumber(total) })}</span>
      </label>
      <Button icon={ArchiveRestore} disabled={!selected.length} onClick={() => setRestore(selected)}>
        {selected.length ? t('恢复已选 {count} 本', { count: formatNumber(selected.length) }) : t('恢复已选')}
      </Button>
    </div>
    <ul className="divide-y divide-[#F0ECE7]">
      {items.map((book) => <li key={book.id} className="flex min-w-0 items-center gap-3 px-3 py-3 sm:px-5">
        <label className="flex min-w-0 flex-1 items-center gap-3">
          <input type="checkbox" className={checkStyle + ' shrink-0'} checked={selection.has(book.id)}
            onChange={() => setSelection((current) => {
              const next = new Set(current);
              if (next.has(book.id)) next.delete(book.id);
              else next.add(book.id);
              return next;
            })} />
          <span className="min-w-0">
            <span className="block break-words text-[15px] font-semibold" data-i18n-skip>{book.title || t('未命名图书')}</span>
            <span className={metadata + ' block break-words'} data-i18n-skip>{[book.author, book.libraryName].filter(Boolean).join(' · ')}</span>
            <span className={metadata}>{t('更新于 {time}', { time: formatDateTime(book.updatedAt, { dateStyle: 'medium', timeStyle: 'short' }) })}</span>
          </span>
        </label>
        <button type="button" className={actionLink + ' min-h-11 shrink-0'} onClick={() => setRestore([book])}>
          <ArchiveRestore size={15} />{t('恢复')}
        </button>
      </li>)}
    </ul>
    {restore && <TrashConfirmation restore books={restore} close={() => setRestore(null)}
      done={() => { setRestore(null); setSelection(new Set()); onChanged(restore.length); }} />}
  </>;
}

export function TrashPanel() {
  const { t } = useI18n();
  const router = useRouter();
  const { libraryId, p, search } = commonFilters(useSearchParams());
  const query = useAdminQuery(useCallback((signal: AbortSignal) => fetchTrash(libraryId, search, p, signal), [libraryId, search, p]));
  const { data } = query;
  const href = (page: number) => catalogHref('trash', { search, libraryId, p: page });
  return <>
    <CatalogToolbar search={search} label="搜索书名或作者" libraryId={libraryId} loading={data === undefined} refresh={query.refresh}
      onChange={(values) => router.push(catalogHref('trash', { search, libraryId, ...values }), { scroll: false })} />
    <div className="flex flex-wrap items-center justify-between gap-x-5 gap-y-1">
      <p className={subtle + ' max-w-2xl'}>{t('仅收录通过“移入回收站”隐藏的图书。删除书库或原文件后，无法通过这里恢复。')}</p>
      <Link className={actionLink + ' min-h-10'} href={catalogHref('table', { libraryId })}>{t('前往图书表格')}<ArrowUpRight size={15} /></Link>
    </div>
    {!data ? <QueryState failed={data === null} retry={query.refresh} message="读取回收站失败" /> :
      <PagedPanel pageSize={maintenancePageSize} page={p} href={href} total={data.total}
        empty={search || libraryId ? '没有符合条件的图书' : '回收站是空的'}>
        <TrashRows items={data.items} total={data.total} onChanged={(changed) => {
          if (p > 1 && data.items.length === changed) router.replace(href(p - 1), { scroll: false });
          else query.refresh();
        }} />
      </PagedPanel>}
  </>;
}
