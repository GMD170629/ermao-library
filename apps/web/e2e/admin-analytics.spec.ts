import { expect, test } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { analyticsSession } from './fixtures/library-analytics';

for (const locale of ['zh-CN', 'en-US']) {
  test('collection rankings, scoped charts, export and details in ' + locale, async ({ page }) => {
    const en = locale === 'en-US';
    const reads = await analyticsSession(page, locale);
    const root = page.locator('main').first();
    const button = (name: string) => root.getByRole('button', { name, exact: true });
    const link = (name: string) => root.getByRole('link', { name, exact: true });
    const fit = async () => {
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    };
    await page.goto('/settings/stats');
    await expect(root.getByRole('heading', { name: en ? 'Books by library' : '书库分布' })).toBeVisible();
    await fit();
    await button(en ? 'Series' : '系列').click();
    const series = root.getByRole('link', { name: /西岸纪事/ });
    await expect(series).toHaveAttribute('href', /\/settings\/table.*facetKind=SERIES.*facetId=s\+%26\+1.*sort=series_index/);
    await button(en ? 'Tags' : '标签').click();
    await expect(root.getByText('山川', { exact: true })).toBeVisible();
    const exportFile = page.waitForEvent('download');
    await button(en ? 'Export CSV' : '导出统计').click();
    const csv = await exportFile;
    expect(csv.suggestedFilename()).toBe(en ? 'Collection statistics.csv' : '藏书统计.csv');
    const content = await readFile(await csv.path(), 'utf8');
    expect(content).toContain("'=1+2");
    expect(content).toContain('西岸纪事');
    await button(en ? 'Filter by library' : '筛选书库').click();
    await page.getByRole('option', { name: '文库 A' }).click();
    await expect(root.getByRole('link', { name: /EPUB/ })).toHaveAttribute('href', /libraryId=a&format=EPUB&state=readable/);
    await link(en ? 'Collection trends' : '收藏趋势').click();
    await button(en ? 'Last 7 days' : '近 7 天').click();
    const chart = root.getByRole('region', { name: en ? 'Collection growth' : '入库趋势' });
    await expect(chart.locator('button[aria-label]')).toHaveCount(7);
    expect(reads.at(-1)?.searchParams.get('libraryId')).toBe('a');
    expect(reads.at(-1)?.searchParams.get('timeZone')).toBeTruthy();
    await button(en ? 'Total' : '累计').click();
    await chart.locator('button[aria-label]').nth(2).press('Enter');
    await expect(root.getByText(en ? 'No books added during this period' : '所选时间内没有新增图书')).toBeVisible();
    expect(reads.at(-1)?.searchParams.get('bucket')).toBe('2026-12-03');
    await expect(button(en ? 'Total' : '累计')).toHaveAttribute('aria-pressed', 'true');
    await chart.locator('button[aria-label]').nth(3).click();
    await expect(root.locator('a[href^="/books/book-"]')).toHaveCount(3);
    await button(en ? 'Last 12 months' : '近 12 个月').click();
    await expect(chart.locator('button[aria-label]')).toHaveCount(12);
    await fit();
    await link(en ? 'My reading activity' : '我的阅读分析').click();
    await expect(root.getByText('67%', { exact: true })).toBeVisible();
    await button(en ? 'Unread' : '未读').click();
    await expect(root.locator('a[href^="/books/book-"]')).toHaveCount(8);
    await expect(root.getByText('67%', { exact: true })).toHaveCount(0);
    await link(en ? 'Next Page' : '下一页').click();
    await expect(root.locator('a[href^="/books/book-"]')).toHaveCount(4);
    const list = root.getByRole('region', { name: en ? 'Reading details' : '阅读明细' });
    await expect(list).toBeInViewport();
    expect(Object.fromEntries(reads.at(-1)!.searchParams)).toEqual({ libraryId: 'a', status: 'UNREAD', page: '2', pageSize: '8' });
    await fit();
    await link(en ? 'File storage usage' : '文件占用分析').click();
    await expect(root.getByRole('heading', { name: en ? 'Storage by file size' : '文件大小分布' })).toBeVisible();
    await root.locator('a[href*="band=xl"]').click();
    await expect(root.getByText(en ? 'No files in this size range' : '此大小范围内没有文件')).toBeVisible();
    await root.locator('a[href*="band=lg"]').click();
    const file = root.getByRole('link', { name: /水鸟/ });
    await expect(file).toHaveAttribute('href', /\/settings\/resources\?sourceNodeId=source-book-0&libraryId=a&state=readable/);
    await expect(file).toContainText(en ? 'Used by 2 resources' : '2 个资源引用');
    expect(reads.at(-1)?.searchParams.get('band')).toBe('lg');
    await fit();
  });
}

test('slow detail requests keep the chart and hide old results, changing library removes both', async ({ page }) => {
  await analyticsSession(page, 'zh-CN');
  const root = page.locator('main').first();
  await page.goto('/settings/reading');
  await expect(root.getByText('67%')).toBeVisible();
  let release!: () => void;
  const gate = new Promise<void>((resolve) => { release = resolve; });
  await page.route('**/api/management/library/analytics/reading?**', async (route) => {
    await gate;
    await route.fallback();
  });
  const button = (name: string) => root.getByRole('button', { name, exact: true });
  const target = root.getByRole('region', { name: '阅读明细' });
  try {
    await button('未读').scrollIntoViewIfNeeded();
    await button('未读').click();
    await expect(target).toHaveAttribute('aria-busy', 'true');
    await expect(button('未读')).toBeInViewport();
    await expect(root.getByText('67%')).toHaveCount(0);
    await expect(root.getByText('40 本可读图书')).toBeVisible();
    await button('筛选书库').click();
    await page.getByRole('option', { name: '文库 A' }).click();
    await expect(root.getByText('40 本可读图书')).toHaveCount(0);
    await expect(target).toHaveCount(0);
  } finally {
    release();
  }
  await expect(root.getByText('27 本可读图书')).toBeVisible();
  await expect(root.getByText('40 本可读图书')).toHaveCount(0);
  await expect(root.getByText('67%')).toHaveCount(0);
});

test('errors, empty library and revoked permissions are distinct', async ({ page }) => {
  await analyticsSession(page, 'zh-CN');
  let attempt = 0;
  await page.route('**/api/management/library/analytics/reading**', (route) => {
    attempt++;
    if (attempt === 1) return route.fulfill({ status: 503 });
    if (attempt === 2) return route.fulfill({ json: { ok: true, data: { libraries: [], items: [] } } });
    return route.fulfill({ status: 403 });
  });
  await page.goto('/settings/reading');
  const main = page.locator('main').first();
  await expect(main.getByRole('alert')).toContainText('读取数据分析失败');
  await main.getByRole('button', { name: '重试', exact: true }).click();
  await expect(main.getByText('暂无可读图书')).toBeVisible();
  await main.getByRole('button', { name: '刷新', exact: true }).click();
  await expect(page).toHaveURL(/\/forbidden$/);
});

test('members cannot request management statistics through a deep link', async ({ page }) => {
  const reads = await analyticsSession(page, 'zh-CN', false);
  await page.goto('/settings/stats');
  await expect(page).toHaveURL(/\/forbidden$/);
  expect(reads).toEqual([]);
});
