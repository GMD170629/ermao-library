import type { ReaderUnit } from './api';

export function requestedPdfPage(value: string | null, pageCount: number | null): number | null {
  if (!value) return null;
  const pageNumber = Number(value);
  if (!Number.isInteger(pageNumber) || pageNumber < 1) return null;
  if (pageCount !== null && pageNumber > pageCount) return null;
  return pageNumber;
}

// The catalog index orders chapters. PDF.js takes the one-based page in the destination.
export function pdfChapterTargets(units: readonly ReaderUnit[], pageCount: number | null) {
  return units.flatMap(({ id, href, title }) => {
    if (!href) return [];
    const page = requestedPdfPage(href.match(/^#page=(\d+)$/)?.[1] ?? null, pageCount);
    return page === null ? [] : [{ index: page, title, href, navigationKey: id }];
  });
}
