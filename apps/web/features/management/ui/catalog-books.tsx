'use client';

import { ArrowDown, ArrowUp, SlidersHorizontal, X } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { Select } from '@/components/ui/select';
import { useI18n } from '@/i18n/provider';
import { BookActionController, type BookActionMenuRequest } from '../../books/public';
import {
  SmartFilterBuilder, fetchLibraryFilterSchema, parseSmartFilterRules, serializableSmartFilterRules,
  smartFilterConditionComplete
} from '../../library/public';
import { fetchAdminBooks } from '../api/admin-catalog';
import {
  bookFilters, bookParams, bookSorts, catalogHref, initialDirection,
  type AdminBook, type BookFilters, type BookSort, type BookTab
} from '../model/admin-catalog';
import { actionLink, Empty, Pager, panel } from './admin-controls';
import { BookTable } from './book-table';
import { BulkPanel, BulkShortcut, SelectedActions } from './catalog-bulk';
import { BookGallery, BulkBookList } from './catalog-cards';
import { CatalogState, CatalogToolbar, iconButton } from './catalog-controls';
import type { BookSelection } from './catalog-panel';
import { useAdminQuery } from './use-admin-query';

function AdvancedFilters({ value, onApply, onClose }: {
  value: string; onApply: (filters: string) => void; onClose: () => void;
}) {
  const query = useAdminQuery(fetchLibraryFilterSchema);
  const [draft, setDraft] = useState(() => parseSmartFilterRules(value));
  if (!query.data) return <CatalogState query={query} />;
  const fields = query.data.fields;
  const valid = draft.conditions.length <= query.data.maxConditions && draft.conditions.every((condition) =>
    smartFilterConditionComplete(condition) && fields.some((field) =>
      field.key === condition.field && field.operators.includes(condition.operator)));
  return (
    <div>
      <SmartFilterBuilder fields={fields} rules={draft} onChange={setDraft} />
      <div className="mt-3 flex justify-end gap-2">
        <Button variant="secondary" onClick={onClose}>取消</Button>
        <Button disabled={!valid} onClick={() => onApply(draft.conditions.length ? JSON.stringify(serializableSmartFilterRules(draft)) : '')}>应用筛选</Button>
      </div>
    </div>
  );
}

function BookOrder({ filters, sortBy, change }: {
  filters: BookFilters; sortBy: (sort: BookSort) => void; change: (values: Partial<BookFilters>) => void;
}) {
  const { t } = useI18n();
  const ascending = filters.direction === 'asc';
  const direction = ascending ? t('切换为降序') : t('切换为升序');
  return (
    <div className="ml-auto flex min-w-0 max-w-full items-center gap-1">
      <Select<BookSort> value={filters.sort} ariaLabel={t('图书排序')} size="sm" triggerClassName="max-sm:!gap-1 max-sm:!px-2" className="!min-w-0 w-32"
        menuWidth={180} options={[...bookSorts]} onChange={(sort) => sortBy(sort)} />
      <button className={iconButton} aria-label={direction} title={direction} onClick={() => sortBy(filters.sort)}>
        {ascending ? <ArrowUp size={17} /> : <ArrowDown size={17} />}
      </button>
      <Select value={filters.size} ariaLabel={t('每页显示')} size="sm" triggerClassName="max-sm:!gap-1 max-sm:!px-2" className="!min-w-0 w-28" align="right"
        menuWidth={168} options={['20', '50', '100'].map((size) => ({ value: size, label: t('{count} 本/页', { count: size }) }))}
        onChange={(size) => change({ size })} />
    </div>
  );
}

export function CatalogBooks({ tab, selection }: { tab: BookTab; selection: BookSelection }) {
  const { t, formatNumber } = useI18n();
  const router = useRouter();
  const filters = bookFilters(useSearchParams());
  const { p, size, search, libraryId } = filters;
  const queryString = bookParams(filters);
  const query = useAdminQuery(useCallback((signal) => fetchAdminBooks(signal, queryString, p, size), [queryString, p, size]));
  const [advanced, setAdvanced] = useState(false);
  const [menu, setMenu] = useState<BookActionMenuRequest | null>(null);
  const { data } = query;
  const books = data?.books ?? [];
  const conditions = parseSmartFilterRules(filters.filters).conditions;
  const selectedAll = books.length > 0 && books.every(({ id }) => selection.selected.has(id));
  const constrained = Boolean(libraryId || search || filters.filters || filters.facetId);
  const facetTab = filters.facetKind === 'SERIES' ? 'series' : filters.facetKind === 'TAG' ? 'tags' : 'authors';
  const facetTitle = filters.facetKind === 'SERIES' ? t('系列') : filters.facetKind === 'TAG' ? t('标签') : t('作者');
  const href = (target: number) => catalogHref(tab, { ...filters, p: target });

  function change(values: Partial<BookFilters>) {
    router.push(catalogHref(tab, { ...filters, p: 1, ...values }), { scroll: false });
  }

  function sortBy(sort: BookSort) {
    const direction = sort === filters.sort ? (filters.direction === 'asc' ? 'desc' : 'asc') : initialDirection(sort);
    change({ sort, direction });
  }

  function openMenu(book: AdminBook, anchor: HTMLElement) {
    const rect = anchor.getBoundingClientRect();
    setMenu({
      target: { id: book.id, title: book.title, status: book.statusValue }, anchor,
      position: { x: rect.left + rect.width / 2, y: rect.bottom + 6 }, horizontalAlign: 'center'
    });
  }

  const list = { books, selection, openMenu };
  return (
    <>
      {tab === 'bulk' && <BulkPanel selection={selection} onApplied={query.refresh} />}
      <CatalogToolbar search={search} label="搜索书名、作者、系列或简介" libraryId={libraryId} onChange={change}
        loading={data === undefined} refresh={query.refresh}>
        <Button variant={advanced || conditions.length ? 'primary' : 'secondary'} icon={SlidersHorizontal}
          aria-expanded={advanced} onClick={() => setAdvanced(!advanced)} className="!px-3">
          {conditions.length ? t('筛选 ({count})', { count: formatNumber(conditions.length) }) : t('高级筛选')}
        </Button>
      </CatalogToolbar>
      {filters.facetId && <div className="flex min-w-0 items-center gap-2 rounded-xl bg-[var(--visual-color-app-accent-soft)] px-3 py-1 text-sm">
        <Link className={actionLink + ' shrink-0'} href={catalogHref(facetTab, { libraryId, search: filters.facetName.slice(0, 256) })}>{facetTitle}</Link>
        <span className="min-w-0 truncate" data-i18n-skip>{filters.facetName || filters.facetId}</span>
        <button className={iconButton + ' ml-auto'} aria-label={t('移除分类筛选')}
          onClick={() => change({ facetId: '', facetKind: '', facetName: '' })}><X size={16} /></button>
      </div>}
      {advanced && <AdvancedFilters key={filters.filters} value={filters.filters} onClose={() => setAdvanced(false)}
        onApply={(value) => { setAdvanced(false); change({ filters: value }); }} />}
      <div className="flex min-h-10 flex-wrap items-center justify-between gap-x-4 gap-y-2 text-sm">
        <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
          <label className="flex min-h-10 cursor-pointer items-center gap-2">
            <input type="checkbox" checked={selectedAll} onChange={() => selection.toggle(books)} disabled={!books.length}
              ref={(node) => { if (node) node.indeterminate = !selectedAll && books.some(({ id }) => selection.selected.has(id)); }}
              className="size-4 cursor-pointer accent-[var(--visual-color-app-action-accent)]" />
            {t('全选本页')}
          </label>
          {data && <span className="text-[#706A64]" aria-live="polite">{t('共 {count} 本', { count: formatNumber(data.total) })}</span>}
          {constrained && <button className={actionLink} onClick={() => change({ filters: '', libraryId: '', search: '', facetId: '', facetKind: '', facetName: '' })}>{t('清除筛选')}</button>}
        </div>
        <BookOrder filters={filters} sortBy={sortBy} change={change} />
      </div>
      {!data ? <CatalogState query={query} /> : (
        <div className={cn(tab !== 'books' && panel, 'min-w-0')}>
          {!books.length ? (
            <Empty label={p > 1 ? '本页暂无图书' : constrained ? '没有符合条件的图书' : '暂无可见图书'}>
              {p > 1 ? <Link className={actionLink} href={href(1)}>{t('返回第一页')}</Link> :
                constrained ? <Link className={actionLink} href={catalogHref(tab)}>{t('查看全部图书')}</Link> :
                <Link className={actionLink} href="/admin?page=sources">{t('管理书库来源')}</Link>}
            </Empty>
          ) : tab === 'table' ? (
            <BookTable {...list} filters={filters} onSort={sortBy} onSaved={(book) => { selection.update(book); query.refresh(); }} />
          ) : tab === 'books' ? <BookGallery {...list} /> : <BulkBookList {...list} />}
          <Pager page={p} totalPages={data.totalPages} more={p < data.totalPages} href={href} />
        </div>
      )}
      {tab === 'bulk' ? (
        selection.selected.size > 0 && <BulkShortcut count={selection.selected.size} />
      ) : <SelectedActions selection={selection} onApplied={query.refresh} bulkHref={catalogHref('bulk', filters)} />}
      <BookActionController request={menu} canManage onRequestClose={() => setMenu(null)}
        onChanged={(book) => { if (book) selection.update(book); query.refresh(); }}
        onDeleted={(id) => { selection.remove(id); query.refresh(); }} />
    </>
  );
}
