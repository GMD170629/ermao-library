'use client';

import type { ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { cn } from '../../../components/ui/cn';
import { useI18n } from '../../../i18n/provider';

export function ReaderPagePreview({ kind, page, peek = false, children }: {
  kind: 'pdf' | 'comic'; page: number; peek?: boolean; children: ReactNode;
}) {
  const { t, formatNumber } = useI18n();
  const label = t('第 {value0} 页预览', { value0: formatNumber(page) });
  return createPortal(
    <div
      className={cn('pointer-events-none fixed inset-0 z-[100] flex justify-center', peek ? 'items-center bg-black/65' : 'items-end pb-[calc(9rem+env(safe-area-inset-bottom))]')}
      data-comic-preview={kind === 'comic' ? (peek ? 'peek' : 'scrub') : undefined}
      data-comic-preview-page={kind === 'comic' ? page - 1 : undefined}
      data-pdf-preview-page={kind === 'pdf' ? page : undefined}
    >
      <div className="overflow-hidden rounded-xl bg-stone-950/95 p-1.5 text-white shadow-2xl" role="status">
        <div className={cn('relative flex items-center justify-center', peek ? 'h-[75dvh] w-[min(85vw,36rem)]' : 'h-[min(32dvh,13rem)] w-36')}>
          {children}
        </div>
        <div className="py-1 text-center text-sm tabular-nums">{label}</div>
      </div>
    </div>, document.body
  );
}
