import type { Page } from '@playwright/test';

export async function adminSession(page: Page, locale: string, manager = true) {
  await page.context().addCookies([{ name: 'shuku_session', value: 'admin', domain: '127.0.0.1', path: '/' }]);
  await page.route(/^https?:\/\/[^/]+\/api\//, async (route) => {
    const url = new URL(route.request().url());
    const result = (data: unknown) => route.fulfill({ json: { ok: true, data } });
    if (url.pathname === '/api/auth/me') return result({
      user: { id: 'user', account: 'user@example.com', name: 'Test', role: manager ? 'admin' : 'user', locale },
      authorization: { isAdmin: manager, canManageSystem: manager, authzVersion: 1 }
    });
    if (url.pathname === '/api/library/navigation-sources') return result({ sources: [{ id: 'a', name: '文库 A' }] });
    return result({ shelves: [], libraries: [], settings: {} });
  });
}
