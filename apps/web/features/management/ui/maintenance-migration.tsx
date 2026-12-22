'use client';

import { AlertTriangle, ArrowRight, ArrowUpRight, CheckCircle2, Download, FolderCheck, PackageCheck, Server } from 'lucide-react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import { Button } from '@/components/ui/button';
import { Select } from '@/components/ui/select';
import type { LibraryAdminMigrationPreview } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { backupErrorMessage, previewBackup, useBackupArchives, type BackupItem } from '../../settings/public';
import { catalogHref } from '../model/admin-catalog';
import { actionLink, panel, subtle } from './admin-controls';
import { Segments } from './analytics-controls';
import { metadata } from './catalog-controls';
import { ArchiveNotice, ArchiveTools, BackupDetails, RestoreDialog } from './maintenance-backups';

const directions = [
  { value: 'export', label: '从本机导出' }, { value: 'import', label: '迁入本机' }
] as const;
const inventory = [
  ['libraries', '书库'], ['books', '图书'], ['resources', '资源'], ['users', '用户'], ['shelves', '书架']
] as const;

function Comparison({ report }: { report: LibraryAdminMigrationPreview }) {
  const { t, formatNumber } = useI18n();
  return <div className="grid items-start gap-4 lg:grid-cols-[minmax(0,0.9fr)_minmax(0,1.1fr)]">
    <section className={panel + ' p-4 sm:p-5'}>
      <h3 className="flex items-center gap-2 font-semibold"><Server size={17} />{t('数据对比')}</h3>
      <table className="mt-3 w-full text-right text-sm tabular-nums">
        <thead className={metadata}>
          <tr><th className="py-2 text-left font-medium">{t('内容')}</th><th className="font-medium">{t('本机当前')}</th>
            <th className="font-medium">{t('迁移包')}</th></tr>
        </thead>
        <tbody className="divide-y divide-[#F1EDE7]">
          {inventory.map(([key, label]) => <tr key={key}>
            <th className="py-2 text-left font-medium">{t(label)}</th>
            <td>{formatNumber(report.current[key])}</td>
            <td className="font-semibold">{formatNumber(report.incoming[key])}</td>
          </tr>)}
        </tbody>
      </table>
      <p className={metadata + ' mt-2'}>{t('按完整数据库计数，包含回收站中的图书。迁入后以迁移包为准。')}</p>
    </section>
    <section className={panel + ' p-4 sm:p-5'}>
      <h3 className="flex items-center gap-2 font-semibold"><FolderCheck size={18} />{t('目录核对')}</h3>
      <p className={metadata + ' mt-2'}>{t('检查本机能否打开这些目录，不逐一校验书籍文件。')}</p>
      {!report.roots.length ? <p className={subtle + ' mt-4'}>{t('迁移包没有书库目录')}</p> :
        <ul className="mt-2 divide-y divide-[#F1EDE7]">
          {report.roots.map((root) => <li key={root.rootPath} className="py-3">
            <div className="flex flex-wrap items-center gap-2 text-sm">
              <span className="min-w-0 break-words font-semibold" data-i18n-skip>{root.name}</span>
              <span className={metadata}>{t('{count} 本图书', { count: formatNumber(root.books) })}</span>
              <span className={'ml-auto inline-flex items-center gap-1 text-xs ' + (root.readable ? 'text-[#376853]' : 'text-amber-800')}>
                {root.readable ? <CheckCircle2 size={14} /> : <AlertTriangle size={14} />}
                {t(root.readable ? '可读取' : '目录不可读')}
              </span>
            </div>
            <div className={metadata + ' mt-1 break-all'} data-i18n-skip>{root.rootPath}</div>
          </li>)}
        </ul>}
    </section>
  </div>;
}

function MigrationCheck({ archive }: { archive: BackupItem }) {
  const { t, locale, formatNumber } = useI18n();
  const [preview, setPreview] = useState<LibraryAdminMigrationPreview | null>(null);
  const [restore, setRestore] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => request.current?.abort(), []);
  const unreadable = preview?.roots.filter((root) => !root.readable).length ?? 0;

  async function check() {
    if (request.current || archive.compatibility.status !== 'compatible') return;
    const controller = new AbortController();
    request.current = controller;
    setBusy(true);
    setError('');
    setPreview(null);
    try {
      const result = await previewBackup(archive.id, controller.signal);
      if (!controller.signal.aborted) setPreview(result);
    } catch (reason) {
      if (!controller.signal.aborted) setError(backupErrorMessage(reason, locale));
    } finally {
      if (!controller.signal.aborted) setBusy(false);
      if (request.current === controller) request.current = null;
    }
  }

  return <>
    <section className={panel + ' flex flex-wrap items-center justify-between gap-4 p-4 sm:p-5'}>
      <div className="min-w-0 flex-[1_1_16rem]">
        <h3 className="font-semibold">{t('恢复前预检')}</h3>
        <p className={subtle + ' mt-1'}>{t('在临时数据库中试恢复，核对数据关系和书库目录。预检不会改动本机书库。')}</p>
      </div>
      <Button icon={PackageCheck} disabled={archive.compatibility.status !== 'compatible'} loading={busy}
        loadingText={t('正在预检')} onClick={() => void check()}>{preview ? '重新预检' : '开始预检'}</Button>
    </section>
    {error && <p role="alert" className="break-words rounded-xl bg-red-50 p-4 text-sm text-red-700" data-i18n-skip>{error}</p>}
    {preview && <>
      <div role="status" className={'flex gap-2 rounded-xl p-3 text-sm leading-6 ' +
        (unreadable ? 'bg-amber-50 text-amber-900' : 'bg-[#EBF5EF] text-[#376853]')}>
        {unreadable ? <AlertTriangle className="mt-1 shrink-0" size={16} /> : <CheckCircle2 className="mt-1 shrink-0" size={16} />}
        {unreadable ? t('试恢复成功，仍有 {count} 个目录不可读。建议先按原路径挂载书籍文件，再重新预检。', { count: formatNumber(unreadable) })
          : t('试恢复成功，书库目录检查通过。')}
      </div>
      <Comparison report={preview} />
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className={subtle}>{t('迁入会覆盖本机的全部书库记录、账号、系统设置和阅读数据。完成后请检查书库来源并扫描。')}</p>
        <Button icon={ArrowRight} onClick={() => setRestore(true)}>继续迁移</Button>
      </div>
      {restore && <RestoreDialog backup={archive} migration unreadable={unreadable} onClose={() => setRestore(false)} />}
    </>}
  </>;
}

export function MigrationPanel({ mode }: { mode: 'import' | 'export' }) {
  const { t } = useI18n();
  const router = useRouter();
  const params = useSearchParams();
  const selected = params.get('archive') ?? '';
  const archives = useBackupArchives();
  const { backups, loading, backupBusy } = archives;
  const current = backups.find((item) => item.id === selected);
  const exporting = mode === 'export';

  function select(id: string) {
    router.replace(catalogHref('migration', { mode, archive: id }), { scroll: false });
  }
  return <>
    <div className="flex flex-wrap items-center justify-between gap-3">
      <Segments label="迁移方向" options={directions} value={mode} onChange={(value) => {
        router.push(catalogHref('migration', { mode: value }), { scroll: false });
      }} />
      <Link className={actionLink} href={catalogHref('backups')}>{t('管理备份文件')}<ArrowUpRight size={15} /></Link>
    </div>
    <section className={panel + ' space-y-4 p-4 sm:p-6'}>
      <div>
        <h2 className="text-lg font-semibold">{t(exporting ? '导出当前实例' : '选择迁移包')}</h2>
        <p className={subtle + ' mt-1'}>{exporting
          ? t('创建并下载包含全部书库、账号、系统设置和阅读数据的 ZIP 备份。请妥善保管，建议两端使用相同版本。')
          : t('上传由二毛图书导出的 ZIP 备份，或选择本机已有的备份。上传和预检不会覆盖数据。原始图书和封面文件需另行迁移。')}</p>
      </div>
      <div className="flex min-w-0 flex-wrap items-center gap-3">
        <ArchiveTools archives={archives} mode={mode} onCreated={(item) => select(item.id)} onUploaded={(item) => select(item.id)} />
        <Select className="min-w-0 flex-[1_1_15rem]" ariaLabel={t('已有备份')} value={current?.id ?? ''} disabled={!backups.length || loading || Boolean(backupBusy)}
          options={[{ value: '', label: loading ? '正在加载' : backups.length ? '选择已有备份' : '暂无备份文件' },
            ...backups.map((backup) => ({ value: backup.id, label: backup.filename, translate: false }))]} onChange={select} />
      </div>
      <ArchiveNotice archives={archives} />
      {!loading && !current && selected && !archives.error && <p className="text-sm text-amber-800">{t('找不到所选备份，请重新选择。')}</p>}
      {current && !loading && <div className="flex flex-wrap items-center justify-between gap-3 border-t border-[#EEEAE4] pt-4">
        <BackupDetails backup={current} />
        {exporting && <Button icon={Download} disabled={Boolean(backupBusy)} onClick={() => archives.downloadBackup(current)}>下载迁移包</Button>}
      </div>}
    </section>
    {exporting ? <section className={panel + ' p-4 sm:p-6'}>
      <h2 className="text-lg font-semibold">{t('在目标实例上完成迁移')}</h2>
      <ol className="mt-4 space-y-4">
        {['另行复制原始图书和封面图片文件。原书目录需要在目标实例中按相同路径挂载。',
          '在目标实例的“迁入本机”中上传 ZIP 备份，运行预检并核对账号、图书数量和目录。',
          '确认覆盖范围后执行迁移。重新登录，检查书库来源和阅读进度。'].map((step, index) =>
          <li className="flex gap-3 text-sm leading-6 text-[#625D57]" key={step}>
            <span className="flex size-6 shrink-0 items-center justify-center rounded-full bg-[#FBECE5] font-medium text-[#A43D25]">{index + 1}</span>
            {t(step)}
          </li>)}
      </ol>
    </section> : current && !loading && !backupBusy ?
      <MigrationCheck key={current.id} archive={current} /> :
      <p className={subtle}>{t('选择迁移包后，可以先试恢复和核对目录。')}</p>}
  </>;
}
