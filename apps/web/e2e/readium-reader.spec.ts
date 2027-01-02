import { expect, test, type BrowserContext, type Page, type Route, type TestInfo } from '@playwright/test';
import { TextReader, Uint8ArrayReader, Uint8ArrayWriter, ZipWriter } from '@zip.js/zip.js';
import sharp from 'sharp';
import type { Locator } from '@readium/shared';
import type { ReaderPreferences } from '@shuku/reader-core';
import { mkdirSync, readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { resolve } from 'node:path';
import { checkReaderImageSave, installSpeechEngine, revealReaderControls, visibleReaderFrame as visibleReadiumFrame, withStandaloneReader } from './reader-controls';

test.beforeEach(async ({ context, baseURL }) => {
  await context.addCookies([{ name: 'shuku_session', value: 'readium-e2e-session', domain: new URL(baseURL ?? 'http://127.0.0.1:3100').hostname, path: '/' }]);
});

const chapterOne = `<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>第一章</title></head><body>
  <h1 id="chapter-title">第一章 Readium 验收</h1>
  <p id="opening">天地玄黄，宇宙洪荒。</p>
  ${Array.from({ length: 24 }, (_, index) => `<p id="filler-${index}">定位夹具正文 ${index + 1}：用于确保恢复目标不在首屏。</p>`).join('')}
  <p id="target">跨端恢复目标正文。</p>
</body></html>`;
const chapterTwo = `<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>第二章</title></head><body><h1 id="chapter-two">第二章</h1><p id="second-opening">第二章正文。</p></body></html>`;

type EpubFixtureItem = Readonly<{ href: string; archiveName?: string; title: string; body: string; illustration?: Uint8Array }>;

async function createEpub(items: readonly EpubFixtureItem[] = [
  { href: 'chapter1.xhtml', title: '第一章', body: chapterOne },
  { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo }
], language: string | null = 'zh-CN', includeToc = true, paddingBytes = 0, includeMimeType = true, navigation?: string, fixed = false): Promise<Uint8Array> {
  const writer = new ZipWriter(new Uint8ArrayWriter());
  if (includeMimeType) await writer.add('mimetype', new TextReader('application/epub+zip'), { level: 0 });
  await writer.add('META-INF/container.xml', new TextReader('<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>'));
  const manifest = items.map((item, index) => `<item id="item-${index}" href="${item.href}" media-type="application/xhtml+xml"/>`
    + (item.illustration ? `<item id="art-${index}" href="art-${index}.png" media-type="image/png"/>` : '')).join('');
  const spine = items.map((_item, index) => `<itemref idref="item-${index}"/>`).join('');
  await writer.add('content.opf', new TextReader(`<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Readium E2E</dc:title>${fixed ? '<meta property="rendition:layout">pre-paginated</meta>' : ''}${language ? `<dc:language>${language}</dc:language>` : ''}</metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>${manifest}</manifest><spine>${spine}</spine></package>`));
  await writer.add('nav.xhtml', new TextReader(`<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body>${navigation ?? `<nav epub:type="toc"><ol>${includeToc ? items.map((item) => `<li><a href="${item.href}">${item.title}</a></li>`).join('') : ''}</ol></nav>`}</body></html>`));
  for (const [index, item] of items.entries()) {
    await writer.add(item.archiveName ?? item.href, new TextReader(item.body));
    if (item.illustration) await writer.add(`art-${index}.png`, new Uint8ArrayReader(item.illustration));
  }
  if (paddingBytes > 0) await writer.add('padding.bin', new Uint8ArrayReader(new Uint8Array(paddingBytes)), { level: 0 });
  return writer.close();
}

function readiumLocator(cssSelector: string, highlight: string, progression = 0, href = 'chapter1.xhtml', position = 1) {
  return {
    href,
    type: 'application/xhtml+xml',
    locations: { cssSelector, fragments: [cssSelector.slice(1)], progression, position },
    text: { highlight }
  } as const;
}

function positionReport(locator: ReturnType<typeof readiumLocator>, displayPercent: number) {
  return {
    locator,
    presentation: {
      displayPercent,
      totalProgression: displayPercent / 100,
      currentHref: locator.href,
      chapter: null,
      page: null,
      playback: null
    }
  } as const;
}

function progressSnapshot(locator: ReturnType<typeof readiumLocator>, displayPercent: number, clientId = 'web-e2e', revision = 1) {
  return {
    schemaVersion: 5,
    revision,
    clientId,
    mutationId: '00000000-0000-4000-8000-000000000001',
    capturedAtEpochMillis: 100,
    receivedAtEpochMillis: 100,
    position: positionReport(locator, displayPercent)
  };
}

function readerBootstrap(progressSnapshotValue: Record<string, unknown> | null, fallbackPercent = 0) {
  const resource = { id: 'epub-resource', bookId: 'book-epub', title: '全本', resourceIndex: null, sortOrder: 0, format: 'EPUB', readerType: 'reflowable', pageCount: null, chapterCount: 2, durationMs: null, trackCount: null, progress: fallbackPercent, lastReadAt: null };
  return { ok: true, data: {
    schemaVersion: 5, userId: 'user-e2e', readerType: 'reflowable', sourceFormat: 'epub',
    resourceUrl: '/api/reader/v5/resources/epub-resource/publication',
    book: { id: 'book-epub', title: 'Readium E2E', author: 'Test', coverUrl: null },
    resourceCompleted: false,
    resource, availableResources: [resource],
    assets: [{ id: 'epub-asset', role: 'PRIMARY', mimeType: 'application/epub+zip', sizeBytes: 100, durationMs: null, discNumber: null, trackNumber: null, sortOrder: 0, url: '/api/assets/epub-asset' }],
    units: [],
    capabilities: { canGoNext: true, canGoPrevious: false, canJumpToProgress: false, canJumpToHref: true, canJumpToIndex: true, canZoom: false, canSelectText: true, supportsPagination: true, supportsScrolling: true, supportsSpreads: true },
    progressSnapshot: progressSnapshotValue, progressPercent: fallbackPercent
  } };
}

async function fulfillApi(route: Route, snapshot: Record<string, unknown> | null, fallbackPercent: number, writes: unknown[], epub: Uint8Array) {
  const request = route.request(); const pathname = new URL(request.url()).pathname;
  if (pathname.endsWith('/bootstrap')) return route.fulfill({ json: readerBootstrap(snapshot, fallbackPercent) });
  if (pathname.endsWith('/annotations') && request.method() === 'GET') {
    return route.fulfill({ json: { ok: true, data: { items: [] } } });
  }
  if (pathname === '/api/resources/epub-resource') return route.fulfill({ json: { ok: true, data: { resource: {
    id: 'epub-resource', bookId: 'book-epub', sourceNodeId: 'source-epub', title: '全本', format: 'EPUB', readerType: 'reflowable',
    sortOrder: 0, importStatus: 'READY', coverUrl: '', sizeBytes: epub.byteLength, readable: true, kindleSendAvailable: false,
    assets: [{ id: 'epub-asset', title: 'Original', resourceId: 'epub-resource', sourceNodeId: 'source-asset', role: 'PRIMARY', mimeType: 'application/epub+zip', sourceFormat: 'EPUB', sizeBytes: epub.byteLength, size: `${epub.byteLength} B`, mtimeMs: 1234, sortOrder: 0, url: '/api/assets/epub-asset', downloadUrl: '/api/assets/epub-asset?download=true' }]
  } } } });
  if (pathname === '/api/assets/epub-asset') return route.fulfill({ status: 200, contentType: 'application/epub+zip', headers: { 'Content-Length': String(epub.byteLength), 'X-Asset-Version': `${epub.byteLength}:1234` }, body: Buffer.from(epub) });
  if (pathname.endsWith('/progress')) {
    if (request.method() === 'GET') {
      const revision = typeof snapshot?.revision === 'number' ? snapshot.revision : 0;
      const etag = `"reader-v5-progress-${revision}"`;
      return route.fulfill({
        headers: { ETag: etag },
        json: { ok: true, data: { schemaVersion: 5, progressSnapshot: snapshot } }
      });
    }
    const body: unknown = request.postDataJSON(); writes.push(body);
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
  if (pathname === '/api/auth/me') return route.fulfill({ json: { ok: true, data: { user: { id: 'user-e2e', account: 'e2e@example.com', name: 'E2E', role: 'admin' }, authorization: { isAdmin: true, canManageSystem: true, allLibraryScopes: true, libraryIds: [], canViewManualImports: true, authzVersion: 1 } } } });
  return route.fulfill({ json: { ok: true, data: {} } });
}

async function setReaderLayout(
  page: Page,
  epub: Omit<Partial<ReaderPreferences['epub']>, 'design' | 'comfort'> & {
    design?: Partial<ReaderPreferences['epub']['design']>;
    comfort?: Partial<ReaderPreferences['epub']['comfort']>;
  },
  display?: Partial<ReaderPreferences['display']>
) {
  await page.addInitScript(settings => {
    // A newly loaded Readium chapter must not overwrite settings changed in the reader.
    if (window === window.top) localStorage.setItem('shuku:reader:device-defaults:user-e2e', JSON.stringify(settings));
  }, { schemaVersion: 6, epub, display });
}

async function installReaderRoutes(
  page: Page,
  snapshot: Record<string, unknown> | null = null,
  fallbackPercent = 0,
  items?: readonly EpubFixtureItem[],
  language: string | null = 'zh-CN'
) {
  const writes: unknown[] = [];
  const epub = await createEpub(items, language);
  await page.route('**/api/**', (route) => fulfillApi(route, snapshot, fallbackPercent, writes, epub));
  return writes;
}

async function emittedReadiumLocator(writes: readonly unknown[]): Promise<Locator> {
  const write = writes.at(-1);
  if (!write || typeof write !== 'object' || !('position' in write)
    || !write.position || typeof write.position !== 'object' || !('locator' in write.position)) {
    throw new Error('READIUM_POSITION_WRITE_MISSING');
  }
  // ADR 0028 preserves the SDK's opaque object. Requiring an application-defined
  // selector/text field rejects valid Readium Locators; validate SDK round-trip
  // while the surrounding assertions verify the rendered publication position.
  const { Locator } = await import('@readium/shared');
  const locator = Locator.deserialize(write.position.locator);
  if (!locator) throw new Error('READIUM_LOCATOR_DESERIALIZATION_FAILED');
  expect(locator.serialize()).toEqual(write.position.locator);
  return locator;
}

test('EPUB resolves encoded chapter filenames in both the spine and navigation', async ({ page }) => {
  const name = '章节 2.xhtml';
  await installReaderRoutes(page, null, 0, [
    { href: 'chapter1.xhtml', title: '第一章', body: chapterOne },
    { href: `Text/${encodeURIComponent(name)}`, archiveName: `Text/${name}`, title: '第二章', body: chapterTwo }
  ]);
  await page.goto('/reader/epub-resource?chapterKey=chapter-1');
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().getByText('第二章正文。')).toBeVisible();
});

test('EPUB with an absent mimetype entry and extra whitespace before XML still renders', async ({ page }) => {
  const epub = await createEpub([
    { href: 'chapter1.xhtml', title: '第一章', body: `\r\n  ${chapterOne}` }
  ], 'zh-CN', true, 0, false);
  await page.route('**/api/**', (route) => fulfillApi(route, null, 0, [], epub));
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#opening')).toHaveText('天地玄黄，宇宙洪荒。');
});

test('shared chapter key opens the same chapter and reports its identity', async ({ page }) => {
  await page.setViewportSize({ width: 411, height: 914 });
  const writes = await installReaderRoutes(page);
  await page.goto('/reader/epub-resource?chapterKey=chapter-1');
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().getByText('第二章正文。')).toBeVisible();
  await expect.poll(() => writes.some((write) => {
    if (!write || typeof write !== 'object' || !('position' in write)) return false;
    const serialized = JSON.stringify(write.position);
    return serialized.includes('"navigationKey":"chapter-1"');
  })).toBe(true);
  await page.locator('[data-reader-shell="v3"] > div.relative').dispatchEvent('click', {
    clientX: 205, clientY: 320
  });
  await page.getByRole('button', { name: '目录', exact: true }).click();
  const panel = page.locator('[data-reader-panel-surface="true"]');
  await expect(panel.getByRole('button', { name: /第二章/ })).toHaveAttribute('aria-current', 'location');
  await expect(panel.getByRole('button', { name: /第一章/ })).not.toHaveAttribute('aria-current', 'location');
});

test('empty authored TOC preserves readable body without synthesizing chapters', async ({ page }) => {
  await page.setViewportSize({ width: 411, height: 914 });
  const writes: unknown[] = [];
  const epub = await createEpub(undefined, 'zh-CN', false);
  await page.route('**/api/**', (route) => fulfillApi(route, null, 0, writes, epub));
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().getByText('第一章 Readium 验收')).toBeVisible();
  await page.locator('[data-reader-shell="v3"] > div.relative').dispatchEvent('click', {
    clientX: 205, clientY: 320
  });
  await page.getByRole('button', { name: '目录', exact: true }).click();
  const panel = page.locator('[data-reader-panel-surface="true"]');
  await expect(panel.getByText('暂无可跳转章节')).toBeVisible();
  await expect(panel.getByRole('button', { name: '第一章', exact: true })).toHaveCount(0);
});

test('desktop reader panels share dimensions and keep the bottom bar in place', async ({ page }, testInfo) => {
  test.skip(testInfo.project.use.isMobile === true);
  await page.setViewportSize({ width: 1440, height: 960 });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  const panel = page.locator('[data-reader-panel-surface]');
  const bar = page.locator('[data-reader-console-controls]');
  let firstPosition: number | undefined;
  for (const name of ['目录', '笔记', '外观', '阅读设置']) {
    await page.getByRole('button', { name, exact: true }).click();
    await expect(panel).toHaveCSS('width', '576px');
    await expect(panel).toHaveCSS('height', '728px');
    const position = (await bar.boundingBox())!.y;
    firstPosition ??= position;
    expect(position).toBeCloseTo(firstPosition, 0);
    await expect(panel.locator('select')).toHaveCount(0);
  }
});

test('captures the 411x914 Web mobile Reader parity states with a populated EPUB directory', async ({ page }, testInfo) => {
  await page.setViewportSize({ width: 411, height: 914 });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().getByText('第一章 Readium 验收')).toBeVisible();
  await page.addStyleTag({ content: '*,*::before,*::after{animation:none!important;transition:none!important}' });

  await page.locator('[data-reader-shell="v3"] > div.relative').dispatchEvent('click', {
    clientX: 205,
    clientY: 320
  });
  await expect(page.locator('[data-reader-console-surface="true"]')).toBeVisible();

  const outputDirectory = process.env.READER_VISUAL_OUTPUT_DIR
    ? resolve(process.env.READER_VISUAL_OUTPUT_DIR)
    : testInfo.outputPath('reader-web-mobile-parity-v1');
  mkdirSync(outputDirectory, { recursive: true });

  await page.screenshot({ path: resolve(outputDirectory, '00-controls.png') });

  const capturePanel = async (buttonName: string, outputName: string) => {
    await page.getByRole('button', { name: buttonName, exact: true }).click();
    await expect(page.locator('[data-reader-panel-surface="true"]')).toBeVisible();
    await page.screenshot({ path: resolve(outputDirectory, outputName) });
    await page.getByRole('button', { name: '关闭面板', exact: true }).click();
    await expect(page.locator('[data-reader-panel-surface="true"]')).toHaveCount(0);
  };

  await page.getByRole('button', { name: '目录', exact: true }).click();
  const contentsPanel = page.locator('[data-reader-panel-surface="true"]');
  await expect(contentsPanel).toBeVisible();
  await expect(contentsPanel.getByText('第一章', { exact: true })).toBeVisible();
  await expect(contentsPanel.getByText('第二章', { exact: true })).toBeVisible();
  await page.screenshot({ path: resolve(outputDirectory, '01-toc.png') });
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();

  await capturePanel('笔记', '02-notes.png');
  await capturePanel('外观', '03-appearance.png');
  await capturePanel('阅读设置', '04-settings.png');
});

test('Readium opens a cached original EPUB without manifest, positions or chapter requests', async ({ page }, testInfo) => {
  const requests: string[] = [];
  page.on('request', (request) => requests.push(new URL(request.url()).pathname));
  const writes = await installReaderRoutes(page); await page.goto('/reader/epub-resource');
  if (testInfo.project.name === 'http-chrome') {
    expect(await page.evaluate(() => ({ secure: isSecureContext, caches: typeof caches, subtle: typeof crypto.subtle })))
      .toEqual({ secure: false, caches: 'undefined', subtle: 'undefined' });
  }
  const frame = await visibleReadiumFrame(page); await expect(frame.contentFrame().getByText('第一章 Readium 验收')).toBeVisible();
  await expect.poll(() => writes.length, { timeout: 10_000 }).toBeGreaterThan(0);
  expect((await emittedReadiumLocator(writes)).href).toBe('chapter1.xhtml');
  await page.reload();
  const reopenedFrame = await visibleReadiumFrame(page);
  await expect(reopenedFrame.contentFrame().getByText('第一章 Readium 验收')).toBeVisible();
  expect(requests.filter((path) => /\/publication\/(?:manifest|positions|chapter)/.test(path))).toEqual([]);
  expect(requests.filter((path) => path === '/api/assets/epub-asset')).toHaveLength(1);
});

test('Readium recovers an unclosed break in the last EPUB chapter without loading external content', async ({ page }) => {
  const requests: string[] = [];
  await page.route('https://reader-safety.invalid/**', async (route) => {
    requests.push(route.request().url());
    await route.abort();
  });
  const body = readFileSync(resolve('../../packages/reader-contracts/fixtures/normalization-v5/recoverable.xhtml'), 'utf8');
  const target = readiumLocator('#chapter-two', '第二章', 0, 'chapter2.xhtml', 2);
  await installReaderRoutes(page, progressSnapshot(target, 70, 'ios-e2e', 7), 0, [
    { href: 'chapter1.xhtml', title: '第一章', body: chapterOne },
    { href: 'chapter2.xhtml', title: '第二章', body }
  ]);
  await page.goto('/reader/epub-resource');
  const content = (await visibleReadiumFrame(page)).contentFrame();
  await expect(content.locator('#retained')).toContainText('末章可读');
  await expect(content.locator('#authored-script, [onload], [onerror], img[src*="reader-safety.invalid"]')).toHaveCount(0);
  expect(requests).toEqual([]);
});

test('Readium sanitizes active EPUB content and never lets authored content initiate network requests', async ({ page }) => {
  const requests: string[] = [];
  let authoredNetworkRequests = 0;
  page.on('request', (request) => requests.push(new URL(request.url()).pathname));
  await page.route('https://reader-safety.invalid/**', async (route) => {
    authoredNetworkRequests += 1;
    await route.abort();
  });
  await installReaderRoutes(page, null, 0, [{
    href: 'chapter1.xhtml',
    title: 'Unsafe',
    body: `<?xml version="1.0"?>
      <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
      <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Sanitized</title>
      <style>@import url("https://reader-safety.invalid/author.css"); .remote{background:url("https://reader-safety.invalid/background.png")}</style>
      <script id="authored-active-script">fetch("https://reader-safety.invalid/script-fetch")</script></head><body onload="fetch('https://reader-safety.invalid/onload')">
      <h1 id="safe-heading">安全正文仍然可读</h1>
      <a id="unsafe-link" href="javascript:alert(1)">unsafe</a>
      <img id="remote-image" src="https://reader-safety.invalid/remote.png" alt="remote"/>
      <svg xmlns="http://www.w3.org/2000/svg"><image id="remote-svg" href="https://reader-safety.invalid/vector.png"/></svg>
      </body></html>`
  }]);

  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  const content = frame.contentFrame();
  await expect(content.locator('#safe-heading')).toBeVisible();
  await expect(content.locator('#authored-active-script')).toHaveCount(0);
  await expect(content.locator('#unsafe-link')).not.toHaveAttribute('href', /.+/);
  await expect(content.locator('#remote-image')).not.toHaveAttribute('src', /.+/);
  await expect(content.locator('#remote-svg')).not.toHaveAttribute('href', /.+/);
  await expect.poll(() => authoredNetworkRequests).toBe(0);
  expect(requests.filter((path) => path === '/api/assets/epub-asset')).toHaveLength(1);
  expect(requests.filter((path) => /\/publication\/(?:manifest|positions|chapter)/.test(path))).toEqual([]);
});

test('dragging the progress slider shows a percentage until release', async ({ page }) => {
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  const slider = page.getByRole('slider', { name: '阅读进度' });
  await expect(slider).toBeVisible();
  await slider.hover();
  const box = (await slider.boundingBox())!;
  const y = box.y + box.height / 2;
  await page.mouse.move(box.x + box.width * 0.25, y);
  await page.mouse.down();
  const tip = page.getByRole('tooltip');
  await expect(tip).toHaveText(/^2[0-9]%$/);
  await page.mouse.move(box.x + box.width * 0.75, y, { steps: 5 });
  await expect(tip).toHaveText(/^7[0-9]%$/);
  await page.mouse.up();
  await expect(tip).toHaveCount(0);
  await expect(page.getByRole('button', { name: '返回原位置' })).toBeVisible();
});

test('Readium progress advances while paging inside the same chapter', async ({ page }) => {
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  const bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  const progress = page.locator('input[aria-label="阅读进度"]:visible');
  await expect(progress).toHaveAttribute('step', '0.1');
  const before = Number(await progress.inputValue());

  await page.mouse.click(bounds.x + bounds.width - 20, bounds.y + bounds.height / 2);

  await expect.poll(async () => Number(await progress.inputValue())).toBeGreaterThan(before);
});

for (const mode of ['paginated', 'scrolled', 'vertical'] as const) {
  test(`Readium returns the visible ${mode} chapter to its start with Home and the progress slider`, async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await setReaderLayout(page, mode === 'vertical'
      ? { writingMode: 'vertical', readingProgression: 'rtl' }
      : { flow: mode });
    await installReaderRoutes(page);
    await page.goto('/reader/epub-resource');
    const frame = (await visibleReadiumFrame(page)).contentFrame();
    const offset = () => frame.locator('html').evaluate((_, mode) => mode === 'scrolled' ? window.scrollY : Math.abs(window.scrollX), mode);
    const advance = async () => {
      await page.keyboard.press(mode === 'vertical' ? 'ArrowLeft' : 'ArrowRight');
      await expect.poll(offset).toBeGreaterThan(100);
    };
    await advance();
    await frame.locator('body').press('Home');
    await expect.poll(offset).toBe(0);
    await expect(frame.locator('#chapter-title')).toBeInViewport();
    await advance();
    await revealReaderControls(page);
    const slider = page.getByRole('slider', { name: '阅读进度' });
    await expect.poll(async () => Number(await slider.inputValue())).toBeGreaterThan(0);
    await slider.fill('0');
    await expect.poll(offset).toBe(0);
    await expect(frame.locator('#chapter-title')).toBeInViewport();
  });
}

test('Readium highlights the current chapter and enables adjacent chapter navigation', async ({ page }) => {
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  const bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  await page.mouse.click(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
  await page.getByRole('button', { name: '目录' }).click();

  const firstChapter = page.getByRole('button', { name: /第一章/ });
  const secondChapter = page.getByRole('button', { name: /第二章/ });
  const previous = page.locator('button[aria-label="上一章"]:visible');
  const next = page.locator('button[aria-label="下一章"]:visible');
  await expect(firstChapter).toHaveAttribute('aria-current', 'location');
  // Compact Reader places chapter controls on the home console, below the TOC.
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  await expect(previous).toBeDisabled();
  await expect(next).toBeEnabled();

  await next.click();
  await page.getByRole('button', { name: '目录', exact: true }).click();
  await expect(secondChapter).toHaveAttribute('aria-current', 'location');
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  await expect(previous).toBeEnabled();
  await expect(next).toBeDisabled();

  await previous.click();
  await page.getByRole('button', { name: '目录', exact: true }).click();
  await expect(firstChapter).toHaveAttribute('aria-current', 'location');
});

test('Readium treats local EPUB reading order as the only正文 source', async ({ page }) => {
  await installReaderRoutes(page, null, 0, [
    { href: 'cover.xhtml', title: '封面', body: '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>封面</title></head><body><p id="front-cover">封面前置页</p></body></html>' },
    { href: 'contents.xhtml', title: '目录', body: '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>目录</title></head><body><p id="front-contents">目录前置页</p></body></html>' },
    { href: 'chapter1.xhtml', title: '第一章', body: chapterOne },
    { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo }
  ]);

  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#front-cover')).toBeVisible();

  await frame.contentFrame().locator('body').press('End');
  const finalFrame = await visibleReadiumFrame(page);
  await expect(finalFrame.contentFrame().locator('#chapter-two')).toBeVisible();
  await finalFrame.contentFrame().locator('body').press('Home');
  const startFrame = await visibleReadiumFrame(page);
  await expect(startFrame.contentFrame().locator('#front-cover')).toBeVisible();
});

for (const flow of ['paginated', 'scrolled'] as const) {
  test(`Readium keeps full-width illustrations inside ${flow} paragraphs without removing text indentation`, async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await setReaderLayout(page, { flow });
    const image = (width: string) => `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="24"><rect width="100%" height="24" fill="#27736e"/></svg>`;
    await installReaderRoutes(page, null, 0, [{
      href: 'chapter1.xhtml', title: '插图',
      body: `<html xmlns="http://www.w3.org/1999/xhtml"><head><title>插图</title>
        <style>p { text-indent: 2em; } #art svg { width: 100% !important; }</style></head><body>
        <p id="opening">正文段落。</p><p id="art">${image('100%')}</p><p id="inline">文中${image('24')}插图。</p>
      </body></html>`
    }]);
    await page.goto('/reader/epub-resource');
    const frame = (await visibleReadiumFrame(page)).contentFrame();
    const art = frame.locator('#art');
    await expect(art.locator('svg')).toBeVisible();
    const indent = (selector: string) => frame.locator(selector).evaluate(el => parseFloat(getComputedStyle(el).textIndent));
    expect(await indent('#opening')).toBeGreaterThan(0);
    expect(await indent('#inline')).toBe(await indent('#opening'));
    const { left, right } = await art.evaluate(el => {
      const paragraph = el.getBoundingClientRect();
      const image = el.querySelector('svg')!.getBoundingClientRect();
      return { left: image.left - paragraph.left, right: paragraph.right - image.right };
    });
    expect(left).toBeCloseTo(0, 0);
    expect(right).toBeCloseTo(0, 0);
  });
}

test('Readium applies block margins to every page viewport without special-casing covers', async ({ page }) => {
  await installReaderRoutes(page, null, 0, [
    { href: 'cover.xhtml', title: '封面', body: '<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Cover</title><style>body{text-align:center;padding:0;margin:0}</style></head><body><div><svg xmlns="http://www.w3.org/2000/svg" width="100%" height="100%" viewBox="0 0 521 751" preserveAspectRatio="none"><rect id="cover-art" width="521" height="751" fill="#315b48"/></svg></div></body></html>' },
    { href: 'contents.xhtml', title: '目录', body: '<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>目录</title></head><body><p id="front-contents">目录前置页</p></body></html>' },
    { href: 'chapter1.xhtml', title: '第一章', body: '<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>第一章</title></head><body><h1 id="chapter-title">第一章 Readium 验收</h1><p>短章正文。</p></body></html>' },
    { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo }
  ]);

  await page.goto('/reader/epub-resource');
  let frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#cover-art')).toHaveCount(1);
  const coverLayout = await frame.contentFrame().locator('body').evaluate((body) => {
    const documentElement = body.ownerDocument.documentElement;
    const cover = body.ownerDocument.querySelector('#cover-art');
    const coverRect = cover?.getBoundingClientRect();
    return {
      speciallyClassified: body.hasAttribute('data-shuku-readium-media-only'),
      paddingBlock: getComputedStyle(body).paddingBlock,
      scrollWidth: documentElement.scrollWidth,
      clientWidth: documentElement.clientWidth,
      coverX: coverRect?.x ?? -1
    };
  });
  expect(coverLayout).toEqual({
    speciallyClassified: false,
    paddingBlock: '0px',
    scrollWidth: coverLayout.clientWidth,
    clientWidth: coverLayout.clientWidth,
    coverX: expect.any(Number)
  });
  expect(coverLayout.coverX).toBeGreaterThanOrEqual(0);
  expect(coverLayout.coverX).toBeLessThan(coverLayout.clientWidth);
  const readerViewport = page.locator('[data-reader-viewport="stable"]');
  // The iframe is attached before Readium applies the publication's layout.
  // Measure both margins in the same frame once the viewport has settled.
  await expect(async () => {
    const [viewportBounds, pageBounds] = await Promise.all([readerViewport.boundingBox(), frame.boundingBox()]);
    if (!viewportBounds || !pageBounds) throw new Error('READIUM_VIEWPORT_BOUNDS_MISSING');
    const expectedMargin = viewportBounds.width <= 640
      ? Math.max(16, Math.min(32, viewportBounds.height * 0.025))
      : Math.max(32, Math.min(64, viewportBounds.height * 0.05));
    expect(pageBounds.y - viewportBounds.y).toBeCloseTo(expectedMargin, 0);
    expect(viewportBounds.y + viewportBounds.height - (pageBounds.y + pageBounds.height)).toBeCloseTo(expectedMargin, 0);
  }).toPass({ timeout: 15_000 });

  const bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  await page.mouse.click(bounds.x + bounds.width - 20, bounds.y + bounds.height / 2);
  frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#front-contents')).toBeVisible();
});

test('Readium scroll page turns stay in the visible long chapter after crossing a boundary', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await setReaderLayout(page, { flow: 'scrolled' });
  await installReaderRoutes(page, null, 0, [
    { href: 'chapter1.xhtml', title: '第一章', body: chapterTwo.replaceAll('第二章', '第一章') },
    { href: 'chapter2.xhtml', title: '第二章', body: `<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第二章</title></head><body><h1>第二章</h1>${'<p>长章正文，不得跳过尚未阅读的后续段落。</p>'.repeat(100)}</body></html>` },
    { href: 'chapter3.xhtml', title: '第三章', body: chapterTwo.replaceAll('第二章', '第三章') }
  ]);
  await page.goto('/reader/epub-resource');
  let frame = await visibleReadiumFrame(page);
  let bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  await page.mouse.click(bounds.x + bounds.width - 12, bounds.y + bounds.height / 2);
  frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('h1')).toHaveText('第二章');
  // Allow the navigation callback to paint, then move during the old edge-reset window.
  const firstScroll = await frame.contentFrame().locator('html').evaluate(async () => {
    for (let frame = 0; frame < 4; frame++) await new Promise(requestAnimationFrame);
    window.scrollBy(0, 150);
    await new Promise(resolve => setTimeout(resolve, 500));
    return window.scrollY;
  });
  expect(firstScroll).toBeGreaterThan(100);
  await frame.contentFrame().locator('html').evaluate(() => window.scrollTo(0, 0));
  bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  await page.mouse.click(bounds.x + bounds.width - 12, bounds.y + bounds.height / 2);
  await expect.poll(() => frame.contentFrame().locator('html').evaluate(() => window.scrollY)).toBeGreaterThan(100);
  await expect(frame.contentFrame().locator('h1')).toHaveText('第二章');
  // Returning within the chapter must use that same current document as well.
  await page.mouse.click(bounds.x + 12, bounds.y + bounds.height / 2);
  await expect.poll(() => frame.contentFrame().locator('html').evaluate(() => window.scrollY)).toBeLessThan(5);
  await expect(frame.contentFrame().locator('h1')).toHaveText('第二章');
});

for (const direction of ['next', 'previous'] as const) {
  test(`Readium ignores the Safari compatibility click retargeted outside the iframe after ${direction} chapter navigation`, async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    const longBody = '<p>长章正文用于检查跨章后仍停留在目标边缘页。</p>'.repeat(80);
    await installReaderRoutes(page, null, 0, [
      { href: 'chapter1.xhtml', title: '第一章', body: `<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第一章</title></head><body><h1>第一章</h1>${longBody}</body></html>` },
      { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo },
      { href: 'chapter3.xhtml', title: '第三章', body: `<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第三章</title></head><body><h1>第三章</h1>${longBody}</body></html>` }
    ]);
    await page.goto('/reader/epub-resource?chapterKey=chapter-1');
    let frame = await visibleReadiumFrame(page);
    await expect(frame.contentFrame().locator('h1')).toHaveText('第二章');
    const bounds = await frame.boundingBox();
    if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
    const x = bounds.x + bounds.width * (direction === 'next' ? 0.95 : 0.05);
    const y = bounds.y + bounds.height / 2;
    await page.mouse.click(x, y);
    frame = await visibleReadiumFrame(page);
    await expect(frame.contentFrame().locator('h1')).toHaveText(direction === 'next' ? '第三章' : '第一章');
    const position = await frame.contentFrame().locator('html').evaluate(() => window.scrollX);
    // On a real iPhone PWA, Safari retargets the touch's compatibility click
    // to this outer container when the originating chapter iframe is hidden.
    await page.locator('[data-reader-input-bridge="ready"]').dispatchEvent('click', { clientX: x, clientY: y });
    await page.waitForTimeout(250);
    expect(await frame.contentFrame().locator('html').evaluate(() => window.scrollX)).toBe(position);
  });
}

async function changeReaderFlow(page: Page, name: string) {
  await page.getByRole('button', { name: '阅读方式与页面', exact: true }).click();
  const group = page.getByRole('group', { name: '阅读方式' });
  await group.getByRole('button', { name, exact: true }).click();
  await page.getByRole('button', { name: '返回阅读设置' }).click();
}

test('Readium keeps the same body gutters when switching between paginated and scrolling', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  let frame = await visibleReadiumFrame(page);
  const measure = () => frame.contentFrame().locator('p').first().evaluate(p => ({
    left: p.getBoundingClientRect().left,
    right: innerWidth - p.getBoundingClientRect().right
  }));
  const paginated = await measure();
  expect(paginated.left).toBeCloseTo(16, 0);
  expect(paginated.right).toBeCloseTo(paginated.left, 0);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '阅读设置', exact: true }).click();
  await changeReaderFlow(page, '滚动');
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  frame = await visibleReadiumFrame(page);
  await expect.poll(() => frame.contentFrame().locator('html').evaluate(root => root.style.getPropertyValue('--USER__view'))).toBe('readium-scroll-on');
  expect(await measure()).toEqual(paginated);
  await page.mouse.click(195, 420);
  await expect(page.getByRole('button', { name: '外观' })).toBeHidden();
  await frame.contentFrame().locator('html').evaluate(root => window.scrollTo(0, root.scrollHeight));
  await expect.poll(() => frame.contentFrame().locator('#target').evaluate(paragraph => {
    const range = document.createRange();
    range.selectNodeContents(paragraph);
    const text = range.getBoundingClientRect();
    return text.height > 0 && text.top >= 0 && text.bottom <= innerHeight;
  })).toBe(true);
  const footer = page.locator('.shuku-reader-bottom-bleed:not(.shuku-reader-bottom-console)');
  await expect(footer).toHaveCSS('opacity', '1');
  const bounds = await frame.boundingBox();
  const label = await footer.locator('span').first().boundingBox();
  if (!bounds || !label) throw new Error('READIUM_FOOTER_BOUNDS_MISSING');
  expect(bounds.y + bounds.height).toBeLessThanOrEqual(label.y);
});

test('scrolled Readium removes the fixed page gutters and counts mobile insets only once', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await setReaderLayout(page, { flow: 'scrolled' }, { progressStyle: 'hidden', showClock: false });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  await expect.poll(() => frame.boundingBox()).toEqual({ x: 0, y: 0, width: 390, height: 844 });
  await page.evaluate(() => {
    document.documentElement.style.setProperty('--shuku-safe-area-top', '47px');
    document.documentElement.style.setProperty('--shuku-safe-area-bottom', '34px');
  });
  for (const height of [844, 710, 844]) {
    await page.setViewportSize({ width: 390, height });
    await expect.poll(() => frame.boundingBox()).toEqual({ x: 0, y: 47, width: 390, height: height - 47 - 34 });
  }
});

for (const [flow, fontSize] of [['paginated', 18], ['scrolled', 27]] as const) {
  test(`Readium uses the selected body size in ${flow} books without a publisher stylesheet`, async ({ page }) => {
    await setReaderLayout(page, { flow, fontSize });
    await installReaderRoutes(page);
    await page.goto('/reader/epub-resource');
    const frame = (await visibleReadiumFrame(page)).contentFrame();
    // Readium scales the whole document. Measure one rendered em including CSS zoom.
    const em = (selector: string) => frame.locator(selector).evaluate(element => {
      const measure = document.createElement('span');
      measure.style.cssText = 'display:inline-block;width:1em;height:0';
      element.append(measure);
      const width = measure.getBoundingClientRect().width;
      measure.remove();
      return width;
    });
    await expect.poll(() => em('#opening')).toBeCloseTo(fontSize, 0);
    expect(await em('#chapter-title')).toBeGreaterThan(fontSize);
  });
}

test('Readium iframe routes center and jittered edge mouse taps without leaving a blue selection', async ({ page }) => {
  await installReaderRoutes(page, null, 0, [
    { href: 'chapter1.xhtml', title: '短章', body: '<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>短章</title></head><body><h1 id="short-title">短章</h1><p id="short-opening">用于点击翻页与选择保护，拖动选择这段正文时不能翻页。</p><a id="inside-link" href="#short-title">内部链接</a></body></html>' },
    { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo }
  ]);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  const bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  const centerX = bounds.x + bounds.width * 0.5;
  const centerY = bounds.y + bounds.height * 0.5;
  await expect(page.getByRole('button', { name: '外观' })).toBeHidden();

  await page.mouse.click(centerX, centerY);
  await expect(page.getByRole('button', { name: '外观' })).toBeVisible();
  await page.mouse.click(centerX, centerY);
  await expect(page.getByRole('button', { name: '外观' })).toBeHidden();

  await frame.contentFrame().locator('#inside-link').click();
  await expect(frame.contentFrame().locator('#short-title')).toBeVisible();
  await expect(page.getByRole('button', { name: '外观' })).toBeHidden();

  // The paragraph wraps on phones. Its midpoint can fall between two lines
  // or in the indentation, so start a real drag on the first row of glyphs.
  const textBounds = await frame.contentFrame().locator('#short-opening').evaluate((element, frameBounds) => {
    const range = document.createRange();
    range.selectNodeContents(element);
    const rect = range.getClientRects()[0];
    if (!rect) throw new Error('READIUM_TEXT_BOUNDS_MISSING');
    return { x: frameBounds.x + rect.left, y: frameBounds.y + rect.top, width: rect.width, height: rect.height };
  }, bounds);
  await page.mouse.move(textBounds.x + 6, textBounds.y + textBounds.height / 2);
  await page.mouse.down();
  await page.mouse.move(textBounds.x + Math.min(180, textBounds.width - 6), textBounds.y + textBounds.height / 2);
  await page.mouse.up();
  await expect.poll(() => frame.contentFrame().locator('body').evaluate(() => window.getSelection()?.toString() ?? '')).not.toBe('');
  await expect(frame.contentFrame().locator('#chapter-two')).toHaveCount(0);
  await frame.contentFrame().locator('body').evaluate(() => window.getSelection()?.removeAllRanges());

  await frame.contentFrame().locator('body').evaluate((body) => {
    body.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, pointerId: 31, isPrimary: true, pointerType: 'touch', clientX: 500, clientY: 300 }));
    body.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, pointerId: 32, isPrimary: false, pointerType: 'touch', clientX: 530, clientY: 300 }));
    body.dispatchEvent(new PointerEvent('pointerup', { bubbles: true, pointerId: 31, isPrimary: true, pointerType: 'touch', clientX: 500, clientY: 300 }));
  });
  await expect(page.getByRole('button', { name: '外观' })).toBeHidden();

  const startX = bounds.x + bounds.width * 0.9;
  const startY = bounds.y + bounds.height * 0.5;
  await page.mouse.move(startX, startY);
  await page.mouse.down();
  await page.mouse.move(startX + 4, startY + 1);
  await page.mouse.up();

  const nextFrame = await visibleReadiumFrame(page);
  await expect(nextFrame.contentFrame().locator('#chapter-two')).toBeVisible();
  await expect.poll(() => nextFrame.contentFrame().locator('body').evaluate(() => window.getSelection()?.toString() ?? '')).toBe('');
});

for (const direction of ['next', 'previous'] as const) {
  test(`Readium jittered touch crosses one chapter ${direction} without an extra page command`, async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await installReaderRoutes(page, null, 0, Array.from({ length: 3 }, (_, index) => ({
      href: `chapter${index + 1}.xhtml`,
      title: `Chapter ${index + 1}`,
      body: `<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter ${index + 1}</title></head><body><h1 id="chapter-${index + 1}">Chapter ${index + 1}</h1><p>Short chapter for boundary navigation.</p></body></html>`
    })));
    await page.goto('/reader/epub-resource?chapterKey=chapter-1');
    const frame = await visibleReadiumFrame(page);
    await expect(frame.contentFrame().locator('#chapter-2')).toBeVisible();
    await frame.contentFrame().locator('body').evaluate((body, step) => {
      const view = body.ownerDocument.defaultView;
      if (!view) throw new Error('READIUM_FRAME_WINDOW_MISSING');
      const frameElement = view.frameElement;
      if (!frameElement) throw new Error('READIUM_FRAME_ELEMENT_MISSING');
      frameElement.setAttribute('data-test-page-commands', '0');
      view.addEventListener('message', (event: MessageEvent<unknown>) => {
        const data = event.data;
        if (!data || typeof data !== 'object' || !('key' in data)) return;
        if (data.key === 'go_next' || data.key === 'go_prev') {
          frameElement.setAttribute('data-test-page-commands', String(Number(frameElement.getAttribute('data-test-page-commands')) + 1));
        }
      });
      const startX = view.innerWidth * (step === 'next' ? 0.9 : 0.1);
      const y = view.innerHeight / 2;
      const delta = step === 'next' ? -8 : 8;
      const pointer = (type: string, x: number, movementX = 0) => body.dispatchEvent(new PointerEvent(type, {
        bubbles: true, cancelable: true, pointerId: 51, isPrimary: true, pointerType: 'touch',
        clientX: x, clientY: y, movementX, movementY: 0
      }));
      const touch = (type: string, x: number) => {
        const point = new Touch({ identifier: 51, target: body, clientX: x, clientY: y });
        body.dispatchEvent(new TouchEvent(type, {
          bubbles: true, cancelable: true, changedTouches: [point],
          touches: type === 'touchend' ? [] : [point], targetTouches: type === 'touchend' ? [] : [point]
        }));
      };
      pointer('pointerdown', startX);
      touch('touchstart', startX);
      pointer('pointermove', startX + delta, delta);
      touch('touchmove', startX + delta);
      pointer('pointerup', startX + delta);
      touch('touchend', startX + delta);
    }, direction);
    const target = direction === 'next' ? 3 : 1;
    await expect((await visibleReadiumFrame(page)).contentFrame().locator(`#chapter-${target}`)).toBeVisible();
    // A boundary swipe already navigates through Readium's touch handler. The
    // same gesture must not also enqueue the application's discrete page turn.
    await expect(page.locator('iframe[data-test-page-commands]')).toHaveAttribute('data-test-page-commands', '0');
  });
}

test.describe('Readium native touch input', () => {
  test.use({ hasTouch: true });

  test('paginated text stays still while held and turns one page on release', async ({ page, context }) => {
    await installReaderRoutes(page, null, 0, [{
      href: 'chapter1.xhtml', title: '长章',
      body: `<html xmlns="http://www.w3.org/1999/xhtml"><head><title>长章</title></head><body>${'<p>分页时按住并拖动，正文始终停在原处。</p>'.repeat(150)}</body></html>`
    }]);
    await page.goto('/reader/epub-resource');
    const frame = await visibleReadiumFrame(page);
    const bounds = await frame.boundingBox();
    if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
    const root = frame.contentFrame().locator('html');
    const position = () => root.evaluate((html) => ({
      x: window.scrollX, y: window.scrollY, transform: getComputedStyle(html).transform
    }));
    const width = await root.evaluate(() => window.innerWidth);
    const y = bounds.y + bounds.height / 2;
    await page.mouse.move(bounds.x + bounds.width / 3, y);
    await page.mouse.down();
    await page.mouse.move(bounds.x + bounds.width - 2, y, { steps: 8 });
    expect(await position()).toEqual({ x: 0, y: 0, transform: 'none' });
    await page.mouse.up();
    await root.evaluate(() => window.getSelection()?.removeAllRanges());

    const input = await context.newCDPSession(page);
    const drag = async (from: number, to: number, pageIndex: number, cancel = false) => {
      const point = (x: number) => [{ x: bounds.x + bounds.width * x, y }];
      await input.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: point(from) });
      for (let step = 1; step <= 4; step += 1) {
        await input.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: point(from + (to - from) * step / 4) });
        expect(await position()).toEqual({ x: width * pageIndex, y: 0, transform: 'none' });
      }
      await input.send('Input.dispatchTouchEvent', { type: cancel ? 'touchCancel' : 'touchEnd', touchPoints: [] });
    };

    await drag(0.2, 0.8, 0, true);
    await drag(0.8, 0.2, 0);
    await expect.poll(position).toEqual({ x: width, y: 0, transform: 'none' });
    await drag(0.7, 0.6, 1);
    await drag(0.2, 0.8, 1);
    await expect.poll(position).toEqual({ x: 0, y: 0, transform: 'none' });

    await revealReaderControls(page);
    await page.getByRole('button', { name: '阅读设置', exact: true }).click();
    await page.getByRole('button', { name: '阅读方式与页面', exact: true }).click();
    const rtl = page.getByRole('group', { name: '阅读方向' }).getByRole('button', { name: '右至左', exact: true });
    await rtl.click();
    await expect(rtl).toHaveAttribute('aria-pressed', 'true');
    await page.getByRole('button', { name: '返回阅读设置' }).click();
    await page.getByRole('button', { name: '关闭面板', exact: true }).click();
    await drag(0.2, 0.8, 0);
    await expect.poll(async () => Math.abs((await position()).x)).toBe(width);
  });

  test('scrolling remains native after reading-mode switches and reopening', async ({ page, context }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await installReaderRoutes(page, null, 0, [{
      href: 'chapter1.xhtml', title: '长章',
      body: `<html xmlns="http://www.w3.org/1999/xhtml"><head><title>长章</title></head><body><h1>长章</h1>${'<p>滚动的长章正文用于验证手机原生上下滑动不会被切换模式锁住。</p>'.repeat(100)}</body></html>`
    }]);
    await page.goto('/reader/epub-resource');
    const input = await context.newCDPSession(page);
    for (let round = 0; round < 2; round += 1) {
      await revealReaderControls(page);
      await page.getByRole('button', { name: '阅读设置', exact: true }).click();
      const viewport = page.locator('[data-reader-viewport="stable"]');
      // The native iframe must remain outside inert while the SDK creates its
      // replacement frame. The modal still hides background content from AT.
      await expect(viewport).toHaveJSProperty('inert', false);
      await expect(viewport).toHaveAttribute('aria-hidden', 'true');
      const closePanel = page.getByRole('button', { name: '关闭面板', exact: true });
      await closePanel.focus();
      await page.keyboard.press('Shift+Tab');
      await expect.poll(() => page.getByRole('dialog').evaluate((dialog) => dialog.contains(document.activeElement))).toBe(true);
      await page.keyboard.press('Tab');
      await expect(closePanel).toBeFocused();
      await changeReaderFlow(page, '滚动');
      await page.evaluate(() => {
        const consolePanel = document.querySelector('[data-reader-controller="bottom-console"]')!;
        const observer = new MutationObserver(() => {
          if (consolePanel.getAttribute('data-reader-panel-state') !== 'home') return;
          observer.disconnect();
          const target = document.elementFromPoint(innerWidth / 2, innerHeight * 0.75);
          document.documentElement.dataset.testDismissHit = target?.closest('[data-reader-controller]')
            ?.getAttribute('data-reader-controller') ?? target?.tagName;
        });
        observer.observe(consolePanel, { attributes: true, attributeFilter: ['data-reader-panel-state'] });
      });
      await closePanel.click();
      await expect(viewport).not.toHaveAttribute('aria-hidden', 'true');
      expect(await page.locator('html').getAttribute('data-test-dismiss-hit')).not.toBe('bottom-console');
      // The constructor must choose the same native snapper as a subsequent
      // submitPreferences call when the saved preference already enables scroll.
      if (round === 1) await page.reload();
      const frame = await visibleReadiumFrame(page);
      await expect.poll(() => frame.contentFrame().locator('html').evaluate((root) => root.style.getPropertyValue('--USER__view'))).toBe('readium-scroll-on');
      await page.evaluate(() => {
        document.documentElement.dataset.testScrollBoundaryEvents = '0';
        window.addEventListener('message', (event: MessageEvent<unknown>) => {
          const data = event.data;
          if (!data || typeof data !== 'object' || !('key' in data)) return;
          if (data.key === 'no_less' || data.key === 'no_more') {
            const root = document.documentElement;
            root.dataset.testScrollBoundaryEvents = String(Number(root.dataset.testScrollBoundaryEvents) + 1);
          }
        });
      });
      const bounds = await frame.boundingBox();
      if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
      const before = await frame.contentFrame().locator('html').evaluate(() => window.scrollY);
      const x = bounds.x + bounds.width / 2;
      const y = bounds.y + bounds.height * 0.75;
      await input.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] });
      for (let step = 1; step <= 10; step += 1) {
        await input.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x: x + step * 1.2, y: y - step * 20 }] });
        await page.waitForTimeout(16);
      }
      await input.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
      await expect.poll(() => frame.contentFrame().locator('html').evaluate(() => window.scrollY)).toBeGreaterThan(before + 30);
      await expect(page.locator('html')).toHaveAttribute('data-test-scroll-boundary-events', '0');
      await revealReaderControls(page);
      await page.getByRole('button', { name: '阅读设置', exact: true }).click();
      await changeReaderFlow(page, '分页');
      await page.getByRole('button', { name: '关闭面板', exact: true }).click();
      const paginated = await visibleReadiumFrame(page);
      await expect.poll(() => paginated.contentFrame().locator('html').evaluate((root) => root.style.getPropertyValue('--USER__view'))).toBe('readium-paged-on');
    }
    await input.detach();
  });

  test('keeps center controls and single-page taps responsive', async ({ page }) => {
    const writes = await installReaderRoutes(page);
    await page.setViewportSize({ width: 390, height: 844 });
    await page.goto('/reader/epub-resource');
    const frame = await visibleReadiumFrame(page);
    const bounds = await frame.boundingBox();
    if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
    const centerX = bounds.x + bounds.width / 2;
    const centerY = bounds.y + bounds.height / 2;
    await page.touchscreen.tap(centerX, centerY);
    await expect(page.getByRole('button', { name: '外观', exact: true })).toBeVisible();
    await page.touchscreen.tap(centerX, centerY);
    await expect(page.getByRole('button', { name: '外观', exact: true })).toBeHidden();
    await expect.poll(() => writes.length).toBeGreaterThan(0);
    const initial = (await emittedReadiumLocator(writes)).locations.progression ?? 0;
    await page.touchscreen.tap(bounds.x + bounds.width - 20, centerY);
    await expect.poll(async () => (await emittedReadiumLocator(writes)).locations.progression ?? 0).toBeGreaterThan(initial);
    await page.touchscreen.tap(bounds.x + 20, centerY);
    await expect.poll(async () => (await emittedReadiumLocator(writes)).locations.progression ?? 0).toBe(initial);
  });
});

test('Readium centers a constrained paginated surface instead of pinning it to the start edge', async ({ page }) => {
  await page.setViewportSize({ width: 1920, height: 937 });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);

  const geometry = await page.locator('[aria-label="Readium E2E 阅读内容"]').evaluate((container) => {
    const parent = container.parentElement;
    if (!parent) throw new Error('READIUM_CONTAINER_PARENT_MISSING');
    const containerRect = container.getBoundingClientRect();
    const parentRect = parent.getBoundingClientRect();
    return {
      containerLeft: containerRect.left,
      containerWidth: containerRect.width,
      parentLeft: parentRect.left,
      parentWidth: parentRect.width
    };
  });

  expect(geometry.containerWidth).toBe(1350);
  expect(geometry.containerLeft).toBeCloseTo(
    geometry.parentLeft + (geometry.parentWidth - geometry.containerWidth) / 2,
    0
  );

  const frame = await visibleReadiumFrame(page);
  const frameGeometry = await frame.evaluate((element) => {
    const frameRect = element.getBoundingClientRect();
    const containerRect = element.parentElement?.getBoundingClientRect();
    return {
      width: frameRect.width,
      height: frameRect.height,
      containerWidth: containerRect?.width ?? 0,
      containerHeight: containerRect?.height ?? 0
    };
  });
  expect(frameGeometry.width).toBeCloseTo(1350, 1);
  expect(frameGeometry.height).toBeCloseTo(843.3125, 1);
  expect(frameGeometry.containerWidth).toBeCloseTo(1350, 1);
  expect(frameGeometry.containerHeight).toBeCloseTo(843.3125, 1);
  const publicationGeometry = await frame.contentFrame().locator('body').evaluate((body) => {
    const style = getComputedStyle(body);
    return {
      paddingInlineStart: Number.parseFloat(style.paddingInlineStart),
      paddingInlineEnd: Number.parseFloat(style.paddingInlineEnd),
      paddingTop: Number.parseFloat(style.paddingTop),
      paddingBottom: Number.parseFloat(style.paddingBottom)
    };
  });
  expect(publicationGeometry.paddingInlineStart).toBe(24);
  expect(publicationGeometry.paddingInlineEnd).toBe(24);
  expect(publicationGeometry.paddingTop).toBe(0);
  expect(publicationGeometry.paddingBottom).toBe(0);

  await page.locator('[data-reader-shell="v3"] > div.relative').dispatchEvent('click', {
    clientX: 960,
    clientY: 420
  });
  await page.getByRole('button', { name: '外观' }).click();
  await page.getByRole('button', { name: '页边距与行宽' }).click();
  await page.getByRole('slider', { name: '页宽' }).fill('600');

  await expect.poll(async () => page.locator('[aria-label="Readium E2E 阅读内容"]').evaluate((container) => {
    const parent = container.parentElement;
    if (!parent) throw new Error('READIUM_CONTAINER_PARENT_MISSING');
    const containerRect = container.getBoundingClientRect();
    const parentRect = parent.getBoundingClientRect();
    return {
      centered: Math.abs(containerRect.left - (parentRect.left + (parentRect.width - containerRect.width) / 2)) <= 1,
      width: containerRect.width
    };
  })).toEqual({ centered: true, width: 600 });
});

test('an opaque Readium Locator restores the requested paragraph without a percent fallback', async ({ page }) => {
  const target = readiumLocator('#target', '跨端恢复目标正文。', 0.8, 'chapter1.xhtml', 1);
  await installReaderRoutes(page, {
    ...progressSnapshot(target, 40, 'ios-e2e', 11),
  });

  await page.goto('/reader/epub-resource');
  let frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#target')).toBeVisible();
  await expect(page.getByText('阅读器加载失败')).toHaveCount(0);

  await frame.contentFrame().locator('body').press('PageDown');
  frame = await visibleReadiumFrame(page);
  await expect(page.getByText('阅读器加载失败')).toHaveCount(0);
});

test('Readium restore uses the opaque Locator and does not emit a corrective write', async ({ page }) => {
  const target = readiumLocator('#chapter-two', '第二章', 0, 'chapter2.xhtml', 2);
  const writes = await installReaderRoutes(page, progressSnapshot(target, 70, 'android-e2e', 7));
  await page.goto('/reader/epub-resource'); const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#chapter-two')).toBeVisible();
  expect(writes).toHaveLength(0);
  await expect(page.getByText('阅读器加载失败')).toHaveCount(0);
});

test('an in-session remote update stays non-modal and jumps only after explicit user action', async ({ page }) => {
  const writes: unknown[] = [];
  let currentSnapshot: Record<string, unknown> | null = null;
  const epub = await createEpub();
  await page.route('**/api/**', (route) => fulfillApi(route, currentSnapshot, 0, writes, epub));
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await expect.poll(() => writes.length, { timeout: 10_000 }).toBeGreaterThan(0);

  currentSnapshot = progressSnapshot(readiumLocator('#chapter-two', '第二章', 0, 'chapter2.xhtml', 2), 70, 'ios-e2e', 7);
  await page.evaluate(() => window.dispatchEvent(new Event('online')));
  await expect(page.getByText(/其他设备已阅读至/)).toBeVisible();
  const writesBeforeJump = writes.length;
  await page.getByRole('button', { name: '跳转' }).click();
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#chapter-two')).toBeVisible();
  await expect(page.getByText(/其他设备已阅读至/)).toHaveCount(0);
  await page.waitForTimeout(700);
  expect(writes).toHaveLength(writesBeforeJump);
});

test('whole-publication percentage is display-only and never an automatic restore target', async ({ page }) => {
  const writes = await installReaderRoutes(page, null, 88); await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page); await expect(frame.contentFrame().locator('#chapter-title')).toBeVisible();
  await expect.poll(() => writes.length, { timeout: 10_000 }).toBeGreaterThan(0);
  const locator = await emittedReadiumLocator(writes);
  expect(locator.href).toBe('chapter1.xhtml');
  expect(locator.locations.progression).not.toBe(0.88);
});

test('reader keeps scrolling and paging across logout and login on this device', async ({ page }) => {
  await installReaderRoutes(page);
  let signedIn = true;
  await page.route('**/api/auth/**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path === '/api/auth/setup/status') return route.fulfill({ json: { ok: true, data: { initialized: true } } });
    if (path === '/api/auth/me' && !signedIn) return route.fulfill({ status: 401, json: { ok: false } });
    if (path === '/api/auth/logout' || path === '/api/auth/login') {
      signedIn = path === '/api/auth/login';
      return route.fulfill({
        headers: { 'Set-Cookie': signedIn ? 'shuku_session=renewed; Path=/' : 'shuku_session=; Max-Age=0; Path=/' },
        json: { ok: true }
      });
    }
    return route.fallback();
  });

  const book = '/reader/epub-resource';
  await page.goto(book);
  for (const [choice, view] of [['滚动', 'readium-scroll-on'], ['分页', 'readium-paged-on']] as const) {
    await visibleReadiumFrame(page);
    await revealReaderControls(page);
    await page.getByRole('button', { name: '阅读设置', exact: true }).click();
    await page.getByRole('button', { name: '阅读方式与页面', exact: true }).click();
    const option = page.getByRole('group', { name: '阅读方式' }).getByRole('button', { name: choice, exact: true });
    await option.click();
    await expect(option).toHaveAttribute('aria-pressed', 'true');
    await page.goto('/settings');
    await page.getByRole('button', { name: '退出登录' }).click();
    await expect(page.getByLabel('账号', { exact: true })).toBeVisible();
    expect(signedIn).toBe(false);
    await page.getByLabel('账号', { exact: true }).fill('e2e@example.com');
    await page.getByLabel('密码').fill('test-password');
    await page.getByRole('button', { name: '登录', exact: true }).click();
    await page.waitForURL('**/library');
    expect(signedIn).toBe(true);
    await page.goto(book);
    const frame = await visibleReadiumFrame(page);
    await expect.poll(() => frame.contentFrame().locator('html').evaluate(
      (root) => root.style.getPropertyValue('--USER__view')
    )).toBe(view);
  }
  // Leave the reader while the test API still handles the pagehide progress flush.
  await page.goto('/settings');
  await expect(page.getByRole('button', { name: '退出登录' })).toBeVisible();
});

async function increaseTypographyValue(page: Page, name: string) {
  await page.getByRole('button', { name, exact: true }).click();
  const sheet = page.getByRole('dialog', { name, exact: true });
  await sheet.getByRole('slider', { name, exact: true }).press('ArrowRight');
  await sheet.getByRole('button', { name: '关闭', exact: true }).click();
}

async function expectAlignedTypography(page: Page) {
  const typography = page.getByRole('dialog', { name: '文字外观', exact: true });
  const choices = typography.getByRole('button', { name: /^(行距|字重|字间距)$/ });
  await expect(choices).toHaveCount(3);
  for (const group of await choices.all()) {
    const bounds = await group.evaluate((node) => {
      const { left, right } = node.getBoundingClientRect();
      return left >= 0 && right <= window.innerWidth && node.scrollWidth <= node.clientWidth;
    });
    expect(bounds).toBe(true);
  }
  return typography;
}

test('reader settings and appearance group quick controls and stack their details', async ({ page }, testInfo) => {
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  const capture = (name: string) => page.screenshot({ path: testInfo.outputPath(name + '.png'), scale: 'css', animations: 'disabled' });
  await button('外观').click();
  const brightness = page.getByRole('slider', { name: '阅读亮度' });
  await brightness.fill('68');
  await expect(brightness).toHaveValue('68');
  await button('暖色').click();
  await increaseTypographyValue(page, '字号');
  await expect(button('字号')).toHaveAccessibleDescription('19 px');
  await capture('reader-appearance');
  await button('字号').click();
  await expect(page.getByRole('group', { name: '字号' }).getByRole('button', { pressed: true })).toHaveCount(0);
  const sizes = page.getByRole('dialog', { name: '字号', exact: true });
  await expect(sizes.getByRole('slider', { name: '字号' })).toHaveValue('19');
  await sizes.screenshot({ path: testInfo.outputPath('custom-size.png'), scale: 'css', animations: 'disabled' });
  await sizes.getByRole('button', { name: /大\s*22 px/ }).click();
  await button('文字外观').click();
  const typography = await expectAlignedTypography(page);
  await typography.getByRole('button', { name: '行距', exact: true }).click();
  await expect(page.getByRole('slider', { name: '行距' })).toHaveAttribute('step', '0.05');
  await page.keyboard.press('Escape');
  await expect(typography.getByRole('button', { name: '行距', exact: true })).toBeFocused();
  await capture('reader-typography');
  await page.keyboard.press('Escape');
  await expect(button('文字外观')).toBeFocused();
  await expect(button('字号')).toHaveAccessibleDescription('22 px');
  await button('阅读设置').click();
  await expect(button('阅读方式与页面')).toHaveCount(1);
  await button('状态栏信息').click();
  await expect(page.getByRole('checkbox', { name: '时钟' })).toBeEnabled();
  await button('返回阅读设置').click();
  await expect(page.getByRole('checkbox', { name: '保持屏幕唤醒' })).toBeVisible();
  await capture('reader-settings');
  const settings = page.locator('[data-reader-settings]');
  const target = button('阅读方式与页面');
  await target.scrollIntoViewIfNeeded();
  const scrollTop = await settings.evaluate((node) => node.scrollTop);
  await target.click();
  const layout = page.getByRole('dialog', { name: '阅读方式与页面', exact: true });
  await expect(layout.getByRole('group', { name: '阅读方式' })).toBeVisible();
  await capture('reader-layout');
  await layout.getByRole('button', { name: '关闭', exact: true }).click();
  await expect(target).toBeFocused();
  await expect(settings).toHaveJSProperty('scrollTop', scrollTop);
  await button('外观').click();
  await button('高级设置').click();
  const advanced = page.getByRole('dialog', { name: '高级设置' });
  await increaseTypographyValue(page, '段首缩进');
  await expect(advanced.getByText('2.1 em', { exact: true })).toBeVisible();
  await expect(advanced.getByText('2.1', { exact: true })).toHaveCount(0);
});

test('narrow reader settings keep option labels and buttons inside the panel', async ({ page }, testInfo) => {
  await page.setViewportSize({ width: 320, height: 568 });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '外观', exact: true }).click();
  await page.getByRole('button', { name: '文字外观', exact: true }).click();
  const typography = await expectAlignedTypography(page);
  await typography.screenshot({ path: testInfo.outputPath('small.png'), scale: 'css', animations: 'disabled' });
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: '阅读设置' }).click();
  await page.getByRole('button', { name: '状态栏信息', exact: true }).click();
  const trigger = page.getByRole('button', { name: '阅读进度', exact: true });
  await trigger.click();
  const progress = page.getByRole('group', { name: '阅读进度' });
  await expect(progress.getByRole('button', { name: '当前位置' })).toBeVisible();
  await expect.poll(() => progress.evaluate(group => {
    const bounds = group.getBoundingClientRect();
    return [...group.querySelectorAll('button span')].filter(label => {
      const rect = label.getBoundingClientRect();
      return label.scrollWidth > label.clientWidth || rect.left < bounds.left || rect.right > bounds.right;
    }).map(label => label.textContent);
  })).toEqual([]);
  await progress.getByRole('button', { name: '当前位置' }).click();
  await expect(trigger).toBeFocused();
  await expect(trigger).toHaveAccessibleDescription('当前位置');
});

test('Readium settings expose scrolling, auto spread and publisher styles with truthful context states', async ({ page }) => {
  await page.addInitScript(() => {
    const parse = DOMParser.prototype.parseFromString;
    let packages = 0;
    DOMParser.prototype.parseFromString = function (source, type) {
      if (typeof source === 'string' && source.includes('<rootfile ')) {
        document.documentElement.dataset.testPackageReads = String(++packages);
      }
      return parse.call(this, source, type);
    };
  });
  const writes = await installReaderRoutes(page, null, 0, undefined, null);
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await expect.poll(() => writes.length).toBeGreaterThan(0);
  const initialWrites = writes.length;

  await revealReaderControls(page);
  await page.getByRole('button', { name: '阅读设置' }).click();

  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await button('阅读方式与页面').click();
  const flow = page.getByRole('group', { name: '阅读方式' });
  await expect(flow.getByRole('button', { name: '分页' })).toHaveAttribute('aria-pressed', 'true');
  await flow.getByRole('button', { name: '滚动' }).click();
  await expect(flow.getByRole('button', { name: '滚动' })).toHaveAttribute('aria-pressed', 'true');

  const spread = page.getByRole('group', { name: '页面' });
  await expect(spread.getByRole('button', { name: '自动' })).toBeDisabled();
  await expect(spread.getByRole('button', { name: '单页' })).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByText('滚动模式下暂不可用')).toBeVisible();
  await flow.getByRole('button', { name: '分页' }).click();
  await expect(spread.getByRole('button', { name: '自动' })).toBeEnabled();
  await spread.getByRole('button', { name: '双页' }).click();
  await expect(spread.getByRole('button', { name: '双页' })).toHaveAttribute('aria-pressed', 'true');

  const animation = page.getByRole('group', { name: '翻页动画' });
  await expect(animation.getByRole('button', { name: '平移' })).toBeEnabled();
  await animation.getByRole('button', { name: '翻页动画 关闭', exact: true }).click();
  await expect(animation.getByRole('button', { name: '翻页动画 关闭', exact: true })).toHaveAttribute('aria-pressed', 'true');

  await button('返回阅读设置').click();
  await button('操作设置').click();
  const swipe = page.getByRole('checkbox', { name: /滑动翻页/ });
  await expect(swipe).toBeChecked();
  await expect(swipe).toBeDisabled();
  await button('返回阅读设置').click();

  await button('阅读方式与页面').click();
  const readingProgression = page.getByRole('group', { name: '阅读方向' });
  await expect(readingProgression.getByRole('button', { name: '左至右', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await readingProgression.getByRole('button', { name: '右至左', exact: true }).click();
  await expect(readingProgression.getByRole('button', { name: '右至左', exact: true })).toHaveAttribute('aria-pressed', 'true');
  const writingMode = page.getByRole('group', { name: '排版方向' });
  await expect(writingMode.getByRole('button', { name: '横排' })).toHaveAttribute('aria-pressed', 'true');
  await writingMode.getByRole('button', { name: '竖排' }).click();
  await expect(writingMode.getByRole('button', { name: '竖排' })).toHaveAttribute('aria-pressed', 'true');
  await expect(flow.getByRole('button', { name: '分页' })).toBeDisabled();
  await expect(spread.getByRole('button', { name: '单页' })).toBeDisabled();
  const verticalModeHints = page.getByText('竖排模式使用滚动阅读');
  await expect(verticalModeHints).toHaveCount(2);
  await expect(verticalModeHints.first()).toBeVisible();
  const verticalFrame = await visibleReadiumFrame(page);
  await expect.poll(() => verticalFrame.contentFrame().locator('html').evaluate(
    (root) => getComputedStyle(root).writingMode
  )).toContain('vertical');
  await readingProgression.getByRole('button', { name: '左至右', exact: true }).click();
  await expect(readingProgression.getByRole('button', { name: '左至右', exact: true })).toHaveAttribute('aria-pressed', 'true');
  const verticalLtrFrame = await visibleReadiumFrame(page);
  await expect.poll(() => verticalLtrFrame.contentFrame().locator('html').evaluate(
    (root) => getComputedStyle(root).writingMode
  )).toContain('vertical');
  await writingMode.getByRole('button', { name: '横排' }).click();
  await expect(writingMode.getByRole('button', { name: '横排' })).toHaveAttribute('aria-pressed', 'true');
  await expect(flow.getByRole('button', { name: '分页' })).toBeEnabled();
  await expect(spread.getByRole('button', { name: '双页' })).toBeEnabled();
  await button('返回阅读设置').click();
  await button('外观').click();
  await button('高级设置').click();
  const publisher = page.getByRole('checkbox', { name: /出版方样式/ });
  await expect(publisher).toBeEnabled();
  await expect(publisher).not.toBeChecked();
  await page.getByText('出版方样式', { exact: true }).click();
  await expect(publisher).toBeChecked();
  await expect(page.getByText('保留出版方行高', { exact: true })).toHaveCount(0);
  await expect(page.getByText('允许出版方颜色', { exact: true })).toHaveCount(0);
  await expect(page.getByText('允许出版方字体', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('dialog', { name: '高级设置' })).toBeVisible();
  const publisherLabel = page.getByText('出版方样式', { exact: true });
  await publisherLabel.scrollIntoViewIfNeeded();
  await expect(publisherLabel).toBeInViewport();
  const horizontal = await visibleReadiumFrame(page);
  await expect(horizontal.contentFrame().locator('html')).toHaveCSS('writing-mode', 'horizontal-tb');
  expect(await page.locator('html').getAttribute('data-test-package-reads')).toBe('1');
  expect(writes).toHaveLength(initialWrites);
  await page.screenshot({ path: 'test-results/reader-settings-publisher-master.png' });
});

test('reader day and night palettes remember the last selection for each appearance', async ({ page }, testInfo) => {
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '外观' }).click();
  const shell = page.locator('[data-reader-shell="v3"]');
  for (const [label, canvas, text, surface] of [
    ['夜间', 'rgb(15, 23, 42)', 'rgb(226, 232, 240)', 'rgb(30, 41, 59)'],
    ['纯黑', 'rgb(0, 0, 0)', 'rgb(248, 250, 252)', 'rgb(10, 10, 10)']
  ] as const) {
    await page.getByRole('button', { name: label }).click();
    await expect(shell).toHaveCSS('color-scheme', 'dark');
    await expect(shell).toHaveCSS('background-color', canvas);
    await expect(shell.locator('[data-reader-top-bar]')).toHaveCSS('background-color', surface);
    await expect(shell.locator('[data-reader-top-bar]')).toHaveCSS('color', text);
    await expect(shell.locator('[data-reader-panel-surface]')).toHaveCSS('color', text);
    await expect(frame.contentFrame().locator('body')).toHaveCSS('background-color', canvas);
    await expect(frame.contentFrame().locator('body')).toHaveCSS('color', text);
    const theme = await shell.getAttribute('data-reader-theme');
    await page.screenshot({ path: testInfo.outputPath(`reader-${theme}.png`), animations: 'disabled' });
  }
  await page.reload();
  await visibleReadiumFrame(page);
  await expect(shell).toHaveAttribute('data-reader-theme', 'black');
  await revealReaderControls(page);
  await page.getByRole('button', { name: '外观' }).click();
  await page.getByText('跟随系统明暗', { exact: true }).click();
  await page.emulateMedia({ colorScheme: 'dark' });
  await expect(shell).toHaveAttribute('data-reader-theme', 'black');
  await page.emulateMedia({ colorScheme: 'light' });
  await expect(shell).toHaveAttribute('data-reader-theme', 'day');
  await expect(shell).toHaveCSS('color-scheme', 'light');
  await expect(shell.locator('[data-reader-top-bar]')).toHaveCSS('color', 'rgb(28, 25, 23)');
  const day = await visibleReadiumFrame(page);
  await expect(day.contentFrame().locator('body')).toHaveCSS('background-color', 'rgb(247, 247, 244)');
  await page.screenshot({ path: testInfo.outputPath('reader-day.png'), animations: 'disabled' });
});

test('Readium applies reader themes inside the publication without persisting a reflow as progress', async ({ page }) => {
  const writes = await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  await expect.poll(() => writes.length, { timeout: 10_000 }).toBeGreaterThan(0);
  await page.waitForTimeout(300);
  const writesBeforeTheme = writes.length;

  await revealReaderControls(page);
  await page.getByRole('button', { name: '外观' }).click();
  await page.getByRole('button', { name: '纯黑' }).click();

  await expect(page.locator('[data-reader-shell="v3"]')).toHaveAttribute('data-reader-theme', 'black');
  await expect.poll(async () => frame.contentFrame().locator('body').evaluate((body) => ({
    background: getComputedStyle(body).backgroundColor,
    color: getComputedStyle(body).color
  }))).toEqual({ background: 'rgb(0, 0, 0)', color: 'rgb(248, 250, 252)' });
  await page.waitForTimeout(500);
  expect(writes).toHaveLength(writesBeforeTheme);
});

test('Readium iframe keyboard input reaches first and last publication positions', async ({ page }) => {
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  let frame = await visibleReadiumFrame(page);

  await frame.contentFrame().locator('body').evaluate((body) => {
    body.dispatchEvent(new KeyboardEvent('keydown', { key: 'End', bubbles: true }));
    body.dispatchEvent(new KeyboardEvent('keyup', { key: 'End', bubbles: true }));
  });
  frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#chapter-two')).toBeVisible();

  await frame.contentFrame().locator('body').evaluate((body) => {
    body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Home', bubbles: true }));
    body.dispatchEvent(new KeyboardEvent('keyup', { key: 'Home', bubbles: true }));
  });
  frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().locator('#chapter-title')).toBeVisible();
});

test('Reader deletes a failed original transfer and retries it from zero', async ({ page }) => {
  const originalRequests: string[] = [];
  const epub = await createEpub();
  await page.route('**/api/**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path === '/api/assets/epub-asset') {
      originalRequests.push(path);
      return route.fulfill({ status: 403, contentType: 'text/plain', body: 'private-response-body' });
    }
    return fulfillApi(route, null, 0, [], epub);
  });
  await page.goto('/reader/epub-resource');
  await expect(page.getByText('原文件下载响应无效')).toBeVisible();
  await expect(page.getByText('private-response-body')).toHaveCount(0);
  await page.reload();
  await expect(page.getByText('原文件下载响应无效')).toBeVisible();
  expect(originalRequests).toHaveLength(2);
});

test('HTTP original download commits bounded chunks before EOF and resumes the same version after closing', async ({ page, context, baseURL }) => {
  const epub = await createEpub(undefined, 'zh-CN', true, 4 * 1024 * 1024);
  const firstBytes = 2 * 1024 * 1024;
  let transfers = 0;
  const server = createServer((request, response) => {
    response.setHeader('Access-Control-Allow-Origin', new URL(baseURL ?? 'http://127.0.0.1:3100').origin);
    response.setHeader('Access-Control-Allow-Credentials', 'true');
    response.setHeader('Access-Control-Allow-Headers', 'X-Asset-Version');
    if (request.method === 'OPTIONS') { response.writeHead(204); response.end(); return; }
    transfers += 1;
    response.writeHead(200, {
      'Content-Type': 'application/epub+zip', 'Content-Length': String(epub.byteLength),
      'X-Asset-Version': `${epub.byteLength}:1234`
    });
    response.write(epub.subarray(0, firstBytes));
    // Intentionally leave EOF pending until the page closes; this is a real streaming response.
  });
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address();
  if (!address || typeof address === 'string') throw new Error('STREAM_SERVER_ADDRESS_INVALID');
  try {
    await page.route('**/api/**', async (route) => {
      if (new URL(route.request().url()).pathname === '/api/assets/epub-asset') {
        return route.continue({ url: `http://127.0.0.1:${address.port}/original` });
      }
      return fulfillApi(route, null, 0, [], epub);
    });
    await page.goto('/reader/epub-resource');
    // Wait for the application to create its schema; opening a missing DB would mutate the fixture.
    await expect.poll(() => transfers).toBe(1);
    await expect.poll(() => page.evaluate(async () => {
      const db = await new Promise<IDBDatabase>((resolve, reject) => {
        const operation = indexedDB.open('shuku-reader-originals-v1');
        operation.onsuccess = () => resolve(operation.result);
        operation.onerror = () => reject(operation.error);
      });
      try {
        return await new Promise<number>((resolve, reject) => {
          if (!db.objectStoreNames.contains('chunks')) { resolve(0); return; }
          const operation = db.transaction('chunks').objectStore('chunks').getAll();
          operation.onerror = () => reject(operation.error);
          operation.onsuccess = () => {
            let total = 0;
            for (const value of operation.result) {
              if (!(value.bytes instanceof ArrayBuffer) || value.bytes.byteLength > 1024 * 1024) {
                reject(new Error('CHUNK_NOT_BOUNDED')); return;
              }
              total += value.bytes.byteLength;
            }
            resolve(total);
          };
        });
      } finally { db.close(); }
    })).toBe(firstBytes);
    await expect(page.locator('[data-reader-shell="v3"] iframe')).toHaveCount(0);
    expect(transfers).toBe(1);
    await page.close();
    const reopened = await context.newPage();
    let restarted = 0;
    await reopened.route('**/api/**', async (route) => {
      if (new URL(route.request().url()).pathname === '/api/assets/epub-asset') {
        restarted += 1;
        expect(route.request().headers().range).toBe('bytes=' + firstBytes + '-');
        expect(route.request().headers()['x-asset-version']).toBe(epub.byteLength + ':1234');
        return route.fulfill({ status: 206, contentType: 'application/epub+zip', headers: {
          'Content-Length': String(epub.byteLength - firstBytes),
          'X-Asset-Version': epub.byteLength + ':1234',
          'Content-Range': 'bytes ' + firstBytes + '-' + (epub.byteLength - 1) + '/' + epub.byteLength
        }, body: Buffer.from(epub.subarray(firstBytes)) });
      }
      return fulfillApi(route, null, 0, [], epub);
    });
    await reopened.goto('/reader/epub-resource');
    let frame = await visibleReadiumFrame(reopened);
    await expect(frame.contentFrame().getByText('第一章 Readium 验收')).toBeVisible();
    expect(restarted).toBe(1);
    await reopened.reload();
    frame = await visibleReadiumFrame(reopened);
    await expect(frame.contentFrame().getByText('第一章 Readium 验收')).toBeVisible();
    expect(restarted).toBe(1);
  } finally {
    server.closeAllConnections();
    await new Promise<void>((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
  }
});

test('HTTP original storage initialization recovers with the reader retry button', async ({ page }) => {
  await page.addInitScript(() => {
    Reflect.set(globalThis, 'failOriginalDatabase', true);
    const open = indexedDB.open.bind(indexedDB);
    Object.defineProperty(indexedDB, 'open', { value: (name: string, version?: number) => {
      if (name === 'shuku-reader-originals-v1' && Reflect.get(globalThis, 'failOriginalDatabase')) {
        throw new DOMException('Temporarily unavailable', 'InvalidStateError');
      }
      return version === undefined ? open(name) : open(name, version);
    } });
  });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await expect(page.locator('[data-reader-error-code]')).toHaveAttribute('data-reader-error-code', 'ORIGINAL_CACHE_IO');
  await page.evaluate(() => Reflect.set(globalThis, 'failOriginalDatabase', false));
  await page.getByRole('button', { name: '重试', exact: true }).click();
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().getByText('第一章 Readium 验收')).toBeVisible();
});

test('Readium speech starts at the visible block, follows chapters and ignores late callbacks', async ({ page }) => {
  await installReaderRoutes(page, null, 0, [
    { href: 'chapter1.xhtml', title: '第一章', body: chapterOne.replace(/<p id="filler-[\s\S]*/, '</body></html>') },
    { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo }
  ]);
  await installSpeechEngine(page);
  await page.goto('/reader/epub-resource?listen=untrusted');
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  const toolbar = page.locator('[data-reader-top-bar]');
  await expect(toolbar.getByRole('button')).toHaveCount(4);
  expect(await toolbar.getByRole('button').evaluateAll(nodes => nodes.map(node => node.getAttribute('aria-label'))))
    .toEqual(['关闭阅读器', '搜索本书', '自动阅读', '开始朗读']);
  const body = page.locator('body');
  const next = () => page.evaluate(() => window.dispatchEvent(new Event('finish-sentence')));
  await expect(body).not.toHaveAttribute('data-spoken');
  await page.getByRole('button', { name: '开始朗读' }).click();
  await expect(body).toHaveAttribute('data-spoken', '第一章 Readium 验收');
  await next();
  await expect(body).toHaveAttribute('data-spoken', '天地玄黄，宇宙洪荒。');
  await next();
  await expect(body).toHaveAttribute('data-spoken', '第二章');
  await expect((await visibleReadiumFrame(page)).contentFrame().getByText('第二章正文。')).toBeVisible();
  await page.getByRole('button', { name: '结束朗读' }).click();
  await next();
  await expect(body).toHaveAttribute('data-spoken', 'cancelled');
  await expect(page.getByRole('button', { name: '开始朗读' })).toBeVisible();
});

test('Readium speech retains the selected speed and continues in the mini player', async ({ page }) => {
  await installReaderRoutes(page);
  await installSpeechEngine(page);
  await page.goto('/reader/epub-resource?chapterKey=chapter-1');
  const frame = await visibleReadiumFrame(page);
  await expect(frame.contentFrame().getByText('第二章正文。')).toBeVisible();
  await revealReaderControls(page);
  await page.getByRole('button', { name: '阅读设置', exact: true }).click();
  await page.getByRole('button', { name: '听书', exact: true }).click();
  await page.getByRole('button', { name: '语速增加' }).click();
  const listening = page.getByRole('dialog', { name: '听书', exact: true });
  await expect(listening.getByText('1.1×', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: '音色', exact: true }).click();
  await expect(page.getByRole('dialog', { name: '音色' }).getByRole('button', { name: '默认音色' })).toBeVisible();
  await expect(page.getByRole('button', { name: '返回听书' })).toBeVisible();
  await page.getByRole('dialog', { name: '音色' }).getByRole('button', { name: '默认音色' }).click();
  await expect(listening.getByRole('button', { name: '音色', exact: true })).toBeFocused();
  await listening.getByRole('button', { name: '返回阅读设置' }).click();
  await expect(page.getByRole('button', { name: '听书', exact: true })).toHaveAccessibleDescription('1.1×');
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  await page.getByRole('button', { name: '开始朗读' }).click();
  const body = page.locator('body');
  await expect(body).toHaveAttribute('data-spoken', '第二章');
  await expect(body).toHaveAttribute('data-rate', /^1\.1/);
  await page.getByRole('button', { name: '关闭阅读器' }).click();
  await page.getByRole('button', { name: '暂停朗读' }).click();
  await expect(body).toHaveAttribute('data-spoken', 'cancelled');
  await page.getByRole('button', { name: '继续朗读' }).click();
  await expect(body).toHaveAttribute('data-spoken', '第二章');
  const next = () => page.evaluate(() => window.dispatchEvent(new Event('finish-sentence')));
  await next(); // end event queued by cancel, from the retired utterance
  await expect(body).toHaveAttribute('data-spoken', '第二章');
  await next();
  await expect(body).toHaveAttribute('data-spoken', '第二章正文。');
  await next();
  await expect(page.getByRole('button', { name: '结束朗读' })).toHaveCount(0);
});

test('Readium speech starts on a later page and releases the engine on account change', async ({ page }) => {
  const writes = await installReaderRoutes(page);
  await installSpeechEngine(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  const bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  const progress = page.locator('input[aria-label="阅读进度"]:visible');
  const before = Number(await progress.inputValue());
  await page.mouse.click(bounds.x + bounds.width - 20, bounds.y + bounds.height / 2);
  await expect.poll(async () => Number(await progress.inputValue())).toBeGreaterThan(before);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '开始朗读' }).click();
  await expect(page.locator('body')).toHaveAttribute('data-spoken', /定位夹具正文/);
  await expect.poll(async () => writes.length ? (await emittedReadiumLocator(writes)).text?.highlight : null)
    .toMatch(/定位夹具正文/);
  const spoken = await emittedReadiumLocator(writes);
  expect(spoken.locations.progression).toBeGreaterThan(0);
  await page.evaluate(() => window.dispatchEvent(new Event('shuku:private-data-clearing')));
  await expect(page.locator('body')).toHaveAttribute('data-spoken', 'cancelled');
});

test('Readium speech reports an image-only page without silently skipping ahead', async ({ page }) => {
  await installReaderRoutes(page, null, 0, [
    { href: 'cover.xhtml', title: 'Cover', body: '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Cover</title></head><body><div></div></body></html>' },
    { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo }
  ]);
  await installSpeechEngine(page);
  await page.goto('/reader/epub-resource');
  await revealReaderControls(page);
  await page.getByRole('button', { name: '开始朗读' }).click();
  await expect(page.getByText('无法从当前页面起听，请翻到有正文的页面再试')).toBeVisible();
  await expect(page.locator('body')).not.toHaveAttribute('data-spoken');
});

test('Readium speech starts on request after opening book details and never replays on refresh', async ({ page }) => {
  await installSpeechEngine(page);
  await installReaderRoutes(page);
  const { book, resource } = readerBootstrap(null).data;
  await page.route('**/api/books/book-epub', (route) => route.fulfill({ json: { ok: true, data: { book: {
    ...book, sourceNodeId: 'book-node', resources: [{
      ...resource, sourceNodeId: 'source-epub', importStatus: 'READY', readable: true, hidden: false, sizeBytes: 1024, assets: []
    }]
  } } } }));
  await page.goto('/books/book-epub');
  const read = page.getByRole('button', { name: /开始阅读|继续阅读/ }).first();
  await expect(read).toBeVisible();
  await read.click();
  await visibleReadiumFrame(page);
  await expect(page.locator('body')).not.toHaveAttribute('data-spoken');
  await revealReaderControls(page);
  await page.getByRole('button', { name: '开始朗读', exact: true }).click();
  await expect(page.locator('body')).toHaveAttribute('data-spoken', '第一章 Readium 验收');
  await page.reload();
  await visibleReadiumFrame(page);
  await expect(page.locator('body')).not.toHaveAttribute('data-spoken');
});

test('fixed EPUB keeps its authored pages and ignores reflow-only settings', async ({ page }) => {
  await setReaderLayout(page, { design: {
    ruby: false, customMargins: true, marginTop: 48, wordSpacing: 0.25
  } });
  const body = chapterTwo.replace('<head>', '<head><meta name="viewport" content="width=600,height=800"/>')
    .replace('</p>', '<ruby>中<rt>zhong</rt></ruby></p>');
  const epub = await createEpub([{ href: 'chapter2.xhtml', title: '第二章', body }], 'zh-CN', true, 0, true, undefined, true);
  await page.route('**/api/**', (route) => fulfillApi(route, null, 0, [], epub));
  await page.goto('/reader/epub-resource');
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  await expect(frame.locator('#chapter-two')).toBeVisible();
  await expect(frame.locator('rt')).not.toHaveCSS('display', 'none');
  await expect(frame.locator('body')).not.toHaveCSS('padding-top', '48px');
  // The first fixed page can occupy just the right half of a spread.
  const viewport = page.viewportSize()!;
  const bounds = (await (await visibleReadiumFrame(page)).boundingBox())!;
  const left = Math.max(viewport.width / 3, bounds.x);
  const right = Math.min(viewport.width * 2 / 3, bounds.x + bounds.width);
  await page.mouse.click((left + right) / 2, viewport.height / 2);
  await expect(page.getByRole('button', { name: '外观', exact: true })).toBeVisible();
  await page.getByRole('button', { name: '外观', exact: true }).click();
  for (const name of ['字号', '字体', '文字外观', '高级设置', '段首缩进', '段间距']) {
    await expect(page.getByRole('button', { name, exact: true })).toHaveCount(0);
  }
  await expect(page.getByText('显示注音', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('group', { name: '页边距' }).getByText('自定义', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '单词间距增加' })).toHaveCount(0);
});

test('typography changes render on the same page without moving the bookmark', async ({ page }, testInfo) => {
  const body = chapterOne.replace('<p id="opening">', '<p id="leading" style="text-indent:2em">　　有空格的段落。</p><p id="opening" style="text-indent:0">')
    .replace('</body>', '<p id="mix">Hello Readium 书页</p><ruby>中<rt>zhong</rt></ruby><blockquote><p id="quoted">引文</p></blockquote></body>');
  const writes = await installReaderRoutes(page, null, 0, [{ href: 'chapter.xhtml', title: '第一章', body }]);
  await page.goto('/reader/epub-resource');
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  await expect.poll(() => writes.length).toBeGreaterThan(0);
  const initial = writes.length;
  const opening = frame.locator('#opening');
  await expect(frame.locator('#leading')).toHaveCSS('text-indent', '0px');
  await expect(frame.locator('#leading')).toHaveText('有空格的段落。');
  await expect(frame.locator('#quoted')).not.toHaveAttribute('data-shuku-smart-paragraph');
  await expect.poll(() => opening.evaluate((p) => parseFloat(getComputedStyle(p).textIndent))).toBeGreaterThan(0);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '阅读设置', exact: true }).click();
  await page.getByRole('button', { name: '操作设置', exact: true }).click();
  await page.getByRole('button', { name: '自定义操作', exact: true }).click();
  await page.getByRole('button', { name: '键盘', exact: true }).click();
  const keyboard = page.getByRole('checkbox', { name: '使用默认翻页键' });
  await expect(keyboard).toBeChecked();
  await keyboard.locator('xpath=ancestor::label').click();
  await expect(keyboard).not.toBeChecked();
  await page.getByRole('button', { name: '返回操作设置' }).click();
  await page.getByRole('button', { name: '返回阅读设置' }).click();
  await page.getByRole('button', { name: '外观', exact: true }).click();
  await page.getByRole('button', { name: '高级设置', exact: true }).click();
  await page.getByRole('group', { name: '文本对齐' }).getByRole('button', { name: '居中' }).click();
  await expect(opening).toHaveCSS('text-align', 'center');
  await page.getByText('显示注音', { exact: true }).click();
  await expect(frame.locator('rt')).toHaveCSS('display', 'none');
  await expect(page.getByRole('button', { name: /调整前|调整后|撤销调整/ })).toHaveCount(0);
  await page.getByRole('group', { name: '文本对齐' }).getByRole('button', { name: '右对齐' }).click();
  await page.getByRole('button', { name: '单词间距增加' }).click();
  await page.getByRole('button', { name: '返回外观' }).click();
  await page.getByRole('button', { name: '页边距与行宽' }).click();
  await page.getByRole('group', { name: '页边距' }).getByRole('button', { name: '自定义' }).click();
  await page.getByRole('button', { name: '右边距增加' }).click();
  await expect(frame.locator('rt')).toHaveCSS('display', 'none');
  await expect(opening).toHaveCSS('text-align', 'right');
  await expect(frame.locator('body')).toHaveCSS('padding-right', '18px');
  await expect.poll(() => opening.evaluate((p) => parseFloat(getComputedStyle(p).wordSpacing))).toBeGreaterThan(0);
  const advanced = page.getByRole('dialog', { name: '页边距与行宽' });
  await expect(advanced.getByRole('heading', { name: '页边距与行宽' })).toBeInViewport({ ratio: 1 });
  await expect(advanced.locator('header').getByRole('button', { name: '关闭', exact: true })).toBeInViewport({ ratio: 1 });
  await page.screenshot({ path: testInfo.outputPath('type-settings.png'), animations: 'disabled' });
  await advanced.getByRole('button', { name: '返回外观' }).click();
  await expect(page.locator('#reader-panel-title')).toBeInViewport({ ratio: 1 });
  await expect(page.getByRole('button', { name: '关闭面板' })).toBeInViewport({ ratio: 1 });
  expect(writes).toHaveLength(initial);
  await page.reload();
  const reopened = (await visibleReadiumFrame(page)).contentFrame();
  await expect(reopened.locator('#opening')).toHaveCSS('text-align', 'right');
  await expect(reopened.locator('rt')).toHaveCSS('display', 'none');
});

test('touch reader expands before scrolling and keeps full-screen paper in standalone mode', async ({ context, baseURL }, testInfo) => {
  test.skip(testInfo.project.name !== 'mobile-chrome');
  await withStandaloneReader(context, baseURL, (app, page) =>
    verifyStandaloneReader(app, page, testInfo));
});

test('standalone reader shows the annotation actions and opens the passage', async ({ context, baseURL }, testInfo) => {
  test.skip(testInfo.project.name !== 'mobile-chrome');
  await withStandaloneReader(context, baseURL, async (_, page) => {
    const { frame, notes } = await openAnnotatedReader(page);
    const toolbar = await selectReaderPassage(page, '#opening');
    await toolbar.getByText('划线', { exact: true }).tap();
    await expect.poll(() => notes.length).toBe(1);
    const mark = page.getByRole('dialog', { name: '已划线' });
    await expect(mark.locator('.reader-action-row > button')).toHaveText(['写笔记', '完成']);
    await expect(mark.locator('.reader-action-row > button > svg')).toHaveCount(2);
    await mark.getByRole('button', { name: '完成' }).tap();
    await frame.locator('#opening').tap({ position: { x: 72, y: 15 } });
    const editor = page.getByRole('dialog', { name: '编辑标注' });
    await expect(editor.locator('.reader-action-row > button')).toHaveText(['删除', '查看原文', '保存']);
    await page.screenshot({ path: testInfo.outputPath('pwa-editor.png'), animations: 'disabled' });
    await editor.getByRole('button', { name: '查看原文' }).tap();
    await expect(editor).toHaveCount(0);
    await expectReaderTarget(frame, '#opening');
    expect(notes).toHaveLength(1);
  });
});

async function verifyStandaloneReader(context: BrowserContext, page: Page, testInfo: TestInfo) {
  const input = await context.newCDPSession(page);
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '搜索本书' }).tap();
  const search = page.getByRole('dialog', { name: '搜索本书' });
  await expect(search.getByRole('textbox')).toBeFocused();
  await search.getByRole('button', { name: '关闭面板' }).tap();
  await expect(page.getByRole('button', { name: '搜索本书' })).toBeFocused();
  await page.getByRole('button', { name: '外观', exact: true }).click();
  const panel = page.locator('[data-reader-panel-surface]');
  const footer = page.locator('[data-reader-console-nav]:visible');
  const box = async (target: typeof panel) => (await target.boundingBox())!;
  const swipe = async (target: typeof panel, delta: number) => {
    const bounds = await box(target);
    const x = bounds.x + bounds.width / 2;
    const y = bounds.y + bounds.height * (delta < 0 ? 0.7 : 0.5);
    await input.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] });
    for (let step = 1; step <= 6; step++) {
      await input.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x, y: y + delta * step / 6 }] });
    }
    await input.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
  };
  await expect(panel).toBeVisible();
  await panel.evaluate((el) => Promise.all(el.closest('[data-reader-controller]')!.getAnimations().map(a => a.finished)));
  const top = (await box(panel)).y;
  const bottom = (await box(footer)).y;
  await swipe(panel, -140);
  await expect.poll(async () => (await box(panel)).y).toBeLessThan(40);
  expect(Math.abs((await box(footer)).y - bottom)).toBeLessThan(2);
  await expect(page.getByRole('button', { name: '新建主题', exact: true })).toBeInViewport({ ratio: 1 });
  await page.screenshot({ path: testInfo.outputPath('pwa-appearance.png'), scale: 'css', animations: 'disabled' });
  const choices = page.getByRole('button', { name: '纸张与背景', exact: true });
  await choices.click();
  await page.screenshot({ path: testInfo.outputPath('paper-choices.png'), scale: 'css', animations: 'disabled' });
  await page.getByRole('button', { name: '晚霞', exact: true }).click();
  const layer = page.locator('[data-reader-shell] > [data-reader-paper]');
  await expect(layer).toHaveAttribute('data-reader-paper', 'dusk');
  expect(await box(layer)).toEqual(await box(page.locator('[data-reader-shell]')));
  await choices.click();
  const picker = page.waitForEvent('filechooser');
  await page.getByRole('button', { name: '从相册选择' }).click();
  await (await picker).setFiles({ name: 'paper.png', mimeType: 'image/png', buffer: await page.screenshot() });
  await expect(layer).toHaveAttribute('data-reader-paper', 'image');
  await expect(layer).toHaveCSS('opacity', '0.24');
  await page.getByRole('button', { name: '阅读设置', exact: true }).tap();
  await page.screenshot({ path: testInfo.outputPath('pwa-settings.png'), scale: 'css', animations: 'disabled' });
  await page.getByRole('button', { name: '外观', exact: true }).tap();
  // The shorter settings list only needs to scroll on a compact screen.
  const originalViewport = await page.evaluate(() => ({ width: innerWidth, height: innerHeight }));
  await page.setViewportSize({ width: 360, height: 540 });
  const trigger = page.getByRole('button', { name: '高级设置', exact: true });
  await trigger.tap();
  const advanced = page.getByRole('dialog', { name: '高级设置', exact: true });
  const list = advanced.locator('[data-pwa-scroll]');
  await expect.poll(() => list.evaluate((node) => node.scrollHeight - node.clientHeight)).toBeGreaterThan(0);
  // Chromium consumes a tap during momentum scrolling to stop the scroll.
  const settled = list.evaluate((node) => new Promise<void>((resolve) => {
    node.addEventListener('scrollend', () => resolve(), { once: true });
  }));
  await swipe(list, -180);
  await settled;
  await expect.poll(() => list.evaluate((node) => node.scrollTop)).toBeGreaterThan(0);
  await advanced.getByRole('button', { name: '返回外观' }).tap();
  await expect(advanced).toHaveCount(0);
  await expect(trigger).toBeFocused();
  await page.setViewportSize(originalViewport);
  await expect.poll(async () => Math.abs((await box(footer)).y - bottom)).toBeLessThan(2);
  await page.getByRole('button', { name: '目录', exact: true }).click();
  await expect(page.locator('[data-reader-panel="toc"]')).toBeVisible();
  await expect.poll(async () => (await box(panel)).y).toBeLessThan(40);
  await swipe(page.locator('[data-reader-handle]'), 140);
  await expect.poll(async () => Math.abs((await box(panel)).y - top)).toBeLessThan(2);
  await page.reload();
  await visibleReadiumFrame(page);
  await expect(layer).toHaveAttribute('data-reader-paper', 'image');
  await input.detach();
}

test('local fonts, custom theme copies and night illustration filters survive reopening', async ({ page }, testInfo) => {
  await installReaderRoutes(page, null, 0, [{ href: 'one.xhtml', title: '插图', body: chapterOne.replace(
    '<p id="opening">', '<img id="art" src="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=" /><a href="#opening">链接</a><p id="opening">'
  ) }]);
  await page.goto('/reader/epub-resource');
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  await revealReaderControls(page);
  await page.getByRole('button', { name: '外观', exact: true }).click();
  await expect(page.getByRole('button', { name: '中英文字体' })).toHaveCount(0);
  await page.getByRole('button', { name: '字体', exact: true }).click();
  const bodyFont = page.getByRole('button', { name: '正文字体', exact: true });
  const latinFont = page.getByRole('button', { name: '英文字体', exact: true });
  async function pickFont(trigger: typeof bodyFont, name: string) {
    await trigger.click();
    await page.getByRole('option', { name, exact: true }).click();
  }
  await pickFont(bodyFont, '宋体');
  await expect(bodyFont).toHaveText('宋体');
  await expect(latinFont).toHaveText('跟随正文');
  await expect(page.getByRole('button', { name: '导入本地字体' })).toHaveCount(0);
  const fileChooser = page.waitForEvent('filechooser');
  await pickFont(bodyFont, '导入本地字体');
  await (await fileChooser).setFiles(resolve('public/fonts/reader/kaiti.woff2'));
  await expect(frame.locator('#opening')).toHaveCSS('font-family', /Shuku Local Chinese/);
  await expect(bodyFont).toHaveText('kaiti');
  await pickFont(bodyFont, '楷体');
  await expect(frame.locator('#opening')).not.toHaveCSS('font-family', /Shuku Local Chinese/);
  await pickFont(bodyFont, 'kaiti');
  await expect(frame.locator('#opening')).toHaveCSS('font-family', /Shuku Local Chinese/);
  await pickFont(latinFont, '衬线体');
  await page.getByRole('dialog', { name: '字体' }).getByRole('button', { name: '返回外观' }).click();
  await expect(frame.locator('#opening')).toHaveCSS('font-family', /Shuku Local Latin/);
  await page.getByRole('button', { name: '夜间', exact: true }).click();
  await page.getByRole('button', { name: '夜间插图', exact: true }).click();
  await page.getByRole('button', { name: '压暗', exact: true }).click();
  await expect(frame.locator('#art')).not.toHaveCSS('filter', 'none');
  await expect(frame.locator('#opening')).toHaveCSS('filter', 'none');
  await page.getByRole('button', { name: '夜间插图', exact: true }).click();
  await page.getByRole('button', { name: '反色', exact: true }).click();
  await expect(frame.locator('#art')).toHaveCSS('filter', /invert/);
  await page.getByRole('button', { name: '夜间插图', exact: true }).click();
  await page.getByRole('button', { name: '原色', exact: true }).click();
  await expect(frame.locator('#art')).toHaveCSS('filter', 'none');
  await expect(page.getByRole('button', { name: '自定义主题' })).toHaveCount(0);
  await page.getByRole('button', { name: '夜间', exact: true }).click({ button: 'right' });
  await expect(page.getByRole('button', { name: '复制主题' })).toBeVisible();
  await expect(page.getByRole('button', { name: '删除主题' })).toHaveCount(0);
  await page.getByRole('button', { name: '取消', exact: true }).click();
  const paper = page.getByRole('button', { name: '纸张与背景', exact: true });
  const backdrop = page.locator('[data-reader-shell] > [data-reader-paper]');
  await paper.click();
  await page.getByRole('button', { name: '方格', exact: true }).click();
  await expect(backdrop).toHaveCSS('background-image', /linear-gradient/);
  await expect(frame.locator('html')).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
  await expect(frame.locator('body')).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
  await paper.click();
  await page.getByRole('button', { name: '跟随主题', exact: true }).click();
  await expect(backdrop).toHaveCSS('background-image', 'none');
  await page.getByRole('button', { name: '新建主题' }).click();
  await page.getByLabel('主题名称', { exact: true }).fill('星夜');
  async function chooseColor(label: string, x: number, y: number) {
    const button = page.getByRole('button', { name: label, exact: true });
    await button.click();
    await page.getByRole('slider', { name: '色相' }).click({ position: { x, y } });
    const color = await button.locator('span').evaluate((node) => getComputedStyle(node).backgroundColor);
    await button.click();
    return color;
  }
  const background = await chooseColor('背景', 130, 70);
  const linkColor = await chooseColor('链接', 50, 130);
  const panelColor = await chooseColor('面板', 115, 98);
  await page.getByRole('dialog', { name: '新建主题' }).getByRole('button', { name: '纸张与背景' }).click();
  await page.getByRole('button', { name: '纸纹', exact: true }).click();
  await page.getByRole('button', { name: '保存', exact: true }).click();
  await expect(page.locator('[data-reader-shell]')).toHaveCSS('background-color', background);
  await expect(page.locator('html')).toHaveCSS('background-color', background);
  await expect(backdrop).toHaveCSS('background-image', /radial-gradient/);
  await expect(frame.locator('a')).toHaveCSS('color', linkColor);
  const panel = page.locator(await page.evaluate(() => matchMedia('(min-width: 900px)').matches)
    ? '[data-reader-panel-surface]' : '[data-reader-console-surface]');
  await expect(panel).toHaveCSS('background-color', panelColor);
  await expect(page.locator('[data-reader-top-bar]')).toHaveCSS('background-color', panelColor);
  await expect(page.getByRole('button', { name: '星夜', exact: true })).toHaveText('星');
  await page.getByRole('button', { name: '星夜', exact: true }).click({ delay: 650 });
  await page.getByRole('button', { name: '复制主题' }).click();
  await page.getByLabel('主题名称', { exact: true }).fill('夜读');
  await page.getByRole('button', { name: '保存', exact: true }).click();
  await expect(page.getByRole('button', { name: '夜读', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await page.screenshot({ path: testInfo.outputPath('library.png'), animations: 'disabled' });
  await page.reload();
  const reopened = (await visibleReadiumFrame(page)).contentFrame();
  await expect(page.locator('[data-reader-shell]')).toHaveCSS('background-color', background);
  await expect(page.locator('html')).toHaveCSS('background-color', background);
  await expect(backdrop).toHaveCSS('background-image', /radial-gradient/);
  await expect(reopened.locator('#opening')).toHaveCSS('font-family', /Shuku Local Chinese/);
});

async function openContents(page: Page) {
  await revealReaderControls(page);
  await page.getByRole('button', { name: '目录', exact: true }).click();
  const panel = page.locator('[data-reader-panel="toc"]');
  await expect(panel).toBeVisible();
  return panel;
}

// Chromium's IntersectionObserver can return 0 for visible multicolumn
// fragments. Use the frame's actual painted rects and viewport (no scrolling).
async function expectReaderTarget(frame: import('@playwright/test').FrameLocator, selector: string, visible = true) {
  await expect.poll(() => frame.locator(selector).evaluate((node) => [...node.getClientRects()].some((rect) =>
    rect.width > 0 && rect.height > 0 && rect.left < innerWidth && rect.right > 0 &&
    rect.top < innerHeight && rect.bottom > 0 && getComputedStyle(node).visibility === 'visible'
  ))).toBe(visible);
}

async function openReferenceBook(page: Page, saved = readiumLocator('#a', '第一百二十章 初见')) {
  const lines = Array.from({ length: 70 }, (_value, i) => '<p>通往雨夜的路 ' + i + '。很长很长。</p>').join('');
  const one = chapterOne.replace('<body>', '<body xmlns:epub="http://www.idpf.org/2007/ops">')
    .replace('<h1 id="chapter-title">第一章 Readium 验收</h1>', '<h1 id="a">第一百二十章 初见</h1><p><a epub:type="noteref" id="ref" href="chapter2.xhtml#note">注一</a></p>')
    .replace('</body>', lines + '<h2 id="middle">第四百章 途中</h2>' + lines + '<h2 id="b">第八百章 雨夜</h2>' + lines + '</body>');
  const two = chapterTwo.replace('</body>', '<aside role="doc-footnote" id="note"><p>这里是长脚注，<a href="chapter1.xhtml#b">相关章节</a>。</p>' + lines + '</aside></body>');
  const semantic = ['page-list', 'landmarks', 'loi', 'lot', 'loa', 'lov'].map((role) =>
    '<nav epub:type="' + role + '"><ol><li><a href="chapter1.xhtml#b">' + (role === 'page-list' ? '399' : role) + '</a></li></ol></nav>').join('');
  const epub = await createEpub([
    { href: 'chapter1.xhtml', title: '前卷', body: one }, { href: 'chapter2.xhtml', title: '后卷', body: two }
  ], 'zh-CN', true, 0, true, '<nav epub:type="toc"><ol><li><span>人物篇</span><ol>' +
    '<li><a href="chapter1.xhtml#a">第一百二十章 初见</a></li><li><a href="chapter1.xhtml#middle">第四百章 途中</a></li><li><a href="chapter1.xhtml#b">第八百章 雨夜</a></li></ol></li>' +
    '<li><a href="chapter2.xhtml">注释</a></li></ol></nav>' + semantic);
  const writes: unknown[] = [];
  await page.context().route('**/api/**', (route) => fulfillApi(route, progressSnapshot(saved, 12, 'android-e2e', 3), 12, writes, epub));
  await page.goto('/reader/epub-resource');
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  return { writes, frame };
}

test('long chapter lists center once, virtualize, follow the keyboard and find written chapter numbers', async ({ page }, testInfo) => {
  const count = 2048;
  const headings = Array.from({ length: count }, (_, index) => {
    const number = index + 1;
    return { id: 'section-' + number, title: '第' + number + '章 山间来信' };
  });
  const body = '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>山间来信</title></head><body>'
    + headings.map(({ id, title }) => '<h2 id="' + id + '">' + title + '</h2><p>清晨过溪，树梢上还有几滴昨夜的雨。</p>').join('')
    + '</body></html>';
  const nav = '<nav epub:type="toc"><ol><li><span>正文</span><ol>'
    + headings.map(({ id, title }) => '<li><a href="long.xhtml#' + id + '">' + title + '</a></li>').join('')
    + '</ol></li></ol></nav>';
  const epub = await createEpub([{ href: 'long.xhtml', title: '山间来信', body }], 'zh-CN', true, 0, true, nav);
  const writes: unknown[] = [];
  const saved = readiumLocator('#section-800', '第800章 山间来信', 0.39, 'long.xhtml', 120);
  await page.route('**/api/**', (route) => fulfillApi(route, progressSnapshot(saved, 39, 'ios', 1), 39, writes, epub));
  await page.goto('/reader/epub-resource');
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  await expectReaderTarget(frame, '#section-800');
  const panel = await openContents(page);
  const list = panel.locator('[data-reader-contents-list]');
  const current = list.locator('[aria-current="location"]');
  await expect(current).toContainText('第800章');
  await expect.poll(() => current.evaluate((element) => {
    const viewport = element.closest('[data-reader-contents-list]')!.getBoundingClientRect();
    const row = element.getBoundingClientRect();
    return Math.abs(row.top + row.height / 2 - viewport.top - viewport.height / 2);
  })).toBeLessThan(28);
  expect(await list.getByRole('listitem').count()).toBeLessThan(40);
  await expect(current.locator('svg').first()).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('long-chapters.png'), animations: 'disabled', scale: 'css' });
  await current.focus();
  await page.keyboard.press('End');
  await expect(list.getByRole('button', { name: /第2048章/ })).toBeFocused();
  await page.keyboard.press('ArrowUp');
  await expect(list.getByRole('button', { name: /第2047章/ })).toBeFocused();
  await page.keyboard.press('Home');
  await expect(list.getByRole('button', { name: '正文', exact: true })).toBeFocused();
  await list.getByRole('button', { name: '折叠 正文', exact: true }).click();
  await expect(list.getByRole('listitem')).toHaveCount(1);
  await expect(list.getByRole('button', { name: '展开 正文', exact: true })).toHaveAttribute('aria-expanded', 'false');
  await panel.getByRole('button', { name: '当前章' }).click();
  await expect(current).toBeInViewport();
  await panel.getByLabel('搜索章节名或章号').fill('第一百二十章');
  await expect(list.getByRole('listitem')).toHaveCount(1);
  await expect(panel.getByRole('button', { name: /临时查阅|快速翻阅/ })).toHaveCount(0);
  await panel.getByLabel('搜索章节名或章号').press('Enter');
  await expectReaderTarget(frame, '#section-120');
  await expect(page.getByRole('button', { name: '返回原位置' })).toBeVisible();
  await expect.poll(() => writes.length).toBeGreaterThan(0);
});

test('rapid chapter jumps offer a single timed return and save the final location', async ({ page }, testInfo) => {
  const { writes, frame } = await openReferenceBook(page);
  await expectReaderTarget(frame, '#a');
  const panel = await openContents(page);
  await panel.getByRole('button', { name: '折叠全部' }).click();
  await expect(panel.getByRole('button', { name: /第八百章 雨夜/ })).toHaveCount(0);
  await panel.getByRole('button', { name: '当前章' }).click();
  await expect(panel.getByRole('button', { name: /第一百二十章 初见/ })).toBeVisible();
  await panel.getByRole('button', { name: /第四百章 途中/ }).click();
  await expectReaderTarget(frame, '#middle');
  await expect.poll(async () => writes.length ? (await emittedReadiumLocator(writes)).locations.progression ?? 0 : 0).toBeGreaterThan(0);
  await expect(page.getByRole('button', { name: '返回原位置' })).toHaveCount(0);
  await openContents(page);
  await panel.getByLabel('搜索章节名或章号').fill('八百');
  await panel.getByRole('button', { name: /第八百章 雨夜/ }).click();
  await expectReaderTarget(frame, '#b');
  const quickReturn = page.getByRole('button', { name: '返回原位置' });
  await expect(quickReturn.locator('svg')).toBeVisible();
  await expect(quickReturn.locator('..').getByRole('button')).toHaveCount(1);
  await expect(page.getByRole('button', { name: '从这里继续读' })).toHaveCount(0);
  await expect(page.locator('[data-reader-controller="bottom-console"]')).toHaveCSS('opacity', '0');
  await page.screenshot({ path: testInfo.outputPath('quick-return.png'), animations: 'disabled' });
  await expect(page.getByRole('button', { name: '查阅下一页' })).toHaveCount(0);
  await page.getByRole('button', { name: '返回原位置' }).click();
  await expectReaderTarget(frame, '#a');
  await expect(page.getByRole('button', { name: '从这里继续读' })).toHaveCount(0);
  await expect.poll(async () => (await emittedReadiumLocator(writes)).serialize()).toEqual(readiumLocator('#a', '第一百二十章 初见'));
  await openContents(page);
  await panel.getByRole('button', { name: /第四百章 途中/ }).click();
  await expectReaderTarget(frame, '#middle');
  await expect(page.getByRole('button', { name: '返回原位置' })).toHaveCount(0);
  await openContents(page);
  await panel.getByRole('button', { name: /第八百章 雨夜/ }).click();
  await expectReaderTarget(frame, '#b');
  await expect(quickReturn).toBeVisible();
  await expect(quickReturn).toHaveCount(0, { timeout: 3200 });
  await expect.poll(async () => (await emittedReadiumLocator(writes)).locations.progression ?? 0).toBeGreaterThan(0.5);
  await openContents(page);
  await expect(panel.getByRole('button', { name: /第八百章/ })).toHaveAttribute('aria-current', 'location');
  await page.getByRole('button', { name: '关闭面板' }).click();
  await expect(page.getByRole('button', { name: /跳转后退|跳转前进/ })).toHaveCount(0);
  await expectReaderTarget(frame, '#b');
});

test('EPUB navigation keeps authored pages and omits landmarks and manual position jumps', async ({ page }) => {
  const { frame } = await openReferenceBook(page);
  const panel = await openContents(page);
  const menu = panel.getByLabel('导航类型');
  await menu.click();
  await expect(page.getByRole('option')).toHaveText(['章节', '纸书页码', '插图', '表格', '音频', '视频']);
  await page.getByRole('option', { name: '纸书页码' }).click();
  await panel.getByRole('button', { name: '399' }).click();
  await expectReaderTarget(frame, '#b');
  await page.getByRole('button', { name: '返回原位置' }).click();
  await expectReaderTarget(frame, '#a');
});

test('semantic footnotes open in place, scroll and follow links without writing progress', async ({ page }, testInfo) => {
  const { frame, writes } = await openReferenceBook(page);
  await frame.locator('#ref').click();
  const note = page.getByRole('dialog', { name: '脚注', exact: true });
  await expect(note.getByText(/这里是长脚注/)).toBeVisible();
  await note.getByRole('button', { name: '展开脚注' }).click();
  const scroll = note.locator('[data-pwa-scroll]');
  expect(await scroll.evaluate((node) => { node.scrollTop = 100; return node.scrollTop; })).toBeGreaterThan(0);
  await page.screenshot({ path: testInfo.outputPath('footnote.png'), animations: 'disabled' });
  await note.getByRole('button', { name: '关闭脚注' }).click();
  await expectReaderTarget(frame, '#a');
  await frame.locator('#ref').click();
  await note.getByText('相关章节').click();
  await expectReaderTarget(frame, '#b');
  await page.getByRole('button', { name: '返回原位置' }).click();
  await expectReaderTarget(frame, '#a');
  await frame.locator('#ref').click();
  await note.getByRole('button', { name: '查看脚注原文' }).click();
  await expectReaderTarget(frame, '#note');
  await page.reload();
  await visibleReadiumFrame(page);
  await expectReaderTarget(frame, '#a');
  expect(writes).toHaveLength(0);
});

for (const href of ['missing.xhtml', 'chapter1.xhtml']) {
  test('a stale saved locator preserves context until manual relocation is explicitly confirmed in ' + href, async ({ page }) => {
    const { writes } = await openReferenceBook(page, readiumLocator('#lost', '原来的段落', 0.1, href));
    await expect(page.getByText(/原来的段落/)).toBeVisible();
    await page.getByRole('button', { name: '手动定位' }).click();
    await page.getByText('第八百章 雨夜', { exact: true }).click();
    await expect(page.getByRole('button', { name: '从这里继续读' })).toBeVisible();
    expect(writes).toHaveLength(0);
    await page.getByRole('button', { name: '从这里继续读' }).click();
    await expect.poll(() => writes.length).toBe(1);
  });
}

test('volumes expand on demand, prepare offline and keep the current book readable on a failed switch', async ({ page }, testInfo) => {
  const first = await createEpub();
  const second = await createEpub([
    { href: 'chapter1.xhtml', title: '回家', body: chapterOne.replace('第一章 Readium 验收', '风雪归人') },
    { href: 'chapter2.xhtml', title: '后记', body: chapterTwo.replace('第二章正文。', '归家的后记。') }
  ]);
  const broken = new TextEncoder().encode('invalid ZIP');
  const samples = [first, second, broken];
  const chapters = [readiumLocator('#target', '跨端恢复目标正文。', 0.8), readiumLocator('#chapter-two', '第二章', 0, 'chapter2.xhtml', 2), null];
  const entries = samples.map((_, index) => ({
    ...readerBootstrap(null).data.resource, title: ['上卷', '中卷', '下卷'][index]!, id: 'volume-' + index,
    resourceIndex: index + 1, sortOrder: index, progress: [40, 70, 0][index]!
  }));
  const transfers: number[] = [];
  const writes: unknown[] = [];
  const previews: number[] = [];
  let disconnected = false;
  await page.route('**/api/**', async (route) => {
    if (disconnected) return route.abort('internetdisconnected');
    const path = new URL(route.request().url()).pathname;
    const index = Number(/volume-(\d)/.exec(path)?.[1]);
    const entry = entries[index];
    const epub = samples[index];
    if (!entry || !epub) return fulfillApi(route, null, 0, writes, first);
    const target = chapters[index];
    const snapshot = target && progressSnapshot(target, entry.progress, 'ios-e2e', 1);
    const assetId = entry.id + '-asset';
    const url = '/api/assets/' + assetId;
    const asset = { id: assetId, resourceId: entry.id, title: 'Original', sourceNodeId: 'source-' + assetId, role: 'PRIMARY',
      mimeType: 'application/epub+zip', sourceFormat: 'EPUB', sizeBytes: epub.length, size: epub.length + ' B', mtimeMs: 1234,
      sortOrder: 0, url, downloadUrl: url + '?download=true' };
    if (path.endsWith('/bootstrap')) return route.fulfill({ json: { ok: true, data: { ...readerBootstrap(snapshot ?? null).data,
      resource: entry, resourceUrl: '/api/reader/v5/resources/' + entry.id + '/publication', assets: [asset], availableResources: entries } } });
    if (path === '/api/resources/' + entry.id) return route.fulfill({ json: { ok: true, data: { resource: { ...entry,
      importStatus: 'READY', sourceNodeId: 'source-' + entry.id, sizeBytes: epub.length, readable: true, assets: [asset] } } } });
    if (path.endsWith('/reading-units')) {
      previews.push(index);
      return route.fulfill({ json: { ok: true, data: { bookId: entry.bookId, resourceId: entry.id,
        page: { page: 1, total: 1, pageSize: 50, totalPages: 1 },
        units: [{ unitType: 'chapter', id: 'chapter-0', title: '回家', navigationKey: 'chapter-0', href: 'chapter1.xhtml', level: 0, sortOrder: 0 }] } } });
    }
    if (path === url) {
      transfers.push(index);
      return route.fulfill({ status: 200, headers: { 'Content-Length': String(epub.length), 'X-Asset-Version': epub.length + ':1234' },
        contentType: 'application/epub+zip', body: Buffer.from(epub) });
    }
    return fulfillApi(route, snapshot ?? null, entry.progress, writes, epub);
  });
  await page.goto('/reader/volume-0');
  const firstFrame = (await visibleReadiumFrame(page)).contentFrame();
  await expectReaderTarget(firstFrame, '#target');
  const panel = await openContents(page);
  await panel.getByRole('button', { name: '卷册', exact: true }).click();
  expect(previews).toEqual([]);
  await expect(panel.getByText('当前卷 · 40%')).toBeVisible();
  await expect(panel.getByText('整部作品 36.7%')).toBeVisible();
  await panel.getByLabel('《中卷》的章节').click();
  await expect(panel.getByText('回家')).toBeVisible();
  expect(previews).toEqual([1]);
  expect(transfers).toEqual([0]);
  await panel.getByRole('button', { name: '下载《中卷》供离线阅读' }).click();
  await expect(panel.getByText('已离线')).toHaveCount(2);
  await page.screenshot({ path: testInfo.outputPath('volumes.png'), animations: 'disabled' });
  await panel.getByRole('button', { name: '下一卷' }).click();
  await expect(page).toHaveURL(/\/reader\/volume-1$/);
  await expect(firstFrame.getByText('归家的后记。')).toBeVisible();
  expect(transfers).toEqual([0, 1]);
  await openContents(page);
  await panel.getByRole('button', { name: '卷册', exact: true }).click();
  await panel.getByRole('button', { name: '下一卷' }).click();
  await expect(page.getByText('这卷暂时打不开，可继续阅读当前卷。')).toBeVisible();
  await expect(page).toHaveURL(/\/reader\/volume-1$/);
  await expect(firstFrame.getByText('归家的后记。')).toBeVisible();
  await page.getByRole('button', { name: '关闭', exact: true }).click();
  await panel.getByRole('button', { name: '上一卷' }).click();
  await expect(page).toHaveURL(/\/reader\/volume-0$/);
  await expectReaderTarget(firstFrame, '#target');
  expect(writes).toHaveLength(0);

  disconnected = true;
  await page.context().setOffline(true);
  await revealReaderControls(page);
  await expect(page.getByRole('img', { name: '当前网络不可用' })).toBeVisible();
  await openContents(page);
  await panel.getByRole('button', { name: '卷册', exact: true }).click();
  await expect(panel.getByText('已离线')).toHaveCount(2);
  await panel.getByLabel('《中卷》的章节').click();
  await expect(panel.getByText('后记', { exact: true })).toBeVisible();
  await panel.getByRole('button', { name: '下一卷' }).click();
  await expect(page).toHaveURL(/\/reader\/volume-1$/);
  await expect(firstFrame.getByText('归家的后记。')).toBeVisible();
  await openContents(page);
  await panel.getByRole('button', { name: '卷册', exact: true }).click();
  await panel.getByRole('button', { name: '上一卷' }).click();
  await expect(page).toHaveURL(/\/reader\/volume-0$/);
  await expectReaderTarget(firstFrame, '#target');
  expect(writes).toHaveLength(0);
  expect(transfers).toEqual([0, 1, 2]);

  // At either edge an explicit page turn opens the adjacent volume. Restore
  // positions are only for manual selection, never for continuous reading.
  await page.keyboard.press('End');
  await expect(firstFrame.locator('#chapter-two')).toBeVisible();
  await page.keyboard.press('PageDown');
  await expect(page).toHaveURL(/\/reader\/volume-1$/);
  await expectReaderTarget(firstFrame, '#chapter-title');
  await expect(page.getByText(/正在打开《|继续阅读下一卷|返回目录/)).toHaveCount(0);
  await page.keyboard.press('PageUp');
  await expect(page).toHaveURL(/\/reader\/volume-0$/);
  await expect(firstFrame.locator('#chapter-two')).toBeVisible();
  expect(transfers).toEqual([0, 1, 2]);

  disconnected = false;
  await page.context().setOffline(false);
  await openContents(page);
  await panel.getByRole('button', { name: '卷册', exact: true }).click();
  await panel.getByLabel('《中卷》的章节').click();
  await panel.getByText('回家').click();
  await expect(page).toHaveURL(/\/reader\/volume-1$/);
  await expect(firstFrame.getByText('风雪归人')).toBeVisible();
  await expect.poll(() => writes.length).toBeGreaterThan(0);
});

test('reconnect outside the reader drains pending bookmark deletions once, without downloading the book', async ({ context, page }) => {
  const epub = await createEpub();
  const updates: unknown[][] = [];
  let remote: unknown[] = [];
  let downloads = 0;
  await context.route('**/api/**', (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    if (path.endsWith('/bookmarks')) {
      if (request.method() === 'PUT') {
        remote = request.postDataJSON().bookmarks;
        updates.push(remote);
      }
      return route.fulfill({ json: { ok: true, data: { bookmarks: remote } } });
    }
    if (path === '/api/assets/epub-asset') downloads++;
    return fulfillApi(route, null, 0, [], epub);
  });
  const shelf = await context.newPage();
  await shelf.goto('/settings');
  await expect.poll(() => shelf.evaluate(() => sessionStorage.getItem('shuku:session:user-id'))).toBe('user-e2e');
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  await expect(page.getByRole('button', { name: '快速添加书签' })).toHaveCount(0);
  await page.getByRole('button', { name: '笔记', exact: true }).click();
  await page.getByRole('button', { name: '添加当前位置书签' }).click();
  await expect.poll(() => remote.length).toBe(1);
  await context.setOffline(true);
  await page.getByRole('button', { name: '移除当前位置书签' }).click();
  await expect(page.getByRole('button', { name: '添加当前位置书签' })).toBeVisible();
  await page.close();
  await shelf.bringToFront();
  await context.setOffline(false);
  await expect.poll(() => remote.length).toBe(0);
  expect(updates.map((entries) => entries.length)).toEqual([1, 0]);
  expect(downloads).toBe(1);
});

// Opt-in production SW acceptance. Localhost deliberately bypasses the service worker.
// Use the production server's port for PLAYWRIGHT_BASE_URL and a mapped test origin.
const pwaOrigin = process.env.READER_PWA_ORIGIN;
if (pwaOrigin) {
  test('production reader service worker offline cold start keeps a deleted bookmark through close, reopen and reconnect', async ({ context, page }) => {
    const publication = await createEpub();
    let server: unknown[] = [];
    let offline = false;
    let transfers = 0;
    const updates: unknown[][] = [];
    await context.route('**/api/**', async (route) => {
      if (offline) return route.abort('internetdisconnected');
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (path.endsWith('/bookmarks')) {
        if (request.method() === 'PUT') {
          server = request.postDataJSON().bookmarks;
          updates.push(server);
        }
        return route.fulfill({ json: { ok: true, data: { bookmarks: server } } });
      }
      if (path === '/api/assets/epub-asset') transfers++;
      return fulfillApi(route, null, 0, [], publication);
    });
    const path = '/reader/epub-resource';
    await page.goto(path);
    await visibleReadiumFrame(page);
    await expect.poll(() => page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
    // First visit can precede service worker activation. No second online visit is required.
    await revealReaderControls(page);
    await expect(page.getByRole('button', { name: '快速添加书签' })).toHaveCount(0);
    await page.getByRole('button', { name: '笔记', exact: true }).click();
    await page.getByRole('button', { name: '添加当前位置书签' }).click();
    await expect.poll(() => server.length).toBe(1);
    await expect(page.getByRole('button', { name: '移除当前位置书签' })).toBeVisible();
    offline = true;
    await context.setOffline(true);
    await page.getByRole('button', { name: '移除当前位置书签' }).click();
    await page.getByRole('button', { name: '撤销', exact: true }).click();
    await page.getByRole('button', { name: '移除当前位置书签' }).click();
    await expect(page.getByRole('button', { name: '添加当前位置书签' })).toBeVisible();
    await page.close();
    const cold = await context.newPage();
    const errors: string[] = [];
    cold.on('pageerror', (error) => errors.push(error.message));
    cold.on('requestfailed', (request) => {
      if (/\/_next\/static\/|\/vendor\//.test(request.url())) errors.push(request.url());
    });
    await cold.goto('/offline', { waitUntil: 'domcontentloaded' });
    await cold.getByRole('link', { name: /Readium E2E/ }).click();
    await expect(cold).toHaveURL(/\/offline\?reader=epub-resource$/);
    const frame = await visibleReadiumFrame(cold);
    await expect(frame.contentFrame().locator('#opening')).toHaveText('天地玄黄，宇宙洪荒。');
    await revealReaderControls(cold);
    await cold.getByRole('button', { name: '笔记', exact: true }).click();
    await expect(cold.getByRole('button', { name: '添加当前位置书签' })).toBeVisible();
    expect(server).toHaveLength(1);
    offline = false;
    await context.setOffline(false);
    await expect.poll(() => server.length).toBe(0);
    expect(updates.map((entries) => entries.length)).toEqual([1, 0]);
    await cold.reload();
    await revealReaderControls(cold);
    await cold.getByRole('button', { name: '笔记', exact: true }).click();
    await expect(cold.getByRole('button', { name: '添加当前位置书签' })).toBeVisible();
    expect(transfers).toBe(1);
    expect(errors).toEqual([]);
  });
}

async function openAnnotatedReader(page: Page, firstChapter = chapterOne) {
  const epub = await createEpub([
    { href: 'chapter1.xhtml', title: '第一章', body: firstChapter.replace('跨端恢复目标正文', '跨端恢复目标正文。山间来信') },
    { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo.replace('第二章正文', '第二章正文。山间来信') }
  ]);
  const writes: unknown[] = [];
  const notes: import('../features/reader/v3/notebook').NoteChange[] = [];
  let bookmarks: import('../features/reader/v3/bookmarks').ReaderBookmark[] = [];
  // Playwright route handlers can fulfill a request even while Chromium is offline.
  const context = page.context();
  let disconnected = false;
  const setOffline = (offline: boolean) => {
    disconnected = offline;
    return context.setOffline(offline);
  };
  await context.route('**/api/**', (route) => {
    if (disconnected) return route.abort('internetdisconnected');
    const request = route.request();
    const url = new URL(request.url());
    if (url.pathname === '/api/reader/v5/annotations') {
      const latest = new Map(notes.map((item) => [item.id, item]));
      return route.fulfill({ json: { ok: true, data: {
        items: Array.from(latest.values()).flatMap(({ id, value }) => !value ? [] : [{
          id, ...value, anchor: undefined, resourceId: 'epub-resource', bookId: 'book-epub', title: 'Readium E2E'
        }])
      } } });
    }
    if (url.pathname.endsWith('/annotations')) {
      if (request.method() === 'PUT') {
        const saved = { ...request.postDataJSON(), revision: notes.length + 1 };
        notes.push(saved);
        return route.fulfill({ json: { ok: true, data: { items: [saved] } } });
      }
      return route.fulfill({ json: { ok: true, data: {
        items: notes.filter((item) => item.revision > Number(url.searchParams.get('after')))
      } } });
    }
    if (url.pathname.endsWith('/bookmarks')) {
      if (request.method() === 'PUT') bookmarks = request.postDataJSON().bookmarks;
      return route.fulfill({ json: { ok: true, data: { bookmarks } } });
    }
    return fulfillApi(route, null, 0, writes, epub);
  });
  await page.goto('/reader/epub-resource');
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  await expectReaderTarget(frame, '#opening');
  return { frame, notes, writes, setOffline, bookmarks: () => bookmarks };
}

test('reader search switches scopes, previews matches and returns without saving a different position', async ({ page }, testInfo) => {
  const { frame, writes } = await openAnnotatedReader(page);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '搜索本书' }).click();
  const input = page.getByPlaceholder('搜索书中内容');
  await input.fill('定位');
  await input.fill('山间来信');
  const results = page.locator('[data-reader-result]');
  await expect(results).toHaveCount(2);
  await page.getByRole('button', { name: '本章', exact: true }).click();
  await expect(results).toHaveCount(1);
  await page.getByRole('button', { name: '全书', exact: true }).click();
  await expect(results).toHaveCount(2);
  const matchCase = page.getByRole('button', { name: '区分大小写' });
  const exactMatch = page.getByRole('button', { name: '精确匹配' });
  await matchCase.click();
  await expect(matchCase).toHaveAttribute('aria-pressed', 'true');
  await expect(exactMatch).toHaveAttribute('aria-pressed', 'false');
  await expect(results).toHaveCount(2);
  await page.screenshot({ path: testInfo.outputPath('search.png'), animations: 'disabled', scale: 'css' });
  await page.keyboard.press('Escape');
  await expect(page.getByRole('button', { name: '搜索本书' })).toBeFocused();
  await page.getByRole('button', { name: '阅读设置' }).click();
  await page.keyboard.press('Control+f');
  const search = page.getByRole('dialog', { name: '搜索本书' });
  await expect(input).toHaveValue('山间来信');
  await page.screenshot({ path: testInfo.outputPath('stacked-search.png'), animations: 'disabled', scale: 'css' });
  await search.getByRole('button', { name: '返回阅读设置' }).click();
  await expect(page.locator('[data-reader-settings]')).toBeVisible();
  await page.keyboard.press('Control+f');
  const before = writes.length;
  await results.first().click();
  await expectReaderTarget(frame, '#target');
  await expect(page.getByRole('button', { name: '下一个结果' })).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('search-preview.png'), animations: 'disabled' });
  await page.getByRole('button', { name: '下一个结果' }).click();
  await expectReaderTarget((await visibleReadiumFrame(page)).contentFrame(), '#second-opening');
  await page.getByRole('button', { name: '返回原位置' }).click();
  await expectReaderTarget((await visibleReadiumFrame(page)).contentFrame(), '#opening');
  await expect(page.getByRole('button', { name: '下一个结果' })).toHaveCount(0);
  expect(writes).toHaveLength(before);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '搜索本书' }).click();
  await page.getByRole('button', { name: '清空搜索' }).click();
  await expect(page.getByRole('button', { name: '山间来信', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '定位', exact: true })).toHaveCount(0);
  await page.screenshot({ path: testInfo.outputPath('search-history.png'), animations: 'disabled', scale: 'css' });
  await page.getByRole('button', { name: '清除记录' }).click();
  await expect(page.getByRole('button', { name: '山间来信', exact: true })).toHaveCount(0);
});

const waveChapter = chapterOne.replace('<p id="opening">天地玄黄，宇宙洪荒。</p>',
  '<p id="opening">第一行的起点。</p><p id="short">短句。</p><p id="middle">又一行文字。</p><p id="end">最后一行的终点。</p>');

async function markPassage(page: Page, style: '波浪线' | '高亮', from: string, through?: string) {
  const toolbar = await selectReaderPassage(page, from, through);
  await toolbar.getByText('划线', { exact: true }).click();
  const mark = page.getByRole('dialog', { name: '已划线' });
  await mark.getByRole('button', { name: style === '波浪线' ? '蓝色' : '黄色' }).click();
  await mark.getByRole('button', { name: style }).click();
  await mark.getByRole('button', { name: '完成' }).click();
}

// Native highlights can share a CSS rule and overlays live in shadow roots.
// Check the actual blue ink against the text, independent of either renderer.
async function expectBlueWaves(page: Page, selectors: string[]) {
  const frame = await visibleReadiumFrame(page);
  await expect.poll(async () => {
    const lines = await frame.contentFrame().locator('body').evaluate((body, ids) => ids.map(id => {
      const range = document.createRange();
      range.selectNodeContents(body.querySelector(id)!);
      const { left, right, top, bottom } = range.getBoundingClientRect();
      return { left, right, top, bottom };
    }), selectors);
    const { data, info } = await sharp(await frame.screenshot({ scale: 'css' })).removeAlpha().raw().toBuffer({ resolveWithObject: true });
    return lines.map(({ left, right, top, bottom }, index) => {
      const ink = new Set<number>();
      for (let y = Math.floor((top + bottom) / 2); y < Math.min(bottom + 9, info.height); y++) {
        for (let x = 0; x < info.width; x++) {
          const i = (y * info.width + x) * 3;
          const r = data[i], g = data[i + 1], b = data[i + 2];
          // The blue mark (#428fe4) has a larger blue-green than green-red
          // difference. ClearType fringes on adjacent dark text do not.
          if (b > 205 && g > 120 && b - r > 75 && b - g > g - r) ink.add(x);
        }
      }
      // Subpixel antialiasing on bare glyphs can also produce a few blue dots.
      if (ink.size < (right - left) / 2) return selectors[index] + ' missing';
      const first = Math.min(...ink), last = Math.max(...ink);
      // A wave may end a few pixels before the edge of the final glyph.
      return Math.abs(first - left) < 6 && Math.abs(last - right) < 6 ? 'ok'
        : selectors[index] + ' ink ' + first + '..' + last + ' vs text ' + left + '..' + right;
    });
  }).toEqual(selectors.map(() => 'ok'));
}

test('viewing a passage preserves every wavy note in the chapter', async ({ page }, testInfo) => {
  const { frame, notes } = await openAnnotatedReader(page, waveChapter);
  const selectors = ['#opening', '#short', '#middle'];
  for (const selector of selectors) await markPassage(page, '波浪线', selector);
  await markPassage(page, '高亮', '#end');
  await expectBlueWaves(page, selectors);
  await expect.poll(() => new Set(notes.map(note => note.id)).size).toBe(4);
  await expect.poll(() => notes.at(-1)?.value?.style).toBe('highlight');
  const before = notes.length;
  const editor = page.getByRole('dialog', { name: '编辑标注' });
  await frame.locator('#short').click({ position: { x: 56, y: 14 } });
  await expect(editor.locator('blockquote')).toHaveText('短句。');
  await editor.getByRole('button', { name: '查看原文' }).click();
  await expect(editor).toBeHidden();
  await expectBlueWaves(page, selectors);
  await page.screenshot({ path: testInfo.outputPath('notes-after-jump.png'), scale: 'css' });
  await page.getByRole('button', { name: '返回原位置' }).click();
  await expectBlueWaves(page, selectors);
  expect(notes).toHaveLength(before);
  await page.reload();
  await expectReaderTarget((await visibleReadiumFrame(page)).contentFrame(), '#short');
  await expectBlueWaves(page, selectors);
});

test('a multi-paragraph wavy note follows the text and ignores blank space', async ({ page }, testInfo) => {
  const excerpt = waveChapter.replace('第一行的起点。', '前文<span id="start">第一行的起点。</span>')
    .replace('最后一行的终点。', '<span id="finish">最后一行的终点。</span>后文');
  const { frame } = await openAnnotatedReader(page, excerpt);
  await markPassage(page, '波浪线', '#start', '#finish');
  const lines = ['#start', '#short', '#middle', '#finish'];
  await expectBlueWaves(page, lines);
  await page.screenshot({ path: testInfo.outputPath('wave-text-bounds.png'), scale: 'css' });
  const editor = page.getByRole('dialog', { name: '编辑标注' });
  const appearance = page.getByRole('button', { name: '外观', exact: true });
  await frame.locator('#short').click();
  await expect(appearance).toBeVisible();
  await expect(editor).toBeHidden();
  await frame.locator('#short').click();
  await expect(appearance).toBeHidden();
  const { width, height } = page.viewportSize()!;
  await page.setViewportSize({ width: width - 60, height });
  await expectBlueWaves(page, lines);
  await frame.locator('#short').click({ position: { x: 56, y: 14 } });
  await expect(editor.locator('blockquote')).toHaveText('第一行的起点。短句。又一行文字。最后一行的终点。');
});

test('quick mark choices persist on the same note and are reused after reopening the reader', async ({ page }) => {
  const { notes } = await openAnnotatedReader(page);
  const mark = page.getByRole('dialog', { name: '已划线' });
  const write = page.getByRole('dialog', { name: '写笔记' });
  const toolbar = await selectReaderPassage(page, '#opening');
  await toolbar.getByText('划线', { exact: true }).click();
  await expect(mark.getByRole('button', { name: '黄色' })).toHaveAttribute('aria-pressed', 'true');
  await expect(mark.getByRole('button', { name: '高亮' })).toHaveAttribute('aria-pressed', 'true');
  await mark.getByRole('button', { name: '蓝色' }).click();
  await mark.getByRole('button', { name: '波浪线' }).click();
  await mark.getByRole('button', { name: '写笔记' }).click();
  await expect(write.getByLabel('批注', { exact: true })).toBeFocused();
  await write.getByLabel('批注', { exact: true }).fill('开篇批注');
  await write.getByText('保存', { exact: true }).click();
  await expect.poll(() => notes.at(-1)?.value).toMatchObject({
    quote: '天地玄黄，宇宙洪荒。', body: '开篇批注', color: 'blue', style: 'wavy'
  });
  expect(new Set(notes.map((item) => item.id)).size).toBe(1);
  await page.reload();
  await expectReaderTarget((await visibleReadiumFrame(page)).contentFrame(), '#opening');
  await (await selectReaderPassage(page, '#filler-0')).getByText('笔记', { exact: true }).click();
  await expect(write.getByRole('button', { name: '蓝色' })).toHaveAttribute('aria-pressed', 'true');
  await expect(write.getByRole('button', { name: '波浪线' })).toHaveAttribute('aria-pressed', 'true');
  await write.getByRole('button', { name: '粉色' }).click();
  await write.getByRole('button', { name: '关闭' }).click();
  await page.getByRole('dialog', { name: '放弃' }).getByRole('button', { name: '放弃' }).click();
  await (await selectReaderPassage(page, '#filler-0')).getByText('划线', { exact: true }).click();
  await expect(mark.getByRole('button', { name: '蓝色' })).toHaveAttribute('aria-pressed', 'true');
  await expect(mark.getByRole('button', { name: '波浪线' })).toHaveAttribute('aria-pressed', 'true');
  await mark.getByRole('button', { name: '完成' }).click();
  await expect.poll(() => notes.at(-1)?.value).toMatchObject({ body: '', color: 'blue', style: 'wavy' });
  expect(new Set(notes.map((item) => item.id)).size).toBe(2);
});

test('reader selection creates a note, opens the mark, saves offline edits and exports the quote', async ({ page }, testInfo) => {
  const { frame, notes, setOffline } = await openAnnotatedReader(page);
  const toolbar = await selectReaderPassage(page, '#opening');
  await page.screenshot({ path: testInfo.outputPath('selection.png'), animations: 'disabled' });
  await toolbar.getByText('笔记', { exact: true }).click();
  const editor = page.locator('dialog[open]');
  await editor.getByLabel('批注', { exact: true }).fill('一段值得重读的文字');
  await editor.getByLabel('标签', { exact: true }).fill('文学，开篇');
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog', { name: '放弃', exact: true })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(editor.getByLabel('标签', { exact: true })).toHaveValue('文学，开篇');
  await editor.getByRole('button', { name: '书摘图片' }).click();
  const card = page.getByRole('dialog', { name: '书摘图片' });
  await expect(card.getByRole('button', { name: '保存图片' })).toBeEnabled();
  await card.getByRole('button', { name: '返回写笔记' }).click();
  await expect(editor.getByLabel('批注', { exact: true })).toHaveValue('一段值得重读的文字');
  await editor.getByRole('button', { name: '绿色' }).click();
  await page.screenshot({ path: testInfo.outputPath('note-editor.png'), animations: 'disabled' });
  await editor.getByText('保存', { exact: true }).click();
  await expect.poll(() => notes.length).toBe(1);
  expect(notes[0]?.value).toMatchObject({ quote: '天地玄黄，宇宙洪荒。', tags: ['文学', '开篇'], color: 'green' });
  await expect.poll(() => frame.locator('html').evaluate(() => (CSS.highlights?.size ?? 0) +
    document.querySelectorAll('[data-readium="true"]').length)).toBeGreaterThan(0);
  await page.screenshot({ path: testInfo.outputPath('mark.png'), animations: 'disabled' });
  await frame.locator('#opening').click({ position: { x: 72, y: 15 } });
  await expect(editor).toBeVisible();
  const footer = editor.locator('.reader-action-row > button');
  await expect(footer).toHaveText(['删除', '查看原文', '保存']);
  await expect(footer.locator('svg')).toHaveCount(3);
  await page.mouse.move(0, 0);
  const styles = await footer.evaluateAll((buttons) => buttons.map((button) => {
    const { backgroundColor, borderRadius, fontSize, fontWeight } = getComputedStyle(button);
    return [button.clientWidth, button.clientHeight, backgroundColor, borderRadius, fontSize, fontWeight];
  }));
  expect(styles[1]).toEqual(styles[0]);
  expect(styles[2]).toEqual(styles[0]);
  await page.screenshot({ path: testInfo.outputPath('editor-actions.png'), animations: 'disabled' });
  await editor.getByRole('button', { name: '删除标注' }).click();
  await page.getByRole('dialog', { name: '删除标注' }).getByRole('button', { name: '取消' }).click();
  await expect(editor.getByLabel('批注', { exact: true })).toHaveValue('一段值得重读的文字');
  await setOffline(true);
  await editor.getByText('波浪线', { exact: true }).click();
  await editor.getByLabel('批注', { exact: true }).fill('离线编辑');
  await editor.getByText('保存', { exact: true }).click();
  await expect(editor).toHaveCount(0);
  expect(notes).toHaveLength(1);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '笔记', exact: true }).click();
  await expect(page.locator('[data-reader-panel="notes"]').getByRole('tab')).toHaveText(['书签', '标注']);
  await page.getByRole('tab', { name: '标注' }).click();
  await expect(page.locator('[data-reader-note]')).toContainText('离线编辑');
  await page.getByRole('button', { name: '筛选', exact: true }).click();
  await page.getByRole('button', { name: '蓝色', exact: true }).click();
  await expect(page.locator('[data-reader-note]')).toHaveCount(0);
  await page.getByRole('button', { name: '重置筛选' }).click();
  await page.getByRole('button', { name: '波浪线', exact: true }).click();
  await expect(page.locator('[data-reader-note]')).toHaveCount(1);
  await page.screenshot({ path: testInfo.outputPath('notes.png'), animations: 'disabled', scale: 'css' });
  await page.getByRole('button', { name: /筛选 · 1/ }).click();
  await expect(page.locator('[data-reader-note]')).toBeInViewport();
  await page.screenshot({ path: testInfo.outputPath('reader-notes.png'), animations: 'disabled', scale: 'css' });
  await setOffline(false);
  await expect.poll(() => notes.at(-1)?.value?.style).toBe('wavy');
  if (testInfo.project.use.isMobile) {
    await page.locator('[data-reader-note] button').first().click({ delay: 650 });
    await expect(page.getByRole('menuitem', { name: '编辑标注' })).toBeVisible();
    await page.getByRole('menuitem', { name: '多选' }).click();
    await expect(page.getByText('已选 1 条')).toBeVisible();
  } else {
    await page.locator('[data-reader-note] button').first().click({ button: 'right' });
    await expect(page.getByRole('menuitem', { name: '编辑标注' })).toBeVisible();
    await page.keyboard.press('Escape');
    await page.getByRole('button', { name: '管理', exact: true }).click();
    await page.getByText('全选', { exact: false }).first().click();
  }
  await page.screenshot({ path: testInfo.outputPath('batch.png'), animations: 'disabled', scale: 'css' });
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: '导出 Markdown' }).click();
  expect((await download).suggestedFilename()).toMatch(/\.md$/);
  await page.getByRole('button', { name: '删除选中标注' }).click();
  await page.getByRole('button', { name: '确认删除' }).click();
  await expect.poll(() => notes.at(-1)?.value).toBeNull();
});

test('reader bookmark remembers a sentence, supports rename and filters by quote', async ({ page }, testInfo) => {
  const { bookmarks } = await openAnnotatedReader(page);
  await revealReaderControls(page);
  await expect(page.getByRole('button', { name: '快速添加书签' })).toHaveCount(0);
  await page.getByRole('button', { name: '笔记', exact: true }).click();
  await page.getByRole('button', { name: '添加当前位置书签' }).click();
  const undo = page.getByRole('button', { name: '撤销', exact: true });
  await expect(undo.locator('svg')).toBeVisible();
  await expect(undo).toHaveText('');
  await expect(undo).toHaveCount(0, { timeout: 3200 });
  await expect.poll(() => JSON.stringify(bookmarks()[0]?.position.locator.text)).toContain('Readium');
  await expect(page.locator('#reader-panel-title').locator('..')).not.toContainText('个书签');
  await page.getByRole('button', { name: '重命名书签' }).click();
  await page.getByLabel('书签名称').fill('开篇');
  await page.getByRole('button', { name: '保存', exact: true }).click();
  await expect.poll(() => bookmarks()[0]?.label).toBe('开篇');
  await page.getByPlaceholder('搜索书签、章节或原文').fill('Readium');
  await expect(page.getByRole('button', { name: '跳转到书签：开篇' })).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('reader-bookmarks.png'), animations: 'disabled', scale: 'css' });
  await page.getByRole('tab', { name: '书签', exact: true }).press('ArrowRight');
  await expect(page.getByRole('tab', { name: '标注', exact: true })).toBeFocused();
  await page.keyboard.press('ArrowLeft');
  await expect(page.getByRole('tab', { name: '书签', exact: true })).toBeFocused();

  const item = bookmarks()[0]!;
  const other = { ...item, id: 'other-device' };
  const incompatible = { ...item, id: 'unavailable', label: '旧章节',
    position: { ...item.position, locator: { ...item.position.locator, href: 'no-such-chapter.xhtml' } } };
  const missing = { ...incompatible, id: 'missing', label: '已移除的章节',
    position: { ...incompatible.position, presentation: { ...item.position.presentation, currentHref: 'no-such-chapter.xhtml' } } };
  bookmarks().splice(0, 1, incompatible, missing, other);
  await page.reload();
  await revealReaderControls(page);
  await page.getByRole('button', { name: '笔记', exact: true }).click();
  await expect(page.getByRole('button', { name: '跳转到书签：开篇' })).toBeVisible();
  await expect(page.getByText('旧章节')).toHaveCount(0);
  await expect(page.getByText('已移除的章节')).toHaveCount(0);
  await expect(page.getByRole('button', { name: '重命名书签' })).toHaveCount(1);
  expect(bookmarks()).toEqual([incompatible, missing, other]);
});

async function selectReaderPassage(page: Page, selector: string, through?: string) {
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  await frame.locator(selector).evaluate((element, last) => {
    const range = document.createRange();
    range.selectNodeContents(element);
    if (last) {
      const end = document.querySelector(last)!.lastChild!;
      range.setEnd(end, end.textContent!.length);
    }
    window.getSelection()?.removeAllRanges();
    window.getSelection()?.addRange(range);
  }, through);
  const toolbar = page.getByRole('toolbar', { name: '选中文字' });
  await expect(toolbar).toBeVisible();
  return toolbar;
}

test('reader library notes open the passage as a temporary visit', async ({ page }, testInfo) => {
  const { notes, writes } = await openAnnotatedReader(page);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '搜索本书' }).click();
  await page.getByPlaceholder('搜索书中内容').fill('山间来信');
  const hits = page.locator('[data-reader-result]');
  await expect(hits).toHaveCount(2);
  await hits.last().click();
  await expectReaderTarget((await visibleReadiumFrame(page)).contentFrame(), '#second-opening');
  const toolbar = await selectReaderPassage(page, '#second-opening');
  await toolbar.getByText('划线', { exact: true }).click();
  await expect.poll(() => notes.length).toBe(1);
  await page.getByRole('dialog', { name: '已划线' }).getByRole('button', { name: '完成' }).click();
  await page.goto('/notes');
  await page.getByPlaceholder('搜索书名、书摘、批注或标签').fill('Readium E2E');
  const link = page.getByRole('link', { name: /第二章正文/ });
  await expect(link).toBeVisible();
  await page.getByRole('button', { name: '按时间' }).click();
  await page.getByRole('menuitem', { name: '按标签' }).click();
  await expect(page.getByRole('heading', { name: /未加标签/ })).toBeVisible();
  await page.getByRole('button', { name: '按标签' }).click();
  await page.getByRole('menuitem', { name: '按图书' }).click();
  await expect(page.getByRole('heading', { name: /Readium E2E/ })).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('library-notes.png'), animations: 'disabled' });
  await page.getByRole('button', { name: '导出', exact: true }).click();
  const exportFile = page.waitForEvent('download');
  await page.getByRole('menuitem', { name: '导出纯文本' }).click();
  expect((await exportFile).suggestedFilename()).toMatch(/\.txt$/);
  const before = writes.length;
  await link.click();
  await expect(page).toHaveURL(/epub-resource\?note=/);
  await expect(page.getByRole('button', { name: '返回原位置' })).toBeVisible();
  await expectReaderTarget((await visibleReadiumFrame(page)).contentFrame(), '#second-opening');
  await page.getByRole('button', { name: '返回原位置' }).click();
  await expectReaderTarget((await visibleReadiumFrame(page)).contentFrame(), '#opening');
  expect(writes).toHaveLength(before);
});

if (pwaOrigin) {
  test('production reader service worker keeps a new offline note across a cold start and reconnect', async ({ context, page }) => {
    const { notes, setOffline } = await openAnnotatedReader(page);
    await expect.poll(() => page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
    await setOffline(true);
    const toolbar = await selectReaderPassage(page, '#opening');
    await toolbar.getByText('笔记', { exact: true }).click();
    const editor = page.locator('dialog[open]');
    await editor.getByLabel('批注', { exact: true }).fill('通勤时记下的批注');
    await editor.getByRole('button', { name: '书摘图片' }).click();
    const designer = page.getByRole('dialog', { name: '书摘图片' });
    await expect(designer.getByRole('button', { name: '保存图片' })).toBeEnabled();
    await designer.getByRole('button', { name: '关闭' }).click();
    await editor.getByText('波浪线', { exact: true }).click();
    await editor.getByText('保存', { exact: true }).click();
    await expect(editor).toHaveCount(0);
    expect(notes).toHaveLength(0);
    await page.close();
    const cold = await context.newPage();
    await cold.goto('/offline', { waitUntil: 'domcontentloaded' });
    await cold.getByRole('link', { name: /Readium E2E/ }).click();
    const frame = (await visibleReadiumFrame(cold)).contentFrame();
    await expectReaderTarget(frame, '#opening');
    await revealReaderControls(cold);
    await cold.getByRole('button', { name: '笔记', exact: true }).click();
    await cold.getByRole('tab', { name: '标注' }).click();
    await expect(cold.locator('[data-reader-note]')).toContainText('通勤时记下的批注');
    await setOffline(false);
    await expect.poll(() => notes.length).toBe(1);
    expect(notes[0]?.value).toMatchObject({ body: '通勤时记下的批注', style: 'wavy', quote: '天地玄黄，宇宙洪荒。' });
  });
}

test('reader selection searches the selected phrase and exports a quote image', async ({ page }, testInfo) => {
  await openAnnotatedReader(page);
  if (!testInfo.project.use.isMobile) {
    await revealReaderControls(page);
    await page.getByRole('button', { name: '外观', exact: true }).click();
    await page.getByRole('button', { name: '夜间', exact: true }).click();
    await page.getByRole('button', { name: '纸张与背景', exact: true }).click();
    await page.getByRole('button', { name: '方格', exact: true }).click();
    await expect(page.locator('[data-reader-shell] > [data-reader-paper]')).toHaveAttribute('data-reader-paper', 'grid');
    await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  }
  let toolbar = await selectReaderPassage(page, '#opening');
  await toolbar.getByText('搜索', { exact: true }).click();
  await expect(page.getByPlaceholder('搜索书中内容')).toHaveValue('天地玄黄，宇宙洪荒。');
  await expect(page.locator('[data-reader-result]')).toHaveCount(1);
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  toolbar = await selectReaderPassage(page, '#opening');
  await expect(toolbar.getByRole('button', { name: /带出处复制|分享文字/ })).toHaveCount(0);
  const openCard = toolbar.getByRole('button', { name: '书摘图片' });
  await page.evaluate(() => {
    const draw = CanvasRenderingContext2D.prototype.fillText;
    CanvasRenderingContext2D.prototype.fillText = function (...args) {
      if (this.canvas.closest('dialog')) {
        this.canvas.dataset.drawn = (this.canvas.dataset.drawn ?? '') + args[0] + '\n';
      }
      draw.apply(this, args);
    };
  });
  // Keep the native share sheet out of the test process and inspect the file handed to it.
  await page.evaluate((mobile) => {
    Object.defineProperty(navigator, 'canShare', { value: () => mobile, configurable: true });
    if (mobile) Object.defineProperty(navigator, 'share', {
      configurable: true,
      value: async ({ files }: ShareData) => {
        const file = files![0]!;
        const bitmap = await createImageBitmap(file);
        document.body.dataset.sharedImage = [file.type, bitmap.width, bitmap.height].join(',');
        bitmap.close();
      }
    });
  }, !!testInfo.project.use.isMobile);
  await openCard.click();
  const dialog = page.getByRole('dialog', { name: '书摘图片' });
  const preview = dialog.getByRole('img', { name: /书摘预览/ });
  const save = dialog.getByRole('button', { name: '保存图片' });
  await expect(save).toBeEnabled();
  const current = dialog.getByRole('button', { name: '当前', exact: true });
  await expect(current).toHaveAttribute('aria-pressed', 'true');
  const paper = await page.locator('[data-reader-shell="v3"]').evaluate((node) => getComputedStyle(node).backgroundColor);
  expect(await preview.evaluate((node) => {
    const ctx = (node as HTMLCanvasElement).getContext('2d')!;
    return 'rgb(' + Array.from(ctx.getImageData(6, 6, 1, 1).data.slice(0, 3)).join(', ') + ')';
  })).toBe(paper);
  if (!testInfo.project.use.isMobile) {
    expect(await preview.evaluate((node) => {
      const ctx = (node as HTMLCanvasElement).getContext('2d')!;
      return ctx.getImageData(1, 6, 1, 1).data[0] > ctx.getImageData(6, 6, 1, 1).data[0];
    })).toBe(true);
  }
  const drawn = await preview.getAttribute('data-drawn');
  expect(drawn).toContain('《Readium E2E》\nTest\n');
  expect(drawn).not.toContain('第一章');
  const original = await preview.evaluate((node) => (node as HTMLCanvasElement).toDataURL());
  await page.screenshot({ path: testInfo.outputPath('quote-designer.png') });
  await dialog.getByRole('button', { name: '山岚' }).click();
  await expect(save).toBeEnabled();
  expect(await preview.evaluate((node) => (node as HTMLCanvasElement).toDataURL()) === original).toBeFalsy();
  await current.click();
  await expect(save).toBeEnabled();
  expect(await preview.evaluate((node) => (node as HTMLCanvasElement).toDataURL()) === original).toBeTruthy();
  await dialog.getByRole('button', { name: '星夜' }).click();
  await dialog.getByRole('button', { name: '大', exact: true }).click();
  await dialog.getByRole('button', { name: '居中' }).click();
  await dialog.getByLabel('显示出处').uncheck();
  await expect(save).toBeEnabled();
  await expect(dialog.getByRole('button', { name: '星夜' })).toHaveAttribute('aria-pressed', 'true');
  const updated = await preview.evaluate((node) => (node as HTMLCanvasElement).toDataURL());
  expect(updated !== original).toBeTruthy();
  if (testInfo.project.use.isMobile) {
    await page.setViewportSize({ width: 844, height: 390 });
    await expect(preview).toBeInViewport();
    await expect(save).toBeInViewport();
    await page.screenshot({ path: testInfo.outputPath('quote-landscape.png') });
    await dialog.getByRole('button', { name: '分享图片' }).click();
    await expect(page.locator('body')).toHaveAttribute('data-shared-image', 'image/png,1080,1350');
    await page.evaluate(() => {
      Object.defineProperty(navigator, 'canShare', { value: () => false, configurable: true });
    });
    await dialog.getByRole('button', { name: '分享图片' }).click();
    const fallback = page.getByRole('dialog', { name: '分享图片' });
    await expect(fallback.getByText(/微信中从相册发送/)).toBeVisible();
    await expect(fallback.getByRole('img', { name: '图片预览' })).toHaveJSProperty('naturalWidth', 1080);
    await fallback.getByRole('button', { name: '关闭' }).click();
  }
  const image = await checkReaderImageSave(page, save, /^书摘图片\.png$/, [1080, 1350]);
  if (image) await image.saveAs(testInfo.outputPath('quote.png'));
});

test('reading comfort copies selected device categories and uploads local changes', async ({ page }, testInfo) => {
  let empty = true;
  await installReaderRoutes(page);
  const uploads: Record<string, unknown>[] = [];
  let finishDownload!: () => void;
  const downloading = new Promise<void>((resolve) => { finishDownload = resolve; });
  await page.route('**/api/reader/v5/device-settings**', async (route) => {
    const req = route.request();
    if (req.method() === 'PUT') {
      uploads.push(req.postDataJSON().values);
      return route.fulfill({ json: { ok: true, data: [] } });
    }
    if (req.url().endsWith('/abc123abc')) await downloading;
    const data = req.url().endsWith('/abc123abc') ? {
      name: 'Phone', values: { 'epub.fontSize': 24, 'epub.pageMargin': 'wide', 'epub.personal.paperImage': 'paper-id' }
    } : empty ? [] : [
      { id: 'abc123abc', name: 'Google Pixel 8 · Phone', updated: Date.now() },
      { id: 'pc456def', name: 'Win32 · 456def', updated: Date.now() }
    ];
    return route.fulfill({ json: { ok: true, data } });
  });
  await page.goto('/reader/epub-resource');
  if (pwaOrigin) await expect.poll(() => page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
  await revealReaderControls(page);
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await expect.poll(() => uploads.at(-1)?.['epub.fontSize']).toBe(18);
  const original = uploads.at(-1)!;
  await button('阅读设置').click();
  await button('同步阅读设置').click();
  await expect(page.getByText('暂无其他设备的阅读设置')).toBeVisible();
  await page.getByRole('dialog', { name: '同步阅读设置' }).getByRole('button', { name: '返回阅读设置' }).click();
  await expect(button('同步阅读设置')).toBeFocused();
  await button('同步阅读设置').click();
  await expect(page.getByText('暂无其他设备的阅读设置')).toBeVisible();
  empty = false;
  await button('刷新').click();
  await expect(page.getByRole('button', { name: /Windows/ })).toBeVisible();
  await expect(page.locator('[data-reader-detail="devices"]')).not.toContainText(/123abc|456def/);
  const phone = page.locator('[data-reader-source-list]').getByRole('button', { name: /Google Pixel 8/ });
  const scope = page.getByRole('dialog', { name: '选择同步内容', exact: true });
  await expect(phone).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('source.png'), animations: 'disabled', scale: 'css' });
  await phone.click();
  await expect(scope).toBeVisible();
  await button('全选').click();
  await expect(page.getByText('已选 8 项')).toBeVisible();
  await expect(scope.getByRole('checkbox', { name: '保持屏幕唤醒' })).toBeChecked();
  await expect(scope.getByText(/每本漫画的分区、双击和音量键设置保持不变/)).toBeVisible();
  const rows = page.locator('[data-reader-detail="devices"] label');
  const first = await rows.nth(0).boundingBox();
  const second = await rows.nth(1).boundingBox();
  expect(second!.y - first!.y - first!.height).toBeGreaterThan(0);
  await page.screenshot({ path: testInfo.outputPath('all.png'), animations: 'disabled', scale: 'css' });
  await button('取消全选').click();
  const text = page.getByRole('checkbox', { name: '字号与排版' });
  await expect(button('应用到本机')).toBeDisabled();
  await text.check();
  await scope.getByRole('button', { name: /更换设备/ }).click();
  await expect(phone).toBeFocused();
  await phone.click();
  await expect(text).toBeChecked();
  await page.keyboard.press('Escape');
  await expect(scope).toHaveCount(0);
  await expect(phone).toBeFocused();
  await phone.click();
  await expect(text).toBeChecked();
  await expect(button('应用到本机')).toBeInViewport({ ratio: 1 });
  await page.screenshot({ path: testInfo.outputPath('choice.png'), animations: 'disabled', scale: 'css' });
  await button('应用到本机').click();
  try {
    await expect(button('正在应用…')).toBeDisabled();
    await expect(text).toBeDisabled();
  } finally {
    finishDownload();
  }
  await expect(page.getByText('阅读设置已应用', { exact: true })).toBeVisible();
  await expect.poll(() => uploads.at(-1)).toEqual({ ...original, 'epub.fontSize': 24 });
  await button('外观').click();
  await expect(button('字号')).toHaveAccessibleDescription('24 px');
  await button('字号').click();
  await expect(page.getByRole('slider', { name: '字号' })).toHaveValue('24');
});

test('reading comfort saves and resets device settings without pulling other devices', async ({ page }) => {
  await installReaderRoutes(page);
  const remote: string[] = [];
  page.on('request', (request) => {
    if (/[/]api[/]reader[/]v5[/].*(preferences|preference-files)/.test(request.url())) remote.push(request.url());
  });
  await page.goto('/reader/epub-resource');
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await revealReaderControls(page);
  await button('外观').click();
  await expect(button('应用范围')).toHaveCount(0);
  await increaseTypographyValue(page, '字号');
  await expect(button('字号')).toHaveAccessibleDescription('19 px');
  await page.reload();
  await revealReaderControls(page);
  await button('外观').click();
  await expect(button('字号')).toHaveAccessibleDescription('19 px');
  await button('阅读设置').click();
  await expect(button('应用范围')).toHaveCount(0);
  await button('重置通用和当前阅读器设置').click();
  await button('外观').click();
  await expect(button('字号')).toHaveAccessibleDescription('18 px');
  expect(remote).toEqual([]);
});

test('reading comfort routes a grid tap and a keyboard shortcut to the chosen panels', async ({ page }, testInfo) => {
  await page.addInitScript(() => {
    if (window === window.top) localStorage.setItem('shuku:reader:device-defaults:user-e2e',
      JSON.stringify({ schemaVersion: 6, appearance: { theme: 'green' } }));
  });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await revealReaderControls(page);
  await button('阅读设置').click();
  await button('状态栏信息').click();
  await page.getByText('章节', { exact: true }).click();
  await expect(page.getByRole('checkbox', { name: '章节' })).toBeChecked();
  await button('返回阅读设置').click();
  await expect(button('状态栏信息')).toBeFocused();
  if (pwaOrigin) await expect.poll(() => page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
  await button('操作设置').click();
  const settings = page.getByRole('dialog', { name: '操作设置' }).locator('[data-pwa-scroll]').first();
  const trigger = button('自定义操作');
  await trigger.scrollIntoViewIfNeeded();
  const scrollTop = await settings.evaluate(el => el.scrollTop);
  await trigger.click();
  const dialog = page.getByRole('dialog', { name: '自定义操作' });
  await expect(dialog).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('controls.png'), animations: 'disabled', scale: 'css' });
  await page.getByRole('button', { name: /^第 1 行，第 1 列/ }).click();
  const bindings = page.locator('[data-reader-bindings]');
  const action = (name: string) => bindings.locator('[data-reader-actions]').getByRole('button', { name, exact: true });
  await action('目录').click();
  await expect(action('目录')).toHaveAttribute('aria-pressed', 'true');
  await expect(action('目录').locator('svg')).toBeVisible();
  await expect(page.getByRole('button', { name: /^第 1 行，第 1 列.*目录/ })).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('zones.png'), animations: 'disabled', scale: 'css' });
  await button('恢复预设').click();
  await expect(page.getByRole('button', { name: /^第 1 行，第 1 列.*上一页/ })).toBeVisible();
  await action('目录').click();
  await button('鼠标').click();
  await bindings.getByText('滚轮向下').click();
  await action('下一页').click();
  await expect(action('下一页')).toHaveAttribute('aria-pressed', 'true');
  await action('沿用通用操作').click();
  await expect(action('沿用通用操作')).toHaveAttribute('aria-pressed', 'true');
  await button('键盘').click();
  await button('添加快捷键').click();
  await page.keyboard.press('j');
  await action('外观').click();
  await expect(action('外观')).toHaveAttribute('aria-pressed', 'true');
  await page.screenshot({ path: testInfo.outputPath('comfort-input.png'), animations: 'disabled', scale: 'css' });
  await dialog.getByRole('button', { name: '返回操作设置' }).click();
  await expect(trigger).toBeFocused();
  await expect(settings).toHaveJSProperty('scrollTop', scrollTop);
  await trigger.click();
  await page.keyboard.press('Escape');
  await expect(trigger).toBeFocused();
  await trigger.click();
  await dialog.getByRole('button', { name: '关闭', exact: true }).click();
  await expect(trigger).toBeFocused();
  await button('返回阅读设置').click();
  await button('关闭面板').click();
  await page.keyboard.press('Escape');
  await expect(button('外观')).toBeHidden();
  await frame.click({ position: { x: 53, y: 70 } });
  await expect(page.locator('[data-reader-panel="toc"]')).toBeVisible();
  await button('关闭面板').click();
  await page.keyboard.press('Escape');
  await page.keyboard.press('j');
  await expect(page.locator('[data-reader-panel="appearance"]')).toBeVisible();
});

test('reading comfort scrolls, pauses on input and continues into the next chapter', async ({ page }, testInfo) => {
  await setReaderLayout(page, { flow: 'scrolled' });
  const writes = await installReaderRoutes(page, null, 0, [
    { href: 'chapter1.xhtml', title: '第一章', body: chapterOne },
    { href: 'chapter2.xhtml', title: '第二章', body: chapterOne.replace('第一章 Readium 验收', '第二章正文') }
  ]);
  await page.goto('/reader/epub-resource');
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  const offset = () => frame.locator('body').evaluate((el) => el.ownerDocument.scrollingElement!.scrollTop);
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await revealReaderControls(page);
  await button('外观').click();
  await increaseTypographyValue(page, '字号');
  await button('关闭面板').click();
  await button('自动阅读').click();
  await page.getByRole('slider', { name: '滚屏速度' }).press('End');
  await expect(button('开始滚屏')).toBeInViewport({ ratio: 1 });
  await page.screenshot({ path: testInfo.outputPath('comfort-scroll.png'), animations: 'disabled', scale: 'css' });
  await button('开始滚屏').click();
  await expect.poll(offset).toBeGreaterThan(70);
  await button('暂停自动阅读').click();
  await expect.poll(async () => writes.length ? (await emittedReadiumLocator(writes)).locations.progression : 0)
    .toBeGreaterThan(0);
  await button('继续自动阅读').click();
  await expect(button('暂停自动阅读')).toBeVisible();
  await frame.locator('body').dispatchEvent('wheel', { deltaY: 20 });
  await expect(button('继续自动阅读')).toBeVisible();
  await frame.locator('body').evaluate((el) => {
    const root = el.ownerDocument.scrollingElement!;
    root.scrollTop = root.scrollHeight - root.clientHeight - 32;
  });
  await button('继续自动阅读').click();
  await expect(page.locator('iframe:visible').first().contentFrame().getByText('第二章正文')).toBeVisible();
  await expect.poll(() => page.locator('iframe:visible').first().contentFrame().locator('body')
    .evaluate((el) => el.ownerDocument.scrollingElement!.scrollTop)).toBeGreaterThan(10);
  await button('结束自动阅读').click();
  await expect(page.locator('[data-reader-auto]')).toHaveCount(0);
});

test('reading comfort opens an illustration, zooms and saves without a page turn', async ({ page }) => {
  await installReaderRoutes(page, null, 0, [{ href: 'one.xhtml', title: '插图', body: chapterOne.replace(
    '<p id="opening">', '<img id="art" style="width:112px;height:112px" src="art-0.png"/><p id="opening">'
  ), illustration: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64') }]);
  await page.goto('/reader/epub-resource');
  const frame = (await visibleReadiumFrame(page)).contentFrame();
  await expect(frame.locator('#art')).toHaveJSProperty('naturalWidth', 1);
  await frame.locator('#art').click();
  const viewer = page.getByRole('dialog', { name: '查看插图' });
  await viewer.getByRole('button', { name: '放大' }).click();
  await expect(viewer.getByText('125%')).toBeVisible();
  const photo = viewer.getByRole('img', { name: '书中插图' });
  const center = await photo.evaluate((el) => {
    const box = el.getBoundingClientRect();
    return { x: box.left + box.width / 2, y: box.top + box.height / 2 };
  });
  await page.mouse.move(center.x, center.y);
  await page.mouse.down();
  await page.mouse.move(center.x + 60, center.y + 60);
  await page.mouse.up();
  // The square image can only pan along the dimension it overflows.
  await expect.poll(() => photo.evaluate((el) => {
    const box = el.parentElement!.getBoundingClientRect();
    const { e, f } = new DOMMatrix(getComputedStyle(el).transform);
    return box.width > box.height ? e === 0 && f > 0 : f === 0 && e > 0;
  })).toBe(true);
  await viewer.getByRole('button', { name: '还原大小' }).click();
  await expect(viewer.getByText('100%')).toBeVisible();
  await checkReaderImageSave(page, viewer.getByRole('button', { name: '保存图片' }), /^illustration\.png$/, [1, 1]);
  await page.keyboard.press('Escape');
  await expect(viewer).toHaveCount(0);
  await expect(frame.locator('#art')).toBeInViewport();
});

test('reading comfort turns a timed page and keeps its controls below the text', async ({ page }, testInfo) => {
  await installReaderRoutes(page, null, 0, [
    { href: 'chapter1.xhtml', title: '第一章', body: chapterOne.replace(
      '</body>', '<p>山间日暮，归鸟投林。</p>'.repeat(80) + '</body>'
    ) }
  ]);
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  if (pwaOrigin) await expect.poll(() => page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
  await revealReaderControls(page);
  await button('自动阅读').click();
  await button('5 秒').click();
  await button('减少').click();
  await expect(button('开始翻页')).toBeInViewport({ ratio: 1 });
  await expect(page.getByRole('status', { name: '翻页间隔' })).toContainText('4');
  await page.screenshot({ path: testInfo.outputPath('auto-sheet.png'), animations: 'disabled', scale: 'css' });
  await button('开始翻页').click();
  const runningBar = page.locator('[data-reader-auto="running"]');
  await expect(runningBar.getByRole('button')).toHaveText(['暂停', '调速', '结束']);
  await expect(runningBar.locator('button svg')).toHaveCount(3);
  await expect(runningBar).not.toContainText('秒后翻页');
  await expect.poll(() => frame.contentFrame().locator('#chapter-title').evaluate((element) =>
    element.getBoundingClientRect().right)).toBeLessThan(1);
  await frame.click({ position: { x: 150, y: 140 } });
  const bar = page.locator('[data-reader-auto="paused"]');
  await expect(bar).toBeVisible();
  const content = await frame.boundingBox();
  expect((await bar.boundingBox())!.y).toBeGreaterThanOrEqual(content!.y + content!.height - 1);
  await page.screenshot({ path: testInfo.outputPath('comfort-time.png'), animations: 'disabled' });
  await bar.getByText('调速').click();
  await button('匀速滚屏').click();
  await expect(page.getByRole('slider', { name: '滚屏速度' })).toBeVisible();
  await button('关闭面板').click();
  await expect(bar.getByRole('button')).toHaveText(['继续', '调速', '结束']);
  await bar.getByText('调速').click();
  await expect(page.getByRole('status', { name: '翻页间隔' })).toContainText('4');
  await button('10 秒').click();
  await button('继续阅读').click();
  await expect(runningBar.getByRole('button')).toHaveText(['暂停', '调速', '结束']);
  await page.locator('[data-reader-auto]').getByText('调速').click();
  await button('匀速滚屏').click();
  await button('继续阅读').click();
  await expect(runningBar.getByRole('button')).toHaveText(['暂停', '调速', '结束']);
  await expect.poll(() => page.locator('iframe:visible').first().contentFrame().locator('body')
    .evaluate((el) => el.ownerDocument.scrollingElement!.scrollTop)).toBeGreaterThan(10);
  await button('结束自动阅读').click();
});

test('reading comfort restores the saved text timer after reopening', async ({ page }) => {
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  await button('自动阅读').click();
  await button('10 秒').click();
  await button('开始翻页').click();
  await button('结束自动阅读').click();
  await page.reload();
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  await button('自动阅读').click();
  await expect(page.getByRole('status', { name: '翻页间隔' })).toContainText('10');
});

test('reading comfort toggles automatic reading from the same zone and shortcut', async ({ page }) => {
  await setReaderLayout(page, { comfort: {
    showTitle: false, showChapter: false, edgeLight: false,
    zones: ['auto', 'menu', 'next', 'previous', 'menu', 'next', 'previous', 'menu', 'next'],
    keys: { j: 'auto' }
  } });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  const frame = await visibleReadiumFrame(page);
  const zone = () => frame.click({ position: { x: 56, y: 72 } });
  const bar = page.locator('[data-reader-auto]');
  await zone();
  await expect(bar).toHaveAttribute('data-reader-auto', 'running');
  await zone();
  await expect(bar).toHaveAttribute('data-reader-auto', 'paused');
  await page.keyboard.press('j');
  await expect(bar).toHaveAttribute('data-reader-auto', 'running');
  await page.keyboard.press('j');
  await expect(bar).toHaveAttribute('data-reader-auto', 'paused');
});

if (pwaOrigin) {
  test('production reader service worker keeps device settings offline after reconnect', async ({ context, page }) => {
    const { setOffline } = await openAnnotatedReader(page);
    const uploads: number[] = [];
    await context.route('**/api/reader/v5/device-settings/*', async (route) => {
      if (route.request().method() !== 'PUT') return route.fallback();
      uploads.push(route.request().postDataJSON().values['epub.fontSize']);
      return route.fulfill({ json: { ok: true, data: [] } });
    });
    await expect.poll(() => page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBe(true);
    const button = (name: string) => page.getByRole('button', { name, exact: true });
    await revealReaderControls(page);
    await button('外观').click();
    await setOffline(true);
    await increaseTypographyValue(page, '字号');
    await expect(button('字号')).toHaveAccessibleDescription('19 px');
    await page.close();
    const cold = await context.newPage();
    await cold.goto('/offline', { waitUntil: 'domcontentloaded' });
    await cold.getByRole('link', { name: /Readium E2E/ }).click();
    await revealReaderControls(cold);
    await cold.getByRole('button', { name: '外观', exact: true }).click();
    await expect(cold.getByRole('button', { name: '字号', exact: true })).toHaveAccessibleDescription('19 px');
    expect(uploads).not.toContain(19);
    await setOffline(false);
    await expect.poll(() => uploads.at(-1)).toBe(19);
    await expect(cold.getByRole('button', { name: '字号', exact: true })).toHaveAccessibleDescription('19 px');
  });
}

test('English reading settings fit a narrow screen and return focus after a dark theme change', async ({ page, baseURL }, testInfo) => {
  test.skip(testInfo.project.name !== 'mobile-chrome');
  await page.setViewportSize({ width: 360, height: 760 });
  await page.context().addCookies([{ name: 'shuku_locale', value: 'en-US', url: baseURL! }]);
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await revealReaderControls(page, 'Appearance');
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  const list = page.locator('[data-reader-settings]');
  const fits = () => list.evaluate(node => node.scrollWidth <= node.clientWidth);
  await button('Appearance').tap();
  await button('Dark').tap();
  await expect(button('Dark')).toHaveAttribute('aria-pressed', 'true');
  await expect(button('Paper and background')).toBeVisible();
  expect(await fits()).toBe(true);
  await page.screenshot({ path: testInfo.outputPath('appearance-en-night.png'), scale: 'css', animations: 'disabled' });
  await button('Text Appearance').tap();
  const typography = page.getByRole('dialog', { name: 'Text Appearance' });
  const spacing = typography.getByRole('button', { name: 'Letter Spacing' });
  await spacing.tap();
  const choices = page.getByRole('dialog', { name: 'Letter Spacing', exact: true });
  await expect(choices.getByRole('slider', { name: 'Letter Spacing' })).toBeVisible();
  const brokenLabels = await choices.getByRole('group', { name: 'Letter Spacing' }).evaluateAll(groups =>
    groups.flatMap(group => [...group.querySelectorAll('button')].filter(button => {
      const label = button.querySelector('span[data-i18n-skip]');
      return button.scrollWidth > button.clientWidth || button.clientWidth < 44 || button.clientHeight < 44
        || !label || label.clientHeight > Math.ceil(parseFloat(getComputedStyle(label).lineHeight));
    }).map(button => button.textContent)));
  expect(brokenLabels).toEqual([]);
  await page.keyboard.press('Escape');
  await expect(spacing).toBeFocused();
  await typography.screenshot({ path: testInfo.outputPath('text-en.png'), scale: 'css', animations: 'disabled' });
  await page.keyboard.press('Escape');

  await button('Reading Settings').tap();
  const turning = button('Controls');
  await expect(turning).toBeVisible();
  expect(await fits()).toBe(true);
  await page.screenshot({ path: testInfo.outputPath('settings-en-night.png'), scale: 'css', animations: 'disabled' });
  await turning.tap();
  const sheet = page.getByRole('dialog', { name: 'Controls', exact: true });
  await expect(sheet.getByRole('button', { name: 'Custom controls' })).toBeVisible();
  await expect(sheet.getByRole('checkbox', { name: /Swipe/ })).toBeDisabled();
  await page.screenshot({ path: testInfo.outputPath('turning-en-night.png'), scale: 'css', animations: 'disabled' });
  await page.keyboard.press('Escape');
  await expect(sheet).toHaveCount(0);
  await expect(turning).toBeFocused();
});

test('English reader panels fit a phone and return one level at a time', async ({ context, baseURL }, testInfo) => {
  test.skip(testInfo.project.name !== 'mobile-chrome');
  await withStandaloneReader(context, baseURL, async (app, page) => {
    await page.setViewportSize({ width: 360, height: 760 });
    await app.addCookies([{ name: 'shuku_locale', value: 'en-US', url: baseURL! }]);
    await page.route('**/api/reader/v5/device-settings**', (route) => route.fulfill({ json: { ok: true,
      data: route.request().method() === 'GET' ? [{ id: 'abc123abc', name: 'Google Pixel 8 · Phone', updated: Date.now() }] : []
    } }));
    await openAnnotatedReader(page);
    expect(await page.evaluate(() => matchMedia('(display-mode: standalone)').matches)).toBe(true);
    await revealReaderControls(page, 'Appearance');
    const button = (name: string) => page.getByRole('button', { name, exact: true });
    const dialog = (name: string) => page.getByRole('dialog', { name, exact: true });
    const capture = async (panel: ReturnType<Page['locator']>, name: string) => {
      await expect(panel).toBeVisible();
      const overflow = await panel.evaluate(root => [root, ...root.querySelectorAll('[data-pwa-scroll], [role="group"], button')]
        .filter(el => el.clientWidth > 0 && el.scrollWidth > el.clientWidth + 1)
        .map(el => el.getAttribute('aria-label') || el.textContent?.trim().slice(0, 60)));
      expect(overflow).toEqual([]);
      if (await panel.evaluate(node => node.matches('dialog'))) {
        const header = panel.locator('header').first();
        const title = await header.getByRole('heading').boundingBox();
        const back = await header.getByRole('button').first().boundingBox();
        expect(back!.x + back!.width).toBeLessThanOrEqual(title!.x);
      }
      await page.screenshot({ path: testInfo.outputPath(name + '-en.png'), scale: 'css', animations: 'disabled' });
    };

    await button('Reading Settings').tap();
    const settings = page.locator('[data-reader-settings]');
    await settings.getByRole('button', { name: 'Auto-read', exact: true }).tap();
    await button('Auto-scroll').tap();
    await expect(button('Start scrolling')).toBeInViewport({ ratio: 1 });
    await capture(dialog('Auto-read'), 'auto');
    await page.keyboard.press('Escape');
    await expect(settings.getByRole('button', { name: 'Auto-read', exact: true })).toBeFocused();

    await button('Controls').tap();
    await button('Custom controls').tap();
    await capture(dialog('Custom controls'), 'controls');
    await button('Keyboard').tap();
    await expect(button('Add shortcut')).toBeVisible();
    await capture(dialog('Custom controls'), 'keyboard');
    await page.keyboard.press('Escape');
    await expect(button('Custom controls')).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(button('Controls')).toBeFocused();

    await button('Sync reading settings').tap();
    const device = page.getByRole('button', { name: /Google Pixel 8/ });
    await device.tap();
    const layout = page.getByRole('checkbox', { name: 'Margins and page layout' });
    await layout.check();
    await capture(dialog('What to sync'), 'sync-choice');
    await expect(dialog('What to sync').getByRole('button', { name: 'Back to Sync reading settings' }).getByText('Back', { exact: true })).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(device).toBeFocused();
    await capture(dialog('Sync reading settings'), 'sync-source');
    await device.tap();
    await expect(layout).toBeChecked();
    await page.keyboard.press('Escape');
    await expect(device).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(button('Sync reading settings')).toBeFocused();

    await button('Table of Contents').tap();
    const contents = page.locator('[data-reader-panel="toc"]');
    await contents.getByPlaceholder('Find chapter or number').fill('第二章');
    await expect(contents.getByRole('listitem')).toHaveCount(1);
    await capture(contents, 'contents');
    await button('Notes').tap();
    const notes = page.locator('[data-reader-panel="notes"]');
    await notes.getByRole('tab', { name: 'Annotations' }).tap();
    await button('Filter').tap();
    await button('Blue').tap();
    await expect(button('Reset filters')).toBeVisible();
    await capture(notes, 'filters');

    await page.keyboard.press('Control+f');
    await page.getByPlaceholder('Find text in this book').fill('山间来信');
    const results = page.locator('[data-reader-result]');
    await expect(results).toHaveCount(2);
    await button('Chapter').tap();
    await expect(results).toHaveCount(1);
    await capture(dialog('Search this book'), 'search');
    await page.keyboard.press('Escape');
    await expect(notes.getByRole('tab', { name: 'Annotations' })).toHaveAttribute('aria-selected', 'true');
    await expect(button('Reset filters')).toBeVisible();
  });
});
