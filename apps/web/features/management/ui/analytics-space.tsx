'use client';

import { ArrowUpRight, ChevronRight, FileStack, FileText, HardDrive, Maximize2, Scale } from 'lucide-react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useCallback } from 'react';
import { cn } from '@/components/ui/cn';
import { Select } from '@/components/ui/select';
import type { LibraryAdminSpaceStats } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { fetchSpace } from '../api/admin-analytics';
import { bandLabel, type AnalyticsFilters, type SizeBand } from '../model/admin-analytics';
import { catalogHref } from '../model/admin-catalog';
import { fileSize } from '../model/admin-overview';
import { actionLink, Empty, Metric, palette, Share } from './admin-controls';
import { AnalyticsFrame, Bar, chartCard, chartHeading, chartLink, chartNote, DetailList, metricGrid } from './analytics-controls';
import { useAdminQuery } from './use-admin-query';

function useFileCount() {
  const { t, formatNumber } = useI18n();
  return (files: number) => files === 1 ? t('1 个文件') : t('{count} 个文件', { count: formatNumber(files) });
}

function Usage({ libraries, bytes, libraryId, band }: {
  libraries: LibraryAdminSpaceStats['libraries']; bytes: number; libraryId: string; band?: SizeBand;
}) {
  const { locale, t } = useI18n();
  const count = useFileCount();
  return <section className={chartCard}>
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h2 className={chartHeading}>{t('书库占用')}</h2>
      <Link className={actionLink} href={catalogHref('storage')}>{t('查看磁盘容量')}<ArrowUpRight size={15} aria-hidden="true" /></Link>
    </div>
    <ul className="mt-3 max-h-80 overflow-y-auto">
      {libraries.map((library, index) => {
        const share = bytes ? library.sizeBytes / bytes : 0;
        const detail = <>
          <div className="flex items-center justify-between gap-2 text-sm font-medium">
            <span data-i18n-skip className="min-w-0 flex-1 break-all">{library.name}</span>
            <span className="tabular-nums">{fileSize(library.sizeBytes, locale)}</span>
            {!libraryId && <ChevronRight size={15} aria-hidden="true" className="text-[#918880]" />}
          </div>
          <div className="mt-2.5"><Bar share={share} color={palette[index % palette.length]} /></div>
          <div className={chartNote + ' mt-1.5 flex justify-between tabular-nums'}>
            <span>{count(library.files)}</span>
            <Share value={share} />
          </div>
        </>;
        return <li key={library.id}>{libraryId ? <div className="py-3">{detail}</div> :
          <Link scroll={false} href={catalogHref('space', { libraryId: library.id, band })} className={chartLink + ' block py-3'}>
            {detail}
          </Link>}</li>;
      })}
    </ul>
  </section>;
}

export function SpaceAnalysis({ libraryId, band, p }: AnalyticsFilters) {
  const { locale, t, formatNumber } = useI18n();
  const count = useFileCount();
  const router = useRouter();
  const query = useAdminQuery(useCallback((signal) => fetchSpace(signal, libraryId, band, p), [libraryId, band, p]), undefined, libraryId);
  const href = (filter?: string, page = 1) => catalogHref('space', { libraryId, band: filter, p: page });
  return <AnalyticsFrame query={query} libraryId={libraryId} title="文件占用分析"
    scopeHref={(id) => catalogHref('space', { libraryId: id, band })}
    report={({ libraries, bands }) => [
      [t('统计维度'), t('名称'), t('原文件数量'), t('占用字节数')],
      ...libraries.map((row) => [t('书库'), row.name, String(row.files), String(row.sizeBytes)]),
      ...bands.map((row, index) => [t('文件大小'), bandLabel(bands, index, locale), String(row.files), String(row.sizeBytes)])
    ]}>
    {({ libraries, bands, items, largestBytes }, loading) => {
      const files = bands.reduce((sum, row) => sum + row.files, 0);
      const bytes = bands.reduce((sum, row) => sum + row.sizeBytes, 0);
      const selected = bands.find((row) => row.band === band);
      return <>
        <div className={metricGrid}>
          <Metric label="原文件占用" value={fileSize(bytes, locale)} icon={<HardDrive size={18} />} />
          <Metric label="原文件数量" value={formatNumber(files)} icon={<FileStack size={18} />} />
          <Metric label="平均文件大小" value={files ? fileSize(Math.round(bytes / files), locale) : '—'} icon={<Scale size={18} />} />
          <Metric label="最大文件" value={files ? fileSize(largestBytes, locale) : '—'} icon={<Maximize2 size={18} />} />
        </div>
        <p className={chartNote}>{t('按最近扫描的大小统计可读资源关联的原文件。同一文件被多次引用时，只计算一次。')}</p>
        {files ? <>
          <div className="grid gap-4 xl:grid-cols-[1.15fr_1fr]">
            <section className={chartCard}>
              <h2 className={chartHeading}>{t('文件大小分布')}</h2>
              <ul className="mt-3">
                {bands.map((row, index) => {
                  const active = row.band === band;
                  return <li key={row.band}>
                    <Link href={href(active ? undefined : row.band)} scroll={false} aria-current={active ? 'true' : undefined}
                      className={cn(chartLink, '-mx-2 block px-2 py-2.5', active && 'bg-[#FBF2EB] text-[#A63A1A]')}>
                      <div className="mb-2 flex flex-wrap items-center gap-x-3 gap-y-1 text-[13px] tabular-nums max-[370px]:gap-x-1 max-[370px]:text-xs sm:text-sm">
                        <span className="flex-1 whitespace-nowrap font-medium">{bandLabel(bands, index, locale)}</span>
                        <span className={chartNote}>{count(row.files)}</span>
                        <span className="text-right font-medium min-[370px]:min-w-16">{fileSize(row.sizeBytes, locale)}</span>
                      </div>
                      <Bar share={bytes ? row.sizeBytes / bytes : 0} color={active ? '#BD4225' : palette[index]} />
                    </Link>
                  </li>;
                })}
              </ul>
            </section>
            <Usage libraries={libraries} bytes={bytes} libraryId={libraryId} band={band} />
          </div>
          <DetailList loading={loading} title="文件占用排行" count={selected?.files ?? files} page={p} empty="此大小范围内没有文件"
            href={(page) => href(band, page)}
            controls={<Select ariaLabel={t('筛选文件大小')} value={band ?? ''} className="!min-w-0 w-full sm:w-56" menuWidth={240}
              onChange={(value) => router.push(href(value), { scroll: false })}
              options={[{ value: '', label: '全部大小' }, ...bands.map((row, index) => ({
                value: row.band, label: bandLabel(bands, index, locale), translate: false
              }))]} />}>
            {items.map((item) => <li key={item.sourceNodeId}>
              <Link prefetch={false} className="flex items-center gap-3 px-4 py-3.5 hover:bg-[#FBF8F5] sm:gap-4 sm:px-6"
                href={catalogHref('resources', { sourceNodeId: item.sourceNodeId, libraryId, state: 'readable' })}>
                <FileText size={19} className="hidden shrink-0 text-[#938D86] sm:block" aria-hidden="true" />
                <div className="grid min-w-0 flex-1 grid-cols-[minmax(0,1fr)_auto] items-center gap-x-3 gap-y-1">
                  <div data-i18n-skip className="col-span-2 break-all text-sm font-medium sm:col-span-1">{item.path}</div>
                  <div className={chartNote + ' col-start-1 row-start-2 flex flex-wrap gap-x-2'}>
                    <span data-i18n-skip className="break-all">{item.libraryName}</span>
                    {item.resources > 1 && <span>{t('{count} 个资源引用', { count: formatNumber(item.resources) })}</span>}
                  </div>
                  <span className="col-start-2 row-start-2 text-sm font-medium tabular-nums sm:row-span-2 sm:row-start-1">
                    {fileSize(item.sizeBytes, locale)}
                  </span>
                </div>
                <ChevronRight size={16} aria-hidden="true" className="shrink-0 text-[#918880]" />
              </Link>
            </li>)}
          </DetailList>
        </> : <Empty label="当前范围内没有关联的原文件" />}
      </>;
    }}
  </AnalyticsFrame>;
}
