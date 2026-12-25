import assert from 'node:assert/strict';
import test from 'node:test';
import { managementGroups, managementSelection } from '../../management/navigation';
import { activeSettingsItem, settingsGroups, settingsItemAllowed, settingsItems } from './settings-secondary-nav';

test('settings place the management categories between user and system settings', () => {
  assert.deepEqual(settingsGroups.map((group) => group.label), ['用户设置', '图书管理', '系统设置', '系统维护', null]);
  assert.equal(settingsItems.length, 15);
  assert.equal(new Set(settingsItems.map(({ href }) => href)).size, 15);
  const visible = (canManageSystem: boolean, isAdmin: boolean) => settingsItems
    .filter((item) => settingsItemAllowed(item.access, { canManageSystem, isAdmin })).map((item) => item.label);
  assert.deepEqual(visible(false, false), ['个人信息', 'Kindle 推送', '自动化授权', '关于']);
  assert.deepEqual(visible(true, false), visible(true, true).filter((label) => label !== '用户与权限'));
  assert.deepEqual(settingsGroups.find(({ key }) => key === 'maintenance')?.items.map((item) => item.label),
    ['运行状态']);
  assert.ok(!settingsItems.some((item) => item.href === '/settings/reader'));
  assert.deepEqual(
    settingsGroups.find((group) => group.key === 'system')?.items.map((item) => item.label),
    ['书库设置', '识别设置', '用户与权限', '网络与代理', '外部服务']
  );
  assert.ok(settingsItems.some((item) => item.href === '/settings/about' && item.label === '关于'));
  const management = settingsGroups.find((group) => group.key === 'management')?.items;
  assert.deepEqual(management?.map(({ label }) => label),
    ['图书与文件', '元数据管理', '书库体检', '任务与记录', '数据分析']);
  for (const item of management ?? []) {
    assert.equal(settingsItemAllowed(item.access, { isAdmin: false, canManageSystem: false }), false);
    assert.equal(settingsItemAllowed(item.access, { isAdmin: false, canManageSystem: true }), true);
  }
});

test('only the matching settings section is active, including nested management tabs', () => {
  assert.equal(activeSettingsItem('/settings')?.href, '/settings');
  assert.equal(activeSettingsItem('/settings/about')?.href, '/settings/about');
  assert.equal(activeSettingsItem('/settings/about/details')?.href, '/settings/about');
  assert.equal(activeSettingsItem('/settings/about-us'), undefined);
  assert.equal(activeSettingsItem('/settings/logs')?.label, '运行状态');
  for (const path of ['/settings/management', '/settings/backups', '/settings/migration', '/settings/unknown', '/settings/recognition', '/settings/health']) {
    assert.equal(managementSelection(path), undefined);
  }
  assert.deepEqual(managementGroups.find((group) => group.label === '数据分析')?.tabs.map(({ key }) => key),
    ['overview', 'stats', 'trends', 'reading', 'storage']);
  assert.equal(managementSelection('/settings/space'), undefined);
  for (const key of ['changes', 'issues', 'import', 'index', 'folders', 'organize']) {
    assert.equal(managementSelection('/settings/' + key), undefined);
  }
  const tabs = managementGroups.flatMap((group) => group.tabs);
  assert.equal(new Set(tabs.map(({ href }) => href)).size, 25);
  assert.ok(tabs.every((tab) => !['books', 'metadata-sources', 'sources', 'rules'].includes(tab.key)));
  for (const group of managementGroups) {
    for (const tab of group.tabs) {
      const url = new URL(tab.href, 'http://localhost');
      assert.equal(tab.href, '/settings/' + tab.key);
      assert.equal(url.search, '');
      const active = activeSettingsItem(url.pathname);
      assert.equal(managementSelection(url.pathname)?.current.key, tab.key);
      assert.equal(active?.label, group.label);
      assert.equal(active?.href, group.tabs[0].href);
    }
  }
});
