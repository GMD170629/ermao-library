'use client';

import { CalendarDays, ChartNoAxesCombined, GitCompareArrows, LibraryBig } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useCallback, useState } from 'react';
import { cn } from '@/components/ui/cn';
import { Select } from '@/components/ui/select';
import type { LibraryAdminCollectionTrend } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { fetchTrends } from '../api/admin-analytics';
import { periods, trendSummary, type AnalyticsFilters, type Period } from '../model/admin-analytics';
import { catalogHref } from '../model/admin-catalog';
import { Metric, palette } from './admin-controls';
import { AnalysisBook, AnalyticsFrame, chartCard, chartHeading, chartNote, DetailList, metricGrid, Segments } from './analytics-controls';
import { useAdminQuery } from './use-admin-query';

const displayModes = [
  { value: 'added', label: '新增' }, { value: 'cumulative', label: '累计' }
] as const;
type DisplayMode = typeof displayModes[number]['value'];

function axis(maximum: number) {
  const unit = Math.pow(10, Math.floor(Math.log10(Math.max(1, maximum / 4))));
  const step = Math.ceil(maximum / (4 * unit)) * unit || 1;
  return Array.from({ length: Math.min(4, Math.ceil(maximum / step)) || 1 }, (_, index) => step * (index + 1));
}

function usePeriodLabel(period: Period) {
  const { formatDate } = useI18n();
  return (value: string, short = false) => formatDate(value, {
    timeZone: 'UTC', year: short ? undefined : 'numeric',
    month: period === '12m' || !short ? 'short' : 'numeric', day: period === '12m' ? undefined : 'numeric'
  });
}

function TrendChart({ data, period, mode, changeMode, select }: {
  data: LibraryAdminCollectionTrend; period: Period; mode: DisplayMode;
  changeMode: (value: DisplayMode) => void; select: (bucket: string) => void;
}) {
  const { t, formatNumber } = useI18n();
  const [hover, setHover] = useState('');
  const date = usePeriodLabel(period);
  const { points, selected } = data;
  const last = points.length - 1;
  const active = points.find((item) => item.start === (hover || selected)) ?? points[last];
  const ticks = axis(Math.max(...points.map((item) => item[mode])));
  const scale = ticks[ticks.length - 1];
  const added = mode === 'added';
  const describe = (item: typeof active) => t('{date} · 新增 {added} 本 · 累计 {total} 本', {
    date: date(item.start), added: formatNumber(item.added), total: formatNumber(item.cumulative)
  });

  return <section className={chartCard} aria-label={t('入库趋势')}>
    <div className="flex flex-wrap items-center justify-between gap-3">
      <h2 className={chartHeading}>{t('入库趋势')}</h2>
      <Segments label="趋势指标" value={mode} options={displayModes} onChange={changeMode} />
    </div>
    <div className="mt-3 flex flex-wrap items-center justify-between gap-x-4 gap-y-1">
      <span className="text-sm font-medium tabular-nums" aria-live="polite">{describe(active)}</span>
      <span className={chartNote}>{t('上期入库 {count} 本', { count: formatNumber(data.previous) })}</span>
    </div>
    <div className="mt-7 grid grid-cols-[auto_1fr] gap-x-2 gap-y-2 text-[11px] tabular-nums text-[#706A64] sm:gap-x-4 sm:text-xs">
      <div className="relative h-44 sm:h-52" aria-hidden="true">
        <span className="invisible">{formatNumber(scale)}</span>
        {[0, ...ticks].map((n) => <span key={n} className="absolute right-0 translate-y-1/2"
          style={{ bottom: (n / scale * 100) + '%' }}>{formatNumber(n)}</span>)}
      </div>
      <div className="relative flex h-44 border-b border-[#EAE4DE] sm:h-52" onMouseLeave={() => setHover('')}>
        {ticks.map((n) => <div key={n} aria-hidden="true" className="absolute inset-x-0 border-t border-dashed border-[#EAE4DE]"
          style={{ bottom: (n / scale * 100) + '%' }} />)}
        {points.map((item) => {
          const current = active.start === item.start;
          const pressed = selected === item.start;
          return <button type="button" key={item.start} aria-label={describe(item)} aria-pressed={pressed}
            onMouseEnter={() => setHover(item.start)} onFocus={() => setHover(item.start)} onBlur={() => setHover('')}
            onClick={() => select(pressed ? '' : item.start)}
            className={cn('relative flex min-w-0 flex-1 items-end justify-center rounded-t-lg focus-visible:z-10 focus-visible:outline-2 focus-visible:outline-[#BC3D21]',
              (pressed || current) && 'bg-[#F9F4EF]')}>
            <span aria-hidden="true" className="w-[69%] max-w-14 rounded-t-md"
              style={{
                height: item[mode] ? (item[mode] / scale * 100) + '%' : 2,
                minHeight: 2,
                background: !item[mode] ? '#E3DDD5' : added ? (current ? palette[0] : '#F5A188') : (current ? '#436F60' : '#81A696')
              }} />
          </button>;
        })}
      </div>
      <div aria-hidden="true" className="relative col-start-2 h-4">
        {points.map((point, index) => {
          const tick = Math.round(index * 6 / last);
          if (Math.round(tick * last / 6) !== index) return null;
          return <span key={point.start} className={cn('absolute whitespace-nowrap', tick % 2 === 1 && 'max-sm:hidden',
            index === 0 ? 'left-0' : index === last ? 'right-0' : '-translate-x-1/2')}
            style={index > 0 && index < last ? { left: ((index + 0.5) / points.length * 100) + '%' } : undefined}>
            {date(point.start, true)}
          </span>;
        })}
      </div>
    </div>
    <p className={chartNote + ' mt-4'}>{t('选择图表中的日期查看入库明细。仅统计当前仍在书库中的图书，按本地时间归类。')}</p>
  </section>;
}

export function CollectionTrends({ libraryId, period, bucket, p }: AnalyticsFilters) {
  const { t, formatNumber, formatDateTime } = useI18n();
  const router = useRouter();
  const date = usePeriodLabel(period);
  const [mode, setMode] = useState<DisplayMode>('added');
  const query = useAdminQuery(useCallback((signal) => fetchTrends(signal, libraryId, period, bucket, p), [libraryId, period, bucket, p]),
    undefined, JSON.stringify([libraryId, period]));
  const href = (target: string, page = 1) => catalogHref('trends', { libraryId, period, bucket: target, p: page });
  const select = (target: string) => router.push(href(target), { scroll: false });
  const monthly = period === '12m';
  return <AnalyticsFrame query={query} libraryId={libraryId} title="收藏趋势"
    scopeHref={(id) => catalogHref('trends', { libraryId: id, period })}
    toolbar={<Segments label="时间范围" value={period} options={periods}
      onChange={(value) => router.push(catalogHref('trends', { libraryId, period: value }), { scroll: false })} />}
    report={(data) => [
      [t(monthly ? '月份' : '日期'), t('新增图书'), t('累计藏书')],
      ...data.points.map((row) => [monthly ? row.start.slice(0, 7) : row.start, String(row.added), String(row.cumulative)])
    ]}>
    {(report, loading) => {
      const data = loading ? { ...report, selected: bucket || null } : report;
      const { added, difference, peak, active, matching } = trendSummary(data);
      return <>
        <div className={metricGrid}>
          <Metric label="本期入库" value={formatNumber(added)} icon={<LibraryBig size={18} />} />
          <Metric label="较上期增减" value={formatNumber(difference, { signDisplay: 'exceptZero' })} icon={<GitCompareArrows size={18} />} />
          <Metric label={monthly ? '有入库的月份' : '有入库的天数'} value={formatNumber(active) + ' / ' + formatNumber(data.points.length)}
            icon={<CalendarDays size={18} />} />
          <Metric label={monthly ? '单月最高' : '单日最高'} value={formatNumber(peak)} icon={<ChartNoAxesCombined size={18} />} />
        </div>
        <TrendChart data={data} period={period} mode={mode} changeMode={setMode} select={select} />
        <DetailList loading={loading} title="入库明细" empty="所选时间内没有新增图书" count={matching}
          page={p} href={(page) => href(data.selected || '', page)}
          controls={<Select ariaLabel={t('筛选入库时间')} value={data.selected || ''} onChange={select}
            className="!min-w-0 w-full sm:w-56" menuWidth={240}
            options={[{ value: '', label: '本期全部' }, ...data.points.slice().reverse().map((row) => ({
              value: row.start, label: date(row.start) + ' · ' + formatNumber(row.added), translate: false
            }))]} />}>
          {data.items.map((item) => <AnalysisBook key={item.id} book={item}>
            <time className={chartNote + ' tabular-nums'} dateTime={item.addedAt}>{formatDateTime(item.addedAt)}</time>
          </AnalysisBook>)}
        </DetailList>
      </>;
    }}
  </AnalyticsFrame>;
}
