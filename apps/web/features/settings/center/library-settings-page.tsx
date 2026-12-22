'use client';

import { ArrowLeft } from 'lucide-react';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useAppSession } from '@/components/layout/app-session-context';
import { useI18n } from '@/i18n/provider';
import { catalogHref } from '../../management/navigation';
import { librarySettings } from '../navigation';
import { SettingsCenterShell } from './settings-center-shell';
import { SettingsTabs } from './settings-tabs';

const LibrarySourcesPanel = dynamic(() => import('../library-sources-panel').then((m) => m.LibrarySourcesPanel));
const ImportPreferencesPanel = dynamic(() => import('./import-preferences-panel').then((m) => m.ImportPreferencesPanel));
const LibraryScanSettingsPanel = dynamic(() => import('./library-scan-settings-panel').then((m) => m.LibraryScanSettingsPanel));
const FieldDefinitions = dynamic(() => import('../../management/public').then((m) => m.FieldDefinitions));

export function LibrarySettingsPage() {
  const { t } = useI18n();
  const params = useSearchParams();
  const tab = params.get('tab');
  const session = useAppSession();
  const tabs = [
    { key: 'folders', label: '书库来源', href: librarySettings.folders },
    { key: 'scan', label: '自动扫描', href: librarySettings.scan },
    { key: 'preferences', label: '导入偏好', href: librarySettings.preferences },
    ...(session?.authorization?.isAdmin
      ? [{ key: 'fields', label: '字段定义', href: librarySettings.fields }] : [])
  ];
  const active = tabs.find(({ key }) => key === tab)?.key ?? 'folders';
  return (
    <SettingsCenterShell title="书库设置" description="配置书库来源、自动扫描和导入规则。">
      <SettingsTabs tabs={tabs} active={active} />
      <div className="mt-6 min-w-0 space-y-4">
        {active === 'folders' && <LibrarySourcesPanel />}
        {active === 'scan' && <>
          <div className="flex flex-wrap items-center justify-between gap-x-4 text-sm leading-6 text-[#706A64]">
            {t('自动扫描设置对所有启用的书库生效。')}
            {params.get('from') === 'index' && (
              <Link href={catalogHref('index', { libraryId: params.get('libraryId') ?? '' })} prefetch={false}
                className="inline-flex min-h-11 items-center gap-1 font-medium text-[#BC3D21] hover:underline">
                <ArrowLeft size={16} />{t('返回扫描与索引')}
              </Link>
            )}
          </div>
          <LibraryScanSettingsPanel />
        </>}
        {active === 'preferences' && <ImportPreferencesPanel />}
        {active === 'fields' && <FieldDefinitions />}
      </div>
    </SettingsCenterShell>
  );
}
