import { createHash } from 'node:crypto';
import { androidFiles } from './android-release-assets.mjs';

// Cut the final signed bytes, including ZIP alignment and signatures. Gear's rolling
// fingerprint makes boundaries independent of an insertion earlier in the file.
// Only SHA-256 is used for identifying and verifying a block.
const gear = Array.from({ length: 256 }, (_, b) =>
  createHash('sha256').update(Buffer.from([b])).digest().readUInt32LE());
const minSize = 16 * 1024;
const maxSize = 256 * 1024;
const hash = bytes => createHash('sha256').update(bytes).digest('hex');

export function blockMap(bytes) {
  const blocks = [];
  let start = 0;
  while (start < bytes.length) {
    const limit = Math.min(bytes.length, start + maxSize);
    let end = Math.min(start + minSize, limit);
    let fingerprint = 0;
    while (end < limit) {
      fingerprint = (fingerprint << 1) + gear[bytes[end++]];
      if ((fingerprint & 0xffff) === 0) break;
    }
    blocks.push([end - start, hash(bytes.subarray(start, end))]);
    start = end;
  }
  return Buffer.from(JSON.stringify(blocks));
}

export function iosFeedEntry(release) {
  const name = `ermao-library-${release.tagName}-ios-unsigned.ipa`;
  const asset = release.assets.find(item => item.name === name);
  if (!asset) return {};
  if (asset.state !== 'uploaded' || !Number.isSafeInteger(asset.size) || asset.size <= 0 ||
      !/^sha256:[a-f0-9]{64}$/.test(asset.digest)) throw Error('Invalid published iOS package');
  return { ios: { size: asset.size, sha256: asset.digest.slice(7) } };
}

// Both the normal publication and notes-only rebuild produce the same immutable
// maps. A cached map can be reused only for exactly the same signed artifact.
export async function publishMobileMaps(entry, previous, readPackage, readExisting, write) {
  const files = entry.android ? androidFiles(entry.tag, entry.android.code) : {};
  if (entry.ios) files.ipa = `ermao-library-${entry.tag}-ios-unsigned.ipa`;
  const maps = {};
  for (const [part, filename] of Object.entries(files)) {
    const artifact = part === 'ipa' ? entry.ios : entry.android[part];
    const old = part === 'ipa' ? previous?.ios : previous?.android?.[part];
    const name = `mobile-${artifact.sha256}.json`;
    const known = previous?.mobileMaps?.[part];
    let bytes;
    if (known && old?.sha256 === artifact.sha256) {
      bytes = readExisting(name);
      if (hash(bytes) !== known) throw Error(`Corrupt published block map: ${name}`);
    } else {
      const body = await readPackage(filename, part);
      if (body.length !== artifact.size || hash(body) !== artifact.sha256) {
        throw Error(`Release artifact does not match its digest: ${filename}`);
      }
      bytes = blockMap(body);
    }
    write(name, bytes);
    maps[part] = hash(bytes);
  }
  if (Object.keys(maps).length) entry.mobileMaps = maps;
}
