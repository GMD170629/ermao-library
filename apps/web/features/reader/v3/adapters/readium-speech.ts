import { Locator, LocatorLocations, LocatorText, type Publication } from '@readium/shared';
import type { ReaderPositionReport } from '@shuku/reader-core';
import { textElements } from './readium-text';
import { samePublicationResource } from './readium-navigation';
import type { SpeechPassage } from '../reader-speech';

import { readerElementVisible as visible, readerVisibleTextStart as visibleTextStart } from '@shuku/reader-core';

export function visibleSpeechSelector(doc: Document | null) {
  const start = visibleTextStart(doc);
  return start && { selector: start.selector, offset: start.offset };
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
    for await (const element of textElements(publication, link, signal, index === first ? anchor.selector : undefined)) {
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
