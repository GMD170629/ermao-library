import { READER_SETTINGS_CATALOG, type ReaderPreferences } from '@shuku/reader-core';
import { readerStyleAssets } from '../../../lib/reader/v5-storage';
import { currentUserId } from '../../../lib/user-preferences';
import { withBasePath } from '../../../lib/base-path';
import { apply, fields, type Fields } from './preference-layers';

export const commonCategories = READER_SETTINGS_CATALOG.commonDeviceCategories;
export const categories = READER_SETTINGS_CATALOG.deviceCategories;
export type Category = keyof typeof categories;
export type SourceDevice = { id: string; name: string; updated: number };

export function deviceLabel({ id, name }: Pick<SourceDevice, 'id' | 'name'>) {
  const suffix = ' · ' + id.slice(-6);
  const trimmed = name.trim();
  const label = trimmed.endsWith(suffix) ? trimmed.slice(0, -suffix.length) : trimmed;
  const model = label.replace(/ · (Phone|Tablet)$/, '');
  let displayName = model;
  if (/^Win(32|64)$/.test(model)) displayName = 'Windows';
  if (/^Mac(Intel|PPC)$/.test(model)) displayName = 'Mac';
  if (/^Linux (x86_64|i686|armv8l|aarch64)$/.test(model)) displayName = 'Linux';
  const kind = label.endsWith(' · Tablet') || label.includes('iPad') ? 'tablet'
    : label.endsWith(' · Phone') || label.includes('iPhone') ? 'phone'
    : !/^Linux (armv8l|aarch64)$/.test(label) && ['Windows', 'Mac', 'Linux', 'ChromeOS'].includes(displayName.split(' · ')[0] ?? '') ? 'desktop'
    : 'unknown';
  return { displayName, kind } as const;
}

async function browserDeviceName() {
  const { userAgent: ua, platform, maxTouchPoints } = navigator;
  if (/iPad/.test(ua) || (platform === 'MacIntel' && maxTouchPoints > 1)) return 'Apple iPad';
  if (/iPhone/.test(ua)) return 'Apple iPhone';
  if (/Android/.test(ua)) {
    const hints = (navigator as Navigator & {
      userAgentData?: { getHighEntropyValues?: (keys: string[]) => Promise<{ model?: string }> }
    }).userAgentData;
    const info = await hints?.getHighEntropyValues?.(['model']).catch(() => undefined);
    const model = info?.model?.trim() || ua.match(/Android [^;()]+;\s*([^;()]+?)(?: Build\/|\))/)?.[1]?.trim();
    const label = model && model !== 'K' && !/^unknown$/i.test(model) ? model : 'Android';
    return label + (/Mobile/.test(ua) ? ' · Phone' : ' · Tablet');
  }
  const system = /Windows/.test(ua) ? 'Windows' : /Macintosh/.test(ua) ? 'Mac'
    : /CrOS/.test(ua) ? 'ChromeOS' : /Linux/.test(ua) ? 'Linux' : 'Web';
  const browser = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox'
    : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : '';
  return browser ? system + ' · ' + browser : system;
}

function assetId(value: unknown): value is string {
  return typeof value === 'string' && /^[A-Za-z0-9_-]+$/.test(value);
}

export function deviceFields(value: ReaderPreferences) {
  const personal = value.epub.personal;
  return {
    ...fields(value),
    'epub.personal.fonts': personal.fonts.filter(({ id }) => id === personal.chineseFont || id === personal.latinFont),
    'epub.personal.themes': personal.themes.filter(({ id }) => id === personal.day || id === personal.night),
    'epub.personal.paperImage': personal.paper === 'image' ? personal.paperImage : ''
  };
}

const sharedPaths = new Set<string>(Object.values(commonCategories).flat());

export function copyCategories(base: ReaderPreferences, remote: Fields, selected: Category[], commonOnly = false) {
  const patch: Fields = {};
  const files = new Set<string>();
  for (const category of selected) {
    for (const key of categories[category]) {
      if (remote[key] == null) continue;
      if (commonOnly && !sharedPaths.has(key)) continue;
      patch[key] = remote[key];
    }
  }
  const paper = patch['epub.personal.paperImage'];
  if (assetId(paper)) files.add(paper);
  for (const kind of ['fonts', 'themes'] as const) {
    const key = 'epub.personal.' + kind;
    const incoming = patch[key];
    if (!Array.isArray(incoming)) continue;
    const merged = new Map<string, unknown>();
    for (const item of base.epub.personal[kind]) merged.set(item.id, item);
    for (const item of incoming) {
      if (!assetId(item?.id)) throw new Error('Invalid reader style');
      merged.set(item.id, item);
      const id = kind === 'fonts' ? item.id : item.backgroundId;
      if (assetId(id)) files.add(id);
    }
    patch[key] = [...merged.values()];
  }
  return { preferences: apply(base, patch), files };
}

export function deviceSettings(userId: string, signal: AbortSignal) {
  function check() {
    signal.throwIfAborted();
    if (currentUserId() && currentUserId() !== userId) throw new Error('READER_ACCOUNT_CHANGED');
  }
  async function request(path: string, init?: RequestInit) {
    check();
    const res = await fetch(withBasePath('/api/reader/v5/' + path), { ...init, signal, cache: 'no-store', credentials: 'same-origin' });
    check();
    if (!res.ok) throw new Error('READER_SETTINGS_UNAVAILABLE');
    return res;
  }
  async function data(path: string, init?: RequestInit) {
    const envelope = await (await request('device-settings' + path, init)).json();
    check();
    if (envelope?.ok !== true) throw new Error('READER_SETTINGS_INVALID');
    return envelope.data as unknown;
  }
  return {
    async publish(clientId: string, value: ReaderPreferences) {
      const name = await browserDeviceName();
      const missing = await data('/' + encodeURIComponent(clientId), {
        method: 'PUT', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name, values: deviceFields(value) })
      });
      if (!Array.isArray(missing)) throw new Error('READER_SETTINGS_INVALID');
      let complete = true;
      for (const id of missing) {
        if (!assetId(id)) throw new Error('READER_SETTINGS_INVALID');
        const file = await readerStyleAssets.read(userId, id);
        if (!file) { complete = false; continue; }
        const body = new FormData();
        body.append('file', file, id);
        await request('preference-files/' + id, { method: 'PUT', body });
      }
      return complete;
    },
    async list(clientId: string): Promise<SourceDevice[]> {
      const result = await data('');
      if (!Array.isArray(result)) throw new Error('READER_SETTINGS_INVALID');
      return result.filter((item) => assetId(item?.id) && item.id !== clientId
        && typeof item.name === 'string' && Number.isFinite(item.updated));
    },
    async load(id: string, base: ReaderPreferences, selected: Category[], commonOnly = false) {
      const snapshot = await data('/' + encodeURIComponent(id));
      if (!snapshot || typeof snapshot !== 'object' || !('values' in snapshot)
        || !snapshot.values || typeof snapshot.values !== 'object') throw new Error('READER_SETTINGS_INVALID');
      const { preferences, files } = copyCategories(base, snapshot.values as Fields, selected, commonOnly);
      for (const file of files) {
        if (await readerStyleAssets.has(userId, file)) continue;
        const blob = await (await request('preference-files/' + file)).blob();
        check();
        await readerStyleAssets.save(userId, file, blob);
      }
      check();
      return preferences;
    }
  };
}
