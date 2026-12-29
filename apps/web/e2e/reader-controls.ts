import { chromium, expect, type BrowserContext, type Page } from '@playwright/test';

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

export async function revealReaderControls(page: Page, appearanceLabel = '外观'): Promise<void> {
  const frame = await visibleReaderFrame(page);
  const appearance = page.getByRole('button', { name: appearanceLabel, exact: true });
  if (await appearance.isVisible()) return;
  const bounds = await frame.boundingBox();
  if (!bounds) throw new Error('READIUM_FRAME_BOUNDS_MISSING');
  await page.mouse.click(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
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
