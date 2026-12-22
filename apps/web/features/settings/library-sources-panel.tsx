'use client';

import { ArrowDown, ArrowUp, ChevronDown, FolderOpen, RefreshCw, ArrowUpRight, Settings2, SlidersHorizontal, Trash2 } from 'lucide-react';
import { type ReactNode, useCallback, useEffect, useRef, useState } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useConfirm, useToast } from '@/components/ui/feedback';
import { Select } from '@/components/ui/select';
import { I18nText, useI18n } from '@/i18n/provider';
import { ManagementError } from '@/lib/management-api';
import Link from 'next/link';
import { catalogHref } from '../management/navigation';
import {
  deleteLibrary, LibraryApiError, loadConfiguredLibraries, reorderLibraries, saveLibrary,
  type ConfiguredLibrary, type LibraryRules
} from './api/libraries-client';
import { FilenameTemplateField } from './filename-template-field';
import { ORGANIZATION_MODES, organizationModeDescription, organizationModeLabel, type OrganizationMode } from './model/organization-mode';
import { DirectoryPathPicker as SharedDirectoryPathPicker } from './ui/directory-path-picker';

function useConfiguredLibraries() {
  const toast = useToast();
  const { t } = useI18n();
  const read = useRef<AbortController | null>(null);
  const write = useRef<AbortController | null>(null);
  const [folders, setFolders] = useState<ConfiguredLibrary[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState('');
  const reload = useCallback(async () => {
    read.current?.abort();
    const controller = new AbortController();
    read.current = controller;
    setLoading(true);
    setError('');
    try {
      const rows = await loadConfiguredLibraries(controller.signal);
      if (!controller.signal.aborted) setFolders(rows);
    } catch {
      if (!controller.signal.aborted) {
        setFolders([]);
        setError('读取书库失败');
      }
    } finally {
      if (!controller.signal.aborted) setLoading(false);
    }
  }, []);
  useEffect(() => {
    void reload();
    return () => { read.current?.abort(); write.current?.abort(); };
  }, [reload]);

  async function change(key: string, success: string, run: (signal: AbortSignal) => Promise<unknown>) {
    if (write.current || loading) return false;
    const controller = new AbortController();
    write.current = controller;
    setBusy(key);
    setError('');
    try {
      await run(controller.signal);
      if (controller.signal.aborted) return false;
      window.dispatchEvent(new Event('shuku:libraries-changed'));
      toast.success(t(success));
      await reload();
      return !controller.signal.aborted;
    } catch (reason) {
      if (controller.signal.aborted) return false;
      const message = reason instanceof ManagementError && reason.code === 'LIBRARY_TOPOLOGY_LOCKED'
        ? '书库已有目录拓扑，不能修改根路径或组织方式'
        : reason instanceof ManagementError || reason instanceof LibraryApiError ? reason.message : '操作结果未确认，请刷新后核对';
      setError(message);
      toast.error(t(key === 'order' ? '保存书库顺序失败' : '书库操作未完成'), t(message));
      return false;
    } finally {
      if (write.current === controller) write.current = null;
      if (!controller.signal.aborted) setBusy('');
    }
  }
  return { folders, setFolders, busy, loading, reload, error, change };
}

const smallAction = 'flex size-10 items-center justify-center rounded-lg text-[#706A64] hover:bg-[#FFF0EA] hover:text-[#D94724] disabled:opacity-30';

export function LibrarySourcesPanel() {
  const { t, formatNumber } = useI18n();
  const { folders, setFolders, busy, loading, reload, error, change } = useConfiguredLibraries();
  const [creating, setCreating] = useState(false);
  const [editor, setEditor] = useState<string | null>(null);
  const confirm = useConfirm();
  const locked = Boolean(busy) || loading;
  const saving = busy.startsWith('save:');

  async function remove(path: ConfiguredLibrary) {
    const confirmed = await confirm({
      title: '删除书库',
      description: t('删除书库“{name}”将清除该书库的图书记录，包括回收站中的图书。原始文件会保留。', { name: path.name }),
      confirmLabel: '删除', tone: 'danger'
    });
    if (confirmed && await change('delete:' + path.id, '书库已删除', (signal) => deleteLibrary(path.id, signal))) {
      if (editor === path.id) setEditor(null);
    }
  }

  async function save(id: string | null, rules: LibraryRules) {
    if (await change('save:' + (id ?? ''), id ? '书库设置已保存' : '书库已保存', (signal) => saveLibrary(id, rules, signal))) {
      if (id) setEditor(null);
      else setCreating(false);
    }
  }

  async function move(index: number, step: number) {
    const next = folders.map((row) => row.id);
    const target = index + step;
    if (target < 0 || target >= next.length) return;
    [next[index], next[target]] = [next[target], next[index]];
    const reordered = [...folders];
    [reordered[index], reordered[target]] = [reordered[target], reordered[index]];
    setFolders(reordered);
    if (!await change('order', '书库顺序已更新', (signal) => reorderLibraries(next, signal))) setFolders(folders);
  }

  return <div className="min-w-0 space-y-4">
    <header className="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h2 className="text-lg font-semibold">{t('书库目录')}</h2>
        <p className="mt-1 text-sm text-[#706A64]">{t('共 {total} 个书库，已启用 {enabled} 个', {
          total: formatNumber(folders.length), enabled: formatNumber(folders.filter((item) => item.enabled).length)
        })}</p>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        {!creating && <Button icon={FolderOpen} disabled={locked} onClick={() => setCreating(true)}>新增书库</Button>}
        <Button icon={RefreshCw} loading={loading} variant="secondary" className="w-11 !px-0" disabled={locked || !!editor}
          aria-label={t('刷新')} title={t('刷新')} onClick={() => void reload()} />
      </div>
    </header>
    {error && <p className="rounded-xl bg-red-50 p-3 text-sm text-red-700" role="alert">{t(error)}</p>}
    {creating && <LibraryEditor saving={saving} onClose={() => setCreating(false)} onSave={(rules) => void save(null, rules)} />}
    {!folders.length && !loading && !error && !creating && <div className="rounded-[20px] border border-[#E8E3DD] bg-white p-10 text-center text-sm text-[#706A64]">
      <FolderOpen className="mx-auto mb-3" size={28} />{t('尚未保存书库。')}
    </div>}
    {folders.map((path, index) => {
      const editing = editor === path.id;
      const disabled = locked || !!editor;
      return <section key={path.id} className="rounded-[20px] border border-[#E8E3DD] bg-white p-3.5 sm:p-5">
        <div className="flex min-w-0 flex-wrap items-center justify-between gap-4">
          <div className="flex min-w-0 flex-[1_1_16rem] items-start gap-3">
            <span className="flex size-10 shrink-0 items-center justify-center rounded-2xl bg-[#FFF0EA] text-[#D94724]">
              <FolderOpen size={19} />
            </span>
            <div className="min-w-0">
              <h3 className="break-words font-semibold" data-i18n-skip>{path.name}</h3>
              <p className="mt-0.5 break-all text-sm leading-5 text-[#706A64]" data-i18n-skip>{path.rootPath}</p>
            </div>
          </div>
          <div className="flex min-w-0 items-center gap-1 max-sm:w-full">
            <button type="button" className={smallAction} disabled={disabled || index === 0} onClick={() => void move(index, -1)}
              aria-label={t('上移{value0}', { value0: path.name })}><ArrowUp size={16} /></button>
            <button type="button" className={smallAction} disabled={disabled || index === folders.length - 1} onClick={() => void move(index, 1)}
              aria-label={t('下移{value0}', { value0: path.name })}><ArrowDown size={16} /></button>
            <span className="ml-auto mr-1 text-sm text-[#706A64] sm:ml-3">{t(path.enabled ? '已启用' : '已停用')}</span>
            <button type="button" role="switch" aria-checked={path.enabled} disabled={disabled}
              aria-label={t('启用书库“{name}”', { name: path.name })}
              onClick={() => void change('toggle:' + path.id, path.enabled ? '书库已停用' : '书库已启用',
                (signal) => saveLibrary(path.id, { enabled: !path.enabled }, signal))}
              className={cn('h-7 w-12 shrink-0 rounded-full p-1 transition disabled:opacity-60', path.enabled ? 'bg-[#ED5835]' : 'bg-[#BCB7B1]')}>
              <span className={cn('block size-5 rounded-full bg-white transition', path.enabled && 'translate-x-5')} />
            </button>
          </div>
        </div>
        <div className="mt-3 flex flex-wrap items-center justify-between gap-3 border-t border-[#F0ECE7] pt-3">
          <p className="text-xs leading-5 text-[#706A64]">
            {[t(organizationModeLabel(path.organizationMode)), t(path.ignoreHidden ? '忽略隐藏文件' : '包含隐藏文件'),
              t('最小 {size} KB', { size: formatNumber(path.minFileSizeBytes / 1024) })].join(' · ')}
          </p>
          <div className="flex flex-wrap items-center gap-2 [&>button]:px-3">
            <Button variant="secondary" icon={Settings2} disabled={locked || (!!editor && !editing)} aria-expanded={editing}
              onClick={() => setEditor(editing ? null : path.id)}>{editing ? '收起' : '设置'}</Button>
            {disabled || !path.enabled ? (
              <span className="inline-flex min-h-11 cursor-not-allowed items-center px-2 text-sm font-medium text-stone-400" aria-disabled="true">
                {t('扫描与索引')}
              </span>
            ) : (
              <Link href={catalogHref('index', { libraryId: path.id })} prefetch={false}
                aria-label={t('扫描与索引 · {name}', { name: path.name })}
                className="inline-flex min-h-11 items-center gap-1 rounded-xl px-2 text-sm font-medium text-[#BC3D21] hover:underline">
                {t('扫描与索引')}<ArrowUpRight size={15} aria-hidden="true" />
              </Link>
            )}
            <Button variant="danger" icon={Trash2} disabled={disabled} loading={busy === 'delete:' + path.id} onClick={() => void remove(path)}>删除</Button>
          </div>
        </div>
        {editing && <div className="mt-4">
          <LibraryEditor path={path} saving={saving} onSave={(rules) => void save(path.id, rules)} onClose={() => setEditor(null)} />
        </div>}
      </section>;
    })}
  </div>;
}

function LibraryEditor({
  path,
  saving,
  onSave,
  onClose
}: {
  path?: ConfiguredLibrary;
  saving: boolean;
  onSave: (updates: LibraryRules) => void;
  onClose: () => void;
}) {
  const { t: i18nAttribute } = useI18n();
  const [folderName, setFolderName] = useState(path?.name ?? i18nAttribute('我的书库'));
  const [folderPath, setFolderPath] = useState(path?.rootPath ?? '');
  const [filenameTemplate, setFilenameTemplate] = useState(path?.filenameTemplate ?? '');
  const [patterns, setPatterns] = useState(path?.ignorePatterns ?? '');
  const [hidden, setHidden] = useState(path?.ignoreHidden ?? true);
  const [allowEmptyLibraryCleanup, setAllowEmptyLibraryCleanup] = useState(path?.allowEmptyLibraryCleanup ?? false);
  const [minSizeKb, setMinSizeKb] = useState(String((path?.minFileSizeBytes ?? 10240) / 1024));
  const [mode, setMode] = useState<OrganizationMode>(path?.organizationMode ?? 'FLAT');
  const [showRules, setShowRules] = useState(true);
  return (
    <form className={libraryFormClassName} onSubmit={(event) => {
      event.preventDefault();
      if (saving || !folderName.trim() || !folderPath.trim()) return;
      onSave({
        name: folderName.trim(), rootPath: folderPath.trim(), ignorePatterns: patterns,
        ...(filenameTemplate !== (path?.filenameTemplate ?? '') && { filenameTemplate: filenameTemplate || null }),
        ignoreHidden: hidden, organizationMode: mode, allowEmptyLibraryCleanup,
        minFileSizeBytes: Math.max(0, Math.round(Number(minSizeKb || 0) * 1024))
      });
    }}>
      <div className="flex items-center justify-between gap-4 md:col-span-2">
        <h2 className="text-xl font-semibold text-slate-900">{i18nAttribute(path ? '编辑书库' : '新增书库')}</h2>
        <Button type="button" variant="ghost" onClick={onClose} disabled={saving} aria-label={path ? undefined : i18nAttribute('收起添加表单')}>
          <ChevronDown size={16} className="rotate-180" /><I18nText>收起</I18nText>
        </Button>
      </div>
      {path && <p className="text-sm leading-6 text-[#706A64] md:col-span-2">{i18nAttribute('已有目录或图书的书库无法修改路径和组织方式。')}</p>}
      <LibraryFormFields
        name={folderName} setName={setFolderName} rootPath={folderPath} setRootPath={setFolderPath}
        organizationMode={mode} setOrganizationMode={setMode}
        filenameTemplate={filenameTemplate} setFilenameTemplate={setFilenameTemplate}
        ignorePatterns={patterns} setIgnorePatterns={setPatterns}
        ignoreHidden={hidden} setIgnoreHidden={setHidden}
        allowEmptyLibraryCleanup={allowEmptyLibraryCleanup} setAllowEmptyLibraryCleanup={setAllowEmptyLibraryCleanup}
        minFileSizeKb={minSizeKb} setMinFileSizeKb={setMinSizeKb}
        rulesSummary={path ? undefined : <I18nText>默认忽略隐藏文件，小于 10 KB 跳过</I18nText>}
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
  const { t: i18nAttribute } = useI18n();
  return (
    <>
      <label className="min-w-0">
        <span className="text-sm font-medium text-slate-700"><I18nText>名称</I18nText></span>
        <input value={name} onChange={(event) => setName(event.target.value)} className="mt-1.5 h-11 w-full rounded-xl border border-slate-200 px-3 text-sm outline-none focus:border-[#F19B84] focus:ring-2 focus:ring-[#FCE5DE]" />
      </label>
      <div className="min-w-0">
        <span className="text-sm font-medium text-slate-700"><I18nText>组织方式</I18nText></span>
        <Select value={organizationMode} onChange={setOrganizationMode} ariaLabel="组织方式" className="mt-1.5 w-full" options={ORGANIZATION_MODES.map((option) => ({ value: option.value, label: option.label }))} />
        <p className="mt-1.5 text-xs leading-5 text-slate-500">{i18nAttribute(organizationModeDescription(organizationMode))}</p>
      </div>
      <div className="min-w-0 md:col-span-2">
        <span className="text-sm font-medium text-slate-700"><I18nText>书库路径</I18nText></span>
        <SharedDirectoryPathPicker value={rootPath} onChange={setRootPath} compact controlClassName="!h-11" />
        <p className="mt-1.5 text-xs leading-5 text-slate-500"><I18nText>图书会进入书库。每位用户可按来源文件夹创建自己的智能书架。</I18nText></p>
      </div>
      <label className="md:col-span-2 text-sm text-slate-700">
        <span className="flex items-center gap-2">
          <input type="checkbox" checked={allowEmptyLibraryCleanup} onChange={(event) => setAllowEmptyLibraryCleanup(event.target.checked)} />
          <I18nText>允许扫描清空书库</I18nText>
        </span>
        <span className="mt-2 block text-xs text-slate-500"><I18nText>默认保留意外变空书库的数据。开启后，成功读取为空目录时可清理全部记录。权限或访问错误始终保留数据。</I18nText></span>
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
              <input type="number" min={0} step="any" aria-label={i18nAttribute("最小文件大小 KB")} value={minFileSizeKb} onChange={(event) => setMinFileSizeKb(event.target.value)} className="h-full min-w-0 flex-1 bg-transparent px-3 text-sm outline-none" />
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
