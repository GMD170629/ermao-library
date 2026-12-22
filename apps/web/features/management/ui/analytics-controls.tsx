'use client';

import { ChevronRight, Download } from 'lucide-react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import type { ReactNode } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { authorDisplayLabel } from '@/types/book';
import { analyticsPageSize } from '../model/admin-analytics';
import { bookHref } from '../model/admin-catalog';
import { catalogCsv } from '../model/catalog-csv';
import { Empty, LibraryPicker, Pager, panel, QueryState, subtle, Toolbar } from './admin-controls';
import { downloadCsv } from './download-csv';

export const metricGrid = 'grid grid-cols-2 gap-3 xl:grid-cols-4';
export const chartCard = panel + ' p-4 sm:p-6';
export const chartHeading = 'text-lg font-semibold';
export const chartNote = 'text-xs leading-5 text-[#706A64]';
export const chartLink = 'rounded-xl hover:bg-[#FBF7F3] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#C44325]';

type Query<T> = { previousInScope?: T | null; data: T | null | undefined; updated: Date | null; refresh: () => void };

export function AnalyticsFrame<T>({ query, libraryId, scopeHref, title, toolbar, report, children }: {
  query: Query<T>; libraryId: string; scopeHref: (id: string) => string; title: string; toolbar?: ReactNode;
  report: (data: T) => string[][]; children: (data: T, loadingRows: boolean) => ReactNode;
}) {
  const router = useRouter();
  const { t } = useI18n();
  const { data } = query;
  const reportData = data === undefined ? query.previousInScope : data;
  return <div className="mt-5 min-w-0 space-y-4">
    <Toolbar query={query}>
      <div className="flex min-w-0 items-center gap-2 max-sm:w-full">
        <LibraryPicker value={libraryId} onChange={(value) => router.push(scopeHref(value), { scroll: false })} />
        <Button variant="ghost" icon={Download} className="shrink-0 !px-2.5" disabled={!data}
          title={t('导出统计摘要为 CSV')} onClick={() => {
            if (data) downloadCsv(catalogCsv(report(data)), t(title) + '.csv');
          }}>导出统计</Button>
      </div>
      {toolbar}
    </Toolbar>
    {reportData ? children(reportData, data === undefined) : <QueryState message="读取数据分析失败" failed={data === null} retry={query.refresh} />}
  </div>;
}

export function Segments<T extends string>({ label, value, options, onChange }: {
  label: string; value: T; options: ReadonlyArray<{ value: T; label: string; short?: string }>; onChange: (value: T) => void;
}) {
  const { t } = useI18n();
  return <div role="group" aria-label={t(label)} className="inline-flex max-w-full flex-wrap gap-0.5 rounded-xl bg-[#F3F0EC] p-1">
    {options.map((option) => (
      <button type="button" key={option.value} aria-label={option.short ? t(option.label) : undefined} aria-pressed={value === option.value} onClick={() => onChange(option.value)}
        className={cn('min-h-9 rounded-[9px] px-2.5 text-[13px] font-medium sm:px-3 sm:text-sm',
          value === option.value ? 'bg-white text-[#A63A1A] shadow-sm' : 'text-[#68615A] hover:text-[#A63A1A]')}>
        {option.short ? <>
          <span className="hidden min-[420px]:inline">{t(option.label)}</span>
          <span className="min-[420px]:hidden">{t(option.short)}</span>
        </> : t(option.label)}
      </button>
    ))}
  </div>;
}

export function Ring({ slices, label, value }: {
  slices: { value: number; color: string }[]; label: string; value: ReactNode;
}) {
  const { t } = useI18n();
  const total = slices.reduce((sum, slice) => sum + slice.value, 0);
  let angle = 0;
  const arcs = slices.filter((slice) => slice.value).map((slice) => {
    const start = angle;
    angle += slice.value / total * 360;
    return slice.color + ' ' + start + 'deg ' + angle + 'deg';
  });
  return <div className="relative grid size-[134px] shrink-0 place-items-center rounded-full sm:size-[152px]">
    <div aria-hidden="true" className="absolute inset-0 rounded-full"
      style={{ background: total ? 'conic-gradient(' + arcs.join(',') + ')' : '#F1ECE7' }} />
    <div className="absolute inset-[15px] flex flex-col items-center justify-center rounded-full bg-white text-center">
      <span className="text-xl font-semibold tracking-tight tabular-nums sm:text-2xl">{value}</span>
      <span className={chartNote}>{t(label)}</span>
    </div>
  </div>;
}

export function Bar({ share, color }: { share: number; color: string }) {
  return <div aria-hidden="true" className="h-2 overflow-hidden rounded-full bg-[#F3F0EC]">
    {share > 0 && <div className="h-full min-w-px rounded-full" style={{ width: (share * 100) + '%', backgroundColor: color }} />}
  </div>;
}

export function DetailList({ title, count, page, loading, href, controls, empty, children }: {
  title: string; count: number; loading: boolean; page: number; href: (p: number) => string;
  controls?: ReactNode; empty: string; children: ReactNode;
}) {
  const { t, formatNumber } = useI18n();
  const pages = Math.ceil(count / analyticsPageSize);
  return <section id="analytics-details" aria-busy={loading} aria-label={t(title)} className={panel + ' scroll-mt-4 overflow-hidden'}>
    <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[#EEEAE5] px-4 py-4 sm:px-6">
      <h2 className={chartHeading}>{t(title)} <span className="ml-1 text-sm font-normal tabular-nums text-[#706A64]">{formatNumber(count)}</span></h2>
      {controls}
    </div>
    {loading ? <div role="status" className="min-h-[32rem] p-8 text-center text-sm text-[#706A64]">{t('正在加载')}</div>
      : page <= pages ? <ul className="divide-y divide-[#F0ECE7]">{children}</ul> : <Empty label={page > 1 ? '本页暂无记录' : empty} />}
    {!loading && <Pager page={page} more={page < pages} totalPages={pages} href={(target) => href(target) + '#analytics-details'} />}
  </section>;
}

export function AnalysisBook({ book, children }: {
  book: { id: string; title: string | null; author: string | null; libraryName: string }; children: ReactNode;
}) {
  const { t } = useI18n();
  const author = authorDisplayLabel(book.author);
  return <li>
    <Link href={bookHref(book.id)} prefetch={false}
      className="flex items-center gap-3 px-4 py-3.5 hover:bg-[#FBF8F5] sm:gap-5 sm:px-6">
      <div className="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-x-6 gap-y-1">
        <div className="min-w-0 flex-1 basis-48">
          <div className="break-all font-medium" data-i18n-skip>{book.title || t('未命名图书')}</div>
          <div data-i18n-skip className={subtle + ' mt-0.5 break-all'}>{author && <>{author} · </>}{book.libraryName}</div>
        </div>
        {children}
      </div>
      <ChevronRight size={16} className="shrink-0 text-[#918880]" aria-hidden="true" />
    </Link>
  </li>;
}
