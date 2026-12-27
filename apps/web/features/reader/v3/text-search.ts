import type { TextExcerpt } from './notebook';

export type SearchOptions = {
  keyword: string;
  chapterOnly: boolean;
  caseSensitive: boolean;
  exact: boolean;
};
export type SearchHit = TextExcerpt & { id: string; before: string; after: string; chapterKey: string };
export type SelectionExcerpt = TextExcerpt & { rect: { left: number; right: number; top: number; bottom: number } };

// Fold for matching only. Readium needs the original characters and UTF-16 offsets,
// including decomposed accents and surrogate pairs, for an exact TextQuoteAnchor.
export function textMatcher({ keyword, exact, caseSensitive }: Pick<SearchOptions, 'keyword' | 'exact' | 'caseSensitive'>) {
  function fold(word: string) {
    const normalized = exact ? word.normalize('NFC') : word.normalize('NFD').replace(/\p{M}/gu, '');
    return caseSensitive ? normalized : normalized.toLowerCase();
  }
  const query = fold(keyword.trim());
  return function* matches(text: string) {
    if (!query) return;
    const folded = fold(text);
    let offsets: number[] | undefined;
    if (folded.length !== text.length) {
      offsets = [];
      for (const part of text.matchAll(/\P{M}\p{M}*|\p{M}+/gu)) {
        for (let n = 0; n < fold(part[0]).length; n++) offsets.push(part.index!);
      }
      offsets.push(text.length);
    }
    for (let at = folded.indexOf(query); at !== -1; at = folded.indexOf(query, at + query.length)) {
      const start = offsets?.[at] ?? at;
      const end = offsets?.[at + query.length] ?? at + query.length;
      if (end > start) yield { start, end, quote: text.slice(start, end) };
    }
  };
}
