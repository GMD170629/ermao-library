import { readFile } from 'node:fs/promises';
import { chromium, expect, test, type BrowserContext, type Locator, type Page } from '@playwright/test';

export async function checkReaderImageSave(page: Page, save: Locator, filename: RegExp, size: [number, number]) {
  if (!test.info().project.use.isMobile) {
    const download = page.waitForEvent('download');
    await save.click();
    const image = await download;
    expect(image.suggestedFilename()).toMatch(filename);
    const png = await readFile(await image.path());
    expect(png.toString('ascii', 1, 4)).toBe('PNG');
    expect([png.readUInt32BE(16), png.readUInt32BE(20)]).toEqual(size);
    return image;
  }
  let downloads = 0;
  const downloaded = () => { downloads++; };
  page.on('download', downloaded);
  try {
    await save.click();
    const prompt = page.getByRole('dialog', { name: '保存图片' });
    await expect(prompt.getByText(/长按下方图片/)).toBeVisible();
    const image = prompt.getByRole('img', { name: '图片预览' });
    await expect(image).toBeVisible();
    await expect(image).toHaveJSProperty('naturalWidth', size[0]);
    await expect(image).toHaveJSProperty('naturalHeight', size[1]);
    await prompt.getByRole('button', { name: '关闭' }).click();
    await expect(prompt).toHaveCount(0);
    expect(downloads).toBe(0);
  } finally {
    page.off('download', downloaded);
  }
}

export async function withStandaloneReader(context: BrowserContext, baseURL: string | undefined,
  run: (app: BrowserContext, page: Page) => Promise<void>) {
  const app = await chromium.launchPersistentContext('', {
    channel: 'chrome', headless: true, baseURL, viewport: null, deviceScaleFactor: undefined, isMobile: false, hasTouch: true,
    ignoreDefaultArgs: ['about:blank'], args: ['--window-size=390,844', '--app=' + new URL('/manifest.webmanifest', baseURL).href]
  });
  try {
    await app.addCookies(await context.cookies());
    const page = app.pages()[0]!;
    expect(await page.evaluate(() => matchMedia('(display-mode: standalone)').matches)).toBe(true);
    await run(app, page);
  } finally {
    await app.close();
  }
}

export async function visibleReaderFrame(page: Page) {
  const shell = page.locator('[data-reader-shell="v3"]');
  await expect(shell).toBeVisible();
  await expect(shell.locator('[data-reader-error-code]')).toHaveCount(0);
  // Ready disables input interception before the opening cover finishes fading.
  // Evidence and reader interactions must wait until the cover is removed.
  await expect(page.locator('[data-reader-opening-cover]')).toHaveCount(0);
  const frame = shell.locator('iframe:visible').first();
  await expect(frame).toBeVisible();
  return frame;
}

export async function revealReaderControls(page: Page, appearanceLabel = '外观', tapHeight = 0.5): Promise<void> {
  const frame = await visibleReaderFrame(page);
  const appearance = page.getByRole('button', { name: appearanceLabel, exact: true });
  if (await appearance.isVisible()) return;
  const bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  await page.mouse.click(bounds.x + bounds.width / 2, bounds.y + bounds.height * tapHeight);
  await expect(appearance).toBeVisible();
}

export async function installSpeechEngine(page: Page, localVoice = false) {
  await page.addInitScript((voice) => {
    if (voice) {
      // Keep real utterances and browser events without requiring a machine voice in CI.
      Object.defineProperty(SpeechSynthesisUtterance.prototype, 'voice', { configurable: true, writable: true });
      Object.defineProperty(window.speechSynthesis, 'getVoices', { value: () => [
        { voiceURI: 'test-network', localService: false, default: true, lang: 'en' },
        { voiceURI: 'test-device', localService: true, default: false, lang: 'en' }
      ] });
    }
    const queue: SpeechSynthesisUtterance[] = [];
    Object.defineProperties(window.speechSynthesis, {
      speak: { value(utterance: SpeechSynthesisUtterance) {
        queue.push(utterance);
        document.body.dataset.rate = String(utterance.rate);
        document.body.dataset.spoken = utterance.text;
        if (voice) document.body.dataset.spokenVoice = utterance.voice?.voiceURI;
        utterance.dispatchEvent(new SpeechSynthesisEvent('start', { utterance }));
      } },
      cancel: { value() { document.body.dataset.spoken = 'cancelled'; } }
    });
    window.addEventListener('finish-sentence', () => {
      const utterance = queue.shift();
      if (utterance) utterance.dispatchEvent(new SpeechSynthesisEvent('end', { utterance }));
    });
  }, localVoice);
}

export async function checkSharedReadingControls(page: Page) {
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  await button('外观').click();
  await expect(page.locator('#reader-paper-light')).toBeVisible();
  await expect(page.getByRole('checkbox', { name: '沿左边缘滑动调亮度', exact: true })).toBeVisible();
  await button('阅读设置').click();
  const settings = page.locator('[data-reader-settings]').first();
  for (const name of ['状态栏信息', '自动阅读', '同步阅读设置', '操作设置']) {
    await expect(settings.getByRole('button', { name, exact: true })).toHaveCount(1);
  }
  await button('操作设置').click();
  await button('自定义操作').click();
  const actions = page.locator('[data-reader-actions]');
  await page.getByRole('button', { name: /^第 1 行，第 1 列/ }).click();
  await actions.getByRole('button', { name: '外观', exact: true }).click();
  await expect(page.getByRole('button', { name: /^第 1 行，第 1 列.*外观/ })).toBeVisible();
  await button('键盘').click();
  await button('添加快捷键').click();
  await page.keyboard.press('j');
  await actions.getByRole('button', { name: '目录', exact: true }).click();
  await button('返回操作设置').click();
  await button('返回阅读设置').click();
  await button('关闭面板').click();
  await page.mouse.click(195, 422);
  await expect(page.locator('[data-reader-controller="top-minimal"]')).toHaveAttribute('aria-hidden', 'true');
  await page.keyboard.press('j');
  await expect(button('关闭面板')).toBeVisible();
  await expect(page.locator('[data-reader-panel-trigger="toc"]:visible')).toHaveAttribute('aria-expanded', 'true');
}
