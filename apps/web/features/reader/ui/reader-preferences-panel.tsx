'use client';

import {
  READER_SETTINGS_CATALOG, changeReaderSetting, readerSettingAvailability, readerSettingInPanel, readerSettingValue, selectReaderTheme,
  type ReaderKind, type ReaderSettingId
} from '@shuku/reader-core';
import {
  AlignHorizontalSpaceAround, AlignLeft, ArrowLeftRight, Bold, BookOpen, Check, Clock, Columns2, Crop,
  FileImage, Gauge, Hand, Headphones, Image as ImageIcon, IndentIncrease, List, LayoutPanelTop,
  LetterText, LockKeyhole, Maximize, Mic, Minus, MonitorSmartphone, MoonStar, MousePointerClick, MoveHorizontal, Palette, Plus,
  RectangleHorizontal, RotateCcw, Scan, ScrollText, SlidersHorizontal, Sparkles, SunMoon, TextCursorInput,
  Timer, Type, Volume2, WrapText, ZoomIn, type LucideIcon
} from 'lucide-react';
import { useEffect, useId, useState, type ReactNode } from 'react';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import type { ReaderSettings } from '../reader-shell';
import { preferencesToReaderSettings, readerSettingsToPreferences } from '../v3/presentation';
import type { ReadingComfort } from '../v3/use-reading-comfort';
import { ReaderActionSheet } from './reader-action-sheet';
import { InputBindings, ReaderBrightness, ReaderBrightnessGesture, type ComfortPage } from './reader-comfort';
import { DetailLink, ReaderSegmentedControl, ReaderSettingLabel, ReaderSlider, ReaderToggleRow } from './reader-control-primitives';
import { ReaderPaperSelector, ReaderStyleLibrary, ThemeEditor } from './reader-style-library';

type Setting = typeof READER_SETTINGS_CATALOG.settings[number];
type Sheet = Exclude<Setting['sheet'], ''>;

const sheetIcons: Record<Sheet, LucideIcon> = {
  textAppearance: LetterText, comicAppearance: ImageIcon, pdfAppearance: FileImage,
  turning: Hand, interface: Clock, measure: Scan, operations: BookOpen, layout: LayoutPanelTop, speech: Headphones, optimization: Sparkles, advanced: SlidersHorizontal
};

const settingIcons: Partial<Record<ReaderSettingId, LucideIcon>> = {
  themeMode: SunMoon, fontSize: Type, progressStyle: Gauge, showClock: Clock, keepScreenAwake: MonitorSmartphone,
  showTitle: BookOpen, showChapter: List, imageFilter: MoonStar, lineHeight: AlignHorizontalSpaceAround, fontWeight: Bold,
  letterSpacing: MoveHorizontal, pageMargin: Scan, textPageWidth: MoveHorizontal,
  comicPageWidth: MoveHorizontal, pdfPageWidth: MoveHorizontal, comicZoom: ZoomIn, pdfZoom: ZoomIn,
  pdfPaper: MoonStar, pdfPreserveColors: Palette, pdfLockHorizontal: LockKeyhole, pdfFlow: ScrollText,
  epubAnimation: BookOpen, comicAnimation: BookOpen, swipePageTurn: Hand,
  textFlow: ScrollText, comicFlow: ScrollText, textSpread: Columns2, comicSpread: Columns2, comicDirection: ArrowLeftRight,
  comicFit: Maximize, pdfFit: Maximize, pdfCrop: Crop, pdfRotation: RotateCcw, comicCoverSingle: BookOpen,
  comicPageGap: MoveHorizontal, optimization: Sparkles, deduplicateIndent: IndentIncrease, indentUnindented: IndentIncrease,
  textReadingProgression: ArrowLeftRight, textWritingMode: LetterText,
  paragraphIndent: IndentIncrease, paragraphSpacing: AlignHorizontalSpaceAround,
  textAlign: AlignLeft, headingScale: Type, ruby: TextCursorInput,
  preservePublisherStyles: BookOpen, wordSpacing: MoveHorizontal, hyphens: WrapText, ligatures: LetterText,
  marginTop: RectangleHorizontal, marginBottom: RectangleHorizontal, marginLeft: RectangleHorizontal,
  marginRight: RectangleHorizontal, columnGap: Columns2, optimalLineLength: MoveHorizontal, comicQuality: ImageIcon,
  volumeKeyPageTurn: Volume2
};

function CompactSettingOptions<T extends string>({ icon, label, value, options, onChange, dark, disabled, description }: {
  icon: LucideIcon; label: string; value: T;
  options: ReadonlyArray<{ value: T; label: string; ariaLabel?: string }>;
  onChange: (value: T) => void; dark: boolean; disabled: boolean; description?: string;
}) {
  const descriptionId = useId();
  return <div className="reader-setting-row reader-setting-options">
    <ReaderSettingLabel icon={icon}>{label}</ReaderSettingLabel>
    <ReaderSegmentedControl ariaLabel={label} ariaDescribedBy={description ? descriptionId : undefined}
      value={value} options={options} onChange={onChange} dark={dark} disabled={disabled}/>
    {description && <p id={descriptionId} className="w-full pb-1 text-xs opacity-75">{description}</p>}
  </div>;
}

function CompactStepper({ icon, label, value, onMinus, onPlus, disabled, description }: {
  icon: LucideIcon; label: string; value: string; onMinus: () => void; onPlus: () => void;
  disabled?: boolean; description?: string;
}) {
  const { t } = useI18n();
  const button = 'grid size-11 shrink-0 place-items-center rounded-full hover:bg-current/5 active:bg-current/10';
  return <div className={cn('reader-setting-row', disabled && 'opacity-50')}>
    <ReaderSettingLabel icon={icon} className="flex-1">{label}
      {description && <span className="mt-0.5 block text-xs opacity-75">{description}</span>}
    </ReaderSettingLabel>
    <div className="-mr-2 flex items-center">
      <button type="button" disabled={disabled} onClick={onMinus} className={button} aria-label={t('{value0}减少', { value0: label })}>
        <Minus size={15}/>
      </button>
      <span className="reader-setting-value min-w-11 text-center">{value}</span>
      <button type="button" disabled={disabled} onClick={onPlus} className={button} aria-label={t('{value0}增加', { value0: label })}>
        <Plus size={15}/>
      </button>
    </div>
  </div>;
}

function ReaderChoiceLink({ icon, title, parent, backLabel, options, disabled, description, numeric, plain, kind = 'preferences' }: {
  icon: LucideIcon; title: string; parent: string; backLabel?: string; disabled?: boolean; kind?: 'preferences' | 'voice';
  description?: string; plain?: boolean;
  numeric?: { min: number; max: number; step: number; value: number; display: string; change: (value: string) => void };
  options: ReadonlyArray<{ label: string; amount?: string; active: boolean; disabled?: boolean; choose: () => void }>;
}) {
  const { locale, t } = useI18n();
  const [open, setOpen] = useState(false);
  const selected = options.find((option) => option.active);
  const check = <Check aria-hidden className="shuku-reader-accent-text size-[var(--visual-component-reader-controls-setting-check-size)] shrink-0"/>;
  return <>
    <DetailLink icon={icon} title={title} summary={numeric?.display ?? selected?.label} description={description}
      disabled={disabled} open={() => setOpen(true)}/>
    {open && <ReaderActionSheet kind={kind} title={title} parent={parent} backLabel={backLabel} iconOnlyBack={plain} close={() => setOpen(false)}>
      <div className="min-h-0 overflow-auto overscroll-contain p-4" data-pwa-scroll="true">
        <div className="reader-setting-group" role="group" aria-label={title}>
          {options.map((option, index) => <button type="button" key={index}
            aria-pressed={option.active} disabled={option.disabled} data-reader-focus={option.active && !option.disabled || undefined}
            className={cn('reader-setting-row hover:bg-current/5 disabled:opacity-50', plain && option.active && 'shuku-reader-accent-text')}
            onClick={() => { option.choose(); setOpen(false); }}>
            {plain ? <span data-i18n-skip>{option.label}</span>
              : <ReaderSettingLabel icon={icon} className="flex-1"><span data-i18n-skip>{option.label}</span></ReaderSettingLabel>}
            {option.active && check}
            {option.amount && <span className={cn('reader-setting-value ml-auto', !option.active && 'opacity-65')}>{option.amount}</span>}
          </button>)}
          {numeric && <div className="reader-setting-row flex-col !items-stretch !gap-0">
            <div className={cn('flex min-h-10 items-center gap-2', !selected && 'shuku-reader-accent-text')}>
              {t('自定义')}{!selected && check}
              <span className={cn('reader-setting-value ml-auto', selected && 'opacity-65')}>{numeric.display}</span>
            </div>
            <div className="reader-setting-value flex items-center gap-3">
              <span className="opacity-65">{numeric.min.toLocaleString(locale)}</span>
              <ReaderSlider aria-label={title} aria-valuetext={numeric.display} data-reader-focus={!selected || undefined}
                min={numeric.min} max={numeric.max} step={numeric.step} value={numeric.value} disabled={disabled}
                onChange={(event) => numeric.change(event.currentTarget.value)} className="h-11 min-w-0 flex-1"/>
              <span className="opacity-65">{numeric.max.toLocaleString(locale)}</span>
            </div>
          </div>}
        </div>
      </div>
    </ReaderActionSheet>}
  </>;
}

function ReaderVoiceSelect({ value, change, localOnly }: {
  localOnly: boolean;
  value: ReaderSettings['speech']['voice'];
  change: (voice: ReaderSettings['speech']['voice']) => void;
}) {
  const { t } = useI18n();
  const [voices, setVoices] = useState<SpeechSynthesisVoice[]>([]);
  useEffect(() => {
    const engine = window.speechSynthesis;
    if (!engine) return;
    const refresh = () => setVoices(engine.getVoices().filter(voice => !localOnly || voice.localService));
    refresh();
    engine.addEventListener('voiceschanged', refresh);
    return () => engine.removeEventListener('voiceschanged', refresh);
  }, [localOnly]);
  const selected = voices.findIndex((voice) => voice.voiceURI === value?.id && voice.lang === value.language);
  const options = [
    { label: t('默认音色'), voice: null, active: !value, unavailable: false },
    ...(value && selected < 0 ? [{ label: value.id + ' · ' + t('不可用'), voice: value, active: true, unavailable: true }] : []),
    ...voices.map((voice, index) => ({
      label: voice.name + ' · ' + voice.lang + (voice.localService ? '' : ' · ' + t('需联网')),
      voice: { id: voice.voiceURI, language: voice.lang }, active: index === selected, unavailable: false
    }))
  ];
  return <ReaderChoiceLink icon={Mic} title={t('音色')} parent={t('听书')} kind="voice"
    options={options.map(({ label, voice, active, unavailable }) => ({
      label, active, disabled: unavailable, choose: () => change(voice)
    }))}/>;
}

export function ReaderPreferencesPanel({ layoutAction, comicTools, comfort, open, userId, speechAvailable, startPdfSpeech, panel, settings, readerType, dark, updateSettings, onResetSettings, keepControlsOpen, pageWidthMaximum, mobilePageWidth, wakeLockSupported, canZoom, supportedControls: adapterSupportedControls }: {
  userId: string;
  comicTools?: import('./comic-page-tools').ComicTools;
  layoutAction?: { busy: boolean; message: string; switchLayout: () => Promise<void> };
  comfort: ReadingComfort; open: (page: ComfortPage) => void;
  startPdfSpeech?: () => void;
  speechAvailable: boolean; panel: 'appearance' | 'settings'; settings: ReaderSettings; readerType: ReaderKind; dark: boolean;
  updateSettings: (value: Partial<ReaderSettings>) => void;
  onResetSettings?: () => void | Promise<void>; keepControlsOpen: () => void;
  pageWidthMaximum: number; mobilePageWidth: boolean; wakeLockSupported: boolean; canZoom: boolean; supportedControls?: readonly string[];
}) {
  const { t, locale } = useI18n();
  const [sheet, setSheet] = useState<Sheet>();
  const [bindings, setBindings] = useState(false);
  const text = readerType === 'reflowable' && adapterSupportedControls?.includes('WritingMode') !== false;
  const preferences = readerSettingsToPreferences(settings);
  const parent = panel === 'settings' ? t('设置') : t('外观');
  const backLabel = panel === 'settings' ? t('返回阅读设置') : undefined;
  const supportedControls = new Set<string>(adapterSupportedControls ?? READER_SETTINGS_CATALOG.settings.flatMap((candidate) => candidate.control ? [candidate.control] : []));
  supportedControls.delete('VolumeKeys');

  const sections = READER_SETTINGS_CATALOG.sections
    .filter((section) => section.panel === panel && (section.id !== 'speech' || speechAvailable))
    .map((section) => ({
      ...section,
      entries: READER_SETTINGS_CATALOG.settings.filter((setting) =>
        setting.section === section.id && setting.formats.some((format) => format === readerType)
        && (text || !READER_SETTINGS_CATALOG.availabilityRules.textLayout.some((rule) => rule === setting.id))
        && readerSettingInPanel(preferences, setting.id)
        && (setting.id !== 'imageFilter' || dark))
    }))
    .filter(({ entries }) => entries.length);

  function title(id: Sheet) {
    return id === 'advanced' ? t('高级设置') : sections.find((section) => section.id === id)?.label[locale] ?? parent;
  }

  function optionName(entry: Setting) {
    const value = readerSettingValue(preferences, entry.id);
    return entry.options && READER_SETTINGS_CATALOG.optionGroups[entry.options].find((item) => item.value === value)?.label[locale];
  }

  const speed = settings.speech.speed;
  const speedLabel = speed.toLocaleString(locale, { minimumFractionDigits: 1 }) + '×';
  function summary(id: Sheet, entries: Setting[]) {
    if (id === 'advanced') return;
    if (id === 'speech') return speedLabel;
    if (id === 'turning' || id === 'operations') return;
    if (id === 'interface') {
      const visible = entries.filter((entry) => entry.id === 'progressStyle'
        ? settings.progressStyle !== 'hidden' : readerSettingValue(preferences, entry.id) === 'true');
      return visible.map((entry) => entry.label[locale]).join(' · ') || t('隐藏');
    }
    if (id === 'optimization') return settings.smartOptimization ? t('已启用') : t('已停用');
    if (id === 'textAppearance') {
      const line = entries.find((entry) => entry.id === 'lineHeight');
      if (line) return line.label[locale] + ' · ' + settings.lineHeight.toLocaleString(locale) + line.unit;
    }
    if (id === 'comicAppearance' || id === 'pdfAppearance') {
      return (id === 'comicAppearance' ? settings.comicZoom : settings.pdfZoom).toLocaleString(locale, { style: 'percent' });
    }
    const first = entries.find((entry) => entry.sheet === id && entry.options);
    if (!first) return;
    return optionName(first) || undefined;
  }

  function update(id: ReaderSettingId, value: string) {
    if (id === 'theme') {
      const next = changeReaderSetting(preferences, id, value);
      updateSettings({ theme: next.appearance.theme, themeMode: 'manual',
        personal: text ? selectReaderTheme(settings.personal, next.appearance.theme) : settings.personal });
    } else if (id === 'themeMode') {
      updateSettings({ themeMode: value === 'system' ? 'system' : 'manual', theme: value === 'system' ? settings.theme : settings.manualTheme });
    } else {
      const next = preferencesToReaderSettings(changeReaderSetting(preferences, id, value));
      if (id === 'fontFamily') next.personal = { ...next.personal, chineseFont: '' };
      updateSettings(next);
    }
  }
  function control(setting: Setting) {
    const id = setting.id;
    const label = setting.label[locale];
    const icon = settingIcons[id] ?? SlidersHorizontal;
    const saved = readerSettingValue(preferences, id);
    const state = readerSettingAvailability(id, {
      morphology: readerType, ready: true, supportedControls, wideViewport: !mobilePageWidth, wakeLockSupported, canZoom, preferences
    });
    const fixedSwipe = state.reason === 'fixedTextSwipe';
    const disabled = state.availability !== 'available';
    const actionableReasons: readonly string[] = READER_SETTINGS_CATALOG.explainUnavailable;
    const description = state.reason && actionableReasons.includes(state.reason)
      ? READER_SETTINGS_CATALOG.availabilityReasons[state.reason][locale]
      : undefined;
    if (!fixedSwipe && (state.availability === 'notApplicable' || state.availability === 'notImplemented')) return null;
    if (id === 'comicDoubleTap') return comicTools ? <CompactSettingOptions key={id} icon={Hand} label={label}
      options={READER_SETTINGS_CATALOG.optionGroups[setting.options].map(option => ({ value: option.value, label: option.label[locale] }))}
      value={comicTools.doubleTap} onChange={comicTools.setDoubleTap} dark={dark} disabled={disabled}/> : null;
    if (id === 'autoRead') return !comicTools?.guide && comfort.input ? autoLink(label) : null;
    if (id === 'inputBindings') return comfort.input
      ? <DetailLink key={id} icon={MousePointerClick} title={label} open={() => setBindings(true)}/> : null;
    if (id === 'brightness') return comfort.input ? <ReaderBrightness key={id} comfort={comfort} label={label}/> : null;
    if (id === 'fontFamily') return <ReaderStyleLibrary key={id} userId={userId} settings={settings}
      title={label} change={updateSettings} disabled={disabled} description={description}/>;
    if (id === 'speechVoice') return <ReaderVoiceSelect key={id} localOnly={readerType === 'pdf'} value={settings.speech.voice}
      change={(voice) => updateSettings({ speech: { ...settings.speech, voice } })}/>;
    if (id === 'speechSpeed') {
      const step = (delta: number) => update(id, String(Math.min(10, Math.max(0.1, Math.round((speed + delta) * 10) / 10))));
      return <CompactStepper key={id} icon={Gauge} label={label} value={speedLabel} onMinus={() => step(-0.1)} onPlus={() => step(0.1)}/>;
    }
    if (id === 'theme') return <ThemeEditor key={id} userId={userId} settings={settings} change={updateSettings}
      customizable={text} chooseDefault={(value) => update(id, value)}/>;
    if (id === 'customThemes') return text ? <ReaderPaperSelector key={id} userId={userId} settings={settings} change={updateSettings}/> : null;
    if (id === 'reset') return onResetSettings ? <button key={id} type="button" onClick={() => { void onResetSettings(); keepControlsOpen(); }}
      className="reader-setting-row hover:bg-current/5 active:bg-current/10" aria-label={label}>
      <ReaderSettingLabel icon={RotateCcw}>{label}</ReaderSettingLabel>
    </button> : null;
    if (setting.kind === 'toggle') {
      const checked = fixedSwipe || saved === 'true' || saved === 'system';
      return <ReaderToggleRow key={id} icon={icon} label={label} description={description} checked={checked} disabled={disabled}
        onChange={(value) => update(id, id === 'themeMode' ? value ? 'system' : 'manual' : String(value))}/>;
    }
    if (setting.options && setting.limits) {
      const [min, max, step] = setting.limits;
      const value = Number(saved);
      const format = (amount: number) => amount.toLocaleString(locale) + (setting.unit === '×' ? '×' : ' ' + setting.unit);
      return <ReaderChoiceLink key={id} plain icon={icon} title={label} description={description} disabled={disabled}
        parent={sheet ? title(sheet) : parent} backLabel={sheet ? undefined : backLabel}
        numeric={{ min, max, step, value, display: format(value), change: (next) => update(id, next) }}
        options={READER_SETTINGS_CATALOG.optionGroups[setting.options].map((option) => ({
          label: option.label[locale], amount: format(Number(option.value)), active: Number(option.value) === value,
          choose: () => update(id, option.value)
        }))}/>;
    }
    if (setting.kind === 'number' && setting.limits) {
      const [minimum, maximum, step] = setting.limits;
      const number = Number(saved);
      if (id === 'textPageWidth' || id === 'comicPageWidth' || id === 'pdfPageWidth') {
        const value = Math.min(number, pageWidthMaximum);
        return <div key={id} className={cn('reader-setting-row reader-setting-options', disabled && 'opacity-55')}>
          <ReaderSettingLabel icon={icon}>{label}</ReaderSettingLabel>
          <div className="flex min-w-0 flex-1 items-center gap-2">
            <ReaderSlider aria-label={label} min={minimum} max={pageWidthMaximum} step={10} value={value}
              disabled={disabled} onChange={(event) => update(id, event.target.value)} className="h-11 min-w-0 flex-1"/>
            <span className="reader-setting-value">{value}px</span>
          </div>
          {description && <p className="w-full pb-1 text-xs opacity-75">{description}</p>}
        </div>;
      }
      const zoom = id === 'comicZoom' || id === 'pdfZoom';
      const automatic = (id === 'columnGap' || id === 'optimalLineLength' || id === 'headingScale') && !number;
      const suffix = 'unit' in setting ? setting.unit : '';
      const formatted = automatic ? t('自动') : zoom ? number.toLocaleString(locale, { style: 'percent' }) : number.toLocaleString(locale) + suffix;
      const next = automatic ? (id === 'columnGap' ? 24 : id === 'optimalLineLength' ? 32 : 1.2) : number + step;
      return <CompactStepper key={id} icon={icon} label={label} value={formatted} disabled={disabled} description={description}
        onMinus={() => update(id, String(Math.max(minimum, Number((number - step).toFixed(2)))))}
        onPlus={() => update(id, String(Math.min(maximum ?? Infinity, Number(next.toFixed(2)))))}/>;
    }
    if (!setting.options) return null;
    const options = READER_SETTINGS_CATALOG.optionGroups[setting.options];
    const contextualLabel = ['epubAnimation', 'comicAnimation', 'pdfCrop', 'pdfFit'].includes(id);
    if (id === 'progressStyle' || id === 'imageFilter' || id === 'fontWeight') return <ReaderChoiceLink key={id} icon={icon}
      plain={id === 'fontWeight'} description={description}
      title={label} parent={sheet ? title(sheet) : parent} backLabel={sheet ? undefined : backLabel} disabled={disabled} options={options.map((option) => ({
        label: option.label[locale], active: option.value === saved, choose: () => update(id, option.value)
      }))}/>;
    return <CompactSettingOptions key={id} icon={icon} label={label} value={saved} disabled={disabled} description={description}
      options={options.map((option) => ({
        value: option.value, label: option.label[locale],
        ariaLabel: contextualLabel ? label + ' ' + option.label[locale] : undefined
      }))}
      onChange={(value) => update(id, value)} dark={dark}/>;
  }

  function autoLink(label: string) {
    return <DetailLink key="autoRead" icon={Timer} title={label} summary={comfort.continuous ? t('匀速滚屏') : comfort.vertical ? t('定时前进一屏') : t('定时翻页')} open={() => open('auto')}/>;
  }

  // A sheet occupies the first visible entry's slot, even when it spans multiple catalog sections.
  const groups = new Map<string, ReactNode[]>();
  const linked = new Set<Sheet>();
  function append(group: string, node: ReactNode) {
    if (!node) return;
    const rows = groups.get(group) ?? [];
    rows.push(node);
    groups.set(group, rows);
  }
  for (const section of sections) {
    if (section.id === 'reset') {
      append('reset', <DetailLink key="devices" icon={MonitorSmartphone} title={t('同步阅读设置')} open={() => open('devices')}/>);
    }
    for (const entry of section.entries) {
      const target = entry.sheet;
      if (!target) {
        append(section.id, control(entry));
      } else if (!linked.has(target)) {
        linked.add(target);
        append(section.id === 'interface' || section.id === 'turning' || section.id === 'layout' ? 'navigation' : 'details', <DetailLink key={target} title={title(target)}
          icon={sheetIcons[target]} summary={summary(target, section.entries)} open={() => setSheet(target)}/>);
      }
    }
  }
  if (panel === 'appearance' && comfort.input) {
    append('details', <ReaderBrightnessGesture key="edgeLight" settings={settings} update={updateSettings}/>);
  }

  return <>
    <div data-reader-settings={readerType} data-pwa-scroll="true" className="mt-2 min-h-0 flex-1 space-y-3 overflow-auto overscroll-contain">
      {panel === 'settings' && layoutAction ? <div className="reader-setting-group">
        <button type="button" disabled={layoutAction.busy} onClick={() => void layoutAction.switchLayout()}
          className="reader-setting-row disabled:opacity-70">
          <BookOpen className="reader-list-icon" />
          {layoutAction.busy ? t('正在检查书中图片…') : readerType === 'comic' ? t('切换到电子书布局') : t('切换到漫画布局')}
        </button>
        {layoutAction.message ? <p role="status" className="px-4 pb-3 text-sm">{layoutAction.message}</p> : null}
      </div> : null}
      {panel === 'settings' && readerType === 'comic' && (
        <p className="px-3 text-xs opacity-75">{t('双击操作适用于本机所有漫画。关闭后轻点立即响应，仍可双指缩放。组页和适配按本书的横竖屏分别保存。')}</p>
      )}
      {Array.from(groups, ([id, rows]) => <div key={id} className="reader-setting-group">{rows}</div>)}
    </div>
    {sheet && <ReaderActionSheet kind="preferences" title={title(sheet)} parent={parent} backLabel={backLabel} close={() => setSheet(undefined)}>
      <div className="min-h-0 space-y-4 overflow-auto overscroll-contain p-4" data-pwa-scroll="true">
        {sheet === 'speech' && startPdfSpeech && <div className="reader-setting-group">
          <button type="button" className="reader-setting-row" onClick={startPdfSpeech}>
            <Headphones className="reader-list-icon"/>{t('开始朗读')}
          </button>
        </div>}
        {sections.map((section) => {
          const controls = section.entries.filter((entry) => entry.sheet === sheet).map(control).filter(Boolean);
          if (!controls.length) return null;
          return <section key={section.id}>
            {section.advanced && <h3 className="mb-1.5 px-2 text-sm font-medium opacity-75">{section.label[locale]}</h3>}
            <div className="reader-setting-group">{controls}</div>
          </section>;
        })}
      </div>
    </ReaderActionSheet>}
    {bindings && <InputBindings format={readerType} scrolling={comfort.continuous} dark={dark} parent={sheet && title(sheet)} settings={settings} update={updateSettings} close={() => setBindings(false)}/>}
  </>;
}
