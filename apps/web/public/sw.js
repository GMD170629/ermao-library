const FRONTEND_RESOURCE_VERSION = '1.10.0';
const VERSION = `shuku-pwa-v${FRONTEND_RESOURCE_VERSION}`;
const SHELL_CACHE = `${VERSION}-app-shell`;
const STATIC_CACHE = `${VERSION}-static`;
const PRIVATE_CACHE_PREFIX = 'shuku-pwa-private-v1-';
const FRONTEND_RESOURCE_CACHE_PATTERN = /^shuku-pwa-v\d+\.\d+\.\d+-(?:app-shell|static)$/;
let privateCacheNamespace = '';
const BASE_PATH = new URL(self.registration.scope).pathname.replace(/\/$/, '');
const CACHE_LIMITS = {
  [STATIC_CACHE]: 96,
  cover: 160,
  api: 80
};
function withBasePath(pathname) {
  if (!BASE_PATH || !pathname.startsWith('/')) return pathname;
  if (pathname === BASE_PATH || pathname.startsWith(`${BASE_PATH}/`)) return pathname;
  return `${BASE_PATH}${pathname}`;
}

function withoutBasePath(pathname) {
  if (!BASE_PATH) return pathname;
  if (pathname === BASE_PATH) return '/';
  return pathname.startsWith(`${BASE_PATH}/`) ? pathname.slice(BASE_PATH.length) : pathname;
}

const SHELL_URLS = [
  '/offline',
  '/images/reader-quote-art-v1.jpg',
  '/vendor/chapter-core/artifact-manifest.json',
  '/vendor/chapter-core/ermao-chapters.mjs',
  '/vendor/chapter-core/ermao-chapters.wasm',
  '/vendor/mobi-core/artifact-manifest.json',
  '/vendor/mobi-core/ermao-mobi.mjs',
  '/vendor/mobi-core/ermao-mobi.wasm',
  '/login',
  '/setup',
  '/favicon.ico',
  '/favicon-16x16.png',
  '/favicon-32x32.png',
  '/mstile-144x144.png',
  '/apple-touch-icon-120x120.png',
  '/apple-touch-icon-152x152.png',
  '/apple-touch-icon-167x167.png',
  '/apple-touch-icon-180x180.png',
  '/apple-touch-icon.png',
  '/apple-touch-icon-precomposed.png',
  '/icons/icon-192.png',
  '/icons/icon-512.png',
  '/icons/maskable-512.png'
].map(withBasePath);
function safeCacheNamespacePart(value) {
  return String(value ?? '').replace(/[^a-zA-Z0-9._-]/g, '_').slice(0, 160);
}

function privateCacheName(kind) {
  return privateCacheNamespace ? `${PRIVATE_CACHE_PREFIX}${privateCacheNamespace}-${kind}` : '';
}

function obsoletePrivateCacheNames(cacheNames, nextNamespace) {
  const currentPrefix = `${PRIVATE_CACHE_PREFIX}${nextNamespace}-`;
  return cacheNames.filter((cacheName) => cacheName.startsWith(PRIVATE_CACHE_PREFIX) && !cacheName.startsWith(currentPrefix));
}

function debugLog(level, message, details) {
  self.clients.matchAll({ includeUncontrolled: true, type: 'window' })
    .then((clients) => {
      clients.forEach((client) => {
        client.postMessage({
          type: 'PWA_DEBUG_LOG',
          payload: {
            level,
            source: 'service-worker',
            message,
            details,
            time: new Date().toISOString()
          }
        });
      });
    })
    .catch(() => undefined);
}

function isSameOrigin(url) {
  return url.origin === self.location.origin;
}

function isLocalDevelopmentHost(hostname) {
  return hostname === 'localhost' || hostname === '127.0.0.1';
}

function isSensitiveApi(pathname) {
  pathname = withoutBasePath(pathname);
  return pathname.startsWith('/api/auth/')
    || pathname === '/api/auth/me'
    || pathname.includes('/permissions')
    || pathname.includes('/token');
}

function isFrontendResourceCache(cacheName) {
  return FRONTEND_RESOURCE_CACHE_PATTERN.test(cacheName);
}

function isLargeReaderPayload(pathname) {
  pathname = withoutBasePath(pathname);
  return /\/api\/assets\/[^/]+(?:\/(stream|audio))?$/.test(pathname)
    || /\/api\/audio\/[^/]+/.test(pathname)
    || /\/api\/resources\/[^/]+\/pages\/[^/]+$/.test(pathname)
    || /\.(cbz|zip|cbr|rar|cb7|7z|epub|pdf|m4b|m4a|mp3|aac|ogg|opus|flac|wav)$/i.test(pathname);
}

function isStaticAsset(pathname) {
  pathname = withoutBasePath(pathname);
  return pathname.startsWith('/_next/static/')
    || pathname.startsWith('/icons/')
    || /\.(css|js|svg|wasm)$/i.test(pathname);
}

function isReaderFont(pathname) {
  pathname = withoutBasePath(pathname);
  return pathname.startsWith('/fonts/reader/') || /\.(woff2?|ttf|otf)$/i.test(pathname);
}

function isCoverRequest(pathname) {
  pathname = withoutBasePath(pathname);
  return /\/api\/books\/[^/]+(?:\/source-nodes\/[^/]+)?\/cover(\/|$)/.test(pathname)
    || /\/api\/resources\/[^/]+\/cover(\/|$)/.test(pathname);
}

function shouldBypass(request) {
  const url = new URL(request.url);
  if (request.method !== 'GET' || request.headers.has('Range') || request.cache === 'no-store') return true;
  if (!isSameOrigin(url)) return true;
  // Development chunks keep stable URLs while their contents change. Any
  // service-worker cache on localhost can therefore make a normal reload run
  // an old reader bundle and make source fixes appear to have no effect.
  if (isLocalDevelopmentHost(url.hostname)) return true;
  if (isSensitiveApi(url.pathname)) return true;
  if (withoutBasePath(url.pathname) === '/api/app-config') return true;
  if (withoutBasePath(url.pathname).startsWith('/api/reader/')) return true;
  if (isLargeReaderPayload(url.pathname)) return true;
  if (isReaderFont(url.pathname)) return true;
  return false;
}

function offlineApiResponse() {
  return new Response(JSON.stringify({ ok: false, error: { code: 'OFFLINE', message: '当前网络不可用' } }), {
    status: 503,
    headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' }
  });
}

async function trimCache(cacheName, kind) {
  const limit = CACHE_LIMITS[kind] ?? CACHE_LIMITS[cacheName];
  if (!limit) return;
  const cache = await caches.open(cacheName);
  const keys = await cache.keys();
  if (keys.length <= limit) return;
  await Promise.all(keys.slice(0, keys.length - limit).map((request) => cache.delete(request)));
}

async function cacheFirst(request, cacheName) {
  const cache = await caches.open(cacheName);
  const cached = await cache.match(request);
  if (cached) return cached;
  const response = await fetch(request);
  if (response.ok) {
    await cache.put(request, response.clone());
    if (cacheName === STATIC_CACHE) await trimCache(cacheName, 'static');
  }
  return response;
}

// Only explicitly pinned reader shells may be used for a cold start.
// Publication bytes stay in the account-scoped reader database.
async function preparedComicShell(url) {
  const path = withoutBasePath(url.pathname);
  const asset = path.startsWith('/_next/static/');
  const reader = /^\/reader\/[^/]+\/?$/.test(path);
  const names = privateCacheNamespace
    ? [privateCacheName('offline-comic')]
    : (await caches.keys()).filter(name => name.startsWith(PRIVATE_CACHE_PREFIX) && name.endsWith('-offline-comic'));
  for (const name of names) {
    if (!await caches.has(name)) continue;
    const cache = await caches.open(name);
    const key = asset ? url.href : reader ? url.pathname.replace(/\/$/, '') : withBasePath('/offline');
    const response = await cache.match(key, { ignoreVary: true });
    if (response) return response;
    if (reader) {
      const offline = await cache.match(withBasePath('/offline'), { ignoreVary: true });
      if (offline) return offline;
    }
  }
  return null;
}

async function networkFirstPage(request) {
  const cache = await caches.open(SHELL_CACHE);
  try {
    return await fetch(request);
  } catch {
    const url = new URL(request.url);
    const comic = await preparedComicShell(url);
    if (comic) return comic;
    const path = withoutBasePath(url.pathname);
    if (request.mode === 'navigate' && path.startsWith('/reader/')) {
      // Hydrate the public shell under its own pathname. AppShell renders a
      // different login gate on protected reader URLs, even when offline.
      const fallback = new URL(withBasePath('/offline'), url.origin);
      fallback.search = url.search;
      fallback.searchParams.set('reader', decodeURIComponent(path.slice('/reader/'.length)));
      return Response.redirect(fallback.href);
    }
    return (await cache.match(request)) || (await cache.match(url.pathname)) || (await cache.match(withBasePath('/offline'))) || Response.error();
  }
}

async function networkFirstApi(request) {
  const cacheName = privateCacheName('api');
  if (!cacheName) return fetch(request).catch(() => offlineApiResponse());
  const cache = await caches.open(cacheName);
  try {
    const response = await fetch(request);
    if (response.ok) {
      const url = new URL(request.url);
      if (!isSensitiveApi(url.pathname) && !isLargeReaderPayload(url.pathname)) {
        await cache.put(request, response.clone());
        await trimCache(cacheName, 'api');
      }
    }
    return response;
  } catch {
    return (await cache.match(request)) || offlineApiResponse();
  }
}

async function loadCover(request, cacheName) {
  const refreshRequest = new Request(request, { cache: 'no-cache' });
  const version = new URL(request.url).searchParams.get('v');
  if (!cacheName || !version?.trim()) return fetch(refreshRequest);
  const cache = await caches.open(cacheName);
  const cached = await cache.match(request);
  if (cached && cached.headers.get('X-Shuku-Cover-Fallback') !== '1') return cached;
  const response = await fetch(refreshRequest);
  if (response.ok && response.headers.get('X-Shuku-Cover-Fallback') !== '1') {
    await cache.put(request, response.clone());
    await trimCache(cacheName, 'cover');
  } else {
    await cache.delete(request);
  }
  return response;
}

async function clearPrivateCaches() {
  const keys = await caches.keys();
  await Promise.all(keys
    .filter((cacheName) => cacheName.startsWith(PRIVATE_CACHE_PREFIX))
    .map((cacheName) => caches.delete(cacheName)));
}

async function clearOldFrontendResourceCaches() {
  const keys = await caches.keys();
  await Promise.all(keys
    .filter((cacheName) => isFrontendResourceCache(cacheName) && cacheName !== SHELL_CACHE && cacheName !== STATIC_CACHE)
    .map((cacheName) => caches.delete(cacheName)));
}

async function clearObsoleteReaderBodies() {
  const names = await caches.keys();
  for (const name of names.filter((name) => name.startsWith('shuku-pwa-'))) {
    const cache = await caches.open(name);
    for (const request of await cache.keys()) {
      const pathname = new URL(request.url).pathname;
      if (withoutBasePath(pathname).startsWith('/api/reader/') || isLargeReaderPayload(pathname)) {
        await cache.delete(request);
      }
    }
  }
}

// The offline route is a public, data-free entry point. Hydration needs its
// own hashed chunks even when the user reached Reader by client navigation.
async function cacheShell(cache) {
  await cache.addAll(SHELL_URLS);
  const offline = await cache.match(withBasePath('/offline'));
  if (!offline) return;
  const html = await offline.text();
  const assets = new Set();
  for (const match of html.matchAll(/(?:src|href)="([^"]+)"/g)) {
    const url = new URL(match[1].replaceAll('&amp;', '&'), self.location.origin);
    if (isSameOrigin(url) && withoutBasePath(url.pathname).startsWith('/_next/static/')
        && /\.(css|js)$/.test(url.pathname)) assets.add(url.href);
  }
  await cache.addAll([...assets]);
}

self.addEventListener('install', (event) => {
  debugLog('info', 'install', VERSION);
  if (isLocalDevelopmentHost(self.location.hostname)) {
    event.waitUntil(self.skipWaiting());
    return;
  }
  event.waitUntil(
    caches.open(SHELL_CACHE)
      .then(cacheShell)
      .then(() => {
        debugLog('info', 'shell cached', SHELL_URLS.length);
      })
      .catch((error) => {
        debugLog('error', 'install failed', error?.message || String(error));
        throw error;
      })
  );
});

self.addEventListener('activate', (event) => {
  debugLog('info', 'activate', VERSION);
  event.waitUntil(
    clearOldFrontendResourceCaches()
      .then(clearObsoleteReaderBodies)
      .then(() => self.clients.claim())
      .then(() => debugLog('info', 'clients claimed', VERSION))
      .catch((error) => {
        debugLog('error', 'activate failed', error?.message || String(error));
        throw error;
      })
  );
});

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);
  // A local production install keeps the existing network-only behavior
  // while connected. Its explicit offline copy also works on localhost.
  if (event.request.method === 'GET' && isSameOrigin(url) && isLocalDevelopmentHost(url.hostname)
    && (event.request.mode === 'navigate' || withoutBasePath(url.pathname).startsWith('/_next/static/'))) {
    event.respondWith(fetch(event.request).catch(async () => await preparedComicShell(url) || Response.error()));
    return;
  }
  if (shouldBypass(event.request)) return;
  if (SHELL_URLS.includes(url.pathname) && (withoutBasePath(url.pathname).startsWith('/vendor/') ||
      withoutBasePath(url.pathname) === '/images/reader-quote-art-v1.jpg')) {
    event.respondWith(cacheFirst(event.request, SHELL_CACHE));
    return;
  }
  if (isStaticAsset(url.pathname)) {
    event.respondWith(caches.open(SHELL_CACHE).then((shell) => shell.match(event.request))
      .then((cached) => cached || cacheFirst(event.request, STATIC_CACHE))
      .catch(async () => await preparedComicShell(url) || Response.error()));
    return;
  }
  if (isCoverRequest(url.pathname)) {
    event.respondWith(loadCover(event.request, privateCacheName('cover')));
    return;
  }
  if (withoutBasePath(url.pathname).startsWith('/api/')) {
    event.respondWith(networkFirstApi(event.request));
    return;
  }
  if (event.request.mode === 'navigate' || event.request.headers.get('accept')?.includes('text/html')) {
    event.respondWith(networkFirstPage(event.request));
  }
});

async function retainReaderAssets(paths) {
  const shell = await caches.open(SHELL_CACHE);
  const loaded = await caches.open(STATIC_CACHE);
  const assets = new Set();
  for (const value of paths) {
    const url = new URL(value, self.location.origin);
    if (isSameOrigin(url) && url.pathname.startsWith(withBasePath('/_next/static/'))
        && /\.(css|js|wasm)$/.test(url.pathname)) assets.add(url.href);
  }
  await Promise.all([...assets].map(async (asset) => {
    if (await shell.match(asset)) return;
    const response = await loaded.match(asset);
    if (response) await shell.put(asset, response);
    else await shell.add(asset);
  }));
  return assets.size > 0 && Boolean(await shell.match(withBasePath('/offline')));
}

self.addEventListener('message', (event) => {
  if (event.data?.type === 'RETAIN_READER_ASSETS' && Array.isArray(event.data.assets)) {
    event.waitUntil(retainReaderAssets(event.data.assets).then(
      (ok) => event.ports[0]?.postMessage({ ok }),
      () => event.ports[0]?.postMessage({ ok: false })
    ));
    return;
  }
  if (event.data?.type === 'GET_FRONTEND_RESOURCE_VERSION') {
    event.ports[0]?.postMessage({ version: FRONTEND_RESOURCE_VERSION });
  }
  if (event.data?.type === 'PURGE_FRONTEND_RESOURCES_AND_ACTIVATE') {
    debugLog('info', 'forced frontend resource purge requested');
    event.waitUntil(
      clearOldFrontendResourceCaches()
        .then(() => {
          event.ports[0]?.postMessage({ ok: true });
          return self.skipWaiting();
        })
    );
  }
  if (event.data?.type === 'SKIP_WAITING') {
    debugLog('info', 'skip waiting requested');
    self.skipWaiting();
  }
  if (event.data?.type === 'CLEAR_PRIVATE_CACHES') {
    debugLog('info', 'clear private caches requested');
    privateCacheNamespace = '';
    event.waitUntil(clearPrivateCaches().then(() => debugLog('info', 'private caches cleared')));
  }
  if (event.data?.type === 'SET_PRIVATE_CACHE_NAMESPACE') {
    const nextNamespace = safeCacheNamespacePart(event.data.namespace);
    if (nextNamespace && nextNamespace !== privateCacheNamespace) {
      privateCacheNamespace = nextNamespace;
      event.waitUntil(
        caches.keys()
          .then((keys) => Promise.all(
            obsoletePrivateCacheNames(keys, nextNamespace)
              .map((cacheName) => caches.delete(cacheName))
          ))
          .then(() => debugLog('info', 'private cache namespace updated', nextNamespace))
      );
    }
  }
});
