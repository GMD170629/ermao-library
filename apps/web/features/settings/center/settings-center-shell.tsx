'use client';

import type { ReactNode } from 'react';
import { I18nText } from '../../../i18n/provider';
import { MobileNavigationTrigger } from '../../../components/layout/mobile-navigation';

export function SettingsCenterShell({
  title,
  description,
  children,
  actions
}: {
  title: string;
  description?: string;
  children: ReactNode;
  actions?: ReactNode;
}) {
  return (
    <div className="min-h-[calc(100vh-9rem)] rounded-[30px] bg-[#FCFBF9] px-1 py-3 text-[#272522] sm:px-7 sm:py-6 lg:px-9 lg:py-8">
      <div className="flex flex-wrap items-center justify-between gap-2 sm:gap-4">
        <div className="flex min-w-0 items-center gap-3 sm:gap-4">
          <MobileNavigationTrigger />
          <h1 className="text-3xl font-semibold max-sm:[&:lang(en)]:text-2xl tracking-[-0.035em] text-[#20201F] lg:text-[40px]"><I18nText>设置</I18nText></h1>
        </div>
        {actions ? <div className="flex items-center gap-2">{actions}</div> : null}
      </div>
      <section className="mt-5 min-w-0 sm:mt-9">
        <header className={description ? 'border-b border-[#DEDAD4] pb-5' : undefined}>
          <h2 className="text-2xl font-semibold tracking-[-0.025em] text-[#20201F] lg:text-[30px]"><I18nText>{title}</I18nText></h2>
          {description ? <p className="mt-2 max-w-3xl text-sm leading-6 text-[#77716A]"><I18nText>{description}</I18nText></p> : null}
        </header>
        <div className={description ? 'mt-6' : 'mt-4'}>{children}</div>
      </section>
    </div>
  );
}
