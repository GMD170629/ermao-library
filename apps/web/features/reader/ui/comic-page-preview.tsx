'use client';

import { ComicAuxiliaryImage } from './comic-auxiliary-image';
import { Archive, Bookmark } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useI18n } from '../../../i18n/provider';
import { withBasePath } from '../../../lib/base-path';
import { cn } from '../../../components/ui/cn';
import type { ReaderNavigationItem, ReaderResourceNavigation } from '../reader-shell';

type PreviewProps = { index: number; navigation: ReaderResourceNavigation };

function ComicPreviewImage({ navigation, index, eager = false }: PreviewProps & { eager?: boolean }) {
  const { t } = useI18n();
  const source = withBasePath(`/api/resources/${encodeURIComponent(navigation.currentResourceId)}/previews/${index}`);
  const url = navigation.comicRequest && !navigation.comicRequest.direct?.() && navigation.comicPageUrlTemplate && navigation.revision
    ? navigation.comicPageUrlTemplate.replace('{pageIndex}', String(index)) + '?' +
        new URLSearchParams({ revision: navigation.revision, imageVariant: 'data-saver', portable: 'true' })
    : navigation.revision ? `${source}?v=${encodeURIComponent(navigation.revision)}` : source;
  const [failed, setFailed] = useState('');
  return failed === url
    ? <span className="text-xs opacity-70">{t('暂无预览')}</span>
    : <ComicAuxiliaryImage request={navigation.comicRequest} key={url} src={url} fill alt="" draggable={false} unoptimized loading={eager ? 'eager' : 'lazy'}
        className="pointer-events-none select-none object-contain" onError={() => setFailed(url)} />;
}

export function ComicPreview({ index, navigation, peek = false }: PreviewProps & { peek?: boolean }) {
  const { t } = useI18n();
  const label = t('第 {value0} 页预览', { value0: index + 1 });
  return createPortal(
    <div
      className={cn('pointer-events-none fixed inset-0 z-[100] flex justify-center', peek ? 'items-center bg-black/65' : 'items-end pb-[calc(9rem+env(safe-area-inset-bottom))]')}
      data-comic-preview={peek ? 'peek' : 'scrub'} data-comic-preview-page={index}
    >
      <div className="overflow-hidden rounded-xl bg-stone-950/95 p-1.5 text-white shadow-2xl" role="status">
        <div className={cn('relative flex items-center justify-center', peek ? 'h-[75dvh] w-[min(85vw,36rem)]' : 'h-[min(32dvh,13rem)] w-36')}>
          <ComicPreviewImage navigation={navigation} index={index} eager />
        </div>
        <div className="py-1 text-center text-sm tabular-nums">{label}</div>
      </div>
    </div>, document.body
  );
}

type GridProps = {
  navigation: ReaderResourceNavigation;
  current: number;
  dark: boolean;
  onJump: (item: ReaderNavigationItem) => void;
};

export function ComicPageGrid({ navigation, current, dark, onJump }: GridProps) {
  const { locale, t } = useI18n();
  const currentButton = useRef<HTMLButtonElement>(null);
  const pending = useRef<number | null>(null);
  const held = useRef(false);
  const [preview, setPreview] = useState<number | null>(null);
  const formatter = new Intl.NumberFormat(locale);
  const children = useMemo(() => {
    const first = new Map<string, ReaderNavigationItem>();
    for (const item of navigation.pages) {
      const boundary = item.title.lastIndexOf('!/');
      if (boundary <= 0) continue;
      const path = item.title.slice(0, boundary);
      if (!first.has(path)) first.set(path, item);
    }
    return [...first];
  }, [navigation.pages]);

  function release() {
    if (pending.current !== null) window.clearTimeout(pending.current);
    pending.current = null;
    setPreview(null);
  }
  function start(index: number) {
    release();
    held.current = false;
    pending.current = window.setTimeout(() => {
      held.current = true;
      setPreview(index);
    }, 350);
  }
  useEffect(() => {
    currentButton.current?.scrollIntoView({ block: 'nearest' });
    window.addEventListener('blur', release);
    return () => {
      window.removeEventListener('blur', release);
      if (pending.current !== null) window.clearTimeout(pending.current);
    };
  }, [current]);

  return (
    <>
      {children.length ? <div className="mb-3 flex gap-2 overflow-x-auto" data-pwa-scroll="true">
        {children.map(([name, first]) => (
          <button key={name} type="button" disabled={navigation.loading} onClick={() => onJump(first)}
            data-comic-archive={first.index} title={t('第 {value0} 页', { value0: first.index + 1 })}
            className="shuku-reader-accent-text inline-flex min-h-11 shrink-0 items-center gap-1 rounded-xl px-2 text-sm hover:bg-current/5">
            <Archive size={16} aria-hidden="true" />{name.replaceAll('!/', ' › ')}
          </button>
        ))}
      </div> : null}
      <p className="mb-3 text-xs opacity-70">{t('长按预览，松开返回。点按跳到该页。')}</p>
      <div className="grid grid-cols-3 gap-2 sm:grid-cols-4 md:grid-cols-5 lg:grid-cols-6">
        {navigation.pages.map((item) => (
          <button
            key={item.index}
            ref={item.index === current ? currentButton : undefined}
            type="button"
            aria-current={item.index === current ? 'location' : undefined}
            aria-label={formatter.format(item.index + 1)}
            disabled={navigation.loading}
            data-comic-thumbnail={item.index}
            onPointerDown={(event) => {
              if (!event.isPrimary || event.button !== 0) return;
              event.currentTarget.setPointerCapture(event.pointerId);
              start(item.index);
            }}
            onPointerUp={release} onPointerCancel={release} onLostPointerCapture={release}
            onContextMenu={(event) => event.preventDefault()}
            onKeyDown={(event) => {
              if (event.key === ' ' && !event.repeat) start(item.index);
            }}
            onKeyUp={(event) => {
              if (event.key === ' ') {
                if (held.current) event.preventDefault();
                release();
              }
            }}
            onBlur={release}
            onClick={(event) => {
              if (!held.current || event.detail === 0) onJump(item);
              held.current = false;
            }}
            className={cn('touch-pan-y select-none rounded-xl p-1.5 text-sm tabular-nums active:scale-[0.98]',
              item.index === current ? 'shuku-reader-accent-solid' : dark ? 'bg-white/[0.06]' : 'bg-stone-900/[0.05]')}
          >
            <span className="relative mb-1 flex aspect-[3/4] items-center justify-center overflow-hidden rounded-lg bg-black/5">
              <ComicPreviewImage navigation={navigation} index={item.index} />
              {navigation.markedPages?.has(item.index) ? <Bookmark data-comic-mark={item.index} aria-hidden="true" size={18}
                fill="currentColor" className="absolute right-1 top-1 text-amber-500 drop-shadow-md" /> : null}
            </span>
            {formatter.format(item.index + 1)}
          </button>
        ))}
      </div>
      {preview !== null && <ComicPreview navigation={navigation} index={preview} peek />}
    </>
  );
}
