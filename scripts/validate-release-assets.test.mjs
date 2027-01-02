import { validateAppPackages } from './validate-app-packages.mjs';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import test from 'node:test';
import { validateReleaseAssets } from './validate-release-assets.mjs';

test('publication requires both intact packages locally and remotely', t => {
  const root = mkdtempSync(join(tmpdir(), 'release-assets-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const remote = { assets: [] };
  for (const [dir, name] of [['android', 'ermao-library-v1.0.1-android.apk'],
    ['android', 'ermao-library-v1.0.1-android-ocr-1.apk'],
    ['android', 'ermao-library-v1.0.1-android-translate-1.apk'], ['fnos', 'ermao-books-1.0.1-all.fpk']]) {
    mkdirSync(join(root, dir), { recursive: true });
    const digest = createHash('sha256').update('fixture').digest('hex');
    for (const [file, data] of [[name, 'fixture'], [`${name}.sha256`, `${digest}  ${name}\n`]]) {
      writeFileSync(join(root, dir, file), data);
      remote.assets.push({ name: file, state: 'uploaded', size: Buffer.byteLength(data), digest: `sha256:${createHash('sha256').update(data).digest('hex')}` });
    }
  }
  addApplications(root, '1.0.1', remote.assets);
  const splits = remote.assets.splice(2, 4);
  for (const asset of splits) {
    assert.throws(() => validateReleaseAssets(root, 'v1.0.1', { assets: [...remote.assets, asset] }, 'full', true), /belong in GHCR/);
  }
  validateReleaseAssets(root, 'v1.0.1', remote, 'full', true);
  assert.throws(() => validateReleaseAssets(root, 'v1.0.1', { assets: remote.assets.slice(0, 2) }, 'full', true), /Remote/);
  const apk = join(root, 'android', 'ermao-library-v1.0.1-android.apk');
  writeFileSync(apk, 'corrupt');
  assert.throws(() => validateReleaseAssets(root, 'v1.0.1', undefined, 'full', true), /SHA-256/);
  writeFileSync(apk, 'fixture');
  rmSync(join(root, 'fnos', 'ermao-books-1.0.1-all.fpk'));
  assert.throws(() => validateReleaseAssets(root, 'v1.0.1', undefined, 'full', true), /Incomplete/);
  rmSync(apk);
  assert.throws(() => validateReleaseAssets(root, 'v1.0.1', undefined, 'full', true), /Incomplete/);
});

for (const version of ['1.0.3', '1.0.4', '1.1.0', '1.2.0', '1.3.1', '2.0.0']) {
test(`${version} permits a server-only bundle and still verifies remote digests`, t => {
  const root = mkdtempSync(join(tmpdir(), 'server-release-assets-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  mkdirSync(join(root, 'fnos'));
  const name = `ermao-books-${version}-all.fpk`;
  const digest = createHash('sha256').update('fixture').digest('hex');
  const assets = [];
  for (const [file, data] of [[name, 'fixture'], [`${name}.sha256`, `${digest}  ${name}\n`]]) {
    writeFileSync(join(root, 'fnos', file), data);
    assets.push({ name: file, state: 'uploaded', size: Buffer.byteLength(data), digest: `sha256:${createHash('sha256').update(data).digest('hex')}` });
  }
  addApplications(root, version, assets);
  if (!version.startsWith('1.0.')) {
    assert.throws(() => validateReleaseAssets(root, `v${version}`, { assets }), /belong in GHCR/);
    assets.splice(2);
  }
  validateReleaseAssets(root, `v${version}`, { assets });
  assert.throws(() => validateReleaseAssets(root, `v${version}`, undefined, 'full', true), /android/);
  assert.throws(() => validateReleaseAssets(root, `v${version}`, { assets: assets.slice(0, 1) }), /Remote/);
  assert.throws(() => validateReleaseAssets(root, `v${version}`, { assets: [...assets, { name: 'old.apk' }] }), /must not contain mobile/);
  writeFileSync(join(root, 'stale.apk'), 'old');
  assert.throws(() => validateReleaseAssets(root, `v${version}`), /must not contain mobile/);
  rmSync(join(root, 'stale.apk'));
  mkdirSync(join(root, 'android'));
  assert.throws(() => validateReleaseAssets(root, `v${version}`), /must not contain mobile/);
  rmSync(join(root, 'android'), { recursive: true });
  writeFileSync(join(root, 'fnos', name), 'corrupt');
  assert.throws(() => validateReleaseAssets(root, `v${version}`), /SHA-256/);
});
}

function addApplications(root, version, assets) {
  mkdirSync(join(root, 'application'));
  for (const platform of ['linux-x86_64', 'linux-aarch64']) {
    const name = `shuku-${version}-${platform}.tar.gz`;
    const digest = createHash('sha256').update('fixture').digest('hex');
    const manifest = { version, format: 1, filename: name, size: 7, sha256: digest, expanded_size: 20, file_count: 2, environment: { format: 1, platform, compatibility: 'b'.repeat(64) } };
    for (const [file, data] of [[name, 'fixture'], [`${name}.json`, JSON.stringify(manifest)]]) {
      writeFileSync(join(root, 'application', file), data);
      assets.push({ name: file, size: Buffer.byteLength(data), state: 'uploaded', digest: `sha256:${createHash('sha256').update(data).digest('hex')}` });
    }
  }
}

test('application assets are mandatory and digest checked', t => {
  const root = mkdtempSync(join(tmpdir(), 'application-assets-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  addApplications(root, '1.0.5', []);
  const directory = join(root, 'application');
  assert.equal(validateAppPackages(directory, '1.0.5').length, 2);
  writeFileSync(join(directory, 'shuku-1.0.5-linux-x86_64.tar.gz'), 'bad');
  assert.throws(() => validateAppPackages(directory, '1.0.5'), /SHA-256/);
  rmSync(join(directory, 'shuku-1.0.5-linux-x86_64.tar.gz.json'));
  assert.throws(() => validateAppPackages(directory, '1.0.5'));
});

import { dependencyFixture } from './assemble-release-feed.test.mjs';
import { mergeApplicationAssets } from './validate-app-packages.mjs';
test('complete dependency assets validate; missing/corrupt assets and merge conflicts fail', t => {
  const root=mkdtempSync(join(tmpdir(), 'dependency-assets-'));
  t.after(() => rmSync(root,{recursive:true,force:true}));
  const f=dependencyFixture();
  for (const [name, bytes] of f.manifests) writeFileSync(join(root,name),bytes);
  assert.equal(validateAppPackages(root,'1.0.5',f.release).length,2);
  writeFileSync(join(root,'demo-1-py3-none-any.whl'),'corrupt');
  assert.throws(() => validateAppPackages(root,'1.0.5'),/SHA-256/);
  rmSync(join(root,'demo-1-py3-none-any.whl'));
  assert.throws(() => validateAppPackages(root,'1.0.5'));
  const a=join(root,'a'), b=join(root,'b'), output=join(root,'merged'); mkdirSync(a); mkdirSync(b);
  writeFileSync(join(a,'shared.whl'),'a'); writeFileSync(join(b,'shared.whl'),'b');
  assert.throws(() => mergeApplicationAssets(output,[a,b]),/Conflicting architecture asset/);
});

test('architecture merge shares identical assets and retains complete references', t => {
  const root=mkdtempSync(join(tmpdir(),'dependency-merge-'));
  t.after(()=>rmSync(root,{recursive:true,force:true}));
  const inputs=['linux-x86_64','linux-aarch64'].map(platform=>join(root,platform));
  inputs.forEach(path=>mkdirSync(path));
  const f=dependencyFixture();
  for (const [name,bytes] of f.manifests) for (const path of inputs) {
    if (name.endsWith('.whl') || name.includes(basename(path))) writeFileSync(join(path,name),bytes);
  }
  const output=join(root,'out');
  mergeApplicationAssets(output,inputs);
  assert.equal(validateAppPackages(output,'1.0.5').length,2);
});

test('code-only validates two protocol-2 architectures without installer attachments', t => {
  const root = mkdtempSync(join(tmpdir(), 'quick-assets-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const application = join(root, 'application'); mkdirSync(application);
  const f = dependencyFixture();
  for (const [name, bytes] of f.manifests) writeFileSync(join(application, name), bytes);
  validateReleaseAssets(root, 'v1.0.5', { assets: [] }, 'code-only');
  assert.throws(() => validateReleaseAssets(root, 'v1.0.5', undefined, 'code-only', true), /cannot select Android/);
  writeFileSync(join(root, 'unexpected.apk'), 'old');
  assert.throws(() => validateReleaseAssets(root, 'v1.0.5', undefined, 'code-only'), /installer/);
  rmSync(join(root, 'unexpected.apk'));
  assert.throws(() => validateReleaseAssets(root, 'v1.0.5', { assets: [{ name: 'unexpected.apk' }] }, 'code-only'), /installer/);
  mkdirSync(join(root, 'fnos'));
  assert.throws(() => validateReleaseAssets(root, 'v1.0.5', undefined, 'code-only'), /installer/);
  rmSync(join(root, 'fnos'), { recursive: true });
  rmSync(join(application, 'shuku-1.0.5-linux-aarch64-v2.json.reference.json'));
  assert.throws(() => validateReleaseAssets(root, 'v1.0.5', undefined, 'code-only'));
});
