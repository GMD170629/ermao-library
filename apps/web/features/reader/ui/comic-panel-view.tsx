'use client';

import { useEffect, useRef, useState } from 'react';
import { useI18n } from '../../../i18n/provider';
import { comicPanels, type Region } from '../v3/adapters/comic-image-region';
import { ComicAuxiliaryImage } from './comic-auxiliary-image';
import type { ComicTools } from './comic-page-tools';

export function ComicPanelView({ reader, initialPage, total, jump, close }: {
  reader: ComicTools['reader']; initialPage: number; total: number;
  jump: (index: number) => Promise<boolean>; close: () => void;
}) {
  const { t } = useI18n();
  const [page, setPage] = useState(initialPage);
  const [panels, setPanels] = useState<Region[]>([]);
  const [index, setIndex] = useState(0);
  const [aspect, setAspect] = useState(1);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const start = useRef<number | null>(null);
  const info = reader.pageInfo(page);
  const rtl = info?.rtl ?? false;
  const which = index < 0 ? panels.length - 1 : index;
  const area = panels[which];
  const ratio = area ? aspect * (area.right - area.left) / (area.bottom - area.top) : aspect;
  const previous = which > 0 || page > 0;
  const next = which + 1 < panels.length || page + 1 < total;

  async function move(step: number) {
    if (busy || !(step > 0 ? next : previous)) return;
    const panel = which + step;
    if (panel >= 0 && panel < panels.length) {
      setIndex(panel);
      return;
    }
    setBusy(true);
    try {
      if (!await jump(page + step)) { setFailed(true); return; }
      setIndex(step > 0 ? 0 : -1);
      setPanels([]);
      setPage(page + step);
      setFailed(false);
    } finally { setBusy(false); }
  }

  useEffect(() => {
    const key = (event: KeyboardEvent) => {
      if (event.altKey || event.metaKey || event.ctrlKey || !['ArrowLeft', 'ArrowRight'].includes(event.key)) return;
      event.stopPropagation();
      event.preventDefault();
      void move((event.key === 'ArrowLeft') === rtl ? 1 : -1);
    };
    window.addEventListener('keydown', key, true);
    return () => window.removeEventListener('keydown', key, true);
  });

  const button = 'min-h-11 rounded-xl bg-current/5 px-3 py-1.5 text-sm disabled:opacity-40';
  const name = t('第 {value0} 页', { value0: page + 1 });
  return <div className="flex flex-col items-center gap-2">
    <div className="flex h-[58dvh] w-full touch-pan-y items-center justify-center"
      onPointerDown={event => { event.currentTarget.setPointerCapture(event.pointerId); start.current = event.clientX; }}
      onPointerCancel={() => { start.current = null; }}
      onPointerUp={event => {
        if (start.current === null) return;
        const delta = event.clientX - start.current;
        start.current = null;
        if (Math.abs(delta) > 30) void move((delta > 0) === rtl ? 1 : -1);
      }}>
      {info?.source && !failed ? <div className="relative overflow-hidden" data-comic-panel={area ? which + 1 : 0}
        style={{ aspectRatio: ratio, width: `min(100%, ${ratio * 58}dvh)` }}>
        <ComicAuxiliaryImage key={page} src={info.source} request={info.request} alt={name} width={1024} height={1440}
          unoptimized draggable={false} className="pointer-events-none absolute h-auto max-w-none"
          onError={() => setFailed(true)}
          onLoad={event => {
            const image = event.currentTarget;
            setAspect(image.naturalWidth / image.naturalHeight);
            setPanels(comicPanels(image, rtl));
          }} style={area ? {
            width: 100 / (area.right - area.left) + '%', left: -area.left * 100 / (area.right - area.left) + '%',
            top: -area.top * 100 / (area.bottom - area.top) + '%'
          } : { visibility: 'hidden' }} />
      </div> : <p>{t('本页加载失败')}</p>}
    </div>
    <span className="text-sm tabular-nums" role="status">{name} · {panels.length > 1
      ? t('第 {value0} 格，共 {value1} 格', { value0: which + 1, value1: panels.length })
      : panels.length ? t('未检测到分格，显示整页') : t('正在准备图片…')}</span>
    <div className={`flex max-w-full gap-2 ${rtl ? 'flex-row-reverse' : ''}`}>
      <button className={button} onClick={() => move(-1)} disabled={busy || !previous}>{t('上一格')}</button>
      <button className={button} onClick={close}>{t('返回整页')}</button>
      <button className={button + ' shuku-reader-accent-solid'} onClick={() => move(1)} disabled={busy || !next}>{t('下一格')}</button>
    </div>
  </div>;
}
