import { withBasePath } from '../../../lib/base-path';
import { currentAuthorizationVersion, currentUserId } from '../../../lib/user-preferences';
import { privateCacheNamespace } from '../../../lib/pwa/private-cache-namespace';
import { emitReaderDebug } from '../../../lib/reader/debug';
import { ReaderBootstrapError, fetchReaderBootstrap, type ReaderBootstrap } from './api';
import { portablePageType, type ComicRequest } from './comic-request';
import { COMIC_RESOURCE_CHANGED } from './adapters/comic-model';
import { fetchComicImage } from './adapters/comic-page-image';
import { cleanComicShell, prepareComicShell } from './offline-comic-shell';
import type { ComicBytes, ComicVolume } from './original-publication/indexeddb-publication-storage';
import { originalPublicationStorage as storage } from './original-publication/publication-storage-runtime';

type State = Readonly<{
  saved?: ComicVolume;
  busy?: 'preparing' | 'removing';
  count: number;
  total: number;
  bytes: number;
  message?: 'failed' | 'changed' | 'storage' | 'removed' | 'https';
}>;

const encoder = new TextEncoder();
const random = (n: number) => crypto.getRandomValues(new Uint8Array(n));

// The volume password and key live only for this opening of the reader.
async function volumeKey(password: string | undefined, salt?: Uint8Array<ArrayBuffer>) {
  if (!salt) return;
  if (!password) throw new ReaderBootstrapError('COMIC_PASSWORD_REQUIRED', 'COMIC_PASSWORD_REQUIRED');
  const key = await crypto.subtle.importKey('raw', encoder.encode(password), 'PBKDF2', false, ['deriveKey']);
  return crypto.subtle.deriveKey(
    { name: 'PBKDF2', hash: 'SHA-256', salt, iterations: 600000 }, key,
    { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']
  );
}

async function seal(bytes: ArrayBuffer, key?: CryptoKey): Promise<ComicBytes> {
  if (!key) return { bytes };
  const iv = random(12);
  return { iv, bytes: await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, key, bytes) };
}

async function unseal(value: ComicBytes, key?: CryptoKey) {
  if (!value.iv && !key) return value.bytes;
  if (!value.iv || !key) throw new Error('COMIC_CACHE_INVALID');
  return crypto.subtle.decrypt({ name: 'AES-GCM', iv: value.iv }, key, value.bytes);
}

async function verifyDisplay(blob: Blob, signal: AbortSignal) {
  const image = new Image();
  const url = URL.createObjectURL(blob);
  const cancel = () => { image.removeAttribute('src'); };
  signal.addEventListener('abort', cancel, { once: true });
  try {
    image.src = url;
    await image.decode();
    signal.throwIfAborted();
    if (!image.naturalWidth || !image.naturalHeight) throw new Error('COMIC_EMPTY_PAGE');
  } finally {
    signal.removeEventListener('abort', cancel);
    URL.revokeObjectURL(url);
  }
}

export async function savedComics(resourceId?: string) {
  const owner = await storage.currentSession();
  if (!owner) return [];
  const user = currentUserId();
  if (user && owner.namespace !== privateCacheNamespace(user, currentAuthorizationVersion(user))) return [];
  return storage.comics(owner, resourceId);
}

export async function removeSavedComic(volume: ComicVolume) {
  await storage.removeComic(volume);
  await cleanComicShell(volume, await storage.comics(volume.owner));
}

export class OfflineComic {
  private state: State;
  readonly #password?: string;
  private key?: CryptoKey;
  private active?: AbortController;
  private readonly observers = new Set<() => void>();
  readonly request: ComicRequest;
  private readonly template: string;

  constructor(private readonly book: ReaderBootstrap, password?: string, saved?: ComicVolume, key?: CryptoKey) {
    if (book.source.kind !== 'comic') throw new Error('COMIC_SOURCE_INVALID');
    this.#password = password;
    this.template = book.source.comicPageUrlTemplate;
    this.state = { count: 0, total: book.pages.length, bytes: 0, saved };
    this.key = key;
    this.request = (url, init) => this.load(url, init);
    this.request.direct = () => !book.comicRequest && !this.state.saved;
  }

  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.observers.add(listener);
    return () => { this.observers.delete(listener); };
  };

  private change(patch: Partial<State>) {
    this.state = { ...this.state, ...patch };
    this.observers.forEach(listener => listener());
  }

  private async load(url: string, init: RequestInit) {
    const saved = this.state.saved;
    const target = new URL(url, document.baseURI);
    const index = Number(target.pathname.split('/').at(-1));
    if (saved && Number.isSafeInteger(index) && index >= 0 && index < saved.pages
      && target.origin === location.origin && target.pathname === new URL(this.template.replace('{pageIndex}', String(index)), document.baseURI).pathname
      && target.searchParams.get('revision') === saved.revision) {
      const { page } = await storage.comicData(saved, index + 1);
      init.signal?.throwIfAborted();
      if (!page) throw new Error('COMIC_CACHE_INVALID');
      const raw = page.original && target.searchParams.get('portable') !== 'true';
      const bytes = await unseal(raw && page.original ? page.original : page.display, this.key);
      init.signal?.throwIfAborted();
      return new Response(bytes, { headers: {
        'Content-Type': raw ? this.book.pages[index].mimeType ?? page.type : page.type,
        'X-Comic-Image-Variant': 'original', 'X-Comic-Revision': saved.revision
      } });
    }
    return (this.book.comicRequest ?? fetch)(url, init);
  }

  cancel = () => { this.active?.abort(); };

  remove = async () => {
    const saved = this.state.saved;
    if (this.state.busy || !saved) return;
    this.change({ busy: 'removing', message: undefined });
    try {
      await removeSavedComic(saved);
      this.key = undefined;
      this.change({ saved: undefined, busy: undefined, message: 'removed' });
    } catch {
      this.change({ busy: undefined, message: 'storage' });
    }
  };

  prepare = async () => {
    const book = this.book;
    if (this.state.busy || !book.comicRevision) return;
    if (this.#password && !crypto.subtle) return this.change({ message: 'https' });
    const controller = new AbortController();
    this.active = controller;
    const { signal } = controller;
    this.change({ busy: 'preparing', message: undefined, count: 0, bytes: 0 });
    let staged: ComicVolume | undefined;
    try {
      const owner = await storage.session(privateCacheNamespace(book.userId, currentAuthorizationVersion(book.userId)));
      const salt = this.#password ? random(16) : undefined;
      const key = await volumeKey(this.#password, salt);
      signal.throwIfAborted();
      staged = await storage.startComic({
        owner, salt, resourceId: book.resource.id, revision: book.comicRevision, pages: book.pages.length,
        title: Array.from(new Set([book.book.title, book.resource.title].filter(Boolean))).join(' · ')
      });
      for (const page of book.pages) {
        signal.throwIfAborted();
        if (page.safetyError) throw new Error(page.safetyError.code);
        const index = page.pageIndex;
        const url = this.template.replace('{pageIndex}', String(index)) + '?' +
          new URLSearchParams({ revision: staged.revision, imageVariant: 'original' });
        const modern = portablePageType(page.mimeType);
        const read = async (target: string) => {
          const { blob, variant } = await fetchComicImage(target, signal, 'low', undefined, book.comicRequest);
          if (variant === 'data-saver') throw new Error('COMIC_ORIGINAL_UNAVAILABLE');
          return blob;
        };
        const blob = await read(modern ? url + '&portable=true' : url);
        await verifyDisplay(blob, signal);
        const display = await seal(await blob.arrayBuffer(), key);
        const original = modern ? await seal(await (await read(url)).arrayBuffer(), key) : undefined;
        const bytes = await storage.appendComic(staged, index, { type: blob.type, display, original }, signal);
        this.change({ count: index + 1, bytes });
      }
      const coldStart = await prepareComicShell(staged, signal);
      const snapshot = await seal(encoder.encode(JSON.stringify(book)).buffer, key);
      const saved = await storage.publishComic(staged, snapshot, coldStart, signal);
      this.key = key;
      this.change({ saved, message: undefined });
    } catch (error) {
      if (staged) {
        try {
          await storage.removeComic(staged, true);
          await cleanComicShell(staged, await storage.comics(staged.owner));
        } catch {
          emitReaderDebug('warning', 'COMIC_DOWNLOAD_CLEANUP_FAILED');
        }
      }
      if (!signal.aborted) this.change({ message: error instanceof Error && error.message === COMIC_RESOURCE_CHANGED
        ? 'changed' : error instanceof DOMException && error.name === 'QuotaExceededError' ? 'storage' : 'failed' });
    } finally {
      if (this.active === controller) this.active = undefined;
      this.change({ busy: undefined });
    }
  };
}

async function loadOffline(resourceId: string, password?: string) {
  const [saved] = await savedComics(resourceId);
  if (!saved) return null;
  const { snapshot } = await storage.comicData(saved, 0);
  if (!snapshot) return null;
  const key = await volumeKey(password, saved.salt);
  const bytes = await unseal(snapshot, key).catch(error => {
    if (key && error instanceof DOMException && error.name === 'OperationError') {
      throw new ReaderBootstrapError('COMIC_PASSWORD_INVALID', 'COMIC_PASSWORD_INVALID');
    }
    throw error;
  });
  const book = JSON.parse(new TextDecoder().decode(bytes)) as ReaderBootstrap;
  const path = withBasePath('/api/reader/v5/resources/' + encodeURIComponent(resourceId) + '/comic/');
  const authVersion = Number(saved.owner.namespace.split('-').at(-1));
  if (book?.schemaVersion !== 5 || book.readerType !== 'comic' || book.source?.kind !== 'comic'
    || book.resource?.id !== resourceId || book.source.resourceId !== resourceId || book.comicRevision !== saved.revision
    || !Array.isArray(book.pages) || book.pages.length !== saved.pages || !book.userId
    || privateCacheNamespace(book.userId, authVersion) !== saved.owner.namespace
    || book.source.comicPageUrlTemplate !== path + 'pages/{pageIndex}'
    || book.source.comicManifestUrl !== path + 'manifest') throw new Error('COMIC_CACHE_INVALID');
  return attach({ ...book, offlineCopy: true }, password, saved, key);
}

function attach(book: ReaderBootstrap, password?: string, saved?: ComicVolume, key?: CryptoKey): ReaderBootstrap {
  const offlineComic = new OfflineComic(book, password, saved, key);
  return { ...book, offlineComic, comicRequest: offlineComic.request };
}

export async function openReaderVolume(resourceId: string, signal: AbortSignal, password?: string) {
  let book: ReaderBootstrap;
  try {
    book = await fetchReaderBootstrap(resourceId, signal, password);
  } catch (error) {
    signal.throwIfAborted();
    if (error instanceof TypeError) {
      const local = await loadOffline(resourceId, password);
      signal.throwIfAborted();
      if (local) return local;
    }
    throw error;
  }
  if (book.readerType !== 'comic') return book;
  const namespace = privateCacheNamespace(book.userId, currentAuthorizationVersion(book.userId));
  try {
    const owner = await storage.session(namespace);
    const [saved] = await storage.comics(owner, resourceId);
    signal.throwIfAborted();
    if (saved?.revision === book.comicRevision && saved.pages === book.pages.length) {
      return attach(book, password, saved, await volumeKey(password, saved.salt));
    }
    if (saved) await removeSavedComic(saved);
  } catch {
    signal.throwIfAborted();
    emitReaderDebug('warning', 'COMIC_LOCAL_COPY_UNAVAILABLE');
  }
  return attach(book, password);
}
