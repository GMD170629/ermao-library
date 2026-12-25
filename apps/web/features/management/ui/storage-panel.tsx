'use client';

import { ArrowUpRight, Database, FileStack, HardDrive, HardDriveDownload } from 'lucide-react';
import Link from 'next/link';
import type { LibraryAdminStorage } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { useStorageManagement } from '../../settings/public';
import { ApplicationStorage } from './application-storage';
import { catalogHref } from '../model/admin-catalog';
import { fetchLibraryStorage } from '../api/admin-overview';
import { useAdminQuery } from './use-admin-query';
import { fileSize } from '../model/admin-overview';
import { actionLink, Metric, NoLibraries, panel, QueryState, Share, subtle, Toolbar } from './admin-controls';

function LibrarySpace({ row, total }: { row: LibraryAdminStorage; total: number }) {
  const { t, locale, formatNumber } = useI18n();
  const share = total ? row.sizeBytes / total : 0;
  const disk = row.disk;
  const capacity = disk && disk.totalBytes > 0 ? disk.freeBytes / disk.totalBytes : null;
  return (
    <li className="grid items-center gap-5 py-6 md:grid-cols-[1fr_1.1fr_1.45fr] md:gap-8">
      <div className="min-w-0">
        <Link prefetch={false} href={catalogHref('resources', { libraryId: row.id })} className="inline-flex max-w-full items-center gap-1 font-semibold hover:text-[#BC3D21]">
          <span className="break-all" data-i18n-skip>{row.name}</span><ArrowUpRight size={15} className="shrink-0" />
        </Link>
        <p className={'mt-1 ' + subtle}>{t('{count} 个文件', { count: formatNumber(row.files) })}</p>
      </div>
      <div>
        <div className="mb-2 flex flex-wrap items-baseline justify-between gap-2 text-sm tabular-nums">
          <strong className="text-base font-semibold">{fileSize(row.sizeBytes, locale)}</strong>
          <span className="text-[#706A64]"><Share value={share} /></span>
        </div>
        <div aria-hidden="true" className="h-2 overflow-hidden rounded-full bg-[#F3F1EE]">
          <div className="h-full rounded-full bg-[#EC6643]" style={{ width: `${share * 100}%` }} />
        </div>
      </div>
      {disk && capacity !== null ? <div>
        <div className="mb-2 flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 text-sm tabular-nums">
          <span className={capacity < 0.1 ? 'font-semibold text-red-700' : 'font-medium'}>{t('可用 {size}', { size: fileSize(disk.freeBytes, locale) })}</span>
          <span className="text-[#706A64]">{t('共 {size}', { size: fileSize(disk.totalBytes, locale) })}</span>
        </div>
        <div aria-hidden="true" className="h-2 overflow-hidden rounded-full bg-[#F3F1EE]">
          <div className={capacity < 0.1 ? 'h-full rounded-full bg-red-600' : 'h-full rounded-full bg-[#588875]'} style={{ width: `${capacity * 100}%` }} />
        </div>
        {capacity < 0.1 && <p className="mt-2 text-xs text-red-700">{t('剩余空间不足 10%')}</p>}
      </div> : <p className="text-sm text-[#996014]">{t('无法读取磁盘容量')}</p>}
    </li>
  );
}

export function StoragePanel() {
  const query = useAdminQuery(fetchLibraryStorage);
  const storage = useStorageManagement();
  const { t, locale, formatNumber } = useI18n();
  const rows = query.data;
  const bytes = rows?.reduce((sum, row) => sum + row.sizeBytes, 0) ?? 0;
  return <>
    <Toolbar query={{ ...query, refresh: () => { query.refresh(); void storage.refresh(); } }} refreshing={storage.loading}>
      <a href="#application-storage" className={actionLink + ' min-h-11'}>
        <Database size={17} />{t('系统目录与清理')}
      </a>
    </Toolbar>
    {!rows ? <QueryState message="读取数据分析失败" failed={rows === null} retry={query.refresh} /> : !rows.length ? <NoLibraries /> : <>
      <div className="grid gap-3 sm:grid-cols-3">
        <Metric label="原文件占用" icon={<HardDrive size={18} />} value={fileSize(bytes, locale)} />
        <Metric label="原文件数量" icon={<FileStack size={18} />} value={formatNumber(rows.reduce((sum, row) => sum + row.files, 0))} />
        <Metric label="可读取容量的书库" icon={<HardDriveDownload size={18} />}
          value={`${formatNumber(rows.filter((row) => row.disk && row.disk.totalBytes > 0).length)} / ${formatNumber(rows.length)}`} />
      </div>
      <section className={panel + ' px-5 pt-5 sm:px-6 sm:pt-6'}>
        <h2 className="text-lg font-semibold">{t('各书库存储占用')}</h2>
        <div className="mt-5 hidden grid-cols-[1fr_1.1fr_1.45fr] gap-8 border-b border-[#EFEAE5] pb-3 text-sm text-[#706A64] md:grid">
          <span>{t('书库')}</span><span>{t('原文件占比')}</span><span>{t('所在磁盘可用空间')}</span>
        </div>
        <ul className="divide-y divide-[#EFEAE5]">
          {rows.map((row) => <LibrarySpace key={row.id} row={row} total={bytes} />)}
        </ul>
      </section>
      <p className={subtle}>{t('按最近扫描记录汇总已导入的原文件，同一路径仅计一次。多个书库可能共用磁盘，可用空间不能相加。')}</p>
    </>}
    <ApplicationStorage storage={storage} onCleared={query.refresh} />
  </>;
}
