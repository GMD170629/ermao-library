'use client';

import { Pencil, Trash2 } from 'lucide-react';
import type { ReactNode } from 'react';
import { useI18n } from '@/i18n/provider';
import { metadataPageSize } from '../model/admin-metadata';
import { PagedPanel, QueryState } from './admin-controls';
import { iconButton } from './catalog-controls';

export const metadataRow = 'flex min-w-0 items-center gap-2 px-2 py-3 hover:bg-[#FCFBF9] sm:gap-4 sm:px-5';
export const rowTitle = 'break-words text-[15px] font-medium leading-6 hover:text-[#BC3D21] focus-visible:underline';

export function MetadataActions({ name, onEdit, onRemove, removeLabel = '移除' }: {
  name: string; onEdit: () => void; onRemove: () => void; removeLabel?: string;
}) {
  const { t } = useI18n();
  return <div className="flex shrink-0">
    <button className={iconButton} title={t('重命名')} aria-label={t('重命名「{name}」', { name })} onClick={onEdit}><Pencil size={16} /></button>
    <button className={iconButton} title={t(removeLabel)} aria-label={t(removeLabel === '删除' ? '删除「{name}」' : removeLabel === '清空' ? '清空「{name}」' : '移除「{name}」', { name })}
      onClick={onRemove}><Trash2 size={16} /></button>
  </div>;
}

export function MetadataState({ query }: { query: { data: unknown; refresh: () => void } }) {
  return <QueryState failed={query.data === null} retry={query.refresh} message="读取元数据失败" />;
}

export function MetadataList(props: {
  page: number; total: number; href: (p: number) => string; empty: string; children: ReactNode;
}) {
  return <PagedPanel {...props} pageSize={metadataPageSize} />;
}
