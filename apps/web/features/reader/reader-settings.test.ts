import {
  DEFAULT_READER_PREFERENCES,
  READER_SETTINGS_CATALOG,
  changeReaderSetting,
  normalizeReaderPreferences,
  resetReaderPreferences,
  resetReaderPreferencesForFormat,
  readerSettingAvailability,
  readerSettingInPanel,
  readerSettingValue
} from '@shuku/reader-core';
import assert from 'node:assert/strict';
import test from 'node:test';
import { applyReaderSettingsEdit, automaticLayout, preferencesToReaderSettings, readerSettingsToPreferences } from './v3/presentation';
import { readerBindings } from './v3/reader-bindings';
import { projectReadiumEffectivePreferences } from './v3/adapters/readium-presentation';

test('the Reader catalog groups details without burying direct controls or actions', () => {
  const { settings, sections } = READER_SETTINGS_CATALOG;
  const top = settings.filter(({ section, sheet }) => section === 'top' && !sheet);
  assert.deepEqual(top.map(({ id }) => id), ['brightness', 'fontSize', 'theme']);
  const turning = settings.filter(({ section }) => section === 'turning');
  assert.deepEqual(turning.map(({ id }) => id), ['inputBindings', 'comicDoubleTap', 'swipePageTurn', 'volumeKeyPageTurn']);
  assert.ok(turning.every(({ sheet }) => sheet === 'turning'));
  assert.deepEqual(settings.filter((row) => row.section === 'automatic' && readerSettingInPanel(DEFAULT_READER_PREFERENCES, row.id))
    .map(({ id }) => id), ['autoRead']);
  for (const { id, advanced } of sections) {
    const rows = settings.filter(({ section }) => section === id);
    if (advanced) assert.ok(rows.every(({ sheet }) => sheet === 'advanced'));
    else assert.ok(rows.every(({ sheet }) => !sheet || sheet === id));
  }
});

test('settings edits preserve non-preset values and reset only the selected reader', () => {
  const preferences = normalizeReaderPreferences({ epub: { fontSize: 20, lineHeight: 1.85, letterSpacing: 0.03 }, comic: { zoom: 1.7 }, pdf: { rotation: 90 } });
  assert.equal(readerSettingValue(preferences, 'fontSize'), '20');
  assert.equal(readerSettingValue(preferences, 'lineHeight'), '1.85');
  const edited = changeReaderSetting(preferences, 'fontWeight', '700');
  assert.equal(edited.epub.lineHeight, 1.85);
  assert.equal(edited.epub.letterSpacing, 0.03);
  const text = resetReaderPreferencesForFormat(edited, 'reflowable');
  assert.deepEqual(text.epub, DEFAULT_READER_PREFERENCES.epub);
  assert.deepEqual(text.comic, edited.comic);
  assert.deepEqual(text.pdf, edited.pdf);
  assert.deepEqual(resetReaderPreferences(edited), DEFAULT_READER_PREFERENCES);
});

test('text layout exposes independent LTR RTL and horizontal vertical choices', () => {
  const readingProgression = READER_SETTINGS_CATALOG.settings.find((setting) => setting.id === 'textReadingProgression');
  const writingMode = READER_SETTINGS_CATALOG.settings.find((setting) => setting.id === 'textWritingMode');
  assert.equal(readingProgression?.section, 'layout');
  assert.equal(writingMode?.section, 'layout');
  assert.equal(readerSettingValue(DEFAULT_READER_PREFERENCES, 'textReadingProgression'), 'ltr');
  assert.equal(readerSettingValue(DEFAULT_READER_PREFERENCES, 'textWritingMode'), 'horizontal');
  const verticalRtl = changeReaderSetting(
    changeReaderSetting(DEFAULT_READER_PREFERENCES, 'textReadingProgression', 'rtl'),
    'textWritingMode',
    'vertical'
  );
  assert.equal(verticalRtl.epub.readingProgression, 'rtl');
  assert.equal(verticalRtl.epub.writingMode, 'vertical');
});

test('settings availability produces stable contextual results', () => {
  const supportedControls = new Set(READER_SETTINGS_CATALOG.settings.flatMap((setting) => setting.control ? [setting.control] : []));
  const context = {
    morphology: 'reflowable' as const,
    ready: true,
    supportedControls,
    wideViewport: true,
    wakeLockSupported: true,
    canZoom: true,
    preferences: DEFAULT_READER_PREFERENCES
  };
  assert.equal(readerSettingAvailability('textSpread', context).availability, 'available');
  const vertical = normalizeReaderPreferences({ epub: { writingMode: 'vertical', flow: 'paginated', spreadMode: 'double' } });
  assert.deepEqual(readerSettingAvailability('textFlow', { ...context, preferences: vertical }), {
    availability: 'temporarilyUnavailable', reason: 'verticalWritingMode'
  });
  assert.deepEqual(readerSettingAvailability('textSpread', { ...context, preferences: vertical }), {
    availability: 'temporarilyUnavailable', reason: 'verticalWritingMode'
  });
  assert.deepEqual(readerSettingAvailability('textPageWidth', { ...context, wideViewport: false }), {
    availability: 'temporarilyUnavailable', reason: 'narrowViewport'
  });
  assert.equal(readerSettingAvailability('comicSpread', context).availability, 'notApplicable');
  assert.deepEqual(readerSettingAvailability('swipePageTurn', context), {
    availability: 'notImplemented', reason: 'fixedTextSwipe'
  });
  supportedControls.delete('VolumeKeys');
  assert.deepEqual(readerSettingAvailability('volumeKeyPageTurn', context), {
    availability: 'notImplemented', reason: 'notImplemented'
  });
});

test('listening preferences preserve the voice identity across layout edits and reset with Reader V6', () => {
  const voice = { id: 'local:mei', language: 'zh-CN' };
  const saved = normalizeReaderPreferences({ speech: { voice, speed: 1.2 } });
  assert.deepEqual(changeReaderSetting(saved, 'fontWeight', '700').speech, { voice, speed: 1.2 });
  assert.deepEqual(changeReaderSetting(saved, 'speechSpeed', '1.1').speech, { voice, speed: 1.1 });
  assert.deepEqual(resetReaderPreferencesForFormat(saved, 'pdf').speech, { speed: 1, voice: null });
  assert.throws(() => normalizeReaderPreferences({ speech: { speed: 0 } }));
  assert.throws(() => normalizeReaderPreferences({ speech: { voice: { id: 'local:mei' } } }));
});

test('a first edit preserves the book layout, supports reset per cell and follows the next direction', () => {
  const settings = preferencesToReaderSettings(normalizeReaderPreferences({ comic: { tapLayout: 'left' } }));
  const base = readerBindings(settings, 'comic');
  const edited = { ...settings, ...base.assign(0, 'appearance') };
  const saved = normalizeReaderPreferences(readerSettingsToPreferences(edited));
  const restored = preferencesToReaderSettings(saved);
  const comic = readerBindings(restored, 'comic');
  assert.deepEqual(comic.grid, ['appearance', ...base.grid.slice(1)]);
  assert.deepEqual(comic.profile.zones, ['appearance', '', '', '', '', '', '', '', '']);
  assert.deepEqual(comic.guided, base.guided);
  assert.deepEqual(readerBindings(restored, 'reflowable').grid, readerBindings(settings, 'reflowable').grid);
  assert.deepEqual(readerBindings({ ...restored, ...comic.assign(0, '') }, 'comic').grid, base.grid);
  const rtl = readerBindings({ ...restored, comicTapLayout: 'edges', comicDirection: 'rtl' }, 'comic');
  assert.equal(rtl.grid[0], 'appearance');
  assert.equal(rtl.grid[3], 'next');
  assert.equal(rtl.grid[5], 'previous');
  const swapped = readerBindings({ ...edited, ...comic.swap() }, 'comic');
  assert.equal(swapped.grid[0], 'appearance');
  assert.equal(swapped.grid[3], 'previous');
  assert.equal(swapped.grid[4], 'menu');
  assert.deepEqual(swapped.swap().comfort?.profiles.comic.zones, comic.profile.zones);
});

test('legacy reversed, disabled and complete custom layouts remain distinct', () => {
  const zones = ['none', 'menu', 'search', 'next', 'menu', 'previous', 'contents', 'auto', 'bookmark'];
  const settings = preferencesToReaderSettings(normalizeReaderPreferences({
    interaction: { tapZones: 'reversed', keyboardPageTurn: false },
    epub: { comfort: { zones, keys: { PageUp: 'search', wheelDown: 'next' } } }
  }));
  const comic = readerBindings(settings, 'comic');
  assert.deepEqual(readerBindings(settings, 'pdf').grid, zones);
  assert.deepEqual(readerBindings(settings, 'comic', true).grid, zones);
  assert.equal(comic.grid[2], 'menu');
  assert.equal(comic.keys.PageUp, 'menu');
  assert.equal(comic.keys.wheelDown, 'next');
  assert.deepEqual(comic.defaults, {});
  const reset = readerBindings(settings, 'reflowable', true).change({ zones: [] });
  assert.equal(readerBindings({ ...settings, ...reset }, 'reflowable').grid[0], 'next');
  assert.deepEqual(readerBindings({ ...settings, ...reset, tapZones: 'disabled' }, 'reflowable').grid, Array(9).fill('menu'));
});

test('temporary flow, vertical timed steps and forced swipe are not durable edits', () => {
  const manual = normalizeReaderPreferences({ interaction: { swipePageTurn: false }, epub: { writingMode: 'vertical' } });
  const screen = projectReadiumEffectivePreferences(automaticLayout(manual, 'reflowable', false));
  assert.equal(screen.epub.flow, 'scrolled');
  assert.equal(screen.interaction.swipePageTurn, true);
  assert.equal(automaticLayout(manual, 'pdf', true).pdf.flow, 'continuous');
  assert.equal(automaticLayout(manual, 'comic', true).comic.flow, 'scrolled');
  const displayed = preferencesToReaderSettings(screen);
  const edited = applyReaderSettingsEdit(manual, displayed, { ...displayed, fontSize: 24 });
  assert.equal(edited.epub.fontSize, 24);
  assert.equal(edited.interaction.swipePageTurn, false);
  assert.equal(edited.epub.flow, 'paginated');
  assert.equal(edited.pdf.flow, 'paged');
  assert.equal(edited.comic.flow, 'paginated');
});

test('page presets keep the four custom margins and PDF fitting always resets magnification', () => {
  const manual = normalizeReaderPreferences({ epub: { design: { customMargins: true, marginTop: 37 } }, pdf: { zoom: 2 } });
  const uniform = changeReaderSetting(manual, 'pageMargin', manual.epub.pageMargin);
  assert.equal(readerSettingInPanel(uniform, 'marginTop'), false);
  const separate = changeReaderSetting(uniform, 'pageMargin', 'custom');
  assert.equal(readerSettingValue(separate, 'pageMargin'), 'custom');
  assert.equal(separate.epub.design.marginTop, 37);
  for (const fit of ['width', 'page']) {
    const result = changeReaderSetting(manual, 'pdfFit', fit);
    assert.equal(result.pdf.zoom, 1);
    assert.equal(result.pdf.fit, fit);
  }
});
