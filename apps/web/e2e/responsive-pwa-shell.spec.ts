import { createServer, type Server } from 'node:http';
import { expect, test, type Locator, type Page, type Route } from '@playwright/test';

type ApiRouteOverride = (route: Route, url: URL) => Promise<boolean>;

async function expectMenuHorizontallyAlignedToAnchor(page: Page, anchor: Locator, menu: Locator) {
  await expect.poll(async () => {
    const [anchorBounds, menuBounds] = await Promise.all([anchor.boundingBox(), menu.boundingBox()]);
    if (!anchorBounds || !menuBounds) return null;
    const viewportWidth = await page.evaluate(() => window.innerWidth);
    const idealLeft = anchorBounds.x + anchorBounds.width / 2 - menuBounds.width / 2;
    const expectedLeft = Math.max(12, Math.min(idealLeft, viewportWidth - menuBounds.width - 12));
    return Math.round(menuBounds.x - expectedLeft);
  }).toBe(0);
}

async function mockWebAppApi(page: Page, override?: ApiRouteOverride) {
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const pathname = url.pathname;
    if (override && await override(route, url)) return;
    if (pathname.endsWith('/api/auth/me')) {
      await route.fulfill({
        json: {
          ok: true,
          data: {
            user: { id: 'web-user', account: 'web@example.com', name: 'Web', role: 'admin' },
            authorization: {
              isAdmin: true,
              canManageSystem: true,
              allLibraryScopes: true,
              libraryIds: [],
              canViewManualImports: true,
              authzVersion: 1
            }
          }
        }
      });
      return;
    }
    if (pathname.endsWith('/api/dashboard/continue-reading')) {
      await route.fulfill({ json: { ok: true, data: { item: null } } });
      return;
    }
    if (pathname.endsWith('/api/dashboard/recent-reading') || pathname.endsWith('/api/dashboard/recent-books') || pathname.endsWith('/api/books')) {
      await route.fulfill({ json: { ok: true, data: { books: [], total: 0 } } });
      return;
    }
    if (pathname.endsWith('/api/shelves') || pathname.endsWith('/api/shelves/navigation')) {
      await route.fulfill({ json: { ok: true, data: { shelves: [{ id: 'to-read', name: '待读', kind: 'STATIC', pinned: true, collectionIds: [] }] } } });
      return;
    }
    if (pathname.endsWith('/api/library/navigation-sources')) {
      await route.fulfill({ json: { ok: true, data: { sources: [
        { id: 'main-library', name: '主书库' }, { id: 'comic-library', name: '漫画库' }
      ] } } });
      return;
    }
    if (pathname.endsWith('/api/library/filter-schema')) {
      await route.fulfill({
        json: {
          ok: true,
          data: {
            fields: [{
              key: 'library',
              label: '书库',
              group: '来源与归档',
              type: 'select',
              operators: ['equals'],
              options: [
                { value: 'main-library', label: '主书库' },
                { value: 'comic-library', label: '漫画库' }
              ]
            }],
            maxConditions: 30
          }
        }
      });
      return;
    }
    if (pathname.endsWith('/api/library/filter-options')) {
      const source = url.searchParams.get('source') ?? 'tags';
      const query = url.searchParams.get('query') ?? '';
      await route.fulfill({
        json: {
          ok: true,
          data: {
            source,
            query,
            options: source === 'tags' ? [{ value: '历史', label: '历史', count: 4 }] : [],
            hasMore: false,
            indexReady: true
          }
        }
      });
      return;
    }
    await route.fulfill({ json: { ok: true, data: {} } });
  });
}

test.beforeEach(async ({ context, page }) => {
  await context.addCookies([{ name: 'shuku_session', value: 'web-session', domain: '127.0.0.1', path: '/' }]);
  await context.addInitScript(() => localStorage.setItem('shuku:pwa:install-dismissed:web-user', '1'));
  await mockWebAppApi(page);
});

test('smart filter searches high-cardinality author options only after edited input', async ({ page }) => {
  let optionRequests = 0;
  const filteredBookRequests: URL[] = [];
  await page.route('**/api/library/filter-schema', async (route) => {
    await route.fulfill({
      json: {
        ok: true,
        data: {
          fields: [{
            key: 'author',
            label: '作者',
            group: '图书元数据',
            type: 'select',
            operators: ['equals'],
            optionSource: 'authors',
            allowCustom: true,
            options: []
          }],
          maxConditions: 30
        }
      }
    });
  });
  await page.route('**/api/library/filter-options?**', async (route) => {
    optionRequests += 1;
    const requestUrl = new URL(route.request().url());
    expect(requestUrl.searchParams.get('source')).toBe('authors');
    expect(requestUrl.searchParams.get('query')).toBe('哆啦A梦');
    expect(requestUrl.searchParams.get('limit')).toBe('20');
    await route.fulfill({
      json: {
        ok: true,
        data: {
          source: 'authors',
          query: '哆啦A梦',
          options: [{ value: '哆啦A梦', label: '哆啦A梦', count: 3 }],
          hasMore: false,
          indexReady: true
        }
      }
    });
  });
  await page.route('**/api/books?**', async (route) => {
    const requestUrl = new URL(route.request().url());
    if (requestUrl.searchParams.has('filters')) filteredBookRequests.push(requestUrl);
    await route.fulfill({ json: { ok: true, data: { books: [], total: 0 } } });
  });

  await page.goto('/library');
  await page.getByRole('button', { name: '管理图书', exact: true }).click();
  await page.getByRole('button', { name: '更多筛选' }).click();
  await page.getByRole('button', { name: '添加第一个筛选条件' }).click();
  const authorInput = page.getByRole('combobox', { name: '作者筛选值' });
  await authorInput.focus();
  await page.waitForTimeout(300);
  expect(optionRequests).toBe(0);

  await authorInput.pressSequentially('哆啦A梦', { delay: 20 });
  expect(optionRequests).toBe(0);
  expect(filteredBookRequests).toHaveLength(0);
  await expect.poll(() => optionRequests).toBe(1);
  await expect.poll(() => filteredBookRequests.length).toBe(1);
  expect(filteredBookRequests[0]?.searchParams.get('filters')).toContain('"value":"哆啦A梦"');
  await page.getByRole('option', { name: '哆啦A梦 · 3' }).click();
  await expect(authorInput).toHaveValue('哆啦A梦');
  await page.waitForTimeout(300);
  expect(optionRequests).toBe(1);
  expect(filteredBookRequests).toHaveLength(1);
});

test('PWA launch parameters keep the responsive web shell on mobile widths', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/?source=pwa');

  await expect(page).toHaveURL(/\/?\?source=pwa$/);
  await expect(page.getByRole('heading', { name: '主页' })).toBeVisible();
  await expect(page.locator('html')).not.toHaveClass(/pwa-native/);
  await expect(page.getByRole('link', { name: '未读', exact: true })).toHaveCount(0);
  await expect(page.getByRole('link', { name: '已读', exact: true })).toHaveCount(0);
});

test('book detail resource covers support selection, keyboard-accessible context management, and double-click open', async ({ page }) => {
  const resource = (id: string, title: string, sortOrder: number) => ({
    id,
    bookId: 'context-book',
    sourceNodeId: `${id}-source-node`,
    title,
    resourceIndex: sortOrder + 1,
    sortOrder,
    format: 'CBZ',
    publisher: null,
    publishedAt: null,
    language: null,
    isbn: null,
    identifier: null,
    narrator: null,
    abridged: null,
    importStatus: 'READY',
    importError: null,
    coverUrl: '',
    pageCount: 24,
    chapterCount: null,
    durationMs: null,
    trackCount: null,
    progress: sortOrder === 0 ? 80 : 100,
    lastReadAt: null,
    hidden: false,
    readable: true,
    readerType: 'comic',
    kindleSendAvailable: sortOrder === 0,
    assets: [{ id: `${id}-asset`, resourceId: id, sourceNodeId: `${id}-source-node`, role: 'PRIMARY', mimeType: 'application/zip', sortOrder: 0, sizeBytes: 1024, size: '1 KB', url: `/api/assets/${id}-asset`, downloadUrl: `/api/assets/${id}-asset?download=true` }]
  });
  const resources = [resource('context-resource-1', '第一资源', 0), resource('context-resource-2', '第二资源', 1)];
  const sourceNodeEntry = { sourceNodeId: 'context-source-node', parentSourceNodeId: 'context-book-node', name: '测试来源目录', title: '测试目录标题', description: '目录简介', kind: 'FOLDER', physicalKind: 'DIRECTORY', sizeBytes: null, observedAt: '2026-08-03T08:00:00.000Z', hasChildren: true, resourceId: null, representativeResourceId: resources[0].id };
  const book = {
    id: 'context-book',
    sourceNodeId: 'context-book-node',
    title: '右键菜单测试图书',
    author: '测试作者',
    description: '',
    tags: ['奇幻', '青春文学', '长篇小说'],
    coverUrl: '',
    coverStatus: 'MISSING',
    gradient: 'from-orange-100 to-stone-200',
    seriesName: '龙族',
    seriesIndex: null,
    publicationStatus: 'UNKNOWN',
    trackingStatus: 'NOT_TRACKING',
    ignored: false,
    organized: true,
    metadataQuality: 100,
    addedAt: '2026-08-03T08:00:00.000Z',
    updatedAt: '2026-08-03T08:00:00.000Z',
    continueResourceId: resources[0].id,
    continueResourceTitle: resources[0].title,
    continueResourceProgress: resources[0].progress,
    continueReaderType: 'comic',
    completed: false,
    resources
  };
  let resourcePatchBody: Record<string, unknown> | null = null;
  let bookTagUpdateBody: Record<string, unknown> | null = null;
  let currentTags = [...book.tags];
  const tagOptionQueries: string[] = [];
  await page.unroute('**/api/**');
  await mockWebAppApi(page, async (route, url) => {
    if (url.pathname.endsWith('/api/library/filter-options')) {
      const query = url.searchParams.get('query') ?? '';
      tagOptionQueries.push(query);
      await route.fulfill({ json: { ok: true, data: {
        source: 'tags',
        query,
        options: [{ value: '历史', label: '历史', count: 4 }],
        hasMore: false,
        indexReady: true
      } } });
      return true;
    }
    if (url.pathname.endsWith('/api/library/operations/books/metadata')) {
      bookTagUpdateBody = route.request().postDataJSON() as Record<string, unknown>;
      const addTags = Array.isArray(bookTagUpdateBody.addTags)
        ? bookTagUpdateBody.addTags.filter((value): value is string => typeof value === 'string')
        : [];
      const removeTags = Array.isArray(bookTagUpdateBody.removeTags)
        ? bookTagUpdateBody.removeTags.filter((value): value is string => typeof value === 'string')
        : [];
      currentTags = currentTags.filter((tag) => !removeTags.includes(tag));
      for (const tag of addTags) {
        if (!currentTags.includes(tag)) currentTags.push(tag);
      }
      await route.fulfill({ json: { ok: true, data: { updated: 1, changedValues: 3 } } });
      return true;
    }
    if (!url.pathname.includes('/api/books/context-book')) return false;
    if (route.request().method() === 'PATCH' && url.pathname.endsWith('/resources/context-resource-1')) {
      resourcePatchBody = route.request().postDataJSON() as Record<string, unknown>;
      await route.fulfill({ json: { ok: true, data: { resource: resources[0] } } });
      return true;
    }
    if (url.pathname.includes('/contents')) {
      const nested = url.searchParams.get('sourceNodeId') === sourceNodeEntry.sourceNodeId;
      const resourceEntries = resources.map((resource, index) => ({
        sourceNodeId: `context-node-${index + 1}`,
        parentSourceNodeId: nested ? sourceNodeEntry.sourceNodeId : 'context-book-node',
        name: resource.title,
        title: resource.title,
        description: null,
        kind: 'FILE',
        physicalKind: 'REGULAR_FILE',
        sizeBytes: 0,
        observedAt: book.updatedAt,
        hasChildren: false,
        resourceId: resource.id,
        representativeResourceId: resource.id
      }));
      await route.fulfill({ json: { ok: true, data: {
        bookId: book.id,
        currentSourceNodeId: nested ? sourceNodeEntry.sourceNodeId : 'context-book-node',
        currentResourceId: null,
        currentNode: nested ? sourceNodeEntry : { sourceNodeId: 'context-book-node', parentSourceNodeId: null, name: book.title, title: book.title, description: null, kind: 'FOLDER', physicalKind: 'DIRECTORY', sizeBytes: null, observedAt: book.updatedAt, hasChildren: true, resourceId: null, representativeResourceId: resources[0].id },
        currentResourceIds: resources.map((resource) => resource.id),
        parentSourceNodeId: null,
        breadcrumbs: nested ? [sourceNodeEntry] : [],
        entries: nested ? resourceEntries : [sourceNodeEntry, ...resourceEntries],
        page: 1,
        pageSize: 100,
        total: resources.length + (nested ? 0 : 1),
        totalPages: 1
      } } });
      return true;
    }
    await route.fulfill({ json: { ok: true, data: { ...book, tags: currentTags } } });
    return true;
  });

  await page.goto('/books/context-book?resourceId=context-resource-1&returnTo=%2Flibrary%3Fstatus%3DREADING%26sort%3Dtitle');
  const seriesLink = page.getByRole('link', { name: '查看系列“龙族”中的图书' });
  await expect(seriesLink).toHaveAttribute('href', '/library?seriesName=%E9%BE%99%E6%97%8F');
  const authorLink = page.getByRole('link', { name: '查看作者“测试作者”的图书' });
  const authorHref = await authorLink.getAttribute('href');
  expect(JSON.parse(new URL(authorHref ?? '', 'https://example.test').searchParams.get('filters') ?? '')).toEqual({
    combinator: 'ALL',
    conditions: [{ field: 'author', operator: 'equals', value: '测试作者' }]
  });
  const tagLink = page.getByRole('link', { name: '查看标签“奇幻”下的图书' });
  const tagHref = await tagLink.getAttribute('href');
  expect(JSON.parse(new URL(tagHref ?? '', 'https://example.test').searchParams.get('filters') ?? '')).toEqual({
    combinator: 'ALL',
    conditions: [{ field: 'tag', operator: 'equals', value: '奇幻' }]
  });
  let deletionRequests = 0;
  page.on('request', (request) => {
    if (request.url().includes('/delete-sources') || (request.method() === 'DELETE' && request.url().endsWith('/source'))) deletionRequests++;
  });
  const topBookActions = page.getByRole('button', { name: '管理图书 右键菜单测试图书', exact: true });
  await topBookActions.click();
  const topBookMenu = page.getByRole('menu', { name: '管理图书' });
  await expect(topBookMenu.getByRole('menuitem')).toHaveCount(8);
  await expect(topBookMenu.getByRole('menuitem')).toHaveText(['编辑', '重新生成图片', '设为已读', '加入书架', '下载', '识别', '重新扫描文件', '删除']);
  await expectMenuHorizontallyAlignedToAnchor(page, topBookActions, topBookMenu);
  expect(await topBookMenu.evaluate((menu: HTMLElement) => menu.offsetWidth)).toBeLessThan(252);
  expect(await topBookMenu.evaluate((menu) => menu.scrollWidth <= menu.clientWidth)).toBe(true);
  const membershipRequests: unknown[] = [];
  let rejectMembership = true;
  let joined = false;
  await page.route('**/api/shelves/navigation?bookId=context-book', async (route) => {
    await route.fulfill({ json: { ok: true, data: { memberships: [
      { id: 'old-shelf', name: '已有书架', containsBook: true },
      { id: 'chosen-shelf', name: '我的指定书架', containsBook: joined }
    ] } } });
  });
  await page.route('**/api/books/context-book/shelf-memberships', async (route) => {
    expect(route.request().method()).toBe('PATCH');
    membershipRequests.push(route.request().postDataJSON());
    if (!rejectMembership) joined = true;
    await route.fulfill(rejectMembership
      ? { status: 500, json: { ok: false } }
      : { json: { ok: true, data: { updated: 1 } } });
  });
  await topBookMenu.getByRole('menuitem', { name: '加入书架', exact: true }).click();
  const shelfDialog = page.getByRole('dialog', { name: '加入书架', exact: true });
  await expect(shelfDialog.getByRole('button', { name: '加入书架', exact: true })).toBeDisabled();
  await expect(shelfDialog.getByRole('radio')).toHaveCount(2);
  await expect(shelfDialog.getByRole('radio', { name: '已有书架（已加入）' })).toBeDisabled();
  await expect(shelfDialog.getByRole('radio', { name: '我的指定书架' })).toBeVisible();
  await expect(shelfDialog.getByText('不会从其他书架移除')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(shelfDialog).toHaveCount(0);
  await expect(topBookActions).toBeFocused();
  expect(membershipRequests).toEqual([]);
  await topBookActions.click();
  await topBookMenu.getByRole('menuitem', { name: '加入书架', exact: true }).click();
  await shelfDialog.getByRole('radio', { name: '我的指定书架', exact: true }).check();
  await shelfDialog.getByRole('button', { name: '加入书架', exact: true }).click();
  await expect(shelfDialog.getByRole('alert')).toContainText('保存书架失败');
  rejectMembership = false;
  await shelfDialog.getByRole('button', { name: '加入书架', exact: true }).click();
  await expect(shelfDialog).toHaveCount(0);
  await topBookActions.click();
  await topBookMenu.getByRole('menuitem', { name: '加入书架', exact: true }).click();
  await expect(shelfDialog.getByRole('status')).toHaveText('这本书已在所有普通书架中');
  await expect(shelfDialog.getByRole('button', { name: '加入书架', exact: true })).toBeDisabled();
  await shelfDialog.getByRole('button', { name: '取消' }).click();
  expect(membershipRequests).toEqual([
    { addShelfIds: ['chosen-shelf'], removeShelfIds: [] },
    { addShelfIds: ['chosen-shelf'], removeShelfIds: [] }
  ]);
  await topBookActions.click();

  await topBookMenu.getByRole('menuitem', { name: '删除', exact: true }).click();
  const bookDeletion = page.getByRole('dialog', { name: '删除图书和源文件' });
  await expect(bookDeletion).toBeVisible();
  await expect(bookDeletion.getByRole('textbox')).toHaveCount(0);
  await expect(bookDeletion.getByRole('button', { name: '删除', exact: true })).toBeEnabled();
  await bookDeletion.getByRole('button', { name: '取消' }).click();
  expect(deletionRequests).toBe(0);
  await topBookActions.click();
  await topBookMenu.getByRole('menuitem', { name: '编辑', exact: true }).click();
  const bookEditor = page.getByRole('dialog', { name: '编辑图书元数据' });
  const tagInput = bookEditor.getByRole('combobox', { name: '图书标签' });
  await expect(tagInput).toHaveAttribute('aria-expanded', 'false');
  await tagInput.focus();
  await expect(tagInput).toHaveAttribute('aria-expanded', 'true');
  await page.keyboard.press('Escape');
  await expect(tagInput).toBeFocused();
  await expect(tagInput).toHaveAttribute('aria-expanded', 'false');
  await tagInput.fill('历史');
  const historyOption = page.getByRole('option', { name: '历史 · 4' });
  await expect(historyOption).toBeVisible();
  const completedTagQueryCount = tagOptionQueries.length;
  await historyOption.click();
  await tagInput.fill('新品');
  await page.keyboard.press('Enter');
  await page.waitForTimeout(300);
  expect(tagOptionQueries).toHaveLength(completedTagQueryCount);
  await bookEditor.getByRole('button', { name: '移除标签“青春文学”' }).click();
  await bookEditor.getByRole('button', { name: '保存信息' }).click();
  await expect(bookEditor).toBeHidden();
  expect(bookTagUpdateBody).toEqual({
    ids: ['context-book'],
    fields: {},
    addTags: ['历史', '新品'],
    removeTags: ['青春文学']
  });
  await topBookActions.click();
  await page.getByRole('menu', { name: '管理图书' }).getByRole('menuitem', { name: '编辑', exact: true }).click();
  const reopenedBookEditor = page.getByRole('dialog', { name: '编辑图书元数据' });
  await expect(reopenedBookEditor.getByRole('button', { name: '移除标签“历史”' })).toBeVisible();
  await expect(reopenedBookEditor.getByRole('button', { name: '移除标签“新品”' })).toBeVisible();
  await expect(reopenedBookEditor.getByRole('button', { name: '移除标签“青春文学”' })).toHaveCount(0);
  await reopenedBookEditor.getByRole('button', { name: '关闭编辑' }).click();
  await page.getByRole('button', { name: '返回图书内容', exact: true }).click();
  const sourcePath = page.getByRole('navigation', { name: '来源目录路径' });
  await expect(sourcePath).toBeVisible();
  await expect(page.getByRole('heading', { name: '来源目录与可读资源' })).toHaveCount(0);
  const sourceNodeActions = page.getByRole('button', { name: '管理 测试目录标题', exact: true });
  await sourceNodeActions.click();
  const sourceNodeMenu = page.getByRole('menu', { name: '管理来源目录' });
  await expect(sourceNodeMenu.getByRole('menuitem')).toHaveCount(4);
  await expect(sourceNodeMenu.getByRole('menuitem', { name: /^编辑/ })).toBeVisible();
  await expect(sourceNodeMenu.getByRole('menuitem', { name: /^重新生成封面/ })).toBeVisible();
  await expect(sourceNodeMenu.getByRole('menuitem', { name: /^识别元数据/ })).toBeVisible();
  await expect(sourceNodeMenu.getByRole('menuitem', { name: /^重新扫描文件/ })).toBeVisible();
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: '打开来源目录 测试目录标题' }).click();
  await expect(page.getByRole('heading', { name: book.title, level: 1 })).toBeVisible();
  await expect(page.getByRole('heading', { name: '测试目录标题', level: 1 })).toHaveCount(0);
  await expect(page.getByText('目录简介', { exact: true })).toHaveCount(0);
  await expect(page.getByText('80%', { exact: true })).toBeVisible();
  await expect(sourcePath.getByRole('button', { name: book.title, exact: true })).toBeVisible();
  await expect(sourcePath.getByRole('button', { name: sourceNodeEntry.title, exact: true })).toBeVisible();
  await page.getByRole('button', { name: book.title, exact: true }).click();
  const first = page.getByRole('button', { name: '可读资源 1，阅读进度 80%' });
  const second = page.getByRole('button', { name: '可读资源 2，阅读进度 100%' });
  const resourceProgress = page.locator('[data-resource-progress]');
  await expect(resourceProgress).toHaveCount(2);
  await expect(resourceProgress.nth(0)).toHaveAttribute('data-resource-progress-state', 'reading');
  await expect(resourceProgress.nth(1)).toHaveAttribute('data-resource-progress-state', 'finished');
  await expect(page.locator('[data-resource-progress-complete]')).toHaveCount(1);
  const progressRatio = await resourceProgress.first().evaluate((element) => {
    const fill = element.firstElementChild?.getBoundingClientRect();
    const track = element.getBoundingClientRect();
    return fill && track.width > 0 ? fill.width / track.width : 0;
  });
  expect(progressRatio).toBeCloseTo(0.8, 2);

  const firstActions = page.getByRole('button', { name: '管理 第一资源', exact: true });
  const touchPointer = await page.evaluate(() => window.matchMedia('(pointer: coarse)').matches || navigator.maxTouchPoints > 0);
  if (touchPointer) {
    await expect(firstActions).toHaveCSS('opacity', '1');
    await expect(firstActions).toHaveCSS('pointer-events', 'auto');
  } else {
    await expect(firstActions).toHaveCSS('opacity', '0');
    await expect(firstActions).toHaveCSS('pointer-events', 'none');
    await page.locator('[data-resource-card="true"]').filter({ hasText: '第一资源' }).hover();
    await expect(firstActions).toHaveCSS('opacity', '1');
    await expect(firstActions).toHaveCSS('pointer-events', 'auto');
  }
  await firstActions.click();
  const cardMenu = page.getByRole('menu', { name: '管理可读资源' });
  await expect(cardMenu.getByRole('menuitem')).toHaveCount(6);
  await expect(cardMenu.getByRole('menuitem', { name: '编辑', exact: true })).toBeVisible();
  await expect(cardMenu.getByRole('menuitem', { name: '上传封面', exact: true })).toBeVisible();
  await expect(cardMenu.getByRole('menuitem', { name: '重新生成封面', exact: true })).toBeVisible();
  await expect(cardMenu.getByRole('menuitem', { name: '识别', exact: true })).toBeVisible();
  await expect(cardMenu.getByRole('menuitem', { name: '发送到 Kindle', exact: true })).toBeVisible();
  await expect(cardMenu.getByRole('menuitem', { name: '永久删除源文件', exact: true })).toBeVisible();
  await cardMenu.getByRole('menuitem', { name: '永久删除源文件', exact: true }).click();
  const resourceDeletion = page.getByRole('dialog', { name: '永久删除源文件' });
  await expect(resourceDeletion).toBeVisible();
  await expect(resourceDeletion.getByRole('textbox')).toHaveCount(0);
  await expect(resourceDeletion.getByRole('button', { name: '永久删除', exact: true })).toBeEnabled();
  await resourceDeletion.getByRole('button', { name: '取消' }).click();
  expect(deletionRequests).toBe(0);
  await page.locator('[data-resource-card="true"]').filter({ hasText: '第一资源' }).hover();
  await firstActions.click();
  await cardMenu.getByRole('menuitem', { name: '编辑', exact: true }).click();
  const resourceEditor = page.getByRole('dialog', { name: '编辑可读资源' });
  await expect(resourceEditor.getByRole('textbox', { name: '卷标题' })).toHaveValue('第一资源');
  await expect(resourceEditor.getByRole('spinbutton', { name: '卷号' })).toHaveValue('1');
  await resourceEditor.getByRole('textbox', { name: '卷标题' }).fill('第一资源：修订');
  await resourceEditor.getByRole('spinbutton', { name: '卷号' }).fill('2.5');
  await resourceEditor.getByRole('textbox', { name: '简介' }).fill('卷册简介');
  await resourceEditor.getByRole('button', { name: '保存', exact: true }).click();
  await expect(resourceEditor).toBeHidden();
  expect(resourcePatchBody).toMatchObject({ title: '第一资源：修订', resourceIndex: 2.5, description: '卷册简介' });
  await page.locator('[data-resource-card="true"]').filter({ hasText: '第一资源' }).hover();
  await firstActions.click({ button: 'right' });
  await expect(cardMenu).toBeVisible();
  await page.keyboard.press('Escape');
  await firstActions.press('Shift+F10');
  await expect(cardMenu).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page).toHaveURL(/\/books\/context-book\?/);

  await expect(page.getByRole('button', { name: '管理资源', exact: true })).toHaveCount(0);
  const gridControl = page.getByRole('button', { name: '网格显示' });
  const listControl = page.getByRole('button', { name: '列表显示' });
  await expect(gridControl).toHaveAttribute('aria-pressed', 'true');
  await listControl.click();
  await expect(listControl).toHaveAttribute('aria-pressed', 'true');
  await gridControl.click();
  await expect(first).toBeVisible();
  await page.getByRole('button', { name: '返回全部图书', exact: true }).click();
  await expect(page).toHaveURL((url) => url.pathname === '/library' && url.searchParams.get('status') === 'READING' && url.searchParams.get('sort') === 'title');
  await page.goto('/books/context-book?returnTo=%2Flibrary%3Fstatus%3DREADING%26sort%3Dtitle');
  await expect(page.getByRole('button', { name: '返回全部图书', exact: true })).toBeVisible();
  await page.getByRole('button', { name: '可读资源 2，阅读进度 100%' }).click();
  await expect(page).toHaveURL(/resourceId=context-resource-2/);
  await page.getByRole('button', { name: '继续看', exact: true }).click();
  await expect(page).toHaveURL(/\/reader\/context-resource-1$/);
});

test('book detail requests a selected readable resource through the direct contract', async ({ page }) => {
  const selectedResource = {
    id: 'resource-2',
    bookId: 'direct-book',
    sourceNodeId: 'resource-2-source-node',
    title: '第二资源',
    resourceIndex: 2,
    sortOrder: 1,
    format: 'PDF',
    publisher: null,
    publishedAt: null,
    language: null,
    isbn: null,
    identifier: null,
    narrator: null,
    abridged: null,
    importStatus: 'READY',
    importError: null,
    coverUrl: '',
    pageCount: 128,
    chapterCount: null,
    durationMs: null,
    trackCount: null,
    progress: 0,
    lastReadAt: null,
    hidden: false,
    readable: true,
    readerType: 'pdf',
    kindleSendAvailable: false,
    assets: [{ id: 'resource-2-asset', title: 'Original PDF', resourceId: 'resource-2', sourceNodeId: 'resource-2-source-node', role: 'PRIMARY', mimeType: 'application/pdf', sourceFormat: 'PDF', sortOrder: 0, sizeBytes: 1024, size: '1 KB', mtimeMs: 1234, url: '/api/assets/resource-2-asset', downloadUrl: '/api/assets/resource-2-asset?download=true' }]
  };
  const requestedResourceIds: Array<string | null> = [];
  await page.unroute('**/api/**');
  await mockWebAppApi(page, async (route, url) => {
    if (!url.pathname.includes('/api/books/direct-book')) return false;
    if (url.pathname.endsWith('/api/books/direct-book/resources/resource-2/reading-units')) {
      const units = Array.from({ length: 24 }, (_, index) => ({
        id: `page-${index + 1}`,
        unitType: 'page',
        title: `第 ${index + 1} 页`,
        sortOrder: index,
        assetId: 'resource-2-asset',
        pageNumber: index + 1,
        mediaType: 'application/pdf',
        previewUrl: null
      }));
      await route.fulfill({ json: { ok: true, data: {
        bookId: 'direct-book',
        resourceId: 'resource-2',
        units,
        page: { page: 1, pageSize: 24, total: 128, totalPages: 6 },
        currentHref: null,
        currentChapterIndex: null,
        currentChapterTitle: null,
        currentChapterSortOrder: null,
        chapterCount: null,
        currentPageNumber: null,
        progress: 0
      } } });
      return true;
    }
    if (url.pathname.includes('/contents')) {
      await route.fulfill({ json: { ok: true, data: {
        bookId: 'direct-book',
        currentSourceNodeId: 'direct-book-node',
        currentResourceId: null,
        currentNode: { sourceNodeId: 'direct-book-node', parentSourceNodeId: null, name: '直接资源图书', title: '直接资源图书', description: null, kind: 'FOLDER', physicalKind: 'DIRECTORY', sizeBytes: null, observedAt: '2026-08-03T08:00:00.000Z', hasChildren: true, resourceId: null, representativeResourceId: selectedResource.id },
        currentResourceIds: [selectedResource.id],
        parentSourceNodeId: null,
        breadcrumbs: [],
        entries: [{ sourceNodeId: 'resource-2-node', parentSourceNodeId: 'direct-book-node', name: selectedResource.title, title: selectedResource.title, description: null, kind: 'FILE', physicalKind: 'REGULAR_FILE', sizeBytes: 1024, observedAt: '2026-08-03T08:00:00.000Z', hasChildren: false, resourceId: selectedResource.id, representativeResourceId: selectedResource.id }],
        page: 1,
        pageSize: 100,
        total: 1,
        totalPages: 1
      } } });
      return true;
    }
    requestedResourceIds.push(url.searchParams.get('resourceId'));
    await route.fulfill({
      json: {
        ok: true,
        data: {
          id: 'direct-book',
          sourceNodeId: 'direct-book-node',
          title: '直接资源图书',
          author: '测试作者',
          description: '',
          tags: [],
          coverUrl: '',
          coverStatus: 'MISSING',
          gradient: 'from-orange-100 to-stone-200',
          seriesName: null,
          seriesIndex: null,
          publicationStatus: 'UNKNOWN',
          trackingStatus: 'NOT_TRACKING',
          ignored: false,
          organized: true,
          metadataQuality: 100,
          addedAt: '2026-08-03T08:00:00.000Z',
          updatedAt: '2026-08-03T08:00:00.000Z',
          continueResourceId: selectedResource.id,
          continueResourceTitle: selectedResource.title,
          continueResourceProgress: 0,
          continueReaderType: 'pdf',
          completed: false,
          resources: [selectedResource]
        }
      }
    });
    return true;
  });

  await page.goto('/books/direct-book?resourceId=resource-2');
  await expect(page.getByRole('heading', { name: '直接资源图书' })).toBeVisible();
  await expect(page.getByRole('heading', { name: '页面', exact: true })).toBeVisible();
  await expect(page.getByText('共 128 页', { exact: true })).toBeVisible();
  expect(requestedResourceIds).toContain('resource-2');
});

test('mobile PWA shell and drawer consume safe-area insets without reserving bottom-nav space', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/?source=pwa');

  await page.evaluate(() => {
    document.documentElement.style.setProperty('--shuku-safe-area-top', '47px');
    document.documentElement.style.setProperty('--shuku-safe-area-right', '13px');
    document.documentElement.style.setProperty('--shuku-safe-area-bottom', '34px');
    document.documentElement.style.setProperty('--shuku-safe-area-left', '11px');
  });

  const content = page.getByTestId('app-shell-content');
  const main = page.getByTestId('app-shell-main');
  await page.getByRole('button', { name: '打开导航菜单' }).click();
  const navigation = page.getByTestId('mobile-navigation');

  await expect(page.locator('meta[name="viewport"]')).toHaveAttribute('content', /viewport-fit=cover/);
  await expect(content).toHaveCSS('padding-top', '75px');
  await expect(content).toHaveCSS('padding-right', '33px');
  await expect(content).toHaveCSS('padding-left', '31px');
  await expect(navigation).toHaveCSS('padding-top', '63px');
  await expect(navigation).toHaveCSS('padding-bottom', '56px');
  await expect(main).toHaveCSS('padding-bottom', '76px');
  await expect(page.locator('.shuku-mobile-shell-nav')).toHaveCount(0);
});

test('mobile drawer supports focus, escape, browser back, and route navigation', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/');

  const trigger = page.getByRole('button', { name: '打开导航菜单' });
  const drawer = page.getByTestId('mobile-navigation');

  await expect(trigger).toBeVisible();
  await expect(drawer).toBeHidden();
  await trigger.click();

  await expect(drawer).toBeVisible();
  await expect(trigger).toHaveAttribute('aria-expanded', 'true');
  await expect(page.locator('body')).toHaveCSS('overflow', 'hidden');
  await expect(drawer.getByRole('link', { name: '首页', exact: true })).toHaveAttribute('aria-current', 'page');
  await expect(drawer.locator('a[href="/notes"]')).toHaveCount(0);
  await expect(drawer.getByRole('link', { name: '待读', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '关闭导航菜单' }).last()).toBeFocused();

  await page.keyboard.press('Escape');
  await expect(drawer).toBeHidden();
  await expect(trigger).toBeFocused();

  await page.keyboard.press('Control+k');
  await expect(drawer).toBeVisible();
  await expect(drawer.getByRole('textbox', { name: '搜索图书' })).toBeFocused();
  await page.keyboard.press('Escape');
  await expect(drawer).toBeHidden();

  await trigger.click();
  await page.goBack();
  await expect(page).toHaveURL(/\/$/);
  await expect(drawer).toBeHidden();

  await trigger.click();
  await drawer.getByRole('link', { name: '全部', exact: true }).click();
  await expect(page).toHaveURL(/\/library$/);
  await expect(drawer).toBeHidden();
});

test('desktop and mobile library navigation expose all and readable library sources', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/');

  const sidebar = page.locator('aside');
  await expect(sidebar.getByRole('link', { name: '全部', exact: true })).toBeVisible();
  await expect(sidebar.locator('a[href="/notes"]')).toHaveCount(0);
  const mainLibraryLink = sidebar.getByRole('link', { name: '主书库', exact: true });
  await expect(mainLibraryLink).toHaveAttribute('data-library-id', 'main-library');
  await expect(sidebar.getByRole('link', { name: '漫画库', exact: true })).toHaveAttribute('data-library-id', 'comic-library');
  await expect(sidebar.getByRole('link', { name: '在读', exact: true })).toHaveCount(0);
  await expect(sidebar.getByRole('link', { name: '系列', exact: true })).toHaveCount(0);
  await expect(sidebar.getByRole('link', { name: '作者', exact: true })).toHaveCount(0);

  const mainLibraryUrl = new URL(await mainLibraryLink.getAttribute('href') ?? '', 'http://example.test');
  expect(mainLibraryUrl.searchParams.get('libraryName')).toBe('主书库');
  expect(JSON.parse(mainLibraryUrl.searchParams.get('filters') ?? '')).toEqual({
    combinator: 'ALL',
    conditions: [{ field: 'library', operator: 'equals', value: 'main-library' }]
  });
  const accountLink = sidebar.getByRole('link', { name: '进入账户与设置' });
  await expect(accountLink.getByText('Web', { exact: true })).toBeVisible();
  await expect(accountLink.getByText('账户与设置', { exact: true })).toBeVisible();

  await mainLibraryLink.click();
  await expect(page.getByRole('heading', { name: '主书库', exact: true })).toBeVisible();
});

test('desktop sidebar search results match the search field width', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/');

  const searchInput = page.getByTestId('top-search-input');
  await searchInput.fill('流面体');

  const searchField = searchInput.locator('..');
  const searchDropdown = page.getByTestId('top-search-dropdown');
  await expect(searchDropdown).toBeVisible();

  const [searchFieldBox, searchDropdownBox] = await Promise.all([
    searchField.boundingBox(),
    searchDropdown.boundingBox()
  ]);
  expect(searchFieldBox).not.toBeNull();
  expect(searchDropdownBox).not.toBeNull();
  expect(searchDropdownBox?.width).toBe(searchFieldBox?.width);
});

test('shelf collections and unassigned shelves are the only top-level sidebar entries', async ({ page }) => {
  await page.route('**/api/shelves/navigation', async (route) => {
    await route.fulfill({
      json: {
        ok: true,
        data: {
          shelves: [
            { id: 'loose', name: '独立书架', kind: 'STATIC', pinned: false, collectionIds: [] },
            { id: 'assigned', name: '合集成员', kind: 'SMART', pinned: false, collectionIds: ['collection-a'] },
            { id: 'collection-a', name: '旅行合集', kind: 'COLLECTION', pinned: false, collectionIds: [] }
          ]
        }
      }
    });
  });

  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/');
  const sidebar = page.locator('aside');
  await expect(sidebar.getByRole('link', { name: '独立书架', exact: true })).toHaveAttribute('data-shelf-kind', 'STATIC');
  await expect(sidebar.getByRole('link', { name: '旅行合集', exact: true })).toHaveAttribute('data-shelf-kind', 'COLLECTION');
  await expect(sidebar.getByRole('link', { name: '合集成员', exact: true })).toHaveCount(0);

  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole('button', { name: '打开导航菜单' }).click();
  const drawer = page.getByTestId('mobile-navigation');
  await expect(drawer.getByRole('link', { name: '主书库', exact: true })).toHaveAttribute('data-library-id', 'main-library');
  await expect(drawer.getByRole('link', { name: '独立书架', exact: true })).toBeVisible();
  await expect(drawer.getByRole('link', { name: '旅行合集', exact: true })).toHaveAttribute('data-shelf-kind', 'COLLECTION');
  await expect(drawer.getByRole('link', { name: '合集成员', exact: true })).toHaveCount(0);
});

test('collection creation can select standard and smart shelf members', async ({ page }) => {
  const members = [
    {
      id: 'member-static',
      name: '纸书计划',
      description: null,
      kind: 'STATIC',
      bookCount: 3,
      books: [],
      collectionIds: [],
      createdAt: '2026-07-29T00:00:00Z',
      updatedAt: '2026-07-29T00:00:00Z'
    },
    {
      id: 'member-smart',
      name: '近期科幻',
      description: null,
      kind: 'SMART',
      bookCount: 5,
      books: [],
      collectionIds: [],
      createdAt: '2026-07-29T00:00:00Z',
      updatedAt: '2026-07-29T00:00:00Z'
    }
  ];
  let collection: Record<string, unknown> | null = null;

  await page.route('**/api/shelves**', async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();
    if (method === 'POST' && (url.pathname.endsWith('/api/shelves') || url.pathname.endsWith('/api/shelves/navigation'))) {
      const body = route.request().postDataJSON() as { name: string; description: string; memberShelfIds: string[] };
      collection = {
        id: 'collection-new',
        name: body.name,
        description: body.description,
        kind: 'COLLECTION',
        shelfCount: body.memberShelfIds.length,
        memberShelfIds: body.memberShelfIds,
        shelves: members,
        page: 1,
        pageSize: 24,
        total: body.memberShelfIds.length,
        totalPages: 1,
        createdAt: '2026-07-29T00:00:00Z',
        updatedAt: '2026-07-29T00:00:00Z'
      };
      await route.fulfill({ status: 201, json: { ok: true, data: { shelf: collection } } });
      return;
    }
    if (url.pathname.endsWith('/api/shelves/collection-new')) {
      await route.fulfill({ json: { ok: true, data: { shelf: collection } } });
      return;
    }
    await route.fulfill({
      json: {
        ok: true,
        data: { shelves: (collection ? [...members, collection] : members).map((shelf) => ({ ...shelf, pinned: false })) }
      }
    });
  });

  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/shelves?create=1&kind=collection');
  await expect(page.getByRole('button', { name: /书架合集/ })).toHaveAttribute('aria-pressed', 'true');
  await page.getByPlaceholder('例如：周末阅读、轻小说收藏').fill('暑期阅读');
  await page.getByRole('checkbox').nth(0).check();
  await page.getByRole('checkbox').nth(1).check();
  await page.getByRole('button', { name: '创建合集' }).click();

  await expect(page).toHaveURL(/shelf=collection-new/);
  await expect(page.getByRole('heading', { name: '暑期阅读' })).toBeVisible();
  await expect(page.getByRole('button', { name: /纸书计划/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /近期科幻/ })).toBeVisible();
});

test('dashboard recent shelves share a ten-book horizontal rail with cover-bottom reading progress', async ({ page }) => {
  const requestedQueries: string[] = [];
  const recentReading = Array.from({ length: 12 }, (_, index) => ({
    id: `recent-reading-${index + 1}`,
    title: `最近阅读 ${index + 1}`,
    author: '测试作者',
    coverUrl: '',
    progress: index === 0 ? 80 : index === 1 ? 100 : index === 2 ? 0.4 : 0
  }));
  const recentAdded = recentReading.map((book, index) => ({
    ...book,
    id: `recent-added-${index + 1}`,
    title: `最近加入 ${index + 1}`
  }));

  await page.route('**/api/dashboard/recent-reading?**', async (route) => {
    requestedQueries.push(route.request().url());
    await route.fulfill({ json: { ok: true, data: { books: recentReading } } });
  });
  await page.route('**/api/dashboard/recent-books?**', async (route) => {
    requestedQueries.push(route.request().url());
    await route.fulfill({ json: { ok: true, data: { books: recentAdded } } });
  });

  await page.setViewportSize({ width: 1200, height: 900 });
  await page.goto('/');

  const readingShelf = page.getByTestId('dashboard-recent-reading-shelf');
  const addedShelf = page.getByTestId('dashboard-recent-added-shelf');
  await expect(readingShelf.locator('[data-book-cover="true"]')).toHaveCount(10);
  await expect(addedShelf.locator('[data-book-cover="true"]')).toHaveCount(10);

  for (const shelf of [readingShelf, addedShelf]) {
    const scroller = shelf.getByTestId(`${await shelf.getAttribute('data-testid')}-scroller`);
    await expect(scroller).toHaveCSS('overflow-x', 'auto');
    await expect(scroller).toHaveCSS('scrollbar-width', 'none');
    const geometry = await scroller.evaluate((element) => {
      const ledge = element.querySelector<HTMLElement>('[data-testid="bookshelf-ledge-asset"]');
      const covers = Array.from(element.querySelectorAll<HTMLElement>('[data-book-cover="true"]'));
      return {
        clientWidth: element.clientWidth,
        scrollWidth: element.scrollWidth,
        ledgeWidth: ledge?.getBoundingClientRect().width ?? 0,
        firstTop: covers[0]?.getBoundingClientRect().top ?? 0,
        lastTop: covers.at(-1)?.getBoundingClientRect().top ?? 0
      };
    });
    expect(geometry.scrollWidth).toBeGreaterThan(geometry.clientWidth);
    expect(geometry.ledgeWidth).toBeGreaterThanOrEqual(geometry.scrollWidth - 10);
    expect(Math.abs(geometry.firstTop - geometry.lastTop)).toBeLessThan(1);
  }

  for (const shelf of [readingShelf, addedShelf]) {
    const progressLines = shelf.locator('[data-bookshelf-progress]');
    await expect(progressLines).toHaveCount(2);
    await expect(shelf.locator('[data-bookshelf-progress-complete]')).toHaveCount(1);
    await expect(progressLines.nth(0)).toHaveAttribute('data-bookshelf-progress-state', 'reading');
    await expect(progressLines.nth(1)).toHaveAttribute('data-bookshelf-progress-state', 'finished');
    const progressRatio = await progressLines.first().evaluate((element) => {
      const fill = element.firstElementChild?.getBoundingClientRect();
      const track = element.getBoundingClientRect();
      return fill && track.width > 0 ? fill.width / track.width : 0;
    });
    expect(progressRatio).toBeCloseTo(0.8, 2);

    const metadata = shelf.getByTestId(`${await shelf.getAttribute('data-testid')}-metadata`);
    await expect(metadata).not.toContainText('未读');
    await expect(metadata).not.toContainText('阅读中');
    await expect(metadata).not.toContainText('已读完');
  }
  await expect(readingShelf.getByRole('button').first()).toHaveAccessibleName('查看《最近阅读 1》，阅读进度 80%');
  await expect(readingShelf.getByRole('button').nth(2)).toHaveAccessibleName('查看《最近阅读 3》');
  expect(requestedQueries.length).toBeGreaterThanOrEqual(2);
  expect(new Set(requestedQueries.map((url) => new URL(url).pathname))).toEqual(new Set([
    '/api/dashboard/recent-reading',
    '/api/dashboard/recent-books'
  ]));
  expect(requestedQueries.every((url) => new URL(url).searchParams.get('limit') === '10')).toBe(true);

  const readingScroller = readingShelf.getByTestId('dashboard-recent-reading-shelf-scroller');
  const firstBook = readingShelf.getByRole('button').first();
  const firstBookBox = await firstBook.boundingBox();
  if (!firstBookBox) throw new Error('Expected the first recent-reading book to be visible');

  await page.mouse.move(firstBookBox.x + firstBookBox.width / 2, firstBookBox.y + firstBookBox.height / 2);
  await page.mouse.down();
  await page.mouse.move(firstBookBox.x - 180, firstBookBox.y + firstBookBox.height / 2, { steps: 8 });
  await page.mouse.up();
  await expect.poll(() => readingScroller.evaluate((element) => element.scrollLeft)).toBeGreaterThan(100);
  await expect(page).toHaveURL(/\/$/);

  await readingScroller.evaluate((element) => { element.scrollLeft = 0; });
  await readingScroller.focus();
  await page.keyboard.press('ArrowRight');
  await expect.poll(() => readingScroller.evaluate((element) => element.scrollLeft)).toBeGreaterThan(0);
  await page.keyboard.press('End');
  await expect.poll(() => readingScroller.evaluate((element) => element.scrollLeft)).toBeGreaterThan(100);
});

test('wide shelf details use responsive bookshelf rows and load more on scroll', async ({ page }) => {
  const coverRequestUrls: string[] = [];
  const shelfRequestUrls: string[] = [];
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.includes('/cover')) coverRequestUrls.push(request.url());
  });
  const books = Array.from({ length: 25 }, (_, index) => ({
    id: `shelf-book-${index + 1}`,
    title: `书架读物 ${index + 1}`,
    author: '测试作者',
    type: 'ebook',
    format: 'EPUB',
    formatValue: 'EPUB',
    status: '未读',
    statusValue: 'UNREAD',
    progress: 0,
    tags: [],
    coverUrl: index === 0
      ? '/test-landscape-cover.svg'
      : index === 1
        ? '/test-square-cover.svg'
        : index === 2
          ? '/test-extra-tall-cover.svg'
          : index === 3
            ? '/api/books/shelf-book-4/cover?size=medium&v=rev-4'
            : '',
    gradient: 'from-orange-100 to-stone-200'
  }));

  await page.route('**/test-landscape-cover.svg**', async (route) => {
    await route.fulfill({
      contentType: 'image/svg+xml',
      body: '<svg xmlns="http://www.w3.org/2000/svg" width="320" height="180"><rect width="320" height="180" fill="#d94724"/></svg>'
    });
  });
  await page.route('**/test-square-cover.svg**', async (route) => {
    await route.fulfill({
      contentType: 'image/svg+xml',
      body: '<svg xmlns="http://www.w3.org/2000/svg" width="320" height="320"><rect width="320" height="320" fill="#222222"/></svg>'
    });
  });
  await page.route('**/test-extra-tall-cover.svg**', async (route) => {
    await route.fulfill({
      contentType: 'image/svg+xml',
      body: '<svg xmlns="http://www.w3.org/2000/svg" width="120" height="600"><rect width="120" height="600" fill="#5a4238"/></svg>'
    });
  });

  await page.route('**/api/books/shelf-book-4/cover**', async (route) => {
    await route.fulfill({
      contentType: 'image/svg+xml',
      body: '<svg xmlns="http://www.w3.org/2000/svg" width="120" height="180"><rect width="120" height="180" fill="#637844"/></svg>'
    });
  });

  await page.route('**/api/shelves/wide-shelf**', async (route) => {
    const url = new URL(route.request().url());
    shelfRequestUrls.push(url.toString());
    const requestedPage = Number(url.searchParams.get('page') ?? '1');
    const requestedPageSize = Number(url.searchParams.get('pageSize') ?? '24');
    const start = (requestedPage - 1) * requestedPageSize;
    await route.fulfill({
      json: {
        ok: true,
        data: {
          shelf: {
            id: 'wide-shelf',
            name: '宽屏书架',
            description: '验证书架详情布局',
            bookCount: books.length,
            ...(requestedPage === 1 ? { bookIds: books.map((book) => book.id) } : {}),
            books: books.slice(start, start + requestedPageSize),
            page: requestedPage,
            pageSize: requestedPageSize,
            total: books.length,
            totalPages: Math.ceil(books.length / requestedPageSize),
            createdAt: '2026-07-17T08:30:00.000Z',
            updatedAt: '2026-07-17T08:30:00.000Z'
          }
        }
      }
    });
  });

  await page.setViewportSize({ width: 2048, height: 1152 });
  await page.goto('/shelves?shelf=wide-shelf');

  await expect(page.getByText('验证书架详情布局', { exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: '宽屏书架' }).locator('..').getByText('25 本', { exact: true })).toBeVisible();
  await expect(page.getByText('收录图书', { exact: true })).toHaveCount(0);
  await expect(page.getByText('点击封面查看图书详情；使用“管理书架”调整名称和图书。', { exact: true })).toHaveCount(0);

  const grid = page.getByTestId('shelf-book-bookshelves');
  await expect(grid).toBeVisible();
  await expect(grid.locator('[data-book-cover="true"]')).toHaveCount(25);
  await expect.poll(() => coverRequestUrls.some((url) => url.includes('/shelf-book-4/cover?size=small&v=rev-4'))).toBe(true);
  await expect(grid.locator('[data-book-cover="true"]').nth(4)).toHaveAttribute('src', /\/images\/fallback-book-cover-v2\.webp$/);
  expect(coverRequestUrls.some((url) => url.includes('/shelf-book-5/cover'))).toBe(false);
  const firstCover = grid.locator('[data-book-cover="true"]').first();
  const firstBook = grid.getByRole('button', { name: '查看《书架读物 1》' });
  const firstBookVisual = firstBook.locator('[data-bookshelf-book-visual]');
  await expect(firstCover).toHaveCSS('object-fit', 'fill');
  await expect(grid.getByTestId('bookshelf-ledge')).toHaveCount(3);
  await expect(grid.getByTestId('bookshelf-ledge').first()).toHaveCSS('height', '30px');
  await expect(grid.getByTestId('bookshelf-ledge-asset').first()).toHaveCSS('height', '14px');
  await expect(grid.getByTestId('bookshelf-metadata-band')).toHaveCount(3);
  await expect(grid.locator('[data-bookshelf-book-metadata]')).toHaveCount(25);
  await expect(grid.locator('[data-bookshelf-book-metadata]').first()).toContainText('书架读物 1');
  await expect(grid.locator('[data-bookshelf-book-metadata]').first()).toContainText('测试作者');
  const ledgeFilter = await grid.getByTestId('bookshelf-ledge-asset').first().evaluate((element) => getComputedStyle(element).filter);
  expect(ledgeFilter.match(/drop-shadow/g)).toHaveLength(1);
  const shelfContact = await grid.evaluate((element) => {
    const firstLedge = element.querySelector<HTMLElement>('[data-testid="bookshelf-ledge-asset"]');
    const firstRowGrid = element.querySelector<HTMLElement>('[data-testid="bookshelf-row"] .grid');
    const rowCovers = firstRowGrid?.querySelectorAll<HTMLElement>('[data-book-cover="true"]');
    const firstCover = rowCovers?.[0];
    const lastCover = rowCovers?.[rowCovers.length - 1];
    if (!firstCover || !lastCover || !firstLedge || !firstRowGrid) return null;
    const coverBounds = firstCover.getBoundingClientRect();
    const lastCoverBounds = lastCover.getBoundingClientRect();
    const ledgeBounds = firstLedge.getBoundingClientRect();
    return {
      overlap: coverBounds.bottom - ledgeBounds.top,
      leftInset: coverBounds.left - ledgeBounds.left,
      rightInset: ledgeBounds.right - lastCoverBounds.right
    };
  });
  expect(shelfContact).not.toBeNull();
  expect(shelfContact?.overlap).toBeGreaterThanOrEqual(2);
  expect(shelfContact?.overlap).toBeLessThanOrEqual(4);
  expect(shelfContact?.leftInset).toBeGreaterThanOrEqual(20);
  expect(shelfContact?.rightInset).toBeGreaterThanOrEqual(20);
  await expect(firstBook.getByText('书架读物 1', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('tooltip')).toHaveCount(0);
  await firstBook.hover();
  await expect.poll(async () => firstBookVisual.evaluate((element) => {
    const transform = getComputedStyle(element).transform;
    if (transform === 'none') return 1;
    return Number(transform.split('(')[1]?.split(',')[0] ?? 1);
  })).toBeGreaterThan(1);
  await expect(page.getByRole('tooltip')).toHaveCount(0);
  const layout = await grid.evaluate((element) => {
    const bounds = element.parentElement?.parentElement?.getBoundingClientRect();
    const covers = Array.from(element.querySelectorAll<HTMLElement>('[data-book-cover="true"]'));
    const coverVisuals = covers.map((cover) => cover.closest<HTMLElement>('[data-bookshelf-book-visual]'));
    const coverSizes = covers.map((cover) => {
      const styles = getComputedStyle(cover);
      return {
        width: Number.parseFloat(styles.width),
        height: Number.parseFloat(styles.height)
      };
    });
    const rows = Array.from(element.querySelectorAll<HTMLElement>('[data-testid="bookshelf-row"]'));
    const firstRowGrid = rows[0]?.querySelector<HTMLElement>('.grid');
    const firstCoverShadow = getComputedStyle(covers[0]).boxShadow;
    return {
      contentWidth: bounds?.width ?? 0,
      coverWidths: coverSizes.map(({ width }) => width),
      coverHeights: coverSizes.map(({ height }) => height),
      coverRatios: coverSizes.map(({ height, width }) => height / width),
      coverVisualWidths: coverVisuals.map((visual) => visual ? Number.parseFloat(getComputedStyle(visual).width) : 0),
      firstCoverBackground: getComputedStyle(covers[0]).backgroundColor,
      firstCoverHasVisibleShadow: firstCoverShadow !== 'none'
        && firstCoverShadow
          .split(/,\s*(?=rgba)/)
          .some((shadow) => !shadow.startsWith('rgba(0, 0, 0, 0)')),
      firstCoverHasInsetShadow: firstCoverShadow.includes('inset'),
      rowCount: rows.length,
      columnCount: firstRowGrid ? getComputedStyle(firstRowGrid).gridTemplateColumns.split(' ').filter(Boolean).length : 0,
      firstRowTop: covers[0]?.getBoundingClientRect().top,
      eleventhTop: covers[10]?.getBoundingClientRect().top
    };
  });

  expect(layout.contentWidth).toBeLessThanOrEqual(1280);
  expect(layout.columnCount).toBe(10);
  expect(layout.rowCount).toBe(3);
  expect(Math.min(...layout.coverWidths.slice(0, 2))).toBeGreaterThan(90);
  expect(Math.min(...layout.coverWidths.slice(3))).toBeGreaterThan(90);
  expect(Math.max(...layout.coverWidths)).toBeLessThanOrEqual(130);
  expect(layout.coverWidths[2]).toBeLessThan(90);
  expect(
    layout.coverHeights.every((height, index) => height <= (layout.coverVisualWidths[index] ?? 0) * 1.5 + 0.5),
    JSON.stringify({ coverHeights: layout.coverHeights, coverVisualWidths: layout.coverVisualWidths })
  ).toBe(true);
  expect(Math.abs((layout.coverHeights[2] ?? 0) - (layout.coverVisualWidths[2] ?? 0) * 1.5)).toBeLessThan(0.5);
  expect(Math.abs((layout.coverRatios[0] ?? 0) - 180 / 320)).toBeLessThan(0.01);
  expect(Math.abs((layout.coverRatios[1] ?? 0) - 1)).toBeLessThan(0.01);
  expect(Math.abs((layout.coverRatios[2] ?? 0) - 5)).toBeLessThan(0.01);
  expect(layout.coverRatios.slice(3).every((ratio) => Math.abs(ratio - 1.5) < 0.01)).toBe(true);
  expect(layout.firstCoverBackground).toBe('rgba(0, 0, 0, 0)');
  expect(layout.firstCoverHasVisibleShadow).toBe(true);
  expect(layout.firstCoverHasInsetShadow).toBe(false);
  expect(layout.eleventhTop).toBeGreaterThan(layout.firstRowTop ?? 0);
  await expect(grid.getByRole('button', { name: '查看《书架读物 25》' })).toBeVisible();
  await expect(page.getByText('已加载 25 / 25 本')).toBeVisible();
  expect(shelfRequestUrls.some((url) => new URL(url).searchParams.get('page') === '2')).toBe(true);
  await expect(page.getByRole('button', { name: '下一页' })).toHaveCount(0);

  await page.setViewportSize({ width: 390, height: 844 });
  await expect.poll(() => grid.evaluate((element) => {
    const firstRowGrid = element.querySelector<HTMLElement>('[data-testid="bookshelf-row"] .grid');
    return firstRowGrid
      ? getComputedStyle(firstRowGrid).gridTemplateColumns.split(' ').filter(Boolean).length
      : 0;
  })).toBe(3);
  const compactTallCover = grid.locator('[data-book-cover="true"]').nth(2);
  const compactTallGeometry = await compactTallCover.evaluate((cover) => {
    const visual = cover.closest<HTMLElement>('[data-bookshelf-book-visual]');
    const coverStyles = getComputedStyle(cover);
    return {
      coverHeight: Number.parseFloat(coverStyles.height),
      visualWidth: visual ? Number.parseFloat(getComputedStyle(visual).width) : 0
    };
  });
  expect(
    Math.abs(compactTallGeometry.coverHeight - compactTallGeometry.visualWidth * 1.5),
    JSON.stringify(compactTallGeometry)
  ).toBeLessThan(0.5);
  expect(compactTallGeometry.visualWidth).not.toBeCloseTo(layout.coverVisualWidths[2] ?? 0, 1);
  await expect(grid.getByTestId('bookshelf-ledge')).toHaveCount(9);
});

test('mobile page actions keep labels horizontal and move below long headings', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.route('**/api/libraries', async (route) => {
    await route.fulfill({ json: { ok: true, data: { libraries: [{ id: 'library-1', name: '主书库', enabled: true }] } } });
  });
  await page.route('**/api/library-import-tasks**', async (route) => {
    await route.fulfill({ json: { ok: true, data: { tasks: [], queued: 0, running: 0, completed: 0, failed: 0, page: 1, pageSize: 10, total: 0, totalPages: 1 } } });
  });
  await page.goto('/import-tasks');

  const title = page.getByRole('heading', { name: '导入任务' });
  const action = page.getByRole('button', { name: '刷新', exact: true });
  await expect(title).toBeVisible();
  await expect(action).toBeVisible();

  const layout = await page.evaluate(() => {
    const heading = document.querySelector('h1');
    const button = Array.from(document.querySelectorAll('button')).find((item) => item.textContent?.includes('刷新'));
    if (!heading || !button) return null;
    const headingBounds = heading.getBoundingClientRect();
    const buttonBounds = button.getBoundingClientRect();
    return {
      actionTop: buttonBounds.top,
      actionHeight: buttonBounds.height,
      headingBottom: headingBounds.bottom,
      whiteSpace: getComputedStyle(button).whiteSpace
    };
  });

  expect(layout).not.toBeNull();
  expect(layout?.actionTop).toBeGreaterThan(layout?.headingBottom ?? 0);
  expect(layout?.actionHeight).toBeLessThanOrEqual(48);
  expect(layout?.whiteSpace).toBe('nowrap');
});

test('mobile data-heavy views use cards instead of compressed desktop tables', async ({ context, page }) => {
  const mobileBook = {
    id: 'mobile-book',
    title: '用于验证移动端卡片布局的超长读物标题',
    author: '未知作者',
    description: '',
    tags: ['用于验证窄屏单行截断的超长格式标签'],
    coverUrl: '/api/books/mobile-book/cover',
    coverStatus: 'MISSING',
    gradient: 'from-orange-100 to-stone-200',
    seriesName: null,
    seriesIndex: null,
    metadataQuality: 20,
    publicationStatus: 'UNKNOWN',
    trackingStatus: 'NOT_TRACKING',
    ignored: false,
    organized: true,
    addedAt: '2026-07-17T08:30:00.000Z',
    updatedAt: '2026-07-17T08:30:00.000Z',
    continueResourceId: 'mobile-resource',
    continueResourceTitle: '全本',
    continueResourceProgress: 42,
    continueReaderType: 'reflowable',
    completed: false,
    statusValue: 'UNREAD',
    lastReadAt: '2026-07-17T08:30:00.000Z',
    importedAt: '2026-07-17T08:30:00.000Z',
    resources: [{ id: 'mobile-resource', bookId: 'mobile-book', title: '全本', resourceIndex: null, sortOrder: 0, format: 'EPUB', readerType: 'reflowable', publisher: null, publishedAt: null, language: null, isbn: null, identifier: null, narrator: null, abridged: null, importStatus: 'READY', importError: null, coverUrl: '', pageCount: null, chapterCount: null, durationMs: null, trackCount: null, progress: 42, lastReadAt: '2026-07-17T08:30:00.000Z', hidden: false, readable: true, kindleSendAvailable: false, assets: [] }]
  };

  await page.route('**/api/books?**', async (route) => {
    await route.fulfill({ json: { ok: true, data: { books: [mobileBook], total: 1, page: 1, pageSize: 24, totalPages: 1 } } });
  });
  await page.setViewportSize({ width: 320, height: 844 });

  await page.goto('/library');
  const libraryTitle = page.getByRole('heading', { name: '全部图书', exact: true });
  await expect(libraryTitle).toBeVisible();
  expect(await libraryTitle.evaluate((title) => title.scrollWidth <= title.clientWidth)).toBe(true);
  await page.getByRole('button', { name: '管理图书', exact: true }).click();
  const mobileStatusSelect = page.getByRole('button', { name: '阅读状态', exact: true });
  await expect(mobileStatusSelect).toBeVisible();
  await expect(page.getByRole('group', { name: '阅读状态', exact: true })).toBeHidden();
  await mobileStatusSelect.click();
  await page.getByRole('option', { name: '在读', exact: true }).click();
  await expect(mobileStatusSelect).toContainText('在读');
  await expect(page).toHaveURL(/status=READING/);
  await mobileStatusSelect.click();
  await expect(page.getByRole('option', { name: '未读', exact: true })).toBeVisible();
  await expect(page.getByRole('option', { name: '已读', exact: true })).toBeVisible();
  await page.getByRole('option', { name: '全部', exact: true }).click();
  await expect(page).not.toHaveURL(/status=/);
  const mobileMoreFilters = page.getByRole('button', { name: '更多筛选', exact: true });
  const mobileSearch = page.getByPlaceholder('搜索书名、作者或标签');
  const [searchBox, statusSelectBox, moreFiltersBox] = await Promise.all([
    mobileSearch.boundingBox(),
    mobileStatusSelect.boundingBox(),
    mobileMoreFilters.boundingBox()
  ]);
  expect(searchBox?.width).toBeGreaterThan(0);
  expect(statusSelectBox?.width).toBe(112);
  expect(moreFiltersBox?.width).toBe(48);
  expect(moreFiltersBox?.height).toBe(48);
  const searchCenter = (searchBox?.y ?? 0) + (searchBox?.height ?? 0) / 2;
  const statusSelectCenter = (statusSelectBox?.y ?? 0) + (statusSelectBox?.height ?? 0) / 2;
  const moreFiltersCenter = (moreFiltersBox?.y ?? 0) + (moreFiltersBox?.height ?? 0) / 2;
  expect(Math.abs(searchCenter - statusSelectCenter)).toBeLessThan(1);
  expect(Math.abs(statusSelectCenter - moreFiltersCenter)).toBeLessThan(1);
  await mobileMoreFilters.click();
  await expect(page.getByText('智能组合筛选', { exact: true })).toBeVisible();
  await expect(page.getByText('所有图书、资源、资产、阅读和书架维度都可以自由组合，修改后实时生效。', { exact: true })).toHaveCount(0);
  await mobileMoreFilters.click();
  const mobileCard = page.getByTestId('book-list-mobile-card');
  await expect(mobileCard).toBeVisible();
  await expect(page.getByTestId('book-list-desktop-table')).toBeHidden();
  const mobileSelection = mobileCard.getByRole('checkbox');
  await expect(mobileSelection).toHaveAttribute('aria-label', `选择《${mobileBook.title}》`);
  await expect(mobileSelection).toHaveClass('sr-only');
  await expect(mobileSelection).not.toBeChecked();
  const mobileMetadata = page.getByTestId('book-list-mobile-metadata');
  await expect(mobileMetadata).toHaveCSS('flex-wrap', 'nowrap');
  const metadataBadges = mobileMetadata.locator(':scope > span');
  await expect(metadataBadges).toHaveCount(3);
  const badgeTopEdges = await metadataBadges.evaluateAll((badges) => badges.map((badge) => badge.getBoundingClientRect().top));
  expect(new Set(badgeTopEdges).size).toBe(1);
  await expect(page.getByRole('button', { name: `查看《${mobileBook.title}》`, exact: true })).toHaveCount(0);
  await mobileMetadata.click();
  await expect(mobileSelection).toBeChecked();
  const mobileSelectionSurface = page.getByTestId('book-list-mobile-selection-surface');
  await expect(mobileSelectionSurface).toHaveCSS('background-color', 'rgb(255, 248, 245)');
  expect(await mobileSelectionSurface.evaluate((element) => getComputedStyle(element).boxShadow)).toContain('rgb(239, 77, 47) 1px 0px 0px 0px inset');
  await mobileMetadata.click();
  await expect(mobileSelection).not.toBeChecked();
  await expect(page.getByRole('button', { name: `删除《${mobileBook.title}》`, exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '更多筛选', exact: true })).toHaveCSS('width', '48px');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
  await page.waitForTimeout(550);
  await page.getByRole('button', { name: `查看《${mobileBook.title}》详情`, exact: true }).click();
  await expect.poll(() => new URL(page.url()).pathname).toBe(`/books/${mobileBook.id}`);

  const organizePage = await context.newPage();
  await mockWebAppApi(organizePage);
  await organizePage.route('**/api/organize/jobs?**', async (route) => {
    await route.fulfill({
      json: {
        ok: true,
        data: {
          jobs: [{
            id: 'mobile-job',
            statusCategory: 'FAILED', trigger: 'MANUAL',
            issueCodes: ['MISSING_AUTHOR'], reasonCodes: ['MANUAL_SELECTED'], metadataSources: [],
            createdAt: '2026-07-17T08:30:00.000Z', updatedAt: '2026-07-17T08:30:00.000Z',
            book: { id: mobileBook.id, title: mobileBook.title, author: mobileBook.author, coverUrl: '' }
          }],
          total: 1, page: 1, pageSize: 20, totalPages: 1, providerNames: {},
          statusCounts: { SUCCESS: 0, FAILED: 1, WAITING: 0, RECOGNIZING: 0 }
        }
      }
    });
  });
  await organizePage.setViewportSize({ width: 390, height: 844 });
  await organizePage.goto('/organize');
  await expect(organizePage.getByTestId('organize-job-mobile-card')).toBeVisible();
  await expect(organizePage.getByTestId('organize-job-desktop-table')).toBeHidden();
  await organizePage.close();

  const logsPage = await context.newPage();
  await mockWebAppApi(logsPage);
  await logsPage.route('**/api/management/events?**', async (route) => {
    await route.fulfill({
      json: {
        ok: true,
        data: {
          events: [{ id: 'mobile-event', level: 'warning', source: 'import', actorType: 'system', action: 'import.failed', message: '用于验证长日志摘要在手机上自然换行', metadata: {}, createdAt: '2026-07-17T08:30:00.000Z' }],
          total: 1,
          totalPages: 1,
          storage: { sizeBytes: 0, retentionDays: 3, minimumLevel: 'error' },
          facets: { sources: [], levels: [] }
        }
      }
    });
  });
  await logsPage.setViewportSize({ width: 390, height: 844 });
  await logsPage.goto('/management/logs');
  await expect(logsPage.getByTestId('system-event-mobile-card')).toBeVisible();
  await expect(logsPage.getByRole('button', { name: '刷新', exact: true })).toHaveCount(1);
  const actions = await Promise.all(['刷新', '导出', '清理', '报告问题'].map((name) =>
    logsPage.getByRole('button', { name, exact: true }).evaluate((button) => button.getBoundingClientRect().top)
  ));
  expect(new Set(actions).size).toBe(1);
  await expect(logsPage.getByTestId('system-event-desktop-table')).toBeHidden();
  await logsPage.close();
});

test('all-books shelves load the next batch while scrolling down', async ({ page }) => {
  const requestedPages: string[] = [];
  const coverRequestUrls: string[] = [];
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.includes('/cover')) coverRequestUrls.push(request.url());
  });
  const books = Array.from({ length: 75 }, (_, index) => ({
    id: `continuous-book-${index + 1}`,
    title: `连续书架读物 ${index + 1}`,
    author: '测试作者',
    type: 'ebook',
    format: 'EPUB',
    formatValue: 'EPUB',
    status: '未读',
    statusValue: 'UNREAD',
    progress: 0,
    tags: [],
    coverUrl: `/api/books/continuous-book-${index + 1}/cover?size=medium`,
    gradient: 'from-orange-100 to-stone-200'
  }));

  await page.route('**/api/books?**', async (route) => {
    const url = new URL(route.request().url());
    const requestedPage = Number(url.searchParams.get('page') ?? '1');
    const requestedPageSize = Number(url.searchParams.get('pageSize') ?? '50');
    requestedPages.push(String(requestedPage));
    const start = (requestedPage - 1) * requestedPageSize;
    await route.fulfill({
      json: {
        ok: true,
        data: {
          books: books.slice(start, start + requestedPageSize),
          total: books.length,
          page: requestedPage,
          pageSize: requestedPageSize,
          totalPages: Math.ceil(books.length / requestedPageSize)
        }
      }
    });
  });

  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/library');

  const shelves = page.getByTestId('library-book-bookshelves');
  await expect(shelves.locator('[data-book-cover="true"]')).toHaveCount(50);
  await expect.poll(() => coverRequestUrls.some((url) => url.includes('/continuous-book-1/cover?size=small'))).toBe(true);
  // Loading the cover can replace its placeholder. Scroll the book title,
  // which remains mounted while the cover image is decoded.
  await shelves.getByText(books[49].title, { exact: true }).scrollIntoViewIfNeeded();
  await expect.poll(() => requestedPages.includes('2')).toBe(true);
  await expect(shelves.locator('[data-book-cover="true"]')).toHaveCount(75);
  await expect(page.getByText('已加载 75 / 75 本')).toBeVisible();
});

test('desktop book list opens details from both the cover and title', async ({ page }) => {
  const requestedPageSizes: string[] = [];
  const requestedPages: string[] = [];
  const requestedSorts: Array<{ sort: string; direction: string }> = [];
  const requestedViews: string[] = [];
  const book = {
    id: 'desktop-list-book',
    title: '桌面列表入口测试',
    author: '测试作者',
    type: 'ebook',
    format: 'EPUB',
    formatValue: 'EPUB',
    status: '未读',
    statusValue: 'UNREAD',
    progress: 0,
    added: '2026-07-20',
    lastRead: '未阅读',
    tags: [],
    publisher: '测试出版社',
    seriesName: '测试系列',
    coverUrl: '/api/books/desktop-list-book/cover',
    coverStatus: 'READY',
    lastReadAt: null,
    importedAt: '2026-07-20T00:00:00.000Z',
    gradient: 'from-orange-100 to-stone-200'
  };
  const managementBooks = Array.from({ length: 20 }, (_, index) => index === 0 ? book : {
    ...book,
    id: `desktop-list-book-${index + 1}`,
    title: `桌面列表入口测试 ${index + 1}`,
    coverUrl: `/api/books/desktop-list-book-${index + 1}/cover`
  });
  await page.route('**/api/books?**', async (route) => {
    const requestUrl = new URL(route.request().url());
    const requestedPageSize = requestUrl.searchParams.get('pageSize') ?? '';
    const requestedPage = requestUrl.searchParams.get('page') ?? '1';
    const requestedSort = requestUrl.searchParams.get('sort') ?? '';
    const requestedDirection = requestUrl.searchParams.get('sortDirection') ?? '';
    const responseBook = requestUrl.searchParams.get('view') === 'bookshelf'
      ? {
          id: book.id,
          title: book.title,
          author: book.author,
          format: book.format,
          gradient: book.gradient,
          coverStatus: 'PENDING',
          coverUrl: book.coverUrl,
          progress: 64
      }
      : book;
    const responseBooks = requestUrl.searchParams.get('view') === 'bookshelf' ? [responseBook] : managementBooks;
    requestedPageSizes.push(requestedPageSize);
    requestedPages.push(requestedPage);
    requestedSorts.push({ sort: requestedSort, direction: requestedDirection });
    requestedViews.push(requestUrl.searchParams.get('view') ?? '');
    const numericPageSize = Number(requestedPageSize);
    await route.fulfill({ json: { ok: true, data: { books: responseBooks, total: 240, page: Number(requestedPage), pageSize: numericPageSize, totalPages: numericPageSize > 0 ? Math.ceil(240 / numericPageSize) : 1 } } });
  });
  await page.setViewportSize({ width: 1280, height: 900 });

  await page.goto('/library');
  await expect(page.getByRole('button', { name: '保存筛选' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '更多筛选' })).toHaveCount(0);
  await page.getByRole('button', { name: '管理图书', exact: true }).click();
  const readingStatusGroup = page.getByRole('group', { name: '阅读状态', exact: true });
  await expect(readingStatusGroup.getByRole('button')).toHaveText(['全部', '在读', '未读', '已读']);
  const desktopMoreFilters = page.getByRole('button', { name: '更多筛选' });
  await expect(desktopMoreFilters).toHaveCSS('height', '48px');
  await desktopMoreFilters.click();
  await expect(page.getByRole('button', { name: '保存筛选' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '网格排序方式' })).toHaveCount(0);
  await desktopMoreFilters.click();
  const managementViewport = page.getByTestId('library-management-viewport');
  const tableViewport = page.getByTestId('book-list-desktop-table');
  const titleHeader = page.getByRole('columnheader', { name: '标题排序' });
  await expect.poll(() => tableViewport.evaluate((table) => table.scrollWidth <= table.clientWidth)).toBe(true);
  const initialHeaderTop = await titleHeader.evaluate((element) => element.getBoundingClientRect().top);
  await expect.poll(() => tableViewport.evaluate((element) => element.scrollHeight > element.clientHeight)).toBe(true);
  await tableViewport.evaluate((element) => { element.scrollTop = element.scrollHeight; });
  await expect.poll(() => tableViewport.evaluate((element) => element.scrollTop)).toBeGreaterThan(0);
  const scrolledHeaderTop = await titleHeader.evaluate((element) => element.getBoundingClientRect().top);
  expect(Math.abs(scrolledHeaderTop - initialHeaderTop)).toBeLessThan(1);
  await expect(managementViewport).toBeInViewport();
  await expect(page.getByTestId('library-pagination')).toBeInViewport();
  expect(await page.evaluate(() => window.scrollY)).toBe(0);
  const pagination = page.getByTestId('library-pagination');
  await expect(pagination.getByText('共 240 本图书', { exact: true })).toBeVisible();
  await expect(pagination.getByText('第 1 / 12 页', { exact: true })).toBeVisible();
  await expect(pagination.getByRole('button', { name: '上一页' })).toBeDisabled();
  await expect(pagination.getByRole('button', { name: '下一页' })).toBeEnabled();
  await expect(pagination.getByRole('button', { name: '第 1 页' })).toHaveAttribute('aria-current', 'page');
  await expect(pagination.getByText('…', { exact: true })).toBeVisible();
  await pagination.getByRole('button', { name: '下一页' }).click();
  await expect.poll(() => requestedPages.at(-1)).toBe('2');
  await expect(pagination.getByRole('button', { name: '第 2 页' })).toHaveAttribute('aria-current', 'page');
  await pagination.getByRole('button', { name: '第 12 页' }).click();
  await expect.poll(() => requestedPages.at(-1)).toBe('12');
  await expect(pagination.getByRole('button', { name: '第 12 页' })).toHaveAttribute('aria-current', 'page');
  await expect(pagination.getByRole('button', { name: '下一页' })).toBeDisabled();
  await expect(pagination.getByRole('button', { name: '第 11 页' })).toBeVisible();
  await expect(page.getByRole('button', { name: '每页数量' })).toContainText('20 本/页');
  await page.getByRole('button', { name: '每页数量' }).click();
  await page.getByRole('option', { name: '100 本/页' }).click();
  await expect.poll(() => requestedPageSizes.at(-1)).toBe('100');
  await page.getByRole('button', { name: '每页数量' }).click();
  await page.getByRole('option', { name: '500 本/页' }).click();
  await expect.poll(() => requestedPageSizes.at(-1)).toBe('500');
  await page.getByRole('button', { name: '每页数量' }).click();
  await page.getByRole('option', { name: '全部显示' }).click();
  await expect.poll(() => requestedPageSizes.at(-1)).toBe('0');
  await expect.poll(() => requestedViews.at(-1)).toBe('management');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
  await expect(page.getByRole('button', { name: '进度排序' })).toHaveCount(0);
  await expect(page.getByRole('columnheader', { name: '标题排序' })).toBeVisible();
  await expect(page.getByRole('columnheader', { name: '作者排序' })).toBeVisible();
  await expect(page.getByRole('columnheader', { name: '系列排序' })).toBeVisible();
  await page.getByRole('button', { name: '标题排序' }).click();
  await expect.poll(() => requestedSorts.at(-1)).toEqual({ sort: 'title', direction: 'asc' });
  await page.getByRole('button', { name: '标题排序，当前正序' }).click();
  await expect.poll(() => requestedSorts.at(-1)).toEqual({ sort: 'title', direction: 'desc' });
  await expect(page).toHaveURL(/sort=title/);
  await expect(page).toHaveURL(/sortDirection=desc/);
  await page.getByRole('button', { name: '作者排序' }).click();
  await expect.poll(() => requestedSorts.at(-1)).toEqual({ sort: 'author', direction: 'asc' });
  await page.getByRole('button', { name: '系列排序' }).click();
  await expect.poll(() => requestedSorts.at(-1)).toEqual({ sort: 'series', direction: 'asc' });
  await page.getByRole('button', { name: '加入时间排序' }).click();
  await expect.poll(() => requestedSorts.at(-1)).toEqual({ sort: 'recent_import', direction: 'desc' });
  await page.getByRole('button', { name: '加入时间排序，当前倒序' }).click();
  await expect.poll(() => requestedSorts.at(-1)).toEqual({ sort: 'recent_import', direction: 'asc' });

  await tableViewport.evaluate((element) => { element.scrollTop = 0; });
  const managedBookRow = page.locator('[data-book-id="desktop-list-book"]');
  await expect(managedBookRow.getByRole('button', { name: '查看《桌面列表入口测试》', exact: true })).toHaveCount(0);
  const managedBookActions = managedBookRow.getByRole('button', { name: '管理《桌面列表入口测试》', exact: true });
  await expect(managedBookActions).toHaveCount(1);
  await managedBookActions.click();
  const managedBookMenu = page.getByRole('menu', { name: '管理图书' });
  await expect(managedBookMenu.getByRole('menuitem')).toHaveText(['编辑', '重新生成图片', '设为已读', '加入书架', '下载', '识别', '重新扫描文件', '删除']);
  await expectMenuHorizontallyAlignedToAnchor(page, managedBookActions, managedBookMenu);
  await page.keyboard.press('Escape');
  await expect(managedBookActions).toBeFocused();
  await managedBookRow.getByRole('checkbox').check();
  await page.getByRole('button', { name: '批量操作', exact: true }).click();
  const batchDialog = page.getByRole('dialog', { name: '批量更新元数据' });
  const addTagInput = batchDialog.getByRole('combobox', { name: '批量添加标签' });
  const removeTagInput = batchDialog.getByRole('combobox', { name: '批量删除标签' });
  await addTagInput.fill('历史');
  await page.getByRole('option', { name: '历史 · 4' }).click();
  await removeTagInput.fill('历史');
  await page.keyboard.press('Enter');
  await expect(batchDialog.getByText('同一标签同时添加和删除时，以添加为准：')).toBeVisible();
  await expect(batchDialog.getByRole('button', { name: '移除标签“历史”' })).toHaveCount(2);
  await expect(batchDialog.getByRole('button', { name: '删除', exact: true })).toHaveCount(1);
  await expect(batchDialog.getByRole('button', { name: '合并', exact: true })).toHaveCount(0);
  await batchDialog.getByRole('button', { name: '关闭批量操作' }).click();
  await page.locator('[data-book-id="desktop-list-book-2"]').getByRole('checkbox').check();
  await page.getByRole('button', { name: '批量操作', exact: true }).click();
  const twoBookDialog = page.getByRole('dialog', { name: '批量更新元数据' });
  await expect(twoBookDialog.getByRole('button', { name: '合并', exact: true })).toHaveCount(0);
  await expect(twoBookDialog.getByRole('button', { name: '删除', exact: true })).toHaveCount(1);
  await twoBookDialog.getByRole('button', { name: '关闭批量操作' }).click();
  await managedBookRow.click({ button: 'right' });
  await expect(page.getByRole('menuitem', { name: /删除图书/ })).toHaveCount(1);
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: '清空', exact: true }).click();

  await page.getByRole('button', { name: '查看《桌面列表入口测试》封面' }).click();
  await expect(page).toHaveURL((url) => url.pathname === '/books/desktop-list-book' && url.searchParams.get('returnTo') === '/library?sortDirection=asc');

  await page.goto('/library');
  await page.getByRole('button', { name: '查看《桌面列表入口测试》详情' }).click();
  await expect(page).toHaveURL((url) => url.pathname === '/books/desktop-list-book' && url.searchParams.get('returnTo') === '/library');

  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/library');
  await expect(page.getByTestId('book-list-mobile-card').first().getByRole('button', { name: /管理《/ })).toBeVisible();
});

test('all-books displays books without covers in bookshelf and management views', async ({ page }) => {
  await page.route('**/api/books?**', async (route) => {
    await route.fulfill({ json: { ok: true, data: {
      books: [{
        id: 'book-without-cover', title: '暂无封面的图书', author: null,
        coverUrl: '', coverStatus: 'PENDING', progress: 0, statusValue: 'UNREAD',
        resourceImportSummary: { ready: 1, pending: 0, failed: 0 }
      }], total: 1, page: 1, pageSize: 50, totalPages: 1
    } } });
  });
  await page.setViewportSize({ width: 1280, height: 900 });
  await page.goto('/library');
  const shelves = page.getByTestId('library-book-bookshelves');
  await expect(shelves.locator('[data-book-cover="true"]')).toHaveCount(1);
  await expect(shelves.getByAltText('暂无封面的图书的缺省封面')).toBeVisible();
  await page.getByRole('button', { name: '管理图书', exact: true }).click();
  const table = page.getByTestId('book-list-desktop-table');
  await expect(table.getByText('暂无封面的图书', { exact: true })).toBeVisible();
  await expect(table.getByAltText('暂无封面的图书的缺省封面')).toBeVisible();
  await expect(page.getByText('LIBRARY_BOOK_SUMMARY_INVALID_coverUrl')).toHaveCount(0);
});


test('existing smart shelf loads editable rules, guards unsaved changes and preserves base filters', async ({ page }) => {
  const originalRules = {
    search: '作品', authors: ['岛田庄司'], tags: ['推理'], statuses: ['UNREAD'],
    includedBookIds: ['included-book'],
    combinator: 'ALL',
    conditions: [{ field: 'sourcePath', operator: 'contains', value: '岛田庄司' }]
  };
  let shelf = {
    id: 'smart-path', name: '岛田庄司作品集', description: null, kind: 'SMART',
    pinned: false, rules: originalRules, rulesStatus: 'VALID', unsupportedRuleFields: [],
    bookCount: 1, total: 1, page: 1, totalPages: 1, collectionIds: [],
    books: [{ id: 'book-a', title: '螺丝人', author: '岛田庄司', progress: 0 }]
  };
  let savedBody: Record<string, unknown> | undefined;
  await mockWebAppApi(page, async (route, url) => {
    if (url.pathname === '/api/library/filter-schema') {
      await route.fulfill({ json: { ok: true, data: {
        fields: [{ key: 'sourcePath', label: '原始文件路径', group: '来源与归档', type: 'text', operators: ['contains', 'equals'], options: [] }], maxConditions: 30
      } } });
      return true;
    }
    if (url.pathname === '/api/shelves') {
      await route.fulfill({ json: { ok: true, data: { shelves: [shelf] } } });
      return true;
    }
    if (url.pathname === '/api/shelves/smart-path') {
      if (route.request().method() === 'PATCH') {
        savedBody = route.request().postDataJSON();
        shelf = { ...shelf, rules: { ...originalRules, conditions: [{ field: 'sourcePath', operator: 'contains', value: '御手洗' }] } };
      }
      await route.fulfill({ json: { ok: true, data: { shelf } } });
      return true;
    }
    return false;
  });
  await page.goto('/shelves?shelf=smart-path&edit=1');
  const pathValue = page.getByRole('textbox', { name: '原始文件路径筛选值' });
  await expect(pathValue).toHaveValue('岛田庄司');
  await expect(page.getByRole('button', { name: '添加条件', exact: true })).toBeEnabled();
  await pathValue.fill('御手洗');
  await page.getByRole('button', { name: '取消', exact: true }).click();
  const confirmation = page.getByRole('dialog');
  await expect(confirmation).toContainText('放弃未保存的更改');
  await confirmation.getByRole('button', { name: '取消', exact: true }).click();
  await expect(pathValue).toHaveValue('御手洗');
  await page.getByRole('button', { name: '保存更改', exact: true }).click();
  await expect.poll(() => savedBody).toBeDefined();
  expect(savedBody?.rules).toEqual({
    ...originalRules, conditions: [{ field: 'sourcePath', operator: 'contains', value: '御手洗' }]
  });
  expect(savedBody).not.toHaveProperty('pinned');
  await expect(page).toHaveURL(/shelves\?shelf=smart-path$/);
  await expect(page.getByText('螺丝人', { exact: true })).toBeVisible();
});

const downloadServers: Server[] = [];
test.afterEach(async () => {
  await Promise.all(downloadServers.splice(0).map((server) => new Promise<void>((resolve, reject) => {
    server.closeAllConnections();
    server.close((error) => error ? reject(error) : resolve());
  })));
});

async function mockDownloadBook(page: Page, counts: number[], english = false) {
  const requests: string[] = [];
  const server = createServer((request, response) => {
    const url = new URL(request.url ?? '/', 'http://localhost');
    requests.push(url.pathname + url.search);
    response.writeHead(200, {
      'Content-Type': 'application/octet-stream',
      'Content-Disposition': `attachment; filename="${url.pathname.split('/').at(-1)}.txt"`
    });
    response.end(`original:${url.pathname}`);
  });
  downloadServers.push(server);
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address();
  if (!address || typeof address === 'string') throw new Error('Download server did not bind a TCP port');
  const origin = `http://127.0.0.1:${address.port}`;
  const resources = counts.map((count, index) => ({
    id: `download-volume-${index}`, bookId: 'download-book', sourceNodeId: `volume-node-${index}`,
    title: `Volume ${index + 1}`, format: count > 1 ? 'AUDIOBOOK_DIR' : 'TXT',
    sortOrder: index, hidden: false, readable: true, importStatus: 'READY',
    assets: Array.from({ length: count }, (_, file) => ({
      id: `download-${index}-${file}`, resourceId: `download-volume-${index}`, sourceNodeId: `file-${index}-${file}`,
      title: `original-${index}-${file}.txt`, role: count > 1 ? 'TRACK' : 'PRIMARY', mimeType: 'text/plain',
      sizeBytes: 12, sortOrder: file, url: `/api/assets/download-${index}-${file}`,
      downloadUrl: `${origin}/api/assets/download-${index}-${file}?download=true`
    }))
  }));
  await page.unroute('**/api/**');
  await mockWebAppApi(page, async (route, url) => {
    if (url.pathname.endsWith('/api/auth/me')) {
      await route.fulfill({ json: { ok: true, data: {
        user: { id: 'web-user', account: 'member@example.com', name: 'Member', role: 'member' },
        authorization: { isAdmin: false, canManageSystem: false, allLibraryScopes: true, libraryIds: [], canViewManualImports: false, authzVersion: 1 }
      } } });
      return true;
    }
    if (url.pathname.endsWith('/api/app-config')) {
      await route.fulfill({ json: { ok: true, data: { language: english ? 'en-US' : 'zh-CN' } } });
      return true;
    }
    if (url.pathname.endsWith('/api/books/download-book/contents')) {
      const entry = (index: number) => ({
        sourceNodeId: `volume-node-${index}`, parentSourceNodeId: index === 1 ? 'series-node' : 'download-node',
        name: resources[index].title, title: resources[index].title, kind: counts[index] === 1 ? 'FILE' : 'FOLDER',
        physicalKind: counts[index] === 1 ? 'REGULAR_FILE' : 'DIRECTORY',
        hasChildren: counts[index] > 1, resourceId: resources[index].id, sizeBytes: 12 * counts[index]
      });
      const nested = url.searchParams.get('sourceNodeId') === 'series-node';
      const entries = nested ? [entry(1)] : resources.map((_, index) => index === 1 ? {
        sourceNodeId: 'series-node', parentSourceNodeId: 'download-node', name: 'Series', title: 'Series',
        kind: 'FOLDER', physicalKind: 'DIRECTORY', hasChildren: true, resourceId: null, sizeBytes: null
      } : entry(index));
      await route.fulfill({ json: { ok: true, data: {
        bookId: 'download-book', currentSourceNodeId: nested ? 'series-node' : 'download-node', currentResourceId: null,
        entries, page: 1, pageSize: 100, total: entries.length, totalPages: 1
      } } });
      return true;
    }
    if (url.pathname.endsWith('/api/books/download-book')) {
      await route.fulfill({ json: { ok: true, data: { id: 'download-book', sourceNodeId: 'download-node', title: 'Download Book', resources } } });
      return true;
    }
    if (url.pathname.includes('/api/assets/') || url.pathname.endsWith('/resources/download')) {
      requests.push(url.pathname + url.search);
      await route.fulfill({ body: `original:${url.pathname}`, headers: { 'Content-Type': 'application/octet-stream', 'Content-Disposition': `attachment; filename="${url.pathname.split('/').at(-1)}.txt"` } });
      return true;
    }
    return false;
  });
  await page.goto('/books/download-book');
  const anchor = page.getByRole('button', { name: english ? 'Manage book Download Book' : '管理图书 Download Book', exact: true });
  async function open() {
    await anchor.click();
    await page.getByRole('menuitem', { name: english ? 'Download' : '下载', exact: true }).click();
  }
  return { requests, anchor, open };
}

test('book downloads select volumes, preserve individual links, and reset selection with focus on close', async ({ page }) => {
  const { requests, anchor, open } = await mockDownloadBook(page, [1, 2, 0]);
  await open();
  const dialog = page.getByRole('dialog', { name: '选择下载卷册' });
  const submit = dialog.getByRole('button', { name: '下载所选文件' });
  await expect(submit).toBeDisabled();
  await expect(dialog.getByRole('checkbox', { name: 'Volume 3' })).toBeDisabled();
  let folderUnavailable = true;
  await page.route((url) => url.pathname.endsWith('/api/books/download-book/contents'), async (route) => {
    if (new URL(route.request().url()).searchParams.get('sourceNodeId') === 'series-node' && folderUnavailable) {
      await route.fulfill({ status: 503, json: { ok: false, error: { message: 'Unavailable' } } });
    } else await route.fallback();
  });
  await expect(dialog.getByRole('checkbox', { name: 'Volume 2' })).toHaveCount(0);
  await dialog.getByRole('button', { name: 'Series', exact: true }).click();
  await expect(dialog.getByRole('alert')).toHaveText('读取目录失败');
  expect(requests).toEqual([]);
  folderUnavailable = false;
  await dialog.getByRole('button', { name: '重试', exact: true }).click();
  await dialog.getByRole('button', { name: /Volume 2/ }).click();
  await expect(dialog.getByRole('link')).toHaveCount(3);
  expect(await dialog.evaluate((element) => element.scrollWidth <= element.clientWidth)).toBe(true);
  await page.screenshot({ path: test.info().outputPath('download-tree.png') });
  await dialog.getByRole('checkbox', { name: '全选', exact: true }).check();
  await expect(dialog.getByRole('checkbox', { name: 'original-0-0.txt' })).toBeChecked();
  await dialog.getByRole('checkbox', { name: 'original-0-0.txt' }).uncheck();
  await submit.click();
  await expect.poll(() => requests.length).toBe(2);
  expect(requests).toEqual(['/api/assets/download-1-0?download=true', '/api/assets/download-1-1?download=true']);
  await expect(dialog.getByRole('status')).toHaveText('已发起下载');
  await expect(dialog.getByRole('link')).toHaveCount(3);
  await page.keyboard.press('Escape');
  await expect(dialog).not.toBeVisible();
  await expect(anchor).toBeFocused();
  await open();
  await expect(submit).toBeDisabled();
  await dialog.getByRole('button', { name: 'Series', exact: true }).click();
  await expect(dialog.getByRole('checkbox', { name: 'Volume 2' })).not.toBeChecked();
  await expect(dialog.getByRole('status')).toHaveCount(0);
  const manual = page.waitForEvent('download');
  await dialog.getByRole('link', { name: '下载 original-0-0.txt', exact: true }).click();
  expect((await manual).suggestedFilename()).toBe('download-0-0.txt');
  await dialog.getByRole('button', { name: '关闭', exact: true }).last().click();
  expect(requests).toHaveLength(3);
});

test('book downloads send the sole original directly and disable books without files', async ({ page }) => {
  const { requests, open } = await mockDownloadBook(page, [1]);
  const downloaded = page.waitForEvent('download');
  await open();
  const file = await downloaded;
  expect(file.suggestedFilename()).toBe('download-0-0.txt');
  const stream = await file.createReadStream();
  const chunks: Buffer[] = [];
  for await (const chunk of stream) chunks.push(Buffer.from(chunk));
  expect(Buffer.concat(chunks).toString()).toBe('original:/api/assets/download-0-0');
  expect(requests).toEqual(['/api/assets/download-0-0?download=true']);
  await expect(page.getByRole('dialog')).toHaveCount(0);
  const empty = await mockDownloadBook(page, [0]);
  await empty.anchor.click();
  await expect(page.getByRole('menuitem', { name: '下载', exact: true })).toBeDisabled();
  expect(empty.requests).toEqual([]);
});

test('book downloads show English controls and preserve user file titles', async ({ page }) => {
  const { open, requests } = await mockDownloadBook(page, [2], true);
  await open();
  const dialog = page.getByRole('dialog', { name: 'Select volumes to download' });
  await expect(dialog.getByRole('button', { name: 'Download selected files' })).toBeDisabled();
  await expect(dialog.getByRole('checkbox', { name: 'Select all', exact: true })).toBeVisible();
  await dialog.getByRole('button', { name: /Volume 1/ }).click();
  await expect(dialog.getByRole('link', { name: /original-0-0.txt/ })).toBeVisible();
  await page.keyboard.press('Escape');
  expect(requests).toEqual([]);
});
