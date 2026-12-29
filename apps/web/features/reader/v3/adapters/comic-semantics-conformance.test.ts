import assert from 'node:assert/strict';
import test from 'node:test';
import fixture from '../../../../../../packages/reader-contracts/fixtures/comic-reader-semantics-v1.json';
import presentation from '../../../../../../packages/reader-contracts/fixtures/comic-presentation-v1.json';
import panels from '../../../../../../packages/reader-contracts/fixtures/comic-panels-v1.json';
import { detectPanels, panelAt } from '../../../../generated/comic-panels.mjs';
import { comicScrollPosition } from './comic-continuous';
import { comicSliceRegion, detectComicMargins } from './comic-image-region';
import {
  comicAdjacentSpreadPage,
  comicDisplayLayout,
  comicCacheWindow,
  comicNormalizePage,
  comicOrderedPages,
  comicPageForProgress,
  comicPagePercent,
  comicPreloadWindow,
  comicSpreadPages,
  comicVisualPages,
  type ComicPairingPolicy
} from './comic-model';

test('panel detection and spread order match the mobile fixtures', () => {
  for (const { size = 100, ink, background, rtl, spreadRtl, expected } of panels) {
    const gray = new Int8Array(size * size).fill(background);
    for (const [left, top, right, bottom] of ink) {
      for (let y = top; y < bottom; y++) gray.fill(100, y * size + left, y * size + right);
    }
    assert.deepEqual([...detectPanels(gray, size, size, rtl, spreadRtl ?? null, 0)], expected.flat().map(n => n / size));
  }
});

test('interrupted slanted gutters, saved centres and framed insets survive the JS bridge', () => {
  const gray = Int8Array.from({ length: 512 * 512 }, (_, i) => {
    const x = i % 512, y = Math.floor(i / 512), line = 232 + Math.floor(x / 9);
    if (y >= line && y <= line + 15 && (x < 180 || x > 265)) return 255;
    return y > line + 16 && x >= 256 && x <= 262 ? 255 : 93;
  });
  const regions = detectPanels(gray, 512, 512, true, null, 0.72);
  assert.equal(regions.length, 12);
  assert.equal(panelAt(regions, 0.8, 0.8), 1);
  assert.equal(panelAt(regions, 0.2, 0.8), 2);
  assert.equal(panelAt(Float64Array.of(0, 0, 1, 1, 0.7, 0.2, 0.9, 0.4), 0.8, 0.3), 1);
  assert.equal(panelAt(Float64Array.of(0, 0, 1, 0.93, 0, 0.84, 1, 1), 0.5, 0.92), 1);
});

test('presentation units, trim bounds and reading lines match the mobile client contract', () => {
  assert.equal(presentation.schemaVersion, 1);
  for (const sample of presentation.layouts) {
    assert.ok(sample.flow === 'paginated' || sample.flow === 'scrolled');
    const { units, firstUnit } = comicDisplayLayout(comicOrderedPages(sample.count), {
      flow: sample.flow,
      spreadMode: fixtureSpreadMode(sample.mode),
      direction: fixtureDirection(sample.direction),
      coverSingle: sample.cover,
      widePageMode: sample.wideMode === 'whole' ? 'whole' : fixtureDirection(sample.wideMode)
    }, new Set(sample.wide), new Set(sample.singles));
    assert.deepEqual(units.map((unit) => unit.visualPages), sample.visual, sample.id);
    assert.deepEqual(units.map((unit) => unit.slice), sample.slices, sample.id);
    for (let page = 0; page < sample.count; page++) {
      assert.equal(firstUnit[page], sample.visual.findIndex((pages) => pages.includes(page)), sample.id);
    }
  }
  for (const { rows, slice, expected } of presentation.margins) {
    assert.ok(slice === 'whole' || slice === 'left' || slice === 'right');
    const gray = Uint8Array.from(Array.from(rows.join(''), (pixel) => pixel === '.' ? 255 : pixel === '#' ? 0 : 120));
    const area = comicSliceRegion(detectComicMargins(gray, rows[0].length, rows.length), slice);
    assert.deepEqual([area.left, area.top, area.right, area.bottom], expected);
  }
  for (const sample of presentation.lines) {
    const line = comicScrollPosition(sample.top, sample.height, sample.viewport);
    assert.equal(line.withinPage, sample.offset);
    assert.ok(Math.abs(line.progress(sample.page, sample.count) - sample.progress) < 1e-9);
    for (const direction of [-1, 1] as const) {
      const actual = line.step(direction);
      const expected = direction === 1 ? sample.next : sample.previous;
      if (expected === null) assert.equal(actual, null);
      else assert.ok(actual !== null && Math.abs(actual - expected) < 1e-9);
    }
  }
});

function fixtureSpreadMode(value: string): 'single' | 'double' {
  if (value === 'single' || value === 'double') return value;
  throw new Error(`Unsupported comic spread fixture value: ${value}`);
}

function fixtureDirection(value: string): 'ltr' | 'rtl' {
  if (value === 'ltr' || value === 'rtl') return value;
  throw new Error(`Unsupported comic direction fixture value: ${value}`);
}

test('Web comic semantics conform to the canonical cross-client fixture', () => {
  assert.equal(fixture.schemaVersion, 1);
  for (const scenario of fixture.cases) {
    const pages = comicOrderedPages(scenario.pageCount);
    const mode = scenario.preferences.flow === 'paginated'
      ? fixtureSpreadMode(scenario.preferences.spreadMode)
      : 'single';
    const pairing: ComicPairingPolicy = scenario.preferences.coverSingle
      ? 'cover-single'
      : 'paired-from-first';
    const anchor = comicNormalizePage(pages, scenario.currentPageIndex, mode, pairing);
    const previous = comicAdjacentSpreadPage(pages, anchor, mode, -1, pairing);
    const next = comicAdjacentSpreadPage(pages, anchor, mode, 1, pairing);
    const effectivePageWidth = scenario.viewport.wide
      ? Math.min(scenario.preferences.pageWidth, scenario.viewport.width)
      : scenario.viewport.width;
    const pageGap = scenario.preferences.flow === 'paginated' && mode === 'double'
      ? scenario.preferences.pageGap
      : 0;

    assert.equal(mode, scenario.expected.spreadMode, `${scenario.id}: spread mode`);
    assert.equal(pairing, scenario.expected.pairingPolicy, `${scenario.id}: pairing`);
    assert.equal(scenario.currentPageIndex, scenario.expected.currentPageIndex, `${scenario.id}: current page`);
    assert.equal(anchor, scenario.expected.anchorPageIndex, `${scenario.id}: anchor`);
    assert.deepEqual(comicSpreadPages(pages, anchor, mode, pairing), scenario.expected.logicalPageIndices, `${scenario.id}: logical pages`);
    assert.deepEqual(
      comicVisualPages(pages, anchor, mode, fixtureDirection(scenario.preferences.direction), pairing),
      scenario.expected.visualPageIndices,
      `${scenario.id}: visual pages`
    );
    assert.equal(previous === anchor ? null : previous, scenario.expected.previousAnchor, `${scenario.id}: previous`);
    assert.equal(next === anchor ? null : next, scenario.expected.nextAnchor, `${scenario.id}: next`);
    assert.ok(
      Math.abs(comicPagePercent(anchor, pages, mode, pairing) / 100 - scenario.expected.progress) < 1e-9,
      `${scenario.id}: progress`
    );
    assert.deepEqual(comicCacheWindow(pages, anchor, mode, pairing), scenario.expected.cachePageIndices, `${scenario.id}: cache`);
    assert.deepEqual(comicPreloadWindow(pages, anchor, mode, pairing), scenario.expected.preloadPageIndices, `${scenario.id}: preload`);
    assert.equal(effectivePageWidth, scenario.expected.effectivePageWidth, `${scenario.id}: effective width`);
    assert.equal(pageGap, scenario.expected.pageGap, `${scenario.id}: gap`);
    const effectiveImageFit = scenario.preferences.flow === 'scrolled' ? 'width' : scenario.preferences.imageFit;
    assert.equal(effectiveImageFit, scenario.expected.effectiveImageFit, `${scenario.id}: effective image fit`);
    assert.equal(
      scenario.preferences.pageTurnAnimation === 'slide' && !('reducedMotion' in scenario && scenario.reducedMotion),
      scenario.expected.animatePageTurn,
      `${scenario.id}: animation`
    );
  }
});

test('Web progress rounding conforms to the canonical cross-client fixture', () => {
  for (const scenario of fixture.progressCases) {
    assert.equal(
      comicPageForProgress(scenario.progression, comicOrderedPages(scenario.pageCount)),
      scenario.pageIndex
    );
  }
});
