'use client';

import { ArrowDown, ArrowUp, Bot, CheckCircle2, Database, RefreshCw, Settings2, TestTube2, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useToast } from '@/components/ui/feedback';
import { useI18n } from '@/i18n/provider';
import { ManagementError } from '@/lib/management-api';
import { fetchProviderSettings, missingProviderFields, saveProviderOrder, testProvider, type Provider } from './api/providers';
import { ProviderConfigDialog } from './provider-config-dialog';

const fieldLabels = new Map([
  ['title', '书名'], ['author', '作者'], ['description', '简介'], ['tags', '标签'], ['seriesName', '系列'], ['coverUrl', '封面']
]);
const box = 'overflow-hidden rounded-[20px] border border-[var(--visual-color-app-divider)] bg-white';
const hint = 'text-xs leading-5 text-[#706A64]';
const arrow = 'flex size-10 shrink-0 items-center justify-center rounded-xl text-[#706A64] hover:bg-[#FFF0EA] hover:text-[#D94322] disabled:opacity-30';

function ProviderIcon({ provider }: { provider: Provider }) {
  const Icon = provider.id === 'ai' ? Bot : Database;
  return <span className="flex size-10 shrink-0 items-center justify-center rounded-xl bg-[#FFF0EA] text-[#C44325]">
    <Icon size={18} aria-hidden="true" />
  </span>;
}

function Connection({ item }: { item: Provider }) {
  const { t, formatDateTime } = useI18n();
  return <div className={cn(hint, 'min-w-0 break-words')}>
    <span className="flex items-center gap-1.5">
      {item.lastTestStatus === 'ok' ? <><CheckCircle2 size={15} className="shrink-0 text-emerald-600" />{t('连接正常')}</>
        : item.lastTestStatus === 'failed' ? <><X size={15} className="shrink-0 text-red-600" />{t(item.lastError || '连接失败')}</>
        : missingProviderFields(item).length ? t('未配置') : t('尚未测试')}
    </span>
    {item.lastTestAt && <time className="mt-0.5 block" dateTime={item.lastTestAt}>{formatDateTime(item.lastTestAt)}</time>}
  </div>;
}

export function MetadataProvidersPanel({ className = 'max-w-3xl' }: { className?: string }) {
  const { t, formatNumber } = useI18n();
  const toast = useToast();
  const [providers, setProviders] = useState<Provider[]>();
  const [editingId, setEditingId] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [busy, setBusy] = useState('');
  const [failed, setFailed] = useState(false);
  const pending = useRef<AbortController | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    void fetchProviderSettings(signal).then((items) => {
      if (!signal.aborted) setProviders(items);
    }).catch(() => {
      if (!signal.aborted) setFailed(true);
    });
    return () => { controller.abort(); pending.current?.abort(); };
  }, [attempt]);

  function refresh() {
    setFailed(false);
    setProviders(undefined);
    setAttempt((value) => value + 1);
  }

  function replaceProvider(updated: Provider) {
    setProviders((items) => items?.map((item) => item.id === updated.id ? updated : item));
  }

  async function change(action: string, run: (signal: AbortSignal) => Promise<void>) {
    if (pending.current) return;
    const controller = new AbortController();
    pending.current = controller;
    setBusy(action);
    try {
      await run(controller.signal);
    } catch (error) {
      if (!controller.signal.aborted) toast.error(action === 'order' ? '保存识别顺序失败' : '连接测试失败',
        error instanceof ManagementError ? t(error.message) : t('请稍后重试'));
    } finally {
      if (!controller.signal.aborted) {
        pending.current = null;
        setBusy('');
      }
    }
  }

  function updateOrder(items: Provider[], message: string) {
    void change('order', async (signal) => {
      const updated = await saveProviderOrder(items, signal);
      if (signal.aborted) return;
      setProviders(updated);
      toast.success(message);
    });
  }

  function move(index: number, step: -1 | 1) {
    if (!providers) return;
    const next = [...providers];
    const target = index + step;
    [next[index], next[target]] = [next[target], next[index]];
    updateOrder(next, t('识别顺序已更新'));
  }

  function configureIfIncomplete(provider: Provider) {
    if (!missingProviderFields(provider).length) return false;
    setEditingId(provider.id);
    return true;
  }

  function toggle(provider: Provider) {
    if (!providers || (!provider.enabled && configureIfIncomplete(provider))) return;
    updateOrder(providers.map((item) => item.id === provider.id ? { ...item, enabled: !item.enabled } : item),
      t(provider.enabled ? '{name} 已停用' : '{name} 已启用', { name: t(provider.name) }));
  }

  function test(provider: Provider) {
    if (configureIfIncomplete(provider)) return;
    void change('test-' + provider.id, async (signal) => {
      const checked = await testProvider(provider.id, signal);
      if (signal.aborted) return;
      replaceProvider(checked.provider);
      const name = t(provider.name);
      if (checked.result.ok) toast.success(t('{name} 连接正常', { name }), t(checked.result.message));
      else toast.error(t('{name} 连接失败', { name }), t(checked.result.message));
    });
  }

  if (failed) return <div role="alert" className="flex flex-wrap items-center justify-between gap-3 rounded-2xl bg-red-50 p-4 text-sm text-red-700">
    {t('读取数据源失败')}<Button variant="secondary" onClick={refresh}>重试</Button>
  </div>;
  if (!providers) return <div role="status" className="shuku-loading-panel p-8 text-sm">{t('正在读取数据源...')}</div>;

  const editing = providers.find((item) => item.id === editingId);
  const blocked = Boolean(busy);
  return <div className={cn('space-y-6', className)}>
    <section aria-labelledby="recognition-sources-title">
      <div className="mb-4 flex items-center justify-between gap-3">
        <div>
          <h2 id="recognition-sources-title" className="text-xl font-semibold">{t('识别数据源')}</h2>
          <p className="mt-1 text-sm leading-6 text-[#706A64]">{t('所有读物共用同一套数据源顺序。系统会按从上到下的顺序识别，只调用已启用的项目。')}</p>
        </div>
        <Button icon={RefreshCw} variant="secondary" className="w-11 shrink-0 !px-0" aria-label={t('刷新')} title={t('刷新')} disabled={blocked} onClick={refresh} />
      </div>
      <article className={box}>
        <header className="flex items-center justify-between gap-2 border-b border-[#EEEAE5] bg-[#FAF8F6] px-4 py-3 sm:px-5">
          <h3 className="text-sm font-medium">{t('全局识别顺序')}</h3>
          <Badge tone="slate">{t('已启用 {active}/{total}', {
            active: formatNumber(providers.filter((item) => item.enabled).length), total: formatNumber(providers.length)
          })}</Badge>
        </header>
        <ol className="divide-y divide-[#EEEAE5]" aria-label={t('全局数据源顺序')}>
          {providers.map((item, index) => {
            const name = t(item.name);
            return <li key={item.id} className="flex min-h-[72px] items-center gap-2 px-3 py-3 sm:gap-4 sm:px-5">
              <span className="flex size-6 shrink-0 items-center justify-center rounded-full bg-[#F5F1ED] text-xs tabular-nums text-[#706A64]">{formatNumber(index + 1)}</span>
              <div className="min-w-0 flex-1">
                <p className="break-words text-sm font-medium">{name}</p>
                <p className={hint}>{item.enabled ? t(item.id === 'ai' ? '查询前分析标题和作者' : '参与自动识别') : t('已停用')}</p>
              </div>
              <div className="flex items-center gap-0.5">
                <button type="button" className={arrow} aria-label={t('上移{value0}', { value0: name })}
                  disabled={blocked || index === 0} onClick={() => move(index, -1)}><ArrowUp size={16} /></button>
                <button type="button" className={arrow} aria-label={t('下移{value0}', { value0: name })}
                  disabled={blocked || index === providers.length - 1} onClick={() => move(index, 1)}><ArrowDown size={16} /></button>
                <button type="button" role="switch" aria-checked={item.enabled} disabled={blocked}
                  className={cn('relative ml-1 h-7 w-12 shrink-0 rounded-full transition disabled:opacity-60', item.enabled ? 'bg-[#FF5530]' : 'bg-[#D9D5CF]')}
                  aria-label={t(item.enabled ? '停用{name}' : '启用{name}', { name })}
                  onClick={() => toggle(item)}>
                  <span className={cn('absolute top-1 size-5 rounded-full bg-white shadow-sm', item.enabled ? 'left-6' : 'left-1')} />
                </button>
              </div>
            </li>;
          })}
          {!providers.length && <li className={cn(hint, 'py-7 text-center')}>{t('尚未发现数据源')}</li>}
        </ol>
      </article>
    </section>
    {providers.length > 0 && <section aria-labelledby="provider-config-title">
      <h2 id="provider-config-title" className="mb-4 text-xl font-semibold">{t('数据源配置')}</h2>
      <div className={box}>
        <div className="hidden grid-cols-[minmax(0,1fr)_9rem_13rem] gap-4 border-b border-[#EEEAE5] bg-[#FAF8F6] px-5 py-3 text-xs font-medium text-[#706A64] md:grid" aria-hidden="true">
          <span>{t('数据源与支持字段')}</span><span>{t('连接状态')}</span><span className="text-right">{t('操作')}</span>
        </div>
        <div className="divide-y divide-[#EEEAE5]">
          {providers.map((item) => <article key={item.id} data-testid={'metadata-provider-' + item.id}
            className="grid gap-3 px-4 py-4 md:grid-cols-[minmax(0,1fr)_9rem_13rem] md:items-center md:gap-4 md:px-5">
            <div className="flex min-w-0 items-start gap-3">
              <ProviderIcon provider={item} />
              <div className="min-w-0 break-words">
                <div className="flex flex-wrap items-center gap-2">
                  <h3 className="text-sm font-semibold">{t(item.name)}</h3>
                  <Badge tone="slate">{item.version === 'builtin' ? t('内置') : item.version}</Badge>
                </div>
                <p className={cn(hint, 'mt-1')}>{t(item.description)}</p>
                {item.fields.length > 0 && <p className={cn(hint, 'mt-0.5')}>{item.fields.map((key) => t(fieldLabels.get(key) ?? key)).join(' · ')}</p>}
              </div>
            </div>
            <Connection item={item} />
            <div className="flex flex-wrap justify-end gap-1">
              <Button variant="ghost" icon={TestTube2} className="!px-2.5" disabled={blocked} loading={busy === 'test-' + item.id}
                loadingText="测试中" onClick={() => test(item)}>测试</Button>
              <Button variant="secondary" icon={Settings2} className="!px-2.5" disabled={blocked} onClick={() => setEditingId(item.id)}>配置</Button>
            </div>
          </article>)}
        </div>
      </div>
    </section>}
    {editing && <ProviderConfigDialog provider={editing} onUpdated={replaceProvider} onClose={() => setEditingId(null)} />}
  </div>;
}
