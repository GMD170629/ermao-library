'use client';

import { useSearchParams } from 'next/navigation';
import { analyticsFilters } from '../model/admin-analytics';
import type { AnalyticsTab } from '../model/admin-catalog';
import { CollectionStats } from './analytics-stats';
import { CollectionTrends } from './analytics-trends';
import { ReadingAnalysis } from './analytics-reading';
import { StoragePanel } from './storage-panel';
import { SummaryPanel } from './summary-panel';

export function AnalyticsPanel({ tab }: { tab: AnalyticsTab }) {
  const filters = analyticsFilters(useSearchParams());
  switch (tab) {
    case 'stats': return <CollectionStats {...filters} />;
    case 'trends': return <CollectionTrends {...filters} />;
    case 'reading': return <ReadingAnalysis {...filters} />;
    case 'overview': return <div className="mt-5 space-y-5"><SummaryPanel /></div>;
    case 'storage': return <div className="mt-5 space-y-5"><StoragePanel /></div>;
  }
}
