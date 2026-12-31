'use client';

import Image from 'next/image';
import { Download, Minus, Plus, Share2, X } from 'lucide-react';
import { useEffect, useMemo, useRef, useState, type PointerEvent } from 'react';
import { useI18n } from '@/i18n/provider';
import { useReaderImageExport } from './reader-image-export';

const original = { scale: 1, x: 0, y: 0 };
type Point = { x: number; y: number };
const button = 'inline-flex min-h-11 min-w-11 items-center justify-center gap-2 rounded-full px-2 hover:bg-white/15';

export function ReaderIllustration({ src, close }: { src: string; close: () => void }) {
  const { t, locale } = useI18n();
  const dialog = useRef<HTMLDialogElement>(null);
  const stage = useRef<HTMLDivElement>(null);
  const illustration = useRef<HTMLImageElement>(null);
  const [pose, setPose] = useState(original);
  const pointers = useRef(new Map<number, Point>());
  const lastTap = useRef<{ time: number; point: Point } | null>(null);
  const single = useRef<Point | null>(null);
  const [error, setError] = useState('');
  const file = useMemo(() => {
    const bytes = Uint8Array.from(atob(src.slice(src.indexOf(',') + 1)), (c) => c.charCodeAt(0));
    return new File([bytes], 'illustration.png', { type: 'image/png' });
  }, [src]);
  const images = useReaderImageExport();
  useEffect(() => {
    const el = dialog.current!;
    el.showModal();
    const resize = new ResizeObserver(() => setPose(before =>
      before.x || before.y ? { ...before, x: 0, y: 0 } : before));
    resize.observe(stage.current!);
    return () => { resize.disconnect(); el.close(); };
  }, []);

  function transform(ratio: number, from?: Point, to?: Point) {
    const bounds = stage.current?.getBoundingClientRect();
    const image = illustration.current;
    if (!bounds || !image?.naturalWidth || !image.naturalHeight) return;
    const w = bounds.width / 2;
    const h = bounds.height / 2;
    const fit = Math.min(w / image.naturalWidth, h / image.naturalHeight);
    const center = { x: bounds.left + w, y: bounds.top + h };
    const start = from ?? center;
    const end = to ?? start;
    setPose((before) => {
      const scale = Math.max(1, before.scale * ratio);
      const move = (offset: number, origin: number, dest: number, limit: number) =>
        Math.max(-limit, Math.min(limit, dest - (origin - offset) * (scale / before.scale)));
      return {
        scale,
        x: move(before.x, start.x - center.x, end.x - center.x, Math.max(0, image.naturalWidth * fit * scale - w)),
        y: move(before.y, start.y - center.y, end.y - center.y, Math.max(0, image.naturalHeight * fit * scale - h))
      };
    });
  }
  function down(event: PointerEvent) {
    event.currentTarget.setPointerCapture(event.pointerId);
    const point = { x: event.clientX, y: event.clientY };
    pointers.current.set(event.pointerId, point);
    single.current = pointers.current.size === 1 ? point : null;
  }
  function move(event: PointerEvent) {
    const active = pointers.current;
    const from = active.get(event.pointerId);
    if (!from) return;
    const to = { x: event.clientX, y: event.clientY };
    const other = [...active.values()].find((p) => p !== from);
    if (single.current && Math.hypot(to.x - single.current.x, to.y - single.current.y) > 6) single.current = null;
    active.set(event.pointerId, to);
    if (!other) { transform(1, from, to); return; }
    const distance = (p: Point) => Math.max(1, Math.hypot(p.x - other.x, p.y - other.y));
    const mid = (p: Point) => ({ x: (p.x + other.x) / 2, y: (p.y + other.y) / 2 });
    transform(distance(to) / distance(from), mid(from), mid(to));
  }
  function up(event: PointerEvent) {
    pointers.current.delete(event.pointerId);
    const point = single.current;
    single.current = null;
    const previous = lastTap.current;
    const time = performance.now();
    if (!point) { lastTap.current = null; return; }
    if (previous && time - previous.time < 330 && Math.hypot(point.x - previous.point.x, point.y - previous.point.y) < 32) {
      if (pose.scale > 1) setPose(original); else transform(2, point);
      lastTap.current = null;
    } else lastTap.current = { point, time };
  }
  return <><dialog data-reader-control="true" ref={dialog} aria-label={t('查看插图')}
    className="fixed inset-0 m-0 h-dvh max-h-none w-screen max-w-none overflow-hidden bg-black text-white backdrop:bg-black open:flex open:flex-col"
    onCancel={(event) => { event.preventDefault(); close(); }}
    onKeyDown={(event) => {
      if (event.key === '+' || event.key === '=') transform(1.25);
      if (event.key === '-') transform(0.8);
      if (event.key === '0') setPose(original);
    }}>
    <div className="shuku-reader-safe-controls flex justify-end pt-[var(--shuku-safe-area-top)]">
      <button type="button" className={button} aria-label={t('关闭插图')} onClick={close}><X size={22}/></button>
    </div>
    <div ref={stage} className="relative min-h-0 flex-1 touch-none select-none overflow-hidden"
      onWheel={(event) => transform(event.deltaY < 0 ? 1.15 : 1 / 1.15, { x: event.clientX, y: event.clientY })}
      onPointerDown={down} onPointerMove={move} onPointerUp={up}
      onPointerCancel={(event) => { pointers.current.delete(event.pointerId); single.current = null; }}>
      <Image ref={illustration} src={src} alt={t('书中插图')} fill unoptimized loading="eager" draggable={false}
        className="pointer-events-none object-contain" style={{ transform: 'translate(' + pose.x + 'px,' + pose.y + 'px) scale(' + pose.scale + ')' }}/>
    </div>
    {error && <p role="status" className="text-center text-sm">{error}</p>}
    <div className="shuku-reader-safe-controls flex flex-wrap items-center justify-center gap-1 py-2 pb-[calc(0.5rem+var(--shuku-safe-area-bottom))] text-xs">
      <button type="button" className={button} disabled={pose.scale === 1} aria-label={t('缩小')} onClick={() => transform(0.8)}><Minus size={18}/></button>
      <button type="button" className={button} onClick={() => setPose(original)} aria-label={t('还原大小')}>
        {pose.scale.toLocaleString(locale, { style: 'percent', maximumFractionDigits: 0 })}</button>
      <button type="button" className={button} aria-label={t('放大')} onClick={() => transform(1.25)}><Plus size={18}/></button>
      <button className={button} type="button" onClick={() => {
        try { images.save(file); } catch { setError(t('图片保存失败，请重试')); }
      }}><Download size={18}/>{t('保存图片')}</button>
      {images.canShare(file) && <button className={button} type="button" onClick={() => {
        void images.share(file).catch((reason: unknown) => {
          if (dialog.current && !(reason instanceof DOMException && reason.name === 'AbortError')) {
            setError(t('分享失败，请先保存图片再分享'));
          }
        });
      }}><Share2 size={18}/>{t('分享图片')}</button>}
    </div>
  </dialog>{images.sheet}</>;
}
