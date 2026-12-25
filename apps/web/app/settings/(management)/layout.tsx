import type { ReactNode } from 'react';
import { LibraryManagementPage } from '../../../features/management/public';

export default function ManagementLayout({ children }: { children: ReactNode }) {
  // Keep book selections mounted when navigating between sibling tabs.
  return <>
    <LibraryManagementPage />
    {children}
  </>;
}
