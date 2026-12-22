'use client';

import { Pause } from 'lucide-react';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { catalogHref, type HealthTab } from '../model/admin-catalog';
import { fileProblems } from '../model/admin-health';
import { actionLink } from './admin-controls';
import { HealthFiles } from './health-files';
import { DuplicatesPanel, GapsPanel } from './health-matches';
import { HealthReport } from './health-report';
import { useHealthScan } from './use-health-scan';

export function HealthPanel({ tab, libraryId }: { tab: HealthTab; libraryId: string }) {
  const { t, formatNumber } = useI18n();
  const check = useHealthScan(libraryId);
  const params = useSearchParams();
  const samples = tab === 'quality' && params.get('view') === 'sample';
  const txtIssues = tab === 'quality'
    ? check.scan.items.filter((item) => fileProblems[item.issue].category === 'quality').length : 0;
  const files = tab === 'damaged' || tab === 'missing' || samples;
  const choice = 'inline-flex min-h-10 items-center justify-center rounded-[10px] px-4 text-sm font-medium transition';
  const active = 'bg-white text-[#A63A1A] shadow-sm';

  return <div className="mt-5 min-w-0 space-y-4">
    {!files && check.scan.status === 'running' && (
      <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl bg-[#FAEEE7] px-4 py-1">
        <Link className={actionLink} href={catalogHref('damaged', { libraryId })}>
          {t('正在检查文件，已检查 {count} 个', { count: formatNumber(check.scan.checked) })}
        </Link>
        <Button icon={Pause} variant="ghost" onClick={check.pause}>暂停检查</Button>
      </div>
    )}
    {tab === 'quality' && (
      <nav aria-label={t('检查方式')} className="inline-flex rounded-xl bg-[#F2EEE9] p-1 text-[#706A64]">
        <Link scroll={false} href={catalogHref(tab, { libraryId })} aria-current={!samples ? 'page' : undefined}
          className={cn(choice, !samples && active)}>{t('资源状态')}</Link>
        <Link scroll={false} href={catalogHref(tab, { libraryId, view: 'sample' })} aria-current={samples ? 'page' : undefined}
          className={cn(choice, samples && active)}>{t('TXT 抽查')}{txtIssues > 0 && ' · ' + formatNumber(txtIssues)}</Link>
      </nav>
    )}
    {tab === 'duplicates' ? <DuplicatesPanel /> : tab === 'gaps' ? <GapsPanel /> :
      tab === 'incomplete' || (tab === 'quality' && !samples) ? <HealthReport key={tab} tab={tab} /> :
      <HealthFiles tab={tab} libraryId={libraryId} check={check} />}
  </div>;
}
