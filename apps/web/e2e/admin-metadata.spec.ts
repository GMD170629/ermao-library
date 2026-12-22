import { expect, test, type Page } from '@playwright/test';
import { adminSession } from './fixtures/admin-session';

const updatedAt = '2026-09-21T03:00:00Z';
const ok = (data: unknown) => ({ json: { ok: true, data } });
const field = { id: 'signed', name: '签名本', kind: 'BOOLEAN', filled: 1, revision: 2 };
const books = [
  { id: 'one', title: '雪山', author: '秋', libraryName: '文库 A', value: 'false' },
  { id: 'two', title: '旧事', author: null, libraryName: '文库 A', value: null }
];
const provider = {
  id: 'bangumi', name: 'Bangumi', priority: 2, enabled: true, version: 'builtin', description: '', mode: 'lookup',
  lastTestStatus: null, lastTestAt: null, lastError: null, automaticRateLimit: null, fields: ['author'],
  config: {}, configuredSecrets: { token: true },
  configFields: [{ key: 'token', label: 'Token', required: false, secret: true, kind: 'password' }]
};
const other = {
  ...provider, id: 'ai', name: 'AI', priority: 1, enabled: false,
  configFields: [{ key: 'model', label: '模型', required: true, secret: false, kind: 'text' }]
};

async function expectCenteredDialog(page: Page) {
  const modal = page.getByRole('dialog');
  await expect(modal).toBeVisible();
  await expect.poll(() => modal.evaluate((node) => {
    const bounds = node.getBoundingClientRect();
    return bounds.top >= 0 && bounds.bottom <= innerHeight && Math.abs(bounds.top + bounds.bottom - innerHeight) <= 1;
  })).toBe(true);
}

async function setup(page: Page, locale = 'zh-CN') {
  await adminSession(page, locale);
  const reads: URL[] = [];
  const writes: { url: URL; method: string; body: unknown }[] = [];
  let revision = field.revision;
  let providers = [other, provider];
  await page.route(/\/api\/(library\/facets|management\/library|metadata\/provider|books\?)/, async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const method = request.method();
    const params = url.searchParams;
    const path = url.pathname;
    if (method !== 'GET') {
      const body = request.postDataJSON();
      writes.push({ url, method, body });
      if (path.endsWith('/provider-order')) {
        providers = body.items.map((item: { providerId: string; enabled: boolean }, priority: number) => ({
          ...providers.find((row) => row.id === item.providerId), priority, enabled: item.enabled
        }));
        return route.fulfill(ok({ providers }));
      }
      if (path.endsWith('/bangumi')) return route.fulfill(ok({ provider }));
      if (path.endsWith('/test')) return route.fulfill(ok({
        result: { ok: true, message: '连接正常' }, provider: { ...provider, lastTestAt: updatedAt, lastTestStatus: 'ok' }
      }));
      if (path.endsWith('/facets/f1')) return route.fulfill(ok({ facetId: 'f1', name: body.name }));
      if (path.endsWith('/merge')) return route.fulfill(ok({ targetId: body.targetId, mergedIds: body.sourceIds }));
      if (path.endsWith('/values')) revision++;
      return route.fulfill(ok({ id: field.id, updated: 1 }));
    }
    reads.push(url);
    const list = (items: unknown[]) => route.fulfill(ok({ items, total: items.length }));
    if (path.endsWith('/facets')) {
      const kind = params.get('kind');
      const facets = ['设置', '顾秋', '共有'].map((name, index) => ({
        id: 'f' + index, name, kind, updatedAt, bookCount: 1, normalizedName: name,
        editVersion: index === 2 ? null : 'rev-' + index, aliases: index === 1 ? ['顾知秋'] : []
      })).filter((row) => !params.get('search') || row.aliases.includes(params.get('search') || ''));
      return route.fulfill(ok({ facets, page: 1, pageSize: 20, total: facets.length, totalPages: 1 }));
    }
    if (path === '/api/books') return route.fulfill(ok({ books: [], total: 0, page: 1, pageSize: 20, totalPages: 1 }));
    if (path.endsWith('/publishers')) return list([{ name: 'P & Q', resources: 2, books: 1, updatedAt }]);
    if (path.endsWith('/publishers/resources')) return list(['EPUB', 'PDF'].map((format) => ({
      id: format, bookId: 'one', bookTitle: '雪山', title: '雪山 ' + format, format, libraryName: '文库 A', isbn: null, updatedAt
    })));
    if (path.endsWith('/custom-fields')) return list([field]);
    if (path.endsWith('/signed/books')) {
      const items = params.get('status') === 'false' ? [books[0]] : books;
      return route.fulfill(ok({ field: { ...field, revision }, items, total: items.length }));
    }
    if (path.endsWith('/providers')) return route.fulfill(ok({ providers }));
    return route.fulfill({ status: 404 });
  });
  return { main: page.locator('main').first(), dialog: page.getByRole('dialog'), reads, writes };
}

for (const locale of ['zh-CN', 'en-US']) {
  test(`metadata tabs preserve user content and drill down with scoped facet filters (${locale})`, async ({ page }) => {
    const en = locale === 'en-US';
    const { main, reads } = await setup(page, locale);
    await page.goto('/settings/authors?libraryId=a');
    const tabs = main.getByRole('navigation').first();
    await expect(tabs.getByRole('link')).toHaveCount(5);
    await expect(tabs.getByRole('link', { name: en ? 'Metadata sources' : '元数据来源' })).toHaveCount(0);
    await expect(main.getByRole('link', { name: '设置', exact: true })).toBeVisible();
    await expect(main.getByRole('checkbox', { name: /共有/ })).toBeDisabled();
    await expect(main.getByText(en ? 'Read only' : '只读', { exact: true })).toBeVisible();
    await main.getByRole('search').getByRole('textbox').fill('顾知秋');
    await main.getByRole('search').getByRole('textbox').press('Enter');
    await expect(main.getByText(en ? '1 item' : '共 1 项')).toBeVisible();
    await main.getByRole('link', { name: '顾秋', exact: true }).click();
    await expect.poll(() => reads.find((url) => url.pathname === '/api/books')?.searchParams.get('facetId')).toBe('f1');
    const scoped = reads.find((url) => url.pathname === '/api/books')!.searchParams;
    expect(scoped.get('libraryId')).toBe('a');
    expect(scoped.get('facetKind')).toBe('AUTHOR');
    expect(scoped.has('search')).toBe(false);
    await main.getByRole('button', { name: en ? 'Remove category filter' : '移除分类筛选' }).click();
    await expect.poll(() => reads.filter((url) => url.pathname === '/api/books').at(-1)?.searchParams.has('facetId')).toBe(false);
    await page.goto('/settings/series');
    const series = main.getByRole('link', { name: '顾秋', exact: true });
    await expect(series).toHaveAttribute('href', /sort=series_index/);
    for (const [name, expected] of [
      [en ? 'Tags' : '标签', '顾秋'], [en ? 'Publisher' : '出版社', 'P & Q'],
      [en ? 'Custom field values' : '自定义字段值', '签名本']
    ]) {
      await tabs.getByRole('link', { name, exact: true }).click();
      await expect(main.getByText(expected, { exact: true }).first()).toBeVisible();
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    }
    await page.goto('/settings/recognition?tab=providers');
    await expect(page).toHaveURL(/\/settings\/recognition\?tab=providers$/);
    await expect(main.getByText('Bangumi', { exact: true }).first()).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  });

  test(`a boolean false is a stored value, distinct from an empty field (${locale})`, async ({ page }) => {
    const en = locale === 'en-US';
    const { main, dialog, reads, writes } = await setup(page, locale);
    await page.goto('/settings/fields');
    await main.getByRole('link', { name: /签名本/ }).click();
    await expect(main.getByText(en ? 'No' : '否', { exact: true })).toBeVisible();
    await expect(main.getByText(en ? 'No value' : '未填写', { exact: true })).toBeVisible();
    await main.getByLabel(en ? 'Value status' : '填写状态', { exact: true }).click();
    await page.getByRole('option', { name: en ? 'No' : '否', exact: true }).click();
    await expect(main.getByRole('link', { name: '旧事' })).toHaveCount(0);
    await expect.poll(() => reads.at(-1)?.searchParams.get('status')).toBe('false');
    await main.getByRole('button', { name: /雪山/ }).click();
    await expect(dialog.getByRole('radio', { name: en ? 'No' : '否', exact: true })).toBeChecked();
    await dialog.getByRole('checkbox').check();
    await page.keyboard.press('Escape');
    await expect(dialog).toHaveCount(0);
    expect(writes).toHaveLength(0);
    await main.getByRole('button', { name: /雪山/ }).click();
    await dialog.getByRole('checkbox').check();
    await dialog.locator('button[type=submit]').click();
    await expect(dialog).toHaveCount(0);
    expect(writes[0].body).toEqual({ revision: 2, bookIds: ['one'], value: null });
  });
}


test('merge and rename keep the displayed scope and prevent stale edits', async ({ page }) => {
  const { main, dialog, writes } = await setup(page);
  await page.goto('/settings/authors?libraryId=a');
  await main.getByRole('checkbox', { name: '全选本页' }).check();
  await main.getByRole('button', { name: '合并所选 (2)' }).click();
  await expectCenteredDialog(page);
  await dialog.getByRole('radio', { name: /顾秋/ }).check();
  await dialog.getByRole('button', { name: '确认合并' }).click();
  await expect(dialog).toHaveCount(0);
  expect(writes[0].url.searchParams.getAll('version')).toEqual(['rev-1', 'rev-0']);
  expect(writes[0].url.searchParams.get('libraryId')).toBe('a');
  expect(writes[0].body).toEqual({ targetId: 'f1', kind: 'AUTHOR', sourceIds: ['f0'] });
  await expect(main.getByRole('button', { name: '合并所选', exact: true })).toBeDisabled();
  await page.route('**/api/library/facets/f1?**', (route) => route.fulfill({
    status: 422, json: { ok: false, error: { code: 'INVALID_FACET', message: '数据或可管理范围已变化，请刷新后重试' } }
  }));
  await main.getByRole('button', { name: '重命名「顾秋」' }).click();
  const input = dialog.getByRole('textbox');
  await expect(input).toBeFocused();
  await input.fill('顾秋月');
  await input.press('Enter');
  await expect(dialog.getByRole('alert')).toContainText('刷新后重试');
  await expect(input).toHaveValue('顾秋月');
  await dialog.getByRole('button', { name: '取消' }).click();
  await expect(main.getByRole('link', { name: '顾秋', exact: true })).toBeVisible();
});

test('publishers target an individual resource and keep the return search', async ({ page }) => {
  const { main, reads, writes, dialog } = await setup(page);
  await page.goto('/settings/publishers?libraryId=a&search=P');
  await main.getByRole('link', { name: 'P & Q', exact: true }).click();
  await main.getByRole('button', { name: '清空「雪山 PDF」' }).click();
  expect(reads.at(-1)?.searchParams.get('name')).toBe('P & Q');
  await expect(dialog.getByText('1 个资源', { exact: true })).toBeVisible();
  await dialog.getByRole('button', { name: '确认清空' }).click();
  await expect(dialog).toHaveCount(0);
  expect(writes[0].body).toEqual({
    resourceId: 'PDF', name: null, libraryId: 'a', selection: [{ name: 'P & Q', resources: 1, updatedAt }]
  });
  await main.getByRole('link', { name: '返回出版社' }).click();
  await expect(main.getByRole('search').getByRole('textbox')).toHaveValue('P');
});

test('new fields accept a typed definition and bulk selection resets on a library switch', async ({ page }) => {
  const { main, dialog, writes } = await setup(page);
  await page.goto('/settings/fields');
  await expect(main.getByRole('button', { name: /新建字段|重命名|删除/ })).toHaveCount(0);
  await main.getByRole('link', { name: '管理字段定义' }).click();
  await expect(page).toHaveURL(/\/settings\/library\?tab=fields$/);
  await expect(main.getByRole('link', { name: '字段定义' })).toHaveAttribute('aria-current', 'page');
  const create = main.getByRole('button', { name: '新建字段' });
  const refresh = main.getByRole('button', { name: '刷新', exact: true });
  await expect(refresh).toBeEnabled();
  const positions = await Promise.all([create.boundingBox(), refresh.boundingBox()]);
  expect(positions[0]?.y).toBe(positions[1]?.y);
  await create.click();
  await dialog.getByRole('textbox').fill(' 签名本 ');
  await dialog.getByLabel('字段类型', { exact: true }).click();
  await page.getByRole('option', { name: '是非', exact: true }).click();
  await dialog.getByRole('button', { name: '创建字段' }).click();
  await expect(main.getByRole('heading', { name: '签名本' })).toBeVisible();
  await expect(main.getByRole('link', { name: '返回字段定义' })).toHaveAttribute('href', '/settings/library?tab=fields');
  await expect(main.getByRole('link', { name: '自定义字段值' })).toHaveAttribute('aria-current', 'page');
  expect(writes[0].body).toEqual({ name: '签名本', kind: 'BOOLEAN' });
  await main.getByRole('checkbox', { name: '选择《旧事》' }).check();
  await main.getByLabel('筛选书库', { exact: true }).click();
  await page.getByRole('option', { name: '文库 A' }).click();
  await expect(main.getByRole('checkbox', { name: '选择《旧事》' })).not.toBeChecked();
  await main.getByRole('checkbox', { name: '全选本页' }).check();
  await main.getByRole('button', { name: '批量填写 (2)' }).click();
  await expectCenteredDialog(page);
  await expect(dialog.getByText(/已有值会被覆盖/)).toBeVisible();
  await dialog.getByRole('radio', { name: '否', exact: true }).check();
  await dialog.getByRole('button', { name: '保存字段值' }).click();
  await expect(dialog).toHaveCount(0);
  expect(writes[1].body).toEqual({ revision: 2, bookIds: ['one', 'two'], value: 'false' });
});

test('source settings prompt for missing fields and never display an existing credential', async ({ page }) => {
  const { main, dialog, writes } = await setup(page);
  await page.goto('/settings/recognition?tab=providers');
  await main.getByRole('switch', { name: '启用AI' }).click();
  await expect(dialog.getByRole('status')).toContainText('模型');
  await expect(dialog.getByRole('button', { name: '保存并测试' })).toBeDisabled();
  await page.keyboard.press('Escape');
  expect(writes).toHaveLength(0);
  await main.getByRole('button', { name: '上移Bangumi' }).click();
  await expect(main.getByRole('listitem').first()).toContainText('Bangumi');
  expect(writes[0].body).toEqual({ items: [
    { providerId: 'bangumi', enabled: true }, { providerId: 'ai', enabled: false }
  ] });
  await main.getByTestId('metadata-provider-bangumi').getByRole('button', { name: '配置' }).click();
  await expectCenteredDialog(page);
  const credential = dialog.locator('input[type=password]');
  await expect(credential).toHaveValue('');
  await expect(credential).toHaveAttribute('placeholder', '已配置，留空表示不修改');
  await credential.fill('new-credential');
  await dialog.getByRole('button', { name: '保存并测试' }).click();
  await expect(dialog.getByRole('status')).toHaveText('连接正常');
  await expect(credential).toHaveValue('');
  await dialog.getByRole('checkbox', { name: /清除已存/ }).check();
  await expect(credential).toBeDisabled();
  await dialog.getByRole('button', { name: '保存配置' }).click();
  await expect(dialog).toHaveCount(0);
  expect(writes.slice(1).map(({ method }) => method)).toEqual(['PATCH', 'POST', 'PATCH']);
  expect(writes[1].body).toEqual({ config: { token: 'new-credential' }, clearSecrets: [] });
  expect(writes[3].body).toEqual({ config: { token: '' }, clearSecrets: ['token'] });
});

test('a malformed response surfaces a retry action and restricted managers can only fill values', async ({ page }) => {
  const { main } = await setup(page);
  await page.route('**/api/auth/me', (route) => route.fulfill(ok({
    user: { id: 'manager', role: 'member', account: 'test', name: 'Manager', locale: 'zh-CN' },
    authorization: { isAdmin: false, canManageSystem: true, authzVersion: 1 }
  })));
  await page.route('**/api/management/library/custom-fields?**', (route) =>
    route.fulfill(ok({ items: [{ ...field, kind: 'RAW' }], total: 1 })), { times: 1 });
  await page.goto('/settings/fields');
  await expect(main.getByText('读取元数据失败')).toBeVisible();
  await main.getByRole('button', { name: '重试' }).click();
  const link = main.getByRole('link', { name: /签名本/ });
  await expect(link).toBeVisible();
  await expect(main.getByRole('button', { name: /新建字段|重命名|删除/ })).toHaveCount(0);
  await link.click();
  await expect(main.getByRole('button', { name: /编辑《旧事》/ })).toBeEnabled();
  for (const url of ['/settings/library?tab=fields', '/settings/services?tab=mcp']) {
    await page.goto(url);
    await expect(page).toHaveURL(/\/forbidden$/);
  }
});


test('metadata management retains category read-only and version checks after removing category settings', async ({ page }) => {
  const { dialog, writes } = await setup(page);
  await page.goto('/settings/authors');
  await expect(page.getByRole('checkbox', { name: '选择「共有」' })).toBeDisabled();
  await page.getByRole('button', { name: '重命名「顾秋」' }).click();
  await dialog.getByRole('textbox').fill('顾秋月');
  await dialog.getByRole('button', { name: '保存更改', exact: true }).click();
  await expect(dialog).toHaveCount(0);
  expect(writes[0].url.searchParams.getAll('version')).toEqual(['rev-1']);
  expect(writes[0].body).toEqual({ name: '顾秋月' });
});
