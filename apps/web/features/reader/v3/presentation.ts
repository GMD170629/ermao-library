import { READER_PREFERENCES_VERSION, type ReaderKind, type ReaderLocation, type ReaderPreferences } from '@shuku/reader-core';
import type { ReaderProgress, ReaderSettings } from '../reader-shell';

// Project only the current publication. A timed step in vertical text uses its native scrolling viewport.
export function automaticLayout(preferences: ReaderPreferences, kind: ReaderKind, scrolling?: boolean): ReaderPreferences {
  if (scrolling === undefined) return preferences;
  if (kind === 'pdf') return { ...preferences, pdf: { ...preferences.pdf, flow: scrolling ? 'continuous' : 'paged' } };
  const flow = scrolling ? 'scrolled' : 'paginated';
  if (kind === 'comic') return { ...preferences, comic: { ...preferences.comic, flow } };
  return { ...preferences, epub: { ...preferences.epub, flow: preferences.epub.writingMode === 'vertical' ? 'scrolled' : flow } };
}

export function preferencesToReaderSettings(preferences: ReaderPreferences): ReaderSettings {
  return {
    design: preferences.epub.design,
    personal: preferences.epub.personal,
    comfort: preferences.epub.comfort,
    speech: preferences.speech,
    theme: preferences.appearance.theme,
    manualTheme: preferences.appearance.theme,
    themeMode: preferences.appearance.themeMode,
    progressStyle: preferences.display.progressStyle,
    showClock: preferences.display.showClock,
    tapZones: preferences.interaction.tapZones,
    swipePageTurn: preferences.interaction.swipePageTurn,
    keyboardPageTurn: preferences.interaction.keyboardPageTurn,
    volumeKeyPageTurn: preferences.interaction.volumeKeyPageTurn,
    keepScreenAwake: preferences.interaction.keepScreenAwake,
    readingProgression: preferences.epub.readingProgression,
    writingMode: preferences.epub.writingMode,
    fontSize: preferences.epub.fontSize,
    lineHeight: preferences.epub.lineHeight,
    pageWidth: preferences.epub.pageWidth,
    fontFamily: preferences.epub.fontFamily,
    fontWeight: preferences.epub.fontWeight,
    letterSpacing: preferences.epub.letterSpacing,
    pageMargin: preferences.epub.pageMargin,
    ebookPageTurnAnimation: preferences.epub.pageTurnAnimation,
    ebookSpreadMode: preferences.epub.spreadMode,
    ebookFlow: preferences.epub.flow,
    paragraphIndent: preferences.epub.typography.paragraphIndent,
    paragraphSpacing: preferences.epub.typography.paragraphSpacing,
    textAlign: preferences.epub.typography.textAlign,
    preservePublisherStyles: preferences.epub.typography.preservePublisherStyles,
    smartOptimization: preferences.epub.optimization.enabled,
    deduplicateIndent: preferences.epub.optimization.deduplicateIndent,
    indentUnindented: preferences.epub.optimization.indentUnindented,
    comicZoom: preferences.comic.zoom,
    comicPageWidth: preferences.comic.pageWidth,
    pdfZoom: preferences.pdf.zoom,
    pdfPageWidth: preferences.pdf.pageWidth,
    comicDirection: preferences.comic.direction,
    comicMode: preferences.comic.spreadMode,
    comicPageTurnAnimation: preferences.comic.pageTurnAnimation,
    imageFit: preferences.comic.imageFit,
    imageVariant: preferences.comic.imageVariant,
    comicFlow: preferences.comic.flow,
    comicWidePageMode: preferences.comic.widePageMode,
    comicVerticalPaging: preferences.comic.verticalPaging,
    comicStripInset: preferences.comic.stripInset,
    comicStripGap: preferences.comic.stripGap,
    comicTapLayout: preferences.comic.tapLayout,
    comicTurnSeconds: preferences.comic.turnSeconds,
    comicScrollSpeed: preferences.comic.scrollSpeed,
    comicBrightness: preferences.comic.brightness,
    comicContrast: preferences.comic.contrast,
    comicWhiteBalance: preferences.comic.whiteBalance,
    comicSharpen: preferences.comic.sharpen,
    comicDescreen: preferences.comic.descreen,
    comicSkipRead: preferences.comic.skipRead,
    comicSkipDuplicates: preferences.comic.skipDuplicates,
    comicTrimMargins: preferences.comic.trimMargins,
    comicCoverSingle: preferences.comic.coverSingle,
    comicPageGap: preferences.comic.pageGap,
    pdfFit: preferences.pdf.fit,
    pdfFlow: preferences.pdf.flow,
    pdfLockHorizontal: preferences.pdf.lockHorizontal,
    pdfTurnSeconds: preferences.pdf.turnSeconds,
    pdfScrollSpeed: preferences.pdf.scrollSpeed,
    pdfPaper: preferences.pdf.paper,
    pdfPreserveColors: preferences.pdf.preserveColors,
    pdfRotation: preferences.pdf.rotation,
    pdfCropLeft: preferences.pdf.cropLeft,
    pdfCropTop: preferences.pdf.cropTop,
    pdfCropRight: preferences.pdf.cropRight,
    pdfCropBottom: preferences.pdf.cropBottom,
    pdfCropMargins: preferences.pdf.cropMargins
  };
}

/** Keep engine-only values (e.g. forced swipe and temporary flow) out of edits. */
export function applyReaderSettingsEdit(saved: ReaderPreferences, displayed: ReaderSettings, edited: ReaderSettings): ReaderPreferences {
  const next = preferencesToReaderSettings(saved);
  function merge<Key extends keyof ReaderSettings>(key: Key) {
    if (edited[key] !== displayed[key]) next[key] = edited[key];
  }
  for (const key of Object.keys(edited) as (keyof ReaderSettings)[]) merge(key);
  // Choosing the currently displayed system color explicitly switches to manual mode.
  if (edited.themeMode === 'manual' && displayed.themeMode === 'system') next.theme = edited.theme;
  return readerSettingsToPreferences(next);
}

export function readerSettingsToPreferences(settings: ReaderSettings): ReaderPreferences {
  return {
    schemaVersion: READER_PREFERENCES_VERSION,
    speech: settings.speech,
    appearance: { theme: settings.theme, themeMode: settings.themeMode },
    display: { progressStyle: settings.progressStyle, showClock: settings.showClock },
    interaction: {
      tapZones: settings.tapZones,
      swipePageTurn: settings.swipePageTurn,
      keyboardPageTurn: settings.keyboardPageTurn,
      volumeKeyPageTurn: settings.volumeKeyPageTurn,
      keepScreenAwake: settings.keepScreenAwake
    },
    epub: {
      readingProgression: settings.readingProgression,
      writingMode: settings.writingMode,
      fontSize: settings.fontSize,
      lineHeight: settings.lineHeight,
      pageWidth: settings.pageWidth,
      fontFamily: settings.fontFamily,
      fontWeight: settings.fontWeight,
      letterSpacing: settings.letterSpacing,
      pageMargin: settings.pageMargin,
      pageTurnAnimation: settings.ebookPageTurnAnimation,
      spreadMode: settings.ebookSpreadMode,
      flow: settings.ebookFlow,
      design: settings.design,
      personal: settings.personal,
      comfort: settings.comfort,
      typography: {
        paragraphIndent: settings.paragraphIndent,
        paragraphSpacing: settings.paragraphSpacing,
        textAlign: settings.textAlign,
        preservePublisherStyles: settings.preservePublisherStyles,
      },
      optimization: {
        enabled: settings.smartOptimization,
        deduplicateIndent: settings.deduplicateIndent,
        indentUnindented: settings.indentUnindented
      }
    },
    comic: {
      direction: settings.comicDirection,
      spreadMode: settings.comicMode,
      imageFit: settings.imageFit,
      pageTurnAnimation: settings.comicPageTurnAnimation,
      imageVariant: settings.imageVariant,
      zoom: settings.comicZoom,
      pageWidth: settings.comicPageWidth,
      flow: settings.comicFlow,
      widePageMode: settings.comicWidePageMode,
      verticalPaging: settings.comicVerticalPaging,
      stripInset: settings.comicStripInset,
      stripGap: settings.comicStripGap,
      tapLayout: settings.comicTapLayout,
      turnSeconds: settings.comicTurnSeconds,
      scrollSpeed: settings.comicScrollSpeed,
      brightness: settings.comicBrightness,
      contrast: settings.comicContrast,
      whiteBalance: settings.comicWhiteBalance,
      sharpen: settings.comicSharpen,
      descreen: settings.comicDescreen,
      skipRead: settings.comicSkipRead,
      skipDuplicates: settings.comicSkipDuplicates,
      trimMargins: settings.comicTrimMargins,
      coverSingle: settings.comicCoverSingle,
      pageGap: settings.comicPageGap
    },
    pdf: {
      zoom: settings.pdfZoom,
      pageWidth: settings.pdfPageWidth,
      fit: settings.pdfFit,
      flow: settings.pdfFlow,
      lockHorizontal: settings.pdfLockHorizontal,
      turnSeconds: settings.pdfTurnSeconds,
      scrollSpeed: settings.pdfScrollSpeed,
      paper: settings.pdfPaper,
      preserveColors: settings.pdfPreserveColors,
      rotation: settings.pdfRotation,
      cropLeft: settings.pdfCropLeft,
      cropTop: settings.pdfCropTop,
      cropRight: settings.pdfCropRight,
      cropBottom: settings.pdfCropBottom,
      cropMargins: settings.pdfCropMargins
    }
  };
}

export function locationProgress(location: ReaderLocation | null, percent: number, totalHint?: number | null): ReaderProgress {
  const safePercent = Math.max(0, Math.min(100, Number.isFinite(percent) ? percent : 0));
  if (!location) {
    return { page: 1, total: totalHint ?? null, percent: safePercent, position: '', label: '正在定位' };
  }
  if (location.kind === 'comic') {
    const pageNumber = location.pageIndex + 1;
    const total = Math.max(1, totalHint ?? pageNumber);
    return {
      page: pageNumber,
      total,
      percent: safePercent,
      position: String(pageNumber),
      label: `第 ${pageNumber} / ${total} 页`
    };
  }
  if (location.kind === 'pdf') {
    const pageNumber = location.pageIndex + 1;
    const total = Math.max(1, totalHint ?? pageNumber);
    return {
      page: pageNumber,
      total,
      percent: safePercent,
      position: String(pageNumber),
      label: `第 ${pageNumber} / ${total} 页`
    };
  }
  return {
    // Reflowable screen counts are transient layout data and TOC entries are
    // not pages. Keep the visual model neutral instead of fabricating either.
    page: 1,
    total: null,
    percent: safePercent,
    position: location.cfi ?? location.href ?? String(location.progression ?? ''),
    label: `全书 ${Math.round(safePercent)}%`
  };
}

export function locationExtra(location: ReaderLocation | null) {
  if (!location) return {};
  if (location.kind === 'reflowable') {
    return {
      readerType: 'reflowable',
      format: location.format,
      cfi: location.cfi,
      progression: location.progression,
      currentHref: location.href,
      sectionIndex: location.spineIndex,
      position: location.position,
      progressEstimated: false
    };
  }
  if (location.kind === 'comic') return { readerType: 'comic', resourceId: location.resourceId, pageIndex: location.pageIndex };
  return { readerType: 'pdf', pageIndex: location.pageIndex };
}
