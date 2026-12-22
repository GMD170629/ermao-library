'use client';

import { Archive, ArrowUpRight, CheckCircle2, Download, HardDrive, Plus, RefreshCw, RotateCcw, ShieldCheck, Trash2, Upload } from 'lucide-react';
import Link from 'next/link';
import { useState } from 'react';
import { Button } from '@/components/ui/button';
import { useI18n } from '@/i18n/provider';
import {
  backupErrorMessage, restoreArchive, restoreConfirmation, useBackupArchives, type BackupItem
} from '../../settings/public';
import { catalogHref } from '../model/admin-catalog';
import { fileSize } from '../model/admin-overview';
import { actionLink, Empty, Metric, panel, subtle } from './admin-controls';
import { AdminDialog, checkStyle, fieldInput } from './admin-dialog';
import { metadata } from './catalog-controls';

export type Archives = ReturnType<typeof useBackupArchives>;

export function ArchiveTools({ archives, onCreated, onUploaded, mode }: {
  archives: Archives; onCreated?: (backup: BackupItem) => void; onUploaded?: (backup: BackupItem) => void;
  mode?: 'export' | 'import';
}) {
  const { t } = useI18n();
  const { backupUploadInput, backupBusy, loading, loadBackups, uploadBackup, createBackup } = archives;
  const busy = loading || Boolean(backupBusy);
  return <div className="flex flex-wrap items-center gap-2">
    {mode !== 'import' && <Button icon={Plus} loading={backupBusy === 'create'} disabled={busy}
      onClick={() => void createBackup(onCreated)}>{mode === 'export' ? '创建迁移包' : '创建备份'}</Button>}
    {mode !== 'export' && <>
      <input ref={backupUploadInput} type="file" accept=".zip,application/zip" className="hidden" aria-label={t('上传备份')} onChange={(event) => {
        const file = event.currentTarget.files?.[0];
        event.currentTarget.value = '';
        if (file) void uploadBackup(file, onUploaded);
      }} />
      <Button variant={mode ? 'primary' : 'secondary'} icon={Upload} loading={backupBusy === 'upload'}
        disabled={busy} onClick={() => backupUploadInput.current?.click()}>{mode === 'import' ? '上传迁移包' : '上传备份'}</Button>
    </>}
    <Button variant="secondary" icon={RefreshCw} loading={loading} disabled={busy} className="w-11 !px-0"
      title={t('刷新')} aria-label={t('刷新')} onClick={() => void loadBackups()} />
  </div>;
}

export function ArchiveNotice({ archives }: { archives: Archives }) {
  const { error, message } = archives;
  return error ? <div role="alert" data-i18n-skip className="break-words rounded-xl bg-red-50 p-3 text-sm text-red-700">{error}</div> :
    message ? <p role="status" className="break-words rounded-xl bg-[#EBF5EF] px-4 py-3 text-sm text-[#376853]" data-i18n-skip>{message}</p> : null;
}

export function BackupDetails({ backup }: { backup: BackupItem }) {
  const { t, locale, formatDateTime, formatNumber } = useI18n();
  const { compatibility: check, counts } = backup;
  const compatible = check.status === 'compatible';
  return <div className="min-w-0">
    <div className="flex flex-wrap items-center gap-2">
      <h3 className="min-w-0 break-all text-[15px] font-semibold" data-i18n-skip>{backup.filename}</h3>
      <span className={'rounded-md px-2 py-0.5 text-xs ' + (compatible ? 'bg-[#EBF5EF] text-[#376853]' : 'bg-amber-50 text-amber-800')}>
        {t(compatible ? '版本兼容' : check.status === 'incompatible' ? '版本不兼容' : '无法读取')}
      </span>
    </div>
    <div className={metadata + ' mt-1 flex flex-wrap gap-x-2'}>
      <time dateTime={backup.createdAt}>{formatDateTime(backup.createdAt, { dateStyle: 'medium', timeStyle: 'short' })}</time>
      <span>{fileSize(backup.sizeBytes, locale)}</span>
      {counts && counts.books != null && <span>{t('{count} 本图书', { count: formatNumber(counts.books) })}</span>}
      {counts && counts.libraries != null && <span>{t('{count} 个书库', { count: formatNumber(counts.libraries) })}</span>}
    </div>
    {check.problem && <p className="mt-2 break-words text-sm text-amber-800" data-i18n-skip>{locale === 'en-US' ? check.problem.messageEn : check.problem.message}</p>}
  </div>;
}

export function RestoreDialog({ backup, onClose, migration = false, unreadable = 0 }: {
  backup: BackupItem; onClose: () => void; migration?: boolean; unreadable?: number;
}) {
  const { t, locale, formatNumber } = useI18n();
  const [input, setInput] = useState('');
  const [saveCurrent, setSaveCurrent] = useState(true);
  return <AdminDialog title={migration ? '确认迁移' : '恢复备份'} confirm={migration ? '覆盖并迁移' : '确认恢复'} danger
    disabled={input !== restoreConfirmation || backup.compatibility.status !== 'compatible'}
    onApply={(signal) => restoreArchive(backup, input, signal, saveCurrent)}
    describeError={(reason) => backupErrorMessage(reason, locale)}
    onClose={onClose} onDone={() => window.location.reload()}>
    <BackupDetails backup={backup} />
    <p className="rounded-xl bg-red-50 p-3 leading-6 text-red-800">
      {t('将覆盖所有书库、用户账号、系统设置和阅读数据。原文件不会被替换。完成后页面会刷新，可能需要重新登录。')}
    </p>
    {unreadable > 0 && <p className="text-amber-800">{t('仍有 {count} 个目录不可读。挂载原文件前，相关图书将无法打开。', { count: formatNumber(unreadable) })}</p>}
    <label className="flex items-center gap-2 leading-6">
      <input type="checkbox" className={checkStyle} checked={saveCurrent} onChange={(event) => setSaveCurrent(event.target.checked)} />
      {t('先备份当前数据，备份失败时停止操作')}
    </label>
    <label className="block font-medium">
      {t('输入 RESTORE 确认覆盖')}
      <input autoComplete="off" autoCapitalize="characters" className={fieldInput} data-initial-focus type="text"
        value={input} onChange={(event) => setInput(event.target.value)} />
    </label>
  </AdminDialog>;
}

export function BackupsPanel() {
  const { t, locale, formatNumber } = useI18n();
  const archives = useBackupArchives();
  const { backups, loading, backupBusy } = archives;
  const [restore, setRestore] = useState<BackupItem | null>(null);
  const busy = loading || Boolean(backupBusy);
  const compatible = backups.filter(({ compatibility }) => compatibility.status === 'compatible').length;
  return <>
    <div className="flex flex-wrap items-center justify-between gap-3">
      <h2 className="text-lg font-semibold">{t('备份文件')}</h2>
      <ArchiveTools archives={archives} />
    </div>
    <ArchiveNotice archives={archives} />
    <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
      <Metric label="备份数量" value={loading ? '—' : formatNumber(backups.length)} icon={<Archive size={17} />} />
      <Metric label="版本兼容" value={loading ? '—' : formatNumber(compatible)} icon={<CheckCircle2 size={17} />} />
      <div className="max-sm:col-span-full [&>*]:h-full"><Metric label="备份占用" icon={<HardDrive size={17} />}
        value={loading ? '—' : fileSize(backups.reduce((sum, backup) => sum + backup.sizeBytes, 0), locale)} /></div>
    </div>
    <div className="flex items-start gap-2.5 rounded-2xl bg-[#F4F0E9] px-4 py-3.5">
      <ShieldCheck size={18} className="mt-0.5 shrink-0 text-[#8D6442]" />
      <div className={subtle}>
        <p>{t('备份包含用户账号、系统设置、书库配置、元数据和阅读数据，请妥善保管。不含原始图书和封面图片文件。')}</p>
        <p>{t('备份仅在备份格式及数据库结构版本匹配时可恢复，不保证未来版本能够恢复此备份。请同时保存原始读物文件。')}</p>
        <Link href={catalogHref('migration')} className={actionLink + ' mt-1'}>{t('跨实例迁移与预检')}<ArrowUpRight size={15} /></Link>
      </div>
    </div>
    <section className={panel} aria-busy={loading}>
      {backups.length ? <ul className="divide-y divide-[#F0ECE7]">
        {backups.map((backup) => <li key={backup.id} className="flex flex-wrap items-center justify-between gap-3 p-4 sm:p-5">
          <div className="min-w-0 flex-[1_1_18rem]">
            <BackupDetails backup={backup} />
            {backup.compatibility.status === 'compatible' && <Link className={actionLink + ' mt-2'}
              href={catalogHref('migration', { mode: 'import', archive: backup.id })}>{t('迁移预检')}<ArrowUpRight size={14} /></Link>}
          </div>
          <div className="flex flex-wrap gap-2 [&>button]:px-3">
            <Button icon={Download} variant="secondary" disabled={busy} onClick={() => archives.downloadBackup(backup)}>下载</Button>
            <Button icon={RotateCcw} variant="secondary" disabled={busy || backup.compatibility.status !== 'compatible'}
              onClick={() => setRestore(backup)}>恢复</Button>
            <Button icon={Trash2} variant="danger" disabled={busy} loading={backupBusy === 'delete:' + backup.id}
              onClick={() => void archives.deleteBackup(backup)}>删除</Button>
          </div>
        </li>)}
      </ul> : loading ? <p role="status" className={subtle + ' py-9 text-center'}>{t('正在加载')}</p> :
        !archives.error && <Empty label="尚未创建备份。" />}
    </section>
    {restore && <RestoreDialog backup={restore} onClose={() => setRestore(null)} />}
  </>;
}
