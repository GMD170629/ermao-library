'use client';

import { ComicTextTools } from './comic-text-tools';
import { ComicPanelView } from './comic-panel-view';
import { ComicOfflineControl } from './comic-offline';
import { ComicAuxiliaryImage } from './comic-auxiliary-image';
import { useEffect, useRef, useState, type PointerEvent } from 'react';
import { ScanText, PanelsTopLeft, Hash, ArrowLeftRight, Bookmark, Copy, Download, ImageIcon, Maximize, Scan, Share2, X } from 'lucide-react';
import { useI18n } from '../../../i18n/provider';
import type { ComicReaderAdapter } from '../v3/adapters/comic-adapter';
import type { Region } from '../v3/adapters/comic-image-region';
import { COMIC_RESOURCE_CHANGED } from '../v3/adapters/comic-model';
import { comicRegionPosition } from '../v3/adapters/comic-locator';
import type { ReaderPositionReport } from '@shuku/reader-core';

export type ComicPageTarget =
  | { mode: 'page' | 'tools'; index: number }
  | { mode: 'focus'; index: number; area: Region }
  | { mode: 'name'; index: number; id: string; label: string };

export type ComicTools = {
  offline?: import('../v3/offline-comic').OfflineComic;
  reader: Pick<ComicReaderAdapter, 'pageInfo' | 'readOriginal' | 'showOriginal' | 'scrollAutomatically' | 'automaticState'>;
  bookId: string;
  volume: string;
  resourceId: string;
  saveRegion: (position: ReaderPositionReport, label: string) => boolean;
  rename: (id: string, name: string) => boolean;
};

type Props = {
  tools: ComicTools;
  target: ComicPageTarget;
  total: number;
  close: () => void;
  jump: (index: number) => Promise<boolean>;
};

async function clipboardPng(blob: Blob) {
  if (blob.type === 'image/png') return blob;
  const bitmap = await createImageBitmap(blob);
  try {
    const canvas = document.createElement('canvas');
    canvas.width = bitmap.width;
    canvas.height = bitmap.height;
    const context = canvas.getContext('2d');
    if (!context) throw new Error('NO_CANVAS');
    context.drawImage(bitmap, 0, 0);
    return await new Promise<Blob>((resolve, reject) => canvas.toBlob((png) =>
      png ? resolve(png) : reject(new Error('PNG_ENCODE_FAILED')), 'image/png'));
  } finally {
    bitmap.close();
  }
}

function pagePoint(event: PointerEvent<HTMLElement>) {
  const bounds = event.currentTarget.getBoundingClientRect();
  const bounded = (value: number) => Math.min(1, Math.max(0, value));
  return { x: bounded((event.clientX - bounds.left) / bounds.width), y: bounded((event.clientY - bounds.top) / bounds.height) };
}

export function ComicPageTools({ tools, target, total, close, jump }: Props) {
  const { t } = useI18n();
  const dialog = useRef<HTMLDialogElement>(null);
  const [mode, setMode] = useState<ComicPageTarget['mode'] | 'pair' | 'select' | 'panels' | 'text' | 'cover'>(target.mode);
  const [value, setValue] = useState(target.mode === 'name' ? target.label : String(target.index + 1));
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const [swapped, setSwapped] = useState(false);
  const start = useRef<{ x: number; y: number; id: number } | null>(null);
  const [area, setArea] = useState<Region | undefined>(target.mode === 'focus' ? target.area : undefined);
  const [aspect, setAspect] = useState(1);
  const task = useRef<AbortController | null>(null);
  const info = tools.reader.pageInfo(target.index);
  const other = info?.neighbour != null ? tools.reader.pageInfo(info.neighbour) : null;
  const pageName = t('第 {value0} 页', { value0: target.index + 1 });
  const wide = mode === 'text' || mode === 'panels' || mode === 'select' || mode === 'pair' || mode === 'focus';
  useEffect(() => {
    const panel = dialog.current;
    panel?.showModal();
    return () => {
      panel?.close();
      task.current?.abort();
    };
  }, []);
  useEffect(() => {
    if (mode !== 'page' && mode !== 'name') return;
    const input = dialog.current?.querySelector('input');
    input?.focus();
    input?.select();
  }, [mode]);
  const change = (next: typeof mode) => { setNotice(''); setMode(next); };
  const button = 'flex min-h-11 items-center justify-center gap-2 rounded-xl bg-current/5 px-3 py-2 text-sm hover:bg-current/10 disabled:opacity-50';
  const menuButton = 'shuku-reader-control-border flex min-h-16 flex-col items-center justify-center gap-1.5 rounded-xl border px-1.5 py-2 text-balance text-sm hover:bg-current/5 active:bg-current/10 disabled:opacity-50';
  const submit = button + ' shuku-reader-accent-solid';
  const fileAction = async (action: 'save' | 'copy' | 'share' | 'cover' | 'original') => {
    if (!info?.source || busy) return;
    const controller = new AbortController();
    task.current = controller;
    setBusy(true);
    setNotice('');
    try {
      const blob = await tools.reader.readOriginal(target.index, controller.signal, action === 'save' || action === 'share');
      controller.signal.throwIfAborted();
      if (action === 'original') {
        tools.reader.showOriginal(target.index);
        close();
        return;
      }
      const ext = blob.type.split('/')[1]?.replace('jpeg', 'jpg') || 'img';
      const file = new File([blob], `${tools.volume}-${target.index + 1}.${ext}`, { type: blob.type });
      if (action === 'save') {
        const link = document.createElement('a');
        link.download = file.name;
        link.href = URL.createObjectURL(blob);
        link.click();
        window.setTimeout(() => URL.revokeObjectURL(link.href), 1000);
        setNotice(t('已开始下载原图'));
      } else if (action === 'copy') {
        await navigator.clipboard.write([new ClipboardItem({ 'image/png': clipboardPng(blob) })]);
        setNotice(t('已复制图片'));
      } else if (action === 'cover') {
        const { uploadResourceCover } = await import('../../books/public');
        controller.signal.throwIfAborted();
        await uploadResourceCover(tools.bookId, tools.resourceId, file);
        change('tools');
        setNotice(t('已设为本卷封面'));
      } else {
        if (!navigator.canShare?.({ files: [file] })) {
          setNotice(t('此浏览器不支持分享图片，请先保存原图。'));
          return;
        }
        await navigator.share({ files: [file], title: tools.volume });
      }
    } catch (error) {
      if (!controller.signal.aborted && !(error instanceof DOMException && error.name === 'AbortError')) {
        if (error instanceof Error && error.message === COMIC_RESOURCE_CHANGED) return close();
        setNotice(action === 'cover' ? t('未能更新封面，请检查编辑权限和网络后重试。')
          : action === 'original' ? t('本页加载失败')
          : action === 'copy' ? t('无法复制图片，请允许访问剪贴板或保存原图。') : t('无法导出图片，请重试。'));
      }
    } finally {
      if (!controller.signal.aborted) setBusy(false);
    }
  };
  const title = mode === 'page' ? t('跳转到页码') : mode === 'name' ? t('重命名书签')
    : mode === 'text' ? t('识别与翻译')
    : mode === 'panels' ? t('逐格阅读')
    : mode === 'pair' ? t('临时合页') : mode === 'select' ? t('框选局部画面')
    : mode === 'focus' ? t('局部书签') : mode === 'cover' ? t('设为本卷封面') : pageName;
  const pair = [info, other].sort((a, b) => (a?.index ?? 0) - (b?.index ?? 0));
  if (Boolean(info?.rtl) !== swapped) pair.reverse();
  return (
    <dialog ref={dialog} aria-label={title} data-reader-control="true" data-comic-tools={mode}
      onCancel={(event) => { event.preventDefault(); close(); }}
      onClick={(event) => { event.stopPropagation(); if (event.target === dialog.current) close(); }}
      className="shuku-reader-control-border m-auto max-h-[92dvh] overflow-auto rounded-3xl border bg-[var(--shuku-reader-surface)] text-inherit shadow-xl backdrop:bg-black/50"
      style={{ width: wide ? 'min(96vw, 84rem)' : 'min(92vw, 25rem)' }}>
      <div className="space-y-3 p-4">
        <div className="flex items-center justify-between gap-3">
          <h2 className="font-semibold">{title}</h2>
          <button type="button" className="grid size-11 place-items-center" aria-label={t('关闭')} onClick={close}><X size={19} /></button>
        </div>
        {mode === 'page' || mode === 'name' ? (
          <form className="space-y-4" onSubmit={async (event) => {
            event.preventDefault();
            if (target.mode === 'name') {
              if (!value.trim()) return setNotice(t('请输入书签名称'));
              if (!tools.rename(target.id, value)) return setNotice(t('无法在本机保存书签，请检查浏览器存储空间。'));
            } else {
              const page = Number(value);
              if (!Number.isSafeInteger(page) || page < 1 || page > total) return setNotice(t('请输入 1 到 {value0} 之间的页码', { value0: total }));
              if (page !== target.index + 1 && !await jump(page - 1)) return setNotice(t('无法打开这一页，请重试。'));
            }
            close();
          }}>
            <label className="block text-sm">{mode === 'page' ? t('页码（1–{value0}）', { value0: total }) : t('书签名称')}
              <input className="mt-2 min-h-12 w-full rounded-xl border border-current/25 bg-transparent px-3 text-base"
                inputMode={mode === 'page' ? 'numeric' : 'text'} maxLength={mode === 'name' ? 500 : undefined}
                value={value} onChange={(event) => setValue(event.target.value)} />
            </label>
            <button className={submit + ' w-full'}>{mode === 'page' ? t('跳转') : t('保存')}</button>
          </form>
        ) : null}
        {mode === 'tools' && info ? (
          <fieldset disabled={busy} className="grid min-w-0 grid-cols-2 gap-2">
            <button className={menuButton} onClick={() => change('page')}><Hash size={19} className="shuku-reader-accent-text" />{t('跳转到页码')}</button>
            {other?.source && info.source ? <button className={menuButton} onClick={() => change('pair')}><ArrowLeftRight size={19} className="shuku-reader-accent-text" />{t('临时合页')}</button> : null}
            {info.source ? <>
              <button className={menuButton} onClick={() => change('text')}><ScanText size={19} className="shuku-reader-accent-text" />{t('识别与翻译')}</button>
              <button className={menuButton} onClick={() => change('panels')}><PanelsTopLeft size={19} className="shuku-reader-accent-text" />{t('逐格阅读')}</button>
              <button className={menuButton} onClick={() => change('select')}><Scan size={19} className="shuku-reader-accent-text" />{t('局部书签')}</button>
              {info.dataSaver ? <button className={menuButton} disabled={info.original} onClick={() => fileAction('original')}><Maximize size={19} className="shuku-reader-accent-text" />{info.original ? t('已是原图') : t('查看原图')}</button> : null}
              <button className={menuButton} onClick={() => fileAction('save')}><Download size={19} className="shuku-reader-accent-text" />{t('保存原图')}</button>
              <button className={menuButton} onClick={() => fileAction('copy')}><Copy size={19} className="shuku-reader-accent-text" />{t('复制图片')}</button>
              <button className={menuButton} onClick={() => fileAction('share')}><Share2 size={19} className="shuku-reader-accent-text" />{t('分享图片')}</button>
              <button className={menuButton} onClick={() => change('cover')}><ImageIcon size={19} className="shuku-reader-accent-text" />{t('设为本卷封面')}</button>
            </> : null}
            {tools.offline && <ComicOfflineControl volume={tools.offline} />}
          </fieldset>
        ) : null}
        {mode === 'cover' ? <>
          <p className="break-words text-sm">{t('用这一页替换《{value0}》的封面？', { value0: tools.volume })}</p>
          <button className={submit + ' w-full'} disabled={busy} onClick={() => fileAction('cover')}>{t('替换封面')}</button>
        </> : null}
        {mode === 'panels' && <ComicPanelView reader={tools.reader} initialPage={target.index} total={total} jump={jump} close={close} />}
        {mode === 'pair' ? <>
          <div className="flex items-center">
            {pair.map((p) => p?.source && <ComicAuxiliaryImage request={p.request} key={p.index} alt={t('第 {value0} 页', { value0: p.index + 1 })} width={960} height={1280}
              src={p.source} draggable={false} unoptimized className="max-h-[64dvh] w-1/2 object-contain first:object-right last:object-left" />)}
          </div>
          <button className={button + ' mx-auto'} onClick={() => setSwapped(!swapped)}><ArrowLeftRight size={18} />{t('交换左右页')}</button>
        </> : null}
        {(mode === 'select' || mode === 'text') && info?.source ? <>
          <p className="text-sm opacity-75">{mode === 'text' ? t('在图片上框选文字，或直接识别整页。') : t('在原图上拖出选框。保存后会更新这一页的书签。')}</p>
          <div className={mode === 'text' ? 'max-h-[36dvh] overflow-auto px-4' : 'max-h-[56dvh] overflow-auto px-6'}>
            <div className="relative mx-auto w-fit touch-none cursor-crosshair select-none"
              onPointerDown={(event) => {
                if (!event.isPrimary) return;
                event.currentTarget.setPointerCapture(event.pointerId);
                start.current = { ...pagePoint(event), id: event.pointerId };
                setArea(undefined);
              }}
              onPointerMove={(event) => {
                const a = start.current;
                if (!a || a.id !== event.pointerId) return;
                const b = pagePoint(event);
                setArea({ left: Math.min(a.x, b.x), top: Math.min(a.y, b.y), right: Math.max(a.x, b.x), bottom: Math.max(a.y, b.y) });
              }}
              onLostPointerCapture={() => { start.current = null; }}>
              <ComicAuxiliaryImage request={info.request} src={info.source} alt={pageName} unoptimized width={1024} height={1440} draggable={false}
                className="pointer-events-none block h-auto w-auto max-w-full" />
              {area ? <div data-comic-selection="" className="pointer-events-none absolute border-2 border-amber-500 bg-amber-400/15"
                style={{ left: area.left * 100 + '%', top: area.top * 100 + '%', width: (area.right - area.left) * 100 + '%', height: (area.bottom - area.top) * 100 + '%' }} /> : null}
            </div>
          </div>
          {mode === 'text' ? <ComicTextTools area={area}
            image={() => dialog.current?.querySelector('img') ?? null} /> :
          <button className={submit + ' mx-auto'} disabled={!area || area.left >= area.right || area.top >= area.bottom}
            onClick={() => {
              if (area && tools.saveRegion(comicRegionPosition(info.position, area), pageName)) close();
              else setNotice(t('无法在本机保存书签，请检查浏览器存储空间。'));
            }}><Bookmark size={17} />{t('保存局部书签')}</button>}
        </> : null}
        {mode === 'focus' && info?.source && area ? <>
          <div className="relative mx-auto overflow-hidden" data-comic-focus=""
            style={{ aspectRatio: aspect, width: `min(100%, ${aspect * 58}dvh)` }}>
            <ComicAuxiliaryImage request={info.request} alt={pageName} unoptimized src={info.source} width={1024} height={1440} draggable={false}
              className="absolute h-auto max-w-none" onLoad={(event) => setAspect(
                event.currentTarget.naturalWidth / event.currentTarget.naturalHeight * (area.right - area.left) / (area.bottom - area.top)
              )} style={{ width: 100 / (area.right - area.left) + '%', left: -area.left * 100 / (area.right - area.left) + '%',
                top: -area.top * 100 / (area.bottom - area.top) + '%' }} />
          </div>
          <button type="button" onClick={close} className={button + ' mx-auto'}>{t('返回原页')}</button>
        </> : null}
        {busy ? <p role="status" className="text-sm">{t('正在准备图片…')}</p> : null}
        {notice ? <p role="status" className="text-sm">{notice}</p> : null}
      </div>
    </dialog>
  );
}
