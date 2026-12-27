import type { ReaderCustomTheme, ReaderLocalFont, ReaderPersonalization, ReaderTheme } from './types';

export const defaultPersonalization: ReaderPersonalization = Object.freeze({
  chineseFont: '', latinFont: '', fonts: Object.freeze([]), themes: Object.freeze([]), day: 'day', night: 'night', paper: 'theme', paperImage: ''
});

const paperStyles = ['none', 'paper', 'linen', 'lines', 'grid', 'dots', 'mist', 'dusk', 'aurora'];
const assetId = /^[a-zA-Z0-9_-]+$/;
const rgb = /^#[0-9a-fA-F]{6}$/;
const themes = ['day', 'warm', 'green', 'night', 'black'] as const;

function isFont(value: unknown): value is ReaderLocalFont {
  if (!value || typeof value !== 'object') return false;
  const { id, name } = value as Partial<ReaderLocalFont>;
  return typeof id === 'string' && assetId.test(id) && typeof name === 'string' && !!name.trim();
}

function isTheme(value: unknown): value is ReaderCustomTheme {
  if (!isFont(value)) return false;
  const { base, background, color, link, texture, backgroundId, panel, panelText, accent } = value as ReaderCustomTheme;
  return themes.includes(base) && [background, color, link].every((v) => typeof v === 'string' && rgb.test(v))
    && [panel, panelText, accent].every((v) => v === undefined || v === '' || (typeof v === 'string' && rgb.test(v)))
    && paperStyles.includes(texture)
    && typeof backgroundId === 'string' && (!backgroundId || assetId.test(backgroundId));
}

export function normalizePersonalization(input: unknown, fallback: ReaderPersonalization): ReaderPersonalization {
  if (input === undefined) return { ...fallback };
  if (!input || typeof input !== 'object' || Object.keys(input).some((key) => !Object.hasOwn(defaultPersonalization, key))) {
    throw new TypeError('Invalid reader style library');
  }
  const result = { ...fallback, ...input };
  if (![...paperStyles, 'theme', 'image'].includes(result.paper ?? 'theme')
    || (result.paper === 'image' && !result.paperImage)
    || ![result.paperImage ?? '', result.chineseFont, result.latinFont, result.day, result.night].every((v) => typeof v === 'string' && (!v || assetId.test(v)))
    || !Array.isArray(result.fonts) || !result.fonts.every(isFont) || !Array.isArray(result.themes) || !result.themes.every(isTheme)
    || [result.fonts, result.themes].some((values) => new Set(values.map((v) => v.id)).size !== values.length)) {
    throw new TypeError('Invalid reader style');
  }
  return result;
}

export function rememberedReaderTheme(personal: ReaderPersonalization, dark: boolean): ReaderTheme {
  const id = dark ? personal.night : personal.day;
  return personal.themes.find((entry) => entry.id === id)?.base ?? themes.find((theme) => theme === id) ?? (dark ? 'night' : 'day');
}

export function activeReaderTheme(personal: ReaderPersonalization, theme: ReaderTheme) {
  const id = theme === 'black' || theme === 'night' ? personal.night : personal.day;
  return personal.themes.find((item) => item.id === id && item.base === theme);
}

export function readerPaper(personal: ReaderPersonalization, theme: ReaderTheme) {
  const custom = activeReaderTheme(personal, theme);
  const selection = personal.paper ?? 'theme';
  const image = selection === 'theme' ? custom?.backgroundId : selection === 'image' ? personal.paperImage : '';
  const texture = selection === 'theme' ? custom?.texture ?? 'none' : selection === 'image' ? 'none' : selection;
  return { image: image ?? '', texture, active: Boolean(image) || texture !== 'none' };
}

export function selectReaderTheme(personal: ReaderPersonalization, theme: ReaderTheme, id: string = theme): ReaderPersonalization {
  return theme === 'black' || theme === 'night' ? { ...personal, night: id } : { ...personal, day: id };
}

export function removeReaderTheme(personal: ReaderPersonalization, theme: ReaderCustomTheme): ReaderPersonalization {
  return {
    ...personal,
    themes: personal.themes.filter((entry) => entry.id !== theme.id),
    day: personal.day === theme.id ? theme.base : personal.day,
    night: personal.night === theme.id ? theme.base : personal.night
  };
}

export function saveReaderTheme(personal: ReaderPersonalization, theme: ReaderCustomTheme): ReaderPersonalization {
  const previous = personal.themes.find((entry) => entry.id === theme.id);
  const updated = previous ? removeReaderTheme(personal, previous) : personal;
  return selectReaderTheme({ ...updated, themes: [...updated.themes, theme] }, theme.base, theme.id);
}

export function removeReaderFont(personal: ReaderPersonalization, id: string): ReaderPersonalization {
  return {
    ...personal,
    fonts: personal.fonts.filter((font) => font.id !== id),
    chineseFont: personal.chineseFont === id ? '' : personal.chineseFont,
    latinFont: personal.latinFont === id ? '' : personal.latinFont
  };
}
