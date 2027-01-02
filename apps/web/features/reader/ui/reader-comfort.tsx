'use client';

import { READER_SETTINGS_CATALOG, type ReaderInputAction } from '@shuku/reader-core';
import { ArrowLeft, ArrowRight, Bookmark, List, Menu, Palette, Search, Settings, StickyNote, Timer, X, ArrowLeftRight, Grid3X3, Mouse, Gauge, Keyboard, Pause, Play, Square, RotateCcw, SlidersHorizontal, Sun, Minus, Plus, BookOpen, ArrowDownToLine } from 'lucide-react';
import { useEffect, useState } from 'react';
import { useI18n } from '@/i18n/provider';
import { ReaderActionSheet } from './reader-action-sheet';
import { Select } from '@/components/ui/select';
import { cn } from '../../../components/ui/cn';
import type { ReaderSettings } from '../reader-shell';
import { readerBindings } from '../v3/reader-bindings';
import { readerKeyName } from '../v3/input-router';
import type { ReadingComfort } from '../v3/use-reading-comfort';
import { ReaderSegmentedControl, ReaderSettingLabel, ReaderSlider, ReaderToggleRow } from './reader-control-primitives';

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

const bindingTile = 'reader-binding-action reader-setting-value flex min-h-11 items-center justify-center gap-1.5 rounded-[.625rem] bg-current/5 px-1 py-1 text-balance leading-tight hover:bg-current/10 max-[400px]:flex-col max-[400px]:gap-0.5 [&>svg]:size-4 [&>svg]:shrink-0';

export function InputBindings({ settings, update, close, parent, dark, format, scrolling }: SettingsProps & { scrolling: boolean; format: ReadingComfort['format']; close: () => void; parent?: string; dark: boolean }) {
  const { t, locale } = useI18n();
  const [tab, setTab] = useState<'zones' | 'keyboard' | 'mouse'>('zones');
  const [zone, selectZone] = useState(4);
  const [capture, setCapture] = useState(false);
  const [shortcut, selectShortcut] = useState('');
  const mouse = catalog.READER_MOUSE_INPUTS;
  const [mouseKey, selectMouse] = useState<string>(mouse[0].value);
  const [area, setArea] = useState<'local' | 'common' | 'book'>('local');
  const common = area === 'common';
  const book = area === 'book' && tab === 'zones';
  const { grid: resolved, guided, profile, keys, defaults, fallbackKey, rtl, change, assign, swap } = readerBindings(settings, format, common, scrolling);
  const grid = book ? guided : resolved;
  const scope = format === 'comic' ? t('仅漫画') : format === 'pdf' ? t('仅 PDF') : t('仅文本');
  const presets = catalog.READER_TAP_PRESETS;
  const tap = tab === 'zones';
  const keyboard = tab === 'keyboard';
  const key = keyboard ? shortcut : mouseKey;
  const selected = tap ? grid[zone] : keys[key];
  const icons = {
    previous: rtl ? ArrowRight : ArrowLeft, next: rtl ? ArrowLeft : ArrowRight, menu: Menu, contents: List,
    search: Search, bookmark: Bookmark, notes: StickyNote, appearance: Palette, settings: Settings, auto: Timer, none: Minus
  };
  const options = catalog.READER_INPUT_ACTIONS;
  const keyLabels = [...options, ...catalog.READER_KEY_NAVIGATION];
  const actionLabel = (value: string) => keyLabels.find((item) => item.value === value)?.label[locale] ?? '';
  const restoredKey = fallbackKey(key);
  const keyboardKeys = Object.keys({ ...defaults, ...keys }).filter((name) => !mouse.some((item) => item.value === name));
  const inputs = keyboard ? [...new Set([...keyboardKeys, shortcut])].filter(Boolean).sort()
    .map((name) => ({ name, title: name.toLocaleUpperCase(locale) }))
    : mouse.map((item) => ({ name: item.value, title: item.label[locale] }));
  function choose(value: ReaderInputAction | '') {
    if (tap) { update(assign(zone, value)); return; }
    const next = { ...profile.keys };
    if (value) next[key] = value;
    else {
      delete next[key];
      if (keyboard) selectShortcut('');
    }
    if (profile.keys[key] !== value && (value || profile.keys[key])) update(change({ keys: next }));
  }
  return <ReaderActionSheet kind="bindings" title={t('自定义操作')} parent={parent ?? t('设置')} backLabel={parent ? undefined : t('返回阅读设置')} close={close}>
    <div data-pwa-scroll="true" className="min-h-0 space-y-3 overflow-y-auto overscroll-contain p-4 text-sm sm:p-5" data-reader-bindings={tab}>
      <ReaderSegmentedControl<typeof tab> ariaLabel={t('自定义操作')} value={tab} dark={dark}
        options={[
          { value: 'zones', icon: Grid3X3, label: t('点击区域') },
          { value: 'keyboard', icon: Keyboard, label: t('键盘') },
          { value: 'mouse', icon: Mouse, label: t('鼠标') }
        ]} onChange={(next) => { setCapture(false); if (book) setArea('local'); setTab(next); }}/>
      {keyboard && <ReaderToggleRow icon={Keyboard} label={t('使用默认翻页键')} checked={settings.keyboardPageTurn}
        description={t('适用于所有阅读器，自定义快捷键优先。')}
        onChange={(keyboardPageTurn) => update({ keyboardPageTurn })}/>}
      <ReaderSegmentedControl<typeof area> ariaLabel={t('应用范围')} value={area} dark={dark}
        options={[...(tap && format === 'comic' ? [{ value: 'book' as const, label: t('仅本书') }] : []),
          { value: 'local', label: scope }, { value: 'common', label: t('所有阅读器') }]}
        onChange={(value) => { setCapture(false); selectShortcut(''); setArea(value); }}/>
      {common && <p className={hint}>{t('各阅读器单独设置的操作优先。漫画中，搜索会打开阅读菜单。')}</p>}
      {book && <>
        <div className="reader-setting-row">
          <ReaderSettingLabel icon={Grid3X3}>{t('本书基础分区')}</ReaderSettingLabel>
          <Select<string> tone="reader" align="right" ariaLabel={t('本书基础分区')} className="max-w-[64%]" triggerClassName="min-h-11"
            value={settings.comicTapLayout === 'edges' ? 'standard' : settings.comicTapLayout}
            onChange={(value) => update({ comicTapLayout: value === 'left' || value === 'right' || value === 'grid' ? value : 'edges' })}
            options={presets.filter((item) => ['standard', 'left', 'right', 'grid'].includes(item.value))
              .map((item) => ({ value: item.value, label: item.label[locale], translate: false }))} />
        </div>
        <p className={hint}>{t('本书分区在预设为“跟随阅读方式”时生效，自定义格子优先。')}</p>
        <h3 className="reader-list-title">{t('逐格阅读预览')}</h3>
        <p className={hint}>{t('逐格阅读使用通用预设，忽略自定义格子。')}</p>
      </>}
      {tap && !book && <>
        <div className="reader-setting-row">
          <ReaderSettingLabel icon={Grid3X3}>{t('预设布局')}</ReaderSettingLabel>
          <Select<string> tone="reader" align="right" ariaLabel={t('预设布局')} className="max-w-[64%]" triggerClassName="min-h-11"
            value={profile.preset} onChange={(value) => {
              const preset = presets.find((item) => item.value === value)?.value;
              if (preset || !common) update(change({ preset: preset ?? '' }));
            }}
            options={[
              ...(!common ? [{ value: '', label: t('沿用通用操作') }] : []),
              ...(profile.preset === 'reversed' ? [{ value: 'reversed', label: t('跟随阅读方式（已交换）') }] : []),
              ...presets.map((item) => ({ value: item.value, label: item.label[locale], translate: false }))
            ]} />
        </div>
        {profile.zones.length > 0 && <p className={hint}>{t('已修改的格子优先。恢复预设可清除当前范围的自定义格子。')}</p>}
        <div className="flex flex-wrap justify-between">
          <button type="button" className="reader-list-action" onClick={() => update(swap())}>
            <ArrowLeftRight size={16}/>{t('交换上、下一页')}
          </button>
          <button type="button" className="reader-list-action" disabled={!profile.zones.length}
            onClick={() => update(change({ zones: [] }))}><RotateCcw size={16}/>{t('恢复预设')}</button>
        </div>
      </>}
      {tap ? <div className="shuku-reader-control-border grid grid-cols-3 gap-px overflow-hidden rounded-2xl border bg-[var(--shuku-reader-control-border)]">
        {grid.map((action, n) => {
          const Icon = icons[action];
          const name = t('第 {row} 行，第 {col} 列', { row: Math.floor(n / 3) + 1, col: n % 3 + 1 });
          return <button type="button" key={n} aria-label={name + ' · ' + actionLabel(action)}
            className="reader-binding-zone reader-setting-value flex min-h-16 flex-col items-center justify-center gap-1 px-1 py-1.5 text-balance leading-tight"
            disabled={book} aria-pressed={!book && zone === n} onClick={() => selectZone(n)}>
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
            <span className="reader-setting-value opacity-75">{keys[name] ? actionLabel(keys[name]) : keyboard && defaults[name] ? actionLabel(defaults[name]) + ' · ' + t('默认') : keyboard ? t('待设置') : t('默认操作')}</span>
          </button>
        ))}</div>}
      </div>}
      {!capture && !book && (tap || key) && <section>
        <div className="flex min-h-11 items-center justify-between">
          <h3 className="reader-list-title font-medium">{t('选择操作')}</h3>
          {tap && <button className="reader-list-action"
            type="button" disabled={!profile.zones[zone]} onClick={() => choose('')}>
            <RotateCcw size={16}/>{t('恢复这一格')}
          </button>}
        </div>
        {!tap && profile.keys[key] && <p className={hint}>{restoredKey
          ? t('移除后恢复为「{action}」', { action: actionLabel(restoredKey) })
          : keyboard ? t('移除后不再触发阅读操作') : t('移除后恢复鼠标默认操作')}</p>}
        <div className={cn('grid gap-1.5', tap ? 'grid-cols-6 [&>button]:col-span-2 [&>button:nth-last-child(-n+2)]:col-span-3' : 'grid-cols-3')} data-reader-actions="true">
          {options.filter(({ value }) => common || format !== 'comic' || value !== 'search').map(({ value, label }) => {
            const Icon = icons[value];
            return <button type="button" key={value} aria-pressed={value === selected}
              className={bindingTile} onClick={() => choose(value)}>
              <Icon aria-hidden/>{label[locale]}
            </button>;
          })}
          {!tap && <button type="button" className={bindingTile}
            aria-pressed={keyboard ? undefined : !profile.keys[key]} onClick={() => choose('')}>
            {keyboard ? <X aria-hidden/> : <RotateCcw aria-hidden/>}
            {keyboard ? profile.keys[key] ? t('移除快捷键') : t('取消') : common ? t('默认操作') : t('沿用通用操作')}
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
        { value: 'page', icon: BookOpen, label: comfort.vertical ? t('定时前进一屏') : t('定时翻页') },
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
            <span className="opacity-75">{scrolling ? t('像素 / 秒') : comfort.vertical ? t('秒 / 屏') : t('秒 / 页')}</span>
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
      <p className={hint}>{t('只在自动阅读时切换阅读方式，结束后恢复。')}</p>
      {comfort.pausedPdf && <p className={hint}>{t('自动阅读会保存浏览进度。继续朗读时会回到暂停的句子。')}</p>}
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
