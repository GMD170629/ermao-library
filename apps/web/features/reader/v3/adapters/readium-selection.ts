import { Locator, LocatorLocations, LocatorText } from '@readium/shared';
import { readerBookmarkQuote, readerSelectedQuote } from '@shuku/reader-core';
import type { SelectionExcerpt } from '../text-search';

function quoteLocator(current: Locator, selector: string, before: string, quote: string, after: string) {
  return new Locator({
    href: current.href, type: current.type, title: current.title,
    locations: new LocatorLocations({
      progression: current.locations.progression,
      otherLocations: new Map([['cssSelector', selector]])
    }),
    text: new LocatorText({ highlight: quote, before: before.slice(-48) || undefined, after: after.slice(0, 48) || undefined })
  });
}

export function selectedExcerpt(doc: Document, current: Locator, edition: string, spine: number, chapter: string): SelectionExcerpt | null {
  const frame = doc.defaultView?.frameElement?.getBoundingClientRect();
  const captured = readerSelectedQuote(doc);
  if (!frame || !captured || spine < 0) return null;
  const { selector, before, highlight: quote, after, offset } = captured;
  const locator = quoteLocator(current, selector, before, quote, after);
  const bounds = doc.getSelection()!.getRangeAt(0).getBoundingClientRect();
  return {
    quote, chapter, anchor: { edition, spine, offset, locator: locator.serialize() },
    rect: { left: bounds.left + frame.left, top: bounds.top + frame.top, right: bounds.right + frame.left, bottom: bounds.bottom + frame.top }
  };
}

export function bookmarkSentence(doc: Document | null, current: Locator) {
  const captured = readerBookmarkQuote(doc);
  return captured ? quoteLocator(current, captured.selector, captured.before, captured.highlight, captured.after) : null;
}
