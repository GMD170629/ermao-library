import { Activity, ChartColumn, DatabaseBackup, FolderInput, LayoutDashboard, LibraryBig, ListChecks, Tags } from 'lucide-react';
import {
  analyticsTabs, catalogHref, catalogTabs, healthTabs, importTabs, maintenanceTabs, metadataTabs, overviewTabs, taskTabs,
  type ManagementTab
} from './model/admin-catalog';

export { catalogHref } from './model/admin-catalog';

const labels: Record<ManagementTab, string> = {
  overview: '书库概况',
  changes: '最近变化',
  issues: '待处理问题',
  storage: '存储空间',
  table: '图书表格',
  bulk: '批量编辑',
  editions: '作品与版本',
  resources: '文件与资源',
  authors: '作者',
  series: '系列',
  tags: '标签',
  publishers: '出版社',
  fields: '自定义字段值',
  duplicates: '重复图书',
  damaged: '损坏文件',
  missing: '丢失文件',
  incomplete: '缺失信息',
  gaps: '系列缺卷',
  quality: '内容质量',
  import: '文件导入',
  folders: '目录整理',
  organize: '智能整理',
  tasks: '扫描与导入',
  queue: '整理队列',
  moves: '目录移动',
  stats: '藏书统计',
  trends: '收藏趋势',
  reading: '我的阅读分析',
  space: '文件占用分析',
  index: '扫描与索引',
  history: '操作历史',
  trash: '回收站',
  backups: '备份恢复',
  migration: '数据迁移'
};

function tabs(keys: readonly ManagementTab[]) {
  return keys.map((key) => ({ key, label: labels[key], href: catalogHref(key) }));
}

export const managementGroups = [
  { label: '管理概览', icon: LayoutDashboard, tabs: tabs(overviewTabs) },
  { label: '图书与文件', icon: LibraryBig, tabs: tabs(catalogTabs) },
  { label: '元数据管理', icon: Tags, tabs: tabs(metadataTabs) },
  { label: '书库体检', icon: Activity, tabs: tabs(healthTabs) },
  { label: '导入与整理', icon: FolderInput, tabs: tabs(importTabs) },
  { label: '任务与记录', icon: ListChecks, tabs: tabs(taskTabs) },
  { label: '数据分析', icon: ChartColumn, tabs: tabs(analyticsTabs) }
];

export const backupGroup = { label: '备份与迁移', icon: DatabaseBackup, tabs: tabs(maintenanceTabs) };

const sections = new Map([...managementGroups, backupGroup].flatMap((group) =>
  group.tabs.map((current) => [current.href, { group, current }] as const)
));

export function managementSelection(pathname: string) {
  return sections.get(pathname);
}
