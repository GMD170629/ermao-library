import { HTMLResourceContentIterator, Locator, LocatorLocations, LocatorText, TextElement,
  type Link, type Publication, type Resource } from '@readium/shared';
import { readerAnchorElements, type ReaderNavigationEntry, type ReaderPositionReport } from '@shuku/reader-core';
import { hrefFragment, samePublicationResource } from './readium-navigation';
import { chaptersForResource } from './readium-chapter-selection';
import { textMatcher, type SearchHit, type SearchOptions } from '../text-search';

export async function* textElements(
  publication: Publication, link: Link, signal: AbortSignal, selector?: string, inspect?: (doc: Document) => void
) {
  const resource = publication.get(link);
  try {
    const base = new Locator({
      href: link.href, type: link.type ?? 'application/xhtml+xml',
      locations: new LocatorLocations({ otherLocations: selector ? new Map([['cssSelector', selector]]) : undefined })
    });
    // Only compound chapters need document order. Tap into the SDK's single resource read.
    const input: Resource = !inspect ? resource : {
      link: () => resource.link(), length: () => resource.length(), read: (range) => resource.read(range),
      readAsJSON: () => resource.readAsJSON(), readAsXML: () => resource.readAsXML(), close: () => resource.close(),
      async readAsString() {
        const html = await resource.readAsString();
        signal.throwIfAborted();
        if (html) inspect(new DOMParser().parseFromString(html, base.type as DOMParserSupportedType));
        return html;
      }
    };
    const iterator = new HTMLResourceContentIterator(input, base);
    while (!signal.aborted && await iterator.hasNext()) {
      if (signal.aborted) return;
      const element = iterator.next();
      if (element instanceof TextElement && element.text?.trim()) yield { text: element.text, locator: element.locator };
    }
  } finally { resource.close(); }
}

function chapterResolver(doc: Document, chapters: ReaderNavigationEntry[]) {
  const starts = readerAnchorElements(doc, chapters.map((item) => hrefFragment(item.href ?? '').slice(1)));
  let chapter = chapters.find((item) => !hrefFragment(item.href ?? '')) ?? chapters[0];
  let next = 0;
  return (selector: unknown) => {
    const element = typeof selector === 'string' ? doc.querySelector(selector) : null;
    if (element) {
      while (next < starts.length) {
        const start = starts[next]!;
        if (element !== start.node && !(start.node.compareDocumentPosition(element) & Node.DOCUMENT_POSITION_FOLLOWING)) break;
        chapter = chapters[start.index];
        next++;
      }
    }
    return chapter;
  };
}

export async function* searchPublication(
  publication: Publication, edition: string, navigation: ReaderNavigationEntry[], lengths: readonly number[],
  current: ReaderPositionReport | null, options: SearchOptions, signal: AbortSignal
): AsyncGenerator<SearchHit[]> {
  const match = textMatcher(options);
  const here = current?.presentation.chapter;
  const href = current?.presentation.currentHref;
  let hits: SearchHit[] = [];
  let startTime = performance.now();
  for (const [spine, link] of publication.readingOrder.items.entries()) {
    if (signal.aborted) return;
    if (options.chapterOnly && (!href || !samePublicationResource(href, link.href))) continue;
    const chapters = chaptersForResource(navigation, link.href);
    let resolve = (_selector: unknown) => chapters[0];
    const inspect = chapters.length > 1 ? (doc: Document) => { resolve = chapterResolver(doc, chapters); } : undefined;
    let offset = 0;
    for await (const element of textElements(publication, link, signal, undefined, inspect)) {
      const text = element.text;
      const chapter = resolve(element.locator.locations.otherLocations?.get('cssSelector'));
      const included = !options.chapterOnly || !here?.href || !chapter?.href || here.href === chapter.href;
      if (included) for (const { start, end, quote } of match(text)) {
        const before = text.slice(Math.max(0, start - 48), start);
        const after = text.slice(end, end + 48);
        const locator = new Locator({
          ...element.locator,
          locations: new LocatorLocations({
            ...element.locator.locations,
            progression: lengths[spine] ? Math.min(1, (offset + start) / lengths[spine]) : undefined
          }),
          text: new LocatorText({ highlight: quote, before: before || undefined, after: after || undefined })
        });
        hits.push({
          id: spine + '-' + (offset + start), chapterKey: chapter?.href ?? link.href, chapter: chapter?.label || link.title || '',
          before, quote, after, anchor: { edition, spine, offset: start, locator: locator.serialize() }
        });
        if (hits.length === 48) {
          yield hits;
          hits = [];
          await new Promise((resume) => setTimeout(resume, 0));
          if (signal.aborted) return;
          startTime = performance.now();
        }
      }
      offset += text.length;
      if (performance.now() - startTime > 14) {
        if (hits.length) { yield hits; hits = []; }
        await new Promise((resume) => setTimeout(resume, 0));
        startTime = performance.now();
      }
    }
    if (hits.length) { yield hits; hits = []; }
  }
}
