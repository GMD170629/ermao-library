import { expect, type Page } from '@playwright/test';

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

export async function installSpeechEngine(page: Page) {
  await page.addInitScript(() => {
    const queue: SpeechSynthesisUtterance[] = [];
    Object.defineProperties(window.speechSynthesis, {
      speak: { value(utterance: SpeechSynthesisUtterance) {
        queue.push(utterance);
        document.body.dataset.rate = String(utterance.rate);
        document.body.dataset.spoken = utterance.text;
        utterance.dispatchEvent(new SpeechSynthesisEvent('start', { utterance }));
      } },
      cancel: { value() { document.body.dataset.spoken = 'cancelled'; } }
    });
    window.addEventListener('finish-sentence', () => {
      const utterance = queue.shift();
      if (utterance) utterance.dispatchEvent(new SpeechSynthesisEvent('end', { utterance }));
    });
  });
}
