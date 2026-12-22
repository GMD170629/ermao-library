import { expect, test, type Page, type Route } from '@playwright/test';

type RequestCounts = Record<string, number>;

const organizeJobs = {
  jobs: [],
  books: [],
  page: 1,
  pageSize: 20,
  total: 0,
  totalPages: 1,
  statusCounts: { SUCCESS: 0, FAILED: 0, RECOGNIZING: 0, WAITING: 0 },
  providerNames: {}
};

async function mockSettingsApi(page: Page, locale: 'zh-CN' | 'en-US' = 'zh-CN') {
  const counts: RequestCounts = {};
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const pathname = url.pathname;
    counts[pathname] = (counts[pathname] ?? 0) + 1;
    const methodPath = `${route.request().method()} ${pathname}`;
    counts[methodPath] = (counts[methodPath] ?? 0) + 1;

    if (pathname.endsWith('/api/auth/me')) {
      await route.fulfill({
        json: {
          ok: true,
          data: {
            user: { id: 'settings-user', account: 'settings@example.com', name: 'Settings user', role: 'admin', locale },
            authorization: { isAdmin: true, canManageSystem: true, authzVersion: 1 }
          }
        }
      });
      return;
    }
    if (pathname.endsWith('/api/shelves') || pathname.endsWith('/api/shelves/navigation')) {
      await route.fulfill({ json: { ok: true, data: { shelves: [] } } });
      return;
    }
    if (pathname.endsWith('/api/organize/jobs')) {
      await route.fulfill({ json: { ok: true, data: organizeJobs } });
      return;
    }
    if (pathname.endsWith('/api/metadata/providers')) {
      await route.fulfill({ json: { ok: true, data: { providers: [], pipelines: [] } } });
      return;
    }
    if (pathname.endsWith('/api/library/facets')) {
      await route.fulfill({ json: { ok: true, data: { facets: [], page: 1, pageSize: 20, total: 0, totalPages: 1 } } });
      return;
    }
    if (pathname.endsWith('/api/organize/policy')) {
      await route.fulfill({
        json: {
          ok: true,
          data: {
            policy: {
              id: 'default', enabled: false, scheduleMode: 'MANUAL', intervalMinutes: 60, autoRunOnNew: false,
              autoRunOnNewSince: null, rules: { unrecognized: true, missingMetadata: true }, writeMetadataToFiles: false,
              preferLocalMetadata: true, localMetadataPriority: ['SIDECAR_OPF', 'EMBEDDED', 'PATH'],
              lastScheduledAt: null, nextRunAt: null, updatedAt: null
            }
          }
        }
      });
      return;
    }
    if (pathname.endsWith('/api/organize/candidates')) {
      await route.fulfill({ json: { ok: true, data: { candidates: { total: 0 } } } });
      return;
    }
    if (pathname.endsWith('/api/kindle-settings')) {
      await route.fulfill({ json: { ok: true, data: { kindle: { email: '' }, smtp: { configured: false, fromEmail: '' } } } });
      return;
    }
    if (pathname.endsWith('/api/email-settings')) {
      await route.fulfill({
        json: {
          ok: true,
          data: {
            smtp: { host: '', port: 587, security: 'starttls', username: '', fromEmail: '', fromName: '', maxAttachmentMb: null, passwordConfigured: false },
            kindle: { email: '' }
          }
        }
      });
      return;
    }
    if (pathname.endsWith('/api/kindle-send-tasks')) {
      await route.fulfill({ json: { ok: true, data: { tasks: [], total: 0 } } });
      return;
    }
    if (pathname.endsWith('/api/library-import-tasks')) {
      await route.fulfill({ json: { ok: true, data: { tasks: [], completed: 0, failed: 0, page: 1, pageSize: 10, total: 0, totalPages: 1 } } });
      return;
    }
    if (pathname.endsWith('/api/libraries/tree')) {
      const requestedPath = url.searchParams.get('path');
      await route.fulfill({ json: { ok: true, data: { node: requestedPath === '/library' ? { name: 'library', path: '/library', readable: true, children: [] } : { name: '/', path: '/', readable: true, children: [{ name: 'library', path: '/library', readable: true }] } } } });
      return;
    }
    if (pathname.endsWith('/api/libraries')) {
      await route.fulfill({ json: { ok: true, data: { libraries: [{ id: 'library-1', name: '主书库', rootPath: '/library', enabled: true, organizationMode: 'FLAT', ignoreHidden: true, minFileSizeBytes: 10240, allowEmptyLibraryCleanup: false }] } } });
      return;
    }
    if (pathname.endsWith('/api/system-settings')) {
      await route.fulfill({ json: { ok: true, data: { settings: {} } } });
      return;
    }
    await route.fulfill({ json: { ok: true, data: {} } });
  });
  return counts;
}

function requestCount(counts: RequestCounts, pathname: string) {
  return counts[pathname] ?? 0;
}

test('recognition settings save only writable policy fields and retain saved values', async ({ page }) => {
  let writablePolicy = {
    enabled: false, scheduleMode: 'MANUAL', intervalMinutes: 60, autoRunOnNew: false,
    rules: { unrecognized: true, missingMetadata: true }, writeMetadataToFiles: false,
    preferLocalMetadata: true, localMetadataPriority: ['SIDECAR_OPF', 'EMBEDDED', 'PATH']
  };
  const submitted: unknown[] = [];
  await page.route('**/api/organize/policy', async (route) => {
    if (route.request().method() === 'PUT') {
      submitted.push(route.request().postDataJSON());
      writablePolicy = {
        enabled: true, scheduleMode: 'INTERVAL', intervalMinutes: 1440, autoRunOnNew: true,
        rules: { unrecognized: false, missingMetadata: true }, writeMetadataToFiles: true,
        preferLocalMetadata: false, localMetadataPriority: ['EMBEDDED', 'SIDECAR_OPF', 'PATH']
      };
    }
    await route.fulfill({ json: { ok: true, data: { policy: {
      ...writablePolicy, id: 'default', autoRunOnNewSince: '2026-09-10T00:00:00Z',
      lastScheduledAt: '2026-09-10T00:00:00Z', nextRunAt: '2026-09-11T00:00:00Z',
      updatedAt: '2026-09-10T00:00:00Z'
    } } } });
  });
  await page.goto('/settings/recognition?tab=recognition');
  await page.getByRole('switch', { name: '定时执行识别', exact: true }).click();
  await page.getByRole('button', { name: '识别任务执行间隔', exact: true }).click();
  await page.getByRole('option', { name: '每天', exact: true }).click();
  await page.getByRole('switch', { name: '新增后自动执行', exact: true }).click();
  await page.getByRole('switch', { name: '元数据变化自动保存到旁车 OPF', exact: true }).click();
  await page.getByRole('switch', { name: '本地元数据优先', exact: true }).click();
  await page.getByRole('checkbox', { name: '尚未识别的读物', exact: true }).uncheck();
  await page.getByRole('button', { name: '下移OPF 文件', exact: true }).click();
  await page.getByRole('button', { name: '保存设置', exact: true }).click();
  await expect.poll(() => submitted.length).toBe(1);
  expect(submitted[0]).toEqual(writablePolicy);
  await expect(page.getByText('识别设置已保存', { exact: true })).toBeVisible();

  await page.reload();
  await expect(page.getByRole('switch', { name: '定时执行识别', exact: true })).toBeEnabled();
  await expect(page.getByRole('switch', { name: '定时执行识别', exact: true })).toBeChecked();
  await expect(page.getByRole('button', { name: '识别任务执行间隔', exact: true })).toContainText('每天');
  await expect(page.getByRole('checkbox', { name: '尚未识别的读物', exact: true })).not.toBeChecked();
  await page.getByRole('button', { name: '保存设置', exact: true }).click();
  await expect.poll(() => submitted.length).toBe(2);
  expect(submitted[1]).toEqual(writablePolicy);
});

test.beforeEach(async ({ context, page }) => {
  await context.addCookies([{ name: 'shuku_session', value: 'settings-session', domain: '127.0.0.1', path: '/' }]);
  await context.addInitScript(() => localStorage.setItem('shuku:pwa:install-dismissed:settings-user', '1'));
  await mockSettingsApi(page);
});

for (const scenario of [
  { name: 'retains stored password', password: '', clear: false },
  { name: 'omits whitespace password', password: '   ', clear: false },
  { name: 'preserves replacement password', password: '  replacement-secret  ', clear: false },
  { name: 'clears stored password explicitly', password: '', clear: true }
]) {
  test(`SMTP test and save submit writable fields only: ${scenario.name}`, async ({ page }) => {
    const writable = {
      host: 'smtp.example.com', port: 587, security: 'starttls', username: 'sender',
      fromEmail: 'sender@example.com', fromName: 'Sender', maxAttachmentMb: 25
    };
    const settings = { smtp: { ...writable, passwordConfigured: true }, kindle: { email: '' } };
    const tested: unknown[] = [];
    const saved: unknown[] = [];
    await page.route('**/api/email-settings', async (route) => {
      if (route.request().method() === 'PUT') saved.push(route.request().postDataJSON());
      await route.fulfill({ json: { ok: true, data: settings } });
    });
    await page.route('**/api/email-settings/smtp-test', async (route) => {
      expect(route.request().method()).toBe('POST');
      tested.push(route.request().postDataJSON());
      await route.fulfill({ json: { ok: true, data: { connected: true, message: 'SMTP connection verified' } } });
    });
    await page.goto('/settings/email?tab=smtp');
    await expect(page).toHaveURL(/\/settings\/services\?tab=smtp$/);
    await expect(page.getByLabel('SMTP 主机', { exact: true })).toHaveValue(writable.host);
    await page.getByLabel('SMTP 密码', { exact: true }).fill(scenario.password);
    if (scenario.clear) await page.getByRole('button', { name: '保存时清除 SMTP 密码', exact: true }).click();
    // Test the current unsaved form, rather than the values returned by GET.
    await page.getByLabel('SMTP 主机', { exact: true }).fill('edited.example.com');
    const expected = {
      smtp: {
        ...writable, host: 'edited.example.com',
        ...(scenario.password.trim() ? { password: scenario.password } : {})
      },
      clearSmtpPassword: scenario.clear
    };
    await page.getByRole('button', { name: '测试连接', exact: true }).click();
    await expect(page.getByText('SMTP 测试成功', { exact: true })).toBeVisible();
    expect(tested).toEqual([expected]);
    expect(saved).toEqual([]);
    await page.getByRole('button', { name: '保存 SMTP', exact: true }).click();
    await expect(page.getByText('SMTP 设置已保存', { exact: true })).toBeVisible();
    expect(saved).toEqual([expected]);
  });
}

test('SMTP test displays connection failure and allows retry', async ({ page }) => {
  let attempts = 0;
  await page.route('**/api/email-settings/smtp-test', async (route) => {
    attempts += 1;
    await route.fulfill({ status: 400, json: { ok: false, error: { message: 'SMTP authentication failed' } } });
  });
  await page.goto('/settings/email?tab=smtp');
  await expect(page.getByLabel('SMTP 主机', { exact: true })).toBeEnabled();
  const testButton = page.getByRole('button', { name: '测试连接', exact: true });
  await testButton.click();
  await expect(page.getByText('SMTP 测试失败', { exact: true })).toBeVisible();
  await expect(page.getByText('SMTP authentication failed', { exact: true })).toBeVisible();
  await expect(testButton).toBeEnabled();
  await testButton.click();
  await expect.poll(() => attempts).toBe(2);
});

for (const locale of ['zh-CN', 'en-US'] as const) {
  test(`system health groups internal paths and keeps imports separate (${locale})`, async ({ page }) => {
    await mockSettingsApi(page, locale);
    const zh = locale === 'zh-CN';
    let round = 0;
    function snapshot(done: boolean) {
      const failed = round === 1;
      const items = [
        { id: 'system-directories', labelCode: 'health.item.systemDirectories', group: 'storage',
          status: !done ? 'running' : failed ? 'error' : 'ok',
          messageCode: !done ? 'health.running' : failed ? 'health.systemDirectories.failed' : 'health.systemDirectories.ok',
          details: done && failed ? { failures: [
            { path: '/indexes', messageCode: 'health.directory.missing' },
            { path: '/backups', messageCode: 'health.directory.notWritable' }
          ] } : {} },
        ...['小说', ''].map((name, index) => ({
          id: 'library:' + index, labelCode: 'health.item.importFolder', group: 'storage',
          options: { name, path: '/books/' + index }, details: {}
        })),
        { id: 'config:providers', labelCode: 'health.item.providers', group: 'configuration', details: {} }
      ].map((item) => ({
        status: done ? 'ok' : 'pending',
        messageCode: done ? (item.group === 'storage' ? 'health.directory.ok' : 'health.providers.ok') : 'health.pending',
        ...item
      }));
      return {
        runId: String(round), version: done ? 10 : 1, status: done ? (failed ? 'error' : 'completed') : 'running',
        startedAt: Date.now(), finishedAt: done ? Date.now() : null, items,
        groups: ['storage', 'configuration'].map(id => ({ id, labelCode: 'health.group.' + id })),
        summary: { total: 4, completed: done ? 4 : 0, ok: done ? (failed ? 3 : 4) : 0, error: done && failed ? 1 : 0, skipped: 0, warning: 0 }
      };
    }
    await page.route('**/api/system/health/runs', route => {
      round += 1;
      return route.fulfill({ json: { ok: true, data: { run: snapshot(false) } } });
    });
    await page.route('**/api/system/health/runs/*/events?*', route => route.fulfill({
      contentType: 'text/event-stream',
      body: 'event: run.completed\ndata: ' + JSON.stringify({ run: snapshot(true) }) + '\n\n'
    }));
    await page.goto('/settings/health');
    const button = page.getByRole('button', { name: zh ? '运行健康检查' : 'Run health check' });
    await button.click();
    await expect(page.getByText(zh ? '系统目录异常数量：2' : 'System directories with errors: 2')).toBeVisible();
    await expect(page.locator('article')).toHaveCount(4);
    await expect(page.getByRole('heading', { name: zh ? '元数据数据源' : 'Metadata Providers' })).toBeVisible();
    for (const name of ['小说', '/books/1']) {
      await expect(page.getByRole('heading', { name: (zh ? '导入目录：' : 'Import directory: ') + name })).toBeVisible();
    }
    await page.locator('article summary').click();
    await expect(page.locator('article li')).toHaveCount(2);
    await expect(page.locator('article li').first()).toContainText('/indexes');
    await expect(page.locator('article li').last()).toContainText('/backups');
    await expect(page.locator('article').filter({ hasText: 'health.' })).toHaveCount(0);
    await button.click();
    await expect(page.getByText(zh ? '系统目录访问正常' : 'System directories are accessible')).toBeVisible();
    await expect(page.locator('article li')).toHaveCount(0);
  });
}

test('settings tab starts its selected animation before the route is confirmed', async ({ page }) => {
  await page.goto('/settings/recognition');
  const providersTab = page.locator('a[href="/settings/recognition?tab=providers"]');
  await expect(providersTab).toHaveCount(1);

  await page.route(/\/settings\/recognition(?:\?.*)?$/, async (route) => {
    if (new URL(route.request().url()).searchParams.get('tab') === 'providers') {
      await new Promise((resolve) => setTimeout(resolve, 500));
    }
    await route.continue();
  });

  await providersTab.click({ noWaitAfter: true });
  await expect(providersTab).toHaveAttribute('data-pending-navigation', 'true');
  await expect(providersTab).not.toHaveAttribute('aria-current', 'page');
  await expect(page).toHaveURL(/tab=providers/);
  await expect(providersTab).toHaveAttribute('aria-current', 'page');
});

test('settings navigation keeps session and shelves stable while tabs load on demand', async ({ page }) => {
  const counts = await mockSettingsApi(page);
  await page.goto('/settings/queue');
  await expect.poll(() => requestCount(counts, '/api/organize/jobs')).toBeGreaterThan(0);
  await expect.poll(() => requestCount(counts, '/api/auth/me')).toBeGreaterThan(0);
  expect(requestCount(counts, '/api/shelves/navigation')).toBe(0);
  await page.waitForTimeout(750);
  const initialJobsRequests = requestCount(counts, '/api/organize/jobs');
  const initialAuthRequests = requestCount(counts, '/api/auth/me');
  const initialShelfRequests = requestCount(counts, '/api/shelves/navigation');
  expect(requestCount(counts, '/api/metadata/providers')).toBe(0);
  expect(requestCount(counts, '/api/library/facets')).toBe(0);
  expect(requestCount(counts, '/api/organize/policy')).toBe(0);
  expect(requestCount(counts, '/api/organize/candidates')).toBe(0);

  await expect(page).toHaveURL(/\/settings\/queue$/);
  async function navigate(name: string) {
    const menu = page.getByRole('button', { name: '打开导航菜单' });
    if (await menu.isVisible()) await menu.click();
    await page.getByRole('navigation', { name: '设置分类' }).getByRole('link', { name, exact: true }).click();
  }

  await navigate('识别设置');
  await expect.poll(() => requestCount(counts, '/api/organize/policy')).toBeGreaterThan(0);
  await expect.poll(() => requestCount(counts, '/api/organize/candidates')).toBeGreaterThan(0);
  await expect(page.locator('a[href="/settings/recognition?tab=queue"],a[href="/settings/recognition?tab=categories"]')).toHaveCount(0);
  await page.locator('a[href="/settings/recognition?tab=providers"]').click();
  await expect.poll(() => requestCount(counts, '/api/metadata/providers')).toBeGreaterThan(0);
  expect(requestCount(counts, '/api/organize/jobs')).toBe(initialJobsRequests);
  expect(requestCount(counts, '/api/library/facets')).toBe(0);
  await navigate('元数据管理');
  await expect.poll(() => requestCount(counts, '/api/library/facets')).toBeGreaterThan(0);
  await navigate('任务与记录');
  await page.getByRole('link', { name: '整理队列', exact: true }).click();
  await expect.poll(() => requestCount(counts, '/api/organize/jobs')).toBeGreaterThan(initialJobsRequests);

  await navigate('Kindle 推送');
  await expect.poll(() => requestCount(counts, '/api/kindle-settings')).toBeGreaterThan(0);
  expect(requestCount(counts, '/api/email-settings')).toBe(0);
  expect(requestCount(counts, '/api/kindle-send-tasks')).toBe(0);

  await page.getByRole('link', { name: '配置 SMTP 发件服务' }).click();
  await expect(page).toHaveURL(/\/settings\/services\?tab=smtp$/);
  await expect.poll(() => requestCount(counts, '/api/email-settings')).toBeGreaterThan(0);
  expect(requestCount(counts, '/api/system-settings/opds')).toBe(0);
  expect(requestCount(counts, '/api/automation/settings')).toBe(0);
  await navigate('Kindle 推送');
  await page.locator('a[href="/settings/email?tab=queue"]').click();
  await expect.poll(() => requestCount(counts, '/api/kindle-send-tasks')).toBeGreaterThan(0);

  expect(requestCount(counts, '/api/auth/me')).toBe(initialAuthRequests);
  expect(requestCount(counts, '/api/shelves/navigation')).toBe(initialShelfRequests);

  await page.evaluate(() => {
    window.dispatchEvent(new CustomEvent('shuku:account-changed', {
      detail: { id: 'settings-user', account: 'updated@example.com', name: 'Updated settings user' }
    }));
    window.dispatchEvent(new CustomEvent('shuku:shelves-changed'));
  });
  const mobileNavigationTrigger = page.getByRole('button', { name: '打开导航菜单' });
  if (await mobileNavigationTrigger.isVisible()) {
    await mobileNavigationTrigger.click();
    await expect(
      page.getByTestId('mobile-navigation').getByText('Updated settings user', { exact: true })
    ).toBeVisible();
  } else {
    await expect(
      page.locator('aside').first().getByText('Updated settings user', { exact: true })
    ).toBeVisible();
  }
  expect(requestCount(counts, '/api/shelves/navigation')).toBe(initialShelfRequests);
  await page.getByRole('link', { name: '返回阅读', exact: true }).click();
  await expect.poll(() => requestCount(counts, '/api/shelves/navigation')).toBe(initialShelfRequests + 1);
  expect(requestCount(counts, '/api/auth/me')).toBe(initialAuthRequests);
});

test('library import sections fetch only when their tab mounts and refresh after remount', async ({ page }) => {
  const counts = await mockSettingsApi(page);
  await page.goto('/settings/library');
  await expect.poll(() => requestCount(counts, '/api/libraries')).toBeGreaterThan(0);
  expect(requestCount(counts, '/api/library-import-tasks')).toBe(0);
  expect(requestCount(counts, '/api/libraries/tree')).toBe(0);
  expect(requestCount(counts, '/api/system-settings')).toBe(0);
  expect(requestCount(counts, '/api/system-settings/library-scan')).toBe(0);

  const tabs = page.getByRole('navigation', { name: '页面分区' });
  await expect(tabs.getByRole('link')).toHaveText(['书库来源', '自动扫描', '导入偏好', '字段定义']);
  await tabs.getByRole('link', { name: '导入偏好' }).click();
  await expect.poll(() => requestCount(counts, '/api/system-settings')).toBeGreaterThan(0);
  expect(requestCount(counts, '/api/library-import-tasks')).toBe(0);
  await page.goto('/settings/tasks');
  await expect(page).toHaveURL(/\/settings\/tasks$/);
  await expect.poll(() => requestCount(counts, '/api/library-import-tasks')).toBeGreaterThan(0);
  const initialImportTaskRequests = requestCount(counts, '/api/library-import-tasks');
  await tabs.getByRole('link', { name: '整理队列' }).click();
  await expect.poll(() => requestCount(counts, '/api/organize/jobs')).toBeGreaterThan(0);
  await tabs.getByRole('link', { name: '扫描与导入' }).click();
  await expect.poll(() => requestCount(counts, '/api/library-import-tasks')).toBeGreaterThan(initialImportTaskRequests);
  expect(requestCount(counts, '/api/libraries/tree')).toBe(0);
});

test('new library shows expanded scan rules with a 10 KB minimum by default', async ({ page }) => {
  await page.goto('/settings/library');
  await page.locator('main').getByRole('link', { name: '书库来源' }).click();
  await page.getByRole('button', { name: '新增书库' }).click();

  const folderPath = page.getByRole('combobox', { name: '书库路径' });
  await folderPath.fill('/library');
  const directoryTree = page.getByRole('tree');
  await expect(directoryTree.getByRole('button', { name: '/', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'library', exact: true }).click();
  await expect(folderPath).toHaveValue('/library');

  const scanRules = page.getByRole('button', { name: /扫描规则/ });
  await expect(scanRules).toHaveAttribute('aria-expanded', 'true');
  await expect(page.getByRole('spinbutton', { name: '最小文件大小 KB' })).toHaveValue('10');

  const form = page.locator('form').filter({ has: folderPath });
  for (const width of [1920, 1440, 834, 390]) {
    await page.setViewportSize({ width, height: 1100 });
    const formBounds = await form.boundingBox();
    const tabBounds = await page.getByRole('navigation', { name: '页面分区' }).boundingBox();
    expect(formBounds).not.toBeNull();
    expect(tabBounds).not.toBeNull();
    expect(formBounds?.x).toBe(tabBounds?.x);
    expect(formBounds?.width).toBe(tabBounds?.width);
    const controls = [
      form.getByRole('textbox', { name: '名称', exact: true }),
      form.getByRole('button', { name: '组织方式' }),
      folderPath.locator('..'),
      form.getByRole('spinbutton').locator('..'),
      form.getByRole('checkbox', { name: '忽略隐藏文件', exact: true }).locator('..'),
      form.getByRole('button', { name: '保存', exact: true })
    ];
    for (const control of controls) {
      const bounds = await control.boundingBox();
      expect(bounds).not.toBeNull();
      expect(bounds?.height).toBe(44);
      expect(bounds?.x).toBeGreaterThanOrEqual(0);
      expect((bounds?.x ?? 0) + (bounds?.width ?? 0)).toBeLessThanOrEqual(width);
    }
    await expect(controls[5]).toHaveCSS('width', '120px');
    await page.screenshot({ path: test.info().outputPath(`library-form-${width}.png`), fullPage: true });
  }
  await scanRules.click();
  await expect(scanRules).toHaveAttribute('aria-expanded', 'false');
  await expect(form.getByRole('button', { name: '保存', exact: true })).toBeVisible();
});

test('new library form labels and compact save fit in English on a narrow screen', async ({ page }) => {
  await mockSettingsApi(page, 'en-US');
  await page.setViewportSize({ width: 390, height: 1100 });
  await page.goto('/settings/library');
  await page.locator('main').getByRole('link', { name: 'Library sources', exact: true }).click();
  await page.getByRole('button', { name: 'Add library', exact: true }).click();
  const form = page.locator('form');
  await expect(form.getByText('Minimum file size', { exact: true })).toBeVisible();
  await expect(form.getByText('Filter options', { exact: true })).toBeVisible();
  await expect(form.getByRole('button', { name: 'Close Add Form' })).toHaveText('Collapse');
  await expect(form.getByRole('button', { name: 'Save', exact: true })).toHaveCSS('width', '120px');
  await expect(form.getByRole('checkbox', { name: 'Ignore hidden files', exact: true }).locator('..')).toHaveCSS('height', '44px');
});

for (const locale of ['zh-CN', 'en-US'] as const) {
  test(`library editor reuses create layout and saves existing values (${locale})`, async ({ page }) => {
    await mockSettingsApi(page, locale);
    const chinese = locale === 'zh-CN';
    const library = { id: 'library-1', name: 'Existing library', rootPath: '/library', enabled: true,
      organizationMode: 'FLAT', ignorePatterns: '*.tmp', ignoreHidden: true, minFileSizeBytes: 20480, allowEmptyLibraryCleanup: false };
    await page.route('**/api/libraries', (route) => route.fulfill({ json: { ok: true, data: { libraries: [library] } } }));
    const submitted: unknown[] = [];
    await page.route('**/api/libraries/library-1', async (route) => {
      submitted.push(route.request().postDataJSON());
      await route.fulfill({ json: { ok: true, data: { library: { ...library, ...route.request().postDataJSON() } } } });
    });
    await page.goto('/settings/library');
    await page.locator('main').getByRole('link', { name: chinese ? '书库来源' : 'Library sources', exact: true }).click();
    await page.getByRole('button', { name: chinese ? '新增书库' : 'Add library', exact: true }).click();
    await page.getByRole('button', { name: chinese ? '设置' : 'Settings', exact: true }).click();
    const forms = page.locator('form').filter({ has: page.getByRole('combobox') });
    await expect(forms).toHaveCount(2);
    const create = forms.nth(0);
    const edit = forms.nth(1);
    await create.getByRole('button', { name: chinese ? /使用示例/ : /Use example/ }).click();
    const previewName = create.getByLabel(chinese ? '预览文件名或目录名' : 'Preview a filename or folder name');
    const sample = chinese ? '三体.黑暗森林[重庆出版社][2008].epub' : 'Three-Body.The Dark Forest[Chongqing Publishing House][2008].epub';
    await expect(previewName).toHaveValue(sample);
    await expect(previewName).toHaveAttribute('placeholder', sample);
    const name = edit.getByRole('textbox', { name: chinese ? '名称' : 'Name', exact: true });
    await expect(name).toHaveValue('Existing library');
    await expect(edit.getByRole('combobox')).toHaveValue('/library');
    await expect(edit.getByRole('spinbutton')).toHaveValue('20');
    await expect(edit.locator('textarea')).toHaveValue('*.tmp');
    await expect(edit.getByRole('checkbox', { name: chinese ? '忽略隐藏文件' : 'Ignore hidden files', exact: true })).toBeChecked();
    const cleanup = edit.getByRole('checkbox', { name: chinese ? '允许扫描清空书库' : 'Allow scans to empty this library', exact: false });
    await expect(cleanup).not.toBeChecked();
    await cleanup.check();
    for (const width of [1440, 390]) {
      await page.setViewportSize({ width, height: 1100 });
      for (const selector of ['input[type="number"]', 'textarea']) {
        await expect(edit.locator(selector)).toHaveCSS('height', await create.locator(selector).evaluate((node) => getComputedStyle(node).height));
      }
      await expect(edit.getByRole('button', { name: chinese ? '保存' : 'Save', exact: true })).toHaveCSS('width', '120px');
      await page.screenshot({ path: test.info().outputPath(`library-editor-${width}.png`), fullPage: true });
    }
    await name.fill('Renamed library');
    await edit.getByRole('button', { name: chinese ? '保存' : 'Save', exact: true }).click();
    await expect.poll(() => submitted.length).toBe(1);
    expect(submitted[0]).toEqual({ name: 'Renamed library', rootPath: '/library', organizationMode: 'FLAT',
      ignorePatterns: '*.tmp', ignoreHidden: true, allowEmptyLibraryCleanup: true, minFileSizeBytes: 20480 });
  });
}

for (const locale of ['zh-CN', 'en-US'] as const) {
  test(`library scan queues once and reports acceptance ${locale}`, async ({ page }) => {
    await mockSettingsApi(page, locale);
    const chinese = locale === 'zh-CN';
    await page.route('**/api/libraries', (route) => route.fulfill({ json: { ok: true, data: { libraries: [
      { id: 'library-1', name: 'Scan target', rootPath: '/library', enabled: true, organizationMode: 'FLAT', ignoreHidden: true, minFileSizeBytes: 10240, allowEmptyLibraryCleanup: false },
      { id: 'disabled', name: 'Disabled library', rootPath: '/disabled', enabled: false, organizationMode: 'FLAT', ignoreHidden: true, minFileSizeBytes: 10240, allowEmptyLibraryCleanup: false }
    ] } } }));
    const requests: Route[] = [];
    await page.route('**/api/libraries/library-1/scan', (route) => { requests.push(route); });
    await page.route('**/api/management/library/index?**', (route) => {
      expect(new URL(route.request().url()).searchParams.get('libraryId')).toBe('library-1');
      return route.fulfill({ json: { ok: true, data: { libraries: [{
        id: 'library-1', name: 'Scan target', enabled: true, books: 1, ready: 1, files: 1, pending: 0,
        failed: 0, activeTasks: 0, scanState: null, lastScan: null, scanTaskId: null
      }] } } });
    });
    await page.goto('/settings/library');
    const sources = page.locator('main');
    await expect(sources.getByText('Disabled library', { exact: true })).toBeVisible();
    await expect(sources.getByRole('link', { name: /Disabled library/ })).toHaveCount(0);
    await expect(sources.locator('span[aria-disabled=true]', { hasText: chinese ? '扫描与索引' : 'Scanning and indexing' })).toBeVisible();
    await sources.getByRole('link', { name: / · Scan target$/ }).click();
    await expect(page).toHaveURL(/\/settings\/index\?libraryId=library-1/);
    const buttons = page.getByRole('button', { name: chinese ? '立即扫描' : 'Scan now', exact: true });
    await expect(buttons).toHaveCount(1);
    expect(requests).toHaveLength(0);
    await buttons.first().click();
    await expect.poll(() => requests.length).toBe(1);
    await expect(buttons.first()).toBeDisabled();
    expect(requests[0].request().method()).toBe('POST');
    await requests[0].fulfill({ status: 202, json: { ok: true, data: { taskId: 'scan-1', libraryId: 'library-1', sourceNodeId: null, enqueued: true } } });
    await expect(page.getByText(chinese ? '已加入扫描队列' : 'Scan queued', { exact: true })).toBeVisible();
    await expect(buttons.first()).toBeEnabled();
    await page.screenshot({ path: test.info().outputPath('library-scan.png'), fullPage: true });
    await buttons.first().click();
    await expect.poll(() => requests.length).toBe(2);
    await requests[1].fulfill({ status: 503, json: { ok: false, error: { message: 'Unavailable' } } });
    await expect(page.getByText(chinese ? '扫描入队失败' : 'Could not queue the scan', { exact: true })).toBeVisible();
    await expect(buttons.first()).toBeEnabled();
  });
}

for (const locale of ['zh-CN', 'en-US'] as const) {
  test(`library rows reorder through the manual order endpoint ${locale}`, async ({ page }) => {
    await mockSettingsApi(page, locale);
    await page.setViewportSize({ width: 1440, height: 1000 });
    const chinese = locale === 'zh-CN';
    let libraries = [
      { id: 'library-1', name: 'First', rootPath: '/first', enabled: true, organizationMode: 'FLAT', ignoreHidden: true, minFileSizeBytes: 10240, allowEmptyLibraryCleanup: false },
      { id: 'library-2', name: 'Second', rootPath: '/second', enabled: true, organizationMode: 'FLAT', ignoreHidden: true, minFileSizeBytes: 10240, allowEmptyLibraryCleanup: false }
    ];
    const orderRequests: unknown[] = [];
    await page.route('**/api/library/navigation-sources', (route) => route.fulfill({ json: {
      ok: true,
      data: { sources: libraries.map((library) => ({ id: library.id, name: library.name })) }
    } }));
    await page.route('**/api/libraries/order', async (route) => {
      const body = route.request().postDataJSON() as { libraryIds: string[] };
      orderRequests.push(body);
      libraries = [...libraries].sort((left, right) => body.libraryIds.indexOf(left.id) - body.libraryIds.indexOf(right.id));
      await route.fulfill({ json: { ok: true, data: { libraries } } });
    });
    await page.route('**/api/libraries', (route) => route.fulfill({ json: { ok: true, data: { libraries } } }));

    await page.goto('/settings/library');
    await page.locator('main').getByRole('link', { name: chinese ? '书库来源' : 'Library sources', exact: true }).click();

    const moveDownFirst = page.getByRole('button', { name: chinese ? '下移First' : 'Move First down', exact: true });
    const moveUpSecond = page.getByRole('button', { name: chinese ? '上移Second' : 'Move Second up', exact: true });
    await expect(moveDownFirst).toBeVisible();
    await expect(moveUpSecond).toBeEnabled();
    const sidebarLibraries = page.locator('aside:visible a[data-library-id]');
    const returnToReading = page.locator('aside:visible a[href="/"]').last();
    await returnToReading.click();
    await expect(sidebarLibraries).toHaveText(['First', 'Second']);
    await page.goBack();
    await page.locator('main').getByRole('link', { name: chinese ? '书库来源' : 'Library sources', exact: true }).click();

    await moveDownFirst.click();
    await expect.poll(() => orderRequests.length).toBe(1);
    expect(orderRequests[0]).toEqual({ libraryIds: ['library-2', 'library-1'] });

    const firstRow = await moveDownFirst.boundingBox();
    const secondRow = await moveUpSecond.boundingBox();
    expect(firstRow).not.toBeNull();
    expect(secondRow).not.toBeNull();
    expect(firstRow!.y).toBeGreaterThan(secondRow!.y);
    await returnToReading.click();
    await expect(sidebarLibraries).toHaveText(['Second', 'First']);
    await page.goBack();
    await page.locator('main').getByRole('link', { name: chinese ? '书库来源' : 'Library sources', exact: true }).click();

    await page.route('**/api/libraries/order', (route) => route.fulfill({
      status: 503, json: { ok: false, error: { message: 'Unavailable' } }
    }));
    await page.getByRole('button', { name: chinese ? '上移First' : 'Move First up', exact: true }).click();
    await expect(page.getByText(chinese ? '保存书库顺序失败' : 'Failed to save library order', { exact: true })).toBeVisible();
    await expect(moveUpSecond).toBeDisabled();
    await returnToReading.click();
    await expect(sidebarLibraries).toHaveText(['Second', 'First']);
  });
}

test('provider configuration matches recognition order width', async ({ page }) => {
  await page.route('**/api/metadata/providers', (route) => route.fulfill({ json: { ok: true, data: { providers: [{
    id: 'douban', sourceId: null, name: '豆瓣图书', version: 'builtin', description: '通过豆瓣读书网页获取图书信息。',
    mode: 'builtin', configFields: [], automaticRateLimit: null, config: {}, configuredSecrets: {},
    enabled: true, priority: 1, lastTestAt: null, lastTestStatus: null, lastError: null
  }] } } }));
  await page.goto('/settings/recognition?tab=providers');
  const order = page.getByRole('region', { name: '识别数据源', exact: true }).locator('article');
  const configuration = page.getByRole('region', { name: '数据源配置', exact: true });
  await expect(order).toBeVisible();
  for (const width of [1440, 834, 390]) {
    await page.setViewportSize({ width, height: 1100 });
    const orderBounds = await order.boundingBox();
    const configBounds = await configuration.boundingBox();
    expect(orderBounds).not.toBeNull();
    expect(configBounds).not.toBeNull();
    expect(configBounds?.x).toBe(orderBounds?.x);
    expect(configBounds?.width).toBe(orderBounds?.width);
    await expect(configuration.getByRole('button', { name: '配置', exact: true })).toBeVisible();
    await page.screenshot({ path: test.info().outputPath(`provider-width-${width}.png`), fullPage: true });
  }
});

test('automatic scan switches keep their thumbs inside the tracks in both states', async ({ page }) => {
  await page.route('**/api/system-settings/library-scan', (route) => route.fulfill({
    json: { ok: true, data: { watchEnabled: true, intervalMinutes: 1440 } }
  }));
  await page.goto('/settings/library');
  await page.locator('main').getByRole('link', { name: '自动扫描' }).click();
  const toggles = ['实时监听', '定时扫描书库'].map((name) => page.getByRole('switch', { name, exact: true }));
  await expect(toggles[1]).toBeEnabled();
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 1100 });
    const intervalSection = page.getByRole('region', { name: '定时扫描书库', exact: true });
    const description = intervalSection.locator('p').first();
    const descriptionBounds = await description.boundingBox();
    const switchBounds = await toggles[1].boundingBox();
    expect(descriptionBounds).not.toBeNull();
    expect(switchBounds).not.toBeNull();
    expect(switchBounds?.x).toBeGreaterThan((descriptionBounds?.x ?? 0) + (descriptionBounds?.width ?? 0));
    await expect(page.getByRole('button', { name: '扫描频率', exact: true })).toHaveCount(0);
    for (const [index, toggle] of toggles.entries()) {
      const thumb = toggle.locator('[aria-hidden="true"]');
      for (const enabled of [true, false]) {
        await expect(toggle).toHaveAttribute('aria-checked', String(enabled));
        await expect.poll(async () => {
          const trackBounds = await toggle.boundingBox();
          const thumbBounds = await thumb.boundingBox();
          if (!trackBounds || !thumbBounds) return null;
          return {
            left: Math.round(thumbBounds.x - trackBounds.x),
            top: Math.round(thumbBounds.y - trackBounds.y),
            right: Math.round(trackBounds.x + trackBounds.width - thumbBounds.x - thumbBounds.width),
            bottom: Math.round(trackBounds.y + trackBounds.height - thumbBounds.y - thumbBounds.height)
          };
        }).toEqual({ left: enabled ? 24 : 4, top: 4, right: enabled ? 4 : 24, bottom: 4 });
        await toggle.focus();
        await expect(toggle).toBeFocused();
        await page.screenshot({ path: test.info().outputPath(`scan-switch-${index}-${width}-${enabled}.png`), fullPage: true });
        await toggle.press('Space');
      }
    }
  }
});

for (const locale of ['zh-CN', 'en-US'] as const) {
  test(`periodic scans can be turned off and enabled again (${locale})`, async ({ page }) => {
    await mockSettingsApi(page, locale);
    let settings = { watchEnabled: true, intervalMinutes: 1440 };
    const submitted: unknown[] = [];
    await page.route('**/api/system-settings/library-scan', async (route) => {
      if (route.request().method() === 'PUT') {
        const payload: unknown = route.request().postDataJSON();
        submitted.push(payload);
        const intervalMinutes = submitted.length === 1 ? 0 : 1440;
        expect(payload).toEqual({ watchEnabled: true, intervalMinutes });
        settings = { watchEnabled: true, intervalMinutes };
      }
      await route.fulfill({ json: { ok: true, data: settings } });
    });
    const labels = locale === 'zh-CN'
      ? { tab: '自动扫描', toggle: '定时扫描书库', save: '保存自动扫描设置', watch: '实时监听', success: '定时扫描已关闭。', cadence: '开启后每 24 小时扫描一次所有启用的书库，同步停机或监听不可用期间遗漏的文件变化。' }
      : { tab: 'Automatic scanning', toggle: 'Scheduled library scanning', save: 'Save automatic scan settings', watch: 'Real-time file watching', success: 'Scheduled scans are off.', cadence: 'When enabled, scans all enabled libraries every 24 hours to catch file changes missed during downtime or while monitoring was unavailable.' };

    await page.goto('/settings/library');
    await page.locator('main').getByRole('link', { name: labels.tab, exact: true }).click();
    const toggle = page.getByRole('switch', { name: labels.toggle, exact: true });
    const save = page.getByRole('button', { name: labels.save, exact: true });
    await expect(toggle).toBeChecked();
    await expect(page.getByText(labels.cadence, { exact: true })).toBeVisible();
    await toggle.click();
    await save.click();
    await expect.poll(() => submitted.length).toBe(1);
    await expect(page.getByText(labels.success, { exact: true })).toBeVisible();
    await expect(save).toBeDisabled();

    await page.reload();
    await page.locator('main').getByRole('link', { name: labels.tab, exact: true }).click();
    await expect(toggle).not.toBeChecked();
    await expect(page.getByRole('switch', { name: labels.watch, exact: true })).toBeChecked();
    await expect(save).toBeDisabled();
    await toggle.click();
    await save.click();
    await expect.poll(() => submitted.length).toBe(2);
    await expect(toggle).toBeChecked();
    await expect(save).toBeDisabled();
  });
}

test('library import preferences save after editing ignore patterns', async ({ page }) => {
  const counts = await mockSettingsApi(page);
  await page.goto('/settings/library');
  await page.locator('main').getByRole('link', { name: '导入偏好' }).click();
  await expect.poll(() => requestCount(counts, '/api/system-settings')).toBeGreaterThan(0);

  const ignorePatterns = page.locator('textarea');
  await ignorePatterns.fill('*.tmp');
  await expect(page.getByRole('button', { name: '保存偏好' })).toBeEnabled();
  await page.getByRole('button', { name: '保存偏好' }).click();

  await expect.poll(() => requestCount(counts, 'PUT /api/system-settings')).toBe(1);
  await expect(page.getByRole('button', { name: '保存偏好' })).toBeDisabled();

  await ignorePatterns.fill('*.part');
  await page.getByRole('button', { name: '保存偏好' }).click();
  await expect.poll(() => requestCount(counts, 'PUT /api/system-settings')).toBe(2);
  await expect(page.getByRole('button', { name: '保存偏好' })).toBeDisabled();

  await ignorePatterns.fill('*.cache');
  await expect(page.getByRole('button', { name: '保存偏好' })).toBeEnabled();
  await page.getByRole('button', { name: '撤销更改' }).click();
  await expect(ignorePatterns).toHaveValue('*.part');
  await expect(page.getByRole('button', { name: '保存偏好' })).toBeDisabled();
});

test('English settings tabs retain route-backed accessibility state', async ({ context, page }) => {
  await context.clearCookies();
  await context.addCookies([{ name: 'shuku_session', value: 'english-settings-session', domain: '127.0.0.1', path: '/' }]);
  await mockSettingsApi(page, 'en-US');
  await page.goto('/settings/recognition?tab=recognition');
  await expect(page).toHaveURL(/\/settings\/recognition\?tab=recognition$/);

  const recognitionTab = page.locator('main a[href="/settings/recognition"]');
  const providersTab = page.locator('a[href="/settings/recognition?tab=providers"]');
  await expect(recognitionTab).toHaveAttribute('aria-current', 'page');
  await expect(page.getByTestId('app-shell-content').getByRole('navigation').getByRole('link')).toHaveCount(2);
  await expect(providersTab).not.toHaveAttribute('aria-current', 'page');
  await providersTab.press('Enter');
  await expect(providersTab).toHaveAttribute('aria-current', 'page');
});

for (const locale of ['zh-CN', 'en-US'] as const) {
  test(`import history combines library, keyword and state filters (${locale})`, async ({ page }, testInfo) => {
    await mockSettingsApi(page, locale);
    const requests: URL[] = [];
    await page.route(/\/api\/(library-import-tasks|libraries\/library-1\/import-tasks)\?/, async (route) => {
      const url = new URL(route.request().url());
      requests.push(url);
      const keyword = url.searchParams.get('keyword') ?? '';
      await route.fulfill({ json: { ok: true, data: {
        tasks: [{ id: 'task-1', kind: 'SCAN_LIBRARY', libraryId: 'library-1', libraryName: keyword || '主书库', state: 'QUEUED', createdAt: '2026-09-10T00:00:00Z' }],
        queued: 1, running: 0, completed: 0, failed: 0, page: Number(url.searchParams.get('page')), pageSize: 10, total: 21, totalPages: 3
      } } });
    });
    await page.goto('/settings/tasks');
    const chinese = locale === 'zh-CN';
    const allLibraries = chinese ? '全部书库' : 'All libraries';
    const refresh = page.getByRole('button', { name: chinese ? '刷新' : 'Refresh', exact: true });
    const search = page.getByRole('searchbox', { name: chinese ? '关键字筛选' : 'Filter by keyword' });
    const library = page.getByRole('button', { name: chinese ? '书库' : 'Library', exact: true });
    await expect(library).toContainText(allLibraries);
    await expect(refresh).toBeEnabled();
    expect(requests[0]?.pathname).toBe('/api/library-import-tasks');
    await expect(search.locator('..').getByRole('button', { name: chinese ? '刷新' : 'Refresh', exact: true })).toBeVisible();
    await page.getByRole('button', { name: chinese ? '下一页' : 'Next Page', exact: true }).click();
    await expect.poll(() => requests.at(-1)?.searchParams.get('page')).toBe('2');
    await search.fill('  Book%_title  ');
    await expect.poll(() => requests.at(-1)?.searchParams.get('keyword')).toBe('Book%_title');
    expect(requests.at(-1)?.searchParams.get('page')).toBe('1');
    await library.click();
    await page.getByRole('option', { name: '主书库', exact: true }).click();
    await expect.poll(() => requests.at(-1)?.pathname).toBe('/api/libraries/library-1/import-tasks');
    const state = page.getByRole('button', { name: chinese ? '按状态筛选' : 'Filter by Status', exact: true });
    await state.click();
    await page.getByRole('option', { name: chinese ? '失败' : 'Failed', exact: true }).click();
    await expect.poll(() => requests.at(-1)?.searchParams.get('state')).toBe('FAILED');
    expect(requests.at(-1)?.searchParams.get('keyword')).toBe('Book%_title');
    await expect(refresh).toBeEnabled();
    const beforeRefresh = requests.length;
    await refresh.click();
    await expect.poll(() => requests.length).toBeGreaterThan(beforeRefresh);
    expect(requests.at(-1)?.searchParams.get('keyword')).toBe('Book%_title');
    await search.fill('');
    await expect.poll(() => requests.at(-1)?.searchParams.has('keyword')).toBe(false);
    await library.click();
    await page.getByRole('option', { name: allLibraries, exact: true }).click();
    await expect.poll(() => requests.at(-1)?.pathname).toBe('/api/library-import-tasks');
    const beforePolling = requests.length;
    await expect.poll(() => requests.length).toBeGreaterThan(beforePolling);
    await search.focus();
    await expect(search).toBeFocused();
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    await page.screenshot({ path: testInfo.outputPath('import-filters.png'), fullPage: true });
  });
}

test('import keyword debounce rejects an older slow response and supports empty libraries', async ({ page }) => {
  await mockSettingsApi(page);
  await page.route('**/api/libraries', async (route) => {
    await route.fulfill({ json: { ok: true, data: { libraries: [] } } });
  });
  const requests: string[] = [];
  const pending: Route[] = [];
  const result = (title: string) => ({ ok: true, data: {
    tasks: title ? [{ id: title, kind: 'SCAN_LIBRARY', libraryId: 'disabled-library', libraryName: title, state: 'SUCCEEDED', createdAt: '2026-09-10T00:00:00Z' }] : [],
    queued: 0, running: 0, completed: 1, failed: 0, page: 1, pageSize: 10, total: title ? 1 : 0, totalPages: 1
  } });
  await page.route('**/api/library-import-tasks?**', async (route) => {
    const keyword = new URL(route.request().url()).searchParams.get('keyword') ?? '';
    requests.push(keyword);
    if (keyword === 'old') {
      pending.push(route);
      return;
    }
    await route.fulfill({ json: result(keyword) });
  });
  await page.goto('/settings/tasks');
  await expect(page.getByText('暂无导入任务。', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '书库', exact: true })).toContainText('全部书库');
  const search = page.getByRole('searchbox', { name: '关键字筛选' });
  await page.clock.install({ time: new Date('2026-09-10T00:00:00Z') });
  await page.clock.pauseAt(new Date('2026-09-10T00:00:01Z'));
  await search.fill('o');
  await page.clock.runFor(200);
  await search.fill('old');
  await page.clock.runFor(299);
  expect(requests.filter((keyword) => keyword !== '')).toEqual([]);
  await page.clock.runFor(1);
  await expect.poll(() => pending.length).toBe(1);
  await search.fill('new');
  await page.clock.runFor(300);
  await expect(page.getByText('new', { exact: true })).toBeVisible();
  for (const route of pending) await route.fulfill({ json: result('old') });
  await expect(page.getByText('old', { exact: true })).toHaveCount(0);
  await expect(page.getByText('new', { exact: true })).toBeVisible();
  await search.fill('');
  await page.clock.runFor(1);
  await expect(page.getByText('暂无导入任务。', { exact: true })).toBeVisible();
});


test('AI completion switch starts off and saves through the existing provider configuration', async ({ page }) => {
  let provider = { id: 'ai', sourceId: 'ai', name: 'AI 增强识别', version: 'builtin', description: '', mode: 'infer',
    configFields: [{ key: 'generateEnabled', label: 'AI 模拟补全', kind: 'boolean', required: false, secret: false }],
    automaticRateLimit: null, config: { generateEnabled: false, model: 'configured-model' }, configuredSecrets: {}, enabled: true, priority: 1,
    lastTestAt: null, lastTestStatus: null, lastError: null };
  await page.route('**/api/metadata/providers', (route) => route.fulfill({ json: { ok: true, data: { providers: [provider] } } }));
  await page.route('**/api/metadata/providers/ai', (route) => {
    const body = route.request().postDataJSON();
    expect(body.config.generateEnabled).toBe(true);
    expect(body.config.model).toBe('configured-model');
    provider = { ...provider, config: body.config };
    return route.fulfill({ json: { ok: true, data: { provider } } });
  });
  await page.goto('/settings/recognition?tab=providers');
  await page.getByRole('region', { name: '数据源配置', exact: true }).getByRole('button', { name: '配置', exact: true }).click();
  const toggle = page.getByRole('checkbox', { name: 'AI 模拟补全', exact: true });
  await expect(toggle).not.toBeChecked();
  await toggle.check();
  await page.getByRole('button', { name: '保存配置', exact: true }).click();
  await page.getByRole('region', { name: '数据源配置', exact: true }).getByRole('button', { name: '配置', exact: true }).click();
  await expect(toggle).toBeChecked();
});


test('filename template previews fields and persists only the template', async ({ page }) => {
  const template = '{title}.{subtitle}[{publisher}][{year}]';
  const example = '三体.黑暗森林[重庆出版社][2008].epub';
  await page.route('**/api/libraries/filename-preview', async route => {
    const input = route.request().postDataJSON();
    const data = input.template !== template ? { status: 'invalid' } : input.name !== example ? { status: 'unmatched' }
      : { status: 'matched', title: '三体', subtitle: '黑暗森林', publisher: '重庆出版社', year: '2008' };
    await route.fulfill({ json: { ok: true, data } });
  });
  await page.goto('/settings/library');
  await page.locator('main').getByRole('link', { name: '书库来源', exact: true }).click();
  await page.getByRole('button', { name: '设置', exact: true }).click();
  const field = page.getByRole('textbox', { name: '文件名元数据模板' });
  await field.fill('{oops}');
  await expect(page.getByText(/请使用示例中的字段/)).toBeVisible();
  await page.getByRole('button', { name: /使用示例/ }).click();
  await expect(field).toHaveValue(template);
  const filename = page.getByLabel('预览文件名或目录名');
  await expect(filename).toHaveValue(example);
  await expect(filename).toHaveAttribute('placeholder', example);
  await expect(page.locator('fieldset dd')).toHaveText(['三体', '黑暗森林', '重庆出版社', '2008']);
  await filename.fill('三体.epub');
  await expect(page.getByText(/未匹配，请检查/)).toBeVisible();
  await filename.fill(example);
  await expect(page.locator('fieldset dd')).toHaveText(['三体', '黑暗森林', '重庆出版社', '2008']);
  const submission = page.waitForRequest(request => request.method() === 'PATCH' && request.url().endsWith('/api/libraries/library-1'));
  await page.getByRole('button', { name: '保存', exact: true }).click();
  const body = (await submission).postDataJSON();
  expect(body.filenameTemplate).toBe(template);
  expect(JSON.stringify(body)).not.toContain(example);
});

test('import detail, reload, and Back retain the selected scope, filters and results page', async ({ page }) => {
  const task = {
    id: 'retry-3', libraryId: 'library-1', libraryName: '主书库', kind: 'IMPORT_BOOK',
    sourceRelativePath: '新书/待处理.epub', state: 'FAILED', errorSummary: '目录暂不可用', createdAt: '2026-09-10T00:00:00Z'
  };
  const seen: URL[] = [];
  await page.route('**/api/libraries/library-1/import-tasks?**', (route) => {
    const url = new URL(route.request().url());
    seen.push(url);
    return route.fulfill({ json: { ok: true, data: {
      tasks: [task], queued: 0, running: 0, failed: 21, completed: 0, page: Number(url.searchParams.get('page')),
      pageSize: 20, total: 21, totalPages: 2
    } } });
  });
  await page.route('**/api/library-import-tasks/retry-3', (route) => route.fulfill({ json: { ok: true, data: { task } } }));
  await page.goto('/settings/tasks?taskId=retry-3&libraryId=library-1');
  await expect(page).toHaveURL(/\/settings\/tasks\?taskId=retry-3&libraryId=library-1$/);
  await page.getByText('技术信息', { exact: true }).click();
  await expect(page.locator('details[open]')).toContainText('retry-3');
  const back = page.getByRole('link', { name: '全部导入任务' });
  await back.click();
  const search = page.getByRole('searchbox', { name: '关键字筛选' });
  await search.fill(' 新书 & % ');
  await expect.poll(() => seen.at(-1)?.searchParams.get('keyword')).toBe('新书 & %');
  await page.getByRole('button', { name: '按状态筛选' }).click();
  await page.getByRole('option', { name: '失败', exact: true }).click();
  await page.getByRole('button', { name: '每页显示数量' }).click();
  await page.getByRole('option', { name: '20 条/页' }).click();
  await page.getByRole('button', { name: '下一页' }).click();
  const list = page.url();
  const detail = page.getByRole('link', { name: '查看详情 · 新书/待处理.epub' });
  for (const leave of [() => back.click(), () => page.goBack()]) {
    await detail.click();
    await expect(back).toBeVisible();
    await expect(back).toHaveAttribute('href', new URL(list).pathname + new URL(list).search);
    await leave();
    await expect(page).toHaveURL(list);
    await expect(search).toHaveValue('新书 & %');
    await expect(detail).toBeVisible();
    expect(Object.fromEntries(seen.at(-1)!.searchParams)).toEqual({ keyword: '新书 & %', pageSize: '20', state: 'FAILED', page: '2' });
  }
  await page.reload();
  await expect(search).toHaveValue('新书 & %');
  await expect(page.getByText('2 / 2')).toBeVisible();
});

test('Kindle saves a personal address without opening the mail service or queue', async ({ page }) => {
  const counts = await mockSettingsApi(page);
  let saved = '';
  await page.route('**/api/kindle-settings', (route) => {
    if (route.request().method() !== 'PUT') return route.fallback();
    const body = route.request().postDataJSON();
    expect(body).toEqual({ email: 'me@kindle.com' });
    saved = body.email;
    return route.fulfill({ json: { ok: true, data: { kindle: { email: saved } } } });
  });
  await page.goto('/settings/email?tab=kindle');
  await page.getByLabel('Kindle 邮箱', { exact: true }).fill('me@kindle.com');
  await page.getByRole('button', { name: '保存 Kindle 邮箱' }).click();
  await expect(page.getByText('Kindle 邮箱已保存')).toBeVisible();
  expect(saved).toBe('me@kindle.com');
  expect(requestCount(counts, '/api/email-settings')).toBe(0);
  expect(requestCount(counts, '/api/kindle-send-tasks')).toBe(0);
  await page.goto('/settings/email?tab=queue');
  await expect.poll(() => requestCount(counts, '/api/kindle-send-tasks')).toBeGreaterThan(0);
  expect(requestCount(counts, '/api/kindle-settings')).toBe(1);
});

test('the previous OPDS page opens the shared service panel without loading SMTP or MCP', async ({ page }) => {
  const counts = await mockSettingsApi(page);
  const edits: unknown[] = [];
  await page.route('**/api/system-settings/opds', async (route) => {
    if (route.request().method() === 'PUT') edits.push(route.request().postDataJSON());
    await route.fulfill({ json: { ok: true, data: { enabled: edits.length === 1, configured: true, publicBaseUrl: 'https://reader.example' } } });
  });
  await page.goto('/settings/opds');
  await expect(page).toHaveURL(/\/settings\/services$/);
  await expect(page.getByRole('navigation', { name: '页面分区' }).getByRole('link')).toHaveText([
    '阅读服务（OPDS）', '发件服务（SMTP）', 'MCP 服务'
  ]);
  const toggle = page.getByRole('switch');
  await expect(toggle).toBeEnabled();
  await toggle.click();
  await expect(toggle).toBeChecked();
  expect(edits).toEqual([{ enabled: true, publicBaseUrl: 'https://reader.example' }]);
  expect(requestCount(counts, '/api/email-settings')).toBe(0);
  expect(requestCount(counts, '/api/automation/settings')).toBe(0);
});
