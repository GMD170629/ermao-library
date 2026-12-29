import type { ReaderPositionReport } from '@shuku/reader-core';
import { parseStandardReaderLocator, standardLocatorPosition } from '../../../../lib/reader/v5-locator';

// PDFium and PDF.js use different publication paths for the same resource.
// Only the engine locator identifies a page. Display percent and chapter order do not.
export function pdfBookmarkPage(report: ReaderPositionReport, pageCount?: number | null) {
  const locator = parseStandardReaderLocator(report.locator);
  if (!locator || locator.type !== 'application/pdf'
    || !/^(?:document|publication)\.pdf(?:#.*)?$/.test(locator.href)) return null;
  const number = standardLocatorPosition(locator);
  if (number === null || (pageCount != null && number > pageCount)) return null;
  const pageIndex = number - 1;
  return { pageIndex, bookmarkId: 'pdf:position:' + pageIndex, preserveId: true };
}
