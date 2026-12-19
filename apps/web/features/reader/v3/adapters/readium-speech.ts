import { HTMLResourceContentIterator, Locator, LocatorLocations, LocatorText, TextElement, type Publication } from '@readium/shared';
import type { ReaderPositionReport } from '@shuku/reader-core';
import { samePublicationResource } from './readium-navigation';
import type { SpeechPassage } from '../reader-speech';

function visible(element: Element) {
  const view = element.ownerDocument.defaultView;
  return view && view.getComputedStyle(element).visibility === 'visible'
    && Array.from(element.getClientRects()).some((rect) =>
      rect.width > 0 && rect.height > 0 && rect.right > 0 && rect.bottom > 0
      && rect.left < view.innerWidth && rect.top < view.innerHeight);
}

// Retained Readium frames overlap. Only inspect the navigator's active document.
export function visibleSpeechSelector(doc: Document | null) {
  if (!doc?.body || doc.body.dataset.shukuResourceError) return null;
  const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT);
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    const parent = node.parentElement;
    if (!parent || !node.textContent?.trim() || parent.closest('script,style,rt,[hidden],[aria-hidden=true]')) continue;
    const range = doc.createRange();
    range.selectNodeContents(node);
    const view = doc.defaultView;
    if (!view || !Array.from(range.getClientRects()).some((rect) => rect.width && rect.height &&
      rect.bottom > 0 && rect.right > 0 && rect.top < view.innerHeight && rect.left < view.innerWidth)) continue;
    const block = parent.closest('p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,td,th,div,section,body');
    if (!block || !visible(block)) continue;
    range.selectNodeContents(doc.body);
    range.setEndBefore(block);
    const offset = block === doc.body ? 0 : range.toString().length;
    const path: string[] = [];
    for (let current: Element | null = block; current && current !== doc.body; current = current.parentElement) {
      if (current.id && doc.getElementById(current.id) === current) {
        return { selector: ['#' + CSS.escape(current.id), ...path].join(' > '), offset };
      }
      let index = 1;
      for (let prev = current.previousElementSibling; prev; prev = prev.previousElementSibling) {
        if (prev.localName === current.localName) index++;
      }
      path.unshift(current.localName + ':nth-of-type(' + index + ')');
    }
    return { selector: ['body', ...path].join(' > '), offset };
  }
  return null;
}

export async function* speechPassages(
  publication: Publication, start: Locator, anchor: ReturnType<typeof visibleSpeechSelector>, lengths: readonly number[],
  report: (locator: Locator) => ReaderPositionReport, signal: AbortSignal
): AsyncGenerator<SpeechPassage> {
  if (!anchor) return;
  const links = publication.readingOrder.items;
  const first = links.findIndex((link) => samePublicationResource(link.href, start.href));
  if (first < 0) return;
  const segmenter = typeof Intl.Segmenter === 'function' ? new Intl.Segmenter(undefined, { granularity: 'sentence' }) : null;
  for (const [index, link] of links.entries()) {
    if (signal.aborted) return;
    if (index < first) continue;
    let offset = index === first ? anchor.offset : 0;
    const length = lengths[index];
    const resource = publication.get(link);
    try {
      const base = new Locator({
        href: link.href, type: link.type ?? 'application/xhtml+xml',
        locations: new LocatorLocations({ otherLocations: index === first ? new Map([['cssSelector', anchor.selector]]) : undefined })
      });
      const iterator = new HTMLResourceContentIterator(resource, base);
      while (!signal.aborted && await iterator.hasNext()) {
        if (signal.aborted) return;
        const element = iterator.next();
        if (!(element instanceof TextElement) || !element.text?.trim()) continue;
        const text = element.text;
        const sentences = segmenter?.segment(text) ?? [{ segment: text, index: 0 }];
        for (const sentence of sentences) {
          const part = sentence.segment.trim();
          if (!part) continue;
          const after = sentence.index + sentence.segment.length;
          const locator = new Locator({
            ...element.locator,
            locations: new LocatorLocations({
              ...element.locator.locations,
              progression: length ? Math.min(1, (offset + sentence.index) / length) : undefined
            }),
            text: new LocatorText({
              highlight: part,
              before: text.slice(Math.max(0, sentence.index - 50), sentence.index) || element.locator.text?.before,
              after: text.slice(after, after + 50) || element.locator.text?.after
            })
          });
          yield { text: part, position: report(locator), language: publication.metadata.languages?.[0] };
        }
        offset += text.length;
      }
    } finally {
      resource.close();
    }
  }
}

export function speechElement(document: Document | null, locator: Locator) {
  const selector: unknown = locator.locations.otherLocations?.get('cssSelector');
  return document && typeof selector === 'string' ? document.querySelector(selector) : null;
}

export function highlightSpeech(element: Element) {
  const previous = element.getAttribute('style');
  const view = element.ownerDocument.defaultView;
  if (!view || !(element instanceof view.HTMLElement)) return;
  const style = element.style;
  const color = style.getPropertyValue('background-color');
  const priority = style.getPropertyPriority('background-color');
  style.setProperty('background-color', 'rgba(255, 192, 32, 0.35)', 'important');
  return () => {
    style.setProperty('background-color', color, priority);
    if (previous === null && style.length === 0) element.removeAttribute('style');
  };
}

export { visible as speechElementVisible };
