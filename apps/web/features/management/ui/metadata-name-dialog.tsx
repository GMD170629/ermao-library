'use client';

import { useState } from 'react';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { saveNames } from '../api/admin-metadata';
import type { NameEdit, NameItem } from '../model/admin-metadata';
import { subtle } from './admin-controls';
import { metadata } from './catalog-controls';
import { checkStyle, fieldInput, AdminDialog } from './admin-dialog';

const removal = {
  AUTHOR: '从关联图书中移除此作者，保留其他作者。没有其他作者的图书将显示为未知作者。',
  SERIES: '移除系列归属，同时清空这些图书的系列序号。',
  TAG: '从关联图书中移除此标签，保留其他标签。',
  PUBLISHER: '清空所列资源的出版社，其他出版信息保持不变。'
};

function Impact({ item, single }: { item: NameItem; single?: boolean }) {
  const { t, formatNumber } = useI18n();
  return <span className={metadata}>
    {!single && (item.books === 1 ? t('关联 1 本图书') : t('关联 {count} 本图书', { count: formatNumber(item.books) }))}
    {item.kind === 'PUBLISHER' && <>{!single && ' · '}{item.resources === 1 ? t('1 个资源') : t('{count} 个资源', { count: formatNumber(item.resources) })}</>}
  </span>;
}

export function NameDialog({ edit, libraryId, onDone, onClose }: {
  edit: NameEdit; libraryId: string; onDone: () => void; onClose: () => void;
}) {
  const { t } = useI18n();
  const merging = edit.mode === 'merge';
  const removing = edit.mode === 'remove';
  const first = merging ? edit.items[0] : edit.item;
  const publisher = first.kind === 'PUBLISHER';
  const [target, setTarget] = useState(merging ? first.id : first.name);
  const title = merging ? '合并名称' : removing ? publisher ? '清空出版社' : '移除分类' : '重命名';
  const confirm = merging ? '确认合并' : removing ? publisher ? '确认清空' : '确认移除' : '保存更改';
  return <AdminDialog title={title} confirm={confirm} danger={removing} onClose={onClose} onDone={onDone}
    disabled={edit.mode === 'rename' && (!target.trim() || target.trim() === first.name)}
    onApply={(signal) => saveNames(signal, libraryId, edit, target)}>
    {merging ? <>
      <p className={subtle}>{t('选择要保留的名称，其他名称下的关联将全部转入。')}</p>
      <div className="max-h-[38dvh] space-y-2 overflow-y-auto" role="radiogroup" aria-label={t('保留名称')}>
        {edit.items.map((item) => <label key={item.id} className={cn(
          'flex cursor-pointer items-center gap-3 rounded-xl border p-3',
          target === item.id ? 'border-[#F58D76] bg-[#FFF2EC]' : 'border-[#E6E1DB] bg-white'
        )}>
          <input type="radio" className={cn(checkStyle, 'shrink-0')} name="target" value={item.id} checked={item.id === target}
            onChange={() => setTarget(item.id)} />
          <span className="min-w-0">
            <span className="block break-words font-medium" data-i18n-skip>{item.name}</span>
            <Impact item={item} />
          </span>
        </label>)}
      </div>
    </> : <>
      <div className="min-w-0 rounded-xl border border-[#E6E1DB] bg-white px-4 py-3">
        <p className="break-words font-medium" data-i18n-skip>{first.name}</p>
        {edit.title && <p className="mt-1 break-words" data-i18n-skip>{edit.title}</p>}
        <Impact item={first} single={Boolean(edit.resourceId)} />
      </div>
      {removing ? <p className={subtle}>{t(removal[first.kind])} {t('图书和原文件均会保留。')}</p>
        : <label className="block font-medium">{t('新名称')}
          <input className={fieldInput} data-initial-focus maxLength={publisher ? 1000 : 500} required value={target} onChange={(event) => setTarget(event.target.value)} />
        </label>}
    </>}
    {!removing && !publisher && <p className={subtle}>{t('原名称会保留为别名，可在此页搜索。')}</p>}
    {publisher && <p className={subtle}>{t('只修改书库中的出版社信息，后续扫描会保留手工修改。')}</p>}
  </AdminDialog>;
}
