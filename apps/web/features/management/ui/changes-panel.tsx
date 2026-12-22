'use client';

import { BookPlus, ChevronRight, PencilLine, ScanLine, TriangleAlert } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback } from 'react';
import { Select } from '@/components/ui/select';
import type { LibraryAdminChange } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { taskHref } from '../model/admin-import';
import { authorDisplayLabel } from '@/types/book';
import { fetchChanges } from '../api/admin-overview';
import { useAdminQuery } from './use-admin-query';
import { catalogHref } from '../model/admin-catalog';
import { overviewFilters } from '../model/admin-overview';
import { Empty, LibraryPicker, Pager, panel, QueryState, subtle, Toolbar } from './admin-controls';

const events = {
  added: { label: '新书入库', icon: BookPlus, color: 'bg-[#EAF4ED] text-[#326B4E]' },
  metadata: { label: '图书信息更新', icon: PencilLine, color: 'bg-[#FCE6DF] text-[#AB3D22]' },
  scanned: { label: '扫描完成', icon: ScanLine, color: 'bg-[#EAF0F6] text-[#4A6383]' },
  scan_failed: { label: '扫描失败', icon: TriangleAlert, color: 'bg-red-50 text-red-700' }
};

function ChangeRow({ row, libraryId }: { row: LibraryAdminChange; libraryId: string }) {
  const { formatDateTime, t } = useI18n();
  const { label, icon: Icon, color } = events[row.kind];
  const author = authorDisplayLabel(row.author);
  const isBook = row.kind === 'added' || row.kind === 'metadata';
  const href = isBook ? `/books/${encodeURIComponent(row.id)}` : taskHref(row.id, libraryId);
  return <li>
    <Link href={href} prefetch={false} className="flex items-center gap-3 px-4 py-4 hover:bg-[#FBF8F5] sm:gap-4 sm:px-6">
      <span className={'shrink-0 rounded-xl p-2.5 ' + color}><Icon size={19} aria-hidden="true" /></span>
      <div className="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-x-6 gap-y-1">
        <div className="min-w-0">
          <div className="break-all font-medium" data-i18n-skip>{isBook ? row.title || t('未命名图书') : row.libraryName}</div>
          <div className="mt-1 flex flex-wrap gap-x-2 break-all text-sm text-[#706A64]">
            <span>{t(label)}</span>
            {author && <span data-i18n-skip>· {author}</span>}
            {isBook && <span data-i18n-skip>· {row.libraryName}</span>}
          </div>
        </div>
        <time dateTime={row.at} className="text-xs tabular-nums text-[#706A64] sm:text-sm">{formatDateTime(row.at)}</time>
      </div>
      <ChevronRight size={17} className="shrink-0 text-[#938D86]" aria-hidden="true" />
    </Link>
  </li>;
}

export function ChangesPanel() {
  const { t } = useI18n();
  const router = useRouter();
  const { libraryId, kind, days, page } = overviewFilters(useSearchParams());
  const query = useAdminQuery(useCallback(
    (signal) => fetchChanges(signal, libraryId, kind, days, page), [libraryId, kind, days, page]
  ));
  const change = (patch: Record<string, string>) => {
    router.push(catalogHref('changes', { libraryId, kind, days, ...patch }), { scroll: false });
  };
  const { data } = query;

  return <>
    <Toolbar query={query}>
      <div className="grid w-full min-w-0 grid-cols-2 gap-2 sm:flex sm:w-auto sm:flex-wrap">
        <LibraryPicker key={query.refreshKey} value={libraryId} onChange={(value) => change({ libraryId: value })} />
        <Select ariaLabel={t('变化类型')} className="w-full !min-w-0 sm:w-44" menuWidth={190}
          value={kind} onChange={(value) => change({ kind: value })}
          options={[
            { value: 'all', label: '全部变化' }, { value: 'added', label: '新书入库' },
            { value: 'metadata', label: '图书信息更新' }, { value: 'scan', label: '书库扫描' }
          ]} />
        <Select ariaLabel={t('时间范围')} className="w-full !min-w-0 sm:w-40" menuWidth={168}
          value={days} onChange={(value) => change({ days: value })}
          options={[{ value: '7', label: '近 7 天' }, { value: '30', label: '近 30 天' }, { value: '0', label: '全部时间' }]} />
      </div>
    </Toolbar>
    {!data ? <QueryState failed={data === null} retry={query.refresh} /> : (
      <section aria-label={t('最近变化')} className={panel + ' overflow-hidden'}>
        {data.items.length ? (
          <ul className="divide-y divide-[#EFEAE5]">
            {data.items.map((row) => <ChangeRow key={`${row.kind}-${row.id}`} row={row} libraryId={libraryId} />)}
          </ul>
        ) : <Empty label="当前范围内没有变化记录" />}
        <Pager page={page} more={data.hasMore} href={(p) => catalogHref('changes', { libraryId, kind, days, p })} />
      </section>
    )}
    <p className={subtle}>{t('显示现有图书的入库时间、最近一次信息更新和已结束的扫描。信息更新包含自动整理。')}</p>
  </>;
}
