'use client';

import { Activity, ArrowLeft, ChartColumn, Database, FolderInput, LayoutDashboard, LibraryBig, Tags } from 'lucide-react';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useEffect, type MouseEvent } from 'react';
import { useAppSession } from '../../../components/layout/app-session-context';
import { MobileNavigationTrigger } from '../../../components/layout/mobile-navigation';
import { cn } from '../../../components/ui/cn';
import { useI18n } from '../../../i18n/provider';
import { SettingsTabs } from '../../settings/public';
import { analyticsTabs, bookFilters, catalogHref, catalogTabs, healthTabs, importTabs, isBookTab, maintenanceTabs, metadataTabs } from '../model/admin-catalog';
import { ChangesPanel } from './changes-panel';
import { IssuesPanel } from './issues-panel';
import { StoragePanel } from './storage-panel';
import { SummaryPanel } from './summary-panel';

const MaintenancePanel = dynamic(() => import('./maintenance-panel').then((module) => module.MaintenancePanel));
const AnalyticsPanel = dynamic(() => import('./analytics-panel').then((module) => module.AnalyticsPanel));
const ImportPanel = dynamic(() => import('./import-panel').then((module) => module.ImportPanel));
const HealthPanel = dynamic(() => import('./health-panel').then((module) => module.HealthPanel));
const MetadataPanel = dynamic(() => import('./metadata-panel').then((module) => module.MetadataPanel));
const CatalogPanel = dynamic(() => import('./catalog-panel').then((module) => module.CatalogPanel));

function tab(key: string, label: string) {
  return { key, label, href: key === 'overview' ? '/admin' : `/admin?page=${key}` };
}

const groups = [
  {
    label: '管理概览', icon: LayoutDashboard,
    tabs: [tab('overview', '书库概况'), tab('changes', '最近变化'), tab('issues', '待处理问题'), tab('storage', '存储空间')]
  },
  {
    label: '图书管理', icon: LibraryBig,
    tabs: [
      tab('books', '全部图书'), tab('table', '表格管理'), tab('bulk', '批量编辑'),
      tab('editions', '作品与版本'), tab('resources', '文件与资源')
    ]
  },
  {
    label: '元数据管理', icon: Tags,
    tabs: [
      tab('authors', '作者'), tab('series', '系列'), tab('tags', '标签'),
      tab('publishers', '出版社'), tab('fields', '自定义字段'), tab('metadata-sources', '元数据来源')
    ]
  },
  {
    label: '书库体检', icon: Activity,
    tabs: [
      tab('duplicates', '重复图书'), tab('damaged', '损坏文件'), tab('missing', '丢失文件'),
      tab('incomplete', '缺失信息'), tab('gaps', '系列缺卷'), tab('quality', '内容质量')
    ]
  },
  {
    label: '导入与整理', icon: FolderInput,
    tabs: [
      tab('import', '文件导入'), tab('folders', '目录整理'), tab('organize', '智能整理'),
      tab('rules', '自动化规则'), tab('tasks', '任务记录')
    ]
  },
  {
    label: '数据分析', icon: ChartColumn,
    tabs: [tab('stats', '藏书统计'), tab('trends', '收藏趋势'), tab('reading', '阅读分析'), tab('space', '空间分析')]
  },
  {
    label: '数据维护', icon: Database,
    tabs: [
      tab('sources', '书库来源'), tab('index', '扫描与索引'), tab('history', '操作历史'),
      tab('trash', '回收站'), tab('backups', '备份恢复'), tab('migration', '数据迁移')
    ]
  }
];

function useAdminSelection() {
  const key = useSearchParams().get('page');
  const group = groups.find(({ tabs }) => tabs.some((item) => item.key === key)) ?? groups[0];
  return { group, current: group.tabs.find((item) => item.key === key) ?? group.tabs[0] };
}

export function AdminNavigation({ onNavigate }: {
  onNavigate?: (event: MouseEvent<HTMLAnchorElement>, href: string) => void;
}) {
  const { t } = useI18n();
  const { group } = useAdminSelection();
  const session = useAppSession();
  if (!session?.authorization?.canManageSystem) return null;

  return (
    <nav aria-label={t('书库管理')} className="space-y-1">
      {onNavigate && (
        <Link href="/" onClick={(event) => onNavigate(event, '/')} className="mb-5 flex min-h-11 items-center gap-3 px-3">
          <ArrowLeft size={20} strokeWidth={1.75} />
          {t('返回阅读')}
        </Link>
      )}
      <div className="pb-2 px-3 text-xs font-semibold tracking-[0.08em] text-[var(--visual-color-app-text-tertiary)]">{t('书库管理')}</div>
      {groups.map((item) => {
        const Icon = item.icon;
        const href = item.tabs[0].href;
        return (
          <Link
            key={href}
            href={href}
            onClick={(event) => onNavigate?.(event, href)}
            aria-current={item === group ? 'location' : undefined}
            className={cn(
              'flex min-h-11 items-center gap-3 rounded-xl px-3 text-[15px] font-medium transition focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]',
              item === group ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)] hover:bg-black/[0.04]'
            )}
          >
            <Icon size={20} strokeWidth={1.75} aria-hidden="true" />
            {t(item.label)}
          </Link>
        );
      })}
    </nav>
  );
}

export function LibraryAdminPage({ addresses = [] }: { addresses?: string[] }) {
  const { t, locale } = useI18n();
  const session = useAppSession();
  const router = useRouter();
  const { group, current } = useAdminSelection();
  const params = useSearchParams();
  const catalogTab = catalogTabs.find((key) => key === current.key);
  const metadataTab = metadataTabs.find((key) => key === current.key);
  const importTab = importTabs.find((key) => key === current.key);
  const maintenanceTab = maintenanceTabs.find((key) => key === current.key);
  const analyticsTab = analyticsTabs.find((key) => key === current.key);
  const healthTab = healthTabs.find((key) => key === current.key);
  const libraryId = params.get('libraryId') ?? '';
  const tabs = group.tabs.map((item) => {
    if (isBookTab(current.key) && isBookTab(item.key) && params.size > 1) {
      return { ...item, href: catalogHref(item.key, bookFilters(params)) };
    }
    if (importTab && libraryId && (item.key === 'folders' || item.key === 'organize' || item.key === 'tasks')) {
      return { ...item, href: catalogHref(item.key, { libraryId }) };
    }
    if (maintenanceTab && libraryId && (item.key === 'index' || item.key === 'trash')) {
      return { ...item, href: catalogHref(item.key, { libraryId }) };
    }
    const target = libraryId && (
      (healthTab && healthTabs.find((key) => key === item.key)) ||
      (analyticsTab && analyticsTabs.find((key) => key === item.key))
    );
    return target ? { ...item, href: catalogHref(target, { libraryId }) } : item;
  });

  useEffect(() => {
    if (session?.user && !session.authorization?.canManageSystem) router.replace('/forbidden');
  }, [router, session]);

  if (!session?.authorization?.canManageSystem) return null;

  return (
    <section className="min-h-[calc(100vh-9rem)] rounded-[30px] bg-[#FCFBF9] px-1 py-3 sm:py-6 text-[#272522] sm:px-7 lg:px-9 lg:py-8">
      <header className="mb-4 flex items-center gap-3 sm:mb-7">
        <MobileNavigationTrigger />
        <h1 className="text-3xl font-semibold tracking-[-0.035em] lg:text-[40px]">{t(group.label)}</h1>
      </header>
      <div className={cn(
        '[&>nav]:gap-x-4 [&>nav]:gap-y-1 sm:[&>nav]:gap-x-7 [&>nav>a:focus-visible]:ring-2 [&>nav>a:focus-visible]:ring-[var(--visual-color-app-focus-ring)]',
        (group === groups[0] || analyticsTab) && (locale === 'zh-CN'
          ? 'max-sm:[&>nav]:justify-between max-sm:[&>nav]:gap-x-1 max-sm:[&>nav>a]:text-[clamp(12px,3.8vw,14px)]'
          : 'max-sm:[&>nav]:grid max-sm:[&>nav]:grid-cols-2'),
        (metadataTab || healthTab || maintenanceTab) && 'max-sm:[&>nav]:grid max-sm:[&>nav]:gap-x-1 max-sm:[&>nav>a]:justify-center max-sm:[&>nav>a]:text-[13px]',
        (metadataTab || healthTab || maintenanceTab) && ((healthTab || maintenanceTab) && locale === 'en-US'
          ? 'max-sm:[&>nav]:grid-cols-2 max-sm:[&>nav>a]:text-center'
          : 'max-sm:[&>nav]:grid-cols-3'),
        (catalogTab || importTab) && (locale === 'zh-CN'
          ? 'max-sm:[&>nav]:justify-between max-sm:[&>nav]:gap-x-0.5 max-sm:[&>nav>a]:text-[clamp(11px,3.45vw,14px)]'
          : 'max-sm:[&>nav]:gap-x-4 max-sm:[&>nav>a]:text-[13px]')
      )}>
        <SettingsTabs tabs={tabs} active={current.key} />
      </div>
      {group === groups[0] ? (
        <div key={`${session.user?.id}-${session.authorization.authzVersion}`} className="mt-5 space-y-5">
          {current.key === 'overview' && <SummaryPanel />}
          {current.key === 'changes' && <ChangesPanel />}
          {current.key === 'issues' && <IssuesPanel />}
          {current.key === 'storage' && <StoragePanel />}
        </div>
      ) : catalogTab ? (
        <CatalogPanel key={`${session.user?.id}-${session.authorization.authzVersion}`} tab={catalogTab} />
      ) : metadataTab ? (
        <MetadataPanel key={`${session.user?.id}-${session.authorization.authzVersion}-${metadataTab}`} tab={metadataTab} />
      ) : healthTab ? (
        <HealthPanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion, libraryId])}
          tab={healthTab} libraryId={libraryId} />
      ) : importTab ? (
        <ImportPanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion])}
          tab={importTab} addresses={addresses} />
      ) : analyticsTab ? (
        <AnalyticsPanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion, analyticsTab])}
          tab={analyticsTab} />
      ) : maintenanceTab ? (
        <MaintenancePanel key={JSON.stringify([session.user?.id, session.authorization.authzVersion, maintenanceTab])}
          tab={maintenanceTab} libraryId={libraryId} />
      ) : null}
    </section>
  );
}
