export function androidFiles(tag, code) {
  const prefix = `ermao-library-${tag}-android`;
  return { base: `${prefix}.apk`, ocr: `${prefix}-ocr-${code}.apk`, translate: `${prefix}-translate-${code}.apk` };
}

// Old releases with just the original APK cannot provide on-demand components.
export function androidPackages(tag, names) {
  const prefix = `ermao-library-${tag}-android`;
  const parts = names.filter(name => name.startsWith(`${prefix}-`) && name.endsWith('.apk'));
  if (!parts.length) return null;
  const code = parts[0].slice(prefix.length).match(/^-(?:ocr|translate)-([1-9]\d{0,9})\.apk$/)?.[1];
  if (!code || +code > 2100000000) throw Error('Invalid Android component version');
  const files = androidFiles(tag, code);
  if (parts.length !== 2 || !Object.values(files).every(name => names.includes(name))) {
    throw Error('Incomplete Android component set');
  }
  return { code: +code, files };
}

export function publishedBase(release) {
  const name = `ermao-library-${release.tagName}-android.apk`;
  const [major, minor] = release.tagName.slice(1).split('.').map(Number);
  if (major < 1 || (major === 1 && minor < 10)) return null; // Historical monolithic APKs.
  const assets = release.assets.filter(item => /\.apk(?:\.sha256)?$/.test(item.name));
  if (!assets.length) return null;
  if (assets.some(item => item.name !== name && item.name !== name + '.sha256'))
    throw Error('Android components belong in GHCR');
  const bases = assets.filter(item => item.name === name);
  const [base] = bases;
  if (bases.length !== 1 || base.state !== 'uploaded' || !/^sha256:[a-f0-9]{64}$/.test(base.digest))
    throw Error('Invalid published Android base');
  return base;
}

export function androidFeedEntry(release, components) {
  const base = publishedBase(release);
  if (!base && !components) return {};
  if (!base || !components || base.size !== components.base.size ||
      base.digest !== `sha256:${components.base.sha256}` || !/^sha256:[a-f0-9]{64}$/.test(components.oci_digest))
    throw Error('Missing or mismatched GHCR components for Android base');
  // Keep the public Android DTO unchanged for installed servers.
  const { oci_digest: androidManifest, ...android } = components;
  return { android, androidManifest };
}
