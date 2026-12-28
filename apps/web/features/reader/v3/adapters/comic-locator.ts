import type { ReaderOpaqueLocator, ReaderPositionReport } from '@shuku/reader-core';
import { parseStandardReaderLocator, standardLocatorPosition, standardLocatorProgression } from '../../../../lib/reader/v5-locator';
import type { Region } from './comic-image-region';
import type { ComicPageMeta } from './comic-model';

/** Keep a picture's reading line out of the ebook's resource progression. */
export function imageChapterLocator(value: ReaderOpaqueLocator): ReaderOpaqueLocator {
  const locator = parseStandardReaderLocator(value);
  if (!locator?.type.startsWith('image/')) return value;
  const saved = locator.locations.chapterProgression;
  const progression = typeof saved === 'number' && saved >= 0 && saved <= 1 ? saved : 0;
  return { href: locator.href, type: 'application/xhtml+xml', locations: { progression } };
}

export function comicPageOffset(report: ReaderPositionReport) {
  const locator = parseStandardReaderLocator(report.locator);
  return locator?.type.startsWith('image/') ? standardLocatorProgression(locator) ?? 0 : 0;
}

const regionPrefix = 'xywh=percent:';

export function comicBookmarkRegion(report: ReaderPositionReport): Region | null {
  const fragments = parseStandardReaderLocator(report.locator)?.locations.fragments;
  if (!Array.isArray(fragments)) return null;
  const fragment = fragments.find((item) => typeof item === 'string' && item.startsWith(regionPrefix));
  if (typeof fragment !== 'string') return null;
  const fields = fragment.slice(regionPrefix.length).split(',');
  if (fields.length !== 4 || fields.some((field) => !field.trim())) return null;
  const [left, top, width, height] = fields.map((field) => Number(field) / 100);
  if (!(left >= 0 && top >= 0 && width > 0 && height > 0 && left + width <= 1 + 1e-12 && top + height <= 1 + 1e-12)) return null;
  return { left, top, right: Math.min(1, left + width), bottom: Math.min(1, top + height) };
}

export function comicRegionPosition(report: ReaderPositionReport, region: Region): ReaderPositionReport {
  const { left, top, right, bottom } = region;
  const locations = parseStandardReaderLocator(report.locator)?.locations;
  if (!locations || !(left >= 0 && top >= 0 && left < right && top < bottom && right <= 1 && bottom <= 1)) {
    throw new Error('INVALID_COMIC_REGION');
  }
  const other = Array.isArray(locations.fragments)
    ? locations.fragments.filter((value) => typeof value === 'string' && !value.startsWith(regionPrefix)) : [];
  const fragments = [...other, regionPrefix + [left, top, right - left, bottom - top].map((n) => n * 100).join(',')];
  return { ...report, locator: { ...report.locator, locations: { ...locations, fragments } } };
}

function pageHref(href: string) {
  return href.split(/[?#]/, 1)[0];
}

/** Match the publication link first. Readium's locatorFromLink can omit position. */
export function comicPageResolver(pages: readonly (Pick<ComicPageMeta, 'pageIndex' | 'resourceHref'> & { chapterHref?: string })[]) {
  const byHref = new Map<string, number[]>();
  const byIndex = new Map<number, string>();
  for (const { pageIndex, resourceHref, chapterHref } of pages) {
    const href = pageHref(resourceHref || `pages/${pageIndex}`);
    const group = byHref.get(href) ?? [];
    group.push(pageIndex);
    byHref.set(href, group);
    if (chapterHref) byHref.set(pageHref(chapterHref), group);
    byIndex.set(pageIndex, href);
  }
  return (report: ReaderPositionReport) => {
    const locator = parseStandardReaderLocator(report.locator);
    if (!locator) return null;
    const group = byHref.get(pageHref(locator.href));
    const index = (standardLocatorPosition(locator) ?? 0) - 1;
    const offset = group && !locator.type.startsWith('image/')
      ? Math.min(group.length - 1, Math.floor((standardLocatorProgression(locator) ?? 0) * group.length)) : 0;
    const pageIndex = locator.type.startsWith('image/') && byIndex.get(index) === pageHref(locator.href)
      ? index : group?.[offset] ?? index;
    const href = byIndex.get(pageIndex);
    return href ? { pageIndex, bookmarkId: `comic:position:${href}:${pageIndex}` } : null;
  };
}
