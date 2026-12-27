import { readerAnchorElements, visibleReaderAnchor, type ReaderNavigationEntry } from '@shuku/reader-core';
import { bareHref, hrefFragment } from './readium-navigation';

type Chapter = ReaderNavigationEntry;
type ChapterIndex = Map<string, Chapter[]>;
const indexes = new WeakMap<readonly Chapter[], ChapterIndex>();
const anchors = new WeakMap<Document, { chapters: Chapter[]; items: ReturnType<typeof readerAnchorElements> }>();

function key(href: string) {
  try {
    const url = new URL(bareHref(href), 'https://readium.invalid/');
    return url.pathname + url.search;
  } catch { return bareHref(href); }
}

export function fragmentId(href: string) {
  const id = hrefFragment(href).slice(1);
  try { return decodeURIComponent(id); } catch { return id; }
}

export function chaptersForResource(entries: readonly Chapter[], href: string) {
  let index = indexes.get(entries);
  if (!index) {
    const grouped: ChapterIndex = new Map();
    const visit = (entry: Chapter) => {
      if (entry.href) {
        const id = key(entry.href);
        const group = grouped.get(id) ?? [];
        group.push(entry);
        grouped.set(id, group);
      }
      entry.children?.forEach(visit);
    };
    entries.forEach(visit);
    index = grouped;
    indexes.set(entries, index);
  }
  return index.get(key(href)) ?? [];
}

// Some Readium callbacks only carry the resource progression. Inspect the active
// frame's authored IDs for the display label without changing its Locator or DOM.
function visibleAnchor(doc: Document, chapters: Chapter[], requested?: string) {
  let sorted = anchors.get(doc);
  if (!sorted || sorted.chapters !== chapters) {
    const items = readerAnchorElements(doc, chapters.map((chapter) => hrefFragment(chapter.href ?? '').slice(1)));
    sorted = { chapters, items };
    anchors.set(doc, sorted);
  }
  return chapters[visibleReaderAnchor(doc, sorted.items, requested)] ?? null;
}

export function currentReadiumChapter(
  entries: readonly Chapter[], href: string, fragments: readonly string[],
  selector?: unknown, document?: Document | null, requested?: string
): Chapter | null {
  const group = chaptersForResource(entries, href);
  if (group.length < 2) return group[0] ?? null;
  const ids = new Set([fragmentId(href), ...fragments.map((fragment) => fragment.replace(/^#/, ''))].filter(Boolean));
  if (typeof selector === 'string' && selector.startsWith('#')) ids.add(selector.slice(1).split(' > ')[0]!);
  const exact = group.filter((entry) => ids.has(fragmentId(entry.href!)));
  if (exact.length === 1) return exact[0]!;
  return document && !exact.length ? visibleAnchor(document, group, requested) : null;
}
