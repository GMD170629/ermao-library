'use client';

import { ReaderPageJump } from './reader-page-jump';
import { ReaderActionSheet } from './reader-action-sheet';
import { PageTextTools } from './comic-text-tools';
import { ComicOfflineControl } from './comic-offline';
import { ComicAuxiliaryImage } from './comic-auxiliary-image';
import { useEffect, useRef, useState } from 'react';
import { Hash, ScanText, Check, ChevronRight, Copy, Download, ImageIcon, Maximize, Share2, X, Undo2 } from 'lucide-react';
import { useI18n } from '../../../i18n/provider';
import type { ComicDoubleTapAction } from '../../../lib/reader-device-preferences';
import type { ComicReaderAdapter } from '../v3/adapters/comic-adapter';
import type { Region } from '../v3/adapters/comic-image-region';
import { COMIC_RESOURCE_CHANGED } from '../v3/adapters/comic-model';

export type ComicPageTarget =
  | { mode: 'page' | 'tools'; index: number }
  | { mode: 'focus'; index: number; area: Region };

export type ComicTools = {
  offline?: import('../v3/offline-comic').OfflineComic;
  reader: Pick<ComicReaderAdapter, 'pageInfo' | 'readOriginal' | 'showOriginal' | 'scrollAutomatically' | 'automaticState' | 'setGuided'>;
  guide?: import('../v3/adapters/comic-guide').ComicGuideView;
  doubleTap: ComicDoubleTapAction;
  setDoubleTap: (action: ComicDoubleTapAction) => void;
  setDefaultDirection?: (direction: 'ltr' | 'rtl') => void;
  bookId: string;
  volume: string;
  resourceId: string;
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

export function ComicPageTools({ tools, target, total, close, jump }: Props) {
  const { t } = useI18n();
  const content = useRef<HTMLDivElement>(null);
  const [mode, setMode] = useState<ComicPageTarget['mode'] | 'text' | 'cover'>(target.mode);
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const area = target.mode === 'focus' ? target.area : undefined;
  const [aspect, setAspect] = useState(1);
  const task = useRef<AbortController | null>(null);
  const info = tools.reader.pageInfo(target.index);
  const pageName = t('第 {value0} 页', { value0: target.index + 1 });
  const wide = mode === 'text' || mode === 'focus';
  useEffect(() => () => task.current?.abort(), []);
  useEffect(() => {
    if (mode !== 'page') return;
    const input = content.current?.querySelector('input');
    input?.focus();
    input?.select();
  }, [mode]);
  const change = (next: typeof mode) => { setNotice(''); setMode(next); };
  const menuButton = 'reader-setting-row hover:bg-current/5 disabled:opacity-50';
  const disclosure = <ChevronRight aria-hidden className="ml-auto shrink-0 opacity-60" size={16} />;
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
  const title = mode === 'page' ? t('跳转到页码')
    : mode === 'text' ? t('识别与翻译')
    : mode === 'focus' ? t('局部书签') : mode === 'cover' ? t('设为本卷封面') : pageName;
  return (
    <ReaderActionSheet kind="comic" comicMode={mode} title={title} close={close}>
      <div key={mode} ref={content} data-pwa-scroll="true" data-comic-preview={wide || undefined}
        className="min-h-0 space-y-3 overflow-auto overscroll-contain p-4 sm:p-5">
        {mode === 'page' ? (
          <ReaderPageJump current={target.index + 1} total={total} jump={(page) => jump(page - 1)} close={close}/>
        ) : null}
        {mode === 'tools' && info ? (
          <fieldset disabled={busy} className="min-w-0 space-y-3">
            <div className="reader-setting-group">
              <button className={menuButton} onClick={() => change('page')}><Hash className="reader-list-icon"/>{t('跳转到页码')}{disclosure}</button>
            </div>
            {info.source && <>
              <div className="reader-setting-group">
                {info.dataSaver && <button className={menuButton} disabled={info.original} onClick={() => fileAction('original')}><Maximize className="reader-list-icon"/>{info.original ? t('已是原图') : t('查看原图')}</button>}
                <button className={menuButton} onClick={() => change('text')}><ScanText className="reader-list-icon"/>{t('识别与翻译')}{disclosure}</button>
              </div>
              <div className="reader-setting-group">
                <button className={menuButton} onClick={() => fileAction('save')}><Download className="reader-list-icon"/>{t('保存原图')}</button>
                <button className={menuButton} onClick={() => fileAction('copy')}><Copy className="reader-list-icon"/>{t('复制图片')}</button>
                <button className={menuButton} onClick={() => fileAction('share')}><Share2 className="reader-list-icon"/>{t('分享图片')}</button>
                <button className={menuButton} onClick={() => change('cover')}><ImageIcon className="reader-list-icon"/>{t('设为本卷封面')}{disclosure}</button>
              </div>
            </>}
            {tools.offline && <ComicOfflineControl volume={tools.offline} />}
          </fieldset>
        ) : null}
        {mode === 'cover' ? <>
          <p className="break-words text-sm">{t('用这一页替换《{value0}》的封面？', { value0: tools.volume })}</p>
          <div className="reader-action-row">
            <button disabled={busy} onClick={() => change('tools')}><X/>{t('取消')}</button>
            <button disabled={busy} onClick={() => fileAction('cover')}><Check/>{t('替换封面')}</button>
          </div>
        </> : null}
        {mode === 'text' && info?.source
          ? <PageTextTools request={info.request} src={info.source} pageName={pageName}/> : null}
        {mode === 'focus' && info?.source && area ? <>
          <div className="relative mx-auto overflow-hidden" data-comic-focus=""
            style={{ aspectRatio: aspect, width: `min(100%, ${aspect * 58}dvh)` }}>
            <ComicAuxiliaryImage request={info.request} alt={pageName} unoptimized src={info.source} width={1024} height={1440} draggable={false}
              className="absolute h-auto max-w-none" onLoad={(event) => setAspect(
                event.currentTarget.naturalWidth / event.currentTarget.naturalHeight * (area.right - area.left) / (area.bottom - area.top)
              )} style={{ width: 100 / (area.right - area.left) + '%', left: -area.left * 100 / (area.right - area.left) + '%',
                top: -area.top * 100 / (area.bottom - area.top) + '%' }} />
          </div>
          <div className="reader-action-row"><button type="button" onClick={close}><Undo2/>{t('返回原页')}</button></div>
        </> : null}
        {busy ? <p role="status" className="text-sm">{t('正在准备图片…')}</p> : null}
        {notice ? <p role="status" className="text-sm">{notice}</p> : null}
      </div>
    </ReaderActionSheet>
  );
}
