import assert from 'node:assert/strict';
import test from 'node:test';
import panels from '../../../../../../packages/reader-contracts/fixtures/comic-panels-v1.json';
import { detectComicPanels } from './comic-image-region';

test('comic panel gutters, irregular grids, RTL and fallback follow the mobile examples', () => {
  for (const { ink, background, rtl, expected } of panels) {
    const gray = new Uint8Array(100 * 100).fill(background);
    for (const [x, y, right, bottom] of ink) {
      for (let row = y; row < bottom; ++row) gray.fill(100, row * 100 + x, row * 100 + right);
    }
    assert.deepEqual(detectComicPanels(gray, 100, 100, rtl),
      expected.map(([left, top, right, bottom]) => ({ left: left / 100, top: top / 100, right: right / 100, bottom: bottom / 100 })));
  }
});
