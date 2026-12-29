import { markTint, type ReaderNote, type TextAnchor } from '../notebook';
import type { SearchHit } from '../text-search';
import { pdfAnchorTarget, pdfDisplayRect, type PdfSheet, type PdfTextTarget } from './pdf-text';

type Layer = 'note' | 'match' | 'active' | 'focus' | 'speech';
type Mark = { target: PdfTextTarget; layer: Layer; note?: ReaderNote };

function drawMark(element: HTMLElement, layer: Layer, rotation: number, note?: ReaderNote) {
  if (note) {
    const tint = markTint[note.color];
    // The rectangle is axis-aligned in screen space. Its writing baseline still
    // follows the original page's bottom edge through all four orientations.
    const turn = rotation / 90;
    const vertical = turn % 2 !== 0;
    if (note.style === 'wavy') {
      const center = ['50% 0', '100% 50%', '50% 100%', '0 50%'][turn];
      const edge = ['bottom', 'left', 'top', 'right'][turn];
      const size = vertical ? '4px 9px repeat-y' : '9px 4px repeat-x';
      element.style.background = 'radial-gradient(' + (vertical ? '4px 5px' : '5px 4px') + ' at ' + center +
        ',transparent 47%,' + tint + ' 51% 72%,transparent 76%) ' + edge + ' / ' + size;
    } else if (note.style === 'underline') {
      const edge = ['borderBottom', 'borderLeft', 'borderTop', 'borderRight'] as const;
      element.style[edge[turn]] = '2px solid ' + tint;
    } else if (note.style === 'strike') {
      const size = vertical ? '2px 100%' : '100% 2px';
      element.style.background = 'linear-gradient(' + tint + ',' + tint + ') center / ' + size + ' no-repeat';
    } else element.style.background = tint + '60';
  } else if (layer === 'focus') element.style.outline = '2px solid #459d89';
  else if (layer === 'speech') element.style.background = '#26c49f66';
  else if (layer === 'active') {
    element.style.background = '#f07c3077';
    element.style.outline = '2px solid #f07c30';
  } else element.style.background = '#ebbd3959';
}

/** Decoration coordinates outlive a bitmap, never its page wrapper. */
export class PdfMarks {
  edition = '';
  onActivate?: (id: string) => void;
  private notes: ReaderNote[] = [];
  private hits: SearchHit[] = [];
  private selected?: SearchHit;
  private focus?: PdfTextTarget;
  private speech?: PdfTextTarget;
  private timer?: ReturnType<typeof setTimeout>;
  private layers = new Map<number, Mark[]>();
  private overlays = new WeakMap<HTMLElement, HTMLElement>();

  constructor(private readonly pages: () => Iterable<PdfSheet>, private readonly count: () => number) {}

  target(anchor: TextAnchor, expectedQuote?: string) {
    return pdfAnchorTarget(anchor, this.edition, this.count(), expectedQuote);
  }

  showNotes(notes: ReaderNote[]) {
    this.notes = notes;
    // A synced edit may invalidate the passage while its short preview is still visible.
    if (this.focus && !notes.some(note => this.target(note.anchor, note.quote)?.rects === this.focus?.rects)) {
      this.focus = undefined;
    }
    this.update();
  }
  showHits(hits: SearchHit[], selected?: SearchHit) {
    this.hits = hits;
    this.selected = selected;
    if (selected) this.focus = undefined;
    this.update();
  }
  showSpeech(target?: PdfTextTarget) {
    this.speech = target;
    this.update();
  }
  showFocus(target?: PdfTextTarget) {
    clearTimeout(this.timer);
    this.focus = target;
    this.update();
    if (target) this.timer = setTimeout(() => this.showFocus(), 2000);
  }

  clear() {
    clearTimeout(this.timer);
    this.notes = [];
    this.hits = [];
    this.selected = undefined;
    this.focus = undefined;
    this.speech = undefined;
    this.layers.clear();
    this.edition = '';
  }

  update() {
    this.layers.clear();
    const add = (mark: Mark) => {
      const page = mark.target.page;
      const marks = this.layers.get(page) ?? [];
      marks.push(mark);
      this.layers.set(page, marks);
    };
    for (const note of this.notes) {
      const target = this.target(note.anchor, note.quote);
      if (target) add({ target, note, layer: 'note' });
    }
    for (const hit of this.hits) {
      const target = this.target(hit.anchor, hit.quote);
      if (target) add({ target, layer: this.selected?.id === hit.id ? 'active' : 'match' });
    }
    if (this.focus) add({ target: this.focus, layer: 'focus' });
    if (this.speech) add({ target: this.speech, layer: 'speech' });
    for (const page of this.pages()) this.paint(page);
  }

  paint(sheet: PdfSheet) {
    const { wrapper, number, settings, cropBox } = sheet;
    this.overlays.get(wrapper)?.remove();
    this.overlays.delete(wrapper);
    const marks = this.layers.get(number);
    if (!marks?.length) return;
    const overlay = wrapper.ownerDocument.createElement('div');
    overlay.dataset.pdfMarks = 'true';
    Object.assign(overlay.style, { position: 'absolute', inset: 0, pointerEvents: 'none', zIndex: 2 });
    for (const { layer, note, target } of marks) {
      let first = true;
      for (const rect of target.rects) {
        const [l, t, r, b] = pdfDisplayRect(rect, cropBox, settings.rotation);
        if (l >= 1 || t >= 1 || r <= 0 || b <= 0) continue;
        const element = wrapper.ownerDocument.createElement('span');
        element.dataset.pdfMark = layer;
        Object.assign(element.style, { position: 'absolute', left: l * 100 + '%', top: t * 100 + '%',
          width: (r - l) * 100 + '%', height: (b - t) * 100 + '%' });
        drawMark(element, layer, settings.rotation, note);
        if (note) {
          element.dataset.pdfNote = note.id;
          if (first) {
            element.tabIndex = 0;
            element.setAttribute('role', 'button');
            element.setAttribute('aria-label', note.quote);
            element.addEventListener('keydown', (event) => {
              if (event.key !== 'Enter' && event.key !== ' ') return;
              event.preventDefault();
              event.stopPropagation();
              this.onActivate?.(note.id);
            });
          }
        }
        overlay.append(element);
        first = false;
      }
    }
    this.overlays.set(wrapper, overlay);
    wrapper.append(overlay);
  }

  // Leave the actual text layer selectable even over an existing annotation.
  // Hit testing uses the live CSS geometry, including transient pinch scaling.
  noteAt(sheet: PdfSheet, x: number, y: number) {
    const overlay = this.overlays.get(sheet.wrapper);
    if (!overlay || !this.onActivate) return;
    for (const element of overlay.querySelectorAll<HTMLElement>('[data-pdf-note]')) {
      const rect = element.getBoundingClientRect();
      if (x >= rect.left && x <= rect.right && y >= rect.top && y <= rect.bottom) return element.dataset.pdfNote;
    }
  }
}
