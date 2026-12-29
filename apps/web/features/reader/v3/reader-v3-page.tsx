'use client';

import { authorDisplayLabel } from '@/types/book';

import {
  inheritReaderPreferences, READER_SAFETY_RULES,
  READER_SAFETY_RULE_IDS,
  type ReaderPositionReport,
  type ReaderPreferences
} from '@shuku/reader-core';
import { ReaderActionSheet } from '../ui/reader-action-sheet';
import { AlertTriangle, BookOpen, Library, LoaderCircle, RotateCcw } from 'lucide-react';
import Image from 'next/image';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useEffect, useMemo, useReducer, useRef, useState, type CSSProperties } from 'react';
import {
  activateReaderUser,
  emitReaderDebug,
  getReaderRuntime,
  positionReportsEqual,
  type ReaderV5RemoteProgressNotice
} from '../../../lib/reader';
import { DeviceContext, usePublishSettings } from '../ui/device-settings';
import { currentReaderServerIdentity } from '../../../lib/reader/v5-storage';
import {
  READER_DEVICE_PREFERENCES_KEY,
  clearDeviceReaderPreferences,
  readDeviceReaderPreferences,
  writeDeviceReaderPreferences
} from '../../../lib/reader-device-preferences';
import { withBasePath } from '../../../lib/base-path';
import { BEFORE_PWA_UPDATE_EVENT, type BeforePwaUpdateDetail } from '../../../lib/pwa/update-coordination';
import { DEFAULT_READER_THEME, readerTextSurface, readerThemeSurfaces, resolveReaderTheme } from '../reader-theme';
import { readerBootstrapForOpening } from './original-publication/offline-reading';
import { setCurrentUserNamespace } from '../../../lib/user-preferences';
import { ReaderBootstrapError, type ReaderBootstrap } from './api';
import type { VolumeTurn } from './reader-volume-order';
import { comicPageUrl, portablePageType } from './comic-request';
import { imageBookLayout, type ImageBook } from './adapters/image-book';
import { comicPageOffset } from './adapters/comic-locator';
import { requestedPageNumber } from './direct-page-target';
import { ReaderEngineRuntime } from './reader-engine-runtime';
import { useReaderPwaSurface } from './use-reader-pwa-surface';
import { I18nText, type I18nContextValue } from '@/i18n/provider';
import { useI18n as useAttributeI18n } from '@/i18n/provider';
import type { OriginalDownloadProgress } from './original-publication/browser-publication-store';

const openingStorageKey = 'shuku:reader:opening';
const PUBLICATION_CORRUPT_POLICY_ERROR =
  READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.REFLOWABLE_REQUIRED_READING_ORDER_MARKUP].errorCode;


type OpeningContext = {
  resourceId: string;
  title: string;
  author?: string;
  coverUrl?: string;
  gradient?: string;
  rect?: { left: number; top: number; width: number; height: number } | null;
};

type PageState = {
  requestId: number;
  status: 'loading' | 'ready' | 'error' | 'locked';
  original?: ReaderBootstrap;
  canStartOver?: boolean;
  bootstrap: ReaderBootstrap | null;
  preferences: ReaderPreferences | null;
  error: string;
};

type PageAction =
  | { type: 'layout'; bootstrap: ReaderBootstrap; preferences: ReaderPreferences }
  | { type: 'load'; requestId: number }
  | { type: 'ready'; requestId: number; bootstrap: ReaderBootstrap; preferences: ReaderPreferences }
  | { type: 'error'; requestId: number; error: string; canStartOver?: boolean }
  | { type: 'locked'; requestId: number; error: string }
  | { type: 'pdf-view'; settings: ReaderPreferences['pdf'] }
  | { type: 'preferences'; preferences: ReaderPreferences; preservePdf?: boolean };

function comicBookScope(bootstrap: ReaderBootstrap) {
  return bootstrap.readerType === 'comic' ? {
    bookId: bootstrap.resource.bookId, resourceId: bootstrap.resource.id,
    direction: bootstrap.comicReadingDirection,
    resumeAtLine: Boolean(bootstrap.initialPosition && comicPageOffset(bootstrap.initialPosition) > 0),
    landscape: window.matchMedia('(orientation: landscape)').matches
  } : undefined;
}

function publicationPreferences(bootstrap: ReaderBootstrap) {
  return readDeviceReaderPreferences(bootstrap.userId, bootstrap.serverPreferences.settings, comicBookScope(bootstrap));
}

const initialPageState: PageState = { requestId: 0, status: 'loading', bootstrap: null, preferences: null, error: '' };

function pageReducer(state: PageState, action: PageAction): PageState {
  if (action.type === 'layout') {
    return { ...state, bootstrap: action.bootstrap, preferences: action.preferences };
  }
  if (action.type !== 'load' && 'requestId' in action && action.requestId !== state.requestId) return state;
  if (action.type === 'load') return { requestId: action.requestId, status: 'loading', bootstrap: null, preferences: null, error: '' };
  if (action.type === 'ready') return { ...state, status: 'ready', original: action.bootstrap, bootstrap: action.bootstrap, preferences: action.preferences, error: '' };
  if (action.type === 'error' || action.type === 'locked') return { ...state, status: action.type, error: action.error, canStartOver: action.type === 'error' && action.canStartOver };
  if (action.type === 'pdf-view') return state.preferences && state.bootstrap?.readerType === 'pdf'
    ? { ...state, preferences: { ...state.preferences, pdf: action.settings } } : state;
  return { ...state, preferences: action.preservePdf && state.preferences
    ? { ...action.preferences, pdf: state.preferences.pdf } : action.preferences };
}

function readOpeningContext(resourceId: string): OpeningContext | null {
  if (typeof window === 'undefined') return null;
  try {
    const raw = window.sessionStorage.getItem(openingStorageKey);
    if (!raw) return null;
    window.sessionStorage.removeItem(openingStorageKey);
    const value = JSON.parse(raw) as OpeningContext;
    return value.resourceId === resourceId ? value : null;
  } catch {
    return null;
  }
}

function remoteProgressLabel(
  notice: ReaderV5RemoteProgressNotice,
  formatNumber: (input: number, options?: Intl.NumberFormatOptions) => string,
  translate: I18nContextValue['t']
) {
  const presentation = notice.position.presentation;
  if (presentation.page) {
    return translate('第 {value0} 页', { value0: formatNumber(presentation.page.number) });
  }
  if (presentation.playback) {
    const seconds = Math.floor(presentation.playback.positionMillis / 1_000);
    return `${formatNumber(Math.floor(seconds / 60))}:${formatNumber(seconds % 60, { minimumIntegerDigits: 2 })}`;
  }
  return presentation.chapter?.title
    ?? `${formatNumber(presentation.displayPercent, { maximumFractionDigits: 1 })}%`;
}

function OpeningCover({ context, ready, background, color, indexProgress, originalProgress, onCancel }: {
  context: OpeningContext | null;
  ready: boolean;
  background: string;
  color: string;
  indexProgress: { completed: number; total: number; percent: number } | null;
  originalProgress: OriginalDownloadProgress | null;
  onCancel: () => void;
}) {
  const { t: i18nAttribute, formatNumber } = useAttributeI18n();
  const [visible, setVisible] = useState(true);
  const [expanded, setExpanded] = useState(false);
  const reducedMotion = typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  useEffect(() => {
    if (reducedMotion) {
      setExpanded(true);
      return undefined;
    }
    const frame = window.requestAnimationFrame(() => setExpanded(true));
    return () => window.cancelAnimationFrame(frame);
  }, [reducedMotion]);

  useEffect(() => {
    if (!ready) return undefined;
    const timer = window.setTimeout(() => setVisible(false), reducedMotion ? 0 : context ? 360 : 120);
    return () => window.clearTimeout(timer);
  }, [context, ready, reducedMotion]);

  if (!visible) return null;
  const initial = context?.rect;
  const targetWidth = Math.min(220, Math.round((typeof window === 'undefined' ? 390 : window.innerWidth) * 0.42));
  return (
    <div
      className="fixed inset-0 z-[100] flex items-center justify-center overflow-hidden transition-opacity duration-300 motion-reduce:transition-none"
      style={{
        backgroundColor: background,
        color,
        opacity: ready ? 0 : 1,
        pointerEvents: ready ? 'none' : 'auto'
      }}
      data-reader-opening-cover={ready ? 'ready' : 'loading'}
      aria-hidden={ready}
    >
      {context?.coverUrl ? (
        <Image
          src={withBasePath(context.coverUrl)}
          alt=""
          width={targetWidth}
          height={Math.round(targetWidth * 1.42)}
          unoptimized
          className="absolute rounded-lg object-cover shadow-2xl transition-all duration-500 ease-out motion-reduce:transition-none"
          style={expanded || !initial ? {
            left: `calc(50% - ${targetWidth / 2}px)`,
            top: 'calc(50% - 10rem)',
            width: targetWidth,
            height: Math.round(targetWidth * 1.42)
          } : initial}
        />
      ) : <LoaderCircle size={30} className="animate-spin motion-reduce:animate-none" />}
      <div className="absolute inset-x-6 bottom-[calc(4rem+var(--shuku-safe-area-bottom))] text-center">
        <div className="line-clamp-2 text-lg font-semibold">{context?.title ?? i18nAttribute("正在打开阅读器")}</div>
        {authorDisplayLabel(context?.author) ? <div className="mt-1 text-sm opacity-65">{authorDisplayLabel(context?.author)}</div> : null}
        {originalProgress ? (
          <div className="mx-auto mt-5 w-full max-w-sm">
            <div className="text-sm font-medium"><I18nText>正在加载阅读内容</I18nText></div>
            <div
              className="mt-3 h-2 overflow-hidden rounded-full bg-current/15"
              role="progressbar"
              aria-label={i18nAttribute("阅读内容加载进度")}
              aria-valuemin={0}
              aria-valuemax={100}
              aria-valuenow={Math.round(originalProgress.percent)}
            >
              <div className="h-full rounded-full bg-current transition-[width] duration-150" style={{ width: `${originalProgress.percent}%` }} />
            </div>
            <div className="mt-2 text-xs tabular-nums opacity-65">
              {i18nAttribute("已加载 {value0} / {value1} · {value2}%", {
                value0: formatNumber(originalProgress.loadedBytes),
                value1: formatNumber(originalProgress.totalBytes),
                value2: formatNumber(Math.round(originalProgress.percent))
              })}
            </div>
            <button type="button" onClick={onCancel} className="mt-4 min-h-11 rounded-xl bg-current/10 px-4 text-sm transition hover:bg-current/15"><I18nText>取消并返回书库</I18nText></button>
          </div>
        ) : indexProgress ? (
          <div className="mx-auto mt-5 w-full max-w-sm">
            <div className="text-sm font-medium"><I18nText>正在建立全书位置索引</I18nText></div>
            <div
              className="mt-3 h-2 overflow-hidden rounded-full bg-current/15"
              role="progressbar"
              aria-label={i18nAttribute("全书位置索引进度")}
              aria-valuemin={0}
              aria-valuemax={100}
              aria-valuenow={Math.round(indexProgress.percent)}
            >
              <div
                className="h-full rounded-full bg-current transition-[width] duration-150"
                style={{ width: `${indexProgress.percent}%` }}
              />
            </div>
            <div className="mt-2 text-xs tabular-nums opacity-65">
              {indexProgress.total > 0
                ? i18nAttribute("已处理 {value0} / {value1} 章 · {value2}%", { value0: indexProgress.completed, value1: indexProgress.total, value2: Math.round(indexProgress.percent) })
                : i18nAttribute("正在准备章节索引…")}
            </div>
            <div className="mt-1 text-xs opacity-55"><I18nText>首次打开需要完成一次，之后将直接进入阅读。</I18nText></div>
          </div>
        ) : (
          <div className="mx-auto mt-5 w-full max-w-sm">
            <div className="text-sm font-medium"><I18nText>正在加载阅读内容</I18nText></div>
            <button type="button" onClick={onCancel} className="mt-4 min-h-11 rounded-xl bg-current/10 px-4 text-sm transition hover:bg-current/15"><I18nText>取消并返回书库</I18nText></button>
          </div>
        )}
      </div>
    </div>
  );
}

async function prepareOpening(resourceId: string, signal: AbortSignal, requestedChapterKey: string | null, requestedPage: string | null, password?: string, turn?: VolumeTurn, warmed?: Promise<ReaderBootstrap | undefined>) {
  const runtime = getReaderRuntime();
  let bootstrap = await warmed ?? await readerBootstrapForOpening(resourceId, signal, password);
  signal.throwIfAborted();
  if (turn) {
    bootstrap = { ...bootstrap, volumeTurn: turn, initialLocation: null, initialPosition: null, progressPercent: turn.edge === 'end' ? 100 : 0 };
    if (bootstrap.readerType === 'comic') {
      requestedPage = String(turn.edge === 'end' ? bootstrap.pages.at(-1)?.pageIndex : bootstrap.pages[0]?.pageIndex);
      if (!bootstrap.pages.length) throw new Error('COMIC_OPEN_FAILED');
    }
  }
  let hasDirectTarget = Boolean(turn);
  if (bootstrap.readerType === 'reflowable' && requestedChapterKey) {
    bootstrap = { ...bootstrap, requestedChapterKey, initialLocation: null, initialPosition: null };
    hasDirectTarget = true;
  } else if (bootstrap.readerType === 'comic' && requestedPage) {
    const pageIndex = Number(requestedPage);
    const pageExists = Number.isInteger(pageIndex) && bootstrap.pages.some((page) => page.pageIndex === pageIndex);
    if (pageExists) {
      const pageOrder = bootstrap.pages.findIndex((page) => page.pageIndex === pageIndex);
      const progression = bootstrap.pages.length > 1 ? pageOrder / (bootstrap.pages.length - 1) : 0;
      bootstrap = {
        ...bootstrap,
        initialLocation: { kind: 'comic', resourceId: bootstrap.resource.id, pageIndex },
        initialPosition: null,
        progressPercent: Math.round(progression * 100)
      };
      hasDirectTarget = true;
    } else {
        emitReaderDebug('warning', '已忽略不属于当前漫画资源的书签页码', { requestedPage });
    }
  } else if (bootstrap.readerType === 'pdf' && requestedPage !== null) {
    const pageNumber = requestedPageNumber(requestedPage, null);
    if (pageNumber !== null) {
      bootstrap = {
        ...bootstrap,
        initialLocation: { kind: 'pdf', pageIndex: pageNumber - 1, pageProgression: 0 },
        initialPosition: null
      };
      hasDirectTarget = true;
    } else {
      throw new ReaderBootstrapError('LOCATION_RESTORE_FAILED', 'LOCATION_RESTORE_FAILED');
    }
  }
  const startupResume = await runtime.progress.resolveStartupProgress({
    identity: {
      serverIdentity: currentReaderServerIdentity(),
      userId: bootstrap.userId,
      bookId: bootstrap.book.id,
      resourceId: bootstrap.resource.id
    },
    offline: bootstrap.offlineAuthorizationVersion !== undefined,
    offlineCopy: bootstrap.offlineCopy,
    hasDirectTarget,
    directPosition: hasDirectTarget ? bootstrap.initialPosition : null,
    serverSnapshot: bootstrap.serverProgressSnapshot,
    signal: signal
  });
  signal.throwIfAborted();
  bootstrap = { ...bootstrap, serverProgressSnapshot: startupResume.serverSnapshot };
  if (!hasDirectTarget) {
    bootstrap = {
      ...bootstrap,
      initialLocation: null,
      initialPosition: startupResume.position,
      progressPercent: startupResume.position?.presentation.displayPercent ?? 0
    };
    if (startupResume.position) {
      emitReaderDebug('info', startupResume.source === 'local-pending'
        ? '启动时恢复尚未上传的本机阅读位置'
        : '启动时恢复服务端阅读位置', {
        resourceId: bootstrap.resource.id,
        source: startupResume.source
      });
    }
  }
  return bootstrap;
}

// A user approaching the end may warm exactly one authorized first page.
// No reader session, progress write or full-volume download is started here.
function warmComic(current: ReaderBootstrap, id: string, variant: string) {
  const controller = new AbortController();
  const { signal } = controller;
  const opening = readerBootstrapForOpening(id, signal).then(async (book) => {
    if (book.userId !== current.userId || book.book.id !== current.book.id || book.resource.id !== id ||
        book.source.kind !== 'comic' || !book.comicRevision) return;
    const page = book.pages[0];
    if (!page || page.safetyError || book.offlineCopy || book.offlineComic?.snapshot().saved) return book;
    const url = comicPageUrl(book.source.comicPageUrlTemplate, page.pageIndex, variant, book.comicRevision)
      + (portablePageType(page.mimeType) ? '&portable=true' : '');
    const request = book.comicRequest ?? fetch;
    let first: Response | undefined = await request(url, { credentials: 'same-origin', signal, priority: 'low' });
    signal.throwIfAborted();
    if (!first.ok) return book;
    return { ...book, comicRequest: async (target: string, init: RequestInit) => {
      init.signal?.throwIfAborted();
      if (target !== url || !first) return request(target, init);
      const ready = first;
      first = undefined;
      return ready;
    } };
  }).catch((error) => {
    if (!signal.aborted) emitReaderDebug('warning', 'READER_VOLUME_PRELOAD_FAILED', { error });
    return undefined;
  });
  return { id, opening, controller };
}

type VolumeOpening = { id: string; bootstrap: ReaderBootstrap | null; preferences?: ReaderPreferences; turn?: VolumeTurn };
const ignore = () => undefined;

export function ReaderV5Page({ resourceId }: { resourceId: string }) {
  const { t: translate, formatDateTime, formatNumber } = useAttributeI18n();
  const router = useRouter();
  const searchParams = useSearchParams();
  const requestedChapterKey = searchParams.get('chapterKey');
  const requestedPage = searchParams.get('page');
  const [state, dispatch] = useReducer(pageReducer, initialPageState);
  const [candidate, setCandidate] = useState<VolumeOpening | null>(null);
  const [switchError, setSwitchError] = useState(false);
  const [volumeProgress, setVolumeProgress] = useState<OriginalDownloadProgress | null>(null);
  const switchRequest = useRef<AbortController | null>(null);
  const warm = useRef<ReturnType<typeof warmComic> | undefined>(undefined);
  const arrival = useRef<{ book: ReaderBootstrap; position: ReaderPositionReport } | null>(null);
  const switched = useRef<{ source: string; target: string } | null>(null);
  const [retry, setRetry] = useState(0);
  const archiveKey = useRef<{ id: string; value: string } | null>(null);
  const [readerReady, setReaderReady] = useState(false);
  const [indexProgress, setIndexProgress] = useState<{ completed: number; total: number; percent: number } | null>(null);
  const [originalProgress, setOriginalProgress] = useState<OriginalDownloadProgress | null>(null);
  const [storageError, setStorageError] = useState('');
  const [remoteNotice, setRemoteNotice] = useState<ReaderV5RemoteProgressNotice | null>(null);
  const [exploring, setExploring] = useState(false);
  const [externalNavigation, setExternalNavigation] = useState<{ id: number; position: ReaderPositionReport } | null>(null);
  const remoteNavigationInFlightRef = useRef(false);
  const [systemDark, setSystemDark] = useState(false);
  const [openingContext] = useState<OpeningContext | null>(() => readOpeningContext(resourceId));
  const requestSequenceRef = useRef(0);
  const pendingLocationWriteRef = useRef<Promise<unknown>>(Promise.resolve());
  const currentPositionRef = useRef<ReaderPositionReport | null>(null);
  const imageBookRef = useRef<ImageBook | null>(null);
  const changeLayout = (book: ImageBook | null, position: ReaderPositionReport | null) => {
    const original = state.original;
    if (!original) { book?.release(); return; }
    const current = currentPositionRef.current ?? position;
    const next = imageBookLayout(original, book, current);
    // Keep the exact image and reading line until the ebook actually moves.
    // Its first settled viewport can include several images at once.
    currentPositionRef.current = current;
    imageBookRef.current?.release();
    imageBookRef.current = book;
    setReaderReady(false);
    setStorageError('');
    dispatch({ type: 'layout', bootstrap: next, preferences: publicationPreferences(next) });
  };
  const runtime = getReaderRuntime();
  const effectivePreferences = useMemo(() => state.preferences
    ? {
        ...state.preferences,
        appearance: {
          ...state.preferences.appearance,
          theme: resolveReaderTheme(
            state.preferences.appearance.theme,
            state.preferences.appearance.themeMode,
            systemDark,
            state.bootstrap?.readerType === 'reflowable' ? state.preferences.epub.personal : undefined
          )
        }
      }
    : null, [state.preferences, state.bootstrap?.readerType, systemDark]);
  const activeTheme = state.status === 'error'
    ? 'night'
    : effectivePreferences?.appearance.theme ?? DEFAULT_READER_THEME;
  const activeSurface = state.bootstrap?.readerType === 'reflowable' && effectivePreferences
    ? readerTextSurface(activeTheme, effectivePreferences.epub.personal) : readerThemeSurfaces[activeTheme];
  useReaderPwaSurface(activeSurface);

  useEffect(() => {
    const query = window.matchMedia('(prefers-color-scheme: dark)');
    const update = () => setSystemDark(query.matches);
    update();
    query.addEventListener('change', update);
    return () => query.removeEventListener('change', update);
  }, []);

  const readerHref = useCallback((nextResourceId: string, pageIndex?: number) => {
    const query = new URLSearchParams();
    if (pageIndex !== undefined && pageIndex >= 0) query.set('page', String(pageIndex));
    return `/reader/${nextResourceId}${query.size ? `?${query}` : ''}`;
  }, []);

  useEffect(() => {
    // The App Router keeps this component mounted during an in-reader volume swap.
    // A path-only replaceState must not start a second opening or reset the viewport.
    if (switched.current?.source === resourceId && location.pathname.endsWith('/' + encodeURIComponent(switched.current.target))) return;
    switched.current = null;
    const requestId = requestSequenceRef.current + 1;
    requestSequenceRef.current = requestId;
    const controller = new AbortController();
    setReaderReady(false);
    setIndexProgress(null);
    setStorageError('');
    setRemoteNotice(null);
    dispatch({ type: 'load', requestId });

    void (async () => {
      if (archiveKey.current?.id !== resourceId) archiveKey.current = null;
      const bootstrap = await prepareOpening(resourceId, controller.signal, requestedChapterKey, requestedPage, archiveKey.current?.value);
      if (controller.signal.aborted || requestId !== requestSequenceRef.current) return;
      const preferences = publicationPreferences(bootstrap);
      if (controller.signal.aborted) return;
      if (bootstrap.offlineAuthorizationVersion !== undefined) setCurrentUserNamespace(bootstrap.userId, bootstrap.offlineAuthorizationVersion);
      activateReaderUser(bootstrap.userId);
      emitReaderDebug('info', 'Reader v5 启动完成', {
        resourceId: bootstrap.resource.id,
        bookId: bootstrap.book.id,
        preferences: 'device-default'
      });
      dispatch({ type: 'ready', requestId, bootstrap, preferences });
    })().catch((reason) => {
      if (controller.signal.aborted) return;
      if (reason instanceof ReaderBootstrapError &&
          (reason.code === 'COMIC_PASSWORD_REQUIRED' || reason.code === 'COMIC_PASSWORD_INVALID')) {
        archiveKey.current = null;
        dispatch({ type: 'locked', requestId, error: reason.code === 'COMIC_PASSWORD_INVALID' ? translate('密码不正确，请重试') : '' });
        return;
      }
      if (reason instanceof ReaderBootstrapError && reason.code === 'LOCATION_RESTORE_FAILED') {
        dispatch({ type: 'error', requestId, error: translate('无法恢复上次的阅读位置。原进度已保留，请重试。'), canStartOver: true });
        return;
      }
      const bootstrapMessage = reason instanceof ReaderBootstrapError
        ? ({
            OFFLINE_UNAVAILABLE: '本机没有完整的原文件，请联网后重新打开。',
            RESOURCE_FORMAT_UNSUPPORTED: '当前文件格式尚未开放阅读支持',
            READER_FORMAT_MORPHOLOGY_MISMATCH: '文件格式与阅读器类型不匹配',
            ORIGINAL_DESCRIPTOR_INVALID: '原文件下载信息无效。',
            ORIGINAL_DESCRIPTOR_FORMAT_MISMATCH: '原文件格式与媒体类型不匹配。',
            PUBLICATION_PROCESSING: '内容仍在准备中，请稍后重试',
            [PUBLICATION_CORRUPT_POLICY_ERROR]: '文件已损坏，无法打开',
            PUBLICATION_DRM: '受 DRM 保护的文件无法打开',
            PUBLICATION_FAILED: '内容准备失败，请重新导入'
          } as const)[reason.code]
        : undefined;
      dispatch({ type: 'error', requestId, error: bootstrapMessage ? translate(bootstrapMessage) : reason instanceof Error ? reason.message : translate('读取阅读器启动信息失败') });
    });

    return () => controller.abort();
  }, [requestedChapterKey, requestedPage, retry, runtime.progress, runtime.storage, translate, resourceId]);

  const cancelSwitch = useCallback(() => {
    switchRequest.current?.abort();
    switchRequest.current = null;
    setCandidate(null);
    setVolumeProgress(null);
    setSwitchError(false);
  }, []);
  useEffect(() => {
    const clear = () => {
      warm.current?.controller.abort();
      warm.current = undefined;
      cancelSwitch();
    };
    window.addEventListener('shuku:private-data-clearing', clear);
    return () => {
      warm.current?.controller.abort();
      switchRequest.current?.abort();
      window.removeEventListener('shuku:private-data-clearing', clear);
    };
  }, [cancelSwitch, resourceId]);

  const selectResource = useCallback((nextId: string, pageIndex?: number, chapterKey?: string, turn?: VolumeTurn) => {
    const current = state.bootstrap;
    if (!current || current.resource.id === nextId) return;
    const entry = current.availableResources.find((row) => row.id === nextId && row.bookId === current.book.id);
    if (!entry) return;
    if (turn && (switchRequest.current || entry.readerType !== current.readerType)) return;
    if (!turn && (current.readerType !== 'reflowable' || entry.readerType !== 'reflowable')) {
      router.push(readerHref(nextId, pageIndex));
      return;
    }
    cancelSwitch();
    const firstPage = warm.current?.id === nextId && turn?.edge === 'start' ? warm.current : undefined;
    if (!firstPage) warm.current?.controller.abort();
    warm.current = undefined;
    const controller = firstPage?.controller ?? new AbortController();
    switchRequest.current = controller;
    setCandidate({ id: nextId, bootstrap: null, turn });
    // Drain the previous volume's debounced position locally. Do not wait on
    // the network, or allow the first position in the next volume to replace it.
    void Promise.all([
      prepareOpening(nextId, controller.signal, chapterKey ?? null, null, undefined, turn, firstPage?.opening),
      runtime.progress.commitPendingInputs()
    ]).then(([next]) => {
      if (controller.signal.aborted) return;
      if (next.userId !== current.userId || next.book.id !== current.book.id || next.resource.id !== nextId || next.readerType !== current.readerType) {
        throw new Error('READER_BOOTSTRAP_IDENTITY_MISMATCH');
      }
      // Explicit book preferences still win over the direction declared by the incoming archive.
      setCandidate({ id: nextId, bootstrap: next, turn,
        preferences: next.readerType === 'comic' ? publicationPreferences(next) : undefined });
    }).catch((error) => {
      if (controller.signal.aborted) return;
      emitReaderDebug('warning', 'READER_VOLUME_OPEN_FAILED', { cause: error instanceof Error ? error.message : 'invalid' });
      cancelSwitch();
      setSwitchError(!turn);
    });
  }, [cancelSwitch, readerHref, router, runtime.progress, state.bootstrap]);

  useEffect(() => {
    if (!candidate?.turn) return;
    const listeners = new AbortController();
    const options = { signal: listeners.signal, capture: true };
    window.addEventListener('pointerdown', cancelSwitch, options);
    window.addEventListener('keydown', cancelSwitch, options);
    window.addEventListener('pagehide', cancelSwitch, options);
    document.addEventListener('visibilitychange', cancelSwitch, options);
    return () => listeners.abort();
  }, [candidate?.turn, cancelSwitch]);

  const finishSwitch = useCallback((next: ReaderBootstrap, success: boolean, position?: ReaderPositionReport | null) => {
    if (candidate?.bootstrap !== next || !switchRequest.current || switchRequest.current.signal.aborted) return;
    cancelSwitch();
    if (!success || !state.preferences) { setSwitchError(!candidate.turn); return; }
    arrival.current = candidate.turn && position ? { book: next, position } : null;
    switched.current = { source: resourceId, target: next.resource.id };
    window.history.replaceState(null, '', withBasePath('/reader/' + encodeURIComponent(next.resource.id)));
    setRemoteNotice(null);
    setExploring(false);
    setExternalNavigation(null);
    remoteNavigationInFlightRef.current = false;
    setStorageError('');
    dispatch({ type: 'ready', requestId: state.requestId, bootstrap: next, preferences: candidate.preferences ?? state.preferences });
  }, [cancelSwitch, candidate, resourceId, state.preferences, state.requestId]);

  const handlePdfViewChange = useCallback((settings: ReaderPreferences['pdf']) => dispatch({ type: 'pdf-view', settings }), []);
  const savePreferences = useCallback((preferences: ReaderPreferences) => {
    const bootstrap = state.bootstrap;
    if (!bootstrap) return false;
    try {
      // PDF geometry is local to this asset revision. Never leak a zoom or crop
      // selected for one resource into the defaults for other books.
      const defaults = bootstrap.readerType === 'pdf'
        ? readDeviceReaderPreferences(bootstrap.userId, bootstrap.serverPreferences.settings) : null;
      const global = defaults ? { ...preferences, pdf: defaults.pdf } : preferences;
      if (!defaults || JSON.stringify(global) !== JSON.stringify(defaults)) {
        writeDeviceReaderPreferences(bootstrap.userId, global, comicBookScope(bootstrap), bootstrap.serverPreferences.settings);
      }
      dispatch({ type: 'preferences', preferences });
      setStorageError('');
      return true;
    } catch (reason) {
      setStorageError(reason instanceof Error ? reason.message : '本机阅读设置保存失败');
      return false;
    }
  }, [state.bootstrap]);

  useEffect(() => {
    const unsubscribe = runtime.progress.subscribeRemoteProgress((changedResourceId, notice) => {
      if (changedResourceId === state.bootstrap?.resource.id) setRemoteNotice(notice);
    });
    return () => { unsubscribe(); };
  }, [runtime.progress, state.bootstrap?.resource.id]);

  useEffect(() => {
    const bootstrap = state.original;
    if (!bootstrap) return undefined;
    let active = true;
    void runtime.storage.getClientId().then((clientId) => {
      if (!active) return;
      currentPositionRef.current = bootstrap.initialPosition;
      runtime.progress.beginSession(
        bootstrap.resource.id,
        clientId,
        bootstrap.serverProgressSnapshot,
        bootstrap.initialPosition
      );
      const entered = arrival.current;
      if (entered?.book === bootstrap) {
        arrival.current = null;
        currentPositionRef.current = entered.position;
        pendingLocationWriteRef.current = runtime.progress.saveNow({
          serverIdentity: currentReaderServerIdentity(), userId: bootstrap.userId, bookId: bootstrap.book.id,
          resourceId: bootstrap.resource.id, position: entered.position
        }).catch((reason) => {
          if (active) setStorageError(reason instanceof Error ? reason.message : '阅读进度无法写入本机');
        });
      }
    });
    return () => {
      active = false;
      imageBookRef.current?.release();
      imageBookRef.current = null;
      warm.current?.controller.abort();
      warm.current = undefined;
      bootstrap.offlineComic?.cancel();
      runtime.progress.endSession(bootstrap.resource.id);
    };
  }, [runtime.progress, runtime.storage, state.original]);

  useEffect(() => {
    const bootstrap = state.bootstrap;
    if (!bootstrap || !readerReady) return undefined;
    const check = () => { void runtime.progress.checkRemoteProgress(bootstrap.resource.id).catch(() => undefined); };
    if (bootstrap.offlineAuthorizationVersion === undefined) check();
    const onVisibility = () => {
      if (document.visibilityState === 'visible') check();
      else {
        warm.current?.controller.abort();
        warm.current = undefined;
      }
    };
    window.addEventListener('online', check);
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      window.removeEventListener('online', check);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [readerReady, runtime.progress, state.bootstrap]);

  const resetPreferences = useCallback(async () => {
    const bootstrap = state.bootstrap;
    if (!bootstrap) return;
    try {
      clearDeviceReaderPreferences(bootstrap.userId, bootstrap.serverPreferences.settings, comicBookScope(bootstrap), bootstrap.readerType);
      const preferences = publicationPreferences(bootstrap);
      if (bootstrap.readerType === 'pdf') preferences.pdf = inheritReaderPreferences(bootstrap.serverPreferences.settings).pdf;
      dispatch({ type: 'preferences', preferences });
      setStorageError('');
    } catch (reason) {
      setStorageError(reason instanceof Error ? reason.message : '恢复阅读默认设置失败');
    }
  }, [state.bootstrap]);

  useEffect(() => {
    const bootstrap = state.bootstrap;
    if (!bootstrap) return undefined;
    const refresh = () => dispatch({
      type: 'preferences',
      preferences: publicationPreferences(bootstrap),
      preservePdf: bootstrap.readerType === 'pdf'
    });
    const handleStorage = (event: StorageEvent) => {
      if (event.key?.includes(READER_DEVICE_PREFERENCES_KEY)) refresh();
    };
    const orientation = bootstrap.readerType === 'comic' ? window.matchMedia('(orientation: landscape)') : null;
    orientation?.addEventListener('change', refresh);
    window.addEventListener('storage', handleStorage);
    window.addEventListener('shuku:reader-device-preferences-changed', refresh);
    return () => {
      orientation?.removeEventListener('change', refresh);
      window.removeEventListener('storage', handleStorage);
      window.removeEventListener('shuku:reader-device-preferences-changed', refresh);
    };
  }, [state.bootstrap]);

  const saveLocation = useCallback((position: ReaderPositionReport, subsequent?: string) => {
    const bootstrap = state.bootstrap;
    if (!bootstrap || !position) return;
    const previousPosition = currentPositionRef.current;
    currentPositionRef.current = position;
    if (remoteNavigationInFlightRef.current) return;
    if (previousPosition && positionReportsEqual(previousPosition, position)) return;
    const input = {
      serverIdentity: currentReaderServerIdentity(),
      userId: bootstrap.userId,
      bookId: bootstrap.book.id,
      resourceId: bootstrap.resource.id,
      position
    };
    if (subsequent !== warm.current?.id) {
      warm.current?.controller.abort();
      warm.current = subsequent && state.preferences
        ? warmComic(bootstrap, subsequent, state.preferences.comic.imageVariant) : undefined;
    }
    const offlinePageTurn = bootstrap.offlineCopy && previousPosition?.locator.href !== position.locator.href;
    const write = (offlinePageTurn ? runtime.progress.saveNow(input) : runtime.progress.enqueue(input)).catch((reason) => {
      setStorageError(reason instanceof Error ? reason.message : '阅读进度无法写入本机');
    });
    pendingLocationWriteRef.current = write;
  }, [runtime.progress, state.bootstrap, state.preferences]);

  const jumpToRemoteProgress = useCallback(() => {
    const bootstrap = state.bootstrap;
    const notice = remoteNotice;
    if (!bootstrap || !notice) return;
    remoteNavigationInFlightRef.current = true;
    setExternalNavigation((current) => ({ id: (current?.id ?? 0) + 1, position: notice.position }));
  }, [remoteNotice, state.bootstrap]);

  const handleExternalNavigationResult = useCallback((id: number, accepted: boolean) => {
    if (externalNavigation?.id !== id) return;
    const bootstrap = state.bootstrap;
    setExternalNavigation(null);
    remoteNavigationInFlightRef.current = false;
    if (!accepted || !bootstrap) {
      setStorageError(translate('无法跳转到另一设备的阅读位置'));
      return;
    }
    const notice = remoteNotice;
    if (!notice) return;
    currentPositionRef.current = notice.position;
    void runtime.progress.acceptRemoteProgress({
      serverIdentity: currentReaderServerIdentity(),
      userId: bootstrap.userId,
      bookId: bootstrap.book.id,
      resourceId: bootstrap.resource.id
    }, notice).catch(() => undefined);
  }, [externalNavigation, remoteNotice, runtime.progress, state.bootstrap, translate]);

  useEffect(() => {
    const handleBeforePwaUpdate = (event: Event) => {
      const detail = (event as CustomEvent<BeforePwaUpdateDetail>).detail;
      if (!detail?.waitUntil) return;
      detail.waitUntil(
        pendingLocationWriteRef.current.then(() => runtime.progress.flushNow())
      );
    };
    window.addEventListener(BEFORE_PWA_UPDATE_EVENT, handleBeforePwaUpdate);
    return () => window.removeEventListener(BEFORE_PWA_UPDATE_EVENT, handleBeforePwaUpdate);
  }, [runtime.progress]);

  const bootstrap = state.bootstrap;
  const preferences = state.preferences;
  const clientId = useCallback(() => runtime.storage.getClientId(), [runtime.storage]);
  const device = bootstrap && preferences
    ? { commonOnly: bootstrap.readerType !== 'reflowable', clientId, userId: bootstrap.userId, preferences, save: savePreferences } : null;
  usePublishSettings(device);
  if (state.status === 'locked') {
    return (
      <main data-reader-shell="v3" data-reader-theme={activeTheme} className="fixed inset-0 z-50"
        style={{ background: activeSurface.background, color: activeSurface.panelText,
          '--reader-action-surface': activeSurface.panel, '--shuku-reader-accent': activeSurface.accent } as CSSProperties}>
        <ReaderActionSheet kind="password" title={translate('压缩包密码')} close={() => router.push('/library')}>
          <form className="overflow-auto p-4 sm:p-5" data-pwa-scroll="true"
            onSubmit={event => {
              event.preventDefault();
              const value = new FormData(event.currentTarget).get('password');
              if (typeof value === 'string' && value) {
                archiveKey.current = { id: resourceId, value };
                setRetry(previous => previous + 1);
              }
            }}>
            <input id="comic-password" aria-label={translate('压缩包密码')} data-reader-focus name="password" type="password" autoComplete="off" required
              className="shuku-reader-control-border min-h-11 w-full rounded-xl border bg-transparent px-3 text-base"
              aria-invalid={Boolean(state.error)} aria-describedby="comic-password-message" />
            <p id="comic-password-message" aria-live="polite" className="mt-2 text-sm opacity-80">
              {state.error || translate('请输入密码以打开这卷漫画。')}
            </p>
            <div className="reader-action-row mt-5">
              <button type="button" onClick={() => router.push('/library')}><Library/><I18nText>返回书库</I18nText></button>
              <button type="submit"><BookOpen/><I18nText>打开漫画</I18nText></button>
            </div>
          </form>
        </ReaderActionSheet>
      </main>
    );
  }

  if (state.status === 'error') {
    return (
      <div className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950 p-6 text-center text-white">
        <div className="w-full max-w-sm rounded-2xl border border-white/10 bg-white/5 p-6">
          <AlertTriangle className="mx-auto text-amber-300" size={30} />
          <div className="mt-4 text-lg font-semibold"><I18nText>阅读器无法启动</I18nText></div>
          <p className="mt-2 text-sm text-slate-300">{state.error}</p>
          <div className="reader-action-row mt-5 [--shuku-reader-accent:white] [--visual-reader-text-primary:white]">
            <button type="button" onClick={() => router.push('/library')}><Library/><I18nText>返回书库</I18nText></button>
            {state.canStartOver && <button type="button" onClick={() => router.replace(readerHref(resourceId, 1))}><BookOpen/><I18nText>从头阅读</I18nText></button>}
            <button type="button" onClick={() => setRetry((value) => value + 1)}><RotateCcw/><I18nText>重试</I18nText></button>
          </div>
        </div>
      </div>
    );
  }

  return (
    <>
      {bootstrap && preferences && effectivePreferences ? (
        [bootstrap, ...(candidate?.bootstrap ? [candidate.bootstrap] : [])].map((entry) => {
          const preparing = entry !== bootstrap;
          return <div key={entry.resource.id + '-' + retry} aria-hidden={preparing || undefined}
            className={preparing ? 'pointer-events-none fixed inset-0 -z-10 opacity-0' : 'contents'}>
            <DeviceContext.Provider value={device}>
            <ReaderEngineRuntime
              key={entry.readerType}
              onChangeLayout={preparing ? undefined : changeLayout}
              bootstrap={entry}
              preferences={preparing ? candidate?.preferences ?? preferences : preferences}
              effectivePreferences={preparing && candidate?.preferences
                ? { ...effectivePreferences, comic: candidate.preferences.comic } : effectivePreferences}
              onPreferencesChange={preparing ? ignore : savePreferences}
              onResetPreferences={resetPreferences}
              onPositionChange={preparing ? ignore : saveLocation}
              onBack={() => bootstrap.offlineAuthorizationVersion !== undefined && !navigator.onLine ? window.location.assign(withBasePath('/offline')) : router.push('/books/' + bootstrap.book.id + '?resourceId=' + encodeURIComponent(bootstrap.resource.id))}
              onPdfViewChange={handlePdfViewChange}
              onStartOver={() => router.replace(readerHref(entry.resource.id, 1))}
              onRetry={() => { switched.current = null; setRetry((value) => value + 1); }}
              onSelectResource={selectResource}
              onIndexProgress={setIndexProgress}
              onOriginalProgress={entry.resource.id === resourceId && !switched.current ? setOriginalProgress : setVolumeProgress}
              onExploring={preparing ? undefined : setExploring}
              preparing={preparing}
              onReady={(success, position) => { if (preparing) finishSwitch(entry, success, position); else setReaderReady(true); }}
              onStorageWarning={preparing ? ignore : setStorageError}
              externalNavigation={preparing ? null : externalNavigation}
              onExternalNavigationResult={handleExternalNavigationResult}
            />
            </DeviceContext.Provider>
          </div>;
        })
      ) : (
        <div
          className="fixed inset-0 z-40 flex items-center justify-center"
          style={{ backgroundColor: activeSurface.background, color: activeSurface.color }}
        >
          <LoaderCircle className="animate-spin" size={30} />
        </div>
      )}
      {(candidate && !candidate.turn) || switchError ? (
        <div className="fixed inset-x-2 top-[calc(4rem+var(--shuku-safe-area-top))] z-[110] mx-auto flex w-fit max-w-[95vw] items-center gap-2 rounded-2xl bg-stone-900 px-4 text-sm text-white shadow-md" role="status">
          {candidate ? <><LoaderCircle className="shrink-0 animate-spin" size={16} />
            <span className="min-w-0 truncate">{translate('正在打开《{title}》', { title: bootstrap?.availableResources.find((row) => row.id === candidate.id)?.title ?? '' })}</span>
            {volumeProgress && <span>{formatNumber(volumeProgress.percent, { maximumFractionDigits: 0 })}%</span>}
          </> : translate('这卷暂时打不开，可继续阅读当前卷。')}
          <button type="button" className="min-h-11 shrink-0 px-2 font-medium" onClick={cancelSwitch}>{candidate ? translate('取消') : translate('关闭')}</button>
        </div>
      ) : null}
      {storageError ? (
        <div className="fixed inset-x-3 top-[calc(1rem+var(--shuku-safe-area-top))] z-[110] mx-auto max-w-md rounded-xl border border-amber-300/30 bg-amber-950/95 px-4 py-3 text-sm text-amber-100 shadow-xl" role="alert">
          {storageError}
        </div>
      ) : null}
      {remoteNotice && bootstrap && !exploring ? (
        <div className="fixed inset-x-3 bottom-[calc(1rem+var(--shuku-safe-area-bottom))] z-[105] mx-auto flex max-w-xl items-center gap-3 rounded-2xl border border-black/10 bg-white/95 px-4 py-3 text-[#2D2926] shadow-xl backdrop-blur" aria-live="polite">
          <button type="button" className="min-w-0 flex-1 text-left" onClick={jumpToRemoteProgress}>
            <span className="block text-sm font-medium">
              {translate('其他设备已阅读至 {value0}', { value0: remoteProgressLabel(remoteNotice, formatNumber, translate) })}
            </span>
            <span className="mt-0.5 block text-xs text-[#746E68]">
              {formatDateTime(remoteNotice.capturedAtEpochMillis ?? remoteNotice.receivedAtEpochMillis)}
            </span>
          </button>
          <button type="button" className="min-h-10 shrink-0 rounded-lg px-3 text-sm font-medium" onClick={jumpToRemoteProgress}><I18nText>跳转</I18nText></button>
          <button type="button" className="grid size-10 shrink-0 place-items-center rounded-lg text-[#746E68]" aria-label={translate('关闭其他设备阅读进度提示')} onClick={() => runtime.progress.dismissRemoteProgress(bootstrap.resource.id)}>
            <span aria-hidden="true">×</span>
          </button>
        </div>
      ) : null}
      <OpeningCover
        context={openingContext}
        ready={readerReady}
        background={activeSurface.background}
        color={activeSurface.color}
        indexProgress={indexProgress}
        originalProgress={originalProgress}
        onCancel={() => router.push('/library')}
      />
    </>
  );
}
