// Start server.mjs first. Set CHROME_PATH to use a system browser instead of Playwright's Chromium.
import { createRequire } from 'node:module';
import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import assert from 'node:assert/strict';
const { chromium, expect } = createRequire(new URL('../../apps/web/package.json', import.meta.url))(
  '@playwright/test',
);
const origin = 'http://127.0.0.1:' + (process.env.PORT || 4174);
const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH });
const context = await browser.newContext({ viewport: { width: 1440, height: 940 } });
const p = await context.newPage();
const errors = [];
p.context().on('weberror', (e) => errors.push(e.error().message));
p.context().on('request', (r) => {
  if (!r.url().startsWith(origin + '/') || r.method() !== 'GET') errors.push(r.url());
});
const dir = await mkdtemp(join(tmpdir(), 'ermao-demo-'));
p.setDefaultTimeout(4000);
const find = (s) => p.locator(s).first();
const click = (s) => find(s).click();
const btn = (s, name) => p.locator(s).getByRole('button', { name, exact: true }).first().click();
const has = (s, text) => expect(find(s)).toContainText(text);
const close = () => p.keyboard.press('Escape');
const jump = async (n) => {
  await p.clock.fastForward(n);
  await p.waitForTimeout(80);
};
const sample = async (i) => {
  await click('.phone .example');
  await click('.samples button:nth-child(' + i + ')');
};
const demo = async (label) => {
  await btn('#bar', '演示工具');
  await btn('.demo', label);
};
const mock = (name) => ({ name, buffer: Buffer.from('metadata'), mimeType: 'application/octet-stream' });
try {
  await p.clock.install();
  await p.goto(origin);
  for (const [item, name] of [
    ['首页', '首页'],
    ['全部', '图书库'],
  ]) {
    await btn('nav', item);
    await btn('.library', '上传读物');
    await has('.back', '返回' + name);
    await click('.back');
    await has('main h1', name);
  }
  await btn('.library', '上传读物');
  await click('.target');
  await btn('.crumbs', '书库');
  for (const k of ['我的图书', '小说', '科幻']) await btn('.dirList', k);
  await btn('dialog', '确认选择');
  await has('.target', '科幻');
  await p.reload();
  await has('.target', '科幻');
  const local = find('aside input[type=file]');
  await local.setInputFiles([mock('同名.epub'), mock('另一册.pdf')]);
  await has('.rows .row', '2 个文件');
  await local.setInputFiles([mock('同名.epub')]);
  await click('.rows .rowTitle');
  await has('.tree', '同名-1.epub');
  await close();
  const sub = join(dir, '上卷');
  await mkdir(sub);
  await writeFile(join(sub, '章.epub'), 'demo');
  await find('aside [webkitdirectory]').setInputFiles(dir);
  await click('.rows .rowTitle');
  await has('.tree', '上卷');
  await close();
  const data = await p.evaluateHandle(() => {
    const dt = new DataTransfer();
    dt.items.add(new File(['test'], '拖入.pdf'));
    return dt;
  });
  await find('aside .pick').dispatchEvent('drop', { dataTransfer: data });
  await has('.rows .row', '拖入.pdf');
  console.log('Navigation, target, multi-select, duplicates, folder, drop OK');
  await btn('.methods', 'WiFi 传书');
  await click('.wifi .primary');
  await find('.phone .pick').waitFor();
  await find('.phone input[type=file]').setInputFiles(mock('手机文件.epub'));
  await has('.rows .row', '手机文件.epub');
  await sample(3);
  await sample(4);
  await sample(2);
  await expect(p.locator('.phone .row')).toHaveCount(4);
  await expect(p.locator('.phone progress')).toHaveCount(4);
  assert.equal(
    await p.evaluate(
      () =>
        document.querySelector('.rows progress').value === document.querySelector('.phone progress').value,
    ),
    true,
  );
  await btn('.methods', '本机上传');
  await has('.heading', 'WiFi 接收中');
  await jump(9000);
  await has('.rows .row', '正在保存');
  await jump(1400);
  await has('.rows .row', '正在扫描');
  await jump(1550);
  await has('.rows .row', '正在入库');
  await jump(2000);
  for (const [index, n, books] of [
    [1, 12, 12],
    [2, 36, 1],
    [3, 196, 1],
  ]) {
    await click('.rows article:nth-child(' + index + ') .rowTitle');
    await expect(p.locator('.treeFile')).toHaveCount(n);
    await expect(p.locator('.books button')).toHaveCount(books);
    await click('.books button');
    await has('.dialogHead', '图书详情');
    await close();
  }
  console.log('Shared sessions, appended batches, publication, scans, 12 / 1 / 1 results OK');
  await btn('.methods', '链接下载');
  const input = find('textarea');
  await input.fill('invalid\nhttps://test.invalid/a.epub');
  await has('.http', '第 1 行');
  await input.fill('http://test.invalid/a.epub\nhttps://test.invalid/b.pdf');
  await click('.http .primary');
  await btn('.rows', '暂停');
  const paused = await find('.rows progress').getAttribute('value');
  await jump(2200);
  assert.equal(await find('.rows progress').getAttribute('value'), paused);
  await btn('.rows', '继续');
  await btn('.rows', '取消下载');
  await has('.rows .row', '已取消');
  await input.fill('https://test.invalid/test');
  await find('.http input').fill('新文件.pdf');
  await click('.http .primary');
  await has('.rows .row', '新文件.pdf');
  await sample(1);
  await demo('模拟断网');
  await has('.rows .row', '网络中断');
  await btn('.phone', '重新连接');
  await click('.phone .rowTitle');
  await btn('dialog', '重新发送');
  await close();
  await click('.rows article:nth-child(2) .rowTitle');
  await btn('dialog', '继续下载');
  await close();
  await demo('部分失败');
  await btn('dialog', '只看失败');
  await expect(p.locator('.treeFile')).toHaveCount(1);
  await btn('dialog', '仅重试失败项');
  await jump(4200);
  await expect(p.locator('.books button')).toHaveCount(12);
  await close();
  for (const [error, action] of [
    ['文件保存失败', '重试保存'],
    ['扫描登记失败', '重新扫描'],
    ['入库失败', '重新扫描'],
  ]) {
    await demo(error);
    await btn('dialog', action);
    await jump(5100);
    await has('.detailHeading', '已入库');
    await close();
  }
  console.log('HTTP controls, network, retries, rescan OK');
  await btn('.methods', 'WiFi 传书');
  const old = await find('.copy input').inputValue();
  await click('.target');
  await btn('.dirList', '返回上级');
  await btn('dialog', '确认选择');
  await btn('dialog', '更新链接');
  const url = await find('.copy input').inputValue();
  assert.notEqual(old, url);
  const phone = await p.context().newPage();
  await phone.goto(url);
  await phone.locator('.phone .pick').waitFor({ timeout: 4000 });
  await phone.locator('.phone input[type=file]').first().setInputFiles(mock('链接.epub'));
  await has('.rows .row', '链接.epub');
  await btn('aside', '结束传书');
  await has('dialog', '继续完成');
  await btn('dialog', '确认结束');
  await has('.phone', '本次传书已结束');
  await jump(15000);
  await has('.phone .row', '已入库');
  await expect(phone.locator('.phone .row').first()).toContainText('已入库');
  await phone.reload();
  await expect(phone.locator('.phone')).toContainText('传书链接无效');
  await phone.close();
  await btn('#bar', '手机端');
  await p.setViewportSize({ width: 390, height: 844 });
  await btn('.phone', '模拟重新扫码');
  await find('.phone .pick').waitFor();
  await btn('#bar', 'English');
  await has('.phone', 'WiFi transfer');
  assert.equal(await find('.phone').evaluate((n) => n.scrollWidth - n.clientWidth), 0);
  await p.setViewportSize({ width: 1280, height: 800 });
  await btn('#bar', 'Reset');
  await has('.target', '新增图书');
  await p.goto(origin + '/?view=both&wifi=1');
  await btn('.phone', '模拟扫码');
  await find('.phone .pick').waitFor();
  await demo('手机不支持文件夹');
  await has('.phone', '请多选文件');
  await demo('目录读取失败');
  await btn('dialog', '重新加载');
  await has('.dirList', '我的图书');
  await close();
  await demo('本地文件需重选');
  await find('footer input').setInputFiles(mock('本机文档.pdf'));
  await jump(15000);
  await has('.detailHeading', '已入库');
  await close();
  await demo('无效链接');
  await has('.phone', '传书链接无效');
  assert.deepEqual(errors, []);
  console.log('Session rotation, copy link, end, phone, locale, reset, local-only requests OK');
} finally {
  await browser.close();
  await rm(dir, { recursive: true, force: true });
}
