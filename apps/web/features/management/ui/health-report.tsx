'use client';

import { ArrowUpRight, FileWarning, Pencil } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { cn } from '@/components/ui/cn';
import type { LibraryAdminHealthBook } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { BookMetadataEditor, fetchBook } from '../../books/public';
import { fetchReport } from '../api/admin-health';
import { bookHref, catalogHref, filesHref } from '../model/admin-catalog';
import { healthPageSize, issueLabels, reportFilters, type ReportTab } from '../model/admin-health';
import { overviewHref } from '../model/admin-overview';
import { actionLink, Empty, Pager, panel, QueryState, subtle } from './admin-controls';
import { CatalogToolbar, metadata } from './catalog-controls';
import { useAdminQuery } from './use-admin-query';

function CorrectBook({ id, close, saved }: { id: string; close: () => void; saved: () => void }) {
  const { t } = useI18n();
  const query = useAdminQuery(useCallback((signal) => fetchBook(id, signal), [id]));
  if (query.data?.id === id) {
    return <BookMetadataEditor book={query.data} open onSaved={saved} onClose={close} />;
  }
  return (
    <div className="flex flex-wrap items-center gap-2">
      <div className="flex-1">
        <QueryState failed={query.data !== undefined} message="读取图书信息失败" retry={query.refresh} />
      </div>
      <button onClick={close} className={actionLink + ' min-h-11'}>{t('取消')}</button>
    </div>
  );
}

function ReportList({ items, editable, saved }: { items: LibraryAdminHealthBook[]; editable: boolean; saved: () => void }) {
  const [editing, setEditing] = useState<string>();
  return <ul className="divide-y divide-[#EFEAE5]">
    {items.map((book) => <ReportRow key={book.id} book={book} editable={editable}
      onEdit={() => setEditing(book.id)} editing={editing === book.id} close={() => setEditing(undefined)} saved={saved} />)}
  </ul>;
}

function ReportRow({ book, editable, editing, close, saved, onEdit }: {
  book: LibraryAdminHealthBook; editable: boolean; editing: boolean; onEdit: () => void; close: () => void; saved: () => void;
}) {
  const { t } = useI18n();

  return <li className="space-y-2 px-4 py-3.5 sm:px-5">
    <div className="grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-3 gap-y-2 lg:grid-cols-[minmax(0,0.9fr)_minmax(0,1.1fr)_auto] lg:gap-5">
      <div className="min-w-0">
        <Link className="break-all font-medium hover:text-[#BC3D21] hover:underline" data-i18n-skip
          prefetch={false} href={bookHref(book.id)}>{book.title.trim() || t('未命名图书')}</Link>
        <div className={metadata + ' mt-1 break-all'} data-i18n-skip>
          {[book.issues.includes('author') ? null : book.author, book.libraryName].filter(Boolean).join(' · ')}
        </div>
      </div>
      <div className="col-span-2 row-start-2 flex flex-wrap gap-1.5 lg:col-span-1 lg:col-start-2 lg:row-start-1">
        {book.issues.map((key) => <span key={key}
          className={cn('rounded-lg px-2.5 py-1 text-xs leading-5',
            editable ? 'bg-[#F6F3F0] text-[#6B5D50]' : 'bg-[#FFF0E8] text-[#A53D22]')}>
          {t(issueLabels[key])}
        </span>)}
      </div>
      {editable ? (
        <button className={actionLink + ' min-h-11 justify-end'} onClick={onEdit}
          aria-expanded={editing} aria-haspopup="dialog" aria-label={t('补充《{title}》的信息', { title: book.title })}>
          <Pencil size={15} aria-hidden="true" />{t('补充信息')}
        </button>
      ) : (
        <Link prefetch={false} className={actionLink + ' min-h-11 justify-end'} href={filesHref(book.id)}>
          {t('查看资源')}<ArrowUpRight size={15} aria-hidden="true" />
        </Link>
      )}
    </div>
    {editing && <CorrectBook id={book.id} close={close} saved={saved} />}
  </li>;
}

export function HealthReport({ tab }: { tab: ReportTab }) {
  const { t, formatNumber } = useI18n();
  const router = useRouter();
  const filters = reportFilters(tab, useSearchParams());
  const { libraryId, issue, search, p } = filters;
  const query = useAdminQuery(useCallback((signal) => fetchReport(signal, tab, { libraryId, issue, search, p }),
    [libraryId, issue, search, p, tab]));
  const { data } = query;
  const editable = tab === 'incomplete';
  const change = (values: Partial<typeof filters>) =>
    router.push(catalogHref(tab, { ...filters, ...values, p: 1 }), { scroll: false });
  const pages = Math.max(1, Math.ceil((data?.total ?? 0) / healthPageSize));
  const options = data && [
    { value: 'all', label: '全部', count: data.affected },
    ...data.counts.map(({ issue, count }) => ({ value: issue, label: issueLabels[issue], count }))
  ];
  const hint = editable
    ? t('未知作者和默认封面计为缺失。仅对已填写系列名的图书检查序号。')
    : t('按图书汇总可读资源和文件状态。页数、音轨数或时长未记录时不计异常。');
  return <>
    <CatalogToolbar search={search} label="搜索书名或作者" libraryId={libraryId} onChange={change}
      loading={data === undefined} refresh={query.refresh} />
    {!data || !options ? <QueryState failed={data === null} retry={query.refresh} message="读取体检结果失败" /> : <>
      <nav aria-label={t('问题类型')} className="flex flex-wrap gap-2">
        {options.map(({ value, label, count }) => <Link key={value} scroll={false} prefetch={false}
          href={catalogHref(tab, { ...filters, issue: value, p: 1 })} aria-current={issue === value ? 'page' : undefined}
          className={cn('inline-flex min-h-11 items-center gap-2 rounded-xl border px-3 text-sm transition hover:border-[#ED8269]',
            issue === value ? 'border-[#ED8269] bg-[var(--visual-color-app-accent-softer)] font-medium text-[#AA381E]'
              : 'border-[var(--visual-color-app-divider)] bg-white text-[#625D58]')}>
          {t(label)}<span className="font-semibold tabular-nums">{formatNumber(count)}</span>
        </Link>)}
      </nav>
      <section className={panel}>
        <header className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2 border-b border-[#EFEAE5] px-4 py-4 sm:px-5">
          <div className="min-w-0">
            <h2 className="font-semibold" aria-live="polite">
              {editable ? t('待补充 {count} 本', { count: formatNumber(data.total) })
                : t('需核对 {count} 本', { count: formatNumber(data.total) })}
            </h2>
            <p className={subtle + ' mt-1'}>{hint}</p>
          </div>
          {!editable && <Link className={actionLink + ' min-h-10'} href={overviewHref('issues', { issue: 'import', libraryId })}>
            <FileWarning size={16} />{t('查看导入失败记录')}
          </Link>}
        </header>
        {data.items.length ? <ReportList items={data.items} editable={editable} saved={query.refresh} /> : <Empty label={p > 1 || search || issue !== 'all' ? '没有匹配的体检记录'
          : editable ? '未发现需要补充的信息' : '未发现资源状态异常'} />}
        <Pager page={p} more={p < pages} totalPages={pages} href={(p) => catalogHref(tab, { ...filters, p })} />
      </section>
    </>}
  </>;
}
