'use client';

import { ArrowUp, ChevronRight, File, Folder, FolderInput, FolderSync, History, LibraryBig, RefreshCw } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { Button } from '@/components/ui/button';
import { useToast } from '@/components/ui/feedback';
import { Select } from '@/components/ui/select';
import type { LibraryAdminEntry } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { continueSourceImport, fetchImportLibraries, scanLibrary, type ImportLibrary } from '../../import-tasks/public';
import { fetchFolder } from '../api/admin-import';
import { catalogHref, commonFilters } from '../model/admin-catalog';
import { folderHref, pageSize, taskHref } from '../model/admin-import';
import { fileSize } from '../model/admin-overview';
import { actionLink, Empty, NoLibraries, Pager, panel, QueryState, subtle } from './admin-controls';
import { AdminDialog } from './admin-dialog';
import { iconButton, metadata } from './catalog-controls';
import { MoveDialog } from './folder-move';
import { useAdminQuery } from './use-admin-query';

async function uploadLibraries(signal: AbortSignal) {
  return (await fetchImportLibraries(signal, 'upload')).filter((library) => library.enabled);
}

export function ImportFolders() {
  const params = useSearchParams();
  const router = useRouter();
  const { t } = useI18n();
  const { libraryId, p } = commonFilters(params);
  const parentId = params.get('parentId') || '';
  const query = useAdminQuery(uploadLibraries);
  if (!query.data) return <QueryState failed={query.data === null} retry={query.refresh} message="读取书库失败" />;
  if (!query.data.length) return <NoLibraries />;
  const library = libraryId ? query.data.find((item) => item.id === libraryId) : query.data[0];

  return <>
    <div className="flex flex-wrap items-center justify-between gap-x-5 gap-y-2">
      <Select value={libraryId || query.data[0].id} onChange={(key) => router.push(folderHref(key))}
        ariaLabel={t('选择书库')} placeholder={t('书库不可用')} className="w-full !min-w-0 sm:w-60"
        options={query.data.map(({ id, name }) => ({ value: id, label: name, translate: false }))} />
      <Link href={catalogHref('tasks', { view: 'moves', libraryId: library?.id })} className={actionLink + ' min-h-10'}>
        <History size={16} />{t('我的移动记录')}
      </Link>
    </div>
    {library ? <Directory key={JSON.stringify([library.id, parentId, p])} library={library} parentId={parentId} p={p} /> :
      <Empty label="书库不可用" />}
  </>;
}

function Directory({ library, parentId, p }: { library: ImportLibrary; parentId: string; p: number }) {
  const { locale, t, formatNumber } = useI18n();
  const toast = useToast();
  const router = useRouter();
  const [moving, setMoving] = useState<LibraryAdminEntry>();
  const [scanning, setScanning] = useState(false);
  const libraryId = library.id;
  const query = useAdminQuery(useCallback((signal) => fetchFolder(signal, libraryId, parentId, p), [libraryId, parentId, p]));
  const { data } = query;
  const root = <Link href={folderHref(libraryId)} className={actionLink + ' min-h-10'}><LibraryBig size={16} />{t('书库根目录')}</Link>;
  if (!data) return <>
    {parentId && root}
    <QueryState failed={data === null} retry={query.refresh} message="读取目录失败，请检查书库状态。" />
  </>;
  return <>
    <section className={panel}>
      <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-1 px-4 py-3 sm:px-5">
        <nav aria-label={t('当前位置')} className="flex min-w-0 flex-[1_1_16rem] flex-wrap items-center gap-x-2">
          {parentId ? <>
            {root}<ChevronRight size={14} className="text-[#918880]" aria-hidden="true" />
            <span className="min-w-0 break-all text-sm font-medium" data-i18n-skip>{data.path}</span>
          </> : <span className="inline-flex min-h-10 items-center gap-2 font-semibold"><LibraryBig size={18} />{t('书库根目录')}</span>}
          <span className={metadata}>{t('共 {count} 项', { count: formatNumber(data.total) })}</span>
        </nav>
        <div className="flex flex-wrap items-center gap-x-2">
          {parentId && <Link className={actionLink + ' mr-2 min-h-11'} href={folderHref(libraryId, data.upId ?? '')}>
            <ArrowUp size={15} />{t('上一级')}
          </Link>}
          <Button variant="secondary" icon={FolderSync} className="max-sm:!px-2.5" onClick={() => setScanning(true)}>
            {parentId ? '扫描此目录' : '扫描书库'}
          </Button>
          <button className={iconButton} onClick={query.refresh} aria-label={t('刷新')} title={t('刷新')}><RefreshCw size={17} /></button>
        </div>
      </div>
      {data.items.length ? <ul className="divide-y divide-[#EFEAE5] border-t border-[#EFEAE5]">
        {data.items.map((node) => {
          const directory = node.physicalKind === 'DIRECTORY';
          const normal = node.physicalKind === 'REGULAR_FILE';
          const contents = <>
            <span className={directory ? 'rounded-xl bg-[#FFF0E7] p-2 text-[#C64A26]' : 'rounded-xl bg-[#F4F1ED] p-2 text-[#706A64]'}>
              {directory ? <Folder size={18} /> : <File size={18} />}
            </span>
            <span className="min-w-0 break-all" data-i18n-skip>{node.name}</span>
            {directory && <ChevronRight aria-hidden="true" size={16} className="shrink-0 text-[#918880]" />}
          </>;
          const layout = 'flex min-w-0 items-center gap-2.5 self-stretch break-all text-sm font-medium sm:gap-3 sm:text-[15px]';
          return <li key={node.id} className="grid min-w-0 grid-cols-[minmax(0,1fr)_auto] items-center gap-x-3 gap-y-0.5 px-4 py-3 sm:grid-cols-[minmax(0,1fr)_7rem_auto] sm:px-5">
            {directory ? <Link className={layout + ' min-h-11 hover:text-[#BC3D21]'} prefetch={false}
              href={folderHref(libraryId, node.id)}>{contents}</Link> : <div className={layout}>{contents}</div>}
            <span className={metadata + ' max-sm:pl-11 sm:text-right'}>
              {directory ? t('文件夹') : !normal ? t('特殊文件') : node.observedSizeBytes === null ? '—' : fileSize(node.observedSizeBytes, locale)}
            </span>
            {data.canMove && (normal || directory) && <button type="button" className={actionLink + ' min-h-11 max-sm:col-start-2 max-sm:row-span-2 max-sm:row-start-1 sm:ml-7'}
              aria-label={t('移动或重命名「{name}」', { name: node.name })} onClick={() => setMoving(node)}>
              <FolderInput size={16} />{t('整理')}
            </button>}
          </li>;
        })}
      </ul> : <Empty label={p > 1 ? '本页暂无记录' : '此目录暂无索引记录'} />}
      <Pager page={p} totalPages={Math.ceil(data.total / pageSize)} more={p * pageSize < data.total}
        href={(page) => folderHref(libraryId, parentId, page)} />
    </section>
    <p className={subtle}>{t(data.canMove ? '仅显示已索引的文件和目录。整理支持同库移动和改名，先预览再确认。' : '仅显示已索引的文件和目录。当前服务器不支持移动原件。')}</p>
    {moving && <MoveDialog libraryId={libraryId} libraryName={library.name} path={data.path} node={moving} onClose={() => setMoving(undefined)} />}
    {scanning && <AdminDialog title={parentId ? '扫描此目录' : '扫描书库'} confirm="提交扫描" onClose={() => setScanning(false)}
      onApply={async (signal) => {
        const result = await (parentId ? continueSourceImport(parentId, signal) : scanLibrary(libraryId, signal));
        if (!result.enqueued || !result.taskId || result.libraryId !== libraryId) throw new Error('SCAN_NOT_ACCEPTED');
        return result.taskId;
      }} describeError={() => '提交结果未确认，请先查看任务记录。'}
      onDone={(taskId) => {
        setScanning(false);
        toast.success(t('已提交扫描任务'));
        router.push(taskHref(taskId, libraryId));
      }}>
      <p className="break-all font-medium" data-i18n-skip>{[library.name, data.path].filter(Boolean).join(' / ')}</p>
      <p className={subtle}>{t('扫描会导入新增和变化的文件，也会清理已丢失文件的索引。请先确认挂载正常。')}</p>
    </AdminDialog>}
  </>;
}
