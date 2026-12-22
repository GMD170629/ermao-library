'use client';

import { ArrowUpRight, ListChecks, RefreshCw, Sparkles } from 'lucide-react';
import Link from 'next/link';
import { recognitionSettings } from '../../settings/navigation';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useToast } from '@/components/ui/feedback';
import { Select } from '@/components/ui/select';
import type { LibraryAdminCandidate, LibraryAdminRun } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { ManagementError } from '@/lib/management-api';
import { fetchMetadataProviders } from '../../organize/public';
import { fetchCandidates, startOrganize } from '../api/admin-import';
import { bookHref, catalogHref } from '../model/admin-catalog';
import { candidateFilters, organizeLimit, organizeModes, pageSize } from '../model/admin-import';
import { actionLink, Empty, Pager, panel, QueryState, subtle } from './admin-controls';
import { AdminDialog, checkStyle } from './admin-dialog';
import { CatalogToolbar, metadata } from './catalog-controls';
import { useAdminQuery } from './use-admin-query';

type Filters = ReturnType<typeof candidateFilters>;

export function OrganizeSelection() {
  const filters = candidateFilters(useSearchParams());
  return <Candidates key={JSON.stringify([filters.libraryId, filters.search, filters.mode])} filters={filters} />;
}

function Candidates({ filters }: { filters: Filters }) {
  const { libraryId, mode, search, p } = filters;
  const router = useRouter();
  const toast = useToast();
  const { t, formatNumber } = useI18n();
  const [selected, setSelected] = useState(new Map<string, string>());
  const [confirming, setConfirming] = useState(false);
  const query = useAdminQuery(useCallback((signal) => fetchCandidates(signal, { libraryId, mode, search, p }),
    [libraryId, mode, search, p]));
  const { data } = query;
  const change = (values: Partial<Filters>) => router.push(catalogHref('organize', { ...filters, p: 1, ...values }), { scroll: false });
  const items = data?.items ?? [];
  const pageSelected = items.filter((row) => selected.has(row.id)).length;
  const all = pageSelected > 0 && pageSelected === items.length;
  const full = selected.size >= organizeLimit;

  function toggle(rows: LibraryAdminCandidate[]) {
    const updated = new Map(selected);
    const remove = rows.every((row) => selected.has(row.id));
    for (const row of rows) {
      if (remove) updated.delete(row.id);
      else updated.set(row.id, row.title || t('未命名图书'));
    }
    if (updated.size <= organizeLimit) setSelected(updated);
  }

  return <>
    <CatalogToolbar label="搜索书名或作者" libraryId={libraryId} search={search} onChange={change}
      loading={!data && data !== null} refresh={() => { setSelected(new Map()); query.refresh(); }} compactFilters>
      <Select ariaLabel={t('整理范围')} className="max-sm:w-32 max-[375px]:col-span-2 sm:w-44"
        triggerClassName="max-sm:!gap-1 max-sm:!px-2"
        options={[...organizeModes]} value={mode} onChange={(value) => change({ mode: value })} />
    </CatalogToolbar>
    <div className="flex flex-wrap items-center justify-between gap-x-5 gap-y-1">
      <p className={subtle + ' min-w-0 flex-[1_1_20rem]'}>
        {t(mode === 'rules' ? '根据已保存的识别规则推荐，已在队列中的图书不会重复列出。' : '可手动选择规则之外的图书。仅显示有启用资源且未在整理中的图书。')}
      </p>
      <div className="flex flex-wrap items-center gap-x-4">
        <Link className={actionLink + ' min-h-10'} href={recognitionSettings.recognition} target="_blank" rel="noopener">{t('识别设置')}<ArrowUpRight size={15} /></Link>
        <Link className={actionLink + ' min-h-10'} href={catalogHref('queue', { libraryId })}>
          <ListChecks size={16} />{t('整理队列')}
        </Link>
      </div>
    </div>
    {!data ? <QueryState failed={data === null} retry={query.refresh} message="读取可整理图书失败" /> :
      <section className={panel}>
        <header className="flex flex-wrap items-center justify-between gap-2 px-4 py-3.5 sm:px-5">
          <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
            <label className="inline-flex min-h-10 items-center gap-3 text-sm font-semibold">
              <input type="checkbox" className={checkStyle} checked={all} aria-label={t('全选本页')}
                ref={(node) => { if (node) node.indeterminate = pageSelected > 0 && !all; }}
                disabled={!items.length || (!all && selected.size + items.length - pageSelected > organizeLimit)}
                onChange={() => toggle(items)} />
              {t('可整理 {count} 本', { count: formatNumber(data.total) })}
            </label>
            {!!selected.size && <button type="button" className={actionLink + ' min-h-10'} onClick={() => setSelected(new Map())}>{t('清空选择')}</button>}
          </div>
          <Button icon={Sparkles} disabled={!selected.size} onClick={() => setConfirming(true)}>
            {selected.size ? t('整理所选 {count} 本', { count: formatNumber(selected.size) }) : t('整理所选图书')}
          </Button>
        </header>
        {selected.size > 0 && <div className="bg-[#FFF3ED] px-4 py-2 text-sm text-[#984221] sm:px-5" role="status">
          {t('已选 {count} / {limit} 本，翻页保留选择，切换筛选条件后清空。', { count: formatNumber(selected.size), limit: formatNumber(organizeLimit) })}
        </div>}
        {items.length ? <ul className="divide-y divide-[#EFEAE5] border-t border-[#EFEAE5]">
          {items.map((row) => {
            const checked = selected.has(row.id);
            const title = row.title || t('未命名图书');
            return <li key={row.id} className={cn('flex min-w-0 items-center gap-3 px-4 py-3.5 sm:px-5', checked && 'bg-[#FFFAF7]')}>
              <input type="checkbox" className={checkStyle + ' shrink-0'} checked={checked} disabled={full && !checked}
                aria-label={t('选择《{title}》', { title })} onChange={() => toggle([row])} />
              <div className="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-2">
                <div className="min-w-0 flex-[1_1_16rem]">
                  <Link href={bookHref(row.id)} target="_blank" rel="noopener" prefetch={false}
                    className="break-all font-medium hover:text-[#BC3D21] hover:underline" data-i18n-skip>{title}</Link>
                  <div className={metadata + ' mt-1 break-all'} data-i18n-skip>{row.author || t('未知作者')} · {row.libraryName}</div>
                </div>
                <div className="flex flex-wrap gap-1.5 text-xs leading-5 [&>span]:rounded-lg [&>span]:px-2 [&>span]:py-1">
                  {row.unrecognized && <span className="bg-[#F4F1EC] text-[#665F59]">{t('尚未识别')}</span>}
                  {row.missingMetadata && <span className="bg-[#FFF0E8] text-[#A53D22]">{t('缺少作者或封面')}</span>}
                  {!row.unrecognized && !row.missingMetadata && <span className="bg-[#EDF6F0] text-[#226342]">{t('已识别')}</span>}
                </div>
              </div>
            </li>;
          })}
        </ul> : <Empty label={search || p > 1 ? '未找到匹配的图书' : '当前没有待整理的图书'}>
          {p > 1 && <button className={actionLink} onClick={() => change({ p: 1 })}>{t('返回第一页')}</button>}
        </Empty>}
        <Pager page={p} totalPages={Math.ceil(data.total / pageSize)} more={p * pageSize < data.total}
          href={(page) => catalogHref('organize', { ...filters, p: page })} />
      </section>}
    {confirming && <ConfirmSelection selected={selected} onClose={() => setConfirming(false)}
      onDone={({ runId, queued }) => {
        setConfirming(false);
        setSelected(new Map());
        if (!queued) { query.refresh(); toast.info(t('所选图书已在整理中或不可用，请刷新后重选')); return; }
        toast.success(t('已加入整理队列 {count} 本', { count: formatNumber(queued) }));
        router.push(catalogHref('queue', { runId, libraryId }));
      }} />}
  </>;
}

function ConfirmSelection({ selected, onClose, onDone }: {
  selected: ReadonlyMap<string, string>; onClose: () => void; onDone: (run: LibraryAdminRun) => void;
}) {
  const { t, formatNumber } = useI18n();
  const sources = useAdminQuery(fetchMetadataProviders);
  const enabled = sources.data?.providers.filter((item) => item.enabled) ?? [];
  return <AdminDialog title="确认智能整理" confirm="加入整理队列" onClose={onClose} disabled={!enabled.length}
    onApply={(signal) => startOrganize(signal, [...selected.keys()])}
    onDone={onDone}
    describeError={(reason) => {
      if (reason instanceof ManagementError) {
        if (reason.code === 'ORGANIZE_SELECTION_CHANGED') return '所选图书已在整理中或不可用，请刷新后重选';
        if (reason.code === 'ORGANIZE_PROVIDER_REQUIRED') return '请先启用元数据来源，再提交整理任务。';
      }
      return '提交结果未确认，请先查看任务记录。';
    }}>
    <p className={subtle}>{t('将对所选 {count} 本图书进行本地识别，并按设置查询已启用的元数据来源。识别结果可能更新书库信息。', { count: formatNumber(selected.size) })}</p>
    <ol className="max-h-[30dvh] list-decimal space-y-1 overflow-auto rounded-xl bg-white py-3 pl-9 pr-3">
      {[...selected].map(([id, title]) => <li className="break-all" key={id} data-i18n-skip>{title}</li>)}
    </ol>
    <div className="rounded-xl bg-[#F4F1EC] px-3.5 py-3 text-sm leading-6">
      {!sources.data ? <QueryState failed={sources.data === null} retry={sources.refresh} message="读取元数据来源失败" /> :
        enabled.length ? <div className="flex flex-wrap gap-x-2">
          <span className="font-semibold">{t('已启用的来源')}</span>
          <span className="break-all" data-i18n-skip>{enabled.map((item) => item.name).join(' · ')}</span>
        </div> : <p role="alert" className="text-[#9C391F]">{t('请先启用元数据来源，再提交整理任务。')}</p>}
      <div className="flex flex-wrap items-center justify-between gap-x-4">
        <Link href={recognitionSettings.providers} className={actionLink + ' min-h-10'} target="_blank" rel="noopener">
          {t('数据源配置')}<ArrowUpRight size={15} />
        </Link>
        {sources.data && <button className={actionLink + ' min-h-10'} type="button" onClick={sources.refresh}>
          <RefreshCw size={14} />{t('刷新')}
        </button>}
      </div>
    </div>
  </AdminDialog>;
}
