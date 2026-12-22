import type { ImportTaskState } from '../api/client';

export const pageSizes = [10, 20, 50] as const;
export type ImportFilters = {
  libraryId: string;
  keyword: string;
  state: ImportTaskState | 'ALL';
  pageSize: typeof pageSizes[number];
  p: number;
};

export function readImportFilters(params?: Pick<URLSearchParams, 'get'>): ImportFilters {
  const state = params?.get('state');
  const page = Number(params?.get('p'));
  const size = Number(params?.get('pageSize'));
  return {
    libraryId: params?.get('libraryId') || '',
    keyword: params?.get('keyword')?.trim() || '',
    state: state === 'FAILED' || state === 'SUCCEEDED' || state === 'RUNNING' || state === 'QUEUED' ? state : 'ALL',
    pageSize: pageSizes.find((value) => value === size) ?? pageSizes[0],
    p: Number.isSafeInteger(page) && page > 0 && page <= 1_000_000 ? page : 1
  };
}

export function filterQuery({ keyword, state, pageSize, p }: ImportFilters) {
  return {
    keyword: keyword || undefined,
    state: state === 'ALL' ? undefined : state,
    pageSize: pageSize === pageSizes[0] ? undefined : pageSize,
    p
  };
}

export function importTaskHref(taskId: string) {
  return `/import-tasks?taskId=${encodeURIComponent(taskId)}`;
}
