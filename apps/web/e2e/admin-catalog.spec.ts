import { expect, test, type Page } from '@playwright/test';
import { adminSession } from './fixtures/admin-session';

const added = '2026-09-21T03:00:00Z';
function book(id: string, title: string) {
  return {
    id, title, author: '秋', libraryName: '文库 A', statusValue: 'UNREAD', lastReadAt: null, importedAt: added,
    coverUrl: '', coverStatus: 'PENDING', seriesName: null, seriesIndex: null, tags: ['书签'], formats: ['EPUB'],
    resourceImportSummary: { ready: 1, pending: 0, failed: 0, failedFiles: 0 }
  };
}

const first = book('one', '雪山');
const second = book('two', '旧事');
const ok = (data: unknown) => ({ json: { ok: true, data } });

async function setup(page: Page, locale = 'zh-CN') {
  await adminSession(page, locale);
  const reads: URL[] = [];
  const writes: unknown[] = [];
  await page.route('**/api/books?**', (route) => {
    const url = new URL(route.request().url());
    reads.push(url);
    const index = Number(url.searchParams.get('page'));
    const size = Number(url.searchParams.get('pageSize'));
    const books = index === 1 ? [first] : [second];
    return route.fulfill(ok({ books, total: 21, totalPages: 2, page: index, pageSize: size }));
  });
  await page.route('**/api/library/filter-options?**', (route) => route.fulfill(ok({
    query: '', source: 'tags', options: [], hasMore: false, indexReady: true
  })));
  await page.route('**/api/library/filter-schema', (route) => route.fulfill(ok({
    maxConditions: 30, fields: [{ key: 'title', label: '书名', type: 'text', group: '图书', options: [], operators: ['contains'] }]
  })));
  await page.route('**/api/library/operations/books/**', (route) => {
    writes.push(route.request().postDataJSON());
    return route.fulfill(ok({ updated: 1, changedValues: 1, operation: { id: 'saved' } }));
  });
  await page.route('**/api/management/library/**', (route) => {
    const url = new URL(route.request().url());
    const result = (items: unknown[]) => route.fulfill(ok({ items, hasMore: false }));
    reads.push(url);
    switch (url.pathname.split('/').at(-1)) {
      case 'edition-groups': return result([{ key: '雪山', title: '雪山', books: 2, libraries: 1, author: '秋', authors: 2 }]);
      case 'editions': return result([first, second].map((item) => ({
        ...item, path: item.title + '.epub', ready: 1,
        resources: [{ format: 'EPUB', title: item.title, language: 'zh', isbn: null, pages: null, publisher: '新月', published: '2025' }]
      })));
      case 'resource-formats': return route.fulfill(ok(['EPUB']));
      case 'resources': return result([{
        id: 'res', bookId: 'one', bookTitle: '雪山', libraryName: '文库 A', title: '卷一', format: 'EPUB',
        path: '卷一.epub', enabled: true, state: 'READY', files: 2, failedFiles: 1, sizeBytes: 2048
      }]);
      case 'assets': return result([
        { id: 'a/1', role: 'PRIMARY', state: 'READY', canDownload: true, path: '原件/卷一.epub', sizeBytes: 2048 },
        { id: 'a/2', role: 'SIDECAR', state: 'FAILED', canDownload: false, path: '原件/卷一.nfo', sizeBytes: null }
      ]);
      default: return route.fulfill({ status: 404 });
    }
  });
  return { main: page.locator('main').first(), reads, writes };
}

for (const locale of ['zh-CN', 'en-US']) {
  test(`books keep selection across pages and views and preserve manual comparison order (${locale})`, async ({ page }) => {
    const en = locale === 'en-US';
    const { main, reads, writes } = await setup(page, locale);
    await page.goto('/admin?page=books&libraryId=a&search=name');
    await main.getByRole('checkbox', { name: /雪山/ }).check();
    await main.getByRole('link', { name: en ? 'Next Page' : '下一页' }).click();
    await main.getByRole('checkbox', { name: /旧事/ }).check();
    await main.getByRole('link', { name: en ? 'Table view' : '表格管理' }).click();
    await expect(main.getByRole('table')).toBeVisible();
    await expect(main.getByRole('checkbox', { name: /旧事/ })).toBeChecked();
    expect(new URL(page.url()).searchParams.get('search')).toEqual('name');
    expect(reads.filter((url) => url.pathname === '/api/books').every((url) =>
      url.searchParams.get('view') === 'admin' && url.searchParams.get('libraryId') === 'a')).toBe(true);
    await main.getByRole('link', { name: en ? 'Compare' : '对比版本', exact: true }).click();
    await expect(main.getByRole('article')).toHaveCount(2);
    expect(reads.at(-1)?.searchParams.getAll('bookId')).toEqual(['one', 'two']);
    expect(reads.at(-1)?.searchParams.has('libraryId')).toBe(false);
    await main.getByRole('navigation').first().getByRole('link', { name: en ? 'Bulk edit' : '批量编辑' }).click();
    await expect(main.getByText(en ? '2 books selected' : '已选 2 本')).toBeVisible();
    await main.locator('summary').click();
    await main.locator('details').getByRole('button', { name: /雪山/ }).click();
    await main.getByRole('button', { name: en ? 'Batch update metadata' : '批量更新元数据', exact: true }).click();
    const dialog = page.getByRole('dialog');
    await expect(dialog).toBeVisible();
    await dialog.getByRole('checkbox').first().check();
    await dialog.locator('input:not([type])').first().fill('夏');
    await dialog.locator('footer button').last().click();
    await expect(dialog).toHaveCount(0);
    expect(writes).toEqual([{ ids: ['two'], fields: { author: '夏' }, addTags: [], removeTags: [] }]);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  });

  test(`edition candidates open the scoped resource and lazily fetch authorized files (${locale})`, async ({ page }) => {
    const en = locale === 'en-US';
    const { main, reads } = await setup(page, locale);
    await page.goto('/admin?page=editions&libraryId=a');
    await main.getByRole('link', { name: /雪山/ }).click();
    await expect(main.getByRole('article')).toHaveCount(2);
    expect(reads.at(-1)?.searchParams.get('key')).toBe('雪山');
    expect(reads.at(-1)?.searchParams.get('libraryId')).toBe('a');
    await main.getByRole('article').first().getByRole('link', { name: en ? 'Files and resources' : '文件与资源' }).click();
    await expect(main.getByText(en ? 'With errors' : '有异常', { exact: true })).toBeVisible();
    expect(reads.some((url) => url.pathname.endsWith('/assets'))).toBe(false);
    expect(reads.find((url) => url.pathname.endsWith('/resources'))?.searchParams.get('bookId')).toBe('one');
    await main.getByRole('button', { name: en ? '2 files' : '2 个文件' }).click();
    await expect(main.getByText('原件/卷一.nfo')).toBeVisible();
    expect(reads.at(-1)?.searchParams.get('resourceId')).toBe('res');
    await expect(main.locator('a[download]')).toHaveCount(1);
    await expect(main.locator('a[download]')).toHaveAttribute('href', '/api/assets/a%2F1?download=true');
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  });
}

test('advanced search, sorting, saved table columns, edit cancellation and retry', async ({ page, isMobile }) => {
  if (!isMobile) await page.setViewportSize({ width: 1024, height: 800 });
  const { main, reads, writes } = await setup(page);
  const button = (name: string) => main.getByRole('button', { name, exact: true });
  await page.goto('/admin?page=table');
  await button('高级筛选').click();
  await button('添加条件').click();
  const form = main.getByRole('region', { name: '智能组合筛选' });
  expect(await form.evaluate((element) => element.scrollWidth <= element.clientWidth)).toBe(true);
  await expect(button('应用筛选')).toBeDisabled();
  await main.getByRole('textbox', { name: '书名筛选值' }).fill('雪&山');
  await button('应用筛选').click();
  await expect(button('筛选 (1)')).toBeVisible();
  await main.getByRole('columnheader', { name: '书名' }).getByRole('button').click();
  await expect(main.getByRole('columnheader', { name: '书名' })).toHaveAttribute('aria-sort', 'ascending');
  expect(reads.at(-1)?.searchParams.get('filters')).toEqual(JSON.stringify({
    combinator: 'ALL', conditions: [{ field: 'title', operator: 'contains', value: '雪&山' }]
  }));
  expect(reads.at(-1)?.searchParams.get('sort')).toBe('title');
  await button('显示列').click();
  await main.getByRole('checkbox', { name: '标签' }).check();
  await page.reload();
  await expect(main.getByRole('columnheader', { name: '标签' })).toBeVisible();
  await button('编辑《雪山》的作者').click();
  await main.getByRole('textbox', { name: '作者', exact: true }).fill('冬');
  await button('取消').click();
  expect(writes).toHaveLength(0);
  await page.route('**/api/books?**', (route) => route.fulfill({ status: 503 }), { times: 1 });
  await button('刷新').click();
  await expect(main.getByRole('alert')).toContainText('读取图书管理数据失败');
  await button('重试').click();
  await expect(button('编辑《雪山》的作者')).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});

test('bulk preview is invalidated on edits and cancellation never deletes files', async ({ page }) => {
  const { main, writes } = await setup(page);
  await page.route('**/api/library/operations/books/find-replace-preview', (route) => route.fulfill(ok({
    changedBooks: 1, changedValues: 1, items: [{ bookId: first.id, title: first.title, before: '雪山', after: '冰山' }]
  })));
  await page.goto('/admin?page=bulk');
  await main.getByRole('checkbox', { name: /雪山/ }).check();
  await main.getByRole('button', { name: '查找替换' }).click();
  const dialog = page.getByRole('dialog');
  const apply = dialog.getByRole('button', { name: '确认替换' });
  await expect(apply).toBeDisabled();
  await dialog.getByRole('textbox', { name: /查找内容/ }).fill('雪');
  await dialog.locator('textarea').fill('冰');
  await dialog.getByRole('button', { name: '生成预览' }).click();
  await expect(apply).toBeEnabled();
  await dialog.locator('textarea').fill('高');
  await expect(apply).toBeDisabled();
  await dialog.getByRole('button', { name: '取消' }).click();
  await main.getByRole('button', { name: '删除图书' }).click();
  await expect(dialog.getByRole('button', { name: '删除源文件' })).toBeDisabled();
  await dialog.getByPlaceholder('永久删除').fill('永久删除');
  await expect(dialog.getByRole('button', { name: '删除源文件' })).toBeEnabled();
  await dialog.getByRole('button', { name: '取消' }).click();
  await expect(main.getByRole('checkbox', { name: /雪山/ })).toBeChecked();
  expect(writes).toHaveLength(0);
});

test('changing the library cancels the old request and revocation hides the catalog', async ({ page }) => {
  const { main } = await setup(page);
  // Hold the original books response until the next library scope has been rendered.
  let release = () => {};
  const held = new Promise<void>((resolve) => { release = resolve; });
  const firstRequest = page.waitForRequest((request) => new URL(request.url()).pathname === '/api/books');
  await page.route('**/api/books?**', async (route) => {
    const library = new URL(route.request().url()).searchParams.get('libraryId');
    if (!library) await held;
    await route.fulfill(ok({
      page: 1, pageSize: 20, total: 1, totalPages: 1, books: [library ? second : first]
    }));
  });
  await page.goto('/admin?page=books');
  await firstRequest;
  await main.getByRole('button', { name: '筛选书库' }).click();
  await page.getByRole('option', { name: '文库 A' }).click();
  await expect(main.getByRole('checkbox', { name: /旧事/ })).toBeVisible();
  release();
  await expect(main.getByRole('checkbox', { name: /雪山/ })).toHaveCount(0);
  await page.route('**/api/books?**', (route) => route.fulfill({ status: 403 }));
  await main.getByRole('button', { name: '刷新' }).click();
  await expect(page).toHaveURL(/\/forbidden/);
  await expect(page.getByRole('checkbox', { name: /旧事/ })).toHaveCount(0);
});

test('bulk shortcut appears only after the controls leave the viewport and returns to them', async ({ page }) => {
  const { main } = await setup(page);
  const books = Array.from({ length: 20 }, (_, i) => book(String(i), '图书 ' + i));
  await page.route('**/api/books?**', (route) => route.fulfill(ok({
    books, total: 20, totalPages: 1, page: 1, pageSize: 20
  })));
  await page.goto('/admin?page=bulk');
  await main.getByRole('checkbox', { name: '全选本页' }).check();
  const shortcut = main.locator('a[href="#batch-options"]');
  const controls = main.locator('#batch-options');
  await expect(controls).toBeInViewport();
  await expect(shortcut).toHaveCount(0);
  await main.getByRole('checkbox', { name: /图书 19/ }).scrollIntoViewIfNeeded();
  await expect(shortcut).toBeVisible();
  await shortcut.click();
  await expect(controls).toBeInViewport();
  await expect(shortcut).toHaveCount(0);
  await expect(main.getByText('已选 20 本')).toBeVisible();
});

test('moving the current selection to trash never invokes file deletion', async ({ page }) => {
  const { main, writes } = await setup(page);
  const changes: unknown[] = [];
  await page.route('**/api/management/library/trash', (route) => {
    changes.push(route.request().postDataJSON());
    return route.fulfill(ok({ changed: 2 }));
  });
  await page.goto('/admin?page=books');
  await main.getByRole('checkbox', { name: /雪山/ }).check();
  await main.getByRole('link', { name: '下一页' }).click();
  await main.getByRole('checkbox', { name: /旧事/ }).check();
  const trash = main.getByRole('button', { name: '移入回收站' });
  await trash.click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText('雪山');
  await expect(dialog).toContainText('旧事');
  await dialog.getByRole('button', { name: '取消' }).click();
  expect(changes).toEqual([]);
  await trash.click();
  await dialog.getByRole('button', { name: '确认移入' }).click();
  await expect(trash).toHaveCount(0);
  expect(changes).toEqual([{ action: 'trash', bookIds: ['one', 'two'] }]);
  expect(writes).toEqual([]);
});
