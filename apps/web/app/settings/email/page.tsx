import { redirect } from 'next/navigation';
import { serviceSettings } from '../../../features/settings/navigation';
import { EmailSettingsPage } from '../../../features/settings/center/email-settings-page';

export default async function Page({ searchParams }: { searchParams: Promise<{ tab?: string }> }) {
  if ((await searchParams).tab === 'smtp') redirect(serviceSettings.smtp);
  return <EmailSettingsPage />;
}
