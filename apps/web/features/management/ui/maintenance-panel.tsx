'use client';

import { useSearchParams } from 'next/navigation';
import type { MaintenanceTab } from '../model/admin-catalog';
import { BackupsPanel } from './maintenance-backups';
import { MigrationPanel } from './maintenance-migration';

export function MaintenancePanel({ tab }: { tab: MaintenanceTab }) {
  const mode = useSearchParams().get('mode') === 'import' ? 'import' : 'export';
  return <div className="mt-5 min-w-0 space-y-4">
    {tab === 'backups' && <BackupsPanel />}
    {tab === 'migration' && <MigrationPanel key={mode} mode={mode} />}
  </div>;
}
