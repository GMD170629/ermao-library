'use client';

import { ChevronLeft, ChevronRight, Edit3, GitMerge, Loader2, Search, Trash2 } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Button } from '../../components/ui/button';
import { cn } from '../../components/ui/cn';
import { useToast } from '../../components/ui/feedback';
import { Select } from '../../components/ui/select';
import { I18nText } from '@/i18n/provider';
import { useI18n as useAttributeI18n } from '@/i18n/provider';
import {
  deleteLibraryFacet,
  fetchLibraryFacets,
  mergeLibraryFacets,
  renameLibraryFacet,
  type LibraryFacet,
  type LibraryFacetKind
} from './api/facets';

const tabs: Array<{ key: LibraryFacetKind; label: string }> = [
  { key: 'AUTHOR', label: '作者' }, { key: 'TAG', label: '标签' }, { key: 'SERIES', label: '丛书' }
];

export function ClassificationManagementPanel() {
  const { t: i18nAttribute } = useAttributeI18n();
  const [kind, setKind] = useState<LibraryFacetKind>('AUTHOR');
  const [items, setItems] = useState<LibraryFacet[]>([]);
  const [selectedItems, setSelectedItems] = useState<LibraryFacet[]>([]);
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState('20');
  const [total, setTotal] = useState(0);
  const [totalPages, setTotalPages] = useState(1);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [revision, setRevision] = useState(0);
  const writing = useRef<AbortController | null>(null);
  const [renameItem, setRenameItem] = useState<LibraryFacet | null>(null);
  const [renameValue, setRenameValue] = useState('');
  const [mergeOpen, setMergeOpen] = useState(false);
  const [targetId, setTargetId] = useState('');
  const [deleteItem, setDeleteItem] = useState<LibraryFacet | null>(null);
  const [error, setError] = useState('');
  const toast = useToast();

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    const timer = window.setTimeout(async () => {
      setLoading(true);
      setError('');
      try {
        const data = await fetchLibraryFacets({ kind, page, pageSize: Number(pageSize), search, signal });
        if (signal.aborted) return;
        setItems(data.facets);
        setTotal(data.total);
        setTotalPages(data.totalPages);
      } catch (reason) {
        if (signal.aborted) return;
        setItems([]);
        setTotal(0);
        setError(reason instanceof Error ? reason.message : '读取分类失败');
      } finally {
        if (!signal.aborted) setLoading(false);
      }
    }, 180);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [kind, page, pageSize, search, revision]);

  useEffect(() => () => writing.current?.abort(), []);

  const selectedIds = useMemo(() => selectedItems.map((item) => item.id), [selectedItems]);

  function changeKind(nextKind: LibraryFacetKind) {
    if (nextKind !== kind) setItems([]);
    setKind(nextKind);
    setSelectedItems([]);
    setSearch('');
    setPage(1);
  }

  async function save(apply: (signal: AbortSignal) => Promise<void>, success: string, failure: string) {
    if (writing.current) return;
    const controller = new AbortController();
    const { signal } = controller;
    writing.current = controller;
    setSaving(true);
    try {
      await apply(signal);
      if (signal.aborted) return;
      toast.success(success);
      setRenameItem(null);
      setDeleteItem(null);
      setMergeOpen(false);
      setSelectedItems([]);
      setItems([]);
      setRevision((value) => value + 1);
    } catch (reason) {
      if (!signal.aborted) toast.error(failure, reason instanceof Error ? i18nAttribute(reason.message) : failure);
    } finally {
      if (!signal.aborted) {
        writing.current = null;
        setSaving(false);
      }
    }
  }

  function rename() {
    if (!renameItem || !renameValue.trim()) return;
    return save((signal) => renameLibraryFacet(renameItem, renameValue.trim(), { signal }), '分类已重命名', '重命名失败');
  }

  function openMerge() {
    if (selectedItems.length < 2) return;
    setTargetId(selectedItems[0].id);
    setMergeOpen(true);
  }

  function merge() {
    const target = selectedItems.find((item) => item.id === targetId);
    if (!target) return;
    const sources = selectedItems.filter((item) => item.id !== targetId);
    return save((signal) => mergeLibraryFacets(target, sources, { signal }), '分类已合并', '合并失败');
  }

  function removeCategory() {
    if (!deleteItem) return;
    return save((signal) => deleteLibraryFacet(deleteItem, { signal }), '分类及对应元数据已删除', '删除失败');
  }

  function deleteDescription(item: LibraryFacet) {
    if (item.kind === 'AUTHOR') {
      return i18nAttribute('将从 {value0} 本图书中移除作者“{value1}”。没有其他作者的图书会改为“未知作者”。', { value0: item.bookCount, value1: item.name });
    }
    if (item.kind === 'TAG') {
      return i18nAttribute('将从 {value0} 本图书中移除标签“{value1}”。其他标签不会受到影响。', { value0: item.bookCount, value1: item.name });
    }
    return i18nAttribute('将清除 {value0} 本图书的丛书“{value1}”及对应丛书序号。', { value0: item.bookCount, value1: item.name });
  }

  return (
    <div className="space-y-4">
      <div className="rounded-2xl border border-black/[0.07] bg-white/60 p-5">
        <h2 className="text-base font-semibold text-[#2C2926]"><I18nText>分类治理</I18nText></h2>
        <p className="mt-1 text-sm leading-6 text-[#817B75]"><I18nText>统一作者、标签和丛书命名，并同步维护图书元数据。</I18nText></p>
        <div className="mt-4 flex flex-wrap gap-2">
          {tabs.map((tab) => <button key={tab.key} type="button" onClick={() => changeKind(tab.key)} className={cn('rounded-xl px-4 py-2 text-sm transition', kind === tab.key ? 'bg-[#F9DED4] font-medium text-[#D7462B]' : 'bg-black/[0.035] text-[#6F6963] hover:bg-black/[0.06]')}>{i18nAttribute(tab.label)}</button>)}
        </div>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-3">
        <label className="flex h-11 min-w-[260px] items-center gap-2 rounded-xl border border-black/[0.09] bg-white px-3">
          <Search size={16} className="text-[#8A847E]" /><input value={search} onChange={(event) => { setSearch(event.target.value); setPage(1); setSelectedItems([]); }} placeholder={i18nAttribute("搜索{value0}", { value0: i18nAttribute(tabs.find((tab) => tab.key === kind)?.label ?? '') })} className="min-w-0 flex-1 bg-transparent text-sm outline-none" />
        </label>
        <Button icon={GitMerge} disabled={selectedItems.length < 2} onClick={openMerge}><I18nText>合并所选（</I18nText>{selectedItems.length}）</Button>
      </div>
      {error ? <div className="rounded-2xl bg-red-50 px-4 py-3 text-sm text-red-700">{error}</div> : null}
      <div className="overflow-hidden rounded-2xl border border-black/[0.07] bg-white/65">
        {loading ? <div className="flex min-h-44 items-center justify-center text-sm text-[#817B75]"><Loader2 size={17} className="mr-2 animate-spin" /><I18nText>正在读取分类…</I18nText></div> : items.length === 0 ? <div className="flex min-h-44 items-center justify-center text-sm text-[#817B75]"><I18nText>没有匹配的分类</I18nText></div> : (
          <div className="divide-y divide-black/[0.055]">
            {items.map((item) => <div key={item.id} className="flex items-center gap-3 px-4 py-3.5">
              <input type="checkbox" aria-label={i18nAttribute('选择「{name}」', { name: item.name })}
                disabled={!item.editVersion || (!selectedIds.includes(item.id) && selectedItems.length >= 50)}
                checked={selectedIds.includes(item.id)} onChange={(event) => setSelectedItems((current) => event.target.checked ? [...current.filter((selectedItem) => selectedItem.id !== item.id), item] : current.filter((selectedItem) => selectedItem.id !== item.id))} className="h-4 w-4 accent-[#EF4D2F]" />
              <div className="min-w-0 flex-1"><div className="font-medium text-[#34312E]" data-i18n-skip>{item.name}</div>{item.aliases.length ? <div className="mt-0.5 truncate text-xs text-[#948E88]"><I18nText>曾用名：</I18nText><span data-i18n-skip>{item.aliases.join('、')}</span></div> : null}</div>
              <div className="text-sm tabular-nums text-[#817B75]">{item.bookCount} <I18nText>本</I18nText></div>
              {item.editVersion ? <>
              <Button variant="ghost" icon={Edit3} className="px-3" onClick={() => { setRenameItem(item); setRenameValue(item.name); }}><I18nText>重命名</I18nText></Button>
              <Button variant="ghost" icon={Trash2} className="px-3 text-red-600 hover:bg-red-50 hover:text-red-700" onClick={() => setDeleteItem(item)}><I18nText>删除</I18nText></Button>
              </> : <span className="text-sm text-[#706A64]" title={i18nAttribute('只读条目还关联了当前范围外的图书或资源，需在可管理全部关联的范围内修改。')}>{i18nAttribute('只读')}</span>}
            </div>)}
          </div>
        )}
        {!loading && total > 0 ? (
          <footer className="flex flex-wrap items-center justify-between gap-3 border-t border-black/[0.07] px-4 py-3 text-sm text-[#77716A]">
            <div className="flex items-center gap-3">
              <span><I18nText>共 </I18nText>{total} <I18nText>项</I18nText></span>
              <Select
                value={pageSize}
                onChange={(value) => { setPageSize(value); setPage(1); }}
                ariaLabel={i18nAttribute("每页显示数量")}
                options={[
                  { value: '20', label: '每页 20 项' },
                  { value: '50', label: '每页 50 项' },
                  { value: '100', label: '每页 100 项' }
                ]}
                size="sm"
                align="left"
                className="min-w-[118px]"
              />
            </div>
            <nav className="flex items-center gap-2" aria-label={i18nAttribute("分类治理分页")}>
              <button type="button" disabled={page <= 1 || loading} onClick={() => setPage((current) => Math.max(1, current - 1))} className="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[#DEDAD4] bg-white transition hover:bg-[#F7F4F0] disabled:opacity-40" aria-label={i18nAttribute("上一页")}><ChevronLeft size={16} /></button>
              <span className="min-w-16 text-center text-[#4F4A45]">{page} / {totalPages}</span>
              <button type="button" disabled={page >= totalPages || loading} onClick={() => setPage((current) => Math.min(totalPages, current + 1))} className="inline-flex h-9 w-9 items-center justify-center rounded-xl border border-[#DEDAD4] bg-white transition hover:bg-[#F7F4F0] disabled:opacity-40" aria-label={i18nAttribute("下一页")}><ChevronRight size={16} /></button>
            </nav>
          </footer>
        ) : null}
      </div>

      {renameItem ? <Modal title={i18nAttribute("重命名“{value0}”", { value0: renameItem.name })} onClose={() => !saving && setRenameItem(null)}>
        <input autoFocus value={renameValue} onChange={(event) => setRenameValue(event.target.value)} onKeyDown={(event) => { if (event.key === 'Enter') void rename(); }} className="h-11 w-full rounded-xl border border-black/[0.1] bg-white px-4 outline-none focus:border-[#E9A18D]" />
        <div className="mt-5 flex justify-end gap-2"><Button variant="secondary" disabled={saving} onClick={() => setRenameItem(null)}><I18nText>取消</I18nText></Button><Button loading={saving} onClick={() => void rename()}><I18nText>保存</I18nText></Button></div>
      </Modal> : null}

      {mergeOpen ? <Modal title={i18nAttribute("合并 {value0} 个分类", { value0: selectedItems.length })} onClose={() => !saving && setMergeOpen(false)}>
        <p className="mb-4 text-sm leading-6 text-[#746E68]"><I18nText>选择保留的规范名称，其余名称会作为别名保留，关联图书不会丢失。</I18nText></p>
        <Select value={targetId} options={selectedItems.map((item) => ({ value: item.id, label: `${item.name}（${item.bookCount} 本）`, translate: false }))} onChange={setTargetId} ariaLabel={i18nAttribute("保留的分类名称")} className="w-full" />
        <div className="mt-5 flex justify-end gap-2"><Button variant="secondary" disabled={saving} onClick={() => setMergeOpen(false)}><I18nText>取消</I18nText></Button><Button loading={saving} icon={GitMerge} onClick={() => void merge()}><I18nText>确认合并</I18nText></Button></div>
      </Modal> : null}

      {deleteItem ? <Modal title={i18nAttribute("删除“{value0}”", { value0: deleteItem.name })} onClose={() => !saving && setDeleteItem(null)}>
        <p className="rounded-2xl bg-red-50 px-4 py-3 text-sm leading-6 text-red-800">{deleteDescription(deleteItem)}</p>
        <p className="mt-3 text-sm leading-6 text-[#746E68]"><I18nText>此操作会同步修改图书元数据，请确认后再继续。</I18nText></p>
        <div className="mt-5 flex justify-end gap-2"><Button variant="secondary" disabled={saving} onClick={() => setDeleteItem(null)}><I18nText>取消</I18nText></Button><Button variant="danger" loading={saving} icon={Trash2} onClick={() => void removeCategory()}><I18nText>确认删除</I18nText></Button></div>
      </Modal> : null}
    </div>
  );
}

function Modal({ title, children, onClose }: { title: string; children: React.ReactNode; onClose: () => void }) {
  return <div className="fixed inset-0 z-[90] flex items-end justify-center bg-[#241F1C]/35 p-0 backdrop-blur-[2px] md:items-center md:p-6" role="dialog" aria-modal="true"><div className="w-full max-w-md rounded-t-3xl bg-[#FFFEFC] p-6 shadow-2xl md:rounded-3xl"><div className="mb-5 flex items-center justify-between"><h3 className="text-lg font-semibold text-[#2E2A27]">{title}</h3><button type="button" onClick={onClose} className="text-sm text-[#817B75]"><I18nText>关闭</I18nText></button></div>{children}</div></div>;
}
