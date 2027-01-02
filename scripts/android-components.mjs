import { execFileSync } from 'node:child_process';
import { readFileSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { androidFiles, androidPackages } from './android-release-assets.mjs';
import { anonymousRead, digest, pushManifest } from './ghcr-updates.mjs';

const components = ['ocr', 'translate'];
const registryTag = (tag, baseHash) => `${tag}-android-${baseHash}`;

// The base is bound to this pair by its hash, but only the two signed splits are OCI layers.
export function componentManifest(tag, android) {
  const { code, base } = android;
  if (!/^v\d+\.\d+\.\d+$/.test(tag) || !Number.isSafeInteger(code) || code < 1 || code > 2100000000)
    throw Error('Invalid Android release identity');
  const files = androidFiles(tag, code);
  for (const part of Object.keys(files)) {
    const artifact = android[part];
    if (!artifact || !Number.isSafeInteger(artifact.size) || artifact.size < 1 ||
        artifact.size > 512 * 1024 ** 2 || !/^[a-f0-9]{64}$/.test(artifact.sha256))
      throw Error(`Invalid Android artifact: ${part}`);
  }
  return Buffer.from(JSON.stringify({
    schemaVersion: 2, mediaType: 'application/vnd.oci.image.manifest.v1+json',
    artifactType: 'application/vnd.ermao.android.components.v1',
    config: { mediaType: 'application/vnd.oci.empty.v1+json', digest: digest('{}'), size: 2 },
    layers: components.map(part => ({
      mediaType: 'application/vnd.android.package-archive',
      digest: `sha256:${android[part].sha256}`, size: android[part].size,
      annotations: { 'org.opencontainers.image.title': files[part] },
    })),
    annotations: {
      'org.opencontainers.image.source': 'https://github.com/GMD170629/ermao-library',
      'org.opencontainers.image.version': tag,
      'io.ermao.android.code': String(code),
      'io.ermao.android.base': JSON.stringify({ size: base.size, sha256: base.sha256 }),
    },
  }));
}

export function parseComponents(tag, bytes, expected) {
  if (digest(bytes) !== expected) throw Error('Android manifest digest mismatch');
  const { annotations, layers } = JSON.parse(bytes);
  const android = {
    code: Number(annotations['io.ermao.android.code']),
    base: JSON.parse(annotations['io.ermao.android.base']),
  };
  for (const [i, part] of components.entries()) {
    const layer = layers[i];
    android[part] = { size: layer.size, sha256: layer.digest.slice(7) };
  }
  if (!componentManifest(tag, android).equals(bytes)) throw Error('Android component manifest mismatch');
  return { ...android, oci_digest: expected };
}

export async function publishedComponents(tag, baseHash, expected, verify = false) {
  if (!/^[a-f0-9]{64}$/.test(baseHash) || (expected != null && !/^sha256:[a-f0-9]{64}$/.test(expected)))
    throw Error('Invalid Android registry reference');
  const { bytes, digest: actual } = await anonymousRead(`manifests/${expected ?? registryTag(tag, baseHash)}`, 64 * 1024);
  const android = parseComponents(tag, bytes, expected ?? actual);
  if (android.base.sha256 !== baseHash) throw Error('Android base digest mismatch');
  if (verify) {
    for (const part of components) {
      const { sha256, size } = android[part];
      await anonymousRead(`blobs/sha256:${sha256}`, size, `sha256:${sha256}`);
    }
  }
  return android;
}

export async function componentBytes(artifact) {
  const { bytes, digest: actual } = await anonymousRead(`blobs/sha256:${artifact.sha256}`, artifact.size);
  if (actual !== `sha256:${artifact.sha256}` || bytes.length !== artifact.size) throw Error('Corrupt Android component');
  return bytes;
}

export function signedComponents(root, tag) {
  const packages = androidPackages(tag, readdirSync(root));
  if (!packages) throw Error('Missing Android components');
  const android = { code: packages.code };
  for (const [part, filename] of Object.entries(packages.files)) {
    const bytes = readFileSync(join(root, filename));
    const sha256 = digest(bytes).slice(7);
    if (readFileSync(join(root, filename + '.sha256'), 'utf8').trim() !== `${sha256}  ${filename}`)
      throw Error(`SHA-256 mismatch: ${filename}`);
    android[part] = { sha256, size: bytes.length };
  }
  const pins = execFileSync('unzip', ['-p', join(root, packages.files.base), 'assets/components.properties'],
    { encoding: 'utf8', maxBuffer: 1024 });
  if (pins !== components.map(part => `${part}=${android[part].sha256}\n`).join(''))
    throw Error('Signed base does not match component digests');
  return android;
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const [, , root, tag] = process.argv;
  const android = signedComponents(root, tag);
  const files = androidFiles(tag, android.code);
  const expected = pushManifest(registryTag(tag, android.base.sha256), componentManifest(tag, android),
    components.map(part => join(root, files[part])));
  const published = await publishedComponents(tag, android.base.sha256, expected, true);
  console.log('Verified both signed Android components via anonymous GHCR reads:', published.oci_digest);
}
