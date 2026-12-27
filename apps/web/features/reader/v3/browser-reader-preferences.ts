import { resetReaderPreferences, type ReaderPreferences } from '@shuku/reader-core';
import { readerStyleAssets } from '../../../lib/reader/v5-storage';
import { readDeviceReaderPreferences, READER_DEVICE_PREFERENCES_KEY, writeDeviceReaderPreferences } from '../../../lib/reader-device-preferences';
import { currentUserId, userDevicePreferenceKey } from '../../../lib/user-preferences';
import type { ReaderBootstrap } from './api';
import {
  emptyArchive, PreferenceLayers, type CloudPreferences, type DeviceGroup, type PreferenceScope
} from './preference-layers';

function record(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value);
}

function screenType() {
  return window.innerWidth < 640 ? 'phone' : window.innerWidth < 1024 ? 'tablet' : 'desktop';
}

function readLayers(bootstrap: ReaderBootstrap, key: string) {
  const defaults = readDeviceReaderPreferences(bootstrap.userId, bootstrap.serverPreferences.settings);
  const load = (archive = emptyArchive()) => new PreferenceLayers(defaults, archive, bootstrap.book.id, screenType());
  try {
    const raw: unknown = JSON.parse(localStorage.getItem(key) ?? 'null');
    if (record(raw) && typeof raw.enabled === 'boolean' && typeof raw.files === 'boolean'
      && record(raw.books) && record(raw.screens) && record(raw.changes) && Array.isArray(raw.transferred)) {
      const result = load({ ...emptyArchive(), ...raw });
      // Validate the composed model before handing it to the reader.
      void result.effective;
      return result;
    }
  } catch {
    return load();
  }
  return load();
}

export class BrowserReaderPreferences {
  private readonly key: string;
  readonly layers: PreferenceLayers;
  private controller?: AbortController;
  private debounce?: number;
  private writing = false;
  private active = false;
  private notify?: (value: ReaderPreferences, storageError: boolean) => void;
  status: 'saved' | 'syncing' | 'waiting' = 'saved';
  assetRevision = 0;

  constructor(private bootstrap: ReaderBootstrap) {
    this.key = userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY + ':layers-v6', bootstrap.userId);
    this.layers = readLayers(bootstrap, this.key);
  }

  open(bootstrap: ReaderBootstrap, reflowable: boolean) {
    if (this.bootstrap.resource.id !== bootstrap.resource.id) this.cancel();
    this.bootstrap = bootstrap;
    this.active = reflowable;
    if (reflowable) this.schedule(0);
    else {
      this.cancel();
      this.notify?.(this.layers.defaults, false);
    }
  }

  bind(notify: (preferences: ReaderPreferences, storageError: boolean) => void) {
    this.notify = notify;
    const refresh = () => {
      if (this.writing) return;
      const current = readLayers(this.bootstrap, this.key);
      this.layers.defaults = current.defaults;
      this.layers.archive = current.archive;
      if (!current.archive.enabled) this.cancel();
      notify(this.active ? this.layers.effective : this.layers.defaults, false);
    };
    const storage = (event: StorageEvent) => {
      if (event.key?.startsWith(READER_DEVICE_PREFERENCES_KEY)) refresh();
    };
    const resize = () => {
      const screen = screenType();
      if (screen === this.layers.screen) return;
      this.layers.screen = screen;
      notify(this.active ? this.layers.effective : this.layers.defaults, false);
    };
    const sync = () => { if (!document.hidden) this.schedule(0); };
    const clear = () => { this.cancel(); this.notify = undefined; };
    window.addEventListener('shuku:private-data-clearing', clear);
    window.addEventListener('shuku:reader-device-preferences-changed', refresh);
    window.addEventListener('storage', storage);
    window.addEventListener('resize', resize);
    window.addEventListener('online', sync);
    document.addEventListener('visibilitychange', sync);
    sync();
    return () => {
      clear();
      window.removeEventListener('shuku:private-data-clearing', clear);
      window.removeEventListener('shuku:reader-device-preferences-changed', refresh);
      window.removeEventListener('storage', storage);
      window.removeEventListener('resize', resize);
      window.removeEventListener('online', sync);
      document.removeEventListener('visibilitychange', sync);
    };
  }

  edit(next: ReaderPreferences) {
    if (this.active) this.layers.edit(next);
    else this.layers.defaults = next;
    this.save();
  }

  select(scope: PreferenceScope) {
    this.layers.scope = scope;
    this.notify?.(this.layers.effective, false);
  }

  reset(scope: PreferenceScope) {
    if (this.active) this.layers.reset(scope);
    else this.layers.defaults = resetReaderPreferences(this.layers.defaults);
    this.save();
  }

  promote() {
    this.layers.promote();
    this.save();
  }

  independent(group: DeviceGroup, value: boolean) {
    this.layers.independentGroup(group, value);
    this.save();
  }

  sync(enabled: boolean, files: boolean) {
    this.cancel();
    this.layers.sync(enabled, files);
    this.save(false);
    this.schedule(0);
  }

  private save(upload = true) {
    const settings = this.layers;
    let failed = false;
    this.writing = true;
    try {
      if (this.active) {
        const { books, screens } = settings.archive;
        localStorage.setItem(this.key, JSON.stringify({
          ...settings.archive,
          books: Object.fromEntries(Object.entries(books).filter(([, item]) =>
            Object.keys(item.values).length || Object.keys(item.changes).length)),
          screens: Object.fromEntries(Object.entries(screens).filter(([, item]) =>
            Object.keys(item.values).length || item.independent.length))
        }));
      }
      writeDeviceReaderPreferences(this.bootstrap.userId, settings.defaults);
    } catch {
      failed = true;
    } finally {
      this.writing = false;
    }
    this.notify?.(this.active ? settings.effective : settings.defaults, failed);
    if (upload && settings.dirty) this.schedule(300);
  }

  private cancel() {
    this.controller?.abort();
    this.controller = undefined;
    window.clearTimeout(this.debounce);
    this.status = 'saved';
  }

  schedule(delay = 0) {
    if (!this.active || !this.notify || !this.layers.archive.enabled) return;
    window.clearTimeout(this.debounce);
    this.debounce = window.setTimeout(() => {
      if (this.controller) return;
      this.status = navigator.onLine ? 'syncing' : 'waiting';
      this.notify?.(this.layers.effective, false);
      if (!navigator.onLine) return;
      const controller = new AbortController();
      this.controller = controller;
      void this.transfer(controller.signal).then(() => {
        if (controller.signal.aborted) return;
        this.status = 'saved';
        this.controller = undefined;
        this.save(false);
        if (this.layers.dirty) this.schedule(0);
      }).catch(() => {
        if (controller.signal.aborted) return;
        this.controller = undefined;
        this.status = 'waiting';
        this.save(false);
      });
    }, delay);
  }

  private async transfer(signal: AbortSignal) {
    const { userId, resource } = this.bootstrap;
    const authorized = () => {
      signal.throwIfAborted();
      if (currentUserId() && currentUserId() !== userId) throw new Error('READER_ACCOUNT_CHANGED');
    };
    const request = async (path: string, init?: RequestInit) => {
      authorized();
      const result = await fetch('/api/reader/v5/' + path, { ...init, cache: 'no-store', credentials: 'same-origin', signal });
      authorized();
      if (!result.ok && !(result.status === 404 && path.startsWith('preference-files/') && !init)) {
        throw new Error('READER_PREFERENCES_UNAVAILABLE');
      }
      return result;
    };
    const exchange = async (patch?: CloudPreferences): Promise<CloudPreferences> => {
      const response = await request('resources/' + encodeURIComponent(resource.id) + '/preferences', patch && {
        method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(patch)
      });
      const envelope: unknown = await response.json();
      authorized();
      if (record(envelope) && envelope.ok === true && record(envelope.data)) {
        const { defaults, book } = envelope.data;
        if ((defaults === null || record(defaults)) && (book === null || record(book))) return { defaults, book };
      }
      throw new Error('READER_PREFERENCES_INVALID');
    };
    let remote = await exchange();
    const delta = this.layers.patch(remote);
    if (delta.defaults || delta.book) remote = await exchange(delta);
    this.layers.receive(remote, delta);
    if (!this.layers.archive.files) return;
    // Apply the layout now. Large font files may still be downloading while
    // the reader changes other settings or leaves the book.
    this.save(false);
    const transferred = new Set(this.layers.archive.transferred);
    let unavailable = false;
    for (const id of this.layers.assets()) {
      const path = 'preference-files/' + encodeURIComponent(id);
      authorized();
      if (transferred.has(id) && await readerStyleAssets.has(userId, id)) continue;
      const file = await readerStyleAssets.read(userId, id);
      if (!file) {
        const response = await request(path);
        if (response.status === 404) { unavailable = true; continue; }
        const blob = await response.blob();
        authorized();
        await readerStyleAssets.save(userId, id, blob);
        authorized();
        this.assetRevision++;
      } else {
        const data = new FormData();
        data.append('file', file, id);
        await request(path, { method: 'PUT', body: data });
      }
      authorized();
      transferred.add(id);
      this.layers.archive.transferred = [...transferred];
    }
    if (unavailable) throw new Error('READER_PREFERENCE_FILES_UNAVAILABLE');
  }
}
