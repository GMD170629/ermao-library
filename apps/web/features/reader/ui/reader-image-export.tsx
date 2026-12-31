'use client';

import Image from 'next/image';
import { useEffect, useState } from 'react';
import { useI18n } from '@/i18n/provider';
import { download } from '../v3/note-sharing';
import { ReaderActionSheet } from './reader-action-sheet';

function canShareFile(file?: File | null) {
  return typeof navigator !== 'undefined' && typeof navigator.share === 'function'
    && typeof navigator.canShare === 'function' && (!file || navigator.canShare({ files: [file] }));
}

export function useReaderImageExport() {
  const { t } = useI18n();
  const touch = typeof window !== 'undefined' && window.matchMedia('(pointer: coarse)').matches;
  const [preview, setPreview] = useState<{ url: string; action: 'save' | 'share' } | null>(null);
  useEffect(() => () => {
    if (preview) URL.revokeObjectURL(preview.url);
  }, [preview]);

  // Mobile browsers expose the system image actions on an actual image, not on
  // a canvas, a zoom gesture surface or a link with the download attribute.
  function save(file: File) {
    if (touch) {
      setPreview({ url: URL.createObjectURL(file), action: 'save' });
      return 'preview';
    }
    download(file, file.name);
    return 'download';
  }

  async function share(file: File) {
    if (canShareFile(file)) {
      await navigator.share({ files: [file] });
    } else if (touch) {
      setPreview({ url: URL.createObjectURL(file), action: 'share' });
    } else {
      return false;
    }
    return true;
  }

  const sheet = preview && <ReaderActionSheet kind="image" close={() => setPreview(null)}
    title={preview.action === 'save' ? t('保存图片') : t('分享图片')}>
    <div data-pwa-scroll="true" className="min-h-0 space-y-3 overflow-auto overscroll-contain p-4">
      <p className="text-sm">{preview.action === 'save'
        ? t('长按下方图片，在系统菜单中选择保存图片或存储到照片。')
        : t('此浏览器无法直接分享图片。长按保存后，可在微信中从相册发送。')}</p>
      <Image src={preview.url} alt={t('图片预览')} width={1080} height={1350} unoptimized loading="eager"
        className="mx-auto h-auto w-full object-contain [-webkit-touch-callout:default]"/>
    </div>
  </ReaderActionSheet>;
  return { save, share, canShare: (file?: File | null) => touch || canShareFile(file), sheet };
}
