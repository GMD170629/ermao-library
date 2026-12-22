'use client';

import { ArrowDown, FolderPlus, Pencil } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { Button } from '@/components/ui/button';
import { useToast } from '@/components/ui/feedback';
import type { LibraryAdminEntry, LibraryAdminMovePath, LibraryAdminMovePreview } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { ManagementError } from '@/lib/management-api';
import { confirmMove, previewMove } from '../api/admin-import';
import { catalogHref } from '../model/admin-catalog';
import { moveInputError, moveProblem } from '../model/admin-import';
import { fileSize } from '../model/admin-overview';
import { subtle } from './admin-controls';
import { AdminDialog, fieldInput } from './admin-dialog';
import { metadata } from './catalog-controls';

export function MovePath({ path }: { path: LibraryAdminMovePath }) {
  const { t } = useI18n();
  return <div className="grid min-w-0 grid-cols-[auto_minmax(0,1fr)] items-start gap-x-2 text-sm leading-6">
    <span className="sr-only">{t('原路径')}</span>
    <ArrowDown size={15} className="mt-1.5 row-span-2 text-[#B84829]" aria-hidden="true" />
    <span className="col-start-2 break-all text-[#706A64]" data-i18n-skip>{path.source}</span>
    <span className="sr-only">{t('目标路径')}</span>
    <span className="col-start-2 break-all font-medium" data-i18n-skip>{path.destination}</span>
  </div>;
}

export function MoveDialog({ libraryId, libraryName, path, node, onClose }: {
  libraryId: string; libraryName: string; path: string; node: LibraryAdminEntry; onClose: () => void;
}) {
  const { t, formatDateTime, formatNumber, locale } = useI18n();
  const router = useRouter();
  const toast = useToast();
  const [plan, setPlan] = useState<LibraryAdminMovePreview>();
  const [directory, setDirectory] = useState(path);
  const [name, setName] = useState(node.name);
  const source = [path, node.name].filter(Boolean).join('/');
  const destination = [directory, name].filter(Boolean).join('/');
  const isFolder = node.physicalKind === 'DIRECTORY';

  const issue = moveInputError(source, directory, name, isFolder);
  if (!plan) return <AdminDialog key="edit" title="移动或重命名" confirm="预览移动" onClose={onClose}
    disabled={!!issue || destination === source}
    onApply={(signal) => previewMove(signal, { libraryId, nodeId: node.id, destination }, source)}
    describeError={(reason) => reason instanceof ManagementError ? moveProblem(reason.code) : '无法生成预览，请刷新目录后重试。'}
    onDone={setPlan}>
    <div className="rounded-xl bg-[#F3F0EC] px-3.5 py-3">
      <span className={metadata}>{t('原路径')}</span>
      <p className="mt-1 break-all font-medium" data-i18n-skip>{libraryName} / {source}</p>
    </div>
    <label className="block font-medium">
      {t('目标目录')}
      <input className={fieldInput} type="text" spellCheck={false} autoComplete="off" maxLength={4096}
        value={directory} placeholder={t('留空表示书库根目录')} onChange={(event) => setDirectory(event.target.value)} />
    </label>
    <p className={metadata + ' !mt-1.5'}>{t('以书库根目录为起点，使用 / 分隔层级。确认后会新建缺少的目录。')}</p>
    <label className="block font-medium">
      {t(isFolder ? '目录名称' : '文件名称')}
      <input className={fieldInput} data-initial-focus type="text" required spellCheck={false} autoComplete="off"
        maxLength={255} value={name} onChange={(event) => setName(event.target.value)} />
    </label>
    {issue && <p className="text-sm text-red-700" role="alert">{t(issue)}</p>}
    <p className={metadata}>{t('仅在当前书库内操作，不覆盖同名文件。预览不会移动文件。')}</p>
  </AdminDialog>;

  return <AdminDialog key={plan.planId} title="确认移动" confirm="确认并提交" onClose={onClose}
    onApply={(signal) => confirmMove(signal, { libraryId, planId: plan.planId })}
    describeError={(reason) => reason instanceof ManagementError ? moveProblem(reason.code) : '提交结果未确认，请先查看任务记录。'}
    onDone={(operationId) => {
      onClose();
      toast.success(t('已提交移动任务'));
      router.push(catalogHref('tasks', { view: 'moves', operationId, libraryId }));
    }}>
    <div className="flex flex-wrap items-center justify-between gap-x-3">
      <strong className="min-w-0 break-all" data-i18n-skip>{libraryName}</strong>
      <Button type="button" variant="ghost" icon={Pencil} className="!px-1" onClick={() => setPlan(undefined)}>修改路径</Button>
    </div>
    <div className="divide-y divide-[#EFEAE5] rounded-xl border border-[#E5E0DA] bg-white px-3">
      {plan.paths.map((item, index) => <div className="py-3" key={item.source}>
        {index > 0 && <span className={metadata}>{t('随同移动的关联文件')}</span>}
        <MovePath path={item} />
      </div>)}
    </div>
    {!!plan.directories.length && <div>
      <p className="mb-1 flex items-center gap-2 font-medium"><FolderPlus size={16} />{t('将新建目录')}</p>
      <ul className={metadata}>{plan.directories.map((item) => <li key={item} className="break-all" data-i18n-skip>{item}</li>)}</ul>
    </div>}
    <p className="font-medium">{t('涉及 {books} 本图书、{files} 个文件，共 {size}', {
      books: formatNumber(plan.books), files: formatNumber(plan.files), size: fileSize(plan.sizeBytes, locale)
    })}</p>
    <p className={subtle}>{t('确认后将移动磁盘上的原件，并保留图书信息、阅读进度和书架关联。')}</p>
    <p className={metadata}>{t('预览有效至 {time}', { time: formatDateTime(plan.expiresAtMs) })}</p>
  </AdminDialog>;
}
