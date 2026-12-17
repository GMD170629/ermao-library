'use client';

import { Check, Copy, Link2Off, QrCode, Smartphone, X } from 'lucide-react';
import { QRCodeSVG } from 'qrcode.react';
import { useEffect, useRef, useState } from 'react';
import { Button } from '../../components/ui/button';
import { useI18n } from '../../i18n/provider';
import { APP_BASE_PATH } from '../../lib/base-path';
import { mobileLoginApi as api, type Binding } from './api';
import { invitationText } from './invitation';
import { usePairing } from './use-pairing';

function InvitationCode({ text }: { text: string }) {
  const { t } = useI18n();
  const [copy, setCopy] = useState<'copied' | 'manual'>();
  async function copyInvitation() {
    try {
      await navigator.clipboard.writeText(text);
      setCopy('copied');
    } catch {
      setCopy('manual');
    }
  }
  // Insecure LAN origins may have no Clipboard API. Keep manual copying available.
  const fits = new TextEncoder().encode(text).length <= 2953;
  return <>
    {fits ? <QRCodeSVG className="mx-auto block w-[min(100%,15.5rem)] h-auto" value={text} level="L"
      marginSize={4} title={t('手机登录二维码')} /> :
      <p className="my-3 text-sm" role="status">{t('地址过长，请复制邀请或减少备用地址。')}</p>}
    <div className="text-center">
      <Button type="button" variant="ghost" icon={copy === 'copied' ? Check : Copy} onClick={() => void copyInvitation()}>
        {copy === 'copied' ? t('已复制邀请') : t('复制邀请')}
      </Button>
      {copy === 'manual' && <textarea readOnly className="w-full rounded-lg border p-2 text-xs" value={text}
        aria-label={t('复制邀请')} onFocus={event => event.currentTarget.select()} />}
    </div>
  </>;
}

function Pairing({ account, restart, close }: { account: string; restart: () => void; close: () => void }) {
  const { t, locale } = useI18n();
  const { invite, progress, busy, decide, problem } = usePairing();
  const [extra, setExtra] = useState('');
  const [showCode, setShowCode] = useState(false);
  const { state, applications } = progress;
  const text = invite ? invitationText(invite, window.location.origin + APP_BASE_PATH, extra.trim()) : null;
  const hasRequests = applications.length > 0;

  if (state === 'consumed') return <div className="py-6 text-center" role="status">
    <Check className="mx-auto mb-3 text-green-700" size={36} aria-hidden />
    <p className="mb-5 font-medium">{t('手机已登录')}</p>
    <Button type="button" onClick={close}>{t('完成')}</Button>
  </div>;
  if (problem === 'start' || (state !== 'waiting' && state !== 'approved')) return (
    <div className="space-y-4 py-5 text-center">
      <p role="status">{problem === 'start' ? t('无法创建邀请，请检查连接后重试。') : t('邀请已失效')}</p>
      <Button type="button" onClick={restart}>{t('重新生成二维码')}</Button>
    </div>
  );
  return <div className="space-y-3 text-sm">
    <p className="break-words text-[var(--visual-color-app-text-secondary)]">
      {t('登录账号')} <strong dir="auto" data-i18n-skip>{account}</strong>
    </p>
    {problem === 'poll' && <p role="alert">{t('连接中断，正在重试…')}</p>}
    {problem === 'decide' && <p role="alert">{t('操作未确认，请核对最新状态。')}</p>}
    {state === 'approved' ? <p role="status" className="rounded-xl bg-[#F7F4F0] p-4">{t('已允许，等待手机完成登录…')}</p> :
      <>
        {!invite && <p role="status">{t('正在生成二维码…')}</p>}
        {hasRequests && <>
          <p className="font-medium" role="status">{t('请核对手机上的校验码，只允许自己的设备登录。')}</p>
          <ul className="space-y-3">
            {applications.map(device => <li key={device.applicationId} className="space-y-3 rounded-xl bg-[#F7F4F0] p-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <bdi className="min-w-0 break-all font-medium" data-i18n-skip>{device.device}</bdi>
                <strong className="tracking-[0.15em] text-xl tabular-nums" dir="ltr">{device.code}</strong>
              </div>
              <div className="flex flex-wrap justify-end gap-2">
                <Button type="button" variant="secondary" disabled={busy}
                  onClick={() => void decide(device.applicationId, false)}>{t('拒绝')}</Button>
                <Button type="button" disabled={busy}
                  onClick={() => void decide(device.applicationId, true)}>{t('允许登录')}</Button>
              </div>
            </li>)}
          </ul>
          <button type="button" className="min-h-10 underline" aria-expanded={showCode}
            onClick={() => setShowCode(!showCode)}>{showCode ? t('收起二维码') : t('显示二维码')}</button>
        </>}
        {invite && (!hasRequests || showCode) && <>
          <p>{t('打开二毛图书，选择「扫码登录」。扫码后在此确认。')}</p>
          {text ? <InvitationCode key={text} text={text} /> : <p role="alert">{t('请输入飞牛 ID 或完整服务地址，不含账号、参数或片段。')}</p>}
          <details className="border-t border-[#E8E3DD] pt-2">
            <summary className="cursor-pointer py-2 text-[var(--visual-color-app-text-secondary)]">{t('添加备用地址或飞牛 ID')}</summary>
            <label className="block text-xs leading-5">
              {t('已包含当前地址。其他地址请用空格分隔。')}
              <input type="text" value={extra} autoComplete="off" spellCheck={false} onChange={event => setExtra(event.target.value)}
                placeholder={t('飞牛 ID 或 https://nas.example.org')}
                className="mt-2 min-h-11 w-full rounded-xl border border-[#DED8D1] px-3 text-sm" />
            </label>
          </details>
        </>}
      </>}
    <footer className="flex flex-wrap items-center justify-between gap-2 border-t border-[#E8E3DD] pt-2">
      <span className="text-xs text-[var(--visual-color-app-text-tertiary)]">
        {invite && t('有效至 {time}', { time: new Date(invite.expiresAt).toLocaleTimeString(locale) })}
      </span>
      <Button type="button" variant="ghost" onClick={close}>{t('取消邀请')}</Button>
    </footer>
  </div>;
}

function FnosBindings() {
  const { t } = useI18n();
  const [list, setList] = useState<Binding[]>();
  const [pending, setPending] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(false);
  const [revision, setRevision] = useState(0);
  const controller = useRef<AbortController | null>(null);
  useEffect(() => {
    const request = new AbortController();
    controller.current = request;
    void api.bindings(request.signal).then(links => {
      if (!request.signal.aborted) setList(links);
    }).catch(() => { if (!request.signal.aborted) setError(true); });
    return () => request.abort();
  }, [revision]);
  async function unlink(id: string) {
    const signal = controller.current?.signal;
    if (!signal || signal.aborted || busy) return;
    setBusy(true);
    setError(false);
    try {
      await api.unbind(id, signal);
      if (signal.aborted) return;
      setList(previous => previous?.filter(item => item.bindingId !== id));
      setPending(undefined);
    } catch {
      if (!signal.aborted) setError(true);
    } finally {
      if (!signal.aborted) setBusy(false);
    }
  }
  return <div className="space-y-3 text-sm">
    {error ? <div role="alert">
      {t('操作未确认，请核对最新状态。')}
      <Button type="button" variant="ghost" onClick={() => {
        setPending(undefined); setList(undefined); setError(false); setRevision(revision + 1);
      }}>{t('重新加载')}</Button>
    </div> : list === undefined ? <p role="status">{t('正在加载…')}</p> :
      list.length === 0 ? <p role="status">{t('尚未关联飞牛账号。首次使用飞牛一键登录时，可在手机上确认关联。')}</p> :
        list.map(link => <div key={link.bindingId} className="space-y-2 rounded-xl bg-[#F7F4F0] p-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <strong data-i18n-skip dir="auto" className="break-all">{link.username}</strong>
            {pending !== link.bindingId && <Button variant="secondary" type="button" disabled={busy}
              onClick={() => setPending(link.bindingId)}>{t('解除关联')}</Button>}
          </div>
          {pending === link.bindingId && <>
            <p>{t('解除后，此飞牛账号将不能一键登录。已登录的设备会保持在线。')}</p>
            <div className="flex flex-wrap justify-end gap-2">
              <Button type="button" variant="ghost" disabled={busy} onClick={() => setPending(undefined)}>{t('取消')}</Button>
              <Button type="button" variant="danger" loading={busy} onClick={() => void unlink(link.bindingId)}>{t('确认解除')}</Button>
            </div>
          </>}
        </div>)}
  </div>;
}

export function MobileLoginPanel({ account }: { account: string }) {
  const { t } = useI18n();
  const dialog = useRef<HTMLDialogElement>(null);
  const [mode, setMode] = useState<'pair' | 'links'>();
  const [generation, setGeneration] = useState(0);
  const close = () => setMode(undefined);
  useEffect(() => {
    const element = dialog.current;
    if (!mode || !element) return;
    element.showModal();
    return () => element.close();
  }, [mode]);
  return (
    <section aria-labelledby="mobile-login-heading" className="mt-4 flex flex-wrap items-center justify-between gap-2 border-t border-[#E8E3DD] pt-4">
      <h4 id="mobile-login-heading" className="flex items-center gap-2 text-sm font-semibold">
        <Smartphone size={17} aria-hidden />{t('手机登录')}
      </h4>
      <div className="flex flex-wrap gap-2">
        <Button type="button" icon={Link2Off} variant="ghost" onClick={() => setMode('links')}>{t('飞牛账号关联')}</Button>
        <Button type="button" icon={QrCode} variant="secondary" onClick={() => setMode('pair')}>{t('连接手机')}</Button>
      </div>
      {mode && <dialog ref={dialog} onCancel={close} aria-labelledby="mobile-login-title"
        className="fixed inset-0 m-auto max-h-[90dvh] w-[min(26rem,94vw)] overflow-auto rounded-[20px] bg-white p-5 text-[#2A2825] shadow-xl backdrop:bg-black/35">
        <header className="mb-3 flex items-center justify-between">
          <h3 id="mobile-login-title" className="text-lg font-semibold">{mode === 'pair' ? t('连接手机') : t('飞牛账号关联')}</h3>
          <button type="button" onClick={close} className="-mr-2 rounded-full p-3 hover:bg-[#F7F4F0]" aria-label={t('关闭')}>
            <X size={18} aria-hidden />
          </button>
        </header>
        {mode === 'pair' ? <Pairing key={generation} account={account} close={close}
          restart={() => setGeneration(generation + 1)} /> : <FnosBindings />}
      </dialog>}
    </section>
  );
}
