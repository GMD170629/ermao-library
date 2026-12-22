'use client';

import { Check, History, RefreshCw, Undo2 } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { Button } from '@/components/ui/button';
import { useToast } from '@/components/ui/feedback';
import { Select } from '@/components/ui/select';
import type { LibraryAdminOperation } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { fetchHistory, maintenancePageSize, undoOperation, type OperationStatus } from '../api/admin-maintenance';
import { catalogHref, commonFilters } from '../model/admin-catalog';
import { actionLink, PagedPanel, QueryState, subtle } from './admin-controls';
import { AdminDialog } from './admin-dialog';
import { metadata, SearchField } from './catalog-controls';
import { useAdminQuery } from './use-admin-query';

const labels = new Map([
  ['BULK_UPDATE_METADATA', '批量更新元数据'], ['BULK_FIND_REPLACE', '查找替换'],
  ['BULK_BOOK_COVERS', '批量处理封面'], ['BULK_SHELF_MEMBERSHIP', '调整书架'],
  ['BULK_READING_STATUS', '更新阅读状态'], ['MERGE_FACETS', '合并元数据'],
  ['RENAME_FACET', '重命名元数据'], ['DELETE_FACET', '删除元数据'],
  ['MOVE_FILES', '移动文件'], ['DELETE_FILES', '删除文件'], ['UPDATE_METADATA', '更新元数据'],
  ['WRITE_STANDARD_METADATA', '写入元数据'], ['TRASH_BOOKS', '移入回收站'], ['RESTORE_BOOKS', '恢复图书'],
  ['REPAIR_SEARCH_INDEX', '修复搜索索引']
]);
const statuses = [
  { value: 'all', label: '全部状态' }, { value: 'available', label: '可撤销' },
  { value: 'undone', label: '已撤销' }, { value: 'closed', label: '不可撤销' }
] as const;

function HistoryRow({ entry, onUndo }: { entry: LibraryAdminOperation; onUndo: () => void }) {
  const { t, formatDateTime } = useI18n();
  const { actor, createdAt, undoneAt, expiresAt, status } = entry;
  const summary = entry.moveId ? entry.summary :
    entry.summary === '已移动图书文件 / Book files moved' ? t('已移动图书文件') : t(entry.summary);
  const format = (value: string) => formatDateTime(value, { dateStyle: 'medium', timeStyle: 'short' });
  return <li className="flex flex-wrap items-start gap-x-3 gap-y-2 px-3 py-4 sm:px-5">
    <span className="hidden size-10 shrink-0 items-center justify-center rounded-xl bg-[#F7F4F0] text-[#876A58] sm:flex" aria-hidden="true">
      {status === 'undone' ? <Check size={18} /> : <History size={18} />}
    </span>
    <div className="min-w-0 flex-[1_1_10rem]">
      <div className="flex flex-wrap items-center gap-2">
        <span className="break-all text-[15px] font-semibold">{t(labels.get(entry.action) ?? entry.action)}</span>
        <span className={'rounded-md px-2 py-0.5 text-xs ' + (status === 'available' ? 'bg-[#E9F3EF] text-[#366A55]' : 'bg-[#F5F3F0] text-[#706A64]')}>
          {t(status === 'available' ? '可撤销' : status === 'undone' ? '已撤销' : '不可撤销')}
        </span>
      </div>
      <p className={subtle + ' mt-1 [overflow-wrap:anywhere]'} data-i18n-skip>{summary}</p>
      <div className={metadata + ' mt-1 flex flex-wrap gap-x-3'}>
        {actor && <span className="break-all" data-i18n-skip>{actor}</span>}
        <time dateTime={createdAt}>{format(createdAt)}</time>
        {status === 'available' && expiresAt && <span>{t('可撤销至 {time}', { time: format(expiresAt) })}</span>}
        {status === 'undone' && undoneAt && <span>{t('撤销于 {time}', { time: format(undoneAt) })}</span>}
      </div>
    </div>
    {entry.moveId && <Link className={actionLink + ' min-h-11'}
      href={catalogHref('tasks', { view: 'moves', operationId: entry.moveId })}>{t('查看移动任务')}</Link>}
    {entry.action === 'TRASH_BOOKS' && <Link className={actionLink + ' min-h-11'} href={catalogHref('trash')}>{t('查看回收站')}</Link>}
    {status === 'available' && <Button variant="secondary" icon={Undo2} onClick={onUndo}>撤销</Button>}
  </li>;
}

export function HistoryPanel() {
  const { t, formatNumber } = useI18n();
  const router = useRouter();
  const toast = useToast();
  const params = useSearchParams();
  const { p, search } = commonFilters(params);
  const action = (params.get('action') ?? '').slice(0, 191);
  const status: OperationStatus = statuses.find((item) => item.value === params.get('status'))?.value ?? 'all';
  const [undo, setUndo] = useState<LibraryAdminOperation | null>(null);
  const query = useAdminQuery(useCallback((signal: AbortSignal) => fetchHistory(search, action, status, p, signal),
    [search, action, status, p]), undefined, 'actions');
  const { data } = query;
  const actions = new Set((data || query.previousInScope)?.actions ?? []);
  if (action) actions.add(action);
  const filters = { search, action, status: status === 'all' ? '' : status };
  const href = (page: number) => catalogHref('history', { ...filters, p: page });
  function change(values: Partial<typeof filters>) {
    router.push(catalogHref('history', { ...filters, ...values }), { scroll: false });
  }
  return <>
    <div className="grid grid-cols-[minmax(0,1fr)_minmax(0,1fr)_auto] items-center gap-2 sm:flex sm:flex-wrap">
      <SearchField key={search} value={search} label="搜索操作摘要或操作人" onSubmit={(value) => change({ search: value })} />
      <Select ariaLabel={t('操作类型')} value={action} onChange={(value) => change({ action: value })}
        className="min-w-0 sm:w-44" options={[{ value: '', label: '全部操作' },
          ...Array.from(actions, (value) => ({ value, label: labels.get(value) ?? value }))]} />
      <Select<OperationStatus> ariaLabel={t('操作状态')} value={status} className="min-w-0 sm:w-36"
        onChange={(value) => change({ status: value === 'all' ? '' : value })} options={[...statuses]} />
      <Button variant="secondary" icon={RefreshCw} loading={data === undefined} className="w-11 !px-0"
        onClick={query.refresh} title={t('刷新')} aria-label={t('刷新')} />
    </div>
    <div className="flex flex-wrap items-center justify-between gap-2">
      <p className={subtle}>{t(data?.ownOnly ? '仅展示你在图书管理中产生的操作记录。' : '记录图书批量操作、元数据变更、索引修复和回收站操作。')}</p>
      {data && <span className={subtle}>{t('共 {count} 项', { count: formatNumber(data.total) })}</span>}
    </div>
    {!data ? <QueryState failed={data === null} retry={query.refresh} message="读取操作历史失败" /> :
      <PagedPanel pageSize={maintenancePageSize} page={p} href={href} total={data.total}
        empty={search || action || status !== 'all' ? '没有符合条件的操作' : '暂无操作记录'}>
        <ul className="divide-y divide-[#F0ECE7]">
          {data.items.map((entry) => <HistoryRow entry={entry} onUndo={() => setUndo(entry)} key={entry.id} />)}
        </ul>
      </PagedPanel>}
    {undo && <AdminDialog title="撤销操作" confirm="确认撤销" onClose={() => setUndo(null)}
      onApply={(signal) => undoOperation(undo.id, signal)}
      onDone={() => {
        toast.success('操作已撤销');
        setUndo(null);
        if (p > 1 && status === 'available' && data?.items.length === 1) router.replace(href(p - 1), { scroll: false });
        else query.refresh();
      }}>
      <p className="break-words font-medium" data-i18n-skip>{t(undo.summary)}</p>
      <p className={subtle}>{t('将恢复操作前的元数据，可能覆盖之后的编辑。请确认没有需要保留的新修改。')}</p>
    </AdminDialog>}
  </>;
}
