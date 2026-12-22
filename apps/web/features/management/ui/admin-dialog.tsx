'use client';

import { X } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { Button } from '@/components/ui/button';
import { useI18n } from '@/i18n/provider';
import { AdminAccessDenied, ManagementError } from '@/lib/management-api';
import { iconButton } from './catalog-controls';

export const fieldInput = 'mt-2 block min-h-11 w-full rounded-xl border border-[#DCD7D1] bg-white px-3 py-2 text-base font-normal text-[#272522] outline-none focus:border-[var(--visual-color-app-focus-ring)] focus:ring-2 focus:ring-[#FAD9D0]/60 sm:text-sm';
export const checkStyle = 'size-4 cursor-pointer accent-[var(--visual-color-app-action-accent)] disabled:cursor-not-allowed';

export function AdminDialog<T>({ title, children, confirm, danger, disabled, onApply, onDone, onClose, describeError }: {
  describeError?: (reason: unknown) => string;
  title: string; children: ReactNode; confirm: string; danger?: boolean; disabled?: boolean;
  onApply: (signal: AbortSignal) => Promise<T>; onDone: (result: T) => void; onClose: () => void;
}) {
  const { t } = useI18n();
  const id = useId();
  const router = useRouter();
  const dialog = useRef<HTMLDialogElement>(null);
  const pending = useRef<AbortController | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => {
    const node = dialog.current;
    const overflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    node?.showModal();
    const input = node?.querySelector<HTMLInputElement>('[data-initial-focus]');
    input?.focus();
    if (input?.type === 'text') input.select();
    return () => {
      pending.current?.abort();
      node?.close();
      document.body.style.overflow = overflow;
    };
  }, []);

  async function apply() {
    if (pending.current || disabled) return;
    const controller = new AbortController();
    pending.current = controller;
    setSaving(true);
    setError('');
    try {
      const result = await onApply(controller.signal);
      if (!controller.signal.aborted) onDone(result);
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (reason instanceof AdminAccessDenied && reason.code !== 'FIELD_DEFINITION_DENIED') router.replace('/forbidden');
      setError(describeError ? describeError(reason) : reason instanceof ManagementError ? reason.message : '保存失败，请检查网络后重试');
    } finally {
      if (!controller.signal.aborted) {
        pending.current = null;
        setSaving(false);
      }
    }
  }

  return <dialog ref={dialog} aria-labelledby={id} onCancel={(event) => { event.preventDefault(); if (!pending.current) onClose(); }}
    className="!m-auto max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] max-w-[520px] overflow-y-auto rounded-[24px] bg-[#FCFBF9] p-5 text-[#272522] shadow-2xl backdrop:bg-[#241F1C]/35 backdrop:backdrop-blur-[2px] sm:p-7">
    <form onChange={() => setError('')} onSubmit={(event) => { event.preventDefault(); void apply(); }}>
      <div className="mb-4 flex items-center justify-between gap-3">
        <h2 id={id} className="text-xl font-semibold">{t(title)}</h2>
        <button type="button" className={iconButton} disabled={saving} onClick={onClose} aria-label={t('关闭')}><X size={19} /></button>
      </div>
      <fieldset className="min-w-0 space-y-4 text-sm" disabled={saving}>{children}</fieldset>
      {error && <p className="mt-4 break-words rounded-xl bg-red-50 p-3 text-sm text-red-700" role="alert">{t(error)}</p>}
      <div className="mt-6 flex flex-wrap justify-end gap-2 border-t border-[#E4DFD9] pt-4">
        <Button type="button" onClick={onClose} variant="secondary" disabled={saving}>取消</Button>
        <Button type="submit" variant={danger ? 'danger' : 'primary'} loading={saving} disabled={disabled}>{t(confirm)}</Button>
      </div>
    </form>
  </dialog>;
}
