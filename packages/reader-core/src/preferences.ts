import { READER_INPUT_ACTIONS, READER_TAP_PRESETS } from './reader-input-actions.generated';
import { defaultPersonalization, normalizePersonalization } from './reader-styles';
import { READER_PREFERENCES_VERSION, type ReaderBindingProfile, type ReaderComfort, type ReaderInputAction, type ReaderKind, type ReaderPreferences, type ReaderTheme } from './types';

export const DEFAULT_READER_PREFERENCES: Readonly<ReaderPreferences> = Object.freeze({
  schemaVersion: READER_PREFERENCES_VERSION,
  speech: Object.freeze({ speed: 1, voice: null }),
  appearance: Object.freeze({ theme: 'warm', themeMode: 'manual' }),
  display: Object.freeze({ progressStyle: 'auto', showClock: false }),
  interaction: Object.freeze({
    tapZones: 'standard',
    swipePageTurn: true,
    keyboardPageTurn: true,
    volumeKeyPageTurn: false,
    keepScreenAwake: false
  }),
  epub: Object.freeze({
    readingProgression: 'ltr',
    writingMode: 'horizontal',
    fontSize: 18,
    lineHeight: 1.9,
    pageWidth: 1350,
    fontFamily: 'pingfang',
    fontWeight: 400,
    letterSpacing: 0,
    pageMargin: 'standard',
    spreadMode: 'single',
    pageTurnAnimation: 'slide',
    flow: 'paginated',
    comfort: Object.freeze({ showTitle: false, showChapter: false, edgeLight: false, zones: [], keys: {}, profiles: {} }),
    personal: defaultPersonalization,
    design: Object.freeze({
      wordSpacing: 0,
      hyphens: false,
      ligatures: true,
      headingScale: 1.2,
      ruby: true,
      customMargins: false,
      marginTop: 16,
      marginBottom: 16,
      marginLeft: 16,
      marginRight: 16,
      columnGap: 0,
      optimalLineLength: 0,
      imageFilter: 'original',
    }),
    typography: Object.freeze({
      paragraphIndent: 2,
      paragraphSpacing: 0,
      textAlign: 'publisher',
      preservePublisherStyles: false,
    }),
    optimization: Object.freeze({
      enabled: true,
      deduplicateIndent: true,
      indentUnindented: true
    })
  }),
  comic: Object.freeze({
    direction: 'ltr',
    spreadMode: 'single',
    pageTurnAnimation: 'slide',
    imageFit: 'width',
    imageVariant: 'original',
    zoom: 1,
    pageWidth: 1350,
    flow: 'paginated',
    widePageMode: 'whole',
    verticalPaging: false,
    stripInset: 0,
    stripGap: 0,
    tapLayout: 'edges',
    turnSeconds: 8,
    scrollSpeed: 36,
    brightness: 100,
    contrast: 100,
    whiteBalance: false,
    sharpen: false,
    descreen: false,
    skipRead: false,
    skipDuplicates: false,
    trimMargins: false,
    coverSingle: false,
    pageGap: 0
  }),
  pdf: Object.freeze({
    zoom: 1,
    pageWidth: 1350,
    fit: 'page',
    flow: 'paged',
    lockHorizontal: false,
    turnSeconds: 8,
    scrollSpeed: 36,
    paper: 'auto',
    preserveColors: true,
    rotation: 0,
    cropMargins: 'off',
    cropLeft: 5,
    cropTop: 5,
    cropRight: 5,
    cropBottom: 5
  })
});

function record(value: unknown): Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : {};
}

function finiteNumber(value: unknown, fallback: number) {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
}

function clamp(value: unknown, minimum: number, maximum: number, fallback: number, precision?: number) {
  const normalized = Math.max(minimum, Math.min(maximum, finiteNumber(value, fallback)));
  if (precision === undefined) return normalized;
  const scale = 10 ** precision;
  return Math.round(normalized * scale) / scale;
}

function choice<T extends string | number>(value: unknown, choices: readonly T[], fallback: T): T {
  return (typeof value === 'string' || typeof value === 'number') && choices.includes(value as T) ? value as T : fallback;
}

function boolean(value: unknown, fallback: boolean) {
  return typeof value === 'boolean' ? value : fallback;
}

function assertOnlyKeys(value: Record<string, unknown>, allowed: readonly string[], section: string) {
  if (Object.keys(value).some((key) => !allowed.includes(key))) {
    throw new TypeError(`Unsupported reader preference fields in ${section}`);
  }
}

function normalizeBindings(source: Record<string, unknown>): ReaderBindingProfile {
  const isAction = (action: unknown): action is ReaderInputAction =>
    READER_INPUT_ACTIONS.some((known) => known === action);
  const zones = source.zones;
  const keys = Object.entries(record(source.keys)).filter(
    (pair): pair is [string, ReaderInputAction] => !!pair[0] && isAction(pair[1])
  );
  return {
    preset: choice(source.preset, [...READER_TAP_PRESETS, ''], ''),
    zones: Array.isArray(zones) && zones.length === 9 && zones.every((action) => action === '' || isAction(action))
      ? zones.slice() : [],
    keys: Object.fromEntries(keys)
  };
}

function normalizeComfort(value: unknown, fallback: ReaderComfort): ReaderComfort {
  const source = record(value);
  assertOnlyKeys(source, ['showTitle', 'showChapter', 'edgeLight', 'turnSeconds', 'scrollSpeed', 'zones', 'keys', 'profiles'], 'epub.comfort');
  const { zones, keys } = normalizeBindings({ ...fallback, ...source });
  const turnSeconds = source.turnSeconds ?? fallback.turnSeconds;
  const scrollSpeed = source.scrollSpeed ?? fallback.scrollSpeed;
  return {
    showTitle: boolean(source.showTitle, fallback.showTitle),
    showChapter: boolean(source.showChapter, fallback.showChapter),
    edgeLight: boolean(source.edgeLight, fallback.edgeLight),
    ...(turnSeconds !== undefined && { turnSeconds: clamp(turnSeconds, 1, 120, fallback.turnSeconds ?? 15, 0) }),
    ...(scrollSpeed !== undefined && { scrollSpeed: clamp(scrollSpeed, 1, 150, fallback.scrollSpeed ?? 32, 0) }),
    zones, keys,
    profiles: Object.fromEntries(Object.entries(record(source.profiles ?? fallback.profiles))
      .map(([format, bindings]) => [format, normalizeBindings(record(bindings))]))
  };
}

function normalizePageTurnAnimation(value: unknown, fallback: 'slide' | 'off'): 'slide' | 'off' {
  if (value === undefined) return fallback;
  if (value === 'slide' || value === 'off') return value;
  throw new TypeError('Unsupported EPUB page-turn animation');
}

function normalizeComicFlow(value: unknown, fallback: 'paginated' | 'scrolled'): 'paginated' | 'scrolled' {
  if (value === undefined) return fallback;
  if (value === 'paginated' || value === 'scrolled') return value;
  throw new TypeError('Unsupported comic reader flow');
}

function normalizePdfFlow(value: unknown, fallback: 'paged' | 'continuous'): 'paged' | 'continuous' {
  if (value === undefined) return fallback;
  if (value === 'paged' || value === 'continuous') return value;
  throw new TypeError('Unsupported PDF reader flow');
}

function clonePreferences(value: Readonly<ReaderPreferences>): ReaderPreferences {
  return {
    schemaVersion: READER_PREFERENCES_VERSION,
    speech: { ...value.speech },
    appearance: { ...value.appearance },
    display: { ...value.display },
    interaction: { ...value.interaction },
    epub: {
      ...value.epub,
      personal: { ...value.epub.personal },
      comfort: normalizeComfort(value.epub.comfort, value.epub.comfort),
      design: { ...value.epub.design },
      typography: { ...value.epub.typography },
      optimization: { ...value.epub.optimization }
    },
    comic: { ...value.comic },
    pdf: { ...value.pdf }
  };
}

export function normalizeReaderPreferences(value: unknown, base: Readonly<ReaderPreferences> = DEFAULT_READER_PREFERENCES): ReaderPreferences {
  const source = record(value);
  if (source.schemaVersion !== undefined && source.schemaVersion !== READER_PREFERENCES_VERSION) {
    throw new TypeError(`Reader preferences must use schema version ${READER_PREFERENCES_VERSION}`);
  }
  assertOnlyKeys(source, ['schemaVersion', 'appearance', 'display', 'interaction', 'epub', 'comic', 'pdf', 'speech'], 'root');
  const appearance = record(source.appearance);
  const interaction = record(source.interaction);
  const display = record(source.display);
  const epub = record(source.epub);
  const design = record(epub.design);
  assertOnlyKeys(design, Object.keys(DEFAULT_READER_PREFERENCES.epub.design), 'epub.design');
  const epubTypography = record(epub.typography);
  const epubOptimization = record(epub.optimization);
  const comic = record(source.comic);
  const pdf = record(source.pdf);
  assertOnlyKeys(appearance, ['theme', 'themeMode'], 'appearance');
  assertOnlyKeys(display, ['progressStyle', 'showClock'], 'display');
  assertOnlyKeys(interaction, ['tapZones', 'swipePageTurn', 'keyboardPageTurn', 'volumeKeyPageTurn', 'keepScreenAwake'], 'interaction');
  assertOnlyKeys(epub, ['readingProgression', 'writingMode', 'fontSize', 'lineHeight', 'pageWidth', 'fontFamily', 'fontWeight', 'letterSpacing', 'pageMargin', 'spreadMode', 'pageTurnAnimation', 'flow', 'typography', 'optimization', 'design', 'personal', 'comfort'], 'epub');
  assertOnlyKeys(epubTypography, ['paragraphIndent', 'paragraphSpacing', 'textAlign', 'preservePublisherStyles'], 'epub.typography');
  assertOnlyKeys(epubOptimization, ['enabled', 'deduplicateIndent', 'indentUnindented'], 'epub.optimization');
  assertOnlyKeys(comic, ['direction', 'spreadMode', 'pageTurnAnimation', 'imageFit', 'imageVariant', 'zoom', 'pageWidth', 'flow', 'widePageMode', 'trimMargins',
    'verticalPaging', 'stripInset', 'stripGap', 'tapLayout', 'turnSeconds', 'scrollSpeed',
    'brightness', 'contrast', 'whiteBalance', 'sharpen', 'descreen', 'skipRead', 'skipDuplicates', 'coverSingle', 'pageGap'], 'comic');
  assertOnlyKeys(pdf, ['zoom', 'pageWidth', 'fit', 'flow', 'lockHorizontal', 'paper', 'preserveColors', 'rotation',
    'turnSeconds', 'scrollSpeed',
    'cropMargins', 'cropLeft', 'cropTop', 'cropRight', 'cropBottom'], 'pdf');
  const fallback = clonePreferences(base);
  const speech = record(source.speech);
  assertOnlyKeys(speech, ['speed', 'voice'], 'speech');
  const speed = speech.speed === undefined ? fallback.speech.speed : speech.speed;
  if (typeof speed !== 'number' || !Number.isFinite(speed) || speed <= 0) throw new TypeError('Invalid speech speed');
  let voice = fallback.speech.voice;
  if (speech.voice === null) voice = null;
  else if (speech.voice !== undefined) {
    const selected = record(speech.voice);
    assertOnlyKeys(selected, ['id', 'language'], 'speech.voice');
    const { id, language } = selected;
    if (typeof id !== 'string' || !id.trim() || typeof language !== 'string' || !language.trim()) {
      throw new TypeError('Invalid speech voice');
    }
    voice = { id, language };
  }

  return {
    schemaVersion: READER_PREFERENCES_VERSION,
    speech: { speed, voice },
    appearance: {
      theme: choice<ReaderTheme>(appearance.theme, ['day', 'warm', 'green', 'night', 'black'], fallback.appearance.theme),
      themeMode: choice(appearance.themeMode, ['manual', 'system'], fallback.appearance.themeMode)
    },
    display: {
      progressStyle: choice(display.progressStyle, ['auto', 'percent', 'position', 'remaining', 'hidden'], fallback.display.progressStyle),
      showClock: boolean(display.showClock, fallback.display.showClock)
    },
    interaction: {
      tapZones: choice(interaction.tapZones, READER_TAP_PRESETS, fallback.interaction.tapZones),
      swipePageTurn: boolean(interaction.swipePageTurn, fallback.interaction.swipePageTurn),
      keyboardPageTurn: boolean(interaction.keyboardPageTurn, fallback.interaction.keyboardPageTurn),
      volumeKeyPageTurn: boolean(interaction.volumeKeyPageTurn, fallback.interaction.volumeKeyPageTurn),
      keepScreenAwake: boolean(interaction.keepScreenAwake, fallback.interaction.keepScreenAwake)
    },
    epub: {
      readingProgression: choice(epub.readingProgression, ['ltr', 'rtl'], fallback.epub.readingProgression),
      writingMode: choice(epub.writingMode, ['horizontal', 'vertical'], fallback.epub.writingMode),
      fontSize: clamp(epub.fontSize, 14, 30, fallback.epub.fontSize, 0),
      lineHeight: clamp(epub.lineHeight, 1.4, 2.4, fallback.epub.lineHeight),
      pageWidth: clamp(epub.pageWidth, 600, 1350, fallback.epub.pageWidth, 0),
      fontFamily: choice(epub.fontFamily, ['pingfang', 'songti', 'kaiti'], fallback.epub.fontFamily),
      fontWeight: choice(epub.fontWeight, [400, 500, 700] as const, fallback.epub.fontWeight),
      letterSpacing: clamp(epub.letterSpacing, -0.02, 0.08, fallback.epub.letterSpacing),
      pageMargin: choice(epub.pageMargin, ['narrow', 'standard', 'wide'], fallback.epub.pageMargin),
      spreadMode: choice(epub.spreadMode, ['auto', 'single', 'double'], fallback.epub.spreadMode),
      pageTurnAnimation: normalizePageTurnAnimation(epub.pageTurnAnimation, fallback.epub.pageTurnAnimation),
      flow: choice(epub.flow, ['paginated', 'scrolled'], fallback.epub.flow),
      comfort: normalizeComfort(epub.comfort, fallback.epub.comfort),
      personal: normalizePersonalization(epub.personal, fallback.epub.personal),
      design: {
        wordSpacing: Math.max(0, finiteNumber(design.wordSpacing, fallback.epub.design.wordSpacing)),
        hyphens: boolean(design.hyphens, fallback.epub.design.hyphens),
        ligatures: boolean(design.ligatures, fallback.epub.design.ligatures),
        headingScale: Math.max(0, finiteNumber(design.headingScale, fallback.epub.design.headingScale)),
        ruby: boolean(design.ruby, fallback.epub.design.ruby),
        customMargins: boolean(design.customMargins, fallback.epub.design.customMargins),
        marginTop: Math.round(Math.max(0, finiteNumber(design.marginTop, fallback.epub.design.marginTop))),
        marginBottom: Math.round(Math.max(0, finiteNumber(design.marginBottom, fallback.epub.design.marginBottom))),
        marginLeft: Math.round(Math.max(0, finiteNumber(design.marginLeft, fallback.epub.design.marginLeft))),
        marginRight: Math.round(Math.max(0, finiteNumber(design.marginRight, fallback.epub.design.marginRight))),
        columnGap: Math.round(Math.max(0, finiteNumber(design.columnGap, fallback.epub.design.columnGap))),
        optimalLineLength: Math.round(Math.max(0, finiteNumber(design.optimalLineLength, fallback.epub.design.optimalLineLength))),
        imageFilter: choice(design.imageFilter, ['original', 'darken', 'invert'], fallback.epub.design.imageFilter),
      },
      typography: {
        paragraphIndent: clamp(epubTypography.paragraphIndent, 0, 4, fallback.epub.typography.paragraphIndent),
        paragraphSpacing: clamp(epubTypography.paragraphSpacing, 0, 1.5, fallback.epub.typography.paragraphSpacing),
        textAlign: choice(epubTypography.textAlign, ['publisher', 'left', 'center', 'right', 'justify'], fallback.epub.typography.textAlign),
        preservePublisherStyles: boolean(epubTypography.preservePublisherStyles, fallback.epub.typography.preservePublisherStyles),
      },
      optimization: {
        enabled: boolean(epubOptimization.enabled, fallback.epub.optimization.enabled),
        deduplicateIndent: boolean(epubOptimization.deduplicateIndent, fallback.epub.optimization.deduplicateIndent),
        indentUnindented: boolean(epubOptimization.indentUnindented, fallback.epub.optimization.indentUnindented)
      }
    },
    comic: {
      direction: choice(comic.direction, ['ltr', 'rtl'], fallback.comic.direction),
      spreadMode: choice(comic.spreadMode, ['single', 'double'], fallback.comic.spreadMode),
      pageTurnAnimation: choice(comic.pageTurnAnimation, ['slide', 'off'], fallback.comic.pageTurnAnimation),
      imageFit: choice(comic.imageFit, ['width', 'height', 'contain', 'original'], fallback.comic.imageFit),
      imageVariant: choice(comic.imageVariant, ['original', 'data-saver'], fallback.comic.imageVariant),
      zoom: clamp(comic.zoom, 0.6, 2.4, fallback.comic.zoom),
      pageWidth: clamp(comic.pageWidth, 600, 1350, fallback.comic.pageWidth, 0),
      flow: normalizeComicFlow(comic.flow, fallback.comic.flow),
      widePageMode: choice(comic.widePageMode, ['whole', 'ltr', 'rtl'], fallback.comic.widePageMode),
      verticalPaging: boolean(comic.verticalPaging, fallback.comic.verticalPaging),
      stripInset: clamp(comic.stripInset, 0, 64, fallback.comic.stripInset, 0),
      stripGap: clamp(comic.stripGap, 0, 80, fallback.comic.stripGap, 0),
      tapLayout: choice(comic.tapLayout, ['edges', 'left', 'right', 'grid'], fallback.comic.tapLayout),
      turnSeconds: clamp(comic.turnSeconds, 1, 120, fallback.comic.turnSeconds, 0),
      scrollSpeed: clamp(comic.scrollSpeed, 5, 300, fallback.comic.scrollSpeed, 0),
      brightness: clamp(comic.brightness, 10, 180, fallback.comic.brightness, 0),
      contrast: clamp(comic.contrast, 20, 220, fallback.comic.contrast, 0),
      whiteBalance: boolean(comic.whiteBalance, fallback.comic.whiteBalance),
      sharpen: boolean(comic.sharpen, fallback.comic.sharpen),
      descreen: boolean(comic.descreen, fallback.comic.descreen),
      skipRead: boolean(comic.skipRead, fallback.comic.skipRead),
      skipDuplicates: boolean(comic.skipDuplicates, fallback.comic.skipDuplicates),
      trimMargins: boolean(comic.trimMargins, fallback.comic.trimMargins),
      coverSingle: boolean(comic.coverSingle, fallback.comic.coverSingle),
      pageGap: choice(comic.pageGap, [0, 8, 16, 24] as const, fallback.comic.pageGap)
    },
    pdf: {
      zoom: clamp(pdf.zoom, 0.6, 5, fallback.pdf.zoom, 2),
      pageWidth: clamp(pdf.pageWidth, 600, 1350, fallback.pdf.pageWidth, 0),
      fit: choice(pdf.fit, ['width', 'page'], fallback.pdf.fit),
      flow: normalizePdfFlow(pdf.flow, fallback.pdf.flow),
      lockHorizontal: boolean(pdf.lockHorizontal, fallback.pdf.lockHorizontal),
      turnSeconds: clamp(pdf.turnSeconds, 1, 120, fallback.pdf.turnSeconds, 0),
      scrollSpeed: clamp(pdf.scrollSpeed, 5, 300, fallback.pdf.scrollSpeed, 0),
      paper: choice(pdf.paper, ['auto', 'original', 'warm', 'dark'], fallback.pdf.paper),
      preserveColors: boolean(pdf.preserveColors, fallback.pdf.preserveColors),
      rotation: choice(pdf.rotation, [0, 90, 180, 270] as const, fallback.pdf.rotation),
      cropMargins: choice(pdf.cropMargins, ['off', 'auto', 'manual'], fallback.pdf.cropMargins),
      cropLeft: clamp(pdf.cropLeft, 0, 40, fallback.pdf.cropLeft, 0),
      cropTop: clamp(pdf.cropTop, 0, 40, fallback.pdf.cropTop, 0),
      cropRight: clamp(pdf.cropRight, 0, 40, fallback.pdf.cropRight, 0),
      cropBottom: clamp(pdf.cropBottom, 0, 40, fallback.pdf.cropBottom, 0)
    }
  };
}

export function inheritReaderPreferences(serverDefault: unknown) {
  return normalizeReaderPreferences(serverDefault, DEFAULT_READER_PREFERENCES);
}

/** Reset selected settings while preserving the user's saved local assets. */
export function resetReaderPreferences(current: ReaderPreferences, fallback: unknown = {}) {
  const { fonts, themes } = current.epub.personal;
  return normalizeReaderPreferences({ epub: { personal: { fonts, themes } } }, inheritReaderPreferences(fallback));
}

/** The reader's reset action only affects shared preferences and the current format. */
export function resetReaderPreferencesForFormat(current: ReaderPreferences, format: ReaderKind, fallback: unknown = {}): ReaderPreferences {
  const reset = resetReaderPreferences(current, fallback);
  const { turnSeconds, scrollSpeed } = current.epub.comfort;
  const profiles = { ...current.epub.comfort.profiles };
  delete profiles[format];
  const text = format === 'reflowable';
  return {
    ...reset,
    epub: {
      ...(text ? reset.epub : current.epub),
      comfort: { ...reset.epub.comfort, profiles, ...(!text && { turnSeconds, scrollSpeed }) }
    },
    comic: format === 'comic' ? reset.comic : current.comic,
    pdf: format === 'pdf' ? reset.pdf : current.pdf,
    speech: format === 'comic' ? current.speech : reset.speech
  };
}
