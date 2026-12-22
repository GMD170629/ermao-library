'use client';

import { ChevronRight, UserRound } from 'lucide-react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useCallback } from 'react';
import { cn } from '@/components/ui/cn';
import type { LibraryAdminReadingBook, LibraryAdminReadingLibrary } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { fetchReading } from '../api/admin-analytics';
import { readingCounts, readingLabels, readingStates, type AnalyticsFilters, type ReadingStatus } from '../model/admin-analytics';
import { catalogHref } from '../model/admin-catalog';
import { Empty, palette, Share } from './admin-controls';
import {
  AnalysisBook, AnalyticsFrame, Bar, chartCard, chartHeading, chartLink, chartNote, DetailList, Ring, Segments
} from './analytics-controls';
import { useAdminQuery } from './use-admin-query';

const colors = { READING: palette[0], FINISHED: palette[2], UNREAD: '#DCD5CC' };
const badges = {
  READING: 'bg-[#FCE9E2] text-[#AC391D]', FINISHED: 'bg-[#EAF3ED] text-[#346148]', UNREAD: 'bg-[#F2F0ED] text-[#68605A]'
};
const stateOptions = [
  { value: 'all' as const, label: '全部' }, ...readingStates.map((value) => ({ value, label: readingLabels[value] }))
];

function ReadingOverview({ libraries, libraryId, status }: {
  libraries: LibraryAdminReadingLibrary[]; libraryId: string; status?: ReadingStatus;
}) {
  const { t, formatNumber } = useI18n();
  const counts = readingCounts(libraries);
  const slices = readingStates.map((state) => ({ color: colors[state], value: counts[state] }));
  return <div className="grid gap-4 xl:grid-cols-2">
    <section className={chartCard}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className={chartHeading}>{t('阅读状态')}</h2>
        <span className={chartNote}>{counts.total === 1 ? t('1 本可读图书') : t('{count} 本可读图书', { count: formatNumber(counts.total) })}</span>
      </div>
      <div className="mt-5 flex flex-wrap items-center justify-center gap-x-6 gap-y-3">
        <Ring label="读完率" slices={slices} value={<Share value={counts.FINISHED / counts.total} />} />
        <ul className="min-w-0 flex-1 basis-40">
          {readingStates.map((state) => {
            const active = state === status;
            return <li key={state}>
              <Link href={catalogHref('reading', { libraryId, status: active ? undefined : state })} scroll={false}
                aria-current={active ? 'true' : undefined}
                className={cn(chartLink, '-mx-1.5 flex min-h-12 items-center gap-2 px-1.5 text-sm tabular-nums',
                  active && 'bg-[#FBF2EB] text-[#A63A1A]')}>
                <span aria-hidden="true" className="size-2.5 rounded-full" style={{ background: colors[state] }} />
                <span className="flex-1 font-medium">{t(readingLabels[state])}</span>
                <span>{formatNumber(counts[state])}</span>
                <span className="min-w-14 text-right text-[#706A64]"><Share value={counts[state] / counts.total} /></span>
              </Link>
            </li>;
          })}
        </ul>
      </div>
    </section>
    <section className={chartCard}>
      <h2 className={chartHeading}>{t('各书库阅读情况')}</h2>
      <ul className="mt-2 max-h-72 overflow-y-auto">
        {libraries.map((library) => {
          const group = readingCounts([library]);
          const breakdown = <>
            <div className="flex items-center gap-2 text-sm font-medium">
              <span className="min-w-0 flex-1 break-all" data-i18n-skip>{library.name}</span>
              <span className="text-xs tabular-nums text-[#706A64]">
                {t('共 {count} 本', { count: formatNumber(group.total) })}
              </span>
              {!libraryId && <ChevronRight size={15} aria-hidden="true" className="text-[#918880]" />}
            </div>
            <div className="my-2.5 flex h-2 gap-px overflow-hidden rounded-full" aria-hidden="true">
              {readingStates.map((state) => group[state] > 0 &&
                <span key={state} style={{ flex: group[state], background: colors[state] }} />)}
            </div>
            <div className={chartNote + ' flex flex-wrap gap-x-4 tabular-nums'}>
              {readingStates.map((state) => <span key={state}>{t(readingLabels[state])} {formatNumber(group[state])}</span>)}
            </div>
          </>;
          return <li key={library.id}>
            {libraryId ? <div className="py-3">{breakdown}</div> :
              <Link href={catalogHref('reading', { libraryId: library.id, status })} scroll={false}
                className={chartLink + ' block py-3'}>{breakdown}</Link>}
          </li>;
        })}
      </ul>
    </section>
  </div>;
}

function Progress({ item }: { item: LibraryAdminReadingBook }) {
  const { t, formatDateTime } = useI18n();
  const { status, progressPercent, progressAt } = item;
  return <div className="flex max-w-full flex-wrap items-center gap-x-5 gap-y-1.5">
    <span className={cn('rounded-md px-2 py-1 text-xs font-medium', badges[status])}>{t(readingLabels[status])}</span>
    {progressPercent !== null && progressAt && <div className="w-40 max-w-full text-xs tabular-nums">
      <div className="flex items-center gap-2">
        <div className="min-w-0 flex-1"><Bar share={progressPercent / 100} color={colors[status]} /></div>
        <Share value={progressPercent / 100} />
      </div>
      <time className={chartNote} dateTime={progressAt}>{formatDateTime(progressAt)}</time>
    </div>}
  </div>;
}

export function ReadingAnalysis({ libraryId, status, p }: AnalyticsFilters) {
  const { t } = useI18n();
  const router = useRouter();
  const query = useAdminQuery(useCallback((signal) => fetchReading(signal, libraryId, status, p), [libraryId, status, p]), undefined, libraryId);
  return <AnalyticsFrame query={query} libraryId={libraryId} title="我的阅读分析"
    scopeHref={(id) => catalogHref('reading', { libraryId: id, status })}
    report={({ libraries }) => [
      [t('书库'), ...readingStates.map((state) => t(readingLabels[state])), t('可读图书')],
      ...libraries.map((library) => {
        const counts = readingCounts([library]);
        return [library.name, ...readingStates.map((state) => String(counts[state])), String(counts.total)];
      })
    ]}>
    {({ items, libraries }, loading) => {
      const counts = readingCounts(libraries);
      return <>
        <p className={chartNote + ' flex items-center gap-2'}>
          <UserRound size={15} aria-hidden="true" className="shrink-0" />
          {t('仅统计当前账号的可读图书。一本书的所有可读资源都读完，才计为已读。')}
        </p>
        {counts.total ? <>
          <ReadingOverview libraries={libraries} libraryId={libraryId} status={status} />
          <DetailList loading={loading} title="阅读明细" count={status ? counts[status] : counts.total} page={p} empty="此状态下暂无图书"
            href={(page) => catalogHref('reading', { libraryId, status, p: page })}
            controls={<Segments label="筛选阅读状态" value={status ?? 'all'} options={stateOptions} onChange={(value) => {
              router.push(catalogHref('reading', { libraryId, status: value === 'all' ? undefined : value }), { scroll: false });
            }} />}>
            {items.map((item) => <AnalysisBook key={item.id} book={item}><Progress item={item} /></AnalysisBook>)}
          </DetailList>
          <p className={chartNote}>{t('按进度更新时间从新到旧排列。进度条显示最近阅读的单个资源，手动标记已读不会生成进度。')}</p>
        </> : <Empty label="暂无可读图书" />}
      </>;
    }}
  </AnalyticsFrame>;
}
