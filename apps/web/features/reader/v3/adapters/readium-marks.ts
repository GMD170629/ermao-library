import { DecorationLayout, DecorationWidth, type Decoration, type DecorationObserver, type DecorationStyle, type EpubNavigator } from '@readium/navigator';
import { Locator, LocatorLocations } from '@readium/shared';
import { markTint, type ReaderNote, type TextAnchor } from '../notebook';
import type { SearchHit } from '../text-search';
import { samePublicationResource } from './readium-navigation';

function markStyle(note: ReaderNote): DecorationStyle {
  const tint = markTint[note.color];
  if (note.style === 'wavy') {
    const wave = 'background:radial-gradient(5px 4px at 50% 0,transparent 47%,' + tint +
      ' 51% 72%,transparent 76%) 0 100% / 9px 4px repeat-x';
    return {
      type: 'template', layout: DecorationLayout.Boxes, width: DecorationWidth.Wrap,
      // The template is mounted in a shadow root. Inline style survives isolation,
      // while the stylesheet participates in Readium's decoration equality check.
      element: () => '<div style="' + wave + '"></div>',
      stylesheet: '.reader-wave-' + note.color + '{' + wave + '}'
    };
  }
  if (note.style === 'highlight') return { type: 'highlight', tint: tint + '60', enforceContrast: false };
  return { type: note.style === 'strike' ? 'strikethrough' : note.style, tint };
}

const userGroup = 'reader-notes';

export class ReadiumMarks {
  edition = '';
  private navigator?: EpubNavigator;
  private notes: ReaderNote[] = [];
  private hits: SearchHit[] = [];
  private selected?: SearchHit;
  private focusTimer?: number;
  private tapTimer?: number;
  private consumed = false;
  onActivate?: (id: string) => void;
  private readonly observer: DecorationObserver = {
    onDecorationActivated: ({ decoration }) => {
      if (!this.onActivate) return false;
      this.consumed = true;
      window.clearTimeout(this.tapTimer);
      this.onActivate(decoration.id);
      // The same tap can arrive *before* decoration_activated in Readium 2.8.
      // We consumed it above. Returning true would swallow the next unrelated tap.
      return false;
    }
  };
  bind(navigator?: EpubNavigator) {
    window.clearTimeout(this.tapTimer);
    window.clearTimeout(this.focusTimer);
    this.navigator?.unregisterDecorationObserver(this.observer);
    this.navigator = navigator;
    if (!navigator) return;
    navigator.registerDecorationObserver(userGroup, this.observer);
    this.showNotes(this.notes);
    this.showHits(this.hits, this.selected);
  }

  get hasMarks() {
    const href = this.navigator?.currentLocator?.href;
    return !!href && this.notes.some((note) => samePublicationResource(this.locator(note.anchor)?.href ?? '', href));
  }

  // SDK tap and decoration activation are delivered as separate frame messages.
  // A marked word must open its note without also turning a page.
  beginPointer() { this.consumed = false; }
  tap(run: () => void) {
    if (this.consumed) return;
    if (!this.hasMarks) { run(); return; }
    this.tapTimer = window.setTimeout(() => { if (!this.consumed) run(); }, 48);
  }

  locator(anchor: TextAnchor): Locator | null {
    if (!this.navigator || anchor.edition !== this.edition) return null;
    const order = this.navigator.publication.readingOrder.items;
    const href = anchor.locator.href;
    const link = (typeof href === 'string' && order.find((item) => samePublicationResource(item.href, href))) || order[anchor.spine];
    if (!link) return null;
    try {
      const location = Locator.deserialize(anchor.locator);
      if (!location) return null;
      const locations = location.locations;
      // Generated reading-order URLs differ across SDKs. Preserve the quoted text
      // and its context even when the originating document's selector is local.
      const same = samePublicationResource(location.href, link.href);
      return new Locator({
        ...location, href: link.href, type: link.type ?? location.type,
        locations: same ? locations : new LocatorLocations({ progression: locations.progression })
      });
    } catch { return null; }
  }

  showNotes(notes: ReaderNote[]) {
    this.notes = notes;
    const items = notes.flatMap((note): Decoration[] => {
      const locator = this.locator(note.anchor);
      return locator ? [{ id: note.id, locator, style: markStyle(note) }] : [];
    });
    this.navigator?.applyDecorations(items, userGroup);
  }

  showHits(hits: SearchHit[], selected?: SearchHit) {
    this.hits = hits;
    this.selected = selected;
    const items = hits.flatMap((hit): Decoration[] => {
      const locator = this.locator(hit.anchor);
      return locator ? [{ id: hit.id, locator, style: { type: 'highlight', tint: '#ebbd3959', enforceContrast: false } }] : [];
    });
    this.navigator?.applyDecorations(items, 'reader-search');
    const locator = selected && this.locator(selected.anchor);
    this.navigator?.applyDecorations(locator ? [
      { id: 'active', locator, style: { type: 'highlightUnderline', tint: '#f07c30', expand: 1 } }
    ] : [], 'reader-current-match');
  }

  focus(locator: Locator) {
    window.clearTimeout(this.focusTimer);
    this.navigator?.applyDecorations([{ id: 'focus', locator, style: { type: 'outline', tint: '#459d89', expand: 1 } }], 'reader-focus');
    this.focusTimer = window.setTimeout(() => this.navigator?.applyDecorations([], 'reader-focus'), 2000);
  }
}
