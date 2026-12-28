import type { ComicRequest } from '../comic-request';
import { COMIC_RESOURCE_CHANGED } from './comic-model';
import { normalizeLocale } from '../../../../i18n/config';
import { translateMessage } from '../../../../i18n/messages';

export function addPageIssueAction(
  element: HTMLElement, titles: { book: string; volume: string } | undefined, page: number, error: () => string
) {
  if (!titles) return;
  const document = element.ownerDocument;
  const locale = normalizeLocale(document.documentElement.lang);
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'mx-auto block min-h-11 px-2 text-sm underline underline-offset-4';
  button.textContent = translateMessage(locale, '复制错误信息');
  button.addEventListener('click', async () => {
    const details = [titles.book, titles.volume, translateMessage(locale, '第 {value0} 页', { value0: page + 1 }), error()].join(' · ');
    try {
      await navigator.clipboard.writeText(details);
      button.textContent = translateMessage(locale, '已复制错误信息');
    } catch {
      const text = document.createElement('textarea');
      text.readOnly = true;
      text.value = details;
      text.className = 'block w-full select-text bg-transparent text-sm';
      text.setAttribute('aria-label', translateMessage(locale, '请手动复制错误信息'));
      button.replaceWith(text);
      text.focus();
      text.select();
    }
  });
  element.append(button);
}

/** Keep the actual variant delivered by the server with the image, including a
 * data-saver request which fell back to the original. The saved page always
 * comes from the original source, independently of presentation filters. */
const pending = new WeakMap<HTMLImageElement, AbortController>();
const payloads = new WeakMap<HTMLImageElement, Blob>();

export function releaseComicImage(image?: HTMLImageElement | null) {
  if (!image) return;
  pending.get(image)?.abort();
  pending.delete(image);
  payloads.delete(image);
  if (image.src?.startsWith('blob:') && image.dataset.comicRequest !== image.src) URL.revokeObjectURL(image.src);
  if (!image.complete) image.removeAttribute?.('src');
}

export async function fetchComicImage(
  url: string, signal: AbortSignal, priority: 'high' | 'low', image?: HTMLImageElement, request: ComicRequest = fetch
) {
  const response = await request(url, { signal, credentials: 'same-origin', priority });
  signal.throwIfAborted();
  if (image) image.dataset.comicStatus = String(response.status);
  if (!response.ok) throw new Error(response.status === 412 ? COMIC_RESOURCE_CHANGED : 'COMIC_PAGE_UNAVAILABLE');
  const revision = new URL(url, image?.ownerDocument.baseURI ?? document.baseURI).searchParams.get('revision');
  const delivered = response.headers.get('X-Comic-Revision');
  if (revision && delivered && revision !== delivered) {
    if (image) image.dataset.comicStatus = '412';
    throw new Error(COMIC_RESOURCE_CHANGED);
  }
  const blob = await response.blob();
  signal.throwIfAborted();
  if (!blob.size) throw new Error('COMIC_EMPTY_PAGE');
  return { blob, variant: response.headers.get('X-Comic-Image-Variant') };
}

export function loadComicImage(image: HTMLImageElement, url: string, priority: 'high' | 'low', request?: ComicRequest) {
  image.fetchPriority = priority;
  image.style.filter = 'var(--comic-image-filter, none)';
  if (image.dataset.comicRequest === url) return;
  image.dataset.comicRequest = url;
  if (url.startsWith('blob:') || ((!request || request.direct?.()) && !url.includes('imageVariant=data-saver'))) {
    image.dataset.comicVariant = 'original';
    image.src = url;
    return;
  }
  const controller = new AbortController();
  pending.set(image, controller);
  const { signal } = controller;
  void (async () => {
    try {
      const { blob, variant } = await fetchComicImage(url, signal, priority, image, request);
      if (signal.aborted) return;
      const original = variant === 'original' || !url.includes('imageVariant=data-saver');
      image.dataset.comicVariant = original ? 'original' : 'data-saver';
      const objectUrl = URL.createObjectURL(blob);
      if (original) payloads.set(image, blob);
      else image.addEventListener('load', () => URL.revokeObjectURL(objectUrl), { once: true });
      image.addEventListener('error', () => URL.revokeObjectURL(objectUrl), { once: true });
      image.src = objectUrl;
    } catch {
      if (!signal.aborted) image.dispatchEvent(new Event('error'));
    } finally {
      if (pending.get(image) === controller) pending.delete(image);
    }
  })();
}

export function originalComicPayload(image: HTMLImageElement | undefined) {
  return image && payloads.get(image);
}
