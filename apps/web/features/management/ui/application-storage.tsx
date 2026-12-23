'use client';

import { useState } from 'react';
import { Button } from '@/components/ui/button';
import { useToast } from '@/components/ui/feedback';
import { useI18n } from '@/i18n/provider';
import type { StorageCategory, useStorageManagement } from '../../settings/public';
import { fileSize } from '../model/admin-overview';
import { panel, subtle } from './admin-controls';
import { AdminDialog } from './admin-dialog';

const categories: Record<StorageCategory, { label: string; color: string }> = {
  program: { label: '程序与依赖', color: 'var(--visual-color-app-brand-accent)' },
  database: { label: '数据库', color: 'var(--visual-color-app-focus-ring)' },
  images: { label: '图片', color: 'var(--visual-color-app-warning)' },
  cache: { label: '缓存', color: 'var(--visual-color-app-success)' },
  logs: { label: '日志', color: 'var(--visual-color-app-text-secondary)' },
  updates: { label: '更新文件', color: 'var(--visual-color-app-accent-soft)' },
  uploads: { label: '上传暂存', color: 'var(--visual-color-app-danger-container)' },
  other: { label: '其他', color: 'var(--visual-color-app-divider-strong)' }
};

export function ApplicationStorage({ storage, onCleared }: {
  storage: ReturnType<typeof useStorageManagement>;
  onCleared: () => void;
}) {
  const { t, locale, formatDateTime } = useI18n();
  const toast = useToast();
  const [target, setTarget] = useState<StorageCategory | null>(null);
  const { usage, loading, error, clear } = storage;
  const total = usage?.categories.reduce((sum, row) => sum + row.sizeBytes, 0) ?? 0;
  const percent = new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 1 });

  return <section id="application-storage" tabIndex={-1} aria-labelledby="application-storage-title" className={panel + ' scroll-mt-6 px-5 py-5 sm:px-6 sm:py-6'}>
    <div className="flex flex-wrap items-center justify-between gap-3">
      <h2 id="application-storage-title" className="text-lg font-semibold">{t('系统目录与清理')}</h2>
      {usage && <span className={subtle}>{t('已用')} <strong className="ml-1 text-base tabular-nums text-[#272522]">{fileSize(total, locale)}</strong></span>}
    </div>
    <p className={subtle + ' mt-1'}>{t('这里统计全站系统目录。清理会影响所有书库和用户。')}</p>
    {error && <p role="alert" className="mt-3 text-sm text-[var(--visual-color-app-danger)]">{t('读取空间用量失败')}</p>}
    {usage ? <div aria-busy={loading}>
      <div className={subtle + ' mt-1 flex flex-wrap justify-between gap-x-4 gap-y-1'}>
        <span className="break-all" data-i18n-skip>{usage.root}</span>
        <span>{t('上次完整统计')} <time dateTime={usage.sampledAt}>{formatDateTime(usage.sampledAt)}</time></span>
      </div>
      <div className="my-5 flex h-3 overflow-hidden rounded-full bg-[#F3F1EE]" role="img" aria-label={t('系统目录空间组成')}>
        {usage.categories.map(({ id, sizeBytes }) => <span key={id}
          style={{ width: `${total ? sizeBytes / total * 100 : 0}%`, backgroundColor: categories[id].color }}
          title={`${t(categories[id].label)} ${fileSize(sizeBytes, locale)}`} />)}
      </div>
      <ul className="divide-y divide-[#EFEAE5]">
        {usage.categories.map(({ id, sizeBytes, clearable }) => (
          <li key={id} className="grid min-h-16 grid-cols-[minmax(0,1fr)_auto_4.5rem] items-center gap-x-2 py-2 text-sm sm:grid-cols-[minmax(0,1fr)_8rem_7rem] sm:gap-x-5">
            <div className="flex min-w-0 items-center gap-2.5">
              <span className="size-3 shrink-0 rounded-full" style={{ backgroundColor: categories[id].color }} />
              <span className="flex min-w-0 flex-wrap items-baseline gap-x-3 font-medium">
                {t(categories[id].label)}
                <span className="text-xs font-normal tabular-nums text-[#706A64]">{percent.format(total ? sizeBytes / total : 0)}</span>
              </span>
            </div>
            <span className="text-right tabular-nums">{fileSize(sizeBytes, locale)}</span>
            {clearable && <Button className="justify-self-end !px-3" variant="danger" disabled={loading}
              aria-label={`${t('清理')} ${t(categories[id].label)}`} onClick={() => setTarget(id)}>清理</Button>}
          </li>
        ))}
      </ul>
    </div> : loading && <p role="status" className={subtle + ' mt-4'}>{t('正在统计')}</p>}
    {target && <AdminDialog title="确认清理" confirm="清理" danger onClose={() => setTarget(null)}
      onApply={(signal) => clear(target, signal)} describeError={() => t('清理失败，请重试')}
      onDone={() => {
        setTarget(null);
        toast.success('清理完成');
        onCleared();
      }}>
      <p>{t('将删除「{category}」中的可清理文件，此操作无法撤销。', { category: t(categories[target].label) })}</p>
    </AdminDialog>}
  </section>;
}
