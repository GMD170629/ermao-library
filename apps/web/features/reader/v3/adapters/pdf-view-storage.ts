import { normalizeReaderPreferences, type ReaderPdfView } from '@shuku/reader-core';
import { currentAuthorizationVersion, userDevicePreferenceKey } from '../../../../lib/user-preferences';
import { currentReaderServerIdentity } from '../../../../lib/reader/v5-storage';

export type PdfView = ReaderPdfView;

export type PdfViewStorage = {
  load: (revision: string) => PdfView | null;
  save: (revision: string, view: PdfView) => void;
};

export function parsePdfView(value: unknown, revision: string): PdfView | null {
  if (!value || typeof value !== 'object' || !('revision' in value) || value.revision !== revision
    || !('settings' in value) || !value.settings || typeof value.settings !== 'object'
    || !('page' in value) || typeof value.page !== 'number' || !Number.isSafeInteger(value.page) || value.page < 1
    || !('center' in value) || !value.center || typeof value.center !== 'object') return null;
  const { center } = value;
  if (!('x' in center) || !('y' in center) || typeof center.x !== 'number' || typeof center.y !== 'number'
    || !(center.x >= 0 && center.x <= 1 && center.y >= 0 && center.y <= 1)) return null;
  const settings = normalizeReaderPreferences({ pdf: value.settings }).pdf;
  const previous = 'previous' in value && value.previous && typeof value.previous === 'object'
    && 'fit' in value.previous && (value.previous.fit === 'width' || value.previous.fit === 'page')
    && 'zoom' in value.previous && typeof value.previous.zoom === 'number'
    && value.previous.zoom >= 0.6 && value.previous.zoom <= 5
    ? { fit: value.previous.fit, zoom: value.previous.zoom } as const : null;
  return { settings, previous, page: value.page, center: { x: center.x, y: center.y } };
}

export function browserPdfView(userId: string, bookId: string, resourceId: string, assetId: string,
  unavailable: () => void): PdfViewStorage {
  const prefix = userDevicePreferenceKey('shuku:reader:pdf-view:v1', userId);
  const scope = [currentReaderServerIdentity(), currentAuthorizationVersion(userId), bookId, resourceId, assetId];
  const key = (revision: string) => prefix + ':' + JSON.stringify([...scope, revision]);
  return {
    load(revision) {
      try {
        const raw = localStorage.getItem(key(revision));
        return raw ? parsePdfView(JSON.parse(raw), revision) : null;
      } catch {
        unavailable();
        return null;
      }
    },
    save(revision, view) {
      try { localStorage.setItem(key(revision), JSON.stringify({ revision, ...view })); }
      catch { unavailable(); }
    }
  };
}
