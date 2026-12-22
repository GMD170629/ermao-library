'use client';

import { Save, Send } from 'lucide-react';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useState } from 'react';
import { useAppSession } from '@/components/layout/app-session-context';
import { Button } from '@/components/ui/button';
import { useToast } from '@/components/ui/feedback';
import { SettingsLoader } from '@/components/ui/settings-loader';
import { I18nText, useI18n } from '@/i18n/provider';
import { loadKindleSettings, saveKindleEmail } from '../../kindle/settings';
import { serviceSettings } from '../navigation';
import { emailInput } from './email-input';
import { SettingsCenterShell } from './settings-center-shell';
import { SettingsTabs } from './settings-tabs';

const KindleSendQueuePage = dynamic(
  () => import('../../kindle/public').then((module) => module.KindleSendQueuePage),
  { loading: () => <div className="min-h-48" aria-busy="true" /> }
);

export function EmailSettingsPage() {
  const active = useSearchParams().get('tab') === 'queue' ? 'queue' : 'kindle';
  return (
    <SettingsCenterShell title="Kindle 推送" description="管理你的 Kindle 收件邮箱和个人发送记录。">
      <SettingsTabs active={active} tabs={[
        { key: 'kindle', label: 'Kindle 收件邮箱', href: '/settings/email?tab=kindle' },
        { key: 'queue', label: '发送队列', href: '/settings/email?tab=queue' }
      ]} />
      <div className="mt-6">
        {active === 'queue' ? <KindleSendQueuePage embedded /> : (
          <SettingsLoader load={loadKindleSettings} message="读取 Kindle 设置失败">
            {(initial, signal) => <KindleEditor initial={initial} signal={signal} />}
          </SettingsLoader>
        )}
      </div>
    </SettingsCenterShell>
  );
}

function KindleEditor({ initial, signal }: { initial: Awaited<ReturnType<typeof loadKindleSettings>>; signal: AbortSignal }) {
  const { t } = useI18n();
  const toast = useToast();
  const canManageSystem = useAppSession()?.authorization?.canManageSystem;
  const [kindleEmail, setKindleEmail] = useState(initial.email);
  const [loading, setLoading] = useState(false);

  async function saveKindle() {
    if (loading || signal.aborted) return;
    setLoading(true);
    try {
      const email = await saveKindleEmail(kindleEmail, signal);
      if (signal.aborted) return;
      setKindleEmail(email);
      toast.success(t('Kindle 邮箱已保存'));
    } catch (reason) {
      if (!signal.aborted) toast.error(t('保存失败'), reason instanceof Error ? reason.message : t('请稍后重试'));
    } finally {
      if (!signal.aborted) setLoading(false);
    }
  }

  return (
    <section className="max-w-3xl rounded-[26px] border border-[#E2DDD7] bg-white p-5 shadow-sm shadow-stone-900/[0.03] sm:p-6">
      <div className="flex items-start gap-3"><span className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-[#FFF0EA] text-[#DD4729]"><Send size={19} /></span><div><h3 className="text-lg font-semibold text-[#292724]"><I18nText>Kindle 收件邮箱</I18nText></h3><p className="mt-1 text-sm leading-6 text-[#77716A]"><I18nText>图书会以单个 EPUB 或 PDF 附件发送到这个地址。</I18nText></p></div></div>
      <label className="mt-6 block text-sm font-medium text-[#5E5953]"><I18nText>Kindle 邮箱</I18nText><input disabled={loading} value={kindleEmail} onChange={(event) => setKindleEmail(event.target.value)} type="email" placeholder="name_123@kindle.com" className={emailInput} /></label>
      <div className="mt-5 rounded-2xl bg-[#F8F6F3] px-4 py-3 text-sm leading-6 text-[#706A63]"><I18nText>当前发件地址：</I18nText><span className="font-medium text-[#3F3B37]">{initial.fromEmail || t("尚未配置")}</span><I18nText>。请确保该地址可以向你的 Kindle 邮箱发送个人文档。</I18nText></div>
      <div className="mt-6 flex flex-wrap items-center justify-end gap-4">
        {canManageSystem && <Link href={serviceSettings.smtp} prefetch={false} className="mr-auto text-sm font-medium text-[#B63820] hover:underline">{t('配置 SMTP 发件服务')}</Link>}
        <Button icon={Save} loading={loading} loadingText={t("保存中")} onClick={() => void saveKindle()}><I18nText>保存 Kindle 邮箱</I18nText></Button>
      </div>
    </section>
  );
}
