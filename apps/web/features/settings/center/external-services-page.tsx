'use client';

import dynamic from 'next/dynamic';
import { useSearchParams } from 'next/navigation';
import { useAppSession } from '@/components/layout/app-session-context';
import { serviceSettings } from '../navigation';
import { SettingsCenterShell } from './settings-center-shell';
import { SettingsTabs } from './settings-tabs';

const OpdsPanel = dynamic(() => import('./opds-settings-panel').then((m) => m.OpdsSettingsPanel));
const SmtpPanel = dynamic(() => import('./smtp-settings-panel').then((m) => m.SmtpSettingsPanel));
const McpPanel = dynamic(() => import('../../automation/public').then((m) => m.McpServicePanel));

export function ExternalServicesPage() {
  const session = useAppSession();
  const tab = useSearchParams().get('tab');
  const tabs = [
    { key: 'opds', label: 'OPDS 阅读', href: serviceSettings.opds },
    { key: 'smtp', label: 'SMTP 发件', href: serviceSettings.smtp },
    ...(session?.authorization?.isAdmin ? [{ key: 'mcp', label: 'MCP 服务', href: serviceSettings.mcp }] : [])
  ];
  const active = tabs.find(({ key }) => key === tab)?.key ?? 'opds';
  return (
    <SettingsCenterShell title="外部服务" description="管理第三方阅读器访问、系统发件和自动化客户端连接。">
      <SettingsTabs tabs={tabs} active={active} />
      <div className="mt-6 min-w-0">
        {active === 'opds' && <OpdsPanel />}
        {active === 'smtp' && <SmtpPanel />}
        {active === 'mcp' && <McpPanel />}
      </div>
    </SettingsCenterShell>
  );
}
