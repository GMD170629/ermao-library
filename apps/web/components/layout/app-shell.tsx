'use client';

import { activateOriginalPublicationUser } from '../../features/reader/public';
import { emitReaderDebug } from '../../lib/reader/debug';

import { authorDisplayLabel } from '@/types/book';

import { AccountAvatar } from '../../features/account-avatar/public';

import {
  ArrowLeft,
  BookOpen,
  ChevronRight,
  Folders,
  Grid2X2,
  Home,
  LibraryBig,
  Plus,
  Search,
  X
} from 'lucide-react';
import dynamic from 'next/dynamic';
import Image from 'next/image';
import Link from 'next/link';
import { usePathname, useRouter, useSearchParams } from 'next/navigation';
import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type FormEvent,
  type KeyboardEvent,
  type MouseEvent as ReactMouseEvent,
  type PointerEvent as ReactPointerEvent,
  type ReactNode
} from 'react';
import { buildLoginRedirectPath, isPublicAppPath, safePostLoginPath } from '../../lib/auth-routes';
import {
  installUnauthorizedFetchInterceptor,
  requestSessionRefreshIfRequired,
  UNAUTHORIZED_EVENT
} from '../../lib/auth-session';
import { withBasePath } from '../../lib/base-path';
import { PRODUCT_NAME } from '../../lib/brand';
import { privateCacheNamespace } from '../../lib/pwa/private-cache-namespace';
import { clearCurrentUserNamespace, setCurrentUserNamespace, userDevicePreferenceKey } from '../../lib/user-preferences';
import { Cover } from '../book/cover';
import { clearPrivatePwaStorage, PwaClient } from '../system/pwa-client';
import { cn } from '../ui/cn';
import { useToast } from '../ui/feedback';
import { useAudioPlayback } from '../../features/audio/audio-playback-provider';
import {
  fetchLibraryNavigationSources,
  librarySourceHref,
  type LibraryNavigationSource
} from '../../features/library/public';
import {
  fetchShelfNavigation,
  topLevelShelves,
  type ShelfNavigationItem
} from '../../features/shelves/public';
import { isSettingsItemActive, settingsGroups, settingsItemAllowed } from '../../features/settings/center/settings-secondary-nav';
import { visualTokens } from '../../generated/visual-tokens';
import {
  AppSessionProvider,
  clearCachedAppSession,
  getCachedAppSession,
  setCachedAppSession,
  type AppSessionAuthorization,
  type AppSessionUser
} from './app-session-context';
import { MOBILE_NAVIGATION_DRAWER_ID, MobileNavigationProvider } from './mobile-navigation';
import { isAppLocale } from '@/i18n/config';
import { I18nText, useI18n as useAttributeI18n, useSystemLocaleFallback } from '@/i18n/provider';

const AdminNavigation = dynamic(() => import('../../features/management/public').then((module) => module.AdminNavigation));

const primaryNavItems = [
  { href: '/', icon: Home, label: '首页' }
];

const libraryNavItems = [
  { href: '/library', icon: Grid2X2, label: '全部', translate: true, libraryId: null }
];

const shellSurfaces = {
  app: { background: visualTokens.colors.app.canvas, colorScheme: 'light', statusBarStyle: 'black-translucent' },
  reader: { background: '#FDF6EA', colorScheme: 'light', statusBarStyle: 'black-translucent' },
  login: { background: '#F8FAFC', colorScheme: 'light', statusBarStyle: 'black-translucent' },
  setup: { background: '#E8DCC7', colorScheme: 'light', statusBarStyle: 'black-translucent' },
  offline: { background: '#020617', colorScheme: 'dark', statusBarStyle: 'black-translucent' }
} satisfies Record<string, { background: string; colorScheme: 'light' | 'dark'; statusBarStyle: 'default' | 'black-translucent' }>;

type BooksPayload = {
  ok: boolean;
  data?: { books: BookSearchItem[]; total: number };
  error?: { message: string };
};

type BookSearchItem = {
  id: string;
  title: string;
  author: string | null;
  coverUrl: string;
};

type SessionStatus = 'checking' | 'authenticated' | 'unavailable' | 'redirecting';

type MePayload = {
  ok: boolean;
  data?: {
    user?: AppSessionUser;
    authorization?: AppSessionAuthorization;
  };
};

function ensureMeta(name: string) {
  const existing = document.querySelector<HTMLMetaElement>(`meta[name="${name}"]`);
  if (existing) return { meta: existing, created: false };
  const meta = document.createElement('meta');
  meta.setAttribute('name', name);
  document.head.appendChild(meta);
  return { meta, created: true };
}

function isActive(pathname: string, currentSearch: URLSearchParams, href: string) {
  const [targetPath, targetQuery = ''] = href.split('?');
  const pathMatches = targetPath === '/' ? pathname === '/' : pathname === targetPath || pathname.startsWith(`${targetPath}/`);
  if (!pathMatches) return false;

  const targetSearch = new URLSearchParams(targetQuery);
  if (targetSearch.size > 0) {
    return Array.from(targetSearch.entries()).every(([key, value]) => currentSearch.get(key) === value);
  }

  if (targetPath === '/library') {
    return pathname === '/library'
      && !currentSearch.get('status')
      && !currentSearch.get('filters');
  }
  if (targetPath === '/shelves') return !currentSearch.get('shelf') && currentSearch.get('create') !== '1';
  return true;
}

export function AppShell({ children }: { children: ReactNode }) {
  const { t: i18nAttribute, setLocale } = useAttributeI18n();
  const pathname = usePathname();
  const router = useRouter();
  const searchParams = useSearchParams();
  const [user, setUser] = useState<AppSessionUser | null>(null);
  const [authorization, setAuthorization] = useState<AppSessionAuthorization | null>(null);
  const [pendingSettingsHref, setPendingSettingsHref] = useState<string | null>(null);
  const [shelves, setShelves] = useState<ShelfNavigationItem[]>([]);
  const visibleShelves = useMemo(() => topLevelShelves(shelves), [shelves]);
  const [librarySources, setLibrarySources] = useState<LibraryNavigationSource[]>([]);
  const visibleLibraryNavItems = useMemo(() => [
    ...libraryNavItems,
    ...librarySources.map((source) => ({
      href: librarySourceHref(source),
      icon: LibraryBig,
      label: source.name,
      translate: false,
      libraryId: source.id
    }))
  ], [librarySources]);
  const [librarySearch, setLibrarySearch] = useState('');
  const [searchFocused, setSearchFocused] = useState(false);
  const [searchResult, setSearchResult] = useState<{ keyword: string; books: BookSearchItem[]; total: number } | null>(null);
  const currentSearchResult = searchResult?.keyword === librarySearch.trim() ? searchResult : null;
  const searchBooks = currentSearchResult?.books ?? [];
  const searchTotal = currentSearchResult?.total ?? 0;
  const [searchLoading, setSearchLoading] = useState(false);
  const [searchActiveIndex, setSearchActiveIndex] = useState(0);
  const [sessionStatus, setSessionStatus] = useState<SessionStatus>('checking');
  const [mobileDrawerOpen, setMobileDrawerOpen] = useState(false);
  const searchFormRef = useRef<HTMLFormElement>(null);
  const searchInputRef = useRef<HTMLInputElement>(null);
  const mobileSearchInputRef = useRef<HTMLInputElement>(null);
  const authRedirectingRef = useRef(false);
  const redirectToLoginRef = useRef<() => void>(() => undefined);
  const appMainRef = useRef<HTMLElement>(null);
  const drawerPanelRef = useRef<HTMLElement>(null);
  const drawerCloseButtonRef = useRef<HTMLButtonElement>(null);
  const drawerTriggerRef = useRef<HTMLButtonElement | null>(null);
  const drawerOpenRef = useRef(false);
  const drawerHistoryEntryRef = useRef(false);
  const drawerPendingNavigationRef = useRef<string | null>(null);
  const restoreDrawerTriggerFocusRef = useRef(true);
  const focusMobileSearchOnOpenRef = useRef(false);
  const drawerSwipeStartRef = useRef<{ x: number; y: number } | null>(null);
  const toast = useToast();
  const audioPlayback = useAudioPlayback();
  const isReader = pathname.startsWith('/reader/');
  const isSetupPage = pathname === '/setup';
  const isAuthPage = pathname === '/t' || pathname === '/login' || isSetupPage || pathname === '/forgot-password' || pathname === '/reset-password';
  const isOffline = pathname === '/offline';
  const isAdminMode = pathname === '/admin';
  const isSettingsMode = pathname.startsWith('/settings');
  const isProtectedPage = !isPublicAppPath(pathname);
  useSystemLocaleFallback(!isProtectedPage || (sessionStatus === 'authenticated' && !isAppLocale(user?.locale)));
  const currentSearchString = searchParams.toString();
  const currentSearch = useMemo(() => new URLSearchParams(currentSearchString), [currentSearchString]);
  const appSession = useMemo(() => ({ user, authorization }), [authorization, user]);
  const shellSurface = isReader
    ? shellSurfaces.reader
    : isSetupPage
      ? shellSurfaces.setup
      : isAuthPage
      ? shellSurfaces.login
      : isOffline
        ? shellSurfaces.offline
        : shellSurfaces.app;

  const finishClosingMobileDrawer = useCallback((restoreFocus: boolean) => {
    drawerOpenRef.current = false;
    restoreDrawerTriggerFocusRef.current = restoreFocus;
    setMobileDrawerOpen(false);
  }, []);

  const closeMobileDrawer = useCallback((restoreFocus = true) => {
    restoreDrawerTriggerFocusRef.current = restoreFocus;
    if (drawerHistoryEntryRef.current) {
      window.history.back();
      return;
    }
    finishClosingMobileDrawer(restoreFocus);
  }, [finishClosingMobileDrawer]);

  const openMobileDrawer = useCallback((trigger: HTMLButtonElement) => {
    if (window.matchMedia('(min-width: 1024px)').matches || drawerOpenRef.current) return;
    drawerTriggerRef.current = trigger;
    drawerOpenRef.current = true;
    restoreDrawerTriggerFocusRef.current = true;
    setMobileDrawerOpen(true);
    if (!drawerHistoryEntryRef.current) {
      const currentState = typeof window.history.state === 'object' && window.history.state !== null
        ? window.history.state as Record<string, unknown>
        : {};
      window.history.pushState({ ...currentState, shukuMobileDrawer: true }, '', window.location.href);
      drawerHistoryEntryRef.current = true;
    }
  }, []);

  const navigateFromMobileDrawer = useCallback((href: string) => {
    drawerPendingNavigationRef.current = href;
    restoreDrawerTriggerFocusRef.current = false;
    if (drawerHistoryEntryRef.current) {
      window.history.back();
      return;
    }
    finishClosingMobileDrawer(false);
    router.push(href);
  }, [finishClosingMobileDrawer, router]);

  const handleMobileDrawerLink = useCallback((event: ReactMouseEvent<HTMLAnchorElement>, href: string) => {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    navigateFromMobileDrawer(href);
  }, [navigateFromMobileDrawer]);

  const beginSettingsNavigation = useCallback((event: ReactMouseEvent<HTMLAnchorElement>, href: string) => {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    setPendingSettingsHref(href);
  }, []);

  const redirectToLogin = useCallback(() => {
    if (!isProtectedPage || authRedirectingRef.current) return;
    authRedirectingRef.current = true;
    clearCachedAppSession();
    setSessionStatus('redirecting');
    clearCurrentUserNamespace();
    void clearPrivatePwaStorage().catch(() => undefined);
    router.replace(buildLoginRedirectPath(pathname, currentSearchString));
  }, [currentSearchString, isProtectedPage, pathname, router]);

  useEffect(() => {
    redirectToLoginRef.current = redirectToLogin;
  }, [redirectToLogin]);

  useEffect(() => installUnauthorizedFetchInterceptor(), []);

  useEffect(() => {
    if (!isProtectedPage) {
      authRedirectingRef.current = false;
      return undefined;
    }
    window.addEventListener(UNAUTHORIZED_EVENT, redirectToLogin);
    return () => window.removeEventListener(UNAUTHORIZED_EVENT, redirectToLogin);
  }, [isProtectedPage, redirectToLogin]);

  useEffect(() => {
    if (!isProtectedPage) return undefined;

    const cachedSession = getCachedAppSession();
    if (cachedSession?.user) {
      setUser(cachedSession.user);
      setAuthorization(cachedSession.authorization);
      setSessionStatus('authenticated');
      if (isAppLocale(cachedSession.user.locale)) {
        setLocale(cachedSession.user.locale);
      }
    }

    let active = true;
    const controller = new AbortController();
    setSessionStatus((current) => current === 'authenticated' ? current : 'checking');
    fetch('/api/auth/me', {
      cache: 'no-store',
      credentials: 'same-origin',
      signal: controller.signal
    })
      .then(async (response) => {
        void requestSessionRefreshIfRequired(
          response.headers,
          fetch,
          controller.signal
        );
        const payload = await response.json().catch(() => null) as MePayload | null;
        if (!active) return;
        if (response.status === 401) {
          redirectToLoginRef.current();
          return;
        }
        const nextUser = response.ok && payload?.ok ? payload.data?.user : null;
        if (nextUser) {
          authRedirectingRef.current = false;
          setUser(nextUser);
          const nextAuthorization = payload?.data?.authorization ?? null;
          setAuthorization(nextAuthorization);
          setCachedAppSession({ user: nextUser, authorization: nextAuthorization });
          if (nextUser.id) {
            const nextVersion = Number(nextAuthorization?.authzVersion ?? 1);
            const previousNamespace = window.sessionStorage.getItem('shuku:session:authz-namespace');
            const nextNamespace = `${nextUser.id}:${nextVersion}`;
            if (previousNamespace && previousNamespace !== nextNamespace) {
              await clearPrivatePwaStorage();
              if (!active) return;
            }
            setCurrentUserNamespace(nextUser.id, nextVersion);
            await activateOriginalPublicationUser(privateCacheNamespace(nextUser.id, nextVersion)).catch(() => {
              emitReaderDebug('error', 'READER_ORIGINAL_STORAGE_ACTIVATION_FAILED');
            });
            if (!active) return;
            if (isAppLocale(nextUser.locale)) {
              window.localStorage.setItem(userDevicePreferenceKey('shuku.locale', nextUser.id), nextUser.locale);
              setLocale(nextUser.locale);
            }
            navigator.serviceWorker?.controller?.postMessage({
              type: 'SET_PRIVATE_CACHE_NAMESPACE',
              namespace: privateCacheNamespace(nextUser.id, nextVersion)
            });
          }
          setSessionStatus('authenticated');
        } else {
          // A network/proxy/server failure is not proof that the user signed out.
          // Let the page's normal error and offline handling remain available.
          setSessionStatus((current) => current === 'authenticated' ? current : 'unavailable');
        }
      })
      .catch((reason) => {
        if (active && !(reason instanceof DOMException && reason.name === 'AbortError')) {
          setSessionStatus((current) => current === 'authenticated' ? current : 'unavailable');
        }
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [isProtectedPage, setLocale]);

  useEffect(() => {
    if (pathname !== '/login') return undefined;
    let active = true;
    const controller = new AbortController();
    fetch('/api/auth/me', {
      cache: 'no-store',
      credentials: 'same-origin',
      signal: controller.signal
    })
      .then(async (response) => {
        const payload = await response.json().catch(() => null) as MePayload | null;
        if (!active) return;
        if (response.ok && payload?.ok && payload.data?.user) {
          router.replace(safePostLoginPath(new URLSearchParams(currentSearchString).get('next')));
        } else if (response.status === 401) {
          void clearPrivatePwaStorage().catch(() => undefined);
        }
      })
      .catch(() => undefined);
    return () => {
      active = false;
      controller.abort();
    };
  }, [currentSearchString, pathname, router]);

  useEffect(() => {
    const showingReaderGate = isReader && (sessionStatus === 'checking' || sessionStatus === 'redirecting');
    if (!shellSurface || (isReader && !showingReaderGate)) return undefined;

    const previousHtmlBackground = document.documentElement.style.backgroundColor;
    const previousBodyBackground = document.body.style.backgroundColor;
    const previousColorScheme = document.documentElement.style.colorScheme;
    const foundThemeColorMetas = Array.from(document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]'));
    const createdThemeColor = foundThemeColorMetas.length === 0 ? ensureMeta('theme-color') : null;
    const themeColorMetas = createdThemeColor ? [createdThemeColor.meta] : foundThemeColorMetas;
    const { meta: statusBarMeta, created: createdStatusBarMeta } = ensureMeta('apple-mobile-web-app-status-bar-style');
    const previousThemeColors = themeColorMetas.map((meta) => meta.content);
    const previousStatusBarStyle = statusBarMeta.content;

    function applySurface() {
      document.documentElement.style.backgroundColor = shellSurface.background;
      document.body.style.backgroundColor = shellSurface.background;
      document.documentElement.style.colorScheme = shellSurface.colorScheme;
      const currentThemeColorMetas = Array.from(document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]'));
      const targetThemeColorMetas = currentThemeColorMetas.length > 0 ? currentThemeColorMetas : [ensureMeta('theme-color').meta];
      targetThemeColorMetas.forEach((meta) => {
        if (meta.getAttribute('content') !== shellSurface.background) meta.setAttribute('content', shellSurface.background);
      });
      const currentStatusBarMeta = ensureMeta('apple-mobile-web-app-status-bar-style').meta;
      if (currentStatusBarMeta.getAttribute('content') !== shellSurface.statusBarStyle) {
        currentStatusBarMeta.setAttribute('content', shellSurface.statusBarStyle);
      }
    }

    applySurface();
    const frame = window.requestAnimationFrame(applySurface);
    const settleTimer = window.setTimeout(applySurface, 250);
    const syncTimer = window.setInterval(applySurface, 500);
    const headObserver = new MutationObserver(applySurface);
    headObserver.observe(document.head, { attributes: true, childList: true, subtree: true, attributeFilter: ['content'] });

    return () => {
      window.cancelAnimationFrame(frame);
      window.clearTimeout(settleTimer);
      window.clearInterval(syncTimer);
      headObserver.disconnect();
      document.documentElement.style.backgroundColor = previousHtmlBackground;
      document.body.style.backgroundColor = previousBodyBackground;
      document.documentElement.style.colorScheme = previousColorScheme;
      themeColorMetas.forEach((meta, index) => {
        if (createdThemeColor?.meta === meta) meta.remove();
        else meta.setAttribute('content', previousThemeColors[index]);
      });
      if (createdStatusBarMeta) statusBarMeta.remove();
      else statusBarMeta.setAttribute('content', previousStatusBarStyle);
    };
  }, [isReader, sessionStatus, shellSurface]);

  useEffect(() => {
    if (isReader || isAuthPage || isOffline || sessionStatus === 'checking' || sessionStatus === 'redirecting') return;
    let active = true;
    let librarySourcesRequest = 0;
    const controller = new AbortController();
    const refreshShelves = () => {
      fetchShelfNavigation(controller.signal)
        .then((nextShelves) => {
          if (active) setShelves(nextShelves);
        })
        .catch(() => undefined);
    };
    const refreshLibrarySources = () => {
      const request = ++librarySourcesRequest;
      fetchLibraryNavigationSources(controller.signal)
        .then((sources) => {
          if (active && request === librarySourcesRequest) setLibrarySources(sources);
        })
        .catch(() => undefined);
    };
    if (!isAdminMode) {
      fetchShelfNavigation(controller.signal).catch(() => null).then((nextShelves) => {
        if (!active) return;
        setShelves(nextShelves ?? []);
      });
      refreshLibrarySources();
      window.addEventListener('shuku:shelves-changed', refreshShelves);
      window.addEventListener('shuku:libraries-changed', refreshLibrarySources);
    }
    const refreshAccount = (event: Event) => {
      const nextUser = (event as CustomEvent<AppSessionUser | undefined>).detail;
        if (active && nextUser?.account && nextUser.name) {
          setUser((currentUser) => {
            const mergedUser = currentUser ? { ...currentUser, ...nextUser } : nextUser;
            setCachedAppSession({ user: mergedUser, authorization: getCachedAppSession()?.authorization ?? authorization });
            return mergedUser;
          });
        }
    };
    window.addEventListener('shuku:account-changed', refreshAccount);
    return () => {
      active = false;
      controller.abort();
      window.removeEventListener('shuku:shelves-changed', refreshShelves);
      window.removeEventListener('shuku:libraries-changed', refreshLibrarySources);
      window.removeEventListener('shuku:account-changed', refreshAccount);
    };
  }, [authorization, isAdminMode, isAuthPage, isOffline, isReader, sessionStatus]);

  useEffect(() => {
    setPendingSettingsHref(null);
  }, [currentSearchString, pathname]);

  useEffect(() => {
    setSearchFocused(false);
  }, [currentSearchString, pathname]);

  useEffect(() => {
    function handleHistoryChange() {
      if (!drawerHistoryEntryRef.current && !drawerOpenRef.current) return;
      drawerHistoryEntryRef.current = false;
      const pendingNavigation = drawerPendingNavigationRef.current;
      drawerPendingNavigationRef.current = null;
      finishClosingMobileDrawer(!pendingNavigation && restoreDrawerTriggerFocusRef.current);
      if (pendingNavigation) {
        window.requestAnimationFrame(() => router.push(pendingNavigation));
      }
    }

    window.addEventListener('popstate', handleHistoryChange);
    return () => window.removeEventListener('popstate', handleHistoryChange);
  }, [finishClosingMobileDrawer, router]);

  useEffect(() => {
    if (!mobileDrawerOpen) return undefined;
    const previousBodyOverflow = document.body.style.overflow;
    const previousHtmlOverscroll = document.documentElement.style.overscrollBehavior;
    document.body.style.overflow = 'hidden';
    document.documentElement.style.overscrollBehavior = 'none';
    const mainElement = appMainRef.current;
    mainElement?.setAttribute('inert', '');

    const focusFrame = window.requestAnimationFrame(() => {
      const focusSearch = focusMobileSearchOnOpenRef.current;
      focusMobileSearchOnOpenRef.current = false;
      if (focusSearch) mobileSearchInputRef.current?.focus();
      else drawerCloseButtonRef.current?.focus();
    });

    function handleDrawerKeyboard(event: globalThis.KeyboardEvent) {
      if (event.key === 'Escape') {
        event.preventDefault();
        closeMobileDrawer(true);
        return;
      }
      if (event.key !== 'Tab') return;
      const focusable = Array.from(drawerPanelRef.current?.querySelectorAll<HTMLElement>(
        'a[href], button:not([disabled]), input:not([disabled]), [tabindex]:not([tabindex="-1"])'
      ) ?? []).filter((element) => !element.hasAttribute('hidden'));
      if (focusable.length === 0) return;
      const first = focusable[0];
      const last = focusable[focusable.length - 1];
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
      }
    }

    document.addEventListener('keydown', handleDrawerKeyboard);
    return () => {
      window.cancelAnimationFrame(focusFrame);
      document.removeEventListener('keydown', handleDrawerKeyboard);
      document.body.style.overflow = previousBodyOverflow;
      document.documentElement.style.overscrollBehavior = previousHtmlOverscroll;
      mainElement?.removeAttribute('inert');
      if (restoreDrawerTriggerFocusRef.current) {
        window.requestAnimationFrame(() => drawerTriggerRef.current?.focus());
      }
    };
  }, [closeMobileDrawer, mobileDrawerOpen]);

  useEffect(() => {
    const desktopQuery = window.matchMedia('(min-width: 1024px)');
    function closeAfterDesktopTransition(event: MediaQueryListEvent) {
      if (event.matches && drawerOpenRef.current) closeMobileDrawer(false);
    }
    desktopQuery.addEventListener('change', closeAfterDesktopTransition);
    return () => desktopQuery.removeEventListener('change', closeAfterDesktopTransition);
  }, [closeMobileDrawer]);

  useEffect(() => {
    if (!searchFocused) return;
    function closeOnOutsideClick(event: MouseEvent) {
      if (!searchFormRef.current?.contains(event.target as Node)) setSearchFocused(false);
    }
    window.addEventListener('mousedown', closeOnOutsideClick);
    return () => window.removeEventListener('mousedown', closeOnOutsideClick);
  }, [searchFocused]);

  useEffect(() => {
    if (isReader || isAuthPage || isOffline) return;
    function focusSearch(event: globalThis.KeyboardEvent) {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
        event.preventDefault();
        if (window.matchMedia('(max-width: 1023px)').matches) {
          if (drawerOpenRef.current) {
            mobileSearchInputRef.current?.focus();
          } else {
            const trigger = document.querySelector<HTMLButtonElement>(`button[aria-controls="${MOBILE_NAVIGATION_DRAWER_ID}"]`);
            focusMobileSearchOnOpenRef.current = true;
            if (trigger) openMobileDrawer(trigger);
          }
        } else {
          searchInputRef.current?.focus();
          setSearchFocused(true);
        }
      }
    }
    window.addEventListener('keydown', focusSearch);
    return () => window.removeEventListener('keydown', focusSearch);
  }, [isAuthPage, isOffline, isReader, openMobileDrawer]);

  useEffect(() => {
    const keyword = librarySearch.trim();
    if (!keyword) {
      setSearchResult(null);
      setSearchLoading(false);
      setSearchActiveIndex(0);
      return;
    }
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      setSearchLoading(true);
      fetch(`/api/books?pageSize=5&visibility=active&sort=recent_read&view=search&search=${encodeURIComponent(keyword)}`, { signal: controller.signal })
        .then((response) => response.json() as Promise<BooksPayload>)
        .then((payload) => {
          if (!payload.ok) throw new Error(payload.error?.message ?? '搜索书库失败');
          if (controller.signal.aborted) return;
          setSearchResult({ keyword, books: payload.data?.books ?? [], total: payload.data?.total ?? 0 });
          setSearchActiveIndex(0);
        })
        .catch((reason) => {
          if (!controller.signal.aborted && !(reason instanceof DOMException && reason.name === 'AbortError')) {
            setSearchResult(null);
            toast.error('搜索书库失败', reason instanceof Error ? reason.message : '请稍后重试');
          }
        })
        .finally(() => {
          if (!controller.signal.aborted) setSearchLoading(false);
        });
    }, 180);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [librarySearch, toast]);

  function openLibrarySearch() {
    const keyword = librarySearch.trim();
    if (!keyword) return;
    setSearchFocused(false);
    router.push(`/library?search=${encodeURIComponent(keyword)}`);
  }

  function submitLibrarySearch(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (searchFocused) {
      const selectedBook = searchBooks[searchActiveIndex];
      if (selectedBook) {
        setSearchFocused(false);
        router.push(`/books/${selectedBook.id}`);
        return;
      }
    }
    openLibrarySearch();
  }

  function handleSearchKeyDown(event: KeyboardEvent<HTMLInputElement>) {
    if (!librarySearch.trim()) return;
    const optionCount = searchBooks.length + 1;
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      setSearchFocused(true);
      setSearchActiveIndex((current) => (current + (event.key === 'ArrowDown' ? 1 : -1) + optionCount) % optionCount);
      return;
    }
    if (event.key === 'Escape') {
      event.preventDefault();
      setSearchFocused(false);
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      const selectedBook = searchBooks[searchActiveIndex];
      if (searchFocused && selectedBook) {
        setSearchFocused(false);
        router.push(`/books/${selectedBook.id}`);
      } else {
        openLibrarySearch();
      }
    }
  }

  function submitMobileDrawerSearch(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const keyword = librarySearch.trim();
    if (!keyword) {
      mobileSearchInputRef.current?.focus();
      return;
    }
    navigateFromMobileDrawer(`/library?search=${encodeURIComponent(keyword)}`);
  }

  function handleDrawerPointerDown(event: ReactPointerEvent<HTMLElement>) {
    if (!event.isPrimary) return;
    drawerSwipeStartRef.current = { x: event.clientX, y: event.clientY };
  }

  function handleDrawerPointerUp(event: ReactPointerEvent<HTMLElement>) {
    const start = drawerSwipeStartRef.current;
    drawerSwipeStartRef.current = null;
    if (!start || !event.isPrimary) return;
    const horizontalDistance = event.clientX - start.x;
    const verticalDistance = event.clientY - start.y;
    if (horizontalDistance < -56 && Math.abs(horizontalDistance) > Math.abs(verticalDistance) * 1.2) {
      closeMobileDrawer(true);
    }
  }

  if (isProtectedPage && (sessionStatus === 'checking' || sessionStatus === 'redirecting')) {
    return (
      <div
        className="flex min-h-[100dvh] items-center justify-center px-6 text-sm text-[var(--visual-color-app-text-secondary)]"
        style={{ backgroundColor: shellSurface.background }}
        role="status"
        aria-live="polite"
      >
        <I18nText>正在验证登录状态...</I18nText></div>
    );
  }

  if (isReader || isAuthPage || isOffline) {
    return (
      <>
        {children}
        <PwaClient />
      </>
    );
  }

  return (
    <AppSessionProvider value={appSession}>
    <MobileNavigationProvider open={mobileDrawerOpen} openDrawer={openMobileDrawer}>
    <div className="shuku-app-shell min-h-screen bg-[var(--shuku-bg)] text-[var(--shuku-text)] [--shuku-sidebar-width:clamp(236px,16vw,264px)]">
      <aside className="fixed inset-y-0 left-0 z-20 hidden w-[var(--shuku-sidebar-width)] flex-col border-r border-black/[0.04] bg-[color:color-mix(in_srgb,var(--visual-color-app-navigation)_95%,transparent)] px-4 pb-5 pt-7 backdrop-blur-xl lg:flex">
        <Link href="/" className="flex shrink-0 items-center gap-3 px-3">
          <span className="h-9 w-9 overflow-hidden rounded-[9px] bg-[var(--visual-color-app-surface)] shadow-sm">
            <Image src={withBasePath('/icons/icon-192.png')} alt="" width={36} height={36} className="h-full w-full object-cover" priority />
          </span>
          <span className="min-w-0">
            <span className="block truncate text-[18px] font-semibold tracking-tight">{PRODUCT_NAME}</span>
          </span>
        </Link>

        {isSettingsMode || isAdminMode ? (
          <nav aria-label={i18nAttribute("返回主导航")} className="mt-8 space-y-1">
            <Link
              href="/"
              className="flex min-h-11 items-center gap-3 rounded-xl px-3 text-[15px] font-medium text-[var(--visual-color-app-text-primary)] transition hover:bg-black/[0.04] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]"
            >
              <ArrowLeft size={20} strokeWidth={1.75} />
              <I18nText>返回阅读</I18nText></Link>
          </nav>
        ) : null}

        {!isSettingsMode && !isAdminMode ? <form ref={searchFormRef} onSubmit={submitLibrarySearch} className="relative mt-8">
          <div className="flex h-11 items-center gap-2.5 rounded-xl bg-[var(--visual-color-app-surface)] px-3 text-[var(--visual-color-app-text-secondary)] transition focus-within:bg-[var(--visual-color-app-surface)] focus-within:shadow-sm">
            <Search size={17} className="shrink-0" strokeWidth={1.8} />
            <input
              ref={searchInputRef}
              value={librarySearch}
              onFocus={() => setSearchFocused(true)}
              onChange={(event) => {
                setLibrarySearch(event.target.value);
                setSearchFocused(true);
              }}
              onKeyDown={handleSearchKeyDown}
              className="min-w-0 flex-1 bg-transparent text-sm text-[var(--visual-color-app-text-primary)] outline-none placeholder:text-[var(--visual-color-app-text-tertiary)]"
              placeholder={i18nAttribute("搜索图书")}
              aria-label={i18nAttribute("搜索本地书库")}
              autoComplete="off"
              data-testid="top-search-input"
            />
            <kbd className="shrink-0 text-[11px] text-[var(--visual-color-app-text-tertiary)]">⌘K</kbd>
          </div>
          {searchFocused && librarySearch.trim() ? (
            <div data-testid="top-search-dropdown" className="absolute left-0 top-[calc(100%+8px)] z-40 w-full overflow-hidden rounded-2xl border border-black/[0.07] bg-[var(--visual-color-app-surface-raised)] shadow-[0_18px_55px_rgba(53,43,35,0.16)]">
              <div className="max-h-[360px] overflow-y-auto py-2">
                {searchLoading ? <div className="px-4 py-5 text-sm text-[var(--visual-color-app-text-secondary)]"><I18nText>正在搜索书库...</I18nText></div> : null}
                {!searchLoading && searchBooks.map((book, index) => (
                  <button
                    key={book.id}
                    type="button"
                    data-testid="top-search-book-result"
                    aria-current={searchActiveIndex === index ? 'true' : undefined}
                    onMouseEnter={() => setSearchActiveIndex(index)}
                    onClick={() => {
                      setSearchFocused(false);
                      router.push(`/books/${book.id}`);
                    }}
                    className={cn(
                      'flex w-full items-center gap-3 px-3 py-2.5 text-left outline-none transition',
                      searchActiveIndex === index ? 'bg-[var(--visual-color-app-accent-soft)]' : 'hover:bg-[var(--visual-color-app-navigation)] focus:bg-[var(--visual-color-app-navigation)]'
                    )}
                  >
                    <Cover book={book} size="small" className="h-14 w-10 shrink-0 rounded-md shadow-sm" small />
                    <span data-i18n-skip className="min-w-0 flex-1">
                      <span className="block truncate text-sm font-medium text-[var(--visual-color-app-text-primary)]">{book.title}</span>
                      <span className="mt-1 block truncate text-xs text-[var(--visual-color-app-text-secondary)]">{authorDisplayLabel(book.author)}</span>
                    </span>
                  </button>
                ))}
                {!searchLoading && searchBooks.length === 0 ? <div className="px-4 py-5 text-sm text-[var(--visual-color-app-text-secondary)]"><I18nText>书库中没有匹配读物</I18nText></div> : null}
              </div>
              <button
                type="button"
                data-testid="top-search-all-results"
                aria-current={searchActiveIndex === searchBooks.length ? 'true' : undefined}
                onMouseEnter={() => setSearchActiveIndex(searchBooks.length)}
                onClick={openLibrarySearch}
                className={cn(
                  'flex w-full items-center justify-between gap-3 border-t border-black/[0.06] px-4 py-3 text-left text-sm font-medium text-[var(--visual-color-app-action-accent)] outline-none transition',
                  searchActiveIndex === searchBooks.length ? 'bg-[var(--visual-color-app-accent-soft)]' : 'bg-[var(--visual-color-app-surface-raised)] hover:bg-[var(--visual-color-app-accent-softer)] focus:bg-[var(--visual-color-app-accent-softer)]'
                )}
              >
                <span className="truncate">{i18nAttribute('查看“{value0}”的全部结果', { value0: librarySearch.trim() })}</span>
                <span className="shrink-0 text-xs text-[var(--visual-color-app-text-tertiary)]">{searchTotal} <I18nText>本</I18nText></span>
              </button>
            </div>
          ) : null}
        </form> : null}

        <div className="mt-6 min-h-0 flex-1 overflow-y-auto pr-1">
          {isAdminMode ? <AdminNavigation /> : isSettingsMode ? (
            <section>
              <nav aria-label={i18nAttribute("设置分类")} className="space-y-5">
                {settingsGroups.map((group) => {
                  const items = group.items.filter((item) => settingsItemAllowed(item.access, authorization));
                  if (!items.length) return null;
                  return (
                    <section key={group.key} aria-label={group.label ? i18nAttribute(group.label) : undefined}>
                      {group.label ? <div className="mb-2 px-3 text-xs font-semibold tracking-[0.08em] text-[var(--visual-color-app-text-tertiary)]">{i18nAttribute(group.label)}</div> : null}
                      <div className="space-y-1">
                        {items.map(({ href, icon: Icon, label }) => {
                          const active = isSettingsItemActive(pathname, href);
                          const selected = pendingSettingsHref ? pendingSettingsHref === href : active;
                          return (
                            <Link
                              key={href}
                              href={href}
                              onClick={(event) => beginSettingsNavigation(event, href)}
                              aria-current={active ? 'page' : undefined}
                              data-pending-navigation={selected && !active ? 'true' : undefined}
                              className={cn(
                                'flex min-h-11 items-center gap-3 rounded-xl px-3 text-[15px] font-medium transition focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]',
                                selected ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)] hover:bg-black/[0.04]'
                              )}
                            >
                              <Icon size={20} strokeWidth={1.75} />
                              <span className="truncate">{i18nAttribute(label)}</span>
                            </Link>
                          );
                        })}
                      </div>
                    </section>
                  );
                })}
              </nav>
            </section>
          ) : <><nav className="space-y-1">
            {primaryNavItems.map(({ href, icon: Icon, label }) => (
              <Link
                key={href}
                href={href}
                className={cn(
                  'flex min-h-11 items-center gap-3 rounded-xl px-3 text-[15px] font-medium transition',
                  isActive(pathname, currentSearch, href) ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)] hover:bg-black/[0.04]'
                )}
              >
                <Icon size={20} strokeWidth={1.8} />
                {i18nAttribute(label)}
              </Link>
            ))}
          </nav>

          <section className="mt-7">
            <div className="mb-2 px-3 text-[13px] text-[var(--visual-color-app-text-tertiary)]"><I18nText>书库</I18nText></div>
            <nav className="space-y-1">
              {visibleLibraryNavItems.map(({ href, icon: Icon, label, translate, libraryId }) => (
                <Link
                  key={href}
                  href={href}
                  data-library-id={libraryId ?? undefined}
                  className={cn(
                    'flex min-h-11 items-center gap-3 rounded-xl px-3 text-[15px] font-medium transition',
                    isActive(pathname, currentSearch, href) ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)] hover:bg-black/[0.04]'
                  )}
                >
                  <Icon size={20} strokeWidth={1.75} />
                  {translate ? i18nAttribute(label) : <span data-i18n-skip className="truncate">{label}</span>}
                </Link>
              ))}
            </nav>
          </section>

          <section className="mt-7">
            <div className="mb-2 px-3 text-[13px] text-[var(--visual-color-app-text-tertiary)]"><I18nText>我的书架</I18nText></div>
            <nav className="space-y-1">
              {visibleShelves.map((shelf) => {
                const href = `/shelves?shelf=${encodeURIComponent(shelf.id)}`;
                return (
                  <Link
                    key={shelf.id}
                    href={href}
                    data-shelf-kind={shelf.kind}
                    className={cn(
                      'flex min-h-11 items-center gap-3 rounded-xl px-3 text-[15px] font-medium transition',
                      isActive(pathname, currentSearch, href) ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)] hover:bg-black/[0.04]'
                    )}
                  >
                    {shelf.kind === 'COLLECTION'
                      ? <Folders size={20} strokeWidth={1.65} aria-hidden="true" />
                      : <BookOpen size={20} strokeWidth={1.65} aria-hidden="true" />}
                    <span data-i18n-skip className="truncate">{shelf.name}</span>
                  </Link>
                );
              })}
              <Link
                href="/shelves?create=1"
                className={cn(
                  'flex min-h-11 items-center gap-3 rounded-xl px-3 text-[15px] transition',
                  isActive(pathname, currentSearch, '/shelves?create=1') ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-secondary)] hover:bg-black/[0.04]'
                )}
              >
                <Plus size={20} strokeWidth={1.7} />
                <I18nText>新建书架</I18nText></Link>
            </nav>
          </section></>}
        </div>

        <Link
          href="/settings"
          aria-label={i18nAttribute("进入账户与设置")}
          title={user?.account || i18nAttribute("账户与设置")}
          className={cn(
            'mt-3 flex min-h-[72px] w-full shrink-0 items-center gap-3 border-t border-black/[0.07] px-1 pt-3 transition focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]',
            pathname.startsWith('/settings') ? 'text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)]'
          )}
        >
          <AccountAvatar
            account={user}
            size={46}
            alt={i18nAttribute("账户头像")}
            className="h-[46px] w-[46px] shrink-0 rounded-full object-cover shadow-sm"
          />
          <span className="min-w-0 flex-1">
            <span className="block truncate text-sm font-semibold">{user?.name || i18nAttribute("二毛")}</span>
            <span className="mt-0.5 block truncate text-xs text-[var(--visual-color-app-text-tertiary)]"><I18nText>账户与设置</I18nText></span>
          </span>
          <ChevronRight size={20} strokeWidth={1.7} className="shrink-0 text-[var(--visual-color-app-text-secondary)]" aria-hidden="true" />
        </Link>
      </aside>

      <main
        ref={appMainRef}
        data-testid="app-shell-main"
        data-audio-mini-player={audioPlayback.bootstrap || audioPlayback.pendingResourceId ? 'true' : undefined}
        className="shuku-mobile-shell-main min-h-screen pb-8 lg:pl-[var(--shuku-sidebar-width)] lg:pb-0"
      >
        <div data-testid="app-shell-content" className="shuku-mobile-shell-content px-5 py-7 sm:px-7 lg:px-10 lg:py-10 xl:px-12 xl:py-12">
          <div className="shuku-content-frame">{children}</div>
        </div>
      </main>

      <div
        className="shuku-mobile-drawer-root fixed inset-0 z-[100] lg:hidden"
        data-open={mobileDrawerOpen ? 'true' : 'false'}
        aria-hidden={!mobileDrawerOpen}
      >
        <button
          type="button"
          className="shuku-mobile-drawer-scrim absolute inset-0 bg-[#241F1C]/45 backdrop-blur-[1.5px]"
          onClick={() => closeMobileDrawer(true)}
          aria-label={i18nAttribute("关闭导航菜单")}
          tabIndex={mobileDrawerOpen ? 0 : -1}
        />
        <aside
          ref={drawerPanelRef}
          id={MOBILE_NAVIGATION_DRAWER_ID}
          data-testid="mobile-navigation"
           className="shuku-mobile-drawer-panel absolute inset-y-0 left-0 flex w-[min(82vw,320px)] touch-pan-y flex-col border-r border-black/[0.055] bg-[var(--visual-color-app-navigation)] px-4 shadow-[22px_0_60px_rgba(41,31,25,0.20)]"
          role="dialog"
          aria-modal="true"
          aria-label={i18nAttribute("主导航")}
          onPointerDown={handleDrawerPointerDown}
          onPointerUp={handleDrawerPointerUp}
          onPointerCancel={() => { drawerSwipeStartRef.current = null; }}
        >
          <header className="flex shrink-0 items-center gap-3 px-1">
            <span className="h-11 w-11 shrink-0 overflow-hidden rounded-[11px] bg-[var(--visual-color-app-surface)] shadow-sm">
              <Image src={withBasePath('/icons/icon-192.png')} alt="" width={44} height={44} className="h-full w-full object-cover" priority />
            </span>
            <span className="min-w-0 flex-1 truncate text-[18px] font-semibold tracking-[-0.02em] text-[var(--visual-color-app-text-primary)]">{PRODUCT_NAME}</span>
            <button
              ref={drawerCloseButtonRef}
              type="button"
              onClick={() => closeMobileDrawer(true)}
              className="flex h-11 w-11 shrink-0 items-center justify-center rounded-[13px] border border-black/[0.075] bg-[color:color-mix(in_srgb,var(--visual-color-app-surface-raised)_45%,transparent)] text-[var(--visual-color-app-text-secondary)] transition duration-200 hover:bg-[color:color-mix(in_srgb,var(--visual-color-app-surface-raised)_80%,transparent)] hover:text-[var(--visual-color-app-text-primary)] active:scale-[0.97] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]"
              aria-label={i18nAttribute("关闭导航菜单")}
            >
              <X size={22} strokeWidth={1.7} aria-hidden="true" />
            </button>
          </header>

          {isAdminMode ? (
            <div className="mt-5 min-h-0 flex-1 overflow-y-auto overscroll-contain pr-1">
              <AdminNavigation onNavigate={handleMobileDrawerLink} />
            </div>
          ) : <>
          <form onSubmit={submitMobileDrawerSearch} className="mt-6 shrink-0">
            <label className="flex min-h-12 items-center gap-3 rounded-[14px] border border-black/[0.075] bg-[var(--visual-color-app-surface)] px-3.5 text-[var(--visual-color-app-text-secondary)] transition focus-within:border-[var(--visual-color-app-focus-ring)] focus-within:bg-[var(--visual-color-app-surface)] focus-within:ring-2 focus-within:ring-[var(--visual-color-app-focus-ring)]">
              <Search size={19} strokeWidth={1.75} className="shrink-0" aria-hidden="true" />
              <input
                ref={mobileSearchInputRef}
                value={librarySearch}
                onChange={(event) => setLibrarySearch(event.target.value)}
                className="min-w-0 flex-1 bg-transparent text-[15px] text-[var(--visual-color-app-text-primary)] outline-none placeholder:text-[var(--visual-color-app-text-tertiary)]"
                placeholder={i18nAttribute("搜索图书")}
                aria-label={i18nAttribute("搜索图书")}
                autoComplete="off"
              />
            </label>
          </form>

          <div className="mt-5 min-h-0 flex-1 overflow-y-auto overscroll-contain pr-1">
            <nav aria-label={i18nAttribute("主要页面")} className="space-y-1">
              {primaryNavItems.map(({ href, icon: Icon, label }) => (
                <Link
                  key={`${href}-drawer`}
                  href={href}
                  onClick={(event) => handleMobileDrawerLink(event, href)}
                  aria-current={isActive(pathname, currentSearch, href) ? 'page' : undefined}
                  className={cn(
                    'flex min-h-12 items-center gap-3 rounded-[14px] px-3.5 text-[15px] font-medium transition duration-200 active:scale-[0.985] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]',
                    isActive(pathname, currentSearch, href) ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)] hover:bg-black/[0.045]'
                  )}
                >
                  <Icon size={21} strokeWidth={1.75} aria-hidden="true" />
                  {i18nAttribute(label)}
                </Link>
              ))}
            </nav>

            <section className="mt-6">
              <div className="mb-2 px-3.5 text-[13px] font-medium text-[var(--visual-color-app-text-tertiary)]"><I18nText>书库</I18nText></div>
              <nav aria-label={i18nAttribute("书库")} className="space-y-1">
                {visibleLibraryNavItems.map(({ href, icon: Icon, label, translate, libraryId }) => (
                  <Link
                    key={`${href}-drawer`}
                    href={href}
                    data-library-id={libraryId ?? undefined}
                    onClick={(event) => handleMobileDrawerLink(event, href)}
                    aria-current={isActive(pathname, currentSearch, href) ? 'page' : undefined}
                    className={cn(
                      'flex min-h-12 items-center gap-3 rounded-[14px] px-3.5 text-[15px] font-medium transition duration-200 active:scale-[0.985] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]',
                      isActive(pathname, currentSearch, href) ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)] hover:bg-black/[0.045]'
                    )}
                  >
                    <Icon size={21} strokeWidth={1.75} aria-hidden="true" />
                    {translate ? i18nAttribute(label) : <span data-i18n-skip className="truncate">{label}</span>}
                  </Link>
                ))}
              </nav>
            </section>

            <section className="mt-6 border-t border-black/[0.065] pt-5">
              <div className="mb-2 px-3.5 text-[13px] font-medium text-[var(--visual-color-app-text-tertiary)]"><I18nText>我的书架</I18nText></div>
              <nav aria-label={i18nAttribute("我的书架")} className="space-y-1">
                {visibleShelves.map((shelf) => {
                  const href = `/shelves?shelf=${encodeURIComponent(shelf.id)}`;
                  return (
                    <Link
                      key={`${shelf.id}-drawer`}
                      href={href}
                      data-shelf-kind={shelf.kind}
                      onClick={(event) => handleMobileDrawerLink(event, href)}
                      aria-current={isActive(pathname, currentSearch, href) ? 'page' : undefined}
                      className={cn(
                        'flex min-h-12 items-center gap-3 rounded-[14px] px-3.5 text-[15px] font-medium transition duration-200 active:scale-[0.985] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]',
                        isActive(pathname, currentSearch, href) ? 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)] hover:bg-black/[0.045]'
                      )}
                    >
                      {shelf.kind === 'COLLECTION'
                        ? <Folders size={21} strokeWidth={1.7} aria-hidden="true" />
                        : <BookOpen size={21} strokeWidth={1.7} aria-hidden="true" />}
                      <span data-i18n-skip className="truncate">{shelf.name}</span>
                    </Link>
                  );
                })}
                <Link
                  href="/shelves?create=1"
                  onClick={(event) => handleMobileDrawerLink(event, '/shelves?create=1')}
                  className="flex min-h-12 items-center gap-3 rounded-[14px] px-3.5 text-[15px] text-[var(--visual-color-app-text-secondary)] transition duration-200 hover:bg-black/[0.045] active:scale-[0.985] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]"
                >
                  <Plus size={21} strokeWidth={1.75} aria-hidden="true" />
                  <I18nText>新建书架</I18nText></Link>
              </nav>
            </section>
          </div>
          </>}

          <Link
            href="/settings"
            onClick={(event) => handleMobileDrawerLink(event, '/settings')}
            aria-current={pathname.startsWith('/settings') ? 'page' : undefined}
            className={cn(
              'mt-3 flex min-h-[72px] shrink-0 items-center gap-3 border-t border-black/[0.07] px-1 pt-3 transition focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]',
              pathname.startsWith('/settings') ? 'text-[var(--visual-color-app-brand-accent)]' : 'text-[var(--visual-color-app-text-primary)]'
            )}
          >
            <AccountAvatar
              account={user}
              size={46}
              alt={i18nAttribute("账户头像")}
              className="h-[46px] w-[46px] shrink-0 rounded-full object-cover shadow-sm"
            />
            <span className="min-w-0 flex-1">
              <span className="block truncate text-sm font-semibold">{user?.name || i18nAttribute("二毛")}</span>
              <span className="mt-0.5 block truncate text-xs text-[var(--visual-color-app-text-tertiary)]"><I18nText>账户与设置</I18nText></span>
            </span>
            <ChevronRight size={20} strokeWidth={1.7} className="shrink-0 text-[var(--visual-color-app-text-secondary)]" aria-hidden="true" />
          </Link>
        </aside>
      </div>
      <PwaClient />
    </div>
    </MobileNavigationProvider>
    </AppSessionProvider>
  );
}
