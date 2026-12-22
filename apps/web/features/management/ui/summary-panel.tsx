'use client';

import { ArrowUpRight, BookOpen, ChevronRight, FolderCog, LibraryBig, PlusCircle, Rows3 } from 'lucide-react';
import Link from 'next/link';
import { librarySettings } from '../../settings/navigation';
import type { LibraryAdminSummary } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { taskHref } from '../model/admin-import';
import { catalogHref } from '../model/admin-catalog';
import { organizationModeLabel } from '../../settings/public';
import { fetchLibrarySummary } from '../api/admin-overview';
import { useAdminQuery } from './use-admin-query';
import { resourceTotal, scanLabels, summarizeLibraries } from '../model/admin-overview';
import { actionLink, Metric, NoLibraries, palette, panel, QueryState, Share, subtle, Toolbar } from './admin-controls';


function FormatBreakdown({ formats, resources }: ReturnType<typeof summarizeLibraries>) {
  const { t, formatNumber } = useI18n();
  return (
    <section className={panel + ' self-start p-5 sm:p-6'}>
      <h2 className="text-lg font-semibold">{t('资源格式')}</h2>
      {resources === 0 ? <p className={'mt-5 ' + subtle}>{t('暂无可读资源')}</p> : <>
        <div className="mb-4 mt-6 flex h-3 gap-px overflow-hidden rounded-full" aria-hidden="true">
          {formats.map(([name, count], index) => (
            <span key={name} style={{ flex: count, background: palette[index % palette.length] }} />
          ))}
        </div>
        <ul className="divide-y divide-[#F0ECE7]">
          {formats.map(([name, count], index) => (
            <li key={name} className="flex items-center gap-2.5 py-3 text-sm tabular-nums">
              <span aria-hidden="true" className="size-2.5 shrink-0 rounded-full" style={{ background: palette[index % palette.length] }} />
              <span data-i18n-skip className="min-w-0 flex-1 break-all font-medium">{name}</span>
              <span>{formatNumber(count)}</span>
              <span className="min-w-16 text-right text-[#706A64]"><Share value={count / resources} /></span>
            </li>
          ))}
        </ul>
      </>}
    </section>
  );
}

function SummaryRow({ library }: { library: LibraryAdminSummary }) {
  const { t, formatNumber, formatDateTime } = useI18n();
  const scan = library.scanState;
  return (
    <li className="flex flex-wrap items-center justify-between gap-x-3 gap-y-3 py-5 sm:gap-x-5">
      <div className="min-w-0 flex-1 basis-28 sm:basis-44">
        <Link prefetch={false} href={catalogHref('table', { libraryId: library.id })} className="inline-flex max-w-full items-center gap-1 font-semibold hover:text-[#BC3D21]">
          <span data-i18n-skip className="break-all">{library.name}</span><ChevronRight className="shrink-0" size={16} />
        </Link>
        <div className="mt-1.5 flex flex-wrap items-center gap-x-2 text-xs leading-5 text-[#706A64]">
          <span>{t(organizationModeLabel(library.mode))}</span>
          {!library.enabled && <span className="rounded-md bg-[#F3F1EE] px-1.5">{t('已停用')}</span>}
          <span aria-hidden="true" className="hidden sm:inline">·</span>
          {scan && library.lastScan && library.scanTaskId ? (
            <Link prefetch={false} href={taskHref(library.scanTaskId, library.id)} className={scan === 'FAILED' ? 'text-[#BA1A1A] hover:underline' : 'hover:underline'}>
              {t(scanLabels[scan])} · {formatDateTime(library.lastScan, { dateStyle: 'short' })}
            </Link>
          ) : t('尚未扫描')}
        </div>
      </div>
      <div className="ml-auto grid grid-cols-2 gap-x-2 text-right tabular-nums sm:gap-x-5">
        {([[t('图书'), library.books], [t('可读资源'), resourceTotal(library)]] as const).map(([label, count]) => (
          <div key={label}>
            <div className="text-lg font-semibold">{formatNumber(count)}</div>
            <div className="text-xs text-[#706A64]">{label}</div>
          </div>
        ))}
      </div>
    </li>
  );
}

export function SummaryPanel() {
  const query = useAdminQuery(fetchLibrarySummary);
  const { t, formatNumber } = useI18n();
  const libraries = query.data;
  const totals = libraries && summarizeLibraries(libraries);
  return (
    <>
      <Toolbar query={query}>
        {libraries?.length !== 0 && <Link className={actionLink + ' min-h-11'} href={librarySettings.folders}>
          <FolderCog size={17} /> {t('管理书库来源')} <ArrowUpRight size={15} />
        </Link>}
      </Toolbar>
      {!libraries || !totals ? <QueryState failed={libraries === null} retry={query.refresh} /> :
        !libraries.length ? <NoLibraries /> : <>
          <div className="grid grid-cols-2 gap-3 xl:grid-cols-4">
            <Metric label="书库" icon={<LibraryBig size={18} />} value={formatNumber(libraries.length)} />
            <Metric label="全部图书" icon={<BookOpen size={18} />} value={formatNumber(totals.books)} href={catalogHref('table')} />
            <Metric label="可读资源" icon={<Rows3 size={18} />} value={formatNumber(totals.resources)} />
            <Metric label="近 7 天新增" icon={<PlusCircle size={18} />} value={formatNumber(totals.added)}
              href={catalogHref('changes', { kind: 'added', days: '7' })} />
          </div>
          <div className="grid gap-4 xl:grid-cols-[minmax(0,1.85fr)_minmax(270px,1fr)]">
            <section className={panel + ' px-5 pt-5 sm:px-6 sm:pt-6'}>
              <h2 className="text-lg font-semibold">{t('各书库概况')}</h2>
              <ul className="mt-1 divide-y divide-[var(--visual-color-app-divider)]">
                {libraries.map((row) => <SummaryRow key={row.id} library={row} />)}
              </ul>
            </section>
            <FormatBreakdown {...totals} />
          </div>
          <p className={subtle}>{t('按可见图书统计。分卷书籍计为一本，每个可独立打开的卷册分别计入可读资源。')}</p>
        </>}
    </>
  );
}
