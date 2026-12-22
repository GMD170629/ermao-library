'use client';

import { useSearchParams } from 'next/navigation';
import { LibrarySourcesPanel } from '../../settings/public';
import type { MaintenanceTab } from '../model/admin-catalog';
import { BackupsPanel } from './maintenance-backups';
import { HistoryPanel } from './maintenance-history';
import { IndexPanel } from './maintenance-index';
import { MigrationPanel } from './maintenance-migration';
import { TrashPanel } from './maintenance-trash';

export function MaintenancePanel({ tab, libraryId }: { tab: MaintenanceTab; libraryId: string }) {
  const mode = useSearchParams().get('mode') === 'import' ? 'import' : 'export';
  return <div className="mt-5 min-w-0 space-y-4">
    {tab === 'sources' && <LibrarySourcesPanel />}
    {tab === 'index' && <IndexPanel libraryId={libraryId} />}
    {tab === 'history' && <HistoryPanel />}
    {tab === 'trash' && <TrashPanel />}
    {tab === 'backups' && <BackupsPanel />}
    {tab === 'migration' && <MigrationPanel key={mode} mode={mode} />}
  </div>;
}
