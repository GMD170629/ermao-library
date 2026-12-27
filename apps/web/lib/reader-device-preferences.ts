import {
  inheritReaderPreferences,
  resetReaderPreferences,
  normalizeReaderPreferences,
  READER_PREFERENCES_VERSION,
  type ReaderPreferences
} from '@shuku/reader-core';
import { userDevicePreferenceKey } from './user-preferences';

export const READER_DEVICE_PREFERENCES_KEY = 'shuku:reader:device-defaults';

export function readDeviceReaderPreferences(userId: string, fallback: unknown): ReaderPreferences {
  const inherited = inheritReaderPreferences(fallback);
  if (typeof window === 'undefined' || !userId) return inherited;
  try {
    const key = userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, userId);
    const stored = window.localStorage.getItem(key);
    if (!stored) return inherited;
    const source: unknown = JSON.parse(stored);
    if (source === null || typeof source !== 'object' || Array.isArray(source)
      || !('schemaVersion' in source) || source.schemaVersion !== READER_PREFERENCES_VERSION) return inherited;
    const preferences = normalizeReaderPreferences(source, inherited);
    const encoded = JSON.stringify(preferences);
    if (encoded !== stored) window.localStorage.setItem(key, encoded);
    return preferences;
  } catch {
    return inherited;
  }
}

export function writeDeviceReaderPreferences(userId: string, preferences: ReaderPreferences) {
  if (typeof window === 'undefined' || !userId) return;
  const normalized = normalizeReaderPreferences(preferences);
  window.localStorage.setItem(
    userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, userId),
    JSON.stringify(normalized)
  );
  window.dispatchEvent(new CustomEvent('shuku:reader-device-preferences-changed', {
    detail: { userId, preferences: normalized }
  }));
}

export function clearDeviceReaderPreferences(userId: string, fallback: unknown = {}) {
  if (typeof window === 'undefined' || !userId) return;
  const current = readDeviceReaderPreferences(userId, fallback);
  if (current.epub.personal.themes.length || current.epub.personal.fonts.length) {
    writeDeviceReaderPreferences(userId, resetReaderPreferences(current, fallback));
    return;
  }
  window.localStorage.removeItem(userDevicePreferenceKey(READER_DEVICE_PREFERENCES_KEY, userId));
  window.dispatchEvent(new CustomEvent('shuku:reader-device-preferences-changed', {
    detail: { userId, preferences: null }
  }));
}
