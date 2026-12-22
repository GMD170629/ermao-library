'use client';

import { useSearchParams } from 'next/navigation';
import { analyticsFilters } from '../model/admin-analytics';
import type { AnalyticsTab } from '../model/admin-catalog';
import { CollectionStats } from './analytics-stats';
import { CollectionTrends } from './analytics-trends';
import { ReadingAnalysis } from './analytics-reading';
import { SpaceAnalysis } from './analytics-space';

export function AnalyticsPanel({ tab }: { tab: AnalyticsTab }) {
  const filters = analyticsFilters(useSearchParams());
  switch (tab) {
    case 'stats': return <CollectionStats {...filters} />;
    case 'trends': return <CollectionTrends {...filters} />;
    case 'reading': return <ReadingAnalysis {...filters} />;
    case 'space': return <SpaceAnalysis {...filters} />;
  }
}
