import { expect, test } from '@playwright/test';

for (const locale of ['zh-CN', 'en-US']) {
  test(`merged storage, confirmed cleanup and partial failure refresh (${locale})`, async ({ page }) => {
    const en = locale === 'en-US';
    const categories = ['program', 'database', 'images', 'cache', 'logs', 'updates', 'uploads', 'other'].map((id) => ({ id, sizeBytes: 1024, clearable: ['cache', 'logs', 'updates', 'uploads'].includes(id) }));
    let reads = 0;
    let libraryReads = 0;
    let clears = 0;
    let partialReads = 0;
    await page.context().addCookies([{ name: 'shuku_session', value: 'storage-session', domain: '127.0.0.1', path: '/' }]);
    await page.route('**/api/**', async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname === '/api/auth/me') {
        return route.fulfill({ json: { ok: true, data: { user: { id: 'storage-admin', account: 'storage@example.com', name: 'Storage admin', role: 'admin', locale }, authorization: { isAdmin: true, canManageSystem: true, authzVersion: 1 } } } });
      }
      if (url.pathname === '/api/management/library/storage') {
        libraryReads++;
        return route.fulfill({ json: { ok: true, data: [{ id: 'a', name: '文库 A', files: 2, sizeBytes: 65536,
          disk: { totalBytes: 102400, freeBytes: 8192 + clears * 1024 } }] } });
      }
      if (url.pathname === '/api/system/storage/cache') {
        clears++;
        categories[3].sizeBytes = 0;
        return route.fulfill({ json: { ok: true, data: { root: '/app/storage', sampledAt: '2026-12-23T05:00:00Z', categories: [categories[3]] } } });
      }
      if (url.pathname === '/api/system/storage/logs') {
        categories[4].sizeBytes = 512;
        return route.fulfill({ status: 400, json: { ok: false, error: { message: 'failed' } } });
      }
      if (url.pathname === '/api/system/storage') {
        const category = url.searchParams.get('category');
        if (category) partialReads++;
        else {
          expect(url.searchParams.get('refresh')).toBe(reads ? 'true' : null);
          reads++;
        }
        return route.fulfill({ json: { ok: true, data: { root: '/app/storage', sampledAt: '2026-12-23T05:00:00Z', categories: category ? categories.filter((row) => row.id === category) : categories } } });
      }
      return route.fulfill({ json: { ok: true, data: { shelves: [], settings: {}, libraries: [] } } });
    });
    await page.goto('/settings/storage');
    await expect(page).toHaveURL(/\/settings\/storage$/);
    const content = page.getByTestId('app-shell-content');
    await expect(content.getByRole('link', { name: en ? 'Storage' : '存储空间', exact: true })).toHaveAttribute('aria-current', 'page');
    await expect(content.getByText('文库 A')).toBeVisible();
    const system = content.getByRole('region', { name: en ? 'System storage and cleanup' : '系统目录与清理' });
    await expect(system.locator('li')).toHaveCount(8);
    await expect(content.getByRole('button', { name: en ? /^Clear / : /^清理 / })).toHaveCount(4);
    await expect(system.getByText(en ? /Last full scan/ : /上次完整统计/)).toBeVisible();
    await expect(system.locator('time')).toHaveAttribute('datetime', '2026-12-23T05:00:00Z');
    await page.screenshot({ path: test.info().outputPath('storage.png'), fullPage: true });
    const cache = system.locator('li').filter({ hasText: en ? 'Cache' : '缓存' });
    const dialog = page.getByRole('dialog');
    const apply = dialog.getByRole('button', { name: en ? 'Clear' : '清理', exact: true });
    await cache.getByRole('button').click();
    await expect(dialog).toContainText(en ? 'Cache' : '缓存');
    await dialog.getByRole('button', { name: en ? 'Cancel' : '取消' }).click();
    expect(clears).toBe(0);
    await cache.getByRole('button').click();
    await apply.click();
    await expect(content.getByText(en ? '9 KiB free' : '可用 9 KiB', { exact: true })).toBeVisible();
    expect(libraryReads).toBe(2);
    await expect(cache).toContainText('0 B');
    expect(clears).toBe(1);
    expect(reads).toBe(1);
    const logs = system.locator('li').filter({ hasText: en ? 'Log' : '日志' });
    await logs.getByRole('button').click();
    await apply.click();
    await expect(content.getByRole('alert')).toHaveText(en ? 'Cleanup failed; please retry' : '清理失败，请重试');
    await expect(logs).toContainText('512 B');
    expect(partialReads).toBe(1);
    await page.keyboard.press('Escape');
    await content.getByRole('button', { name: en ? 'Refresh' : '刷新', exact: true }).click();
    await expect.poll(() => reads).toBe(2);
    await expect.poll(() => libraryReads).toBe(3);
  });
}
