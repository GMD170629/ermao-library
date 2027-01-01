import assert from 'node:assert/strict';
import test from 'node:test';
import { normalizeReaderPreferences } from '@shuku/reader-core';
import remote from '../../../../../packages/reader-contracts/fixtures/reader-preference-layers-v1.json';
import deviceNames from '../../../../../packages/reader-contracts/fixtures/reader-device-names-v1.json';
import { copyCategories, deviceFields, deviceLabel } from './device-settings';
import { emptyArchive, PreferenceLayers } from './preference-layers';

test('reader device names match native clients and omit installation suffixes', () => {
  for (const { id, name, displayName, kind } of deviceNames) {
    assert.deepEqual(deviceLabel({ id, name }), { displayName, kind });
  }
});

const empty = { defaults: null, book: null };

test('local screen, book and session overrides remain separate after re-opening', () => {
  const profile = new PreferenceLayers(normalizeReaderPreferences({}), emptyArchive(), 'novel', 'phone');
  profile.sync(true, false);
  profile.independentGroup('width', true);
  profile.receive(remote, empty);
  const p = profile.effective;
  assert.equal(profile.scope, 'book');
  assert.equal(p.epub.fontSize, 22);
  assert.equal(p.epub.pageWidth, 1350);
  assert.equal(p.epub.personal.chineseFont, 'my-font');
  assert.equal(p.epub.comfort.keys.d, 'next');
  assert.ok(p.epub.comfort.showChapter);
  profile.scope = 'session';
  profile.edit({ ...p, epub: { ...p.epub, fontSize: 26 } });
  assert.equal(profile.effective.epub.fontSize, 26);
  assert.ok(!profile.dirty);
  const reopen = (book: string, screen: string) =>
    new PreferenceLayers(profile.defaults, structuredClone(profile.archive), book, screen).effective.epub;
  assert.equal(reopen('novel', 'phone').fontSize, 22);
  assert.equal(reopen('another', 'phone').fontSize, 20);
  assert.equal(reopen('novel', 'tablet').pageWidth, 980);
  profile.reset('session');
  profile.reset('book');
  profile.reset('device');
  assert.equal(profile.effective.epub.fontSize, 20);
  assert.equal(profile.effective.epub.pageWidth, 980);
  assert.equal(profile.patch(remote).book?.['epub.fontSize'], null);
});

test('sync only sends edits, ignores local controls and retains changes made in flight', () => {
  const profile = new PreferenceLayers(normalizeReaderPreferences({}), emptyArchive(), 'novel', 'phone');
  profile.sync(true, false);
  profile.edit(normalizeReaderPreferences({ epub: { fontSize: 23 }, interaction: { volumeKeyPageTurn: true } }));
  const sent = profile.patch(remote);
  assert.deepEqual(sent.defaults, { 'epub.fontSize': 23 });
  profile.edit(normalizeReaderPreferences({ epub: { fontSize: 24 } }, profile.effective));
  profile.receive(remote, sent);
  assert.deepEqual(profile.patch(remote).defaults, { 'epub.fontSize': 24 });
  assert.equal(profile.defaults.interaction.volumeKeyPageTurn, true);
  profile.promote();
  assert.equal(profile.defaults.epub.fontSize, 22);
  assert.ok(!profile.hasBook);
  profile.reset('global');
  assert.equal(profile.defaults.epub.fontSize, 18);
});

test('promotion keeps independent text settings and a book keeps its own paper file', () => {
  const profile = new PreferenceLayers(normalizeReaderPreferences({}), emptyArchive(), 'novel', 'phone');
  profile.independentGroup('text', true);
  profile.scope = 'book';
  profile.edit(normalizeReaderPreferences({ epub: { fontSize: 25, personal: { paper: 'image', paperImage: 'paper' } } }, profile.effective));
  const other = new PreferenceLayers(profile.defaults, structuredClone(profile.archive), 'another', 'phone');
  assert.ok(other.references('paper'));
  profile.promote();
  assert.equal(profile.effective.epub.fontSize, 25);
  assert.equal(profile.defaults.epub.fontSize, 25);
  assert.deepEqual(profile.independent, ['text']);
  assert.ok(!profile.hasBook);
});

test('joining sync keeps both devices’ imports without reversing subsequent deletions', () => {
  const local = { id: 'local', name: 'Local' };
  const other = { id: 'other', name: 'Other' };
  const p = normalizeReaderPreferences({ epub: { personal: { fonts: [local] } } });
  const profile = new PreferenceLayers(p, emptyArchive(), 'novel', 'phone');
  profile.sync(true, false);
  const cloud = { defaults: { 'epub.personal.fonts': [other] }, book: null };
  const joined = profile.patch(cloud);
  profile.receive(joined, joined);
  assert.deepEqual(profile.effective.epub.personal.fonts, [other, local]);
  const next = profile.patch(cloud);
  assert.equal(next.defaults, null);
  profile.receive(cloud, next);
  assert.deepEqual(profile.effective.epub.personal.fonts, [other]);
});

test('a remote book reset restores inheritance without sending the old override', () => {
  const profile = new PreferenceLayers(normalizeReaderPreferences({}), emptyArchive(), 'novel', 'phone');
  profile.sync(true, false);
  assert.deepEqual(Object.keys(profile.patch(empty).defaults ?? {}).sort(), Object.keys(remote.defaults).sort());
  profile.receive(remote, empty);
  const reset = { ...remote, book: {} };
  profile.receive(reset, profile.patch(reset));
  assert.equal(profile.scope, 'global');
  assert.equal(profile.effective.epub.fontSize, 20);
  assert.deepEqual(profile.patch(reset), empty);
});

test('fixed-page sync copies shared theme and inputs without importing text assets or layout', () => {
  const phone = normalizeReaderPreferences({
    appearance: { theme: 'green' },
    epub: { fontSize: 24, comfort: { keys: { j: 'contents' }, showTitle: true }, personal: { paper: 'image', paperImage: 'sheet' } }
  });
  const local = normalizeReaderPreferences({ epub: { fontSize: 21 } });
  const result = copyCategories(local, deviceFields(phone), ['theme', 'controls', 'status'], true);
  assert.deepEqual([...result.files], []);
  assert.equal(result.preferences.appearance.theme, 'green');
  assert.equal(result.preferences.epub.comfort.keys.j, 'contents');
  assert.equal(result.preferences.epub.comfort.showTitle, true);
  assert.equal(result.preferences.epub.fontSize, 21);
  assert.deepEqual(result.preferences.epub.personal, local.epub.personal);
});

test('device sync transfers selected styles and keeps the receiving library', () => {
  const phone = normalizeReaderPreferences({ epub: { fontSize: 24, personal: {
    fonts: [{ id: 'used', name: 'Used' }, { id: 'other', name: 'Unused' }],
    chineseFont: 'used', paper: 'image', paperImage: 'sheet'
  } } });
  const tablet = normalizeReaderPreferences({ epub: { personal: { fonts: [{ id: 'local', name: 'Local' }] } } });
  const source = deviceFields(phone);
  const fonts = copyCategories(tablet, source, ['fonts']);
  assert.deepEqual([...fonts.files], ['used']);
  assert.deepEqual(fonts.preferences.epub.personal.fonts.map((font) => font.id), ['local', 'used']);
  assert.equal(fonts.preferences.epub.fontSize, tablet.epub.fontSize);
  const theme = copyCategories(tablet, source, ['theme']);
  assert.deepEqual([...theme.files], ['sheet']);
  assert.equal(theme.preferences.epub.personal.paperImage, 'sheet');
  assert.deepEqual(theme.preferences.epub.personal.fonts, tablet.epub.personal.fonts);
});

test('copying controls keeps the screen setting and the local comic layout separate', () => {
  const phone = normalizeReaderPreferences({
    interaction: { keepScreenAwake: true, tapZones: 'reversed' },
    epub: { comfort: { profiles: { pdf: { preset: 'vertical', keys: { k: 'contents' }, zones: [] } } } }
  });
  const local = normalizeReaderPreferences({ comic: { tapLayout: 'right' } });
  const controls = copyCategories(local, deviceFields(phone), ['controls'], true).preferences;
  assert.equal(controls.interaction.keepScreenAwake, false);
  assert.equal(controls.interaction.tapZones, 'reversed');
  assert.equal(controls.epub.comfort.profiles.pdf.keys.k, 'contents');
  assert.equal(controls.comic.tapLayout, 'right');
  const screen = copyCategories(local, deviceFields(phone), ['screen'], true).preferences;
  assert.equal(screen.interaction.keepScreenAwake, true);
  assert.equal(screen.interaction.tapZones, local.interaction.tapZones);
  assert.deepEqual(screen.epub.comfort.profiles, {});
});

test('a legacy controls override retains the independent screen setting when the groups split', () => {
  const archive = emptyArchive();
  archive.screens.phone = { values: { 'interaction.keepScreenAwake': true }, independent: ['controls'] };
  const saved = normalizeReaderPreferences({ interaction: { keepScreenAwake: false } });
  const layers = new PreferenceLayers(saved, archive, 'book', 'phone');
  layers.independentGroup('controls', false);
  assert.deepEqual(layers.independent, ['screen']);
  assert.equal(layers.effective.interaction.keepScreenAwake, true);
  layers.independentGroup('screen', false);
  assert.equal(layers.effective.interaction.keepScreenAwake, false);
});
