'use client';

import { useEffect, useState } from 'react';
import { RotateCcw } from 'lucide-react';
import { useI18n } from '@/i18n/provider';
import type { PdfReaderAdapter } from '../v3/adapters/pdf-adapter';
import { ReaderActionSheet } from './reader-action-sheet';
import { PageTextTools } from './comic-text-tools';

export function PdfPageText({ reader, page, close }: { reader: PdfReaderAdapter; page: number; close: () => void }) {
  const { t, formatNumber } = useI18n();
  const [attempt, retry] = useState(0);
  const [url, setUrl] = useState<string | null>();
  useEffect(() => {
    const controller = new AbortController();
    let src: string | undefined;
    setUrl(undefined);
    void reader.readOriginal(page - 1, controller.signal).then((image) => {
      if (controller.signal.aborted) return;
      src = URL.createObjectURL(image);
      setUrl(src);
    }).catch((error) => {
      if (controller.signal.aborted) return;
      console.warn('Could not prepare the PDF page for recognition', error);
      setUrl(null);
    });
    return () => {
      controller.abort();
      if (src) URL.revokeObjectURL(src);
    };
  }, [reader, page, attempt]);

  return <ReaderActionSheet kind="ocr" title={t('识别与翻译')} close={close}>
    <div data-pwa-scroll="true" data-reader-text-preview className="min-h-0 space-y-3 overflow-auto overscroll-contain p-4 sm:p-5">
      {url ? <PageTextTools src={url} pageName={t('第 {value0} 页', { value0: formatNumber(page) })}/> :
        url === null ? <div className="reader-action-row">
          <span role="status">{t('本页加载失败')}</span>
          <button type="button" onClick={() => retry(attempt + 1)}><RotateCcw/>{t('重试')}</button>
        </div> : <p role="status" className="text-sm">{t('正在准备图片…')}</p>}
    </div>
  </ReaderActionSheet>;
}
