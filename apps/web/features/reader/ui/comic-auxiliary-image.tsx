'use client';

import Image, { type ImageProps } from 'next/image';
import { useEffect, useRef, useState } from 'react';
import { useI18n } from '../../../i18n/provider';
import { fetchComicImage } from '../v3/adapters/comic-page-image';
import type { ComicRequest } from '../v3/comic-request';

type Props = Omit<ImageProps, 'src'> & { src: string; request?: ComicRequest };

/** Preview grid, page tools and selection use the open book's access method. */
export function ComicAuxiliaryImage({ src, request, alt, ...props }: Props) {
  const { t } = useI18n();
  const marker = useRef<HTMLSpanElement>(null);
  const [loaded, setLoaded] = useState<{ src: string; request: ComicRequest; url: string | null }>();
  const lazy = props.loading === 'lazy';
  const direct = !request || request.direct?.() || src.startsWith('blob:');
  useEffect(() => {
    if (!request || direct) return;
    const controller = new AbortController();
    const { signal } = controller;
    let url: string | undefined;
    let observer: IntersectionObserver | undefined;
    const load = () => {
      observer?.disconnect();
      void fetchComicImage(src, signal, lazy ? 'low' : 'high', undefined, request).then(({ blob }) => {
        if (signal.aborted) return;
        url = URL.createObjectURL(blob);
        setLoaded({ src, request, url });
      }, () => {
        if (!signal.aborted) setLoaded({ src, request, url: null });
      });
    };
    if (lazy && marker.current && typeof IntersectionObserver !== 'undefined') {
      observer = new IntersectionObserver(entries => { if (entries.some(entry => entry.isIntersecting)) load(); });
      observer.observe(marker.current);
    } else {
      load();
    }
    return () => {
      observer?.disconnect();
      controller.abort();
      if (url) URL.revokeObjectURL(url);
    };
  }, [direct, lazy, request, src]);
  if (direct) return <Image {...props} src={src} alt={alt} />;
  if (loaded?.src !== src || loaded.request !== request) return <span ref={marker} className="absolute inset-0" />;
  return loaded.url ? <Image {...props} src={loaded.url} alt={alt} /> : <span>{t('暂无预览')}</span>;
}
