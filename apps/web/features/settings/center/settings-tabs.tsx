'use client';

import Link from 'next/link';
import { useEffect, useState, type MouseEvent } from 'react';
import { cn } from '../../../components/ui/cn';
import { useI18n } from '../../../i18n/provider';

export type SettingsTab = {
  key: string;
  label: string;
  href: string;
  count?: number;
};

export function SettingsTabs({ tabs, active }: { tabs: SettingsTab[]; active: string }) {
  const { t, locale } = useI18n();
  const compactRow = locale === 'zh-CN' && tabs.length > 2;
  const grid = locale === 'en-US' && tabs.length > 2;
  const [pendingKey, setPendingKey] = useState<string | null>(null);

  useEffect(() => {
    setPendingKey(null);
  }, [active]);

  function beginTabNavigation(event: MouseEvent<HTMLAnchorElement>, key: string) {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    setPendingKey(key);
  }

  return (
    <nav aria-label={t('页面分区')} className={cn(
      'flex flex-wrap gap-x-4 gap-y-1 border-b border-[#DEDAD4] sm:gap-x-7',
      compactRow && 'max-sm:justify-between max-sm:gap-x-1',
      compactRow && tabs.length === 5 && 'max-[360px]:grid max-[360px]:grid-cols-3',
      compactRow && tabs.length > 5 && 'max-[420px]:grid max-[420px]:grid-cols-3',
      grid && 'max-sm:grid max-sm:gap-x-1',
      grid && tabs.length > 3 && tabs.length % 2 === 1 && 'max-sm:[&>a:last-child]:col-span-2',
      grid && (tabs.length !== 3 ? 'max-sm:grid-cols-2' : 'max-sm:grid-cols-3')
    )}>
      {tabs.map((tab) => {
        const selected = pendingKey ? pendingKey === tab.key : active === tab.key;
        const current = active === tab.key;
        return (
          <Link
            key={tab.key}
            href={tab.href}
            prefetch={false}
            onClick={(event) => beginTabNavigation(event, tab.key)}
            aria-current={current ? 'page' : undefined}
            data-pending-navigation={selected && !current ? 'true' : undefined}
            className={cn(
              'relative inline-flex min-h-11 items-center gap-2 pb-3 text-sm font-medium transition focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]',
              compactRow && 'max-sm:justify-center max-sm:text-center max-sm:text-[clamp(12px,3.35vw,14px)]',
              grid && 'max-sm:justify-center max-sm:text-center max-sm:text-[13px]',
              selected ? 'text-[#ED4D2D]' : 'text-[#716B64] hover:text-[#2C2926]'
            )}
          >
            {t(tab.label)}
            {typeof tab.count === 'number' ? <span className="text-xs">{tab.count}</span> : null}
            <span
              aria-hidden="true"
              className={cn(
                'absolute inset-x-0 bottom-[-1px] h-0.5 origin-left rounded-full bg-[#ED4D2D] transition-transform duration-150 ease-out',
                selected ? 'scale-x-100' : 'scale-x-0'
              )}
            />
          </Link>
        );
      })}
    </nav>
  );
}
