import type { ReactNode } from 'react';
import { LibraryManagementPage } from '../../../features/management/public';
import { transferAddresses } from '../../../lib/transfer-addresses';

export default async function ManagementLayout({ children }: { children: ReactNode }) {
  // Keep book selections and uploads mounted when navigating between sibling tabs.
  return <>
    <LibraryManagementPage addresses={await transferAddresses()} />
    {children}
  </>;
}
