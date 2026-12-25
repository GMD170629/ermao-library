'use client';

import { ArrowDown } from 'lucide-react';
import type { LibraryAdminMove } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
export function MovePath({ path }: { path: Pick<LibraryAdminMove, 'source' | 'destination'> }) {
  const { t } = useI18n();
  return <div className="grid min-w-0 grid-cols-[auto_minmax(0,1fr)] items-start gap-x-2 text-sm leading-6">
    <span className="sr-only">{t('原路径')}</span>
    <ArrowDown size={15} className="mt-1.5 row-span-2 text-[#B84829]" aria-hidden="true" />
    <span className="col-start-2 break-all text-[#706A64]" data-i18n-skip>{path.source}</span>
    <span className="sr-only">{t('目标路径')}</span>
    <span className="col-start-2 break-all font-medium" data-i18n-skip>{path.destination}</span>
  </div>;
}
