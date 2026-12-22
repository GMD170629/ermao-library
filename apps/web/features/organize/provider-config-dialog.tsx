'use client';

import { Save, TestTube2, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { Button } from '@/components/ui/button';
import { cn } from '@/components/ui/cn';
import { useToast } from '@/components/ui/feedback';
import type { ProviderTestResult } from '@/generated/management';
import { useI18n } from '@/i18n/provider';
import { ManagementError } from '@/lib/management-api';
import { missingProviderFields, saveProvider, testProvider, type Provider } from './api/providers';

const input = 'mt-2 min-h-11 w-full rounded-xl border border-[#DCD7D1] bg-white px-4 py-2 text-base font-normal text-[#2B2926] outline-none focus:border-[#EF8B73] focus:ring-2 focus:ring-[#FAD9D0]/70 disabled:bg-[#F3F0EC] sm:text-sm';
const help = 'mt-1.5 block text-xs font-normal leading-5 text-[#736D67]';

export function ProviderConfigDialog({ provider, onUpdated, onClose }: {
  provider: Provider; onUpdated: (item: Provider) => void; onClose: () => void;
}) {
  const { t, formatNumber } = useI18n();
  const toast = useToast();
  const [draft, setDraft] = useState(provider.config);
  const [clear, setClear] = useState<string[]>([]);
  const [busy, setBusy] = useState<'save' | 'test' | null>(null);
  const [result, setResult] = useState<ProviderTestResult | null>(null);
  const pending = useRef<AbortController | null>(null);
  const dialog = useRef<HTMLDialogElement>(null);
  const limit = provider.automaticRateLimit;
  const required = missingProviderFields(provider, draft, clear);
  const incomplete = required.length > 0;

  useEffect(() => {
    const node = dialog.current;
    const overflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    node?.showModal();
    return () => {
      pending.current?.abort();
      document.body.style.overflow = overflow;
      node?.close();
    };
  }, []);

  async function submit(test: boolean) {
    if (pending.current || (incomplete && (test || provider.enabled))) return;
    const controller = new AbortController();
    pending.current = controller;
    const { signal } = controller;
    setBusy(test ? 'test' : 'save');
    setResult(null);
    let saved = false;
    try {
      const updated = await saveProvider(provider.id, { config: draft, clearSecrets: clear }, signal);
      if (signal.aborted) return;
      onUpdated(updated);
      setDraft(updated.config);
      setClear([]);
      saved = true;
      if (test) {
        const checked = await testProvider(provider.id, signal);
        if (signal.aborted) return;
        onUpdated(checked.provider);
        setDraft(checked.provider.config);
        setResult(checked.result);
      } else {
        toast.success('数据源配置已保存');
        onClose();
      }
    } catch (error) {
      if (!signal.aborted) setResult({
        ok: false, message: saved ? '配置已保存，连接测试失败' :
          error instanceof ManagementError ? error.message : '更新数据源失败'
      });
    } finally {
      if (!signal.aborted) {
        pending.current = null;
        setBusy(null);
      }
    }
  }

  return <dialog ref={dialog} aria-label={t('配置 {value0}', { value0: t(provider.name) })}
    className="!m-auto max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] max-w-[640px] overflow-y-auto rounded-[26px] bg-[#FCFBF9] p-5 text-[#292724] shadow-2xl backdrop:bg-[#241F1C]/35 backdrop:backdrop-blur-[2px] sm:p-7"
    onCancel={(event) => { event.preventDefault(); if (!pending.current) onClose(); }}>
    <div className="flex items-start justify-between gap-4 border-b border-[#E4DFD9] pb-5">
      <div className="min-w-0">
        <h2 className="break-words text-xl font-semibold">{t(provider.name)}</h2>
        <p className="mt-1 text-sm text-[#706A64]">{t('连接参数与访问凭据')}</p>
      </div>
      <button type="button" aria-label={t('关闭数据源配置')} disabled={Boolean(busy)} onClick={onClose}
        className="flex size-10 shrink-0 items-center justify-center rounded-full border border-[#DED9D3] bg-white text-[#6D6760] hover:text-[#D94A2B]"><X size={18} /></button>
    </div>
    <form onSubmit={(event) => { event.preventDefault(); void submit(false); }}>
      <fieldset className="mt-5 min-w-0 space-y-5 text-sm font-medium text-[#5E5953]" disabled={Boolean(busy)} onChange={() => setResult(null)}>
        {limit && <label className="block">
          {t('自动识别限流')}
          <input value={limit.periodSeconds === 1
            ? t('每秒最多 {value0} 次', { value0: formatNumber(limit.requests) })
            : t('每 {value0} 秒最多 {value1} 次', { value0: formatNumber(limit.periodSeconds), value1: formatNumber(limit.requests) })}
            readOnly aria-readonly="true" className={cn(input, 'cursor-default !bg-[#F3F0EC]')} />
          <span className={help}>{t('仅影响自动识别，手动识别不受限。')}</span>
        </label>}
        {!provider.configFields.length && <p>{t('此数据源无需额外配置。')}</p>}
        {provider.configFields.map((field) => {
          const configured = field.secret && provider.configuredSecrets[field.key];
          const clearing = clear.includes(field.key);
          return <div key={field.key}>
            <label className="block break-words">
              {field.kind === 'boolean' && <input type="checkbox" className="mr-2 size-4 align-middle accent-[var(--visual-color-app-action-accent)]"
                checked={draft[field.key] === true} onChange={(event) => setDraft({ ...draft, [field.key]: event.target.checked })} />}
              {t(field.label)}
              {field.required && <span aria-hidden className="ml-1 text-[#C44325]">*</span>}
              {field.kind !== 'boolean' && <input className={input} value={String(draft[field.key] ?? '')}
                type={field.secret || field.kind === 'password' ? 'password' : 'text'} disabled={clearing}
                autoComplete={field.secret ? 'new-password' : 'off'} aria-label={t(field.label)}
                placeholder={configured ? t('已配置，留空表示不修改') : field.placeholder ? t(field.placeholder) : undefined}
                onChange={(event) => setDraft({ ...draft, [field.key]: event.target.value })} />}
            </label>
            {field.help && <span className={help}>{t(field.help)}</span>}
            {configured && <label className="mt-2 flex min-h-9 items-center gap-2 text-red-700">
              <input type="checkbox" className="size-4" checked={clearing} onChange={() => {
                setClear(clearing ? clear.filter((key) => key !== field.key) : [...clear, field.key]);
                setDraft({ ...draft, [field.key]: '' });
              }} />{t('保存时清除已存的 {name}', { name: t(field.label) })}
            </label>}
          </div>;
        })}
      </fieldset>
      {incomplete && <p className="mt-4 text-sm text-[#8F4018]" role="status">
        {t('启用或测试前，请先填写{name}。', { name: required.map((field) => t(field.label)).join(' / ') })}
      </p>}
      {result && <p role={result.ok ? 'status' : 'alert'} className={cn('mt-4 break-words rounded-xl p-3 text-sm',
        result.ok ? 'bg-emerald-50 text-emerald-800' : 'bg-red-50 text-red-700')}>{t(result.message)}</p>}
      <div className="mt-6 flex flex-wrap justify-end gap-2 border-t border-[#E4DFD9] pt-4">
        <Button type="button" variant="secondary" icon={TestTube2} disabled={Boolean(busy) || incomplete} loading={busy === 'test'}
          loadingText="测试中" onClick={() => void submit(true)}>保存并测试</Button>
        <Button type="submit" icon={Save} disabled={Boolean(busy) || (incomplete && provider.enabled)} loading={busy === 'save'} loadingText="保存中">保存配置</Button>
      </div>
    </form>
  </dialog>;
}
