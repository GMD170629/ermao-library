'use client';

import { BookOpen, Check, ChevronRight, Keyboard, ListChecks, RefreshCw, X, LayoutPanelTop, LoaderCircle, Monitor, MonitorSmartphone, Palette, Smartphone, Tablet, PanelBottom, Text as TextIcon, Type } from 'lucide-react';
import { useToast } from '../../../components/ui/feedback';
import { createContext, useContext, useEffect, useRef, useState } from 'react';
import { READER_SETTINGS_CATALOG, type ReaderPreferences } from '@shuku/reader-core';
import { useI18n } from '@/i18n/provider';
import { ReaderActionSheet } from './reader-action-sheet';
import { ReaderSettingLabel } from './reader-control-primitives';
import { categories, commonCategories, deviceLabel, deviceSettings, type Category, type SourceDevice } from '../v3/device-settings';

type DeviceState = {
  commonOnly: boolean;
  userId: string;
  clientId: () => Promise<string>;
  preferences: ReaderPreferences;
  save: (preferences: ReaderPreferences) => boolean;
};

export const DeviceContext = createContext<DeviceState | null>(null);

export function usePublishSettings(state: DeviceState | null) {
  const userId = state?.userId;
  const preferences = state?.preferences;
  const clientId = state?.clientId;
  useEffect(() => {
    if (!userId || !preferences || !clientId) return;
    const controller = new AbortController();
    let timer: number;
    let busy = false;
    let pending = true;
    const publish = async () => {
      if (!pending || busy || !navigator.onLine || controller.signal.aborted) return;
      busy = true;
      try {
        pending = !await deviceSettings(userId, controller.signal).publish(await clientId(), preferences);
      } catch {
        pending = true;
      } finally {
        busy = false;
      }
    };
    const stop = () => { clearTimeout(timer); controller.abort(); };
    const resume = () => { if (!document.hidden) void publish(); };
    timer = window.setTimeout(publish, 400);
    window.addEventListener('online', resume);
    window.addEventListener('shuku:private-data-clearing', stop);
    document.addEventListener('visibilitychange', resume);
    return () => {
      stop();
      window.removeEventListener('online', resume);
      window.removeEventListener('shuku:private-data-clearing', stop);
      document.removeEventListener('visibilitychange', resume);
    };
  }, [userId, preferences, clientId]);
}

const icons = { screen: MonitorSmartphone, theme: Palette, fonts: Type, text: TextIcon, layout: LayoutPanelTop, mode: BookOpen, controls: Keyboard, status: PanelBottom };

export function DevicePanel({ done }: { done: () => void }) {
  const state = useContext(DeviceContext);
  const available = state?.commonOnly ? commonCategories : categories;
  const options = READER_SETTINGS_CATALOG.optionGroups.READER_DEVICE_CATEGORIES.filter(({ value }) => Object.hasOwn(available, value));
  const toast = useToast();
  const { t, locale } = useI18n();
  const [devices, setDevices] = useState<SourceDevice[]>();
  const [source, setSource] = useState<SourceDevice>();
  const [selected, select] = useState<Category[]>([]);
  const [attempt, retry] = useState(0);
  const [error, fail] = useState(false);
  const [busy, setBusy] = useState(false);
  const download = useRef<AbortController | null>(null);
  const userId = state?.userId;
  const clientId = state?.clientId;
  useEffect(() => {
    if (!userId || !clientId) return;
    const controller = new AbortController();
    const stop = () => { controller.abort(); download.current?.abort(); };
    window.addEventListener('shuku:private-data-clearing', stop);
    void clientId().then((id) => deviceSettings(userId, controller.signal).list(id)).then((items) => {
      if (!controller.signal.aborted) setDevices(items);
    }).catch(() => { if (!controller.signal.aborted) fail(true); });
    return () => { stop(); window.removeEventListener('shuku:private-data-clearing', stop); };
  }, [clientId, userId, attempt]);
  const latest = useRef(state);
  useEffect(() => { latest.current = state; }, [state]);
  function closeSource() {
    download.current?.abort();
    setBusy(false);
    fail(false);
    setSource(undefined);
  }
  async function apply() {
    if (!state || !source || busy) return;
    const controller = new AbortController();
    download.current = controller;
    const { signal } = controller;
    setBusy(true);
    fail(false);
    try {
      const next = await deviceSettings(state.userId, signal).load(source.id, state.preferences, selected, state.commonOnly);
      if (signal.aborted) return;
      if (state.preferences !== latest.current?.preferences) { fail(true); return; }
      if (!state.save(next)) { fail(true); return; }
      done();
      toast.success(t('阅读设置已应用'));
    } catch {
      if (!signal.aborted) fail(true);
    } finally {
      if (!signal.aborted) setBusy(false);
    }
  }
  const all = selected.length === options.length;
  const deviceRow = (item: SourceDevice, current = false) => {
    const { displayName, kind } = deviceLabel(item);
    const DeviceIcon = { phone: Smartphone, tablet: Tablet, desktop: Monitor, unknown: MonitorSmartphone }[kind];
    return (
      <button key={item.id} type="button" className="reader-setting-row hover:bg-current/5"
        aria-haspopup={current ? undefined : 'dialog'} onClick={(event) => {
          if (current) { closeSource(); return; }
          event.currentTarget.focus({ preventScroll: true });
          setSource(item);
          fail(false);
        }}>
        <DeviceIcon className="reader-list-icon" aria-hidden/>
        <span className="min-w-0 flex-1 py-1">
          <span className="block truncate">{displayName}</span>
          <time className="reader-list-meta block">{t('更新于 {time}', {
            time: new Date(item.updated).toLocaleString(locale, { dateStyle: 'short', timeStyle: 'short' })
          })}</time>
        </span>
        {current && <span className="reader-setting-value shuku-reader-accent-text">{t('更换设备')}</span>}
        <ChevronRight className="size-[var(--visual-component-reader-controls-setting-chevron-size)] shrink-0 opacity-50" aria-hidden/>
      </button>
    );
  };
  return <>
    <div data-reader-source-list data-pwa-scroll="true" className="min-h-0 overflow-auto overscroll-contain p-4 pt-2 text-sm sm:p-5 sm:pt-2">
      <div className="flex items-center justify-between">
        <h3 className="reader-list-title">{t('选择来源设备')}</h3>
        <button type="button" className="reader-list-action" disabled={!devices && !error} onClick={() => {
          fail(false); setDevices(undefined); retry(attempt + 1);
        }}><RefreshCw aria-hidden/>{error ? t('重试') : t('刷新')}</button>
      </div>
      {devices?.length ? <>
        <div className="reader-setting-group">{devices.map((item) => deviceRow(item))}</div>
        <p className="reader-list-meta mt-3">{t('选择一台设备，查看可同步的设置。')}</p>
      </> : <div role="status" className="flex min-h-56 flex-col items-center justify-center gap-3 px-4 text-center">
        {!devices && !error ? <LoaderCircle size={24} className="motion-safe:animate-spin" aria-hidden/> : <MonitorSmartphone size={28} className="opacity-60" aria-hidden/>}
        <p>{error ? t('暂时无法获取设备列表，请检查网络后重试。') : !devices ? t('正在加载…') : t('暂无其他设备的阅读设置')}</p>
        {!error && devices && <p className="opacity-75">{t('用同一账号在其他设备上打开阅读器，再刷新列表。')}</p>}
      </div>}
    </div>
    {source && <ReaderActionSheet kind="devices" title={t('选择同步内容')} parent={t('同步阅读设置')} close={closeSource}>
      <fieldset disabled={busy} className="flex min-h-0 min-w-0 flex-auto flex-col p-4 text-sm sm:p-5">
        <div data-pwa-scroll="true" className="min-h-0 flex-1 overflow-auto overscroll-contain">
          <div className="reader-setting-group">{deviceRow(source, true)}</div>
          <div className="flex items-center justify-between px-1">
            <span className="reader-list-meta" role="status">{t('已选 {count} 项', { count: selected.length })}</span>
            <button className="reader-list-action" type="button" onClick={() => { fail(false); select(all ? [] : options.map(({ value }) => value)); }}>
              {all ? <X aria-hidden/> : <ListChecks aria-hidden/>}{all ? t('取消全选') : t('全选')}
            </button>
          </div>
          <div className="reader-setting-group flex flex-col gap-px">
            {options.map(({ value: key, label }) => <label key={key} className="reader-setting-row cursor-pointer hover:bg-current/5 has-[:checked]:text-[var(--shuku-reader-accent)]">
              <ReaderSettingLabel icon={icons[key]} className="flex-1">{label[locale]}</ReaderSettingLabel>
              <input type="checkbox" className="size-[var(--visual-component-reader-controls-setting-check-size)] shrink-0 accent-[var(--shuku-reader-accent)]" checked={selected.includes(key)}
                onChange={(e) => { fail(false); select(e.target.checked ? [...selected, key] : selected.filter((item) => item !== key)); }}/>
            </label>)}
          </div>
        </div>
        <div className="shrink-0 pt-3">
          {error ? <p role="alert">{t('未能应用设置，请检查网络和来源设备的上传状态后重试。')}</p>
            : <p className="text-center text-xs opacity-75">{selected.includes('controls')
              ? t('会替换通用和各阅读器的点击区域、滑动翻页、默认翻页键及键盘和鼠标绑定。每本漫画的分区、双击和音量键设置保持不变。')
              : t('只替换本机选中的设置，其他设置保持不变。')}</p>}
          <button type="button" disabled={!selected.length || busy} aria-busy={busy} className="reader-list-title shuku-reader-accent-solid mt-2 flex min-h-11 w-full items-center justify-center gap-2 rounded-xl font-medium enabled:active:brightness-75 disabled:opacity-50" onClick={apply}>
            {busy ? <LoaderCircle aria-hidden className="size-4 motion-safe:animate-spin"/> : <Check size={16} aria-hidden/>}
            {busy ? t('正在应用…') : t('应用到本机')}
          </button>
        </div>
      </fieldset>
    </ReaderActionSheet>}
  </>;
}
