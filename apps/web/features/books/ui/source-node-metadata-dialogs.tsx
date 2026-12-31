'use client';

import { ImagePlus, Search, Trash2, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { Cover } from '../../../components/book/cover';
import { Button } from '../../../components/ui/button';
import { Select } from '../../../components/ui/select';
import { useToast } from '../../../components/ui/feedback';
import { I18nText, useI18n } from '../../../i18n/provider';
import type { BookView } from '../../../types/book';
import { manualMetadataProviders } from '../application/manual-metadata';
import { applyRecognizedMetadata, searchSourceNodeMetadata, updateSourceNodeMetadata, updateSourceNodePresentation } from '../api/client';
import type { BookContentEntry, SourceNodeMetadataCandidate } from '../model/book-contents';
import { onlyGeneratedFields, type RecognizedMetadataField } from '../model/recognized-metadata';

type SharedProps = Readonly<{
  bookId: string;
  entry: BookContentEntry | null;
  onClose: () => void;
  onSaved: () => void | Promise<void>;
}>;

type EditorProps = SharedProps & Readonly<{
  book: BookView;
}>;

export function SourceNodeMetadataEditor({ bookId, book, entry, onClose, onSaved }: EditorProps) {
  const feedback = useToast();
  const { t } = useI18n();
  const [title, setTitle] = useState('');
  const [description, setDescription] = useState('');
  const [coverFile, setCoverFile] = useState<File | null>(null);
  const [removeCover, setRemoveCover] = useState(false);
  const [coverPreviewUrl, setCoverPreviewUrl] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const coverInputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    setTitle(entry?.title ?? '');
    setDescription(entry?.description ?? '');
    setCoverFile(null);
    setRemoveCover(false);
  }, [entry]);
  useEffect(() => {
    if (!coverFile) {
      setCoverPreviewUrl(null);
      return;
    }
    const previewUrl = URL.createObjectURL(coverFile);
    setCoverPreviewUrl(previewUrl);
    return () => URL.revokeObjectURL(previewUrl);
  }, [coverFile]);
  if (!entry) return null;

  const save = async () => {
    if (!title.trim()) return;
    setSaving(true);
    try {
      await updateSourceNodePresentation(bookId, entry.sourceNodeId, {
        title: title.trim(),
        description: description.trim() || null,
        cover: coverFile,
        removeCover
      });
      await onSaved();
      feedback.success(t('来源目录信息已保存'));
      onClose();
    } catch (reason) {
      feedback.error(reason instanceof Error ? reason.message : t('操作失败'));
    } finally {
      setSaving(false);
    }
  };

  return <div className="fixed inset-0 z-[120] flex items-end justify-center bg-black/45 md:items-center md:p-6" role="dialog" aria-modal="true" aria-label={t('编辑来源目录')}>
    <div className="w-full max-w-xl rounded-t-3xl bg-white p-5 shadow-2xl md:rounded-3xl">
      <div className="flex items-center justify-between"><h2 className="text-lg font-semibold"><I18nText>编辑来源目录</I18nText></h2><button type="button" onClick={onClose} aria-label={t('关闭')}><X size={20} /></button></div>
      <div className="mt-5 grid gap-5 md:grid-cols-[140px_minmax(0,1fr)]">
        <div>
          <div className="text-sm text-stone-600"><I18nText>目录封面</I18nText></div>
          <Cover book={{ id: entry.sourceNodeId, title: entry.title, author: book.author, coverUrl: coverPreviewUrl || (!removeCover ? entry.coverUrl : null) || '', gradient: book.gradient, coverStatus: '' }} className="mt-1.5 aspect-[2/3] w-full rounded-xl shadow-sm" size="small" />
          <input ref={coverInputRef} type="file" accept="image/jpeg,image/png,image/webp" className="hidden" onChange={(event) => { const file = event.target.files?.[0] ?? null; setCoverFile(file); if (file) setRemoveCover(false); event.currentTarget.value = ''; }} />
          <div className="mt-3 grid gap-2">
            <Button variant="secondary" icon={ImagePlus} className="!min-h-9 !rounded-lg !px-3 text-xs" onClick={() => coverInputRef.current?.click()}><I18nText>{entry.coverUrl || coverFile ? '更换封面' : '选择封面'}</I18nText></Button>
            {entry.coverUrl || coverFile ? <Button variant="secondary" icon={Trash2} className="!min-h-9 !rounded-lg !px-3 text-xs" onClick={() => { setCoverFile(null); setRemoveCover(Boolean(entry.coverUrl)); }}><I18nText>移除独立封面</I18nText></Button> : null}
          </div>
          <p className="mt-2 text-xs leading-5 text-stone-500"><I18nText>未单独设置时沿用可读资源或图书封面</I18nText></p>
        </div>
        <div className="grid content-start gap-4">
          <label className="text-sm text-stone-600"><I18nText>标题</I18nText><input value={title} onChange={(event) => setTitle(event.target.value)} className="mt-1.5 w-full rounded-xl border border-stone-200 px-3 py-2.5" /></label>
          <label className="text-sm text-stone-600"><I18nText>简介</I18nText><textarea value={description} onChange={(event) => setDescription(event.target.value)} rows={5} className="mt-1.5 w-full resize-y rounded-xl border border-stone-200 px-3 py-2.5" /></label>
        </div>
      </div>
      <div className="mt-6 flex justify-end gap-2"><Button variant="secondary" onClick={onClose}><I18nText>取消</I18nText></Button><Button loading={saving} disabled={!title.trim()} onClick={() => void save()}><I18nText>保存</I18nText></Button></div>
    </div>
  </div>;
}

export function SourceNodeMetadataRecognitionDialog({ bookId, bookSourceNodeId, entry, onClose, onSaved }: SharedProps & { bookSourceNodeId: string }) {
  const feedback = useToast();
  const { t } = useI18n();
  const [providerId, setProviderId] = useState('');
  const [providers, setProviders] = useState<Awaited<ReturnType<typeof manualMetadataProviders>>>([]);
  const [query, setQuery] = useState('');
  const [candidates, setCandidates] = useState<SourceNodeMetadataCandidate[]>([]);
  const [selectedMetadata, setSelectedMetadata] = useState<SourceNodeMetadataCandidate | null>(null);
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const selectionControllerRef = useRef<AbortController | null>(null);

  useEffect(() => {
    setBusy(false);
    setQuery(entry?.title ?? '');
    setCandidates([]);
    setSelectedMetadata(null);
    setMessage('');
    setProviders([]);
    setProviderId('');
    if (!entry) return;
    const controller = new AbortController();
    void manualMetadataProviders(controller.signal)
      .then((result) => {
        if (controller.signal.aborted) return;
        const enabledProviders = result.filter((provider) => provider.enabled);
        if (!enabledProviders.length) setMessage(t('所有适用的元数据插件均未启用'));
        setProviders(enabledProviders);
        setProviderId(enabledProviders[0]?.id ?? '');
      })
      .catch(() => {
        if (!controller.signal.aborted) feedback.error(t('读取元数据插件失败'));
      });
    return () => { controller.abort(); selectionControllerRef.current?.abort(); };
  }, [entry, feedback, t]);
  if (!entry) return null;

  const target = entry.resourceId ? { scope: "resource" as const, resourceId: entry.resourceId } : entry.sourceNodeId === bookSourceNodeId ? { scope: "book" as const, resourceId: null } : undefined;

  const search = async () => {
    selectionControllerRef.current?.abort();
    const controller = new AbortController();
    selectionControllerRef.current = controller;
    setBusy(true);
    setMessage('');
    try {
      const result = await searchSourceNodeMetadata(bookId, entry.sourceNodeId, providerId, query.trim(), controller.signal, undefined, target);
      if (controller.signal.aborted) return;
      const selected = result.selectedMetadata;
      const displayed = result.candidates.map((item) => item.id === selected?.id && item.source === selected.source ? selected : item);
      if (selected && !displayed.some((item) => item.id === selected.id && item.source === selected.source)) displayed.unshift(selected);
      setCandidates(displayed);
      setSelectedMetadata(result.selectedMetadata);
      setMessage(result.candidates.length ? t('找到 {value0} 条候选', { value0: result.candidates.length }) : result.message || t('没有找到候选'));
    } catch (reason) {
      if (!controller.signal.aborted) feedback.error(reason instanceof Error ? reason.message : t('元数据识别失败'));
    } finally {
      if (!controller.signal.aborted) setBusy(false);
    }
  };

  const apply = async (candidate: SourceNodeMetadataCandidate) => {
    selectionControllerRef.current?.abort();
    const controller = new AbortController();
    selectionControllerRef.current = controller;
    setBusy(true);
    try {
      const resolved = candidate.id === selectedMetadata?.id && candidate.source === selectedMetadata.source ? selectedMetadata
        : candidate.source !== 'ai'
          ? (await searchSourceNodeMetadata(bookId, entry.sourceNodeId, providerId, query.trim(), controller.signal, candidate, target)).selectedMetadata ?? candidate
          : candidate;
      if (controller.signal.aborted) return;
      let linkOnly = false;
      if (target) {
        const fields: RecognizedMetadataField[] = [];
        if (resolved.title?.trim()) fields.push(`${target.scope}.title`);
        if (resolved.description?.trim()) fields.push(`${target.scope}.description`);
        linkOnly = !fields.length && Boolean(resolved.externalEntries?.length);
        if (!fields.length && !linkOnly) throw new Error(t('此条目没有书名或简介，请选择其他条目。'));
        const result = await applyRecognizedMetadata(bookId, { ...target, candidate: resolved, fields }, controller.signal);
        if (!result.appliedFields.length && onlyGeneratedFields(resolved, fields)) {
          throw new Error(t('生成字段未应用：目标已变化或已有内容。'));
        }
      } else {
        await updateSourceNodeMetadata(bookId, entry.sourceNodeId, {
          title: resolved.title?.trim() || entry.title,
          description: resolved.description?.trim() || entry.description
        });
      }
      await onSaved();
      feedback.success(linkOnly ? t('已关联外部条目') : target ? t('已应用所选字段') : t('识别结果已应用到来源目录'));
      onClose();
    } catch (reason) {
      if (!controller.signal.aborted) feedback.error(reason instanceof Error ? reason.message : t('操作失败'));
    } finally {
      if (!controller.signal.aborted) setBusy(false);
    }
  };

  return <div className="fixed inset-0 z-[120] flex items-end justify-center bg-black/45 md:items-center md:p-6" role="dialog" aria-modal="true" aria-label={t('识别来源目录元数据')}>
    <div className="max-h-[85vh] w-full max-w-2xl overflow-y-auto rounded-t-3xl bg-white p-5 shadow-2xl md:rounded-3xl">
      <div className="flex items-center justify-between"><h2 className="text-lg font-semibold"><I18nText>识别来源目录元数据</I18nText></h2><button type="button" onClick={onClose} aria-label={t('关闭')}><X size={20} /></button></div>
      <div className="mt-5 flex flex-col gap-3 sm:flex-row">
        <Select value={providerId} ariaLabel={t('元数据来源')} options={providers.map((provider) => ({ value: provider.id, label: provider.name }))} onChange={setProviderId} className="sm:w-44" disabled={busy || !providers.length} />
        <input value={query} disabled={busy} onChange={(event) => {
          setQuery(event.target.value);
          setCandidates([]);
          setSelectedMetadata(null);
          if (providers.length) setMessage('');
        }} className="min-w-0 flex-1 rounded-xl border border-stone-200 px-3 py-2.5" aria-label={t('识别关键词')} />
        <Button icon={Search} loading={busy} disabled={!query.trim() || !providerId} onClick={() => void search()}><I18nText>搜索</I18nText></Button>
      </div>
      {message ? <p className="mt-4 text-sm text-stone-500">{message}</p> : null}
      <div className="mt-4 grid gap-3">{candidates.map((candidate) => <article key={`${candidate.source}:${candidate.id}`} className="rounded-2xl border border-stone-200 p-4"><div className="flex items-start justify-between gap-4"><div className="min-w-0"><h3 data-i18n-skip className="font-semibold text-stone-900">{candidate.title || entry.title}</h3>{candidate.description ? <p data-i18n-skip className="mt-2 line-clamp-3 text-sm leading-6 text-stone-600">{candidate.description}</p> : null}<p data-i18n-skip className="mt-2 text-xs text-stone-400">{candidate.source}</p></div><Button variant="secondary" disabled={busy} onClick={() => void apply(candidate)}><I18nText>应用</I18nText></Button></div></article>)}</div>
      <div className="mt-6 flex justify-end"><Button variant="secondary" onClick={onClose}><I18nText>关闭</I18nText></Button></div>
    </div>
  </div>;
}
