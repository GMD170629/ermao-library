import { expect, test, type Page, type Route } from '@playwright/test';
import sharp from 'sharp';
import { checkReaderImageSave, checkSharedReadingControls, withStandaloneReader } from './reader-controls';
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
  // Thumbnail requests may originate in the service worker after it takes control.
  await context.route('**/api/resources/*/previews/**', route =>
    route.fulfill({ contentType: 'image/png', body: comicPages[0] }));
  await context.addCookies([{ name: 'shuku_session', value: 'comic-e2e-session', domain: new URL(baseURL ?? 'http://127.0.0.1:3100').hostname, path: '/' }]);
});

function bootstrap(pageCount = 2, progressSnapshot: unknown = null, resourceId = 'comic-resource') {
  const resource = {
    id: resourceId, bookId: 'comic-book', title: '全本', resourceIndex: null,
    sortOrder: 0, format: 'IMAGE_DIR', readerType: 'comic', pageCount,
    chapterCount: null, durationMs: null, trackCount: null, progress: 0,
    resourceCompleted: false, lastReadAt: null
  };
  return { ok: true, data: {
    schemaVersion: 5, userId: 'user-e2e', readerType: 'comic', sourceFormat: 'image_dir',
    resourceUrl: `/api/reader/v5/resources/${resourceId}/publication`,
    publication: {
      kind: 'comic',
      manifestUrl: `/api/reader/v5/resources/${resourceId}/comic/manifest`,
      pageUrlTemplate: `/api/reader/v5/resources/${resourceId}/comic/pages/{pageIndex}`,
      imageVariants: ['original', 'data-saver']
    },
    book: { id: 'comic-book', title: 'Comic E2E', author: 'Test', coverUrl: null },
    resourceCompleted: false,
    resource,
    availableResources: [resource],
    assets: Array.from({ length: pageCount }, (_, pageIndex) => ({
      id: `page-${pageIndex}`, title: `Page ${pageIndex + 1}`,
      resourceId, sourceNodeId: `page-source-${pageIndex}`,
      role: 'PAGE', mimeType: 'image/png', sizeBytes: comicPages[pageIndex % comicPages.length].length,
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
    progressSnapshot,
    progressPercent: 0
  } };
}

function manifest(pageCount = 2, resourceId = 'comic-resource') {
  return { ok: true, data: {
    schemaVersion: 2, kind: 'comic', resourceId,
    revision: `sha256:${'b'.repeat(64)}`, sourceFormat: 'image_dir',
    pageCount,
    readingOrder: Array.from({ length: pageCount }, (_, pageIndex) => ({
      pageIndex, resourceHref: `pages/${pageIndex}`, title: `Page ${pageIndex + 1}`,
      mediaType: 'image/png', width: 320, height: 480, sizeBytes: comicPages[pageIndex % comicPages.length].length
    }))
  } };
}

async function installRoutes(page: Page, pageCount = 2, progressSnapshot: unknown = null, firstPage = comicPages[0]) {
  const writes: unknown[] = [];
  const requests: string[] = [];
  let releaseSecondPage!: () => void;
  const secondPageReleased = new Promise<void>((resolve) => { releaseSecondPage = resolve; });
  await page.route('**/api/**', async (route: Route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    requests.push(pathname);
    if (pathname.endsWith('/bootstrap')) {
      const payload = bootstrap(pageCount, progressSnapshot);
      payload.data.assets[0].sizeBytes = firstPage.length;
      return route.fulfill({ json: payload });
    }
    if (pathname.endsWith('/comic/manifest')) {
      const payload = manifest(pageCount);
      payload.data.readingOrder[0].sizeBytes = firstPage.length;
      return route.fulfill({ json: payload });
    }
    if (pathname.includes('/previews/')) return route.fallback();
    if (pathname.endsWith('/comic/pages/0')) {
      return route.fulfill({ contentType: 'image/png', body: firstPage });
    }
    if (pathname.endsWith('/comic/pages/1')) {
      await secondPageReleased;
      return route.fulfill({ contentType: 'image/png', body: comicPages[1] });
    }
    if (pathname.includes('/comic/pages/')) {
      return route.fulfill({ contentType: 'image/png', body: comicPages[0] });
    }
    if (pathname.endsWith('/bookmarks')) return route.fulfill({ json: { ok: true, data: { bookmarks: [] } } });
    if (pathname.endsWith('/progress')) {
      if (request.method() === 'GET') {
        return route.fulfill({ json: { ok: true, data: { schemaVersion: 5, progressSnapshot } } });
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

function nativeComicBookmark(number: number, numbered: boolean) {
  const href = `pages/${number - 1}`;
  return {
    id: `comic:position:${href}:${number - 1}`, label: 'Original page', createdAt: '2026-07-19T00:00:00.000Z',
    position: {
      locator: {
        href, type: 'image/png', locations: { progression: 0, ...(numbered ? { position: number } : {}) },
        extension: { keep: 'untouched' }
      },
      presentation: {
        displayPercent: 42, totalProgression: 0.42, currentHref: href, chapter: null,
        page: { number, total: 42 }, playback: null
      }
    }
  };
}

function nativeProgress(href = 'pages/17') {
  const position = nativeComicBookmark(18, false).position;
  return {
    schemaVersion: 5, revision: 1, clientId: 'android-test',
    mutationId: '5b736a29-dd65-4394-8ed4-88f00e988712',
    capturedAtEpochMillis: Date.now() - 1000, receivedAtEpochMillis: Date.now(),
    position: { ...position, locator: { ...position.locator, href } }
  };
}

async function showComicBookmarks(page: Page) {
  const button = page.getByRole('button', { name: '书签', exact: true });
  if (!await button.isVisible()) {
    const surface = page.locator('[data-comic-view="true"]');
    await surface.click();
  }
  await button.click();
  await expect(page.getByRole('dialog', { name: '书签' })).toBeVisible();
}

test('comic handoff restores Android link, jumps to iOS page and syncs an offline deletion after reload', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 42, nativeProgress());
  releaseSecondPage();
  let offline = false;
  const original = nativeComicBookmark(18, true);
  let server = [nativeComicBookmark(2, false), original];
  const updates: unknown[] = [];
  await page.route('**/api/reader/v5/resources/comic-resource/bookmarks', async (route) => {
    if (offline) return route.abort('internetdisconnected');
    if (route.request().method() === 'PUT') {
      const { bookmarks } = route.request().postDataJSON();
      updates.push(bookmarks);
      server = bookmarks;
    }
    return route.fulfill({ json: { ok: true, data: { bookmarks: server } } });
  });
  const current = (index: number) => page.locator(`[data-comic-view="true"] [data-comic-page-index="${index}"]`);
  const jump = (number: number) => page.getByRole('button', { name: `跳转到书签：第 ${number} 页` });
  await page.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
  await expect(current(17)).toBeVisible();
  await showComicBookmarks(page);
  await expect(jump(18)).toHaveAttribute('aria-current', 'page');
  await jump(2).click();
  await expect(current(1)).toBeVisible();
  await showComicBookmarks(page);
  await jump(18).click();
  await expect(current(17)).toBeVisible();
  await showComicBookmarks(page);
  offline = true;
  await page.getByRole('button', { name: '删除书签：第 18 页' }).click();
  await expect(jump(18)).toHaveCount(0);
  await expect(page.getByText('已保存到本机，待同步')).toBeVisible();
  await page.getByRole('button', { name: '撤销', exact: true }).click();
  await expect(jump(18)).toBeVisible();
  await page.getByRole('button', { name: '移除当前位置书签' }).click();
  await page.reload({ waitUntil: 'domcontentloaded' });
  await expect(current(17)).toBeVisible();
  await showComicBookmarks(page);
  await expect(jump(18)).toHaveCount(0);
  await expect(jump(2)).toBeVisible();
  await expect(page.getByText('已保存到本机，待同步')).toBeVisible();
  server.push(nativeComicBookmark(33, true));
  offline = false;
  await page.evaluate(() => window.dispatchEvent(new Event('online')));
  await expect(page.getByText('已保存到本机，待同步')).toHaveCount(0);
  await expect(jump(33)).toBeVisible();
  expect(updates).toEqual([[nativeComicBookmark(2, false), nativeComicBookmark(33, true)]]);
  await page.getByRole('button', { name: '添加当前位置书签' }).click();
  await expect(jump(18)).toHaveAttribute('aria-current', 'page');
  await expect.poll(() => server[1]?.id).toBe(original.id);
  expect(server[1]?.position.locator).toMatchObject({ href: 'pages/17', locations: { position: 18 } });
});

test('stale comic bookmark deletion retries with the new version and preserves the other device’s edits', async ({ page }) => {
  const { writes, releaseSecondPage } = await installRoutes(page, 42, nativeProgress());
  releaseSecondPage();
  const second = nativeComicBookmark(2, false);
  const current = nativeComicBookmark(18, true);
  const added = nativeComicBookmark(33, true);
  let server = [second, current];
  let version = '"initial"';
  const attempts: { version: string | null; bookmarks: unknown[] }[] = [];
  await page.route('**/api/reader/v5/resources/comic-resource/bookmarks', async (route) => {
    const request = route.request();
    if (request.method() === 'PUT') {
      const expected = await request.headerValue('if-match');
      const { bookmarks } = request.postDataJSON();
      attempts.push({ version: expected, bookmarks });
      if (expected !== version) {
        return route.fulfill({ status: 412, json: { ok: false, error: { code: 'READER_BOOKMARKS_CHANGED' } } });
      }
      server = bookmarks;
      version = '"synced"';
    }
    return route.fulfill({ headers: { ETag: version }, json: { ok: true, data: { bookmarks: server } } });
  });
  await page.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
  await showComicBookmarks(page);
  const remove = (number: number) => page.getByRole('button', { name: `删除书签：第 ${number} 页`, exact: true });
  await expect(remove(2)).toBeVisible();
  await expect(remove(18)).toBeVisible();
  // Another device has removed page 2 and added page 33 since our last GET.
  server = [current, added];
  version = '"changed"';
  await remove(18).click();
  await expect(remove(33)).toBeVisible();
  await expect(remove(2)).toHaveCount(0);
  await expect(remove(18)).toHaveCount(0);
  await expect(page.getByText('已保存到本机，待同步')).toHaveCount(0);
  expect(attempts).toEqual([
    { version: '"initial"', bookmarks: [second] },
    { version: '"changed"', bookmarks: [added] }
  ]);
  expect(server).toEqual([added]);
  expect(writes).toEqual([]);
});

test('comic quick undo, offline addition and failed bookmark jump keep the restored page', async ({ page }) => {
  const { writes, releaseSecondPage } = await installRoutes(page, 42, nativeProgress());
  releaseSecondPage();
  let offline = true;
  const missing = nativeComicBookmark(80, false);
  let server = [missing];
  await page.route('**/api/reader/v5/resources/comic-resource/bookmarks', async (route) => {
    if (offline) return route.abort('internetdisconnected');
    if (route.request().method() === 'PUT') server = route.request().postDataJSON().bookmarks;
    return route.fulfill({ json: { ok: true, data: { bookmarks: server } } });
  });
  const current = page.locator('[data-comic-view="true"] [data-comic-page-index="17"]');
  await page.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
  await expect(current).toBeVisible();
  await page.locator('[data-comic-view="true"]').click();
  await expect(page.getByRole('button', { name: '快速添加书签' })).toHaveCount(0);
  await comicButton(page, '书签').click();
  const add = page.getByRole('button', { name: '添加当前位置书签' });
  await add.click();
  await expect(page.getByRole('button', { name: '移除当前位置书签' })).toHaveAttribute('aria-pressed', 'true');
  await page.getByRole('button', { name: '撤销', exact: true }).click({ timeout: 3500 });
  await expect(add).toHaveAttribute('aria-pressed', 'false');
  await add.click();
  await page.reload({ waitUntil: 'domcontentloaded' });
  await expect(current).toBeVisible();
  await showComicBookmarks(page);
  await expect(page.getByRole('button', { name: '跳转到书签：第 18 页' })).toHaveAttribute('aria-current', 'page');
  await expect(page.getByText('已保存到本机，待同步')).toBeVisible();
  offline = false;
  await page.evaluate(() => window.dispatchEvent(new Event('online')));
  await expect(page.getByText('已保存到本机，待同步')).toHaveCount(0);
  expect(server.map(({ id }) => id)).toEqual([nativeComicBookmark(18, true).id, missing.id]);
  await page.getByRole('button', { name: '跳转到书签：Original page' }).click();
  await expect(page.getByText('无法打开这条书签，已保留当前阅读位置。')).toBeVisible();
  await expect(page.getByRole('dialog', { name: '书签' })).toBeVisible();
  await expect(current).toBeVisible();
  await page.evaluate(() => window.dispatchEvent(new Event('pagehide')));
  expect(writes).toEqual([]);
});

test('comic restore failure and retry never publish page one', async ({ page }) => {
  const { writes, releaseSecondPage } = await installRoutes(page, 42, nativeProgress('pages/missing'));
  releaseSecondPage();
  await page.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
  const error = page.locator('[data-reader-error-code="LOCATION_RESTORE_FAILED"]');
  await expect(error).toContainText('原进度已保留');
  await error.getByRole('button', { name: '重试' }).click();
  await expect(error).toBeVisible();
  await page.evaluate(() => window.dispatchEvent(new Event('pagehide')));
  expect(writes).toEqual([]);
});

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
  await expect(page.locator('[data-reader-controller="bottom-console"]')).toHaveCSS('opacity', '1');
  await page.screenshot({ path: resolve(outputDirectory, '00-controls.png') });
  await comicButton(page, '本页操作').click();
  const tools = page.locator('dialog[data-comic-tools="tools"]');
  await expect(tools).toBeVisible();
  await expect(tools.getByRole('textbox')).toHaveCount(0);
  await expect(tools.getByRole('button', { name: '跳转', exact: true })).toHaveCount(0);
  await expect(tools.getByRole('button', { name: /逐格阅读|局部书签|框选局部画面/ })).toHaveCount(0);
  await expect(tools.getByRole('button', { name: '识别与翻译' })).toBeVisible();
  const rect = (await tools.boundingBox())!;
  expect(rect.width).toBe(411);
  expect(rect.y + rect.height).toBeCloseTo(914, 0);
  await page.screenshot({ path: resolve(outputDirectory, '05-page-tools.png') });
  await tools.getByRole('button', { name: '关闭', exact: true }).click();

  const capturePanel = async (buttonName: string, outputName: string) => {
    await page.getByRole('button', { name: buttonName, exact: true }).click();
    await expect(page.locator('[data-reader-panel-surface="true"]')).toBeVisible();
    await page.screenshot({ path: resolve(outputDirectory, outputName) });
    await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  };

  await capturePanel('目录', '01-toc.png');
  await capturePanel('书签', '02-bookmarks.png');
  await capturePanel('外观', '03-appearance.png');
  await capturePanel('阅读设置', '04-settings.png');
});

test('CB7 and encrypted CBZ reuse the volume key only on its own requests and render portable pages', async ({ page }) => {
  await installRoutes(page);
  const secret = '翻页🔖';
  const key = Buffer.from(secret).toString('base64');
  let locked = true;
  const seen: string[] = [];
  const leaked: string[] = [];
  page.on('request', request => {
    const url = new URL(request.url());
    if (request.url().includes(key) || decodeURI(request.url()).includes(secret) ||
        (request.headers()['x-comic-password'] && !url.pathname.startsWith('/api/reader/v5/resources/comic-resource/comic/'))) {
      leaked.push(url.pathname);
    }
  });
  await page.route('**/comic-resource/bootstrap', route => {
    const result = bootstrap();
    result.data.sourceFormat = locked ? 'cbz' : 'cb7';
    result.data.resource.format = result.data.sourceFormat.toUpperCase();
    result.data.assets = [{ ...result.data.assets[0], role: 'PRIMARY',
      mimeType: locked ? 'application/vnd.comicbook+zip' : 'application/x-7z-compressed' }];
    return route.fulfill({ json: result });
  });
  await page.route('**/comic-resource/comic/**', route => {
    const url = new URL(route.request().url());
    const header = route.request().headers()['x-comic-password'];
    if (locked && header !== key) return route.fulfill({
      status: 422, json: { ok: false, error: { code: header ? 'COMIC_PASSWORD_INVALID' : 'COMIC_PASSWORD_REQUIRED' } }
    });
    if (!locked && header) leaked.push(url.pathname);
    if (url.pathname.endsWith('/manifest')) {
      const result = manifest();
      result.data.sourceFormat = locked ? 'cbz' : 'cb7';
      result.data.readingOrder[0].mediaType = 'image/heic';
      result.data.readingOrder[1].mediaType = 'image/avif';
      return route.fulfill({ json: result });
    }
    const index = Number(url.pathname.split('/').at(-1));
    if (url.searchParams.get('portable') !== 'true') {
      return route.fulfill({ contentType: index === 0 ? 'image/heic' : 'image/avif', body: Buffer.from('source-' + index) });
    }
    seen.push(String(index));
    return route.fulfill({ contentType: 'image/png', body: comicPages[index] });
  });
  await page.goto('/reader/comic-resource');
  const password = page.locator('#comic-password');
  await password.fill('incorrect');
  await password.press('Enter');
  await expect(page.getByText('密码不正确，请重试')).toBeVisible();
  await password.fill(secret);
  await password.press('Enter');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await page.keyboard.press('ArrowRight');
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  expect(seen).toEqual(expect.arrayContaining(['0', '1']));
  const state = await page.evaluate(() => JSON.stringify([localStorage, sessionStorage, document.documentElement.outerHTML]));
  expect(state).not.toContain(secret);
  expect(state).not.toContain(key);
  await openComicPageTools(page);
  await page.getByRole('button', { name: '保存整卷供离线阅读' }).click();
  await expect(page.locator('[data-comic-offline]')).toContainText(/可离线阅读|已保存本卷/);
  const reject = (route: Route) => route.abort('internetdisconnected');
  await page.route('**/api/**', reject);
  await page.reload();
  await expect(password).toHaveValue('');
  await password.fill('incorrect');
  await password.press('Enter');
  await expect(page.getByText('密码不正确，请重试')).toBeVisible();
  await password.fill(secret);
  await password.press('Enter');
  await expect(page.locator('[data-reader-shell="v3"]')).toBeVisible();
  await page.unroute('**/api/**', reject);
  await page.reload();
  await expect(password).toHaveValue('');
  locked = false;
  await page.reload();
  await expect(page.locator('[data-reader-shell="v3"]')).toBeVisible();
  expect(leaked).toEqual([]);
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

test('comic shared reading controls route custom input', async ({ page, context, baseURL, isMobile }) => {
  await checkComicControls(page);
  if (isMobile) await withStandaloneReader(context, baseURL, (_, standalone) => checkComicControls(standalone));
});

async function checkComicControls(page: Page) {
  const start = new Date();
  await page.clock.install({ time: start });
  const { releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/reader/comic-resource');
  await expect(page.locator('[data-comic-page-index="0"]')).toBeVisible();
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  await page.mouse.click(195, 422);
  await checkSharedReadingControls(page);
  await comicButton(page, '关闭面板').click();
  const contents = page.locator('[data-reader-panel-trigger="toc"]:visible');
  await expect(contents).toBeFocused();
  await expect(contents).toHaveCSS('outline-style', 'none');
  await page.keyboard.press('Tab');
  await expect(page.locator('[data-reader-panel-trigger]:focus-visible')).toBeVisible();

  // The custom top-left cell must work before the double-tap window could expire.
  await page.mouse.click(195, 422);
  await expect(page.locator('[data-reader-controller="top-minimal"]')).toHaveAttribute('aria-hidden', 'true');
  await page.clock.pauseAt(new Date(start.getTime() + 60_000));
  await page.mouse.click(60, 160);
  await page.clock.runFor(50);
  await expect(page.locator('[data-reader-panel="appearance"]')).toBeVisible();
  await page.clock.resume();
}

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
  const toolbar = page.locator('[data-reader-top-bar]');
  await expect(toolbar.getByRole('button')).toHaveCount(4);
  expect(await toolbar.getByRole('button').evaluateAll(nodes => nodes.map(node => node.getAttribute('aria-label'))))
    .toEqual(['关闭阅读器', '逐格阅读', '自动阅读', '本页操作']);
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

test('comic keeps the selected physical page through spread, direction, fit and scroll changes', async ({ page, isMobile }) => {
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
  await page.getByRole('button', { name: '阅读方式与页面', exact: true }).click();
  const choose = async (group: string, option: string) => {
    const button = page.getByRole('group', { name: group, exact: true })
      .getByRole('button', { name: option, exact: true });
    if (isMobile) await button.tap();
    else await button.click();
    await expect(button).toHaveAttribute('aria-pressed', 'true');
    await expect(button).toHaveCSS('outline-style', 'none');
  };
  await choose('页面', '双页');
  await choose('阅读方向', '右至左');
  const current = page.locator('[data-comic-view="true"]');
  await expect(current.locator('img')).toHaveCount(2);
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  await choose('页面', '单页');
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
  await page.getByRole('button', { name: '阅读方式与页面', exact: true }).click();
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
    // The viewport bounds update before Chromium composites the resized scroll layer.
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))));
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

const activeComic = (page: Page) => page.locator('[data-comic-view="true"]');
const pageSlot = (page: Page, index: number) => activeComic(page).locator('[data-comic-page-index="' + index + '"]');
const comicButton = (page: Page, name: string) => page.getByRole('button', { name, exact: true });

async function showComicControls(page: Page) {
  if (!await comicButton(page, '目录').isVisible()) {
    await activeComic(page).click();
  }
  await expect(comicButton(page, '目录')).toBeVisible();
}

async function selectComicSetting(page: Page, group: string, option: string) {
  const button = page.getByRole('group', { name: group, exact: true }).getByRole('button', { name: option, exact: true });
  await button.click();
  await expect(button).toHaveAttribute('aria-pressed', 'true');
}

test('comic single taps start turning immediately with double tap off', async ({ page, context, baseURL, isMobile }) => {
  await checkSingleTurn(page, isMobile);
  if (isMobile) await withStandaloneReader(context, baseURL, (_, standalone) => checkSingleTurn(standalone, true));
});

async function checkSingleTurn(page: Page, touch: boolean) {
  const start = new Date();
  await page.clock.install({ time: start });
  const { releaseSecondPage } = await installRoutes(page, 3);
  releaseSecondPage();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  await page.clock.pauseAt(new Date(start.getTime() + 60_000));
  const left = () => pageSlot(page, 0).evaluate(node => node.getBoundingClientRect().left);
  const before = await left();
  if (touch) await page.touchscreen.tap(350, 422);
  else await page.mouse.click(350, 422);
  await page.clock.runFor(80);
  expect(await left()).toBeLessThan(before);
  await page.clock.resume();
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
}

test('child archive shortcuts jump directly to the correct physical page in a nested volume', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 5);
  releaseSecondPage();
  await page.route('**/comic-resource/comic/manifest', route => {
    const data = manifest(5);
    data.data.readingOrder.forEach((item, index) => {
      item.title = ['2.cbz!/2.png', '2.cbz!/10.png', '10.cb7!/1.cbz!/01.png', '10.cb7!/1.cbz!/02.png', '05.png'][index];
    });
    return route.fulfill({ json: data });
  });
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0)).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '目录').click();
  await expect(page.locator('[data-comic-archive]')).toHaveCount(2);
  await comicButton(page, '10.cb7 › 1.cbz').click();
  await expect(pageSlot(page, 2)).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '目录').click();
  await comicButton(page, '2.cbz').click();
  await expect(pageSlot(page, 0)).toBeVisible();
});

test('comic thumbnail peek and slider previews leave the original page untouched until commit', async ({ page }) => {
  const { writes, releaseSecondPage } = await installRoutes(page, 42, nativeProgress());
  releaseSecondPage();
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 17)).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '目录').click();
  const target = page.locator('[data-comic-thumbnail="11"]');
  await target.scrollIntoViewIfNeeded();
  await expect(target.locator('img')).toHaveJSProperty('naturalWidth', 320);
  await target.hover();
  await page.mouse.down();
  const peek = page.locator('[data-comic-preview="peek"]');
  await expect(peek).toHaveAttribute('data-comic-preview-page', '11');
  await expect(peek.locator('img')).toHaveJSProperty('naturalWidth', 320);
  await page.mouse.up();
  await expect(peek).toHaveCount(0);
  await expect(page.locator('[data-comic-thumbnail="17"]')).toHaveAttribute('aria-current', 'location');
  await comicButton(page, '关闭面板').click();
  const slider = page.getByRole('slider', { name: '阅读进度' });
  const bounds = await slider.boundingBox();
  if (!bounds) throw new Error('NO_COMIC_SLIDER');
  await page.mouse.move(bounds.x + bounds.width * 0.4, bounds.y + bounds.height / 2);
  await page.mouse.down();
  await page.mouse.move(bounds.x + bounds.width * 0.8, bounds.y + bounds.height / 2, { steps: 5 });
  const scrub = page.locator('[data-comic-preview="scrub"]');
  await expect(scrub.locator('img')).toHaveJSProperty('naturalWidth', 320);
  const previewIndex = Number(await scrub.getAttribute('data-comic-preview-page'));
  expect(previewIndex).toBeGreaterThan(25);
  await expect(pageSlot(page, 17)).toBeVisible();
  expect(writes).toHaveLength(0);
  await page.mouse.up();
  await expect(scrub).toHaveCount(0);
  await expect(pageSlot(page, previewIndex)).toBeVisible();
  await comicButton(page, '目录').click();
  await target.click();
  await expect(pageSlot(page, 11)).toBeVisible();
  await expect.poll(() => writes.some((entry) =>
    (entry as { position: { locator: { href: string } } }).position.locator.href === 'pages/11')).toBe(true);
});

test('comic RTL metadata, wide halves, trimming, manual pairing and portrait layout survive rotation', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 8);
  releaseSecondPage();
  const wide = await sharp({ create: { width: 600, height: 300, channels: 3, background: 'white' } })
    .composite([{ input: { create: { width: 500, height: 240, channels: 3, background: '#254b72' } }, left: 50, top: 30 }])
    .png().toBuffer();
  const info = manifest(8);
  // A local archive often has no dimensions until the image is decoded.
  await page.route('**/comic/manifest', (route) =>
    route.fulfill({ json: { ...info, data: { ...info.data, readingDirection: 'rtl' } } }));
  await page.route('**/comic/pages/2?*', (route) => route.fulfill({ contentType: 'image/png', body: wide }));
  await page.setViewportSize({ width: 933, height: 512 });
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0)).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '阅读设置').click();
  await comicButton(page, '阅读方式与页面').click();
  const rtl = page.getByRole('group', { name: '阅读方向' }).getByRole('button', { name: '右至左' });
  await expect(rtl).toHaveAttribute('aria-pressed', 'true');
  await selectComicSetting(page, '页面', '双页');
  await selectComicSetting(page, '宽图阅读', '先右后左');
  await page.getByText('自动裁去黑白边', { exact: true }).click();
  await comicButton(page, '返回阅读设置').click();
  await comicButton(page, '关闭面板').click();
  await expect(activeComic(page).locator('img')).toHaveCount(2);
  await page.keyboard.press('ArrowLeft');
  await expect(pageSlot(page, 2)).toHaveAttribute('data-comic-slice', 'right');
  await expect(pageSlot(page, 2)).toHaveAttribute('data-comic-region', /^0\.5,0\./);
  await expect(activeComic(page).locator('img')).toHaveCount(1);
  await page.keyboard.press('ArrowLeft');
  await expect(pageSlot(page, 2)).toHaveAttribute('data-comic-slice', 'left');
  await page.keyboard.press('ArrowLeft');
  await expect(pageSlot(page, 3)).toBeVisible();
  await expect(pageSlot(page, 4)).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '第 4 页单独显示').click();
  await expect(activeComic(page).locator('img')).toHaveCount(1);
  await comicButton(page, '下一页').click();
  await expect(pageSlot(page, 4)).toBeVisible();
  await expect(pageSlot(page, 5)).toBeVisible();
  await comicButton(page, '上一页').click();
  await comicButton(page, '恢复第 4 页配对').click();
  await expect(pageSlot(page, 4)).toBeVisible();
  await page.setViewportSize({ width: 412, height: 892 });
  await expect(activeComic(page).locator('img')).toHaveCount(1);
  await expect(pageSlot(page, 3)).toBeVisible();
  await page.setViewportSize({ width: 933, height: 512 });
  await expect(activeComic(page).locator('img')).toHaveCount(2);
  await expect(pageSlot(page, 3)).toBeVisible();
});

test('comic retries only the failed side and refreshes the manifest after a revision mismatch', async ({ page }) => {
  const { requests, releaseSecondPage } = await installRoutes(page, 6);
  releaseSecondPage();
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { spreadMode: 'double' }
  })));
  let firstFailure = true;
  let stale = false;
  let reloaded = false;
  await page.route('**/comic/manifest', (route) => {
    const next = manifest(6);
    if (reloaded) next.data.revision = 'sha256:' + 'a'.repeat(64);
    return route.fulfill({ json: next });
  });
  let retries = 0;
  await page.route('**/comic/pages/1?*', (route) => {
    if (firstFailure) {
      firstFailure = false;
      return route.fulfill({ status: 503 });
    }
    retries++;
    return route.fulfill({ contentType: 'image/png', body: comicPages[1] });
  });
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  const firstImage = await pageSlot(page, 0).locator('img').elementHandle();
  await comicButton(page, '重试第 2 页').click();
  await expectComicPixel(page, 1, [240, 128, 32, 255]);
  expect(await pageSlot(page, 0).locator('img').evaluate((image, original) => image === original, firstImage)).toBe(true);
  expect(requests.filter((url) => url.endsWith('/comic/pages/0'))).toHaveLength(1);
  expect(retries).toBe(1);
  await page.route('**/comic/pages/4?*', (route) => {
    if (reloaded) return route.fulfill({ contentType: 'image/png', body: comicPages[0] });
    stale = true;
    return route.fulfill({ status: 412 });
  });
  await page.keyboard.press('ArrowRight');
  await expect.poll(() => stale).toBe(true);
  await expect(page.getByText('本卷内容已更新，请刷新卷册。', { exact: true })).toBeVisible();
  reloaded = true;
  await comicButton(page, '刷新卷册').click();
  await expect(activeComic(page).locator('img').first()).toHaveAttribute('src', /sha256%3Aa{64}/);
});

async function installComicSeries(page: Page) {
  const { releaseSecondPage, writes } = await installRoutes(page);
  releaseSecondPage();
  const entries = [
    { id: 'vol-10', number: 10, count: 2 }, { id: 'vol-2', number: 2, count: 3 },
    { id: 'vol-25', number: 2.5, count: 2 }
  ];
  const resources = entries.map(({ id, number, count }, index) => ({
    ...bootstrap(count, null, id).data.resource, title: '第' + number + '卷', resourceIndex: number, sortOrder: index
  }));
  for (const row of resources) {
    const response = bootstrap(row.pageCount, null, row.id);
    await page.route('**/' + row.id + '/bootstrap', (route) =>
      route.fulfill({ json: { ok: true, data: { ...response.data, resource: row, availableResources: resources } } }));
    await page.route('**/' + row.id + '/comic/manifest', (route) => route.fulfill({ json: manifest(row.pageCount, row.id) }));
  }
  return writes;
}

test('comic series follows decimal volume numbers in both directions without end controls', async ({ page }) => {
  const writes = await installComicSeries(page);
  await page.goto('/reader/vol-2?page=2');
  await expect(pageSlot(page, 2).locator('img')).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '下一页').click();
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('PageUp');
  await expect(page).toHaveURL(/\/reader\/vol-2$/);
  await expect(pageSlot(page, 2)).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(pageSlot(page, 1)).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(page).toHaveURL(/\/reader\/vol-10$/);
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(pageSlot(page, 1)).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(page.locator('[data-reader-volumes]')).toHaveCount(0);
  await expect(page.getByText(/已到最后一卷|返回目录|继续下一卷|正在打开《/)).toHaveCount(0);
  await expect(page).toHaveURL(/\/reader\/vol-10$/);
  await expect.poll(() => writes.length).toBeGreaterThan(0);
});

test('comic series RTL swipes return to the last slice of a wide final page', async ({ page, isMobile, browserName }) => {
  await installComicSeries(page);
  const wide = await sharp({ create: { width: 600, height: 300, channels: 3, background: '#254b72' } }).png().toBuffer();
  await page.route('**/vol-2/comic/pages/2?*', (route) => route.fulfill({ contentType: 'image/png', body: wide }));
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { direction: 'rtl', widePageMode: 'rtl' }
  })));
  await page.setViewportSize({ width: 390, height: 720 });
  await page.goto('/reader/vol-25');
  await expect(pageSlot(page, 0).locator('img')).toBeVisible();
  const swipe = async (from: number, to: number) => {
    if (isMobile && browserName === 'chromium') {
      const cdp = await page.context().newCDPSession(page);
      await cdp.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x: from, y: 320 }] });
      for (let point = 1; point <= 6; point++) {
        await cdp.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x: from + point * (to - from) / 6, y: 320 }] });
      }
      await cdp.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
      await cdp.detach();
    } else {
      await page.mouse.move(from, 320);
      await page.mouse.down();
      await page.mouse.move(to, 320, { steps: 6 });
      await page.mouse.up();
    }
  };
  await swipe(340, 40);
  await expect(page).toHaveURL(/\/reader\/vol-2$/);
  await expect(pageSlot(page, 2)).toHaveAttribute('data-comic-slice', 'left');
  await swipe(40, 340);
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  await expect(pageSlot(page, 0)).toBeVisible();
  await expect(page.getByText(/已到最后一卷|返回目录|继续下一卷|正在打开《/)).toHaveCount(0);
});

test('comic series uses the incoming volume reading direction when there is no manual override', async ({ page }) => {
  await installComicSeries(page);
  const info = manifest(2, 'vol-25');
  await page.route('**/vol-25/comic/manifest', (route) =>
    route.fulfill({ json: { ...info, data: { ...info.data, readingDirection: 'rtl' } } }));
  await page.goto('/reader/vol-2?page=2');
  await expect(pageSlot(page, 2)).toBeVisible();
  await page.keyboard.press('ArrowRight');
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('ArrowLeft');
  await expect(pageSlot(page, 1)).toBeVisible();
});

test('comic series preloads one first page, commits the previous position and starts the new volume only on a turn', async ({ page }) => {
  await installComicSeries(page);
  const images: string[] = [];
  const positions: string[] = [];
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname;
    if (path.includes('/vol-25/comic/pages/')) images.push(path);
    if (request.method() !== 'GET' && path.endsWith('/progress')) {
      positions.push(path.split('/').at(-2) + ':' + request.postDataJSON().position.presentation.page.number);
    }
  });
  await page.goto('/reader/vol-2');
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(pageSlot(page, 1)).toBeVisible();
  await expect.poll(() => images.length).toBe(1);
  expect(images[0]).toMatch(/pages\/0$/);
  expect(positions.find((value) => value.startsWith('vol-25'))).toBeUndefined();
  await page.keyboard.press('PageDown');
  await expect(pageSlot(page, 2)).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  await expect(pageSlot(page, 0).locator('img')).toHaveJSProperty('naturalWidth', 320);
  await expect.poll(() => positions).toContain('vol-2:3');
  await expect.poll(() => positions).toContain('vol-25:1');
  expect(images.filter((path) => path.endsWith('/0'))).toHaveLength(1);
});

test('comic series cancels failed opens before replacing the active spread', async ({ page }) => {
  const writes = await installComicSeries(page);
  let failed = true;
  await page.route('**/vol-25/comic/pages/0**', (route) => failed ? route.fulfill({ status: 404 }) : route.fallback());
  await page.goto('/reader/vol-2?page=2');
  await expect(pageSlot(page, 2)).toBeVisible();
  const attempt = page.waitForResponse((response) => response.url().includes('vol-25/comic/pages/0'));
  await page.keyboard.press('PageDown');
  await attempt;
  await expect(page.locator('main')).toHaveCount(1);
  await expect(page).toHaveURL(/\/reader\/vol-2\?page=2$/);
  await expect(pageSlot(page, 2)).toBeVisible();
  expect(writes).toHaveLength(0);
  failed = false;
  await page.keyboard.press('PageDown');
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  await expect(pageSlot(page, 0)).toBeVisible();
});

test('comic series scrolls past both volume edges only on fresh input', async ({ page }) => {
  await installComicSeries(page);
  await page.setViewportSize({ width: 380, height: 560 });
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { flow: 'scrolled' }
  })));
  await page.goto('/reader/vol-2?page=2');
  const strip = page.locator('[data-comic-continuous="true"]');
  await expect(strip.locator('[data-comic-continuous-page="2"] img')).toHaveJSProperty('naturalWidth', 320);
  await strip.evaluate((node) => { node.scrollTop = node.scrollHeight; });
  await page.mouse.move(180, 280);
  await expect(page).toHaveURL(/\/vol-2\?page=2$/);
  await page.mouse.wheel(0, 200);
  await expect(page).toHaveURL(/\/vol-25$/);
  await expect(strip).toHaveAttribute('data-comic-continuous-current', '0');
  await page.mouse.wheel(0, -200);
  await expect(page).toHaveURL(/\/vol-2$/);
  await expect(strip).toHaveAttribute('data-comic-continuous-current', '2');
  await expect.poll(() => strip.evaluate((node) => node.scrollHeight - node.clientHeight - node.scrollTop)).toBeLessThanOrEqual(1);
  await expect(page.getByText(/已到最后一卷|返回目录|继续下一卷/)).toHaveCount(0);
});

test('comic series keeps scrolling in the next volume and still pauses on touch', async ({ page }) => {
  await installComicSeries(page);
  await page.setViewportSize({ width: 380, height: 560 });
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { flow: 'scrolled', scrollSpeed: 100 }
  })));
  await page.goto('/reader/vol-2?page=2');
  const stream = page.locator('[data-comic-continuous="true"]');
  await expect(stream.locator('[data-comic-continuous-page="2"] img')).toHaveJSProperty('naturalWidth', 320);
  await stream.evaluate((node) => { node.scrollTop = node.scrollHeight - node.clientHeight - 8; });
  await stream.click();
  await comicButton(page, '自动阅读').click();
  await comicButton(page, '开始滚屏').click();
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  const offset = () => stream.evaluate((node) => node.scrollTop);
  await expect.poll(offset).toBeGreaterThan(28);
  await stream.click();
  await page.waitForTimeout(120);
  const paused = await offset();
  await page.waitForTimeout(350);
  expect(await offset()).toBe(paused);
});

test('comic series carries auto reading into the next volume', async ({ page }) => {
  await installComicSeries(page);
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { turnSeconds: 1 }
  })));
  await page.goto('/reader/vol-2?page=2');
  await expect(pageSlot(page, 2)).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '自动阅读').click();
  await comicButton(page, '开始翻页').click();
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  await expect(pageSlot(page, 1)).toBeVisible();
  await expect(page).toHaveURL(/\/reader\/vol-10$/);
  await expect(pageSlot(page, 1)).toBeVisible();
  await expect(page.locator('[data-reader-auto]')).toHaveCount(0);
});

test('comic volume end stays free of prompts and the directory only lists volumes of the same book', async ({ page }) => {
  const { writes, releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  const response = bootstrap();
  const resource = response.data.resource;
  const resources = [
    { ...resource, id: 'comic-next', title: '第三卷', sortOrder: 3, progress: 44, lastReadAt: '2026-09-09T14:00:00Z' },
    { ...resource, sortOrder: 1 },
    { ...resource, id: 'not-in-this-book', title: '另一部漫画', sortOrder: 2, bookId: 'other-book' },
    { ...resource, id: 'comic-prev', title: '第一卷', sortOrder: 0 }
  ];
  await page.route('**/comic-resource/bootstrap', (route) =>
    route.fulfill({ json: { ok: true, data: { ...response.data, availableResources: resources } } }));
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0)).toBeVisible();
  await showComicControls(page);
  const volumes = page.locator('[data-reader-volumes]');
  await expect(volumes).toHaveCount(0);
  await expect(comicButton(page, '上一卷')).toHaveCount(0);
  await expect(comicButton(page, '下一卷')).toHaveCount(0);
  await page.goto('/reader/comic-resource?page=1');
  await expect(pageSlot(page, 1)).toBeVisible();
  await showComicControls(page);
  await expect(volumes).toHaveCount(0);
  await expect(page.getByText(/已到最后一卷|返回目录|从头读|第三卷/)).toHaveCount(0);
  await page.keyboard.press('ArrowRight');
  await expect(pageSlot(page, 1)).toBeVisible();
  await expect(volumes).toHaveCount(0);
  expect(writes).toHaveLength(0);
  await comicButton(page, '目录').click();
  await expect(page.getByRole('dialog', { name: '目录' })).toBeVisible();
  await expect(page.getByText('另一部漫画')).toHaveCount(0);
  await expect(page.getByText('第三卷', { exact: true })).toBeVisible();
  await comicButton(page, '关闭面板').click();
  await expect(volumes).toHaveCount(0);
});

test('comic volume opened from the directory restores its unsynced local position without a prompt', async ({ page }) => {
  const { writes, releaseSecondPage } = await installRoutes(page, 4);
  releaseSecondPage();
  const attempted = new Set<string>();
  let percent = 0;
  await page.route('**/comic-resource/progress', async (route) => {
    if (route.request().method() === 'GET') return route.fallback();
    const body = route.request().postDataJSON();
    attempted.add(body.mutationId);
    percent = Math.round(body.position.presentation.displayPercent);
    await route.abort('connectionfailed');
  });
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('ArrowRight');
  await expect(pageSlot(page, 1)).toBeVisible();
  await expect.poll(() => percent).toBeGreaterThan(0);
  const prior = bootstrap(2, null, 'comic-prior');
  prior.data.availableResources.push({ ...bootstrap(4).data.resource, title: '第二卷', sortOrder: 1 });
  await page.route('**/comic-prior/bootstrap', (route) => route.fulfill({ json: prior }));
  await page.route('**/comic-prior/comic/manifest', (route) => route.fulfill({ json: manifest(2, 'comic-prior') }));
  await page.goto('/reader/comic-prior?page=1');
  await expect(pageSlot(page, 1)).toBeVisible();
  await showComicControls(page);
  const volumes = page.locator('[data-reader-volumes]');
  await expect(volumes).toHaveCount(0);
  expect(writes).toHaveLength(0);
  expect(attempted.size).toBe(1);
  await comicButton(page, '目录').click();
  await page.getByText('第二卷', { exact: true }).click();
  await expect(page).toHaveURL(/\/reader\/comic-resource$/);
  await expect(pageSlot(page, 1)).toBeVisible();
  expect(attempted.size).toBe(1);
});

test('comic scrolling after a mode change saves the line in a long image and restores it on a different screen', async ({ page }) => {
  const { writes } = await installRoutes(page, 1);
  const tall = await sharp({ create: { width: 320, height: 4200, channels: 3, background: '#254b72' } }).png().toBuffer();
  await page.route('**/comic/pages/0?*', (route) => route.fulfill({ contentType: 'image/png', body: tall }));
  await page.setViewportSize({ width: 420, height: 880 });
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0).locator('img')).toHaveJSProperty('naturalHeight', 4200);
  await showComicControls(page);
  await comicButton(page, '阅读设置').click();
  await comicButton(page, '阅读方式与页面').click();
  await selectComicSetting(page, '阅读方式', '竖向连续');
  await comicButton(page, '返回阅读设置').click();
  await comicButton(page, '关闭面板').click();
  const stream = page.locator('[data-comic-continuous="true"]');
  const relative = () => stream.evaluate((node) => node.scrollTop / node.scrollHeight);
  await expect(stream.locator('img')).toHaveJSProperty('naturalHeight', 4200);
  await expect(comicButton(page, '下一页')).toBeEnabled();
  await expect(page.locator('[data-reader-volumes]')).toHaveCount(0);
  await stream.evaluate((node) => { node.scrollTop = node.scrollHeight * 0.42; });
  type Mutation = { position: { locator: { locations: { progression: number } } } };
  await expect.poll(() => (writes.at(-1) as Mutation | undefined)?.position.locator.locations.progression).toBeCloseTo(0.42, 2);
  const saved = (writes.at(-1) as Mutation).position;
  await page.setViewportSize({ width: 860, height: 440 });
  await expect.poll(relative).toBeCloseTo(0.42, 2);
  const count = writes.length;
  const snapshot = { ...nativeProgress('pages/0'), revision: 12, position: saved };
  await page.route('**/comic-resource/bootstrap', (route) => route.fulfill({ json: bootstrap(1, snapshot) }));
  await page.route('**/comic-resource/progress', (route) => route.request().method() === 'GET'
    ? route.fulfill({ json: { ok: true, data: { schemaVersion: 5, progressSnapshot: snapshot } } }) : route.fallback());
  // Simulate a receiving device with no preferences for this book.
  await page.evaluate(() => {
    for (const key of Object.keys(localStorage)) {
      if (key.startsWith('shuku:reader:device-defaults:')) localStorage.removeItem(key);
    }
  });
  await page.reload();
  await expect(stream.locator('img')).toHaveJSProperty('naturalHeight', 4200);
  await expect.poll(relative).toBeCloseTo(0.42, 2);
  expect(writes).toHaveLength(count);
  await stream.evaluate((node) => { node.scrollTop = node.scrollHeight; });
  await expect.poll(() => (writes.at(-1) as Mutation).position.locator.locations.progression).toBeGreaterThan(0.9);
  await stream.click({ position: { x: 430, y: 200 } });
  await expect(page.getByText(/已到最后一卷|返回目录/)).toHaveCount(0);
  await expect(page.locator('[data-reader-volumes]')).toHaveCount(0);
});

function guidedComicPage() {
  return sharp({ create: { width: 320, height: 480, channels: 3, background: 'white' } })
    .composite(['#3060e0', '#f08020', '#209060', '#8020c0'].map((background, i) => ({
      input: { create: { width: 142, height: 222, channels: 3 as const, background } },
      left: 10 + (i % 2) * 158, top: 10 + Math.floor(i / 2) * 238
    }))).png().toBuffer();
}

async function installGuidedComic(page: Page) {
  const result = await installRoutes(page, 2, null, await guidedComicPage());
  result.releaseSecondPage();
  await page.setViewportSize({ width: 411, height: 914 });
  await page.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
  await expect(pageSlot(page, 0).locator('img')).toHaveJSProperty('naturalWidth', 320);
  return result;
}

async function expectGuideColor(page: Page, hex: string) {
  await expect(page.locator('[data-comic-guided]')).toBeVisible();
  await expect.poll(async () => {
    const { width, height } = page.viewportSize()!;
    const rgb = await sharp(await page.screenshot({
      clip: { x: Math.floor(width / 2), y: Math.floor(height / 2), width: 1, height: 1 }, scale: 'css'
    })).removeAlpha().raw().toBuffer();
    return rgb.toString('hex');
  }).toBe(hex);
}

test('guided comic moves across panels on the decoded page, restores focus and exits to the physical page', async ({ page }) => {
  const { requests, writes } = await installGuidedComic(page);
  await showComicControls(page);
  const count = () => requests.filter(p => p.endsWith('/comic/pages/0')).length;
  const before = count();
  await comicButton(page, '逐格阅读').click();
  await expectGuideColor(page, '3060e0');
  await page.keyboard.press('PageDown');
  await expectGuideColor(page, 'f08020');
  await showComicControls(page);
  await expect(page.getByText('第 1 页 · 第 2 / 4 格')).toBeVisible();
  await expect(comicButton(page, '自动阅读')).toHaveCount(0);
  await page.getByLabel('所有未指定阅读方向的漫画').click();
  await page.getByRole('option', { name: '右至左' }).click();
  await expect(page.getByText('第 1 页 · 第 1 / 4 格')).toBeVisible();
  await expectGuideColor(page, 'f08020');
  expect(count()).toBe(before);
  expect(writes).toHaveLength(0);
  await page.reload();
  await expectGuideColor(page, 'f08020');
  await page.setViewportSize({ width: 914, height: 411 });
  await expectGuideColor(page, 'f08020');
  await page.setViewportSize({ width: 411, height: 914 });
  await page.keyboard.press('ArrowLeft');
  await expectGuideColor(page, '3060e0');
  await page.keyboard.press('PageDown');
  await expectGuideColor(page, '8020c0');
  await page.keyboard.press('PageDown');
  await expectGuideColor(page, '209060');
  await page.keyboard.press('PageDown');
  await expect(pageSlot(page, 1)).toBeVisible();
  await showComicControls(page);
  await expect(page.getByText('第 2 页 · 整页')).toBeVisible();
  await page.keyboard.press('PageUp');
  await expectGuideColor(page, '209060');
  await page.keyboard.press('Escape');
  await expect(page.locator('[data-comic-guided]')).toHaveCount(0);
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.reload();
  await expect(pageSlot(page, 0)).toBeVisible();
  await expect(page.locator('[data-comic-guided]')).toHaveCount(0);
});

test('guided comic crosses a volume only after its last panel and returns to that panel', async ({ page }) => {
  await installComicSeries(page);
  const panels = await guidedComicPage();
  await page.route('**/vol-2/comic/pages/2?*', route => route.fulfill({ contentType: 'image/png', body: panels }));
  await page.route('**/vol-25/comic/pages/0?*', route => route.fulfill({ contentType: 'image/png', body: panels }));
  await page.setViewportSize({ width: 411, height: 914 });
  await page.goto('/reader/vol-2?page=2');
  await expect(pageSlot(page, 2).locator('img')).toHaveJSProperty('naturalWidth', 320);
  await showComicControls(page);
  await comicButton(page, '逐格阅读').click();
  await expectGuideColor(page, '3060e0');
  for (const color of ['f08020', '209060', '8020c0']) {
    await page.keyboard.press('PageDown');
    await expectGuideColor(page, color);
    await expect(pageSlot(page, 2)).toBeVisible();
  }
  await page.keyboard.press('PageDown');
  await expect(page).toHaveURL(/\/reader\/vol-25$/);
  await expectGuideColor(page, '3060e0');
  await page.keyboard.press('PageUp');
  await expect(page).toHaveURL(/\/reader\/vol-2$/);
  await expectGuideColor(page, '8020c0');
  await page.keyboard.press('PageUp');
  await expectGuideColor(page, '209060');
});

test('guided comic double tap selects the second page of a spread and restores the pair', async ({ page }) => {
  await installGuidedComic(page);
  await page.setViewportSize({ width: 914, height: 411 });
  await showComicControls(page);
  await comicButton(page, '阅读设置').click();
  await comicButton(page, '操作设置').click();
  await selectComicSetting(page, '双击操作', '逐格阅读');
  await comicButton(page, '返回阅读设置').click();
  await comicButton(page, '阅读方式与页面').click();
  await selectComicSetting(page, '页面', '双页');
  await comicButton(page, '返回阅读设置').click();
  await comicButton(page, '关闭面板').click();
  await expect(pageSlot(page, 1).locator('img')).toHaveJSProperty('naturalWidth', 320);
  // Closing settings leaves the toolbar up. Dismiss it before the double tap.
  await expect(comicButton(page, '目录')).toBeVisible();
  await activeComic(page).click();
  await expect(comicButton(page, '目录')).toBeHidden();
  await pageSlot(page, 1).dblclick();
  await expectGuideColor(page, 'f08020');
  await expect(pageSlot(page, 1)).toBeVisible();
  await expect(pageSlot(page, 0)).toHaveCount(0);
  await page.keyboard.press('PageUp');
  await expectGuideColor(page, '8020c0');
  await page.keyboard.press('Escape');
  await expect(pageSlot(page, 0)).toBeVisible();
  await expect(pageSlot(page, 1)).toBeVisible();
  await expect(page.locator('[data-comic-guided]')).toHaveCount(0);
});

test('guided comic preserves the reading line in continuous mode when only the panel changes', async ({ page }) => {
  const { writes } = await installGuidedComic(page);
  await page.setViewportSize({ width: 450, height: 560 });
  await showComicControls(page);
  await comicButton(page, '阅读设置').click();
  await comicButton(page, '阅读方式与页面').click();
  await selectComicSetting(page, '阅读方式', '竖向连续');
  await comicButton(page, '返回阅读设置').click();
  await comicButton(page, '关闭面板').click();
  const stream = page.locator('[data-comic-continuous="true"]');
  const first = stream.locator('[data-comic-continuous-page="0"] img');
  await expect(first).toHaveJSProperty('naturalWidth', 320);
  const decoded = await first.elementHandle();
  await stream.evaluate(node => { node.scrollTop = 132; });
  await expect.poll(() => writes.length).toBeGreaterThan(0);
  const count = writes.length;
  await comicButton(page, '逐格阅读').click();
  await expectGuideColor(page, '3060e0');
  await page.keyboard.press('PageDown');
  await expectGuideColor(page, 'f08020');
  await page.keyboard.press('Escape');
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '0');
  await expect.poll(() => stream.evaluate(node => node.scrollTop)).toBeCloseTo(132, 0);
  expect(await first.evaluate((image, before) => image === before, decoded)).toBe(true);
  expect(writes).toHaveLength(count);
  // The second physical page is now at the reading line, with the previous page still visible above it.
  await stream.evaluate(node => { node.scrollTop = 600; });
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '1');
  if (!await comicButton(page, '逐格阅读').isVisible()) await stream.click();
  await comicButton(page, '逐格阅读').click();
  await expectGuideColor(page, 'f08020');
  await expect(pageSlot(page, 1)).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '1');
  await expect.poll(() => stream.evaluate(node => node.scrollTop)).toBeCloseTo(600, 0);
  if (!await comicButton(page, '逐格阅读').isVisible()) await stream.click();
  await comicButton(page, '逐格阅读').click();
  await expectGuideColor(page, 'f08020');
  await page.keyboard.press('PageUp');
  await expectGuideColor(page, '8020c0');
  await expect(first).toHaveCount(0);
  await page.keyboard.press('Escape');
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '0');
  await expect(stream).toHaveJSProperty('scrollTop', 0);
});

test('guided comic supports opt-in double tap, two-finger overview, swipe and pinch to exit', async ({ page, isMobile }) => {
  test.skip(!isMobile, 'Requires the mobile Chromium touch protocol');
  await installGuidedComic(page);
  await showComicControls(page);
  await comicButton(page, '阅读设置').click();
  await comicButton(page, '操作设置').click();
  const choices = page.getByRole('group', { name: '双击操作' });
  await expect(choices.getByRole('button', { name: '关闭' })).toHaveAttribute('aria-pressed', 'true');
  await selectComicSetting(page, '双击操作', '逐格阅读');
  await page.reload();
  await expect(pageSlot(page, 0).locator('img')).toHaveJSProperty('naturalWidth', 320);
  await page.mouse.dblclick(302, 340);
  await expectGuideColor(page, 'f08020');
  const cdp = await page.context().newCDPSession(page);
  const touch = (type: 'touchStart' | 'touchMove' | 'touchEnd', xs: number[]) =>
    cdp.send('Input.dispatchTouchEvent', { type, touchPoints: xs.map((x, id) => ({ x, y: 375, id })) });
  await touch('touchStart', [145, 265]);
  await expect(page.locator('[data-comic-overview]')).toBeVisible();
  await touch('touchEnd', []);
  await expect(page.locator('[data-comic-overview]')).toHaveCount(0);
  await expectGuideColor(page, 'f08020');
  await touch('touchStart', [330]);
  await touch('touchMove', [230]);
  await touch('touchMove', [52]);
  await touch('touchEnd', []);
  await expectGuideColor(page, '209060');
  await touch('touchStart', [85, 325]);
  await touch('touchMove', [155, 245]);
  await touch('touchEnd', []);
  await expect(page.locator('[data-comic-guided]')).toHaveCount(0);
  await expect(pageSlot(page, 0)).toBeVisible();
});

test('comic double tap zoom anchors the touched detail and hands off only a new outward pan', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 4);
  releaseSecondPage();
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await showComicControls(page);
  await comicButton(page, '阅读设置').click();
  await comicButton(page, '操作设置').click();
  await selectComicSetting(page, '双击操作', '放大');
  await comicButton(page, '返回阅读设置').click();
  await comicButton(page, '关闭面板').click();
  await activeComic(page).click();
  const engine = page.locator('[data-reader-engine="comic-v3"]');
  const slot = page.locator('[data-comic-spread-slot="current"]');
  const area = await slot.boundingBox();
  if (!area) throw new Error('NO_PAGE_VIEWPORT');
  const x = area.x + area.width * 0.65;
  const y = area.y + area.height * 0.55;
  await page.mouse.dblclick(x, y);
  await expect(engine).toHaveAttribute('data-comic-zoom', '2');
  await expect.poll(() => slot.evaluate((node) => node.scrollLeft / node.clientWidth)).toBeCloseTo(0.65, 1);
  await page.mouse.dblclick(x, y);
  await expect(engine).toHaveAttribute('data-comic-zoom', '1');
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.mouse.dblclick(x, y);
  await expect(engine).toHaveAttribute('data-comic-zoom', '2');
  const swipe = async (from: number, to: number) => {
    await page.mouse.move(area.x + area.width * from, y);
    await page.mouse.down();
    await page.mouse.move(area.x + area.width * to, y, { steps: 6 });
    await page.mouse.up();
  };
  await swipe(0.85, 0.1);
  await expect.poll(() => slot.evaluate((node) => Math.abs(node.scrollWidth - node.clientWidth - node.scrollLeft))).toBeLessThan(2);
  await expect(pageSlot(page, 0)).toBeVisible();
  await swipe(0.8, 0.2);
  await expect(pageSlot(page, 1)).toBeVisible();
  await expect(engine).toHaveAttribute('data-comic-zoom', '1');
});

test('comic two-finger pinch in RTL never turns a page with the remaining finger', async ({ page, isMobile, browserName }) => {
  test.skip(!isMobile || browserName !== 'chromium', 'Requires the mobile Chromium touch protocol');
  const { releaseSecondPage } = await installRoutes(page, 4);
  releaseSecondPage();
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { direction: 'rtl' }
  })));
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  const engine = page.locator('[data-reader-engine="comic-v3"]');
  const cdp = await page.context().newCDPSession(page);
  async function touch(type: 'touchStart' | 'touchMove' | 'touchEnd', xs: number[]) {
    await cdp.send('Input.dispatchTouchEvent', { type, touchPoints: xs.map((x, id) => ({ x, y: 310, id })) });
  }
  await touch('touchStart', [150, 250]);
  await touch('touchMove', [100, 300]);
  await touch('touchEnd', []);
  await expect(engine).toHaveAttribute('data-comic-zoom', '2');
  await expect(pageSlot(page, 0)).toBeVisible();
  const panRight = async () => {
    await touch('touchStart', [36]);
    for (const x of [68, 150, 250, 343]) await touch('touchMove', [x]);
    await touch('touchEnd', []);
  };
  await panRight();
  await expect(pageSlot(page, 0)).toBeVisible();
  await expect(page.locator('[data-comic-spread-slot="current"]')).toHaveJSProperty('scrollLeft', 0);
  await panRight();
  await expect(pageSlot(page, 1)).toBeVisible();
  await cdp.detach();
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

async function openComicPageTools(page: Page) {
  await showComicControls(page);
  await comicButton(page, '本页操作').click();
  await expect(page.locator('dialog[data-comic-tools="tools"]')).toBeVisible();
}

test.describe('offline comic storage', () => {
  test.use({ serviceWorkers: 'allow' });
  test('guided comic reopens the selected panel from the saved volume after a cold offline start', async ({ page, context }) => {
    const production = Boolean(process.env.PLAYWRIGHT_VERIFY_OFFLINE);
    await installGuidedComic(page);
    if (production) await page.evaluate(() => navigator.serviceWorker.ready.then(() => true));
    await showComicControls(page);
    await comicButton(page, '逐格阅读').click();
    await expectGuideColor(page, '3060e0');
    await page.keyboard.press('PageDown');
    await expectGuideColor(page, 'f08020');
    await openComicPageTools(page);
    await comicButton(page, '保存整卷供离线阅读').click();
    await expect(page.locator('[data-comic-offline]')).toContainText(production ? '可离线阅读' : /已保存本卷|可离线阅读/);
    await page.close();
    const reopened = await context.newPage();
    await reopened.setViewportSize({ width: 411, height: 914 });
    await reopened.route('**/api/**', route => route.abort('internetdisconnected'));
    if (production) {
      await context.setOffline(true);
      await reopened.goto('/offline');
      await reopened.getByRole('link', { name: /Comic E2E/ }).click();
      await expect.poll(() => reopened.evaluate(() => !!navigator.serviceWorker.controller)).toBe(true);
    } else await reopened.goto('/reader/comic-resource');
    await expectGuideColor(reopened, 'f08020');
    await reopened.keyboard.press('PageDown');
    await expectGuideColor(reopened, '209060');
    if (production) {
      const banner = reopened.locator('[data-pwa-connection="offline"]');
      await expect(banner).toHaveCSS('clip-path', 'inset(50%)');
      await expect(banner).toHaveAttribute('aria-live', 'polite');
      await showComicControls(reopened);
      await expect(reopened.getByRole('img', { name: '当前网络不可用' })).toBeVisible();
      await reopened.keyboard.press('Escape');
      await expect(banner).toHaveCSS('clip-path', 'none');
    }
  });

  test('saved comic series crosses offline and stays on the last available volume when the next is absent', async ({ page, context }) => {
    await installComicSeries(page);
    for (const id of ['vol-25', 'vol-2']) {
      await page.goto('/reader/' + id);
      await expectComicPixel(page, 0, [48, 96, 224, 255]);
      if (process.env.PLAYWRIGHT_VERIFY_OFFLINE) {
        await page.evaluate(() => navigator.serviceWorker.ready.then(() => true));
      }
      await openComicPageTools(page);
      await page.getByRole('button', { name: '保存整卷供离线阅读' }).click();
      await expect(page.locator('[data-comic-offline]')).toContainText(
        process.env.PLAYWRIGHT_VERIFY_OFFLINE ? '可离线阅读' : /可离线阅读|已保存本卷/);
    }
    await page.close();
    const offline = await context.newPage();
    await offline.route('**/api/**', (route) => route.abort('internetdisconnected'));
    if (process.env.PLAYWRIGHT_VERIFY_OFFLINE) {
      await context.setOffline(true);
      await offline.goto('/offline');
      await offline.getByRole('link', { name: /Comic E2E.*第2卷/ }).click();
      await expect.poll(() => offline.evaluate(() => !!navigator.serviceWorker.controller)).toBe(true);
    } else await offline.goto('/reader/vol-2');
    await expectComicPixel(offline, 0, [48, 96, 224, 255]);
    for (const number of [1, 2]) {
      await offline.keyboard.press('PageDown');
      await expect(pageSlot(offline, number)).toBeVisible();
    }
    await offline.keyboard.press('PageDown');
    await expect(offline).toHaveURL(/\/reader\/vol-25$/);
    await expectComicPixel(offline, 0, [48, 96, 224, 255]);
    await offline.keyboard.press('PageDown');
    await expectComicPixel(offline, 1, [240, 128, 32, 255]);
    const missing = offline.waitForRequest('**/vol-10/bootstrap');
    await offline.keyboard.press('PageDown');
    await missing;
    await expect(offline).toHaveURL(/\/reader\/vol-25$/);
    await expect(offline.getByText(/已到最后一卷|返回目录|正在打开《/)).toHaveCount(0);
    await offline.keyboard.press('PageUp');
    await expect(pageSlot(offline, 0)).toBeVisible();
    await offline.keyboard.press('PageUp');
    await expect(offline).toHaveURL(/\/reader\/vol-2$/);
    await expectComicPixel(offline, 2, [48, 96, 224, 255]);
  });

  test('an explicit server denial never opens a saved volume as a network fallback', async ({ page }) => {
    const { releaseSecondPage, requests } = await installRoutes(page);
    releaseSecondPage();
    await page.goto('/reader/comic-resource');
    await expectComicPixel(page, 0, [48, 96, 224, 255]);
    await openComicPageTools(page);
    await page.getByRole('button', { name: '保存整卷供离线阅读' }).click();
    await expect(page.locator('[data-comic-offline]')).toContainText(/可离线阅读|已保存本卷/, { timeout: 20000 });
    await page.route('**/comic-resource/bootstrap', route => route.fulfill({
      status: 403, json: { ok: false, error: { code: 'FORBIDDEN', message: '无法访问这本书' } }
    }));
    requests.length = 0;
    await page.reload({ waitUntil: 'domcontentloaded' });
    await expect(page.getByText('无法访问这本书')).toBeVisible();
    await expect(activeComic(page)).toHaveCount(0);
    expect(requests.filter(path => path.includes('/comic/'))).toEqual([]);
    await page.unroute('**/comic-resource/bootstrap');
    await comicButton(page, '重试').click();
    await expectComicPixel(page, 0, [48, 96, 224, 255]);
  });

  test('saving a volume is atomic, works after a cold offline start and syncs on reconnect', async ({ page, context }) => {
    const { releaseSecondPage } = await installRoutes(page, 3);
    releaseSecondPage();
    let block = true;
    let release: (() => void) | undefined;
    const held = new Promise<void>(resolve => { release = resolve; });
    await page.route('**/comic/pages/2?**', async route => {
      if (block) await held;
      if (!block) return route.fallback();
      return route.fulfill({ status: 503 });
    });
    await page.goto('/reader/comic-resource');
    await expectComicPixel(page, 0, [48, 96, 224, 255]);
    if (process.env.PLAYWRIGHT_VERIFY_OFFLINE) {
      await page.evaluate(() => navigator.serviceWorker.ready.then(() => true));
    }
    const production = await page.evaluate(async () => {
      if (!navigator.serviceWorker || !await navigator.serviceWorker.getRegistration()) return false;
      await navigator.serviceWorker.ready;
      return true;
    });
    if (process.env.PLAYWRIGHT_VERIFY_OFFLINE) expect(production).toBe(true);
    await openComicPageTools(page);
    const offline = page.locator('[data-comic-offline]');
    const save = offline.getByRole('button', { name: '保存整卷供离线阅读' });
    await save.click();
    await expect(offline.getByRole('status')).toContainText('2 / 3');
    await offline.getByRole('button', { name: '取消', exact: true }).click();
    await expect(save).toBeVisible();
    await expect(offline).not.toContainText('可离线阅读');
    release?.();
    await save.click();
    await expect(offline.getByRole('status')).toContainText('整卷还没存完');
    await expect(offline).not.toContainText('可离线阅读');
    block = false;
    await save.click();
    await expect(offline).toContainText(production ? '可离线阅读' : '已保存本卷', { timeout: 20000 });
    await expect(offline).toContainText(/KB|kB|千字节/);
    await page.close();
    const reopened = await context.newPage();
    const { writes } = await installRoutes(reopened, 3);
    const reject = (route: Route) => route.abort('internetdisconnected');
    await reopened.route('**/api/**', reject);
    if (production) {
      await context.setOffline(true);
      await reopened.goto('/offline', { waitUntil: 'domcontentloaded' });
      await reopened.getByRole('link', { name: /Comic E2E/ }).click();
    } else {
      await reopened.goto('/reader/comic-resource', { waitUntil: 'domcontentloaded' });
    }
    await expect(reopened.locator('[data-reader-shell="v3"]')).toBeVisible();
    await expectComicPixel(reopened, 0, [48, 96, 224, 255]);
    await reopened.keyboard.press('ArrowRight');
    await expectComicPixel(reopened, 1, [240, 128, 32, 255]);
    await reopened.keyboard.press('ArrowRight');
    await expectComicPixel(reopened, 2, [48, 96, 224, 255]);
    await expect.poll(() => writes.length).toBe(0);
    await reopened.reload();
    await expectComicPixel(reopened, 2, [48, 96, 224, 255]);
    await reopened.unroute('**/api/**', reject);
    if (production) await context.setOffline(false);
    else await reopened.evaluate(() => window.dispatchEvent(new Event('online')));
    await expect.poll(() => writes.at(-1)).toMatchObject({ position: { locator: { href: 'pages/2' } } });
    await openComicPageTools(reopened);
    const copy = reopened.locator('[data-comic-offline]');
    await copy.getByRole('button', { name: '移除副本' }).click();
    await copy.getByRole('button', { name: '确认移除' }).click();
    await expect(copy).toContainText('已移除离线副本');
  });
});

test('comic text recognition reads only the selected words locally, allows correction, copy and translation', async ({ page, context }) => {
  const { releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  await context.grantPermissions(['clipboard-read', 'clipboard-write']);
  const art = await page.evaluate(() => {
    const canvas = document.createElement('canvas');
    canvas.width = 720;
    canvas.height = 420;
    const ctx = canvas.getContext('2d')!;
    ctx.fillStyle = 'white';
    ctx.fillRect(0, 0, 720, 420);
    ctx.fillStyle = 'black';
    ctx.font = 'bold 60px Arial';
    ctx.fillText('HELLO READER', 30, 85);
    ctx.fillText('OUTSIDE', 30, 320);
    return canvas.toDataURL().split(',')[1];
  });
  const network: string[] = [];
  page.on('request', request => { if (request.url().startsWith('http')) network.push(request.url()); });
  await page.route('**/comic/pages/0?**', route => route.fulfill({ contentType: 'image/png', body: Buffer.from(art, 'base64') }));
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0)).toBeVisible();
  await openComicPageTools(page);
  const dialog = page.locator('dialog[data-comic-tools]');
  await dialog.getByRole('button', { name: '识别与翻译' }).click();
  await dialog.getByLabel('原文语言').click();
  await dialog.getByRole('option', { name: '英语' }).click();
  const image = dialog.locator('img');
  await expect(image).toHaveJSProperty('naturalWidth', 720);
  const bounds = (await image.boundingBox())!;
  await page.mouse.move(bounds.x + 2, bounds.y + 2);
  await page.mouse.down();
  await page.mouse.move(bounds.x + bounds.width * 0.93, bounds.y + bounds.height * 0.31, { steps: 4 });
  await expect(dialog.locator('[data-comic-selection]')).toBeVisible();
  await expect(dialog.getByRole('button', { name: '识别整页' })).toBeVisible();
  await page.mouse.up();
  await expect(dialog.getByLabel('原文语言')).toHaveText('英语');
  await dialog.getByRole('button', { name: '识别选区' }).click();
  const text = dialog.getByLabel('识别结果');
  await expect(text).toHaveValue('HELLO READER');
  await text.fill('Hello, reader!');
  await dialog.getByRole('button', { name: '复制文字' }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe('Hello, reader!');
  expect(network.some(url => url.endsWith('/eng.traineddata.gz'))).toBeTruthy();
  expect(network.filter(url => url.includes('traineddata') || url.includes('tesseract')).every(url => new URL(url).origin === new URL(page.url()).origin)).toBeTruthy();
  await page.evaluate(() => {
    Object.defineProperty(window, 'Translator', { configurable: true, value: {
      availability: async () => 'available',
      create: async ({ targetLanguage }: { targetLanguage: string }) => ({
        translate: async (input: string) => input === 'Hello, reader!' && targetLanguage === 'zh-CN' ? '读者你好！' : '',
        destroy() {}
      })
    } });
  });
  await dialog.getByRole('button', { name: '翻译', exact: true }).click();
  await expect(dialog.getByText('读者你好！')).toBeVisible();
  await dialog.getByRole('button', { name: '复制译文' }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe('读者你好！');
  await page.evaluate(() => { Object.defineProperty(window, 'Translator', { value: undefined }); });
  await text.fill('New text');
  await dialog.getByRole('button', { name: '翻译', exact: true }).click();
  await expect(dialog.getByRole('button', { name: '用 Google 翻译打开' })).toBeVisible();
  expect(network.some(url => url.includes('translate.google.com'))).toBeFalsy();
  await dialog.getByRole('button', { name: '清除选区' }).click();
  await expect(dialog.getByRole('button', { name: '识别整页' })).toBeVisible();
  await expect(dialog.getByLabel('原文语言')).toHaveText('英语');
  await expect(text).toHaveCount(0);
});

test('comic long press opens the page under the pointer in a compact English layout', async ({ page }) => {
  const { releaseSecondPage, writes } = await installRoutes(page, 4);
  releaseSecondPage();
  await page.setViewportSize({ width: 340, height: 680 });
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, appearance: { theme: 'night', themeMode: 'manual' },
    interaction: { keyboardPageTurn: false }
  })));
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await page.evaluate(() => window.dispatchEvent(new StorageEvent('storage', { key: 'shuku.locale', newValue: 'en-US' })));
  await expect(page.locator('html')).toHaveAttribute('lang', 'en-US');
  const image = pageSlot(page, 0).locator('img');
  const rect = (await image.boundingBox())!;
  await page.mouse.move(rect.x + rect.width * 0.78, rect.y + rect.height * 0.4);
  await page.mouse.down();
  const dialog = page.locator('dialog[data-comic-tools="tools"]');
  await expect(dialog).toBeVisible();
  await page.mouse.up();
  await expect(dialog.getByRole('button', { name: 'Save original' })).toBeVisible();
  await expect(dialog.getByRole('button', { name: 'Set as volume cover' })).toBeVisible();
  expect(await dialog.evaluate((node) => node.scrollWidth <= node.clientWidth && Array.from(
    node.querySelectorAll('fieldset button')
  ).every((item) => item.scrollWidth <= item.clientWidth && item.getBoundingClientRect().height >= 44))).toBe(true);
  await page.keyboard.press('Escape');
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('g');
  await expect(page.locator('dialog[data-comic-tools="page"] input')).toBeFocused();
  await page.keyboard.press('Escape');
  expect(writes).toHaveLength(0);
});

test('comic page actions omit temporary pairing and keep the page and cover until confirmed', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 42);
  releaseSecondPage();
  const covers: Buffer[] = [];
  await page.route('**/api/books/comic-book/resources/comic-resource/cover', (route) => {
    if (route.request().method() === 'PUT') covers.push(route.request().postDataBuffer()!);
    return route.fulfill({ json: { ok: true, data: {} } });
  });
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('g');
  const modal = page.locator('dialog[data-comic-tools]');
  const input = modal.getByRole('textbox');
  await expect(input).toBeFocused();
  await input.fill('43');
  await input.press('Enter');
  await expect(modal.getByRole('status')).toContainText('42');
  await expect(pageSlot(page, 0)).toBeVisible();
  await input.fill('18');
  await input.press('Enter');
  await expect(pageSlot(page, 17)).toBeVisible();
  await openComicPageTools(page);
  await expect(modal.getByRole('button', { name: /临时合页|交换左右页/ })).toHaveCount(0);
  await expect(modal.locator('img')).toHaveCount(0);
  await modal.getByRole('button', { name: '关闭' }).click();
  await expect(pageSlot(page, 17)).toBeVisible();
  await expect(activeComic(page).locator('img')).toHaveCount(1);
  await openComicPageTools(page);
  await checkReaderImageSave(page, comicButton(page, '保存原图'), /18.*\.png/, [320, 480]);
  await comicButton(page, '设为本卷封面').click();
  expect(covers).toHaveLength(0);
  await comicButton(page, '替换封面').click();
  await expect(modal.getByRole('status')).toHaveText('已设为本卷封面');
  expect(covers).toHaveLength(1);
  expect(covers[0].includes(comicPages[0])).toBe(true);
});

test('comic legacy region bookmarks keep their names and mark only the thumbnail', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 42, nativeProgress());
  releaseSecondPage();
  type Item = { label: string; createdAt: string; position: { locator: { locations: { progression?: number; fragments?: string[] } } } };
  const original = nativeComicBookmark(18, true);
  let bookmarks: Item[] = [original];
  bookmarks[0].position.locator.locations.fragments = ['xywh=percent:20,20,45,36'];
  await page.route('**/comic-resource/bookmarks', (route) => {
    if (route.request().method() === 'PUT') bookmarks = route.request().postDataJSON().bookmarks;
    return route.fulfill({ json: { ok: true, data: { bookmarks } } });
  });
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 17)).toBeVisible();
  await showComicBookmarks(page);
  await comicButton(page, '重命名书签').click();
  const rename = page.getByRole('dialog', { name: '重命名书签' });
  await rename.getByRole('textbox', { name: '书签名称' }).fill('城市地图');
  await rename.getByRole('button', { name: '保存', exact: true }).click();
  await expect.poll(() => bookmarks[0]?.label).toBe('城市地图');
  await expect(page.getByText('城市地图', { exact: true })).toBeVisible();
  await comicButton(page, '关闭面板').click();
  await expect(page.locator('[data-comic-marker]')).toHaveCount(0);
  await comicButton(page, '目录').click();
  await expect(page.locator('[data-comic-mark="17"]')).toBeVisible();
  await comicButton(page, '关闭面板').click();
  await openComicPageTools(page);
  const modal = page.locator('dialog[data-comic-tools]');
  await expect(modal.getByRole('button', { name: /逐格阅读|局部书签|框选局部画面/ })).toHaveCount(0);
  await modal.getByRole('button', { name: '关闭', exact: true }).click();
  expect(bookmarks).toHaveLength(1);
  expect(bookmarks[0].label).toBe('城市地图');
  expect(bookmarks[0].createdAt).toBe(original.createdAt);
  const [left, top, width, height] = bookmarks[0].position.locator.locations.fragments![0].split(':')[1].split(',').map(Number);
  for (const [index, value] of [left, top, width, height].entries()) expect(value).toBeCloseTo([20, 20, 45, 36][index], 0);
  await page.setViewportSize({ width: 820, height: 720 });
  await page.reload();
  await expect(pageSlot(page, 17)).toBeVisible();
  await showComicBookmarks(page);
  await page.getByText('城市地图', { exact: true }).click();
  await expect(page.locator('[data-comic-focus]')).toBeVisible();
  await comicButton(page, '返回原页').click();
  await expect(pageSlot(page, 17)).toBeVisible();
});

test('comic page actions keep zoom on a one-page original and use the actual delivered variant on the next page', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 5);
  releaseSecondPage();
  const requests: string[] = [];
  await page.route('**/comic/pages/*?*', (route) => {
    const url = new URL(route.request().url());
    const index = Number(url.pathname.split('/').at(-1));
    const saver = url.searchParams.get('imageVariant') === 'data-saver';
    requests.push(index + ':' + (saver ? 'saver' : 'original'));
    const actual = saver && index !== 1 ? 'data-saver' : 'original';
    return route.fulfill({ contentType: 'image/png', body: comicPages[actual === 'original' ? 0 : 1],
      headers: { 'X-Comic-Image-Variant': actual, 'X-Comic-Revision': url.searchParams.get('revision')! } });
  });
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { imageVariant: 'data-saver' }
  })));
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0)).toBeVisible();
  const picture = pageSlot(page, 0).locator('img');
  await expect(picture).toHaveAttribute('data-comic-variant', 'data-saver');
  await expectComicPixel(page, 0, [240, 128, 32, 255]);
  await showComicControls(page);
  await comicButton(page, '阅读设置').click();
  await comicButton(page, '操作设置').click();
  await selectComicSetting(page, '双击操作', '放大');
  await comicButton(page, '返回阅读设置').click();
  await comicButton(page, '关闭面板').click();
  await activeComic(page).click();
  const slot = page.locator('[data-comic-spread-slot="current"]');
  const bounds = (await slot.boundingBox())!;
  await page.mouse.dblclick(bounds.x + bounds.width * 0.55, bounds.y + bounds.height * 0.5);
  await expect(page.locator('[data-reader-engine="comic-v3"]')).toHaveAttribute('data-comic-zoom', '2');
  await expect.poll(() => slot.evaluate((s) => s.scrollLeft > 0)).toBe(true);
  const originalRequests = requests.filter((value) => value === '0:original').length;
  const before = await slot.evaluate((s) => [s.scrollHeight, s.scrollLeft, s.scrollTop]);
  await openComicPageTools(page);
  await comicButton(page, '查看原图').click();
  await expect(picture).toHaveAttribute('data-comic-variant', 'original');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await expect.poll(() => slot.evaluate((s) => [s.scrollHeight, s.scrollLeft, s.scrollTop])).toEqual(before);
  expect(requests.filter((value) => value === '0:original')).toHaveLength(originalRequests + 1);
  await openComicPageTools(page);
  await checkReaderImageSave(page, comicButton(page, '保存原图'), /1.*\.png/, [320, 480]);
  await expect(comicButton(page, '已是原图')).toBeDisabled();
  await page.keyboard.press('Escape');
  expect(requests.filter((value) => value === '0:original')).toHaveLength(originalRequests + 1);
  const checkpoint = requests.length;
  await page.keyboard.press('ArrowRight');
  await expect(pageSlot(page, 1).locator('img')).toHaveAttribute('data-comic-variant', 'original');
  await openComicPageTools(page);
  await expect(comicButton(page, '已是原图')).toBeDisabled();
  expect(requests.slice(checkpoint).every((value) => value.endsWith('saver'))).toBe(true);
});

test('comic requesting an original keeps the saver on a transient failure and reports a changed publication', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 4);
  releaseSecondPage();
  let originals = 0;
  await page.route('**/comic/pages/0?*', (route) => {
    if (route.request().url().includes('imageVariant=data-saver')) {
      return route.fulfill({ contentType: 'image/png', body: comicPages[1], headers: { 'X-Comic-Image-Variant': 'data-saver' } });
    }
    return route.fulfill({ status: ++originals === 1 ? 503 : 412 });
  });
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { imageVariant: 'data-saver' }
  })));
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [240, 128, 32, 255]);
  await openComicPageTools(page);
  await comicButton(page, '查看原图').click();
  await expect(page.locator('dialog[data-comic-tools] [role="status"]')).toHaveText('本页加载失败');
  await expectComicPixel(page, 0, [240, 128, 32, 255]);
  await comicButton(page, '查看原图').click();
  await expect(page.getByText('本卷内容已更新，请刷新卷册。', { exact: true })).toBeVisible();
  await expect(page.locator('dialog[data-comic-tools]')).toHaveCount(0);
  expect(originals).toBe(2);
});

test('comic vertical pager, nine-zone taps, image filters and pause-on-touch auto turns work together', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 6);
  releaseSecondPage();
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: {
      direction: 'rtl', verticalPaging: true, tapLayout: 'grid', turnSeconds: 1, brightness: 75, contrast: 125,
      whiteBalance: true, descreen: true, sharpen: true
    }
  })));
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  const image = pageSlot(page, 0).locator('img');
  const filter = await image.evaluate((node) => getComputedStyle(node).filter);
  expect(filter).toContain('brightness(0.75)');
  expect(filter).toContain('contrast(1.25)');
  expect(filter).toContain('url(');
  const bounds = (await page.locator('[data-comic-spread-slot="current"]').boundingBox())!;
  const x = bounds.x + bounds.width / 2;
  const y = bounds.y + bounds.height * 0.8;
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x, bounds.y + bounds.height * 0.15, { steps: 9 });
  await page.mouse.up();
  await expect(pageSlot(page, 1)).toBeVisible();
  await page.mouse.click(x, y);
  await expect(pageSlot(page, 2)).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '自动阅读').click();
  await comicButton(page, '开始翻页').click();
  await expect(pageSlot(page, 3)).toBeVisible({ timeout: 3500 });
  await page.mouse.click(x, y);
  await page.waitForTimeout(1300);
  await expect(pageSlot(page, 3)).toBeVisible();
  await expect(pageSlot(page, 4)).toHaveCount(0);
  await expect(page.locator('[data-reader-auto="paused"]')).toBeVisible();
  await comicButton(page, '调速').click();
  await comicButton(page, '10 秒').click();
  await comicButton(page, '继续阅读').click();
  await comicButton(page, '暂停自动阅读').click();
  const bar = page.locator('[data-reader-auto="paused"]');
  const pageBounds = (await activeComic(page).boundingBox())!;
  expect(pageBounds.y + pageBounds.height).toBeLessThanOrEqual((await bar.boundingBox())!.y + 1);
  await comicButton(page, '继续自动阅读').click();
  await comicButton(page, '调速').click();
  await expect(comicButton(page, '10 秒')).toHaveAttribute('aria-pressed', 'true');
  await comicButton(page, '匀速滚屏').click();
  await expect(page.getByRole('slider', { name: '滚屏速度' })).toBeVisible();
  await comicButton(page, '继续阅读').click();
  await expect(page.locator('[data-comic-continuous="true"]')).toBeVisible();
  await comicButton(page, '结束自动阅读').click();
  await expect(page.locator('[data-reader-auto]')).toHaveCount(0);
  await expect(page.locator('[data-comic-continuous="true"]')).toBeHidden();
  await expect(activeComic(page)).toBeVisible();
  await showComicControls(page);
  await comicButton(page, '阅读设置').click();
  await comicButton(page, '自动阅读').click();
  await expect(comicButton(page, '开始翻页')).toBeVisible();
});

test('comic strip keeps the visible pixels when a delayed image replaces a taller placeholder', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 4);
  const metadata = manifest(4);
  metadata.data.readingOrder[1].height = 960;
  await page.route('**/comic/manifest*', (route) => route.fulfill({ json: metadata }));
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { flow: 'scrolled' }
  })));
  await page.setViewportSize({ width: 402, height: 860 });
  await page.goto('/reader/comic-resource');
  const stream = page.locator('[data-comic-continuous="true"]');
  const second = stream.locator('[data-comic-continuous-page="1"]');
  await expect(stream.locator('[data-comic-continuous-page="0"]')).toHaveAttribute('data-comic-continuous-loaded', 'true');
  const before = await second.evaluate((node) => {
    if (!(node instanceof HTMLElement) || !node.parentElement) throw new Error('COMIC_PAGE_MISSING');
    node.parentElement.scrollTop = node.offsetTop + 120;
    return node.offsetHeight;
  });
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '1');
  releaseSecondPage();
  await expect(second).toHaveAttribute('data-comic-continuous-loaded', 'true');
  const after = await second.evaluate((node) => {
    if (!(node instanceof HTMLElement) || !node.parentElement) throw new Error('COMIC_PAGE_MISSING');
    return { height: node.offsetHeight, offset: node.parentElement.scrollTop - node.offsetTop };
  });
  expect(after.height).toBeLessThan(before);
  expect(after.offset).toBe(120);
});

test('comic strip turns overlap without drawing a line and keep margins and automatic scrolling', async ({ page, context, baseURL, isMobile }) => {
  await checkStripTurns(page);
  if (isMobile) await withStandaloneReader(context, baseURL, (_, standalone) => checkStripTurns(standalone));
});

async function checkStripTurns(page: Page) {
  const { releaseSecondPage } = await installRoutes(page, 2);
  releaseSecondPage();
  const tall = await sharp({ create: { width: 320, height: 4800, channels: 3, background: '#dce' } }).png().toBuffer();
  await page.route('**/comic/pages/0?*', (route) => route.fulfill({ contentType: 'image/png', body: tall }));
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { flow: 'scrolled', stripInset: 18, stripGap: 14, scrollSpeed: 120 }
  })));
  await page.setViewportSize({ width: 402, height: 860 });
  await page.goto('/reader/comic-resource');
  const stream = page.locator('[data-comic-continuous="true"]');
  const first = stream.locator('[data-comic-continuous-page="0"]');
  await expect(first.locator('img')).toHaveJSProperty('naturalHeight', 4800);
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  expect(await first.evaluate((node) => getComputedStyle(node).marginBottom)).toBe('14px');
  expect(await first.evaluate((node) => node.parentElement!.clientWidth - node.clientWidth)).toBe(36);
  const offset = () => stream.evaluate((node) => node.scrollTop);
  const height = await stream.evaluate((node) => node.clientHeight);
  for (const key of ['PageDown', 'PageUp', 'PageDown']) {
    await page.keyboard.press(key);
    await expect.poll(async () => (await offset()) / height).toBeCloseTo(key === 'PageDown' ? 0.88 : 0, 2);
    // Sample the solid page immediately. Waiting for a marker to disappear misses a flash.
    const strip = await page.screenshot({ clip: { x: 200, y: 50, width: 2, height: 760 } });
    const { channels } = await sharp(strip).removeAlpha().stats();
    expect(channels.map(({ min, max }) => [min, max])).toEqual([[221, 221], [204, 204], [238, 238]]);
  }
  await stream.click();
  await comicButton(page, '自动阅读').click();
  await comicButton(page, '开始滚屏').click();
  await expect.poll(offset).toBeGreaterThan(height);
  await stream.click();
  await page.waitForTimeout(150);
  const paused = await offset();
  await page.waitForTimeout(400);
  expect(await offset()).toBe(paused);
}

test('comic strip restored at the end of a long image keeps its last screen before crossing a gap in either direction', async ({ page }) => {
  const resume = nativeProgress('pages/0');
  resume.position.locator.locations.progression = 1;
  resume.position.presentation.page = { number: 1, total: 2 };
  resume.position.presentation.currentHref = 'pages/0';
  const { releaseSecondPage, writes } = await installRoutes(page, 2, resume);
  releaseSecondPage();
  const tall = await sharp({ create: { width: 320, height: 3200, channels: 3, background: '#dce' } }).png().toBuffer();
  await page.route(/\/comic\/pages\/[01]\?/, (route) => route.fulfill({ contentType: 'image/png', body: tall }));
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { flow: 'scrolled', stripGap: 14 }
  })));
  await page.setViewportSize({ width: 412, height: 800 });
  await page.goto('/reader/comic-resource');
  const stream = page.locator('[data-comic-continuous="true"]');
  const first = stream.locator('[data-comic-continuous-page="0"]');
  await expect(first.locator('img')).toHaveJSProperty('naturalHeight', 3200);
  const tail = () => first.evaluate((node) => node.getBoundingClientRect().bottom - node.parentElement!.getBoundingClientRect().bottom);
  await expect.poll(tail).toBeCloseTo(0, 0);
  expect(writes).toHaveLength(0);
  await page.keyboard.press('PageDown');
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '1');
  await expect.poll(tail).toBeCloseTo(-814, 0);
  await page.keyboard.press('PageUp');
  await expect(stream).toHaveAttribute('data-comic-continuous-current', '0');
  await expect.poll(tail).toBeCloseTo(0, 0);
  await page.keyboard.press('PageUp');
  await expect.poll(tail).toBeCloseTo(704, 0);
});

test('comic auto reading waits for a complete image and stops on an unreadable page', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page, 5);
  await page.route(/\/comic\/pages\/2\?/, (route) => route.fulfill({ status: 503 }));
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { turnSeconds: 1 }
  })));
  await page.goto('/reader/comic-resource');
  await expectComicPixel(page, 0, [48, 96, 224, 255]);
  await showComicControls(page);
  await comicButton(page, '自动阅读').click();
  await comicButton(page, '开始翻页').click();
  await expect(pageSlot(page, 1)).toBeVisible({ timeout: 3500 });
  await page.waitForTimeout(1300);
  await expect(pageSlot(page, 1)).toBeVisible();
  releaseSecondPage();
  await expect(pageSlot(page, 1).locator('img')).toBeVisible();
  const copy = pageSlot(page, 2).getByRole('button', { name: '复制错误信息' });
  await expect(copy).toBeVisible({ timeout: 3500 });
  await page.waitForTimeout(1300);
  await expect(copy).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(pageSlot(page, 3)).toBeVisible();
});

test('comic broken pages copy only repair details and leave further reading available', async ({ page, context }) => {
  await context.grantPermissions(['clipboard-read', 'clipboard-write']);
  const { releaseSecondPage } = await installRoutes(page, 5);
  releaseSecondPage();
  await page.route(/\/comic\/pages\/[02]\?/, (route) => route.fulfill({ status: 503 }));
  await page.goto('/reader/comic-resource');
  for (const index of [0, 2]) {
    const copy = pageSlot(page, index).getByRole('button', { name: '复制错误信息' });
    await copy.click();
    await expect(pageSlot(page, index).getByRole('button', { name: '已复制错误信息' })).toBeVisible();
    const details = await page.evaluate(() => navigator.clipboard.readText());
    expect(details).toContain('Comic E2E');
    expect(details).toContain('全本');
    expect(details).toContain('第 ' + (index + 1) + ' 页');
    expect(details).toMatch(/COMIC|HTTP/);
    await page.keyboard.press('PageDown');
    await expect(pageSlot(page, index + 1)).toBeVisible();
    if (!index) await page.keyboard.press('PageDown');
  }
});

test('comic skip preferences never hide the full directory or prompt above the controls', async ({ page }) => {
  const { releaseSecondPage } = await installRoutes(page);
  releaseSecondPage();
  const base = bootstrap().data;
  const volume = (id: string, title: string, sortOrder: number, resourceIndex: number | null, resourceCompleted = false) =>
    ({ ...base.resource, id, title, sortOrder, resourceIndex, resourceCompleted });
  const current = volume('comic-resource', '第二卷', 3, 2);
  const availableResources = [
    volume('earlier', '第一卷', 0, 1),
    volume('duplicate-prev', '第二卷重排本', 1, 2),
    volume('read-prev', '前传', 2, null, true), current,
    volume('duplicate', '第二卷扫描本', 4, 2),
    volume('read', '第三卷', 5, 3, true),
    volume('bonus', '番外篇', 6, null), volume('last', '第四卷', 7, 4)
  ];
  await page.route('**/comic-resource/bootstrap', (route) => route.fulfill({ json: {
    ok: true, data: { ...base, resource: current, availableResources }
  } }));
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { skipRead: true, skipDuplicates: true }
  })));
  await page.goto('/reader/comic-resource?page=1');
  await expect(pageSlot(page, 1)).toBeVisible();
  await showComicControls(page);
  await expect(comicButton(page, '上一卷')).toHaveCount(0);
  await expect(page.locator('[data-reader-volumes]')).toHaveCount(0);
  await comicButton(page, '目录').click();
  await expect(page.getByText('第二卷扫描本', { exact: true })).toBeVisible();
  await expect(page.getByText('第三卷', { exact: true })).toBeVisible();
});

test('comic skip read never shows a prompt or writes progress at the end of a volume', async ({ page }) => {
  const { releaseSecondPage, writes } = await installRoutes(page);
  releaseSecondPage();
  let local = 0;
  await page.route('**/comic-resource/progress', async (route) => {
    if (route.request().method() === 'GET') return route.fallback();
    local = route.request().postDataJSON().position.presentation.displayPercent;
    await route.abort('connectionfailed');
  });
  await page.addInitScript(() => localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify({
    schemaVersion: 6, comic: { skipRead: true }
  })));
  await page.goto('/reader/comic-resource');
  await expect(pageSlot(page, 0)).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect.poll(() => local).toBe(100);
  const prior = bootstrap(2, null, 'comic-prior');
  prior.data.availableResources.push(
    { ...bootstrap().data.resource, title: '第二卷', sortOrder: 1 },
    { ...bootstrap(2, null, 'comic-final').data.resource, title: '第三卷', sortOrder: 2 }
  );
  const final = bootstrap(2, null, 'comic-final');
  await page.route('**/comic-final/bootstrap', (route) => route.fulfill({ json: final }));
  await page.route('**/comic-final/comic/manifest', (route) => route.fulfill({ json: manifest(2, 'comic-final') }));
  await page.route('**/comic-prior/bootstrap', (route) => route.fulfill({ json: prior }));
  await page.route('**/comic-prior/comic/manifest', (route) => route.fulfill({ json: manifest(2, 'comic-prior') }));
  await page.goto('/reader/comic-prior?page=1');
  await expect(pageSlot(page, 1)).toBeVisible();
  await showComicControls(page);
  await expect(page.locator('[data-reader-volumes]')).toHaveCount(0);
  await expect(page.getByText('第三卷', { exact: true })).toHaveCount(0);
  expect(writes).toHaveLength(0);
  await comicButton(page, '下一页').click();
  await expect(page).toHaveURL(/\/reader\/comic-final$/);
  await expect(pageSlot(page, 0)).toBeVisible();
});

test('comic fast jumps prioritize page 20 and reject a delayed page 90 without fetching its neighbors', async ({ page }, testInfo) => {
  const { releaseSecondPage } = await installRoutes(page, 100);
  releaseSecondPage();
  let release!: () => void;
  const pending = new Promise<void>((done) => { release = done; });
  const requested: number[] = [];
  const finished: number[] = [];
  page.on('requestfinished', (request) => {
    const match = request.url().match(/comic\/pages\/(\d+)\?/);
    if (match) finished.push(Number(match[1]));
  });
  await page.route('**/comic/pages/*?*', async (route) => {
    const index = Number(new URL(route.request().url()).pathname.split('/').at(-1));
    requested.push(index);
    if (index === 89) await pending;
    await route.fulfill({ contentType: 'image/png', body: comicPages[index === 89 ? 1 : 0] });
  });
  await page.goto('/reader/comic-resource?page=2');
  await expectComicPixel(page, 2, [48, 96, 224, 255]);
  async function jump(number: number) {
    await page.keyboard.press('g');
    const input = page.locator('[data-comic-tools] input');
    await input.fill(String(number));
    await input.press('Enter');
    await expect(pageSlot(page, number - 1)).toBeVisible();
  }
  try {
    await jump(90);
    await expect.poll(() => requested.includes(89)).toBe(true);
    const start = Date.now();
    await jump(20);
    await expectComicPixel(page, 19, [48, 96, 224, 255]);
    const readableMs = Date.now() - start;
    const later = requested.slice(requested.indexOf(89));
    expect(later.slice(0, 2)).toEqual([89, 19]);
    expect(later).not.toContain(88);
    expect(later).not.toContain(90);
    release();
    await page.waitForTimeout(250);
    await expectComicPixel(page, 19, [48, 96, 224, 255]);
    const staleBytes = finished.filter((index) => index === 89).length * comicPages[1].byteLength;
    const measurement = { readableMs, staleCompletedBodyBytes: staleBytes, requested: requested.slice(requested.indexOf(89)) };
    await testInfo.attach('comic-jumps', { body: JSON.stringify(measurement), contentType: 'application/json' });
    console.log('Comic rapid jump', JSON.stringify(measurement));
  } finally { release(); }
});
