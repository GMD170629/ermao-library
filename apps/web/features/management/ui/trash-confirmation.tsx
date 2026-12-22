'use client';

import { ArchiveRestore, Trash2 } from 'lucide-react';
import { useState } from 'react';
import { useToast } from '@/components/ui/feedback';
import { useI18n } from '@/i18n/provider';
import { ManagementError } from '@/lib/management-api';
import { changeTrash } from '../api/admin-maintenance';
import { AdminDialog } from './admin-dialog';
import { subtle } from './admin-controls';
import type { BookSelection } from './use-book-selection';

type Target = { id: string; title: string | null; libraryName: string; author?: string | null; path?: string };

export function TrashConfirmation({ books, restore = false, close, done }: {
  books: Target[]; restore?: boolean; close: () => void; done: () => void;
}) {
  const { t, formatNumber } = useI18n();
  const toast = useToast();
  const title = restore ? '恢复图书' : '移入回收站';
  return <AdminDialog title={title} danger={!restore} confirm={restore ? '确认恢复' : '确认移入'}
    disabled={!books.length} onClose={close}
    onApply={(signal) => changeTrash({ action: restore ? 'restore' : 'trash', bookIds: books.map(({ id }) => id) }, signal)}
    describeError={(error) => error instanceof ManagementError && error.code === 'TRASH_SELECTION_CHANGED'
      ? t('所选图书已变化或不可用，请刷新后重试') : t('操作结果未确认，请刷新后核对')}
    onDone={() => {
      toast.success(restore ? '已恢复所选图书' : '已移入回收站');
      done();
    }}>
    <p className={subtle}>{restore
      ? t('恢复后，图书会重新出现在原书库中。')
      : t('图书会从书库列表中隐藏，原文件、元数据和阅读记录都会保留。可在「图书与文件」的回收站中恢复。')}</p>
    <div className="rounded-xl border border-[#EAE5DF] bg-white p-3">
      <div className="mb-2 flex items-center gap-1.5 font-semibold">
        {restore ? <ArchiveRestore size={16} /> : <Trash2 size={16} />}
        {t('已选 {value0} 本', { value0: formatNumber(books.length) })}
      </div>
      <ul className="max-h-44 space-y-1 overflow-y-auto text-sm" data-i18n-skip>
        {books.map((book) => <li key={book.id} className="break-words [overflow-wrap:anywhere]">{book.title || t('未命名图书')}
          <span className="ml-2 text-xs text-[#706A64]">{[book.author, book.libraryName].filter(Boolean).join(' · ')}</span>
          {book.path && <span className="block break-all pb-1 text-xs text-[#706A64]">{book.path}</span>}
        </li>)}
      </ul>
    </div>
  </AdminDialog>;
}

export function TrashSelected({ selection, onApplied, className }: {
  selection: BookSelection; onApplied: () => void; className: string;
}) {
  const { t } = useI18n();
  const [targets, setTargets] = useState<Target[] | null>(null);
  return <>
    <button type="button" disabled={!selection.selected.size} className={className}
      onClick={() => setTargets(Array.from(selection.selected.values()))}>
      <Trash2 size={15} aria-hidden="true" />{t('移入回收站')}
    </button>
    {targets && <TrashConfirmation books={targets} close={() => setTargets(null)}
      done={() => { setTargets(null); selection.clear(); onApplied(); }} />}
  </>;
}
