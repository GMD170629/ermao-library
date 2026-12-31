'use client';

import { ArrowUpRight, ChevronLeft, ChevronRight, Inbox, RefreshCw } from 'lucide-react';
import Link from 'next/link';
import { librarySettings } from '../../settings/navigation';
import { useRouter } from 'next/navigation';
import type { ReactNode } from 'react';
import { Button } from '@/components/ui/button';
import { Select } from '@/components/ui/select';
import { useI18n } from '@/i18n/provider';
import { fetchLibraryNavigationSources } from '../../library/public';
import { useAdminQuery } from './use-admin-query';

export const palette = ['#ED5835', '#DA9965', '#688C7E', '#737F9C', '#A78392', '#9B8B79'];
export const panel = 'min-w-0 rounded-[20px] border border-[var(--visual-color-app-divider)] bg-white';
export const subtle = 'text-sm leading-6 text-[#706A64]';
export const actionLink = 'inline-flex items-center gap-1 text-sm font-medium text-[#BC3D21] hover:underline focus-visible:underline';

export function LibraryPicker({ value, onChange }: { value: string; onChange: (id: string) => void }) {
  const { t } = useI18n();
  const { data, refresh } = useAdminQuery(fetchLibraryNavigationSources);
  if (data === null) return <Button variant="secondary" icon={RefreshCw} onClick={refresh}>重新读取书库</Button>;
  return (
    <Select
      ariaLabel={t('筛选书库')} className="col-span-2 w-full !min-w-0 sm:w-48" menuWidth={248} triggerClassName="max-sm:!gap-1 max-sm:!px-2 max-[360px]:!px-1.5 max-[360px]:!text-[13px]"
      value={value} onChange={onChange} disabled={!data}
      placeholder={data ? t('书库不可用') : t('正在加载')}
      options={[
        { value: '', label: '全部书库' },
        ...(data ?? []).map(({ id, name }) => ({ value: id, label: name, translate: false }))
      ]}
    />
  );
}

export function Toolbar({ query, children, refreshing }: {
  refreshing?: boolean;
  query: { data: unknown; updated: Date | null; refresh: () => void };
  children?: ReactNode;
}) {
  const { t, locale } = useI18n();
  return (
    <div className="flex flex-wrap items-center justify-between gap-2 max-[360px]:[&>a>svg]:hidden">
      {children}
      <div className="ml-auto flex items-center gap-1.5 sm:gap-3">
        {query.updated && <span className="text-xs tabular-nums text-[#706A64]">
          {t('更新于 {time}', { time: query.updated.toLocaleTimeString(locale, { timeStyle: 'medium' }) })}
        </span>}
        <Button className="max-sm:!w-11 max-sm:!px-0" aria-label={t('刷新')} variant="secondary" icon={RefreshCw} loading={refreshing || query.data === undefined} onClick={query.refresh}>
          <span className="max-sm:sr-only">{t('刷新')}</span>
        </Button>
      </div>
    </div>
  );
}

export function QueryState({ failed, retry, message }: {
  failed: boolean; retry: () => void; message: string;
}) {
  const { t } = useI18n();
  return failed ? (
    <div role="alert" className="flex flex-wrap items-center justify-between gap-4 rounded-2xl bg-red-50 p-5 text-sm text-[var(--visual-color-app-danger)]">
      {t(message)}
      <Button variant="secondary" onClick={retry}>重试</Button>
    </div>
  ) : <div role="status" className="shuku-loading-panel p-8 text-center text-sm">{t('正在加载')}</div>;
}

export function Empty({ label, children }: { label: string; children?: ReactNode }) {
  const { t } = useI18n();
  return (
    <div role="status" className="flex flex-col items-center gap-3 px-4 py-14 text-center">
      <Inbox size={32} strokeWidth={1.5} className="text-[#938D86]" aria-hidden="true" />
      <p className={subtle}>{t(label)}</p>
      {children}
    </div>
  );
}

export function NoLibraries() {
  const { t } = useI18n();
  return <Empty label="暂无可见书库">
    <Link className={actionLink} href={librarySettings.folders}>{t('管理书库来源')}<ArrowUpRight size={15} /></Link>
  </Empty>;
}

export function Pager({ page, more, href, totalPages }: {
  page: number; more: boolean; href: (target: number) => string; totalPages?: number;
}) {
  const router = useRouter();
  const { t, formatNumber } = useI18n();
  if (page === 1 && !more) return null;
  const item = 'inline-flex min-h-11 items-center gap-1 rounded-xl px-2 text-sm hover:bg-[var(--visual-color-app-navigation)]';
  return (
    <nav aria-label={t('分页')} className="flex flex-wrap items-center justify-between gap-1 border-t border-[var(--visual-color-app-divider)] px-2 py-2 sm:px-4">
      {page > 1 ? <Link className={item} href={href(page - 1)}><ChevronLeft size={16} />{t('上一页')}</Link> : <span />}
      {totalPages && totalPages > 3 ? (
        <form key={page} className="flex min-w-0 items-center gap-1 text-sm tabular-nums" onSubmit={(event) => {
          event.preventDefault();
          const value = Number(new FormData(event.currentTarget).get('target'));
          if (Number.isInteger(value) && value >= 1 && value <= totalPages) router.push(href(value));
        }}>
          <input name="target" type="number" inputMode="numeric" required min={1} max={totalPages} defaultValue={page}
            aria-label={t('跳转到页码')} className="h-9 w-14 rounded-lg border border-[#DEDAD4] px-1.5 text-center" />
          <span>/ {formatNumber(totalPages)}</span>
          <button type="submit" className={actionLink + ' min-h-10 px-1'}>{t('跳转')}</button>
        </form>
      ) : <span className={subtle}>{t('第 {page} 页', { page: formatNumber(page) })}</span>}
      {more ? <Link className={item} href={href(page + 1)}>{t('下一页')}<ChevronRight size={16} /></Link> : <span />}
    </nav>
  );
}

export function Share({ value }: { value: number }) {
  const { formatPercent } = useI18n();
  const tiny = value > 0 && value < 0.001;
  return <>{tiny && '<'}{formatPercent(tiny ? 0.001 : value, { maximumFractionDigits: 1 })}</>;
}

export function Metric({ label, value, icon, href }: {
  label: string; value: string; icon: ReactNode; href?: string;
}) {
  const { t } = useI18n();
  const body = <>
    <div className="flex items-center gap-2 text-sm font-medium text-[#665F59] max-[360px]:gap-1 max-[360px]:text-xs">
      <span className="text-[#C44325]" aria-hidden="true">{icon}</span>
      {t(label)}
      {href && <ArrowUpRight aria-hidden="true" className="ml-auto hidden text-[#918880] sm:block" size={16} />}
    </div>
    <div className="mt-3 break-words text-2xl font-semibold leading-tight tracking-tight tabular-nums sm:text-[32px]">{value}</div>
  </>;
  const card = panel + ' p-3 sm:p-5';
  return href ? <Link href={href} className={card + ' transition hover:border-[var(--visual-color-app-focus-ring)]'}>{body}</Link>
    : <div className={card}>{body}</div>;
}

export function PagedPanel({ pageSize, page, total, href, empty, children }: {
  pageSize: number; page: number; total: number; href: (p: number) => string; empty: string; children: ReactNode;
}) {
  const { t } = useI18n();
  const pages = Math.max(1, Math.ceil(total / pageSize));
  return <div className={panel + ' overflow-hidden'}>
    {page > pages || !total ? <Empty label={page > 1 ? '本页暂无数据' : empty}>
      {page > 1 && <Link className={actionLink} href={href(1)}>{t('返回第一页')}</Link>}
    </Empty> : children}
    <Pager page={page} more={page < pages} totalPages={pages} href={href} />
  </div>;
}
