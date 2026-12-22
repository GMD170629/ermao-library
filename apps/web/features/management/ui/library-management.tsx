'use client';

import dynamic from 'next/dynamic';
import { usePathname, useSearchParams } from 'next/navigation';
import { useAppSession } from '../../../components/layout/app-session-context';
import { managementGroups, managementSelection } from '../navigation';
import { SettingsCenterShell, SettingsTabs } from '../../settings/public';
import { analyticsTabs, bookFilters, catalogHref, catalogTabs, healthTabs, importTabs, isBookTab, maintenanceTabs, metadataTabs, taskTabs } from '../model/admin-catalog';
import { ChangesPanel } from './changes-panel';
import { IssuesPanel } from './issues-panel';
import { StoragePanel } from './storage-panel';
import { SummaryPanel } from './summary-panel';

const MaintenancePanel = dynamic(() => import('./maintenance-panel').then((module) => module.MaintenancePanel));
const AnalyticsPanel = dynamic(() => import('./analytics-panel').then((module) => module.AnalyticsPanel));
const TaskPanel = dynamic(() => import('./task-panel').then((module) => module.TaskPanel));
const ImportPanel = dynamic(() => import('./import-panel').then((module) => module.ImportPanel));
const HealthPanel = dynamic(() => import('./health-panel').then((module) => module.HealthPanel));
const MetadataPanel = dynamic(() => import('./metadata-panel').then((module) => module.MetadataPanel));
const CatalogPanel = dynamic(() => import('./catalog-panel').then((module) => module.CatalogPanel));

export function LibraryManagementPage({ addresses = [] }: { addresses?: string[] }) {
  const session = useAppSession();
  const params = useSearchParams();
  const selection = managementSelection(usePathname());
  if (!selection || !session?.authorization?.canManageSystem) return null;

  const { group, current } = selection;
  const catalogTab = catalogTabs.find((key) => key === current.key);
  const metadataTab = metadataTabs.find((key) => key === current.key);
  const importTab = importTabs.find((key) => key === current.key);
  const taskTab = taskTabs.find((key) => key === current.key);
  const maintenanceTab = maintenanceTabs.find((key) => key === current.key);
  const analyticsTab = analyticsTabs.find((key) => key === current.key);
  const healthTab = healthTabs.find((key) => key === current.key);
  const libraryId = params.get('libraryId') ?? '';
  const tabs = group.tabs.map((item) => {
    if (isBookTab(current.key) && isBookTab(item.key) && params.size > 0) {
      return { ...item, href: catalogHref(item.key, bookFilters(params)) };
    }
    const scoped = libraryId && (
      healthTab || analyticsTab || catalogTab ||
      (importTab && item.key !== 'import') ||
      (taskTab && item.key !== 'history')
    );
    return scoped ? { ...item, href: catalogHref(item.key, { libraryId }) } : item;
  });

  return (
    <SettingsCenterShell title={group.label}>
      <SettingsTabs tabs={tabs} active={current.key} />
      {group === managementGroups[0] ? (
        <div key={`${session.user?.id}-${session.authorization.authzVersion}`} className="mt-5 space-y-5">
          {current.key === 'overview' && <SummaryPanel />}
          {current.key === 'changes' && <ChangesPanel />}
          {current.key === 'issues' && <IssuesPanel />}
          {current.key === 'storage' && <StoragePanel />}
        </div>
      ) : catalogTab ? (
        <CatalogPanel key={`${session.user?.id}-${session.authorization.authzVersion}`} tab={catalogTab} />
      ) : metadataTab ? (
        <MetadataPanel key={`${session.user?.id}-${session.authorization.authzVersion}-${metadataTab}`} tab={metadataTab} />
      ) : healthTab ? (
        <HealthPanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion, libraryId])}
          tab={healthTab} libraryId={libraryId} />
      ) : importTab ? (
        <ImportPanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion])}
          tab={importTab} addresses={addresses} />
      ) : taskTab ? (
        <TaskPanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion, taskTab])}
          tab={taskTab} libraryId={libraryId} />
      ) : analyticsTab ? (
        <AnalyticsPanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion, analyticsTab])}
          tab={analyticsTab} />
      ) : maintenanceTab ? (
        <MaintenancePanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion, maintenanceTab])}
          tab={maintenanceTab} />
      ) : null}
    </SettingsCenterShell>
  );
}
