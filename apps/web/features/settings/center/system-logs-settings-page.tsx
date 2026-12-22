import { ManagementLogsPage } from '../../management/public';
import { RuntimeSettingsShell } from './runtime-settings-shell';

export function SystemLogsSettingsPage() {
  return (
    <RuntimeSettingsShell active="logs">
      <ManagementLogsPage embedded />
    </RuntimeSettingsShell>
  );
}
