import { expect, test } from '@playwright/test';
import type { StoredProxy } from '../generated/network-proxy';

test('network and proxy opens directly and connection tests use the same draft', async ({ page }) => {
  const initial = { connection: null, presets: [], domains: [], presetDomains: { updates: ['ghcr.io'], github: ['github.com'], bangumi: ['bgm.tv'] } };
  let tested: unknown;
  let saved: unknown;
  await page.context().addCookies([{ name: 'shuku_session', value: 'proxy-session', domain: '127.0.0.1', path: '/' }]);
  await page.route('**/api/**', async route => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    const ok = (data: unknown) => route.fulfill({ json: { ok: true, data } });
    if (path === '/api/auth/me') return ok({ user: { id: 'proxy-admin', account: 'proxy@example.com', name: 'Admin', role: 'admin', locale: 'zh-CN' }, authorization: { isAdmin: true, canManageSystem: true, authzVersion: 1 } });
    if (path.endsWith('/network-proxy/test')) {
      const draft: StoredProxy = request.postDataJSON();
      tested = draft;
      return ok(draft.connection
        ? [{ host: 'ghcr.io', rules: ['updates'], result: 'timeout', status: null }]
        : [{ host: 'ghcr.io', rules: [], result: 'connected', status: 401 }]);
    }
    if (path.endsWith('/network-proxy') && request.method() === 'PUT') {
      const payload = request.postDataJSON();
      saved = payload;
      return ok({ ...initial, ...payload, connection: { ...payload.connection, passwordConfigured: true } });
    }
    if (path.endsWith('/network-proxy')) return ok(initial);
    return ok({ shelves: [], settings: {}, libraries: [], backups: [], language: 'zh-CN' });
  });
  await page.goto('/settings');
  await expect(page.getByRole('heading', { name: '个人信息' })).toBeVisible();
  const menu = page.getByRole('button', { name: '打开导航菜单' });
  if (await menu.isVisible()) await menu.click();
  await page.getByRole('navigation', { name: '设置分类' }).getByRole('link', { name: '网络与代理' }).click();
  await expect(page).toHaveURL(/\/settings\/data$/);
  const content = page.getByTestId('app-shell-content');
  await expect(content.getByRole('heading', { name: '网络与代理' })).toBeVisible();
  await expect(content.getByRole('navigation', { name: '页面分区' })).toHaveCount(0);
  await expect(content.getByText(/备份与恢复|空间管理/)).toHaveCount(0);
  await expect(content.getByText('使用服务器当前的网络设置测试版本更新、GitHub 和 Bangumi。')).toBeVisible();
  const testConnection = content.getByRole('button', { name: '测试连接' });
  await testConnection.click();
  await expect(content.getByText('连接成功', { exact: true })).toBeVisible();
  expect(tested).toEqual({ connection: null, presets: [], domains: [] });
  expect(saved).toBeUndefined();
  const protocol = content.getByRole('button', { name: '协议' });
  await protocol.click();
  await page.getByRole('option', { name: 'HTTP', exact: true }).click();
  await protocol.press('Enter');
  await protocol.press('ArrowDown');
  await protocol.press('Enter');
  await expect(protocol).toHaveText('SOCKS5');
  await content.getByLabel('服务器地址').fill('proxy.example.com');
  await content.getByLabel('端口').fill('1080');
  await content.getByLabel('密码（可选）').fill('proxy-test-password');
  await content.getByLabel('版本更新').check();
  await content.getByLabel('自定义域名', { exact: false }).fill('metadata.home.arpa');
  await content.getByText('查看域名', { exact: true }).click();
  await expect(content.getByText('ghcr.io', { exact: true })).toBeVisible();
  await testConnection.click();
  await expect(content.getByText('连接超时')).toBeVisible();
  expect(saved).toBeUndefined();
  expect(tested).toMatchObject({ connection: { protocol: 'socks5', host: 'proxy.example.com', port: 1080, password: 'proxy-test-password' }, presets: ['updates'], domains: ['metadata.home.arpa'] });
  await content.getByRole('button', { name: '保存设置' }).click();
  await expect(content.getByText('代理设置已保存')).toBeVisible();
  expect(saved).toEqual(tested);
  await expect(content.getByLabel('密码（可选）')).toHaveValue('');
  await expect(content.getByLabel('密码（可选）')).toHaveAttribute('placeholder', '已配置');
  await page.goBack();
  await expect(page).toHaveURL(/\/settings$/);
});
