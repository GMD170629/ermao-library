import type { ReactNode } from 'react';
import { SettingsCenterShell } from './settings-center-shell';
import { SettingsTabs } from './settings-tabs';

export function RuntimeSettingsShell({ active, children }: { active: 'health' | 'logs'; children: ReactNode }) {
  return (
    <SettingsCenterShell title="运行状态">
      <SettingsTabs active={active} tabs={[
        { key: 'health', label: '系统健康检查', href: '/settings/health' },
        { key: 'logs', label: '系统日志', href: '/settings/logs' }
      ]} />
      <div className="mt-5 min-w-0 space-y-4">{children}</div>
    </SettingsCenterShell>
  );
}
