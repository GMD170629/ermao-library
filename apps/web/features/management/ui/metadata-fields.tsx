'use client';

import { checkStyle, fieldInput, AdminDialog } from './admin-dialog';
import { ArrowLeft, ArrowUpRight, CalendarDays, Hash, Pencil, Plus, RefreshCw, ToggleRight, Type } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { useAppSession } from '@/components/layout/app-session-context';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useToast } from '@/components/ui/feedback';
import { Select } from '@/components/ui/select';
import type { LibraryAdminField, LibraryAdminFieldBook } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { createField, fetchFieldBooks, fetchFields, removeField, renameField, setFieldValues } from '../api/admin-metadata';
import { bookHref, catalogHref, commonFilters, toggleSelection, type SelectedBook, type Selection } from '../model/admin-catalog';
import { fieldBookFilters, fieldKinds, fieldStatus, fieldValueLabel, type FieldKind, type FieldStatus } from '../model/admin-metadata';
import { actionLink, subtle } from './admin-controls';
import { CatalogToolbar, metadata, SearchField } from './catalog-controls';
import {
  MetadataActions, MetadataList, metadataRow, MetadataState, rowTitle
} from './metadata-controls';
import { useAdminQuery } from './use-admin-query';
import { fieldDefinitionsHref } from '../../settings/navigation';

const icons = { TEXT: Type, NUMBER: Hash, DATE: CalendarDays, BOOLEAN: ToggleRight };
type DefinitionEdit = { mode: 'create' } | { mode: 'rename' | 'delete'; field: LibraryAdminField };

function DefinitionDialog({ edit, onDone, onClose }: {
  edit: DefinitionEdit; onDone: (created: string | null) => void; onClose: () => void;
}) {
  const { t, formatNumber } = useI18n();
  const [name, setName] = useState(edit.mode === 'create' ? '' : edit.field.name);
  const [kind, setKind] = useState<FieldKind>(edit.mode === 'create' ? 'TEXT' : edit.field.kind);
  const deleting = edit.mode === 'delete';
  const valid = name.trim() && (edit.mode !== 'rename' || edit.field.name !== name.trim());

  async function save(signal: AbortSignal) {
    if (edit.mode === 'create') return createField(signal, { name: name.trim(), kind });
    if (edit.mode === 'rename') await renameField(signal, edit.field, name.trim());
    else await removeField(signal, edit.field);
    return null;
  }

  return <AdminDialog title={deleting ? '删除自定义字段' : edit.mode === 'create' ? '新建自定义字段' : '重命名字段'}
    confirm={deleting ? '确认删除' : edit.mode === 'create' ? '创建字段' : '保存更改'} danger={deleting} disabled={!valid}
    onClose={onClose} onApply={save} onDone={onDone}>
    {deleting ? <>
      <p data-i18n-skip className="break-words text-base font-semibold">{edit.field.name}</p>
      <p className="rounded-xl bg-red-50 p-3 leading-6 text-red-800">
        {t('将删除所有书库中的这个字段，并清除 {count} 本图书的字段值。此操作无法撤销。', { count: formatNumber(edit.field.filled) })}
      </p>
    </> : <>
      <label className="block font-medium">{t('字段名称')}
        <input data-initial-focus className={fieldInput} value={name} required maxLength={64}
          placeholder={t('例如，藏书编号')} onChange={(event) => setName(event.target.value)} />
      </label>
      {edit.mode === 'create' && <>
        <div className="space-y-2">
          <p className="font-medium">{t('字段类型')}</p>
          <Select<FieldKind> value={kind} ariaLabel={t('字段类型')} className="w-full" onChange={setKind}
            options={Object.entries(fieldKinds).map(([value, label]) => ({ value, label }))} />
        </div>
        <p className={subtle}>{t('所有书库共用字段定义。创建后可以改名，类型固定。')}</p>
      </>}
    </>}
  </AdminDialog>;
}

export function FieldDefinitions() {
  return <MetadataFields definitions />;
}

export function MetadataFields({ definitions = false }: { definitions?: boolean }) {
  const { t, formatNumber } = useI18n();
  const isAdmin = useAppSession()?.authorization?.isAdmin;
  const canDefine = definitions && isAdmin;
  const toast = useToast();
  const router = useRouter();
  const { search, p } = commonFilters(useSearchParams());
  const query = useAdminQuery(useCallback((signal) => fetchFields(signal, search, p), [search, p]));
  const [edit, setEdit] = useState<DefinitionEdit | null>(null);
  const { data } = query;
  const href = (page: number, term = search) => definitions
    ? fieldDefinitionsHref(term, page) : catalogHref('fields', { search: term, p: page });
  const toBooks = (field: string) => catalogHref('fields', { field, from: p, q: search, origin: definitions ? 'definitions' : '' });

  function saved(created: string | null) {
    setEdit(null);
    toast.success(created ? '字段已创建' : edit?.mode === 'delete' ? '字段已删除' : '字段已重命名');
    if (created) router.push(toBooks(created));
    else query.refresh();
  }

  return <>
    <div className="flex flex-wrap items-center gap-2.5 [&>form]:flex-[1_1_12rem]">
      <SearchField key={search} value={search} label="搜索字段名称" onSubmit={(value) => router.push(href(1, value))} />
      <div className="flex items-center gap-2.5 max-sm:flex-auto">
        {canDefine && <Button icon={Plus} onClick={() => setEdit({ mode: 'create' })}>新建字段</Button>}
        {!definitions && isAdmin && <Link href={fieldDefinitionsHref(search, p)} className={actionLink + ' min-h-11'}>
          {t('管理字段定义')}<ArrowUpRight size={15} />
        </Link>}
        <Button variant="secondary" icon={RefreshCw} loading={data === undefined} className="ml-auto w-11 !px-0"
          onClick={query.refresh} title={t('刷新')} aria-label={t('刷新')} />
      </div>
    </div>
    <div className="flex flex-wrap items-center justify-between gap-3">
      <p className={subtle}>{definitions ? t('所有书库共用字段定义。创建后可以改名，类型固定。') : t('字段值按图书保存，不会写入原文件。')}</p>
      {data && <span className={subtle}>{data.total === 1 ? t('共 1 项') : t('共 {count} 项', { count: formatNumber(data.total) })}</span>}
    </div>
    {!data ? <MetadataState query={query} /> : <MetadataList page={p} href={href} total={data.total}
      empty={search ? '没有匹配的字段' : isAdmin ? '还没有自定义字段，可以添加藏书编号、购入日期或签名本标记。' : '请联系管理员创建自定义字段。'}>
      <ul className="divide-y divide-[#EEEAE5]">
        {data.items.map((field) => {
          const Icon = icons[field.kind];
          return <li key={field.id} className={cn(metadataRow, 'py-4')}>
            <span className="flex size-10 shrink-0 items-center justify-center rounded-xl bg-[#FFF0EA] text-[#C44325]"><Icon size={20} /></span>
            <Link href={toBooks(field.id)} prefetch={false} className="min-w-0 flex-1 text-sm sm:flex sm:items-center sm:gap-3">
              <span className="min-w-0 flex-1">
                <span className={rowTitle} data-i18n-skip>{field.name}</span>
                <span className={cn(metadata, 'ml-2 inline-block')}>{t(fieldKinds[field.kind])}</span>
              </span>
              <span className="mt-1 flex flex-wrap items-center gap-x-4 sm:mt-0">
                <span className={metadata}>{field.filled === 1 ? t('已填写 1 本') : t('已填写 {count} 本', { count: formatNumber(field.filled) })}</span>
                <span className={actionLink}>{t('管理字段值')}<ArrowUpRight size={15} /></span>
              </span>
            </Link>
            {canDefine && <MetadataActions name={field.name} removeLabel="删除" onEdit={() => setEdit({ mode: 'rename', field })}
              onRemove={() => setEdit({ mode: 'delete', field })} />}
          </li>;
        })}
      </ul>
    </MetadataList>}
    {edit && <DefinitionDialog edit={edit} onDone={saved} onClose={() => setEdit(null)} />}
  </>;
}

type ValueEdit = { field: LibraryAdminField; books: SelectedBook[]; initial?: string | null };

function ValueDialog({ edit, onDone, onClose }: { edit: ValueEdit; onDone: () => void; onClose: () => void }) {
  const { t, formatNumber } = useI18n();
  const { field, books, initial } = edit;
  const [value, setValue] = useState(initial ?? '');
  const [clear, setClear] = useState(false);
  const multiple = initial === undefined;
  const number = field.kind === 'NUMBER';
  const date = field.kind === 'DATE';
  const valid = clear || (value.trim() && value.trim() !== initial);

  return <AdminDialog title={multiple ? '批量填写' : '编辑字段值'} confirm={clear ? '确认清空' : '保存字段值'}
    disabled={!valid} danger={clear} onDone={onDone} onClose={onClose}
    onApply={(signal) => setFieldValues(signal, field.id, {
      revision: field.revision, bookIds: books.map(({ id }) => id), value: clear ? null : value.trim()
    })}>
    <div className="space-y-1 rounded-xl border border-[#E6E1DB] bg-white p-3">
      <span className="break-words font-semibold" data-i18n-skip>{field.name}</span>
      <span className={cn(metadata, 'ml-2')}>{t(fieldKinds[field.kind])}</span>
      <p className="max-h-24 overflow-auto break-words text-sm leading-6" data-i18n-skip>{books.map(({ title }) => title).join(' · ')}</p>
    </div>
    {(multiple || initial !== null) && <label className="flex min-h-8 cursor-pointer items-center gap-2">
      <input type="checkbox" className={checkStyle} checked={clear} onChange={(event) => setClear(event.target.checked)} />
      {t('清空字段值')}
    </label>}
    {clear ? <p className="text-red-700">{t('将清空所选 {count} 本图书的这个字段。', { count: formatNumber(books.length) })}</p>
      : field.kind === 'BOOLEAN' ? <div role="radiogroup" aria-label={t('字段值')} className="flex gap-4">
        {['true', 'false'].map((option) => <label className="flex min-h-10 cursor-pointer items-center gap-2" key={option}>
          <input type="radio" name="flag" value={option} className={checkStyle} checked={value === option} onChange={() => setValue(option)} />
          {t(option === 'true' ? '是' : '否')}
        </label>)}
      </div> : <label className="block font-medium">{t('字段值')}
        <input className={fieldInput} type={date ? 'date' : 'text'} data-initial-focus required
          maxLength={1000} inputMode={number ? 'decimal' : undefined}
          placeholder={number ? t('例如，39.90') : undefined} value={value} onChange={(event) => setValue(event.target.value)} />
        {number && <span className={metadata}>{t('支持正负整数和小数，整数部分最多 32 位，小数部分最多 16 位。')}</span>}
      </label>}
    {multiple && !clear && <p className={subtle}>
      {t('将为所选 {count} 本图书填写相同的值，已有值会被覆盖。', { count: formatNumber(books.length) })}
    </p>}
  </AdminDialog>;
}

function Value({ book, field }: { book: LibraryAdminFieldBook; field: LibraryAdminField }) {
  const { t, locale } = useI18n();
  if (book.value === null) return <span className={metadata}>{t('未填写')}</span>;
  if (field.kind === 'BOOLEAN') return <>{t(book.value === 'true' ? '是' : '否')}</>;
  return <span data-i18n-skip>{fieldValueLabel(book.value, field.kind, locale)}</span>;
}

export function FieldBooks({ fieldId }: { fieldId: string }) {
  const { t, formatNumber } = useI18n();
  const toast = useToast();
  const router = useRouter();
  const params = useSearchParams();
  const filters = fieldBookFilters(params);
  const { search, libraryId, p, status } = filters;
  const from = Number(params.get('from'));
  const isAdmin = useAppSession()?.authorization?.isAdmin;
  const definitions = isAdmin && params.get('origin') === 'definitions';
  const origin = {
    q: (params.get('q') ?? '').slice(0, 256),
    from: Number.isInteger(from) && from > 0 && from <= 1_000_000 ? from : 1,
    origin: definitions ? 'definitions' : ''
  };
  const back = definitions ? fieldDefinitionsHref(origin.q, origin.from) : catalogHref('fields', { search: origin.q, p: origin.from });
  const query = useAdminQuery(useCallback((signal) => fetchFieldBooks(signal, fieldId, { libraryId, p, search, status }),
    [fieldId, libraryId, p, search, status]));
  const { data } = query;
  const [edit, setEdit] = useState<ValueEdit | null>(null);
  const [selection, setSelection] = useState<{ revision: number; items: Selection } | null>(null);
  const selected = selection?.revision === data?.field.revision ? selection?.items : undefined;
  const showBoolean = data?.field.kind === 'BOOLEAN' || status === 'true' || status === 'false';
  const statuses = fieldStatus.filter(({ value }) => showBoolean || (value !== 'true' && value !== 'false'));
  const all = Boolean(data?.items.length && data.items.every(({ id }) => selected?.has(id)));
  const href = (page: number) => catalogHref('fields', { ...filters, field: fieldId, ...origin, p: page });

  function change(values: Partial<typeof filters>) {
    router.push(catalogHref('fields', { ...filters, field: fieldId, ...origin, p: 1, ...values }), { scroll: false });
  }

  function toggle(books: LibraryAdminFieldBook[]) {
    if (!data) return;
    const next = toggleSelection(selected ?? new Map(), books);
    if (next === selected) return toast.error('每次最多选择 500 本图书');
    setSelection({ revision: data.field.revision, items: next });
  }

  function refresh() {
    setSelection(null);
    query.refresh();
  }

  return <>
    <Link className={actionLink + ' min-h-9'} href={back}><ArrowLeft size={15} />{definitions ? t('返回字段定义') : t('返回字段列表')}</Link>
    {data && <div className="flex flex-wrap items-center gap-3">
      <h2 className="break-words text-xl font-semibold" data-i18n-skip>{data.field.name}</h2>
      <span className={subtle}>{t(fieldKinds[data.field.kind])}</span>
    </div>}
    <CatalogToolbar search={search} label="搜索书名、作者或字段值" libraryId={libraryId} onChange={change} refresh={refresh} loading={data === undefined}>
      <Select<FieldStatus> ariaLabel={t('填写状态')} className="!min-w-0 max-sm:w-[7rem] sm:w-40" menuWidth={168} align="right"
        triggerClassName="max-sm:!px-2" value={status} options={statuses} onChange={(status) => change({ status })} />
    </CatalogToolbar>
    {!data ? <MetadataState query={query} /> : <>
      <div className="flex flex-wrap items-center gap-3 text-sm">
        <label className="flex min-h-10 cursor-pointer items-center gap-2">
          <input type="checkbox" checked={all} onChange={() => toggle(data.items)} disabled={!data.items.length} className={checkStyle}
            ref={(node) => { if (node) node.indeterminate = !all && data.items.some(({ id }) => selected?.has(id)); }} />
          {t('全选本页')}
        </label>
        <span className={subtle}>{data.total === 1 ? t('共 1 本') : t('共 {count} 本', { count: formatNumber(data.total) })}</span>
        {selected?.size ? <button className={actionLink} onClick={() => setSelection(null)}>{t('取消选择')}</button> : null}
        <Button icon={Pencil} className="ml-auto" disabled={!selected?.size} variant={selected?.size ? 'primary' : 'secondary'}
          onClick={() => { if (selected?.size) setEdit({ field: data.field, books: Array.from(selected.values()) }); }}>
          {selected?.size ? t('批量填写 ({count})', { count: formatNumber(selected.size) }) : t('批量填写')}
        </Button>
      </div>
      <MetadataList total={data.total} page={p} href={href} empty="没有符合条件的图书">
        <ul className="divide-y divide-[#EEEAE5]">
          {data.items.map((book) => <li className={cn(metadataRow, selected?.has(book.id) && 'bg-[#FFF6F1]')} key={book.id}>
            <label className="flex min-h-10 w-6 shrink-0 items-center justify-center">
              <input className={checkStyle} type="checkbox" checked={selected?.has(book.id) ?? false}
                onChange={() => toggle([book])} aria-label={t('选择《{title}》', { title: book.title })} />
            </label>
            <div className="min-w-0 flex-1 sm:flex sm:items-center sm:gap-4">
              <div className="min-w-0 sm:flex-1">
                <Link className={rowTitle} href={bookHref(book.id)} data-i18n-skip prefetch={false}>{book.title || t('未命名')}</Link>
                <p className={cn(metadata, 'break-words')} data-i18n-skip>{book.author && book.author + ' · '}{book.libraryName}</p>
              </div>
              <p className="mt-1 break-words text-sm sm:mt-0 sm:w-2/5"><Value book={book} field={data.field} /></p>
            </div>
            <Button icon={Pencil} variant="ghost" className="!px-2" aria-label={t('编辑《{title}》的字段值', { title: book.title })}
              onClick={() => setEdit({ field: data.field, books: [book], initial: book.value })}>
              {book.value === null ? t('填写') : t('编辑')}
            </Button>
          </li>)}
        </ul>
      </MetadataList>
    </>}
    {edit && <ValueDialog edit={edit} onClose={() => setEdit(null)}
      onDone={() => { setEdit(null); toast.success('字段值已保存'); refresh(); }} />}
  </>;
}
