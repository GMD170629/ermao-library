'use client';

import { READER_SETTINGS_CATALOG, type ReaderInputAction } from '@shuku/reader-core';
import { ArrowLeft, ArrowRight, Bookmark, List, Menu, Palette, Search, Settings, StickyNote, Timer, X, PanelTop, BookText, Grid3X3, Mouse, Gauge, Keyboard, Pause, Play, Square, RotateCcw, SlidersHorizontal, Sun, Minus, Plus, BookOpen, ArrowDownToLine } from 'lucide-react';
import { useEffect, useState } from 'react';
import { useI18n } from '@/i18n/provider';
import { ReaderActionSheet } from './reader-action-sheet';
import { cn } from '../../../components/ui/cn';
import type { ReaderSettings } from '../reader-shell';
import { readerKeyName, readerZonePreset } from '../v3/comfort-input';
import type { ReadingComfort } from '../v3/use-reading-comfort';
import { DetailLink, ReaderSegmentedControl, ReaderSettingLabel, ReaderSlider, ReaderToggleRow } from './reader-control-primitives';

const catalog = READER_SETTINGS_CATALOG.optionGroups;
const scrollSpeeds = {
  comic: READER_SETTINGS_CATALOG.settings.find((entry) => entry.id === 'comicScrollSpeed')!.limits!,
  pdf: READER_SETTINGS_CATALOG.settings.find((entry) => entry.id === 'pdfScrollSpeed')!.limits!,
  reflowable: [1, 150]
};
const hint = 'px-1 text-xs leading-5 opacity-75';

export type ComfortPage = 'devices' | 'auto';

type SettingsProps = { settings: ReaderSettings; update: (value: Partial<ReaderSettings>) => void };

export function ReaderBrightness({ comfort, label }: { comfort: ReadingComfort; label: string }) {
  const { t } = useI18n();
  return <div className="reader-setting-row">
    <label htmlFor="reader-paper-light" className="min-w-0 flex-1">
      <ReaderSettingLabel icon={Sun}>{label}</ReaderSettingLabel>
    </label>
    <div className="-mr-3 flex w-[58%] items-center gap-1">
      <ReaderSlider id="reader-paper-light" min={10} max={100} value={Math.round(comfort.brightness * 100)}
        className="h-11 min-w-0 flex-1" onChange={(e) => comfort.setBrightness(e.currentTarget.valueAsNumber / 100)}/>
      <button type="button" onClick={() => comfort.setBrightness(1)} aria-label={t('还原页面亮度')}
        className="flex size-11 items-center justify-center rounded-full hover:bg-current/5"><RotateCcw size={15}/></button>
    </div>
  </div>;
}

export function ReaderBrightnessGesture({ settings, update }: SettingsProps) {
  const { t } = useI18n();
  return <ReaderToggleRow icon={ArrowDownToLine} label={t('沿左边缘滑动调亮度')} description={t('仅调整阅读页面，离开后还原。')}
    checked={settings.comfort.edgeLight} onChange={(edgeLight) => update({ comfort: { ...settings.comfort, edgeLight } })}/>;
}

export function ReaderStatusItems({ settings, update, title }: SettingsProps & { title: string }) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  const summary = [settings.comfort.showTitle && t('书名'), settings.comfort.showChapter && t('章节')].filter(Boolean).join(' · ');
  return <>
    <DetailLink title={title} icon={PanelTop} summary={summary || t('隐藏')} open={() => setOpen(true)}/>
    {open && <ReaderActionSheet kind="preferences" title={title} parent={t('设置')} backLabel={t('返回阅读设置')} close={() => setOpen(false)}>
      <div data-pwa-scroll="true" className="min-h-0 overflow-auto overscroll-contain p-4">
        <div className="reader-setting-group">
          <ReaderToggleRow icon={BookText} label={t('显示书名')} checked={settings.comfort.showTitle}
            onChange={(showTitle) => update({ comfort: { ...settings.comfort, showTitle } })}/>
          <ReaderToggleRow icon={List} label={t('显示章节')} checked={settings.comfort.showChapter}
            onChange={(showChapter) => update({ comfort: { ...settings.comfort, showChapter } })}/>
        </div>
      </div>
    </ReaderActionSheet>}
  </>;
}

const bindingTile = 'reader-binding-action reader-setting-value flex min-h-11 items-center justify-center gap-1.5 rounded-[.625rem] bg-current/5 px-1 py-1 text-balance leading-tight hover:bg-current/10 max-[400px]:flex-col max-[400px]:gap-0.5 [&>svg]:size-4 [&>svg]:shrink-0';

export function InputBindings({ settings, update, close, parent, dark, format }: SettingsProps & { format: ReadingComfort['format']; close: () => void; parent?: string; dark: boolean }) {
  const { t, locale } = useI18n();
  const [tab, setTab] = useState<'zones' | 'keyboard' | 'mouse'>('zones');
  const [zone, selectZone] = useState(4);
  const [capture, setCapture] = useState(false);
  const [shortcut, selectShortcut] = useState('');
  const mouse = catalog.READER_MOUSE_INPUTS;
  const [mouseKey, selectMouse] = useState<string>(mouse[0].value);
  const { zones, keys } = settings.comfort;
  const direction = format === 'comic' ? settings.comicDirection : format === 'pdf' ? 'ltr' : settings.readingProgression;
  const grid = zones.length ? zones : readerZonePreset(direction, settings.tapZones);
  const tap = tab === 'zones';
  const keyboard = tab === 'keyboard';
  const key = keyboard ? shortcut : mouseKey;
  const selected = tap ? grid[zone] : keys[key];
  const rtl = direction === 'rtl';
  const icons = {
    previous: rtl ? ArrowRight : ArrowLeft, next: rtl ? ArrowLeft : ArrowRight, menu: Menu, contents: List,
    search: Search, bookmark: Bookmark, notes: StickyNote, appearance: Palette, settings: Settings, auto: Timer, none: Minus
  };
  const options = catalog.READER_INPUT_ACTIONS;
  const actionLabel = (value: string) => t(options.find((item) => item.value === value)!.label['zh-CN']);
  const keyboardKeys = Object.keys(keys).filter((name) => !mouse.some((item) => item.value === name));
  const inputs = keyboard ? [...new Set([...keyboardKeys, shortcut])].filter(Boolean).sort()
    .map((name) => ({ name, title: name.toLocaleUpperCase(locale) }))
    : mouse.map((item) => ({ name: item.value, title: t(item.label['zh-CN']) }));
  const save = (value: Partial<typeof settings.comfort>) => update({ comfort: { ...settings.comfort, ...value } });
  function choose(value: ReaderInputAction | '') {
    if (tap) {
      if (value) save({ zones: grid.map((item, i) => i === zone ? value : item) });
      return;
    }
    const next = { ...keys };
    if (value) next[key] = value;
    else {
      delete next[key];
      if (keyboard) selectShortcut('');
    }
    if (keys[key] !== value && (value || keys[key])) save({ keys: next });
  }
  return <ReaderActionSheet kind="bindings" title={t('自定义操作')} parent={parent ?? t('设置')} backLabel={parent ? undefined : t('返回阅读设置')} close={close}>
    <div data-pwa-scroll="true" className="min-h-0 space-y-3 overflow-y-auto overscroll-contain p-4 text-sm sm:p-5" data-reader-bindings={tab}>
      <ReaderSegmentedControl<typeof tab> ariaLabel={t('自定义操作')} value={tab} dark={dark}
        options={[
          { value: 'zones', icon: Grid3X3, label: t('点击区域') },
          { value: 'keyboard', icon: Keyboard, label: t('键盘') },
          { value: 'mouse', icon: Mouse, label: t('鼠标') }
        ]} onChange={(next) => { setCapture(false); setTab(next); }}/>
      {tap ? <div className="shuku-reader-control-border grid grid-cols-3 gap-px overflow-hidden rounded-2xl border bg-[var(--shuku-reader-control-border)]">
        {grid.map((action, n) => {
          const Icon = icons[action];
          const name = t('第 {row} 行，第 {col} 列', { row: Math.floor(n / 3) + 1, col: n % 3 + 1 });
          return <button type="button" key={n} aria-label={name + ' · ' + actionLabel(action)}
            className="reader-binding-zone reader-setting-value flex min-h-16 flex-col items-center justify-center gap-1 px-1 py-1.5 text-balance leading-tight"
            aria-pressed={zone === n} onClick={() => selectZone(n)}>
            <Icon className="reader-list-icon" aria-hidden/>{actionLabel(action)}
          </button>;
        })}
      </div> : <div className="space-y-1.5">
        {keyboard && <button type="button" className="reader-list-action w-full"
          onClick={(event) => { event.currentTarget.focus(); setCapture(!capture); }}
          onBlur={() => setCapture(false)} onKeyDown={(event) => {
            if (!capture || event.key === 'Tab') return;
            event.preventDefault();
            event.stopPropagation();
            if (event.key === 'Escape') { setCapture(false); return; }
            const name = readerKeyName(event.nativeEvent);
            if (name) { selectShortcut(name); setCapture(false); }
          }}>{capture ? <><X size={18}/>{t('取消')}</> : <><Plus size={18}/>{t('添加快捷键')}</>}</button>}
        {capture || !inputs.length ? <p role="status" className="flex flex-col items-center gap-3 px-3 py-10 text-center text-sm opacity-75">
          <Keyboard size={28} className={capture ? 'shuku-reader-accent-text' : undefined} aria-hidden/>
          {capture ? t('请按下快捷键') : t('添加快捷键后，按下要使用的按键或组合键。')}
        </p> : <div className="reader-setting-group">{inputs.map(({ name, title }) => (
          <button type="button" key={name} aria-pressed={key === name}
            className={cn('reader-setting-row', key === name ? 'shuku-reader-accent-selected' : 'hover:bg-current/5')}
            onClick={() => keyboard ? selectShortcut(name) : selectMouse(name)}>
            <ReaderSettingLabel icon={keyboard ? Keyboard : Mouse} className="flex-1">{title}</ReaderSettingLabel>
            <span className="reader-setting-value opacity-75">{keys[name] ? actionLabel(keys[name]) : keyboard ? t('待设置') : t('默认操作')}</span>
          </button>
        ))}</div>}
      </div>}
      {!capture && (tap || key) && <section>
        <div className="flex min-h-11 items-center justify-between">
          <h3 className="reader-list-title font-medium">{t('选择操作')}</h3>
          {tap && <button className="reader-list-action"
            type="button" disabled={!zones.length} onClick={() => save({ zones: [] })}>
            <RotateCcw size={16}/>{t('恢复预设')}
          </button>}
        </div>
        <div className={cn('grid gap-1.5', tap ? 'grid-cols-6 [&>button]:col-span-2 [&>button:nth-last-child(-n+2)]:col-span-3' : 'grid-cols-3')} data-reader-actions="true">
          {options.filter(({ value }) => format !== 'comic' || value !== 'search').map(({ value, label }) => {
            const Icon = icons[value];
            return <button type="button" key={value} aria-pressed={value === selected}
              className={bindingTile} onClick={() => choose(value)}>
              <Icon aria-hidden/>{t(label['zh-CN'])}
            </button>;
          })}
          {!tap && <button type="button" className={bindingTile}
            aria-pressed={keyboard ? undefined : !selected} onClick={() => choose('')}>
            {keyboard ? <X aria-hidden/> : <RotateCcw aria-hidden/>}
            {keyboard ? selected ? t('移除快捷键') : t('取消') : t('默认操作')}
          </button>}
        </div>
      </section>}
    </div>
  </ReaderActionSheet>;
}

export function AutoReadPanel({ comfort, onStart, dark }: {
  comfort: ReadingComfort;
  dark: boolean;
  onStart: (scrolling: boolean, seconds: number, speed: number) => void;
}) {
  const { t, locale } = useI18n();
  const [scrolling, setScrolling] = useState(comfort.continuous);
  const [seconds, setSeconds] = useState(comfort.seconds);
  const [speed, setSpeed] = useState(comfort.speed);
  const [minSpeed, maxSpeed] = scrollSpeeds[comfort.format];
  const value = scrolling ? speed : seconds;
  const setValue = scrolling ? setSpeed : setSeconds;
  const stepper = 'flex size-11 shrink-0 items-center justify-center rounded-full hover:bg-current/5 disabled:opacity-35';
  const title = scrolling ? t('滚屏速度') : t('翻页间隔');
  const active = comfort.auto !== 'off';
  return <div className="space-y-4">
    <ReaderSegmentedControl ariaLabel={t('自动阅读')} value={scrolling ? 'scroll' : 'page'} dark={dark}
      options={[
        { value: 'page', icon: BookOpen, label: t('定时翻页') },
        { value: 'scroll', icon: ArrowDownToLine, label: t('匀速滚屏') }
      ]} onChange={(mode) => setScrolling(mode === 'scroll')}/>
    <div className="reader-setting-group">
      <div className="reader-setting-row">
        <ReaderSettingLabel className="flex-1" icon={scrolling ? Gauge : Timer}>{title}</ReaderSettingLabel>
        <div className="-mr-3 flex items-center">
          <button type="button" className={stepper} aria-label={t('减少')} disabled={value <= (scrolling ? minSpeed : 1)}
            onClick={() => setValue(value - 1)}><Minus size={15}/></button>
          <output className="reader-setting-value flex items-baseline gap-1" aria-label={title}>
            <span className="reader-list-title font-medium">{value.toLocaleString(locale)}</span>
            <span className="opacity-75">{scrolling ? t('像素 / 秒') : t('秒 / 页')}</span>
          </output>
          <button type="button" className={stepper} aria-label={t('增加')} disabled={value >= (scrolling ? maxSpeed : 120)}
            onClick={() => setValue(value + 1)}><Plus size={15}/></button>
        </div>
      </div>
      <div className="reader-setting-row">
        {scrolling ? <div className="reader-setting-value flex min-h-11 w-full items-center gap-3">
          <span>{t('慢')}</span>
          <ReaderSlider min={minSpeed} max={maxSpeed} step={1} value={speed} className="h-11 min-w-0 flex-1" aria-label={title}
            onChange={(event) => setSpeed(event.currentTarget.valueAsNumber)}/>
          <span>{t('快')}</span>
        </div> : <ReaderSegmentedControl ariaLabel={title} className="flex-1" value={String(seconds)} dark={dark}
          options={[5, 10, 15, 20, 30].map((time) => ({
            value: String(time), label: t('{value} 秒', { value: time.toLocaleString(locale) })
          }))} onChange={(time) => setSeconds(Number(time))}/>}
      </div>
    </div>
    <div className="space-y-2">
      <button type="button" disabled={comfort.speaking}
        className="reader-list-title shuku-reader-accent-solid flex min-h-11 w-full items-center justify-center gap-2 rounded-xl font-medium disabled:opacity-50"
        onClick={() => onStart(scrolling, seconds, speed)}>
        <Play size={16} aria-hidden/>{active ? t('继续阅读') : scrolling ? t('开始滚屏') : t('开始翻页')}
      </button>
      <p className={cn(hint, 'text-center')}>{comfort.speaking ? t('请先暂停朗读，再开始自动阅读。')
        : active ? t('已暂停，继续时按新速度阅读') : t('轻触正文即可暂停')}</p>
    </div>
  </div>;
}

export function AutoReadBar({ comfort, adjust }: { comfort: ReadingComfort; adjust: () => void }) {
  const { t } = useI18n();
  const { running, continuous, remainingMs, seconds } = comfort;
  const [remaining, setRemaining] = useState(remainingMs);
  useEffect(() => {
    if (continuous || !running) return;
    const timer = window.setInterval(() => setRemaining(remainingMs()), 100);
    return () => window.clearInterval(timer);
  }, [running, continuous, remainingMs]);
  const action = 'flex min-h-11 items-center justify-center gap-1.5 rounded-full font-medium hover:bg-current/5 active:opacity-70';
  return <div data-reader-control="true" data-reader-auto={comfort.auto}
    className="shuku-reader-accent-text pointer-events-auto relative mx-auto grid h-full w-full max-w-lg grid-cols-3 items-center text-sm">
    {!continuous && <div aria-hidden="true" className="absolute inset-x-0 top-0 h-0.5 overflow-hidden rounded-full bg-[color-mix(in_srgb,currentColor_10%,transparent)]">
      <div className="h-full origin-left bg-[var(--shuku-reader-accent)]"
        style={{ transform: 'scaleX(' + Math.max(0, 1 - remaining / (seconds * 1000)) + ')' }}/>
    </div>}
    <button type="button" className={action} onClick={comfort.toggle} aria-label={running ? t('暂停自动阅读') : t('继续自动阅读')}>
      {running ? <Pause size={18} fill="currentColor"/> : <Play size={18} fill="currentColor"/>}
      {running ? t('暂停') : t('继续')}
    </button>
    <button type="button" className={action} onClick={adjust}>
      <SlidersHorizontal size={18}/>{t('调速')}
    </button>
    <button type="button" className={action} onClick={comfort.stop} aria-label={t('结束自动阅读')}>
      <Square size={18} fill="currentColor"/>{t('结束')}
    </button>
  </div>;
}
