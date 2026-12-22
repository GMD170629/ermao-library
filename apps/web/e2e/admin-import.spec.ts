import { expect, test, type Page } from '@playwright/test';
import { adminSession } from './fixtures/admin-session';

const ok = (data: unknown) => ({ json: { ok: true, data } });
const library = { id: 'a', name: '文库 A', rootPath: '/media/books', enabled: true };
const base = '/api/management/library/';
const date = '2026-11-07T12:00:00.000Z';
const file = { id: 'f', name: '飞鸟.epub', physicalKind: 'REGULAR_FILE', observedSizeBytes: 62 };
const directory = { id: 'd', name: '来信', physicalKind: 'DIRECTORY', observedSizeBytes: null };
const root = { path: '', upId: null, total: 1, items: [directory], canMove: true };
const leaf = { ...root, path: '来信', items: [file] };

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
  await page.route('**/api/libraries?purpose=upload', (r) => r.fulfill(ok({ libraries: [library] })));
  await page.route('**/api/libraries/tree?**', (r) => r.fulfill(ok({
    node: { path: library.rootPath, name: library.name, readable: true, children: [] }
  })));
  await page.route('**/api/transfers?pageSize=*', (r) => r.fulfill(ok({ items: [] })));
  await page.route('**' + base + 'folders?**', (r) => {
    const params = new URL(r.request().url()).searchParams;
    expect(params.get('libraryId')).toBe('a');
    return r.fulfill(ok(params.get('parentId') === 'd' ? leaf : root));
  });
  return controls(page);
}

test('transfer requires an explicit enabled library and keeps the active upload when navigating', async ({ page, isMobile }) => {
  const { main, button, link, fits } = await setup(page, isMobile);
  await page.addInitScript(() => sessionStorage.setItem('ermao-wifi-session', '{'));
  let release = () => {};
  const pending = new Promise<void>((resolve) => { release = resolve; });
  let started = 0;
  await page.route('**/api/books/import', async (route) => {
    const request = route.request();
    expect(request.method()).toBe('POST');
    expect(request.postData()).toContain(library.rootPath);
    expect(request.postData()).toContain('bird.txt');
    started++;
    await pending;
    return route.fulfill(ok({ transferId: 't1', saved: 1, results: [{ file: 'bird.txt', sourcePath: 'bird.txt', sizeBytes: 4 }] }));
  });
  await page.goto('/settings/import');
  await expect(button('选择文件')).toBeDisabled();
  await button('链接下载').click();
  await expect(main.locator('textarea')).toBeVisible();
  await button('本机上传').click();
  await main.locator('.directoryPicker label button').click();
  await button(library.name).click();
  await expect(button('选择文件')).toBeEnabled();
  await expect(main.locator('input[webkitdirectory]')).toHaveCount(1);
  await fits();
  await main.locator('input[type="file"]:not([webkitdirectory])').setInputFiles({
    name: 'bird.txt', mimeType: 'text/plain', buffer: Buffer.from('Bird')
  });
  await expect.poll(() => started).toBe(1);
  const notice = main.getByText('文件正在上传，请保持当前管理页面打开。');
  await expect(notice).toBeVisible();
  try {
    await link('目录整理').click();
    await expect(link('来信')).toBeVisible();
    await expect(notice).toBeVisible();
  } finally {
    release();
  }
  await expect(notice).toBeHidden();
  expect(started).toBe(1);
});

test('move requires an accepted preview, pins plan and permits cancelling only queued work', async ({ page, isMobile }) => {
  const { main, button, link, fits } = await setup(page, isMobile);
  const path = { source: '来信/飞鸟.epub', destination: '诗集/飞鸟.epub' };
  const writes: unknown[] = [];
  let cancelled = false;
  await page.route('**' + base + 'folders/preview', (route) => {
    const payload = route.request().postDataJSON();
    if (payload.destination === '冲突/飞鸟.epub') return route.fulfill({
      status: 409, json: { ok: false, error: { code: 'DESTINATION_EXISTS', message: 'conflict' } }
    });
    expect(payload).toEqual({ libraryId: 'a', nodeId: 'f', destination: path.destination });
    return route.fulfill(ok({ paths: [path], directories: ['诗集'], planId: 'plan', books: 1, files: 1, sizeBytes: 62, expiresAtMs: Date.now() + 900000 }));
  });
  await page.route('**' + base + 'folders/moves**', (route) => {
    const request = route.request();
    const url = new URL(request.url());
    if (url.pathname.endsWith('/op/cancel')) {
      expect(request.method()).toBe('POST');
      expect(url.searchParams.get('libraryId')).toBe('a');
      cancelled = true;
      return route.fulfill(ok({ operationId: 'op' }));
    }
    if (request.method() === 'POST') {
      writes.push(request.postDataJSON());
      return route.fulfill(ok({ operationId: 'op' }));
    }
    expect(url.searchParams.get('operationId')).toBe('op');
    return route.fulfill(ok({
      items: [{ ...path, id: 'op', libraryId: 'a', libraryName: library.name, createdAtMs: Date.now(),
        status: cancelled ? 'CANCELLED' : 'QUEUED', cancelRequested: cancelled, errorCode: null }], hasMore: false
    }));
  });
  await page.goto('/settings/folders');
  await link('来信').click();
  await expect(link('上一级')).toHaveAttribute('href', '/settings/folders?libraryId=a');
  await button('移动或重命名「飞鸟.epub」').click();
  await expect(button('预览移动')).toBeDisabled();
  await main.getByLabel('目标目录', { exact: true }).fill('../冲突');
  await expect(main.getByRole('alert')).toContainText('相对路径');
  await expect(button('预览移动')).toBeDisabled();
  await main.getByLabel('目标目录', { exact: true }).fill('冲突');
  await button('预览移动').click();
  await expect(main.getByRole('alert')).toContainText('存在同名文件或目录');
  await main.getByLabel('目标目录', { exact: true }).fill('诗集');
  await expect(main.getByRole('alert')).toHaveCount(0);
  await button('预览移动').click();
  await expect(main.getByRole('dialog')).toContainText(path.destination);
  await button('修改路径').click();
  await expect(main.getByLabel('目标目录', { exact: true })).toHaveValue('诗集');
  await button('预览移动').click();
  await expect(button('确认并提交')).toBeVisible();
  expect(writes).toEqual([]);
  await fits();
  await button('确认并提交').click();
  await button('取消移动').click();
  expect(writes).toEqual([{ libraryId: 'a', planId: 'plan' }]);
  await button('确认取消').click();
  await expect(main.getByText('已取消', { exact: true })).toBeVisible();
  await expect(button('取消移动')).toHaveCount(0);
  await fits();
});

test('select across pages, require a provider and keep batch scope after reading the result', async ({ page, isMobile }) => {
  const { main, button, link, fits } = await setup(page, isMobile);
  const books = ['旧书小札', '湖畔一日'].map((title, index) => ({ id: 'b' + (index + 1), title, author: '未知作者' }));
  const writes: unknown[] = [];
  let enabled = false;
  await page.route('**/api/metadata/providers', (r) => r.fulfill(ok({
    providers: [{ id: 'bangumi', name: 'Bangumi', priority: 1, enabled }]
  })));
  await page.route('**' + base + 'organize**', (route) => {
    const request = route.request();
    if (request.method() === 'POST') {
      writes.push(request.postDataJSON());
      return route.fulfill({ status: 202, ...ok({ runId: 'batch', queued: 2 }) });
    }
    const params = new URL(request.url()).searchParams;
    expect(params.get('mode')).toBe('rules');
    expect(params.get('libraryId')).toBe('a');
    const book = books[Number(params.get('page')) - 1];
    return route.fulfill(ok({
      total: 21, items: [{ ...book, author: null, libraryName: library.name, unrecognized: true, missingMetadata: true }]
    }));
  });
  await page.route('**/api/organize/jobs?**', (route) => {
    const params = new URL(route.request().url()).searchParams;
    expect(params.get('runId')).toBe('batch');
    expect(params.get('libraryId')).toBe('a');
    return route.fulfill(ok({
      jobs: books.map((book, index) => ({
        id: 'j' + (index + 1), trigger: 'MANUAL', statusCategory: 'SUCCESS', issueCodes: [], reasonCodes: ['MANUAL_SELECTED'],
        metadataSources: ['bangumi'], createdAt: date, updatedAt: date, book
      })),
      page: 1, total: 2, pageSize: 20, totalPages: 1, providerNames: { bangumi: 'Bangumi' },
      statusCounts: { SUCCESS: 2, FAILED: 0, WAITING: 0, RECOGNIZING: 0 }
    }));
  });
  await page.route('**/api/organize/jobs/j1', (r) => r.fulfill(ok({ job: {
    id: 'j1', statusCategory: 'SUCCESS', summary: null, updatedAt: date, metadataLookupError: null, errorSummary: null,
    metadataSources: ['bangumi'], book: { ...books[0], author: null, addedAt: null, description: null,
      coverStatus: 'MISSING', coverUrl: '', metadataQuality: 0, resources: [] }
  } })));
  await page.goto('/settings/organize?libraryId=a');
  await main.getByRole('checkbox', { name: '选择《旧书小札》' }).check();
  await link('下一页').click();
  await main.getByRole('checkbox', { name: '选择《湖畔一日》' }).check();
  await button('整理所选 2 本').click();
  const dialog = main.getByRole('dialog');
  await expect(dialog).toContainText('请先启用元数据来源');
  await expect(button('加入整理队列')).toBeDisabled();
  expect(writes).toEqual([]);
  enabled = true;
  await dialog.getByRole('button', { name: '刷新' }).click();
  await expect(dialog).toContainText('Bangumi');
  await fits();
  await button('加入整理队列').click();
  await expect(link('查看全部整理记录')).toBeVisible();
  expect(writes).toEqual([{ bookIds: ['b1', 'b2'] }]);
  const first = main.getByRole('button', { name: /旧书小札/ });
  await expect(first).toBeVisible();
  await fits();
  await first.click();
  await expect(page).toHaveURL(/jobId=j1/);
  await expect(main.getByRole('heading', { name: '旧书小札', exact: true })).toBeVisible();
  await expect(link('返回整理队列')).toHaveAttribute('href', /runId=batch/);
  await fits();
  await link('返回整理队列').click();
  await expect(first).toBeVisible();
  expect(writes).toHaveLength(1);
});

test('subfolder scan needs confirmation and follows the retry to its new task', async ({ page, isMobile }) => {
  const { main, link, button, fits } = await setup(page, isMobile);
  const writes: string[] = [];
  const task = { kind: 'CONTINUE_SOURCE', libraryId: 'a', libraryName: library.name, sourceRelativePath: '来信', createdAt: date };
  const first = { ...task, id: 'task01', state: 'FAILED', errorSummary: '目录暂不可用' };
  const second = { ...task, id: 'task02', state: 'SUCCEEDED' };
  for (const [url, data] of [
    ['source-nodes/d/continue', first],
    ['library-import-tasks/task01/reimport', second]
  ] as const) {
    await page.route('**/api/' + url, (route) => {
      expect(route.request().method()).toBe('POST');
      writes.push(url);
      return route.fulfill(ok({ taskId: data.id, libraryId: 'a', sourceNodeId: 'd', enqueued: true }));
    });
    await page.route('**/api/library-import-tasks/' + data.id, (r) => r.fulfill(ok({ task: data })));
  }
  await page.route('**/api/libraries/a/import-tasks?**', (r) => r.fulfill(ok({
    tasks: [second], queued: 0, running: 0, completed: 1, failed: 0, page: 1, total: 1, pageSize: 10, totalPages: 1
  })));
  await page.goto('/settings/folders?libraryId=a&parentId=d');
  await button('扫描此目录').click();
  await expect(main.getByRole('dialog')).toContainText('请先确认挂载正常');
  expect(writes).toEqual([]);
  await button('提交扫描').click();
  await expect(main).toContainText('目录暂不可用');
  expect(writes).toEqual(['source-nodes/d/continue']);
  await fits();
  await button('重新导入').click();
  await expect(page).toHaveURL(/taskId=task02/);
  await expect(button('重新导入')).toHaveCount(0);
  expect(writes).toEqual(['source-nodes/d/continue', 'library-import-tasks/task01/reimport']);
  await link('全部导入任务').click();
  await expect(link('查看详情 · 来信')).toHaveAttribute('href', /taskId=task02/);
  await expect(page).toHaveURL(/libraryId=a/);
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
  await expect(link('查看推荐图书')).toHaveAttribute('href', '/settings/organize');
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

test('received names stay visible with their current location after a folder move', async ({ page, isMobile }) => {
  const { main, button, fits } = await setup(page, isMobile);
  const item = {
    id: 'upload', libraryId: 'a', libraryName: library.name, targetDirectory: '收件箱',
    origin: 'WEB', displayName: '手记', transferStatus: 'PUBLISHED', importStatus: 'SUCCEEDED',
    totalBytes: 17, transferredBytes: 17, fileCount: 1, errorCode: null, sessionId: null
  };
  const received = {
    originalPath: '手记/来信.txt', relativePath: '随笔/旧信.txt', publicationStatus: 'PUBLISHED',
    sizeBytes: 17, scanTaskId: 'scan', scanStatus: 'SUCCEEDED', importStatus: 'SUCCEEDED',
    bookIds: ['b1'], errorCode: null
  };
  await page.route('**/api/transfers?pageSize=*', (r) => r.fulfill(ok({ items: [item] })));
  await page.route('**/api/transfers/upload', (r) => r.fulfill(ok({ ...item, files: [received], bookTitles: { b1: '来信' } })));
  await page.goto('/settings/import');
  await button('手记').click();
  const dialog = main.getByRole('dialog');
  await expect(dialog).toContainText('接收时的保存位置');
  await expect(dialog).toContainText('收件箱');
  await expect(dialog).toContainText('来信.txt');
  await expect(dialog).toContainText('随笔/旧信.txt');
  await expect(dialog.getByRole('link', { name: /查看图书/ })).toHaveAttribute('href', /books\/b1/);
  await fits();
});
