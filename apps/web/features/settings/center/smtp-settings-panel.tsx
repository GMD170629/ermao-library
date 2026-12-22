'use client';

import { KeyRound, MailCheck, Save, ShieldCheck, Trash2 } from 'lucide-react';
import { useState } from 'react';
import { Button } from '@/components/ui/button';
import { useToast } from '@/components/ui/feedback';
import { Select } from '@/components/ui/select';
import { SettingsLoader } from '@/components/ui/settings-loader';
import { I18nText, useI18n } from '@/i18n/provider';
import { loadSmtpSettings, saveSmtpSettings, smtpUpdate, testSmtpConnection, type SmtpSettings } from '../api/smtp-settings-client';
import { emailInput } from './email-input';

const securityOptions = [
  { value: 'starttls', label: 'STARTTLS' },
  { value: 'ssl', label: 'SSL/TLS' },
  { value: 'none', label: '不加密' }
];

export function SmtpSettingsPanel() {
  return <SettingsLoader load={loadSmtpSettings} message="读取邮件设置失败">
    {(initial, signal) => <SmtpEditor initial={initial} signal={signal} />}
  </SettingsLoader>;
}

function SmtpEditor({ initial, signal }: { initial: SmtpSettings; signal: AbortSignal }) {
  const { t } = useI18n();
  const toast = useToast();
  const [smtp, setSmtp] = useState({ ...initial, password: '' });
  const [clearPassword, setClearPassword] = useState(false);
  const [busy, setBusy] = useState('');
  const loading = Boolean(busy);

  async function saveSmtp() {
    if (loading || signal.aborted) return;
    if (smtp.maxAttachmentMb !== null && (!Number.isFinite(smtp.maxAttachmentMb) || smtp.maxAttachmentMb < 1 || smtp.maxAttachmentMb > 50)) {
      toast.error(t('附件大小上限必须在 1 MB 到 50 MB 之间'));
      return;
    }
    setBusy('save-smtp');
    try {
      const saved = await saveSmtpSettings(smtpUpdate(smtp, clearPassword), signal);
      if (signal.aborted) return;
      setSmtp({ ...saved, password: '' });
      setClearPassword(false);
      toast.success(t('SMTP 设置已保存'));
    } catch (reason) {
      if (!signal.aborted) toast.error(t('保存失败'), reason instanceof Error ? reason.message : t('请稍后重试'));
    } finally {
      if (!signal.aborted) setBusy('');
    }
  }

  async function testConnection() {
    if (loading || signal.aborted) return;
    setBusy('test-smtp');
    try {
      const message = await testSmtpConnection(smtpUpdate(smtp, clearPassword), signal);
      if (!signal.aborted) toast.success(t('SMTP 测试成功'), message);
    } catch (reason) {
      if (!signal.aborted) toast.error(t('SMTP 测试失败'), reason instanceof Error ? reason.message : t('请检查服务器设置'));
    } finally {
      if (!signal.aborted) setBusy('');
    }
  }

  return (
    <section className="max-w-4xl rounded-[26px] border border-[#E2DDD7] bg-white p-5 shadow-sm shadow-stone-900/[0.03] sm:p-6">
      <div className="flex items-start gap-3">
        <span className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-[#FFF0EA] text-[#DD4729]"><MailCheck size={19} /></span>
        <div><h3 className="text-lg font-semibold text-[#292724]"><I18nText>SMTP 发件服务</I18nText></h3><p className="mt-1 text-sm leading-6 text-[#77716A]"><I18nText>支持 STARTTLS、SSL/TLS 和不加密连接。测试连接不会发送邮件。</I18nText></p></div>
      </div>
      <div className="mt-6 grid gap-5 md:grid-cols-2">
        <label className="text-sm font-medium text-[#5E5953]"><I18nText>SMTP 主机</I18nText><input disabled={loading} value={smtp.host} onChange={(event) => setSmtp({ ...smtp, host: event.target.value })} placeholder="smtp.example.com" className={emailInput} /></label>
        <label className="text-sm font-medium text-[#5E5953]"><I18nText>端口</I18nText><input disabled={loading} type="number" min={1} max={65535} value={smtp.port} onChange={(event) => setSmtp({ ...smtp, port: Number(event.target.value) })} className={emailInput} /></label>
        <div className="text-sm font-medium text-[#5E5953]">
          <div><I18nText>安全模式</I18nText></div>
          <Select
            disabled={loading}
            value={smtp.security}
            options={securityOptions}
            onChange={(security) => setSmtp({ ...smtp, security })}
            ariaLabel={t("SMTP 安全模式")}
            className="mt-2 w-full"
            triggerClassName="h-11"
          />
        </div>
        <label className="text-sm font-medium text-[#5E5953]"><I18nText>附件大小上限（MB）</I18nText><input disabled={loading} type="number" min={1} max={50} step={0.01} value={smtp.maxAttachmentMb ?? 50} onChange={(event) => setSmtp({ ...smtp, maxAttachmentMb: event.target.value ? Number(event.target.value) : null })} placeholder="50" className={emailInput} /><span className="mt-2 block text-xs leading-5 text-stone-600"><I18nText>默认 50 MB，最高 50 MB，可根据邮件服务商限制调低。</I18nText> <I18nText>邮件编码会增加传输体积，实际可发送大小仍受发件服务商限制。</I18nText></span></label>
        <label className="text-sm font-medium text-[#5E5953]"><I18nText>SMTP 用户名</I18nText><input disabled={loading} value={smtp.username} onChange={(event) => setSmtp({ ...smtp, username: event.target.value })} autoComplete="username" placeholder={t("无需认证时留空")} className={emailInput} /></label>
        <label className="text-sm font-medium text-[#5E5953]"><I18nText>SMTP 密码</I18nText><input disabled={loading || clearPassword} value={smtp.password} onChange={(event) => { setSmtp({ ...smtp, password: event.target.value }); setClearPassword(false); }} type="password" autoComplete="new-password" placeholder={smtp.passwordConfigured ? t("已配置，留空表示不修改") : t("无需认证时留空")} className={emailInput} /></label>
        <label className="text-sm font-medium text-[#5E5953]"><I18nText>发件邮箱</I18nText><input disabled={loading} value={smtp.fromEmail} onChange={(event) => setSmtp({ ...smtp, fromEmail: event.target.value })} type="email" placeholder="reader@example.com" className={emailInput} /></label>
        <label className="text-sm font-medium text-[#5E5953]"><I18nText>发件名称</I18nText><input disabled={loading} value={smtp.fromName} onChange={(event) => setSmtp({ ...smtp, fromName: event.target.value })} placeholder={t("二毛图书")} className={emailInput} /></label>
      </div>
      {smtp.passwordConfigured ? (
        <button type="button" disabled={loading} onClick={() => { setClearPassword((value) => !value); setSmtp({ ...smtp, password: '' }); }} className="mt-4 inline-flex items-center gap-2 text-sm font-medium text-[#A34A36] hover:text-[#D94322]"><Trash2 size={15} />{clearPassword ? t("取消清除 SMTP 密码") : t("保存时清除 SMTP 密码")}</button>
      ) : null}
      {smtp.security === 'none' ? <div className="mt-5 flex items-start gap-2 rounded-2xl bg-amber-50 px-4 py-3 text-sm leading-6 text-amber-700"><ShieldCheck size={17} className="mt-0.5 shrink-0" /><I18nText>当前连接不会加密，仅应在可信内网邮件服务器中使用。</I18nText></div> : null}
      <div className="mt-6 flex flex-wrap justify-end gap-3">
        <Button disabled={loading} variant="secondary" icon={KeyRound} loading={busy === 'test-smtp'} loadingText={t("测试中")} onClick={() => void testConnection()}><I18nText>测试连接</I18nText></Button>
        <Button disabled={loading} icon={Save} loading={busy === 'save-smtp'} loadingText={t("保存中")} onClick={() => void saveSmtp()}><I18nText>保存 SMTP</I18nText></Button>
      </div>
    </section>
  );
}
