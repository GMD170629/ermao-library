'use client';

import { Check, LoaderCircle, QrCode, Smartphone, X } from 'lucide-react';
import { QRCodeSVG } from 'qrcode.react';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Button } from '../../components/ui/button';
import { useI18n } from '../../i18n/provider';
import { APP_BASE_PATH } from '../../lib/base-path';
import { invitationText } from './invitation';
import { usePairing } from './use-pairing';

function Pairing({ restart, close }: { restart: () => void; close: () => void }) {
  const { t } = useI18n();
  const { invite, progress, busy, decide, problem } = usePairing();
  const { state, applications } = progress;
  useEffect(() => {
    if (state !== 'consumed') return;
    const timer = setTimeout(close, 1200);
    return () => clearTimeout(timer);
  }, [close, state]);

  if (state === 'consumed') return <div role="status" className="space-y-3 font-medium">
    <Check className="mx-auto text-green-700" size={36} aria-hidden />
    <p>{t('登录成功')}</p>
  </div>;
  if (problem === 'start' || (state !== 'waiting' && state !== 'approved')) return (
    <div className="space-y-4">
      <p role="status">{problem === 'start' ? t('无法创建邀请，请检查连接后重试。') : t('邀请已失效')}</p>
      <Button type="button" onClick={restart}>{t('重新生成二维码')}</Button>
    </div>
  );
  const waiting = state === 'waiting' && applications.length === 0;
  const text = waiting && invite ? invitationText(invite, window.location.origin + APP_BASE_PATH) : null;
  return <div className="w-full space-y-3 text-sm">
    {problem === 'poll' && <p role="alert">{t('连接中断，正在重试…')}</p>}
    {problem === 'decide' && <p role="alert">{t('操作未确认，请核对最新状态。')}</p>}
    {(!invite || state === 'approved') ? (
      <div role="status">
        <LoaderCircle className="mx-auto motion-safe:animate-spin" aria-hidden />
        <span className="sr-only">{invite ? t('已允许，等待手机完成登录…') : t('正在生成二维码…')}</span>
      </div>
    ) : waiting ? (
      text && new TextEncoder().encode(text).length <= 2953
        ? <QRCodeSVG className="mx-auto block h-auto w-full" value={text} level="L"
            marginSize={4} title={t('手机登录二维码')} />
        : <p role="alert">{t('无法生成二维码，请检查访问地址。')}</p>
    ) : (
      <ul className="divide-y divide-[#E8E3DD]" aria-live="polite">
        {applications.map(device => <li key={device.applicationId} className="space-y-4 py-5">
          <Smartphone className="mx-auto" size={32} aria-hidden />
          <bdi className="block break-words text-lg font-medium" data-i18n-skip>{device.device}</bdi>
          <div className="flex flex-wrap justify-center gap-3">
            <Button type="button" variant="secondary" disabled={busy}
              onClick={() => void decide(device.applicationId, false)}>{t('拒绝')}</Button>
            <Button type="button" disabled={busy}
              onClick={() => void decide(device.applicationId, true)}>{t('允许登录')}</Button>
          </div>
        </li>)}
      </ul>
    )}
  </div>;
}

export function MobileLoginPanel() {
  const { t } = useI18n();
  const dialog = useRef<HTMLDialogElement>(null);
  const [open, setOpen] = useState(false);
  const [generation, setGeneration] = useState(0);
  const close = useCallback(() => setOpen(false), []);
  useEffect(() => {
    const element = dialog.current;
    if (!open || !element) return;
    element.showModal();
    return () => element.close();
  }, [open]);
  return (
    <section aria-labelledby="mobile-login-heading" className="mt-4 flex flex-wrap items-center justify-between gap-2 border-t border-[#E8E3DD] pt-4">
      <h4 id="mobile-login-heading" className="flex items-center gap-2 text-sm font-semibold">
        <Smartphone size={17} aria-hidden />{t('手机登录')}
      </h4>
      <Button type="button" icon={QrCode} variant="secondary" onClick={() => setOpen(true)}>{t('连接手机')}</Button>
      {open && <dialog ref={dialog} onCancel={close} aria-label={t('连接手机')}
        className="fixed inset-0 m-auto max-h-[90dvh] w-[min(22rem,94vw)] overflow-auto rounded-[20px] bg-white p-0 text-[#2A2825] shadow-xl backdrop:bg-black/35">
        <button type="button" onClick={close} className="absolute right-1 top-1 rounded-full p-3 hover:bg-[#F7F4F0]" aria-label={t('关闭')}>
          <X size={18} aria-hidden />
        </button>
        <div className="flex min-h-[min(22rem,94vw)] items-center justify-center p-10 text-center">
          <Pairing key={generation} close={close} restart={() => setGeneration(value => value + 1)} />
        </div>
      </dialog>}
    </section>
  );
}
