import { expect, test, type Page, type Route } from '@playwright/test';
import sharp from 'sharp';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

const PAGE_COLORS = [
  { r: 48, g: 96, b: 224, alpha: 1 },
  { r: 240, g: 128, b: 32, alpha: 1 }
] as const;
let comicPages: Buffer[] = [];

test.beforeAll(async () => {
  comicPages = await Promise.all(PAGE_COLORS.map((background) => sharp({
    create: { width: 320, height: 480, channels: 4, background }
  }).png().toBuffer()));
});

test.beforeEach(async ({ context, baseURL }) => {
  await context.addCookies([{ name: 'shuku_session', value: 'comic-e2e-session', domain: new URL(baseURL ?? 'http://127.0.0.1:3100').hostname, path: '/' }]);
});

function bootstrap() {
  const resource = {
    id: 'comic-resource', bookId: 'comic-book', title: '全本', resourceIndex: null,
    sortOrder: 0, format: 'IMAGE_DIR', readerType: 'comic', pageCount: 2,
    chapterCount: null, durationMs: null, trackCount: null, progress: 0,
    resourceCompleted: false, lastReadAt: null
  };
  return { ok: true, data: {
    schemaVersion: 5, userId: 'user-e2e', readerType: 'comic', sourceFormat: 'image_dir',
    resourceUrl: '/api/reader/v5/resources/comic-resource/publication',
    publication: {
      kind: 'comic',
      manifestUrl: '/api/reader/v5/resources/comic-resource/comic/manifest',
      pageUrlTemplate: '/api/reader/v5/resources/comic-resource/comic/pages/{pageIndex}',
      imageVariants: ['original', 'data-saver']
    },
    book: { id: 'comic-book', title: 'Comic E2E', author: 'Test', coverUrl: null },
    resourceCompleted: false,
    resource,
    availableResources: [resource],
    assets: [0, 1].map((pageIndex) => ({
      id: `page-${pageIndex}`, title: `Page ${pageIndex + 1}`,
      resourceId: 'comic-resource', sourceNodeId: `page-source-${pageIndex}`,
      role: 'PAGE', mimeType: 'image/png', sizeBytes: comicPages[pageIndex].length,
      durationMs: null, discNumber: null, trackNumber: null,
      sortOrder: pageIndex, url: `/api/assets/page-${pageIndex}`
    })),
    units: [],
    capabilities: {
      canGoNext: true, canGoPrevious: false, canJumpToProgress: true,
      canJumpToHref: false, canJumpToIndex: true, canZoom: true,
      canSelectText: false, supportsPagination: true, supportsScrolling: true,
      supportsSpreads: true
    },
    progressSnapshot: null,
    progressPercent: 0
  } };
}

function manifest() {
  return { ok: true, data: {
    schemaVersion: 2, kind: 'comic', resourceId: 'comic-resource',
    revision: `sha256:${'b'.repeat(64)}`, sourceFormat: 'image_dir',
    pageCount: 2,
    readingOrder: [0, 1].map((pageIndex) => ({
      pageIndex, resourceHref: `pages/${pageIndex}`, title: `Page ${pageIndex + 1}`,
      mediaType: 'image/png', width: 320, height: 480, sizeBytes: comicPages[pageIndex].length
    }))
  } };
}

async function installRoutes(page: Page) {
  const writes: unknown[] = [];
  const requests: string[] = [];
  let releaseSecondPage!: () => void;
  const secondPageReleased = new Promise<void>((resolve) => { releaseSecondPage = resolve; });
  await page.route('**/api/**', async (route: Route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    requests.push(pathname);
    if (pathname.endsWith('/bootstrap')) return route.fulfill({ json: bootstrap() });
    if (pathname.endsWith('/comic/manifest')) return route.fulfill({ json: manifest() });
    if (pathname.endsWith('/comic/pages/0')) {
      return route.fulfill({ contentType: 'image/png', body: comicPages[0] });
    }
    if (pathname.endsWith('/comic/pages/1')) {
      await secondPageReleased;
      return route.fulfill({ contentType: 'image/png', body: comicPages[1] });
    }
    if (pathname.endsWith('/progress')) {
      if (request.method() === 'GET') {
        return route.fulfill({ json: { ok: true, data: { schemaVersion: 5, progressSnapshot: null } } });
      }
      const body: unknown = request.postDataJSON();
      writes.push(body);
      const item = body as { clientId: string; mutationId: string; capturedAtEpochMillis: number; position: Record<string, unknown> };
      return route.fulfill({ json: { ok: true, data: {
        acceptedMutationId: item.mutationId,
        acceptedRevision: 1,
        currentSnapshot: {
          schemaVersion: 5,
          revision: 1,
          clientId: item.clientId,
          mutationId: item.mutationId,
          capturedAtEpochMillis: item.capturedAtEpochMillis,
          receivedAtEpochMillis: Date.now(),
          position: item.position
        }
      } } });
    }
    if (pathname === '/api/auth/me') {
      return route.fulfill({ json: { ok: true, data: {
        user: { id: 'user-e2e', account: 'e2e@example.com', name: 'E2E', role: 'admin' },
        authorization: {
          isAdmin: true, canManageSystem: true, allLibraryScopes: true,
          libraryIds: [], canViewManualImports: true, authzVersion: 1
        }
      } } });
    }
    return route.fulfill({ json: { ok: true, data: {} } });
  });
  return { writes, requests, releaseSecondPage };
}

test('captures the 411x914 Web mobile comic Reader parity states', async ({ page }, testInfo) => {
  await page.setViewportSize({ width: 411, height: 914 });
  await installRoutes(page);
  await page.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
  await expect(page.locator('[data-comic-view="true"] [data-comic-page-index="0"]')).toBeVisible();
  await page.addStyleTag({ content: '*,*::before,*::after{animation:none!important;transition:none!important}' });
  await page.mouse.click(205, 320);
  await expect(page.locator('[data-reader-console-surface="true"]')).toBeVisible();

  const outputDirectory = process.env.READER_VISUAL_OUTPUT_DIR
    ? resolve(process.env.READER_VISUAL_OUTPUT_DIR)
    : testInfo.outputPath('reader-web-mobile-comic-parity-v1');
  mkdirSync(outputDirectory, { recursive: true });
  await page.screenshot({ path: resolve(outputDirectory, '00-controls.png') });

  const capturePanel = async (buttonName: string, outputName: string) => {
    await page.getByRole('button', { name: buttonName, exact: true }).click();
    await expect(page.locator('[data-reader-panel-surface="true"]')).toBeVisible();
    await page.screenshot({ path: resolve(outputDirectory, outputName) });
    await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  };

  await capturePanel('目录', '01-toc.png');
  await capturePanel('笔记', '02-notes.png');
  await capturePanel('外观', '03-appearance.png');
  await capturePanel('阅读设置', '04-settings.png');
});

test('IMAGE_DIR comic paging streams PAGE images, avoids assets, and returns from page two to page zero', async ({ page }) => {
  const { writes, requests, releaseSecondPage } = await installRoutes(page);
  await page.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
  await expect(page.locator('[data-reader-shell="v3"]')).toBeVisible();
  await expect(page.locator('[data-comic-view="true"] [data-comic-page-index="0"]')).toBeVisible();
  await expect.poll(() => requests.filter((pathname) => pathname.endsWith('/comic/pages/0')).length).toBeGreaterThan(0);
  await expectComicPixel(page, 0, [48, 96, 224, 255]);

  await page.keyboard.press('ArrowRight');

  const currentPage = page.locator('[data-comic-view="true"] [data-comic-page-index="1"]');
  await expect(currentPage).toBeVisible();
  await expect(currentPage.locator('[data-comic-page-placeholder="1"]')).toHaveText('加载中');
  await expect.poll(() => writes.length, { timeout: 10_000 }).toBeGreaterThan(0);
  const write = writes.at(-1) as { position: { locator: { href: string; locations: { position: number } } } };
  expect(write.position.locator).toMatchObject({ href: 'pages/1', locations: { position: 2 } });

  releaseSecondPage();
  await expect(currentPage.locator('img')).toHaveCSS('visibility', 'visible');
  await expect(currentPage.locator('[data-comic-page-placeholder="1"]')).toHaveCount(0);
  await expectComicPixel(page, 1, [240, 128, 32, 255]);

  await page.keyboard.press('Home');
  const firstPage = page.locator('[data-comic-view="true"] [data-comic-page-index="0"]');
  await expect(firstPage).toBeVisible();
  await expect(firstPage.locator('img')).toHaveCSS('visibility', 'visible');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await expect.poll(
    () => writes.some((body) => (body as { position?: { locator?: { locations?: { position?: number } } } }).position?.locator?.locations?.position === 1)
  ).toBe(true);
  expect(requests.some((pathname) => pathname.includes('/api/assets/'))).toBe(false);
});

test('comic console uses physical page numbers and keeps previous available on the last page', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  await page.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
  const surface = page.locator('[data-comic-view="true"]');
  await expect(surface.locator('[data-comic-page-index="0"]')).toBeVisible();
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  const bounds = await surface.boundingBox();
  if (!bounds) throw new Error('COMIC_SURFACE_BOUNDS_MISSING');
  await surface.click({ position: { x: bounds.width / 2, y: 200 } });
  const next = page.getByRole('button', { name: '下一页', exact: true });
  const previous = page.getByRole('button', { name: '上一页', exact: true });
  await expect(next).toBeEnabled();
  await expect(previous).toBeDisabled();
  await next.click();
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  await expect(next).toBeDisabled();
  await expect(previous).toBeEnabled();
  await page.getByRole('button', { name: '目录', exact: true }).click();
  const contents = page.getByRole('dialog', { name: '目录', exact: true });
  await expect(contents.getByRole('button', { name: '0', exact: true })).toHaveCount(0);
  await expect(contents.getByRole('button', { name: '1', exact: true })).toBeVisible();
  await expect(contents.getByRole('button', { name: '2', exact: true })).toHaveAttribute('aria-current', 'location');
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  await previous.click();
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await expect(previous).toBeDisabled();
  await expect(next).toBeEnabled();
});

test('comic keeps the selected physical page through spread, direction, fit and scroll changes', async ({ page }) => {
  const errors: Error[] = [];
  page.on('pageerror', (error) => errors.push(error));
  const { releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  await page.keyboard.press('ArrowRight');
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  await page.locator('[data-comic-view="true"]').click();
  await page.getByRole('button', { name: '阅读设置', exact: true }).click();
  await page.getByRole('button', { name: '排版', exact: true }).click();
  const choose = async (group: string, option: string) => {
    const button = page.getByRole('group', { name: group, exact: true })
      .getByRole('button', { name: option, exact: true });
    await button.click();
    await expect(button).toHaveAttribute('aria-pressed', 'true');
  };
  await choose('模式', '双页');
  await choose('方向', '右至左');
  const current = page.locator('[data-comic-view="true"]');
  await expect(current.locator('img')).toHaveCount(2);
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  await choose('模式', '单页');
  await expect(current.locator('[data-comic-page-index="1"]')).toBeVisible();
  const image = await current.locator('img').elementHandle();
  for (const fit of ['高度', '完整', '原始', '宽度']) {
    await choose('适配', fit);
    expect(await current.locator('img').evaluate((node, before) => node === before, image)).toBe(true);
  }
  await choose('阅读方式', '竖向连续');
  const stream = page.locator('[data-comic-continuous="true"]');
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '1');
  await expect(stream.locator('[data-comic-continuous-page="1"] img')).toBeInViewport();
  await stream.evaluate((node) => { node.scrollTop = 0; });
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '0');
  await stream.evaluate((node) => { node.scrollTop = node.scrollHeight; });
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '1');
  await choose('阅读方式', '分页');
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  expect(errors).toEqual([]);
});

test('comic fills the mobile reading area and keeps status and controls above the home indicator', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const { releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  await page.evaluate(() => {
    document.documentElement.style.setProperty('--shuku-safe-area-top', '47px');
    document.documentElement.style.setProperty('--shuku-safe-area-bottom', '34px');
  });
  const image = page.locator('[data-comic-view="true"] img').first();
  await expect.poll(() => image.evaluate(el => el.getBoundingClientRect().width)).toBe(390);
  const progress = page.locator('.shuku-reader-bottom-bleed:not(.shuku-reader-bottom-console) span').first();
  expect(await progress.evaluate(el => el.getBoundingClientRect().bottom)).toBeLessThanOrEqual(844 - 34);
  await page.mouse.click(195, 422);
  const consoleSurface = page.locator('[data-reader-console-surface]');
  await expect.poll(() => consoleSurface.evaluate(el => el.getBoundingClientRect().bottom)).toBeLessThanOrEqual(844 - 34);
  await page.getByRole('button', { name: '阅读设置', exact: true }).click();
  await page.getByRole('button', { name: '排版', exact: true }).click();
  await page.getByRole('group', { name: '阅读方式' }).getByRole('button', { name: '竖向连续' }).click();
  await page.getByRole('button', { name: '返回阅读设置' }).click();
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  await page.mouse.click(195, 422);
  await expect(page.locator('[data-reader-controller="bottom-console"]')).toHaveCSS('opacity', '0');
  const stream = page.locator('[data-comic-continuous]');
  await expect(stream).toBeVisible();
  await expect(stream.locator('[data-comic-continuous-loaded="true"]')).toHaveCount(2);
  await stream.evaluate(el => { el.scrollTop = 150; });
  for (const height of [844, 730, 844]) {
    await page.setViewportSize({ width: 390, height });
    await expect.poll(() => stream.boundingBox()).toEqual({ x: 0, y: 0, width: 390, height });
    await expect(stream).toHaveJSProperty('scrollTop', 150);
    const { data, info } = await sharp(await page.screenshot()).removeAlpha().raw().toBuffer({ resolveWithObject: true });
    const pixel = (row: number) => {
      const start = (row * info.width + Math.floor(info.width / 2)) * info.channels;
      return [...data.subarray(start, start + 3)];
    };
    expect(pixel(0)).toEqual([48, 96, 224]);
    expect(pixel(info.height - 1)).toEqual([240, 128, 32]);
  }
});

test('comic follows a drag before release and promotes the already visible neighbor in place', async ({ page, isMobile, browserName }) => {
  const { releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  const viewport = page.locator('[data-comic-viewport="true"]');
  const bounds = await viewport.boundingBox();
  if (!bounds) throw new Error('COMIC_SURFACE_BOUNDS_MISSING');
  const neighbor = viewport.locator('[data-comic-spread-slot="next"]');
  await expect(neighbor.locator('img')).toHaveCSS('visibility', 'visible');
  await neighbor.evaluate((node) => {
    const observer = new MutationObserver((changes) => {
      if (changes.some((mutation) => Array.from(mutation.removedNodes).includes(node))) {
        node.setAttribute('data-test-detached', 'true');
      }
    });
    observer.observe(node.parentElement!, { childList: true });
  });
  const x = bounds.x + bounds.width * 0.8;
  const y = bounds.y + bounds.height / 2;
  const input = isMobile && browserName === 'chromium' ? await page.context().newCDPSession(page) : null;
  if (input) {
    await input.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] });
    for (let step = 1; step <= 8; step++) {
      await input.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x: x - bounds.width * step / 20, y }] });
    }
  } else {
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x - bounds.width * 0.4, y, { steps: 8 });
  }
  const offset = await viewport.evaluate((node) => node.scrollLeft / node.clientWidth);
  expect(offset).toBeGreaterThan(1.3);
  expect(offset).toBeLessThan(1.5);
  if (input) {
    await input.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
    await input.detach();
  } else await page.mouse.up();
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  expect(await viewport.locator('[data-comic-spread-slot="current"]').getAttribute('data-test-detached')).toBeNull();
  expect(await viewport.evaluate((node) => node.scrollLeft)).toBe(bounds.width);
});

test('comic zoom keeps keyboard navigation and starts a new page at the top', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { zoom: 1.5 }
  })));
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  const slot = page.locator('[data-comic-spread-slot="current"]');
  await expect(slot).toHaveCSS('overflow', 'auto');
  await slot.evaluate((node) => { node.scrollTop = 150; });
  await expect(slot).toHaveJSProperty('scrollTop', 150);
  await page.keyboard.press('ArrowRight');
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  await expect(slot).toHaveJSProperty('scrollTop', 0);
});

async function expectComicPixel(page: Page, pageIndex: number, expected: [number, number, number, number]) {
  const image = page.locator(`[data-comic-view="true"] [data-comic-page-index="${pageIndex}"] img`);
  await expect(image).toHaveJSProperty('naturalWidth', 320);
  await expect(image).toHaveJSProperty('naturalHeight', 480);
  await expect.poll(async () => image.evaluate((element) => {
    const source = element as HTMLImageElement;
    const canvas = document.createElement('canvas');
    canvas.width = 1;
    canvas.height = 1;
    const context = canvas.getContext('2d');
    if (!context || source.naturalWidth !== 320 || source.naturalHeight !== 480) return null;
    context.drawImage(source, 0, 0, 1, 1);
    return Array.from(context.getImageData(0, 0, 1, 1).data);
  })).toEqual(expected);
}
