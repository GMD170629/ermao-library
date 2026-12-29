'use client';

import {
  effectivePdfPaper,
  readerPhysicalHorizontalPageTurn,
  type ReaderCapabilities,
  type ReaderKind,
  type ReaderPreferences
} from '@shuku/reader-core';
import { PdfPageFinder, PdfThumbnail, type PdfPageFinderProps, type PdfThumbnailRenderer } from './ui/pdf-page-finder';
import { ReaderPagePreview } from './ui/reader-page-preview';
import { ReaderPreferencesPanel } from './ui/reader-preferences-panel';

import type { SpeechStatus } from './v3/reader-speech';
import { Scan, ScanText, Play, Square, ArrowLeftRight, Ellipsis, Timer, Menu, Headphones, Pause, WifiOff, BookOpen, BookImage, Bookmark, FileText, Highlighter, ChevronLeft, ChevronRight, Pencil, Search, ListTree, NotebookPen, Palette, Settings, Trash2, Undo2, X } from 'lucide-react';
import { useEffect, useId, useRef, useState, type CSSProperties, type MouseEvent, type ReactNode, type SyntheticEvent } from 'react';
import { cn } from '../../components/ui/cn';
import { ResourceSelect } from '../../components/ui/resource-select';
import { useI18n } from '../../i18n/provider';
import { ReaderActionSheet } from './ui/reader-action-sheet';
import { DevicePanel } from './ui/device-settings';
import { AutoReadBar, AutoReadPanel, type ComfortPage } from './ui/reader-comfort';
import { ReaderIllustration } from './ui/reader-illustration';
import { useReadingComfort } from './v3/use-reading-comfort';
import { contentTap } from './v3/comfort-input';
import type { ReaderVolumes } from './v3/use-reader-volumes';
import { ReaderContents } from './ui/reader-contents';
import { ReaderFootnoteSheet, VisitBar } from './ui/reader-journey-controls';
import type { ReaderJourneyControls } from './v3/use-reader-journey';
import { PaperLayer, useReaderPaperBackdrop } from './ui/reader-style-library';
import { isDarkReaderTheme, readerTextSurface, readerThemeSurfaces } from './reader-theme';
import type { BookmarkSyncStatus } from './v3/bookmark-sync';
import { readerQuickActionMillis, useTextTools, type TextTools } from './v3/use-text-tools';
import { LookupField, MatchStepper, SearchResults } from './ui/reader-lookup';
import { QuoteDesigner } from './ui/reader-quote-designer';
import { NoteEditor, SelectionToolbar } from './ui/reader-note-editor';
import { ReaderNotes } from './ui/reader-notes';
import { PdfPageText } from './ui/pdf-page-text';
import { PageTextActions } from './ui/comic-text-tools';
import { bookmarkExcerpt, type ReaderBookmark } from './v3/bookmarks';
import type { ReaderInteractionPolicy } from './v3/adapters/reader-interaction';
import { hasActiveTextSelection, isReaderControlTarget, isReaderKeyboardControlTarget, ReaderKeyboardNavigationController, readerKeyIntent, comicTapIntent, readerPointerIntentInViewport, readerSwipeIntent, type ReaderInputIntent } from './v3/input-router';
import {
  MOBILE_READER_VIEWPORT_MAXIMUM,
  readerPageWidthSliderMaximum
} from './v3/page-width';
import { I18nText } from '@/i18n/provider';
import { useI18n as useAttributeI18n } from '@/i18n/provider';
import { ReaderControlNavButton, ReaderSegmentedControl, ReaderSlider } from './ui/reader-control-primitives';
import { ComicPageTools, type ComicPageTarget, type ComicTools } from './ui/comic-page-tools';
import { pdfPageAtProgress } from './v3/direct-page-target';
import { comicBookmarkRegion } from './v3/adapters/comic-locator';
import { ComicImageFilters, comicImageFilter } from './ui/comic-image-filters';
import { ComicPageGrid, ComicPreview } from './ui/comic-page-preview';
import { createScreenWakeLockController, readerWakeLockPort } from './screen-wake-lock';

type ComicDirection = ReaderPreferences['comic']['direction'];
type ComicMode = ReaderPreferences['comic']['spreadMode'];
type ComicPageTurnAnimation = ReaderPreferences['comic']['pageTurnAnimation'];
type ComicImageFit = ReaderPreferences['comic']['imageFit'];
type ComicImageVariant = ReaderPreferences['comic']['imageVariant'];

type ReaderTheme = ReaderPreferences['appearance']['theme'];
type EbookPageTurnAnimation = ReaderPreferences['epub']['pageTurnAnimation'];
type EbookSpreadMode = ReaderPreferences['epub']['spreadMode'];
type EbookFlow = ReaderPreferences['epub']['flow'];
type PdfFit = ReaderPreferences['pdf']['fit'];

export type ReaderProgress = {
  page: number;
  total: number | null;
  percent: number;
  position: string;
  label: string;
};

export type ReaderControls = {
  pdfThumbnail?: PdfThumbnailRenderer;
  pdfReturn?: { page: number; go: () => Promise<boolean> };
  zoomAt?: (x: number, y: number) => void;
  next: () => Promise<boolean>;
  prev: () => Promise<boolean>;
  jumpToProgress: (value: number) => Promise<boolean>;
  jumpToHref?: (href: string) => Promise<boolean>;
  jumpToIndex?: (index: number) => Promise<boolean>;
};

export type ReaderSettings = {
  design: ReaderPreferences['epub']['design'];
  personal: ReaderPreferences['epub']['personal'];
  comfort: ReaderPreferences['epub']['comfort'];
  speech: ReaderPreferences['speech'];
  theme: ReaderTheme;
  manualTheme: ReaderTheme;
  themeMode: ReaderPreferences['appearance']['themeMode'];
  progressStyle: ReaderPreferences['display']['progressStyle'];
  showClock: boolean;
  tapZones: ReaderPreferences['interaction']['tapZones'];
  swipePageTurn: boolean;
  keyboardPageTurn: boolean;
  volumeKeyPageTurn: boolean;
  keepScreenAwake: boolean;
  readingProgression: ReaderPreferences['epub']['readingProgression'];
  writingMode: ReaderPreferences['epub']['writingMode'];
  fontSize: number;
  lineHeight: number;
  pageWidth: number;
  fontFamily: ReaderPreferences['epub']['fontFamily'];
  fontWeight: ReaderPreferences['epub']['fontWeight'];
  letterSpacing: ReaderPreferences['epub']['letterSpacing'];
  pageMargin: ReaderPreferences['epub']['pageMargin'];
  ebookPageTurnAnimation: EbookPageTurnAnimation;
  ebookSpreadMode: EbookSpreadMode;
  ebookFlow: EbookFlow;
  paragraphIndent: number;
  paragraphSpacing: number;
  textAlign: ReaderPreferences['epub']['typography']['textAlign'];
  preservePublisherStyles: boolean;
  smartOptimization: boolean;
  deduplicateIndent: boolean;
  indentUnindented: boolean;
  comicZoom: number;
  comicPageWidth: number;
  pdfZoom: number;
  pdfPageWidth: number;
  comicDirection: ComicDirection;
  comicMode: ComicMode;
  comicPageTurnAnimation: ComicPageTurnAnimation;
  imageFit: ComicImageFit;
  imageVariant: ComicImageVariant;
  comicFlow: ReaderPreferences['comic']['flow'];
  comicWidePageMode: ReaderPreferences['comic']['widePageMode'];
  comicVerticalPaging: boolean;
  comicStripInset: number;
  comicStripGap: number;
  comicTapLayout: ReaderPreferences['comic']['tapLayout'];
  comicTurnSeconds: number;
  comicScrollSpeed: number;
  comicBrightness: number;
  comicContrast: number;
  comicWhiteBalance: boolean;
  comicSharpen: boolean;
  comicDescreen: boolean;
  comicSkipRead: boolean;
  comicSkipDuplicates: boolean;
  comicTrimMargins: boolean;
  comicCoverSingle: boolean;
  comicPageGap: ReaderPreferences['comic']['pageGap'];
  pdfFit: PdfFit;
  pdfFlow: ReaderPreferences['pdf']['flow'];
  pdfLockHorizontal: boolean;
  pdfTurnSeconds: number;
  pdfScrollSpeed: number;
  pdfPaper: ReaderPreferences['pdf']['paper'];
  pdfPreserveColors: boolean;
  pdfRotation: ReaderPreferences['pdf']['rotation'];
  pdfCropLeft: number;
  pdfCropTop: number;
  pdfCropRight: number;
  pdfCropBottom: number;
  pdfCropMargins: ReaderPreferences['pdf']['cropMargins'];
};

export type ReaderShellEvents = {
  enterImmersive: () => void;
  toggleControls: () => void;
  escape: () => void;
  shouldIgnoreInteraction: (target: EventTarget | null) => boolean;
  isInteractionBlocked: () => boolean;
  automatic?: import('./v3/reader-volume-order').VolumeTurn['automatic'];
};

type ReaderShellProps = {
  resumeAuto?: ReaderShellEvents['automatic'];
  userId: string;
  offlineReady?: boolean;
  speechNotice?: string;
  speech?: { status?: SpeechStatus; toggle: () => void; pause: () => void; stop: () => void };
  readerType: ReaderKind;
  progress: ReaderProgress;
  progressExtra?: Record<string, unknown>;
  controls: ReaderControls | null;
  settings: ReaderSettings;
  capabilities?: ReaderCapabilities | null;
  readingDirection?: ComicDirection;
  onBack: () => void;
  onSettingsChange: (settings: ReaderSettings) => void;
  layoutAction?: { busy: boolean; message: string; switchLayout: () => Promise<void> };
  onResetSettings?: () => void | Promise<void>;
  interactionBlocked?: boolean;
  horizontalPaging?: ReaderInteractionPolicy['horizontalPaging'];
  navigationItems?: ReaderNavigationItem[];
  resourceNavigation?: ReaderResourceNavigation;
  journey?: ReaderJourneyControls;
  textTools?: TextTools;
  onRenameBookmark?: (id: string, label: string) => void;
  bookmarkActive?: boolean;
  currentBookmarkId?: string | null;
  bookmarks?: Array<ReaderBookmark & { pageName?: string; pageIndex?: number }>;
  comicTools?: ComicTools;
  bookmarkStatus?: BookmarkSyncStatus;
  onUndoBookmark?: () => void;
  onRetryBookmarks?: () => void;
  canBookmark?: boolean;
  onToggleBookmark?: () => boolean;
  onJumpBookmark?: (bookmark: ReaderBookmark) => Promise<boolean>;
  onRemoveBookmark?: (id: string) => boolean;
  children: ReactNode | ((events: ReaderShellEvents) => ReactNode);
};

export type ReaderNavigationItem = {
  index: number;
  title: string;
  href?: string;
  navigationKey?: string;
  sectionIndex?: number;
  level?: number;
};

export type ReaderResourceNavigation = {
  volumes?: ReaderVolumes;
  markedPages?: ReadonlySet<number>;
  resourceSections: Array<{ id: string; title: string; pageCount: number }>;
  singlePages?: number[];
  toggleSingle?: (page: number) => void;
  pages: ReaderNavigationItem[];
  currentResourceId: string;
  revision?: string | null;
  comicRequest?: import('./v3/comic-request').ComicRequest;
  comicPageUrlTemplate?: string;
  loading: boolean;
  onSelectResource: (resourceId: string, pageIndex?: number) => void;
  onSelectItem: (item: ReaderNavigationItem) => void;
};

const readerBottomControlsMaxWidth = 'max-w-5xl';
const progressJumpDebounceMs = 160;
const noticeActionClass = 'pointer-events-auto shuku-reader-accent-text -mr-2 inline-flex size-11 shrink-0 items-center justify-center rounded-full hover:bg-current/5';
type ReaderPanel = 'toc' | 'bookmarks' | 'notes' | 'appearance' | 'settings';

function clampPercent(value: number) {
  return Math.max(0, Math.min(100, Math.round(value)));
}

function bookmarkDateLabel(createdAt: string, locale: string) {
  const date = new Date(createdAt);
  if (Number.isNaN(date.getTime())) return '';
  return new Intl.DateTimeFormat(locale, { dateStyle: 'short', timeStyle: 'short' }).format(date);
}

function numberFromExtra(value: unknown) {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

function navigationItemKey(item: ReaderNavigationItem) {
  return item.navigationKey ?? `${item.index}:${item.href ?? ''}:${item.title}`;
}

function activeNavigationItem(readerType: ReaderKind, items: ReaderNavigationItem[], progress: ReaderProgress, progressExtra: Record<string, unknown>) {
  if (readerType === 'pdf') {
    // Sparse outlines remain active until the next destination.
    return items.reduce<ReaderNavigationItem | null>((active, item) =>
      item.index <= progress.page && (!active || item.index > active.index) ? item : active, null);
  }
  if (readerType === 'comic') return items.find((item) => item.index === progress.page - 1) ?? null;
  const navigationKey = typeof progressExtra.navigationKey === 'string'
    ? progressExtra.navigationKey
    : null;
  if (navigationKey) {
    return items.find((item) => item.navigationKey === navigationKey) ?? null;
  }
  return null;
}

function precisePercent(value: number, readerType: ReaderKind, locale: string) {
  const safe = Math.max(0, Math.min(100, Number.isFinite(value) ? value : 0));
  return new Intl.NumberFormat(locale, {
    minimumFractionDigits: readerType === 'reflowable' ? 1 : 0,
    maximumFractionDigits: readerType === 'reflowable' ? 1 : 0
  }).format(safe);
}

function logicalLocationLabel(extra: Record<string, unknown>) {
  const current = numberFromExtra(extra.locationCurrent);
  const next = numberFromExtra(extra.locationNext);
  const total = numberFromExtra(extra.locationTotal);
  if (current === null || next === null || total === null || total < 1) return null;
  const start = Math.min(total, Math.floor(current) + 1);
  const end = Math.min(total, Math.max(start, Math.floor(next) + 1));
  return start === end ? `Loc ${start} / ${total}` : `Loc ${start}–${end} / ${total}`;
}

function stopControlEvent(event: MouseEvent) {
  event.stopPropagation();
}

function inertWhen(condition: boolean): { inert?: boolean } {
  return condition ? { inert: true } : {};
}

function shouldIgnoreReaderInteraction(target: EventTarget | null) {
  // Safari can retarget a touch's compatibility click to the outer container
  // after a chapter iframe is hidden. Its input bridge already handled the tap.
  return (target instanceof Element && target.closest('[data-reader-input-bridge="ready"]') !== null)
    || isReaderControlTarget(target)
    || hasActiveTextSelection(window.getSelection());
}

function secondsValue(value: unknown) {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : null;
}

function remainingTimeLabel(seconds: number, locale: string) {
  const minutes = Math.max(1, Math.ceil(seconds / 60));
  if (minutes < 60) return locale === 'zh-CN' ? `剩余 ${minutes} 分钟` : `${minutes} min left`;
  const hours = Math.floor(minutes / 60);
  const remainder = minutes % 60;
  return locale === 'zh-CN'
    ? `剩余 ${hours} 小时${remainder ? ` ${remainder} 分钟` : ''}`
    : `${hours} hr${remainder ? ` ${remainder} min` : ''} left`;
}

export function ReaderShell({ resumeAuto, layoutAction, comicTools, userId, offlineReady, speechNotice, speech, readerType, progress, progressExtra = {}, controls, settings, capabilities = null, readingDirection, onBack, onSettingsChange, onResetSettings, interactionBlocked = false, horizontalPaging = 'shell-discrete', navigationItems, resourceNavigation, journey, textTools, onRenameBookmark, bookmarkActive = false, currentBookmarkId = null, bookmarks = [], bookmarkStatus = 'saved', onUndoBookmark, onRetryBookmarks, canBookmark = false, onToggleBookmark, onJumpBookmark, onRemoveBookmark, children }: ReaderShellProps) {
  const { t: i18nAttribute, formatNumber } = useAttributeI18n();
  const { locale } = useI18n();
  const controlsVisibleRef = useRef(false);
  const controlsRef = useRef<ReaderControls | null>(null);
  const readerViewportRef = useRef<HTMLElement | null>(null);
  const panelRef = useRef<ReaderPanel | null>(null);
  const touchRef = useRef({ x: 0, y: 0, time: 0, singleTouch: false });
  const suppressClickUntilRef = useRef(0);
  const backRequestAtRef = useRef(0);
  const progressJumpTimerRef = useRef<number | null>(null);
  const pendingProgressJumpRef = useRef<number | null>(null);
  const scrubGesture = useRef<'idle' | 'dragging' | 'cancelled'>('idle');
  const readerDirectionRef = useRef<ComicDirection>('ltr');
  const interactionBlockedRef = useRef(interactionBlocked);
  const capabilitiesRef = useRef<ReaderCapabilities | null>(capabilities);
  const settingsRef = useRef(settings);
  const handleInputIntentRef = useRef<(intent: ReaderInputIntent | null) => void | Promise<void>>(() => undefined);
  const keyboardNavigationRef = useRef(new ReaderKeyboardNavigationController());
  const panelElementRef = useRef<HTMLDivElement | null>(null);
  const panelReturnFocusRef = useRef<HTMLElement | null>(null);
  const [controlsVisible, setControlsVisible] = useState(false);
  const [panel, selectPanel] = useState<ReaderPanel | null>(null);
  const [expanded, setExpanded] = useState(false);
  const [detail, setDetail] = useState<ComfortPage | 'search' | 'ocr'>();
  const [notesTab, setNotesTab] = useState<'bookmarks' | 'annotations'>('bookmarks');
  const panelTitle = panel === 'toc' ? i18nAttribute('目录') : panel === 'notes' ? i18nAttribute('笔记')
    : panel === 'bookmarks' ? (readerType === 'pdf' && notesTab === 'annotations' ? i18nAttribute('标注') : i18nAttribute('书签'))
    : panel === 'appearance' ? i18nAttribute('外观')
    : panel === 'settings' ? i18nAttribute('设置') : undefined;
  const backLabel = panel === 'settings' ? i18nAttribute('返回阅读设置') : undefined;
  const closeDetail = () => setDetail(undefined);
  const panelSwipe = useRef<{ x: number; y: number; handle: boolean } | null>(null);
  function setPanel(next: ReaderPanel | null) {
    panelSwipe.current = null;
    setDetail(undefined);
    setRename(null);
    if (!next) setExpanded(false);
    else if (next === 'toc' && readerType === 'pdf' &&
      (!resourceNavigation?.pages.length || window.innerHeight < 520)) setExpanded(true);
    selectPanel(next);
  }
  const [bookmarkSearch, setBookmarkSearch] = useState('');
  const [rename, setRename] = useState<{ id: string; label: string } | null>(null);
  function openSearch() {
    setDetail('search');
  }
  const actions = useTextTools(textTools, journey, detail === 'search', openSearch, enterImmersive);
  const [bookmarkNotice, setBookmarkNotice] = useState<{ text: string; failed?: boolean } | null>(null);
  const [comicTarget, setComicTarget] = useState<ComicPageTarget | null>(null);
  const filterId = useId().replace(/[^a-zA-Z0-9_-]/g, '');
  const hasComicTools = Boolean(comicTools);
  const guide = comicTools?.guide;
  const [clockTime, setClockTime] = useState(() => new Date());
  const [readerViewportWidth, setReaderViewportWidth] = useState(1350);
  const wakeLockPort = typeof navigator === 'undefined' ? null : readerWakeLockPort(navigator);
  const wakeLockSupported = wakeLockPort !== null;
  const navItems = navigationItems ?? [];
  const orderedBookmarks = [...bookmarks].sort((left, right) => (
    (readerType === 'pdf' ? (left.pageIndex ?? Infinity) - (right.pageIndex ?? Infinity)
      : left.position.presentation.displayPercent - right.position.presentation.displayPercent)
    || left.createdAt.localeCompare(right.createdAt)
  ));
  const [scrubTip, setScrubTip] = useState<{ left: number; top: number; value: number } | null>(null);
  const bookmarkPanel = readerType === 'reflowable' ? 'notes' : 'bookmarks';
  const bookmarkTabLabel = readerType === 'reflowable' ? i18nAttribute("笔记") : i18nAttribute("书签");
  const [progressScrubPercent, setProgressScrubPercent] = useState<number | null>(null);
  const visibleBookmarks = bookmarkSearch && (textTools || readerType === 'pdf') ? orderedBookmarks.filter((bookmark) =>
    (readerType === 'pdf' ? [bookmark.label, bookmark.pageName]
      : [bookmark.label, bookmark.pageName, bookmarkExcerpt(bookmark), bookmark.position.presentation.chapter?.title]).some((part) =>
      part?.toLocaleLowerCase().includes(bookmarkSearch.trim().toLocaleLowerCase()))) : orderedBookmarks;
  const dark = isDarkReaderTheme(settings.theme);
  const themeSurface = readerType === 'reflowable' ? readerTextSurface(settings.theme, settings.personal) : readerThemeSurfaces[settings.theme];
  const pagePaper = useReaderPaperBackdrop(readerType === 'reflowable' ? settings : null, userId, themeSurface);
  const availableNavigationItems = navItems.length > 0 ? navItems : resourceNavigation?.pages ?? [];
  const chapterNavigationItems = readerType === 'reflowable'
    ? availableNavigationItems.filter((item) => Boolean(item.href))
    : availableNavigationItems;
  const currentNavigationItem = activeNavigationItem(readerType, chapterNavigationItems, progress, progressExtra);
  const currentNavigationIndex = currentNavigationItem
    ? chapterNavigationItems.findIndex((item) => navigationItemKey(item) === navigationItemKey(currentNavigationItem))
    : -1;
  const previousChapter = currentNavigationIndex > 0 ? chapterNavigationItems[currentNavigationIndex - 1] ?? null : null;
  const nextChapter = currentNavigationIndex >= 0 && currentNavigationIndex < chapterNavigationItems.length - 1
    ? chapterNavigationItems[currentNavigationIndex + 1] ?? null
    : null;
  const currentNavigationLabel = readerType === 'comic' ? null : currentNavigationItem?.title ?? null;
  const pageText = (page: number) => progress.total
    ? i18nAttribute('第 {value0} 页 / 共 {value1} 页', { value0: formatNumber(page), value1: formatNumber(progress.total) })
    : i18nAttribute('第 {value0} 页', { value0: formatNumber(page) });
  const pageLabel = pageText(progress.page);
  const pdfTotal = readerType === 'pdf' ? progress.total : null;
  const sliderPercent = scrubTip?.value ?? progressScrubPercent ?? (pdfTotal ? progress.percent : clampPercent(progress.percent));
  const targetPage = pdfTotal ? pdfPageAtProgress(sliderPercent / 100, pdfTotal) : null;
  const guideLabel = !guide?.count ? i18nAttribute('逐格阅读') : [
    i18nAttribute('第 {value0} 页', { value0: formatNumber(guide.page + 1) }),
    guide.count === 1 ? i18nAttribute('整页') : i18nAttribute('第 {value0} / {value1} 格', {
      value0: formatNumber(guide.index + 1), value1: formatNumber(guide.count)
    })
  ].join(' · ');
  const locationLabel = readerType === 'reflowable' ? logicalLocationLabel(progressExtra) : null;
  const percentLabel = `${precisePercent(progress.percent, readerType, locale)}%`;
  const positionLabel = readerType === 'reflowable'
    ? (currentNavigationLabel ?? locationLabel ?? progress.position)
    : pageLabel;
  const remainingSectionSeconds = secondsValue(progressExtra.remainingSectionSeconds);
  const remainingLabel = readerType === 'reflowable'
    ? (remainingSectionSeconds === null ? null : remainingTimeLabel(remainingSectionSeconds, locale))
    : (progress.total === null
      ? null
      : locale === 'zh-CN'
        ? `剩余 ${Math.max(0, progress.total - progress.page)} 页`
        : `${Math.max(0, progress.total - progress.page)} pages left`);
  const selectedProgressLabel = settings.progressStyle === 'hidden'
    ? null
    : settings.progressStyle === 'percent'
      ? percentLabel
      : settings.progressStyle === 'position'
        ? positionLabel
        : settings.progressStyle === 'remaining'
          ? (remainingLabel ?? positionLabel)
          : readerType === 'reflowable'
            ? (remainingLabel ?? percentLabel)
            : positionLabel;
  const clockLabel = new Intl.DateTimeFormat(locale, { hour: '2-digit', minute: '2-digit' }).format(clockTime);
  const progressDetail = readerType === 'comic' || (readerType === 'pdf' && !currentNavigationLabel) ? pageLabel
    : [currentNavigationLabel, locationLabel, selectedProgressLabel].filter(Boolean).join(' · ');
  const readerDirection: ComicDirection = readingDirection ?? (readerType === 'comic' ? settings.comicDirection : 'ltr');
  const leftDirection = readerPhysicalHorizontalPageTurn('left', readerDirection);
  const rightDirection = readerPhysicalHorizontalPageTurn('right', readerDirection);
  const leftChapter = leftDirection === 'previous' ? previousChapter : nextChapter;
  const rightChapter = rightDirection === 'previous' ? previousChapter : nextChapter;
  const chapterLabels = readerType === 'reflowable';
  const previousChapterLabel = chapterLabels ? '上一章' : '上一页';
  const nextChapterLabel = chapterLabels ? '下一章' : '下一页';
  const leftChapterLabel = leftDirection === 'previous' ? previousChapterLabel : nextChapterLabel;
  const rightChapterLabel = rightDirection === 'previous' ? previousChapterLabel : nextChapterLabel;
  const zoomedPannable = readerType === 'pdf'
    ? settings.pdfZoom > 1 || settings.pdfFlow === 'continuous' || settings.pdfLockHorizontal
    : readerType === 'comic' && settings.comicZoom > 1;
  const scrolled = readerType === 'reflowable'
    ? settings.ebookFlow === 'scrolled' || settings.writingMode === 'vertical'
    : readerType === 'pdf' ? settings.pdfFlow === 'continuous'
      : readerType === 'comic' && !guide && settings.comicFlow === 'scrolled';
  const showStatus = settings.progressStyle !== 'hidden' || settings.showClock
    || Boolean(textTools && (settings.comfort.showTitle || settings.comfort.showChapter));
  const pdfReader = textTools && 'hasPageText' in textTools.reader ? textTools.reader : undefined;
  const listening = pdfReader && speech && (speech.status === 'playing' || speech.status === 'paused') ? speech : undefined;
  const comfort = useReadingComfort({
    resume: guide ? undefined : resumeAuto, adapter: textTools && !('hasPageText' in textTools.reader) ? textTools.reader : undefined,
    fixed: guide ? undefined : pdfReader ?? comicTools?.reader, pdf: Boolean(pdfReader),
    suppressClick: suppressClickUntilRef, controls, settings, dismiss: enterImmersive,
    speaking: speech?.status === 'playing' || speech?.status === 'starting' || Boolean(listening),
    blocked: Boolean(guide || panel || detail || comicTarget || ((comicTools || pdfReader) && controlsVisible) || interactionBlocked || actions.selection || actions.draft || actions.picture || actions.lookup || journey?.footnote),
    action: (action) => {
      if (isInteractionBlocked() || action === 'none') return;
      if (action === 'next' || action === 'previous') { void goByIntent(action); return; }
      if (action === 'menu') { toggleControls(); return; }
      if (action === 'bookmark') { toggleBookmark(); return; }
      if (action === 'auto') { if (!guide) setDetail('auto'); return; }
      if (action === 'search') { openSearch(); return; }
      keepControlsOpen();
      if (action === 'notes') setNotesTab('annotations');
      setPanel(action === 'contents' ? 'toc' : action);
    }
  });
  const autoBar = Boolean((textTools || comicTools) && comfort.auto !== 'off' && !comfort.speaking && !comfort.image
    && !actions.picture && !actions.selection && !actions.draft && !journey?.footnote);
  const speechBar = listening && !actions.lookup && !actions.selection && !actions.draft && !actions.picture ? listening : undefined;
  const supportsTextAnnotations = Boolean(textTools);
  const customPanel = readerType === 'reflowable' && themeSurface !== readerThemeSurfaces[settings.theme];
  const panelBackground = customPanel ? themeSurface.panel : themeSurface.background;
  const pageWidth = readerType === 'reflowable'
    ? settings.pageWidth
    : readerType === 'comic'
      ? settings.comicPageWidth
      : settings.pdfPageWidth;
  const pageWidthMaximum = readerPageWidthSliderMaximum(readerViewportWidth);
  const mobilePageWidth = readerViewportWidth <= MOBILE_READER_VIEWPORT_MAXIMUM;
  panelRef.current = panel;
  interactionBlockedRef.current = interactionBlocked || Boolean(comfort.image || detail || actions.lookup);
  capabilitiesRef.current = capabilities;
  settingsRef.current = settings;

  useEffect(() => {
    const viewport = readerViewportRef.current;
    if (!viewport) return;
    const measure = () => setReaderViewportWidth(Math.max(1, Math.round(viewport.getBoundingClientRect().width)));
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(viewport);
    return () => observer.disconnect();
  }, []);

  useEffect(() => {
    if (!settings.showClock) return;
    const updateClock = () => setClockTime(new Date());
    updateClock();
    const delay = 60_000 - (Date.now() % 60_000);
    let intervalId: number | null = null;
    const timeoutId = window.setTimeout(() => {
      updateClock();
      intervalId = window.setInterval(updateClock, 60_000);
    }, delay);
    return () => {
      window.clearTimeout(timeoutId);
      if (intervalId !== null) window.clearInterval(intervalId);
    };
  }, [settings.showClock]);

  useEffect(() => {
    if (!settings.keepScreenAwake || !wakeLockPort) return;
    const controller = createScreenWakeLockController(document, wakeLockPort);
    controller.start();
    return () => controller.stop();
  }, [settings.keepScreenAwake, wakeLockPort]);

  function isInteractionBlocked() {
    return interactionBlockedRef.current || panelRef.current !== null;
  }

  function setControlsVisibility(visible: boolean) {
    controlsVisibleRef.current = visible;
    setControlsVisible(visible);
  }

  function keepControlsOpen() {
    setControlsVisibility(true);
  }

  function enterImmersive() {
    if (pdfTotal && scrubGesture.current !== 'idle') cancelScrub();
    setControlsVisibility(false);
    setPanel(null);
  }

  function closePanel() {
    const closingPanel = panelRef.current;
    setPanel(null);
    window.requestAnimationFrame(() => {
      if (panelReturnFocusRef.current?.isConnected) {
        panelReturnFocusRef.current.focus();
        return;
      }
      if (!closingPanel) return;
      const matchingTriggers = Array.from(document.querySelectorAll<HTMLElement>(
        `[data-reader-controller="bottom-console"] [data-reader-panel-trigger="${closingPanel}"]`
      ));
      matchingTriggers.find((trigger) => trigger.getClientRects().length > 0)?.focus();
    });
  }

  function dismissPanelWithoutFocusRestore() {
    if (!panelRef.current) return;
    setPanel(null);
  }

  function togglePanel(next: ReaderPanel, returnFocus: HTMLElement) {
    if (!returnFocus.closest('[data-reader-workspace="true"]')) {
      panelReturnFocusRef.current = returnFocus;
    }
    if (panelRef.current === next) closePanel();
    else setPanel(next);
  }

  function toggleBookmark(dismissPanel = true) {
    if (!canBookmark || !onToggleBookmark) return;
    if (!onToggleBookmark()) {
      setBookmarkNotice({ failed: true, text: i18nAttribute('保存书签失败') });
      return;
    }
    if (dismissPanel) dismissPanelWithoutFocusRestore();
    setBookmarkNotice({ text: bookmarkActive ? i18nAttribute('已移除当前书签') : i18nAttribute('已添加当前书签') });
    keepControlsOpen();
  }

  async function jumpToBookmark(bookmark: ReaderBookmark & { pageIndex?: number }) {
    if (!onJumpBookmark) return;
    if (await onJumpBookmark(bookmark) === false) {
      setBookmarkNotice({ failed: true, text: i18nAttribute('无法打开这条书签，已保留当前阅读位置。') });
      return;
    }
    setBookmarkNotice(null);
    if (textTools) actions.endMatch();
    if (journey) { enterImmersive(); return; }
    closePanel();
    keepControlsOpen();
    const area = comicBookmarkRegion(bookmark.position);
    if (comicTools && area && bookmark.pageIndex !== undefined) setComicTarget({ mode: 'focus', index: bookmark.pageIndex, area });
  }

  function toggleControls() {
    if (controlsVisibleRef.current) enterImmersive();
    else keepControlsOpen();
  }

  function toggleGuide(x?: number, y?: number) {
    cancelPageTap();
    if (!comicTools?.reader.setGuided(!guide, x, y)) return;
    comfort.stop();
    setComicTarget(null);
    enterImmersive();
  }

  function closePanelOrImmersive() {
    if (detail) { setDetail(undefined); return; }
    if (panelRef.current) {
      closePanel();
      return;
    }
    if (guide && !comicTarget) { toggleGuide(); return; }
    if (!controlsVisibleRef.current && journey?.state.origin && !journey.state.recovery && !journey.footnote) {
      void journey.move('return');
      return;
    }
    enterImmersive();
  }

  function requestBackFromControl(event: SyntheticEvent) {
    event.preventDefault();
    event.stopPropagation();
    const now = Date.now();
    if (now - backRequestAtRef.current < 700) return;
    backRequestAtRef.current = now;
    if (guide) toggleGuide();
    else onBack();
  }

  async function goNext() {
    if (capabilitiesRef.current?.canGoNext === false) return;
    await controlsRef.current?.next();
  }

  async function goPrev() {
    if (capabilitiesRef.current?.canGoPrevious === false) return;
    await controlsRef.current?.prev();
  }

  function goByIntent(intent: 'previous' | 'next') {
    if (intent === 'next') return goNext();
    return goPrev();
  }

  async function jumpToStart() {
    if (capabilitiesRef.current?.canJumpToProgress === false) return;
    await controlsRef.current?.jumpToProgress(0);
  }

  async function jumpToEnd() {
    if (capabilitiesRef.current?.canJumpToProgress === false) return;
    await controlsRef.current?.jumpToProgress(100);
  }

  function clearPendingProgressJump() {
    if (progressJumpTimerRef.current !== null) {
      window.clearTimeout(progressJumpTimerRef.current);
      progressJumpTimerRef.current = null;
    }
    pendingProgressJumpRef.current = null;
  }

  function flushPendingProgressJump() {
    const value = pendingProgressJumpRef.current;
    clearPendingProgressJump();
    if (value === null) return;
    if (readerType === 'comic' || readerType === 'pdf') setProgressScrubPercent(null);
    void controlsRef.current?.jumpToProgress(value);
  }

  function handleInputIntent(intent: ReaderInputIntent | null) {
    if (!intent) return;
    if (intent === 'escape') {
      if (panelRef.current || !interactionBlockedRef.current) closePanelOrImmersive();
    }
    else if (isInteractionBlocked()) return;
    else if (intent === 'toggle-controls') toggleControls();
    else if (intent === 'first') return jumpToStart();
    else if (intent === 'last') return jumpToEnd();
    else return goByIntent(intent);
  }
  handleInputIntentRef.current = handleInputIntent;

  const pendingPageTap = useRef<{ timer: ReturnType<typeof setTimeout>; x: number; y: number } | null>(null);
  function cancelPageTap() {
    if (pendingPageTap.current) clearTimeout(pendingPageTap.current.timer);
    pendingPageTap.current = null;
  }
  useEffect(() => () => cancelPageTap(), [panel, progress.page]);
  function handleReaderTap(clientX: number, clientY: number) {
    const previous = pendingPageTap.current;
    if ((readerType === 'comic' || readerType === 'pdf') && !guide && controlsRef.current?.zoomAt) {
      cancelPageTap();
      if (previous && Math.hypot(clientX - previous.x, clientY - previous.y) <= 36) {
        if (comicTools?.doubleTap) toggleGuide(clientX, clientY);
        else controlsRef.current.zoomAt(clientX, clientY);
        return;
      }
      pendingPageTap.current = {
        x: clientX, y: clientY,
        timer: setTimeout(() => {
          pendingPageTap.current = null;
          invokeReaderTap(clientX, clientY);
        }, 260)
      };
      return;
    }
    invokeReaderTap(clientX, clientY);
  }

  function invokeReaderTap(clientX: number, clientY: number) {
    const bounds = readerViewportRef.current?.getBoundingClientRect();
    if (!bounds) return;
    const current = settingsRef.current;
    if (readerType === 'comic') {
      void handleInputIntent(comicTapIntent(
        (clientX - bounds.left) / bounds.width, (clientY - bounds.top) / bounds.height, current.comicTapLayout,
        current.tapZones, readerDirectionRef.current === 'rtl', !guide && current.comicVerticalPaging && current.comicFlow !== 'scrolled'
      ));
      return;
    }
    if (contentTap(comfort.input, null, (clientX - bounds.left) / bounds.width, (clientY - bounds.top) / bounds.height)) return;
    void handleInputIntent(readerPointerIntentInViewport(clientX, clientY, bounds, readerDirectionRef.current, settingsRef.current.tapZones));
  }

  useEffect(() => {
    controlsRef.current = controls;
  }, [controls]);

  useEffect(() => {
    controlsVisibleRef.current = controlsVisible;
  }, [controlsVisible]);

  useEffect(() => {
    panelRef.current = panel;
  }, [panel]);

  useEffect(() => {
    readerDirectionRef.current = readerDirection;
  }, [readerDirection]);

  useEffect(() => {
    return () => clearPendingProgressJump();
  }, []);

  useEffect(() => {
    if (readerType === 'pdf' || progressScrubPercent === null) return;
    if (Math.abs(clampPercent(progress.percent) - progressScrubPercent) <= 1) {
      setProgressScrubPercent(null);
    }
  }, [progress.percent, progressScrubPercent, readerType]);

  useEffect(() => {
    const keyboardNavigation = keyboardNavigationRef.current;
    function onKeyDown(event: KeyboardEvent) {
      if (event.defaultPrevented || document.querySelector('dialog[data-reader-control][open],dialog[data-comic-tools][open]')) return;
      if (hasComicTools && event.key.toLowerCase() === 'g' && !event.ctrlKey && !event.altKey && !event.metaKey &&
        !isInteractionBlocked() && !isReaderKeyboardControlTarget(event.target, event.key) && !event.repeat) {
        event.preventDefault();
        setComicTarget({ mode: 'page', index: progress.page - 1 });
        return;
      }
      const intent = readerKeyIntent(event, readerDirectionRef.current, {
        keyboardPageTurn: settingsRef.current.keyboardPageTurn,
        volumeKeyPageTurn: settingsRef.current.volumeKeyPageTurn
      });
      if (!intent) return;
      if (intent === 'escape') {
        event.preventDefault();
        handleInputIntentRef.current(intent);
        return;
      }
      if (
        isInteractionBlocked()
        || isReaderKeyboardControlTarget(event.target, event.key)
        || hasActiveTextSelection(window.getSelection())
      ) return;
      event.preventDefault();
      keyboardNavigation.keyDown(event, () => handleInputIntentRef.current(intent));
    }

    function onKeyUp(event: KeyboardEvent) {
      keyboardNavigation.keyUp(event);
    }

    window.addEventListener('keydown', onKeyDown);
    window.addEventListener('keyup', onKeyUp);
    return () => {
      window.removeEventListener('keydown', onKeyDown);
      window.removeEventListener('keyup', onKeyUp);
      keyboardNavigation.reset();
    };
  }, [hasComicTools, progress.page]);

  useEffect(() => {
    const root = readerViewportRef.current;
    if (!hasComicTools || !root || panel || comicTarget || interactionBlocked) return;
    let timer = 0;
    let x = 0, y = 0;
    const cancel = () => window.clearTimeout(timer);
    const start = (event: PointerEvent) => {
      cancel();
      if (!event.isPrimary || event.button !== 0 || isReaderControlTarget(event.target)) return;
      const page = (event.target as Element)?.closest<HTMLElement>('[data-comic-page-index],[data-comic-continuous-page]');
      const index = Number(page?.dataset.comicPageIndex ?? page?.dataset.comicContinuousPage ?? progress.page - 1);
      x = event.clientX;
      y = event.clientY;
      timer = window.setTimeout(() => {
        cancelPageTap();
        touchRef.current.singleTouch = false;
        suppressClickUntilRef.current = Date.now() + 700;
        setComicTarget({ mode: 'tools', index });
      }, 480);
    };
    const move = (event: PointerEvent) => { if (Math.hypot(event.clientX - x, event.clientY - y) > 9) cancel(); };
    const menu = (event: globalThis.MouseEvent) => {
      if (isReaderControlTarget(event.target)) return;
      event.preventDefault();
      cancel();
      const page = (event.target as Element)?.closest<HTMLElement>('[data-comic-page-index],[data-comic-continuous-page]');
      setComicTarget({ mode: 'tools', index: Number(page?.dataset.comicPageIndex ?? page?.dataset.comicContinuousPage ?? progress.page - 1) });
    };
    root.addEventListener('pointerdown', start, true);
    root.addEventListener('contextmenu', menu);
    window.addEventListener('pointermove', move, true);
    window.addEventListener('pointerup', cancel, true);
    window.addEventListener('pointercancel', cancel, true);
    return () => {
      cancel();
      root.removeEventListener('pointerdown', start, true);
      root.removeEventListener('contextmenu', menu);
      window.removeEventListener('pointermove', move, true);
      window.removeEventListener('pointerup', cancel, true);
      window.removeEventListener('pointercancel', cancel, true);
    };
  }, [hasComicTools, panel, comicTarget, interactionBlocked, progress.page]);

  useEffect(() => {
    if (!panel) return;
    setControlsVisibility(true);
  }, [panel]);

  const quickReturn = journey?.state.quickReturn;
  const dismissReturn = journey?.dismissReturn;
  useEffect(() => {
    if (!quickReturn || !dismissReturn) return;
    const timer = window.setTimeout(() => dismissReturn(quickReturn), readerQuickActionMillis);
    return () => window.clearTimeout(timer);
  }, [quickReturn, dismissReturn]);
  const bookmarkSaveFailed = bookmarkStatus === 'storage-error';
  useEffect(() => {
    if (!bookmarkNotice) return undefined;
    const timeout = bookmarkSaveFailed ? 5000 : readerQuickActionMillis;
    const timer = window.setTimeout(() => setBookmarkNotice(null), timeout);
    return () => window.clearTimeout(timer);
  }, [bookmarkNotice, bookmarkSaveFailed]);

  useEffect(() => {
    const dialog = panelElementRef.current;
    if (!panel || !dialog) return undefined;
    const focusableSelector = 'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])';
    const focusables = () => Array.from(dialog.querySelectorAll<HTMLElement>(focusableSelector))
      .filter((element) => !element.hidden && element.getClientRects().length > 0);
    window.requestAnimationFrame(() => (dialog.querySelector<HTMLElement>('[data-reader-focus]') ?? focusables()[0])?.focus());
    const trapFocus = (event: KeyboardEvent) => {
      if (event.key !== 'Tab' || (event.target instanceof Element && event.target.closest('dialog'))) return;
      const items = focusables();
      if (!items.length) {
        event.preventDefault();
        dialog.focus();
        return;
      }
      const first = items[0];
      const last = items[items.length - 1];
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
      }
    };
    dialog.addEventListener('keydown', trapFocus);
    return () => dialog.removeEventListener('keydown', trapFocus);
  }, [panel]);

  async function jumpToPercent(value: number, debounce = false) {
    if (capabilitiesRef.current?.canJumpToProgress === false) return;
    const nextValue = readerType === 'pdf' ? Math.max(0, Math.min(100, value)) : clampPercent(value);
    if (!debounce) {
      clearPendingProgressJump();
      setProgressScrubPercent(null);
      await controlsRef.current?.jumpToProgress(nextValue);
      return;
    }
    pendingProgressJumpRef.current = nextValue;
    setProgressScrubPercent(nextValue);
    if (progressJumpTimerRef.current !== null) {
      window.clearTimeout(progressJumpTimerRef.current);
    }
    progressJumpTimerRef.current = window.setTimeout(flushPendingProgressJump, progressJumpDebounceMs);
  }

  async function jumpByIndex(index: number) {
    if (capabilitiesRef.current?.canJumpToIndex === false) return false;
    return controlsRef.current?.jumpToIndex?.(index) ?? false;
  }

  async function navigateToItem(item: ReaderNavigationItem, dismissPanel: boolean) {
    if (readerType === 'pdf' ? progress.page === item.index
      : currentNavigationItem && navigationItemKey(item) === navigationItemKey(currentNavigationItem)) {
      if (dismissPanel) closePanel();
      keepControlsOpen();
      return;
    }
    const activeControls = controlsRef.current;
    let accepted = false;
    if (readerType === 'reflowable' && !item.href) {
      accepted = false;
    } else if (readerType === 'reflowable' && item.href && capabilitiesRef.current?.canJumpToHref !== false && activeControls?.jumpToHref) {
      accepted = await activeControls.jumpToHref(item.href);
    } else {
      accepted = await jumpByIndex(item.index);
    }
    if (dismissPanel && accepted) closePanel();
    keepControlsOpen();
  }

  async function jumpToItem(item: ReaderNavigationItem) {
    await navigateToItem(item, true);
  }

  function canNavigateFromConsole(direction: 'previous' | 'next', chapter: ReaderNavigationItem | null) {
    if (readerType === 'reflowable') return chapter !== null;
    return Boolean(controls && !interactionBlocked && (direction === 'next'
      ? capabilities?.canGoNext
      : capabilities?.canGoPrevious));
  }

  async function navigateFromConsole(direction: 'previous' | 'next', chapter: ReaderNavigationItem | null) {
    if (readerType !== 'reflowable') {
      await goByIntent(direction);
      keepControlsOpen();
      return;
    }
    if (chapter) await navigateToItem(chapter, false);
  }

  function cancelScrub(held = false) {
    scrubGesture.current = held ? 'cancelled' : 'idle';
    setScrubTip(null);
    clearPendingProgressJump();
    if (pdfTotal) setProgressScrubPercent(null);
  }

  function progressSlider(layout: string) {
    function preview(input: HTMLInputElement) {
      const { left, width, top } = input.getBoundingClientRect();
      const value = input.valueAsNumber;
      setScrubTip({ left: left + 8 + (width - 16) * value / 100, top, value });
    }
    function finish() {
      const cancelled = scrubGesture.current === 'cancelled';
      scrubGesture.current = 'idle';
      setScrubTip(null);
      if (!cancelled) flushPendingProgressJump();
    }
    return <div className={cn("relative flex items-center", layout)}>
      <ReaderSlider
        aria-label={i18nAttribute("阅读进度")}
        min={0} max={100} step={0.1}
        value={sliderPercent}
        aria-valuetext={targetPage ? pageText(targetPage) : undefined}
        disabled={!controls || capabilities?.canJumpToProgress === false || pdfTotal === 1}
        onKeyDown={(event) => {
          if (pdfTotal && scrubGesture.current !== 'idle') {
            event.preventDefault();
            event.stopPropagation();
            if (event.key === 'Escape') cancelScrub(true);
            return;
          }
          if (!pdfTotal || !targetPage || pdfTotal <= 1) return;
          const delta = event.key === 'ArrowRight' || event.key === 'ArrowUp' ? 1
            : event.key === 'ArrowLeft' || event.key === 'ArrowDown' ? -1 : 0;
          if (!delta) return;
          event.preventDefault();
          void jumpToPercent((targetPage - 1 + delta) * 100 / (pdfTotal - 1), true);
          keepControlsOpen();
        }}
        onPointerDown={(event) => {
          if (!event.isPrimary || event.button !== 0) return;
          clearPendingProgressJump();
          scrubGesture.current = 'dragging';
          event.currentTarget.setPointerCapture(event.pointerId);
          preview(event.currentTarget);
          keepControlsOpen();
        }}
        onChange={(event) => {
          if (scrubGesture.current === 'cancelled') return;
          if (scrubGesture.current === 'dragging') {
            preview(event.currentTarget);
            clearPendingProgressJump();
            pendingProgressJumpRef.current = event.currentTarget.valueAsNumber;
          } else {
            void jumpToPercent(event.currentTarget.valueAsNumber, true);
          }
          keepControlsOpen();
        }}
        onPointerUp={event => { if (event.isPrimary) finish(); }}
        onPointerCancel={event => { if (event.isPrimary) cancelScrub(); }}
        onLostPointerCapture={event => { if (event.isPrimary && scrubGesture.current !== 'idle') cancelScrub(); }}
        onBlur={() => { if (scrubGesture.current !== 'idle') cancelScrub(true); else finish(); }}
        className="h-full w-full"
      />
    </div>;
  }

  const thumbnailVersion = [settings.pdfRotation, effectivePdfPaper(settings.pdfPaper, settings.theme),
    settings.pdfPreserveColors].join('/');
  const pdfFinder = panel === 'toc' && pdfTotal && controls?.pdfThumbnail ? {
    current: progress.page, total: pdfTotal, render: controls.pdfThumbnail, jump: jumpByIndex,
    thumbnailVersion, expand: () => setExpanded(true),
    close: () => { closePanel(); keepControlsOpen(); }
  } : undefined;
  const pdfReturn = controls?.pdfReturn;
  function returnToPage(compact = false) {
    if (!pdfReturn || pdfReturn.page === progress.page) return null;
    const label = i18nAttribute('返回第 {value0} 页', { value0: formatNumber(pdfReturn.page) });
    return <button type="button" title={label} aria-label={label}
      className={cn('inline-flex min-h-11 shrink-0 items-center justify-center gap-1.5 rounded-full text-sm font-medium hover:bg-current/5',
        compact ? 'size-11' : 'shuku-reader-accent-text px-3')}
      onClick={async () => {
        if (await pdfReturn.go()) { actions.endMatch(); closePanel(); keepControlsOpen(); }
      }}>
      <Undo2 size={compact ? 18 : 17} aria-hidden="true"/>{!compact && label}
    </button>;
  }

  const showNoticeInBookmarks = readerType === 'pdf' && panel === 'bookmarks' && notesTab === 'bookmarks';
  const quickNotice = speechNotice || bookmarkNotice || (quickReturn && !panel) ? (
        <div role="status" data-reader-control="true" onClick={stopControlEvent}
          className={cn("shuku-reader-control-border pointer-events-auto mx-auto flex min-h-11 w-fit max-w-[92%] items-center gap-2 rounded-full border bg-[var(--shuku-reading-paper)] px-4 text-sm",
            !showNoticeInBookmarks && "absolute inset-x-0 z-50 shadow-lg")}
          style={showNoticeInBookmarks ? undefined : { bottom: 'calc(6rem + var(--shuku-safe-area-bottom))' }}>
          {speechNotice || (bookmarkNotice
            ? (bookmarkSaveFailed ? i18nAttribute('书签没有保存到本机') : bookmarkNotice.text)
            : i18nAttribute('返回原位置'))}
          {!speechNotice && bookmarkNotice && !bookmarkNotice.failed && onUndoBookmark ? (
            <button type="button" className={noticeActionClass}
              aria-label={i18nAttribute('撤销')} title={i18nAttribute('撤销')}
              onClick={() => { onUndoBookmark(); setBookmarkNotice(null); }}><Undo2 size={19} aria-hidden="true" /></button>
          ) : !speechNotice && !bookmarkNotice && journey && quickReturn ? (
            <button type="button" className={noticeActionClass} disabled={journey.state.pending}
              aria-label={i18nAttribute('返回原位置')} title={i18nAttribute('返回原位置')}
              onClick={() => {
                journey.dismissReturn(quickReturn);
                void journey.move('jump', { type: 'go-to-position', position: quickReturn.position });
              }}><Undo2 size={19} aria-hidden="true" /></button>
          ) : null}
        </div>
      ) : null;

  const autoButton = <button type="button" className="flex size-11 shrink-0 items-center justify-center rounded-full hover:bg-current/5"
    aria-label={i18nAttribute('自动阅读')} onClick={(event) => { event.currentTarget.focus({ preventScroll: true }); setDetail('auto'); }}>
    <Timer size={19}/></button>;

  function updateSettings(next: Partial<ReaderSettings>) {
    onSettingsChange({ ...settings, ...next });
    keepControlsOpen();
  }

  return (
    <div
      className={cn('fixed inset-0 z-50 min-h-0 overflow-clip transition-colors', themeSurface.textClass)}
      data-reader-shell="v3"
      data-select-portal=""
      data-reader-theme={settings.theme}
      data-reader-kind={readerType}
      data-reader-flow={scrolled ? 'scrolled' : 'paginated'}
      data-reader-status={!guide && (showStatus || autoBar)}
      data-reader-horizontal-paging={horizontalPaging}
      style={{
        backgroundColor: guide ? '#000' : themeSurface.background,
        '--shuku-reader-surface': guide ? '#000' : themeSurface.background,
        '--comic-image-filter': readerType === 'comic' ? comicImageFilter(settings, filterId) : undefined,
        ...(autoBar || speechBar ? { '--reader-footer-height': '3.25rem' } : {}),
        '--reader-action-surface': panelBackground,
        '--shuku-reading-paper': themeSurface.background,
        '--shuku-paper-text': themeSurface.color,
        ...(customPanel ? {
          color: themeSurface.panelText,
          '--visual-reader-canvas': themeSurface.background,
          '--visual-reader-text-primary': themeSurface.panelText,
          '--visual-reader-surface': themeSurface.panel,
          '--visual-reader-surface-raised': themeSurface.panel,
          '--visual-reader-accent': themeSurface.accent,
          '--visual-reader-divider': 'color-mix(in srgb, ' + themeSurface.panelText + ' 17%, ' + themeSurface.panel + ')'
        } : {})
      } as CSSProperties}
    >
      {readerType === 'reflowable' && <PaperLayer {...pagePaper} />}
      {scrubTip && targetPage && controls?.pdfThumbnail ? (
        <ReaderPagePreview kind="pdf" page={targetPage}>
          <PdfThumbnail key={thumbnailVersion + targetPage} page={targetPage} render={controls.pdfThumbnail} scrub/>
        </ReaderPagePreview>
      ) : scrubTip && <span role="tooltip"
        className="shuku-reader-control-border pointer-events-none absolute z-50 -translate-x-1/2 -translate-y-full rounded-lg border px-2.5 py-1 text-sm font-semibold tabular-nums"
        style={{ left: scrubTip.left, top: scrubTip.top - 8, background: 'var(--visual-reader-canvas)', color: 'var(--visual-reader-text-primary)' }}>
        {targetPage ? i18nAttribute('第 {value0} 页', { value0: formatNumber(targetPage) })
          : Math.round(scrubTip.value).toLocaleString(locale) + '%'}
      </span>}
      {readerType === 'comic' && <ComicImageFilters settings={settings} id={filterId} />}
      {comicTarget && comicTools && progress.total != null && <ComicPageTools tools={comicTools} target={comicTarget}
        total={progress.total} jump={(index) => controls?.jumpToIndex?.(index) ?? Promise.resolve(false)}
        close={() => { setComicTarget(null); keepControlsOpen(); }} />}
      <div
        className="relative flex h-full min-h-0 flex-col overflow-clip"
        style={{
          paddingLeft: 'var(--shuku-safe-area-left)',
          paddingRight: 'var(--shuku-safe-area-right)'
        }}
      onClick={(event) => {
        if (isInteractionBlocked() || Date.now() < suppressClickUntilRef.current || shouldIgnoreReaderInteraction(event.target)) return;
        handleReaderTap(event.clientX, event.clientY);
      }}
      onTouchStart={(event) => {
        if (isInteractionBlocked() || shouldIgnoreReaderInteraction(event.target)) return;
        if ((comicTools || pdfReader) && comfort.pauseTouch.current) {
          comfort.pauseTouch.current = false;
          touchRef.current.singleTouch = false;
          return;
        }
        if (event.touches.length !== 1) {
          cancelPageTap();
          touchRef.current.singleTouch = false;
          return;
        }
        const touch = event.changedTouches[0];
        if (!touch) return;
        touchRef.current = { x: touch.clientX, y: touch.clientY, time: Date.now(), singleTouch: true };
      }}
      onTouchMove={(event) => {
        if (event.touches.length !== 1) touchRef.current.singleTouch = false;
      }}
      onTouchEnd={(event) => {
        if (isInteractionBlocked() || shouldIgnoreReaderInteraction(event.target)) return;
        if (!touchRef.current.singleTouch) {
          suppressClickUntilRef.current = Date.now() + 450;
          return;
        }
        touchRef.current.singleTouch = false;
        const touch = event.changedTouches[0];
        if (!touch) return;
        const deltaX = touch.clientX - touchRef.current.x;
        const deltaY = touch.clientY - touchRef.current.y;
        const elapsed = Date.now() - touchRef.current.time;
        const swipeIntent = settings.swipePageTurn && horizontalPaging === 'shell-discrete' && !zoomedPannable
          ? readerSwipeIntent(deltaX, deltaY, elapsed, readerDirectionRef.current)
          : null;
        if (swipeIntent) {
          suppressClickUntilRef.current = Date.now() + 450;
          handleInputIntent(swipeIntent);
          return;
        }
        if (Math.abs(deltaX) < 12 && Math.abs(deltaY) < 12) {
          suppressClickUntilRef.current = Date.now() + 450;
          handleReaderTap(touch.clientX, touch.clientY);
        } else if (horizontalPaging !== 'shell-discrete' || zoomedPannable) {
          suppressClickUntilRef.current = Date.now() + 450;
        }
      }}
      onTouchCancel={() => {
        touchRef.current = { x: 0, y: 0, time: 0, singleTouch: false };
        suppressClickUntilRef.current = Date.now() + 450;
      }}
      tabIndex={-1}
    >
      {/* A Readium frame created under inert keeps its native scrolling disabled
          in iOS after the panel closes. Keep that host active; the modal scrim,
          focus trap and input gate block interaction, and aria-hidden excludes
          its content from accessibility while the panel is open. */}
      <main
        ref={readerViewportRef}
        className="min-h-0 flex-1 w-full overflow-hidden"
        data-reader-viewport="stable"
        style={((comicTools || pdfReader) && autoBar) || speechBar ? { paddingBottom: 'calc(var(--reader-footer-height) + var(--shuku-safe-area-bottom))' } : undefined}
        aria-hidden={panel ? true : undefined}
        {...inertWhen(Boolean(panel) && readerType !== 'reflowable')}
      >
        {typeof children === 'function' ? children({ enterImmersive, toggleControls, escape: closePanelOrImmersive, shouldIgnoreInteraction: shouldIgnoreReaderInteraction, isInteractionBlocked,
          automatic: comfort.running ? { continuous: comfort.continuous, seconds: comfort.seconds, speed: comfort.speed } : undefined }) : children}
      </main>

      {textTools && comfort.brightness < 1 && <div aria-hidden="true" className="pointer-events-none absolute inset-0 z-[9] bg-black"
        style={{ opacity: 1 - comfort.brightness }} />}
      {rename && <ReaderActionSheet kind="rename" title={i18nAttribute('重命名书签')} parent={panelTitle} close={() => setRename(null)}>
        <form className="flex flex-col gap-4 overflow-auto p-4 sm:p-5" data-pwa-scroll="true" onSubmit={(event) => {
          event.preventDefault();
          if (!rename.label.trim() || Array.from(rename.label.trim()).length > 500) return;
          onRenameBookmark?.(rename.id, rename.label.trim());
          setBookmarkNotice(null);
          setRename(null);
        }}>
          <input data-reader-focus type="text" className="shuku-reader-control-border h-11 shrink-0 rounded-xl border bg-transparent px-3"
            aria-label={i18nAttribute('书签名称')} placeholder={i18nAttribute('请输入书签名称')} value={rename.label} onChange={(event) => setRename({ ...rename, label: event.target.value })}/>
          <button type="submit" disabled={!rename.label.trim() || Array.from(rename.label.trim()).length > 500} className="shuku-reader-accent-solid min-h-11 rounded-xl text-sm disabled:opacity-50">{i18nAttribute('保存')}</button>
        </form>
      </ReaderActionSheet>}
      {detail === 'devices' && <ReaderActionSheet kind="devices" title={i18nAttribute('同步阅读设置')} parent={panelTitle} backLabel={backLabel}
        close={closeDetail} closeLabel={i18nAttribute('关闭面板')}>
        <DevicePanel done={closeDetail}/>
      </ReaderActionSheet>}
      {detail === 'auto' && <ReaderActionSheet kind="auto" title={i18nAttribute('自动阅读')} parent={panelTitle} backLabel={backLabel}
        close={closeDetail} closeLabel={i18nAttribute('关闭面板')}>
        <div data-pwa-scroll="true" className="min-h-0 overflow-auto overscroll-contain p-4 text-sm sm:p-5">
          <AutoReadPanel comfort={comfort} dark={dark} onStart={(scrolling, seconds, speed) => {
            const flow = scrolling ? 'scrolled' : 'paginated';
            if (comicTools) {
              updateSettings({ comicFlow: flow, comicTurnSeconds: seconds, comicScrollSpeed: speed });
            } else if (pdfReader) {
              updateSettings({ pdfFlow: scrolling ? 'continuous' : 'paged', pdfTurnSeconds: seconds, pdfScrollSpeed: speed });
            } else if (settings.ebookFlow !== flow) updateSettings({ ebookFlow: flow });
            comfort.start(scrolling, seconds, speed);
          }}/>
        </div>
      </ReaderActionSheet>}
      {detail === 'ocr' && pdfReader && <PdfPageText key={progress.page} reader={pdfReader} page={progress.page} close={closeDetail} />}
      {actions.lookup && pdfReader && <ReaderActionSheet kind="lookup" title={i18nAttribute('查词与翻译')} close={() => actions.setLookup(null)}>
        <div data-pwa-scroll="true" className="min-h-0 overflow-auto overscroll-contain p-4 text-sm sm:p-5">
          <PageTextActions selected={actions.lookup}/>
        </div>
      </ReaderActionSheet>}
      {detail === 'search' && textTools && <ReaderActionSheet kind="search" title={i18nAttribute('搜索本书')}
        parent={actions.draft ? i18nAttribute('编辑标注') : panelTitle} backLabel={backLabel}
        close={closeDetail} closeLabel={i18nAttribute('关闭面板')}>
        <SearchResults tools={textTools} actions={actions} dark={dark}/>
      </ReaderActionSheet>}
      {comfort.image && <ReaderIllustration src={comfort.image} close={comfort.closeImage}/>}
      {journey && !controlsVisible && !comfort.image && !actions.selection && !actions.draft && !journey?.footnote && <>
        {settings.comfort.zones.length > 0 && !settings.comfort.zones.includes('menu') &&
          <button type="button" data-reader-control="true" aria-label={i18nAttribute('打开阅读菜单')} onClick={keepControlsOpen}
            className="absolute right-2 top-[calc(0.5rem+var(--shuku-safe-area-top))] z-20 flex size-11 items-center justify-center rounded-full bg-[var(--visual-reader-surface)] opacity-80 shadow-sm"><Menu size={18}/></button>}
      </>}
      {textTools && !panel && !actions.draft && actions.selection && <SelectionToolbar tools={textTools} actions={actions}/>}
      {textTools && actions.draft && <NoteEditor parent={panelTitle} draft={actions.draft} tools={textTools} actions={actions}/>}
      {textTools && actions.picture && <QuoteDesigner parent={actions.draft ? (actions.draft.id ? i18nAttribute('编辑标注') : i18nAttribute('写笔记')) : panelTitle} page={pagePaper} text={actions.picture} close={() => actions.setPicture(null)}/>}
      {actions.notice && !actions.draft && !panel && <div role="status" data-reader-control="true" onClick={stopControlEvent}
        className="shuku-reader-control-border pointer-events-none absolute inset-x-0 bottom-[calc(2.5rem+var(--shuku-safe-area-bottom))] z-[65] mx-auto flex min-h-11 w-fit max-w-[92%] items-center gap-2 rounded-2xl border bg-[var(--shuku-reading-paper)] px-4 text-sm shadow-lg">
        {actions.notice.message}
        {actions.notice.noteId && <button type="button" className={noticeActionClass}
          aria-label={i18nAttribute('编辑')} title={i18nAttribute('编辑')} onClick={() => {
          const note = textTools?.notebook.notes.find((row) => row.id === actions.notice?.noteId);
          if (note) actions.openEditor(note);
        }}><Pencil size={19} aria-hidden="true" /></button>}
      </div>}
      {journey && !panel && <VisitBar results={actions.active === null ? undefined : <MatchStepper actions={actions} showList={openSearch} />} journey={journey} visible={controlsVisible} prev={goPrev} next={goNext}
        locate={() => { keepControlsOpen(); setPanel('toc'); }} />}
      {pdfReader && actions.active !== null && !panel && !detail && !actions.selection && !actions.draft && !autoBar && !speechBar &&
        <div data-reader-control="true" data-pdf-search-navigation
          className="shuku-reader-control-border pointer-events-auto absolute inset-x-2 z-30 mx-auto flex w-fit max-w-[95vw] items-center rounded-2xl border bg-[var(--shuku-reading-paper)] p-1 shadow-lg [&>div]:min-w-0 [&>div]:border-b-0"
          style={{ bottom: controlsVisible ? 'calc(var(--shuku-safe-area-bottom) + clamp(6rem,18vh,10.25rem))' : 'calc(var(--shuku-safe-area-bottom) + 1.5rem)' }}>
          <MatchStepper actions={actions} showList={openSearch}/>
          <button type="button" aria-label={i18nAttribute('关闭搜索结果')} className="grid size-11 shrink-0 place-items-center rounded-xl hover:bg-current/5"
            onClick={actions.endMatch}><X size={18}/></button>
        </div>}
      {journey?.footnote && <ReaderFootnoteSheet journey={journey} />}
      {!showNoticeInBookmarks && quickNotice}

      {readerType === 'comic' && scrubTip && resourceNavigation?.pages.length ? (
        <ComicPreview navigation={resourceNavigation} index={Math.round(scrubTip.value / 100 * (resourceNavigation.pages.length - 1))} />
      ) : null}
      {panel ? (
        <div
          aria-hidden="true"
          className="absolute inset-0 z-[25]"
          data-reader-panel-dismiss-layer="true"
          onClick={(event) => {
            event.stopPropagation();
            dismissPanelWithoutFocusRestore();
          }}
        />
      ) : null}

      <div
        className={cn(
          'shuku-reader-safe-controls pointer-events-none absolute inset-x-0 top-0 z-20 py-2 transition duration-200 motion-reduce:transition-none',
          dark ? 'text-[color:var(--visual-reader-text-primary)]' : 'text-stone-900'
        )}
        style={{
          paddingTop: 'calc(0.5rem + var(--shuku-safe-area-top))',
          transform: controlsVisible ? 'translateY(0)' : 'translateY(-100%)',
          opacity: controlsVisible ? 1 : 0
        }}
        data-reader-control="true"
        data-reader-controller="top-minimal"
        aria-hidden={!controlsVisible || Boolean(panel)}
        {...inertWhen(!controlsVisible || Boolean(panel))}
        onClick={stopControlEvent}
      >
        <div
          className={cn('shuku-reader-control-border pointer-events-auto relative mx-auto flex h-12 w-full max-w-5xl items-center justify-between rounded-full border px-1 shadow-sm backdrop-blur-xl', dark ? 'bg-[var(--visual-reader-surface)]' : 'bg-white/80')}
          data-reader-top-bar="true"
          style={customPanel ? { backgroundColor: panelBackground } : undefined}
        >
          <button
            type="button"
            onClick={requestBackFromControl}
            onTouchEnd={requestBackFromControl}
            className={cn('flex h-10 w-10 shrink-0 items-center justify-center rounded-full transition active:scale-[0.97]', dark ? 'hover:bg-white/10' : 'hover:bg-stone-900/5')}
            aria-label={guide ? i18nAttribute('退出逐格阅读') : i18nAttribute("返回详情页")}
          >
            <ChevronLeft size={22} />
          </button>
          {(readerType === 'reflowable' || guide) && <span data-reader-network className="hidden px-1" role="img" aria-label={i18nAttribute('当前网络不可用')} title={i18nAttribute('当前网络不可用')}>
            <WifiOff size={16} aria-hidden />
          </span>}
          {returnToPage(Boolean(pdfReader && readerViewportWidth < 390)) ?? (comicTools ? (
            <button type="button" className="min-h-11 min-w-0 flex-1 truncate px-1 text-start text-sm font-medium"
              onClick={() => setComicTarget({ mode: 'page', index: progress.page - 1 })}
              aria-label={i18nAttribute('跳转到页码')} title={pageLabel}>
              <span className="block truncate">{comicTools.volume || pageLabel}</span>
              {guide && <span className="block truncate text-xs font-normal tabular-nums opacity-70" aria-live="polite">{guideLabel}</span>}
              {!guide && comicTools.volume && (resourceNavigation?.resourceSections.length ?? 0) < 2 &&
                <span className="block truncate text-xs font-normal tabular-nums opacity-70 sm:hidden">{pageLabel}</span>}
            </button>
          ) : (
            <span className={pdfReader ? "pointer-events-none min-w-0 flex-1 truncate px-1 text-start text-sm font-medium" :
              cn("pointer-events-none absolute truncate px-2 text-center text-sm font-medium md:hidden", speech ? "inset-x-24" : "inset-x-12")}>
              {currentNavigationLabel ?? pageLabel}
            </span>
          ))}
          {!guide && readerType === 'comic' && settings.comicMode === 'double' && settings.comicFlow === 'paginated' && resourceNavigation?.toggleSingle ? (
            <button type="button" data-comic-pairing=""
              className={cn("grid size-11 shrink-0 place-items-center rounded-full hover:bg-current/5",
                resourceNavigation.singlePages?.includes(progress.page - 1) && "shuku-reader-accent-text")}
              aria-pressed={Boolean(resourceNavigation.singlePages?.includes(progress.page - 1))}
              aria-label={resourceNavigation.singlePages?.includes(progress.page - 1)
                ? i18nAttribute('恢复第 {value0} 页配对', { value0: progress.page })
                : i18nAttribute('第 {value0} 页单独显示', { value0: progress.page })}
              onClick={() => resourceNavigation.toggleSingle?.(progress.page - 1)}>
              {resourceNavigation.singlePages?.includes(progress.page - 1) ? <BookImage size={19}/> : <BookOpen size={19}/>}
            </button>
          ) : null}
          {comicTools && <button type="button" data-comic-guide=""
            className={cn('grid size-11 shrink-0 place-items-center rounded-full hover:bg-current/5', guide && 'shuku-reader-accent-text')}
            aria-pressed={Boolean(guide)} aria-label={guide ? i18nAttribute('退出逐格阅读') : i18nAttribute('逐格阅读')}
            onClick={() => toggleGuide()}><Scan size={19}/></button>}
          {comicTools && !guide && autoButton}
          {guide && comicTools?.setDefaultDirection && <label
            className="relative grid size-11 shrink-0 place-items-center rounded-full hover:bg-current/5 focus-within:ring-2">
            <ArrowLeftRight size={19} aria-hidden/>
            <select className="absolute inset-0 size-full cursor-pointer opacity-0"
              aria-label={i18nAttribute('所有未指定阅读方向的漫画')} value={readerDirection}
              onChange={event => comicTools.setDefaultDirection?.(event.currentTarget.value === 'rtl' ? 'rtl' : 'ltr')}>
              <optgroup label={i18nAttribute('所有未指定阅读方向的漫画')}>
                <option value="ltr">{i18nAttribute('左至右')}</option>
                <option value="rtl">{i18nAttribute('右至左')}</option>
              </optgroup>
            </select>
          </label>}
          {comicTools ? (
            <button type="button" aria-label={i18nAttribute('本页操作')} className="grid size-11 shrink-0 place-items-center rounded-full hover:bg-current/5"
              onClick={() => setComicTarget({ mode: 'tools', index: progress.page - 1 })}><Ellipsis size={20} /></button>
          ) : null}
          {pdfReader && <button type="button" aria-label={i18nAttribute('识别与翻译')} title={i18nAttribute('识别与翻译')}
            className="flex size-11 shrink-0 items-center justify-center rounded-full hover:bg-current/5"
            onClick={(event) => { event.currentTarget.focus({ preventScroll: true }); setDetail('ocr'); }}><ScanText size={19}/></button>}
          {textTools && <button type="button" className="flex size-11 shrink-0 items-center justify-center rounded-full hover:bg-current/5"
            data-reader-panel-trigger="search" aria-label={i18nAttribute('搜索本书')} onClick={(event) => {
              event.currentTarget.focus({ preventScroll: true });
              openSearch();
            }}><Search size={19}/></button>}
          {textTools && autoButton}
          {speech ? <button type="button" onClick={() => {
            if (pdfReader && speech.status !== 'playing' && speech.status !== 'starting') {
              actions.endMatch();
              comfort.stop();
              enterImmersive();
            }
            speech.toggle();
          }}
            className="ml-auto flex size-11 shrink-0 items-center justify-center rounded-full transition hover:bg-current/5 active:scale-[0.97]"
            aria-label={speech.status === 'starting' ? i18nAttribute('取消朗读') : speech.status === 'playing' ? i18nAttribute('结束朗读') : speech.status === 'paused' ? i18nAttribute('继续朗读') : i18nAttribute('开始朗读')}>
            {speech.status === 'starting' ? <X size={19} /> : speech.status === 'playing' ? <Square size={19} /> : <Headphones size={19} />}
          </button> : null}
        </div>
      </div>

      <div
        className="shuku-reader-bottom-bleed shuku-reader-safe-controls pointer-events-none absolute inset-x-0 z-10 transition duration-200 motion-reduce:transition-none"
        style={{
          transform: controlsVisible || guide ? 'translateY(100%)' : 'translateY(0)',
          opacity: controlsVisible || guide ? 0 : 1
        }}
        aria-hidden={controlsVisible || Boolean(guide)}
      >
        <div className={cn('mx-auto flex h-full items-center gap-3 text-[11px] leading-4 md:text-xs', readerBottomControlsMaxWidth)}
          style={autoBar || speechBar ? { opacity: 1 } : undefined}>
          {speechBar && !controlsVisible ? <div data-reader-control="true" data-pdf-speech={speechBar.status}
            className="shuku-reader-accent-text pointer-events-auto mx-auto grid h-full w-full max-w-sm grid-cols-2 items-center text-sm font-medium [&>button]:flex [&>button]:min-h-11 [&>button]:items-center [&>button]:justify-center [&>button]:gap-1.5 [&>button]:rounded-full [&>button]:hover:bg-current/5">
            <button type="button" onClick={speechBar.status === 'playing' ? speechBar.pause : speechBar.toggle}>
              {speechBar.status === 'playing' ? <><Pause size={18}/>{i18nAttribute('暂停朗读')}</> : <><Play size={18}/>{i18nAttribute('继续朗读')}</>}
            </button>
            <button type="button" onClick={speechBar.stop}><Square size={18}/>{i18nAttribute('结束朗读')}</button>
          </div> : autoBar && !controlsVisible ? <AutoReadBar comfort={comfort} adjust={() => setDetail('auto')}/> : <>
          {textTools && settings.comfort.showTitle && <span className="min-w-0 flex-1 truncate">{textTools.title}</span>}
          {textTools && settings.comfort.showChapter && currentNavigationLabel && <span className="min-w-0 flex-1 truncate">{currentNavigationLabel}</span>}
          {selectedProgressLabel ? <span className="truncate">{selectedProgressLabel}</span> : null}
          {settings.showClock ? <time className="ml-auto shrink-0 tabular-nums">{clockLabel}</time> : null}
          </>}
        </div>
      </div>

      <div
        className={cn(
          'shuku-reader-safe-controls shuku-reader-bottom-console pointer-events-none absolute inset-x-0 bottom-0 pt-2',
          panel ? 'z-40' : 'z-20',
          dark ? 'text-[color:var(--visual-reader-text-primary)]' : 'text-stone-900'
        )}
        style={{
          paddingBottom: 'calc(0.75rem + var(--shuku-safe-area-bottom))',
          transform: controlsVisible ? 'translateY(0)' : 'translateY(100%)',
          opacity: controlsVisible ? 1 : 0
        }}
        data-reader-control="true"
        data-reader-controller="bottom-console"
        data-reader-panel-state={panel ?? 'home'}
        data-reader-expanded={panel ? String(expanded) : undefined}
        aria-hidden={!controlsVisible || Boolean(detail || rename || actions.draft || actions.picture)}
        {...inertWhen(!controlsVisible)}
        onClick={stopControlEvent}
      >
        <div
          ref={panelElementRef}
          role={panel ? 'dialog' : undefined}
          aria-modal={panel ? 'true' : undefined}
          aria-labelledby={panel ? 'reader-panel-title' : undefined}
          tabIndex={panel ? -1 : undefined}
          className={cn('shuku-reader-console-surface shuku-reader-control-border relative mx-auto flex h-full flex-col rounded-[var(--visual-component-reader-controls-outer-radius)] border shadow-[0_8px_28px_rgba(75,54,31,0.10)] md:rounded-[1.35rem]', readerBottomControlsMaxWidth, (panel || readerType !== 'comic') && 'overflow-clip', panel && 'pointer-events-auto')}
          style={{ '--shuku-reader-surface': panelBackground, backgroundColor: panelBackground } as CSSProperties}
          data-reader-console-surface="true"
          data-reader-panel={panel ?? undefined}
          data-reader-workspace={panel ? 'true' : undefined}
          id={panel ? 'reader-panel' : undefined}
        >
          {panel ? (
            <div
              key={panel}
              className="shuku-reader-control-workspace shuku-reader-panel-surface flex min-h-0 min-w-0 flex-1 flex-col overflow-clip overscroll-contain p-[var(--visual-component-reader-controls-content-inset)] md:p-5"
              data-reader-panel-surface="true"
              onClick={stopControlEvent}
              onPointerDownCapture={(event) => {
                panelSwipe.current = null;
                if (!event.isPrimary || event.button !== 0 || !(event.target instanceof Element)) return;
                if (event.target.closest('dialog')) return;
                const handle = Boolean(event.target.closest('[data-reader-handle]'));
                if (!handle && (expanded || event.pointerType === 'mouse' ||
                    event.target.closest('input, textarea, select, [role="slider"], canvas'))) return;
                panelSwipe.current = { x: event.clientX, y: event.clientY, handle };
              }}
              onPointerMoveCapture={(event) => {
                const start = panelSwipe.current;
                if (!start) return;
                const dx = event.clientX - start.x;
                const dy = event.clientY - start.y;
                if (Math.max(Math.abs(dx), Math.abs(dy)) < 12) return;
                panelSwipe.current = null;
                if (Math.abs(dx) >= Math.abs(dy) || (dy > 0 && !start.handle)) return;
                event.currentTarget.setPointerCapture(event.pointerId);
                setExpanded(dy < 0);
              }}
              onPointerCancel={() => { panelSwipe.current = null; }}
              onPointerUp={() => { panelSwipe.current = null; }}
            >
              <div aria-hidden="true" data-reader-handle className="flex h-6 shrink-0 touch-none items-center justify-center -mt-2 cursor-ns-resize">
                <span className="h-1 w-8 rounded-full bg-current opacity-60" />
              </div>
              <div className="reader-setting-header grid shrink-0 grid-cols-[2.75rem_minmax(0,1fr)_2.75rem] items-center text-center">
                {panel === 'toc' && returnToPage(true)}
                <div className="col-start-2 min-w-0">
                  <div id="reader-panel-title" className="text-sm font-semibold">
                    {panelTitle}
                  </div>
                  {panel === 'settings' && offlineReady === false && (
                    <div role="status" className="mt-1 text-xs opacity-75">
                      {i18nAttribute('本机暂时无法离线打开此书')}
                    </div>
                  )}
                  {panel === 'toc' && <div className="reader-list-meta mt-0.5 truncate">{progressDetail}</div>}
                </div>
                <button type="button" onClick={() => { closePanel(); keepControlsOpen(); }} className="flex h-11 w-11 shrink-0 items-center justify-center rounded-full transition active:scale-[0.98] hover:bg-white/10" aria-label={i18nAttribute("关闭面板")}>
                  <X size={18} />
                </button>
              </div>

              {panel === 'toc' && resourceNavigation && journey ? (
                <ReaderContents bookmarks={bookmarks} notes={textTools?.notebook.notes} navigation={resourceNavigation} journey={journey} activeId={currentNavigationItem?.navigationKey}
                  close={(immersive) => { if (immersive) enterImmersive(); else { closePanel(); keepControlsOpen(); } }} />
              ) : null}
              {panel === 'toc' && resourceNavigation && !journey ? (
                <ResourceNavigationPanel
                  pdfFinder={pdfFinder}
                  navigation={resourceNavigation}
                  readerType={readerType}
                  activeItemKey={currentNavigationItem ? navigationItemKey(currentNavigationItem) : null}
                  dark={dark}
                  onJumpItem={(item) => {
                    void jumpToItem(item);
                  }}
                />
              ) : null}

              {panel === 'toc' && !resourceNavigation ? (
                <div data-pwa-scroll="true" className="mt-2 min-h-0 flex-1 overflow-auto overscroll-contain">
                  {pdfFinder ? <PdfPageFinder dark={dark} {...pdfFinder}/> :
                    navItems.length === 0 ? <div className="py-6 text-sm opacity-60"><I18nText>暂无可跳转条目</I18nText></div> : null}
                  <div className="reader-setting-group">
                    {navItems.map((item) => (
                      <button
                        key={`${item.index}-${item.title}`}
                        type="button"
                        aria-current={currentNavigationItem && navigationItemKey(item) === navigationItemKey(currentNavigationItem) ? 'location' : undefined}
                        onClick={() => { void jumpToItem(item); }}
                        className={cn('reader-setting-row', currentNavigationItem && navigationItemKey(item) === navigationItemKey(currentNavigationItem) ? 'shuku-reader-accent-selected' : 'hover:bg-current/5')}
                        style={{ paddingInlineStart: `${0.75 + Math.min(6, item.level ?? 0) * 0.75}rem` }}
                        data-reader-navigation-level={item.level ?? 0}
                      >
                        <FileText aria-hidden className="reader-list-icon"/>
                        <span className="line-clamp-2">{item.title}</span>
                      </button>
                    ))}
                  </div>
                </div>
              ) : null}

              {panel === bookmarkPanel && supportsTextAnnotations ? (
                <ReaderSegmentedControl
                  ariaLabel={i18nAttribute("笔记")}
                  value={notesTab}
                  options={[
                    { value: 'bookmarks', icon: Bookmark, label: i18nAttribute("书签") },
                    { value: 'annotations', icon: Highlighter, label: i18nAttribute("标注") }
                  ]}
                  onChange={(tab) => { setNotesTab(tab); setExpanded(true); }}
                  dark={dark}
                  behavior="tabs"
                  className="mt-1 shrink-0"
                />
              ) : null}

              {panel === bookmarkPanel && (!supportsTextAnnotations || notesTab === 'bookmarks') ? (
                <div role={supportsTextAnnotations ? 'tabpanel' : undefined} aria-label={i18nAttribute("书签")} className="mt-2 flex min-h-0 flex-1 flex-col">
                  {(textTools || readerType === 'pdf') && (orderedBookmarks.length > 0 || bookmarkSearch) &&
                    <LookupField value={bookmarkSearch} update={setBookmarkSearch} label={readerType === 'pdf' ? i18nAttribute('搜索书签名称或页码') : i18nAttribute('搜索书签、章节或原文')}/>}
                  {showNoticeInBookmarks && quickNotice}
                  {bookmarkStatus !== 'saved' ? (
                    <div role="status" className="flex min-h-11 items-center justify-between gap-2 text-xs">
                      {comicTools && (bookmarkStatus === 'failed' || bookmarkStatus === 'offline') ? i18nAttribute('已保存到本机，待同步')
                        : bookmarkStatus === 'pending' ? i18nAttribute('正在同步书签…')
                        : bookmarkStatus === 'offline' ? i18nAttribute('书签已保存在本机，联网后同步')
                        : bookmarkStatus === 'storage-error' ? i18nAttribute('书签未能保存到本机，请检查可用空间后重试')
                        : i18nAttribute('书签同步失败，请重试')}
                      {bookmarkStatus === 'failed' || bookmarkStatus === 'storage-error'
                        ? <button type="button" className="shuku-reader-accent-text min-h-11 shrink-0 px-3" onClick={onRetryBookmarks}>{i18nAttribute('重试')}</button> : null}
                    </div>
                  ) : null}
                  <button
                    type="button"
                    disabled={!canBookmark || !onToggleBookmark}
                    onClick={() => toggleBookmark(false)}
                    className="reader-list-action shrink-0 self-center"
                    aria-label={bookmarkActive ? i18nAttribute("移除当前位置书签") : i18nAttribute("添加当前位置书签")}
                    aria-pressed={bookmarkActive}
                  >
                    <Bookmark size={16} fill={bookmarkActive ? 'currentColor' : 'none'} />
                    {bookmarkActive ? i18nAttribute("移除当前位置") : i18nAttribute("添加当前位置")}
                  </button>
                  <div data-pwa-scroll="true" className="min-h-0 flex-1 overflow-auto overscroll-contain">
                    {orderedBookmarks.length === 0 ? (
                      <div className="flex h-full min-h-40 flex-col items-center justify-center px-5 text-center">
                        <Bookmark size={22} className="opacity-35" />
                        <div className="reader-list-title mt-2"><I18nText>还没有书签</I18nText></div>
                        <div className="reader-list-meta mt-1"><I18nText>保存当前位置后，可从这里快速返回</I18nText></div>
                      </div>
                    ) : (
                      <div className="reader-setting-group">
                        {!visibleBookmarks.length && <p className="p-4 text-center text-sm opacity-70">{i18nAttribute('没有匹配的书签')}</p>}
                        {visibleBookmarks.map((bookmark) => {
                          const active = bookmark.id === currentBookmarkId;
                          const dateLabel = bookmarkDateLabel(bookmark.createdAt, locale);
                          const excerpt = journey ? bookmarkExcerpt(bookmark).trim() : '';
                          return (
                            <div key={bookmark.id} className={cn('reader-setting-row reader-list-row', active && 'bg-[color-mix(in_srgb,var(--shuku-reader-accent)_8%,transparent)]')}>
                              <button
                                type="button"
                                onClick={() => { void jumpToBookmark(bookmark); }}
                                aria-current={active ? (readerType !== 'reflowable' ? 'page' : 'location') : undefined}
                                className="flex min-w-0 flex-1 items-start gap-2.5 py-2.5 pl-3.5 text-left hover:bg-current/5"
                                aria-label={i18nAttribute("跳转到书签：{value0}", { value0: bookmark.pageName ? [bookmark.label, bookmark.pageName].join(' · ') : bookmark.label })}
                              >
                                <Bookmark aria-hidden className={cn('reader-list-icon mt-0.5', active && 'shuku-reader-accent-text')}/>
                                <span className="min-w-0 flex-1">
                                  <span className={cn('block truncate', active && 'shuku-reader-accent-text')}>{bookmark.pageName || bookmark.label}</span>
                                  {excerpt && excerpt !== bookmark.label.trim() && <span className="line-clamp-2 text-sm leading-6 opacity-80">{excerpt}</span>}
                                  <span className="reader-list-meta mt-1 flex flex-wrap items-center gap-x-2">
                                    {bookmark.pageName && <span>{bookmark.label}</span>}
                                    {journey && bookmark.position.presentation.chapter?.title && !bookmark.label.includes(bookmark.position.presentation.chapter.title)
                                      && <span className="truncate">{bookmark.position.presentation.chapter.title}</span>}
                                    <span className="tabular-nums">{clampPercent(bookmark.position.presentation.displayPercent)}%</span>
                                    {dateLabel ? <span>{dateLabel}</span> : null}
                                    {active ? <span><I18nText>当前位置</I18nText></span> : null}
                                  </span>
                                </span>
                              </button>
                              {onRenameBookmark && <button type="button" className="flex w-11 shrink-0 items-center justify-center rounded-xl hover:bg-current/5"
                                aria-label={i18nAttribute('重命名书签')} onClick={(event) => { event.currentTarget.focus({ preventScroll: true }); setRename({ id: bookmark.id, label: bookmark.pageName ?? bookmark.label }); }}><Pencil size={15}/></button>}
                              {onRemoveBookmark ? (
                                <button
                                  type="button"
                                  onClick={() => { if (onRemoveBookmark(bookmark.id)) setBookmarkNotice({ text: i18nAttribute('已删除书签') }); }}
                                  className="flex w-11 shrink-0 items-center justify-center rounded-xl hover:bg-current/5"
                                  aria-label={i18nAttribute("删除书签：{value0}", { value0: bookmark.label })}
                                >
                                  <Trash2 size={15} />
                                </button>
                              ) : null}
                            </div>
                          );
                        })}
                      </div>
                    )}
                  </div>
                </div>
              ) : null}

              {textTools && panel === bookmarkPanel && notesTab === 'annotations' && <ReaderNotes tools={textTools} actions={actions}/>}

              {panel === 'appearance' || panel === 'settings' ? (
                <ReaderPreferencesPanel comicTools={comicTools} layoutAction={layoutAction} key={panel} comfort={comfort} open={setDetail} userId={userId} speechAvailable={Boolean(speech)} panel={panel} settings={settings} readerType={readerType} dark={dark}
                  updateSettings={updateSettings} onResetSettings={onResetSettings} keepControlsOpen={keepControlsOpen}
                  pageWidthMaximum={pageWidthMaximum} mobilePageWidth={mobilePageWidth} wakeLockSupported={wakeLockSupported}
                  canZoom={capabilities?.canZoom !== false} supportedControls={capabilities?.supportedControls} />
              ) : null}

            </div>
          ) : null}

          {/* The shrinking panel must hand touches back to the page outside the remaining controls. */}
          <div className="shuku-reader-console-home shuku-reader-console-bar pointer-events-auto flex min-w-0 shrink-0" data-reader-console-controls="true">
          <div className="flex min-w-0 flex-1 flex-col md:hidden">
            <div data-reader-mobile-progress-controls="true" className="px-2 pb-1 pt-2">
              <div className="flex min-w-0 items-center gap-1">
                <button
                  type="button"
                  aria-label={i18nAttribute(leftChapterLabel)}
                  data-reader-chapter-target={leftChapter?.href ?? leftChapter?.index}
                  disabled={!canNavigateFromConsole(leftDirection, leftChapter)}
                  onClick={() => { void navigateFromConsole(leftDirection, leftChapter); }}
                  className={cn('flex h-11 w-11 shrink-0 items-center justify-center rounded-full transition active:scale-[0.97] disabled:opacity-35', dark ? 'hover:bg-white/10' : 'hover:bg-stone-900/5')}
                >
                  <ChevronLeft size={20} />
                </button>
              {progressSlider('h-7 min-w-0 flex-1')}
                <button
                  type="button"
                  aria-label={i18nAttribute(rightChapterLabel)}
                  data-reader-chapter-target={rightChapter?.href ?? rightChapter?.index}
                  disabled={!canNavigateFromConsole(rightDirection, rightChapter)}
                  onClick={() => { void navigateFromConsole(rightDirection, rightChapter); }}
                  className={cn('flex h-11 w-11 shrink-0 items-center justify-center rounded-full transition active:scale-[0.97] disabled:opacity-35', dark ? 'hover:bg-white/10' : 'hover:bg-stone-900/5')}
                >
                  <ChevronRight size={20} />
                </button>
              </div>
            </div>

            <div data-reader-console-nav="true" className="shuku-reader-control-border grid min-h-[4.75rem] grid-cols-4 border-t px-2 py-1">
              <ReaderControlNavButton icon={ListTree} label={i18nAttribute("目录")} selected={panel === 'toc'} expanded={panel === 'toc'} panelTrigger="toc" onClick={(event) => togglePanel('toc', event.currentTarget)} dark={dark} />
              <ReaderControlNavButton
                icon={readerType === 'reflowable' ? NotebookPen : Bookmark}
                label={bookmarkTabLabel}
                active={bookmarkActive}
                selected={panel === bookmarkPanel}
                expanded={panel === bookmarkPanel}
                panelTrigger={bookmarkPanel}
                onClick={(event) => {
                  setNotesTab('bookmarks');
                  togglePanel(bookmarkPanel, event.currentTarget);
                }}
                dark={dark}
              />
              <ReaderControlNavButton icon={Palette} label={i18nAttribute("外观")} selected={panel === 'appearance'} expanded={panel === 'appearance'} panelTrigger="appearance" onClick={(event) => togglePanel('appearance', event.currentTarget)} dark={dark} />
              <ReaderControlNavButton icon={Settings} label={i18nAttribute("设置")} ariaLabel={i18nAttribute("阅读设置")} selected={panel === 'settings'} expanded={panel === 'settings'} panelTrigger="settings" onClick={(event) => togglePanel('settings', event.currentTarget)} dark={dark} />
            </div>
          </div>

          <div className="hidden h-full w-full items-stretch md:flex">
            {readerType !== 'reflowable' || navItems.length > 0 || resourceNavigation ? (
              <ReaderControlNavButton layout="dock" icon={ListTree} label={i18nAttribute("目录")} selected={panel === 'toc'} expanded={panel === 'toc'} panelTrigger="toc" onClick={(event) => togglePanel('toc', event.currentTarget)} dark={dark} />
            ) : null}
            <ReaderControlNavButton layout="dock" icon={readerType === 'reflowable' ? NotebookPen : Bookmark} label={bookmarkTabLabel} active={bookmarkActive} selected={panel === bookmarkPanel} expanded={panel === bookmarkPanel} panelTrigger={bookmarkPanel} onClick={(event) => { setNotesTab('bookmarks'); togglePanel(bookmarkPanel, event.currentTarget); }} dark={dark} />
            <div className="min-w-0 flex-1 items-center gap-2 px-2 md:flex lg:px-4">
            <button type="button" aria-label={i18nAttribute(leftChapterLabel)} data-reader-chapter-target={leftChapter?.href ?? leftChapter?.index} disabled={!canNavigateFromConsole(leftDirection, leftChapter)} onClick={() => { void navigateFromConsole(leftDirection, leftChapter); }} className={cn('flex h-11 w-11 shrink-0 items-center justify-center rounded-full transition active:scale-[0.97] disabled:opacity-35', dark ? 'hover:bg-white/10' : 'hover:bg-stone-900/5')}>
              <ChevronLeft size={20} />
            </button>
            <div className="min-w-0 flex-1">
              <div className="mb-0.5 flex items-center justify-between gap-3 text-[11px] opacity-60">
                <span className="truncate">{currentNavigationLabel ?? locationLabel ?? pageLabel}</span>
                <span className="shrink-0 tabular-nums">{precisePercent(progress.percent, readerType, locale)}%</span>
              </div>
              {progressSlider('h-6 w-full min-w-0')}
            </div>
            <button type="button" aria-label={i18nAttribute(rightChapterLabel)} data-reader-chapter-target={rightChapter?.href ?? rightChapter?.index} disabled={!canNavigateFromConsole(rightDirection, rightChapter)} onClick={() => { void navigateFromConsole(rightDirection, rightChapter); }} className={cn('flex h-11 w-11 shrink-0 items-center justify-center rounded-full transition active:scale-[0.97] disabled:opacity-35', dark ? 'hover:bg-white/10' : 'hover:bg-stone-900/5')}>
              <ChevronRight size={20} />
            </button>
            </div>
            <ReaderControlNavButton layout="dock" icon={Palette} label={i18nAttribute("外观")} selected={panel === 'appearance'} expanded={panel === 'appearance'} panelTrigger="appearance" onClick={(event) => togglePanel('appearance', event.currentTarget)} dark={dark} />
            <ReaderControlNavButton layout="dock" icon={Settings} label={i18nAttribute("设置")} ariaLabel={i18nAttribute("阅读设置")} selected={panel === 'settings'} expanded={panel === 'settings'} panelTrigger="settings" onClick={(event) => togglePanel('settings', event.currentTarget)} dark={dark} />
          </div>
            </div>


        </div>
      </div>
      </div>
    </div>
  );
}

function ResourceNavigationPanel({ navigation, readerType, activeItemKey, dark, onJumpItem, pdfFinder }: {
  navigation: ReaderResourceNavigation;
  readerType: ReaderKind;
  activeItemKey: string | null;
  dark: boolean;
  onJumpItem: (item: ReaderNavigationItem) => void;
  pdfFinder?: PdfPageFinderProps;
}) {
  const { t: i18nAttribute } = useAttributeI18n();
  const showResources = navigation.resourceSections.length > 1;
  const idleText = navigation.loading ? '正在切换...' : null;
  const isComic = readerType === 'comic';
  const pages = <ResourceNavigationGroup title={pdfFinder ? null : isComic ? (showResources ? i18nAttribute("页码") : null) : (showResources ? i18nAttribute("当前资源章节") : i18nAttribute("章节"))}>
    {navigation.pages.length === 0 ? <div className="py-6 text-sm opacity-60">{isComic ? i18nAttribute("暂无可跳转页码") : i18nAttribute("暂无可跳转章节")}</div> : null}
    {isComic ? (
      <ComicPageGrid navigation={navigation} dark={dark} onJump={onJumpItem}
        current={navigation.pages.find((item) => navigationItemKey(item) === activeItemKey)?.index ?? 0} />
    ) : (
    <div className="space-y-1">
      {navigation.pages.map((item, itemIndex) => (
        <button
          key={item.navigationKey ?? navigationItemKey(item)}
          type="button"
          aria-current={activeItemKey && navigationItemKey(item) === activeItemKey ? 'location' : undefined}
          disabled={navigation.loading || (!isComic && !item.href)}
          onClick={() => onJumpItem(item)}
          className={cn(
            'flex min-h-11 w-full items-center gap-3 rounded-xl px-3 py-2.5 text-left text-sm transition active:scale-[0.99] disabled:cursor-wait disabled:opacity-60',
            activeItemKey && navigationItemKey(item) === activeItemKey ? 'shuku-reader-accent-solid' : dark ? 'shuku-reader-control-border border bg-white/[0.05] hover:bg-white/10' : 'shuku-reader-control-border border bg-white/55 hover:bg-white/80'
          )}
          style={{ paddingInlineStart: `${0.75 + Math.min(6, item.level ?? 0) * 0.75}rem` }}
          data-reader-navigation-level={item.level ?? 0}
        >
          <span className="w-9 shrink-0 tabular-nums opacity-60">{readerType === 'pdf' ? item.index : itemIndex + 1}</span>
              <span className="line-clamp-2">{item.title}</span>
        </button>
      ))}
    </div>
    )}
      </ResourceNavigationGroup>;

  return (
    <div data-pwa-scroll="true" className="mt-2 min-h-0 flex-1 overflow-auto overscroll-contain">
      {idleText ? <div className="reader-list-meta mb-2 px-1">{idleText}</div> : null}
      {showResources && !isComic ? (
        <ResourceNavigationGroup title={i18nAttribute("资源")}>
          <ResourceSelect
            items={navigation.resourceSections.map((resource, index) => ({
              id: resource.id,
              title: resource.title || (isComic
                ? i18nAttribute("第 {value0} 话", { value0: index + 1 })
                : i18nAttribute("第 {value0} 资源", { value0: index + 1 }))
            }))}
            value={navigation.currentResourceId}
            onChange={navigation.onSelectResource}
            disabled={navigation.loading}
            dark={dark}
            className="w-full"
          />
        </ResourceNavigationGroup>
      ) : null}

      {showResources && isComic ? (
        <ResourceNavigationGroup title={isComic ? i18nAttribute("资源/话") : i18nAttribute("资源")}>
          <div className="reader-setting-group">{navigation.resourceSections.map((resource, index) => (
            <button
              key={resource.id}
              type="button"
              disabled={navigation.loading}
              onClick={() => navigation.onSelectResource(resource.id)}
              aria-pressed={resource.id === navigation.currentResourceId}
              className={cn('reader-setting-row disabled:opacity-60', resource.id === navigation.currentResourceId ? 'shuku-reader-accent-selected' : 'hover:bg-current/5')}
            >
              <BookImage aria-hidden className="reader-list-icon"/>
              <span className="min-w-0 flex-1">
                <span className="block truncate">{resource.title || (isComic
                  ? i18nAttribute("第 {value0} 话", { value0: index + 1 })
                  : i18nAttribute("第 {value0} 资源", { value0: index + 1 }))}</span>
                <span className="reader-list-meta mt-0.5 block truncate">{resource.pageCount || 0} {isComic ? i18nAttribute("页") : i18nAttribute("章")}</span>
              </span>
            </button>
          ))}</div>
        </ResourceNavigationGroup>
      ) : null}

      {pdfFinder ? <PdfPageFinder dark={dark} {...pdfFinder} chapters={navigation.pages.length ? pages : null}/> : pages}
    </div>
  );
}

function ResourceNavigationGroup({ title, children }: { title: string | null; children: ReactNode }) {
  return (
    <section className="mb-3">
      {title && <h3 className="reader-list-meta mb-1.5 px-1">{title}</h3>}
      {children}
    </section>
  );
}
