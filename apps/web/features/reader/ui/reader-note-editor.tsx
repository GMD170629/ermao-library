import { BookOpen, Check, Pencil, RotateCcw, Search, Trash2 } from 'lucide-react';
import { ReaderActionSheet, ReaderConfirmation } from './reader-action-sheet';
import { useState, type CSSProperties } from 'react';
import { useI18n } from '@/i18n/provider';
import { createId } from '../../../lib/reader/v5-storage';
import {
  markColors, markStyles, markTint, noteTags, sameAnnotation, type Annotation, type MarkChange, type MarkColor, type MarkStyle
} from '../v3/notebook';
import { copyText } from '../v3/note-sharing';
import type { NoteDraft, TextActions, TextTools } from '../v3/use-text-tools';
import { readerAction, readerField } from './reader-lookup';

export function useMarkLabels() {
  const { t } = useI18n();
  return {
    yellow: t('黄色'), green: t('绿色'), blue: t('蓝色'), pink: t('粉色'), purple: t('紫色'),
    highlight: t('高亮'), underline: t('下划线'), wavy: t('波浪线'), strike: t('删除线')
  };
}

export function markPreview(style: MarkStyle, tint: string): CSSProperties {
  return style === 'highlight' ? { backgroundColor: tint + '55' } : {
    textDecorationLine: style === 'strike' ? 'line-through' : 'underline', textDecorationColor: tint,
    textUnderlineOffset: '0.22em', textDecorationThickness: '0.11em', textDecorationStyle: style === 'wavy' ? 'wavy' : 'solid'
  };
}

type Props = { tools: TextTools; actions: TextActions };
const surface = 'shuku-reader-control-border pointer-events-auto fixed z-[60] rounded-2xl border bg-[var(--shuku-reading-paper)] text-inherit shadow-xl';

function useQuoteActions({ tools, actions }: Props, quote: string) {
  const { t } = useI18n();
  const [error, setError] = useState('');
  function image() {
    actions.setPicture({
      quote, title: t('《{title}》', { title: tools.title }), filename: tools.title,
      author: tools.author?.trim() ?? ''
    });
    tools.reader.clearSelection();
  }
  async function copy() {
    setError('');
    try {
      await copyText(quote);
      tools.reader.clearSelection();
      actions.tell({ message: t('已复制') });
    } catch { setError(t('操作未完成，请重试')); }
  }
  return { copy, image, error };
}

export function SelectionToolbar(props: Props) {
  const { tools, actions } = props;
  const selection = actions.selection!;
  const { t } = useI18n();
  const { error, copy, image } = useQuoteActions(props, selection.quote);
  const { top, left, right, bottom } = selection.rect;
  const extended = Boolean(tools.speakSelection);
  const width = Math.min(window.innerWidth - 20, extended ? 372 : 336);
  const offset = extended ? 114 : 72;
  const placeAbove = top >= offset + 23 || bottom + offset + 8 > window.innerHeight;
  const y = Math.max(12, Math.min(window.innerHeight - offset, placeAbove ? top - offset : bottom + 16));
  const x = Math.max(10, Math.min(window.innerWidth - width - 10, (left + right - width) / 2));
  const button = readerAction + ' flex-1 !px-1';
  return <div role="toolbar" data-reader-control="true" aria-label={t('选中文字')} className={surface + ' p-1'}
    style={{ left: x, width, top: 'max(calc(var(--shuku-safe-area-top, 0px) + 4px), ' + y + 'px)' }}
    onMouseDown={(event) => event.preventDefault()} onClick={(event) => event.stopPropagation()}>
    <div className={extended ? 'grid grid-cols-4' : 'flex justify-around overflow-x-auto'}>
      <button type="button" className={button} onClick={() => void copy()}>{t('复制')}</button>
      <button type="button" className={button} onClick={() => void actions.create(selection, false)}>{t('划线')}</button>
      <button type="button" className={button} onClick={() => void actions.create(selection, true)}>{t('笔记')}</button>
      {tools.speakSelection && <button type="button" className={button} onClick={() => {
        tools.reader.clearSelection();
        tools.speakSelection?.(selection.anchor);
      }}>{t('朗读')}</button>}
      <button type="button" className={button} onClick={() => actions.find(selection.quote)}>{t('搜索')}</button>
      {tools.visitPdf && <button type="button" className={button} onClick={() => {
        actions.setLookup(selection.quote);
        tools.reader.clearSelection();
      }}>{t('查译')}</button>}
      <button type="button" aria-label={t('书摘图片')} className={button} onClick={image}>{t('图片')}</button>
      {extended && <button type="button" className={button} aria-label={t('取消选择')}
        onClick={() => tools.reader.clearSelection()}>{t('取消')}</button>}
    </div>
    {error && <div role="status" className="p-1 text-center text-xs">{error}</div>}
    {!extended && <button type="button" className="sr-only focus:not-sr-only" onClick={() => tools.reader.clearSelection()}>{t('取消选择')}</button>}
  </div>;
}

export function MarkChoices({ value, pickColor, pickStyle, filter }: {
  value: { color: MarkColor | ''; style: MarkStyle | '' };
} & ({ filter: true; pickColor: (color: MarkColor | '') => void; pickStyle: (style: MarkStyle | '') => void } |
     { filter?: false; pickColor: (color: MarkColor) => void; pickStyle: (style: MarkStyle) => void })) {
  const { t } = useI18n();
  const labels = useMarkLabels();
  return <div className="my-1">
      <div role="group" aria-label={t('标记颜色')} className="flex items-center justify-around">
        {markColors.map((color) => <button key={color} type="button" aria-label={labels[color]} aria-pressed={color === value.color}
          className={readerAction} onClick={() => filter && color === value.color ? pickColor('') : pickColor(color)}>
          <span className="flex size-6 items-center justify-center rounded-full" style={{ background: markTint[color], outline: value.color === color ? '2px solid currentColor' : '', outlineOffset: 3 }}>
            {value.color === color && <Check size={16} className="text-black"/>}
          </span>
        </button>)}
        {filter && <button type="button" className={readerAction + ' opacity-70'} disabled={!value.color && !value.style}
          aria-label={t('重置筛选')} title={t('重置筛选')} onClick={() => { pickColor(''); pickStyle(''); }}><RotateCcw size={18}/></button>}
      </div>
      <div role="group" aria-label={t('标记样式')} className="mb-1 mt-1 flex flex-wrap justify-between gap-1">
        {markStyles.map((style) => <button key={style} type="button" aria-pressed={value.style === style}
          className={readerAction + ' !px-1.5 flex-1 ' + (style === value.style ? 'bg-current/10 ring-1 ring-inset ring-current' : '')}
          onClick={() => filter && style === value.style ? pickStyle('') : pickStyle(style)}><span style={markPreview(style, markTint[value.color || 'yellow'])}>{labels[style]}</span></button>)}
      </div>
  </div>;
}

function MarkQuote({ value, compact }: { value: Annotation; compact?: boolean }) {
  return <blockquote className={'whitespace-pre-wrap break-words border-l-2 pl-3 text-[15px] leading-7 ' +
    (compact ? 'mb-2 line-clamp-2' : 'mb-3 max-h-32 overflow-auto')}
    style={{ borderColor: markTint[value.color] }} data-pwa-scroll="true">
    <span style={markPreview(value.style, markTint[value.color])}>{value.quote}</span>
  </blockquote>;
}

function NoteAlert({ failed, conflict, changed, error }: {
  failed: boolean; conflict: boolean; changed: boolean; error?: string
}) {
  const { t } = useI18n();
  if (!error && !failed && !conflict && !changed) return null;
  return <p role="alert" className="mt-2 text-sm">
    {error || (failed ? t('未能保存，请检查本机可用空间') : conflict
      ? t('这条笔记有多个版本，请在标注列表中选择') : t('这条笔记已被修改，请查看最新内容'))}
  </p>;
}

function MarkSheet({ id, tools, actions }: Props & { id: string }) {
  const { t } = useI18n();
  const [pending, setPending] = useState(0);
  const note = tools.notebook.notes.find((item) => item.id === id);
  const conflict = tools.notebook.conflicts.some((item) => item.id === id);
  async function restyle(change: MarkChange) {
    setPending((count) => count + 1);
    try { await tools.notebook.restyle(id, change); }
    finally { setPending((count) => count - 1); }
  }
  function close() { if (!pending) actions.edit(null); }
  return <ReaderActionSheet kind="note" title={t('已划线')} close={close}>
    <div data-pwa-scroll="true" className="min-h-0 overflow-auto overscroll-contain px-4 py-3 sm:px-5">
      {note && <MarkQuote value={note} compact/>}
      {note && !conflict && <MarkChoices value={note} pickColor={(color) => void restyle({ color })}
        pickStyle={(style) => void restyle({ style })}/>}
      <NoteAlert failed={tools.notebook.localFailed} conflict={conflict} changed={!note}/>
    </div>
    <div className="reader-action-row shuku-reader-control-border shrink-0 border-t p-4 sm:px-5">
      <button type="button" disabled={!!pending || !note || conflict} onClick={() => { if (note) actions.openEditor(note, true); }}>
        <Pencil/>{t('写笔记')}
      </button>
      <button type="button" disabled={!!pending} onClick={close}><Check/>{t('完成')}</button>
    </div>
  </ReaderActionSheet>;
}

export function NoteEditor({ draft, ...props }: Props & { draft: NoteDraft; parent?: string }) {
  return draft.mode === 'mark' ? <MarkSheet {...props} id={draft.id}/> : <NoteForm {...props} draft={draft}/>;
}

function NoteForm({ draft, parent, ...props }: Props & { draft: Exclude<NoteDraft, { mode: 'mark' }>; parent?: string }) {
  const { tools, actions } = props;
  const { t } = useI18n();
  const [value, setValue] = useState(draft.value);
  const [tags, setTags] = useState(value.tags.join(', '));
  const [confirm, setConfirm] = useState<'discard' | 'delete' | null>(null);
  const [busy, setBusy] = useState(false);
  const [missing, setMissing] = useState(() => actions.missingPdfTarget(draft.value));
  const previous = draft.value.anchor.edition !== tools.reader.marks.edition;
  const { error, copy, image } = useQuoteActions(props, value.quote);
  const conflict = tools.notebook.conflicts.some((entry) => entry.id === draft.id);
  const changed = !!draft.id && (conflict || !sameAnnotation(tools.notebook.notes.find((item) => item.id === draft.id), draft.value));
  const dirty = value !== draft.value || tags !== draft.value.tags.join(', ');
  function close() {
    if (busy) return;
    if (confirm) setConfirm(null);
    else if (dirty) setConfirm('discard');
    else actions.edit(null);
  }
  async function save(deleting = false) {
    if (busy || (changed && deleting)) return;
    setBusy(true);
    const id = changed ? undefined : draft.id;
    const ok = deleting && id ? await tools.notebook.remove([id], draft.value)
      : await tools.notebook.save(id ?? createId('note'), { ...value, tags: noteTags(tags), updatedAt: Date.now() }, id ? draft.value : undefined);
    setBusy(false);
    if (ok) {
      actions.edit(null);
      actions.tell({ message: deleting ? t('已删除标注') : t('已保存') });
    }
  }
  async function viewPassage() {
    if (previous || missing) {
      actions.find(value.quote);
      return;
    }
    setBusy(true);
    const moved = await actions.preview(value, true);
    setBusy(false);
    if (moved) actions.edit(null);
    else setMissing(true);
  }
  const title = draft.mode === 'write' ? t('写笔记') : t('编辑标注');
  return <ReaderActionSheet kind="note" parent={parent} title={title} close={close}>
    <form className="flex min-h-0 flex-col" onSubmit={(event) => { event.preventDefault(); if (!confirm) void save(); }}>
      <div data-pwa-scroll="true" className="min-h-0 overflow-auto overscroll-contain px-4 pb-4 pt-1 sm:px-5">
        <div className="flex items-center gap-1">
          <span className="min-w-0 flex-1 truncate text-xs opacity-70">{value.chapter}</span>
          <button type="button" className={readerAction} onClick={() => void copy()}>{t('复制')}</button>
          <button type="button" className={readerAction} onClick={image}>{t('书摘图片')}</button>
        </div>
        <MarkQuote value={value}/>
        {draft.id && !changed && !dirty && (previous || missing) && <p className="text-xs opacity-75">
          {previous ? t('原书版本已变，已保留书摘') : t('找不到原文，书摘仍保留在笔记里')}
        </p>}
        <MarkChoices value={value} pickColor={(color) => setValue({ ...value, color })}
          pickStyle={(style) => setValue({ ...value, style })} />
        <textarea data-reader-focus={draft.mode === 'write' || undefined} className={readerField + ' w-full resize-y'} rows={3} value={value.body}
          onChange={(event) => setValue({ ...value, body: event.target.value })} placeholder={t('记下你的想法')} aria-label={t('批注')} />
        <input type="text" className={readerField + ' mt-1 w-full'} value={tags}
          onChange={(event) => setTags(event.target.value)} placeholder={t('标签，用逗号分隔')} aria-label={t('标签')} />
        <NoteAlert failed={tools.notebook.localFailed} conflict={conflict} changed={changed} error={error}/>
      </div>
      <div className="reader-action-row shuku-reader-control-border shrink-0 border-t p-4 sm:px-5">
        {draft.id && !changed && <button type="button" data-destructive disabled={busy} aria-label={t('删除标注')}
          onClick={() => setConfirm('delete')}><Trash2/>{t('删除')}</button>}
        {draft.id && !changed && !dirty && <button type="button" disabled={busy} onClick={() => void viewPassage()}>
          {previous || missing ? <><Search/>{t('查找原文')}</> : <><BookOpen/>{t('查看原文')}</>}
        </button>}
        <button type="submit" disabled={busy}><Check/>{changed ? t('另存为新笔记') : t('保存')}</button>
      </div>
    </form>
    {confirm && <ReaderConfirmation title={confirm === 'delete' ? t('删除标注') : t('放弃')}
      message={confirm === 'delete' ? t('删除这条划线和批注？') : t('放弃未保存的修改？')}
      parent={title} label={confirm === 'delete' ? t('删除') : t('放弃')}
      close={() => setConfirm(null)} confirm={() => {
        if (confirm === 'delete') { setConfirm(null); void save(true); } else actions.edit(null);
      }}/>}
  </ReaderActionSheet>;
}
