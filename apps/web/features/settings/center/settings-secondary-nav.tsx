'use client';

import { Activity, ArrowLeft, BookKey, Database, Globe, Info, Mail, Plug, Sparkles, UserRound, Users } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import Link from 'next/link';
import { usePathname, useRouter, useSearchParams } from 'next/navigation';
import { useEffect, useMemo, useRef, useState, type MouseEvent, type ReactNode } from 'react';
import { cn } from '../../../components/ui/cn';
import { useAppSession } from '../../../components/layout/app-session-context';
import { useI18n as useAttributeI18n } from '@/i18n/provider';
import { backupGroup, managementGroups, managementSelection } from '../../management/navigation';
import { librarySettings, recognitionSettings, serviceSettings } from '../navigation';
import { updateStatus, useReleaseFeed } from '../../updates/public';

export type SettingsAccess = 'account' | 'system' | 'admin';
export type SettingsAuthorization = { isAdmin: boolean; canManageSystem: boolean };
export type SettingsItem = { href: string; label: string; icon: LucideIcon; access: SettingsAccess };
export type SettingsGroup = { key: string; label: string | null; items: readonly SettingsItem[] };

export const settingsGroups: readonly SettingsGroup[] = [
  {
    key: 'user',
    label: '用户设置',
    items: [
      { href: '/settings', label: '个人信息', icon: UserRound, access: 'account' },
      { href: '/settings/email', label: 'Kindle 推送', icon: Mail, access: 'account' },
      { href: '/settings/automation', label: '自动化授权', icon: BookKey, access: 'account' }
    ]
  },
  {
    key: 'management',
    label: '图书管理',
    items: managementGroups.map(({ label, icon, tabs }) => ({
      href: tabs[0].href, label, icon, access: 'system' as const
    }))
  },
  {
    key: 'system',
    label: '系统设置',
    items: [
      { href: librarySettings.folders, label: '书库设置', icon: Database, access: 'system' },
      { href: recognitionSettings.recognition, label: '识别设置', icon: Sparkles, access: 'system' },
      { href: '/settings/users', label: '用户与权限', icon: Users, access: 'admin' },
      { href: '/settings/data', label: '网络与代理', icon: Globe, access: 'system' },
      { href: serviceSettings.opds, label: '外部服务', icon: Plug, access: 'system' }
    ]
  },
  {
    key: 'maintenance',
    label: '系统维护',
    items: [
      { href: '/settings/health', label: '运行状态', icon: Activity, access: 'system' },
      { href: backupGroup.tabs[0].href, label: backupGroup.label, icon: backupGroup.icon, access: 'system' }
    ]
  },
  {
    key: 'about',
    label: null,
    items: [
      { href: '/settings/about', label: '关于', icon: Info, access: 'account' }
    ]
  }
];

export const settingsItems: readonly SettingsItem[] = settingsGroups.flatMap((group) => group.items);

export function settingsItemAllowed(
  access: SettingsAccess,
  authorization: SettingsAuthorization | null | undefined
) {
  if (access === 'account') return true;
  if (access === 'admin') return Boolean(authorization?.isAdmin);
  return Boolean(authorization?.canManageSystem);
}

export function activeSettingsItem(pathname: string) {
  if (pathname === '/settings/logs') return settingsItems.find(({ href }) => href === '/settings/health');
  const section = managementSelection(pathname);
  if (section) return settingsItems.find(({ href }) => href === section.group.tabs[0].href);
  return settingsItems.find(({ href }) => pathname === href || (href !== '/settings' && pathname.startsWith(href + '/')));
}

export function SettingsAccessGate({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  const session = useAppSession();
  const router = useRouter();
  const params = useSearchParams();
  const current = activeSettingsItem(pathname);
  const adminTab = (pathname === librarySettings.folders && params.get('tab') === 'fields') ||
    (pathname === serviceSettings.opds && params.get('tab') === 'mcp');
  const denied = current && !settingsItemAllowed(adminTab ? 'admin' : current.access, session?.authorization);

  useEffect(() => {
    if (session?.user && denied) router.replace('/forbidden');
  }, [denied, router, session?.user]);

  return denied ? null : children;
}

export function SettingsSecondaryNav({ onNavigate }: {
  onNavigate?: (event: MouseEvent<HTMLAnchorElement>, href: string) => void;
}) {
  const { t: i18nAttribute } = useAttributeI18n();
  const { state: releaseFeedState, runtime } = useReleaseFeed();
  const pathname = usePathname();
  const params = useSearchParams();
  const activeHref = activeSettingsItem(pathname)?.href;
  const activeLink = useRef<HTMLAnchorElement>(null);
  const session = useAppSession();
  const authorization = session?.authorization ?? null;
  const [pendingHref, setPendingHref] = useState<string | null>(null);
  const visibleGroups = useMemo(
    () => settingsGroups
      .map((group) => ({
        ...group,
        items: group.items.filter((item) => settingsItemAllowed(item.access, authorization))
      }))
      .filter((group) => group.items.length > 0),
    [authorization]
  );

  useEffect(() => {
    setPendingHref(null);
  }, [pathname, params]);

  useEffect(() => {
    activeLink.current?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }, [activeHref]);

  function beginNavigation(event: MouseEvent<HTMLAnchorElement>, href: string) {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    if (onNavigate) onNavigate(event, href);
    else setPendingHref(href);
  }

  return (
    <nav aria-label={i18nAttribute("设置分类")} className="space-y-5">
      {onNavigate && (
        <Link href="/" onClick={(event) => onNavigate(event, '/')} className="flex min-h-11 items-center gap-3 px-3">
          <ArrowLeft size={20} strokeWidth={1.75} aria-hidden="true" />
          {i18nAttribute('返回阅读')}
        </Link>
      )}
      <div className="space-y-5">
        {visibleGroups.map((group) => (
          <section key={group.key} aria-label={group.label ? i18nAttribute(group.label) : undefined}>
            {group.label ? <div className="mb-2 px-3 text-xs font-semibold tracking-[0.08em] text-[#938D86]">{i18nAttribute(group.label)}</div> : null}
            <div className="space-y-1">
              {group.items.map(({ href, label, icon: Icon }) => {
                const active = activeHref === href;
                const selected = pendingHref ? pendingHref === href : active;
                const hasUpdate = href === '/settings/about'
                  && releaseFeedState.status === 'ready'
                  && runtime !== null
                  && updateStatus(runtime.current_version, releaseFeedState.feed).kind === 'update-available';
                return (
                  <Link
                    key={href}
                    ref={active ? activeLink : undefined}
                    href={href}
                    prefetch={false}
                    onClick={(event) => beginNavigation(event, href)}
                    aria-current={active ? 'page' : undefined}
                    data-pending-navigation={selected && !active ? 'true' : undefined}
                    className={cn(
                      'flex min-h-11 min-w-0 items-center gap-3 rounded-xl px-3 py-2 text-[15px] font-medium transition focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#F6B7A5]',
                      selected ? 'bg-[#F9DED4] text-[#EF4D2F]' : 'text-[#34312E] hover:bg-black/[0.04]'
                    )}
                  >
                    <Icon size={20} className="shrink-0" strokeWidth={1.75} aria-hidden="true" />
                    <span className="min-w-0 break-words">{i18nAttribute(label)}</span>
                    {hasUpdate ? (
                      <>
                        <span className="ml-auto h-2.5 w-2.5 rounded-full bg-[#ED4D2D]" aria-hidden="true" />
                        <span className="sr-only">{i18nAttribute('有新版本')}</span>
                      </>
                    ) : null}
                  </Link>
                );
              })}
            </div>
          </section>
        ))}
      </div>
    </nav>
  );
}
