import { NetworkProxySettingsPanel } from './network-proxy-settings-panel';
import { SettingsCenterShell } from './settings-center-shell';

export function NetworkProxySettingsPage() {
  return (
    <SettingsCenterShell title="网络与代理" description="配置代理连接和适用域名，测试服务器的网络连接。">
      <NetworkProxySettingsPanel />
    </SettingsCenterShell>
  );
}
