'use client';

import { FileClock, FolderCog, FolderSync, SlidersHorizontal } from 'lucide-react';
import dynamic from 'next/dynamic';
import { useState } from 'react';
import { useSearchParams } from 'next/navigation';
import { ImportTasksPage } from '../../import-tasks/import-tasks-page';
import { cn } from '../../../components/ui/cn';
import { SettingsCenterShell } from './settings-center-shell';
import { useI18n as useAttributeI18n } from '@/i18n/provider';

const SettingsPage = dynamic(() => import('../settings-page').then((module) => module.SettingsPage));
const ImportPreferencesPanel = dynamic(() => import('./import-preferences-panel').then((module) => module.ImportPreferencesPanel));
const LibraryScanSettingsPanel = dynamic(() => import('./library-scan-settings-panel').then((module) => module.LibraryScanSettingsPanel));

export function LibraryImportSettingsPage() {
  const { t: i18nAttribute } = useAttributeI18n();
  const requested = useSearchParams().get('tab');
  const [activeTab, setActiveTab] = useState<'history' | 'folders' | 'scan' | 'preferences'>(requested === 'folders' ? 'folders' : 'history');
  const tabs = [
    { id: 'history' as const, label: '导入记录', icon: FileClock },
    { id: 'folders' as const, label: '书库', icon: FolderCog },
    { id: 'scan' as const, label: '自动扫描', icon: FolderSync },
    { id: 'preferences' as const, label: '偏好设置', icon: SlidersHorizontal }
  ];

  return (
    <SettingsCenterShell title={i18nAttribute("书库来源和导入")} description={i18nAttribute("管理书库、识别规则与最近导入活动。")}>
      <div>
        <div className="mb-6 flex gap-1 overflow-x-auto border-b border-[#DEDAD4]" role="tablist" aria-label={i18nAttribute("书库来源与导入")}>
          {tabs.map((tab) => {
            const Icon = tab.icon;
            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={activeTab === tab.id}
                onClick={() => setActiveTab(tab.id)}
                className={cn(
                  'relative flex min-h-12 shrink-0 items-center gap-2 px-4 text-sm font-medium outline-none transition-colors focus-visible:bg-[#FAF2EE]',
                  activeTab === tab.id ? 'text-[#D94724]' : 'text-[#77716A] hover:text-[#2A2825]'
                )}
              >
                <Icon size={17} />
                {i18nAttribute(tab.label)}
                {activeTab === tab.id ? <span className="absolute inset-x-3 bottom-0 h-0.5 bg-[#E64A2E]" /> : null}
              </button>
            );
          })}
        </div>
        <section role="tabpanel" aria-label={tabs.find((tab) => tab.id === activeTab)?.label}>
          {activeTab === 'history' ? <ImportTasksPage embedded /> : null}
          {activeTab === 'folders' ? <SettingsPage embedded initialSection="书库" /> : null}
          {activeTab === 'scan' ? <LibraryScanSettingsPanel /> : null}
          {activeTab === 'preferences' ? <ImportPreferencesPanel /> : null}
        </section>
      </div>
    </SettingsCenterShell>
  );
}
