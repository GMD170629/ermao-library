'use client';

import { ArrowLeft, ArrowUpRight, Files, GitCompareArrows, LibraryBig } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback } from 'react';
import { cn } from '@/components/ui/cn';
import { Select } from '@/components/ui/select';
import type { LibraryAdminDuplicateGroup, LibraryAdminVolumeGap } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { fetchDuplicates, fetchGaps } from '../api/admin-health';
import { bookHref, catalogHref, filesHref } from '../model/admin-catalog';
import { duplicateFilters, duplicateMatches, gapFilters, gapHref, gapSources } from '../model/admin-health';
import { actionLink, Empty, Pager, panel, QueryState, subtle } from './admin-controls';
import { CatalogToolbar, metadata } from './catalog-controls';
import { useAdminQuery } from './use-admin-query';

const selectStyle = '!min-w-0 max-[375px]:col-span-2 max-sm:w-32 sm:w-44';
const triggerStyle = 'max-sm:!gap-1 max-sm:!px-2';

function MatchGroup({ item, filters }: {
  item: LibraryAdminDuplicateGroup; filters: ReturnType<typeof duplicateFilters>;
}) {
  const { t, formatNumber } = useI18n();
  const isbn = filters.match === 'isbn';
  const { members, books } = item;
  const first = members[0];
  const compare = catalogHref('editions', { bookId: members.map((book) => book.id), libraryId: filters.libraryId });
  return (
    <li className={panel + ' p-4 sm:p-5'}>
      <div className="flex flex-wrap items-center justify-between gap-x-5 gap-y-1">
        <div className="flex min-w-0 flex-wrap items-center gap-x-3 gap-y-1">
          <h2 data-i18n-skip className="min-w-0 break-all text-[17px] font-semibold">{isbn ? 'ISBN ' + item.key : first.title}</h2>
          {!isbn && <span className={subtle + ' break-all'} data-i18n-skip>{first.author}</span>}
          <span className="rounded-lg bg-[#F4F1EC] px-2 py-1 text-xs font-medium text-[#625D58]">
            {t('{count} 本', { count: formatNumber(books) })}
          </span>
        </div>
        <Link prefetch={false} className={actionLink + ' min-h-10 gap-1.5'} href={compare}>
          <GitCompareArrows size={17} aria-hidden="true" />{t('对比版本')}
        </Link>
      </div>
      <ul className={cn('mt-2 grid gap-2 sm:mt-3 sm:grid-cols-2 sm:gap-3',
        members.length === 3 && 'lg:grid-cols-3', members.length === 4 && 'xl:grid-cols-4')}>
        {members.map((book) => (
          <li key={book.id} className="flex min-w-0 flex-col justify-between gap-1.5 rounded-xl bg-[#F9F7F4] px-3.5 py-3">
            <Link href={bookHref(book.id)} prefetch={false} className="flex min-h-7 items-start gap-2 break-all text-sm font-medium hover:underline">
              <LibraryBig size={16} className="mt-0.5 shrink-0 text-[#867E75]" aria-hidden="true" />
              <span data-i18n-skip>{isbn ? book.title || t('未命名图书') : book.libraryName}</span>
            </Link>
            {isbn && <div data-i18n-skip className={metadata + ' break-all'}>{[book.author, book.libraryName].filter(Boolean).join(' · ')}</div>}
            <Link href={filesHref(book.id)} prefetch={false}
              className={metadata + ' flex min-h-8 items-center justify-between gap-2 break-all hover:text-[#BC3D21] hover:underline'}
              title={t('文件与资源')}>
              <span data-i18n-skip>{book.path}</span><Files size={15} className="shrink-0" aria-hidden="true" />
            </Link>
          </li>
        ))}
      </ul>
      {books > 4 && !filters.group && <Link
        prefetch={false} href={catalogHref('duplicates', { ...filters, group: item.key, p: 1 })} className={actionLink + ' mt-2 min-h-10'}>
        {t('查看组内全部图书')}<ArrowUpRight size={16} aria-hidden="true" />
      </Link>}
    </li>
  );
}

export function DuplicatesPanel() {
  const { t } = useI18n();
  const router = useRouter();
  const filters = duplicateFilters(useSearchParams());
  const { libraryId, search, p, match, group } = filters;
  const query = useAdminQuery(useCallback((signal) =>
    fetchDuplicates(signal, { libraryId, search, p, match, group }), [libraryId, search, p, match, group]));
  const { data } = query;
  function change(values: Partial<typeof filters>) {
    router.push(catalogHref('duplicates', { ...filters, ...values, p: 1, group: '' }), { scroll: false });
  }

  return <>
    <CatalogToolbar compactFilters label={match === 'identity' ? '搜索书名或作者' : '搜索书名、作者或 ISBN'} search={search}
      libraryId={libraryId} onChange={change} refresh={query.refresh} loading={data === undefined}>
      <Select<typeof match> value={match} options={[...duplicateMatches]} ariaLabel={t('匹配依据')}
        className={selectStyle} triggerClassName={triggerStyle} onChange={(match) => change({ match })} align="right" />
    </CatalogToolbar>
    {group && <Link className={actionLink + ' min-h-10'} href={catalogHref('duplicates', { ...filters, group: '', p: 1 })}>
      <ArrowLeft size={16} />{t('返回全部候选组')}
    </Link>}
    <p className={subtle}>{group ? t('每页保留第一本图书，可分批对比不同版本。') : match === 'identity'
      ? t('仅列出书名、已知作者和系列序号相同的图书。不同版本可能同名，请先核对。')
      : t('按可读资源的 ISBN 分组，忽略空格和短横线。同一本书只计一次。')}</p>
    {!data ? <QueryState failed={data === null} retry={query.refresh} message="读取体检结果失败" /> : <>
      {data.items.length ? <ul className="space-y-3">
        {data.items.map((item) => <MatchGroup key={item.key} item={item} filters={filters} />)}
      </ul> : <Empty label={group || search || p > 1 ? '没有匹配的候选组' : '未发现疑似重复图书'} />}
      <Pager page={p} more={data.hasMore} href={(p) => catalogHref('duplicates', { ...filters, p })} />
    </>}
  </>;
}

function GapRow({ gap, libraryId }: { gap: LibraryAdminVolumeGap; libraryId: string }) {
  const { t, formatNumber } = useI18n();
  const first = gap.previous + 1;
  const last = gap.following - 1;
  const series = gap.source === 'series';
  return (
    <li className="grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-3 gap-y-2 px-4 py-4 sm:px-5 md:grid-cols-[minmax(0,1fr)_minmax(15rem,auto)_auto] md:gap-6">
      <div className="min-w-0">
        <h3 data-i18n-skip className="break-all font-medium">{gap.name || t('未命名图书')}</h3>
        <p className={metadata + ' mt-1 break-all'}>{t(series ? '图书系列' : '分卷图书')}
          {gap.libraryName && <span data-i18n-skip> · {gap.libraryName}</span>}
        </p>
      </div>
      <div className="col-span-2 row-start-2 flex min-w-0 items-center gap-2 [overflow-wrap:anywhere] text-sm tabular-nums md:col-span-1 md:col-start-2 md:row-start-1">
        <span className={metadata}>{formatNumber(gap.previous)}</span>
        <span className="min-w-1 flex-1 border-t border-dashed border-[#CCC4BA]" />
        <span className="rounded-lg bg-[#FFF0E8] px-3 py-1.5 text-center font-medium text-[#A53D22]">
          {first === last ? t('缺第 {number} 卷', { number: formatNumber(first) })
            : t('缺第 {first}–{last} 卷', { first: formatNumber(first), last: formatNumber(last) })}
        </span>
        <span className="min-w-1 flex-1 border-t border-dashed border-[#CCC4BA]" />
        <span className={metadata}>{formatNumber(gap.following)}</span>
      </div>
      <Link prefetch={false} className={actionLink + ' min-h-10 justify-end'} href={gapHref(gap, libraryId)}>
        {t(series ? '查看系列' : '查看分卷')}<ArrowUpRight size={15} aria-hidden="true" />
      </Link>
    </li>
  );
}

export function GapsPanel() {
  const { t } = useI18n();
  const router = useRouter();
  const filters = gapFilters(useSearchParams());
  const { libraryId, search, p, source } = filters;
  const query = useAdminQuery(useCallback((signal) => fetchGaps(signal, { libraryId, search, p, source }),
    [libraryId, search, p, source]));
  const { data } = query;
  function change(values: Partial<typeof filters>) {
    router.push(catalogHref('gaps', { ...filters, ...values, p: 1 }), { scroll: false });
  }
  return <>
    <CatalogToolbar compactFilters label="搜索系列名或分卷图书名" search={search} libraryId={libraryId}
      onChange={change} refresh={query.refresh} loading={data === undefined}>
      <Select<typeof source> value={source} options={[...gapSources]} ariaLabel={t('卷号来源')}
        className={selectStyle} triggerClassName={triggerStyle} onChange={(source) => change({ source })} align="right" />
    </CatalogToolbar>
    <div className="flex flex-wrap items-center justify-between gap-x-4">
      <p className={subtle}>{t('只检查已收录正整数卷号之间的空档，忽略小数卷和首尾未知卷。')}</p>
      <Link className={actionLink + ' min-h-10'} href={catalogHref('incomplete', { libraryId, issue: 'seriesIndex' })}>
        {t('补充系列序号')}<ArrowUpRight size={15} aria-hidden="true" />
      </Link>
    </div>
    {!data ? <QueryState failed={data === null} retry={query.refresh} message="读取体检结果失败" /> :
      <section className={panel}>
        {data.items.length ? <ul className="divide-y divide-[#EFEAE5]">
          {data.items.map((gap) => <GapRow gap={gap} libraryId={libraryId}
            key={JSON.stringify([gap.source, gap.bookId, gap.name, gap.previous])} />)}
        </ul> : <Empty label={search || p > 1 ? '没有匹配的缺卷记录' : '未发现卷号空档'} />}
        <Pager page={p} more={data.hasMore} href={(p) => catalogHref('gaps', { ...filters, p })} />
      </section>}
  </>;
}
