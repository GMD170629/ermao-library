import { readFile } from 'node:fs/promises';
import { expect, test, type CDPSession, type Page } from '@playwright/test';
import { READER_PDF_STRIP, READER_SCROLL_VIEWPORT_FRACTION } from '@shuku/reader-core';
import { installPdfReader, mixedPdfSample, pdfSample } from './fixtures/pdf-reader';
import { checkSharedReadingControls, installSpeechEngine, withStandaloneReader } from './reader-controls';

test.use({ viewport: { width: 390, height: 844 } });
let sample: Buffer;

test.beforeAll(async ({ browser }) => {
  const print = await browser.newPage();
  try {
    sample = await pdfSample(print);
  } finally {
    await print.close();
  }
});

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const paper = (page: Page) => page.locator('.shuku-pdf-page').first();

async function expectPage(page: Page, number: number) {
  await expect(paper(page)).toHaveAttribute('data-page-number', String(number));
  await expect(paper(page).locator('.textLayer span').first()).toHaveText('Chapter ' + number);
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
}

async function reveal(page: Page) {
  if (!await button(page, '笔记').isVisible()) await page.mouse.click(195, 422);
  await expect(button(page, '笔记')).toBeVisible();
}

test('PDF shared reading controls route custom input', async ({ page }) => {
  await installPdfReader(page, sample, 1);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 1);
  await reveal(page);
  await checkSharedReadingControls(page);
});

test('PDF toolbar keeps desktop dimensions and the same controls on narrow screens', async ({ page }) => {
  await installSpeechEngine(page, true);
  await installPdfReader(page, sample, 1);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 1);
  await reveal(page);
  const toolbar = page.locator('[data-reader-top-bar]');
  for (const [width, barWidth, barHeight] of [[390, 366, 52], [1440, 1024, 48], [900, 860, 48]]) {
    await page.setViewportSize({ width, height: 844 });
    await expect(toolbar).toBeVisible();
    await expect(toolbar).toHaveCSS('width', barWidth + 'px');
    await expect(toolbar).toHaveCSS('height', barHeight + 'px');
    expect((await toolbar.boundingBox())?.x).toBe((width - barWidth) / 2);
    await expectPdfToolbar(page);
  }
});

test('PDF recognizes an Android bookmark and preserves its ID through rename, deletion and undo', async ({ page }) => {
  const state = await installPdfReader(page, sample);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  await reveal(page);
  await button(page, '笔记').click();
  await expect(button(page, '移除当前位置书签')).toBeVisible();
  await button(page, '重命名书签').click();
  await page.getByLabel('书签名称', { exact: true }).fill('测评手册');
  await button(page, '保存').click();
  const saved = () => state.bookmarks.map(({ id, label }) => [id, label]);
  await expect.poll(saved).toEqual([['pdf:position:1', '测评手册']]);
  const search = page.getByLabel('搜索书签名称或页码', { exact: true });
  const matches = page.getByRole('button', { name: /跳转到书签/ });
  await search.fill('3');
  await expect(matches).toHaveCount(0);
  await search.fill('2');
  await expect(matches).toHaveCount(1);
  await search.fill('测评');
  await expect(matches).toHaveCount(1);
  await button(page, '移除当前位置书签').click();
  await expect.poll(saved).toEqual([]);
  await button(page, '撤销').click();
  await expect.poll(saved).toEqual([['pdf:position:1', '测评手册']]);
  await expect(button(page, '移除当前位置书签')).toBeVisible();
});

test('PDF syncs offline bookmark changes after reconnect in the browser and standalone window', async (
  { context, baseURL, page }, testInfo
) => {
  const verify = async (reader: Page) => {
    const state = await installPdfReader(reader, sample);
    await reader.goto('/reader/pdf-resource');
    await expectPage(reader, 2);
    await reveal(reader);
    await button(reader, '笔记').click();
    await expect(button(reader, '移除当前位置书签')).toBeVisible();
    const pending = reader.getByText('书签已保存在本机，联网后同步');
    await reader.context().setOffline(true);
    try {
      await button(reader, '移除当前位置书签').click();
      await expect(button(reader, '添加当前位置书签')).toBeVisible();
      await button(reader, '撤销').click();
      await expect(button(reader, '移除当前位置书签')).toBeVisible();
      await button(reader, '移除当前位置书签').click();
      await expect(pending).toBeVisible();
      expect(state.bookmarks.map(entry => entry.label)).toEqual(['Field notes']);
    } finally {
      await reader.context().setOffline(false);
    }
    await expect.poll(() => state.bookmarks).toEqual([]);
    await expect(pending).toHaveCount(0);
    await button(reader, '添加当前位置书签').click();
    await expect.poll(() => state.bookmarks.map(entry => entry.id)).toEqual(['pdf:position:1']);
    expect(state.bookmarks[0].position.locator.locations.position).toBe(2);
    await reader.reload();
    await expectPage(reader, 2);
    await reveal(reader);
    await button(reader, '笔记').click();
    await expect(button(reader, '移除当前位置书签')).toBeVisible();
    await expect(reader.getByRole('button', { name: /跳转到书签/ })).toHaveCount(1);
  };
  if (testInfo.project.name === 'mobile-chrome') {
    await withStandaloneReader(context, baseURL, (_, standalone) => verify(standalone));
  } else {
    await verify(page);
  }
});

test('PDF edition change isolates the viewport and offline deletion without blocking page resume', async ({ page }) => {
  const state = await installPdfReader(page, sample);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  await reveal(page);
  await button(page, '阅读设置').click();
  await button(page, '阅读方式与页面').click();
  await button(page, '90°').click();
  const layer = paper(page).locator('.textLayer');
  await expect(layer).toHaveAttribute('data-main-rotation', '90');
  await button(page, '关闭').click();
  await button(page, '笔记').click();
  const remove = button(page, '移除当前位置书签');
  await expect(remove).toBeVisible();
  const original = state.assetRevision;
  await page.context().setOffline(true);
  try {
    await remove.click();
    await expect(page.getByText('书签已保存在本机，联网后同步')).toBeVisible();
    await page.goto('about:blank');
    state.assetRevision = '"pdf-original-v2"';
  } finally {
    await page.context().setOffline(false);
  }
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  await expect(layer).toHaveAttribute('data-main-rotation', '0');
  await reveal(page);
  await button(page, '笔记').click();
  await expect(remove).toBeVisible();
  expect(state.bookmarkWrites).toBe(0);
  expect(state.assetRequests).toEqual(['HEAD', 'GET', 'HEAD', 'GET']);
  state.assetRevision = original;
  await page.reload();
  await expectPage(page, 2);
  await expect(layer).toHaveAttribute('data-main-rotation', '90');
  await expect.poll(() => state.bookmarkWrites).toBe(1);
  expect(state.bookmarks).toEqual([]);
});

test('PDF follows physical outline targets and rounds the midpoint of four pages to page three', async ({ page }) => {
  await installPdfReader(page, sample);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  await reveal(page);
  await button(page, '目录').click();
  await page.getByText('Reference Notes', { exact: true }).first().click();
  await expectPage(page, 4);
  await reveal(page);
  const slider = page.getByRole('slider', { name: '阅读进度' }).first();
  await slider.click();
  await expectPage(page, 3);
  await slider.press('ArrowRight');
  await expectPage(page, 4);
});

test('PDF without an outline rejects invalid input and jumps to an explicit physical page', async ({ page }) => {
  const state = await installPdfReader(page, sample, 2, 'zh-CN', false);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  await reveal(page);
  await button(page, '目录').click();
  await expect(page.locator('[data-pdf-thumbnail="2"] canvas')).toBeInViewport();
  const input = page.getByRole('textbox', { name: '页码（1–4）' });
  await expect(input).toHaveValue('2');
  await input.fill('5');
  await button(page, '跳转').click();
  await expect(page.getByText('请输入 1 到 4 之间的页码')).toBeVisible();
  await expectPage(page, 2);
  expect(state.writes).toEqual([]);
  await input.fill('4');
  await input.press('Enter');
  await expectPage(page, 4);
  await expect(input).toHaveCount(0);
});

for (const saved of ['new', 'cleared', null, 13] as const) {
  test('PDF starts at page one only for a new, cleared or explicitly restarted position (' + saved + ')', async ({ page }) => {
    const state = await installPdfReader(page, sample, saved);
    await page.goto('/reader/pdf-resource');
    if (saved === null || saved === 13) {
      await expect(page.locator('[data-reader-error-code="LOCATION_RESTORE_FAILED"]')).toBeVisible();
      await expect(paper(page)).toHaveCount(0);
      expect(state.writes).toEqual([]);
      await button(page, '从头阅读').click();
    }
    await expectPage(page, 1);
    expect(state.writes).toEqual([]);
  });
}

test('PDF fits cropped content to width and reopens with the same manual margin and rotation', async ({ page }) => {
  await installPdfReader(page, sample);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  const width = button(page, '页面适配 适合宽度');
  const appearance = async () => {
    await reveal(page);
    await button(page, '外观').click();
    await button(page, '页面外观').click();
  };
  const layout = async () => {
    await button(page, '返回外观').click();
    await button(page, '阅读设置').click();
    await button(page, '阅读方式与页面').click();
  };
  await appearance();
  await width.click();
  await expect(width).toHaveAttribute('aria-pressed', 'true');
  await layout();
  // A crop swaps the rendered sheet. Measure both dimensions from the same
  // attached sheet so a detached element's zero-width rect cannot satisfy either check.
  const dimensions = () => strip(page).evaluate(engine => {
    const sheet = engine.querySelector('.shuku-pdf-page')!;
    return {
      width: sheet.getBoundingClientRect().width,
      title: sheet.querySelector('.textLayer span')!.getBoundingClientRect().height
    };
  });
  const before = await dimensions();
  expect(before.title).toBeGreaterThan(0);
  await button(page, '页面裁边 自动').click();
  await expect.poll(async () => (await dimensions()).title).toBeGreaterThan(before.title * 1.4);
  expect((await dimensions()).width).toBeCloseTo(390, 0);
  await button(page, '页面裁边 手动').click();
  await button(page, '左侧裁边 (%)增加').click();
  await expect(page.getByText('6%', { exact: true })).toBeVisible();
  await button(page, '90°').click();
  const layer = paper(page).locator('.textLayer');
  await expect(layer).toHaveAttribute('data-main-rotation', '90');
  await page.reload();
  await expectPage(page, 2);
  await expect(layer).toHaveAttribute('data-main-rotation', '90');
  await appearance();
  await expect(width).toHaveAttribute('aria-pressed', 'true');
  await layout();
  for (const name of ['页面裁边 手动', '90°']) {
    await expect(button(page, name)).toHaveAttribute('aria-pressed', 'true');
  }
  await expect(page.getByText('6%', { exact: true })).toBeVisible();
});

test('PDF landscape double tap fills the width at the tap point and returns to whole-page fit', async ({ page }) => {
  await page.setViewportSize({ width: 844, height: 390 });
  await installPdfReader(page, sample);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  const engine = page.locator('[data-reader-engine="pdf-v3"]');
  const measure = () => engine.evaluate(el => {
    const paper = el.querySelector('.shuku-pdf-page')!.getBoundingClientRect();
    return { width: paper.width, anchor: (115 - paper.y) / paper.height, pixels: el.querySelector('canvas')!.width };
  });
  const before = await measure();
  expect(before.width).toBeCloseTo(292.5, 0);
  await page.mouse.dblclick(420, 115);
  await expect.poll(async () => (await measure()).pixels).toBeGreaterThan(before.pixels * 2.8);
  const fit = await measure();
  expect(fit.width).toBeCloseTo(844, 0);
  expect(fit.anchor).toBeCloseTo(before.anchor, 2);
  await page.mouse.dblclick(420, 115);
  await expect.poll(async () => (await measure()).pixels).toBe(before.pixels);
  expect((await measure()).width).toBeCloseTo(before.width, 0);
});

test('PDF pinch preserves focus, redraws once released, and restores the local view after pan', async (
  { page, context, baseURL }, testInfo
) => {
  await verifyPinch(page);
  if (testInfo.project.name === 'mobile-chrome') {
    await withStandaloneReader(context, baseURL, (_, standalone) => verifyPinch(standalone));
  }
});

async function beginPinch(session: CDPSession, x: number, y: number) {
  for (let step = 0; step <= 8; step++) {
    const distance = 68 + step * 9;
    await session.send('Input.dispatchTouchEvent', {
      type: step ? 'touchMove' : 'touchStart',
      touchPoints: [{ id: 1, x: x - distance, y }, { id: 2, x: x + distance, y }]
    });
  }
}

async function verifyPinch(page: Page) {
  const session = await page.context().newCDPSession(page);
  await session.send('Emulation.setTouchEmulationEnabled', { enabled: true, maxTouchPoints: 5 });
  const resize = (width: number, height: number) => session.send('Emulation.setDeviceMetricsOverride',
    { mobile: true, width, height, deviceScaleFactor: 2 });
  await resize(390, 844);
  await installPdfReader(page, sample);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  const engine = page.locator('[data-reader-engine="pdf-v3"]');
  // The adapter swaps pages atomically when a higher-resolution bitmap is ready.
  const geometry = () => engine.evaluate(el => {
    const bounds = el.querySelector('.shuku-pdf-page')!.getBoundingClientRect();
    const viewport = el.getBoundingClientRect();
    const x = viewport.x + viewport.width / 2;
    const y = viewport.y + viewport.height / 2;
    return { x, y, width: bounds.width, bitmap: el.querySelector('canvas')!.width,
      u: (x - bounds.x) / bounds.width, v: (y - bounds.y) / bounds.height };
  });
  const start = await geometry();
  const { x, y } = start;
  const pinch = () => beginPinch(session, x, y);
  await pinch();
  const preview = await geometry();
  expect(preview.width).toBeGreaterThan(start.width * 1.8);
  expect(preview.bitmap).toBe(start.bitmap);
  expect(preview.u).toBeCloseTo(start.u, 2);
  expect(preview.v).toBeCloseTo(start.v, 2);
  await session.send('Input.dispatchTouchEvent', { type: 'touchCancel', touchPoints: [] });
  await expect.poll(async () => (await geometry()).width).toBe(start.width);
  await pinch();
  await session.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
  await expect.poll(async () => (await geometry()).bitmap).toBeGreaterThan(start.bitmap * 1.8);
  const zoomed = await geometry();
  expect(zoomed.u).toBeCloseTo(start.u, 2);
  expect(zoomed.v).toBeCloseTo(start.v, 2);
  await engine.evaluate(el => el.scrollBy(76, 68));
  const panned = await geometry();
  expect(panned.u).toBeGreaterThan(zoomed.u);
  expect(panned.v).toBeGreaterThan(zoomed.v);
  await page.reload();
  await expectPage(page, 2);
  const restored = await geometry();
  expect(restored.width).toBeCloseTo(panned.width, 0);
  expect(restored.u).toBeCloseTo(panned.u, 2);
  expect(restored.v).toBeCloseTo(panned.v, 2);
  await resize(844, 390);
  await expect.poll(async () => (await geometry()).bitmap).toBeLessThan(restored.bitmap * 0.85);
  expect((await geometry()).v).toBeCloseTo(panned.v, 2);
  await resize(390, 844);
  await expect.poll(async () => (await geometry()).bitmap).toBe(restored.bitmap);
  expect((await geometry()).u).toBeCloseTo(panned.u, 2);
  expect((await geometry()).v).toBeCloseTo(panned.v, 2);
  await page.mouse.dblclick(x, y);
  await expect.poll(async () => (await geometry()).bitmap).toBe(start.bitmap);
  await page.mouse.dblclick(x, y);
  await expect.poll(async () => (await geometry()).bitmap).toBe(zoomed.bitmap);
  await reveal(page);
  await button(page, '下一页').click();
  await expectPage(page, 3);
  expect((await geometry()).width).toBeCloseTo(zoomed.width, 0);
  expect(await engine.evaluate(el => el.scrollTop)).toBe(0);
  await session.detach();
}

const mixed = mixedPdfSample();
const strip = (page: Page) => page.locator('[data-reader-engine="pdf-v3"]');
const sheet = (page: Page, number: number) => page.locator('.shuku-pdf-page[data-page-number="' + number + '"]');

async function openMixed(page: Page) {
  const state = await installPdfReader(page, mixed.bytes, 2, 'zh-CN', true, mixed.count);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  return state;
}

async function continuous(page: Page) {
  const state = await openMixed(page);
  await reveal(page);
  await button(page, '阅读设置').click();
  await button(page, '阅读方式与页面').click();
  await button(page, '连续纵向').click();
  await expect(page.locator('[data-pdf-continuous-slot="2"] canvas')).toHaveCount(1);
  await button(page, '关闭').click();
  await button(page, '关闭面板').click();
  await expect(button(page, '关闭面板')).toHaveCount(0);
  return state;
}

async function seek(page: Page, number: number) {
  await reveal(page);
  await button(page, '目录').click();
  await page.getByRole('textbox', { name: /页码/ }).fill(String(number));
  await button(page, '跳转').click();
  await expect(button(page, '跳转')).toHaveCount(0);
}

async function interruptedSeek(page: Page) {
  const state = await continuous(page);
  state.failNextRangeAt = mixed.deferredByte;
  await seek(page, mixed.deferredPage);
  const retry = button(page, '重试本页');
  await expect(retry).toBeVisible();
  expect(state.failNextRangeAt).toBeNull();
  expect(state.writes).toEqual([]);
  return { retry, state };
}

test('PDF continuous mode retries only the failed range, commits once and can return to the origin', async ({ page }) => {
  const { retry, state } = await interruptedSeek(page);
  await retry.click();
  for (const number of [81, 80, 82]) {
    await expect(sheet(page, number).locator('.textLayer span').first()).toHaveText('Chapter ' + number);
  }
  await expect(retry).toHaveCount(0);
  await expect.poll(() => state.writes).toMatchObject([{ position: { locator: { locations: { position: 81 } } } }]);
  expect(state.assetRequests.filter(method => method === 'HEAD')).toHaveLength(2);
  expect(state.ranges.filter(([start, end]) => start <= mixed.deferredByte && end >= mixed.deferredByte)).toHaveLength(2);
  await reveal(page);
  await button(page, '返回第 2 页').click();
  await expect(sheet(page, 2)).toBeInViewport();
  await expect(button(page, '返回第 2 页')).toHaveCount(0);
});

test('PDF can leave a failed page without committing it or needing a second manual retry', async ({ page }) => {
  const { state, retry } = await interruptedSeek(page);
  await reveal(page);
  await button(page, '返回第 2 页').click();
  await expect(sheet(page, 2)).toBeInViewport();
  await expect(retry).toHaveCount(0);
  expect(state.assetRequests.filter(method => method === 'HEAD')).toHaveLength(2);
  await expect.poll(() => state.writes).toMatchObject([{ position: { locator: { locations: { position: 2 } } } }]);
});

test('PDF retry rejects a changed edition before fetching pages and closes the old document controls', async ({ page }) => {
  const { state, retry } = await interruptedSeek(page);
  state.assetRevision = '"pdf-original-v2"';
  const requests = state.assetRequests.length;
  await retry.click();
  await expect(page.locator('[data-reader-error-code="PDF_RANGE_INVALID"]')).toBeVisible();
  await expect(button(page, '返回第 2 页')).toHaveCount(0);
  await expect(button(page, '目录')).toHaveCount(0);
  await expect(retry).toHaveCount(0);
  expect(state.assetRequests.slice(requests)).toEqual(['HEAD']);
  expect(state.writes).toEqual([]);
});

test('PDF night paper adapts scans and ink, preserves color, and respects a manual override', async ({ page }) => {
  const state = await openMixed(page);
  const palette = () => sheet(page, 2).locator('canvas').evaluate((canvas: HTMLCanvasElement) => {
    const ctx = canvas.getContext('2d')!;
    return [[2, 2], [46, 120], [67, 120], [180, 120], [300, 108]].map(([x, y]) =>
      Array.from(ctx.getImageData(Math.floor(x * canvas.width / 400), Math.floor(y * canvas.height / 900), 1, 1).data.slice(0, 3)));
  });
  const blue = [26, 128, 230];
  const white = [255, 255, 255];
  const dark = [28, 31, 36];
  const original = [white, [0, 0, 0], white, blue, [245, 240, 235]];
  const night = [dark, [226, 226, 220], dark, blue, [39, 42, 46]];
  expect(await palette()).toEqual(original);
  await reveal(page);
  await button(page, '外观').click();
  await button(page, '夜间').click();
  await expect.poll(palette).toEqual(night);
  await page.reload();
  await expectPage(page, 2);
  expect(await palette()).toEqual(night);
  await reveal(page);
  await button(page, '目录').click();
  await button(page, '缩略图').click();
  const thumbnail = page.locator('[data-pdf-thumbnail="2"] canvas');
  await expect(thumbnail).toBeInViewport();
  expect(await thumbnail.evaluate((canvas: HTMLCanvasElement) =>
    Array.from(canvas.getContext('2d')!.getImageData(1, 1, 1, 1).data.slice(0, 3)))).toEqual(dark);
  await button(page, '外观').click();
  await page.emulateMedia({ colorScheme: 'light' });
  await page.getByText('跟随系统明暗', { exact: true }).click();
  await expect.poll(palette).toEqual(original);
  await page.emulateMedia({ colorScheme: 'dark' });
  await expect.poll(palette).toEqual(night);
  await button(page, '页面外观').click();
  await button(page, '暖纸').click();
  await expect.poll(async () => (await palette())[0]).toEqual([248, 235, 205]);
  await button(page, '暗纸').click();
  await page.getByText('保留彩色', { exact: true }).click();
  await expect.poll(async () => (await palette())[3]).toEqual([141, 143, 141]);
  await button(page, '原色').click();
  await expect.poll(palette).toEqual(original);
  await page.reload();
  await expectPage(page, 2);
  expect(await palette()).toEqual(original);
  expect(state.writes).toEqual([]);
});

test('PDF preview stays local through cancellation, then commits a new drag on release', async ({ page, isMobile }) => {
  const state = await installPdfReader(page, sample);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  await reveal(page);
  const slider = page.getByRole('slider', { name: '阅读进度' });
  const preview = page.locator('[data-pdf-preview-page="4"] canvas');
  async function dragToEnd() {
    await slider.hover();
    const { x, y, width, height } = (await slider.boundingBox())!;
    await page.mouse.move(x + width / 3, y + height / 2);
    await page.mouse.down();
    await page.mouse.move(x + width - 8, y + height / 2, { steps: 8 });
    await expect(preview).toBeVisible();
    await expectPage(page, 2);
    expect(state.writes).toEqual([]);
    return { x, y, height };
  }
  const { x, y, height } = await dragToEnd();
  await page.keyboard.press('Escape');
  await expect(preview).toHaveCount(0);
  await page.mouse.move(x + 8, y + height / 2, { steps: 4 });
  await page.mouse.up();
  await expect(slider).toHaveAttribute('aria-valuetext', /第 2 页/);
  if (isMobile) {
    const session = await page.context().newCDPSession(page);
    try {
      const bounds = (await slider.boundingBox())!;
      for (let step = 0; step <= 8; step++) {
        const fraction = (1 + 2 * step / 8) / 3;
        await session.send('Input.dispatchTouchEvent', {
          type: step ? 'touchMove' : 'touchStart',
          touchPoints: [{ id: 1, x: bounds.x + 8 + (bounds.width - 16) * fraction, y: bounds.y + bounds.height / 2 }]
        });
      }
      await expect(preview).toBeVisible();
      await session.send('Input.dispatchTouchEvent', { type: 'touchCancel', touchPoints: [] });
      await expect(preview).toHaveCount(0);
      await expect(slider).toHaveAttribute('aria-valuetext', /第 2 页/);
      await expectPage(page, 2);
      expect(state.writes).toEqual([]);
    } finally {
      await session.detach();
    }
  }
  await dragToEnd();
  await page.mouse.up();
  await expect(preview).toHaveCount(0);
  await expectPage(page, 4);
  await expect.poll(() => state.writes).toMatchObject([{ position: { locator: { locations: { position: 4 } } } }]);
});

test('PDF finder windows deep thumbnails and returns from a short final page in the browser and standalone', async (
  { page, context, baseURL }, testInfo
) => {
  const verify = async (reader: Page) => {
    const state = await continuous(reader);
    await seek(reader, 88);
    await expect(sheet(reader, 88)).toBeInViewport();
    await expect.poll(() => state.writes).toHaveLength(1);
    await reveal(reader);
    await button(reader, '目录').click();
    await button(reader, '缩略图').click();
    const current = button(reader, '跳转到第 88 页');
    await expect(current).toHaveAttribute('aria-current', 'page');
    await expect(current.locator('canvas')).toBeInViewport();
    await expect(current.locator('canvas')).toHaveJSProperty('height', READER_PDF_STRIP.thumbnailLongEdge);
    expect(await reader.locator('[data-pdf-thumbnail]').count()).toBeLessThan(mixed.count);
    await current.press('End');
    const last = button(reader, '跳转到第 96 页');
    await expect(last).toBeFocused();
    await expect(last.locator('canvas')).toBeInViewport();
    await last.press('Home');
    const first = button(reader, '跳转到第 1 页');
    await expect(first).toBeFocused();
    await expect(first.locator('canvas')).toBeInViewport();
    const header = (await button(reader, '缩略图').boundingBox())!;
    expect((await first.boundingBox())!.y).toBeGreaterThanOrEqual(header.y + header.height);
    await first.press('End');
    await expect(last).toBeFocused();
    expect(state.writes).toHaveLength(1);
    await last.press('Enter');
    await expect(sheet(reader, 96)).toBeInViewport({ ratio: 0.95 });
    await reveal(reader);
    await button(reader, '返回第 88 页').click();
    await expect(sheet(reader, 88)).toBeInViewport();
    await expect(button(reader, '返回第 88 页')).toHaveCount(0);
  };
  await verify(page);
  if (testInfo.project.name === 'mobile-chrome') {
    await withStandaloneReader(context, baseURL, (_, standalone) => verify(standalone));
  }
});

test('PDF continuous scrolling reaches short covers and advances one overlapping screen', async ({ page }) => {
  await continuous(page);
  const engine = strip(page);
  const centerOffset = (n: number) => sheet(page, n).evaluate(el => {
    const bounds = el.getBoundingClientRect();
    return Math.abs(bounds.y + bounds.height / 2 - innerHeight / 2);
  });
  await engine.evaluate(el => { el.scrollTop = el.scrollHeight; });
  await expect(sheet(page, 96)).toBeInViewport({ ratio: 0.95 });
  // Browser scrollTop is quantized to device pixels.
  await expect.poll(() => centerOffset(96)).toBeLessThanOrEqual(0.5);
  await engine.evaluate(el => { el.scrollTop = 0; });
  await expect(sheet(page, 1)).toBeInViewport({ ratio: 0.95 });
  await expect.poll(() => centerOffset(1)).toBeLessThanOrEqual(0.5);
  await expect(sheet(page, 96)).toHaveCount(0);
  expect(await page.locator('[data-pdf-continuous-slot] canvas').count()).toBeLessThanOrEqual(READER_PDF_STRIP.windowMaxPages);
  await reveal(page);
  await button(page, '下一页').click();
  const height = await engine.evaluate(el => el.clientHeight);
  await expect.poll(async () => Math.abs(await engine.evaluate(el => el.scrollTop) - height * READER_SCROLL_VIEWPORT_FRACTION))
    .toBeLessThanOrEqual(0.5);
  await expect(sheet(page, 2)).toBeInViewport();
  await button(page, '上一页').click();
  await expect.poll(() => centerOffset(1)).toBeLessThanOrEqual(0.5);
});

test('PDF horizontal lock keeps a zoomed column through scrolling, a detour and reopen', async ({ page }) => {
  const session = await page.context().newCDPSession(page);
  await session.send('Emulation.setTouchEmulationEnabled', { enabled: true, maxTouchPoints: 5 });
  const state = await continuous(page);
  const engine = strip(page);
  const metrics = () => engine.evaluate(el => ({ x: el.scrollLeft, y: el.scrollTop, width: el.scrollWidth }));
  const geometry = () => sheet(page, 2).evaluate(el => {
    const bounds = el.getBoundingClientRect();
    return [bounds.x, bounds.y, bounds.width, bounds.height].map(Math.round);
  });
  const start = await metrics();
  await beginPinch(session, 195, 422);
  await session.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
  await expect.poll(async () => (await metrics()).width).toBeGreaterThan(start.width * 1.8);
  // Await the committed layers, then measure the page rather than the changing strip width.
  for (const number of [2, 1, 3]) {
    await expect.poll(() => sheet(page, number).evaluate(el => el.style.getPropertyValue('--pdf-preview'))).toBe('');
  }
  const [zoomedX] = await geometry();
  await page.mouse.move(170, 360);
  await page.mouse.wheel(80, 110);
  await expect.poll(async () => (await geometry())[0]).toBe(zoomedX - 80);
  const panned = await metrics();
  await reveal(page);
  await button(page, '阅读设置').click();
  await button(page, '阅读方式与页面').click();
  await page.getByText('锁定横向滚动', { exact: true }).click();
  await expect(engine).toHaveCSS('overflow-x', 'hidden');
  await button(page, '关闭').click();
  await button(page, '关闭面板').click();
  await expect(button(page, '关闭面板')).toHaveCount(0);
  expect((await metrics()).x).toBe(panned.x);
  await page.mouse.move(170, 360);
  await page.mouse.wheel(-80, 110);
  await expect.poll(async () => (await metrics()).y).toBeGreaterThan(panned.y);
  expect((await metrics()).x).toBe(panned.x);
  const original = await geometry();
  await expect.poll(() => state.writes.length).toBeGreaterThan(0);
  await page.reload();
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  await expect(engine).toHaveCSS('overflow-x', 'hidden');
  await expect.poll(geometry).toEqual(original);
  await seek(page, 88);
  await expect(sheet(page, 88)).toBeInViewport();
  await reveal(page);
  await button(page, '返回第 2 页').click();
  await expect.poll(geometry).toEqual(original);
  await session.detach();
});

async function selectThreeLines(page: Page) {
  const lines = paper(page).locator('.textLayer span').filter({ hasText: /Reading line/ });
  const first = await lines.first().boundingBox();
  const last = await lines.nth(2).boundingBox();
  if (!first || !last) throw new Error('Missing PDF text layer');
  await page.mouse.move(first.x + 0.6, first.y + first.height / 2);
  await page.mouse.down();
  await page.mouse.move(last.x + last.width - 1, last.y + last.height / 2, { steps: 18 });
  await page.mouse.up();
  await expect(button(page, '划线')).toBeVisible();
}

async function openPdfNotes(page: Page) {
  await reveal(page);
  await button(page, '笔记').click();
  await page.getByRole('tab', { name: '标注' }).click();
}

test('PDF text selection keeps multiline notes aligned, editable and exportable after reopening', async (
  { context, baseURL, page }, testInfo
) => {
  const verify = async (reader: Page) => {
    const state = await openMixed(reader);
    await selectThreeLines(reader);
    await button(reader, '划线').click();
    const marks = paper(reader).locator('[data-pdf-mark="note"]');
    await expect(marks).toHaveCount(3);
    await button(reader, '绿色').click();
    await button(reader, '完成').click();
    const quote = [42, 74, 106].map(line => 'Reading line ' + line + ' on page 2.').join('\n');
    await expect.poll(() => state.noteChanges.at(-1)?.value).toMatchObject({
      quote, color: 'green', anchor: { edition: 'pdf-original:' + mixed.bytes.length + ':123456', spine: 1,
        locator: { locations: { position: 2 }, text: { highlight: quote } } }
    });
    await reader.reload();
    await expectPage(reader, 2);
    await expect(marks).toHaveCount(3);
    const mark = await marks.first().boundingBox();
    if (!mark) throw new Error('Missing highlight');
    await reader.mouse.click(mark.x + mark.width / 2, mark.y + mark.height / 2);
    await reader.getByLabel('批注', { exact: true }).fill('书摘正文的批注');
    await button(reader, '下划线').click();
    await button(reader, '保存').click();
    await expect.poll(() => state.noteChanges.at(-1)?.value).toMatchObject({
      body: '书摘正文的批注', color: 'green', style: 'underline'
    });
    await expect(marks.first()).toHaveCSS('border-bottom-width', '2px');
    await openPdfNotes(reader);
    const search = reader.getByLabel('搜索书摘、批注和标签', { exact: true });
    const note = reader.getByText('书摘正文的批注', { exact: true });
    await expect(note).toBeVisible();
    await search.fill('不存在的批注');
    await expect(note).toHaveCount(0);
    await search.fill('书摘正文');
    await expect(note).toBeVisible();
    await button(reader, '导出').click();
    const download = reader.waitForEvent('download');
    await reader.getByRole('menuitem', { name: '导出 Markdown' }).click();
    const body = await readFile(await (await download).path(), 'utf8');
    expect(body).toContain('Reading line 106 on page 2.');
    expect(body).toContain('书摘正文的批注');
    await button(reader, '关闭面板').click();
    await button(reader, '阅读设置').click();
    await button(reader, '阅读方式与页面').click();
    await button(reader, '90°').click();
    await expect(paper(reader).locator('.textLayer')).toHaveAttribute('data-main-rotation', '90');
    await expect(marks).toHaveCount(3);
    await expect(marks.first()).toHaveCSS('border-left-width', '2px');
    const delta = await paper(reader).evaluate(element => {
      const lines = Array.from(element.querySelectorAll('.textLayer span')).filter(node => node.textContent?.startsWith('Reading line'));
      return Array.from(element.querySelectorAll('[data-pdf-mark="note"]'), (m, i) => {
        const line = lines[i].getBoundingClientRect();
        const mark = m.getBoundingClientRect();
        return Math.max(Math.abs(line.top - mark.top), Math.abs(line.left - mark.left), Math.abs(line.bottom - mark.bottom));
      });
    });
    expect(Math.max(...delta)).toBeLessThan(3);
    state.assetRevision = '"pdf-original-v2"';
    state.modifiedMillis++;
    await reader.reload();
    await expectPage(reader, 2);
    await openPdfNotes(reader);
    await expect(note).toBeVisible();
    await expect(marks).toHaveCount(0);
    await note.click();
    await button(reader, '删除标注').click();
    await button(reader, '删除').click();
    await expect.poll(() => state.noteChanges.at(-1)?.value).toBeNull();
    await expect(note).toHaveCount(0);
    expect(JSON.stringify(state.writes)).not.toContain('Reading line');
  };
  if (testInfo.project.name === 'mobile-chrome') {
    await withStandaloneReader(context, baseURL, (_, standalone) => verify(standalone));
  } else {
    await verify(page);
  }
});

test('PDF text search cancels, scopes hits to a page and preserves the starting page across matches', async ({ page }) => {
  const state = await openMixed(page);
  await reveal(page);
  await button(page, '搜索本书').click();
  const field = page.getByLabel('搜索书中内容', { exact: true });
  await field.fill('Chapter 8');
  await button(page, '停止搜索').click();
  await expect(page.getByText(/已停止，找到/)).toBeVisible();
  await button(page, '本页').click();
  await expect(page.getByText('没有匹配的内容')).toBeVisible();
  await field.fill('Chapter');
  await expect(page.getByText('找到 1 处', { exact: true })).toBeVisible();
  await expect(paper(page).locator('[data-pdf-mark="match"]')).toHaveCount(1);
  await field.fill('Chapter 8');
  await button(page, '全书').click();
  await expect(page.getByText('找到 11 处', { exact: true })).toBeVisible();
  await expectPage(page, 2);
  expect(state.writes).toEqual([]);
  await page.locator('[data-reader-result="0"]').click();
  await expectPage(page, 8);
  await expect(paper(page).locator('[data-pdf-mark="active"]')).toHaveCount(1);
  await button(page, '下一个结果').click();
  await expectPage(page, 80);
  await button(page, '返回搜索结果').click();
  await expect(page.locator('[data-reader-result="1"]')).toHaveAttribute('aria-current', 'location');
  await page.locator('[data-reader-result="9"]').click();
  await expectPage(page, 88);
  await button(page, '关闭搜索结果').click();
  await expect(page.locator('[data-pdf-mark]')).toHaveCount(0);
  await reveal(page);
  await button(page, '返回第 2 页').click();
  await expectPage(page, 2);
  expect(JSON.stringify(state.writes)).not.toMatch(/Chapter|pdfRects|highlight/);
});

test('PDF automatic reading times page turns, pauses, and starts scrolling from the current line', async ({ page }) => {
  const state = await openMixed(page);
  await reveal(page);
  await button(page, '自动阅读').click();
  for (let i = 0; i < 7; ++i) await button(page, '减少').click();
  await button(page, '开始翻页').click();
  const bar = page.locator('[data-reader-auto]');
  await expect(bar).toHaveAttribute('data-reader-auto', 'running');
  await button(page, '暂停自动阅读').click();
  await expect(bar).toHaveAttribute('data-reader-auto', 'paused');
  // Wait longer than the selected one-second interval to verify cancellation.
  await page.waitForTimeout(1120);
  await expectPage(page, 2);
  expect(state.writes).toEqual([]);
  await button(page, '继续自动阅读').click();
  await expectPage(page, 3);
  await button(page, '结束自动阅读').click();
  await expect(bar).toHaveCount(0);
  await seek(page, 2);
  await expectPage(page, 2);
  await reveal(page);
  await button(page, '自动阅读').click();
  await expect(button(page, '减少')).toBeDisabled();
  await button(page, '匀速滚屏').click();
  await button(page, '开始滚屏').click();
  const current = sheet(page, 2);
  const top = () => current.evaluate(el => el.getBoundingClientRect().top);
  await expect(page.locator('[data-pdf-continuous-slot="2"] canvas')).toHaveCount(1);
  await expect.poll(top).toBeLessThan(-18);
  expect(await top()).toBeGreaterThan(-160);
  await page.mouse.click(160, 410);
  await expect(bar).toHaveAttribute('data-reader-auto', 'paused');
  const stopped = await top();
  await page.waitForTimeout(250);
  expect(await top()).toBeCloseTo(stopped, 0);
  await button(page, '继续自动阅读').click();
  await expect.poll(top).toBeLessThan(stopped - 8);
  await page.evaluate(() => window.dispatchEvent(new Event('pagehide')));
  await expect(bar).toHaveAttribute('data-reader-auto', 'paused');
  await button(page, '结束自动阅读').click();
  await expect(page.locator('[data-pdf-continuous-slot]')).toHaveCount(0);
  await expectPage(page, 2);
  await page.reload();
  await expectPage(page, 2);
  await expect(page.locator('[data-pdf-continuous-slot]')).toHaveCount(0);
  await expect(bar).toHaveCount(0);
});

async function expectPdfToolbar(page: Page) {
  const toolbar = page.locator('[data-reader-top-bar]');
  await expect(toolbar.locator('[data-reader-title]')).toHaveText('Handbook');
  await expect(toolbar.getByRole('button')).toHaveCount(4);
  expect(await toolbar.getByRole('button').evaluateAll(nodes => nodes.map(node => node.getAttribute('aria-label'))))
    .toEqual(['关闭阅读器', '搜索本书', '自动阅读', '识别与翻译']);
}

async function startPdfSpeech(page: Page) {
  await expectPdfToolbar(page);
  await button(page, '阅读设置').click();
  await button(page, '听书').click();
  await button(page, '开始朗读').click();
}

test('PDF auto-read follows the page while paused speech keeps its sentence', async ({ page }) => {
  await installSpeechEngine(page, true);
  const book = mixedPdfSample();
  await installPdfReader(page, book.bytes, 1, 'zh-CN', true, book.count);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 1);
  await reveal(page);
  await startPdfSpeech(page);
  const body = page.locator('body');
  await expect(body).toHaveAttribute('data-spoken', 'Chapter 1');
  await button(page, '暂停朗读').click();
  await reveal(page);
  await button(page, '自动阅读').click();
  for (let i = 0; i < 7; ++i) await button(page, '减少').click();
  await button(page, '开始翻页').click();
  await expectPage(page, 2);
  await button(page, '结束自动阅读').click();
  await expect(body).toHaveAttribute('data-spoken', 'cancelled');
  await expectPage(page, 2);
  await button(page, '继续朗读').click();
  await expectPage(page, 1);
  await expect(body).toHaveAttribute('data-spoken', 'Chapter 1');
  await expect(page.locator('[data-pdf-mark="speech"]')).toHaveCount(1);
});

test('PDF local speech resumes the same sentence and stops on a scan without invoking OCR', async ({ page }) => {
  const book = mixedPdfSample(2);
  const ocr: string[] = [];
  page.on('request', r => { if (r.url().includes('/vendor/reader-ocr/')) ocr.push(r.url()); });
  await installSpeechEngine(page, true);
  const state = await installPdfReader(page, book.bytes, 1, 'zh-CN', true, book.count);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 1);
  await reveal(page);
  await startPdfSpeech(page);
  const body = page.locator('body');
  const speech = page.locator('[data-pdf-mark="speech"]');
  const finish = () => page.evaluate(() => window.dispatchEvent(new Event('finish-sentence')));
  await expect(body).toHaveAttribute('data-spoken', 'Chapter 1');
  await expect(body).toHaveAttribute('data-spoken-voice', 'test-device');
  await expect(speech).toHaveCount(1);
  await button(page, '暂停朗读').click();
  await expect(body).toHaveAttribute('data-spoken', 'cancelled');
  await button(page, '继续朗读').click();
  await expect(body).toHaveAttribute('data-spoken', 'Chapter 1');
  await finish(); // the delayed onend from the cancelled utterance
  await expect(body).toHaveAttribute('data-spoken', 'Chapter 1');
  await finish();
  await expect(body).toHaveAttribute('data-spoken', 'Paper');
  await finish();
  await expect(paper(page)).toHaveAttribute('data-page-number', '2');
  await expect(page.getByText('本页没有可选文字，可手动识别页面')).toBeVisible();
  await expect(speech).toHaveCount(0);
  await expect(button(page, '暂停朗读')).toHaveCount(0);
  await reveal(page);
  await startPdfSpeech(page);
  await expect(page.getByText('本页没有可朗读的文字，可手动识别页面')).toBeVisible();
  await reveal(page);
  await button(page, '搜索本书').click();
  await button(page, '本页').click();
  await page.getByLabel('搜索书中内容', { exact: true }).fill('Chapter');
  await expect(page.getByText('没有可搜索的文字，可手动识别页面')).toBeVisible();
  expect(ocr).toEqual([]);
  expect(JSON.stringify(state.writes)).not.toMatch(/Chapter|pdfRects|highlight/);
  await expect(paper(page)).toHaveAttribute('data-page-number', '2');
});

test('PDF local recognition handles the original page and a region, and only offers external translation explicitly',
  async ({ context, baseURL, page }, testInfo) => {
    const verify = async (reader: Page) => {
      const ocr: string[] = [];
      const external: string[] = [];
      reader.on('request', request => {
        if (request.url().includes('/vendor/reader-ocr/')) ocr.push(request.url());
        if (/wiktionary|translate\.google/.test(request.url())) external.push(request.url());
      });
      await reader.addInitScript(() => Object.defineProperty(window, 'Translator', { value: undefined }));
      const state = await openMixed(reader);
      await selectThreeLines(reader);
      await button(reader, '查译').click();
      const selected = reader.getByLabel('选中的文字', { exact: true });
      await expect(selected).toHaveValue(/Reading line 42/);
      await expect(button(reader, '在维基词典查词')).toBeVisible();
      await button(reader, '翻译').click();
      await expect(button(reader, '用 Google 翻译打开')).toBeVisible();
      await button(reader, '关闭').click();
      await reveal(reader);
      await button(reader, '识别与翻译').click();
      const preview = reader.locator('[data-reader-text-preview] img');
      await expect(preview).toBeVisible();
      expect(ocr).toEqual([]);
      await reader.getByLabel('原文语言', { exact: true }).click();
      await reader.getByRole('option', { name: '英语' }).click();
      await button(reader, '识别整页').click();
      const result = reader.getByLabel('识别结果', { exact: true });
      await expect(result).toHaveValue(/Reading line 42/i, { timeout: 20000 });
      expect(ocr.length).toBeGreaterThan(0);
      await result.fill('校正文字');
      await expect(button(reader, '复制文字')).toBeEnabled();
      await expect(preview).toBeVisible();
      await preview.scrollIntoViewIfNeeded();
      const rect = await preview.boundingBox();
      if (!rect) throw new Error('Missing PDF recognition preview');
      await reader.mouse.move(rect.x + rect.width * 0.04, rect.y + 1);
      await reader.mouse.down();
      await reader.mouse.move(rect.x + rect.width * 0.63, rect.y + rect.height * 0.095, { steps: 16 });
      await reader.mouse.up();
      await button(reader, '识别选区').click();
      await expect(result).toHaveValue(/Chapter 2/i, { timeout: 20000 });
      await expect(result).not.toHaveValue(/Reading line/);
      await button(reader, '翻译').click();
      await expect(button(reader, '用 Google 翻译打开')).toBeVisible();
      expect(external).toEqual([]);
      expect(state.writes).toEqual([]);
      expect(state.noteChanges).toEqual([]);
    };
    if (testInfo.project.name === 'mobile-chrome') {
      await withStandaloneReader(context, baseURL, (_, standalone) => verify(standalone));
    } else {
      await verify(page);
    }
  });

test('PDF local speech reads down both columns and skips repeated running heads and page numbers', async ({ page }) => {
  const book = mixedPdfSample(undefined, true);
  await installSpeechEngine(page, true);
  const state = await installPdfReader(page, book.bytes, 2, 'zh-CN', true, book.count);
  await page.goto('/reader/pdf-resource');
  await expectPage(page, 2);
  await reveal(page);
  await startPdfSpeech(page);
  for (const text of ['Chapter 2', 'First.', 'Second.', 'Third.', 'Fourth.']) {
    await expect(page.locator('body')).toHaveAttribute('data-spoken', text);
    await expect(page.locator('[data-pdf-mark="speech"]')).toHaveCount(1);
    await page.evaluate(() => window.dispatchEvent(new Event('finish-sentence')));
  }
  await expectPage(page, 3);
  await expect(page.locator('body')).toHaveAttribute('data-spoken', 'First.');
  await page.evaluate(() => window.dispatchEvent(new Event('pagehide')));
  await expect(page.locator('[data-pdf-mark="speech"]')).toHaveCount(0);
  await expect(page.locator('body')).toHaveAttribute('data-spoken', 'cancelled');
  expect(JSON.stringify(state.writes)).not.toMatch(/First|Third|pdfRects|highlight/);
});
