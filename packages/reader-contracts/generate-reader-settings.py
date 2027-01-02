#!/usr/bin/env python3
"""Generate shared Reader settings and navigation metadata."""
import argparse
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / 'apps/mobile/shared/src/commonMain/kotlin/com/ermao/library/shared/modules/reader'
CATALOG = json.loads((Path(__file__).parent / 'reader-settings.json').read_text(encoding='utf-8'))
NAVIGATION_POLICY = json.loads((Path(__file__).parent / 'reader-navigation-policy.json').read_text(encoding='utf-8'))
CHECK = argparse.ArgumentParser()
CHECK.add_argument('--check', action='store_true')
CHECK = CHECK.parse_args().check

def write(path, content):
    if CHECK:
        if not path.exists() or path.read_text(encoding='utf-8') != content:
            raise SystemExit(f'Stale generated Reader contract: {path.relative_to(ROOT)}')
    else:
        path.write_text(content, encoding='utf-8', newline='\n')

def quote(value):
    return json.dumps(value, ensure_ascii=False)

sections = {s['id']: s for s in CATALOG['sections']}

def setting_with_sheet(row):
    row = row.copy()
    direct = row.pop('direct', False)
    section = sections[row['section']]
    # A grouped section has one entry at its first visible member. Individual
    # actions can still open their own sheet directly from the parent.
    grouped = section.get('grouped', False)
    assert not direct or grouped
    if section['advanced']:
        sheet = 'advanced'
    elif grouped and not direct:
        sheet = section['id']
    else:
        sheet = ''
    row['sheet'] = sheet
    return row

android_rows = [setting_with_sheet(row) for row in CATALOG['settings']]
assert all(row.get('platform') in (None, 'android') for row in android_rows)
rows = [row for row in android_rows if 'platform' not in row]
common_sections = [s for s in sections.values() if 'platform' not in s]
assert all(s.get('platform') in (None, 'android') for s in sections.values())
groups = CATALOG['optionGroups']
availability_reasons = CATALOG['availabilityReasons']
availability_rules = CATALOG['availabilityRules']
preference_version = CATALOG['preferenceVersion']
visibility = CATALOG['panelVisibility']
panel_rules = {
    'autoPanelOnly': ('false', 'false'),
    'individualMargins': ('preferences.epub.design.customMargins', 'preferences.epub.design.customMargins'),
    'multipleColumns': ("preferences.epub.spreadMode !== 'single' && preferences.epub.flow === 'paginated' && preferences.epub.writingMode === 'horizontal'",
                        'preferences.epub.spreadMode != ReaderSpreadMode.Single && preferences.epub.flow == ReaderReadingMode.Paged && preferences.epub.writingMode == ReaderWritingMode.Horizontal'),
    'continuousComic': ("preferences.comic.flow === 'scrolled'", 'preferences.comic.flow == ReaderReadingMode.ContinuousScroll'),
}
base_availability_checks = [
    ('!context.ready', '!ready', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'engineNotReady'),
    ('!context.supportedControls.has(setting.control) && context.nativeUnavailable?.has(setting.control)',
     'control !in capabilities.supportedControls && control in nativeUnavailable', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'publicationConstraint'),
    ("setting.control === 'Swipe' && context.morphology === 'reflowable'",
     'control == ReaderControl.Swipe && morphology == ReaderMorphology.Reflowable && !capabilities.supportsSwipeToggle',
     'notImplemented', 'NotImplemented', 'fixedTextSwipe'),
    ('!context.supportedControls.has(setting.control)', 'control !in capabilities.supportedControls', 'notImplemented', 'NotImplemented', 'notImplemented'),
]
contextual_availability_checks = [
    ('textLayout', "!context.supportedControls.has('WritingMode')", '!capabilities.supportsWritingMode', 'notApplicable', 'NotApplicable', 'publicationConstraint'),
    ('wideViewport', '!context.wideViewport', '!wideViewport', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'narrowViewport'),
    ('wakeLock', '!context.wakeLockSupported', '!wakeLockSupported', 'notImplemented', 'NotImplemented', 'wakeLockUnavailable'),
    ('zoom', '!context.canZoom', '!canZoom', 'notImplemented', 'NotImplemented', 'zoomUnavailable'),
    ('tintedPdfPaper', "context.preferences.pdf.paper === 'original'", 'preferences.pdf.paper == ReaderPdfPaper.Original', 'notApplicable', 'NotApplicable', 'tintedPaperRequired'),
    ('manualPdfCrop', "context.preferences.pdf.cropMargins !== 'manual'", 'preferences.pdf.cropMargins != ReaderPdfCropMargins.Manual', 'notApplicable', 'NotApplicable', 'manualCropRequired'),
    ('paginatedReflowable', "context.preferences.epub.flow === 'scrolled'", 'preferences.epub.flow == ReaderReadingMode.ContinuousScroll', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'scrollingMode'),
    ('horizontalWritingMode', "context.preferences.epub.writingMode === 'vertical'", 'preferences.epub.writingMode == ReaderWritingMode.Vertical', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'verticalWritingMode'),
    ('paginatedComic', "context.preferences.comic.flow === 'scrolled'", 'preferences.comic.flow == ReaderReadingMode.ContinuousScroll', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'scrollingMode'),
    ('doubleComicSpread', "context.preferences.comic.spreadMode !== 'double'", 'preferences.comic.spreadMode != ReaderComicSpreadMode.Double', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'requiresDoubleSpread'),
    ('optimizationEnabled', '!context.preferences.epub.optimization.enabled', '!preferences.epub.optimization.enabled', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'optimizationDisabled'),
    ('publisherStylesOff', 'context.preferences.epub.typography.preservePublisherStyles', 'preferences.epub.typography.preservePublisherStyles', 'temporarilyUnavailable', 'TemporarilyUnavailable', 'publisherStylesActive'),
]
assert len({r['id'] for r in android_rows}) == len(android_rows)
for row in android_rows:
    assert row['section'] in sections
    assert sections[row['section']].get('platform') in (None, row.get('platform'))
    assert row['options'] is None or row['options'] in groups
    assert row['label']['en-US'] and row['label']['zh-CN']
setting_ids = {row['id'] for row in rows}
for members in availability_rules.values():
    assert set(members) <= setting_ids
assert set(availability_rules) == {check[0] for check in contextual_availability_checks}
assert all(check[-1] in availability_reasons for check in base_availability_checks + contextual_availability_checks)

# iOS may rename native editable fields, but may not omit a catalog preference.
ios_binding = (ROOT / 'apps/mobile/iosApp/ErmaoLibrary/Features/Reader/IosReaderControlSession.swift').read_text(encoding='utf-8')
wire_fields = ios_binding.split('private static let wireFields:', 1)[1].split(']\n', 1)[0]
assert set(re.findall(r'"([a-zA-Z.]+)":', wire_fields)) == (
    {r['path'] for r in rows if r['path'] and not r['path'].startswith('epub.comfort.')}
    | set(CATALOG['bindingPaths'])
)
for row in android_rows:
    if row['limits'] is not None:
        minimum, maximum, step = row['limits']
        assert (maximum is None or minimum < maximum) and step > 0

runtime_catalog = {key: value for key, value in CATALOG.items() if key != 'preferenceVersion'}
# Both clients project exactly the same fields when copying a device category.
source = CATALOG['preferenceGroups']
fonts = ['epub.fontFamily', 'epub.personal.chineseFont', 'epub.personal.latinFont']
device_categories = {
    'theme': source['colors'] + ['epub.personal.themes'],
    'fonts': fonts + ['epub.personal.fonts'],
    'text': [p for p in source['text'] if p not in fonts],
    'layout': source['width'] + source['margins'],
    'mode': source['mode'], 'controls': source['controls'], 'status': source['status'],
    'screen': source['screen']
}
assert sorted(sum(device_categories.values(), [])) == sorted(sum(source.values(), []))
assert [option['value'] for option in groups['READER_DEVICE_CATEGORIES']] == list(device_categories)
runtime_catalog['deviceCategories'] = device_categories
# Fixed-page readers can copy shared controls without replacing text typography or assets.
common_categories = {
    key: [p for p in paths if not p.startswith('epub.') or p.startswith('epub.comfort.')]
    for key, paths in device_categories.items()
}
common_categories = {key: paths for key, paths in common_categories.items() if paths}
runtime_catalog['commonDeviceCategories'] = common_categories
runtime_catalog['settings'] = rows
runtime_catalog['sections'] = [
    {key: value for key, value in section.items() if key != 'grouped'} for section in common_sections
]
ts = '// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.\n'
actions = [o['value'] for o in groups['READER_INPUT_ACTIONS']]
presets = [o['value'] for o in groups['READER_TAP_PRESETS']] + ['reversed']
write(ROOT / 'packages/reader-core/src/reader-input-actions.generated.ts',
    ts+'export const READER_INPUT_ACTIONS = '+json.dumps(actions)+' as const;\n'
    +'export const READER_TAP_PRESETS = '+json.dumps(presets)+' as const;\n')
ts += 'export const READER_SETTINGS_CATALOG = ' + json.dumps(runtime_catalog, ensure_ascii=False, indent=2) + ' as const;\n'


# Resolve domain types from their owner; no parallel handwritten preference model.
model = (BASE / 'domain/ReaderPreferences.kt').read_text(encoding='utf-8')
web_types = (ROOT / 'packages/reader-core/src/types.ts').read_text(encoding='utf-8')
web_preference_version = re.search(r'export const READER_PREFERENCES_VERSION = (\d+) as const;', web_types)
kmp_preference_version = re.search(r'const val SCHEMA_VERSION = (\d+)', model)
assert web_preference_version and int(web_preference_version.group(1)) == preference_version
assert kmp_preference_version and int(kmp_preference_version.group(1)) == preference_version
model += (BASE / 'domain/ReaderStyleLibrary.kt').read_text(encoding='utf-8')
classes = {}
for name, body in re.findall(r'data class (\w+)\(\n(.*?)\n\)', model, re.S):
    classes[name] = dict(re.findall(r'val (\w+): (\w+)', body))
def field_type(path):
    current = 'ReaderPreferences'
    for part in path.split('.'):
        current = classes[current][part]
    return current

def copy_expression(parts, value, prefix='preferences'):
    field, *rest = parts
    replacement = copy_expression(rest, value, prefix+'.'+field) if rest else value
    return f'{prefix}.copy({field} = {replacement})'

ts += "\nexport type ReaderSettingId = typeof READER_SETTINGS_CATALOG.settings[number]['id'];\n"
ts += "export type ReaderControlId = NonNullable<typeof READER_SETTINGS_CATALOG.settings[number]['control']>;\n"
ts += "export type ReaderControlAvailability = 'available' | 'temporarilyUnavailable' | 'notImplemented' | 'notApplicable';\n"
ts += "export type ReaderAvailabilityReason = keyof typeof READER_SETTINGS_CATALOG.availabilityReasons;\n"
ts += "export type ReaderSettingAvailabilityContext = Readonly<{ morphology: 'reflowable' | 'comic' | 'pdf'; ready: boolean; supportedControls: ReadonlySet<string>; nativeUnavailable?: ReadonlySet<string>; wideViewport: boolean; wakeLockSupported: boolean; canZoom: boolean; preferences: ReaderPreferences }>;\n"
ts += "import { normalizeReaderPreferences } from './preferences';\nimport type { ReaderPreferences } from './types';\n"
ts += "export function readerSettingInPanel(preferences: ReaderPreferences, id: ReaderSettingId): boolean {\n  switch (id) {\n"
for rule, ids in visibility.items():
    ts += ''.join('    case '+quote(name)+':\n' for name in ids)+'      return '+panel_rules[rule][0]+';\n'
ts += "    default: return true;\n  }\n}\n"
ts += "export function readerSettingValue(preferences: ReaderPreferences, id: ReaderSettingId): string {\n  switch (id) {\n"
for row in rows:
    if row['kind'] == 'library' or not row['path']:
        ts += f"    case {quote(row['id'])}: return '';\n"
    elif row['kind'] == 'voice':
        ts += f"    case {quote(row['id'])}: return preferences.{row['path']}?.id ?? '';\n"
    elif row['id'] == 'pageMargin':
        ts += "    case 'pageMargin': return preferences.epub.design.customMargins ? 'custom' : preferences.epub.pageMargin;\n"
    elif row['path']: ts += f"    case {quote(row['id'])}: return String(preferences.{row['path']});\n"
ts += "  }\n}\n"
ts += "export function changeReaderSetting(preferences: ReaderPreferences, id: ReaderSettingId, value: string): ReaderPreferences {\n  switch (id) {\n"
def ts_copy(parts, value, prefix='preferences'):
    field, *rest = parts
    replacement = ts_copy(rest, value, prefix+'.'+field) if rest else value
    return '{ ...'+prefix+', '+field+': '+replacement+' }'
for row in rows:
    if row['kind'] == 'library' or not row['path']:
        ts += f"    case {quote(row['id'])}: throw new TypeError('Use the dedicated reader action');\n"
        continue
    if row['kind'] == 'voice':
        ts += f"    case {quote(row['id'])}: throw new TypeError('Voice requires an identifier and language');\n"
        continue
    if row['id'] == 'pageMargin':
        ts += """    case 'pageMargin': return normalizeReaderPreferences({ ...preferences, epub: { ...preferences.epub,
      pageMargin: value === 'custom' ? preferences.epub.pageMargin : value,
      design: { ...preferences.epub.design, customMargins: value === 'custom' } } });
"""
        continue
    if row['id'] == 'pdfFit':
        ts += "    case 'pdfFit': return normalizeReaderPreferences({ ...preferences, pdf: { ...preferences.pdf, fit: value, zoom: 1 } });\n"
        continue
    typ = field_type(row['path'])
    value = 'value === \'true\'' if typ == 'Boolean' else 'Number(value)' if typ in ('Int','Double') else 'value'
    ts += f"    case {quote(row['id'])}: return normalizeReaderPreferences({ts_copy(row['path'].split('.'), value)});\n"
ts += "  }\n}\n"
ts += '''export function readerSettingAvailability(id: ReaderSettingId, context: ReaderSettingAvailabilityContext): Readonly<{ availability: ReaderControlAvailability; reason?: ReaderAvailabilityReason }> {
  const setting = READER_SETTINGS_CATALOG.settings.find((candidate) => candidate.id === id);
  if (!setting || !(setting.formats as readonly string[]).includes(context.morphology)) return { availability: 'notApplicable' };
  if (setting.control === null) return { availability: 'available' };
  const rules = READER_SETTINGS_CATALOG.availabilityRules;
'''
for ts_condition, _, ts_availability, _, reason in base_availability_checks:
    ts += f"  if ({ts_condition}) return {{ availability: '{ts_availability}', reason: '{reason}' }};\n"
for rule, ts_condition, _, ts_availability, _, reason in contextual_availability_checks:
    ts += f"  if (rules.{rule}.includes(id as never) && {ts_condition}) return {{ availability: '{ts_availability}', reason: '{reason}' }};\n"
ts += "  if (context.nativeUnavailable?.has(setting.control)) return { availability: 'temporarilyUnavailable', reason: 'publicationConstraint' };\n"
ts += "  return { availability: 'available' };\n}\n"
write(ROOT / 'packages/reader-core/src/setting-catalog.generated.ts', ts)

toolbar = NAVIGATION_POLICY['toolbar']
assert set(toolbar) == {'reflowable', 'comic', 'comicGuide', 'pdf'}
assert all(len(actions) == len(set(actions)) for actions in toolbar.values())
toolbar_actions = sorted({action for actions in toolbar.values() for action in actions})

def toolbar_enum(action):
    return action[0].upper() + action[1:]

def toolbar_list(kind):
    return 'listOf(' + ', '.join('ReaderToolbarAction.' + toolbar_enum(action) for action in toolbar[kind]) + ')'

scroll_policy = NAVIGATION_POLICY['scrollPageTurn']
assert 0 < scroll_policy['viewportFraction'] <= 1
assert scroll_policy['boundaryEpsilonCssPixels'] >= 0
pdf_strip = NAVIGATION_POLICY['pdfStrip']
assert 3 <= pdf_strip['windowMaxPages'] and pdf_strip['pageGap'] >= 0 and pdf_strip['thumbnailLongEdge'] > 0
pdf_paper = NAVIGATION_POLICY['pdfPaper']
assert 0 <= pdf_paper['neutralChroma'] < pdf_paper['fullChroma'] <= 255
def color_int(name, channel):
    rgb = pdf_paper[name][channel]
    assert len(rgb) == 3 and all(isinstance(value, int) and 0 <= value <= 255 for value in rgb)
    return '0x' + ''.join(f'{value:02x}' for value in rgb)

pdf_crop = NAVIGATION_POLICY['pdfCrop']
assert 0 < pdf_crop['sampleLongEdge'] and 0 <= pdf_crop['whiteThreshold'] < 255
assert 0 < pdf_crop['minimumAreaFraction'] < 1 and 0 < pdf_crop['marginFraction'] < 0.5
assert 0 <= pdf_crop['paddingPixels'] < pdf_crop['sampleLongEdge']
pdf_text = NAVIGATION_POLICY['pdfText']
assert 0 < pdf_text['maxRects'] <= pdf_text['maxQuoteUnits'] <= pdf_text['maxPageUnits']
assert pdf_text['maxHits'] > 0

navigation_ts = f'''// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.
import type {{ ReaderKind, ReaderReadingProgression, ReaderWritingMode }} from './types';

const toolbar = {json.dumps(toolbar, indent=2)} as const;
export type ReaderToolbarAction = typeof toolbar[keyof typeof toolbar][number];
export function readerToolbarActions(kind: ReaderKind, guided: boolean): readonly ReaderToolbarAction[] {{
  return toolbar[kind === 'comic' && guided ? 'comicGuide' : kind];
}}

export const READER_SCROLL_VIEWPORT_FRACTION = {scroll_policy['viewportFraction']} as const;
export const READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS = {scroll_policy['boundaryEpsilonCssPixels']} as const;
export const READER_PDF_STRIP = {json.dumps(pdf_strip, indent=2)} as const;
export const READER_PDF_PAPER = {json.dumps(pdf_paper, indent=2)} as const;
export const READER_PDF_CROP = {json.dumps(pdf_crop, indent=2)} as const;
export const READER_PDF_TEXT = {json.dumps(pdf_text, indent=2)} as const;

export type ReaderPageTurnDirection = 'previous' | 'next';
export type ReaderPhysicalHorizontalSide = 'left' | 'right';

export function readerScrollAxis(writingMode: ReaderWritingMode) {{
  return writingMode === 'vertical' ? 'horizontal' : 'vertical';
}}

export function readerPhysicalHorizontalPageTurn(
  side: ReaderPhysicalHorizontalSide,
  readingProgression: ReaderReadingProgression
): ReaderPageTurnDirection {{
  if (readingProgression === 'rtl') return side === 'left' ? 'next' : 'previous';
  return side === 'left' ? 'previous' : 'next';
}}

export function readerAdjacentResourceProgression(direction: ReaderPageTurnDirection): 0 | 1 {{
  return direction === 'previous' ? 1 : 0;
}}
'''
write(ROOT / 'packages/reader-core/src/reader-navigation-policy.generated.ts', navigation_ts)

kt = '''// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.
package com.ermao.library.shared.modules.reader.domain

data class ReaderSettingOption(val value: String, val key: String, val chinese: String, val english: String)
data class ReaderSettingSection(val id: String, val panel: String, val key: String, val chinese: String, val english: String, val advanced: Boolean)
data class ReaderAvailabilityReasonDefinition(val id: String, val key: String, val chinese: String, val english: String)
data class ReaderSettingDefinition(
    val id: String, val key: String, val section: String, val sheet: String, val kind: String,
    val chinese: String, val english: String, val unit: String, val control: ReaderControl?,
    val formats: List<ReaderMorphology>, val options: List<ReaderSettingOption>,
    val minimum: Double, val maximum: Double, val step: Double, val availabilityRules: Set<String>,
) {
    fun inPanel(preferences: ReaderPreferences): Boolean = when (id) {
'''
for rule, ids in visibility.items():
    kt += '        '+', '.join(map(quote, ids))+' -> '+panel_rules[rule][1]+'\n'
kt += '''        else -> true
    }

    fun value(preferences: ReaderPreferences): String = when (id) {
'''
for row in android_rows:
    # Dynamic voice choices are typed (ID + language), not scalar setting strings.
    if not row['path'] or row['kind'] in ('voice', 'library'): continue
    path = row['path']; typ = field_type(path)
    expr = f'preferences.{path}'
    expr += '.wireValue' if typ.startswith('Reader') else '.toString()'
    if row['id'] == 'pageMargin':
        expr = 'if (preferences.epub.design.customMargins) "custom" else ' + expr
    kt += f'        {quote(row["id"])} -> {expr}\n'
kt += '        else -> ""\n    }\n\n    @Throws(IllegalArgumentException::class)\n    fun change(preferences: ReaderPreferences, value: String): ReaderPreferences = when (id) {\n'
for row in android_rows:
    # Dynamic voice choices are typed (ID + language), not scalar setting strings.
    if not row['path'] or row['kind'] in ('voice', 'library'): continue
    path = row['path']; typ = field_type(path)
    expr = f'{typ}.entries.first {{ it.wireValue == value }}' if typ.startswith('Reader') else {'Int':'value.toInt()', 'Double':'value.toDouble()', 'Boolean':'value.toBooleanStrict()'}[typ]
    change = copy_expression(path.split("."), expr)
    if row['id'] == 'pageMargin':
        change = ('preferences.copy(epub = preferences.epub.copy('
                  'pageMargin = if (value == "custom") preferences.epub.pageMargin else ' + expr + ', '
                  'design = preferences.epub.design.copy(customMargins = value == "custom")))')
    if row['id'] == 'pdfFit':
        change = 'preferences.copy(pdf = preferences.pdf.copy(fit = ' + expr + ', zoom = 1.0))'
    kt += f'        {quote(row["id"])} -> {change}\n'
kt += '''        else -> error("Unknown reader setting")
    }
}

data class ReaderSettingState(
    val availability: ReaderControlAvailability,
    val reasonId: String? = null,
)

object ReaderSettingsCatalog {
'''
kt_resolver = '''fun resolveReaderControl(
    control: ReaderControl,
    morphology: ReaderMorphology,
    capabilities: ReaderCapabilities,
    preferences: ReaderPreferences,
    ready: Boolean,
    nativeUnavailable: Set<ReaderControl> = emptySet(),
): ReaderControlAvailability {
    val definitions = settings.filter { it.control == control }
    val setting = definitions.firstOrNull { morphology in it.formats }
    if (setting == null && definitions.isNotEmpty()) return ReaderControlAvailability.NotApplicable
    return resolveReaderState(
        control,
        morphology,
        setting,
        capabilities,
        preferences,
        ready,
        nativeUnavailable,
    ).availability
}

fun resolveReaderSetting(
    setting: ReaderSettingDefinition,
    morphology: ReaderMorphology,
    capabilities: ReaderCapabilities,
    preferences: ReaderPreferences,
    ready: Boolean,
    nativeUnavailable: Set<ReaderControl> = emptySet(),
    wideViewport: Boolean = true,
    wakeLockSupported: Boolean = true,
    canZoom: Boolean = true,
): ReaderSettingState {
    if (morphology !in setting.formats) {
        return ReaderSettingState(ReaderControlAvailability.NotApplicable)
    }
    val control = setting.control ?: return ReaderSettingState(ReaderControlAvailability.Available)
    return resolveReaderState(
        control,
        morphology,
        setting,
        capabilities,
        preferences,
        ready,
        nativeUnavailable,
        wideViewport,
        wakeLockSupported,
        canZoom,
    )
}

private fun resolveReaderState(
    control: ReaderControl,
    morphology: ReaderMorphology,
    setting: ReaderSettingDefinition?,
    capabilities: ReaderCapabilities,
    preferences: ReaderPreferences,
    ready: Boolean,
    nativeUnavailable: Set<ReaderControl>,
    wideViewport: Boolean = true,
    wakeLockSupported: Boolean = true,
    canZoom: Boolean = true,
): ReaderSettingState {
'''
for _, kt_condition, _, kt_availability, reason in base_availability_checks:
    kt_resolver += f'    if ({kt_condition}) return ReaderSettingState(ReaderControlAvailability.{kt_availability}, {quote(reason)})\n'
kt_resolver += '    val rules = setting?.availabilityRules.orEmpty()\n    return when {\n'
for rule, _, kt_condition, _, kt_availability, reason in contextual_availability_checks:
    kt_resolver += f'        {quote(rule)} in rules && {kt_condition} ->\n            ReaderSettingState(ReaderControlAvailability.{kt_availability}, {quote(reason)})\n'
kt_resolver += '''        control in nativeUnavailable ->
            ReaderSettingState(ReaderControlAvailability.TemporarilyUnavailable, "publicationConstraint")
        else -> ReaderSettingState(ReaderControlAvailability.Available)
    }
}
'''
kt += '\n'.join('    ' + line if line else '' for line in kt_resolver.splitlines()) + '\n\n'
kt += '    val androidSections: List<ReaderSettingSection> = listOf(\n'
for s in sections.values():
    args = [s['id'],s['panel'],'reader.catalog.section.'+s['id'],s['label']['zh-CN'],s['label']['en-US']]
    kt += '        ReaderSettingSection('+', '.join(map(quote,args))+', '+str(s['advanced']).lower()+'),\n'
android_only_sections = ', '.join(quote(s['id']) for s in sections.values() if 'platform' in s)
kt += '    )\n    val sections = androidSections' + ('.filterNot { it.id in setOf(' + android_only_sections + ') }' if android_only_sections else '') + '\n'
kt += '    val availabilityReasons: Map<String, ReaderAvailabilityReasonDefinition> = mapOf(\n'
for name, label in availability_reasons.items():
    kt += '        '+quote(name)+' to ReaderAvailabilityReasonDefinition('+', '.join(map(quote,[name,'reader.catalog.reason.'+name,label['zh-CN'],label['en-US']]))+'),\n'
kt += '    )\n    val androidSettings: List<ReaderSettingDefinition> = listOf(\n'
forms = {'reflowable':'Reflowable','comic':'Comic','pdf':'Pdf'}
for row in android_rows:
    args = [row['id'],'reader.catalog.'+row['id'],row['section'],row['sheet'],row['kind'],row['label']['zh-CN'],row['label']['en-US'],row.get('unit', '')]
    ctrl = 'ReaderControl.'+row['control'] if row['control'] else 'null'
    opts = ', '.join('ReaderSettingOption('+', '.join(map(quote,[o['value'],'reader.catalog.option.'+row['options']+'.'+o['value'],o['label']['zh-CN'],o['label']['en-US']]))+')' for o in groups.get(row['options'],[]))
    limits = row['limits'] or [0,0,0]
    rule_names = [name for name, members in availability_rules.items() if row['id'] in members]
    kt += '        ReaderSettingDefinition('+', '.join(map(quote,args))+', '+ctrl+', listOf('+', '.join('ReaderMorphology.'+forms[f] for f in row['formats'])+'), listOf('+opts+'), '+', '.join(('Double.POSITIVE_INFINITY' if v is None else str(float(v))) for v in limits)+', setOf('+', '.join(map(quote, rule_names))+')),\n'
android_only_ids = ', '.join(quote(row['id']) for row in android_rows if 'platform' in row)
kt += '    )\n    val settings = androidSettings.filterNot { it.id in setOf(' + android_only_ids + ') }\n}\n'
# Shared field ownership. V6 keeps hardware controls and speech on the device.
paths = CATALOG['preferenceGroups']
all_paths = [p for group in paths.values() for p in group]
assert len(set(all_paths)) == len(all_paths)
assert all(path.split('.')[0] in ('appearance', 'display', 'interaction', 'epub') for path in all_paths)
assert not set(all_paths).intersection({'appearance.eInk', 'interaction.volumeKeyPageTurn', 'epub.comfort.edgeLight'})
kt += 'object ReaderPreferenceFields {\n'
kt += '    val deviceCategories: Map<String, List<String>> = mapOf(\n'
for name, fields in device_categories.items():
    kt += '        '+quote(name)+' to listOf('+', '.join(map(quote, fields))+'),\n'
kt += '    )\n'
kt += '    val commonDeviceCategories: Map<String, List<String>> = mapOf(\n'
for name, fields in common_categories.items():
    kt += '        '+quote(name)+' to listOf('+', '.join(map(quote, fields))+'),\n'
kt += '    )\n'
kt += '    val explainUnavailable = setOf('+', '.join(map(quote, CATALOG['explainUnavailable']))+')\n'
kt += '    val groups: Map<String, List<String>> = mapOf(\n'
for name, fields in paths.items():
    kt += '        '+quote(name)+' to listOf('+', '.join(map(quote, fields))+'),\n'
kt += '    )\n'
kt += '    val tapLayouts: Map<String, List<String>> = mapOf(\n'
for name, layout in CATALOG['tapLayouts'].items():
    assert len(layout) == 9 and set(layout) <= {'previous', 'next', 'menu', 'back', 'forward'}
    kt += '        '+quote(name)+' to listOf('+', '.join(map(quote, layout))+'),\n'
kt += '    )\n'
for name in ('pageTurnKeys', 'comicPageTurnKeys'):
    kt += '    val '+name+' = mapOf(\n'
    for key, action in CATALOG[name].items():
        kt += '        '+quote(key)+' to '+quote(action)+',\n'
    kt += '    )\n'
for name, group in [('presets','READER_TAP_PRESETS'),('actions','READER_INPUT_ACTIONS'),('keyNavigation','READER_KEY_NAVIGATION'),('scopes','READER_PREFERENCE_SCOPES'),('deviceCategoryOptions','READER_DEVICE_CATEGORIES'),('mouse','READER_MOUSE_INPUTS')]:
    kt += '    val '+name+' = listOf(\n'
    for o in groups[group]:
        values = [o['value'], 'reader.catalog.option.'+group+'.'+o['value'], o['label']['zh-CN'], o['label']['en-US']]
        kt += '        ReaderSettingOption('+', '.join(map(quote, values))+'),\n'
    kt += '    )\n'
kt += '}\n'
server = '"""Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit."""\n\n'
server += 'SYNC_FIELDS = {\n'+''.join('    '+quote(p)+': '+quote(field_type(p))+',\n' for p in all_paths)+'}\n'
server += 'LIBRARY_FIELDS = frozenset({'+', '.join(map(quote, paths['library']))+'})\n'
server += 'ENUMS = {\n'
for name, body in re.findall(r'enum class (\w+)[^\n]*\{\n(.*?)\n\}', model, re.S):
    if name in {field_type(p) for p in all_paths}:
        values = re.findall(r'@SerialName\("([^"]+)"\)', body)
        entry = '    '+quote(name)+': '+json.dumps(values)+','
        if len(entry) > 88:
            entry = '    '+quote(name)+': [\n'+''.join('        '+quote(v)+',\n' for v in values)+'    ],'
        server += entry+'\n'
server += '}\n'
assert not ({field_type(p) for p in all_paths} - {'List', 'Int', 'Double', 'Map', 'Boolean', 'String'} - set(re.findall(r'"(\w+)": \[',server)))
bounds = {r['path']: tuple(r['limits'][:2]) for r in rows if r['path'] in all_paths and r['limits']}
server += 'BOUNDS: dict[str, tuple[float, float | None]] = {\n'+''.join('    '+quote(p)+': '+str(lim)+',\n' for p,lim in bounds.items())+'}\n'
server += 'INPUT_ACTIONS = frozenset(\n    {\n'+''.join('        '+quote(o['value'])+',\n' for o in groups['READER_INPUT_ACTIONS'])+'    }\n)\n'
write(ROOT / 'apps/api-python/app/modules/reader/presentation/reader_preference_fields_generated.py', server)
write(BASE / 'domain/ReaderSettingsCatalog.generated.kt', kt)

navigation_kt = f'''// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.
package com.ermao.library.shared.modules.reader.domain

enum class ReaderPageTurnDirection {{ Previous, Next }}
enum class ReaderPhysicalHorizontalSide {{ Left, Right }}
enum class ReaderToolbarAction {{ {', '.join(map(toolbar_enum, toolbar_actions))} }}

object ReaderNavigationPolicy {{
    private val textToolbar = {toolbar_list('reflowable')}
    private val pdfToolbar = {toolbar_list('pdf')}
    private val comicToolbar = {toolbar_list('comic')}
    private val guideToolbar = {toolbar_list('comicGuide')}

    fun toolbarActions(morphology: ReaderMorphology, guided: Boolean): List<ReaderToolbarAction> =
        when (morphology) {{
            ReaderMorphology.Reflowable -> textToolbar
            ReaderMorphology.Pdf -> pdfToolbar
            ReaderMorphology.Comic -> if (guided) guideToolbar else comicToolbar
        }}

    const val SCROLL_VIEWPORT_FRACTION: Double = {scroll_policy['viewportFraction']}
    const val SCROLL_BOUNDARY_EPSILON_CSS_PIXELS: Double = {scroll_policy['boundaryEpsilonCssPixels']}
    const val PDF_PAGE_GAP: Int = {pdf_strip['pageGap']}
    const val PDF_WINDOW_MAX_PAGES: Int = {pdf_strip['windowMaxPages']}
    const val PDF_THUMBNAIL_LONG_EDGE: Int = {pdf_strip['thumbnailLongEdge']}
    const val PDF_WARM_INK: Int = {color_int('warm', 'ink')}
    const val PDF_WARM_PAPER: Int = {color_int('warm', 'paper')}
    const val PDF_DARK_INK: Int = {color_int('dark', 'ink')}
    const val PDF_DARK_PAPER: Int = {color_int('dark', 'paper')}
    const val PDF_NEUTRAL_CHROMA: Int = {pdf_paper['neutralChroma']}
    const val PDF_FULL_CHROMA: Int = {pdf_paper['fullChroma']}
    const val PDF_CROP_SAMPLE_LONG_EDGE: Int = {pdf_crop['sampleLongEdge']}
    const val PDF_CROP_WHITE_THRESHOLD: Int = {pdf_crop['whiteThreshold']}
    const val PDF_CROP_MINIMUM_AREA_FRACTION: Double = {pdf_crop['minimumAreaFraction']}
    const val PDF_CROP_MARGIN_FRACTION: Double = {pdf_crop['marginFraction']}
    const val PDF_CROP_PADDING_PIXELS: Int = {pdf_crop['paddingPixels']}
    const val PDF_TEXT_MAX_RECTS: Int = {pdf_text['maxRects']}
    const val PDF_TEXT_MAX_QUOTE_UNITS: Int = {pdf_text['maxQuoteUnits']}
    const val PDF_TEXT_MAX_PAGE_UNITS: Int = {pdf_text['maxPageUnits']}
    const val PDF_TEXT_MAX_HITS: Int = {pdf_text['maxHits']}

    fun physicalHorizontalPageTurn(
        side: ReaderPhysicalHorizontalSide,
        readingProgression: ReaderReadingProgression,
    ): ReaderPageTurnDirection = when (readingProgression) {{
        ReaderReadingProgression.LeftToRight -> if (side == ReaderPhysicalHorizontalSide.Left) ReaderPageTurnDirection.Previous else ReaderPageTurnDirection.Next
        ReaderReadingProgression.RightToLeft -> if (side == ReaderPhysicalHorizontalSide.Left) ReaderPageTurnDirection.Next else ReaderPageTurnDirection.Previous
    }}

    fun adjacentResourceProgression(direction: ReaderPageTurnDirection): Double =
        if (direction == ReaderPageTurnDirection.Previous) 1.0 else 0.0
}}
'''
write(BASE / 'domain/ReaderNavigationPolicy.generated.kt', navigation_kt)

# The exact same document-local stylesheet and paragraph classification run
# inside all three SDKs, with no application bridge exposed to the book.
document_style = (ROOT / 'packages/reader-core/src/reader-text-style.js').read_text(encoding='utf-8')
document_style = document_style.replace('export function ', 'function ')
write(BASE / 'infrastructure/ReaderDocumentStyle.generated.kt',
      '// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.\n'
      'package com.ermao.library.shared.modules.reader.infrastructure\n\n'
      'internal const val READER_DOCUMENT_STYLE = ' + quote(document_style).replace('$', '\\$') + '\n')

# Read-only chapter projection for SDK callbacks that report no HTML ID.
visibility = (ROOT / 'packages/reader-core/src/reader-visible-anchor.js').read_text(encoding='utf-8')
write(BASE / 'infrastructure/ReaderChapterVisibility.generated.kt',
      '// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.\n'
      'package com.ermao.library.shared.modules.reader.infrastructure\n\n'
      'internal const val READER_CHAPTER_VISIBILITY = ' + quote(visibility.replace('export function ', 'function ')).replace('$', '\\$') + '\n')

quote_script = (ROOT / 'packages/reader-core/src/reader-text-quote.js').read_text(encoding='utf-8')
write(BASE / 'infrastructure/ReaderTextQuote.generated.kt',
      '// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.\n'
      'package com.ermao.library.shared.modules.reader.infrastructure\n\n'
      'internal const val READER_TEXT_QUOTE = ' + quote(quote_script.replace('export function ', 'function ')).replace('$', '\\$') + '\n')

comfort_script = (ROOT / 'packages/reader-core/src/reader-comfort-document.js').read_text(encoding='utf-8')
write(BASE / 'infrastructure/ReaderComfortDocument.generated.kt',
      '// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.\n'
      'package com.ermao.library.shared.modules.reader.infrastructure\n\n'
      'internal const val READER_COMFORT_DOCUMENT = ' + quote(comfort_script.replace('export function ', 'function ')).replace('$', '\\$') + '\n')

# Papers appear in the same order as the strips in reader-quote-art-v1.jpg.
cards = json.loads((Path(__file__).parent / 'reader-quote-cards.json').read_text(encoding='utf-8'))
papers = ''.join('        ReaderQuotePaper(' + ', '.join(quote(row[key]) for key in ('id', 'paper', 'ink', 'accent')) + '),\n'
                 for row in cards['papers'])
write(BASE / 'domain/ReaderQuoteCards.generated.kt',
      '// Generated by packages/reader-contracts/generate-reader-settings.py. Do not edit.\n'
      'package com.ermao.library.shared.modules.reader.domain\n\n'
      'data class ReaderQuotePaper(val id: String, val paper: String, val ink: String, val accent: String)\n\n'
      'object ReaderQuoteCards {\n' +
      ''.join(f'    val {key} = {cards[key]}\n' for key in ('width', 'minHeight', 'artHeight', 'inset')) +
      '    val sizes = listOf(' + ', '.join(map(str, cards['sizes'])) + ')\n'
      '    val papers = listOf(\n' + papers + '    )\n}\n')

# iOS uses native localization lookup; these keys are generated, not separately authored.
resource = ROOT / 'apps/mobile/iosApp/ErmaoLibrary/Resources/Localizable.xcstrings'
localization = json.loads(resource.read_text(encoding='utf-8'))
strings = localization['strings']
for key in list(strings):
    if key.startswith('reader.catalog.'): del strings[key]
labels = [('reader.catalog.'+r['id'],r['label']) for r in rows]
labels += [('reader.catalog.section.'+s['id'],s['label']) for s in common_sections if s['label']['zh-CN']]
labels += [('reader.catalog.option.'+name+'.'+o['value'],o['label']) for name,options in groups.items() for o in options]
labels += [('reader.catalog.reason.'+key,availability_reasons[key]) for key in CATALOG['explainUnavailable']]
for key,label in labels:
    strings[key] = {'extractionState':'manual','localizations':{locale:{'stringUnit':{'state':'translated','value':label[source]}} for locale,source in [('en','en-US'),('zh-Hans','zh-CN')]}}
write(resource,json.dumps(localization,ensure_ascii=False,indent=2)+'\n')
