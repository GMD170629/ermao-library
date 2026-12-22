'use client';

import { ArrowUpRight, BookOpen, ChevronRight, Layers, LibraryBig, UsersRound } from 'lucide-react';
import Link from 'next/link';
import { useCallback, useState } from 'react';
import type { LibraryAdminCollectionStats } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { fetchStats } from '../api/admin-analytics';
import { catalogHref } from '../model/admin-catalog';
import { facetBooksHref, names } from '../model/admin-metadata';
import { actionLink, Empty, Metric, palette, Share } from './admin-controls';
import { AnalyticsFrame, Bar, chartCard, chartHeading, chartLink, chartNote, metricGrid, Ring, Segments } from './analytics-controls';
import { useAdminQuery } from './use-admin-query';

const rankings = ['authors', 'series', 'tags'] as const;
type Dimension = typeof rankings[number];
const dimensions = rankings.map((value) => ({ value, label: names[value].label }));

function Rankings({ data, libraryId }: { data: LibraryAdminCollectionStats; libraryId: string }) {
  const { t, formatNumber } = useI18n();
  const [dimension, setDimension] = useState<Dimension>('authors');
  const { top, total } = data[dimension];
  return <section className={chartCard}>
    <div className="flex flex-wrap items-center justify-between gap-3">
      <h2 className={chartHeading}>{t('藏书排行')}</h2>
      <Segments label="排行维度" value={dimension} options={dimensions} onChange={setDimension} />
    </div>
    {top.length === 0 ? <Empty label="当前范围内没有对应的元数据" /> : (
      <ol className="my-3">
        {top.map(({ id, name, books }, index) => (
          <li key={id}>
            <Link prefetch={false} className={chartLink + ' -mx-2 flex items-center gap-3 px-2 py-3'}
              href={facetBooksHref({ id, name, kind: names[dimension].kind }, libraryId)}>
              <span className={'grid size-7 shrink-0 place-items-center rounded-lg text-sm font-semibold tabular-nums ' +
                (index < 3 ? 'bg-[#FCE9E3] text-[#AF3E21]' : 'bg-[#F5F3F0] text-[#706A64]')}>{formatNumber(index + 1)}</span>
              <div className="min-w-0 flex-1">
                <div className="mb-2 flex items-center justify-between gap-3 text-sm font-medium">
                  <span data-i18n-skip className="break-all">{name}</span>
                  <span className="shrink-0 tabular-nums">{books === 1 ? t('1 本') : t('{count} 本', { count: formatNumber(books) })}</span>
                </div>
                <Bar share={books / top[0].books} color={index < 3 ? palette[0] : palette[1]} />
              </div>
              <ChevronRight aria-hidden="true" size={15} className="shrink-0 text-[#918880]" />
            </Link>
          </li>
        ))}
      </ol>
    )}
    <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[#F0ECE7] pt-3">
      <span className={chartNote}>{t('按关联图书数量排序，最多显示前 8 项。')}</span>
      <Link className={actionLink + ' min-h-9'} href={catalogHref(dimension, { libraryId })}>
        {t('查看全部')} ({formatNumber(total)}) <ArrowUpRight size={15} aria-hidden="true" />
      </Link>
    </div>
  </section>;
}

function Breakdown({ data, libraryId }: { data: LibraryAdminCollectionStats; libraryId: string }) {
  const { t, formatNumber } = useI18n();
  const books = data.libraries.reduce((sum, row) => sum + row.books, 0);
  const resources = data.formats.reduce((sum, row) => sum + row.count, 0);
  const slices = data.formats.map((item, i) => ({ value: item.count, color: palette[i % palette.length] }));
  return <>
    <div className={metricGrid}>
      <Metric label="图书总数" value={formatNumber(books)} icon={<LibraryBig size={18} />} href={catalogHref('books', { libraryId })} />
      <Metric label="可读资源" value={formatNumber(resources)} icon={<BookOpen size={18} />} href={catalogHref('resources', { libraryId, state: 'readable' })} />
      <Metric label="作者" value={formatNumber(data.authors.total)} icon={<UsersRound size={18} />} href={catalogHref('authors', { libraryId })} />
      <Metric label="系列" value={formatNumber(data.series.total)} icon={<Layers size={18} />} href={catalogHref('series', { libraryId })} />
    </div>
    {!books ? <Empty label="当前范围内没有图书" /> :
      <div className="grid items-start gap-4 xl:grid-cols-[1.1fr_1fr]">
        <Rankings data={data} libraryId={libraryId} />
        <div className="min-w-0 space-y-4">
          <section className={chartCard}>
            <h2 className={chartHeading}>{t('资源格式')}</h2>
            {resources ? <div className="mt-4 flex flex-wrap items-center justify-center gap-x-6 gap-y-3">
              <Ring slices={slices} label="格式种类" value={formatNumber(slices.length)} />
              <ul className="min-w-0 flex-1 basis-40">
                {data.formats.map(({ format, count }, index) => (
                  <li key={format}>
                    <Link prefetch={false} href={catalogHref('resources', { libraryId, format, state: 'readable' })}
                      className={chartLink + ' -mx-1.5 flex min-h-11 items-center gap-2 px-1.5 text-sm tabular-nums'}>
                      <span aria-hidden="true" className="size-2.5 shrink-0 rounded-full" style={{ background: slices[index].color }} />
                      <span data-i18n-skip className="min-w-0 flex-1 break-all font-medium">{format}</span>
                      <span>{formatNumber(count)}</span>
                      <span className="min-w-14 text-right text-[#706A64]"><Share value={count / resources} /></span>
                    </Link>
                  </li>
                ))}
              </ul>
            </div> : <Empty label="暂无可读资源" />}
          </section>
          <section className={chartCard}>
            <h2 className={chartHeading}>{t('书库分布')}</h2>
            <ul className="mt-2 max-h-80 overflow-y-auto">
              {data.libraries.map((library, index) => (
                <li key={library.id}>
                  <Link className={chartLink + ' block py-3'} href={catalogHref('books', { libraryId: library.id })} prefetch={false}>
                    <div className="mb-2 flex items-center gap-3 text-sm tabular-nums">
                      <span className="min-w-0 flex-1 break-all font-medium" data-i18n-skip>{library.name}</span>
                      <span>{formatNumber(library.books)}</span>
                      <span className="min-w-14 text-right text-[#706A64]"><Share value={library.books / books} /></span>
                    </div>
                    <Bar share={library.books / books} color={palette[index % palette.length]} />
                  </Link>
                </li>
              ))}
            </ul>
          </section>
        </div>
      </div>}
    <p className={chartNote}>{t('图书按书目计数。一本书可以有多个可读资源，也可以关联多位作者和多个标签。')}</p>
  </>;
}

export function CollectionStats({ libraryId }: { libraryId: string }) {
  const { t } = useI18n();
  const query = useAdminQuery(useCallback((signal) => fetchStats(signal, libraryId), [libraryId]));
  return <AnalyticsFrame query={query} libraryId={libraryId} title="藏书统计" scopeHref={(id) => catalogHref('stats', { libraryId: id })}
    report={(data) => [
      [t('统计维度'), t('名称'), t('数量')],
      ...data.libraries.map((row) => [t('书库'), row.name, String(row.books)]),
      ...data.formats.map((row) => [t('资源格式'), row.format, String(row.count)]),
      ...rankings.flatMap((key) => [
        [t(names[key].label), t('总数'), String(data[key].total)],
        ...data[key].top.map((row) => [t(names[key].label), row.name, String(row.books)])
      ])
    ]}>
    {(data) => <Breakdown data={data} libraryId={libraryId} />}
  </AnalyticsFrame>;
}
