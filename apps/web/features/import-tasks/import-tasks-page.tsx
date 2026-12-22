'use client';

import { AlertTriangle, CheckCircle2, ChevronLeft, ChevronRight, Clock, FileArchive, RefreshCw } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { cn } from '../../components/ui/cn';
import { Badge } from '../../components/ui/badge';
import type { BadgeTone } from '../../components/ui/badge';
import { Button } from '../../components/ui/button';
import { useToast } from '../../components/ui/feedback';
import { I18nText, useI18n } from '../../i18n/provider';
import { importFailureMessage } from '../imports/public';
import { PageTitle } from '../../components/ui/page-title';
import { Select } from '../../components/ui/select';
import {
  reimportTask,
  fetchImportLibraries,
  fetchImportTask,
  fetchImportTasks,
  type ImportLibrary,
  type ImportTaskState,
  type LibraryImportTask
} from './api/client';
import { withBasePath } from '@/lib/base-path';
import { filterQuery, importTaskHref, pageSizes, readImportFilters, type ImportFilters } from './model/import-task-link';

function statusTone(state: ImportTaskState): BadgeTone {
  if (state === 'SUCCEEDED') return 'green';
  if (state === 'FAILED') return 'red';
  if (state === 'RUNNING') return 'amber';
  return 'slate';
}

function statusLabel(task: LibraryImportTask): string {
  return {
    QUEUED: '等待中',
    RUNNING: '导入中',
    SUCCEEDED: '已完成',
    FAILED: '失败'
  }[task.state];
}

function kindLabel(kind: LibraryImportTask['kind']): string {
  return {
    SCAN_LIBRARY: '扫描书库',
    CONTINUE_SOURCE: '扫描来源',
    IMPORT_ASSET: '导入资源资产',
    IMPORT_RESOURCE: '导入阅读资源',
    IDENTIFY_BOOK: '图书信息识别中',
    IMPORT_BOOK: '导入图书'
  }[kind];
}

function roleLabel(role: NonNullable<LibraryImportTask['role']>): string {
  return {
    PRIMARY: '主文件',
    TRACK: '音轨',
    PAGE: '页面',
    SIDECAR: '元数据附属文件',
    SUPPLEMENT: '补充文件'
  }[role];
}

function taskTitle(task: LibraryImportTask): string {
  if (task.kind === 'SCAN_LIBRARY') return task.libraryName ?? task.libraryId;
  if (task.kind === 'CONTINUE_SOURCE') {
    return task.sourceRelativePath ?? task.sourceName ?? task.sourceNodeId ?? task.libraryName ?? task.libraryId;
  }
  return task.sourceRelativePath ?? task.sourceName ?? task.resourceTitle ?? task.resourceId ?? task.sourceNodeId ?? task.libraryName ?? task.libraryId;
}

function taskContext(task: LibraryImportTask): string[] {
  if (task.kind === 'SCAN_LIBRARY') return [];
  if (task.kind === 'CONTINUE_SOURCE') return [task.libraryName].filter((value): value is string => Boolean(value));
  return [task.bookTitle, task.resourceTitle, task.libraryName]
    .filter((value): value is string => Boolean(value))
    .filter((value, index, values) => values.indexOf(value) === index && value !== taskTitle(task));
}

function completionLabel(kind: LibraryImportTask['kind']): string {
  if (kind === 'SCAN_LIBRARY') return '书库扫描完成';
  if (kind === 'CONTINUE_SOURCE') return '来源扫描完成';
  if (kind === 'IDENTIFY_BOOK') return '图书信息更新完成';
  if (kind === 'IMPORT_BOOK') return '图书导入完成';
  return '本项导入完成';
}

function taskDate(value: string | null, locale: string): string {
  if (!value) return '—';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString(locale);
}

export function ImportTasksPage({ embedded = false, taskId, taskLink }: {
  embedded?: boolean;
  taskId?: string;
  taskLink?: (id: string | null, libraryId: string, query: ReturnType<typeof filterQuery>) => string;
}) {
  const { t, locale } = useI18n();
  const toast = useToast();
  const router = useRouter();
  const [libraries, setLibraries] = useState<ImportLibrary[]>([]);
  const params = useSearchParams();
  const [local, setLocal] = useState(() => readImportFilters());
  const filters = useMemo(() => taskLink ? readImportFilters(params) : local, [local, params, taskLink]);
  const { libraryId: selectedLibraryId, keyword, pageSize, p: page, state: stateFilter } = filters;
  const [keywordInput, setKeywordInput] = useState(keyword);
  const taskUrl = (id: string | null) => taskLink?.(id, selectedLibraryId, filterQuery(filters))
    ?? (id ? importTaskHref(id) : '/import-tasks');

  const changeFilters = useCallback((patch: Partial<ImportFilters>) => {
    const next = { ...filters, p: 1, ...patch };
    if (taskLink) {
      // Only the mounted task list needs these filters. Keep the current history entry for Back.
      window.history.replaceState(null, '', withBasePath(taskLink(null, next.libraryId, filterQuery(next))));
    } else {
      setLocal(next);
    }
  }, [filters, taskLink]);
  const [librariesLoading, setLibrariesLoading] = useState(true);
  const [tasks, setTasks] = useState<LibraryImportTask[]>([]);
  const [summary, setSummary] = useState({ queued: 0, running: 0, completed: 0, failed: 0 });
  const [total, setTotal] = useState(0);
  const [totalPages, setTotalPages] = useState(1);
  const [loading, setLoading] = useState(true);
  const [continuingTaskId, setContinuingTaskId] = useState('');
  const [error, setError] = useState('');
  const scoped = Boolean(taskLink);
  const compact = scoped && !taskId;
  const selectStyle = compact ? '!gap-1 !px-3 max-sm:!px-2 max-[375px]:!px-1.5 max-[375px]:!text-xs' : 'h-10';
  const [revision, refresh] = useState(0);
  const requestIdRef = useRef(0);
  const retryRequest = useRef<AbortController | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    retryRequest.current = controller;
    return () => controller.abort();
  }, []);

  useEffect(() => {
    if (taskId) return;
    const controller = new AbortController();
    setLibrariesLoading(true);
    void fetchImportLibraries(controller.signal, scoped ? 'upload' : undefined)
      .then((next) => {
        const enabled = next.filter((library) => library.enabled);
        setLibraries(enabled);
        if (!scoped) setLocal((current) => !current.libraryId || enabled.some((library) => library.id === current.libraryId)
          ? current : { ...current, libraryId: '', p: 1 });
      })
      .catch((reason) => {
        if (controller.signal.aborted) return;
        const message = reason instanceof Error ? reason.message : t('读取书库失败');
        setError(message);
        toast.error(t('读取书库失败'), message);
      })
      .finally(() => {
        if (!controller.signal.aborted) setLibrariesLoading(false);
      });
    return () => controller.abort();
  }, [scoped, t, taskId, toast]);

  useEffect(() => {
    const next = keywordInput.trim();
    if (taskId || keyword === next) return;
    const timer = window.setTimeout(() => changeFilters({ keyword: next }), next ? 300 : 0);
    return () => window.clearTimeout(timer);
  }, [changeFilters, keyword, keywordInput, taskId]);

  const loadTasks = useCallback(async (targetPage: number, signal?: AbortSignal, silent = false) => {
    const requestId = ++requestIdRef.current;
    if (!silent) setLoading(true);
    try {
      if (taskId) {
        const task = await fetchImportTask(taskId, signal);
        if (signal?.aborted || requestId !== requestIdRef.current) return;
        setTasks([task]);
        setSummary({ queued: Number(task.state === 'QUEUED'), running: Number(task.state === 'RUNNING'), completed: 0, failed: 0 });
        setError('');
        return;
      }
      const result = await fetchImportTasks(selectedLibraryId || null, targetPage, pageSize, stateFilter === 'ALL' ? null : stateFilter, signal, keyword);
      if (signal?.aborted || requestId !== requestIdRef.current) return;
      const nextPage = Math.min(result.totalPages, Math.max(1, result.page));
      setTasks(result.tasks);
      setSummary(result.summary);
      setTotal(result.total);
      setTotalPages(result.totalPages);
      if (targetPage !== nextPage) changeFilters({ p: nextPage });
      setError('');
    } catch (reason) {
      if (signal?.aborted || requestId !== requestIdRef.current) return;
      const message = reason instanceof Error ? reason.message : t('读取导入任务失败');
      setTasks([]);
      setTotal(0);
      setSummary({ queued: 0, running: 0, completed: 0, failed: 0 });
      setError(message);
      toast.error(t('读取导入任务失败'), message);
    } finally {
      if (!silent && !signal?.aborted && requestId === requestIdRef.current) setLoading(false);
    }
  }, [changeFilters, keyword, pageSize, selectedLibraryId, stateFilter, t, taskId, toast]);

  useEffect(() => {
    const controller = new AbortController();
    void loadTasks(page, controller.signal);
    return () => controller.abort();
  }, [loadTasks, page, revision]);

  const activeImportCount = summary.queued + summary.running;

  useEffect(() => {
    if (loading || activeImportCount === 0) return;
    let controller: AbortController | null = null;
    const refreshActiveTasks = () => {
      if (document.visibilityState !== 'visible') return;
      controller?.abort();
      controller = new AbortController();
      void loadTasks(page, controller.signal, true);
    };
    const intervalId = window.setInterval(refreshActiveTasks, 2_000);
    const refreshWhenVisible = () => {
      if (document.visibilityState === 'visible') refreshActiveTasks();
    };
    document.addEventListener('visibilitychange', refreshWhenVisible);
    window.addEventListener('focus', refreshActiveTasks);
    return () => {
      controller?.abort();
      window.clearInterval(intervalId);
      document.removeEventListener('visibilitychange', refreshWhenVisible);
      window.removeEventListener('focus', refreshActiveTasks);
    };
  }, [activeImportCount, loading, loadTasks, page]);

  async function continueTask(task: LibraryImportTask) {
    if (task.state !== 'FAILED') return;
    const signal = retryRequest.current?.signal;
    if (!signal || signal.aborted) return;
    setContinuingTaskId(task.id);
    try {
      const result = await reimportTask(task.id, signal);
      if (signal.aborted) return;
      if (result.enqueued && result.taskId && result.libraryId === task.libraryId) {
        toast.success(t('已创建新的导入任务'));
      } else {
        throw new Error(t('没有创建新的导入任务'));
      }
      setError('');
      if (taskId) router.replace(taskUrl(result.taskId));
      else refresh((value) => value + 1);
    } catch (reason) {
      if (signal.aborted) return;
      const message = reason instanceof Error ? reason.message : t('重新导入失败');
      setError(message);
      toast.error(t('重新导入失败'), message);
    } finally {
      if (!signal.aborted) setContinuingTaskId((id) => id === task.id ? '' : id);
    }
  }

  return (
    <div className={embedded ? 'space-y-4' : 'space-y-6'}>
      {!embedded ? (
        <PageTitle
          title={t('导入任务')}
          desc={t('查看书库扫描和图书导入任务。')}
        />
      ) : null}

      <div className={cn('items-center rounded-[20px] border border-[#DEDAD4] bg-[#FAF9F7] p-3',
        compact ? 'grid grid-cols-[minmax(0,1fr)_auto] gap-2.5 sm:grid-cols-[minmax(0,1fr)_8.5rem_9rem] xl:grid-cols-[minmax(0,1fr)_10rem_8.5rem_9rem_auto]'
          : 'flex flex-wrap gap-3')}>
        {taskId ? (
          <Link className="px-3 text-sm font-medium text-[#BC3D21] hover:underline" href={taskUrl(null)}>{t('全部导入任务')}</Link>
        ) : <>
        <input
          type="search"
          value={keywordInput}
          onChange={(event) => setKeywordInput(event.target.value)}
          placeholder={t(compact ? '关键字筛选' : '搜索书名、资源标题、来源名称或路径')}
          title={t('搜索书名、资源标题、来源名称或路径')}
          aria-label={t('关键字筛选')}
          className={cn('h-10 w-full rounded-xl border border-[#DEDAD4] bg-white px-3 text-sm outline-none focus-visible:ring-2 focus-visible:ring-[#E64A2E]',
            compact ? 'min-w-0 !h-11 sm:max-xl:col-span-2' : 'sm:w-72')}
        />
        <Select
          value={selectedLibraryId}
          options={[{ value: '', label: t('全部书库'), translate: false }, ...libraries.map((library) => ({ value: library.id, label: library.name, translate: false }))]}
          onChange={(libraryId) => changeFilters({ libraryId })}
          ariaLabel={t('书库')}
          disabled={librariesLoading}
          placeholder={t('书库不可用')}
          className={compact ? 'w-full !min-w-0 max-sm:col-span-full' : 'min-w-[180px]'}
          triggerClassName="h-10"
          menuClassName="min-w-[220px]"
        />
        <div className={compact ? 'grid min-w-0 grid-cols-[1fr_1.12fr] gap-2 max-sm:col-span-full sm:contents' : 'contents'}>
          <div className={compact ? 'min-w-0' : 'flex flex-wrap items-center gap-3'}>
            <span className={scoped ? 'sr-only' : 'text-sm font-medium text-[#4F4A45]'}><I18nText>按状态筛选</I18nText></span>
            <Select
              value={stateFilter}
              options={[
                { value: 'ALL', label: t('全部状态') },
                { value: 'QUEUED', label: t('等待中') },
                { value: 'RUNNING', label: t('导入中') },
                { value: 'SUCCEEDED', label: t('已完成') },
                { value: 'FAILED', label: t('失败') }
              ]}
              onChange={(state: ImportFilters['state']) => changeFilters({ state })}
              ariaLabel={t('按状态筛选')}
              className={compact ? 'w-full !min-w-0' : 'min-w-[132px]'}
              triggerClassName={selectStyle}
              menuClassName="min-w-[160px]"
            />
          </div>
          <div className={compact ? 'min-w-0' : 'flex flex-wrap items-center gap-3'}>
            <span className={scoped ? 'sr-only' : 'text-sm text-[#77716A]'}><I18nText>每页显示数量</I18nText></span>
            <Select
              value={String(pageSize)}
              options={pageSizes.map((size) => ({ value: String(size), label: `${size} ${t('条/页')}` }))}
              onChange={(value) => changeFilters({ pageSize: Number(value) as ImportFilters['pageSize'] })}
              ariaLabel={t('每页显示数量')}
              className={compact ? 'w-full !min-w-0' : 'min-w-[112px]'}
              triggerClassName={selectStyle}
              menuClassName="min-w-[128px]"
            />
          </div>
        </div>
        </>}
        <Button className={compact ? 'max-xl:col-start-[-2] max-xl:row-start-1 max-sm:!px-3' : 'sm:ml-auto'}
          variant="secondary" icon={RefreshCw} loading={loading} loadingText={compact ? undefined : t('刷新中')} onClick={() => refresh((value) => value + 1)}>
          <span className={compact ? 'max-sm:sr-only' : undefined}><I18nText>刷新</I18nText></span>
        </Button>
      </div>

      {!embedded && !taskId ? (
        <div className="grid grid-cols-2 gap-3 md:grid-cols-5">
          {[
            { label: '等待中', value: summary.queued },
            { label: '导入中', value: summary.running },
            { label: '已完成', value: summary.completed },
            { label: '失败', value: summary.failed },
            { label: '筛选结果', value: total }
          ].map(({ label, value }) => (
            <div key={label} className="rounded-[22px] border border-slate-200 bg-white p-4 shadow-sm">
              <div className="text-xs text-slate-500">{t(label)}</div>
              <div className="mt-1 text-2xl font-semibold text-slate-950">{value}</div>
            </div>
          ))}
        </div>
      ) : null}

      {activeImportCount > 0 ? (
        <div className="rounded-[28px] border border-amber-100 bg-amber-50 p-5 text-amber-800">
          <div className="flex items-center gap-2 font-semibold"><Clock size={18} /><I18nText>导入进行中</I18nText></div>
          <div className="mt-2 text-sm">{t('还有 {value0} 个任务正在处理', { value0: activeImportCount })}</div>
          <div className="mt-1 text-xs text-amber-700">{t('等待中 {value0} · 运行中 {value1}', { value0: summary.queued, value1: summary.running })}</div>
        </div>
      ) : null}

      {loading ? <div className="shuku-loading-panel p-8 text-sm" role="status" aria-live="polite"><I18nText>正在读取导入任务...</I18nText></div> : null}
      {error ? <div role="alert" className="rounded-3xl border border-red-100 bg-red-50 p-5 text-sm text-red-700">{error}</div> : null}
      {!loading && !error && tasks.length === 0 ? <div className="rounded-3xl border border-slate-200 bg-white p-8 text-sm text-slate-500"><I18nText>暂无导入任务。</I18nText></div> : null}

      <div className={compact && !loading && tasks.length ? 'divide-y divide-[#EFEAE5] rounded-[20px] border border-[#E5E0DA] bg-white' : 'space-y-3'}>
        {!loading && tasks.map((task) => (
          <div key={task.id} className={compact ? 'px-4 py-3.5 sm:px-5' : 'rounded-[28px] border border-slate-200 bg-white p-5 shadow-sm'}>
            <div className="flex flex-col gap-2 md:flex-row md:items-start md:justify-between">
              <div className="flex min-w-0 flex-1 items-start gap-3">
                <FileArchive size={18} className={cn("mt-0.5 shrink-0", scoped ? "text-[#BC3D21]" : "text-blue-600")} />
                <div className="min-w-0">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className={compact ? 'text-sm font-semibold' : undefined}>{t(kindLabel(task.kind))}</span>
                    <Badge tone={statusTone(task.state)}>{t(statusLabel(task))}</Badge>
                    {task.role ? <Badge>{t(roleLabel(task.role))}</Badge> : null}
                  </div>
                  {compact && taskLink ?
                    <Link data-i18n-skip className="mt-1 block break-all text-sm font-medium leading-6 hover:text-[#BC3D21] hover:underline" prefetch={false}
                      href={taskUrl(task.id)}>{taskTitle(task)}</Link> :
                    <div data-i18n-skip className="mt-2 break-all text-sm font-medium text-slate-700">{taskTitle(task)}</div>}
                  {taskContext(task).length > 0 ? <div data-i18n-skip className="mt-1 break-all text-xs text-slate-500">{taskContext(task).join(' · ')}</div> : null}
                  {!compact && <details className="mt-2 text-xs text-slate-400">
                    <summary className="cursor-pointer select-none text-slate-500"><I18nText>技术信息</I18nText></summary>
                    <div data-i18n-skip className="mt-2 break-all font-mono leading-5">
                      task: {task.id}<br />library: {task.libraryId}
                      {task.resourceId ? <><br />resource: {task.resourceId}</> : null}
                      {task.sourceNodeId ? <><br />source: {task.sourceNodeId}</> : null}
                    </div>
                  </details>}
                  {task.errorSummary ? <div className="mt-3 flex gap-2 rounded-2xl bg-red-50 px-4 py-3 text-sm text-red-700"><AlertTriangle size={16} className="mt-0.5 shrink-0" /><span data-i18n-skip className="min-w-0 whitespace-pre-wrap break-words">{task.errorSummary === 'IMPORT_FILE_TOO_LARGE' ? t(importFailureMessage(task.errorSummary)) : task.errorSummary}</span></div> : null}
                </div>
              </div>
              <div className={cn('flex shrink-0 gap-2 text-slate-500', compact ?
                'flex-wrap items-center justify-between pl-[30px] text-xs md:flex-col md:items-end md:pl-0' :
                'flex-col items-end text-sm')}>
                <span>{taskDate(task.createdAt, locale)}</span>
                {compact && taskLink && <Link className="inline-flex min-h-9 items-center gap-1 text-sm font-medium text-[#BC3D21] hover:underline"
                  aria-label={t('查看详情 · {name}', { name: taskTitle(task) })}
                  prefetch={false} href={taskUrl(task.id)}>{t('查看详情')}<ChevronRight size={14} /></Link>}
                {task.state === 'FAILED' ? (
                  <Button className="min-h-9 px-3 py-1.5" variant="secondary" disabled={Boolean(continuingTaskId)} loading={continuingTaskId === task.id} loadingText={t('创建中')} onClick={() => void continueTask(task)}>
                    <I18nText>重新导入</I18nText>
                  </Button>
                ) : null}
              </div>
            </div>
            {!compact && task.state === 'SUCCEEDED' ? <div className="mt-4 flex items-center gap-2 text-sm text-emerald-600"><CheckCircle2 size={16} /><I18nText>{completionLabel(task.kind)}</I18nText></div> : null}
          </div>
        ))}
      </div>

      {!error && total > 0 ? (
        <footer className="flex flex-wrap items-center justify-between gap-3 pt-1 text-sm text-[#77716A]">
          <span>{t('共 {count} 条记录', { count: total })}</span>
          {totalPages > 1 ? (
            <nav className="flex items-center gap-2" aria-label={t('导入活动分页')}>
              <button type="button" disabled={page <= 1 || loading} onClick={() => changeFilters({ p: page - 1 })} className="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[#DEDAD4] bg-white transition hover:bg-[#F7F4F0] disabled:opacity-40" aria-label={t('上一页')}><ChevronLeft size={16} /></button>
              <span className="min-w-16 text-center text-[#4F4A45]">{page} / {totalPages}</span>
              <button type="button" disabled={page >= totalPages || loading} onClick={() => changeFilters({ p: page + 1 })} className="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[#DEDAD4] bg-white transition hover:bg-[#F7F4F0] disabled:opacity-40" aria-label={t('下一页')}><ChevronRight size={16} /></button>
            </nav>
          ) : null}
        </footer>
      ) : null}
    </div>
  );
}
