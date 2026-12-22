'use client';

import { ArrowDown, ArrowUp, Check, Columns3, Download, Pencil, X } from 'lucide-react';
import Link from 'next/link';
import { useEffect, useRef, useState } from 'react';
import { useAppSession } from '@/components/layout/app-session-context';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useToast } from '@/components/ui/feedback';
import { useI18n } from '@/i18n/provider';
import { userDevicePreferenceKey } from '@/lib/user-preferences';
import { updateBulkBookMetadata } from '../../library/public';
import { bookHref, type AdminBook, type BookFilters, type BookSort } from '../model/admin-catalog';
import { booksCsv, cellText, defaultColumns, parseColumns, tableColumns, type ColumnKey } from '../model/book-table';
import { downloadCsv } from './download-csv';
import { actionLink } from './admin-controls';
import { BookCheckbox, BookFormats, BookMenu, type BookListProps } from './catalog-cards';
import { iconButton, metadata, SortIndicator } from './catalog-controls';

type EditField = 'author' | 'seriesName';
type Editing = { id: string; field: EditField };

function EditCell({ book, field, onClose, onSaved }: {
  book: AdminBook; field: EditField; onClose: () => void; onSaved: (book: AdminBook) => void;
}) {
  const { t } = useI18n();
  const toast = useToast();
  const [draft, setDraft] = useState(book[field] ?? '');
  const [saving, setSaving] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  useEffect(() => { input.current?.select(); }, []);
  const fieldName = t(field === 'author' ? '作者' : '系列');

  async function save() {
    if (saving) return;
    const value = draft.trim();
    if (value === (book[field] ?? '')) return onClose();
    setSaving(true);
    try {
      if (!value && !await toast.confirm({
        title: t('清空{field}？', { field: fieldName }), description: book.title,
        confirmLabel: t('确认清空')
      })) return;
      const result = await updateBulkBookMetadata({ ids: [book.id], fields: { [field]: value }, addTags: [], removeTags: [] });
      if (!input.current) return;
      if (result.updated === 0) {
        toast.error('未能更新这本图书，请刷新后重试');
        return;
      }
      toast.success('图书信息已更新');
      onSaved({ ...book, [field]: value || null });
    } catch {
      if (input.current) toast.error('保存失败，请重试');
    } finally {
      setSaving(false);
    }
  }

  return (
    <form className="flex min-w-52 items-center" onSubmit={(event) => { event.preventDefault(); void save(); }}>
      <input ref={input} disabled={saving} value={draft} onChange={(event) => setDraft(event.target.value)}
        onKeyDown={(event) => { if (event.key === 'Escape' && !saving) onClose(); }} aria-label={fieldName}
        className="h-10 min-w-0 flex-1 rounded-lg border border-[#E8A18D] px-2 outline-none focus:ring-2 focus:ring-[#FFE9E2]" />
      <Button className="!min-h-10 w-10 !p-0" variant="ghost" type="submit" icon={Check} loading={saving}
        aria-label={t('保存')} title={t('保存')} />
      <button className={iconButton} type="button" onClick={onClose} disabled={saving} aria-label={t('取消')} title={t('取消')}><X size={15} /></button>
    </form>
  );
}

function storedColumns(key: string) {
  try {
    return parseColumns(window.localStorage.getItem(key));
  } catch {
    return defaultColumns;
  }
}

export function BookTable({ books, selection, openMenu, filters, onSort, onSaved }: BookListProps & {
  filters: BookFilters; onSort: (sort: BookSort) => void; onSaved: (book: AdminBook) => void;
}) {
  const i18n = useI18n();
  const { t } = i18n;
  const session = useAppSession();
  const preference = userDevicePreferenceKey('shuku.admin.book-columns', session?.user?.id);
  const [keys, setKeys] = useState(() => storedColumns(preference));
  const [choosing, setChoosing] = useState(false);
  const [editing, setEditing] = useState<Editing>();
  const toast = useToast();
  const columns = tableColumns.filter(({ key }) => keys.includes(key));

  function changeColumns(next: readonly ColumnKey[]) {
    setKeys(next);
    try {
      window.localStorage.setItem(preference, next.join(','));
    } catch {
      toast.info('当前浏览器无法保存列设置');
    }
  }

  function downloadPage() {
    downloadCsv(booksCsv(books, keys, i18n), t('图书清单-第{page}页.csv', { page: filters.p }));
  }

  function cell(book: AdminBook, key: ColumnKey) {
    const value = cellText(book, key, i18n);
    if (key === 'title') return (
      <Link prefetch={false} data-i18n-skip href={bookHref(book.id)} title={book.title}
        className="line-clamp-2 break-words font-medium hover:text-[#BC3D21]">{book.title}</Link>
    );
    if (key === 'author' || key === 'seriesName') {
      if (book.id === editing?.id && key === editing.field) {
        return <EditCell key={key} book={book} field={key} onClose={() => setEditing(undefined)} onSaved={onSaved} />;
      }
      const label = key === 'author' ? t('编辑《{title}》的作者', { title: book.title }) : t('编辑《{title}》的系列', { title: book.title });
      return (
        <button disabled={Boolean(editing)} onClick={() => setEditing({ id: book.id, field: key })} aria-label={label}
          className="group/edit flex min-h-10 w-full items-center gap-2 text-left enabled:hover:text-[#BC3D21]">
          <span className="line-clamp-2 break-words" data-i18n-skip title={value}>{value || '—'}</span>
          <Pencil size={13} className="shrink-0 text-[#938D86] group-hover/edit:text-[#BC3D21]" />
        </button>
      );
    }
    if (key === 'formats') return <BookFormats book={book} />;
    return <span title={value} data-i18n-skip className="line-clamp-2 break-words">{value || '—'}</span>;
  }

  return <>
    <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 sm:px-4">
      <div className={metadata}>{t('点击作者或系列即可编辑')}</div>
      <div className="flex flex-wrap gap-1">
        <Button className="!px-2.5" variant="ghost" icon={Columns3} aria-expanded={choosing} onClick={() => setChoosing(!choosing)} disabled={Boolean(editing)}>显示列</Button>
        <Button className="!px-2.5" variant="ghost" icon={Download} onClick={downloadPage}>导出本页 CSV</Button>
      </div>
    </div>
    {choosing && (
      <fieldset className="flex flex-wrap gap-x-4 gap-y-1 border-t border-[#F0ECE7] px-4 py-3 text-sm">
        <legend className="sr-only">{t('显示列')}</legend>
        {tableColumns.map(({ key, label }) => (
          <label key={key} className="inline-flex min-h-9 items-center gap-1.5">
            <input type="checkbox" className="size-4 accent-[var(--visual-color-app-action-accent)]"
              checked={keys.includes(key)} disabled={key === 'title' || Boolean(editing)}
              onChange={(event) => changeColumns(event.target.checked ? [...keys, key] : keys.filter((other) => other !== key))} />
            {t(label)}
          </label>
        ))}
        <button onClick={() => changeColumns(defaultColumns)} className={actionLink} disabled={Boolean(editing)}>{t('恢复默认列')}</button>
      </fieldset>
    )}
    <div role="region" aria-label={t('图书表格')} tabIndex={0} className="overflow-x-auto rounded-b-[20px] focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-[#E8A18D]">
      <table className="w-full border-collapse text-left text-sm">
        <thead className="bg-[#F7F4F0] text-xs text-[#635B55]">
          <tr>
            <th scope="col" className="w-12"><span className="sr-only">{t('选择图书')}</span></th>
            {columns.map((column) => {
              const sort = 'sort' in column ? column.sort : null;
              const active = filters.sort === sort;
              const Icon = filters.direction === 'asc' ? ArrowUp : ArrowDown;
              return (
                <th scope="col" key={column.key} className="whitespace-nowrap px-2.5 font-medium"
                  aria-sort={active ? (filters.direction === 'asc' ? 'ascending' : 'descending') : undefined}>
                  {sort ? <button className={cn('inline-flex min-h-11 items-center gap-1 hover:text-[#BC3D21]', active && 'text-[#BC3D21]')}
                    onClick={() => onSort(sort)}>
                    {t(column.label)}{active ? <Icon size={14} /> : <SortIndicator />}
                  </button> : t(column.label)}
                </th>
              );
            })}
            <th scope="col" className="w-12 whitespace-nowrap text-xs font-medium">{t('操作')}</th>
          </tr>
        </thead>
        <tbody className="divide-y divide-[#F0ECE7]">
          {books.map((book) => (
            <tr key={book.id} className={cn('hover:bg-[#FCFAF7]', selection.selected.has(book.id) && 'bg-[#FFF7F3]')}>
              <td className="pl-1"><BookCheckbox book={book} selection={selection} /></td>
              {columns.map(({ key }) => (
                <td key={key} className={cn('max-w-56 px-2.5 py-2 tabular-nums', key === 'title' ? 'min-w-[9rem]' :
                  key === 'author' || key === 'seriesName' ? 'min-w-[7rem]' : 'min-w-24')}>
                  {cell(book, key)}
                </td>
              ))}
              <td className="pr-1"><BookMenu book={book} openMenu={openMenu} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  </>;
}
