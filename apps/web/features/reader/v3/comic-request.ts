/** This function belongs to a single open volume. It is never persisted. */
export type ComicRequest = ((url: string, init: RequestInit) => Promise<Response>) & {
  direct?: () => boolean;
};

export function unlockedComicRequest(manifestUrl: string, password: string): ComicRequest {
  const manifest = new URL(manifestUrl, location.href);
  const pages = manifest.pathname.slice(0, manifest.pathname.lastIndexOf('/') + 1) + 'pages/';
  const value = btoa(Array.from(new TextEncoder().encode(password), byte => String.fromCharCode(byte)).join(''));
  return (url, init) => {
    const target = new URL(url, location.href);
    if (target.origin !== location.origin ||
      (target.pathname !== manifest.pathname && !target.pathname.startsWith(pages))) {
      throw new Error('READER_COMIC_PROTOCOL_INVALID');
    }
    const headers = new Headers(init.headers);
    headers.set('X-Comic-Password', value);
    return fetch(url, { ...init, headers, redirect: 'error', cache: 'no-store' });
  };
}

export function portablePageType(type?: string | null) {
  return type === 'image/avif' || type === 'image/heic' || type === 'image/heif';
}

export function comicPageUrl(template: string, page: number, imageVariant: string, revision: string, retry = 0) {
  const parameters = new URLSearchParams({ imageVariant, revision });
  if (retry > 0) parameters.set('retry', String(retry));
  return template.replace('{pageIndex}', encodeURIComponent(String(page))) + '?' + parameters;
}
