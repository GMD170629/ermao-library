import { adminSession } from './fixtures/admin-session';
import { expect, test, type Page } from '@playwright/test';
import { managementGroups } from '../features/management/navigation';

const base = '/api/management/library/';
const at = '2026-09-21T03:00:00Z';
const library = {
  id: 'a', name: '文库 A', enabled: true, mode: 'VOLUMES', books: 1, added: 1,
  formats: [{ format: 'CBZ', count: 3 }], lastScan: at, scanTaskId: 'scan-1', scanState: 'SUCCEEDED'
};

async function session(page: Page, locale: string, manager = true) {
  await adminSession(page, locale, manager);
  const reads: URL[] = [];
  await page.route('**/api/management/library/**', async (route) => {
    const url = new URL(route.request().url());
    const result = (data: unknown) => route.fulfill({ json: { ok: true, data } });
    reads.push(url);
    const issue = { id: 'job-1', title: '绘本合集', libraryName: library.name, at };
    switch (url.pathname.slice(base.length)) {
      case 'summary':
        return result([library]);
      case 'changes': {
        if (url.searchParams.get('kind') === 'scan') return result({ items: [], hasMore: false });
        const first = url.searchParams.get('page') === '1';
        const change = { ...issue, kind: 'added', author: null, id: first ? 'new' : 'old' };
        return result({ items: [change], hasMore: first });
      }
      case 'issue-counts':
        return result({ failed: 0, review: 1, unreadable: 0, author: 0, cover: 1 });
      case 'issues': {
        const kind = url.searchParams.get('kind');
        return result({ kind, items: [{ ...issue, id: kind === 'review' ? 'job-1' : 'book-1' }], hasMore: false });
      }
      case 'storage':
        return result([
          { id: 'a', name: library.name, files: 1, sizeBytes: 2048, disk: { totalBytes: 100, freeBytes: 9 } },
          { id: 'b', name: '文库 B', files: 0, sizeBytes: 0, disk: null }
        ]);
      default:
        return route.fulfill({ status: 404 });
    }
  });
  return reads;
}

test('an English admin session keeps its language while the system default is Chinese', async ({ page }) => {
  await session(page, 'en-US');
  await page.context().addCookies([{ name: 'shuku_locale', value: 'en-US', domain: '127.0.0.1', path: '/' }]);
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));
  const languages: string[] = [];
  await page.exposeFunction('recordLocale', (value: string) => languages.push(value));
  await page.addInitScript(() => {
    const observer = new MutationObserver(() => {
      if (document.documentElement.lang) Reflect.get(window, 'recordLocale')(document.documentElement.lang);
    });
    observer.observe(document, { attributes: true, subtree: true, attributeFilter: ['lang'] });
  });
  await page.route('**/api/app-config', (route) => route.fulfill({ json: { ok: true, data: { language: 'zh-CN' } } }));
  await page.goto('/settings/overview');
  await expect(page).toHaveURL(/\/settings\/overview$/);
  await expect(page.getByRole('heading', { name: 'Library breakdown' })).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('lang', 'en-US');
  expect(languages).not.toContain('zh-CN');
  expect(errors).toEqual([]);
});

for (const locale of ['zh-CN', 'en-US']) {
  test(`management overview navigation and scoped filters (${locale})`, async ({ page }) => {
    const en = locale === 'en-US';
    const reads = await session(page, locale);
    const main = page.locator('main').first();
    const button = (name: string) => main.getByRole('button', { name, exact: true });
    const link = (name: string) => main.getByRole('link', { name, exact: true });
    await page.goto('/settings/overview');
    await expect(main.getByRole('heading', { name: en ? 'Library breakdown' : '各书库概况' })).toBeVisible();
    await expect(main.locator('a[href="/settings/tasks?taskId=scan-1&libraryId=a"]')).toHaveCount(1);
    expect(reads.map((url) => url.pathname)).toEqual([base + 'summary']);
    await main.getByText(en ? 'Added in 7 days' : '近 7 天新增', { exact: true }).click();
    await expect(main.locator('li a[href^="/books/"]')).toHaveAttribute('href', '/books/new');
    await link(en ? 'Next Page' : '下一页').click();
    await expect(main.locator('li a[href^="/books/"]')).toHaveAttribute('href', '/books/old');
    await button(en ? 'Filter by library' : '筛选书库').click();
    await page.getByRole('option', { name: library.name }).click();
    await expect(main.locator('li a[href^="/books/"]')).toHaveAttribute('href', '/books/new');
    await button(en ? 'Change type' : '变化类型').click();
    await page.getByRole('option', { name: en ? 'Library scans' : '书库扫描' }).click();
    await expect(main.getByText(en ? 'No changes match these filters' : '当前范围内没有变化记录')).toBeVisible();
    expect(Object.fromEntries(reads.at(-1)!.searchParams)).toEqual({ kind: 'scan', libraryId: 'a', days: '7', page: '1' });
    const rects = await main.getByRole('button').evaluateAll((buttons) => buttons.map((button) => button.getBoundingClientRect().toJSON()));
    for (let i = 0; i < rects.length; i++) {
      for (const b of rects.slice(i + 1)) {
        const a = rects[i];
        expect(a.bottom <= b.top || a.top >= b.bottom || a.right <= b.left || a.left >= b.right).toBe(true);
      }
    }
    await link(en ? 'Open issues' : '待处理问题').click();
    await expect(main.locator('li a')).toHaveAttribute('href', '/settings/queue?jobId=job-1');
    await main.getByRole('link', { name: en ? /Missing Cover/ : /缺少封面/ }).click();
    await expect(main.locator('li a')).toHaveAttribute('href', '/books/book-1');
    await expect(link(en ? 'View in library' : '在书库中查看')).toHaveAttribute('href', /hasCover/);
    await main.getByRole('link', { name: en ? /Import failed/ : /导入失败/ }).click();
    await expect(main.getByText(en ? 'No issues in this category' : '此分类暂无待处理问题')).toBeVisible();
    expect(reads.some((url) => url.searchParams.get('kind') === 'import')).toBe(false);
    await link(en ? 'Storage' : '存储空间').click();
    await expect(main.getByText(en ? 'Disk capacity unavailable' : '无法读取磁盘容量')).toBeVisible();
    await expect(main.getByText(en ? 'Less than 10% free' : '剩余空间不足 10%')).toBeVisible();
    await expect(main.getByText('2 KiB')).toHaveCount(2);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  });
}

test('summary distinguishes errors, empty results and permissions revoked on refresh', async ({ page }) => {
  await session(page, 'zh-CN');
  let attempt = 0;
  await page.route('**/api/management/library/summary', (route) => {
    attempt++;
    if (attempt === 1) return route.fulfill({ status: 503 });
    if (attempt === 2) return route.fulfill({ json: { ok: true, data: [] } });
    return route.fulfill({ status: 403 });
  });
  await page.goto('/settings/overview');
  const main = page.locator('main').first();
  await expect(main.getByRole('alert')).toContainText('读取管理概览失败');
  await main.getByRole('button', { name: '重试', exact: true }).click();
  await expect(main.getByText('暂无可见书库')).toBeVisible();
  await expect(main.getByRole('link', { name: '管理书库来源' })).toHaveAttribute('href', '/settings/library');
  await main.getByRole('button', { name: '刷新', exact: true }).click();
  await expect(page).toHaveURL(/\/forbidden$/);
});

test('readers cannot open a management deep link or request its data', async ({ page }) => {
  const reads = await session(page, 'zh-CN', false);
  await page.goto('/settings/storage');
  await expect(page).toHaveURL(/\/forbidden$/);
  expect(reads).toHaveLength(0);
});

test('a failed issue opens the exact attempt and follows its replacement after retry', async ({ page }) => {
  await session(page, 'zh-CN');
  const issue = { id: 'failed-task', title: '同名.epub', libraryName: library.name, at };
  const ok = (data: unknown) => ({ json: { ok: true, data } });
  await page.route('**/api/management/library/issue-counts', (route) => route.fulfill(ok({
    failed: 1, review: 0, unreadable: 0, author: 0, cover: 0
  })));
  await page.route('**/api/management/library/issues?**', (route) => route.fulfill(ok({
    kind: 'import', items: [issue], hasMore: false
  })));
  const paths: string[] = [];
  await page.route('**/api/library-import-tasks**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    paths.push(path);
    if (path === '/api/library-import-tasks/failed-task/reimport' && route.request().method() === 'POST') {
      return route.fulfill({ status: 202, ...ok({ taskId: 'retry-task', libraryId: 'a', enqueued: true }) });
    }
    const failed = path.endsWith('/failed-task');
    return route.fulfill(ok({ task: {
      id: failed ? 'failed-task' : 'retry-task', libraryId: 'a', libraryName: library.name,
      sourceName: issue.title, sourceRelativePath: 'A/同名.epub', kind: 'IMPORT_BOOK',
      createdAt: at, state: failed ? 'FAILED' : 'SUCCEEDED', errorSummary: failed ? 'Bad archive' : null
    } }));
  });
  await page.goto('/settings/issues');
  const main = page.locator('main').first();
  await main.getByText(issue.title, { exact: true }).click();
  await expect(page).toHaveURL(/\/settings\/tasks\?taskId=failed-task$/);
  await expect(main.getByText('A/同名.epub')).toBeVisible();
  await expect(main.getByText('Bad archive')).toBeVisible();
  await main.getByRole('button', { name: '重新导入' }).click();
  await expect(page).toHaveURL(/\/settings\/tasks\?taskId=retry-task$/);
  await expect(main.getByText('图书导入完成')).toBeVisible();
  await expect(main.getByRole('button', { name: '重新导入' })).toHaveCount(0);
  expect(paths.filter((path) => path.endsWith('/reimport'))).toHaveLength(1);
  expect(paths).not.toContain('/api/library-import-tasks');
});

test('management shares the settings menu, keeps the active section visible and preserves task context', async ({ page, isMobile }) => {
  await session(page, 'zh-CN');
  if (!isMobile) await page.setViewportSize({ width: 1152, height: 720 });
  await page.goto('/settings');
  const main = page.getByTestId('app-shell-main');
  const nav = page.getByRole('navigation', { name: '设置分类' });
  async function openSettings() {
    if (isMobile) await page.getByRole('button', { name: '打开导航菜单' }).click();
    await expect(nav).toBeVisible();
  }
  await openSettings();
  const labels = await nav.locator('section[aria-label]').evaluateAll((sections) => sections.map((s) => s.getAttribute('aria-label')));
  expect(labels).toEqual(['用户设置', '图书管理', '系统设置', '系统维护']);
  await expect(nav.getByRole('region', { name: '用户设置' }).getByRole('link')).toHaveText(['个人信息', 'Kindle 推送', '自动化授权']);
  await expect(nav.getByRole('region', { name: '系统设置' }).getByRole('link')).toHaveText([
    '书库设置', '识别设置', '用户与权限', '网络与代理', '外部服务'
  ]);
  await expect(nav.getByRole('region', { name: '系统维护' }).getByRole('link')).toHaveText(['运行状态']);
  const management = nav.getByRole('region', { name: '图书管理' });
  await expect(management.getByRole('link')).toHaveText([
    '管理概览', '图书与文件', '元数据管理', '书库体检', '导入与整理', '任务与记录', '数据分析'
  ]);
  await expect(nav.getByRole('link', { name: /数据和系统|智能整理|空间管理|备份与恢复/ })).toHaveCount(0);
  await management.getByRole('link', { name: '管理概览' }).click();
  await expect(main.getByRole('heading', { name: '各书库概况' })).toBeVisible();
  await main.getByRole('link', { name: '存储空间' }).click();
  await expect(main.getByRole('heading', { name: '各书库存储占用' })).toBeVisible();
  await openSettings();
  await expect(management.getByRole('link', { name: '管理概览' })).toHaveAttribute('aria-current', 'page');
  await page.goto('/settings/trash');
  await expect(main.getByRole('link', { name: '回收站', exact: true })).toHaveAttribute('aria-current', 'page');
  await openSettings();
  const active = management.getByRole('link', { name: '图书与文件' });
  await expect(active).toHaveAttribute('aria-current', 'page');
  await expect(active).toBeInViewport();
  await page.goto('/settings/queue?runId=run-1&libraryId=a&jobId=job-2');
  await expect(page).toHaveURL(/\/settings\/queue\?runId=run-1&libraryId=a&jobId=job-2$/);
  await expect(main.getByRole('link', { name: '返回整理队列' })).toHaveAttribute('href',
    '/settings/queue?runId=run-1&libraryId=a');
});

test('readers see only account entries and cannot use retired storage or provider links', async ({ page, isMobile }) => {
  await session(page, 'zh-CN', false);
  const requests: string[] = [];
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname;
    if (/^\/api\/(management\/|system\/storage|metadata\/providers|backups|email-settings|automation\/settings|system-settings\/opds)/.test(path)) requests.push(path);
  });
  await page.goto('/settings');
  if (isMobile) await page.getByRole('button', { name: '打开导航菜单' }).click();
  const nav = page.getByRole('navigation', { name: '设置分类' });
  await expect(nav.getByRole('link', { name: '个人信息' })).toBeVisible();
  await expect(nav.getByRole('region', { name: /图书管理|系统设置|系统维护/ })).toHaveCount(0);
  for (const path of ['/settings/storage', '/settings/recognition?tab=providers', '/settings/health',
    '/settings/opds', '/settings/email?tab=smtp', '/settings/automation?tab=service', '/settings/logs']) {
    await page.goto(path);
    await expect(page).toHaveURL(/\/forbidden$/);
  }
  expect(requests).toEqual([]);
});

test('each management tab has a direct settings route', async ({ page }) => {
  await session(page, 'zh-CN');
  for (const group of managementGroups) {
    for (const { key, href } of group.tabs) {
      expect(href).toBe(`/settings/${key}`);
      const response = await page.request.get(href, { maxRedirects: 0 });
      expect(response.status(), href).toBe(200);
      await response.dispose();
    }
  }
});

test('retired management URLs and unknown settings sections do not redirect or load the overview', async ({ page }) => {
  await session(page, 'zh-CN');
  for (const path of ['/admin?page=storage', '/settings/management', '/settings/management?page=table', '/settings/unknown', '/settings/backups', '/settings/migration']) {
    const response = await page.request.get(path, { maxRedirects: 0 });
    expect(response.status(), path).toBe(404);
    expect(response.headers().location, path).toBeUndefined();
  }
});
