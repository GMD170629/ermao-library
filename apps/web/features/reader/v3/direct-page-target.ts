import type { ReaderUnit } from './api';

export function requestedPageNumber(value: string | number | null, pageCount: number | null): number | null {
  if (value === null || (typeof value === 'string' && !/^\d+$/.test(value))) return null;
  const pageNumber = Number(value);
  if (!Number.isSafeInteger(pageNumber) || pageNumber < 1 || pageNumber > 2_147_483_647) return null;
  if (pageCount !== null && (!Number.isSafeInteger(pageCount) || pageNumber > pageCount)) return null;
  return pageNumber;
}

export function pdfPageAtProgress(progression: number, pageCount: number): number {
  return Math.round(Math.max(0, Math.min(1, progression)) * (pageCount - 1)) + 1;
}

// The catalog index orders chapters. PDF.js takes the one-based page in the destination.
export function pdfChapterTargets(units: readonly ReaderUnit[], pageCount: number | null) {
  return units.flatMap(({ id, href, title, metadata }) => {
    const target = href?.trim();
    // Only old page lists lack a PDF destination. A broken destination must
    // never silently send the reader to a different metadata page.
    const value = target?.startsWith('#page=') ? target.slice('#page='.length)
      : typeof metadata.pageNumber === 'number' ? metadata.pageNumber : null;
    const page = requestedPageNumber(value, pageCount);
    return page === null ? [] : [{ index: page, title, href: '#page=' + page, navigationKey: id }];
  });
}
