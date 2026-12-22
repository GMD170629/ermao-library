import type {
  LibraryAdminFileFinding, LibraryAdminHealthCount, LibraryAdminVolumeGap
} from '@/generated/management';
import { catalogHref, commonFilters } from './admin-catalog';
import { catalogCsv } from './catalog-csv';

export const healthPageSize = 15;
export const duplicateMatches = [
  { value: 'identity', label: '书名与作者' }, { value: 'isbn', label: 'ISBN' }
] as const;
export const gapSources = [
  { value: 'all', label: '全部来源' }, { value: 'series', label: '图书系列' }, { value: 'volumes', label: '分卷图书' }
] as const;
export type ReportTab = 'incomplete' | 'quality';
export type HealthIssue = LibraryAdminHealthCount['issue'];
export const reportIssues = {
  incomplete: ['title', 'author', 'cover', 'description', 'tags', 'seriesIndex'],
  quality: ['unreadable', 'failed', 'empty', 'pages', 'audio']
} as const satisfies Record<ReportTab, readonly HealthIssue[]>;

export const issueLabels = {
  title: '缺少书名', author: '缺少作者', cover: '缺少封面', description: '缺少简介',
  tags: '缺少标签', seriesIndex: '缺少系列序号', unreadable: '暂无可读资源', failed: '导入异常',
  empty: '缺少可用文件', pages: '页数异常', audio: '音频数据异常'
} satisfies Record<HealthIssue, string>;

type Params = Pick<URLSearchParams, 'get'>;

export function duplicateFilters(params: Params) {
  const group = params.get('group')?.trim() ?? '';
  return {
    ...commonFilters(params), group: group.length <= 191 ? group : '',
    match: duplicateMatches.find((option) => option.value === params.get('match'))?.value ?? 'identity'
  };
}

export function gapFilters(params: Params) {
  return {
    ...commonFilters(params),
    source: gapSources.find((option) => option.value === params.get('source'))?.value ?? 'all'
  };
}

export function reportFilters(tab: ReportTab, params: Params): ReturnType<typeof commonFilters> & { issue: HealthIssue | 'all' } {
  const issue = reportIssues[tab].find((key) => key === params.get('issue')) ?? 'all';
  return { ...commonFilters(params), issue };
}

export function gapHref(gap: LibraryAdminVolumeGap, libraryId: string) {
  if (gap.bookId) return catalogHref('resources', { bookId: gap.bookId, order: 'path' });
  return catalogHref('table', {
    libraryId, sort: 'series_index', direction: 'asc',
    filters: JSON.stringify({ combinator: 'ALL', conditions: [{ field: 'series', operator: 'equals', value: gap.name }] })
  });
}

export type FileIssue = LibraryAdminFileFinding['issue'];
export type FileTab = 'damaged' | 'missing' | 'quality';
export type FileCategory = FileTab | 'review';

export const fileProblems = {
  missing: { category: 'missing', label: '原路径未找到' },
  root: { category: 'review', label: '根目录为空或不可用' },
  unavailable: { category: 'review', label: '无法访问文件' },
  changed: { category: 'review', label: '大小或修改时间已变化' },
  empty: { category: 'damaged', label: '空文件' },
  archive: { category: 'damaged', label: '压缩包结构异常' },
  pdf: { category: 'damaged', label: 'PDF 头尾异常' },
  mobi: { category: 'damaged', label: 'MOBI 文件头异常' },
  blank: { category: 'quality', label: '正文为空白' },
  encoding: { category: 'quality', label: '疑似乱码' }
} as const satisfies Record<FileIssue, { category: FileCategory; label: string }>;

export function fileFindings(rows: LibraryAdminFileFinding[], category: FileCategory, search: string) {
  const term = search.toLowerCase();
  return rows.filter((row) => fileProblems[row.issue].category === category &&
    (!term || [row.path, row.libraryName, row.title].some((value) => value.toLowerCase().includes(term))));
}

export function findingsCsv(rows: LibraryAdminFileFinding[], t: (value: string) => string) {
  return catalogCsv([
    [t('书库'), t('书名'), t('相对路径'), t('检查结果')],
    ...rows.map((row) => [row.libraryName, row.title, row.path, t(fileProblems[row.issue].label)])
  ]);
}
