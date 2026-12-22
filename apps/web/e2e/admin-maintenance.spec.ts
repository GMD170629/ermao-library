import { expect, test, type Page } from '@playwright/test';
import { adminSession } from './fixtures/admin-session';

const at = '2026-12-16T12:00:00Z';
const source = {
  id: 'a', name: '文库 A', rootPath: '/books/fiction', enabled: true, organizationMode: 'FLAT',
  ignorePatterns: null, ignoreHidden: true, minFileSizeBytes: 10240, allowEmptyLibraryCleanup: false
};
const archive = {
  id: 'snapshot', name: 'snapshot.zip', filename: 'snapshot.zip', createdAt: at, sizeBytes: 5120, kind: 'manual',
  counts: { books: 5, libraries: 1 },
  compatibility: { status: 'compatible', problem: null, formatVersion: '5', databaseRevision: 'current',
    requiredFormatVersion: '5', requiredDatabaseRevision: 'current' }
};
const inventory = { libraries: 1, books: 5, resources: 6, shelves: 0, users: 1 };
const report = {
  id: archive.id, current: { ...inventory, books: 14 }, incoming: inventory,
  roots: [{ name: source.name, rootPath: source.rootPath, books: 5, readable: false }]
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
  test('maintenance tabs, source controls, bounded index repair and undo ' + locale, async ({ page }) => {
    const { main, button, link, dialog, fits } = await session(page, locale);
    let repaired = false;
    let undone = false;
    let scans = 0;
    let settingsReads = 0;
    await page.route('**/api/libraries', (route) => route.fulfill(ok({ libraries: [source] })));
    await page.route('**/api/system-settings/library-scan', async (route) => {
      settingsReads++;
      await route.fulfill(ok({ watchEnabled: true, intervalMinutes: 0 }));
    });
    await page.route('**/api/libraries/a/scan', async (route) => {
      scans++;
      await route.fulfill({ status: 202, ...ok({ libraryId: 'a', enqueued: true, taskId: 'scan-1', sourceNodeId: null }) });
    });
    await page.route('**/api/management/library/**', async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.endsWith('/index')) return route.fulfill(ok({ libraries: [{
        id: 'a', name: source.name, enabled: true, books: 5, ready: 6, files: 7, pending: 0, failed: 0, activeTasks: 0,
        scanState: 'SUCCEEDED', lastScan: at, scanTaskId: 'scan-1'
      }] }));
      if (url.pathname.endsWith('/index/check')) {
        expect(url.searchParams.get('libraryId')).toBe('a');
        return route.fulfill(ok({ checked: 5, staleIds: repaired ? [] : ['b'], nextAfter: null }));
      }
      if (url.pathname.endsWith('/index/repair')) {
        expect(route.request().postDataJSON()).toEqual({ libraryId: 'a', bookIds: ['b'] });
        repaired = true;
        return route.fulfill(ok({ repaired: 1 }));
      }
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
    await link(en ? 'Scanning and indexing · 文库 A' : '扫描与索引 · 文库 A').click();
    await expect(page).toHaveURL(/\/settings\/index\?libraryId=a$/);
    await expect(link(en ? 'Scanning and indexing' : '扫描与索引')).toHaveAttribute('aria-current', 'page');
    await expect(link(en ? 'View tasks' : '查看任务记录')).toHaveAttribute('href', /\/settings\/tasks\?libraryId=a/);
    await button(en ? 'Scan now' : '立即扫描').click();
    await expect.poll(() => scans).toBe(1);
    await button(en ? 'Check index' : '核对索引').click();
    await button(en ? 'Repair entries' : '修复异常项').click();
    expect(repaired).toBe(false);
    await dialog.getByRole('button', { name: en ? 'Confirm repair' : '确认修复' }).click();
    await expect(main.getByText(en ? 'Checked 5 entries, 0 issues' : '已核对 5 条，异常 0 条')).toBeVisible();
    await expect(main).toContainText(en ? 'File watching on · Scheduled scans off' : '实时监听已开启 · 定时扫描已关闭');
    await expect(main.getByRole('switch')).toHaveCount(0);
    expect(settingsReads).toBe(1);
    await link(en ? 'Adjust automatic scans' : '调整自动扫描').click();
    await expect(page).toHaveURL(/\/settings\/library\?tab=scan&from=index&libraryId=a$/);
    await expect(link(en ? 'Back to scanning and indexing' : '返回扫描与索引')).toHaveAttribute('href',
      '/settings/index?libraryId=a');
    const watch = main.getByRole('switch').first();
    await expect(watch).toBeChecked();
    await watch.click();
    await expect(link(en ? 'Automatic scanning' : '自动扫描')).toHaveAttribute('aria-current', 'page');
    await expect(watch).not.toBeChecked();
    expect(settingsReads).toBe(2);
    await fits();
    await link(en ? 'Back to scanning and indexing' : '返回扫描与索引').click();
    await expect(page).toHaveURL(/\/settings\/index\?libraryId=a$/);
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

  test('migration checks are scoped to one archive and an unsuccessful safety copy blocks restore ' + locale, async ({ page }) => {
    const { main, button, link, dialog, fits } = await session(page, locale);
    const writes: string[] = [];
    await page.route('**/api/backups**', async (route) => {
      const url = new URL(route.request().url());
      if (route.request().method() === 'GET') return route.fulfill(ok({ backups: [
        archive, { ...archive, id: 'other', filename: 'other.zip', name: 'other.zip' }
      ] }));
      writes.push(url.pathname);
      if (url.pathname.endsWith('/snapshot/preview')) return route.fulfill(ok(report));
      return route.fulfill({ status: 500, json: { ok: false, error: {
        message: '备份存储不足', params: { messageEn: 'Backup storage full' }
      } } });
    });
    await page.goto('/settings/backups');
    await expect(main.getByText('snapshot.zip', { exact: true })).toBeVisible();
    await fits();
    await link(en ? 'Migration preflight' : '迁移预检').first().click();
    await button(en ? 'Run preflight' : '开始预检').click();
    await expect(main.getByText(en ? 'Unreadable folder' : '目录不可读', { exact: true })).toBeVisible();
    await expect(main.getByRole('status')).toContainText(en ? 'Trial restore succeeded' : '试恢复成功');
    await expect(main.getByText('/books/fiction')).toBeVisible();
    await fits();
    await button(en ? 'Continue migration' : '继续迁移').click();
    const apply = dialog.getByRole('button', { name: en ? 'Replace and migrate' : '覆盖并迁移' });
    await expect(apply).toBeDisabled();
    await expect(dialog.getByRole('checkbox')).toBeChecked();
    await dialog.getByRole('textbox').fill('RESTORE');
    await apply.click();
    await expect(dialog.getByRole('alert')).toContainText(en ? 'Backup storage full' : '备份存储不足');
    expect(writes).toEqual(['/api/backups/snapshot/preview', '/api/backups']);
    await page.keyboard.press('Escape');
    await main.getByRole('button', { name: en ? 'Existing backups' : '已有备份', exact: true }).click();
    await page.getByRole('option', { name: 'other.zip' }).click();
    await expect(button(en ? 'Run preflight' : '开始预检')).toBeVisible();
    await expect(button(en ? 'Continue migration' : '继续迁移')).toHaveCount(0);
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

test('an ordinary reader cannot reach maintenance or request archives', async ({ page }) => {
  await adminSession(page, 'zh-CN', false);
  const reads: string[] = [];
  page.on('request', (req) => {
    if (/\/api\/(backups|management\/library|libraries)/.test(req.url())) reads.push(req.url());
  });
  await page.goto('/settings/migration?mode=import&archive=snapshot');
  await expect(page).toHaveURL(/\/forbidden/);
  expect(reads).toEqual([]);
});
