import { expect, test, type Page, type Route } from '@playwright/test';
import { TextReader, Uint8ArrayReader, Uint8ArrayWriter, ZipWriter } from '@zip.js/zip.js';
import type { Locator } from '@readium/shared';
import type { ReaderPreferences } from '@shuku/reader-core';
import { mkdirSync } from 'node:fs';
import { createServer } from 'node:http';
import { resolve } from 'node:path';
import { installSpeechEngine, revealReaderControls, visibleReaderFrame as visibleReadiumFrame } from './reader-controls';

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

type EpubFixtureItem = Readonly<{ href: string; archiveName?: string; title: string; body: string }>;

async function createEpub(items: readonly EpubFixtureItem[] = [
  { href: 'chapter1.xhtml', title: '第一章', body: chapterOne },
  { href: 'chapter2.xhtml', title: '第二章', body: chapterTwo }
], language: string | null = 'zh-CN', includeToc = true, paddingBytes = 0, includeMimeType = true): Promise<Uint8Array> {
  const writer = new ZipWriter(new Uint8ArrayWriter());
  if (includeMimeType) await writer.add('mimetype', new TextReader('application/epub+zip'), { level: 0 });
  await writer.add('META-INF/container.xml', new TextReader('<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>'));
  const manifest = items.map((item, index) => `<item id="item-${index}" href="${item.href}" media-type="application/xhtml+xml"/>`).join('');
  const spine = items.map((_item, index) => `<itemref idref="item-${index}"/>`).join('');
  await writer.add('content.opf', new TextReader(`<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Readium E2E</dc:title>${language ? `<dc:language>${language}</dc:language>` : ''}</metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>${manifest}</manifest><spine>${spine}</spine></package>`));
  await writer.add('nav.xhtml', new TextReader(`<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc"><ol>${includeToc ? items.map((item) => `<li><a href="${item.href}">${item.title}</a></li>`).join('') : ''}</ol></nav></body></html>`));
  for (const item of items) await writer.add(item.archiveName ?? item.href, new TextReader(item.body));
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
  epub: Partial<ReaderPreferences['epub']>,
  display?: Partial<ReaderPreferences['display']>
) {
  await page.addInitScript(settings => localStorage.setItem(
    'shuku:reader:device-defaults:user-e2e', JSON.stringify(settings)
  ), { schemaVersion: 6, epub, display });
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
  let bounds: Awaited<ReturnType<typeof frame.boundingBox>>;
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
  const viewportBounds = await readerViewport.boundingBox();
  bounds = await frame.boundingBox();
  if (!viewportBounds || !bounds) throw new Error('READIUM_VIEWPORT_BOUNDS_MISSING');
  // The established compact layout uses clamp(16px, 2.5vh, 32px);
  // desktop uses clamp(32px, 5vh, 64px). Keep the same subpixel tolerance.
  const compact = viewportBounds.width <= 640;
  const expectedMargin = compact
    ? Math.max(16, Math.min(32, viewportBounds.height * 0.025))
    : Math.max(32, Math.min(64, viewportBounds.height * 0.05));
  expect(bounds.y - viewportBounds.y).toBeCloseTo(expectedMargin, 0);
  expect(viewportBounds.y + viewportBounds.height - (bounds.y + bounds.height)).toBeCloseTo(
    expectedMargin,
    0
  );

  bounds = await frame.boundingBox();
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
  await page.getByRole('group', { name: '阅读方式' }).getByRole('button', { name: '滚动', exact: true }).click();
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

  const textBounds = await frame.contentFrame().locator('#short-opening').boundingBox();
  if (!textBounds) throw new Error('READIUM_TEXT_BOUNDS_MISSING');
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
    await page.getByRole('button', { name: '高级设置', exact: true }).click();
    const rtl = page.getByRole('group', { name: '阅读方向' }).getByRole('button', { name: '右至左', exact: true });
    await rtl.click();
    await expect(rtl).toHaveAttribute('aria-pressed', 'true');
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
      await page.getByRole('group', { name: '阅读方式' }).getByRole('button', { name: '滚动', exact: true }).click();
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
      await page.getByRole('group', { name: '阅读方式' }).getByRole('button', { name: '分页', exact: true }).click();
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

test('narrow reader settings keep option labels and buttons inside the panel', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 568 });
  await installReaderRoutes(page);
  await page.goto('/reader/epub-resource');
  await visibleReadiumFrame(page);
  await revealReaderControls(page);
  await page.getByRole('button', { name: '阅读设置' }).click();
  const progress = page.getByRole('group', { name: '进度显示' });
  await expect(progress.getByRole('button', { name: '当前位置' })).toBeVisible();
  await expect.poll(() => progress.evaluate(group => {
    const bounds = group.getBoundingClientRect();
    return [...group.querySelectorAll('button span')].filter(label => {
      const rect = label.getBoundingClientRect();
      return label.scrollWidth > label.clientWidth || rect.left < bounds.left || rect.right > bounds.right;
    }).map(label => label.textContent);
  })).toEqual([]);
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

  const animation = page.getByRole('group', { name: '动画' });
  await expect(animation.getByRole('button', { name: '平移' })).toBeDisabled();
  await expect(animation.getByRole('button', { name: '关闭' })).toBeDisabled();

  const swipe = page.getByRole('checkbox', { name: /滑动翻页/ });
  await expect(swipe).toBeChecked();
  await expect(swipe).toBeDisabled();

  await page.getByRole('button', { name: '高级设置', exact: true }).click();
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
  const publisher = page.getByRole('checkbox', { name: /出版方样式/ });
  await expect(publisher).toBeEnabled();
  await expect(publisher).not.toBeChecked();
  await page.getByText('出版方样式', { exact: true }).click();
  await expect(publisher).toBeChecked();
  await expect(page.getByText('保留出版方行高', { exact: true })).toHaveCount(0);
  await expect(page.getByText('允许出版方颜色', { exact: true })).toHaveCount(0);
  await expect(page.getByText('允许出版方字体', { exact: true })).toHaveCount(0);
  await expect(page.locator('#reader-advanced-settings')).toHaveCSS('opacity', '1');
  const publisherLabel = page.getByText('出版方样式', { exact: true });
  await publisherLabel.scrollIntoViewIfNeeded();
  await expect(publisherLabel).toBeInViewport();
  const horizontal = await visibleReadiumFrame(page);
  await expect(horizontal.contentFrame().locator('html')).toHaveCSS('writing-mode', 'horizontal-tb');
  expect(await page.locator('html').getAttribute('data-test-package-reads')).toBe('1');
  expect(writes).toHaveLength(initialWrites);
  await page.screenshot({ path: 'test-results/reader-settings-publisher-master.png' });
});

test('reader night and black palettes reach the toolbar, panel and publication', async ({ page }, testInfo) => {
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
  await expect(shell).toHaveAttribute('data-reader-theme', 'night');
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

test('HTTP original download commits bounded chunks before EOF and a closed page restarts from zero', async ({ page, context, baseURL }) => {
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
        expect(route.request().headers().range).toBeUndefined();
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
  await page.getByRole('button', { name: '语速增加' }).click();
  await expect(page.getByText('1.1×', { exact: true })).toBeVisible();
  await expect(page.getByRole('combobox', { name: '音色' })).toBeVisible();
  await page.getByRole('button', { name: '关闭面板', exact: true }).click();
  await page.getByRole('button', { name: '开始朗读' }).click();
  const body = page.locator('body');
  await expect(body).toHaveAttribute('data-spoken', '第二章');
  await expect(body).toHaveAttribute('data-rate', /^1\.1/);
  await page.getByRole('button', { name: '返回详情页' }).click();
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

test('Readium speech is only started inside the reader', async ({ page }) => {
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
  await expect(page.getByRole('button', { name: '听书', exact: true })).toHaveCount(0);
  await read.click();
  await visibleReadiumFrame(page);
  await expect(page.locator('body')).not.toHaveAttribute('data-spoken');
  await revealReaderControls(page);
  await page.getByRole('button', { name: '开始朗读' }).click();
  await expect(page.locator('body')).toHaveAttribute('data-spoken', '第一章 Readium 验收');
});
