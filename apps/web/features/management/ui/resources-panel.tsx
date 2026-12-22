'use client';

import { ChevronDown, ChevronLeft, ChevronRight, Copy, Download, Files, X } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useId, useMemo, useState } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useToast } from '@/components/ui/feedback';
import { Select } from '@/components/ui/select';
import type { LibraryAdminAsset, LibraryAdminResource } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { withBasePath } from '@/lib/base-path';
import { assetDownloadUrl } from '../../books/public';
import { fetchAssets, fetchFormats, fetchResources } from '../api/admin-catalog';
import { bookHref, catalogHref, resourceFilters, resourceOrders, resourceStates, type ResourceFilters } from '../model/admin-catalog';
import { fileSize } from '../model/admin-overview';
import { actionLink, Empty, Pager, panel, subtle } from './admin-controls';
import { CatalogState, CatalogToolbar, iconButton, metadata } from './catalog-controls';
import { useAdminQuery } from './use-admin-query';

const roleLabels = {
  PRIMARY: '主文件', TRACK: '音轨', PAGE: '单页', SIDECAR: '伴随文件', SUPPLEMENT: '附加文件'
};

function FileRow({ asset }: { asset: LibraryAdminAsset }) {
  const { t, locale } = useI18n();
  const toast = useToast();
  async function copy() {
    try {
      await navigator.clipboard.writeText(asset.path);
      toast.success('已复制相对路径');
    } catch {
      toast.error('无法访问剪贴板，请手动复制路径');
    }
  }
  return (
    <li className="flex items-center gap-1.5 py-2.5">
      <div className="min-w-0 flex-1">
        <div data-i18n-skip className="select-text break-all text-sm">{asset.path}</div>
        <div className={metadata + ' flex flex-wrap items-center gap-x-2'}>
          <span>{t(roleLabels[asset.role])}</span>
          <span>{asset.sizeBytes === null ? t('大小未知') : fileSize(asset.sizeBytes, locale)}</span>
          {asset.state !== 'READY' && <span className="text-[#A63A1A]">{t(asset.state === 'FAILED' ? '导入失败' : '处理中')}</span>}
        </div>
      </div>
      <button className={iconButton} onClick={copy} title={t('复制相对路径')} aria-label={t('复制相对路径')}><Copy size={15} /></button>
      {asset.canDownload && (
        <a href={withBasePath(assetDownloadUrl(asset.id))} className={actionLink + ' min-h-10 shrink-0'} download=""
          title={t('下载原文件')} aria-label={t('下载原文件')}>
          <Download size={16} /><span className="hidden sm:inline">{t('下载原文件')}</span>
        </a>
      )}
    </li>
  );
}

function OriginalFiles({ item }: { item: LibraryAdminResource }) {
  const { t, formatNumber } = useI18n();
  const [page, setPage] = useState(1);
  const query = useAdminQuery(useCallback((signal) => fetchAssets(signal, item.id, page), [item.id, page]));
  if (!query.data) return <CatalogState query={query} />;
  return <>
    {!query.data.items.length && <p className={subtle + ' py-4'}>{t('没有关联的原文件')}</p>}
    <ul className="divide-y divide-[#ECE6DE]">
      {query.data.items.map((asset) => <FileRow key={asset.id} asset={asset} />)}
    </ul>
    {(page > 1 || query.data.hasMore) && (
      <nav aria-label={t('原文件分页')} className="flex items-center justify-between gap-3 border-t border-[#ECE6DE] py-1">
        <Button variant="ghost" disabled={page === 1} icon={ChevronLeft} onClick={() => setPage(page - 1)}>上一页</Button>
        <span className={metadata}>{t('第 {page} 页', { page: formatNumber(page) })}</span>
        <Button variant="ghost" disabled={!query.data.hasMore} icon={ChevronRight} onClick={() => setPage(page + 1)}>下一页</Button>
      </nav>
    )}
  </>;
}

function ResourceStatus({ item }: { item: LibraryAdminResource }) {
  const { t } = useI18n();
  const failed = item.state === 'FAILED' || item.failedFiles > 0;
  const status = !item.enabled ? 'disabled' : failed ? 'failed' : item.state === 'READY' ? 'ready' : 'pending';
  const styles = {
    disabled: 'bg-[#F0EEEB] text-[#706A64]', failed: 'bg-red-50 text-red-700',
    ready: 'bg-[#EAF4EF] text-[#256649]', pending: 'bg-amber-50 text-amber-800'
  };
  const label = resourceStates.find(({ value }) => value === status);
  return <span className={cn('whitespace-nowrap rounded-md px-2 py-1 text-xs font-medium', styles[status])}>{t(label?.label ?? '')}</span>;
}

function ResourceRow({ item }: { item: LibraryAdminResource }) {
  const { t, formatNumber, locale } = useI18n();
  const [open, setOpen] = useState(false);
  const id = useId();
  return (
    <li className="px-3.5 py-4 sm:px-5">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
        <span className="flex w-14 shrink-0 justify-center rounded-xl bg-[#F7F3ED] px-1 py-3 text-xs font-semibold text-[#795337]" data-i18n-skip>
          <span className="truncate" title={item.format}>{item.format}</span>
        </span>
        <div className="min-w-0 flex-1">
          <div className="flex min-w-0 items-center gap-2">
            <Link prefetch={false} className="truncate text-[15px] font-semibold hover:text-[#BC3D21]"
              title={item.bookTitle ?? undefined} href={bookHref(item.bookId)} data-i18n-skip>
              {item.bookTitle || item.title || t('未命名图书')}
            </Link>
            {item.title && item.title !== item.bookTitle &&
              <span data-i18n-skip title={item.title} className="max-w-[45%] truncate text-sm text-[#706A64]">{item.title}</span>}
          </div>
          <div data-i18n-skip className={metadata + ' mt-1 break-all'}>{item.libraryName} · {item.path}</div>
        </div>
        <div className="flex w-full items-center gap-3 sm:w-auto">
          <ResourceStatus item={item} />
          {item.failedFiles > 0 && <span className="text-xs text-red-700">{item.failedFiles === 1 ? t('1 个文件异常') : t('{count} 个文件异常', { count: formatNumber(item.failedFiles) })}</span>}
          <span className="text-right text-xs tabular-nums text-[#706A64] sm:min-w-[5.5rem]">
            {item.sizeBytes === null ? t('大小未知') : fileSize(item.sizeBytes, locale)}
          </span>
          <button className={cn(actionLink, 'ml-auto min-h-10 shrink-0 justify-end sm:min-w-24')} aria-expanded={open}
            aria-controls={id} onClick={() => setOpen(!open)}>
            <Files size={15} />{item.files === 1 ? t('1 个文件') : t('{count} 个文件', { count: formatNumber(item.files) })}
            <ChevronDown size={15} className={cn('transition-transform', open && 'rotate-180')} />
          </button>
        </div>
      </div>
      <div hidden={!open} id={id} className="mt-2 rounded-xl bg-[#F9F7F3] px-3 sm:ml-[4.25rem] sm:px-4">
        {open && <OriginalFiles item={item} />}
      </div>
    </li>
  );
}

export function ResourcesPanel() {
  const { t } = useI18n();
  const router = useRouter();
  const params = useSearchParams();
  const filters = useMemo(() => resourceFilters(params), [params]);
  const { bookId, sourceNodeId, libraryId, p, search, format, state, order } = filters;
  const formats = useAdminQuery(useCallback((signal) => fetchFormats(signal, libraryId, bookId, sourceNodeId), [libraryId, bookId, sourceNodeId]));
  const query = useAdminQuery(useCallback((signal) => fetchResources(signal, filters), [filters]));
  const title = query.data?.items[0]?.bookTitle;
  const constrained = libraryId || search || format || state !== 'all';

  function change(values: Partial<ResourceFilters>) {
    const next = { ...filters, p: 1, ...values };
    if (values.libraryId !== undefined) next.format = '';
    router.push(catalogHref('resources', next), { scroll: false });
  }

  return <>
    {bookId && (
      <div className="flex flex-wrap items-center gap-2 rounded-xl bg-[#F6F2EC] px-3.5 py-2 text-sm">
        <span>{t('仅查看当前图书')}</span>
        <Link href={bookHref(bookId)} prefetch={false} data-i18n-skip className="min-w-0 truncate font-semibold hover:text-[#BC3D21]">{title || t('图书详情')}</Link>
        <Link className={actionLink + ' ml-auto min-h-8'} href={catalogHref('resources')}>{t('全部资源')}<X size={14} /></Link>
      </div>
    )}
    {sourceNodeId && (
      <div className="flex flex-wrap items-center gap-2 rounded-xl bg-[#F6F2EC] px-3.5 py-2 text-sm">
        <span>{t('仅查看引用此原文件的资源')}</span>
        <Link className={actionLink + ' ml-auto min-h-8'} href={catalogHref('resources', { libraryId })}>{t('全部资源')}<X size={14} /></Link>
      </div>
    )}
    <CatalogToolbar label="搜索文件名、路径、书名或 ISBN" search={search} libraryId={libraryId} singleBook={Boolean(bookId || sourceNodeId)}
      onChange={change} refresh={() => { formats.refresh(); query.refresh(); }} loading={query.data === undefined} />
    <div className="grid grid-cols-2 items-center gap-2 sm:flex sm:flex-wrap">
      {formats.data === null ? <Button variant="secondary" onClick={formats.refresh}>重新读取格式</Button> : (
        <Select className="!min-w-0 sm:w-36" ariaLabel={t('资源格式')} value={format} onChange={(value) => change({ format: value })}
          disabled={!formats.data} placeholder={format || t('全部格式')} size="sm"
          options={[{ value: '', label: '全部格式' }, ...(formats.data ?? []).map((value) => ({ value, label: value, translate: false }))]} />
      )}
      <Select<ResourceFilters['state']> className="!min-w-0 sm:w-36" ariaLabel={t('资源状态')} value={state}
        options={[...resourceStates]} onChange={(value) => change({ state: value })} size="sm" />
      <Select<ResourceFilters['order']> className="!min-w-0 sm:w-48" triggerClassName="max-sm:!gap-1 max-sm:!px-2" ariaLabel={t('资源排序')} value={order}
        options={[...resourceOrders]} onChange={(value) => change({ order: value })} size="sm" menuWidth={224} />
      {constrained && <Link className={actionLink + ' min-h-10 justify-end sm:ml-auto'} href={catalogHref('resources', { bookId, sourceNodeId })}>{t('清除筛选')}</Link>}
    </div>
    {state === 'readable' && <p className={subtle}>{t('可读资源包含所有已启用且已就绪的资源，部分关联文件可能存在异常。')}</p>}
    {!query.data ? <CatalogState query={query} /> : (
      <section className={panel}>
        {!query.data.items.length ? (
          <Empty label={constrained ? '没有符合条件的资源' : '暂无资源'}>
            {(p > 1 || constrained || bookId) && <Link className={actionLink} href={catalogHref('resources')}>{t('全部资源')}</Link>}
          </Empty>
        ) : (
          <ul className="divide-y divide-[#F0ECE7]">
            {query.data.items.map((item) => <ResourceRow key={item.id} item={item} />)}
          </ul>
        )}
        <Pager page={p} more={query.data.hasMore} href={(page) => catalogHref('resources', { ...filters, p: page })} />
      </section>
    )}
  </>;
}
