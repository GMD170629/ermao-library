import { installSpeechEngine, revealReaderControls } from './reader-controls';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { expect, test, type Page, type Route } from '@playwright/test';

type ReflowableFixture = Readonly<{
  format: 'epub' | 'txt' | 'fb2' | 'mobi' | 'azw' | 'azw3' | 'prc';
  mimeType: string;
  path: string;
}>;

const fixtures: readonly ReflowableFixture[] = [
  { format: 'epub', mimeType: 'application/epub+zip', path: 'test-data/library/epub/reader-v2.epub' },
  { format: 'txt', mimeType: 'text/plain', path: 'test-data/library/novels/starship-library.txt' },
  { format: 'fb2', mimeType: 'application/x-fictionbook+xml', path: 'apps/web/e2e/fixtures/reader-contract-valid.fb2' },
  { format: 'mobi', mimeType: 'application/x-mobipocket-ebook', path: 'test-data/library/mobi/01-basic-mobi6.mobi' },
  { format: 'azw', mimeType: 'application/vnd.amazon.ebook', path: 'test-data/library/mobi/13-basic.azw' },
  { format: 'azw3', mimeType: 'application/vnd.amazon.ebook', path: 'test-data/library/mobi/03-css.azw3' },
  { format: 'prc', mimeType: 'application/x-mobipocket-ebook', path: 'test-data/library/mobi/12-basic.prc' }
];

test.beforeEach(async ({ context, baseURL }) => {
  await context.addCookies([{
    name: 'shuku_session',
    value: 'local-original-e2e',
    domain: new URL(baseURL ?? 'http://127.0.0.1:3100').hostname,
    path: '/'
  }]);
});

function bootstrap(fixture: ReflowableFixture, sizeBytes: number) {
  const resourceId = `${fixture.format}-local-resource`;
  const assetId = `${fixture.format}-local-asset`;
  const format = fixture.format.toUpperCase();
  const resource = {
    id: resourceId,
    bookId: 'local-formats-book',
    title: format,
    resourceIndex: null,
    sortOrder: 0,
    format,
    readerType: 'reflowable',
    pageCount: null,
    chapterCount: null,
    durationMs: null,
    trackCount: null,
    progress: 0,
    resourceCompleted: false,
    lastReadAt: null
  };
  return { ok: true, data: {
    schemaVersion: 5,
    userId: 'local-formats-user',
    readerType: 'reflowable',
    sourceFormat: fixture.format,
    resourceUrl: `/api/reader/v5/resources/${resourceId}/publication`,
    book: { id: 'local-formats-book', title: `Local ${format}`, author: 'Fixture', coverUrl: null },
    resource,
    resourceCompleted: false,
    availableResources: [resource],
    assets: [{
      id: assetId,
      role: 'PRIMARY',
      mimeType: fixture.mimeType,
      sizeBytes,
      durationMs: null,
      discNumber: null,
      trackNumber: null,
      sortOrder: 0,
      url: `/api/assets/${assetId}`
    }],
    units: [],
    capabilities: {
      canGoNext: true,
      canGoPrevious: false,
      canJumpToProgress: false,
      canJumpToHref: true,
      canJumpToIndex: true,
      canZoom: false,
      canSelectText: true,
      supportsPagination: true,
      supportsScrolling: true,
      supportsSpreads: true
    },
    progressSnapshot: null,
    progressPercent: 0
  } };
}

async function installFixtureRoutes(
  page: Page,
  fixture: ReflowableFixture,
  bytes: Buffer,
  requests: string[]
): Promise<void> {
  const resourceId = `${fixture.format}-local-resource`;
  const assetId = `${fixture.format}-local-asset`;
  const version = `${bytes.byteLength}:1234`;
  await page.route('**/api/**', async (route: Route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    requests.push(pathname);
    if (pathname.endsWith('/bootstrap')) return route.fulfill({ json: bootstrap(fixture, bytes.byteLength) });
    if (pathname === `/api/resources/${resourceId}`) return route.fulfill({ json: { ok: true, data: { resource: {
      id: resourceId,
      bookId: 'local-formats-book',
      sourceNodeId: `${resourceId}-source`,
      title: fixture.format.toUpperCase(),
      format: fixture.format.toUpperCase(),
      readerType: 'reflowable',
      sortOrder: 0,
      importStatus: 'READY',
      coverUrl: '',
      sizeBytes: bytes.byteLength,
      readable: true,
      kindleSendAvailable: false,
      assets: [{
        id: assetId,
        title: `Original ${fixture.format}`,
        resourceId,
        sourceNodeId: `${assetId}-source`,
        role: 'PRIMARY',
        mimeType: fixture.mimeType,
        sourceFormat: fixture.format.toUpperCase(),
        sizeBytes: bytes.byteLength,
        size: `${bytes.byteLength} B`,
        mtimeMs: 1234,
        sortOrder: 0,
        url: `/api/assets/${assetId}`,
        downloadUrl: `/api/assets/${assetId}?download=true`
      }]
    } } } });
    if (pathname === `/api/assets/${assetId}`) {
      expect(request.headers()['x-asset-version']).toBe(version);
      return route.fulfill({
        status: 200,
        contentType: fixture.mimeType,
        headers: { 'Content-Length': String(bytes.byteLength), 'X-Asset-Version': version },
        body: bytes
      });
    }
    if (pathname.endsWith('/bookmarks')) {
      return route.fulfill({ json: { ok: true, data: { bookmarks: [] } } });
    }
    if (pathname.endsWith('/progress')) {
      return request.method() === 'GET'
        ? route.fulfill({ headers: { ETag: '"reader-v5-progress-0"' }, json: { ok: true, data: { schemaVersion: 5, progressSnapshot: null } } })
        : (() => {
          const body = request.postDataJSON() as { clientId: string; mutationId: string; capturedAtEpochMillis: number; position: Record<string, unknown> };
          return route.fulfill({ json: { ok: true, data: {
            acceptedMutationId: body.mutationId,
            acceptedRevision: 1,
            currentSnapshot: {
              schemaVersion: 5,
              revision: 1,
              clientId: body.clientId,
              mutationId: body.mutationId,
              capturedAtEpochMillis: body.capturedAtEpochMillis,
              receivedAtEpochMillis: Date.now(),
              position: body.position
            }
          } } });
        })();
    }
    if (pathname === '/api/auth/me') return route.fulfill({ json: { ok: true, data: {
      user: { id: 'local-formats-user', account: 'formats@example.com', name: 'Formats', role: 'admin' },
      authorization: {
        isAdmin: true,
        canManageSystem: true,
        allLibraryScopes: true,
        libraryIds: [],
        canViewManualImports: true,
        authzVersion: 1
      }
    } } });
    return route.fulfill({ json: { ok: true, data: {} } });
  });
}

async function visibleReaderFrame(page: Page) {
  const shell = page.locator('[data-reader-shell="v3"]');
  await expect(shell).toBeVisible();
  const frame = shell.locator('iframe:visible').first();
  const error = shell.locator('[data-reader-error-code]');
  await Promise.race([
    frame.waitFor({ state: 'visible', timeout: 20_000 }),
    error.waitFor({ state: 'visible', timeout: 20_000 })
  ]);
  if (await error.isVisible()) {
    throw new Error(`LOCAL_READER_OPEN_FAILED:${await error.getAttribute('data-reader-error-code') ?? 'UNKNOWN'}`);
  }
  return frame;
}

for (const fixture of fixtures) {
  test(`Readium speech reads the local ${fixture.format.toUpperCase()} publication`, async ({ page }) => {
    const bytes = await readFile(resolve(process.cwd(), '../..', fixture.path));
    const requests: string[] = [];
    await installSpeechEngine(page);
    await installFixtureRoutes(page, fixture, bytes, requests);
    await page.goto(`/reader/${fixture.format}-local-resource`);
    const frame = await visibleReaderFrame(page);
    await revealReaderControls(page);
    const text = await frame.contentFrame().locator('body').innerText();
    await page.getByRole('button', { name: '开始朗读' }).click();
    await expect(page.locator('body')).toHaveAttribute('data-spoken', /\S/);
    const spoken = await page.locator('body').getAttribute('data-spoken');
    expect(text.replace(/\s/g, '')).toContain(spoken?.replace(/\s/g, ''));
    await page.getByRole('button', { name: '结束朗读' }).click();
    expect(requests.filter((path) => /\/publication\/(?:manifest|positions|chapter)/.test(path))).toEqual([]);
  });

  test(`${fixture.format.toUpperCase()} opens its original locally with TOC, positions and jumps`, async ({ page }, testInfo) => {
    const bytes = await readFile(resolve(process.cwd(), '../..', fixture.path));
    const requests: string[] = [];
    await installFixtureRoutes(page, fixture, bytes, requests);
    await page.goto(`/reader/${fixture.format}-local-resource`);
    if (testInfo.project.name === 'http-chrome') {
      expect(await page.evaluate(() => ({ secure: isSecureContext, caches: typeof caches, subtle: typeof crypto.subtle })))
        .toEqual({ secure: false, caches: 'undefined', subtle: 'undefined' });
    }
    let frame = await visibleReaderFrame(page);
    await expect.poll(async () => frame.contentFrame().locator('body').innerText().then((text) => text.trim().length), {
      timeout: 30_000
    }).toBeGreaterThan(5);

    const frameBounds = await frame.boundingBox();
    if (!frameBounds) throw new Error('LOCAL_READER_FRAME_BOUNDS_MISSING');
    await page.mouse.click(frameBounds.x + frameBounds.width / 2, frameBounds.y + frameBounds.height / 2);
    await page.getByRole('button', { name: '目录' }).click();
    const chapterButtons = page.locator('[data-reader-contents-list] button[data-reader-navigation-level]:enabled');
    await expect(chapterButtons).not.toHaveCount(0);
    await chapterButtons.last().click();

    frame = await visibleReaderFrame(page);
    const updatedBounds = await frame.boundingBox();
    if (!updatedBounds) throw new Error('LOCAL_READER_FRAME_BOUNDS_MISSING');
    await page.mouse.click(updatedBounds.x + updatedBounds.width / 2, updatedBounds.y + updatedBounds.height / 2);
    const progress = page.locator('input[aria-label="阅读进度"]:visible');
    await expect(progress).toHaveAttribute('step', '0.1');
    await progress.fill('67');
    await expect.poll(async () => Number(await progress.inputValue()), { timeout: 10_000 }).toBeGreaterThan(0);

    await page.reload();
    frame = await visibleReaderFrame(page);
    await expect.poll(async () => frame.contentFrame().locator('body').innerText().then((text) => text.trim().length)).toBeGreaterThan(5);
    expect(requests.filter((path) => path === `/api/assets/${fixture.format}-local-asset`)).toHaveLength(1);
    expect(requests.filter((path) => /\/publication\/(?:manifest|positions|chapter)/.test(path))).toEqual([]);
  });
}

for (const sample of [
  { name: 'GBK bad byte', hex: 'd5fdcec4ffbde1caf8', expected: '正文�结束' },
  { name: 'UTF-8 BOM bad byte', hex: 'efbbbf41ff42', expected: 'A�B' },
  { name: 'UTF-16 isolated surrogate', hex: 'fffe410000d84200', expected: 'A�B' }
]) {
  test(`TXT tolerant decoding renders ${sample.name} and reopens the cached original`, async ({ page }) => {
    const fixture: ReflowableFixture = { format: 'txt', mimeType: 'text/plain', path: '' };
    const bytes = Buffer.from(sample.hex, 'hex');
    const requests: string[] = [];
    await installFixtureRoutes(page, fixture, bytes, requests);
    await page.goto('/reader/txt-local-resource');
    let frame = await visibleReaderFrame(page);
    await expect(frame.contentFrame().locator('body')).toContainText(sample.expected);
    await page.reload();
    frame = await visibleReaderFrame(page);
    await expect(frame.contentFrame().locator('body')).toContainText(sample.expected);
    expect(requests.filter((path) => path === '/api/assets/txt-local-asset')).toHaveLength(1);
    expect(requests.filter((path) => /\/publication\/(?:manifest|positions|chapter)/.test(path))).toEqual([]);
  });
}

for (const invalid of [
  { name: 'corrupt', path: 'test-data/library/mobi/negative-truncated.mobi', expectedCode: /^(?:MOBI|PUBLICATION)_/ },
  { name: 'DRM-protected', path: 'test-data/library/mobi/negative-upstream-drm-v1.mobi', expectedCode: /DRM/ }
] as const) {
  test(`MOBI ${invalid.name} original fails closed without a remote publication fallback`, async ({ page }) => {
    const fixture: ReflowableFixture = {
      format: 'mobi',
      mimeType: 'application/x-mobipocket-ebook',
      path: invalid.path
    };
    const bytes = await readFile(resolve(process.cwd(), '../..', invalid.path));
    const requests: string[] = [];
    await installFixtureRoutes(page, fixture, bytes, requests);
    await page.goto('/reader/mobi-local-resource');

    const shell = page.locator('[data-reader-shell="v3"]');
    const error = shell.locator('[data-reader-error-code]');
    await expect(error).toBeVisible();
    await expect(error).toHaveAttribute('data-reader-error-code', invalid.expectedCode);
    await expect(shell.locator('iframe')).toHaveCount(0);
    expect(requests.filter((path) => path === '/api/assets/mobi-local-asset')).toHaveLength(1);
    expect(requests.filter((path) => /\/publication\/(?:manifest|positions|chapter)/.test(path))).toEqual([]);
  });
}

for (const format of ['txt', 'mobi'] as const) {
  test(`${format.toUpperCase()} WASM digest mismatch fails closed in HTTP and secure contexts`, async ({ page }) => {
    const fixture = fixtures.find((item) => item.format === format);
    if (!fixture) throw new Error('FIXTURE_MISSING');
    const bytes = await readFile(resolve(process.cwd(), '../..', fixture.path));
    await installFixtureRoutes(page, fixture, bytes, []);
    const core = format === 'txt' ? 'chapter-core' : 'mobi-core';
    await page.route(`**/vendor/${core}/artifact-manifest.json`, async (route) => {
      const manifest: unknown = JSON.parse(await readFile(resolve(process.cwd(), 'public/vendor', core, 'artifact-manifest.json'), 'utf8'));
      if (!manifest || typeof manifest !== 'object') throw new Error('MANIFEST_INVALID');
      await route.fulfill({ json: { ...manifest, wasmSha256: '0'.repeat(64) } });
    });
    await page.goto(`/reader/${format}-local-resource`);
    const error = page.locator('[data-reader-error-code]');
    await expect(error).toBeVisible();
    await expect(error).toHaveAttribute('data-reader-error-code', /WASM/);
    await expect(page.locator('[data-reader-shell="v3"] iframe')).toHaveCount(0);
  });
}

if (process.env.READER_PWA_ORIGIN) {
  for (const fixture of fixtures) {
    test(`production reader service worker cold offline ${fixture.format}`, async ({ page, context }) => {
      const bytes = await readFile(resolve(process.cwd(), '../..', fixture.path));
      const requests: string[] = [];
      const url = `/reader/${fixture.format}-local-resource`;
      await installFixtureRoutes(page, fixture, bytes, requests);
      await page.goto(url);
      const opened = await visibleReaderFrame(page);
      const text = await opened.contentFrame().locator('body').innerText();
      await expect.poll(() => page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
      await revealReaderControls(page);
      await page.getByRole('button', { name: '阅读设置', exact: true }).click();
      await expect(page.locator('#reader-panel-title')).toHaveText('设置');
      await expect(page.getByText('原文件已完整保存在本机')).toHaveCount(0);
      await expect(page.getByText('本机暂时无法离线打开此书')).toHaveCount(0);
      await page.close();
      await context.setOffline(true);
      const cold = await context.newPage();
      const failures: string[] = [];
      cold.on('pageerror', (error) => failures.push(error.message));
      cold.on('requestfailed', (request) => {
        if (request.url().includes('/_next/static/') || request.url().includes('/vendor/')) failures.push(request.url());
      });
      await cold.goto(url, { waitUntil: 'domcontentloaded' });
      await expect.poll(() => cold.locator('[data-reader-shell] iframe:visible').count()
        .then((frames) => ({ frames: frames > 0, failures }))).toEqual({ frames: true, failures: [] });
      const reopened = await visibleReaderFrame(cold);
      await expect.poll(() => reopened.contentFrame().locator('body').innerText()).toBe(text);
      // Search the cached original through the reader, with no server or derived text index.
      const sample = text.match(/[\p{L}\p{N}]{2,12}/u)?.[0];
      expect(sample).toBeTruthy();
      await revealReaderControls(cold);
      await cold.getByRole('button', { name: '搜索本书' }).click();
      await cold.getByPlaceholder('搜索书中内容').fill(sample!);
      await expect(cold.locator('[data-reader-result] mark').first()).toContainText(sample!);
      await cold.locator('[data-reader-result]').first().click();
      await expect(cold.getByRole('button', { name: '返回原位置' })).toBeVisible();
      expect(failures).toEqual([]);
    });
  }
}
