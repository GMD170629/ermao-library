'use client';

import { checkStyle } from './admin-dialog';
import { ArrowLeft, ArrowUpRight, GitMerge, LockKeyhole } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useToast } from '@/components/ui/feedback';
import { Select } from '@/components/ui/select';
import { useI18n } from '@/i18n/provider';
import { fetchNames, fetchPublisherResources } from '../api/admin-metadata';
import { bookHref, catalogHref } from '../model/admin-catalog';
import {
  editable, metadataOrders, nameFilters, names, relatedBooksHref,
  type MetadataOrder, type NameEdit, type NameItem, type NamesTab, type Publisher
} from '../model/admin-metadata';
import { actionLink, subtle } from './admin-controls';
import { CatalogToolbar, metadata } from './catalog-controls';
import { MetadataActions, MetadataList, metadataRow, MetadataState, rowTitle } from './metadata-controls';
import { NameDialog } from './metadata-name-dialog';
import { useAdminQuery } from './use-admin-query';

const selectionLimit = 50;

function LinkedCounts({ item }: { item: NameItem }) {
  const { t, formatNumber } = useI18n();
  const books = item.books === 1 ? t('1 本') : t('{count} 本', { count: formatNumber(item.books) });
  if (item.kind !== 'PUBLISHER') return <>{books}</>;
  const resources = item.resources === 1 ? t('1 个资源') : t('{count} 个资源', { count: formatNumber(item.resources) });
  return <>{books} · {resources}</>;
}

export function MetadataNames({ tab }: { tab: NamesTab }) {
  const { t, formatNumber, formatDate } = useI18n();
  const toast = useToast();
  const router = useRouter();
  const filters = nameFilters(useSearchParams());
  const { p, order, search, libraryId } = filters;
  const query = useAdminQuery(useCallback((signal) => fetchNames(signal, tab, { libraryId, search, order, p }),
    [libraryId, search, order, p, tab]));
  const [selected, setSelected] = useState<ReadonlyMap<string, NameItem>>(() => new Map());
  const [edit, setEdit] = useState<NameEdit | null>(null);
  const { data } = query;
  const rows = data?.items ?? [];
  const selectable = rows.filter(editable);
  const all = selectable.length > 0 && selectable.every(({ id }) => selected.has(id));
  const publishers = tab === 'publishers';
  const columns = cn('sm:grid sm:grid-cols-[1.25rem_minmax(0,1fr)_9rem_7.5rem_5rem] sm:gap-4',
    publishers && 'md:grid-cols-[1.25rem_minmax(0,1fr)_12rem_7.5rem_5rem]');
  const href = (page: number) => catalogHref(tab, { ...filters, p: page });
  function change(values: Partial<typeof filters>) {
    router.push(catalogHref(tab, { ...filters, p: 1, ...values }), { scroll: false });
  }

  function toggle(items: NameItem[]) {
    const next = new Map(selected);
    const remove = items.every((item) => next.has(item.id));
    for (const item of items) {
      if (remove) next.delete(item.id);
      else next.set(item.id, item);
    }
    if (next.size > selectionLimit) return toast.error('每次最多合并 50 项');
    setSelected(next);
  }

  function refresh() {
    setSelected(new Map());
    query.refresh();
  }

  function done() {
    toast.success(edit?.mode === 'merge' ? '名称已合并' : edit?.mode === 'remove' ? '已移除关联' : '名称已更新');
    setEdit(null);
    refresh();
  }

  return <>
    <CatalogToolbar search={search} label={names[tab].search} libraryId={libraryId}
      onChange={change} loading={data === undefined} refresh={refresh}>
      <Select<MetadataOrder> value={order} options={[...metadataOrders]} ariaLabel={t('排序方式')}
        className="!min-w-0 max-[360px]:w-[6.5rem] min-[360px]:max-sm:w-[7.5rem] sm:w-40" triggerClassName="max-sm:!gap-1 max-sm:!px-2"
        onChange={(order) => change({ order })} align="right" menuWidth={176} />
    </CatalogToolbar>
    <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-2 text-sm">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
        <label className="flex min-h-10 cursor-pointer items-center gap-2">
          <input type="checkbox" className={checkStyle} checked={all} disabled={!selectable.length}
            ref={(node) => { if (node) node.indeterminate = !all && selectable.some(({ id }) => selected.has(id)); }}
            onChange={() => toggle(selectable)} />
          {t('全选本页')}
        </label>
        {data && <span className="text-[#706A64]" aria-live="polite">{data.total === 1 ? t('共 1 项') : t('共 {count} 项', { count: formatNumber(data.total) })}</span>}
        {(libraryId || search) && <button className={actionLink} onClick={() => change({ libraryId: '', search: '' })}>{t('清除筛选')}</button>}
      </div>
      <div className="ml-auto flex flex-wrap items-center gap-3">
        {selected.size > 0 && <button className={actionLink} onClick={() => setSelected(new Map())}>{t('取消选择')}</button>}
        <Button icon={GitMerge} disabled={selected.size < 2 || !data} variant={selected.size < 2 ? 'secondary' : 'primary'}
          onClick={() => setEdit({ mode: 'merge', items: Array.from(selected.values()) })}>
          {selected.size ? t('合并所选 ({count})', { count: formatNumber(selected.size) }) : t('合并所选')}
        </Button>
      </div>
    </div>
    {selectable.length < rows.length && <p className={subtle}>
      {t('只读条目还关联了当前范围外的图书或资源，需在可管理全部关联的范围内修改。')}
    </p>}
    {!data ? <MetadataState query={query} /> : <MetadataList page={p} total={data.total} href={href}
      empty={search ? '没有匹配的名称' : publishers ? '可读资源中还没有出版社信息' : '当前书库暂无此类关联'}>
      <div className={cn(columns, 'hidden border-b border-[#EAE6E1] bg-[#FAF8F6] px-5 py-3 text-xs font-medium text-[#706A64]')} aria-hidden="true">
        <span /><span>{t(names[tab].label)}</span><span>{t(publishers ? '图书与资源' : '关联图书')}</span>
        <span>{t('最近更新')}</span><span className="text-center">{t('操作')}</span>
      </div>
      <ul className="divide-y divide-[#EEEAE5]">
        {rows.map((item) => {
          const url = relatedBooksHref(item, filters);
          const active = selected.has(item.id);
          const allowed = editable(item);
          return <li key={item.id} className={cn(metadataRow, columns, active && 'bg-[#FFF6F1]')}>
            <label className="flex min-h-10 w-6 shrink-0 items-center justify-center sm:w-5">
              <input className={checkStyle} type="checkbox" aria-label={t('选择「{name}」', { name: item.name })}
                disabled={!allowed} checked={active} onChange={() => toggle([item])} />
            </label>
            <div className="min-w-0 flex-1">
              <Link prefetch={false} href={url} className={rowTitle} data-i18n-skip>{item.name}</Link>
              {item.kind !== 'PUBLISHER' && item.aliases.length > 0 &&
                <p className={cn(metadata, 'mt-0.5 break-words')}>{t('别名')} <span data-i18n-skip>{item.aliases.join(' · ')}</span></p>}
              <p className={cn(metadata, 'sm:hidden')}>
                <LinkedCounts item={item} />
                <time dateTime={item.updatedAt} className={publishers ? 'block' : undefined}>
                  {!publishers && ' · '}{formatDate(item.updatedAt)}
                </time>
              </p>
            </div>
            <Link className={cn(actionLink, 'hidden sm:inline-flex')} prefetch={false} href={url}>
              <LinkedCounts item={item} />
              <ArrowUpRight size={14} className="shrink-0" />
            </Link>
            <span className={cn(metadata, 'hidden sm:block')}>{formatDate(item.updatedAt)}</span>
            {allowed ? <MetadataActions name={item.name} removeLabel={publishers ? '清空' : '移除'}
              onEdit={() => setEdit({ mode: 'rename', item })} onRemove={() => setEdit({ mode: 'remove', item })} />
              : <span className={cn(metadata, 'flex w-20 items-center justify-center gap-1')}><LockKeyhole size={14} />{t('只读')}</span>}
          </li>;
        })}
      </ul>
    </MetadataList>}
    {edit && <NameDialog edit={edit} libraryId={libraryId} onDone={done} onClose={() => setEdit(null)} />}
  </>;
}

export function PublisherResources({ name }: { name: string }) {
  const { t, formatNumber } = useI18n();
  const toast = useToast();
  const params = useSearchParams();
  const { p, libraryId, order, search } = nameFilters(params);
  const from = Number(params.get('from'));
  const back = catalogHref('publishers', { p: Number.isInteger(from) && from > 0 && from <= 1_000_000 ? from : 1, libraryId, order, search });
  const query = useAdminQuery(useCallback((signal) => fetchPublisherResources(signal, name, libraryId, p), [name, libraryId, p]));
  const [edit, setEdit] = useState<NameEdit | null>(null);
  const { data } = query;
  return <>
    <Link className={actionLink + ' min-h-9'} href={back}><ArrowLeft size={15} />{t('返回出版社')}</Link>
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h2 className="break-words text-xl font-semibold" data-i18n-skip>{name}</h2>
      {data && <span className={subtle}>{data.total === 1 ? t('1 个资源') : t('{count} 个资源', { count: formatNumber(data.total) })}</span>}
    </div>
    {!data ? <MetadataState query={query} /> : <MetadataList page={p} total={data.total} empty="此出版社暂无可读资源"
      href={(page) => catalogHref('publishers', { libraryId, order, search, publisher: name, from: params.get('from') ?? '', p: page })}>
      <ul className="divide-y divide-[#EEEAE5]">
        {data.items.map((entry) => {
          const title = entry.title || entry.bookTitle || t('未命名');
          const item: Publisher = { id: name, name, kind: 'PUBLISHER', books: 1, resources: 1, updatedAt: entry.updatedAt };
          const resource = { resourceId: entry.id, title, item };
          return <li key={entry.id} className={cn(metadataRow, 'pl-4')}>
            <div className="min-w-0 flex-1">
              <Link prefetch={false} className={rowTitle} href={bookHref(entry.bookId)} data-i18n-skip>{entry.bookTitle || title}</Link>
              {entry.title && entry.bookTitle && entry.title !== entry.bookTitle && <p className="break-words text-sm" data-i18n-skip>{entry.title}</p>}
              <p className={cn(metadata, 'break-words')} data-i18n-skip>{entry.libraryName} · {entry.format}{entry.isbn && ' · ISBN ' + entry.isbn}</p>
            </div>
            <MetadataActions name={title} removeLabel="清空" onEdit={() => setEdit({ ...resource, mode: 'rename' })}
              onRemove={() => setEdit({ ...resource, mode: 'remove' })} />
          </li>;
        })}
      </ul>
    </MetadataList>}
    {edit && <NameDialog edit={edit} libraryId={libraryId} onClose={() => setEdit(null)}
      onDone={() => { setEdit(null); toast.success('出版社已更新'); query.refresh(); }} />}
  </>;
}
