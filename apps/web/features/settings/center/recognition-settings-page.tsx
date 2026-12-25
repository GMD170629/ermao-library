'use client';

import dynamic from 'next/dynamic';
import { useSearchParams } from 'next/navigation';
import { recognitionSettings } from '../navigation';
import { SettingsCenterShell } from './settings-center-shell';
import { SettingsTabs } from './settings-tabs';

const RecognitionSettingsPanel = dynamic(() => import('../../organize/public').then((module) => module.RecognitionSettingsPanel));
const MetadataProvidersPanel = dynamic(() => import('../../organize/public').then((module) => module.MetadataProvidersPanel));

export function RecognitionSettingsPage() {
  const active = useSearchParams().get('tab') === 'providers' ? 'providers' : 'recognition';
  return (
    <SettingsCenterShell title="识别设置" description="设置图书识别规则，配置用于补全元数据的数据源。">
      <SettingsTabs
        active={active}
        tabs={[
          { key: 'recognition', label: '识别设置', href: recognitionSettings.recognition },
          { key: 'providers', label: '数据源配置', href: recognitionSettings.providers }
        ]}
      />
      <div className="mt-6">
        {active === 'providers' ? <MetadataProvidersPanel /> : <RecognitionSettingsPanel />}
      </div>
    </SettingsCenterShell>
  );
}
