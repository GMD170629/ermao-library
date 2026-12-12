'use client';

import { ArrowDown, ArrowUp, ChevronDown, ChevronRight, Database, Download, FolderOpen, RotateCcw, Save, Settings2, SlidersHorizontal, Trash2, Upload } from 'lucide-react';
import { FormEvent, type ReactNode, useCallback, useEffect, useRef, useState } from 'react';
import { Button } from '../../components/ui/button';
import { cn } from '../../components/ui/cn';
import { useConfirm, useToast } from '../../components/ui/feedback';
import { useI18n } from '../../i18n/provider';
import { PageTitle } from '../../components/ui/page-title';
import { Select } from '../../components/ui/select';
import { FilenameTemplateField } from './filename-template-field';
import * as backupsApi from './api/backups-client';
import type { BackupItem } from './api/backups-client';
import { I18nText } from '@/i18n/provider';
import { useI18n as useAttributeI18n } from '@/i18n/provider';
import {
  ORGANIZATION_MODES,
  organizationModeDescription,
  organizationModeLabel,
  type OrganizationMode
} from './model/organization-mode';
import { deleteLibrary, reorderLibraries } from './api/libraries-client';
import { scanLibrary } from '../import-tasks/public';
import { DirectoryPathPicker as SharedDirectoryPathPicker } from './ui/directory-path-picker';

type Library = {
  allowEmptyLibraryCleanup: boolean;
  id: string;
  name: string;
  rootPath: string;
  enabled: boolean;
  filenameTemplate?: string | null;
  ignorePatterns?: string | null;
  ignoreHidden: boolean;
  minFileSizeBytes: number;
  organizationMode: OrganizationMode;
  description?: string | null;
};

type LibrariesPayload = {
  libraries: Library[];
  lastUploadTargetPath?: string | null;
  lastDownloadTargetPath?: string | null;
};

function formatBytes(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

function notifyLibrarySourcesChanged() {
  window.dispatchEvent(new Event('shuku:libraries-changed'));
}

export function SettingsPage({ embedded = false, initialSection }: { embedded?: boolean; initialSection?: string }) {
  const { t: i18nAttribute } = useAttributeI18n();
  const { locale } = useI18n();
  const groups = ['书库', '备份与恢复'];
  const [active, setActive] = useState(initialSection ?? '书库');
  const [folders, setFolders] = useState<Library[]>([]);
  const [backups, setBackups] = useState<BackupItem[]>([]);
  const [name, setName] = useState('我的书库');
  const [rootPath, setRootPath] = useState('');
  const [filenameTemplate, setFilenameTemplate] = useState('');
  const [ignorePatterns, setIgnorePatterns] = useState('');
  const [ignoreHidden, setIgnoreHidden] = useState(true);
  const [allowEmptyLibraryCleanup, setAllowEmptyLibraryCleanup] = useState(false);
  const [scanningIds, setScanningIds] = useState<Set<string>>(new Set());
  const scanRequests = useRef(new Map<string, AbortController>());
  useEffect(() => {
    const requests = scanRequests.current;
    return () => { for (const controller of requests.values()) controller.abort(); requests.clear(); };
  }, []);
  const [minFileSizeKb, setMinFileSizeKb] = useState('10');
  const [organizationMode, setOrganizationMode] = useState<OrganizationMode>('FLAT');
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [backupBusy, setBackupBusy] = useState('');
  const backupUploadInput = useRef<HTMLInputElement>(null);
  const backupListRequest = useRef<AbortController | null>(null);
  const backupActionRequest = useRef<AbortController | null>(null);
  useEffect(() => () => {
    backupListRequest.current?.abort();
    backupActionRequest.current?.abort();
  }, []);
  const [pathBusy, setPathBusy] = useState('');
  const [ruleBusy, setRuleBusy] = useState('');
  const [showCreateFolder, setShowCreateFolder] = useState(false);
  const [showCreateRules, setShowCreateRules] = useState(true);
  const [expandedRules, setExpandedRules] = useState<Record<string, boolean>>({});
  const confirm = useConfirm();
  const toast = useToast();

  const loadPaths = useCallback(async () => {
    const response = await fetch('/api/libraries');
    const payload = (await response.json()) as { ok: boolean; data?: LibrariesPayload; error?: { message: string } };
    if (payload.ok) {
      setFolders(payload.data?.libraries ?? []);
    } else {
      setError(payload.error?.message ?? '读取书库失败');
    }
  }, []);

  const loadBackups = useCallback(async () => {
    backupListRequest.current?.abort();
    const controller = new AbortController();
    backupListRequest.current = controller;
    try {
      const backups = await backupsApi.loadBackups(controller.signal);
      if (!controller.signal.aborted) setBackups(backups);
    } catch (error) {
      if (!controller.signal.aborted) setError(backupsApi.backupErrorMessage(error, locale));
    }
  }, [locale]);

  useEffect(() => {
    if (active === '监控规则') setActive('书库');
  }, [active]);

  useEffect(() => {
    if (initialSection) setActive(initialSection);
  }, [initialSection]);

  useEffect(() => {
    if (active === '监控规则') return;
    setError('');
    if (active === '书库') {
      void loadPaths();
    } else if (active === '备份与恢复') {
      void loadBackups();
    }
  }, [active, loadBackups, loadPaths]);

  async function savePath(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError('');
    setMessage('');
    setPathBusy('create');
    const response = await fetch('/api/libraries', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name, rootPath, organizationMode, enabled: true, filenameTemplate: filenameTemplate || null, ignorePatterns, ignoreHidden, allowEmptyLibraryCleanup, minFileSizeBytes: Math.max(0, Math.round(Number(minFileSizeKb || 0) * 1024)) })
    });
    const payload = (await response.json()) as { ok: boolean; error?: { message: string } };
    if (!payload.ok) {
      const nextError = payload.error?.message ?? '保存失败';
      setError(nextError);
      toast.error('保存失败', nextError);
      setPathBusy('');
      return;
    }
    setMessage('书库已保存');
    toast.success('书库已保存');
    await loadPaths();
    notifyLibrarySourcesChanged();
    setFilenameTemplate('');
    setShowCreateFolder(false);
    setPathBusy('');
  }

  function toggleCreateFolderForm() {
    const nextVisible = !showCreateFolder;
    setShowCreateFolder(nextVisible);
    if (nextVisible) setShowCreateRules(true);
  }

  async function requestScan(path: Library) {
    if (scanRequests.current.has(path.id)) return;
    const controller = new AbortController();
    scanRequests.current.set(path.id, controller);
    setScanningIds((current) => new Set(current).add(path.id));
    try {
      await scanLibrary(path.id, controller.signal);
      if (!controller.signal.aborted) toast.success(i18nAttribute('已加入扫描队列'));
    } catch {
      if (!controller.signal.aborted) toast.error(i18nAttribute('扫描入队失败'));
    } finally {
      scanRequests.current.delete(path.id);
      if (!controller.signal.aborted) setScanningIds((current) => { const next = new Set(current); next.delete(path.id); return next; });
    }
  }

  async function togglePath(path: Library) {
    setPathBusy(`toggle:${path.id}`);
    await fetch(`/api/libraries/${path.id}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ enabled: !path.enabled })
    });
    await loadPaths();
    notifyLibrarySourcesChanged();
    toast.success(path.enabled ? '书库已停用' : '书库已启用');
    setPathBusy('');
  }

  async function deletePath(path: Library) {
    const confirmed = await confirm({
      title: '删除书库',
      description: `删除书库“${path.name}”？不会删除原始读物文件。`,
      confirmLabel: '删除',
      tone: 'danger'
    });
    if (!confirmed) return;
    setPathBusy(`delete:${path.id}`);
    try {
      await deleteLibrary(path.id);
      await loadPaths();
      notifyLibrarySourcesChanged();
      toast.success('书库已删除');
    } catch (reason: unknown) {
      const message = reason instanceof Error ? reason.message : '删除书库失败';
      setError(message);
      toast.error(message);
    } finally {
      setPathBusy('');
    }
  }

  async function moveLibrary(index: number, direction: -1 | 1) {
    const target = index + direction;
    if (target < 0 || target >= folders.length) return;
    const previous = folders;
    const next = [...folders];
    [next[index], next[target]] = [next[target], next[index]];
    setFolders(next);
    setPathBusy(`order:${next[target].id}`);
    try {
      await reorderLibraries(next.map((item) => item.id));
      await loadPaths();
      notifyLibrarySourcesChanged();
      toast.success('书库顺序已更新');
    } catch (reason: unknown) {
      setFolders(previous);
      const message = reason instanceof Error ? reason.message : '保存书库顺序失败';
      setError(message);
      toast.error('保存书库顺序失败', message);
    } finally {
      setPathBusy('');
    }
  }

  async function saveFolderSettings(path: Library, updates: Pick<Library, 'name' | 'rootPath' | 'filenameTemplate' | 'ignorePatterns' | 'ignoreHidden' | 'allowEmptyLibraryCleanup' | 'minFileSizeBytes' | 'organizationMode'>) {
    setError('');
    setMessage('');
    setRuleBusy(path.id);
    const response = await fetch(`/api/libraries/${path.id}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(updates)
    });
    const payload = (await response.json()) as { ok: boolean; error?: { message: string } };
    if (!payload.ok) {
      const nextError = payload.error?.message ?? '保存书库设置失败';
      setError(nextError);
      toast.error('保存书库设置失败', nextError);
      setRuleBusy('');
      return;
    }
    setMessage('书库设置已保存');
    toast.success('书库设置已保存');
    await loadPaths();
    notifyLibrarySourcesChanged();
    setRuleBusy('');
  }

  async function runBackupAction(key: string, operation: (signal: AbortSignal) => Promise<string>) {
    if (backupActionRequest.current) return;
    const controller = new AbortController();
    backupActionRequest.current = controller;
    setError('');
    setMessage('');
    setBackupBusy(key);
    try {
      const result = await operation(controller.signal);
      if (controller.signal.aborted) return;
      setMessage(result);
      toast.success(result);
      if (!key.startsWith('restore:')) await loadBackups();
    } catch (error) {
      if (!controller.signal.aborted) {
        const reason = backupsApi.backupErrorMessage(error, locale);
        setError(reason);
        toast.error(i18nAttribute('备份操作未完成'), reason);
      }
    } finally {
      if (!controller.signal.aborted) setBackupBusy('');
      if (backupActionRequest.current === controller) backupActionRequest.current = null;
    }
  }

  async function createBackup() {
    await runBackupAction('create', async (signal) => {
      await backupsApi.createBackup(signal);
      return i18nAttribute('备份已创建');
    });
  }

  async function uploadBackup(file: File) {
    await runBackupAction('upload', async (signal) => {
      const backup = await backupsApi.uploadBackup(file, signal);
      return i18nAttribute('备份已上传：{filename}', { filename: backup.filename });
    });
  }

  function downloadBackup(backup: BackupItem) {
    window.location.href = backupsApi.backupDownloadUrl(backup.id);
  }

  async function restoreBackup(backup: BackupItem) {
    if (backup.compatibility.status !== 'compatible' || backupActionRequest.current) return;
    const first = await confirm({
      title: '恢复备份',
      description: '恢复备份会覆盖当前读物元数据、标签、阅读进度和书库配置，但不会删除原始读物文件。是否继续？',
      confirmLabel: '继续恢复',
      tone: 'danger'
    });
    if (!first) return;
    const confirmText = window.prompt(i18nAttribute('二次确认：请输入 RESTORE 恢复备份 {value0}', { value0: backup.filename }));
    if (confirmText !== 'RESTORE') {
      setError('恢复已取消：确认文本不匹配');
      toast.info('恢复已取消', '确认文本不匹配');
      return;
    }
    await runBackupAction(`restore:${backup.id}`, async (signal) => {
      await backupsApi.restoreBackup(backup.id, signal);
      return i18nAttribute('备份已恢复，原始读物文件未被删除');
    });
  }

  async function deleteBackup(backup: BackupItem) {
    const confirmed = await confirm({
      title: '删除备份',
      description: `删除备份 ${backup.filename}？`,
      confirmLabel: '删除',
      tone: 'danger'
    });
    if (!confirmed) return;
    await runBackupAction(`delete:${backup.id}`, async (signal) => {
      await backupsApi.deleteBackup(backup.id, signal);
      return i18nAttribute('备份已删除');
    });
  }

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
            <div className="mt-6 space-y-5">
              {!showCreateFolder ? <div className="flex justify-end">
                <Button type="button" variant="secondary" icon={FolderOpen} onClick={toggleCreateFolderForm}>
                  {i18nAttribute("新增书库")}
                </Button>
              </div> : null}
              {showCreateFolder ? <form onSubmit={savePath} className={libraryFormClassName}>
                <div className="flex items-center justify-between gap-4 md:col-span-2">
                  <h2 className="text-xl font-semibold text-slate-900"><I18nText>新增书库</I18nText></h2>
                  <Button type="button" variant="ghost" onClick={toggleCreateFolderForm} aria-label={i18nAttribute("收起添加表单")}>
                    <ChevronDown size={16} className="rotate-180" /><I18nText>收起</I18nText>
                  </Button>
                </div>
                <LibraryFormFields
                  name={name} setName={setName} rootPath={rootPath} setRootPath={setRootPath}
                  organizationMode={organizationMode} setOrganizationMode={setOrganizationMode}
                  filenameTemplate={filenameTemplate} setFilenameTemplate={setFilenameTemplate}
                  ignorePatterns={ignorePatterns} setIgnorePatterns={setIgnorePatterns}
                  ignoreHidden={ignoreHidden} setIgnoreHidden={setIgnoreHidden}
                  allowEmptyLibraryCleanup={allowEmptyLibraryCleanup} setAllowEmptyLibraryCleanup={setAllowEmptyLibraryCleanup}
                  minFileSizeKb={minFileSizeKb} setMinFileSizeKb={setMinFileSizeKb}
                  showRules={showCreateRules} onToggleRules={() => setShowCreateRules((current) => !current)}
                  rulesSummary={<I18nText>默认忽略隐藏文件，小于 10 KB 跳过</I18nText>}
                />
                {message ? <div className="rounded-2xl bg-emerald-50 px-4 py-3 text-sm text-emerald-700 md:col-span-2">{message}</div> : null}
                {error ? <div className="rounded-2xl bg-red-50 px-4 py-3 text-sm text-red-700 md:col-span-2">{error}</div> : null}
                <div className="flex justify-end border-t border-slate-200 pt-5 md:col-span-2">
                  <Button className="h-11 w-[120px]" icon={FolderOpen} loading={pathBusy === 'create'} loadingText={i18nAttribute("保存中")}><I18nText>保存</I18nText></Button>
                </div>
              </form> : null}
              <div className="space-y-3">
                {folders.map((path, index) => (
                  <div key={path.id} className="rounded-[20px] border border-slate-200 bg-white p-4">
                    <div className="flex flex-col gap-4 md:flex-row md:items-center">
                      <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-[#fff0ea] text-[#d94724]">
                        <FolderOpen size={18} />
                      </div>
                      <div className="min-w-0 flex-1">
                        <div className="font-semibold">{path.name}</div>
                        <div className="break-words text-sm text-slate-500">{path.rootPath}</div>
                        <div className="mt-2 text-xs text-slate-500"><I18nText>引用原文件</I18nText> · {i18nAttribute(organizationModeLabel(path.organizationMode))} · {path.ignoreHidden ? i18nAttribute("忽略隐藏文件") : i18nAttribute("包含隐藏文件")} <I18nText>· 小于 </I18nText>{Math.round((path.minFileSizeBytes ?? 0) / 1024)} <I18nText>KB 跳过</I18nText></div>
                      </div>
                      <div className="flex items-center gap-1">
                        <button
                          type="button"
                          disabled={index === 0 || pathBusy === `order:${path.id}`}
                          onClick={() => void moveLibrary(index, -1)}
                          aria-label={i18nAttribute('上移{value0}', { value0: path.name })}
                          className="flex h-8 w-8 items-center justify-center rounded-lg text-slate-500 hover:bg-[#fff0ea] hover:text-[#d94724] disabled:opacity-25"
                        >
                          <ArrowUp size={15} />
                        </button>
                        <button
                          type="button"
                          disabled={index === folders.length - 1 || pathBusy === `order:${path.id}`}
                          onClick={() => void moveLibrary(index, 1)}
                          aria-label={i18nAttribute('下移{value0}', { value0: path.name })}
                          className="flex h-8 w-8 items-center justify-center rounded-lg text-slate-500 hover:bg-[#fff0ea] hover:text-[#d94724] disabled:opacity-25"
                        >
                          <ArrowDown size={15} />
                        </button>
                      </div>
                      <button disabled={pathBusy === `toggle:${path.id}`} onClick={() => togglePath(path)} className={cn('h-7 w-12 rounded-full p-1 transition disabled:cursor-not-allowed disabled:opacity-60', path.enabled ? 'bg-[#ff4f26]' : 'bg-slate-300')} aria-label={i18nAttribute("启用书库")}>
                        <span className={cn('block h-5 w-5 rounded-full bg-white transition', path.enabled && 'translate-x-5')} />
                      </button>
                      <Button
                        type="button"
                        variant="secondary"
                        icon={Settings2}
                        onClick={() => setExpandedRules((current) => ({ ...current, [path.id]: !current[path.id] }))}
                        aria-expanded={Boolean(expandedRules[path.id])}
                      >
                        <I18nText>设置</I18nText></Button>
                      <Button variant="secondary" icon={RotateCcw} disabled={!path.enabled || scanningIds.has(path.id)} loading={scanningIds.has(path.id)} onClick={() => void requestScan(path)}><I18nText>扫描</I18nText></Button>
                      <Button variant="danger" icon={Trash2} loading={pathBusy === `delete:${path.id}`} loadingText={i18nAttribute("删除中")} onClick={() => deletePath(path)}><I18nText>删除</I18nText></Button>
                    </div>
                    {expandedRules[path.id] ? (
                      <div className="mt-4 border-t border-slate-100 pt-4">
                        <LibraryEditor path={path} saving={ruleBusy === path.id} onSave={saveFolderSettings} onClose={() => setExpandedRules((current) => ({ ...current, [path.id]: false }))} />
                      </div>
                    ) : null}
                  </div>
                ))}
                {folders.length === 0 ? <div className="rounded-3xl bg-slate-50 p-6 text-sm text-slate-500"><I18nText>尚未保存书库。</I18nText></div> : null}
              </div>
            </div>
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
                  <Button icon={Save} disabled={!!backupBusy} onClick={createBackup} loading={backupBusy === 'create'} loadingText={i18nAttribute("创建中")}><I18nText>备份</I18nText></Button>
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

function LibraryEditor({
  path,
  saving,
  onSave,
  onClose
}: {
  path: Library;
  saving: boolean;
  onSave: (path: Library, updates: Pick<Library, 'name' | 'rootPath' | 'filenameTemplate' | 'ignorePatterns' | 'ignoreHidden' | 'allowEmptyLibraryCleanup' | 'minFileSizeBytes' | 'organizationMode'>) => Promise<void>;
  onClose: () => void;
}) {
  const { t: i18nAttribute } = useAttributeI18n();
  const [folderName, setFolderName] = useState(path.name);
  const [folderPath, setFolderPath] = useState(path.rootPath);
  const [filenameTemplate, setFilenameTemplate] = useState(path.filenameTemplate ?? '');
  const [patterns, setPatterns] = useState(path.ignorePatterns ?? '');
  const [hidden, setHidden] = useState(path.ignoreHidden);
  const [allowEmptyLibraryCleanup, setAllowEmptyLibraryCleanup] = useState(path.allowEmptyLibraryCleanup ?? false);
  const [minSizeKb, setMinSizeKb] = useState(String(Math.round((path.minFileSizeBytes ?? 0) / 1024)));
  const [mode, setMode] = useState<OrganizationMode>(path.organizationMode);
  const [showRules, setShowRules] = useState(true);
  useEffect(() => {
    setFolderName(path.name);
    setFolderPath(path.rootPath);
    setFilenameTemplate(path.filenameTemplate ?? '');
    setPatterns(path.ignorePatterns ?? '');
    setHidden(path.ignoreHidden);
    setAllowEmptyLibraryCleanup(path.allowEmptyLibraryCleanup ?? false);
    setMinSizeKb(String(Math.round((path.minFileSizeBytes ?? 0) / 1024)));
    setMode(path.organizationMode);
  }, [path]);

  return (
    <form className={libraryFormClassName} onSubmit={(event) => {
      event.preventDefault();
      if (saving || !folderName.trim() || !folderPath.trim()) return;
      void onSave(path, {
        name: folderName.trim(), rootPath: folderPath, ignorePatterns: patterns,
        ...(filenameTemplate !== (path.filenameTemplate ?? '') && { filenameTemplate: filenameTemplate || null }),
        ignoreHidden: hidden, organizationMode: mode, allowEmptyLibraryCleanup,
        minFileSizeBytes: Math.max(0, Math.round(Number(minSizeKb || 0) * 1024))
      });
    }}>
      <div className="flex items-center justify-between gap-4 md:col-span-2">
        <h2 className="text-xl font-semibold text-slate-900"><I18nText>编辑书库</I18nText></h2>
        <Button type="button" variant="ghost" onClick={onClose}>
          <ChevronDown size={16} className="rotate-180" /><I18nText>收起</I18nText>
        </Button>
      </div>
      <LibraryFormFields
        name={folderName} setName={setFolderName} rootPath={folderPath} setRootPath={setFolderPath}
        organizationMode={mode} setOrganizationMode={setMode}
        filenameTemplate={filenameTemplate} setFilenameTemplate={setFilenameTemplate}
        ignorePatterns={patterns} setIgnorePatterns={setPatterns}
        ignoreHidden={hidden} setIgnoreHidden={setHidden}
        allowEmptyLibraryCleanup={allowEmptyLibraryCleanup} setAllowEmptyLibraryCleanup={setAllowEmptyLibraryCleanup}
        minFileSizeKb={minSizeKb} setMinFileSizeKb={setMinSizeKb}
        showRules={showRules} onToggleRules={() => setShowRules((current) => !current)}
      />
      <div className="flex justify-end border-t border-slate-200 pt-5 md:col-span-2">
        <Button className="h-11 w-[120px]" icon={FolderOpen} loading={saving}
          loadingText={i18nAttribute("保存中")} disabled={!folderName.trim() || !folderPath.trim()}>
          <I18nText>保存</I18nText>
        </Button>
      </div>
    </form>
  );
}

const libraryFormClassName = "grid w-full grid-cols-1 gap-5 rounded-[20px] border border-slate-200 bg-slate-50 p-4 md:grid-cols-2 md:gap-6 md:p-8";

function LibraryFormFields({
  name, setName, rootPath, setRootPath, organizationMode, setOrganizationMode,
  filenameTemplate, setFilenameTemplate, ignorePatterns, setIgnorePatterns, ignoreHidden, setIgnoreHidden,
  allowEmptyLibraryCleanup, setAllowEmptyLibraryCleanup,
  minFileSizeKb, setMinFileSizeKb, showRules, onToggleRules, rulesSummary
}: {
  name: string; setName: (value: string) => void;
  rootPath: string; setRootPath: (value: string) => void;
  organizationMode: OrganizationMode; setOrganizationMode: (value: OrganizationMode) => void;
  filenameTemplate: string; setFilenameTemplate: (value: string) => void;
  ignorePatterns: string; setIgnorePatterns: (value: string) => void;
  ignoreHidden: boolean; setIgnoreHidden: (value: boolean) => void;
  allowEmptyLibraryCleanup: boolean; setAllowEmptyLibraryCleanup: (value: boolean) => void;
  minFileSizeKb: string; setMinFileSizeKb: (value: string) => void;
  showRules: boolean; onToggleRules: () => void;
  rulesSummary?: ReactNode;
}) {
  const { t: i18nAttribute } = useAttributeI18n();
  return (
    <>
      <label className="min-w-0">
        <span className="text-sm font-medium text-slate-700"><I18nText>名称</I18nText></span>
        <input value={name} onChange={(event) => setName(event.target.value)} className="mt-1.5 h-11 w-full rounded-xl border border-slate-200 px-3 text-sm outline-none focus:border-[#F19B84] focus:ring-2 focus:ring-[#FCE5DE]" />
      </label>
      <div className="min-w-0">
        <span className="text-sm font-medium text-slate-700"><I18nText>组织方式</I18nText></span>
        <Select value={organizationMode} onChange={(value) => setOrganizationMode(value as OrganizationMode)} ariaLabel="组织方式" className="mt-1.5 w-full" options={ORGANIZATION_MODES.map((option) => ({ value: option.value, label: option.label }))} />
        <p className="mt-1.5 text-xs leading-5 text-slate-500">{i18nAttribute(organizationModeDescription(organizationMode))}</p>
      </div>
      <div className="min-w-0 md:col-span-2">
        <span className="text-sm font-medium text-slate-700"><I18nText>书库路径</I18nText></span>
        <SharedDirectoryPathPicker value={rootPath} onChange={setRootPath} compact controlClassName="!h-11" />
        <p className="mt-1.5 text-xs leading-5 text-slate-500"><I18nText>图书会进入书库；每位用户可按来源文件夹创建自己的智能书架。</I18nText></p>
      </div>
      <label className="md:col-span-2 text-sm text-slate-700">
        <span className="flex items-center gap-2">
          <input type="checkbox" checked={allowEmptyLibraryCleanup} onChange={(event) => setAllowEmptyLibraryCleanup(event.target.checked)} />
          <I18nText>允许扫描清空书库</I18nText>
        </span>
        <span className="mt-2 block text-xs text-slate-500"><I18nText>默认保留意外变空书库的数据。开启后，成功读取为空目录时可清理全部记录；权限或访问错误始终保留数据。</I18nText></span>
      </label>
      <button
        type="button"
        aria-expanded={showRules}
        onClick={() => onToggleRules()}
        className="flex min-h-11 flex-wrap items-center gap-2 border-t border-slate-200 pt-5 text-left text-sm font-medium text-slate-600 hover:text-[#D94724] md:col-span-2"
      >
        <SlidersHorizontal size={15} />
        <I18nText>扫描规则</I18nText><ChevronDown size={15} className={cn('transition-transform', showRules && 'rotate-180')} />
        {rulesSummary ? <span className="basis-full text-xs font-normal leading-5 text-slate-500 md:basis-auto">{rulesSummary}</span> : null}
      </button>
      {showRules ? (
        <div className="grid min-w-0 grid-cols-1 gap-5 md:col-span-2 md:grid-cols-2 md:gap-6">
          <FilenameTemplateField value={filenameTemplate} onChange={setFilenameTemplate} />
          <label className="min-w-0 md:col-span-2">
            <span className="text-sm font-medium text-slate-700"><I18nText>自定义忽略规则</I18nText></span>
            <textarea
              value={ignorePatterns}
              onChange={(event) => setIgnorePatterns(event.target.value)}
              rows={2}
              placeholder={i18nAttribute("每行一条 glob 规则，例如 **/temp/**")}
              className="mt-1.5 block min-h-24 w-full rounded-xl border border-slate-200 px-3 py-2 font-mono text-sm outline-none focus:border-[#F19B84] focus:ring-2 focus:ring-[#FCE5DE]"
            />
            <p className="mt-1.5 text-xs leading-5 text-slate-500"><I18nText>默认忽略 *.cover.jpg/jpeg/png/webp、cover.jpg/jpeg/png/webp 和 .opf 文件；这里填写额外规则，每行一条。</I18nText></p>
          </label>
          <label className="min-w-0">
            <span className="text-sm font-medium text-slate-700"><I18nText>最小文件大小</I18nText></span>
            <span className="mt-1.5 flex h-11 overflow-hidden rounded-xl border border-slate-200 bg-white focus-within:border-[#F19B84] focus-within:ring-2 focus-within:ring-[#FCE5DE]">
              <input type="number" min={0} aria-label={i18nAttribute("最小文件大小 KB")} value={minFileSizeKb} onChange={(event) => setMinFileSizeKb(event.target.value)} className="h-full min-w-0 flex-1 bg-transparent px-3 text-sm outline-none" />
              <span aria-hidden="true" className="flex items-center border-l border-slate-200 bg-slate-50 px-3 text-sm text-slate-500">KB</span>
            </span>
          </label>
          <div className="min-w-0">
            <span className="text-sm font-medium text-slate-700"><I18nText>过滤选项</I18nText></span>
            <label className="mt-1.5 flex h-11 items-center gap-2 rounded-xl border border-slate-200 bg-white px-3 text-sm text-slate-700">
              <input type="checkbox" checked={ignoreHidden} onChange={(event) => setIgnoreHidden(event.target.checked)} />
              <I18nText>忽略隐藏文件</I18nText>
            </label>
          </div>
        </div>
      ) : null}
    </>
  );
}
