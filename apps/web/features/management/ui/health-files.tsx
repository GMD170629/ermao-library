'use client';

import { ArrowUpRight, CircleHelp, Download, FileQuestion, FileText, FileWarning, Pause, Play, RefreshCw, ScanLine } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import type { LibraryAdminFileFinding } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { bookHref, catalogHref, commonFilters, filesHref } from '../model/admin-catalog';
import { fileFindings, fileProblems, findingsCsv, healthPageSize, type FileCategory, type FileTab } from '../model/admin-health';
import { overviewHref } from '../model/admin-overview';
import { actionLink, Empty, LibraryPicker, Pager, panel, subtle } from './admin-controls';
import { metadata, SearchField } from './catalog-controls';
import { downloadCsv } from './download-csv';
import type { HealthScan } from './use-health-scan';

const categories = [
  { value: 'damaged', label: '疑似损坏', icon: FileWarning },
  { value: 'missing', label: '文件丢失', icon: FileQuestion },
  { value: 'quality', label: 'TXT 异常', icon: FileText },
  { value: 'review', label: '待确认', icon: CircleHelp }
] as const;

const descriptions = {
  damaged: '检查空文件、EPUB / CBZ / ZIP 压缩包结构、PDF 头尾及 MOBI / AZW3 文件头。未逐页解码。',
  missing: '按索引核对原始路径。书库根目录为空或不可用时，相关文件归入“待确认”。',
  quality: '抽查每个 TXT 开头的 64 KiB，检查空白正文、异常控制符和替换字符。请打开原书核实。',
  review: '文件有变化或暂时无法核实。请检查挂载、读取权限和文件状态后重新检查。'
};

const noResults = {
  damaged: '未发现疑似损坏文件', missing: '未发现丢失文件', quality: '未发现 TXT 样本异常', review: '没有待确认文件'
};

function fileHref(tab: FileTab, libraryId: string, category: FileCategory, search = '', p = 1) {
  const page = category === 'review' ? (tab === 'missing' ? 'missing' : 'damaged') : category;
  const view = category === 'review' ? 'review' : category === 'quality' ? 'sample' : '';
  return catalogHref(page, { libraryId, view, search, p });
}

function CheckStatus({ check, libraryId, onChange, reset }: {
  check: HealthScan; libraryId: string; onChange: (id: string) => void; reset: () => void;
}) {
  const { t, formatNumber } = useI18n();
  const { scan, run, pause } = check;
  const { status, checked, total, items, windowStart } = scan;
  const running = status === 'running';
  const finished = status === 'complete';
  const ready = status === 'idle';
  const action = ready ? '开始检查' : finished ? '重新检查' : status === 'limited' ? '检查下一批' : '继续检查';
  const labels = { running: '正在检查', paused: '检查已暂停', failed: '检查已中断', complete: '检查完成', limited: '已暂存本批结果' };
  const progress = finished ? 1 : total ? Math.min(checked / total, 0.99) : 0;

  function restart() {
    reset();
    void run(true);
  }

  return (
    <section className={panel + ' space-y-4 p-4 sm:p-5'}>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className={cn('min-w-0 flex-1 sm:basis-auto', ready && 'basis-48')}>
          <h2 className="flex items-center gap-2 font-semibold">
            <ScanLine size={19} className="text-[#BC3D21]" aria-hidden="true" />
            {ready ? t('文件检查') : t(labels[status])}
          </h2>
          {ready && <p className={metadata + ' mt-1'}>{t('一次核对文件状态、路径和 TXT 样本。只读检查，不会清理书库。')}</p>}
        </div>
        <div className="flex w-full flex-wrap items-center gap-2 sm:w-auto">
          <div className="min-w-0 flex-1 sm:flex-none"><LibraryPicker value={libraryId} onChange={onChange} /></div>
          {running ? <Button variant="secondary" icon={Pause} onClick={pause}>暂停检查</Button> :
            <Button icon={finished ? RefreshCw : Play} className="max-sm:!px-3"
              onClick={() => {
                if (finished || ready) return restart();
                if (status === 'limited') reset();
                void run();
              }}>{action}</Button>}
        </div>
      </div>
      {!ready && <>
        <div>
          <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
            <span role="status" className="text-sm font-medium tabular-nums">
              {total === null ? t(running ? '正在获取文件数量' : '尚未完成首批检查') :
                t('已检查 {done} / {total} 个文件', { done: formatNumber(checked), total: formatNumber(total) })}
            </span>
            <div className="flex flex-wrap items-center gap-x-4">
              {!running && !finished && <button className={actionLink + ' min-h-9'} onClick={restart}>{t('重新开始')}</button>}
              {items.length > 0 && <button className={actionLink + ' min-h-9'}
                onClick={() => downloadCsv(findingsCsv(items, t), t('书库体检-文件异常.csv'))}>
                <Download size={15} />{t('导出异常 CSV')}
              </button>}
            </div>
          </div>
          <div role="progressbar" aria-label={t('文件检查进度')} aria-valuemin={0} aria-valuemax={100}
            aria-valuenow={total === null ? undefined : Math.round(progress * 100)}
            className="h-1.5 overflow-hidden rounded-full bg-[#F2EEE9]">
            <div className="h-full rounded-full bg-[#D65735] motion-safe:transition-[width]" style={{ width: (progress * 100) + '%' }} />
          </div>
        </div>
        {status === 'failed' && <p role="alert" className="text-sm text-red-700">
          {t('本批次读取失败。已保留此前的结果，可从中断处继续。')}
        </p>}
        {status === 'limited' && <p role="status" className="text-sm text-[#9A431C]">
          {t('本批异常较多。继续后仅保留下一批结果，请先导出本批 CSV。')}
        </p>}
        {windowStart > 0 && <p className={metadata}>{t('当前结果从第 {number} 个文件开始。', { number: formatNumber(windowStart + 1) })}</p>}
        {finished && total !== checked && <p role="status" className="text-sm text-[#9A431C]">
          {t('检查期间文件数量有变化，请在书库稳定后重新检查。')}
        </p>}
      </>}
      <p className={metadata}>{t('切换书库、离开或刷新页面后清空结果。')}</p>
    </section>
  );
}

function Finding({ item }: { item: LibraryAdminFileFinding }) {
  const { t } = useI18n();
  const reason = fileProblems[item.issue];
  return (
    <li className="grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-3 gap-y-2 px-4 py-3.5 sm:px-5 md:grid-cols-[minmax(0,1fr)_auto_auto] md:gap-5">
      <div className="min-w-0">
        <Link prefetch={false} data-i18n-skip target="_blank" rel="noopener" href={bookHref(item.bookId)}
          className="break-all font-medium hover:text-[#BC3D21] hover:underline">
          {item.title || t('未命名图书')}
        </Link>
        <p className={metadata + ' mt-1 select-text break-all'} data-i18n-skip>{item.libraryName} · {item.path}</p>
      </div>
      <span className={cn('col-span-2 row-start-2 w-fit max-w-full rounded-lg px-2.5 py-1 text-xs font-medium leading-5 md:col-span-1 md:col-start-2 md:row-start-1',
        reason.category === 'review' ? 'bg-[#F6F0E3] text-[#835111]' : 'bg-[#FFF0E8] text-[#A53D22]')}>
        {t(reason.label)}
      </span>
      <Link prefetch={false} href={filesHref(item.bookId)} target="_blank" rel="noopener" className={actionLink + ' min-h-11 justify-end'}>
        {t('查看文件')}<ArrowUpRight size={15} aria-hidden="true" />
      </Link>
    </li>
  );
}

export function HealthFiles({ tab, libraryId, check }: { tab: FileTab; libraryId: string; check: HealthScan }) {
  const { t, formatNumber } = useI18n();
  const params = useSearchParams();
  const { search, p } = commonFilters(params);
  const router = useRouter();
  const category = tab !== 'quality' && params.get('view') === 'review' ? 'review' : tab;
  const { scan } = check;
  const rows = fileFindings(scan.items, category, search);
  const pages = Math.max(1, Math.ceil(rows.length / healthPageSize));
  const offset = (p - 1) * healthPageSize;
  const visible = rows.slice(offset, offset + healthPageSize);
  const idle = scan.status === 'idle';
  const complete = scan.status === 'complete';
  const totals = { damaged: 0, missing: 0, quality: 0, review: 0 };
  for (const row of scan.items) totals[fileProblems[row.issue].category]++;
  const emptyLabel = search || p > 1 ? '没有匹配的体检记录'
    : !complete ? '检查尚未完成，当前分类暂无结果'
      : !scan.checked ? '当前书库没有已索引的文件'
        : category === 'quality' && !scan.textSamples ? '本轮没有可抽查的 TXT 文件'
        : (totals.review && category !== 'review') || scan.windowStart || scan.total !== scan.checked
          ? '已核对的文件中暂无此类异常' : noResults[category];
  const href = (target: FileCategory, term = '', page = 1) => fileHref(tab, libraryId, target, term, page);
  return <>
    <CheckStatus check={check} libraryId={libraryId}
      reset={() => { if (search || p > 1) router.replace(href(category), { scroll: false }); }}
      onChange={(value) => router.push(fileHref(tab, value, category), { scroll: false })} />
    {!idle && <nav className="grid grid-cols-2 gap-2 sm:grid-cols-4 sm:gap-3" aria-label={t('文件检查结果')}>
      {categories.map(({ value, label, icon: Icon }) => <Link key={value} scroll={false} prefetch={false}
        href={href(value)} aria-current={category === value ? 'page' : undefined}
        className={cn('grid min-h-14 min-w-0 grid-cols-[minmax(0,1fr)_auto] items-center gap-1 rounded-2xl border px-3 py-2 hover:border-[#ED8269] sm:px-4 sm:py-3',
          category === value ? 'border-[#ED8269] bg-[var(--visual-color-app-accent-softer)] text-[#AA381E]'
            : 'border-[var(--visual-color-app-divider)] bg-white text-[#625D58]')}>
        <span className="flex min-w-0 items-center gap-2 break-words text-[13px] font-medium sm:text-sm">
          <Icon size={16} className="hidden shrink-0 sm:block" aria-hidden="true" />{t(label)}
        </span>
        <span className="text-xl font-semibold tabular-nums">{formatNumber(totals[value])}</span>
      </Link>)}
    </nav>}
    <section className={panel}>
      <header className="flex flex-wrap items-center gap-3 px-4 py-4 sm:px-5">
        <div className="min-w-0 flex-[1_1_24rem]">
          <h2 className={cn('font-semibold', !idle && category !== 'quality' && 'max-sm:hidden')}>
            {idle ? t('检查范围') : category === 'quality'
              ? t('已抽查 {count} 个 TXT 文件', { count: formatNumber(scan.textSamples) }) : t('检查结果')}
          </h2>
          <p className={cn(subtle, 'mt-1', !idle && 'max-sm:hidden')}>{t(descriptions[category])}</p>
          {!idle && <details className="sm:hidden">
            <summary className="cursor-pointer text-sm font-medium">{t('检查范围')}</summary>
            <p className={subtle + ' mt-1'}>{t(descriptions[category])}</p>
          </details>}
        </div>
        {!idle && (search || totals[category] > 0) && <div className="w-full sm:w-[17rem]">
          <SearchField key={JSON.stringify([category, search])} value={search} label="搜索书名、书库或路径"
            onSubmit={(term) => router.push(href(category, term), { scroll: false })} />
        </div>}
      </header>
      {idle ? <div className="flex flex-wrap items-center gap-x-5 border-t border-[#EFEAE5] px-4 py-2 sm:px-5">
        {tab === 'damaged' ? <>
          <Link className={actionLink + ' min-h-11'} href={overviewHref('issues', { issue: 'import', libraryId })}>
            {t('查看导入失败记录')}<ArrowUpRight size={15} />
          </Link>
          <Link className={actionLink + ' min-h-11'} href={catalogHref('resources', { libraryId, state: 'failed' })}>
            {t('查看异常资源')}<ArrowUpRight size={15} />
          </Link>
        </> : <Link className={actionLink + ' min-h-11'} href={catalogHref('resources', { libraryId })}>
          {t('文件与资源')}<ArrowUpRight size={15} />
        </Link>}
      </div> : <>
        {visible.length ? <ul className="divide-y divide-[#EFEAE5] border-t border-[#EFEAE5]">
          {visible.map((item) => <Finding key={JSON.stringify([item.bookId, item.path])} item={item} />)}
        </ul> : <Empty label={emptyLabel} />}
        <Pager page={p} more={p < pages} totalPages={pages} href={(page) => href(category, search, page)} />
      </>}
    </section>
  </>;
}
