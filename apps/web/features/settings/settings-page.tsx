'use client';

import { ChevronRight, Database, Download, RotateCcw, Save, Trash2, Upload } from 'lucide-react';
import { useEffect, useState } from 'react';
import { LibrarySourcesPanel } from './library-sources-panel';
import { Button } from '../../components/ui/button';
import { cn } from '../../components/ui/cn';
import { useI18n } from '../../i18n/provider';
import { PageTitle } from '../../components/ui/page-title';
import { useBackupArchives } from './use-backup-archives';
import { I18nText } from '@/i18n/provider';
import { useI18n as useAttributeI18n } from '@/i18n/provider';
function formatBytes(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

export function SettingsPage({ embedded = false, initialSection }: { embedded?: boolean; initialSection?: string }) {
  const { t: i18nAttribute } = useAttributeI18n();
  const { locale } = useI18n();
  const groups = ['书库', '备份与恢复'];
  const [active, setActive] = useState(initialSection ?? '书库');
  const {
    backups, message, error, backupBusy, backupUploadInput,
    createBackup, uploadBackup, downloadBackup, restoreBackup, deleteBackup
  } = useBackupArchives(active === '备份与恢复');
  useEffect(() => {
    if (active === '监控规则') setActive('书库');
  }, [active]);

  useEffect(() => {
    if (initialSection) setActive(initialSection);
  }, [initialSection]);

  return (
    <div className={embedded ? '' : 'space-y-6'}>
      {!embedded ? <PageTitle
        title={i18nAttribute("系统设置")}
        desc={i18nAttribute("配置监控导入、备份、智能整理和外部来源。")}
      /> : null}
      <div className={embedded ? 'block' : 'grid grid-cols-1 gap-6 lg:grid-cols-12'}>
        {!embedded ? <div className="rounded-[28px] border border-slate-200 bg-white p-4 shadow-sm lg:col-span-3">
          {groups.map((group) => (
            <button
              key={group}
              onClick={() => setActive(group)}
              className={cn('mb-1 flex w-full items-center justify-between rounded-2xl px-4 py-3 text-sm', active === group ? 'bg-[#fff0ea] text-[#d94724]' : 'text-slate-600 hover:bg-slate-50')}
            >
              <span>{group}</span>
              <ChevronRight size={16} />
            </button>
          ))}
        </div> : null}
        <div className={embedded ? 'min-w-0' : 'rounded-[28px] border border-slate-200 bg-white p-6 shadow-sm lg:col-span-9'}>
          {!embedded ? <h1 className="text-xl font-semibold">{active}</h1> : null}
          {active === '书库' ? (
            <div className="mt-6"><LibrarySourcesPanel /></div>
          ) : active === '备份与恢复' ? (
            <div className="mt-6 space-y-5">
              <div className="flex flex-col gap-4 rounded-3xl border border-slate-200 bg-slate-50 p-5 md:flex-row md:items-center md:justify-between">
                <div>
                  <div className="font-semibold"><I18nText>备份范围</I18nText></div>
                  <div className="mt-1 text-sm leading-6 text-slate-500"><I18nText>仅包含系统设置和数据库数据，包括读物元数据、标签、阅读进度、书库配置和封面缓存索引；不包含原始读物文件或封面图片文件。</I18nText></div>
                  <div className="mt-2 text-xs text-slate-500"><I18nText>当前支持手动备份；恢复备份会覆盖数据库中的相关记录。</I18nText></div>
                  <p className="mt-2 text-sm text-amber-800"><I18nText>备份仅在备份格式及数据库结构版本匹配时可恢复，不保证未来版本能够恢复此备份。请同时保存原始读物文件。</I18nText></p>
                </div>
                <div className="flex shrink-0 flex-wrap gap-2">
                  <Button icon={Save} disabled={!!backupBusy} onClick={() => void createBackup()} loading={backupBusy === 'create'} loadingText={i18nAttribute("创建中")}><I18nText>备份</I18nText></Button>
                  <input ref={backupUploadInput} type="file" accept=".zip" className="hidden" aria-label={i18nAttribute('上传备份')} onChange={(event) => {
                    const file = event.currentTarget.files?.[0];
                    event.currentTarget.value = '';
                    if (file) void uploadBackup(file);
                  }} />
                  <Button variant="secondary" icon={Upload} disabled={!!backupBusy} loading={backupBusy === 'upload'} loadingText={i18nAttribute('上传中')} onClick={() => backupUploadInput.current?.click()}><I18nText>上传备份</I18nText></Button>
                </div>
              </div>
              {message ? <div className="rounded-2xl bg-emerald-50 px-4 py-3 text-sm text-emerald-700">{message}</div> : null}
              {error ? <div role="alert" className="whitespace-pre-wrap break-words rounded-2xl bg-red-50 px-4 py-3 text-sm text-red-700">{error}</div> : null}
              <div className="space-y-3">
                {backups.map((backup) => (
                  <div key={backup.id} className="flex flex-col gap-4 rounded-3xl border border-slate-200 bg-white p-5 md:flex-row md:items-center">
                    <div className="flex h-10 w-10 items-center justify-center rounded-2xl bg-[#fff0ea] text-[#d94724]">
                      <Database size={18} />
                    </div>
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="font-semibold">{backup.filename}</span>
                        <span className="rounded-full bg-slate-100 px-2 py-1 text-xs text-slate-600">{backup.kind === 'automatic' ? i18nAttribute("自动") : backup.kind === 'manual' ? i18nAttribute("手动") : i18nAttribute("未知")}</span>
                      </div>
                      <div className="mt-1 text-sm text-slate-500">{new Date(backup.createdAt).toLocaleString(locale)} · {formatBytes(backup.sizeBytes)}</div>
                      <div className="mt-2 text-sm">
                        <span className={backup.compatibility.status === 'compatible' ? 'text-emerald-700' : 'text-amber-800'}>
                          {backup.compatibility.status === 'compatible' ? i18nAttribute('版本兼容') : backup.compatibility.status === 'incompatible' ? i18nAttribute('不兼容') : i18nAttribute('无法校验')}
                        </span>
                        {backup.compatibility.problem ? <p className="mt-1 break-words text-amber-800" data-i18n-skip>{locale === 'en-US' ? backup.compatibility.problem.messageEn : backup.compatibility.problem.message}</p>
                          : <p className="mt-1 text-xs text-slate-500"><I18nText>恢复前仍会校验备份数据完整性。</I18nText></p>}
                      </div>
                      {backup.counts ? (
                        <div className="mt-2 text-xs text-slate-500">
                          {backup.counts.books} <I18nText>本图书 · </I18nText>{backup.counts.readerProgressV5 ?? backup.counts.readerProgress ?? 0} <I18nText>条阅读进度 · </I18nText>{backup.counts.libraries} <I18nText>个书库</I18nText></div>
                      ) : null}
                    </div>
                    <div className="flex flex-wrap gap-2">
                      <Button variant="secondary" icon={Download} onClick={() => downloadBackup(backup)}><I18nText>下载</I18nText></Button>
                      <Button variant="secondary" icon={RotateCcw} disabled={!!backupBusy || backup.compatibility.status !== 'compatible'} onClick={() => restoreBackup(backup)} loading={backupBusy === `restore:${backup.id}`} loadingText={i18nAttribute("恢复中")}><I18nText>恢复</I18nText></Button>
                      <Button variant="danger" icon={Trash2} disabled={!!backupBusy} onClick={() => deleteBackup(backup)} loading={backupBusy === `delete:${backup.id}`} loadingText={i18nAttribute("删除中")}><I18nText>删除</I18nText></Button>
                    </div>
                  </div>
                ))}
                {backups.length === 0 ? <div className="rounded-3xl bg-slate-50 p-6 text-sm text-slate-500"><I18nText>尚未创建备份。</I18nText></div> : null}
              </div>
            </div>
          ) : (
            null
          )}
        </div>
      </div>
    </div>
  );
}
