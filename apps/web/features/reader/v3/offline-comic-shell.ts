import { withBasePath } from '../../../lib/base-path';
import { privateCacheName } from '../../../lib/pwa/private-cache-namespace';
import type { ComicVolume } from './original-publication/indexeddb-publication-storage';

const shellName = (namespace: string) => privateCacheName(namespace, 'offline-comic');
export const comicReaderPath = (id: string) => withBasePath('/reader/' + encodeURIComponent(id));

/** Pin just the production reader shell and its hashed JS/CSS. The worker
 * never receives page bytes, session cookies, passwords or API responses. */
export async function prepareComicShell(volume: ComicVolume, signal: AbortSignal) {
  if (process.env.NODE_ENV !== 'production' || !navigator.serviceWorker || !window.caches) return false;
  const registration = await navigator.serviceWorker.getRegistration();
  if (!registration?.active) return false;
  const cache = await caches.open(shellName(volume.owner.namespace));
  const resources = new Set<string>();
  const collect = (value: string) => {
    const url = new URL(value, location.href);
    if (url.origin === location.origin && url.pathname.startsWith(withBasePath('/_next/static/'))) {
      resources.add(url.href);
    }
  };
  const collectDocument = (doc: Document) => {
    // Read only the app shell's JavaScript and asset links. This document
    // never contains publication markup or the contents of reading frames.
    for (const script of doc.scripts) if (script.src) collect(script.src);
    for (const link of doc.getElementsByTagName('link')) if (link.href) collect(link.href);
  };
  collectDocument(document);
  performance.getEntriesByType('resource').forEach(entry => collect(entry.name));
  const documents = [];
  for (const path of [comicReaderPath(volume.resourceId), withBasePath('/offline')]) {
    const response = await fetch(path, {
      signal, cache: 'no-store', credentials: 'same-origin', redirect: 'error', headers: { Accept: 'text/html' }
    });
    if (!response.ok || !response.headers.get('content-type')?.includes('text/html')) {
      throw new Error('COMIC_SHELL_UNAVAILABLE');
    }
    collectDocument(new DOMParser().parseFromString(await response.clone().text(), 'text/html'));
    documents.push({ path, response });
  }
  for (const url of resources) {
    signal.throwIfAborted();
    if (await cache.match(url)) continue;
    const response = await fetch(url, { signal, cache: 'force-cache', credentials: 'same-origin' });
    if (!response.ok || response.redirected || response.headers.get('content-type')?.includes('text/html')) {
      throw new Error('COMIC_SHELL_UNAVAILABLE');
    }
    await cache.put(url, response);
  }
  for (const { path, response } of documents) {
    signal.throwIfAborted();
    await cache.put(path, response);
  }
  return true;
}

export async function cleanComicShell(volume: ComicVolume, remaining: ComicVolume[]) {
  if (!window.caches || remaining.some(item => item.resourceId === volume.resourceId)) return;
  const name = shellName(volume.owner.namespace);
  if (!remaining.length) {
    await caches.delete(name);
  } else if (await caches.has(name)) {
    await (await caches.open(name)).delete(comicReaderPath(volume.resourceId), { ignoreVary: true });
  }
}
