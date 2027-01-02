import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { assembleFeed } from './assemble-release-feed.mjs';
import { blockMap, publishMobileMaps } from './mobile-update-blocks.mjs';
import { androidFiles } from './android-release-assets.mjs';

const digest = bytes => createHash('sha256').update(bytes).digest('hex');

test('content-defined package blocks survive insertions and verify the original bytes', () => {
  const bytes = randomBytes(4 * 1024 * 1024);
  const shifted = Buffer.concat([Buffer.of(1, 2, 3), bytes]);
  const old = new Set(JSON.parse(blockMap(bytes)).map(([, hash]) => hash));
  let offset = 0;
  let reused = 0;
  for (const [length, hash] of JSON.parse(blockMap(shifted))) {
    assert.ok(length > 0 && length <= 256 * 1024);
    assert.equal(hash, digest(shifted.subarray(offset, offset + length)));
    if (old.has(hash)) reused += length;
    offset += length;
  }
  assert.equal(offset, shifted.length);
  assert.ok(reused > 0.85 * bytes.length);
});

test('rebuilds maps for published APKs and unsigned IPA, reuses only matching verified maps', async () => {
  const tag = 'v1.10.0';
  const names = [...Object.values(androidFiles(tag, 23)), `ermao-library-${tag}-ios-unsigned.ipa`];
  const release = {
    isDraft: false, isPrerelease: false, tagName: tag,
    assets: [names[0], names[3]].map(name => ({ name, size: name.length, digest: 'sha256:' + digest(name), state: 'uploaded' })),
  };
  const index = { releases: [{ tag, version: '1.10.0' }] };
  const components = new Map([['1.10.0', {
    code: 23, oci_digest: 'sha256:' + 'f'.repeat(64),
    ...Object.fromEntries(Object.entries(androidFiles(tag, 23)).map(([part, name]) =>
      [part, { size: name.length, sha256: digest(name) }])),
  }]]);
  const build = () => assembleFeed(index, () => release, assert.fail, new Map(), components).releases[0];
  const files = new Map();
  const first = build();
  await publishMobileMaps(first, null, name => Buffer.from(name), assert.fail, (name, data) => files.set(name, data));
  assert.equal(files.size, 4);
  assert.deepEqual(Object.keys(first.mobileMaps), ['base', 'ocr', 'translate', 'ipa']);
  const rebuilt = build();
  await publishMobileMaps(rebuilt, first, assert.fail, name => files.get(name), (name, bytes) => assert.deepEqual(files.get(name), bytes));
  assert.deepEqual(first, rebuilt);
  await assert.rejects(() => publishMobileMaps(build(), first, assert.fail, () => Buffer.of(0), assert.fail), /Corrupt/);
  await assert.rejects(() => publishMobileMaps(build(), null, () => Buffer.of(0), assert.fail, assert.fail), /digest/);
  release.assets.at(-1).digest = 'fake';
  assert.throws(build, /Invalid published iOS package/);
});
