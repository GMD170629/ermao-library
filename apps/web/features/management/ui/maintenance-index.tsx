'use client';

import { ArrowUpRight, BookOpen, CheckCircle2, FileSearch, FolderSync, Loader2, SearchCheck, Wrench } from 'lucide-react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Button } from '@/components/ui/button';
import { useToast } from '@/components/ui/feedback';
import type { LibraryAdminIndex } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { AdminAccessDenied } from '@/lib/management-api';
import { librarySettings, scanSettingsHref } from '../../settings/navigation';
import { loadLibraryScanSettings } from '../../settings/public';
import { useLibraryScan } from '../../import-tasks/public';
import { checkIndex, fetchIndexes, repairIndex } from '../api/admin-maintenance';
import { catalogHref } from '../model/admin-catalog';
import { taskHref } from '../model/admin-import';
import { scanLabels } from '../model/admin-overview';
import { actionLink, LibraryPicker, Metric, NoLibraries, panel, QueryState, subtle, Toolbar } from './admin-controls';
import { AdminDialog } from './admin-dialog';
import { metadata } from './catalog-controls';
import { useAdminQuery } from './use-admin-query';

type Report = Awaited<ReturnType<typeof checkIndex>>;

function SearchCheckControls({ library }: { library: LibraryAdminIndex }) {
  const { t, formatNumber } = useI18n();
  const router = useRouter();
  const toast = useToast();
  const request = useRef<AbortController | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [report, setReport] = useState<Report | null>(null);
  const [failed, setFailed] = useState(false);
  const [confirm, setConfirm] = useState(false);
  useEffect(() => () => request.current?.abort(), []);

  async function inspect() {
    if (request.current) return;
    const controller = new AbortController();
    request.current = controller;
    setReport(null);
    setFailed(false);
    setProgress(0);
    try {
      const result = await checkIndex(library.id, controller.signal, setProgress);
      if (!controller.signal.aborted) setReport(result);
    } catch (error) {
      if (controller.signal.aborted) return;
      if (error instanceof AdminAccessDenied) router.replace('/forbidden');
      setFailed(true);
    } finally {
      if (request.current === controller) request.current = null;
      if (!controller.signal.aborted) setProgress(null);
    }
  }
  return <div className="mt-4 flex flex-wrap items-center justify-between gap-3 border-t border-[#F0ECE7] pt-4">
    <div className="min-w-0 flex-[1_1_12rem]">
      <h4 className="text-sm font-medium">{t('搜索索引')}</h4>
      <div className={metadata + ' mt-1'} role="status">
        {failed ? <span className="text-red-700">{t('索引核对失败，请重试')}</span> :
          progress !== null ? t('已核对 {count} 条', { count: formatNumber(progress) }) :
          report ? <span className={report.staleIds.length ? 'text-amber-800' : 'text-[#397257]'}>
            {t('已核对 {count} 条，异常 {issues} 条', { count: formatNumber(report.checked), issues: formatNumber(report.staleIds.length) })}
          </span> : t('比对在库图书的书名、作者、系列和简介。')}
      </div>
    </div>
    <div className="flex flex-wrap items-center gap-2">
      {progress !== null ?
        <Button variant="secondary" onClick={() => { request.current?.abort(); request.current = null; setProgress(null); }}>停止核对</Button> :
        <Button variant="secondary" icon={SearchCheck} onClick={() => void inspect()}>{report ? '重新核对' : '核对索引'}</Button>}
      {report && report.staleIds.length > 0 && <Button icon={Wrench} onClick={() => setConfirm(true)}>修复异常项</Button>}
    </div>
    {report && confirm && <AdminDialog title="修复搜索索引" confirm="确认修复"
      describeError={() => t('部分索引可能已修复，请重新核对后再试。')}
      onClose={() => setConfirm(false)} onApply={(signal) => repairIndex(library.id, report.staleIds, signal)}
      onDone={(repaired) => {
        setConfirm(false);
        toast.success(t('已修复 {count} 条搜索索引', { count: formatNumber(repaired) }));
        void inspect();
      }}>
      <p className="break-all font-semibold" data-i18n-skip>{library.name}</p>
      <p className={subtle}>{t('将根据当前元数据分批修复 {count} 条异常索引，不会修改图书信息和原文件。', { count: formatNumber(report.staleIds.length) })}</p>
    </AdminDialog>}
  </div>;
}

function IndexCard({ library, refresh }: { library: LibraryAdminIndex; refresh: () => void }) {
  const { t, formatNumber, formatDateTime } = useI18n();
  const { requestScan, scanningIds } = useLibraryScan();
  const { scanState, id, enabled, activeTasks } = library;
  const scanning = scanState === 'QUEUED' || scanState === 'RUNNING';
  return <section className={panel + ' p-4 sm:p-5'}>
    <header className="flex flex-wrap items-start justify-between gap-3">
      <div className="min-w-0 flex-[1_1_10rem]">
        <h3 className="break-words text-lg font-semibold" data-i18n-skip>{library.name}</h3>
        <div className={metadata + ' mt-1 flex flex-wrap gap-x-2'}>
          {!enabled && <span className="rounded-md bg-[#F3F1EE] px-1.5">{t('已停用')}</span>}
          {scanState && library.lastScan ?
            <Link className={scanState === 'FAILED' ? 'text-red-700 hover:underline' : 'hover:underline'} prefetch={false} href={taskHref(library.scanTaskId, id)}>
              {t(scanLabels[scanState])} · {formatDateTime(library.lastScan, { dateStyle: 'medium', timeStyle: 'short' })}
            </Link> : t('尚未扫描')}
        </div>
      </div>
      <Button variant="secondary" icon={FolderSync} disabled={!enabled || scanning} loading={scanningIds.has(id)}
        onClick={() => void requestScan(id, refresh)}>{scanning && scanState ? t(scanLabels[scanState]) : t('立即扫描')}</Button>
    </header>
    <dl className="my-4 grid grid-cols-3 gap-3 rounded-2xl bg-[#FAF8F5] p-3.5 sm:grid-cols-5 sm:px-5">
      {([['图书', library.books], ['已索引文件', library.files], ['可读资源', library.ready],
        ['等待导入', library.pending], ['导入失败', library.failed]] as const).map(([label, value]) => (
        <div key={label}>
          <dt className={metadata}>{t(label)}</dt>
          <dd className={'mt-0.5 break-words text-lg font-semibold tabular-nums ' + (label === '导入失败' && value ? 'text-red-700' : '')}>{formatNumber(value)}</dd>
        </div>
      ))}
    </dl>
    <div className="flex flex-wrap items-center justify-between gap-2">
      <span className={metadata}>{activeTasks ? t('{count} 个任务排队或运行中', { count: formatNumber(activeTasks) }) : t('当前没有排队或运行中的任务')}</span>
      <Link className={actionLink} href={taskHref(null, id)} prefetch={false}>{t('查看任务记录')}<ArrowUpRight size={15} /></Link>
    </div>
    <SearchCheckControls library={library} />
  </section>;
}

function pollIndexes(rows: LibraryAdminIndex[]) {
  return rows.some((row) => row.activeTasks > 0) ? 5000 : 0;
}

export function IndexPanel({ libraryId }: { libraryId: string }) {
  const { t, formatNumber } = useI18n();
  const router = useRouter();
  const query = useAdminQuery(useCallback((signal: AbortSignal) => fetchIndexes(libraryId, signal), [libraryId]), pollIndexes);
  const scan = useAdminQuery(loadLibraryScanSettings);
  const { data } = query;
  const sum = (key: 'books' | 'files' | 'ready' | 'activeTasks') =>
    formatNumber(data?.reduce((n, item) => n + item[key], 0) ?? 0);
  return <>
    <Toolbar query={{ ...query, refresh: () => { query.refresh(); scan.refresh(); } }}>
      <LibraryPicker value={libraryId} onChange={(value) => router.push(catalogHref('index', { libraryId: value }), { scroll: false })} />
    </Toolbar>
    {!data ? <QueryState failed={data === null} retry={query.refresh} message="读取索引状态失败" /> :
      !data.length ? <NoLibraries /> : <>
        <div className="grid grid-cols-2 gap-3 xl:grid-cols-4">
          <Metric label="图书" value={sum('books')} icon={<BookOpen size={17} />} href={catalogHref('table', { libraryId })} />
          <Metric label="已索引文件" value={sum('files')} icon={<FileSearch size={17} />} href={catalogHref('folders', { libraryId })} />
          <Metric label="可读资源" value={sum('ready')} icon={<CheckCircle2 size={17} />} href={catalogHref('resources', { libraryId, state: 'readable' })} />
          <Metric label="排队或运行中" value={sum('activeTasks')} icon={<Loader2 size={17} />} href={taskHref(null, libraryId)} />
        </div>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-lg font-semibold">{t('书库索引状态')}</h2>
            <p className={subtle + ' mt-1'}>
              {scan.data ? <>
                {t(scan.data.watchEnabled ? '实时监听已开启' : '实时监听已关闭')}
                {' · '}{t(scan.data.intervalMinutes ? '每 24 小时扫描一次' : '定时扫描已关闭')}
              </> : t(scan.data === null ? '暂时无法读取自动扫描状态' : '正在读取设置')}
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-x-5">
            <Link className={actionLink + ' min-h-11'} href={scanSettingsHref(libraryId)} prefetch={false}>{t('调整自动扫描')}<ArrowUpRight size={15} /></Link>
            <Link className={actionLink + ' min-h-11'} href={librarySettings.folders}>{t('管理书库来源')}<ArrowUpRight size={15} /></Link>
          </div>
        </div>
        {data.map((library) => <IndexCard key={library.id} library={library} refresh={query.refresh} />)}
      </>}
  </>;
}
