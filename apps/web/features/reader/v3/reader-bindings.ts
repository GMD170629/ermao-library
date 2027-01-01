import {
  READER_SETTINGS_CATALOG, readerPhysicalHorizontalPageTurn, type ReaderBindingProfile, type ReaderInputAction, type ReaderKind, type ReaderTapPreset
} from '@shuku/reader-core';
import type { ReaderSettings } from '../reader-shell';

export function tapAction(grid: readonly ReaderInputAction[], x: number, y: number) {
  if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return 'menu';
  const band = (n: number) => n < 0.33 ? 0 : n > 0.67 ? 2 : 1;
  return grid[band(y) * 3 + band(x)] ?? 'menu';
}

function logical<T extends string>(action: 'back' | 'forward' | T, rtl: boolean): 'next' | 'previous' | Exclude<T, 'back' | 'forward'> {
  if (action === 'back' || action === 'forward') {
    return readerPhysicalHorizontalPageTurn(action === 'back' ? 'left' : 'right', rtl ? 'rtl' : 'ltr');
  }
  return action as Exclude<T, 'back' | 'forward'>;
}

function exchange(action: ReaderInputAction): ReaderInputAction {
  return action === 'previous' ? 'next' : action === 'next' ? 'previous' : action;
}

export function tapPreset(name: ReaderTapPreset | '', bookLayout: ReaderSettings['comicTapLayout'], vertical: boolean, rtl: boolean): ReaderInputAction[] {
  const layout = !name || name === 'standard' || name === 'reversed'
    ? bookLayout !== 'edges' ? bookLayout : vertical ? 'vertical' : 'horizontal' : name;
  return READER_SETTINGS_CATALOG.tapLayouts[layout].map((item) => {
    const action = logical(item, rtl);
    return name === 'reversed' ? exchange(action) : action;
  });
}

export function defaultPageKeys(rtl: boolean, comic: boolean, enabled = true): Record<string, 'next' | 'previous' | 'first' | 'last'> {
  if (!enabled) return {};
  const defaults = READER_SETTINGS_CATALOG.pageTurnKeys;
  const named = comic ? { ...defaults, ...READER_SETTINGS_CATALOG.comicPageTurnKeys } : defaults;
  return Object.fromEntries(Object.entries(named).map(([key, action]) => [
    key, logical(action, rtl)
  ] as const));
}

export function readerBindings(settings: ReaderSettings, format: ReaderKind, common = false, scrolling = settings.comicFlow === 'scrolled') {
  const { comfort } = settings;
  const comic = format === 'comic';
  const rtl = comic ? settings.comicDirection === 'rtl' : format === 'reflowable' && settings.readingProgression === 'rtl';
  const vertical = comic && settings.comicVerticalPaging && !scrolling;
  const bookLayout = comic ? settings.comicTapLayout : 'edges';
  const shared: ReaderBindingProfile = { preset: settings.tapZones, zones: comfort.zones, keys: comfort.keys };
  const profile: ReaderBindingProfile = common ? shared : comfort.profiles[format] ?? { preset: '', zones: [], keys: {} };

  function resolve(source: ReaderBindingProfile, inherited?: ReaderInputAction[]) {
    const base = !source.preset && inherited ? inherited : tapPreset(source.preset, bookLayout, vertical, rtl);
    return base.map((fallback, i) => source.zones[i] || fallback);
  }
  function supported(action: ReaderInputAction): ReaderInputAction {
    return comic && action === 'search' ? 'menu' : action;
  }
  const defaults = defaultPageKeys(rtl, comic, settings.keyboardPageTurn);
  const fallbackKey = (name: string) => !common && Object.hasOwn(shared.keys, name) ? supported(shared.keys[name]) : defaults[name];
  const inherited = resolve(shared);
  const grid = common ? inherited : resolve(profile, inherited).map(supported);
  const keys = common ? shared.keys : Object.fromEntries(
    Object.entries({ ...shared.keys, ...profile.keys }).map(([key, action]) => [key, supported(action)])
  );

  function change(next: Partial<ReaderBindingProfile>): Partial<ReaderSettings> {
    const { preset, keys, zones } = { ...profile, ...next };
    const cells = zones.some(Boolean) ? zones : [];
    if (common) return { tapZones: preset || 'standard', comfort: { ...comfort, zones: cells, keys } };
    const profiles = { ...comfort.profiles };
    if (!preset && !cells.length && !Object.keys(keys).length) delete profiles[format];
    else profiles[format] = { preset, zones: cells, keys };
    return { comfort: { ...comfort, profiles } };
  }
  const assign = (index: number, action: ReaderInputAction | '') => change({
    zones: grid.map((_, i) => i === index ? action : profile.zones[i] || '')
  });
  const swap = () => {
    const base = resolve({ ...profile, zones: [] }, common ? undefined : inherited);
    return change({ zones: grid.map((action, i) => {
      if (action !== 'previous' && action !== 'next') return profile.zones[i] || '';
      const turned = exchange(action);
      return turned === base[i] ? '' : turned;
    }) });
  };
  const guided = tapPreset(shared.preset, bookLayout, false, rtl);
  return { grid, guided, keys, profile, defaults, fallbackKey, rtl, change, assign, swap };
}
