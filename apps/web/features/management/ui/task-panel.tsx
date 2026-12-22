'use client';

import { ArrowLeft } from 'lucide-react';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useI18n } from '@/i18n/provider';
import { catalogHref, type TaskTab } from '../model/admin-catalog';
import { taskHref } from '../model/admin-import';
import { actionLink } from './admin-controls';
import { ImportMoves } from './import-moves';
import { HistoryPanel } from './maintenance-history';

const ImportTasks = dynamic(() => import('../../import-tasks/public').then((m) => m.ImportTasksPanel));
const OrganizeQueue = dynamic(() => import('../../organize/public').then((m) => m.OrganizePage));
const JobDetail = dynamic(() => import('../../organize/public').then((m) => m.OrganizeJobDetailPage));

function Queue({ libraryId }: { libraryId: string }) {
  const { t } = useI18n();
  const params = useSearchParams();
  const runId = params.get('runId') || '';
  const jobId = params.get('jobId') || '';
  const jobHref = (id: string) => catalogHref('queue', { runId, libraryId, jobId: id });
  if (jobId) return <JobDetail embedded showChecks key={jobId} jobId={jobId} backLink={
    <Link className={actionLink + ' min-h-10'} href={jobHref('')}><ArrowLeft size={16} />{t('返回整理队列')}</Link>
  } />;
  return <>
    {(runId || libraryId) && <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-1 rounded-2xl bg-[#FFF3ED] px-4 py-1.5 text-sm text-[#893E28]">
      {t(runId ? '仅显示本次提交的整理任务' : '已按书库筛选整理任务')}
      <Link className={actionLink + ' min-h-10'} href={catalogHref('queue')}>{t('查看全部整理记录')}</Link>
    </div>}
    <OrganizeQueue embedded key={JSON.stringify([runId, libraryId])} runId={runId} libraryId={libraryId} jobHref={jobHref} />
  </>;
}

export function TaskPanel({ tab, libraryId }: { tab: TaskTab; libraryId: string }) {
  const taskId = useSearchParams().get('taskId') || undefined;
  return <div className="mt-5 min-w-0 space-y-4">
    {tab === 'tasks' && <ImportTasks embedded key={taskId} taskId={taskId} taskLink={taskHref} />}
    {tab === 'queue' && <Queue libraryId={libraryId} />}
    {tab === 'moves' && <ImportMoves />}
    {tab === 'history' && <HistoryPanel />}
  </div>;
}
