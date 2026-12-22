'use client';

import { ArrowLeft, ArrowUpRight, BookCopy, ChevronRight, Columns2 } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback } from 'react';
import type { LibraryAdminEdition, LibraryAdminEditionResource } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { fetchEditions, fetchGroups } from '../api/admin-catalog';
import { bookHref, catalogHref, commonFilters, comparisonHref, filesHref, type Selection } from '../model/admin-catalog';
import { actionLink, Empty, Pager, panel, subtle } from './admin-controls';
import { CatalogState, CatalogToolbar, metadata } from './catalog-controls';
import { useAdminQuery } from './use-admin-query';

function CandidateGroups() {
  const { t, formatNumber } = useI18n();
  const router = useRouter();
  const filters = commonFilters(useSearchParams());
  const { libraryId, search, p } = filters;
  const query = useAdminQuery(useCallback((signal) => fetchGroups(signal, libraryId, search, p), [libraryId, search, p]));
  return <>
    <CatalogToolbar search={search} label="搜索书名或作者" libraryId={libraryId}
      onChange={(values) => router.push(catalogHref('editions', { ...filters, ...values, p: 1 }), { scroll: false })}
      loading={query.data === undefined} refresh={query.refresh} />
    <section className={panel}>
      <div className="border-b border-[#F0ECE7] px-4 py-4 sm:px-5">
        <h2 className="text-lg font-semibold">{t('同名候选')}</h2>
        <p className={subtle + ' mt-1'}>{t('同名图书可能来自不同作者。请核对出版信息和文件路径，比较不会合并图书或阅读进度。')}</p>
      </div>
      {!query.data ? <CatalogState query={query} /> : <>
        {query.data.items.length === 0 ? (
          <Empty label="没有找到同名图书">
            {(libraryId || search || p > 1) && <Link href={catalogHref('editions')} className={actionLink}>{t('查看全部候选')}</Link>}
          </Empty>
        ) : (
          <ul className="divide-y divide-[#F0ECE7]">
            {query.data.items.map((item) => (
              <li key={item.key}>
                <Link href={catalogHref('editions', { ...filters, key: item.key })} prefetch={false}
                  className="flex items-center gap-3 px-4 py-4 transition hover:bg-[#FCFAF7] sm:gap-4 sm:px-5">
                  <span className="hidden size-11 shrink-0 items-center justify-center rounded-xl bg-[#F7F3ED] text-[#8F7457] sm:flex">
                    <BookCopy size={20} strokeWidth={1.6} />
                  </span>
                  <div className="min-w-0 flex-1">
                    <div data-i18n-skip className="break-words font-semibold">{item.title}</div>
                    <div className={metadata + ' mt-1 flex flex-wrap items-center gap-x-2'}>
                      <span data-i18n-skip className="truncate">{item.author ?? t('未知作者')}</span>
                      {item.authors > 1 && <span className="rounded-md bg-[#FFF3DE] px-1.5 text-[#875718]">
                        {t('{count} 位不同作者', { count: formatNumber(item.authors) })}
                      </span>}
                    </div>
                  </div>
                  <span className="shrink-0 text-right text-sm tabular-nums sm:flex sm:items-center sm:gap-8">
                    {t('{count} 本图书', { count: formatNumber(item.books) })}
                    <span className={metadata + ' block'}>{item.libraries === 1 ? t('1 个书库') : t('{count} 个书库', { count: formatNumber(item.libraries) })}</span>
                  </span>
                  <span className={actionLink + ' shrink-0 sm:ml-8'}>
                    <span className="hidden sm:inline">{t('对比版本')}</span><ChevronRight size={16} />
                  </span>
                </Link>
              </li>
            ))}
          </ul>
        )}
        <Pager page={p} more={query.data.hasMore} href={(page) => catalogHref('editions', { ...filters, p: page })} />
      </>}
    </section>
  </>;
}

function Detail({ label, value }: { label: string; value: string | null }) {
  const { t } = useI18n();
  return (
    <div className="grid grid-cols-[5rem_minmax(0,1fr)] gap-2 py-1.5 text-sm">
      <dt className="break-words text-[#706A64]">{t(label)}</dt>
      <dd data-i18n-skip className="break-words [overflow-wrap:anywhere]">{value || '—'}</dd>
    </div>
  );
}

function ResourceDetails({ resource, bookTitle }: { resource: LibraryAdminEditionResource; bookTitle: string }) {
  const { formatNumber } = useI18n();
  return (
    <div className="mt-3 rounded-2xl bg-[#F9F7F3] p-3.5">
      <div data-i18n-skip className="mb-1.5 flex items-center gap-2 text-sm">
        <span className="rounded-md bg-white px-2 py-1 text-xs font-semibold text-[#97543B]">{resource.format}</span>
        {resource.title !== bookTitle && <span className="truncate" title={resource.title ?? undefined}>{resource.title}</span>}
      </div>
      <dl>
        <Detail label="出版社" value={resource.publisher} />
        <Detail label="出版日期" value={resource.published} />
        <Detail label="ISBN" value={resource.isbn} />
        <Detail label="语言" value={resource.language} />
        <Detail label="页数" value={resource.pages === null ? null : formatNumber(resource.pages)} />
      </dl>
    </div>
  );
}

function EditionCard({ book }: { book: LibraryAdminEdition }) {
  const { t, formatDate, formatNumber } = useI18n();
  const series = [book.seriesName, book.seriesIndex === null ? null : '#' + formatNumber(book.seriesIndex)].filter(Boolean).join(' · ');
  return (
    <article className={panel + ' flex flex-col p-4 sm:p-5'}>
      <Link prefetch={false} href={bookHref(book.id)} className="mb-3 flex items-start justify-between gap-3 font-semibold hover:text-[#BC3D21]">
        <span data-i18n-skip className="break-words">{book.title || t('未命名图书')}</span><ArrowUpRight className="mt-0.5 shrink-0" size={17} />
      </Link>
      <dl>
        <Detail label="作者" value={book.author} />
        <Detail label="系列" value={series} />
        <Detail label="所属书库" value={book.libraryName} />
        <Detail label="入库时间" value={formatDate(book.importedAt)} />
        <Detail label="可读资源" value={formatNumber(book.ready)} />
      </dl>
      {book.resources.map((resource, i) => <ResourceDetails key={i} resource={resource} bookTitle={book.title} />)}
      {!book.ready && <p className={subtle + ' my-3'}>{t('暂无可读资源')}</p>}
      {book.ready > book.resources.length && <p className={metadata + ' mt-3'}>{t('仅展示前 3 个可读资源')}</p>}
      <div className="mt-auto pt-4">
        <div data-i18n-skip className={metadata + ' break-all'}>{book.path}</div>
        <Link href={filesHref(book.id)} prefetch={false} className={actionLink + ' mt-1 min-h-10'}>
          {t('文件与资源')}<ChevronRight size={15} />
        </Link>
      </div>
    </article>
  );
}

function Comparison({ groupKey, ids }: { groupKey: string; ids: string[] }) {
  const { t } = useI18n();
  const params = useSearchParams();
  const filters = commonFilters(params);
  const requested = Number(params.get('v'));
  const page = Number.isSafeInteger(requested) && requested > 0 && requested <= 1_000_000 ? requested : 1;
  const request = new URLSearchParams({ page: String(page), key: groupKey, libraryId: filters.libraryId });
  for (const id of ids) request.append('bookId', id);
  const serialized = request.toString();
  const query = useAdminQuery(useCallback((signal) => fetchEditions(signal, serialized), [serialized]));

  return <>
    <Link href={catalogHref('editions', filters)} className={actionLink + ' min-h-9'}><ArrowLeft size={15} />{t('返回同名候选')}</Link>
    <div className="flex flex-wrap items-baseline justify-between gap-1">
      <h2 className="text-lg font-semibold">{t(groupKey ? '同名图书对比' : '已选图书对比')}</h2>
      <span className={metadata}>{t('各版本的源文件和阅读进度保持独立')}</span>
    </div>
    {!query.data ? <CatalogState query={query} /> : <>
      {!query.data.items.length ? <Empty label="所选图书已不可用" /> : (
        <>
          {ids.length > query.data.items.length && <p role="status" className={subtle}>{t('部分图书已不可用，仅显示可访问的图书。')}</p>}
          <div className="grid min-w-0 gap-4 md:grid-cols-2" style={query.data.items.length > 2 ? {
            gridTemplateColumns: `repeat(${query.data.items.length}, minmax(16rem, 1fr))`, overflowX: 'auto'
          } : undefined}>
            {query.data.items.map((book) => <EditionCard key={book.id} book={book} />)}
          </div>
        </>
      )}
      <Pager page={page} more={query.data.hasMore} href={(v) => catalogHref('editions', { ...filters, key: groupKey, v })} />
    </>}
  </>;
}

export function EditionsPanel({ selected }: { selected: Selection }) {
  const { t, formatNumber } = useI18n();
  const params = useSearchParams();
  const key = params.get('key') ?? '';
  const ids = params.getAll('bookId');
  if (key || ids.length) return <Comparison groupKey={key} ids={ids} />;
  const ready = selected.size >= 2 && selected.size <= 4;
  return <>
    <CandidateGroups />
    <div className={panel + ' flex flex-wrap items-center justify-between gap-3 p-4 sm:p-5'}>
      <div>
        <h2 className="inline-flex items-center gap-2 text-base font-semibold"><Columns2 size={17} />{t('手动对比')}</h2>
        <p className={subtle + ' mt-1'}>{t('在全部图书或表格中选 2 至 4 本，也可以比较不同书名的版本。')}</p>
      </div>
      <Link prefetch={false} className={actionLink + ' min-h-10'} href={ready ? comparisonHref(selected) : catalogHref('books')}>
        {ready ? t('对比已选的 {count} 本', { count: formatNumber(selected.size) }) : t('去选书')}<ChevronRight size={16} />
      </Link>
    </div>
  </>;
}
