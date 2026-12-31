'use client';

import { ExternalLink } from 'lucide-react';
import { useI18n } from '@/i18n/provider';
import type { ExternalEntry } from '@/types/book';

export function ExternalEntries({ entries, label }: { entries?: readonly ExternalEntry[]; label: string }) {
  const { t } = useI18n();
  if (!entries?.length) return null;
  return (
    <div className="mt-3 flex min-w-0 flex-wrap items-baseline gap-x-3 gap-y-1 text-sm">
      <span className="text-[var(--visual-color-app-text-tertiary)]">{label}</span>
      <ul aria-label={label} className="flex min-w-0 flex-wrap gap-x-4 gap-y-1">
        {entries.map(({ providerId, externalId, providerName, url }) => {
          const text = <span className="[overflow-wrap:anywhere]">{t(providerName)} <span className="tabular-nums">{externalId}</span></span>;
          return (
            <li key={JSON.stringify([providerId, externalId])} data-i18n-skip className="min-w-0 text-[var(--visual-color-app-text-secondary)]">
              {url ? (
                <a href={url} target="_blank" rel="noopener noreferrer"
                  className="inline-flex max-w-full items-center gap-1 rounded-sm underline decoration-[var(--visual-color-app-divider)] underline-offset-4 hover:text-[var(--visual-color-app-brand-accent)] focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]">
                  {text}<ExternalLink size={13} aria-hidden className="shrink-0" />
                </a>
              ) : text}
            </li>
          );
        })}
      </ul>
    </div>
  );
}
