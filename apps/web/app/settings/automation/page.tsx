import { AutomationSettingsPage } from '../../../features/automation/public';
import { serviceSettings } from '../../../features/settings/navigation';
import { redirect } from 'next/navigation';

export default async function Page({ searchParams }: { searchParams: Promise<{ tab?: string }> }) {
  if ((await searchParams).tab === 'service') redirect(serviceSettings.mcp);
  return <AutomationSettingsPage />;
}
