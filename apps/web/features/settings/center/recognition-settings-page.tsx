'use client';

import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { ArrowUpRight } from 'lucide-react';
import { I18nText } from '@/i18n/provider';
import { catalogHref } from '../../management/navigation';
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
        {active === 'providers' ? <MetadataProvidersPanel /> : <>
          <RecognitionSettingsPanel />
          <Link href={catalogHref('organize')} className="mt-3 inline-flex min-h-11 items-center gap-1 text-sm font-medium text-[#BC3D21] hover:underline">
            <I18nText>查看推荐图书</I18nText><ArrowUpRight size={15} />
          </Link>
        </>}
      </div>
    </SettingsCenterShell>
  );
}
