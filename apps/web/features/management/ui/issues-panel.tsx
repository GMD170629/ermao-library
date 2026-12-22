'use client';

import { ArrowUpRight, ChevronRight, FileWarning, ImageOff, ListChecks, UserRoundSearch, BookX } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback } from 'react';
import { cn } from '@/components/ui/cn';
import type { LibraryAdminIssue } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { taskHref } from '../model/admin-import';
import { catalogHref } from '../model/admin-catalog';
import { fetchIssueCounts, fetchIssues } from '../api/admin-overview';
import { useAdminQuery } from './use-admin-query';
import { issueCount, issueKinds, overviewFilters, type IssueKind } from '../model/admin-overview';
import { actionLink, Empty, LibraryPicker, Pager, panel, QueryState, subtle, Toolbar } from './admin-controls';

const categories = {
  import: { label: '导入失败', icon: FileWarning, hint: '显示同一来源和任务类型的最新失败。打开导入记录查看原因并重试。' },
  review: { label: '整理待确认', icon: ListChecks, hint: '打开整理记录，核对识别结果。' },
  unreadable: { label: '暂无可读资源', icon: BookX, hint: '图书没有已启用且导入完成的资源，可能仍在导入。' },
  author: { label: '缺少作者', icon: UserRoundSearch, hint: '作者为空或标记为未知。打开图书可补充作者信息。' },
  cover: { label: '缺少封面', icon: ImageOff, hint: '尚未生成有效封面或正在使用默认封面。打开图书可更换封面。' }
};

function issueHref(row: LibraryAdminIssue, kind: IssueKind, libraryId: string) {
  if (kind === 'import') return taskHref(row.id, libraryId);
  if (kind === 'review') return catalogHref('queue', { libraryId, jobId: row.id });
  return `/books/${encodeURIComponent(row.id)}`;
}

function IssueList({ libraryId, kind, page }: { libraryId: string; kind: IssueKind; page: number }) {
  const { formatDateTime, t } = useI18n();
  const query = useAdminQuery(useCallback(
    (signal) => fetchIssues(signal, libraryId, kind, page), [libraryId, kind, page]
  ));
  const { data } = query;
  if (!data) return <QueryState failed={data === null} retry={query.refresh} />;
  return <>
    {data.items.length ? (
      <ul className="divide-y divide-[#EFEAE5]">
        {data.items.map((row) => <li key={row.id}>
          <Link href={issueHref(row, kind, libraryId)} prefetch={false} className="flex items-center gap-3 px-4 py-4 hover:bg-[#FBF8F5] sm:px-6">
            <div className="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-x-6 gap-y-1">
              <div className="min-w-0 break-all">
                <div className="font-medium" data-i18n-skip>{row.title || (kind === 'import' ? t('扫描书库') : t('未命名图书'))}</div>
                <div className="mt-1 text-sm text-[#706A64]" data-i18n-skip>{row.libraryName}</div>
              </div>
              <time className="text-xs tabular-nums text-[#706A64] sm:text-sm" dateTime={row.at}>{formatDateTime(row.at)}</time>
            </div>
            <ChevronRight size={17} aria-hidden="true" className="shrink-0 text-[#938D86]" />
          </Link>
        </li>)}
      </ul>
    ) : <Empty label="本页暂无待处理记录" />}
    <Pager page={page} more={data.hasMore} href={(p) => catalogHref('issues', { libraryId, issue: kind, p })} />
  </>;
}

function filteredBooks(kind: 'author' | 'cover' | 'unreadable', libraryId: string) {
  const condition = {
    author: { field: 'author', operator: 'is_empty' },
    cover: { field: 'hasCover', operator: 'is_false' },
    unreadable: { field: 'format', operator: 'is_empty' }
  }[kind];
  return catalogHref('table', { libraryId, filters: JSON.stringify({ combinator: 'ALL', conditions: [condition] }) });
}

export function IssuesPanel() {
  const { t, formatNumber } = useI18n();
  const router = useRouter();
  const { libraryId, issue, page } = overviewFilters(useSearchParams());
  const query = useAdminQuery(useCallback((signal) => fetchIssueCounts(signal, libraryId), [libraryId]));
  const counts = query.data;
  const selected = issue ?? (counts && issueKinds.find((key) => issueCount(counts, key) > 0));
  return <>
    <Toolbar query={query}>
      <LibraryPicker key={query.refreshKey} value={libraryId} onChange={(value) => router.push(catalogHref('issues', { libraryId: value, issue }), { scroll: false })} />
    </Toolbar>
    {!counts ? <QueryState failed={counts === null} retry={query.refresh} /> : <>
      <nav className="grid gap-2 sm:grid-cols-3 xl:grid-cols-5" aria-label={t('问题类型')}>
        {issueKinds.map((key) => {
          const { label, icon: Icon } = categories[key];
          return (
            <Link key={key} href={catalogHref('issues', { libraryId, issue: key })} scroll={false}
              aria-current={key === selected ? 'page' : undefined}
              className={cn('flex min-h-11 items-center justify-between gap-2 rounded-2xl border px-4 py-2 transition hover:border-[#ED8269] sm:block sm:p-4',
                key === selected ? 'border-[#ED8269] bg-[var(--visual-color-app-accent-softer)] text-[#AA381E]' : 'border-[var(--visual-color-app-divider)] bg-white')}>
              <div className="flex items-center gap-2 text-sm"><Icon className="shrink-0" size={17} />{t(label)}</div>
              <div className="text-lg font-semibold tabular-nums sm:mt-2 sm:text-2xl">{formatNumber(issueCount(counts, key))}</div>
            </Link>
          );
        })}
      </nav>
      {selected ? <section className={panel + ' overflow-hidden'}>
        <header className="flex flex-wrap items-center justify-between gap-3 border-b border-[#EFEAE5] px-4 py-5 sm:px-6">
          <div>
            <h2 className="text-lg font-semibold">{t(categories[selected].label)}</h2>
            <p className={'mt-1 ' + subtle}>{t(categories[selected].hint)}</p>
          </div>
          {selected !== 'import' && selected !== 'review' && issueCount(counts, selected) > 0 &&
            <Link href={filteredBooks(selected, libraryId)} className={actionLink}>{t('在书库中查看')} <ArrowUpRight size={15} /></Link>}
        </header>
        {issueCount(counts, selected) > 0 ? <IssueList libraryId={libraryId} kind={selected} page={page} /> :
          <Empty label="此分类暂无待处理问题" />}
      </section> : <Empty label="暂无待处理问题" />}
    </>}
  </>;
}
