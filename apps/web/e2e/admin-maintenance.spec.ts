import { expect, test, type Page } from '@playwright/test';
import { adminSession } from './fixtures/admin-session';

const at = '2026-12-16T12:00:00Z';
const source = {
  id: 'a', name: '文库 A', rootPath: '/books/fiction', enabled: true, organizationMode: 'FLAT',
  ignorePatterns: null, ignoreHidden: true, minFileSizeBytes: 10240, allowEmptyLibraryCleanup: false
};
const ok = (data: unknown) => ({ json: { ok: true, data } });

async function session(page: Page, locale: string) {
  await adminSession(page, locale);
  const main = page.locator('main').first();
  const button = (name: string) => main.getByRole('button', { name, exact: true });
  const link = (name: string) => main.getByRole('link', { name, exact: true });
  const dialog = page.getByRole('dialog');
  const fits = async () => expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  return { main, button, link, dialog, fits };
}

for (const locale of ['zh-CN', 'en-US']) {
  const en = locale === 'en-US';
  test('maintenance tabs, source controls, undo ' + locale, async ({ page }) => {
    const { main, button, link, dialog, fits } = await session(page, locale);
    let undone = false;
    await page.route('**/api/libraries', (route) => route.fulfill(ok({ libraries: [source] })));
    await page.route('**/api/management/library/**', async (route) => {
      return route.fulfill(ok({
        total: 2, ownOnly: false, actions: ['MOVE_FILES', 'RENAME_FACET'], items: [{
          id: 'entry-1', actor: 'Test', action: 'MOVE_FILES', summary: '旧/读本.epub → 新/读本.epub', createdAt: at,
          moveId: 'move-1', expiresAt: null, status: 'closed', undoneAt: null
        }, {
          id: 'undo-1', actor: 'Test', action: 'RENAME_FACET', summary: '海明威', createdAt: at, moveId: null,
          expiresAt: '2036-01-01T00:00:00Z', status: undone ? 'undone' : 'available', undoneAt: undone ? at : null
        }]
      }));
    });
    await page.route('**/api/library/operations/undo-1/undo', async (route) => {
      expect(route.request().method()).toBe('POST');
      undone = true;
      await route.fulfill(ok({ restored: true, operation: { id: 'undo-1', status: 'UNDONE' } }));
    });
    await page.goto('/settings/library');
    await expect(main.getByText('/books/fiction', { exact: true })).toBeVisible();
    await expect(main.getByRole('switch')).toHaveAttribute('aria-checked', 'true');
    await fits();
    await expect(page).toHaveURL(/\/settings\/library$/);
    await page.goto('/settings/history');
    await expect(link(en ? 'Activity history' : '操作历史')).toHaveAttribute('aria-current', 'page');
    await expect(link(en ? 'Scans and imports' : '扫描与导入')).toBeVisible();
    await expect(link(en ? 'View move task' : '查看移动任务')).toHaveAttribute('href', /\/settings\/moves\?operationId=move-1/);
    await expect(main.getByText('旧/读本.epub → 新/读本.epub')).toBeVisible();
    await button(en ? 'Undo' : '撤销').click();
    await expect(dialog).toContainText('海明威');
    expect(undone).toBe(false);
    await dialog.getByRole('button', { name: en ? 'Confirm undo' : '确认撤销' }).click();
    await expect.poll(() => undone).toBeTruthy();
    await expect(button(en ? 'Undo' : '撤销')).toHaveCount(0);
    await fits();
  });

  test('trash selection, conflict and restoration ' + locale, async ({ page }) => {
    const { main, button, dialog, fits } = await session(page, locale);
    let attempts = 0;
    const books = ['a', 'b'].map((id) => ({ id, title: '星河 ' + id, author: null, libraryName: source.name, updatedAt: at }));
    await page.route('**/api/management/library/trash**', async (route) => {
      if (route.request().method() === 'POST') {
        expect(route.request().postDataJSON()).toEqual({ action: 'restore', bookIds: ['a', 'b'] });
        if (++attempts === 1) return route.fulfill({ status: 409, json: { ok: false, error: { code: 'TRASH_SELECTION_CHANGED' } } });
        return route.fulfill(ok({ changed: 2 }));
      }
      expect(new URL(route.request().url()).searchParams.get('libraryId')).toBe('a');
      return route.fulfill(ok(attempts < 2 ? { items: books, total: 2 } : { items: [], total: 0 }));
    });
    await page.goto('/settings/trash?libraryId=a');
    await expect(main.getByText('星河 a')).toBeVisible();
    await expect(main.getByRole('link', { name: en ? 'Book table' : '图书表格', exact: true })).toHaveAttribute('href', /\/settings\/table\?libraryId=a/);
    await main.getByRole('checkbox', { name: en ? /Select page/ : /全选本页/ }).check();
    await button(en ? 'Restore selected (2)' : '恢复已选 2 本').click();
    await expect(dialog).toContainText('星河 b');
    const confirm = dialog.getByRole('button', { name: en ? 'Confirm restore' : '确认恢复' });
    await confirm.click();
    await expect(dialog.getByRole('alert')).toContainText(en ? 'Selected books changed' : '所选图书已变化');
    await fits();
    await confirm.click();
    await expect(dialog).toHaveCount(0);
    await expect(main.getByText('星河 a')).toHaveCount(0);
    expect(attempts).toBe(2);
    await fits();
  });

}

test('a rejected toggle preserves the actual source state and shows a retryable error', async ({ page }) => {
  const { main } = await session(page, 'zh-CN');
  await page.route('**/api/libraries', (route) => route.fulfill(ok({ libraries: [source] })));
  let writes = 0;
  await page.route('**/api/libraries/a', async (route) => {
    writes++;
    expect(route.request().method()).toBe('PATCH');
    expect(route.request().postDataJSON()).toEqual({ enabled: false });
    await route.fulfill({ status: 409, json: { ok: false, error: { message: '书库状态已变化' } } });
  });
  await page.goto('/settings/library');
  const toggle = main.getByRole('switch');
  await toggle.click();
  await expect(main.getByRole('alert')).toHaveText('书库状态已变化');
  await expect(toggle).toHaveAttribute('aria-checked', 'true');
  await expect(toggle).toBeEnabled();
  await expect(page.getByText('书库已停用')).toHaveCount(0);
  expect(writes).toBe(1);
});

test('an ordinary reader cannot reach maintenance or request library data', async ({ page }) => {
  await adminSession(page, 'zh-CN', false);
  const reads: string[] = [];
  page.on('request', (req) => {
    if (/\/api\/(backups|management\/library|libraries)/.test(req.url())) reads.push(req.url());
  });
  await page.goto('/settings/history');
  await expect(page).toHaveURL(/\/forbidden/);
  expect(reads).toEqual([]);
});
