import {
  DEFAULT_READER_PREFERENCES,
  READER_SETTINGS_CATALOG,
  changeReaderSetting,
  normalizeReaderPreferences,
  readerSettingAvailability,
  readerSettingValue
} from '@shuku/reader-core';
import assert from 'node:assert/strict';
import test from 'node:test';

test('the Reader catalog groups details without burying direct controls or actions', () => {
  const { settings, sections } = READER_SETTINGS_CATALOG;
  const top = settings.filter(({ section, sheet }) => section === 'top' && !sheet);
  assert.deepEqual(top.map(({ id }) => id), ['brightness', 'fontSize', 'theme']);
  const turning = settings.filter(({ section }) => section === 'turning');
  assert.deepEqual(turning.filter(({ sheet }) => !sheet).map(({ id }) => id), ['comicDoubleTap', 'autoRead', 'inputBindings']);
  assert.deepEqual(turning.filter(({ sheet }) => sheet === 'turning').map(({ id }) => id),
    ['epubAnimation', 'comicAnimation', 'tapZones', 'swipePageTurn', 'comicTapLayout',
      'comicTurnSeconds', 'comicScrollSpeed', 'pdfTurnSeconds', 'pdfScrollSpeed']);
  for (const { id, advanced } of sections) {
    const rows = settings.filter(({ section }) => section === id);
    if (advanced) assert.ok(rows.every(({ sheet }) => sheet === 'advanced'));
    else assert.ok(rows.every(({ sheet }) => !sheet || sheet === id));
  }
});

test('settings edits preserve non-preset values and reset every format', () => {
  const preferences = normalizeReaderPreferences({ epub: { fontSize: 20, lineHeight: 1.85, letterSpacing: 0.03 }, comic: { zoom: 1.7 }, pdf: { rotation: 90 } });
  assert.equal(readerSettingValue(preferences, 'quickFontSize'), '20');
  assert.equal(readerSettingValue(preferences, 'lineHeight'), '1.85');
  const edited = changeReaderSetting(preferences, 'fontWeight', '700');
  assert.equal(edited.epub.lineHeight, 1.85);
  assert.equal(edited.epub.letterSpacing, 0.03);
  assert.deepEqual(changeReaderSetting(edited, 'reset', ''), DEFAULT_READER_PREFERENCES);
});

test('text layout exposes independent LTR RTL and horizontal vertical choices', () => {
  const readingProgression = READER_SETTINGS_CATALOG.settings.find((setting) => setting.id === 'textReadingProgression');
  const writingMode = READER_SETTINGS_CATALOG.settings.find((setting) => setting.id === 'textWritingMode');
  assert.equal(readingProgression?.section, 'textLayoutAdvanced');
  assert.equal(writingMode?.section, 'textLayoutAdvanced');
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
  assert.deepEqual(changeReaderSetting(saved, 'reset', '').speech, { speed: 1, voice: null });
  assert.throws(() => normalizeReaderPreferences({ speech: { speed: 0 } }));
  assert.throws(() => normalizeReaderPreferences({ speech: { voice: { id: 'local:mei' } } }));
});
