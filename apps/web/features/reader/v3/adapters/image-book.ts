import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import type { Publication } from '@readium/shared';
import type { ReaderPositionReport } from '@shuku/reader-core';
import type { ReaderBootstrap, ReaderPage } from '../api';
import type { ComicRequest } from '../comic-request';

export const IMAGE_BOOK_TEMPLATE = 'ermao-image:/pages/{pageIndex}';

export type ImageBook = {
  pages: ReaderPage[];
  request: ComicRequest;
  revision: string;
  release: () => void;
};

// Inspect the existing sanitized, local publication only on demand. Only object
// URLs owned by this publication can become comic pages, including lazy MOBI assets.
export async function imageBookPages(
  publication: Publication, assets: ReadonlyMap<string, string>, signal: AbortSignal,
  chapterHrefs?: ReadonlyMap<string, string>
): Promise<Omit<ImageBook, 'release'> | null> {
  const images: string[] = [];
  const pages: ReaderPage[] = [];
  const parser = new DOMParser();
  const decoder = new TextDecoder();
  for (const chapter of publication.readingOrder.items) {
    signal.throwIfAborted();
    const resource = publication.get(chapter);
    try {
      const document = parser.parseFromString(decoder.decode(await resource.read()), 'application/xml');
      signal.throwIfAborted();
      const body = document.querySelector('body') ?? document.documentElement;
      body.querySelectorAll('style, script, title, desc, head').forEach((node) => node.remove());
      if (document.querySelector('parsererror') || body.textContent?.replace(/[\s\u200b\ufeff]/gu, '')) return null;
      const illustrations = body.querySelectorAll('img, image');
      for (const [ordinal, image] of illustrations.entries()) {
        const url = image.getAttribute('src') ?? image.getAttribute('href') ?? image.getAttribute('xlink:href');
        const type = url && assets.get(url);
        if (!url || !type?.startsWith('image/')) return null;
        pages.push({
          pageIndex: images.length, resourceHref: chapterHrefs?.get(chapter.href) ?? chapter.href,
          chapterHref: chapter.href, chapterProgression: ordinal / illustrations.length, title: null,
          mimeType: type, width: null, height: null, size: null
        });
        images.push(url);
      }
    } finally {
      resource.close();
    }
  }
  if (!pages.length) return null;
  const revision = 'sha256:' + bytesToHex(sha256(new TextEncoder().encode(JSON.stringify(pages))));
  const request: ComicRequest = (url, init) => {
    const match = /^ermao-image:\/pages\/(\d+)(?:\?|$)/u.exec(url);
    const src = match && images[Number(match[1])];
    if (!src) throw new Error('READER_COMIC_PROTOCOL_INVALID');
    return fetch(src, { signal: init.signal });
  };
  return { pages, request, revision };
}

export function imageBookLayout(
  original: ReaderBootstrap, book: ImageBook | null, position: ReaderPositionReport | null
): ReaderBootstrap {
  const base = { ...original, requestedChapterKey: undefined, initialLocation: null, initialPosition: position };
  if (!book) return base;
  const resource = { ...original.resource, readerType: 'comic' as const, pageCount: book.pages.length };
  return {
    ...base, resource, availableResources: [resource], readerType: 'comic',
    source: { ...original.source, totalPages: book.pages.length },
    pages: book.pages, comicRevision: book.revision, comicRequest: book.request
  };
}
