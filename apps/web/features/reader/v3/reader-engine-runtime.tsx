'use client';

import {
  READER_SAFETY_IMPLEMENTATION_FAILURE_CODES,
  READER_SAFETY_ERROR_CODE as SAFETY_ERROR,
  type ReaderAdapter,
  type ReaderCommand,
  type ReaderPdfView,
  type ReaderPreferences,
  type ReaderPositionReport
} from '@shuku/reader-core';
import { ReaderActionSheet } from '../ui/reader-action-sheet';
import { BookOpen, Library, LoaderCircle, LockKeyhole, RotateCcw, X } from 'lucide-react';
import { useSearchParams } from 'next/navigation';
import { useReaderVolumes, useVolumeSequence } from './use-reader-volumes';
import type { VolumeTurn } from './reader-volume-order';
import { useReaderJourney, type ReaderJourneyControls } from './use-reader-journey';
import { readerSpeech } from './reader-speech';
import type { TextAnchor } from './notebook';
import type { ReadiumWebReaderAdapter } from './adapters/readium-adapter';
import type { PdfReaderAdapter } from './adapters/pdf-adapter';
import { useSyncExternalStore, useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { ReaderShell, type ReaderControls, type ReaderNavigationItem, type ReaderShellEvents, type ReaderResourceNavigation } from '../reader-shell';
import type { ReaderBootstrap } from './api';
import { pdfChapterTargets } from './direct-page-target';
import { useReaderNotebook } from './use-reader-notebook';
import { useReaderBookmarks } from './use-reader-bookmarks';
import { browserPdfView } from './adapters/pdf-view-storage';
import { pdfBookmarkPage } from './adapters/pdf-locator';
import { customPageBookmarkName, readerBookmarkId, removeReaderBookmark, toggleReaderBookmark, type ReaderBookmark } from './bookmarks';
import type { ComicReaderAdapter } from './adapters/comic-adapter';
import { IMAGE_BOOK_TEMPLATE, type ImageBook } from './adapters/image-book';
import { comicPageResolver } from './adapters/comic-locator';
import { flattenReadiumNavigationEntries } from './adapters/readium-navigation';
import type { AutoReading } from './use-reading-comfort';
import { applyReaderSettingsEdit, automaticLayout, locationExtra, locationProgress, preferencesToReaderSettings } from './presentation';
import { useReaderSession } from './use-reader-session';
import { isReaderInteractiveAdapter, type ReaderAdapterInputIntent } from './adapters/reader-interaction';
import { I18nText } from '@/i18n/provider';
import { useI18n as useAttributeI18n } from '@/i18n/provider';
import { projectReadiumEffectivePreferences } from './adapters/readium-presentation';
import { COMIC_RESOURCE_CHANGED } from './adapters/comic-model';
import type { ComicGuideView } from './adapters/comic-guide';
import {
  followsComicDeviceDirection, readComicDoubleTap, readComicGuide, readComicSinglePages, readDeviceReaderPreferences,
  rememberComicGuide, toggleComicSinglePage, writeComicDoubleTap, writeDeviceReaderPreferences
} from '../../../lib/reader-device-preferences';
import { currentAuthorizationVersion } from '../../../lib/user-preferences';
import {
  OriginalPublicationStoreError,
  browserPublicationNamespace,
  type OriginalDownloadProgress
} from './original-publication/browser-publication-store';
import { watchReaderAssets } from '../../../lib/pwa/reader-assets';
import { ensureReaderOriginal } from './original-publication/offline-reading';

type ReaderEngineRuntimeProps = {
  bootstrap: ReaderBootstrap;
  preferences: ReaderPreferences;
  effectivePreferences: ReaderPreferences;
  onPreferencesChange: (preferences: ReaderPreferences) => void;
  onResetPreferences: () => void | Promise<void>;
  onChangeLayout?: (book: ImageBook | null, position: ReaderPositionReport | null) => void;
  onPositionChange: (position: ReaderPositionReport, subsequent?: string) => void;
  onBack: () => void;
  onRetry: () => void;
  onStartOver: () => void;
  onPdfViewChange: (settings: ReaderPreferences['pdf']) => void;
  onSelectResource: (resourceId: string, pageIndex?: number, chapterKey?: string, turn?: VolumeTurn) => void;
  onIndexProgress: (progress: { completed: number; total: number; percent: number } | null) => void;
  onOriginalProgress: (progress: OriginalDownloadProgress | null) => void;
  onReady: (success: boolean, position?: ReaderPositionReport | null) => void;
  preparing?: boolean;
  onExploring?: (active: boolean) => void;
  onStorageWarning: (message: string) => void;
  externalNavigation?: { id: number; position: ReaderPositionReport } | null;
  onExternalNavigationResult?: (id: number, accepted: boolean) => void;
};

function hasPdfPages(reader: ReaderAdapter | null): reader is PdfReaderAdapter {
  return !!reader && 'capturePdfView' in reader && typeof reader.capturePdfView === 'function'
    && 'renderThumbnail' in reader && typeof reader.renderThumbnail === 'function';
}

type PasswordCapableAdapter = ReaderAdapter & { providePassword: (password: string | null) => boolean };

function canProvidePassword(adapter: ReaderAdapter | null): adapter is PasswordCapableAdapter {
  return Boolean(adapter && 'providePassword' in adapter && typeof (adapter as PasswordCapableAdapter).providePassword === 'function');
}

function bootstrapNavigationItems(bootstrap: ReaderBootstrap, pageCount: number | null): ReaderNavigationItem[] {
  if (bootstrap.readerType === 'pdf') return pdfChapterTargets(bootstrap.units, pageCount);
  return bootstrap.pages.map((page) => ({
    index: page.pageIndex,
    title: page.title ?? String(page.pageIndex + 1),
    href: page.resourceHref,
    navigationKey: bootstrap.units.find(
      (unit) => unit.metadata.pageIndex === page.pageIndex
    )?.id
  }));
}

function readerErrorMessage(code: string | undefined, translate: (source: string) => string) {
  if (code === COMIC_RESOURCE_CHANGED) return translate('本卷内容已更新，请刷新卷册。');
  if (code === 'LOCATION_RESTORE_FAILED') return translate('无法恢复上次的阅读位置。原进度已保留，请重试。');
  if (code === 'UNAUTHORIZED') return translate('在线阅读失败：登录凭据已失效。');
  if (code === 'FORBIDDEN') return translate('在线阅读失败：服务器拒绝访问。');
  if (code === 'PUBLICATION_NOT_FOUND' || code === 'PUBLICATION_RESOURCE_NOT_FOUND') return translate('服务器未提供所请求的阅读资源。');
  if (code === 'SERVER_UNAVAILABLE') return translate('服务器处理阅读请求失败，请稍后重试。');
  if (code === 'RATE_LIMITED') return translate('阅读请求过于频繁，请稍后重试。');
  if (code === 'PUBLICATION_RESPONSE_INVALID') return translate('服务器返回的阅读响应无效。');
  if (code === 'PUBLICATION_UNSUPPORTED') return translate('格式解析器不支持此出版物。');
  if (code === 'REQUEST_TIMEOUT') return translate('读取阅读资源超时。');
  if (code === 'TLS_FAILURE') return translate('阅读连接的 TLS 验证失败。');
  if (code === 'PUBLICATION_TXT_NUL_CHARACTER') return translate('服务器的 TXT 解析实现拒绝了 NUL 字符。');
  if (code === 'PUBLICATION_TXT_ENCODING_UNSUPPORTED') return translate('TXT 解码器无法解码此文件。');
  if (code === 'PUBLICATION_TXT_EMPTY') return translate('TXT 解析器未找到可读文本。');
  if (code === SAFETY_ERROR.PUBLICATION_CORRUPT) return translate('出版物资源已损坏，无法可靠读取。');
  if (code === 'PUBLICATION_PARSE_FAILED' || code === 'PUBLICATION_MARKUP_INVALID') return translate('格式解析器解析失败。');
  if (code === 'PUBLICATION_STRUCTURE_INVALID') return translate('格式解析器无法生成阅读顺序。');
  if (code === SAFETY_ERROR.PUBLICATION_SECURITY_REJECTED) return translate('出版物包含无法在当前安全隔离边界内处理的外部访问或风险行为。');
  if (code === SAFETY_ERROR.COMIC_SECURITY_REJECTED) return translate('漫画出版物包含无法在当前安全隔离边界内处理的风险路径。');
  if (code === SAFETY_ERROR.COMIC_RESOURCE_CORRUPT) return translate('漫画资源已损坏，无法显示。');
  if (code === SAFETY_ERROR.COMIC_RESOURCE_LIMIT) return translate('漫画资源超过阅读器的处理限制。');
  if (code === SAFETY_ERROR.COMIC_PAGE_BLOCKED) return translate('漫画页面超过阅读器的资源限制。');
  if (code === SAFETY_ERROR.COMIC_MIME_MISMATCH) return translate('漫画页面格式不受当前解码器支持。');
  if (code === 'PUBLICATION_DRM_PROTECTED') return translate('解析器报告此出版物受 DRM 保护。');
  if (code === SAFETY_ERROR.PUBLICATION_PARSER_LIMIT || code === 'PUBLICATION_PARSER_MEMORY') return translate('解析器达到资源限制，无法继续读取。');
  if (code === 'PUBLICATION_READ_FAILED') return translate('解析器读取原文件失败。');
  if (code === SAFETY_ERROR.PUBLICATION_TOO_LARGE) return translate('原文件超过阅读器的安全大小限制。');
  if (code === SAFETY_ERROR.PUBLICATION_MIME_MISMATCH) return translate('选定解析器不支持此文件内容。');
  if (code === SAFETY_ERROR.PUBLICATION_DRM_UNSUPPORTED) return translate('解析器报告此出版物受 DRM 保护。');
  if (code === SAFETY_ERROR.PUBLICATION_RESOURCE_BLOCKED) return translate('出版物中的单个资源已被安全策略阻止。');
  if ((READER_SAFETY_IMPLEMENTATION_FAILURE_CODES as readonly string[]).includes(code ?? '')) {
    return translate('阅读引擎未实现当前安全策略要求。');
  }
  if (code === 'OFFLINE_UNAVAILABLE') return translate('本机没有完整的原文件，请联网后重新打开。');
  if (code === 'ORIGINAL_DESCRIPTOR_INVALID') return translate('原文件下载信息无效。');
  if (code === 'ORIGINAL_DESCRIPTOR_FORMAT_MISMATCH') return translate('原文件格式与媒体类型不匹配。');
  if (code === 'ORIGINAL_VERSION_INVALID' || code === 'ORIGINAL_VERSION_CHANGED') return translate('原文件已更新，请重新打开。');
  if (code === 'ORIGINAL_SIZE_LIMIT') return translate('原文件超过阅读器的安全大小限制。');
  if (code === 'ORIGINAL_MIME_INVALID') return translate('原文件格式与媒体类型不匹配。');
  if (code === 'ORIGINAL_DOWNLOAD_URL_INVALID') return translate('原文件下载地址未通过安全校验。');
  if (code === 'ORIGINAL_RESPONSE_INVALID') return translate('原文件下载响应无效。');
  if (code === 'ORIGINAL_LENGTH_INVALID') return translate('原文件下载不完整，请重试。');
  if (code === 'ORIGINAL_CACHE_QUOTA') return translate('设备可用存储空间不足，浏览器无法保存原文件。请释放空间后重试。');
  if (code === 'ORIGINAL_CACHE_IO') return translate('浏览器本地缓存读写失败，请重试。');
  if (code === 'ORIGINAL_NAMESPACE_INVALID') return translate('阅读缓存的账号信息无效。');
  if (code === 'READER_ENGINE_ERROR') return translate('阅读引擎失败，未提供详细原因。');
  if (code === 'PUBLICATION_CHANGED' || code === 'PUBLICATION_RESOURCE_CHANGED') return translate('出版物已更新，请重新打开。');
  if (code === 'NOVEL_UNSUPPORTED_FORMAT') return translate('当前小说格式暂不受支持。');
  if (code === 'NOVEL_DRM_PROTECTED') return translate('文件可能受 DRM 保护，无法打开。');
  if (code === 'NOVEL_PARSE_FAILED') return translate('小说文件无法解析，请检查文件完整性和格式。');
  if (code === 'NOVEL_ENCODING_UNCERTAIN') return translate('无法确定 TXT 文件的文字编码。');
  if (code === 'NOVEL_RESOURCE_FAILED') return translate('小说文件加载失败，请检查网络后重试。');
  if (code === 'NOVEL_SECURITY_REJECTED') return translate('文件包含不安全的内容，已停止打开。');
  if (code === 'RESOURCE_FORMAT_UNSUPPORTED') return translate('当前文件格式尚未开放阅读支持。');
  if (code === 'READER_FORMAT_MORPHOLOGY_MISMATCH') return translate('文件格式与阅读器类型不匹配。');
  if (code === 'PDF_PASSWORD_CANCELLED') return translate('加密或密码保护的 PDF 暂不支持阅读。');
  if (code === 'PDF_INVALID') return translate('PDF 引擎无法解析文档。');
  if (code === 'PDF_RANGE_UNSUPPORTED') return translate('服务器不支持 PDF 按需读取，无法在线打开。');
  if (code === SAFETY_ERROR.PDF_RANGE_INVALID) return translate('PDF 字节区间响应无效，请重试。');
  if (code === 'PDF_RESOURCE_CHANGED') return translate('PDF 文件已更新，请重新打开。');
  if (code === 'NETWORK_UNAVAILABLE') return translate('网络请求失败，无法读取阅读资源。');
  if (code === 'PDF_CACHE_IO') return translate('PDF 缓存读写失败。');
  if (code === 'PDF_PAGE_LOAD_FAILED') return translate('PDF 页面加载失败。');
  if (code === 'PDF_RENDER_FAILED') return translate('PDF 页面渲染失败。');
  if (code === 'OUT_OF_MEMORY_RISK') return translate('PDF 页面尺寸过大，无法安全渲染。');
  if (code === 'COMIC_INDEX_INVALID') return translate('漫画页面索引无效或尚未准备完成。');
  return null;
}

function adapterErrorCode(reason: unknown): string {
  if (reason instanceof OriginalPublicationStoreError) return reason.code;
  if (reason instanceof Error && /^[A-Z][A-Z0-9_]+$/.test(reason.message)) return reason.message;
  return 'READER_ENGINE_ERROR';
}

function phaseLabel(phase: string | null, kind: ReaderBootstrap['readerType']) {
  if (phase === 'generating-pagination') return '正在建立全书位置索引';
  if (phase === 'loading-font') return '正在准备阅读字体';
  if (phase === 'rendering') return kind === 'pdf' ? '正在渲染 PDF' : '正在排版正文';
  return '正在加载阅读内容';
}

export function ReaderEngineRuntime({
  bootstrap,
  preferences,
  effectivePreferences,
  onPreferencesChange,
  onResetPreferences,
  onChangeLayout,
  onPositionChange,
  onBack,
  onRetry,
  onStartOver,
  onPdfViewChange,
  onSelectResource,
  onIndexProgress,
  onOriginalProgress,
  onReady,
  preparing = false,
  onExploring,
  onStorageWarning,
  externalNavigation = null,
  onExternalNavigationResult
}: ReaderEngineRuntimeProps) {
  const { t: i18nAttribute, formatNumber } = useAttributeI18n();
  const [originalReady, setOriginalReady] = useState(false);
  const [offlineReady, setOfflineReady] = useState(false);
  const [container, setContainer] = useState<HTMLDivElement | null>(null);
  const [readium, setReadium] = useState<ReadiumWebReaderAdapter | null>(null);
  const speech = useSyncExternalStore(readerSpeech.subscribe,
    () => readerSpeech.forReader(bootstrap.resource.id, bootstrap.userId), () => null);
  const [speechNotice, setSpeechNotice] = useState('');
  const requestedNote = useSearchParams().get('note');
  const { ordered, previous, next } = useVolumeSequence(bootstrap, effectivePreferences, !preparing);
  const recordPosition = useCallback((position: ReaderPositionReport) => {
    const page = position.presentation.page;
    const nearEnd = bootstrap.readerType === 'comic' && page?.total && page.number >= page.total - 1;
    onPositionChange(position, nearEnd ? next?.id : undefined);
  }, [bootstrap.readerType, next, onPositionChange]);
  const { journey, capture, remember, state: visit, move, commit, visited, footnote, beginNote, closeNote } =
    useReaderJourney(bootstrap, readium, recordPosition, setSpeechNotice, Boolean(requestedNote));
  const noteRef = useRef(beginNote);
  noteRef.current = beginNote;
  const storageWarning = useRef(onStorageWarning);
  storageWarning.current = onStorageWarning;
  useEffect(() => { onExploring?.(Boolean(visit.origin || footnote)); }, [onExploring, visit.origin, footnote]);
  const [adapter, setAdapter] = useState<ReaderAdapter | null>(null);
  const comicScope = useMemo(() => ({ bookId: bootstrap.resource.bookId, resourceId: bootstrap.resource.id }),
    [bootstrap.resource.bookId, bootstrap.resource.id]);
  const [initialSingles] = useState(() => bootstrap.readerType === 'comic' ? readComicSinglePages(bootstrap.userId, comicScope) : []);
  const resolvePage = useMemo(() => bootstrap.readerType === 'comic' ? comicPageResolver(bootstrap.pages)
    : undefined,
    [bootstrap.readerType, bootstrap.pages]);
  const [singlePages, setSinglePages] = useState(initialSingles);
  const [initialGuide] = useState(() => bootstrap.readerType === 'comic' ? readComicGuide(bootstrap.userId, comicScope) : undefined);
  const [guide, setGuide] = useState<ComicGuideView>();
  const [doubleTap, setDoubleTap] = useState(() => bootstrap.readerType === 'comic' ? readComicDoubleTap(bootstrap.userId) : 'off');
  const guideWarning = useCallback(() => onStorageWarning(i18nAttribute('本机阅读设置保存失败')), [onStorageWarning, i18nAttribute]);
  useEffect(() => {
    if (preparing || bootstrap.readerType !== 'comic' || !adapter || !('pageInfo' in adapter)) return;
    const comic = adapter as ComicReaderAdapter;
    let active = Boolean(initialGuide);
    return comic.subscribeView(model => {
      if (model.status !== 'ready') return;
      setGuide(model.guide);
      // An uncommitted volume preview or a still-loading page must never replace the resume point.
      if (model.guide ? !model.guide.count : !active) return;
      active = Boolean(model.guide);
      try { rememberComicGuide(bootstrap.userId, comicScope, model.guide); }
      catch { guideWarning(); }
    });
  }, [adapter, bootstrap.readerType, bootstrap.userId, comicScope, guideWarning, initialGuide, preparing]);
  useEffect(() => {
    if (bootstrap.readerType !== 'comic' || !adapter || !('setSinglePages' in adapter) || typeof adapter.setSinglePages !== 'function') return;
    const apply = adapter.setSinglePages.bind(adapter);
    const sync = () => {
      const updated = readComicSinglePages(bootstrap.userId, comicScope);
      setSinglePages(updated);
      setDoubleTap(readComicDoubleTap(bootstrap.userId));
      apply(updated);
    };
    window.addEventListener('storage', sync);
    window.addEventListener('shuku:reader-device-preferences-changed', sync);
    return () => {
      window.removeEventListener('storage', sync);
      window.removeEventListener('shuku:reader-device-preferences-changed', sync);
    };
  }, [adapter, bootstrap.readerType, bootstrap.userId, comicScope]);

  const toggleSingle = useCallback((page: number) => {
    if (!adapter || !('setSinglePages' in adapter) || typeof adapter.setSinglePages !== 'function') return;
    try {
      const updated = toggleComicSinglePage(bootstrap.userId, comicScope, page);
      setSinglePages(updated);
      adapter.setSinglePages(updated);
    } catch {
      onStorageWarning(i18nAttribute('无法在本机保存组页方式，请检查浏览器存储空间。'));
    }
  }, [adapter, bootstrap.userId, comicScope, i18nAttribute, onStorageWarning]);

  const [adapterLoadErrorCode, setAdapterLoadErrorCode] = useState('');
  const [passwordReason, setPasswordReason] = useState<'need-password' | 'incorrect-password' | null>(null);
  const [password, setPassword] = useState('');
  const executeRef = useRef<(command: ReaderCommand) => Promise<boolean>>(async () => false);
  const shellEventsRef = useRef<ReaderShellEvents | null>(null);
  const boundary = useRef<(forward: boolean) => void>(() => undefined);
  const interactionBlockedRef = useRef(true);
  const [playback, setPlayback] = useState<AutoReading | null>(null);
  const automaticScroll = playback?.continuous;
  const runtimePreferences = useMemo(() => {
    const rendered = automaticLayout(effectivePreferences, bootstrap.readerType, automaticScroll);
    return bootstrap.readerType === 'reflowable' ? projectReadiumEffectivePreferences(rendered) : rendered;
  }, [bootstrap.readerType, effectivePreferences, automaticScroll]);

  useEffect(() => {
    if (!container) return undefined;
    let active = true;
    let created: ReaderAdapter | null = null;
    const controller = new AbortController();
    const cancelPrivateLoad = () => { active = false; controller.abort(); };
    window.addEventListener('shuku:private-data-clearing', cancelPrivateLoad);
    setReadium(null);
    setAdapter(null);
    setAdapterLoadErrorCode('');
    container.replaceChildren();

    void (async () => {
      const handleAdapterInputIntent = (intent: ReaderAdapterInputIntent) => {
        const blocked = interactionBlockedRef.current || Boolean(shellEventsRef.current?.isInteractionBlocked());
        if (intent.type === 'escape') {
          shellEventsRef.current?.escape();
          return false;
        }
        if (blocked) return false;
        if (intent.type === 'toggle-controls') {
          shellEventsRef.current?.toggleControls();
          return false;
        }
        return executeRef.current(intent.command);
      };
      if (bootstrap.readerType === 'reflowable') {
        const source = bootstrap.source;
        if (source.kind !== 'reflowable') throw new Error('READIUM_SOURCE_INVALID');
        const original = await ensureReaderOriginal(bootstrap, controller.signal, (progress) => {
          if (active) onOriginalProgress(progress);
        });
        if (!active) return;
        const adapterModule = await import('./adapters/readium-adapter');
        const reader = adapterModule.createReadiumWebReaderAdapter({
          userId: bootstrap.userId,
          container,
          publicationBlob: original.blob,
          publicationTitle: bootstrap.book.title,
          initialHref: null,
          initialChapterKey: bootstrap.requestedChapterKey,
          onUserMovement: journey.userMoved,
          onPublicationReady: async () => {
            const remembered = await original.rememberOpening();
            if (active) setOriginalReady(remembered);
          },
          onRestoreFailure: journey.restoreFailed,
          onFootnote: (note) => { if (active) noteRef.current(note); },
          onInputIntent: handleAdapterInputIntent,
          onBoundary: (forward) => { if (active) boundary.current(forward); },
          startAtEnd: bootstrap.volumeTurn?.edge === 'end',
        });
        created = reader;
        setReadium(reader);
      } else if (bootstrap.readerType === 'comic') {
        if (!bootstrap.comicRevision) throw new Error('READER_COMIC_MANIFEST_INVALID');
        const adapterModule = await import('./adapters/comic-adapter');
        created = adapterModule.createComicAdapter({
          container,
          revision: bootstrap.comicRevision,
          pageUrl: bootstrap.source.kind === 'reflowable'
            ? (_, index) => IMAGE_BOOK_TEMPLATE.replace('{pageIndex}', String(index)) : undefined,
          request: bootstrap.comicRequest,
          singlePages: initialSingles,
          initialGuide,
          titles: { book: bootstrap.book.title, volume: bootstrap.resource.title },
          resolvePage,
          onInputIntent: handleAdapterInputIntent,
          onBoundary: (forward) => { if (active) boundary.current(forward); },
          startAtEnd: bootstrap.volumeTurn?.edge === 'end',
          initialPages: bootstrap.pages.map((page) => ({
            pageIndex: page.pageIndex,
            resourceHref: page.resourceHref,
            chapterProgression: page.chapterProgression,
            title: page.title ?? undefined,
            mimeType: page.mimeType ?? undefined,
            width: page.width ?? undefined,
            height: page.height ?? undefined,
            size: page.size ?? undefined,
            safetyError: page.safetyError
          }))
        });
      } else {
        const adapterModule = await import('./adapters/pdf-adapter');
        const pdfAsset = bootstrap.primaryAsset;
        if (!pdfAsset || pdfAsset.sizeBytes <= 0) throw new Error('PDF_INVALID');
        created = adapterModule.createPdfAdapter({
          container,
          rangeAccess: { url: pdfAsset.url, length: pdfAsset.sizeBytes },
          assetId: pdfAsset.id,
          publicationTitle: bootstrap.book.title,
          viewStorage: browserPdfView(bootstrap.userId, bootstrap.book.id, bootstrap.resource.id, pdfAsset.id,
            () => { if (active) storageWarning.current(i18nAttribute('本机阅读设置保存失败')); }),
          onPdfViewChange
        });
      }
      if (!active) {
        void created.dispose();
        return;
      }
      setAdapter(created);
    })().catch((reason) => {
      if (active) {
        setAdapter(null);
        setAdapterLoadErrorCode(adapterErrorCode(reason));
      }
    });

    return () => {
      active = false;
      window.removeEventListener('shuku:private-data-clearing', cancelPrivateLoad);
      readerSpeech.cancelRequest(bootstrap.resource.id, bootstrap.userId);
      controller.abort();
      if (created) void created.dispose();
      container.replaceChildren();
    };
  }, [bootstrap, container, onOriginalProgress, journey, i18nAttribute, resolvePage, initialSingles, initialGuide, onPdfViewChange]);

  const session = useReaderSession({
    adapter,
    source: bootstrap.source,
    initialLocation: bootstrap.initialLocation,
    initialPosition: bootstrap.initialPosition,
    preferences: runtimePreferences,
    manualPreferences: preferences,
    onLocationChange: (_, __, position) => { if (position && !readium?.preservingPosition) capture(position); },
    onPreferencesRejected: (restored) => {
      setPlayback(null);
      if (restored !== preferences) onPreferencesChange(restored);
      onStorageWarning(i18nAttribute('阅读设置应用失败，已恢复之前的设置。'));
    },
    onExternalLink: (href) => window.open(href, '_blank', 'noopener,noreferrer'),
    onPasswordRequired: (reason) => {
      onReady(true);
      setPassword('');
      setPasswordReason(reason);
    }
  });
  const ready = session.state.lifecycle === 'ready';
  const pdfRevision = bootstrap.readerType === 'pdf' && adapter &&
    'assetRevision' in adapter && typeof adapter.assetRevision === 'string' ? adapter.assetRevision : undefined;
  const pdfPageCount = session.state.totalPages ?? bootstrap.resource.pageCount;
  const bookmarkPage = useMemo(() => bootstrap.readerType === 'pdf'
    ? (report: ReaderPositionReport) => pdfBookmarkPage(report, pdfPageCount)
    : resolvePage, [bootstrap.readerType, pdfPageCount, resolvePage]);
  const { bookmarks: rawBookmarks, persistBookmarks, status: bookmarkStatus, undoBookmark, retryBookmarks } = useReaderBookmarks(
    bootstrap, bootstrap.readerType === 'comic' || ready, readium?.supportsBookmark, bookmarkPage, pdfRevision
  );
  useEffect(() => {
    if (!ready || !originalReady) return;
    return watchReaderAssets(setOfflineReady);
  }, [originalReady, ready]);
  const pdf = bootstrap.readerType === 'pdf' && hasPdfPages(adapter) ? adapter : null;
  const speaker = readium ?? pdf;
  const speechAvailable = ready && speaker?.supportsSpeech && !visit.origin;
  useEffect(() => {
    if (ready && !preparing && bootstrap.initialPosition) remember(bootstrap.initialPosition);
  }, [ready, preparing, bootstrap.initialPosition, remember]);
  const [checkingImages, setCheckingImages] = useState(false);
  const [layoutMessage, setLayoutMessage] = useState('');
  const inspection = useRef<AbortController | null>(null);
  useEffect(() => () => { inspection.current?.abort(); }, [adapter]);
  const layoutAction = onChangeLayout && bootstrap.source.kind === 'reflowable'
    && ['epub', 'mobi', 'azw', 'azw3', 'prc'].includes(bootstrap.source.sourceFormat)
    ? {
        busy: checkingImages,
        message: layoutMessage,
        switchLayout: async () => {
          if (!ready || inspection.current) return;
          if (bootstrap.readerType === 'comic') {
            onChangeLayout(null, session.state.position);
            return;
          }
          if (!readium) return;
          const controller = new AbortController();
          inspection.current = controller;
          setCheckingImages(true);
          setLayoutMessage('');
          try {
            const book = await readium.imageBook(controller.signal);
            if (controller.signal.aborted) { book?.release(); return; }
            if (!book) {
              setLayoutMessage(i18nAttribute('这本书不是纯图片书，已保留电子书布局。'));
              return;
            }
            if (readerSpeech.current()?.resourceId === bootstrap.resource.id) readerSpeech.stop();
            onChangeLayout(book, session.state.position);
          } catch {
            if (!controller.signal.aborted) setLayoutMessage(i18nAttribute('无法读取书中图片，请重试。'));
          } finally {
            inspection.current = null;
            if (!controller.signal.aborted) setCheckingImages(false);
          }
        }
      } : undefined;
  const sessionNavigate = session.navigate;
  const beginSpeech = useCallback((selection?: TextAnchor) => {
    setPlayback(null);
    setSpeechNotice('');
    const identity = {
      userId: bootstrap.userId, resourceId: bootstrap.resource.id, save: onPositionChange,
      namespace: browserPublicationNamespace(bootstrap.userId, currentAuthorizationVersion(bootstrap.userId))
    };
    if (pdf) {
      pdf.startSpeech(identity, (command, signal) =>
        sessionNavigate(async (perform) => !signal.aborted && perform(command)), selection);
    } else readium?.startSpeech(identity);
  }, [bootstrap.userId, bootstrap.resource.id, onPositionChange, pdf, readium, sessionNavigate]);
  const toggleSpeech = useCallback(() => {
    if (journey.state.origin) return;
    if (speech?.status === 'paused') readerSpeech.resume();
    else if (speech && speech.status !== 'failed') {
      if (speech === readerSpeech.current()) {
        readerSpeech.stop();
        if (speech.status === 'playing' && session.state.position) onPositionChange(session.state.position);
      } else readerSpeech.cancelRequest(bootstrap.resource.id, bootstrap.userId);
    } else beginSpeech();
  }, [journey, speech, beginSpeech, bootstrap.userId, bootstrap.resource.id, onPositionChange, session.state.position]);

  useEffect(() => {
    if (readerSpeech.current()?.userId === bootstrap.userId) readerSpeech.configure(preferences.speech);
  }, [bootstrap.userId, preferences.speech]);
  const readAloud = useSearchParams().get('readAloud');
  useEffect(() => {
    if (!ready || !speaker || !readerSpeech.consumeLaunch(bootstrap.userId, bootstrap.resource.id, readAloud)) return;
    if (!speechAvailable) setSpeechNotice(i18nAttribute('这本书不支持朗读'));
    else if (!speech || speech.status === 'paused' || speech.status === 'failed') toggleSpeech();
  }, [ready, speaker, readAloud, speech, speechAvailable, toggleSpeech, bootstrap.userId, bootstrap.resource.id, i18nAttribute]);

  useEffect(() => {
    if (playback && speech?.status === 'paused') readerSpeech.yieldToReading(bootstrap.resource.id, bootstrap.userId);
  }, [playback, speech?.status, bootstrap.resource.id, bootstrap.userId]);
  const spokenPosition = speech?.status === 'failed' || speech?.reading ? undefined : speech?.position;
  useEffect(() => {
    if (!ready || !speaker) return;
    void speaker.showSpeech(spokenPosition).catch((error) => console.error('Reader speech navigation failed', error));
  }, [ready, speaker, spokenPosition]);
  useEffect(() => {
    if (!speech?.problem) return;
    const messages = {
      unsupported: i18nAttribute('当前浏览器不支持朗读'),
      voice: pdf ? i18nAttribute('没有可用的本机音色，请安装或选择本机音色') : i18nAttribute('所选音色不可用，请在听书设置中重新选择'),
      content: pdf ? i18nAttribute('本页没有可朗读的文字，可手动识别页面') : i18nAttribute('无法从当前页面起听，请翻到有正文的页面再试'),
      engine: i18nAttribute('朗读失败，请重试')
    };
    setSpeechNotice(messages[speech.problem]);
  }, [speech?.problem, i18nAttribute, pdf]);
  useEffect(() => {
    if (!speechNotice) return;
    const timer = window.setTimeout(() => setSpeechNotice(''), 3500);
    return () => window.clearTimeout(timer);
  }, [speechNotice]);

  const sessionExecute = session.execute;
  // Only an accepted explicit seek gets a return destination. Previews, scrolling and
  // remote progress never enter this history or export the viewport to the server.
  const [pdfOrigin, setPdfOrigin] = useState<{ reader: PdfReaderAdapter; view: ReaderPdfView } | null>(null);
  const pdfReturn = pdfOrigin?.reader === pdf ? pdfOrigin.view : null;
  const pdfThumbnail = useMemo(() => pdf?.renderThumbnail.bind(pdf), [pdf]);
  const jump = useCallback<ReaderJourneyControls['move']>((kind, command) => move(sessionNavigate, kind, command), [move, sessionNavigate]);
  const execute = useCallback((command: ReaderCommand, search?: 'first' | 'step') => {
    if (command.type === 'next' || command.type === 'previous' || command.type === 'retry') {
      journey.userMoved();
      return sessionExecute(command);
    }
    if (pdf && (command.type === 'go-to-index' || command.type === 'go-to-progress' || command.type === 'go-to-position')) {
      return sessionNavigate(async (perform) => {
        const from = pdf.capturePdfView();
        const accepted = await perform(command);
        if (accepted) {
          if (command.type === 'go-to-index' && command.pdfView) setPdfOrigin(null);
          // An accepted seek may land on a retry placeholder with no rendered viewport yet.
          else if (from && (search === 'first' || pdf.capturePdfView()?.page !== from.page)) {
            // Stepping through matches is one visit, including a first hit on the current page.
            setPdfOrigin(current => search === 'step' && current?.reader === pdf ? current : { reader: pdf, view: from });
          }
        }
        return accepted;
      });
    }
    if (!readium) return sessionExecute(command);
    if (command.type === 'go-to-progress' || command.type === 'go-to-index') return jump('seek', command);
    return jump(command.type === 'go-to-href' ? 'chapter' : 'jump', command);
  }, [sessionExecute, sessionNavigate, jump, readium, journey, pdf]);
  executeRef.current = execute;
  const navigation: ReaderJourneyControls | undefined = ready && readium?.reflowable ? {
    state: visit, getSnapshot: journey.getSnapshot, dismissReturn: journey.dismissReturn, visited, directory: readium.contents, move: jump, commit,
    footnote, closeNote, openNote: (href, whole) => readium.openLink(href, true, whole)
  } : undefined;
  const textReader = (navigation && readium) || (ready && pdf);
  const notebook = useReaderNotebook(bootstrap, Boolean(textReader));
  const interactionBlocked = preparing || !adapter
    || session.state.lifecycle === 'bootstrapping'
    || session.state.lifecycle === 'loading'
    || session.state.lifecycle === 'error'
    || session.state.phase === 'loading-font'
    || session.state.phase === 'generating-pagination'
    || Boolean(passwordReason);
  interactionBlockedRef.current = interactionBlocked;
  const horizontalPaging = pdf && runtimePreferences.pdf.flow === 'continuous' ? 'none' : isReaderInteractiveAdapter(adapter)
    ? adapter.getInteractionPolicy().horizontalPaging
    : 'shell-discrete';

  useEffect(() => {
    if (session.state.lifecycle === 'error' || adapterLoadErrorCode) {
      // A fatal PDF error can originate from a thumbnail, outside the visible reading window.
      if (bootstrap.readerType === 'pdf') shellEventsRef.current?.enterImmersive();
      onReady(false);
      return;
    }
    if (!ready) return;
    if (!preparing || !adapter || !('automaticState' in adapter)) { onReady(true, readium?.currentPosition ?? session.state.position); return; }
    // Comic metadata arrives before the visible images. Keep the current reader
    // until the destination spread has actually decoded, including offline copies.
    let frame = 0;
    const check = () => {
      const status = (adapter as ComicReaderAdapter).automaticState();
      if (status === 'waiting') frame = requestAnimationFrame(check);
      else onReady(status === 'ready', session.state.position);
    };
    check();
    return () => cancelAnimationFrame(frame);
  }, [adapter, adapterLoadErrorCode, bootstrap.readerType, onReady, preparing, ready, readium, session.state.lifecycle, session.state.position]);

  useEffect(() => {
    if (!externalNavigation || session.state.lifecycle !== 'ready') return;
    let active = true;
    const command = { type: 'go-to-position', position: externalNavigation.position } as const;
    void (readium ? jump('remote', command) : sessionExecute(command))
      .then((accepted) => { if (active) onExternalNavigationResult?.(externalNavigation.id, accepted); })
      .catch(() => { if (active) onExternalNavigationResult?.(externalNavigation.id, false); });
    return () => { active = false; };
  }, [externalNavigation, onExternalNavigationResult, session.state.lifecycle, sessionExecute, readium, jump]);

  useEffect(() => {
    onIndexProgress(session.state.phase === 'generating-pagination'
      ? session.state.paginationProgress ?? { completed: 0, total: 0, percent: 0 }
      : null);
  }, [onIndexProgress, session.state.paginationProgress, session.state.phase]);



  const totalHint = bootstrap.readerType === 'reflowable'
    ? null
    : (session.state.totalPages ?? bootstrap.resource.pageCount ?? bootstrap.pages.length) || null;
  const currentPosition = readium?.currentPosition ?? session.state.position;
  const bookmarkPosition = useMemo(() => currentPosition && ready && readium?.reflowable
    ? readium.bookmarkPosition(currentPosition) : currentPosition, [ready, readium, currentPosition]);
  const existingBookmark = useMemo(() => {
    const currentId = readerBookmarkId(currentPosition, bookmarkPage);
    const sentenceId = readerBookmarkId(bookmarkPosition, bookmarkPage);
    const here = currentPosition?.presentation;
    return rawBookmarks.find(({ position }) => {
      const id = readerBookmarkId(position, bookmarkPage);
      return (id !== null && (id === currentId || id === sentenceId)) || (readium?.reflowable && here?.currentHref &&
        here.currentHref.split('#')[0] === position.presentation.currentHref?.split('#')[0] &&
        Math.abs(here.totalProgression - position.presentation.totalProgression) < 0.0001);
    });
  }, [bookmarkPosition, rawBookmarks, currentPosition, readium, bookmarkPage]);
  const currentPercent = currentPosition?.presentation.displayPercent
    ?? (session.state.location ? session.state.percent : bootstrap.progressPercent);
  const progress = locationProgress(session.state.location ?? bootstrap.initialLocation, currentPercent, totalHint);
  const progressExtra = {
    ...locationExtra(session.state.location ?? bootstrap.initialLocation),
    navigationKey: session.state.position?.presentation.chapter?.navigationKey ?? null
  };
  const currentLocation = session.state.location ?? bootstrap.initialLocation;
  const volumes = useReaderVolumes(bootstrap, runtimePreferences, Boolean(navigation && !preparing),
    visit.origin?.presentation.displayPercent ?? currentPercent, offlineReady, onSelectResource);
  const canChangeVolume = !interactionBlocked && !visit.origin && (bootstrap.readerType === 'comic' || Boolean(navigation));
  boundary.current = (forward) => {
    const entry = forward ? next : previous;
    if (!entry || !canChangeVolume || shellEventsRef.current?.isInteractionBlocked()) return;
    onSelectResource(entry.id, undefined, undefined, {
      edge: forward ? 'start' : 'end', automatic: shellEventsRef.current?.automatic
    });
  };
  const capabilities = session.state.capabilities ?? bootstrap.capabilities;
  const effectiveCapabilities = canChangeVolume && capabilities ? {
    ...capabilities,
    canGoNext: capabilities.canGoNext || !!next,
    canGoPrevious: capabilities.canGoPrevious || !!previous
  } : capabilities;
  const settings = {
    ...preferencesToReaderSettings(preferences),
    readingProgression: bootstrap.readerType === 'reflowable' && capabilities?.supportedControls?.includes('ReadingProgression') === false
      ? capabilities.readingDirection ?? preferences.epub.readingProgression : preferences.epub.readingProgression,
    theme: runtimePreferences.appearance.theme,
    manualTheme: preferences.appearance.theme
  };
  const items = useMemo(() => {
    if (bootstrap.readerType === 'reflowable') {
      return flattenReadiumNavigationEntries(session.state.navigationItems).map((item) => ({
        index: item.index,
        title: item.label,
        href: item.href,
        navigationKey: item.navigationKey,
        level: item.level
      }));
    }
    return bootstrapNavigationItems(bootstrap, totalHint);
  }, [bootstrap, session.state.navigationItems, totalHint]);
  const bookmarks = useMemo(() => rawBookmarks.map((entry) => {
    const page = bookmarkPage?.(entry.position);
    if (!page) return entry;
    const pageLabel = i18nAttribute('第 {value0} 页', { value0: page.pageIndex + 1 });
    const name = customPageBookmarkName(entry.label, page.pageIndex);
    return { ...entry, label: pageLabel, pageName: name, pageIndex: page.pageIndex };
  }), [rawBookmarks, i18nAttribute, bookmarkPage]);

  const currentBookmarkLabel = useMemo(() => {
    if (currentLocation?.kind === 'comic' || currentLocation?.kind === 'pdf') {
      return i18nAttribute('第 {value0} 页', { value0: currentLocation.pageIndex + 1 });
    }
    if (currentLocation?.kind !== 'reflowable') return progress.label;
    const chapterKey = session.state.position?.presentation.chapter?.navigationKey;
    const chapter = chapterKey ? items.find((item) => item.navigationKey === chapterKey) : null;
    return chapter ? `${chapter.title} · ${formatNumber(progress.percent, { maximumFractionDigits: 1 })}%` : progress.label;
  }, [currentLocation, items, progress.label, progress.percent, session.state.position, formatNumber, i18nAttribute]);

  const toggleCurrentBookmark = useCallback(() => {
    if (!bookmarkPosition) return false;
    return persistBookmarks((current) => existingBookmark && !bookmarkPage ? removeReaderBookmark(current, existingBookmark.id)
      : toggleReaderBookmark(current, {
        position: bookmarkPosition,
        label: currentBookmarkLabel,
        createdAt: new Date().toISOString()
      }, bookmarkPage));
  }, [currentBookmarkLabel, bookmarkPosition, existingBookmark, persistBookmarks, bookmarkPage]);

  const removeBookmark = useCallback((id: string) => {
    return persistBookmarks((current) => removeReaderBookmark(current, id));
  }, [persistBookmarks]);

  const jumpToBookmark = useCallback(async (bookmark: ReaderBookmark) => {
    const command = { type: 'go-to-position', position: bookmark.position } as const;
    if (readium?.reflowable) return jump('consult', command);
    return execute(command);
  }, [execute, readium, jump]);

  const controls: ReaderControls = useMemo(() => ({
    pdfThumbnail,
    pdfReturn: pdfReturn ? {
      page: pdfReturn.page,
      go: () => execute({ type: 'go-to-index', index: pdfReturn.page, pdfView: pdfReturn })
    } : undefined,
    zoomAt: adapter && 'zoomAt' in adapter && typeof adapter.zoomAt === 'function' ? adapter.zoomAt.bind(adapter) : undefined,
    next: () => execute({ type: 'next' }),
    prev: () => execute({ type: 'previous' }),
    jumpToProgress: (percent) => execute({ type: 'go-to-progress', progression: Math.max(0, Math.min(1, percent / 100)) }),
    jumpToHref: (href) => execute({ type: 'go-to-href', href }),
    jumpToIndex: (index) => execute({ type: 'go-to-index', index })
  }), [execute, adapter, pdfThumbnail, pdfReturn]);

  const resourceNavigation: ReaderResourceNavigation = useMemo(() => ({
    markedPages: new Set(bookmarks.flatMap((entry) => {
      const match = resolvePage?.(entry.position);
      return match ? [match.pageIndex] : [];
    })),
    singlePages,
    toggleSingle,
    resourceSections: (bootstrap.readerType === 'comic' ? ordered : bootstrap.availableResources)
      .map((resource) => ({
        id: resource.id,
        title: resource.title,
        pageCount: bootstrap.readerType === 'reflowable'
          ? resource.id === bootstrap.resource.id
            ? items.filter((item) => Boolean(item.href)).length
            : resource.chapterCount ?? 0
          : resource.pageCount ?? 0
      })),
    pages: items,
    currentResourceId: bootstrap.resource.id,
    comicRequest: bootstrap.comicRequest,
    comicPageUrlTemplate: bootstrap.source.kind === 'comic' ? bootstrap.source.comicPageUrlTemplate
      : bootstrap.readerType === 'comic' ? IMAGE_BOOK_TEMPLATE : undefined,
    revision: bootstrap.comicRevision,
    loading: false,
    onSelectResource,
    onSelectItem: (item) => {
      if (bootstrap.readerType === 'reflowable') {
        if (item.href) void execute({ type: 'go-to-href', href: item.href });
        return;
      }
      void execute({ type: 'go-to-index', index: item.index });
    }
  }), [bootstrap, items, bookmarks, resolvePage, onSelectResource, execute, singlePages, toggleSingle, ordered]);

  function submitPassword(event: FormEvent) {
    event.preventDefault();
    if (!canProvidePassword(adapter) || !password) return;
    adapter.providePassword(password);
    setPassword('');
    setPasswordReason(null);
  }

  return (
    <ReaderShell
      playback={playback} setPlayback={setPlayback}
      bookTitle={bootstrap.book.title}
      resumeAuto={!preparing && ready ? bootstrap.volumeTurn?.automatic : undefined}
      userId={bootstrap.userId}
      offlineReady={ready && bootstrap.readerType === 'reflowable' ? offlineReady : undefined}
      speechNotice={speechNotice}
      speech={speechAvailable ? { status: speech?.status, toggle: toggleSpeech, pause: readerSpeech.pause, stop: readerSpeech.stop } : undefined}
      readerType={bootstrap.readerType}
      progress={progress}
      progressExtra={progressExtra}
      controls={controls}
      settings={settings}
      capabilities={effectiveCapabilities}
      readingDirection={bootstrap.readerType === 'comic'
        ? runtimePreferences.comic.direction
        : (session.state.capabilities?.readingDirection ?? bootstrap.capabilities.readingDirection)}
      onBack={onBack}
      onSettingsChange={(next) => onPreferencesChange(applyReaderSettingsEdit(preferences, settings, next))}
      layoutAction={layoutAction}
      onResetSettings={async () => {
        if (guide && adapter && 'pageInfo' in adapter) (adapter as ComicReaderAdapter).setGuided(false);
        await onResetPreferences();
      }}
      interactionBlocked={interactionBlocked}
      horizontalPaging={horizontalPaging}
      navigationItems={items}
      journey={navigation}
      resourceNavigation={volumes ? { ...resourceNavigation, volumes } : resourceNavigation}
      textTools={textReader ? {
        reader: textReader, notebook, title: bootstrap.book.title, author: bootstrap.book.author, requestedNote,
        visitPdf: pdf ? (position, search) => execute({ type: 'go-to-position', position }, search) : undefined,
        speakSelection: pdf && speechAvailable ? beginSpeech : undefined
      } : undefined}
      bookmarkActive={Boolean(existingBookmark)}
      currentBookmarkId={existingBookmark?.id}
      onRenameBookmark={(id, label) => persistBookmarks((entries) => entries.map((item) => item.id === id ? { ...item, label } : item))}
      bookmarkStatus={bookmarkStatus}
      onUndoBookmark={undoBookmark}
      onRetryBookmarks={retryBookmarks}
      bookmarks={bookmarks}
      canBookmark={Boolean(currentLocation && currentPosition)}
      onToggleBookmark={toggleCurrentBookmark}
      comicTools={bootstrap.readerType === 'comic' && adapter && 'pageInfo' in adapter ? {
        reader: adapter as ComicReaderAdapter,
        guide, doubleTap,
        setDoubleTap: action => {
          try {
            writeComicDoubleTap(bootstrap.userId, action);
            setDoubleTap(action);
          } catch { guideWarning(); }
        },
        setDefaultDirection: guide && followsComicDeviceDirection(bootstrap.userId, comicScope, bootstrap.comicReadingDirection)
          ? direction => {
            try {
              const defaults = readDeviceReaderPreferences(bootstrap.userId, bootstrap.serverPreferences.settings);
              writeDeviceReaderPreferences(bootstrap.userId, { ...defaults, comic: { ...defaults.comic, direction } });
            } catch { guideWarning(); }
          } : undefined,
        offline: bootstrap.offlineComic,
        bookId: bootstrap.book.id,
        resourceId: bootstrap.resource.id,
        volume: bootstrap.resource.title || bootstrap.book.title,
      } : undefined}
      onJumpBookmark={jumpToBookmark}
      onRemoveBookmark={removeBookmark}
    >
      {(events) => {
        shellEventsRef.current = events;
        return (
          <div className="relative h-full min-h-0 w-full overflow-hidden">
            <div
              ref={setContainer}
              className={`h-full min-h-0 w-full ${bootstrap.readerType === 'reflowable'
                ? 'relative mx-auto [&>.readium-navigator-iframe]:inset-0 [&>.readium-navigator-iframe]:h-full [&>.readium-navigator-iframe]:w-full [&>.readium-navigator-iframe]:border-0'
                : ''}`}
              aria-label={i18nAttribute("{value0} 阅读内容", { value0: bootstrap.book.title })}
            />
            {(!adapter
              || session.state.lifecycle === 'bootstrapping'
              || session.state.lifecycle === 'loading'
              || session.state.phase === 'loading-font') && !adapterLoadErrorCode ? (
              <div className="absolute inset-0 z-10 flex flex-col items-center justify-center gap-4 bg-black/20 px-6 text-center backdrop-blur-[2px]">
                <LoaderCircle className="animate-spin" size={28} />
                <div className="text-sm">{i18nAttribute(phaseLabel(session.state.phase, bootstrap.readerType))}</div>
                {session.state.phase === 'generating-pagination' ? (
                  <div className="w-full max-w-sm">
                    <p className="text-xs opacity-70"><I18nText>首次打开需要完成一次，之后将直接进入阅读。</I18nText></p>
                    <div
                      className="mt-4 h-2 overflow-hidden rounded-full bg-white/15"
                      role="progressbar"
                      aria-label={i18nAttribute("全书位置索引进度")}
                      aria-valuemin={0}
                      aria-valuemax={100}
                      aria-valuenow={Math.round(session.state.paginationProgress?.percent ?? 0)}
                    >
                      <div
                        className="h-full rounded-full bg-white transition-[width] duration-150"
                        style={{ width: `${session.state.paginationProgress?.percent ?? 0}%` }}
                      />
                    </div>
                    <div className="mt-2 text-xs tabular-nums opacity-75">
                      {session.state.paginationProgress
                        ? i18nAttribute("已处理 {value0} / {value1} 章 · {value2}%", { value0: session.state.paginationProgress.completed, value1: session.state.paginationProgress.total, value2: Math.round(session.state.paginationProgress.percent) })
                        : i18nAttribute("正在准备章节索引…")}
                    </div>
                    <button type="button" onClick={onBack} className="mt-4 min-h-11 rounded-xl bg-white/10 px-4 text-sm transition hover:bg-white/15"><I18nText>取消并返回书库</I18nText></button>
                  </div>
                ) : null}
              </div>
            ) : null}
            {session.state.lifecycle === 'error' || adapterLoadErrorCode ? (
              <div
                className="absolute inset-0 z-20 flex items-center justify-center bg-black/45 p-6 text-center backdrop-blur-sm"
                data-reader-error-code={session.state.error?.code ?? adapterLoadErrorCode}
              >
                <div className="w-full max-w-sm rounded-2xl bg-slate-950/90 p-5 text-white shadow-2xl">
                  <div className="text-base font-semibold"><I18nText>阅读器加载失败</I18nText></div>
                  <p className="mt-2 text-sm text-slate-300">{
                    readerErrorMessage(session.state.error?.code ?? adapterLoadErrorCode, i18nAttribute)
                      || i18nAttribute("请检查网络或文件是否仍然存在。")
                  }</p>
                  <div className="reader-action-row mt-4 [--shuku-reader-accent:white] [--visual-reader-text-primary:white]">
                    <button type="button" onClick={onBack}><Library/>{i18nAttribute("返回书库")}</button>
                    {bootstrap.readerType === 'pdf' && session.state.error?.code === 'LOCATION_RESTORE_FAILED' &&
                      <button type="button" onClick={onStartOver}><BookOpen/>{i18nAttribute('从头阅读')}</button>}
                    <button type="button" onClick={onRetry}><RotateCcw/>{session.state.error?.code === COMIC_RESOURCE_CHANGED ? i18nAttribute('刷新卷册') : i18nAttribute('重试')}</button>
                  </div>
                </div>
              </div>
            ) : null}
            {passwordReason ? (
              <ReaderActionSheet kind="password" title={i18nAttribute("PDF 需要密码")} closeLabel={i18nAttribute("取消输入密码")} close={() => {
                if (canProvidePassword(adapter)) adapter.providePassword(null);
                setPassword('');
                setPasswordReason(null);
              }}>
                <form onSubmit={submitPassword} className="space-y-4 overflow-auto p-4 text-sm" data-pwa-scroll="true">
                  <p>{passwordReason === 'incorrect-password' ? i18nAttribute("密码不正确，请重新输入。") : i18nAttribute("密码仅用于本次打开，不会保存。")}</p>
                  <input data-reader-focus type="password" aria-label={i18nAttribute('密码')} value={password} onChange={(event) => setPassword(event.target.value)}
                    className="shuku-reader-control-border h-11 w-full rounded-xl border bg-transparent px-3 text-base" />
                  <button type="submit" disabled={!password} className="shuku-reader-accent-solid min-h-11 w-full rounded-xl font-medium disabled:opacity-50"><I18nText>打开 PDF</I18nText></button>
                </form>
              </ReaderActionSheet>
            ) : null}
          </div>
        );
      }}
    </ReaderShell>
  );
}
