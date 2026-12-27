import type { IEpubPreferences, TextAlignment } from '@readium/navigator';
import { readerPaper, readerTextStyle, type ReaderPreferences } from '@shuku/reader-core';
import { readerTextSurface } from '../../reader-theme';
import {
  applyEpubSmartTypography,
  epubPageWidth,
  resolveEpubViewportLayout
} from './epub-theme';
import { fallbackEpubFont, type EpubFontResolution } from './epub-font';

// Readium zooms the entire document by the preference ratio below. Give books
// with and without its default stylesheet the same unscaled body size.
const BASE_EPUB_FONT_SIZE = 18;
const READIUM_PRESENTATION_STYLE = 'data-shuku-readium-presentation';
// Readium publishes TextAlignment as a runtime string enum, but importing the
// package at test time also evaluates its browser-only navigator entrypoint.
// Centering is provided by our presentation stylesheet.
const READIUM_TEXT_ALIGNMENT = {
  left: 'left' as TextAlignment,
  right: 'right' as TextAlignment,
  justify: 'justify' as TextAlignment
} as const;

export type ReadiumViewportPresentation = Readonly<{
  columnCount: 1 | 2;
  constraint: number;
  compact: boolean;
  pageGutter: number;
}>;

/** Projects only the interaction values which the Web adapter cannot control. */
export function projectReadiumEffectivePreferences(
  preferences: ReaderPreferences
): ReaderPreferences {
  return {
    ...preferences,
    interaction: {
      ...preferences.interaction,
      swipePageTurn: true
    }
  };
}

export function resolveReadiumViewportPresentation(
  preferences: ReaderPreferences,
  viewportWidth: number
): ReadiumViewportPresentation {
  const normalizedWidth = Number.isFinite(viewportWidth) && viewportWidth > 0
    ? Math.round(viewportWidth)
    : epubPageWidth(preferences);
  const pageWidth = epubPageWidth(preferences);
  const viewportLayout = resolveEpubViewportLayout(normalizedWidth);
  const columnCount = preferences.epub.writingMode === 'horizontal'
    && preferences.epub.flow === 'paginated'
    && preferences.epub.spreadMode === 'double' ? 2 : 1;

  return {
    columnCount,
    constraint: Math.max(0, normalizedWidth - pageWidth),
    compact: viewportLayout.compact,
    pageGutter: preferences.epub.design.customMargins ? 0 : viewportLayout.compact
      ? { narrow: 8, standard: 16, wide: 24 }[preferences.epub.pageMargin]
      : { narrow: 16, standard: 24, wide: 40 }[preferences.epub.pageMargin]
  };
}

export function createReadiumEpubPreferences(
  preferences: ReaderPreferences,
  viewportWidth: number,
  resolvedFont: EpubFontResolution = fallbackEpubFont(preferences.epub.fontFamily)
): IEpubPreferences {
  const effective = projectReadiumEffectivePreferences(preferences);
  const layout = resolveReadiumViewportPresentation(effective, viewportWidth);
  const colors = readerTextSurface(effective.appearance.theme, effective.epub.personal);
  const publisherStyles = effective.epub.typography.preservePublisherStyles;
  const vertical = effective.epub.writingMode === 'vertical';
  const { design, typography } = effective.epub;
  const filter = colors.colorScheme === 'dark' ? design.imageFilter : 'original';
  const padding = design.customMargins ? design : null;

  return {
    backgroundColor: colors.background,
    textColor: colors.color,
    linkColor: colors.link,
    visitedColor: colors.link,
    selectionBackgroundColor: colors.accent,
    selectionTextColor: colors.background,
    fontFamily: publisherStyles ? null : resolvedFont.stack,
    fontSize: effective.epub.fontSize / BASE_EPUB_FONT_SIZE,
    fontWeight: publisherStyles ? null : effective.epub.fontWeight,
    // Readium rejects negative values. A null here clears any preceding native
    // value while the residual stylesheet applies Shuku's negative option.
    letterSpacing: publisherStyles || effective.epub.letterSpacing < 0
      ? null
      : effective.epub.letterSpacing,
    wordSpacing: publisherStyles ? null : design.wordSpacing,
    hyphens: publisherStyles ? null : design.hyphens,
    ligatures: publisherStyles ? null : design.ligatures,
    noRuby: !design.ruby,
    darkenFilter: filter === 'darken',
    invertFilter: filter === 'invert',
    lineHeight: publisherStyles ? null : effective.epub.lineHeight,
    pageGutter: layout.pageGutter,
    // Vertical lines run from top to bottom and the page scrolls horizontally.
    scrollPaddingTop: padding?.marginTop ?? (vertical ? layout.pageGutter : null),
    scrollPaddingBottom: padding?.marginBottom ?? (vertical ? layout.pageGutter : null),
    scrollPaddingLeft: padding?.marginLeft ?? layout.pageGutter,
    scrollPaddingRight: padding?.marginRight ?? layout.pageGutter,
    paragraphIndent: publisherStyles ? null : effective.epub.typography.paragraphIndent,
    paragraphSpacing: publisherStyles ? null : effective.epub.typography.paragraphSpacing,
    textAlign: publisherStyles || typography.textAlign === 'publisher' || typography.textAlign === 'center'
      ? null
      : READIUM_TEXT_ALIGNMENT[typography.textAlign],
    optimalLineLength: design.optimalLineLength || null,
    maximalLineLength: design.optimalLineLength || null,
    minimalLineLength: null,
    columnCount: effective.epub.spreadMode === 'auto' ? null : layout.columnCount,
    constraint: layout.constraint,
    scroll: vertical || effective.epub.flow === 'scrolled'
  };
}

/**
 * Small, late stylesheet for author !important declarations and presentation
 * values which Readium's public preference object cannot represent.
 */
export function createReadiumResidualStyle(
  preferences: ReaderPreferences,
  resolvedFont: EpubFontResolution = fallbackEpubFont(preferences.epub.fontFamily)
): string {
  const effective = projectReadiumEffectivePreferences(preferences);
  const colors = readerTextSurface(effective.appearance.theme, effective.epub.personal);
  const publisherStyles = effective.epub.typography.preservePublisherStyles;
  const protectedBody = 'body:is(#shuku-readium-guard#shuku-readium-guard#shuku-readium-guard, *)';
  const fontFace = !publisherStyles && resolvedFont.embedded
    ? `@font-face { font-family: "${resolvedFont.embedded.family}"; src: url("${resolvedFont.embedded.url}") format("woff2"); font-display: swap; font-style: normal; font-weight: 400; }`
    : '';
  const paper = readerPaper(effective.epub.personal, effective.appearance.theme);
  const colorOverride = `
      html:is(#shuku-readium-guard#shuku-readium-guard#shuku-readium-guard, *), ${protectedBody} { background: ${paper.active ? 'transparent' : colors.background} !important; color: ${colors.color} !important; }
      ${protectedBody} * { background-color: transparent !important; color: inherit !important; }
      ${protectedBody} a, ${protectedBody} a * { color: ${colors.link} !important; }
    `;
  const fontOverride = publisherStyles ? '' : `${protectedBody}, ${protectedBody} * { font-family: ${resolvedFont.stack} !important; }`;
  const lineHeightOverride = publisherStyles ? '' : `${protectedBody} { line-height: ${effective.epub.lineHeight} !important; } ${protectedBody} * { line-height: inherit !important; }`;
  const { design } = effective.epub;
  const textStyle = readerTextStyle(effective.epub, {});
  const pageInsets = design.customMargins && effective.epub.flow === 'paginated' && effective.epub.writingMode === 'horizontal'
    ? `${protectedBody} { padding: ${design.marginTop}px ${design.marginRight}px ${design.marginBottom}px ${design.marginLeft}px !important; box-sizing: border-box !important; }`
    : '';
  return `
    ${fontFace}
    ${publisherStyles ? '' : resolvedFont.localFaces ?? ''}
    :root { color-scheme: ${colors.colorScheme} !important; font-size: ${BASE_EPUB_FONT_SIZE}px !important; }
    ${protectedBody} { font-size: 1rem !important; }
    ${colorOverride}
    ${fontOverride}
    ${lineHeightOverride}
    ${textStyle}
    ${pageInsets}
  `.trim();
}

export function applyReadiumDocumentPresentation(
  document: Document,
  preferences: ReaderPreferences,
  resolvedFont?: EpubFontResolution
) {
  const head = document.head ?? document.querySelector('head');
  if (!head) return;
  // ColumnSnapper uses the reader's page order independently of the book's text direction.
  document.documentElement.dataset.shukuReadingProgression = preferences.epub.readingProgression;
  let style = head.querySelector<HTMLStyleElement>(`style[${READIUM_PRESENTATION_STYLE}]`);
  if (!style) {
    const namespace = document.documentElement?.namespaceURI;
    style = namespace
      ? document.createElementNS(namespace, 'style') as HTMLStyleElement
      : document.createElement('style');
    style.setAttribute(READIUM_PRESENTATION_STYLE, 'v1');
    head.append(style);
  }
  style.textContent = createReadiumResidualStyle(
    preferences,
    resolvedFont
  );
  applyEpubSmartTypography(document, projectReadiumEffectivePreferences(preferences));
}
