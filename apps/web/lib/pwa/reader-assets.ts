import { withBasePath } from '../base-path';

/**
 * A newly installed service worker can miss the lazy navigator chunks requested
 * on the first page. Ask it to retain only same-origin build assets, including
 * the worker entry points used by this publication. Never send book URLs.
 */
export function watchReaderAssets(report: (ok: boolean) => void) {
  if (process.env.NODE_ENV !== 'production' || ['localhost', '127.0.0.1'].includes(location.hostname)) {
    report(true);
    return;
  }
  if (!('serviceWorker' in navigator)) {
    report(false);
    return;
  }
  const prefix = location.origin + withBasePath('/_next/static/');
  let result: MessagePort | undefined;
  const retain = () => {
    result?.close();
    const worker = navigator.serviceWorker.controller;
    if (!worker) return;
    const assets = performance.getEntriesByType('resource').map((entry) => entry.name)
      .filter((url) => url.startsWith(prefix) && /\.(css|js|wasm)(?:\?|$)/.test(url));
    const channel = new MessageChannel();
    result = channel.port1;
    result.onmessage = (event) => {
      channel.port1.close();
      if (result === channel.port1) report(event.data?.ok === true);
    };
    worker.postMessage({ type: 'RETAIN_READER_ASSETS', assets }, [channel.port2]);
  };
  navigator.serviceWorker.addEventListener('controllerchange', retain);
  window.addEventListener('online', retain);
  retain();
  return () => {
    result?.close();
    result = undefined;
    navigator.serviceWorker.removeEventListener('controllerchange', retain);
    window.removeEventListener('online', retain);
  };
}
