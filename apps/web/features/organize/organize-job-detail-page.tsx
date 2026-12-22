'use client';

import { authorDisplayLabel } from '@/types/book';

import { ExternalLink, RefreshCw } from 'lucide-react';
import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { useRouter } from 'next/navigation';
import { Cover } from '../../components/book/cover';
import { Badge } from '../../components/ui/badge';
import { Button } from '../../components/ui/button';
import { PageTitle } from '../../components/ui/page-title';
import { I18nText, useI18n } from '@/i18n/provider';
import { withBasePath } from '@/lib/base-path';
import { organizeStatusLabel, sourceName } from './organize-page';
import { fetchOrganizeJob, type OrganizeJobDetail } from './api/jobs';
import { AdminAccessDenied } from '@/lib/management-api';

function metadataChecks(job: OrganizeJobDetail) {
  const book = job.book;
  const resources = book.resources;
  const hasCover = Boolean(book.coverUrl && book.coverStatus === 'READY');
  const publishedAt = resources.map((resource) => resource.publishedAt).find(Boolean) ?? null;
  return [
    { key: 'title', label: '标题', complete: Boolean(book.title.trim()), value: book.title },
    { key: 'author', label: '作者', complete: Boolean(authorDisplayLabel(book.author)), value: authorDisplayLabel(book.author) },
    { key: 'cover', label: '封面', complete: hasCover, value: hasCover ? '已生成' : '缺少或待生成' },
    { key: 'seriesName', label: '系列', complete: Boolean(book.seriesName), value: book.seriesName },
    { key: 'seriesIndex', label: '卷号', complete: book.seriesIndex !== null, value: book.seriesIndex },
    { key: 'publishedAt', label: '出版时间', complete: publishedAt !== null, value: publishedAt?.replace(/^(\d{4}-\d{2}-\d{2})T\d{2}:.+$/, '$1') },
    { key: 'tags', label: '标签', complete: book.tags.length > 0, value: book.tags.join(', ') },
    { key: 'description', label: '简介', complete: Boolean(book.description), value: book.description }
  ];
}

export function OrganizeJobDetailPage({ jobId, embedded = false, showChecks = !embedded, backLink }: {
  jobId: string;
  embedded?: boolean;
  returnPath?: string;
  showChecks?: boolean;
  backLink?: ReactNode;
}) {
  const { locale, t: i18nAttribute } = useI18n();
  const router = useRouter();
  const [revision, refresh] = useState(0);
  const [response, setResponse] = useState<{ id: string; revision: number; job?: OrganizeJobDetail }>();
  const current = response?.id === jobId && response.revision === revision ? response : undefined;
  const job = current?.job;
  const loadJob = () => refresh((value) => value + 1);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    let timer: number | undefined;
    async function load() {
      try {
        const data = await fetchOrganizeJob(signal, jobId);
        if (signal.aborted) return;
        setResponse({ id: jobId, revision, job: data });
        if (data.statusCategory === 'WAITING' || data.statusCategory === 'RECOGNIZING') {
          timer = window.setTimeout(load, 4000);
        }
      } catch (reason) {
        if (signal.aborted) return;
        if (reason instanceof AdminAccessDenied) router.replace('/forbidden');
        setResponse({ id: jobId, revision });
      }
    }
    void load();
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [jobId, revision, router]);

  const checks = useMemo(() => (job ? metadataChecks(job) : []), [job]);

  if (!current) return <>{backLink}<div className="shuku-loading-panel p-8 text-sm" role="status" aria-live="polite"><I18nText>正在读取整理任务...</I18nText></div></>;
  if (!job) return <>{backLink}<div role="alert" className="flex flex-wrap items-center gap-4 rounded-2xl bg-red-50 p-5 text-sm text-red-700">
    {i18nAttribute('读取整理任务失败')}
    <Button variant="secondary" onClick={loadJob}><I18nText>重试</I18nText></Button>
  </div></>;
  const sourceAsset = job.book.resources.flatMap((resource) => resource.assets)[0];
  const summary = job.summary || '';
  const knownMessages = [
    '等待本地元数据识别', '等待元数据插件识别', '正在调用元数据插件', '所有适用的元数据插件均未启用',
    '本地元数据识别失败，请重试识别', '等待本地导入任务完成', '暂无整理摘要'
  ];
  const applied = /^已从 (.+) 自动应用 (\d+) 项元数据$/.exec(summary);
  const identified = /^已从 (.+) 完成识别，现有元数据无需更新$/.exec(summary);
  const retry = /^识别暂时失败，将进行第 (\d+) 次尝试$/.exec(summary);
  const description = applied ? i18nAttribute('已从 {source} 自动应用 {count} 项元数据', {
    source: sourceName(applied[1]), count: applied[2]
  }) : identified ? i18nAttribute('已从 {source} 完成识别，现有元数据无需更新', { source: sourceName(identified[1]) }) :
    retry ? i18nAttribute('识别暂时失败，将进行第 {count} 次尝试', { count: retry[1] }) :
      knownMessages.includes(summary) ? i18nAttribute(summary) : summary || i18nAttribute('暂无整理摘要');

  return (
    <div className={embedded ? 'space-y-4' : 'space-y-6'}>
      {!embedded ? <PageTitle
        title={i18nAttribute("整理详情")}
        desc={i18nAttribute("查看本次识别的状态、数据源和元数据完整度。")}
        action={<Button variant="secondary" icon={RefreshCw} onClick={loadJob}><I18nText>刷新</I18nText></Button>}
      /> : (
        <div className="flex flex-wrap items-center gap-2">
          {backLink}
          <Button className="ml-auto" variant="secondary" icon={RefreshCw} onClick={loadJob}><I18nText>刷新</I18nText></Button>
        </div>
      )}

      <div className={showChecks ? 'grid min-w-0 gap-5 xl:grid-cols-[340px_minmax(0,1fr)]' : 'grid min-w-0 gap-5'}>
        <section className="min-w-0 rounded-[20px] border border-[#E5E0DA] bg-white p-4 sm:p-5">
          <div className="flex gap-4">
            <Cover book={job.book} className="h-32 w-24 shrink-0 sm:h-40 sm:w-28" />
            <div data-i18n-skip className="min-w-0">
              <h2 className="line-clamp-2 text-lg font-semibold text-slate-900">{job.book.title}</h2>
              <p className="mt-1 text-sm text-slate-500">{[authorDisplayLabel(job.book.author), job.book.resources.map((resource) => resource.format).join(' / ')].filter(Boolean).join(' · ')}</p>
              <div className="mt-3 flex flex-wrap gap-1">
                <Badge tone={job.statusCategory === 'SUCCESS' ? 'green' : job.statusCategory === 'FAILED' ? 'red' : job.statusCategory === 'RECOGNIZING' ? 'blue' : 'amber'}>{i18nAttribute(organizeStatusLabel(job.statusCategory))}</Badge>
                {!embedded ? <Badge tone={job.book.metadataQuality >= 80 ? 'green' : 'blue'}><I18nText>质量 </I18nText>{job.book.metadataQuality}</Badge> : null}
              </div>
            </div>
          </div>
          <dl className="mt-5 space-y-3 text-sm">
            <div><dt className="text-slate-500"><I18nText>源资产</I18nText></dt><dd className="mt-1 break-all text-slate-800">{sourceAsset ? <a className="font-medium text-[#D94322] hover:underline" href={withBasePath(sourceAsset.downloadUrl)}><I18nText>下载附件</I18nText></a> : i18nAttribute("未记录")}</dd></div>
            <div><dt className="text-slate-500"><I18nText>导入时间</I18nText></dt><dd className="mt-1 text-slate-800">{job.book.addedAt ? new Date(job.book.addedAt).toLocaleString(locale) : '—'}</dd></div>
            <div><dt className="text-slate-500"><I18nText>任务更新时间</I18nText></dt><dd className="mt-1 text-slate-800">{job.updatedAt ? new Date(job.updatedAt).toLocaleString(locale) : '—'}</dd></div>
            <div><dt className="text-slate-500"><I18nText>数据源</I18nText></dt>
              <dd className="mt-1 break-all text-slate-800">{job.sources.map((name) => i18nAttribute(sourceName(name))).join(' · ') || '—'}</dd>
            </div>
            <div><dt className="text-slate-500"><I18nText>整理摘要</I18nText></dt><dd className="mt-1 break-words text-slate-800">{description}</dd></div>
            {job.error && job.statusCategory === 'FAILED' && job.error !== summary && <div className="break-all text-red-700">
              <dt>{i18nAttribute('失败原因')}</dt><dd className="mt-1" data-i18n-skip>{job.error}</dd>
            </div>}
          </dl>
          <div className="mt-5 flex flex-wrap gap-2">
            <Button variant="secondary" icon={ExternalLink} onClick={() => router.push(`/books/${encodeURIComponent(job.book.id)}`)}><I18nText>打开读物详情</I18nText></Button>
          </div>
        </section>

        {showChecks ? <section className="min-w-0 rounded-[20px] border border-[#E5E0DA] bg-white p-4 sm:p-5">
          <h2 className="text-lg font-semibold"><I18nText>缺失信息</I18nText></h2>
          <div className="mt-4 grid gap-3 sm:grid-cols-2 2xl:grid-cols-3">
            {checks.map((check) => (
              <div key={check.key} className="min-w-0 rounded-2xl border border-slate-200 p-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="font-medium text-slate-800">{i18nAttribute(check.label)}</span>
                  <Badge tone={check.complete ? 'green' : 'amber'}>{check.complete ? i18nAttribute("已有") : i18nAttribute("缺失")}</Badge>
                </div>
                <div className="mt-2 line-clamp-2 break-all text-xs text-slate-500" data-i18n-skip>
                  {check.key === 'cover' ? i18nAttribute(String(check.value)) :
                    check.complete ? check.value : i18nAttribute('未填写')}
                </div>
              </div>
            ))}
          </div>
        </section> : null}
      </div>

    </div>
  );
}
