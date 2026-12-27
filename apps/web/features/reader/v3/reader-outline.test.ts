import { strict as assert } from 'node:assert';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { ReaderOutline, type ReaderOutlineEntry } from '@shuku/reader-core';

test('chapter search respects authored numbering, grouping, folds and real navigation order', () => {
  const fixture: { entries: ReaderOutlineEntry[]; cases: Array<{query: string; visible: number[]}> } =
    JSON.parse(readFileSync(new URL('../../../../../packages/reader-contracts/fixtures/reader-outline-v1.json', import.meta.url), 'utf8'));
  const outline = new ReaderOutline(fixture.entries);
  assert.deepEqual(outline.ancestors(7), ['4', '5']);
  assert.deepEqual(outline.visible('', new Set(['5'])), [0, 1, 2, 3, 4, 5]);
  for (const row of fixture.cases) assert.deepEqual(outline.visible(row.query, outline.branches), row.visible, row.query);
});

test('ordinal in a long directory ignores section headings', () => {
  const outline = new ReaderOutline(Array.from({ length: 12000 }, (_, index) =>
    ({ title: 'Section', id: String(index), depth: index % 3 ? 1 : 0, navigable: index % 3 !== 0 })));
  assert.deepEqual(outline.visible('第八千章', outline.branches), [11999]);
  assert.equal(outline.visible('', outline.branches).length, 4000);
});
