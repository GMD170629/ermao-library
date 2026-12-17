import { expect, test } from '@playwright/test';

test('phone pairing shows a single QR, approves only the selected device and revokes unfinished invitations', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'shuku_session', value: 'pairing-test', url: new URL('/', baseURL).href }]);
  let state = 'waiting';
  let applications: { applicationId: string; device: string; code: string }[] = [];
  let starts = 0;
  const cancellations: string[] = [];
  const approvals: string[] = [];
  let releaseStart!: () => void;
  const pending = new Promise<void>(resolve => { releaseStart = resolve; });
  const id = (index: number) => String(index).repeat(43);
  await page.route('**/api/**', async route => {
    const req = route.request();
    const path = new URL(req.url()).pathname;
    const reply = (data: unknown) => route.fulfill({ json: { ok: true, data } });
    if (path === '/api/auth/me') return reply({
      user: { id: 'owner', account: 'owner@example.com', name: 'Owner', role: 'admin', locale: 'zh-CN' },
      authorization: { isAdmin: true, canManageSystem: true, authzVersion: 1 }
    });
    if (path.startsWith('/api/shelves')) return reply({ shelves: [] });
    if (path === '/api/auth/pair/start') {
      const invitationId = id(++starts);
      state = 'waiting';
      applications = [];
      if (starts === 4) await pending;
      return reply({ invitationId, serverIdentity: 'library', expiresAt: Date.now() + 60000,
        pollIntervalMs: 100, fnosGateway: '/app/ermao-books' });
    }
    if (path === '/api/auth/pair/status') return reply({ state, applications });
    if (path === '/api/auth/pair/approve') {
      const { applicationId, approve } = req.postDataJSON();
      if (approve) {
        approvals.push(applicationId);
        state = 'approved';
        applications = [];
      } else applications = applications.filter(device => device.applicationId !== applicationId);
      return reply({ accepted: true });
    }
    if (path === '/api/auth/pair/cancel') {
      cancellations.push(req.postDataJSON().invitationId);
      return reply({ accepted: true });
    }
    return reply({});
  });

  await page.goto('/settings');
  const connect = page.getByRole('button', { name: '连接手机' });
  const dialog = page.getByRole('dialog', { name: '连接手机' });
  const qr = dialog.locator('svg:has(title)');
  await connect.click();
  await expect(page.getByText('飞牛账号关联')).toHaveCount(0);
  await expect(qr).toBeVisible();
  await expect(dialog.getByRole('button')).toHaveCount(1);
  await expect(dialog.locator('input, textarea, details')).toHaveCount(0);
  await expect(dialog).not.toContainText(/owner@example|复制|备用地址|有效至|取消邀请|打开二毛图书/);
  const phone = { applicationId: id(5), device: 'Xiaomi 11 Ultra', code: '123456' };
  applications = [phone];
  await expect(dialog.getByText(phone.device)).toBeVisible();
  await expect(dialog).not.toContainText(/123456|校验码|owner@example/);
  await expect(qr).toHaveCount(0);
  await dialog.getByText('拒绝').click();
  await expect(qr).toBeVisible();
  applications = [{ ...phone, applicationId: id(6) }, { ...phone, applicationId: id(7), device: 'iPhone' }];
  await expect(dialog.getByRole('listitem')).toHaveCount(2);
  await dialog.getByRole('listitem').filter({ hasText: 'iPhone' }).getByText('允许登录').click();
  await expect.poll(() => approvals).toEqual([id(7)]);
  await expect(dialog.getByText('登录成功')).toHaveCount(0);
  state = 'consumed';
  await expect(dialog.getByText('登录成功')).toBeVisible();
  await expect(dialog).toHaveCount(0);
  expect(cancellations).toEqual([]);

  await connect.click();
  await expect(qr).toBeVisible();
  state = 'expired';
  await dialog.getByText('重新生成二维码').click();
  await expect(qr).toBeVisible();
  await dialog.getByRole('button', { name: '关闭' }).click();
  await expect.poll(() => cancellations).toEqual([id(3)]);

  await connect.click();
  await expect.poll(() => starts).toBe(4);
  await page.keyboard.press('Escape');
  await expect(dialog).toHaveCount(0);
  releaseStart();
  await expect.poll(() => cancellations).toEqual([id(3), id(4)]);
});
