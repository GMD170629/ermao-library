'use client';

import { ArrowLeft, FolderOpen } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import type { LibraryAdminMove, LibraryAdminMoves } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { ManagementError } from '@/lib/management-api';
import { cancelMove, fetchMoves } from '../api/admin-import';
import { catalogHref, commonFilters } from '../model/admin-catalog';
import { folderHref, moveLabels, moveProblem, moving } from '../model/admin-import';
import { actionLink, Empty, LibraryPicker, Pager, panel, QueryState, subtle, Toolbar } from './admin-controls';
import { AdminDialog } from './admin-dialog';
import { metadata } from './catalog-controls';
import { MovePath } from './folder-move';
import { useAdminQuery } from './use-admin-query';

function pollWhileActive(data: LibraryAdminMoves) {
  return data.items.some((item) => moving(item.status)) ? 2500 : 0;
}

function stateLabel(item: LibraryAdminMove) {
  if (item.cancelRequested && moving(item.status)) return '正在取消';
  return Object.entries(moveLabels).find(([key]) => key === item.status)?.[1] || '状态未知';
}

export function ImportMoves() {
  const params = useSearchParams();
  const { libraryId, p } = commonFilters(params);
  const operationId = params.get('operationId') || '';
  const { t, formatDateTime } = useI18n();
  const router = useRouter();
  const [cancel, setCancel] = useState<LibraryAdminMove>();
  const query = useAdminQuery(useCallback((signal) =>
    fetchMoves(signal, libraryId, operationId, p), [libraryId, operationId, p]), pollWhileActive);
  const { data } = query;
  const listHref = (id: string, page = 1) => catalogHref('tasks', { view: 'moves', libraryId: id, p: page });

  return <>
    <Toolbar query={query}>
      {operationId ? <Link href={listHref(libraryId)} className={actionLink + ' min-h-11'}><ArrowLeft size={15} />{t('我的移动记录')}</Link> :
        <LibraryPicker value={libraryId} onChange={(value) => router.push(listHref(value), { scroll: false })} />}
    </Toolbar>
    {!data ? <QueryState failed={data === null} retry={query.refresh} message="读取移动记录失败" /> :
      <section className={panel}>
        {!data.items.length ? <Empty label={operationId ? '找不到该移动任务' : '暂无移动记录'}>
          <Link href={folderHref(libraryId)} className={actionLink}>{t('目录整理')}</Link>
        </Empty> : <ul className="divide-y divide-[#EFEAE5]">
          {data.items.map((item) => {
            const active = moving(item.status);
            const issue = ['RECOVERY_REQUIRED', 'PARTIAL', 'FAILED'].includes(item.status);
            return <li key={item.id} className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2 px-4 py-4 sm:px-5">
              <div className="min-w-0 flex-[1_1_22rem]">
                <div className="mb-2 flex flex-wrap items-center gap-x-3 gap-y-1.5">
                  <span role="status" className={cn('rounded-lg px-2 py-1 text-xs font-medium leading-5',
                    issue ? 'bg-[#FFF0E8] text-[#A53D22]' : item.status === 'COMPLETED' ? 'bg-[#EDF6F0] text-[#226342]' : 'bg-[#F4F1EC] text-[#665F59]')}>
                    {t(stateLabel(item))}
                  </span>
                  <span className={metadata + ' break-all'} data-i18n-skip>{item.libraryName}</span>
                  <span className={metadata}>{formatDateTime(item.createdAtMs)}</span>
                </div>
                <MovePath path={item} />
                {issue && <p className="mt-2 break-all text-sm text-red-700">
                  {t(item.status !== 'FAILED' ? '请核对原件、目标路径和索引状态，确认后再操作。' : moveProblem(item.errorCode || ''))}
                  {item.errorCode && <span className="ml-1 text-xs" data-i18n-skip>{item.errorCode}</span>}
                </p>}
              </div>
              <div className="ml-auto flex flex-wrap items-center gap-3">
                {item.status === 'QUEUED' && !item.cancelRequested &&
                  <Button variant="secondary" onClick={() => setCancel(item)}>取消移动</Button>}
                <Link className={actionLink + ' min-h-11'} href={folderHref(item.libraryId)}>
                  <FolderOpen size={16} />{t('查看目录')}
                </Link>
              </div>
            </li>;
          })}
        </ul>}
        <Pager page={p} more={data.hasMore} href={(page) => listHref(libraryId, page)} />
      </section>}
    <p className={subtle}>{t('仅显示你在管理端提交的移动任务。移动完成后，扫描和导入由书库队列继续处理。')}</p>
    {cancel && <AdminDialog title="取消移动" confirm="确认取消" onClose={() => setCancel(undefined)}
      onApply={(signal) => cancelMove(signal, cancel)}
      describeError={(reason) => reason instanceof ManagementError ? moveProblem(reason.code) : '请刷新后核对任务状态。'}
      onDone={() => { setCancel(undefined); query.refresh(); }}>
      <MovePath path={cancel} />
      <p className={subtle}>{t('仅取消尚未执行的操作，已移动的文件不会自动移回。')}</p>
    </AdminDialog>}
  </>;
}
