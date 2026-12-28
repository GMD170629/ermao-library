import { comicVisualSpreadPages } from '../../../../lib/comic-reading-order';
import { READER_SAFETY_RULES, READER_SAFETY_RULE_IDS, type ReaderPreferences } from '@shuku/reader-core';
import type { ReaderSafetyFailure } from '../security/reader-safety-policy';

export const COMIC_RESOURCE_CHANGED = READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.COMIC_MANIFEST_REVISION].errorCode;
const COMIC_RESOURCE_CORRUPT = READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.COMIC_RESOURCE_INTEGRITY].errorCode;
const PUBLICATION_CORRUPT = READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.EPUB_RESOURCE_INTEGRITY].errorCode;
const COMIC_RESOURCE_LIMIT = READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.COMIC_PAGE_MAX_COUNT].errorCode;
const COMIC_PAGE_BLOCKED = READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.COMIC_PAGE_MAX_BYTES].errorCode;
const COMIC_MIME_MISMATCH = READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.COMIC_PAGE_MIME].errorCode;
const COMIC_SECURITY_REJECTED = READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.COMIC_ARCHIVE_STRUCTURE].errorCode;
const PUBLICATION_SECURITY_REJECTED = READER_SAFETY_RULES[READER_SAFETY_RULE_IDS.REFLOWABLE_REJECT_XML_ENTITY].errorCode;

export function comicSafetyPlaceholderMessage(code: ReaderSafetyFailure['code']): string {
  if (code === COMIC_RESOURCE_CORRUPT || code === PUBLICATION_CORRUPT) {
    return '漫画资源已损坏，无法显示。';
  }
  if (code === COMIC_RESOURCE_LIMIT || code === COMIC_PAGE_BLOCKED) {
    return '漫画资源超过阅读器的处理限制。';
  }
  if (code === COMIC_MIME_MISMATCH) {
    return '漫画页面格式不受当前解码器支持。';
  }
  if (code === COMIC_SECURITY_REJECTED || code === PUBLICATION_SECURITY_REJECTED) {
    return '漫画页面包含无法在当前安全隔离边界内处理的风险内容。';
  }
  return '漫画页面因资源错误无法显示。';
}

export type ComicPageMeta = {
  pageIndex: number;
  resourceHref?: string;
  chapterProgression?: number;
  title?: string;
  mimeType?: string;
  width?: number | null;
  height?: number | null;
  size?: number | null;
  safetyError?: ReaderSafetyFailure;
};

export type ComicImageFit = 'width' | 'height' | 'contain' | 'original';
export type ComicPairingPolicy = 'paired-from-first' | 'cover-single';

export type ComicSlice = 'whole' | 'left' | 'right';
export type ComicDisplayUnit = { anchor: number; pages: number[]; visualPages: number[]; slice: ComicSlice };

/** Presentation stops can share a physical page. Progress, bookmarks and links always use its original index. */
export function comicDisplayLayout(
  ordered: number[],
  preferences: Pick<ReaderPreferences['comic'], 'flow' | 'spreadMode' | 'direction' | 'coverSingle' | 'widePageMode'> | undefined,
  wide: ReadonlySet<number>, singles: ReadonlySet<number>
) {
  const mode = preferences?.flow === 'paginated' ? preferences.spreadMode : 'single';
  const wideMode = preferences?.flow === 'paginated' ? preferences.widePageMode : 'whole';
  const direction = preferences?.direction ?? 'ltr';
  const coverSingle = preferences?.coverSingle ?? false;
  const units: ComicDisplayUnit[] = [];
  const firstUnit: number[] = [];
  const standalone = (page: number) => wide.has(page) || singles.has(page) || coverSingle && page === ordered[0];
  for (let index = 0; index < ordered.length;) {
    const anchor = ordered[index];
    const pair = mode === 'double' && index + 1 < ordered.length && !standalone(anchor) && !standalone(ordered[index + 1]);
    const pages = pair ? [anchor, ordered[index + 1]] : [anchor];
    const visualPages = comicVisualSpreadPages(pages, direction);
    for (const page of pages) firstUnit[page] = units.length;
    if (wideMode !== 'whole' && wide.has(anchor)) {
      units.push({ anchor, pages, visualPages, slice: wideMode === 'ltr' ? 'left' : 'right' });
      units.push({ anchor, pages, visualPages, slice: wideMode === 'ltr' ? 'right' : 'left' });
    } else units.push({ anchor, pages, visualPages, slice: 'whole' });
    index += pages.length;
  }
  return { units, firstUnit };
}

export function comicPageSlotSizing(mode: 'single' | 'double') {
  const width = mode === 'double' ? '50%' : '100%';
  return { flex: mode === 'double' ? '1 1 50%' : '0 1 100%', maxWidth: width, width };
}

export function comicImageSizing(fit: ComicImageFit, layoutMode: 'single' | 'double' = 'single') {
  const doublePage = layoutMode === 'double';
  return {
    display: 'block',
    height: doublePage && fit !== 'original' ? '100%' : fit === 'height' || fit === 'contain' ? '100%' : 'auto',
    maxHeight: '100%',
    maxWidth: '100%',
    objectFit: 'contain',
    width: doublePage ? 'auto' : fit === 'width' || fit === 'contain' ? '100%' : 'auto'
  } as const;
}

export function comicOrderedPages(pageCount: number) {
  return Array.from({ length: Math.max(0, Math.round(pageCount)) }, (_, index) => index);
}

export function comicNormalizePage(orderedPages: number[], page: number, mode: 'single' | 'double', pairing: ComicPairingPolicy = 'paired-from-first') {
  if (!orderedPages.length) return 0;
  const clamped = Math.max(orderedPages[0], Math.min(orderedPages.at(-1) ?? orderedPages[0], Math.round(Number.isFinite(page) ? page : 0)));
  if (mode === 'single') return clamped;
  const firstPair = orderedPages[0] + (pairing === 'cover-single' ? 1 : 0);
  return clamped <= firstPair ? clamped : clamped - (clamped - firstPair) % 2;
}

export function comicAdjacentSpreadPage(orderedPages: number[], page: number, mode: 'single' | 'double', offset: -1 | 1, pairing: ComicPairingPolicy = 'paired-from-first') {
  const current = comicNormalizePage(orderedPages, page, mode, pairing);
  // The manifest always uses contiguous physical indices, including failed pages.
  const index = current - orderedPages[0];
  const paired = mode === 'double' && !(pairing === 'cover-single' && index === 0);
  const adjacent = orderedPages[index + (offset < 0 ? -1 : paired ? 2 : 1)];
  return adjacent === undefined ? current : comicNormalizePage(orderedPages, adjacent, mode, pairing);
}

export function comicSpreadPages(orderedPages: number[], page: number, mode: 'single' | 'double', pairing: ComicPairingPolicy = 'paired-from-first') {
  const normalized = comicNormalizePage(orderedPages, page, mode, pairing);
  if (!orderedPages.length) return [];
  const index = normalized - orderedPages[0];
  if (mode === 'single') return [normalized];
  if (pairing === 'cover-single' && index === 0) return [normalized];
  return orderedPages.slice(index, index + 2);
}

export function comicVisualPages(orderedPages: number[], page: number, mode: 'single' | 'double', direction: 'ltr' | 'rtl', pairing: ComicPairingPolicy = 'paired-from-first') {
  return comicVisualSpreadPages(comicSpreadPages(orderedPages, page, mode, pairing), direction);
}

/** Current spread plus exactly one adjacent spread on either side. */
export function comicCacheWindow(orderedPages: number[], page: number, mode: 'single' | 'double', pairing: ComicPairingPolicy = 'paired-from-first') {
  const current = comicNormalizePage(orderedPages, page, mode, pairing);
  const previous = comicAdjacentSpreadPage(orderedPages, current, mode, -1, pairing);
  const next = comicAdjacentSpreadPage(orderedPages, current, mode, 1, pairing);
  return [...new Set([
    ...comicSpreadPages(orderedPages, previous, mode, pairing),
    ...comicSpreadPages(orderedPages, current, mode, pairing),
    ...comicSpreadPages(orderedPages, next, mode, pairing)
  ])].sort((left, right) => left - right);
}

export function comicPreloadWindow(orderedPages: number[], page: number, mode: 'single' | 'double', pairing: ComicPairingPolicy = 'paired-from-first') {
  const current = comicNormalizePage(orderedPages, page, mode, pairing);
  const next = comicAdjacentSpreadPage(orderedPages, current, mode, 1, pairing);
  const previous = comicAdjacentSpreadPage(orderedPages, current, mode, -1, pairing);
  const visible = new Set(comicSpreadPages(orderedPages, current, mode, pairing));
  return [...new Set([
    ...comicSpreadPages(orderedPages, next, mode, pairing),
    ...comicSpreadPages(orderedPages, previous, mode, pairing)
  ])].filter((candidate) => !visible.has(candidate));
}

export function comicPagePercent(page: number, orderedPages: number[], mode: 'single' | 'double' = 'single', pairing: ComicPairingPolicy = 'paired-from-first') {
  if (!orderedPages.length) return 0;
  if (orderedPages.length === 1) return 100;
  const visibleLastPage = comicSpreadPages(orderedPages, page, mode, pairing).at(-1) ?? page;
  const index = visibleLastPage - orderedPages[0];
  return (index / (orderedPages.length - 1)) * 100;
}

export function comicPageForProgress(progression: number, orderedPages: number[]) {
  if (!orderedPages.length) return 0;
  const index = Math.round(Math.max(0, Math.min(1, progression)) * (orderedPages.length - 1));
  return orderedPages[index] ?? orderedPages[0];
}
