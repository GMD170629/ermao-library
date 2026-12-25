import { expect, test, type Page } from '@playwright/test';
import { adminSession } from './fixtures/admin-session';

const ok = (data: unknown) => ({ json: { ok: true, data } });
const library = { id: 'a', name: '文库 A', rootPath: '/media/books', enabled: true };
const base = '/api/management/library/';

function controls(page: Page) {
  const main = page.locator('main').first();
  return {
    main,
    link: (name: string) => main.getByRole('link', { name, exact: true }),
    button: (name: string) => main.getByRole('button', { name, exact: true }),
    fits: async () => expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  };
}

async function setup(page: Page, mobile: boolean, locale = 'zh-CN') {
  if (mobile) await page.setViewportSize({ width: 320, height: 800 });
  await adminSession(page, locale);
  return controls(page);
}

test('move history permits cancelling queued work', async ({ page, isMobile }) => {
  const { main, button, fits } = await setup(page, isMobile);
  const path = { source: '来信/飞鸟.epub', destination: '诗集/飞鸟.epub' };
  let cancelled = false;
  await page.route('**' + base + 'folders/moves**', (route) => {
    const request = route.request();
    const url = new URL(request.url());
    if (url.pathname.endsWith('/op/cancel')) {
      expect(request.method()).toBe('POST');
      expect(url.searchParams.get('libraryId')).toBe('a');
      cancelled = true;
      return route.fulfill(ok({ operationId: 'op' }));
    }
    expect(url.searchParams.get('operationId')).toBe('op');
    return route.fulfill(ok({
      items: [{ ...path, id: 'op', libraryId: 'a', libraryName: library.name, createdAtMs: Date.now(),
        status: cancelled ? 'CANCELLED' : 'QUEUED', cancelRequested: cancelled, errorCode: null }], hasMore: false
    }));
  });
  await page.goto('/settings/moves?operationId=op&libraryId=a');
  await button('取消移动').click();
  await button('确认取消').click();
  await expect(main.getByText('已取消', { exact: true })).toBeVisible();
  await expect(button('取消移动')).toHaveCount(0);
  await fits();
});

test('rules only save a loaded editor, report malformed preferences and respect existing recognition settings', async ({ page, isMobile }) => {
  const { main, button, link, fits } = await setup(page, isMobile);
  let ready = false;
  const writes: unknown[] = [];
  await page.route('**/api/system-settings/library-scan', async (route) => {
    if (!ready) return route.fulfill({ status: 503, json: { ok: false } });
    if (route.request().method() === 'PUT') writes.push(route.request().postDataJSON());
    return route.fulfill(ok({ intervalMinutes: writes.length ? 0 : 1440, watchEnabled: true }));
  });
  await page.route('**/api/system-settings', (route) => {
    expect(route.request().method()).toBe('GET');
    return route.fulfill(ok({ settings: { 'import.ignorePatterns': ['invalid'] } }));
  });
  await page.route('**/api/organize/policy', (route) => {
    expect(route.request().method()).toBe('GET');
    return route.fulfill(ok({ policy: {
      id: 'default', enabled: false, scheduleMode: 'MANUAL', intervalMinutes: 60, autoRunOnNew: false,
      autoRunOnNewSince: null, rules: { unrecognized: true, missingMetadata: true }, writeMetadataToFiles: false,
      preferLocalMetadata: true, localMetadataPriority: ['SIDECAR_OPF', 'EMBEDDED', 'PATH'],
      lastScheduledAt: null, nextRunAt: null, updatedAt: null
    } }));
  });
  await page.route('**/api/organize/candidates', (r) => r.fulfill(ok({ candidates: { total: 17 } })));
  await page.goto('/settings/library?tab=scan');
  await expect(page).toHaveURL(/\/settings\/library\?tab=scan$/);
  await expect(link('自动扫描')).toHaveAttribute('aria-current', 'page');
  const save = button('保存自动扫描设置');
  await expect(main.getByRole('alert')).toContainText('读取自动扫描设置失败');
  await expect(save).toHaveCount(0);
  ready = true;
  await button('重试').click();
  const toggle = main.getByRole('switch', { name: '定时扫描书库', exact: true });
  await expect(toggle).toBeChecked();
  expect(writes).toEqual([]);
  await toggle.click();
  await save.click();
  await expect.poll(() => writes).toEqual([{ intervalMinutes: 0, watchEnabled: true }]);
  await expect(save).toBeDisabled();
  await link('导入偏好').click();
  await expect(main.getByRole('alert')).toContainText('读取导入偏好失败');
  await expect(main.locator('textarea')).toHaveCount(0);
  await page.goto('/settings/recognition');
  await expect(page).toHaveURL(/\/settings\/recognition$/);
  await expect(button('保存设置')).toBeEnabled();
  await expect(main).toContainText('有 17 本图书可加入整理队列');
  await fits();
});

test('English task filters show complete labels and request the chosen page size and state', async ({ page, isMobile }) => {
  const { main, button, fits } = await setup(page, isMobile, 'en-US');
  const requests: URL[] = [];
  await page.route('**/api/library-import-tasks?**', (route) => {
    const url = new URL(route.request().url());
    requests.push(url);
    return route.fulfill(ok({
      tasks: [], queued: 0, running: 0, completed: 0, failed: 0, total: 0,
      page: 1, pageSize: Number(url.searchParams.get('pageSize')), totalPages: 1
    }));
  });
  await page.goto('/settings/tasks');
  const size = button('Number per page');
  const status = button('Filter by Status');
  await expect(size).toHaveText('10 items/page');
  await expect(status).toHaveText('All statuses');
  for (const select of [size, status]) {
    await expect.poll(() => select.locator('span').evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true);
  }
  await status.click();
  await page.getByRole('option', { name: 'Failed', exact: true }).click();
  await size.click();
  await page.getByRole('option', { name: '50 items/page', exact: true }).click();
  await expect.poll(() => requests.at(-1)?.searchParams.get('pageSize')).toBe('50');
  expect(requests.at(-1)?.searchParams.get('state')).toBe('FAILED');
  await expect(main.getByRole('searchbox', { name: 'Filter by keyword' })).toBeVisible();
  await fits();
});
