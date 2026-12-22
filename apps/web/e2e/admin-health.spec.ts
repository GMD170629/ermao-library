import { expect, test, type Page } from '@playwright/test';
import { adminSession } from './fixtures/admin-session';

const ok = (data: unknown) => ({ json: { ok: true, data } });
const base = '/api/management/library/health/';
const book = { id: 'book1', title: '书卷一', author: '作家', libraryName: '文库 A' };
const file = { bookId: book.id, title: book.title, libraryName: book.libraryName, path: '旧书/第一卷.pdf', issue: 'pdf' };

function controls(page: Page) {
  const main = page.locator('main').first();
  return {
    main,
    link: (name: string) => main.getByRole('link', { name, exact: true }),
    button: (name: string) => main.getByRole('button', { name, exact: true }),
    fits: async () => expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  };
}

for (const locale of ['zh-CN', 'en-US']) {
  test('health groups, scope, volume links and resource checks in ' + locale, async ({ page, isMobile }) => {
    if (isMobile) await page.setViewportSize({ width: 320, height: 800 });
    const en = locale === 'en-US';
    await adminSession(page, locale);
    const reads: URL[] = [];
    await page.route('**' + base + '**', async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      reads.push(url);
      expect(request.method()).toBe('GET');
      const params = url.searchParams;
      if (url.pathname.endsWith('/duplicates')) {
        const key = params.get('match') === 'isbn' ? '9780306406157' : 'book1';
        const second = params.get('page') === '2';
        const members = (second ? [1, 5] : [1, 2, 3, 4]).map((n) => ({
          ...book, id: 'book' + n, path: '书卷' + n + '.epub'
        }));
        return route.fulfill(ok({ items: [{ key, books: 5, members }], hasMore: params.has('group') && !second }));
      }
      if (url.pathname.endsWith('/gaps')) return route.fulfill(ok({
        items: [
          { source: 'series', name: '海岸 & 旅行', bookId: null, libraryName: null, previous: 2, following: 4 },
          { source: 'volumes', name: '漫画全集', bookId: 'c', libraryName: '文库 A', previous: 1, following: 5 }
        ], hasMore: false
      }));
      const fields = url.pathname.endsWith('/quality')
        ? ['unreadable', 'failed', 'empty', 'pages', 'audio'] : ['title', 'author', 'cover', 'description', 'tags', 'seriesIndex'];
      const reason = url.pathname.endsWith('/quality') ? 'failed' : 'seriesIndex';
      return route.fulfill(ok({
        items: [{ ...book, issues: [reason] }], counts: fields.map((issue) => ({ issue, count: issue === reason ? 1 : 0 })),
        total: 1, affected: 1
      }));
    });
    const { main, link, button, fits } = controls(page);
    await page.goto('/admin?page=duplicates&libraryId=a');
    await expect(main.getByRole('heading', { name: en ? 'Library health' : '书库体检' })).toBeVisible();
    await expect(link(en ? 'Compare' : '对比版本')).toHaveAttribute('href', /bookId=book1&bookId=book2&bookId=book3&bookId=book4/);
    const match = button(en ? 'Match by' : '匹配依据');
    const library = button(en ? 'Filter by library' : '筛选书库');
    if (isMobile) {
      for (const trigger of [match, library]) {
        const label = trigger.locator('span.truncate');
        expect(await label.evaluate((node) => node.scrollWidth <= node.clientWidth)).toBe(true);
      }
    }
    await match.click();
    await page.getByRole('option', { name: 'ISBN' }).click();
    await expect(main.getByText('ISBN 9780306406157')).toBeVisible();
    await link(en ? 'View all books in this group' : '查看组内全部图书').click();
    await link(en ? 'Next Page' : '下一页').click();
    await expect(link(en ? 'Compare' : '对比版本')).toHaveAttribute('href', /bookId=book1&bookId=book5/);
    await fits();
    await link(en ? 'Missing volumes' : '系列缺卷').click();
    await expect(main.getByText(en ? 'Missing 2–4' : '缺第 2–4 卷')).toBeVisible();
    const series = await link(en ? 'View series' : '查看系列').getAttribute('href');
    const params = new URL(series ?? '', page.url()).searchParams;
    expect(params.get('libraryId')).toBe('a');
    expect(params.get('sort')).toBe('series_index');
    expect(JSON.parse(params.get('filters') ?? '{}').conditions[0].value).toBe('海岸 & 旅行');
    await expect(link(en ? 'View volumes' : '查看分卷')).toHaveAttribute('href', /page=resources&bookId=c/);
    await fits();
    await link(en ? 'Add series numbers' : '补充系列序号').click();
    await expect(button(en ? 'Edit missing details for “书卷一”' : '补充《书卷一》的信息')).toBeVisible();
    expect(reads.at(-1)?.searchParams.get('issue')).toBe('seriesIndex');
    await link(en ? 'Content quality' : '内容质量').click();
    await expect(link(en ? 'View resources' : '查看资源')).toHaveAttribute('href', '/admin?page=resources&bookId=book1');
    expect(reads.every((url) => url.searchParams.get('libraryId') === 'a')).toBe(true);
    await fits();
  });
}

test('file checks are manual, share results, resume after failure and discard stale responses', async ({ page }) => {
  await adminSession(page, 'zh-CN');
  const requests: string[] = [];
  let resume: () => void = () => {};
  const delayed = new Promise<void>((resolve) => { resume = resolve; });
  await page.route('**' + base + 'files**', async (route) => {
    const request = route.request();
    const params = new URL(request.url()).searchParams;
    expect(request.method()).toBe('GET');
    const after = params.get('after') ?? '';
    requests.push(after);
    if (!after) return route.fulfill(ok({ total: 5, checked: 2, textSamples: 0, nextCursor: 'n2', items: [file] }));
    if (requests.length === 2) {
      await delayed;
      return route.fulfill(ok({
        total: null, checked: 3, textSamples: 0, nextCursor: null, items: [{ ...file, title: '过期结果' }]
      }));
    }
    if (requests.length === 3) return route.fulfill({ status: 503 });
    return route.fulfill(ok({
      total: null, checked: 3, textSamples: 1, nextCursor: null, items: [
        { ...file, title: '旧藏书', path: '已移动.pdf', issue: 'missing' },
        { ...file, title: '目录离线', path: '挂载目录.cbz', issue: 'root' },
        { ...file, title: '信件', path: '资料.txt', issue: 'blank' }
      ]
    }));
  });
  const { main, link, button, fits } = controls(page);
  await page.goto('/admin?page=damaged&libraryId=a');
  await expect(button('开始检查')).toBeVisible();
  expect(requests).toEqual([]);
  await button('开始检查').click();
  await expect.poll(() => requests.length).toEqual(2);
  await button('暂停检查').click();
  await expect(main.getByText('检查已暂停')).toBeVisible();
  await button('继续检查').click();
  await expect(main.getByRole('alert')).toContainText('本批次读取失败');
  await expect(main.getByText('书卷一')).toBeVisible();
  await button('继续检查').click();
  await expect(main.getByText('已检查 5 / 5 个文件')).toBeVisible();
  resume();
  await expect(main.getByText('检查完成')).toBeVisible();
  await expect(main.getByText('过期结果')).toHaveCount(0);
  await link('丢失文件').click();
  await expect(main.getByText('旧藏书')).toBeVisible();
  await expect(main.getByText('目录离线')).toHaveCount(0);
  await main.getByRole('link', { name: /待确认/ }).click();
  await expect(main.getByText('根目录为空或不可用', { exact: true })).toBeVisible();
  await main.getByRole('link', { name: /TXT 异常/ }).click();
  await expect(main.getByText('已抽查 1 个 TXT 文件')).toBeVisible();
  await expect(main.getByText('正文为空白')).toBeVisible();
  await fits();
  const search = main.getByRole('textbox', { name: '搜索书名、书库或路径' });
  await search.fill('missing title');
  await search.press('Enter');
  await expect(main.getByText('没有匹配的体检记录')).toBeVisible();
  await button('清空搜索').click();
  await expect(main.getByText('信件')).toBeVisible();
  const download = page.waitForEvent('download');
  await button('导出异常 CSV').click();
  expect((await download).suggestedFilename()).toBe('书库体检-文件异常.csv');
  await button('筛选书库').click();
  await page.getByRole('option', { name: '全部书库' }).click();
  await expect(button('开始检查')).toBeVisible();
  await expect(main.getByText('信件')).toHaveCount(0);
  expect(requests).toEqual(['', 'n2', 'n2', 'n2']);
  await fits();
});

test('missing information opens one keyboard-accessible editor and refreshes the filtered list', async ({ page }) => {
  await adminSession(page, 'zh-CN');
  let author = '';
  const writes: unknown[] = [];
  await page.route('**' + base + 'incomplete**', (route) => {
    const fields = ['title', 'author', 'cover', 'description', 'tags', 'seriesIndex'];
    const total = author ? 0 : 1;
    return route.fulfill(ok({
      items: author ? [] : [{ ...book, author: null, issues: ['author'] }], total, affected: total,
      counts: fields.map((issue) => ({ issue, count: issue === 'author' ? total : 0 }))
    }));
  });
  await page.route('**/api/books/book1', (route) => {
    if (route.request().method() === 'PATCH') {
      const body = route.request().postDataJSON();
      writes.push(body);
      author = body.author;
    }
    return route.fulfill(ok({ book: { ...book, author, sourceNodeId: 'node', resources: [], tags: [] } }));
  });
  await page.route('**/api/library/filter-options?**', (route) => route.fulfill(ok({ options: [], hasMore: false })));
  const { main, button } = controls(page);
  await page.goto('/admin?page=incomplete&issue=author&libraryId=a');
  const edit = button('补充《书卷一》的信息');
  await edit.click();
  const dialog = page.getByRole('dialog', { name: '编辑图书元数据' });
  await expect(dialog.getByRole('button', { name: '关闭编辑' })).toBeFocused();
  await page.keyboard.press('Shift+Tab');
  await expect(dialog.getByRole('button', { name: '保存信息' })).toBeFocused();
  await page.keyboard.press('Escape');
  await expect(edit).toBeFocused();
  expect(writes).toEqual([]);
  await edit.click();
  await dialog.getByLabel('作者', { exact: true }).fill('林雪');
  await dialog.getByRole('button', { name: '保存信息' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(main.getByText('没有匹配的体检记录')).toBeVisible();
  await expect(main.getByText('待补充 0 本')).toBeVisible();
  expect(writes).toEqual([{ title: book.title, author: '林雪', description: '', seriesIndex: null, seriesName: null }]);
});

test('denied file access clears previous findings and never shows a clean result', async ({ page }) => {
  await adminSession(page, 'zh-CN');
  await page.route('**' + base + 'files**', (route) =>
    new URL(route.request().url()).searchParams.has('after')
      ? route.fulfill({ status: 403, json: { ok: false, error: { code: 'FORBIDDEN' } } })
      : route.fulfill(ok({ total: 2, checked: 1, textSamples: 0, nextCursor: 'n1', items: [file] })));
  const { main, button } = controls(page);
  await page.goto('/admin?page=damaged');
  await button('开始检查').click();
  await expect(page).toHaveURL(/\/forbidden/);
  await expect(main.getByText('书卷一')).toHaveCount(0);
});
