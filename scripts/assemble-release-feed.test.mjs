import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import test from 'node:test';
import { assembleFeed } from './assemble-release-feed.mjs';

function fixture() {
  const manifests = new Map();
  const release = { tagName: 'v1.0.5', isDraft: false, isPrerelease: false, assets: [] };
  for (const platform of ['linux-x86_64', 'linux-aarch64']) {
    const filename = `shuku-1.0.5-${platform}.tar.gz`;
    const manifest = { version: '1.0.5', format: 1, filename, size: 7, sha256: 'a'.repeat(64), expanded_size: 20, file_count: 2, environment: { format: 1, platform, compatibility: 'b'.repeat(64) } };
    const bytes = Buffer.from(JSON.stringify(manifest));
    manifests.set(`${filename}.json`, bytes);
    release.assets.push({ name: filename, size: manifest.size, digest: `sha256:${manifest.sha256}`, state: 'uploaded' },
      { name: `${filename}.json`, size: bytes.length, digest: `sha256:${createHash('sha256').update(bytes).digest('hex')}`, state: 'uploaded' });
  }
  const index = { schemaVersion: 1, releases: [{ version: '1.0.5', tag: 'v1.0.5', notesPath: 'v1.0.5.md' }] };
  const build = () => assembleFeed(index, () => release, (_, name) => manifests.get(name));
  return { release, manifests, index, build };
}
test('published metadata survives notes synchronization and preserves old fields', () => {
  const f = fixture();
  const first = f.build();
  assert.equal(first.releases[0].appPackages.length, 2);
  f.index.releases[0] = { ...first.releases[0], notesPath: 'v1.0.5.md' };
  assert.deepEqual(f.build(), first);
  f.release.assets = [];
  assert.equal(f.build().releases[0].appPackages, undefined);
});
test('draft, missing, corrupt and incomplete assets never yield installable metadata', () => {
  for (const change of [f => { f.release.isDraft = true; }, f => { f.release.isPrerelease = true; }, f => { delete f.release.isDraft; },
    f => { f.release.assets.pop(); }, f => { f.release.assets[0].digest = 'sha256:bad'; },
    f => { f.manifests.set([...f.manifests.keys()][0], Buffer.from('{}')); }]) {
    const f = fixture(); change(f); assert.throws(f.build);
  }
});

export function dependencyFixture() {
  const manifests = new Map();
  const release = { tagName: 'v1.0.5', isDraft: false, isPrerelease: false, assets: [] };
  const add = (name, bytes) => {
    bytes = Buffer.from(bytes);
    manifests.set(name, bytes);
    const artifact = { filename: name, size: bytes.length, sha256: createHash('sha256').update(bytes).digest('hex') };
    release.assets.push({ name, size: artifact.size, digest: `sha256:${artifact.sha256}`, state: 'uploaded' });
    return artifact;
  };
  const shared = add('demo-1-py3-none-any.whl', 'wheel fixture');
  for (const platform of ['linux-x86_64', 'linux-aarch64']) {
    const environment = { format: 1, platform, compatibility: 'b'.repeat(64) };
    const code = add(`shuku-1.0.5-${platform}-code.tar.gz`, 'code fixture');
    const reference = { format: 2, version: '1.0.5', environment, ...add(`shuku-1.0.5-${platform}-v2.json`, JSON.stringify({
      protocol: 2, version: '1.0.5', environment, python_abi: `cpython-311-${platform.slice(6)}-linux-gnu`, code,
      dependencies: { protocol: 2, identity: 'c'.repeat(64), packages: [{ ecosystem: 'python', artifact: shared }] }
    })) };
    add(`${reference.filename}.reference.json`, JSON.stringify(reference));
  }
  const index = { schemaVersion: 1, releases: [{ version: '1.0.5', tag: 'v1.0.5', notesPath: 'v1.0.5.md' }] };
  const build = () => assembleFeed(index, () => release, (_, name) => manifests.get(name));
  return { release, manifests, index, build };
}
test('protocol 2 feed publishes small references; notes sync reconstructs them', () => {
  const f = dependencyFixture();
  const first = f.build();
  assert.equal(first.releases[0].appPackages, undefined);
  assert.equal(first.releases[0].dependencyReleases.length, 2);
  assert.equal(first.releases[0].dependencyReleases[0].dependencies, undefined);
  f.index.releases[0] = first.releases[0];
  assert.deepEqual(f.build(), first);
});
test('protocol 2 draft, missing wheel, corrupt asset and incompatible manifest refuse feed', () => {
  for (const damage of [f => { f.release.isDraft = true; }, f => { f.release.assets.shift(); },
    f => { f.release.assets[0].digest = 'sha256:bad'; }, f => { f.manifests.set('shuku-1.0.5-linux-x86_64-v2.json', Buffer.from('{}')); },
    f => { const name='shuku-1.0.5-linux-x86_64-v2.json.reference.json'; const value=JSON.parse(f.manifests.get(name)); value.environment.platform='linux-aarch64'; f.manifests.set(name,Buffer.from(JSON.stringify(value))); }]) {
    const f=dependencyFixture(); damage(f); assert.throws(f.build);
  }
});

test('self-consistent wrong protocol, ABI or base environment is rejected', () => {
  for (const change of [m => { m.protocol=1; }, m => { m.python_abi='cpython-311-x86_64-linux-gnu'; }, m => { m.environment.compatibility='d'.repeat(64); }]) {
    const f=dependencyFixture();
    const name='shuku-1.0.5-linux-aarch64-v2.json';
    const manifest=JSON.parse(f.manifests.get(name)); change(manifest);
    const bytes=Buffer.from(JSON.stringify(manifest)); f.manifests.set(name,bytes);
    const digest=createHash('sha256').update(bytes).digest('hex');
    Object.assign(f.release.assets.find(a=>a.name===name),{size:bytes.length,digest:`sha256:${digest}`});
    const reference=JSON.parse(f.manifests.get(`${name}.reference.json`));
    Object.assign(reference,{size:bytes.length,sha256:digest});
    const encoded=Buffer.from(JSON.stringify(reference)); f.manifests.set(`${name}.reference.json`,encoded);
    Object.assign(f.release.assets.find(a=>a.name===`${name}.reference.json`),{size:encoded.length,digest:`sha256:${createHash('sha256').update(encoded).digest('hex')}`});
    assert.throws(f.build,/Invalid dependency release manifest/);
  }
});

test('archived note-only versions survive missing Releases, but current or installable versions fail', () => {
  const f = fixture();
  const historic = { version: '0.5.0', tag: 'v0.5.0', notesPath: 'v0.5.0.md' };
  f.index.releases.push(historic);
  const build = () => assembleFeed(f.index, tag => tag === historic.tag ? null : f.release, (_, name) => f.manifests.get(name));
  assert.deepEqual(build().releases[1], historic);
  historic.appPackages = [{}];
  assert.throws(build, /missing/);
  assert.throws(() => assembleFeed(f.index, () => null, () => {}), /missing/);
  assert.throws(() => assembleFeed(f.index, () => { throw Error('network'); }, () => {}), /network/);
});

test('quick Release without installer assets requires both verified OCI references', () => {
  const f = dependencyFixture();
  const entry = f.index.releases[0];
  entry.serverUpdate = { mode: 'code-only', baseVersion: '1.0.4', runtimeImage: `gamersgu/shuku-starship-web@sha256:${'a'.repeat(64)}` };
  f.release.assets = [];
  const references = [...f.manifests].filter(([name]) => name.endsWith('.reference.json')).map(([,bytes]) => ({ ...JSON.parse(bytes), oci_digest: `sha256:${'b'.repeat(64)}` }));
  const build = refs => assembleFeed(f.index, () => f.release, () => { throw Error('No Release download expected'); }, new Map([['1.0.5', refs]]));
  assert.equal(build(references).releases[0].ghcrDependencyReleases.length, 2);
  for (const refs of [[], references.slice(0,1), [references[0], references[0]], references.map(r => ({ ...r, oci_digest: 'bad' }))]) assert.throws(() => build(refs));
  f.release.isDraft = true;
  assert.throws(() => build(references), /published/);
});

test('Android releases require a matching GHCR pair and reject split attachments', () => {
  const tag = 'v1.10.0';
  const index = { releases: [{ version: '1.10.0', tag }] };
  const base = { size: 123, sha256: 'a'.repeat(64) };
  const release = { tagName: tag, isDraft: false, isPrerelease: false, assets: [
    { name: `ermao-library-${tag}-android.apk`, state: 'uploaded', size: 123, digest: `sha256:${base.sha256}` },
  ] };
  const components = new Map();
  const build = () => assembleFeed(index, () => release, assert.fail, new Map(), components).releases[0];
  assert.throws(build, /GHCR/);
  const android = { base, ocr: base, translate: base, code: 29 };
  const oci_digest = 'sha256:' + 'c'.repeat(64);
  components.set('1.10.0', { ...android, oci_digest });
  assert.deepEqual(build().android, android);
  assert.equal(build().androidManifest, oci_digest);
  release.assets[0].size++;
  assert.throws(build, /mismatched/);
  release.assets[0].size--;
  for (const suffix of ['-ocr-29.apk', '-translate-29.apk.sha256']) {
    release.assets.push({ name: `ermao-library-${tag}-android${suffix}` });
    assert.throws(build, /belong in GHCR/);
    release.assets.pop();
  }
});
