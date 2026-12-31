import {
  inheritReaderPreferences,
  resetReaderPreferences,
  normalizeReaderPreferences,
  READER_PREFERENCES_VERSION,
  READER_SETTINGS_CATALOG,
  type ReaderPreferences
} from '@shuku/reader-core';
import { userDevicePreferenceKey } from './user-preferences';

export const READER_DEVICE_PREFERENCES_KEY = 'shuku:reader:device-defaults';

type Comic = ReaderPreferences['comic'];
type Layout = Pick<Comic, 'spreadMode' | 'imageFit'>;
export type ComicBookScope = {
  bookId: string;
  resourceId: string;
  direction?: Comic['direction'] | null;
  landscape: boolean;
  resumeAtLine?: boolean;
};
type ComicResourceScope = Pick<ComicBookScope, 'bookId' | 'resourceId'>;
export type ComicGuidePosition = { page: number; index: number; point?: { x: number; y: number } };
type ComicBookRecord = {
  schemaVersion: typeof READER_PREFERENCES_VERSION;
  comic?: Comic;
  manualDirection?: Comic['direction'];
  portrait?: Layout;
  landscape?: Layout;
  singlePages?: Record<string, number[]>;
  guide?: ComicGuidePosition & { resourceId: string };
};

function bookKey(userId: string, scope: ComicResourceScope) {
  return `${userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, userId)}:comic:${encodeURIComponent(scope.bookId)}`;
}

function bookRecord(userId: string, scope: ComicResourceScope): ComicBookRecord {
  try {
    const stored = window.localStorage.getItem(bookKey(userId, scope));
    if (stored) {
      const record: ComicBookRecord = JSON.parse(stored);
      if (record?.schemaVersion === READER_PREFERENCES_VERSION) return record;
    }
  } catch {
    // Keep a damaged record untouched until the user explicitly changes a setting.
  }
  return { schemaVersion: READER_PREFERENCES_VERSION };
}

function bookPreferences(defaults: ReaderPreferences, record: ComicBookRecord, scope: ComicBookScope): ReaderPreferences {
  const layout = scope.landscape ? record.landscape : record.portrait;
  const direction = record.manualDirection === 'ltr' || record.manualDirection === 'rtl'
    ? record.manualDirection : scope.direction ?? defaults.comic.direction;
  try {
    return normalizeReaderPreferences({ comic: {
      ...record.comic, direction,
      flow: record.comic?.flow ?? (scope.resumeAtLine ? 'scrolled' : defaults.comic.flow),
      spreadMode: layout?.spreadMode ?? defaults.comic.spreadMode,
      imageFit: layout?.imageFit ?? defaults.comic.imageFit
    } }, defaults);
  } catch {
    return { ...defaults, comic: { ...defaults.comic, direction } };
  }
}

export function readComicGuide(userId: string, scope: ComicResourceScope): ComicGuidePosition | undefined {
  const guide = bookRecord(userId, scope).guide;
  if (!guide || typeof guide.resourceId !== 'string' || !Number.isSafeInteger(guide.page) || guide.page < 0
      || !Number.isSafeInteger(guide.index) || guide.index < 0) return;
  if (guide.resourceId !== scope.resourceId) return { page: 0, index: 0 };
  const { page, index, point } = guide;
  const valid = (value: number) => Number.isFinite(value) && value >= 0 && value <= 1;
  return point && valid(point.x) && valid(point.y) ? { page, index, point } : { page, index };
}

export function rememberComicGuide(userId: string, scope: ComicResourceScope, position?: ComicGuidePosition) {
  const record = bookRecord(userId, scope);
  const guide = position && { resourceId: scope.resourceId, page: position.page, index: position.index, point: position.point };
  if (JSON.stringify(record.guide) !== JSON.stringify(guide)) {
    window.localStorage.setItem(bookKey(userId, scope), JSON.stringify({ ...record, guide }));
  }
}

function doubleTapKey(userId: string) {
  return userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, userId) + ':comic-double-tap';
}

const doubleTapOptions = READER_SETTINGS_CATALOG.optionGroups.READER_COMIC_DOUBLE_TAP_OPTIONS;
export type ComicDoubleTapAction = typeof doubleTapOptions[number]['value'];

export function readComicDoubleTap(userId: string): ComicDoubleTapAction {
  try {
    const stored = window.localStorage.getItem(doubleTapKey(userId));
    return doubleTapOptions.find(option => option.value === stored)?.value ?? 'off';
  } catch { return 'off'; }
}

export function writeComicDoubleTap(userId: string, action: ComicDoubleTapAction) {
  if (action === 'off') window.localStorage.removeItem(doubleTapKey(userId));
  else window.localStorage.setItem(doubleTapKey(userId), action);
}

export function followsComicDeviceDirection(userId: string, scope: ComicResourceScope, declared?: Comic['direction'] | null) {
  const manual = bookRecord(userId, scope).manualDirection;
  return !declared && manual !== 'ltr' && manual !== 'rtl';
}

export function readComicSinglePages(userId: string, scope: ComicResourceScope): number[] {
  const pages = bookRecord(userId, scope).singlePages?.[scope.resourceId];
  return Array.isArray(pages) ? [...new Set(pages.filter((page) => Number.isSafeInteger(page) && page >= 0))].sort((a, b) => a - b) : [];
}

export function toggleComicSinglePage(userId: string, scope: ComicResourceScope, index: number): number[] {
  const record = bookRecord(userId, scope);
  const previous = readComicSinglePages(userId, scope);
  const pages = previous.includes(index) ? previous.filter((page) => page !== index) : [...previous, index].sort((a, b) => a - b);
  const singlePages = { ...record.singlePages, [scope.resourceId]: pages };
  if (!pages.length) delete singlePages[scope.resourceId];
  window.localStorage.setItem(bookKey(userId, scope), JSON.stringify({ ...record, singlePages }));
  return pages;
}

export function readDeviceReaderPreferences(userId: string, fallback: unknown, scope?: ComicBookScope): ReaderPreferences {
  const defaults = deviceDefaults(userId, fallback);
  return scope ? bookPreferences(defaults, bookRecord(userId, scope), scope) : defaults;
}

function deviceDefaults(userId: string, fallback: unknown): ReaderPreferences {
  const inherited = inheritReaderPreferences(fallback);
  if (typeof window === 'undefined' || !userId) return inherited;
  try {
    const key = userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, userId);
    const stored = window.localStorage.getItem(key);
    if (!stored) return inherited;
    const source: unknown = JSON.parse(stored);
    if (source === null || typeof source !== 'object' || Array.isArray(source)
      || !('schemaVersion' in source) || source.schemaVersion !== READER_PREFERENCES_VERSION) return inherited;
    const preferences = normalizeReaderPreferences(source, inherited);
    const encoded = JSON.stringify(preferences);
    if (encoded !== stored) window.localStorage.setItem(key, encoded);
    return preferences;
  } catch {
    return inherited;
  }
}

export function writeDeviceReaderPreferences(userId: string, preferences: ReaderPreferences, scope?: ComicBookScope, fallback?: unknown) {
  if (typeof window === 'undefined' || !userId) return;
  let normalized = normalizeReaderPreferences(preferences);
  if (scope) {
    const defaults = deviceDefaults(userId, fallback);
    const record = bookRecord(userId, scope);
    const previous = bookPreferences(defaults, record, scope).comic;
    const comic = normalized.comic;
    if (JSON.stringify(comic) !== JSON.stringify(previous)) {
      const layout = { spreadMode: comic.spreadMode, imageFit: comic.imageFit };
      window.localStorage.setItem(bookKey(userId, scope), JSON.stringify({
        ...record, comic,
        manualDirection: previous.direction === comic.direction ? record.manualDirection : comic.direction,
        [scope.landscape ? 'landscape' : 'portrait']: layout
      }));
    }
    normalized = { ...normalized, comic: defaults.comic };
  }
  window.localStorage.setItem(
    userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, userId),
    JSON.stringify(normalized)
  );
  window.dispatchEvent(new CustomEvent('shuku:reader-device-preferences-changed', {
    detail: { userId, preferences: normalized }
  }));
}

export function clearDeviceReaderPreferences(
  userId: string, fallback: unknown = {}, scope?: ComicResourceScope, format?: 'reflowable' | 'comic' | 'pdf'
) {
  if (typeof window === 'undefined' || !userId) return;
  if (scope) window.localStorage.removeItem(bookKey(userId, scope));
  if (!format || format === 'comic') writeComicDoubleTap(userId, 'off');
  const current = readDeviceReaderPreferences(userId, fallback);
  if (format) {
    const reset = resetReaderPreferences(current, fallback);
    const { turnSeconds, scrollSpeed } = current.epub.comfort;
    writeDeviceReaderPreferences(userId, {
      ...reset,
      epub: format === 'reflowable' ? reset.epub : {
        ...current.epub, comfort: { ...reset.epub.comfort, turnSeconds, scrollSpeed }
      },
      comic: format === 'comic' && !scope ? reset.comic : current.comic,
      pdf: current.pdf,
      speech: format === 'comic' ? current.speech : reset.speech
    });
    return;
  }
  if (current.epub.personal.themes.length || current.epub.personal.fonts.length) {
    writeDeviceReaderPreferences(userId, resetReaderPreferences(current, fallback));
    return;
  }
  window.localStorage.removeItem(userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, userId));
  window.dispatchEvent(new CustomEvent('shuku:reader-device-preferences-changed', {
    detail: { userId, preferences: null }
  }));
}
