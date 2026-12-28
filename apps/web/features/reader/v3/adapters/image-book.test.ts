import assert from 'node:assert/strict';
import test from 'node:test';
import type { ReaderPositionReport } from '@shuku/reader-core';
import sample from '../../../../../../packages/reader-contracts/fixtures/comic-image-books-v1.json';
import { comicPageOffset, comicPageResolver, imageChapterLocator } from './comic-locator';

const pages = sample.readingOrder.map((resourceHref, pageIndex) => ({
  pageIndex, resourceHref, chapterHref: resourceHref === 'part00001.html' ? 'mobi/resource-1.xhtml' : resourceHref,
  mimeType: 'image/png', title: null, size: null, width: null, height: null
}));
const resolvePage = comicPageResolver(pages);

function report(href: string, type: string, position: number, progression: number): ReaderPositionReport {
  return {
    locator: { href, type, locations: { position, progression } },
    presentation: { displayPercent: 0, totalProgression: 0, currentHref: href, chapter: null, page: null, playback: null }
  };
}

test('image books disambiguate repeated spine links and restore the same image across Web and native layouts', () => {
  for (const page of sample.pages) {
    const position = report(page.href, 'image/png', page.position, 0.42);
    assert.deepEqual(resolvePage(position), {
      pageIndex: page.index, bookmarkId: 'comic:position:' + pages[page.index].resourceHref + ':' + page.index
    });
    assert.equal(comicPageOffset(position), 0.42);
    const { resourceHref, chapterHref } = pages[page.index];
    const siblings = pages.filter(item => item.resourceHref === resourceHref);
    const chapterProgression = siblings.indexOf(pages[page.index]) / siblings.length;
    const chapter = { ...position, locator: imageChapterLocator({
      ...position.locator, href: chapterHref, locations: { progression: 0.42, chapterProgression }
    }) };
    assert.equal(chapter.locator.href, chapterHref);
    assert.equal(chapter.locator.type, 'application/xhtml+xml');
    assert.equal(resolvePage(chapter)?.pageIndex, page.index);
  }
  for (const chapter of sample.chapters) {
    const position = report(chapter.href, 'application/xhtml+xml', 2, chapter.progression);
    assert.equal(resolvePage(position)?.pageIndex, chapter.index);
    assert.equal(comicPageOffset(position), 0);
  }
});
