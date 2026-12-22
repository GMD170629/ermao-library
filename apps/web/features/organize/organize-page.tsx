'use client';

import { authorDisplayLabel } from '@/types/book';

import { ChevronLeft, ChevronRight, RefreshCw, RotateCcw, Search, Trash2 } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import { Cover } from '../../components/book/cover';
import { Badge } from '../../components/ui/badge';
import { Button } from '../../components/ui/button';
import { useConfirm, useToast } from '../../components/ui/feedback';
import { PageTitle } from '../../components/ui/page-title';
import { Select } from '../../components/ui/select';
import { useI18n } from '../../i18n/provider';
import type { OrganizeJobsPayload, OrganizeJobListItem } from '@/generated/management';
import { AdminAccessDenied } from '@/lib/management-api';
import { fetchMetadataProviders } from './api/providers';
import { actOnOrganizeJob, fetchOrganizeJobs } from './api/jobs';
import { I18nText } from '@/i18n/provider';

export type OrganizeJobSummaryView = OrganizeJobListItem;
export type OrganizeStatusCategory = OrganizeJobListItem['statusCategory'];

const fallbackSourceLabels: Record<string, string> = {
  douban: '豆瓣图书',
  bangumi: 'Bangumi',
  ai: 'AI',
  embedded: '内嵌元数据',
  filename: '文件名',
  aggregation: '自动聚合',
  external: '外部数据源',
  rule: '整理规则'
};

export function sourceName(source: string) {
  return Object.hasOwn(fallbackSourceLabels, source) ? fallbackSourceLabels[source] : source;
}

export function organizeStatusLabel(category: OrganizeStatusCategory) {
  if (category === 'SUCCESS') return '成功';
  if (category === 'FAILED') return '失败';
  if (category === 'RECOGNIZING') return '识别中';
  return '等待中';
}

function statusTone(category: OrganizeStatusCategory): 'green' | 'red' | 'blue' | 'amber' {
  if (category === 'SUCCESS') return 'green';
  if (category === 'FAILED') return 'red';
  if (category === 'RECOGNIZING') return 'blue';
  return 'amber';
}

function reasonLabel(code: string) {
  if (code === 'MANUAL_SELECTED') return '手动选择';
  if (code === 'MANUAL_RECOGNIZE') return '手动重新识别';
  if (code === 'UNRECOGNIZED') return '尚未识别';
  if (code === 'MISSING_METADATA') return '缺少元数据';
  if (code === 'QUALITY_BELOW_THRESHOLD') return '元数据质量偏低';
  if (code === 'NEW_IMPORT') return '新增读物';
  if (code === 'IMPORT_FAILED') return '导入解析失败';
  if (code === 'MISSING_COVER') return '缺少封面';
  if (code === 'MISSING_AUTHOR') return '缺少作者';
  if (code === 'ODD_TITLE') return '标题异常';
  return code.replace(/^SUGGEST_/, '建议补全 ');
}

function jobReasons(job: OrganizeJobSummaryView) {
  const rawCodes = job.reasonCodes?.length ? job.reasonCodes : job.issueCodes;
  const codes = rawCodes.filter((code) => !code.startsWith('SUGGEST_'));
  if (codes.length) return [...new Set(codes.map(reasonLabel))];
  if (job.trigger === 'NEW') return ['新增后自动执行'];
  if (job.trigger === 'SCHEDULE') return ['定时识别'];
  if (job.trigger === 'MANUAL') return ['手动选择'];
  return ['历史整理任务'];
}

function jobSources(job: OrganizeJobSummaryView) {
  return job.metadataSources;
}

function StatusBadge({ category }: { category: OrganizeStatusCategory }) {
  return (
    <Badge tone={statusTone(category)}>
      <span className="inline-flex items-center gap-1.5">
        {category === 'RECOGNIZING' ? <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-current" /> : null}
        {organizeStatusLabel(category)}
      </span>
    </Badge>
  );
}

function formatDateTime(value: string | null | undefined, locale: string) {
  if (!value) return { date: '—', time: '' };
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return { date: String(value), time: '' };
  return {
    date: date.toLocaleDateString(locale),
    time: date.toLocaleTimeString(locale, { hour: '2-digit', minute: '2-digit' })
  };
}

export function OrganizePage({ embedded = false, jobBasePath = '/organize/jobs', jobHref, runId, libraryId }: {
  embedded?: boolean;
  jobBasePath?: string;
  jobHref?: (id: string) => string;
  runId?: string;
  libraryId?: string;
}) {
  const { t: i18nAttribute, locale } = useI18n();
  const router = useRouter();
  const confirm = useConfirm();
  const toast = useToast();
  const [search, setSearch] = useState('');
  const [searchQuery, setSearchQuery] = useState('');
  const [statusFilter, setStatusFilter] = useState<'ALL' | OrganizeStatusCategory>('ALL');
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState('20');
  const [revision, refresh] = useState(0);
  const [response, setResponse] = useState<{ key: string; data?: OrganizeJobsPayload; error?: boolean }>();
  const actionController = useRef<AbortController | null>(null);
  const params = new URLSearchParams({ page: String(page), pageSize });
  if (runId) params.set('runId', runId);
  if (libraryId) params.set('libraryId', libraryId);
  if (searchQuery) params.set('search', searchQuery);
  if (statusFilter !== 'ALL') params.set('status', statusFilter);
  const query = params.toString();
  const key = JSON.stringify([query, revision]);
  const current = response?.key === key ? response : undefined;
  const loading = !current;
  const error = current?.error;
  const { jobs = [], statusCounts: counts, total = 0, totalPages = 1, providerNames = {} } = current?.data ?? {};
  const loadJobs = () => refresh((value) => value + 1);
  const jobLink = (id: string) => jobHref?.(id) ?? jobBasePath + '/' + encodeURIComponent(id);
  const [busy, setBusy] = useState('');

  useEffect(() => {
    const timer = window.setTimeout(() => setSearchQuery(search.trim()), 250);
    return () => window.clearTimeout(timer);
  }, [search]);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    let timer: number | undefined;
    async function load() {
      try {
        const data = await fetchOrganizeJobs(signal, new URLSearchParams(query));
        if (signal.aborted) return;
        setResponse({ key, data });
        if (data.page !== page) setPage(data.page);
        else if (data.jobs.some((job) => ['WAITING', 'RECOGNIZING'].includes(job.statusCategory))) {
          timer = window.setTimeout(load, 4000);
        }
      } catch (reason) {
        if (signal.aborted) return;
        if (reason instanceof AdminAccessDenied) router.replace('/forbidden');
        setResponse({ key, error: true });
      }
    }
    void load();
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [key, page, query, router]);

  useEffect(() => {
    const controller = new AbortController();
    actionController.current = controller;
    return () => controller.abort();
  }, []);

  function sourceLabel(source: string) {
    return (Object.hasOwn(providerNames, source) && providerNames[source]) || i18nAttribute(sourceName(source));
  }

  async function mutateJob(job: OrganizeJobSummaryView, action: 'delete' | 'recognize') {
    const signal = actionController.current?.signal;
    if (!signal || signal.aborted) return;
    if (action === 'delete' && !await confirm({
      title: '删除整理记录',
      description: i18nAttribute('仅删除《{title}》的整理记录，不会删除书库读物或文件。', {
        title: job.book.title || i18nAttribute('未命名图书')
      }),
      confirmLabel: '删除',
      tone: 'danger'
    })) return;
    if (signal.aborted) return;
    setBusy(`${action}:${job.id}`);
    try {
      if (action === 'recognize') {
        const { providers } = await fetchMetadataProviders(signal);
        if (signal.aborted) return;
        if (!providers.some((item) => item.enabled)) {
          toast.error('无法重新识别', '请先启用元数据来源，再提交整理任务。');
          return;
        }
      }
      await actOnOrganizeJob(signal, job.id, action);
      if (signal.aborted) return;
      toast.success(action === 'delete' ? '整理记录已删除' : '已加入重新识别队列');
      loadJobs();
    } catch (reason) {
      if (signal.aborted) return;
      if (reason instanceof AdminAccessDenied) router.replace('/forbidden');
      toast.error('操作失败', '请刷新后核对任务状态。');
    } finally {
      if (!signal.aborted) setBusy('');
    }
  }

  return (
    <div className={embedded ? 'space-y-4' : 'space-y-6'}>
      {!embedded ? (
        <PageTitle
          title={i18nAttribute("整理队列")}
          desc={i18nAttribute("查看手动整理、定时识别和新增后自动执行的任务。")}
          action={<Button variant="secondary" icon={RefreshCw} onClick={() => void loadJobs()}><I18nText>刷新</I18nText></Button>}
        />
      ) : (
        <div className="flex flex-wrap items-center justify-between gap-3">
          <p className="min-w-0 flex-1 text-sm leading-6 text-[#77716A]"><I18nText>跟踪每次识别的入队原因、状态与数据源。</I18nText></p>
          <Button variant="ghost" icon={RefreshCw} aria-label={i18nAttribute("刷新整理记录")} onClick={() => void loadJobs()}><I18nText>刷新</I18nText></Button>
        </div>
      )}

      {error ? <div className="rounded-2xl border border-red-100 bg-red-50 px-4 py-3 text-sm text-red-700" role="alert"><I18nText>读取整理记录失败</I18nText></div> : null}

      {!embedded ? (
        <div className="grid grid-cols-2 gap-3 md:grid-cols-4">
          {(['SUCCESS', 'FAILED', 'RECOGNIZING', 'WAITING'] as OrganizeStatusCategory[]).map((category) => (
            <div key={category} className="rounded-[22px] border border-slate-200 bg-white p-4 shadow-sm">
              <div className="text-xs text-slate-500">{organizeStatusLabel(category)}</div>
              <div className="mt-1 text-2xl font-semibold text-slate-950">{counts?.[category] ?? '—'}</div>
            </div>
          ))}
        </div>
      ) : null}

      <div className="overflow-hidden rounded-[20px] border border-[#E5E0DA] bg-white">
        <div className="flex flex-col gap-3 border-b border-[#EAE5DF] bg-white p-4 sm:flex-row sm:items-center">
          <div className="relative min-w-0 flex-1">
            <Search size={16} className="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-[#9A938C]" />
            <input
              value={search}
              onChange={(event) => { setSearch(event.target.value); setPage(1); }}
              aria-label={i18nAttribute("搜索书名、作者、入队原因或数据源")}
              placeholder={i18nAttribute("搜索书名、作者、入队原因或数据源")}
              className="h-11 w-full rounded-xl border border-[#E2DDD7] bg-[#FCFBF9] pl-10 pr-4 text-sm outline-none focus:border-[#EF8B73]"
            />
          </div>
          <Select
            value={statusFilter}
            onChange={(value) => { setStatusFilter(value); setPage(1); }}
            ariaLabel={i18nAttribute("整理记录状态筛选")}
            options={[
              { value: 'ALL', label: '全部状态' },
              { value: 'SUCCESS', label: '成功' },
              { value: 'FAILED', label: '失败' },
              { value: 'RECOGNIZING', label: '识别中' },
              { value: 'WAITING', label: '等待中' }
            ]}
            className="w-full sm:w-auto"
            triggerClassName="h-11 min-w-[132px]"
            align="right"
          />
          <span className="px-1 text-xs text-[#8B847D]">{i18nAttribute('共 {count} 条记录', { count: total })}</span>
        </div>

        {loading ? <div className="shuku-loading-panel p-8 text-sm" role="status" aria-live="polite"><I18nText>正在读取整理记录...</I18nText></div> : null}
        {!loading && !error && jobs.length === 0 ? <div className="p-10 text-center text-sm text-slate-500">{searchQuery || statusFilter !== 'ALL' ? i18nAttribute("没有符合当前筛选条件的记录。") : i18nAttribute("尚无整理记录。可以在智能整理中选择图书，或启用自动识别。")}</div> : null}

        {!loading && jobs.length > 0 ? (
          <>
            <div className="divide-y divide-slate-100 xl:hidden">
              {jobs.map((job) => {
                const category = job.statusCategory;
                const reasons = jobReasons(job);
                const sources = jobSources(job);
                const time = formatDateTime(job.createdAt ?? job.updatedAt, locale);
                return (
                  <article key={job.id} data-testid="organize-job-mobile-card" className="p-4">
                    <button type="button" onClick={() => router.push(jobLink(job.id))} className="flex w-full min-w-0 items-center gap-3 text-left">
                      <Cover book={job.book} className="h-16 w-12 shrink-0 rounded-lg" small />
                      <span data-i18n-skip className="min-w-0 flex-1">
                        <span className="line-clamp-2 font-semibold leading-5 text-slate-900">{job.book.title || i18nAttribute('未命名图书')}</span>
                        <span className="mt-1 block truncate text-xs text-slate-500">{authorDisplayLabel(job.book.author)}</span>
                      </span>
                      <StatusBadge category={category} />
                    </button>
                    <dl className="mt-4 grid grid-cols-2 gap-x-4 gap-y-3 border-t border-slate-100 pt-4 text-sm">
                      <div><dt className="text-xs text-slate-500"><I18nText>入队原因</I18nText></dt><dd className="mt-1 flex flex-wrap gap-1">{reasons.slice(0, 2).map((reason) => <Badge key={reason} tone="slate" className="max-w-full break-words">{i18nAttribute(reason)}</Badge>)}</dd></div>
                      <div><dt className="text-xs text-slate-500"><I18nText>数据源</I18nText></dt><dd className="mt-1 flex flex-wrap gap-1">{sources.length ? sources.slice(0, 2).map((source) => <Badge key={source} tone="blue" className="max-w-full break-all">{sourceLabel(source)}</Badge>) : <span className="text-slate-400">—</span>}</dd></div>
                      <div><dt className="text-xs text-slate-500"><I18nText>入队时间</I18nText></dt><dd className="mt-1 text-xs leading-5 text-slate-700">{time.date} {time.time}</dd></div>
                      <div className="col-span-2 flex flex-wrap justify-end gap-2">
                        <Button variant="secondary" icon={RotateCcw} className="min-h-9 px-3 py-1.5 text-xs" loading={busy === `recognize:${job.id}`} loadingText={i18nAttribute("入队中")} disabled={Boolean(busy) || category === 'RECOGNIZING' || category === 'WAITING'} onClick={() => void mutateJob(job, 'recognize')}><I18nText>重新识别</I18nText></Button>
                        <Button variant="danger" icon={Trash2} className="min-h-9 px-3 py-1.5 text-xs" loading={busy === `delete:${job.id}`} loadingText={i18nAttribute("删除中")} disabled={Boolean(busy)} onClick={() => void mutateJob(job, 'delete')}><I18nText>删除</I18nText></Button>
                      </div>
                    </dl>
                  </article>
                );
              })}
            </div>

            <div data-testid="organize-job-desktop-table" className="hidden xl:block">
              <table className="w-full table-fixed text-left text-sm">
                <thead className="bg-[#FAF9F7] text-xs text-[#716B64]">
                  <tr>
                    <th className="w-[24%] px-5 py-4 font-medium"><I18nText>读物</I18nText></th>
                    <th className="w-[19%] px-3 py-4 font-medium"><I18nText>入队原因</I18nText></th>
                    <th className="w-[12%] px-3 py-4 font-medium"><I18nText>状态</I18nText></th>
                    <th className="w-[18%] px-3 py-4 font-medium"><I18nText>数据源</I18nText></th>
                    <th className="w-[12%] px-3 py-4 font-medium"><I18nText>入队时间</I18nText></th>
                    <th className="w-[15%] px-5 py-4 text-right font-medium"><I18nText>操作</I18nText></th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100">
                  {jobs.map((job) => {
                    const category = job.statusCategory;
                    const reasons = jobReasons(job);
                    const sources = jobSources(job);
                    const time = formatDateTime(job.createdAt ?? job.updatedAt, locale);
                    return (
                      <tr key={job.id} className="transition-colors hover:bg-[#FCFBF9]">
                        <td className="px-5 py-4 align-middle">
                          <button type="button" onClick={() => router.push(jobLink(job.id))} className="flex w-full min-w-0 items-center gap-3 text-left">
                            <Cover book={job.book} className="h-12 w-9 shrink-0 rounded-lg" small />
                            <span data-i18n-skip className="min-w-0"><span className="block truncate font-semibold text-slate-900">{job.book.title || i18nAttribute('未命名图书')}</span><span className="mt-1 block truncate text-xs text-slate-500">{authorDisplayLabel(job.book.author)}</span></span>
                          </button>
                        </td>
                        <td className="px-3 py-4 align-middle"><div className="flex min-w-0 flex-wrap gap-1">{reasons.slice(0, 2).map((reason) => <Badge key={reason} tone="slate" className="max-w-full break-words">{i18nAttribute(reason)}</Badge>)}{reasons.length > 2 ? <span className="text-xs text-slate-400">+{reasons.length - 2}</span> : null}</div></td>
                        <td className="px-3 py-4 align-middle"><StatusBadge category={category} /></td>
                        <td className="px-3 py-4 align-middle"><div className="flex min-w-0 flex-wrap gap-1">{sources.length ? sources.slice(0, 2).map((source) => <Badge key={source} tone="blue" className="max-w-full break-all">{sourceLabel(source)}</Badge>) : <span className="text-slate-400">—</span>}{sources.length > 2 ? <span className="text-xs text-slate-400">+{sources.length - 2}</span> : null}</div></td>
                        <td className="px-3 py-4 align-middle text-xs leading-5 text-slate-500"><span className="block">{time.date}</span><span className="block tabular-nums">{time.time}</span></td>
                        <td className="px-5 py-4 align-middle">
                          <div className="flex flex-wrap justify-end gap-1.5">
                            <Button variant="ghost" icon={RotateCcw} className="min-h-8 px-2.5 py-1.5 text-xs" loading={busy === `recognize:${job.id}`} loadingText={i18nAttribute("入队中")} disabled={Boolean(busy) || category === 'RECOGNIZING' || category === 'WAITING'} onClick={() => void mutateJob(job, 'recognize')}><I18nText>重新识别</I18nText></Button>
                            <Button variant="ghost" icon={Trash2} className="min-h-8 px-2.5 py-1.5 text-xs text-red-600 hover:bg-red-50 hover:text-red-700" loading={busy === `delete:${job.id}`} loadingText={i18nAttribute("删除中")} disabled={Boolean(busy)} onClick={() => void mutateJob(job, 'delete')}><I18nText>删除</I18nText></Button>
                          </div>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </>
        ) : null}

        {!loading && total > 0 ? (
          <footer className="flex flex-wrap items-center justify-between gap-3 border-t border-[#EAE5DF] px-4 py-3 text-sm text-[#77716A] sm:px-5">
            <div className="flex flex-wrap items-center gap-3">
              <span>{i18nAttribute('共 {count} 条记录', { count: total })}</span>
              <Select
                value={pageSize}
                onChange={(value) => { setPageSize(value); setPage(1); }}
                ariaLabel={i18nAttribute("每页显示数量")}
                options={[
                  { value: '20', label: '每页 20 条' },
                  { value: '50', label: '每页 50 条' },
                  { value: '100', label: '每页 100 条' }
                ]}
                size="sm"
                align="left"
                className="min-w-[118px]"
              />
            </div>
            <nav className="flex items-center gap-2" aria-label={i18nAttribute("识别记录分页")}>
              <button type="button" disabled={page <= 1 || loading} onClick={() => setPage((current) => Math.max(1, current - 1))} className="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[#DEDAD4] bg-white transition hover:bg-[#F7F4F0] disabled:opacity-40" aria-label={i18nAttribute("上一页")}><ChevronLeft size={16} /></button>
              <span className="min-w-16 text-center text-[#4F4A45]">{page} / {totalPages}</span>
              <button type="button" disabled={page >= totalPages || loading} onClick={() => setPage((current) => Math.min(totalPages, current + 1))} className="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[#DEDAD4] bg-white transition hover:bg-[#F7F4F0] disabled:opacity-40" aria-label={i18nAttribute("下一页")}><ChevronRight size={16} /></button>
            </nav>
          </footer>
        ) : null}
      </div>
    </div>
  );
}
