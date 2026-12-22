'use client';

import { ArrowLeft, ArrowUpRight, FolderSync } from 'lucide-react';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useState } from 'react';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { fetchRecommendedCount } from '../api/admin-import';
import { catalogHref, type ImportTab } from '../model/admin-catalog';
import { taskHref } from '../model/admin-import';
import { actionLink, panel, subtle } from './admin-controls';
import { ImportFolders } from './import-folders';
import { ImportMoves } from './import-moves';
import { OrganizeSelection } from './import-organize';

const TransferCenter = dynamic(() => import('../../transfers/public').then((m) => m.TransferCenter));
const ScanRules = dynamic(() => import('../../settings/public').then((m) => m.LibraryScanSettingsPanel));
const Preferences = dynamic(() => import('../../settings/public').then((m) => m.ImportPreferencesPanel));
const Recognition = dynamic(() => import('../../organize/public').then((m) => m.RecognitionSettingsPanel));
const ImportTasks = dynamic(() => import('../../import-tasks/public').then((m) => m.ImportTasksPanel));
const OrganizeQueue = dynamic(() => import('../../organize/public').then((m) => m.OrganizePage));
const JobDetail = dynamic(() => import('../../organize/public').then((m) => m.OrganizeJobDetailPage));

const views = {
  rules: [
    { key: 'scan', label: '自动扫描' }, { key: 'preferences', label: '导入偏好' }, { key: 'recognition', label: '识别设置' }
  ],
  tasks: [
    { key: 'import', label: '扫描与导入' }, { key: 'organize', label: '整理队列' }, { key: 'moves', label: '目录移动' }
  ]
};

function ImportViews({ tab }: { tab: 'rules' | 'tasks' }) {
  const { t } = useI18n();
  const params = useSearchParams();
  const options = views[tab];
  const view = options.find((item) => item.key === params.get('view'))?.key ?? options[0].key;
  const libraryId = tab === 'tasks' ? params.get('libraryId') || '' : '';
  return <>
    <nav aria-label={t(tab === 'rules' ? '规则分类' : '任务分类')} className="grid grid-cols-3 gap-1 rounded-2xl bg-[#F3F0EB] p-1 sm:flex sm:w-fit">
      {options.map(({ key, label }, index) => <Link key={key} scroll={false}
        aria-current={key === view ? 'page' : undefined} href={catalogHref(tab, { view: index ? key : '', libraryId })}
        className={cn('flex min-h-10 min-w-0 items-center justify-center rounded-xl px-1 py-1.5 text-center text-[13px] font-medium leading-4 [overflow-wrap:anywhere] max-[375px]:text-xs sm:px-5 sm:text-sm',
          key === view ? 'bg-white text-[#B63B20] shadow-sm' : 'text-[#625D57] hover:text-[#292621]')}>
        {t(label)}
      </Link>)}
    </nav>
    {tab === 'rules' ? <>
      <p className={subtle}>{t('规则对所有书库生效。保存后，后续任务会使用新设置。')}</p>
      <section className={panel + ' p-4 sm:p-6'}>
        {view === 'scan' ? <ScanRules /> : view === 'preferences' ? <Preferences /> :
          <Recognition compact loadCandidateCount={fetchRecommendedCount} />}
      </section>
      {view === 'recognition' && <Link className={actionLink + ' min-h-11'} href={catalogHref('organize')}>
        {t('查看推荐图书')}<ArrowUpRight size={15} />
      </Link>}
    </> : view === 'organize' ? <Queue libraryId={libraryId} /> :
      view === 'moves' ? <ImportMoves /> :
        <ImportTasks embedded key={JSON.stringify([params.get('taskId'), libraryId])}
          taskId={params.get('taskId') || undefined} initialLibraryId={libraryId} taskLink={taskHref} />}
  </>;
}

function Queue({ libraryId }: { libraryId: string }) {
  const { t } = useI18n();
  const params = useSearchParams();
  const runId = params.get('runId') || '';
  const jobId = params.get('jobId') || '';
  const view = 'organize';
  const jobHref = (id: string) => catalogHref('tasks', { view, runId, libraryId, jobId: id });
  if (jobId) return <JobDetail embedded showChecks key={jobId} jobId={jobId} backLink={
    <Link className={actionLink + ' min-h-10'} href={jobHref('')}><ArrowLeft size={16} />{t('返回整理队列')}</Link>
  } />;
  return <>
    {(runId || libraryId) && <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-1 rounded-2xl bg-[#FFF3ED] px-4 py-1.5 text-sm text-[#893E28]">
      {t(runId ? '仅显示本次提交的整理任务' : '已按书库筛选整理任务')}
      <Link className={actionLink + ' min-h-10'} href={catalogHref('tasks', { view })}>{t('查看全部整理记录')}</Link>
    </div>}
    <OrganizeQueue embedded key={JSON.stringify([runId, libraryId])} runId={runId} libraryId={libraryId} jobHref={jobHref} />
  </>;
}

export function ImportPanel({ tab, addresses }: { tab: ImportTab; addresses: string[] }) {
  const { t } = useI18n();
  const [uploading, setUploading] = useState(false);
  return <div className="mt-5 min-w-0 space-y-4">
    {(tab === 'import' || uploading) && <div hidden={tab !== 'import'} className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-x-5 gap-y-1">
        <p className={subtle}>{t('选择书库中的保存位置，传输完成后会自动导入。')}</p>
        <div className="flex flex-wrap gap-x-4">
          <Link className={actionLink + ' min-h-10'} href="/admin?page=sources">
            {t('管理书库来源')}<ArrowUpRight size={15} />
          </Link>
          <Link className={actionLink + ' min-h-10'} href={catalogHref('folders')}>
            <FolderSync size={16} />{t('扫描已有目录')}
          </Link>
        </div>
      </div>
      <div className={panel + ' p-3 sm:p-5'}>
        <TransferCenter embedded addresses={addresses} onUploadingChange={setUploading} />
      </div>
    </div>}
    {uploading && <p role="status" className={subtle}>{t('文件正在上传，请保持当前管理页面打开。')}</p>}
    {tab === 'folders' && <ImportFolders />}
    {tab === 'organize' && <OrganizeSelection />}
    {(tab === 'rules' || tab === 'tasks') && <ImportViews tab={tab} />}
  </div>;
}
